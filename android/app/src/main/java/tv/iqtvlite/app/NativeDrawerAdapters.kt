package tv.iqtvlite.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * [NativeChannelDrawerView] 5 列原生 RecyclerView Adapter 的只读宿主契约，
 * 让视图渲染与焦点/EPG/键位状态机清晰解耦。
 */
internal interface NativeDrawerAdapterHost {
    val drawerContext: Context
    val scope: CoroutineScope
    val snapshot: NativeChannelDrawerView.Snapshot
    val activeColumn: DrawerColumn
    val focusedSourceIndex: Int
    val focusedGroupIndex: Int
    val focusedChannelIndex: Int
    val focusedProgramIndex: Int
    val focusedDateIndex: Int
    val visibleDatePrograms: List<EpgProgram>
    val availableDates: List<LocalDate>
    val selectedDate: LocalDate?
    val groupRowHeightPx: Int
    val channelRowHeightPx: Int
    val programRowHeightPx: Int
    val dateRowHeightPx: Int
    val channelLogoWidthPx: Int
    val channelLogoHeightPx: Int
    val textScale: Float
    val density: Float
    fun dp(v: Int): Int
    fun dpF(v: Float): Float
    fun t(zh: String, en: String): String
    fun newRowBgDrawable(): GradientDrawable
    fun displayGroupLabel(raw: String): String
    fun formatLocalDateLabel(date: LocalDate, zone: ZoneId): String
    fun fallbackLogoChars(title: String): String
    fun applyFocusedMarquee(tv: TextView, active: Boolean)
    fun currentFocusedChannel(): Channel?
}

// ── Adapter 0: Sources（多源切换，对称高亮焦点 + 品牌蓝当前源标记） ──────

internal class SourcesAdapter(private val host: NativeDrawerAdapterHost) : RecyclerView.Adapter<SourceVH>() {
    override fun getItemCount(): Int = host.snapshot.sources.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SourceVH {
        val rowBg = host.newRowBgDrawable()
        val row = LinearLayout(host.drawerContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rowBg
            setPadding(host.dp(11), 0, host.dp(11), 0)
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.groupRowHeightPx).apply {
                marginStart = host.dp(7)
                marginEnd = host.dp(7)
            }
        }
        val dot = TextView(host.drawerContext).apply {
            text = "●"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f * host.textScale)
            layoutParams = LinearLayout.LayoutParams(host.dp(14), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val label = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * host.textScale)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(dot)
        row.addView(label)
        return SourceVH(row, rowBg, dot, label)
    }

    override fun onBindViewHolder(holder: SourceVH, position: Int) {
        val src = host.snapshot.sources[position]
        holder.label.text = src.name
        bindVisual(holder, position, src)
    }

    override fun onBindViewHolder(holder: SourceVH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
        } else {
            bindVisual(holder, position, host.snapshot.sources[position])
        }
    }

    private fun bindVisual(holder: SourceVH, position: Int, src: PlaylistSource) {
        val isFocused = host.activeColumn == DrawerColumn.Sources && position == host.focusedSourceIndex
        val isActive = src.id == host.snapshot.activeSourceId
        holder.rowBg.setColor(
            when {
                isFocused -> NativeChannelDrawerView.COLOR_FOCUS_BG
                isActive -> NativeChannelDrawerView.COLOR_INACTIVE_SELECTED_BG
                else -> Color.TRANSPARENT
            }
        )
        holder.dot.visibility = if (isActive) View.VISIBLE else View.INVISIBLE
        holder.dot.setTextColor(NativeChannelDrawerView.COLOR_ACCENT_BLUE)
        holder.label.setTextColor(
            when {
                isActive -> NativeChannelDrawerView.COLOR_ACCENT_BLUE
                isFocused -> NativeChannelDrawerView.COLOR_TEXT_PRIMARY
                else -> NativeChannelDrawerView.COLOR_TEXT_SECONDARY
            }
        )
        holder.label.typeface = if (isFocused || isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        host.applyFocusedMarquee(holder.label, isFocused)
    }

    override fun onViewRecycled(holder: SourceVH) {
        holder.label.isSelected = false
        super.onViewRecycled(holder)
    }
}

