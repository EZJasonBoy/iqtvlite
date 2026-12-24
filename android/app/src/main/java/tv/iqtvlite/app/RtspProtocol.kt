package tv.iqtvlite.app

import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

/**
 * Pure Kotlin RFC 2326 RTSP protocol parser and request builder (Android-free, unit-tested).
 *
 * Specifically handles Chinese IPTV RTSP servers (Huawei / ZTE / FiberHome PLTV & TVOD `.smil`
 * streams) that deliver MPEG-2 Transport Stream (`MP2T`, RTP PT 33 or `MP2T/TCP`) and commonly
 * return `302 Moved Temporarily` redirects.
 */
internal object RtspProtocol {

    data class Endpoint(
        val rawUri: String,
        val scheme: String,
        val host: String,
        val port: Int,
        val userInfo: String?,
        /** Request URI without userinfo credentials (RFC 2326). */
        val requestUri: String,
    )

    data class Response(
        val statusCode: Int,
        val reason: String,
        val headers: Map<String, String>, // lowercased keys
        val body: String,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.US)]
    }

    data class SdpInfo(
        val isMp2t: Boolean,
        val controlUri: String,
        val contentBase: String,
        val durationSeconds: Double?,
        val transportHint: String?,
    )

    data class SessionInfo(
        val sessionId: String,
        val timeoutSeconds: Int,
    )

    data class TransportNegotiated(
        val isTcp: Boolean,
        val interleavedRtpChannel: Int,
        val interleavedRtcpChannel: Int,
        val serverRtpPort: Int?,
        /** True when negotiated transport carries raw MPEG-TS without an RFC 2250 RTP header (e.g. MP2T/TCP). */
        val isRawMp2t: Boolean = false,
    )

    fun parseEndpoint(rawUri: String): Endpoint? {
        val trimmed = rawUri.substringBefore('|').trim()
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "rtsp" && scheme != "rtsps") return null
        val rawHost = parsed.host?.takeIf { it.isNotBlank() } ?: return null
        val host = rawHost.trimStart('[').trimEnd(']')
        val port = if (parsed.port > 0) parsed.port else if (scheme == "rtsps") 322 else 554
        val authorityHost = if (host.contains(':')) "[$host]" else host
        val portSuffix = if ((scheme == "rtsp" && port == 554) || (scheme == "rtsps" && port == 322)) "" else ":$port"
        val path = parsed.rawPath?.ifEmpty { "/" } ?: "/"
        val query = parsed.rawQuery?.let { "?$it" }.orEmpty()
        val cleanUri = "$scheme://$authorityHost$portSuffix$path$query"
        return Endpoint(
            rawUri = trimmed,
            scheme = scheme,
            host = host,
            port = port,
            userInfo = parsed.rawUserInfo,
            requestUri = cleanUri,
        )
    }

    fun resolveRedirect(currentUri: String, location: String): String? {
        val loc = location.trim()
        if (loc.isEmpty()) return null
        return runCatching {
            val resolved = URI(currentUri).resolve(loc).toString()
            if (resolved.startsWith("rtsp://", true) || resolved.startsWith("rtsps://", true)) resolved else null
        }.getOrNull()
    }

    fun buildRequest(
        method: String,
        uri: String,
        cseq: Int,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String {
        val sb = StringBuilder(256)
        sb.append(method).append(' ').append(uri).append(" RTSP/1.0\r\n")
        sb.append("CSeq: ").append(cseq).append("\r\n")
        if (userAgent.isNotBlank()) {
            sb.append("User-Agent: ").append(userAgent).append("\r\n")
        }
        for ((k, v) in extraHeaders) {
            if (v.isNotBlank()) sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        return sb.toString()
    }

    fun parseStatusAndHeaders(headerLines: List<String>, body: String = ""): Response? {
        val statusLine = headerLines.firstOrNull()?.trim() ?: return null
        if (!statusLine.startsWith("RTSP/", ignoreCase = true)) return null
        val parts = statusLine.split(' ', limit = 3)
        val code = parts.getOrNull(1)?.toIntOrNull() ?: return null
        val reason = parts.getOrNull(2).orEmpty()
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until headerLines.size) {
            val line = headerLines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase(Locale.US)
            val value = line.substring(colon + 1).trim()
            if (key.isNotEmpty()) headers[key] = value
        }
        return Response(code, reason, headers, body)
    }

    fun parseSession(headerValue: String?): SessionInfo? {
        val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = raw.split(';')
        val id = parts.first().trim().takeIf { it.isNotEmpty() } ?: return null
        var timeout = 60
        for (i in 1 until parts.size) {
            val seg = parts[i].trim()
            if (seg.startsWith("timeout=", ignoreCase = true)) {
                seg.substringAfter('=').trim().toIntOrNull()?.takeIf { it > 0 }?.let { timeout = it }
            }
        }
        return SessionInfo(id, timeout)
    }

    /**
     * Inspects an RTSP `DESCRIBE` SDP payload to determine if the stream carries MPEG-2 Transport
     * Stream (`MP2T` / RTP PT 33) and resolves the track `SETUP` control URI.
     */
    fun parseSdp(sdp: String, contentBaseHeader: String?, requestUri: String): SdpInfo {
        val base = contentBaseHeader?.trim()?.takeIf { it.isNotEmpty() } ?: requestUri
        var inMedia = false
        var currentMediaIsMp2t = false
        var currentMediaControl: String? = null
        var sessionControl: String? = null
        var mediaControl: String? = null
        var mp2tMediaControl: String? = null
        var mp2t = false
        var transportHint: String? = null
        var durationSeconds: Double? = null

        for (rawLine in sdp.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("m=", ignoreCase = true) -> {
                    inMedia = true
                    currentMediaIsMp2t = false
                    currentMediaControl = null
                    // Example: m=video 0 RTP/AVP 33  OR  m=video 0 MP2T/H2221/UDP 33  OR  m=video 0 MP2T/TCP 33
                    val tokens = line.substring(2).trim().split(Regex("\\s+"))
                    val proto = tokens.getOrNull(2).orEmpty().uppercase(Locale.US)
                    val fmts = tokens.drop(3)
                    if (proto.contains("MP2T")) {
                        mp2t = true
                        currentMediaIsMp2t = true
                        transportHint = proto
                    }
                    if ("33" in fmts) {
                        mp2t = true
                        currentMediaIsMp2t = true
                    }
                }
                line.startsWith("a=rtpmap:", ignoreCase = true) -> {
                    // Example: a=rtpmap:33 MP2T/90000
                    val value = line.substringAfter(':').trim()
                    if (value.contains("MP2T", ignoreCase = true) || value.contains("MP2P", ignoreCase = true)) {
                        mp2t = true
                        currentMediaIsMp2t = true
                        if (mp2tMediaControl == null && currentMediaControl != null) {
                            mp2tMediaControl = currentMediaControl
                        }
                    }
                }
                line.startsWith("a=control:", ignoreCase = true) -> {
                    val ctrl = line.substringAfter(':').trim()
                    if (ctrl.isNotEmpty() && ctrl != "*") {
                        if (inMedia) {
                            if (currentMediaControl == null) currentMediaControl = ctrl
                            if (mediaControl == null) mediaControl = ctrl
                            if (currentMediaIsMp2t && mp2tMediaControl == null) mp2tMediaControl = ctrl
                        } else {
                            sessionControl = ctrl
                        }
                    }
                }
                line.startsWith("a=range:", ignoreCase = true) -> {
                    // Example: a=range:npt=0-3600.000
                    val range = line.substringAfter(':').trim()
                    val npt = range.substringAfter("npt=", "").trim()
                    if (npt.contains('-')) {
                        val start = npt.substringBefore('-').trim().toDoubleOrNull()
                        val end = npt.substringAfter('-').trim().toDoubleOrNull()
                        if (start != null && end != null && end > start) {
                            durationSeconds = end - start
                        }
                    }
                }
            }
        }

        val chosenControl = mp2tMediaControl ?: mediaControl ?: sessionControl
        val resolvedControl = resolveControlUri(base, chosenControl)
        return SdpInfo(
            isMp2t = mp2t,
            controlUri = resolvedControl,
            contentBase = base,
            durationSeconds = durationSeconds,
            transportHint = transportHint,
        )
    }

    internal fun resolveControlUri(baseUri: String, control: String?): String {
        val c = control?.trim().orEmpty()
        if (c.isEmpty() || c == "*") return baseUri
        if (c.startsWith("rtsp://", true) || c.startsWith("rtsps://", true)) return c
        val baseNoQuery = baseUri.substringBefore('?')
        val query = if ('?' in baseUri) "?" + baseUri.substringAfter('?') else ""
        val joined = if (c.startsWith("/")) {
            val schemeEnd = baseNoQuery.indexOf("://")
            val hostEnd = if (schemeEnd > 0) baseNoQuery.indexOf('/', schemeEnd + 3) else -1
            val origin = if (hostEnd > 0) baseNoQuery.substring(0, hostEnd) else baseNoQuery
            origin + c
        } else {
            val prefix = if (baseNoQuery.endsWith("/")) baseNoQuery else "$baseNoQuery/"
            prefix + c
        }
        return if ('?' in joined || query.isEmpty()) joined else joined + query
    }

    fun parseTransport(headerValue: String?): TransportNegotiated {
        val raw = headerValue.orEmpty()
        val profile = raw.substringBefore(';').trim().uppercase(Locale.US)
        val isTcp = raw.contains("TCP", ignoreCase = true) || raw.contains("interleaved=", ignoreCase = true)
        val isRawMp2t = profile.contains("MP2T") && !profile.contains("RTP")
        var rtpCh = 0
        var rtcpCh = 1
        var serverRtpPort: Int? = null
        for (part in raw.split(';')) {
            val trimmed = part.trim()
            if (trimmed.startsWith("interleaved=", ignoreCase = true)) {
                val range = trimmed.substringAfter('=')
                val nums = range.split('-')
                nums.getOrNull(0)?.toIntOrNull()?.let { rtpCh = it }
                nums.getOrNull(1)?.toIntOrNull()?.let { rtcpCh = it }
            } else if (trimmed.startsWith("server_port=", ignoreCase = true)) {
                val range = trimmed.substringAfter('=')
                serverRtpPort = range.substringBefore('-').toIntOrNull()
            }
        }
        return TransportNegotiated(isTcp, rtpCh, rtcpCh, serverRtpPort, isRawMp2t)
    }

    fun buildAuthorization(
        wwwAuthenticate: String?,
        userInfo: String?,
        method: String,
        uri: String,
    ): String? {
        val auth = wwwAuthenticate?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val creds = userInfo?.takeIf { it.isNotEmpty() } ?: return null
        val user = creds.substringBefore(':')
        val pass = creds.substringAfter(':', "")
        return when {
            auth.startsWith("Basic", ignoreCase = true) -> {
                val encoded = Base64.getEncoder().encodeToString("$user:$pass".toByteArray(Charsets.UTF_8))
                "Basic $encoded"
            }
            auth.startsWith("Digest", ignoreCase = true) -> {
                val realm = extractAuthParam(auth, "realm") ?: return null
                val nonce = extractAuthParam(auth, "nonce") ?: return null
                val qopRaw = extractAuthParam(auth, "qop")
                val opaque = extractAuthParam(auth, "opaque")
                val ha1 = md5Hex("$user:$realm:$pass")
                val ha2 = md5Hex("$method:$uri")
                val supportsQopAuth = qopRaw?.split(',')?.any { it.trim().equals("auth", ignoreCase = true) } == true
                if (supportsQopAuth) {
                    val nc = "00000001"
                    val cnonce = md5Hex("$nonce:$method:$uri").substring(0, 16)
                    val response = md5Hex("$ha1:$nonce:$nc:$cnonce:auth:$ha2")
                    buildString(220) {
                        append("Digest username=\"").append(user)
                            .append("\", realm=\"").append(realm)
                            .append("\", nonce=\"").append(nonce)
                            .append("\", uri=\"").append(uri)
                            .append("\", qop=auth, nc=").append(nc)
                            .append(", cnonce=\"").append(cnonce)
                            .append("\", response=\"").append(response).append('"')
                        if (!opaque.isNullOrEmpty()) {
                            append(", opaque=\"").append(opaque).append('"')
                        }
                    }
                } else {
                    val response = md5Hex("$ha1:$nonce:$ha2")
                    buildString(180) {
                        append("Digest username=\"").append(user)
                            .append("\", realm=\"").append(realm)
                            .append("\", nonce=\"").append(nonce)
                            .append("\", uri=\"").append(uri)
                            .append("\", response=\"").append(response).append('"')
                        if (!opaque.isNullOrEmpty()) {
                            append(", opaque=\"").append(opaque).append('"')
                        }
                    }
                }
            }
            else -> null
        }
    }

    private fun extractAuthParam(header: String, key: String): String? {
        val regex = Regex("""(?i)\b$key\s*=\s*(?:"([^"]*)"|([^\s,]+))""")
        val m = regex.find(header) ?: return null
        return m.groupValues[1].ifEmpty { m.groupValues[2] }
    }

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) append("%02x".format(Locale.US, b.toInt() and 0xFF))
        }
    }
}
