package tv.iqtvlite.app

import java.security.MessageDigest

/** Legacy EPG cache filename hash used by [EpgRepository] to migrate/clean pre-SQLite files. */
object EpgCache {
    fun fileNameForSource(sourceUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sourceUrl.toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() shr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
        return "epg_$hex.xmltv"
    }
}
