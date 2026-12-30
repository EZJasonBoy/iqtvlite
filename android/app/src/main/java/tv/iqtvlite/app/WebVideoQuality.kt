package tv.iqtvlite.app

import java.util.Locale

/**
 * 网页频道默认画质策略：
 * - [HIGHEST]：起播检测到多清晰度时自动切换至最高清晰度（默认）；
 * - [AUTO]：交由网页播放器按网速自适应调整。
 */
enum class WebQualityPreference(val id: String) {
    HIGHEST("highest"),
    AUTO("auto");

    fun localizedLabel(lang: AppLang): String = when (this) {
        HIGHEST -> if (lang == AppLang.EN) "Highest" else "最高画质"
        AUTO -> if (lang == AppLang.EN) "Auto" else "自动"
    }

    fun localizedDescription(lang: AppLang): String = when (this) {
        HIGHEST -> if (lang == AppLang.EN) "Default" else "默认"
        AUTO -> if (lang == AppLang.EN) "Adaptive by network" else "按网速自动调整"
    }

    companion object {
        fun parse(raw: String?): WebQualityPreference =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: HIGHEST
    }
}

/** 网页播放器上报的单条可用视频清晰度档位。 */
data class WebVideoQuality(
    val id: String,
    val width: Int = 0,
    val height: Int = 0,
    val bitrateBps: Long = 0L,
    val label: String = "",
) {
    val isAuto: Boolean get() = id.equals(WebVideoQualityPolicy.AUTO_ID, ignoreCase = true)
}

/** 当前网页频道的清晰度快照（已按从高到低排序并去重，不含 auto 项）。 */
data class WebQualitySnapshot(
    val qualities: List<WebVideoQuality> = emptyList(),
    val selectedId: String = WebVideoQualityPolicy.AUTO_ID,
    val activeId: String? = null,
    val provider: String = "",
) {
    val isMultiQuality: Boolean get() = qualities.size >= 2
}

/**
 * 网页视频多清晰度解析、排序去重、标签格式化与原生弹窗行构建（纯 Kotlin，无 Android 依赖）。
 */
internal object WebVideoQualityPolicy {
    const val AUTO_ID = "auto"

    data class DialogItem(
        val id: String,
        val title: String,
        val meta: String,
        val selected: Boolean,
        val isAuto: Boolean,
        val isHighest: Boolean = false,
    )

    private val heightFromLabelRegex = Regex("""(?<!\d)(2160|1440|1080|720|576|540|480|360|288|240)[pi]?(?!\d)""", RegexOption.IGNORE_CASE)
    private val fourKRegex = Regex("""(?i)\b(4k|uhd)\b""")
    private val bitrateMbpsRegex = Regex("""(\d+(?:\.\d+)?)\s*mbps""", RegexOption.IGNORE_CASE)
    private val bitrateKbpsRegex = Regex("""(\d+(?:\.\d+)?)\s*kbps""", RegexOption.IGNORE_CASE)

    fun inferHeightFromLabel(label: String): Int {
        if (label.isBlank()) return 0
        heightFromLabelRegex.find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        if (fourKRegex.containsMatchIn(label)) return 2160
        return 0
    }

