package com.xunting.sync

import android.content.Context
import android.util.Log
import com.xunting.BuildConfig
import com.xunting.diagnostics.DiagnosticsSanitizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * OpenList 回环绑定配置守卫（纯 JVM 可测）：
 * - OpenList 默认监听 `0.0.0.0:5244`，存在暴露管理端口到局域网的风险；
 * - 启动子进程前强制确保 `filesDir/openlist/config.json` 中 `scheme.address` 为 `127.0.0.1`；
 * - 既有合法配置仅改写 `scheme.address`，完整保留其余全部键值；文件缺失或损坏时原子重写为安全默认配置。
 */
object OpenListLoopbackConfig {
    private const val CONFIG_FILE_NAME = "config.json"
    private const val TEMP_SUFFIX = ".tmp"

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    /** 判断数据目录除预写 config.json* 外是否尚无真实运行数据文件 */
    fun isFreshDataDir(dataDir: File): Boolean {
        if (!dataDir.exists()) return true
        val entries = dataDir.listFiles() ?: return true
        return entries.none { file ->
            val name = file.name
            name != CONFIG_FILE_NAME && name != "$CONFIG_FILE_NAME$TEMP_SUFFIX"
        }
    }

    /** 确保 config.json 中 scheme.address 显式绑定到回环地址 */
    fun ensureLoopbackBindConfig(
        dataDir: File,
        host: String = OpenListProcessManager.DEFAULT_HOST,
        port: Int = OpenListProcessManager.DEFAULT_PORT
    ): File {
        dataDir.mkdirs()
        val configFile = File(dataDir, CONFIG_FILE_NAME)
        val existingObj = if (configFile.isFile) {
            runCatching {
                val raw = configFile.readText(Charsets.UTF_8).removePrefix("\uFEFF").trim()
                if (raw.isNotEmpty()) json.parseToJsonElement(raw) as? JsonObject else null
            }.getOrNull()
        } else {
            null
        }

        val existingScheme = existingObj?.get("scheme") as? JsonObject
        val currentAddr = (existingScheme?.get("address") as? JsonPrimitive)?.contentOrNull
        val currentPort = (existingScheme?.get("http_port") as? JsonPrimitive)?.intOrNull
        if (existingObj != null && currentAddr == host && currentPort != null && currentPort > 0) {
            return configFile
        }

        val nextScheme = buildJsonObject {
            existingScheme?.forEach { (k, v) ->
                if (k != "address") put(k, v)
            }
            put("address", JsonPrimitive(host))
            if (currentPort == null || currentPort <= 0) {
                put("http_port", JsonPrimitive(port))
            }
        }
        val nextRoot = buildJsonObject {
            existingObj?.forEach { (k, v) ->
                if (k != "scheme") put(k, v)
            }
            put("scheme", nextScheme)
        }

        val tempFile = File(dataDir, "$CONFIG_FILE_NAME$TEMP_SUFFIX")
        tempFile.writeText(json.encodeToString(JsonObject.serializer(), nextRoot), Charsets.UTF_8)
        if (!tempFile.renameTo(configFile)) {
            configFile.writeText(json.encodeToString(JsonObject.serializer(), nextRoot), Charsets.UTF_8)
            runCatching { tempFile.delete() }
        }
        return configFile
    }
}

enum class OpenListPhase {
    STOPPED,
    STARTING,
    RUNNING,
    MISSING_BINARY,
    ERROR
}

data class OpenListProcessState(
    val phase: OpenListPhase = OpenListPhase.STOPPED,
    val alive: Boolean = false,
    val message: String = "未启动",
    val adminUrl: String = "http://127.0.0.1:5244",
    val binaryFound: Boolean = false,
    val retryCount: Int = 0,
    val initialPasswordHint: String? = null
)

