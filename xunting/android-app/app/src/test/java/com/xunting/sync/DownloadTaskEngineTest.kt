package com.xunting.sync

import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.DownloadTaskEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 下载任务引擎单测：原子落盘、强杀取消、30 秒停滞看门狗（测试注入短超时）、重试与清空。
 */
class DownloadTaskEngineTest {

    private class InMemoryDownloadTaskStore : DownloadTaskStore {
        private val lock = Any()
        private val tasks = LinkedHashMap<Long, DownloadTaskEntity>()
        private var nextId = 1L

        override suspend fun getAll(): List<DownloadTaskEntity> = synchronized(lock) {
            tasks.values.sortedBy { it.id }
        }

        override suspend fun getById(taskId: Long): DownloadTaskEntity? = synchronized(lock) { tasks[taskId] }

        override suspend fun getNextQueued(): DownloadTaskEntity? = synchronized(lock) {
            tasks.values
                .filter { it.status == DownloadStatus.QUEUED }
                .sortedWith(compareByDescending<DownloadTaskEntity> { it.priority }.thenBy { it.createdAt }.thenBy { it.id })
                .firstOrNull()
        }

        override suspend fun getQueuedTasks(): List<DownloadTaskEntity> = synchronized(lock) {
            tasks.values.filter { it.status == DownloadStatus.QUEUED }
        }

        override suspend fun insert(task: DownloadTaskEntity): Long = synchronized(lock) {
            val id = if (task.id > 0L) task.id else nextId++
            if (id >= nextId) nextId = id + 1
            tasks[id] = task.copy(id = id)
            id
        }

        override suspend fun update(task: DownloadTaskEntity) = synchronized(lock) {
            tasks[task.id] = task
        }

        override suspend fun deleteById(taskId: Long): Boolean = synchronized(lock) {
            tasks.remove(taskId) != null
        }

        override suspend fun deleteFinished(): Int = synchronized(lock) {
            val terminal = tasks.values.filter {
                it.status == DownloadStatus.COMPLETED ||
                    it.status == DownloadStatus.FAILED ||
                    it.status == DownloadStatus.CANCELLED
            }.map { it.id }
            terminal.forEach { tasks.remove(it) }
            terminal.size
        }

        override suspend fun deleteCancelled(): Int = synchronized(lock) {
            val cancelled = tasks.values.filter { it.status == DownloadStatus.CANCELLED }.map { it.id }
            cancelled.forEach { tasks.remove(it) }
            cancelled.size
        }

        override suspend fun resetInterruptedToQueued() = synchronized(lock) {
            tasks.replaceAll { _, task ->
                if (task.status == DownloadStatus.DOWNLOADING) task.copy(status = DownloadStatus.QUEUED) else task
            }
        }

        override suspend fun findActiveByTrackId(trackId: Long): DownloadTaskEntity? = synchronized(lock) {
            tasks.values.firstOrNull {
                it.trackId == trackId &&
                    (it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING)
            }
        }

        override suspend fun pauseAllActive(reason: String?, updatedAt: Long) = synchronized(lock) {
            tasks.replaceAll { _, task ->
                if (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.DOWNLOADING) {
                    task.copy(status = DownloadStatus.CANCELLED, errorMsg = reason, speedBytesPerSec = 0, updatedAt = updatedAt)
                } else task
            }
        }

        override suspend fun resumeAllPaused(updatedAt: Long) = synchronized(lock) {
            tasks.replaceAll { _, task ->
                if (task.status == DownloadStatus.CANCELLED && task.errorMsg == "用户暂停") {
                    task.copy(status = DownloadStatus.QUEUED, errorMsg = null, updatedAt = updatedAt)
                } else task
            }
        }

        override suspend fun retryAllFailed(updatedAt: Long) = synchronized(lock) {
            tasks.replaceAll { _, task ->
                if (task.status == DownloadStatus.FAILED) {
                    task.copy(status = DownloadStatus.QUEUED, retryCount = 0, errorMsg = null, updatedAt = updatedAt)
                } else task
            }
        }

        override suspend fun updateProgressWithSpeed(
            taskId: Long,
            downloadedBytes: Long,
            expectedSize: Long,
            speedBytesPerSec: Long,
            updatedAt: Long
        ) {
            synchronized(lock) {
                tasks[taskId]?.let {
                    tasks[taskId] = it.copy(
                        downloadedBytes = downloadedBytes,
                        expectedSize = expectedSize,
                        speedBytesPerSec = speedBytesPerSec,
                        updatedAt = updatedAt
                    )
                }
            }
        }
    }

