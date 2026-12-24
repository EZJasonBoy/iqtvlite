package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColdStartPrewarmerTest {

    @Test
    fun `extracts domain hosts for http https rtsp and rtsps streams`() {
        assertEquals("iptv.laobaitv.net", ColdStartPrewarmer.extractWarmableHost("https://iptv.laobaitv.net/live/cctv1.m3u8"))
        assertEquals("cdn.example.com", ColdStartPrewarmer.extractWarmableHost("HTTP://CDN.EXAMPLE.COM:8080/ch1.ts"))
        assertEquals("rtsp.isp.net", ColdStartPrewarmer.extractWarmableHost("rtsp://rtsp.isp.net:554/live/1"))
        assertEquals("secure.isp.net", ColdStartPrewarmer.extractWarmableHost("rtsps://secure.isp.net/live/1"))
    }

    @Test
    fun `skips raw ip addresses loopback multicast and blank urls`() {
        assertNull(ColdStartPrewarmer.extractWarmableHost(null))
        assertNull(ColdStartPrewarmer.extractWarmableHost("   "))
        assertNull(ColdStartPrewarmer.extractWarmableHost("http://192.168.2.1:4022/rtp/239.0.0.1:5000"))
        assertNull(ColdStartPrewarmer.extractWarmableHost("http://[2409:8087::1]:8080/live.m3u8"))
        assertNull(ColdStartPrewarmer.extractWarmableHost("http://localhost:8080/live.ts"))
        assertNull(ColdStartPrewarmer.extractWarmableHost("rtp://239.253.64.1:5140"))
        assertNull(ColdStartPrewarmer.extractWarmableHost("udp://239.253.64.1:5140"))
        assertNull(ColdStartPrewarmer.extractWarmableHost("local://uploaded/test.m3u"))
    }
}
