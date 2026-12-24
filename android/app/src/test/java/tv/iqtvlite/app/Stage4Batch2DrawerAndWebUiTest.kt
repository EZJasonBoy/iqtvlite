package tv.iqtvlite.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class Stage4Batch2DrawerAndWebUiTest {

    @Test
    fun computeChangedChannelIndicesTargetsOnlyAffectedRows() {
        val c1 = Channel(title = "CCTV-1", url = "http://10.0.0.1/1.ts", group = "央视", id = 1L)
        val c2 = Channel(title = "CCTV-2", url = "http://10.0.0.1/2.ts", group = "央视", id = 2L)
        val c3 = Channel(title = "CCTV-3", url = "http://10.0.0.1/3.ts", group = "央视", id = 3L)
        val c4 = Channel(title = "CCTV-4", url = "http://10.0.0.1/4.ts", group = "央视", id = 4L)
        val channels = listOf(c1, c2, c3, c4)
        val nowA = mapOf(c1.url to NowProgramUi("新闻联播", 0.5f))

        // Identical state -> 0 changed rows (zero unnecessary RecyclerView binds)
        assertArrayEquals(
            intArrayOf(),
            NativeChannelDrawerView.computeChangedChannelIndices(
                channels = channels,
                prevSelectedKey = null,
                prevSelectedUrl = c1.url,
                prevFavorites = setOf(c2.url),
                prevNowPrograms = nowA,
                newSelectedKey = null,
                newSelectedUrl = c1.url,
                newFavorites = setOf(c2.url),
                newNowPrograms = mapOf(c1.url to NowProgramUi("新闻联播", 0.5f)),
            ),
        )

        // Zap from c1 -> c3 touches ONLY indices 0 and 2
        assertArrayEquals(
            intArrayOf(0, 2),
            NativeChannelDrawerView.computeChangedChannelIndices(
                channels = channels,
                prevSelectedKey = ChannelGrouper.channelIdentityKey(c1),
                prevSelectedUrl = c1.url,
                prevFavorites = emptySet(),
                prevNowPrograms = nowA,
                newSelectedKey = ChannelGrouper.channelIdentityKey(c3),
                newSelectedUrl = c3.url,
                newFavorites = emptySet(),
                newNowPrograms = nowA,
            ),
        )

        // Favorite toggle on c4 + EPG tick on c2 touches ONLY indices 1 and 3
        val nowB = nowA + (c2.url to NowProgramUi("经济半小时", 0.25f))
        assertArrayEquals(
            intArrayOf(1, 3),
            NativeChannelDrawerView.computeChangedChannelIndices(
                channels = channels,
                prevSelectedKey = null,
                prevSelectedUrl = c1.url,
                prevFavorites = emptySet(),
                prevNowPrograms = nowA,
                newSelectedKey = null,
                newSelectedUrl = c1.url,
                newFavorites = setOf(c4.url),
                newNowPrograms = nowB,
            ),
        )
    }

    @Test
    fun groupProgramsByLocalDateSortsAndBucketsInSinglePass() {
        val zone = ZoneId.of("Asia/Shanghai")
        val day2Morning = ZonedDateTime.of(2026, 12, 24, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        val day1Evening = ZonedDateTime.of(2026, 12, 23, 20, 0, 0, 0, zone).toInstant().toEpochMilli()
        val day2Noon = ZonedDateTime.of(2026, 12, 24, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

        val programs = listOf(
            EpgProgram("cctv1", day2Morning, day2Morning + 3600_000L, "早间新闻", 28800),
            EpgProgram("cctv1", day1Evening, day1Evening + 3600_000L, "晚间剧场", 28800),
            EpgProgram("cctv1", day2Noon, day2Noon + 3600_000L, "午间新闻", 28800),
        )
        val grouped = NativeChannelDrawerView.groupProgramsByLocalDate(programs, zone)
        assertEquals(listOf(LocalDate.of(2026, 12, 23), LocalDate.of(2026, 12, 24)), grouped.keys.toList())
        assertEquals(listOf("晚间剧场"), grouped[LocalDate.of(2026, 12, 23)]?.map { it.title })
        assertEquals(listOf("早间新闻", "午间新闻"), grouped[LocalDate.of(2026, 12, 24)]?.map { it.title })
    }

    @Test
    fun webUiAssetTemplateRendersCleanlyForZhAndEnAndEscapesTitle() {
        val candidates = listOf(
            File("src/main/assets/webui/index.html"),
            File("app/src/main/assets/webui/index.html"),
            File("android/app/src/main/assets/webui/index.html"),
        )
        val asset = candidates.firstOrNull { it.isFile }
        assertTrue("Expected assets/webui/index.html to exist", asset != null)
        val template = asset!!.readText(Charsets.UTF_8)

        val zhHtml = SourceConfigWebPage.renderTemplate(template, "IQTV Lite <TV>", "zh")
        assertTrue(zhHtml.startsWith("<!doctype html>"))
        assertTrue(zhHtml.contains("""<html lang="zh-CN">"""))
        assertTrue(zhHtml.contains("<title>IQTV Lite &lt;TV&gt;</title>"))
        assertTrue(zhHtml.contains("""var currentLang = "zh";"""))
        assertFalse(zhHtml.contains(SourceConfigWebPage.PLACEHOLDER_HTML_LANG))
        assertFalse(zhHtml.contains(SourceConfigWebPage.PLACEHOLDER_APP_NAME))
        assertFalse(zhHtml.contains(SourceConfigWebPage.PLACEHOLDER_INITIAL_LANG))
        // Core LAN API endpoints remain wired in the extracted asset
        assertTrue(zhHtml.contains("/api/state"))
        assertTrue(zhHtml.contains("/api/sources/save"))
        assertTrue(zhHtml.contains("/api/channels"))
        assertTrue(zhHtml.contains("/api/control"))
        assertTrue(zhHtml.contains("/api/backup"))

        val enHtml = SourceConfigWebPage.renderTemplate(template, "IQTV Lite", "en")
        assertTrue(enHtml.contains("""<html lang="en">"""))
        assertTrue(enHtml.contains("""var currentLang = "en";"""))
    }
}
