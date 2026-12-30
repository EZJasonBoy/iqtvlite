package tv.iqtvlite.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun RecentStrip(
    items: List<RecentChannelUi>,
    lang: AppLang,
    rowHeight: androidx.compose.ui.unit.Dp,
    focused: Boolean,
    logicalFocusIndex: Int,
    requesters: List<FocusRequester>,
    uiScale: UiScalePreset,
    onCardFocusChanged: (Int, Boolean) -> Unit,
    onClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = remember { RoundedCornerShape(6.dp) }
    val labelShape = remember { RoundedCornerShape(5.dp) }
    val idlePlateColor = Color(0x14FFFFFF)
    val logoSlotH = (44f * uiScale.logoScale).dp
    val logoScale = uiScale.logoScale
    val textScale = uiScale.textScale

    Row(
        modifier = modifier
            .height(rowHeight)
            .clipToBounds()
            .testTag("info_card_recent_row"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 最左竖排「最近观看」导视标识，不占用横向选台空间
        Box(
            modifier = Modifier
                .width(22.dp)
                .fillMaxHeight()
                .background(Color(0x10FFFFFF), labelShape),
            contentAlignment = Alignment.Center,
        ) {
            val isEn = lang == AppLang.EN
            Text(
                text = if (isEn) "R\nE\nC\nE\nN\nT" else "最\n近\n观\n看",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = if (isEn) 8.5.sp else 10.sp,
                    lineHeight = if (isEn) 9.5.sp else 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = Color(0xFF9AA8BC),
                textAlign = TextAlign.Center,
            )
        }

        items.forEachIndexed { index, item ->
            val isHighlighted = focused && index == logicalFocusIndex
            RecentCardTile(
                index = index,
                title = item.title,
                logoUrl = item.logoUrl,
                isHighlighted = isHighlighted,
                logoSlotH = logoSlotH,
                logoScale = logoScale,
                textScale = textScale,
                cardShape = cardShape,
                idlePlateColor = idlePlateColor,
                focusRequester = requesters.getOrNull(index),
                onFocusChanged = onCardFocusChanged,
                onClick = onClick,
                modifier = Modifier.weight(1f),
            )
        }
        repeat(InfoCardPolicy.MAX_RECENT - items.size) {
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun RecentCardTile(
    index: Int,
    title: String,
    logoUrl: String?,
    isHighlighted: Boolean,
    logoSlotH: androidx.compose.ui.unit.Dp,
    logoScale: Float,
    textScale: Float,
    cardShape: RoundedCornerShape,
    idlePlateColor: Color,
    focusRequester: FocusRequester?,
    onFocusChanged: (Int, Boolean) -> Unit,
    onClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasLogo = logoUrl?.isNotBlank() == true
    val cardLogoW = ((if (isHighlighted) 96f else 72f) * logoScale).dp
    val cardLogoH = ((if (isHighlighted) 44f else 36f) * logoScale).dp
    val titleSp = (if (isHighlighted) 12.0f else 10.5f) * textScale

    Column(
        modifier = modifier
            .fillMaxHeight()
            .testTag("info_card_recent_$index")
            .semantics { contentDescription = "最近观看第${index + 1}个 $title" }
            .let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m }
            .onFocusChanged { onFocusChanged(index, it.isFocused) }
            .focusable()
            .background(if (isHighlighted) BrandFocus.FocusBgColor else idlePlateColor, cardShape)
            .clickable { onClick(index) }
            .padding(horizontal = 3.dp, vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(logoSlotH),
            contentAlignment = Alignment.Center,
        ) {
            ChannelLogo(
                logoUrl = logoUrl,
                fallbackTitle = title,
                width = cardLogoW,
                height = cardLogoH,
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = titleSp.sp,
                lineHeight = (titleSp + 2f).sp,
                fontWeight = if (isHighlighted) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (isHighlighted) TvDesignTokens.TextPrimary else Color(0xFFD0D9E8),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun QuickActionsStrip(
    actions: List<InfoCardQuickAction>,
    rowHeight: androidx.compose.ui.unit.Dp,
    slotOffset: Int,
    focused: Boolean,
    logicalFocusIndex: Int,
    requesters: List<FocusRequester>,
    textScale: Float,
    onFocusChanged: (Int, Boolean) -> Unit,
    onTrigger: (InfoCardQuickActionId) -> Unit,
) {
    val tileShape = remember { RoundedCornerShape(6.dp) }
    val idlePlateColor = Color(0x14FFFFFF)
    val activePlateColor = TvDesignTokens.BrandLiteBlue.copy(alpha = 0.22f)
    val widthScale = textScale.coerceIn(0.92f, 1.06f)
    val tileWidth = (44f * widthScale).dp
    val maxTileWidth = (68f * widthScale).dp

    Row(
        modifier = Modifier
            .height(rowHeight)
            .testTag("info_card_actions_row"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEachIndexed { idx, action ->
            val slotIndex = slotOffset + idx
            val isHighlighted = focused && slotIndex == logicalFocusIndex
            QuickActionTile(
                action = action,
                slotIndex = slotIndex,
                isHighlighted = isHighlighted,
                tileWidth = tileWidth,
                maxTileWidth = maxTileWidth,
                widthScale = widthScale,
                tileShape = tileShape,
                idlePlateColor = idlePlateColor,
                activePlateColor = activePlateColor,
                textScale = textScale,
                focusRequester = requesters.getOrNull(idx),
                onFocusChanged = onFocusChanged,
                onTrigger = onTrigger,
            )
        }
    }
}

@Composable
private fun QuickActionTile(
    action: InfoCardQuickAction,
    slotIndex: Int,
    isHighlighted: Boolean,
    tileWidth: androidx.compose.ui.unit.Dp,
    maxTileWidth: androidx.compose.ui.unit.Dp,
    widthScale: Float,
    tileShape: RoundedCornerShape,
    idlePlateColor: Color,
    activePlateColor: Color,
    textScale: Float,
    focusRequester: FocusRequester?,
    onFocusChanged: (Int, Boolean) -> Unit,
    onTrigger: (InfoCardQuickActionId) -> Unit,
) {
    val iconColor = when {
        isHighlighted -> TvDesignTokens.TextPrimary
        action.active -> TvDesignTokens.BrandLiteBlue
        else -> Color(0xFFD6DEEC)
    }
    val tileBg = when {
        isHighlighted -> BrandFocus.FocusBgColor
        action.active -> activePlateColor
        else -> idlePlateColor
    }
    val iconSize = if (isHighlighted) 19.dp else 16.dp
    val labelSp = (if (isHighlighted) 10.0f else 9.5f) * textScale.coerceAtMost(1.04f)
    val minTileWidth = if (action.id == InfoCardQuickActionId.SOURCE && action.label.contains('/')) {
        val base = if (action.label.length >= 6) 56f else 48f
        (base * widthScale).dp
    } else {
        tileWidth
    }

    Column(
        modifier = Modifier
            .widthIn(min = minTileWidth, max = maxTileWidth)
            .fillMaxHeight()
            .testTag("info_card_action_${action.id.name.lowercase()}")
            .semantics { contentDescription = action.description }
            .let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m }
            .onFocusChanged { onFocusChanged(slotIndex, it.isFocused) }
            .focusable()
            .background(tileBg, tileShape)
            .clickable { onTrigger(action.id) }
            .padding(horizontal = 3.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            QuickActionGlyph(
                id = action.id,
                tint = iconColor,
                modifier = Modifier.size(iconSize),
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = action.label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = labelSp.sp,
                lineHeight = (labelSp + 2f).sp,
                fontWeight = if (isHighlighted || action.active) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = when {
                isHighlighted -> TvDesignTokens.TextPrimary
                action.active -> TvDesignTokens.BrandLiteBlue
                else -> Color(0xFFB8C3D4)
            },
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun QuickActionGlyph(
    id: InfoCardQuickActionId,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (id) {
            InfoCardQuickActionId.SEARCH -> {
                val r = w * 0.25f
                val cx = w * 0.42f
                val cy = h * 0.42f
                drawCircle(tint, radius = r, center = Offset(cx, cy), style = stroke)
                drawLine(
                    tint,
                    Offset(cx + r * 0.72f, cy + r * 0.72f),
                    Offset(w * 0.84f, h * 0.84f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }
            InfoCardQuickActionId.SOURCE -> {
                // 双线切换箭头
                val y1 = h * 0.34f
                val y2 = h * 0.68f
                drawLine(tint, Offset(w * 0.16f, y1), Offset(w * 0.84f, y1), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, y1 - h * 0.16f), Offset(w * 0.84f, y1), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.16f, y2), Offset(w * 0.84f, y2), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, y2 + h * 0.16f), Offset(w * 0.16f, y2), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            InfoCardQuickActionId.VIDEO_QUALITY -> {
                // 三级清晰度阶梯 / 画质滑杆图标
                val y1 = h * 0.28f
                val y2 = h * 0.52f
                val y3 = h * 0.76f
                drawLine(tint, Offset(w * 0.14f, y1), Offset(w * 0.86f, y1), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.66f, y1))
                drawLine(tint, Offset(w * 0.14f, y2), Offset(w * 0.86f, y2), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.34f, y2))
                drawLine(tint, Offset(w * 0.14f, y3), Offset(w * 0.86f, y3), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.56f, y3))
            }
            InfoCardQuickActionId.TIMESHIFT -> {
                // 逆时针时钟回溯箭头（时移/回看）
                val cx = w * 0.52f
                val cy = h * 0.52f
                val r = w * 0.34f
                drawArc(
                    color = tint,
                    startAngle = -60f,
                    sweepAngle = 285f,
                    useCenter = false,
                    topLeft = Offset(cx - r, cy - r),
                    size = Size(r * 2f, r * 2f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.16f, h * 0.30f), Offset(w * 0.24f, h * 0.44f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.36f, h * 0.36f), Offset(w * 0.24f, h * 0.44f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(cx, cy), Offset(cx, cy - r * 0.52f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(cx, cy), Offset(cx + r * 0.42f, cy + r * 0.22f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            InfoCardQuickActionId.FAVORITE -> {
                // 五角星收藏图标
                val cx = w * 0.50f
                val cy = h * 0.52f
                val outer = w * 0.38f
                val inner = w * 0.17f
                val pts = Array(10) { idx ->
                    val r = if (idx % 2 == 0) outer else inner
                    val angle = -PI / 2.0 + idx * (PI / 5.0)
                    Offset(cx + (r * cos(angle)).toFloat(), cy + (r * sin(angle)).toFloat())
                }
                for (i in 0 until 10) {
                    drawLine(tint, pts[i], pts[(i + 1) % 10], strokeWidth = stroke.width, cap = StrokeCap.Round)
                }
            }
            InfoCardQuickActionId.ASPECT -> {
                // 画面比例外框 + 对角伸缩角标
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.18f),
                    size = Size(w * 0.80f, h * 0.64f),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.28f, h * 0.36f), Offset(w * 0.44f, h * 0.36f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.28f, h * 0.36f), Offset(w * 0.28f, h * 0.50f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.72f, h * 0.64f), Offset(w * 0.56f, h * 0.64f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.72f, h * 0.64f), Offset(w * 0.72f, h * 0.50f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            InfoCardQuickActionId.AUDIO -> {
                // 双音符
                val r = w * 0.11f
                drawCircle(tint, radius = r, center = Offset(w * 0.28f, h * 0.72f), style = stroke)
                drawCircle(tint, radius = r, center = Offset(w * 0.70f, h * 0.64f), style = stroke)
                drawLine(tint, Offset(w * 0.39f, h * 0.72f), Offset(w * 0.39f, h * 0.24f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.81f, h * 0.64f), Offset(w * 0.81f, h * 0.18f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.39f, h * 0.24f), Offset(w * 0.81f, h * 0.18f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            InfoCardQuickActionId.AUDIO_ONLY -> {
                // 耳机图标（纯音频熄画听音模式）
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.16f, h * 0.18f),
                    size = Size(w * 0.68f, h * 0.62f),
                    style = stroke,
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.48f),
                    size = Size(w * 0.18f, h * 0.34f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke,
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.70f, h * 0.48f),
                    size = Size(w * 0.18f, h * 0.34f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke,
                )
            }
            InfoCardQuickActionId.SUBTITLE -> {
                // 字幕矩形框 + 两行字幕条
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.20f),
                    size = Size(w * 0.80f, h * 0.60f),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.24f, h * 0.45f), Offset(w * 0.58f, h * 0.45f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.45f), Offset(w * 0.76f, h * 0.45f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.24f, h * 0.63f), Offset(w * 0.76f, h * 0.63f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            InfoCardQuickActionId.PIP -> {
                // 大窗框 + 右下画中画小窗
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.18f),
                    size = Size(w * 0.80f, h * 0.64f),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                    style = stroke,
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.48f, h * 0.48f),
                    size = Size(w * 0.34f, h * 0.24f),
                    cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
                )
            }
            InfoCardQuickActionId.SETTINGS -> {
                // 8 齿齿轮设置图标
                val center = Offset(w * 0.50f, h * 0.50f)
                drawCircle(tint, radius = w * 0.25f, center = center, style = Stroke(width = 2.2.dp.toPx()))
                drawCircle(tint, radius = w * 0.11f, center = center, style = Stroke(width = 1.4.dp.toPx()))
                val innerR = w * 0.28f
                val outerR = w * 0.41f
                val toothStroke = 2.4.dp.toPx()
                for (i in 0 until 8) {
                    val angle = i * (PI / 4.0)
                    val sx = center.x + (innerR * cos(angle)).toFloat()
                    val sy = center.y + (innerR * sin(angle)).toFloat()
                    val ex = center.x + (outerR * cos(angle)).toFloat()
                    val ey = center.y + (outerR * sin(angle)).toFloat()
                    drawLine(tint, Offset(sx, sy), Offset(ex, ey), strokeWidth = toothStroke, cap = StrokeCap.Butt)
                }
            }
        }
    }
}

@Composable
internal fun OkPeekCue(modifier: Modifier = Modifier) {
    val dyFracAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        // 有界 2 次轻呼吸后定格，避免 7 秒展示期内以 60fps 无限重绘 Canvas 抢占弱机解码资源。
        repeat(2) {
            dyFracAnim.animateTo(1f, tween(durationMillis = 700, easing = FastOutSlowInEasing))
            dyFracAnim.animateTo(0f, tween(durationMillis = 700, easing = FastOutSlowInEasing))
        }
        dyFracAnim.animateTo(0.45f, tween(durationMillis = 300, easing = FastOutSlowInEasing))
    }
    val path = remember { Path() }
    Canvas(
        modifier = modifier
            .width(46.dp)
            .height(8.dp),
    ) {
        val dyFrac = dyFracAnim.value
        val cueAlpha = 0.42f + 0.43f * dyFrac
        val w = size.width
        val h = size.height
        val offsetY = dyFrac * (h * 0.28f)
        path.reset()
        path.moveTo(w * 0.08f, h * 0.22f + offsetY)
        path.lineTo(w * 0.50f, h * 0.72f + offsetY)
        path.lineTo(w * 0.92f, h * 0.22f + offsetY)
        drawPath(
            path = path,
            color = TvDesignTokens.TextPrimary.copy(alpha = cueAlpha),
            style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun BannerProgressBar(
    progress: Float,
    modifier: Modifier = Modifier
) {
    val clamped = progress.coerceIn(0f, 1f)
    val track = TvDesignTokens.TextPrimary.copy(alpha = 0.14f)
    val fill = BrandFocus.BlueColor
    Box(
        modifier = modifier
            .padding(top = 4.dp)
            .fillMaxWidth()
            .height(3.dp)
            .background(track, TvDesignTokens.ShapeFlat)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(clamped)
                .background(fill, TvDesignTokens.ShapeFlat)
        )
    }
}
