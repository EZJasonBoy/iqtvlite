package tv.iqtvlite.app

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory LRU + versioned disk binary snapshot (`PlaylistSnapshotCache`) cache of parsed
 * channel groups per playlist source URL.
 *
 * Keyed by source URL and validated against raw disk file stamp (`mtime:length`), enabling:
 * - Warm switch / browse: 0 ms RAM hit
 * - Cold start (2nd+ launch): `<15 ms` binary snapshot hit (zero Rust/M3U parse, zero grouping)
 * - First parse / refresh: single-flight Rust binary JNI (`IQM1`) + async atomic snapshot persist
 */
internal object SourcePlaylistCache {
    data class Entry(
        val sourceUrl: String,
        val stamp: String,
        val groups: List<ChannelGroup>,
        val headerEpgUrl: String,
    )

    private const val MAX_ENTRIES = 8
    private val snapshotIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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

    fun put(
        context: Context,
        sourceUrl: String,
        groups: List<ChannelGroup>,
        headerEpgUrl: String,
        fileName: String? = null,
    ) {
        if (sourceUrl.isBlank() || groups.isEmpty()) return
        val resolvedFile = fileName?.takeIf { it.isNotBlank() } ?: PlaylistCache.fileNameForSource(sourceUrl)
        val diskStamp = PlaylistCache.fileStamp(context, resolvedFile)
        val stamp = diskStamp ?: "mem:${groups.size}"
        synchronized(cache) {
            cache[sourceUrl] = Entry(sourceUrl, stamp, groups, headerEpgUrl)
        }
        if (diskStamp != null) {
            val appCtx = context.applicationContext
            val snap = PlaylistSnapshotCache.Snapshot(sourceUrl, diskStamp, headerEpgUrl, groups)
            snapshotIoScope.launch {
                PlaylistSnapshotCache.writeAtomic(appCtx, resolvedFile, snap)
            }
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
     * Loads from RAM cache (0 ms), joins an in-flight cold-start load (single-flight),
     * tries versioned binary disk snapshot (`<15 ms`), or falls back to parsing raw [PlaylistCache]
     * via Rust binary JNI (`IQM1`) and persists a fresh snapshot for subsequent cold starts.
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
            val t0 = SystemClock.elapsedRealtime()
            val derivedFileName = PlaylistCache.fileNameForSource(sourceUrl)
            val candidateFile = explicitFileName?.takeIf { it.isNotBlank() } ?: derivedFileName
            val resolvedFile = withContext(Dispatchers.IO) {
                when {
                    PlaylistCache.fileStamp(context, candidateFile) != null -> candidateFile
                    candidateFile != derivedFileName && PlaylistCache.fileStamp(context, derivedFileName) != null -> derivedFileName
                    else -> null
                }
            }
            if (resolvedFile == null) {
                mine.complete(null)
                return null
            }
            val fileStamp = PlaylistCache.fileStamp(context, resolvedFile)
            if (fileStamp != null) {
                val snapHit = withContext(Dispatchers.IO) {
                    PlaylistSnapshotCache.readIfFresh(context, resolvedFile, sourceUrl, fileStamp)
                }
                if (snapHit != null) {
                    val entry = Entry(sourceUrl, fileStamp, snapHit.groups, snapHit.headerEpgUrl)
                    synchronized(cache) {
                        cache[sourceUrl] = entry
                    }
                    PerfTrace.d { "playlist_load mode=snap groups=${entry.groups.size} ms=${SystemClock.elapsedRealtime() - t0}" }
                    mine.complete(entry)
                    return entry
                }
            }

            val content = withContext(Dispatchers.IO) {
                PlaylistCache.read(context, resolvedFile)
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
            put(context, sourceUrl, groups, headerEpg, fileName = resolvedFile)
            val entry = Entry(sourceUrl, fileStamp ?: "mem:${groups.size}", groups, headerEpg)
            synchronized(cache) {
                cache[sourceUrl] = entry
            }
            PerfTrace.d { "playlist_load mode=parse groups=${entry.groups.size} ms=${SystemClock.elapsedRealtime() - t0}" }
            mine.complete(entry)
            return entry
        } catch (t: Throwable) {
            mine.complete(null)
            throw t
        } finally {
            inflightLoads.remove(sourceUrl, mine)
        }
    }

    /** Downloads a remote source if not yet cached on disk, saves to PlaylistCache, parses & populates RAM + snapshot cache. */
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
        val fileName = PlaylistCache.fileNameForSource(source.url)
        withContext(Dispatchers.IO) {
            PlaylistCache.writeAtomic(context, fileName, content)
        }
        put(context, source.url, groups, headerEpg, fileName = fileName)
        return getIfFresh(context, source.url) ?: Entry(source.url, "", groups, headerEpg)
    }
}
