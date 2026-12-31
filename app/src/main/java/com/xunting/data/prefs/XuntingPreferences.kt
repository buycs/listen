package com.xunting.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.xunting.AppBrandConfig
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.diagnostics.DiagnosticsSanitizer
import com.xunting.media.AudioBoostLevel
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.xunting.remote.MqttNodePool
import com.xunting.remote.PairingLinkCodec
import com.xunting.remote.PrivateBrokerCompact
import java.security.MessageDigest
import java.util.UUID

private val Context.xuntingDataStore: DataStore<Preferences> by preferencesDataStore(name = "xunting_prefs")

/**
 * 全局应用配置模型
 */
data class AppSettings(
    val deviceId: String = "",
    val pin: String = "",
    val rootDirPath: String = "/sdcard/Xunting",
    val headsetMaxVolPercent: Int = 45,
    val speakerDefaultVolPercent: Int = 50,
    /** 排课播放的耳机音量（不超过耳机安全上限） */
    val scheduleHeadsetVolPercent: Int = 60,
    val loudnessNormEnabled: Boolean = true,
    val btSpeakerKeepAliveEnabled: Boolean = false,
    val softStopMaxOvertimeMin: Int = 10,
    val globalPausedUntilEpochSec: Long = 0L,
    val localWebEnabled: Boolean = false,
    val hideLocalWebOnHome: Boolean = false,
    // M2 预留：EMQX 连接参数（支持手动填写与剪贴板 JSON 一键导入）
    val mqttTlsUrl: String = "",
    val mqttWssUrl: String = "",
    val mqttUsername: String = "",
    val mqttPassword: String = "",
    // 阶段 2：远程控制总开关、双模式（pool=公共节点池 | private=私有 EMQX）、AES-256-GCM 密钥与公网遥控页网址
    val remoteEnabled: Boolean = true,
    val mqttMode: String = "pool",
    val remoteAesKey: String = "",
    val publicWebBaseUrl: String = XuntingPreferences.DEFAULT_PUBLIC_WEB_BASE_URL,
    // 阶段 3：本机 OpenList 自动初始化管理员密码（仅存本机 DataStore）
    val openListAdminPassword: String = "",
    // 阶段 4：落盘网盘缓存上限（MB，默认 5120 = 5GB，0 表示不限）
    val cacheLimitMb: Int = 5120,
    // 排课模式展示名与自定义模式名称
    val customModeName: String = XuntingPreferences.DEFAULT_CUSTOM_MODE_NAME,
    // 账本每日目标熏听分钟数（App 端唯一数据源，合法范围 5..600，默认 60 分钟）
    val dailyTargetMinutes: Int = XuntingPreferences.DEFAULT_DAILY_TARGET_MINUTES,
    // 全屏锁屏播控页开关（默认开启：仅播放中或临时暂停倒计时中生效，待机不打扰）
    val lockScreenPlayerEnabled: Boolean = true,
    // 蓝牙音箱断开/连接差异化播控开关（均默认关闭）与按 MAC 手动分类覆盖
    val btSpeakerContinueOnDisconnect: Boolean = true,
    val btSpeakerAutoResumeOnConnect: Boolean = false,
    val btDeviceCategoryOverrides: Map<String, String> = emptyMap(),
    val btKnownDevices: List<com.xunting.media.TrackedBluetoothDevice> = emptyList(),
    // 居家蓝牙音箱无缝续播（仅本地 DataStore，不入备份）
    val homeBtAutoConnectEnabled: Boolean = false,
    val homeBtSpeakerMac: String = "",
    val homeBtSpeakerName: String = "",
    // 居家网络指纹（四个字段任一有效非空即视为已配置居家网络，默认空字符串）
    val homeWifiSsid: String = "",
    val homeWifiBssid: String = "",
    val homeGatewayIp: String = "",
    val homeSubnetPrefix: String = "",
    // 多孩角色配置（默认空列表；仅当角色数 >= 2 时启用多角色 UI 与分角色统计）
    val childRoles: List<ChildRole> = emptyList(),
    // 本机外放「户外扩音」档位记忆（默认关闭；外设接入时仅运行时旁路，不改写此值）
    val speakerBoostLevel: AudioBoostLevel = AudioBoostLevel.OFF,
    // 全局播放淡入淡出（纯本地偏好，默认开启，不进入外置备份字段）
    val audioFadeEnabled: Boolean = true
) {
    val isMultiRoleEnabled: Boolean
        get() = ChildRolePolicy.isMultiRoleEnabled(childRoles)

    /** 居家网络是否已配置：四个字段任一有效非空即为 true */
    val isHomeNetworkConfigured: Boolean
        get() = com.xunting.remote.DeviceEnvironmentPolicy.isHomeNetworkConfigured(
            ssid = homeWifiSsid,
            bssid = homeWifiBssid,
            gatewayIp = homeGatewayIp,
            subnetPrefix = homeSubnetPrefix
        )

    fun isGloballyPaused(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        return globalPausedUntilEpochSec == Long.MAX_VALUE || globalPausedUntilEpochSec > nowEpochSec
    }
}

/**
 * 支持从剪贴板粘贴 JSON 一键导入本机 EMQX 参数
 */
@Serializable
data class EmqxImportConfig(
    val brokerTlsUrl: String = "",
    val brokerWssUrl: String = "",
    val username: String = "",
    val password: String = "",
    val deviceId: String? = null,
    val pin: String? = null
)

