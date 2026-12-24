package tv.iqtvlite.app

import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

/**
 * 原生 Xtream Codes 账号模型与规范化 URI 编解码器（纯 Kotlin，可 100% JVM 单测）。
 *
 * 在 `PlaylistSource.url` 中采用自包含 URI 形态：
 * - `xtream://<enc_user>:<enc_pass>@<host>[:port][/<basePath>][?output=ts|m3u8]`（对应 http://）
 * - `xtreams://<enc_user>:<enc_pass>@<host>[:port][/<basePath>][?output=ts|m3u8]`（对应 https://）
 *
 * 好处：复用现有多源存储、备份/恢复、自动刷新、M2 二进制快照（.snap）与 EPG 自动识别，
 * 且通过 [redactUrl] / [defaultDisplayName] 确保日志、界面卡片与诊断页永不泄露明文密码。
 */
data class XtreamAccount(
    val serverUrl: String,
    val username: String,
    val password: String,
    val output: String = "ts",
)

object XtreamSource {
    private const val SCHEME_HTTP = "xtream"
    private const val SCHEME_HTTPS = "xtreams"

    fun isXtreamUrl(url: String?): Boolean {
        val clean = url?.trim().orEmpty().lowercase(Locale.US)
        return clean.startsWith("$SCHEME_HTTP://") || clean.startsWith("$SCHEME_HTTPS://")
    }

    fun normalizeOutput(raw: String?): String = when (raw?.trim()?.lowercase(Locale.US)) {
        "m3u8", "hls" -> "m3u8"
        else -> "ts"
    }

    /** 将面板地址 + 账号密码编码为规范 `xtream://` 或 `xtreams://` URI。 */
    fun buildUrl(
        serverUrl: String,
        username: String,
        password: String,
        output: String = "ts",
    ): String? {
        val cleanUser = username.trim()
        if (cleanUser.isEmpty() || password.isEmpty()) return null
        val rawServer = serverUrl.trim().trimEnd('/')
        if (rawServer.isEmpty()) return null
        val normalizedServer = when {
            rawServer.startsWith("http://", ignoreCase = true) -> rawServer
            rawServer.startsWith("https://", ignoreCase = true) -> rawServer
            else -> "http://$rawServer"
        }
        val uri = runCatching { URI(normalizedServer) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val scheme = if (uri.scheme.equals("https", ignoreCase = true)) SCHEME_HTTPS else SCHEME_HTTP
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        val pathPart = uri.rawPath.orEmpty().trimEnd('/')
        val out = normalizeOutput(output)
        return "$scheme://${encodePart(cleanUser)}:${encodePart(password)}@$host$portPart$pathPart?output=$out"
    }

    /** 解码 `xtream://` / `xtreams://` URI 回 [XtreamAccount]。 */
    fun parse(url: String?): XtreamAccount? {
        val trimmed = url?.trim().orEmpty()
        if (!isXtreamUrl(trimmed)) return null
        val isHttps = trimmed.lowercase(Locale.US).startsWith("$SCHEME_HTTPS://")
        val afterScheme = trimmed.substringAfter("://")
        val authorityAndPath = afterScheme.substringBefore('#')
        val query = authorityAndPath.substringAfter('?', "")
        val noQuery = authorityAndPath.substringBefore('?')
        val atIdx = noQuery.lastIndexOf('@')
        if (atIdx <= 0) return null
        val creds = noQuery.substring(0, atIdx)
        val colonIdx = creds.indexOf(':')
        if (colonIdx <= 0) return null
        val user = decodePart(creds.substring(0, colonIdx)).trim()
        val pass = decodePart(creds.substring(colonIdx + 1))
        if (user.isEmpty() || pass.isEmpty()) return null
        val hostAndPath = noQuery.substring(atIdx + 1).trimEnd('/')
        if (hostAndPath.isEmpty()) return null
        val hostPart = hostAndPath.substringBefore('/')
        if (hostPart.isBlank()) return null
        val httpScheme = if (isHttps) "https" else "http"
        val serverUrl = "$httpScheme://$hostAndPath"
        var output = "ts"
        if (query.isNotEmpty()) {
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = pair.substring(0, eq).trim().lowercase(Locale.US)
                val v = decodePart(pair.substring(eq + 1))
                if (k == "output" || k == "ext") {
                    output = normalizeOutput(v)
                }
            }
        }
        return XtreamAccount(serverUrl = serverUrl, username = user, password = pass, output = output)
    }

    fun playerApiUrl(account: XtreamAccount, action: String? = null): String {
        val base = account.serverUrl.trimEnd('/')
        val u = encodePart(account.username)
        val p = encodePart(account.password)
        return if (action.isNullOrBlank()) {
            "$base/player_api.php?username=$u&password=$p"
        } else {
            "$base/player_api.php?username=$u&password=$p&action=$action"
        }
    }

    fun xmltvUrl(account: XtreamAccount): String {
        val base = account.serverUrl.trimEnd('/')
        return "$base/xmltv.php?username=${encodePart(account.username)}&password=${encodePart(account.password)}"
    }