    fun inferBitrateFromLabel(label: String): Long {
        if (label.isBlank()) return 0L
        bitrateMbpsRegex.find(label)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
            return (it * 1_000_000.0).toLong()
        }
        bitrateKbpsRegex.find(label)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
            return (it * 1_000.0).toLong()
        }
        return 0L
    }

    fun shortLabel(quality: WebVideoQuality): String {
        val h = if (quality.height > 0) quality.height else inferHeightFromLabel(quality.label)
        return when {
            h >= 2160 -> "4K"
            h > 0 -> "${h}p"
            quality.width >= 3840 -> "4K"
            quality.width >= 1920 -> "1080p"
            quality.width >= 1280 -> "720p"
            quality.label.isNotBlank() -> quality.label.substringBefore('(').trim().take(10)
            else -> quality.id.take(10)
        }
    }

    fun formatBitrate(bitrateBps: Long): String? {
        if (bitrateBps <= 0L) return null
        return if (bitrateBps >= 1_000_000L) {
            String.format(Locale.US, "%.1f Mbps", bitrateBps / 1_000_000.0)
        } else {
            String.format(Locale.US, "%.0f Kbps", bitrateBps / 1_000.0)
        }
    }

    fun pickHighestQuality(qualities: List<WebVideoQuality>): WebVideoQuality? =
        normalizeQualities(qualities).firstOrNull()

    fun normalizeQualities(raw: List<WebVideoQuality>): List<WebVideoQuality> {
        val cleaned = ArrayList<WebVideoQuality>(raw.size)
        val seenIds = HashSet<String>()
        for (q in raw) {
            val id = q.id.trim()
            if (id.isEmpty() || id.equals(AUTO_ID, ignoreCase = true)) continue
            if (q.label.trim().equals("auto", ignoreCase = true) || q.label.trim() == "自动") continue
            if (!seenIds.add(id)) continue
            val effH = if (q.height > 0) q.height else inferHeightFromLabel(q.label)
            val effB = if (q.bitrateBps > 0L) q.bitrateBps else inferBitrateFromLabel(q.label)
            cleaned.add(q.copy(id = id, height = effH, bitrateBps = effB))
        }
        cleaned.sortWith(
            compareByDescending<WebVideoQuality> { it.height }
                .thenByDescending { it.width }
                .thenByDescending { it.bitrateBps }
                .thenBy { it.id }
        )
        return cleaned
    }

    /**
     * 解析 JS 桥接上报的紧凑画质 JSON（无 `org.json` 依赖，便于纯 JVM 单测）：
     * `{"provider":"bitmovin","selectedId":"...","activeId":"...","items":[{"id":"1","w":1920,"h":1080,"b":5200000,"l":"1080p"}]}`
     */
    fun parseSnapshotJson(rawJson: String?): WebQualitySnapshot? {
        val s = rawJson?.trim().orEmpty()
        if (s.length < 2 || !s.startsWith("{")) return null
        val provider = extractJsonString(s, "provider").orEmpty()
        val selectedId = extractJsonString(s, "selectedId")?.ifBlank { AUTO_ID } ?: AUTO_ID
        val activeId = extractJsonString(s, "activeId")?.takeIf { it.isNotBlank() }

        val itemsStart = s.indexOf("\"items\"")
        if (itemsStart < 0) return null
        val arrOpen = s.indexOf('[', itemsStart)
        if (arrOpen < 0) return null
        val arrClose = findMatchingBracket(s, arrOpen, '[', ']')
        if (arrClose <= arrOpen) return null
        val arrBody = s.substring(arrOpen + 1, arrClose)

        val parsed = ArrayList<WebVideoQuality>()
        var idx = 0
        while (idx < arrBody.length) {
            val objOpen = arrBody.indexOf('{', idx)
            if (objOpen < 0) break
            val objClose = findMatchingBracket(arrBody, objOpen, '{', '}')
            if (objClose <= objOpen) break
            val obj = arrBody.substring(objOpen, objClose + 1)
            val id = extractJsonString(obj, "id").orEmpty()
            if (id.isNotBlank()) {
                val w = extractJsonLong(obj, "w")?.toInt() ?: 0
                val h = extractJsonLong(obj, "h")?.toInt() ?: 0
                val b = extractJsonLong(obj, "b") ?: 0L
                val l = extractJsonString(obj, "l").orEmpty()
                parsed.add(WebVideoQuality(id = id, width = w, height = h, bitrateBps = b, label = l))
            }
            idx = objClose + 1
        }
        val normalized = normalizeQualities(parsed)
        val validSelected = if (selectedId.equals(AUTO_ID, ignoreCase = true) ||
            normalized.any { it.id == selectedId }
        ) {
            if (selectedId.equals(AUTO_ID, ignoreCase = true)) AUTO_ID else selectedId
        } else {
            AUTO_ID
        }
        return WebQualitySnapshot(
            qualities = normalized,
            selectedId = validSelected,
            activeId = activeId,
            provider = provider,
        )
    }

    fun buildDialogItems(snapshot: WebQualitySnapshot, lang: AppLang): List<DialogItem> {
        val list = snapshot.qualities
        if (list.size < 2) return emptyList()
        val isAutoSelected = snapshot.selectedId.equals(AUTO_ID, ignoreCase = true)
        val activeObj = snapshot.activeId?.let { aid -> list.firstOrNull { it.id == aid } }
        val autoMeta = if (isAutoSelected && activeObj != null) {
            if (lang == AppLang.EN) "Adaptive · ${shortLabel(activeObj)}" else "自适应 · ${shortLabel(activeObj)}"
        } else {
            if (lang == AppLang.EN) "Adaptive" else "按网速调整"
        }

        val out = ArrayList<DialogItem>(list.size + 1)
        out.add(
            DialogItem(
                id = AUTO_ID,
                title = if (lang == AppLang.EN) "Auto" else "自动",
                meta = autoMeta,
                selected = isAutoSelected,
                isAuto = true,
            )
        )
        val topId = list.first().id
        for (q in list) {
            val isHighest = q.id == topId
            val br = formatBitrate(q.bitrateBps)
            val highestTag = if (lang == AppLang.EN) "Highest" else "最高"
            val meta = when {
                br != null && isHighest -> "$br · $highestTag"
                br != null -> br
                isHighest -> highestTag
                else -> ""
            }
            out.add(
                DialogItem(
                    id = q.id,
                    title = shortLabel(q),
                    meta = meta,
                    selected = !isAutoSelected && snapshot.selectedId == q.id,
                    isAuto = false,
                    isHighest = isHighest,
                )
            )
        }
        return out
    }

    fun quickActionLabel(snapshot: WebQualitySnapshot, lang: AppLang): String {
        if (snapshot.selectedId.equals(AUTO_ID, ignoreCase = true)) {
            val activeObj = snapshot.activeId?.let { aid -> snapshot.qualities.firstOrNull { it.id == aid } }
            return activeObj?.let(::shortLabel) ?: if (lang == AppLang.EN) "Auto" else "自动"
        }
        val sel = snapshot.qualities.firstOrNull { it.id == snapshot.selectedId }
        return sel?.let(::shortLabel) ?: if (lang == AppLang.EN) "Quality" else "画质"
    }

    private fun findMatchingBracket(s: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until s.length) {
            val c = s[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun extractJsonString(json: String, key: String): String? {
        val needle = "\"$key\""
        var idx = json.indexOf(needle)
        while (idx >= 0) {
            var p = idx + needle.length
            while (p < json.length && json[p].isWhitespace()) p++
            if (p < json.length && json[p] == ':') {
                p++
                while (p < json.length && json[p].isWhitespace()) p++
                if (p < json.length && json[p] == '"') {
                    val sb = StringBuilder()
                    var i = p + 1
                    var esc = false
                    while (i < json.length) {
                        val c = json[i]
                        if (esc) {
                            when (c) {
                                '"', '\\', '/' -> sb.append(c)
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                else -> sb.append(c)
                            }
                            esc = false
                        } else if (c == '\\') {
                            esc = true
                        } else if (c == '"') {
                            return sb.toString()
                        } else {
                            sb.append(c)
                        }
                        i++
                    }
                    return null
                } else if (json.startsWith("null", p)) {
                    return null
                }
            }
            idx = json.indexOf(needle, idx + needle.length)
        }
        return null
    }

    private fun extractJsonLong(json: String, key: String): Long? {
        val needle = "\"$key\""
        var idx = json.indexOf(needle)
        while (idx >= 0) {
            var p = idx + needle.length
            while (p < json.length && json[p].isWhitespace()) p++
            if (p < json.length && json[p] == ':') {
                p++
                while (p < json.length && json[p].isWhitespace()) p++
                val start = p
                if (p < json.length && json[p] == '-') p++
                while (p < json.length && json[p].isDigit()) p++
                if (p > start) return json.substring(start, p).toLongOrNull()
                return null
            }
            idx = json.indexOf(needle, idx + needle.length)
        }
        return null
    }
}
