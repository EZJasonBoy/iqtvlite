package tv.iqtvlite.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * t172 (F3): executes the playlist / EPG auto-update policy from [AutoUpdateConfig].
 *
 * Why a process-scoped coroutine instead of WorkManager:
 *  - the app has no other WorkManager dependency and the refreshes are short HTTP+parse jobs that
 *    must NOT delay cold start (they run on IO, 0 ms delay, exactly like the existing
 *    [BackgroundSourceUpdater] path);
 *  - the policy is persisted in [Prefs], so a process restart re-evaluates it immediately and the
 *    device reboot case is covered by the startup pass — no periodic worker needed;
 *  - adding WorkManager would ship a new dependency + JobScheduler surface for a ≤30 MB TV app whose
 *    refreshes only matter while the app runs.
 */
object AutoUpdateScheduler {
    private const val TAG = "AutoUpdate"
    private const val TICK_MS = 60_000L
    /** 错峰冷启：等待首帧渲染及初始媒体缓冲稳态建立后再启动后台更新，避免 4.4s 启动 rebuffer。 */
    private const val STARTUP_DELAY_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var started = false
    @Volatile private var startupDone = false
    private val refreshGate = ManualRefreshPolicy.RefreshGate()

    // replay = 1 让 MainActivity 刚切到 PlayerActivity 时不漏收首条结果，消费后立即 clearLastEvent() 防止重建重放。
    private val _events = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun clearReplayedEvent() {
        _events.resetReplayCache()
    }

