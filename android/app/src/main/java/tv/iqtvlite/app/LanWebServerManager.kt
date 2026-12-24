package tv.iqtvlite.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 进程级局域网 WebUI 后台服务管理器（REQ-U-04）：
 * - App 进入前台运行（首次配源页或播放页）后默认在后台线程自动常驻，退出二维码引导页不停止；
 * - 跨 Activity 切换（MainActivity → PlayerActivity）与配置变更期间平滑热替换回调代理，保持端口不断连；
 * - 严格遵守纯本地开放访问原则（Access-Control-Allow-Origin: *，无额外鉴权/同源拦截）。
 */
object LanWebServerManager {
    private const val TAG = "LanWebServerManager"
    private const val RELEASE_GRACE_MS = 1_500L
    private val SUPPORTED_REMOTE_ACTIONS = setOf(
        "ch_up", "ch_down", "play_pause", "toggle_mute", "vol_up", "vol_down",
        "back_live", "seek_back", "seek_forward",
        "open_drawer", "open_info", "open_settings", "open_search",
        "key_up", "key_down", "key_left", "key_right", "key_ok", "key_back", "key_menu",
    )

    data class PlaybackStatusSnapshot(
        val channelTitle: String = "",
        val channelNumber: Int = 0,
        val sourceName: String = "",
        val isPlaying: Boolean = false,
        val isCatchup: Boolean = false,
        val isTimeshift: Boolean = false,
        val programTitle: String = "",
        val resolution: String = "",
        val fps: String = "",
        val decoder: String = "",
    )

    data class Callbacks(
        val onPush: (liveSource: String, epgSource: String) -> Unit = { _, _ -> },
        val onStateChanged: () -> Unit = {},
        val onSwitchAndPlay: ((PlaylistSource) -> Unit)? = null,
        val onPlayChannelUrl: ((String) -> Unit)? = null,
        val onRemoteControl: ((String) -> Boolean)? = null,
        val getPlaybackSnapshot: (() -> PlaybackStatusSnapshot?)? = null,
    )