    fun xmltvUrl(url: String): String? = parse(url)?.let(::xmltvUrl)

    /** 脱敏展示 URI：将密码替换为 `***`，防止 UI/日志泄露凭据。 */
    fun redactUrl(url: String): String {
        val account = parse(url) ?: return url
        val scheme = if (account.serverUrl.startsWith("https://", ignoreCase = true)) SCHEME_HTTPS else SCHEME_HTTP
        val hostAndPath = account.serverUrl.substringAfter("://")
        return "$scheme://${account.username}:***@$hostAndPath?output=${account.output}"
    }

    fun defaultDisplayName(url: String): String? {
        val account = parse(url) ?: return null
        val host = account.serverUrl
            .substringAfter("://")
            .substringBefore('/')
            .substringBefore(':')
            .trim()
        return if (host.isNotBlank()) "Xtream · $host" else "Xtream"
    }

    private fun encodePart(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    private fun decodePart(raw: String): String =
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrElse { raw }
}

/**
 * Xtream Codes 网络拉取与 Rust 转换客户端。
 *
 * 先调用 `player_api.php` 快速校验账号与允许输出格式，再并发拉取 `get_live_categories`
 * 与 `get_live_streams`，最终交给 Rust `RustBridge.xtreamToM3u` 一次性产出标准 `#EXTM3U`。
 */
object XtreamClient {
    private const val MAX_JSON_BYTES = 32L * 1024 * 1024

    data class ProbeResult(
        val ok: Boolean,
        val latencyMs: Long,
        val status: String = "",
        val activeCons: String = "",
        val maxConnections: String = "",
        val expDate: String = "",
        val error: String? = null,
    )

    internal fun buildRequest(
        url: String,
        sourceUa: String,
        globalUa: String,
        customHeaders: String,
    ): Request {
        val ua = HttpStreamAddress.normalizeUserAgent(sourceUa)
            ?: HttpStreamAddress.normalizeUserAgent(globalUa)
            ?: HttpStreamAddress.DEFAULT_USER_AGENT
        val builder = Request.Builder().url(url).header("User-Agent", ua)
        for ((key, value) in PlaylistSources.parseCustomHeaders(customHeaders)) {
            if (!key.equals("User-Agent", ignoreCase = true)) builder.header(key, value)
        }
        return builder.build()
    }

