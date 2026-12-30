package tv.iqtvlite.app

import android.content.Context
import org.json.JSONObject
import android.content.SharedPreferences

object Prefs {
    private const val PREF_NAME = "iptv_prefs"
    private const val KEY_LIVE_SOURCE = "live_source"
    private const val KEY_EPG_SOURCE = "epg_source"
    private const val KEY_LAST_CHANNEL_URL = "last_channel_url"
    private const val KEY_LAST_CHANNEL_TITLE = "last_channel_title"
    private const val KEY_PLAYLIST_FILE_NAME = "playlist_file_name"
    private const val KEY_LAST_EPG_UPDATE_TIME = "last_epg_update_time"
    private const val KEY_SOURCE_VERSION = "source_version"
    private const val KEY_RECENT_CHANNELS = "recent_channels_v1"
    private const val KEY_RECENT_CLEARED = "recent_channels_cleared"
    private const val KEY_LOGO_PREFETCH_ENABLED = "logo_prefetch_enabled"
    private const val KEY_LOGO_LOAD_ENABLED = "logo_load_enabled"
    // t172 (F3): automatic update policy + attempt bookkeeping.
    private const val KEY_AUTO_UPDATE_PLAYLIST = "auto_update_playlist"
    private const val KEY_AUTO_UPDATE_EPG = "auto_update_epg"
    private const val KEY_PLAYLIST_LAST_SUCCESS = "playlist_last_success_at"
    private const val KEY_PLAYLIST_LAST_FAILURE = "playlist_last_failure_at"
    private const val KEY_PLAYLIST_FAIL_COUNT = "playlist_fail_count"
    private const val KEY_EPG_LAST_FAILURE = "epg_last_failure_at"
    private const val KEY_EPG_FAIL_COUNT = "epg_fail_count"
    // t186 (F1): remote-control habits.
    private const val KEY_REMOTE_UPDOWN = "remote_updown"
    private const val KEY_REMOTE_OK = "remote_ok"
    private const val KEY_REMOTE_BACK = "remote_back"
    private const val KEY_REMOTE_DIGITS = "remote_digits"
    private const val KEY_REMOTE_CHANNEL_KEYS = "remote_channel_keys"
    private const val KEY_REMOTE_INVERT_UPDOWN = "remote_invert_updown"
    // FULLFIX §7：功能→按键全映射（与 RemoteBindings.PREFS_KEY 保持单源一致）。
    private const val KEY_REMOTE_ACTION_BINDINGS = RemoteBindings.PREFS_KEY
    // t205: start-up buffer tier (300/400/500 ms), default 稳/500.
    private const val KEY_PLAYBACK_BUFFER_MIN = "playback_buffer_min"
    // t218: neighbour pre-connect experiment (default OFF — opt-in only).
    private const val KEY_ZAP_PRECONNECT = "zap_preconnect_enabled"
    // t220: multicast pre-warm experiment (default OFF).
    private const val KEY_MULTICAST_PREWARM = "multicast_prewarm_enabled"
    // t231: 睛彩 app-side experiment selector (default "off" → behaviour unchanged).
    private const val KEY_JINGCAI_EXPERIMENT = "jingcai_experiment"
    // 信息卡 OK 行为（默认两段式 TWO_STEP，可切 DIRECT）。
    private const val KEY_INFO_OK_MODE = "pref_info_ok_mode"
    // UI 全局文字+台标缩放档位（小 / 中[默认] / 大）。
    private const val KEY_UI_SCALE = "pref_ui_scale"
    // 应用界面与 Web 控制台显示语言（首次运行主动选择）。
    private const val KEY_APP_LANGUAGE = "pref_app_language"
    // 多播放源列表、当前激活源 ID、全局自定义 UA 与自定义 HTTP Header。
    private const val KEY_PLAYLIST_SOURCES = "playlist_sources_v1"
    private const val KEY_ACTIVE_SOURCE_ID = "active_source_id_v1"
    private const val KEY_GLOBAL_USER_AGENT = "pref_global_user_agent"
    private const val KEY_GLOBAL_CUSTOM_HEADERS = "pref_global_custom_headers"
    private const val KEY_VIDEO_ASPECT_MODE = "pref_video_aspect_mode"
    private const val KEY_CHANNEL_ASPECT_OVERRIDES = "pref_channel_aspect_overrides_json"
    private const val KEY_PERF_HUD_ENABLED = "pref_perf_hud_enabled"
    private const val KEY_AUTO_CHECK_UPDATE = "pref_auto_check_update"
    private const val KEY_AUTO_START_ON_BOOT = "pref_auto_start_on_boot"
    private const val KEY_RESUME_LAST_CHANNEL = "pref_resume_last_channel"
    private const val KEY_HOME_PIP_ENABLED = "pref_home_pip_enabled"
    private const val KEY_DOUBLE_BACK_EXIT = "pref_double_back_exit"
    private const val KEY_FAVORITE_URLS = "pref_favorite_urls_v1"
    private const val KEY_GROUP_CONFIGS_JSON = "pref_group_configs_v1"
    private const val KEY_PLAYLIST_SORT_MODE = "pref_playlist_sort_mode"
    private const val KEY_EPG_RETENTION_DAYS = "pref_epg_retention_days"
    private const val KEY_EPG_UPDATE_ON_PLAYLIST_CHANGE = "pref_epg_update_on_playlist_change"
    private const val KEY_EPG_ENABLED = "pref_epg_enabled"
    private const val KEY_DRAWER_EPG_MODE = "pref_drawer_epg_mode"
    private const val KEY_UI_TRANSPARENCY_PCT = "pref_ui_transparency_pct"
    private const val KEY_INFO_PANEL_TIMEOUT_SEC = "pref_info_panel_timeout_sec"
    private const val KEY_SHOW_INFO_ON_ZAP = "pref_show_info_on_zap"
    private const val KEY_SHOW_CLOCK_IN_PLAYER = "pref_show_clock_in_player"
    private const val KEY_SHOW_EXACT_RESOLUTION = "pref_show_exact_resolution"
    private const val KEY_SHOW_FAVORITES_GROUP = "pref_show_favorites_group"
    private const val KEY_SHOW_ALL_CHANNELS_GROUP = "pref_show_all_channels_group"
    private const val KEY_REBUILD_ON_4K_ZAP = "pref_rebuild_on_4k_zap"
    private const val KEY_VIDEO_DECODER_MODE = "pref_video_decoder_mode"
    private const val KEY_DEFAULT_SUBTITLES_ENABLED = "pref_default_subtitles_enabled"
    private const val KEY_SUBTITLE_PREFERRED_LANG = "pref_subtitle_preferred_lang"
    private const val KEY_IP_STACK_PREFERENCE = "pref_ip_stack_preference"
    private const val KEY_DNS_MODE = "pref_dns_mode"
    private const val KEY_AUTO_FRAME_RATE = "pref_auto_frame_rate"
    private const val KEY_AUDIO_BOOST_PCT = "pref_audio_boost_pct"
    private const val KEY_AUDIO_DELAY_SPEAKER_MS = "pref_audio_delay_speaker_ms"
    private const val KEY_AUDIO_DELAY_BT_MS = "pref_audio_delay_bt_ms"
    private const val KEY_AUDIO_DELAY_HDMI_MS = "pref_audio_delay_hdmi_ms"
    private const val KEY_EPG_OFFSET_MINUTES = "pref_epg_offset_minutes"
    private const val KEY_CHANNEL_DECODER_OVERRIDES = "pref_channel_decoder_overrides_v1"
    private const val KEY_AUDIO_PASSTHROUGH_MODE = "pref_audio_passthrough_mode"
    private const val KEY_AUDIO_DECODER_MODE = "pref_audio_decoder_mode"
    private const val KEY_WEBUI_BACKGROUND_ENABLED = "pref_webui_background_enabled"
    private const val KEY_WEBVIEW_PLAYBACK_ENABLED = "pref_webview_playback_enabled"
    private const val KEY_WEBVIEW_QUALITY_MODE = "pref_webview_quality_mode"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun getLiveSource(context: Context): String {
        return getPrefs(context).getString(KEY_LIVE_SOURCE, "") ?: ""
    }