    private class ByteReadSession(private val bytes: ByteArray) : DownloadSession {
        override val httpCode: Int = 200
        override val contentLength: Long = bytes.size.toLong()
        override fun inputStream(): InputStream = bytes.inputStream()
        override fun cancel() {}
        override fun close() {}
    }

    private class ErrorCodeSession(private val code: Int) : DownloadSession {
        override val httpCode: Int = code
        override val contentLength: Long = 0L
        override fun inputStream(): InputStream = ByteArray(0).inputStream()
        override fun cancel() {}
        override fun close() {}
    }

    /** 永远不返回字节的停滞流，只有 cancel/close 才能释放 read */
    private class BlockingSession(
        private val openedLatch: CountDownLatch? = null
    ) : DownloadSession {
        @Volatile var cancelCalled: Boolean = false
        private val release = CountDownLatch(1)
        override val httpCode: Int = 200
        override val contentLength: Long = 1024L
        private val stream = object : InputStream() {
            override fun read(): Int {
                openedLatch?.countDown()
                release.await(5, TimeUnit.SECONDS)
                throw IOException("stream cancelled")
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                openedLatch?.countDown()
                release.await(5, TimeUnit.SECONDS)
                throw IOException("stream cancelled")
            }
        }

        override fun inputStream(): InputStream = stream
        override fun cancel() {
            cancelCalled = true
            release.countDown()
        }
        override fun close() {
            release.countDown()
        }
    }

    private fun task(
        root: File,
        remotePath: String,
        trackId: Long = 1L,
        title: String = "测试音频"
    ): DownloadTaskEntity {
        val localTarget = File(root, remotePath.trimStart('/'))
        return DownloadTaskEntity(
            sourceId = 1L,
            trackId = trackId,
            title = title,
            remotePath = remotePath,
            localTargetPath = localTarget.absolutePath,
            expectedSize = 0L,
            priority = 0,
            status = DownloadStatus.QUEUED,
            totalFiles = 1,
            completedFiles = 0
        )
    }

