package tv.iqtvlite.app

/**
 * 构建底部信息卡快捷操作条（纯函数，无 Compose/Android 依赖，可直接 JVM 单测）。
 */
internal fun buildBannerQuickActions(
    playingGroup: ChannelGroup?,
    playingVariantIndex: Int,
    effectiveAspectMode: VideoAspectMode,
    channelAspectOverride: VideoAspectMode?,
    appLanguage: AppLang,
    inAppPipActive: Boolean,
    audioOnlyMode: Boolean,
    favoriteUrls: Set<String>,
    currentChannel: Channel?,
    catchupRequest: CatchupPlayRequest?,
    isWebPlayback: Boolean = false,
    webQualitySnapshot: WebQualitySnapshot = WebQualitySnapshot(),
): List<InfoCardQuickAction> = buildList {
    add(
        InfoCardQuickAction(
            id = InfoCardQuickActionId.SEARCH,
            label = AppStrings.tr(appLanguage, "搜台", "Search"),
            description = AppStrings.tr(appLanguage, "按拼音首字母 / 台名搜索频道", "Search channels"),
        )
    )
    if (!isWebPlayback && (catchupRequest != null || CatchupHelper.supportsCatchup(currentChannel))) {
        val activeTimeshift = catchupRequest != null
        add(
            InfoCardQuickAction(
                id = InfoCardQuickActionId.TIMESHIFT,
                label = if (activeTimeshift) {
                    AppStrings.tr(appLanguage, "回直播", "Live")
                } else {
                    AppStrings.tr(appLanguage, "时移", "Shift")
                },
                description = if (activeTimeshift) {
                    AppStrings.tr(appLanguage, "返回当前直播", "Return to live")
                } else {
                    AppStrings.tr(appLanguage, "直播时移（左右键拖进度）", "Live timeshift (Left/Right to scrub)")
                },
                active = activeTimeshift,
            )
        )
    }
    val isFav = currentChannel?.url?.let { it in favoriteUrls } == true
    add(
        InfoCardQuickAction(
            id = InfoCardQuickActionId.FAVORITE,
            label = if (isFav) AppStrings.tr(appLanguage, "已收藏", "Fav") else AppStrings.tr(appLanguage, "收藏", "Fav"),
            description = AppStrings.tr(appLanguage, "收藏/取消收藏当前频道", "Toggle favorite"),
            active = isFav,
        )
    )
    val variantCount = playingGroup?.variants?.size ?: 0
    val sourceLabel = InfoCardPolicy.sourceQuickActionLabel(
        variantIndex = playingVariantIndex,
        variantCount = variantCount,
        lang = appLanguage,
    )
    add(
        InfoCardQuickAction(
            id = InfoCardQuickActionId.SOURCE,
            label = sourceLabel,
            description = AppStrings.tr(appLanguage, "切换当前频道源", "Switch source"),
        )
    )
    if (isWebPlayback && webQualitySnapshot.isMultiQuality) {
        add(
            InfoCardQuickAction(
                id = InfoCardQuickActionId.VIDEO_QUALITY,
                label = WebVideoQualityPolicy.quickActionLabel(webQualitySnapshot, appLanguage),
                description = AppStrings.tr(appLanguage, "切换视频画质", "Switch video quality"),
                active = !webQualitySnapshot.selectedId.equals(WebVideoQualityPolicy.AUTO_ID, ignoreCase = true),
            )
        )
    }
    if (!isWebPlayback) {
        add(
            InfoCardQuickAction(
                id = InfoCardQuickActionId.ASPECT,
                label = effectiveAspectMode.shortLabel(appLanguage),
                description = AppStrings.tr(
                    appLanguage,
                    "本台画面比例：${effectiveAspectMode.localizedLabel(appLanguage)}",
                    "Channel aspect: ${effectiveAspectMode.localizedLabel(appLanguage)}",
                ),
                active = channelAspectOverride != null,
            )
        )
        add(
            InfoCardQuickAction(
                id = InfoCardQuickActionId.AUDIO,
                label = AppStrings.tr(appLanguage, "音轨", "Audio"),
            )
        )
        add(
            InfoCardQuickAction(
                id = InfoCardQuickActionId.AUDIO_ONLY,
                label = if (audioOnlyMode) {
                    AppStrings.tr(appLanguage, "开画面", "Video On")
                } else {
                    AppStrings.tr(appLanguage, "纯音频", "Audio Only")
                },
                description = AppStrings.tr(appLanguage, "关闭视频解码仅听音频", "Disable video track (audio only)"),
                active = audioOnlyMode,
            )
        )
        add(
            InfoCardQuickAction(
                id = InfoCardQuickActionId.SUBTITLE,
                label = AppStrings.tr(appLanguage, "字幕", "Subtitles"),
            )
        )
        add(
            InfoCardQuickAction(
                id = InfoCardQuickActionId.PIP,
                label = if (inAppPipActive) {
                    AppStrings.tr(appLanguage, "退出多画面", "Exit Multi")
                } else {
                    AppStrings.tr(appLanguage, "多画面", "Multi-view")
                },
                description = AppStrings.tr(appLanguage, "应用内双台多画面", "In-app dual-channel multi-view"),
                active = inAppPipActive,
            )
        )
    }
    add(
        InfoCardQuickAction(
            id = InfoCardQuickActionId.SETTINGS,
            label = AppStrings.tr(appLanguage, "设置", "Settings"),
        )
    )
}