    fun setLiveSource(context: Context, url: String) {
        getPrefs(context).edit().putString(KEY_LIVE_SOURCE, url).apply()
    }

    fun getEpgSource(context: Context): String {
        return getPrefs(context).getString(KEY_EPG_SOURCE, "") ?: ""
    }

    fun setEpgSource(context: Context, url: String) {
        getPrefs(context).edit().putString(KEY_EPG_SOURCE, url).apply()
    }

    private val LONG_KEYS = setOf(
        KEY_LAST_EPG_UPDATE_TIME,
        KEY_SOURCE_VERSION,
        KEY_PLAYLIST_LAST_SUCCESS,
        KEY_PLAYLIST_LAST_FAILURE,
        KEY_EPG_LAST_FAILURE,
    )

    private fun readLong(prefs: SharedPreferences, key: String, default: Long = 0L): Long =
        try {
            prefs.getLong(key, default)
        } catch (_: ClassCastException) {
            // Older backups may contain Int values. Avoid copying the entire map on normal reads.
            (prefs.all[key] as? Number)?.toLong() ?: default
        }

    fun getLastEpgUpdateTime(context: Context): Long {
        return readLong(getPrefs(context), KEY_LAST_EPG_UPDATE_TIME, 0L)
    }

    fun setLastEpgUpdateTime(context: Context, time: Long) {
        getPrefs(context).edit().putLong(KEY_LAST_EPG_UPDATE_TIME, time).apply()
    }

    fun getLastChannel(context: Context): Pair<String?, String?> {
        val prefs = getPrefs(context)
        val url = prefs.getString(KEY_LAST_CHANNEL_URL, null)
        val title = prefs.getString(KEY_LAST_CHANNEL_TITLE, null)
        return Pair(url, title)
    }

    fun setLastChannel(context: Context, url: String, title: String) {
        getPrefs(context).edit()
            .putString(KEY_LAST_CHANNEL_URL, url)
            .putString(KEY_LAST_CHANNEL_TITLE, title)
            .apply()
    }

    fun getPlaylistFileName(context: Context): String? {
        return getPrefs(context).getString(KEY_PLAYLIST_FILE_NAME, null)
    }

    fun commitPlaylistRefresh(context: Context, fileName: String, version: Long) {
        getPrefs(context).edit()
            .putString(KEY_PLAYLIST_FILE_NAME, fileName)
            .putLong(KEY_SOURCE_VERSION, version)
            .apply()
    }

    @Synchronized
    fun activateSource(context: Context, source: PlaylistSource, fileName: String, version: Long, removeId: String?) {
        val current = getSources(context)
        val catalog = if (removeId == null) current else PlaylistSources.remove(current, removeId)
        val updated = PlaylistSources.upsert(catalog, source)
        getPrefs(context).edit()
            .putString(KEY_PLAYLIST_SOURCES, PlaylistSources.serialize(updated))
            .putString(KEY_ACTIVE_SOURCE_ID, source.id)
            .putString(KEY_LIVE_SOURCE, source.url)
            .putString(KEY_EPG_SOURCE, source.epgUrl)
            .putString(KEY_PLAYLIST_FILE_NAME, fileName)
            .putLong(KEY_SOURCE_VERSION, version)
            .apply()
    }

    fun getSourceVersion(context: Context): Long = readLong(getPrefs(context), KEY_SOURCE_VERSION, 0L)

    fun setSourceVersion(context: Context, version: Long) {
        getPrefs(context).edit().putLong(KEY_SOURCE_VERSION, version).apply()
    }

    // t133/t159: recent channels — one compact string (see RecentChannels.encode), ≤10 entries.
    // Writes use commit(): the value is tiny, and apply() can lose the write when the process is
    // force-stopped right after the user clears the list (the CI10104 blocker).
    fun getRecentChannels(context: Context): String? =
        getPrefs(context).getString(KEY_RECENT_CHANNELS, null)

    fun setRecentChannels(context: Context, encoded: String) {
        getPrefs(context).edit()
            .putString(KEY_RECENT_CHANNELS, encoded)
            .putBoolean(KEY_RECENT_CLEARED, false)
            .commit()
    }

