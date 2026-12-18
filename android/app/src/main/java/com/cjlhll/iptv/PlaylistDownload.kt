package com.cjlhll.iptv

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

    internal fun request(url: String, sourceUa: String, globalUa: String, customHeaders: String): Request {
        val ua = HttpStreamAddress.normalizeUserAgent(sourceUa)
            ?: HttpStreamAddress.normalizeUserAgent(globalUa)
            ?: HttpStreamAddress.DEFAULT_USER_AGENT
        val builder = Request.Builder().url(url).header("User-Agent", ua)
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
