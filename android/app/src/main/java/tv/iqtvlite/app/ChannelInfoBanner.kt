package tv.iqtvlite.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Format
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

enum class InfoCardQuickActionId {
    SEARCH,
    SOURCE,
    VIDEO_QUALITY,
    TIMESHIFT,
    FAVORITE,
    ASPECT,
    AUDIO,
    AUDIO_ONLY,
    SUBTITLE,
    PIP,
    SETTINGS,
}

data class InfoCardQuickAction(
    val id: InfoCardQuickActionId,
    val label: String,
    val description: String = label,
    val active: Boolean = false,
)

/**
 * 双层式播放器底部信息卡：
 * 1. **换台轻量通透态**（`!manual && !focused`）：更通透深色底（0.64），整行铺满当前频道与节目进度，不展示最近观看与按钮；
 * 2. **确认主动控制台**（`manual || focused`）：稳定沉静不透明度（0.92），上方保持当前/下一节目双栏展示条，
 *    下方铺满一整行：最左竖排「最近观看」标签 + 6 个最近频道 + 右侧本台快捷控制（线路/画面比例/音轨/字幕/画中画/设置）。
 */
@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalComposeUiApi::class)
fun ChannelInfoBanner(
    state: InfoCardPolicy.State,
    manual: Boolean = false,
    seekOverlayVisible: Boolean,
    channel: Channel?,
    programTitle: String?,
    nextProgramTitle: String? = null,
    nextProgramStartMs: Long = 0L,
    channelNumber: Int = -1,
    programProgress: Float? = null,
    videoFormat: Format?,
    audioLabel: String? = null,
    audioChannelCount: Int = -1,
    videoBitrateFallback: Int = -1,
    frameRateFallback: Float = -1f,
    catchupConfiguration: CatchupConfiguration? = null,
    programStartMs: Long = 0L,
    programEndMs: Long = 0L,
    nowMillis: Long = System.currentTimeMillis(),
    groupLabel: String? = null,
    recentCards: List<RecentChannelUi> = emptyList(),
    quickActions: List<InfoCardQuickAction> = emptyList(),
    focusIndex: Int = 0,
    onMoveFocus: (Int) -> Unit = {},
    onSwitchRecent: (Int) -> Unit = {},
    onTriggerQuickAction: (InfoCardQuickActionId) -> Unit = {},
    onExitFocus: () -> Unit = {},
    onFocusedChanged: (Boolean) -> Unit = {},
    uiScale: UiScalePreset = UiScalePreset.DEFAULT,
    uiAlpha: Float = TvDesignTokens.ALPHA_INFO_CARD,
    showExactResolution: Boolean = false,
    showEpgInfo: Boolean = true,
    isWebPlayback: Boolean = false,
    webVideoSize: Pair<Int, Int>? = null,
    animate: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val tScale = uiScale.textScale
    val lScale = uiScale.logoScale
    val lang by AppStrings.langFlow.collectAsState()
    val visible = InfoCardPolicy.isVisible(state, seekOverlayVisible)
    val focused = state == InfoCardPolicy.State.FOCUSED
    val isActiveConsole = focused

    val containerAlpha = if (isActiveConsole) uiAlpha else (uiAlpha * 0.70f).coerceIn(0.40f, 0.72f)
    val containerColor = TvDesignTokens.SurfaceObsidian.copy(alpha = containerAlpha)

    val showRecent = isActiveConsole && recentCards.isNotEmpty()
    val visibleQuickActions = if (isActiveConsole) quickActions else emptyList()
    val showBottomRow = showRecent || visibleQuickActions.isNotEmpty()
    val showTwoStepPeek = !focused && manual && (recentCards.isNotEmpty() || quickActions.isNotEmpty())

    val recentSlotCount = if (showRecent) recentCards.size else 0
    val totalFocusSlots = recentSlotCount + visibleQuickActions.size
    val clampedFocusIndex = InfoCardPolicy.focusTargetIndex(focusIndex, totalFocusSlots)

    val focusManager = LocalFocusManager.current
    val requesters = remember(totalFocusSlots) { List(totalFocusSlots) { FocusRequester() } }

    var stripFocusIndex by remember { mutableStateOf(-1) }
    var wasFocused by remember { mutableStateOf(false) }
    var lastState by remember { mutableStateOf(state) }

    LaunchedEffect(state, focusIndex, recentSlotCount, totalFocusSlots) {
        when (InfoCardPolicy.focusRecoveryAction(state, totalFocusSlots)) {
            InfoCardPolicy.FocusRecovery.EXIT_FOCUS -> {
                wasFocused = false
                stripFocusIndex = -1
                onExitFocus()
            }
            InfoCardPolicy.FocusRecovery.REQUEST_FOCUS -> {
                val target = clampedFocusIndex
                if (target >= 0) {
                    stripFocusIndex = target
                    if (runCatching { requesters.getOrNull(target)?.requestFocus() }.isSuccess) {
                        wasFocused = true
                    } else {
                        repeat(4) {
                            withFrameNanos { }
                            if (runCatching { requesters.getOrNull(target)?.requestFocus() }.isSuccess) {
                                return@repeat
                            }
                        }
                    }
                }
                wasFocused = true
            }
            InfoCardPolicy.FocusRecovery.NONE -> {
                if (InfoCardPolicy.shouldClearFocusOnTransition(lastState, state) && wasFocused) {
                    runCatching { focusManager.clearFocus(force = true) }
                }
                stripFocusIndex = -1
                wasFocused = false
            }
        }
        lastState = state
    }

    LaunchedEffect(stripFocusIndex) {
        onFocusedChanged(InfoCardPolicy.aggregateNodeFocus(stripFocusIndex))
    }
    LaunchedEffect(state) {
        if (state == InfoCardPolicy.State.HIDDEN) onFocusedChanged(false)
    }

    val vf = videoFormat
    val frameRate = InfoCardPolicy.takePositive(vf?.frameRate ?: -1f, frameRateFallback)
    val colorInfo = vf?.colorInfo
    val compactBadgeList = if (isWebPlayback) {
        buildList {
            add("WEB")
            val w = webVideoSize?.first ?: 0
            val h = webVideoSize?.second ?: 0
            InfoCardPolicy.resolutionLabel(w, h, showExactResolution)?.let(::add)
        }
    } else {
        InfoCardPolicy.compactBadges(
            width = vf?.width ?: 0,
            height = vf?.height ?: 0,
            frameRate = frameRate ?: -1f,
            channelCount = audioChannelCount,
            colorTransfer = colorInfo?.colorTransfer ?: -1,
            hasHdrStaticInfo = colorInfo?.hdrStaticInfo != null,
            mime = vf?.sampleMimeType,
            codecs = vf?.codecs,
            exactResolution = showExactResolution,
        )
    }

    val programText = InfoCardPolicy.programTitleOrPlaceholder(programTitle, lang)
    val catchupCurrentTime = catchupConfiguration?.let { c ->
        InfoCardPolicy.catchupCurrentTimeLabel(c.startMillis, c.endMillis, c.positionMs)
    }.orEmpty()
    val programTime = InfoCardPolicy.programTimeLine(
        startMillis = programStartMs,
        endMillis = programEndMs,
        nowMillis = nowMillis,
        catchup = catchupConfiguration != null,
        lang = lang,
        catchupPositionMs = catchupConfiguration?.positionMs,
    )
    val smallMeta = InfoCardPolicy.groupLine(groupLabel)
    val unknownCh = if (lang == AppLang.EN) "Unknown Channel" else "未知频道"
    val titleWithNumber = if (channelNumber > 0) {
        "$channelNumber. ${channel?.title ?: unknownCh}"
    } else {
        channel?.title ?: unknownCh
    }

    // 修复 P0-9：catchupConfiguration.positionMs 已经是相对节目开头的毫秒数（0..duration）
    val progressValue: Float? = programProgress ?: catchupConfiguration?.let { c ->
        val duration = (c.endMillis - c.startMillis).toFloat()
        if (duration <= 0f) null else (c.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    }

    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("info_card")
                .semantics {
                    testTagsAsResourceId = true
                    contentDescription = "频道信息 ${if (channelNumber > 0) "$channelNumber " else ""}${channel?.title.orEmpty()}"
                }
                .background(containerColor, TvDesignTokens.ShapeFlat)
                .onPreviewKeyEvent { event ->
                    if (!focused) return@onPreviewKeyEvent false
                    val isConfirm = event.key == Key.DirectionCenter ||
                        event.key == Key.Enter ||
                        event.key == Key.NumPadEnter
                    // 确认键已在 KeyDown 处执行动作，成对 KeyUp 必须吞掉，防止落到底层 clickable 二次触发或穿透新弹窗。
                    if (event.type == KeyEventType.KeyUp && isConfirm) {
                        return@onPreviewKeyEvent true
                    }
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft -> { onMoveFocus(-1); true }
                        Key.DirectionRight -> { onMoveFocus(1); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            val slot = InfoCardPolicy.focusTargetIndex(focusIndex, totalFocusSlots)
                            if (slot in 0 until recentSlotCount) {
                                onSwitchRecent(slot)
                            } else if (slot >= recentSlotCount) {
                                visibleQuickActions.getOrNull(slot - recentSlotCount)?.let {
                                    onTriggerQuickAction(it.id)
                                }
                            }
                            true
                        }
                        Key.DirectionUp, Key.Back -> { onExitFocus(); true }
                        Key.DirectionDown -> true
                        else -> false
                    }
                }
        ) {
            // ── 第一层（通用，铺满下方）：大台标 + 频道名/分组 + 当前/下一节目双栏 + 右侧独立 Tag ──
            Box(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 28.dp,
                            end = 28.dp,
                            top = 9.dp,
                            bottom = if (showBottomRow) 8.dp else if (showTwoStepPeek) 18.dp else 13.dp,
                        )
                        .heightIn(min = (84f * maxOf(lScale, tScale)).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val mainLogoW = (132f * lScale).dp
                    val mainLogoH = (74f * lScale).dp
                Box(
                    modifier = Modifier.size(width = mainLogoW, height = mainLogoH),
                    contentAlignment = Alignment.Center,
                ) {
                    ChannelLogo(
                        logoUrl = channel?.logoUrl,
                        fallbackTitle = channel?.title ?: "",
                        modifier = Modifier
                            .size(width = mainLogoW, height = mainLogoH)
                            .testTag("info_card_logo"),
                        width = mainLogoW,
                        height = mainLogoH,
                    )
                }

                Spacer(modifier = Modifier.width(18.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Text(
                                text = titleWithNumber,
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    fontSize = (22f * tScale).sp,
                                    lineHeight = (26f * tScale).sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = TvDesignTokens.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .testTag("info_card_title"),
                            )
                            if (smallMeta.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(10.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .padding(bottom = 2.dp)
                                        .testTag("info_card_group"),
                                ) {
                                    Text(
                                        text = smallMeta,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = (12.5f * tScale).sp),
                                        color = TvDesignTokens.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("info_card_number"),
                                    )
                                }
                            } else {
                                Box(modifier = Modifier.testTag("info_card_group")) {
                                    Box(modifier = Modifier.testTag("info_card_number"))
                                }
                            }
                        }

                        if (compactBadgeList.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(14.dp))
                            val tagShape = remember { RoundedCornerShape(4.dp) }
                            val tagBg = Color.White.copy(alpha = 0.16f)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.testTag("info_card_badges"),
                            ) {
                                compactBadgeList.forEach { badge ->
                                    Box(
                                        modifier = Modifier
                                            .background(tagBg, tagShape)
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = badge,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontSize = (11.5f * tScale).sp,
                                                lineHeight = (14f * tScale).sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = Color(0xFFEAF0FA),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        } else {
                            Box(modifier = Modifier.testTag("info_card_badges"))
                        }
                    }

                    if (showEpgInfo || catchupConfiguration != null) {
                        Spacer(modifier = Modifier.height(6.dp))

                        val nextText = nextProgramTitle?.trim().takeIf { !it.isNullOrBlank() && catchupConfiguration == null }
                        val nextTimeText = InfoCardPolicy.formatClockTime(nextProgramStartMs)
                        val hasNextColumn = nextText != null

                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val currentColModifier = when {
                                hasNextColumn -> Modifier.weight(0.56f)
                                catchupConfiguration != null -> Modifier.fillMaxWidth()
                                else -> Modifier.fillMaxWidth(0.68f)
                            }
                            Column(modifier = currentColModifier) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = programText,
                                        style = MaterialTheme.typography.titleLarge.copy(
                                            fontSize = (16.5f * tScale).sp,
                                            lineHeight = (20f * tScale).sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = if (programTitle.isNullOrBlank()) {
                                            TvDesignTokens.TextMuted
                                        } else {
                                            Color(0xFFE4EAF4)
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .weight(1f, fill = false)
                                            .testTag("info_card_program"),
                                    )
                                    if (programTime.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(12.dp))
                                        if (catchupCurrentTime.isNotEmpty() && programTime.startsWith(catchupCurrentTime)) {
                                            val restTime = programTime.removePrefix(catchupCurrentTime)
                                            val styledTime = buildAnnotatedString {
                                                withStyle(
                                                    SpanStyle(
                                                        color = if (seekOverlayVisible) TvDesignTokens.BrandLiteBlue else TvDesignTokens.TextPrimary,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = (12.5f * tScale).sp,
                                                    )
                                                ) {
                                                    append(catchupCurrentTime)
                                                }
                                                append(restTime)
                                            }
                                            Text(
                                                text = styledTime,
                                                style = MaterialTheme.typography.labelMedium.copy(fontSize = (11.5f * tScale).sp),
                                                color = TvDesignTokens.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.testTag("info_card_program_time"),
                                            )
                                        } else {
                                            Text(
                                                text = programTime,
                                                style = MaterialTheme.typography.labelMedium.copy(fontSize = (11.5f * tScale).sp),
                                                color = TvDesignTokens.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.testTag("info_card_program_time"),
                                            )
                                        }
                                    } else {
                                        Box(modifier = Modifier.testTag("info_card_program_time"))
                                    }
                                }

                                if (progressValue != null) {
                                    Spacer(modifier = Modifier.height(5.dp))
                                    BannerProgressBar(
                                        progress = progressValue,
                                        modifier = Modifier.testTag("info_card_progress"),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.height(5.dp))
                                    Box(modifier = Modifier.height(3.dp).testTag("info_card_progress"))
                                }
                            }

                            if (nextText != null) {
                                Spacer(modifier = Modifier.width(14.dp))
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .height(26.dp)
                                        .background(Color.White.copy(alpha = 0.12f))
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(0.44f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = if (lang == AppLang.EN) "NEXT" else "下一节目",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = (11f * tScale).sp,
                                                lineHeight = (13f * tScale).sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            color = Color(0xFF8C9BB0),
                                            maxLines = 1,
                                        )
                                        if (nextTimeText.isNotEmpty()) {
                                            Text(
                                                text = nextTimeText,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = (11f * tScale).sp,
                                                    lineHeight = (13f * tScale).sp,
                                                ),
                                                color = TvDesignTokens.TextSecondary,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = nextText,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = (14.5f * tScale).sp,
                                            lineHeight = (19f * tScale).sp,
                                            fontWeight = FontWeight.Normal,
                                        ),
                                        color = Color(0xFFC5D0E0),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        Box(modifier = Modifier.testTag("info_card_program"))
                        Box(modifier = Modifier.testTag("info_card_program_time"))
                        Box(modifier = Modifier.testTag("info_card_progress"))
                    }
                }
                }

                // 两段式第 1 段动态宽折线引导：嵌入台标信息层最底边细条，不增加额外行高
                if (showTwoStepPeek) {
                    OkPeekCue(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 3.dp),
                    )
                }
            }

            // ── 第二层（展开/聚焦时显示）：最左竖排最近观看 + 5 个紧凑最近频道 + 右侧本台快捷控制 ──
            if (showBottomRow) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp)
                        .height(1.dp)
                        .background(Color.White.copy(alpha = 0.08f))
                )

                val rowHeight = (64f * lScale).dp
                val actionRowHeight = (46f * tScale.coerceIn(0.92f, 1.08f)).dp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 28.dp, end = 28.dp, top = 6.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (showRecent) {
                        RecentStrip(
                            items = recentCards,
                            lang = lang,
                            rowHeight = rowHeight,
                            focused = focused,
                            logicalFocusIndex = clampedFocusIndex,
                            requesters = requesters.take(recentSlotCount),
                            uiScale = uiScale,
                            onCardFocusChanged = { index, isFocused ->
                                if (isFocused) stripFocusIndex = index
                                else if (stripFocusIndex == index) stripFocusIndex = -1
                            },
                            onClick = { index -> onSwitchRecent(index) },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f).testTag("info_card_recent_row"))
                    }

                    if (visibleQuickActions.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        QuickActionsStrip(
                            actions = visibleQuickActions,
                            rowHeight = actionRowHeight,
                            slotOffset = recentSlotCount,
                            focused = focused,
                            logicalFocusIndex = clampedFocusIndex,
                            requesters = requesters.drop(recentSlotCount),
                            textScale = tScale,
                            onFocusChanged = { slotIdx, isFocused ->
                                if (isFocused) stripFocusIndex = slotIdx
                                else if (stripFocusIndex == slotIdx) stripFocusIndex = -1
                            },
                            onTrigger = onTriggerQuickAction,
                        )
                    }
                }
            }
        }
    }

    if (animate) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(animationSpec = tween(150), initialOffsetY = { it }),
            exit = slideOutVertically(animationSpec = tween(120), targetOffsetY = { it }),
            modifier = modifier.fillMaxWidth()
        ) {
            content()
        }
    } else {
        if (!visible) return
        Box(modifier = modifier.fillMaxWidth()) {
            content()
        }
    }
}

data class CatchupConfiguration(
    val startMillis: Long,
    val endMillis: Long,
    val positionMs: Long
)

@Composable
fun TechSpecText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = TvDesignTokens.TextSecondary
    )
}

