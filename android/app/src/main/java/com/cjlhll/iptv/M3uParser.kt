package com.cjlhll.iptv

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

import org.json.JSONObject
import tv.iqtvlite.app.RustBridge

/** Production parser: Rust owns M3U syntax and stable source/channel IDs. */
object M3uParser {
    internal data class Playlist(val channels: List<Channel>, val headerEpgUrl: String?)

    fun parse(content: String, source: String = ""): List<Channel> = parsePlaylist(content, source).channels

    internal fun parsePlaylist(content: String, source: String): Playlist {
        val sourceId = RustBridge.stableId(0L, source)
        val result = JSONObject(RustBridge.parseM3u(content, sourceId))
        require(result.optBoolean("ok")) { result.optString("error", "播放列表解析失败") }
        val rows = result.getJSONArray("channels")
        val m3uExtras = HttpStreamAddress.extractM3uExtras(content)
        var rawStreamIdx = 0
        // Rust IDs already include the source. Disambiguate every occurrence of a repeated
        // provider ID (including the first), so moving a row never transfers its identity.
        val counts = HashMap<Long, Int>(rows.length())
        for (i in 0 until rows.length()) {
            val id = rows.getJSONObject(i).getLong("id")
            counts[id] = (counts[id] ?: 0) + 1
        }
        val copies = HashMap<Long, Int>()
        val channels = buildList {
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                fun text(key: String): String? = if (row.isNull(key)) null else row.optString(key).takeIf { it.isNotBlank() }
                val rawUa = text("userAgent")
                val ua = HttpStreamAddress.normalizeUserAgent(rawUa)
                val urls = mutableListOf<String>()
                text("url")?.let { urls.add(it) }
                row.optJSONArray("altUrls")?.let { alts -> for (j in 0 until alts.length()) urls.add(alts.getString(j)) }
                val baseId = row.getLong("id")
                val uniqueChannelId = if (baseId != 0L && counts[baseId] == 1) baseId else {
                    val key = listOf(text("name"), text("group"), text("tvgName"), ua, text("referrer"),
                        m3uExtras.perEntryHeaders.getOrNull(rawStreamIdx)?.toSortedMap()?.toString(),
                        urls.sorted().joinToString("\n")).joinToString("\u0001") { it.orEmpty() }
                    val distinct = RustBridge.stableId(baseId, key)
                    val copy = copies[distinct] ?: 0
                    copies[distinct] = copy + 1
                    if (copy == 0) distinct else RustBridge.stableId(distinct, "copy:$copy")
                }
                for (url in urls) {
                    val idx = rawStreamIdx++
                    if (!url.startsWith("http://", true) && !url.startsWith("https://", true) && !url.startsWith("rtsp://", true) && !url.startsWith("rtsps://", true) && !url.startsWith("rtp://", true) && !url.startsWith("udp://", true)) continue
                    val extHints = m3uExtras.perEntryHeaders.getOrNull(idx)
                        ?: m3uExtras.perRawUrlHeaders[url]
                        ?: m3uExtras.perRawUrlHeaders[url.substringBefore('|').trim()]
                        ?: emptyMap()
                    val resolvedGroup = text("group") ?: m3uExtras.perEntryExtGrp.getOrNull(idx)
                    val parsedGroups = buildList {
                        row.optJSONArray("groups")?.let { arr ->
                            for (gIdx in 0 until arr.length()) {
                                val g = arr.optString(gIdx).trim()
                                if (g.isNotEmpty() && g !in this) add(g)
                            }
                        }
                        if (isEmpty() && !resolvedGroup.isNullOrBlank()) {
                            for (part in resolvedGroup.split(';')) {
                                val g = part.trim()
                                if (g.isNotEmpty() && g !in this) add(g)
                            }
                        }
                    }
                    val address = HttpStreamAddress.resolve(
                        url = url,
                        extinfUserAgent = ua ?: extHints["User-Agent"],
                        extinfReferrer = text("referrer") ?: extHints["Referer"],
                        extinfHeaders = extHints,
                    )
                    if (address.url.startsWith("http", ignoreCase = true) && address.url.toHttpUrlOrNull() == null) continue
                    add(Channel(
                        title = text("name") ?: text("tvgName") ?: address.url,
                        url = address.url,
                        group = parsedGroups.firstOrNull() ?: resolvedGroup,
                        logoUrl = text("logo"),
                        tvgId = text("tvgId"),
                        tvgName = text("tvgName"),
                        catchupMode = text("catchupMode") ?: m3uExtras.headerCatchupMode,
                        catchupSource = text("catchupSource") ?: m3uExtras.headerCatchupSource,
                        responseTimeMs = parseResponseTimeMs(text("responseTime")),
                        id = uniqueChannelId,
                        userAgent = address.userAgent,
                        referrer = address.referrer,
                        customHeaders = address.headers,
                        entryIndex = i,
                        catchupDays = row.optJSONObject("catchup")?.let { c ->
                            if (c.has("days") && !c.isNull("days")) c.optInt("days", -1).takeIf { it >= 0 } else null
                        },
                        radio = row.optBoolean("radio", false),
                        groups = parsedGroups,
                    ))
                }
            }
        }
        return Playlist(channels, m3uExtras.headerEpgUrl)
    }
    internal fun parseResponseTimeMs(raw: String?): Int? = raw?.trim()?.lowercase()?.removeSuffix("ms")?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
}
