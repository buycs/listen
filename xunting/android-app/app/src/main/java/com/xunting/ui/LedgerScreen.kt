package com.xunting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.remote.PeriodStatsDto
import com.xunting.remote.PlayRecordDto
import com.xunting.remote.StatsResponseDto
import com.xunting.remote.TodayAlbumDto
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val ROLE_FILTER_ALL = "ALL"

/**
 * 独立全屏「熏听账本」二级页（对齐 Web v230，全部来自真实本地数据库聚合）：
 * - 顶部固定吸顶 HearthTopBar（仅保留返回键与标题，刷新按钮下移至「今日有效熏听」标题行右侧）；
 * - 多孩角色筛选胶囊（支持携目标孩子 ID 自动选中）、4 周期分段切换（今日/近7天/本月/全部）；
 * - 紧凑两行横滑专辑卡、Canvas 柱状图与 5 级热力图点击下钻、收听流水（时间正下方紧凑孩子色点标孩 + 删除确认）。
 */
@Composable
fun LedgerScreen(
    viewModel: MainViewModel,
    initialRoleId: String? = null,
    onBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    val stats by viewModel.ledgerStats.collectAsState()
    val statsAppliedRoleFilter by viewModel.ledgerStatsRoleFilter.collectAsState()
    val loading by viewModel.ledgerLoading.collectAsState()
    val dayLogs by viewModel.ledgerDayLogs.collectAsState()
    val dayLogsLoading by viewModel.ledgerDayLogsLoading.collectAsState()

    var roleFilter by rememberSaveable(initialRoleId) {
        mutableStateOf(initialRoleId?.takeIf { it.isNotBlank() } ?: ROLE_FILTER_ALL)
    }
    var periodIndex by rememberSaveable { mutableIntStateOf(0) } // 0=今日 1=近7天 2=本月 3=全部
    var selectedDate by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedMonth by rememberSaveable { mutableStateOf<String?>(null) }
    var todayExpanded by rememberSaveable { mutableStateOf(false) }
    var rankMode by rememberSaveable { mutableIntStateOf(0) } // 0=按专辑 1=按单曲

    var showGoalEditor by remember { mutableStateOf(false) }
    var editingRolesRecord by remember { mutableStateOf<PlayRecordDto?>(null) }
    var deletingRecord by remember { mutableStateOf<PlayRecordDto?>(null) }

    val activeRoles = remember(settings.childRoles, stats?.roles) {
        if (settings.childRoles.isNotEmpty()) settings.childRoles else stats?.roles.orEmpty()
    }
    val multiRoleEnabled = ChildRolePolicy.isMultiRoleEnabled(activeRoles)

    LaunchedEffect(multiRoleEnabled, activeRoles) {
        if (!multiRoleEnabled) {
            if (roleFilter != ROLE_FILTER_ALL) roleFilter = ROLE_FILTER_ALL
        } else if (roleFilter != ROLE_FILTER_ALL) {
            if (activeRoles.none { it.id == roleFilter }) roleFilter = ROLE_FILTER_ALL
        }
    }

    val apiRoleFilter = if (roleFilter == ROLE_FILTER_ALL) null else roleFilter
    val statsMatchesRole = stats != null && statsAppliedRoleFilter == apiRoleFilter
    val reloadStats: () -> Unit = {
        viewModel.loadLedgerStats(apiRoleFilter)
        selectedDate?.let { d -> viewModel.loadLedgerDayLogs(d, apiRoleFilter) }
    }

    LaunchedEffect(apiRoleFilter) {
        viewModel.loadLedgerStats(apiRoleFilter)
        selectedDate?.let { d -> viewModel.loadLedgerDayLogs(d, apiRoleFilter) }
    }

    BackHandler(onBack = onBack)

    val colors = MaterialTheme.colorScheme
    val activeRoleObj = activeRoles.firstOrNull { it.id == roleFilter }
    val activeDailyTarget = (activeRoleObj?.dailyTargetMinutes
        ?: stats?.dailyTargetMinutes
        ?: settings.dailyTargetMinutes).coerceIn(5, 600)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        HearthTopBar(
            title = "熏听账本",
            onBack = onBack,
            onToggleTheme = null,
            containerColor = colors.background,
            includeStatusBarsPadding = true
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
        ) {
            LedgerMainBody(
                stats = stats,
                statsMatchesRole = statsMatchesRole,
                loading = loading,
                dayLogs = dayLogs,
                dayLogsLoading = dayLogsLoading,
                roles = activeRoles,
                multiRoleEnabled = multiRoleEnabled,
                roleFilter = roleFilter,
                activeRoleName = activeRoleObj?.name,
                activeDailyTarget = activeDailyTarget,
                periodIndex = periodIndex,
                selectedDate = selectedDate,
                selectedMonth = selectedMonth,
                todayExpanded = todayExpanded,
                rankMode = rankMode,
                onSelectRoleFilter = { next ->
                    if (roleFilter != next) {
                        roleFilter = next
                        todayExpanded = false
                    }
                },
                onSelectPeriod = { next ->
                    periodIndex = next
                    selectedDate = null
                    selectedMonth = null
                },
                onOpenGoalEditor = { showGoalEditor = true },
                onToggleTodayExpanded = { todayExpanded = !todayExpanded },
                onSelectDate = { dateStr ->
                    selectedDate = dateStr
                    selectedMonth = null
                    viewModel.loadLedgerDayLogs(dateStr, apiRoleFilter)
                },
                onClearDateFilter = { selectedDate = null },
                onSelectMonth = { monthStr ->
                    selectedMonth = monthStr
                    selectedDate = null
                },
                onSelectRankMode = { rankMode = it },
                onOpenRolePicker = { rec -> editingRolesRecord = rec },
                onRequestDeleteRecord = { rec -> deletingRecord = rec },
                onRefresh = reloadStats
            )
        }
    }

    if (showGoalEditor) {
        LedgerGoalEditorDialog(
            role = activeRoleObj,
            initialTargetMinutes = activeDailyTarget,
            onDismiss = { showGoalEditor = false },
            onSave = { newTarget ->
                showGoalEditor = false
                if (activeRoleObj != null) {
                    viewModel.upsertChildRole(activeRoleObj.copy(dailyTargetMinutes = newTarget))
                } else {
                    viewModel.setDailyTargetMinutes(newTarget)
                }
                viewModel.loadLedgerStats(apiRoleFilter)
            }
        )
    }

    editingRolesRecord?.let { rec ->
        LedgerRecordRoleSheet(
            record = rec,
            roles = activeRoles,
            onDismiss = { editingRolesRecord = null },
            onSave = { nextIds ->
                editingRolesRecord = null
                viewModel.updatePlayLogRoles(rec.logId, nextIds) {
                    viewModel.showToast("角色标签已保存")
                    reloadStats()
                }
            }
        )
    }

    deletingRecord?.let { rec ->
        HearthConfirmDialog(
            title = "删除此条收听记录？",
            message = "「${rec.title}」将从熏听账本中移除并安全扣减 1 遍收听次数（不删除音频文件）。",
            confirmLabel = "删除",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = {
                deletingRecord = null
                viewModel.deletePlayLog(rec.logId) {
                    viewModel.showToast("已删除该条收听记录")
                    reloadStats()
                }
            },
            onDismiss = { deletingRecord = null }
        )
    }
}

