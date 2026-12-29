package tv.iqtvlite.app

import java.nio.charset.Charset
import java.util.Locale

data class ChannelSearchResult(
    val groupIndex: Int,
    val channel: Channel,
    val channelNumber: Int,
    val category: String? = channel.group,
)

/**
 * 频道极速搜索引擎（纯 Kotlin，Android-free）。
 *
 * 支持：
 * 1. 频道号精准 / 前缀匹配（如 `"16"`）；
 * 2. 频道名与分组名大小写不敏感子串（如 `"cctv5"`、`"体育"`）；
 * 3. 中文拼音首字母匹配（如 `"bjws"` → `"北京卫视"`，`"hnws"` → `"湖南卫视"`）。
 */
object ChannelSearchEngine {
    private val gb2312Charset: Charset? = runCatching { Charset.forName("GB2312") }.getOrNull()

    private val boundarySecPos = intArrayOf(
        1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594,
        2787, 3106, 3212, 3472, 3635, 3722, 3730, 3858,
        4027, 4086, 4390, 4558, 4684, 4925, 5249, 5590,
    )
    private val boundaryLetters = charArrayOf(
        'a', 'b', 'c', 'd', 'e', 'f', 'g',
        'h', 'j', 'k', 'l', 'm', 'n', 'o',
        'p', 'q', 'r', 's', 't', 'w', 'x', 'y', 'z',
    )

    private val extraHanziInitials: Map<Char, Char> = mapOf(
        '粤' to 'y', '港' to 'g', '澳' to 'a', '翡' to 'f', '翠' to 'c',
        '睛' to 'j', '寰' to 'h', '纬' to 'w', '凤' to 'f', '凰' to 'h',
        '戏' to 'x', '剧' to 'j', '综' to 'z', '艺' to 'y', '频' to 'p',
        '视' to 's', '台' to 't', '纪' to 'j', '实' to 's', '体' to 't',
        '育' to 'y', '科' to 'k', '教' to 'j', '财' to 'c', '经' to 'j',
        '少' to 's', '儿' to 'e', '新' to 'x', '闻' to 'w', '乐' to 'l',
        '靓' to 'l', '炫' to 'x', '重' to 'c', '庆' to 'q', '藏' to 'z',
        '广' to 'g', '厦' to 'x', '鹭' to 'l', '闽' to 'm', '赣' to 'g',
    )

    fun charPinyinInitial(ch: Char): Char? {
        if (ch.isLetterOrDigit() && ch.code < 128) return ch.lowercaseChar()
        extraHanziInitials[ch]?.let { return it }
        val cs = gb2312Charset ?: return null
        val bytes = ch.toString().toByteArray(cs)
        if (bytes.size != 2) return null
        val sec = (bytes[0].toInt() and 0xFF) - 160
        val pos = (bytes[1].toInt() and 0xFF) - 160
        val code = sec * 100 + pos
        if (code < boundarySecPos[0] || code >= boundarySecPos.last()) return null
        for (i in boundaryLetters.indices) {
            if (code >= boundarySecPos[i] && code < boundarySecPos[i + 1]) {
                return boundaryLetters[i]
            }
        }
        return null
    }

    fun pinyinInitials(text: String): String {
        if (text.isBlank()) return ""
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val mapped = charPinyinInitial(ch)
            if (mapped != null) sb.append(mapped)
        }
        return sb.toString()
    }

    fun row(index: Int, group: ChannelGroup) =
        ChannelSearchResult(index, group.defaultChannel, index + 1, group.defaultChannel.group ?: group.group)

    /** Input is the full playlist in dial order. Never derive a number from a stream URL. */
    class Index(groups: List<ChannelGroup>) {
        private class Item(val result: ChannelSearchResult) {
            val number = result.channelNumber.toString()
            val title = result.channel.title.lowercase(Locale.US)
            val compact = title.filter(Char::isLetterOrDigit)
            val initials = pinyinInitials(title)
            val category = result.category.orEmpty().lowercase(Locale.US)

            fun rank(q: String, key: String): Int = when {
                number == q -> 0
                number.startsWith(q) -> 1
                title.startsWith(q) -> 2
                key.isNotEmpty() && compact.startsWith(key) -> 3
                key.isNotEmpty() && initials.startsWith(key) -> 4
                title.contains(q) -> 5
                key.isNotEmpty() && compact.contains(key) -> 6
                key.isNotEmpty() && initials.contains(key) -> 7
                category.contains(q) -> 8
                else -> -1
            }
        }

        private val items = groups.mapIndexed { i, group -> Item(row(i, group)) }

        internal fun firstRows() = items.take(50).map { it.result }

        internal fun allRows() = items.map { it.result }

        internal val size: Int get() = items.size

        fun search(query: String, limit: Int = 60): List<ChannelSearchResult> {
            val q = query.trim().lowercase(Locale.US)
            if (q.isEmpty() || limit <= 0) return emptyList()
            val key = q.filter(Char::isLetterOrDigit)
            // Each bucket is already in channel order. Only its first 'limit' rows can win.
            val buckets = Array(9) { ArrayList<ChannelSearchResult>() }
            for (item in items) {
                val rank = item.rank(q, key)
                if (rank >= 0 && buckets[rank].size < limit) buckets[rank].add(item.result)
            }
            return buckets.asSequence().flatten().take(limit).toList()
        }
    }

    /** One index per open LAN console. Concurrent keystrokes share the same parse. */
    internal class Session {
        private var currentSource: String? = null
        private var currentVersion = -1L
        private var index: Index? = null

        @Synchronized
        fun search(
            source: String,
            version: Long,
            query: String,
            returnAllWhenBlank: Boolean = false,
            load: () -> List<ChannelGroup>,
        ): List<ChannelSearchResult> {
            val active = index?.takeIf { source == currentSource && version == currentVersion } ?: run {
                val groups = load()
                if (groups.isEmpty()) return emptyList()
                Index(groups).also {
                    currentSource = source
                    currentVersion = version
                    index = it
                }
            }
            return when {
                query.isBlank() && returnAllWhenBlank -> active.allRows()
                query.isBlank() -> active.firstRows()
                else -> active.search(query)
            }
        }
    }
}
