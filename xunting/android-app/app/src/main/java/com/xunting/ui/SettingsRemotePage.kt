package com.xunting.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.AppBrandConfig
import com.xunting.data.prefs.AppSettings
import com.xunting.remote.ConnectionNodeLabels
import com.xunting.remote.LocalWebState
import com.xunting.remote.MqttBridgeState
import com.xunting.remote.MqttConnPhase
import com.xunting.remote.MqttNodePool
import com.xunting.remote.QrCodeGenerator
import com.xunting.ui.theme.LocalHearthColors
import org.json.JSONObject

/**
 * 系统设置 → 远程控制（L2，1:1 复刻 hearth-app-flagship.html）：
 * - 1 张主卡 4 行：公网远程控制 / 节点状态与重连 / 展示配对二维码（底部弹层 PairingQrSheet）/ 局域网直连（8080，含单枚复制局域网地址图标 + 开关）；
 * - 1 句柔绿 .info.calm；
 * - 底部「进阶」→「高级设置」（L3）。
 */
@Composable
internal fun RemoteSection(
    settings: AppSettings,
    mqttState: MqttBridgeState,
    localWebState: LocalWebState,
    onOpenAdvanced: () -> Unit,
    viewModel: MainViewModel
) {
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    var showQrSheet by remember { mutableStateOf(false) }

    val pairingUrl = remember(
        settings.mqttMode,
        settings.remoteAesKey,
        settings.publicWebBaseUrl,
        settings.mqttWssUrl,
        settings.mqttUsername,
        settings.mqttPassword,
        settings.deviceId,
        settings.pin,
        localWebState.url
    ) { viewModel.buildPairingUrl() }

    val nodeLabel = ConnectionNodeLabels.forAppState(
        mqttMode = settings.mqttMode,
        activeNodeId = mqttState.activeNodeId,
        remoteEnabled = settings.remoteEnabled
    )
    val dotColor = when (mqttState.phase) {
        MqttConnPhase.CONNECTED -> colors.primary
        MqttConnPhase.CONNECTING, MqttConnPhase.RECONNECTING -> colors.tertiary
        MqttConnPhase.AUTH_FAILED, MqttConnPhase.ERROR -> colors.error
        else -> LocalHearthColors.current.offline
    }

    SettingsGroupCard {
        // 1. 公网远程控制
        SettingsSwitchRow(
            title = "公网远程控制",
            desc = "端到端加密，外出也能遥控与看账本",
            checked = settings.remoteEnabled,
            onCheckedChange = { viewModel.setRemoteEnabled(it) }
        )
        SettingsDivider(start = 15.dp)

        // 2. 远程连接状态 + 重连
        SettingsActionRow(
            title = if (settings.mqttMode == "private") "自建私有 EMQX" else nodeLabel,
            desc = mqttState.message.ifBlank { "远程连接已就绪" },
            leadingDotColor = dotColor
        ) {
            HearthPillButton(
                text = "重连",
                onClick = { viewModel.reconnectMqtt() },
                variant = HearthButtonVariant.Secondary,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
        SettingsDivider(start = 15.dp)

        // 3. 展示配对二维码（点击弹出底部弹层 PairingQrSheet，避免顶开下方列表）
        SettingsListRow(
            title = "展示配对二维码",
            desc = "供家人手机或 Web 遥控端扫码绑定",
            value = "查看",
            onClick = {
                if (pairingUrl != null) {
                    showQrSheet = true
                } else if (settings.mqttMode == "private") {
                    viewModel.showToast("请先在「高级设置」填写 WSS 地址")
                } else {
                    viewModel.showToast("正在初始化配对信息，请稍候")
                }
            }
        )
        SettingsDivider(start = 15.dp)

        // 4. 局域网直连（8080）：合并地址 + 单枚复制图标 + 开关
        val lanUrl = localWebState.url.takeIf { localWebState.running && it.isNotBlank() }
        SettingsActionRow(
            title = "局域网直连（8080）",
            desc = lanUrl ?: "同 Wi-Fi 免外网直连"
        ) {
            if (lanUrl != null) {
                SettingsCopyIconButton(
                    contentDescription = "复制局域网地址",
                    onClick = {
                        clipboard.setText(AnnotatedString(lanUrl))
                        viewModel.showToast("已复制局域网地址")
                    }
                )
            }
            HearthSwitch(
                checked = settings.localWebEnabled,
                onCheckedChange = { viewModel.setLocalWebEnabled(it) }
            )
        }
    }

    SettingsCalmNote(
        text = "居家局域网直连优先；公共免费节点仅供个人家用轻量远控，高可用请切自建私有 EMQX。"
    )

    SettingsGroupLabel("进阶")
    SettingsGroupCard {
        SettingsListRow(
            icon = HearthIcons.Sliders,
            iconTone = SettingsBadgeTone.Neutral,
            title = "高级设置",
            desc = "设备 ID、4 位 PIN、节点池 / 私有 EMQX、重置密钥",
            onClick = onOpenAdvanced
        )
    }

    if (showQrSheet && pairingUrl != null) {
        PairingQrSheet(
            pairingUrl = pairingUrl,
            pin = settings.pin,
            onDismiss = { showQrSheet = false },
            onCopyPairingUrl = {
                clipboard.setText(AnnotatedString(pairingUrl))
                viewModel.showToast("已复制配对链接")
            }
        )
    }
}

/** 独立配对二维码底部弹层（HearthBottomSheet）：居中二维码 + 4 位遥控 PIN 码 + 主色「复制配对链接」 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PairingQrSheet(
    pairingUrl: String,
    pin: String,
    onDismiss: () -> Unit,
    onCopyPairingUrl: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val qrBmp = remember(pairingUrl) { QrCodeGenerator.generateBitmap(pairingUrl, 520) }

    HearthBottomSheet(
        title = "配对二维码",
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = "复制配对链接",
                icon = HearthIcons.Copy,
                onClick = onCopyPairingUrl,
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (qrBmp != null) {
                Box(
                    modifier = Modifier
                        .size(166.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFFFFFDF9))
                        .border(1.dp, extended.lineStrong, RoundedCornerShape(16.dp))
                        .padding(10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = qrBmp.asImageBitmap(),
                        contentDescription = "家人扫码配对二维码",
                        modifier = Modifier.size(146.dp)
                    )
                }
            }
            if (pin.isNotBlank()) {
                Text(
                    text = "4 位遥控 PIN 码",
                    fontSize = 12.sp,
                    color = extended.ink3
                )
                Text(
                    text = pin,
                    fontSize = 32.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 8.sp,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

/**
 * 系统设置 → 远程控制 → 远程高级设置（L3，合并 1 张主卡，严格去重）：
 * 设备 ID（复制）、遥控 PIN 码（点击编辑）、公网遥控页网址（点击编辑+复制）、公网节点模式、重置加密密钥。
 */
@Composable
internal fun RemoteAdvancedSubPage(
    settings: AppSettings,
    mqttState: MqttBridgeState,
    publicWebUrl: String,
    onPublicWebUrlChange: (String) -> Unit,
    tlsUrl: String,
    onTlsUrlChange: (String) -> Unit,
    wssUrl: String,
    onWssUrlChange: (String) -> Unit,
    mqttUser: String,
    onMqttUserChange: (String) -> Unit,
    mqttPass: String,
    onMqttPassChange: (String) -> Unit,
    pinCode: String,
    onPinCodeChange: (String) -> Unit,
    viewModel: MainViewModel,
    onShowInfo: (String, String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var showResetKeyConfirm by rememberSaveable { mutableStateOf(false) }
    var showPrivateEmqxSheet by remember { mutableStateOf(false) }
    var editField by remember { mutableStateOf<String?>(null) }
    val isPool = settings.mqttMode != "private"
    val effectivePublicUrl = settings.publicWebBaseUrl.ifBlank { AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL }
    val emqxSummary = extractEmqxHostSummary(tlsUrl, wssUrl)

    SettingsGroupCard {
        // 1. 设备 ID
        SettingsActionRow(
            title = "设备 ID",
            desc = settings.deviceId.ifBlank { "生成中" }
        ) {
            if (settings.deviceId.isNotBlank()) {
                SettingsCopyIconButton(
                    contentDescription = "复制设备 ID",
                    onClick = {
                        clipboard.setText(AnnotatedString(settings.deviceId))
                        viewModel.showToast("已复制设备 ID")
                    }
                )
            }
        }
        SettingsDivider(start = 15.dp)

        // 2. 遥控 PIN 码
        SettingsListRow(
            title = "遥控 PIN 码（4 位数字）",
            desc = "配对与切回外出校验",
            value = pinCode.ifBlank { "未设置" },
            onClick = { editField = "pin" }
        )
        SettingsDivider(start = 15.dp)

        // 3. 公网遥控页网址（点行编辑，右侧复制网址图标）
        SettingsActionRow(
            title = "公网遥控页网址",
            desc = effectivePublicUrl,
            onClick = { editField = "publicUrl" }
        ) {
            SettingsCopyIconButton(
                contentDescription = "复制公网网址",
                onClick = {
                    clipboard.setText(AnnotatedString(effectivePublicUrl))
                    viewModel.showToast("已复制公网网址")
                }
            )
        }
        SettingsDivider(start = 15.dp)

        // 4. 公网节点模式
        RemoteMqttModeBlock(
            settings = settings,
            mqttState = mqttState,
            isPool = isPool,
            onSelectMode = { viewModel.setMqttMode(it) },
            onSwitchNextNode = { viewModel.switchNextPublicMqttNode() },
            onShowInfo = onShowInfo
        )
        if (!isPool) {
            SettingsDivider(start = 15.dp)
            SettingsListRow(
                title = "私有 EMQX 配置",
                desc = emqxSummary ?: "未配置，点击填写",
                value = "配置",
                onClick = { showPrivateEmqxSheet = true }
            )
        }
        SettingsDivider(start = 15.dp)

        // 5. 重置加密密钥
        SettingsListRow(
            title = "重置加密密钥",
            desc = "重置后所有已绑定手机需重新扫码",
            isDestructive = true,
            onClick = { showResetKeyConfirm = true }
        )
    }

    if (showResetKeyConfirm) {
        HearthConfirmDialog(
            title = "重置 AES-256 加密密钥？",
            message = "重置后所有已绑定手机与 Web 端需重新扫码配对。",
            confirmLabel = "确认重置",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = {
                showResetKeyConfirm = false
                viewModel.regenerateRemoteAesKey()
            },
            onDismiss = { showResetKeyConfirm = false }
        )
    }

    if (showPrivateEmqxSheet) {
        PrivateEmqxConfigSheet(
            initialTlsUrl = tlsUrl,
            initialWssUrl = wssUrl,
            initialUser = mqttUser,
            initialPass = mqttPass,
            onDismiss = { showPrivateEmqxSheet = false },
            onSave = { nextTls, nextWss, nextUser, nextPass ->
                showPrivateEmqxSheet = false
                onTlsUrlChange(nextTls)
                onWssUrlChange(nextWss)
                onMqttUserChange(nextUser)
                onMqttPassChange(nextPass)
                viewModel.saveEmqxManual(nextTls, nextWss, nextUser, nextPass, pinCode)
            }
        )
    }

    RemoteFieldEditDialogs(
        editField = editField,
        pinCode = pinCode,
        publicWebUrl = publicWebUrl,
        onDismiss = { editField = null },
        onSavePin = { value ->
            editField = null
            onPinCodeChange(value)
            viewModel.setPinCode(value)
        },
        onSavePublicUrl = { value ->
            editField = null
            onPublicWebUrlChange(value)
            viewModel.setPublicWebBaseUrl(value)
        }
    )
}

@Composable
private fun RemoteMqttModeBlock(
    settings: AppSettings,
    mqttState: MqttBridgeState,
    isPool: Boolean,
    onSelectMode: (String) -> Unit,
    onSwitchNextNode: () -> Unit,
    onShowInfo: (String, String) -> Unit
) {
    val extended = LocalHearthColors.current
    val activeNode = ConnectionNodeLabels.forAppState(
        mqttMode = settings.mqttMode,
        activeNodeId = mqttState.activeNodeId,
        remoteEnabled = settings.remoteEnabled
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 15.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "公网节点模式",
                modifier = Modifier.weight(1f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            InfoHelpButton(
                onClick = {
                    onShowInfo(
                        "私有 EMQX 格式",
                        "App 填 ssl://域名:8883，网页端填 wss://域名:8084/mqtt，强制启用 AES-256 加密。"
                    )
                }
            )
        }
        HearthSegmentedControl(
            options = listOf("公共节点池", "私有 EMQX"),
            selectedIndex = if (isPool) 0 else 1,
            onSelect = { idx -> onSelectMode(if (idx == 0) "pool" else "private") },
            height = 36.dp,
            fontSize = 13f
        )
        if (isPool) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "当前：$activeNode（${MqttNodePool.DEFAULT_NODES.size} 节点）",
                    modifier = Modifier.weight(1f),
                    fontSize = 12.5.sp,
                    color = extended.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                HearthPillButton(
                    text = "切节点",
                    onClick = onSwitchNextNode,
                    variant = HearthButtonVariant.Secondary,
                    enabled = settings.remoteEnabled,
                    height = 32.dp,
                    fontSize = 12f,
                    horizontalPadding = 11.dp
                )
            }
        }
    }
}

private fun extractEmqxHostSummary(tlsUrl: String, wssUrl: String): String? {
    val raw = tlsUrl.trim().ifBlank { wssUrl.trim() }
    if (raw.isBlank()) return null
    val withoutScheme = raw.substringAfter("://", raw)
    val host = withoutScheme.substringBefore("/").substringBefore(":").trim()
    if (host.isBlank()) return "已配置"
    val clipped = if (host.length > 26) "${host.take(24)}…" else host
    return "$clipped · 已配置"
}

private data class ParsedEmqxForm(
    val tlsUrl: String,
    val wssUrl: String,
    val username: String,
    val password: String
)

private fun parseEmqxJsonToForm(rawJson: String): Result<ParsedEmqxForm> = runCatching {
    val obj = JSONObject(rawJson.trim())
    val tls = obj.optString("brokerTlsUrl").ifBlank { obj.optString("tlsUrl") }.trim()
    val wss = obj.optString("brokerWssUrl").ifBlank { obj.optString("wssUrl") }.trim()
    if (tls.isBlank() && wss.isBlank()) {
        throw IllegalArgumentException("JSON 中缺少 brokerTlsUrl 或 brokerWssUrl")
    }
    val user = obj.optString("username").ifBlank { obj.optString("mqttUsername") }.trim()
    val pass = obj.optString("password").ifBlank { obj.optString("mqttPassword") }
    ParsedEmqxForm(tlsUrl = tls, wssUrl = wss, username = user, password = pass)
}

/** 统一私有 EMQX 配置底部弹层（顶栏「粘贴 JSON」回填表单，不盲存；底部单一主按钮保存） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrivateEmqxConfigSheet(
    initialTlsUrl: String,
    initialWssUrl: String,
    initialUser: String,
    initialPass: String,
    onDismiss: () -> Unit,
    onSave: (tlsUrl: String, wssUrl: String, user: String, pass: String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    var tlsDraft by remember(initialTlsUrl) { mutableStateOf(initialTlsUrl) }
    var wssDraft by remember(initialWssUrl) { mutableStateOf(initialWssUrl) }
    var userDraft by remember(initialUser) { mutableStateOf(initialUser) }
    var passDraft by remember(initialPass) { mutableStateOf(initialPass) }
    var showPass by remember { mutableStateOf(false) }

    var tlsError by remember { mutableStateOf<String?>(null) }
    var wssError by remember { mutableStateOf<String?>(null) }
    var formHint by remember { mutableStateOf<String?>(null) }

    var jsonPanelOpen by remember { mutableStateOf(false) }
    var jsonDraft by remember { mutableStateOf("") }
    var jsonError by remember { mutableStateOf<String?>(null) }

    HearthBottomSheet(
        title = "私有 EMQX 配置",
        onDismissRequest = onDismiss,
        trailingAction = {
            HearthCompactPill(
                height = 30.dp,
                shape = CircleShape,
                containerColor = if (jsonPanelOpen) colors.primaryContainer else colors.surfaceVariant,
                horizontalPadding = 10.dp,
                onClick = {
                    jsonPanelOpen = !jsonPanelOpen
                    jsonError = null
                }
            ) {
                Text(
                    text = if (jsonPanelOpen) "收起 JSON" else "粘贴 JSON",
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (jsonPanelOpen) {
                        if (extended.isDark) colors.primary else colors.onPrimaryContainer
                    } else {
                        colors.onSurfaceVariant
                    },
                    maxLines = 1,
                    softWrap = false
                )
            }
        },
        footer = {
            HearthPillButton(
                text = "保存配置",
                onClick = {
                    val cleanTls = tlsDraft.trim()
                    val cleanWss = wssDraft.trim()
                    val tErr = SettingsFormValidators.validateTlsUrl(cleanTls)
                    val wErr = SettingsFormValidators.validateWssUrl(cleanWss)
                    tlsError = tErr
                    wssError = wErr
                    if (tErr != null || wErr != null) return@HearthPillButton
                    if (cleanTls.isBlank() && cleanWss.isBlank()) {
                        tlsError = "TLS 与 WSS 地址至少填写一项"
                        return@HearthPillButton
                    }
                    onSave(cleanTls, cleanWss, userDraft.trim(), passDraft)
                },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (jsonPanelOpen) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.background)
                        .border(1.dp, extended.line, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HearthTextField(
                        value = jsonDraft,
                        onValueChange = {
                            jsonDraft = it
                            jsonError = null
                        },
                        label = "EMQX 配置 JSON",
                        placeholder = "{\"brokerTlsUrl\":\"ssl://...\",\"brokerWssUrl\":\"wss://...\",\"username\":\"...\",\"password\":\"...\"}",
                        supportingText = jsonError,
                        isError = jsonError != null,
                        singleLine = false
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HearthPillButton(
                            text = "从剪贴板填入",
                            onClick = {
                                val clip = clipboard.getText()?.text.orEmpty()
                                if (clip.isBlank()) {
                                    jsonError = "剪贴板为空"
                                } else {
                                    jsonDraft = clip
                                    jsonError = null
                                }
                            },
                            variant = HearthButtonVariant.Secondary,
                            height = 36.dp,
                            fontSize = 12.5f,
                            modifier = Modifier.weight(1f)
                        )
                        HearthPillButton(
                            text = "解析并回填表单",
                            onClick = {
                                parseEmqxJsonToForm(jsonDraft)
                                    .onSuccess { parsed ->
                                        tlsDraft = parsed.tlsUrl
                                        wssDraft = parsed.wssUrl
                                        userDraft = parsed.username
                                        passDraft = parsed.password
                                        tlsError = null
                                        wssError = null
                                        jsonError = null
                                        jsonPanelOpen = false
                                        formHint = "已解析回填，请核对后保存"
                                    }
                                    .onFailure { err ->
                                        jsonError = "解析失败：${err.message ?: "JSON 格式有误"}"
                                    }
                            },
                            variant = HearthButtonVariant.Primary,
                            height = 36.dp,
                            fontSize = 12.5f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (!formHint.isNullOrBlank()) {
                SettingsCalmNote(text = formHint!!)
            }

            HearthTextField(
                value = tlsDraft,
                onValueChange = {
                    tlsDraft = it
                    tlsError = null
                },
                label = "EMQX TLS 地址",
                placeholder = "ssl://xxx.emqxsl.com:8883",
                supportingText = tlsError,
                isError = tlsError != null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
            HearthTextField(
                value = wssDraft,
                onValueChange = {
                    wssDraft = it
                    wssError = null
                },
                label = "EMQX WSS 地址",
                placeholder = "wss://xxx.emqxsl.com:8084/mqtt",
                supportingText = wssError,
                isError = wssError != null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
            HearthTextField(
                value = userDraft,
                onValueChange = { userDraft = it },
                label = "MQTT 用户名",
                placeholder = "请输入用户名",
                singleLine = true
            )
            EmqxPasswordField(
                value = passDraft,
                onValueChange = { passDraft = it },
                visible = showPass,
                onToggleVisible = { showPass = !showPass }
            )
        }
    }
}

@Composable
private fun EmqxPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    visible: Boolean,
    onToggleVisible: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = "MQTT 密码",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = extended.ink3
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceVariant)
                .border(
                    width = if (focused) 1.5.dp else 1.dp,
                    color = if (focused) colors.primary else extended.line,
                    shape = RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        text = "请输入密码",
                        fontSize = 15.sp,
                        color = extended.ink3
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 15.sp,
                        color = colors.onSurface
                    ),
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    cursorBrush = SolidColor(colors.primary)
                )
            }
            Text(
                text = if (visible) "隐藏" else "显示",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleVisible)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun RemoteFieldEditDialogs(
    editField: String?,
    pinCode: String,
    publicWebUrl: String,
    onDismiss: () -> Unit,
    onSavePin: (String) -> Unit,
    onSavePublicUrl: (String) -> Unit
) {
    when (editField) {
        "pin" -> SettingsEditDialog(
            title = "遥控 PIN 码",
            initialValue = pinCode,
            placeholder = "例如 2468",
            hint = "4 位数字，用于配对与切回外出校验",
            keyboardType = KeyboardType.NumberPassword,
            maxLength = 4,
            validate = SettingsFormValidators::validatePin,
            onDismiss = onDismiss,
            onSave = { onSavePin(it.trim()) }
        )
        "publicUrl" -> SettingsEditDialog(
            title = "公网遥控页网址",
            initialValue = publicWebUrl,
            placeholder = AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL,
            hint = "留空使用默认地址",
            keyboardType = KeyboardType.Uri,
            validate = SettingsFormValidators::validatePublicWebUrl,
            onDismiss = onDismiss,
            onSave = { onSavePublicUrl(it.trim()) }
        )
    }
}
