package tv.iqtvlite.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.launch

/**
 * 网页视频多清晰度原生选择弹窗（与换源/音轨/字幕保持同一曜石毛玻璃 TV 交互风格）。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun VideoQualityDialog(
    visible: Boolean,
    channelTitle: String,
    items: List<WebVideoQualityPolicy.DialogItem>,
    onSelect: (WebVideoQualityPolicy.DialogItem) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    textScale: Float = 1f,
    uiAlpha: Float = TvDesignTokens.ALPHA_MODAL,
) {
    val scrollState = rememberScrollState()
    val itemRequesters = remember(items.size) { List(items.size) { FocusRequester() } }

    SafeInitialFocus(active = visible && items.isNotEmpty(), items.size) {
        val selectedIdx = items.indexOfFirst { it.selected }.coerceAtLeast(0)
        itemRequesters.getOrNull(selectedIdx)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(140)) + scaleIn(tween(140), initialScale = 0.97f),
        exit = fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.97f),
        modifier = modifier.fillMaxSize(),
    ) {
        TvModalContainer(
            width = 440.dp,
            maxHeight = 480.dp,
            scrimAlpha = uiAlpha * 0.45f,
            panelAlpha = uiAlpha,
            modifier = Modifier.onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Back) {
                    onClose()
                    true
                } else false
            },
            panelModifier = Modifier
                .testTag("video_quality_dialog")
                .semantics { testTagsAsResourceId = true },
        ) {
            Text(
                text = tr("画质选择", "Video Quality"),
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = (22f * textScale).sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = TvDesignTokens.TextPrimary,
            )
            if (channelTitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = channelTitle,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = (14f * textScale).sp),
                    color = TvDesignTokens.TextSecondary,
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
            ) {
                items.forEachIndexed { index, item ->
                    VideoQualityOptionRow(
                        item = item,
                        currentSuffix = tr(" · 当前", " · Active"),
                        textScale = textScale,
                        tag = "video_quality_item_$index",
                        focusRequester = itemRequesters.getOrNull(index),
                        onClick = { onSelect(item) },
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoQualityOptionRow(
    item: WebVideoQualityPolicy.DialogItem,
    currentSuffix: String,
    textScale: Float,
    tag: String,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val bg = if (focused) BrandFocus.FocusBgColor else Color.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m }
            .bringIntoViewRequester(bringIntoView)
            .background(bg, TvDesignTokens.ShapeFlat)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) scope.launch { runCatching { bringIntoView.bringIntoView() } }
            }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (item.selected) "${item.title}$currentSuffix" else item.title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = (16f * textScale).sp,
                fontWeight = if (focused || item.selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (item.selected) TvDesignTokens.BrandLiteBlue else TvDesignTokens.TextPrimary,
            modifier = Modifier.weight(1f),
        )
        if (item.meta.isNotEmpty()) {
            Text(
                text = item.meta,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = (13.5f * textScale).sp),
                color = when {
                    item.selected -> TvDesignTokens.BrandLiteBlue
                    focused -> TvDesignTokens.TextPrimary
                    else -> TvDesignTokens.TextSecondary
                },
            )
        }
    }
}
