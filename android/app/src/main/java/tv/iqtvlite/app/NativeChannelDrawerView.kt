package tv.iqtvlite.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * 原生 Android [RecyclerView] 多列选台抽屉（60fps 弱机性能底座）。
 *
 * 设计要点：
 * 1. **自然有界居中滚动（无首尾大段空白）**：
 *    通过 [boundedCenterOffset] 计算自然滚动偏移：首屏前几台紧贴顶部、末屏最后几台紧贴底部、
 *    中段频道自动保持在视口正中；彻底消除顶部空白，兼具舒适视野与居中浏览体验；
 * 2. **逐级展开与干净边界**：
 *    初始展示频道+节目单；向左展开分组时自动收起节目单；多源时在分组列再向左才逐级展开播放源；
 *    面板右缘干净利落，无渐变拖尾；
 * 3. **对称高亮焦点（无冗余蓝色竖标）**：
 *    所有行左右完全对称，仅以清晰的磨砂高亮底色表达焦点；品牌蓝仅用于正在播放的频道与直播节目；
 * 4. **聚焦长名跑马灯**：
 *    过长的节目名/频道名在被聚焦时按 [PerfPolicy.MARQUEE_ITERATIONS] 有界水平滚动，失焦即停；
 * 5. **严格本地时区 EPG + 零重组**：
 *    统一按 [ZoneId.systemDefault] 格式化时刻与日期；由 `PlayerActivity.dispatchKeyEvent` 同步直达 [handleKeyEvent]。
 */
class NativeChannelDrawerView(context: Context) : LinearLayout(context) {

    data class Snapshot(
        val sources: List<PlaylistSource> = emptyList(),
        val activeSourceId: String? = null,
        val browsingSourceId: String? = null,
        val sourceLoading: Boolean = false,
        val groups: List<String> = emptyList(),
        val selectedGroup: String = SidebarState.ALL_GROUP,
        val channels: List<Channel> = emptyList(),
        val channelNumbers: Map<String, Int> = emptyMap(),
        val selectedChannelUrl: String? = null,
        val selectedChannelKey: String? = null,
        val nowProgramByChannelUrl: Map<String, NowProgramUi> = emptyMap(),
        val epgData: EpgData? = null,
        val epgVersion: Int = 0,
        val epgOffsetMinutes: Int = 0,
        val epgProgramProvider: (suspend (Channel) -> List<EpgProgram>)? = null,
        val epgSourceConfigured: Boolean = true,
        val epgLoadFailed: Boolean = false,
        val initialFocusUrl: String? = null,
        val uiScale: UiScalePreset = UiScalePreset.DEFAULT,
        val uiTransparencyPct: Int = 18,
        val lang: AppLang = AppLang.ZH,
        val favoriteUrls: Set<String> = emptySet(),
        val epgEnabled: Boolean = true,
        val drawerEpgMode: DrawerEpgMode = DrawerEpgMode.DEFAULT,
    )

    interface Listener {
        fun onPreviewSource(source: PlaylistSource) {}
        fun onSelectSource(source: PlaylistSource)
        fun onSelectGroup(group: String, resetFocus: Boolean)
        fun onSelectChannel(channel: Channel)
        fun onToggleFavorite(channel: Channel) {}
        fun onPlayProgram(request: CatchupPlayRequest)
        fun onClose()
        fun onActiveColumnChanged(column: DrawerColumn)
        fun onFocusedChannelChanged(url: String)
    }

    var listener: Listener? = null

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var snapshot = Snapshot()
    private var isOpen = false

    private var activeColumn: DrawerColumn = DrawerColumn.Channels
    private var showGroups = false
    private var showDates = false
    private var programsExpanded = false
    private var focusProgramsOnLoadUrl: String? = null

    private var focusedSourceIndex = 0
    private var focusedGroupIndex = 0
    private var focusedChannelIndex = 0
    private var focusedProgramIndex = 0
    private var focusedDateIndex = 0

