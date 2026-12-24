package tv.iqtvlite.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Rust `IQM1`（M3U/TXT）与 `IQE1`（XMLTV）紧凑小端二进制帧解码器（纯 Kotlin、无 Android 依赖）。
 *
 * 彻底绕开 `serde_json` + `org.json.JSONObject`，将大源与 10~30MB XMLTV 的 JVM 临时对象峰值
 * 压低一个数量级，并支持直接向 SQLite 流式写入节目单。
 */
internal object NativeBinaryDecoder {
    private const val M3U_MAGIC = 0x314D5149 // "IQM1" LE
    private const val EPG_MAGIC = 0x31455149 // "IQE1" LE
    private const val VERSION: Byte = 1

    private const val FLAG_FROM_TXT = 1 shl 0
    private const val FLAG_RADIO = 1 shl 1
    private const val FLAG_HAS_CATCHUP_DAYS = 1 shl 2

    private data class RawM3uRow(
        val id: Long,
        val fromTxt: Boolean,
        val radio: Boolean,
        val catchupDays: Int?,
        val name: String?,
        val tvgId: String?,
        val tvgName: String?,
        val responseTime: String?,
        val catchupMode: String?,
        val catchupSource: String?,
        val logo: String?,
        val group: String?,
        val userAgent: String?,
        val referrer: String?,
        val groups: List<String>,
        val urls: List<String>,
        val headers: Map<String, String>,
    )

    private class Reader(private val data: ByteArray) {
        private val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

        fun u8(): Int {
            require(buf.remaining() >= 1) { "Unexpected EOF reading u8" }
            return buf.get().toInt() and 0xFF
        }

        fun i32(): Int {
            require(buf.remaining() >= 4) { "Unexpected EOF reading i32" }
            return buf.int
        }

        fun i64(): Long {
            require(buf.remaining() >= 8) { "Unexpected EOF reading i64" }
            return buf.long
        }

        fun str(): String {
            val len = i32()
            require(len >= 0 && len <= buf.remaining()) { "Invalid string length: $len" }
            if (len == 0) return ""
            val pos = buf.position()
            buf.position(pos + len)
            return String(data, pos, len, Charsets.UTF_8)
        }

        fun optNonBlankStr(): String? {
            val len = i32()
            if (len < 0) return null
            require(len <= buf.remaining()) { "Invalid optional string length: $len" }
            if (len == 0) return null
            val pos = buf.position()
            buf.position(pos + len)
            val s = String(data, pos, len, Charsets.UTF_8)
            return s.takeIf { it.isNotBlank() }
        }
    }