internal class SourceVH(
    root: View,
    val rowBg: GradientDrawable,
    val dot: TextView,
    val label: TextView,
) : RecyclerView.ViewHolder(root)

// ── Adapter 1: Groups（对称高亮焦点） ────────────────────────────────────

internal class GroupsAdapter(private val host: NativeDrawerAdapterHost) : RecyclerView.Adapter<GroupVH>() {
    override fun getItemCount(): Int = host.snapshot.groups.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupVH {
        val rowBg = host.newRowBgDrawable()
        val row = LinearLayout(host.drawerContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rowBg
            setPadding(host.dp(12), 0, host.dp(12), 0)
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.groupRowHeightPx).apply {
                marginStart = host.dp(8)
                marginEnd = host.dp(8)
            }
        }
        val label = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * host.textScale)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(label)
        return GroupVH(row, rowBg, label)
    }

    override fun onBindViewHolder(holder: GroupVH, position: Int) {
        val name = host.snapshot.groups[position]
        holder.label.text = host.displayGroupLabel(name)
        bindVisual(holder, position, name)
    }

    override fun onBindViewHolder(holder: GroupVH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
        } else {
            bindVisual(holder, position, host.snapshot.groups[position])
        }
    }

    private fun bindVisual(holder: GroupVH, position: Int, name: String) {
        val isFocused = host.activeColumn == DrawerColumn.Groups && position == host.focusedGroupIndex
        val isSelected = if (host.activeColumn == DrawerColumn.Groups) position == host.focusedGroupIndex else name == host.snapshot.selectedGroup
        holder.rowBg.setColor(
            when {
                isFocused -> NativeChannelDrawerView.COLOR_FOCUS_BG
                isSelected -> NativeChannelDrawerView.COLOR_INACTIVE_SELECTED_BG
                else -> Color.TRANSPARENT
            }
        )
        holder.label.setTextColor(
            when {
                isSelected -> NativeChannelDrawerView.COLOR_ACCENT_BLUE
                isFocused -> NativeChannelDrawerView.COLOR_TEXT_PRIMARY
                else -> NativeChannelDrawerView.COLOR_TEXT_SECONDARY
            }
        )
        holder.label.typeface = if (isFocused || isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        host.applyFocusedMarquee(holder.label, isFocused)
    }

    override fun onViewRecycled(holder: GroupVH) {
        holder.label.isSelected = false
        super.onViewRecycled(holder)
    }
}

internal class GroupVH(
    root: View,
    val rowBg: GradientDrawable,
    val label: TextView,
) : RecyclerView.ViewHolder(root)

// ── Adapter 2: Channels（对称高亮焦点 + 聚焦跑马灯） ─────────────────────

internal class ChannelsAdapter(private val host: NativeDrawerAdapterHost) : RecyclerView.Adapter<ChannelVH>() {
    override fun getItemCount(): Int = host.snapshot.channels.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelVH {
        val rowBg = host.newRowBgDrawable()
        val row = LinearLayout(host.drawerContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rowBg
            setPadding(host.dp(6), host.dp(5), host.dp(10), host.dp(5))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.channelRowHeightPx).apply {
                marginStart = host.dp(6)
                marginEnd = host.dp(6)
            }
        }

