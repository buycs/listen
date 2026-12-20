package com.xunting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.model.LibrarySource
import com.xunting.data.prefs.AppSettings
import com.xunting.data.scanner.MediaFilter
import com.xunting.data.scanner.ScanProgress
import com.xunting.domain.library.LibraryBackAction
import com.xunting.domain.library.LibraryBackNavigationPolicy
import com.xunting.domain.library.LocalLibraryEmptyState
import com.xunting.domain.library.LocalLibraryEmptyStatePolicy
import com.xunting.permissions.PermissionItemId
import com.xunting.sync.DownloadTaskDto
import com.xunting.sync.WebDavEntry

@Composable
fun LibraryScreen(viewModel: MainViewModel) {
    val settings by viewModel.settings.collectAsState()
    val scan by viewModel.scanProgress.collectAsState()
    val librarySource by viewModel.librarySource.collectAsState()
    val currentFolderId by viewModel.currentFolderId.collectAsState()
    val allFolders by viewModel.allFolders.collectAsState()
    val childFolders by viewModel.childFolders.collectAsState()
    val tracks by viewModel.currentFolderTracks.collectAsState()
    val netdisk by viewModel.netdiskLibrary.collectAsState()
    val downloadTasks by viewModel.downloadTasks.collectAsState()
    val cachePreviewDialog by viewModel.cachePreviewDialog.collectAsState()
    val cloudCacheScanningPath by viewModel.cloudCacheScanningPath.collectAsState()
    val deleteDialog by viewModel.deleteDialog.collectAsState()
    val keepAlive by viewModel.keepAliveStatus.collectAsState()
    val permissionAction = rememberPermissionChecklistActionHandler(viewModel)

    var taskPanelOpen by remember { mutableStateOf(false) }
    var largeCloudPlayConfirm by remember { mutableStateOf<WebDavEntry?>(null) }

    val deleteDialogClose: () -> Unit = { viewModel.dismissDeleteDialog() }
    val previewDialogClose: () -> Unit = { viewModel.dismissCloudCachePreview() }
    val largeCloudPlayClose: () -> Unit = { largeCloudPlayConfirm = null }
    val taskPanelClose: () -> Unit = { taskPanelOpen = false }
    // 返回优先级：库内弹窗/抽屉 → 子目录上一级 → 根层级放行给 Activity 默认返回
    val closeTopOverlay: (() -> Unit)? = when {
        deleteDialog != null -> deleteDialogClose
        cachePreviewDialog != null -> previewDialogClose
        largeCloudPlayConfirm != null -> largeCloudPlayClose
        taskPanelOpen -> taskPanelClose
        else -> null
    }
    val backDecision = LibraryBackNavigationPolicy.resolve(
        overlayOpen = closeTopOverlay != null,
        source = librarySource,
        localFolderId = currentFolderId,
        localParentId = currentFolderId?.let { id -> allFolders.firstOrNull { it.id == id }?.parentId },
        cloudPath = netdisk.path
    )
    BackHandler(enabled = backDecision.action != LibraryBackAction.ALLOW_SYSTEM) {
        when (backDecision.action) {
            LibraryBackAction.CLOSE_OVERLAY -> closeTopOverlay?.invoke()
            LibraryBackAction.NAVIGATE_LOCAL_UP -> viewModel.openFolder(backDecision.targetLocalFolderId)
            LibraryBackAction.NAVIGATE_CLOUD_UP -> viewModel.loadCloudDir(backDecision.targetCloudPath ?: "/")
            LibraryBackAction.ALLOW_SYSTEM -> Unit
        }
    }

    LaunchedEffect(Unit) {
        viewModel.ensureSourceSplitLocalScan()
        viewModel.refreshDownloadTasksNow()
    }

    // 轮询节能：仅任务面板打开或存在下载中/排队任务时定时轻量刷新，空闲即停止
    val hasActiveDownloads = downloadTasks.any {
        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
    }
    LaunchedEffect(taskPanelOpen, hasActiveDownloads) {
        if (!taskPanelOpen && !hasActiveDownloads) return@LaunchedEffect
        while (true) {
            viewModel.refreshDownloadTasksNow()
            delay(1000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 唯一顶部模式切换：本地资源 / 网盘资源
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val localSelected = librarySource == LibrarySource.LOCAL
            if (localSelected) {
                Button(
                    onClick = { viewModel.switchLibrarySource(LibrarySource.LOCAL) },
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) { Text("本地资源") }
            } else {
                OutlinedButton(
                    onClick = { viewModel.switchLibrarySource(LibrarySource.LOCAL) },
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) { Text("本地资源") }
            }
            if (!localSelected) {
                Button(
                    onClick = { viewModel.switchLibrarySource(LibrarySource.NETDISK) },
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) { Text("网盘资源") }
            } else {
                OutlinedButton(
                    onClick = { viewModel.switchLibrarySource(LibrarySource.NETDISK) },
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) { Text("网盘资源") }
            }
        }

        if (librarySource == LibrarySource.LOCAL) {
            LocalLibraryPage(
                settings = settings,
                scan = scan,
                allFolders = allFolders,
                currentFolderId = currentFolderId,
                childFolders = childFolders,
                tracks = tracks,
                hasLocalFileAccess = keepAlive.hasAllFilesAccess,
                onRequestFileAccess = { permissionAction(PermissionItemId.STORAGE) },
                viewModel = viewModel
            )
        } else {
            NetdiskLibraryPage(
                netdisk = netdisk,
                downloadTasks = downloadTasks,
                cloudCacheScanningPath = cloudCacheScanningPath,
                viewModel = viewModel,
                onOpenTaskPanel = { taskPanelOpen = true },
                onLargeDirectPlay = { largeCloudPlayConfirm = it }
            )
        }
    }

    if (taskPanelOpen) {
        CacheTaskDialog(
            tasks = downloadTasks,
            onDismiss = { taskPanelOpen = false },
            onCancel = { viewModel.cancelDownloadTask(it) },
            onRetry = { viewModel.retryDownloadTask(it) },
            onDelete = { viewModel.deleteDownloadTask(it) },
            onClearFinished = { viewModel.clearFinishedDownloadTasks() },
            onCancelAll = { viewModel.cancelAllDownloadTasks() }
        )
    }

    cachePreviewDialog?.let { dialog ->
        CachePreviewConfirmDialog(
            dialog = dialog,
            onDismiss = { viewModel.dismissCloudCachePreview() },
            onConfirm = { viewModel.confirmCloudCachePreview() }
        )
    }

    largeCloudPlayConfirm?.let { entry ->
        AlertDialog(
            onDismissRequest = { largeCloudPlayConfirm = null },
            title = { Text("大文件直连播放提醒") },
            text = {
                Text("该文件体积较大，直连播放可能卡顿，建议先缓存到本地。\n${entry.name}")
            },
            confirmButton = {
                Button(onClick = {
                    largeCloudPlayConfirm = null
                    viewModel.cacheCloudEntry(entry)
                }) { Text("改为缓存") }
            },
            dismissButton = {
                TextButton(onClick = {
                    largeCloudPlayConfirm = null
                    viewModel.playCloudEntry(entry)
                }) { Text("仍要直连试播") }
            }
        )
    }

    deleteDialog?.let { dialog ->
        LocalDeleteConfirmDialog(
            dialog = dialog,
            onDismiss = { viewModel.dismissDeleteDialog() },
            onConfirm = { viewModel.confirmDelete() }
        )
    }
}

@Composable
private fun LocalLibraryPage(
    settings: AppSettings,
    scan: ScanProgress,
    allFolders: List<FolderEntity>,
    currentFolderId: Long?,
    childFolders: List<FolderEntity>,
    tracks: List<TrackEntity>,
    hasLocalFileAccess: Boolean,
    onRequestFileAccess: () -> Unit,
    viewModel: MainViewModel
) {
    val currentFolder = allFolders.firstOrNull { it.id == currentFolderId }
    val breadcrumbs = remember(allFolders, currentFolderId) {
        val chain = ArrayList<FolderEntity>()
        var cur = currentFolder
        val guard = HashSet<Long>()
        while (cur != null && guard.add(cur.id)) {
            chain.add(0, cur)
            cur = allFolders.firstOrNull { it.id == cur?.parentId }
        }
        chain
    }

    // 统一根节点面包屑行：全部目录 / 层级路径 + 右侧紧凑刷新
    LibraryBreadcrumbRow(
        rootLabel = "全部目录",
        crumbs = breadcrumbs.map { CrumbItem(it.name, it.id) },
        onRootClick = { viewModel.openFolder(null) },
        onCrumbClick = { crumb -> viewModel.openFolder(crumb.value as? Long) }
    ) {
        IconButton(
            onClick = { viewModel.refreshLocalLibrary() },
            modifier = Modifier.size(32.dp),
            enabled = !scan.scanning
        ) {
            if (scan.scanning) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.Refresh, contentDescription = "刷新本地目录", modifier = Modifier.size(18.dp))
            }
        }
    }

    if (currentFolderId != null) {
        val upperName = currentFolder?.parentId
            ?.let { parentId -> allFolders.firstOrNull { it.id == parentId }?.name }
            ?.takeIf { it.isNotBlank() }
            ?: "全部目录"
        LibraryUpRow(
            parentLabel = upperName,
            onClick = { viewModel.openFolder(currentFolder?.parentId) }
        )
    }

    if (scan.scanning) {
        Text(
            text = "正在扫描本地目录：${scan.foldersFound} 目录 / ${scan.tracksFound} 音频…",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    val emptyState = LocalLibraryEmptyStatePolicy.resolve(
        hasLocalFileAccess = hasLocalFileAccess,
        currentFolderId = currentFolder?.id,
        childFolderCount = childFolders.size,
        trackCount = tracks.size
    )
    if (emptyState != null) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (emptyState) {
                    LocalLibraryEmptyState.NO_PERMISSION -> {
                        Text(
                            text = "未授予本地文件访问权限",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "未授予本地文件访问权限，无法读取或缓存本机音频。请点击下方按钮前往系统设置开启「所有文件访问权限」，返回后会自动检测权限并刷新列表。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onRequestFileAccess,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                        ) {
                            Text("立即前往授权", maxLines = 1, softWrap = false)
                        }
                    }
                    LocalLibraryEmptyState.NO_AUDIO_ROOT -> {
                        Text(
                            text = "暂无本地音频",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "权限已开启，可将音频放到 ${settings.rootDirPath} 后点击右上角刷新，或切换到「网盘资源」直接缓存音频。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LocalLibraryEmptyState.EMPTY_DIRECTORY -> {
                        Text(
                            text = "暂无本地音频",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "当前目录暂无本地音频",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(childFolders, key = { "local_folder_${it.id}" }) { folder ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { viewModel.openFolder(folder.id) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folder.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val subtitle = if (folder.isAlbum == 1) {
                                    buildString {
                                        append("专辑 · 断点第 ${folder.lastTrackIndex + 1} 首")
                                        if (folder.lastPositionMs > 0) append(" (${formatMs(folder.lastPositionMs)})")
                                        folder.defaultSpeed?.let { append(" · 默认 ${it}x") }
                                    }
                                } else {
                                    ""
                                }
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        CompactActionIcon(Icons.Default.PlayArrow, "播放本地目录", tint = MaterialTheme.colorScheme.primary) {
                            viewModel.playLocalFolderChecked(folder.id)
                        }
                        CompactActionIcon(Icons.Default.Add, "加入排课") {
                            viewModel.createPlanFromFolder(folder)
                        }
                        CompactActionIcon(
                            Icons.Default.Delete,
                            "删除本地目录",
                            tint = MaterialTheme.colorScheme.error
                        ) {
                            viewModel.requestDeletePath(folder.relativePath, folder.name)
                        }
                    }
                }
            }

            items(tracks, key = { "local_track_${it.id}" }) { track ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { viewModel.playTrack(track.id) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.AudioFile,
                                contentDescription = null,
                                tint = if (track.isCorrupted == 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title.ifBlank { track.fileName },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val meta = buildString {
                                    append((track.format ?: "audio").uppercase())
                                    if (track.durationMs > 0) append(" · ${formatMs(track.durationMs)}")
                                    append(" · 已听 ${track.playCount} 遍")
                                    if (track.isCorrupted == 1) append(" · [疑似损坏]")
                                }
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        CompactActionIcon(Icons.Default.PlayArrow, "播放本地音频", tint = MaterialTheme.colorScheme.primary) {
                            viewModel.playTrack(track.id)
                        }
                        CompactActionIcon(Icons.Default.Add, "加入排课") {
                            viewModel.addLocalTrackToPlan(track)
                        }
                        CompactActionIcon(
                            Icons.Default.Delete,
                            "删除本地音频",
                            tint = MaterialTheme.colorScheme.error
                        ) {
                            track.localPath?.takeIf { it.isNotBlank() }?.let { rawPath ->
                                viewModel.requestDeletePath(rawPath, track.title.ifBlank { track.fileName })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryUpRow(
    parentLabel: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "← 返回上一级",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "返回「$parentLabel」",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private data class CrumbItem(val label: String, val value: Any)

@Composable
private fun LibraryBreadcrumbRow(
    rootLabel: String,
    crumbs: List<CrumbItem>,
    onRootClick: () -> Unit,
    onCrumbClick: (CrumbItem) -> Unit,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(36.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = rootLabel,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (crumbs.isEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                color = if (crumbs.isEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(enabled = crumbs.isNotEmpty()) { onRootClick() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            crumbs.forEachIndexed { index, crumb ->
                Text(
                    text = " / ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val isLast = index == crumbs.lastIndex
                Text(
                    text = crumb.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isLast) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(enabled = true) { onCrumbClick(crumb) },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(4.dp))
        trailing()
    }
}

@Composable
private fun NetdiskLibraryPage(
    netdisk: NetdiskLibraryUiState,
    downloadTasks: List<DownloadTaskDto>,
    cloudCacheScanningPath: String?,
    viewModel: MainViewModel,
    onOpenTaskPanel: () -> Unit,
    onLargeDirectPlay: (WebDavEntry) -> Unit
) {
    val atRoot = netdisk.path == "/" || netdisk.path.isBlank()
    val crumbs = remember(netdisk.path) {
        val segments = netdisk.path.trim('/').split('/').filter { it.isNotBlank() }
        var acc = ""
        segments.map { seg ->
            acc = "$acc/$seg"
            CrumbItem(seg, acc)
        }
    }
    val badgeCount = downloadTasks.count {
        it.status == DownloadStatus.DOWNLOADING ||
            it.status == DownloadStatus.QUEUED ||
            it.status == DownloadStatus.FAILED
    }
    val badgeFailure = downloadTasks.any { it.status == DownloadStatus.FAILED }

    LibraryBreadcrumbRow(
        rootLabel = "全部网盘",
        crumbs = crumbs,
        onRootClick = { viewModel.loadCloudDir("/") },
        onCrumbClick = { crumb -> viewModel.loadCloudDir(crumb.value as String) }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 28.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (badgeFailure) MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .clickable(onClick = onOpenTaskPanel)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                Icons.AutoMirrored.Filled.List,
                contentDescription = null,
                tint = if (badgeFailure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "任务",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (badgeFailure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
            if (badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .background(
                            if (badgeFailure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            RoundedCornerShape(8.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
        IconButton(
            onClick = { viewModel.refreshCloudDir() },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(Icons.Default.Refresh, contentDescription = "刷新网盘目录", modifier = Modifier.size(18.dp))
        }
    }

    if (!atRoot) {
        LibraryUpRow(
            parentLabel = LibraryBackNavigationPolicy.cloudParentLabel(netdisk.path),
            onClick = {
                viewModel.loadCloudDir(LibraryBackNavigationPolicy.parentCloudPath(netdisk.path))
            }
        )
    }

    if (netdisk.loading) {
        Box(modifier = Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        return
    }

    if (netdisk.entries.isEmpty()) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (atRoot) "暂未挂载网盘，请在系统设置完成网盘登录配置" else "当前目录为空",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (netdisk.error != null && !atRoot) {
                    Text(
                        text = netdisk.error,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedButton(onClick = { viewModel.refreshCloudDir() }) { Text("刷新状态") }
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(netdisk.entries, key = { "cloud_${it.remotePath}_${it.isDirectory}" }) { entry ->
            val activeTask = downloadTasks.firstOrNull { task ->
                (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) &&
                    (task.remotePath == entry.remotePath ||
                        (entry.isDirectory && task.remotePath.startsWith(entry.remotePath.trimEnd('/') + "/")))
            }
            val downloading = activeTask != null
            val scanning = cloudCacheScanningPath == entry.remotePath
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                if (entry.isDirectory) {
                                    viewModel.openCloudDir(entry)
                                } else {
                                    if (shouldConfirmLargeCloudPlay(entry)) onLargeDirectPlay(entry)
                                    else viewModel.playCloudEntry(entry)
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.AudioFile,
                            contentDescription = null,
                            tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (entry.isDirectory) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!entry.isDirectory) {
                                val meta = buildString {
                                    append((entry.format.ifBlank { MediaFilter.extractExtension(entry.name) }).uppercase())
                                    if (entry.fileSize > 0) append(" · ${formatBytes(entry.fileSize)}")
                                    if (entry.isCached) append(" · 已缓存")
                                }
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // 根目录顶级网盘节点只用于进入，不挂整盘播放/缓存
                    if (!atRoot) {
                        CompactActionIcon(
                            Icons.Default.PlayArrow,
                            if (entry.isDirectory) "播放网盘目录" else "试播网盘音频",
                            tint = MaterialTheme.colorScheme.primary
                        ) {
                            if (entry.isDirectory) {
                                viewModel.playCloudEntry(entry)
                            } else if (shouldConfirmLargeCloudPlay(entry)) {
                                onLargeDirectPlay(entry)
                            } else {
                                viewModel.playCloudEntry(entry)
                            }
                        }
                        CompactActionIcon(Icons.Default.Add, "加入排课") {
                            viewModel.addCloudEntryToPlan(entry)
                        }
                        if (entry.isDirectory) {
                            if (downloading || scanning) {
                                IconButton(
                                    onClick = {
                                        if (scanning) viewModel.cancelCloudCacheScan()
                                        else viewModel.cancelDownloadTask(activeTask!!.taskId)
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                }
                            } else {
                                CompactActionIcon(Icons.Default.Download, "缓存网盘目录") {
                                    viewModel.cacheCloudEntry(entry)
                                }
                            }
                        } else if (entry.isCached) {
                            IconButton(
                                onClick = { },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = "已缓存",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        } else if (downloading || scanning) {
                            IconButton(
                                onClick = {
                                    if (scanning) viewModel.cancelCloudCacheScan()
                                    else viewModel.cancelDownloadTask(activeTask!!.taskId)
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                        } else {
                            CompactActionIcon(Icons.Default.Download, "缓存到本机") {
                                viewModel.cacheCloudEntry(entry)
                            }
                        }
                    } else {
                        // 顶级网盘挂载节点仅用于进入，右侧展示浅灰进入指示箭头
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = 6.dp)
                                .clickable { viewModel.openCloudDir(entry) }
                        )
                    }
                }
            }
        }
    }
}

private fun shouldConfirmLargeCloudPlay(entry: WebDavEntry): Boolean {
    if (entry.isCached || entry.isDirectory) return false
    if (entry.fileSize >= 50L * 1024L * 1024L) return true
    val ext = entry.format.ifBlank { MediaFilter.extractExtension(entry.name) }.lowercase()
    return ext in MediaFilter.VIDEO_AUDIO_EXTENSIONS
}

@Composable
private fun CompactActionIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(32.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun CachePreviewConfirmDialog(
    dialog: CloudCachePreviewDialogState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val preview = dialog.preview
    val subDirectoryCount = (preview.totalDirs - 1).coerceAtLeast(0)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("缓存网盘目录？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = dialog.entry.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "扫描子目录 $subDirectoryCount 个（共 ${preview.totalDirs} 个目录） · 发现音视频 ${preview.scannedMediaFiles} 个",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "待缓存 ${preview.pendingCount} 个 · 已自动跳过 ${preview.alreadyCachedCount} 个（已缓存/队列中）",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "预计占用 ${formatBytes(preview.pendingBytes)} · 本机剩余 ${formatBytes(preview.freeStorageBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (preview.insufficientSpace) {
                    Text(
                        text = "空间不足警告：本机剩余空间低于待缓存体积 + 500MB 安全余量，建议先清理空间或减少缓存范围。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium
                    )
                }
                if (preview.truncatedByLimit) {
                    Text(
                        text = "已达单次递归上限（最多 3 层 / 200 个文件），建议进入更具体的子目录分批缓存，或仅缓存当前已扫到的前 200 个文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium
                    )
                } else if (preview.hasSubdirectories) {
                    Text(
                        text = "包含子目录：将按最多 3 层受控递归缓存，期间可在任务面板一键全部终止。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) { Text("开始缓存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun CacheTaskDialog(
    tasks: List<DownloadTaskDto>,
    onDismiss: () -> Unit,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onClearFinished: () -> Unit,
    onCancelAll: () -> Unit
) {
    val statusRank = mapOf(
        DownloadStatus.DOWNLOADING to 0,
        DownloadStatus.QUEUED to 1,
        DownloadStatus.FAILED to 2,
        DownloadStatus.COMPLETED to 3,
        DownloadStatus.CANCELLED to 3
    )
    val sorted = remember(tasks) {
        tasks.sortedWith(
            compareBy<DownloadTaskDto> { statusRank[it.status] ?: 9 }
                .thenByDescending { it.updatedAt }
        )
    }
    val activeCount = tasks.count {
        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
    }
    val finishedCount = tasks.count {
        it.status == DownloadStatus.COMPLETED ||
            it.status == DownloadStatus.FAILED ||
            it.status == DownloadStatus.CANCELLED
    }
    var confirmCancelAll by remember { mutableStateOf(false) }
    LaunchedEffect(activeCount) {
        if (activeCount == 0) confirmCancelAll = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("缓存任务管理")
                if (activeCount > 0 || finishedCount > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (activeCount > 0) "下载中/排队中 $activeCount 个" else "历史记录 $finishedCount 条",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (activeCount > 0) {
                                TextButton(onClick = { confirmCancelAll = true }) {
                                    Text("全部终止", color = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (finishedCount > 0) {
                                TextButton(onClick = onClearFinished) {
                                    Text("清空记录")
                                }
                            }
                        }
                    }
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (finishedCount > 0) {
                    Text(
                        text = "仅清空历史记录，不会删除已缓存的本地文件",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (activeCount > 0 && confirmCancelAll) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                                RoundedCornerShape(8.dp)
                            )
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "确认全部终止？",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "终止全部进行中与排队中的缓存任务并清理未完成临时文件？",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { confirmCancelAll = false }) { Text("取消") }
                            TextButton(onClick = {
                                confirmCancelAll = false
                                onCancelAll()
                            }) { Text("确认全部终止", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                if (sorted.isEmpty()) {
                    Text("当前暂无缓存任务", style = MaterialTheme.typography.bodyMedium)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(sorted, key = { "task_${it.taskId}" }) { task ->
                            CacheTaskRow(task, onCancel, onRetry, onDelete)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun CacheTaskRow(
    task: DownloadTaskDto,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit
) {
    val statusLabel = when (task.status) {
        DownloadStatus.DOWNLOADING -> "下载中"
        DownloadStatus.QUEUED -> "排队中"
        DownloadStatus.FAILED -> "失败"
        DownloadStatus.COMPLETED -> "已完成"
        DownloadStatus.CANCELLED -> "已取消"
        else -> task.status
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = task.title.ifBlank { task.remotePath.substringAfterLast('/') },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = when (task.status) {
                    DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                    DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        val total = if (task.totalBytes > 0) task.totalBytes else task.expectedSize
        val progressFraction = when {
            task.status == DownloadStatus.COMPLETED -> 1f
            total > 0 -> (task.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        if (task.status == DownloadStatus.DOWNLOADING) {
            LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier.fillMaxWidth().height(4.dp)
            )
        }
        Text(
            text = "文件 ${task.completedFiles}/${task.totalFiles.coerceAtLeast(1)} · " +
                "${formatBytes(task.downloadedBytes)} / ${if (total > 0) formatBytes(total) else "--"}" +
                if (task.speedBytesPerSec > 0) " · ${formatBytes(task.speedBytesPerSec)}/s" else "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!task.errorMessage.isNullOrBlank()) {
            Text(
                text = task.errorMessage,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (task.status) {
                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                    TextButton(onClick = { onCancel(task.taskId) }) {
                        Text("取消", color = MaterialTheme.colorScheme.error)
                    }
                }
                DownloadStatus.FAILED -> {
                    TextButton(onClick = { onRetry(task.taskId) }) { Text("重试") }
                    TextButton(onClick = { onDelete(task.taskId) }) {
                        Text("移除", color = MaterialTheme.colorScheme.error)
                    }
                }
                DownloadStatus.COMPLETED, DownloadStatus.CANCELLED -> {
                    TextButton(onClick = { onDelete(task.taskId) }) {
                        Text("移除", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalDeleteConfirmDialog(
    dialog: LocalDeleteDialogState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val preview = dialog.preview
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (dialog.isFolder) "删除本地目录？" else "删除本地音频？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = dialog.targetName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "将删除 ${preview.fileCount} 个本地文件，预计释放 ${formatBytes(preview.freedBytes)}。",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (preview.cachedTrackCount > 0) {
                    Text(
                        text = "其中 ${preview.cachedTrackCount} 首为网盘缓存：仅清除本地缓存，保留曲目记录与进度。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (preview.affectedScheduleStepCount > 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                                RoundedCornerShape(8.dp)
                            )
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "当前有 ${preview.affectedScheduleStepCount} 条排课步骤正在使用此本地目录",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error
                        )
                        if (preview.affectedScheduleNames.isNotEmpty()) {
                            Text(
                                text = preview.affectedScheduleNames.joinToString("、"),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Text(
                            text = "删除后相关时段可能少播或空播，请确认后再继续。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Text(
                    text = "只删除本机本地文件，不会删除网盘源文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                )
            ) { Text("确认删除") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format("%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format("%.2f GB", gb)
}
