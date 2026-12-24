package tv.iqtvlite.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/**
 * 轻量级 SQLite EPG 索引库（彻底取代 22 秒冷启反序列化 + 50MB 堆常驻的 Java ObjectInputStream `.ser`）。
 *
 * 设计要点：
 * - 冷启打开数据库 + 载入轻量别名表仅需 <20ms，JVM 堆占用 <1MB（PSS 大幅下降）；
 * - 当前节目批量查询与单频道完整节目单均走 `(channel_id, start_ms)` 复合索引，毫秒级返回；
 * - 写入采用单事务 + 预编译 SQLiteStatement，全量更新原子切换，永不产生半截数据。
 */
class EpgSqlHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        runCatching { db.enableWriteAheadLogging() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS aliases (norm_key TEXT PRIMARY KEY, channel_id TEXT NOT NULL)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS programs (
                channel_id TEXT NOT NULL,
                start_ms INTEGER NOT NULL,
                end_ms INTEGER NOT NULL,
                title TEXT NOT NULL,
                offset_sec INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_prog_ch_start ON programs(channel_id, start_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_prog_time ON programs(start_ms, end_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_prog_end ON programs(end_ms)")
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // 为既有 v1 数据库无损补建过期清理索引，不触发 DB_VERSION 升级清库。
        runCatching {
            if (!db.isReadOnly) {
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_prog_end ON programs(end_ms)")
            }
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS meta")
        db.execSQL("DROP TABLE IF EXISTS aliases")
        db.execSQL("DROP TABLE IF EXISTS programs")
        onCreate(db)
    }

    companion object {
        private const val DB_NAME = "epg_index_v2.db"
        private const val DB_VERSION = 1
    }
}

object EpgSqlStore {
    private const val TAG = "EpgSqlStore"

    @Volatile private var helper: EpgSqlHelper? = null
    @Volatile private var index = EpgChannelIndex(emptySet(), emptyMap())
    private val writeLock = Any()

    private fun db(context: Context): SQLiteDatabase {
        val h = helper ?: synchronized(this) {
            helper ?: EpgSqlHelper(context.applicationContext).also { helper = it }
        }
        return h.writableDatabase
    }

    /** 检查当前 SQLite 库是否已存有指定源的有效索引（严格匹配实际写入源，避免备用源伪装为主源）。 */
    fun hasSource(context: Context, source: String): Boolean {
        if (source.isBlank()) return false
        return runCatching {
            val d = db(context)
            d.rawQuery("SELECT v FROM meta WHERE k = 'source'", null).use { c ->
                c.moveToFirst() && c.getString(0) == source
            }
        }.getOrDefault(false)
    }

    private fun hasRequestedSource(context: Context, source: String): Boolean {
        if (source.isBlank()) return false
        return runCatching {
            val d = db(context)
            d.rawQuery("SELECT v FROM meta WHERE k = 'requested_source'", null).use { c ->
                c.moveToFirst() && c.getString(0) == source
            }
        }.getOrDefault(false)
    }

    /**
     * 原子写入 EPG 索引到 SQLite，结合 `epgRetentionDays` 裁剪过期节目并保留同一 EPG 源窗口内的历史回看数据。
     * 返回 false 表示切源竞态下源已失效并被安全丢弃。
     */
    fun replaceAll(context: Context, source: String, data: EpgData, requestedSource: String = source): Boolean {
        val t0 = System.currentTimeMillis()
        val nowMs = t0
        val retentionDays = Prefs.getEpgRetentionDays(context)
        val cutoffMs = nowMs - retentionDays * 86_400_000L
        synchronized(writeLock) {
            if (!BackgroundSourceUpdater.isEffectiveEpgMatch(context, requestedSource)) return false
            val d = db(context)
            val nextIndex: EpgChannelIndex
            var count = 0
            d.beginTransaction()
            try {
                val prevSource = d.rawQuery("SELECT v FROM meta WHERE k = 'source'", null).use { c ->
                    if (c.moveToFirst()) c.getString(0).orEmpty() else ""
                }
                val sameSource = prevSource == source

                d.execSQL("DELETE FROM meta")
                if (!sameSource) {
                    d.execSQL("DELETE FROM aliases")
                    d.execSQL("DELETE FROM programs")
                } else {
                    d.delete("programs", "end_ms < ?", arrayOf(cutoffMs.toString()))
                }

                val insAlias = d.compileStatement("INSERT OR REPLACE INTO aliases(norm_key, channel_id) VALUES(?, ?)")
                for ((k, id) in data.normalizedDisplayNameToChannelId) {
                    insAlias.clearBindings()
                    insAlias.bindString(1, k)
                    insAlias.bindString(2, id)
                    insAlias.executeInsert()
                }
                insAlias.close()

                val delOverlap = if (sameSource) {
                    d.compileStatement("DELETE FROM programs WHERE channel_id = ? AND end_ms > ?")
                } else null
                val insProg = d.compileStatement(
                    "INSERT INTO programs(channel_id, start_ms, end_ms, title, offset_sec) VALUES(?, ?, ?, ?, ?)"
                )
                for ((chId, list) in data.programsByChannelId) {
                    val freshList = list.filter { it.endMillis >= cutoffMs }
                    if (freshList.isEmpty()) continue
                    if (delOverlap != null) {
                        val minStart = freshList.minOf { it.startMillis }
                        delOverlap.clearBindings()
                        delOverlap.bindString(1, chId)
                        delOverlap.bindLong(2, minStart)
                        delOverlap.executeUpdateDelete()
                    }
                    for (p in freshList) {
                        insProg.clearBindings()
                        insProg.bindString(1, chId)
                        insProg.bindLong(2, p.startMillis)
                        insProg.bindLong(3, p.endMillis)
                        insProg.bindString(4, p.title)
                        val off = p.sourceOffsetSeconds
                        if (off == null) insProg.bindNull(5) else insProg.bindLong(5, off.toLong())
                        insProg.executeInsert()
                        count++
                    }
                }
                delOverlap?.close()
                insProg.close()

                val insMeta = d.compileStatement("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)")
                insMeta.bindString(1, "source")
                insMeta.bindString(2, source)
                insMeta.executeInsert()
                insMeta.clearBindings()
                insMeta.bindString(1, "requested_source")
                insMeta.bindString(2, requestedSource)
                insMeta.executeInsert()
                insMeta.clearBindings()
                insMeta.bindString(1, "updated_at")
                insMeta.bindString(2, nowMs.toString())
                insMeta.executeInsert()
                insMeta.close()

                if (sameSource) {
                    d.execSQL("DELETE FROM aliases WHERE channel_id NOT IN (SELECT DISTINCT channel_id FROM programs)")
                }

                val ids = HashSet<String>(maxOf(data.programsByChannelId.size, 64))
                d.rawQuery("SELECT DISTINCT channel_id FROM programs", null).use { c ->
                    while (c.moveToNext()) ids.add(c.getString(0))
                }
                val mergedAliases = if (sameSource) {
                    HashMap<String, String>(maxOf(data.normalizedDisplayNameToChannelId.size, 64)).apply {
                        d.rawQuery("SELECT norm_key, channel_id FROM aliases", null).use { c ->
                            while (c.moveToNext()) put(c.getString(0), c.getString(1))
                        }
                    }
                } else {
                    HashMap(data.normalizedDisplayNameToChannelId)
                }

                check(count > 0) { "No guide entries within retention window" }
                if (!BackgroundSourceUpdater.isEffectiveEpgMatch(context, requestedSource)) return false
                nextIndex = EpgChannelIndex(ids, mergedAliases, requestedSource)
                d.setTransactionSuccessful()
            } finally {
                d.endTransaction()
            }
            index = nextIndex
            Log.i(TAG, "saved programs=$count retentionDays=$retentionDays in ${System.currentTimeMillis() - t0}ms")
            return true
        }
    }

    /**
     * 零 JSON / 零 `EpgProgram` 中间对象直写 SQLite：直接流式消费 Rust `IQE1` 二进制帧，
     * 大幅压低 10~30MB XMLTV 刷新时的 JVM 堆尖峰与 GC 停顿。
     */
    fun replaceFromBinary(
        context: Context,
        source: String,
        bytes: ByteArray,
        requestedSource: String = source,
    ): Boolean {
        val t0 = System.currentTimeMillis()
        val nowMs = t0
        val retentionDays = Prefs.getEpgRetentionDays(context)
        val cutoffMs = nowMs - retentionDays * 86_400_000L
        synchronized(writeLock) {
            if (!BackgroundSourceUpdater.isEffectiveEpgMatch(context, requestedSource)) return false
            val d = db(context)
            val nextIndex: EpgChannelIndex
            var count = 0
            d.beginTransaction()
            try {
                val prevSource = d.rawQuery("SELECT v FROM meta WHERE k = 'source'", null).use { c ->
                    if (c.moveToFirst()) c.getString(0).orEmpty() else ""
                }
                val sameSource = prevSource == source

                d.execSQL("DELETE FROM meta")
                if (!sameSource) {
                    d.execSQL("DELETE FROM aliases")
                    d.execSQL("DELETE FROM programs")
                } else {
                    d.delete("programs", "end_ms < ?", arrayOf(cutoffMs.toString()))
                }

                val parsedAliases = HashMap<String, String>(1024)
                val delOverlap = if (sameSource) {
                    d.compileStatement("DELETE FROM programs WHERE channel_id = ? AND end_ms > ?")
                } else null
                val insProg = d.compileStatement(
                    "INSERT INTO programs(channel_id, start_ms, end_ms, title, offset_sec) VALUES(?, ?, ?, ?, ?)"
                )
                var aliasesFlushed = false
                var channelOverlapCleared = false

                fun flushAliasesOnce() {
                    if (aliasesFlushed) return
                    aliasesFlushed = true
                    val insAlias = d.compileStatement("INSERT OR REPLACE INTO aliases(norm_key, channel_id) VALUES(?, ?)")
                    try {
                        for ((k, id) in parsedAliases) {
                            insAlias.clearBindings()
                            insAlias.bindString(1, k)
                            insAlias.bindString(2, id)
                            insAlias.executeInsert()
                        }
                    } finally {
                        insAlias.close()
                    }
                }

                try {
                    NativeBinaryDecoder.streamXmltv(
                        bytes = bytes,
                        onChannel = { id, names ->
                            for (key in EpgNormalize.keys(id)) {
                                parsedAliases.putIfAbsent(key, id)
                            }
                            for (name in names) {
                                for (key in EpgNormalize.keys(name)) parsedAliases[key] = id
                            }
                        },
                        onChannelProgrammesStart = { _, _ ->
                            flushAliasesOnce()
                            channelOverlapCleared = false
                        },
                        onProgramme = { chId, startMs, endMs, offsetSec, cleanTitle ->
                            if (endMs >= cutoffMs) {
                                if (delOverlap != null && !channelOverlapCleared) {
                                    // Rust 已按 start_ts 升序排列，首条进入窗口的节目即该频道最小 startMs
                                    delOverlap.clearBindings()
                                    delOverlap.bindString(1, chId)
                                    delOverlap.bindLong(2, startMs)
                                    delOverlap.executeUpdateDelete()
                                    channelOverlapCleared = true
                                }
                                insProg.clearBindings()
                                insProg.bindString(1, chId)
                                insProg.bindLong(2, startMs)
                                insProg.bindLong(3, endMs)
                                insProg.bindString(4, cleanTitle)
                                if (offsetSec == null) insProg.bindNull(5) else insProg.bindLong(5, offsetSec.toLong())
                                insProg.executeInsert()
                                count++
                            }
                        },
                    )
                    flushAliasesOnce()
                } finally {
                    delOverlap?.close()
                    insProg.close()
                }

                val insMeta = d.compileStatement("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)")
                insMeta.bindString(1, "source")
                insMeta.bindString(2, source)
                insMeta.executeInsert()
                insMeta.clearBindings()
                insMeta.bindString(1, "requested_source")
                insMeta.bindString(2, requestedSource)
                insMeta.executeInsert()
                insMeta.clearBindings()
                insMeta.bindString(1, "updated_at")
                insMeta.bindString(2, nowMs.toString())
                insMeta.executeInsert()
                insMeta.close()

                if (sameSource) {
                    d.execSQL("DELETE FROM aliases WHERE channel_id NOT IN (SELECT DISTINCT channel_id FROM programs)")
                }

                val ids = HashSet<String>(512)
                d.rawQuery("SELECT DISTINCT channel_id FROM programs", null).use { c ->
                    while (c.moveToNext()) ids.add(c.getString(0))
                }
                val mergedAliases = if (sameSource) {
                    HashMap<String, String>(maxOf(parsedAliases.size, 64)).apply {
                        d.rawQuery("SELECT norm_key, channel_id FROM aliases", null).use { c ->
                            while (c.moveToNext()) put(c.getString(0), c.getString(1))
                        }
                    }
                } else {
                    parsedAliases
                }

                check(count > 0) { "No guide entries within retention window" }
                if (!BackgroundSourceUpdater.isEffectiveEpgMatch(context, requestedSource)) return false
                nextIndex = EpgChannelIndex(ids, mergedAliases, requestedSource)
                d.setTransactionSuccessful()
            } finally {
                d.endTransaction()
            }
            index = nextIndex
            Log.i(TAG, "saved(bin) programs=$count retentionDays=$retentionDays in ${System.currentTimeMillis() - t0}ms")
            return true
        }
    }

    fun clearAll(context: Context) {
        synchronized(writeLock) {
            runCatching {
                val d = db(context)
                d.beginTransaction()
                try {
                    d.execSQL("DELETE FROM meta")
                    d.execSQL("DELETE FROM aliases")
                    d.execSQL("DELETE FROM programs")
                    d.setTransactionSuccessful()
                } finally {
                    d.endTransaction()
                }
            }
            index = EpgChannelIndex(emptySet(), emptyMap())
        }
    }

    /** 仅加载极轻量的别名表 + 频道 ID 集合到内存（<1MB，<20ms），不加载任何节目对象。 */
    fun ensureIndexLoaded(context: Context, source: String): Boolean {
        if (source.isBlank()) return false
        if (index.source == source) return true
        return synchronized(writeLock) {
            if (index.source == source) return true
            if (!hasSource(context, source) && !hasRequestedSource(context, source)) return false
            loadIndex(context, source)
        }
    }

    private fun loadIndex(context: Context, source: String): Boolean {
        return runCatching {
            val d = db(context)
            val aliases = HashMap<String, String>(1024)
            d.rawQuery("SELECT norm_key, channel_id FROM aliases", null).use { c ->
                while (c.moveToNext()) {
                    aliases[c.getString(0)] = c.getString(1)
                }
            }
            val ids = HashSet<String>(512)
            d.rawQuery("SELECT DISTINCT channel_id FROM programs", null).use { c ->
                while (c.moveToNext()) {
                    ids.add(c.getString(0))
                }
            }
            if (ids.isNotEmpty()) index = EpgChannelIndex(ids, aliases, source)
            ids.isNotEmpty()
        }.getOrDefault(false)
    }

    // Drive both indexed seeks from the requested channels. At most one result per station.
    internal fun nowQuery(count: Int): String {
        val values = List(count) { "(?)" }.joinToString(",")
        return """
            WITH wanted(id) AS (VALUES $values)
            SELECT p.channel_id, p.start_ms, p.end_ms, p.title, n.start_ms, n.title
            FROM wanted w
            JOIN programs p ON p.rowid = (
              SELECT rowid FROM programs WHERE channel_id=w.id AND start_ms<=? AND end_ms>?
              ORDER BY start_ms DESC LIMIT 1)
            LEFT JOIN programs n ON n.rowid = (
              SELECT rowid FROM programs WHERE channel_id=w.id AND start_ms>? AND start_ms<=?
              ORDER BY start_ms LIMIT 1)
        """.trimIndent()
    }

    fun queryNowPrograms(context: Context, groups: List<ChannelGroup>, nowMillis: Long): Map<String, NowProgramUi> {
        val snapshot = index
        if (groups.isEmpty() || snapshot.ids.isEmpty()) return emptyMap()
        val offset = Prefs.getEpgOffsetMinutes(context).toLong() * 60_000L
        val now = (nowMillis - offset).toString()
        val end = (nowMillis - offset + 6L * 3600_000L).toString()
        return runCatching {
            val d = db(context)
            val byId = HashMap<String, NowProgramUi>()
            val groupIds = groups.map { snapshot.resolve(it.defaultChannel) }
            val ids = groupIds.filterNotNull().distinct()
            for (batch in ids.chunked(400)) {
                val args = (batch + listOf(now, now, now, end)).toTypedArray()
                d.rawQuery(nowQuery(batch.size), args).use { c ->
                    while (c.moveToNext()) {
                        val start = c.getLong(1) + offset
                        val stop = c.getLong(2) + offset
                        val duration = stop - start
                        val progress = if (duration > 0L) {
                            ((nowMillis - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        byId[c.getString(0)] = NowProgramUi(
                            title = c.getString(3),
                            progress = progress,
                            nextTitle = c.getString(5),
                            startMillis = start,
                            endMillis = stop,
                            nextStartMillis = if (c.isNull(4)) 0L else c.getLong(4) + offset,
                        )
                    }
                }
            }
            if (snapshot !== index) return emptyMap()
            buildMap {
                for ((i, group) in groups.withIndex()) {
                    val ui = byId[groupIds[i]] ?: continue
                    for (variant in group.variants) put(variant.channel.url, ui)
                }
            }
        }.getOrDefault(emptyMap())
    }

    /** 按需查询单个聚焦频道的完整节目单（<2ms）。 */
    fun queryChannelPrograms(context: Context, channel: Channel): List<EpgProgram> {
        val snapshot = index
        val chId = snapshot.resolve(channel) ?: return emptyList()
        val offsetMs = Prefs.getEpgOffsetMinutes(context).toLong() * 60_000L
        return runCatching {
            val d = db(context)
            val out = ArrayList<EpgProgram>(64)
            d.rawQuery(
                "SELECT start_ms, end_ms, title, offset_sec FROM programs WHERE channel_id = ? ORDER BY start_ms ASC",
                arrayOf(chId)
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        EpgProgram(
                            channelId = chId,
                            startMillis = c.getLong(0) + offsetMs,
                            endMillis = c.getLong(1) + offsetMs,
                            title = c.getString(2),
                            sourceOffsetSeconds = if (c.isNull(3)) null else c.getInt(3),
                        )
                    )
                }
            }
            if (snapshot === index) out else emptyList()
        }.getOrDefault(emptyList())
    }
}