    private fun newEngine(
        store: DownloadTaskStore,
        scope: CoroutineScope,
        root: File,
        transport: DownloadTransport,
        stallTimeoutMs: Long = 30_000L,
        maxRetries: Int = 3,
        onCompleted: suspend (DownloadTaskEntity, File) -> Unit = { _, _ -> }
    ) = DownloadTaskEngine(
        store = store,
        scope = scope,
        rootDirProvider = { root },
        sourceProvider = { DownloadSource("http://fake-openlist/dav", "Basic test") },
        transport = transport,
        onCompleted = onCompleted,
        stallTimeoutMs = stallTimeoutMs,
        watchdogPollMs = 20L,
        retryDelayMs = 10L,
        maxRetries = maxRetries,
        quarkThrottleMs = 0L
    )

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(15L)
        }
    }

    @Test
    fun `normal download writes xunting_part atomically then renames to final file`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-atomic").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val payload = ByteArray(32 * 1024) { (it % 251).toByte() }
            val store = InMemoryDownloadTaskStore()
            val openedUrl = StringBuilder()
            val completedCalls = AtomicInteger(0)
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { url, headers ->
                    openedUrl.append(url)
                    assertEquals("Basic test", headers["Authorization"])
                    ByteReadSession(payload)
                },
                onCompleted = { _, _ -> completedCalls.incrementAndGet() }
            )
            try {
                val id = engine.enqueue(task(root, "/baidu/A/01.mp3"))
                awaitUntil { store.getById(id)?.status == DownloadStatus.COMPLETED }
                val done = store.getById(id)!!
                val finalFile = File(done.localTargetPath)
                val tempFile = DownloadTaskEngine.tempFileFor(finalFile)
                assertTrue(finalFile.exists())
                assertArrayEquals(payload, finalFile.readBytes())
                assertFalse("正式文件完成后不得残留 .xunting_part", tempFile.exists())
                assertEquals(DownloadStatus.COMPLETED, done.status)
                assertEquals(1, done.completedFiles)
                assertEquals(1, done.totalFiles)
                assertEquals(payload.size.toLong(), done.downloadedBytes)
                assertEquals(payload.size.toLong(), done.expectedSize)
                assertEquals(0L, done.speedBytesPerSec)
                assertNull(done.errorMsg)
                assertTrue(done.updatedAt > 0L)
                assertEquals(1, completedCalls.get())
                assertTrue(openedUrl.toString().endsWith("/baidu/A/01.mp3"))
            } finally {
                engine.clearFinished()
            }
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `cancel active task immediately cancels session and deletes xunting_part`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-cancel").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val opened = CountDownLatch(1)
            val session = BlockingSession(opened)
            val doneTask = task(root, "/baidu/Done/cancel-keep.mp3", trackId = 40L, title = "已完成")
            val doneFile = File(doneTask.localTargetPath)
            doneFile.parentFile?.mkdirs()
            doneFile.writeBytes(ByteArray(1536) { 6 })
            val doneId = store.insert(doneTask.copy(status = DownloadStatus.COMPLETED, completedFiles = 1))
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { _, _ -> session }
            )
            val task = task(root, "/baidu/A/02.mp3")
            val finalFile = File(task.localTargetPath)
            val id = engine.enqueue(task)
            assertTrue("下载连接应已建立", opened.await(3, TimeUnit.SECONDS))
            awaitUntil { store.getById(id)?.status == DownloadStatus.DOWNLOADING }
            val tempFile = DownloadTaskEngine.tempFileFor(finalFile)
            awaitUntil { tempFile.exists() }

            val result = engine.cancelTask(id)
            assertTrue(result.cancelled)
            assertFalse(result.alreadyGone)
            assertTrue(session.cancelCalled)
            awaitUntil { store.getById(id) == null && !tempFile.exists() }
            assertFalse(tempFile.exists())
            assertFalse(finalFile.exists())
            assertTrue("终止后不得残留 CANCELLED 僵尸记录", store.getAll().none { it.status == DownloadStatus.CANCELLED })
            assertEquals("单条取消不得影响其他已完成记录", DownloadStatus.COMPLETED, store.getById(doneId)?.status)
            assertTrue("单条取消不得删除已完成的正式文件", doneFile.exists())
            assertEquals(1536, doneFile.length().toInt())
            // 幂等：重复取消已不存在的 taskId 直接成功
            val again = engine.cancelTask(id)
            assertFalse(again.cancelled)
            assertTrue(again.alreadyGone)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `stall watchdog fails timed out task and queue continues next task`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-stall").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val stallOpened = CountDownLatch(1)
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { url, _ ->
                    if (url.contains("stalled")) {
                        BlockingSession(stallOpened)
                    } else {
                        ByteReadSession(ByteArray(4096) { 7 })
                    }
                },
                stallTimeoutMs = 180L
            )
            val stalledId = engine.enqueue(task(root, "/baidu/stalled/01.mp3", trackId = 1L, title = "停滞"))
            val nextId = engine.enqueue(task(root, "/baidu/good/02.mp3", trackId = 2L, title = "后续"))
            assertTrue(stallOpened.await(3, TimeUnit.SECONDS))

            awaitUntil(8_000L) { store.getById(stalledId)?.status == DownloadStatus.FAILED }
            val failed = store.getById(stalledId)!!
            assertEquals("网络停滞超时", failed.errorMsg)
            assertFalse(DownloadTaskEngine.tempFileFor(File(failed.localTargetPath)).exists())

            awaitUntil(8_000L) { store.getById(nextId)?.status == DownloadStatus.COMPLETED }
            val completed = store.getById(nextId)!!
            assertEquals(DownloadStatus.COMPLETED, completed.status)
            assertTrue(File(completed.localTargetPath).exists())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `retry failed task and clear finished records works`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-retry").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val attempts = AtomicInteger(0)
            val failFirst = AtomicBoolean(true)
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { _, _ ->
                    if (failFirst.get()) {
                        attempts.incrementAndGet()
                        ErrorCodeSession(500)
                    } else {
                        ByteReadSession(ByteArray(2048) { 9 })
                    }
                },
                maxRetries = 1
            )
            val id = engine.enqueue(task(root, "/baidu/A/retry.mp3"))
            awaitUntil { store.getById(id)?.status == DownloadStatus.FAILED }
            assertTrue(store.getById(id)!!.errorMsg.orEmpty().contains("HTTP 500"))
            assertTrue(attempts.get() >= 1)

            failFirst.set(false)
            val retried = engine.retryTask(id)
            assertEquals(DownloadStatus.QUEUED, retried?.status)
            awaitUntil { store.getById(id)?.status == DownloadStatus.COMPLETED }
            assertTrue(File(store.getById(id)!!.localTargetPath).exists())

            // 直接注入 FAILED/CANCELLED 终态记录，验证一键清空终态（含已结束/失败/取消）
            store.insert(task(root, "/baidu/A/failed.mp3").copy(status = DownloadStatus.FAILED, errorMsg = "x"))
            store.insert(task(root, "/baidu/A/cancelled.mp3").copy(status = DownloadStatus.CANCELLED, errorMsg = "用户取消"))
            val cleared = engine.clearFinished()
            assertTrue(cleared >= 3)
            assertTrue(store.getAll().isEmpty())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `cancelAllActive cancels downloading and queued tasks and cleans all xunting_part`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-cancel-all").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val opened = CountDownLatch(1)
            val session = BlockingSession(opened)
            val openedCount = AtomicInteger(0)
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { url, _ ->
                    openedCount.incrementAndGet()
                    if (url.contains("queued")) ByteReadSession(ByteArray(1024) { 3 })
                    else session
                }
            )
            val activeTask = task(root, "/baidu/A/active.mp3", trackId = 1L, title = "下载中")
            val queuedTask = task(root, "/baidu/A/queued.mp3", trackId = 2L, title = "排队中")
            val completedTask = task(root, "/baidu/Done/ok.mp3", trackId = 3L, title = "已完成")
            val completedFile = File(completedTask.localTargetPath)
            completedFile.parentFile?.mkdirs()
            completedFile.writeBytes(ByteArray(2048) { 5 })
            val completedId = store.insert(
                completedTask.copy(
                    status = DownloadStatus.COMPLETED,
                    completedFiles = 1,
                    expectedSize = 2048L,
                    downloadedBytes = 2048L
                )
            )
            val failedId = store.insert(
                task(root, "/baidu/Failed/bad.mp3", trackId = 4L, title = "失败").copy(
                    status = DownloadStatus.FAILED,
                    errorMsg = "HTTP 500"
                )
            )
            val activeId = engine.enqueue(activeTask)
            val queuedId = engine.enqueue(queuedTask)
            assertTrue("下载连接应已建立", opened.await(3, TimeUnit.SECONDS))
            awaitUntil { store.getById(activeId)?.status == DownloadStatus.DOWNLOADING }
            val activeTemp = DownloadTaskEngine.tempFileFor(File(activeTask.localTargetPath))
            val queuedTemp = DownloadTaskEngine.tempFileFor(File(queuedTask.localTargetPath))
            awaitUntil { activeTemp.exists() }
            queuedTemp.parentFile?.mkdirs()
            queuedTemp.writeBytes(ByteArray(16))
            assertEquals(DownloadStatus.QUEUED, store.getById(queuedId)?.status)
            assertTrue(engine.activeRemotePaths().contains("/baidu/A/queued.mp3"))

            val cancelledCount = engine.cancelAllActive()
            assertEquals(2, cancelledCount)
            assertNull("下载中任务行应直接移除", store.getById(activeId))
            assertNull("排队中任务行应直接移除", store.getById(queuedId))
            assertTrue("不得残留 CANCELLED 僵尸行", store.getAll().none { it.status == DownloadStatus.CANCELLED })
            assertTrue("底层阻塞请求应被立即 cancel", session.cancelCalled)
            awaitUntil(3_000L) { !activeTemp.exists() && !queuedTemp.exists() }
            assertFalse(activeTemp.exists())
            assertFalse(queuedTemp.exists())
            val leftovers = root.walkTopDown().filter { it.isFile && it.name.endsWith(DownloadTaskEngine.TEMP_SUFFIX) }.toList()
            assertTrue("全部终止后不得残留 .xunting_part：$leftovers", leftovers.isEmpty())
            assertTrue(engine.activeRemotePaths().isEmpty())
            delay(150)
            assertEquals("排队任务不得在全部终止后继续启动下载", 1, openedCount.get())
            // 全部终止绝不影响已存在的 COMPLETED / FAILED 记录与完成文件
            assertEquals(DownloadStatus.COMPLETED, store.getById(completedId)?.status)
            assertEquals(DownloadStatus.FAILED, store.getById(failedId)?.status)
            assertTrue("已完成正式文件必须完好无损", completedFile.exists())
            assertEquals(2048, completedFile.length().toInt())
            // 幂等：无可终止任务时返回 0
            assertEquals(0, engine.cancelAllActive())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `cancel and delete are idempotent and delete never removes completed local file`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-idempotent").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { _, _ -> ErrorCodeSession(500) }
            )
            // 不存在 taskId：cancel / delete 均幂等成功
            val cancelMissing = engine.cancelTask(9999L)
            assertFalse(cancelMissing.cancelled)
            assertTrue(cancelMissing.alreadyGone)
            val deleteMissing = engine.deleteTask(9999L)
            assertFalse(deleteMissing.deleted)
            assertTrue(deleteMissing.alreadyGone)
            assertFalse(deleteMissing.activeCancelled)

            // 已完成记录：取消为非活动态幂等成功且保留记录；移除只删记录，正式文件完好
            val completedTask = task(root, "/baidu/Done/keep.mp3", trackId = 5L, title = "保留文件")
            val completedFile = File(completedTask.localTargetPath)
            completedFile.parentFile?.mkdirs()
            val payload = ByteArray(4096) { (it % 17).toByte() }
            completedFile.writeBytes(payload)
            val completedId = store.insert(
                completedTask.copy(
                    status = DownloadStatus.COMPLETED,
                    completedFiles = 1,
                    expectedSize = payload.size.toLong(),
                    downloadedBytes = payload.size.toLong()
                )
            )
            val cancelCompleted = engine.cancelTask(completedId)
            assertFalse(cancelCompleted.cancelled)
            assertTrue(cancelCompleted.alreadyGone)
            assertEquals("非活动态取消不得误删已完成记录", DownloadStatus.COMPLETED, store.getById(completedId)?.status)
            assertTrue("取消已完成任务不得删除正式文件", completedFile.exists())
            assertArrayEquals(payload, completedFile.readBytes())

            val firstDelete = engine.deleteTask(completedId)
            assertTrue(firstDelete.deleted)
            assertFalse(firstDelete.alreadyGone)
            assertNull(store.getById(completedId))
            assertTrue("移除任务记录不得删除已完成的正式本地文件", completedFile.exists())
            assertArrayEquals(payload, completedFile.readBytes())

            val secondDelete = engine.deleteTask(completedId)
            assertFalse(secondDelete.deleted)
            assertTrue(secondDelete.alreadyGone)
            assertTrue(completedFile.exists())

            // 再次删除不存在的记录 / 取消不存在的记录也不抛异常
            assertTrue(engine.deleteTask(completedId).alreadyGone)
            assertTrue(engine.cancelTask(completedId).alreadyGone)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `cancel tolerates manually removed temp and clearFinished with zero records succeeds`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-no-temp").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val opened = CountDownLatch(1)
            val session = BlockingSession(opened)
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { _, _ -> session }
            )
            val active = task(root, "/baidu/A/no-temp.mp3", trackId = 1L, title = "活动")
            val id = engine.enqueue(active)
            assertTrue(opened.await(3, TimeUnit.SECONDS))
            awaitUntil { store.getById(id)?.status == DownloadStatus.DOWNLOADING }
            val activeTemp = DownloadTaskEngine.tempFileFor(File(active.localTargetPath))
            awaitUntil { activeTemp.exists() }

            // 排队任务只人工放置临时文件后提前删除，验证 cancel 对其静默容错
            val queued = task(root, "/baidu/A/gone-temp.mp3", trackId = 2L, title = "排队")
            val queuedId = engine.enqueue(queued)
            val queuedTemp = DownloadTaskEngine.tempFileFor(File(queued.localTargetPath))
            queuedTemp.parentFile?.mkdirs()
            queuedTemp.writeBytes(ByteArray(8))
            assertTrue(queuedTemp.delete())
            assertFalse(queuedTemp.exists())

            val queuedCancel = engine.cancelTask(queuedId)
            assertTrue(queuedCancel.cancelled)
            assertNull(store.getById(queuedId))
            assertFalse(queuedTemp.exists())

            val result = engine.cancelTask(id)
            assertTrue(result.cancelled)
            assertTrue(session.cancelCalled)
            assertNull(store.getById(id))
            awaitUntil { !activeTemp.exists() }
            assertFalse(activeTemp.exists())
            assertEquals(0, engine.clearFinished())
            assertEquals(0, engine.cancelAllActive())
            assertFalse(engine.deleteTask(id).deleted)
            assertTrue(engine.deleteTask(id).alreadyGone)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `clearFinished only removes completed failed and cancelled records without touching active tasks or local files`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-clear").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { _, _ -> ErrorCodeSession(500) }
            )
            val completedTask = task(root, "/baidu/Done/clear.mp3", trackId = 10L, title = "完成")
            val completedFile = File(completedTask.localTargetPath)
            completedFile.parentFile?.mkdirs()
            completedFile.writeBytes(ByteArray(1024) { 8 })
            val completedId = store.insert(completedTask.copy(status = DownloadStatus.COMPLETED, completedFiles = 1))
            val failedId = store.insert(task(root, "/baidu/Failed/fail.mp3", trackId = 11L).copy(status = DownloadStatus.FAILED, errorMsg = "HTTP 500"))
            val cancelledId = store.insert(task(root, "/baidu/Legacy/old.mp3", trackId = 12L).copy(status = DownloadStatus.CANCELLED, errorMsg = "旧记录"))
            val queuedId = store.insert(task(root, "/baidu/Active/queued.mp3", trackId = 13L).copy(status = DownloadStatus.QUEUED))
            val downloadingId = store.insert(task(root, "/baidu/Active/running.mp3", trackId = 14L).copy(status = DownloadStatus.DOWNLOADING))

            val cleared = engine.clearFinished()
            assertEquals(3, cleared)
            assertNull(store.getById(completedId))
            assertNull(store.getById(failedId))
            assertNull(store.getById(cancelledId))
            assertEquals("清空记录不得影响排队任务", DownloadStatus.QUEUED, store.getById(queuedId)?.status)
            assertEquals("清空记录不得影响下载中任务", DownloadStatus.DOWNLOADING, store.getById(downloadingId)?.status)
            assertTrue("清空记录不得删除本地正式文件", completedFile.exists())
            assertEquals(1024, completedFile.length().toInt())
            // 0 条记录时仍正常成功，不抛异常
            val activeAfter = store.getAll().filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING }
            assertEquals(2, activeAfter.size)
            assertEquals(0, engine.clearFinished())
            assertEquals(2, store.getAll().size)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `startup recovery removes legacy cancelled rows without touching completed file`() = runBlocking {
        val root = Files.createTempDirectory("xunting-dl-startup").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = InMemoryDownloadTaskStore()
            val legacyId = store.insert(
                task(root, "/baidu/Legacy/old.mp3").copy(status = DownloadStatus.CANCELLED, errorMsg = "用户取消")
            )
            val doneTask = task(root, "/baidu/Done/startup.mp3")
            val doneFile = File(doneTask.localTargetPath)
            doneFile.parentFile?.mkdirs()
            doneFile.writeBytes(ByteArray(512) { 4 })
            val doneId = store.insert(doneTask.copy(status = DownloadStatus.COMPLETED, completedFiles = 1))
            val engine = newEngine(
                store = store,
                scope = scope,
                root = root,
                transport = DownloadTransport { _, _ -> ErrorCodeSession(500) }
            )
            engine.recoverOnStartup()
            assertNull(store.getById(legacyId))
            assertEquals(DownloadStatus.COMPLETED, store.getById(doneId)?.status)
            assertTrue(doneFile.exists())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun `residual xunting_part files are cleaned on startup helper`() {
        val root = Files.createTempDirectory("xunting-dl-cleanup").toFile()
        try {
            val dir = File(root, "baidu/A").apply { mkdirs() }
            val stalePart = File(dir, "01.mp3.xunting_part").apply { writeBytes(ByteArray(10)) }
            val staleTmp = File(dir, "02.mp3.tmp").apply { writeBytes(ByteArray(10)) }
            val normal = File(dir, "03.mp3").apply { writeBytes(ByteArray(10)) }
            DownloadTaskEngine.cleanupResidualTempFiles(root)
            assertFalse(stalePart.exists())
            assertTrue("只清理本引擎 .xunting_part，不误删其他临时文件", staleTmp.exists())
            assertTrue(normal.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
