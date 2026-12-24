package tv.iqtvlite.app

import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XtreamSourceTest {

    @Test
    fun buildParseRedactAndDefaultNameRoundTripWithSpecialChars() {
        val url = XtreamSource.buildUrl(
            serverUrl = "https://panel.example.com:8443/xtream/",
            username = "alice 1",
            password = "p@ss/w:o?r#d+1",
            output = "m3u8",
        )
        assertNotNull(url)
        assertTrue(XtreamSource.isXtreamUrl(url))
        assertTrue(url!!.startsWith("xtreams://"))

        val parsed = XtreamSource.parse(url)
        assertNotNull(parsed)
        assertEquals("https://panel.example.com:8443/xtream", parsed!!.serverUrl)
        assertEquals("alice 1", parsed.username)
        assertEquals("p@ss/w:o?r#d+1", parsed.password)
        assertEquals("m3u8", parsed.output)

        val redacted = XtreamSource.redactUrl(url)
        assertFalse("Redacted URL must never contain cleartext password", redacted.contains("p@ss"))
        assertTrue(redacted.contains("alice 1:***@panel.example.com:8443/xtream?output=m3u8"))

        val defaultName = PlaylistSources.defaultNameForUrl(url)
        assertEquals("Xtream · panel.example.com", defaultName)
        assertFalse(defaultName.contains("alice"))
        assertFalse(defaultName.contains("p@ss"))

        val xmltv = XtreamSource.xmltvUrl(url)!!
        assertTrue(xmltv.startsWith("https://panel.example.com:8443/xtream/xmltv.php?username="))
        assertTrue(xmltv.contains("password="))
    }

    @Test
    fun defaultHttpSchemeAndInvalidInputsAreHandledCleanly() {
        val bare = XtreamSource.buildUrl("panel.local:25461", "u", "p")
        assertEquals("xtream://u:p@panel.local:25461?output=ts", bare)
        val parsed = XtreamSource.parse(bare)!!
        assertEquals("http://panel.local:25461", parsed.serverUrl)
        assertEquals("ts", parsed.output)

        assertNull(XtreamSource.buildUrl("", "u", "p"))
        assertNull(XtreamSource.buildUrl("http://panel", "", "p"))
        assertNull(XtreamSource.buildUrl("http://panel", "u", ""))
        assertFalse(XtreamSource.isXtreamUrl("https://iptv.laobaitv.net"))
        assertEquals("https://iptv.laobaitv.net", XtreamSource.redactUrl("https://iptv.laobaitv.net"))
    }

    @Test
    fun parseProbeProfileDetectsActiveExpiredAndBadAuth() {
        val active = XtreamClient.parseProbeProfile(
            """{"user_info":{"username":"u","auth":1,"status":"Active","active_cons":"1","max_connections":"3","exp_date":"1893456000"}}""",
            latencyMs = 42L,
        )
        assertTrue(active.ok)
        assertEquals("Active", active.status)
        assertEquals("1", active.activeCons)
        assertEquals("3", active.maxConnections)
        assertEquals(42L, active.latencyMs)

        val bad = XtreamClient.parseProbeProfile("""{"user_info":{"auth":0,"status":"Invalid"}}""", 12L)
        assertFalse(bad.ok)
        assertNotNull(bad.error)

        val expired = XtreamClient.parseProbeProfile("""{"user_info":{"auth":1,"status":"Expired"}}""", 15L)
        assertFalse(expired.ok)
        assertTrue(expired.error!!.contains("Expired"))
    }

    @Test
    fun fetchAsM3uAndProbeAccountWorkAgainstMockXtreamServer() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.contains("password=wrong") -> MockResponse().setBody(
                            """{"user_info":{"auth":0,"status":"Invalid"}}"""
                        )
                        path.contains("action=get_live_categories") -> MockResponse().setBody(
                            """[{"category_id":"1","category_name":"央视"}]"""
                        )
                        path.contains("action=get_live_streams") -> MockResponse().setBody(
                            """[{"num":1,"name":"CCTV-1","stream_id":101,"category_id":"1","tv_archive":1,"tv_archive_duration":5}]"""
                        )
                        path.startsWith("/player_api.php") -> MockResponse().setBody(
                            """{"user_info":{"username":"demo","auth":1,"status":"Active","active_cons":"0","max_connections":"2","allowed_output_formats":["ts","m3u8"]}}"""
                        )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val base = server.url("").toString().trimEnd('/')
            val okUrl = XtreamSource.buildUrl(base, "demo", "secret", "ts")!!
            val badUrl = XtreamSource.buildUrl(base, "demo", "wrong", "ts")!!

            val probeOk = XtreamClient.probeAccount(okUrl, "", "", "")
            assertTrue(probeOk.ok)
            assertEquals("Active", probeOk.status)
            assertEquals("2", probeOk.maxConnections)

            val probeBad = XtreamClient.probeAccount(badUrl, "", "", "")
            assertFalse(probeBad.ok)

            var capturedStreams = ""
            val m3u = XtreamClient.fetchAsM3u(okUrl, "CustomUA/1", "", "") { srv, user, pass, ext, _, _, streams ->
                capturedStreams = streams
                val live = "$srv/live/$user/$pass/101.$ext"
                """{"ok":true,"m3u":"#EXTM3U\n#EXTINF:-1,CCTV-1\n$live\n"}"""
            }
            assertTrue(capturedStreams.contains("CCTV-1"))
            assertTrue(m3u.contains("/live/demo/secret/101.ts"))

            var failedFast = false
            try {
                XtreamClient.fetchAsM3u(badUrl, "", "", "") { _, _, _, _, _, _, _ ->
                    throw AssertionError("Converter should not be called on failed auth")
                }
            } catch (_: IOException) {
                failedFast = true
            }
            assertTrue("Bad credentials should fail fast before fetching streams", failedFast)
        }
    }

    @Test
    fun xtreamCatchupTemplateRendersExactTimeshiftUrl() {
        val template = "http://panel.test:25461/timeshift/alice/pw/{duration:60}/{utc:yyyy-MM-dd:HH-mm}/101.ts"
        val start = Instant.parse("2026-12-24T12:30:00Z")
        val stop = Instant.parse("2026-12-24T13:30:00Z")
        val rendered = CatchupHelper.buildCatchupUrl(
            liveUrl = "http://panel.test:25461/live/alice/pw/101.ts",
            modeRaw = "default",
            sourceTemplate = template,
            start = start,
            stop = stop,
            now = stop,
        )
        assertEquals(
            "http://panel.test:25461/timeshift/alice/pw/60/2026-12-24:12-30/101.ts",
            rendered,
        )
    }
}
