package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.FolderEntity
import com.xunting.data.scanner.NaturalOrderComparator
import com.xunting.ui.theme.LocalHearthColors

/** 统一目录选择弹层的稳定高度比例，避免条目增减或切源时弹层跳动 */
internal const val AUDIO_FOLDER_PICKER_HEIGHT_FRACTION = 0.78f

/** 目录选择弹层的来源分段 */
internal enum class AudioFolderSourceTab {
    LOCAL,
    CLOUD
}

/** 统一目录选择弹层来源标签（与 Web 端目录选择弹层语义对齐） */
internal fun audioFolderSourceTabLabels(): List<String> = listOf("本地目录", "网盘目录")

/** 点击本地目录行的交互动作 */
internal enum class LocalFolderRowTapAction {
    ENTER_DIRECTORY,
    PICK_DIRECTORY,
    NONE
}

/** 弹层顶部标题：更换目录与新建/添加步骤区分文案 */
internal fun audioFolderPickerTitle(isChangingSource: Boolean): String =
    if (isChangingSource) "更换计划目录" else "选择音频目录"

/** 筛选当前父级下的本地子目录并按自然序排列 */
internal fun localFolderChildren(
    folders: List<FolderEntity>,
    currentId: Long?
): List<FolderEntity> = folders
    .filter { it.parentId == currentId }
    .sortedWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }

/** 判断本地目录是否还有子目录 */
internal fun localFolderHasChildren(
    folders: List<FolderEntity>,
    folderId: Long
): Boolean = folders.any { it.parentId == folderId }

/** 生成本地目录单行面包屑路径（带环路防护） */
internal fun localFolderBreadcrumb(
    foldersById: Map<Long, FolderEntity>,
    currentId: Long?
): String {
    if (currentId == null) return "全部目录"
    val chain = mutableListOf<String>()
    val visited = mutableSetOf<Long>()
    var id: Long? = currentId
    while (id != null && visited.add(id)) {
        val folder = foldersById[id] ?: break
        chain.add(0, folder.name)
        id = folder.parentId
    }
    return if (chain.isEmpty()) "全部目录" else chain.joinToString(" / ")
}

/** 获取本地目录的上一级目录 ID */
internal fun localFolderParentId(
    foldersById: Map<Long, FolderEntity>,
    currentId: Long?
): Long? = currentId?.let { foldersById[it]?.parentId }

/** 判断本地目录是否可直接作为播放专辑被选中 */
internal fun isLocalFolderSelectable(
    folder: FolderEntity,
    playableAlbumIds: Set<Long>
): Boolean = folder.isAlbum == 1 && folder.id in playableAlbumIds

/** 决定点击本地目录整行时的行为：有子目录优先进入；叶子可播专辑直接选中 */
internal fun resolveLocalFolderRowTap(
    hasChildren: Boolean,
    isSelectable: Boolean
): LocalFolderRowTapAction = when {
    hasChildren -> LocalFolderRowTapAction.ENTER_DIRECTORY
    isSelectable -> LocalFolderRowTapAction.PICK_DIRECTORY
    else -> LocalFolderRowTapAction.NONE
}

/** 计算网盘路径的上一级目录，根目录与空串统一返回 "/" */
internal fun cloudParentPath(path: String): String {
    val trimmed = path.trim().trimEnd('/')
    if (trimmed.isEmpty() || trimmed == "/") return "/"
    val index = trimmed.lastIndexOf('/')
    return if (index <= 0) "/" else trimmed.substring(0, index)
}

/** 提取网盘目录展示名，根目录兜底为「网盘目录」 */
internal fun cloudDirDisplayName(path: String): String =
    path.trim().trim('/').substringAfterLast('/').ifBlank { "网盘目录" }

/** 网盘底部「选择此目录」按钮可用性：仅在加载中或报错时禁用，空子目录允许直接选中 */
internal fun isCloudPickEnabled(loading: Boolean, error: String?): Boolean =
    !loading && error == null