@Composable
private fun LedgerMainBody(
    stats: StatsResponseDto?,
    statsMatchesRole: Boolean,
    loading: Boolean,
    dayLogs: List<PlayRecordDto>,
    dayLogsLoading: Boolean,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    roleFilter: String,
    activeRoleName: String?,
    activeDailyTarget: Int,
    periodIndex: Int,
    selectedDate: String?,
    selectedMonth: String?,
    todayExpanded: Boolean,
    rankMode: Int,
    onSelectRoleFilter: (String) -> Unit,
    onSelectPeriod: (Int) -> Unit,
    onOpenGoalEditor: () -> Unit,
    onToggleTodayExpanded: () -> Unit,
    onSelectDate: (String) -> Unit,
    onClearDateFilter: () -> Unit,
    onSelectMonth: (String) -> Unit,
    onSelectRankMode: (Int) -> Unit,
    onOpenRolePicker: (PlayRecordDto) -> Unit,
    onRequestDeleteRecord: (PlayRecordDto) -> Unit,
    onRefresh: () -> Unit
) {
    val extended = LocalHearthColors.current
    val s = stats

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (multiRoleEnabled) {
            LedgerRoleFilterStrip(
                roles = roles,
                selectedFilter = roleFilter,
                onSelect = onSelectRoleFilter
            )
        }

        Box(modifier = Modifier.padding(horizontal = XuntingDimens.PageHorizontal)) {
            HearthSegmentedControl(
                options = listOf("今日", "近7天", "本月", "全部"),
                selectedIndex = periodIndex,
                onSelect = onSelectPeriod
            )
        }

        if (s == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = XuntingDimens.PageHorizontal, vertical = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (loading) "正在汇总熏听账本…" else "暂无熏听账本数据",
                    fontSize = 13.5.sp,
                    color = extended.ink3
                )
            }
            return
        }

        when (periodIndex) {
            0 -> LedgerTodaySection(
                stats = s,
                roles = roles,
                multiRoleEnabled = multiRoleEnabled,
                dailyTarget = activeDailyTarget,
                expanded = todayExpanded,
                loading = loading,
                onRefresh = onRefresh,
                onOpenGoalEditor = onOpenGoalEditor,
                onToggleExpanded = onToggleTodayExpanded,
                onOpenRolePicker = onOpenRolePicker,
                onRequestDeleteRecord = onRequestDeleteRecord
            )
            1 -> LedgerWeekSection(
                stats = s,
                roles = roles,
                multiRoleEnabled = multiRoleEnabled,
                dailyTarget = activeDailyTarget,
                selectedDate = selectedDate,
                dayLogs = dayLogs,
                dayLogsLoading = dayLogsLoading,
                onOpenGoalEditor = onOpenGoalEditor,
                onSelectDate = onSelectDate,
                onClearDateFilter = onClearDateFilter,
                onRequestDeleteRecord = onRequestDeleteRecord
            )
            2 -> LedgerMonthSection(
                stats = s,
                roles = roles,
                multiRoleEnabled = multiRoleEnabled,
                dailyTarget = activeDailyTarget,
                selectedDate = selectedDate,
                dayLogs = dayLogs,
                dayLogsLoading = dayLogsLoading,
                onSelectDate = onSelectDate,
                onClearDateFilter = onClearDateFilter,
                onRequestDeleteRecord = onRequestDeleteRecord
            )
            else -> LedgerAllSection(
                stats = s,
                selectedMonth = selectedMonth,
                onSelectMonth = onSelectMonth
            )
        }

        val periodData = resolvePeriodData(s, periodIndex)
        val periodLabel = listOf("今日", "近 7 天", "本月", "全部").getOrElse(periodIndex) { "今日" }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = XuntingDimens.PageHorizontal),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (periodIndex != 0) {
                LedgerMilestoneCard(totalMinutes = s.totalMinutes)
            }
            if (periodIndex != 0 || periodData.bySubject.any { it.minutes > 0 }) {
                LedgerSubjectBreakdownCard(
                    periodLabel = periodLabel,
                    subjects = periodData.bySubject
                )
            }
            if (periodIndex != 0) {
                LedgerTimeOfDayGrid(
                    periodLabel = periodLabel,
                    timeOfDay = periodData.timeOfDay
                )
                LedgerMasteryRankCard(
                    rankMode = rankMode,
                    onSelectRankMode = onSelectRankMode,
                    albums = if (statsMatchesRole) s.albums else emptyList(),
                    topTracks = if (statsMatchesRole) s.topTracks else emptyList(),
                    activeRoleName = activeRoleName
                )
            }
        }
    }
}