        val numTv = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * host.textScale)
            gravity = Gravity.CENTER
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(host.dp(24), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = host.dp(6) }
        }

        val logoPlateBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = host.dpF(5f)
            setColor(NativeChannelDrawerView.COLOR_LOGO_PLATE)
        }
        val logoBox = FrameLayout(host.drawerContext).apply {
            background = null
            layoutParams = LinearLayout.LayoutParams(host.channelLogoWidthPx, host.channelLogoHeightPx).apply { marginEnd = host.dp(10) }
        }
        val logoImg = ImageView(host.drawerContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val logoFallback = TextView(host.drawerContext).apply {
            background = logoPlateBg
            setTextColor(NativeChannelDrawerView.COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f * host.textScale)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
        }
        logoBox.addView(logoFallback, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        logoBox.addView(logoImg, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val textCol = LinearLayout(host.drawerContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val titleTv = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * host.textScale)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val programTv = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * host.textScale)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, host.dp(2), 0, 0)
        }
        val progressTrack = FrameLayout(host.drawerContext).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = host.dpF(1.5f)
                setColor(NativeChannelDrawerView.COLOR_PROGRESS_TRACK)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dpF(2.5f).roundToInt()).apply {
                topMargin = host.dp(4)
            }
        }
        val progressFillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = host.dpF(1.5f)
            setColor(NativeChannelDrawerView.COLOR_PROGRESS_FILL_IDLE)
        }
        val progressFill = View(host.drawerContext).apply {
            background = progressFillBg
            pivotX = 0f
        }
        progressTrack.addView(
            progressFill,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        textCol.addView(titleTv)
        textCol.addView(programTv)
        textCol.addView(progressTrack)

        row.addView(numTv)
        row.addView(logoBox)
        row.addView(textCol)
        return ChannelVH(row, rowBg, numTv, logoImg, logoFallback, titleTv, programTv, progressTrack, progressFill, progressFillBg)
    }

    

    override fun onBindViewHolder(holder: ChannelVH, position: Int) {
        val ch = host.snapshot.channels[position]
        val idKey = ChannelGrouper.channelIdentityKey(ch)
        val num = host.snapshot.channelNumbers[idKey] ?: host.snapshot.channelNumbers[ch.url] ?: (position + 1)
        holder.numTv.text = num.toString()
        val fav = ch.url in host.snapshot.favoriteUrls
        holder.titleTv.text = if (fav) "★ ${ch.title}" else ch.title

        bindNowProgram(holder, ch)
        bindLogo(holder, ch)
        bindFocusAndPlaying(holder, position, ch)
    }

    override fun onBindViewHolder(holder: ChannelVH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        val ch = host.snapshot.channels[position]
        if (payloads.contains(NativeChannelDrawerView.PAYLOAD_NOW_OR_PLAYING)) {
            val fav = ch.url in host.snapshot.favoriteUrls
            val nextTitle = if (fav) "★ ${ch.title}" else ch.title
            if (holder.titleTv.text?.toString() != nextTitle) {
                holder.titleTv.text = nextTitle
            }
            bindNowProgram(holder, ch)
        }
        bindFocusAndPlaying(holder, position, ch)
    }

    private fun bindNowProgram(holder: ChannelVH, ch: Channel) {
        if (!EpgDisplayPolicy.shouldShowChannelRowSubtitle(host.snapshot.epgEnabled)) {
            if (holder.programTv.visibility != View.GONE) holder.programTv.visibility = View.GONE
            if (holder.progressTrack.visibility != View.GONE) holder.progressTrack.visibility = View.GONE
            return
        }
        val nowUi = host.snapshot.nowProgramByChannelUrl[ch.url]
        val progTitle = nowUi?.title
        if (progTitle.isNullOrBlank()) {
            if (holder.programTv.visibility != View.GONE) holder.programTv.visibility = View.GONE
            if (holder.progressTrack.visibility != View.GONE) holder.progressTrack.visibility = View.GONE
        } else {
            if (holder.programTv.visibility != View.VISIBLE) holder.programTv.visibility = View.VISIBLE
            if (holder.programTv.text?.toString() != progTitle) {
                holder.programTv.text = progTitle
            }
            val p = nowUi.progress
            if (p != null) {
                if (holder.progressTrack.visibility != View.VISIBLE) holder.progressTrack.visibility = View.VISIBLE
                holder.progressFill.pivotX = 0f
                holder.progressFill.scaleX = p.coerceIn(0.02f, 1f)
            } else if (holder.progressTrack.visibility != View.GONE) {
                holder.progressTrack.visibility = View.GONE
            }
        }
    }

    private fun bindLogo(holder: ChannelVH, ch: Channel) {
        if (LogoLoader.logoLoadEnabledFlow.value == false) {
            holder.boundLogoUrl = ""
            holder.logoJob?.cancel()
            holder.logoJob = null
            holder.logoImg.setImageDrawable(null)
            holder.logoImg.visibility = View.GONE
            holder.logoFallback.text = host.fallbackLogoChars(ch.title)
            holder.logoFallback.visibility = View.VISIBLE
            return
        }
        val explicitUrl = ch.logoUrl?.trim().orEmpty()
        var cached = if (explicitUrl.isNotEmpty()) LogoLoader.getInMemoryBitmap(explicitUrl) else null
        // 仅在显式台标缺失或未命中内存 LRU 时再计算兜底 URL，避免高频滚动逐行做正则与 URL 编码分配
        val fallbackUrl = if (cached != null) "" else LogoLoader.defaultLogoUrlForTitle(ch.title)
        val primaryUrl = if (explicitUrl.isNotEmpty()) explicitUrl else fallbackUrl
        holder.boundLogoUrl = primaryUrl
        holder.logoJob?.cancel()
        holder.logoJob = null

        if (primaryUrl.isEmpty()) {
            holder.logoImg.setImageDrawable(null)
            holder.logoImg.visibility = View.GONE
            holder.logoFallback.text = host.fallbackLogoChars(ch.title)
            holder.logoFallback.visibility = View.VISIBLE
            return
        }

        if (cached == null && fallbackUrl.isNotEmpty()) {
            cached = LogoLoader.getInMemoryBitmap(fallbackUrl)
        }
        if (cached != null) {
            holder.logoImg.setImageBitmap(cached)
            holder.logoImg.visibility = View.VISIBLE
            holder.logoFallback.visibility = View.GONE
            return
        }

        holder.logoImg.setImageDrawable(null)
        holder.logoImg.visibility = View.GONE
        holder.logoFallback.text = host.fallbackLogoChars(ch.title)
        holder.logoFallback.visibility = View.VISIBLE

        holder.logoJob = host.scope.launch {
            var bmp = if (LogoLoader.isRecentlyFailed(primaryUrl)) null else LogoLoader.loadBitmap(host.drawerContext, primaryUrl)
            if (bmp == null) {
                LogoLoader.markFailed(primaryUrl)
                if (fallbackUrl.isNotEmpty() && fallbackUrl != primaryUrl && !LogoLoader.isRecentlyFailed(fallbackUrl)) {
                    bmp = LogoLoader.loadBitmap(host.drawerContext, fallbackUrl)
                    if (bmp == null) LogoLoader.markFailed(fallbackUrl)
                }
            }
            if (bmp != null && holder.boundLogoUrl == primaryUrl) {
                holder.logoImg.setImageBitmap(bmp)
                holder.logoImg.visibility = View.VISIBLE
                holder.logoFallback.visibility = View.GONE
            }
        }
    }

    private fun bindFocusAndPlaying(holder: ChannelVH, position: Int, ch: Channel) {
        val isFocused = position == host.focusedChannelIndex
        val isActiveFocus = isFocused && host.activeColumn == DrawerColumn.Channels
        val selKey = host.snapshot.selectedChannelKey
        val isPlaying = if (selKey != null) {
            ChannelGrouper.channelIdentityKey(ch) == selKey
        } else {
            ch.url == host.snapshot.selectedChannelUrl
        }

        holder.rowBg.setColor(
            when {
                isActiveFocus -> NativeChannelDrawerView.COLOR_FOCUS_BG
                isFocused -> NativeChannelDrawerView.COLOR_INACTIVE_SELECTED_BG
                isPlaying -> NativeChannelDrawerView.COLOR_PLAYING_BG
                else -> Color.TRANSPARENT
            }
        )
        holder.itemView.contentDescription = if (isActiveFocus) {
            "drawer_focused_channel:${ch.title}"
        } else {
            "drawer_channel:${ch.title}"
        }

        val accentText = if (isPlaying) NativeChannelDrawerView.COLOR_ACCENT_BLUE else NativeChannelDrawerView.COLOR_TEXT_PRIMARY
        holder.titleTv.setTextColor(accentText)
        holder.titleTv.typeface = if (isPlaying || isActiveFocus) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        holder.numTv.setTextColor(if (isPlaying) NativeChannelDrawerView.COLOR_ACCENT_BLUE else if (isActiveFocus) NativeChannelDrawerView.COLOR_TEXT_PRIMARY else NativeChannelDrawerView.COLOR_TEXT_MUTED)
        holder.programTv.setTextColor(if (isActiveFocus) NativeChannelDrawerView.COLOR_TEXT_SECONDARY else NativeChannelDrawerView.COLOR_TEXT_MUTED)
        // 仅当前播放频道的进度条亮品牌蓝，其余频道保持低调灰白
        holder.progressFillBg.setColor(if (isPlaying) NativeChannelDrawerView.COLOR_ACCENT_BLUE else NativeChannelDrawerView.COLOR_PROGRESS_FILL_IDLE)
        host.applyFocusedMarquee(holder.titleTv, isActiveFocus)
        host.applyFocusedMarquee(holder.programTv, isActiveFocus)
    }

    override fun onViewRecycled(holder: ChannelVH) {
        holder.logoJob?.cancel()
        holder.logoJob = null
        holder.boundLogoUrl = ""
        holder.titleTv.isSelected = false
        holder.programTv.isSelected = false
        super.onViewRecycled(holder)
    }
}

