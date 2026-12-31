package com.xunting.data.db

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 备份导入 localPath 边界约束单测：
 * - REMOTE_URL 与 SHARE 来源强制忽略 localPath；
 * - LOCAL_FILE 来源仅放行严格位于曲库根目录内的真实文件，拦截越界、同前缀伪造目录与 ../ 穿越。
 */
class BackupLocalPathGuardTest {

    private fun setupTempDirs(): Pair<File, File> {
        val sandbox = Files.createTempDirectory("backup-localpath-guard").toFile()
        val root = File(sandbox, "Xunting").apply { mkdirs() }
        return sandbox to root
    }

    private fun createTrack(id: Long, path: String?) = TrackEntity(
        id = id,
        folderId = 1L,
        title = "T$id",
        fileName = "t$id.mp3",
        localPath = path,
        isCached = if (path != null) 1 else 0
    )

    private fun createFolder() = FolderEntity(
        id = 1L,
        parentId = null,
        name = "故事",
        relativePath = "故事"
    )

    private fun createInMemoryStore(): Pair<BackupAppendStore, MutableList<TrackEntity>> {
        val folders = mutableListOf<FolderEntity>()
        val tracks = mutableListOf<TrackEntity>()
        val plans = mutableListOf<ListeningPlanEntity>()
        var nextFolderId = 1L
        var nextTrackId = 1L
        var nextPlanId = 1L
        val store = object : BackupAppendStore {
            override suspend fun getAllCloudSources() = emptyList<CloudSourceEntity>()
            override suspend fun getAllFolders() = folders.toList()
            override suspend fun getAllTracks() = tracks.toList()
            override suspend fun getAllPlans() = plans.toList()
            override suspend fun getAllSlots() = emptyList<ScheduleSlotEntity>()
            override suspend fun getStepsBySlot(slotId: Long) = emptyList<ScheduleStepEntity>()
            override suspend fun getAllPlayLogs() = emptyList<PlayLogEntity>()
            override suspend fun insertCloudSource(entity: CloudSourceEntity) = 1L
            override suspend fun updateCloudSource(entity: CloudSourceEntity) = Unit
            override suspend fun insertFolder(entity: FolderEntity): Long {
                val id = nextFolderId++
                folders.add(entity.copy(id = id))
                return id
            }
            override suspend fun insertTrack(entity: TrackEntity): Long {
                val id = nextTrackId++
                tracks.add(entity.copy(id = id))
                return id
            }
            override suspend fun insertPlan(entity: ListeningPlanEntity): Long {
                val id = nextPlanId++
                plans.add(entity.copy(id = id))
                return id
            }
            override suspend fun upsertStrategyState(entity: StrategyStateEntity) = Unit
            override suspend fun insertIgnoreWeekdayConfigs(rows: List<ModeWeekdayConfigEntity>) = Unit
            override suspend fun insertSlot(entity: ScheduleSlotEntity) = 1L
            override suspend fun updateSlot(entity: ScheduleSlotEntity) = Unit
            override suspend fun deleteSlot(slotId: Long) = Unit
            override suspend fun insertStep(entity: ScheduleStepEntity) = 1L
            override suspend fun deleteStepsBySlot(slotId: Long) = Unit
            override suspend fun upsertContinueSnapshot(entity: ContinueDailySnapshotEntity) = Unit
            override suspend fun insertPlayLog(entity: PlayLogEntity) = 1L
        }
        return store to tracks
    }

