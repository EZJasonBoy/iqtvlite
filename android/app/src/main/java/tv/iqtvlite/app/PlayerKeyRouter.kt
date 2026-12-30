package tv.iqtvlite.app

import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 播放器中央电视遥控键路由器：
 * 统一承载按键捕获、数字键 OSD 与匹配跳转、分层 BACK 状态机、长短按分离、
 * 抽屉/阻断层透传拦截与全屏动作分发，彻底剥离 [PlayerActivity] 的键盘复杂度。
 */
internal class PlayerKeyRouter(
    private val host: Host,
) {
    internal interface Host {
        val context: Context
        val scope: CoroutineScope
        val uiController: PlayerUiController
        val sidebarController: SidebarController
        val nativeDrawer: NativeChannelDrawerView
        val isCatchupPlayback: Boolean
        val isInAppPipActive: Boolean
        val isInPipMode: Boolean
        val digitMatchCount: Int
        var digitMatchSelectedIndex: Int
        var digitsMode: RemoteHabits.Digits
        var invertUpDown: Boolean
        var remoteBindings: List<KeyBinding>
        fun refreshUiTransparency()
        fun openDrawerSynced()
        fun closeDrawerSynced()
        fun stepChannel(delta: Int): Boolean
        fun jumpToNumber(number: Int): Boolean
        fun jumpToDigitMatch(matchIndex: Int): Boolean
        fun playLastChannel(): Boolean
        fun catchupSeek(deltaMs: Long): Boolean
        fun returnToLive(): Boolean
        fun openInfoCardFromOk(): Boolean
        fun infoCardFocusedAction(action: InfoCardPolicy.FocusedKeyAction): Boolean
        fun swapPip(): Boolean
        fun exitPip()
        fun finishActivity()
        fun superDispatchKeyEvent(event: KeyEvent): Boolean
    }

    private val uiController: PlayerUiController get() = host.uiController
    private val sidebarController: SidebarController get() = host.sidebarController
    private val remoteBindings: List<KeyBinding> get() = host.remoteBindings

    private var lastBackPressTime: Long = 0L
    private var lastBackPressTimeCatchup: Long = 0L
    private var lastBackPressTimePip: Long = 0L

    private var numberJob: Job? = null
    private var numberConfirmJob: Job? = null

    // 真·长短按分离状态机（仅当按键绑定了长按动作时延迟短按至 ACTION_UP，未绑长按则 ACTION_DOWN 0ms 响应）
    private var pendingLongPressKeyCode: Int? = null
    private var longPressFiredForKey: Int? = null
    private var longPressJob: Job? = null

    // 记录在 ACTION_DOWN 期间引起覆盖层切换的按键，吞掉其成对 ACTION_UP，防穿透误触新弹窗首项
    private val swallowUpKeys = HashSet<Int>(4)

    fun onWindowFocusLost() {
        swallowUpKeys.clear()
    }

    fun onStop() {
        cancelNumberTimers()
        cancelLongPress()
        swallowUpKeys.clear()
        uiController.clearDigits()
    }

    private fun finish() = host.finishActivity()

    private fun cancelNumberTimers() {
        numberJob?.cancel()
        numberJob = null
        numberConfirmJob?.cancel()
        numberConfirmJob = null
    }

    private fun cancelLongPress() {
        longPressJob?.cancel()
        longPressJob = null
        pendingLongPressKeyCode = null
        longPressFiredForKey = null
    }

    private fun restartDigitTimeoutTimer() {
        numberJob?.cancel()
        val mode = host.digitsMode
        numberJob = host.scope.launch {
            delay(DigitOsdPolicy.TIMEOUT_MS)
            when (DigitOsdPolicy.timeoutAction(mode)) {
                DigitOsdPolicy.TimeoutAction.SUBMIT -> submitNumber()
                DigitOsdPolicy.TimeoutAction.CLEAR -> uiController.clearDigits()
            }
        }
    }

    private fun submitNumber() {
        numberJob?.cancel()
        numberJob = null
        val typed = uiController.currentDigits.digits
        if (typed.isEmpty()) return
        val number = typed.toIntOrNull()
        // 修复 P1-2：先切为蓝色确认态并保留 220ms 让用户明确看到确认反馈，再清空隐藏 OSD。
        uiController.markDigitsConfirmed()
        val jumped = host.jumpToDigitMatch(host.digitMatchSelectedIndex) ||
            (number != null && host.jumpToNumber(number))
        if (!jumped) {
            Toast.makeText(
                host.context,
                AppStrings.tr("没有频道 $typed", "Channel $typed not found"),
                Toast.LENGTH_SHORT,
            ).show()
        }
        numberConfirmJob?.cancel()
        numberConfirmJob = host.scope.launch {
            delay(220L)
            uiController.clearDigits()
        }
    }

    private fun calculateSeekStep(repeatCount: Int): Long = when {
        repeatCount == 0 -> 10_000L
        repeatCount < 15 -> 30_000L
        repeatCount < 40 -> 60_000L
        else -> 300_000L
    }

    private fun playerContext(): UiContext =
        if (host.isCatchupPlayback) UiContext.CATCHUP else UiContext.PLAYER_ONLY

    private fun handleCapture(event: KeyEvent): Boolean {
        val req = uiController.currentCapture ?: return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            uiController.cancelCapture()
            return true
        }
        val updated = RemoteBindings.bind(remoteBindings, req.first, event.keyCode, req.second)
        host.remoteBindings = updated
        Prefs.setRemoteBindings(host.context, updated)
        uiController.cancelCapture()
        val lang = AppStrings.current
        val modeLabel = if (req.second) {
            AppStrings.tr(lang, "长按", "long press")
        } else {
            AppStrings.tr(lang, "短按", "short press")
        }
        val keyText = RemoteBindings.keyLabel(event.keyCode, lang)
        val actText = req.first.localizedLabel(lang)
        Toast.makeText(
            host.context,
            AppStrings.tr(lang, "已将 [$keyText] 设为「$actText」$modeLabel", "Bound [$keyText] to \"$actText\" ($modeLabel)"),
            Toast.LENGTH_SHORT,
        ).show()
        return true
    }

    /** 统一动作执行器：任何键值（默认键或自定义键、短按或长按）均走同一入口，零固定键死角。 */
    private fun executePlayerAction(action: RemoteAction, repeatCount: Int): Boolean {
        return when (action) {
            RemoteAction.CHANNEL_UP -> host.stepChannel(RemoteHabits.channelStepDelta(isChannelUp = true, invertUpDown = host.invertUpDown))
            RemoteAction.CHANNEL_DOWN -> host.stepChannel(RemoteHabits.channelStepDelta(isChannelUp = false, invertUpDown = host.invertUpDown))
            RemoteAction.OPEN_DRAWER -> {
                host.openDrawerSynced()
                true
            }
            RemoteAction.OPEN_SEARCH -> {
                uiController.openSearchDialog()
                true
            }
            RemoteAction.OPEN_SETTINGS -> {
                uiController.openSettings()
                true
            }
            RemoteAction.SHOW_INFO -> {
                val cur = uiController.currentOverlay
                if (cur is PlayerOverlay.InfoCard) {
                    if (!cur.focused) {
                        if (!host.openInfoCardFromOk()) uiController.showInfoCard(focused = false, manual = true)
                    } else {
                        uiController.noteInfoCardInteraction(promoteManual = true)
                    }
                } else {
                    if (!host.openInfoCardFromOk()) {
                        uiController.showInfoCard(focused = false, manual = true)
                    }
                }
                true
            }
            RemoteAction.RECENT_CHANNELS -> {
                uiController.openRecentDialog()
                true
            }
            RemoteAction.LAST_CHANNEL -> {
                if (repeatCount == 0) host.playLastChannel() else true
            }
            RemoteAction.RETURN_LIVE -> {
                if (host.isCatchupPlayback) host.returnToLive() else false
            }
            RemoteAction.SEEK_BACK -> {
                val step = calculateSeekStep(repeatCount)
                host.catchupSeek(-step)
            }
            RemoteAction.SEEK_FORWARD -> {
                val step = calculateSeekStep(repeatCount)
                host.catchupSeek(step)
            }
            RemoteAction.EXIT_APP -> {
                finish()
                true
            }
            else -> false
        }
    }

    internal fun handleBackKey(): Boolean {
        val nowMs = System.currentTimeMillis()
        val within2s = when {
            host.isInAppPipActive -> nowMs - lastBackPressTimePip <= 2000L
            host.isCatchupPlayback -> nowMs - lastBackPressTimeCatchup <= 2000L
            else -> nowMs - lastBackPressTime <= 2000L
        }
        when (uiController.decideBack(catchup = host.isCatchupPlayback, lastBackWithin2s = within2s, inAppPipActive = host.isInAppPipActive)) {
            BackKeyPolicy.Action.CLOSE_UPDATE_DIALOG -> uiController.closeUpdateDialog()
            BackKeyPolicy.Action.CLOSE_SEARCH_DIALOG -> uiController.closeSearchDialog()
            BackKeyPolicy.Action.CLOSE_AUDIO_DIALOG -> uiController.closeAudioDialog()
            BackKeyPolicy.Action.CLOSE_SUBTITLE_DIALOG -> uiController.closeSubtitleDialog()
            BackKeyPolicy.Action.CLOSE_RECENT -> uiController.closeRecentDialog()
            BackKeyPolicy.Action.CLOSE_VIDEO_QUALITY_DIALOG -> uiController.closeVideoQualityDialog()
            BackKeyPolicy.Action.CLOSE_QUALITY_DIALOG -> uiController.closeQualityDialog()
            BackKeyPolicy.Action.CLOSE_DRAWER -> host.closeDrawerSynced()
            BackKeyPolicy.Action.SETTINGS_BACK_TO_ROOT -> uiController.settingsBackToRoot()
            BackKeyPolicy.Action.CLOSE_SETTINGS -> uiController.closeSettings()
            BackKeyPolicy.Action.INFO_CARD_UNFOCUS -> uiController.unfocusInfoCard()
            BackKeyPolicy.Action.INFO_CARD_CLOSE -> uiController.hideInfoCard()
            BackKeyPolicy.Action.TOAST_EXIT_PIP -> {
                lastBackPressTimePip = nowMs
                Toast.makeText(host.context, AppStrings.tr("再按一次返回退出多画面", "Press Back again to exit Multi-view"), Toast.LENGTH_SHORT).show()
            }
            BackKeyPolicy.Action.EXIT_PIP -> {
                host.exitPip()
                lastBackPressTimePip = 0L
            }
            BackKeyPolicy.Action.TOAST_RETURN_LIVE -> {
                lastBackPressTimeCatchup = nowMs
                Toast.makeText(host.context, AppStrings.tr("再按一次返回直播", "Press Back again to return live"), Toast.LENGTH_SHORT).show()
            }
            BackKeyPolicy.Action.RETURN_LIVE -> {
                host.returnToLive()
                lastBackPressTimeCatchup = 0L
            }
            BackKeyPolicy.Action.TOAST_EXIT -> {
                if (!Prefs.isDoubleBackExitEnabled(host.context)) {
                    finish()
                } else {
                    lastBackPressTime = nowMs
                    Toast.makeText(host.context, AppStrings.tr("再按一次退出app", "Press Back again to exit"), Toast.LENGTH_SHORT).show()
                }
            }
            BackKeyPolicy.Action.EXIT_APP -> finish()
        }
        return true
    }

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode

        // 0. 设置页按键捕获态优先（消费 DOWN 与 UP，绝不执行原动作）
        if (uiController.currentCapture != null) {
            return handleCapture(event)
        }

        // 1. 数字键 ACTION_UP 直接吞掉，防透传
        if (event.action == KeyEvent.ACTION_UP && keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            return true
        }

        // 2. 长按延后短按的 ACTION_UP 收口
        if (event.action == KeyEvent.ACTION_UP) {
            if (pendingLongPressKeyCode == keyCode) {
                val firedLong = longPressFiredForKey == keyCode
                cancelLongPress()
                if (!firedLong) {
                    if (keyCode == KeyEvent.KEYCODE_BACK) {
                        return handleBackKey()
                    }
                    if (!uiController.isBlockingOverlayOpen) {
                        val action = resolveSingleKeyAction(keyCode, longPress = false)
                        if (action != null) {
                            executePlayerAction(action, repeatCount = 0)
                            return true
                        }
                    }
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                swallowUpKeys.remove(keyCode)
                return true
            }
            if (swallowUpKeys.remove(keyCode)) {
                return true
            }
            return host.superDispatchKeyEvent(event)
        }

        if (event.action != KeyEvent.ACTION_DOWN) {
            return host.superDispatchKeyEvent(event)
        }

        val overlayBefore = uiController.currentOverlay
        val handled = dispatchKeyDown(event)
        if (OverlayKeyGuard.shouldSwallowMatchingKeyUp(overlayBefore, uiController.currentOverlay)) {
            swallowUpKeys.add(keyCode)
        } else if (event.repeatCount == 0) {
            swallowUpKeys.remove(keyCode)
        }
        return handled
    }

    private fun dispatchKeyDown(event: KeyEvent): Boolean {
        val keyCode = event.keyCode

        // 3. 数字 OSD 激活态优先（BACK 取消、↑/↓/←/→ 选匹配台、OK 提交、其余键先清 OSD）
        if (uiController.currentDigits.digits.isNotEmpty() && !uiController.currentDigits.confirmed) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                cancelNumberTimers()
                uiController.clearDigits()
                return true
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_LEFT) && host.digitMatchCount > 0) {
                host.digitMatchSelectedIndex = (host.digitMatchSelectedIndex - 1).coerceAtLeast(0)
                restartDigitTimeoutTimer()
                return true
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) && host.digitMatchCount > 0) {
                host.digitMatchSelectedIndex = (host.digitMatchSelectedIndex + 1).coerceAtMost((host.digitMatchCount - 1).coerceAtLeast(0))
                restartDigitTimeoutTimer()
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            ) {
                submitNumber()
                return true
            }
            if (keyCode !in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
                cancelNumberTimers()
                uiController.clearDigits()
            }
        }

        // 4. BACK 统一单一分层状态机（零副作用、永不透传 finish；全屏/回看若绑定了长按返回则延后至 UP/长按）
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            val allowLongBack = !uiController.isBlockingOverlayOpen &&
                !uiController.isDrawerOpen &&
                !uiController.isInfoCardFocused &&
                RemoteBindings.hasLongPressBinding(remoteBindings, KeyEvent.KEYCODE_BACK, playerContext())
            if (!allowLongBack) {
                cancelLongPress()
                return handleBackKey()
            }
        }

        // 5. 左侧选台抽屉打开态：刷新无操作计时并直达原生 RecyclerView 抽屉（<0.5ms 同步消费，零重组、零焦锁）
        if (uiController.isDrawerOpen) {
            cancelLongPress()
            if (event.repeatCount == 0 && keyCode == KeyEvent.KEYCODE_SETTINGS) {
                host.closeDrawerSynced()
                uiController.openSettings()
                return true
            }
            uiController.noteDrawerInteraction()
            if (host.nativeDrawer.handleKeyEvent(keyCode)) return true
            if (event.repeatCount == 0 && keyCode == KeyEvent.KEYCODE_MENU) {
                host.closeDrawerSynced()
                uiController.openSettings()
                return true
            }
            return keyCode in NAV_AND_OK_KEYS
        }

        // 6. 其它阻断型覆盖层（设置 / 线路 / 音轨 / 字幕 / 最近观看 / 更新弹窗）：全部交给浮层消费，绝不透传到底层播放器
        if (uiController.isBlockingOverlayOpen) {
            cancelLongPress()
            return host.superDispatchKeyEvent(event)
        }

        // 7. 全屏/信息卡态下的数字键 0..9
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            if (event.repeatCount == 0) {
                host.refreshUiTransparency()
                numberConfirmJob?.cancel()
                uiController.appendDigit(keyCode - KeyEvent.KEYCODE_0)
                restartDigitTimeoutTimer()
            }
            return true
        }

        // 8. 信息卡 FOCUSED 态：方向键/OK 确定性闭环，已绑 OPEN_SETTINGS 的非方向键（菜单/彩键）放行
        if (uiController.isInfoCardFocused) {
            val resolved = resolveSingleKeyAction(keyCode, longPress = false)
            if (!FocusedKeyPolicy.passthrough(keyCode, resolved) && keyCode in NAV_AND_OK_KEYS) {
                uiController.noteInfoCardInteraction()
                if (host.superDispatchKeyEvent(event)) return true
                val isCenter = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                val action = InfoCardPolicy.focusedKeyAction(keyCode, isCenter)
                if (action != InfoCardPolicy.FocusedKeyAction.NONE) {
                    host.infoCardFocusedAction(action)
                }
                return true
            }
        }

        // 8b. 主动呼出的控制台空闲态下：按 DOWN 直接进入底部选区，不触发换台
        val curCard = uiController.currentOverlay as? PlayerOverlay.InfoCard
        if (curCard != null && curCard.manual && !curCard.focused && !host.isCatchupPlayback && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            cancelLongPress()
            host.openInfoCardFromOk()
            return true
        }

        // 9. 遥控上一台专用键（MEDIA_PREVIOUS / LAST_CHANNEL）
        if (keyCode == KeyEvent.KEYCODE_LAST_CHANNEL || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            val bound = RemoteBindings.resolveWith(remoteBindings, keyCode, false, playerContext())
            val action = bound ?: RemoteAction.LAST_CHANNEL
            if (executePlayerAction(action, event.repeatCount)) return true
        }

        // 9b. 应用内画中画态：右键切换主副两个频道，禁开设置快捷键
        if (host.isInAppPipActive && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            cancelLongPress()
            if (event.repeatCount == 0) host.swapPip()
            return true
        }

        // 10. 全屏统一中央键位路由（正确支持短按与长按分离）
        val ctx = playerContext()
        val hasLongBinding = RemoteBindings.hasLongPressBinding(remoteBindings, keyCode, ctx)
        if (hasLongBinding) {
            if (event.repeatCount == 0) {
                cancelLongPress()
                pendingLongPressKeyCode = keyCode
                longPressJob = host.scope.launch {
                    delay(LONG_PRESS_THRESHOLD_MS)
                    if (pendingLongPressKeyCode == keyCode && !uiController.isBlockingOverlayOpen) {
                        longPressFiredForKey = keyCode
                        val longAction = resolveSingleKeyAction(keyCode, longPress = true)
                        if (longAction != null) executePlayerAction(longAction, repeatCount = 1)
                    }
                }
                return true
            } else {
                // 系统 repeat 提前到达且已达长按标志，立即触发长按
                if (event.isLongPress && longPressFiredForKey != keyCode) {
                    longPressJob?.cancel()
                    longPressFiredForKey = keyCode
                    val longAction = resolveSingleKeyAction(keyCode, longPress = true)
                    if (longAction != null) executePlayerAction(longAction, event.repeatCount)
                }
                return true
            }
        } else {
            val action = resolveSingleKeyAction(keyCode, longPress = false)
            if (action != null && executePlayerAction(action, event.repeatCount)) {
                return true
            }
        }

        return host.superDispatchKeyEvent(event)
    }

    private fun resolveSingleKeyAction(keyCode: Int, longPress: Boolean): RemoteAction? {
        val resolved = RemoteBindings.resolveWith(remoteBindings, keyCode, longPress, playerContext())
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !longPress) {
            val rightAction = RemoteBindings.resolveRight(
                resolved = resolved,
                selectedGroup = sidebarController.value.selectedGroup,
                inGroupColumn = sidebarController.value.activeColumn == DrawerColumn.Groups ||
                    sidebarController.value.activeColumn == DrawerColumn.Sources,
                rightCustomBound = RemoteBindings.isKeyCustomBound(remoteBindings, RemoteBindings.KEY_DPAD_RIGHT),
            )
            if (rightAction == RemoteAction.OPEN_SETTINGS) {
                val pureFullscreen = !uiController.isBlockingOverlayOpen &&
                    !uiController.isDrawerOpen &&
                    !uiController.isInfoCardVisible &&
                    !uiController.currentDigits.visible &&
                    !host.isInAppPipActive &&
                    !host.isInPipMode
                if (!pureFullscreen) return null
            }
            return rightAction
        }
        if (resolved == null && !longPress) {
            when (keyCode) {
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> return RemoteAction.OPEN_SETTINGS
                KeyEvent.KEYCODE_MEDIA_REWIND -> return RemoteAction.SEEK_BACK
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> return RemoteAction.SEEK_FORWARD
            }
        }
        return resolved
    }

    companion object {
        private const val LONG_PRESS_THRESHOLD_MS = 450L
        private val NAV_AND_OK_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
        )
    }
}