    fun decodeM3u(bytes: ByteArray, stableIdFn: (Long, String) -> Long): M3uParser.Playlist {
        val r = Reader(bytes)
        require(r.i32() == M3U_MAGIC) { "Invalid IQM1 magic" }
        require(r.u8().toByte() == VERSION) { "Unsupported IQM1 version" }
        val ok = r.u8() == 1
        if (!ok) {
            throw IllegalArgumentException(r.str().ifBlank { "播放列表解析失败" })
        }

        val epgCount = r.i32()
        require(epgCount >= 0) { "Invalid epgUrl count" }
        var headerEpgUrl: String? = null
        for (i in 0 until epgCount) {
            val u = r.str().trim()
            if (headerEpgUrl == null && u.isNotEmpty()) headerEpgUrl = u
        }

        val rowCount = r.i32()
        require(rowCount >= 0) { "Invalid channel count" }
        val rows = ArrayList<RawM3uRow>(rowCount)
        val counts = HashMap<Long, Int>(rowCount)

        for (i in 0 until rowCount) {
            val id = r.i64()
            counts[id] = (counts[id] ?: 0) + 1
            val flags = r.u8()
            val rawDays = r.i32()
            val catchupDays = if ((flags and FLAG_HAS_CATCHUP_DAYS) != 0 && rawDays >= 0) rawDays else null
            val name = r.optNonBlankStr()
            val tvgId = r.optNonBlankStr()
            val tvgName = r.optNonBlankStr()
            val responseTime = r.optNonBlankStr()
            val catchupMode = r.optNonBlankStr()
            val catchupSource = r.optNonBlankStr()
            val logo = r.optNonBlankStr()
            val group = r.optNonBlankStr()
            val userAgent = r.optNonBlankStr()
            val referrer = r.optNonBlankStr()

            val groupCount = r.i32()
            require(groupCount >= 0) { "Invalid groups count" }
            val groups = if (groupCount == 0) emptyList() else ArrayList<String>(groupCount).apply {
                for (gIdx in 0 until groupCount) {
                    val g = r.str().trim()
                    if (g.isNotEmpty() && g !in this) add(g)
                }
            }

            val urlCount = r.i32()
            require(urlCount >= 0) { "Invalid urls count" }
            val urls = if (urlCount == 0) emptyList() else ArrayList<String>(urlCount).apply {
                for (uIdx in 0 until urlCount) {
                    val u = r.str()
                    if (u.isNotBlank()) add(u)
                }
            }

            val hdrCount = r.i32()
            require(hdrCount >= 0) { "Invalid headers count" }
            val headers: Map<String, String> = if (hdrCount == 0) emptyMap() else LinkedHashMap<String, String>(hdrCount).apply {
                for (hIdx in 0 until hdrCount) {
                    val k = r.str()
                    val v = r.str().trim()
                    if (k.isNotBlank() && v.isNotEmpty()) put(k, v)
                }
            }

            rows.add(
                RawM3uRow(
                    id = id,
                    fromTxt = (flags and FLAG_FROM_TXT) != 0,
                    radio = (flags and FLAG_RADIO) != 0,
                    catchupDays = catchupDays,
                    name = name,
                    tvgId = tvgId,
                    tvgName = tvgName,
                    responseTime = responseTime,
                    catchupMode = catchupMode,
                    catchupSource = catchupSource,
                    logo = logo,
                    group = group,
                    userAgent = userAgent,
                    referrer = referrer,
                    groups = groups,
                    urls = urls,
                    headers = headers,
                )
            )
        }

        val copies = HashMap<Long, Int>()
        val channels = ArrayList<Channel>(rowCount)
        for (i in 0 until rows.size) {
            val row = rows[i]
            val ua = HttpStreamAddress.normalizeUserAgent(row.userAgent)
            val uniqueChannelId = if (row.id != 0L && counts[row.id] == 1) row.id else {
                val key = listOf(
                    row.name,
                    row.group,
                    row.tvgName,
                    ua,
                    row.referrer,
                    if (row.fromTxt || row.headers.isEmpty()) null else row.headers.toSortedMap().toString(),
                    row.urls.sorted().joinToString("\n"),
                ).joinToString("\u0001") { it.orEmpty() }
                val distinct = stableIdFn(row.id, key)
                val copy = copies[distinct] ?: 0
                copies[distinct] = copy + 1
                if (copy == 0) distinct else stableIdFn(distinct, "copy:$copy")
            }
            val parsedGroups = if (row.groups.isNotEmpty()) {
                row.groups
            } else if (!row.group.isNullOrBlank()) {
                buildList {
                    for (part in row.group.split(';')) {
                        val g = part.trim()
                        if (g.isNotEmpty() && g !in this) add(g)
                    }
                }
            } else {
                emptyList()
            }
            for (url in row.urls) {
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true) &&
                    !url.startsWith("rtsp://", true) && !url.startsWith("rtsps://", true) &&
                    !url.startsWith("rtp://", true) && !url.startsWith("udp://", true)
                ) continue
                val address = HttpStreamAddress.resolve(
                    url = url,
                    extinfUserAgent = ua ?: row.headers["User-Agent"],
                    extinfReferrer = row.referrer ?: row.headers["Referer"],
                    extinfHeaders = row.headers,
                )
                if (address.url.startsWith("http", ignoreCase = true) && address.url.toHttpUrlOrNull() == null) continue
                channels.add(
                    Channel(
                        title = row.name ?: row.tvgName ?: address.url,
                        url = address.url,
                        group = parsedGroups.firstOrNull() ?: row.group,
                        logoUrl = row.logo,
                        tvgId = row.tvgId,
                        tvgName = row.tvgName,
                        catchupMode = row.catchupMode,
                        catchupSource = row.catchupSource,
                        responseTimeMs = M3uParser.parseResponseTimeMs(row.responseTime),
                        id = uniqueChannelId,
                        userAgent = address.userAgent,
                        referrer = address.referrer,
                        customHeaders = address.headers,
                        entryIndex = i,
                        radio = row.radio,
                        groups = parsedGroups,
                        catchupDays = row.catchupDays,
                    )
                )
            }
        }
        return M3uParser.Playlist(channels, headerEpgUrl)
    }

    /**
     * 流式扫描 `IQE1` XMLTV 二进制帧（零 `JSONObject` / 零 `EpgProgram` 中间列表），供 `EpgSqlStore` 直写入库。
     * 返回校验后的总节目条数。
     */
    fun streamXmltv(
        bytes: ByteArray,
        onChannel: (id: String, displayNames: List<String>) -> Unit,
        onChannelProgrammesStart: (channelId: String, count: Int) -> Unit = { _, _ -> },
        onProgramme: (channelId: String, startMs: Long, endMs: Long, offsetSec: Int?, title: String) -> Unit,
    ): Int {
        val r = Reader(bytes)
        require(r.i32() == EPG_MAGIC) { "Invalid IQE1 magic" }
        require(r.u8().toByte() == VERSION) { "Unsupported IQE1 version" }
        val ok = r.u8() == 1
        if (!ok) {
            throw IllegalArgumentException(r.str().ifBlank { "XMLTV解析失败" })
        }

        val reportedTotal = r.i32()
        require(reportedTotal >= 0) { "Invalid total programmes" }
        r.u8() // truncated flag

        val chCount = r.i32()
        require(chCount >= 0) { "Invalid channel count" }
        for (i in 0 until chCount) {
            val id = r.str()
            val nameCount = r.i32()
            require(nameCount >= 0) { "Invalid display name count" }
            val names = ArrayList<String>(nameCount)
            for (j in 0 until nameCount) {
                names.add(r.str())
            }
            onChannel(id, names)
        }

        val progChCount = r.i32()
        require(progChCount >= 0) { "Invalid programme channel count" }
        var emitted = 0
        for (i in 0 until progChCount) {
            val chId = r.str()
            val pCount = r.i32()
            require(pCount >= 0) { "Invalid programme count" }
            onChannelProgrammesStart(chId, pCount)
            for (j in 0 until pCount) {
                val startMs = r.i64()
                val endMs = r.i64()
                val rawOff = r.i32()
                val offsetSec = if (rawOff == Int.MIN_VALUE) null else rawOff
                val rawTitle = r.str()
                val cleanTitle = TextSanitize.programTitle(rawTitle) ?: rawTitle
                onProgramme(chId, startMs, endMs, offsetSec, cleanTitle)
                emitted++
            }
        }
        return emitted
    }

    fun decodeXmltvToEpgData(bytes: ByteArray): EpgData {
        val displayNames = HashMap<String, String>()
        val programmes = HashMap<String, ArrayList<EpgProgram>>()
        streamXmltv(
            bytes = bytes,
            onChannel = { id, names ->
                for (key in EpgNormalize.keys(id)) {
                    displayNames.putIfAbsent(key, id)
                }
                for (n in names) {
                    for (key in EpgNormalize.keys(n)) displayNames[key] = id
                }
            },
            onChannelProgrammesStart = { chId, count ->
                programmes[chId] = ArrayList(count)
            },
            onProgramme = { chId, startMs, endMs, offsetSec, cleanTitle ->
                programmes.getOrPut(chId) { ArrayList() }
                    .add(EpgProgram(chId, startMs, endMs, cleanTitle, offsetSec))
            },
        )
        return EpgData(programmes, displayNames)
    }
}