    @Test
    fun `guard strips remote and share paths and allows only canonical in-root local files`() {
        val (sandbox, root) = setupTempDirs()
        try {
            val insideFile = File(root, "故事/inside.mp3").apply {
                parentFile?.mkdirs()
                writeText("ok")
            }
            val outsideFile = File(sandbox, "outside.mp3").apply { writeText("no") }
            val siblingPrefixDir = File(sandbox, "Xunting_evil").apply { mkdirs() }
            val siblingFile = File(siblingPrefixDir, "evil.mp3").apply { writeText("no") }
            val traversalPath = File(root, "故事/../../outside.mp3").path

            // REMOTE_URL 与 SHARE 即使文件在根目录内也强制返回 null
            assertNull(
                BackupLocalPathGuard.sanitizeImportedLocalPath(
                    insideFile.path,
                    BackupSourceType.REMOTE_URL,
                    BackupExportProfile.LOCAL_SANITIZED.name,
                    root
                )
            )
            assertNull(
                BackupLocalPathGuard.sanitizeImportedLocalPath(
                    insideFile.path,
                    BackupSourceType.LOCAL_FILE,
                    BackupExportProfile.SHARE.name,
                    root
                )
            )

            // LOCAL_FILE：合法根目录内文件放行，其余越界路径全部拒绝
            assertEquals(
                insideFile.canonicalPath,
                BackupLocalPathGuard.sanitizeImportedLocalPath(
                    insideFile.path,
                    BackupSourceType.LOCAL_FILE,
                    BackupExportProfile.LOCAL_SANITIZED.name,
                    root
                )
            )
            assertNull(
                BackupLocalPathGuard.sanitizeImportedLocalPath(
                    outsideFile.path,
                    BackupSourceType.LOCAL_FILE,
                    BackupExportProfile.LOCAL_SANITIZED.name,
                    root
                )
            )
            assertNull(
                BackupLocalPathGuard.sanitizeImportedLocalPath(
                    siblingFile.path,
                    BackupSourceType.LOCAL_FILE,
                    BackupExportProfile.LOCAL_SANITIZED.name,
                    root
                )
            )
            assertNull(
                BackupLocalPathGuard.sanitizeImportedLocalPath(
                    traversalPath,
                    BackupSourceType.LOCAL_FILE,
                    BackupExportProfile.LOCAL_SANITIZED.name,
                    root
                )
            )
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun `planMerge and executeAppend enforce localPath boundaries end to end`() = runBlocking {
        val (sandbox, root) = setupTempDirs()
        try {
            val insideFile = File(root, "故事/ok.mp3").apply {
                parentFile?.mkdirs()
                writeText("ok")
            }
            val outsideFile = File(sandbox, "secret.mp3").apply { writeText("secret") }
            val payload = XuntingBackupPayload(
                schemaVersion = 3,
                exportProfile = BackupExportProfile.LOCAL_SANITIZED.name,
                folders = listOf(createFolder()),
                tracks = listOf(
                    createTrack(1L, insideFile.path),
                    createTrack(2L, outsideFile.path)
                ),
                plans = listOf(
                    ListeningPlanEntity(id = 1L, name = "测试计划", sourceUri = "故事")
                )
            )

            // OVERWRITE / planMerge：REMOTE_URL 全部置空
            val remoteMerged = BackupMergePlanner.planMerge(
                backup = payload,
                existing = ExistingLibraryState(),
                sourceType = BackupSourceType.REMOTE_URL,
                rootDir = root
            )
            assertTrue(remoteMerged.tracks.all { it.localPath == null && it.isCached == 0 })

            // OVERWRITE / planMerge：LOCAL_FILE 仅保留根目录内文件
            val localMerged = BackupMergePlanner.planMerge(
                backup = payload,
                existing = ExistingLibraryState(),
                sourceType = BackupSourceType.LOCAL_FILE,
                rootDir = root
            )
            val okTrack = localMerged.tracks.first { it.fileName == "t1.mp3" }
            val badTrack = localMerged.tracks.first { it.fileName == "t2.mp3" }
            assertEquals(insideFile.canonicalPath, okTrack.localPath)
            assertEquals(1, okTrack.isCached)
            assertNull(badTrack.localPath)
            assertEquals(0, badTrack.isCached)

            // APPEND_MERGE / executeAppend：LOCAL_FILE 同样仅保留根目录内文件
            val (localStore, localTracks) = createInMemoryStore()
            BackupAppendMerger.executeAppend(
                backup = payload,
                selectedModules = setOf(BackupModule.PLANS),
                store = localStore,
                sourceType = BackupSourceType.LOCAL_FILE,
                rootDir = root
            )
            assertEquals(insideFile.canonicalPath, localTracks.first { it.fileName == "t1.mp3" }.localPath)
            assertNull(localTracks.first { it.fileName == "t2.mp3" }.localPath)

            // APPEND_MERGE / executeAppend：REMOTE_URL 全部置空
            val (remoteStore, remoteTracks) = createInMemoryStore()
            BackupAppendMerger.executeAppend(
                backup = payload,
                selectedModules = setOf(BackupModule.PLANS),
                store = remoteStore,
                sourceType = BackupSourceType.REMOTE_URL,
                rootDir = root
            )
            assertTrue(remoteTracks.all { it.localPath == null && it.isCached == 0 })
        } finally {
            sandbox.deleteRecursively()
        }
    }
}
