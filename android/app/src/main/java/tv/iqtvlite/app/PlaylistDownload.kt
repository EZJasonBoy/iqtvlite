package tv.iqtvlite.app

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody

/** Common network path for setup, switching and background refresh. */
internal object PlaylistDownload {
    private const val MAX_BYTES = 32L * 1024 * 1024

    private val GITHUB_BLOB_REGEX = Regex("""^(https?://)github\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$""", RegexOption.IGNORE_CASE)
    private val GITEE_BLOB_REGEX = Regex("""^(https?://)gitee\.com/([^/]+)/([^/]+)/blob/(.+)$""", RegexOption.IGNORE_CASE)
    private val GITLAB_BLOB_REGEX = Regex("""^(https?://[^/]+/.+?)/-/blob/(.+)$""", RegexOption.IGNORE_CASE)

    /**
     * 自动将 GitHub / Gitee / GitLab 网页预览链接（`/blob/`）规范化为原始文本直链，
     * 避免用户直接粘贴浏览器地址栏里的 `.m3u` / `.txt` 页面链接时拉到 HTML 报错“未找到有效频道”。
     */
    internal fun normalizePlaylistUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        val withoutFragment = trimmed.substringBefore('#')
        val base = withoutFragment.substringBefore('?')
        val query = withoutFragment.substringAfter('?', "")
        GITHUB_BLOB_REGEX.matchEntire(base)?.let { m ->
            val scheme = m.groupValues[1]
            val owner = m.groupValues[2]
            val repo = m.groupValues[3]
            val path = m.groupValues[4]
            val keptQuery = query.takeIf { it.isNotEmpty() && !it.equals("raw=true", ignoreCase = true) && !it.equals("plain=1", ignoreCase = true) }
            return buildString {
                append(scheme).append("raw.githubusercontent.com/").append(owner).append('/').append(repo).append('/').append(path)
                if (keptQuery != null) append('?').append(keptQuery)
            }
        }
        GITEE_BLOB_REGEX.matchEntire(base)?.let { m ->
            val scheme = m.groupValues[1]
            val owner = m.groupValues[2]
            val repo = m.groupValues[3]
            val path = m.groupValues[4]
            return buildString {
                append(scheme).append("gitee.com/").append(owner).append('/').append(repo).append("/raw/").append(path)
                if (query.isNotEmpty()) append('?').append(query)
            }
        }
        GITLAB_BLOB_REGEX.matchEntire(base)?.let { m ->
            return buildString {
                append(m.groupValues[1]).append("/-/raw/").append(m.groupValues[2])
                if (query.isNotEmpty()) append('?').append(query)
            }
        }
        return trimmed
    }

    internal fun request(url: String, sourceUa: String, globalUa: String, customHeaders: String): Request {
        val resolvedUrl = normalizePlaylistUrl(url)
        val ua = HttpStreamAddress.normalizeUserAgent(sourceUa)
            ?: HttpStreamAddress.normalizeUserAgent(globalUa)
            ?: HttpStreamAddress.DEFAULT_USER_AGENT
        val builder = Request.Builder().url(resolvedUrl).header("User-Agent", ua)
        for ((key, value) in PlaylistSources.parseCustomHeaders(customHeaders)) {
            if (!key.equals("User-Agent", ignoreCase = true)) builder.header(key, value)
        }
        return builder.build()
    }

    internal fun read(body: ResponseBody, limit: Long = MAX_BYTES): String {
        // Transparent gzip and chunked responses do not advertise a usable length.
        if (body.contentLength() > limit || body.source().request(limit + 1)) {
            throw IOException("Playlist exceeds ${limit / 1024 / 1024} MiB")
        }
        return body.string() // Preserve OkHttp's BOM and Content-Type charset handling.
    }

    suspend fun fetch(url: String, sourceUa: String, globalUa: String, customHeaders: String): String {
        if (XtreamSource.isXtreamUrl(url)) {
            return XtreamClient.fetchAsM3u(url, sourceUa, globalUa, customHeaders)
        }
        val call = NetUtil.okHttpClient.newCall(request(url, sourceUa, globalUa, customHeaders))
        call.timeout().timeout(30, TimeUnit.SECONDS)
        return suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    result.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                            read(it.body ?: throw IOException("Empty response"))
                        }
                    })
                }
            })
        }
    }
}