internal class ChannelVH(
    root: View,
    val rowBg: GradientDrawable,
    val numTv: TextView,
    val logoImg: ImageView,
    val logoFallback: TextView,
    val titleTv: TextView,
    val programTv: TextView,
    val progressTrack: FrameLayout,
    val progressFill: View,
    val progressFillBg: GradientDrawable,
) : RecyclerView.ViewHolder(root) {
    var boundLogoUrl: String = ""
    var logoJob: Job? = null
}

// ── Adapter 3: Programs（严格本地时区 + 对称高亮 + 聚焦长名滚动） ─────────

internal class ProgramsAdapter(private val host: NativeDrawerAdapterHost) : RecyclerView.Adapter<ProgramVH>() {
    override fun getItemCount(): Int = host.visibleDatePrograms.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProgramVH {
        val rowBg = host.newRowBgDrawable()
        val row = LinearLayout(host.drawerContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = rowBg
            setPadding(host.dp(10), host.dp(6), host.dp(10), host.dp(6))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.programRowHeightPx).apply {
                marginStart = host.dp(8)
                marginEnd = host.dp(8)
            }
        }
        val metaRow = LinearLayout(host.drawerContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val timeTv = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * host.textScale)
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val badgeTv = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f * host.textScale)
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
        }
        metaRow.addView(timeTv)
        metaRow.addView(badgeTv)

        val titleTv = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * host.textScale)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, host.dp(2), 0, 0)
        }
        row.addView(metaRow)
        row.addView(titleTv)
        return ProgramVH(row, rowBg, timeTv, badgeTv, titleTv)
    }

    override fun onBindViewHolder(holder: ProgramVH, position: Int) {
        val prog = host.visibleDatePrograms[position]
        val localZone = ZoneId.systemDefault()
        val startStr = Instant.ofEpochMilli(prog.startMillis).atZone(localZone).format(NativeChannelDrawerView.TIME_FMT)
        val endStr = Instant.ofEpochMilli(prog.endMillis).atZone(localZone).format(NativeChannelDrawerView.TIME_FMT)
        holder.timeTv.text = "$startStr - $endStr"
        holder.titleTv.text = prog.title

        val now = System.currentTimeMillis()
        val ch = host.currentFocusedChannel()
        val hasCatchup = ch != null && CatchupHelper.available(ch, prog.startMillis, prog.endMillis, now)

        when {
            prog.startMillis <= now && now < prog.endMillis -> {
                holder.badgeTv.text = host.t("正在播出", "Live")
                holder.badgeTv.setTextColor(NativeChannelDrawerView.COLOR_ACCENT_SOFT)
                holder.badgeTv.visibility = View.VISIBLE
            }
            prog.endMillis <= now && hasCatchup -> {
                holder.badgeTv.text = host.t("回看", "Catchup")
                holder.badgeTv.setTextColor(NativeChannelDrawerView.COLOR_CATCHUP_MINT)
                holder.badgeTv.visibility = View.VISIBLE
            }
            prog.startMillis > now -> {
                holder.badgeTv.text = host.t("预告", "Soon")
                holder.badgeTv.setTextColor(NativeChannelDrawerView.COLOR_TEXT_MUTED)
                holder.badgeTv.visibility = View.VISIBLE
            }
            else -> {
                holder.badgeTv.visibility = View.GONE
            }
        }
        bindVisual(holder, position, prog, now)
    }

    override fun onBindViewHolder(holder: ProgramVH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
        } else {
            bindVisual(holder, position, host.visibleDatePrograms[position], System.currentTimeMillis())
        }
    }

    private fun bindVisual(holder: ProgramVH, position: Int, prog: EpgProgram, now: Long) {
        val isFocused = host.activeColumn == DrawerColumn.Programs && position == host.focusedProgramIndex
        val isLive = prog.startMillis <= now && now < prog.endMillis
        holder.rowBg.setColor(
            when {
                isFocused -> NativeChannelDrawerView.COLOR_FOCUS_BG
                isLive -> NativeChannelDrawerView.COLOR_PLAYING_BG
                else -> Color.TRANSPARENT
            }
        )
        holder.timeTv.setTextColor(if (isLive) NativeChannelDrawerView.COLOR_ACCENT_SOFT else if (isFocused) NativeChannelDrawerView.COLOR_TEXT_PRIMARY else NativeChannelDrawerView.COLOR_TEXT_MUTED)
        holder.titleTv.setTextColor(
            when {
                isLive -> NativeChannelDrawerView.COLOR_ACCENT_BLUE
                isFocused -> NativeChannelDrawerView.COLOR_TEXT_PRIMARY
                prog.endMillis <= now -> NativeChannelDrawerView.COLOR_TEXT_SECONDARY
                else -> NativeChannelDrawerView.COLOR_TEXT_MUTED
            }
        )
        holder.titleTv.typeface = if (isFocused || isLive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        host.applyFocusedMarquee(holder.titleTv, isFocused)
    }

    override fun onViewRecycled(holder: ProgramVH) {
        holder.titleTv.isSelected = false
        super.onViewRecycled(holder)
    }
}

