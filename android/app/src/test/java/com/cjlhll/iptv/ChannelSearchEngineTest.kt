package com.cjlhll.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelSearchEngineTest {
    private fun makeGroups(): List<ChannelGroup> {
        val channels = listOf(
            Channel(title = "CCTV-1 综合", url = "http://ex/1", group = "央视频道"),
            Channel(title = "CCTV-5 体育", url = "http://ex/5", group = "央视频道"),
            Channel(title = "北京卫视", url = "http://ex/bj", group = "卫视频道"),
            Channel(title = "湖南卫视4K", url = "http://ex/hn", group = "卫视频道"),
            Channel(title = "CCTV-16 奥林匹克", url = "http://ex/16", group = "央视频道"),
        )
        return channels.map { ch ->
            ChannelGroup(
                key = ch.url,
                displayTitle = ch.title,
                logoUrl = null,
                group = ch.group,
                variants = listOf(ChannelVariant(ch, "")),
                defaultVariantIndex = 0,
            )
        }
    }

    @Test
    fun pinyinInitialsMatchChineseSatelliteChannels() {
        val groups = makeGroups()
        val index = ChannelSearchEngine.Index(groups)

        val bj = index.search("bjws")
        assertTrue(bj.isNotEmpty())
        assertEquals("北京卫视", bj.first().channel.title)

        val hn = index.search("HNWS")
        assertTrue(hn.isNotEmpty())
        assertEquals("湖南卫视4K", hn.first().channel.title)
    }

    @Test
    fun keywordAndNumberSearchRankExactFirst() {
        val groups = makeGroups()
        val index = ChannelSearchEngine.Index(groups)

        val cctv5 = index.search("cctv5")
        assertEquals("CCTV-5 体育", cctv5.first().channel.title)

        val exactNum = index.search("5")
        assertEquals(5, exactNum.first().channelNumber)
        assertEquals("CCTV-16 奥林匹克", exactNum.first().channel.title)

        val grp = index.search("卫视频道")
        assertEquals(2, grp.size)
        assertTrue(index.search("   ").isEmpty())
    }
}
