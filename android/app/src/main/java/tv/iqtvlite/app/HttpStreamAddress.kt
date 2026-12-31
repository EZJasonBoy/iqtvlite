package tv.iqtvlite.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 播放地址与 HTTP 请求头统一解析器（兼容 Kodi / VLC / TVBox / URL | 参数写法）：
 *
 * 1. 支持 URL 中 `|` 后的任意头部参数（如 `|User-Agent=VLC&Referer=https://...&Origin=...&Cookie=...`）；
 * 2. 支持 M3U `#EXTINF` 属性（`http-user-agent` / `user-agent` / `http-referer` / `http-referrer` /
 *    `http-origin` / `http-cookie`）以及 `#EXTVLCOPT:` / `#KODIPROP:` 指令；
 * 3. **优先级规则（用户明确要求）**：
 *    当播放 URL 中 `|` 后参数与 `#EXTINF` 属性同时存在时，**优先使用播放 URL 中 `|` 后的匹配值**！
 * 4. 完整头部最终合并顺序：`URL | 参数 > #EXTINF / #EXTVLCOPT > 源级/全局自定义 UA 与 Header > 默认 UA`。
 */
object HttpStreamAddress {

    const val DEFAULT_USER_AGENT = "VLC/3.0.20 LibVLC/3.0.20"

    data class Value(
        val url: String,
        val userAgent: String?,
        val referrer: String?,
        val headers: Map<String, String> = emptyMap(),
    )

