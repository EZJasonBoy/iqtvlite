package tv.iqtvlite.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** 还原全部默认设置二次确认页。 */
@Composable
internal fun SettingsResetDefaultsView(
    lang: AppLang,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("还原默认设置", "Restore Default Settings"), tag = "settings_picker_title", textScale = textScale)
        HelpText(
            text = t(
                "恢复外观、播放解码、遥控等设置为默认。已添加的播放源、收藏与观看记录不受影响。",
                "Resets appearance, playback, and remote settings back to defaults. Your playlists, favorites, and watch history will be kept.",
            ),
            color = TvDesignTokens.TextSecondary,
            start = 4.dp,
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsItem(
            text = t("确认还原默认设置", "Confirm Restore Defaults"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = onConfirm,
        )
        RowGap()
        SettingsItem(
            text = t("取消", "Cancel"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
            onClick = onCancel,
        )
    }
}

@Composable
internal fun SettingsAboutProjectView(
    lang: AppLang,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onClose: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val versionDisplay = if (BuildConfig.VERSION_NAME.startsWith("v", ignoreCase = true)) {
        BuildConfig.VERSION_NAME
    } else {
        "v${BuildConfig.VERSION_NAME}"
    }
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsTopTitle(title = t("关于与开源协议", "Project & License"), tag = "settings_picker_title", textScale = textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG),
        ) {
            SettingsAboutBrandHeader(
                lang = lang,
                versionDisplay = versionDisplay,
                textScale = textScale,
            )
            SettingsGroupHeader(t("项目仓库", "Repository"))
            HelpText(
                text = "https://github.com/zqs1qiwan/iqtvlite",
                color = TvDesignTokens.BrandLiteBlue,
                start = 12.dp,
            )
            SettingsGroupHeader(t("开源许可证", "Open Source License"))
            HelpText(
                text = "GNU General Public License v3.0 (GPL-3.0)",
                color = TvDesignTokens.TextPrimary,
                start = 12.dp,
            )
            HelpText(
                text = t(
                    "IQTV Lite 为轻量级 Android TV 开源直播播放器，源码与二进制分发遵循 GPL-3.0 开源协议。",
                    "IQTV Lite is an open-source lightweight Android TV live player distributed under GPL-3.0.",
                ),
                start = 12.dp,
            )
            Spacer(modifier = Modifier.height(10.dp))
            SettingsItem(
                text = t("返回上一级", "Back"),
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_0"),
                tag = "picker_opt_0",
                onClick = onClose,
            )
        }
    }
}

