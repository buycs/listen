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
import androidx.compose.foundation.combinedClickable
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
import com.xunting.domain.schedule.ScheduleModeResolver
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

/**
 * 四模式排课页（炉边 Hearth 旗舰版，对齐 Web v230）：
 * 顶栏固定不透明吸顶（无 ···）、严格 4 行无框 Hero、日程时间线/计划库双段切换、
 * 4dp 呼吸断触竖向时间线、右缘对齐模式与时段 ···、全部弹层与弹窗 100% 换用 Hearth 基础件。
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

    // 空字符串表示尚未手动选择；首帧直接用今天实际生效的模式，避免先闪一下上学日
    var selectedModeName by rememberSaveable { mutableStateOf("") }
    val todayMode = remember(ui.configs, ui.control) {
        if (ui.configs.isEmpty()) {
            ScheduleMode.SCHOOL_DAY
        } else {
            val nowSec = System.currentTimeMillis() / 1000L
            val todayBit = ScheduleModeResolver.dayOfWeekBit(LocalDate.now())
            ScheduleModeResolver.resolveModeForDay(
                control = ui.control.copy(isPaused = false, pausedUntilEpochSec = null),
                configs = ui.configs,
                dayOfWeekBit = todayBit,
                nowEpochSec = nowSec
            ) ?: if (ui.control.isLongHoliday) ScheduleMode.LONG_HOLIDAY else ScheduleMode.SCHOOL_DAY
        }
    }
    val selectedMode = runCatching { ScheduleMode.valueOf(selectedModeName) }.getOrNull() ?: todayMode
    LaunchedEffect(ui.configs, ui.control, todayMode) {
        if (selectedModeName.isNotEmpty() || ui.configs.isEmpty()) return@LaunchedEffect
        selectedModeName = todayMode.name
    }

    var showPauseDialog by remember { mutableStateOf(false) }
    var showModeMenuSheet by remember { mutableStateOf(false) }
    var slotMenuTarget by remember { mutableStateOf<ScheduleSlotEntity?>(null) }
    var planMenuTarget by remember { mutableStateOf<ListeningPlanEntity?>(null) }

    var showAddSlot by remember { mutableStateOf(false) }
    var editingSlotId by remember { mutableStateOf<Long?>(null) }
    val editingSlot = editingSlotId?.let { id -> ui.slots.firstOrNull { it.id == id } }
    var changeSourcePlanId by remember { mutableStateOf<Long?>(null) }
    var addStepSlotId by remember { mutableStateOf<Long?>(null) }
    var newPlanSlotId by remember { mutableStateOf<Long?>(null) }
    var copySlotTarget by remember { mutableStateOf<ScheduleSlotEntity?>(null) }
    var copyOverwriteTarget by remember { mutableStateOf<Pair<ScheduleSlotEntity, ScheduleMode>?>(null) }
    var bulkCopyRequest by remember { mutableStateOf<BulkCopyDialogRequest?>(null) }
    var showClearModeConfirm by remember { mutableStateOf<ScheduleMode?>(null) }
    var selectionMode by remember { mutableStateOf<ScheduleMode?>(null) }
    // 批量选择状态严格收口在播放计划页内部：离开计划 Tab 时本页退出组合，状态自动销毁清零
    var selectedSlotIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var showCloudPicker by remember { mutableStateOf(false) }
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

    val isSelectionMode = selectionMode != null
    val exitSelectionMode: () -> Unit = {
        selectionMode = null
        selectedSlotIds = emptySet()
        showBatchDeleteConfirm = false
    }
    val openImportFromOther: (ScheduleMode) -> Unit = { mode ->
        if (ui.slots.none { it.mode != mode }) {
            viewModel.showToast("其他模式暂无排课可导入")
        } else {
            bulkCopyRequest = BulkCopyDialogRequest(
                entry = BulkCopyDialogEntry.IMPORT_TO_CURRENT,
                currentMode = mode
            )
        }
    }
    val selectionSlots = selectionMode?.let { mode ->
        ui.slots.filter { it.mode == mode }.sortedBy { it.startTime }
    }.orEmpty()
    val selectedModeSlots = ui.slots.filter { it.mode == selectedMode }.sortedBy { it.startTime }
    val displayedMode = selectionMode ?: selectedMode
    val displayedSlots = ui.slots.filter { it.mode == displayedMode }.sortedBy { it.startTime }

    // 选择态下系统返回键优先退出选择，不触发 MainActivity 切回首页；并同步给 MainActivity 隐藏全局悬浮底栏
    BackHandler(enabled = isSelectionMode) { exitSelectionMode() }
    LaunchedEffect(isSelectionMode) { onSelectionModeChange(isSelectionMode) }
    DisposableEffect(Unit) {
        onDispose { onSelectionModeChange(false) }
    }

    // 数据刷新时自动与当前模式现有槽 ID 取交集，避免残留已删 ID
    LaunchedEffect(selectionMode, selectionSlots.map { it.id }) {
        if (selectionMode == null) return@LaunchedEffect
        val validIds = selectionSlots.map { it.id }.toSet()
        val filtered = selectedSlotIds.intersect(validIds)
        if (filtered != selectedSlotIds) selectedSlotIds = filtered
    }

    val scheduleNowSec = System.currentTimeMillis() / 1000L
    val schedulePaused = ui.control.isEffectivelyPaused(scheduleNowSec)
    val nextSlot = ui.slots.firstOrNull { it.id == ui.nextSlotId }
    val nextAt = ui.nextTriggerAt
    val effectiveTodayMode = ScheduleModeResolver.resolveModeForDay(
        ui.control,
        ui.configs,
        ScheduleModeResolver.dayOfWeekBit(LocalDate.now()),
        scheduleNowSec
    )
    val heroStatusText = when {
        schedulePaused && ui.control.pausedUntilEpochSec != null -> "已暂停排课 · 到点恢复"
        schedulePaused -> "已暂停排课"
        ui.control.isLongHoliday -> "长假期接管中"
        effectiveTodayMode == ScheduleMode.SCHOOL_DAY -> "自动运行 · 今日上学日"
        effectiveTodayMode == ScheduleMode.REST_DAY -> "自动运行 · 今日休息日"
        effectiveTodayMode == ScheduleMode.CUSTOM -> "自动运行 · 今日$customModeName"
        effectiveTodayMode == ScheduleMode.LONG_HOLIDAY -> "长假期接管中"
        else -> "今日无排课"
    }
    val heroStatusDot = when {
        schedulePaused -> colors.tertiary
        effectiveTodayMode == null -> extended.offline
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
            selectedMode = selectedMode,
            displayedMode = displayedMode,
            displayedSlots = displayedSlots,
            isSelectionMode = isSelectionMode,
            selectedSlotIds = selectedSlotIds,
            onTogglePause = {
                if (schedulePaused) viewModel.setSchedulePaused(false, null)
                else showPauseDialog = true
            },
            onToggleLongHoliday = { viewModel.setLongHoliday(!ui.control.isLongHoliday) },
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
            onSelectMode = { selectedModeName = it.name },
            onLongPressMode = { mode ->
                bulkCopyRequest = BulkCopyDialogRequest(
                    entry = BulkCopyDialogEntry.COPY_FROM_CURRENT,
                    currentMode = mode
                )
            },
            onToggleWeekday = { viewModel.toggleWeekday(selectedMode, it) },
            onAddSlot = { showAddSlot = true },
            onOpenModeMenu = { showModeMenuSheet = true },
            onImportFromOther = { openImportFromOther(selectedMode) },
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
        selectionMode?.let { activeMode ->
            val activeIds = selectionSlots.map { it.id }.toSet()
            ScheduleSelectionBottomBar(
                state = ScheduleSelectionBarState(
                    selectedCount = selectedSlotIds.count { it in activeIds },
                    onCopyToOther = {
                        bulkCopyRequest = BulkCopyDialogRequest(
                            entry = BulkCopyDialogEntry.COPY_SELECTED,
                            currentMode = activeMode,
                            preselectedSlotIds = selectedSlotIds.intersect(activeIds),
                            exitSelectionOnConfirm = true
                        )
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
        customModeName = customModeName,
        selectedMode = selectedMode,
        selectedModeHasSlots = selectedModeSlots.isNotEmpty(),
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
            selectionMode = selectedMode
            selectedSlotIds = emptySet()
            showBatchDeleteConfirm = false
        },
        onCopyModeToOther = {
            showModeMenuSheet = false
            bulkCopyRequest = BulkCopyDialogRequest(
                entry = BulkCopyDialogEntry.COPY_FROM_CURRENT,
                currentMode = selectedMode
            )
        },
        onImportModeFromOther = {
            showModeMenuSheet = false
            openImportFromOther(selectedMode)
        },
        onClearMode = {
            showModeMenuSheet = false
            showClearModeConfirm = selectedMode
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
            copySlotTarget = slot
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
        selectedMode = selectedMode,
        selectionMode = selectionMode,
        selectedSlotIds = selectedSlotIds,
        viewModel = viewModel,
        showAddSlot = showAddSlot,
        onDismissAddSlot = { showAddSlot = false },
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
        showCloudPicker = showCloudPicker,
        changeSourcePlanId = changeSourcePlanId,
        newPlanSlotId = newPlanSlotId,
        onSwitchFolderToCloud = {
            showFolderPicker = false
            showCloudPicker = true
        },
        onClearPickers = {
            showFolderPicker = false
            showCloudPicker = false
            changeSourcePlanId = null
            newPlanSlotId = null
        },
        onPlanEditSelected = { planId ->
            editingPlanId = planId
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
        copySlotTarget = copySlotTarget,
        onCopySlotTargetChange = { copySlotTarget = it },
        copyOverwriteTarget = copyOverwriteTarget,
        onCopyOverwriteTargetChange = { copyOverwriteTarget = it },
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
        showClearModeConfirm = showClearModeConfirm,
        onClearModeConfirmChange = { showClearModeConfirm = it },
        showBatchDeleteConfirm = showBatchDeleteConfirm,
        onDismissBatchDeleteConfirm = { showBatchDeleteConfirm = false },
        bulkCopyRequest = bulkCopyRequest,
        onDismissBulkCopyRequest = { bulkCopyRequest = null },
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
    selectedMode: ScheduleMode,
    displayedMode: ScheduleMode,
    displayedSlots: List<ScheduleSlotEntity>,
    isSelectionMode: Boolean,
    selectedSlotIds: Set<Long>,
    onTogglePause: () -> Unit,
    onToggleLongHoliday: () -> Unit,
    onOpenSchedVolSheet: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onSelectMode: (ScheduleMode) -> Unit,
    onLongPressMode: (ScheduleMode) -> Unit,
    onToggleWeekday: (Int) -> Unit,
    onAddSlot: () -> Unit,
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
    Column(modifier = Modifier.fillMaxSize()) {
        HearthTopBar(
            title = "播放计划",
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
                ScheduleHeroSection(
                    heroStatusText = heroStatusText,
                    heroStatusDot = heroStatusDot,
                    schedulePaused = schedulePaused,
                    nextSlot = nextSlot,
                    nextAt = nextAt,
                    nowMinute = nowMinute,
                    customModeName = customModeName,
                    offlineBadge = offlineBadge,
                    isLongHoliday = ui.control.isLongHoliday,
                    speakerDefaultVolPercent = settings.speakerDefaultVolPercent,
                    scheduleHeadsetVolPercent = settings.scheduleHeadsetVolPercent,
                    onTogglePause = onTogglePause,
                    onToggleLongHoliday = onToggleLongHoliday,
                    onOpenSchedVolSheet = onOpenSchedVolSheet
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = XuntingDimens.PageHorizontal)
                        .padding(top = 18.dp)
                ) {
                    HearthSegmentedControl(
                        options = listOf("日程时间线", "计划库（${ui.plans.size}）"),
                        selectedIndex = planSeg,
                        onSelect = onSelectPlanSeg
                    )
                }

                if (planSeg == 0) {
                    ScheduleTimelineSubpage(
                        ui = ui,
                        settings = settings,
                        customModeName = customModeName,
                        selectedMode = selectedMode,
                        displayedMode = displayedMode,
                        displayedSlots = displayedSlots,
                        isSelectionMode = isSelectionMode,
                        selectedSlotIds = selectedSlotIds,
                        schedulePaused = schedulePaused,
                        onExitSelectionMode = onExitSelectionMode,
                        onToggleSelectAll = onToggleSelectAll,
                        onSelectMode = onSelectMode,
                        onLongPressMode = onLongPressMode,
                        onToggleWeekday = onToggleWeekday,
                        onAddSlot = onAddSlot,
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
    customModeName: String,
    selectedMode: ScheduleMode,
    selectedModeHasSlots: Boolean,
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
        ScheduleModeMenuSheet(
            modeLabel = modeLabel(selectedMode, customModeName),
            hasSlots = selectedModeHasSlots,
            onDismiss = onDismissModeMenuSheet,
            onBatchSelect = onBatchSelectMode,
            onCopyToOther = onCopyModeToOther,
            onImportFromOther = onImportModeFromOther,
            onClearMode = onClearMode
        )
    }

    slotMenuTarget?.let { slot ->
        ScheduleSlotMenuSheet(
            slot = slot,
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
    selectedMode: ScheduleMode,
    selectionMode: ScheduleMode?,
    selectedSlotIds: Set<Long>,
    viewModel: MainViewModel,
    showAddSlot: Boolean,
    onDismissAddSlot: () -> Unit,
    editingSlot: ScheduleSlotEntity?,
    onDismissEditingSlot: () -> Unit,
    onRequestAddStepFromSlotEditor: (Long) -> Unit,
    onEditStepFromSlotEditor: (ScheduleStepEntity) -> Unit,
    addStepSlotId: Long?,
    onDismissAddStep: () -> Unit,
    onRequestNewPlanForSlot: (Long) -> Unit,
    showFolderPicker: Boolean,
    showCloudPicker: Boolean,
    changeSourcePlanId: Long?,
    newPlanSlotId: Long?,
    onSwitchFolderToCloud: () -> Unit,
    onClearPickers: () -> Unit,
    onPlanEditSelected: (Long) -> Unit,
    duplicatePlanCandidate: DuplicatePlanCandidate?,
    onDuplicatePlanCandidateChange: (DuplicatePlanCandidate?) -> Unit,
    editingStep: ScheduleStepEntity?,
    onDismissEditingStep: () -> Unit,
    editingPlan: ListeningPlanEntity?,
    onDismissEditingPlan: () -> Unit,
    onChangeSourceFromPlanEditor: (Long) -> Unit,
    onResetEbbinghausFromPlanEditor: (Long) -> Unit,
    copySlotTarget: ScheduleSlotEntity?,
    onCopySlotTargetChange: (ScheduleSlotEntity?) -> Unit,
    copyOverwriteTarget: Pair<ScheduleSlotEntity, ScheduleMode>?,
    onCopyOverwriteTargetChange: (Pair<ScheduleSlotEntity, ScheduleMode>?) -> Unit,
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
    showClearModeConfirm: ScheduleMode?,
    onClearModeConfirmChange: (ScheduleMode?) -> Unit,
    showBatchDeleteConfirm: Boolean,
    onDismissBatchDeleteConfirm: () -> Unit,
    bulkCopyRequest: BulkCopyDialogRequest?,
    onDismissBulkCopyRequest: () -> Unit,
    onExitSelectionMode: () -> Unit
) {
    if (showAddSlot) {
        AddOrEditSlotSheet(
            mode = selectedMode,
            customModeName = customModeName,
            speakerGlobalVol = settings.speakerDefaultVolPercent,
            headsetGlobalVol = settings.scheduleHeadsetVolPercent,
            headsetSafetyCap = settings.headsetMaxVolPercent,
            onDismiss = onDismissAddSlot,
            onConfirm = { time, label, speakerVol, headsetVol ->
                onDismissAddSlot()
                viewModel.addSlot(selectedMode, time, label, speakerVol, headsetVol)
            }
        )
    }
    editingSlot?.let { slot ->
        AddOrEditSlotSheet(
            mode = slot.mode,
            customModeName = customModeName,
            initial = slot,
            steps = ui.stepsBySlot[slot.id].orEmpty().sortedBy { it.orderIndex },
            plans = ui.plans,
            slidingRoundsByPlan = ui.slidingRoundsByPlan,
            ebbinghausLastAdvanceDateByPlan = ui.ebbinghausLastAdvanceDateByPlan,
            speakerGlobalVol = settings.speakerDefaultVolPercent,
            headsetGlobalVol = settings.scheduleHeadsetVolPercent,
            headsetSafetyCap = settings.headsetMaxVolPercent,
            onDismiss = onDismissEditingSlot,
            onConfirm = { time, label, speakerVol, headsetVol ->
                onDismissEditingSlot()
                viewModel.updateSlot(slot.id, time, label, speakerVol, headsetVol)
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
            onDismiss = onDismissAddStep,
            onPick = { plan ->
                onDismissAddStep()
                viewModel.addStepFromPlan(slotId, plan.id)
            },
            onCreateNew = { onRequestNewPlanForSlot(slotId) }
        )
    }

    if (showFolderPicker) {
        FolderPickerSheet(
            folders = allFolders.filter { it.id in ui.visibleFolderIds },
            playableAlbumIds = ui.playableAlbumIds,
            title = if (changeSourcePlanId != null) "更换计划目录" else "新建计划：选择音频目录",
            onDismiss = onClearPickers,
            onCloud = onSwitchFolderToCloud,
            onPick = { folder ->
                onClearPickers()
                when {
                    newPlanSlotId != null -> {
                        val folderSource = LibrarySource.normalize(folder.source)
                        val normalizedUri = folder.relativePath.trim('/')
                        val existing = ui.plans.firstOrNull {
                            LibrarySource.normalize(it.source) == folderSource &&
                                it.sourceUri.trim('/') == normalizedUri
                        }
                        if (existing != null) {
                            onDuplicatePlanCandidateChange(
                                DuplicatePlanCandidate(
                                    slotId = newPlanSlotId,
                                    existingPlan = existing,
                                    localFolder = folder
                                )
                            )
                        } else {
                            viewModel.createPlanForSlot(newPlanSlotId, folder)
                        }
                    }
                    changeSourcePlanId != null -> {
                        viewModel.changePlanSource(changeSourcePlanId, folder.relativePath)
                        onPlanEditSelected(changeSourcePlanId)
                    }
                    else -> viewModel.createPlanFromFolder(folder)
                }
            }
        )
    }

    if (showCloudPicker) {
        CloudFolderPickerSheet(
            loadDirs = viewModel::loadCloudFolders,
            title = if (changeSourcePlanId != null) "更换计划目录（网盘）" else "新建计划：从网盘选择",
            onDismiss = onClearPickers,
            onPick = { path, name ->
                onClearPickers()
                when {
                    newPlanSlotId != null -> {
                        val normalizedUri = path.trim('/')
                        val existing = ui.plans.firstOrNull {
                            LibrarySource.normalize(it.source) == LibrarySource.NETDISK &&
                                it.sourceUri.trim('/') == normalizedUri
                        }
                        if (existing != null) {
                            onDuplicatePlanCandidateChange(
                                DuplicatePlanCandidate(
                                    slotId = newPlanSlotId,
                                    existingPlan = existing,
                                    cloudPath = path,
                                    cloudName = name
                                )
                            )
                        } else {
                            viewModel.createPlanForSlotFromCloud(newPlanSlotId, path, name)
                        }
                    }
                    changeSourcePlanId != null -> {
                        viewModel.changePlanSourceFromCloud(changeSourcePlanId, path)
                        onPlanEditSelected(changeSourcePlanId)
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
            sharedHint = sharedPlanHint(plan.id, ui.slots, ui.stepsBySlot, customModeName),
            onChangeSource = { onChangeSourceFromPlanEditor(plan.id) },
            onResetEbbinghaus = { onResetEbbinghausFromPlanEditor(plan.id) },
            onDismiss = onDismissEditingPlan,
            onSave = {
                onDismissEditingPlan()
                viewModel.updatePlan(it)
            }
        )
    }

    copySlotTarget?.let { slot ->
        ScheduleCopySlotSheet(
            slot = slot,
            customModeName = customModeName,
            onDismiss = { onCopySlotTargetChange(null) },
            onSelectMode = { mode ->
                onCopySlotTargetChange(null)
                val conflict = ui.slots.any {
                    it.mode == mode && it.startTime == slot.startTime
                }
                if (conflict) {
                    onCopyOverwriteTargetChange(slot to mode)
                } else {
                    viewModel.copySlotToMode(slot.id, mode, false)
                }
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
        copyOverwriteTarget = copyOverwriteTarget,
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
        onConfirmPendingGlobalSource = onPendingGlobalSourceConfirmed,
        onDismissCopyOverwrite = { onCopyOverwriteTargetChange(null) },
        onConfirmCopyOverwrite = { slotId, mode ->
            onCopyOverwriteTargetChange(null)
            viewModel.copySlotToMode(slotId, mode, true)
        }
    )

    showClearModeConfirm?.let { mode ->
        val slots = ui.slots.filter { it.mode == mode }
        val stepCount = slots.sumOf { ui.stepsBySlot[it.id].orEmpty().size }
        ClearModeConfirmDialog(
            modeLabel = modeLabel(mode, customModeName),
            slotCount = slots.size,
            stepCount = stepCount,
            onDismiss = { onClearModeConfirmChange(null) },
            onConfirm = {
                onClearModeConfirmChange(null)
                viewModel.clearMode(mode)
            }
        )
    }
    selectionMode?.let { activeMode ->
        if (showBatchDeleteConfirm) {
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
    bulkCopyRequest?.let { request ->
        UnifiedCopySlotsDialog(
            request = request,
            allSlots = ui.slots,
            stepsBySlot = ui.stepsBySlot,
            customModeName = customModeName,
            onDismiss = onDismissBulkCopyRequest,
            onConfirm = { source, target, slotIds, strategy, conflictPolicy ->
                onDismissBulkCopyRequest()
                viewModel.copySlots(source, target, slotIds, strategy, conflictPolicy)
                if (request.exitSelectionOnConfirm) onExitSelectionMode()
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
    isLongHoliday: Boolean,
    speakerDefaultVolPercent: Int,
    scheduleHeadsetVolPercent: Int,
    onTogglePause: () -> Unit,
    onToggleLongHoliday: () -> Unit,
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

        // 第 4 行：快捷胶囊行（长假期接管 + 通栏 [喇叭] 外放 XX% / [耳机] 耳机 XX%，360dp 单行不折行）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HearthChip(
                text = "长假期接管",
                icon = if (isLongHoliday) HearthIcons.Check else HearthIcons.Sun,
                tone = if (isLongHoliday) HearthChipTone.AccentSoft else HearthChipTone.Surface,
                height = 32.dp,
                horizontalPadding = 11.dp,
                fontSize = 12f,
                onClick = onToggleLongHoliday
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

/** 子页 1：日程时间线 */
@Composable
private fun ScheduleTimelineSubpage(
    ui: ScheduleUiState,
    settings: com.xunting.data.prefs.AppSettings,
    customModeName: String,
    selectedMode: ScheduleMode,
    displayedMode: ScheduleMode,
    displayedSlots: List<ScheduleSlotEntity>,
    isSelectionMode: Boolean,
    selectedSlotIds: Set<Long>,
    schedulePaused: Boolean,
    onExitSelectionMode: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onSelectMode: (ScheduleMode) -> Unit,
    onLongPressMode: (ScheduleMode) -> Unit,
    onToggleWeekday: (Int) -> Unit,
    onAddSlot: () -> Unit,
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
        // 4 模式深墨色胶囊条
        HearthModePillStrip(
            selected = selectedMode,
            customModeName = customModeName,
            longHolidayActive = ui.control.isLongHoliday,
            onSelect = onSelectMode,
            onLongPress = onLongPressMode,
            modifier = Modifier.padding(top = 16.dp)
        )

        if (selectedMode == ScheduleMode.LONG_HOLIDAY) {
            HearthModeBanner(
                text = if (ui.control.isLongHoliday) {
                    "长假期接管中，当前全周正按此模式执行"
                } else {
                    "开启「长假期接管」后，全周按此模式执行"
                },
                modifier = Modifier
                    .padding(horizontal = XuntingDimens.PageHorizontal)
                    .padding(top = 12.dp)
            )
        } else {
            HearthWeekdayDots(
                configs = ui.configs,
                activeMode = selectedMode,
                customModeName = customModeName,
                onToggle = onToggleWeekday,
                modifier = Modifier
                    .padding(horizontal = XuntingDimens.PageHorizontal)
                    .padding(top = 18.dp)
            )
            if (ui.configs.isNotEmpty()) {
                unassignedWeekdayHint(ui.configs)?.let { hint ->
                    Text(
                        text = hint,
                        modifier = Modifier
                            .padding(horizontal = XuntingDimens.PageHorizontal)
                            .padding(top = 6.dp),
                        fontSize = 11.5.sp,
                        color = extended.ink3
                    )
                }
            }
            if (ui.control.isLongHoliday) {
                HearthModeBanner(
                    text = "长假期接管中，全周排课优先按长假期执行",
                    modifier = Modifier
                        .padding(horizontal = XuntingDimens.PageHorizontal)
                        .padding(top = 10.dp)
                )
            }
        }
    }

    // 时间线小标题行（右缘 + 加时段 + 6dp + 34dp 模式 ···，与下方各时段卡 34dp ··· 右缘严格对齐）
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 20.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${modeLabel(displayedMode, customModeName)} · ${displayedSlots.size} 个时段",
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
                    contentDescription = "更多模式操作",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    // 四模式共用空状态
    if (!isSelectionMode && displayedSlots.isEmpty()) {
        HearthEmptyState(
            icon = HearthIcons.Calendar,
            title = "暂无时段",
            desc = "点「+ 加时段」新建，或从其他模式导入",
            actionLabel = "从其他模式复制排课",
            onAction = onImportFromOther,
            modifier = Modifier
                .padding(horizontal = XuntingDimens.PageHorizontal)
                .padding(top = 12.dp)
        )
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
                                imageVector = HearthIcons.Book,
                                contentDescription = null,
                                tint = if (extended.isDark) colors.primary else colors.onPrimaryContainer,
                                modifier = Modifier.size(17.dp)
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
                                text = planSummary(
                                    plan,
                                    null,
                                    roundsRuntime = ui.slidingRoundsByPlan[plan.id],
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
                                "${plan.cursorIndex + 1}集"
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
                options = listOf("外放音量", "耳机音量"),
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
    modeLabel: String,
    hasSlots: Boolean,
    onDismiss: () -> Unit,
    onBatchSelect: () -> Unit,
    onCopyToOther: () -> Unit,
    onImportFromOther: () -> Unit,
    onClearMode: () -> Unit
) {
    HearthBottomSheet(
        title = "$modeLabel · 更多操作",
        onDismissRequest = onDismiss
    ) {
        HearthSheetGroupCard {
            HearthSheetActionRow(
                title = "批量选择…",
                icon = HearthIcons.ListTasks,
                enabled = hasSlots,
                showChevron = true,
                onClick = onBatchSelect
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "复制到其他模式…",
                icon = HearthIcons.Copy,
                enabled = hasSlots,
                showChevron = true,
                onClick = onCopyToOther
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "从其他模式导入…",
                icon = HearthIcons.Download,
                showChevron = true,
                onClick = onImportFromOther
            )
            HearthSheetDivider()
            HearthSheetActionRow(
                title = "清空当前模式",
                icon = HearthIcons.Trash,
                isDestructive = true,
                enabled = hasSlots,
                onClick = onClearMode
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleSlotMenuSheet(
    slot: ScheduleSlotEntity,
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
                title = "复制到其他模式",
                icon = HearthIcons.Copy,
                showChevron = true,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleCopySlotSheet(
    slot: ScheduleSlotEntity,
    customModeName: String,
    onDismiss: () -> Unit,
    onSelectMode: (ScheduleMode) -> Unit
) {
    HearthBottomSheet(
        title = "复制时段到…",
        subtitle = "复制 ${slot.startTime} 及其全部步骤，学习进度继续共用。",
        onDismissRequest = onDismiss
    ) {
        HearthSheetGroupCard {
            val targetModes = ScheduleMode.entries.filter { it != slot.mode }
            targetModes.forEachIndexed { idx, mode ->
                if (idx > 0) HearthSheetDivider()
                HearthSheetActionRow(
                    title = modeLabel(mode, customModeName),
                    showChevron = true,
                    onClick = { onSelectMode(mode) }
                )
            }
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
    copyOverwriteTarget: Pair<ScheduleSlotEntity, ScheduleMode>?,
    onDismissDeletePlan: () -> Unit,
    onConfirmDeletePlan: (Long) -> Unit,
    onDismissDeleteSlot: () -> Unit,
    onConfirmDeleteSlot: (Long) -> Unit,
    onDismissDeleteStep: () -> Unit,
    onConfirmDeleteStep: (Long) -> Unit,
    onDismissResetEbbinghaus: () -> Unit,
    onConfirmResetEbbinghaus: (Long) -> Unit,
    onDismissPendingGlobalSource: () -> Unit,
    onConfirmPendingGlobalSource: (Long) -> Unit,
    onDismissCopyOverwrite: () -> Unit,
    onConfirmCopyOverwrite: (Long, ScheduleMode) -> Unit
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
            title = "重置学习进度？",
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
            title = "更换计划目录？",
            message = "该计划可能被多个时段共用。更换目录将影响所有引用它的时段；若只想改当前步骤，请从该步骤进入计划设置。",
            confirmLabel = "影响全部并继续",
            dismissLabel = "取消",
            isDestructive = false,
            onConfirm = { onConfirmPendingGlobalSource(planId) },
            onDismiss = onDismissPendingGlobalSource
        )
    }
    copyOverwriteTarget?.let { (slot, mode) ->
        HearthConfirmDialog(
            title = "覆盖目标时段？",
            message = "目标模式已有 ${slot.startTime} 时段，是否覆盖其原有步骤？",
            confirmLabel = "覆盖",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = { onConfirmCopyOverwrite(slot.id, mode) },
            onDismiss = onDismissCopyOverwrite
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

/** 播放计划页专属批量选择底部操作栏（Hearth 暖白浮层，仅页内渲染） */
@Composable
private fun ScheduleSelectionBottomBar(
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
                text = "复制到其他模式 (${state.selectedCount})",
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

/** 4 模式四等分通栏胶囊条（左右缘严格对齐上下分段与星期圆点，长按触发复制排课） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HearthModePillStrip(
    selected: ScheduleMode,
    customModeName: String,
    longHolidayActive: Boolean,
    onSelect: (ScheduleMode) -> Unit,
    onLongPress: (ScheduleMode) -> Unit,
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
        ScheduleMode.entries.forEach { mode ->
            val active = mode == selected
            val bg = if (active) colors.onSurface else colors.surface
            val fg = if (active) colors.background else colors.onSurfaceVariant
            val showDot = mode == ScheduleMode.LONG_HOLIDAY && longHolidayActive
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(35.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .border(
                        width = 1.dp,
                        color = if (active) Color.Transparent else extended.line,
                        shape = CircleShape
                    )
                    .combinedClickable(
                        onClick = { onSelect(mode) },
                        onLongClick = { onLongPress(mode) }
                    )
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
            ) {
                if (showDot) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (active) colors.background else colors.primary)
                    )
                }
                Text(
                    text = modeLabel(mode, customModeName),
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** 7 圆点星期三方互斥选择器（7 格等宽居中对齐，角标统一浅灰圆底 + 背景隔离环） */
@Composable
private fun HearthWeekdayDots(
    configs: Map<ScheduleMode, Int>,
    activeMode: ScheduleMode,
    customModeName: String,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val labels = listOf("一", "二", "三", "四", "五", "六", "日")
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val activeMask = configs[activeMode] ?: 0
    val mutualModes = listOf(ScheduleMode.SCHOOL_DAY, ScheduleMode.REST_DAY, ScheduleMode.CUSTOM)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        labels.forEachIndexed { index, label ->
            val bit = 1 shl index
            val isOn = (activeMask and bit) != 0
            val ownerShort = if (!isOn) {
                mutualModes.firstOrNull { it != activeMode && ((configs[it] ?: 0) and bit) != 0 }?.let { owner ->
                    when (owner) {
                        ScheduleMode.SCHOOL_DAY -> "上"
                        ScheduleMode.REST_DAY -> "休"
                        ScheduleMode.CUSTOM -> customModeName.take(1).ifEmpty { "自" }
                        ScheduleMode.LONG_HOLIDAY -> ""
                    }
                }.orEmpty()
            } else {
                ""
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(if (isOn) colors.primary else colors.surface)
                            .border(
                                width = 1.dp,
                                color = if (isOn) Color.Transparent else extended.line,
                                shape = CircleShape
                            )
                            .clickable { onToggle(index) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.5.sp,
                            fontWeight = if (isOn) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isOn) colors.onPrimary else colors.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    if (ownerShort.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 3.dp, y = (-3).dp)
                                .size(17.dp)
                                .clip(CircleShape)
                                .background(if (extended.isDark) extended.surface3 else colors.surfaceVariant)
                                .border(1.5.dp, colors.background, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = ownerShort,
                                fontSize = 10.sp,
                                lineHeight = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 柔和说明横幅（长假期动态文案，自然换行对齐 Web v230） */
@Composable
private fun HearthModeBanner(
    text: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(colors.primaryContainer.copy(alpha = 0.65f))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = HearthIcons.Info,
            contentDescription = null,
            tint = colors.onPrimaryContainer,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = text,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = colors.onPrimaryContainer,
            modifier = Modifier.weight(1f)
        )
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

/** 三方每周模式均未勾选的星期提示（当天无排课） */
private fun unassignedWeekdayHint(configs: Map<ScheduleMode, Int>): String? {
    val combined = (configs[ScheduleMode.SCHOOL_DAY] ?: 0) or
        (configs[ScheduleMode.REST_DAY] ?: 0) or
        (configs[ScheduleMode.CUSTOM] ?: 0)
    val names = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    val missing = names.filterIndexed { index, _ -> (combined and (1 shl index)) == 0 }
    return if (missing.isEmpty()) null else "未分配星期：${missing.joinToString("、")}（当天无排课）"
}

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

            // 元信息行
            val metaParts = buildList {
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
                                planSummary(it, step, slidingRoundsByPlan[it.id], ebbinghausLastAdvanceDateByPlan[it.id])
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
private fun CloudFolderPickerSheet(
    loadDirs: suspend (String) -> List<CloudFolderEntry>,
    title: String = "新建计划：从网盘选择",
    onDismiss: () -> Unit,
    onPick: (String, String) -> Unit
) {
    var path by remember { mutableStateOf("/") }
    var entries by remember { mutableStateOf<List<CloudFolderEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    LaunchedEffect(path) {
        loading = true
        error = null
        runCatching { loadDirs(path) }
            .onSuccess { entries = it }
            .onFailure {
                entries = emptyList()
                error = it.message ?: "网盘连接失败"
            }
        loading = false
    }

    val dirName = path.trim('/').substringAfterLast('/').ifBlank { "网盘目录" }
    HearthBottomSheet(
        title = title,
        subtitle = "只同步目录与曲目信息，不下载音频；创建计划后可按需缓存。",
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
                text = "选择此目录",
                onClick = { onPick(path, dirName) },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                enabled = !loading && error == null,
                modifier = Modifier.weight(1.2f)
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (path != "/") {
                    HearthChip(
                        text = "上一级",
                        icon = HearthIcons.ChevronLeft,
                        tone = HearthChipTone.SurfaceVariant,
                        height = 28.dp,
                        horizontalPadding = 10.dp,
                        fontSize = 11.5f,
                        onClick = { path = cloudParentPath(path) }
                    )
                }
                Text(
                    text = path,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.5.sp,
                    color = colors.onSurfaceVariant
                )
            }
            when {
                loading -> Text(
                    text = "正在读取网盘目录…",
                    fontSize = 13.5.sp,
                    color = extended.ink3,
                    modifier = Modifier.padding(vertical = 18.dp)
                )
                error != null -> Text(
                    text = error!!,
                    fontSize = 13.5.sp,
                    color = colors.error,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
                entries.isEmpty() -> Text(
                    text = "该目录下没有子目录",
                    fontSize = 13.5.sp,
                    color = extended.ink3,
                    modifier = Modifier.padding(vertical = 18.dp)
                )
                else -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    HearthSheetGroupCard {
                        entries.forEachIndexed { idx, entry ->
                            if (idx > 0) HearthSheetDivider(startPadding = 46.dp)
                            HearthSheetActionRow(
                                title = entry.name,
                                icon = HearthIcons.Folder,
                                showChevron = true,
                                onClick = { path = entry.path }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 网盘路径的上一级 */
private fun cloudParentPath(path: String): String {
    val trimmed = path.trimEnd('/')
    if (trimmed.isEmpty() || trimmed == "/") return "/"
    val index = trimmed.lastIndexOf('/')
    return if (index <= 0) "/" else trimmed.substring(0, index)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanPickerSheet(
    plans: List<ListeningPlanEntity>,
    planUsage: Map<Long, Int>,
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
                text = "新建音频计划",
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
                    text = "还没有共享计划，请先新建音频计划",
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
                            subtitle = "${planSummary(plan, null)} · 被 ${planUsage[plan.id] ?: 0} 处引用",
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
private fun FolderPickerSheet(
    folders: List<FolderEntity>,
    playableAlbumIds: Set<Long>,
    title: String = "新建计划：选择音频目录",
    onDismiss: () -> Unit,
    onCloud: () -> Unit,
    onPick: (FolderEntity) -> Unit
) {
    var currentId by remember { mutableStateOf<Long?>(null) }
    val byId = remember(folders) { folders.associateBy { it.id } }
    val children = remember(folders, currentId) {
        folders.filter { it.parentId == currentId }.sortedBy { it.name }
    }
    val path = remember(currentId, byId) {
        val chain = mutableListOf<String>()
        var id = currentId
        while (id != null) {
            val f = byId[id] ?: break
            chain.add(0, f.name)
            id = f.parentId
        }
        chain
    }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    HearthBottomSheet(
        title = title,
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (currentId != null) {
                    HearthChip(
                        text = "上一级",
                        icon = HearthIcons.ChevronLeft,
                        tone = HearthChipTone.SurfaceVariant,
                        height = 28.dp,
                        horizontalPadding = 9.dp,
                        fontSize = 11.5f,
                        onClick = { currentId = byId[currentId]?.parentId }
                    )
                }
                Text(
                    text = if (path.isEmpty()) "全部目录" else path.joinToString(" / "),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.5.sp,
                    color = colors.onSurfaceVariant
                )
                HearthChip(
                    text = "从网盘选择",
                    tone = HearthChipTone.AccentSoft,
                    height = 28.dp,
                    horizontalPadding = 10.dp,
                    fontSize = 11.5f,
                    onClick = onCloud
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (children.isEmpty()) {
                    Text(
                        text = "该目录下没有子目录",
                        fontSize = 13.5.sp,
                        color = extended.ink3,
                        modifier = Modifier.padding(vertical = 18.dp)
                    )
                } else {
                    HearthSheetGroupCard {
                        children.forEachIndexed { idx, folder ->
                            if (idx > 0) HearthSheetDivider(startPadding = 46.dp)
                            val hasChildren = folders.any { it.parentId == folder.id }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .clickable { currentId = folder.id }
                                    .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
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
                                    text = folder.name,
                                    modifier = Modifier.weight(1f),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (folder.isAlbum == 1 && folder.id in playableAlbumIds) {
                                    HearthChip(
                                        text = "选择",
                                        tone = HearthChipTone.AccentSoft,
                                        height = 28.dp,
                                        horizontalPadding = 12.dp,
                                        fontSize = 12f,
                                        onClick = { onPick(folder) }
                                    )
                                } else if (hasChildren) {
                                    Icon(
                                        imageVector = HearthIcons.ChevronRight,
                                        contentDescription = "进入",
                                        tint = extended.ink3,
                                        modifier = Modifier.size(16.dp)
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun StepParamsSheet(
    step: ScheduleStepEntity,
    roles: List<ChildRole> = emptyList(),
    multiRoleEnabled: Boolean = false,
    loadPreviewSource: suspend (Long) -> StepPreviewSource?,
    onDismiss: () -> Unit,
    onSave: (ScheduleStepEntity) -> Unit
) {
    val initialParams = remember(step.id) {
        step.modeParamsJson
            ?.let { runCatching { Json.decodeFromString<ModeParams>(it) }.getOrNull() }
            ?: ModeParams()
    }
    var stopType by remember { mutableStateOf(step.stopType) }
    var rounds by remember {
        mutableStateOf(
            if (step.stopType == StepStopType.BY_ROUNDS) step.repeatCount.coerceAtLeast(1).toString() else "1"
        )
    }
    var perTrack by remember {
        mutableStateOf(
            if (step.stopType == StepStopType.BY_PER_TRACK) step.repeatCount.coerceAtLeast(1).toString() else "1"
        )
    }
    var totalPlays by remember {
        mutableStateOf(
            if (step.stopType == StepStopType.BY_TOTAL_PLAYS) step.repeatCount.coerceAtLeast(1).toString() else "10"
        )
    }
    var softMinutes by remember {
        mutableStateOf(
            if (step.stopType == StepStopType.BY_DURATION) step.durationLimitMin.coerceAtLeast(1).toString() else "20"
        )
    }
    var hardMinutes by remember {
        mutableStateOf(
            if (step.stopType == StepStopType.BY_DURATION_HARD) step.durationLimitMin.coerceAtLeast(1).toString() else "20"
        )
    }
    var followFolderSpeed by remember { mutableStateOf(step.speed == null) }
    var speed by remember { mutableStateOf((step.speed ?: 1.0f).coerceIn(0.5f, 2.0f)) }
    var maxDuration by remember { mutableStateOf(step.maxDurationMin?.toString().orEmpty()) }
    var stepSpeedsText by remember { mutableStateOf(initialParams.stepSpeeds.joinToString(",")) }
    var gapSecText by remember { mutableStateOf(formatGapMsToSecondsText(initialParams.gapMs)) }
    var selectedRoleIds by remember(step.id) {
        mutableStateOf(
            ChildRolePolicy.parseRoleIds(step.roleIdsJson)
                .filter { id -> roles.any { it.id == id } }
                .toSet()
        )
    }
    var showAdvanced by remember { mutableStateOf(false) }

    var previewSource by remember { mutableStateOf<StepPreviewSource?>(null) }
    LaunchedEffect(step.planId) {
        previewSource = loadPreviewSource(step.planId)
    }

    val isDurationType = stopType == StepStopType.BY_DURATION ||
        stopType == StepStopType.BY_DURATION_HARD
    val valueText = when (stopType) {
        StepStopType.BY_ROUNDS -> rounds
        StepStopType.BY_PER_TRACK -> perTrack
        StepStopType.BY_TOTAL_PLAYS -> totalPlays
        StepStopType.BY_DURATION -> softMinutes
        else -> hardMinutes
    }
    val valueLabel = when (stopType) {
        StepStopType.BY_ROUNDS -> "播放轮数"
        StepStopType.BY_PER_TRACK -> "每首遍数"
        StepStopType.BY_TOTAL_PLAYS -> "累计首数"
        StepStopType.BY_DURATION -> "目标播放时长（分钟）"
        else -> "目标播放时长（分钟）"
    }
    val parsedSpeeds = remember(stepSpeedsText) {
        stepSpeedsText.split(',', '，').mapNotNull { it.trim().toFloatOrNull() }
    }
    val gapMs = parseGapSecondsTextToMs(gapSecText)
    val stepJson = remember { Json { encodeDefaults = false } }
    val paramsJson = remember(parsedSpeeds, gapMs) {
        if (parsedSpeeds.isEmpty() && gapMs == 0L) {
            null
        } else {
            stepJson.encodeToString(ModeParams(stepSpeeds = parsedSpeeds, gapMs = gapMs))
        }
    }

    val draftStep = step.copy(
        stopType = stopType,
        repeatCount = when (stopType) {
            StepStopType.BY_ROUNDS -> rounds.toIntOrNull()?.coerceAtLeast(1) ?: 1
            StepStopType.BY_PER_TRACK -> perTrack.toIntOrNull()?.coerceAtLeast(1) ?: 1
            StepStopType.BY_TOTAL_PLAYS -> totalPlays.toIntOrNull()?.coerceAtLeast(1) ?: 1
            else -> 1
        },
        durationLimitMin = when (stopType) {
            StepStopType.BY_DURATION -> softMinutes.toIntOrNull()?.coerceAtLeast(1) ?: 1
            StepStopType.BY_DURATION_HARD -> hardMinutes.toIntOrNull()?.coerceAtLeast(1) ?: 1
            else -> 0
        },
        maxDurationMin = if (isDurationType) null else maxDuration.toIntOrNull()?.takeIf { it > 0 },
        speed = if (followFolderSpeed) null else speed.coerceIn(0.5f, 2.0f),
        modeParamsJson = paramsJson,
        roleIdsJson = if (multiRoleEnabled) {
            ChildRolePolicy.encodeRoleIds(roles.filter { it.id in selectedRoleIds }.map { it.id })
        } else {
            step.roleIdsJson
        }
    )
    val preview = previewSource?.let {
        StepPreviewCalculator.calculate(
            it.plan, draftStep, it.tracks,
            folderDefaultSpeed = it.folderDefaultSpeed,
            ebbinghausTracks = it.ebbinghausTracks,
            pendingCrossDay = it.pendingCrossDay,
            slidingRoundsRuntime = it.slidingRoundsRuntime
        )
    }
    val previewHint = when {
        previewSource == null -> "正在加载曲目…"
        previewSource?.plan?.playMode == PlaybackMode.EBBINGHAUS &&
            previewSource?.ebbinghausTracks.isNullOrEmpty() -> "艾宾浩斯按当日复习队列生成，暂无可预览内容"
        previewSource?.tracks?.isEmpty() == true -> "该目录暂无可播曲目"
        else -> null
    }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    HearthBottomSheet(
        title = "步骤播放方式",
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
                onClick = { onSave(draftStep) },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 500.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "播放到什么时候停",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StopTypeChip(
                        label = "整体轮数",
                        selected = stopType == StepStopType.BY_ROUNDS,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_ROUNDS }
                    StopTypeChip(
                        label = "每首遍数",
                        selected = stopType == StepStopType.BY_PER_TRACK,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_PER_TRACK }
                    StopTypeChip(
                        label = "累计首数",
                        selected = stopType == StepStopType.BY_TOTAL_PLAYS,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_TOTAL_PLAYS }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StopTypeChip(
                        label = "到点播完",
                        selected = stopType == StepStopType.BY_DURATION,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_DURATION }
                    StopTypeChip(
                        label = "到点即停",
                        selected = stopType == StepStopType.BY_DURATION_HARD,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_DURATION_HARD }
                    Spacer(modifier = Modifier.weight(1f))
                }
            }

            val onStopValueChange: (String) -> Unit = { input ->
                val digits = input.filter { it.isDigit() }.take(3)
                when (stopType) {
                    StepStopType.BY_ROUNDS -> rounds = digits
                    StepStopType.BY_PER_TRACK -> perTrack = digits
                    StepStopType.BY_TOTAL_PLAYS -> totalPlays = digits
                    StepStopType.BY_DURATION -> softMinutes = digits
                    else -> hardMinutes = digits
                }
            }
            if (isDurationType) {
                HearthTextField(
                    value = valueText,
                    onValueChange = onStopValueChange,
                    label = valueLabel,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HearthTextField(
                        value = valueText,
                        onValueChange = onStopValueChange,
                        label = valueLabel,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    HearthTextField(
                        value = maxDuration,
                        onValueChange = { maxDuration = it.filter { c -> c.isDigit() }.take(3) },
                        label = "时长上限（分）",
                        placeholder = "不限",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (multiRoleEnabled && roles.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "听众角色（可多选，不选则不区分）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = extended.ink3
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        roles.forEach { role ->
                            val selected = role.id in selectedRoleIds
                            val fg = if (selected) {
                                if (extended.isDark) colors.primary else colors.onPrimaryContainer
                            } else {
                                colors.onSurfaceVariant
                            }
                            HearthCompactPill(
                                height = 32.dp,
                                shape = CircleShape,
                                containerColor = if (selected) colors.primaryContainer else colors.surfaceVariant,
                                horizontalPadding = 11.dp,
                                contentGap = 5.dp,
                                onClick = {
                                    selectedRoleIds = if (selected) {
                                        selectedRoleIds - role.id
                                    } else {
                                        selectedRoleIds + role.id
                                    }
                                }
                            ) {
                                RoleColorDot(colorHex = role.colorHex, size = 8.dp)
                                Text(
                                    text = role.name,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = fg,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                if (selected) {
                                    Icon(
                                        imageVector = HearthIcons.Check,
                                        contentDescription = null,
                                        tint = fg,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = "一起听时按设备实际时长只计一次，分角色各自完整计入。",
                        fontSize = 11.5.sp,
                        color = extended.ink3
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "倍速",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3
                )
                HearthSegmentedControl(
                    options = listOf("默认 1.0x", "自定义"),
                    selectedIndex = if (followFolderSpeed) 0 else 1,
                    onSelect = { followFolderSpeed = it == 0 }
                )
                if (!followFolderSpeed) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("播放速度", fontSize = 12.5.sp, color = extended.ink3)
                        HearthChip(
                            text = String.format(java.util.Locale.US, "%.2fx", speed),
                            tone = HearthChipTone.AccentSoft,
                            height = 24.dp,
                            horizontalPadding = 9.dp,
                            fontSize = 11.5f
                        )
                    }
                    WebSlider(
                        value = speed,
                        onValueChange = { raw ->
                            speed = (kotlin.math.round(raw * 20f) / 20f).coerceIn(0.5f, 2.0f)
                        },
                        valueRange = 0.5f..2.0f,
                        step = 0.05f,
                        allowTapToJump = false,
                        containerHeight = 32.dp
                    )
                }
            }

            HearthCompactPill(
                height = 30.dp,
                containerColor = colors.surfaceVariant,
                horizontalPadding = 12.dp,
                contentGap = 4.dp,
                onClick = { showAdvanced = !showAdvanced }
            ) {
                Text(
                    text = if (showAdvanced) "收起精听/跟读高级设置" else "精听/跟读高级设置",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }
            AnimatedVisibility(
                visible = showAdvanced,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HearthTextField(
                        value = stepSpeedsText,
                        onValueChange = { stepSpeedsText = it.filter { c -> c.isDigit() || c == '.' || c == ',' || c == '，' } },
                        label = "阶梯变速（逗号分隔）",
                        placeholder = "如 0.85,1.0"
                    )
                    HearthTextField(
                        value = gapSecText,
                        onValueChange = { raw ->
                            // 仅允许数字与单个小数点，兼容小数秒（如 0.5 / 1.5）
                            val filtered = buildString {
                                var hasDot = false
                                for (c in raw) {
                                    when {
                                        c.isDigit() -> append(c)
                                        c == '.' && !hasDot -> {
                                            hasDot = true
                                            append(c)
                                        }
                                    }
                                }
                            }.take(6)
                            gapSecText = filtered
                        },
                        label = "跟读停顿（秒，0 = 不停顿）",
                        placeholder = "0",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = extended.line)

            if (preview != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "播放预览 · 共 ${preview.totalCount} 首 · 约 ${((preview.totalWallMs + 59_999) / 60_000).coerceAtLeast(1)} 分钟",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                    )
                    if (preview.pendingCrossDay) {
                        HearthChip(
                            text = "跨日待推进",
                            tone = HearthChipTone.AccentSoft,
                            height = 22.dp,
                            horizontalPadding = 8.dp,
                            fontSize = 11f
                        )
                    }
                    preview.note?.let {
                        Text(it, fontSize = 11.5.sp, color = extended.ink3)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.background)
                            .border(1.dp, extended.line, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        preview.items.forEachIndexed { index, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${index + 1}.",
                                    fontSize = 12.sp,
                                    color = extended.ink3,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                                )
                                Text(
                                    text = item.title,
                                    modifier = Modifier.weight(1f),
                                    fontSize = 12.5.sp,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = formatMs(item.durationMs),
                                    fontSize = 12.sp,
                                    color = extended.ink3,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                        if (preview.truncated) {
                            Text(
                                text = "… 仅显示前 ${preview.items.size} 首",
                                fontSize = 11.5.sp,
                                color = extended.ink3
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = previewHint ?: "暂无可预览内容",
                    fontSize = 12.sp,
                    color = extended.ink3
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackPickerSheet(
    tracks: List<PlanTrackItem>,
    initialSelected: Set<Long>,
    onDismiss: () -> Unit,
    onConfirm: (Set<Long>) -> Unit
) {
    var selected by remember { mutableStateOf(initialSelected) }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    HearthBottomSheet(
        title = "点选播放音频（${selected.size}/${tracks.size}）",
        onDismissRequest = onDismiss,
        trailingAction = {
            HearthChip(
                text = "全选",
                tone = HearthChipTone.AccentSoft,
                height = 28.dp,
                horizontalPadding = 10.dp,
                fontSize = 11.5f,
                onClick = { selected = tracks.map { it.id }.toSet() }
            )
            HearthChip(
                text = "清空",
                tone = HearthChipTone.SurfaceVariant,
                height = 28.dp,
                horizontalPadding = 10.dp,
                fontSize = 11.5f,
                onClick = { selected = emptySet() }
            )
        },
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "确定",
                onClick = { onConfirm(selected) },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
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
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(count = tracks.size, key = { tracks[it].id }) { index ->
                    val track = tracks[index]
                    val checked = track.id in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (checked) colors.primaryContainer.copy(alpha = 0.55f) else Color.Transparent)
                            .clickable {
                                selected = if (checked) selected - track.id else selected + track.id
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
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
                                    contentDescription = null,
                                    tint = colors.onPrimary,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                        Text(
                            text = "${index + 1}. ${track.title}",
                            modifier = Modifier.weight(1f),
                            fontSize = 14.sp,
                            fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanEditorSheet(
    plan: ListeningPlanEntity,
    roundsRuntime: SlidingRoundsRuntime? = null,
    loadTracks: suspend (Long) -> List<PlanTrackItem>,
    sharedHint: String?,
    onChangeSource: () -> Unit,
    onResetEbbinghaus: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (ListeningPlanEntity) -> Unit
) {
    val versionKey = plan.id to plan.updatedAt
    var name by remember(versionKey) { mutableStateOf(plan.name) }
    var targetType by remember(versionKey) { mutableStateOf(plan.targetType) }
    var rangeStart by remember(versionKey) { mutableStateOf((plan.rangeStart ?: 1).toString()) }
    var rangeEnd by remember(versionKey) { mutableStateOf(plan.rangeEnd?.toString() ?: "") }
    var selectedIds by remember(versionKey) {
        mutableStateOf(PlanTrackSelection.parseIds(plan.trackIdsJson).toSet())
    }
    var tracks by remember { mutableStateOf<List<PlanTrackItem>>(emptyList()) }
    var showTrackPicker by remember { mutableStateOf(false) }
    LaunchedEffect(plan.id) {
        tracks = loadTracks(plan.id)
        if (rangeEnd.isBlank() || rangeEnd.toIntOrNull() == 0) {
            rangeEnd = tracks.size.toString()
        }
    }
    var mode by remember(versionKey) {
        mutableStateOf(if (plan.playMode == PlaybackMode.SEQ_RESUME) PlaybackMode.ALL else plan.playMode)
    }
    var resumeEnabled by remember(versionKey) {
        mutableStateOf(plan.playMode == PlaybackMode.SEQ_RESUME)
    }
    val initialPlanParams = remember(versionKey) {
        PlanModeParams.parse(plan.modeParamsJson)
    }
    var slidingResumeEnabled by remember(versionKey) {
        mutableStateOf(
            if (plan.playMode == PlaybackMode.SLIDING_WINDOW) {
                PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
            } else {
                true
            }
        )
    }
    var windowSize by remember(versionKey) { mutableStateOf(plan.windowSize.toString()) }
    var stepSize by remember(versionKey) { mutableStateOf(plan.stepSize.toString()) }
    var advance by remember(versionKey) { mutableStateOf(plan.windowAdvance) }
    var cursor by remember(versionKey) { mutableStateOf((plan.cursorIndex + 1).toString()) }
    var dayIndex by remember(versionKey) { mutableStateOf((plan.ebbinghausDayIndex + 1).toString()) }
    var advanceEveryDays by remember(versionKey) {
        mutableStateOf(plan.advanceEveryNDays.coerceAtLeast(1).toString())
    }
    var oldTrackRepeat by remember(versionKey) {
        mutableStateOf(plan.oldTrackRepeat.coerceIn(1, 10).toString())
    }
    var newTrackRepeat by remember(versionKey) {
        mutableStateOf(plan.newTrackRepeat.coerceIn(1, 10).toString())
    }
    var targetRounds by remember(versionKey) {
        val initVal = if (plan.windowAdvance == WindowAdvance.BY_ROUNDS) {
            initialPlanParams.targetRounds.coerceIn(1, 99)
        } else {
            initialPlanParams.targetRounds.takeIf { it > 1 }
                ?: PlanModeParams.DEFAULT_UI_TARGET_ROUNDS
        }
        mutableStateOf(initVal.toString())
    }
    var resumeRewindSec by remember(versionKey) {
        mutableStateOf(
            initialPlanParams.resumeRewindSec.coerceIn(
                PlanModeParams.MIN_RESUME_REWIND_SEC,
                PlanModeParams.MAX_RESUME_REWIND_SEC
            ).toString()
        )
    }
    var ebbinghausDailyNew by remember(versionKey) {
        mutableStateOf(initialPlanParams.dailyNew.coerceAtLeast(1).toString())
    }
    var ebbinghausIntervals by remember(versionKey) {
        mutableStateOf(initialPlanParams.intervals.joinToString(","))
    }
    var ebbinghausReviewRepeat by remember(versionKey) {
        mutableStateOf(initialPlanParams.reviewRepeat.coerceAtLeast(1).toString())
    }
    var ebbinghausNewRepeat by remember(versionKey) {
        mutableStateOf((initialPlanParams.newRepeat ?: initialPlanParams.reviewRepeat).coerceAtLeast(1).toString())
    }
    var showSlidingAdvanced by remember(versionKey) { mutableStateOf(false) }
    var showEbbinghausAdvanced by remember(versionKey) { mutableStateOf(false) }
    var pathExpanded by remember(versionKey) { mutableStateOf(false) }
    var pathOverflow by remember(plan.sourceUri) { mutableStateOf(false) }

    val windowSizeValue = windowSize.toIntOrNull()?.coerceAtLeast(1) ?: 1
    val stepSizeValue = stepSize.toIntOrNull()?.coerceAtLeast(1) ?: 1
    val oldRepeatValue = oldTrackRepeat.toIntOrNull()?.coerceIn(1, 10) ?: 1
    val newRepeatValue = newTrackRepeat.toIntOrNull()?.coerceIn(1, 10) ?: 1
    val windowPreview = remember(
        versionKey, tracks, windowSizeValue, stepSizeValue, cursor, oldRepeatValue, newRepeatValue
    ) {
        if (mode != PlaybackMode.SLIDING_WINDOW || tracks.isEmpty()) {
            null
        } else {
            val cursorIndex = ((cursor.toIntOrNull() ?: 1) - 1).coerceIn(0, tracks.lastIndex)
            val slice = SlidingWindowCalculator.calculateWindow(
                totalTracks = tracks.size,
                windowSize = windowSizeValue,
                stepSize = stepSizeValue,
                cursorIndex = cursorIndex
            )
            slice?.let {
                val indices = (it.startIndex until it.endExclusive).toList()
                val oldCount: Int
                val newCount: Int
                if (it.startIndex <= 0 || stepSizeValue >= windowSizeValue) {
                    oldCount = 0
                    newCount = indices.size
                } else {
                    val prevEndExclusive = maxOf(0, it.startIndex - stepSizeValue) + windowSizeValue
                    oldCount = indices.count { index -> index < prevEndExclusive }
                    newCount = indices.size - oldCount
                }
                WindowPreview(
                    oldCount = oldCount,
                    newCount = newCount,
                    totalPlays = oldCount * oldRepeatValue + newCount * newRepeatValue
                )
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val isSequentialGroup = mode == PlaybackMode.ALL

    HearthBottomSheet(
        title = "计划设置",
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
                onClick = {
                    val effectivePlayMode = if (mode == PlaybackMode.ALL) {
                        if (resumeEnabled) PlaybackMode.SEQ_RESUME else PlaybackMode.ALL
                    } else {
                        mode
                    }
                    val mergedParams = PlanModeParams.normalize(
                        initialPlanParams.copy(
                            targetRounds = if (mode == PlaybackMode.SLIDING_WINDOW && advance == WindowAdvance.BY_ROUNDS) {
                                (targetRounds.toIntOrNull() ?: PlanModeParams.DEFAULT_UI_TARGET_ROUNDS)
                                    .coerceIn(1, 99)
                            } else {
                                initialPlanParams.targetRounds
                            },
                            resumeRewindSec = (resumeRewindSec.toIntOrNull() ?: initialPlanParams.resumeRewindSec)
                                .coerceIn(
                                    PlanModeParams.MIN_RESUME_REWIND_SEC,
                                    PlanModeParams.MAX_RESUME_REWIND_SEC
                                ),
                            loopAtEnd = true,
                            resumeEnabled = when (mode) {
                                PlaybackMode.ALL -> resumeEnabled
                                PlaybackMode.SLIDING_WINDOW -> slidingResumeEnabled
                                else -> initialPlanParams.resumeEnabled
                            },
                            dailyNew = if (mode == PlaybackMode.EBBINGHAUS) {
                                ebbinghausDailyNew.toIntOrNull()?.coerceAtLeast(1) ?: 1
                            } else {
                                initialPlanParams.dailyNew
                            },
                            intervals = if (mode == PlaybackMode.EBBINGHAUS) {
                                PlanModeParams.parseIntervals(ebbinghausIntervals)
                            } else {
                                initialPlanParams.intervals
                            },
                            reviewRepeat = if (mode == PlaybackMode.EBBINGHAUS) {
                                ebbinghausReviewRepeat.toIntOrNull()?.coerceAtLeast(1) ?: 1
                            } else {
                                initialPlanParams.reviewRepeat
                            },
                            newRepeat = if (mode == PlaybackMode.EBBINGHAUS) {
                                ebbinghausNewRepeat.toIntOrNull()?.coerceAtLeast(1) ?: initialPlanParams.newRepeat
                            } else {
                                initialPlanParams.newRepeat
                            }
                        )
                    )
                    onSave(
                        plan.copy(
                            name = name.ifBlank { plan.name },
                            targetType = targetType,
                            rangeStart = if (targetType == TargetType.TRACK_RANGE) {
                                rangeStart.toIntOrNull()?.coerceAtLeast(1) ?: 1
                            } else null,
                            rangeEnd = if (targetType == TargetType.TRACK_RANGE) {
                                rangeEnd.toIntOrNull()?.coerceAtLeast(1)
                            } else null,
                            trackIdsJson = if (targetType == TargetType.SPECIFIC_TRACKS) {
                                PlanTrackSelection.encodeIds(tracks.filter { it.id in selectedIds }.map { it.id })
                            } else null,
                            playMode = effectivePlayMode,
                            windowSize = windowSize.toIntOrNull()?.coerceAtLeast(1) ?: plan.windowSize,
                            stepSize = stepSize.toIntOrNull()?.coerceAtLeast(1) ?: plan.stepSize,
                            windowAdvance = advance,
                            continueDaily = false,
                            advanceEveryNDays = advanceEveryDays.toIntOrNull()?.coerceAtLeast(1)
                                ?: plan.advanceEveryNDays,
                            oldTrackRepeat = oldTrackRepeat.toIntOrNull()?.coerceIn(1, 10) ?: 1,
                            newTrackRepeat = newTrackRepeat.toIntOrNull()?.coerceIn(1, 10) ?: 1,
                            cursorIndex = ((cursor.toIntOrNull() ?: (plan.cursorIndex + 1)) - 1).coerceAtLeast(0),
                            ebbinghausDayIndex = ((dayIndex.toIntOrNull() ?: (plan.ebbinghausDayIndex + 1)) - 1).coerceAtLeast(0),
                            modeParamsJson = PlanModeParams.encode(mergedParams)
                        )
                    )
                },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 500.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 目录路径 + 更换目录
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.background)
                    .border(1.dp, extended.line, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = plan.sourceUri,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { if (pathOverflow || pathExpanded) pathExpanded = !pathExpanded },
                    maxLines = if (pathExpanded) Int.MAX_VALUE else 1,
                    overflow = if (pathExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                    onTextLayout = { layout ->
                        if (!pathExpanded) pathOverflow = layout.hasVisualOverflow
                    }
                )
                HearthChip(
                    text = "更换目录",
                    tone = HearthChipTone.AccentSoft,
                    height = 28.dp,
                    horizontalPadding = 10.dp,
                    fontSize = 11.5f,
                    onClick = onChangeSource
                )
            }
            sharedHint?.let {
                HearthNoticeBanner(
                    text = it,
                    tone = HearthChipTone.AmberSoft,
                    icon = HearthIcons.Info
                )
            }

            HearthTextField(
                value = name,
                onValueChange = { name = it },
                label = "计划名称",
                placeholder = "输入计划名称"
            )

            // 播放内容
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "播放内容",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3
                )
                val targetIndex = when (targetType) {
                    TargetType.TRACK_RANGE -> 1
                    TargetType.SPECIFIC_TRACKS -> 2
                    else -> 0
                }
                HearthSegmentedControl(
                    options = listOf("整个目录", "区间选择", "点选音频"),
                    selectedIndex = targetIndex,
                    onSelect = { idx ->
                        targetType = when (idx) {
                            1 -> TargetType.TRACK_RANGE
                            2 -> TargetType.SPECIFIC_TRACKS
                            else -> TargetType.FOLDER
                        }
                    },
                    height = 36.dp,
                    fontSize = 12.5f
                )
                when (targetType) {
                    TargetType.TRACK_RANGE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            HearthTextField(
                                value = rangeStart,
                                onValueChange = { rangeStart = it.filter { c -> c.isDigit() }.take(4) },
                                label = "起始序号",
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            HearthTextField(
                                value = rangeEnd,
                                onValueChange = { rangeEnd = it.filter { c -> c.isDigit() }.take(4) },
                                label = "结束序号",
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "共 ${tracks.size} 首，序号从 1 开始、含首尾",
                            fontSize = 11.5.sp,
                            color = extended.ink3
                        )
                    }
                    TargetType.SPECIFIC_TRACKS -> {
                        HearthPillButton(
                            text = "点选音频（已选 ${selectedIds.size} / ${tracks.size} 首）",
                            onClick = { showTrackPicker = true },
                            variant = HearthButtonVariant.Tonal,
                            height = 42.dp,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    else -> Text(
                        text = "整个目录：共 ${tracks.size} 首",
                        fontSize = 11.5.sp,
                        color = extended.ink3
                    )
                }
            }

            // 1×4 单行播放模式栏
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "播放模式",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3
                )
                ModeChoiceRow(selected = mode, onSelect = { mode = it })
            }

            if (isSequentialGroup) {
                HearthSheetGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { resumeEnabled = !resumeEnabled }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("断点续播", fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                            Text("跨时段共享进度", fontSize = 12.sp, color = extended.ink3)
                        }
                        HearthSwitch(checked = resumeEnabled, onCheckedChange = { resumeEnabled = it })
                    }
                }
            }

            if (mode == PlaybackMode.SLIDING_WINDOW) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HearthTextField(
                        value = windowSize,
                        onValueChange = { windowSize = it.filter { c -> c.isDigit() }.take(2) },
                        label = "窗口大小",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    HearthTextField(
                        value = stepSize,
                        onValueChange = { stepSize = it.filter { c -> c.isDigit() }.take(2) },
                        label = "推进步进",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
                if (windowPreview != null) {
                    Text(
                        text = "本次窗口：旧曲 ${windowPreview.oldCount} 首、新曲 ${windowPreview.newCount} 首，共 ${windowPreview.totalPlays} 首",
                        fontSize = 12.sp,
                        color = extended.ink3,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                    )
                }
                if (stepSizeValue > windowSizeValue) {
                    HearthNoticeBanner(
                        text = "推进步进大于窗口大小，每次推进将跳过中间部分音频",
                        tone = HearthChipTone.AmberSoft,
                        icon = HearthIcons.AlertCircle
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("推进方式", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = extended.ink3)
                    val advanceOptions = listOf(
                        WindowAdvance.DAILY to "按日",
                        WindowAdvance.PER_TRIGGER to "按场",
                        WindowAdvance.BY_ROUNDS to "遍数",
                        WindowAdvance.MANUAL to "手动"
                    )
                    HearthSegmentedControl(
                        options = advanceOptions.map { it.second },
                        selectedIndex = advanceOptions.indexOfFirst { it.first == advance }.coerceAtLeast(0),
                        onSelect = { idx ->
                            val value = advanceOptions[idx].first
                            advance = value
                            if (value == WindowAdvance.BY_ROUNDS &&
                                (targetRounds.toIntOrNull() ?: 0) <= 1 &&
                                plan.windowAdvance != WindowAdvance.BY_ROUNDS
                            ) {
                                targetRounds = PlanModeParams.DEFAULT_UI_TARGET_ROUNDS.toString()
                            }
                        },
                        height = 36.dp,
                        fontSize = 12.5f
                    )
                }
                if (advance == WindowAdvance.DAILY) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HearthTextField(
                            value = advanceEveryDays,
                            onValueChange = { advanceEveryDays = it.filter { c -> c.isDigit() }.take(2) },
                            label = "每 N 天推一次",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(136.dp)
                        )
                        Text(
                            text = "当前窗口已播 ${plan.windowPlayedDays}/${plan.advanceEveryNDays.coerceAtLeast(1)} 天",
                            modifier = Modifier.weight(1f).padding(top = 18.dp),
                            fontSize = 12.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                }
                if (advance == WindowAdvance.BY_ROUNDS) {
                    val currentRoundsInt = (targetRounds.toIntOrNull() ?: 3).coerceIn(1, 99)
                    val doneRoundDisplay = (roundsRuntime?.currentRound ?: 0).coerceIn(0, (currentRoundsInt - 1).coerceAtLeast(0)) + 1
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HearthCompactPill(
                            modifier = Modifier.size(40.dp),
                            height = 40.dp,
                            shape = CircleShape,
                            containerColor = colors.surfaceVariant,
                            horizontalPadding = 0.dp,
                            onClick = { targetRounds = (currentRoundsInt - 1).coerceAtLeast(1).toString() }
                        ) {
                            Icon(HearthIcons.Minus, contentDescription = "减少", tint = colors.onSurface, modifier = Modifier.size(16.dp))
                        }
                        HearthTextField(
                            value = targetRounds,
                            onValueChange = { targetRounds = it.filter { c -> c.isDigit() }.take(2) },
                            label = "目标遍数",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(96.dp)
                        )
                        HearthCompactPill(
                            modifier = Modifier.size(40.dp),
                            height = 40.dp,
                            shape = CircleShape,
                            containerColor = colors.surfaceVariant,
                            horizontalPadding = 0.dp,
                            onClick = { targetRounds = (currentRoundsInt + 1).coerceAtMost(99).toString() }
                        ) {
                            Icon(HearthIcons.Plus, contentDescription = "增加", tint = colors.onSurface, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = "第 $doneRoundDisplay/$currentRoundsInt 遍\n跨天不清零",
                            modifier = Modifier.weight(1f),
                            fontSize = 11.5.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                }
                HearthCompactPill(
                    height = 30.dp,
                    containerColor = colors.surfaceVariant,
                    horizontalPadding = 12.dp,
                    onClick = { showSlidingAdvanced = !showSlidingAdvanced }
                ) {
                    Text(
                        text = if (showSlidingAdvanced) {
                            "收起高级重复设置"
                        } else {
                            "高级重复设置（旧${oldRepeatValue}遍 / 新${newRepeatValue}遍）"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (showSlidingAdvanced) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HearthTextField(
                            value = oldTrackRepeat,
                            onValueChange = { oldTrackRepeat = it.filter { c -> c.isDigit() }.take(2) },
                            label = "旧曲复习遍数",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        HearthTextField(
                            value = newTrackRepeat,
                            onValueChange = { newTrackRepeat = it.filter { c -> c.isDigit() }.take(2) },
                            label = "新曲重点遍数",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                HearthSheetGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { slidingResumeEnabled = !slidingResumeEnabled }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("断点续播", fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                            Text("跨时段共享进度", fontSize = 12.sp, color = extended.ink3)
                        }
                        HearthSwitch(checked = slidingResumeEnabled, onCheckedChange = { slidingResumeEnabled = it })
                    }
                }
            }

            val showRewindConfig = (isSequentialGroup && resumeEnabled) ||
                (mode == PlaybackMode.SLIDING_WINDOW && slidingResumeEnabled)
            if (showRewindConfig) {
                val rewindSecInt = (resumeRewindSec.toIntOrNull() ?: 3).coerceIn(3, 600)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("续播衔接回退", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = extended.ink3)
                    listOf(
                        listOf(3 to "3秒", 30 to "30秒", 60 to "1分"),
                        listOf(180 to "3分", 300 to "5分", 600 to "10分")
                    ).forEach { rowPresets ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowPresets.forEach { (sec, label) ->
                                HearthChip(
                                    text = label,
                                    tone = if (rewindSecInt == sec) HearthChipTone.AccentSoft else HearthChipTone.SurfaceVariant,
                                    height = 30.dp,
                                    horizontalPadding = 8.dp,
                                    fontSize = 12f,
                                    modifier = Modifier.weight(1f),
                                    onClick = { resumeRewindSec = sec.toString() }
                                )
                            }
                        }
                    }
                    HearthTextField(
                        value = resumeRewindSec,
                        onValueChange = { resumeRewindSec = it.filter { c -> c.isDigit() }.take(3) },
                        label = "自定义回退秒数（3~600）",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            }

            if ((isSequentialGroup && resumeEnabled) || mode == PlaybackMode.SLIDING_WINDOW) {
                HearthTextField(
                    value = cursor,
                    onValueChange = { cursor = it.filter { c -> c.isDigit() }.take(4) },
                    label = "起始集数（从 1 开始）",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }

            if (mode == PlaybackMode.EBBINGHAUS) {
                HearthTextField(
                    value = dayIndex,
                    onValueChange = { dayIndex = it.filter { c -> c.isDigit() }.take(4) },
                    label = "学习日（从 1 开始）",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                HearthCompactPill(
                    height = 30.dp,
                    containerColor = colors.surfaceVariant,
                    horizontalPadding = 12.dp,
                    onClick = { showEbbinghausAdvanced = !showEbbinghausAdvanced }
                ) {
                    Text(
                        text = if (showEbbinghausAdvanced) {
                            "收起记忆曲线高级参数"
                        } else {
                            "记忆曲线高级参数（新学${ebbinghausDailyNew.ifBlank { "1" }}集 / 复习${ebbinghausReviewRepeat.ifBlank { "1" }}遍）"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (showEbbinghausAdvanced) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HearthTextField(
                            value = ebbinghausDailyNew,
                            onValueChange = { ebbinghausDailyNew = it.filter { c -> c.isDigit() }.take(2) },
                            label = "每次新学集数",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        HearthTextField(
                            value = ebbinghausReviewRepeat,
                            onValueChange = { ebbinghausReviewRepeat = it.filter { c -> c.isDigit() }.take(2) },
                            label = "旧曲复习遍数",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    HearthTextField(
                        value = ebbinghausIntervals,
                        onValueChange = { ebbinghausIntervals = it },
                        label = "复习间隔天数（逗号分隔）",
                        placeholder = "如 1,2,4,7,15"
                    )
                    HearthTextField(
                        value = ebbinghausNewRepeat,
                        onValueChange = { ebbinghausNewRepeat = it.filter { c -> c.isDigit() }.take(2) },
                        label = "新曲学习遍数",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                HearthPillButton(
                    text = "重置学习进度",
                    onClick = onResetEbbinghaus,
                    variant = HearthButtonVariant.DangerSoft,
                    height = 42.dp,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Text(
                text = "当前进度：${planProgressText(plan, roundsRuntime)}",
                fontSize = 12.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
        }
    }

    if (showTrackPicker) {
        TrackPickerSheet(
            tracks = tracks,
            initialSelected = selectedIds,
            onDismiss = { showTrackPicker = false },
            onConfirm = { picked ->
                selectedIds = picked
                showTrackPicker = false
            }
        )
    }
}

@Composable
private fun ModeChoiceRow(selected: String, onSelect: (String) -> Unit) {
    val options = listOf(
        PlaybackMode.ALL to "顺序",
        PlaybackMode.SLIDING_WINDOW to "滑窗",
        PlaybackMode.SHUFFLE to "随机",
        PlaybackMode.EBBINGHAUS to "艾宾浩斯"
    )
    val effectiveSelected = if (selected == PlaybackMode.SEQ_RESUME) PlaybackMode.ALL else selected
    val selectedIdx = options.indexOfFirst { it.first == effectiveSelected }.coerceAtLeast(0)
    HearthSegmentedControl(
        options = options.map { it.second },
        selectedIndex = selectedIdx,
        onSelect = { idx -> onSelect(options[idx].first) },
        height = 36.dp,
        fontSize = 12.5f
    )
}

// ==================== 工具函数 ====================

internal fun modeLabel(mode: ScheduleMode, customModeName: String = "自定义"): String =
    ScheduleModeResolver.displayName(mode, customModeName)

internal fun planSummary(
    plan: ListeningPlanEntity,
    step: ScheduleStepEntity?,
    roundsRuntime: SlidingRoundsRuntime? = null,
    ebbinghausLastAdvanceDate: String? = null
): String {
    val mode = when (plan.playMode) {
        PlaybackMode.ALL -> "顺序播放"
        PlaybackMode.SEQ_RESUME -> "顺序播放 · 续播"
        PlaybackMode.SHUFFLE -> "随机抽取"
        PlaybackMode.SLIDING_WINDOW -> "滑动窗口"
        PlaybackMode.EBBINGHAUS -> "艾宾浩斯"
        else -> plan.playMode
    }
    val slidingResumeEnabled = plan.playMode == PlaybackMode.SLIDING_WINDOW &&
        PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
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
                val winSuffix = if (slidingResumeEnabled && inWindowIdx > 0) " · 窗内第 ${inWindowIdx + 1} 首" else ""
                "起始第 ${plan.cursorIndex + 1} 集 · 第 $cur/$target 遍$winSuffix"
            } else {
                val today = LocalDate.now().toString()
                val pending = plan.windowAdvance == WindowAdvance.DAILY &&
                    !plan.lastPlayedDate.isNullOrBlank() &&
                    plan.lastPlayedDate < today &&
                    plan.windowPlayedDays.coerceAtLeast(1) >= plan.advanceEveryNDays.coerceAtLeast(1)
                val start = plan.cursorIndex + if (pending) plan.stepSize.coerceAtLeast(1) else 0
                val winSuffix = if (slidingResumeEnabled && !pending && inWindowIdx > 0) " · 窗内第 ${inWindowIdx + 1} 首" else ""
                "起始第 ${start + 1} 集$winSuffix" + if (pending) " · 跨日待推进" else ""
            }
        }
        PlaybackMode.EBBINGHAUS -> {
            val today = LocalDate.now().toString()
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
            StepStopType.BY_PER_TRACK -> "每首 ${it.repeatCount.coerceAtLeast(1)} 遍"
            StepStopType.BY_TOTAL_PLAYS -> "累计 ${it.repeatCount.coerceAtLeast(1)} 首"
            StepStopType.BY_DURATION_HARD -> "到点即停 ${it.durationLimitMin.coerceAtLeast(1)} 分钟"
            else -> "限 ${it.durationLimitMin.coerceAtLeast(1)} 分钟"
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

private fun sharedPlanHint(
    planId: Long,
    slots: List<ScheduleSlotEntity>,
    stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
    customModeName: String = "自定义"
): String? {
    val refs = stepsBySlot.entries
        .filter { (_, steps) -> steps.any { it.planId == planId } }
        .mapNotNull { (slotId, _) -> slots.firstOrNull { it.id == slotId } }
        .sortedBy { it.startTime }
    if (refs.isEmpty()) return null
    val labels = refs.take(3).map { "${modeLabel(it.mode, customModeName)} ${it.startTime}" }
    val suffix = if (refs.size > 3) " 等 ${refs.size} 处" else " 等"
    return "与 ${labels.joinToString("、")}${suffix}共用进度，修改窗口与起始集数将同步生效；更换目录将自动独立拆分"
}

private fun planProgressText(
    plan: ListeningPlanEntity,
    roundsRuntime: SlidingRoundsRuntime? = null
): String = when (plan.playMode) {
    PlaybackMode.SEQ_RESUME -> "第 ${plan.cursorIndex + 1} 集 ${formatMs(plan.positionMs)}"
    PlaybackMode.SLIDING_WINDOW -> {
        val slidingResumeEnabled = PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
        val runtimeMatchesWindow = roundsRuntime != null &&
            (roundsRuntime.windowCursorIndex == null || roundsRuntime.windowCursorIndex == plan.cursorIndex)
        val inWindowIdx = if (slidingResumeEnabled && runtimeMatchesWindow) roundsRuntime?.trackIndexInWindow ?: 0 else 0
        val winText = if (slidingResumeEnabled && inWindowIdx > 0) " · 窗内第 ${inWindowIdx + 1} 首" else ""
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

/** 滑动窗口本次预览：旧曲/新曲首数与展开后的总首数 */
private data class WindowPreview(
    val oldCount: Int,
    val newCount: Int,
    val totalPlays: Int
)

/** 计算下一个 HH:mm 的 epoch 秒（今天已过则取明天） */
private fun nextOccurrenceEpoch(hour: Int, minute: Int): Long {
    val now = LocalDateTime.now()
    var target = now.toLocalDate().atTime(LocalTime.of(hour, minute))
    if (!target.isAfter(now)) target = target.plusDays(1)
    return target.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() / 1000
}
