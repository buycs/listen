package com.xunting.sync

import androidx.room.withTransaction
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class OpenListBootstrapAuth(
    val token: String,
    val username: String,
    val password: String
)

/**
 * 本机 OpenList 冷启动自举与凭据托管协调器：
 * - 自动等待 127.0.0.1:5244 就绪（必要时静默拉起内嵌服务）；
 * - 全新空库（OpenList v4.2.10 无管理员）优先走 /api/public/init/setup 创建 admin，
 *   再重启进程、验证 /api/auth/login 与 WebDAV OPTIONS 200，最后事务绑定本机 WebDAV 源；
 * - 老用户仅复用既有本机凭据，不覆盖已配密码/挂载；遇到 HTTP 429 立即熔断停止重试；
 * - Mutex 串行化启动自举、设置页刷新与挂载认证，避免首次初始化并发竞态。
 */
class OpenListBootstrapManager(
    private val preferences: XuntingPreferences,
    private val database: XuntingDatabase,
    private val processManager: OpenListProcessManager,
    private val apiClient: OpenListLocalApiClient,
    private val webDavClient: WebDavClient
) {
    private val authMutex = Mutex()

    @Volatile
    private var rateLimitedRecoveryEpoch: Long = -1L

    /** 托管管理员 Token 缓存：同一 OpenList 进程代际内复用，仅在 401/失效时串行刷新一次 */
    @Volatile
    private var cachedAuth: OpenListBootstrapAuth? = null

    @Volatile
    private var cachedAuthEpoch: Long = Long.MIN_VALUE

    private val directoryCacheBypass = OpenListDirectoryCacheBypass(
        isServiceReady = { isLocalOpenListServiceReady() },
        cachedTokenProvider = { currentCachedAuth()?.token },
        tokenRefresher = { failedToken -> refreshAuthAfterUnauthorized(failedToken).map { it.token } },
        refreshCall = { token, fsPath -> apiClient.listFsDirectory(token, fsPath, refresh = true) },
        onLog = { message -> runCatching { android.util.Log.i("OpenListBypass", message) } }
    )

    private fun currentCachedAuth(): OpenListBootstrapAuth? {
        val auth = cachedAuth ?: return null
        if (cachedAuthEpoch != processManager.recoveryEpoch) {
            cachedAuth = null
            return null
        }
        return auth
    }

    private fun rememberAuth(auth: OpenListBootstrapAuth) {
        cachedAuth = auth
        cachedAuthEpoch = processManager.recoveryEpoch
    }

    private fun isLocalOpenListServiceReady(): Boolean =
        processManager.isAliveNow() && processManager.state.value.phase == OpenListPhase.RUNNING

    private suspend fun refreshAuthAfterUnauthorized(failedToken: String): Result<OpenListBootstrapAuth> =
        authMutex.withLock {
            val current = currentCachedAuth()
            if (current != null && current.token != failedToken) {
                return@withLock Result.success(current)
            }
            cachedAuth = null
            authenticateLocked().onSuccess { rememberAuth(it) }
        }

    /** 显式手动刷新网盘目录时穿透本机 OpenList 30 分钟目录缓存（仅本机托管源生效） */
    suspend fun refreshDirectoryCache(
        source: com.xunting.data.db.CloudSourceEntity,
        remotePath: String
    ): Result<Unit> = directoryCacheBypass.refresh(source.baseUrl, remotePath)

    /** 同一 OpenList 进程代际内 429 熔断；一键重启/新进程拉起后 recoveryEpoch 变化自动解除 */
    fun isRateLimitCircuitOpen(): Boolean =
        rateLimitedRecoveryEpoch >= 0L && rateLimitedRecoveryEpoch == processManager.recoveryEpoch

    private fun tripRateLimitCircuit() {
        rateLimitedRecoveryEpoch = processManager.recoveryEpoch
    }

    /** 供后台巡检等旁路调用：发现 429 时立即打开同一进程代际熔断，避免继续重试撞限流 */
    fun noteRateLimitObserved(err: Throwable?): Boolean {
        if (!OpenListBootstrapPolicy.isRateLimitError(err)) return false
        tripRateLimitCircuit()
        return true
    }

    suspend fun markFreshDataDirPendingIfNeeded() {
        if (!processManager.isFreshOpenListDataDirAtLaunch) return
        runCatching { preferences.markOpenListBootstrapPending() }
    }

    /** 应用启动后的后台预自举：失败只记录结果，不删除/覆盖任何已有配置 */
    suspend fun ensureInitialized(): Result<OpenListBootstrapAuth> =
        authMutex.withLock { authenticateLocked() }.onSuccess { rememberAuth(it) }

    suspend fun authenticate(): Result<OpenListBootstrapAuth> =
        authMutex.withLock { authenticateLocked() }.onSuccess { rememberAuth(it) }

    /** 优先复用同进程代际缓存的管理员 Token，避免反复登录触发 HTTP 429 限流 */
    suspend fun getOrAuthenticateToken(): Result<OpenListBootstrapAuth> {
        currentCachedAuth()?.let { return Result.success(it) }
        return authenticate()
    }

    /** 仅查询本机 OpenList 当前存储挂载数量（用于区分根目录 500 是否为「未挂载任何网盘」）；失败返回 null */
    suspend fun queryLocalStorageCount(): Int? {
        if (isRateLimitCircuitOpen() || !isLocalOpenListServiceReady()) return null
        return runCatching {
            val auth = getOrAuthenticateToken().getOrNull() ?: return@runCatching null
            apiClient.listStorages(auth.token).getOrNull()?.size
        }.getOrNull()
    }

    private suspend fun authenticateLocked(): Result<OpenListBootstrapAuth> {
        if (isRateLimitCircuitOpen()) {
            return Result.failure(IllegalStateException(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE))
        }
        if (!awaitLocalOpenListReady()) {
            return Result.failure(
                IllegalStateException("本地 OpenList 服务未就绪，请等待启动完成或点击「重启」后重试")
            )
        }
        val existingSources = database.cloudSourceDao().getAll()
        val storedPwd = preferences.getSettings().openListAdminPassword
        val pending = runCatching { preferences.isOpenListBootstrapPending() }.getOrDefault(false)
        val plan = OpenListBootstrapPolicy.buildPlan(
            existingSources = existingSources,
            storedAdminPassword = storedPwd,
            bootstrapPending = pending,
            freshOpenListDataDir = processManager.isFreshOpenListDataDirAtLaunch
        )

        var lastError: Throwable? = null
        for (candidate in plan.candidates) {
            val loginRes = loginLocalOpenListWithRetry(candidate.username, candidate.password)
            if (loginRes.isSuccess) {
                persistLocalCredentialsTransaction(candidate.username, candidate.password)
                return Result.success(
                    OpenListBootstrapAuth(
                        token = loginRes.getOrThrow(),
                        username = candidate.username,
                        password = candidate.password
                    )
                )
            }
            lastError = loginRes.exceptionOrNull()
            if (OpenListBootstrapPolicy.isRateLimitError(lastError)) {
                tripRateLimitCircuit()
                return Result.failure(IllegalStateException(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE))
            }
        }

        if (plan.canAutoProvisionAdminPassword) {
            val autoPwd = preferences.ensureOpenListAdminPassword()
            val provisionRes = provisionFreshAdmin(autoPwd)
            if (provisionRes.isFailure) {
                val err = provisionRes.exceptionOrNull()
                if (OpenListBootstrapPolicy.isRateLimitError(err)) {
                    tripRateLimitCircuit()
                    return Result.failure(IllegalStateException(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE))
                }
                return Result.failure(
                    IllegalStateException(
                        "本地 OpenList 首次初始化失败${err?.message?.takeIf { it.isNotBlank() }?.let { "：$it" } ?: ""}，请点击「重启」后重试"
                    )
                )
            }
            if (!restartAndAwaitReady()) {
                return Result.failure(
                    IllegalStateException("本地 OpenList 首次初始化后重启失败，请点击「重启」后重试")
                )
            }
            val loginRes = loginLocalOpenListWithRetry(
                OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME,
                autoPwd
            )
            if (loginRes.isFailure) {
                val err = loginRes.exceptionOrNull()
                if (OpenListBootstrapPolicy.isRateLimitError(err)) {
                    tripRateLimitCircuit()
                    return Result.failure(IllegalStateException(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE))
                }
                return Result.failure(
                    IllegalStateException(
                        "本地 OpenList 首次初始化后登录验证失败：${err?.message ?: "请重试"}"
                    )
                )
            }
            val binding = OpenListBootstrapPolicy.planLocalSourceBinding(
                database.cloudSourceDao().getAll(),
                OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME,
                autoPwd
            )
            val webdavRes = webDavClient.verifyAccess(binding.source)
            if (webdavRes.isFailure) {
                val err = webdavRes.exceptionOrNull()
                if (OpenListBootstrapPolicy.isRateLimitError(err)) {
                    tripRateLimitCircuit()
                    return Result.failure(IllegalStateException(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE))
                }
                return Result.failure(
                    IllegalStateException("本地 OpenList WebDAV 认证校验失败：${err?.message ?: "请重试"}")
                )
            }
            persistLocalCredentialsTransaction(
                OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME,
                autoPwd
            )
            return Result.success(
                OpenListBootstrapAuth(
                    token = loginRes.getOrThrow(),
                    username = OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME,
                    password = autoPwd
                )
            )
        }

        val protectedExistingConfig = existingSources.isNotEmpty() || storedPwd.isNotBlank()
        return Result.failure(
            IllegalStateException(
                if (protectedExistingConfig) {
                    "检测到已有 OpenList 配置但当前管理员凭据无法登录；为避免覆盖已有密码，未自动重置。请在「OpenList 与 WebDAV」填写原管理员账号密码后重试"
                } else {
                    "无法自动登录本地 OpenList（请先确认 OpenList 运行中，或在下方「OpenList 与 WebDAV」核对管理员密码）"
                }
            )
        )
    }

    /**
     * 全新空库首次设密：
     * 1) OpenList v4.2.10 空库无 admin 用户，admin set 会失败，必须优先调用 /api/public/init/setup；
     * 2) 旧版/已存在 admin 用户时回退调用 CLI admin set 更新密码。
     */
    private suspend fun provisionFreshAdmin(autoPwd: String): Result<Unit> {
        val statusRes = apiClient.initStatus()
        val initialized = statusRes.getOrNull()
        if (statusRes.isFailure && OpenListBootstrapPolicy.isRateLimitError(statusRes.exceptionOrNull())) {
            return Result.failure(statusRes.exceptionOrNull()!!)
        }
        if (initialized == false) {
            val setupRes = apiClient.setupInitialAdmin(
                OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME,
                autoPwd
            )
            if (setupRes.isSuccess) return Result.success(Unit)
            val err = setupRes.exceptionOrNull()
            if (OpenListBootstrapPolicy.isRateLimitError(err)) return Result.failure(err!!)
            // 初始化接口失败（如并发已被创建/旧接口差异）时回退 admin set 兜底
        }
        var lastError: Throwable? = null
        repeat(OpenListBootstrapPolicy.ADMIN_SET_MAX_ATTEMPTS) { attempt ->
            if (processManager.trySetAdminPassword(autoPwd)) {
                return Result.success(Unit)
            }
            lastError = IllegalStateException("OpenList admin set 执行失败")
            if (attempt < OpenListBootstrapPolicy.ADMIN_SET_MAX_ATTEMPTS - 1) {
                delay(OpenListBootstrapPolicy.ADMIN_SET_RETRY_DELAY_MS)
            }
        }
        return Result.failure(lastError ?: IllegalStateException("OpenList 首次管理员初始化失败"))
    }

    suspend fun restartAndAwaitReady(timeoutMs: Long = 20_000L): Boolean {
        val beforeEpoch = processManager.recoveryEpoch
        processManager.restart()
        var waitedMs = 0L
        while (waitedMs <= timeoutMs) {
            val state = processManager.state.value
            if (processManager.recoveryEpoch > beforeEpoch &&
                processManager.isAliveNow() &&
                state.phase == OpenListPhase.RUNNING
            ) {
                return true
            }
            delay(250L)
            waitedMs += 250L
        }
        return false
    }

    /**
     * 高级设置中修改/重置本机 OpenList 管理员密码：
     * admin set + 重启进程（清缓存/限流）→ 新密码登录验证 → WebDAV OPTIONS 200 验证 → 同步 DataStore 与本机 WebDAV 源。
     */
    suspend fun updateLocalAdminPassword(newPassword: String): Result<Unit> = authMutex.withLock {
        val clean = newPassword.trim()
        if (clean.length < 4) {
            return@withLock Result.failure(IllegalStateException("OpenList 管理员密码至少需要 4 位"))
        }
        if (!awaitLocalOpenListReady()) {
            return@withLock Result.failure(
                IllegalStateException("本地 OpenList 服务未就绪，请点击「重启」后重试")
            )
        }
        var setOk = false
        for (attempt in 0 until OpenListBootstrapPolicy.ADMIN_SET_MAX_ATTEMPTS) {
            if (processManager.trySetAdminPassword(clean)) {
                setOk = true
                break
            }
            if (attempt < OpenListBootstrapPolicy.ADMIN_SET_MAX_ATTEMPTS - 1) {
                delay(OpenListBootstrapPolicy.ADMIN_SET_RETRY_DELAY_MS)
            }
        }
        if (!setOk) {
            return@withLock Result.failure(
                IllegalStateException("同步本机 OpenList 管理员密码失败：admin set 未成功")
            )
        }
        if (!restartAndAwaitReady()) {
            return@withLock Result.failure(
                IllegalStateException("本机 OpenList 密码已写入但重启失败，请点击「重启」后重试")
            )
        }
        val loginRes = loginLocalOpenListWithRetry(OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME, clean)
        if (loginRes.isFailure) {
            val err = loginRes.exceptionOrNull()
            if (OpenListBootstrapPolicy.isRateLimitError(err)) tripRateLimitCircuit()
            return@withLock Result.failure(
                IllegalStateException("新密码登录验证失败：${err?.message ?: "请重试"}")
            )
        }
        rememberAuth(
            OpenListBootstrapAuth(
                token = loginRes.getOrThrow(),
                username = OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME,
                password = clean
            )
        )
        val binding = OpenListBootstrapPolicy.planLocalSourceBinding(
            database.cloudSourceDao().getAll(),
            OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME,
            clean
        )
        val webdavRes = webDavClient.verifyAccess(binding.source)
        if (webdavRes.isFailure) {
            val err = webdavRes.exceptionOrNull()
            if (OpenListBootstrapPolicy.isRateLimitError(err)) tripRateLimitCircuit()
            return@withLock Result.failure(
                IllegalStateException("WebDAV 新密码校验失败：${err?.message ?: "请重试"}")
            )
        }
        persistLocalCredentialsTransaction(OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME, clean)
        Result.success(Unit)
    }

    suspend fun resetLocalAdminPassword(): Result<String> {
        val newPassword = OpenListBootstrapPolicy.generateManagedPassword()
        return updateLocalAdminPassword(newPassword).map { newPassword }
    }

    /** 等待内嵌 OpenList 真正监听就绪，避免刚拉起服务就调用管理 API 导致连接失败 */
    suspend fun awaitLocalOpenListReady(timeoutMs: Long = 10_000L): Boolean {
        if (processManager.isAliveNow() && processManager.state.value.phase == OpenListPhase.RUNNING) {
            return true
        }
        processManager.ensureStarted()
        var waitedMs = 0L
        while (waitedMs <= timeoutMs) {
            val state = processManager.state.value
            if (processManager.isAliveNow() && state.phase == OpenListPhase.RUNNING) return true
            if (waitedMs >= 900L && !processManager.isAliveNow() && state.phase == OpenListPhase.MISSING_BINARY) {
                return false
            }
            delay(300L)
            waitedMs += 300L
        }
        return processManager.isAliveNow() && processManager.state.value.phase == OpenListPhase.RUNNING
    }

    private suspend fun loginLocalOpenListWithRetry(
        username: String,
        password: String,
        attempts: Int = OpenListBootstrapPolicy.LOGIN_RETRY_ATTEMPTS
    ): Result<String> {
        var lastError: Throwable? = null
        for (attempt in 0 until attempts) {
            val res = apiClient.login(username, password)
            if (res.isSuccess) return res
            val err = res.exceptionOrNull()
            lastError = err
            // 401 账号密码错误 / 429 已触发限流：立即停止重试，避免扩大锁定
            if (err is OpenListApiException && (err.httpCode == 401 || err.httpCode == 429)) return res
            if (OpenListBootstrapPolicy.isRateLimitError(err)) return res
            if (attempt < attempts - 1) delay(OpenListBootstrapPolicy.LOGIN_RETRY_DELAY_MS)
        }
        return Result.failure(lastError ?: IllegalStateException("本地 OpenList 登录失败"))
    }

    private suspend fun persistLocalCredentialsTransaction(username: String, password: String) {
        database.withTransaction {
            val existingSources = database.cloudSourceDao().getAll()
            val binding = OpenListBootstrapPolicy.planLocalSourceBinding(existingSources, username, password)
            if (binding.isNew) {
                database.cloudSourceDao().insert(binding.source)
            } else {
                database.cloudSourceDao().update(binding.source)
            }
        }
        preferences.saveOpenListAdminPassword(password)
        runCatching { preferences.clearOpenListBootstrapPending() }
    }
}