/**
 * 炉边 v3 统一音频目录选择弹层：
 * - 对齐 Web 新版 1×2 顶部分段轨（本机目录 | 网盘目录）
 * - 固定 0.78f 屏高，切源与进出子目录外框零跳动
 * - 暖底 18dp 圆角列表卡 + 1dp 描边 + 行间细线
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioFolderPickerSheet(
    folders: List<FolderEntity>,
    playableAlbumIds: Set<Long>,
    loadCloudDirs: suspend (String) -> List<CloudFolderEntry>,
    isChangingSource: Boolean = false,
    initialTab: AudioFolderSourceTab = AudioFolderSourceTab.LOCAL,
    onDismiss: () -> Unit,
    onPickLocal: (FolderEntity) -> Unit,
    onPickCloud: (remotePath: String, name: String) -> Unit
) {
    var sourceTab by remember { mutableStateOf(initialTab) }

    // 本地目录浏览状态
    var localCurrentId by remember { mutableStateOf<Long?>(null) }
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val localChildren = remember(folders, localCurrentId) {
        localFolderChildren(folders, localCurrentId)
    }
    val localBreadcrumb = remember(foldersById, localCurrentId) {
        localFolderBreadcrumb(foldersById, localCurrentId)
    }
    val localScrollState = rememberScrollState()
    LaunchedEffect(localCurrentId) {
        localScrollState.scrollTo(0)
    }

    // 网盘目录浏览与懒加载状态（切到网盘 tab 时才发起请求）
    var cloudPath by remember { mutableStateOf("/") }
    var cloudEntries by remember { mutableStateOf<List<CloudFolderEntry>>(emptyList()) }
    var cloudLoading by remember { mutableStateOf(false) }
    var cloudError by remember { mutableStateOf<String?>(null) }
    var cloudReloadNonce by remember { mutableIntStateOf(0) }
    var lastLoadedCloudKey by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val cloudScrollState = rememberScrollState()
    LaunchedEffect(cloudPath) {
        cloudScrollState.scrollTo(0)
    }
    LaunchedEffect(sourceTab, cloudPath, cloudReloadNonce) {
        if (sourceTab != AudioFolderSourceTab.CLOUD) return@LaunchedEffect
        val requestKey = cloudPath to cloudReloadNonce
        if (lastLoadedCloudKey == requestKey && cloudError == null) return@LaunchedEffect
        cloudLoading = true
        cloudError = null
        runCatching { loadCloudDirs(cloudPath) }
            .onSuccess { entries ->
                cloudEntries = entries
                lastLoadedCloudKey = requestKey
            }
            .onFailure { throwable ->
                cloudEntries = emptyList()
                cloudError = throwable.message?.takeIf { it.isNotBlank() } ?: "网盘连接失败"
                lastLoadedCloudKey = null
            }
        cloudLoading = false
    }

    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    HearthBottomSheet(
        title = audioFolderPickerTitle(isChangingSource),
        onDismissRequest = onDismiss,
        sheetHeightFraction = AUDIO_FOLDER_PICKER_HEIGHT_FRACTION,
        footer = if (sourceTab == AudioFolderSourceTab.CLOUD) {
            {
                HearthPillButton(
                    text = "选择此目录",
                    onClick = { onPickCloud(cloudPath, cloudDirDisplayName(cloudPath)) },
                    variant = HearthButtonVariant.Primary,
                    height = 44.dp,
                    enabled = isCloudPickEnabled(cloudLoading, cloudError),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            null
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 炉边 v3 统一 1×2 来源切换分段轨
            HearthSegmentedControl(
                options = audioFolderSourceTabLabels(),
                selectedIndex = if (sourceTab == AudioFolderSourceTab.CLOUD) 1 else 0,
                onSelect = { index ->
                    sourceTab = if (index == 1) {
                        AudioFolderSourceTab.CLOUD
                    } else {
                        AudioFolderSourceTab.LOCAL
                    }
                },
                height = 38.dp,
                fontSize = 13.5f
            )

            // 紧凑单行面包屑 / 返回上级栏（固定不随列表滚动）
            FolderBreadcrumbBar(
                showBack = if (sourceTab == AudioFolderSourceTab.CLOUD) {
                    cloudPath != "/"
                } else {
                    localCurrentId != null
                },
                pathText = if (sourceTab == AudioFolderSourceTab.CLOUD) {
                    cloudPath
                } else {
                    localBreadcrumb
                },
                onBack = {
                    if (sourceTab == AudioFolderSourceTab.CLOUD) {
                        cloudPath = cloudParentPath(cloudPath)
                    } else {
                        localCurrentId = localFolderParentId(foldersById, localCurrentId)
                    }
                }
            )

            if (sourceTab == AudioFolderSourceTab.CLOUD) {
                Text(
                    text = "只同步目录与音频信息，不下载音频；请进入具体专辑目录再选择。",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = extended.ink3
                )
            }

            // 中间可滚动目录区域，填满固定高度弹层的剩余空间
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (sourceTab == AudioFolderSourceTab.LOCAL) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(localScrollState)
                            .padding(bottom = 8.dp)
                    ) {
                        if (localChildren.isEmpty()) {
                            FolderPickerStatusCard(
                                title = "该目录下没有子目录",
                                subtitle = if (localCurrentId == null) {
                                    "请先在「资源」页添加或扫描本地音频目录"
                                } else {
                                    "可返回上一级选择其他目录"
                                }
                            )
                        } else {
                            FolderPickerGroupCard {
                                localChildren.forEachIndexed { idx, folder ->
                                    if (idx > 0) FolderPickerCardDivider()
                                    val hasChildren = localFolderHasChildren(folders, folder.id)
                                    val isSelectable = isLocalFolderSelectable(folder, playableAlbumIds)
                                    val tapAction = resolveLocalFolderRowTap(hasChildren, isSelectable)
                                    LocalFolderPickerRow(
                                        name = folder.name,
                                        hasChildren = hasChildren,
                                        isSelectable = isSelectable,
                                        enabled = tapAction != LocalFolderRowTapAction.NONE,
                                        onRowClick = {
                                            when (tapAction) {
                                                LocalFolderRowTapAction.ENTER_DIRECTORY -> {
                                                    localCurrentId = folder.id
                                                }
                                                LocalFolderRowTapAction.PICK_DIRECTORY -> {
                                                    onPickLocal(folder)
                                                }
                                                LocalFolderRowTapAction.NONE -> Unit
                                            }
                                        },
                                        onPickClick = { onPickLocal(folder) }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(cloudScrollState)
                            .padding(bottom = 8.dp)
                    ) {
                        when {
                            cloudLoading -> FolderPickerLoadingCard()
                            cloudError != null -> FolderPickerErrorCard(
                                message = cloudError ?: "网盘连接失败",
                                onRetry = {
                                    lastLoadedCloudKey = null
                                    cloudReloadNonce += 1
                                }
                            )
                            cloudEntries.isEmpty() -> FolderPickerStatusCard(
                                title = "该目录下没有子目录",
                                subtitle = "若当前目录就是音频专辑，可直接点击下方「选择此目录」"
                            )
                            else -> FolderPickerGroupCard {
                                cloudEntries.forEachIndexed { idx, entry ->
                                    if (idx > 0) FolderPickerCardDivider()
                                    CloudFolderPickerRow(
                                        name = entry.name,
                                        onClick = { cloudPath = entry.path }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderBreadcrumbBar(
    showBack: Boolean,
    pathText: String,
    onBack: () -> Unit
) {
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (showBack) {
            HearthChip(
                text = "上一级",
                icon = HearthIcons.ChevronLeft,
                tone = HearthChipTone.SurfaceVariant,
                height = 28.dp,
                horizontalPadding = 10.dp,
                fontSize = 11.5f,
                onClick = onBack
            )
        }
        Text(
            text = pathText,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            color = extended.ink3
        )
    }
}

/** 炉边 v3 暖底圆角目录列表卡（18dp 圆角 + 1dp 描边） */
@Composable
private fun FolderPickerGroupCard(
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.background)
            .border(1.dp, extended.line, shape),
        content = content
    )
}

