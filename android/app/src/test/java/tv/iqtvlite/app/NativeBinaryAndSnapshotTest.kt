package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NativeBinaryAndSnapshotTest {

    private fun writeStr(out: ByteArrayOutputStream, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size).array())
        out.write(bytes)
    }

    private fun writeOptStr(out: ByteArrayOutputStream, s: String?) {
        if (s == null) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).array())
        } else {
            writeStr(out, s)
        }
    }

    private fun writeI32(out: ByteArrayOutputStream, v: Int) {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
    }

    private fun writeI64(out: ByteArrayOutputStream, v: Long) {
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
    }

    @Test
    fun decodeM3u_parsesFullBinaryFrameAndDisambiguatesDuplicateIds() {
        val out = ByteArrayOutputStream()
        out.write("IQM1".toByteArray(Charsets.US_ASCII))
        out.write(1) // version
        out.write(1) // ok
        writeI32(out, 1) // epgUrls
        writeStr(out, "https://epg.example/guide.xml.gz")
        writeI32(out, 2) // 2 channels sharing same base id

        // Entry 0: full metadata + 2 urls + custom header + catchupDays
        writeI64(out, 1001L)
        out.write(0b110) // radio=true, hasCatchupDays=true, fromTxt=false
        writeI32(out, 7)
        writeOptStr(out, "CCTV-1 综合")
        writeOptStr(out, "cctv1")
        writeOptStr(out, "CCTV1")
        writeOptStr(out, "95ms")
        writeOptStr(out, "append")
        writeOptStr(out, "?utc={utc}")
        writeOptStr(out, "https://logo.example/1.png")
        writeOptStr(out, "央视")
        writeOptStr(out, "VLC")
        writeOptStr(out, "https://ref.example/")
        writeI32(out, 2)
        writeStr(out, "央视")
        writeStr(out, "高清")
        writeI32(out, 2)
        writeStr(out, "http://stream.example/a.m3u8")
        writeStr(out, "http://stream.example/b.m3u8")
        writeI32(out, 1)
        writeStr(out, "Origin")
        writeStr(out, "https://ori.example")

        // Entry 1: duplicate base id to verify disambiguation
        writeI64(out, 1001L)
        out.write(0b001) // fromTxt=true
        writeI32(out, -1)
        writeOptStr(out, "CCTV-2")
        writeOptStr(out, null)
        writeOptStr(out, null)
        writeOptStr(out, null)
        writeOptStr(out, null)
        writeOptStr(out, null)
        writeOptStr(out, null)
        writeOptStr(out, "央视")
        writeOptStr(out, null)
        writeOptStr(out, null)
        writeI32(out, 1)
        writeStr(out, "央视")
        writeI32(out, 1)
        writeStr(out, "http://stream.example/2.ts")
        writeI32(out, 0)

        val playlist = NativeBinaryDecoder.decodeM3u(out.toByteArray()) { seed, key ->
            seed * 31L + key.hashCode().toLong()
        }
        assertEquals("https://epg.example/guide.xml.gz", playlist.headerEpgUrl)
        assertEquals(3, playlist.channels.size)
        val ch0 = playlist.channels[0]
        assertEquals("CCTV-1 综合", ch0.title)
        assertEquals("cctv1", ch0.tvgId)
        assertEquals(95, ch0.responseTimeMs)
        assertEquals("append", ch0.catchupMode)
        assertEquals("?utc={utc}", ch0.catchupSource)
        assertEquals(7, ch0.catchupDays)
        assertTrue(ch0.radio)
        assertEquals(listOf("央视", "高清"), ch0.groups)
        assertEquals("https://ori.example", ch0.customHeaders["Origin"])
        assertEquals(0, ch0.entryIndex)
        assertEquals(0, playlist.channels[1].entryIndex)
        assertEquals(ch0.id, playlist.channels[1].id)
        assertTrue(ch0.id != playlist.channels[2].id)
    }

    @Test
    fun streamAndDecodeXmltv_parsesBinaryFrameAccurately() {
        val out = ByteArrayOutputStream()
        out.write("IQE1".toByteArray(Charsets.US_ASCII))
        out.write(1) // version
        out.write(1) // ok
        writeI32(out, 2) // retained
        out.write(0) // truncated
        writeI32(out, 1) // 1 channel
        writeStr(out, "c1")
        writeI32(out, 2)
        writeStr(out, "中文台")
        writeStr(out, "CCTV-1")
        writeI32(out, 1) // 1 prog group
        writeStr(out, "c1")
        writeI32(out, 2) // 2 programmes
        writeI64(out, 1_700_000_000_000L)
        writeI64(out, 1_700_003_600_000L)
        writeI32(out, 28_800)
        writeStr(out, "早间新闻")
        writeI64(out, 1_700_003_600_000L)
        writeI64(out, 1_700_007_200_000L)
        writeI32(out, Int.MIN_VALUE) // null offset
        writeStr(out, "午间新闻")

        val data = NativeBinaryDecoder.decodeXmltvToEpgData(out.toByteArray())
        val progs = data.programsByChannelId["c1"]
        assertNotNull(progs)
        assertEquals(2, progs!!.size)
        assertEquals("早间新闻", progs[0].title)
        assertEquals(28_800, progs[0].sourceOffsetSeconds)
        assertEquals("午间新闻", progs[1].title)
        assertNull(progs[1].sourceOffsetSeconds)
        assertEquals("c1", data.normalizedDisplayNameToChannelId[EpgNormalize.keys("中文台").first()])
    }

    @Test
    fun playlistSnapshotCache_roundtripsLosslesslyAndRejectsBadMagic() {
        val ch1 = Channel(
            title = "CCTV-1 综合",
            url = "http://192.168.2.1:4022/rtp/239.0.0.1:5000",
            group = "央视",
            logoUrl = "https://logo.example/cctv1.png",
            tvgId = "CCTV1",
            tvgName = "CCTV-1",
            catchupMode = "append",
            catchupSource = "?playseek={utc}-{utcend}",
            responseTimeMs = 42,
            id = 987654321L,
            userAgent = "CustomUA/1.0",
            referrer = "https://ref.example/",
            customHeaders = linkedMapOf("Origin" to "https://ori.example", "Cookie" to "k=v"),
            entryIndex = 3,
            radio = false,
            groups = listOf("央视", "高清"),
            catchupDays = 7,
        )
        val ch2 = Channel(
            title = "央广中国之声",
            url = "https://radio.example/cnr1.m3u8",
            group = "广播",
            radio = true,
            id = 12345L,
            entryIndex = 4,
            groups = listOf("广播"),
        )
        val groups = listOf(
            ChannelGroup("g1", "CCTV-1 综合", ch1.logoUrl, "央视", listOf(ChannelVariant(ch1, "源 1")), 0, listOf("央视", "高清")),
            ChannelGroup("g2", "央广中国之声", null, "广播", listOf(ChannelVariant(ch2, "源 1")), 0, listOf("广播")),
        )
        val original = PlaylistSnapshotCache.Snapshot(
            sourceUrl = "https://iptv.laobaitv.net",
            stamp = "1700000000000:54321",
            headerEpgUrl = "https://epg.laobaitv.net/e.xml.gz",
            groups = groups,
        )

        val baos = ByteArrayOutputStream()
        PlaylistSnapshotCache.encode(baos, original)
        val decoded = PlaylistSnapshotCache.decode(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(decoded)
        assertEquals(original, decoded)
        assertFalse(decoded!!.groups[0].variants[0].channel.radio)
        assertTrue(decoded.groups[1].variants[0].channel.radio)

        // Corrupt magic must return null cleanly without crashing
        val bad = baos.toByteArray()
        bad[0] = 0
        assertNull(PlaylistSnapshotCache.decode(ByteArrayInputStream(bad)))
    }
}