    /** Remove the list and set the "user cleared it" marker in one atomic commit. */
    fun clearRecentChannels(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_RECENT_CHANNELS)
            .putBoolean(KEY_RECENT_CLEARED, true)
            .commit()
    }

    fun isRecentChannelsCleared(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_RECENT_CLEARED, false)

    // t154: perf-isolation switches (default ON; off isolates prefetch / logo decode cost).
    fun isLogoPrefetchEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_LOGO_PREFETCH_ENABLED, true)

    fun setLogoPrefetchEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_LOGO_PREFETCH_ENABLED, enabled).apply()
    }

    fun isLogoLoadEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_LOGO_LOAD_ENABLED, true)

    fun setLogoLoadEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_LOGO_LOAD_ENABLED, enabled).apply()
    }

    // ---- t172: automatic playlist / EPG updates ----
    fun getAutoUpdatePlaylist(context: Context): AutoUpdateConfig.Interval =
        AutoUpdateConfig.parse(getPrefs(context).getString(KEY_AUTO_UPDATE_PLAYLIST, null))

    fun setAutoUpdatePlaylist(context: Context, interval: AutoUpdateConfig.Interval) {
        getPrefs(context).edit().putString(KEY_AUTO_UPDATE_PLAYLIST, AutoUpdateConfig.encode(interval)).apply()
    }

    fun getAutoUpdateEpg(context: Context): AutoUpdateConfig.Interval =
        AutoUpdateConfig.parse(getPrefs(context).getString(KEY_AUTO_UPDATE_EPG, null))

    fun setAutoUpdateEpg(context: Context, interval: AutoUpdateConfig.Interval) {
        getPrefs(context).edit().putString(KEY_AUTO_UPDATE_EPG, AutoUpdateConfig.encode(interval)).apply()
    }

    fun getPlaylistLastSuccess(context: Context): Long =
        readLong(getPrefs(context), KEY_PLAYLIST_LAST_SUCCESS, 0L)

    fun setPlaylistLastSuccess(context: Context, at: Long) {
        getPrefs(context).edit()
            .putLong(KEY_PLAYLIST_LAST_SUCCESS, at)
            .putLong(KEY_PLAYLIST_LAST_FAILURE, 0L)
            .putInt(KEY_PLAYLIST_FAIL_COUNT, 0)
            .apply()
    }

    fun getPlaylistLastFailure(context: Context): Long =
        readLong(getPrefs(context), KEY_PLAYLIST_LAST_FAILURE, 0L)

    fun getPlaylistFailCount(context: Context): Int =
        getPrefs(context).getInt(KEY_PLAYLIST_FAIL_COUNT, 0)

    fun recordPlaylistFailure(context: Context, at: Long) {
        val prefs = getPrefs(context)
        prefs.edit()
            .putLong(KEY_PLAYLIST_LAST_FAILURE, at)
            .putInt(KEY_PLAYLIST_FAIL_COUNT, prefs.getInt(KEY_PLAYLIST_FAIL_COUNT, 0) + 1)
            .apply()
    }

    fun getEpgLastFailure(context: Context): Long =
        readLong(getPrefs(context), KEY_EPG_LAST_FAILURE, 0L)

    fun getEpgFailCount(context: Context): Int =
        getPrefs(context).getInt(KEY_EPG_FAIL_COUNT, 0)

    fun recordEpgFailure(context: Context, at: Long) {
        val prefs = getPrefs(context)
        prefs.edit()
            .putLong(KEY_EPG_LAST_FAILURE, at)
            .putInt(KEY_EPG_FAIL_COUNT, prefs.getInt(KEY_EPG_FAIL_COUNT, 0) + 1)
            .apply()
    }

    /** t205: the persisted start-up buffer tier; unknown values fall back to 稳/500. */
    fun getPlaybackBufferMin(context: Context): Int =
        LoadControlTuning.sanitize(getPrefs(context).getInt(KEY_PLAYBACK_BUFFER_MIN, LoadControlTuning.DEFAULT_BUFFER_MIN_MS))

    /** t218: neighbour pre-connect is an opt-in experiment; default OFF keeps behaviour unchanged. */
    fun getZapPreconnectEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_ZAP_PRECONNECT, false)

    /** t220: multicast pre-warm is a second opt-in experiment; default OFF. */
    fun getMulticastPrewarmEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_MULTICAST_PREWARM, false)

    /** t231: "off" | "e1" | "e2" | "e3" — one experiment at a time, default off. */
    fun getJingcaiExperiment(context: Context): String =
        getPrefs(context).getString(KEY_JINGCAI_EXPERIMENT, "off") ?: "off"

    fun setJingcaiExperiment(context: Context, id: String) {
        getPrefs(context).edit().putString(KEY_JINGCAI_EXPERIMENT, id).apply()
    }

    fun setMulticastPrewarmEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_MULTICAST_PREWARM, enabled).apply()
    }

    fun setZapPreconnectEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ZAP_PRECONNECT, enabled).apply()
    }

    fun setPlaybackBufferMin(context: Context, value: Int) {
        getPrefs(context).edit().putInt(KEY_PLAYBACK_BUFFER_MIN, LoadControlTuning.sanitize(value)).apply()
    }

    // ---- t186: remote habits (read on every key event, so a change applies immediately) ----
    fun getRemoteSettings(context: Context): RemoteHabits.Settings {
        val p = getPrefs(context)
        return RemoteHabits.Settings(
            upDown = RemoteHabits.parseUpDown(p.getString(KEY_REMOTE_UPDOWN, null)),
            ok = RemoteHabits.parseOk(p.getString(KEY_REMOTE_OK, null)),
            back = RemoteHabits.parseBack(p.getString(KEY_REMOTE_BACK, null)),
            digits = RemoteHabits.parseDigits(p.getString(KEY_REMOTE_DIGITS, null)),
            channelKeysEnabled = p.getBoolean(KEY_REMOTE_CHANNEL_KEYS, true),
            invertUpDown = p.getBoolean(KEY_REMOTE_INVERT_UPDOWN, false),
        )
    }

    fun isRemoteInvertUpDown(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_REMOTE_INVERT_UPDOWN, false)

    fun setRemoteInvertUpDown(context: Context, invert: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_REMOTE_INVERT_UPDOWN, invert).apply()
    }

    fun setRemoteUpDown(context: Context, value: RemoteHabits.UpDown) {
        getPrefs(context).edit().putString(KEY_REMOTE_UPDOWN, value.name).apply()
    }

    fun setRemoteOk(context: Context, value: RemoteHabits.Ok) {
        getPrefs(context).edit().putString(KEY_REMOTE_OK, value.name).apply()
    }

    fun setRemoteBack(context: Context, value: RemoteHabits.Back) {
        getPrefs(context).edit().putString(KEY_REMOTE_BACK, value.name).apply()
    }

    fun setRemoteDigits(context: Context, value: RemoteHabits.Digits) {
        getPrefs(context).edit().putString(KEY_REMOTE_DIGITS, value.name).apply()
    }

    fun setRemoteChannelKeys(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_REMOTE_CHANNEL_KEYS, enabled).apply()
    }

    /** t186: 「恢复默认」 — clears every remote key so the built-in defaults apply again. */
    fun resetRemoteSettings(context: Context) {
        getPrefs(context).edit()
            .remove(KEY_REMOTE_UPDOWN)
            .remove(KEY_REMOTE_OK)
            .remove(KEY_REMOTE_BACK)
            .remove(KEY_REMOTE_DIGITS)
            .remove(KEY_REMOTE_CHANNEL_KEYS)
            .remove(KEY_REMOTE_INVERT_UPDOWN)
            .remove(KEY_REMOTE_ACTION_BINDINGS)
            .apply()
    }

    // ---- FULLFIX §7: function->key bindings (v1) with one-time legacy migration ----

    /** 是否有任一旧 remote_* key 被显式写过（用于判断是否要迁移老偏好）。 */
    private fun hasLegacyRemotePrefs(p: SharedPreferences): Boolean =
        p.contains(KEY_REMOTE_UPDOWN) || p.contains(KEY_REMOTE_OK) || p.contains(KEY_REMOTE_BACK) ||
            p.contains(KEY_REMOTE_DIGITS) || p.contains(KEY_REMOTE_CHANNEL_KEYS)

    /**
     * 读取功能→按键绑定：
     * - 已存 v1 → parse（损坏则 DEFAULT）；
     * - 未存 v1 但写过旧偏好 → migrate(旧 Settings) 并写回 v1 一次；
     * - 都没有 → DEFAULT。
     */
    fun getRemoteBindings(context: Context): List<KeyBinding> {
        val p = getPrefs(context)
        val raw = p.getString(KEY_REMOTE_ACTION_BINDINGS, null)
        if (raw != null) return RemoteBindings.parse(raw)
        val bindings = if (hasLegacyRemotePrefs(p)) RemoteBindings.migrate(getRemoteSettings(context)) else RemoteBindings.DEFAULT
        setRemoteBindings(context, bindings)
        return bindings
    }

    fun setRemoteBindings(context: Context, bindings: List<KeyBinding>) {
        getPrefs(context).edit().putString(KEY_REMOTE_ACTION_BINDINGS, RemoteBindings.serialize(bindings)).apply()
    }

    // ---- t32 Bug1: info-card OK mode (DIRECT default / TWO_STEP) ----
    fun getInfoOkMode(context: Context): InfoCardPolicy.InfoOkMode =
        InfoCardPolicy.parseInfoOkMode(getPrefs(context).getString(KEY_INFO_OK_MODE, null))

    fun setInfoOkMode(context: Context, mode: InfoCardPolicy.InfoOkMode) {
        getPrefs(context).edit().putString(KEY_INFO_OK_MODE, mode.name).apply()
    }

    fun getUiScale(context: Context): UiScalePreset =
        UiScalePreset.parse(getPrefs(context).getString(KEY_UI_SCALE, null))

    fun setUiScale(context: Context, preset: UiScalePreset) {
        getPrefs(context).edit().putString(KEY_UI_SCALE, preset.id).apply()
    }

    // ---- 应用语言（首次启动主动选择；设置与 Web 控制台实时切换） ----
    fun hasSelectedLanguage(context: Context): Boolean =
        !getPrefs(context).getString(KEY_APP_LANGUAGE, null).isNullOrBlank()

    fun getAppLanguage(context: Context): AppLang {
        val raw = getPrefs(context).getString(KEY_APP_LANGUAGE, null)
        if (!raw.isNullOrBlank()) return AppLang.parse(raw)
        return if (java.util.Locale.getDefault().language.equals("zh", ignoreCase = true)) {
            AppLang.ZH
        } else {
            AppLang.EN
        }
    }

    fun setAppLanguage(context: Context, lang: AppLang) {
        getPrefs(context).edit().putString(KEY_APP_LANGUAGE, lang.code).apply()
        AppStrings.set(lang)
    }

    // ---- 多播放源管理（自动无缝迁移老单源配置） ----
    fun getSources(context: Context): List<PlaylistSource> {
        val p = getPrefs(context)
        val parsed = PlaylistSources.parse(p.getString(KEY_PLAYLIST_SOURCES, null))
        if (parsed.isNotEmpty()) return parsed
        val legacyLive = p.getString(KEY_LIVE_SOURCE, "").orEmpty().trim()
        if (legacyLive.isEmpty()) return emptyList()
        val legacyEpg = p.getString(KEY_EPG_SOURCE, "").orEmpty().trim()
        val migrated = listOf(
            PlaylistSource(
                id = PlaylistSources.newId(legacyLive),
                name = PlaylistSources.defaultNameForUrl(legacyLive),
                url = legacyLive,
                epgUrl = legacyEpg,
                enabled = true,
            )
        )
        saveSources(context, migrated, migrated.first().id)
        return migrated
    }

    fun getActiveSourceId(context: Context): String? =
        getPrefs(context).getString(KEY_ACTIVE_SOURCE_ID, null)?.takeIf { it.isNotBlank() }

    fun getActiveSource(context: Context): PlaylistSource? {
        val list = getSources(context)
        return PlaylistSources.activeSource(list, getActiveSourceId(context))
    }

    @Synchronized
    fun saveSources(context: Context, sources: List<PlaylistSource>, activeId: String? = getActiveSourceId(context)) {
        val resolvedActive = PlaylistSources.activeSource(sources, activeId)
        val editor = getPrefs(context).edit()
            .putString(KEY_PLAYLIST_SOURCES, PlaylistSources.serialize(sources))
        if (resolvedActive != null) {
            editor.putString(KEY_ACTIVE_SOURCE_ID, resolvedActive.id)
                .putString(KEY_LIVE_SOURCE, resolvedActive.url)
                .putString(KEY_EPG_SOURCE, resolvedActive.epgUrl)
        } else {
            editor.remove(KEY_ACTIVE_SOURCE_ID)
                .remove(KEY_LIVE_SOURCE)
        }
        editor.apply()
    }

    /** Save a pending WebUI entry without redirecting startup to an untested playlist. */
    @Synchronized
    fun saveCatalog(context: Context, sources: List<PlaylistSource>) {
        getPrefs(context).edit().putString(KEY_PLAYLIST_SOURCES, PlaylistSources.serialize(sources)).apply()
    }

    @Synchronized
    fun persistDetectedEpgForActiveSource(context: Context, detectedEpg: String, expectedVersion: Long) {
        if (getSourceVersion(context) != expectedVersion || getEpgSource(context).isNotBlank()) return
        val trimmed = detectedEpg.trim()
        if (trimmed.isBlank()) return
        val editor = getPrefs(context).edit().putString(KEY_EPG_SOURCE, trimmed)
        val current = getSources(context)
        val active = PlaylistSources.activeSource(current, getActiveSourceId(context))
        if (active != null && active.epgUrl.isBlank()) {
            val updated = PlaylistSources.upsert(current, active.copy(epgUrl = trimmed))
            editor.putString(KEY_PLAYLIST_SOURCES, PlaylistSources.serialize(updated))
        }
        editor.apply()
    }

    fun isWebUiBackgroundEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_WEBUI_BACKGROUND_ENABLED, true)

    fun setWebUiBackgroundEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_WEBUI_BACKGROUND_ENABLED, enabled).apply()
    }

    fun isWebViewPlaybackEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_WEBVIEW_PLAYBACK_ENABLED, true)

    fun setWebViewPlaybackEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_WEBVIEW_PLAYBACK_ENABLED, enabled).apply()
    }

    fun getWebQualityPreference(context: Context): WebQualityPreference =
        WebQualityPreference.parse(getPrefs(context).getString(KEY_WEBVIEW_QUALITY_MODE, null))

    fun setWebQualityPreference(context: Context, pref: WebQualityPreference) {
        getPrefs(context).edit().putString(KEY_WEBVIEW_QUALITY_MODE, pref.id).apply()
    }

    // ---- 全局自定义 User-Agent 与 HTTP Header ----
    fun getGlobalUserAgent(context: Context): String =
        getPrefs(context).getString(KEY_GLOBAL_USER_AGENT, "").orEmpty().trim()

    fun setGlobalUserAgent(context: Context, ua: String) {
        getPrefs(context).edit().putString(KEY_GLOBAL_USER_AGENT, ua.trim()).apply()
    }

    fun getGlobalCustomHeaders(context: Context): String =
        getPrefs(context).getString(KEY_GLOBAL_CUSTOM_HEADERS, "").orEmpty().trim()

    fun setGlobalCustomHeaders(context: Context, headersRaw: String) {
        getPrefs(context).edit().putString(KEY_GLOBAL_CUSTOM_HEADERS, headersRaw.trim()).apply()
    }

    /** t189: write the EPG failure state in one step (single source: AutoUpdateConfig). */
    fun setEpgFailureState(context: Context, lastFailureAt: Long, failCount: Int) {
        getPrefs(context).edit()
            .putLong(KEY_EPG_LAST_FAILURE, lastFailureAt)
            .putInt(KEY_EPG_FAIL_COUNT, failCount)
            .apply()
    }

    fun clearEpgFailure(context: Context) {
        getPrefs(context).edit()
            .putLong(KEY_EPG_LAST_FAILURE, 0L)
            .putInt(KEY_EPG_FAIL_COUNT, 0)
            .apply()
    }

    fun getVideoAspectMode(context: Context): VideoAspectMode =
        VideoAspectMode.parse(getPrefs(context).getString(KEY_VIDEO_ASPECT_MODE, null))

    fun setVideoAspectMode(context: Context, mode: VideoAspectMode) {
        getPrefs(context).edit().putString(KEY_VIDEO_ASPECT_MODE, mode.id).apply()
    }

    /** 读取单频道专属画面比例覆盖；未单独设置时返回 null（跟随全局默认）。 */
    fun getChannelAspectMode(context: Context, channelKey: String?): VideoAspectMode? {
        val k = channelKey?.trim().orEmpty()
        if (k.isEmpty()) return null
        val raw = getPrefs(context).getString(KEY_CHANNEL_ASPECT_OVERRIDES, null).orEmpty()
        if (raw.isBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            val id = obj.optString(k, "").trim()
            if (id.isEmpty()) null else VideoAspectMode.parse(id)
        }.getOrNull()
    }

    /** 保存单频道专属画面比例覆盖；若传入 null 或等于全局默认，则清除该频道覆盖。 */
    fun setChannelAspectMode(context: Context, channelKey: String?, mode: VideoAspectMode?) {
        val k = channelKey?.trim().orEmpty()
        if (k.isEmpty()) return
        val prefs = getPrefs(context)
        val obj = runCatching {
            val raw = prefs.getString(KEY_CHANNEL_ASPECT_OVERRIDES, null).orEmpty()
            if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }.getOrElse { JSONObject() }
        val globalDefault = getVideoAspectMode(context)
        if (mode == null || mode == globalDefault) {
            obj.remove(k)
        } else {
            obj.put(k, mode.id)
        }
        prefs.edit().putString(KEY_CHANNEL_ASPECT_OVERRIDES, obj.toString()).apply()
    }

    fun clearAllChannelAspectOverrides(context: Context) {
        getPrefs(context).edit().remove(KEY_CHANNEL_ASPECT_OVERRIDES).apply()
    }

    fun isPerfHudEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_PERF_HUD_ENABLED, false)

    fun setPerfHudEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_PERF_HUD_ENABLED, enabled).apply()
    }

    fun isAutoCheckUpdateEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_AUTO_CHECK_UPDATE, true)

    fun setAutoCheckUpdateEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_AUTO_CHECK_UPDATE, enabled).apply()
    }

    fun isAutoStartOnBoot(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_AUTO_START_ON_BOOT, false)

    fun setAutoStartOnBoot(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_AUTO_START_ON_BOOT, enabled).apply()
    }

    fun isResumeLastChannel(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_RESUME_LAST_CHANNEL, true)

    fun setResumeLastChannel(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_RESUME_LAST_CHANNEL, enabled).apply()
    }

    fun isHomePipEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_HOME_PIP_ENABLED, false)

    fun setHomePipEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HOME_PIP_ENABLED, enabled).apply()
    }

    fun isDoubleBackExitEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_DOUBLE_BACK_EXIT, true)

    fun setDoubleBackExitEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DOUBLE_BACK_EXIT, enabled).apply()
    }

    fun getFavoriteUrls(context: Context): Set<String> =
        getPrefs(context).getStringSet(KEY_FAVORITE_URLS, emptySet())?.toSet() ?: emptySet()

    fun toggleFavoriteUrl(context: Context, url: String): Boolean {
        val current = getFavoriteUrls(context).toMutableSet()
        val added = if (current.contains(url)) {
            current.remove(url)
            false
        } else {
            current.add(url)
            true
        }
        getPrefs(context).edit().putStringSet(KEY_FAVORITE_URLS, current).apply()
        return added
    }

    fun getPlaylistSortMode(context: Context): String =
        getPrefs(context).getString(KEY_PLAYLIST_SORT_MODE, "DEFAULT") ?: "DEFAULT"

    fun setPlaylistSortMode(context: Context, mode: String) {
        getPrefs(context).edit().putString(KEY_PLAYLIST_SORT_MODE, mode).apply()
    }

    data class SourceGroupConfig(
        val sortMode: String = "DEFAULT",
        val manualOrder: List<String> = emptyList(),
        val hiddenGroups: Set<String> = emptySet(),
    )

    fun getGroupConfigsJson(context: Context): String =
        getPrefs(context).getString(KEY_GROUP_CONFIGS_JSON, "{}").orEmpty()

    fun setGroupConfigsJson(context: Context, json: String) {
        getPrefs(context).edit().putString(KEY_GROUP_CONFIGS_JSON, json).apply()
    }

    fun getSourceGroupConfig(context: Context, sourceId: String): SourceGroupConfig = runCatching {
        val root = org.json.JSONObject(getGroupConfigsJson(context).ifBlank { "{}" })
        val obj = root.optJSONObject(sourceId) ?: return SourceGroupConfig()
        val sortMode = obj.optString("sortMode", "DEFAULT")
        val orderArr = obj.optJSONArray("manualOrder")
        val order = buildList {
            if (orderArr != null) {
                for (i in 0 until orderArr.length()) {
                    val s = orderArr.optString(i)
                    if (s.isNotBlank()) add(s)
                }
            }
        }
        val hiddenArr = obj.optJSONArray("hiddenGroups")
        val hidden = buildSet {
            if (hiddenArr != null) {
                for (i in 0 until hiddenArr.length()) {
                    val s = hiddenArr.optString(i)
                    if (s.isNotBlank()) add(s)
                }
            }
        }
        SourceGroupConfig(sortMode = sortMode, manualOrder = order, hiddenGroups = hidden)
    }.getOrDefault(SourceGroupConfig())

    fun saveSourceGroupConfig(context: Context, sourceId: String, config: SourceGroupConfig) {
        runCatching {
            val root = org.json.JSONObject(getGroupConfigsJson(context).ifBlank { "{}" })
            val obj = org.json.JSONObject().apply {
                put("sortMode", config.sortMode)
                put("manualOrder", org.json.JSONArray(config.manualOrder))
                put("hiddenGroups", org.json.JSONArray(config.hiddenGroups.toList()))
            }
            root.put(sourceId, obj)
            setGroupConfigsJson(context, root.toString())
        }
    }

    fun getEpgRetentionDays(context: Context): Int =
        getPrefs(context).getInt(KEY_EPG_RETENTION_DAYS, 7).coerceIn(1, 21)

    fun setEpgRetentionDays(context: Context, days: Int) {
        getPrefs(context).edit().putInt(KEY_EPG_RETENTION_DAYS, days.coerceIn(1, 21)).apply()
    }

    fun isEpgUpdateOnPlaylistChange(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_EPG_UPDATE_ON_PLAYLIST_CHANGE, true)

    fun setEpgUpdateOnPlaylistChange(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_EPG_UPDATE_ON_PLAYLIST_CHANGE, enabled).apply()
    }

    fun getUiTransparencyPct(context: Context): Int =
        getPrefs(context).getInt(KEY_UI_TRANSPARENCY_PCT, 18).coerceIn(0, 90)

    fun setUiTransparencyPct(context: Context, pct: Int) {
        getPrefs(context).edit().putInt(KEY_UI_TRANSPARENCY_PCT, pct.coerceIn(0, 90)).apply()
    }

    fun uiSurfaceAlpha(pct: Int): Float =
        (0.98f - pct.coerceIn(0, 90) * 0.0055f).coerceIn(0.45f, 0.98f)

    fun getInfoPanelTimeoutSec(context: Context): Int =
        getPrefs(context).getInt(KEY_INFO_PANEL_TIMEOUT_SEC, 5).coerceIn(2, 15)

    fun setInfoPanelTimeoutSec(context: Context, sec: Int) {
        getPrefs(context).edit().putInt(KEY_INFO_PANEL_TIMEOUT_SEC, sec.coerceIn(2, 15)).apply()
    }

    fun isShowInfoOnZap(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SHOW_INFO_ON_ZAP, true)

    fun setShowInfoOnZap(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SHOW_INFO_ON_ZAP, enabled).apply()
    }

    fun isShowClockInPlayer(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SHOW_CLOCK_IN_PLAYER, false)

    fun setShowClockInPlayer(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SHOW_CLOCK_IN_PLAYER, enabled).apply()
    }

    fun isShowExactResolution(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SHOW_EXACT_RESOLUTION, false)

    fun setShowExactResolution(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SHOW_EXACT_RESOLUTION, enabled).apply()
    }

    fun isShowFavoritesGroup(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SHOW_FAVORITES_GROUP, true)

    fun setShowFavoritesGroup(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SHOW_FAVORITES_GROUP, enabled).apply()
    }

    fun isShowAllChannelsGroup(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_SHOW_ALL_CHANNELS_GROUP, true)

    fun setShowAllChannelsGroup(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SHOW_ALL_CHANNELS_GROUP, enabled).apply()
    }

    fun isRebuildOn4kZap(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_REBUILD_ON_4K_ZAP, false)

    fun setRebuildOn4kZap(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_REBUILD_ON_4K_ZAP, enabled).apply()
    }

    fun getVideoDecoderMode(context: Context): String =
        getPrefs(context).getString(KEY_VIDEO_DECODER_MODE, "HARDWARE") ?: "HARDWARE"

    fun setVideoDecoderMode(context: Context, mode: String) {
        getPrefs(context).edit().putString(KEY_VIDEO_DECODER_MODE, mode).apply()
    }

    fun isDefaultSubtitlesEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_DEFAULT_SUBTITLES_ENABLED, true)

    fun setDefaultSubtitlesEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DEFAULT_SUBTITLES_ENABLED, enabled).apply()
    }

    fun getSubtitlePreferredLang(context: Context): String =
        getPrefs(context).getString(KEY_SUBTITLE_PREFERRED_LANG, "auto") ?: "auto"

    fun setSubtitlePreferredLang(context: Context, lang: String) {
        getPrefs(context).edit().putString(KEY_SUBTITLE_PREFERRED_LANG, lang).apply()
    }

    fun getIpStackPreference(context: Context): IpStackPreference =
        IpStackPreference.parse(getPrefs(context).getString(KEY_IP_STACK_PREFERENCE, null))

    fun setIpStackPreference(context: Context, preference: IpStackPreference) {
        getPrefs(context).edit().putString(KEY_IP_STACK_PREFERENCE, preference.id).apply()
        NetUtil.setIpStackPreference(preference)
    }

    fun getDnsMode(context: Context): DnsMode =
        DnsMode.parse(getPrefs(context).getString(KEY_DNS_MODE, null))

    fun setDnsMode(context: Context, mode: DnsMode) {
        getPrefs(context).edit().putString(KEY_DNS_MODE, mode.id).apply()
        NetUtil.setDnsMode(mode)
        DohResolver.clearCache()
    }

    fun isAutoFrameRateEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_AUTO_FRAME_RATE, false)

    fun setAutoFrameRateEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_AUTO_FRAME_RATE, enabled).apply()
    }

    fun getAudioBoostPct(context: Context): Int =
        AudioPcmMath.clampBoostPct(getPrefs(context).getInt(KEY_AUDIO_BOOST_PCT, AudioPcmMath.DEFAULT_BOOST_PCT))

    fun setAudioBoostPct(context: Context, pct: Int) {
        getPrefs(context).edit().putInt(KEY_AUDIO_BOOST_PCT, AudioPcmMath.clampBoostPct(pct)).apply()
    }

    fun getAudioDelayMs(context: Context, route: AudioOutputRoute): Int {
        val key = audioDelayKeyFor(route)
        return AudioPcmMath.clampDelayMs(getPrefs(context).getInt(key, 0))
    }

    fun setAudioDelayMs(context: Context, route: AudioOutputRoute, delayMs: Int) {
        getPrefs(context).edit().putInt(audioDelayKeyFor(route), AudioPcmMath.clampDelayMs(delayMs)).apply()
    }

    private fun audioDelayKeyFor(route: AudioOutputRoute): String = when (route) {
        AudioOutputRoute.BLUETOOTH -> KEY_AUDIO_DELAY_BT_MS
        AudioOutputRoute.HDMI -> KEY_AUDIO_DELAY_HDMI_MS
        AudioOutputRoute.SPEAKER -> KEY_AUDIO_DELAY_SPEAKER_MS
    }

    fun getAudioPassthroughMode(context: Context): AudioPassthroughMode =
        AudioPassthroughMode.parse(getPrefs(context).getString(KEY_AUDIO_PASSTHROUGH_MODE, null))

    fun setAudioPassthroughMode(context: Context, mode: AudioPassthroughMode) {
        getPrefs(context).edit().putString(KEY_AUDIO_PASSTHROUGH_MODE, mode.id).apply()
    }

    fun getAudioDecoderMode(context: Context): AudioDecoderMode =
        AudioDecoderMode.parse(getPrefs(context).getString(KEY_AUDIO_DECODER_MODE, null))

    fun setAudioDecoderMode(context: Context, mode: AudioDecoderMode) {
        getPrefs(context).edit().putString(KEY_AUDIO_DECODER_MODE, mode.id).apply()
    }

    fun getEpgOffsetMinutes(context: Context): Int =
        getPrefs(context).getInt(KEY_EPG_OFFSET_MINUTES, 0).coerceIn(-720, 720)

    fun setEpgOffsetMinutes(context: Context, minutes: Int) {
        getPrefs(context).edit().putInt(KEY_EPG_OFFSET_MINUTES, minutes.coerceIn(-720, 720)).apply()
    }

    fun isEpgEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_EPG_ENABLED, true)

    fun setEpgEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_EPG_ENABLED, enabled).apply()
    }

    fun getDrawerEpgMode(context: Context): DrawerEpgMode =
        DrawerEpgMode.parse(getPrefs(context).getString(KEY_DRAWER_EPG_MODE, null))

    fun setDrawerEpgMode(context: Context, mode: DrawerEpgMode) {
        getPrefs(context).edit().putString(KEY_DRAWER_EPG_MODE, mode.id).apply()
    }

    /** Per-channel decoder override: `"auto"` (follow global), `"HARDWARE"`, or `"SOFTWARE"`. */
    fun getChannelDecoderOverride(context: Context, channelKey: String): String {
        if (channelKey.isBlank()) return "auto"
        val map = readChannelDecoderMap(context)
        return map[channelKey] ?: "auto"
    }

    fun setChannelDecoderOverride(context: Context, channelKey: String, mode: String) {
        if (channelKey.isBlank()) return
        val normalized = when (mode.uppercase()) {
            "HARDWARE", "HW" -> "HARDWARE"
            "SOFTWARE", "SW" -> "SOFTWARE"
            else -> "auto"
        }
        val map = LinkedHashMap(readChannelDecoderMap(context))
        if (normalized == "auto") {
            map.remove(channelKey)
        } else {
            map.remove(channelKey)
            map[channelKey] = normalized
            while (map.size > 128) {
                val eldest = map.entries.firstOrNull()?.key ?: break
                map.remove(eldest)
            }
        }
        val obj = org.json.JSONObject()
        for ((k, v) in map) obj.put(k, v)
        channelDecoderCache = map.toMap()
        getPrefs(context).edit().putString(KEY_CHANNEL_DECODER_OVERRIDES, obj.toString()).apply()
    }

    fun resolveEffectiveSoftVideo(
        globalDecoderMode: String,
        channelOverride: String,
    ): Boolean = when (channelOverride.uppercase()) {
        "SOFTWARE", "SW" -> true
        "HARDWARE", "HW" -> false
        else -> globalDecoderMode == "SOFTWARE"
    }

    @Volatile
    private var channelDecoderCache: Map<String, String>? = null

    private fun readChannelDecoderMap(context: Context): Map<String, String> {
        channelDecoderCache?.let { return it }
        val raw = getPrefs(context).getString(KEY_CHANNEL_DECODER_OVERRIDES, null).orEmpty()
        val parsed = if (raw.isBlank()) {
            emptyMap()
        } else {
            runCatching {
                val obj = org.json.JSONObject(raw)
                val out = LinkedHashMap<String, String>(obj.length())
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (k.isNotBlank() && (v == "HARDWARE" || v == "SOFTWARE")) {
                        out[k] = v
                    }
                }
                out.toMap()
            }.getOrDefault(emptyMap())
        }
        channelDecoderCache = parsed
        return parsed
    }

    private val VOLATILE_BACKUP_KEYS = setOf(
        KEY_SOURCE_VERSION,
        KEY_PLAYLIST_FILE_NAME,
        KEY_LAST_EPG_UPDATE_TIME,
        KEY_PLAYLIST_LAST_SUCCESS,
        KEY_PLAYLIST_LAST_FAILURE,
        KEY_PLAYLIST_FAIL_COUNT,
        KEY_EPG_LAST_FAILURE,
        KEY_EPG_FAIL_COUNT,
    )

    private val BOOLEAN_BACKUP_KEYS = setOf(
        KEY_LOGO_PREFETCH_ENABLED,
        KEY_LOGO_LOAD_ENABLED,
        KEY_ZAP_PRECONNECT,
        KEY_MULTICAST_PREWARM,
        KEY_REMOTE_CHANNEL_KEYS,
        KEY_REMOTE_INVERT_UPDOWN,
        KEY_AUTO_CHECK_UPDATE,
        KEY_AUTO_START_ON_BOOT,
        KEY_RESUME_LAST_CHANNEL,
        KEY_HOME_PIP_ENABLED,
        KEY_DOUBLE_BACK_EXIT,
        KEY_EPG_ENABLED,
        KEY_EPG_UPDATE_ON_PLAYLIST_CHANGE,
        KEY_SHOW_INFO_ON_ZAP,
        KEY_SHOW_CLOCK_IN_PLAYER,
        KEY_SHOW_EXACT_RESOLUTION,
        KEY_SHOW_FAVORITES_GROUP,
        KEY_SHOW_ALL_CHANNELS_GROUP,
        KEY_REBUILD_ON_4K_ZAP,
        KEY_DEFAULT_SUBTITLES_ENABLED,
        KEY_AUTO_FRAME_RATE,
        KEY_RECENT_CLEARED,
        KEY_WEBUI_BACKGROUND_ENABLED,
        KEY_WEBVIEW_PLAYBACK_ENABLED,
    )

    private val INT_BACKUP_KEYS = setOf(
        KEY_PLAYBACK_BUFFER_MIN,
        KEY_EPG_RETENTION_DAYS,
        KEY_UI_TRANSPARENCY_PCT,
        KEY_INFO_PANEL_TIMEOUT_SEC,
        KEY_AUDIO_BOOST_PCT,
        KEY_AUDIO_DELAY_SPEAKER_MS,
        KEY_AUDIO_DELAY_BT_MS,
        KEY_AUDIO_DELAY_HDMI_MS,
        KEY_EPG_OFFSET_MINUTES,
    )

    private val STRING_SET_BACKUP_KEYS = setOf(
        KEY_FAVORITE_URLS,
    )

    private val PRESERVED_ON_RESET_KEYS = setOf(
        KEY_APP_LANGUAGE,
        "legacy_sources_copied",
        KEY_LIVE_SOURCE,
        KEY_EPG_SOURCE,
        KEY_PLAYLIST_SOURCES,
        KEY_ACTIVE_SOURCE_ID,
        KEY_FAVORITE_URLS,
        KEY_RECENT_CHANNELS,
        KEY_RECENT_CLEARED,
        KEY_LAST_CHANNEL_URL,
        KEY_LAST_CHANNEL_TITLE,
    ) + VOLATILE_BACKUP_KEYS

    /** 还原全部产品设置到默认状态，保留已导入的播放列表、收藏与观看历史。 */
    fun resetPreferencesToDefaults(context: Context) {
        val prefs = getPrefs(context)
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (key !in PRESERVED_ON_RESET_KEYS) {
                editor.remove(key)
            }
        }
        editor.commit()
        channelDecoderCache = null
        NetUtil.setIpStackPreference(IpStackPreference.IPV6_FIRST)
        NetUtil.setDnsMode(DnsMode.SYSTEM)
        DohResolver.clearCache()
    }

    fun exportBackupJson(context: Context): String {
        val all = getPrefs(context).all
        val root = org.json.JSONObject()
        root.put("app", "IQTV Lite")
        root.put("schema", 1)
        val entries = org.json.JSONObject()
        for ((k, v) in all) {
            if (k in VOLATILE_BACKUP_KEYS) continue
            when (v) {
                is Boolean, is Int, is Long, is Float, is Double, is String -> entries.put(k, v)
                is Set<*> -> entries.put(k, org.json.JSONArray(v.mapNotNull { it?.toString() }))
            }
        }
        root.put("prefs", entries)
        return root.toString(2)
    }

    fun importBackupJson(context: Context, raw: String): Boolean = runCatching {
        val root = org.json.JSONObject(raw.removePrefix("\uFEFF").trim())
        val prefsObj = root.optJSONObject("prefs") ?: return false
        val editor = getPrefs(context).edit()
        val keys = prefsObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k in VOLATILE_BACKUP_KEYS) continue
            val v = prefsObj.opt(k)
            when {
                k in BOOLEAN_BACKUP_KEYS && v is Boolean -> editor.putBoolean(k, v)
                k in INT_BACKUP_KEYS && v is Number -> editor.putInt(k, v.toInt())
                k in LONG_KEYS && v is Number -> editor.putLong(k, v.toLong())
                k in STRING_SET_BACKUP_KEYS && v is org.json.JSONArray -> {
                    val set = LinkedHashSet<String>()
                    for (i in 0 until v.length()) {
                        val s = v.optString(i)
                        if (s.isNotBlank()) set.add(s)
                    }
                    editor.putStringSet(k, set)
                }
                k !in BOOLEAN_BACKUP_KEYS && k !in INT_BACKUP_KEYS && k !in LONG_KEYS && k !in STRING_SET_BACKUP_KEYS -> {
                    when (v) {
                        is Boolean -> editor.putBoolean(k, v)
                        is Number -> editor.putInt(k, v.toInt())
                        is String -> editor.putString(k, v)
                        is org.json.JSONArray -> {
                            val set = LinkedHashSet<String>()
                            for (i in 0 until v.length()) {
                                val s = v.optString(i)
                                if (s.isNotBlank()) set.add(s)
                            }
                            editor.putStringSet(k, set)
                        }
                    }
                }
            }
        }
        editor.remove(KEY_PLAYLIST_FILE_NAME)
        editor.putLong(KEY_SOURCE_VERSION, getSourceVersion(context) + 1L)
        val ok = editor.commit()
        if (ok) {
            channelDecoderCache = null
            AppStrings.set(getAppLanguage(context))
            NetUtil.setIpStackPreference(getIpStackPreference(context))
            NetUtil.setDnsMode(getDnsMode(context))
            DohResolver.clearCache()
        }
        ok
    }.getOrDefault(false)
}