    sealed interface ServerState {
        data object Stopped : ServerState
        data object Starting : ServerState
        data class Running(val info: SourceConfigLanServer.Info) : ServerState
        data class Error(val message: String) : ServerState
    }

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "iqtv-lan-webui").apply { isDaemon = true }
    }

    private val owners = LinkedHashMap<Any, Callbacks>()
    @Volatile private var activeCallbacks: Callbacks = Callbacks()
    @Volatile private var appContextRef: Context? = null
    private var server: SourceConfigLanServer? = null
    private var runningInfo: SourceConfigLanServer.Info? = null
    private var pendingStopTask: ScheduledFuture<*>? = null

    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    val state: StateFlow<ServerState> = _state.asStateFlow()

    fun currentInfo(): SourceConfigLanServer.Info? = synchronized(lock) { runningInfo }

    /** 前台页面进入（onStart）时登记回调代理；若后台 WebUI 开关开启，则确保服务在后台运行。 */
    fun acquireForeground(context: Context, owner: Any, callbacks: Callbacks) {
        val appCtx = context.applicationContext
        val shouldRun: Boolean
        synchronized(lock) {
            appContextRef = appCtx
            pendingStopTask?.cancel(false)
            pendingStopTask = null
            owners.remove(owner)
            owners[owner] = callbacks
            activeCallbacks = callbacks
            shouldRun = Prefs.isWebUiBackgroundEnabled(appCtx)
        }
        if (shouldRun) {
            ensureStartedAsync(appCtx)
        } else {
            stopAsync()
        }
    }

    /** 前台页面运行期间更新回调引用（例如 Compose 重组或播放页切源）。 */
    fun updateCallbacks(owner: Any, callbacks: Callbacks) {
        synchronized(lock) {
            if (owners.containsKey(owner)) {
                owners[owner] = callbacks
                if (owners.entries.lastOrNull()?.key === owner) {
                    activeCallbacks = callbacks
                }
            }
        }
    }

    /** 前台页面离开（onStop）时释放引用；若无任何前台页面，延迟 1.5s 释放端口以便跨页无缝衔接。 */
    fun releaseForeground(owner: Any) {
        synchronized(lock) {
            owners.remove(owner)
            val next = owners.entries.lastOrNull()?.value
            if (next != null) {
                activeCallbacks = next
                return
            }
            activeCallbacks = Callbacks()
            pendingStopTask?.cancel(false)
            pendingStopTask = executor.schedule({
                val shouldStop = synchronized(lock) { owners.isEmpty() }
                if (shouldStop) stopLocked()
            }, RELEASE_GRACE_MS, TimeUnit.MILLISECONDS)
        }
    }

    /** 切换「后台局域网控制（WebUI）」开关（默认开启）。 */
    fun setEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        Prefs.setWebUiBackgroundEnabled(appCtx, enabled)
        if (enabled) {
            val hasOwner = synchronized(lock) {
                appContextRef = appCtx
                pendingStopTask?.cancel(false)
                pendingStopTask = null
                owners.isNotEmpty()
            }
            if (hasOwner) ensureStartedAsync(appCtx)
        } else {
            stopAsync()
        }
    }

    /** 手动重试启动（例如网络在冷启后才就绪，用户打开扫码向导页时刷新地址）。 */
    fun ensureRunningIfEnabled(context: Context) {
        val appCtx = context.applicationContext
        if (!Prefs.isWebUiBackgroundEnabled(appCtx)) {
            stopAsync()
            return
        }
        ensureStartedAsync(appCtx)
    }

    private fun ensureStartedAsync(appCtx: Context) {
        executor.execute {
            val activeServer = synchronized(lock) { if (server != null && runningInfo != null) server else null }
            if (activeServer != null) {
                val refreshed = runCatching { activeServer.refreshInfo() }.getOrNull()
                val info = synchronized(lock) {
                    if (refreshed != null && server === activeServer) {
                        runningInfo = refreshed
                    }
                    runningInfo
                }
                if (info != null) _state.value = ServerState.Running(info)
                return@execute
            }
            if (!Prefs.isWebUiBackgroundEnabled(appCtx)) {
                _state.value = ServerState.Stopped
                return@execute
            }
            _state.value = ServerState.Starting
            val created = SourceConfigLanServer(
                appContext = appCtx,
                onPush = { live, epg ->
                    val cb = activeCallbacks
                    mainHandler.post { cb.onPush(live, epg) }
                },
                onStateChanged = {
                    val cb = activeCallbacks
                    mainHandler.post { cb.onStateChanged() }
                },
                onSwitchAndPlay = { src ->
                    val cb = activeCallbacks
                    mainHandler.post { cb.onSwitchAndPlay?.invoke(src) ?: cb.onPush(src.url, src.epgUrl) }
                },
                onPlayChannelUrl = { channelUrl ->
                    val cb = activeCallbacks
                    mainHandler.post { cb.onPlayChannelUrl?.invoke(channelUrl) }
                },
                onRemoteControl = { action ->
                    val cb = activeCallbacks
                    val handler = cb.onRemoteControl
                    if (handler == null || action !in SUPPORTED_REMOTE_ACTIONS) {
                        false
                    } else {
                        mainHandler.post { handler.invoke(action) }
                        true
                    }
                },
                getPlaybackSnapshot = { activeCallbacks.getPlaybackSnapshot?.invoke() },
                canSwitchAndPlay = { activeCallbacks.onSwitchAndPlay != null },
                canPlayChannelUrl = { activeCallbacks.onPlayChannelUrl != null },
            )
            val started = runCatching { created.start() }
            synchronized(lock) {
                val stillWanted = Prefs.isWebUiBackgroundEnabled(appCtx) && owners.isNotEmpty()
                if (!stillWanted) {
                    runCatching { created.stop() }
                    server = null
                    runningInfo = null
                    _state.value = ServerState.Stopped
                    return@execute
                }
                started.onSuccess { info ->
                    server = created
                    runningInfo = info
                    _state.value = ServerState.Running(info)
                    Log.i(TAG, "LAN WebUI running at ${info.url}")
                }.onFailure { err ->
                    runCatching { created.stop() }
                    server = null
                    runningInfo = null
                    val msg = err.message ?: "LAN server start failed"
                    _state.value = ServerState.Error(msg)
                    Log.w(TAG, "LAN WebUI start failed: $msg")
                }
            }
        }
    }

    private fun stopAsync() {
        executor.execute { stopLocked() }
    }

    private fun stopLocked() {
        val toStop = synchronized(lock) {
            pendingStopTask?.cancel(false)
            pendingStopTask = null
            runningInfo = null
            server.also { server = null }
        }
        runCatching { toStop?.stop() }
        _state.value = ServerState.Stopped
    }
}
