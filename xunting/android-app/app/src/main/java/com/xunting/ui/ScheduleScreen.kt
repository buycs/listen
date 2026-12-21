package com.xunting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.WindowAdvance
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.domain.compiler.ModeParams
import com.xunting.domain.compiler.PlanTrackSelection
import com.xunting.domain.compiler.StepPreviewCalculator
import com.xunting.domain.schedule.ScheduleModeResolver
import com.xunting.domain.schedule.SlidingWindowCalculator
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * 四模式排课页（上学日 / 休息日 / 自定义 / 长假期）：状态徽章、暂停/长假期顶层接管、三方星期互斥、时间槽与串播步骤、计划参数。
 */
@Composable
fun ScheduleScreen(
    viewModel: MainViewModel
) {
    val ui by viewModel.scheduleUi.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val allFolders by viewModel.allFolders.collectAsState()
    val customModeName = ui.customModeName.ifBlank { settings.customModeName }.ifBlank { "自定义" }
    // 空字符串表示尚未手动选择；首帧直接用今天实际生效的模式，避免先闪一下上学日
    var selectedModeName by rememberSaveable { mutableStateOf("") }
    val todayMode = remember(ui.configs, ui.control) {
        if (ui.configs.isEmpty()) {
            ScheduleMode.SCHOOL_DAY
        } else {
            val nowSec = System.currentTimeMillis() / 1000L
            val todayBit = ScheduleModeResolver.dayOfWeekBit(LocalDate.now())
            // 初始化不受暂停影响：暂停也应显示今天本来的上学日/休息日/长假期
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
    var volumeEditKind by remember { mutableStateOf<String?>(null) }
    var showAddSlot by remember { mutableStateOf(false) }
    var editingSlot by remember { mutableStateOf<ScheduleSlotEntity?>(null) }
    var changeSourcePlanId by remember { mutableStateOf<Long?>(null) }
    var changeSourceStepId by remember { mutableStateOf<Long?>(null) }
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
    var showPlanPicker by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var showCloudPicker by remember { mutableStateOf(false) }
    var editingPlanId by remember { mutableStateOf<Long?>(null) }
    var editingPlanStepId by remember { mutableStateOf<Long?>(null) }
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
                editingPlanStepId = null
                viewModel.showToast("该计划已被远程删除")
            }
        }
        editingSlot?.let { slot ->
            if (ui.slots.none { it.id == slot.id }) {
                editingSlot = null
                viewModel.showToast("该时间槽已被远程删除")
            }
        }
        editingStep?.let { step ->
            if (ui.stepsBySlot.values.flatten().none { it.id == step.id }) {
                editingStep = null
                viewModel.showToast("该步骤已被远程删除")
            }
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
        editingPlanStepId = null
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

    // 选择态下系统返回键优先退出选择，不触发 MainActivity 切回首页
    BackHandler(enabled = isSelectionMode) { exitSelectionMode() }

    // 数据刷新时自动与当前模式现有槽 ID 取交集，避免残留已删 ID
    LaunchedEffect(selectionMode, selectionSlots.map { it.id }) {
        val activeMode = selectionMode ?: return@LaunchedEffect
        val validIds = selectionSlots.map { it.id }.toSet()
        val filtered = selectedSlotIds.intersect(validIds)
        if (filtered != selectedSlotIds) selectedSlotIds = filtered
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = if (isSelectionMode) 74.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
        // 第一块：排课控制 / 状态区（运行状态、暂停与长假期开关、排课音量）
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusCard(
                ui = ui,
                customModeName = customModeName,
                onTogglePause = { showPauseDialog = true },
                onToggleLongHoliday = { viewModel.setLongHoliday(!ui.control.isLongHoliday) }
            )

            // 排课音量：紧凑单行（上下内边距 2dp + 32dp 高的胶囊按钮）
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "排课音量",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { volumeEditKind = "speaker" },
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) { Text("外放 ${settings.speakerDefaultVolPercent}%", fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { volumeEditKind = "headset" },
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                    ) { Text("耳机 ${settings.scheduleHeadsetVolPercent}%", fontSize = 12.sp) }
                }
            }
        }

        // 第二块：模式与生效说明区（四模式标签 + 生效星期/模式提示，层级对齐 Web）
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isSelectionMode) {
                ScheduleSelectionTopBar(
                    selectedCount = displayedSlots.count { it.id in selectedSlotIds },
                    totalCount = displayedSlots.size,
                    onCancel = exitSelectionMode,
                    onToggleSelectAll = {
                        val allIds = displayedSlots.map { it.id }.toSet()
                        selectedSlotIds = if (allIds.isNotEmpty() && selectedSlotIds.containsAll(allIds)) {
                            emptySet()
                        } else {
                            allIds
                        }
                    }
                )
            } else {
                ModeTabs(
                    selected = selectedMode,
                    customModeName = customModeName,
                    longHolidayActive = ui.control.isLongHoliday,
                    hasSlots = selectedModeSlots.isNotEmpty(),
                    onSelect = { selectedModeName = it.name },
                    onLongPress = { mode ->
                        bulkCopyRequest = BulkCopyDialogRequest(
                            entry = BulkCopyDialogEntry.COPY_FROM_CURRENT,
                            currentMode = mode
                        )
                    },
                    onBatchSelect = { mode ->
                        selectionMode = mode
                        selectedSlotIds = emptySet()
                        showBatchDeleteConfirm = false
                    },
                    onCopyToOther = { mode ->
                        bulkCopyRequest = BulkCopyDialogRequest(
                            entry = BulkCopyDialogEntry.COPY_FROM_CURRENT,
                            currentMode = mode
                        )
                    },
                    onImportFromOther = openImportFromOther,
                    onClearMode = { mode -> showClearModeConfirm = mode }
                )
                if (selectedMode == ScheduleMode.LONG_HOLIDAY) {
                    LongHolidayModeHint()
                } else {
                    WeekdayRow(
                        mask = ui.configs[selectedMode] ?: 0,
                        onToggle = { viewModel.toggleWeekday(selectedMode, it) }
                    )
                    if (ui.configs.isNotEmpty()) {
                        unassignedWeekdayHint(ui.configs)?.let { hint ->
                            ModeHintLine(text = hint)
                        }
                    }
                    ModeHintLine(text = "上学日、休息日与自定义互斥，勾选会自动取消其他模式同一天")
                    if (ui.control.isLongHoliday) {
                        ModeTakeoverHint()
                    }
                }
            }
        }

        if (!isSelectionMode && displayedSlots.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "该模式还没有时间槽，点下方「添加时间槽」开始排课，或从其他模式复制已有排课",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { openImportFromOther(selectedMode) }
                            .padding(horizontal = 2.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "从其他模式复制排课",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
        displayedSlots.forEach { slot ->
            SlotCard(
                slot = slot,
                steps = ui.stepsBySlot[slot.id].orEmpty().sortedBy { it.orderIndex },
                plans = ui.plans,
                slidingRoundsByPlan = ui.slidingRoundsByPlan,
                ebbinghausLastAdvanceDateByPlan = ui.ebbinghausLastAdvanceDateByPlan,
                roles = settings.childRoles,
                multiRoleEnabled = settings.isMultiRoleEnabled,
                selectionMode = isSelectionMode,
                selected = slot.id in selectedSlotIds,
                onToggleSelected = {
                    selectedSlotIds = if (slot.id in selectedSlotIds) {
                        selectedSlotIds - slot.id
                    } else {
                        selectedSlotIds + slot.id
                    }
                },
                onToggleEnabled = { viewModel.setSlotEnabled(slot.id, it) },
                onEditSlot = { editingSlot = it },
                onDelete = { deletingSlot = slot },
                onAddStep = { addStepSlotId = slot.id },
                onDeleteStep = { stepId ->
                    deletingStep = ui.stepsBySlot.values.flatten().firstOrNull { it.id == stepId }
                },
                onMoveStep = { id, up -> viewModel.moveStep(id, up) },
                onEditPlan = { plan, step ->
                    editingPlanId = plan.id
                    editingPlanStepId = step.id
                },
                onCopy = { copySlotTarget = it },
                onEditStep = { editingStep = it },
                onPlayStep = { viewModel.startStepNow(slot.id, it.id) },
                onPrecache = { viewModel.precacheSlot(slot.id) },
                onStartNow = { viewModel.startSlotNow(slot.id) },
                onShowStepRoles = { boundRoles ->
                    viewModel.showToast("听众角色：" + boundRoles.joinToString("、") { it.name })
                }
            )
        }
        if (!isSelectionMode) {
            OutlinedButton(
                onClick = { showAddSlot = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("添加时间槽")
            }

            PlanListCard(
                plans = ui.plans,
                slidingRoundsByPlan = ui.slidingRoundsByPlan,
                ebbinghausLastAdvanceDateByPlan = ui.ebbinghausLastAdvanceDateByPlan,
                onCreate = { showFolderPicker = true },
                onEdit = {
                    editingPlanId = it.id
                    editingPlanStepId = null
                },
                onDelete = { deletingPlan = it },
                onAdvance = { plan, delta -> viewModel.advancePlanCursor(plan.id, delta) }
            )
        }
        }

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

    if (showPauseDialog) {
        PauseDialog(
            isPaused = ui.control.isPaused,
            onDismiss = { showPauseDialog = false },
            onApply = { paused, until ->
                showPauseDialog = false
                viewModel.setSchedulePaused(paused, until)
            }
        )
    }
    volumeEditKind?.let { kind ->
        val isHeadset = kind == "headset"
        val max = if (isHeadset) settings.headsetMaxVolPercent.coerceAtLeast(1) else 100
        var value by remember(kind) {
            mutableIntStateOf(
                if (isHeadset) {
                    settings.scheduleHeadsetVolPercent.coerceIn(0, max)
                } else {
                    settings.speakerDefaultVolPercent.coerceIn(0, 100)
                }
            )
        }
        AlertDialog(
            onDismissRequest = { volumeEditKind = null },
            title = { Text(if (isHeadset) "耳机音量上限" else "外放音量上限") },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("$value%", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    WheelColumn(
                        items = (0..max).toList(),
                        selected = value,
                        onSelected = { value = it },
                        labelOf = { "$it%" },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isHeadset) {
                        Text(
                            "不超过设置里的耳机安全上限（$max%）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (isHeadset) viewModel.setScheduleHeadsetVol(value)
                    else viewModel.setScheduleSpeakerVol(value)
                    volumeEditKind = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { volumeEditKind = null }) { Text("取消") } }
        )
    }
    if (showAddSlot) {
        AddSlotDialog(
            mode = selectedMode,
            customModeName = customModeName,
            speakerGlobalVol = settings.speakerDefaultVolPercent,
            headsetGlobalVol = settings.scheduleHeadsetVolPercent,
            headsetSafetyCap = settings.headsetMaxVolPercent,
            onDismiss = { showAddSlot = false },
            onConfirm = { time, label, speakerVol, headsetVol ->
                showAddSlot = false
                viewModel.addSlot(selectedMode, time, label, speakerVol, headsetVol)
            }
        )
    }
    editingSlot?.let { slot ->
        AddSlotDialog(
            mode = slot.mode,
            customModeName = customModeName,
            initial = slot,
            speakerGlobalVol = settings.speakerDefaultVolPercent,
            headsetGlobalVol = settings.scheduleHeadsetVolPercent,
            headsetSafetyCap = settings.headsetMaxVolPercent,
            onDismiss = { editingSlot = null },
            onConfirm = { time, label, speakerVol, headsetVol ->
                editingSlot = null
                viewModel.updateSlot(slot.id, time, label, speakerVol, headsetVol)
            }
        )
    }
    addStepSlotId?.let { slotId ->
        PlanPickerDialog(
            plans = ui.plans,
            planUsage = ui.stepsBySlot.values.flatten().groupingBy { it.planId }.eachCount(),
            onDismiss = { addStepSlotId = null },
            onPick = { plan ->
                addStepSlotId = null
                viewModel.addStepFromPlan(slotId, plan.id)
            },
            onCreateNew = {
                addStepSlotId = null
                newPlanSlotId = slotId
                showFolderPicker = true
            }
        )
    }
    if (showFolderPicker) {
        FolderPickerDialog(
            folders = allFolders.filter { it.id in ui.visibleFolderIds },
            playableAlbumIds = ui.playableAlbumIds,
            title = if (changeSourcePlanId != null) "更换计划目录" else "新建计划：选择音频目录",
            onDismiss = {
                showFolderPicker = false
                changeSourcePlanId = null
                changeSourceStepId = null
                newPlanSlotId = null
            },
            onCloud = {
                showFolderPicker = false
                showCloudPicker = true
            },
            onPick = { folder ->
                showFolderPicker = false
                val changeId = changeSourcePlanId
                val stepId = changeSourceStepId
                val planSlotId = newPlanSlotId
                changeSourcePlanId = null
                changeSourceStepId = null
                newPlanSlotId = null
                when {
                    planSlotId != null -> {
                        val folderSource = com.xunting.data.model.LibrarySource.normalize(folder.source)
                        val normalizedUri = folder.relativePath.trim('/')
                        val existing = ui.plans.firstOrNull {
                            com.xunting.data.model.LibrarySource.normalize(it.source) == folderSource &&
                                it.sourceUri.trim('/') == normalizedUri
                        }
                        if (existing != null) {
                            duplicatePlanCandidate = DuplicatePlanCandidate(
                                slotId = planSlotId,
                                existingPlan = existing,
                                localFolder = folder
                            )
                        } else {
                            viewModel.createPlanForSlot(planSlotId, folder)
                        }
                    }
                    stepId != null -> viewModel.changeStepSource(stepId, folder.relativePath)
                    changeId != null -> {
                        viewModel.changePlanSource(changeId, folder.relativePath)
                        editingPlanId = changeId
                    }
                    else -> viewModel.createPlanFromFolder(folder)
                }
            }
        )
    }
    if (showCloudPicker) {
        CloudFolderPickerDialog(
            loadDirs = viewModel::loadCloudFolders,
            title = if (changeSourcePlanId != null) "更换计划目录（网盘）" else "新建计划：从网盘选择",
            onDismiss = {
                showCloudPicker = false
                changeSourcePlanId = null
                changeSourceStepId = null
                newPlanSlotId = null
            },
            onPick = { path, name ->
                showCloudPicker = false
                val changeId = changeSourcePlanId
                val stepId = changeSourceStepId
                val planSlotId = newPlanSlotId
                changeSourcePlanId = null
                changeSourceStepId = null
                newPlanSlotId = null
                when {
                    planSlotId != null -> {
                        val normalizedUri = path.trim('/')
                        val existing = ui.plans.firstOrNull {
                            com.xunting.data.model.LibrarySource.normalize(it.source) == com.xunting.data.model.LibrarySource.NETDISK &&
                                it.sourceUri.trim('/') == normalizedUri
                        }
                        if (existing != null) {
                            duplicatePlanCandidate = DuplicatePlanCandidate(
                                slotId = planSlotId,
                                existingPlan = existing,
                                cloudPath = path,
                                cloudName = name
                            )
                        } else {
                            viewModel.createPlanForSlotFromCloud(planSlotId, path, name)
                        }
                    }
                    stepId != null -> viewModel.changeStepSourceFromCloud(stepId, path)
                    changeId != null -> {
                        viewModel.changePlanSourceFromCloud(changeId, path)
                        editingPlanId = changeId
                    }
                    else -> viewModel.createPlanFromCloudFolder(path, name)
                }
            }
        )
    }
    duplicatePlanCandidate?.let { candidate ->
        AlertDialog(
            onDismissRequest = { duplicatePlanCandidate = null },
            title = { Text("已有同目录计划") },
            text = {
                Text(
                    "已存在指向同一目录的计划「${candidate.existingPlan.name}」。\n" +
                        "直接复用可跨时间槽共享播放进度与断点；若需各自独立进度，可新建计划。"
                )
            },
            confirmButton = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            duplicatePlanCandidate = null
                            viewModel.addStepFromPlan(candidate.slotId, candidate.existingPlan.id)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("直接复用共享进度（推荐）", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            duplicatePlanCandidate = null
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
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("仍新建独立计划", maxLines = 1)
                    }
                    TextButton(
                        onClick = { duplicatePlanCandidate = null },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("取消", maxLines = 1)
                    }
                }
            }
        )
    }
    editingStep?.let { step ->
        StepParamsDialog(
            step = step,
            playMode = ui.plans.firstOrNull { it.id == step.planId }?.playMode,
            roles = settings.childRoles,
            multiRoleEnabled = settings.isMultiRoleEnabled,
            loadPreviewSource = viewModel::loadStepPreviewSource,
            onDismiss = { editingStep = null },
            onSave = {
                editingStep = null
                viewModel.updateStep(it)
            }
        )
    }
    deletingPlan?.let { plan ->
        val refSlotTimes = ui.stepsBySlot.entries
            .filter { (_, steps) -> steps.any { it.planId == plan.id } }
            .mapNotNull { (slotId, _) -> ui.slots.firstOrNull { it.id == slotId }?.startTime }
            .sorted()
        AlertDialog(
            onDismissRequest = { deletingPlan = null },
            title = { Text("删除计划") },
            text = {
                if (refSlotTimes.isEmpty()) {
                    Text("删除「${plan.name}」？此操作不可恢复。")
                } else {
                    Text(
                        "该计划已被 ${refSlotTimes.joinToString("、")} 的时间槽引用，" +
                            "删除会同时移除这些时间槽里的播放步骤，且不可恢复。确定删除「${plan.name}」？"
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deletingPlan = null
                    viewModel.deletePlan(plan.id)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingPlan = null }) { Text("取消") } }
        )
    }
    deletingSlot?.let { slot ->
        val stepCount = ui.stepsBySlot[slot.id].orEmpty().size
        val labelSuffix = if (slot.label.isBlank()) "" else "（${slot.label}）"
        val stepSuffix = if (stepCount > 0) "（含 $stepCount 个步骤）" else ""
        AlertDialog(
            onDismissRequest = { deletingSlot = null },
            title = { Text("删除时间槽") },
            text = { Text("删除时间槽「${slot.startTime}$labelSuffix」$stepSuffix？此操作不可恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    deletingSlot = null
                    viewModel.deleteSlot(slot.id)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingSlot = null }) { Text("取消") } }
        )
    }
    deletingStep?.let { step ->
        val planName = ui.plans.firstOrNull { it.id == step.planId }?.name ?: "（计划已删除）"
        val slotTime = ui.slots.firstOrNull { it.id == step.slotId }?.startTime
        val slotSuffix = if (slotTime != null) "（时间槽 $slotTime）" else ""
        AlertDialog(
            onDismissRequest = { deletingStep = null },
            title = { Text("删除步骤") },
            text = { Text("删除步骤「$planName」$slotSuffix？此操作不可恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    deletingStep = null
                    viewModel.deleteStep(step.id)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingStep = null }) { Text("取消") } }
        )
    }
    editingPlan?.let { plan ->
        PlanEditorDialog(
            plan = plan,
            roundsRuntime = ui.slidingRoundsByPlan[plan.id],
            loadTracks = viewModel::loadPlanTracks,
            sharedHint = sharedPlanHint(plan.id, ui.slots, ui.stepsBySlot, customModeName),
            onChangeSource = {
                val stepId = editingPlanStepId
                editingPlanId = null
                if (stepId != null) {
                    changeSourcePlanId = plan.id
                    changeSourceStepId = stepId
                    showFolderPicker = true
                } else {
                    // 独立计划列表入口：先明确提示会影响所有引用该计划的时间槽
                    pendingGlobalSourcePlanId = plan.id
                }
            },
            onResetEbbinghaus = {
                editingPlanId = null
                resettingEbbinghausPlanId = plan.id
            },
            onDismiss = {
                editingPlanId = null
                editingPlanStepId = null
            },
            onSave = {
                editingPlanId = null
                editingPlanStepId = null
                viewModel.updatePlan(it)
            }
        )
    }
    resettingEbbinghausPlanId?.let { planId ->
        AlertDialog(
            onDismissRequest = { resettingEbbinghausPlanId = null },
            title = { Text("重置学习进度？") },
            text = { Text("将清零学习日、游标与断点，并清空该计划的艾宾浩斯复习历史。此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    resettingEbbinghausPlanId = null
                    viewModel.resetEbbinghausProgress(planId)
                }) { Text("重置", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { resettingEbbinghausPlanId = null }) { Text("取消") }
            }
        )
    }
    pendingGlobalSourcePlanId?.let { planId ->
        AlertDialog(
            onDismissRequest = { pendingGlobalSourcePlanId = null },
            title = { Text("更换计划目录？") },
            text = { Text("该计划被多个时间槽共用。更换目录将影响所有引用它的时间槽；若只想改当前步骤，请从该步骤进入计划设置。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingGlobalSourcePlanId = null
                    changeSourcePlanId = planId
                    changeSourceStepId = null
                    showFolderPicker = true
                }) { Text("影响全部并继续") }
            },
            dismissButton = {
                TextButton(onClick = { pendingGlobalSourcePlanId = null }) { Text("取消") }
            }
        )
    }
    copySlotTarget?.let { slot ->
        AlertDialog(
            onDismissRequest = { copySlotTarget = null },
            title = { Text("复制时间槽到…") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("复制 ${slot.startTime} 及其全部步骤，学习进度继续共用。", style = MaterialTheme.typography.bodySmall)
                    ScheduleMode.entries.filter { it != slot.mode }.forEach { mode ->
                        TextButton(
                            onClick = {
                                copySlotTarget = null
                                val conflict = ui.slots.any {
                                    it.mode == mode && it.startTime == slot.startTime
                                }
                                if (conflict) {
                                    copyOverwriteTarget = slot to mode
                                } else {
                                    viewModel.copySlotToMode(slot.id, mode, false)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(modeLabel(mode, customModeName)) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { copySlotTarget = null }) { Text("取消") } }
        )
    }
    copyOverwriteTarget?.let { (slot, mode) ->
        AlertDialog(
            onDismissRequest = { copyOverwriteTarget = null },
            title = { Text("覆盖目标时段？") },
            text = { Text("目标模式已有 ${slot.startTime} 时段，是否覆盖其原有步骤？") },
            confirmButton = {
                TextButton(onClick = {
                    copyOverwriteTarget = null
                    viewModel.copySlotToMode(slot.id, mode, true)
                }) { Text("覆盖") }
            },
            dismissButton = {
                TextButton(onClick = { copyOverwriteTarget = null }) { Text("取消") }
            }
        )
    }
    showClearModeConfirm?.let { mode ->
        val slots = ui.slots.filter { it.mode == mode }
        val stepCount = slots.sumOf { ui.stepsBySlot[it.id].orEmpty().size }
        ClearModeConfirmDialog(
            modeLabel = modeLabel(mode, customModeName),
            slotCount = slots.size,
            stepCount = stepCount,
            onDismiss = { showClearModeConfirm = null },
            onConfirm = {
                showClearModeConfirm = null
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
                onDismiss = { showBatchDeleteConfirm = false },
                onConfirm = {
                    showBatchDeleteConfirm = false
                    viewModel.deleteSlots(activeMode, selectedSlots.map { it.id })
                    exitSelectionMode()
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
            onDismiss = { bulkCopyRequest = null },
            onConfirm = { source, target, slotIds, strategy, conflictPolicy ->
                bulkCopyRequest = null
                viewModel.copySlots(source, target, slotIds, strategy, conflictPolicy)
                if (request.exitSelectionOnConfirm) exitSelectionMode()
            }
        )
    }
}

/** 播放计划页专属批量选择底部操作栏（仅页内渲染，不进入全局 Scaffold bottomBar） */
@Composable
private fun ScheduleSelectionBottomBar(
    state: ScheduleSelectionBarState,
    modifier: Modifier = Modifier
) {
    val enabled = state.selectedCount > 0
    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = state.onCopyToOther,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text(
                    text = "复制到其他模式 (${state.selectedCount})",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = state.onDelete,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Text(
                    text = "删除 (${state.selectedCount})",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ==================== 顶部状态 ====================

@Composable
private fun StatusCard(
    ui: ScheduleUiState,
    customModeName: String,
    onTogglePause: () -> Unit,
    onToggleLongHoliday: () -> Unit
) {
    val nowSec = System.currentTimeMillis() / 1000L
    val paused = ui.control.isEffectivelyPaused(nowSec)
    val todayMode = ScheduleModeResolver.resolveModeForDay(
        ui.control, ui.configs, ScheduleModeResolver.dayOfWeekBit(LocalDate.now()), nowSec
    )
    val badge = when {
        paused && ui.control.pausedUntilEpochSec != null -> "已暂停排课（到点自动恢复）"
        paused -> "已暂停排课"
        ui.control.isLongHoliday -> "长假期接管中"
        todayMode == ScheduleMode.SCHOOL_DAY -> "自动运行 · 今日上学日"
        todayMode == ScheduleMode.REST_DAY -> "自动运行 · 今日休息日"
        todayMode == ScheduleMode.CUSTOM -> "自动运行 · 今日$customModeName"
        todayMode == ScheduleMode.LONG_HOLIDAY -> "长假期模式"
        else -> "今日无排课"
    }
    val nextText = ui.nextTriggerAt?.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        ?.let { "下一场：$it" } ?: "下一场：暂无"
    // 紧凑布局：卡片上下内边距 8dp、标题行与开关行间距 6dp（对齐 Web 顶部状态卡）
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // 第 1 行：左侧运行状态，右侧下一场时间
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = badge,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = nextText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            // 第 2 行：暂停排课 & 长假期左右并排紧凑双列
            CompositionLocalProvider(
                // 适度缩小开关：交互最小高度 48dp -> 36dp。整块子框本身就是点击热区，点击仍然友好
                LocalMinimumInteractiveComponentSize provides 36.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .clickable { onTogglePause() }
                            .padding(start = 10.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "暂停排课",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Switch(
                            checked = paused,
                            onCheckedChange = { onTogglePause() },
                            modifier = Modifier.scale(0.8f)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .clickable { onToggleLongHoliday() }
                            .padding(start = 10.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "长假期",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Switch(
                            checked = ui.control.isLongHoliday,
                            onCheckedChange = { onToggleLongHoliday() },
                            modifier = Modifier.scale(0.8f)
                        )
                    }
                }
            }
        }
    }
}

// ==================== 模式与星期 ====================

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModeTabs(
    selected: ScheduleMode,
    customModeName: String,
    longHolidayActive: Boolean,
    hasSlots: Boolean,
    onSelect: (ScheduleMode) -> Unit,
    onLongPress: (ScheduleMode) -> Unit,
    onBatchSelect: (ScheduleMode) -> Unit,
    onCopyToOther: (ScheduleMode) -> Unit,
    onImportFromOther: (ScheduleMode) -> Unit,
    onClearMode: (ScheduleMode) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ScheduleMode.entries.forEach { mode ->
            val active = mode == selected
            val showTakeoverDot = mode == ScheduleMode.LONG_HOLIDAY && longHolidayActive
            Row(
                modifier = Modifier
                    .weight(1f)
                    .background(
                        if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(10.dp)
                    )
                    .combinedClickable(
                        onClick = { onSelect(mode) },
                        onLongClick = { onLongPress(mode) }
                    )
                    .padding(horizontal = 2.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showTakeoverDot) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (active) Color(0xFFB9F6CA) else Color(0xFF2E7D32))
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                }
                Text(
                    text = modeLabel(mode, customModeName),
                    color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
        // 模式级操作扩展菜单：窄竖向三点，尽量把横向空间留给左侧模式标签
        Box {
            Box(
                modifier = Modifier
                    .size(width = 34.dp, height = 42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f))
                    .clickable { menuExpanded = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "更多模式操作",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("批量选择…") },
                    enabled = hasSlots,
                    onClick = {
                        menuExpanded = false
                        onBatchSelect(selected)
                    }
                )
                DropdownMenuItem(
                    text = { Text("复制到其他模式…") },
                    enabled = hasSlots,
                    onClick = {
                        menuExpanded = false
                        onCopyToOther(selected)
                    }
                )
                DropdownMenuItem(
                    text = { Text("从其他模式导入…") },
                    onClick = {
                        menuExpanded = false
                        onImportFromOther(selected)
                    }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "清空当前模式",
                            color = if (hasSlots) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            }
                        )
                    },
                    enabled = hasSlots,
                    onClick = {
                        menuExpanded = false
                        onClearMode(selected)
                    }
                )
            }
        }
    }
}

/** 长假期模式下的紧凑说明行（对齐 Web 模式栏提示） */
@Composable
private fun LongHolidayModeHint() {
    Text(
        text = "打开上方「长假期」开关后将接管全周排课",
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
            .padding(horizontal = 9.dp, vertical = 6.dp),
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** 星期互斥 / 未分配星期的轻量说明行 */
@Composable
private fun ModeHintLine(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth(),
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** 长假期接管中的紧凑提示（对齐 Web 模式栏提示） */
@Composable
private fun ModeTakeoverHint() {
    Text(
        text = "长假期接管中，当前全周排课由长假期优先执行",
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
            .padding(horizontal = 9.dp, vertical = 6.dp),
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun WeekdayRow(mask: Int, onToggle: (Int) -> Unit) {
    val labels = listOf("一", "二", "三", "四", "五", "六", "日")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEachIndexed { index, label ->
            val active = (mask and (1 shl index)) != 0
            Text(
                text = label,
                modifier = Modifier
                    .weight(1f)
                    .background(
                        if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        else Color.Transparent,
                        RoundedCornerShape(9.dp)
                    )
                    .clickable { onToggle(index) }
                    .padding(vertical = 8.dp),
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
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

// ==================== 时间槽与步骤 ====================

@Composable
private fun SlotIconActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    danger: Boolean = false,
    touchWidth: Dp = 44.dp,
    touchHeight: Dp = 44.dp
) {
    val bg = if (danger) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.08f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
    }
    val tint = if (danger) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .size(width = touchWidth, height = touchHeight)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(bg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun SlotCard(
    slot: ScheduleSlotEntity,
    steps: List<ScheduleStepEntity>,
    plans: List<ListeningPlanEntity>,
    slidingRoundsByPlan: Map<Long, com.xunting.domain.schedule.SlidingRoundsRuntime> = emptyMap(),
    ebbinghausLastAdvanceDateByPlan: Map<Long, String> = emptyMap(),
    roles: List<ChildRole> = emptyList(),
    multiRoleEnabled: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelected: () -> Unit = {},
    onToggleEnabled: (Boolean) -> Unit,
    onEditSlot: (ScheduleSlotEntity) -> Unit,
    onDelete: () -> Unit,
    onAddStep: () -> Unit,
    onDeleteStep: (Long) -> Unit,
    onMoveStep: (Long, Boolean) -> Unit,
    onEditPlan: (ListeningPlanEntity, ScheduleStepEntity) -> Unit,
    onCopy: (ScheduleSlotEntity) -> Unit,
    onEditStep: (ScheduleStepEntity) -> Unit,
    onPlayStep: (ScheduleStepEntity) -> Unit,
    onPrecache: () -> Unit,
    onStartNow: () -> Unit,
    onShowStepRoles: (List<ChildRole>) -> Unit = {}
) {
    if (selectionMode) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleSelected),
            colors = if (selected) {
                CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                )
            } else {
                CardDefaults.cardColors()
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Checkbox(checked = selected, onCheckedChange = null)
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = slot.startTime,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = slot.label.ifBlank { "串播" },
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = buildString {
                            append("${steps.size} 个步骤")
                            if (!slot.enabled) append(" · 已停用")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
        return
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onEditSlot(slot) }
                        .padding(end = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = slot.startTime,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = slot.label.ifBlank { "串播" },
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val volumeText = listOfNotNull(
                        slot.speakerVolOverride?.let { "外放 $it%" },
                        slot.headsetVolOverride?.let { "耳机 $it%" }
                    ).joinToString(" · ")
                    if (volumeText.isNotEmpty()) {
                        Text(
                            text = volumeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Switch(
                        checked = slot.enabled,
                        onCheckedChange = onToggleEnabled,
                        modifier = Modifier.scale(0.76f)
                    )
                    SlotIconActionChip(
                        icon = Icons.Default.CloudDownload,
                        contentDescription = "离线预缓存",
                        onClick = onPrecache
                    )
                    SlotIconActionChip(
                        icon = Icons.Default.ContentCopy,
                        contentDescription = "复制时间槽",
                        onClick = { onCopy(slot) }
                    )
                    SlotIconActionChip(
                        icon = Icons.Default.Delete,
                        contentDescription = "删除时间槽",
                        onClick = onDelete,
                        danger = true
                    )
                }
            }
            if (steps.isEmpty()) {
                Text(
                    "还没有播放步骤",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            steps.forEachIndexed { index, step ->
                val plan = plans.firstOrNull { it.id == step.planId }
                val boundRoles = if (multiRoleEnabled) {
                    val roleById = roles.associateBy { it.id }
                    ChildRolePolicy.parseRoleIds(step.roleIdsJson).mapNotNull { roleById[it] }
                } else {
                    emptyList()
                }
                // 多孩模式下未绑定任何角色的步骤：淡灰单段色条 + 「未指定角色」小标签，提示可点进去补绑
                val roleUnassigned = multiRoleEnabled && boundRoles.isEmpty()
                val barColors = when {
                    roleUnassigned -> listOf(Color(0xFFD4D8DD))
                    boundRoles.isEmpty() -> emptyList()
                    boundRoles.size <= 4 -> boundRoles.map { roleColorFromHex(it.colorHex) }
                    else -> boundRoles.take(3).map { roleColorFromHex(it.colorHex) } + Color(0xFF9AA5B1)
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (barColors.isNotEmpty()) {
                        Box(modifier = Modifier.matchParentSize()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .fillMaxHeight()
                                    .width(12.dp)
                                    .clickable {
                                        if (boundRoles.isNotEmpty()) onShowStepRoles(boundRoles) else onEditStep(step)
                                    }
                            ) {
                                Column(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .padding(start = 4.dp, top = 6.dp, bottom = 6.dp)
                                        .width(4.dp)
                                        .fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    barColors.forEach { color ->
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(color)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = if (multiRoleEnabled) 12.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(26.dp)
                                .heightIn(min = 44.dp)
                                .then(
                                    if (boundRoles.isNotEmpty()) {
                                        Modifier.clickable { onShowStepRoles(boundRoles) }
                                    } else {
                                        Modifier
                                    }
                                ),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = "${index + 1}.",
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { plan?.let { onEditPlan(it, step) } }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                Text(
                                    text = plan?.name ?: "（计划已删除）",
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = FontWeight.Medium
                                )
                                SlotIconActionChip(
                                    icon = Icons.Default.PlayArrow,
                                    contentDescription = "试播此步骤",
                                    onClick = { if (step.enabled) onPlayStep(step) },
                                    touchWidth = 40.dp,
                                    touchHeight = 44.dp
                                )
                                SlotIconActionChip(
                                    icon = Icons.Default.Tune,
                                    contentDescription = "步骤参数",
                                    onClick = { onEditStep(step) },
                                    touchWidth = 40.dp,
                                    touchHeight = 44.dp
                                )
                                SlotIconActionChip(
                                    icon = Icons.Default.ArrowUpward,
                                    contentDescription = "上移",
                                    onClick = { onMoveStep(step.id, true) },
                                    touchWidth = 40.dp,
                                    touchHeight = 44.dp
                                )
                                SlotIconActionChip(
                                    icon = Icons.Default.ArrowDownward,
                                    contentDescription = "下移",
                                    onClick = { onMoveStep(step.id, false) },
                                    touchWidth = 40.dp,
                                    touchHeight = 44.dp
                                )
                                SlotIconActionChip(
                                    icon = Icons.Default.Delete,
                                    contentDescription = "删除步骤",
                                    onClick = { onDeleteStep(step.id) },
                                    danger = true,
                                    touchWidth = 40.dp,
                                    touchHeight = 44.dp
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = plan?.let {
                                        planSummary(it, step, slidingRoundsByPlan[it.id], ebbinghausLastAdvanceDateByPlan[it.id])
                                    } ?: "",
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (roleUnassigned) {
                                    Text(
                                        text = "未指定角色",
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable { onEditStep(step) }
                                            // 不加纵向内边距：标签与摘要文字同为 labelSmall，高度一致，保证步骤卡片高度不变
                                            .padding(horizontal = 6.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onAddStep,
                    modifier = Modifier
                        .weight(1f)
                        .height(35.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Text("添加步骤", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
                FilledTonalButton(
                    onClick = onStartNow,
                    enabled = steps.isNotEmpty(),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.13f),
                        contentColor = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(35.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Text("立即播放", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

// ==================== 计划列表 ====================

@Composable
private fun PlanListCard(
    plans: List<ListeningPlanEntity>,
    slidingRoundsByPlan: Map<Long, com.xunting.domain.schedule.SlidingRoundsRuntime> = emptyMap(),
    ebbinghausLastAdvanceDateByPlan: Map<Long, String> = emptyMap(),
    onCreate: () -> Unit,
    onEdit: (ListeningPlanEntity) -> Unit,
    onDelete: (ListeningPlanEntity) -> Unit,
    onAdvance: (ListeningPlanEntity, Int) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("共享进度计划（${plans.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                TextButton(onClick = onCreate) { Text("+ 新建") }
            }
            if (plans.isEmpty()) {
                Text(
                    "还没有计划，新建一个后即可加入时间槽",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            plans.take(30).forEach { plan ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onEdit(plan) }
                    ) {
                        Text(plan.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(
                            planSummary(plan, null, slidingRoundsByPlan[plan.id], ebbinghausLastAdvanceDateByPlan[plan.id]),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (plan.playMode == PlaybackMode.SLIDING_WINDOW ||
                        plan.playMode == PlaybackMode.SEQ_RESUME
                    ) {
                        IconButton(
                            onClick = { onAdvance(plan, -1) },
                            enabled = plan.cursorIndex > 0,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                Icons.Default.ArrowBack,
                                contentDescription = "上一集",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(onClick = { onAdvance(plan, 1) }, modifier = Modifier.size(44.dp)) {
                            Icon(
                                Icons.Default.ArrowForward,
                                contentDescription = "下一集",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    IconButton(onClick = { onDelete(plan) }, modifier = Modifier.size(44.dp)) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "删除计划",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

// ==================== 弹窗 ====================

@Composable
private fun PauseDialog(
    isPaused: Boolean,
    onDismiss: () -> Unit,
    onApply: (Boolean, Long?) -> Unit
) {
    val now = System.currentTimeMillis()
    // options：选择暂停方式；time：选时刻；duration：选时长
    var mode by remember { mutableStateOf("options") }
    var hour by remember { mutableIntStateOf(21) }
    var minute by remember { mutableIntStateOf(0) }
    val hourOptions = remember { (1..23).toList() }
    val dayOptions = remember { (1..7).toList() }
    var pauseHours by remember { mutableIntStateOf(1) }
    var pauseDays by remember { mutableIntStateOf(1) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("暂停排课") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("暂停后不再自动播放，进度冻结；手动点播不受影响。", style = MaterialTheme.typography.bodySmall)
                if (isPaused) {
                    Button(onClick = { onApply(false, null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("恢复排课")
                    }
                } else {
                    when (mode) {
                        "time" -> {
                            Text(
                                "暂停到 %02d:%02d（下一个该时刻自动恢复）".format(hour, minute),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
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
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { mode = "options" },
                                    modifier = Modifier.weight(1f)
                                ) { Text("返回") }
                                Button(
                                    onClick = { onApply(true, nextOccurrenceEpoch(hour, minute)) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("确定") }
                            }
                        }
                        "hours" -> {
                            Text(
                                "暂停时长：$pauseHours 小时",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            WheelColumn(
                                items = hourOptions,
                                selected = pauseHours,
                                onSelected = { pauseHours = it },
                                labelOf = { "$it 小时" },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { mode = "options" },
                                    modifier = Modifier.weight(1f)
                                ) { Text("返回") }
                                Button(
                                    onClick = { onApply(true, now / 1000 + pauseHours * 3600L) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("确定") }
                            }
                        }
                        "days" -> {
                            Text(
                                "暂停时长：$pauseDays 天",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            WheelColumn(
                                items = dayOptions,
                                selected = pauseDays,
                                onSelected = { pauseDays = it },
                                labelOf = { "$it 天" },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { mode = "options" },
                                    modifier = Modifier.weight(1f)
                                ) { Text("返回") }
                                Button(
                                    onClick = { onApply(true, now / 1000 + pauseDays * 86400L) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("确定") }
                            }
                        }
                        else -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onApply(true, null) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) { Text("一直暂停", maxLines = 1) }
                                OutlinedButton(
                                    onClick = { mode = "time" },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) { Text("暂停到几点", maxLines = 1) }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { mode = "hours" },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) { Text("暂停几小时", maxLines = 1) }
                                OutlinedButton(
                                    onClick = { mode = "days" },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) { Text("暂停几天", maxLines = 1) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun AddSlotDialog(
    mode: ScheduleMode,
    customModeName: String = "自定义",
    initial: ScheduleSlotEntity? = null,
    speakerGlobalVol: Int = 50,
    headsetGlobalVol: Int = 45,
    headsetSafetyCap: Int = 85,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Int?, Int?) -> Unit
) {
    val initialTime = initial?.startTime?.split(":")
    var hour by remember { mutableIntStateOf(initialTime?.getOrNull(0)?.toIntOrNull() ?: 16) }
    var minute by remember { mutableIntStateOf(initialTime?.getOrNull(1)?.toIntOrNull() ?: 25) }
    var label by remember { mutableStateOf(initial?.label.orEmpty()) }
    val hasVolumeOverride = initial?.speakerVolOverride != null || initial?.headsetVolOverride != null
    var customVolume by remember { mutableStateOf(hasVolumeOverride) }
    var speakerVol by remember {
        mutableIntStateOf(initial?.speakerVolOverride ?: speakerGlobalVol.coerceIn(0, 100))
    }
    var headsetVol by remember {
        mutableIntStateOf(
            (initial?.headsetVolOverride ?: headsetGlobalVol)
                .coerceIn(0, headsetSafetyCap.coerceAtLeast(1))
        )
    }
    var volumeEdit by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        title = {
            Text(
                if (initial == null) "添加时间槽（${modeLabel(mode, customModeName)}）"
                else "修改时间槽（${modeLabel(mode, customModeName)}）"
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "触发时间 %02d:%02d".format(hour, minute),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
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
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("名称（可选，如 放学串播）") },
                    singleLine = true,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("本场音量", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StopTypeChip(
                        label = "跟随全局",
                        selected = !customVolume
                    ) { customVolume = false }
                    StopTypeChip(
                        label = "自定义",
                        selected = customVolume
                    ) { customVolume = true }
                }
                if (customVolume) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { volumeEdit = "speaker" },
                            modifier = Modifier.weight(1f)
                        ) { Text("外放 $speakerVol%") }
                        OutlinedButton(
                            onClick = { volumeEdit = "headset" },
                            modifier = Modifier.weight(1f)
                        ) { Text("耳机 $headsetVol%") }
                    }
                    Text(
                        "耳机不超过安全上限 ${headsetSafetyCap.coerceIn(0, 100)}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(
                    "%02d:%02d".format(hour, minute),
                    label,
                    if (customVolume) speakerVol.coerceIn(0, 100) else null,
                    if (customVolume) headsetVol.coerceIn(0, 100) else null
                )
            }) {
                Text(if (initial == null) "添加" else "保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )

    volumeEdit?.let { kind ->
        val isHeadset = kind == "headset"
        val max = if (isHeadset) headsetSafetyCap.coerceIn(1, 100) else 100
        var value by remember(kind) {
            mutableIntStateOf(
                (if (isHeadset) headsetVol else speakerVol).coerceIn(0, max)
            )
        }
        AlertDialog(
            onDismissRequest = { volumeEdit = null },
            title = { Text(if (isHeadset) "本场耳机音量" else "本场外放音量") },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("$value%", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    WheelColumn(
                        items = (0..max).toList(),
                        selected = value,
                        onSelected = { value = it },
                        labelOf = { "$it%" },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (isHeadset) headsetVol = value else speakerVol = value
                    volumeEdit = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { volumeEdit = null }) { Text("取消") } }
        )
    }
}

/** 单列滚动轮盘（时间选择用） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WheelColumn(
    items: List<Int>,
    selected: Int,
    onSelected: (Int) -> Unit,
    labelOf: (Int) -> String,
    modifier: Modifier = Modifier
) {
    val initial = items.indexOf(selected).coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    val fling = rememberSnapFlingBehavior(lazyListState = state)
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val itemHeight = 36.dp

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
                .background(primary.copy(alpha = 0.10f), RoundedCornerShape(9.dp))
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
                        fontSize = if (center) 16.sp else 13.sp,
                        fontWeight = if (center) FontWeight.Bold else FontWeight.Normal,
                        color = if (center) primary else muted
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudFolderPickerDialog(
    loadDirs: suspend (String) -> List<CloudFolderEntry>,
    title: String = "新建计划：从网盘选择",
    onDismiss: () -> Unit,
    onPick: (String, String) -> Unit
) {
    var path by remember { mutableStateOf("/") }
    var entries by remember { mutableStateOf<List<CloudFolderEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (path != "/") {
                        TextButton(onClick = { path = cloudParentPath(path) }) { Text("← 上一级") }
                    }
                    Text(
                        text = path,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "只同步目录与曲目信息，不下载音频；创建计划后可按需缓存。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                when {
                    loading -> Text("正在读取网盘目录…", style = MaterialTheme.typography.bodySmall)
                    error != null -> Text(
                        error!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    entries.isEmpty() -> Text(
                        "该目录下没有子目录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else -> Column(
                        modifier = Modifier
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        entries.forEach { entry ->
                            Text(
                                text = entry.name,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { path = entry.path }
                                    .padding(vertical = 10.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 13.sp
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onPick(path, dirName) },
                enabled = !loading && error == null
            ) { Text("选择此目录") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 网盘路径的上一级 */
private fun cloudParentPath(path: String): String {
    val trimmed = path.trimEnd('/')
    if (trimmed.isEmpty() || trimmed == "/") return "/"
    val index = trimmed.lastIndexOf('/')
    return if (index <= 0) "/" else trimmed.substring(0, index)
}

@Composable
private fun PlanPickerDialog(
    plans: List<ListeningPlanEntity>,
    planUsage: Map<Long, Int>,
    onDismiss: () -> Unit,
    onPick: (ListeningPlanEntity) -> Unit,
    onCreateNew: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加播放步骤") },
        text = {
            Column(
                modifier = Modifier
                    .height(360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onCreateNew, modifier = Modifier.fillMaxWidth()) {
                    Text("新建音频计划")
                }
                Text("或复用已有进度：", style = MaterialTheme.typography.labelMedium)
                if (plans.isEmpty()) {
                    Text("还没有计划，请先新建音频计划", style = MaterialTheme.typography.bodySmall)
                }
                plans.forEach { plan ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(plan) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(plan.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                planSummary(plan, null),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "被 ${planUsage[plan.id] ?: 0} 个步骤引用",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun FolderPickerDialog(
    folders: List<FolderEntity>,
    playableAlbumIds: Set<Long>,
    title: String = "新建计划：选择音频目录",
    onDismiss: () -> Unit,
    onCloud: () -> Unit,
    onPick: (FolderEntity) -> Unit
) {
    // null 表示根目录层级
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

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (currentId != null) {
                        TextButton(onClick = { currentId = byId[currentId]?.parentId }) { Text("← 上一级") }
                    }
                    Text(
                        text = if (path.isEmpty()) "全部目录" else path.joinToString(" / "),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = onCloud) { Text("从网盘选择") }
                }
                Column(
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (children.isEmpty()) {
                        Text(
                            "该目录下没有子目录",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    children.forEach { folder ->
                        val hasChildren = folders.any { it.parentId == folder.id }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = folder.name,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { currentId = folder.id }
                                    .padding(vertical = 9.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 13.sp
                            )
                            if (hasChildren) {
                                Text(
                                    "进入 ›",
                                    modifier = Modifier
                                        .clickable { currentId = folder.id }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (folder.isAlbum == 1 && folder.id in playableAlbumIds) {
                                TextButton(onClick = { onPick(folder) }) { Text("选择") }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepParamsDialog(
    step: ScheduleStepEntity,
    playMode: String?,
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
    // 用字符串保存输入，允许清空后重新输入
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
    var gapMsText by remember { mutableStateOf(initialParams.gapMs.coerceAtLeast(0L).toString()) }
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
    val gapMs = gapMsText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    val stepJson = remember { Json { encodeDefaults = false } }
    val paramsJson = remember(parsedSpeeds, gapMs) {
        if (parsedSpeeds.isEmpty() && gapMs == 0L) {
            null
        } else {
            stepJson.encodeToString(ModeParams(stepSpeeds = parsedSpeeds, gapMs = gapMs))
        }
    }

    // 当前草稿参数 -> 实时预览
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
        maxDurationMin = if (isDurationType) {
            null
        } else {
            maxDuration.toIntOrNull()?.takeIf { it > 0 }
        },
        speed = if (followFolderSpeed) null else speed.coerceIn(0.5f, 2.0f),
        modeParamsJson = paramsJson,
        roleIdsJson = if (multiRoleEnabled) {
            ChildRolePolicy.encodeRoleIds(
                roles.filter { it.id in selectedRoleIds }.map { it.id }
            )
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

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        title = { Text("步骤播放方式") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("结束条件", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StopTypeChip(
                        label = "整体轮数",
                        selected = stopType == StepStopType.BY_ROUNDS,
                        enabled = true,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_ROUNDS }
                    StopTypeChip(
                        label = "每首遍数",
                        selected = stopType == StepStopType.BY_PER_TRACK,
                        enabled = true,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_PER_TRACK }
                    StopTypeChip(
                        label = "累计首数",
                        selected = stopType == StepStopType.BY_TOTAL_PLAYS,
                        enabled = true,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_TOTAL_PLAYS }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StopTypeChip(
                        label = "到点播完",
                        selected = stopType == StepStopType.BY_DURATION,
                        enabled = true,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_DURATION }
                    StopTypeChip(
                        label = "到点即停",
                        selected = stopType == StepStopType.BY_DURATION_HARD,
                        enabled = true,
                        modifier = Modifier.weight(1f)
                    ) { stopType = StepStopType.BY_DURATION_HARD }
                    Spacer(modifier = Modifier.weight(1f))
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
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(valueLabel, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        OutlinedTextField(
                            value = valueText,
                            onValueChange = onStopValueChange,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(valueLabel, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            OutlinedTextField(
                                value = valueText,
                                onValueChange = onStopValueChange,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text("时长上限（分钟）", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            OutlinedTextField(
                                value = maxDuration,
                                onValueChange = { maxDuration = it.filter { c -> c.isDigit() }.take(3) },
                                placeholder = { Text("不限") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                Text("倍速", style = MaterialTheme.typography.labelMedium)
                if (multiRoleEnabled && roles.isNotEmpty()) {
                    Text("听众角色（可多选）", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        roles.forEach { role ->
                            val selected = role.id in selectedRoleIds
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    selectedRoleIds = if (selected) {
                                        selectedRoleIds - role.id
                                    } else {
                                        selectedRoleIds + role.id
                                    }
                                },
                                label = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        RoleColorDot(colorHex = role.colorHex, size = 8.dp)
                                        Text(role.name, maxLines = 1)
                                    }
                                }
                            )
                        }
                    }
                    Text(
                        "不选表示未指定；可同时选择多个角色（一起听时按设备实际时长只计一次，分角色各自完整计入）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StopTypeChip(
                        label = "默认 1.0x",
                        selected = followFolderSpeed,
                        modifier = Modifier.weight(1f)
                    ) { followFolderSpeed = true }
                    StopTypeChip(
                        label = "自定义",
                        selected = !followFolderSpeed,
                        modifier = Modifier.weight(1f)
                    ) { followFolderSpeed = false }
                }
                if (!followFolderSpeed) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("播放速度", style = MaterialTheme.typography.labelSmall)
                        Text(String.format(java.util.Locale.US, "%.2fx", speed), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                    }
                    WebSlider(
                        value = speed,
                        onValueChange = { raw ->
                            speed = (kotlin.math.round(raw * 20f) / 20f).coerceIn(0.5f, 2.0f)
                        },
                        valueRange = 0.5f..2.0f
                    )
                }
                TextButton(onClick = { showAdvanced = !showAdvanced }) {
                    Text(if (showAdvanced) "收起精听/跟读高级设置" else "精听/跟读高级设置")
                }
                if (showAdvanced) {
                    OutlinedTextField(
                        value = stepSpeedsText,
                        onValueChange = { stepSpeedsText = it.filter { c -> c.isDigit() || c == '.' || c == ',' || c == '，' } },
                        label = { Text("阶梯变速（逗号分隔，如 0.85,1.0）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = gapMsText,
                        onValueChange = { gapMsText = it.filter { c -> c.isDigit() }.take(5) },
                        label = { Text("跟读停顿（毫秒，0 = 不停顿）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    "结束条件互斥：整体轮数、每首遍数、累计首数按次数停止；到点播完会播完当前这首，到点即停会立即停止。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                if (preview != null) {
                    Text(
                        "播放预览 · 共 ${preview.totalCount} 首 · 约 " +
                            "${((preview.totalWallMs + 59_999) / 60_000).coerceAtLeast(1)} 分钟",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (preview.pendingCrossDay) {
                        Text(
                            "跨日待推进",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    preview.note?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        preview.items.forEachIndexed { index, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${index + 1}. ${item.title}",
                                    modifier = Modifier.weight(1f),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = formatMs(item.durationMs),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (preview.truncated) {
                            Text(
                                "… 仅显示前 ${preview.items.size} 首",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Text(
                        previewHint ?: "暂无可预览内容",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(draftStep)
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun TrackPickerDialog(
    tracks: List<PlanTrackItem>,
    initialSelected: Set<Long>,
    onDismiss: () -> Unit,
    onConfirm: (Set<Long>) -> Unit
) {
    var selected by remember { mutableStateOf(initialSelected) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("点选播放音频（${selected.size}/${tracks.size}）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { selected = tracks.map { it.id }.toSet() }) { Text("全选") }
                    TextButton(onClick = { selected = emptySet() }) { Text("清空") }
                }
                if (tracks.isEmpty()) {
                    Text(
                        "该目录暂无可播音频",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                    items(count = tracks.size) { index ->
                        val track = tracks[index]
                        val checked = track.id in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = if (checked) selected - track.id else selected + track.id
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = {
                                    selected = if (checked) selected - track.id else selected + track.id
                                }
                            )
                            Text(
                                "${index + 1}. ${track.title}",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 13.sp
                            )
                            Text(
                                formatMs(track.durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selected) }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun StopTypeChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val padding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
    if (selected) {
        Button(onClick = onClick, enabled = enabled, modifier = modifier, contentPadding = padding) {
            Text(label, fontSize = 13.sp, maxLines = 1)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier, contentPadding = padding) {
            Text(label, fontSize = 13.sp, maxLines = 1)
        }
    }
}

@Composable
private fun PlanEditorDialog(
    plan: ListeningPlanEntity,
    roundsRuntime: com.xunting.domain.schedule.SlidingRoundsRuntime? = null,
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
    // UI 合并为 4 模式：ALL / SEQ_RESUME 统一归入「顺序播放」分组（内部用 PlaybackMode.ALL 表示）
    var mode by remember(versionKey) {
        mutableStateOf(if (plan.playMode == PlaybackMode.SEQ_RESUME) PlaybackMode.ALL else plan.playMode)
    }
    var resumeEnabled by remember(versionKey) {
        mutableStateOf(plan.playMode == PlaybackMode.SEQ_RESUME)
    }
    val initialPlanParams = remember(versionKey) {
        com.xunting.domain.compiler.PlanModeParams.parse(plan.modeParamsJson)
    }
    var slidingResumeEnabled by remember(versionKey) {
        mutableStateOf(
            if (plan.playMode == PlaybackMode.SLIDING_WINDOW) {
                com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
            } else {
                true
            }
        )
    }
    var windowSize by remember(versionKey) { mutableStateOf(plan.windowSize.toString()) }
    var stepSize by remember(versionKey) { mutableStateOf(plan.stepSize.toString()) }
    var advance by remember(versionKey) { mutableStateOf(plan.windowAdvance) }
    // 界面统一从 1 开始，落库仍是 0 起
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
                ?: com.xunting.domain.compiler.PlanModeParams.DEFAULT_UI_TARGET_ROUNDS
        }
        mutableStateOf(initVal.toString())
    }
    var resumeRewindSec by remember(versionKey) {
        mutableStateOf(
            initialPlanParams.resumeRewindSec.coerceIn(
                com.xunting.domain.compiler.PlanModeParams.MIN_RESUME_REWIND_SEC,
                com.xunting.domain.compiler.PlanModeParams.MAX_RESUME_REWIND_SEC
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

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        title = { Text("计划设置") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            plan.sourceUri,
                            modifier = Modifier.weight(1f),
                            maxLines = if (pathExpanded) Int.MAX_VALUE else 1,
                            overflow = if (pathExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            onTextLayout = { layout ->
                                if (!pathExpanded) pathOverflow = layout.hasVisualOverflow
                            }
                        )
                        if (pathOverflow || pathExpanded) {
                            Text(
                                text = if (pathExpanded) "收起" else "…",
                                modifier = Modifier
                                    .clickable { pathExpanded = !pathExpanded }
                                    .padding(start = 8.dp, top = 2.dp, bottom = 2.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        }
                    }
                    TextButton(
                        onClick = onChangeSource,
                        modifier = Modifier.height(30.dp),
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                    ) {
                        Text("更换目录", style = MaterialTheme.typography.labelMedium)
                    }
                }
                sharedHint?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true)
                Text("播放内容", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StopTypeChip(
                        label = "整个目录",
                        selected = targetType == com.xunting.data.db.TargetType.FOLDER,
                        modifier = Modifier.weight(1f)
                    ) { targetType = com.xunting.data.db.TargetType.FOLDER }
                    StopTypeChip(
                        label = "区间选择",
                        selected = targetType == com.xunting.data.db.TargetType.TRACK_RANGE,
                        modifier = Modifier.weight(1f)
                    ) { targetType = com.xunting.data.db.TargetType.TRACK_RANGE }
                    StopTypeChip(
                        label = "点选音频",
                        selected = targetType == com.xunting.data.db.TargetType.SPECIFIC_TRACKS,
                        modifier = Modifier.weight(1f)
                    ) { targetType = com.xunting.data.db.TargetType.SPECIFIC_TRACKS }
                }
                when (targetType) {
                    com.xunting.data.db.TargetType.TRACK_RANGE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = rangeStart,
                                onValueChange = { rangeStart = it.filter { c -> c.isDigit() }.take(4) },
                                label = { Text("起始序号") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = rangeEnd,
                                onValueChange = { rangeEnd = it.filter { c -> c.isDigit() }.take(4) },
                                label = { Text("结束序号") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            "共 ${tracks.size} 首，序号从 1 开始、含首尾",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    com.xunting.data.db.TargetType.SPECIFIC_TRACKS -> {
                        OutlinedButton(
                            onClick = { showTrackPicker = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("点选音频（已选 ${selectedIds.size} / ${tracks.size} 首）")
                        }
                    }
                    else -> Text(
                        "整个目录：共 ${tracks.size} 首",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text("播放模式", style = MaterialTheme.typography.labelMedium)
                val isSequentialGroup = mode == PlaybackMode.ALL
                ModeChoiceRow(selected = mode, onSelect = { mode = it })
                if (isSequentialGroup) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = resumeEnabled, onCheckedChange = { resumeEnabled = it })
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "断点续播（跨时间槽共享进度）",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (mode == PlaybackMode.SLIDING_WINDOW) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = windowSize,
                            onValueChange = { windowSize = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("窗口大小") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = stepSize,
                            onValueChange = { stepSize = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("推进步进") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (windowPreview != null) {
                        Text(
                            "本次窗口：旧曲 ${windowPreview.oldCount} 首、新曲 ${windowPreview.newCount} 首，" +
                                "共 ${windowPreview.totalPlays} 首",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (stepSizeValue > windowSizeValue) {
                        Text(
                            "提示：推进步进大于窗口大小，每次推进将跳过中间部分音频",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFB26A00)
                        )
                    }
                    Text("推进方式", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            WindowAdvance.DAILY to "按日",
                            WindowAdvance.PER_TRIGGER to "按场",
                            WindowAdvance.BY_ROUNDS to "遍数",
                            WindowAdvance.MANUAL to "手动"
                        ).forEach { (value, label) ->
                            val active = advance == value
                            Text(
                                text = label,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(
                                        if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent,
                                        RoundedCornerShape(9.dp)
                                    )
                                    .clickable {
                                        advance = value
                                        if (value == WindowAdvance.BY_ROUNDS && (targetRounds.toIntOrNull() ?: 0) <= 1 &&
                                            plan.windowAdvance != WindowAdvance.BY_ROUNDS
                                        ) {
                                            targetRounds = com.xunting.domain.compiler.PlanModeParams.DEFAULT_UI_TARGET_ROUNDS.toString()
                                        }
                                    }
                                    .padding(vertical = 8.dp, horizontal = 2.dp),
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (advance == WindowAdvance.DAILY) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = advanceEveryDays,
                                onValueChange = { advanceEveryDays = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("每 N 天推一次") },
                                singleLine = true,
                                modifier = Modifier.width(120.dp)
                            )
                            Text(
                                "当前窗口已播 ${plan.windowPlayedDays}/${plan.advanceEveryNDays.coerceAtLeast(1)} 天",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (advance == WindowAdvance.BY_ROUNDS) {
                        val currentRoundsInt = (targetRounds.toIntOrNull() ?: 3).coerceIn(1, 99)
                        val doneRoundDisplay = (roundsRuntime?.currentRound ?: 0).coerceIn(0, (currentRoundsInt - 1).coerceAtLeast(0)) + 1
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = { targetRounds = (currentRoundsInt - 1).coerceAtLeast(1).toString() },
                                modifier = Modifier.size(38.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) { Text("-", maxLines = 1, softWrap = false) }
                            OutlinedTextField(
                                value = targetRounds,
                                onValueChange = { targetRounds = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("目标遍数", maxLines = 1, softWrap = false) },
                                singleLine = true,
                                modifier = Modifier.width(96.dp)
                            )
                            OutlinedButton(
                                onClick = { targetRounds = (currentRoundsInt + 1).coerceAtMost(99).toString() },
                                modifier = Modifier.size(38.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) { Text("+", maxLines = 1, softWrap = false) }
                            Text(
                                "第 $doneRoundDisplay/$currentRoundsInt 遍\n跨天不清零",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    TextButton(onClick = { showSlidingAdvanced = !showSlidingAdvanced }) {
                        Text(
                            if (showSlidingAdvanced) "收起高级重复设置"
                            else "高级重复设置（旧${oldRepeatValue}遍 / 新${newRepeatValue}遍）"
                        )
                    }
                    if (showSlidingAdvanced) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = oldTrackRepeat,
                                onValueChange = { oldTrackRepeat = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("旧曲复习遍数") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = newTrackRepeat,
                                onValueChange = { newTrackRepeat = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("新曲重点遍数") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = slidingResumeEnabled, onCheckedChange = { slidingResumeEnabled = it })
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "断点续播（跨时间槽共享进度）",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                val showRewindConfig = (isSequentialGroup && resumeEnabled) ||
                    (mode == PlaybackMode.SLIDING_WINDOW && slidingResumeEnabled)
                if (showRewindConfig) {
                    val rewindSecInt = (resumeRewindSec.toIntOrNull() ?: 3).coerceIn(3, 600)
                    Text("续播衔接回退", style = MaterialTheme.typography.labelMedium)
                    val presetRows = listOf(
                        listOf(3 to "3秒", 30 to "30秒", 60 to "1分"),
                        listOf(180 to "3分", 300 to "5分", 600 to "10分")
                    )
                    presetRows.forEach { rowPresets ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowPresets.forEach { (sec, label) ->
                                val selected = rewindSecInt == sec
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                        )
                                        .clickable { resumeRewindSec = sec.toString() }
                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = resumeRewindSec,
                        onValueChange = { resumeRewindSec = it.filter { c -> c.isDigit() }.take(3) },
                        label = { Text("自定义回退秒数（3~600）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if ((isSequentialGroup && resumeEnabled) || mode == PlaybackMode.SLIDING_WINDOW) {
                    OutlinedTextField(
                        value = cursor,
                        onValueChange = { cursor = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("起始集数（从 1 开始）") },
                        singleLine = true
                    )
                }
                if (mode == PlaybackMode.EBBINGHAUS) {
                    OutlinedTextField(
                        value = dayIndex,
                        onValueChange = { dayIndex = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("学习日（从 1 开始）") },
                        singleLine = true
                    )
                    TextButton(onClick = { showEbbinghausAdvanced = !showEbbinghausAdvanced }) {
                        Text(
                            if (showEbbinghausAdvanced) "收起记忆曲线高级参数"
                            else "记忆曲线高级参数（新学${ebbinghausDailyNew.ifBlank { "1" }}集 / 复习${ebbinghausReviewRepeat.ifBlank { "1" }}遍）"
                        )
                    }
                    if (showEbbinghausAdvanced) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = ebbinghausDailyNew,
                                onValueChange = { ebbinghausDailyNew = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("每次新学集数") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = ebbinghausReviewRepeat,
                                onValueChange = { ebbinghausReviewRepeat = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("旧曲复习遍数") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = ebbinghausIntervals,
                            onValueChange = { ebbinghausIntervals = it },
                            label = { Text("复习间隔天数（逗号分隔）") },
                            placeholder = { Text("如 1,2,4,7,15") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = ebbinghausNewRepeat,
                            onValueChange = { ebbinghausNewRepeat = it.filter { c -> c.isDigit() }.take(2) },
                            label = { Text("新曲学习遍数") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    TextButton(onClick = onResetEbbinghaus) {
                        Text("重置学习进度", color = MaterialTheme.colorScheme.error)
                    }
                }
                Text(
                    "当前进度：${planProgressText(plan, roundsRuntime)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val effectivePlayMode = if (mode == PlaybackMode.ALL) {
                    if (resumeEnabled) PlaybackMode.SEQ_RESUME else PlaybackMode.ALL
                } else {
                    mode
                }
                val mergedParams = com.xunting.domain.compiler.PlanModeParams.normalize(
                    initialPlanParams.copy(
                        targetRounds = if (mode == PlaybackMode.SLIDING_WINDOW && advance == WindowAdvance.BY_ROUNDS) {
                            (targetRounds.toIntOrNull() ?: com.xunting.domain.compiler.PlanModeParams.DEFAULT_UI_TARGET_ROUNDS)
                                .coerceIn(1, 99)
                        } else {
                            initialPlanParams.targetRounds
                        },
                        resumeRewindSec = (resumeRewindSec.toIntOrNull() ?: initialPlanParams.resumeRewindSec)
                            .coerceIn(
                                com.xunting.domain.compiler.PlanModeParams.MIN_RESUME_REWIND_SEC,
                                com.xunting.domain.compiler.PlanModeParams.MAX_RESUME_REWIND_SEC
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
                            com.xunting.domain.compiler.PlanModeParams.parseIntervals(ebbinghausIntervals)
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
                        rangeStart = if (targetType == com.xunting.data.db.TargetType.TRACK_RANGE) {
                            rangeStart.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        } else null,
                        rangeEnd = if (targetType == com.xunting.data.db.TargetType.TRACK_RANGE) {
                            rangeEnd.toIntOrNull()?.coerceAtLeast(1)
                        } else null,
                        trackIdsJson = if (targetType == com.xunting.data.db.TargetType.SPECIFIC_TRACKS) {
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
                        modeParamsJson = com.xunting.domain.compiler.PlanModeParams.encode(mergedParams)
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
    if (showTrackPicker) {
        TrackPickerDialog(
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
        PlaybackMode.ALL to "顺序播放",
        PlaybackMode.SLIDING_WINDOW to "滑动窗口",
        PlaybackMode.SHUFFLE to "随机抽取",
        PlaybackMode.EBBINGHAUS to "艾宾浩斯"
    )
    val effectiveSelected = if (selected == PlaybackMode.SEQ_RESUME) PlaybackMode.ALL else selected
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (value, label) ->
            val active = effectiveSelected == value
            Text(
                text = label,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(
                        if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent,
                        RoundedCornerShape(9.dp)
                    )
                    .clickable { onSelect(value) }
                    .padding(vertical = 8.dp, horizontal = 2.dp),
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

// ==================== 工具 ====================

private fun modeLabel(mode: ScheduleMode, customModeName: String = "自定义"): String =
    ScheduleModeResolver.displayName(mode, customModeName)

private fun planSummary(
    plan: ListeningPlanEntity,
    step: ScheduleStepEntity?,
    roundsRuntime: com.xunting.domain.schedule.SlidingRoundsRuntime? = null,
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
        com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
    val runtimeMatchesWindow = roundsRuntime != null &&
        (roundsRuntime.windowCursorIndex == null || roundsRuntime.windowCursorIndex == plan.cursorIndex)
    val inWindowIdx = if (slidingResumeEnabled && runtimeMatchesWindow) roundsRuntime?.trackIndexInWindow ?: 0 else 0
    val progress = when (plan.playMode) {
        PlaybackMode.SEQ_RESUME -> "第 ${plan.cursorIndex + 1} 集"
        PlaybackMode.SLIDING_WINDOW -> {
            if (plan.windowAdvance == WindowAdvance.BY_ROUNDS) {
                val target = com.xunting.domain.compiler.PlanModeParams.targetRounds(plan.modeParamsJson)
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
            val pending = com.xunting.domain.schedule.CrossDayPreview.pendingForPlan(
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
    roundsRuntime: com.xunting.domain.schedule.SlidingRoundsRuntime? = null
): String = when (plan.playMode) {
    PlaybackMode.SEQ_RESUME -> "第 ${plan.cursorIndex + 1} 集 ${formatMs(plan.positionMs)}"
    PlaybackMode.SLIDING_WINDOW -> {
        val slidingResumeEnabled = com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
        val runtimeMatchesWindow = roundsRuntime != null &&
            (roundsRuntime.windowCursorIndex == null || roundsRuntime.windowCursorIndex == plan.cursorIndex)
        val inWindowIdx = if (slidingResumeEnabled && runtimeMatchesWindow) roundsRuntime?.trackIndexInWindow ?: 0 else 0
        val winText = if (slidingResumeEnabled && inWindowIdx > 0) " · 窗内第 ${inWindowIdx + 1} 首" else ""
        val posText = if (slidingResumeEnabled && plan.positionMs > 0L) " · ${formatMs(plan.positionMs)}" else ""
        if (plan.windowAdvance == WindowAdvance.BY_ROUNDS) {
            val target = com.xunting.domain.compiler.PlanModeParams.targetRounds(plan.modeParamsJson)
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

/** 从时间槽新建计划时命中同目录已有计划的三选一弹窗候选信息 */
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