    private suspend fun fetchText(
        url: String,
        sourceUa: String,
        globalUa: String,
        customHeaders: String,
        timeoutSec: Long,
    ): String {
        val call = NetUtil.okHttpClient.newCall(buildRequest(url, sourceUa, globalUa, customHeaders))
        call.timeout().timeout(timeoutSec, TimeUnit.SECONDS)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    cont.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                            PlaylistDownload.read(it.body ?: throw IOException("Empty response"), MAX_JSON_BYTES)
                        }
                    })
                }
            })
        }
    }

    /** 拉取 Xtream 面板直播列表并经 Rust 转换为 `#EXTM3U` 文本。 */
    suspend fun fetchAsM3u(
        xtreamUrl: String,
        sourceUa: String,
        globalUa: String,
        customHeaders: String,
        converter: (
            serverUrl: String,
            username: String,
            password: String,
            preferredExt: String,
            profileJson: String,
            categoriesJson: String,
            streamsJson: String,
        ) -> String = RustBridge::xtreamToM3u,
    ): String {
        val account = XtreamSource.parse(xtreamUrl)
            ?: throw IOException("无效的 Xtream 源地址")

        // 1. 先快速校验 profile（错误凭据直接快速失败，不浪费流量拉大列表）
        val profileJson = fetchText(
            XtreamSource.playerApiUrl(account, null),
            sourceUa,
            globalUa,
            customHeaders,
            timeoutSec = 15,
        )
        val probe = parseProbeProfile(profileJson, latencyMs = 0L)
        if (!probe.ok) {
            throw IOException(probe.error ?: "Xtream 认证失败")
        }

        // 2. 并发拉取分类与直播列表（分类失败不阻塞主列表）
        val (categoriesJson, streamsJson) = coroutineScope {
            val catsDeferred = async {
                runCatching {
                    fetchText(
                        XtreamSource.playerApiUrl(account, "get_live_categories"),
                        sourceUa,
                        globalUa,
                        customHeaders,
                        timeoutSec = 20,
                    )
                }.getOrDefault("[]")
            }
            val streamsDeferred = async {
                fetchText(
                    XtreamSource.playerApiUrl(account, "get_live_streams"),
                    sourceUa,
                    globalUa,
                    customHeaders,
                    timeoutSec = 30,
                )
            }
            catsDeferred.await() to streamsDeferred.await()
        }

        val bridgeRaw = converter(
            account.serverUrl,
            account.username,
            account.password,
            account.output,
            profileJson,
            categoriesJson,
            streamsJson,
        )
        return unwrapBridgeM3u(bridgeRaw)
    }

    /** 轻量体检 Xtream 账号：仅请求 `player_api.php`，返回延迟、账号状态与连接占用。 */
    suspend fun probeAccount(
        xtreamUrl: String,
        sourceUa: String,
        globalUa: String,
        customHeaders: String,
        timeoutSec: Long = 5,
    ): ProbeResult {
        val account = XtreamSource.parse(xtreamUrl)
            ?: return ProbeResult(ok = false, latencyMs = 0L, error = "无效的 Xtream 地址")
        val startNs = System.nanoTime()
        return try {
            val body = fetchText(
                XtreamSource.playerApiUrl(account, null),
                sourceUa,
                globalUa,
                customHeaders,
                timeoutSec = timeoutSec,
            )
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            parseProbeProfile(body, elapsedMs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            ProbeResult(ok = false, latencyMs = elapsedMs, error = sanitizeError(e.message))
        }
    }

    /** 纯 Kotlin 解析 `player_api.php` 的 `user_info` 关键字段，JVM 与 Android 行为一致。 */
    internal fun parseProbeProfile(profileJson: String, latencyMs: Long): ProbeResult {
        val raw = profileJson.trim()
        if (!raw.startsWith("{")) {
            return ProbeResult(ok = false, latencyMs = latencyMs, error = "面板返回非 JSON 响应")
        }
        val auth = extractJsonScalar(raw, "auth")
        val status = extractJsonScalar(raw, "status")
        val activeCons = extractJsonScalar(raw, "active_cons")
        val maxConnections = extractJsonScalar(raw, "max_connections")
        val expDate = extractJsonScalar(raw, "exp_date")
        val statusLower = status.lowercase(Locale.US)
        if (statusLower in setOf("expired", "disabled", "banned")) {
            return ProbeResult(
                ok = false,
                latencyMs = latencyMs,
                status = status,
                activeCons = activeCons,
                maxConnections = maxConnections,
                expDate = expDate,
                error = "账号状态异常：$status",
            )
        }
        if (auth == "0" && statusLower != "active") {
            return ProbeResult(
                ok = false,
                latencyMs = latencyMs,
                status = status,
                error = "认证失败（账号或密码错误）",
            )
        }
        if (auth.isEmpty() && status.isEmpty() && !raw.contains("\"user_info\"")) {
            return ProbeResult(ok = false, latencyMs = latencyMs, error = "非标准 Xtream 接口响应")
        }
        return ProbeResult(
            ok = true,
            latencyMs = latencyMs,
            status = status.ifBlank { "Active" },
            activeCons = activeCons,
            maxConnections = maxConnections,
            expDate = expDate,
        )
    }

    private fun unwrapBridgeM3u(bridgeRaw: String): String {
        val parsed = runCatching {
            val obj = JSONObject(bridgeRaw)
            if (obj.has("ok")) {
                val ok = obj.optBoolean("ok", false)
                val body = if (ok) obj.optString("m3u", "") else obj.optString("error", "")
                ok to body
            } else {
                null
            }
        }.getOrNull()
        if (parsed != null) {
            val (ok, body) = parsed
            if (!ok) throw IOException(body.ifBlank { "Xtream 转换失败" })
            if (body.isBlank()) throw IOException("Xtream 转换结果为空")
            return body
        }
        // Fallback for JVM unit tests where Android's org.json stub is not mocked.
        if (bridgeRaw.contains("\"ok\":true") && bridgeRaw.contains("#EXTM3U")) {
            val m3u = extractJsonScalar(bridgeRaw, "m3u")
            if (m3u.isNotBlank()) return m3u
        }
        val err = extractJsonScalar(bridgeRaw, "error").ifBlank { "Xtream 转换失败" }
        throw IOException(err)
    }

    private fun extractJsonScalar(json: String, key: String): String {
        val token = "\"$key\""
        var idx = json.indexOf(token)
        while (idx >= 0) {
            var pos = idx + token.length
            while (pos < json.length && json[pos].isWhitespace()) pos++
            if (pos < json.length && json[pos] == ':') {
                pos++
                while (pos < json.length && json[pos].isWhitespace()) pos++
                if (pos >= json.length) return ""
                return when (json[pos]) {
                    '"' -> readJsonString(json, pos + 1)
                    'n' -> "" // null
                    else -> {
                        val end = json.indexOfAny(charArrayOf(',', '}', ']', '\n', '\r', ' '), pos)
                        if (end < 0) json.substring(pos).trim() else json.substring(pos, end).trim()
                    }
                }
            }
            idx = json.indexOf(token, idx + token.length)
        }
        return ""
    }

    private fun readJsonString(json: String, start: Int): String {
        val sb = StringBuilder()
        var i = start
        while (i < json.length) {
            val c = json[i]
            if (c == '\\' && i + 1 < json.length) {
                when (val next = json[i + 1]) {
                    '"', '\\', '/' -> sb.append(next)
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(next)
                }
                i += 2
                continue
            }
            if (c == '"') break
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun sanitizeError(raw: String?): String {
        val msg = raw?.trim().orEmpty()
        if (msg.isEmpty()) return "连接失败"
        return msg.replace(Regex("password=[^&\\s]+", RegexOption.IGNORE_CASE), "password=***")
    }
}
