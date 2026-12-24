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
    private lateinit var nativeDrawer: NativeChannelDrawerView

    private var isCatchupPlayback: Boolean = false
    private var lastBackPressTime: Long = 0L
    private var lastBackPressTimeCatchup: Long = 0L
    private var lastBackPressTimePip: Long = 0L

    private var digitsMode: RemoteHabits.Digits = RemoteHabits.DEFAULT.digits
    private var remoteBindings by mutableStateOf(RemoteBindings.DEFAULT)

    private var numberJob: Job? = null
    private var numberConfirmJob: Job? = null

    // 真·长短按分离状态机（仅当按键绑定了长按动作时延迟短按至 ACTION_UP，未绑长按则 ACTION_DOWN 0ms 响应）
    private var pendingLongPressKeyCode: Int? = null
    private var longPressFiredForKey: Int? = null
    private var longPressJob: Job? = null

    override fun onResume() {
        super.onResume()
        AppStrings.set(Prefs.getAppLanguage(this))
        uiTransparencyPctState = Prefs.getUiTransparencyPct(this)
        digitsMode = Prefs.getRemoteSettings(this).digits
        remoteBindings = Prefs.getRemoteBindings(this)
    }

    override fun onStop() {
        cancelNumberTimers()
        cancelLongPress()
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
        digitsMode = Prefs.getRemoteSettings(this).digits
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
                        ),
                        infoCard = InfoCardCallbacks(
                            setOpenInfoCardFromOkController = { onOpenInfoCardFromOk = it },
                            setInfoCardFocusedActionController = { onInfoCardFocusedAction = it },
                        ),
                        remoteCbs = RemoteCallbacks(
                            onRemoteSettingsChanged = { settings -> digitsMode = settings.digits },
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
        sidebarController.openDrawer()
        uiController.openDrawer()
    }

    private fun closeDrawerSynced() {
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
            RemoteAction.CHANNEL_UP -> onChannelStep?.invoke(-1) == true
            RemoteAction.CHANNEL_DOWN -> onChannelStep?.invoke(1) == true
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
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (event.action != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event)
        }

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

    LaunchedEffect(drawerOpen) {
        if (!drawerOpen) {
            browsingSourceJob?.cancel()
            browsingSourceJob = null
            if (browsingSource != null || browsingGroups != null || browsingSourceLoading) {
                browsingSource = null
                browsingGroups = null
                browsingHeaderEpg = ""
                browsingSourceLoading = false
            }
        }
    }

    LaunchedEffect(drawerChannelGroups) { sidebarController.setChannelGroups(drawerChannelGroups) }
    LaunchedEffect(currentGroupIndex, currentVariantIndex, browsingGroups) {
        if (browsingGroups == null) {
            sidebarController.setSelection(currentGroupIndex, currentVariantIndex)
        }
    }

    var epgData by remember { mutableStateOf<EpgData?>(null) }
    var epgVersion by remember { mutableIntStateOf(0) }
    var epgSourceConfigured by remember { mutableStateOf(Prefs.getEpgSource(context).isNotBlank()) }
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
    val needsFpsPoll = infoCardOverlay != null
    LaunchedEffect(player, needsFpsPoll, currentGroupIndex, currentVariantIndex) {
        if (!needsFpsPoll) return@LaunchedEffect
        while (true) {
            inferredFrameRate = StreamPlayback.inferredFrameRate(player)
            delay(400L)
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

    var logoPrefetchEnabled by remember { mutableStateOf(Prefs.isLogoPrefetchEnabled(context)) }
    var logoLoadEnabled by remember { mutableStateOf(Prefs.isLogoLoadEnabled(context)) }
    LaunchedEffect(Unit) { LogoLoader.setLogoLoadEnabledRuntime(logoLoadEnabled) }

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
    var sleepTimerMinutes by remember { mutableIntStateOf(0) }
    var sleepTimerEndMs by remember { mutableLongStateOf(0L) }
    var sleepTimerRemainingMs by remember { mutableLongStateOf(0L) }

    var videoAspectMode by remember { mutableStateOf(Prefs.getVideoAspectMode(context)) }
    var channelAspectVersion by remember { mutableIntStateOf(0) }
    var perfHudEnabled by remember { mutableStateOf(Prefs.isPerfHudEnabled(context)) }
    var webuiBackgroundEnabled by remember { mutableStateOf(Prefs.isWebUiBackgroundEnabled(context)) }
    val refreshingSourceIds = remember { HashSet<String>() }
    val lanWebOwner = remember { Any() }
    LaunchedEffect(channelGroups) { playback.onChannelGroupsChanged(channelGroups) }

    var autoUpdatePlaylist by remember { mutableStateOf(Prefs.getAutoUpdatePlaylist(context)) }
    var autoUpdateEpg by remember { mutableStateOf(Prefs.getAutoUpdateEpg(context)) }
    var autoUpdateTick by remember { mutableIntStateOf(0) }
    var autoCheckUpdate by remember { mutableStateOf(Prefs.isAutoCheckUpdateEnabled(context)) }
    var remoteHabits by remember { mutableStateOf(Prefs.getRemoteSettings(context)) }
    var playbackBufferMin by remember { mutableStateOf(Prefs.getPlaybackBufferMin(context)) }
    var zapPreconnectEnabled by remember { mutableStateOf(Prefs.getZapPreconnectEnabled(context)) }
    var multicastPrewarmEnabled by remember { mutableStateOf(Prefs.getMulticastPrewarmEnabled(context)) }
    var jingcaiExperiment by remember { mutableStateOf(JingcaiExperiment.parse(Prefs.getJingcaiExperiment(context))) }
    var infoOkMode by remember { mutableStateOf(Prefs.getInfoOkMode(context)) }
    var appLanguage by remember { mutableStateOf(Prefs.getAppLanguage(context)) }
    LaunchedEffect(Unit) { AppStrings.set(appLanguage) }
    var uiScale by remember { mutableStateOf(Prefs.getUiScale(context)) }
    var favoriteUrls by remember { mutableStateOf(Prefs.getFavoriteUrls(context)) }
    var groupConfigsVersion by remember { mutableIntStateOf(0) }
    var uiTransparencyPct by remember { mutableIntStateOf(Prefs.getUiTransparencyPct(context)) }
    var infoPanelTimeoutSec by remember { mutableIntStateOf(Prefs.getInfoPanelTimeoutSec(context)) }
    var showInfoOnZap by remember { mutableStateOf(Prefs.isShowInfoOnZap(context)) }
    var showClockInPlayer by remember { mutableStateOf(Prefs.isShowClockInPlayer(context)) }
    var showExactResolution by remember { mutableStateOf(Prefs.isShowExactResolution(context)) }
    var showFavoritesGroup by remember { mutableStateOf(Prefs.isShowFavoritesGroup(context)) }
    var showAllChannelsGroup by remember { mutableStateOf(Prefs.isShowAllChannelsGroup(context)) }
    var sources by remember { mutableStateOf(Prefs.getSources(context)) }
    var activeSourceId by remember { mutableStateOf(Prefs.getActiveSourceId(context)) }
    var globalUserAgent by remember { mutableStateOf(Prefs.getGlobalUserAgent(context)) }
    var globalCustomHeaders by remember { mutableStateOf(Prefs.getGlobalCustomHeaders(context)) }
    var autoStartOnBoot by remember { mutableStateOf(Prefs.isAutoStartOnBoot(context)) }
    var resumeLastChannel by remember { mutableStateOf(Prefs.isResumeLastChannel(context)) }
    var homePipEnabled by remember { mutableStateOf(Prefs.isHomePipEnabled(context)) }
    var doubleBackExitEnabled by remember { mutableStateOf(Prefs.isDoubleBackExitEnabled(context)) }
    var epgRetentionDays by remember { mutableIntStateOf(Prefs.getEpgRetentionDays(context)) }
    var epgUpdateOnPlaylistChange by remember { mutableStateOf(Prefs.isEpgUpdateOnPlaylistChange(context)) }
    var videoDecoderMode by remember { mutableStateOf(Prefs.getVideoDecoderMode(context)) }
    var rebuildOn4kZap by remember { mutableStateOf(Prefs.isRebuildOn4kZap(context)) }
    var defaultSubtitlesEnabled by remember { mutableStateOf(Prefs.isDefaultSubtitlesEnabled(context)) }
    var subtitlePreferredLang by remember { mutableStateOf(Prefs.getSubtitlePreferredLang(context)) }
    var ipStackPreference by remember { mutableStateOf(Prefs.getIpStackPreference(context)) }
    var dnsMode by remember { mutableStateOf(Prefs.getDnsMode(context)) }
    var epgOffsetMinutes by remember { mutableIntStateOf(Prefs.getEpgOffsetMinutes(context)) }
    var autoFrameRateEnabled by remember { mutableStateOf(Prefs.isAutoFrameRateEnabled(context)) }
    var audioOutputRoute by remember { mutableStateOf(AudioOutputRoute.detect(context)) }
    var audioPassthroughMode by remember { mutableStateOf(Prefs.getAudioPassthroughMode(context)) }
    var audioDecoderMode by remember { mutableStateOf(Prefs.getAudioDecoderMode(context)) }
    var audioBoostPct by remember { mutableIntStateOf(Prefs.getAudioBoostPct(context)) }
    var audioDelayMs by remember { mutableIntStateOf(Prefs.getAudioDelayMs(context, audioOutputRoute)) }
    var audioOnlyMode by remember { mutableStateOf(false) }
    var channelDecoderVersion by remember { mutableIntStateOf(0) }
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
        val route = AudioOutputRoute.detect(context)
        audioOutputRoute = route
        val delay = Prefs.getAudioDelayMs(context, route)
        val boost = Prefs.getAudioBoostPct(context)
        val passthrough = Prefs.getAudioPassthroughMode(context)
        val audioDec = Prefs.getAudioDecoderMode(context)
        audioDelayMs = delay
        audioBoostPct = boost
        audioPassthroughMode = passthrough
        audioDecoderMode = audioDec
        audioProcessor.updateConfig(delay, boost, streamWillFlush = streamWillFlush)
        PlaybackDiagCenter.updateAudio(route, delay, boost, passthrough, audioDec)
    }

    fun applyAudioOnlyTrackSelection(p: ExoPlayer?, enabled: Boolean) {
        p ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, enabled)
            .build()
    }
    val streamDefaults = remember(globalUserAgent, globalCustomHeaders, sources, activeSourceId) {
        val ua = sources.firstOrNull { it.id == activeSourceId }?.userAgent?.takeIf { it.isNotBlank() }
        StreamDefaults(ua ?: globalUserAgent, PlaylistSources.parseCustomHeaders(globalCustomHeaders))
    }
    val visibleSources = remember(sources) { PlaylistSources.visibleSources(sources) }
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
    var inlineUpdateState by remember { mutableStateOf<InlineUpdateState>(InlineUpdateState.Idle) }
    var settingsNotice by remember { mutableStateOf<String?>(null) }
    var settingsNoticeSeq by remember { mutableIntStateOf(0) }
    fun notifySettings(text: String) {
        settingsNotice = text
        settingsNoticeSeq++
    }
    var heavyWorkEnabled by remember { mutableStateOf(false) }
    var logoCacheTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        delay(2500L)
        heavyWorkEnabled = true
    }

    LaunchedEffect(sleepTimerEndMs) {
        if (sleepTimerEndMs <= 0L) {
            sleepTimerRemainingMs = 0L
            return@LaunchedEffect
        }
        var warnedOneMinute = false
        while (true) {
            val left = sleepTimerEndMs - SystemClock.elapsedRealtime()
            if (left <= 0L) {
                sleepTimerRemainingMs = 0L
                sleepTimerMinutes = 0
                sleepTimerEndMs = 0L
                Toast.makeText(
                    context,
                    AppStrings.tr(appLanguage, "定时休眠时间到，正在退出", "Sleep timer ended"),
                    Toast.LENGTH_SHORT,
                ).show()
                (context as? Activity)?.finish()
                break
            }
            sleepTimerRemainingMs = left
            if (!warnedOneMinute && left <= 60_000L && left > 45_000L) {
                warnedOneMinute = true
                Toast.makeText(
                    context,
                    AppStrings.tr(appLanguage, "将在 1 分钟后定时休眠关闭", "Sleep timer: 1 min remaining"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            delay(minOf(15_000L, left))
        }
    }

    LaunchedEffect(heavyWorkEnabled) {
        if (heavyWorkEnabled && autoCheckUpdate && inlineUpdateState is InlineUpdateState.Idle) {
            val info = runCatching { UpdateChecker.checkUpdateAndGetInfo(context) }.getOrNull()
            if (info?.hasUpdate == true && inlineUpdateState is InlineUpdateState.Idle) {
                inlineUpdateState = InlineUpdateState.Available(info)
            }
        }
    }

    LaunchedEffect(settingsNoticeSeq) {
        if (settingsNotice != null) {
            delay(3000L)
            settingsNotice = null
        }
    }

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

    LaunchedEffect(catchupRequest, player) {
        val p = player
        if (catchupRequest == null || p == null) {
            catchupPositionMs = 0L
            pendingCatchupSeekPosMs = null
            return@LaunchedEffect
        }
        while (true) {
            val req = catchupRequest ?: break
            val effectiveEnd = if (req.isTimeshift) maxOf(req.endMillis, System.currentTimeMillis()) else req.endMillis
            val total = (effectiveEnd - req.startMillis).coerceAtLeast(1L)
            val pending = pendingCatchupSeekPosMs
            if (pending == null) {
                val baseOffset = (req.streamStartMillis - req.startMillis).coerceAtLeast(0L)
                catchupPositionMs = (baseOffset + p.currentPosition.coerceAtLeast(0L)).coerceIn(0L, total)
            }
            delay(500L)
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

    var pcmFallback by remember { mutableStateOf(false) }
    fun initializePlayer(softVideoOverride: Boolean = false, prepareNow: Boolean = true) {
        if (player != null) return
        val configuredBufferMin = Prefs.getPlaybackBufferMin(context)
        val loadControl = DefaultLoadControl.Builder()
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
            audioPassthroughMode = if (pcmFallback) AudioPassthroughMode.OFF else audioPassthroughMode,
            audioDecoderMode = audioDecoderMode,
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
        val rebuild4k = rebuildOn4kZap &&
            (isLikely4kChannel(targetChannel) || player?.videoFormat?.let { it.width >= 2560 || it.height >= 1440 } == true)
        val bufferChanged = playerBufferMinMs != playbackBufferMin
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
                    appLanguage = Prefs.getAppLanguage(context)
                    AppStrings.set(appLanguage)
                    sources = Prefs.getSources(context)
                    activeSourceId = Prefs.getActiveSourceId(context)
                    globalUserAgent = Prefs.getGlobalUserAgent(context)
                    globalCustomHeaders = Prefs.getGlobalCustomHeaders(context)
                    uiScale = Prefs.getUiScale(context)
                    uiTransparencyPct = Prefs.getUiTransparencyPct(context)
                    infoPanelTimeoutSec = Prefs.getInfoPanelTimeoutSec(context)
                    showInfoOnZap = Prefs.isShowInfoOnZap(context)
                    showClockInPlayer = Prefs.isShowClockInPlayer(context)
                    showExactResolution = Prefs.isShowExactResolution(context)
                    showFavoritesGroup = Prefs.isShowFavoritesGroup(context)
                    showAllChannelsGroup = Prefs.isShowAllChannelsGroup(context)
                    infoOkMode = Prefs.getInfoOkMode(context)
                    playbackBufferMin = Prefs.getPlaybackBufferMin(context)
                    autoUpdatePlaylist = Prefs.getAutoUpdatePlaylist(context)
                    autoUpdateEpg = Prefs.getAutoUpdateEpg(context)
                    autoCheckUpdate = Prefs.isAutoCheckUpdateEnabled(context)
                    logoPrefetchEnabled = Prefs.isLogoPrefetchEnabled(context)
                    logoLoadEnabled = Prefs.isLogoLoadEnabled(context)
                    LogoLoader.setLogoLoadEnabledRuntime(logoLoadEnabled)
                    ipStackPreference = Prefs.getIpStackPreference(context)
                    dnsMode = Prefs.getDnsMode(context)
                    epgOffsetMinutes = Prefs.getEpgOffsetMinutes(context)
                    autoFrameRateEnabled = Prefs.isAutoFrameRateEnabled(context)
                    syncAudioProcessorConfig()
                    autoStartOnBoot = Prefs.isAutoStartOnBoot(context)
                    resumeLastChannel = Prefs.isResumeLastChannel(context)
                    homePipEnabled = Prefs.isHomePipEnabled(context)
                    doubleBackExitEnabled = Prefs.isDoubleBackExitEnabled(context)
                    epgRetentionDays = Prefs.getEpgRetentionDays(context)
                    epgUpdateOnPlaylistChange = Prefs.isEpgUpdateOnPlaylistChange(context)
                    videoDecoderMode = Prefs.getVideoDecoderMode(context)
                    rebuildOn4kZap = Prefs.isRebuildOn4kZap(context)
                    defaultSubtitlesEnabled = Prefs.isDefaultSubtitlesEnabled(context)
                    subtitlePreferredLang = Prefs.getSubtitlePreferredLang(context)
                    videoAspectMode = Prefs.getVideoAspectMode(context)
                    zapPreconnectEnabled = Prefs.getZapPreconnectEnabled(context)
                    multicastPrewarmEnabled = Prefs.getMulticastPrewarmEnabled(context)
                    jingcaiExperiment = JingcaiExperiment.parse(Prefs.getJingcaiExperiment(context))
                    perfHudEnabled = Prefs.isPerfHudEnabled(context)
                    webuiBackgroundEnabled = Prefs.isWebUiBackgroundEnabled(context)
                    favoriteUrls = Prefs.getFavoriteUrls(context)
                    epgSourceConfigured = Prefs.getEpgSource(context).isNotBlank()
                    remoteHabits = Prefs.getRemoteSettings(context)
                    remoteCbs.onRemoteSettingsChanged(remoteHabits)
                    val storedBindings = Prefs.getRemoteBindings(context)
                    if (storedBindings != remoteCbs.remoteBindings) {
                        remoteCbs.onBindingsChanged(storedBindings)
                    }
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
    LaunchedEffect(renderedPlayback, autoFrameRateEnabled, audioOnlyMode) {
        val activity = context as? Activity ?: return@LaunchedEffect
        if (!autoFrameRateEnabled || audioOnlyMode) {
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
                    PlaybackDiagCenter.recordEvent("DISPLAY", "first frame afr=$autoFrameRateEnabled anti4k=$rebuildOn4kZap hz=${playerView.display?.refreshRate}")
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
                        val prefEnabled = Prefs.isDefaultSubtitlesEnabled(context)
                        if (!prefEnabled) {
                            subtitleDisabled = true
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                        } else {
                            val prefLang = Prefs.getSubtitlePreferredLang(context)
                            val target = when (prefLang) {
                                "zh" -> subtitleTracks.firstOrNull {
                                    val l = it.language.orEmpty().lowercase()
                                    val lb = it.label.orEmpty().lowercase()
                                    l.startsWith("zh") || l.startsWith("chi") || l == "zho" ||
                                        lb.contains("中") || lb.contains("简") || lb.contains("繁") || lb.contains("chs") || lb.contains("cht")
                                }
                                "en" -> subtitleTracks.firstOrNull {
                                    val l = it.language.orEmpty().lowercase()
                                    val lb = it.label.orEmpty().lowercase()
                                    l.startsWith("en") || l == "eng" || lb.contains("eng") || lb.contains("英")
                                }
                                else -> null
                            } ?: subtitleTracks.firstOrNull()
                            if (target != null) {
                                val g = tracks.groups.getOrNull(target.groupIndex)
                                if (g != null && g.type == C.TRACK_TYPE_TEXT && target.trackIndex in 0 until g.length && g.isTrackSupported(target.trackIndex)) {
                                    subtitleOverrideGroup = target.groupIndex
                                    subtitleOverrideTrack = target.trackIndex
                                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, target.trackIndex))
                                        .build()
                                }
                            }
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
        val cached = liveSource.takeIf { it.isNotBlank() }?.let { SourcePlaylistCache.getIfFresh(context, it) }
        if (cached != null && cached.groups.isNotEmpty()) {
            playbackIntent.updatePlaylist(
                playbackIntent.ticket(),
                { liveSelection() },
                { cached },
                { it.groups },
                recovery = false,
                stillValid = { Prefs.getLiveSource(context) == liveSource },
                apply = { commitPlaylist(it, PlaylistUpdateMode.Initial) },
            )
            return@LaunchedEffect
        }
        val fileName = Prefs.getPlaylistFileName(context)?.takeIf { it.isNotBlank() }
            ?: playlistFileName?.takeIf { it.isNotBlank() }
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
        val chTitle = failed.request.channel.title.ifBlank { AppStrings.tr(appLanguage, "当前频道", "Current channel") }
        val codeText = when {
            failure.httpStatusCode != null -> "HTTP ${failure.httpStatusCode} · ${failure.errorCodeName.ifBlank { "SOURCE_ERROR" }}"
            failure.errorCodeName.isNotBlank() -> failure.errorCodeName
            else -> "PLAYBACK_ERROR"
        }
        val detailText = when (failure.httpStatusCode) {
            403 -> AppStrings.tr(appLanguage, "播放源拒绝访问（403 鉴权或防盗链）", "Access denied (HTTP 403)")
            404 -> AppStrings.tr(appLanguage, "频道地址不存在或已失效（404）", "Stream not found (HTTP 404)")
            401 -> AppStrings.tr(appLanguage, "需要有效授权凭据（401）", "Unauthorized (HTTP 401)")
            500, 502, 503, 504 -> AppStrings.tr(appLanguage, "上游服务器异常（HTTP ${failure.httpStatusCode}）", "Upstream server error (HTTP ${failure.httpStatusCode})")
            else -> when (failure.errorCodeName) {
                "VIDEO_EXCEEDS_CAPABILITIES" -> AppStrings.tr(appLanguage,
                    "此视频超出设备解码能力，请尝试较低清晰度的源", "Video exceeds device capabilities. Try a lower resolution.")
                "FIRST_FRAME_TIMEOUT", "LIVE_BUFFER_TIMEOUT" -> failure.message
                else -> null
            } ?: AppStrings.tr(appLanguage, "当前频道暂时无法播放", "Channel temporarily unavailable")
        }
        playback.onPlaybackErrorChanged(PlaybackErrorScreenState(chTitle, codeText, detailText, appLanguage))
    }

    LaunchedEffect(Unit) {
        var recovery: kotlinx.coroutines.Job? = null
        for (failure in playbackErrorEvents) {
            val failed = failure.playback
            val p = player ?: continue
            if (!playbackIntent.isCurrent(failed) || p.currentMediaItem?.mediaId != failed.mediaId) continue
            recovery?.cancel()
            if (!pcmFallback && audioPassthroughMode == AudioPassthroughMode.FORCE &&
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
            val action = playbackIntent.liveAttempts.onFailure(group, failedLine, failure.errorCodeName, failure.httpStatusCode)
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
                        appLanguage,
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
    val urlsForPrewarm = remember(channelGroups, zapPreconnectEnabled, multicastPrewarmEnabled) {
        if (zapPreconnectEnabled || multicastPrewarmEnabled) channelGroups.map { it.variants.firstOrNull()?.channel?.url.orEmpty() }
        else emptyList()
    }
    LaunchedEffect(urlsForPrewarm, zapPreconnectEnabled, multicastPrewarmEnabled, drawerOpen, firstFrameRendered, currentGroupIndex) {
        val urls = urlsForPrewarm
        if (urls.isEmpty()) return@LaunchedEffect
        val idle = firstFrameRendered && !drawerOpen
        if (zapPreconnectEnabled) {
            ZapPreconnect.warmNeighbours(context, urls, currentGroupIndex, drawerOpen, idle)
        }
        if (multicastPrewarmEnabled) {
            MulticastPrewarm.warmNeighbour(context, urls, currentGroupIndex, drawerOpen, idle)
        }
    }

    LaunchedEffect(Unit) {
        AutoUpdateScheduler.start(context)
        AutoUpdateScheduler.events.collect { message ->
            AutoUpdateScheduler.clearReplayedEvent()
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            autoUpdateTick++
        }
    }

    // EPG 加载（始终订阅刷新事件，避免初始无 EPG 切源后收不到更新；冷启仍等首帧后加载以防抢占起播 IO）
    LaunchedEffect(Unit) {
        launch {
            BackgroundSourceUpdater.epgUpdated.collect { data ->
                epgData = data
                epgVersion++
                epgLoadFailed = false
            }
        }
        launch {
            manualEpgRequests.collect {
                if (ManualRefreshPolicy.actionFor(true, false) == ManualRefreshPolicy.Action.CALL_SCHEDULER) {
                    AutoUpdateScheduler.requestManualEpg(context)
                }
            }
        }
        val epgSource = withContext(Dispatchers.IO) {
            BackgroundSourceUpdater.resolveOrDetectEpgSource(context)
        }
        if (epgSource.isNotBlank()) {
            epgSourceConfigured = true
            withTimeoutOrNull(ColdStartPolicy.EPG_CACHE_FALLBACK_MS) {
                snapshotFlow { firstFrameRendered }.first { it }
            }
            if (ColdStartPolicy.EPG_POST_FIRST_FRAME_DELAY_MS > 0L) {
                delay(ColdStartPolicy.EPG_POST_FIRST_FRAME_DELAY_MS)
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
    LaunchedEffect(epgData, epgVersion, nowMillis, guideGroups, epgOffsetMinutes) {
        if (guideGroups.isEmpty()) return@LaunchedEffect
        val data = epgData
        if (data == null || guideGroups.isEmpty()) {
            nowProgramByUrl = emptyMap()
            return@LaunchedEffect
        }
        val queryNow = System.currentTimeMillis()
        val offsetMs = epgOffsetMinutes.toLong() * 60_000L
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

    val epgProgramProvider: (suspend (Channel) -> List<EpgProgram>)? = remember(epgData, epgVersion, epgOffsetMinutes) {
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
        if (logoLoadEnabled && channelGroups.isNotEmpty()) {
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
        val builder = p.trackSelectionParameters.buildUpon()
        if (groupIndex < 0) {
            builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            audioOverrideGroup = -1
            audioOverrideTrack = -1
        } else {
            val group = p.currentTracks.groups.getOrNull(groupIndex) ?: return
            if (group.type != C.TRACK_TYPE_AUDIO || trackIndex !in 0 until group.length || !group.isTrackSupported(trackIndex)) return
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            audioOverrideGroup = groupIndex
            audioOverrideTrack = trackIndex
        }
        p.trackSelectionParameters = builder.build()
    }

    fun applySubtitleOverride(item: SubtitleTrackUi.Item) {
        val p = player ?: return
        val builder = p.trackSelectionParameters.buildUpon()
        if (item.isOff) {
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            subtitleDisabled = true
            subtitleOverrideGroup = -1
            subtitleOverrideTrack = -1
        } else {
            val group = p.currentTracks.groups.getOrNull(item.groupIndex) ?: return
            if (group.type != C.TRACK_TYPE_TEXT || item.trackIndex !in 0 until group.length || !group.isTrackSupported(item.trackIndex)) return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, item.trackIndex))
            subtitleDisabled = false
            subtitleOverrideGroup = item.groupIndex
            subtitleOverrideTrack = item.trackIndex
        }
        p.trackSelectionParameters = builder.build()
    }

    fun formatPipLabel(ch: Channel): String =
        "${ch.title} · ${AppStrings.tr(appLanguage, "→ 切换", "→ Swap")}"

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

        // 优先挑选上一观看或相邻不同频道作为画中画，避免同台重复建连触发单连接账号 403 或抢占单播 UDP 端口
        val pipCandidate = RecentChannels.previousResolved(recentEntries, gs, gs[gIdx].key)
            ?.takeIf { it.groupIndex != gIdx }
            ?.let { gs.getOrNull(it.groupIndex)?.defaultChannel }
            ?.takeIf { it.url != liveCh.url }
            ?: if (gs.size >= 2) gs[(gIdx + 1) % gs.size].defaultChannel else liveCh

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1500, 6000, 500, 1000)
            .build()
        val renderersFactory = JingcaiRenderersFactory(context, softVideo = false)
            .setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (pipPlayer === p) {
                    exitInAppPip()
                    Toast.makeText(
                        context,
                        AppStrings.tr(appLanguage, "设备解码通道不足或流异常，已退出画中画", "Decoder busy or stream failed, exited PiP"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        })
        pipPlayer = p
        pipChannel = pipCandidate
        pipView.player = p
        playback.pipLabelView?.text = formatPipLabel(pipCandidate)
        playback.pipContainerView?.visibility = View.VISIBLE
        StreamPlayback.prepareAuxiliaryMutedPlayer(p, context, pipCandidate)
        uiController.hideInfoCard()
        Toast.makeText(
            context,
            AppStrings.tr(appLanguage, "画中画已开启：可换台双看，右键互换，双击返回退出", "PiP active: zap to second channel, Right to swap, 2x Back to exit"),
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
            Toast.makeText(context, AppStrings.tr(appLanguage, "小窗频道源已从列表移除", "PiP stream is no longer listed"), Toast.LENGTH_SHORT).show()
            return true
        }
        if (oldMainG !in gs.indices) return false
        if (oldMainG == oldPipG && oldMainCh.url == oldPipCh.url) {
            Toast.makeText(
                context,
                AppStrings.tr(appLanguage, "请先换台到第二个频道后再按右键切换", "Zap to another channel before swapping"),
                Toast.LENGTH_SHORT,
            ).show()
            return true
        }
        p.stop()
        pipChannel = oldMainCh
        playback.pipLabelView?.text = formatPipLabel(oldMainCh)
        playGroupVariant(oldPipG, oldPipV)
        uiController.showInfoCard(focused = false)
        StreamPlayback.prepareAuxiliaryMutedPlayer(p, context, oldMainCh)
        return true
    }

    val currentChannelAspectKey = remember(playingGroup, currentChannel) {
        currentChannel?.let { ChannelGrouper.channelIdentityKey(it) } ?: playingGroup?.key
    }
    val channelAspectOverride = remember(currentChannelAspectKey, channelAspectVersion, videoAspectMode) {
        currentChannelAspectKey?.let { Prefs.getChannelAspectMode(context, it) }
    }
    val effectiveAspectMode = channelAspectOverride ?: videoAspectMode
    LaunchedEffect(effectiveAspectMode) { playerView.resizeMode = effectiveAspectMode.resizeModeValue }

    val bannerQuickActions = remember(playingGroup, playingVariantIndex, effectiveAspectMode, channelAspectOverride, appLanguage, inAppPipActive, audioOnlyMode, favoriteUrls, currentChannel, catchupRequest) {
        buildList {
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.SEARCH,
                    label = AppStrings.tr(appLanguage, "搜台", "Search"),
                    description = AppStrings.tr(appLanguage, "按拼音首字母 / 台名搜索频道", "Search channels"),
                )
            )
            if (catchupRequest != null || CatchupHelper.supportsCatchup(currentChannel)) {
                val activeTimeshift = catchupRequest != null
                add(
                    InfoCardQuickAction(
                        id = InfoCardQuickActionId.TIMESHIFT,
                        label = if (activeTimeshift) {
                            AppStrings.tr(appLanguage, "回直播", "Live")
                        } else {
                            AppStrings.tr(appLanguage, "时移", "Shift")
                        },
                        description = if (activeTimeshift) {
                            AppStrings.tr(appLanguage, "返回当前直播", "Return to live")
                        } else {
                            AppStrings.tr(appLanguage, "直播时移（左右键拖进度）", "Live timeshift (Left/Right to scrub)")
                        },
                        active = activeTimeshift,
                    )
                )
            }
            val isFav = currentChannel?.url?.let { it in favoriteUrls } == true
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.FAVORITE,
                    label = if (isFav) AppStrings.tr(appLanguage, "已收藏", "Fav") else AppStrings.tr(appLanguage, "收藏", "Fav"),
                    description = AppStrings.tr(appLanguage, "收藏/取消收藏当前频道", "Toggle favorite"),
                    active = isFav,
                )
            )
            val variantCount = playingGroup?.variants?.size ?: 0
            val sourceLabel = InfoCardPolicy.sourceQuickActionLabel(
                variantIndex = playingVariantIndex,
                variantCount = variantCount,
                lang = appLanguage,
            )
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.SOURCE,
                    label = sourceLabel,
                    description = AppStrings.tr(appLanguage, "切换当前频道源", "Switch source"),
                )
            )
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.ASPECT,
                    label = effectiveAspectMode.shortLabel(appLanguage),
                    description = AppStrings.tr(
                        appLanguage,
                        "本台画面比例：${effectiveAspectMode.localizedLabel(appLanguage)}",
                        "Channel aspect: ${effectiveAspectMode.localizedLabel(appLanguage)}",
                    ),
                    active = channelAspectOverride != null,
                )
            )
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.AUDIO,
                    label = AppStrings.tr(appLanguage, "音轨", "Audio"),
                )
            )
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.AUDIO_ONLY,
                    label = if (audioOnlyMode) {
                        AppStrings.tr(appLanguage, "开画面", "Video On")
                    } else {
                        AppStrings.tr(appLanguage, "纯音频", "Audio Only")
                    },
                    description = AppStrings.tr(appLanguage, "关闭视频解码仅听音频", "Disable video track (audio only)"),
                    active = audioOnlyMode,
                )
            )
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.SUBTITLE,
                    label = AppStrings.tr(appLanguage, "字幕", "Subtitles"),
                )
            )
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.PIP,
                    label = if (inAppPipActive) {
                        AppStrings.tr(appLanguage, "退出多画面", "Exit Multi")
                    } else {
                        AppStrings.tr(appLanguage, "多画面", "Multi-view")
                    },
                    description = AppStrings.tr(appLanguage, "应用内双台多画面", "In-app dual-channel multi-view"),
                    active = inAppPipActive,
                )
            )
            add(
                InfoCardQuickAction(
                    id = InfoCardQuickActionId.SETTINGS,
                    label = AppStrings.tr(appLanguage, "设置", "Settings"),
                )
            )
        }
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
            lang = appLanguage,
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
                            AppStrings.tr(appLanguage, "已进入时移：按左右键快进/快退，按返回键回直播", "Timeshift active: Left/Right to seek, Back for Live"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        Toast.makeText(
                            context,
                            AppStrings.tr(appLanguage, "当前频道不支持时移", "Timeshift not supported for this channel"),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            InfoCardQuickActionId.FAVORITE -> {
                val ch = currentChannel ?: return
                Prefs.toggleFavoriteUrl(context, ch.url)
                favoriteUrls = Prefs.getFavoriteUrls(context)
                uiController.noteInfoCardInteraction(promoteManual = true)
            }
            InfoCardQuickActionId.SOURCE -> uiController.openQualityDialog(currentGroupIndex)
            InfoCardQuickActionId.ASPECT -> {
                val next = effectiveAspectMode.next()
                val chKey = currentChannelAspectKey
                if (!chKey.isNullOrBlank()) {
                    Prefs.setChannelAspectMode(context, chKey, if (next == videoAspectMode) null else next)
                    channelAspectVersion++
                    Toast.makeText(
                        context,
                        if (next == videoAspectMode) {
                            AppStrings.tr(appLanguage, "本台画面比例：跟随全局默认（${next.localizedLabel(appLanguage)}）", "Channel aspect: Global default (${next.localizedLabel(appLanguage)})")
                        } else {
                            AppStrings.tr(appLanguage, "本台画面比例：${next.localizedLabel(appLanguage)}", "Channel aspect: ${next.localizedLabel(appLanguage)}")
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    videoAspectMode = next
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
                    if (next) AppStrings.tr(appLanguage, "已进入纯音频模式（再点恢复画面）", "Audio-only mode enabled")
                    else AppStrings.tr(appLanguage, "已恢复视频画面", "Video playback restored"),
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

    // 注册 Activity 回调（使用 rememberUpdatedState 保证始终读到最新状态，避免频繁 Dispose）
    val latestPlayGroupAuto = rememberUpdatedState(::playGroupAuto)
    val latestPlayLast = rememberUpdatedState(::playLastChannel)
    val latestChannelGroups = rememberUpdatedState(channelGroups)
    val latestCurrentGroupIdx = rememberUpdatedState(currentGroupIndex)
    val latestCatchupReq = rememberUpdatedState(catchupRequest)
    val latestCatchupSeek = rememberUpdatedState(::handleCatchupSeek)
    val latestReturnToLive = rememberUpdatedState(::returnFromCatchupToLive)
    val latestCardRecent = rememberUpdatedState(cardRecentItems)
    val latestQuickActions = rememberUpdatedState(cardQuickActions)
    val latestTriggerQuickAction = rememberUpdatedState<(InfoCardQuickActionId) -> Unit> { triggerQuickAction(it) }
    val latestSwapPip = rememberUpdatedState<() -> Boolean> { swapInAppPip() }
    val latestExitPip = rememberUpdatedState<() -> Unit> { exitInAppPip() }
    val latestInfoOkMode = rememberUpdatedState(infoOkMode)
    val latestSeekOverlay = rememberUpdatedState(isSeekOverlayVisible)

    DisposableEffect(Unit) {
        playback.setOnSwapPip { latestSwapPip.value() }
        playback.setOnExitPip { latestExitPip.value() }
        playback.setOnExtraBack { false }
        playback.setOnNumberJump { number ->
            val gs = latestChannelGroups.value
            if (number !in 1..gs.size) false else {
                latestPlayGroupAuto.value(number - 1)
                if (Prefs.isShowInfoOnZap(context)) uiController.showInfoCard(focused = false)
                true
            }
        }
        playback.setOnDigitMatchJump { matchIndex ->
            val gs = latestChannelGroups.value
            val matches = DigitOsdPolicy.matchChannels(uiController.currentDigits.digits, gs, limit = 6)
            val chosen = matches.getOrNull(matchIndex) ?: return@setOnDigitMatchJump false
            if (chosen.groupIndex !in gs.indices) return@setOnDigitMatchJump false
            latestPlayGroupAuto.value(chosen.groupIndex)
            if (Prefs.isShowInfoOnZap(context)) uiController.showInfoCard(focused = false)
            true
        }
        playback.setOnChannelStep { direction ->
            val gs = latestChannelGroups.value
            if (gs.size < 2 || uiController.isBlockingOverlayOpen) return@setOnChannelStep false
            val nextIdx = ((latestCurrentGroupIdx.value + direction) % gs.size + gs.size) % gs.size
            latestPlayGroupAuto.value(nextIdx)
            if (Prefs.isShowInfoOnZap(context)) uiController.showInfoCard(focused = false)
            true
        }
        playback.setOnPlayLastChannel { latestPlayLast.value() }
        playback.setOnCatchupSeek { deltaMs -> latestCatchupSeek.value(deltaMs) }
        playback.setOnReturnToLive {
            val req = latestCatchupReq.value ?: return@setOnReturnToLive false
            latestReturnToLive.value(req)
        }
        infoCard.setOpenInfoCardFromOkController {
            val totalSlots = latestCardRecent.value.size + latestQuickActions.value.size
            val canFocus = InfoCardPolicy.canFocusRecent(
                recentCount = totalSlots,
                catchup = false,
                seekOverlayVisible = latestSeekOverlay.value,
            )
            val cur = uiController.currentOverlay as? PlayerOverlay.InfoCard
            val directFocus = InfoCardPolicy.openCardFocusesDirectly(latestInfoOkMode.value) && canFocus
            if (cur != null) {
                if (cur.manual) {
                    // 第二段 OK（已主动呼出 IDLE -> FOCUSED）
                    if (!cur.focused && canFocus) uiController.focusInfoCard(0)
                    else uiController.noteInfoCardInteraction(promoteManual = true)
                } else {
                    // 换台自动弹出的信息条（manual = false）：在两段式下先进入第 1 段主动菜单，不跳过第 1 段直入 FOCUSED
                    uiController.showInfoCard(focused = directFocus, manual = true)
                }
            } else {
                uiController.showInfoCard(focused = directFocus, manual = true)
            }
            true
        }
        infoCard.setInfoCardFocusedActionController { action ->
            val items = latestCardRecent.value
            val actions = latestQuickActions.value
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
                            if (switchToRecent(item)) uiController.focusInfoCard(0)
                        }
                    } else {
                        actions.getOrNull(idx - recentShownCount)?.let { act ->
                            latestTriggerQuickAction.value(act.id)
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

    // ── 抽屉数据派生（支持浏览非当前播放源时的 0ms 无感展示） ──────────────────
    val drawerSourceId = browsingSource?.id ?: activeSourceId
    val activeGroupConfig = remember(drawerSourceId, groupConfigsVersion) {
        val sid = drawerSourceId ?: "default"
        Prefs.getSourceGroupConfig(context, sid)
    }
    val groups = remember(drawerChannelGroups, favoriteUrls, showFavoritesGroup, showAllChannelsGroup, activeGroupConfig) {
        ChannelGrouper.sortedDrawerGroups(
            channelGroups = drawerChannelGroups,
            favoriteUrls = favoriteUrls,
            showFavorites = showFavoritesGroup,
            showAll = showAllChannelsGroup,
            groupConfig = activeGroupConfig,
        )
    }
    val allNumberedChannels = remember(drawerChannelGroups) { ChannelGrouper.numberedDisplayChannels(drawerChannelGroups) }
    val filteredChannels = remember(drawerChannelGroups, selectedGroup, favoriteUrls, allNumberedChannels) {
        ChannelGrouper.numberedDisplayChannelsForGroup(
            groups = drawerChannelGroups,
            groupName = selectedGroup,
            favoriteUrls = favoriteUrls,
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

    val logoCacheSummary by produceState(initialValue = "", settingsDrawerOpen, logoCacheTick, appLanguage) {
        value = if (settingsDrawerOpen) {
            val s = LogoLoader.stats(context)
            if (appLanguage == AppLang.EN) {
                "Mem ${s.memoryEntries} · Disk ${s.diskFiles} / ${s.diskBytes / 1024} KB"
            } else {
                "内存 ${s.memoryEntries} 条 · 磁盘 ${s.diskFiles} 个 / ${s.diskBytes / 1024} KB"
            }
        } else ""
    }

    // 首帧后低优先级后台预热其它已启用源（仅落盘 + 内存缓存，不打断播放），让左侧多源切换达到 0ms 瞬开
    LaunchedEffect(visibleSources, firstFrameRendered) {
        if (!firstFrameRendered || visibleSources.size < 2) return@LaunchedEffect
        delay(2_500L)
        for (src in visibleSources) {
            if (src.id == activeSourceId || src.url.isBlank()) continue
            runCatching {
                SourcePlaylistCache.fetchAndCache(context, src, globalUserAgent, globalCustomHeaders)
            }
        }
    }

    fun syncEpgAfterSourceActivation(prevRawEpg: String, effectiveEpg: String) {
        val prevEffectiveEpg = BackgroundSourceUpdater.selectEffectiveEpgUrl(prevRawEpg, null)
        val resolvedEpg = BackgroundSourceUpdater.selectEffectiveEpgUrl(effectiveEpg, null)
        epgSourceConfigured = true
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
                    if (epgUpdateOnPlaylistChange || cachedEpg == null) requestManualEpg()
                }
            }
        }
    }

    /** 抽屉左侧无感切换/预览播放源：命中内存/本地缓存时 0ms 直接进入选台，绝不打断当前播放。 */
    fun browseSourceInDrawer(source: PlaylistSource, allowNetwork: Boolean) {
        if (source.url.isBlank()) return
        browsingSourceJob?.cancel()
        browsingSourceJob = null
        if (source.id == activeSourceId) {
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
                    SourcePlaylistCache.fetchAndCache(context, source, globalUserAgent, globalCustomHeaders)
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
                        AppStrings.tr(appLanguage, "「${source.name}」未找到有效频道", "No channels found in \"${source.name}\""),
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
                        AppStrings.tr(appLanguage, "加载「${source.name}」失败：${e.message ?: "网络异常"}", "Failed to load \"${source.name}\": ${e.message ?: "Network error"}"),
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
        if (targetSource == null || targetGroups == null || targetSource.id == activeSourceId) {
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
        activeSourceId = targetSource.id
        playGroupAuto(targetIdx)
        sidebarController.closeDrawer()
        uiController.closeDrawer()
        scope.launch(Dispatchers.IO) {
            val expectedVersion = SourceStore.beginChange(context)
            val committed = SourceStore.activate(context, targetSource.copy(epgUrl = effectiveEpg), null, expectedVersion, null)
            withContext(Dispatchers.Main) {
                sources = Prefs.getSources(context)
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
                AppStrings.tr(appLanguage, "正在切换播放源：${source.name}…", "Switching source: ${source.name}…"),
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
                    val fetched = PlaylistDownload.fetch(source.url, source.userAgent, globalUserAgent, globalCustomHeaders)
                    val (g, epg) = withContext(Dispatchers.Default) {
                        val playlist = M3uParser.parsePlaylist(fetched, source.url)
                        ChannelGrouper.group(playlist.channels) to playlist.headerEpgUrl.orEmpty()
                    }
                    Triple(g, epg, fetched)
                }
                if (parsedGroups.isEmpty()) {
                    Toast.makeText(
                        context,
                        AppStrings.tr(appLanguage, "「${source.name}」未找到有效频道", "No channels found in \"${source.name}\""),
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
                sources = Prefs.getSources(context)
                activeSourceId = source.id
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
                    AppStrings.tr(appLanguage, "已切换至「${source.name}」（${parsedGroups.size} 台）", "Switched to \"${source.name}\" (${parsedGroups.size} channels)"),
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
                    AppStrings.tr(appLanguage, "切换「${source.name}」失败：${e.message ?: "网络异常"}", "Failed to switch \"${source.name}\": ${e.message ?: "Network error"}"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    // ── 原生 RecyclerView 选台抽屉绑定（仅数据变化或开合时同步，翻台 0 重组） ────
    val selectedDrawerChannel = if (currentLive.retainedOutsideList || browsingSource != null && browsingSource?.id != activeSourceId) null
        else channelGroups.getOrNull(currentGroupIndex)?.defaultChannel
    val selectedDrawerChannelUrl = selectedDrawerChannel?.url
    val selectedDrawerChannelKey = selectedDrawerChannel?.let { ChannelGrouper.channelIdentityKey(it) }

    val latestSelectChannelFromDrawer = rememberUpdatedState(::selectChannelFromDrawer)
    val latestAllChannels = rememberUpdatedState(allChannels)
    val latestDrawerGroups = rememberUpdatedState(drawerChannelGroups)
    val latestStartPlayback = rememberUpdatedState(::startPlayback)
    val latestBrowseSource = rememberUpdatedState<(PlaylistSource, Boolean) -> Unit>({ src, allowNet -> browseSourceInDrawer(src, allowNet) })
    DisposableEffect(nativeDrawer) {
        nativeDrawer.listener = object : NativeChannelDrawerView.Listener {
            override fun onPreviewSource(source: PlaylistSource) {
                latestBrowseSource.value(source, false)
            }
            override fun onSelectSource(source: PlaylistSource) {
                latestBrowseSource.value(source, true)
            }
            override fun onSelectGroup(group: String, resetFocus: Boolean) {
                sidebarController.selectGroup(group, resetFocus = resetFocus)
            }
            override fun onSelectChannel(channel: Channel) {
                latestSelectChannelFromDrawer.value(channel)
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
                favoriteUrls = Prefs.getFavoriteUrls(context)
                val msg = if (added) AppStrings.tr(appLanguage, "已加入收藏夹", "Added to Favorites")
                else AppStrings.tr(appLanguage, "已移出收藏夹", "Removed from Favorites")
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            override fun onPlayProgram(request: CatchupPlayRequest) {
                catchupRetryCount = 0
                catchupServerSeekJob?.cancel()
                catchupServerSeekJob = null
                pendingCatchupSeekPosMs = null
                val targetSource = browsingSource
                val targetGroups = browsingGroups
                val channelsForCatchup = if (targetSource != null && targetGroups != null && targetSource.id != activeSourceId) {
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
                    activeSourceId = targetSource.id
                    scope.launch(Dispatchers.IO) {
                        val expectedVersion = SourceStore.beginChange(context)
                        val committed = SourceStore.activate(context, targetSource.copy(epgUrl = effectiveEpg), null, expectedVersion, null)
                        withContext(Dispatchers.Main) {
                            sources = Prefs.getSources(context)
                            if (committed) {
                                syncEpgAfterSourceActivation(prevRawEpg, effectiveEpg)
                            }
                        }
                    }
                    ChannelGrouper.allChannels(targetGroups)
                } else {
                    latestAllChannels.value
                }
                val bound = PlaybackIntent.catchup(channelsForCatchup, request, playbackIntent.request)
                if (bound != null) {
                    playbackIntent.beginSelection()
                    catchupRequest = request
                    latestStartPlayback.value(bound, true)
                    sidebarController.closeDrawer()
                    uiController.closeDrawer()
                }
            }
            override fun onClose() {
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

    LaunchedEffect(
        visibleSources,
        activeSourceId,
        drawerSourceId,
        browsingSourceLoading,
        groups,
        selectedGroup,
        filteredChannels,
        channelNumbersMap,
        selectedDrawerChannelUrl,
        selectedDrawerChannelKey,
        nowProgramByUrl,
        epgData,
        epgVersion,
        epgOffsetMinutes,
        epgProgramProvider,
        epgSourceConfigured,
        epgLoadFailed,
        uiScale,
        uiTransparencyPct,
        appLanguage,
        drawerOpen,
        favoriteUrls,
    ) {
        nativeDrawer.updateSnapshot(
            NativeChannelDrawerView.Snapshot(
                sources = visibleSources,
                activeSourceId = activeSourceId,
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
                epgOffsetMinutes = epgOffsetMinutes,
                epgProgramProvider = epgProgramProvider,
                epgSourceConfigured = epgSourceConfigured,
                epgLoadFailed = epgLoadFailed,
                initialFocusUrl = sidebarController.lastFocusedUrlFor(selectedGroup),
                uiScale = uiScale,
                uiTransparencyPct = uiTransparencyPct,
                lang = appLanguage,
                favoriteUrls = favoriteUrls,
            )
        )
        nativeDrawer.setOpen(drawerOpen)
    }

    // ── UI 渲染层 ────────────────────────────────────────────────────────────
    PlayerLayers {
        val digitOsd by uiController.digitOsd.collectAsState()
        if (showClockInPlayer && !playback.isInPipMode && !digitOsd.visible && !(inAppPipActive && drawerOpen)) {
            PlayerClockOverlay(
                textScale = uiScale.textScale,
                modifier = Modifier
                    .align(if (inAppPipActive) Alignment.TopStart else Alignment.TopEnd)
                    .padding(
                        top = 18.dp,
                        start = if (inAppPipActive) 26.dp else 0.dp,
                        end = if (inAppPipActive) 0.dp else 26.dp,
                    ),
            )
        }

        if (perfHudEnabled && !playback.isInPipMode && !drawerOpen && !searchDialogOpen) {
            PlayerPerfHudOverlay(
                player = player,
                lang = appLanguage,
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

        val audioSummaryText = remember(audioTracks, audioOverrideGroup, audioOverrideTrack, appLanguage) {
            AudioTrackUi.summary(audioTracks, audioOverrideGroup, audioOverrideTrack, appLanguage)
        }
        LaunchedEffect(settingsDrawerOpen) {
            if (!settingsDrawerOpen) {
                settingsNotice = null
                if (inlineUpdateState is InlineUpdateState.UpToDate || inlineUpdateState is InlineUpdateState.Failed) {
                    inlineUpdateState = InlineUpdateState.Idle
                }
            }
        }

        val lastUpdateSummary = remember(settingsDrawerOpen, autoUpdateTick, appLanguage) {
            if (!settingsDrawerOpen) "" else {
                val now = System.currentTimeMillis()
                val epg = AutoUpdateConfig.lastSuccessLabel(Prefs.getLastEpgUpdateTime(context), now, appLanguage)
                val pl = AutoUpdateConfig.lastSuccessLabel(Prefs.getPlaylistLastSuccess(context), now, appLanguage)
                if (appLanguage == AppLang.EN) {
                    "Last updated: Playlist $pl · EPG $epg"
                } else {
                    "上次更新：播放列表 $pl · EPG $epg"
                }
            }
        }

        val settingsState: @Composable () -> SettingsUiState = {
            SettingsUiState(
                visible = settingsDrawerOpen,
                page = settingsOverlay?.page,
                picker = settingsOverlay?.picker,
                rootFocusIndex = settingsOverlay?.rootFocusIndex ?: 0,
                language = appLanguage,
                uiScale = uiScale,
                infoOkMode = infoOkMode,
                playbackBufferMin = playbackBufferMin,
                qualityMenuEnabled = playingGroup?.variants?.size?.let { it > 1 } == true,
                recentCount = recentEntries.size,
                logoCacheSummary = logoCacheSummary,
                logoPrefetchEnabled = logoPrefetchEnabled,
                logoLoadEnabled = logoLoadEnabled,
                audioSummary = audioSummaryText,
                audioEntryLabel = AudioTrackUi.entryLabel(audioTracks, appLanguage),
                audioSelectable = AudioTrackUi.canSelect(audioTracks),
                zapPreconnectEnabled = zapPreconnectEnabled,
                multicastPrewarmEnabled = multicastPrewarmEnabled,
                jingcaiExperiment = jingcaiExperiment,
                remoteBindings = remoteCbs.remoteBindings,
                remoteDigits = remoteHabits.digits,
                captureRequest = captureRequest,
                autoUpdatePlaylist = autoUpdatePlaylist,
                autoUpdateEpg = autoUpdateEpg,
                lastUpdateSummary = lastUpdateSummary,
                sources = sources,
                activeSourceId = activeSourceId,
                globalUserAgent = globalUserAgent,
                globalCustomHeaders = globalCustomHeaders,
                autoCheckUpdate = autoCheckUpdate,
                updateState = inlineUpdateState,
                notice = settingsNotice,
                autoStartOnBoot = autoStartOnBoot,
                resumeLastChannel = resumeLastChannel,
                homePipEnabled = homePipEnabled,
                doubleBackExitEnabled = doubleBackExitEnabled,
                epgRetentionDays = epgRetentionDays,
                epgUpdateOnPlaylistChange = epgUpdateOnPlaylistChange,
                uiTransparencyPct = uiTransparencyPct,
                infoPanelTimeoutSec = infoPanelTimeoutSec,
                showInfoOnZap = showInfoOnZap,
                showClockInPlayer = showClockInPlayer,
                showExactResolution = showExactResolution,
                showFavoritesGroup = showFavoritesGroup,
                showAllChannelsGroup = showAllChannelsGroup,
                videoDecoderMode = videoDecoderMode,
                videoAspectMode = videoAspectMode,
                perfHudEnabled = perfHudEnabled,
                rebuildOn4kZap = rebuildOn4kZap,
                defaultSubtitlesEnabled = defaultSubtitlesEnabled,
                subtitlePreferredLang = subtitlePreferredLang,
                allGroupNames = remember(channelGroups) { ChannelGrouper.allRawGroupNames(channelGroups) },
                activeGroupConfig = activeGroupConfig,
                ipStackPreference = ipStackPreference,
                dnsMode = dnsMode,
                epgOffsetMinutes = epgOffsetMinutes,
                currentChannelTitle = playingGroup?.displayTitle ?: currentChannel?.title.orEmpty(),
                channelDecoderOverride = remember(currentChannel, channelGroups, channelDecoderVersion) {
                    Prefs.getChannelDecoderOverride(context, resolveChannelDecoderKey(currentChannel))
                },
                autoFrameRateEnabled = autoFrameRateEnabled,
                audioOutputRoute = audioOutputRoute,
                audioPassthroughMode = audioPassthroughMode,
                audioDecoderMode = audioDecoderMode,
                audioBoostPct = audioBoostPct,
                audioDelayMs = audioDelayMs,
                sleepTimerRemainingLabel = if (sleepTimerRemainingMs > 0L) {
                    SleepTimerPolicy.formatRemaining(sleepTimerRemainingMs, appLanguage)
                } else {
                    ""
                },
                sleepTimerMinutes = sleepTimerMinutes,
                webuiBackgroundEnabled = webuiBackgroundEnabled,
            )
        }
        val settingsActions: @Composable () -> SettingsActions = {
            remember(
                appLanguage,
                remoteCbs.remoteBindings,
                remoteHabits,
                uiScale,
                sources,
                activeSourceId,
                globalUserAgent,
                globalCustomHeaders,
                autoCheckUpdate,
                inlineUpdateState,
                playbackBufferMin,
                zapPreconnectEnabled,
                multicastPrewarmEnabled,
                jingcaiExperiment,
                infoOkMode,
                autoUpdatePlaylist,
                autoUpdateEpg,
                audioTracks,
                playingGroupIndex,
                filteredChannels,
                uiTransparencyPct,
                infoPanelTimeoutSec,
                showInfoOnZap,
                showClockInPlayer,
                showExactResolution,
                showFavoritesGroup,
                showAllChannelsGroup,
                autoStartOnBoot,
                resumeLastChannel,
                homePipEnabled,
                doubleBackExitEnabled,
                epgRetentionDays,
                epgUpdateOnPlaylistChange,
                videoDecoderMode,
                rebuildOn4kZap,
                defaultSubtitlesEnabled,
                subtitlePreferredLang,
                ipStackPreference,
                dnsMode,
                epgOffsetMinutes,
                autoFrameRateEnabled,
                audioOutputRoute,
                audioPassthroughMode,
                audioDecoderMode,
                audioBoostPct,
                audioDelayMs,
                channelDecoderVersion,
                groupConfigsVersion,
                webuiBackgroundEnabled,
            ) {
                SettingsActions(
                    onOpenPage = { uiController.openSettingsPage(it) },
                    onOpenPicker = { uiController.openSettingsPicker(it) },
                    onClosePicker = { uiController.closeSettingsPicker() },
                    onBackToRoot = { uiController.settingsBackToRoot() },
                    onRootFocusChanged = { uiController.setSettingsRootFocus(it) },
                    onClose = { uiController.closeSettings() },
                    onSelectLanguage = { nextLang ->
                        appLanguage = nextLang
                        Prefs.setAppLanguage(context, nextLang)
                        AppStrings.set(nextLang)
                        notifySettings(AppStrings.tr(nextLang, "语言已切换为简体中文", "Language set to English"))
                    },
                    onSelectUiScale = { preset ->
                        uiScale = preset
                        Prefs.setUiScale(context, preset)
                        notifySettings(
                            AppStrings.tr(appLanguage, "界面大小已切换为「${preset.localizedLabel(appLanguage)}」", "UI size: ${preset.localizedLabel(appLanguage)}"),
                        )
                    },
                    onSelectInfoOkMode = { mode ->
                        Prefs.setInfoOkMode(context, mode)
                        infoOkMode = mode
                    },
                    onSelectPlaybackBuffer = { tier ->
                        Prefs.setPlaybackBufferMin(context, tier)
                        playbackBufferMin = tier
                        notifySettings(
                            AppStrings.tr(appLanguage, "起播缓冲：${LoadControlTuning.tierLabel(tier, appLanguage)}（下次切台生效）", "Buffer: ${LoadControlTuning.tierLabel(tier, appLanguage)} (next tune)"),
                        )
                    },
                    onSelectJingcaiExperiment = { mode ->
                        Prefs.setJingcaiExperiment(context, mode.id)
                        jingcaiExperiment = mode
                        notifySettings(
                            AppStrings.tr(appLanguage, "码流兼容模式：${mode.localizedLabel(appLanguage)}（重新选台生效）", "Stream mode: ${mode.localizedLabel(appLanguage)} (next tune)"),
                        )
                    },
                    onSelectPlaylistInterval = { iv ->
                        autoUpdatePlaylist = iv
                        Prefs.setAutoUpdatePlaylist(context, iv)
                    },
                    onSelectEpgInterval = { iv ->
                        autoUpdateEpg = iv
                        Prefs.setAutoUpdateEpg(context, iv)
                    },
                    onSelectRemoteUpDown = { habit ->
                        val chKeys = RemoteBindings.deriveChannelKeysEnabled(remoteCbs.remoteBindings)
                        val updated = RemoteBindings.applyUpDownHabit(remoteCbs.remoteBindings, habit, chKeys)
                        Prefs.setRemoteUpDown(context, habit)
                        remoteCbs.onBindingsChanged(updated)
                    },
                    onSelectRemoteOk = { habit ->
                        var updated = RemoteBindings.applyOkHabit(remoteCbs.remoteBindings, habit)
                        val hasSettingsKey = updated.firstOrNull { it.action == RemoteAction.OPEN_SETTINGS }
                            ?.let { it.shortPressKeycodes.isNotEmpty() || it.longPressKeycodes.isNotEmpty() } == true
                        if (habit == RemoteHabits.Ok.OPEN_DRAWER && !hasSettingsKey) {
                            updated = RemoteBindings.bind(
                                updated,
                                RemoteAction.OPEN_SETTINGS,
                                RemoteBindings.KEY_DPAD_CENTER,
                                longPress = true,
                            )
                            notifySettings(
                                AppStrings.tr(
                                    appLanguage,
                                    "已自动绑定 [长按 OK] 打开设置（也可按菜单键）",
                                    "Bound [Long OK] to Settings (or press Menu)",
                                ),
                            )
                        }
                        Prefs.setRemoteOk(context, habit)
                        remoteCbs.onBindingsChanged(updated)
                    },
                    onSelectRemoteDigits = { habit ->
                        Prefs.setRemoteDigits(context, habit)
                        remoteHabits = remoteHabits.copy(digits = habit)
                        remoteCbs.onRemoteSettingsChanged(remoteHabits)
                    },
                    onSourceConfigClick = { uiController.openSettingsPicker("web_qr") },
                    onSwitchSource = { src -> switchToSource(src, closeSettingsAfter = true) },
                    onToggleSourceEnabled = { id ->
                        val target = sources.firstOrNull { it.id == id }
                        if (target != null) {
                            val visibleCount = sources.count { it.enabled }
                            if (target.enabled && visibleCount <= 1) {
                                notifySettings(
                                    AppStrings.tr(appLanguage, "至少保留 1 个在选台列表显示的播放源", "Keep at least 1 visible source"),
                                )
                            } else {
                                scope.launch {
                                    val nowEnabled = withContext(Dispatchers.IO) {
                                        SourceStore.withCatalogLock(context) {
                                            val latest = Prefs.getSources(context)
                                            val updated = PlaylistSources.toggleEnabled(latest, id)
                                            Prefs.saveSources(context, updated, Prefs.getActiveSourceId(context))
                                            Prefs.getSources(context).firstOrNull { it.id == id }?.enabled == true
                                        }
                                    }
                                    sources = Prefs.getSources(context)
                                    notifySettings(
                                        if (nowEnabled) {
                                            AppStrings.tr(appLanguage, "已在选台列表显示「${target.name}」", "Showing \"${target.name}\" in drawer")
                                        } else {
                                            AppStrings.tr(appLanguage, "已在选台列表隐藏「${target.name}」", "Hidden \"${target.name}\" in drawer")
                                        },
                                    )
                                }
                            }
                        }
                    },
                    onSelectGlobalUserAgent = { ua ->
                        Prefs.setGlobalUserAgent(context, ua)
                        globalUserAgent = ua
                        val label = ua.ifBlank { AppStrings.tr(appLanguage, "自动", "Auto") }
                        notifySettings(
                            AppStrings.tr(appLanguage, "全局 User-Agent：$label（下次切台生效）", "Global User-Agent: $label (next tune)"),
                        )
                    },
                    onClearGlobalCustomHeaders = {
                        Prefs.setGlobalCustomHeaders(context, "")
                        globalCustomHeaders = ""
                        notifySettings(AppStrings.tr(appLanguage, "已清空全部全局自定义 Header", "Cleared global custom headers"))
                    },
                    onSaveManualSource = { editingId, rawName, rawUrl, rawEpg ->
                        val url = rawUrl.trim()
                        val epg = rawEpg.trim()
                        if (url.isNotBlank()) {
                            val existing = if (editingId != null) sources.firstOrNull { it.id == editingId } else null
                            val finalName = rawName.trim().ifBlank {
                                existing?.name ?: PlaylistSources.defaultNameForUrl(url, sources.size + 1)
                            }
                            val savedItem = existing?.copy(
                                name = finalName,
                                url = url,
                                epgUrl = epg,
                            ) ?: PlaylistSource(
                                id = PlaylistSources.newId(url, sources.map { it.id }.toSet()),
                                name = finalName,
                                url = url,
                                epgUrl = epg,
                                enabled = true,
                            )
                            switchToSource(savedItem, closeSettingsAfter = false)
                        }
                    },
                    onDeleteSource = { id ->
                        if (sources.size <= 1) {
                            notifySettings(AppStrings.tr(appLanguage, "至少保留 1 个播放源", "Keep at least 1 playlist source"))
                        } else {
                            val targetName = sources.firstOrNull { it.id == id }?.name ?: id
                            var updated = PlaylistSources.remove(sources, id)
                            if (updated.none { it.enabled } && updated.isNotEmpty()) {
                                updated = updated.mapIndexed { idx, s -> if (idx == 0) s.copy(enabled = true) else s }
                            }
                            val removedActive = activeSourceId == id
                            val nextActive = if (removedActive) {
                                updated.firstOrNull { it.enabled } ?: updated.firstOrNull()
                            } else {
                                updated.firstOrNull { it.id == activeSourceId }
                            }
                            if (removedActive && nextActive != null) {
                                switchToSource(nextActive, closeSettingsAfter = false, removeId = id)
                            } else {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        SourceStore.withCatalogLock(context) {
                                            val latest = Prefs.getSources(context)
                                            var nextList = PlaylistSources.remove(latest, id)
                                            if (nextList.none { it.enabled } && nextList.isNotEmpty()) {
                                                nextList = nextList.mapIndexed { idx, s -> if (idx == 0) s.copy(enabled = true) else s }
                                            }
                                            Prefs.saveSources(context, nextList, Prefs.getActiveSourceId(context))
                                        }
                                    }
                                    sources = Prefs.getSources(context)
                                    notifySettings(AppStrings.tr(appLanguage, "已删除播放源「$targetName」", "Deleted \"$targetName\""))
                                }
                            }
                        }
                    },
                    onSaveGlobalCustomHeaders = { raw ->
                        val normalized = PlaylistSources.formatCustomHeaders(PlaylistSources.parseCustomHeaders(raw))
                        Prefs.setGlobalCustomHeaders(context, normalized)
                        globalCustomHeaders = normalized
                        val count = PlaylistSources.parseCustomHeaders(normalized).size
                        notifySettings(
                            if (count == 0) {
                                AppStrings.tr(appLanguage, "已清空全部全局自定义 Header", "Cleared global custom headers")
                            } else {
                                AppStrings.tr(appLanguage, "已保存 $count 条全局自定义 Header", "Saved $count global custom headers")
                            },
                        )
                    },
                    onQualityMenuClick = { uiController.openQualityDialog(playingGroupIndex) },
                    onToggleAutoCheckUpdate = { enabled ->
                        autoCheckUpdate = enabled
                        Prefs.setAutoCheckUpdateEnabled(context, enabled)
                        notifySettings(
                            if (enabled) AppStrings.tr(appLanguage, "已开启启动时自动检查更新", "Auto-check updates enabled")
                            else AppStrings.tr(appLanguage, "已关闭启动时自动检查更新", "Auto-check updates disabled")
                        )
                    },
                    onCheckUpdateClick = {
                        val cur = inlineUpdateState
                        if (cur !is InlineUpdateState.Checking && cur !is InlineUpdateState.Downloading) {
                            updateJob?.cancel()
                            inlineUpdateState = InlineUpdateState.Checking
                            updateJob = scope.launch {
                                val info = runCatching { UpdateChecker.checkUpdateAndGetInfo(context) }.getOrNull()
                                inlineUpdateState = when {
                                    info == null -> InlineUpdateState.Failed(
                                        messageZh = "检查更新失败，请检查网络连接",
                                        messageEn = "Update check failed. Please check your network.",
                                    )
                                    info.hasUpdate -> InlineUpdateState.Available(info)
                                    else -> InlineUpdateState.UpToDate(info.latestTag)
                                }
                            }
                        }
                    },
                    onDownloadUpdateClick = {
                        val info = when (val cur = inlineUpdateState) {
                            is InlineUpdateState.Available -> cur.info
                            is InlineUpdateState.Failed -> cur.info
                            else -> null
                        }
                        if (info != null && inlineUpdateState !is InlineUpdateState.Downloading) {
                            updateJob?.cancel()
                            inlineUpdateState = InlineUpdateState.Downloading(info, 0)
                            updateJob = scope.launch {
                                var lastPct = 0
                                val file = runCatching {
                                    ApkDownloader.downloadWithProgress(context, info.downloadUrl) { progress ->
                                        val pct = (progress.progress * 100f).toInt().coerceIn(0, 100)
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            scope.launch(Dispatchers.Main) {
                                                if (inlineUpdateState is InlineUpdateState.Downloading) {
                                                    inlineUpdateState = InlineUpdateState.Downloading(info, pct)
                                                }
                                            }
                                        }
                                    }
                                }.getOrNull()
                                if (file != null) {
                                    inlineUpdateState = InlineUpdateState.Available(info)
                                    if (!ApkDownloader.installApk(context, file)) {
                                        inlineUpdateState = InlineUpdateState.Failed(
                                            messageZh = "调起系统安装器失败，请检查安装未知应用权限",
                                            messageEn = "Failed to launch installer. Check unknown-sources permission.",
                                            info = info,
                                        )
                                    }
                                } else {
                                    inlineUpdateState = InlineUpdateState.Failed(
                                        messageZh = "安装包下载失败，请稍后重试",
                                        messageEn = "Download failed. Please retry.",
                                        info = info,
                                    )
                                }
                            }
                        }
                    },
                    onOpenRecent = { uiController.openRecentDialog() },
                    onRefreshLogos = {
                        notifySettings(AppStrings.tr(appLanguage, "正在刷新当前组台标…", "Refreshing logos…"))
                        scope.launch {
                            LogoLoader.refreshGroup(context, filteredChannels, LogoLoader.CANONICAL_WIDTH_PX, LogoLoader.CANONICAL_HEIGHT_PX)
                            logoCacheTick++
                            notifySettings(AppStrings.tr(appLanguage, "已刷新当前组台标", "Logos refreshed"))
                        }
                    },
                    onClearLogoCache = {
                        notifySettings(AppStrings.tr(appLanguage, "正在清理台标缓存…", "Clearing logo cache…"))
                        scope.launch {
                            LogoLoader.clearAll(context)
                            logoCacheTick++
                            notifySettings(AppStrings.tr(appLanguage, "台标缓存已清理", "Logo cache cleared"))
                        }
                    },
                    onToggleLogoPrefetch = { enabled ->
                        logoPrefetchEnabled = enabled
                        Prefs.setLogoPrefetchEnabled(context, enabled)
                    },
                    onToggleLogoLoad = { enabled ->
                        logoLoadEnabled = enabled
                        Prefs.setLogoLoadEnabled(context, enabled)
                        LogoLoader.setLogoLoadEnabledRuntime(enabled)
                        if (!enabled) LogoLoader.clearMemory()
                    },
                    onToggleZapPreconnect = {
                        val next = !zapPreconnectEnabled
                        Prefs.setZapPreconnectEnabled(context, next)
                        zapPreconnectEnabled = next
                        if (!next) ZapPreconnect.cancel()
                    },
                    onToggleMulticastPrewarm = {
                        val next = !multicastPrewarmEnabled
                        Prefs.setMulticastPrewarmEnabled(context, next)
                        multicastPrewarmEnabled = next
                        if (!next) MulticastPrewarm.cancel()
                    },
                    onAudioTrackClick = {
                        if (!AudioTrackUi.canSelect(audioTracks)) {
                            notifySettings(
                                if (audioTracks.isEmpty()) {
                                    AppStrings.tr(appLanguage, "当前频道没有音轨", "No audio tracks")
                                } else {
                                    AppStrings.tr(appLanguage, "当前频道只有 1 条音轨", "Only 1 audio track")
                                },
                            )
                        } else {
                            uiController.openAudioDialog()
                        }
                    },
                    onToggleRemoteChannelKeys = {
                        val next = !RemoteBindings.deriveChannelKeysEnabled(remoteCbs.remoteBindings)
                        val updated = RemoteBindings.applyChannelKeysHabit(remoteCbs.remoteBindings, next)
                        Prefs.setRemoteChannelKeys(context, next)
                        remoteCbs.onBindingsChanged(updated)
                    },
                    onStartCapture = { action, longPress -> uiController.startCapture(action, longPress) },
                    onClearBinding = { action, longPress ->
                        val updated = RemoteBindings.clearBinding(remoteCbs.remoteBindings, action, longPress)
                        remoteCbs.onBindingsChanged(updated)
                        uiController.cancelCapture()
                        val modeLabel = if (longPress) {
                            AppStrings.tr(appLanguage, "长按", "long press")
                        } else {
                            AppStrings.tr(appLanguage, "短按", "short press")
                        }
                        notifySettings(
                            AppStrings.tr(appLanguage, "已清除「${action.localizedLabel(appLanguage)}」$modeLabel 绑定", "Cleared \"${action.localizedLabel(appLanguage)}\" ($modeLabel)"),
                        )
                    },
                    onCancelCapture = { uiController.cancelCapture() },
                    onResetRemoteBindings = {
                        Prefs.resetRemoteSettings(context)
                        remoteHabits = RemoteHabits.DEFAULT
                        remoteCbs.onRemoteSettingsChanged(remoteHabits)
                        remoteCbs.onBindingsChanged(RemoteBindings.DEFAULT)
                        uiController.cancelCapture()
                        notifySettings(AppStrings.tr(appLanguage, "已恢复默认遥控配置", "Restored default remote bindings"))
                    },
                    onResetCustomBindings = {
                        val upDown = RemoteBindings.deriveUpDownHabit(remoteCbs.remoteBindings)
                        val ok = RemoteBindings.deriveOkHabit(remoteCbs.remoteBindings)
                        val chKeys = RemoteBindings.deriveChannelKeysEnabled(remoteCbs.remoteBindings)
                        var updated = RemoteBindings.applyUpDownHabit(RemoteBindings.DEFAULT, upDown, chKeys)
                        updated = RemoteBindings.applyOkHabit(updated, ok)
                        remoteCbs.onBindingsChanged(updated)
                        uiController.cancelCapture()
                        notifySettings(AppStrings.tr(appLanguage, "已重置自定义按键（保留快捷习惯）", "Reset custom keys (habits kept)"))
                    },
                    onRefreshPlaylistNow = {
                        notifySettings(AppStrings.tr(appLanguage, "正在刷新播放列表…", "Refreshing playlist…"))
                        AutoUpdateScheduler.refreshNow(context, playlist = true, epg = false)
                    },
                    onRefreshEpgNow = {
                        notifySettings(AppStrings.tr(appLanguage, "正在刷新 EPG…", "Refreshing EPG…"))
                        requestManualEpg()
                    },
                    onToggleAutoStart = { enabled ->
                        autoStartOnBoot = enabled
                        Prefs.setAutoStartOnBoot(context, enabled)
                    },
                    onToggleResumeLast = { enabled ->
                        resumeLastChannel = enabled
                        Prefs.setResumeLastChannel(context, enabled)
                    },
                    onToggleHomePip = { enabled ->
                        homePipEnabled = enabled
                        Prefs.setHomePipEnabled(context, enabled)
                    },
                    onToggleDoubleBackExit = { enabled ->
                        doubleBackExitEnabled = enabled
                        Prefs.setDoubleBackExitEnabled(context, enabled)
                    },
                    onSelectIpStackPreference = { pref ->
                        ipStackPreference = pref
                        Prefs.setIpStackPreference(context, pref)
                        notifySettings(
                            AppStrings.tr(
                                appLanguage,
                                "网络协议栈已切换为「${if (pref == IpStackPreference.IPV6_FIRST) "IPv6 优先" else "IPv4 优先"}」（支持自动回退）",
                                "Network stack: ${if (pref == IpStackPreference.IPV6_FIRST) "IPv6 first" else "IPv4 first"} (with fallback)",
                            ),
                        )
                    },
                    onSelectDnsMode = { mode ->
                        dnsMode = mode
                        Prefs.setDnsMode(context, mode)
                        notifySettings(
                            AppStrings.tr(
                                appLanguage,
                                "DNS 解析模式：${mode.shortLabel(appLanguage)}",
                                "DNS Mode: ${mode.shortLabel(appLanguage)}",
                            ),
                        )
                    },
                    onSelectEpgOffsetMinutes = { mins ->
                        epgOffsetMinutes = mins
                        Prefs.setEpgOffsetMinutes(context, mins)
                        notifySettings(
                            AppStrings.tr(
                                appLanguage,
                                "EPG 时区偏移已调整并立即生效",
                                "EPG timezone offset updated",
                            ),
                        )
                    },
                    onSelectChannelDecoderOverride = { mode ->
                        val ch = currentChannel ?: selectedLiveNow()
                        val key = resolveChannelDecoderKey(ch)
                        if (key.isNotBlank()) {
                            Prefs.setChannelDecoderOverride(context, key, mode)
                            channelDecoderVersion++
                            val wantSoft = Prefs.resolveEffectiveSoftVideo(videoDecoderMode, mode)
                            if (player != null && playerUsesSoftVideo != wantSoft && rebuildState[0] != null) {
                                rebuildPlayer(wantSoft)
                            }
                            notifySettings(
                                AppStrings.tr(appLanguage, "已保存本频道解码偏好并应用", "Saved channel decoder preference"),
                            )
                        }
                    },
                    onToggleAutoFrameRate = { enabled ->
                        autoFrameRateEnabled = enabled
                        Prefs.setAutoFrameRateEnabled(context, enabled)
                    },
                    onSelectAudioPassthroughMode = { mode ->
                        pcmFallback = false
                        Prefs.setAudioPassthroughMode(context, mode)
                        audioPassthroughMode = mode
                        syncAudioProcessorConfig()
                        if (player != null) {
                            rebuildPlayer(playerUsesSoftVideo)
                        }
                        notifySettings(
                            AppStrings.tr(
                                appLanguage,
                                "音频直通：${mode.localizedLabel(appLanguage)}",
                                "Audio passthrough: ${mode.localizedLabel(appLanguage)}",
                            ),
                        )
                    },
                    onSelectAudioDecoderMode = { mode ->
                        Prefs.setAudioDecoderMode(context, mode)
                        audioDecoderMode = mode
                        syncAudioProcessorConfig()
                        if (player != null) {
                            rebuildPlayer(playerUsesSoftVideo)
                        }
                        notifySettings(
                            AppStrings.tr(
                                appLanguage,
                                "音频解码：${mode.localizedLabel(appLanguage)}",
                                "Audio decoder: ${mode.localizedLabel(appLanguage)}",
                            ),
                        )
                    },
                    onSelectAudioBoostPct = { pct ->
                        val prevActive = audioProcessor.currentDelayMs() != 0 || audioProcessor.currentBoostPct() != AudioPcmMath.DEFAULT_BOOST_PCT
                        Prefs.setAudioBoostPct(context, pct)
                        val nextActive = Prefs.getAudioDelayMs(context, audioOutputRoute) != 0 || pct != AudioPcmMath.DEFAULT_BOOST_PCT
                        val p = player
                        val canSeekFlush = p != null && (catchupRequest != null || p.isCurrentMediaItemSeekable)
                        val activeToggled = prevActive != nextActive
                        syncAudioProcessorConfig(streamWillFlush = canSeekFlush && activeToggled)
                        if (p != null && activeToggled) {
                            if (canSeekFlush) {
                                runCatching {
                                    if (catchupRequest != null) p.seekTo(p.currentPosition) else p.seekToDefaultPosition()
                                }
                            } else {
                                rebuildPlayer(playerUsesSoftVideo)
                            }
                        }
                        notifySettings(
                            AppStrings.tr(appLanguage, "音量增益已调整为 $pct%", "Audio volume boost: $pct%"),
                        )
                    },
                    onSelectAudioDelayMs = { delay ->
                        val prevDelay = audioProcessor.currentDelayMs()
                        val prevActive = prevDelay != 0 || audioProcessor.currentBoostPct() != AudioPcmMath.DEFAULT_BOOST_PCT
                        Prefs.setAudioDelayMs(context, audioOutputRoute, delay)
                        val nextActive = delay != 0 || audioProcessor.currentBoostPct() != AudioPcmMath.DEFAULT_BOOST_PCT
                        val p = player
                        val canSeekFlush = p != null && (catchupRequest != null || p.isCurrentMediaItemSeekable)
                        val activeToggled = prevActive != nextActive
                        val delayChanged = prevDelay != delay
                        if (p != null && (activeToggled || delayChanged)) {
                            if (canSeekFlush) {
                                syncAudioProcessorConfig(streamWillFlush = true)
                                runCatching {
                                    if (catchupRequest != null) p.seekTo(p.currentPosition) else p.seekToDefaultPosition()
                                }
                            } else if (activeToggled) {
                                syncAudioProcessorConfig(streamWillFlush = true)
                                rebuildPlayer(playerUsesSoftVideo)
                            } else {
                                // 不可 seek 的直播流上仅按增量修补，不累加偏移且不中断画面
                                syncAudioProcessorConfig(streamWillFlush = false)
                            }
                        } else {
                            syncAudioProcessorConfig(streamWillFlush = false)
                        }
                        notifySettings(
                            AppStrings.tr(
                                appLanguage,
                                "${audioOutputRoute.localizedLabel(appLanguage)}延迟：$delay ms",
                                "${audioOutputRoute.localizedLabel(appLanguage)} delay: $delay ms",
                            ),
                        )
                    },
                    onSelectEpgRetentionDays = { days ->
                        epgRetentionDays = days
                        Prefs.setEpgRetentionDays(context, days)
                    },
                    onToggleEpgOnPlaylistChange = { enabled ->
                        epgUpdateOnPlaylistChange = enabled
                        Prefs.setEpgUpdateOnPlaylistChange(context, enabled)
                    },
                    onSelectUiTransparencyPct = { pct ->
                        uiTransparencyPct = pct
                        Prefs.setUiTransparencyPct(context, pct)
                    },
                    onSelectInfoPanelTimeoutSec = { sec ->
                        infoPanelTimeoutSec = sec
                        Prefs.setInfoPanelTimeoutSec(context, sec)
                    },
                    onToggleShowInfoOnZap = { enabled ->
                        showInfoOnZap = enabled
                        Prefs.setShowInfoOnZap(context, enabled)
                    },
                    onToggleShowClock = { enabled ->
                        showClockInPlayer = enabled
                        Prefs.setShowClockInPlayer(context, enabled)
                    },
                    onToggleShowExactResolution = { enabled ->
                        showExactResolution = enabled
                        Prefs.setShowExactResolution(context, enabled)
                    },
                    onToggleShowFavoritesGroup = { enabled ->
                        showFavoritesGroup = enabled
                        Prefs.setShowFavoritesGroup(context, enabled)
                    },
                    onToggleShowAllGroup = { enabled ->
                        showAllChannelsGroup = enabled
                        Prefs.setShowAllChannelsGroup(context, enabled)
                    },
                    onSelectVideoDecoderMode = { mode ->
                        videoDecoderMode = mode
                        Prefs.setVideoDecoderMode(context, mode)
                        notifySettings(AppStrings.tr(appLanguage, "解码器设置将在下次换台生效", "Decoder change applies on next zap"))
                    },
                    onCycleGlobalAspectMode = {
                        val next = videoAspectMode.next()
                        videoAspectMode = next
                        Prefs.setVideoAspectMode(context, next)
                        channelAspectVersion++
                        notifySettings(
                            AppStrings.tr(
                                appLanguage,
                                "全局默认画面比例：${next.localizedLabel(appLanguage)}",
                                "Default aspect ratio: ${next.localizedLabel(appLanguage)}",
                            )
                        )
                    },
                    onTogglePerfHud = { enabled ->
                        perfHudEnabled = enabled
                        Prefs.setPerfHudEnabled(context, enabled)
                    },
                    onToggleRebuild4kZap = { enabled ->
                        rebuildOn4kZap = enabled
                        Prefs.setRebuildOn4kZap(context, enabled)
                    },
                    onToggleDefaultSubtitles = { enabled ->
                        defaultSubtitlesEnabled = enabled
                        Prefs.setDefaultSubtitlesEnabled(context, enabled)
                    },
                    onSelectSubtitlePreferredLang = { langCode ->
                        subtitlePreferredLang = langCode
                        Prefs.setSubtitlePreferredLang(context, langCode)
                    },
                    onUpdateSourceGroupConfig = { sourceId, cfg ->
                        Prefs.saveSourceGroupConfig(context, sourceId, cfg)
                        groupConfigsVersion++
                    },
                    onWebStateSynced = {
                        val nextLang = Prefs.getAppLanguage(context)
                        if (nextLang != appLanguage) {
                            appLanguage = nextLang
                            AppStrings.set(nextLang)
                        }
                        sources = Prefs.getSources(context)
                        activeSourceId = Prefs.getActiveSourceId(context)
                        globalUserAgent = Prefs.getGlobalUserAgent(context)
                        globalCustomHeaders = Prefs.getGlobalCustomHeaders(context)
                        uiScale = Prefs.getUiScale(context)
                        uiTransparencyPct = Prefs.getUiTransparencyPct(context)
                        infoPanelTimeoutSec = Prefs.getInfoPanelTimeoutSec(context)
                        showInfoOnZap = Prefs.isShowInfoOnZap(context)
                        showClockInPlayer = Prefs.isShowClockInPlayer(context)
                        showExactResolution = Prefs.isShowExactResolution(context)
                        showFavoritesGroup = Prefs.isShowFavoritesGroup(context)
                        showAllChannelsGroup = Prefs.isShowAllChannelsGroup(context)
                        infoOkMode = Prefs.getInfoOkMode(context)
                        playbackBufferMin = Prefs.getPlaybackBufferMin(context)
                        autoUpdatePlaylist = Prefs.getAutoUpdatePlaylist(context)
                        autoUpdateEpg = Prefs.getAutoUpdateEpg(context)
                        autoCheckUpdate = Prefs.isAutoCheckUpdateEnabled(context)
                        logoPrefetchEnabled = Prefs.isLogoPrefetchEnabled(context)
                        logoLoadEnabled = Prefs.isLogoLoadEnabled(context)
                        LogoLoader.setLogoLoadEnabledRuntime(logoLoadEnabled)
                        zapPreconnectEnabled = Prefs.getZapPreconnectEnabled(context)
                        multicastPrewarmEnabled = Prefs.getMulticastPrewarmEnabled(context)
                        jingcaiExperiment = JingcaiExperiment.parse(Prefs.getJingcaiExperiment(context))
                        videoAspectMode = Prefs.getVideoAspectMode(context)
                        perfHudEnabled = Prefs.isPerfHudEnabled(context)
                        webuiBackgroundEnabled = Prefs.isWebUiBackgroundEnabled(context)
                        favoriteUrls = Prefs.getFavoriteUrls(context)
                        ipStackPreference = Prefs.getIpStackPreference(context)
                        dnsMode = Prefs.getDnsMode(context)
                        epgOffsetMinutes = Prefs.getEpgOffsetMinutes(context)
                        autoFrameRateEnabled = Prefs.isAutoFrameRateEnabled(context)
                        syncAudioProcessorConfig()
                        channelDecoderVersion++
                        autoStartOnBoot = Prefs.isAutoStartOnBoot(context)
                        resumeLastChannel = Prefs.isResumeLastChannel(context)
                        homePipEnabled = Prefs.isHomePipEnabled(context)
                        doubleBackExitEnabled = Prefs.isDoubleBackExitEnabled(context)
                        epgRetentionDays = Prefs.getEpgRetentionDays(context)
                        epgUpdateOnPlaylistChange = Prefs.isEpgUpdateOnPlaylistChange(context)
                        videoDecoderMode = Prefs.getVideoDecoderMode(context)
                        rebuildOn4kZap = Prefs.isRebuildOn4kZap(context)
                        defaultSubtitlesEnabled = Prefs.isDefaultSubtitlesEnabled(context)
                        subtitlePreferredLang = Prefs.getSubtitlePreferredLang(context)
                        epgSourceConfigured = Prefs.getEpgSource(context).isNotBlank()
                        val newBindings = Prefs.getRemoteBindings(context)
                        remoteCbs.onBindingsChanged(newBindings)
                        val newHabits = Prefs.getRemoteSettings(context)
                        remoteHabits = newHabits
                        remoteCbs.onRemoteSettingsChanged(newHabits)
                        groupConfigsVersion++
                        notifySettings(AppStrings.tr(appLanguage, "已同步手机端配置", "Synced WebUI settings"))
                    },
                    onResetAllSettings = {
                        val prevVideoDec = videoDecoderMode
                        val prevAudioPt = audioPassthroughMode
                        val prevAudioDec = audioDecoderMode
                        Prefs.resetPreferencesToDefaults(context)
                        ZapPreconnect.cancel()
                        MulticastPrewarm.cancel()
                        val nextLang = Prefs.getAppLanguage(context)
                        appLanguage = nextLang
                        AppStrings.set(nextLang)
                        uiScale = Prefs.getUiScale(context)
                        uiTransparencyPct = Prefs.getUiTransparencyPct(context)
                        infoPanelTimeoutSec = Prefs.getInfoPanelTimeoutSec(context)
                        showInfoOnZap = Prefs.isShowInfoOnZap(context)
                        showClockInPlayer = Prefs.isShowClockInPlayer(context)
                        showExactResolution = Prefs.isShowExactResolution(context)
                        showFavoritesGroup = Prefs.isShowFavoritesGroup(context)
                        showAllChannelsGroup = Prefs.isShowAllChannelsGroup(context)
                        infoOkMode = Prefs.getInfoOkMode(context)
                        logoPrefetchEnabled = Prefs.isLogoPrefetchEnabled(context)
                        logoLoadEnabled = Prefs.isLogoLoadEnabled(context)
                        LogoLoader.setLogoLoadEnabledRuntime(logoLoadEnabled)
                        playbackBufferMin = Prefs.getPlaybackBufferMin(context)
                        zapPreconnectEnabled = Prefs.getZapPreconnectEnabled(context)
                        multicastPrewarmEnabled = Prefs.getMulticastPrewarmEnabled(context)
                        jingcaiExperiment = JingcaiExperiment.parse(Prefs.getJingcaiExperiment(context))
                        autoUpdatePlaylist = Prefs.getAutoUpdatePlaylist(context)
                        autoUpdateEpg = Prefs.getAutoUpdateEpg(context)
                        autoCheckUpdate = Prefs.isAutoCheckUpdateEnabled(context)
                        globalUserAgent = Prefs.getGlobalUserAgent(context)
                        globalCustomHeaders = Prefs.getGlobalCustomHeaders(context)
                        Prefs.clearAllChannelAspectOverrides(context)
                        videoAspectMode = Prefs.getVideoAspectMode(context)
                        perfHudEnabled = Prefs.isPerfHudEnabled(context)
                        webuiBackgroundEnabled = Prefs.isWebUiBackgroundEnabled(context)
                        LanWebServerManager.setEnabled(context, webuiBackgroundEnabled)
                        channelAspectVersion++
                        ipStackPreference = Prefs.getIpStackPreference(context)
                        dnsMode = Prefs.getDnsMode(context)
                        epgOffsetMinutes = Prefs.getEpgOffsetMinutes(context)
                        autoFrameRateEnabled = Prefs.isAutoFrameRateEnabled(context)
                        audioOnlyMode = false
                        applyAudioOnlyTrackSelection(player, false)
                        syncAudioProcessorConfig(streamWillFlush = true)
                        channelDecoderVersion++
                        autoStartOnBoot = Prefs.isAutoStartOnBoot(context)
                        resumeLastChannel = Prefs.isResumeLastChannel(context)
                        homePipEnabled = Prefs.isHomePipEnabled(context)
                        doubleBackExitEnabled = Prefs.isDoubleBackExitEnabled(context)
                        epgRetentionDays = Prefs.getEpgRetentionDays(context)
                        epgUpdateOnPlaylistChange = Prefs.isEpgUpdateOnPlaylistChange(context)
                        videoDecoderMode = Prefs.getVideoDecoderMode(context)
                        rebuildOn4kZap = Prefs.isRebuildOn4kZap(context)
                        defaultSubtitlesEnabled = Prefs.isDefaultSubtitlesEnabled(context)
                        subtitlePreferredLang = Prefs.getSubtitlePreferredLang(context)
                        epgSourceConfigured = Prefs.getEpgSource(context).isNotBlank()
                        remoteHabits = Prefs.getRemoteSettings(context)
                        remoteCbs.onRemoteSettingsChanged(remoteHabits)
                        remoteCbs.onBindingsChanged(Prefs.getRemoteBindings(context))
                        groupConfigsVersion++
                        if (prevVideoDec != videoDecoderMode || prevAudioPt != audioPassthroughMode || prevAudioDec != audioDecoderMode) {
                            rebuildPlayer(softVideo = videoDecoderMode.equals("SOFTWARE", ignoreCase = true))
                        }
                        notifySettings(AppStrings.tr(nextLang, "已还原全部默认设置", "Settings restored to defaults"))
                    },
                    onWebPushSource = { live, epg ->
                        sources = Prefs.getSources(context)
                        activeSourceId = Prefs.getActiveSourceId(context)
                        val existingIds = sources.map { it.id }.toSet()
                        val pushed = sources.firstOrNull { it.url == live }
                            ?: sources.firstOrNull { it.id == activeSourceId }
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
                        notifySettings(AppStrings.tr(appLanguage, "已接收手机推送播放源", "Received WebUI playlist"))
                    },
                    onWebPlayChannel = { targetUrl ->
                        val targetGroupIdx = ChannelGrouper.findGroupIndexByUrl(channelGroups, targetUrl)
                        if (targetGroupIdx != null) {
                            playGroupAuto(targetGroupIdx)
                            uiController.closeAll()
                        }
                    },
                    onRefreshSingleSource = { target ->
                        if (PlaylistSources.isLocalSourceUrl(target.url)) {
                            notifySettings(AppStrings.tr(appLanguage, "本地上传列表不支持在线更新", "Local uploaded playlist cannot be refreshed online"))
                        } else if (!refreshingSourceIds.add(target.id)) {
                            notifySettings(AppStrings.tr(appLanguage, "「${target.name}」正在更新中…", "\"${target.name}\" is already updating…"))
                        } else {
                            notifySettings(AppStrings.tr(appLanguage, "正在更新「${target.name}」…", "Updating \"${target.name}\"…"))
                            scope.launch {
                                try {
                                    val res = BackgroundSourceUpdater.refreshSingleSource(context, target)
                                    sources = Prefs.getSources(context)
                                    val msg = when {
                                        res.isLocal -> AppStrings.tr(appLanguage, "本地上传列表不支持在线更新", "Local uploaded playlist cannot be refreshed online")
                                        res.ok -> AppStrings.tr(
                                            appLanguage,
                                            "「${target.name}」已更新（共 ${res.channelCount} 个频道）",
                                            "\"${target.name}\" updated (${res.channelCount} channels)",
                                        )
                                        else -> AppStrings.tr(
                                            appLanguage,
                                            "「${target.name}」更新失败：${res.error ?: "网络异常"}",
                                            "Failed to update \"${target.name}\": ${res.error ?: "Network error"}",
                                        )
                                    }
                                    notifySettings(msg)
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                } finally {
                                    refreshingSourceIds.remove(target.id)
                                }
                            }
                        }
                    },
                    onToggleWebUiBackground = { enabled ->
                        webuiBackgroundEnabled = enabled
                        LanWebServerManager.setEnabled(context, enabled)
                        notifySettings(
                            if (enabled) AppStrings.tr(appLanguage, "后台局域网控制（WebUI）已常驻开启", "Background WebUI server enabled")
                            else AppStrings.tr(appLanguage, "后台局域网控制（WebUI）已关闭", "Background WebUI server disabled")
                        )
                    },
                    onSelectSleepTimerMinutes = { minutes ->
                        sleepTimerMinutes = minutes
                        if (minutes <= 0) {
                            sleepTimerEndMs = 0L
                            sleepTimerRemainingMs = 0L
                            notifySettings(AppStrings.tr(appLanguage, "已取消定时休眠", "Sleep timer off"))
                        } else {
                            val end = SystemClock.elapsedRealtime() + minutes * 60_000L
                            sleepTimerEndMs = end
                            sleepTimerRemainingMs = minutes * 60_000L
                            notifySettings(
                                AppStrings.tr(
                                    appLanguage,
                                    "已设置 ${minutes} 分钟后休眠关闭",
                                    "Sleep timer set for $minutes min",
                                )
                            )
                        }
                    },
                )
            }
        }

        // ── 进程级后台 WebUI 常驻绑定（REQ-U-04：进出设置不中断，手机随时遥控/电脑随时 /api/diag 调试） ──
        val currentSettingsActions = settingsActions()
        val lanPlaybackSnapRef = remember { java.util.concurrent.atomic.AtomicReference(LanWebServerManager.PlaybackStatusSnapshot()) }
        val activeSourceName = sources.firstOrNull { it.id == activeSourceId }?.name.orEmpty()
        val activeChannelTitle = playingGroup?.displayTitle ?: currentChannel?.title.orEmpty()
        val activeProgramTitle = catchupRequest?.programTitle
            ?: currentChannel?.let { nowProgramByUrl[it.url]?.title }.orEmpty()
        lanPlaybackSnapRef.set(
            LanWebServerManager.PlaybackStatusSnapshot(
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
            )
        )
        val latestLanActions = rememberUpdatedState(currentSettingsActions)
        val latestLanSwitchSource = rememberUpdatedState<(PlaylistSource) -> Unit>({ src ->
            switchToSource(src, closeSettingsAfter = false)
        })
        val latestLanRemoteControl = rememberUpdatedState<(String) -> Boolean>({ action ->
            val act = context as? Activity
            fun sendSyntheticKey(code: Int): Boolean {
                act ?: return false
                val now = SystemClock.uptimeMillis()
                act.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
                act.dispatchKeyEvent(KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, code, 0))
                return true
            }
            when (action) {
                "ch_up" -> {
                    val gs = channelGroups
                    if (gs.size >= 2) {
                        uiController.closeAll()
                        playGroupAuto((playingGroupIndex + 1) % gs.size)
                        true
                    } else false
                }
                "ch_down" -> {
                    val gs = channelGroups
                    if (gs.size >= 2) {
                        uiController.closeAll()
                        playGroupAuto((playingGroupIndex - 1 + gs.size) % gs.size)
                        true
                    } else false
                }
                "play_pause" -> {
                    val p = player
                    if (p != null) {
                        p.playWhenReady = !p.playWhenReady
                        true
                    } else false
                }
                "toggle_mute" -> {
                    val am = context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
                    am?.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_TOGGLE_MUTE,
                        android.media.AudioManager.FLAG_SHOW_UI,
                    )
                    am != null
                }
                "vol_up" -> {
                    val am = context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
                    am?.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_RAISE,
                        android.media.AudioManager.FLAG_SHOW_UI,
                    )
                    am != null
                }
                "vol_down" -> {
                    val am = context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
                    am?.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_LOWER,
                        android.media.AudioManager.FLAG_SHOW_UI,
                    )
                    am != null
                }
                "back_live" -> {
                    catchupRequest?.let { returnFromCatchupToLive(it) } ?: false
                }
                "seek_back" -> handleCatchupSeek(-10_000L)
                "seek_forward" -> handleCatchupSeek(10_000L)
                "open_drawer" -> {
                    if (uiController.isDrawerOpen) {
                        sidebarController.closeDrawer()
                        uiController.closeDrawer()
                    } else {
                        sidebarController.openDrawer()
                        uiController.openDrawer()
                    }
                    true
                }
                "open_info" -> {
                    if (uiController.isInfoCardVisible) uiController.hideInfoCard()
                    else uiController.showInfoCard(manual = true)
                    true
                }
                "open_settings" -> {
                    if (uiController.isSettingsOpen) uiController.closeSettings()
                    else uiController.openSettings()
                    true
                }
                "open_search" -> {
                    if (uiController.isSearchDialogOpen) uiController.closeSearchDialog()
                    else uiController.openSearchDialog()
                    true
                }
                "key_up" -> sendSyntheticKey(KeyEvent.KEYCODE_DPAD_UP)
                "key_down" -> sendSyntheticKey(KeyEvent.KEYCODE_DPAD_DOWN)
                "key_left" -> sendSyntheticKey(KeyEvent.KEYCODE_DPAD_LEFT)
                "key_right" -> sendSyntheticKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                "key_ok" -> sendSyntheticKey(KeyEvent.KEYCODE_DPAD_CENTER)
                "key_back" -> sendSyntheticKey(KeyEvent.KEYCODE_BACK)
                "key_menu" -> sendSyntheticKey(KeyEvent.KEYCODE_MENU)
                else -> false
            }
        })
        DisposableEffect(lifecycleOwner) {
            val callbacks = LanWebServerManager.Callbacks(
                onPush = { live, epg -> latestLanActions.value.onWebPushSource(live, epg) },
                onStateChanged = { latestLanActions.value.onWebStateSynced() },
                onSwitchAndPlay = { src -> latestLanSwitchSource.value(src) },
                onPlayChannelUrl = { channelUrl -> latestLanActions.value.onWebPlayChannel(channelUrl) },
                onRemoteControl = { action -> latestLanRemoteControl.value(action) },
                getPlaybackSnapshot = { lanPlaybackSnapRef.get() },
            )
            val lanObserver = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> LanWebServerManager.acquireForeground(context, lanWebOwner, callbacks)
                    Lifecycle.Event.ON_STOP -> LanWebServerManager.releaseForeground(lanWebOwner)
                    else -> Unit
                }
            }
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                LanWebServerManager.acquireForeground(context, lanWebOwner, callbacks)
            }
            lifecycleOwner.lifecycle.addObserver(lanObserver)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(lanObserver)
                LanWebServerManager.releaseForeground(lanWebOwner)
            }
        }

        if (audioOnlyMode && !playback.isInPipMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(ComposeColor(0xD90E131D), RoundedCornerShape(14.dp))
                    .border(1.dp, ComposeColor.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 28.dp, vertical = 18.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = playingGroup?.displayTitle ?: currentChannel?.title.orEmpty(),
                        style = TextStyle(
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ComposeColor(0xFFF3F6FA),
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = AppStrings.tr(appLanguage, "纯音频收听模式（视频解码已关闭）", "Audio-Only Mode (Video Decoding Disabled)"),
                        style = TextStyle(
                            fontSize = 13.5.sp,
                            color = ComposeColor(0xFF9EB4CC),
                        ),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        text = AppStrings.tr(appLanguage, "按 OK 打开底部快捷栏即可恢复画面", "Press OK and toggle Audio Only to restore video"),
                        style = TextStyle(
                            fontSize = 12.sp,
                            color = ComposeColor(0xFF7D8FA8),
                        ),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }

        PlayerSettingsLayer(settingsState) { currentSettingsActions }

        AudioTrackDialog(
            visible = audioDialogOpen,
            items = AudioTrackUi.buildItems(audioTracks, audioOverrideGroup, audioOverrideTrack, appLanguage),
            hasAudio = audioTracks.isNotEmpty(),
            textScale = uiScale.textScale,
            onSelect = { item ->
                applyAudioOverride(item.groupIndex, item.trackIndex)
                uiController.closeAudioDialog()
                uiController.showInfoCard(focused = false, manual = true)
            },
            onClose = { uiController.closeAudioDialog() },
        )

        SubtitleTrackDialog(
            visible = subtitleDialogOpen && !playback.isInPipMode,
            items = SubtitleTrackUi.buildItems(subtitleTracks, subtitleDisabled, subtitleOverrideGroup, subtitleOverrideTrack, appLanguage),
            hasSubtitles = subtitleTracks.isNotEmpty(),
            textScale = uiScale.textScale,
            onSelect = { item ->
                applySubtitleOverride(item)
                uiController.closeSubtitleDialog()
                uiController.showInfoCard(focused = false, manual = true)
            },
            onClose = { uiController.closeSubtitleDialog() },
        )

        ChannelSearchDialog(
            visible = searchDialogOpen && !playback.isInPipMode,
            groups = channelGroups,
            lang = appLanguage,
            textScale = uiScale.textScale,
            currentGroupIndex = currentGroupIndex,
            uiTransparencyPct = uiTransparencyPct,
            onSelect = { result ->
                uiController.closeSearchDialog()
                playGroupAuto(result.groupIndex)
            },
            onClose = { uiController.closeSearchDialog() },
        )

        RecentChannelsDialog(
            visible = recentChannelsOpen,
            items = recentResolved,
            textScale = uiScale.textScale,
            onSelect = { index ->
                recentResolved.getOrNull(index)?.let { item ->
                    if (switchToRecent(item)) uiController.closeRecentDialog()
                }
            },
            onClear = {
                recentWriteJob?.cancel()
                recentWriteJob = null
                recentEntries = recentCache.clearAll(channelGroups.getOrNull(currentGroupIndex)?.key)
                Log.i("IQTV-RECENT", RecentDialogTags.clearedLog(recentEntries.size))
                Toast.makeText(context, AppStrings.tr(appLanguage, "已清空最近观看", "Cleared recent history"), Toast.LENGTH_SHORT).show()
            },
            onClose = { uiController.closeRecentDialog() },
        )

        QualitySelectorDialog(
            visible = qualityDialogOpen,
            channelTitle = qualityDialogGroup?.displayTitle.orEmpty(),
            variants = qualityVariants,
            textScale = uiScale.textScale,
            uiAlpha = Prefs.uiSurfaceAlpha(uiTransparencyPct),
            onSelect = { variantIndex ->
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
            onClose = { uiController.closeQualityDialog() },
        )

        // 底部信息卡
        val req = catchupRequest
        PlayerBannerLayer(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            val effectiveReqEnd = req?.let { if (it.isTimeshift) maxOf(it.endMillis, System.currentTimeMillis()) else it.endMillis }
            val catchupConfig = req?.let {
                CatchupConfiguration(it.startMillis, effectiveReqEnd ?: it.endMillis, catchupPositionMs)
            }
            val displayChannel = if (req != null) {
                allChannels.firstOrNull { it.url == req.liveUrl }
            } else currentChannel

            val bannerChannel = displayChannel?.let { ch ->
                val cleanTitle = channelGroups.getOrNull(playingGroupIndex)?.displayTitle
                    ?: EpgNormalize.displayName(ch.title)
                if (cleanTitle == ch.title) ch else ch.copy(title = cleanTitle)
            }
            val displayTitle = if (req != null) {
                if (req.isTimeshift) {
                    val behindSec = (((effectiveReqEnd ?: req.endMillis) - (req.startMillis + catchupPositionMs)).coerceAtLeast(0L)) / 1000L
                    val behindMin = behindSec / 60L
                    val behindRemSec = behindSec % 60L
                    val offsetText = "-%02d:%02d".format(behindMin, behindRemSec)
                    "${req.programTitle} ($offsetText)"
                } else {
                    "${req.programTitle} (${AppStrings.tr(appLanguage, "回看中", "Catchup")})"
                }
            } else {
                if (currentLive.retainedOutsideList) null else displayChannel?.let { nowProgramByUrl[it.url]?.title }
            }
            val displayProgress = if (req != null || currentLive.retainedOutsideList) null else {
                displayChannel?.let { nowProgramByUrl[it.url]?.progress }
            }
            val displayNumber = if (req != null) {
                val idx = channelGroups.indexOfFirst { g -> g.variants.any { it.channel.url == req.liveUrl } }
                if (idx >= 0) idx + 1 else 0
            } else currentLive.number

            val bannerProgram = if (req != null) null else bannerChannel?.let { nowProgramByUrl[it.url] }
            val bannerGroup = if (req != null) {
                channelGroups.firstOrNull { g -> g.variants.any { it.channel.url == req.liveUrl } }
            } else playingGroup

            // The channel badge describes the source. AFR and rendering diagnostics use output cadence.
            val sourceFps = remember(videoFormat) {
                videoFormat?.let { AvcFieldTiming.missingRate(it) ?: it.frameRate } ?: -1f
            }
            val fpsResolution = FrameRateEstimator.resolve(sourceFps, inferredFrameRate, fallback = -1f)

            ChannelInfoBanner(
                state = if (playback.isInPipMode) InfoCardPolicy.State.HIDDEN else infoCardState,
                manual = infoCardOverlay?.manual == true,
                seekOverlayVisible = isSeekOverlayVisible && !playback.isInPipMode,
                channel = bannerChannel,
                programTitle = displayTitle,
                nextProgramTitle = bannerProgram?.nextTitle,
                nextProgramStartMs = bannerProgram?.nextStartMillis ?: 0L,
                programProgress = displayProgress,
                channelNumber = displayNumber,
                videoFormat = videoFormat,
                frameRateFallback = fpsResolution.value,
                audioLabel = audioSummaryText,
                audioChannelCount = AudioTrackUi.selectedChannelCount(audioTracks, audioOverrideGroup, audioOverrideTrack),
                catchupConfiguration = catchupConfig,
                programStartMs = catchupConfig?.startMillis ?: (bannerProgram?.startMillis ?: 0L),
                programEndMs = catchupConfig?.endMillis ?: (bannerProgram?.endMillis ?: 0L),
                nowMillis = nowMillis,
                groupLabel = bannerGroup?.let { ChannelGrouper.displayGroupName(it) },
                recentCards = cardRecentItems,
                quickActions = cardQuickActions,
                focusIndex = infoCardFocusIndex,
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
                onFocusedChanged = { /* 单源状态已在 uiController，无需反向镜像 */ },
                uiScale = uiScale,
                uiAlpha = Prefs.uiSurfaceAlpha(uiTransparencyPct),
                showExactResolution = showExactResolution,
                animate = true,
                modifier = Modifier.fillMaxWidth(),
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

@Composable
private fun PlayerSettingsLayer(
    state: @Composable () -> SettingsUiState,
    actions: @Composable () -> SettingsActions,
) {
    SettingsDrawer(state = state(), actions = actions())
}

private fun buildPrefetchLogoUrls(channels: List<Channel>, currentIndex: Int): List<String> {
    if (channels.isEmpty()) return emptyList()
    val maxUrls = 120
    val out = ArrayList<String>(minOf(maxUrls, channels.size))
    val seen = HashSet<String>(minOf(maxUrls, channels.size))
    fun addAt(index: Int) {
        if (out.size >= maxUrls) return
        val url = channels.getOrNull(index)?.logoUrl?.trim().orEmpty()
        if (url.isNotBlank() && seen.add(url)) out.add(url)
    }
    addAt(currentIndex)
    for (delta in 1..8) {
        addAt(currentIndex - delta)
        addAt(currentIndex + delta)
    }
    for (i in 0 until minOf(60, channels.size)) addAt(i)
    return out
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
