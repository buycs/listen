package com.xunting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens
import kotlinx.coroutines.delay

@Composable
fun LibraryScreen(
    viewModel: MainViewModel,
    isDarkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    onNavigateToCloudSettings: () -> Unit = {}
) {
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
    val colors = MaterialTheme.colorScheme

    var taskPanelOpen by remember { mutableStateOf(false) }
    var largeCloudPlayConfirm by remember { mutableStateOf<WebDavEntry?>(null) }
    var actionTarget by remember { mutableStateOf<LibraryActionTarget?>(null) }

    val deleteDialogClose: () -> Unit = { viewModel.dismissDeleteDialog() }
    val previewDialogClose: () -> Unit = { viewModel.dismissCloudCachePreview() }
    val largeCloudPlayClose: () -> Unit = { largeCloudPlayConfirm = null }
    val taskPanelClose: () -> Unit = { taskPanelOpen = false }
    val actionTargetClose: () -> Unit = { actionTarget = null }
    // 返回优先级：库内弹窗/抽屉 → 子目录上一级 → 根层级放行给 Activity 默认返回
    val closeTopOverlay: (() -> Unit)? = when {
        deleteDialog != null -> deleteDialogClose
        cachePreviewDialog != null -> previewDialogClose
        largeCloudPlayConfirm != null -> largeCloudPlayClose
        taskPanelOpen -> taskPanelClose
        actionTarget != null -> actionTargetClose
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

    // 顶栏固定不透明吸顶（statusBarsPadding + bg 底色），正文区域独立裁切滚动不穿帮
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        HearthTopBar(
            title = "资源库",
            isDarkTheme = isDarkTheme,
            onToggleTheme = onToggleTheme,
            containerColor = colors.background,
            includeStatusBarsPadding = true
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .padding(horizontal = XuntingDimens.PageHorizontal),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 顶部来源分段切换：本地资源 / 网盘资源
            val localSelected = librarySource == LibrarySource.LOCAL
            HearthSegmentedControl(
                options = listOf("本地资源", "网盘资源"),
                selectedIndex = if (localSelected) 0 else 1,
                onSelect = { idx ->
                    viewModel.switchLibrarySource(if (idx == 0) LibrarySource.LOCAL else LibrarySource.NETDISK)
                },
                modifier = Modifier.padding(top = 4.dp)
            )

            if (localSelected) {
                LocalLibraryPage(
                    settings = settings,
                    scan = scan,
                    allFolders = allFolders,
                    currentFolderId = currentFolderId,
                    childFolders = childFolders,
                    tracks = tracks,
                    hasLocalFileAccess = keepAlive.hasAllFilesAccess,
                    onRequestFileAccess = { permissionAction(PermissionItemId.STORAGE) },
                    onOpenFolderMenu = { actionTarget = LibraryActionTarget.LocalFolder(it) },
                    onOpenTrackMenu = { actionTarget = LibraryActionTarget.LocalTrack(it) },
                    viewModel = viewModel
                )
            } else {
                NetdiskLibraryPage(
                    netdisk = netdisk,
                    downloadTasks = downloadTasks,
                    cloudCacheScanningPath = cloudCacheScanningPath,
                    viewModel = viewModel,
                    onOpenTaskPanel = { taskPanelOpen = true },
                    onLargeDirectPlay = { largeCloudPlayConfirm = it },
                    onOpenEntryMenu = { actionTarget = LibraryActionTarget.CloudEntry(it) },
                    onNavigateToCloudSettings = onNavigateToCloudSettings
                )
            }
        }
    }

    actionTarget?.let { target ->
        val activeTask = if (target is LibraryActionTarget.CloudEntry) {
            findActiveCloudDownloadTask(downloadTasks, target.entry)
        } else null
        val scanning = target is LibraryActionTarget.CloudEntry &&
            cloudCacheScanningPath == target.entry.remotePath
        LibraryItemActionSheet(
            target = target,
            activeTask = activeTask,
            isScanning = scanning,
            onDismiss = { actionTarget = null },
            onPlay = {
                actionTarget = null
                when (target) {
                    is LibraryActionTarget.LocalFolder -> viewModel.playLocalFolderChecked(target.folder.id)
                    is LibraryActionTarget.LocalTrack -> viewModel.playTrack(target.track.id)
                    is LibraryActionTarget.CloudEntry -> {
                        if (!target.entry.isDirectory && shouldConfirmLargeCloudPlay(target.entry)) {
                            largeCloudPlayConfirm = target.entry
                        } else {
                            viewModel.playCloudEntry(target.entry)
                        }
                    }
                }
            },
            onAddToPlan = {
                actionTarget = null
                when (target) {
                    is LibraryActionTarget.LocalFolder -> viewModel.createPlanFromFolder(target.folder)
                    is LibraryActionTarget.LocalTrack -> viewModel.addLocalTrackToPlan(target.track)
                    is LibraryActionTarget.CloudEntry -> viewModel.addCloudEntryToPlan(target.entry)
                }
            },
            onCacheCloud = {
                actionTarget = null
                if (target is LibraryActionTarget.CloudEntry) {
                    viewModel.cacheCloudEntry(target.entry)
                }
            },
            onCancelCloudCache = {
                actionTarget = null
                if (scanning) {
                    viewModel.cancelCloudCacheScan()
                } else {
                    activeTask?.let { viewModel.cancelDownloadTask(it.taskId) }
                }
            },
            onDeleteLocal = {
                actionTarget = null
                when (target) {
                    is LibraryActionTarget.LocalFolder ->
                        viewModel.requestDeletePath(target.folder.relativePath, target.folder.name)
                    is LibraryActionTarget.LocalTrack ->
                        target.track.localPath?.takeIf { it.isNotBlank() }?.let { rawPath ->
                            viewModel.requestDeletePath(rawPath, target.track.title.ifBlank { target.track.fileName })
                        }
                    is LibraryActionTarget.CloudEntry -> Unit
                }
            }
        )
    }

    if (taskPanelOpen) {
        CacheTaskSheet(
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
        HearthDialog(
            title = "大文件直连播放提醒",
            onDismissRequest = { largeCloudPlayConfirm = null },
            dismissLabel = null,
            onConfirm = null
        ) {
            Text(
                text = "该文件体积较大，直连播放可能卡顿，建议先缓存到本地。",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant
            )
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HearthPillButton(
                    text = "仍要直连播放",
                    onClick = {
                        largeCloudPlayConfirm = null
                        viewModel.playCloudEntry(entry)
                    },
                    variant = HearthButtonVariant.Secondary,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
                HearthPillButton(
                    text = "改为缓存",
                    onClick = {
                        largeCloudPlayConfirm = null
                        viewModel.cacheCloudEntry(entry)
                    },
                    variant = HearthButtonVariant.Primary,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    deleteDialog?.let { dialog ->
        LocalDeleteConfirmDialog(
            dialog = dialog,
            onDismiss = { viewModel.dismissDeleteDialog() },
            onConfirm = { viewModel.confirmDelete() }
        )
    }
}

private sealed interface LibraryActionTarget {
    data class LocalFolder(val folder: FolderEntity) : LibraryActionTarget
    data class LocalTrack(val track: TrackEntity) : LibraryActionTarget
    data class CloudEntry(val entry: WebDavEntry) : LibraryActionTarget
}

private fun findActiveCloudDownloadTask(
    downloadTasks: List<DownloadTaskDto>,
    entry: WebDavEntry
): DownloadTaskDto? = downloadTasks.firstOrNull { task ->
    (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) &&
        (task.remotePath == entry.remotePath ||
            (entry.isDirectory && task.remotePath.startsWith(entry.remotePath.trimEnd('/') + "/")))
}

/** 分组白卡单行外壳：首尾 18dp 圆角无缝拼成整张分组卡，项间 64dp 起始发丝细线 */
@Composable
private fun LibraryGroupRowShell(
    isFirst: Boolean,
    isLast: Boolean,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val shape = RoundedCornerShape(
        topStart = if (isFirst) 18.dp else 0.dp,
        topEnd = if (isFirst) 18.dp else 0.dp,
        bottomStart = if (isLast) 18.dp else 0.dp,
        bottomEnd = if (isLast) 18.dp else 0.dp
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
    ) {
        if (!isFirst) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 64.dp),
                thickness = 1.dp,
                color = extended.line
            )
        }
        content()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryItemActionSheet(
    target: LibraryActionTarget,
    activeTask: DownloadTaskDto?,
    isScanning: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onAddToPlan: () -> Unit,
    onCacheCloud: () -> Unit,
    onCancelCloudCache: () -> Unit,
    onDeleteLocal: () -> Unit
) {
    val title = when (target) {
        is LibraryActionTarget.LocalFolder -> target.folder.name
        is LibraryActionTarget.LocalTrack -> target.track.title.ifBlank { target.track.fileName }
        is LibraryActionTarget.CloudEntry -> target.entry.name
    }
    val playLabel = when (target) {
        is LibraryActionTarget.LocalFolder -> "播放整个目录"
        is LibraryActionTarget.LocalTrack -> "立即播放"
        is LibraryActionTarget.CloudEntry -> if (target.entry.isDirectory) "播放整个目录" else "立即播放"
    }
    val downloading = activeTask != null
    HearthBottomSheet(
        title = title,
        onDismissRequest = onDismiss
    ) {
        HearthSheetGroupCard {
            HearthSheetActionRow(
                title = playLabel,
                icon = HearthIcons.PlayCircle,
                onClick = onPlay
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "加入排课计划",
                icon = HearthIcons.Plus,
                onClick = onAddToPlan
            )
            when (target) {
                is LibraryActionTarget.LocalFolder -> {
                    HearthSheetDivider()
                    HearthSheetActionRow(
                        title = "删除本地目录",
                        icon = HearthIcons.Trash,
                        isDestructive = true,
                        onClick = onDeleteLocal
                    )
                }
                is LibraryActionTarget.LocalTrack -> {
                    val canDelete = !target.track.localPath.isNullOrBlank()
                    if (canDelete) {
                        HearthSheetDivider()
                        HearthSheetActionRow(
                            title = "删除本地音频",
                            icon = HearthIcons.Trash,
                            isDestructive = true,
                            onClick = onDeleteLocal
                        )
                    }
                }
                is LibraryActionTarget.CloudEntry -> {
                    HearthSheetDivider()
                    val entry = target.entry
                    when {
                        downloading || isScanning -> {
                            HearthSheetActionRow(
                                title = "取消缓存任务",
                                subtitle = if (isScanning) "正在扫描目录…" else "正在下载队列中",
                                icon = HearthIcons.Close,
                                isDestructive = true,
                                onClick = onCancelCloudCache
                            )
                        }
                        !entry.isDirectory && entry.isCached -> {
                            HearthSheetActionRow(
                                title = "已缓存到本地",
                                subtitle = "可离线播放",
                                icon = HearthIcons.CheckCircle,
                                enabled = false,
                                onClick = {}
                            )
                        }
                        else -> {
                            HearthSheetActionRow(
                                title = "离线缓存",
                                subtitle = if (entry.isDirectory) "受控递归，上限 3 层 / 200 文件" else "下载到本地，离线畅听",
                                icon = HearthIcons.Download,
                                onClick = onCacheCloud
                            )
                        }
                    }
                }
            }
        }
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
    onOpenFolderMenu: (FolderEntity) -> Unit,
    onOpenTrackMenu: (TrackEntity) -> Unit,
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

    // 统一根节点面包屑行：全部目录 / 层级路径 + 右侧零位移原地旋转刷新按钮（绝不顶开列表）
    LibraryBreadcrumbRow(
        rootLabel = "全部目录",
        crumbs = breadcrumbs.map { CrumbItem(it.name, it.id) },
        onRootClick = { viewModel.openFolder(null) },
        onCrumbClick = { crumb -> viewModel.openFolder(crumb.value as? Long) }
    ) {
        HearthRotatingRefreshButton(
            refreshing = scan.scanning,
            contentDescription = "刷新本地目录",
            onClick = { viewModel.refreshLocalLibrary() }
        )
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

    val emptyState = LocalLibraryEmptyStatePolicy.resolve(
        hasLocalFileAccess = hasLocalFileAccess,
        currentFolderId = currentFolder?.id,
        childFolderCount = childFolders.size,
        trackCount = tracks.size
    )
    if (emptyState != null) {
        val colors = MaterialTheme.colorScheme
        HearthSurfaceCard {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (emptyState) {
                    LocalLibraryEmptyState.NO_PERMISSION -> {
                        Text(
                            text = "未授予本地文件访问权限",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface
                        )
                        Text(
                            text = "未授予本地文件访问权限，无法读取或缓存本机音频。请点击下方按钮前往系统设置开启「所有文件访问权限」，返回后会自动检测权限并刷新列表。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                        HearthPillButton(
                            text = "立即前往授权",
                            onClick = onRequestFileAccess,
                            variant = HearthButtonVariant.Primary,
                            height = 44.dp,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    LocalLibraryEmptyState.NO_AUDIO_ROOT -> {
                        Text(
                            text = "暂无本地音频",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface
                        )
                        Text(
                            text = "权限已开启，可将音频放到 ${settings.rootDirPath} 后点击右上角刷新，或切换到「网盘资源」直接缓存音频。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                    }
                    LocalLibraryEmptyState.EMPTY_DIRECTORY -> {
                        Text(
                            text = "暂无本地音频",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface
                        )
                        Text(
                            text = "当前目录暂无本地音频",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                    }
                }
            }
        }
    } else {
        val totalCount = childFolders.size + tracks.size
        val extended = LocalHearthColors.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "共 $totalCount 项",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = extended.ink3,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "目录单击进入 · 音频点开操作",
                fontSize = 11.5.sp,
                color = extended.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 0.dp, bottom = XuntingDimens.FloatingNavBottomSpace)
        ) {
            itemsIndexed(childFolders, key = { _, it -> "local_folder_${it.id}" }) { index, folder ->
                LibraryGroupRowShell(
                    isFirst = index == 0,
                    isLast = tracks.isEmpty() && index == childFolders.lastIndex
                ) {
                    LocalFolderRow(
                        folder = folder,
                        onOpen = { viewModel.openFolder(folder.id) },
                        onMore = { onOpenFolderMenu(folder) }
                    )
                }
            }

            itemsIndexed(tracks, key = { _, it -> "local_track_${it.id}" }) { index, track ->
                LibraryGroupRowShell(
                    isFirst = childFolders.isEmpty() && index == 0,
                    isLast = index == tracks.lastIndex
                ) {
                    LocalTrackRow(
                        track = track,
                        onPlay = { viewModel.playTrack(track.id) },
                        onMore = { onOpenTrackMenu(track) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LocalFolderRow(
    folder: FolderEntity,
    onOpen: () -> Unit,
    onMore: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val subtitle = if (folder.isAlbum == 1) {
        buildString {
            append("专辑 · 断点第 ${folder.lastTrackIndex + 1} 集")
            if (folder.lastPositionMs > 0) append(" (${formatMs(folder.lastPositionMs)})")
            folder.defaultSpeed?.let { append(" · 默认 ${it}x") }
        }
    } else ""
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(onClick = onOpen)
            .padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.Folder,
                contentDescription = null,
                tint = if (extended.isDark) colors.primary else colors.onPrimaryContainer,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = folder.name,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        CompactActionIcon(
            icon = HearthIcons.MoreHorizontal,
            contentDescription = "目录操作",
            tint = extended.ink3,
            size = 36.dp,
            onClick = onMore
        )
    }
}

@Composable
private fun LocalTrackRow(
    track: TrackEntity,
    onPlay: () -> Unit,
    onMore: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val meta = buildString {
        append((track.format ?: "audio").uppercase())
        if (track.durationMs > 0) append(" · ${formatMs(track.durationMs)}")
        append(" · 已听 ${track.playCount} 遍")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(onClick = onPlay)
            .padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (track.isCorrupted == 1) extended.dangerSoft else colors.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.AudioFile,
                contentDescription = null,
                tint = if (track.isCorrupted == 1) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = track.title.ifBlank { track.fileName },
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (track.isCorrupted == 1) {
                    HearthCompactPill(
                        height = 19.dp,
                        shape = RoundedCornerShape(6.dp),
                        containerColor = extended.dangerSoft,
                        horizontalPadding = 5.dp
                    ) {
                        Text(
                            text = "疑似损坏",
                            fontSize = 10.5.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.error,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            Text(
                text = meta,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        CompactActionIcon(
            icon = HearthIcons.MoreHorizontal,
            contentDescription = "音频操作",
            tint = extended.ink3,
            size = 36.dp,
            onClick = onMore
        )
    }
}

@Composable
private fun LibraryUpRow(
    parentLabel: String,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HearthSurfaceCard(
        cornerRadius = 12.dp,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .padding(horizontal = 13.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = HearthIcons.ChevronLeft,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "返回上一级",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "「$parentLabel」",
                fontSize = 12.5.sp,
                color = LocalHearthColors.current.ink3,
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
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = rootLabel,
                fontSize = 13.5.sp,
                fontWeight = if (crumbs.isEmpty()) FontWeight.SemiBold else FontWeight.Medium,
                color = if (crumbs.isEmpty()) colors.onSurface else colors.primary,
                modifier = Modifier.clickable(enabled = crumbs.isNotEmpty()) { onRootClick() },
                maxLines = 1,
                softWrap = false
            )
            crumbs.forEachIndexed { index, crumb ->
                Text(
                    text = " / ",
                    fontSize = 12.5.sp,
                    color = extended.ink3
                )
                val isLast = index == crumbs.lastIndex
                Text(
                    text = crumb.label,
                    fontSize = 13.5.sp,
                    fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isLast) colors.onSurface else colors.primary,
                    modifier = Modifier.clickable { onCrumbClick(crumb) },
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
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
    onLargeDirectPlay: (WebDavEntry) -> Unit,
    onOpenEntryMenu: (WebDavEntry) -> Unit,
    onNavigateToCloudSettings: () -> Unit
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

    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    LibraryBreadcrumbRow(
        rootLabel = "全部网盘",
        crumbs = crumbs,
        onRootClick = { viewModel.loadCloudDir("/") },
        onCrumbClick = { crumb -> viewModel.loadCloudDir(crumb.value as String) }
    ) {
        HearthCompactPill(
            height = 32.dp,
            shape = CircleShape,
            containerColor = if (badgeFailure) extended.dangerSoft else colors.surface,
            borderColor = if (badgeFailure) Color.Transparent else extended.line,
            horizontalPadding = 10.dp,
            contentGap = 4.dp,
            onClick = onOpenTaskPanel
        ) {
            Icon(
                imageVector = HearthIcons.ListTasks,
                contentDescription = null,
                tint = if (badgeFailure) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "任务",
                fontSize = 12.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (badgeFailure) colors.error else colors.onSurface,
                maxLines = 1,
                softWrap = false
            )
            if (badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .size(17.dp)
                        .clip(CircleShape)
                        .background(if (badgeFailure) colors.error else colors.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        fontSize = 10.sp,
                        lineHeight = 11.sp,
                        color = if (badgeFailure) colors.onError else colors.onPrimary,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        // 零位移原地旋转刷新：已有列表绝不被顶开跳动
        HearthRotatingRefreshButton(
            refreshing = netdisk.loading,
            contentDescription = "刷新网盘目录",
            onClick = { viewModel.refreshCloudDir() }
        )
    }

    if (!atRoot) {
        LibraryUpRow(
            parentLabel = LibraryBackNavigationPolicy.cloudParentLabel(netdisk.path),
            onClick = {
                viewModel.loadCloudDir(LibraryBackNavigationPolicy.parentCloudPath(netdisk.path))
            }
        )
    }

    // 仅冷启动无已有列表时在列表区展示加载态；已有列表刷新时由右上角 ↻ 原地旋转提示
    if (netdisk.loading && netdisk.entries.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = colors.primary)
        }
        return
    }

    if (netdisk.entries.isEmpty()) {
        NetdiskEmptyStateCard(
            atRoot = atRoot,
            error = netdisk.error,
            onNavigateToCloudSettings = onNavigateToCloudSettings
        )
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "共 ${netdisk.entries.size} 项",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = extended.ink3,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = "目录单击进入 · 音频点开操作",
            fontSize = 11.5.sp,
            color = extended.ink3,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 0.dp, bottom = XuntingDimens.FloatingNavBottomSpace)
    ) {
        itemsIndexed(netdisk.entries, key = { _, it -> "cloud_${it.remotePath}_${it.isDirectory}" }) { index, entry ->
            val activeTask = findActiveCloudDownloadTask(downloadTasks, entry)
            val downloading = activeTask != null
            val scanning = cloudCacheScanningPath == entry.remotePath
            LibraryGroupRowShell(
                isFirst = index == 0,
                isLast = index == netdisk.entries.lastIndex
            ) {
                NetdiskEntryRow(
                    entry = entry,
                    atRoot = atRoot,
                    busy = downloading || scanning,
                    onClick = {
                        if (entry.isDirectory) {
                            viewModel.openCloudDir(entry)
                        } else if (shouldConfirmLargeCloudPlay(entry)) {
                            onLargeDirectPlay(entry)
                        } else {
                            viewModel.playCloudEntry(entry)
                        }
                    },
                    onCancelBusy = {
                        if (scanning) viewModel.cancelCloudCacheScan()
                        else activeTask?.let { viewModel.cancelDownloadTask(it.taskId) }
                    },
                    onMore = { onOpenEntryMenu(entry) }
                )
            }
        }
    }
}

@Composable
private fun NetdiskEntryRow(
    entry: WebDavEntry,
    atRoot: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    onCancelBusy: () -> Unit,
    onMore: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (entry.isDirectory) colors.primaryContainer else colors.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (entry.isDirectory) HearthIcons.Cloud else HearthIcons.AudioFile,
                contentDescription = null,
                tint = if (entry.isDirectory) {
                    if (extended.isDark) colors.primary else colors.onPrimaryContainer
                } else {
                    colors.onSurfaceVariant
                },
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = entry.name,
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = if (entry.isDirectory) FontWeight.SemiBold else FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!entry.isDirectory && entry.isCached) {
                    HearthCompactPill(
                        height = 19.dp,
                        shape = RoundedCornerShape(6.dp),
                        containerColor = colors.primaryContainer,
                        horizontalPadding = 5.dp
                    ) {
                        Text(
                            text = "已缓存",
                            fontSize = 10.5.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (extended.isDark) colors.primary else colors.onPrimaryContainer,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            if (!entry.isDirectory) {
                val meta = buildString {
                    append((entry.format.ifBlank { MediaFilter.extractExtension(entry.name) }).uppercase())
                    if (entry.fileSize > 0) append(" · ${formatBytes(entry.fileSize)}")
                }
                Text(
                    text = meta,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (atRoot) {
            Box(
                modifier = Modifier.size(36.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.ChevronRight,
                    contentDescription = "进入网盘目录",
                    tint = extended.ink3,
                    modifier = Modifier.size(17.dp)
                )
            }
        } else {
            if (busy) {
                CompactProgressCircle(onClick = onCancelBusy)
            }
            CompactActionIcon(
                icon = HearthIcons.MoreHorizontal,
                contentDescription = if (entry.isDirectory) "网盘目录操作" else "网盘音频操作",
                tint = extended.ink3,
                size = 36.dp,
                onClick = onMore
            )
        }
    }
}

private fun shouldConfirmLargeCloudPlay(entry: WebDavEntry): Boolean {
    if (entry.isCached || entry.isDirectory) return false
    if (entry.fileSize >= 50L * 1024L * 1024L) return true
    val ext = entry.format.ifBlank { MediaFilter.extractExtension(entry.name) }.lowercase()
    return ext in MediaFilter.VIDEO_AUDIO_EXTENSIONS
}

/** 列表行右侧紧凑图标按钮：禁用 M3 48dp 隐形撑高，确保 32dp 精确触控圆 */
@Composable
private fun CompactActionIcon(
    icon: ImageVector,
    contentDescription: String,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    size: Dp = 32.dp,
    onClick: () -> Unit
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun CompactProgressCircle(onClick: () -> Unit) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
        }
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
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthDialog(
        title = "缓存网盘目录？",
        onDismissRequest = onDismiss,
        confirmLabel = "开始缓存",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Primary,
        onConfirm = onConfirm
    ) {
        Text(
            text = dialog.entry.name,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.background)
                .border(1.dp, extended.line, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "扫描子目录 $subDirectoryCount 个（共 ${preview.totalDirs} 个目录） · 发现音视频 ${preview.scannedMediaFiles} 个",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
            )
            Text(
                text = "待缓存 ${preview.pendingCount} 个 · 已自动跳过 ${preview.alreadyCachedCount} 个",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
            )
            Text(
                text = "预计占用 ${formatBytes(preview.pendingBytes)} · 本机剩余 ${formatBytes(preview.freeStorageBytes)}",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
            )
        }
        if (preview.insufficientSpace) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(extended.dangerSoft)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "空间不足警告",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.error
                )
                Text(
                    text = "本机剩余空间低于待缓存体积 + 500MB 安全余量，建议先清理空间或减少缓存范围。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = colors.error
                )
            }
        }
        if (preview.truncatedByLimit) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(extended.dangerSoft)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "已达单次递归上限",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.error
                )
                Text(
                    text = "最多扫描 3 层 / 200 个文件，建议进入更具体的子目录分批缓存。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = colors.error
                )
            }
        } else if (preview.hasSubdirectories) {
            Text(
                text = "包含子目录：将按最多 3 层受控递归缓存，期间可在任务面板一键全部终止。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = extended.ink3
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CacheTaskSheet(
    tasks: List<DownloadTaskDto>,
    onDismiss: () -> Unit,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onClearFinished: () -> Unit,
    onCancelAll: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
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
    val downloadingCount = tasks.count { it.status == DownloadStatus.DOWNLOADING }
    val queuedCount = tasks.count { it.status == DownloadStatus.QUEUED }
    val failedCount = tasks.count { it.status == DownloadStatus.FAILED }
    val activeCount = downloadingCount + queuedCount
    val finishedCount = tasks.count {
        it.status == DownloadStatus.COMPLETED ||
            it.status == DownloadStatus.FAILED ||
            it.status == DownloadStatus.CANCELLED
    }
    var confirmCancelAll by remember { mutableStateOf(false) }
    LaunchedEffect(activeCount) {
        if (activeCount == 0) confirmCancelAll = false
    }

    HearthBottomSheet(
        title = "缓存任务管理",
        subtitle = "下载中 $downloadingCount · 排队 $queuedCount · 失败 $failedCount",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        footer = if (activeCount > 0 || finishedCount > 0) {
            {
                if (activeCount > 0) {
                    HearthPillButton(
                        text = "全部终止",
                        onClick = { confirmCancelAll = true },
                        variant = HearthButtonVariant.Danger,
                        height = 44.dp,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (finishedCount > 0) {
                    HearthPillButton(
                        text = "清空记录",
                        onClick = onClearFinished,
                        variant = HearthButtonVariant.Secondary,
                        height = 44.dp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else null
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (finishedCount > 0) {
                Text(
                    text = "仅清空历史记录，不会删除已缓存的本地文件",
                    fontSize = 12.sp,
                    color = extended.ink3
                )
            }
            if (activeCount > 0 && confirmCancelAll) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(extended.dangerSoft)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "确认全部终止？",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.error
                    )
                    Text(
                        text = "终止全部进行中与排队中的缓存任务并清理未完成临时文件？",
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = colors.error
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HearthPillButton(
                            text = "取消",
                            onClick = { confirmCancelAll = false },
                            variant = HearthButtonVariant.Secondary,
                            height = 36.dp,
                            modifier = Modifier.weight(1f)
                        )
                        HearthPillButton(
                            text = "确认全部终止",
                            onClick = {
                                confirmCancelAll = false
                                onCancelAll()
                            },
                            variant = HearthButtonVariant.Danger,
                            height = 36.dp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            if (sorted.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "当前暂无缓存任务",
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.ink3
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)
                ) {
                    items(sorted, key = { "task_${it.taskId}" }) { task ->
                        CacheTaskRow(task, onCancel, onRetry, onDelete)
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheTaskRow(
    task: DownloadTaskDto,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val (statusLabel, statusTone) = when (task.status) {
        DownloadStatus.DOWNLOADING -> "下载中" to HearthChipTone.AccentSoft
        DownloadStatus.QUEUED -> "排队中" to HearthChipTone.AmberSoft
        DownloadStatus.FAILED -> "失败" to HearthChipTone.DangerSoft
        DownloadStatus.COMPLETED -> "已完成" to HearthChipTone.AccentSoft
        DownloadStatus.CANCELLED -> "已取消" to HearthChipTone.SurfaceVariant
        else -> task.status to HearthChipTone.SurfaceVariant
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.background)
            .border(1.dp, extended.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = task.title.ifBlank { task.remotePath.substringAfterLast('/') },
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            HearthChip(
                text = statusLabel,
                tone = statusTone,
                height = 22.dp,
                horizontalPadding = 8.dp,
                fontSize = 11f
            )
        }
        val total = if (task.totalBytes > 0) task.totalBytes else task.expectedSize
        val progressFraction = when {
            task.status == DownloadStatus.COMPLETED -> 1f
            total > 0 -> (task.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(colors.primary)
                )
            }
        }
        Text(
            text = "文件 ${task.completedFiles}/${task.totalFiles.coerceAtLeast(1)} · " +
                "${formatBytes(task.downloadedBytes)} / ${if (total > 0) formatBytes(total) else "--"}" +
                if (task.speedBytesPerSec > 0) " · ${formatBytes(task.speedBytesPerSec)}/s" else "",
            fontSize = 11.5.sp,
            color = extended.ink3,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!task.errorMessage.isNullOrBlank()) {
            Text(
                text = task.errorMessage,
                fontSize = 11.5.sp,
                color = colors.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (task.status) {
                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                    HearthChip(
                        text = "取消",
                        tone = HearthChipTone.DangerSoft,
                        height = 28.dp,
                        horizontalPadding = 12.dp,
                        fontSize = 11.5f,
                        onClick = { onCancel(task.taskId) }
                    )
                }
                DownloadStatus.FAILED -> {
                    HearthChip(
                        text = "重试",
                        tone = HearthChipTone.AccentSoft,
                        height = 28.dp,
                        horizontalPadding = 12.dp,
                        fontSize = 11.5f,
                        onClick = { onRetry(task.taskId) }
                    )
                    HearthChip(
                        text = "移除",
                        tone = HearthChipTone.DangerSoft,
                        height = 28.dp,
                        horizontalPadding = 12.dp,
                        fontSize = 11.5f,
                        onClick = { onDelete(task.taskId) }
                    )
                }
                DownloadStatus.COMPLETED, DownloadStatus.CANCELLED -> {
                    HearthChip(
                        text = "移除",
                        tone = HearthChipTone.SurfaceVariant,
                        height = 28.dp,
                        horizontalPadding = 12.dp,
                        fontSize = 11.5f,
                        onClick = { onDelete(task.taskId) }
                    )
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
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthDialog(
        title = if (dialog.isFolder) "删除本地目录？" else "删除本地音频？",
        onDismissRequest = onDismiss,
        confirmLabel = "确认删除",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Danger,
        onConfirm = onConfirm
    ) {
        Text(
            text = dialog.targetName,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "将删除 ${preview.fileCount} 个本地文件，预计释放 ${formatBytes(preview.freedBytes)}。",
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = colors.onSurfaceVariant
        )
        if (preview.cachedTrackCount > 0) {
            Text(
                text = "其中 ${preview.cachedTrackCount} 集为网盘缓存：仅清除本地缓存，保留音频记录、播放进度与账本。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (preview.affectedScheduleStepCount > 0) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(extended.dangerSoft)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "当前有 ${preview.affectedScheduleStepCount} 条排课步骤正在使用此本地目录",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.error
                )
                if (preview.affectedScheduleNames.isNotEmpty()) {
                    Text(
                        text = preview.affectedScheduleNames.joinToString("、"),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.error
                    )
                }
                Text(
                    text = "删除后相关时段可能少播或空播，请确认后再继续。",
                    fontSize = 12.sp,
                    color = colors.error
                )
            }
        }
        Text(
            text = "只删除本机本地文件，不会删除网盘源文件。",
            fontSize = 12.sp,
            color = extended.ink3
        )
    }
}

/**
 * 网盘目录空态/错误态卡片（独立 Composable，消除未挂载 500 误报，右上角已有旋转刷新按钮）。
 */
@Composable
private fun NetdiskEmptyStateCard(
    atRoot: Boolean,
    error: String?,
    onNavigateToCloudSettings: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val hasError = !error.isNullOrBlank()
    HearthSurfaceCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = when {
                    atRoot && !hasError -> "暂未挂载网盘，绑定百度或夸克网盘后即可浏览并加入排课"
                    atRoot -> "网盘服务暂时不可用，请前往网盘设置检查"
                    else -> "当前目录为空"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (hasError) {
                Text(
                    text = error.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.error,
                    textAlign = TextAlign.Center
                )
            }
            if (atRoot || hasError) {
                HearthPillButton(
                    text = if (hasError) "去网盘设置" else "去绑定网盘",
                    onClick = onNavigateToCloudSettings,
                    variant = if (hasError) HearthButtonVariant.Secondary else HearthButtonVariant.Primary,
                    height = 40.dp,
                    modifier = Modifier.width(148.dp)
                )
            }
        }
    }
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
