package tv.iqtvlite.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

private val SEARCH_KEYPAD_ROWS = listOf(
    listOf("A", "B", "C", "D", "E", "F"),
    listOf("G", "H", "I", "J", "K", "L"),
    listOf("M", "N", "O", "P", "Q", "R"),
    listOf("S", "T", "U", "V", "W", "X"),
    listOf("Y", "Z", "1", "2", "3", "4"),
    listOf("5", "6", "7", "8", "9", "0"),
)

private val SEARCH_ROW_SHAPE = RoundedCornerShape(6.dp)
private val SEARCH_KEYCAP_SHAPE = RoundedCornerShape(4.dp)

private fun keyToSearchDigit(key: Key): Char? = when (key) {
    Key.Zero, Key.NumPad0 -> '0'
    Key.One, Key.NumPad1 -> '1'
    Key.Two, Key.NumPad2 -> '2'
    Key.Three, Key.NumPad3 -> '3'
    Key.Four, Key.NumPad4 -> '4'
    Key.Five, Key.NumPad5 -> '5'
    Key.Six, Key.NumPad6 -> '6'
    Key.Seven, Key.NumPad7 -> '7'
    Key.Eight, Key.NumPad8 -> '8'
    Key.Nine, Key.NumPad9 -> '9'
    else -> null
}

/**
 * 极简曜石风格左侧双栏搜台抽屉（与主频道抽屉、设置抽屉共享一套建筑视觉体系）：
 * - 左侧 `312dp` 曜石主栏：极简标题 + 底部高亮线检索框 + 无边框 6×6 键盘 + 退格/清空 + 底部按键帽提示；
 * - 右侧 `348dp` 半透结果栏：沿用主抽屉 6dp 磨砂焦点高亮与固定台标槽，右侧保留约 30% 视频通透视野。
 */
