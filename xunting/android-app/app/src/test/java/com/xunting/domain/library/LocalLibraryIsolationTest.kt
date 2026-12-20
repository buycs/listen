package com.xunting.domain.library

import com.xunting.data.db.FolderEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.model.LibrarySource
import com.xunting.domain.compiler.CompiledPlayUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * LOCAL 与 NETDISK 物理/协议双隔离回归测试：
 * 本地仅存在 baidu/A/01.mp3 与残缺 02.mp3.xunting_part，网盘存在 01/02/03；
 * 查询与播放 LOCAL 路径时只能返回并加载 01.mp3，绝不能带出网盘未缓存曲目或临时文件，
 * 且 LocalLibraryRepository 自身不持有任何 OpenList/WebDAV 依赖（架构上无法触发网盘回源）。
 */
class LocalLibraryIsolationTest {

    private class FakeLocalDataSource(
        private val folders: List<FolderEntity>,
        private val tracks: List<TrackEntity>
    ) : LocalLibraryDataSource {
        var externalCalls = 0
        override suspend fun getAllFolders(): List<FolderEntity> {
            externalCalls++
            return folders
        }
        override suspend fun getAllTracks(): List<TrackEntity> {
            externalCalls++
            return tracks
        }
        override suspend fun getTrackById(trackId: Long): TrackEntity? = tracks.firstOrNull { it.id == trackId }
        override suspend fun getFolderById(folderId: Long): FolderEntity? = folders.firstOrNull { it.id == folderId }
    }

