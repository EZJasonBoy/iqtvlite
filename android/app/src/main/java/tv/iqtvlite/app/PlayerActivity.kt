package tv.iqtvlite.app

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel as CoroutineChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private enum class PlaylistUpdateMode {
    Initial,
    Background,
    Recovery,
}

/**
 * 重构后的播放器 Activity：
 * - 零拷贝渲染底座（原生 FrameLayout 底层 SurfaceView PlayerView + 顶层透明 ComposeView）完全保留；
 * - 覆盖层状态统一收口到 [uiController]（StateFlow 单源真理，彻底消灭异步 Boolean 镜像竞态）；
 * - 遥控输入统一经中央路由分发，正确区分短按/长按、自定义全映射无死角、弹窗零穿透；
 * - 任意抽屉列操作均刷新无操作计时器，并提供确定性兜底按键闭环，绝不失焦死锁。
 */
class PlayerActivity : ComponentActivity() {
    private val uiController = PlayerUiController(clockMs = { SystemClock.elapsedRealtime() })
    private val sidebarController = SidebarController()

    private var onChannelStep: ((Int) -> Boolean)? = null
    private var onNumberJump: ((Int) -> Boolean)? = null
    private var onDigitMatchJump: ((Int) -> Boolean)? = null
    private var digitMatchCount: Int = 0
    private var digitMatchSelectedIndex by mutableIntStateOf(0)
    private var activeChannelGroups by mutableStateOf<List<ChannelGroup>>(emptyList())
    private var onPlayLastChannel: (() -> Boolean)? = null
    private var onCatchupSeek: ((Long) -> Boolean)? = null
    private var onReturnToLive: (() -> Boolean)? = null
    private var onOpenInfoCardFromOk: (() -> Boolean)? = null
    private var onInfoCardFocusedAction: ((InfoCardPolicy.FocusedKeyAction) -> Boolean)? = null
    private var onExtraBack: (() -> Boolean)? = null
    private var isInPipMode by mutableStateOf(false)
    private var playbackError: PlaybackErrorScreenState? = null
    private var playbackErrorStageView: PlaybackErrorStageView? = null
    private var uiTransparencyPctState by mutableIntStateOf(18)
    private var isInAppPipActive by mutableStateOf(false)
    private var onSwapPip: (() -> Boolean)? = null
    private var onExitPip: (() -> Unit)? = null
    private var onPrepareDrawerOpen: (() -> Unit)? = null
    private var onAfterDrawerClose: (() -> Unit)? = null
    private lateinit var nativeDrawer: NativeChannelDrawerView

    private var isCatchupPlayback: Boolean = false
    private var lastBackPressTime: Long = 0L
    private var lastBackPressTimeCatchup: Long = 0L
    private var lastBackPressTimePip: Long = 0L

    private var digitsMode: RemoteHabits.Digits = RemoteHabits.DEFAULT.digits
    private var invertUpDown: Boolean = RemoteHabits.DEFAULT.invertUpDown
    private var remoteBindings by mutableStateOf(RemoteBindings.DEFAULT)

    private var numberJob: Job? = null
    private var numberConfirmJob: Job? = null

    // 真·长短按分离状态机（仅当按键绑定了长按动作时延迟短按至 ACTION_UP，未绑长按则 ACTION_DOWN 0ms 响应）
    private var pendingLongPressKeyCode: Int? = null
    private var longPressFiredForKey: Int? = null
    private var longPressJob: Job? = null
    // 记录在 ACTION_DOWN 期间引起覆盖层切换的按键，吞掉其成对 ACTION_UP，防穿透误触新弹窗首项
    private val swallowUpKeys = HashSet<Int>(4)

    override fun onResume() {
        super.onResume()
        AppStrings.set(Prefs.getAppLanguage(this))
        uiTransparencyPctState = Prefs.getUiTransparencyPct(this)
        val remoteSettings = Prefs.getRemoteSettings(this)
        digitsMode = remoteSettings.digits
        invertUpDown = remoteSettings.invertUpDown
        remoteBindings = Prefs.getRemoteBindings(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) swallowUpKeys.clear()
    }

