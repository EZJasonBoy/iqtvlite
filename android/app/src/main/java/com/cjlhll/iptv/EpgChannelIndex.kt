package com.cjlhll.iptv

/** One guide generation owns its aliases, IDs and memoized matches. Signed stream URLs are irrelevant. */
internal class EpgChannelIndex(
    val ids: Set<String>,
    private val aliases: Map<String, String>,
    val source: String? = null,
) {
    private companion object {
        val trailingQualityRegex = Regex("""(?i)[\s\-_]*(4K|8K|UHD|FHD|HD|SD|1080P|720P|50FPS|60FPS|HDR|超高清|超清|高清|蓝光|标清)+$""")
    }

    private data class Key(val tvgId: String?, val tvgName: String?, val title: String)
    private val resolved = object : LinkedHashMap<Key, String?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, String?>?): Boolean = size > 2048
    }

    @Synchronized
    fun resolve(channel: Channel): String? {
        if (ids.isEmpty()) return null
        val key = Key(channel.tvgId, channel.tvgName, channel.title)
        if (resolved.containsKey(key)) return resolved[key]
        return resolveUncached(channel).also { resolved[key] = it }
    }

    private fun lookupAliases(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed in ids) return trimmed
        for (k in EpgNormalize.keys(trimmed)) {
            val id = aliases[k]
            if (id != null && id in ids) return id
        }
        val stripped = trailingQualityRegex.replace(trimmed, "").trim()
        if (stripped.isNotEmpty() && stripped != trimmed) {
            if (stripped in ids) return stripped
            for (k in EpgNormalize.keys(stripped)) {
                val id = aliases[k]
                if (id != null && id in ids) return id
            }
        }
        return null
    }

    private fun resolveUncached(channel: Channel): String? {
        channel.tvgId?.let { lookupAliases(it)?.let { id -> return id } }
        channel.tvgName?.let { lookupAliases(it)?.let { id -> return id } }
        return lookupAliases(channel.title)
    }
}
