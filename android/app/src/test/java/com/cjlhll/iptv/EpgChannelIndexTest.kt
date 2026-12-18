package com.cjlhll.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpgChannelIndexTest {
    @Test fun matchingIncludesTvgNameAndDoesNotDependOnSignedStreamUrl() {
        val data = EpgData(mapOf("first" to emptyList(), "second" to emptyList()), emptyMap())
        val channel = Channel("TV", "https://example.org/live")
        assertNull(data.resolveChannelId(channel))
        assertEquals("first", data.resolveChannelId(channel.copy(tvgName = "first")))
        assertEquals("second", data.resolveChannelId(channel.copy(tvgName = "second")))
        assertEquals("first", data.resolveChannelId(channel.copy(tvgName = "second", tvgId = "first")))
        assertEquals("second", data.resolveChannelId(channel.copy(url = "https://example.org/new", tvgName = "second")))
    }

    @Test fun replacedAliasTableDoesNotReuseOldMatchesOrMisses() {
        val old = EpgChannelIndex(setOf("a"), mapOf("news" to "a"))
        val next = EpgChannelIndex(setOf("b"), mapOf("news" to "b", "music" to "b"))
        val news = Channel("News", "http://example.org/")
        val music = news.copy(title = "Music")
        assertEquals("a", old.resolve(news))
        assertNull(old.resolve(music))
        assertEquals("b", next.resolve(news))
        assertEquals("b", next.resolve(music))
    }

    @Test fun normalizeKeepsRegionalGenreDistinctionAndCctv4k() {
        assertEquals("北京新闻", EpgNormalize.key("北京新闻高清"))
        assertEquals("北京财经", EpgNormalize.key("北京财经HD"))
        assertEquals("北京体育", EpgNormalize.key("北京体育超清"))
        assertEquals("广东少儿", EpgNormalize.key("广东少儿频道"))
        assertEquals("cctv4k", EpgNormalize.key("CCTV-4K 超高清"))
        assertEquals("电影", EpgNormalize.key("电影频道"))
        assertEquals(setOf("cctv5体育", "cctv5"), EpgNormalize.keys("CCTV-5 体育高清"))
    }

    @Test fun indexStripsAtQualitySuffixAndMatchesNormalizedId() {
        val idx = EpgChannelIndex(setOf("BTV1"), mapOf("btv1" to "BTV1"))
        val ch = Channel("北京卫视", "http://example.org/btv1", tvgId = "BTV1@HD")
        assertEquals("BTV1", idx.resolve(ch))
        val ch4k = Channel("北京卫视4K", "http://example.org/btv1_4k", tvgId = "btv1@4K")
        assertEquals("BTV1", idx.resolve(ch4k))
    }
}
