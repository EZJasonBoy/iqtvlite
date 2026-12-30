package tv.iqtvlite.app

import android.content.Context
import android.os.Build
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit

class SourceConfigLanServer(
    private val appContext: Context,
    private val onPush: (liveSource: String, epgSource: String) -> Unit,
    private val onStateChanged: () -> Unit = {},
    private val onSwitchAndPlay: ((PlaylistSource) -> Unit)? = null,
    private val onPlayChannelUrl: ((String) -> Unit)? = null,
    private val onRemoteControl: ((String) -> Boolean)? = null,
    private val getPlaybackSnapshot: (() -> LanWebServerManager.PlaybackStatusSnapshot?)? = null,
    private val canSwitchAndPlay: () -> Boolean = { onSwitchAndPlay != null },
    private val canPlayChannelUrl: () -> Boolean = { onPlayChannelUrl != null },
) {
    data class Info(
        val ip: String,
        val port: Int,
        val url: String,
    )

    private var server: NanoHTTPD? = null
    private var info: Info? = null

    fun start(): Info {
        val localIp = findLocalIpv4() ?: "127.0.0.1"
        val preferredPorts = if (BuildConfig.APPLICATION_ID.endsWith(".validation"))
            intArrayOf(28081, 28082, 28083, 28084) else intArrayOf(18080, 18081, 19090, 28080, 8080)
        var lastError: Exception? = null
        for (port in preferredPorts) {
            val s = InternalServer(
                port = port,
                appContext = appContext,
                onPush = onPush,
                onStateChanged = onStateChanged,
                onSwitchAndPlay = onSwitchAndPlay,
                onPlayChannelUrl = onPlayChannelUrl,
                onRemoteControl = onRemoteControl,
                getPlaybackSnapshot = getPlaybackSnapshot,
                canSwitchAndPlay = canSwitchAndPlay,
                canPlayChannelUrl = canPlayChannelUrl,
            )
            try {
                // 优先复用固定主端口，关闭后立即重开不至于被迫回退到下一个端口
                s.setServerSocketFactory {
                    java.net.ServerSocket().apply { reuseAddress = true }
                }
                s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                server = s
                info = Info(ip = localIp, port = port, url = "http://$localIp:$port/")
                return info!!
            } catch (e: Exception) {
                s.stop()
                lastError = e
            }
        }

        throw lastError ?: IllegalStateException("LAN server start failed")
    }

    /** 网络切换导致局域网 IP 变化时刷新地址（不重启端口，不断开已有连接）。 */
    fun refreshInfo(): Info? {
        val current = info ?: return null
        val localIp = findLocalIpv4() ?: current.ip
        if (localIp == current.ip) return current
        return Info(ip = localIp, port = current.port, url = "http://$localIp:${current.port}/").also {
            info = it
        }
    }

    fun stop() {
        server?.stop()
        server = null
        info = null
    }

    private fun findLocalIpv4(): String? {
        val ifaces = runCatching { Collections.list(NetworkInterface.getNetworkInterfaces()) }.getOrNull().orEmpty()
        val candidates = ifaces
            .asSequence()
            .filter { runCatching { it.isUp }.getOrDefault(false) }
            .filterNot { runCatching { it.isLoopback }.getOrDefault(true) }
            .flatMap { iface ->
                val name = iface.name.orEmpty().lowercase(Locale.US)
                Collections.list(iface.inetAddresses).asSequence()
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { addr ->
                        val ip = addr.hostAddress?.takeIf { it.isNotBlank() && !it.startsWith("127.") } ?: return@mapNotNull null
                        val priority = when {
                            ip.startsWith("169.254.") -> 4
                            name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") || name.startsWith("p2p") -> 3
                            name.startsWith("eth") || name.startsWith("wlan") || name.startsWith("en") -> 0
                            else -> 1
                        }
                        priority to ip
                    }
            }
            .sortedBy { it.first }
            .map { it.second }
            .toList()
        return candidates.firstOrNull()
    }

    private class InternalServer(
        port: Int,
        private val appContext: Context,
        private val onPush: (liveSource: String, epgSource: String) -> Unit,
        private val onStateChanged: () -> Unit,
        private val onSwitchAndPlay: ((PlaylistSource) -> Unit)?,
        private val onPlayChannelUrl: ((String) -> Unit)?,
        private val onRemoteControl: ((String) -> Boolean)?,
        private val getPlaybackSnapshot: (() -> LanWebServerManager.PlaybackStatusSnapshot?)?,
        private val canSwitchAndPlay: () -> Boolean,
        private val canPlayChannelUrl: () -> Boolean,
    ) : NanoHTTPD(port) {

        override fun serve(session: IHTTPSession): Response {
            val path = (session.uri ?: "/").lowercase(Locale.US)
            if (session.method == Method.OPTIONS) {
                return cors(newFixedLengthResponse(Response.Status.OK, "text/plain", ""))
            }

            return when {
                session.method == Method.GET && (path == "/" || path == "/index.html") -> {
                    cors(newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", SourceConfigWebPage.html(appContext)))
                }

                session.method == Method.GET && path == "/api/ping" -> {
                    val body = JSONObject().apply {
                        put("ok", true)
                        put("appName", runCatching { appContext.getString(R.string.app_name) }.getOrElse { "IQTV Lite" })
                        put("versionName", BuildConfig.VERSION_NAME)
                        put("versionCode", BuildConfig.VERSION_CODE)
                    }.toString()
                    jsonOk(body)
                }

                session.method == Method.GET && path == "/api/state" -> {
                    jsonOk(buildStateJson().toString())
                }

                session.method == Method.POST && path == "/api/push" -> {
                    val payload = parsePayload(session)
                    val live = payload.optString("liveSource", "").trim()
                    val epg = payload.optString("epgSource", "").trim()
                    val name = payload.optString("name", "").trim()
                    if (live.isNotBlank()) {
                        runBlocking {
                            SourceStore.withCatalogLock(appContext) {
                                val current = Prefs.getSources(appContext)
                                val existing = current.firstOrNull { it.url == live }
                                val existingIds = current.map { it.id }.toSet()
                                val item = PlaylistSource(
                                    id = existing?.id ?: PlaylistSources.newId(live, existingIds),
                                    name = name.ifBlank { existing?.name ?: PlaylistSources.defaultNameForUrl(live) },
                                    url = live,
                                    epgUrl = epg.ifBlank { existing?.epgUrl.orEmpty() },
                                    enabled = true,
                                    userAgent = existing?.userAgent.orEmpty(),
                                )
                                val updated = PlaylistSources.upsert(current, item)
                                Prefs.saveCatalog(appContext, updated)
                            }
                        }
                        onStateChanged()
                    }
                    onPush(live, epg)
                    jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
                }

                session.method == Method.POST && path == "/api/sources/save" -> {
                    handleSourcesSave(parsePayload(session))
                }

                session.method == Method.POST && path == "/api/sources/upload" -> {
                    handleSourceUpload(parsePayload(session))
                }

                session.method == Method.POST && path == "/api/sources/delete" -> {
                    handleSourcesDelete(parsePayload(session))
                }

                session.method == Method.POST && path == "/api/sources/refresh" -> {
                    handleSourceRefresh(parsePayload(session))
                }

                session.method == Method.POST && path == "/api/sources/xtream" -> {
                    handleSourceXtream(parsePayload(session))
                }

                session.method == Method.POST && path == "/api/sources/probe" -> {
                    handleSourcesProbe(parsePayload(session))
                }

                session.method == Method.POST && path == "/api/control" -> {
                    val payload = parsePayload(session)
                    val action = payload.optString("action", "").trim().lowercase(Locale.US)
                    if (action.isBlank()) {
                        jsonError("缺少控制指令 action")
                    } else {
                        val handled = onRemoteControl?.invoke(action) == true
                        if (!handled) {
                            jsonError("当前电视界面暂不支持遥控指令：$action")
                        } else {
                            jsonOk(JSONObject().put("ok", true).put("action", action).toString())
                        }
                    }
                }

                session.method == Method.GET && path == "/api/channels" -> {
                    handleChannelsSearch(session)
                }

                session.method == Method.POST && path == "/api/play" -> {
                    val payload = parsePayload(session)
                    val channelUrl = payload.optString("url", "").trim()
                    if (channelUrl.isBlank()) {
                        jsonError("缺少频道地址")
                    } else if (onPlayChannelUrl == null || !canPlayChannelUrl()) {
                        jsonError("电视端尚未进入播放界面，请先完成开播")
                    } else {
                        onPlayChannelUrl.invoke(channelUrl)
                        jsonOk(JSONObject().put("ok", true).toString())
                    }
                }

                session.method == Method.POST && path == "/api/headers" -> {
                    val payload = parsePayload(session)
                    val ua = payload.optString("globalUserAgent", "").trim()
                    val rawHeaders = payload.optString("globalCustomHeaders", "")
                    val normalizedHeaders = PlaylistSources.formatCustomHeaders(
                        PlaylistSources.parseCustomHeaders(rawHeaders)
                    )
                    Prefs.setGlobalUserAgent(appContext, ua)
                    Prefs.setGlobalCustomHeaders(appContext, normalizedHeaders)
                    onStateChanged()
                    jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
                }

                session.method == Method.POST && path == "/api/language" -> {
                    val payload = parsePayload(session)
                    val nextLang = AppLang.parse(payload.optString("language", "zh"))
                    Prefs.setAppLanguage(appContext, nextLang)
                    AppStrings.set(nextLang)
                    onStateChanged()
                    jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
                }

                session.method == Method.POST && path == "/api/display" -> {
                    val payload = parsePayload(session)
                    if (payload.has("uiScale")) {
                        Prefs.setUiScale(appContext, UiScalePreset.parse(payload.optString("uiScale")))
                    }
                    if (payload.has("infoOkMode")) {
                        val mode = if (payload.optString("infoOkMode").equals("direct", ignoreCase = true)) {
                            InfoCardPolicy.InfoOkMode.DIRECT
                        } else {
                            InfoCardPolicy.InfoOkMode.TWO_STEP
                        }
                        Prefs.setInfoOkMode(appContext, mode)
                    }
                    if (payload.has("playbackBufferMin")) {
                        Prefs.setPlaybackBufferMin(
                            appContext,
                            LoadControlTuning.sanitize(payload.optInt("playbackBufferMin", LoadControlTuning.DEFAULT_BUFFER_MIN_MS))
                        )
                    }
                    if (payload.has("autoUpdatePlaylist")) {
                        AutoUpdateConfig.Interval.entries.firstOrNull {
                            it.name.equals(payload.optString("autoUpdatePlaylist"), ignoreCase = true)
                        }?.let { Prefs.setAutoUpdatePlaylist(appContext, it) }
                    }
                    if (payload.has("autoUpdateEpg")) {
                        AutoUpdateConfig.Interval.entries.firstOrNull {
                            it.name.equals(payload.optString("autoUpdateEpg"), ignoreCase = true)
                        }?.let { Prefs.setAutoUpdateEpg(appContext, it) }
                    }
                    if (payload.has("logoPrefetch")) {
                        Prefs.setLogoPrefetchEnabled(appContext, payload.optBoolean("logoPrefetch", true))
                    }
                    if (payload.has("logoLoad")) {
                        val enabled = payload.optBoolean("logoLoad", true)
                        Prefs.setLogoLoadEnabled(appContext, enabled)
                        LogoLoader.setLogoLoadEnabledRuntime(enabled)
                    }
                    if (payload.has("ipStackPreference")) {
                        Prefs.setIpStackPreference(
                            appContext,
                            IpStackPreference.parse(payload.optString("ipStackPreference"))
                        )
                    }
                    if (payload.has("dnsMode")) {
                        Prefs.setDnsMode(
                            appContext,
                            DnsMode.parse(payload.optString("dnsMode"))
                        )
                    }
                    if (payload.has("epgOffsetMinutes")) {
                        Prefs.setEpgOffsetMinutes(
                            appContext,
                            payload.optInt("epgOffsetMinutes", 0)
                        )
                    }
                    if (payload.has("epgEnabled")) {
                        Prefs.setEpgEnabled(appContext, payload.optBoolean("epgEnabled", true))
                    }
                    if (payload.has("drawerEpgMode")) {
                        Prefs.setDrawerEpgMode(
                            appContext,
                            DrawerEpgMode.parse(payload.optString("drawerEpgMode"))
                        )
                    }
                    if (payload.has("webViewPlaybackEnabled")) {
                        Prefs.setWebViewPlaybackEnabled(appContext, payload.optBoolean("webViewPlaybackEnabled", true))
                    }
                    if (payload.has("webQualityPreference")) {
                        Prefs.setWebQualityPreference(
                            appContext,
                            WebQualityPreference.parse(payload.optString("webQualityPreference"))
                        )
                    }
                    onStateChanged()
                    jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
                }

                session.method == Method.POST && path == "/api/remote" -> {
                    val payload = parsePayload(session)
                    if (payload.optBoolean("reset", false)) {
                        Prefs.resetRemoteSettings(appContext)
                        Prefs.setRemoteBindings(appContext, RemoteBindings.DEFAULT)
                    } else {
                        var bindings = Prefs.getRemoteBindings(appContext)
                        if (payload.has("upDown")) {
                            val habit = RemoteHabits.UpDown.entries.firstOrNull {
                                it.name.equals(payload.optString("upDown"), ignoreCase = true)
                            }
                            if (habit != null) {
                                val chKeys = RemoteBindings.deriveChannelKeysEnabled(bindings)
                                bindings = RemoteBindings.applyUpDownHabit(bindings, habit, chKeys)
                                Prefs.setRemoteUpDown(appContext, habit)
                            }
                        }
                        if (payload.has("ok")) {
                            val habit = RemoteHabits.Ok.entries.firstOrNull {
                                it.name.equals(payload.optString("ok"), ignoreCase = true)
                            }
                            if (habit != null) {
                                bindings = RemoteBindings.applyOkHabit(bindings, habit)
                                Prefs.setRemoteOk(appContext, habit)
                            }
                        }
                        if (payload.has("channelKeys")) {
                            val enabled = payload.optBoolean("channelKeys", true)
                            bindings = RemoteBindings.applyChannelKeysHabit(bindings, enabled)
                            Prefs.setRemoteChannelKeys(appContext, enabled)
                        }
                        if (payload.has("digits")) {
                            val habit = RemoteHabits.Digits.entries.firstOrNull {
                                it.name.equals(payload.optString("digits"), ignoreCase = true)
                            }
                            if (habit != null) Prefs.setRemoteDigits(appContext, habit)
                        }
                        if (payload.has("invertUpDown")) {
                            Prefs.setRemoteInvertUpDown(appContext, payload.optBoolean("invertUpDown", false))
                        }
                        Prefs.setRemoteBindings(appContext, bindings)
                    }
                    onStateChanged()
                    jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
                }

                session.method == Method.POST && path == "/api/refresh" -> {
                    val payload = parsePayload(session)
                    val playlist = payload.optBoolean("playlist", true)
                    val epg = payload.optBoolean("epg", false)
                    AutoUpdateScheduler.refreshNow(appContext, playlist = playlist, epg = epg)
                    jsonOk(JSONObject().put("ok", true).toString())
                }

                session.method == Method.GET && path == "/api/backup" -> {
                    val backup = Prefs.exportBackupJson(appContext)
                    cors(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", backup).apply {
                        addHeader("Content-Disposition", "attachment; filename=\"iqtvlite-backup.json\"")
                    })
                }

                session.method == Method.GET && path == "/api/diag" -> {
                    val diagJson = PlaybackDiagCenter.toExportJson(appContext)
                    cors(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", diagJson).apply {
                        addHeader("Content-Disposition", "attachment; filename=\"iqtvlite-diag.json\"")
                    })
                }

                session.method == Method.POST && path == "/api/restore" -> {
                    val payload = parsePayload(session)
                    val raw = payload.optString("backupJson", "").ifBlank { payload.toString() }
                    val ok = runBlocking {
                        SourceStore.withCatalogLock(appContext) {
                            Prefs.importBackupJson(appContext, raw)
                        }
                    }
                    if (!ok) {
                        jsonError("无效的备份 JSON 格式")
                    } else {
                        AppStrings.set(Prefs.getAppLanguage(appContext))
                        LogoLoader.setLogoLoadEnabledRuntime(Prefs.isLogoLoadEnabled(appContext))
                        onStateChanged()
                        jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
                    }
                }

                else -> cors(newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Not Found"))
            }
        }

        private fun handleSourcesSave(payload: JSONObject): Response {
            var resolvedActiveToSwitch: PlaylistSource? = null
            var errorMsg: String? = null
            runBlocking {
                SourceStore.withCatalogLock(appContext) {
                    val current = Prefs.getSources(appContext)
                    var activeId = payload.optString("activeSourceId", Prefs.getActiveSourceId(appContext).orEmpty()).trim()
                    val playNow = payload.optBoolean("playNow", false)
                    val usedIds = current.mapTo(HashSet()) { it.id }

                    val updated: List<PlaylistSource> = when {
                        payload.has("source") -> {
                            val obj = payload.optJSONObject("source")
                            if (obj == null) {
                                errorMsg = "无效的播放源参数"
                                return@withCatalogLock
                            }
                            val url = obj.optString("url", "").trim()
                            if (url.isBlank()) {
                                errorMsg = "播放源地址不能为空"
                                return@withCatalogLock
                            }
                            val rawId = obj.optString("id", "").trim()
                            val existing = current.firstOrNull { it.id == rawId }
                            val itemId = existing?.id ?: rawId.ifBlank { PlaylistSources.newId(url, usedIds) }
                            val item = PlaylistSource(
                                id = itemId,
                                name = obj.optString("name", "").trim().ifBlank { PlaylistSources.defaultNameForUrl(url) },
                                url = url,
                                epgUrl = obj.optString("epgUrl", "").trim(),
                                enabled = obj.optBoolean("enabled", true),
                                userAgent = obj.optString("userAgent", "").trim(),
                            )
                            if (payload.optBoolean("activate", false) || playNow) {
                                activeId = item.id
                            }
                            PlaylistSources.upsert(current, item)
                        }
                        payload.has("sources") -> {
                            val arr = payload.optJSONArray("sources")
                            if (arr == null) {
                                errorMsg = "无效的播放源列表"
                                return@withCatalogLock
                            }
                            val batchIds = HashSet<String>()
                            val parsed = buildList {
                                for (i in 0 until arr.length()) {
                                    val obj = arr.optJSONObject(i) ?: continue
                                    val url = obj.optString("url", "").trim()
                                    if (url.isBlank()) continue
                                    val id = obj.optString("id", "").trim().ifBlank { PlaylistSources.newId("$url#$i", batchIds) }
                                    batchIds.add(id)
                                    val name = obj.optString("name", "").trim().ifBlank { PlaylistSources.defaultNameForUrl(url) }
                                    add(
                                        PlaylistSource(
                                            id = id,
                                            name = name,
                                            url = url,
                                            epgUrl = obj.optString("epgUrl", "").trim(),
                                            enabled = obj.optBoolean("enabled", true),
                                            userAgent = obj.optString("userAgent", "").trim(),
                                        )
                                    )
                                }
                            }
                            if (parsed.isEmpty()) {
                                errorMsg = "至少保留 1 个有效播放源"
                                return@withCatalogLock
                            }
                            parsed
                        }
                        else -> current
                    }

                    // 至少保留 1 个在选台列表展示的源
                    val sanitized = if (updated.any { it.enabled }) updated else {
                        updated.mapIndexed { idx, s -> if (idx == 0) s.copy(enabled = true) else s }
                    }
                    val prevActive = Prefs.getActiveSource(appContext)
                    val resolvedActive = PlaylistSources.activeSource(sanitized, activeId)
                    val activeChanged = resolvedActive != null && (
                        prevActive == null || prevActive.id != resolvedActive.id || prevActive.url != resolvedActive.url
                    )
                    val shouldActivate = playNow || activeChanged
                    if (shouldActivate && resolvedActive != null) {
                        Prefs.saveCatalog(appContext, sanitized)
                        resolvedActiveToSwitch = resolvedActive
                    } else {
                        Prefs.saveCatalog(appContext, sanitized)
                        if (resolvedActive != null && prevActive != null &&
                            resolvedActive.id == prevActive.id && resolvedActive.epgUrl != prevActive.epgUrl
                        ) {
                            Prefs.setEpgSource(appContext, resolvedActive.epgUrl)
                        }
                    }
                }
            }
            errorMsg?.let { return jsonError(it) }
            onStateChanged()
            resolvedActiveToSwitch?.let { target ->
                if (onSwitchAndPlay != null) {
                    onSwitchAndPlay.invoke(target)
                } else {
                    onPush(target.url, target.epgUrl)
                }
            }
            return jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
        }

        private fun handleSourcesDelete(payload: JSONObject): Response {
            val id = payload.optString("id", "").trim()
            if (id.isBlank()) return jsonError("缺少播放源 ID")
            var fallbackToSwitch: PlaylistSource? = null
            var errorMsg: String? = null
            runBlocking {
                SourceStore.withCatalogLock(appContext) {
                    val current = Prefs.getSources(appContext)
                    if (current.size <= 1) {
                        errorMsg = "至少需要保留 1 个播放源"
                        return@withCatalogLock
                    }
                    val remaining = PlaylistSources.remove(current, id)
                    if (remaining.isEmpty()) {
                        errorMsg = "至少需要保留 1 个播放源"
                        return@withCatalogLock
                    }
                    val prevActiveId = Prefs.getActiveSourceId(appContext)
                    val deletedActive = prevActiveId == id || remaining.none { it.id == prevActiveId }
                    val sanitized = if (remaining.any { it.enabled }) remaining else {
                        remaining.mapIndexed { idx, s -> if (idx == 0) s.copy(enabled = true) else s }
                    }
                    if (deletedActive) {
                        val fallback = sanitized.firstOrNull { it.enabled } ?: sanitized.first()
                        // 原子清理已删源的 activeSourceId/liveSource 并推进版本，防止切源失败或杀进程后残留悬空指针
                        Prefs.saveSources(appContext, sanitized, fallback.id)
                        Prefs.setSourceVersion(appContext, Prefs.getSourceVersion(appContext) + 1L)
                        fallbackToSwitch = fallback
                    } else {
                        Prefs.saveCatalog(appContext, sanitized)
                    }
                }
            }
            errorMsg?.let { return jsonError(it) }
            onStateChanged()
            fallbackToSwitch?.let { fallback ->
                if (onSwitchAndPlay != null) {
                    onSwitchAndPlay.invoke(fallback)
                } else {
                    onPush(fallback.url, fallback.epgUrl)
                }
            }
            return jsonOk(JSONObject().put("ok", true).put("state", buildStateJson()).toString())
        }

        private fun handleSourceRefresh(payload: JSONObject): Response {
            val id = payload.optString("id", "").trim()
            if (id.isBlank()) {
                val res = runBlocking { BackgroundSourceUpdater.refreshAllRemoteSources(appContext) }
                onStateChanged()
                return jsonOk(
                    JSONObject()
                        .put("ok", res.succeeded > 0)
                        .put("succeeded", res.succeeded)
                        .put("totalRemote", res.totalRemote)
                        .put("state", buildStateJson())
                        .toString()
                )
            }
            val src = Prefs.getSources(appContext).firstOrNull { it.id == id }
                ?: return jsonError("未找到指定播放源")
            val res = runBlocking { BackgroundSourceUpdater.refreshSingleSource(appContext, src) }
            if (res.isLocal) return jsonError("本地上传列表不支持在线更新")
            if (!res.ok) return jsonError(res.error ?: "更新播放列表失败")
            onStateChanged()
            return jsonOk(
                JSONObject()
                    .put("ok", true)
                    .put("channelCount", res.channelCount)
                    .put("isActive", res.isActive)
                    .put("state", buildStateJson())
                    .toString()
            )
        }

        private fun handleSourceXtream(payload: JSONObject): Response {
            val serverUrl = payload.optString("serverUrl", "").trim()
            val username = payload.optString("username", "").trim()
            val password = payload.optString("password", "")
            val output = XtreamSource.normalizeOutput(payload.optString("output", "ts"))
            val customName = payload.optString("name", "").trim()
            val customEpg = payload.optString("epgUrl", "").trim()
            val userAgent = payload.optString("userAgent", "").trim()
            val playNow = payload.optBoolean("playNow", false)
            val activate = payload.optBoolean("activate", false) || playNow

            if (serverUrl.isBlank() || username.isBlank() || password.isEmpty()) {
                return jsonError("请完整填写 Xtream 服务器地址、用户名和密码")
            }
            val xtreamUrl = XtreamSource.buildUrl(serverUrl, username, password, output)
                ?: return jsonError("Xtream 服务器地址格式无效")
            val effectiveEpg = customEpg.ifBlank { XtreamSource.xmltvUrl(xtreamUrl).orEmpty() }

            var savedItem: PlaylistSource? = null
            runBlocking {
                SourceStore.withCatalogLock(appContext) {
                    val current = Prefs.getSources(appContext)
                    val existing = current.firstOrNull { it.url == xtreamUrl }
                    val usedIds = current.mapTo(HashSet()) { it.id }
                    val item = PlaylistSource(
                        id = existing?.id ?: PlaylistSources.newId(xtreamUrl, usedIds),
                        name = customName.ifBlank { existing?.name ?: PlaylistSources.defaultNameForUrl(xtreamUrl) },
                        url = xtreamUrl,
                        epgUrl = effectiveEpg,
                        enabled = true,
                        userAgent = userAgent.ifBlank { existing?.userAgent.orEmpty() },
                    )
                    val updated = PlaylistSources.upsert(current, item)
                    Prefs.saveCatalog(appContext, updated)
                    savedItem = item
                }
            }
            val item = savedItem ?: return jsonError("保存 Xtream 播放源失败")
            onStateChanged()
            if (activate) {
                if (onSwitchAndPlay != null) {
                    onSwitchAndPlay.invoke(item)
                } else {
                    onPush(item.url, item.epgUrl)
                }
            }
            return jsonOk(
                JSONObject()
                    .put("ok", true)
                    .put("id", item.id)
                    .put("displayUrl", XtreamSource.redactUrl(item.url))
                    .put("state", buildStateJson())
                    .toString()
            )
        }

        private fun handleSourcesProbe(payload: JSONObject): Response {
            val targetId = payload.optString("id", "").trim()
            val all = Prefs.getSources(appContext)
            val targets = if (targetId.isBlank()) all else all.filter { it.id == targetId }
            val globalUa = Prefs.getGlobalUserAgent(appContext)
            val globalHeaders = Prefs.getGlobalCustomHeaders(appContext)

            val results = runBlocking(Dispatchers.IO) {
                val semaphore = Semaphore(4)
                coroutineScope {
                    targets.map { src ->
                        async {
                            semaphore.withPermit {
                                probeSingleSource(src, globalUa, globalHeaders)
                            }
                        }
                    }.awaitAll()
                }
            }
            val arr = JSONArray()
            results.forEach { arr.put(it) }
            return jsonOk(JSONObject().put("ok", true).put("results", arr).toString())
        }

        private suspend fun probeSingleSource(
            src: PlaylistSource,
            globalUa: String,
            globalHeaders: String,
        ): JSONObject {
            val cachedChannels = cachedChannelCount(src.url)
            if (PlaylistSources.isLocalSourceUrl(src.url)) {
                val exists = PlaylistCache.fileStamp(appContext, PlaylistCache.fileNameForSource(src.url)) != null
                return JSONObject().apply {
                    put("id", src.id)
                    put("ok", exists)
                    put("kind", "local")
                    put("latencyMs", 0L)
                    put("cachedChannels", cachedChannels)
                    if (!exists) put("error", "本地缓存文件缺失")
                }
            }
            if (XtreamSource.isXtreamUrl(src.url)) {
                val probe = withTimeoutOrNull(6_000L) {
                    XtreamClient.probeAccount(src.url, src.userAgent, globalUa, globalHeaders, timeoutSec = 5)
                } ?: XtreamClient.ProbeResult(ok = false, latencyMs = 6_000L, error = "连接超时")
                return JSONObject().apply {
                    put("id", src.id)
                    put("ok", probe.ok)
                    put("kind", "xtream")
                    put("latencyMs", probe.latencyMs)
                    put("cachedChannels", cachedChannels)
                    put("status", probe.status)
                    put("activeCons", probe.activeCons)
                    put("maxConnections", probe.maxConnections)
                    put("expDate", probe.expDate)
                    if (!probe.error.isNullOrBlank()) put("error", probe.error)
                }
            }
            return withTimeoutOrNull(6_000L) {
                probeHttpSource(src, globalUa, globalHeaders, cachedChannels)
            } ?: JSONObject().apply {
                put("id", src.id)
                put("ok", false)
                put("kind", "http")
                put("latencyMs", 6_000L)
                put("cachedChannels", cachedChannels)
                put("error", "探测超时")
            }
        }

        private fun cachedChannelCount(sourceUrl: String): Int {
            SourcePlaylistCache.getIfFresh(appContext, sourceUrl)?.groups?.size?.let { if (it > 0) return it }
            val fileName = PlaylistCache.fileNameForSource(sourceUrl)
            val stamp = PlaylistCache.fileStamp(appContext, fileName) ?: return 0
            return PlaylistSnapshotCache.readIfFresh(appContext, fileName, sourceUrl, stamp)?.groups?.size ?: 0
        }

        private fun probeHttpSource(
            src: PlaylistSource,
            globalUa: String,
            globalHeaders: String,
            cachedChannels: Int,
        ): JSONObject {
            val startNs = System.nanoTime()
            return try {
                val baseReq = PlaylistDownload.request(src.url, src.userAgent, globalUa, globalHeaders)
                var code = -1
                var ok = false
                val headCall = NetUtil.okHttpClient.newCall(baseReq.newBuilder().head().build())
                headCall.timeout().timeout(5, TimeUnit.SECONDS)
                headCall.execute().use { resp ->
                    code = resp.code
                    ok = resp.isSuccessful
                }
                if (!ok && code in setOf(400, 403, 405, 501)) {
                    val getReq = baseReq.newBuilder().get().header("Range", "bytes=0-1023").build()
                    val getCall = NetUtil.okHttpClient.newCall(getReq)
                    getCall.timeout().timeout(5, TimeUnit.SECONDS)
                    getCall.execute().use { resp ->
                        code = resp.code
                        ok = resp.isSuccessful || resp.code == 206
                    }
                }
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                JSONObject().apply {
                    put("id", src.id)
                    put("ok", ok)
                    put("kind", "http")
                    put("httpCode", code)
                    put("latencyMs", elapsedMs)
                    put("cachedChannels", cachedChannels)
                    if (!ok) put("error", "HTTP $code")
                }
            } catch (e: Exception) {
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                JSONObject().apply {
                    put("id", src.id)
                    put("ok", false)
                    put("kind", "http")
                    put("latencyMs", elapsedMs)
                    put("cachedChannels", cachedChannels)
                    put("error", e.message?.take(64)?.ifBlank { "连接失败" } ?: "连接失败")
                }
            }
        }

        private fun handleSourceUpload(payload: JSONObject): Response {
            val content = payload.optString("content", "")
            if (content.isBlank()) return jsonError("上传文件内容为空")
            if (content.length > 8 * 1024 * 1024) return jsonError("播放列表文件过大（超过 8MB）")

            val rawName = payload.optString("name", "").trim()
            val cleanBaseName = rawName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .substringBeforeLast('.', rawName)
                .trim()
            val requestedEpg = payload.optString("epgUrl", "").trim()
            val existingIds = Prefs.getSources(appContext).map { it.id }.toSet()
            val id = PlaylistSources.newId("local:${System.currentTimeMillis()}:$cleanBaseName", existingIds)
            val localUrl = "${PlaylistSources.LOCAL_SOURCE_PREFIX}${id}.m3u"

            val playlist = runCatching { M3uParser.parsePlaylist(content, localUrl) }.getOrNull()
            val parsed = playlist?.channels.orEmpty()
            if (parsed.isEmpty()) return jsonError("未在上传文件中解析到有效频道（请检查 M3U / TXT 格式）")

            val detectedEpg = playlist?.headerEpgUrl.orEmpty()
            // 新建空 EPG 源不跨源继承上一个源的 EPG URL（仅使用用户填写或列表自带 x-tvg-url）
            val effectiveEpg = requestedEpg.ifBlank { detectedEpg }

            val item = PlaylistSource(
                id = id,
                name = rawName.ifBlank { cleanBaseName.ifBlank { "本地上传" } },
                url = localUrl,
                epgUrl = effectiveEpg,
                enabled = true,
                userAgent = "",
            )
            val groups = ChannelGrouper.group(parsed)
            val fileName = PlaylistCache.fileNameForSource(localUrl)
            if (!PlaylistCache.writeAtomic(appContext, fileName, content)) {
                return jsonError("电视端保存本地播放列表失败")
            }
            SourcePlaylistCache.put(appContext, localUrl, groups, detectedEpg)

            if (onSwitchAndPlay != null && canSwitchAndPlay()) {
                // 仅更新目录并交由前台切换路径一次性激活与加载缓存，避免二次解析/二次激活/二次 EPG 刷新
                runBlocking {
                    SourceStore.withCatalogLock(appContext) {
                        val updated = PlaylistSources.upsert(Prefs.getSources(appContext), item)
                        Prefs.saveCatalog(appContext, updated)
                    }
                }
                onStateChanged()
                onSwitchAndPlay.invoke(item)
            } else {
                val committed = runBlocking {
                    SourceStore.activate(appContext, item, content, SourceStore.beginChange(appContext))
                }
                if (!committed) return jsonError("电视端保存本地播放列表失败")
                AutoUpdateScheduler.onSourceChanged(appContext, playlistAlreadyFresh = true)
                onStateChanged()
                onPush(item.url, item.epgUrl)
            }
            return jsonOk(
                JSONObject()
                    .put("ok", true)
                    .put("channelCount", parsed.size)
                    .put("state", buildStateJson())
                    .toString()
            )
        }

        private val searchSession = ChannelSearchEngine.Session()

        private fun handleChannelsSearch(session: IHTTPSession): Response {
            val query = session.parameters["q"]?.firstOrNull().orEmpty().trim()
            val returnAll = session.parameters["all"]?.firstOrNull().let { it == "1" || it.equals("true", ignoreCase = true) }
            val version = SourceStore.currentVersion(appContext)
            val liveSource = Prefs.getLiveSource(appContext)
            val results = searchSession.search(liveSource, version, query, returnAllWhenBlank = returnAll) {
                SourcePlaylistCache.getIfFresh(appContext, liveSource)?.groups?.takeIf { it.isNotEmpty() }?.let { return@search it }
                val fileName = liveSource.takeIf { it.isNotBlank() }?.let(PlaylistCache::fileNameForSource)
                    ?: Prefs.getPlaylistFileName(appContext) ?: return@search emptyList()
                runCatching {
                    val content = PlaylistCache.read(appContext, fileName) ?: return@search emptyList()
                    ChannelGrouper.group(M3uParser.parse(content, liveSource))
                }.getOrDefault(emptyList())
            }
            if (version != SourceStore.currentVersion(appContext) || liveSource != Prefs.getLiveSource(appContext)) {
                return jsonOk(JSONObject().put("ok", true).put("channels", JSONArray()).toString())
            }
            val arr = JSONArray().apply {
                results.forEach { item ->
                    put(
                        JSONObject().apply {
                            put("number", item.channelNumber)
                            put("title", item.channel.title)
                            put("group", item.category.orEmpty())
                            put("url", item.channel.url)
                        }
                    )
                }
            }
            return jsonOk(JSONObject().put("ok", true).put("total", results.size).put("channels", arr).toString())
        }

        private fun buildStateJson(): JSONObject {
            val sources = Prefs.getSources(appContext)
            val activeSourceId = Prefs.getActiveSourceId(appContext)
            val bindings = Prefs.getRemoteBindings(appContext)
            val remoteSettings = Prefs.getRemoteSettings(appContext)

            val sourcesArr = JSONArray().apply {
                sources.forEach { s ->
                    put(
                        JSONObject().apply {
                            put("id", s.id)
                            put("name", s.name)
                            put("url", s.url)
                            put("displayUrl", XtreamSource.redactUrl(s.url))
                            put("isXtream", XtreamSource.isXtreamUrl(s.url))
                            put("epgUrl", s.epgUrl)
                            put("enabled", s.enabled)
                            put("userAgent", s.userAgent)
                        }
                    )
                }
            }

            val bindingsArr = JSONArray().apply {
                val lang = Prefs.getAppLanguage(appContext)
                RemoteBindings.CONFIGURABLE_ACTIONS.forEach { action ->
                    val b = bindings.firstOrNull { it.action == action }
                    put(
                        JSONObject().apply {
                            put("action", action.name)
                            put("label", action.localizedLabel(lang))
                            put("labelZh", action.label)
                            put("labelEn", action.labelEn)
                            put("shortKey", RemoteBindings.bindingSummary(b, false, lang))
                            put("longKey", RemoteBindings.bindingSummary(b, true, lang))
                            put("shortKeyZh", RemoteBindings.bindingSummary(b, false, AppLang.ZH))
                            put("longKeyZh", RemoteBindings.bindingSummary(b, true, AppLang.ZH))
                            put("shortKeyEn", RemoteBindings.bindingSummary(b, false, AppLang.EN))
                            put("longKeyEn", RemoteBindings.bindingSummary(b, true, AppLang.EN))
                        }
                    )
                }
            }

            return JSONObject().apply {
                put("ok", true)
                put("language", Prefs.getAppLanguage(appContext).code)
                put("appName", runCatching { appContext.getString(R.string.app_name) }.getOrElse { "IQTV Lite" })
                put("versionName", BuildConfig.VERSION_NAME)
                put("versionCode", BuildConfig.VERSION_CODE)
                put("packageName", BuildConfig.APPLICATION_ID)
                put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                put("androidSdk", Build.VERSION.SDK_INT)

                put("sources", sourcesArr)
                put("activeSourceId", activeSourceId)

                put("globalUserAgent", Prefs.getGlobalUserAgent(appContext))
                put("globalCustomHeaders", Prefs.getGlobalCustomHeaders(appContext))

                put("uiScale", Prefs.getUiScale(appContext).id)
                put("ipStackPreference", Prefs.getIpStackPreference(appContext).id)
                put("dnsMode", Prefs.getDnsMode(appContext).id)
                put("epgOffsetMinutes", Prefs.getEpgOffsetMinutes(appContext))
                put("epgEnabled", Prefs.isEpgEnabled(appContext))
                put("drawerEpgMode", Prefs.getDrawerEpgMode(appContext).id)
                put("infoOkMode", if (Prefs.getInfoOkMode(appContext) == InfoCardPolicy.InfoOkMode.DIRECT) "direct" else "two_step")
                put("playbackBufferMin", Prefs.getPlaybackBufferMin(appContext))
                put("autoUpdatePlaylist", Prefs.getAutoUpdatePlaylist(appContext).name)
                put("autoUpdateEpg", Prefs.getAutoUpdateEpg(appContext).name)
                put("logoPrefetch", Prefs.isLogoPrefetchEnabled(appContext))
                put("logoLoad", Prefs.isLogoLoadEnabled(appContext))
                put("webViewPlaybackEnabled", Prefs.isWebViewPlaybackEnabled(appContext))
                put("webQualityPreference", Prefs.getWebQualityPreference(appContext).id)

                put("remoteUpDown", RemoteBindings.deriveUpDownHabit(bindings).name)
                put("remoteInvertUpDown", remoteSettings.invertUpDown)
                put("remoteOk", RemoteBindings.deriveOkHabit(bindings).name)
                put("remoteDigits", remoteSettings.digits.name)
                put("remoteChannelKeys", RemoteBindings.deriveChannelKeysEnabled(bindings))
                put("remoteBindings", bindingsArr)
                put("webuiBackgroundEnabled", Prefs.isWebUiBackgroundEnabled(appContext))

                getPlaybackSnapshot?.invoke()?.let { snap ->
                    put(
                        "nowPlaying",
                        JSONObject().apply {
                            put("channelTitle", snap.channelTitle)
                            put("channelNumber", snap.channelNumber)
                            put("sourceName", snap.sourceName)
                            put("isPlaying", snap.isPlaying)
                            put("isCatchup", snap.isCatchup)
                            put("isTimeshift", snap.isTimeshift)
                            put("programTitle", snap.programTitle)
                            put("resolution", snap.resolution)
                            put("fps", snap.fps)
                            put("decoder", snap.decoder)
                        }
                    )
                }
            }
        }

        private fun parsePayload(session: IHTTPSession): JSONObject {
            return try {
                // NanoHTTPD 默认按 ISO-8859-1 解析无 charset 的 JSON body，会导致中文每次提交都被二次乱码；
                // 这里直接按 Content-Length 读取原始字节并以 UTF-8 解码，非 JSON 时直接解析已读字节，避免二次读取空流。
                val contentLength = session.headers["content-length"]?.trim()?.toIntOrNull() ?: 0
                if (contentLength in 1..(8 * 1024 * 1024)) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    val input = session.inputStream
                    while (read < contentLength) {
                        val n = input.read(buf, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    val raw = String(buf, 0, read, Charsets.UTF_8).trim()
                    if (raw.startsWith("{")) {
                        return JSONObject(raw)
                    }
                    if (raw.contains("=")) {
                        val parsed = JSONObject()
                        for (pair in raw.split('&')) {
                            val idx = pair.indexOf('=')
                            if (idx <= 0) continue
                            val k = runCatching { java.net.URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrElse { pair.substring(0, idx) }
                            val v = runCatching { java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrElse { pair.substring(idx + 1) }
                            if (k.isNotBlank()) parsed.put(k, v)
                        }
                        if (parsed.length() > 0) return parsed
                    }
                    return JSONObject()
                }
                val files = HashMap<String, String>()
                session.parseBody(files)
                val raw = files["postData"]?.trim().orEmpty()
                if (raw.isNotEmpty() && raw.startsWith("{")) {
                    JSONObject(raw)
                } else {
                    val live = session.parameters["liveSource"]?.firstOrNull().orEmpty()
                    val epg = session.parameters["epgSource"]?.firstOrNull().orEmpty()
                    JSONObject(mapOf("liveSource" to live, "epgSource" to epg))
                }
            } catch (_: Exception) {
                JSONObject()
            }
        }

        private fun jsonOk(body: String): Response =
            cors(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body))

        private fun jsonError(msg: String): Response =
            cors(
                newFixedLengthResponse(
                    Response.Status.BAD_REQUEST,
                    "application/json; charset=utf-8",
                    JSONObject().put("ok", false).put("error", msg).toString(),
                )
            )

        private fun cors(response: Response): Response {
            response.addHeader("Access-Control-Allow-Origin", "*")
            response.addHeader("Access-Control-Allow-Methods", "GET,POST,OPTIONS")
            response.addHeader("Access-Control-Allow-Headers", "Content-Type")
            response.addHeader("Cache-Control", "no-store")
            return response
        }
    }
}