/** 全局自定义 HTTP Header 管理页（查看生效条数、扫码编辑或清空）。 */
@Composable
internal fun SettingsGlobalHeadersView(
    lang: AppLang,
    rawHeaders: String,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onOpenManualEdit: () -> Unit,
    onOpenWebConfig: () -> Unit,
    onClearAll: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val parsed = remember(rawHeaders) { PlaylistSources.parseCustomHeaders(rawHeaders) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("自定义请求头", "Custom Headers"), tag = "settings_picker_title", textScale = textScale)
        SettingsChoiceRow(
            title = t("手动输入", "Edit Manually"),
            value = t("每行一条 Key: Value", "One Key: Value per line"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = onOpenManualEdit,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("手机扫码编辑", "Scan QR"),
            value = t("手机浏览器编辑", "Edit via phone browser"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
            onClick = onOpenWebConfig,
        )
        if (parsed.isNotEmpty()) {
            RowGap()
            SettingsItem(
                text = t("清空全部 · ${parsed.size} 条", "Clear all · ${parsed.size}"),
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_2"),
                tag = "picker_opt_2",
                onClick = onClearAll,
            )
            SettingsGroupHeader(t("已配置", "Configured"))
            parsed.forEach { (k, v) ->
                HelpText("$k: $v")
            }
        }
    }
}

@Composable
internal fun SettingsGlobalHeadersManualView(
    lang: AppLang,
    initialHeaders: String,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    var headersText by remember(initialHeaders) { mutableStateOf(initialHeaders) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("手动输入全局 Header", "Edit Global Headers"), tag = "settings_picker_title", textScale = textScale)
        SettingsTextInputField(
            value = headersText,
            onValueChange = { headersText = it },
            label = t("每行一条（Key: Value 或 Key=Value）", "One per line (Key: Value or Key=Value)"),
            placeholder = "Referer: https://example.com/\nOrigin: https://example.com",
            singleLine = false,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
        )
        HelpText(t("按 OK 呼出键盘输入；留空并保存即清空所有自定义 Header。", "Press OK to type; save empty text to clear all custom headers."), start = 4.dp)
        Spacer(modifier = Modifier.height(10.dp))
        SettingsItem(
            text = t("保存 Header", "Save Headers"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
            onClick = { onSave(headersText) },
        )
        RowGap()
        SettingsItem(
            text = t("返回", "Back"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_2"),
            tag = "picker_opt_2",
            onClick = onCancel,
        )
    }
}

/** 单个功能的短按/长按指定面板（点击即可监听按键或清除）。 */
@Composable
internal fun SettingsRemoteActionPickerView(
    lang: AppLang,
    action: RemoteAction,
    binding: KeyBinding?,
    captureRequest: Pair<RemoteAction, Boolean>?,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onStartCapture: (Boolean) -> Unit,
    onClearBinding: (Boolean) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val capturingShort = captureRequest?.let { it.first == action && !it.second } == true
    val capturingLong = captureRequest?.let { it.first == action && it.second } == true
    val shortSummary = if (capturingShort) t("请按下遥控器任意键（按 Back 取消）…", "Press any remote key (Back to cancel)…") else RemoteBindings.bindingSummary(binding, false, lang)
    val longSummary = if (capturingLong) t("请按下遥控器任意键（按 Back 取消）…", "Press any remote key (Back to cancel)…") else RemoteBindings.bindingSummary(binding, true, lang)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = action.localizedLabel(lang), tag = "settings_picker_title", textScale = textScale)

        SettingsChoiceRow(
            title = t("指定短按按键", "Assign short press"),
            value = shortSummary,
            valueColor = if (capturingShort) TvDesignTokens.BrandLiteBlue else null,
            showChevron = false,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = { onStartCapture(false) },
        )
        RowGap()
        SettingsChoiceRow(
            title = t("指定长按按键", "Assign long press"),
            value = longSummary,
            valueColor = if (capturingLong) TvDesignTokens.BrandLiteBlue else null,
            showChevron = false,
            textScale = textScale,
            focusRequester = requesterOf("settings_remote_bind_long_${action.name}"),
            tag = "settings_remote_bind_long_${action.name}",
            onClick = { onStartCapture(true) },
        )
        RowGap()
        SettingsItem(
            text = t("清除短按绑定", "Clear short press"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_clear_short"),
            tag = "picker_opt_clear_short",
            onClick = { onClearBinding(false) },
        )
        RowGap()
        SettingsItem(
            text = t("清除长按绑定", "Clear long press"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_clear_long"),
            tag = "picker_opt_clear_long",
            onClick = { onClearBinding(true) },
        )
        if (capturingShort || capturingLong) {
            HelpText(
                text = t("正在等待按键输入，直接按下目标遥控器按键即可绑定；按返回键取消。", "Listening for key press… Press target remote key or Back to cancel."),
                color = TvDesignTokens.BrandLiteBlue,
            )
        }
    }
}

@Composable
internal fun SettingsStreamDiagView(
    lang: AppLang,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    var tick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000L)
            tick++
        }
    }
    val rows = remember(lang, tick) { PlaybackDiagCenter.uiRows(context, lang) }
    val events = remember(tick) { PlaybackDiagCenter.recentEvents().takeLast(6).reversed() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("实时码流诊断", "Stream Diagnostics"), tag = "settings_picker_title", textScale = textScale)
        rows.forEach { (k, v) ->
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
                Text(
                    text = k,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = (11f * textScale).sp),
                    color = TvDesignTokens.TextMuted,
                )
                Text(
                    text = v,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = (13.5f * textScale).sp),
                    color = TvDesignTokens.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (events.isNotEmpty()) {
            SettingsGroupHeader(t("最近事件", "Recent Events"))
            events.forEach { ev ->
                HelpText("[${ev.tag}] ${ev.message}", start = 4.dp)
            }
        }
        HelpText(t("也可在手机浏览器打开局域网控制台导出完整诊断日志。", "Full diagnostic logs can also be exported from the LAN WebUI."), start = 4.dp)
        RowGap()
        SettingsItem(
            text = t("返回", "Back"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = onClose,
        )
    }
}