@Composable
private fun FolderPickerCardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 46.dp),
        thickness = 1.dp,
        color = LocalHearthColors.current.line
    )
}

@Composable
private fun LocalFolderPickerRow(
    name: String,
    hasChildren: Boolean,
    isSelectable: Boolean,
    enabled: Boolean,
    onRowClick: () -> Unit,
    onPickClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val iconTint = if (hasChildren || isSelectable) colors.primary else extended.ink3
    val textTint = if (hasChildren || isSelectable) colors.onSurface else extended.ink3

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(enabled = enabled, onClick = onRowClick)
            .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = HearthIcons.Folder,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = name,
            modifier = Modifier.weight(1f),
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            color = textTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (hasChildren) {
            Text(
                text = "进入 ›",
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                color = extended.ink3,
                maxLines = 1,
                softWrap = false
            )
        }
        if (isSelectable) {
            HearthPillButton(
                text = "选择",
                onClick = onPickClick,
                variant = HearthButtonVariant.Primary,
                height = 30.dp,
                horizontalPadding = 12.dp,
                fontSize = 12.5f
            )
        }
    }
}

@Composable
private fun CloudFolderPickerRow(
    name: String,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = HearthIcons.Folder,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = name,
            modifier = Modifier.weight(1f),
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "进入 ›",
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            color = extended.ink3,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun FolderPickerLoadingCard() {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    FolderPickerGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = colors.primary
            )
            Text(
                text = "正在读取网盘目录…",
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                color = extended.ink3
            )
        }
    }
}

@Composable
private fun FolderPickerStatusCard(
    title: String,
    subtitle: String? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    FolderPickerGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = HearthIcons.Folder,
                contentDescription = null,
                tint = extended.ink3,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = title,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariant
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = extended.ink3
                )
            }
        }
    }
}

@Composable
private fun FolderPickerErrorCard(
    message: String,
    onRetry: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(extended.dangerSoft)
            .border(1.dp, colors.error.copy(alpha = 0.2f), shape)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = HearthIcons.AlertCircle,
            contentDescription = null,
            tint = colors.error,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colors.error
        )
        HearthChip(
            text = "重试",
            tone = HearthChipTone.Surface,
            height = 28.dp,
            horizontalPadding = 12.dp,
            fontSize = 12f,
            onClick = onRetry
        )
    }
}