    // EPG 缓存按 epgVersion + epgOffsetMinutes 分代，永不缓存空载期假空结果
    private var cachedEpgVersion = -1
    private var cachedEpgOffsetMinutes = 0
    private val epgCache = object : LinkedHashMap<String, List<EpgProgram>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<EpgProgram>>?): Boolean = size > 128
    }
    private var loadedEpgChannelUrl: String? = null
    private var loadedEpgAllPrograms: List<EpgProgram> = emptyList()
    private var loadedEpgByDate: Map<LocalDate, List<EpgProgram>> = emptyMap()
    private var availableDates: List<LocalDate> = emptyList()
    private var selectedDate: LocalDate? = null
    private var visibleDatePrograms: List<EpgProgram> = emptyList()
    private var epgLoading = false

    // 增量刷新脏标记：未展开列与关闭态不触发全量 notifyDataSetChanged()，避免弱机重绑与台标闪烁。
    private var sourcesDirty = true
    private var groupsDirty = true
    private var channelsDirty = true
    private var channelsMetaDirty = false
    private var datesDirty = true

    private var epgLoadJob: Job? = null
    private var epgPrefetchJob: Job? = null
    private var prefetchJob: Job? = null
    private var pendingGroupSelectJob: Job? = null
    private var pendingGroupName: String? = null
    private var pendingSourcePreviewJob: Job? = null
    private var pendingPreviewSource: PlaylistSource? = null
    private var perfOpenAtMs = 0L

    private val density = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).roundToInt()
    private fun dpF(v: Float): Float = v * density

    private var appliedUiScale: UiScalePreset = UiScalePreset.DEFAULT
    private val textScale: Float get() = appliedUiScale.textScale
    private val logoScale: Float get() = appliedUiScale.logoScale

    private val channelRowHeightPx: Int get() = dp((66f * logoScale).roundToInt().coerceIn(56, 78))
    private val groupRowHeightPx: Int get() = dp((46f * textScale).roundToInt().coerceIn(40, 54))
    private val programRowHeightPx: Int get() = dp((58f * textScale).roundToInt().coerceIn(50, 68))
    private val dateRowHeightPx: Int get() = dp((44f * textScale).roundToInt().coerceIn(38, 52))
    private val channelLogoWidthPx: Int get() = dp((58f * logoScale).roundToInt())
    private val channelLogoHeightPx: Int get() = dp((36f * logoScale).roundToInt())

    // 视图组件
    private val sourcesPanel: LinearLayout
    private val sourcesHeaderView: LinearLayout
    private val sourcesTitleView: TextView
    private val sourcesCountView: TextView
    private val sourcesRecycler: RecyclerView
    private val sourcesLm = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
    private val sourcesAdapter = SourcesAdapter()

    private val groupsPanel: LinearLayout
    private val groupsHeaderView: LinearLayout
    private val groupsTitleView: TextView
    private val groupsCountView: TextView
    private val groupsRecycler: RecyclerView
    private val groupsLm = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
    private val groupsAdapter = GroupsAdapter()

    private val channelsPanel: LinearLayout
    private val channelsHeaderView: LinearLayout
    private val channelsTitleView: TextView
    private val channelsCountView: TextView
    private val channelsRecycler: RecyclerView
    private val channelsLm = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
    private val channelsAdapter = ChannelsAdapter()

    private val programsPanel: LinearLayout
    private val programsHeaderView: LinearLayout
    private val programsChannelTitleView: TextView
    private val programsSubtitleView: TextView
    private val programsEmptyView: TextView
    private val programsRecycler: RecyclerView
    private val programsLm = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
    private val programsAdapter = ProgramsAdapter()

    private val datesPanel: LinearLayout
    private val datesHeaderView: LinearLayout
    private val datesTitleView: TextView
    private val datesRecycler: RecyclerView
    private val datesLm = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
    private val datesAdapter = DatesAdapter()

    private val headerHeightPx: Int
        get() {
            val sysFontScale = resources.configuration.fontScale.coerceIn(1.0f, 1.35f)
            return dp((52f * textScale * sysFontScale).roundToInt().coerceIn(52, 72))
        }

    private fun newRowBgDrawable(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(6f)
        setColor(Color.TRANSPARENT)
    }

    init {
        orientation = HORIZONTAL
        visibility = GONE
        isClickable = false
        isFocusable = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        contentDescription = "native_channel_drawer"

        // ── 0. 播放源列（仅在分组列继续按 LEFT 时逐级展开，多源 ≥2 可用） ─────
        sourcesPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(COLOR_SURFACE_DEEP)
            visibility = GONE
            layoutParams = LayoutParams(dp(148), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val sourcesHeader = buildColumnHeader("播放源", "").also {
            sourcesHeaderView = it.first
            sourcesTitleView = it.first.getChildAt(0) as TextView
            sourcesCountView = it.second
        }
        sourcesPanel.addView(sourcesHeader.first)
        sourcesRecycler = buildRecycler(sourcesLm, sourcesAdapter).apply {
            contentDescription = "drawer_sources_list"
            setPadding(0, dp(6), 0, dp(6))
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    alignRecyclerToRowHeight(this, groupRowHeightPx)
                    post { if (isOpen) scrollSourceBounded(focusedSourceIndex) }
                }
            }
        }
        sourcesPanel.addView(sourcesRecycler, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(sourcesPanel)

        // ── 1. 分组列（按 LEFT 展开，展开时自动收起右侧节目单） ───────────────
        groupsPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(COLOR_SURFACE_SOLID)
            visibility = GONE
            layoutParams = LayoutParams(dp(156), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val groupsHeader = buildColumnHeader("分组", "").also {
            groupsHeaderView = it.first
            groupsTitleView = it.first.getChildAt(0) as TextView
            groupsCountView = it.second
        }
        groupsPanel.addView(groupsHeader.first)
        groupsRecycler = buildRecycler(groupsLm, groupsAdapter).apply {
            setPadding(0, dp(6), 0, dp(6))
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    alignRecyclerToRowHeight(this, groupRowHeightPx)
                    post { if (isOpen) scrollGroupBounded(focusedGroupIndex) }
                }
            }
        }
        groupsPanel.addView(groupsRecycler, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(groupsPanel)

        // ── 2. 频道列（自然有界居中滚动，整行对齐零截断，支持小/中/大缩放） ────
        channelsPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(COLOR_SURFACE_SOLID)
            layoutParams = LayoutParams(dp(278), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val channelsHeader = buildColumnHeader("全部", "0/0")
        channelsHeaderView = channelsHeader.first
        channelsTitleView = channelsHeader.first.getChildAt(0) as TextView
        channelsCountView = channelsHeader.second
        channelsPanel.addView(channelsHeader.first)
        channelsRecycler = buildRecycler(channelsLm, channelsAdapter).apply {
            contentDescription = "drawer_channels_list"
            setPadding(0, dp(6), 0, dp(6))
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    alignRecyclerToRowHeight(this, channelRowHeightPx)
                    post { if (isOpen) scrollChannelBounded(focusedChannelIndex) }
                }
            }
        }
        channelsPanel.addView(channelsRecycler, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(channelsPanel)

        // ── 3. 节目单列（紧凑 216dp，干净边界，无右缘渐变拖尾） ───────────────
        programsPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(COLOR_SURFACE_TRANSLUCENT)
            layoutParams = LayoutParams(dp(216), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        programsHeaderView = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(6))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerHeightPx)
        }
        programsChannelTitleView = TextView(context).apply {
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        programsSubtitleView = TextView(context).apply {
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
        }
        programsHeaderView.addView(programsChannelTitleView)
        programsHeaderView.addView(programsSubtitleView)
        programsPanel.addView(programsHeaderView)

        val programsContentBox = FrameLayout(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        programsRecycler = buildRecycler(programsLm, programsAdapter).apply {
            contentDescription = "drawer_programs_list"
            setPadding(0, dp(6), 0, dp(6))
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    alignRecyclerToRowHeight(this, programRowHeightPx)
                    post { if (isOpen) scrollProgramBounded(focusedProgramIndex) }
                }
            }
        }
        programsEmptyView = TextView(context).apply {
            text = "暂无节目单"
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            visibility = GONE
        }
        programsContentBox.addView(
            programsRecycler,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        programsContentBox.addView(
            programsEmptyView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        programsPanel.addView(programsContentBox)
        addView(programsPanel)

        // ── 4. 日期列（在节目列按 RIGHT 展开，干净边界） ──────────────────────
        datesPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(COLOR_SURFACE_TRANSLUCENT)
            visibility = GONE
            layoutParams = LayoutParams(dp(104), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val datesHeader = buildColumnHeader("日期", "").also {
            datesHeaderView = it.first
            datesTitleView = it.first.getChildAt(0) as TextView
        }
        datesPanel.addView(datesHeader.first)
        datesRecycler = buildRecycler(datesLm, datesAdapter).apply {
            setPadding(0, dp(6), 0, dp(6))
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    alignRecyclerToRowHeight(this, dateRowHeightPx)
                }
            }
        }
        datesPanel.addView(datesRecycler, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(datesPanel)
    }

    private fun buildColumnHeader(title: String, rightText: String): Pair<LinearLayout, TextView> {
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(12), dp(6))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerHeightPx)
        }
        val titleTv = TextView(context).apply {
            text = title
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val rightTv = TextView(context).apply {
            text = rightText
            setTextColor(COLOR_TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            isSingleLine = true
        }
        header.addView(titleTv)
        header.addView(rightTv)
        return header to rightTv
    }

    private fun buildRecycler(lm: LinearLayoutManager, rvAdapter: RecyclerView.Adapter<*>): RecyclerView {
        return RecyclerView(context).apply {
            layoutManager = lm
            adapter = rvAdapter
            setHasFixedSize(true)
            itemAnimator = null
            clipToPadding = true
            overScrollMode = View.OVER_SCROLL_NEVER
            setItemViewCacheSize(12)
            isFocusable = false
            isFocusableInTouchMode = false
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (scope.coroutineContext[Job]?.isActive != true) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }
    }

    override fun onDetachedFromWindow() {
        epgLoadJob?.cancel()
        epgPrefetchJob?.cancel()
        prefetchJob?.cancel()
        pendingGroupSelectJob?.cancel()
        pendingGroupName = null
        pendingSourcePreviewJob?.cancel()
        pendingPreviewSource = null
        scope.cancel()
        super.onDetachedFromWindow()
    }

    private fun applyUiScale(scale: UiScalePreset) {
        appliedUiScale = scale
        val sourcesW = when (scale) {
            UiScalePreset.SMALL -> dp(136)
            UiScalePreset.MEDIUM -> dp(148)
            UiScalePreset.LARGE -> dp(168)
        }
        val groupsW = when (scale) {
            UiScalePreset.SMALL -> dp(148)
            UiScalePreset.MEDIUM -> dp(158)
            UiScalePreset.LARGE -> dp(178)
        }
        val channelsW = when (scale) {
            UiScalePreset.SMALL -> dp(254)
            UiScalePreset.MEDIUM -> dp(278)
            UiScalePreset.LARGE -> dp(312)
        }
        val programsW = when (scale) {
            UiScalePreset.SMALL -> dp(204)
            UiScalePreset.MEDIUM -> dp(220)
            UiScalePreset.LARGE -> dp(248)
        }
        val datesW = when (scale) {
            UiScalePreset.SMALL -> dp(98)
            UiScalePreset.MEDIUM -> dp(106)
            UiScalePreset.LARGE -> dp(120)
        }
        (sourcesPanel.layoutParams as? LayoutParams)?.width = sourcesW
        (groupsPanel.layoutParams as? LayoutParams)?.width = groupsW
        (channelsPanel.layoutParams as? LayoutParams)?.width = channelsW
        (programsPanel.layoutParams as? LayoutParams)?.width = programsW
        (datesPanel.layoutParams as? LayoutParams)?.width = datesW
        val nextHeaderH = headerHeightPx
        for (hdr in arrayOf(sourcesHeaderView, groupsHeaderView, channelsHeaderView, programsHeaderView, datesHeaderView)) {
            (hdr.layoutParams as? LayoutParams)?.height = nextHeaderH
        }
        sourcesTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * scale.textScale)
        sourcesCountView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * scale.textScale)
        groupsTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * scale.textScale)
        groupsCountView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * scale.textScale)
        datesTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * scale.textScale)
        channelsTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * scale.textScale)
        channelsCountView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * scale.textScale)
        programsChannelTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * scale.textScale)
        programsSubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale.textScale)

        // 清空复用池并重绑适配器，确保所有行高、台标与字号立即切换至新档位
        sourcesRecycler.recycledViewPool.clear()
        groupsRecycler.recycledViewPool.clear()
        channelsRecycler.recycledViewPool.clear()
        programsRecycler.recycledViewPool.clear()
        datesRecycler.recycledViewPool.clear()
        sourcesRecycler.adapter = sourcesAdapter
        groupsRecycler.adapter = groupsAdapter
        channelsRecycler.adapter = channelsAdapter
        programsRecycler.adapter = programsAdapter
        datesRecycler.adapter = datesAdapter
        sourcesDirty = !isOpen
        groupsDirty = !isOpen
        channelsDirty = !isOpen
        channelsMetaDirty = false
        datesDirty = !isOpen
        alignRecyclerToRowHeight(sourcesRecycler, groupRowHeightPx)
        alignRecyclerToRowHeight(groupsRecycler, groupRowHeightPx)
        alignRecyclerToRowHeight(channelsRecycler, channelRowHeightPx)
        alignRecyclerToRowHeight(programsRecycler, programRowHeightPx)
        alignRecyclerToRowHeight(datesRecycler, dateRowHeightPx)
        requestLayout()
        if (isOpen) {
            scrollChannelBounded(focusedChannelIndex)
            scrollProgramBounded(focusedProgramIndex)
        }
    }

    // ── 数据与开合控制 ───────────────────────────────────────────────────────

    private fun t(zh: String, en: String): String =
        if (snapshot.lang == AppLang.EN) en else zh

    private fun displayGroupLabel(raw: String): String {
        if (snapshot.lang != AppLang.EN) return raw
        return when (raw) {
            SidebarState.ALL_GROUP -> "All"
            SidebarState.FAVORITES_GROUP -> "Favorites"
            "央视频道" -> "CCTV"
            "卫视频道" -> "Satellite TV"
            "卡通频道" -> "Kids"
            "其他频道" -> "Other"
            "未分组" -> "Ungrouped"
            else -> raw
        }
    }

    private fun applyLocalizedStaticHeaders() {
        sourcesTitleView.text = t("播放源", "Sources")
        groupsTitleView.text = t("分组", "Groups")
        datesTitleView.text = t("日期", "Date")
        channelsTitleView.text = displayGroupLabel(snapshot.selectedGroup)
        sourcesCountView.text = "${snapshot.sources.size}"
        updateGroupsRightHint()
    }

    private fun updateGroupsRightHint() {
        groupsCountView.text = "${snapshot.groups.size}"
        groupsCountView.setTextColor(COLOR_TEXT_MUTED)
    }

    private fun applySurfaceTransparency(pct: Int) {
        val factor = Prefs.uiSurfaceAlpha(pct)
        fun scaled(argb: Int): Int {
            val baseAlpha = (argb ushr 24) and 0xFF
            val alpha = (baseAlpha * factor).toInt().coerceIn(0x40, 0xFF)
            return (alpha shl 24) or (argb and 0x00FFFFFF)
        }
        val deep = scaled(COLOR_SURFACE_DEEP)
        val solid = scaled(COLOR_SURFACE_SOLID)
        val translucent = scaled(COLOR_SURFACE_TRANSLUCENT)
        sourcesPanel.setBackgroundColor(deep)
        groupsPanel.setBackgroundColor(solid)
        channelsPanel.setBackgroundColor(solid)
        programsPanel.setBackgroundColor(translucent)
        datesPanel.setBackgroundColor(translucent)
    }

    private fun effectiveProgramsPanelVisible(): Boolean {
        if (showGroups) return false
        return when (EpgDisplayPolicy.effectiveDrawerMode(snapshot.epgEnabled, snapshot.drawerEpgMode)) {
            DrawerEpgMode.ALWAYS_SHOW -> true
            DrawerEpgMode.ON_DEMAND_RIGHT -> programsExpanded
            DrawerEpgMode.HIDDEN -> false
        }
    }

    private fun resolveEffectivePrograms(ch: Channel, programs: List<EpgProgram>): List<EpgProgram> {
        val epgSettled = !snapshot.epgSourceConfigured || snapshot.epgLoadFailed || snapshot.epgVersion > 0
        return if (programs.isEmpty() && epgSettled && CatchupHelper.supportsCatchup(ch)) {
            CatchupHelper.generateHourlyFallbackPrograms(
                channel = ch,
                nowMs = System.currentTimeMillis(),
                zoneId = ZoneId.systemDefault(),
                lang = snapshot.lang,
            )
        } else {
            programs
        }
    }

    fun updateSnapshot(newSnapshot: Snapshot) {
        val prev = snapshot
        snapshot = newSnapshot

        if (newSnapshot.uiScale != appliedUiScale) {
            applyUiScale(newSnapshot.uiScale)
        }
        if (prev.uiTransparencyPct != newSnapshot.uiTransparencyPct) {
            applySurfaceTransparency(newSnapshot.uiTransparencyPct)
        }

        if (newSnapshot.epgVersion != cachedEpgVersion || newSnapshot.epgOffsetMinutes != cachedEpgOffsetMinutes) {
            cachedEpgVersion = newSnapshot.epgVersion
            cachedEpgOffsetMinutes = newSnapshot.epgOffsetMinutes
            epgPrefetchJob?.cancel()
            epgCache.clear()
            loadedEpgChannelUrl = null
        }

        val langChanged = prev.lang != newSnapshot.lang
        val sourcesListChanged = prev.sources != newSnapshot.sources
        val sourcesChanged = sourcesListChanged ||
            prev.activeSourceId != newSnapshot.activeSourceId ||
            prev.browsingSourceId != newSnapshot.browsingSourceId
        val sourceLoadingChanged = prev.sourceLoading != newSnapshot.sourceLoading
        val groupsListChanged = prev.groups != newSnapshot.groups
        val groupsChanged = groupsListChanged || prev.selectedGroup != newSnapshot.selectedGroup
        val channelsChanged = (prev.channels !== newSnapshot.channels && prev.channels != newSnapshot.channels) ||
            (prev.channelNumbers !== newSnapshot.channelNumbers && prev.channelNumbers != newSnapshot.channelNumbers)
        val playingChanged = prev.selectedChannelKey != newSnapshot.selectedChannelKey ||
            prev.selectedChannelUrl != newSnapshot.selectedChannelUrl
        val nowProgramsChanged = prev.nowProgramByChannelUrl !== newSnapshot.nowProgramByChannelUrl
        val favoritesChanged = prev.favoriteUrls != newSnapshot.favoriteUrls
        val epgEnabledChanged = prev.epgEnabled != newSnapshot.epgEnabled
        val drawerEpgModeChanged = prev.drawerEpgMode != newSnapshot.drawerEpgMode
        val epgDisplayChanged = epgEnabledChanged || drawerEpgModeChanged

        if (epgDisplayChanged) {
            val mode = EpgDisplayPolicy.effectiveDrawerMode(newSnapshot.epgEnabled, newSnapshot.drawerEpgMode)
            when (mode) {
                DrawerEpgMode.HIDDEN -> {
                    epgLoadJob?.cancel()
                    epgPrefetchJob?.cancel()
                    epgLoading = false
                    focusProgramsOnLoadUrl = null
                    programsExpanded = false
                    showDates = false
                    datesPanel.visibility = GONE
                    programsPanel.visibility = GONE
                    if (activeColumn == DrawerColumn.Programs || activeColumn == DrawerColumn.Dates) {
                        setActiveColumnInternal(DrawerColumn.Channels)
                        refreshColumnHighlights()
                    }
                }
                DrawerEpgMode.ALWAYS_SHOW -> {
                    programsExpanded = false
                    focusProgramsOnLoadUrl = null
                    if (isOpen && !showGroups) {
                        programsPanel.visibility = VISIBLE
                    }
                }
                DrawerEpgMode.ON_DEMAND_RIGHT -> {
                    focusProgramsOnLoadUrl = null
                    if (isOpen && activeColumn != DrawerColumn.Programs && activeColumn != DrawerColumn.Dates) {
                        programsExpanded = false
                        showDates = false
                        datesPanel.visibility = GONE
                        programsPanel.visibility = GONE
                    }
                }
            }
        }

        applyLocalizedStaticHeaders()

        if (sourcesChanged) {
            val prevFocusSource = focusedSourceIndex
            val shownSourceId = newSnapshot.browsingSourceId ?: newSnapshot.activeSourceId
            if (activeColumn != DrawerColumn.Sources) {
                focusedSourceIndex = newSnapshot.sources.indexOfFirst { it.id == shownSourceId }.coerceAtLeast(0)
            } else {
                focusedSourceIndex = focusedSourceIndex.coerceIn(0, (newSnapshot.sources.size - 1).coerceAtLeast(0))
            }
            if (!isOpen || sourcesPanel.visibility != VISIBLE) {
                if (sourcesListChanged) sourcesDirty = true
                if (isOpen && activeColumn == DrawerColumn.Sources && newSnapshot.sources.size < 2) {
                    sourcesPanel.visibility = GONE
                    setActiveColumnInternal(DrawerColumn.Groups)
                }
            } else {
                if (activeColumn == DrawerColumn.Sources && newSnapshot.sources.size < 2) {
                    sourcesPanel.visibility = GONE
                    setActiveColumnInternal(DrawerColumn.Groups)
                } else if (activeColumn != DrawerColumn.Sources) {
                    sourcesPanel.visibility = GONE
                }
                if (sourcesListChanged || sourcesDirty) {
                    sourcesDirty = false
                    sourcesAdapter.notifyDataSetChanged()
                } else {
                    val affected = LinkedHashSet<Int>(4)
                    if (prevFocusSource in newSnapshot.sources.indices) affected.add(prevFocusSource)
                    if (focusedSourceIndex in newSnapshot.sources.indices) affected.add(focusedSourceIndex)
                    newSnapshot.sources.indexOfFirst { it.id == prev.activeSourceId }.takeIf { it >= 0 }?.let { affected.add(it) }
                    newSnapshot.sources.indexOfFirst { it.id == newSnapshot.activeSourceId }.takeIf { it >= 0 }?.let { affected.add(it) }
                    for (idx in affected) sourcesAdapter.notifyItemChanged(idx, PAYLOAD_FOCUS)
                }
            }
        }

        if (groupsChanged) {
            if (!(activeColumn == DrawerColumn.Groups && !groupsListChanged)) {
                val prevFocusGroup = focusedGroupIndex
                focusedGroupIndex = newSnapshot.groups.indexOf(newSnapshot.selectedGroup).coerceAtLeast(0)
                if (!isOpen || groupsPanel.visibility != VISIBLE) {
                    if (groupsListChanged) groupsDirty = true
                } else if (groupsListChanged || groupsDirty) {
                    groupsDirty = false
                    groupsAdapter.notifyDataSetChanged()
                } else {
                    val affected = LinkedHashSet<Int>(4)
                    if (prevFocusGroup in newSnapshot.groups.indices) affected.add(prevFocusGroup)
                    if (focusedGroupIndex in newSnapshot.groups.indices) affected.add(focusedGroupIndex)
                    newSnapshot.groups.indexOf(prev.selectedGroup).takeIf { it >= 0 }?.let { affected.add(it) }
                    for (idx in affected) groupsAdapter.notifyItemChanged(idx, PAYLOAD_FOCUS)
                }
            }
        }

        if (langChanged) {
            if (isOpen) {
                if (groupsPanel.visibility == VISIBLE) {
                    groupsDirty = false
                    groupsAdapter.notifyDataSetChanged()
                } else {
                    groupsDirty = true
                }
                programsAdapter.notifyDataSetChanged()
                if (datesPanel.visibility == VISIBLE) {
                    datesDirty = false
                    datesAdapter.notifyDataSetChanged()
                } else {
                    datesDirty = true
                }
                selectedDate?.let { d ->
                    programsSubtitleView.text = formatLocalDateLabel(d, ZoneId.systemDefault())
                }
            } else {
                groupsDirty = true
                datesDirty = true
            }
        }

        if (channelsChanged) {
            val prevFocusedUrl = prev.channels.getOrNull(focusedChannelIndex)?.url
            val anchorUrl = prevFocusedUrl
                ?.takeIf { u -> newSnapshot.channels.any { it.url == u } }
                ?: newSnapshot.initialFocusUrl?.takeIf { u -> newSnapshot.channels.any { it.url == u } }
                ?: newSnapshot.selectedChannelUrl?.takeIf { u -> newSnapshot.channels.any { it.url == u } }
            focusedChannelIndex = if (anchorUrl != null) {
                newSnapshot.channels.indexOfFirst { it.url == anchorUrl }.coerceAtLeast(0)
            } else 0
            if (isOpen) {
                channelsDirty = false
                channelsMetaDirty = false
                channelsAdapter.notifyDataSetChanged()
                scrollChannelBounded(focusedChannelIndex)
                updateChannelCounter()
                if (effectiveProgramsPanelVisible()) scheduleEpgLoad(immediate = true)
            } else {
                channelsDirty = true
                channelsMetaDirty = false
            }
        } else if (epgEnabledChanged) {
            if (isOpen) {
                channelsAdapter.notifyItemRangeChanged(0, newSnapshot.channels.size, PAYLOAD_NOW_OR_PLAYING)
            } else {
                channelsMetaDirty = true
            }
        } else if (playingChanged || nowProgramsChanged || favoritesChanged) {
            if (isOpen) {
                val changedIndices = computeChangedChannelIndices(
                    channels = newSnapshot.channels,
                    prevSelectedKey = prev.selectedChannelKey,
                    prevSelectedUrl = prev.selectedChannelUrl,
                    prevFavorites = prev.favoriteUrls,
                    prevNowPrograms = prev.nowProgramByChannelUrl,
                    newSelectedKey = newSnapshot.selectedChannelKey,
                    newSelectedUrl = newSnapshot.selectedChannelUrl,
                    newFavorites = newSnapshot.favoriteUrls,
                    newNowPrograms = newSnapshot.nowProgramByChannelUrl,
                )
                notifyChangedChannelRows(changedIndices)
            } else {
                channelsMetaDirty = true
            }
        }
        if (isOpen && sourceLoadingChanged) {
            updateChannelCounter()
        }

        if (isOpen && effectiveProgramsPanelVisible() &&
            (prev.epgVersion != newSnapshot.epgVersion ||
                prev.epgOffsetMinutes != newSnapshot.epgOffsetMinutes ||
                epgDisplayChanged)
        ) {
            scheduleEpgLoad(immediate = true)
        }
    }

    fun setOpen(open: Boolean) {
        if (isOpen == open) return
        isOpen = open
        if (!open) {
            epgLoadJob?.cancel()
            epgPrefetchJob?.cancel()
            prefetchJob?.cancel()
            pendingGroupSelectJob?.cancel()
            pendingGroupSelectJob = null
            pendingGroupName = null
            pendingSourcePreviewJob?.cancel()
            pendingSourcePreviewJob = null
            pendingPreviewSource = null
            focusProgramsOnLoadUrl = null
            programsExpanded = false
            epgLoading = false
            LogoLoader.logPerfCounters(drawerOpen = false)
            val tClose = SystemClock.elapsedRealtime()
            visibility = GONE
            showGroups = false
            showDates = false
            sourcesPanel.visibility = GONE
            groupsPanel.visibility = GONE
            programsPanel.visibility = GONE
            datesPanel.visibility = GONE
            setActiveColumnInternal(DrawerColumn.Channels)
            PerfTrace.d { "drawer_close ms=${SystemClock.elapsedRealtime() - tClose}" }
            return
        }

        perfOpenAtMs = SystemClock.elapsedRealtime()
        showGroups = false
        showDates = false
        programsExpanded = false
        focusProgramsOnLoadUrl = null
        sourcesPanel.visibility = GONE
        groupsPanel.visibility = GONE
        programsPanel.visibility = if (effectiveProgramsPanelVisible()) VISIBLE else GONE
        datesPanel.visibility = GONE
        setActiveColumnInternal(DrawerColumn.Channels)

        focusedSourceIndex = snapshot.sources.indexOfFirst { it.id == snapshot.activeSourceId }.coerceAtLeast(0)
        focusedGroupIndex = snapshot.groups.indexOf(snapshot.selectedGroup).coerceAtLeast(0)
        applyLocalizedStaticHeaders()

        val channels = snapshot.channels
        val selKey = snapshot.selectedChannelKey
        val selUrl = snapshot.selectedChannelUrl
        val playingIdx = if (selKey != null || selUrl != null) {
            channels.indexOfFirst { ch ->
                (selKey != null && ChannelGrouper.channelIdentityKey(ch) == selKey) ||
                    (selUrl != null && ch.url == selUrl)
            }
        } else -1

        val prevFocusedChannel = focusedChannelIndex
        focusedChannelIndex = if (playingIdx >= 0) {
            playingIdx
        } else {
            val knownUrls = HashSet<String>(channels.size * 2).apply { for (c in channels) add(c.url) }
            val targetUrl = PerfPolicy.drawerOpenPositionAnchor(
                playingUrl = selUrl,
                browseAnchor = snapshot.initialFocusUrl ?: selUrl,
                knownUrls = knownUrls,
            ) ?: channels.firstOrNull()?.url
            if (targetUrl != null) {
                channels.indexOfFirst { it.url == targetUrl }.coerceAtLeast(0)
            } else 0
        }

        visibility = VISIBLE
        when {
            channelsDirty -> {
                channelsDirty = false
                channelsMetaDirty = false
                channelsAdapter.notifyDataSetChanged()
            }
            channelsMetaDirty -> {
                channelsMetaDirty = false
                channelsAdapter.notifyItemRangeChanged(0, channels.size, PAYLOAD_NOW_OR_PLAYING)
            }
            else -> {
                notifyFocusMove(channelsAdapter, prevFocusedChannel, focusedChannelIndex)
            }
        }
        updateChannelCounter()
        // 首次冷开在首次 layout 前即写入目标位置与居中偏移，确保第 1 帧直接落位，零闪跳到第 1 台
        scrollChannelBounded(focusedChannelIndex)

        currentFocusedChannel()?.let { listener?.onFocusedChannelChanged(it.url) }
        if (effectiveProgramsPanelVisible()) {
            scheduleEpgLoad(immediate = true)
        }
        scheduleUrgentLogoPrefetch()

        post {
            if (isOpen && perfOpenAtMs > 0L) {
                val ms = SystemClock.elapsedRealtime() - perfOpenAtMs
                PerfTrace.d {
                    "drawer_open ms=$ms total=${snapshot.channels.size} groups=${snapshot.groups.size} group=${snapshot.selectedGroup}"
                }
                PerfTrace.d { "drawer_focus_locate focus=$focusedChannelIndex total=${snapshot.channels.size}" }
            }
        }
    }

    // ── 确定性电视遥控分发（< 0.5ms，零焦点死锁） ────────────────────────────

    fun handleKeyEvent(keyCode: Int): Boolean {
        if (!isOpen) return false
        if (keyCode == KeyEvent.KEYCODE_0 || keyCode == KeyEvent.KEYCODE_NUMPAD_0) {
            return jumpToPlayingChannel()
        }
        return when (activeColumn) {
            DrawerColumn.Sources -> handleSourcesKey(keyCode)
            DrawerColumn.Groups -> handleGroupsKey(keyCode)
            DrawerColumn.Channels -> handleChannelsKey(keyCode)
            DrawerColumn.Programs -> handleProgramsKey(keyCode)
            DrawerColumn.Dates -> handleDatesKey(keyCode)
        }
    }

    /** 抽屉内按数字 0 键：一键定位并滚动回当前正在播放的频道。 */
    private fun jumpToPlayingChannel(): Boolean {
        val selUrl = snapshot.selectedChannelUrl
        val selKey = snapshot.selectedChannelKey
        val idx = snapshot.channels.indexOfFirst { ch ->
            (selKey != null && ChannelGrouper.channelIdentityKey(ch) == selKey) ||
                (selUrl != null && ch.url == selUrl)
        }
        if (idx >= 0) {
            sourcesPanel.visibility = GONE
            showGroups = false
            groupsPanel.visibility = GONE
            showDates = false
            datesPanel.visibility = GONE
            programsExpanded = false
            focusProgramsOnLoadUrl = null
            programsPanel.visibility = if (effectiveProgramsPanelVisible()) VISIBLE else GONE
            val prev = focusedChannelIndex
            focusedChannelIndex = idx
            setActiveColumnInternal(DrawerColumn.Channels)
            notifyFocusMove(channelsAdapter, prev, focusedChannelIndex)
            scrollChannelBounded(focusedChannelIndex)
            channelsCountView.text = "${focusedChannelIndex + 1}/${snapshot.channels.size}"
            refreshColumnHighlights()
            currentFocusedChannel()?.let { listener?.onFocusedChannelChanged(it.url) }
            if (effectiveProgramsPanelVisible()) scheduleEpgLoad(immediate = true)
            return true
        }
        // 若当前分类下不含在播频道，切回「全部」分组以定位
        if (snapshot.selectedGroup != SidebarState.ALL_GROUP && SidebarState.ALL_GROUP in snapshot.groups) {
            showGroups = false
            groupsPanel.visibility = GONE
            programsExpanded = false
            focusProgramsOnLoadUrl = null
            programsPanel.visibility = if (effectiveProgramsPanelVisible()) VISIBLE else GONE
            setActiveColumnInternal(DrawerColumn.Channels)
            listener?.onSelectGroup(SidebarState.ALL_GROUP, false)
            return true
        }
        return true
    }

    private fun moveSourceFocus(nextIndex: Int) {
        val sources = snapshot.sources
        if (nextIndex !in sources.indices) return
        val prev = focusedSourceIndex
        focusedSourceIndex = nextIndex
        notifyFocusMove(sourcesAdapter, prev, focusedSourceIndex)
        scrollSourceBounded(focusedSourceIndex)
        val chosen = sources[focusedSourceIndex]
        pendingPreviewSource = chosen
        pendingSourcePreviewJob?.cancel()
        pendingSourcePreviewJob = scope.launch {
            delay(130L)
            val target = pendingPreviewSource
            pendingPreviewSource = null
            if (isOpen && target != null) {
                listener?.onPreviewSource(target)
            }
        }
    }

    private fun flushPendingSourcePreview() {
        pendingSourcePreviewJob?.cancel()
        pendingSourcePreviewJob = null
        pendingPreviewSource = null
    }

    private fun handleSourcesKey(keyCode: Int): Boolean {
        val sources = snapshot.sources
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (sources.isEmpty()) return true
                moveSourceFocus(if (focusedSourceIndex <= 0) sources.lastIndex else focusedSourceIndex - 1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (sources.isEmpty()) return true
                moveSourceFocus(if (focusedSourceIndex >= sources.lastIndex) 0 else focusedSourceIndex + 1)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                flushPendingSourcePreview()
                val chosen = sources.getOrNull(focusedSourceIndex) ?: return true
                val shownId = snapshot.browsingSourceId ?: snapshot.activeSourceId
                if (chosen.id != shownId) {
                    listener?.onSelectSource(chosen)
                }
                sourcesPanel.visibility = GONE
                if (chosen.id == shownId && snapshot.groups.size <= 1) {
                    showGroups = false
                    groupsPanel.visibility = GONE
                    programsExpanded = false
                    focusProgramsOnLoadUrl = null
                    programsPanel.visibility = if (effectiveProgramsPanelVisible()) VISIBLE else GONE
                    setActiveColumnInternal(DrawerColumn.Channels)
                    refreshColumnHighlights()
                    if (effectiveProgramsPanelVisible()) scheduleEpgLoad(immediate = true)
                } else {
                    setActiveColumnInternal(DrawerColumn.Groups)
                    refreshColumnHighlights()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                flushPendingSourcePreview()
                listener?.onClose()
                true
            }
            else -> false
        }
    }

    private fun moveGroupFocus(nextIndex: Int) {
        val groups = snapshot.groups
        if (nextIndex !in groups.indices) return
        val prev = focusedGroupIndex
        focusedGroupIndex = nextIndex
        notifyFocusMove(groupsAdapter, prev, focusedGroupIndex)
        scrollGroupBounded(focusedGroupIndex)
        val targetGroup = groups[focusedGroupIndex]
        pendingGroupName = targetGroup
        pendingGroupSelectJob?.cancel()
        pendingGroupSelectJob = scope.launch {
            delay(130L)
            val commitName = pendingGroupName
            pendingGroupName = null
            if (isOpen && commitName != null) {
                listener?.onSelectGroup(commitName, true)
            }
        }
    }

    private fun flushPendingGroupSelection() {
        val pending = pendingGroupName
        pendingGroupSelectJob?.cancel()
        pendingGroupSelectJob = null
        pendingGroupName = null
        if (pending != null) {
            listener?.onSelectGroup(pending, true)
        }
    }

    private fun handleGroupsKey(keyCode: Int): Boolean {
        val groups = snapshot.groups
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (groups.isEmpty()) return true
                moveGroupFocus(if (focusedGroupIndex <= 0) groups.lastIndex else focusedGroupIndex - 1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (groups.isEmpty()) return true
                moveGroupFocus(if (focusedGroupIndex >= groups.lastIndex) 0 else focusedGroupIndex + 1)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                flushPendingGroupSelection()
                showGroups = false
                sourcesPanel.visibility = GONE
                groupsPanel.visibility = GONE
                programsExpanded = false
                focusProgramsOnLoadUrl = null
                programsPanel.visibility = if (effectiveProgramsPanelVisible()) VISIBLE else GONE
                setActiveColumnInternal(DrawerColumn.Channels)
                refreshColumnHighlights()
                if (effectiveProgramsPanelVisible()) scheduleEpgLoad(immediate = true)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                flushPendingGroupSelection()
                if (snapshot.sources.size >= 2) {
                    sourcesPanel.visibility = VISIBLE
                    val shownId = snapshot.browsingSourceId ?: snapshot.activeSourceId
                    focusedSourceIndex = snapshot.sources.indexOfFirst { it.id == shownId }.coerceAtLeast(0)
                    setActiveColumnInternal(DrawerColumn.Sources)
                    if (sourcesDirty) {
                        sourcesDirty = false
                        sourcesAdapter.notifyDataSetChanged()
                    } else {
                        sourcesAdapter.notifyItemRangeChanged(0, snapshot.sources.size, PAYLOAD_FOCUS)
                    }
                    scrollSourceBounded(focusedSourceIndex)
                    refreshColumnHighlights()
                } else {
                    listener?.onClose()
                }
                true
            }
            else -> false
        }
    }

    private fun handleChannelsKey(keyCode: Int): Boolean {
        val channels = snapshot.channels
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (channels.isEmpty()) return true
                moveChannelFocus(if (focusedChannelIndex <= 0) channels.lastIndex else focusedChannelIndex - 1)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (channels.isEmpty()) return true
                moveChannelFocus(if (focusedChannelIndex >= channels.lastIndex) 0 else focusedChannelIndex + 1)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                currentFocusedChannel()?.let { ch ->
                    listener?.onSelectChannel(ch)
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (snapshot.groups.isNotEmpty()) {
                    // 逐级展开：先只展开分组列、收起节目单；再向左才展开播放源列
                    showGroups = true
                    showDates = false
                    programsExpanded = false
                    focusProgramsOnLoadUrl = null
                    sourcesPanel.visibility = GONE
                    groupsPanel.visibility = VISIBLE
                    programsPanel.visibility = GONE
                    datesPanel.visibility = GONE
                    focusedGroupIndex = snapshot.groups.indexOf(snapshot.selectedGroup).coerceAtLeast(0)
                    updateGroupsRightHint()
                    setActiveColumnInternal(DrawerColumn.Groups)
                    if (groupsDirty) {
                        groupsDirty = false
                        groupsAdapter.notifyDataSetChanged()
                    } else {
                        groupsAdapter.notifyItemRangeChanged(0, snapshot.groups.size, PAYLOAD_FOCUS)
                    }
                    scrollGroupBounded(focusedGroupIndex)
                    refreshColumnHighlights()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val mode = EpgDisplayPolicy.effectiveDrawerMode(snapshot.epgEnabled, snapshot.drawerEpgMode)
                when (mode) {
                    DrawerEpgMode.HIDDEN -> true
                    DrawerEpgMode.ALWAYS_SHOW -> {
                        if (visibleDatePrograms.isNotEmpty()) {
                            setActiveColumnInternal(DrawerColumn.Programs)
                            refreshColumnHighlights()
                            scrollProgramBounded(focusedProgramIndex)
                        } else if (epgLoading) {
                            currentFocusedChannel()?.let { focusProgramsOnLoadUrl = it.url }
                            scheduleEpgLoad(immediate = true)
                        } else {
                            Toast.makeText(context, t("当前频道暂无节目单", "No EPG for this channel"), Toast.LENGTH_SHORT).show()
                        }
                        true
                    }
                    DrawerEpgMode.ON_DEMAND_RIGHT -> {
                        val ch = currentFocusedChannel() ?: return true
                        if (programsExpanded && loadedEpgChannelUrl == ch.url && visibleDatePrograms.isNotEmpty()) {
                            setActiveColumnInternal(DrawerColumn.Programs)
                            refreshColumnHighlights()
                            scrollProgramBounded(focusedProgramIndex)
                            return true
                        }
                        val cached = epgCache[ch.url]
                        if (cached != null) {
                            val effective = resolveEffectivePrograms(ch, cached)
                            if (effective.isNotEmpty()) {
                                programsExpanded = true
                                programsPanel.visibility = VISIBLE
                                applyLoadedPrograms(ch, cached)
                                setActiveColumnInternal(DrawerColumn.Programs)
                                refreshColumnHighlights()
                                scrollProgramBounded(focusedProgramIndex)
                                scheduleAdjacentEpgPrefetch(focusedChannelIndex)
                            } else {
                                Toast.makeText(context, t("当前频道暂无节目单", "No EPG for this channel"), Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            focusProgramsOnLoadUrl = ch.url
                            scheduleEpgLoad(immediate = true, expandAndFocusOnLoad = true)
                        }
                        true
                    }
                }
            }
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_BOOKMARK -> {
                currentFocusedChannel()?.let { ch ->
                    listener?.onToggleFavorite(ch)
                }
                true
            }
            else -> false
        }
    }

    private fun handleProgramsKey(keyCode: Int): Boolean {
        val list = visibleDatePrograms
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (list.isEmpty()) return true
                if (focusedProgramIndex > 0) {
                    val prev = focusedProgramIndex
                    focusedProgramIndex = prev - 1
                    notifyFocusMove(programsAdapter, prev, focusedProgramIndex)
                    scrollProgramBounded(focusedProgramIndex)
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (list.isEmpty()) return true
                if (focusedProgramIndex < list.lastIndex) {
                    val prev = focusedProgramIndex
                    focusedProgramIndex = prev + 1
                    notifyFocusMove(programsAdapter, prev, focusedProgramIndex)
                    scrollProgramBounded(focusedProgramIndex)
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                showDates = false
                datesPanel.visibility = GONE
                if (EpgDisplayPolicy.shouldCollapseProgramsOnLeft(snapshot.epgEnabled, snapshot.drawerEpgMode)) {
                    programsExpanded = false
                    focusProgramsOnLoadUrl = null
                    programsPanel.visibility = GONE
                }
                setActiveColumnInternal(DrawerColumn.Channels)
                refreshColumnHighlights()
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (availableDates.size > 1) {
                    showDates = true
                    datesPanel.visibility = VISIBLE
                    focusedDateIndex = selectedDate?.let { availableDates.indexOf(it).coerceAtLeast(0) } ?: 0
                    setActiveColumnInternal(DrawerColumn.Dates)
                    if (datesDirty) {
                        datesDirty = false
                        datesAdapter.notifyDataSetChanged()
                    } else {
                        datesAdapter.notifyItemRangeChanged(0, availableDates.size, PAYLOAD_FOCUS)
                    }
                    datesLm.scrollToPositionWithOffset(focusedDateIndex, (datesRecycler.height / 3).coerceAtLeast(0))
                    refreshColumnHighlights()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                val ch = currentFocusedChannel() ?: return true
                val prog = list.getOrNull(focusedProgramIndex) ?: return true
                val now = System.currentTimeMillis()
                when {
                    prog.endMillis <= now -> {
                        val catchupUrl = if (!CatchupHelper.available(ch, prog.startMillis, prog.endMillis, now)) null
                        else CatchupHelper.buildCatchupUrl(
                            liveUrl = ch.url,
                            modeRaw = ch.catchupMode,
                            sourceTemplate = ch.catchupSource,
                            start = Instant.ofEpochMilli(prog.startMillis),
                            stop = Instant.ofEpochMilli(prog.endMillis),
                        )
                        if (catchupUrl != null) {
                            listener?.onPlayProgram(
                                CatchupPlayRequest(
                                    catchupUrl = catchupUrl,
                                    liveUrl = ch.url,
                                    programTitle = prog.title,
                                    startMillis = prog.startMillis,
                                    endMillis = prog.endMillis,
                                    owner = ch,
                                )
                            )
                        } else {
                            Toast.makeText(context, t("当前频道不支持回看", "Catchup not supported"), Toast.LENGTH_SHORT).show()
                        }
                    }
                    prog.startMillis <= now -> {
                        listener?.onSelectChannel(ch)
                    }
                    else -> {
                        Toast.makeText(context, t("该节目尚未播出", "Program not aired yet"), Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
            else -> false
        }
    }

    private fun handleDatesKey(keyCode: Int): Boolean {
        val dates = availableDates
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (dates.isEmpty()) return true
                if (focusedDateIndex > 0) {
                    val prev = focusedDateIndex
                    focusedDateIndex = prev - 1
                    notifyFocusMove(datesAdapter, prev, focusedDateIndex)
                    selectDate(dates[focusedDateIndex])
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (dates.isEmpty()) return true
                if (focusedDateIndex < dates.lastIndex) {
                    val prev = focusedDateIndex
                    focusedDateIndex = prev + 1
                    notifyFocusMove(datesAdapter, prev, focusedDateIndex)
                    selectDate(dates[focusedDateIndex])
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                showDates = false
                datesPanel.visibility = GONE
                setActiveColumnInternal(DrawerColumn.Programs)
                refreshColumnHighlights()
                true
            }
            else -> false
        }
    }

    // ── 自然有界居中滚动与 EPG 加载 ──────────────────────────────────────────

    private fun currentFocusedChannel(): Channel? = snapshot.channels.getOrNull(focusedChannelIndex)

    private fun setActiveColumnInternal(col: DrawerColumn) {
        if (activeColumn != col) {
            activeColumn = col
            listener?.onActiveColumnChanged(col)
        }
    }

    private fun refreshColumnHighlights() {
        if (focusedSourceIndex in snapshot.sources.indices) {
            sourcesAdapter.notifyItemChanged(focusedSourceIndex, PAYLOAD_FOCUS)
        }
        if (focusedGroupIndex in snapshot.groups.indices) {
            groupsAdapter.notifyItemChanged(focusedGroupIndex, PAYLOAD_FOCUS)
        }
        if (focusedChannelIndex in snapshot.channels.indices) {
            channelsAdapter.notifyItemChanged(focusedChannelIndex, PAYLOAD_FOCUS)
        }
        if (focusedProgramIndex in visibleDatePrograms.indices) {
            programsAdapter.notifyItemChanged(focusedProgramIndex, PAYLOAD_FOCUS)
        }
        if (focusedDateIndex in availableDates.indices) {
            datesAdapter.notifyItemChanged(focusedDateIndex, PAYLOAD_FOCUS)
        }
    }

    private fun notifyFocusMove(adapter: RecyclerView.Adapter<*>, prev: Int, next: Int) {
        if (prev >= 0 && prev < adapter.itemCount) adapter.notifyItemChanged(prev, PAYLOAD_FOCUS)
        if (next >= 0 && next < adapter.itemCount && next != prev) adapter.notifyItemChanged(next, PAYLOAD_FOCUS)
    }

    private fun notifyChangedChannelRows(changedIndices: IntArray) {
        if (changedIndices.isEmpty()) return
        if (changedIndices.size <= MAX_INDIVIDUAL_ROW_NOTIFICATIONS) {
            for (idx in changedIndices) {
                channelsAdapter.notifyItemChanged(idx, PAYLOAD_NOW_OR_PLAYING)
            }
        } else {
            val first = changedIndices.first()
            val last = changedIndices.last()
            channelsAdapter.notifyItemRangeChanged(first, last - first + 1, PAYLOAD_NOW_OR_PLAYING)
        }
    }

    private fun moveChannelFocus(newIndex: Int) {
        val channels = snapshot.channels
        if (channels.isEmpty()) return
        val clamped = newIndex.coerceIn(0, channels.lastIndex)
        val prev = focusedChannelIndex
        focusedChannelIndex = clamped
        focusProgramsOnLoadUrl = null
        notifyFocusMove(channelsAdapter, prev, clamped)
        scrollChannelBounded(clamped)
        updateChannelCounter()
        channels.getOrNull(clamped)?.let { ch ->
            listener?.onFocusedChannelChanged(ch.url)
        }
        if (effectiveProgramsPanelVisible()) scheduleEpgLoad(immediate = false)
        scheduleUrgentLogoPrefetch()
    }

    private fun updateChannelCounter() {
        val total = snapshot.channels.size
        channelsCountView.text = when {
            snapshot.sourceLoading -> t("加载中…", "Loading…")
            total == 0 -> "0/0"
            else -> "${focusedChannelIndex + 1}/$total"
        }
    }

    private fun alignRecyclerToRowHeight(rv: RecyclerView, rowHeightPx: Int) {
        val h = rv.height
        if (h <= 0 || rowHeightPx <= 0) return
        val minPad = dp(4)
        val avail = (h - minPad * 2).coerceAtLeast(rowHeightPx)
        val fullRows = (avail / rowHeightPx).coerceAtLeast(1)
        val exactViewport = fullRows * rowHeightPx
        val extra = (h - exactViewport).coerceAtLeast(0)
        val topPad = minPad.coerceAtMost(extra)
        val bottomPad = (extra - topPad).coerceAtLeast(0)
        if (rv.paddingTop != topPad || rv.paddingBottom != bottomPad) {
            rv.setPadding(0, topPad, 0, bottomPad)
        }
    }

    private fun estimatedListViewportH(rowHeightPx: Int = channelRowHeightPx): Int {
        val raw = (resources.displayMetrics.heightPixels - headerHeightPx - dp(8)).coerceAtLeast(rowHeightPx)
        val fullRows = (raw / rowHeightPx).coerceAtLeast(1)
        return fullRows * rowHeightPx
    }

    private fun scrollSourceBounded(index: Int) {
        val count = snapshot.sources.size
        if (count == 0) return
        alignRecyclerToRowHeight(sourcesRecycler, groupRowHeightPx)
        val measured = sourcesRecycler.height - sourcesRecycler.paddingTop - sourcesRecycler.paddingBottom
        val viewportH = if (measured > 0) measured else estimatedListViewportH(groupRowHeightPx)
        val offset = boundedCenterOffset(index, count, groupRowHeightPx, viewportH)
        sourcesLm.scrollToPositionWithOffset(index.coerceIn(0, count - 1), offset)
    }

    private fun scrollGroupBounded(index: Int) {
        val count = snapshot.groups.size
        if (count == 0) return
        alignRecyclerToRowHeight(groupsRecycler, groupRowHeightPx)
        val measured = groupsRecycler.height - groupsRecycler.paddingTop - groupsRecycler.paddingBottom
        val viewportH = if (measured > 0) measured else estimatedListViewportH(groupRowHeightPx)
        val offset = boundedCenterOffset(index, count, groupRowHeightPx, viewportH)
        groupsLm.scrollToPositionWithOffset(index.coerceIn(0, count - 1), offset)
    }

    private fun scrollChannelBounded(index: Int) {
        val count = snapshot.channels.size
        if (count == 0) return
        alignRecyclerToRowHeight(channelsRecycler, channelRowHeightPx)
        val measured = channelsRecycler.height - channelsRecycler.paddingTop - channelsRecycler.paddingBottom
        val viewportH = if (measured > 0) measured else estimatedListViewportH(channelRowHeightPx)
        if (count * channelRowHeightPx <= viewportH) {
            channelsLm.scrollToPositionWithOffset(0, 0)
            return
        }
        val offset = boundedCenterOffset(index, count, channelRowHeightPx, viewportH)
        channelsLm.scrollToPositionWithOffset(index.coerceIn(0, count - 1), offset)
    }

    private fun scrollProgramBounded(index: Int) {
        val count = visibleDatePrograms.size
        if (count == 0) return
        alignRecyclerToRowHeight(programsRecycler, programRowHeightPx)
        val measured = programsRecycler.height - programsRecycler.paddingTop - programsRecycler.paddingBottom
        val viewportH = if (measured > 0) measured else estimatedListViewportH(programRowHeightPx)
        if (count * programRowHeightPx <= viewportH) {
            programsLm.scrollToPositionWithOffset(0, 0)
            return
        }
        val offset = boundedCenterOffset(index, count, programRowHeightPx, viewportH)
        programsLm.scrollToPositionWithOffset(index.coerceIn(0, count - 1), offset)
    }

    private fun scheduleEpgLoad(immediate: Boolean, expandAndFocusOnLoad: Boolean = false) {
        epgLoadJob?.cancel()
        val mode = EpgDisplayPolicy.effectiveDrawerMode(snapshot.epgEnabled, snapshot.drawerEpgMode)
        if (mode == DrawerEpgMode.HIDDEN) {
            epgLoading = false
            focusProgramsOnLoadUrl = null
            return
        }
        if (mode == DrawerEpgMode.ON_DEMAND_RIGHT && !programsExpanded && !expandAndFocusOnLoad) {
            epgLoading = false
            return
        }
        val ch = currentFocusedChannel()
        if (ch == null) {
            if (!expandAndFocusOnLoad) renderEpgEmpty(t("暂无节目单", "No EPG"))
            return
        }
        programsChannelTitleView.text = ch.title

        val cached = epgCache[ch.url]
        if (cached != null) {
            epgLoading = false
            val wantsFocus = focusProgramsOnLoadUrl == ch.url
            focusProgramsOnLoadUrl = null
            if (expandAndFocusOnLoad || (wantsFocus && mode == DrawerEpgMode.ON_DEMAND_RIGHT)) {
                val effective = resolveEffectivePrograms(ch, cached)
                if (effective.isNotEmpty()) {
                    programsExpanded = true
                    programsPanel.visibility = VISIBLE
                    applyLoadedPrograms(ch, cached)
                    setActiveColumnInternal(DrawerColumn.Programs)
                    refreshColumnHighlights()
                    scrollProgramBounded(focusedProgramIndex)
                    scheduleAdjacentEpgPrefetch(focusedChannelIndex)
                } else {
                    Toast.makeText(context, t("当前频道暂无节目单", "No EPG for this channel"), Toast.LENGTH_SHORT).show()
                }
                return
            }
            applyLoadedPrograms(ch, cached)
            if (wantsFocus && visibleDatePrograms.isNotEmpty()) {
                setActiveColumnInternal(DrawerColumn.Programs)
                refreshColumnHighlights()
                scrollProgramBounded(focusedProgramIndex)
            }
            scheduleAdjacentEpgPrefetch(focusedChannelIndex)
            return
        }

        epgLoading = true
        if (!expandAndFocusOnLoad && loadedEpgChannelUrl != ch.url) {
            loadedEpgChannelUrl = null
            loadedEpgAllPrograms = emptyList()
            visibleDatePrograms = emptyList()
            availableDates = emptyList()
            selectedDate = null
            programsAdapter.notifyDataSetChanged()
            programsRecycler.visibility = GONE
            programsEmptyView.text = if (snapshot.epgSourceConfigured) {
                t("加载节目单…", "Loading EPG…")
            } else {
                t("未配置 EPG 源", "No EPG configured")
            }
            programsEmptyView.visibility = VISIBLE
            programsSubtitleView.text = ""
        }

        epgLoadJob = scope.launch {
            if (!immediate) delay(EPG_DEBOUNCE_MS)
            if (!isOpen) return@launch
            val provider = snapshot.epgProgramProvider
            val data = snapshot.epgData
            val programs = withContext(Dispatchers.IO) {
                when {
                    provider != null -> provider(ch)
                    data != null -> data.resolveChannelId(ch)?.let { data.programsByChannelId[it] }.orEmpty()
                    else -> emptyList()
                }
            }
            if (!isOpen || currentFocusedChannel()?.url != ch.url) return@launch
            epgLoading = false
            if (programs.isNotEmpty() || snapshot.epgVersion > 0) {
                epgCache[ch.url] = programs
            }
            val latestMode = EpgDisplayPolicy.effectiveDrawerMode(snapshot.epgEnabled, snapshot.drawerEpgMode)
            val wantsFocus = focusProgramsOnLoadUrl == ch.url
            focusProgramsOnLoadUrl = null
            if (latestMode == DrawerEpgMode.HIDDEN || showGroups) return@launch
            if (latestMode == DrawerEpgMode.ON_DEMAND_RIGHT && !programsExpanded) {
                if (wantsFocus || expandAndFocusOnLoad) {
                    val effective = resolveEffectivePrograms(ch, programs)
                    if (effective.isNotEmpty()) {
                        programsExpanded = true
                        programsPanel.visibility = VISIBLE
                        applyLoadedPrograms(ch, programs)
                        setActiveColumnInternal(DrawerColumn.Programs)
                        refreshColumnHighlights()
                        scrollProgramBounded(focusedProgramIndex)
                        scheduleAdjacentEpgPrefetch(focusedChannelIndex)
                    } else {
                        Toast.makeText(context, t("当前频道暂无节目单", "No EPG for this channel"), Toast.LENGTH_SHORT).show()
                    }
                }
                return@launch
            }
            applyLoadedPrograms(ch, programs)
            if (wantsFocus && visibleDatePrograms.isNotEmpty()) {
                setActiveColumnInternal(DrawerColumn.Programs)
                refreshColumnHighlights()
                scrollProgramBounded(focusedProgramIndex)
            }
            scheduleAdjacentEpgPrefetch(focusedChannelIndex)
        }
    }

    private fun scheduleAdjacentEpgPrefetch(centerIndex: Int) {
        epgPrefetchJob?.cancel()
        val snap = snapshot
        if (!isOpen || !effectiveProgramsPanelVisible() || snap.channels.isEmpty()) return
        val provider = snap.epgProgramProvider
        val data = snap.epgData
        if (provider == null && data == null) return
        val version = snap.epgVersion
        val targets = ArrayList<Channel>(8)
        for (delta in 1..4) {
            snap.channels.getOrNull(centerIndex + delta)?.let { if (!epgCache.containsKey(it.url)) targets.add(it) }
            snap.channels.getOrNull(centerIndex - delta)?.let { if (!epgCache.containsKey(it.url)) targets.add(it) }
        }
        if (targets.isEmpty()) return
        epgPrefetchJob = scope.launch {
            for (target in targets) {
                if (!isOpen || snapshot.epgVersion != version) return@launch
                if (epgCache.containsKey(target.url)) continue
                val loaded = withContext(Dispatchers.IO) {
                    when {
                        provider != null -> provider(target)
                        data != null -> data.resolveChannelId(target)?.let { data.programsByChannelId[it] }.orEmpty()
                        else -> emptyList()
                    }
                }
                if (!isOpen || snapshot.epgVersion != version) return@launch
                if (loaded.isNotEmpty() || version > 0) {
                    epgCache[target.url] = loaded
                }
            }
        }
    }

    private fun applyLoadedPrograms(ch: Channel, programs: List<EpgProgram>) {
        val sameChannel = loadedEpgChannelUrl == ch.url
        val preserveSelection = sameChannel && (activeColumn == DrawerColumn.Programs || activeColumn == DrawerColumn.Dates)
        val prevSelectedDate = if (preserveSelection) selectedDate else null
        val prevProgramStartMs = if (preserveSelection) visibleDatePrograms.getOrNull(focusedProgramIndex)?.startMillis else null
        loadedEpgChannelUrl = ch.url
        programsChannelTitleView.text = ch.title

        val effectivePrograms = resolveEffectivePrograms(ch, programs)
        loadedEpgAllPrograms = effectivePrograms

        if (effectivePrograms.isEmpty()) {
            val emptyHint = when {
                !snapshot.epgSourceConfigured -> t("未配置 EPG 源", "No EPG configured")
                snapshot.epgLoadFailed -> t("节目单加载失败", "Failed to load EPG")
                snapshot.epgVersion == 0 -> t("正在载入节目单…", "Loading EPG…")
                else -> t("暂无节目单", "No EPG")
            }
            renderEpgEmpty(emptyHint)
            return
        }

        val localZone = ZoneId.systemDefault()
        val today = LocalDate.now(localZone)
        val groupedByDate = groupProgramsByLocalDate(effectivePrograms, localZone)
        loadedEpgByDate = groupedByDate
        val dates = groupedByDate.keys.toList()

        availableDates = dates
        if (datesPanel.visibility == VISIBLE) {
            datesDirty = false
            datesAdapter.notifyDataSetChanged()
        } else {
            datesDirty = true
        }
        val defaultDate = prevSelectedDate?.takeIf { it in dates }
            ?: dates.firstOrNull { it == today }
            ?: dates.lastOrNull { it.isBefore(today) }
            ?: dates.first()

        selectDate(defaultDate, preserveProgramStartMs = prevProgramStartMs)
    }

    private fun selectDate(date: LocalDate, preserveProgramStartMs: Long? = null) {
        selectedDate = date
        focusedDateIndex = availableDates.indexOf(date).coerceAtLeast(0)
        val localZone = ZoneId.systemDefault()
        val prevVisiblePrograms = visibleDatePrograms
        val prevFocusedProgram = focusedProgramIndex
        val dayPrograms = loadedEpgByDate[date].orEmpty()
        visibleDatePrograms = dayPrograms

        val isHourlyFallback = loadedEpgAllPrograms.firstOrNull()?.channelId == CatchupHelper.FALLBACK_HOURLY_CHANNEL_ID
        val dateLabel = formatLocalDateLabel(date, localZone)
        programsSubtitleView.text = if (isHourlyFallback) {
            "$dateLabel · ${t("默认节目表", "Default Schedule")}"
        } else {
            dateLabel
        }

        if (dayPrograms.isEmpty()) {
            focusedProgramIndex = 0
            if (prevVisiblePrograms.isNotEmpty()) programsAdapter.notifyDataSetChanged()
            programsEmptyView.text = t("当日暂无节目", "No programs today")
            programsEmptyView.visibility = VISIBLE
            programsRecycler.visibility = GONE
            return
        }

        programsEmptyView.visibility = GONE
        programsRecycler.visibility = VISIBLE

        val now = System.currentTimeMillis()
        val preservedIndex = preserveProgramStartMs?.let { targetStart ->
            dayPrograms.indexOfFirst { it.startMillis == targetStart }.takeIf { it >= 0 }
                ?: dayPrograms.indices.minByOrNull { kotlin.math.abs(dayPrograms[it].startMillis - targetStart) }
        }
        focusedProgramIndex = preservedIndex
            ?: dayPrograms.indexOfFirst { it.startMillis <= now && now < it.endMillis }
                .takeIf { it >= 0 }
            ?: dayPrograms.indexOfFirst { it.startMillis > now }.takeIf { it >= 0 }
            ?: dayPrograms.lastIndex.coerceAtLeast(0)

        if (dayPrograms == prevVisiblePrograms) {
            notifyFocusMove(programsAdapter, prevFocusedProgram, focusedProgramIndex)
        } else {
            programsAdapter.notifyDataSetChanged()
        }
        scrollProgramBounded(focusedProgramIndex)
    }

    private fun renderEpgEmpty(message: String) {
        val hadPrograms = visibleDatePrograms.isNotEmpty()
        loadedEpgAllPrograms = emptyList()
        loadedEpgByDate = emptyMap()
        availableDates = emptyList()
        selectedDate = null
        visibleDatePrograms = emptyList()
        focusedProgramIndex = 0
        if (hadPrograms) programsAdapter.notifyDataSetChanged()
        if (datesPanel.visibility == VISIBLE) {
            datesDirty = false
            datesAdapter.notifyDataSetChanged()
        } else {
            datesDirty = true
        }
        programsSubtitleView.text = ""
        programsEmptyView.text = message
        programsEmptyView.visibility = VISIBLE
        programsRecycler.visibility = GONE
        if (activeColumn == DrawerColumn.Programs || activeColumn == DrawerColumn.Dates) {
            showDates = false
            datesPanel.visibility = GONE
            setActiveColumnInternal(DrawerColumn.Channels)
            refreshColumnHighlights()
        }
    }

    private fun scheduleUrgentLogoPrefetch() {
        prefetchJob?.cancel()
        val channels = snapshot.channels
        if (channels.isEmpty()) return
        val center = focusedChannelIndex
        prefetchJob = scope.launch {
            delay(PerfPolicy.URGENT_PREFETCH_DELAY_MS)
            if (!isOpen) return@launch
            val urls = ArrayList<String>(18)
            for (delta in -8..8) {
                val idx = center + delta
                if (idx in channels.indices) {
                    channels[idx].logoUrl?.trim()?.takeIf { it.isNotBlank() }?.let { urls.add(it) }
                }
            }
            if (urls.isNotEmpty()) {
                LogoLoader.prefetch(context, urls.distinct(), LogoLoader.CANONICAL_WIDTH_PX, LogoLoader.CANONICAL_HEIGHT_PX)
            }
        }
    }

    private fun formatLocalDateLabel(date: LocalDate, zone: ZoneId): String {
        val today = LocalDate.now(zone)
        return when (date) {
            today -> t("今天", "Today")
            today.minusDays(1) -> t("昨天", "Yesterday")
            today.plusDays(1) -> t("明天", "Tomorrow")
            else -> date.format(DATE_FMT)
        }
    }

    private fun fallbackLogoChars(title: String): String {
        val clean = title.trim()
        if (clean.isEmpty()) return "TV"
        return if (clean.length <= 2) clean else clean.substring(0, 2)
    }

    private fun applyFocusedMarquee(tv: TextView, active: Boolean) {
        val repeats = PerfPolicy.EPG_MARQUEE_ITERATIONS
        if (active && repeats > 0) {
            val wasMarquee = tv.ellipsize == TextUtils.TruncateAt.MARQUEE
            if (!wasMarquee) {
                tv.ellipsize = TextUtils.TruncateAt.MARQUEE
                tv.marqueeRepeatLimit = repeats
                tv.setHorizontallyScrolling(true)
            }
            // Reset selection on fresh focus so marquee reliably starts from character 0 on recycled ViewHolders.
            if (!wasMarquee || !tv.isSelected) {
                tv.isSelected = false
                tv.isSelected = true
            }
        } else {
            if (tv.isSelected) tv.isSelected = false
            if (tv.ellipsize != TextUtils.TruncateAt.END) {
                tv.ellipsize = TextUtils.TruncateAt.END
            }
        }
    }

    // ── Adapter 0: Sources（多源切换，对称高亮焦点 + 品牌蓝当前源标记） ──────

    private inner class SourcesAdapter : RecyclerView.Adapter<SourceVH>() {
        override fun getItemCount(): Int = snapshot.sources.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SourceVH {
            val rowBg = newRowBgDrawable()
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(dp(11), 0, dp(11), 0)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, groupRowHeightPx).apply {
                    marginStart = dp(7)
                    marginEnd = dp(7)
                }
            }
            val dot = TextView(context).apply {
                text = "●"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f * textScale)
                layoutParams = LayoutParams(dp(14), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val label = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * textScale)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(dot)
            row.addView(label)
            return SourceVH(row, rowBg, dot, label)
        }

        override fun onBindViewHolder(holder: SourceVH, position: Int) {
            val src = snapshot.sources[position]
            holder.label.text = src.name
            bindVisual(holder, position, src)
        }

        override fun onBindViewHolder(holder: SourceVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) {
                onBindViewHolder(holder, position)
            } else {
                bindVisual(holder, position, snapshot.sources[position])
            }
        }

        private fun bindVisual(holder: SourceVH, position: Int, src: PlaylistSource) {
            val isFocused = activeColumn == DrawerColumn.Sources && position == focusedSourceIndex
            val isActive = src.id == snapshot.activeSourceId
            holder.rowBg.setColor(
                when {
                    isFocused -> COLOR_FOCUS_BG
                    isActive -> COLOR_INACTIVE_SELECTED_BG
                    else -> Color.TRANSPARENT
                }
            )
            holder.dot.visibility = if (isActive) VISIBLE else INVISIBLE
            holder.dot.setTextColor(COLOR_ACCENT_BLUE)
            holder.label.setTextColor(
                when {
                    isActive -> COLOR_ACCENT_BLUE
                    isFocused -> COLOR_TEXT_PRIMARY
                    else -> COLOR_TEXT_SECONDARY
                }
            )
            holder.label.typeface = if (isFocused || isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            applyFocusedMarquee(holder.label, isFocused)
        }

        override fun onViewRecycled(holder: SourceVH) {
            holder.label.isSelected = false
            super.onViewRecycled(holder)
        }
    }

    private class SourceVH(
        root: View,
        val rowBg: GradientDrawable,
        val dot: TextView,
        val label: TextView,
    ) : RecyclerView.ViewHolder(root)

    // ── Adapter 1: Groups（对称高亮焦点） ────────────────────────────────────

    private inner class GroupsAdapter : RecyclerView.Adapter<GroupVH>() {
        override fun getItemCount(): Int = snapshot.groups.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupVH {
            val rowBg = newRowBgDrawable()
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(dp(12), 0, dp(12), 0)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, groupRowHeightPx).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
            }
            val label = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * textScale)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(label)
            return GroupVH(row, rowBg, label)
        }

        override fun onBindViewHolder(holder: GroupVH, position: Int) {
            val name = snapshot.groups[position]
            holder.label.text = displayGroupLabel(name)
            bindVisual(holder, position, name)
        }

        override fun onBindViewHolder(holder: GroupVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) {
                onBindViewHolder(holder, position)
            } else {
                bindVisual(holder, position, snapshot.groups[position])
            }
        }

        private fun bindVisual(holder: GroupVH, position: Int, name: String) {
            val isFocused = activeColumn == DrawerColumn.Groups && position == focusedGroupIndex
            val isSelected = if (activeColumn == DrawerColumn.Groups) position == focusedGroupIndex else name == snapshot.selectedGroup
            holder.rowBg.setColor(
                when {
                    isFocused -> COLOR_FOCUS_BG
                    isSelected -> COLOR_INACTIVE_SELECTED_BG
                    else -> Color.TRANSPARENT
                }
            )
            holder.label.setTextColor(
                when {
                    isSelected -> COLOR_ACCENT_BLUE
                    isFocused -> COLOR_TEXT_PRIMARY
                    else -> COLOR_TEXT_SECONDARY
                }
            )
            holder.label.typeface = if (isFocused || isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            applyFocusedMarquee(holder.label, isFocused)
        }

        override fun onViewRecycled(holder: GroupVH) {
            holder.label.isSelected = false
            super.onViewRecycled(holder)
        }
    }

    private class GroupVH(
        root: View,
        val rowBg: GradientDrawable,
        val label: TextView,
    ) : RecyclerView.ViewHolder(root)

    // ── Adapter 2: Channels（对称高亮焦点 + 聚焦跑马灯） ─────────────────────

    private inner class ChannelsAdapter : RecyclerView.Adapter<ChannelVH>() {
        override fun getItemCount(): Int = snapshot.channels.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelVH {
            val rowBg = newRowBgDrawable()
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(dp(6), dp(5), dp(10), dp(5))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, channelRowHeightPx).apply {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
            }

            val numTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * textScale)
                gravity = Gravity.CENTER
                isSingleLine = true
                layoutParams = LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
            }

            val logoPlateBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(5f)
                setColor(COLOR_LOGO_PLATE)
            }
            val logoBox = FrameLayout(context).apply {
                background = null
                layoutParams = LayoutParams(channelLogoWidthPx, channelLogoHeightPx).apply { marginEnd = dp(10) }
            }
            val logoImg = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val logoFallback = TextView(context).apply {
                background = logoPlateBg
                setTextColor(COLOR_TEXT_SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f * textScale)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isSingleLine = true
            }
            logoBox.addView(logoFallback, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            logoBox.addView(logoImg, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

            val textCol = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            val titleTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * textScale)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            val programTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * textScale)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }
            val progressTrack = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpF(1.5f)
                    setColor(COLOR_PROGRESS_TRACK)
                }
                layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2.5f)).apply {
                    topMargin = dp(4)
                }
            }
            val progressFillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(1.5f)
                setColor(COLOR_PROGRESS_FILL_IDLE)
            }
            val progressFill = View(context).apply {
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

        private fun dp(v: Float): Int = (v * density).roundToInt()

        override fun onBindViewHolder(holder: ChannelVH, position: Int) {
            val ch = snapshot.channels[position]
            val idKey = ChannelGrouper.channelIdentityKey(ch)
            val num = snapshot.channelNumbers[idKey] ?: snapshot.channelNumbers[ch.url] ?: (position + 1)
            holder.numTv.text = num.toString()
            val fav = ch.url in snapshot.favoriteUrls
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
            val ch = snapshot.channels[position]
            if (payloads.contains(PAYLOAD_NOW_OR_PLAYING)) {
                val fav = ch.url in snapshot.favoriteUrls
                val nextTitle = if (fav) "★ ${ch.title}" else ch.title
                if (holder.titleTv.text?.toString() != nextTitle) {
                    holder.titleTv.text = nextTitle
                }
                bindNowProgram(holder, ch)
            }
            bindFocusAndPlaying(holder, position, ch)
        }

        private fun bindNowProgram(holder: ChannelVH, ch: Channel) {
            if (!EpgDisplayPolicy.shouldShowChannelRowSubtitle(snapshot.epgEnabled)) {
                if (holder.programTv.visibility != GONE) holder.programTv.visibility = GONE
                if (holder.progressTrack.visibility != GONE) holder.progressTrack.visibility = GONE
                return
            }
            val nowUi = snapshot.nowProgramByChannelUrl[ch.url]
            val progTitle = nowUi?.title
            if (progTitle.isNullOrBlank()) {
                if (holder.programTv.visibility != GONE) holder.programTv.visibility = GONE
                if (holder.progressTrack.visibility != GONE) holder.progressTrack.visibility = GONE
            } else {
                if (holder.programTv.visibility != VISIBLE) holder.programTv.visibility = VISIBLE
                if (holder.programTv.text?.toString() != progTitle) {
                    holder.programTv.text = progTitle
                }
                val p = nowUi.progress
                if (p != null) {
                    if (holder.progressTrack.visibility != VISIBLE) holder.progressTrack.visibility = VISIBLE
                    holder.progressFill.pivotX = 0f
                    holder.progressFill.scaleX = p.coerceIn(0.02f, 1f)
                } else if (holder.progressTrack.visibility != GONE) {
                    holder.progressTrack.visibility = GONE
                }
            }
        }

        private fun bindLogo(holder: ChannelVH, ch: Channel) {
            val explicitUrl = ch.logoUrl?.trim().orEmpty()
            val fallbackUrl = LogoLoader.defaultLogoUrlForTitle(ch.title)
            val primaryUrl = if (explicitUrl.isNotEmpty()) explicitUrl else fallbackUrl
            holder.boundLogoUrl = primaryUrl
            holder.logoJob?.cancel()
            holder.logoJob = null

            if (primaryUrl.isEmpty() || LogoLoader.logoLoadEnabledFlow.value == false) {
                holder.logoImg.setImageDrawable(null)
                holder.logoImg.visibility = GONE
                holder.logoFallback.text = fallbackLogoChars(ch.title)
                holder.logoFallback.visibility = VISIBLE
                return
            }

            val cached = LogoLoader.getInMemoryBitmap(primaryUrl)
                ?: (if (fallbackUrl.isNotEmpty() && fallbackUrl != primaryUrl) LogoLoader.getInMemoryBitmap(fallbackUrl) else null)
            if (cached != null) {
                holder.logoImg.setImageBitmap(cached)
                holder.logoImg.visibility = VISIBLE
                holder.logoFallback.visibility = GONE
                return
            }

            holder.logoImg.setImageDrawable(null)
            holder.logoImg.visibility = GONE
            holder.logoFallback.text = fallbackLogoChars(ch.title)
            holder.logoFallback.visibility = VISIBLE

            holder.logoJob = scope.launch {
                var bmp = if (LogoLoader.isRecentlyFailed(primaryUrl)) null else LogoLoader.loadBitmap(context, primaryUrl)
                if (bmp == null) {
                    LogoLoader.markFailed(primaryUrl)
                    if (fallbackUrl.isNotEmpty() && fallbackUrl != primaryUrl && !LogoLoader.isRecentlyFailed(fallbackUrl)) {
                        bmp = LogoLoader.loadBitmap(context, fallbackUrl)
                        if (bmp == null) LogoLoader.markFailed(fallbackUrl)
                    }
                }
                if (bmp != null && holder.boundLogoUrl == primaryUrl) {
                    holder.logoImg.setImageBitmap(bmp)
                    holder.logoImg.visibility = VISIBLE
                    holder.logoFallback.visibility = GONE
                }
            }
        }

        private fun bindFocusAndPlaying(holder: ChannelVH, position: Int, ch: Channel) {
            val isFocused = position == focusedChannelIndex
            val isActiveFocus = isFocused && activeColumn == DrawerColumn.Channels
            val selKey = snapshot.selectedChannelKey
            val isPlaying = if (selKey != null) {
                ChannelGrouper.channelIdentityKey(ch) == selKey
            } else {
                ch.url == snapshot.selectedChannelUrl
            }

            holder.rowBg.setColor(
                when {
                    isActiveFocus -> COLOR_FOCUS_BG
                    isFocused -> COLOR_INACTIVE_SELECTED_BG
                    isPlaying -> COLOR_PLAYING_BG
                    else -> Color.TRANSPARENT
                }
            )
            holder.itemView.contentDescription = if (isActiveFocus) {
                "drawer_focused_channel:${ch.title}"
            } else {
                "drawer_channel:${ch.title}"
            }

            val accentText = if (isPlaying) COLOR_ACCENT_BLUE else COLOR_TEXT_PRIMARY
            holder.titleTv.setTextColor(accentText)
            holder.titleTv.typeface = if (isPlaying || isActiveFocus) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            holder.numTv.setTextColor(if (isPlaying) COLOR_ACCENT_BLUE else if (isActiveFocus) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
            holder.programTv.setTextColor(if (isActiveFocus) COLOR_TEXT_SECONDARY else COLOR_TEXT_MUTED)
            // 仅当前播放频道的进度条亮品牌蓝，其余频道保持低调灰白
            holder.progressFillBg.setColor(if (isPlaying) COLOR_ACCENT_BLUE else COLOR_PROGRESS_FILL_IDLE)
            applyFocusedMarquee(holder.titleTv, isActiveFocus)
            applyFocusedMarquee(holder.programTv, isActiveFocus)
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

    private class ChannelVH(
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

    private inner class ProgramsAdapter : RecyclerView.Adapter<ProgramVH>() {
        override fun getItemCount(): Int = visibleDatePrograms.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProgramVH {
            val rowBg = newRowBgDrawable()
            val row = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, programRowHeightPx).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
            }
            val metaRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val timeTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * textScale)
                isSingleLine = true
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badgeTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f * textScale)
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
            }
            metaRow.addView(timeTv)
            metaRow.addView(badgeTv)

            val titleTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * textScale)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }
            row.addView(metaRow)
            row.addView(titleTv)
            return ProgramVH(row, rowBg, timeTv, badgeTv, titleTv)
        }

        override fun onBindViewHolder(holder: ProgramVH, position: Int) {
            val prog = visibleDatePrograms[position]
            val localZone = ZoneId.systemDefault()
            val startStr = Instant.ofEpochMilli(prog.startMillis).atZone(localZone).format(TIME_FMT)
            val endStr = Instant.ofEpochMilli(prog.endMillis).atZone(localZone).format(TIME_FMT)
            holder.timeTv.text = "$startStr - $endStr"
            holder.titleTv.text = prog.title

            val now = System.currentTimeMillis()
            val ch = currentFocusedChannel()
            val hasCatchup = ch != null && CatchupHelper.available(ch, prog.startMillis, prog.endMillis, now)

            when {
                prog.startMillis <= now && now < prog.endMillis -> {
                    holder.badgeTv.text = t("正在播出", "Live")
                    holder.badgeTv.setTextColor(COLOR_ACCENT_SOFT)
                    holder.badgeTv.visibility = VISIBLE
                }
                prog.endMillis <= now && hasCatchup -> {
                    holder.badgeTv.text = t("回看", "Catchup")
                    holder.badgeTv.setTextColor(COLOR_CATCHUP_MINT)
                    holder.badgeTv.visibility = VISIBLE
                }
                prog.startMillis > now -> {
                    holder.badgeTv.text = t("预告", "Soon")
                    holder.badgeTv.setTextColor(COLOR_TEXT_MUTED)
                    holder.badgeTv.visibility = VISIBLE
                }
                else -> {
                    holder.badgeTv.visibility = GONE
                }
            }
            bindVisual(holder, position, prog, now)
        }

        override fun onBindViewHolder(holder: ProgramVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) {
                onBindViewHolder(holder, position)
            } else {
                bindVisual(holder, position, visibleDatePrograms[position], System.currentTimeMillis())
            }
        }

        private fun bindVisual(holder: ProgramVH, position: Int, prog: EpgProgram, now: Long) {
            val isFocused = activeColumn == DrawerColumn.Programs && position == focusedProgramIndex
            val isLive = prog.startMillis <= now && now < prog.endMillis
            holder.rowBg.setColor(
                when {
                    isFocused -> COLOR_FOCUS_BG
                    isLive -> COLOR_PLAYING_BG
                    else -> Color.TRANSPARENT
                }
            )
            holder.timeTv.setTextColor(if (isLive) COLOR_ACCENT_SOFT else if (isFocused) COLOR_TEXT_PRIMARY else COLOR_TEXT_MUTED)
            holder.titleTv.setTextColor(
                when {
                    isLive -> COLOR_ACCENT_BLUE
                    isFocused -> COLOR_TEXT_PRIMARY
                    prog.endMillis <= now -> COLOR_TEXT_SECONDARY
                    else -> COLOR_TEXT_MUTED
                }
            )
            holder.titleTv.typeface = if (isFocused || isLive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            applyFocusedMarquee(holder.titleTv, isFocused)
        }

        override fun onViewRecycled(holder: ProgramVH) {
            holder.titleTv.isSelected = false
            super.onViewRecycled(holder)
        }
    }

    private class ProgramVH(
        root: View,
        val rowBg: GradientDrawable,
        val timeTv: TextView,
        val badgeTv: TextView,
        val titleTv: TextView,
    ) : RecyclerView.ViewHolder(root)

    // ── Adapter 4: Dates（对称高亮焦点） ─────────────────────────────────────

    private inner class DatesAdapter : RecyclerView.Adapter<DateVH>() {
        override fun getItemCount(): Int = availableDates.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DateVH {
            val rowBg = newRowBgDrawable()
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(dp(12), 0, dp(12), 0)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dateRowHeightPx).apply {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
            }
            val label = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * textScale)
                isSingleLine = true
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(label)
            return DateVH(row, rowBg, label)
        }

        override fun onBindViewHolder(holder: DateVH, position: Int) {
            val d = availableDates[position]
            holder.label.text = formatLocalDateLabel(d, ZoneId.systemDefault())
            bindVisual(holder, position, d)
        }

        override fun onBindViewHolder(holder: DateVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) {
                onBindViewHolder(holder, position)
            } else {
                bindVisual(holder, position, availableDates[position])
            }
        }

        private fun bindVisual(holder: DateVH, position: Int, d: LocalDate) {
            val isFocused = activeColumn == DrawerColumn.Dates && position == focusedDateIndex
            val isSelected = d == selectedDate
            holder.rowBg.setColor(
                when {
                    isFocused -> COLOR_FOCUS_BG
                    isSelected -> COLOR_INACTIVE_SELECTED_BG
                    else -> Color.TRANSPARENT
                }
            )
            holder.label.setTextColor(
                when {
                    isSelected -> COLOR_ACCENT_BLUE
                    isFocused -> COLOR_TEXT_PRIMARY
                    else -> COLOR_TEXT_SECONDARY
                }
            )
            holder.label.typeface = if (isFocused || isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    private class DateVH(
        root: View,
        val rowBg: GradientDrawable,
        val label: TextView,
    ) : RecyclerView.ViewHolder(root)

    companion object {
        private const val PAYLOAD_FOCUS = "focus"
        private const val PAYLOAD_NOW_OR_PLAYING = "now_or_playing"
        private const val MAX_INDIVIDUAL_ROW_NOTIFICATIONS = 32
        private const val EPG_DEBOUNCE_MS = 150L

        private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")

        private const val COLOR_SURFACE_DEEP = 0xF40A0E14.toInt()        // #F40A0E14 deepest obsidian for sources
        private const val COLOR_SURFACE_SOLID = 0xEE0D1118.toInt()       // #EE0D1118 deep obsidian
        private const val COLOR_SURFACE_TRANSLUCENT = 0xC80D1118.toInt() // #C80D1118 smoked glass
        private const val COLOR_FOCUS_BG = 0x36FFFFFF                    // #36FFFFFF crisp symmetric highlight
        private const val COLOR_INACTIVE_SELECTED_BG = 0x18FFFFFF
        private const val COLOR_PLAYING_BG = BrandFocus.BG
        private const val COLOR_LOGO_PLATE = 0x1AFFFFFF
        private const val COLOR_PROGRESS_TRACK = 0x24FFFFFF
        private const val COLOR_PROGRESS_FILL_IDLE = 0x7AC5CEDE          // 低调灰白进度填充（非当前播放台）
        private const val COLOR_ACCENT_BLUE = 0xFF5C98FF.toInt()         // #5C98FF playing accent
        private const val COLOR_ACCENT_SOFT = 0xFF94C2FF.toInt()         // #94C2FF live badge
        private const val COLOR_CATCHUP_MINT = 0xFF8AE6B8.toInt()        // #8AE6B8 catchup badge
        private const val COLOR_TEXT_PRIMARY = 0xFFF5F8FC.toInt()        // #F5F8FC
        private const val COLOR_TEXT_SECONDARY = 0xFFC5CEDE.toInt()      // #C5CEDE
        private const val COLOR_TEXT_MUTED = 0xFF9AA6BC.toInt()          // #9AA6BC

        /**
         * 自然有界居中且按整行对齐的滚动偏移计算：
         * - 列表总高 <= 视口高：紧贴顶部（无空白）；
         * - 顶部前几台：紧贴顶部（第 0 项 offset = 0，消除上方一片空白）；
         * - 中段频道：按完整行数居中对齐（`rowsAbove * rowHeightPx`，保证最顶行始终完整不被截断）；
         * - 末尾几台：紧贴底部（末项底部与视口底齐平；配合视口按 `rowHeightPx` 整行对齐，上下两端均完整无残行）。
         */
        internal fun boundedCenterOffset(
            index: Int,
            count: Int,
            rowHeightPx: Int,
            viewportHeightPx: Int,
        ): Int {
            if (count <= 0 || rowHeightPx <= 0 || viewportHeightPx <= 0) return 0
            val clamped = index.coerceIn(0, count - 1)
            val totalH = count * rowHeightPx
            if (totalH <= viewportHeightPx) return clamped * rowHeightPx
            val fullRows = (viewportHeightPx / rowHeightPx).coerceAtLeast(1)
            val rowsAbove = ((fullRows - 1) / 2).coerceAtLeast(0)
            val idealY = rowsAbove * rowHeightPx
            val maxScrollY = (totalH - viewportHeightPx).coerceAtLeast(0)
            val targetScrollY = (clamped * rowHeightPx - idealY).coerceIn(0, maxScrollY)
            return clamped * rowHeightPx - targetScrollY
        }

        /**
         * 计算同一频道列表下在播状态、收藏星标或当前节目发生变化的精确下标，
         * 避免切台/收藏/EPG 刷新时对全量列表广播 `notifyItemRangeChanged(0, N)`。
         */
        internal fun computeChangedChannelIndices(
            channels: List<Channel>,
            prevSelectedKey: String?,
            prevSelectedUrl: String?,
            prevFavorites: Set<String>,
            prevNowPrograms: Map<String, NowProgramUi>,
            newSelectedKey: String?,
            newSelectedUrl: String?,
            newFavorites: Set<String>,
            newNowPrograms: Map<String, NowProgramUi>,
        ): IntArray {
            if (channels.isEmpty()) return IntArray(0)
            val needIdentityKey = prevSelectedKey != null || newSelectedKey != null
            val out = ArrayList<Int>(8)
            for (i in channels.indices) {
                val ch = channels[i]
                val key = if (needIdentityKey) ChannelGrouper.channelIdentityKey(ch) else null
                val wasPlaying = if (prevSelectedKey != null) key == prevSelectedKey else ch.url == prevSelectedUrl
                val isPlaying = if (newSelectedKey != null) key == newSelectedKey else ch.url == newSelectedUrl
                if (wasPlaying != isPlaying ||
                    (ch.url in prevFavorites) != (ch.url in newFavorites) ||
                    prevNowPrograms[ch.url] != newNowPrograms[ch.url]
                ) {
                    out.add(i)
                }
            }
            return IntArray(out.size) { out[it] }
        }

        /** 单次遍历按本地日期升序分组节目单，避免切换日期时重复做 `Instant -> LocalDate` 转换。 */
        internal fun groupProgramsByLocalDate(
            programs: List<EpgProgram>,
            zone: ZoneId,
        ): LinkedHashMap<LocalDate, List<EpgProgram>> {
            if (programs.isEmpty()) return LinkedHashMap(0)
            val buckets = java.util.TreeMap<LocalDate, ArrayList<EpgProgram>>()
            for (p in programs) {
                val d = Instant.ofEpochMilli(p.startMillis).atZone(zone).toLocalDate()
                buckets.getOrPut(d) { ArrayList() }.add(p)
            }
            val ordered = LinkedHashMap<LocalDate, List<EpgProgram>>(buckets.size * 2)
            for ((d, list) in buckets) ordered[d] = list
            return ordered
        }
    }
}
