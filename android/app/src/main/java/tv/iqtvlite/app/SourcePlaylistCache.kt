package tv.iqtvlite.app

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory LRU cache of parsed channel groups per playlist source URL.
 * Keyed by source URL and validated against disk file stamp (mtime + length),
 * enabling TiviMate-style instant (0 ms) source browsing and switching without
 * repeating disk reads, Rust JNI parses, or network downloads.
 */
internal object SourcePlaylistCache {
    data class Entry(
        val sourceUrl: String,
        val stamp: String,
        val groups: List<ChannelGroup>,
        val headerEpgUrl: String,
    )

    private const val MAX_ENTRIES = 8
    private val inflightLoads = ConcurrentHashMap<String, CompletableDeferred<Entry?>>()
    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > MAX_ENTRIES
    }

    fun getIfFresh(context: Context, sourceUrl: String): Entry? {
        if (sourceUrl.isBlank()) return null
        val stamp = PlaylistCache.fileStamp(context, PlaylistCache.fileNameForSource(sourceUrl)) ?: return null
        synchronized(cache) {
            val hit = cache[sourceUrl]
            if (hit != null && hit.stamp == stamp) return hit
        }
        return null
    }

    fun put(context: Context, sourceUrl: String, groups: List<ChannelGroup>, headerEpgUrl: String) {
        if (sourceUrl.isBlank() || groups.isEmpty()) return
        val stamp = PlaylistCache.fileStamp(context, PlaylistCache.fileNameForSource(sourceUrl)) ?: "mem:${groups.size}"
        synchronized(cache) {
            cache[sourceUrl] = Entry(sourceUrl, stamp, groups, headerEpgUrl)
        }
    }

    fun invalidate(sourceUrl: String) {
        if (sourceUrl.isBlank()) return
        synchronized(cache) { cache.remove(sourceUrl) }
    }

    fun clear() {
        synchronized(cache) { cache.clear() }
    }

    /** Retains only the active source URL entry under OS memory pressure (disk cache stays intact). */
    fun trimToActive(activeSourceUrl: String?) {
        synchronized(cache) {
            if (activeSourceUrl.isNullOrBlank()) {
                cache.clear()
                return
            }
            val keep = cache[activeSourceUrl]
            cache.clear()
            if (keep != null) cache[activeSourceUrl] = keep
        }
    }

    internal fun putForTest(sourceUrl: String, groups: List<ChannelGroup>, headerEpgUrl: String = "") {
        synchronized(cache) {
            cache[sourceUrl] = Entry(sourceUrl, "test:${groups.size}", groups, headerEpgUrl)
        }
    }

    internal fun containsForTest(sourceUrl: String): Boolean = synchronized(cache) { cache.containsKey(sourceUrl) }

    internal fun sizeForTest(): Int = synchronized(cache) { cache.size }

    /**
     * Loads from RAM cache (0 ms), joins an in-flight cold-start parse if one is already running
     * for [sourceUrl] (single-flight), or parses from local [PlaylistCache] disk file.
     * Returns null if uncached on disk.
     */
    suspend fun loadCachedOrParse(
        context: Context,
        sourceUrl: String,
        explicitFileName: String? = null,
    ): Entry? {
        if (sourceUrl.isBlank()) return null
        getIfFresh(context, sourceUrl)?.let { return it }

        val mine = CompletableDeferred<Entry?>()
        val existing = inflightLoads.putIfAbsent(sourceUrl, mine)
        if (existing != null) {
            return existing.await()
        }
        try {
            getIfFresh(context, sourceUrl)?.let { hit ->
                mine.complete(hit)
                return hit
            }
            val derivedFileName = PlaylistCache.fileNameForSource(sourceUrl)
            val candidateFile = explicitFileName?.takeIf { it.isNotBlank() } ?: derivedFileName
            val content = withContext(Dispatchers.IO) {
                PlaylistCache.read(context, candidateFile)
                    ?: if (candidateFile != derivedFileName) PlaylistCache.read(context, derivedFileName) else null
            }
            if (content.isNullOrBlank()) {
                mine.complete(null)
                return null
            }
            val (groups, headerEpg) = withContext(Dispatchers.Default) {
                val playlist = M3uParser.parsePlaylist(content, sourceUrl)
                ChannelGrouper.group(playlist.channels) to playlist.headerEpgUrl.orEmpty()
            }
            if (groups.isEmpty()) {
                mine.complete(null)
                return null
            }
            put(context, sourceUrl, groups, headerEpg)
            val entry = getIfFresh(context, sourceUrl) ?: Entry(sourceUrl, "", groups, headerEpg)
            mine.complete(entry)
            return entry
        } catch (t: Throwable) {
            mine.complete(null)
            throw t
        } finally {
            inflightLoads.remove(sourceUrl, mine)
        }
    }

    /** Downloads a remote source if not yet cached on disk, saves to PlaylistCache, parses & populates RAM cache. */
    suspend fun fetchAndCache(
        context: Context,
        source: PlaylistSource,
        globalUserAgent: String,
        globalCustomHeaders: String,
    ): Entry? {
        loadCachedOrParse(context, source.url)?.let { return it }
        if (PlaylistSources.isLocalSourceUrl(source.url)) return null
        val content = PlaylistDownload.fetch(source.url, source.userAgent, globalUserAgent, globalCustomHeaders)
        val (groups, headerEpg) = withContext(Dispatchers.Default) {
            val playlist = M3uParser.parsePlaylist(content, source.url)
            ChannelGrouper.group(playlist.channels) to playlist.headerEpgUrl.orEmpty()
        }
        if (groups.isEmpty()) return null
        withContext(Dispatchers.IO) {
            PlaylistCache.writeAtomic(context, PlaylistCache.fileNameForSource(source.url), content)
        }
        put(context, source.url, groups, headerEpg)
        return getIfFresh(context, source.url) ?: Entry(source.url, "", groups, headerEpg)
    }
}