    private fun stripOuterQuotes(raw: String): String {
        val s = raw.trim()
        if (s.length >= 2 && ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith('\'') && s.endsWith('\'')))) {
            return s.substring(1, s.length - 1).trim()
        }
        return s
    }

    fun normalizeUserAgent(raw: String?): String? {
        val trimmed = stripOuterQuotes(raw.orEmpty())
        if (trimmed.isEmpty()) return null
        return if (trimmed.equals("VLC", ignoreCase = true)) DEFAULT_USER_AGENT else trimmed
    }

    /**
     * 解析流地址及伴随请求头。
     * @param url 原始流地址（可能包含 `|User-Agent=...&Referer=...&Origin=...`）
     * @param extinfUserAgent 来自 `#EXTINF` / `#EXTVLCOPT` 的 UA
     * @param extinfReferrer 来自 `#EXTINF` / `#EXTVLCOPT` 的 Referer
     * @param extinfHeaders 来自 `#EXTINF` / `#EXTVLCOPT` / `#KODIPROP` 的其它额外头
     */
    fun resolve(
        url: String,
        extinfUserAgent: String?,
        extinfReferrer: String?,
        extinfHeaders: Map<String, String> = emptyMap(),
    ): Value {
        val parts = url.split('|', limit = 2)
        val cleanUrl = parts[0].trim()

        // 1. 解析 URL `|` 后的全部 Key=Value（按 `&` 分隔以保留 UA/Cookie 中的 `;`，RFC 3986 百分比解码不破坏 `+`）
        val pipeHeaders = LinkedHashMap<String, String>()
        val rawSuffix = parts.getOrNull(1)?.trim().orEmpty()
        if (rawSuffix.isNotEmpty()) {
            for (segment in rawSuffix.split('&')) {
                val eq = segment.indexOf('=')
                if (eq <= 0) continue
                val keyRaw = segment.substring(0, eq).trim()
                val valRaw = segment.substring(eq + 1).trim()
                if (keyRaw.isEmpty() || valRaw.isEmpty()) continue
                val decoded = stripOuterQuotes(decodePercent(valRaw))
                if (decoded.isEmpty()) continue
                val canonical = PlaylistSources.canonicalHeaderName(keyRaw)
                pipeHeaders[canonical] = if (canonical == "User-Agent") {
                    normalizeUserAgent(decoded) ?: decoded
                } else {
                    decoded
                }
            }
        }

        // 2. 合并：先铺 EXTINF 头部，再用 URL `|` 后头部覆盖（URL 优先！）
        val merged = LinkedHashMap<String, String>()
        for ((k, v) in extinfHeaders) {
            val ck = PlaylistSources.canonicalHeaderName(k)
            val cv = v.trim()
            if (ck.isNotEmpty() && cv.isNotEmpty()) {
                merged[ck] = if (ck == "User-Agent") normalizeUserAgent(cv) ?: cv else cv
            }
        }
        normalizeUserAgent(extinfUserAgent)?.let { merged["User-Agent"] = it }
        extinfReferrer?.trim()?.takeIf { it.isNotEmpty() }?.let { merged["Referer"] = it }

        // URL `|` 参数覆盖 EXTINF 同名项
        for ((k, v) in pipeHeaders) {
            merged[k] = v
        }

        val finalUa = merged["User-Agent"]
        val finalRef = merged["Referer"]
        val extras = merged.filterKeys { it != "User-Agent" && it != "Referer" }
        return Value(url = cleanUrl, userAgent = finalUa, referrer = finalRef, headers = extras)
    }

    /**
     * 轻量纯 Kotlin 辅助解析器：从 M3U 原文提取每个流 URL 对应的 `#EXTINF` / `#EXTVLCOPT` / `#KODIPROP`
     * 扩展头部与 `#EXTM3U x-tvg-url`，补齐 Rust 解析器未透传的 `http-referer` / `http-origin` / `http-cookie` 等。
     */
    data class M3uExtras(
        val headerEpgUrl: String?,
        val perRawUrlHeaders: Map<String, Map<String, String>>,
        val perEntryHeaders: List<Map<String, String>> = emptyList(),
        val perEntryExtGrp: List<String?> = emptyList(),
        val headerCatchupMode: String? = null,
        val headerCatchupSource: String? = null,
    )

    private val extinfAttrRegex = Regex("""([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"""")
    private val headerEpgRegex = Regex("""(?i)(?:x-tvg-url|url-tvg)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,;]+))""")

    /** RFC 3986 percent-only UTF-8 decoder: decodes `%XX` sequences without turning `+` into space. */
    internal fun decodePercent(raw: String): String {
        if ('%' !in raw) return raw
        return runCatching {
            val bytes = java.io.ByteArrayOutputStream(raw.length)
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '%' && i + 2 < raw.length) {
                    val hi = Character.digit(raw[i + 1], 16)
                    val lo = Character.digit(raw[i + 2], 16)
                    if (hi >= 0 && lo >= 0) {
                        bytes.write((hi shl 4) or lo)
                        i += 3
                        continue
                    }
                }
                val encoded = c.toString().toByteArray(Charsets.UTF_8)
                bytes.write(encoded)
                i++
            }
            bytes.toString("UTF-8")
        }.getOrDefault(raw)
    }

    /** 解析 APTV / 第三方 M3U `#EXTINF` 中的 `http-header="Key=Value&Key2=Value2"` 或 `Key: Value` 写法。 */
    internal fun parseExtinfHeaderBlob(raw: String, out: MutableMap<String, String>) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        for (segment in trimmed.split('&', '\n')) {
            val part = segment.trim()
            if (part.isEmpty()) continue
            val eqIdx = part.indexOf('=')
            val colonIdx = part.indexOf(':')
            val sepIdx = when {
                eqIdx > 0 && (colonIdx <= 0 || eqIdx < colonIdx) -> eqIdx
                colonIdx > 0 -> colonIdx
                else -> -1
            }
            if (sepIdx <= 0) continue
            val rawKey = part.substring(0, sepIdx).trim()
            val rawVal = part.substring(sepIdx + 1).trim()
            if (rawKey.isEmpty() || rawVal.isEmpty()) continue
            val decoded = stripOuterQuotes(decodePercent(rawVal))
            if (decoded.isEmpty()) continue
            val canonical = PlaylistSources.canonicalHeaderName(rawKey)
            if (canonical.isNotEmpty()) {
                out[canonical] = if (canonical == "User-Agent") normalizeUserAgent(decoded) ?: decoded else decoded
            }
        }
    }

    internal fun extractHeaderEpgUrl(line: String): String? {
        val m = headerEpgRegex.find(line) ?: return null
        val raw = (1..3).firstNotNullOfOrNull { idx ->
            m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() }
        } ?: return null
        return raw.split(',', ';')
            .asSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
    }

    internal fun findHeaderEpgUrl(lines: Sequence<String>): String? =
        lines.map { it.trimStart().removePrefix("\uFEFF").trimStart() }
            .filter { it.startsWith("#EXTM3U", ignoreCase = true) }
            .firstNotNullOfOrNull(::extractHeaderEpgUrl)

    fun extractM3uExtras(content: String): M3uExtras {
        var headerEpg: String? = null
        var headerCatchupMode: String? = null
        var headerCatchupSource: String? = null
        val perUrl = HashMap<String, Map<String, String>>()
        val perEntry = ArrayList<Map<String, String>>()
        val perExtGrp = ArrayList<String?>()
        val pending = LinkedHashMap<String, String>()
        var currentExtGrp: String? = null
        var pendingExtinf = false
        var inTxtMode = false

        for (rawLine in content.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    if (headerEpg == null) {
                        headerEpg = extractHeaderEpgUrl(line)
                    }
                    for (m in extinfAttrRegex.findAll(line)) {
                        val k = m.groupValues[1].trim().lowercase()
                        val v = m.groupValues[2].trim()
                        if (v.isEmpty()) continue
                        when (k) {
                            "catchup" -> if (headerCatchupMode == null) headerCatchupMode = v
                            "catchup-source" -> if (headerCatchupSource == null) headerCatchupSource = v
                        }
                    }
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    currentExtGrp = line.substringAfter(':').trim().takeIf { it.isNotEmpty() }
                }
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    pending.clear()
                    pendingExtinf = true
                    inTxtMode = false
                    val headerPart = line.substringBeforeLast(',')
                    for (m in extinfAttrRegex.findAll(headerPart)) {
                        val k = m.groupValues[1].trim().lowercase()
                        val v = m.groupValues[2].trim()
                        if (v.isEmpty()) continue
                        when (k) {
                            "http-user-agent", "user-agent" -> pending["User-Agent"] = normalizeUserAgent(v) ?: v
                            "http-referer", "http-referrer", "referer", "referrer" -> pending["Referer"] = v
                            "http-origin", "origin" -> pending["Origin"] = v
                            "http-cookie", "cookie" -> pending["Cookie"] = v
                            "http-header", "http-headers" -> parseExtinfHeaderBlob(v, pending)
                        }
                    }
                }
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val body = line.substringAfter(':').trim()
                    val eq = body.indexOf('=')
                    if (eq > 0) {
                        val k = body.substring(0, eq).trim().lowercase()
                        val v = body.substring(eq + 1).trim()
                        if (v.isNotEmpty()) {
                            when (k) {
                                "http-user-agent" -> pending["User-Agent"] = normalizeUserAgent(v) ?: v
                                "http-referrer", "http-referer" -> pending["Referer"] = v
                                "http-origin" -> pending["Origin"] = v
                                "http-cookie" -> pending["Cookie"] = v
                            }
                        }
                    }
                }
                line.startsWith("#KODIPROP:", ignoreCase = true) -> {
                    val body = line.substringAfter(':').trim()
                    if (body.startsWith("inputstream.adaptive.stream_headers=", ignoreCase = true)) {
                        val hdrStr = body.substringAfter('=')
                        for (seg in hdrStr.split('&')) {
                            val eq = seg.indexOf('=')
                            if (eq > 0) {
                                val ck = PlaylistSources.canonicalHeaderName(seg.substring(0, eq))
                                val cv = decodePercent(seg.substring(eq + 1)).trim()
                                if (ck.isNotEmpty() && cv.isNotEmpty()) {
                                    pending[ck] = if (ck == "User-Agent") normalizeUserAgent(cv) ?: cv else cv
                                }
                            }
                        }
                    }
                }
                !line.startsWith("#") -> {
                    if (isTxtGenreLine(line)) {
                        pending.clear()
                        pendingExtinf = false
                        inTxtMode = true
                        currentExtGrp = line.substringBeforeLast(',').trim().takeIf { it.isNotEmpty() }
                    } else if (!pendingExtinf && isTxtChannelLine(line)) {
                        pending.clear()
                        inTxtMode = true
                    } else if (!pendingExtinf && inTxtMode && !startsWithStreamScheme(line)) {
                        pending.clear()
                    } else {
                        val snapshot = if (pending.isNotEmpty()) HashMap(pending) else emptyMap()
                        perEntry.add(snapshot)
                        perExtGrp.add(currentExtGrp)
                        if (snapshot.isNotEmpty()) {
                            val cleanKey = line.substringBefore('|').trim()
                            perUrl.putIfAbsent(line, snapshot)
                            if (cleanKey != line) perUrl.putIfAbsent(cleanKey, snapshot)
                        }
                        if (!pendingExtinf) pending.clear()
                    }
                }
            }
        }
        return M3uExtras(
            headerEpgUrl = headerEpg,
            perRawUrlHeaders = perUrl,
            perEntryHeaders = perEntry,
            perEntryExtGrp = perExtGrp,
            headerCatchupMode = headerCatchupMode,
            headerCatchupSource = headerCatchupSource,
        )
    }

    internal fun startsWithStreamScheme(s: String): Boolean =
        s.startsWith("http://", ignoreCase = true) ||
            s.startsWith("https://", ignoreCase = true) ||
            s.startsWith("rtsp://", ignoreCase = true) ||
            s.startsWith("rtsps://", ignoreCase = true) ||
            s.startsWith("rtp://", ignoreCase = true) ||
            s.startsWith("udp://", ignoreCase = true) ||
            isWebViewSchemeUrl(s)

    internal fun isWebViewSchemeUrl(s: String): Boolean {
        if (!s.startsWith("webview://", ignoreCase = true)) return false
        val inner = s.substring("webview://".length).trim()
        return inner.startsWith("http://", ignoreCase = true) || inner.startsWith("https://", ignoreCase = true)
    }

    internal fun isValidStreamUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!startsWithStreamScheme(trimmed)) return false
        return when {
            isWebViewSchemeUrl(trimmed) ->
                trimmed.substring("webview://".length).trim().toHttpUrlOrNull() != null
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) ->
                trimmed.toHttpUrlOrNull() != null
            else -> true
        }
    }

    private fun isTxtGenreLine(line: String): Boolean {
        val comma = line.lastIndexOf(',')
        if (comma < 0) return false
        return line.substring(comma + 1).trim().equals("#genre#", ignoreCase = true)
    }

    private fun isTxtChannelLine(line: String): Boolean {
        if (startsWithStreamScheme(line)) return false
        var idx = line.indexOf(',')
        while (idx > 0) {
            val rhs = line.substring(idx + 1).trim()
            if (startsWithStreamScheme(rhs) && line.substring(0, idx).trim().isNotEmpty()) {
                return true
            }
            idx = line.indexOf(',', idx + 1)
        }
        return false
    }
}
