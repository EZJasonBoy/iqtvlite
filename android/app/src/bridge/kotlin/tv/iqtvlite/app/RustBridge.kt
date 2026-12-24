package tv.iqtvlite.app

import android.util.Log

/**
 * Rust core 的极简 JNI 桥。
 *
 * 仅保留 Android 实际调用的 5 个原生入口：版本、M3U/TXT 单轨解析、流式 XMLTV 文件解析与稳定 ID。
 */
object RustBridge {
    private const val TAG = "iqtv-rust"

    init {
        try {
            System.loadLibrary("iqtvlite_capi")
            Log.i(TAG, "Rust core loaded, version=${version()}")
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Failed to load Rust core", e)
        }
    }

    external fun version(): String
    external fun parseM3u(content: String, sourceId: Long): String
    external fun parseM3uBin(content: String, sourceId: Long): ByteArray
    external fun parseXmltvFile(path: String): String
    external fun parseXmltvFileSince(path: String, minEndMs: Long): String
    external fun parseXmltvFileBin(path: String, minEndMs: Long): ByteArray
    external fun stableId(sourceId: Long, providerKey: String): Long
    external fun xtreamToM3u(
        serverUrl: String,
        username: String,
        password: String,
        preferredExt: String,
        profileJson: String,
        categoriesJson: String,
        streamsJson: String,
    ): String
}
