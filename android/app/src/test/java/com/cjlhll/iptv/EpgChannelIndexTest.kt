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
}
