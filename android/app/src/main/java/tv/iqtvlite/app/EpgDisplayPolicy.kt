package tv.iqtvlite.app

/**
 * 选台抽屉右侧 EPG 节目单列的展示模式（纯 Kotlin，Android/Compose-free，可 100% JVM 单测）。
 *
 * - [ALWAYS_SHOW]（默认）：打开频道列表即并排展示右侧节目单列，与既有行为完全一致；
 * - [ON_DEMAND_RIGHT]：打开频道列表默认收起右侧节目单保持清爽单列，按右键按需呼出并聚焦，按左键退回频道列时自动收起；
 * - [HIDDEN]：隐藏选台列表右侧节目单列（按右键不呼出、不弹窗打扰），保留频道行台名下的当前节目小字与底部信息卡节目。
 */
enum class DrawerEpgMode(
    val id: String,
    val labelZh: String,
    val labelEn: String,
    val descZh: String,
    val descEn: String,
) {
    ALWAYS_SHOW(
        id = "always",
        labelZh = "默认展开",
        labelEn = "Always Expanded",
        descZh = "打开选台列表即并排展示右侧节目单，按右键进入浏览与回看",
        descEn = "Show the EPG panel beside channels on open; press Right to focus",
    ),
    ON_DEMAND_RIGHT(
        id = "on_demand",
        labelZh = "收起（按右键呼出）",
        labelEn = "Collapsed (Right to Expand)",
        descZh = "打开选台默认单列减少遮挡，按右键呼出节目单，按左键自动收起",
        descEn = "Single-column list by default; press Right to expand EPG, Left to collapse",
    ),
    HIDDEN(
        id = "hidden",
        labelZh = "隐藏",
        labelEn = "Hidden",
        descZh = "隐藏选台列表右侧节目单（保留台名下当前节目小字与信息卡节目）",
        descEn = "Hide the drawer EPG column (keeps channel subtitle and info banner EPG)",
    );

    fun localizedLabel(lang: AppLang): String = if (lang == AppLang.EN) labelEn else labelZh
    fun localizedDescription(lang: AppLang): String = if (lang == AppLang.EN) descEn else descZh

    companion object {
        val DEFAULT = ALWAYS_SHOW

        fun parse(raw: String?): DrawerEpgMode {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true)
            } ?: DEFAULT
        }
    }
}

/**
 * EPG 总开关与选台节目单展示模式的纯逻辑策略。
 */
object EpgDisplayPolicy {
    fun effectiveDrawerMode(epgEnabled: Boolean, drawerEpgMode: DrawerEpgMode): DrawerEpgMode =
        if (!epgEnabled) DrawerEpgMode.HIDDEN else drawerEpgMode

    fun shouldShowDrawerProgramsOnOpen(epgEnabled: Boolean, drawerEpgMode: DrawerEpgMode): Boolean =
        effectiveDrawerMode(epgEnabled, drawerEpgMode) == DrawerEpgMode.ALWAYS_SHOW

    fun shouldAllowRightExpandPrograms(epgEnabled: Boolean, drawerEpgMode: DrawerEpgMode): Boolean =
        effectiveDrawerMode(epgEnabled, drawerEpgMode) != DrawerEpgMode.HIDDEN

    fun shouldCollapseProgramsOnLeft(epgEnabled: Boolean, drawerEpgMode: DrawerEpgMode): Boolean =
        effectiveDrawerMode(epgEnabled, drawerEpgMode) != DrawerEpgMode.ALWAYS_SHOW

    /** 选台频道行下方的当前节目小字 + 细进度条：仅在 EPG 总开关关闭时隐藏；右侧隐藏模式下保留。 */
    fun shouldShowChannelRowSubtitle(epgEnabled: Boolean): Boolean = epgEnabled

    /** 底部信息卡节目行与进度条：回看/时移态始终展示，直播态跟随 EPG 总开关。 */
    fun shouldShowBannerEpg(epgEnabled: Boolean, isCatchup: Boolean): Boolean =
        isCatchup || epgEnabled
}
