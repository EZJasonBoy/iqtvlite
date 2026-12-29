package tv.iqtvlite.app

/**
 * t44（VerifyError 根修）：把 VideoPlayerScreen 的回调参数按职责聚合为 3 个对象，
 * 让顶层 Composable 的方法参数/寄存器数量显著下降，规避 API28 旧 ART 验证器溢出。
 * 仅为参数聚合，不改变任何回调语义。
 */

/** 播放动作回调。 */
data class PlaybackCallbacks(
    val setOnChannelStep: (((Int) -> Boolean)?) -> Unit = {},
    val setOnNumberJump: (((Int) -> Boolean)?) -> Unit = {},
    val setOnPlayLastChannel: ((() -> Boolean)?) -> Unit = {},
    val setOnCatchupSeek: (((Long) -> Boolean)?) -> Unit = {},
    val setOnReturnToLive: ((() -> Boolean)?) -> Unit = {},
    val onCatchupPlaybackChanged: (Boolean) -> Unit = {},
    val onBack: () -> Unit = {},
    val isPipSupported: Boolean = false,
    val isInPipMode: Boolean = false,
    val onEnterPip: () -> Unit = {},
    val pipPlayerView: androidx.media3.ui.PlayerView? = null,
    val pipContainerView: android.view.View? = null,
    val pipLabelView: android.widget.TextView? = null,
    val webViewStageView: WebViewStageView? = null,
    val onInAppPipActiveChanged: (Boolean) -> Unit = {},
    val setOnSwapPip: ((() -> Boolean)?) -> Unit = {},
    val setOnExitPip: ((() -> Unit)?) -> Unit = {},
    val digitMatchSelectedIndex: Int = 0,
    val setOnDigitMatchJump: (((Int) -> Boolean)?) -> Unit = {},
    val onChannelGroupsChanged: (List<ChannelGroup>) -> Unit = {},
    val onPlaybackErrorChanged: (PlaybackErrorScreenState?) -> Unit = {},
    val setOnPrepareDrawerOpen: ((() -> Unit)?) -> Unit = {},
    val setOnAfterDrawerClose: ((() -> Unit)?) -> Unit = {},
)

/** 信息卡（OK 打开 / FOCUSED 键分发）控制器。 */
data class InfoCardCallbacks(
    val setOpenInfoCardFromOkController: (((() -> Boolean)?) -> Unit) = {},
    val setInfoCardFocusedActionController: ((((InfoCardPolicy.FocusedKeyAction) -> Boolean)?) -> Unit) = {},
)

/** 遥控器全映射（偏好 / 绑定状态 / 捕获）。 */
data class RemoteCallbacks(
    val onRemoteSettingsChanged: (RemoteHabits.Settings) -> Unit = {},
    val remoteBindings: List<KeyBinding> = RemoteBindings.DEFAULT,
    val captureRequest: Pair<RemoteAction, Boolean>? = null,
    val onStartCapture: (RemoteAction, Boolean) -> Unit = { _, _ -> },
    val onCancelCapture: () -> Unit = {},
    val onBindingsChanged: (List<KeyBinding>) -> Unit = {},
)