    override fun onStop() {
        cancelNumberTimers()
        cancelLongPress()
        swallowUpKeys.clear()
        uiController.clearDigits()
        super.onStop()
    }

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
        val mode = digitsMode
        numberJob = lifecycleScope.launch {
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
        val jumped = onDigitMatchJump?.invoke(digitMatchSelectedIndex) == true ||
            (number != null && onNumberJump?.invoke(number) == true)
        if (!jumped) {
            Toast.makeText(
                this,
                AppStrings.tr("没有频道 $typed", "Channel $typed not found"),
                Toast.LENGTH_SHORT,
            ).show()
        }
        numberConfirmJob?.cancel()
        numberConfirmJob = lifecycleScope.launch {
            delay(220L)
            uiController.clearDigits()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppStrings.set(Prefs.getAppLanguage(this))
        uiTransparencyPctState = Prefs.getUiTransparencyPct(this)
        val remoteSettings = Prefs.getRemoteSettings(this)
        digitsMode = remoteSettings.digits
        invertUpDown = remoteSettings.invertUpDown
        remoteBindings = Prefs.getRemoteBindings(this)

        val videoUrl = intent.getStringExtra("VIDEO_URL") ?: ""
        val videoTitle = intent.getStringExtra("VIDEO_TITLE") ?: "Live"
        val playlistFileName = intent.getStringExtra("PLAYLIST_FILE_NAME") ?: Prefs.getPlaylistFileName(this)

        // 零拷贝底座红线：PlayerView(SurfaceView) 必须为 rootLayout 直接子 View，上层透明 ComposeView 绘制全部 UI。
        val rootLayout = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val videoView = PlayerView(this).apply {
            useController = false
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            setKeepContentOnPlayerReset(true)
            setShutterBackgroundColor(Color.TRANSPARENT)
            resizeMode = Prefs.getVideoAspectMode(this@PlayerActivity).resizeModeValue
            keepScreenOn = true
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        rootLayout.addView(
            videoView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // 原生轻量级终态报错画布（无第二棵 Compose 树）：平时 GONE，报错时如无信号画面位于视频层，导航抽屉与菜单自然叠在其上。
        val errorStageView = PlaybackErrorStageView(this)
        playbackErrorStageView = errorStageView
        rootLayout.addView(
            errorStageView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // 应用内双台画中画小窗（TextureView，居中在主画面之上、抽屉与 Compose 之下，零 Z-order 穿透）
        val density = resources.displayMetrics.density
        val pipPad = (2 * density).toInt()
        val pipContainer = FrameLayout(this).apply {
            setBackgroundColor(0xD90A0F18.toInt())
            setPadding(pipPad, pipPad, pipPad, pipPad)
            visibility = View.GONE
            isFocusable = false
            isFocusableInTouchMode = false
        }
        val pipVideoView = (LayoutInflater.from(this).inflate(R.layout.view_pip_player, pipContainer, false) as PlayerView).apply {
            setKeepContentOnPlayerReset(true)
            setShutterBackgroundColor(Color.BLACK)
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        val pipLabelView = TextView(this).apply {
            setTextColor(0xFFF0F4FA.toInt())
            setBackgroundColor(0x99000000.toInt())
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
        }
        pipContainer.addView(
            pipVideoView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        pipContainer.addView(
            pipLabelView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                val m = (6 * density).toInt()
                setMargins(m, m, m, m)
            }
        )
        rootLayout.addView(
            pipContainer,
            FrameLayout.LayoutParams((304 * density).toInt(), (171 * density).toInt()).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = (20 * density).toInt()
                marginEnd = (24 * density).toInt()
            }
        )
        // 原生 RecyclerView 60fps 选台抽屉：直接挂在 rootLayout（PlayerView 之上、ComposeView 之下），
        // 零 Compose diff / 零重组 / 0px 焦点恒定居中。
        nativeDrawer = NativeChannelDrawerView(this)
        rootLayout.addView(
            nativeDrawer,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val composeOverlay = ComposeView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        rootLayout.addView(
            composeOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        setContentView(rootLayout)
        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBackKey()
                }
            }
        )

        // 自动收起定时器放在 Activity lifecycleScope 中，独立监听时间戳流，彻底消除 Compose 整屏重组。
        lifecycleScope.launch {
            uiController.drawerLastInteractionMs.collectLatest { lastMs ->
                if (!uiController.isDrawerOpen || lastMs <= 0L) return@collectLatest
                while (uiController.isDrawerOpen) {
                    val now = SystemClock.elapsedRealtime()
                    val interactionAt = uiController.currentDrawerInteractionMs
                    if (PerfPolicy.shouldAutoCloseDrawer(uiController.isDrawerOpen, interactionAt, now)) {
                        closeDrawerSynced()
                        return@collectLatest
                    }
                    delay((PerfPolicy.DRAWER_AUTO_CLOSE_MS - (now - interactionAt)).coerceAtLeast(16L))
                }
            }
        }
        lifecycleScope.launch {
            uiController.infoCardLastInteractionMs.collectLatest { lastMs ->
                if (!uiController.isInfoCardVisible || lastMs <= 0L) return@collectLatest
                while (true) {
                    val cur = uiController.currentOverlay as? PlayerOverlay.InfoCard ?: return@collectLatest
                    val timeoutMs = Prefs.getInfoPanelTimeoutSec(this@PlayerActivity).coerceIn(2, 15) * 1000L
                    val now = SystemClock.elapsedRealtime()
                    val interactionAt = uiController.currentInfoCardInteractionMs
                    if (InfoCardPolicy.shouldArmAutoHide(
                            cur.policyState,
                            interactionAt,
                            now,
                            timeoutMs = timeoutMs,
                        )
                    ) {
                        uiController.hideInfoCard()
                        return@collectLatest
                    }
                    delay((timeoutMs - (now - interactionAt)).coerceAtLeast(16L))
                }
            }
        }

        composeOverlay.setContent {
            MaterialTheme(colorScheme = TvDesignTokens.colorScheme()) {
                Box(Modifier.fillMaxSize()) {
                    VideoPlayerScreen(
                        playerView = videoView,
                        nativeDrawer = nativeDrawer,
                        url = videoUrl,
                        title = videoTitle,
                        playlistFileName = playlistFileName,
                        uiController = uiController,
                        sidebarController = sidebarController,
                        playback = PlaybackCallbacks(
                            setOnChannelStep = { onChannelStep = it },
                            setOnNumberJump = { onNumberJump = it },
                            setOnPlayLastChannel = { onPlayLastChannel = it },
                            setOnCatchupSeek = { onCatchupSeek = it },
                            setOnReturnToLive = { onReturnToLive = it },
                            onCatchupPlaybackChanged = { isCatchupPlayback = it },
                            onBack = { finish() },
                            isPipSupported = isPipSupportedOnDevice(),
                            isInPipMode = isInPipMode,
                            onEnterPip = { enterPipMode() },
                            pipPlayerView = pipVideoView,
                            pipContainerView = pipContainer,
                            pipLabelView = pipLabelView,
                            onInAppPipActiveChanged = { isInAppPipActive = it },
                            setOnSwapPip = { onSwapPip = it },
                            setOnExitPip = { onExitPip = it },
                            setOnExtraBack = { onExtraBack = it },
                            onSubtitleDialogOpenChanged = { },
                            digitMatchSelectedIndex = digitMatchSelectedIndex,
                            setOnDigitMatchJump = { onDigitMatchJump = it },
                            onChannelGroupsChanged = { activeChannelGroups = it },
                            onPlaybackErrorChanged = { err ->
                                playbackError = err
                                playbackErrorStageView?.render(if (isInPipMode) null else err)
                            },
                            setOnPrepareDrawerOpen = { onPrepareDrawerOpen = it },
                            setOnAfterDrawerClose = { onAfterDrawerClose = it },
                        ),
                        infoCard = InfoCardCallbacks(
                            setOpenInfoCardFromOkController = { onOpenInfoCardFromOk = it },
                            setInfoCardFocusedActionController = { onInfoCardFocusedAction = it },
                        ),
                        remoteCbs = RemoteCallbacks(
                            onRemoteSettingsChanged = { settings ->
                                digitsMode = settings.digits
                                invertUpDown = settings.invertUpDown
                            },
                            remoteBindings = remoteBindings,
                            onBindingsChanged = { bindings ->
                                remoteBindings = bindings
                                if (Prefs.getRemoteBindings(this@PlayerActivity) != bindings) {
                                    Prefs.setRemoteBindings(this@PlayerActivity, bindings)
                                }
                            },
                        ),
                    )

                    val digitState by uiController.digitOsd.collectAsState()
                    val digitMatches = remember(digitState.digits, activeChannelGroups) {
                        DigitOsdPolicy.matchChannels(digitState.digits, activeChannelGroups, limit = 6)
                    }
                    LaunchedEffect(digitMatches.size, digitState.digits) {
                        digitMatchCount = digitMatches.size
                        digitMatchSelectedIndex = 0
                    }
                    if (!isInPipMode && digitState.visible) {
                        val osdDigitColor = if (digitState.confirmed) BrandFocus.BlueColor else TvDesignTokens.TextPrimary
                        val badgeShape = RoundedCornerShape(10.dp)
                        val uiAlpha = Prefs.uiSurfaceAlpha(uiTransparencyPctState)
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 28.dp, end = if (isInAppPipActive) 340.dp else 36.dp)
                                .widthIn(min = 120.dp, max = 240.dp)
                                .testTag("digit_osd")
                                .clip(badgeShape)
                                .background(ComposeColor(0xFF0A0D12).copy(alpha = uiAlpha.coerceAtLeast(0.72f)))
                                .border(1.dp, ComposeColor.White.copy(alpha = 0.14f), badgeShape)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = digitState.digits,
                                color = osdDigitColor,
                                fontSize = 32.sp,
                                lineHeight = 36.sp,
                                fontWeight = if (digitState.confirmed) FontWeight.Bold else FontWeight.SemiBold,
                                letterSpacing = 2.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                            if (digitMatches.isNotEmpty()) {
                                val selIdx = digitMatchSelectedIndex.coerceIn(0, digitMatches.lastIndex)
                                val itemShape = RoundedCornerShape(6.dp)
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    digitMatches.forEachIndexed { idx, match ->
                                        val selected = idx == selIdx
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(itemShape)
                                                .background(if (selected) BrandFocus.FocusBgColor else ComposeColor.Transparent)
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = match.number.toString(),
                                                color = if (selected) BrandFocus.BlueColor else TvDesignTokens.TextMuted,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                            )
                                            Text(
                                                text = match.title,
                                                color = if (selected) TvDesignTokens.TextPrimary else TvDesignTokens.TextSecondary,
                                                fontSize = 14.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun isPipSupportedOnDevice(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun enterPipMode() {
        if (!isPipSupportedOnDevice()) return
        uiController.closeAll()
        onExtraBack?.invoke()
        closeDrawerSynced()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                enterPictureInPictureMode(PictureInPictureParams.Builder().build())
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Prefs.isHomePipEnabled(this) &&
            isPipSupportedOnDevice() &&
            !isInAppPipActive &&
            !isFinishing &&
            !isDestroyed
        ) {
            enterPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
        playbackErrorStageView?.render(if (isInPictureInPictureMode) null else playbackError)
        if (isInPictureInPictureMode) {
            uiController.closeAll()
            closeDrawerSynced()
        }
    }

    private fun calculateSeekStep(repeatCount: Int): Long = when {
        repeatCount == 0 -> 10_000L
        repeatCount < 15 -> 30_000L
        repeatCount < 40 -> 60_000L
        else -> 300_000L
    }

    private fun playerContext(): UiContext =
        if (isCatchupPlayback) UiContext.CATCHUP else UiContext.PLAYER_ONLY

    private fun openDrawerSynced() {
        onPrepareDrawerOpen?.invoke() ?: sidebarController.openDrawer()
        uiController.openDrawer()
    }

    private fun closeDrawerSynced() {
        onAfterDrawerClose?.invoke()
        sidebarController.closeDrawer()
        uiController.closeDrawer()
    }

    private fun handleCapture(event: KeyEvent): Boolean {
        val req = uiController.currentCapture ?: return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            uiController.cancelCapture()
            return true
        }
        val updated = RemoteBindings.bind(remoteBindings, req.first, event.keyCode, req.second)
        remoteBindings = updated
        Prefs.setRemoteBindings(this, updated)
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
            this,
            AppStrings.tr(lang, "已将 [$keyText] 设为「$actText」$modeLabel", "Bound [$keyText] to \"$actText\" ($modeLabel)"),
            Toast.LENGTH_SHORT,
        ).show()
        return true
    }

    /** 统一动作执行器：任何键值（默认键或自定义键、短按或长按）均走同一入口，零固定键死角。 */
    private fun executePlayerAction(action: RemoteAction, repeatCount: Int): Boolean {
        return when (action) {
            RemoteAction.CHANNEL_UP -> onChannelStep?.invoke(RemoteHabits.channelStepDelta(isChannelUp = true, invertUpDown = invertUpDown)) == true
            RemoteAction.CHANNEL_DOWN -> onChannelStep?.invoke(RemoteHabits.channelStepDelta(isChannelUp = false, invertUpDown = invertUpDown)) == true
            RemoteAction.OPEN_DRAWER -> {
                openDrawerSynced()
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
                        onOpenInfoCardFromOk?.invoke() ?: uiController.showInfoCard(focused = false, manual = true)
                    } else {
                        uiController.noteInfoCardInteraction(promoteManual = true)
                    }
                } else {
                    if (onOpenInfoCardFromOk?.invoke() != true) {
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
                if (repeatCount == 0) onPlayLastChannel?.invoke() == true else true
            }
            RemoteAction.RETURN_LIVE -> {
                if (isCatchupPlayback) onReturnToLive?.invoke() == true else false
            }
            RemoteAction.SEEK_BACK -> {
                val step = calculateSeekStep(repeatCount)
                onCatchupSeek?.invoke(-step) == true
            }
            RemoteAction.SEEK_FORWARD -> {
                val step = calculateSeekStep(repeatCount)
                onCatchupSeek?.invoke(step) == true
            }
            RemoteAction.EXIT_APP -> {
                finish()
                true
            }
            else -> false
        }
    }

    private fun handleBackKey(): Boolean {
        if (onExtraBack?.invoke() == true) {
            return true
        }
        val nowMs = System.currentTimeMillis()
        val within2s = when {
            isInAppPipActive -> nowMs - lastBackPressTimePip <= 2000L
            isCatchupPlayback -> nowMs - lastBackPressTimeCatchup <= 2000L
            else -> nowMs - lastBackPressTime <= 2000L
        }
        when (uiController.decideBack(catchup = isCatchupPlayback, lastBackWithin2s = within2s, inAppPipActive = isInAppPipActive)) {
            BackKeyPolicy.Action.CLOSE_UPDATE_DIALOG -> uiController.closeUpdateDialog()
            BackKeyPolicy.Action.CLOSE_SEARCH_DIALOG -> uiController.closeSearchDialog()
            BackKeyPolicy.Action.CLOSE_AUDIO_DIALOG -> uiController.closeAudioDialog()
            BackKeyPolicy.Action.CLOSE_SUBTITLE_DIALOG -> uiController.closeSubtitleDialog()
            BackKeyPolicy.Action.CLOSE_RECENT -> uiController.closeRecentDialog()
            BackKeyPolicy.Action.CLOSE_QUALITY_DIALOG -> uiController.closeQualityDialog()
            BackKeyPolicy.Action.CLOSE_DRAWER -> closeDrawerSynced()
            BackKeyPolicy.Action.SETTINGS_BACK_TO_ROOT -> uiController.settingsBackToRoot()
            BackKeyPolicy.Action.CLOSE_SETTINGS -> uiController.closeSettings()
            BackKeyPolicy.Action.INFO_CARD_UNFOCUS -> uiController.unfocusInfoCard()
            BackKeyPolicy.Action.INFO_CARD_CLOSE -> uiController.hideInfoCard()
            BackKeyPolicy.Action.TOAST_EXIT_PIP -> {
                lastBackPressTimePip = nowMs
                Toast.makeText(this, AppStrings.tr("再按一次返回退出多画面", "Press Back again to exit Multi-view"), Toast.LENGTH_SHORT).show()
            }
            BackKeyPolicy.Action.EXIT_PIP -> {
                onExitPip?.invoke()
                lastBackPressTimePip = 0L
            }
            BackKeyPolicy.Action.TOAST_RETURN_LIVE -> {
                lastBackPressTimeCatchup = nowMs
                Toast.makeText(this, AppStrings.tr("再按一次返回直播", "Press Back again to return live"), Toast.LENGTH_SHORT).show()
            }
            BackKeyPolicy.Action.RETURN_LIVE -> {
                onReturnToLive?.invoke()
                lastBackPressTimeCatchup = 0L
            }
            BackKeyPolicy.Action.TOAST_EXIT -> {
                if (!Prefs.isDoubleBackExitEnabled(this)) {
                    finish()
                } else {
                    lastBackPressTime = nowMs
                    Toast.makeText(this, AppStrings.tr("再按一次退出app", "Press Back again to exit"), Toast.LENGTH_SHORT).show()
                }
            }
            BackKeyPolicy.Action.EXIT_APP -> finish()
        }
        return true
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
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
            return super.dispatchKeyEvent(event)
        }

        if (event.action != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event)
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

    @android.annotation.SuppressLint("RestrictedApi")
    private fun dispatchKeyDown(event: KeyEvent): Boolean {
        val keyCode = event.keyCode

        // 3. 数字 OSD 激活态优先（BACK 取消、↑/↓/←/→ 选匹配台、OK 提交、其余键先清 OSD）
        if (uiController.currentDigits.digits.isNotEmpty() && !uiController.currentDigits.confirmed) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                cancelNumberTimers()
                uiController.clearDigits()
                return true
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_LEFT) && digitMatchCount > 0) {
                digitMatchSelectedIndex = (digitMatchSelectedIndex - 1).coerceAtLeast(0)
                restartDigitTimeoutTimer()
                return true
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) && digitMatchCount > 0) {
                digitMatchSelectedIndex = (digitMatchSelectedIndex + 1).coerceAtMost((digitMatchCount - 1).coerceAtLeast(0))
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
                closeDrawerSynced()
                uiController.openSettings()
                return true
            }
            uiController.noteDrawerInteraction()
            if (nativeDrawer.handleKeyEvent(keyCode)) return true
            if (event.repeatCount == 0 && keyCode == KeyEvent.KEYCODE_MENU) {
                closeDrawerSynced()
                uiController.openSettings()
                return true
            }
            return keyCode in NAV_AND_OK_KEYS
        }

        // 6. 其它阻断型覆盖层（设置 / 线路 / 音轨 / 字幕 / 最近观看 / 更新弹窗）：全部交给浮层消费，绝不透传到底层播放器
        if (uiController.isBlockingOverlayOpen) {
            cancelLongPress()
            return super.dispatchKeyEvent(event)
        }

        // 7. 全屏/信息卡态下的数字键 0..9
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            if (event.repeatCount == 0) {
                uiTransparencyPctState = Prefs.getUiTransparencyPct(this)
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
                if (super.dispatchKeyEvent(event)) return true
                val isCenter = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                val action = InfoCardPolicy.focusedKeyAction(keyCode, isCenter)
                if (action != InfoCardPolicy.FocusedKeyAction.NONE) {
                    onInfoCardFocusedAction?.invoke(action)
                }
                return true
            }
        }

        // 8b. 主动呼出的控制台空闲态下：按 DOWN 直接进入底部选区，不触发换台
        val curCard = uiController.currentOverlay as? PlayerOverlay.InfoCard
        if (curCard != null && curCard.manual && !curCard.focused && !isCatchupPlayback && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            cancelLongPress()
            onOpenInfoCardFromOk?.invoke()
            return true
        }

        // 9. 遥控上一台专用键（MEDIA_PREVIOUS / LAST_CHANNEL）
        if (keyCode == KeyEvent.KEYCODE_LAST_CHANNEL || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            val bound = RemoteBindings.resolveWith(remoteBindings, keyCode, false, playerContext())
            val action = bound ?: RemoteAction.LAST_CHANNEL
            if (executePlayerAction(action, event.repeatCount)) return true
        }

        // 9b. 应用内画中画态：右键切换主副两个频道，禁开设置快捷键
        if (isInAppPipActive && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            cancelLongPress()
            if (event.repeatCount == 0) onSwapPip?.invoke()
            return true
        }

        // 10. 全屏统一中央键位路由（正确支持短按与长按分离）
        val ctx = playerContext()
        val hasLongBinding = RemoteBindings.hasLongPressBinding(remoteBindings, keyCode, ctx)
        if (hasLongBinding) {
            if (event.repeatCount == 0) {
                cancelLongPress()
                pendingLongPressKeyCode = keyCode
                longPressJob = lifecycleScope.launch {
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

        return super.dispatchKeyEvent(event)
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
                    !isInAppPipActive &&
                    !isInPipMode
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

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)
fun VideoPlayerScreen(
    playerView: PlayerView,
    nativeDrawer: NativeChannelDrawerView,
    url: String,
    title: String,
    playlistFileName: String?,
    uiController: PlayerUiController,
    sidebarController: SidebarController,
    playback: PlaybackCallbacks,
    infoCard: InfoCardCallbacks,
    remoteCbs: RemoteCallbacks,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val overlay by uiController.overlay.collectAsState()
    val captureRequest by uiController.captureRequest.collectAsState()
    // 仅订阅分组切换（不订阅高频 focusedChannelUrl），避免上下翻台触发整屏 Compose 重组
    val selectedGroup by remember(sidebarController) {
        sidebarController.state.map { it.selectedGroup }.distinctUntilChanged()
    }.collectAsState(initial = SidebarState.ALL_GROUP)

    val drawerOpen = overlay is PlayerOverlay.Drawer
    val settingsOverlay = overlay as? PlayerOverlay.Settings
    val settingsDrawerOpen = settingsOverlay != null
    val qualityOverlay = overlay as? PlayerOverlay.QualityDialog
    val qualityDialogOpen = qualityOverlay != null
    val audioDialogOpen = overlay is PlayerOverlay.AudioDialog
    val recentChannelsOpen = overlay is PlayerOverlay.RecentDialog
    val infoCardOverlay = overlay as? PlayerOverlay.InfoCard
    val infoCardState = infoCardOverlay?.policyState ?: InfoCardPolicy.State.HIDDEN
    val infoCardFocusIndex = infoCardOverlay?.focusIndex ?: 0

    // 播放器状态 + 软解粘滞标志（修复 P0-8：切离软解频道自动恢复 MediaCodec 硬解）
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var playerUsesSoftVideo by remember { mutableStateOf(false) }
    var playerBufferMinMs by remember { mutableIntStateOf(Prefs.getPlaybackBufferMin(context)) }
    var pipPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var pipChannel by remember { mutableStateOf<Channel?>(null) }
    val inAppPipActive = pipChannel != null
    LaunchedEffect(inAppPipActive) { playback.onInAppPipActiveChanged(inAppPipActive) }

    fun exitInAppPip() {
        val old = pipPlayer
        pipPlayer = null
        playback.pipPlayerView?.player = null
        playback.pipContainerView?.visibility = View.GONE
        playback.pipLabelView?.text = ""
        pipChannel = null
        runCatching { old?.release() }
    }
    val rebuildState = remember { arrayOfNulls<MediaPlaybackRequest>(1) }
    val rebuildBusy = remember { booleanArrayOf(false) }

    val channelSwitch = rememberChannelSwitchController()
    val playbackErrorEvents = remember { CoroutineChannel<PlaybackFailure>(CoroutineChannel.BUFFERED) }
    val playbackIntent = remember { PlaybackIntent() }
    var catchupRetryCount by remember { mutableIntStateOf(0) }
    var videoFormat by remember { mutableStateOf<Format?>(null) }

    var channelGroups by remember { mutableStateOf<List<ChannelGroup>>(emptyList()) }
    var currentGroupIndex by remember { mutableIntStateOf(0) }
    var currentVariantIndex by remember { mutableIntStateOf(0) }
    var variantRaceJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    // 抽屉无感多源浏览状态（TiviMate 体验：切源立即可选台，不打断当前播放、不强制跳第 1 台）
    var browsingSource by remember { mutableStateOf<PlaylistSource?>(null) }
    var browsingGroups by remember { mutableStateOf<List<ChannelGroup>?>(null) }
    var browsingHeaderEpg by remember { mutableStateOf("") }
    var browsingSourceLoading by remember { mutableStateOf(false) }
    var browsingSourceJob by remember { mutableStateOf<Job?>(null) }
    val drawerChannelGroups = browsingGroups ?: channelGroups

    fun clearDrawerSourcePreview() {
        browsingSourceJob?.cancel()
        browsingSourceJob = null
        if (browsingSource != null || browsingGroups != null || browsingSourceLoading || browsingHeaderEpg.isNotEmpty()) {
            browsingSource = null
            browsingGroups = null
            browsingHeaderEpg = ""
            browsingSourceLoading = false
        }
    }

    LaunchedEffect(drawerOpen) {
        if (!drawerOpen) {
            clearDrawerSourcePreview()
        }
    }

    LaunchedEffect(drawerChannelGroups) { sidebarController.setChannelGroups(drawerChannelGroups) }
    LaunchedEffect(currentGroupIndex, currentVariantIndex, browsingGroups) {
        if (browsingGroups == null) {
            sidebarController.setSelection(currentGroupIndex, currentVariantIndex)
        }
    }

    val prefs = remember { PlayerPrefsState(context) }

    var epgData by remember { mutableStateOf<EpgData?>(null) }
    var epgVersion by remember { mutableIntStateOf(0) }
    var epgLoadFailed by remember { mutableStateOf(false) }
    var nowProgramByUrl by remember { mutableStateOf<Map<String, NowProgramUi>>(emptyMap()) }

    // 仅在浮层可见时才驱动 nowMillis 与帧率轮询（稳态全屏播放 0 轮询、0 无谓重组）
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    SystemTimeSyncEffect(context = context) { nowMillis = it }
    val needsClockTick = drawerOpen || infoCardOverlay != null
    LaunchedEffect(needsClockTick) {
        if (!needsClockTick) return@LaunchedEffect
        val current = System.currentTimeMillis()
        if (kotlin.math.abs(current - nowMillis) >= 30_000L) {
            nowMillis = current
        }
        while (true) {
            delay(30_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    var firstFrameRendered by remember { mutableStateOf(false) }
    var inferredFrameRate by remember { mutableStateOf<Float?>(null) }
    val formatKnownFps = remember(videoFormat) {
        videoFormat?.let { AvcFieldTiming.missingRate(it) ?: it.frameRate } ?: -1f
    }
    val needsFpsPoll = PlayerPollingPolicy.shouldPollInferredFps(
        infoCardVisible = infoCardOverlay != null,
        formatFps = formatKnownFps,
    )
    LaunchedEffect(player, needsFpsPoll, currentGroupIndex, currentVariantIndex) {
        if (!needsFpsPoll) return@LaunchedEffect
        while (true) {
            val next = StreamPlayback.inferredFrameRate(player)
            if (next != inferredFrameRate) inferredFrameRate = next
            delay(PlayerPollingPolicy.fpsPollIntervalMs(next))
        }
    }

    // 最近观看缓存
    val recentCache = remember {
        RecentChannelsCache(object : RecentChannelsCache.Storage {
            override fun readEncoded(): String? = Prefs.getRecentChannels(context)
            override fun writeEncoded(encoded: String) = Prefs.setRecentChannels(context, encoded)
            override fun clearEncoded() = Prefs.clearRecentChannels(context)
            override fun isCleared(): Boolean = Prefs.isRecentChannelsCleared(context)
        })
    }
    var recentEntries by remember { mutableStateOf(recentCache.entries) }
    var recentWriteJob by remember { mutableStateOf<Job?>(null) }
    var lastChannelSwitchAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        LogoLoader.setLogoLoadEnabledRuntime(prefs.logoLoadEnabled)
        AppStrings.set(prefs.appLanguage)
    }

    val manualEpgRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val requestManualEpg: () -> Unit = { manualEpgRequests.tryEmit(Unit) }

    var audioTracks by remember { mutableStateOf<List<AudioTrackUi.Raw>>(emptyList()) }
    var audioOverrideGroup by remember { mutableIntStateOf(-1) }
    var audioOverrideTrack by remember { mutableIntStateOf(-1) }

    var subtitleTracks by remember { mutableStateOf<List<SubtitleTrackUi.Raw>>(emptyList()) }
    var subtitleDisabled by remember { mutableStateOf(false) }
    var subtitleOverrideGroup by remember { mutableIntStateOf(-1) }
    var subtitleOverrideTrack by remember { mutableIntStateOf(-1) }
    val subtitleDialogOpen = overlay is PlayerOverlay.SubtitleDialog
    val searchDialogOpen = overlay is PlayerOverlay.SearchDialog
    val lanWebOwner = remember { Any() }
    LaunchedEffect(channelGroups) { playback.onChannelGroupsChanged(channelGroups) }

    var audioOnlyMode by remember { mutableStateOf(false) }
    val audioProcessor = remember { AudioSyncBoostProcessor() }
    val frameRateController = remember { FrameRateController() }
    var renderedPlayback by remember { mutableStateOf<PreparedPlayback?>(null) }

    fun resolveChannelDecoderKey(ch: Channel?): String {
        ch ?: return ""
        if (ch.id != 0L) return "station:${ch.id}"
        val gIdx = ChannelGrouper.findGroupIndexByUrl(channelGroups, ch.url)
        return (if (gIdx != null) channelGroups[gIdx].key else null)
            ?: ch.url.substringBefore('|').trim()
    }

    fun syncAudioProcessorConfig(streamWillFlush: Boolean = false) {
        prefs.syncAudioProcessorConfig(context, audioProcessor, streamWillFlush = streamWillFlush)
    }

    fun applyAudioOnlyTrackSelection(p: ExoPlayer?, enabled: Boolean) {
        p ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, enabled)
            .build()
    }
    val streamDefaults = remember(prefs.globalUserAgent, prefs.globalCustomHeaders, prefs.sources, prefs.activeSourceId) {
        val ua = prefs.sources.firstOrNull { it.id == prefs.activeSourceId }?.userAgent?.takeIf { it.isNotBlank() }
        StreamDefaults(ua ?: prefs.globalUserAgent, PlaylistSources.parseCustomHeaders(prefs.globalCustomHeaders))
    }
    val visibleSources = remember(prefs.sources) { PlaylistSources.visibleSources(prefs.sources) }
    var sourceSwitchJob by remember { mutableStateOf<Job?>(null) }
    var updateJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            sourceSwitchJob?.cancel()
            updateJob?.cancel()
        }
    }

    var catchupRequest by remember { mutableStateOf<CatchupPlayRequest?>(null) }
    var catchupPositionMs by remember { mutableLongStateOf(0L) }
    var pendingCatchupSeekPosMs by remember { mutableStateOf<Long?>(null) }
    var catchupServerSeekJob by remember { mutableStateOf<Job?>(null) }
    var isSeekOverlayVisible by remember { mutableStateOf(false) }
    var catchupSeekPingAt by remember { mutableLongStateOf(0L) }
    DisposableEffect(Unit) {
        onDispose { catchupServerSeekJob?.cancel() }
    }
    var heavyWorkEnabled by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(2500L)
        heavyWorkEnabled = true
    }

    PlayerBackgroundPoliciesHost(
        context = context,
        prefs = prefs,
        heavyWorkEnabled = heavyWorkEnabled,
    )

    LaunchedEffect(catchupRequest) {
        playback.onCatchupPlaybackChanged(catchupRequest != null)
    }

    LaunchedEffect(catchupSeekPingAt) {
        if (catchupSeekPingAt > 0L) {
            isSeekOverlayVisible = true
            delay(3000L)
            isSeekOverlayVisible = false
        }
    }

    val needsCatchupPositionPoll = PlayerPollingPolicy.shouldPollCatchupPosition(
        hasCatchupRequest = catchupRequest != null,
        infoCardVisible = infoCardOverlay != null,
        seekOverlayVisible = isSeekOverlayVisible,
    )
    LaunchedEffect(catchupRequest, player, needsCatchupPositionPoll) {
        val p = player
        if (catchupRequest == null || p == null) {
            catchupPositionMs = 0L
            pendingCatchupSeekPosMs = null
            return@LaunchedEffect
        }
        if (!needsCatchupPositionPoll) return@LaunchedEffect
        while (true) {
            val req = catchupRequest ?: break
            val effectiveEnd = if (req.isTimeshift) maxOf(req.endMillis, System.currentTimeMillis()) else req.endMillis
            val total = (effectiveEnd - req.startMillis).coerceAtLeast(1L)
            val pending = pendingCatchupSeekPosMs
            if (pending == null) {
                val baseOffset = (req.streamStartMillis - req.startMillis).coerceAtLeast(0L)
                catchupPositionMs = (baseOffset + p.currentPosition.coerceAtLeast(0L)).coerceIn(0L, total)
            }
            delay(PlayerPollingPolicy.CATCHUP_POLL_MS)
        }
    }

    val currentLive = playbackIntent.liveOwner(channelGroups, currentGroupIndex, currentVariantIndex)
    val currentChannel = currentLive.channel
    val allChannels = remember(channelGroups) { ChannelGrouper.allChannels(channelGroups) }
    val playingGroupIndex = currentLive.groupIndex
    val playingGroup = channelGroups.getOrNull(playingGroupIndex)
    val playingVariantIndex = currentLive.variantIndex.coerceAtLeast(0)

    fun selectedLiveNow(): Channel {
        return playbackIntent.liveOwner(channelGroups, currentGroupIndex, currentVariantIndex).channel
            ?: StreamPlayback.restore(context, url, title).let { restored ->
                val intent = (context as? Activity)?.intent
                val intentHeadersJson = intent?.getStringExtra("VIDEO_HEADERS_JSON")
                val intentHeaders = if (intentHeadersJson != null) {
                    runCatching {
                        val obj = org.json.JSONObject(intentHeadersJson)
                        buildMap {
                            val keys = obj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val v = obj.optString(k)
                                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                            }
                        }
                    }.getOrDefault(emptyMap())
                } else {
                    restored.customHeaders
                }
                restored.copy(
                    id = intent?.getLongExtra("VIDEO_ID", restored.id) ?: restored.id,
                    userAgent = intent?.getStringExtra("VIDEO_UA") ?: restored.userAgent,
                    referrer = intent?.getStringExtra("VIDEO_REFERRER") ?: restored.referrer,
                    customHeaders = intentHeaders,
                )
            }
    }

    fun liveSelection() = PlaylistSelection(channelGroups, currentGroupIndex, selectedLiveNow())

    fun resumeVariant(group: ChannelGroup, fallback: Int = group.defaultVariantIndex): Int {
        if (group.variants.size < 2) return fallback
        val preferred = LiveSourcePolicy.preferredIndex(context, group) ?: fallback
        val defaults = StreamDefaults.current(context)
        if (!StreamSourceRacer.isCoolingDown(defaults.resolve(group.variants[preferred].channel))) return preferred
        return StreamSourceRacer.pickFastVariantIndex(group.variants.map { defaults.resolve(it.channel) }, fallback)
    }

    fun groupIndexForLine(line: LiveSourcePolicy.Line): Int? {
        fun ChannelGroup.containsLine() = variants.any { LiveSourcePolicy.line(it.channel) == line }
        return currentGroupIndex.takeIf { channelGroups.getOrNull(it)?.containsLine() == true }
            ?: channelGroups.indexOfFirst { it.containsLine() }.takeIf { it >= 0 }
    }

    fun catchupResume(p: ExoPlayer): CatchupResume? {
        if (playbackIntent.active?.request?.isCatchup != true) return null
        return CatchupResume(if (p.isCurrentMediaItemSeekable) p.currentPosition else C.TIME_UNSET, p.playWhenReady)
    }

    fun prepareRequest(
        p: ExoPlayer, request: MediaPlaybackRequest, zapTracking: Boolean = true, resume: CatchupResume? = null,
    ): PreparedPlayback? {
        if (request.streamUrl.isBlank()) return null
        renderedPlayback = null
        if (request.channel.radio) frameRateController.restoreDefault(context as? Activity)
        inferredFrameRate = null
        videoFormat = null
        playback.onPlaybackErrorChanged(null)
        rebuildState[0] = request
        val line = LiveSourcePolicy.line(request.channel)
        fun liveGroup(): ChannelGroup? =
            if (request.isCatchup || playbackIntent.retainsUnlistedLive) null
            else groupIndexForLine(line)?.let { channelGroups[it] }
        return StreamPlayback.prepare(
            p, context, request, playbackIntent,
            zapTracking = zapTracking,
            resume = resume,
            hasAlternate = { playbackIntent.liveAttempts.hasUntriedAlternate(liveGroup(), line) },
            onPlayable = { prepared ->
                if (playbackIntent.isCurrent(prepared)) {
                    liveGroup()?.takeIf { it.variants.size > 1 }?.let { group ->
                        LiveSourcePolicy.remember(context, group, line)
                        Prefs.setLastChannel(context, request.channel.url, request.channel.title)
                    }
                }
            },
            onSustainedPlayback = { prepared ->
                if (playbackIntent.isCurrent(prepared)) {
                    playbackIntent.liveAttempts.onSustainedPlayback()
                    playbackIntent.rebuildLadder.clear()
                }
            },
            onFailure = { playbackErrorEvents.trySend(it) },
        )
    }

    val sharedAllocator = remember {
        androidx.media3.exoplayer.upstream.DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
    }
    var pcmFallback by remember { mutableStateOf(false) }
    fun initializePlayer(softVideoOverride: Boolean = false, prepareNow: Boolean = true) {
        if (player != null) return
        val configuredBufferMin = Prefs.getPlaybackBufferMin(context)
        val loadControl = DefaultLoadControl.Builder()
            .setAllocator(sharedAllocator)
            .setBufferDurationsMs(
                PerfTuning.minBufferMs(context),
                PerfTuning.maxBufferMs(context),
                LoadControlTuning.playbackBufferMinMs(configuredBufferMin),
                PerfTuning.afterRebufferMs(context),
            )
            .setBackBuffer(0, false)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        playerBufferMinMs = configuredBufferMin

        syncAudioProcessorConfig()
        val initKey = resolveChannelDecoderKey(if (catchupRequest == null) selectedLiveNow() else currentChannel)
        val chOverride = Prefs.getChannelDecoderOverride(context, initKey)
        val effectiveSoftVideo = softVideoOverride ||
            Prefs.resolveEffectiveSoftVideo(Prefs.getVideoDecoderMode(context), chOverride)
        val renderersFactory = JingcaiRenderersFactory(
            context = context,
            softVideo = effectiveSoftVideo,
            audioProcessor = audioProcessor,
            audioPassthroughMode = if (pcmFallback) AudioPassthroughMode.OFF else prefs.audioPassthroughMode,
            audioDecoderMode = prefs.audioDecoderMode,
        )
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val newPlayer = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setRenderersFactory(renderersFactory)
            .build()
            .apply {
                playWhenReady = true
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
                setWakeMode(C.WAKE_MODE_NETWORK)
            }

        playerView.setKeepContentOnPlayerReset(true)
        playerUsesSoftVideo = effectiveSoftVideo
        if (audioOnlyMode) {
            applyAudioOnlyTrackSelection(newPlayer, true)
        }
        if (!prepareNow) {
            playerView.player = newPlayer
            player = newPlayer
            return
        }
        val req = catchupRequest
        val request = if (req == null) {
            MediaPlaybackRequest(selectedLiveNow())
        } else {
            PlaybackIntent.catchup(allChannels, req, playbackIntent.request)
        }
        if (request == null || request.streamUrl.isBlank()) {
            playerView.player = newPlayer
            player = newPlayer
            return
        }
        catchupRetryCount = 0
        playerView.player = newPlayer
        prepareRequest(newPlayer, request)
        player = newPlayer
    }

    fun releasePlayer() {
        // Decoder rebuilds reuse the same window and SurfaceView. Keep their display timing.
        renderedPlayback = null
        playbackIntent.suspendPlayer()
        playerView.player = null
        player?.let { StreamPlayback.release(it) }
        player = null
        playerUsesSoftVideo = false
        runCatching { sharedAllocator.trim() }
    }

    fun rebuildPlayer(softVideo: Boolean) {
        if (rebuildBusy[0]) return
        val request = rebuildState[0] ?: return
        rebuildBusy[0] = true
        try {
            val chOverride = Prefs.getChannelDecoderOverride(context, resolveChannelDecoderKey(request.channel))
            val effectiveSoft = if (chOverride.equals("HARDWARE", ignoreCase = true)) false else softVideo
            val resume = player?.let(::catchupResume)
            releasePlayer()
            initializePlayer(softVideoOverride = effectiveSoft, prepareNow = false)
            val fresh = player ?: return
            prepareRequest(fresh, request, zapTracking = false, resume = resume)
        } finally {
            rebuildBusy[0] = false
        }
    }

    fun isLikely4kChannel(ch: Channel?): Boolean {
        if (ch == null) return false
        val text = "${ch.title} ${ch.group}".uppercase()
        return text.contains("4K") || text.contains("UHD") || text.contains("2160") || text.contains("8K")
    }

    /** 修复 P0-8 & 4K 花屏：软解降级或 4K/HEVC 切台时重建播放器以清理旧解码器 DPB 残留帧。 */
    fun ensureHardwarePlayerForNewZap(targetChannel: Channel? = null): ExoPlayer? {
        val chOverride = Prefs.getChannelDecoderOverride(context, resolveChannelDecoderKey(targetChannel))
        val wantSoft = Prefs.resolveEffectiveSoftVideo(Prefs.getVideoDecoderMode(context), chOverride)
        val retryPassthrough = pcmFallback
        pcmFallback = false
        val rebuild4k = prefs.rebuildOn4kZap &&
            (isLikely4kChannel(targetChannel) || player?.videoFormat?.let { it.width >= 2560 || it.height >= 1440 } == true)
        val bufferChanged = playerBufferMinMs != prefs.playbackBufferMin
        if (player != null && (playerUsesSoftVideo != wantSoft || rebuild4k || retryPassthrough || bufferChanged)) {
            PlaybackDiagCenter.recordEvent("ZAP", "rebuild anti4k=$rebuild4k soft=$wantSoft buf=$bufferChanged")
            releasePlayer()
            initializePlayer(softVideoOverride = wantSoft, prepareNow = false)
        }
        return player
    }

    fun clearStaleVideoFrameToBlack(p: ExoPlayer?) {
        playerView.setKeepContentOnPlayerReset(false)
        playerView.setShutterBackgroundColor(Color.BLACK)
        runCatching { p?.stop() }
        runCatching { p?.clearMediaItems() }
    }

    DisposableEffect(Unit) {
        playbackIntent.rebuild = ::rebuildPlayer
        onDispose { playbackIntent.rebuild = null }
    }

    fun applyPrefsSnapshot(
        snap: PlayerPrefsSnapshot,
        includeSourcesAndFavorites: Boolean = true,
        streamWillFlush: Boolean = false,
        forceBindingsNotify: Boolean = false,
    ) {
        prefs.applySnapshot(
            context = context,
            snap = snap,
            audioProcessor = audioProcessor,
            remoteCbs = remoteCbs,
            includeSourcesAndFavorites = includeSourcesAndFavorites,
            streamWillFlush = streamWillFlush,
            forceBindingsNotify = forceBindingsNotify,
        )
    }

    DisposableEffect(lifecycleOwner) {
        val activity = context as? Activity
        val stopObserving = if (activity != null) {
            frameRateController.observeDisplay(activity, playerView)
        } else null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> initializePlayer()
                Lifecycle.Event.ON_RESUME -> {
                    // 从扫码配置页或后台返回时同步所有可能被 Web 控制台修改的配置
                    applyPrefsSnapshot(
                        snap = PlayerPrefsSync.read(context),
                        includeSourcesAndFavorites = true,
                        streamWillFlush = false,
                        forceBindingsNotify = false,
                    )
                }
                Lifecycle.Event.ON_STOP -> {
                    catchupServerSeekJob?.cancel()
                    catchupServerSeekJob = null
                    pendingCatchupSeekPosMs = null
                    frameRateController.restoreDefault(activity)
                    releasePlayer()
                    exitInAppPip()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            stopObserving?.invoke()
            lifecycleOwner.lifecycle.removeObserver(observer)
            frameRateController.restoreDefault(activity)
            releasePlayer()
            exitInAppPip()
        }
    }

    // The info card's FPS poll is read-only. Replacing the media cancels the pending match.
    LaunchedEffect(renderedPlayback, prefs.autoFrameRateEnabled, audioOnlyMode) {
        val activity = context as? Activity ?: return@LaunchedEffect
        if (!prefs.autoFrameRateEnabled || audioOnlyMode) {
            frameRateController.restoreDefault(activity)
            return@LaunchedEffect
        }
        val rendered = renderedPlayback ?: return@LaunchedEffect
        val activePlayer = player ?: return@LaunchedEffect
        val cadence = StreamPlayback.outputCadence(activePlayer) ?: return@LaunchedEffect
        val firstDecision = SystemClock.elapsedRealtime() + FrameRateController.DEBOUNCE_MS
        var matched = false
        cadence.collectLatest { fps ->
            if (fps == null) return@collectLatest
            delay(if (matched) 3_000L else (firstDecision - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (playbackIntent.isCurrent(rendered) && player === activePlayer && activePlayer.playWhenReady) {
                frameRateController.match(activity, playerView, fps)
                matched = true
            }
        }
    }

    DisposableEffect(player) {
        val p = player
        if (p != null) {
            val activity = context as? Activity
            fun setScreenOn(keepOn: Boolean) {
                val window = activity?.window ?: return
                if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) = setScreenOn(isPlaying)
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    videoFormat = p.videoFormat
                }
                override fun onRenderedFirstFrame() {
                    ZapTrace.onFirstFrame(SystemClock.elapsedRealtime())
                    PlaybackDiagCenter.recordEvent("DISPLAY", "first frame afr=${prefs.autoFrameRateEnabled} anti4k=${prefs.rebuildOn4kZap} hz=${playerView.display?.refreshRate}")
                    renderedPlayback = playbackIntent.active?.takeIf { it.mediaId == p.currentMediaItem?.mediaId }
                    firstFrameRendered = true
                    playerView.setKeepContentOnPlayerReset(true)
                    playerView.setShutterBackgroundColor(Color.TRANSPARENT)
                    if (Log.isLoggable(ZAP_TAG, Log.DEBUG)) {
                        ZapTrace.summaryLineOnce()?.let { Log.d(ZAP_TAG, it) }
                    }
                }
                override fun onTracksChanged(tracks: Tracks) {
                    videoFormat = p.videoFormat
                    audioTracks = TracksFlattening.audioTracks(tracks)
                    subtitleTracks = TracksFlattening.subtitleTracks(tracks)
                    if (subtitleOverrideGroup < 0 && !subtitleDisabled && subtitleTracks.isNotEmpty()) {
                        PlayerTrackHelper.applyDefaultSubtitlePreference(context, p, tracks, subtitleTracks)?.let { sel ->
                            subtitleDisabled = sel.disabled
                            subtitleOverrideGroup = sel.overrideGroup
                            subtitleOverrideTrack = sel.overrideTrack
                        }
                    }
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    audioOverrideGroup = -1
                    audioOverrideTrack = -1
                    subtitleDisabled = !Prefs.isDefaultSubtitlesEnabled(context)
                    subtitleOverrideGroup = -1
                    subtitleOverrideTrack = -1
                    clearAudioOverride(p)
                    if (subtitleDisabled) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                    } else {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .build()
                    }
                }
            }
            p.addListener(listener)
            // Backfill current state in case fast LAN/multicast playback fired callbacks before DisposableEffect ran.
            p.videoFormat?.let { videoFormat = it }
            if (p.currentTracks.groups.isNotEmpty()) {
                listener.onTracksChanged(p.currentTracks)
            }
            setScreenOn(p.isPlaying)
            onDispose {
                setScreenOn(false)
                p.removeListener(listener)
            }
        } else {
            onDispose { }
        }
    }

    BindChannelSwitchLoading(channelSwitch, player)

    // ── 播放列表加载 & 提交 ──────────────────────────────────────────────────
    suspend fun parsePlaylist(content: String, source: String): List<ChannelGroup> =
        withContext(Dispatchers.Default) {
            val playlist = M3uParser.parsePlaylist(content, source)
            val grouped = ChannelGrouper.group(playlist.channels)
            SourcePlaylistCache.put(context, source, grouped, playlist.headerEpgUrl.orEmpty())
            grouped
        }

    fun commitPlaylist(update: PlaylistApplication, mode: PlaylistUpdateMode) {
        val policy = playbackIntent.commitPlaylist(
            update,
            canPrepare = catchupRequest == null && player != null,
            initial = mode == PlaylistUpdateMode.Initial,
            recovery = mode == PlaylistUpdateMode.Recovery,
        )
        channelGroups = update.groups
        policy.groupIndex?.let { currentGroupIndex = it }
        policy.variantIndex?.let { currentVariantIndex = it }
        val initialGroup = update.groups.getOrNull(currentGroupIndex)
            ?.takeIf { mode == PlaylistUpdateMode.Initial && catchupRequest == null && player != null }
        val initialPreferred = initialGroup?.let { LiveSourcePolicy.preferredIndex(context, it) }
        if (initialPreferred != null &&
            LiveSourcePolicy.line(initialGroup.variants[initialPreferred].channel) !=
                playbackIntent.request?.channel?.let(LiveSourcePolicy::line)
        ) {
            currentVariantIndex = initialPreferred
            prepareRequest(player!!, MediaPlaybackRequest(initialGroup.variants[initialPreferred].channel))
        } else if (policy.prepare != null) {
            if (mode == PlaylistUpdateMode.Recovery) channelSwitch.show()
            player?.let { prepareRequest(it, policy.prepare) }
            Prefs.setLastChannel(context, policy.prepare.channel.url, policy.prepare.channel.title)
        } else if (mode == PlaylistUpdateMode.Initial &&
            catchupRequest == null &&
            player != null &&
            playbackIntent.request == null &&
            update.groups.isNotEmpty()
        ) {
            val idx = (policy.groupIndex ?: 0).coerceIn(0, update.groups.lastIndex)
            val fallbackCh = update.groups[idx].defaultChannel
            if (fallbackCh.url.isNotBlank()) {
                currentGroupIndex = idx
                currentVariantIndex = update.groups[idx].defaultVariantIndex.coerceIn(0, update.groups[idx].variants.lastIndex)
                prepareRequest(player!!, MediaPlaybackRequest(fallbackCh))
                Prefs.setLastChannel(context, fallbackCh.url, fallbackCh.title)
            }
        }
        // 统一按标准台标尺寸预取一次（消除旧 80×50 100% 缓存未命中的二次预取）
        scope.launch {
            while (!heavyWorkEnabled) delay(250L)
            if (channelGroups !== update.groups) return@launch
            val logos = buildPrefetchLogoUrls(ChannelGrouper.displayChannels(update.groups), currentGroupIndex).take(48)
            LogoLoader.prefetch(context, logos, LogoLoader.CANONICAL_WIDTH_PX, LogoLoader.CANONICAL_HEIGHT_PX)
        }
    }

    suspend fun applyPlaylistContent(
        ticket: Long,
        mode: PlaylistUpdateMode,
        load: suspend () -> String?,
        valid: () -> Boolean = { true },
    ): Boolean {
        val source = Prefs.getLiveSource(context)
        return playbackIntent.updatePlaylist(
            ticket,
            { liveSelection() },
            load,
            { parsePlaylist(it, source) },
            mode != PlaylistUpdateMode.Initial,
            { Prefs.getLiveSource(context) == source && valid() },
            { commitPlaylist(it, mode) },
        )
    }

    LaunchedEffect(playlistFileName, url, title) {
        if (channelGroups.isNotEmpty()) return@LaunchedEffect
        val liveSource = Prefs.getLiveSource(context)
        val explicitFile = Prefs.getPlaylistFileName(context)?.takeIf { it.isNotBlank() }
            ?: playlistFileName?.takeIf { it.isNotBlank() }
        // 优先命中内存缓存或直接复用 ColdStartPrewarmer 正在进行的单飞解析，避免冷启双解析。
        val prewarmed = liveSource.takeIf { it.isNotBlank() }?.let { src ->
            runCatching { SourcePlaylistCache.loadCachedOrParse(context, src, explicitFile) }.getOrNull()
        }
        if (prewarmed != null && prewarmed.groups.isNotEmpty()) {
            playbackIntent.updatePlaylist(
                playbackIntent.ticket(),
                { liveSelection() },
                { prewarmed },
                { it.groups },
                recovery = false,
                stillValid = { Prefs.getLiveSource(context) == liveSource },
                apply = { commitPlaylist(it, PlaylistUpdateMode.Initial) },
            )
            return@LaunchedEffect
        }
        val fileName = explicitFile
            ?: liveSource.takeIf { it.isNotBlank() }?.let { PlaylistCache.fileNameForSource(it) }
        if (fileName != null) {
            applyPlaylistContent(
                playbackIntent.ticket(),
                PlaylistUpdateMode.Initial,
                { withContext(Dispatchers.IO) { PlaylistCache.read(context, fileName) } },
            )
        }
    }

    LaunchedEffect(Unit) {
        BackgroundSourceUpdater.playlistUpdated.collectLatest { update ->
            playbackIntent.updatePlaylist(
                playbackIntent.ticket(), { liveSelection() }, { update }, { it.groups },
                recovery = false, stillValid = { update.current(context) },
                apply = { commitPlaylist(it, PlaylistUpdateMode.Background) },
            )
        }
    }

    fun stopWithTerminalError(p: ExoPlayer, failed: PreparedPlayback, failure: PlaybackFailure) {
        StreamPlayback.cancelWatchdog(p)
        clearStaleVideoFrameToBlack(p)
        channelSwitch.hide()
        playback.onPlaybackErrorChanged(
            PlayerTrackHelper.buildTerminalErrorState(
                channelTitle = failed.request.channel.title,
                httpStatusCode = failure.httpStatusCode,
                errorCodeName = failure.errorCodeName,
                message = failure.message,
                appLanguage = prefs.appLanguage,
            )
        )
    }

    LaunchedEffect(Unit) {
        var recovery: kotlinx.coroutines.Job? = null
        for (failure in playbackErrorEvents) {
            val failed = failure.playback
            val p = player ?: continue
            if (!playbackIntent.isCurrent(failed) || p.currentMediaItem?.mediaId != failed.mediaId) continue
            recovery?.cancel()
            if (!pcmFallback && prefs.audioPassthroughMode == AudioPassthroughMode.FORCE &&
                failure.errorCodeName.startsWith("ERROR_CODE_AUDIO_TRACK_")) {
                pcmFallback = true
                PlaybackDiagCenter.recordEvent("AUDIO", "passthrough failed, retry PCM")
                rebuildPlayer(playerUsesSoftVideo)
                continue
            }
            if (failed.request.isCatchup) {
                if (catchupRetryCount >= 3 || failure.errorCodeName == "FIRST_FRAME_TIMEOUT" ||
                    failure.errorCodeName == "VIDEO_EXCEEDS_CAPABILITIES") {
                    stopWithTerminalError(p, failed, failure)
                    continue
                }
                catchupRetryCount += 1
                val resume = catchupResume(p)
                recovery = launch {
                    delay(800L)
                    if (player === p && playbackIntent.isCurrent(failed) && p.currentMediaItem?.mediaId == failed.mediaId) {
                        prepareRequest(p, failed.request, resume = resume)
                    }
                }
                continue
            }
            val failedLine = LiveSourcePolicy.line(failed.request.channel)
            val groupIndex = if (playbackIntent.retainsUnlistedLive) null else groupIndexForLine(failedLine)
            val group = groupIndex?.let { channelGroups[it] }
            val action = playbackIntent.liveAttempts.onFailure(
                group = group,
                failed = failedLine,
                errorCode = failure.errorCodeName,
                httpStatusCode = failure.httpStatusCode,
                rankUntried = { g, candidates ->
                    val endpoints = g.variants.map { streamDefaults.resolve(it.channel) }
                    StreamSourceRacer.pickBestFailoverIndex(endpoints, candidates)
                },
            )
            if (action != LiveSourcePolicy.Recovery.LiveEdge && action != LiveSourcePolicy.Recovery.Reload) {
                StreamSourceRacer.recordFailure(failed.endpoint)
            }
            when (action) {
                LiveSourcePolicy.Recovery.LiveEdge -> {
                    // Reload the stream at its default live position without fetching the whole channel list.
                    val backoffMs = playbackIntent.liveAttempts.liveEdgeBackoffMs()
                    Log.i("IQTV-PLAY", "Behind live window -> live edge attempt=${playbackIntent.liveAttempts.liveEdgeAttempts} delayMs=$backoffMs")
                    if (backoffMs <= 0L) {
                        prepareRequest(p, failed.request, zapTracking = false)
                    } else {
                        recovery = launch(Dispatchers.Main) {
                            delay(backoffMs)
                            if (player === p && playbackIntent.isCurrent(failed) && p.currentMediaItem?.mediaId == failed.mediaId) {
                                prepareRequest(p, failed.request, zapTracking = false)
                            }
                        }
                    }
                    continue
                }
                LiveSourcePolicy.Recovery.Reload -> {
                    Log.i("IQTV-PLAY", "Live transient recovery code=${failure.errorCodeName} http=${failure.httpStatusCode}")
                    if (failure.errorCodeName == "LIVE_PLAYBACK_STALLED") {
                        rebuildPlayer(playerUsesSoftVideo)
                    } else {
                        recovery = launch(Dispatchers.Main) {
                            delay(600L)
                            if (player === p && playbackIntent.isCurrent(failed) && p.currentMediaItem?.mediaId == failed.mediaId) {
                                prepareRequest(p, failed.request, zapTracking = false)
                            }
                        }
                    }
                    continue
                }
                is LiveSourcePolicy.Recovery.Switch -> {
                    val variants = checkNotNull(group).variants
                    val fromLabel = variants[action.from].qualityLabel
                    val nextVariant = variants[action.to]
                    Log.i("IQTV-PLAY", "Live failover ${action.from + 1}->${action.to + 1}/${variants.size} code=${failure.errorCodeName}")
                    Toast.makeText(context, AppStrings.tr(
                        prefs.appLanguage,
                        "${fromLabel}播放失败，正在切换至${nextVariant.qualityLabel}",
                        "Could not play $fromLabel. Switching to ${nextVariant.qualityLabel}.",
                    ), Toast.LENGTH_SHORT).show()
                    channelSwitch.show()
                    currentGroupIndex = checkNotNull(groupIndex)
                    currentVariantIndex = action.to
                    val nextPlayer = ensureHardwarePlayerForNewZap(nextVariant.channel)
                    if (nextPlayer != null) prepareRequest(nextPlayer, MediaPlaybackRequest(nextVariant.channel))
                    continue
                }
                LiveSourcePolicy.Recovery.Stop -> {
                    stopWithTerminalError(p, failed, failure)
                    continue
                }
                LiveSourcePolicy.Recovery.Refresh -> Unit
            }
            channelSwitch.show()
            val source = Prefs.getLiveSource(context)
            recovery = launch {
                val recovered = playbackIntent.recover(
                    failure,
                    { liveSelection() },
                    {
                        BackgroundSourceUpdater.refresh(context, source)?.takeIf { it.current(context) }
                    },
                    { it.groups },
                    { player === p && p.currentMediaItem?.mediaId == failed.mediaId && Prefs.getLiveSource(context) == source },
                    { commitPlaylist(it, PlaylistUpdateMode.Recovery) },
                )
                if (!recovered && playbackIntent.isCurrent(failed)) {
                    stopWithTerminalError(p, failed, failure)
                }
            }
        }
    }

    // 相邻频道实验预热
    val urlsForPrewarm = remember(channelGroups, prefs.zapPreconnectEnabled, prefs.multicastPrewarmEnabled) {
        if (prefs.zapPreconnectEnabled || prefs.multicastPrewarmEnabled) channelGroups.map { it.variants.firstOrNull()?.channel?.url.orEmpty() }
        else emptyList()
    }
    LaunchedEffect(urlsForPrewarm, prefs.zapPreconnectEnabled, prefs.multicastPrewarmEnabled, drawerOpen, firstFrameRendered, currentGroupIndex) {
        val urls = urlsForPrewarm
        if (urls.isEmpty()) return@LaunchedEffect
        val idle = firstFrameRendered && !drawerOpen
        if (prefs.zapPreconnectEnabled) {
            ZapPreconnect.warmNeighbours(context, urls, currentGroupIndex, drawerOpen, idle)
        }
        if (prefs.multicastPrewarmEnabled) {
            MulticastPrewarm.warmNeighbour(context, urls, currentGroupIndex, drawerOpen, idle)
        }
    }

    LaunchedEffect(Unit) {
        AutoUpdateScheduler.start(context)
        AutoUpdateScheduler.events.collect { message ->
            AutoUpdateScheduler.clearReplayedEvent()
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            prefs.autoUpdateTick++
        }
    }

    // EPG 刷新事件常驻订阅（受总开关门控，关闭后不接受新 EPG 写入）
    LaunchedEffect(Unit) {
        launch {
            BackgroundSourceUpdater.epgUpdated.collect { data ->
                if (!prefs.epgEnabled) return@collect
                epgData = data
                epgVersion++
                epgLoadFailed = false
            }
        }
        launch {
            manualEpgRequests.collect {
                if (!prefs.epgEnabled) return@collect
                if (ManualRefreshPolicy.actionFor(true, false) == ManualRefreshPolicy.Action.CALL_SCHEDULER) {
                    AutoUpdateScheduler.requestManualEpg(context)
                }
            }
        }
    }

    // EPG 按需加载与总开关热切换（开启时冷启仍等首帧后加载以防抢占起播 IO；关闭时立即清空内存与显示）
    var epgPreviouslyDisabled by remember { mutableStateOf(false) }
    LaunchedEffect(prefs.epgEnabled) {
        if (!prefs.epgEnabled) {
            epgPreviouslyDisabled = true
            epgData = null
            nowProgramByUrl = emptyMap()
            epgLoadFailed = false
            epgVersion++
            return@LaunchedEffect
        }
        val wasDisabled = epgPreviouslyDisabled
        epgPreviouslyDisabled = false
        val epgSource = withContext(Dispatchers.IO) {
            BackgroundSourceUpdater.resolveOrDetectEpgSource(context)
        }
        if (epgSource.isNotBlank()) {
            prefs.epgSourceConfigured = true
            if (!wasDisabled) {
                withTimeoutOrNull(ColdStartPolicy.EPG_CACHE_FALLBACK_MS) {
                    snapshotFlow { firstFrameRendered }.first { it }
                }
                if (ColdStartPolicy.EPG_POST_FIRST_FRAME_DELAY_MS > 0L) {
                    delay(ColdStartPolicy.EPG_POST_FIRST_FRAME_DELAY_MS)
                }
            }
            val t0 = System.currentTimeMillis()
            val cachedEpg = withContext(Dispatchers.IO) {
                PerfTrace.section("IQTV-epg-cache-load") {
                    EpgRepository.load(context, epgSource, forceRefresh = false)
                }
            }
            epgLoadFailed = cachedEpg == null
            PerfTrace.d { "epg_cache_load ms=${System.currentTimeMillis() - t0} firstFrame=$firstFrameRendered" }
            if (cachedEpg != null && BackgroundSourceUpdater.isEffectiveEpgMatch(context, epgSource)) {
                epgData = cachedEpg
                epgVersion++
            } else if (wasDisabled) {
                requestManualEpg()
            }
        }
    }

    // Fullscreen playback needs no guide query. The banner only needs the playing station.
    val guideGroups = remember(drawerChannelGroups, channelGroups, drawerOpen, playingGroup, needsClockTick) {
        when {
            drawerOpen -> drawerChannelGroups
            needsClockTick -> listOfNotNull(playingGroup)
            else -> emptyList()
        }
    }
    LaunchedEffect(epgData, epgVersion, nowMillis, guideGroups, prefs.epgOffsetMinutes, prefs.epgEnabled) {
        if (!prefs.epgEnabled) {
            nowProgramByUrl = emptyMap()
            return@LaunchedEffect
        }
        if (guideGroups.isEmpty()) return@LaunchedEffect
        val data = epgData
        if (data == null || guideGroups.isEmpty()) {
            nowProgramByUrl = emptyMap()
            return@LaunchedEffect
        }
        val queryNow = System.currentTimeMillis()
        val offsetMs = prefs.epgOffsetMinutes.toLong() * 60_000L
        val shiftedNow = queryNow - offsetMs
        val map = withContext(Dispatchers.IO) {
            if (EpgRepository.isSqlBacked(data)) {
                EpgSqlStore.queryNowPrograms(context, guideGroups, queryNow)
            } else {
                buildMap {
                    for (group in guideGroups) {
                        val displayChannel = group.defaultChannel
                        val t = data.nowProgramTitle(displayChannel, shiftedNow)
                        if (!t.isNullOrBlank()) {
                            val current = data.nowProgram(displayChannel, shiftedNow)
                            val next = data.nextProgram(displayChannel, shiftedNow)
                            val progress = current?.let {
                                val d = (it.endMillis - it.startMillis).toFloat()
                                if (d <= 0f) null else ((shiftedNow - it.startMillis).toFloat() / d).coerceIn(0f, 1f)
                            }
                            val ui = NowProgramUi(
                                title = t,
                                progress = progress,
                                nextTitle = next?.title,
                                startMillis = current?.let { it.startMillis + offsetMs } ?: 0L,
                                endMillis = current?.let { it.endMillis + offsetMs } ?: 0L,
                                nextStartMillis = next?.let { it.startMillis + offsetMs } ?: 0L,
                            )
                            for (variant in group.variants) put(variant.channel.url, ui)
                        }
                    }
                }
            }
        }
        nowProgramByUrl = map
    }

    val epgProgramProvider: (suspend (Channel) -> List<EpgProgram>)? = remember(epgData, epgVersion, prefs.epgOffsetMinutes, prefs.epgEnabled) {
        if (!prefs.epgEnabled) return@remember null
        val d = epgData
        if (d != null && EpgRepository.isSqlBacked(d)) {
            { ch -> withContext(Dispatchers.IO) { EpgSqlStore.queryChannelPrograms(context, ch) } }
        } else null
    }

    // ── 切台与音轨操作 ───────────────────────────────────────────────────────
    fun flushRecentChannels(gen: Int? = null) {
        recentCache.flush(gen)
    }

    fun recordRecentChannel(group: ChannelGroup, number: Int, variantIndex: Int) {
        recentEntries = recentCache.record(group, number, variantIndex)
        val gen = recentCache.generationSnapshot()
        recentWriteJob?.cancel()
        recentWriteJob = scope.launch(Dispatchers.IO) {
            delay(400L)
            flushRecentChannels(gen)
        }
    }

    fun startPlayback(request: MediaPlaybackRequest, showLoading: Boolean = true) {
        val sameLive = !request.isCatchup && LiveSourcePolicy.line(request.channel) ==
            playbackIntent.request?.channel?.let(LiveSourcePolicy::line)
        if (showLoading && !sameLive) channelSwitch.show()
        val p = ensureHardwarePlayerForNewZap(request.channel)
        if (p != null) prepareRequest(p, request) else playbackIntent.retain(request)
    }

    fun playGroupVariant(groupIndex: Int, variantIndex: Int, selectedAt: Long = SystemClock.elapsedRealtime()) {
        val group = channelGroups.getOrNull(groupIndex) ?: return
        val channel = group.variants.getOrNull(variantIndex)?.channel ?: return
        variantRaceJob?.cancel()
        variantRaceJob = null
        ZapPreconnect.cancel()
        MulticastPrewarm.cancel()
        syncAudioProcessorConfig()
        if (Log.isLoggable(ZAP_TAG, Log.DEBUG)) {
            ZapTrace.onZapRequested(ZapTrace.groupKey(groupIndex), selectedAt)
        }
        playbackIntent.beginSelection()
        catchupServerSeekJob?.cancel()
        pendingCatchupSeekPosMs = null
        catchupRequest = null
        currentGroupIndex = groupIndex
        currentVariantIndex = variantIndex
        startPlayback(MediaPlaybackRequest(channel))
        Prefs.setLastChannel(context, channel.url, channel.title)
        recordRecentChannel(group, groupIndex + 1, variantIndex)
        if (prefs.logoLoadEnabled && channelGroups.isNotEmpty()) {
            val adjacentLogos = buildAdjacentLogoUrls(channelGroups, groupIndex)
            if (adjacentLogos.isNotEmpty()) {
                scope.launch {
                    LogoLoader.prefetch(
                        context,
                        adjacentLogos,
                        LogoLoader.CANONICAL_WIDTH_PX,
                        LogoLoader.CANONICAL_HEIGHT_PX,
                    )
                }
            }
        }
    }

    fun playGroupAuto(groupIndex: Int) {
        val selectedAt = SystemClock.elapsedRealtime()
        catchupServerSeekJob?.cancel()
        catchupServerSeekJob = null
        pendingCatchupSeekPosMs = null
        variantRaceJob?.cancel()
        variantRaceJob = null
        val group = channelGroups.getOrNull(groupIndex) ?: return
        if (group.variants.size == 1) {
            playGroupVariant(groupIndex, 0, selectedAt)
            return
        }
        val lines = group.variants.map { streamDefaults.resolve(it.channel) }
        val preferred = LiveSourcePolicy.preferredIndex(context, group)
        val immediate = StreamSourceRacer.immediateIndex(lines, group.defaultVariantIndex, preferred)
        if (immediate != null) {
            playGroupVariant(groupIndex, immediate, selectedAt)
            return
        }
        channelSwitch.show()
        StreamPlayback.cancelWatchdog(player)
        val ticket = playbackIntent.beginSelection()
        variantRaceJob = scope.launch {
            val winner = StreamSourceRacer.raceBestVariantIndex(lines, group.defaultVariantIndex)
            variantRaceJob = null
            if (playbackIntent.matches(ticket) && channelGroups.getOrNull(groupIndex) === group) {
                PlaybackDiagCenter.recordEvent("ZAP", "selection_ms=${SystemClock.elapsedRealtime() - selectedAt}")
                playGroupVariant(groupIndex, winner, selectedAt)
            }
        }
    }

    fun playChannel(channel: Channel) {
        val targetIdx = channelGroups.indexOfFirst { group ->
            group.variants.any { it.channel.url == channel.url && (channel.id == 0L || it.channel.id == channel.id) }
        }
        if (targetIdx < 0) return
        val active = playbackIntent.active
        if (catchupRequest == null &&
            targetIdx == currentGroupIndex &&
            active != null && playbackIntent.isCurrent(active) &&
            player?.playbackState != Player.STATE_ENDED && player?.currentMediaItem?.mediaId == active.mediaId &&
            channelGroups[targetIdx].variants.any {
                LiveSourcePolicy.line(it.channel) == LiveSourcePolicy.line(active.request.channel)
            }
        ) {
            // 已在播放当前频道时再次确认：不重载，直接收起选台抽屉进入全屏
            sidebarController.closeDrawer()
            uiController.closeDrawer()
            return
        }
        channel.logoUrl?.trim()?.takeIf { it.isNotBlank() }?.let { u ->
            scope.launch { LogoLoader.prefetch(context, listOf(u), LogoLoader.CANONICAL_WIDTH_PX, LogoLoader.CANONICAL_HEIGHT_PX) }
        }
        playGroupAuto(targetIdx)
    }

    fun applyAudioOverride(groupIndex: Int, trackIndex: Int) {
        val p = player ?: return
        PlayerTrackHelper.applyAudioOverride(p, groupIndex, trackIndex)?.let { (g, t) ->
            audioOverrideGroup = g
            audioOverrideTrack = t
        }
    }

    fun applySubtitleOverride(item: SubtitleTrackUi.Item) {
        val p = player ?: return
        PlayerTrackHelper.applySubtitleOverride(p, item)?.let { sel ->
            subtitleDisabled = sel.disabled
            subtitleOverrideGroup = sel.overrideGroup
            subtitleOverrideTrack = sel.overrideTrack
        }
    }

    fun enterInAppPip() {
        val gs = channelGroups
        val live = playbackIntent.liveOwner(gs, currentGroupIndex, currentVariantIndex)
        val gIdx = live.groupIndex
        val liveCh = live.channel ?: return
        if (gIdx !in gs.indices) return
        val pipView = playback.pipPlayerView ?: return
        val prev = pipPlayer
        pipPlayer = null
        runCatching { prev?.release() }

        val pipCandidate = PlayerPipHelper.selectPipCandidate(gs, gIdx, liveCh, recentEntries)
        val p = PlayerPipHelper.createAuxiliaryPlayer(context) { failedPlayer, _ ->
            if (pipPlayer === failedPlayer) {
                exitInAppPip()
                Toast.makeText(
                    context,
                    AppStrings.tr(prefs.appLanguage, "设备解码通道不足或流异常，已退出画中画", "Decoder busy or stream failed, exited PiP"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        pipPlayer = p
        pipChannel = pipCandidate
        pipView.player = p
        playback.pipLabelView?.text = PlayerPipHelper.formatLabel(pipCandidate, prefs.appLanguage)
        playback.pipContainerView?.visibility = View.VISIBLE
        StreamPlayback.prepareAuxiliaryMutedPlayer(p, context, pipCandidate)
        uiController.hideInfoCard()
        Toast.makeText(
            context,
            AppStrings.tr(prefs.appLanguage, "画中画已开启：可换台双看，右键互换，双击返回退出", "PiP active: zap to second channel, Right to swap, 2x Back to exit"),
            Toast.LENGTH_SHORT,
        ).show()
    }

    fun swapInAppPip(): Boolean {
        val p = pipPlayer ?: return false
        val gs = channelGroups
        val oldPipCh = pipChannel ?: return false
        val live = playbackIntent.liveOwner(gs, currentGroupIndex, currentVariantIndex)
        val oldMainG = live.groupIndex
        val oldMainCh = live.channel ?: return false
        val (oldPipG, oldPipV) = ChannelGrouper.positionOfLine(gs, oldPipCh) ?: run {
            Toast.makeText(context, AppStrings.tr(prefs.appLanguage, "小窗频道源已从列表移除", "PiP stream is no longer listed"), Toast.LENGTH_SHORT).show()
            return true
        }
        if (oldMainG !in gs.indices) return false
        if (oldMainG == oldPipG && oldMainCh.url == oldPipCh.url) {
            Toast.makeText(
                context,
                AppStrings.tr(prefs.appLanguage, "请先换台到第二个频道后再按右键切换", "Zap to another channel before swapping"),
                Toast.LENGTH_SHORT,
            ).show()
            return true
        }
        p.stop()
        pipChannel = oldMainCh
        playback.pipLabelView?.text = PlayerPipHelper.formatLabel(oldMainCh, prefs.appLanguage)
        playGroupVariant(oldPipG, oldPipV)
        uiController.showInfoCard(focused = false)
        StreamPlayback.prepareAuxiliaryMutedPlayer(p, context, oldMainCh)
        return true
    }

    val currentChannelAspectKey = remember(playingGroup, currentChannel) {
        currentChannel?.let { ChannelGrouper.channelIdentityKey(it) } ?: playingGroup?.key
    }
    val channelAspectOverride = remember(currentChannelAspectKey, prefs.channelAspectVersion, prefs.videoAspectMode) {
        currentChannelAspectKey?.let { Prefs.getChannelAspectMode(context, it) }
    }
    val effectiveAspectMode = channelAspectOverride ?: prefs.videoAspectMode
    LaunchedEffect(effectiveAspectMode) { playerView.resizeMode = effectiveAspectMode.resizeModeValue }

    val bannerQuickActions = remember(playingGroup, playingVariantIndex, effectiveAspectMode, channelAspectOverride, prefs.appLanguage, inAppPipActive, audioOnlyMode, prefs.favoriteUrls, currentChannel, catchupRequest) {
        buildBannerQuickActions(
            playingGroup = playingGroup,
            playingVariantIndex = playingVariantIndex,
            effectiveAspectMode = effectiveAspectMode,
            channelAspectOverride = channelAspectOverride,
            appLanguage = prefs.appLanguage,
            inAppPipActive = inAppPipActive,
            audioOnlyMode = audioOnlyMode,
            favoriteUrls = prefs.favoriteUrls,
            currentChannel = currentChannel,
            catchupRequest = catchupRequest,
        )
    }

    fun returnFromCatchupToLive(req: CatchupPlayRequest): Boolean {
        catchupServerSeekJob?.cancel()
        pendingCatchupSeekPosMs = null
        val transition = playbackIntent.returnToLive(req, channelGroups) ?: return false
        if (transition.groupIndex != null) {
            playChannel(transition.request.channel)
        } else {
            catchupRequest = null
            startPlayback(transition.request)
        }
        return true
    }

    fun startTimeshiftFromLive(channel: Channel, initialOffsetMs: Long = CatchupHelper.DEFAULT_TIMESHIFT_INITIAL_OFFSET_MS): Boolean {
        val nowMs = System.currentTimeMillis()
        val req = CatchupHelper.buildTimeshiftRequest(
            channel = channel,
            targetMs = nowMs - initialOffsetMs.coerceAtLeast(10_000L),
            nowMs = nowMs,
            lang = prefs.appLanguage,
        ) ?: return false
        catchupServerSeekJob?.cancel()
        pendingCatchupSeekPosMs = null
        catchupRetryCount = 0
        val bound = PlaybackIntent.catchup(allChannels, req, playbackIntent.request) ?: return false
        playbackIntent.beginSelection()
        catchupRequest = req
        catchupPositionMs = (req.streamStartMillis - req.startMillis).coerceAtLeast(0L)
        catchupSeekPingAt = maxOf(SystemClock.elapsedRealtime(), catchupSeekPingAt + 1L)
        startPlayback(bound, true)
        return true
    }

    fun triggerQuickAction(actionId: InfoCardQuickActionId) {
        when (actionId) {
            InfoCardQuickActionId.SEARCH -> uiController.openSearchDialog()
            InfoCardQuickActionId.TIMESHIFT -> {
                val activeCatchup = catchupRequest
                if (activeCatchup != null) {
                    returnFromCatchupToLive(activeCatchup)
                    uiController.hideInfoCard()
                } else {
                    val ch = currentChannel ?: return
                    if (startTimeshiftFromLive(ch)) {
                        uiController.hideInfoCard()
                        Toast.makeText(
                            context,
                            AppStrings.tr(prefs.appLanguage, "已进入时移：按左右键快进/快退，按返回键回直播", "Timeshift active: Left/Right to seek, Back for Live"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        Toast.makeText(
                            context,
                            AppStrings.tr(prefs.appLanguage, "当前频道不支持时移", "Timeshift not supported for this channel"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            InfoCardQuickActionId.FAVORITE -> {
                val ch = currentChannel ?: return
                Prefs.toggleFavoriteUrl(context, ch.url)
                prefs.favoriteUrls = Prefs.getFavoriteUrls(context)
                uiController.noteInfoCardInteraction(promoteManual = true)
            }
            InfoCardQuickActionId.SOURCE -> uiController.openQualityDialog(playingGroupIndex)
            InfoCardQuickActionId.ASPECT -> {
                val next = effectiveAspectMode.next()
                val chKey = currentChannelAspectKey
                if (!chKey.isNullOrBlank()) {
                    Prefs.setChannelAspectMode(context, chKey, if (next == prefs.videoAspectMode) null else next)
                    prefs.channelAspectVersion++
                    Toast.makeText(
                        context,
                        if (next == prefs.videoAspectMode) {
                            AppStrings.tr(prefs.appLanguage, "本台画面比例：跟随全局默认（${next.localizedLabel(prefs.appLanguage)}）", "Channel aspect: Global default (${next.localizedLabel(prefs.appLanguage)})")
                        } else {
                            AppStrings.tr(prefs.appLanguage, "本台画面比例：${next.localizedLabel(prefs.appLanguage)}", "Channel aspect: ${next.localizedLabel(prefs.appLanguage)}")
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    prefs.videoAspectMode = next
                    Prefs.setVideoAspectMode(context, next)
                }
                uiController.noteInfoCardInteraction(promoteManual = true)
            }
            InfoCardQuickActionId.AUDIO -> uiController.openAudioDialog()
            InfoCardQuickActionId.AUDIO_ONLY -> {
                val next = !audioOnlyMode
                audioOnlyMode = next
                applyAudioOnlyTrackSelection(player, next)
                if (next) StreamPlayback.cancelWatchdog(player)
                uiController.noteInfoCardInteraction(promoteManual = true)
                Toast.makeText(
                    context,
                    if (next) AppStrings.tr(prefs.appLanguage, "已进入纯音频模式（再点恢复画面）", "Audio-only mode enabled")
                    else AppStrings.tr(prefs.appLanguage, "已恢复视频画面", "Video playback restored"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            InfoCardQuickActionId.SUBTITLE -> uiController.openSubtitleDialog()
            InfoCardQuickActionId.PIP -> if (pipChannel != null) exitInAppPip() else enterInAppPip()
            InfoCardQuickActionId.SETTINGS -> uiController.openSettings()
        }
    }

    fun playLastChannel(): Boolean {
        if (uiController.isBlockingOverlayOpen) return false
        val now = System.currentTimeMillis()
        if (now - lastChannelSwitchAt < 600L) return false
        val currentGroupKey = channelGroups.getOrNull(currentGroupIndex)?.key
        val target = RecentChannels.previousResolved(recentEntries, channelGroups, currentGroupKey) ?: return false
        if (target.groupIndex !in channelGroups.indices || target.variantIndex !in target.group.variants.indices) return false
        lastChannelSwitchAt = now
        playGroupVariant(target.groupIndex, resumeVariant(target.group, target.variantIndex))
        uiController.showInfoCard(focused = false)
        return true
    }

    // 持久化最近观看（暂停/退后台不丢）
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) {
                kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { flushRecentChannels() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { flushRecentChannels() }
        }
    }

    // ── 最近观看列表与信息卡回调接线 ──────────────────────────────────────────
    val recentResolved = remember(recentEntries, channelGroups, currentGroupIndex) {
        val currentGroupKey = channelGroups.getOrNull(currentGroupIndex)?.key
        RecentChannels.resolvedDistinct(recentEntries, channelGroups).map { resolved ->
            RecentChannelUi(
                title = resolved.group.displayTitle,
                number = resolved.groupIndex + 1,
                logoUrl = resolved.group.logoUrl ?: resolved.channel.logoUrl,
                selected = resolved.group.key == currentGroupKey,
                groupIndex = resolved.groupIndex,
                variantIndex = resolved.variantIndex,
            )
        }
    }
    val cardRecentItems = remember(recentResolved, catchupRequest != null, isSeekOverlayVisible) {
        if (InfoCardPolicy.showRecentRow(recentResolved.size, catchupRequest != null, isSeekOverlayVisible)) {
            InfoCardPolicy.cardRecentItems(recentResolved) { it.selected }
        } else emptyList()
    }
    val cardQuickActions = if (isSeekOverlayVisible) emptyList() else bannerQuickActions

    fun switchToRecent(item: RecentChannelUi): Boolean {
        if (item.groupIndex !in channelGroups.indices) return false
        val group = channelGroups[item.groupIndex]
        if (group.variants.isEmpty()) return false
        val variant = resumeVariant(group, item.variantIndex.takeIf { it in group.variants.indices } ?: group.defaultVariantIndex)
        sidebarController.closeDrawer()
        playGroupVariant(item.groupIndex, variant)
        return true
    }

    fun handleCatchupSeek(deltaMs: Long): Boolean {
        val p = player ?: return false
        val req = catchupRequest
        if (req == null) {
            val ch = currentChannel ?: return false
            if (deltaMs >= 0L || !CatchupHelper.supportsCatchup(ch)) return false
            return startTimeshiftFromLive(
                ch,
                maxOf(-deltaMs, CatchupHelper.DEFAULT_TIMESHIFT_INITIAL_OFFSET_MS),
            )
        }
        val effectiveEnd = if (req.isTimeshift) maxOf(req.endMillis, System.currentTimeMillis()) else req.endMillis
        val total = (effectiveEnd - req.startMillis).coerceAtLeast(1L)
        val baseOffset = pendingCatchupSeekPosMs
            ?: ((req.streamStartMillis - req.startMillis).coerceAtLeast(0L) + p.currentPosition.coerceAtLeast(0L))
        val targetOffset = (baseOffset + deltaMs).coerceIn(0L, total)
        if (req.isTimeshift && deltaMs > 0L && targetOffset >= total - 5_000L) {
            return returnFromCatchupToLive(req)
        }
        val streamBaseOffset = (req.streamStartMillis - req.startMillis).coerceAtLeast(0L)
        val localPos = targetOffset - streamBaseOffset
        val canDirectSeek = p.isCurrentMediaItemSeekable && localPos >= 0L &&
            (p.duration <= 0L || localPos <= p.duration)
        if (canDirectSeek) {
            catchupServerSeekJob?.cancel()
            pendingCatchupSeekPosMs = null
            p.seekTo(localPos)
            catchupSeekPingAt = maxOf(SystemClock.elapsedRealtime(), catchupSeekPingAt + 1L)
            catchupPositionMs = targetOffset
            return true
        }
        // Server-side time seek for non-seekable IPTV catchup/timeshift streams (e.g. RTSP/HTTP-TS ?playseek=).
        val owner = req.owner ?: allChannels.firstOrNull { it.url == req.liveUrl }
            ?: return false
        if (!CatchupHelper.supportsCatchup(owner)) return false
        pendingCatchupSeekPosMs = targetOffset
        catchupPositionMs = targetOffset
        catchupSeekPingAt = maxOf(SystemClock.elapsedRealtime(), catchupSeekPingAt + 1L)
        val seekTicket = playbackIntent.ticket()
        catchupServerSeekJob?.cancel()
        catchupServerSeekJob = scope.launch(Dispatchers.Main) {
            delay(550L)
            if (!playbackIntent.matches(seekTicket)) return@launch
            val latestReq = catchupRequest ?: return@launch
            if (latestReq.liveUrl != req.liveUrl) return@launch
            val nowMs = System.currentTimeMillis()
            val newEndMillis = if (latestReq.isTimeshift) maxOf(latestReq.endMillis, nowMs) else latestReq.endMillis
            val newStartMillis = (latestReq.startMillis + targetOffset).coerceIn(
                latestReq.startMillis,
                (newEndMillis - 5_000L).coerceAtLeast(latestReq.startMillis),
            )
            val newUrl = CatchupHelper.buildCatchupUrl(
                liveUrl = owner.url,
                modeRaw = owner.catchupMode,
                sourceTemplate = owner.catchupSource,
                start = java.time.Instant.ofEpochMilli(newStartMillis),
                stop = java.time.Instant.ofEpochMilli(newEndMillis),
                now = java.time.Instant.ofEpochMilli(nowMs),
            ) ?: run {
                pendingCatchupSeekPosMs = null
                return@launch
            }
            val updatedReq = latestReq.copy(
                catchupUrl = newUrl,
                endMillis = newEndMillis,
                streamStartMillis = newStartMillis,
            )
            val bound = PlaybackIntent.catchup(allChannels, updatedReq, playbackIntent.request)
                ?: run {
                    pendingCatchupSeekPosMs = null
                    return@launch
                }
            catchupRetryCount = 0
            catchupRequest = updatedReq
            pendingCatchupSeekPosMs = null
            startPlayback(bound, true)
        }
        return true
    }

    fun prepareDrawerOpen() {
        clearDrawerSourcePreview()
        val activeGroups = ChannelGrouper.sortedDrawerGroups(
            channelGroups = channelGroups,
            favoriteUrls = prefs.favoriteUrls,
            showFavorites = prefs.showFavoritesGroup,
            showAll = prefs.showAllChannelsGroup,
            groupConfig = Prefs.getSourceGroupConfig(context, prefs.activeSourceId ?: "default"),
        )
        sidebarController.openDrawer(
            availableGroups = activeGroups,
            playingGroup = playingGroup,
            favoriteUrls = prefs.favoriteUrls,
        )
    }

    PlayerActivityCallbacksHost(
        context = context,
        uiController = uiController,
        playback = playback,
        infoCard = infoCard,
        state = PlayerActivityWiringState(
            channelGroups = channelGroups,
            currentGroupIndex = currentGroupIndex,
            catchupRequest = catchupRequest,
            cardRecentItems = cardRecentItems,
            cardQuickActions = cardQuickActions,
            infoOkMode = prefs.infoOkMode,
            isSeekOverlayVisible = isSeekOverlayVisible,
        ),
        callbacks = PlayerActivityWiringCallbacks(
            playGroupAuto = ::playGroupAuto,
            playLastChannel = ::playLastChannel,
            handleCatchupSeek = ::handleCatchupSeek,
            returnFromCatchupToLive = ::returnFromCatchupToLive,
            switchToRecent = ::switchToRecent,
            triggerQuickAction = ::triggerQuickAction,
            swapInAppPip = ::swapInAppPip,
            exitInAppPip = ::exitInAppPip,
            prepareDrawerOpen = ::prepareDrawerOpen,
            afterDrawerClose = ::clearDrawerSourcePreview,
        ),
    )

    // ── 抽屉数据派生（支持浏览非当前播放源时的 0ms 无感展示） ──────────────────
    val drawerSourceId = browsingSource?.id ?: prefs.activeSourceId
    val activeGroupConfig = remember(drawerSourceId, prefs.groupConfigsVersion) {
        val sid = drawerSourceId ?: "default"
        Prefs.getSourceGroupConfig(context, sid)
    }
    val groups = remember(drawerChannelGroups, prefs.favoriteUrls, prefs.showFavoritesGroup, prefs.showAllChannelsGroup, activeGroupConfig) {
        ChannelGrouper.sortedDrawerGroups(
            channelGroups = drawerChannelGroups,
            favoriteUrls = prefs.favoriteUrls,
            showFavorites = prefs.showFavoritesGroup,
            showAll = prefs.showAllChannelsGroup,
            groupConfig = activeGroupConfig,
        )
    }
    val allNumberedChannels = remember(drawerChannelGroups) { ChannelGrouper.numberedDisplayChannels(drawerChannelGroups) }
    val filteredChannels = remember(drawerChannelGroups, selectedGroup, prefs.favoriteUrls, allNumberedChannels) {
        ChannelGrouper.numberedDisplayChannelsForGroup(
            groups = drawerChannelGroups,
            groupName = selectedGroup,
            favoriteUrls = prefs.favoriteUrls,
            precomputedAll = allNumberedChannels,
        ).map { it.channel }
    }
    val channelNumbersMap = remember(drawerChannelGroups) { ChannelGrouper.globalNumberByUrl(drawerChannelGroups) }

    // ── 线路弹窗数据 + 异步测速（仅在弹窗打开时执行） ─────────────────────────
    val qualityDialogGroupIndex = qualityOverlay?.groupIndex ?: playingGroupIndex
    val qualityDialogGroup = channelGroups.getOrNull(qualityDialogGroupIndex)
    var lastQualitySelection by remember(qualityOverlay) { mutableStateOf<LiveSourcePolicy.Line?>(null) }
    val qualityLines = remember(qualityDialogOpen, qualityDialogGroup, streamDefaults) {
        if (qualityDialogOpen) qualityDialogGroup?.variants.orEmpty().map { streamDefaults.resolve(it.channel) }
        else emptyList()
    }
    var latencies by remember(qualityLines) { mutableStateOf<Map<StreamEndpoint, Int?>?>(null) }
    val qualityVariants = remember(qualityDialogGroup, qualityLines, qualityDialogGroupIndex, playingGroupIndex, playingVariantIndex, latencies) {
        val group = qualityDialogGroup ?: return@remember emptyList<SourceVariantUi>()
        qualityLines.mapIndexed { index, line ->
            SourceVariantUi(
                label = group.variants[index].qualityLabel,
                latencyMs = latencies?.get(line) ?: SourceLatencyProber.cachedLatencyMs(line),
                probing = latencies == null,
                selected = qualityDialogGroupIndex == playingGroupIndex && index == playingVariantIndex,
            )
        }
    }
    LaunchedEffect(qualityLines) {
        if (qualityLines.isNotEmpty()) latencies = SourceLatencyProber.probeAll(qualityLines)
    }

    // 首帧后低优先级后台预热其它已启用源（仅落盘 + 内存缓存，不打断播放），让左侧多源切换达到 0ms 瞬开
    LaunchedEffect(visibleSources, firstFrameRendered) {
        if (!firstFrameRendered || visibleSources.size < 2) return@LaunchedEffect
        delay(2_500L)
        for (src in visibleSources) {
            if (src.id == prefs.activeSourceId || src.url.isBlank()) continue
            runCatching {
                SourcePlaylistCache.fetchAndCache(context, src, prefs.globalUserAgent, prefs.globalCustomHeaders)
            }
        }
    }

    fun syncEpgAfterSourceActivation(prevRawEpg: String, effectiveEpg: String) {
        if (!prefs.epgEnabled) {
            epgData = null
            nowProgramByUrl = emptyMap()
            epgLoadFailed = false
            epgVersion++
            return
        }
        val prevEffectiveEpg = BackgroundSourceUpdater.selectEffectiveEpgUrl(prevRawEpg, null)
        val resolvedEpg = BackgroundSourceUpdater.selectEffectiveEpgUrl(effectiveEpg, null)
        prefs.epgSourceConfigured = true
        if (resolvedEpg != prevEffectiveEpg || epgData == null) {
            epgData = null
            nowProgramByUrl = emptyMap()
            epgLoadFailed = false
            epgVersion++
            scope.launch {
                val cachedEpg = withContext(Dispatchers.IO) {
                    EpgRepository.loadCached(context, resolvedEpg)
                }
                if (BackgroundSourceUpdater.isEffectiveEpgMatch(context, resolvedEpg)) {
                    if (cachedEpg != null) {
                        epgData = cachedEpg
                        epgVersion++
                    }
                    if (prefs.epgUpdateOnPlaylistChange || cachedEpg == null) requestManualEpg()
                }
            }
        }
    }

    /** 抽屉左侧无感切换/预览播放源：命中内存/本地缓存时 0ms 直接进入选台，绝不打断当前播放。 */
    fun browseSourceInDrawer(source: PlaylistSource, allowNetwork: Boolean) {
        if (source.url.isBlank()) return
        browsingSourceJob?.cancel()
        browsingSourceJob = null
        if (source.id == prefs.activeSourceId) {
            browsingSource = null
            browsingGroups = null
            browsingHeaderEpg = ""
            browsingSourceLoading = false
            sidebarController.selectGroup(SidebarState.ALL_GROUP, resetFocus = true)
            return
        }
        val memHit = SourcePlaylistCache.getIfFresh(context, source.url)
        if (memHit != null) {
            browsingSource = source
            browsingGroups = memHit.groups
            browsingHeaderEpg = memHit.headerEpgUrl
            browsingSourceLoading = false
            sidebarController.selectGroup(SidebarState.ALL_GROUP, resetFocus = true)
            return
        }
        browsingSource = source
        browsingSourceLoading = true
        browsingSourceJob = scope.launch {
            try {
                val loaded = if (allowNetwork) {
                    SourcePlaylistCache.fetchAndCache(context, source, prefs.globalUserAgent, prefs.globalCustomHeaders)
                } else {
                    SourcePlaylistCache.loadCachedOrParse(context, source.url)
                }
                if (browsingSource?.id != source.id) return@launch
                browsingSourceLoading = false
                if (loaded != null && loaded.groups.isNotEmpty()) {
                    browsingGroups = loaded.groups
                    browsingHeaderEpg = loaded.headerEpgUrl
                    sidebarController.selectGroup(SidebarState.ALL_GROUP, resetFocus = true)
                } else if (allowNetwork) {
                    Toast.makeText(
                        context,
                        AppStrings.tr(prefs.appLanguage, "「${source.name}」未找到有效频道", "No channels found in \"${source.name}\""),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (browsingSource?.id != source.id) return@launch
                browsingSourceLoading = false
                if (allowNetwork) {
                    Log.w("PlayerActivity", "browseSourceInDrawer failed: ${e.message}")
                    Toast.makeText(
                        context,
                        AppStrings.tr(prefs.appLanguage, "加载「${source.name}」失败：${e.message ?: "网络异常"}", "Failed to load \"${source.name}\": ${e.message ?: "Network error"}"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    /** 在抽屉里选中了浏览源中的具体频道：0ms 切换至该源并直接起播所选频道（不重解析、不强跳第 1 台）。 */
    fun selectChannelFromDrawer(channel: Channel) {
        val targetSource = browsingSource
        val targetGroups = browsingGroups
        if (targetSource == null || targetGroups == null || targetSource.id == prefs.activeSourceId) {
            playChannel(channel)
            return
        }
        val targetIdx = targetGroups.indexOfFirst { group ->
            group.variants.any { it.channel.url == channel.url && (channel.id == 0L || it.channel.id == channel.id) }
        }
        if (targetIdx < 0) return
        val prevRawEpg = Prefs.getEpgSource(context)
        val effectiveEpg = targetSource.epgUrl.ifBlank { browsingHeaderEpg }
        browsingSourceJob?.cancel()
        browsingSourceJob = null
        browsingSource = null
        browsingGroups = null
        browsingHeaderEpg = ""
        browsingSourceLoading = false
        exitInAppPip()
        channelGroups = targetGroups
        prefs.activeSourceId = targetSource.id
        playGroupAuto(targetIdx)
        sidebarController.closeDrawer()
        uiController.closeDrawer()
        scope.launch(Dispatchers.IO) {
            val expectedVersion = SourceStore.beginChange(context)
            val committed = SourceStore.activate(context, targetSource.copy(epgUrl = effectiveEpg), null, expectedVersion, null)
            withContext(Dispatchers.Main) {
                prefs.sources = Prefs.getSources(context)
                if (committed) {
                    syncEpgAfterSourceActivation(prevRawEpg, effectiveEpg)
                }
            }
        }
    }

    // ── 多源热切换（用于设置多源管理 & 手机端推源） ────────────────────────────
    fun switchToSource(source: PlaylistSource, closeSettingsAfter: Boolean = false, removeId: String? = null) {
        if (source.url.isBlank()) return
        sourceSwitchJob?.cancel()
        catchupServerSeekJob?.cancel()
        catchupServerSeekJob = null
        pendingCatchupSeekPosMs = null
        val prevEpg = Prefs.getEpgSource(context)
        val memHit = SourcePlaylistCache.getIfFresh(context, source.url)
        if (memHit == null) {
            Toast.makeText(
                context,
                AppStrings.tr(prefs.appLanguage, "正在切换播放源：${source.name}…", "Switching source: ${source.name}…"),
                Toast.LENGTH_SHORT,
            ).show()
        }

        sourceSwitchJob = scope.launch {
            try {
                val expectedVersion = SourceStore.beginChange(context)
                val cachedEntry = memHit ?: SourcePlaylistCache.loadCachedOrParse(context, source.url)
                val fromNetwork = cachedEntry == null
                val (parsedGroups, detectedEpg, networkContent) = if (cachedEntry != null) {
                    Triple(cachedEntry.groups, cachedEntry.headerEpgUrl, null as String?)
                } else {
                    if (PlaylistSources.isLocalSourceUrl(source.url)) throw java.io.IOException("Local playlist not found")
                    val fetched = PlaylistDownload.fetch(source.url, source.userAgent, prefs.globalUserAgent, prefs.globalCustomHeaders)
                    val (g, epg) = withContext(Dispatchers.Default) {
                        val playlist = M3uParser.parsePlaylist(fetched, source.url)
                        ChannelGrouper.group(playlist.channels) to playlist.headerEpgUrl.orEmpty()
                    }
                    Triple(g, epg, fetched)
                }
                if (parsedGroups.isEmpty()) {
                    Toast.makeText(
                        context,
                        AppStrings.tr(prefs.appLanguage, "「${source.name}」未找到有效频道", "No channels found in \"${source.name}\""),
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@launch
                }

                val effectiveEpg = source.epgUrl.ifBlank { detectedEpg }

                val committed = withContext(Dispatchers.IO) {
                    SourceStore.activate(context, source.copy(epgUrl = effectiveEpg),
                        networkContent.takeIf { fromNetwork }, expectedVersion, removeId)
                }
                if (!committed) throw java.io.IOException("Unable to commit switched playlist")
                SourcePlaylistCache.put(context, source.url, parsedGroups, detectedEpg)
                prefs.sources = Prefs.getSources(context)
                prefs.activeSourceId = source.id
                browsingSource = null
                browsingGroups = null
                browsingHeaderEpg = ""
                browsingSourceLoading = false
                exitInAppPip()
                channelGroups = parsedGroups
                currentGroupIndex = 0
                val firstGroup = parsedGroups.first()
                currentVariantIndex = resumeVariant(firstGroup)
                sidebarController.selectGroup(SidebarState.ALL_GROUP, resetFocus = true)
                val firstChannel = firstGroup.variants[currentVariantIndex].channel
                catchupRequest = null
                variantRaceJob?.cancel()
                variantRaceJob = null
                playbackIntent.beginSelection()
                val activePlayer = ensureHardwarePlayerForNewZap(firstChannel)
                if (activePlayer != null) {
                    prepareRequest(activePlayer, MediaPlaybackRequest(firstChannel))
                }
                Prefs.setLastChannel(context, firstChannel.url, firstChannel.title)
                if (closeSettingsAfter) uiController.closeSettings()
                Toast.makeText(
                    context,
                    AppStrings.tr(prefs.appLanguage, "已切换至「${source.name}」（${parsedGroups.size} 台）", "Switched to \"${source.name}\" (${parsedGroups.size} channels)"),
                    Toast.LENGTH_SHORT,
                ).show()

                syncEpgAfterSourceActivation(prevEpg, effectiveEpg)
                // 若切回的是较旧的本地缓存远端源，播放不阻塞且后台静默刷新一次保鲜
                if (!fromNetwork && !PlaylistSources.isLocalSourceUrl(source.url)) {
                    val cacheFile = java.io.File(context.filesDir, PlaylistCache.fileNameForSource(source.url))
                    val ageMs = System.currentTimeMillis() - cacheFile.lastModified()
                    if (ageMs > 10 * 60_000L) {
                        scope.launch(Dispatchers.IO) {
                            BackgroundSourceUpdater.refreshSingleSource(context, source.copy(epgUrl = effectiveEpg))
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PlayerActivity", "switchToSource failed: ${e.message}")
                Toast.makeText(
                    context,
                    AppStrings.tr(prefs.appLanguage, "切换「${source.name}」失败：${e.message ?: "网络异常"}", "Failed to switch \"${source.name}\": ${e.message ?: "Network error"}"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    // ── 原生 RecyclerView 选台抽屉绑定（仅数据变化或开合时同步，翻台 0 重组） ────
    val selectedDrawerChannel = if (currentLive.retainedOutsideList || browsingSource != null && browsingSource?.id != prefs.activeSourceId) null
        else channelGroups.getOrNull(currentGroupIndex)?.defaultChannel
    val selectedDrawerChannelUrl = selectedDrawerChannel?.url
    val selectedDrawerChannelKey = selectedDrawerChannel?.let { ChannelGrouper.channelIdentityKey(it) }

    fun playProgramFromDrawer(request: CatchupPlayRequest) {
        catchupRetryCount = 0
        catchupServerSeekJob?.cancel()
        catchupServerSeekJob = null
        pendingCatchupSeekPosMs = null
        val targetSource = browsingSource
        val targetGroups = browsingGroups
        val channelsForCatchup = if (targetSource != null && targetGroups != null && targetSource.id != prefs.activeSourceId) {
            val prevRawEpg = Prefs.getEpgSource(context)
            val effectiveEpg = targetSource.epgUrl.ifBlank { browsingHeaderEpg }
            browsingSourceJob?.cancel()
            browsingSourceJob = null
            browsingSource = null
            browsingGroups = null
            browsingHeaderEpg = ""
            browsingSourceLoading = false
            exitInAppPip()
            channelGroups = targetGroups
            prefs.activeSourceId = targetSource.id
            scope.launch(Dispatchers.IO) {
                val expectedVersion = SourceStore.beginChange(context)
                val committed = SourceStore.activate(context, targetSource.copy(epgUrl = effectiveEpg), null, expectedVersion, null)
                withContext(Dispatchers.Main) {
                    prefs.sources = Prefs.getSources(context)
                    if (committed) {
                        syncEpgAfterSourceActivation(prevRawEpg, effectiveEpg)
                    }
                }
            }
            ChannelGrouper.allChannels(targetGroups)
        } else {
            allChannels
        }
        val bound = PlaybackIntent.catchup(channelsForCatchup, request, playbackIntent.request)
        if (bound != null) {
            playbackIntent.beginSelection()
            catchupRequest = request
            startPlayback(bound, true)
            sidebarController.closeDrawer()
            uiController.closeDrawer()
        }
    }

    PlayerDrawerBindingHost(
        context = context,
        nativeDrawer = nativeDrawer,
        sidebarController = sidebarController,
        uiController = uiController,
        prefs = prefs,
        drawerGroups = drawerChannelGroups,
        snapshot = NativeChannelDrawerView.Snapshot(
            sources = visibleSources,
            activeSourceId = prefs.activeSourceId,
            browsingSourceId = drawerSourceId,
            sourceLoading = browsingSourceLoading,
            groups = groups,
            selectedGroup = selectedGroup,
            channels = filteredChannels,
            channelNumbers = channelNumbersMap,
            selectedChannelUrl = selectedDrawerChannelUrl,
            selectedChannelKey = selectedDrawerChannelKey,
            nowProgramByChannelUrl = nowProgramByUrl,
            epgData = epgData,
            epgVersion = epgVersion,
            epgOffsetMinutes = prefs.epgOffsetMinutes,
            epgProgramProvider = epgProgramProvider,
            epgSourceConfigured = prefs.epgSourceConfigured,
            epgLoadFailed = epgLoadFailed,
            initialFocusUrl = sidebarController.lastFocusedUrlFor(selectedGroup),
            uiScale = prefs.uiScale,
            uiTransparencyPct = prefs.uiTransparencyPct,
            lang = prefs.appLanguage,
            favoriteUrls = prefs.favoriteUrls,
            epgEnabled = prefs.epgEnabled,
            drawerEpgMode = prefs.drawerEpgMode,
        ),
        drawerOpen = drawerOpen,
        callbacks = PlayerDrawerCallbacks(
            onBrowseSource = ::browseSourceInDrawer,
            onSelectChannel = ::selectChannelFromDrawer,
            onPlayProgram = ::playProgramFromDrawer,
            onAfterClose = ::clearDrawerSourcePreview,
        ),
    )

    // ── UI 渲染层 ────────────────────────────────────────────────────────────
    PlayerLayers {
        val digitOsd by uiController.digitOsd.collectAsState()
        if (prefs.showClockInPlayer && !playback.isInPipMode && !digitOsd.visible && !(inAppPipActive && drawerOpen)) {
            PlayerClockOverlay(
                textScale = prefs.uiScale.textScale,
                modifier = Modifier
                    .align(if (inAppPipActive) Alignment.TopStart else Alignment.TopEnd)
                    .padding(
                        top = 18.dp,
                        start = if (inAppPipActive) 26.dp else 0.dp,
                        end = if (inAppPipActive) 0.dp else 26.dp,
                    ),
            )
        }

        if (prefs.perfHudEnabled && !playback.isInPipMode && !drawerOpen && !searchDialogOpen) {
            PlayerPerfHudOverlay(
                player = player,
                lang = prefs.appLanguage,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 18.dp, start = 24.dp),
            )
        }

        ChannelSwitchOverlay(
            controller = channelSwitch,
            modifier = Modifier
                .align(if (infoCardOverlay != null || inAppPipActive) Alignment.TopEnd else Alignment.BottomEnd)
                .padding(
                    top = if (inAppPipActive) 202.dp else 24.dp,
                    end = 26.dp,
                    bottom = 24.dp,
                ),
        )

        val audioSummaryText = remember(audioTracks, audioOverrideGroup, audioOverrideTrack, prefs.appLanguage) {
            AudioTrackUi.summary(audioTracks, audioOverrideGroup, audioOverrideTrack, prefs.appLanguage)
        }

        fun handleWebStateSynced() {
            val snap = PlayerPrefsSync.read(context)
            applyPrefsSnapshot(
                snap = snap,
                includeSourcesAndFavorites = true,
                streamWillFlush = false,
                forceBindingsNotify = true,
            )
            prefs.notifySettings(AppStrings.tr(snap.appLanguage, "已同步手机端配置", "Synced WebUI settings"))
        }

        fun handleWebPushSource(live: String, epg: String) {
            prefs.sources = Prefs.getSources(context)
            prefs.activeSourceId = Prefs.getActiveSourceId(context)
            val existingIds = prefs.sources.map { it.id }.toSet()
            val pushed = prefs.sources.firstOrNull { it.url == live }
                ?: prefs.sources.firstOrNull { it.id == prefs.activeSourceId }
                ?: PlaylistSource(
                    id = PlaylistSources.newId(live, existingIds),
                    name = PlaylistSources.defaultNameForUrl(live),
                    url = live,
                    epgUrl = epg,
                )
            if (pushed.url.isNotBlank()) {
                switchToSource(pushed, closeSettingsAfter = false)
            } else {
                AutoUpdateScheduler.refreshNow(context, playlist = true, epg = epg.isNotBlank())
            }
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "已接收手机推送播放源", "Received WebUI playlist"))
        }

        fun handleWebPlayChannel(targetUrl: String) {
            val targetGroupIdx = ChannelGrouper.findGroupIndexByUrl(channelGroups, targetUrl)
            if (targetGroupIdx != null) {
                playGroupAuto(targetGroupIdx)
                uiController.closeAll()
            }
        }

        // ── 进程级后台 WebUI 常驻绑定（REQ-U-04：进出设置不中断，手机随时遥控/电脑随时 /api/diag 调试） ──
        val activeSourceName = prefs.sources.firstOrNull { it.id == prefs.activeSourceId }?.name.orEmpty()
        val activeChannelTitle = playingGroup?.displayTitle ?: currentChannel?.title.orEmpty()
        val activeProgramTitle = catchupRequest?.programTitle
            ?: currentChannel?.let { nowProgramByUrl[it.url]?.title }.orEmpty()
        PlayerLanHost(
            context = context,
            lifecycleOwner = lifecycleOwner,
            lanWebOwner = lanWebOwner,
            statusSnapshot = LanWebServerManager.PlaybackStatusSnapshot(
                channelTitle = activeChannelTitle,
                channelNumber = currentLive.number,
                sourceName = activeSourceName,
                isPlaying = player?.playWhenReady == true && player?.playerError == null,
                isCatchup = catchupRequest != null,
                isTimeshift = catchupRequest?.isTimeshift == true,
                programTitle = activeProgramTitle,
                resolution = PlaybackDiagCenter.resolution.takeIf { it != "-" }.orEmpty(),
                fps = if (PlaybackDiagCenter.videoFps > 1f) "${Math.round(PlaybackDiagCenter.videoFps)}fps" else "",
                decoder = PlaybackDiagCenter.decoderName.takeIf { it != "-" }.orEmpty(),
            ),
            uiController = uiController,
            sidebarController = sidebarController,
            callbacks = PlayerLanCallbacks(
                onPushSource = ::handleWebPushSource,
                onStateSynced = ::handleWebStateSynced,
                onPlayChannelUrl = ::handleWebPlayChannel,
                onSwitchSource = { src -> switchToSource(src, closeSettingsAfter = false) },
                onChannelStep = { delta ->
                    val gs = channelGroups
                    if (gs.size < 2) false else {
                        uiController.closeAll()
                        playGroupAuto((playingGroupIndex + delta + gs.size) % gs.size)
                        true
                    }
                },
                onTogglePlayPause = {
                    val p = player
                    if (p == null) false else {
                        p.playWhenReady = !p.playWhenReady
                        true
                    }
                },
                onBackToLive = { catchupRequest?.let { returnFromCatchupToLive(it) } ?: false },
                onSeek = ::handleCatchupSeek,
                onPrepareDrawerOpen = ::prepareDrawerOpen,
                onAfterDrawerClose = ::clearDrawerSourcePreview,
            ),
        )

        if (audioOnlyMode && !playback.isInPipMode) {
            PlayerAudioOnlyOverlay(
                channelTitle = activeChannelTitle,
                appLanguage = prefs.appLanguage,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        PlayerSettingsHost(
            context = context,
            scope = scope,
            prefs = prefs,
            uiController = uiController,
            remoteCbs = remoteCbs,
            runtime = PlayerSettingsRuntime(
                settingsOverlay = settingsOverlay,
                captureRequest = captureRequest,
                playingGroupIndex = playingGroupIndex,
                playingGroup = playingGroup,
                currentChannel = currentChannel,
                channelGroups = channelGroups,
                filteredChannels = filteredChannels,
                activeGroupConfig = activeGroupConfig,
                recentCount = recentEntries.size,
                audioSummaryText = audioSummaryText,
                audioTracks = audioTracks,
                player = player,
                hasCatchup = catchupRequest != null,
                playerUsesSoftVideo = playerUsesSoftVideo,
                hasRebuildTarget = rebuildState[0] != null,
                audioProcessor = audioProcessor,
            ),
            callbacks = PlayerSettingsHostCallbacks(
                resolveChannelDecoderKey = ::resolveChannelDecoderKey,
                selectedLiveNow = ::selectedLiveNow,
                switchToSource = ::switchToSource,
                requestManualEpg = requestManualEpg,
                rebuildPlayer = ::rebuildPlayer,
                clearPcmFallback = { pcmFallback = false },
                resetAudioOnlyAndApply = {
                    audioOnlyMode = false
                    applyAudioOnlyTrackSelection(player, false)
                },
                handleWebStateSynced = ::handleWebStateSynced,
                handleWebPushSource = ::handleWebPushSource,
                handleWebPlayChannel = ::handleWebPlayChannel,
                getUpdateJob = { updateJob },
                setUpdateJob = { updateJob = it },
            ),
        )

        PlayerModalDialogsHost(
            state = PlayerModalDialogsState(
                isInPipMode = playback.isInPipMode,
                appLanguage = prefs.appLanguage,
                uiScale = prefs.uiScale,
                uiTransparencyPct = prefs.uiTransparencyPct,
                audioDialogOpen = audioDialogOpen,
                audioTracks = audioTracks,
                audioOverrideGroup = audioOverrideGroup,
                audioOverrideTrack = audioOverrideTrack,
                subtitleDialogOpen = subtitleDialogOpen,
                subtitleTracks = subtitleTracks,
                subtitleDisabled = subtitleDisabled,
                subtitleOverrideGroup = subtitleOverrideGroup,
                subtitleOverrideTrack = subtitleOverrideTrack,
                searchDialogOpen = searchDialogOpen,
                channelGroups = channelGroups,
                currentGroupIndex = currentGroupIndex,
                recentChannelsOpen = recentChannelsOpen,
                recentResolved = recentResolved,
                qualityDialogOpen = qualityDialogOpen,
                qualityChannelTitle = qualityDialogGroup?.displayTitle.orEmpty(),
                qualityVariants = qualityVariants,
            ),
            actions = PlayerModalDialogsActions(
                onSelectAudio = { item ->
                    applyAudioOverride(item.groupIndex, item.trackIndex)
                    uiController.closeAudioDialog()
                    uiController.showInfoCard(focused = false, manual = true)
                },
                onCloseAudio = { uiController.closeAudioDialog() },
                onSelectSubtitle = { item ->
                    applySubtitleOverride(item)
                    uiController.closeSubtitleDialog()
                    uiController.showInfoCard(focused = false, manual = true)
                },
                onCloseSubtitle = { uiController.closeSubtitleDialog() },
                onSelectSearchResult = { result ->
                    uiController.closeSearchDialog()
                    playGroupAuto(result.groupIndex)
                },
                onCloseSearch = { uiController.closeSearchDialog() },
                onSelectRecent = { index ->
                    recentResolved.getOrNull(index)?.let { item ->
                        if (switchToRecent(item)) uiController.closeRecentDialog()
                    }
                },
                onClearRecent = {
                    recentWriteJob?.cancel()
                    recentWriteJob = null
                    recentEntries = recentCache.clearAll(channelGroups.getOrNull(currentGroupIndex)?.key)
                    Log.i("IQTV-RECENT", RecentDialogTags.clearedLog(recentEntries.size))
                    Toast.makeText(context, AppStrings.tr(prefs.appLanguage, "已清空最近观看", "Cleared recent history"), Toast.LENGTH_SHORT).show()
                },
                onCloseRecent = { uiController.closeRecentDialog() },
                onSelectQuality = { variantIndex ->
                    qualityDialogGroup?.variants?.getOrNull(variantIndex)?.let { variant ->
                        val line = LiveSourcePolicy.line(variant.channel)
                        val active = playbackIntent.active
                        val sameLine = catchupRequest == null && qualityDialogGroupIndex == currentGroupIndex &&
                            active != null && playbackIntent.isCurrent(active) &&
                            player?.playbackState != Player.STATE_ENDED && player?.currentMediaItem?.mediaId == active.mediaId &&
                            LiveSourcePolicy.line(active.request.channel) == line
                        if (sameLine || lastQualitySelection == line) {
                            sidebarController.closeDrawer()
                            uiController.closeQualityDialog()
                        } else {
                            lastQualitySelection = line
                            playGroupVariant(qualityDialogGroupIndex, variantIndex)
                        }
                    }
                },
                onCloseQuality = { uiController.closeQualityDialog() },
            ),
        )

        // 底部信息卡
        PlayerBannerLayer(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            PlayerInfoBannerHost(
                state = PlayerInfoBannerState(
                    isInPipMode = playback.isInPipMode,
                    infoCardState = infoCardState,
                    infoCardManual = infoCardOverlay?.manual == true,
                    isSeekOverlayVisible = isSeekOverlayVisible,
                    catchupRequest = catchupRequest,
                    catchupPositionMs = catchupPositionMs,
                    allChannels = allChannels,
                    currentChannel = currentChannel,
                    channelGroups = channelGroups,
                    playingGroupIndex = playingGroupIndex,
                    playingGroup = playingGroup,
                    currentLiveNumber = currentLive.number,
                    retainedOutsideList = currentLive.retainedOutsideList,
                    nowProgramByUrl = nowProgramByUrl,
                    videoFormat = videoFormat,
                    inferredFrameRate = inferredFrameRate,
                    audioSummaryText = audioSummaryText,
                    audioTracks = audioTracks,
                    audioOverrideGroup = audioOverrideGroup,
                    audioOverrideTrack = audioOverrideTrack,
                    nowMillis = nowMillis,
                    cardRecentItems = cardRecentItems,
                    cardQuickActions = cardQuickActions,
                    infoCardFocusIndex = infoCardFocusIndex,
                    appLanguage = prefs.appLanguage,
                    uiScale = prefs.uiScale,
                    uiTransparencyPct = prefs.uiTransparencyPct,
                    showExactResolution = prefs.showExactResolution,
                    showEpgInfo = EpgDisplayPolicy.shouldShowBannerEpg(prefs.epgEnabled, catchupRequest != null),
                ),
                actions = PlayerInfoBannerActions(
                    onMoveFocus = { delta ->
                        uiController.moveInfoCardFocus(delta, cardRecentItems.size + cardQuickActions.size)
                    },
                    onSwitchRecent = { index ->
                        InfoCardPolicy.resolveRecentTarget(cardRecentItems, index)?.let { item ->
                            uiController.noteInfoCardInteraction()
                            if (switchToRecent(item)) uiController.focusInfoCard(0)
                        }
                    },
                    onTriggerQuickAction = ::triggerQuickAction,
                    onExitFocus = { uiController.unfocusInfoCard() },
                ),
            )
        }
    }
}

@Composable
private fun PlayerLayers(content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), content = content)
}

@Composable
private fun PlayerBannerLayer(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier) { content() }
}

private fun clearAudioOverride(player: Player) {
    val params = player.trackSelectionParameters
    if (params.overrides.isEmpty() && !params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return
    player.trackSelectionParameters = params.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .build()
}

private const val ZAP_TAG = "IQTV-ZAP"
