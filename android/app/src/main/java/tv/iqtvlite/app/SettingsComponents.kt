package tv.iqtvlite.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.launch

private val SettingsRowShape = RoundedCornerShape(6.dp)
private val SettingsKeycapShape = RoundedCornerShape(6.dp)
private val SettingsPillShape = RoundedCornerShape(50)
private val SettingsStatusBoxShape = RoundedCornerShape(8.dp)

/**
 * 统一的设置行交互容器：收敛聚焦高亮、BringIntoView 滚动保持、无障碍语义与点击回焦，
 * 避免 5 种设置行组件重复样板。
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun SettingsRowContainer(
    contentDesc: String,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    tag: String? = null,
    verticalPadding: Dp = 8.dp,
    onFocused: (() -> Unit)? = null,
    content: @Composable RowScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val bg = if (focused) BrandFocus.FocusBgColor else Color.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { m -> if (tag != null) m.testTag(tag) else m }
            .semantics { contentDescription = contentDesc }
            .let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m }
            .bringIntoViewRequester(bringIntoView)
            .background(bg, SettingsRowShape)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    onFocused?.invoke()
                    scope.launch { runCatching { bringIntoView.bringIntoView() } }
                }
            }
            .focusable()
            .clickable {
                onClick()
                runCatching { focusRequester?.requestFocus() }
            }
            .padding(horizontal = 14.dp, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content(focused)
    }
}

@Composable
internal fun SettingsBottomKeyHint(lang: AppLang) {
    val keycapBg = Color(0x28FFFFFF)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .testTag("settings_bottom_key_hint"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.08f))
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 2.dp, start = 4.dp, end = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 38.dp)
                        .height(30.dp)
                        .background(keycapBg, SettingsKeycapShape)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SettingsKeyArrowIcon(directionLeft = true, color = TvDesignTokens.TextPrimary)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (lang == AppLang.EN) "Channels" else "频道列表",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = Color(0xFFCBD4E3),
                    maxLines = 1,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 38.dp)
                        .height(30.dp)
                        .background(keycapBg, SettingsKeycapShape)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SettingsKeyArrowIcon(directionLeft = false, color = TvDesignTokens.TextPrimary)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (lang == AppLang.EN) "Last Channel" else "上次频道",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = Color(0xFFCBD4E3),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SettingsKeyArrowIcon(directionLeft: Boolean, color: Color) {
    val headPath = remember { Path() }
    Canvas(modifier = Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        val cy = h / 2f
        val stroke = 2.dp.toPx()
        val tipX = if (directionLeft) w * 0.16f else w * 0.84f
        val tailX = if (directionLeft) w * 0.84f else w * 0.16f
        val wingX = if (directionLeft) w * 0.48f else w * 0.52f

        drawLine(
            color = color,
            start = Offset(tailX, cy),
            end = Offset(tipX, cy),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        headPath.reset()
        headPath.moveTo(wingX, h * 0.22f)
        headPath.lineTo(tipX, cy)
        headPath.lineTo(wingX, h * 0.78f)
        drawPath(
            path = headPath,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun SettingsRootItem(
    lang: AppLang,
    entry: SettingsRootEntry,
    accentSummary: Boolean = false,
    textScale: Float,
    focusRequester: FocusRequester,
    selected: Boolean,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val pageTitle = entry.page.localizedTitle(lang)
    SettingsRowContainer(
        contentDesc = "$pageTitle ${entry.summary}",
        focusRequester = focusRequester,
        onClick = onClick,
        tag = entry.tag,
        onFocused = { if (!selected) onFocus() },
    ) { focused ->
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = pageTitle,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = (16f * textScale).sp,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (focused) TvDesignTokens.TextPrimary else TvDesignTokens.TextPrimary.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entry.summary,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = (12f * textScale).sp),
                color = when {
                    accentSummary -> TvDesignTokens.BrandLiteBlue
                    focused -> TvDesignTokens.TextSecondary
                    else -> TvDesignTokens.TextMuted
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = "›",
            style = MaterialTheme.typography.titleMedium.copy(fontSize = (18f * textScale).sp),
            color = if (focused) TvDesignTokens.TextPrimary else TvDesignTokens.TextMuted,
        )
    }
}

@Composable
internal fun SettingsAboutBrandHeader(
    lang: AppLang,
    versionDisplay: String,
    textScale: Float,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(id = R.drawable.brand_wordmark_white),
            contentDescription = "IQTV Lite Logo",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
                .fillMaxWidth()
                .height(88.dp),
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "IQTV Lite",
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = (17f * textScale).sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = TvDesignTokens.TextPrimary,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = if (lang == AppLang.EN) "Version $versionDisplay" else "版本 $versionDisplay",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = (12.5f * textScale).sp),
            color = TvDesignTokens.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}

@Composable
internal fun InlineUpdateStatusBox(
    text: String,
    bg: Color,
    fg: Color,
    textScale: Float,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .clip(SettingsStatusBoxShape)
            .background(bg)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = (12.5f * textScale).sp,
                lineHeight = (18f * textScale).sp,
            ),
            color = fg,
        )
    }
}

// ─── 基础组件（统一顶部标题基线、对称圆角高亮、展开行与单选行） ────────

@Composable
internal fun SettingsTopTitle(title: String, tag: String, textScale: Float) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall.copy(
            fontSize = (22f * textScale).sp,
            fontWeight = FontWeight.SemiBold,
        ),
        color = TvDesignTokens.TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .testTag(tag)
            .padding(bottom = 18.dp, start = 4.dp)
    )
}

@Composable
internal fun SettingsPageHeader(page: SettingsPage, lang: AppLang, textScale: Float) {
    SettingsTopTitle(title = page.localizedTitle(lang), tag = SettingsIA.pageTitleTag(page), textScale = textScale)
}

@Composable
internal fun RowGap() {
    Spacer(modifier = Modifier.height(6.dp))
}

@Composable
internal fun HelpText(
    text: String,
    color: Color = TvDesignTokens.TextMuted,
    start: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = modifier.padding(start = start, top = 3.dp, bottom = 6.dp)
    )
}

@Composable
internal fun SettingsGroupHeader(text: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
            ),
            color = TvDesignTokens.BrandLiteBlue.copy(alpha = 0.88f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.08f))
        )
    }
}

/** 标准 Android TV 右对齐胶囊式开关行。 */
@Composable
internal fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    textScale: Float,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    tag: String? = null,
    onFocused: ((String) -> Unit)? = null,
    subtitle: String = "",
) {
    val trackColor = if (checked) TvDesignTokens.BrandLiteBlue else Color.White.copy(alpha = 0.24f)
    SettingsRowContainer(
        contentDesc = "$title ${if (checked) "开" else "关"}",
        focusRequester = focusRequester,
        onClick = onClick,
        tag = tag,
        onFocused = if (tag != null && onFocused != null) { { onFocused(tag) } } else null,
    ) { focused ->
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = (15.5f * textScale).sp,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (focused) TvDesignTokens.TextPrimary else TvDesignTokens.TextPrimary.copy(alpha = 0.90f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = (11.5f * textScale).sp),
                    color = if (focused) TvDesignTokens.TextSecondary else TvDesignTokens.TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .width(42.dp)
                .height(22.dp)
                .clip(SettingsPillShape)
                .background(trackColor)
                .padding(horizontal = 3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }
}

/** 点击展开选项列表的两行设置项（标题 + 当前值 + 右箭头）。 */
@Composable
internal fun SettingsChoiceRow(
    title: String,
    value: String,
    textScale: Float,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    tag: String? = null,
    onFocused: ((String) -> Unit)? = null,
    valueColor: Color? = null,
    showChevron: Boolean = true,
) {
    val chevronPath = remember { Path() }
    SettingsRowContainer(
        contentDesc = "$title $value",
        focusRequester = focusRequester,
        onClick = onClick,
        tag = tag,
        onFocused = if (tag != null && onFocused != null) { { onFocused(tag) } } else null,
    ) { focused ->
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = (15.5f * textScale).sp,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (focused) TvDesignTokens.TextPrimary else TvDesignTokens.TextPrimary.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = (12f * textScale).sp),
                color = valueColor ?: if (focused) TvDesignTokens.TextSecondary else TvDesignTokens.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showChevron) {
            val chevronColor = if (focused) TvDesignTokens.TextPrimary else TvDesignTokens.TextMuted
            Canvas(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(14.dp),
            ) {
                val w = size.width
                val h = size.height
                chevronPath.reset()
                chevronPath.moveTo(w * 0.34f, h * 0.22f)
                chevronPath.lineTo(w * 0.66f, h * 0.50f)
                chevronPath.lineTo(w * 0.34f, h * 0.78f)
                drawPath(
                    path = chevronPath,
                    color = chevronColor,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

/** 三级选项选择器单选行（对称高亮 + 品牌蓝当前选中点）。 */
@Composable
internal fun SettingsRadioRow(
    title: String,
    description: String,
    selected: Boolean,
    textScale: Float,
    focusRequester: FocusRequester?,
    tag: String,
    onFocus: () -> Unit = {},
    onClick: () -> Unit,
) {
    SettingsRowContainer(
        contentDesc = "$title ${if (selected) "已选中" else ""}",
        focusRequester = focusRequester,
        onClick = onClick,
        tag = tag,
        onFocused = onFocus,
    ) { focused ->
        Text(
            text = if (selected) "●" else "○",
            style = MaterialTheme.typography.titleMedium.copy(fontSize = (14f * textScale).sp),
            color = if (selected) TvDesignTokens.BrandLiteBlue else TvDesignTokens.TextMuted,
            modifier = Modifier.width(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = (15.5f * textScale).sp,
                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = when {
                    selected -> TvDesignTokens.BrandLiteBlue
                    focused -> TvDesignTokens.TextPrimary
                    else -> TvDesignTokens.TextPrimary.copy(alpha = 0.88f)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = (11.5f * textScale).sp),
                    color = if (focused) TvDesignTokens.TextSecondary else TvDesignTokens.TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun SettingsItem(
    text: String,
    textScale: Float = 1f,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    tag: String? = null,
    onFocused: ((String) -> Unit)? = null,
) {
    SettingsRowContainer(
        contentDesc = text,
        focusRequester = focusRequester,
        onClick = onClick,
        tag = tag,
        verticalPadding = 12.dp,
        onFocused = if (tag != null && onFocused != null) { { onFocused(tag) } } else null,
    ) { focused ->
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = (15.5f * textScale).sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (focused) TvDesignTokens.TextPrimary else TvDesignTokens.TextPrimary.copy(alpha = 0.86f),
        )
    }
}