@Composable
fun ChannelSearchDialog(
    visible: Boolean,
    groups: List<ChannelGroup>,
    lang: AppLang,
    textScale: Float,
    currentGroupIndex: Int = -1,
    uiTransparencyPct: Int = 18,
    onSelect: (ChannelSearchResult) -> Unit,
    onClose: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh

    var query by remember { mutableStateOf("") }
    var resultsHadFocus by remember { mutableStateOf(false) }
    val firstKeyRequester = remember { FocusRequester() }
    var index by remember(groups) { mutableStateOf<ChannelSearchEngine.Index?>(null) }
    val defaultResults = remember(groups) { groups.take(40).mapIndexed(ChannelSearchEngine::row) }
    var asyncResults by remember(groups) { mutableStateOf<List<ChannelSearchResult>>(emptyList()) }
    var asyncSettledQuery by remember(groups) { mutableStateOf("") }
    LaunchedEffect(visible, groups) {
        if (visible && index == null) {
            index = withContext(Dispatchers.Default) { ChannelSearchEngine.Index(groups) }
        }
    }
    LaunchedEffect(visible, query, index) {
        if (!visible || query.isBlank()) {
            asyncResults = emptyList()
            asyncSettledQuery = ""
            return@LaunchedEffect
        }
        val activeIndex = index ?: return@LaunchedEffect
        val hits = withContext(Dispatchers.Default) { activeIndex.search(query) }
        asyncResults = hits
        asyncSettledQuery = query
    }
    val results = if (query.isBlank()) defaultResults else asyncResults
    val resultsSettled = query.isBlank() || asyncSettledQuery == query
    LaunchedEffect(visible, results.isEmpty(), resultsSettled) {
        if (visible && resultsSettled && results.isEmpty() && resultsHadFocus) {
            resultsHadFocus = false
            runCatching { firstKeyRequester.requestFocus() }
        }
    }

    LaunchedEffect(visible) {
        if (visible) {
            query = ""
        }
    }
    SafeInitialFocus(active = visible) { firstKeyRequester }

    val leftAlpha = Prefs.uiSurfaceAlpha(uiTransparencyPct)
    val rightAlpha = (leftAlpha * 0.84f).coerceIn(0.62f, 0.86f)
    val hairlineColor = Color.White.copy(alpha = 0.08f)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(120)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.28f))
                .testTag("channel_search_overlay")
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        ev.key == Key.Back -> {
                            onClose()
                            true
                        }
                        ev.key == Key.Backspace || ev.key == Key.Delete -> {
                            if (query.isNotEmpty()) query = query.dropLast(1)
                            true
                        }
                        else -> {
                            val digit = keyToSearchDigit(ev.key)
                            if (digit != null) {
                                if (query.length < 24) query += digit
                                true
                            } else {
                                false
                            }
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .animateEnterExit(
                        enter = slideInHorizontally(animationSpec = tween(150), initialOffsetX = { -it }),
                        exit = slideOutHorizontally(animationSpec = tween(120), targetOffsetX = { -it }),
                    )
                    .fillMaxHeight(),
            ) {
                // ── 左栏（312dp）：标题 + 检索输入槽 + 6×6 极简键盘 + 操作条 + 底部键帽提示 ──
                Box(
                    modifier = Modifier
                        .width(312.dp)
                        .fillMaxHeight(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = leftAlpha }
                            .background(TvDesignTokens.SurfaceObsidian),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 22.dp, vertical = 22.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Text(
                                text = t("搜索频道", "Search"),
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = TvDesignTokens.TextPrimary,
                                maxLines = 1,
                            )
                            Text(
                                text = if (query.isBlank()) {
                                    t("${groups.size} 台", "${groups.size} ch")
                                } else {
                                    t("${results.size} 个结果", "${results.size} found")
                                },
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                color = TvDesignTokens.BrandLiteBlue,
                                maxLines = 1,
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(hairlineColor),
                        )
                        Spacer(modifier = Modifier.height(14.dp))

                        // 建筑感检索输入框（SURFACE_ELEVATED + 底部 1.5dp 强调线）
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(TvDesignTokens.ShapeModal)
                                .background(TvDesignTokens.SurfaceElevated),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.5.dp)
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SearchMagnifierIcon(
                                    color = if (query.isNotEmpty()) TvDesignTokens.BrandLiteBlue else TvDesignTokens.TextMuted,
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                if (query.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = query,
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontSize = 17.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                letterSpacing = 1.2.sp,
                                            ),
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Box(
                                            modifier = Modifier
                                                .width(1.5.dp)
                                                .height(17.dp)
                                                .background(TvDesignTokens.BrandLiteBlue),
                                        )
                                    }
                                } else {
                                    Text(
                                        text = t("拼音首字母 · 台号 · 台名", "Initials · Number · Name"),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                        color = TvDesignTokens.TextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.5.dp)
                                    .background(
                                        if (query.isNotEmpty()) TvDesignTokens.BrandLiteBlue
                                        else Color.White.copy(alpha = 0.14f),
                                    ),
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // 6×6 无边框矩阵键盘（字母主色，数字浅蓝区分）
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SEARCH_KEYPAD_ROWS.forEachIndexed { rowIdx, rowKeys ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    rowKeys.forEachIndexed { colIdx, label ->
                                        val isDigit = label.length == 1 && label[0].isDigit()
                                        SearchKeyTile(
                                            label = label,
                                            isDigit = isDigit,
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(36.dp),
                                            focusRequester = if (rowIdx == 0 && colIdx == 0) firstKeyRequester else null,
                                            onClick = { if (query.length < 24) query += label },
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // 退格 / 清空（移除冗余关闭按钮，返回键即关闭）
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SearchActionTile(
                                label = t("退格", "Del"),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp),
                                onClick = { if (query.isNotEmpty()) query = query.dropLast(1) },
                            )
                            SearchActionTile(
                                label = t("清空", "Clear"),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp),
                                onClick = { query = "" },
                            )
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        // 底部静默键帽提示
                        SearchFooterHint(lang = lang)
                    }
                }

                // ── 右栏（296dp）：半透结果列表（与左栏无缝拼接，紧凑布局不浪费屏幕空间） ──
                Box(
                    modifier = Modifier
                        .width(296.dp)
                        .fillMaxHeight(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = rightAlpha }
                            .background(TvDesignTokens.SurfaceObsidian),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp, vertical = 22.dp),
                    ) {
                        Text(
                            text = if (query.isBlank()) {
                                t("全部频道 · ${groups.size}", "All Channels · ${groups.size}")
                            } else {
                                t("匹配结果 · ${results.size}", "Matches · ${results.size}")
                            },
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.6.sp,
                            ),
                            color = TvDesignTokens.BrandLiteBlue.copy(alpha = 0.88f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(hairlineColor),
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        if (results.isEmpty() && resultsSettled) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = t("未找到匹配频道", "No matching channels"),
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = (14.5f * textScale).sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = TvDesignTokens.TextSecondary,
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = t("支持首字母（如 BJWS）、台名或台号", "Try initials (e.g. CCTV), name or number"),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontSize = (12f * textScale).sp,
                                        ),
                                        color = TvDesignTokens.TextMuted,
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .onFocusChanged { resultsHadFocus = it.hasFocus },
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                items(results, key = { "${it.groupIndex}_${it.channel.url}" }) { item ->
                                    SearchResultRow(
                                        item = item,
                                        isPlaying = item.groupIndex == currentGroupIndex,
                                        textScale = textScale,
                                        onClick = { onSelect(item) },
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

@Composable
private fun SearchMagnifierIcon(color: Color) {
    Canvas(modifier = Modifier.size(16.dp)) {
        val strokePx = 1.5.dp.toPx()
        val radius = size.minDimension * 0.30f
        val center = Offset(size.width * 0.42f, size.height * 0.42f)
        drawCircle(
            color = color,
            radius = radius,
            center = center,
            style = Stroke(width = strokePx),
        )
        drawLine(
            color = color,
            start = Offset(center.x + radius * 0.72f, center.y + radius * 0.72f),
            end = Offset(size.width * 0.88f, size.height * 0.88f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun SearchKeyTile(
    label: String,
    isDigit: Boolean,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bgColor = if (focused) TvDesignTokens.FocusSurface else Color.White.copy(alpha = 0.045f)
    val textColor = when {
        focused -> Color.White
        isDigit -> TvDesignTokens.BrandLiteBlue.copy(alpha = 0.92f)
        else -> TvDesignTokens.TextPrimary
    }

    Box(
        modifier = modifier
            .clip(TvDesignTokens.ShapeModal)
            .background(bgColor)
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 15.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            ),
            color = textColor,
        )
    }
}

@Composable
private fun SearchActionTile(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .clip(TvDesignTokens.ShapeModal)
            .background(if (focused) TvDesignTokens.FocusSurface else Color.White.copy(alpha = 0.06f))
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.5.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (focused) Color.White else TvDesignTokens.TextSecondary,
        )
    }
}

@Composable
private fun SearchFooterHint(lang: AppLang) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchKeycap("0-9")
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (lang == AppLang.EN) "Direct number" else "直输台号",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = TvDesignTokens.TextMuted,
                maxLines = 1,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchKeycap(if (lang == AppLang.EN) "Back" else "返回")
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (lang == AppLang.EN) "Close" else "关闭",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = TvDesignTokens.TextMuted,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SearchKeycap(text: String) {
    Box(
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.12f), SEARCH_KEYCAP_SHAPE)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = TvDesignTokens.TextPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun SearchResultRow(
    item: ChannelSearchResult,
    isPlaying: Boolean,
    textScale: Float,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val numColor = when {
        isPlaying -> TvDesignTokens.AccentPlaying
        focused -> Color.White
        else -> TvDesignTokens.TextMuted
    }
    val titleColor = when {
        isPlaying -> TvDesignTokens.AccentPlaying
        focused -> Color.White
        else -> TvDesignTokens.TextPrimary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(SEARCH_ROW_SHAPE)
            .background(if (focused) TvDesignTokens.FocusSurface else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = item.channelNumber.toString(),
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = numColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.width(24.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        ChannelLogo(
            logoUrl = item.channel.logoUrl,
            fallbackTitle = item.channel.title,
            width = 44.dp,
            height = 28.dp,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = item.channel.title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = (14.5f * textScale).sp,
                fontWeight = if (focused || isPlaying) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        item.channel.group?.takeIf { it.isNotBlank() }?.let { grp ->
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = grp,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = (11.5f * textScale).sp),
                color = TvDesignTokens.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
