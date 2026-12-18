package tv.iqtvlite.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

data class PlaybackErrorScreenState(
    val channelTitle: String,
    val code: String,
    val detail: String,
    val language: AppLang,
)

/**
 * 原生轻量级终态报错内容画布（Chrome 断网/熄灭频道低饱和灰调风格）。
 *
 * 位于 `PlayerView` 之上、`pipContainer` / `nativeDrawer` / `composeOverlay` 之下：
 * - 平时 [View.GONE]，零 Compose 树、零重绘、零焦点干扰；
 * - 终态报错时表现为一层安静熄灭的无信号电视画面，所有导航菜单自然叠在其上方。
 */
internal class PlaybackErrorStageView(context: Context) : FrameLayout(context) {
    private val titleView: TextView
    private val detailView: TextView
    private val codeView: TextView
    private val hintView: TextView

    private val density = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).roundToInt()

    init {
        setBackgroundColor(Color.parseColor("#0B0D10"))
        visibility = GONE
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        contentDescription = "playback_error_screen"

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(36), 0, dp(36), 0)
        }

        val iconView = OffAirTvIconView(context)
        column.addView(iconView, LinearLayout.LayoutParams(dp(56), dp(46)).apply {
            bottomMargin = dp(16)
        })

        titleView = TextView(context).apply {
            setTextColor(Color.parseColor("#8C94A2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        column.addView(titleView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        detailView = TextView(context).apply {
            setTextColor(Color.parseColor("#67707D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
        }
        column.addView(detailView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(7) })

        codeView = TextView(context).apply {
            setTextColor(Color.parseColor("#525B68"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        column.addView(codeView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) })

        hintView = TextView(context).apply {
            setTextColor(Color.parseColor("#444C58"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
        }
        column.addView(hintView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(14) })

        addView(column, LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ))
    }

    fun render(error: PlaybackErrorScreenState?) {
        if (error == null) {
            if (visibility != GONE) visibility = GONE
            return
        }
        titleView.text = AppStrings.tr(
            error.language,
            "无法播放 · ${error.channelTitle}",
            "Playback Failed · ${error.channelTitle}",
        )
        detailView.text = error.detail
        codeView.text = error.code
        codeView.visibility = if (error.code.isBlank()) GONE else VISIBLE
        hintView.text = AppStrings.tr(
            error.language,
            "按 上/下 切换频道 · 按 左 键打开频道列表",
            "Press Up/Down to switch channel · Left for channel list",
        )
        if (visibility != VISIBLE) visibility = VISIBLE
    }

    /** 极简低饱和灰调“熄屏电视/无信号”矢量图标（Chrome 报错页风格）。 */
    private class OffAirTvIconView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#4E5663")
            strokeWidth = 2.0f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#3E4551")
            strokeWidth = 1.8f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val screenRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val pad = 2.5f * density
            val screenBottom = h * 0.78f
            val corner = 4.5f * density

            // 电视外框
            screenRect.set(pad, pad, w - pad, screenBottom)
            canvas.drawRoundRect(screenRect, corner, corner, strokePaint)

            // 底座支架
            val cx = w * 0.5f
            val standTop = screenBottom
            val standBottom = h - pad
            canvas.drawLine(cx, standTop, cx, standBottom, strokePaint)
            canvas.drawLine(w * 0.30f, standBottom, w * 0.70f, standBottom, strokePaint)

            // 屏幕中央极简断开斜杠（熄屏无信号）
            val cy = (pad + screenBottom) * 0.5f
            val r = minOf(w, screenBottom) * 0.20f
            canvas.drawLine(cx - r, cy + r, cx + r, cy - r, accentPaint)
            canvas.drawLine(cx - r * 0.55f, cy - r * 0.55f, cx + r * 0.55f, cy + r * 0.55f, accentPaint)
        }
    }
}