/** 顶部角色筛选横滑胶囊 */
@Composable
private fun LedgerRoleFilterStrip(
    roles: List<ChildRole>,
    selectedFilter: String,
    onSelect: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = XuntingDimens.PageHorizontal),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HearthChip(
            text = "全部",
            tone = if (selectedFilter == ROLE_FILTER_ALL) HearthChipTone.AccentSoft else HearthChipTone.Surface,
            height = 32.dp,
            horizontalPadding = 12.dp,
            fontSize = 12.5f,
            onClick = { onSelect(ROLE_FILTER_ALL) }
        )
        roles.forEach { role ->
            val selected = selectedFilter == role.id
            HearthCompactPill(
                height = 32.dp,
                containerColor = if (selected) colors.primaryContainer else colors.surface,
                borderColor = if (selected) Color.Transparent else extended.line,
                horizontalPadding = 11.dp,
                contentGap = 6.dp,
                onClick = { onSelect(role.id) }
            ) {
                RoleColorDot(colorHex = role.colorHex, size = 8.dp)
                Text(
                    text = role.name,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/** 周期 0：今日视图（Hero + 横滑专辑卡 + 今日收听流水） */
@Composable
private fun LedgerTodaySection(
    stats: StatsResponseDto,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    dailyTarget: Int,
    expanded: Boolean,
    loading: Boolean,
    onRefresh: () -> Unit,
    onOpenGoalEditor: () -> Unit,
    onToggleExpanded: () -> Unit,
    onOpenRolePicker: (PlayRecordDto) -> Unit,
    onRequestDeleteRecord: (PlayRecordDto) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val todayMin = stats.todayMinutes.coerceAtLeast(0)
    val fraction = (todayMin.toFloat() / dailyTarget.toFloat()).coerceIn(0f, 1f)
    val remain = (dailyTarget - todayMin).coerceAtLeast(0)
    val streak = remember(stats.daily, todayMin, dailyTarget) {
        computeLedgerStreak(stats.daily, todayMin, dailyTarget)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "今日有效熏听",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            HearthRotatingRefreshButton(
                refreshing = loading,
                contentDescription = "刷新熏听账本",
                onClick = onRefresh
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "$todayMin",
                fontSize = 40.sp,
                lineHeight = 44.sp,
                fontWeight = FontWeight.Light,
                color = colors.onSurface,
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "分钟",
                fontSize = 15.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp)
            )
            Spacer(modifier = Modifier.weight(1f))
            HearthCompactPill(
                height = 30.dp,
                containerColor = colors.surface,
                borderColor = extended.line,
                horizontalPadding = 10.dp,
                contentGap = 4.dp,
                onClick = onOpenGoalEditor
            ) {
                Icon(
                    imageVector = HearthIcons.Sliders,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "目标 $dailyTarget 分",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(colors.surfaceVariant)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(colors.primary)
            )
        }
        Text(
            text = "连续达标 ${streak.current} 天 · 历史最长 ${streak.longest} 天 · " +
                if (remain == 0) "已达标" else "还差 $remain 分",
            fontSize = 12.5.sp,
            color = extended.ink3,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
        )
    }

    if (stats.todayAlbums.isNotEmpty()) {
        LedgerTodayAlbumStrip(albums = stats.todayAlbums)
    }

    val allRecords = stats.todayRecords
    val visibleRecords = if (expanded) allRecords else allRecords.take(12)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HearthSectionHeader(
            title = "今日收听流水",
            trailing = {
                Text(
                    text = if (allRecords.isNotEmpty()) "共 ${allRecords.size} 首" else "满 30 秒计入",
                    fontSize = 12.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                )
            }
        )
        LedgerPlayRecordListCard(
            records = visibleRecords,
            roles = roles,
            multiRoleEnabled = multiRoleEnabled,
            emptyText = "今天还没有有效收听记录，满 30 秒自动计入。",
            onOpenRolePicker = onOpenRolePicker,
            onRequestDelete = onRequestDeleteRecord
        )
        if (allRecords.size > 12) {
            HearthPillButton(
                text = if (expanded) "收起明细" else "展开全部 ${allRecords.size} 条",
                onClick = onToggleExpanded,
                variant = HearthButtonVariant.Secondary,
                height = 38.dp,
                fontSize = 13f,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** 紧凑两行横滑专辑卡（LazyRow，固定宽度 136dp，单行省略不折行错位） */
@Composable
private fun LedgerTodayAlbumStrip(albums: List<TodayAlbumDto>) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HearthSectionHeader(
            title = "今日听过专辑（${albums.size}）",
            modifier = Modifier.padding(horizontal = XuntingDimens.PageHorizontal),
            trailing = { Text(text = "横向滑动", fontSize = 12.sp, color = extended.ink3) }
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = XuntingDimens.PageHorizontal),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(albums, key = { "today_album_${it.name}" }) { al ->
                HearthSurfaceCard(
                    cornerRadius = 14.dp,
                    modifier = Modifier.width(136.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = al.name,
                            fontSize = 13.5.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${if (al.minutes > 0) "${al.minutes} 分钟" else "<1 分钟"} · ${al.playCount} 首",
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** 周期 1：近 7 天视图 */
@Composable
private fun LedgerWeekSection(
    stats: StatsResponseDto,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    dailyTarget: Int,
    selectedDate: String?,
    dayLogs: List<PlayRecordDto>,
    dayLogsLoading: Boolean,
    onOpenGoalEditor: () -> Unit,
    onSelectDate: (String) -> Unit,
    onClearDateFilter: () -> Unit,
    onRequestDeleteRecord: (PlayRecordDto) -> Unit
) {
    val weekDays = remember(stats.daily) { buildLedgerWeekDays(stats.daily) }
    val weekMin = stats.weekStats?.minutes ?: stats.weekMinutes
    val prevWeek = remember(stats.daily) { computePreviousWeekMinutes(stats.daily) }
    val deltaText = if (prevWeek != null && prevWeek > 0) {
        val currentSum = weekDays.sumOf { it.minutes }
        val delta = (((currentSum - prevWeek).toFloat() / prevWeek) * 100f).roundToInt()
        "较前 7 天 ${if (delta >= 0) "+" else ""}$delta%"
    } else {
        "近 7 天累计"
    }
    val hitDays = weekDays.count { it.minutes >= dailyTarget }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        LedgerPeriodStatHero(
            eyebrow = deltaText,
            totalText = formatLedgerCompactDuration(weekMin),
            avgLabel = "日均",
            avgValue = "${(weekMin / 7f).roundToInt()}分",
            extraLabel = "达标天数",
            extraValue = "$hitDays/7天"
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HearthSectionHeader(
                title = "每日熏听",
                trailing = {
                    HearthCompactPill(
                        height = 26.dp,
                        containerColor = Color.Transparent,
                        horizontalPadding = 6.dp,
                        contentGap = 3.dp,
                        onClick = onOpenGoalEditor
                    ) {
                        Icon(
                            imageVector = HearthIcons.Sliders,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "目标 $dailyTarget 分",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                }
            )
            LedgerWeeklyBarChart(
                days = weekDays,
                goalMinutes = dailyTarget,
                selectedDate = selectedDate,
                onSelectDate = onSelectDate
            )
            if (selectedDate == null) {
                Text(
                    text = "点击柱子展开当日音频流水明细",
                    fontSize = 12.sp,
                    color = LocalHearthColors.current.ink3
                )
            } else {
                LedgerDayDrilldownBlock(
                    dateStr = selectedDate,
                    stats = stats,
                    dayLogs = dayLogs,
                    dayLogsLoading = dayLogsLoading,
                    roles = roles,
                    multiRoleEnabled = multiRoleEnabled,
                    onClear = onClearDateFilter,
                    onRequestDelete = onRequestDeleteRecord
                )
            }
        }

        stats.scheduleHealth?.let { health ->
            LedgerScheduleHealthCard(health = health)
        }
    }
}

/** 周期 2：本月视图（5 级热力图下钻 + 近 5 周趋势） */
@Composable
private fun LedgerMonthSection(
    stats: StatsResponseDto,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    dailyTarget: Int,
    selectedDate: String?,
    dayLogs: List<PlayRecordDto>,
    dayLogsLoading: Boolean,
    onSelectDate: (String) -> Unit,
    onClearDateFilter: () -> Unit,
    onRequestDeleteRecord: (PlayRecordDto) -> Unit
) {
    val today = remember { LocalDate.now() }
    val monthKey = remember(today) { String.format(Locale.US, "%04d-%02d", today.year, today.monthValue) }
    val monthMin = stats.monthStats?.minutes ?: 0
    val elapsed = today.dayOfMonth.coerceAtLeast(1)
    val hitDays = remember(stats.daily, monthKey, dailyTarget) {
        stats.daily.count { it.date.startsWith(monthKey) && it.minutes >= dailyTarget }
    }
    val monthCells = remember(stats.daily, dailyTarget) { buildLedgerMonthCells(stats.daily, dailyTarget) }
    val trendPoints = remember(stats.daily) { buildLedgerWeeklyTrend(stats.daily) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        LedgerPeriodStatHero(
            eyebrow = "${today.monthValue}月打卡",
            totalText = formatLedgerCompactDuration(monthMin),
            avgLabel = "日均",
            avgValue = "${(monthMin.toFloat() / elapsed).roundToInt()}分",
            extraLabel = "达标天数",
            extraValue = "$hitDays/${elapsed}天"
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HearthSectionHeader(
                title = "打卡热力图",
                trailing = { Text(text = "点日期看明细", fontSize = 12.sp, color = LocalHearthColors.current.ink3) }
            )
            LedgerMonthlyHeatmap(
                cells = monthCells,
                selectedDate = selectedDate,
                onSelectDate = onSelectDate
            )
            if (selectedDate != null) {
                LedgerDayDrilldownBlock(
                    dateStr = selectedDate,
                    stats = stats,
                    dayLogs = dayLogs,
                    dayLogsLoading = dayLogsLoading,
                    roles = roles,
                    multiRoleEnabled = multiRoleEnabled,
                    onClear = onClearDateFilter,
                    onRequestDelete = onRequestDeleteRecord
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HearthSectionHeader(
                title = "近 5 周趋势",
                trailing = { Text(text = "按周汇总", fontSize = 12.sp, color = LocalHearthColors.current.ink3) }
            )
            LedgerWeeklyTrendChart(points = trendPoints)
        }
    }
}

/** 周期 3：全部视图 */
@Composable
private fun LedgerAllSection(
    stats: StatsResponseDto,
    selectedMonth: String?,
    onSelectMonth: (String) -> Unit
) {
    val allMin = stats.allStats?.minutes ?: stats.totalMinutes
    val avg90 = if (stats.daily.isNotEmpty()) {
        (stats.daily.sumOf { it.minutes }.toFloat() / stats.daily.size).roundToInt().toString() + "分"
    } else "—"
    val monthCount = if (stats.monthly.isNotEmpty()) "${stats.monthly.size}个月" else "—"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        LedgerPeriodStatHero(
            eyebrow = "历史累计有效熏听",
            totalText = formatLedgerCompactDuration(allMin),
            avgLabel = "近90天日均",
            avgValue = avg90,
            extraLabel = "记录月份",
            extraValue = monthCount
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HearthSectionHeader(
                title = "近 6 个月累计",
                trailing = { Text(text = "单位：小时", fontSize = 12.sp, color = LocalHearthColors.current.ink3) }
            )
            LedgerMonthlyBarChart(
                monthly = stats.monthly,
                selectedMonth = selectedMonth,
                onSelectMonth = onSelectMonth
            )
            selectedMonth?.let { month ->
                val row = stats.monthly.firstOrNull { it.month == month }
                Text(
                    text = "$month · ${formatLedgerFullDuration(row?.minutes ?: 0)}",
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

@Composable
private fun LedgerPeriodStatHero(
    eyebrow: String,
    totalText: String,
    avgLabel: String,
    avgValue: String,
    extraLabel: String,
    extraValue: String
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = eyebrow,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            listOf("总时长" to totalText, avgLabel to avgValue, extraLabel to extraValue).forEach { (k, v) ->
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(text = k, fontSize = 11.5.sp, color = extended.ink3, maxLines = 1, softWrap = false)
                    Text(
                        text = v,
                        fontSize = 22.sp,
                        lineHeight = 27.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** 柱状图 / 热力图点击日期后的当日流水下钻区（带一键清除筛选） */
@Composable
private fun LedgerDayDrilldownBlock(
    dateStr: String,
    stats: StatsResponseDto,
    dayLogs: List<PlayRecordDto>,
    dayLogsLoading: Boolean,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    onClear: () -> Unit,
    onRequestDelete: (PlayRecordDto) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val dayRow = stats.daily.firstOrNull { it.date == dateStr }
    val detailTitle = if (dayRow == null || dayRow.minutes <= 0) {
        "$dateStr · 无有效熏听"
    } else {
        val parts = dayRow.bySubject.filter { it.minutes > 0 }.take(2).joinToString(" / ") { "${it.subject} ${it.minutes}分" }
        "$dateStr · ${dayRow.minutes} 分钟" + if (parts.isNotEmpty()) " · $parts" else ""
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = detailTitle,
                modifier = Modifier.weight(1f),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            HearthCompactPill(
                height = 26.dp,
                containerColor = colors.surfaceVariant,
                horizontalPadding = 9.dp,
                onClick = onClear
            ) {
                Text(
                    text = "清除筛选",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        if (dayLogsLoading) {
            Text(
                text = "正在加载当日音频明细…",
                fontSize = 12.5.sp,
                color = extended.ink3
            )
        } else {
            LedgerPlayRecordListCard(
                records = dayLogs,
                roles = roles,
                multiRoleEnabled = multiRoleEnabled,
                emptyText = "当日无音频收听流水。",
                onRequestDelete = onRequestDelete
            )
        }
    }
}

/** 收听流水列表卡片 */
@Composable
private fun LedgerPlayRecordListCard(
    records: List<PlayRecordDto>,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    emptyText: String,
    onOpenRolePicker: ((PlayRecordDto) -> Unit)? = null,
    onRequestDelete: (PlayRecordDto) -> Unit
) {
    val extended = LocalHearthColors.current
    HearthSurfaceCard(cornerRadius = 18.dp) {
        if (records.isEmpty()) {
            Text(
                text = emptyText,
                fontSize = 13.sp,
                color = extended.ink3,
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp)
            )
        } else {
            records.forEachIndexed { idx, rec ->
                if (idx > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 58.dp),
                        thickness = 1.dp,
                        color = extended.line
                    )
                }
                LedgerPlayRecordRow(
                    record = rec,
                    roles = roles,
                    multiRoleEnabled = multiRoleEnabled,
                    onOpenRolePicker = onOpenRolePicker?.let { handler -> { handler(rec) } },
                    onRequestDelete = { onRequestDelete(rec) }
                )
            }
        }
    }
}

/**
 * 单条收听流水行（严格对齐 Web v230）：
 * 左侧 42dp 列：上方 HH:mm 时间，正下方紧凑孩子色点标签按钮（点击弹出标孩 Sheet）；
 * 中间：曲名 + 专辑名/课表或手动标签/倍速标签；
 * 右侧：时长 + 轻触删除按钮。
 */
@Composable
private fun LedgerPlayRecordRow(
    record: PlayRecordDto,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    onOpenRolePicker: (() -> Unit)?,
    onRequestDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val validRoles = remember(record.roleIds, roles) {
        record.roleIds.mapNotNull { id -> roles.firstOrNull { it.id == id } }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.width(42.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = formatRecordTime(record.playedAt),
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            if (multiRoleEnabled && onOpenRolePicker != null) {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (validRoles.size > 1) colors.surfaceVariant else Color.Transparent)
                            .clickable(onClick = onOpenRolePicker)
                            .padding(horizontal = if (validRoles.size > 1) 5.dp else 4.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (validRoles.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .border(1.5.dp, extended.ink3, CircleShape)
                                )
                            } else {
                                validRoles.forEach { r ->
                                    RoleColorDot(colorHex = r.colorHex, size = 7.dp)
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = record.title,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = record.folderName,
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 12.sp,
                    color = extended.ink3,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                HearthChip(
                    text = if (record.scheduleId != null) (record.slotName?.takeIf { it.isNotBlank() } ?: "课表") else "手动",
                    tone = if (record.scheduleId != null) HearthChipTone.AccentSoft else HearthChipTone.SurfaceVariant,
                    height = 20.dp,
                    horizontalPadding = 6.dp,
                    fontSize = 10.5f
                )
                if (abs(record.speed - 1.0f) >= 0.03f) {
                    val spdText = String.format(Locale.US, "%.2f", record.speed).trimEnd('0').trimEnd('.') + "x"
                    HearthChip(
                        text = spdText,
                        tone = HearthChipTone.SurfaceVariant,
                        height = 20.dp,
                        horizontalPadding = 6.dp,
                        fontSize = 10.5f
                    )
                }
            }
        }

        Text(
            text = formatRecordDuration(record.durationSec),
            fontSize = 12.sp,
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRequestDelete),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Trash,
                    contentDescription = "删除此条记录",
                    tint = extended.ink3,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

/** 流水归属孩子多选弹层（HearthBottomSheet） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LedgerRecordRoleSheet(
    record: PlayRecordDto,
    roles: List<ChildRole>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var selectedIds by remember(record.logId) { mutableStateOf(record.roleIds.toSet()) }

    HearthBottomSheet(
        title = "标记听众孩子",
        subtitle = record.title,
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "保存",
                onClick = { onSave(selectedIds.toList()) },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "可多选孩子共同收听；不选则不区分角色。",
                fontSize = 12.5.sp,
                color = extended.ink3
            )
            HearthSurfaceCard(cornerRadius = 16.dp) {
                roles.forEachIndexed { idx, role ->
                    if (idx > 0) HorizontalDivider(thickness = 1.dp, color = extended.line)
                    val checked = role.id in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedIds = if (checked) selectedIds - role.id else selectedIds + role.id
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        RoleColorDot(colorHex = role.colorHex, size = 12.dp)
                        Text(
                            text = role.name,
                            modifier = Modifier.weight(1f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface
                        )
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(if (checked) colors.primary else Color.Transparent)
                                .border(
                                    width = if (checked) 0.dp else 1.5.dp,
                                    color = if (checked) Color.Transparent else extended.lineStrong,
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (checked) {
                                Icon(
                                    imageVector = HearthIcons.Check,
                                    contentDescription = "已选",
                                    tint = colors.onPrimary,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 每日目标编辑弹窗（支持全局目标或当前选中孩子独立目标） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LedgerGoalEditorDialog(
    role: ChildRole?,
    initialTargetMinutes: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var draft by remember(role?.id, initialTargetMinutes) { mutableStateOf(initialTargetMinutes.toString()) }
    val parsed = draft.trim().toIntOrNull()
    val valid = parsed != null && parsed in 5..600

    HearthDialog(
        title = if (role != null) "修改「${role.name}」每日目标" else "修改每日熏听目标",
        onDismissRequest = onDismiss,
        confirmLabel = "保存",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Primary,
        confirmEnabled = valid,
        onConfirm = { if (parsed != null) onSave(parsed) }
    ) {
        Text(
            text = "设置每天期望的有效熏听时长（5～600 分钟），保存后立即重算达标与连续天数。",
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colors.onSurfaceVariant
        )
        HearthTextField(
            value = draft,
            onValueChange = { raw -> draft = raw.filter { it.isDigit() }.take(3) },
            label = "每日目标分钟数",
            placeholder = "5～600",
            isError = draft.isNotEmpty() && !valid,
            supportingText = if (valid || draft.isEmpty()) "范围 5～600 分钟" else "请输入 5～600 之间的整数",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(30, 45, 60, 90, 120).forEach { preset ->
                HearthChip(
                    text = "${preset}分",
                    tone = if (parsed == preset) HearthChipTone.AccentSoft else HearthChipTone.SurfaceVariant,
                    height = 30.dp,
                    horizontalPadding = 11.dp,
                    fontSize = 12f,
                    onClick = { draft = preset.toString() }
                )
            }
        }
    }
}

private fun resolvePeriodData(stats: StatsResponseDto, periodIndex: Int): PeriodStatsDto = when (periodIndex) {
    0 -> stats.todayStats ?: PeriodStatsDto(minutes = stats.todayMinutes, bySubject = stats.todayBySubject)
    1 -> stats.weekStats ?: PeriodStatsDto(minutes = stats.weekMinutes, bySubject = stats.weekBySubject)
    2 -> stats.monthStats ?: PeriodStatsDto(minutes = 0)
    else -> stats.allStats ?: PeriodStatsDto(minutes = stats.totalMinutes)
}

private val recordTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatRecordTime(epochMs: Long): String {
    if (epochMs <= 0L) return "--:--"
    return runCatching {
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(recordTimeFormatter)
    }.getOrDefault("--:--")
}

private fun formatRecordDuration(sec: Int): String {
    val s = sec.coerceAtLeast(0)
    if (s < 60) return "${s}秒"
    val m = s / 60
    val r = s % 60
    return if (r > 0) "${m}分${r}秒" else "${m}分钟"
}
