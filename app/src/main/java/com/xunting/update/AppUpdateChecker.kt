package com.xunting.update

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder

/**
 * 轻量化静态版本清单（对应 web-console/version.json）。
 */
@Serializable
data class VersionManifest(
    val latestVersionCode: Int = 0,
    val latestVersionName: String = "",
    val releaseDate: String = "",
    val releaseNotes: List<String> = emptyList(),
    val downloadUrl: String = ""
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(
        val latestVersionCode: Int,
        val latestVersionName: String,
        val releaseNotes: List<String>,
        val downloadUrl: String,
        val releaseDate: String = ""
    ) : UpdateCheckResult()

    data class UpToDate(
        val latestVersionCode: Int,
        val latestVersionName: String
    ) : UpdateCheckResult()

    data class Failed(val reason: String) : UpdateCheckResult()
}

/** 「检查更新」页面状态 */
sealed class UpdateCheckUiState {
    object Idle : UpdateCheckUiState()
    object Checking : UpdateCheckUiState()
    data class Done(val result: UpdateCheckResult) : UpdateCheckUiState()
}

/**
 * 版本号比对与异常兜底（纯 JVM，无 Android 依赖，便于单测）：
 * - 仅当 latestVersionCode 大于当前 versionCode 时判定有新版本；
 * - 清单为空 / 非法 JSON / 字段缺失 / 下载地址为空 一律返回友好失败，不抛异常；
 * - 拉取动作抛网络异常时同样收敛为友好失败，仅协程取消照常传播。
 */
object AppUpdateChecker {
    const val NETWORK_FAILURE_MESSAGE = "检查更新失败，请检查网络后重试"
    const val INVALID_MANIFEST_MESSAGE = "版本清单格式无效，请稍后重试"

    /** 24 小时静默检查更新最小间隔 */
    const val SILENT_CHECK_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * 构造带纯版本号参数的清单 URL（仅传 `?v=<versionName>`，绝不附带任何设备标识）：
     * - 供手动与静默检查更新共用，以对接 Worker 零隐私版本分布统计；
     * - 版本号为空或纯空白时原样返回 baseUrl。
     */
    fun buildManifestUrl(baseUrl: String, versionName: String): String {
        val cleanBase = baseUrl.trim()
        val cleanVersion = versionName.trim()
        if (cleanBase.isEmpty() || cleanVersion.isEmpty()) return cleanBase
        val encoded = URLEncoder.encode(cleanVersion, Charsets.UTF_8.name())
        val separator = if (cleanBase.contains('?')) '&' else '?'
        return "$cleanBase${separator}v=$encoded"
    }

    /**
     * 判断是否需要发起 24 小时静默检查：
     * - 首次检查（`lastCheckedAtMs <= 0`）或距上次成功满 [intervalMs] 返回 true；
     * - 系统时钟小幅回拨返回 false，避免高频请求；大幅回拨（>= [intervalMs]）允许重试，防永久锁死。
     */
    fun shouldRunSilentCheck(
        lastCheckedAtMs: Long,
        nowMs: Long,
        intervalMs: Long = SILENT_CHECK_INTERVAL_MS
    ): Boolean {
        if (lastCheckedAtMs <= 0L) return true
        val elapsed = nowMs - lastCheckedAtMs
        return if (elapsed < 0L) -elapsed >= intervalMs else elapsed >= intervalMs
    }

    fun parseManifest(rawJson: String?): VersionManifest? {
        val text = rawJson?.trim()?.removePrefix("\uFEFF").orEmpty()
        if (text.isEmpty()) return null
        val manifest = runCatching {
            json.decodeFromString(VersionManifest.serializer(), text)
        }.getOrNull() ?: return null
        if (manifest.latestVersionCode <= 0) return null
        if (manifest.downloadUrl.isBlank()) return null
        return manifest
    }

    fun compare(currentVersionCode: Int, manifest: VersionManifest): UpdateCheckResult {
        val name = manifest.latestVersionName.trim().ifBlank { manifest.latestVersionCode.toString() }
        return if (manifest.latestVersionCode > currentVersionCode) {
            UpdateCheckResult.UpdateAvailable(
                latestVersionCode = manifest.latestVersionCode,
                latestVersionName = name,
                releaseNotes = manifest.releaseNotes.map { it.trim() }.filter { it.isNotEmpty() },
                downloadUrl = manifest.downloadUrl.trim(),
                releaseDate = manifest.releaseDate.trim()
            )
        } else {
            UpdateCheckResult.UpToDate(
                latestVersionCode = manifest.latestVersionCode,
                latestVersionName = name
            )
        }
    }

    fun check(currentVersionCode: Int, rawJson: String?): UpdateCheckResult {
        val manifest = parseManifest(rawJson) ?: return UpdateCheckResult.Failed(INVALID_MANIFEST_MESSAGE)
        return compare(currentVersionCode, manifest)
    }

    /** 拉取版本清单并比对；拉取过程抛出的网络 / 解析异常统一转为友好失败结果，绝不向调用方抛出 */
    fun checkWithFetch(currentVersionCode: Int, fetch: () -> String?): UpdateCheckResult {
        val raw = try {
            fetch()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return UpdateCheckResult.Failed(NETWORK_FAILURE_MESSAGE)
        }
        return check(currentVersionCode, raw)
    }
}