class XuntingPreferences private constructor(
    private val context: Context?,
    private val injectedDataStore: DataStore<Preferences>?
) {
    constructor(context: Context) : this(context, null)
    internal constructor(dataStore: DataStore<Preferences>) : this(null, dataStore)
    private val dataStore: DataStore<Preferences>
        get() = injectedDataStore ?: requireNotNull(context).xuntingDataStore

    companion object {
        const val DEFAULT_PUBLIC_WEB_BASE_URL = AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL
        const val LEGACY_DEFAULT_PUBLIC_WEB_BASE_URL = AppBrandConfig.LEGACY_DEFAULT_PUBLIC_WEB_BASE_URL
        const val DEFAULT_DAILY_TARGET_MINUTES = 60
        const val MIN_DAILY_TARGET_MINUTES = 5
        const val MAX_DAILY_TARGET_MINUTES = 600
        const val DEFAULT_CUSTOM_MODE_NAME = "自定义"
        const val MAX_CUSTOM_MODE_NAME_LENGTH = 8

        /** 标准化自定义模式名称：去首尾空白、空白回退“自定义”、最多保留 8 个字符 */
        fun normalizeCustomModeName(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isBlank()) return DEFAULT_CUSTOM_MODE_NAME
            return trimmed.take(MAX_CUSTOM_MODE_NAME_LENGTH)
        }

        /** 校验每日目标分钟数是否在合法范围（5..600），非法抛出 IllegalArgumentException */
        fun requireValidDailyTargetMinutes(minutes: Int): Int {
            require(minutes in MIN_DAILY_TARGET_MINUTES..MAX_DAILY_TARGET_MINUTES) {
                "每日目标需在 ${MIN_DAILY_TARGET_MINUTES}～${MAX_DAILY_TARGET_MINUTES} 分钟之间"
            }
            return minutes
        }

        /** 读取时兜底夹紧到合法范围，防止旧数据异常 */
        fun sanitizeDailyTargetMinutes(raw: Int): Int =
            raw.coerceIn(MIN_DAILY_TARGET_MINUTES, MAX_DAILY_TARGET_MINUTES)

        /** 规范化外放扩音档位偏好字符串，非法值兜底回退 OFF */
        fun normalizeSpeakerBoostLevel(raw: String?): AudioBoostLevel =
            AudioBoostLevel.fromStored(raw)

        /**
         * 规范化公网控制页地址（用户手动填写的值）：
         * - 空值/全空白返回空串，表示未自定义，由 [resolveEffectivePublicWebUrl] 回退内置默认地址；
         * - 仅接受 http:// 或 https:// 地址，去掉末尾斜杠后保存。
         */
        fun normalizePublicWebBaseUrl(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return ""
            return trimmed.trimEnd('/')
        }

        /** 是否为历史默认 workers.dev 地址（兼容末尾斜杠与大小写） */
        fun isLegacyDefaultPublicWebUrl(raw: String?): Boolean {
            val clean = normalizePublicWebBaseUrl(raw)
            return clean.isNotBlank() &&
                clean.trimEnd('/').equals(LEGACY_DEFAULT_PUBLIC_WEB_BASE_URL, ignoreCase = true)
        }

        /**
         * 平滑迁移公网远控地址：
         * - 空值/旧默认 workers.dev（兼容末尾有无 /）→ 统一迁移到新默认 https://listen.xtbox.top；
         * - 其他用户自定义自建地址严格原样保留（仅去末尾斜杠）。
         */
        fun migrateLegacyPublicWebBaseUrl(raw: String?): String {
            val clean = normalizePublicWebBaseUrl(raw)
            if (clean.isBlank()) return DEFAULT_PUBLIC_WEB_BASE_URL
            if (isLegacyDefaultPublicWebUrl(clean)) return DEFAULT_PUBLIC_WEB_BASE_URL
            return clean
        }

        /**
         * 解析当前生效的公网控制页地址（App 配对码、/api/info、/api/pairing 与状态推送共用同一口径）：
         * 1. 用户在设置页手动填写的地址优先（支持自建；旧默认自动迁移为新默认）；
         * 2. 未填写时使用内置默认公网地址 [DEFAULT_PUBLIC_WEB_BASE_URL]；
         * 3. 仅当内置默认也为空（开发期未配置）时才回退局域网地址，保证局域网内仍能完成配对。
         * [brandDefault] 仅供单测注入，用于验证三级回退顺序。
         */
        fun resolveEffectivePublicWebUrl(
            configured: String?,
            lanUrl: String? = "",
            brandDefault: String? = DEFAULT_PUBLIC_WEB_BASE_URL
        ): String {
            val configuredClean = normalizePublicWebBaseUrl(configured)
            if (configuredClean.isNotBlank()) {
                return if (isLegacyDefaultPublicWebUrl(configuredClean)) {
                    DEFAULT_PUBLIC_WEB_BASE_URL
                } else {
                    configuredClean
                }
            }
            val brandClean = normalizePublicWebBaseUrl(brandDefault)
            if (brandClean.isNotBlank()) {
                return if (isLegacyDefaultPublicWebUrl(brandClean)) {
                    DEFAULT_PUBLIC_WEB_BASE_URL
                } else {
                    brandClean
                }
            }
            return normalizePublicWebBaseUrl(lanUrl)
        }

        /**
         * 统一模式解析口径：
         * - 已显式存储 pool/private 时严格以已存值为准；
         * - 仅在 mqtt_mode 缺失时，兼容旧版升级：TLS 或 WSS 任一已填即推断 private。
         */
        fun resolveMqttMode(rawMode: String?, tlsUrl: String?, wssUrl: String?): String = when {
            rawMode == MqttNodePool.MODE_POOL || rawMode == MqttNodePool.MODE_PRIVATE -> rawMode
            !tlsUrl.isNullOrBlank() || !wssUrl.isNullOrBlank() -> MqttNodePool.MODE_PRIVATE
            else -> MqttNodePool.MODE_POOL
        }

        /**
         * 私有模式配对有效性的唯一判定：必须由 WSS 地址成功解析出 broker 紧凑信息。
         * 公共池模式不需要私有 broker，返回 null。
         */
        fun validatePrivatePairing(settings: AppSettings): PrivateBrokerCompact? {
            if (settings.mqttMode != MqttNodePool.MODE_PRIVATE) return null
            return PairingLinkCodec.parsePrivateBrokerFromWss(
                settings.mqttWssUrl,
                settings.mqttUsername,
                settings.mqttPassword
            )
        }

        /**
         * 非敏感配置指纹：12 位小写十六进制 SHA-256 摘要，仅用于判断设备配对配置是否变化，
         * 不可反推 AES 密钥/WSS 地址/账号密码。
         */
        fun computePairingRevision(settings: AppSettings): String {
            val material = listOf(
                settings.mqttMode,
                settings.deviceId,
                settings.remoteAesKey,
                settings.mqttWssUrl,
                settings.mqttUsername,
                settings.mqttPassword
            ).joinToString("|")
            val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
            val firstSix = digest.take(6)
            return firstSix.joinToString("") { byte ->
                (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
            }
        }
    }

    private object Keys {
        val DEVICE_ID = stringPreferencesKey("device_id")
        val PIN = stringPreferencesKey("pin")
        val ROOT_DIR = stringPreferencesKey("root_dir")
        val HEADSET_MAX_VOL = intPreferencesKey("headset_max_vol")
        val SPEAKER_DEFAULT_VOL = intPreferencesKey("speaker_default_vol")
        val SCHEDULE_HEADSET_VOL = intPreferencesKey("schedule_headset_vol")
        val LOUDNESS_NORM = booleanPreferencesKey("loudness_norm")
        val BT_SPEAKER_KEEP_ALIVE = booleanPreferencesKey("bt_speaker_keep_alive")
        val SOFT_STOP_MAX_OVERTIME_MIN = intPreferencesKey("soft_stop_max_overtime_min")
        val GLOBAL_PAUSED_UNTIL = longPreferencesKey("global_paused_until")
        val LOCAL_WEB_ENABLED = booleanPreferencesKey("local_web_enabled")
        val HIDE_LOCAL_WEB_ON_HOME = booleanPreferencesKey("hide_local_web_on_home")
        val MQTT_TLS_URL = stringPreferencesKey("mqtt_tls_url")
        val MQTT_WSS_URL = stringPreferencesKey("mqtt_wss_url")
        val MQTT_USERNAME = stringPreferencesKey("mqtt_username")
        val MQTT_PASSWORD = stringPreferencesKey("mqtt_password")
        val CORRUPTED_FLAG_RESET_DONE = booleanPreferencesKey("corrupted_flag_reset_done")
        // 新调度控制：暂停排课（合并原「外出免打扰」）与防早响记录
        val SCHEDULE_PAUSED = booleanPreferencesKey("schedule_paused")
        val SCHEDULE_PAUSED_UNTIL = longPreferencesKey("schedule_paused_until")
        val SCHEDULE_LAST_FIRED = stringPreferencesKey("schedule_last_fired_at")
        val SCHEDULE_LONG_HOLIDAY = booleanPreferencesKey("schedule_long_holiday")
        // 排课重构 v2：启动期一次性 DataStore「长假接管」→「假期模式开关」幂等对账完成标记
        val SCHEDULE_V2_CONTROL_MIGRATED = booleanPreferencesKey("schedule_v2_control_migrated")
        val CUSTOM_MODE_NAME = stringPreferencesKey("custom_mode_name")
        // 手动播放队列快照：队列单元 + 当前索引 + 进度 + 倍速
        val PLAYBACK_QUEUE_SNAPSHOT = stringPreferencesKey("playback_queue_snapshot")
        // 阶段 2：双模式远程控制与 AES-256-GCM 端到端加密
        val REMOTE_ENABLED = booleanPreferencesKey("remote_enabled")
        val MQTT_MODE = stringPreferencesKey("mqtt_mode")
        val REMOTE_AES_KEY = stringPreferencesKey("remote_aes_key")
        val PUBLIC_WEB_BASE_URL = stringPreferencesKey("public_web_base_url")
        val OPENLIST_ADMIN_PASSWORD = stringPreferencesKey("openlist_admin_password")
        // 本机 OpenList 首次初始化未完成标记（仅本机；成功托管密码并绑定 WebDAV 源后清除）
        val OPENLIST_BOOTSTRAP_PENDING = booleanPreferencesKey("openlist_bootstrap_pending")
        val CACHE_LIMIT_MB = intPreferencesKey("cache_limit_mb")
        val DAILY_TARGET_MINUTES = intPreferencesKey("daily_target_minutes")
        val LOCK_SCREEN_PLAYER_ENABLED = booleanPreferencesKey("lock_screen_player_enabled")
        // 蓝牙音箱/耳机差异化播放状态控制设置与设备分类覆盖
        val BT_SPEAKER_CONTINUE_ON_DISCONNECT = booleanPreferencesKey("bt_speaker_continue_on_disconnect")
        val BT_SPEAKER_AUTO_RESUME_ON_CONNECT = booleanPreferencesKey("bt_speaker_auto_resume_on_connect")
        val BT_DEVICE_CATEGORY_OVERRIDES_JSON = stringPreferencesKey("bt_device_category_overrides_json")
        val BT_KNOWN_DEVICES_JSON = stringPreferencesKey("bt_known_devices_json")
        // 居家蓝牙音箱无缝续播（仅本地配置，不入备份）
        val HOME_BT_AUTO_CONNECT_ENABLED = booleanPreferencesKey("home_bt_auto_connect_enabled")
        val HOME_BT_SPEAKER_MAC = stringPreferencesKey("home_bt_speaker_mac")
        val HOME_BT_SPEAKER_NAME = stringPreferencesKey("home_bt_speaker_name")
        // 居家网络指纹
        val HOME_WIFI_SSID = stringPreferencesKey("home_wifi_ssid")
        val HOME_WIFI_BSSID = stringPreferencesKey("home_wifi_bssid")
        val HOME_GATEWAY_IP = stringPreferencesKey("home_gateway_ip")
        val HOME_SUBNET_PREFIX = stringPreferencesKey("home_subnet_prefix")
        val CHILD_ROLES_JSON = stringPreferencesKey("child_roles_json")
        val SPEAKER_BOOST_LEVEL = stringPreferencesKey("speaker_boost_level")
        val AUDIO_FADE_ENABLED = booleanPreferencesKey("audio_fade_enabled")
        // 重装恢复决策标记：卸载重装后自动回到 false，防止首次启动空库覆写外置共享备份
        val AUTO_BACKUP_RESTORE_RESOLVED = booleanPreferencesKey("auto_backup_restore_resolved")
        // 首次启动权限与保活体检向导是否已处理（跳过或完成）：只弹一次，不反复打扰
        val PERMISSION_WIZARD_HANDLED = booleanPreferencesKey("permission_wizard_handled")
        // 首页顶部 3 步单条接力上手引导是否已完成/豁免（独立 DataStore key，不影响备份格式与 Schema）
        val HOME_ONBOARDING_COMPLETED = booleanPreferencesKey("home_onboarding_completed")
        // v1.0.8→后续版本来源隔离升级后，是否已完成一次本地物理目录补扫（把旧网盘缓存同步为 LOCAL 可见）
        val SOURCE_SPLIT_LOCAL_SCAN_DONE = booleanPreferencesKey("source_split_local_scan_done")
        // 上次成功检查更新时间戳（仅存本机，不进备份载荷）
        val LAST_UPDATE_CHECK_AT_MS = longPreferencesKey("last_update_check_at_ms")
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** 排课控制原始值（供统一快照流 combine 使用） */
    data class ScheduleControlPrefs(
        val isPaused: Boolean,
        val pausedUntilEpochSec: Long?,
        val isLongHoliday: Boolean,
        val lastFiredTriggerAt: String?
    )

    val scheduleControlFlow: Flow<ScheduleControlPrefs> = dataStore.data.map { prefs ->
        ScheduleControlPrefs(
            isPaused = prefs[Keys.SCHEDULE_PAUSED] ?: false,
            pausedUntilEpochSec = (prefs[Keys.SCHEDULE_PAUSED_UNTIL] ?: 0L).takeIf { it > 0L },
            isLongHoliday = prefs[Keys.SCHEDULE_LONG_HOLIDAY] ?: false,
            lastFiredTriggerAt = prefs[Keys.SCHEDULE_LAST_FIRED]
        )
    }

    val settingsFlow: Flow<AppSettings> = dataStore.data.map { prefs ->
        val savedTls = prefs[Keys.MQTT_TLS_URL] ?: ""
        val savedWss = prefs[Keys.MQTT_WSS_URL] ?: ""
        val rawMode = prefs[Keys.MQTT_MODE]
        // 已显式保存模式时严格以 mqtt_mode 为准；仅在缺失时按 TLS/WSS 推断 private
        val resolvedMode = resolveMqttMode(rawMode, savedTls, savedWss)
        AppSettings(
            deviceId = prefs[Keys.DEVICE_ID] ?: "",
            pin = prefs[Keys.PIN] ?: "",
            rootDirPath = prefs[Keys.ROOT_DIR] ?: "/sdcard/Xunting",
            headsetMaxVolPercent = prefs[Keys.HEADSET_MAX_VOL] ?: 45,
            speakerDefaultVolPercent = prefs[Keys.SPEAKER_DEFAULT_VOL] ?: 50,
            scheduleHeadsetVolPercent = prefs[Keys.SCHEDULE_HEADSET_VOL] ?: 60,
            loudnessNormEnabled = prefs[Keys.LOUDNESS_NORM] ?: true,
            btSpeakerKeepAliveEnabled = prefs[Keys.BT_SPEAKER_KEEP_ALIVE] ?: false,
            softStopMaxOvertimeMin = prefs[Keys.SOFT_STOP_MAX_OVERTIME_MIN] ?: 10,
            globalPausedUntilEpochSec = prefs[Keys.GLOBAL_PAUSED_UNTIL] ?: 0L,
            localWebEnabled = prefs[Keys.LOCAL_WEB_ENABLED] ?: false,
            hideLocalWebOnHome = prefs[Keys.HIDE_LOCAL_WEB_ON_HOME] ?: false,
            mqttTlsUrl = savedTls,
            mqttWssUrl = savedWss,
            mqttUsername = prefs[Keys.MQTT_USERNAME] ?: "",
            mqttPassword = prefs[Keys.MQTT_PASSWORD] ?: "",
            remoteEnabled = prefs[Keys.REMOTE_ENABLED] ?: true,
            mqttMode = resolvedMode,
            remoteAesKey = prefs[Keys.REMOTE_AES_KEY] ?: "",
            publicWebBaseUrl = migrateLegacyPublicWebBaseUrl(prefs[Keys.PUBLIC_WEB_BASE_URL]),
            openListAdminPassword = prefs[Keys.OPENLIST_ADMIN_PASSWORD] ?: "",
            cacheLimitMb = prefs[Keys.CACHE_LIMIT_MB] ?: 5120,
            customModeName = normalizeCustomModeName(prefs[Keys.CUSTOM_MODE_NAME]),
            dailyTargetMinutes = sanitizeDailyTargetMinutes(
                prefs[Keys.DAILY_TARGET_MINUTES] ?: DEFAULT_DAILY_TARGET_MINUTES
            ),
            lockScreenPlayerEnabled = prefs[Keys.LOCK_SCREEN_PLAYER_ENABLED] ?: true,
            btSpeakerContinueOnDisconnect = prefs[Keys.BT_SPEAKER_CONTINUE_ON_DISCONNECT] ?: true,
            btSpeakerAutoResumeOnConnect = prefs[Keys.BT_SPEAKER_AUTO_RESUME_ON_CONNECT] ?: false,
            btDeviceCategoryOverrides = prefs[Keys.BT_DEVICE_CATEGORY_OVERRIDES_JSON]
                ?.let { raw -> runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull() }
                ?: emptyMap(),
            btKnownDevices = prefs[Keys.BT_KNOWN_DEVICES_JSON]
                ?.let { raw ->
                    runCatching {
                        json.decodeFromString<List<com.xunting.media.TrackedBluetoothDevice>>(raw)
                    }.getOrNull()
                }
                ?: emptyList(),
            homeBtAutoConnectEnabled = prefs[Keys.HOME_BT_AUTO_CONNECT_ENABLED] ?: false,
            homeBtSpeakerMac = prefs[Keys.HOME_BT_SPEAKER_MAC] ?: "",
            homeBtSpeakerName = prefs[Keys.HOME_BT_SPEAKER_NAME] ?: "",
            homeWifiSsid = prefs[Keys.HOME_WIFI_SSID] ?: "",
            homeWifiBssid = prefs[Keys.HOME_WIFI_BSSID] ?: "",
            homeGatewayIp = prefs[Keys.HOME_GATEWAY_IP] ?: "",
            homeSubnetPrefix = prefs[Keys.HOME_SUBNET_PREFIX] ?: "",
            childRoles = ChildRolePolicy.parseRolesJson(prefs[Keys.CHILD_ROLES_JSON]),
            speakerBoostLevel = normalizeSpeakerBoostLevel(prefs[Keys.SPEAKER_BOOST_LEVEL]),
            audioFadeEnabled = prefs[Keys.AUDIO_FADE_ENABLED] ?: true
        )
    }

    suspend fun getSettings(): AppSettings = settingsFlow.first()

    /**
     * 首次启动时自动生成唯一短设备 ID
     */
    suspend fun ensureDeviceId(): String {
        val current = getSettings().deviceId
        if (current.isNotBlank()) return current
        val generated = "xt-" + UUID.randomUUID().toString().substring(0, 8)
        dataStore.edit { it[Keys.DEVICE_ID] = generated }
        return generated
    }

    /** 是否已执行过「疑似损坏」标记的一次性清零 */
    suspend fun isCorruptedFlagResetDone(): Boolean =
        dataStore.data.first()[Keys.CORRUPTED_FLAG_RESET_DONE] == true

    suspend fun markCorruptedFlagResetDone() {
        dataStore.edit { it[Keys.CORRUPTED_FLAG_RESET_DONE] = true }
    }

    suspend fun setScheduleHeadsetVolPercent(percent: Int) {
        dataStore.edit { it[Keys.SCHEDULE_HEADSET_VOL] = percent.coerceIn(0, 100) }
    }

    suspend fun setSpeakerDefaultVolPercent(percent: Int) {
        dataStore.edit { it[Keys.SPEAKER_DEFAULT_VOL] = percent.coerceIn(0, 100) }
    }

    suspend fun setHeadsetMaxVolPercent(percent: Int) {
        dataStore.edit { it[Keys.HEADSET_MAX_VOL] = percent.coerceIn(10, 85) }
    }

    suspend fun setLoudnessNormEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.LOUDNESS_NORM] = enabled }
    }

    suspend fun setAudioFadeEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.AUDIO_FADE_ENABLED] = enabled }
    }

    suspend fun setSpeakerBoostLevel(level: AudioBoostLevel) {
        dataStore.edit { it[Keys.SPEAKER_BOOST_LEVEL] = level.name }
    }

    suspend fun setBtSpeakerKeepAliveEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.BT_SPEAKER_KEEP_ALIVE] = enabled }
    }

    suspend fun setSoftStopMaxOvertimeMin(minutes: Int) {
        dataStore.edit { it[Keys.SOFT_STOP_MAX_OVERTIME_MIN] = minutes.coerceIn(0, 30) }
    }

    suspend fun setGlobalPausedUntil(epochSec: Long) {
        dataStore.edit { it[Keys.GLOBAL_PAUSED_UNTIL] = epochSec }
    }

    // ==================== 新调度控制（暂停排课 / 防早响） ====================

    /** 读取暂停排课原始值：isPaused、pausedUntilEpochSec（0 表示无限期）、lastFiredTriggerAt */
    suspend fun readScheduleControlRaw(): Triple<Boolean, Long, String?> {
        val prefs = dataStore.data.first()
        return Triple(
            prefs[Keys.SCHEDULE_PAUSED] ?: false,
            prefs[Keys.SCHEDULE_PAUSED_UNTIL] ?: 0L,
            prefs[Keys.SCHEDULE_LAST_FIRED]
        )
    }

    /** 写入暂停排课：untilEpochSec 为空表示无限期暂停 */
    suspend fun writeSchedulePaused(isPaused: Boolean, untilEpochSec: Long?) {
        dataStore.edit { prefs ->
            prefs[Keys.SCHEDULE_PAUSED] = isPaused
            if (isPaused && untilEpochSec != null) {
                prefs[Keys.SCHEDULE_PAUSED_UNTIL] = untilEpochSec
            } else {
                prefs.remove(Keys.SCHEDULE_PAUSED_UNTIL)
            }
        }
    }

    /** 记录最近一次已触发的时间槽，供单链闹钟防早响重播 */
    suspend fun writeLastFiredTriggerAt(value: String?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(Keys.SCHEDULE_LAST_FIRED) else prefs[Keys.SCHEDULE_LAST_FIRED] = value
        }
    }

    suspend fun readLongHoliday(): Boolean =
        dataStore.data.first()[Keys.SCHEDULE_LONG_HOLIDAY] ?: false

    suspend fun writeLongHoliday(enabled: Boolean) {
        dataStore.edit { it[Keys.SCHEDULE_LONG_HOLIDAY] = enabled }
    }

    suspend fun isScheduleV2ControlMigrated(): Boolean =
        dataStore.data.first()[Keys.SCHEDULE_V2_CONTROL_MIGRATED] == true

    suspend fun markScheduleV2ControlMigrated() {
        dataStore.edit { it[Keys.SCHEDULE_V2_CONTROL_MIGRATED] = true }
    }

    /** 写入自定义模式名称，返回标准化后的最终名称 */
    suspend fun setCustomModeName(name: String): String {
        val normalized = normalizeCustomModeName(name)
        dataStore.edit { it[Keys.CUSTOM_MODE_NAME] = normalized }
        return normalized
    }

    suspend fun setLocalWebEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.LOCAL_WEB_ENABLED] = enabled }
    }

    suspend fun setHideLocalWebOnHome(hide: Boolean) {
        dataStore.edit { it[Keys.HIDE_LOCAL_WEB_ON_HOME] = hide }
    }

    suspend fun setRootDirPath(path: String) {
        if (path.isNotBlank()) {
            dataStore.edit { it[Keys.ROOT_DIR] = path.trim() }
        }
    }

    // ==================== 手动播放队列快照（重装/重启后恢复播放列表） ====================

    suspend fun readPlaybackQueueSnapshot(): String? =
        dataStore.data.first()[Keys.PLAYBACK_QUEUE_SNAPSHOT]

    suspend fun writePlaybackQueueSnapshot(json: String) {
        dataStore.edit { it[Keys.PLAYBACK_QUEUE_SNAPSHOT] = json }
    }

    suspend fun clearPlaybackQueueSnapshot() {
        dataStore.edit { it.remove(Keys.PLAYBACK_QUEUE_SNAPSHOT) }
    }

    /**
     * 首次开启远程功能时自动生成 32 字节 AES-256-GCM 密钥并持久化
     */
    suspend fun ensureRemoteAesKey(): String {
        val current = getSettings().remoteAesKey
        if (com.xunting.remote.AesGcmCrypto.isValidKeyBase64(current)) return current
        val generated = com.xunting.remote.AesGcmCrypto.generateKeyBase64()
        dataStore.edit { it[Keys.REMOTE_AES_KEY] = generated }
        return generated
    }

    /** 重置 AES-256-GCM 密钥（重置后家人需重新扫码配对） */
    suspend fun regenerateRemoteAesKey(): String {
        val generated = com.xunting.remote.AesGcmCrypto.generateKeyBase64()
        dataStore.edit { it[Keys.REMOTE_AES_KEY] = generated }
        return generated
    }

    suspend fun setRemoteEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.REMOTE_ENABLED] = enabled }
    }

    suspend fun setMqttMode(mode: String) {
        val normalized = if (mode == "private") "private" else "pool"
        dataStore.edit { it[Keys.MQTT_MODE] = normalized }
    }

    suspend fun setPublicWebBaseUrl(url: String) {
        val clean = normalizePublicWebBaseUrl(url)
        val migrated = if (clean.isBlank() || isLegacyDefaultPublicWebUrl(clean)) {
            DEFAULT_PUBLIC_WEB_BASE_URL
        } else {
            clean
        }
        dataStore.edit { prefs ->
            prefs[Keys.PUBLIC_WEB_BASE_URL] = migrated
        }
    }

    /** 启动时一次性把旧默认/空公网远控地址持久化迁移到新默认域名；自定义自建地址原样保留 */
    suspend fun migrateLegacyPublicWebBaseUrlIfNeeded(): Boolean {
        var changed = false
        dataStore.edit { prefs ->
            val raw = prefs[Keys.PUBLIC_WEB_BASE_URL]
            val clean = normalizePublicWebBaseUrl(raw)
            val shouldMigrate = clean.isBlank() || isLegacyDefaultPublicWebUrl(clean)
            if (shouldMigrate && raw != DEFAULT_PUBLIC_WEB_BASE_URL) {
                prefs[Keys.PUBLIC_WEB_BASE_URL] = DEFAULT_PUBLIC_WEB_BASE_URL
                changed = true
            }
        }
        return changed
    }

    /**
     * 确保本机存在非空 PIN：
     * - 老设备升级、旧备份或用户自定义已有 PIN 时原样返回绝不修改；
     * - 仅当从未设置或为空时随机生成 4 位非弱 PIN 并持久化。
     */
    suspend fun ensurePin(): String {
        var resolved = ""
        dataStore.edit { prefs ->
            val existing = prefs[Keys.PIN]
            if (!existing.isNullOrBlank()) {
                resolved = existing
            } else {
                val generated = DiagnosticsSanitizer.generateSafeRandomPin()
                prefs[Keys.PIN] = generated
                resolved = generated
            }
        }
        return resolved
    }

    suspend fun setPinCode(pin: String) {
        val clean = pin.trim()
        if (clean.isNotBlank()) {
            dataStore.edit { it[Keys.PIN] = clean }
        }
    }

    suspend fun ensureOpenListAdminPassword(): String {
        var resolved = ""
        dataStore.edit { prefs ->
            val password = com.xunting.sync.OpenListBootstrapPolicy.resolveManagedAdminPassword(
                prefs[Keys.OPENLIST_ADMIN_PASSWORD]
            ) {
                "xt_" + UUID.randomUUID().toString().replace("-", "").take(12)
            }
            prefs[Keys.OPENLIST_ADMIN_PASSWORD] = password
            resolved = password
        }
        return resolved
    }

    suspend fun isOpenListBootstrapPending(): Boolean =
        dataStore.data.first()[Keys.OPENLIST_BOOTSTRAP_PENDING] == true

    suspend fun markOpenListBootstrapPending() {
        dataStore.edit { it[Keys.OPENLIST_BOOTSTRAP_PENDING] = true }
    }

    suspend fun clearOpenListBootstrapPending() {
        dataStore.edit { it[Keys.OPENLIST_BOOTSTRAP_PENDING] = false }
    }

    suspend fun saveOpenListAdminPassword(password: String) {
        if (password.isNotBlank()) {
            dataStore.edit { it[Keys.OPENLIST_ADMIN_PASSWORD] = password.trim() }
        }
    }

    suspend fun setCacheLimitMb(limitMb: Int) {
        val safe = limitMb.coerceAtLeast(0)
        dataStore.edit { it[Keys.CACHE_LIMIT_MB] = safe }
    }

    suspend fun setDailyTargetMinutes(minutes: Int): Int {
        val valid = requireValidDailyTargetMinutes(minutes)
        dataStore.edit { it[Keys.DAILY_TARGET_MINUTES] = valid }
        return valid
    }

    // ==================== 多孩角色管理 ====================

    suspend fun readChildRoles(): List<ChildRole> = getSettings().childRoles

    /** 新增或编辑角色（按 id 命中更新，否则追加）；名称/目标分钟数校验，未传目标时沿用默认值 */
    suspend fun upsertChildRole(role: ChildRole): ChildRole {
        val globalDefaultTarget = getSettings().dailyTargetMinutes
        var saved: ChildRole? = null
        dataStore.edit { prefs ->
            val current = ChildRolePolicy.parseRolesJson(prefs[Keys.CHILD_ROLES_JSON])
            val cleanId = role.id.trim()
            val existingIndex = if (cleanId.isEmpty()) -1 else current.indexOfFirst { it.id == cleanId }
            val existingRole = existingIndex.takeIf { it >= 0 }?.let { current[it] }
            val defaultTarget = existingRole?.dailyTargetMinutes ?: globalDefaultTarget
            val prepared = role.copy(
                id = cleanId,
                colorHex = role.colorHex.trim().ifBlank {
                    existingRole?.colorHex ?: ChildRolePolicy.nextPresetColor(current.size)
                },
                dailyTargetMinutes = if (role.dailyTargetMinutes == 0) defaultTarget else role.dailyTargetMinutes
            )
            val others = if (existingIndex >= 0) {
                current.filterIndexed { index, _ -> index != existingIndex }
            } else {
                current
            }
            val normalized = ChildRolePolicy.normalizeRoleForSave(
                raw = prepared,
                existing = others,
                defaultDailyTargetMinutes = defaultTarget
            )
            val next = if (existingIndex >= 0) {
                current.toMutableList().also { it[existingIndex] = normalized }
            } else {
                current + normalized
            }
            prefs[Keys.CHILD_ROLES_JSON] = ChildRolePolicy.encodeRolesJson(next)
            saved = normalized
        }
        return saved ?: role
    }

    /** 仅删除角色配置，绝不触碰任何历史 play_logs 账本记录 */
    suspend fun deleteChildRole(roleId: String): List<ChildRole> {
        val cleanId = roleId.trim()
        var remaining: List<ChildRole> = emptyList()
        dataStore.edit { prefs ->
            val current = ChildRolePolicy.parseRolesJson(prefs[Keys.CHILD_ROLES_JSON])
            remaining = current.filterNot { it.id == cleanId }
            prefs[Keys.CHILD_ROLES_JSON] = ChildRolePolicy.encodeRolesJson(remaining)
        }
        return remaining
    }

    /** 整表保存（远端 SAVE_ROLES / 备份恢复使用），逐条校验并规范化 */
    suspend fun saveChildRoles(roles: List<ChildRole>): List<ChildRole> {
        val globalDefaultTarget = getSettings().dailyTargetMinutes
        var saved: List<ChildRole> = emptyList()
        dataStore.edit { prefs ->
            saved = ChildRolePolicy.normalizeRolesForSave(roles, globalDefaultTarget)
            prefs[Keys.CHILD_ROLES_JSON] = ChildRolePolicy.encodeRolesJson(saved)
        }
        return saved
    }

    suspend fun setLockScreenPlayerEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.LOCK_SCREEN_PLAYER_ENABLED] = enabled }
    }

    suspend fun setBtSpeakerContinueOnDisconnect(enabled: Boolean) {
        dataStore.edit { it[Keys.BT_SPEAKER_CONTINUE_ON_DISCONNECT] = enabled }
    }

    suspend fun setBtSpeakerAutoResumeOnConnect(enabled: Boolean) {
        dataStore.edit { it[Keys.BT_SPEAKER_AUTO_RESUME_ON_CONNECT] = enabled }
    }

    // ==================== 居家蓝牙音箱无缝续播（仅本地 DataStore，不入备份） ====================

    suspend fun setHomeBtAutoConnectEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.HOME_BT_AUTO_CONNECT_ENABLED] = enabled }
    }

    /** 设置或清除指定居家蓝牙音箱；传空串表示清除指定 */
    suspend fun setHomeBtSpeaker(mac: String, name: String) {
        val normalizedMac = com.xunting.media.BluetoothPlaybackPolicy.normalizeMac(mac)
        dataStore.edit { prefs ->
            if (normalizedMac.isBlank()) {
                prefs.remove(Keys.HOME_BT_SPEAKER_MAC)
                prefs.remove(Keys.HOME_BT_SPEAKER_NAME)
            } else {
                prefs[Keys.HOME_BT_SPEAKER_MAC] = normalizedMac
                prefs[Keys.HOME_BT_SPEAKER_NAME] = name.trim()
            }
        }
    }

    // ==================== 居家网络指纹 ====================

    /** 保存当前 Wi-Fi 作为居家网络指纹（统一清洗 SSID/BSSID 并规范化网段前缀） */
    suspend fun setHomeNetworkFingerprint(
        ssid: String,
        bssid: String,
        gatewayIp: String,
        subnetPrefix: String
    ) {
        val cleanSsid = com.xunting.remote.DeviceEnvironmentPolicy.sanitizeSsid(ssid)
        val cleanBssid = com.xunting.remote.DeviceEnvironmentPolicy.sanitizeBssid(bssid)
        val cleanGateway = com.xunting.remote.DeviceEnvironmentPolicy.sanitizeGateway(gatewayIp)
        val cleanSubnet = com.xunting.remote.DeviceEnvironmentPolicy.normalizeSubnetPrefix(subnetPrefix)
        dataStore.edit { prefs ->
            prefs[Keys.HOME_WIFI_SSID] = cleanSsid
            prefs[Keys.HOME_WIFI_BSSID] = cleanBssid
            prefs[Keys.HOME_GATEWAY_IP] = cleanGateway
            prefs[Keys.HOME_SUBNET_PREFIX] = cleanSubnet
        }
    }

    /** 读取当前已保存的居家网络指纹 */
    suspend fun readHomeNetworkFingerprint(): com.xunting.remote.HomeNetworkFingerprint {
        val settings = getSettings()
        return com.xunting.remote.HomeNetworkFingerprint(
            ssid = settings.homeWifiSsid,
            bssid = settings.homeWifiBssid,
            gatewayIp = settings.homeGatewayIp,
            subnetPrefix = settings.homeSubnetPrefix
        )
    }

    /** 便捷判断：四个居家网络字段任一有效非空即为 true */
    suspend fun isHomeNetworkConfigured(): Boolean = getSettings().isHomeNetworkConfigured

    /** 按蓝牙 MAC 地址持久化用户手动标记覆盖（SPEAKER / HEADPHONES，优先级最高） */
    suspend fun setBtDeviceCategoryOverride(
        macAddress: String,
        category: com.xunting.media.BluetoothDeviceCategory
    ) {
        val normMac = com.xunting.media.BluetoothPlaybackPolicy.normalizeMac(macAddress)
        if (normMac.isBlank()) return
        dataStore.edit { prefs ->
            val current = prefs[Keys.BT_DEVICE_CATEGORY_OVERRIDES_JSON]
                ?.let { raw -> runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull() }
                ?.toMutableMap()
                ?: mutableMapOf()
            current[normMac] = category.name
            prefs[Keys.BT_DEVICE_CATEGORY_OVERRIDES_JSON] = json.encodeToString(current)
        }
    }

    /** 记录连接过的蓝牙音频设备（按 MAC 去重，最多保留最近 30 台，供设置页展示与分类标记） */
    suspend fun rememberKnownBtDevice(device: com.xunting.media.TrackedBluetoothDevice) {
        val normMac = com.xunting.media.BluetoothPlaybackPolicy.normalizeMac(device.macAddress)
        if (normMac.isBlank()) return
        dataStore.edit { prefs ->
            val current = prefs[Keys.BT_KNOWN_DEVICES_JSON]
                ?.let { raw ->
                    runCatching {
                        json.decodeFromString<List<com.xunting.media.TrackedBluetoothDevice>>(raw)
                    }.getOrNull()
                }
                ?.toMutableList()
                ?: mutableListOf()
            val clean = device.copy(
                macAddress = normMac,
                name = device.name.trim().ifBlank { normMac },
                lastSeenAtMs = if (device.lastSeenAtMs > 0L) device.lastSeenAtMs else System.currentTimeMillis()
            )
            current.removeAll { com.xunting.media.BluetoothPlaybackPolicy.normalizeMac(it.macAddress) == normMac }
            current.add(0, clean)
            val trimmed = if (current.size > 30) current.take(30) else current
            prefs[Keys.BT_KNOWN_DEVICES_JSON] = json.encodeToString(trimmed)
        }
    }

    suspend fun isAutoBackupRestoreResolved(): Boolean =
        dataStore.data.first()[Keys.AUTO_BACKUP_RESTORE_RESOLVED] ?: false

    suspend fun setAutoBackupRestoreResolved(resolved: Boolean) {
        dataStore.edit { it[Keys.AUTO_BACKUP_RESTORE_RESOLVED] = resolved }
    }

    suspend fun isPermissionWizardHandled(): Boolean =
        dataStore.data.first()[Keys.PERMISSION_WIZARD_HANDLED] ?: false

    suspend fun setPermissionWizardHandled(handled: Boolean) {
        dataStore.edit { it[Keys.PERMISSION_WIZARD_HANDLED] = handled }
    }

    val homeOnboardingCompletedFlow: Flow<Boolean> = dataStore.data
        .map { it[Keys.HOME_ONBOARDING_COMPLETED] ?: false }
        .distinctUntilChanged()

    suspend fun setHomeOnboardingCompleted(completed: Boolean) {
        dataStore.edit { it[Keys.HOME_ONBOARDING_COMPLETED] = completed }
    }

    suspend fun isSourceSplitLocalScanDone(): Boolean =
        dataStore.data.first()[Keys.SOURCE_SPLIT_LOCAL_SCAN_DONE] ?: false

    suspend fun markSourceSplitLocalScanDone() {
        dataStore.edit { it[Keys.SOURCE_SPLIT_LOCAL_SCAN_DONE] = true }
    }

    suspend fun getLastUpdateCheckAtMs(): Long =
        dataStore.data.first()[Keys.LAST_UPDATE_CHECK_AT_MS] ?: 0L

    suspend fun setLastUpdateCheckAtMs(epochMs: Long) {
        dataStore.edit { it[Keys.LAST_UPDATE_CHECK_AT_MS] = epochMs.coerceAtLeast(0L) }
    }

    /** 导出 DataStore 中需要随备份保留的用户配置与实时播放状态 */
    suspend fun exportBackupPreferencesSnapshot(): com.xunting.data.db.BackupPreferencesSnapshot {
        val prefs = dataStore.data.first()
        return com.xunting.data.db.BackupPreferencesSnapshot(
            dailyTargetMinutes = sanitizeDailyTargetMinutes(
                prefs[Keys.DAILY_TARGET_MINUTES] ?: DEFAULT_DAILY_TARGET_MINUTES
            ),
            playbackQueueSnapshotJson = prefs[Keys.PLAYBACK_QUEUE_SNAPSHOT],
            schedulePaused = prefs[Keys.SCHEDULE_PAUSED] ?: false,
            schedulePausedUntilEpochSec = prefs[Keys.SCHEDULE_PAUSED_UNTIL] ?: 0L,
            scheduleLastFiredAt = prefs[Keys.SCHEDULE_LAST_FIRED],
            scheduleLongHoliday = prefs[Keys.SCHEDULE_LONG_HOLIDAY] ?: false,
            holidayModeEnabled = prefs[Keys.SCHEDULE_LONG_HOLIDAY] ?: false,
            customModeName = normalizeCustomModeName(prefs[Keys.CUSTOM_MODE_NAME]),
            globalPausedUntilEpochSec = prefs[Keys.GLOBAL_PAUSED_UNTIL] ?: 0L,
            speakerDefaultVolPercent = prefs[Keys.SPEAKER_DEFAULT_VOL] ?: 50,
            scheduleHeadsetVolPercent = prefs[Keys.SCHEDULE_HEADSET_VOL] ?: 60,
            headsetMaxVolPercent = prefs[Keys.HEADSET_MAX_VOL] ?: 45,
            loudnessNormEnabled = prefs[Keys.LOUDNESS_NORM] ?: true,
            softStopMaxOvertimeMin = prefs[Keys.SOFT_STOP_MAX_OVERTIME_MIN] ?: 10,
            childRolesJson = ChildRolePolicy.encodeRolesJson(
                ChildRolePolicy.parseRolesJson(prefs[Keys.CHILD_ROLES_JSON])
            ),
            homeWifiSsid = prefs[Keys.HOME_WIFI_SSID] ?: "",
            homeWifiBssid = prefs[Keys.HOME_WIFI_BSSID] ?: "",
            homeGatewayIp = prefs[Keys.HOME_GATEWAY_IP] ?: "",
            homeSubnetPrefix = prefs[Keys.HOME_SUBNET_PREFIX] ?: ""
        )
    }

    /** 将备份中的 DataStore 配置与实时播放队列快照回填到本机（保留设备 ID / 加密密钥 / 根目录等本机配置） */
    suspend fun applyBackupPreferencesSnapshot(snapshot: com.xunting.data.db.BackupPreferencesSnapshot) {
        dataStore.edit { prefs ->
            prefs[Keys.DAILY_TARGET_MINUTES] = sanitizeDailyTargetMinutes(snapshot.dailyTargetMinutes)
            if (!snapshot.playbackQueueSnapshotJson.isNullOrBlank()) {
                prefs[Keys.PLAYBACK_QUEUE_SNAPSHOT] = snapshot.playbackQueueSnapshotJson
            }
            prefs[Keys.SCHEDULE_PAUSED] = snapshot.schedulePaused
            if (snapshot.schedulePaused && snapshot.schedulePausedUntilEpochSec > 0L) {
                prefs[Keys.SCHEDULE_PAUSED_UNTIL] = snapshot.schedulePausedUntilEpochSec
            } else {
                prefs.remove(Keys.SCHEDULE_PAUSED_UNTIL)
            }
            if (!snapshot.scheduleLastFiredAt.isNullOrBlank()) {
                prefs[Keys.SCHEDULE_LAST_FIRED] = snapshot.scheduleLastFiredAt
            } else {
                prefs.remove(Keys.SCHEDULE_LAST_FIRED)
            }
            prefs[Keys.SCHEDULE_LONG_HOLIDAY] = snapshot.holidayModeEnabled ?: snapshot.scheduleLongHoliday
            prefs[Keys.CUSTOM_MODE_NAME] = normalizeCustomModeName(snapshot.customModeName)
            prefs[Keys.GLOBAL_PAUSED_UNTIL] = snapshot.globalPausedUntilEpochSec
            prefs[Keys.SPEAKER_DEFAULT_VOL] = snapshot.speakerDefaultVolPercent.coerceIn(0, 100)
            prefs[Keys.SCHEDULE_HEADSET_VOL] = snapshot.scheduleHeadsetVolPercent.coerceIn(0, 100)
            prefs[Keys.HEADSET_MAX_VOL] = snapshot.headsetMaxVolPercent.coerceIn(10, 85)
            prefs[Keys.LOUDNESS_NORM] = snapshot.loudnessNormEnabled
            prefs[Keys.SOFT_STOP_MAX_OVERTIME_MIN] = snapshot.softStopMaxOvertimeMin.coerceIn(0, 30)
            // 旧版备份无 childRolesJson 字段时回退 "[]"，不报错、不丢旧数据
            val restoredRoles = ChildRolePolicy.parseRolesJson(snapshot.childRolesJson)
            prefs[Keys.CHILD_ROLES_JSON] = ChildRolePolicy.encodeRolesJson(restoredRoles)
            // 居家网络属本机配置：备份里为空（脱敏导出或旧版备份）时保留本机现值，不误清空
            if (snapshot.homeWifiSsid.isNotBlank()) prefs[Keys.HOME_WIFI_SSID] = snapshot.homeWifiSsid
            if (snapshot.homeWifiBssid.isNotBlank()) prefs[Keys.HOME_WIFI_BSSID] = snapshot.homeWifiBssid
            if (snapshot.homeGatewayIp.isNotBlank()) prefs[Keys.HOME_GATEWAY_IP] = snapshot.homeGatewayIp
            if (snapshot.homeSubnetPrefix.isNotBlank()) prefs[Keys.HOME_SUBNET_PREFIX] = snapshot.homeSubnetPrefix
        }
    }

    /**
     * 按模块化恢复口径应用非敏感偏好：
     * - 任何情况下都绝不触碰 `homeWifi*`、MQTT、AES、PIN、OpenList 密码或 `deviceId`；
     * - [OVERWRITE]：覆盖非敏感播控参数、多孩角色、排课状态与队列快照；
     * - [APPEND_MERGE]：覆盖非敏感播控参数，对多孩角色执行增量合并（绝不删除本机已有角色），
     *   且保留本机当前队列快照与暂停状态。
     */
    suspend fun applyBackupPreferencesModular(
        snapshot: com.xunting.data.db.BackupPreferencesSnapshot,
        mode: com.xunting.data.db.BackupRestoreMode
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.DAILY_TARGET_MINUTES] = sanitizeDailyTargetMinutes(snapshot.dailyTargetMinutes)
            prefs[Keys.CUSTOM_MODE_NAME] = normalizeCustomModeName(snapshot.customModeName)
            prefs[Keys.SPEAKER_DEFAULT_VOL] = snapshot.speakerDefaultVolPercent.coerceIn(0, 100)
            prefs[Keys.SCHEDULE_HEADSET_VOL] = snapshot.scheduleHeadsetVolPercent.coerceIn(0, 100)
            prefs[Keys.HEADSET_MAX_VOL] = snapshot.headsetMaxVolPercent.coerceIn(10, 85)
            prefs[Keys.LOUDNESS_NORM] = snapshot.loudnessNormEnabled
            prefs[Keys.SOFT_STOP_MAX_OVERTIME_MIN] = snapshot.softStopMaxOvertimeMin.coerceIn(0, 30)

            val incomingRoles = ChildRolePolicy.parseRolesJson(snapshot.childRolesJson)
            if (mode == com.xunting.data.db.BackupRestoreMode.OVERWRITE) {
                prefs[Keys.CHILD_ROLES_JSON] = ChildRolePolicy.encodeRolesJson(incomingRoles)
                if (!snapshot.playbackQueueSnapshotJson.isNullOrBlank()) {
                    prefs[Keys.PLAYBACK_QUEUE_SNAPSHOT] = snapshot.playbackQueueSnapshotJson
                }
                prefs[Keys.SCHEDULE_PAUSED] = snapshot.schedulePaused
                if (snapshot.schedulePaused && snapshot.schedulePausedUntilEpochSec > 0L) {
                    prefs[Keys.SCHEDULE_PAUSED_UNTIL] = snapshot.schedulePausedUntilEpochSec
                } else {
                    prefs.remove(Keys.SCHEDULE_PAUSED_UNTIL)
                }
                if (!snapshot.scheduleLastFiredAt.isNullOrBlank()) {
                    prefs[Keys.SCHEDULE_LAST_FIRED] = snapshot.scheduleLastFiredAt
                } else {
                    prefs.remove(Keys.SCHEDULE_LAST_FIRED)
                }
                prefs[Keys.SCHEDULE_LONG_HOLIDAY] = snapshot.holidayModeEnabled ?: snapshot.scheduleLongHoliday
                prefs[Keys.GLOBAL_PAUSED_UNTIL] = snapshot.globalPausedUntilEpochSec
            } else {
                // 追加合并：按 id 或名称去重增量合入角色，绝不删除本机已有角色
                val existingRoles = ChildRolePolicy.parseRolesJson(prefs[Keys.CHILD_ROLES_JSON])
                val merged = existingRoles.toMutableList()
                val existingIds = existingRoles.mapTo(mutableSetOf()) { it.id }
                val existingNames = existingRoles.mapTo(mutableSetOf()) { it.name.trim() }
                incomingRoles.forEach { role ->
                    val cleanName = role.name.trim()
                    if (role.id !in existingIds && cleanName !in existingNames) {
                        merged.add(role)
                        existingIds.add(role.id)
                        existingNames.add(cleanName)
                    }
                }
                prefs[Keys.CHILD_ROLES_JSON] = ChildRolePolicy.encodeRolesJson(merged)
            }
        }
    }

    /**
     * 导出敏感凭据与居家网络快照（仅在用户于「本地备份」显式开启开关并确认后调用）。
     * 绝不导出本机唯一 `deviceId`。
     */
    suspend fun exportBackupCredentialsSnapshot(
        cloudSources: List<com.xunting.data.db.CloudSourceEntity>
    ): com.xunting.data.db.BackupCredentialsSnapshot {
        val prefs = dataStore.data.first()
        val savedTls = prefs[Keys.MQTT_TLS_URL] ?: ""
        val savedWss = prefs[Keys.MQTT_WSS_URL] ?: ""
        val resolvedMode = resolveMqttMode(prefs[Keys.MQTT_MODE], savedTls, savedWss)
        return com.xunting.data.db.BackupCredentialsSnapshot(
            cloudSourceCredentials = cloudSources,
            openListAdminPassword = prefs[Keys.OPENLIST_ADMIN_PASSWORD] ?: "",
            remoteEnabled = prefs[Keys.REMOTE_ENABLED],
            mqttMode = resolvedMode,
            mqttTlsUrl = savedTls,
            mqttWssUrl = savedWss,
            mqttUsername = prefs[Keys.MQTT_USERNAME] ?: "",
            mqttPassword = prefs[Keys.MQTT_PASSWORD] ?: "",
            remoteAesKey = prefs[Keys.REMOTE_AES_KEY] ?: "",
            pin = prefs[Keys.PIN] ?: "",
            publicWebBaseUrl = prefs[Keys.PUBLIC_WEB_BASE_URL] ?: "",
            localWebEnabled = prefs[Keys.LOCAL_WEB_ENABLED],
            homeWifiSsid = prefs[Keys.HOME_WIFI_SSID] ?: "",
            homeWifiBssid = prefs[Keys.HOME_WIFI_BSSID] ?: "",
            homeGatewayIp = prefs[Keys.HOME_GATEWAY_IP] ?: "",
            homeSubnetPrefix = prefs[Keys.HOME_SUBNET_PREFIX] ?: ""
        )
    }

    /**
     * 回填敏感凭据与居家网络指纹：仅写入非空 / 非 null 字段，绝不用空值清空本机已有配置，也绝不改写 `deviceId`。
     */
    suspend fun applyBackupCredentialsSnapshot(snapshot: com.xunting.data.db.BackupCredentialsSnapshot) {
        dataStore.edit { prefs ->
            if (snapshot.openListAdminPassword.isNotBlank()) {
                prefs[Keys.OPENLIST_ADMIN_PASSWORD] = snapshot.openListAdminPassword.trim()
            }
            snapshot.remoteEnabled?.let { prefs[Keys.REMOTE_ENABLED] = it }
            if (snapshot.mqttMode == MqttNodePool.MODE_POOL || snapshot.mqttMode == MqttNodePool.MODE_PRIVATE) {
                prefs[Keys.MQTT_MODE] = snapshot.mqttMode
            }
            if (snapshot.mqttTlsUrl.isNotBlank()) prefs[Keys.MQTT_TLS_URL] = snapshot.mqttTlsUrl.trim()
            if (snapshot.mqttWssUrl.isNotBlank()) prefs[Keys.MQTT_WSS_URL] = snapshot.mqttWssUrl.trim()
            if (snapshot.mqttUsername.isNotBlank()) prefs[Keys.MQTT_USERNAME] = snapshot.mqttUsername.trim()
            if (snapshot.mqttPassword.isNotBlank()) prefs[Keys.MQTT_PASSWORD] = snapshot.mqttPassword
            if (snapshot.remoteAesKey.isNotBlank() &&
                com.xunting.remote.AesGcmCrypto.isValidKeyBase64(snapshot.remoteAesKey)
            ) {
                prefs[Keys.REMOTE_AES_KEY] = snapshot.remoteAesKey.trim()
            }
            if (snapshot.pin.isNotBlank()) prefs[Keys.PIN] = snapshot.pin.trim()
            val cleanPublicUrl = normalizePublicWebBaseUrl(snapshot.publicWebBaseUrl)
            if (cleanPublicUrl.isNotBlank()) {
                prefs[Keys.PUBLIC_WEB_BASE_URL] = migrateLegacyPublicWebBaseUrl(cleanPublicUrl)
            }
            snapshot.localWebEnabled?.let { prefs[Keys.LOCAL_WEB_ENABLED] = it }

            val cleanSsid = com.xunting.remote.DeviceEnvironmentPolicy.sanitizeSsid(snapshot.homeWifiSsid)
            val cleanBssid = com.xunting.remote.DeviceEnvironmentPolicy.sanitizeBssid(snapshot.homeWifiBssid)
            val cleanGateway = com.xunting.remote.DeviceEnvironmentPolicy.sanitizeGateway(snapshot.homeGatewayIp)
            val cleanSubnet = com.xunting.remote.DeviceEnvironmentPolicy.normalizeSubnetPrefix(snapshot.homeSubnetPrefix)
            if (cleanSsid.isNotBlank()) prefs[Keys.HOME_WIFI_SSID] = cleanSsid
            if (cleanBssid.isNotBlank()) prefs[Keys.HOME_WIFI_BSSID] = cleanBssid
            if (cleanGateway.isNotBlank()) prefs[Keys.HOME_GATEWAY_IP] = cleanGateway
            if (cleanSubnet.isNotBlank()) prefs[Keys.HOME_SUBNET_PREFIX] = cleanSubnet
        }
    }

    suspend fun saveEmqxConfig(
        tlsUrl: String,
        wssUrl: String,
        username: String,
        password: String,
        pin: String? = null
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.MQTT_TLS_URL] = tlsUrl.trim()
            prefs[Keys.MQTT_WSS_URL] = wssUrl.trim()
            prefs[Keys.MQTT_USERNAME] = username.trim()
            prefs[Keys.MQTT_PASSWORD] = password
            prefs[Keys.MQTT_MODE] = "private"
            if (!pin.isNullOrBlank()) {
                prefs[Keys.PIN] = pin.trim()
            }
        }
    }

    /**
     * 解析剪贴板 JSON 一键导入 EMQX 配置
     */
    suspend fun importEmqxConfigJson(rawJson: String): Result<EmqxImportConfig> = runCatching {
        val cfg = json.decodeFromString<EmqxImportConfig>(rawJson.trim())
        val tlsUrl = cfg.brokerTlsUrl.trim()
        val wssUrl = cfg.brokerWssUrl.trim()
        if (tlsUrl.isBlank() && wssUrl.isBlank()) {
            throw IllegalArgumentException("导入的 EMQX 配置缺少有效节点地址（TLS 或 WSS）")
        }
        // 整包覆盖四元组，避免旧凭据残留与新地址拼成混合配置
        val normalized = cfg.copy(
            brokerTlsUrl = tlsUrl,
            brokerWssUrl = wssUrl,
            username = cfg.username.trim(),
            password = cfg.password,
            deviceId = cfg.deviceId?.trim()?.takeIf { it.isNotEmpty() },
            pin = cfg.pin?.trim()?.takeIf { it.isNotEmpty() }
        )
        dataStore.edit { prefs ->
            prefs[Keys.MQTT_TLS_URL] = normalized.brokerTlsUrl
            prefs[Keys.MQTT_WSS_URL] = normalized.brokerWssUrl
            prefs[Keys.MQTT_USERNAME] = normalized.username
            prefs[Keys.MQTT_PASSWORD] = normalized.password
            prefs[Keys.MQTT_MODE] = MqttNodePool.MODE_PRIVATE
            normalized.deviceId?.let { prefs[Keys.DEVICE_ID] = it }
            normalized.pin?.let { prefs[Keys.PIN] = it }
        }
        normalized
    }
}
