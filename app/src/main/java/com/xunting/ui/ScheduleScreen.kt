package com.xunting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.TargetType
import com.xunting.data.db.WindowAdvance
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.data.model.LibrarySource
import com.xunting.domain.compiler.ModeParams
import com.xunting.domain.compiler.PlanModeParams
import com.xunting.domain.compiler.PlanTrackSelection
import com.xunting.domain.compiler.StepPreviewCalculator
import com.xunting.domain.schedule.CrossDayPreview
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleMergeConflictPolicy
import com.xunting.domain.schedule.ScheduleModeResolver
import com.xunting.domain.schedule.ScheduleSlotTemplate
import com.xunting.domain.schedule.ScheduleSlotTemplatePolicy
import com.xunting.domain.schedule.ScheduleTable
import com.xunting.domain.schedule.ScheduleWriteStrategy
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.domain.schedule.SlidingWindowCalculator
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** 双课表极简复制/导入勾选弹窗请求（彻底移除源/目标模式选择区） */
private data class DualTableCopySheetRequest(
    val title: String,
    val sourceTable: ScheduleTable,
    val targetTable: ScheduleTable
)

/**
 * 双课表排课页（炉边 Hearth 旗舰版，v2：常规/假期双表 + daysOfWeek）：
 * - 顶部常驻「假期模式」开关管控实际生效课表，拨动同步切换查看 Tab；
 * - 下方「常规 | 假期」等宽双 Tab 纯切查看/编辑视图，彻底去除长按与旧星期绑定模式；
 * - 紧凑星期筛选胶囊条（全部/一..日）+ 区分「整表空」与「仅当天无排课」双空态；
 * - 极简复制/导入流：单条与批量无冲突直达写入，有冲突按需确认精确重叠星期扣减。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    viewModel: MainViewModel,
    isDarkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    onSelectionModeChange: (Boolean) -> Unit = {}
) {
    val ui by viewModel.scheduleUi.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val allFolders by viewModel.allFolders.collectAsState()
    val customModeName = ui.customModeName.ifBlank { settings.customModeName }.ifBlank { "自定义" }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    // 二段子页：0=日程时间线 / 1=计划库
    var planSeg by rememberSaveable { mutableIntStateOf(0) }
    var showSchedVolSheet by remember { mutableStateOf(false) }

    // 分钟级本地刷新时钟（与播控页共用倒计时 helper，绝不每秒发网络包）
    var nowMinute by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMinute = LocalDateTime.now()
        }
    }

    val todayIsoDay = nowMinute.toLocalDate().dayOfWeek.value
    val activeTable = if (ui.control.isHolidayMode) ScheduleTable.HOLIDAY else ScheduleTable.REGULAR

    // 默认落位：当前生效课表 + 今天对应 ISO 星期；viewingTable 仅作查看/编辑视图
    var viewingTableName by rememberSaveable { mutableStateOf("") }
    // 0=未初始化（落今天），-1=全部，1..7=ISO 星期
    var selectedDayCode by rememberSaveable { mutableIntStateOf(0) }
    val viewingTable = runCatching { ScheduleTable.valueOf(viewingTableName) }.getOrNull() ?: activeTable
    val selectedDay: Int? = when {
        selectedDayCode == -1 -> null
        selectedDayCode in 1..7 -> selectedDayCode
        else -> todayIsoDay
    }
    LaunchedEffect(ui.control.isHolidayMode, ui.slots.isNotEmpty(), ui.configs.isNotEmpty()) {
        if (viewingTableName.isEmpty()) {
            viewingTableName = activeTable.name
        }
        if (selectedDayCode == 0) {
            selectedDayCode = todayIsoDay
        }
    }

    var showPauseDialog by remember { mutableStateOf(false) }
    var showModeMenuSheet by remember { mutableStateOf(false) }
    var slotMenuTarget by remember { mutableStateOf<ScheduleSlotEntity?>(null) }
    var planMenuTarget by remember { mutableStateOf<ListeningPlanEntity?>(null) }

    var showAddSlot by remember { mutableStateOf(false) }
    var addSlotTemplate by remember { mutableStateOf<ScheduleSlotTemplate?>(null) }
    var editingSlotId by remember { mutableStateOf<Long?>(null) }
    val editingSlot = editingSlotId?.let { id -> ui.slots.firstOrNull { it.id == id } }
    var changeSourcePlanId by remember { mutableStateOf<Long?>(null) }
    var addStepSlotId by remember { mutableStateOf<Long?>(null) }
    var newPlanSlotId by remember { mutableStateOf<Long?>(null) }
    var dualCopyRequest by remember { mutableStateOf<DualTableCopySheetRequest?>(null) }
    var directCopyConflict by remember { mutableStateOf<Pair<DirectCopyPrecheckResult, Boolean>?>(null) }
    var showClearTableConfirm by remember { mutableStateOf<ScheduleTable?>(null) }
    var selectionTable by remember { mutableStateOf<ScheduleTable?>(null) }
    // 批量选择状态严格收口在播放计划页内部：离开计划 Tab 时本页退出组合，状态自动销毁清零
    var selectedSlotIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var editingPlanId by remember { mutableStateOf<Long?>(null) }
    val editingPlan = editingPlanId?.let { id -> ui.plans.firstOrNull { it.id == id } }
    var deletingPlan by remember { mutableStateOf<ListeningPlanEntity?>(null) }
    var deletingSlot by remember { mutableStateOf<ScheduleSlotEntity?>(null) }
    var deletingStep by remember { mutableStateOf<ScheduleStepEntity?>(null) }
    var resettingEbbinghausPlanId by remember { mutableStateOf<Long?>(null) }
    var pendingGlobalSourcePlanId by remember { mutableStateOf<Long?>(null) }
    var editingStep by remember { mutableStateOf<ScheduleStepEntity?>(null) }
    var duplicatePlanCandidate by remember { mutableStateOf<DuplicatePlanCandidate?>(null) }

    LaunchedEffect(Unit) { viewModel.refreshScheduleUi() }
    // 远程删除正在编辑的对象时安全关闭弹窗，避免持有已删除实体导致异常
    LaunchedEffect(ui.slots, ui.stepsBySlot, ui.plans) {
        editingPlanId?.let { id ->
            if (ui.plans.none { it.id == id }) {
                editingPlanId = null
                viewModel.showToast("该计划已被远程删除")
            }
        }
        editingSlotId?.let { id ->
            if (ui.slots.none { it.id == id }) {
                editingSlotId = null
                viewModel.showToast("该时段已被远程删除")
            }
        }
        editingStep?.let { step ->
            if (ui.stepsBySlot.values.flatten().none { it.id == step.id }) {
                editingStep = null
                viewModel.showToast("该步骤已被远程删除")
            }
        }
        slotMenuTarget?.let { slot ->
            if (ui.slots.none { it.id == slot.id }) slotMenuTarget = null
        }
        planMenuTarget?.let { plan ->
            if (ui.plans.none { it.id == plan.id }) planMenuTarget = null
        }
        deletingSlot?.let { slot ->
            if (ui.slots.none { it.id == slot.id }) deletingSlot = null
        }
        deletingStep?.let { step ->
            if (ui.stepsBySlot.values.flatten().none { it.id == step.id }) deletingStep = null
        }
        addStepSlotId?.let { slotId ->
            if (ui.slots.none { it.id == slotId }) addStepSlotId = null
        }
    }
    // 新建计划后自动弹出计划设置
    val pendingPlanEditId by viewModel.pendingPlanEdit.collectAsState()
    LaunchedEffect(pendingPlanEditId, ui.plans) {
        val id = pendingPlanEditId ?: return@LaunchedEffect
        ui.plans.firstOrNull { it.id == id } ?: return@LaunchedEffect
        editingPlanId = id
        viewModel.consumePendingPlanEdit()
    }
    // 添加步骤后自动打开该步骤的参数弹窗
    val pendingStepEditId by viewModel.pendingStepEdit.collectAsState()
    LaunchedEffect(pendingStepEditId, ui.stepsBySlot) {
        val id = pendingStepEditId ?: return@LaunchedEffect
        val step = ui.stepsBySlot.values.flatten().firstOrNull { it.id == id } ?: return@LaunchedEffect
        editingStep = step
        viewModel.consumePendingStepEdit()
    }

    val isSelectionMode = selectionTable != null
    val exitSelectionMode: () -> Unit = {
        selectionTable = null
        selectedSlotIds = emptySet()
        showBatchDeleteConfirm = false
    }

    val displayedTable = selectionTable ?: viewingTable
    val oppositeTable = ScheduleV2UiStatePolicy.oppositeTable(displayedTable)
    val tableAllSlots = remember(ui.slots, displayedTable) {
        ScheduleV2UiStatePolicy.filterTableSlots(displayedTable, null, ui.slots)
    }
    val otherTableAllSlots = remember(ui.slots, oppositeTable) {
        ScheduleV2UiStatePolicy.filterTableSlots(oppositeTable, null, ui.slots)
    }
    // 批量选择模式下展示当前课表全部时段，正常浏览按星期筛选
    val displayedSlots = remember(ui.slots, displayedTable, selectedDay, isSelectionMode) {
        ScheduleV2UiStatePolicy.filterTableSlots(
            table = displayedTable,
            selectedDay = if (isSelectionMode) null else selectedDay,
            allSlots = ui.slots
        )
    }
    val emptyState = remember(isSelectionMode, tableAllSlots.size, displayedSlots.size) {
        if (isSelectionMode) ScheduleV2EmptyState.NONE
        else ScheduleV2UiStatePolicy.resolveEmptyState(tableAllSlots.size, displayedSlots.size)
    }

    val openCopyFromCurrent: (ScheduleTable) -> Unit = { srcTable ->
        val tgtTable = ScheduleV2UiStatePolicy.oppositeTable(srcTable)
        val hasSrc = ui.slots.any { it.mode == srcTable.toScheduleMode() }
        if (!hasSrc) {
            viewModel.showToast("${ScheduleV2UiStatePolicy.tableFullLabel(srcTable)}暂无排课")
        } else {
            dualCopyRequest = DualTableCopySheetRequest(
                title = "复制到${ScheduleV2UiStatePolicy.tableShortLabel(tgtTable)}",
                sourceTable = srcTable,
                targetTable = tgtTable
            )
        }
    }
    val openImportFromOther: (ScheduleTable) -> Unit = { tgtTable ->
        val srcTable = ScheduleV2UiStatePolicy.oppositeTable(tgtTable)
        val hasSrc = ui.slots.any { it.mode == srcTable.toScheduleMode() }
        if (!hasSrc) {
            viewModel.showToast("${ScheduleV2UiStatePolicy.tableFullLabel(srcTable)}暂无排课")
        } else {
            dualCopyRequest = DualTableCopySheetRequest(
                title = "从${ScheduleV2UiStatePolicy.tableShortLabel(srcTable)}导入",
                sourceTable = srcTable,
                targetTable = tgtTable
            )
        }
    }
    /** 单条 & 批量直达复制：无冲突零弹窗直写，有冲突按需弹出精确星期确认框 */
    val triggerDirectCopy: (ScheduleTable, List<ScheduleSlotEntity>, Boolean) -> Unit =
        { srcTable, slotsToCopy, exitSelectionAfter ->
            if (slotsToCopy.isNotEmpty()) {
                val tgtTable = ScheduleV2UiStatePolicy.oppositeTable(srcTable)
                val precheck = ScheduleV2UiStatePolicy.precheckDirectCopy(
                    sourceTable = srcTable,
                    targetTable = tgtTable,
                    selectedSlots = slotsToCopy,
                    allSlots = ui.slots
                )
                if (precheck.hasConflicts) {
                    directCopyConflict = precheck to exitSelectionAfter
                } else {
                    viewModel.copyTableSlots(
                        sourceTable = srcTable,
                        targetTable = tgtTable,
                        slotIds = precheck.sourceSlotIds,
                        strategy = ScheduleWriteStrategy.MERGE,
                        conflictPolicy = ScheduleMergeConflictPolicy.SKIP,
                        onCompleted = {
                            if (exitSelectionAfter) exitSelectionMode()
                        }
                    )
                }
            }
        }

    // 选择态与计划库子视图下系统返回键优先处理，不触发 MainActivity 切回首页；选择态同步给 MainActivity 隐藏全局悬浮底栏
    BackHandler(enabled = isSelectionMode) { exitSelectionMode() }
    BackHandler(enabled = planSeg == 1) { planSeg = 0 }
    LaunchedEffect(isSelectionMode) { onSelectionModeChange(isSelectionMode) }
    DisposableEffect(Unit) {
        onDispose { onSelectionModeChange(false) }
    }

    // 数据刷新时自动与当前课表现有槽 ID 取交集，避免残留已删 ID
    LaunchedEffect(selectionTable, tableAllSlots.map { it.id }) {
        if (selectionTable == null) return@LaunchedEffect
        val validIds = tableAllSlots.map { it.id }.toSet()
        val filtered = selectedSlotIds.intersect(validIds)
        if (filtered != selectedSlotIds) selectedSlotIds = filtered
    }

    val scheduleNowSec = System.currentTimeMillis() / 1000L
    val schedulePaused = ui.control.isEffectivelyPaused(scheduleNowSec)
    val nextSlot = ui.slots.firstOrNull { it.id == ui.nextSlotId }
    val nextAt = ui.nextTriggerAt
    val heroStatusText = when {
        schedulePaused && ui.control.pausedUntilEpochSec != null -> "已暂停排课 · 到点恢复"
        schedulePaused -> "已暂停排课"
        ui.control.isHolidayMode -> "假期模式生效中"
        else -> "常规课表生效中"
    }
    val heroStatusDot = when {
        schedulePaused -> colors.tertiary
        else -> colors.primary
    }
    val offlineBadge = if (!schedulePaused) {
        ScheduleCountdownFormatter.validOfflineBadge(ui.nextSlotCachedReady)
    } else {
        null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        ScheduleMainContent(
            ui = ui,
            settings = settings,
            customModeName = customModeName,
            heroStatusText = heroStatusText,
            heroStatusDot = heroStatusDot,
            schedulePaused = schedulePaused,
            nextSlot = nextSlot,
            nextAt = nextAt,
            nowMinute = nowMinute,
            offlineBadge = offlineBadge,
            isDarkTheme = isDarkTheme,
            onToggleTheme = onToggleTheme,
            planSeg = planSeg,
            onSelectPlanSeg = { index ->
                planSeg = index
                if (index == 1 && isSelectionMode) exitSelectionMode()
            },
            activeTable = activeTable,
            viewingTable = viewingTable,
            displayedTable = displayedTable,
            selectedDay = selectedDay,
            todayIsoDay = todayIsoDay,
            tableAllSlotCount = tableAllSlots.size,
            otherTableHasSlots = otherTableAllSlots.isNotEmpty(),
            displayedSlots = displayedSlots,
            emptyState = emptyState,
            isSelectionMode = isSelectionMode,
            selectedSlotIds = selectedSlotIds,
            onTogglePause = {
                if (schedulePaused) viewModel.setSchedulePaused(false, null)
                else showPauseDialog = true
            },
            onToggleHolidayMode = {
                val nextHoliday = !ui.control.isHolidayMode
                viewModel.setHolidayMode(nextHoliday)
                // 拨动开关联动切换查看 Tab，保持星期筛选不变
                viewingTableName = if (nextHoliday) ScheduleTable.HOLIDAY.name else ScheduleTable.REGULAR.name
            },
            onOpenSchedVolSheet = { showSchedVolSheet = true },
            onExitSelectionMode = exitSelectionMode,
            onToggleSelectAll = {
                val allIds = displayedSlots.map { it.id }.toSet()
                selectedSlotIds = if (allIds.isNotEmpty() && selectedSlotIds.containsAll(allIds)) {
                    emptySet()
                } else {
                    allIds
                }
            },
            onSelectTableTab = { table ->
                // 纯切查看/编辑视图，绝不改动假期模式开关，且保留当前星期筛选
                viewingTableName = table.name
            },
            onSelectDayFilter = { day ->
                selectedDayCode = day ?: -1
            },
            onAddSlot = {
                addSlotTemplate = null
                showAddSlot = true
            },
            onApplyTemplate = { template ->
                addSlotTemplate = template
                showAddSlot = true
            },
            onOpenModeMenu = { showModeMenuSheet = true },
            onImportFromOther = { openImportFromOther(viewingTable) },
            onToggleSlotSelected = { slotId ->
                selectedSlotIds = if (slotId in selectedSlotIds) {
                    selectedSlotIds - slotId
                } else {
                    selectedSlotIds + slotId
                }
            },
            onToggleSlotEnabled = { slotId, enabled -> viewModel.setSlotEnabled(slotId, enabled) },
            onEditSlot = { editingSlotId = it.id },
            onOpenSlotMenu = { slotMenuTarget = it },
            onAddStep = { addStepSlotId = it },
            onEditStep = { editingStep = it },
            onPlayStep = { slotId, stepId -> viewModel.startStepNow(slotId, stepId) },
            onShowStepRoles = { boundRoles ->
                viewModel.showToast("听众角色：" + boundRoles.joinToString("、") { it.name })
            },
            onCreatePlan = { showFolderPicker = true },
            onEditPlan = { planId ->
                editingPlanId = planId
            },
            onAdvancePlanCursor = { planId, delta -> viewModel.advancePlanCursor(planId, delta) },
            onOpenPlanMenu = { planMenuTarget = it }
        )

        // 批量选择操作栏严格作为「播放计划」页内部底部局部组件渲染，不挂载到全局 Scaffold
        selectionTable?.let { activeSelTable ->
            val activeTarget = ScheduleV2UiStatePolicy.oppositeTable(activeSelTable)
            val activeIds = tableAllSlots.map { it.id }.toSet()
            val chosenSlots = tableAllSlots.filter { it.id in selectedSlotIds }
            ScheduleSelectionBottomBar(
                targetShortLabel = ScheduleV2UiStatePolicy.tableShortLabel(activeTarget),
                state = ScheduleSelectionBarState(
                    selectedCount = selectedSlotIds.count { it in activeIds },
                    onCopyToOther = {
                        triggerDirectCopy(activeSelTable, chosenSlots, true)
                    },
                    onDelete = { showBatchDeleteConfirm = true }
                ),
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    // ==================== 全部弹层与弹窗（拆为两个轻量私函数压低 DEX 寄存器峰值） ====================
    ScheduleOverlayMenus(
        ui = ui,
        settings = settings,
        viewingTable = viewingTable,
        viewingTableHasSlots = tableAllSlots.isNotEmpty(),
        showSchedVolSheet = showSchedVolSheet,
        onDismissSchedVolSheet = { showSchedVolSheet = false },
        onSaveSchedVol = { speakerVol, headsetVol ->
            viewModel.setScheduleSpeakerVol(speakerVol)
            viewModel.setScheduleHeadsetVol(headsetVol)
            showSchedVolSheet = false
        },
        showModeMenuSheet = showModeMenuSheet,
        onDismissModeMenuSheet = { showModeMenuSheet = false },
        onBatchSelectMode = {
            showModeMenuSheet = false
            selectionTable = viewingTable
            selectedSlotIds = emptySet()
            showBatchDeleteConfirm = false
        },
        onCopyModeToOther = {
            showModeMenuSheet = false
            openCopyFromCurrent(viewingTable)
        },
        onImportModeFromOther = {
            showModeMenuSheet = false
            openImportFromOther(viewingTable)
        },
        onClearMode = {
            showModeMenuSheet = false
            showClearTableConfirm = viewingTable
        },
        slotMenuTarget = slotMenuTarget,
        onDismissSlotMenu = { slotMenuTarget = null },
        onPlaySlotNow = { slotId ->
            slotMenuTarget = null
            viewModel.startSlotNow(slotId)
        },
        onEditSlotFromMenu = { slot ->
            slotMenuTarget = null
            editingSlotId = slot.id
        },
        onPrecacheSlot = { slotId ->
            slotMenuTarget = null
            viewModel.precacheSlot(slotId)
        },
        onCopySlotFromMenu = { slot ->
            slotMenuTarget = null
            val srcTable = if (slot.mode == ScheduleMode.HOLIDAY) ScheduleTable.HOLIDAY else ScheduleTable.REGULAR
            triggerDirectCopy(srcTable, listOf(slot), false)
        },
        onDeleteSlotFromMenu = { slot ->
            slotMenuTarget = null
            deletingSlot = slot
        },
        planMenuTarget = planMenuTarget,
        onDismissPlanMenu = { planMenuTarget = null },
        onEditPlanFromMenu = { plan ->
            planMenuTarget = null
            editingPlanId = plan.id
        },
        onChangePlanSourceFromMenu = { planId ->
            planMenuTarget = null
            pendingGlobalSourcePlanId = planId
        },
        onDeletePlanFromMenu = { plan ->
            planMenuTarget = null
            deletingPlan = plan
        },
        showPauseDialog = showPauseDialog,
        onDismissPauseDialog = { showPauseDialog = false },
        onApplyPause = { paused, until ->
            showPauseDialog = false
            viewModel.setSchedulePaused(paused, until)
        }
    )

    ScheduleOverlayEditors(
        ui = ui,
        settings = settings,
        allFolders = allFolders,
        customModeName = customModeName,
        viewingTable = viewingTable,
        selectionTable = selectionTable,
        selectedSlotIds = selectedSlotIds,
        viewModel = viewModel,
        showAddSlot = showAddSlot,
        addSlotTemplate = addSlotTemplate,
        onDismissAddSlot = {
            showAddSlot = false
            addSlotTemplate = null
        },
        editingSlot = editingSlot,
        onDismissEditingSlot = { editingSlotId = null },
        onRequestAddStepFromSlotEditor = { addStepSlotId = it },
        onEditStepFromSlotEditor = { editingStep = it },
        addStepSlotId = addStepSlotId,
        onDismissAddStep = { addStepSlotId = null },
        onRequestNewPlanForSlot = { slotId ->
            addStepSlotId = null
            newPlanSlotId = slotId
            showFolderPicker = true
        },
        showFolderPicker = showFolderPicker,
        changeSourcePlanId = changeSourcePlanId,
        newPlanSlotId = newPlanSlotId,
        onClearPickers = {
            showFolderPicker = false
            changeSourcePlanId = null
            newPlanSlotId = null
        },
        duplicatePlanCandidate = duplicatePlanCandidate,
        onDuplicatePlanCandidateChange = { duplicatePlanCandidate = it },
        editingStep = editingStep,
        onDismissEditingStep = { editingStep = null },
        editingPlan = editingPlan,
        onDismissEditingPlan = {
            editingPlanId = null
        },
        onChangeSourceFromPlanEditor = { planId ->
            editingPlanId = null
            pendingGlobalSourcePlanId = planId
        },
        onResetEbbinghausFromPlanEditor = { planId ->
            editingPlanId = null
            resettingEbbinghausPlanId = planId
        },
        deletingPlan = deletingPlan,
        onDeletingPlanChange = { deletingPlan = it },
        deletingSlot = deletingSlot,
        onDeletingSlotChange = { deletingSlot = it },
        deletingStep = deletingStep,
        onDeletingStepChange = { deletingStep = it },
        resettingEbbinghausPlanId = resettingEbbinghausPlanId,
        onResettingEbbinghausChange = { resettingEbbinghausPlanId = it },
        pendingGlobalSourcePlanId = pendingGlobalSourcePlanId,
        onPendingGlobalSourceConfirmed = { planId ->
            pendingGlobalSourcePlanId = null
            changeSourcePlanId = planId
            showFolderPicker = true
        },
        onPendingGlobalSourceDismiss = { pendingGlobalSourcePlanId = null },
        showClearTableConfirm = showClearTableConfirm,
        onClearTableConfirmChange = { showClearTableConfirm = it },
        showBatchDeleteConfirm = showBatchDeleteConfirm,
        onDismissBatchDeleteConfirm = { showBatchDeleteConfirm = false },
        dualCopyRequest = dualCopyRequest,
        onDismissDualCopyRequest = { dualCopyRequest = null },
        directCopyConflict = directCopyConflict,
        onDismissDirectCopyConflict = { directCopyConflict = null },
        onExitSelectionMode = exitSelectionMode
    )
}

/** 计划页主布局壳（顶栏 + Hero + 双段切换 + 时间线/计划库，拆薄 ScheduleScreen 主函数 DEX 寄存器） */
@Composable
private fun ScheduleMainContent(
    ui: ScheduleUiState,
    settings: com.xunting.data.prefs.AppSettings,
    customModeName: String,
    heroStatusText: String,
    heroStatusDot: Color,
    schedulePaused: Boolean,
    nextSlot: ScheduleSlotEntity?,
    nextAt: LocalDateTime?,
    nowMinute: LocalDateTime,
    offlineBadge: String?,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    planSeg: Int,
    onSelectPlanSeg: (Int) -> Unit,
    activeTable: ScheduleTable,
    viewingTable: ScheduleTable,
    displayedTable: ScheduleTable,
    selectedDay: Int?,
    todayIsoDay: Int,
    tableAllSlotCount: Int,
    otherTableHasSlots: Boolean,
    displayedSlots: List<ScheduleSlotEntity>,
    emptyState: ScheduleV2EmptyState,
    isSelectionMode: Boolean,
    selectedSlotIds: Set<Long>,
    onTogglePause: () -> Unit,
    onToggleHolidayMode: () -> Unit,
    onOpenSchedVolSheet: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onSelectTableTab: (ScheduleTable) -> Unit,
    onSelectDayFilter: (Int?) -> Unit,
    onAddSlot: () -> Unit,
    onApplyTemplate: (ScheduleSlotTemplate) -> Unit,
    onOpenModeMenu: () -> Unit,
    onImportFromOther: () -> Unit,
    onToggleSlotSelected: (Long) -> Unit,
    onToggleSlotEnabled: (Long, Boolean) -> Unit,
    onEditSlot: (ScheduleSlotEntity) -> Unit,
    onOpenSlotMenu: (ScheduleSlotEntity) -> Unit,
    onAddStep: (Long) -> Unit,
    onEditStep: (ScheduleStepEntity) -> Unit,
    onPlayStep: (Long, Long) -> Unit,
    onShowStepRoles: (List<ChildRole>) -> Unit,
    onCreatePlan: () -> Unit,
    onEditPlan: (Long) -> Unit,
    onAdvancePlanCursor: (Long, Int) -> Unit,
    onOpenPlanMenu: (ListeningPlanEntity) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        HearthTopBar(
            title = if (planSeg == 1) "计划库" else "播放计划",
            onBack = if (planSeg == 1) {
                { onSelectPlanSeg(0) }
            } else null,
            trailing = if (planSeg == 0) {
                {
                    HearthCompactPill(
                        height = 34.dp,
                        shape = CircleShape,
                        containerColor = colors.surface,
                        borderColor = extended.line,
                        horizontalPadding = 10.dp,
                        contentGap = 2.dp,
                        onClick = { onSelectPlanSeg(1) }
                    ) {
                        Text(
                            text = "计划库",
                            fontSize = 12.5.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            maxLines = 1,
                            softWrap = false
                        )
                        Icon(
                            imageVector = HearthIcons.ChevronRight,
                            contentDescription = null,
                            tint = extended.ink3,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            } else null,
            isDarkTheme = isDarkTheme,
            onToggleTheme = onToggleTheme,
            containerColor = colors.background,
            includeStatusBarsPadding = true
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = if (isSelectionMode) 96.dp else XuntingDimens.FloatingNavBottomSpace)
            ) {
                if (planSeg == 0) {
                    ScheduleHeroSection(
                        heroStatusText = heroStatusText,
                        heroStatusDot = heroStatusDot,
                        schedulePaused = schedulePaused,
                        nextSlot = nextSlot,
                        nextAt = nextAt,
                        nowMinute = nowMinute,
                        customModeName = customModeName,
                        offlineBadge = offlineBadge,
                        isHolidayMode = ui.control.isHolidayMode,
                        speakerDefaultVolPercent = settings.speakerDefaultVolPercent,
                        scheduleHeadsetVolPercent = settings.scheduleHeadsetVolPercent,
                        onTogglePause = onTogglePause,
                        onToggleHolidayMode = onToggleHolidayMode,
                        onOpenSchedVolSheet = onOpenSchedVolSheet
                    )

                    ScheduleTimelineSubpage(
                        ui = ui,
                        settings = settings,
                        activeTable = activeTable,
                        viewingTable = viewingTable,
                        displayedTable = displayedTable,
                        selectedDay = selectedDay,
                        todayIsoDay = todayIsoDay,
                        tableAllSlotCount = tableAllSlotCount,
                        otherTableHasSlots = otherTableHasSlots,
                        displayedSlots = displayedSlots,
                        emptyState = emptyState,
                        isSelectionMode = isSelectionMode,
                        selectedSlotIds = selectedSlotIds,
                        schedulePaused = schedulePaused,
                        onExitSelectionMode = onExitSelectionMode,
                        onToggleSelectAll = onToggleSelectAll,
                        onSelectTableTab = onSelectTableTab,
                        onSelectDayFilter = onSelectDayFilter,
                        onAddSlot = onAddSlot,
                        onApplyTemplate = onApplyTemplate,
                        onOpenModeMenu = onOpenModeMenu,
                        onImportFromOther = onImportFromOther,
                        onToggleSlotSelected = onToggleSlotSelected,
                        onToggleSlotEnabled = onToggleSlotEnabled,
                        onEditSlot = onEditSlot,
                        onOpenSlotMenu = onOpenSlotMenu,
                        onAddStep = onAddStep,
                        onEditStep = onEditStep,
                        onPlayStep = onPlayStep,
                        onShowStepRoles = onShowStepRoles
                    )
                } else {
                    SchedulePlanLibrarySubpage(
                        ui = ui,
                        onCreatePlan = onCreatePlan,
                        onEditPlan = onEditPlan,
                        onAdvancePlanCursor = onAdvancePlanCursor,
                        onOpenPlanMenu = onOpenPlanMenu
                    )
                }
            }
        }
    }
}

/** 菜单/音量/暂停类弹层集合（拆薄 ScheduleScreen 主函数 DEX 寄存器） */
@Composable
private fun ScheduleOverlayMenus(
    ui: ScheduleUiState,
    settings: com.xunting.data.prefs.AppSettings,
    viewingTable: ScheduleTable,
    viewingTableHasSlots: Boolean,
    showSchedVolSheet: Boolean,
    onDismissSchedVolSheet: () -> Unit,
    onSaveSchedVol: (Int, Int) -> Unit,
    showModeMenuSheet: Boolean,
    onDismissModeMenuSheet: () -> Unit,
    onBatchSelectMode: () -> Unit,
    onCopyModeToOther: () -> Unit,
    onImportModeFromOther: () -> Unit,
    onClearMode: () -> Unit,
    slotMenuTarget: ScheduleSlotEntity?,
    onDismissSlotMenu: () -> Unit,
    onPlaySlotNow: (Long) -> Unit,
    onEditSlotFromMenu: (ScheduleSlotEntity) -> Unit,
    onPrecacheSlot: (Long) -> Unit,
    onCopySlotFromMenu: (ScheduleSlotEntity) -> Unit,
    onDeleteSlotFromMenu: (ScheduleSlotEntity) -> Unit,
    planMenuTarget: ListeningPlanEntity?,
    onDismissPlanMenu: () -> Unit,
    onEditPlanFromMenu: (ListeningPlanEntity) -> Unit,
    onChangePlanSourceFromMenu: (Long) -> Unit,
    onDeletePlanFromMenu: (ListeningPlanEntity) -> Unit,
    showPauseDialog: Boolean,
    onDismissPauseDialog: () -> Unit,
    onApplyPause: (Boolean, Long?) -> Unit
) {
    if (showSchedVolSheet) {
        ScheduleDefaultVolumeSheet(
            speakerDefaultVolPercent = settings.speakerDefaultVolPercent,
            scheduleHeadsetVolPercent = settings.scheduleHeadsetVolPercent,
            headsetMaxVolPercent = settings.headsetMaxVolPercent,
            onDismiss = onDismissSchedVolSheet,
            onSave = onSaveSchedVol
        )
    }

    if (showModeMenuSheet) {
        val otherShort = ScheduleV2UiStatePolicy.tableShortLabel(ScheduleV2UiStatePolicy.oppositeTable(viewingTable))
        ScheduleModeMenuSheet(
            tableLabel = ScheduleV2UiStatePolicy.tableFullLabel(viewingTable),
            otherShortLabel = otherShort,
            hasSlots = viewingTableHasSlots,
            onDismiss = onDismissModeMenuSheet,
            onBatchSelect = onBatchSelectMode,
            onCopyToOther = onCopyModeToOther,
            onImportFromOther = onImportModeFromOther,
            onClearTable = onClearMode
        )
    }

    slotMenuTarget?.let { slot ->
        val slotTable = if (slot.mode == ScheduleMode.HOLIDAY) ScheduleTable.HOLIDAY else ScheduleTable.REGULAR
        val otherShort = ScheduleV2UiStatePolicy.tableShortLabel(ScheduleV2UiStatePolicy.oppositeTable(slotTable))
        ScheduleSlotMenuSheet(
            slot = slot,
            otherShortLabel = otherShort,
            hasSteps = ui.stepsBySlot[slot.id].orEmpty().isNotEmpty(),
            onDismiss = onDismissSlotMenu,
            onPlayNow = { onPlaySlotNow(slot.id) },
            onEditSlot = { onEditSlotFromMenu(slot) },
            onPrecache = { onPrecacheSlot(slot.id) },
            onCopyToOther = { onCopySlotFromMenu(slot) },
            onDeleteSlot = { onDeleteSlotFromMenu(slot) }
        )
    }

    planMenuTarget?.let { plan ->
        SchedulePlanMenuSheet(
            plan = plan,
            onDismiss = onDismissPlanMenu,
            onEditPlan = { onEditPlanFromMenu(plan) },
            onChangeSource = { onChangePlanSourceFromMenu(plan.id) },
            onDeletePlan = { onDeletePlanFromMenu(plan) }
        )
    }

    if (showPauseDialog) {
        PauseSheet(
            isPaused = ui.control.isPaused,
            onDismiss = onDismissPauseDialog,
            onApply = onApplyPause
        )
    }
}

/** 编辑/选择/确认类弹窗集合（拆薄 ScheduleScreen 主函数 DEX 寄存器） */
@Composable
private fun ScheduleOverlayEditors(
    ui: ScheduleUiState,
    settings: com.xunting.data.prefs.AppSettings,
    allFolders: List<FolderEntity>,
    customModeName: String,
    viewingTable: ScheduleTable,
    selectionTable: ScheduleTable?,
    selectedSlotIds: Set<Long>,
    viewModel: MainViewModel,
    showAddSlot: Boolean,
    addSlotTemplate: ScheduleSlotTemplate?,
    onDismissAddSlot: () -> Unit,
    editingSlot: ScheduleSlotEntity?,
    onDismissEditingSlot: () -> Unit,
    onRequestAddStepFromSlotEditor: (Long) -> Unit,
    onEditStepFromSlotEditor: (ScheduleStepEntity) -> Unit,
    addStepSlotId: Long?,
    onDismissAddStep: () -> Unit,
    onRequestNewPlanForSlot: (Long) -> Unit,
    showFolderPicker: Boolean,
    changeSourcePlanId: Long?,
    newPlanSlotId: Long?,
    onClearPickers: () -> Unit,
    duplicatePlanCandidate: DuplicatePlanCandidate?,
    onDuplicatePlanCandidateChange: (DuplicatePlanCandidate?) -> Unit,
    editingStep: ScheduleStepEntity?,
    onDismissEditingStep: () -> Unit,
    editingPlan: ListeningPlanEntity?,
    onDismissEditingPlan: () -> Unit,
    onChangeSourceFromPlanEditor: (Long) -> Unit,
    onResetEbbinghausFromPlanEditor: (Long) -> Unit,
    deletingPlan: ListeningPlanEntity?,
    onDeletingPlanChange: (ListeningPlanEntity?) -> Unit,
    deletingSlot: ScheduleSlotEntity?,
    onDeletingSlotChange: (ScheduleSlotEntity?) -> Unit,
    deletingStep: ScheduleStepEntity?,
    onDeletingStepChange: (ScheduleStepEntity?) -> Unit,
    resettingEbbinghausPlanId: Long?,
    onResettingEbbinghausChange: (Long?) -> Unit,
    pendingGlobalSourcePlanId: Long?,
    onPendingGlobalSourceConfirmed: (Long) -> Unit,
    onPendingGlobalSourceDismiss: () -> Unit,
    showClearTableConfirm: ScheduleTable?,
    onClearTableConfirmChange: (ScheduleTable?) -> Unit,
    showBatchDeleteConfirm: Boolean,
    onDismissBatchDeleteConfirm: () -> Unit,
    dualCopyRequest: DualTableCopySheetRequest?,
    onDismissDualCopyRequest: () -> Unit,
    directCopyConflict: Pair<DirectCopyPrecheckResult, Boolean>?,
    onDismissDirectCopyConflict: () -> Unit,
    onExitSelectionMode: () -> Unit
) {
    if (showAddSlot) {
        AddOrEditSlotSheet(
            table = viewingTable,
            prefillTemplate = addSlotTemplate,
            speakerGlobalVol = settings.speakerDefaultVolPercent,
            headsetGlobalVol = settings.scheduleHeadsetVolPercent,
            headsetSafetyCap = settings.headsetMaxVolPercent,
            onDismiss = onDismissAddSlot,
            onConfirm = { time, label, daysOfWeek, speakerVol, headsetVol ->
                viewModel.upsertSlotWithValidation(
                    slotId = 0L,
                    table = viewingTable,
                    startTime = time,
                    daysOfWeek = daysOfWeek,
                    label = label,
                    enabled = true,
                    speakerVolOverride = speakerVol,
                    headsetVolOverride = headsetVol
                )
            }
        )
    }
    editingSlot?.let { slot ->
        val slotTable = if (slot.mode == ScheduleMode.HOLIDAY) ScheduleTable.HOLIDAY else ScheduleTable.REGULAR
        AddOrEditSlotSheet(
            table = slotTable,
            initial = slot,
            steps = ui.stepsBySlot[slot.id].orEmpty().sortedBy { it.orderIndex },
            plans = ui.plans,
            slidingRoundsByPlan = ui.slidingRoundsByPlan,
            ebbinghausLastAdvanceDateByPlan = ui.ebbinghausLastAdvanceDateByPlan,
            speakerGlobalVol = settings.speakerDefaultVolPercent,
            headsetGlobalVol = settings.scheduleHeadsetVolPercent,
            headsetSafetyCap = settings.headsetMaxVolPercent,
            onDismiss = onDismissEditingSlot,
            onConfirm = { time, label, daysOfWeek, speakerVol, headsetVol ->
                viewModel.upsertSlotWithValidation(
                    slotId = slot.id,
                    table = slotTable,
                    startTime = time,
                    daysOfWeek = daysOfWeek,
                    label = label,
                    enabled = slot.enabled,
                    speakerVolOverride = speakerVol,
                    headsetVolOverride = headsetVol
                )
            },
            onAddStep = { onRequestAddStepFromSlotEditor(slot.id) },
            onEditStep = onEditStepFromSlotEditor,
            onMoveStep = { stepId, moveUp -> viewModel.moveStep(stepId, moveUp) },
            onDeleteStep = { step -> onDeletingStepChange(step) }
        )
    }

    addStepSlotId?.let { slotId ->
        PlanPickerSheet(
            plans = ui.plans,
            planUsage = ui.stepsBySlot.values.flatten().groupingBy { it.planId }.eachCount(),
            planTrackCounts = ui.planTrackCounts,
            onDismiss = onDismissAddStep,
            onPick = { plan ->
                onDismissAddStep()
                viewModel.addStepFromPlan(slotId, plan.id)
            },
            onCreateNew = { onRequestNewPlanForSlot(slotId) }
        )
    }

    if (showFolderPicker) {
        val targetSlotId = newPlanSlotId
        val targetChangePlanId = changeSourcePlanId
        AudioFolderPickerSheet(
            folders = allFolders.filter { it.id in ui.visibleFolderIds },
            playableAlbumIds = ui.playableAlbumIds,
            loadCloudDirs = viewModel::loadCloudFolders,
            isChangingSource = targetChangePlanId != null,
            onDismiss = onClearPickers,
            onPickLocal = { folder ->
                onClearPickers()
                when {
                    targetSlotId != null -> {
                        val folderSource = LibrarySource.normalize(folder.source)
                        val normalizedUri = folder.relativePath.trim('/')
                        val existing = ui.plans.firstOrNull {
                            LibrarySource.normalize(it.source) == folderSource &&
                                it.sourceUri.trim('/') == normalizedUri
                        }
                        if (existing != null) {
                            onDuplicatePlanCandidateChange(
                                DuplicatePlanCandidate(
                                    slotId = targetSlotId,
                                    existingPlan = existing,
                                    localFolder = folder
                                )
                            )
                        } else {
                            viewModel.createPlanForSlot(targetSlotId, folder)
                        }
                    }
                    targetChangePlanId != null -> {
                        // 等待 IO 落库并把重置后的计划写入 UI 状态后再由 pendingPlanEdit 自动打开编辑弹层
                        viewModel.changePlanSource(
                            targetChangePlanId,
                            folder.relativePath,
                            LibrarySource.normalize(folder.source),
                            openEditorAfterSave = true
                        )
                    }
                    else -> viewModel.createPlanFromFolder(folder)
                }
            },
            onPickCloud = { path, name ->
                onClearPickers()
                when {
                    targetSlotId != null -> {
                        val normalizedUri = path.trim('/')
                        val existing = ui.plans.firstOrNull {
                            LibrarySource.normalize(it.source) == LibrarySource.NETDISK &&
                                it.sourceUri.trim('/') == normalizedUri
                        }
                        if (existing != null) {
                            onDuplicatePlanCandidateChange(
                                DuplicatePlanCandidate(
                                    slotId = targetSlotId,
                                    existingPlan = existing,
                                    cloudPath = path,
                                    cloudName = name
                                )
                            )
                        } else {
                            viewModel.createPlanForSlotFromCloud(targetSlotId, path, name)
                        }
                    }
                    targetChangePlanId != null -> {
                        // 等待网盘同步与落库完成后再由 pendingPlanEdit 自动打开编辑弹层
                        viewModel.changePlanSourceFromCloud(
                            targetChangePlanId,
                            path,
                            openEditorAfterSave = true
                        )
                    }
                    else -> viewModel.createPlanFromCloudFolder(path, name)
                }
            }
        )
    }

    duplicatePlanCandidate?.let { candidate ->
        DuplicatePlanReuseDialog(
            candidate = candidate,
            onDismiss = { onDuplicatePlanCandidateChange(null) },
            onReuse = {
                onDuplicatePlanCandidateChange(null)
                viewModel.addStepFromPlan(candidate.slotId, candidate.existingPlan.id)
            },
            onCreateNew = {
                onDuplicatePlanCandidateChange(null)
                val localFolder = candidate.localFolder
                val cloudPath = candidate.cloudPath
                if (localFolder != null) {
                    viewModel.createPlanForSlot(candidate.slotId, localFolder)
                } else if (cloudPath != null) {
                    viewModel.createPlanForSlotFromCloud(
                        candidate.slotId,
                        cloudPath,
                        candidate.cloudName.orEmpty()
                    )
                }
            }
        )
    }

    editingStep?.let { step ->
        StepParamsSheet(
            step = step,
            plans = ui.plans,
            roles = settings.childRoles,
            multiRoleEnabled = settings.isMultiRoleEnabled,
            loadPreviewSource = viewModel::loadStepPreviewSource,
            onDismiss = onDismissEditingStep,
            onSave = {
                onDismissEditingStep()
                viewModel.updateStep(it)
            }
        )
    }

    editingPlan?.let { plan ->
        PlanEditorSheet(
            plan = plan,
            roundsRuntime = ui.slidingRoundsByPlan[plan.id],
            loadTracks = viewModel::loadPlanTracks,
            sharedSlots = sharedPlanSlots(plan.id, ui.slots, ui.stepsBySlot, customModeName),
            sharedHint = sharedPlanHint(plan.id, ui.slots, ui.stepsBySlot, customModeName),
            onChangeSource = { onChangeSourceFromPlanEditor(plan.id) },
            onResetEbbinghaus = { onResetEbbinghausFromPlanEditor(plan.id) },
            onResetSlidingProgress = { adv -> viewModel.resetSlidingWindowProgress(plan.id, adv) },
            onDismiss = onDismissEditingPlan,
            onSave = {
                onDismissEditingPlan()
                viewModel.updatePlan(it)
            }
        )
    }

    ScheduleConfirmDialogs(
        ui = ui,
        deletingPlan = deletingPlan,
        deletingSlot = deletingSlot,
        deletingStep = deletingStep,
        resettingEbbinghausPlanId = resettingEbbinghausPlanId,
        pendingGlobalSourcePlanId = pendingGlobalSourcePlanId,
        onDismissDeletePlan = { onDeletingPlanChange(null) },
        onConfirmDeletePlan = { planId ->
            onDeletingPlanChange(null)
            viewModel.deletePlan(planId)
        },
        onDismissDeleteSlot = { onDeletingSlotChange(null) },
        onConfirmDeleteSlot = { slotId ->
            onDeletingSlotChange(null)
            viewModel.deleteSlot(slotId)
        },
        onDismissDeleteStep = { onDeletingStepChange(null) },
        onConfirmDeleteStep = { stepId ->
            onDeletingStepChange(null)
            viewModel.deleteStep(stepId)
        },
        onDismissResetEbbinghaus = { onResettingEbbinghausChange(null) },
        onConfirmResetEbbinghaus = { planId ->
            onResettingEbbinghausChange(null)
            viewModel.resetEbbinghausProgress(planId)
        },
        onDismissPendingGlobalSource = onPendingGlobalSourceDismiss,
        onConfirmPendingGlobalSource = onPendingGlobalSourceConfirmed
    )

    showClearTableConfirm?.let { table ->
        val mode = table.toScheduleMode()
        val slots = ui.slots.filter { it.mode == mode }
        val stepCount = slots.sumOf { ui.stepsBySlot[it.id].orEmpty().size }
        ClearModeConfirmDialog(
            modeLabel = ScheduleV2UiStatePolicy.tableFullLabel(table),
            slotCount = slots.size,
            stepCount = stepCount,
            onDismiss = { onClearTableConfirmChange(null) },
            onConfirm = {
                onClearTableConfirmChange(null)
                viewModel.clearMode(mode)
            }
        )
    }
    selectionTable?.let { activeTable ->
        if (showBatchDeleteConfirm) {
            val activeMode = activeTable.toScheduleMode()
            val selectedSlots = ui.slots.filter { it.mode == activeMode && it.id in selectedSlotIds }
            val stepCount = selectedSlots.sumOf { ui.stepsBySlot[it.id].orEmpty().size }
            BatchDeleteSlotsConfirmDialog(
                selectedCount = selectedSlots.size,
                stepCount = stepCount,
                onDismiss = onDismissBatchDeleteConfirm,
                onConfirm = {
                    onDismissBatchDeleteConfirm()
                    viewModel.deleteSlots(activeMode, selectedSlots.map { it.id })
                    onExitSelectionMode()
                }
            )
        }
    }
    dualCopyRequest?.let { request ->
        val sourceSlots = ui.slots.filter { it.mode == request.sourceTable.toScheduleMode() }
        val targetSlots = ui.slots.filter { it.mode == request.targetTable.toScheduleMode() }
        DualTableCopySheet(
            title = request.title,
            sourceTable = request.sourceTable,
            targetTable = request.targetTable,
            sourceSlots = sourceSlots,
            targetSlots = targetSlots,
            stepsBySlot = ui.stepsBySlot,
            onDismiss = onDismissDualCopyRequest,
            onConfirm = { slotIds, strategy, conflictPolicy ->
                onDismissDualCopyRequest()
                viewModel.copyTableSlots(
                    sourceTable = request.sourceTable,
                    targetTable = request.targetTable,
                    slotIds = slotIds,
                    strategy = strategy,
                    conflictPolicy = conflictPolicy
                )
            }
        )
    }
    directCopyConflict?.let { (precheck, exitAfter) ->
        DirectCopyConflictDialog(
            precheck = precheck,
            onDismiss = onDismissDirectCopyConflict,
            onSkipConflicts = {
                onDismissDirectCopyConflict()
                viewModel.copyTableSlots(
                    sourceTable = precheck.sourceTable,
                    targetTable = precheck.targetTable,
                    slotIds = precheck.sourceSlotIds,
                    strategy = ScheduleWriteStrategy.MERGE,
                    conflictPolicy = ScheduleMergeConflictPolicy.SKIP,
                    onCompleted = { if (exitAfter) onExitSelectionMode() }
                )
            },
            onReplaceOverlaps = {
                onDismissDirectCopyConflict()
                viewModel.copyTableSlots(
                    sourceTable = precheck.sourceTable,
                    targetTable = precheck.targetTable,
                    slotIds = precheck.sourceSlotIds,
                    strategy = ScheduleWriteStrategy.MERGE,
                    conflictPolicy = ScheduleMergeConflictPolicy.REPLACE,
                    onCompleted = { if (exitAfter) onExitSelectionMode() }
                )
            }
        )
    }
}

/** 顶部无框 Hero（拆分独立 Composable 降低主函数 DEX 寄存器压力，避免 D8 高寄存器溢出触发 ART VerifyError） */
@Composable
private fun ScheduleHeroSection(
    heroStatusText: String,
    heroStatusDot: Color,
    schedulePaused: Boolean,
    nextSlot: ScheduleSlotEntity?,
    nextAt: LocalDateTime?,
    nowMinute: LocalDateTime,
    customModeName: String,
    offlineBadge: String?,
    isHolidayMode: Boolean,
    speakerDefaultVolPercent: Int,
    scheduleHeadsetVolPercent: Int,
    onTogglePause: () -> Unit,
    onToggleHolidayMode: () -> Unit,
    onOpenSchedVolSheet: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 4.dp)
    ) {
        // 第 1 行：状态行
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(heroStatusDot)
            )
            Text(
                text = heroStatusText,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 第 2 行：大时钟通栏行（100% 通栏、干净左对齐，不含日期前缀）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val clockDisplay = when {
                schedulePaused -> "已暂停"
                nextAt != null -> nextAt.format(DateTimeFormatter.ofPattern("HH:mm"))
                else -> "--:--"
            }
            Text(
                text = clockDisplay,
                fontSize = if (schedulePaused) 34.sp else 40.sp,
                lineHeight = 44.sp,
                fontWeight = FontWeight.Light,
                color = colors.onSurface,
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            if (!schedulePaused && nextSlot != null && nextAt != null) {
                Text(
                    text = nextSlot.label.ifBlank { modeLabel(nextSlot.mode, customModeName) },
                    modifier = Modifier
                        .weight(1f)
                        .padding(bottom = 6.dp),
                    fontSize = 18.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 第 3 行：倒计时/离线进度 + 右侧 31dp 暂停/恢复键（底边齐平 Alignment.Bottom）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = ScheduleCountdownFormatter.scheduleHeroSubText(
                        isPaused = schedulePaused,
                        target = nextAt,
                        now = nowMinute
                    ),
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                if (offlineBadge != null) {
                    Text(
                        text = "·",
                        fontSize = 13.sp,
                        color = extended.ink3
                    )
                    Icon(
                        imageVector = HearthIcons.Download,
                        contentDescription = null,
                        tint = extended.ink3,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "离线 $offlineBadge",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        color = extended.ink3,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            HearthCompactPill(
                height = 31.dp,
                shape = CircleShape,
                containerColor = if (schedulePaused) colors.primary else colors.surface,
                borderColor = if (schedulePaused) Color.Transparent else extended.line,
                horizontalPadding = 12.dp,
                contentGap = 4.dp,
                onClick = onTogglePause
            ) {
                Icon(
                    imageVector = if (schedulePaused) HearthIcons.PlayCircle else HearthIcons.PauseCircle,
                    contentDescription = null,
                    tint = if (schedulePaused) colors.onPrimary else colors.onSurface,
                    modifier = Modifier.size(13.5.dp)
                )
                Text(
                    text = if (schedulePaused) "恢复" else "暂停",
                    fontSize = 12.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (schedulePaused) colors.onPrimary else colors.onSurface,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // 第 4 行：快捷胶囊行（常驻「假期模式」开关 + 通栏 [喇叭] 外放 XX% / [耳机] 耳机 XX%，360dp 单行不折行）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HearthChip(
                text = if (isHolidayMode) "假期模式 · 开" else "假期模式",
                icon = if (isHolidayMode) HearthIcons.Check else HearthIcons.Sun,
                tone = if (isHolidayMode) HearthChipTone.AccentSoft else HearthChipTone.Surface,
                height = 32.dp,
                horizontalPadding = 11.dp,
                fontSize = 12f,
                onClick = onToggleHolidayMode
            )
            HearthCompactPill(
                modifier = Modifier.weight(1f),
                height = 32.dp,
                shape = CircleShape,
                containerColor = colors.surface,
                borderColor = extended.line,
                horizontalPadding = 8.dp,
                contentGap = 3.dp,
                onClick = onOpenSchedVolSheet
            ) {
                Icon(
                    imageVector = HearthIcons.Speaker,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "外放 ${speakerDefaultVolPercent}%",
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = "/",
                    fontSize = 11.5.sp,
                    color = extended.ink3.copy(alpha = 0.65f),
                    modifier = Modifier.padding(horizontal = 1.dp)
                )
                Icon(
                    imageVector = HearthIcons.Headphones,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "耳机 ${scheduleHeadsetVolPercent}%",
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/** 子页 1：日程时间线（常规/假期双 Tab + 紧凑星期筛选条 + 双空态） */
@Composable
private fun ScheduleTimelineSubpage(
    ui: ScheduleUiState,
    settings: com.xunting.data.prefs.AppSettings,
    activeTable: ScheduleTable,
    viewingTable: ScheduleTable,
    displayedTable: ScheduleTable,
    selectedDay: Int?,
    todayIsoDay: Int,
    tableAllSlotCount: Int,
    otherTableHasSlots: Boolean,
    displayedSlots: List<ScheduleSlotEntity>,
    emptyState: ScheduleV2EmptyState,
    isSelectionMode: Boolean,
    selectedSlotIds: Set<Long>,
    schedulePaused: Boolean,
    onExitSelectionMode: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onSelectTableTab: (ScheduleTable) -> Unit,
    onSelectDayFilter: (Int?) -> Unit,
    onAddSlot: () -> Unit,
    onApplyTemplate: (ScheduleSlotTemplate) -> Unit,
    onOpenModeMenu: () -> Unit,
    onImportFromOther: () -> Unit,
    onToggleSlotSelected: (Long) -> Unit,
    onToggleSlotEnabled: (Long, Boolean) -> Unit,
    onEditSlot: (ScheduleSlotEntity) -> Unit,
    onOpenSlotMenu: (ScheduleSlotEntity) -> Unit,
    onAddStep: (Long) -> Unit,
    onEditStep: (ScheduleStepEntity) -> Unit,
    onPlayStep: (Long, Long) -> Unit,
    onShowStepRoles: (List<ChildRole>) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    if (isSelectionMode) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = XuntingDimens.PageHorizontal)
                .padding(top = 14.dp)
        ) {
            ScheduleSelectionTopBar(
                selectedCount = displayedSlots.count { it.id in selectedSlotIds },
                totalCount = displayedSlots.size,
                onCancel = onExitSelectionMode,
                onToggleSelectAll = onToggleSelectAll
            )
        }
    } else {
        // 等宽双 Tab：常规 | 假期（纯视图切换，零长按，生效中 Tab 旁挂极轻圆点）
        ScheduleDualTableStrip(
            viewingTable = viewingTable,
            activeTable = activeTable,
            onSelect = onSelectTableTab,
            modifier = Modifier.padding(top = 16.dp)
        )
        // 紧贴双 Tab 下方的紧凑星期筛选条：全部 / 一 二 三 四 五 六 日（今天带轻圆点）
        ScheduleWeekdayFilterStrip(
            selectedDay = selectedDay,
            todayIsoDay = todayIsoDay,
            onSelect = onSelectDayFilter,
            modifier = Modifier
                .padding(horizontal = XuntingDimens.PageHorizontal)
                .padding(top = 12.dp)
        )
    }

    // 时间线小标题行（右缘 + 加时段 + 6dp + 34dp 课表 ···，与下方各时段卡 34dp ··· 右缘严格对齐）
    val headerLabel = if (!isSelectionMode && selectedDay != null) {
        "${ScheduleV2UiStatePolicy.tableFullLabel(displayedTable)} · ${ScheduleV2UiStatePolicy.weekdayFullName(selectedDay)} ${displayedSlots.size} 个"
    } else {
        "${ScheduleV2UiStatePolicy.tableFullLabel(displayedTable)} · ${tableAllSlotCount} 个时段"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 18.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = headerLabel,
            modifier = Modifier.weight(1f),
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            color = extended.ink3,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (!isSelectionMode) {
            HearthCompactPill(
                height = 30.dp,
                containerColor = Color.Transparent,
                horizontalPadding = 8.dp,
                contentGap = 3.dp,
                onClick = onAddSlot
            ) {
                Icon(
                    imageVector = HearthIcons.Plus,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "加时段",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenModeMenu),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.MoreHorizontal,
                    contentDescription = "更多课表操作",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    // 区分「整套课表为空」与「仅当前筛选星期无排课」
    if (!isSelectionMode) {
        val otherShort = ScheduleV2UiStatePolicy.tableShortLabel(ScheduleV2UiStatePolicy.oppositeTable(viewingTable))
        when (emptyState) {
            ScheduleV2EmptyState.WHOLE_TABLE_EMPTY -> ScheduleEmptyTemplateGuide(
                templates = ScheduleSlotTemplatePolicy.presetsFor(viewingTable),
                onApplyTemplate = onApplyTemplate,
                importFromOtherLabel = if (otherTableHasSlots) "从${otherShort}导入" else null,
                onImportFromOther = if (otherTableHasSlots) onImportFromOther else null,
                modifier = Modifier
                    .padding(horizontal = XuntingDimens.PageHorizontal)
                    .padding(top = 10.dp)
            )
            ScheduleV2EmptyState.DAY_FILTER_EMPTY -> ScheduleDayEmptyHint(
                day = selectedDay ?: todayIsoDay,
                onAddSlot = onAddSlot,
                onShowAll = { onSelectDayFilter(null) },
                modifier = Modifier
                    .padding(horizontal = XuntingDimens.PageHorizontal)
                    .padding(top = 12.dp)
            )
            ScheduleV2EmptyState.NONE -> Unit
        }
    }

    // 竖向时间线（4dp 页面背景色呼吸断触留白 + 下一场浅绿外环高亮）
    if (displayedSlots.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = XuntingDimens.PageHorizontal)
                .padding(top = 6.dp)
        ) {
            displayedSlots.forEachIndexed { idx, slot ->
                HearthTimelineSlotRow(
                    slot = slot,
                    steps = ui.stepsBySlot[slot.id].orEmpty().sortedBy { it.orderIndex },
                    plans = ui.plans,
                    planTrackCounts = ui.planTrackCounts,
                    slidingRoundsByPlan = ui.slidingRoundsByPlan,
                    ebbinghausLastAdvanceDateByPlan = ui.ebbinghausLastAdvanceDateByPlan,
                    roles = settings.childRoles,
                    multiRoleEnabled = settings.isMultiRoleEnabled,
                    isFirst = idx == 0,
                    isLast = idx == displayedSlots.lastIndex,
                    isNextSlot = !schedulePaused && ui.nextSlotId == slot.id,
                    selectionMode = isSelectionMode,
                    selected = slot.id in selectedSlotIds,
                    onToggleSelected = { onToggleSlotSelected(slot.id) },
                    onToggleEnabled = { onToggleSlotEnabled(slot.id, it) },
                    onEditSlot = onEditSlot,
                    onOpenSlotMenu = { onOpenSlotMenu(slot) },
                    onAddStep = { onAddStep(slot.id) },
                    onEditStep = onEditStep,
                    onPlayStep = { onPlayStep(slot.id, it.id) },
                    onShowStepRoles = onShowStepRoles
                )
            }
        }
    }
}

/** 子页 2：计划库 */
@Composable
private fun SchedulePlanLibrarySubpage(
    ui: ScheduleUiState,
    onCreatePlan: () -> Unit,
    onEditPlan: (Long) -> Unit,
    onAdvancePlanCursor: (Long, Int) -> Unit,
    onOpenPlanMenu: (ListeningPlanEntity) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HearthSectionHeader(
            title = "跨时段共享进度",
            trailing = {
                HearthCompactPill(
                    height = 28.dp,
                    containerColor = Color.Transparent,
                    horizontalPadding = 8.dp,
                    contentGap = 3.dp,
                    onClick = onCreatePlan
                ) {
                    Icon(
                        imageVector = HearthIcons.Plus,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "新建计划",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        )
        if (ui.plans.isEmpty()) {
            HearthEmptyState(
                icon = HearthIcons.Book,
                title = "暂无共享计划",
                desc = "可关联至多个时段，跨时段自动续播。"
            )
        } else {
            HearthSurfaceCard {
                ui.plans.forEachIndexed { idx, plan ->
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 58.dp),
                            thickness = 1.dp,
                            color = extended.line
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .clickable { onEditPlan(plan.id) }
                            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = planModeIcon(plan.playMode),
                                contentDescription = null,
                                tint = if (extended.isDark) colors.primary else colors.onPrimaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = plan.name,
                                fontSize = 14.5.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = planLibrarySubtitle(
                                    plan,
                                    slotCount = ui.stepsBySlot.values.count { steps -> steps.any { it.planId == plan.id } },
                                    ebbinghausLastAdvanceDate = ui.ebbinghausLastAdvanceDateByPlan[plan.id]
                                ),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (plan.playMode == PlaybackMode.SLIDING_WINDOW ||
                            plan.playMode == PlaybackMode.SEQ_RESUME
                        ) {
                            val totalTracks = ui.planTrackCounts[plan.id] ?: 0
                            val canStepNext = totalTracks <= 0 || plan.cursorIndex + 1 < totalTracks
                            val stepLabel = if (totalTracks > 0) {
                                "${plan.cursorIndex + 1}/${totalTracks}集"
                            } else {
                                "第 ${plan.cursorIndex + 1} 集"
                            }
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.surfaceVariant)
                                    .padding(horizontal = 2.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = plan.cursorIndex > 0) {
                                            onAdvancePlanCursor(plan.id, -1)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = HearthIcons.ChevronLeft,
                                        contentDescription = "上一集",
                                        tint = if (plan.cursorIndex > 0) colors.onSurface else extended.ink3.copy(alpha = 0.4f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Text(
                                    text = stepLabel,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(horizontal = 3.dp),
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = canStepNext) { onAdvancePlanCursor(plan.id, 1) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = HearthIcons.ChevronRight,
                                        contentDescription = "下一集",
                                        tint = if (canStepNext) colors.onSurface else extended.ink3.copy(alpha = 0.4f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable { onOpenPlanMenu(plan) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = HearthIcons.MoreHorizontal,
                                contentDescription = "计划操作",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 排课默认音量弹层 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleDefaultVolumeSheet(
    speakerDefaultVolPercent: Int,
    scheduleHeadsetVolPercent: Int,
    headsetMaxVolPercent: Int,
    onDismiss: () -> Unit,
    onSave: (speakerVol: Int, headsetVol: Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var volTab by remember { mutableIntStateOf(0) }
    val isHeadset = volTab == 1
    val maxVal = if (isHeadset) headsetMaxVolPercent.coerceAtLeast(1) else 100
    var speakerDraft by remember(speakerDefaultVolPercent) {
        mutableIntStateOf(speakerDefaultVolPercent.coerceIn(0, 100))
    }
    var headsetDraft by remember(scheduleHeadsetVolPercent, headsetMaxVolPercent) {
        mutableIntStateOf(scheduleHeadsetVolPercent.coerceIn(0, headsetMaxVolPercent.coerceAtLeast(1)))
    }
    val curDraft = if (isHeadset) headsetDraft else speakerDraft

    HearthBottomSheet(
        title = "排课默认音量",
        subtitle = "自动课表触发时生效",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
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
                onClick = { onSave(speakerDraft, headsetDraft) },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            HearthSegmentedControl(
                options = listOf("外放默认音量", "耳机默认音量"),
                selectedIndex = volTab,
                onSelect = { volTab = it }
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "$curDraft",
                    fontSize = 40.sp,
                    lineHeight = 44.sp,
                    fontWeight = FontWeight.Light,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
                )
                Text(
                    text = " %",
                    fontSize = 18.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            WebSlider(
                value = curDraft.toFloat(),
                onValueChange = { snapped ->
                    val v = snapped.roundToInt().coerceIn(0, maxVal)
                    if (isHeadset) headsetDraft = v else speakerDraft = v
                },
                valueRange = 0f..maxVal.toFloat(),
                step = 5f,
                allowTapToJump = false,
                containerHeight = 32.dp,
                modifier = Modifier.fillMaxWidth()
            )
            WheelColumn(
                items = (0..maxVal).toList(),
                selected = curDraft,
                onSelected = { picked ->
                    if (isHeadset) headsetDraft = picked else speakerDraft = picked
                },
                labelOf = { "$it%" },
                modifier = Modifier.fillMaxWidth()
            )
            if (isHeadset) {
                Text(
                    text = "不超过设置里的耳机安全上限（$maxVal%）",
                    fontSize = 12.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleModeMenuSheet(
    tableLabel: String,
    otherShortLabel: String,
    hasSlots: Boolean,
    onDismiss: () -> Unit,
    onBatchSelect: () -> Unit,
    onCopyToOther: () -> Unit,
    onImportFromOther: () -> Unit,
    onClearTable: () -> Unit
) {
    HearthBottomSheet(
        title = "$tableLabel · 更多操作",
        onDismissRequest = onDismiss
    ) {
        HearthSheetGroupCard {
            HearthSheetActionRow(
                title = "批量选择",
                icon = HearthIcons.ListTasks,
                enabled = hasSlots,
                showChevron = true,
                onClick = onBatchSelect
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "复制到$otherShortLabel",
                icon = HearthIcons.Copy,
                showChevron = true,
                onClick = onCopyToOther
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "从${otherShortLabel}导入",
                icon = HearthIcons.Download,
                showChevron = true,
                onClick = onImportFromOther
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "清空当前课表",
                icon = HearthIcons.Trash,
                isDestructive = true,
                enabled = hasSlots,
                onClick = onClearTable
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleSlotMenuSheet(
    slot: ScheduleSlotEntity,
    otherShortLabel: String,
    hasSteps: Boolean,
    onDismiss: () -> Unit,
    onPlayNow: () -> Unit,
    onEditSlot: () -> Unit,
    onPrecache: () -> Unit,
    onCopyToOther: () -> Unit,
    onDeleteSlot: () -> Unit
) {
    HearthBottomSheet(
        title = "${slot.startTime} ${slot.label.ifBlank { "串播" }}",
        onDismissRequest = onDismiss
    ) {
        HearthSheetGroupCard {
            HearthSheetActionRow(
                title = "立即播放本时段",
                icon = HearthIcons.PlayCircle,
                enabled = hasSteps,
                onClick = onPlayNow
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "编辑时段与步骤",
                icon = HearthIcons.Sliders,
                showChevron = true,
                onClick = onEditSlot
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "离线预缓存",
                icon = HearthIcons.Download,
                enabled = hasSteps,
                onClick = onPrecache
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "复制到$otherShortLabel",
                icon = HearthIcons.Copy,
                onClick = onCopyToOther
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "删除此时段",
                icon = HearthIcons.Trash,
                isDestructive = true,
                onClick = onDeleteSlot
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SchedulePlanMenuSheet(
    plan: ListeningPlanEntity,
    onDismiss: () -> Unit,
    onEditPlan: () -> Unit,
    onChangeSource: () -> Unit,
    onDeletePlan: () -> Unit
) {
    HearthBottomSheet(
        title = plan.name,
        onDismissRequest = onDismiss
    ) {
        HearthSheetGroupCard {
            HearthSheetActionRow(
                title = "编辑计划设置",
                icon = HearthIcons.Sliders,
                showChevron = true,
                onClick = onEditPlan
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "更换音频目录",
                icon = HearthIcons.Folder,
                showChevron = true,
                onClick = onChangeSource
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "删除此计划",
                icon = HearthIcons.Trash,
                isDestructive = true,
                onClick = onDeletePlan
            )
        }
    }
}

@Composable
private fun DuplicatePlanReuseDialog(
    candidate: DuplicatePlanCandidate,
    onDismiss: () -> Unit,
    onReuse: () -> Unit,
    onCreateNew: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HearthDialog(
        title = "已有同目录计划",
        onDismissRequest = onDismiss,
        dismissLabel = null,
        onConfirm = null
    ) {
        Text(
            text = "已存在指向同一目录的计划「${candidate.existingPlan.name}」。直接复用可跨时段共享播放进度与断点；若需各自独立进度，可新建独立计划。",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HearthPillButton(
                text = "直接复用共享进度（推荐）",
                onClick = onReuse,
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
            HearthPillButton(
                text = "仍新建独立计划",
                onClick = onCreateNew,
                variant = HearthButtonVariant.Tonal,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ScheduleConfirmDialogs(
    ui: ScheduleUiState,
    deletingPlan: ListeningPlanEntity?,
    deletingSlot: ScheduleSlotEntity?,
    deletingStep: ScheduleStepEntity?,
    resettingEbbinghausPlanId: Long?,
    pendingGlobalSourcePlanId: Long?,
    onDismissDeletePlan: () -> Unit,
    onConfirmDeletePlan: (Long) -> Unit,
    onDismissDeleteSlot: () -> Unit,
    onConfirmDeleteSlot: (Long) -> Unit,
    onDismissDeleteStep: () -> Unit,
    onConfirmDeleteStep: (Long) -> Unit,
    onDismissResetEbbinghaus: () -> Unit,
    onConfirmResetEbbinghaus: (Long) -> Unit,
    onDismissPendingGlobalSource: () -> Unit,
    onConfirmPendingGlobalSource: (Long) -> Unit
) {
    deletingPlan?.let { plan ->
        val refSlotTimes = ui.stepsBySlot.entries
            .filter { (_, steps) -> steps.any { it.planId == plan.id } }
            .mapNotNull { (slotId, _) -> ui.slots.firstOrNull { it.id == slotId }?.startTime }
            .sorted()
        HearthConfirmDialog(
            title = "删除计划",
            message = if (refSlotTimes.isEmpty()) {
                "删除「${plan.name}」？此操作不可恢复。"
            } else {
                "该计划已被 ${refSlotTimes.joinToString("、")} 的时段引用，删除会同时移除这些时段里的播放步骤，且不可恢复。确定删除「${plan.name}」？"
            },
            confirmLabel = "删除",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = { onConfirmDeletePlan(plan.id) },
            onDismiss = onDismissDeletePlan
        )
    }
    deletingSlot?.let { slot ->
        val stepCount = ui.stepsBySlot[slot.id].orEmpty().size
        val labelSuffix = if (slot.label.isBlank()) "" else "（${slot.label}）"
        val stepSuffix = if (stepCount > 0) "（含 $stepCount 个步骤）" else ""
        HearthConfirmDialog(
            title = "删除时段",
            message = "删除时段「${slot.startTime}$labelSuffix」$stepSuffix？此操作不可恢复。",
            confirmLabel = "删除",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = { onConfirmDeleteSlot(slot.id) },
            onDismiss = onDismissDeleteSlot
        )
    }
    deletingStep?.let { step ->
        val planName = ui.plans.firstOrNull { it.id == step.planId }?.name ?: "（计划已删除）"
        val slotTime = ui.slots.firstOrNull { it.id == step.slotId }?.startTime
        val slotSuffix = if (slotTime != null) "（时段 $slotTime）" else ""
        HearthConfirmDialog(
            title = "删除步骤",
            message = "删除步骤「$planName」$slotSuffix？此操作不可恢复。",
            confirmLabel = "删除",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = { onConfirmDeleteStep(step.id) },
            onDismiss = onDismissDeleteStep
        )
    }
    resettingEbbinghausPlanId?.let { planId ->
        HearthConfirmDialog(
            title = "重置学习进度",
            message = "将清零学习日、起始集数与断点，并清空该计划的艾宾浩斯复习历史。此操作不可撤销。",
            confirmLabel = "重置",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = { onConfirmResetEbbinghaus(planId) },
            onDismiss = onDismissResetEbbinghaus
        )
    }
    pendingGlobalSourcePlanId?.let { planId ->
        HearthConfirmDialog(
            title = "更换计划目录",
            message = "该计划可能被多个时段共用。更换目录将影响所有引用它的时段；若只想改当前步骤，请从该步骤进入计划设置。",
            confirmLabel = "影响全部并继续",
            dismissLabel = "取消",
            isDestructive = false,
            onConfirm = { onConfirmPendingGlobalSource(planId) },
            onDismiss = onDismissPendingGlobalSource
        )
    }
}

/** 弹层内暖底圆角分组卡 */
@Composable
internal fun HearthSheetGroupCard(
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.background)
            .border(1.dp, extended.line, RoundedCornerShape(16.dp)),
        content = content
    )
}

@Composable
internal fun HearthSheetDivider(startPadding: androidx.compose.ui.unit.Dp = 16.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startPadding),
        thickness = 1.dp,
        color = LocalHearthColors.current.line
    )
}

/** 弹层内统一操作行 */
@Composable
internal fun HearthSheetActionRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    isDestructive: Boolean = false,
    enabled: Boolean = true,
    showChevron: Boolean = false,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val baseFg = if (isDestructive) colors.error else colors.onSurface
    val fg = if (enabled) baseFg else baseFg.copy(alpha = 0.38f)
    val iconFg = when {
        !enabled -> extended.ink3.copy(alpha = 0.38f)
        isDestructive -> colors.error
        else -> colors.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconFg,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = if (enabled) extended.ink3 else extended.ink3.copy(alpha = 0.45f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (showChevron) {
            Icon(
                imageVector = HearthIcons.ChevronRight,
                contentDescription = null,
                tint = extended.ink3.copy(alpha = if (enabled) 0.9f else 0.35f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** 播放计划页专属批量选择底部操作栏（仅保留 复制到假期/常规 与 删除） */
@Composable
private fun ScheduleSelectionBottomBar(
    targetShortLabel: String,
    state: ScheduleSelectionBarState,
    modifier: Modifier = Modifier
) {
    val enabled = state.selectedCount > 0
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .navigationBarsPadding()
            .shadow(
                elevation = if (extended.isDark) 10.dp else 8.dp,
                shape = RoundedCornerShape(22.dp),
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.16f),
                spotColor = Color.Black.copy(alpha = 0.16f)
            ),
        shape = RoundedCornerShape(22.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, extended.lineStrong)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HearthPillButton(
                text = "复制到$targetShortLabel (${state.selectedCount})",
                onClick = state.onCopyToOther,
                variant = HearthButtonVariant.Primary,
                height = 42.dp,
                enabled = enabled,
                modifier = Modifier.weight(1.25f)
            )
            HearthPillButton(
                text = "删除 (${state.selectedCount})",
                onClick = state.onDelete,
                variant = HearthButtonVariant.Danger,
                height = 42.dp,
                enabled = enabled,
                modifier = Modifier.weight(0.85f)
            )
        }
    }
}

/** 等宽双 Tab：常规 | 假期（纯查看/编辑切换，彻底去除长按，生效中 Tab 旁挂极轻圆点） */
@Composable
private fun ScheduleDualTableStrip(
    viewingTable: ScheduleTable,
    activeTable: ScheduleTable,
    onSelect: (ScheduleTable) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(ScheduleTable.REGULAR, ScheduleTable.HOLIDAY).forEach { table ->
            val selected = table == viewingTable
            val isActive = table == activeTable
            val bg = if (selected) colors.onSurface else colors.surface
            val fg = if (selected) colors.background else colors.onSurfaceVariant
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .border(
                        width = 1.dp,
                        color = if (selected) Color.Transparent else extended.line,
                        shape = CircleShape
                    )
                    .clickable { onSelect(table) }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(colors.primary)
                    )
                }
                Text(
                    text = ScheduleV2UiStatePolicy.tableFullLabel(table),
                    fontSize = 14.sp,
                    lineHeight = 17.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/** 紧凑星期筛选胶囊条：全部 / 一 二 三 四 五 六 日（今天附极轻小圆点） */
@Composable
private fun ScheduleWeekdayFilterStrip(
    selectedDay: Int?,
    todayIsoDay: Int,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val allSelected = selectedDay == null
        Box(
            modifier = Modifier
                .weight(1.35f)
                .height(32.dp)
                .clip(CircleShape)
                .background(if (allSelected) colors.primary else colors.surface)
                .border(
                    width = 1.dp,
                    color = if (allSelected) Color.Transparent else extended.line,
                    shape = CircleShape
                )
                .clickable { onSelect(null) },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "全部",
                fontSize = 12.sp,
                fontWeight = if (allSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (allSelected) colors.onPrimary else colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
            )
        }
        (1..7).forEach { day ->
            val selected = selectedDay == day
            val isToday = day == todayIsoDay
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.primary else colors.surface)
                    .border(
                        width = 1.dp,
                        color = if (selected) Color.Transparent else extended.line,
                        shape = CircleShape
                    )
                    .clickable { onSelect(day) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = ScheduleV2UiStatePolicy.weekdayShortName(day),
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
                if (isToday) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 3.dp)
                            .size(3.5.dp)
                            .clip(CircleShape)
                            .background(if (selected) colors.onPrimary else colors.primary)
                    )
                }
            }
        }
    }
}

/** 仅当前筛选星期无排课的轻量空态（不展示空白模板，仅提供添加时段与查看全部） */
@Composable
private fun ScheduleDayEmptyHint(
    day: Int,
    onAddSlot: () -> Unit,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "${ScheduleV2UiStatePolicy.weekdayFullName(day)}暂无排课",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface
        )
        Text(
            text = "可新增此时段，或切到全部查看整套课表",
            fontSize = 12.5.sp,
            color = extended.ink3,
            textAlign = TextAlign.Center
        )
        Row(
            modifier = Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HearthPillButton(
                text = "添加时段",
                onClick = onAddSlot,
                variant = HearthButtonVariant.Primary,
                height = 36.dp,
                horizontalPadding = 16.dp
            )
            HearthPillButton(
                text = "查看全部",
                onClick = onShowAll,
                variant = HearthButtonVariant.Tonal,
                height = 36.dp,
                horizontalPadding = 16.dp
            )
        }
    }
}

/** 通用 Hearth 空状态（四模式共用 / 计划库共用） */
@Composable
private fun HearthEmptyState(
    icon: ImageVector,
    title: String,
    desc: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(colors.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = extended.ink3,
                modifier = Modifier.size(22.dp)
            )
        }
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            modifier = Modifier.padding(top = 4.dp)
        )
        Text(
            text = desc,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = extended.ink3,
            textAlign = TextAlign.Center
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(modifier = Modifier.height(6.dp))
            HearthPillButton(
                text = actionLabel,
                onClick = onAction,
                variant = HearthButtonVariant.Tonal,
                height = 36.dp,
                horizontalPadding = 16.dp
            )
        }
    }
}

/** 通用 Hearth 空状态（计划库共用） */

/**
 * Hearth 竖向时间线单行时段：
 * - 节点圆环带 4dp 页面背景色呼吸断触留白（自动适配日夜主题）；
 * - 下一场节点加浅绿外环高亮；
 * - 开关使用 HearthSwitch；右侧 34dp ··· 与顶部模式操作 ··· 右缘严格对齐。
 */
@Composable
private fun HearthTimelineSlotRow(
    slot: ScheduleSlotEntity,
    steps: List<ScheduleStepEntity>,
    plans: List<ListeningPlanEntity>,
    planTrackCounts: Map<Long, Int> = emptyMap(),
    slidingRoundsByPlan: Map<Long, SlidingRoundsRuntime>,
    ebbinghausLastAdvanceDateByPlan: Map<Long, String>,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    isNextSlot: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelected: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEditSlot: (ScheduleSlotEntity) -> Unit,
    onOpenSlotMenu: () -> Unit,
    onAddStep: () -> Unit,
    onEditStep: (ScheduleStepEntity) -> Unit,
    onPlayStep: (ScheduleStepEntity) -> Unit,
    onShowStepRoles: (List<ChildRole>) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .then(
                if (selectionMode) Modifier.clickable(onClick = onToggleSelected) else Modifier
            )
    ) {
        if (selectionMode) {
            Box(
                modifier = Modifier
                    .padding(top = 8.dp, end = 6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.primary else colors.surface)
                    .border(
                        width = 1.5.dp,
                        color = if (selected) colors.primary else extended.lineStrong,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Icon(
                        imageVector = HearthIcons.Check,
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        // 时间列（等宽细体）
        Text(
            text = slot.startTime,
            modifier = Modifier
                .width(54.dp)
                .padding(top = 5.dp),
            fontSize = 18.5.sp,
            lineHeight = 25.sp,
            fontWeight = FontWeight.Light,
            color = if (slot.enabled) colors.onSurface else extended.ink3,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )

        // 竖轴线 + 4dp 呼吸断触节点圆环（拆分独立 Composable 压薄寄存器）
        TimelineAxisNode(
            enabled = slot.enabled,
            isFirst = isFirst,
            isLast = isLast,
            isNextSlot = isNextSlot
        )

        // 右侧时段内容列
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp, bottom = if (isLast) 8.dp else 18.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = slot.label.ifBlank { "串播" },
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            if (selectionMode) onToggleSelected() else onEditSlot(slot)
                        },
                    fontSize = 15.5.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (slot.enabled) colors.onSurface else extended.ink3,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                if (!selectionMode) {
                    HearthSwitch(
                        checked = slot.enabled,
                        onCheckedChange = onToggleEnabled,
                        width = 42.dp,
                        height = 24.dp
                    )
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onOpenSlotMenu),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = HearthIcons.MoreHorizontal,
                            contentDescription = "时段操作",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // 元信息行（首位展示紧凑星期徽章，避免单日筛选下误解改动范围）
            val daysBadge = ScheduleDaysOfWeek.formatBadge(slot.daysOfWeek)
            val metaParts = buildList {
                add(daysBadge)
                if (!slot.enabled) add("已停用")
                slot.speakerVolOverride?.let { add("外放 $it%") }
                slot.headsetVolOverride?.let { add("耳机 $it%") }
                add("${steps.size} 个步骤")
            }
            Text(
                text = metaParts.joinToString(" · "),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // 嵌套步骤轻白卡（拆分独立 Composable 压薄寄存器）
            if (!selectionMode) {
                TimelineStepsCard(
                    steps = steps,
                    plans = plans,
                    planTrackCounts = planTrackCounts,
                    slidingRoundsByPlan = slidingRoundsByPlan,
                    ebbinghausLastAdvanceDateByPlan = ebbinghausLastAdvanceDateByPlan,
                    roles = roles,
                    multiRoleEnabled = multiRoleEnabled,
                    onAddStep = onAddStep,
                    onEditStep = onEditStep,
                    onPlayStep = onPlayStep,
                    onShowStepRoles = onShowStepRoles
                )
            }
        }
    }
}

/** 时间线竖轴线 + 4dp 呼吸断触圆环节点 */
@Composable
private fun TimelineAxisNode(
    enabled: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    isNextSlot: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val axisColor = extended.lineStrong
    val bgColor = colors.background
    val nodeColor = if (enabled) colors.primary else extended.offline
    val haloColor = colors.primaryContainer
    Canvas(
        modifier = Modifier
            .width(22.dp)
            .fillMaxHeight()
    ) {
        val cx = size.width / 2f
        val cy = 17.dp.toPx()
        val strokeW = 2.dp.toPx()
        val outerRingRadius = 6.dp.toPx()
        val gapRadius = 10.dp.toPx()

        if (!isFirst) {
            drawLine(
                color = axisColor,
                start = Offset(cx, 0f),
                end = Offset(cx, size.height),
                strokeWidth = strokeW
            )
        } else if (!isLast) {
            drawLine(
                color = axisColor,
                start = Offset(cx, cy),
                end = Offset(cx, size.height),
                strokeWidth = strokeW
            )
        }
        if (isLast && !isFirst) {
            drawRect(
                color = bgColor,
                topLeft = Offset(cx - strokeW, cy),
                size = Size(strokeW * 2f, size.height - cy)
            )
        }

        drawCircle(color = bgColor, radius = gapRadius, center = Offset(cx, cy))
        if (isNextSlot) {
            drawCircle(color = haloColor, radius = 9.dp.toPx(), center = Offset(cx, cy))
        }
        drawCircle(color = bgColor, radius = outerRingRadius, center = Offset(cx, cy))
        drawCircle(
            color = nodeColor,
            radius = outerRingRadius - 1.25.dp.toPx(),
            center = Offset(cx, cy),
            style = Stroke(width = 2.5.dp.toPx())
        )
    }
}

/** 时间线时段内的步骤列表轻白卡 */
@Composable
private fun TimelineStepsCard(
    steps: List<ScheduleStepEntity>,
    plans: List<ListeningPlanEntity>,
    planTrackCounts: Map<Long, Int> = emptyMap(),
    slidingRoundsByPlan: Map<Long, SlidingRoundsRuntime>,
    ebbinghausLastAdvanceDateByPlan: Map<Long, String>,
    roles: List<ChildRole>,
    multiRoleEnabled: Boolean,
    onAddStep: () -> Unit,
    onEditStep: (ScheduleStepEntity) -> Unit,
    onPlayStep: (ScheduleStepEntity) -> Unit,
    onShowStepRoles: (List<ChildRole>) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthSurfaceCard(
        cornerRadius = 15.dp,
        modifier = Modifier.padding(top = 8.dp)
    ) {
        if (steps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .clickable { onAddStep() }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = "+ 添加第一个播放步骤",
                    fontSize = 13.sp,
                    color = extended.ink3
                )
            }
        } else {
            val roleById = if (multiRoleEnabled) roles.associateBy { it.id } else emptyMap()
            steps.forEachIndexed { stepIdx, step ->
                if (stepIdx > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 12.dp),
                        thickness = 1.dp,
                        color = extended.line
                    )
                }
                val plan = plans.firstOrNull { it.id == step.planId }
                val boundRoles = if (multiRoleEnabled) {
                    ChildRolePolicy.parseRoleIds(step.roleIdsJson).mapNotNull { roleById[it] }
                } else {
                    emptyList()
                }
                val roleUnassigned = multiRoleEnabled && boundRoles.isEmpty()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (multiRoleEnabled) {
                        if (!roleUnassigned && boundRoles.size == 1) {
                            // 单角色固定等宽高正圆底托，避免胶囊包裹单颗色点被拉伸成竖椭圆
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceVariant)
                                    .clickable { onShowStepRoles(boundRoles) },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(roleColorFromHex(boundRoles.first().colorHex))
                                )
                            }
                        } else {
                            HearthCompactPill(
                                height = 24.dp,
                                shape = CircleShape,
                                containerColor = if (roleUnassigned) extended.amberSoft else colors.surfaceVariant,
                                horizontalPadding = if (roleUnassigned) 7.dp else 6.dp,
                                contentGap = 3.dp,
                                onClick = {
                                    if (roleUnassigned) onEditStep(step) else onShowStepRoles(boundRoles)
                                }
                            ) {
                                if (roleUnassigned) {
                                    Text(
                                        text = "未标",
                                        fontSize = 10.5.sp,
                                        lineHeight = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.tertiary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                } else {
                                    boundRoles.take(3).forEach { r ->
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(roleColorFromHex(r.colorHex))
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onEditStep(step) }
                    ) {
                        Text(
                            text = plan?.name ?: "（计划已删除）",
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = plan?.let {
                                planSummary(
                                    it,
                                    step,
                                    slidingRoundsByPlan[it.id],
                                    ebbinghausLastAdvanceDateByPlan[it.id],
                                    totalTracks = planTrackCounts[it.id] ?: 0
                                )
                            } ?: "",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(enabled = step.enabled) { onPlayStep(step) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = HearthIcons.PlayCircle,
                            contentDescription = "试播此步骤",
                            tint = if (step.enabled) colors.primary else extended.ink3.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

// ==================== 弹层实现（100% Hearth 基础件） ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PauseSheet(
    isPaused: Boolean,
    onDismiss: () -> Unit,
    onApply: (Boolean, Long?) -> Unit
) {
    val now = System.currentTimeMillis()
    var mode by remember { mutableStateOf("options") }
    var hour by remember { mutableIntStateOf(21) }
    var minute by remember { mutableIntStateOf(0) }
    val hourOptions = remember { (1..23).toList() }
    val dayOptions = remember { (1..7).toList() }
    var pauseHours by remember { mutableIntStateOf(1) }
    var pauseDays by remember { mutableIntStateOf(1) }
    val colors = MaterialTheme.colorScheme

    HearthBottomSheet(
        title = "暂停排课",
        subtitle = "暂停后不再自动播放，进度冻结；手动点播不受影响",
        onDismissRequest = onDismiss,
        footer = if (!isPaused && mode != "options") {
            {
                HearthPillButton(
                    text = "返回",
                    onClick = { mode = "options" },
                    variant = HearthButtonVariant.Secondary,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
                HearthPillButton(
                    text = "确定",
                    onClick = {
                        when (mode) {
                            "time" -> onApply(true, nextOccurrenceEpoch(hour, minute))
                            "hours" -> onApply(true, now / 1000 + pauseHours * 3600L)
                            "days" -> onApply(true, now / 1000 + pauseDays * 86400L)
                        }
                    },
                    variant = HearthButtonVariant.Primary,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
            }
        } else null
    ) {
        if (isPaused) {
            HearthPillButton(
                text = "恢复排课",
                onClick = { onApply(false, null) },
                variant = HearthButtonVariant.Primary,
                height = 46.dp,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            when (mode) {
                "time" -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "暂停到 %02d:%02d（下一个该时刻自动恢复）".format(hour, minute),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WheelColumn(
                                items = (0..23).toList(),
                                selected = hour,
                                onSelected = { hour = it },
                                labelOf = { "%02d 时".format(it) },
                                modifier = Modifier.weight(1f)
                            )
                            WheelColumn(
                                items = (0..11).map { it * 5 },
                                selected = minute,
                                onSelected = { minute = it },
                                labelOf = { "%02d 分".format(it) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                "hours" -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "暂停时长：$pauseHours 小时",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")
                        )
                        WheelColumn(
                            items = hourOptions,
                            selected = pauseHours,
                            onSelected = { pauseHours = it },
                            labelOf = { "$it 小时" },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                "days" -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "暂停时长：$pauseDays 天",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")
                        )
                        WheelColumn(
                            items = dayOptions,
                            selected = pauseDays,
                            onSelected = { pauseDays = it },
                            labelOf = { "$it 天" },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                else -> {
                    HearthSheetGroupCard {
                        HearthSheetActionRow(
                            title = "一直暂停",
                            subtitle = "直到手动恢复",
                            showChevron = true,
                            onClick = { onApply(true, null) }
                        )
                        HearthSheetDivider()
                        HearthSheetActionRow(
                            title = "暂停到指定时间",
                            subtitle = "到点自动恢复",
                            showChevron = true,
                            onClick = { mode = "time" }
                        )
                        HearthSheetDivider()
                        HearthSheetActionRow(
                            title = "暂停几小时",
                            subtitle = "倒计时结束恢复",
                            showChevron = true,
                            onClick = { mode = "hours" }
                        )
                        HearthSheetDivider()
                        HearthSheetActionRow(
                            title = "暂停几天",
                            subtitle = "适合短途外出",
                            showChevron = true,
                            onClick = { mode = "days" }
                        )
                    }
                }
            }
        }
    }
}

/** 单列滚动轮盘（时间/音量选择用） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WheelColumn(
    items: List<Int>,
    selected: Int,
    onSelected: (Int) -> Unit,
    labelOf: (Int) -> String,
    modifier: Modifier = Modifier
) {
    val initial = items.indexOf(selected).coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    val fling = rememberSnapFlingBehavior(lazyListState = state)
    val colors = MaterialTheme.colorScheme
    val itemHeight = 38.dp

    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.firstVisibleItemIndex }
            .collect { (scrolling, index) ->
                if (!scrolling) onSelected(items[index.coerceIn(0, items.lastIndex)])
            }
    }

    Box(
        modifier = modifier.height(itemHeight * 3),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(itemHeight)
                .background(colors.primaryContainer.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
        )
        LazyColumn(
            state = state,
            flingBehavior = fling,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = itemHeight),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            items(count = items.size) { index ->
                val center = index == state.firstVisibleItemIndex
                Box(modifier = Modifier.height(itemHeight), contentAlignment = Alignment.Center) {
                    Text(
                        text = labelOf(items[index]),
                        fontSize = if (center) 16.5.sp else 13.5.sp,
                        fontWeight = if (center) FontWeight.Bold else FontWeight.Normal,
                        color = if (center) colors.primary else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum")
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanPickerSheet(
    plans: List<ListeningPlanEntity>,
    planUsage: Map<Long, Int>,
    planTrackCounts: Map<Long, Int> = emptyMap(),
    onDismiss: () -> Unit,
    onPick: (ListeningPlanEntity) -> Unit,
    onCreateNew: () -> Unit
) {
    val extended = LocalHearthColors.current
    HearthBottomSheet(
        title = "添加播放步骤",
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 440.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HearthPillButton(
                text = "新建计划",
                icon = HearthIcons.Plus,
                onClick = onCreateNew,
                variant = HearthButtonVariant.Tonal,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "或复用已有进度",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.5.sp,
                color = extended.ink3
            )
            if (plans.isEmpty()) {
                Text(
                    text = "还没有共享计划，请先新建计划后再添加",
                    fontSize = 13.sp,
                    color = extended.ink3,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                HearthSheetGroupCard {
                    plans.forEachIndexed { idx, plan ->
                        if (idx > 0) HearthSheetDivider(startPadding = 46.dp)
                        HearthSheetActionRow(
                            title = plan.name,
                            subtitle = "${planSummary(plan, null, totalTracks = planTrackCounts[plan.id] ?: 0)} · 被 ${planUsage[plan.id] ?: 0} 处引用",
                            icon = HearthIcons.Book,
                            showChevron = true,
                            onClick = { onPick(plan) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrackPickerSheet(
    tracks: List<PlanTrackItem>,
    initialSelected: Set<Long>,
    onDismiss: () -> Unit,
    onConfirm: (Set<Long>) -> Unit
) {
    var selected by remember { mutableStateOf(initialSelected) }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    HearthBottomSheet(
        title = "点选播放音频 (${selected.size}/${tracks.size})",
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 42.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "确定",
                onClick = { onConfirm(selected) },
                variant = HearthButtonVariant.Primary,
                height = 42.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        if (tracks.isEmpty()) {
            Text(
                text = "该目录暂无可播音频",
                fontSize = 13.5.sp,
                color = extended.ink3,
                modifier = Modifier.padding(vertical = 24.dp)
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HearthChip(
                    text = "全选",
                    tone = HearthChipTone.SurfaceVariant,
                    height = 30.dp,
                    horizontalPadding = 12.dp,
                    fontSize = 12f,
                    onClick = { selected = tracks.map { it.id }.toSet() }
                )
                HearthChip(
                    text = "清空",
                    tone = HearthChipTone.SurfaceVariant,
                    height = 30.dp,
                    horizontalPadding = 12.dp,
                    fontSize = 12f,
                    onClick = { selected = emptySet() }
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.background)
                    .border(1.dp, extended.line, RoundedCornerShape(18.dp))
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                ) {
                    items(count = tracks.size, key = { tracks[it].id }) { index ->
                        val track = tracks[index]
                        val checked = track.id in selected
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 15.dp),
                                thickness = 1.dp,
                                color = extended.line
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clickable {
                                    selected = if (checked) selected - track.id else selected + track.id
                                }
                                .padding(horizontal = 15.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(if (checked) colors.primary else Color.Transparent)
                                    .border(
                                        width = if (checked) 0.dp else 1.5.dp,
                                        color = if (checked) Color.Transparent else extended.lineStrong,
                                        shape = RoundedCornerShape(5.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (checked) {
                                    Icon(
                                        imageVector = HearthIcons.Check,
                                        contentDescription = null,
                                        tint = colors.onPrimary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                            Text(
                                text = "${index + 1}. ${track.title}",
                                modifier = Modifier.weight(1f),
                                fontSize = 14.5.sp,
                                lineHeight = 20.sp,
                                fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = formatMs(track.durationMs),
                                fontSize = 12.sp,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 结束条件紧凑胶囊（解除 M3 48dp 撑高，36dp 高 12dp 圆角） */
@Composable
private fun StopTypeChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val fg = when {
        !enabled -> extended.ink3.copy(alpha = 0.45f)
        selected -> if (extended.isDark) colors.primary else colors.onPrimaryContainer
        else -> colors.onSurfaceVariant
    }
    HearthCompactPill(
        modifier = modifier,
        height = 36.dp,
        shape = RoundedCornerShape(12.dp),
        containerColor = if (selected) colors.primaryContainer else colors.surfaceVariant,
        horizontalPadding = 6.dp,
        enabled = enabled,
        onClick = onClick
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            lineHeight = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ==================== 工具函数 ====================

internal fun modeLabel(mode: ScheduleMode, customModeName: String = "自定义"): String =
    ScheduleModeResolver.displayName(mode, customModeName)

/** 计划库列表行左侧模式矢量图标（对齐 Web 4 种模式 SVG，彻底杜绝豆腐块） */
internal fun planModeIcon(playMode: String): ImageVector = when (playMode) {
    PlaybackMode.SLIDING_WINDOW -> HearthIcons.ModeWindow
    PlaybackMode.SHUFFLE -> HearthIcons.ModeShuffle
    PlaybackMode.EBBINGHAUS -> HearthIcons.ModeCurve
    else -> HearthIcons.ModeSeq
}

/** 计划库列表行二级副标（保留模式、续播状态与关联时段数，不重复右侧集数胶囊） */
internal fun planLibrarySubtitle(
    plan: ListeningPlanEntity,
    slotCount: Int = 0,
    ebbinghausLastAdvanceDate: String? = null
): String {
    val base = when (plan.playMode) {
        PlaybackMode.ALL -> "顺序"
        PlaybackMode.SEQ_RESUME -> "顺序 · 续播"
        PlaybackMode.SHUFFLE -> "随机"
        PlaybackMode.SLIDING_WINDOW -> if (PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)) {
            "滑窗 · 续播"
        } else {
            "滑窗"
        }
        PlaybackMode.EBBINGHAUS -> {
            val today = LocalDate.now().toString()
            val pending = CrossDayPreview.pendingForPlan(
                plan = plan,
                lastAdvanceDate = ebbinghausLastAdvanceDate,
                today = today
            )
            val day = plan.ebbinghausDayIndex.coerceAtLeast(0) + if (pending) 1 else 0
            "艾宾浩斯 · 学习日 ${day + 1}" + if (pending) " · 跨日待推进" else ""
        }
        else -> plan.playMode
    }
    val slotSuffix = if (slotCount > 0) "${slotCount}处时段" else "未排程"
    return "$base · $slotSuffix"
}

internal fun planSummary(
    plan: ListeningPlanEntity,
    step: ScheduleStepEntity?,
    roundsRuntime: SlidingRoundsRuntime? = null,
    ebbinghausLastAdvanceDate: String? = null,
    totalTracks: Int = 0,
    today: String = LocalDate.now().toString()
): String {
    val slidingResumeEnabled = plan.playMode == PlaybackMode.SLIDING_WINDOW &&
        PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
    val mode = when (plan.playMode) {
        PlaybackMode.ALL -> "顺序"
        PlaybackMode.SEQ_RESUME -> "顺序 · 续播"
        PlaybackMode.SHUFFLE -> "随机"
        PlaybackMode.SLIDING_WINDOW -> if (slidingResumeEnabled) "滑窗 · 续播" else "滑窗"
        PlaybackMode.EBBINGHAUS -> "艾宾浩斯"
        else -> plan.playMode
    }
    val runtimeMatchesWindow = roundsRuntime != null &&
        (roundsRuntime.windowCursorIndex == null || roundsRuntime.windowCursorIndex == plan.cursorIndex)
    val inWindowIdx = if (slidingResumeEnabled && runtimeMatchesWindow) roundsRuntime?.trackIndexInWindow ?: 0 else 0
    val progress = when (plan.playMode) {
        PlaybackMode.SEQ_RESUME -> "第 ${plan.cursorIndex + 1} 集"
        PlaybackMode.SLIDING_WINDOW -> {
            if (plan.windowAdvance == WindowAdvance.BY_ROUNDS) {
                val target = PlanModeParams.targetRounds(plan.modeParamsJson)
                val cur = (if (runtimeMatchesWindow) roundsRuntime?.currentRound ?: 0 else 0)
                    .coerceIn(0, (target - 1).coerceAtLeast(0)) + 1
                val winSuffix = if (slidingResumeEnabled && inWindowIdx > 0) " · 窗内第 ${inWindowIdx + 1} 集" else ""
                "起始第 ${plan.cursorIndex + 1} 集 · 第 $cur/$target 遍$winSuffix"
            } else {
                val (previewStart, pending) = if (totalTracks > 0) {
                    SlidingWindowCalculator.previewNextStart(
                        totalTracks = totalTracks,
                        windowSize = plan.windowSize,
                        stepSize = plan.stepSize,
                        cursorIndex = plan.cursorIndex,
                        windowAdvance = plan.windowAdvance,
                        lastPlayedDate = plan.lastPlayedDate,
                        today = today,
                        windowPlayedDays = plan.windowPlayedDays,
                        advanceEveryNDays = plan.advanceEveryNDays
                    )
                } else {
                    val isPending = CrossDayPreview.pendingForPlan(plan, null, today, 0)
                    val next = plan.cursorIndex + if (isPending) plan.stepSize.coerceAtLeast(1) else 0
                    next to isPending
                }
                val winSuffix = if (slidingResumeEnabled && !pending && inWindowIdx > 0) " · 窗内第 ${inWindowIdx + 1} 集" else ""
                "起始第 ${previewStart + 1} 集$winSuffix" + if (pending) " · 跨日待推进" else ""
            }
        }
        PlaybackMode.EBBINGHAUS -> {
            val pending = CrossDayPreview.pendingForPlan(
                plan = plan,
                lastAdvanceDate = ebbinghausLastAdvanceDate,
                today = today
            )
            val day = plan.ebbinghausDayIndex.coerceAtLeast(0) + if (pending) 1 else 0
            "学习日 ${day + 1}" + if (pending) " · 跨日待推进" else ""
        }
        else -> ""
    }
    val stepPart = step?.let {
        when (it.stopType) {
            StepStopType.BY_ROUNDS -> "整体 ${it.repeatCount.coerceAtLeast(1)} 轮"
            StepStopType.BY_PER_TRACK -> "每集 ${it.repeatCount.coerceAtLeast(1)} 遍"
            StepStopType.BY_TOTAL_PLAYS -> "累计 ${it.repeatCount.coerceAtLeast(1)} 集"
            StepStopType.BY_DURATION_HARD -> "到点即停（${it.durationLimitMin.coerceAtLeast(1)} 分钟）"
            else -> "到点播完（${it.durationLimitMin.coerceAtLeast(1)} 分钟）"
        }
    } ?: ""
    return listOf(mode, progress, stepPart).filter { it.isNotBlank() }.joinToString(" · ")
}

/** 将底层毫秒停顿值格式化为秒文本（0 -> 空字符串，1500 -> "1.5"，2000 -> "2"） */
internal fun formatGapMsToSecondsText(gapMs: Long): String {
    val safe = gapMs.coerceAtLeast(0L)
    if (safe == 0L) return ""
    val sec = Math.round((safe / 1000.0) * 10.0) / 10.0
    return if (sec % 1.0 == 0.0) sec.toLong().toString() else String.format(Locale.US, "%.1f", sec)
}

/** 将秒文本安全解析为毫秒（限定 0..600 秒） */
internal fun parseGapSecondsTextToMs(text: String): Long {
    val sec = text.trim().toDoubleOrNull() ?: return 0L
    val clamped = sec.coerceIn(0.0, 600.0)
    return Math.round(clamped * 1000.0)
}

private fun sharedPlanSlots(
    planId: Long,
    slots: List<ScheduleSlotEntity>,
    stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
    customModeName: String = "自定义"
): List<String> = stepsBySlot.entries
    .filter { (_, steps) -> steps.any { it.planId == planId } }
    .mapNotNull { (slotId, _) -> slots.firstOrNull { it.id == slotId } }
    .sortedBy { it.startTime }
    .map { "${modeLabel(it.mode, customModeName)} ${it.startTime}" }

private fun sharedPlanHint(
    planId: Long,
    slots: List<ScheduleSlotEntity>,
    stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
    customModeName: String = "自定义"
): String? {
    val all = sharedPlanSlots(planId, slots, stepsBySlot, customModeName)
    if (all.isEmpty()) return null
    val labels = all.take(3)
    val suffix = if (all.size > 3) " 等 ${all.size} 处" else " 等"
    return "与 ${labels.joinToString("、")}${suffix}共用进度，修改窗口与起始集数将同步生效；更换目录将自动独立拆分"
}

internal fun planProgressText(
    plan: ListeningPlanEntity,
    roundsRuntime: SlidingRoundsRuntime? = null
): String = when (plan.playMode) {
    PlaybackMode.SEQ_RESUME -> "第 ${plan.cursorIndex + 1} 集 ${formatMs(plan.positionMs)}"
    PlaybackMode.SLIDING_WINDOW -> {
        val slidingResumeEnabled = PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
        val runtimeMatchesWindow = roundsRuntime != null &&
            (roundsRuntime.windowCursorIndex == null || roundsRuntime.windowCursorIndex == plan.cursorIndex)
        val inWindowIdx = if (slidingResumeEnabled && runtimeMatchesWindow) roundsRuntime?.trackIndexInWindow ?: 0 else 0
        val winText = if (slidingResumeEnabled && inWindowIdx > 0) " · 窗内第 ${inWindowIdx + 1} 集" else ""
        val posText = if (slidingResumeEnabled && plan.positionMs > 0L) " · ${formatMs(plan.positionMs)}" else ""
        if (plan.windowAdvance == WindowAdvance.BY_ROUNDS) {
            val target = PlanModeParams.targetRounds(plan.modeParamsJson)
            val cur = (if (runtimeMatchesWindow) roundsRuntime?.currentRound ?: 0 else 0)
                .coerceIn(0, (target - 1).coerceAtLeast(0)) + 1
            "起始第 ${plan.cursorIndex + 1} 集 · 第 $cur/$target 遍$winText$posText"
        } else {
            "起始第 ${plan.cursorIndex + 1} 集$winText$posText"
        }
    }
    PlaybackMode.EBBINGHAUS -> "学习日 ${plan.ebbinghausDayIndex.coerceAtLeast(0) + 1}"
    else -> "从头播放"
}

/** 从时段新建计划时命中同目录已有计划的三选一弹窗候选信息 */
private data class DuplicatePlanCandidate(
    val slotId: Long,
    val existingPlan: ListeningPlanEntity,
    val localFolder: FolderEntity? = null,
    val cloudPath: String? = null,
    val cloudName: String? = null
)

/** 计算下一个 HH:mm 的 epoch 秒（今天已过则取明天） */
private fun nextOccurrenceEpoch(hour: Int, minute: Int): Long {
    val now = LocalDateTime.now()
    var target = now.toLocalDate().atTime(LocalTime.of(hour, minute))
    if (!target.isAfter(now)) target = target.plusDays(1)
    return target.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() / 1000
}