/**
 * 单 APK 内嵌 OpenList 二进制自启与守护管理器：
 * - 从 nativeLibraryDir 加载 libopenlist.so（依赖 extractNativeLibs="true"）
 * - 数据目录固定于应用私有目录 filesDir/openlist，避开外部存储权限限制
 * - 后台运行 `libopenlist.so server --data <dataDir>` 监听 127.0.0.1:5244
 * - 内置心跳检查（探测 127.0.0.1:5244）与异常退出指数退避自动重启
 * - 应用退出时优雅 destroy() 子进程
 */
class OpenListProcessManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onAliveChanged: (Boolean) -> Unit = {}
) {
    companion object {
        private const val TAG = "OpenListProcessManager"
        private const val BINARY_NAME = "libopenlist.so"
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 5244
        const val ADMIN_URL = "http://127.0.0.1:5244"

        private val RETRY_BACKOFF_MS = longArrayOf(3_000L, 6_000L, 12_000L, 24_000L, 60_000L)
        private const val MAX_CONSECUTIVE_RETRIES = 5
        private const val HEARTBEAT_INTERVAL_MS = 10_000L
    }

    /**
     * 在内部目录创建/服务器启动前记录：本次启动是否属于 OpenList 数据目录首次为空。
     * 用于全新安装首次密码托管；老用户已有数据目录时绝不擅自覆盖其管理员密码。
     */
    val isFreshOpenListDataDirAtLaunch: Boolean = runCatching {
        val dir = File(context.filesDir, "openlist")
        OpenListLoopbackConfig.isFreshDataDir(dir)
    }.getOrDefault(false)

    private val _state = MutableStateFlow(inspectInitialState())
    val state: StateFlow<OpenListProcessState> = _state.asStateFlow()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var manuallyStopped: Boolean = false

    /** 进程重启/新进程拉起代际：用于重置 429 限流熔断并确认重启后已换成新进程 */
    @Volatile
    var recoveryEpoch: Long = 0L
        private set

    @Volatile
    private var cachedPasswordHint: String? = null

    private var supervisorJob: Job? = null
    private var logReaderJob: Job? = null

    init {
        // 进程彻底退出时优雅关闭 OpenList 子进程
        runCatching {
            Runtime.getRuntime().addShutdownHook(Thread {
                destroyProcessSync()
            })
        }
    }

    fun getBinaryFile(): File = File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)

    fun getDataDir(): File = File(context.filesDir, "openlist").apply { mkdirs() }

    /**
     * 通过内嵌二进制执行 `admin set <password> --data <dataDir>` 设定本地管理员密码。
     * 仅在未配置已有 WebDAV 密码或登录失败需要自动修复时调用，不破坏已有配置。
     */
    fun trySetAdminPassword(password: String): Boolean {
        val binFile = getBinaryFile()
        if (!binFile.exists() || password.isBlank()) return false
        return runCatching {
            val dataDir = getDataDir()
            if (!binFile.canExecute()) runCatching { binFile.setExecutable(true) }
            val pb = ProcessBuilder(
                binFile.absolutePath,
                "admin",
                "set",
                password,
                "--data",
                dataDir.absolutePath
            ).apply {
                directory(dataDir)
                redirectErrorStream(true)
            }
            val p = pb.start()
            val output = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText() }
            val finished = p.waitFor(8, TimeUnit.SECONDS)
            val exit = if (finished) p.exitValue() else -1
            if (!finished) runCatching { p.destroyForcibly() }
            // 严禁打印 output 回显口令，仅依据 OpenList 官方 CLI 成功/失败文案与退出码判定
            val success = finished && OpenListBootstrapPolicy.isAdminSetOutputSuccessful(exit, output)
            Log.i(TAG, "admin set 执行完成: exit=$exit success=$success")
            success
        }.onFailure { e ->
            Log.w(TAG, "执行 libopenlist.so admin set 失败", e)
        }.getOrDefault(false)
    }

    /**
     * 供 DeviceTelemetryBuilder 直接读取真实存活状态
     */
    fun isAliveNow(): Boolean = _state.value.alive

    /**
     * 启动并守护内嵌 OpenList 进程（幂等调用，供 Application 与前台播放服务随启）
     */
    @Synchronized
    fun ensureStarted() {
        manuallyStopped = false
        if (supervisorJob?.isActive == true) {
            return
        }
        supervisorJob = scope.launch(Dispatchers.IO) {
            runSupervisorLoop()
        }
    }

    /**
     * 一键手动重启 OpenList（清零退避计数）
     */
    fun restart() {
        manuallyStopped = false
        supervisorJob?.cancel()
        recoveryEpoch += 1L
        publishState(
            OpenListProcessState(
                phase = OpenListPhase.STARTING,
                alive = false,
                message = "正在重启内嵌 OpenList...",
                binaryFound = getBinaryFile().exists(),
                initialPasswordHint = cachedPasswordHint
            )
        )
        supervisorJob = scope.launch(Dispatchers.IO) {
            destroyProcessSync()
            delay(400L)
            runSupervisorLoop()
        }
    }

    /**
     * 优雅停止 OpenList 子进程
     */
    fun stopGracefully() {
        manuallyStopped = true
        supervisorJob?.cancel()
        supervisorJob = null
        scope.launch(Dispatchers.IO) {
            destroyProcessSync()
            publishState(
                OpenListProcessState(
                    phase = OpenListPhase.STOPPED,
                    alive = false,
                    message = "已手动停止",
                    binaryFound = getBinaryFile().exists(),
                    initialPasswordHint = cachedPasswordHint
                )
            )
        }
    }

    private suspend fun runSupervisorLoop() {
        val binFile = getBinaryFile()
        if (!binFile.exists()) {
            // 兼容：若用户本机恰好独立运行着其他 OpenList 实例（5244 已通），也友好识别
            val externalAlive = probePortOpen()
            publishState(
                OpenListProcessState(
                    phase = if (externalAlive) OpenListPhase.RUNNING else OpenListPhase.MISSING_BINARY,
                    alive = externalAlive,
                    message = if (externalAlive) {
                        "检测到外部 OpenList 正在 5244 端口运行（当前安装包未内置 OpenList）"
                    } else {
                        "当前安装包未内置 OpenList（请参考 README 放置对应 ABI 的 openlist 二进制后重新打包）"
                    },
                    binaryFound = false,
                    initialPasswordHint = cachedPasswordHint
                )
            )
            // 即使未内置二进制，也低频探测一次外部 5244 端口，避免误报
            while (scope.isActive && !manuallyStopped) {
                delay(15_000L)
                val nowExternal = probePortOpen()
                if (nowExternal != _state.value.alive) {
                    publishState(
                        _state.value.copy(
                            phase = if (nowExternal) OpenListPhase.RUNNING else OpenListPhase.MISSING_BINARY,
                            alive = nowExternal,
                            message = if (nowExternal) "检测到外部 OpenList 运行中 (5244)" else "当前安装包未内置 OpenList"
                        )
                    )
                }
            }
            return
        }

        var consecutiveFailures = 0

        while (scope.isActive && !manuallyStopped) {
            // 如果 5244 端口已存活且当前子进程也在跑，继续心跳守护
            val existingProc = process
            if (existingProc != null && existingProc.isAlive && probePortOpen()) {
                if (!_state.value.alive || _state.value.phase != OpenListPhase.RUNNING) {
                    publishState(
                        OpenListProcessState(
                            phase = OpenListPhase.RUNNING,
                            alive = true,
                            message = "运行中（127.0.0.1:$DEFAULT_PORT）",
                            binaryFound = true,
                            retryCount = 0,
                            initialPasswordHint = cachedPasswordHint
                        )
                    )
                }
                delay(HEARTBEAT_INTERVAL_MS)
                continue
            }

            // 如果端口被外部进程占着且我们没拉起过子进程，直接视为已就绪
            if (existingProc == null && probePortOpen()) {
                publishState(
                    OpenListProcessState(
                        phase = OpenListPhase.RUNNING,
                        alive = true,
                        message = "5244 端口服务已就绪",
                        binaryFound = true,
                        initialPasswordHint = cachedPasswordHint
                    )
                )
                delay(HEARTBEAT_INTERVAL_MS)
                continue
            }

            // 拉起内嵌 libopenlist.so 进程
            destroyProcessSync()
            publishState(
                OpenListProcessState(
                    phase = OpenListPhase.STARTING,
                    alive = false,
                    message = if (consecutiveFailures == 0) "正在启动内嵌 OpenList..." else "正在重启 OpenList（第 $consecutiveFailures 次）...",
                    binaryFound = true,
                    retryCount = consecutiveFailures,
                    initialPasswordHint = cachedPasswordHint
                )
            )

            val startedAtMs = System.currentTimeMillis()
            val launchOk = launchBinaryProcess(binFile)
            if (!launchOk) {
                consecutiveFailures++
                if (consecutiveFailures >= MAX_CONSECUTIVE_RETRIES) {
                    publishState(
                        OpenListProcessState(
                            phase = OpenListPhase.ERROR,
                            alive = false,
                            message = "连续启动失败 $MAX_CONSECUTIVE_RETRIES 次，已停止自动重试（请点击手动重启）",
                            binaryFound = true,
                            retryCount = consecutiveFailures,
                            initialPasswordHint = cachedPasswordHint
                        )
                    )
                    return
                }
                val waitMs = RETRY_BACKOFF_MS[(consecutiveFailures - 1).coerceAtMost(RETRY_BACKOFF_MS.lastIndex)]
                publishState(
                    OpenListProcessState(
                        phase = OpenListPhase.ERROR,
                        alive = false,
                        message = "启动失败，${waitMs / 1000}秒后自动重试 ($consecutiveFailures/$MAX_CONSECUTIVE_RETRIES)",
                        binaryFound = true,
                        retryCount = consecutiveFailures,
                        initialPasswordHint = cachedPasswordHint
                    )
                )
                delay(waitMs)
                continue
            }

            // 等待最多 12 秒直到 127.0.0.1:5244 监听就绪
            var portReady = false
            for (i in 0 until 24) {
                if (manuallyStopped || !scope.isActive) break
                val p = process
                if (p == null || !p.isAlive) break
                if (probePortOpen()) {
                    portReady = true
                    break
                }
                delay(500L)
            }

            if (portReady) {
                publishState(
                    OpenListProcessState(
                        phase = OpenListPhase.RUNNING,
                        alive = true,
                        message = "运行中（127.0.0.1:$DEFAULT_PORT）",
                        binaryFound = true,
                        retryCount = 0,
                        initialPasswordHint = cachedPasswordHint
                    )
                )

                // 心跳守护循环
                while (scope.isActive && !manuallyStopped) {
                    delay(HEARTBEAT_INTERVAL_MS)
                    val p = process
                    val alive = p != null && p.isAlive && probePortOpen()
                    if (!alive) {
                        Log.w(TAG, "心跳检测到 OpenList 进程异常退出，准备退避重启")
                        break
                    }
                    // 稳定运行超过 30 秒则重置连续失败计数
                    if (consecutiveFailures > 0 && System.currentTimeMillis() - startedAtMs > 30_000L) {
                        consecutiveFailures = 0
                    }
                }
            }

            if (manuallyStopped || !scope.isActive) break

            // 异常退出：执行退避重启保护
            consecutiveFailures++
            if (consecutiveFailures >= MAX_CONSECUTIVE_RETRIES) {
                publishState(
                    OpenListProcessState(
                        phase = OpenListPhase.ERROR,
                        alive = false,
                        message = "OpenList 异常退出达上限 ($MAX_CONSECUTIVE_RETRIES 次)，请点击「重启」",
                        binaryFound = true,
                        retryCount = consecutiveFailures,
                        initialPasswordHint = cachedPasswordHint
                    )
                )
                return
            }
            val waitMs = RETRY_BACKOFF_MS[(consecutiveFailures - 1).coerceAtMost(RETRY_BACKOFF_MS.lastIndex)]
            publishState(
                OpenListProcessState(
                    phase = OpenListPhase.STOPPED,
                    alive = false,
                    message = "进程异常退出，${waitMs / 1000}秒后自动拉起 ($consecutiveFailures/$MAX_CONSECUTIVE_RETRIES)",
                    binaryFound = true,
                    retryCount = consecutiveFailures,
                    initialPasswordHint = cachedPasswordHint
                )
            )
            delay(waitMs)
        }
    }

    private fun launchBinaryProcess(binFile: File): Boolean {
        return try {
            val dataDir = getDataDir()
            runCatching {
                OpenListLoopbackConfig.ensureLoopbackBindConfig(
                    dataDir = dataDir,
                    host = DEFAULT_HOST,
                    port = DEFAULT_PORT
                )
            }.onFailure { err ->
                Log.w(TAG, "写入 OpenList 回环绑定配置失败，继续尝试启动", err)
            }
            if (!binFile.canExecute()) {
                runCatching { binFile.setExecutable(true) }
            }
            val pb = ProcessBuilder(
                binFile.absolutePath,
                "server",
                "--data",
                dataDir.absolutePath
            ).apply {
                directory(dataDir)
                redirectErrorStream(true)
            }
            val proc = pb.start()
            process = proc
            recoveryEpoch += 1L
            startLogConsumer(proc)
            Log.i(TAG, "已拉起内嵌 OpenList 子进程: ${binFile.absolutePath} server --data ${dataDir.absolutePath}")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "拉起 libopenlist.so 失败", t)
            false
        }
    }

    /**
     * 持续消费子进程输出，防止管道阻塞，并自动提取首次生成的初始管理员密码提示
     */
    private fun startLogConsumer(proc: Process) {
        logReaderJob?.cancel()
        logReaderJob = scope.launch(Dispatchers.IO) {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        if (BuildConfig.DEBUG) {
                            Log.d(TAG, "[openlist] ${DiagnosticsSanitizer.maskCredentialPairs(line)}")
                        }
                        val lower = line.lowercase()
                        if (lower.contains("password") && (lower.contains("initial") || lower.contains("admin"))) {
                            // 不在状态中缓存任何含明文口令的原始行，仅记录安全状态提示
                            val safeHint = "已完成初始化，请使用应用自动管理的本地凭据"
                            if (cachedPasswordHint != safeHint) {
                                cachedPasswordHint = safeHint
                                publishState(_state.value.copy(initialPasswordHint = safeHint))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun destroyProcessSync() {
        logReaderJob?.cancel()
        logReaderJob = null
        val p = process
        process = null
        if (p != null) {
            runCatching {
                p.destroy()
                if (!p.waitFor(2, TimeUnit.SECONDS)) {
                    p.destroyForcibly()
                }
                Log.i(TAG, "已优雅关闭 OpenList 子进程")
            }
        }
    }

    private fun probePortOpen(): Boolean {
        return runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(DEFAULT_HOST, DEFAULT_PORT), 350)
                true
            }
        }.getOrDefault(false)
    }

    private fun inspectInitialState(): OpenListProcessState {
        val exists = getBinaryFile().exists()
        return OpenListProcessState(
            phase = if (exists) OpenListPhase.STOPPED else OpenListPhase.MISSING_BINARY,
            alive = false,
            message = if (exists) "准备启动内嵌 OpenList..." else "当前安装包未内置 OpenList",
            binaryFound = exists
        )
    }

    private fun publishState(newState: OpenListProcessState) {
        val prevAlive = _state.value.alive
        _state.value = newState
        if (prevAlive != newState.alive) {
            onAliveChanged(newState.alive)
        }
    }
}