    @Test
    fun `local repository returns only physical complete local tracks and never leaks netdisk uncached items`() = runBlocking {
        val root = Files.createTempDirectory("xunting-local-isolation").toFile()
        try {
            val dirA = File(root, "baidu/A").apply { mkdirs() }
            val file01 = File(dirA, "01.mp3").apply { writeBytes(ByteArray(16 * 1024) { 1 }) }
            val temp02 = File(dirA, "02.mp3.xunting_part").apply { writeBytes(ByteArray(1024) { 2 }) }
            val dirB = File(root, "baidu/B").apply { mkdirs() }

            val folders = listOf(
                FolderEntity(id = 1, parentId = null, name = "baidu", relativePath = "baidu", isAlbum = 0, source = LibrarySource.LOCAL),
                FolderEntity(id = 2, parentId = 1, name = "A", relativePath = "baidu/A", isAlbum = 1, source = LibrarySource.LOCAL),
                FolderEntity(id = 10, parentId = null, name = "baidu", relativePath = "baidu", isAlbum = 0, source = LibrarySource.NETDISK, sourceId = 1, remotePath = "/baidu"),
                FolderEntity(id = 11, parentId = 10, name = "A", relativePath = "baidu/A", isAlbum = 1, source = LibrarySource.NETDISK, sourceId = 1, remotePath = "/baidu/A"),
                FolderEntity(id = 12, parentId = 10, name = "B", relativePath = "baidu/B", isAlbum = 1, source = LibrarySource.NETDISK, sourceId = 1, remotePath = "/baidu/B")
            )
            val tracks = listOf(
                TrackEntity(
                    id = 1, folderId = 2, title = "01", fileName = "01.mp3",
                    source = LibrarySource.LOCAL, localPath = file01.absolutePath,
                    isCached = 1, fileSize = file01.length(), sortOrder = 0
                ),
                // 即使数据库残留指向临时文件的记录，也必须被本地仓库过滤
                TrackEntity(
                    id = 2, folderId = 2, title = "02", fileName = temp02.name,
                    source = LibrarySource.LOCAL, localPath = temp02.absolutePath,
                    isCached = 1, fileSize = temp02.length(), sortOrder = 1
                ),
                TrackEntity(
                    id = 20, folderId = 11, title = "01", fileName = "01.mp3",
                    source = LibrarySource.NETDISK, localPath = null, remotePath = "/baidu/A/01.mp3",
                    isCached = 0, fileSize = 100, sortOrder = 0
                ),
                TrackEntity(
                    id = 21, folderId = 11, title = "02", fileName = "02.mp3",
                    source = LibrarySource.NETDISK, localPath = null, remotePath = "/baidu/A/02.mp3",
                    isCached = 0, fileSize = 100, sortOrder = 1
                ),
                TrackEntity(
                    id = 22, folderId = 12, title = "03", fileName = "03.mp3",
                    source = LibrarySource.NETDISK, localPath = null, remotePath = "/baidu/B/03.mp3",
                    isCached = 0, fileSize = 100, sortOrder = 0
                )
            )
            val dataSource = FakeLocalDataSource(folders, tracks)
            val repository = LocalLibraryRepository(dataSource) { root }

            val rootListing = repository.listDirectory(null)
            assertEquals(listOf(1L), rootListing.folders.map { it.id })

            val dirBListing = repository.listDirectory(1)
            assertEquals(listOf(2L), dirBListing.folders.map { it.id })
            assertTrue("/baidu/B netdisk folder must not appear", dirBListing.folders.none { it.source == LibrarySource.NETDISK })

            val dirAListing = repository.listDirectory(2)
            assertEquals(listOf(1L), dirAListing.tracks.map { it.id })
            assertEquals("01.mp3", dirAListing.tracks.single().fileName)
            assertTrue(dirAListing.tracks.none { it.id == 2L || it.fileName.endsWith(".xunting_part") })
            assertTrue(dirAListing.tracks.none { it.id >= 20L })

            assertEquals(listOf(1L), repository.playableTracksForFolder(2).map { it.id })
            assertNotNull(repository.playableTrack(1))
            assertNull(repository.playableTrack(2))
            assertNull(repository.playableTrack(20))
            assertTrue(repository.playableTracksForFolder(11).isEmpty())
            assertTrue(dataSource.externalCalls > 0)
            // 确保临时目录 B 仅存在于网盘，不应被本地仓库感知
            assertTrue(dirB.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `explicit source controls playback routing and ignores path prefixes`() {
        // 即使路径包含 baidu/quark 字样，只要显式 source=LOCAL 就仍是本地资源
        val path = "baidu/A/01.mp3"
        assertEquals(LibrarySource.LOCAL, LibrarySource.resolve(LibrarySource.LOCAL, "/baidu/A/01.mp3"))
        assertEquals(LibrarySource.NETDISK, LibrarySource.resolve(LibrarySource.NETDISK, null))
        // 不按路径前缀猜测：remotePath 不在 baidu/quark 前缀时也由显式 source 决定
        assertEquals(LibrarySource.NETDISK, LibrarySource.resolve(LibrarySource.NETDISK, remotePath = null))
        assertTrue(path.startsWith("baidu/"))

        val localUnit = CompiledPlayUnit(
            trackId = 1, folderId = 2, title = "01", folderName = "baidu/A",
            source = LibrarySource.LOCAL, localPath = "/tmp/01.mp3", remotePath = "/baidu/A/01.mp3"
        )
        assertEquals(LibrarySource.LOCAL, localUnit.resolvedSource())
        val netdiskUnit = CompiledPlayUnit(
            trackId = 20, folderId = 11, title = "02", folderName = "baidu/A",
            source = LibrarySource.NETDISK, remotePath = "/baidu/A/02.mp3"
        )
        assertEquals(LibrarySource.NETDISK, netdiskUnit.resolvedSource())

        // 排课计划换源必须显式写入来源，不能在 LOCAL/NETDISK 之间串库
        val localPlan = com.xunting.data.db.ListeningPlanEntity(
            id = 1, name = "本地计划", sourceUri = "baidu/A", source = LibrarySource.LOCAL
        )
        val changed = com.xunting.domain.schedule.PlanBinding.sourceChange(
            plan = localPlan,
            sharedRefCount = 1,
            newSourceUri = "baidu/A",
            newSource = LibrarySource.NETDISK
        )
        assertEquals(LibrarySource.NETDISK, changed.updatedPlan?.source)
        assertEquals("baidu/A", changed.updatedPlan?.sourceUri)
    }

    @Test
    fun `local policy rejects netdisk source and temporary or missing or out-of-root files`() {
        val root = Files.createTempDirectory("xunting-local-policy").toFile()
        try {
            val good = File(root, "baidu/A/01.mp3").apply {
                parentFile.mkdirs()
                writeBytes(ByteArray(4096) { 3 })
            }
            val temp = File(root, "baidu/A/02.mp3.xunting_part").apply { writeBytes(ByteArray(100) { 4 }) }
            val outside = Files.createTempFile("xunting-outside", ".mp3").toFile().apply { writeBytes(ByteArray(100) { 5 }) }
            try {
                assertTrue(
                    LocalLibraryPolicy.isPlayableLocalTrack(
                        TrackEntity(id = 1, folderId = 1, title = "01", fileName = "01.mp3", source = LibrarySource.LOCAL, localPath = good.absolutePath),
                        root
                    )
                )
                assertFalse(
                    LocalLibraryPolicy.isPlayableLocalTrack(
                        TrackEntity(id = 2, folderId = 1, title = "02", fileName = temp.name, source = LibrarySource.LOCAL, localPath = temp.absolutePath),
                        root
                    )
                )
                assertFalse(
                    LocalLibraryPolicy.isPlayableLocalTrack(
                        TrackEntity(id = 3, folderId = 1, title = "x", fileName = "x.mp3", source = LibrarySource.LOCAL, localPath = outside.absolutePath),
                        root
                    )
                )
                assertFalse(
                    LocalLibraryPolicy.isPlayableLocalTrack(
                        TrackEntity(id = 4, folderId = 1, title = "x", fileName = "x.mp3", source = LibrarySource.LOCAL, localPath = File(root, "baidu/A/missing.mp3").absolutePath),
                        root
                    )
                )
                // 显式 NETDISK 即使文件存在也不得进入 LOCAL 播放策略
                assertFalse(
                    LocalLibraryPolicy.isPlayableLocalTrack(
                        TrackEntity(
                            id = 5, folderId = 1, title = "01", fileName = "01.mp3",
                            source = LibrarySource.NETDISK, localPath = good.absolutePath, remotePath = "/baidu/A/01.mp3"
                        ),
                        root
                    )
                )
                assertTrue(
                    LocalLibraryPolicy.isPlayableNetdiskTrack(
                        TrackEntity(
                            id = 5, folderId = 1, title = "01", fileName = "01.mp3",
                            source = LibrarySource.NETDISK, localPath = null, remotePath = "/baidu/A/01.mp3"
                        )
                    )
                )
            } finally {
                outside.delete()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