internal class ProgramVH(
    root: View,
    val rowBg: GradientDrawable,
    val timeTv: TextView,
    val badgeTv: TextView,
    val titleTv: TextView,
) : RecyclerView.ViewHolder(root)

// ── Adapter 4: Dates（对称高亮焦点） ─────────────────────────────────────

internal class DatesAdapter(private val host: NativeDrawerAdapterHost) : RecyclerView.Adapter<DateVH>() {
    override fun getItemCount(): Int = host.availableDates.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DateVH {
        val rowBg = host.newRowBgDrawable()
        val row = LinearLayout(host.drawerContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rowBg
            setPadding(host.dp(12), 0, host.dp(12), 0)
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dateRowHeightPx).apply {
                marginStart = host.dp(6)
                marginEnd = host.dp(6)
            }
        }
        val label = TextView(host.drawerContext).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * host.textScale)
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(label)
        return DateVH(row, rowBg, label)
    }

    override fun onBindViewHolder(holder: DateVH, position: Int) {
        val d = host.availableDates[position]
        holder.label.text = host.formatLocalDateLabel(d, ZoneId.systemDefault())
        bindVisual(holder, position, d)
    }

    override fun onBindViewHolder(holder: DateVH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
        } else {
            bindVisual(holder, position, host.availableDates[position])
        }
    }

    private fun bindVisual(holder: DateVH, position: Int, d: LocalDate) {
        val isFocused = host.activeColumn == DrawerColumn.Dates && position == host.focusedDateIndex
        val isSelected = d == host.selectedDate
        holder.rowBg.setColor(
            when {
                isFocused -> NativeChannelDrawerView.COLOR_FOCUS_BG
                isSelected -> NativeChannelDrawerView.COLOR_INACTIVE_SELECTED_BG
                else -> Color.TRANSPARENT
            }
        )
        holder.label.setTextColor(
            when {
                isSelected -> NativeChannelDrawerView.COLOR_ACCENT_BLUE
                isFocused -> NativeChannelDrawerView.COLOR_TEXT_PRIMARY
                else -> NativeChannelDrawerView.COLOR_TEXT_SECONDARY
            }
        )
        holder.label.typeface = if (isFocused || isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
}

internal class DateVH(
    root: View,
    val rowBg: GradientDrawable,
    val label: TextView,
) : RecyclerView.ViewHolder(root)

