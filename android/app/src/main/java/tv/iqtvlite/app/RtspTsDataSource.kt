package tv.iqtvlite.app

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Thrown by [RtspTsDataSource.open] / [RtspTsClient.open] when the server's SDP describes
 * elementary RTP tracks (H.264 / H.265 / AAC / AC-3) rather than MPEG-2 Transport Stream (`MP2T`).
 * [StreamPlayback] catches this immediately and switches cleanly to Media3's `RtspMediaSource`
 * (using the already-resolved post-302 URI!).
 */
internal class RtspElementaryFallbackException(
    val resolvedUri: String,
) : IOException("RTSP stream uses elementary RTP tracks, falling back to RtspMediaSource")

/**
 * Pure-Kotlin RFC 2326 RTSP MPEG-TS (`MP2T`, RTP PT 33 / `MP2T/TCP` / `MP2T/H2221/UDP`) client
 * with zero Android framework dependencies so it can be exercised end-to-end against loopback
 * sockets in JVM unit tests.
 */
internal class RtspTsClient(
    private val userAgent: String = HttpStreamAddress.DEFAULT_USER_AGENT,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onLog: (String) -> Unit = {},
) {
    @Volatile var resolvedUri: String? = null
        private set
    @Volatile private var closed = false
    @Volatile private var connectingSocket: Socket? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var udpRtpSocket: DatagramSocket? = null
    @Volatile private var udpRtcpSocket: DatagramSocket? = null

    private val writeLock = Any()
    private var input: BufferedInputStream? = null
    private var output: OutputStream? = null
    private var cseq = 0
    private var sessionId: String? = null
    private var sessionUri: String = ""
    private var authChallenge: String? = null
    private var authUserInfo: String? = null
    private var keepaliveIntervalMs = 25_000L
    private var lastKeepaliveAt = 0L

    private var isTcpInterleaved = true
    private var isRawMp2t = false
    private var rtpChannel = 0
    private var pendingPayload = ByteArray(0)
    private var pendingOffset = 0
    private var pendingLength = 0
    private var packetScratch = ByteArray(65_536)

    val hasActiveConnection: Boolean
        get() = socket != null || udpRtpSocket != null

    fun open(rawUri: String) {
        var activeEndpoint = RtspProtocol.parseEndpoint(rawUri)
            ?: throw IOException("Invalid RTSP URI: $rawUri")
        var redirects = 0

        try {
            var describeResp: RtspProtocol.Response
            var sdp: RtspProtocol.SdpInfo
            var negotiated: RtspProtocol.TransportNegotiated

            redirectLoop@ while (true) {
                connect(activeEndpoint)
                cseq = 0
                authChallenge = null
                authUserInfo = activeEndpoint.userInfo
                sessionId = null

                describeResp = sendAndRead(
                    "DESCRIBE",
                    activeEndpoint.requestUri,
                    mapOf("Accept" to "application/sdp"),
                )
                if (describeResp.statusCode in REDIRECT_CODES) {
                    activeEndpoint = followRedirect(activeEndpoint.requestUri, describeResp.header("location"), ++redirects)
                    continue@redirectLoop
                }
                if (describeResp.statusCode != 200) {
                    throw IOException("RTSP DESCRIBE failed: HTTP/RTSP ${describeResp.statusCode} ${describeResp.reason}")
                }

                sdp = RtspProtocol.parseSdp(
                    sdp = describeResp.body,
                    contentBaseHeader = describeResp.header("content-base") ?: describeResp.header("content-location"),
                    requestUri = activeEndpoint.requestUri,
                )
                resolvedUri = activeEndpoint.requestUri

                if (!sdp.isMp2t) {
                    onLog("RTSP SDP is elementary (non-MP2T), delegating to Media3 RtspMediaSource")
                    closeInternal(sendTeardown = false)
                    throw RtspElementaryFallbackException(activeEndpoint.rawUri)
                }

                sessionUri = sdp.contentBase
                when (val setupResult = negotiateSetup(sdp.controlUri, activeEndpoint)) {
                    is SetupResult.Redirect -> {
                        activeEndpoint = followRedirect(activeEndpoint.requestUri, setupResult.location, ++redirects)
                        continue@redirectLoop
                    }
                    is SetupResult.Ready -> {
                        negotiated = setupResult.transport
                        break@redirectLoop
                    }
                }
            }

            isTcpInterleaved = negotiated.isTcp
            isRawMp2t = negotiated.isRawMp2t
            rtpChannel = negotiated.interleavedRtpChannel

            // PLAY: send Range only for VOD/catch-up streams (finite duration or playseek/TVOD);
            // omit Range on live PLTV so servers play from live edge without rejecting npt=0.000-.
            val playHeaders = LinkedHashMap<String, String>()
            sessionId?.let { playHeaders["Session"] = it }
            val sendRange = sdp.durationSeconds != null ||
                activeEndpoint.requestUri.contains("playseek=", ignoreCase = true) ||
                activeEndpoint.requestUri.contains("/TVOD/", ignoreCase = true)
            if (sendRange) {
                playHeaders["Range"] = "npt=0.000-"
            }
            var playResp = sendAndRead("PLAY", sessionUri, playHeaders)
            if (sendRange && playResp.statusCode in RANGE_REJECT_CODES) {
                playHeaders.remove("Range")
                playResp = sendAndRead("PLAY", sessionUri, playHeaders)
            }
            if (playResp.statusCode != 200) {
                throw IOException("RTSP PLAY failed: ${playResp.statusCode} ${playResp.reason}")
            }

            lastKeepaliveAt = nowMs()
            pendingOffset = 0
            pendingLength = 0
            onLog("RTSP MP2T session open tcp=$isTcpInterleaved raw=$isRawMp2t ch=$rtpChannel session=$sessionId")
        } catch (e: RtspElementaryFallbackException) {
            throw e
        } catch (t: Throwable) {
            closeInternal(sendTeardown = false)
            if (t is IOException) throw t
            throw IOException("RTSP open failed: ${t.message}", t)
        }
    }

    private sealed class SetupResult {
        data class Ready(val transport: RtspProtocol.TransportNegotiated) : SetupResult()
        data class Redirect(val location: String?) : SetupResult()
    }

    private fun followRedirect(currentUri: String, location: String?, count: Int): RtspProtocol.Endpoint {
        if (count > MAX_REDIRECTS) throw IOException("RTSP too many redirects")
        val nextUrl = location?.let { RtspProtocol.resolveRedirect(currentUri, it) }
            ?: throw IOException("RTSP redirect missing Location")
        val nextEndpoint = RtspProtocol.parseEndpoint(nextUrl)
            ?: throw IOException("Invalid RTSP redirect Location: $nextUrl")
        closeInternal(sendTeardown = false)
        return nextEndpoint
    }

    private fun negotiateSetup(controlUri: String, endpoint: RtspProtocol.Endpoint): SetupResult {
        val tcpCandidates = listOf(
            "RTP/AVP/TCP;unicast;interleaved=0-1",
            "MP2T/RTP/TCP;unicast;interleaved=0-1",
            "MP2T/TCP;unicast;interleaved=0-1",
            "MP2T/H2221/TCP;unicast;interleaved=0-1",
        )
        var lastCode = 0
        var lastReason = ""
        for (transport in tcpCandidates) {
            val resp = sendAndRead("SETUP", controlUri, mapOf("Transport" to transport))
            if (resp.statusCode in REDIRECT_CODES) {
                return SetupResult.Redirect(resp.header("location"))
            }
            if (resp.statusCode == 200) {
                captureSession(resp)
                val parsed = RtspProtocol.parseTransport(resp.header("transport") ?: transport)
                return SetupResult.Ready(
                    if (parsed.isTcp) parsed else parsed.copy(isTcp = true, interleavedRtpChannel = 0, interleavedRtcpChannel = 1),
                )
            }
            lastCode = resp.statusCode
            lastReason = resp.reason
            if (resp.statusCode != 461 && resp.statusCode != 400) {
                throw IOException("RTSP SETUP failed: $lastCode $lastReason")
            }
        }

        // Fall back to UDP transport if TCP interleaved is unsupported (461).
        val (rtpSock, rtcpSock) = openUdpPair()
        udpRtpSocket = rtpSock
        udpRtcpSocket = rtcpSock
        val rtpPort = rtpSock.localPort
        val rtcpPort = rtcpSock.localPort
        val udpCandidates = listOf(
            "RTP/AVP;unicast;client_port=$rtpPort-$rtcpPort",
            "MP2T/H2221/UDP;unicast;client_port=$rtpPort-$rtcpPort",
            "MP2T/RTP/UDP;unicast;client_port=$rtpPort-$rtcpPort",
        )
        for (transport in udpCandidates) {
            val resp = sendAndRead("SETUP", controlUri, mapOf("Transport" to transport))
            if (resp.statusCode in REDIRECT_CODES) {
                return SetupResult.Redirect(resp.header("location"))
            }
            if (resp.statusCode == 200) {
                captureSession(resp)
                val parsed = RtspProtocol.parseTransport(resp.header("transport") ?: transport)
                // Send NAT punch-hole dummy packet to server_port if advertised (reuse connected peer IP).
                parsed.serverRtpPort?.let { srvPort ->
                    runCatching {
                        val punch = byteArrayOf(0)
                        val peerAddr = socket?.inetAddress
                        val target = if (peerAddr != null) {
                            InetSocketAddress(peerAddr, srvPort)
                        } else {
                            InetSocketAddress(endpoint.host, srvPort)
                        }
                        rtpSock.send(DatagramPacket(punch, punch.size, target))
                    }
                }
                return SetupResult.Ready(parsed.copy(isTcp = false))
            }
            lastCode = resp.statusCode
            lastReason = resp.reason
        }
        throw IOException("RTSP SETUP failed: $lastCode $lastReason")
    }

    private fun captureSession(resp: RtspProtocol.Response) {
        val parsed = RtspProtocol.parseSession(resp.header("session"))
        sessionId = parsed?.sessionId
        val timeoutSec = parsed?.timeoutSeconds ?: 60
        keepaliveIntervalMs = ((timeoutSec / 2L).coerceIn(15L, 45L)) * 1000L
    }

    private fun openUdpPair(): Pair<DatagramSocket, DatagramSocket> {
        repeat(8) {
            val base = DatagramSocket(0).apply {
                soTimeout = readTimeoutMs
                receiveBufferSize = 1024 * 1024
            }
            val port = base.localPort
            if (port % 2 == 0) {
                val rtcp = runCatching { DatagramSocket(port + 1) }.getOrNull()
                if (rtcp != null) return base to rtcp
            }
            runCatching { base.close() }
        }
        val rtp = DatagramSocket(0).apply { soTimeout = readTimeoutMs; receiveBufferSize = 1024 * 1024 }
        val rtcp = DatagramSocket(0)
        return rtp to rtcp
    }

    /** Returns number of MPEG-TS bytes read, or `-1` on end of stream. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pendingLength > 0) {
            return drainPending(buffer, offset, length)
        }
        maybeSendKeepalive()
        while (pendingLength == 0) {
            val ok = if (isTcpInterleaved) readNextTcpFrame() else readNextUdpDatagram()
            if (!ok) return -1
        }
        return drainPending(buffer, offset, length)
    }

    private fun drainPending(buffer: ByteArray, offset: Int, length: Int): Int {
        val take = minOf(length, pendingLength)
        System.arraycopy(pendingPayload, pendingOffset, buffer, offset, take)
        pendingOffset += take
        pendingLength -= take
        return take
    }

    private fun readNextTcpFrame(): Boolean {
        val inp = input ?: return false
        while (true) {
            val first = inp.read()
            if (first < 0) return false
            if (first == '$'.code) {
                val ch = inp.read()
                val hi = inp.read()
                val lo = inp.read()
                if (ch < 0 || hi < 0 || lo < 0) return false
                val frameLen = (hi shl 8) or lo
                if (frameLen > packetScratch.size) {
                    packetScratch = ByteArray(frameLen)
                }
                if (!readFully(inp, packetScratch, 0, frameLen)) return false
                if (ch != rtpChannel || frameLen == 0) continue
                if (extractMediaPayload(frameLen)) return true
            } else if (first == 'R'.code || first == 'A'.code || first == 'S'.code || first == 'G'.code || first == 'O'.code) {
                // Consume an interleaved RTSP response (e.g. reply to GET_PARAMETER keepalive) or server request.
                if (consumeInterleavedControlMessage(inp, first)) {
                    // Server signaled End-of-Stream (2101).
                    return false
                }
            }
        }
    }

    private fun readNextUdpDatagram(): Boolean {
        val sock = udpRtpSocket ?: return false
        val pkt = DatagramPacket(packetScratch, packetScratch.size)
        while (true) {
            try {
                sock.receive(pkt)
            } catch (e: SocketTimeoutException) {
                throw e
            }
            val len = pkt.length
            if (len <= 0) continue
            if (extractMediaPayload(len)) return true
        }
    }

    private fun extractMediaPayload(frameLen: Int): Boolean {
        if (isRawMp2t) {
            pendingPayload = packetScratch
            pendingOffset = 0
            pendingLength = frameLen
            return true
        }
        val packed = RtpPacketParser.extractPayloadPacked(packetScratch, frameLen)
        val payloadLen = packed.toInt()
        if (payloadLen <= 0) return false
        val payloadOff = (packed ushr 32).toInt()
        pendingPayload = packetScratch
        pendingOffset = payloadOff
        pendingLength = payloadLen
        return true
    }

    private fun authHeaderFor(method: String, uri: String): String? {
        val challenge = authChallenge ?: return null
        val userInfo = authUserInfo ?: return null
        return RtspProtocol.buildAuthorization(challenge, userInfo, method, uri)
    }

    private fun maybeSendKeepalive() {
        val sid = sessionId ?: return
        val now = nowMs()
        if (now - lastKeepaliveAt < keepaliveIntervalMs) return
        lastKeepaliveAt = now
        val out = output ?: return
        runCatching {
            val headers = LinkedHashMap<String, String>()
            headers["Session"] = sid
            authHeaderFor("GET_PARAMETER", sessionUri)?.let { headers["Authorization"] = it }
            synchronized(writeLock) {
                val activeOut = output ?: return@synchronized
                val req = RtspProtocol.buildRequest("GET_PARAMETER", sessionUri, ++cseq, userAgent, headers)
                activeOut.write(req.toByteArray(Charsets.UTF_8))
                activeOut.flush()
            }
            if (!isTcpInterleaved) {
                val inp = input
                if (inp != null) {
                    val avail = inp.available()
                    if (avail > 0) inp.skip(avail.toLong())
                }
            }
        }
    }

    private fun connect(endpoint: RtspProtocol.Endpoint) {
        closeInternal(sendTeardown = false)
        closed = false
        val candidates = runCatching {
            NetUtil.dualStackDns.lookup(endpoint.host)
        }.getOrElse {
            runCatching { NetUtil.orderForConnect(InetAddress.getAllByName(endpoint.host).toList()) }.getOrNull().orEmpty()
        }
        val rawSock = if (candidates.isNotEmpty()) {
            val perAttemptTimeout = if (candidates.size > 1) minOf(connectTimeoutMs, 3_000) else connectTimeoutMs
            var connected: Socket? = null
            var lastError: IOException? = null
            for (addr in candidates) {
                if (closed || Thread.currentThread().isInterrupted) {
                    throw IOException("RTSP connect canceled")
                }
                val attempt = Socket()
                connectingSocket = attempt
                try {
                    attempt.connect(InetSocketAddress(addr, endpoint.port), perAttemptTimeout)
                    if (closed) {
                        runCatching { attempt.close() }
                        throw IOException("RTSP closed during connect")
                    }
                    NetUtil.noteConnectSucceeded(addr)
                    connected = attempt
                    break
                } catch (e: IOException) {
                    runCatching { attempt.close() }
                    if (!closed && !Thread.currentThread().isInterrupted) {
                        NetUtil.noteConnectFailed(addr)
                    }
                    lastError = e
                } finally {
                    if (connectingSocket === attempt) connectingSocket = null
                }
            }
            connected ?: throw (lastError ?: IOException("RTSP connect failed: ${endpoint.host}:${endpoint.port}"))
        } else {
            val attempt = Socket()
            connectingSocket = attempt
            try {
                attempt.connect(InetSocketAddress(endpoint.host, endpoint.port), connectTimeoutMs)
                if (closed) {
                    runCatching { attempt.close() }
                    throw IOException("RTSP closed during connect")
                }
                attempt
            } finally {
                if (connectingSocket === attempt) connectingSocket = null
            }
        }
        val sock = if (endpoint.scheme.equals("rtsps", ignoreCase = true)) {
            (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory)
                .createSocket(rawSock, endpoint.host, endpoint.port, true)
        } else {
            rawSock
        }
        sock.soTimeout = readTimeoutMs
        sock.tcpNoDelay = true
        sock.receiveBufferSize = 1024 * 1024
        socket = sock
        input = BufferedInputStream(sock.getInputStream(), 65_536)
        output = sock.getOutputStream()
    }

    private fun sendAndRead(
        method: String,
        uri: String,
        extraHeaders: Map<String, String> = emptyMap(),
        allowAuthRetry: Boolean = true,
    ): RtspProtocol.Response {
        val out = output ?: throw IOException("RTSP socket not connected")
        val inp = input ?: throw IOException("RTSP socket not connected")
        val headers = LinkedHashMap(extraHeaders)
        authHeaderFor(method, uri)?.let { headers.putIfAbsent("Authorization", it) }
        synchronized(writeLock) {
            val req = RtspProtocol.buildRequest(method, uri, ++cseq, userAgent, headers)
            out.write(req.toByteArray(Charsets.UTF_8))
            out.flush()
        }

        // Skip any stray interleaved '$' frames while reading an RTSP response.
        while (true) {
            val first = inp.read()
            if (first < 0) throw IOException("RTSP server closed connection during $method")
            if (first == '$'.code) {
                val ch = inp.read()
                val hi = inp.read()
                val lo = inp.read()
                if (ch < 0 || hi < 0 || lo < 0) throw IOException("Truncated interleaved frame during $method")
                val frameLen = (hi shl 8) or lo
                if (frameLen > packetScratch.size) packetScratch = ByteArray(frameLen)
                if (!readFully(inp, packetScratch, 0, frameLen)) {
                    throw IOException("Truncated interleaved frame payload during $method")
                }
                continue
            }
            val resp = consumeRtspMessage(inp, first)
                ?: throw IOException("Malformed RTSP response during $method")
            if (resp.statusCode == 401 && allowAuthRetry && authUserInfo != null) {
                val challenge = resp.header("www-authenticate")
                if (!challenge.isNullOrBlank()) {
                    authChallenge = challenge
                    if (authHeaderFor(method, uri) != null) {
                        return sendAndRead(method, uri, extraHeaders, allowAuthRetry = false)
                    }
                }
            }
            return resp
        }
    }

    /** Consumes an RTSP message on the interleaved stream; returns `true` if server sent EOS (`2101`). */
    private fun consumeInterleavedControlMessage(inp: BufferedInputStream, firstByte: Int): Boolean {
        val lines = readHeaderLines(inp, firstByte)
        val firstLine = lines.firstOrNull().orEmpty()
        val parsed = RtspProtocol.parseStatusAndHeaders(lines)
        val headers = parsed?.headers ?: parseLooseHeaders(lines)
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 256 * 1024) ?: 0
        if (contentLength > 0) {
            val skip = ByteArray(contentLength)
            readFully(inp, skip, 0, contentLength)
        }
        val notice = headers["x-notice"] ?: headers["notice"]
        val isEos = (firstLine.startsWith("ANNOUNCE", ignoreCase = true) ||
            firstLine.startsWith("SET_PARAMETER", ignoreCase = true)) &&
            notice != null && notice.trimStart().startsWith("2101")
        if (!isEos && (firstLine.startsWith("OPTIONS", ignoreCase = true) ||
                firstLine.startsWith("GET_PARAMETER", ignoreCase = true))
        ) {
            val reqCseq = headers["cseq"]?.trim()
            if (!reqCseq.isNullOrEmpty()) {
                val reply = buildString(96) {
                    append("RTSP/1.0 200 OK\r\nCSeq: ").append(reqCseq).append("\r\n")
                    sessionId?.let { append("Session: ").append(it).append("\r\n") }
                    append("\r\n")
                }
                runCatching {
                    synchronized(writeLock) {
                        val activeOut = output ?: return@synchronized
                        activeOut.write(reply.toByteArray(Charsets.UTF_8))
                        activeOut.flush()
                    }
                }
            }
        }
        return isEos
    }

    private fun consumeRtspMessage(inp: BufferedInputStream, firstByte: Int): RtspProtocol.Response? {
        val lines = readHeaderLines(inp, firstByte)
        val parsed = RtspProtocol.parseStatusAndHeaders(lines)
        val contentLength = parsed?.header("content-length")?.toIntOrNull()?.coerceIn(0, 256 * 1024) ?: 0
        val body = if (contentLength > 0) {
            val bodyBytes = ByteArray(contentLength)
            if (readFully(inp, bodyBytes, 0, contentLength)) String(bodyBytes, Charsets.UTF_8) else ""
        } else ""
        return parsed?.copy(body = body)
    }

    private fun readHeaderLines(inp: BufferedInputStream, firstByte: Int): List<String> {
        val lines = ArrayList<String>(16)
        val sb = StringBuilder(128)
        sb.append(firstByte.toChar())
        while (true) {
            val b = inp.read()
            if (b < 0) break
            if (b == '\n'.code) {
                val line = sb.toString().trimEnd('\r')
                sb.setLength(0)
                if (line.isEmpty()) break
                lines.add(line)
                if (lines.size > 64) break
            } else {
                if (sb.length >= MAX_HEADER_LINE_BYTES) {
                    throw IOException("RTSP header line exceeds $MAX_HEADER_LINE_BYTES bytes")
                }
                sb.append(b.toChar())
            }
        }
        return lines
    }

    private fun parseLooseHeaders(lines: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            map[line.substring(0, colon).trim().lowercase(java.util.Locale.US)] = line.substring(colon + 1).trim()
        }
        return map
    }

    private fun readFully(inp: BufferedInputStream, buf: ByteArray, off: Int, len: Int): Boolean {
        var read = 0
        while (read < len) {
            val n = inp.read(buf, off + read, len - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    fun close() {
        closed = true
        runCatching { connectingSocket?.close() }
        connectingSocket = null
        closeInternal(sendTeardown = true)
        resolvedUri = null
    }

    private fun closeInternal(sendTeardown: Boolean) {
        val out = output
        val sid = sessionId
        val sockToClose = socket
        val inpToClose = input
        val rtpToClose = udpRtpSocket
        val rtcpToClose = udpRtcpSocket
        val teardownReq = if (sendTeardown && out != null && sid != null) {
            val headers = LinkedHashMap<String, String>()
            headers["Session"] = sid
            authHeaderFor("TEARDOWN", sessionUri)?.let { headers["Authorization"] = it }
            synchronized(writeLock) {
                RtspProtocol.buildRequest("TEARDOWN", sessionUri, ++cseq, userAgent, headers)
            }
        } else null
        sessionId = null
        pendingLength = 0
        pendingOffset = 0
        input = null
        output = null
        socket = null
        udpRtpSocket = null
        udpRtcpSocket = null
        runCatching { rtpToClose?.close() }
        runCatching { rtcpToClose?.close() }

        if (teardownReq != null && out != null && sockToClose != null) {
            val t = Thread({
                try {
                    runCatching { sockToClose.soTimeout = TEARDOWN_TIMEOUT_MS }
                    runCatching {
                        synchronized(writeLock) {
                            out.write(teardownReq.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                    }
                } finally {
                    runCatching { inpToClose?.close() }
                    runCatching { out.close() }
                    runCatching { sockToClose.close() }
                }
            }, "iqtv-rtsp-teardown").apply { isDaemon = true }
            t.start()
            runCatching { t.join(TEARDOWN_JOIN_MS) }
            if (t.isAlive) {
                runCatching { sockToClose.close() }
            }
        } else {
            runCatching { inpToClose?.close() }
            runCatching { out?.close() }
            runCatching { sockToClose?.close() }
        }
    }

    companion object {
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        private const val DEFAULT_READ_TIMEOUT_MS = 10_000
        private const val TEARDOWN_TIMEOUT_MS = 800
        private const val TEARDOWN_JOIN_MS = 40L
        private const val MAX_HEADER_LINE_BYTES = 4096
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307)
        private val RANGE_REJECT_CODES = setOf(400, 455, 456, 457)
    }
}

/**
 * Media3 [BaseDataSource] wrapper around [RtspTsClient] for Chinese IPTV RTSP MPEG-TS live
 * (`PLTV`) and catch-up (`TVOD?playseek=...`) playback.
 */
@UnstableApi
internal class RtspTsDataSource(
    userAgent: String = HttpStreamAddress.DEFAULT_USER_AGENT,
    connectTimeoutMs: Int = 8_000,
    readTimeoutMs: Int = 10_000,
) : BaseDataSource(/* isNetwork = */ true) {

    private val client = RtspTsClient(
        userAgent = userAgent,
        connectTimeoutMs = connectTimeoutMs,
        readTimeoutMs = readTimeoutMs,
        onLog = { msg -> runCatching { Log.i(TAG, msg) } },
    )
    @Volatile private var currentUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        client.open(dataSpec.uri.toString())
        currentUri = client.resolvedUri?.let { Uri.parse(it) } ?: dataSpec.uri
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = client.read(buffer, offset, length)
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (n > 0) bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        val hadConnection = client.hasActiveConnection
        client.close()
        currentUri = null
        if (hadConnection) transferEnded()
    }

    private companion object {
        private const val TAG = "IQTV-RTSP"
    }
}
