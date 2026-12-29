package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelGrouperTest {

    @Test
    fun keeps4kAndStandardChannelsSeparateEvenWithSameTvgId() {
        val ch4k = Channel(
            title = "北京卫视4K",
            url = HttpStreamAddress.resolve(
                url = "https://visual-play.v.btime.com/live/btv_shiting_s110.m3u8?txSecret=abc&txTime=6B050C9A|Referer=https://api.chinaaudiovisual.cn/",
                extinfUserAgent = null,
                extinfReferrer = "https://api.chinaaudiovisual.cn/",
            ).url,
            group = "卫视频道",
            logoUrl = "https://logo.laobaitv.net/北京卫视4K",
            tvgId = "beijingweishi",
            tvgName = "北京卫视4K",
        )
        val chHd = Channel(
            title = "北京卫视",
            url = HttpStreamAddress.resolve(
                url = "http://audiovisual.vsd.gehua.net.cn/live/BTV1HD_1200.m3u8?sign=test&auth_key=1795|User-Agent=VLC",
                extinfUserAgent = "VLC",
                extinfReferrer = null,
            ).url,
            group = "卫视频道",
            logoUrl = "https://logo.laobaitv.net/北京卫视",
            tvgId = "beijingweishi",
            tvgName = "北京卫视",
        )

        val groups = ChannelGrouper.group(listOf(ch4k, chHd))
        assertEquals(2, groups.size)
        assertEquals("北京卫视4K", groups[0].displayTitle)
        assertEquals("北京卫视", groups[1].displayTitle)
        assertNotEquals(groups[0].key, groups[1].key)

        // 两个频道仍共享同一 EPG 规范键以匹配节目单
        assertTrue("beijingweishi" in ChannelGrouper.canonicalKeys(ch4k))
        assertTrue("beijingweishi" in ChannelGrouper.canonicalKeys(chHd))
    }

    @Test
    fun stillMergesSameEditionStreamsIntoVariants() {
        val hdLine1 = Channel(
            title = "北京卫视 [1080P]",
            url = "http://example.com/btv1.m3u8",
            group = "卫视频道",
            tvgId = "beijingweishi",
            tvgName = "北京卫视",
        )
        val hdLine2 = Channel(
            title = "北京卫视 [720P]",
            url = "http://example.com/btv2.m3u8",
            group = "卫视频道",
            tvgId = "beijingweishi",
            tvgName = "北京卫视",
        )
        val uhdLine1 = Channel(
            title = "北京卫视4K",
            url = "http://example.com/btv4k_1.m3u8",
            group = "卫视频道",
            tvgId = "beijingweishi",
            tvgName = "北京卫视4K",
        )
        val uhdLine2 = Channel(
            title = "北京卫视4K 备用",
            url = "http://example.com/btv4k_2.m3u8",
            group = "卫视频道",
            tvgId = "beijingweishi",
            tvgName = "北京卫视4K",
        )

        val groups = ChannelGrouper.group(listOf(uhdLine1, uhdLine2, hdLine1, hdLine2))
        assertEquals(2, groups.size)
        assertEquals(2, groups[0].variants.size)
        assertEquals(2, groups[1].variants.size)
    }

    @Test
    fun groupsMultiUrlsFromSingleExtinfAndKeepsSeparateExtinfEntriesIndependent() {
        val groupedFromOneExtinf = listOf(
            Channel(
                title = "东方卫视",
                url = "http://audiovisual.vsd.gehua.net.cn/1111111",
                group = "卫视频道",
                tvgId = "dongfangweishi",
                tvgName = "东方卫视",
                entryIndex = 0,
            ),
            Channel(
                title = "东方卫视",
                url = "http://audiovisual.vsd.gehua.net.cn/222222",
                group = "卫视频道",
                tvgId = "dongfangweishi",
                tvgName = "东方卫视",
                entryIndex = 0,
            ),
            Channel(
                title = "东方卫视",
                url = "http://audiovisual.vsd.gehua.net.cn/333333",
                group = "卫视频道",
                tvgId = "dongfangweishi",
                tvgName = "东方卫视",
                entryIndex = 0,
            ),
            Channel(
                title = "东方卫视",
                url = "http://audiovisual.vsd.gehua.net.cn/444444",
                group = "卫视频道",
                tvgId = "dongfangweishi",
                tvgName = "东方卫视",
                entryIndex = 1,
            ),
        )

        val groups = ChannelGrouper.group(groupedFromOneExtinf)
        assertEquals(2, groups.size)
        assertEquals(3, groups[0].variants.size)
        assertEquals(1, groups[1].variants.size)
        assertNotEquals(groups[0].key, groups[1].key)
    }

    @Test
    fun mergedTxtEntryProducesSingleChannelWithMultipleSourcesAndSharedNumber() {
        val urls = listOf(
            "http://8.138.7.223/so/tool/live/20261201111447_00004.m3u8",
            "http://219.147.245.238:25480/newlive/live/hls/6/live.m3u8",
            "http://223.112.114.228:50080/newlive/live/hls/180/live.m3u8",
            "http://173.208.234.146/live/cctv5p.m3u8",
            "http://38.75.136.137:98/gslb/dsdqbv/cctv5p.m3u8?auth=test20251009",
            "http://206.187.210.30/sf/yt.php?l=1&type=play&id=cctv5p",
            "http://45.192.97.170:8880/play/1837.m3u8",
            "http://63.141.230.178:82/gslb/zbdq5.m3u8?id=cctv5p",
        )
        val mergedChannels = urls.map { u ->
            Channel(
                title = "CCTV5+",
                url = u,
                group = "央视频道",
                groups = listOf("央视频道"),
                id = 9001L,
                entryIndex = 0,
            )
        } + Channel(
            title = "CCTV5+",
            url = "http://ipv6.example/cctv5p.m3u8",
            group = "IPV6央视频道",
            groups = listOf("IPV6央视频道"),
            id = 9002L,
            entryIndex = 1,
        )

        val groups = ChannelGrouper.group(mergedChannels)
        assertEquals(2, groups.size)
        assertEquals("CCTV5+", groups[0].displayTitle)
        assertEquals("央视频道", groups[0].group)
        assertEquals(8, groups[0].variants.size)
        assertEquals("源1", groups[0].variants[0].qualityLabel)
        assertEquals("源8", groups[0].variants[7].qualityLabel)
        assertEquals("station:9001", groups[0].key)
        assertEquals(1, groups[1].variants.size)
        assertEquals("IPV6央视频道", groups[1].group)

        val numberByUrl = ChannelGrouper.globalNumberByUrl(groups)
        for (u in urls) {
            assertEquals(1, numberByUrl[u])
        }
        assertEquals(2, numberByUrl["http://ipv6.example/cctv5p.m3u8"])
    }

    @Test
    fun findGroupIndexByUrlMatchesRotatedTokenOnlyWhenBasePathIsUnique() {
        val groups = ChannelGrouper.group(
            listOf(
                Channel(title = "CCTV-1", url = "http://cdn.example/live/CCTV1HD.m3u8?auth_key=new_token_1"),
                Channel(title = "CCTV-2", url = "http://cdn.example/live/CCTV2HD.m3u8?auth_key=new_token_2"),
                Channel(title = "Proxy-A", url = "http://proxy.example/stream?ch=1"),
                Channel(title = "Proxy-B", url = "http://proxy.example/stream?ch=2"),
            )
        )
        // Unique signed-token path resolves cleanly after token rotation
        assertEquals(1, ChannelGrouper.findGroupIndexByUrl(groups, "http://cdn.example/live/CCTV2HD.m3u8?auth_key=old_token_2"))
        // Ambiguous query-routed channels sharing the same path must NOT cross-match
        assertEquals(null, ChannelGrouper.findGroupIndexByUrl(groups, "http://proxy.example/stream?ch=99"))
        // Exact match on query-routed channel still works
        assertEquals(3, ChannelGrouper.findGroupIndexByUrl(groups, "http://proxy.example/stream?ch=2"))
    }
}