    /** Idempotent: starts the policy loop once per process (never on the main thread). */
    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        val appContext = context.applicationContext
        scope.launch {
            // t176 (PERF-01): the startup pass now waits for the first frame window instead of
            // competing with cold start for CPU/network. Still off the main thread.
            delay(STARTUP_DELAY_MS)
            // Startup pass: honour "关闭" (no automatic pull at all) and the failure backoff.
            try {
                runDue(appContext, startup = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "startup auto-update tick failed: ${e.message}")
            }
            while (isActive) {
                delay(TICK_MS)
                try {
                    runDue(appContext, startup = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "periodic auto-update tick failed: ${e.message}")
                }
            }
        }
    }

    /**
     * t182 (EPG-SOURCE-SAVE-01 / STARTUP-RESET-02): the ONLY thing a saved source must do.
     *
     * Called after the user actually saved a new playlist/EPG source (not when opening the config
     * screen, so a cancel changes nothing). It re-opens the startup gate and refreshes both sources
     * through this scheduler, so the EPG never takes a second, unsynchronised path
     * (`BackgroundSourceUpdater.refreshAll`) and the last-success/failure bookkeeping stays in one
     * place.
     */
    fun onSourceChanged(context: Context, playlistAlreadyFresh: Boolean = false) {
        val appContext = context.applicationContext
        scope.launch {
            refreshGate.afterCurrent {
                startupDone = false
                var allOk = true
                var attempted = false
                try {
                    val live = Prefs.getLiveSource(appContext)
                    if (live.isNotBlank()) {
                        attempted = true
                        if (playlistAlreadyFresh) {
                            onPlaylistResult(appContext, true)
                        } else {
                            val ok = runCatching { BackgroundSourceUpdater.refreshPlaylistUrgent(appContext) }
                                .getOrDefault(false)
                            onPlaylistResult(appContext, ok)
                            if (!ok) allOk = false
                        }
                    }
                    val epg = BackgroundSourceUpdater.resolveOrDetectEpgSource(appContext)
                    if (epg.isNotBlank() && Prefs.isEpgEnabled(appContext) && Prefs.isEpgUpdateOnPlaylistChange(appContext)) {
                        attempted = true
                        val data = runCatching { BackgroundSourceUpdater.refreshEpg(appContext, epg) }.getOrNull()
                        onEpgResult(appContext, data?.isNetworkSuccess == true)
                        if (data?.isNetworkSuccess != true) allOk = false
                    }
                } finally {
                    startupDone = true
                }
                val lang = Prefs.getAppLanguage(appContext)
                _events.tryEmit(
                    when {
                        !attempted -> AppStrings.tr(lang, "源未配置", "Source not configured")
                        allOk -> AppStrings.tr(lang, "源已更新", "Sources updated")
                        else -> AppStrings.tr(lang, "源更新失败", "Source update failed")
                    }
                )
            }
        }
    }

    /** Manual refresh — bypasses the interval AND the failure backoff (user asked for it). */
    fun refreshNow(context: Context, playlist: Boolean, epg: Boolean) {
        val appContext = context.applicationContext
        scope.launch {
            refreshGate.manual(SourceStore.currentVersion(appContext), playlist, epg) {
                val lang = Prefs.getAppLanguage(appContext)
                if (playlist) {
                    val res = BackgroundSourceUpdater.refreshAllRemoteSources(appContext)
                    val ok = res.succeeded > 0
                    onPlaylistResult(appContext, ok)
                    val msg = when {
                        res.totalRemote > 1 && res.succeeded > 0 ->
                            AppStrings.tr(lang, "已更新 ${res.succeeded}/${res.totalRemote} 个节目列表", "Updated ${res.succeeded}/${res.totalRemote} playlists")
                        ok -> AppStrings.tr(lang, "播放列表已更新", "Playlist updated")
                        else -> AppStrings.tr(lang, "播放列表更新失败", "Playlist update failed")
                    }
                    _events.tryEmit(msg)
                }
                if (epg && Prefs.isEpgEnabled(appContext)) {
                    val source = BackgroundSourceUpdater.resolveOrDetectEpgSource(appContext)
                    val data = if (source.isBlank()) null else BackgroundSourceUpdater.refreshEpg(appContext, source)
                    val ok = data?.isNetworkSuccess == true
                    onEpgResult(appContext, ok)
                    _events.tryEmit(
                        if (ok) AppStrings.tr(lang, "EPG 已更新", "EPG updated")
                        else if (data is EpgLoadResult.Alternate) AppStrings.tr(lang, "正在使用备用节目单", "Using alternate guide")
                        else AppStrings.tr(lang, "EPG 更新失败", "EPG update failed")
                    )
                }
            }
        }
    }

    /**
     * t189 (MANUAL-POLICY-01): THE single manual-EPG entry point. Every caller (settings row, EPG
     * settings row, legacy flag) goes through here so one user action can only ever mean one download.
     */
    fun requestManualEpg(context: Context) {
        refreshNow(context, playlist = false, epg = true)
    }

    /** Test/diagnostic view of the startup gate. */
    fun isStartupDone(): Boolean = startupDone

    private suspend fun runDue(context: Context, startup: Boolean) {
        if (!refreshGate.tryEnter()) return
        try {
            val playlistInterval = Prefs.getAutoUpdatePlaylist(context)
            val epgInterval = Prefs.getAutoUpdateEpg(context)
            val now = System.currentTimeMillis()
            val firstPass = startup && !startupDone

            val playlistDue = AutoUpdateConfig.shouldRefresh(
                interval = playlistInterval,
                lastSuccessAt = Prefs.getPlaylistLastSuccess(context),
                lastFailureAt = Prefs.getPlaylistLastFailure(context),
                failureCount = Prefs.getPlaylistFailCount(context),
                startupRefreshDone = !firstPass,
                now = now,
            )
            val epgDue = Prefs.isEpgEnabled(context) && AutoUpdateConfig.shouldRefresh(
                interval = epgInterval,
                lastSuccessAt = Prefs.getLastEpgUpdateTime(context),
                lastFailureAt = Prefs.getEpgLastFailure(context),
                failureCount = Prefs.getEpgFailCount(context),
                startupRefreshDone = !firstPass,
                now = now,
            )
            if (!playlistDue && !epgDue) {
                if (startup) startupDone = true
                return
            }

            if (playlistDue) {
                Log.i(TAG, "playlist auto refresh (startup=$startup)")
                val ok = BackgroundSourceUpdater.refreshPlaylistUrgent(context)
                onPlaylistResult(context, ok)
            }
            if (epgDue) {
                val source = BackgroundSourceUpdater.resolveOrDetectEpgSource(context)
                if (source.isNotBlank()) {
                    Log.i(TAG, "epg auto refresh (startup=$startup)")
                    val data = BackgroundSourceUpdater.refreshEpg(context, source)
                    onEpgResult(context, data?.isNetworkSuccess == true)
                }
            }
            if (startup) startupDone = true
        } finally {
            refreshGate.exit()
        }
    }

    private fun onPlaylistResult(context: Context, ok: Boolean) {
        val now = System.currentTimeMillis()
        if (ok) Prefs.setPlaylistLastSuccess(context, now) else Prefs.recordPlaylistFailure(context, now)
    }

    private fun onEpgResult(context: Context, ok: Boolean) {
        val now = System.currentTimeMillis()
        // t189 (TEST-01): the transition comes from AutoUpdateConfig, so the scheduler and the tests
        // share one definition of "success clears the backoff".
        val state = if (ok) {
            Prefs.setLastEpgUpdateTime(context, now)
            AutoUpdateConfig.afterSuccess()
        } else {
            AutoUpdateConfig.afterFailure(now, Prefs.getEpgFailCount(context))
        }
        Prefs.setEpgFailureState(context, state.lastFailureAt, state.failCount)
    }
}
