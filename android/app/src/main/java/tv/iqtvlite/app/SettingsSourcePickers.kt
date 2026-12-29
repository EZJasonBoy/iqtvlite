package tv.iqtvlite.app

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 多播放源管理列表（查看当前源、隐藏/展示状态、点进配置或扫码新增）。 */
@Composable
internal fun SettingsSourcesManageView(
    lang: AppLang,
    sources: List<PlaylistSource>,
    activeSourceId: String?,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onOpenDetail: (PlaylistSource) -> Unit,
    onOpenManualAdd: () -> Unit,
    onOpenWebConfig: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("管理播放源", "Manage Playlists"), tag = "settings_picker_title", textScale = textScale)
        sources.forEachIndexed { index, src ->
            val isActive = src.id == activeSourceId
            val statusText = when {
                isActive && src.enabled -> t("● 当前使用", "● Active")
                isActive -> t("● 当前使用 · 已隐藏", "● Active · Hidden")
                src.enabled -> t("显示中", "Visible")
                else -> t("已隐藏", "Hidden")
            }
            SettingsChoiceRow(
                title = src.name,
                value = statusText,
                valueColor = if (isActive) TvDesignTokens.BrandLiteBlue else null,
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_$index"),
                tag = "picker_opt_$index",
                onClick = { onOpenDetail(src) },
            )
            RowGap()
        }
        SettingsGroupHeader(t("添加播放源", "Add Playlist"))
        SettingsChoiceRow(
            title = t("手动添加", "Add Manually"),
            value = t("输入播放源链接", "Enter playlist URL"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_${sources.size}"),
            tag = "picker_opt_${sources.size}",
            onClick = onOpenManualAdd,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("手机扫码添加", "Scan QR"),
            value = t("手机浏览器导入与管理", "Import via phone browser"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_${sources.size + 1}"),
            tag = "picker_opt_${sources.size + 1}",
            onClick = onOpenWebConfig,
        )
    }
}

/** 遥控器友好的设置输入框：聚焦高亮，按 OK 打开系统输入法，失焦退出编辑态。 */
@Composable
internal fun SettingsTextInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    singleLine: Boolean,
    textScale: Float,
    focusRequester: FocusRequester,
    tag: String,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }

    TextField(
        value = value,
        onValueChange = onValueChange,
        label = {
            Text(
                label,
                fontSize = (12f * textScale).sp,
                color = if (focused) TvDesignTokens.BrandLiteBlue else TvDesignTokens.TextSecondary,
            )
        },
        placeholder = { Text(placeholder, fontSize = (12f * textScale).sp, color = TvDesignTokens.TextSecondary) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        maxLines = if (singleLine) 1 else 6,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) editing = false
            }
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp &&
                    (event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter)
                ) {
                    if (!editing) {
                        editing = true
                        keyboardController?.show()
                    }
                    true
                } else {
                    false
                }
            },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = BrandFocus.FocusBgColor,
            unfocusedContainerColor = Color(0xFF1A2230),
            focusedTextColor = Color.White,
            unfocusedTextColor = TvDesignTokens.TextPrimary,
            focusedLabelColor = TvDesignTokens.BrandLiteBlue,
            unfocusedLabelColor = TvDesignTokens.TextMuted,
            cursorColor = TvDesignTokens.BrandLiteBlue,
            focusedIndicatorColor = TvDesignTokens.BrandLiteBlue,
            unfocusedIndicatorColor = Color(0x26FFFFFF),
        ),
        readOnly = !editing,
    )
}

