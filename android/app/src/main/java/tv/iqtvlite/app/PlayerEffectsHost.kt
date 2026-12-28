package tv.iqtvlite.app

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay

internal class PlayerActivityWiringCallbacks(
    val playGroupAuto: (Int) -> Unit,
    val playLastChannel: () -> Boolean,
    val handleCatchupSeek: (Long) -> Boolean,
    val returnFromCatchupToLive: (CatchupPlayRequest) -> Boolean,
    val switchToRecent: (RecentChannelUi) -> Boolean,
    val triggerQuickAction: (InfoCardQuickActionId) -> Unit,
    val swapInAppPip: () -> Boolean,
    val exitInAppPip: () -> Unit,
    val prepareDrawerOpen: () -> Unit = {},
    val afterDrawerClose: () -> Unit = {},
)

internal class PlayerActivityWiringState(
    val channelGroups: List<ChannelGroup>,
    val currentGroupIndex: Int,
    val catchupRequest: CatchupPlayRequest?,
    val cardRecentItems: List<RecentChannelUi>,
    val cardQuickActions: List<InfoCardQuickAction>,
    val infoOkMode: InfoCardPolicy.InfoOkMode,
    val isSeekOverlayVisible: Boolean,
)

/**
 * 定时休眠倒计时与低优先级启动更新检查副作用宿主（从 `VideoPlayerScreen` 拆出）。
 */
