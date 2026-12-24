package tv.iqtvlite.app

import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Runs only against an explicitly installed test candidate; no external source or prefs changes. */
@RunWith(AndroidJUnit4::class)
class NativeBoundaryTest {
    private val context get() = object : android.content.ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getApplicationContext(): android.content.Context = this
        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences = super.getSharedPreferences("native_test_$name", mode)
        override fun getFilesDir(): java.io.File = java.io.File(super.getFilesDir(), "native-boundary-test").apply { mkdirs() }
        override fun getCacheDir(): java.io.File = java.io.File(super.getCacheDir(), "native-boundary-test").apply { mkdirs() }
    }
    private val xml = """<tv><channel id="c1"><display-name>中文台</display-name></channel><programme channel="c1" start="20991118080000 +0800" stop="20991118090000 +0800"><title>早间新闻</title></programme></tv>"""
    private fun gzip(body: String): ByteArray = ByteArrayOutputStream().apply {
        GZIPOutputStream(this).use { it.write(body.toByteArray(Charsets.UTF_8)) }
    }.toByteArray()

    /**
     * Wait for the first request whose path equals [path], draining and ignoring any other in-flight
     * requests (e.g. a stale retry of a previous channel) so ordering/timing cannot pollute assertions.
     * Ignored requests are handed to [onIgnored] for optional strengthening assertions.
     */
    private fun takeRequestForPath(
        server: MockWebServer,
        path: String,
        timeoutSeconds: Long = 15,
        onIgnored: ((okhttp3.mockwebserver.RecordedRequest) -> Unit)? = null
    ): okhttp3.mockwebserver.RecordedRequest {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        var ignored = 0
        while (System.nanoTime() < deadline) {
            val observed = server.takeRequest(1, TimeUnit.SECONDS) ?: continue
            if (observed.path != path) { ignored++; onIgnored?.invoke(observed); continue }
            return observed
        }
        fail("No request for $path (ignored $ignored non-matching requests)")
        throw AssertionError("unreachable")
    }

    @Test fun productionM3uAdapterRetainsNativeFieldsAndIdentity() {
        val title = "超长中文频道".repeat(2048)
        val m3u = "#EXTM3U\n#EXTINF:-1 tvg-id=\"c1\" tvg-name=\"中文台\" group-title=\"\" http-user-agent=\"VLC\" http-referrer=\"http://ref.example/\" catchup=\"append\" catchup-source=\"?utc={utc}\",$title\nhttp://example.test/live.ts\n#EXTINF:-1,重复URL\nhttp://example.test/live.ts\n"
        val channels = M3uParser.parse(m3u, "test-source")
        assertEquals(2, channels.size)
        assertEquals(title, channels[0].title)
        assertEquals("中文台", channels[0].tvgName)
        assertNull(channels[0].group)
        assertEquals("VLC/3.0.20 LibVLC/3.0.20", channels[0].userAgent)
        assertEquals("http://ref.example/", channels[0].referrer)
        assertEquals("append", channels[0].catchupMode)
        assertEquals("?utc={utc}", channels[0].catchupSource)
        assertEquals(channels[0].id, M3uParser.parse(m3u, "test-source")[0].id)
        assertNotEquals(channels[0].id, M3uParser.parse(m3u, "other-source")[0].id)
    }

    @Test fun repeatedProviderIdsSurviveReordering() {
        val a = "#EXTINF:-1 tvg-id=\"same\",A\nhttp://example/a\n"
        val b = "#EXTINF:-1 tvg-id=\"same\",B\nhttp://example/b\n"
        fun ids(content: String) = M3uParser.parse("#EXTM3U\n" + content, "source").associate { it.title to it.id }
        assertNotEquals(ids(a + b)["A"], ids(a + b)["B"])
        assertEquals(ids(a + b), ids(b + a))
    }

    @Test fun tvboxTxtSameNameRowsMergeIntoMultiSourceChannelAndKeepM3uSeparate() {
        val txt = """
            央视频道,#genre#
            CCTV5+,http://8.138.7.223/so/tool/live/20261201111447_00004.m3u8
            CCTV5+,http://219.147.245.238:25480/newlive/live/hls/6/live.m3u8
            CCTV5+,http://223.112.114.228:50080/newlive/live/hls/180/live.m3u8
            IPV6央视频道,#genre#
            CCTV5+,http://ipv6.example/cctv5p.m3u8
        """.trimIndent()
        val txtGroups = ChannelGrouper.group(M3uParser.parse(txt, "tvbox-source"))
        assertEquals(2, txtGroups.size)
        assertEquals("CCTV5+", txtGroups[0].displayTitle)
        assertEquals("央视频道", txtGroups[0].group)
        assertEquals(3, txtGroups[0].variants.size)
        assertEquals(1, txtGroups[1].variants.size)
        assertEquals("IPV6央视频道", txtGroups[1].group)
        assertNotEquals(txtGroups[0].key, txtGroups[1].key)

        val reordered = """
            央视频道,#genre#
            CCTV5+,http://223.112.114.228:50080/newlive/live/hls/180/live.m3u8
            CCTV5+,http://new.example/cctv5p.m3u8
        """.trimIndent()
        val reorderedGroups = ChannelGrouper.group(M3uParser.parse(reordered, "tvbox-source"))
        assertEquals(txtGroups[0].key, reorderedGroups[0].key)

        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="央视频道",CCTV5+
            http://m3u.example/1.m3u8
            #EXTINF:-1 group-title="央视频道",CCTV5+
            http://m3u.example/2.m3u8
        """.trimIndent()
        val m3uGroups = ChannelGrouper.group(M3uParser.parse(m3u, "m3u-source"))
        assertEquals(2, m3uGroups.size)
    }

    @Test fun singleTrackRustM3uParsesExtendedHeadersHeaderCatchupAndEmbeddedNul() {
        val m3u = "#EXTM3U x-tvg-url=\"https://epg.aptv.app/pp.xml.gz\" catchup=\"append\" catchup-source=\"?playseek=\${(b)yyyyMMddHHmmss}-\${(e)yyyyMMddHHmmss}\"\n" +
            "#EXTINF:-1 tvg-id=\"wxty\" http-user-agent=\"iPhone\" http-referer=\"https://ref1.example/\" http-origin=\"https://ori1.example\" http-cookie=\"sid=1\" http-header=\"X-Custom=foo+bar%20baz\" group-title=\"体育\",五星体育\n" +
            "http://101.35.240.114:88/live.php?id=1\n" +
            "#EXTINF:-1,KodiChannel\n" +
            "#EXTVLCOPT:http-origin=https://vlc-ori.example\n" +
            "#KODIPROP:inputstream.adaptive.stream_headers=User-Agent=KodiUA%2F2.0&Referer=https%3A%2F%2Fkodi-ref.example%2F&X-Token=a+b\n" +
            "http://example.test/kodi.m3u8\n" +
            "#EXTINF:-1,JsonHeaders\n" +
            "#EXTHTTP:{\"User-Agent\":\"JsonUA/1\",\"Referer\":\"https://json.example/\",\"Origin\":\"https://json.example\",\"Cookie\":\"c=2\"}\n" +
            "http://example.test/json.m3u8\n" +
            "\u0000#EXTINF:-1,AfterNul\n" +
            "http://example.test/after.m3u8\n"
        val playlist = M3uParser.parsePlaylist(m3u, "single-track-test")
        assertEquals("https://epg.aptv.app/pp.xml.gz", playlist.headerEpgUrl)
        assertTrue(playlist.channels.size >= 3)
        val ch0 = playlist.channels[0]
        assertEquals("iPhone", ch0.userAgent)
        assertEquals("https://ref1.example/", ch0.referrer)
        assertEquals("https://ori1.example", ch0.customHeaders["Origin"])
        assertEquals("sid=1", ch0.customHeaders["Cookie"])
        assertEquals("foo+bar baz", ch0.customHeaders["X-Custom"])
        assertEquals("append", ch0.catchupMode)
        assertEquals("?playseek=\${(b)yyyyMMddHHmmss}-\${(e)yyyyMMddHHmmss}", ch0.catchupSource)
        val ch1 = playlist.channels[1]
        assertEquals("KodiUA/2.0", ch1.userAgent)
        assertEquals("https://kodi-ref.example/", ch1.referrer)
        assertEquals("https://vlc-ori.example", ch1.customHeaders["Origin"])
        assertEquals("a+b", ch1.customHeaders["X-Token"])
        val ch2 = playlist.channels[2]
        assertEquals("JsonUA/1", ch2.userAgent)
        assertEquals("https://json.example/", ch2.referrer)
        assertEquals("https://json.example", ch2.customHeaders["Origin"])
        assertEquals("c=2", ch2.customHeaders["Cookie"])
    }

    @Test fun alternateGuideHistoryIsNotMergedWithPrimary() {
        val source = "https://primary.test/epg"
        Prefs.setEpgSource(context, source)
        val now = System.currentTimeMillis()
        val ch = Channel("Guide", "http://test", tvgId = "c1")
        val groups = ChannelGrouper.group(listOf(ch))
        fun guide(vararg programs: EpgProgram) = EpgData(mapOf("c1" to programs.toList()), emptyMap())
        val old = EpgProgram("c1", now - 60000, now - 1000, "Old", null)
        val current = EpgProgram("c1", now - 1000, now + 60000, "Current", null)
        val next = EpgProgram("c1", now + 60000, now + 120000, "Next", null)
        val alternate = "https://alternate.test/epg"
        assertTrue(EpgSqlStore.replaceAll(context, alternate, guide(old), source))
        assertFalse(EpgSqlStore.hasSource(context, source))
        assertTrue(EpgSqlStore.replaceAll(context, source, guide(current, next)))
        assertEquals(listOf(current, next), EpgSqlStore.queryChannelPrograms(context, ch))
        val row = EpgSqlStore.queryNowPrograms(context, groups, now).getValue(ch.url)
        assertEquals("Current", row.title)
        assertEquals("Next", row.nextTitle)
        assertNull(EpgSqlStore.queryNowPrograms(context, groups, next.startMillis).getValue(ch.url).nextTitle)
    }

    @Test fun encodedAndBareGzipAreDecodedExactlyOnce() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setHeader("Content-Encoding", "gzip").setBody(Buffer().write(gzip(xml))))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/gzip").setBody(Buffer().write(gzip(xml))))
            val ch = Channel("中文台", "http://test", tvgId = "c1")
            suspend fun readGuide(path: String): EpgProgram {
                val source = server.url(path).toString()
                Prefs.setEpgSource(context, source)
                val result = EpgRepository.loadStructured(context, source, true)
                assertTrue(result.isNetworkSuccess)
                assertTrue(EpgRepository.isSqlBacked(result.dataOrNull))
                return EpgSqlStore.queryChannelPrograms(context, ch).single()
            }
            val a = readGuide("/encoded")
            val b = readGuide("/bare")
            assertEquals(a, b)
            assertEquals("早间新闻", a.title)
            assertEquals(28800, a.sourceOffsetSeconds)
            assertEquals(3600000L, a.endMillis-a.startMillis)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun cancelledWaiterDoesNotPoisonSharedRefresh() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(xml).setBodyDelay(1, TimeUnit.SECONDS))
            val source = server.url("/cancelled").toString()
            Prefs.setEpgSource(context, source)
            val first = async { EpgRepository.loadStructured(context, source, true) }
            val second = async { EpgRepository.loadStructured(context, source, true) }
            // Yield the runBlocking thread while both suspend on their shared IO job.
            kotlinx.coroutines.delay(100)
            first.cancel()
            assertTrue(second.await().isNetworkSuccess)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun lanServersUseDifferentPortsAndStopCleanly() {
        val first = SourceConfigLanServer(context, onPush = { _, _ -> })
        val second = SourceConfigLanServer(context, onPush = { _, _ -> })
        try {
            val a = first.start()
            val b = second.start()
            assertNotEquals(a.port, b.port)
            assertTrue(a.url.endsWith(":${a.port}/"))
            if (tv.iqtvlite.app.BuildConfig.APPLICATION_ID.endsWith(".validation")) {
                assertTrue(a.port in 28081..28084)
                assertTrue(b.port in 28081..28084)
            }
        } finally { first.stop(); second.stop() }
    }

    @Test fun media3CatchupOwnerStaysBForFirstRetryAndHome() {
        MockWebServer().use { server ->
            server.start()
            repeat(20) { server.enqueue(MockResponse().setResponseCode(503)) }
            val a = Channel("直播A",server.url("/a.ts").toString(),id=401,userAgent="UA-A",referrer="https://a.example/")
            val b = Channel("浏览B",server.url("/b.ts").toString(),id=402,userAgent="UA-B",referrer="https://b.example/")
            val programme = CatchupPlayRequest(server.url("/b-archive.ts").toString(),b.url,"B历史",0,3600000,owner=b)
            val intent = PlaybackIntent()
            lateinit var player: ExoPlayer
            fun main(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
            fun wire(path: String, ua: String, ref: String) {
                val deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
                while (System.nanoTime() < deadline) {
                    val observed = server.takeRequest(1,TimeUnit.SECONDS) ?: continue
                    if (observed.path != path) continue // A canceled source may already have sent one request.
                    assertEquals(ua,observed.getHeader("User-Agent"))
                    assertEquals(ref,observed.getHeader("Referer"))
                    return
                }
                fail("No request for $path")
            }
            main { player=ExoPlayer.Builder(context).build(); StreamPlayback.prepare(player,context,MediaPlaybackRequest(a),intent) }
            try {
                wire("/a.ts","UA-A","https://a.example/")
                val bound = PlaybackIntent.catchup(listOf(a,b),programme,intent.request)!!
                main { StreamPlayback.prepare(player,context,bound,intent) }
                wire("/b-archive.ts","UA-B","https://b.example/")
                assertTrue(intent.active!!.mediaId.startsWith("c402-"))
                val retry = intent.active!!.request
                main { StreamPlayback.prepare(player,context,retry,intent) }
                wire("/b-archive.ts","UA-B","https://b.example/")
                main { intent.suspendPlayer(); StreamPlayback.release(player); player=ExoPlayer.Builder(context).build()
                    val home=PlaybackIntent.catchup(listOf(a),programme,intent.request)!!
                    StreamPlayback.prepare(player,context,home,intent) }
                wire("/b-archive.ts","UA-B","https://b.example/")
                assertTrue(intent.active!!.mediaId.startsWith("c402-"))
                assertEquals(b.id,intent.active!!.request.channel.id)
                val missingRows=ChannelGrouper.group(listOf(a))
                main {
                    val back=intent.returnToLive(programme,missingRows)!!
                    assertNull(back.groupIndex)
                    StreamPlayback.prepare(player,context,back.request,intent)
                }
                wire("/b.ts","UA-B","https://b.example/")
                main {
                    intent.suspendPlayer(); StreamPlayback.release(player); player=ExoPlayer.Builder(context).build()
                    val live=intent.liveOwner(missingRows,0,0)
                    assertEquals(b,live.channel)
                    assertEquals(0,live.number)
                    StreamPlayback.prepare(player,context,MediaPlaybackRequest(live.channel!!),intent)
                    runBlocking<Unit> {
                        assertTrue(intent.updatePlaylist(intent.ticket(),
                            { PlaylistSelection(missingRows,0,intent.liveOwner(missingRows,0,0).channel!!) },
                            { "missing B" }, { missingRows }, false) { update ->
                            val commit=intent.commitPlaylist(update,canPrepare=true,initial=false,recovery=false)
                            assertNull(commit.prepare)
                            assertNull(commit.groupIndex)
                        })
                    }
                    assertEquals(b,intent.liveOwner(missingRows,0,0).channel)
                    assertEquals("UA-B",StreamPlayback.restore(context,b.url,b.title).userAgent)
                    assertEquals("https://b.example/",StreamPlayback.restore(context,b.url,b.title).referrer)
                    assertTrue(intent.active!!.mediaId.startsWith("c402-"))
                }
                wire("/b.ts","UA-B","https://b.example/")
            } finally { main { StreamPlayback.release(player) } }
        }
    }

    @Test fun media3ErrorCarriesProducingSessionRatherThanLaterCurrentChannel() {
        MockWebServer().use { server ->
            server.start()
            repeat(6) { server.enqueue(MockResponse().setBody("not a media stream")) }
            val errors = java.util.concurrent.LinkedBlockingQueue<PlaybackFailure>()
            val intent = PlaybackIntent()
            val a = Channel("A",server.url("/a.ts").toString(),id=501,userAgent="UA-A")
            val b = Channel("B",server.url("/b.ts").toString(),id=502,userAgent="UA-B")
            lateinit var player: ExoPlayer
            lateinit var first: PreparedPlayback
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                player=ExoPlayer.Builder(context).build()
                first=StreamPlayback.prepare(player,context,MediaPlaybackRequest(a),intent) { errors.offer(it) }
            }
            try {
                val error = errors.poll(15,TimeUnit.SECONDS)
                assertNotNull("Actual Media3 parser error must carry a session",error)
                assertEquals(first.mediaId,error!!.playback.mediaId)
                assertEquals(a,error.playback.request.channel)
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    intent.beginSelection()
                    StreamPlayback.prepare(player,context,MediaPlaybackRequest(b),intent) { errors.offer(it) }
                }
                assertEquals(a,error.playback.request.channel)
                assertFalse(intent.isCurrent(error.playback))
                assertTrue(intent.active!!.mediaId.startsWith("c502-"))
            } finally { InstrumentationRegistry.getInstrumentation().runOnMainSync { StreamPlayback.release(player) } }
        }
    }

    @Test fun media3RequestUsesChannelUaAndReferer() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(503))
            lateinit var player: ExoPlayer
            val channel = Channel("HTTP边界测试", server.url("/live.ts").toString(), id=123,
                userAgent="Channel-UA/1", referrer="https://ref.example/")
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                player = ExoPlayer.Builder(context).build()
                StreamPlayback.prepare(player, context, channel)
            }
            try {
                // First channel: the /live.ts request must carry the channel UA/Referer.
                val request = takeRequestForPath(server, "/live.ts")
                assertEquals("Channel-UA/1", request.getHeader("User-Agent"))
                assertEquals("https://ref.example/", request.getHeader("Referer"))
                // Keep responses available so a 503-driven /live.ts retry cannot stall the new /default.ts request.
                repeat(6) { server.enqueue(MockResponse().setResponseCode(503)) }
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    StreamPlayback.prepare(player, context, Channel("默认UA", server.url("/default.ts").toString(), id=124))
                }
                // Filter by path: a still-pending /live.ts retry must not be mistaken for the new channel request.
                val next = takeRequestForPath(server, "/default.ts") { stale ->
                    if (stale.path == "/live.ts") {
                        // Strengthening: a retry of the first channel keeps its channel UA/Referer.
                        assertEquals("Channel-UA/1", stale.getHeader("User-Agent"))
                        assertEquals("https://ref.example/", stale.getHeader("Referer"))
                    }
                }
                assertEquals("/default.ts", next.path)
                assertEquals("VLC/3.0.20 LibVLC/3.0.20", next.getHeader("User-Agent"))
                assertNull(next.getHeader("Referer"))
            } finally {
                InstrumentationRegistry.getInstrumentation().runOnMainSync { StreamPlayback.release(player) }
            }
        }
    }

    @Test fun binaryJniAndSnapshotCacheWorkEndToEnd() {
        val m3u = "#EXTM3U x-tvg-url=\"https://epg.example/bin.xml.gz\" catchup=\"append\" catchup-days=\"5\" catchup-source=\"?utc={utc}\"\n" +
            "#EXTINF:-1 tvg-id=\"c1\" group-title=\"央视;高清\" http-user-agent=\"BinUA/1\" http-origin=\"https://ori.example\",CCTV-1 综合\n" +
            "http://example.test/bin1.m3u8\n"
        val sourceId = RustBridge.stableId(0L, "bin-test-source")
        val rawBin = RustBridge.parseM3uBin(m3u, sourceId)
        assertTrue(rawBin.size > 16)
        assertEquals("IQM1", String(rawBin, 0, 4, Charsets.US_ASCII))
        val parsed = M3uParser.parsePlaylist(m3u, "bin-test-source")
        assertEquals("https://epg.example/bin.xml.gz", parsed.headerEpgUrl)
        assertEquals(1, parsed.channels.size)
        assertEquals(5, parsed.channels[0].catchupDays)
        assertEquals("https://ori.example", parsed.channels[0].customHeaders["Origin"])

        // Snapshot disk roundtrip + stamp check
        val groups = ChannelGrouper.group(parsed.channels)
        val fileName = "bin_snap_test.m3u"
        assertTrue(PlaylistCache.writeAtomic(context, fileName, m3u))
        val stamp = PlaylistCache.fileStamp(context, fileName)!!
        assertTrue(
            PlaylistSnapshotCache.writeAtomic(
                context,
                fileName,
                PlaylistSnapshotCache.Snapshot("bin-test-source", stamp, parsed.headerEpgUrl.orEmpty(), groups),
            )
        )
        val snapHit = PlaylistSnapshotCache.readIfFresh(context, fileName, "bin-test-source", stamp)
        assertNotNull(snapHit)
        assertEquals(groups, snapHit!!.groups)
        assertNull(PlaylistSnapshotCache.readIfFresh(context, fileName, "bin-test-source", "stale:0"))

        // Binary XMLTV gzip -> direct SQLite streaming ingest
        val epgSrc = "https://epg.example/bin-sqlite"
        Prefs.setEpgSource(context, epgSrc)
        val gzFile = java.io.File(context.cacheDir, "bin-epg-test.xml.gz")
        java.io.FileOutputStream(gzFile).use { it.write(gzip(xml)) }
        try {
            val epgBin = RustBridge.parseXmltvFileBin(gzFile.absolutePath, 0L)
            assertEquals("IQE1", String(epgBin, 0, 4, Charsets.US_ASCII))
            assertTrue(EpgSqlStore.replaceFromBinary(context, epgSrc, epgBin))
            val progs = EpgSqlStore.queryChannelPrograms(context, Channel("中文台", "http://example.test/1", tvgId = "c1"))
            assertEquals(1, progs.size)
            assertEquals("早间新闻", progs[0].title)
        } finally {
            gzFile.delete()
        }
    }

    @Test fun xtreamMockPanelConvertsViaRustJniAndParsesCatchupEndToEnd() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path ?: ""
                    return when {
                        path.indexOf("action=get_live_categories") >= 0 -> MockResponse().setBody(
                            """[{"category_id":"10","category_name":"央视频道"}]"""
                        )
                        path.indexOf("action=get_live_streams") >= 0 -> MockResponse().setBody(
                            """[{"num":1,"name":"CCTV-1 综合","stream_id":777,"stream_icon":"http://logo.test/1.png","epg_channel_id":"cctv1","category_id":"10","tv_archive":1,"tv_archive_duration":5,"direct_source":null}]"""
                        )
                        path.startsWith("/player_api.php") -> MockResponse().setBody(
                            """{"user_info":{"username":"u1","auth":"1","status":"Active","active_cons":"0","max_connections":"2","allowed_output_formats":["m3u8","ts"]}}"""
                        )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val rawBase = server.url("").toString()
            val base = if (rawBase.endsWith("/")) rawBase.substring(0, rawBase.length - 1) else rawBase
            val xtreamUrl = XtreamSource.buildUrl(base, "u1", "p@ss1", "ts")!!
            val m3u = PlaylistDownload.fetch(xtreamUrl, "", "", "")
            val playlist = M3uParser.parsePlaylist(m3u, xtreamUrl)
            assertEquals("$base/xmltv.php?username=u1&password=p%40ss1", playlist.headerEpgUrl)
            assertEquals(1, playlist.channels.size)
            val ch = playlist.channels[0]
            assertEquals("CCTV-1 综合", ch.title)
            assertEquals("央视频道", ch.group)
            assertEquals("cctv1", ch.tvgId)
            assertEquals("$base/live/u1/p%40ss1/777.ts", ch.url)
            assertEquals("default", ch.catchupMode)
            assertEquals(5, ch.catchupDays)
            assertEquals(
                "$base/timeshift/u1/p%40ss1/{duration:60}/{utc:yyyy-MM-dd:HH-mm}/777.ts",
                ch.catchupSource,
            )
        }
    }
}