/** 遥控器手动新增 / 编辑播放源视图（无需依赖手机网页）。 */
@Composable
internal fun SettingsSourceManualEditorView(
    lang: AppLang,
    initialName: String,
    initialUrl: String,
    initialEpgUrl: String,
    isEditing: Boolean,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onSave: (name: String, url: String, epgUrl: String) -> Unit,
    onCancel: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    var name by remember(initialName) { mutableStateOf(initialName) }
    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    var epgUrl by remember(initialEpgUrl) { mutableStateOf(initialEpgUrl) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(
            title = if (isEditing) t("手动编辑播放源", "Edit Source Manually") else t("手动添加播放源", "Add Source Manually"),
            tag = "settings_picker_title",
            textScale = textScale,
        )
        SettingsTextInputField(
            value = name,
            onValueChange = { name = it },
            label = t("名称（可选，留空自动识别）", "Name (optional)"),
            placeholder = t("例如：家庭宽带", "e.g. Home IPTV"),
            singleLine = true,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsTextInputField(
            value = url,
            onValueChange = {
                url = it
                if (errorMsg != null) errorMsg = null
            },
            label = t("播放源地址（M3U / TXT）", "Playlist URL (M3U / TXT)"),
            placeholder = "http://.../playlist.m3u",
            singleLine = true,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsTextInputField(
            value = epgUrl,
            onValueChange = { epgUrl = it },
            label = t("节目单地址（可选）", "EPG URL (optional)"),
            placeholder = "http://.../epg.xml.gz",
            singleLine = true,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_2"),
            tag = "picker_opt_2",
        )
        if (errorMsg != null) {
            Spacer(modifier = Modifier.height(6.dp))
            HelpText(errorMsg!!, color = Color(0xFFFCA5A5), start = 4.dp)
        } else {
            HelpText(t("在输入框按 OK 键呼出键盘，完成后选择下方保存即可立即加载。", "Press OK on a field to open the keyboard, then select Save below."), start = 4.dp)
        }
        Spacer(modifier = Modifier.height(10.dp))
        SettingsItem(
            text = if (isEditing) t("保存修改并播放", "Save & Play") else t("保存并切换播放", "Save & Play"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_3"),
            tag = "picker_opt_3",
            onClick = {
                val trimmedUrl = url.trim()
                if (trimmedUrl.isBlank()) {
                    errorMsg = t("请输入有效的播放源地址", "Please enter a valid playlist URL")
                } else {
                    onSave(name.trim(), trimmedUrl, epgUrl.trim())
                }
            },
        )
        RowGap()
        SettingsItem(
            text = t("取消", "Cancel"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_4"),
            tag = "picker_opt_4",
            onClick = onCancel,
        )
    }
}

/** 单个播放源详情操作页（设为当前源 / 选台列表展示或隐藏 / 单源立即更新 / 手动或扫码编辑 / 删除）。 */
@Composable
internal fun SettingsSourceDetailView(
    lang: AppLang,
    source: PlaylistSource,
    isActive: Boolean,
    canDelete: Boolean,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onSwitchActive: () -> Unit,
    onToggleEnabled: () -> Unit,
    onRefreshSource: () -> Unit,
    onOpenManualEdit: () -> Unit,
    onOpenWebConfig: () -> Unit,
    onDelete: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val isLocalSource = PlaylistSources.isLocalSourceUrl(source.url)
    var optIdx = 0
    fun nextTag(): String = "picker_opt_${optIdx++}"
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = source.name, tag = "settings_picker_title", textScale = textScale)
        val switchTag = nextTag()
        SettingsRadioRow(
            title = if (isActive) t("当前使用中", "Active") else t("设为当前播放源", "Set as Active"),
            description = source.url,
            selected = isActive,
            textScale = textScale,
            focusRequester = requesterOf(switchTag),
            tag = switchTag,
            onClick = onSwitchActive,
        )
        RowGap()
        val visTag = nextTag()
        SettingsChoiceRow(
            title = t("在频道列表显示", "Show in Channel List"),
            value = if (source.enabled) t("显示", "Visible") else t("隐藏", "Hidden"),
            valueColor = if (source.enabled) TvDesignTokens.BrandLiteBlue else null,
            showChevron = false,
            textScale = textScale,
            focusRequester = requesterOf(visTag),
            tag = visTag,
            onClick = onToggleEnabled,
        )
        if (!isLocalSource) {
            RowGap()
            val refreshTag = nextTag()
            SettingsItem(
                text = t("立即更新", "Update Now"),
                textScale = textScale,
                focusRequester = requesterOf(refreshTag),
                tag = refreshTag,
                onClick = onRefreshSource,
            )
        }
        RowGap()
        val editTag = nextTag()
        SettingsItem(
            text = t("编辑", "Edit"),
            textScale = textScale,
            focusRequester = requesterOf(editTag),
            tag = editTag,
            onClick = onOpenManualEdit,
        )
        RowGap()
        val webTag = nextTag()
        SettingsItem(
            text = t("手机扫码编辑", "Edit via QR"),
            textScale = textScale,
            focusRequester = requesterOf(webTag),
            tag = webTag,
            onClick = onOpenWebConfig,
        )
        if (canDelete) {
            RowGap()
            val delTag = nextTag()
            SettingsItem(
                text = t("删除", "Delete"),
                textScale = textScale,
                focusRequester = requesterOf(delTag),
                tag = delTag,
                onClick = onDelete,
            )
        }
        if (isLocalSource) {
            HelpText(t("本地上传文件不支持在线更新，请通过扫码网页重新上传覆盖。", "Local uploaded files cannot be refreshed online."))
        }
        if (source.epgUrl.isNotBlank()) {
            HelpText("EPG: ${source.epgUrl}")
        }
    }
}

/** 扫码 WebUI 访问向导页（后台局域网服务随应用常驻运行，退出此页不中断手机遥控与电脑调试）。 */
@Composable
internal fun SettingsWebQrView(
    lang: AppLang,
    webuiBackgroundEnabled: Boolean,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onToggleWebUiBackground: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val context = LocalContext.current
    val appContext = context.applicationContext
    val lanState by LanWebServerManager.state.collectAsState()
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(webuiBackgroundEnabled) {
        if (webuiBackgroundEnabled) {
            LanWebServerManager.ensureRunningIfEnabled(appContext)
        }
    }

    val lanUrl = (lanState as? LanWebServerManager.ServerState.Running)?.info?.url
    val lanError = (lanState as? LanWebServerManager.ServerState.Error)?.message

    LaunchedEffect(lanUrl) {
        val url = lanUrl
        qrBitmap = if (url.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching { QrCode.toBitmap(url, 520) }.getOrNull()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SettingsTopTitle(title = t("手机扫码配置", "Phone QR Setup"), tag = "settings_picker_title", textScale = textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val bmp = qrBitmap
            if (webuiBackgroundEnabled && bmp != null) {
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp, bottom = 12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White)
                        .padding(10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = t("局域网配置二维码", "LAN WebUI QR Code"),
                        modifier = Modifier.size(192.dp),
                    )
                }
            } else if (!webuiBackgroundEnabled) {
                HelpText(t("后台网页服务已关闭", "Background web service is off"), start = 4.dp)
            } else if (lanError != null) {
                HelpText(lanError, color = Color(0xFFFCA5A5), start = 4.dp)
            } else {
                HelpText(t("正在启动…", "Starting…"), start = 4.dp)
            }

            if (webuiBackgroundEnabled && !lanUrl.isNullOrBlank()) {
                Text(
                    text = lanUrl,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = (13.5f * textScale).sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = TvDesignTokens.BrandLiteBlue,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }

            HelpText(
                text = t(
                    "手机扫码管理播放源、遥控与备份",
                    "Scan to manage playlists, remote & backup",
                ),
                start = 4.dp,
            )
            Spacer(modifier = Modifier.height(10.dp))
            SettingsChoiceRow(
                title = t("后台网页服务", "Background Web Service"),
                value = if (webuiBackgroundEnabled) t("开启", "On") else t("关闭", "Off"),
                valueColor = if (webuiBackgroundEnabled) TvDesignTokens.BrandLiteBlue else null,
                showChevron = false,
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_0"),
                tag = "picker_opt_0",
                onClick = { onToggleWebUiBackground(!webuiBackgroundEnabled) },
            )
            RowGap()
            SettingsItem(
                text = t("返回", "Back"),
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_1"),
                tag = "picker_opt_1",
                onClick = onClose,
            )
        }
    }
}