@Composable
internal fun PlayerBackgroundPoliciesHost(
    context: Context,
    prefs: PlayerPrefsState,
    heavyWorkEnabled: Boolean,
) {
    LaunchedEffect(prefs.sleepTimerEndMs) {
        if (prefs.sleepTimerEndMs <= 0L) {
            prefs.sleepTimerRemainingMs = 0L
            return@LaunchedEffect
        }
        var warnedOneMinute = false
        while (true) {
            val left = prefs.sleepTimerEndMs - SystemClock.elapsedRealtime()
            if (left <= 0L) {
                prefs.sleepTimerRemainingMs = 0L
                prefs.sleepTimerMinutes = 0
                prefs.sleepTimerEndMs = 0L
                Toast.makeText(
                    context,
                    AppStrings.tr(prefs.appLanguage, "定时休眠时间到，正在退出", "Sleep timer ended"),
                    Toast.LENGTH_SHORT,
                ).show()
                (context as? Activity)?.finish()
                break
            }
            prefs.sleepTimerRemainingMs = left
            if (!warnedOneMinute && left <= 60_000L && left > 45_000L) {
                warnedOneMinute = true
                Toast.makeText(
                    context,
                    AppStrings.tr(prefs.appLanguage, "将在 1 分钟后定时休眠关闭", "Sleep timer: 1 min remaining"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            delay(minOf(15_000L, left))
        }
    }

    LaunchedEffect(heavyWorkEnabled) {
        if (heavyWorkEnabled && prefs.autoCheckUpdate && prefs.inlineUpdateState is InlineUpdateState.Idle) {
            val info = runCatching { UpdateChecker.checkUpdateAndGetInfo(context) }.getOrNull()
            if (info?.hasUpdate == true && prefs.inlineUpdateState is InlineUpdateState.Idle) {
                prefs.inlineUpdateState = InlineUpdateState.Available(info)
            }
        }
    }
}

/**
 * 注册 Activity 侧按键与遥控回调（使用 `rememberUpdatedState` 避免频繁 Dispose，从 `VideoPlayerScreen` 拆出）。
 */
@Composable
internal fun PlayerActivityCallbacksHost(
    context: Context,
    uiController: PlayerUiController,
    playback: PlaybackCallbacks,
    infoCard: InfoCardCallbacks,
    state: PlayerActivityWiringState,
    callbacks: PlayerActivityWiringCallbacks,
) {
    val latestState = rememberUpdatedState(state)
    val latestCbs = rememberUpdatedState(callbacks)

    DisposableEffect(Unit) {
        playback.setOnSwapPip { latestCbs.value.swapInAppPip() }
        playback.setOnExitPip { latestCbs.value.exitInAppPip() }
        playback.setOnPrepareDrawerOpen { latestCbs.value.prepareDrawerOpen() }
        playback.setOnAfterDrawerClose { latestCbs.value.afterDrawerClose() }
        playback.setOnExtraBack { false }
        playback.setOnNumberJump { number ->
            val gs = latestState.value.channelGroups
            if (number !in 1..gs.size) false else {
                latestCbs.value.playGroupAuto(number - 1)
                if (Prefs.isShowInfoOnZap(context)) uiController.showInfoCard(focused = false)
                true
            }
        }
        playback.setOnDigitMatchJump { matchIndex ->
            val gs = latestState.value.channelGroups
            val matches = DigitOsdPolicy.matchChannels(uiController.currentDigits.digits, gs, limit = 6)
            val chosen = matches.getOrNull(matchIndex) ?: return@setOnDigitMatchJump false
            if (chosen.groupIndex !in gs.indices) return@setOnDigitMatchJump false
            latestCbs.value.playGroupAuto(chosen.groupIndex)
            if (Prefs.isShowInfoOnZap(context)) uiController.showInfoCard(focused = false)
            true
        }
        playback.setOnChannelStep { direction ->
            val st = latestState.value
            val gs = st.channelGroups
            if (gs.size < 2 || uiController.isBlockingOverlayOpen) return@setOnChannelStep false
            val nextIdx = ((st.currentGroupIndex + direction) % gs.size + gs.size) % gs.size
            latestCbs.value.playGroupAuto(nextIdx)
            if (Prefs.isShowInfoOnZap(context)) uiController.showInfoCard(focused = false)
            true
        }
        playback.setOnPlayLastChannel { latestCbs.value.playLastChannel() }
        playback.setOnCatchupSeek { deltaMs -> latestCbs.value.handleCatchupSeek(deltaMs) }
        playback.setOnReturnToLive {
            val req = latestState.value.catchupRequest ?: return@setOnReturnToLive false
            latestCbs.value.returnFromCatchupToLive(req)
        }
        infoCard.setOpenInfoCardFromOkController {
            val st = latestState.value
            val totalSlots = st.cardRecentItems.size + st.cardQuickActions.size
            val canFocus = InfoCardPolicy.canFocusRecent(
                recentCount = totalSlots,
                catchup = false,
                seekOverlayVisible = st.isSeekOverlayVisible,
            )
            val cur = uiController.currentOverlay as? PlayerOverlay.InfoCard
            val directFocus = InfoCardPolicy.openCardFocusesDirectly(st.infoOkMode) && canFocus
            if (cur != null) {
                if (cur.manual) {
                    if (!cur.focused && canFocus) uiController.focusInfoCard(0)
                    else uiController.noteInfoCardInteraction(promoteManual = true)
                } else {
                    uiController.showInfoCard(focused = directFocus, manual = true)
                }
            } else {
                uiController.showInfoCard(focused = directFocus, manual = true)
            }
            true
        }
        infoCard.setInfoCardFocusedActionController { action ->
            val st = latestState.value
            val items = st.cardRecentItems
            val actions = st.cardQuickActions
            val recentShownCount = items.size
            val totalSlots = recentShownCount + actions.size
            when (action) {
                InfoCardPolicy.FocusedKeyAction.MOVE_LEFT -> uiController.moveInfoCardFocus(-1, totalSlots)
                InfoCardPolicy.FocusedKeyAction.MOVE_RIGHT -> uiController.moveInfoCardFocus(1, totalSlots)
                InfoCardPolicy.FocusedKeyAction.SWITCH -> {
                    val focusIndex = (uiController.currentOverlay as? PlayerOverlay.InfoCard)?.focusIndex ?: 0
                    val idx = InfoCardPolicy.focusTargetIndex(focusIndex, totalSlots)
                    if (idx < recentShownCount) {
                        InfoCardPolicy.resolveRecentTarget(items, idx)?.let { item ->
                            uiController.noteInfoCardInteraction()
                            if (latestCbs.value.switchToRecent(item)) uiController.focusInfoCard(0)
                        }
                    } else {
                        actions.getOrNull(idx - recentShownCount)?.let { act ->
                            latestCbs.value.triggerQuickAction(act.id)
                        }
                    }
                }
                InfoCardPolicy.FocusedKeyAction.EXIT_FOCUS -> uiController.unfocusInfoCard()
                InfoCardPolicy.FocusedKeyAction.NONE -> Unit
            }
            true
        }
        onDispose {
            playback.setOnSwapPip(null)
            playback.setOnExitPip(null)
            playback.setOnPrepareDrawerOpen(null)
            playback.setOnAfterDrawerClose(null)
            playback.setOnExtraBack(null)
            playback.setOnNumberJump(null)
            playback.setOnChannelStep(null)
            playback.setOnPlayLastChannel(null)
            playback.setOnCatchupSeek(null)
            playback.setOnReturnToLive(null)
            infoCard.setOpenInfoCardFromOkController(null)
            infoCard.setInfoCardFocusedActionController(null)
        }
    }
}

internal class PlayerDrawerCallbacks(
    val onBrowseSource: (PlaylistSource, Boolean) -> Unit,
    val onSelectChannel: (Channel) -> Unit,
    val onPlayProgram: (CatchupPlayRequest) -> Unit,
    val onAfterClose: () -> Unit = {},
)

/**
 * 原生 RecyclerView 选台抽屉事件绑定与快照同步宿主（从 `VideoPlayerScreen` 拆出，消除 22-key LaunchedEffect 字节码膨胀）。
 */
@Composable
internal fun PlayerDrawerBindingHost(
    context: Context,
    nativeDrawer: NativeChannelDrawerView,
    sidebarController: SidebarController,
    uiController: PlayerUiController,
    prefs: PlayerPrefsState,
    drawerGroups: List<ChannelGroup>,
    snapshot: NativeChannelDrawerView.Snapshot,
    drawerOpen: Boolean,
    callbacks: PlayerDrawerCallbacks,
) {
    val latestCallbacks = rememberUpdatedState(callbacks)
    val latestDrawerGroups = rememberUpdatedState(drawerGroups)

    DisposableEffect(nativeDrawer) {
        nativeDrawer.listener = object : NativeChannelDrawerView.Listener {
            override fun onPreviewSource(source: PlaylistSource) {
                latestCallbacks.value.onBrowseSource(source, false)
            }
            override fun onSelectSource(source: PlaylistSource) {
                latestCallbacks.value.onBrowseSource(source, true)
            }
            override fun onSelectGroup(group: String, resetFocus: Boolean) {
                sidebarController.selectGroup(group, resetFocus = resetFocus)
            }
            override fun onSelectChannel(channel: Channel) {
                latestCallbacks.value.onSelectChannel(channel)
            }
            override fun onToggleFavorite(channel: Channel) {
                val grp = latestDrawerGroups.value.firstOrNull { g ->
                    g.variants.any { it.channel.url == channel.url }
                }
                val currentFavs = Prefs.getFavoriteUrls(context)
                val alreadyFav = grp?.variants?.any { it.channel.url in currentFavs } ?: (channel.url in currentFavs)
                val added = if (alreadyFav) {
                    val toRemove = grp?.variants?.map { it.channel.url } ?: listOf(channel.url)
                    for (u in toRemove) {
                        if (u in Prefs.getFavoriteUrls(context)) Prefs.toggleFavoriteUrl(context, u)
                    }
                    false
                } else {
                    Prefs.toggleFavoriteUrl(context, grp?.defaultChannel?.url ?: channel.url)
                }
                prefs.favoriteUrls = Prefs.getFavoriteUrls(context)
                val msg = if (added) AppStrings.tr(prefs.appLanguage, "已加入收藏夹", "Added to Favorites")
                else AppStrings.tr(prefs.appLanguage, "已移出收藏夹", "Removed from Favorites")
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            override fun onPlayProgram(request: CatchupPlayRequest) {
                latestCallbacks.value.onPlayProgram(request)
            }
            override fun onClose() {
                latestCallbacks.value.onAfterClose()
                sidebarController.closeDrawer()
                uiController.closeDrawer()
            }
            override fun onActiveColumnChanged(column: DrawerColumn) {
                sidebarController.setActiveColumn(column)
            }
            override fun onFocusedChannelChanged(url: String) {
                sidebarController.focusChannel(url)
            }
        }
        onDispose { nativeDrawer.listener = null }
    }

    LaunchedEffect(snapshot, drawerOpen) {
        nativeDrawer.updateSnapshot(snapshot)
        nativeDrawer.setOpen(drawerOpen)
    }
}
