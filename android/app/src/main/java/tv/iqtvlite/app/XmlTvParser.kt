package tv.iqtvlite.app

import java.io.File
import org.json.JSONObject

/** File-based Rust XMLTV parse; gzip detection and timestamps stay in native core. */
object XmlTvParser {
    /**
     * 优先走 Rust 零 JSON 二进制直通入口（`IQE1`）；若遇旧桩无该符号则返回 null 由调用方回退 JSON。
     */
    internal fun parseFileBinaryOrNull(file: File, minEndMs: Long = 0L): ByteArray? =
        try {
            RustBridge.parseXmltvFileBin(file.absolutePath, minEndMs).takeIf { it.isNotEmpty() }
        } catch (_: UnsatisfiedLinkError) {
            null
        }

    fun parseFile(file: File, minEndMs: Long = 0L): EpgData {
        parseFileBinaryOrNull(file, minEndMs)?.let { bytes ->
            return NativeBinaryDecoder.decodeXmltvToEpgData(bytes)
        }
        val raw = if (minEndMs > 0L) {
            try {
                RustBridge.parseXmltvFileSince(file.absolutePath, minEndMs)
            } catch (_: UnsatisfiedLinkError) {
                RustBridge.parseXmltvFile(file.absolutePath)
            }
        } else {
            RustBridge.parseXmltvFile(file.absolutePath)
        }
        val root = JSONObject(raw)
        require(root.optBoolean("ok")) { root.optString("error", "XMLTV解析失败") }
        val displayNames = HashMap<String, String>()
        val channels = root.getJSONArray("channels")
        for (i in 0 until channels.length()) {
            val channel = channels.getJSONArray(i)
            val id = channel.getString(0)
            for (key in EpgNormalize.keys(id)) {
                displayNames.putIfAbsent(key, id)
            }
            val names = channel.getJSONArray(1)
            for (j in 0 until names.length()) {
                for (key in EpgNormalize.keys(names.getString(j))) displayNames[key] = id
            }
        }
        val result = HashMap<String, List<EpgProgram>>()
        val programmes = root.getJSONObject("programmes")
        for (id in programmes.keys()) {
            val rows = programmes.getJSONArray(id)
            result[id] = List(rows.length()) { index ->
                val row = rows.getJSONArray(index)
                val cleanTitle = TextSanitize.programTitle(row.getString(2)) ?: row.getString(2)
                EpgProgram(id, row.getLong(0), row.getLong(1), cleanTitle, if (row.isNull(3)) null else row.getInt(3))
            }
        }
        return EpgData(result, displayNames)
    }
}
