package tv.iqtvlite.app

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RtspProtocolTest {

    @Test
    fun parsesChinaIptvSmilAndQueryEndpoints() {
        val url = "rtsp://115.233.40.137/TVOD/88888913/224/3221228078/10000100000000060000000002460690_0.smil?playseek=20261215120000-20261215130000"
        val ep = RtspProtocol.parseEndpoint(url)
        assertNotNull(ep)
        assertEquals("rtsp", ep!!.scheme)
        assertEquals("115.233.40.137", ep.host)
        assertEquals(554, ep.port)
        assertEquals(url, ep.requestUri)
    }

    @Test
    fun detectsMp2tSdpAndResolvesRelativeControlUri() {
        val sdp = """
            v=0
            o=- 12345 1 IN IP4 115.233.40.137
            s=PLTV
            t=0 0
            a=control:*
            m=video 0 RTP/AVP 33
            a=rtpmap:33 MP2T/90000
            a=control:trackID=1
            a=range:npt=0-3600.000
        """.trimIndent()
        val info = RtspProtocol.parseSdp(
            sdp = sdp,
            contentBaseHeader = "rtsp://115.233.40.137/PLTV/live.smil/",
            requestUri = "rtsp://115.233.40.137/PLTV/live.smil",
        )
        assertTrue(info.isMp2t)
        assertEquals("rtsp://115.233.40.137/PLTV/live.smil/trackID=1", info.controlUri)
        assertEquals(3600.0, info.durationSeconds!!, 0.01)
    }

    @Test
    fun detectsElementaryH264SdpAsNonMp2t() {
        val sdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:track1
            m=audio 0 RTP/AVP 97
            a=rtpmap:97 mpeg4-generic/48000/2
            a=control:track2
        """.trimIndent()
        val info = RtspProtocol.parseSdp(sdp, null, "rtsp://192.168.1.10:554/stream1")
        assertFalse(info.isMp2t)
    }

    @Test
    fun parsesSessionTimeoutAndInterleavedTransportAndRedirects() {
        val session = RtspProtocol.parseSession("4F2A91B0;timeout=45")
        assertEquals("4F2A91B0", session!!.sessionId)
        assertEquals(45, session.timeoutSeconds)

        val transport = RtspProtocol.parseTransport("RTP/AVP/TCP;unicast;interleaved=2-3")
        assertTrue(transport.isTcp)
        assertEquals(2, transport.interleavedRtpChannel)
        assertEquals(3, transport.interleavedRtcpChannel)

        assertEquals(
            "rtsp://10.0.0.2:5540/PLTV/live.smil?token=abc",
            RtspProtocol.resolveRedirect("rtsp://10.0.0.1/PLTV/live.smil", "rtsp://10.0.0.2:5540/PLTV/live.smil?token=abc"),
        )
    }

    @Test
    fun buildsBasicAndDigestAuthorizationHeaders() {
        val basic = RtspProtocol.buildAuthorization("Basic realm=\"iptv\"", "admin:1234", "DESCRIBE", "rtsp://h/s")
        assertEquals("Basic YWRtaW46MTIzNA==", basic)

        val digest = RtspProtocol.buildAuthorization(
            "Digest realm=\"Huawei\", nonce=\"abcdef123456\"",
            "user:pass",
            "DESCRIBE",
            "rtsp://h/s",
        )
        assertNotNull(digest)
        assertTrue(digest!!.startsWith("Digest username=\"user\", realm=\"Huawei\", nonce=\"abcdef123456\", uri=\"rtsp://h/s\", response=\""))
    }

    @Test
    fun loopbackRtspClientHandles302RedirectRtpMp2tAndTeardown() {
        val tsPacket1 = ByteArray(188) { idx -> if (idx == 0) 0x47 else (idx and 0x7F).toByte() }
        val tsPacket2 = ByteArray(188) { idx -> if (idx == 0) 0x47 else ((idx + 31) and 0x7F).toByte() }
        val expectedTs = tsPacket1 + tsPacket2
        val rtpHeader = byteArrayOf(
            0x80.toByte(), 33, 0x00, 0x01, // V=2, PT=33 (MP2T), seq=1
            0x00, 0x00, 0x03, 0x84.toByte(), // timestamp
            0x12, 0x34, 0x56, 0x78, // SSRC
        )
        val rtpFrame = rtpHeader + expectedTs
        val methodsSeen = CopyOnWriteArrayList<String>()
        val teardownSeen = CountDownLatch(1)

        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { mediaServer ->
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { redirectServer ->
                val targetUrl = "rtsp://127.0.0.1:${mediaServer.localPort}/TVOD/chan/1_0.smil?playseek=20261215120000-20261215130000"
                val redirectThread = thread(isDaemon = true) {
                    redirectServer.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val req = readRtspRequest(reader)
                        methodsSeen.add("R:${req.first}")
                        val resp = "RTSP/1.0 302 Moved Temporarily\r\nCSeq: 1\r\nLocation: $targetUrl\r\n\r\n"
                        sock.getOutputStream().write(resp.toByteArray())
                        sock.getOutputStream().flush()
                    }
                }

                val mediaThread = thread(isDaemon = true) {
                    mediaServer.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val out = sock.getOutputStream()
                        // 1. DESCRIBE
                        val describe = readRtspRequest(reader)
                        methodsSeen.add(describe.first)
                        val sdp = "v=0\r\nm=video 0 RTP/AVP 33\r\na=rtpmap:33 MP2T/90000\r\na=control:trackID=1\r\n"
                        out.write(
                            ("RTSP/1.0 200 OK\r\nCSeq: 1\r\nContent-Type: application/sdp\r\n" +
                                "Content-Length: ${sdp.length}\r\n\r\n$sdp").toByteArray(),
                        )
                        out.flush()

                        // 2. SETUP
                        val setup = readRtspRequest(reader)
                        methodsSeen.add(setup.first)
                        out.write(
                            ("RTSP/1.0 200 OK\r\nCSeq: 2\r\nSession: SESS99;timeout=30\r\n" +
                                "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n").toByteArray(),
                        )
                        out.flush()

                        // 3. PLAY (TVOD should include Range)
                        val play = readRtspRequest(reader)
                        methodsSeen.add(play.first)
                        assertTrue("Expected Range header on TVOD PLAY", play.second.any { it.startsWith("Range:", true) })
                        out.write("RTSP/1.0 200 OK\r\nCSeq: 3\r\nSession: SESS99\r\n\r\n".toByteArray())
                        // Interleaved keepalive/info reply before RTP media
                        out.write("RTSP/1.0 200 OK\r\nCSeq: 99\r\n\r\n".toByteArray())
                        // Interleaved RTP packet on channel 0
                        out.write(byteArrayOf('$'.code.toByte(), 0, (rtpFrame.size ushr 8).toByte(), rtpFrame.size.toByte()))
                        out.write(rtpFrame)
                        // Server EOS notice
                        out.write("ANNOUNCE $targetUrl RTSP/1.0\r\nCSeq: 100\r\nx-notice: 2101 \"End-of-Stream Reached\"\r\n\r\n".toByteArray())
                        out.flush()

                        // 4. TEARDOWN
                        val td = readRtspRequest(reader)
                        if (td.first.startsWith("TEARDOWN")) teardownSeen.countDown()
                    }
                }

                val client = RtspTsClient(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)
                try {
                    client.open("rtsp://127.0.0.1:${redirectServer.localPort}/TVOD/entry.smil?playseek=20261215120000-20261215130000")
                    assertEquals(targetUrl, client.resolvedUri)
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(128)
                    while (true) {
                        val n = client.read(buf, 0, buf.size)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    assertArrayEquals(expectedTs, out.toByteArray())
                } finally {
                    client.close()
                }
                assertTrue("Expected TEARDOWN on close", teardownSeen.await(2, TimeUnit.SECONDS))
                redirectThread.join(2_000)
                mediaThread.join(2_000)
                assertTrue(methodsSeen.any { it.startsWith("R:DESCRIBE") })
                assertTrue(methodsSeen.any { it.startsWith("SETUP") })
                assertTrue(methodsSeen.any { it.startsWith("PLAY") })
            }
        }
    }

    @Test
    fun loopbackRtspClientHandlesRawMp2tTcpWithoutStrippingPayloadBytes() {
        // First byte 0x80 looks like RTP v2 if misparsed, proving raw MP2T/TCP bypasses RTP stripping.
        val rawPayload = ByteArray(64) { idx -> if (idx == 0) 0x80.toByte() else (idx + 10).toByte() }
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val t = thread(isDaemon = true) {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val out = sock.getOutputStream()
                    // DESCRIBE
                    readRtspRequest(reader)
                    val sdp = "v=0\r\nm=video 0 MP2T/TCP 33\r\na=control:*\r\n"
                    out.write("RTSP/1.0 200 OK\r\nCSeq: 1\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp".toByteArray())
                    out.flush()
                    // Reject RTP/AVP/TCP and MP2T/RTP/TCP with 461, accept MP2T/TCP
                    var cseq = 2
                    while (true) {
                        val setup = readRtspRequest(reader)
                        val transport = setup.second.firstOrNull { it.startsWith("Transport:", true) }.orEmpty()
                        if (transport.contains("MP2T/TCP", ignoreCase = true) && !transport.contains("RTP", ignoreCase = true)) {
                            out.write(
                                ("RTSP/1.0 200 OK\r\nCSeq: ${cseq++}\r\nSession: RAW1\r\n" +
                                    "Transport: MP2T/TCP;unicast;interleaved=0-1\r\n\r\n").toByteArray(),
                            )
                            out.flush()
                            break
                        } else {
                            out.write("RTSP/1.0 461 Unsupported Transport\r\nCSeq: ${cseq++}\r\n\r\n".toByteArray())
                            out.flush()
                        }
                    }
                    // Live PLTV PLAY should omit Range
                    val play = readRtspRequest(reader)
                    assertFalse("Live PLTV PLAY should omit Range", play.second.any { it.startsWith("Range:", true) })
                    out.write("RTSP/1.0 200 OK\r\nCSeq: ${cseq++}\r\nSession: RAW1\r\n\r\n".toByteArray())
                    out.write(byteArrayOf('$'.code.toByte(), 0, 0, rawPayload.size.toByte()))
                    out.write(rawPayload)
                    out.flush()
                }
            }

            val client = RtspTsClient(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)
            try {
                client.open("rtsp://127.0.0.1:${server.localPort}/PLTV/live.smil")
                val buf = ByteArray(128)
                val n = client.read(buf, 0, buf.size)
                assertEquals(rawPayload.size, n)
                assertArrayEquals(rawPayload, buf.copyOf(n))
            } finally {
                client.close()
            }
            t.join(2_000)
        }
    }

    @Test
    fun loopbackRtspClientThrowsElementaryFallbackForH264Sdp() {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val url = "rtsp://127.0.0.1:${server.localPort}/camera1"
            val t = thread(isDaemon = true) {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    readRtspRequest(reader)
                    val sdp = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=control:track1\r\n"
                    sock.getOutputStream().write(
                        "RTSP/1.0 200 OK\r\nCSeq: 1\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp".toByteArray(),
                    )
                    sock.getOutputStream().flush()
                }
            }
            val client = RtspTsClient(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)
            try {
                client.open(url)
                fail("Expected RtspElementaryFallbackException")
            } catch (e: RtspElementaryFallbackException) {
                assertEquals(url, e.resolvedUri)
            } finally {
                client.close()
            }
            t.join(2_000)
        }
    }

    @Test
    fun loopbackRtspClientRecomputesDigestPerMethodAndUri() {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val observedAuth = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
            val url = "rtsp://alice:secret@127.0.0.1:${server.localPort}/live/ch1"
            val t = thread(isDaemon = true) {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val out = sock.getOutputStream()
                    val challenge = "Digest realm=\"iptv\", nonce=\"abc123\""
                    // 1. Unauthenticated DESCRIBE -> 401
                    readRtspRequest(reader)
                    out.write("RTSP/1.0 401 Unauthorized\r\nCSeq: 1\r\nWWW-Authenticate: $challenge\r\n\r\n".toByteArray())
                    out.flush()
                    // 2. Authenticated DESCRIBE -> 200 SDP
                    val (dLine, dHdrs) = readRtspRequest(reader)
                    observedAuth.add(dLine to dHdrs.firstOrNull { it.startsWith("Authorization:", true) }.orEmpty())
                    val sdp = "v=0\r\nm=video 0 RTP/AVP 33\r\na=control:track1\r\n"
                    out.write("RTSP/1.0 200 OK\r\nCSeq: 2\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp".toByteArray())
                    out.flush()
                    // 3. SETUP -> 200
                    val (sLine, sHdrs) = readRtspRequest(reader)
                    observedAuth.add(sLine to sHdrs.firstOrNull { it.startsWith("Authorization:", true) }.orEmpty())
                    out.write("RTSP/1.0 200 OK\r\nCSeq: 3\r\nSession: S99\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n".toByteArray())
                    out.flush()
                    // 4. PLAY -> 200
                    val (pLine, pHdrs) = readRtspRequest(reader)
                    observedAuth.add(pLine to pHdrs.firstOrNull { it.startsWith("Authorization:", true) }.orEmpty())
                    out.write("RTSP/1.0 200 OK\r\nCSeq: 4\r\nSession: S99\r\n\r\n".toByteArray())
                    out.flush()
                    // 5. TEARDOWN
                    val (tdLine, tdHdrs) = readRtspRequest(reader)
                    observedAuth.add(tdLine to tdHdrs.firstOrNull { it.startsWith("Authorization:", true) }.orEmpty())
                }
            }
            val client = RtspTsClient(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)
            client.open(url)
            client.close()
            t.join(2_000)
            assertEquals(4, observedAuth.size)
            val describeAuth = observedAuth[0].second
            val setupAuth = observedAuth[1].second
            val playAuth = observedAuth[2].second
            val teardownAuth = observedAuth[3].second
            assertTrue(describeAuth.contains("Digest "))
            assertTrue(setupAuth.contains("track1"))
            org.junit.Assert.assertNotEquals("SETUP must recompute Digest HA2 for SETUP+controlUri", describeAuth, setupAuth)
            org.junit.Assert.assertNotEquals("PLAY must recompute Digest HA2 for PLAY", describeAuth, playAuth)
            org.junit.Assert.assertNotEquals("TEARDOWN must recompute Digest HA2 for TEARDOWN", playAuth, teardownAuth)
        }
    }

    @Test
    fun buildsDigestAuthWithQopAuthAndOpaqueWhenAdvertised() {
        val qopHeader = RtspProtocol.buildAuthorization(
            "Digest realm=\"MediaMTX\", nonce=\"nonce999\", qop=\"auth,auth-int\", opaque=\"op123\"",
            "alice:secret",
            "DESCRIBE",
            "rtsp://10.0.0.1/live",
        )
        assertNotNull(qopHeader)
        assertTrue(qopHeader!!.contains("qop=auth"))
        assertTrue(qopHeader.contains("nc=00000001"))
        assertTrue(qopHeader.contains("cnonce=\""))
        assertTrue(qopHeader.contains("opaque=\"op123\""))
    }

    @Test
    fun parseSdpPrefersMp2tMediaControlOverEarlierNonMp2tTrack() {
        val sdp = """
            v=0
            m=application 0 RTP/AVP 107
            a=rtpmap:107 vnd.onvif.metadata/90000
            a=control:trackMeta
            m=video 0 RTP/AVP 33
            a=rtpmap:33 MP2T/90000
            a=control:trackVideo
        """.trimIndent()
        val info = RtspProtocol.parseSdp(sdp, "rtsp://10.0.0.1/live/", "rtsp://10.0.0.1/live")
        assertTrue(info.isMp2t)
        assertEquals("rtsp://10.0.0.1/live/trackVideo", info.controlUri)
    }

    @Test
    fun loopbackRtspClientReplies200OkToServerOptionsKeepaliveAndRejectsOversizedHeader() {
        val tsPacket = ByteArray(188) { idx -> if (idx == 0) 0x47 else (idx and 0x7F).toByte() }
        val rtpHeader = byteArrayOf(0x80.toByte(), 33, 0x00, 0x01, 0, 0, 0, 1, 1, 2, 3, 4)
        val rtpFrame = rtpHeader + tsPacket
        val optionsReplySeen = CountDownLatch(1)
        val optionsReplyCseq = java.util.concurrent.atomic.AtomicReference<String>("")

        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val t = thread(isDaemon = true) {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val out = sock.getOutputStream()
                    readRtspRequest(reader) // DESCRIBE
                    val sdp = "v=0\r\nm=video 0 RTP/AVP 33\r\na=control:track1\r\n"
                    out.write("RTSP/1.0 200 OK\r\nCSeq: 1\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp".toByteArray())
                    out.flush()
                    readRtspRequest(reader) // SETUP
                    out.write("RTSP/1.0 200 OK\r\nCSeq: 2\r\nSession: K77\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n".toByteArray())
                    out.flush()
                    readRtspRequest(reader) // PLAY
                    out.write("RTSP/1.0 200 OK\r\nCSeq: 3\r\nSession: K77\r\n\r\n".toByteArray())
                    // Server-initiated keepalive OPTIONS followed by media frame
                    out.write("OPTIONS * RTSP/1.0\r\nCSeq: 55\r\nSession: K77\r\n\r\n".toByteArray())
                    out.write(byteArrayOf('$'.code.toByte(), 0, (rtpFrame.size ushr 8).toByte(), rtpFrame.size.toByte()))
                    out.write(rtpFrame)
                    out.flush()
                    val reply = readRtspRequest(reader)
                    if (reply.first.startsWith("RTSP/1.0 200")) {
                        optionsReplyCseq.set(reply.second.firstOrNull { it.startsWith("CSeq:", true) }.orEmpty())
                        optionsReplySeen.countDown()
                    }
                }
            }
            val client = RtspTsClient(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)
            try {
                client.open("rtsp://127.0.0.1:${server.localPort}/PLTV/live.smil")
                val buf = ByteArray(256)
                val n = client.read(buf, 0, buf.size)
                assertEquals(tsPacket.size, n)
                assertArrayEquals(tsPacket, buf.copyOf(n))
            } finally {
                client.close()
            }
            assertTrue("Expected 200 OK reply to server OPTIONS keepalive", optionsReplySeen.await(2, TimeUnit.SECONDS))
            assertEquals("CSeq: 55", optionsReplyCseq.get())
            t.join(2_000)
        }

        // Oversized RTSP header line (>4 KiB) must fail fast with IOException instead of growing unboundedly.
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { badServer ->
            val t = thread(isDaemon = true) {
                badServer.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    readRtspRequest(reader)
                    val hugeLine = "RTSP/1.0 200 OK\r\nX-Junk: " + "A".repeat(5000) + "\r\n\r\n"
                    runCatching {
                        sock.getOutputStream().write(hugeLine.toByteArray())
                        sock.getOutputStream().flush()
                    }
                }
            }
            val client = RtspTsClient(connectTimeoutMs = 3_000, readTimeoutMs = 3_000)
            try {
                client.open("rtsp://127.0.0.1:${badServer.localPort}/PLTV/bad.smil")
                fail("Expected IOException for oversized RTSP header line")
            } catch (e: java.io.IOException) {
                assertTrue(e.message.orEmpty().contains("exceeds"))
            } finally {
                client.close()
            }
            t.join(2_000)
        }
    }

    private fun readRtspRequest(reader: BufferedReader): Pair<String, List<String>> {
        val first = reader.readLine().orEmpty()
        val headers = ArrayList<String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            headers.add(line)
        }
        return first to headers
    }
}
