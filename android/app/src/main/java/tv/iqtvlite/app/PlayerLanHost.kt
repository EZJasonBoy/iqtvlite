package tv.iqtvlite.app

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicReference

internal class PlayerLanCallbacks(
    val onPushSource: (String, String) -> Unit,
    val onStateSynced: () -> Unit,
    val onPlayChannelUrl: (String) -> Unit,
    val onSwitchSource: (PlaylistSource) -> Unit,
    val onChannelStep: (Int) -> Boolean,
    val onTogglePlayPause: () -> Boolean,
    val onBackToLive: () -> Boolean,
    val onSeek: (Long) -> Boolean,
    val onPrepareDrawerOpen: () -> Unit = {},
    val onAfterDrawerClose: () -> Unit = {},
)

/**
 * 进程级后台 WebUI 局域网遥控与状态快照宿主（从 `VideoPlayerScreen` 拆出，降低大方法字节码体积）。
 */
@Composable
internal fun PlayerLanHost(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    lanWebOwner: Any,
    statusSnapshot: LanWebServerManager.PlaybackStatusSnapshot,
    uiController: PlayerUiController,
    sidebarController: SidebarController,
    callbacks: PlayerLanCallbacks,
) {
    val lanPlaybackSnapRef = remember { AtomicReference(LanWebServerManager.PlaybackStatusSnapshot()) }
    lanPlaybackSnapRef.set(statusSnapshot)

    val latestCallbacks = rememberUpdatedState(callbacks)
    val latestRemoteControl = rememberUpdatedState<(String) -> Boolean>({ action ->
        val cbs = latestCallbacks.value
        val act = context as? Activity
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        fun adjustMusicVolume(direction: Int): Boolean {
            audioManager?.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                direction,
                AudioManager.FLAG_SHOW_UI,
            )
            return audioManager != null
        }
        PlayerLanRemoteController.dispatch(
            action = action,
            actions = object : PlayerLanRemoteController.Actions {
                override fun channelUp(): Boolean = cbs.onChannelStep(1)
                override fun channelDown(): Boolean = cbs.onChannelStep(-1)
                override fun togglePlayPause(): Boolean = cbs.onTogglePlayPause()
                override fun toggleMute(): Boolean = adjustMusicVolume(AudioManager.ADJUST_TOGGLE_MUTE)
                override fun volumeUp(): Boolean = adjustMusicVolume(AudioManager.ADJUST_RAISE)
                override fun volumeDown(): Boolean = adjustMusicVolume(AudioManager.ADJUST_LOWER)
                override fun backToLive(): Boolean = cbs.onBackToLive()
                override fun seekBack(): Boolean = cbs.onSeek(-10_000L)
                override fun seekForward(): Boolean = cbs.onSeek(10_000L)
                override fun toggleDrawer(): Boolean {
                    if (uiController.isDrawerOpen) {
                        cbs.onAfterDrawerClose()
                        sidebarController.closeDrawer()
                        uiController.closeDrawer()
                    } else {
                        cbs.onPrepareDrawerOpen()
                        uiController.openDrawer()
                    }
                    return true
                }
                override fun toggleInfoCard(): Boolean {
                    if (uiController.isInfoCardVisible) uiController.hideInfoCard()
                    else uiController.showInfoCard(manual = true)
                    return true
                }
                override fun toggleSettings(): Boolean {
                    if (uiController.isSettingsOpen) uiController.closeSettings()
                    else uiController.openSettings()
                    return true
                }
                override fun toggleSearch(): Boolean {
                    if (uiController.isSearchDialogOpen) uiController.closeSearchDialog()
                    else uiController.openSearchDialog()
                    return true
                }
                override fun sendKey(keyCode: Int): Boolean {
                    act ?: return false
                    val now = SystemClock.uptimeMillis()
                    act.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
                    act.dispatchKeyEvent(KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, keyCode, 0))
                    return true
                }
            },
        )
    })

    DisposableEffect(lifecycleOwner) {
        val managerCallbacks = LanWebServerManager.Callbacks(
            onPush = { live, epg -> latestCallbacks.value.onPushSource(live, epg) },
            onStateChanged = { latestCallbacks.value.onStateSynced() },
            onSwitchAndPlay = { src -> latestCallbacks.value.onSwitchSource(src) },
            onPlayChannelUrl = { channelUrl -> latestCallbacks.value.onPlayChannelUrl(channelUrl) },
            onRemoteControl = { action -> latestRemoteControl.value(action) },
            getPlaybackSnapshot = { lanPlaybackSnapRef.get() },
        )
        val lanObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> LanWebServerManager.acquireForeground(context, lanWebOwner, managerCallbacks)
                Lifecycle.Event.ON_STOP -> LanWebServerManager.releaseForeground(lanWebOwner)
                else -> Unit
            }
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            LanWebServerManager.acquireForeground(context, lanWebOwner, managerCallbacks)
        }
        lifecycleOwner.lifecycle.addObserver(lanObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lanObserver)
            LanWebServerManager.releaseForeground(lanWebOwner)
        }
    }
}
