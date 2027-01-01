// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (c) 2026 buycs (拾级伴听 / 拾级远控) — https://github.com/buycs/listen
/**
 * 拾级远控 4 大标签页 PWA 控制台主状态机（Alpine.js）
 */
const SCHEDULE_SCHEMA_VERSION_V2 = 2;

const SCHEDULE_WRITE_ACTIONS = Object.freeze(new Set([
  'SET_HOLIDAY_MODE',
  'SET_LONG_HOLIDAY',
  'SET_WEEKDAYS',
  'SET_CUSTOM_MODE_NAME',
  'UPSERT_SLOT',
  'SET_SLOT_ENABLED',
  'DELETE_SLOT',
  'UPSERT_STEP',
  'DELETE_STEP',
  'MOVE_STEP',
  'COPY_SLOT',
  'COPY_MODE',
  'COPY_SCHEDULE_SLOTS',
  'BATCH_DELETE_SLOTS',
  'CLEAR_MODE',
  'CLEAR_SCHEDULE_TABLE',
  'APPLY_SCHEDULE_TEMPLATE'
]));

const WEEKDAY_SHORT_NAMES = Object.freeze(['一', '二', '三', '四', '五', '六', '日']);
const ALL_WEEKDAYS = Object.freeze([1, 2, 3, 4, 5, 6, 7]);
const WORK_WEEKDAYS = Object.freeze([1, 2, 3, 4, 5]);
const WEEKEND_DAYS = Object.freeze([6, 7]);

/** 与 Android ScheduleSlotTemplatePolicy.REGULAR_PRESETS 1:1 对齐 */
const SCHEDULE_REGULAR_TEMPLATES = Object.freeze([
  Object.freeze({
    id: 'morning_ear',
    name: '早起磨耳朵',
    startTime: '07:15',
    endTime: '07:45',
    subtitle: '早餐洗漱半小时，轻快开启一天',
    daysOfWeek: WORK_WEEKDAYS
  }),
  Object.freeze({
    id: 'weekend_morning',
    name: '周末上午熏听',
    startTime: '09:00',
    endTime: '09:40',
    subtitle: '周末睡到自然醒，轻松磨耳朵',
    daysOfWeek: WEEKEND_DAYS
  }),
  Object.freeze({
    id: 'after_school',
    name: '放学熏听',
    startTime: '17:30',
    endTime: '18:10',
    subtitle: '回家玩耍背景听，自然磨耳朵',
    daysOfWeek: WORK_WEEKDAYS
  }),
  Object.freeze({
    id: 'bedtime_story',
    name: '睡前故事',
    startTime: '20:30',
    endTime: '21:00',
    subtitle: '柔和收尾，伴读入睡',
    daysOfWeek: ALL_WEEKDAYS
  })
]);

/** 与 Android ScheduleSlotTemplatePolicy.HOLIDAY_PRESETS 1:1 对齐 */
const SCHEDULE_HOLIDAY_TEMPLATES = Object.freeze([
  Object.freeze({
    id: 'holiday_morning',
    name: '早起磨耳朵',
    startTime: '08:30',
    endTime: '09:10',
    subtitle: '假期轻松起床，开启一天熏听',
    daysOfWeek: ALL_WEEKDAYS
  }),
  Object.freeze({
    id: 'holiday_afternoon',
    name: '午后泛听',
    startTime: '15:00',
    endTime: '15:40',
    subtitle: '午休后玩耍背景听，轻松浸泡',
    daysOfWeek: ALL_WEEKDAYS
  }),
  Object.freeze({
    id: 'holiday_bedtime',
    name: '睡前故事',
    startTime: '20:30',
    endTime: '21:00',
    subtitle: '柔和收尾，伴读入睡',
    daysOfWeek: ALL_WEEKDAYS
  })
]);

function xuntingApp() {
  // 同步只读预判跨页切换目标（不改写 URL 或 sessionStorage，留给 init().restoreModeSwitchHandshake() 清理与挂兜底计时器）
  const initialModeSwitchTarget = (() => {
    const norm = (raw) => {
      const s = String(raw == null ? '' : raw).trim().toLowerCase();
      if (s === 'local' || s === 'lan' || s === 'home') return 'local';
      if (s === 'remote' || s === 'mqtt' || s === 'away') return 'remote';
      return '';
    };
    try {
      if (typeof window !== 'undefined' && window.location && window.location.search) {
        const params = new URLSearchParams(window.location.search);
        const fromUrl = norm(params.get('target'));
        if (fromUrl) return fromUrl;
      }
    } catch (_) {}
    try {
      const raw = sessionStorage.getItem('xunting_mode_switch');
      if (raw) {
        const data = JSON.parse(raw);
        const ts = Number(data && data.ts) || 0;
        const age = Date.now() - ts;
        if (ts > 0 && age >= 0 && age <= 15000) {
          return norm(data.targetMode || data.target);
        }
      }
    } catch (_) {}
    return '';
  })();

  return {
    // Web 壳版本号（与 sw.js 缓存名、index.html 资源查询串保持一致）
    webShellVersion: 'v245',
    theme: (() => {
      try {
        const saved = localStorage.getItem('xunting_theme_v1');
        return (saved === 'dark' || saved === 'light') ? saved : 'light';
      } catch (_) {
        return 'light';
      }
    })(),
    tab: (() => {
      try {
        const saved = sessionStorage.getItem('xunting_active_tab');
        return ['player', 'schedules', 'library', 'stats'].includes(saved) ? saved : 'player';
      } catch (_) {
        return 'player';
      }
    })(), // player | schedules | library | stats（刷新保留，绝不占用 location.hash）
    connPhase: 'connecting',
    connText: '检测通道中...',
    activeNodeLabel: '',
    activeNodeId: '', // 公网当前节点 ID（emqx-cn / emqx-global / private），局域网直连为空；顶栏节点短标签只依赖它
    transportMode: initialModeSwitchTarget === 'local' ? 'LOCAL' : 'MQTT', // LOCAL | MQTT
    deviceOnline: false,
    transport: null,
    _initialized: false,
    // 远控响应提速与防回弹状态（bootId + 单调 rev、SWR 缓存、乐观保护窗、写后 2s 兜底）
    _statusVer: { bootId: '', rev: 0, tsMs: 0 },
    _scheduleVer: { bootId: '', rev: 0, tsMs: 0 },
    _lastScheduleAtMs: 0,
    _lastQueueHash: '',
    _queueSyncInFlight: false,
    _lastQueueSyncAtMs: 0,
    _optimisticGuards: {},
    _scheduleFallbackTimer: null,
    _scheduleFallbackBaseRev: 0,
    _lastDownloadsFetchAtMs: 0,
    _localDirCache: {},
    _cloudDirCache: {},
    _svgCache: {},
    statsByRole: {},
    dayLogsCache: {},
    _dayLogsSeq: 0,
    // 首屏缓存秒渲染 / 模式切换过渡遮罩 / 启动兜底状态
    appBooting: true,
    cacheHydrated: false,
    switchingHandshake: !!initialModeSwitchTarget,
    modeSwitchingMask: !!initialModeSwitchTarget,
    modeSwitchingLeaving: false,
    modeSwitchingText: initialModeSwitchTarget
      ? (initialModeSwitchTarget === 'local' ? '正在切换至居家模式 · 连接局域网…' : '正在切换至外出模式 · 连接远程节点…')
      : '',
    modeSwitchTarget: initialModeSwitchTarget, // remote | local（跨页切换目标模式，绝不按切换前 currentMode 反向推断）
    // 炉边 Hearth 纯 UI 弹层/折叠态（不动任何协议与同步逻辑）
    drawerOpen: false,
    healthOpen: false,
    titleExpanded: false,
    soundSheetOpen: false,
    planSeg: 'sched', // sched | lib
    schedVolSheetOpen: false,
    addSlotSheetOpen: false,
    schedSlotMenuSlot: null,
    libOpenKey: '',
    libWriteSheetOpen: false,
    libFolderMenuTarget: null,
    wheelHint: '',
    // 全局通用居中确认框状态（替代全部原生 window.confirm）
    confirmDialog: {
      open: false,
      title: '',
      message: '',
      details: [],
      note: '',
      confirmText: '确认',
      cancelText: '取消',
      danger: true,
      onConfirm: null
    },

    // 实时快照
    status: {
      playing: false,
      track: null,
      speed: 1.0,
      abLoop: { active: false, aMs: 0, bMs: 0 },
      volume: { current: 50, outputType: 'SPEAKER', deviceName: '手机外放', loudnessNorm: true },
      globalPausedUntil: 0,
      tempPauseUntilMs: null,
      tempPauseMinutes: null,
      activeScheduleName: null,
      queueIndex: 0,
      queueTotal: 0,
      softStopPendingFinish: false,
      lastAlert: null,
      nextTrigger: null,
      download: { active: false, fileName: '', percent: 0, pendingCount: 0, failedCount: 0 },
      health: { batteryPct: 0, charging: false, batteryTempC: 0, freeStorageGb: 0, totalStorageGb: 0, openListAlive: false, localWebEnabled: false, localWebUrl: '', lanUrl: '', publicIp: '', remoteUrl: '', expiredCloudProviders: [] },
      deviceEnv: '',
      deviceNetworkLabel: '',
      currentWifiSsid: '',
      currentSubnet: '',
      isHomeNetworkConfigured: false,
      audioOutputType: '',
      audioOutputLabel: '',
      audioOutputDeviceName: '',
      settings: { headsetMaxVol: 45, softStopMaxOvertimeMin: 10, loudnessNorm: true, btSpeakerKeepAlive: false, rootDirPath: '/sdcard/Xunting', cacheLimitMb: 5120, cacheUsedMb: 0, dailyTargetMinutes: 60 },
      roles: [],
      todayRoleMinutes: {},
      // 今日总计（每条记录只计一次）与未分配秒数：多孩首页「今日总计」行使用
      todayTotalSeconds: 0,
      todayUnassignedSeconds: 0,
      // 排课 v2 协议版本与假期模式状态
      scheduleSchemaVersion: 0,
      isHolidayMode: false,
      activeScheduleTable: 'REGULAR'
    },
    speedMarks: [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0],

    // 课表与专辑快照
    profiles: [],
    schedules: [],
    albums: [],
    // 本次编辑临时加入的云端目录（「选网盘」选中的、或已有步骤引用的纯云端目录）
    extraAlbums: [],
    // 全部目录（含中间层级），供计划编辑器的目录选择器逐级浏览
    folders: [],
    // 排课（v2 双课表：REGULAR 常规 / HOLIDAY 假期 + daysOfWeek）
    scheduleState: {
      control: { isPaused: false, isHolidayMode: false, isLongHoliday: false, activeScheduleTable: 'REGULAR' },
      weekdays: {},
      slots: [],
      plans: [],
      activeModeToday: 'REGULAR',
      nextAlarmAt: null,
      isHolidayMode: false,
      activeScheduleTable: 'REGULAR',
      scheduleSchemaVersion: 0
    },
    customModeName: '自定义',
    deviceScheduleSchemaVersion: 0,
    _receivedLiveSnapshot: false,
    schedMode: 'REGULAR', // 当前查看/编辑的课表 Tab（REGULAR | HOLIDAY）
    schedModeInitialized: false,
    schedDayFilter: null, // null 表示「全部」，1..7 表示 ISO 星期
    schedDayFilterInitialized: false,
    newSlotTime: '16:25',
    newSlotLabel: '',
    newSlotDays: [],
    newSlotError: '',
    newSlotSpeakerVol: '',
    newSlotHeadsetVol: '',
    newSlotTemplateHint: '',
    slotEditError: '',
    stepPlanPick: {},
    stepEditOpen: false,
    stepAdvancedOpen: false,
    stepEditDraft: { id: 0, slotId: 0, planId: 0, stopType: 'BY_DURATION', rounds: '1', perTrack: '1', totalPlays: '10', softMinutes: '20', hardMinutes: '20', maxDuration: '', followFolderSpeed: true, speed: 1, enabled: true, stepSpeedsText: '', gapMsText: '', roleIds: [], roleIdsTouched: false },
    stopTypeOptions: [
      { v: 'BY_ROUNDS', l: '整体轮数' },
      { v: 'BY_PER_TRACK', l: '每首遍数' },
      { v: 'BY_TOTAL_PLAYS', l: '累计首数' },
      { v: 'BY_DURATION', l: '到点播完' },
      { v: 'BY_DURATION_HARD', l: '到点即停' }
    ],
    stepPreview: null,
    stepPreviewLoading: false,
    stepPreviewTimer: null,
    planTrackPickerOpen: false,
    planTrackPickerPlanId: 0,
    planTracks: [],
    planTrackSelected: new Set(),
    planTrackLoading: false,
    planFolders: [],
    planFolderPickerOpen: false,
    duplicatePlanPromptOpen: false,
    duplicatePlanPrompt: null,
    planFolderParentId: null,
    planSourceChangePlanId: 0,
    planSourceChangeStepId: 0,
    addStepForSlotId: 0,
    // 排课批量选择 / 清空课表 / 批量删除 / 极简复制与按需冲突确认
    selectionMode: '', // 非空为锁定中的课表名（REGULAR | HOLIDAY）
    selectedSlotIds: [],
    clearModeOpen: false,
    clearModeTargetMode: '',
    batchDeleteOpen: false,
    bulkCopyOpen: false,
    bulkCopyTitle: '',
    bulkCopySource: '',
    bulkCopyTarget: '',
    bulkCopySlotIds: [],
    bulkCopyStrategy: 'MERGE', // MERGE | OVERWRITE_TARGET
    bulkCopyConflictPolicy: 'SKIP', // SKIP | REPLACE
    directCopyConflictOpen: false,
    directCopyPrecheck: null,
    directCopyExitSelection: false,
    modeMenuOpen: false,
    planCloudMode: false,
    planCloudPath: '/',
    planCloudEntries: [],
    planCloudLoading: false,
    planCloudError: '',
    focusPlanId: null,
    hourOptions: Array.from({ length: 24 }, (_, i) => i),
    minuteOptions: Array.from({ length: 12 }, (_, i) => i * 5),
    // 计划编辑器目录选择器状态
    localPicker: { open: false, step: null, currentId: null },

    // 资源库浏览状态
    libSource: 'local', // local | cloud
    currentParentId: null,
    currentParentFolder: null,
    localBreadcrumbs: [],
    localAutoScanned: false,
    localLoading: false,
    localSyncing: false,
    dirFolders: [],
    dirTracks: [],
    cloudSource: null,
    cloudPath: '/',
    cloudEntries: [],
    cloudLoading: false,
    cloudSyncing: false,
    cloudError: '',
    cloudLoadedOnce: false,
    cloudLargeConfirm: { open: false, entry: null },
    cacheScanPath: '',
    cacheScanToken: 0,
    cacheConfirm: { open: false, entry: null, preview: null },
    cacheTaskPanelOpen: false,
    cancelAllConfirmOpen: false,
    downloadTaskSummary: {
      tasks: [], activeCount: 0, queuedCount: 0, failedCount: 0, completedCount: 0, cancelledCount: 0
    },
    _downloadPollTimer: null,
    _taskTerminalSig: undefined,

    // 计划编辑器弹窗状态
    editorPreview: { units: [], totalUnits: 0, totalMinutes: 0 },
    windowPreviewsBySchedule: {},

    // 上下滑动轮盘选择器状态（单列）
    wheelOpen: false,
    wheelTitle: '',
    wheelOptions: [],
    wheelSelectedIdx: 0,
    wheelOnConfirm: null,

    // 双列时间滚轮状态（时 : 分）
    timeWheelOpen: false,
    timeWheelHour: 7,
    timeWheelMinute: 30,
    timeWheelOnConfirm: null,
    slotEditOpen: false,
    slotEditDraft: { id: 0, mode: 'REGULAR', startTime: '', daysOfWeek: [], label: '', enabled: true, speakerVol: '', headsetVol: '' },
    timeWheelTargetTrigger: null,

    // 计划编辑器内直选网盘目录弹窗状态
    cloudPickerOpen: false,
    cloudPickerTargetStep: null,
    cloudPickerPath: '/',
    cloudPickerEntries: [],
    cloudPickerLoading: false,
    cloudPickerSyncing: false,
    cloudPickerError: '',

    // 下载任务（仅资源库顶部进度条使用；不再提供缓存清理页）
    downloadTasks: [],

    // 账本与配对配置
    stats: {
      todayMinutes: 0, weekMinutes: 0, totalMinutes: 0,
      todayBySubject: [], weekBySubject: [], topTracks: [],
      daily: [], monthly: [],
      todayStats: null, todayAlbums: [], todayRecords: [], scheduleHealth: null,
      weekStats: null, monthStats: null, allStats: null, albums: []
    },
    statsPeriod: 'today',
    statsRoleFilter: 'ALL',
    statsRankMode: 'album',
    statsDailyGoalMin: 60, // 全局每日目标别名（始终只存全局值，角色筛选目标由 activeStatsDailyTarget() 计算）
    globalDailyTargetMinutes: 60,
    statsDailyGoalDraft: 60,
    statsGoalEditOpen: false,
    statsGoalEditValue: 60,
    statsGoalEditScope: 'global', // global | role
    statsGoalEditRoleId: '',
    statsSelectedDate: null,
    statsSelectedMonth: null,
    statsTodayExpanded: false,
    dayLogsLoading: false,
    dayLogsError: '',
    dayLogsRecords: [],
    // 多孩角色管理与账本记录改标状态（炉边 Hearth 6 色系）
    rolePresetColors: ['#B45F3E', '#3C779F', '#9A7A18', '#86619A', '#5D7F3B', '#C1544E'],
    roleManageOpen: false,
    roleFormOpen: false,
    roleFormError: '',
    roleForm: { id: '', name: '', colorHex: '#B45F3E', dailyTargetMinutes: 60 },
    roleDeleteConfirmId: '',
    roleTagPickerOpen: false,
    roleTagTarget: null,
    roleTagDraft: [],
    deletePlayLogOpen: false,
    deletePlayLogTarget: null,
    deletePlayLogDate: null,
    pairForm: { v: 2, m: 'pool', d: '', k: '', lan: '', pub: '', wss: '', u: '', p: '', pin: '', rev: '' },
    pairPasteText: '',
    qrScanning: false,
    qrDecoding: false,
    qrStream: null,
    qrRafId: null,
    pointerFine: false,
    hasVideoInput: true,
    qrCameraUnavailable: false,
    pairingOpen: false,
    pairingFormExpanded: false,
    checkingPairing: false,
    pairingCheckError: '',
    localAuthenticated: false,
    localAuthError: '',

    // 交互状态：指令 loading / 计划草稿 / 菜单 / 安全删除
    pending: {},
    lastCmdError: null,
    speedDraft: null,
    volumeDraft: null,
    pauseSheetOpen: false,
    actionMenuOpen: false,
    actionMenuTitle: '',
    actionMenuItems: [],
    planEditOpen: false,
    planEditPlanId: 0,
    planEditStepId: 0,
    planEditDraft: null,
    planSlidingAdvOpen: false,
    planEbAdvOpen: false,
    planDetailDialog: null,
    planLibMenuTarget: null,
    planTargetBeforePicker: 'FOLDER',
    localDeleteOpen: false,
    localDeleteIsFolder: false,
    localDeleteTarget: null,
    localDeletePath: '',
    localDeleteTargetName: '',
    localDeleteLines: [],
    localDeleteAffected: [],
    localDeleteAffectedCount: 0,
    localWriteUnavailableTip: '新建与上传仅支持居家 Wi-Fi，外出可先存网盘再缓存到本地',
    localMkdirOpen: false,
    localMkdirName: '',
    localMkdirError: '',
    localMkdirBusy: false,
    localMkdirTargetLabel: '',
    localUploadOpen: false,
    localUploadDir: '',
    localUploadTargetLabel: '',
    localUploadConflictPolicy: 'skip',
    localUploadSelected: [],
    localUploadFilteredCount: 0,
    localUploadRunning: false,
    localUploadCancelled: false,
    localUploadFinished: false,
    localUploadCurrentName: '',
    localUploadCurrentProgress: 0,
    localUploadCurrentSize: 0,
    localUploadCompletedBytes: 0,
    localUploadTotalBytes: 0,
    localUploadTotalCount: 0,
    localUploadProcessedCount: 0,
    localUploadSuccessCount: 0,
    localUploadSkippedCount: 0,
    localUploadFailedCount: 0,
    localUploadErrors: [],
    _localUploadXhr: null,

    // 轻提示与双向切换 / 断外网 4 秒超时监视状态
    toastText: '',
    toastTimer: null,
    savedLanUrl: '',
    savedRemoteUrl: '',
    localMqttMode: '',
    localPairingRevision: '',
    remoteTimeoutBanner: false,
    _remoteTimeoutTimer: null,
    lanSwitchChecking: false,
    lanSwitchConfirm: { open: false, kind: '', targetUrl: '' },
    remotePinPrompt: { open: false, pin: '', error: '', busy: false, remoteBase: '', purpose: 'remote' },
    // 分享连接到其他设备弹层状态
    shareOpen: false,
    shareBundle: null,
    shareQrSvg: '',
    shareBusy: false,
    // 浏览器网络状态、<=6s 首次状态探测窗与上次同步时间
    browserOnline: (typeof navigator === 'undefined' ? true : navigator.onLine !== false),
    initialProbePending: false,
    _initialProbeTimer: null,
    recheckingOffline: false,
    lastSyncAtMs: 0,
    _statsCacheTimer: null,
    _onBrowserOnline: null,
    _onBrowserOffline: null,
    _onHashChange: null,

    registerServiceWorker() {
      if (typeof window === 'undefined' || !('serviceWorker' in navigator)) return;
      const proto = window.location && window.location.protocol;
      const host = window.location && window.location.hostname;
      const eligible = proto === 'https:' || host === 'localhost' || host === '127.0.0.1';
      if (!eligible) return;
      navigator.serviceWorker.register('./sw.js').catch(() => {});
    },

    detectVideoInput() {
      try {
        if (!(navigator.mediaDevices && typeof navigator.mediaDevices.enumerateDevices === 'function')) {
          this.hasVideoInput = false;
          return;
        }
        navigator.mediaDevices.enumerateDevices()
          .then((devices) => {
            this.hasVideoInput = (devices || []).some((d) => d && d.kind === 'videoinput');
          })
          .catch(() => {});
      } catch (_) {}
    },

    showPcPairHint() {
      return !!(this.pointerFine || !this.hasVideoInput || this.qrCameraUnavailable);
    },

    pairPasteEmphasis() {
      return !!(this.showPcPairHint() || this.liveQrScanBlockReason());
    },

    hasOpenModal() {
      return !!(
        this.duplicatePlanPromptOpen ||
        this.planDetailDialog ||
        this.planLibMenuTarget ||
        this.planFolderPickerOpen || this.planTrackPickerOpen ||
        (this.planEditOpen && this.planEditDraft) || this.stepEditOpen ||
        this.directCopyConflictOpen || this.clearModeOpen || this.batchDeleteOpen || this.bulkCopyOpen ||
        this.playlistOpen || this.sleepTimerOpen || this.slotEditOpen ||
        this.timeWheelOpen || this.wheelOpen || this.pauseSheetOpen ||
        this.actionMenuOpen || this.localDeleteOpen ||
        this.localMkdirOpen || this.localUploadOpen ||
        this.cacheTaskPanelOpen || !!(this.cloudLargeConfirm && this.cloudLargeConfirm.open) ||
        !!(this.cacheConfirm && this.cacheConfirm.open) ||
        this.deletePlayLogOpen || this.statsGoalEditOpen || this.roleTagPickerOpen ||
        this.roleManageOpen || this.pairingOpen || this.shareOpen || !!(this.lanSwitchConfirm && this.lanSwitchConfirm.open) ||
        !!(this.remotePinPrompt && this.remotePinPrompt.open) ||
        this.soundSheetOpen || this.schedVolSheetOpen || this.addSlotSheetOpen ||
        !!this.schedSlotMenuSlot || this.libWriteSheetOpen || !!this.libFolderMenuTarget
      );
    },

    syncModalScrollLock() {
      try {
        if (typeof document === 'undefined' || !document.body) return;
        document.body.classList.toggle('modal-open', this.hasOpenModal());
      } catch (_) {}
    },

    closeTopmostModal() {
      const layers = [
        { open: !!(this.remotePinPrompt && this.remotePinPrompt.open), close: () => this.cancelRemotePinPrompt() },
        { open: !!(this.cacheConfirm && this.cacheConfirm.open), close: () => this.cancelCacheCloudConfirm() },
        { open: !!(this.cloudLargeConfirm && this.cloudLargeConfirm.open), close: () => this.cancelLargeCloudConfirm() },
        { open: this.cacheTaskPanelOpen, close: () => this.closeCacheTaskPanel() },
        { open: !!(this.lanSwitchConfirm && this.lanSwitchConfirm.open), close: () => this.cancelLanSwitchConfirm() },
        { open: this.roleManageOpen, close: () => this.closeRoleManage() },
        { open: this.actionMenuOpen, close: () => { this.actionMenuOpen = false; } },
        { open: this.shareOpen, close: () => this.closeSharePairing() },
        { open: this.pairingOpen, close: () => this.closePairing() },
        { open: this.timeWheelOpen, close: () => { this.timeWheelOpen = false; } },
        { open: this.wheelOpen, close: () => { this.wheelOpen = false; } },
        { open: this.duplicatePlanPromptOpen, close: () => this.closeDuplicatePlanPrompt() },
        { open: !!this.planDetailDialog, close: () => this.closePlanDetailDialog() },
        { open: !!this.planLibMenuTarget, close: () => this.closePlanLibMenu() },
        { open: this.statsGoalEditOpen, close: () => this.closeStatsGoalEditor() },
        { open: this.sleepTimerOpen, close: () => { this.sleepTimerOpen = false; } },
        { open: this.soundSheetOpen, close: () => { this.soundSheetOpen = false; } },
        { open: this.schedVolSheetOpen, close: () => { this.schedVolSheetOpen = false; } },
        { open: this.addSlotSheetOpen, close: () => { this.addSlotSheetOpen = false; } },
        { open: !!this.schedSlotMenuSlot, close: () => { this.schedSlotMenuSlot = null; } },
        { open: this.libWriteSheetOpen, close: () => { this.libWriteSheetOpen = false; } },
        { open: !!this.libFolderMenuTarget, close: () => { this.libFolderMenuTarget = null; } },
        { open: this.playlistOpen, close: () => { this.playlistOpen = false; } },
        { open: this.roleTagPickerOpen, close: () => this.closeRecordRolePicker() },
        { open: this.deletePlayLogOpen, close: () => this.cancelDeletePlayLog() },
        { open: this.localDeleteOpen, close: () => this.cancelLocalDelete() },
        { open: this.localMkdirOpen, close: () => this.closeLocalMkdirDialog() },
        { open: this.localUploadOpen && !this.localUploadRunning, close: () => this.closeLocalUploadDialog() },
        { open: this.pauseSheetOpen, close: () => { this.pauseSheetOpen = false; } },
        { open: this.directCopyConflictOpen, close: () => this.closeDirectCopyConflict() },
        { open: this.bulkCopyOpen, close: () => this.closeBulkCopyDialog() },
        { open: this.clearModeOpen, close: () => this.closeClearModeConfirm() },
        { open: this.batchDeleteOpen, close: () => this.closeBatchDeleteConfirm() },
        { open: this.planFolderPickerOpen, close: () => this.closePlanFolderPicker() },
        { open: this.planTrackPickerOpen, close: () => this.closePlanTrackPicker() },
        { open: this.stepEditOpen, close: () => { this.stepEditOpen = false; } },
        { open: this.planEditOpen && !!this.planEditDraft, close: () => this.closePlanEditor() },
        { open: this.slotEditOpen, close: () => { this.slotEditOpen = false; } },
        // 全局 Esc 层级：最上层弹窗 → ⋮ 下拉菜单 → 退出批量选择态
        { open: this.modeMenuOpen, close: () => this.closeModeMenu() },
        { open: !!this.selectionMode, close: () => this.exitSelectionMode() }
      ];
      for (let i = 0; i < layers.length; i++) {
        if (layers[i].open) {
          layers[i].close();
          return true;
        }
      }
      return false;
    },

    refreshVisibleState() {
      this.resetBatchSelectionState();
      try {
        if (this.transport && typeof this.transport.sendCommand === 'function') {
          Promise.resolve(this.transport.sendCommand('GET_STATUS', null))
            .then((snap) => {
              if (snap && typeof snap === 'object') {
                this.applyStatusSnapshot(snap);
              }
            })
            .catch(() => {});
        }
      } catch (_) {}
      this._loadCurrentTabData(true);
    },

    // ==================== 标签页恢复 / 首屏缓存 / 顶栏高度 / 模式切换过渡 ====================

    persistActiveTab() {
      try {
        sessionStorage.setItem('xunting_active_tab', this.tab || 'player');
      } catch (_) {}
    },

    restoreActiveTab() {
      try {
        const saved = sessionStorage.getItem('xunting_active_tab');
        if (['player', 'schedules', 'library', 'stats'].includes(saved)) this.tab = saved;
      } catch (_) {}
    },

    _loadCurrentTabData(force = false) {
      // 远程模式下已知离线或本机断网时，非强制刷新直接展示本地缓存，避免发出注定超时的请求
      if (!force && this.transportMode === 'MQTT' && this.isPaired()) {
        const ui = this.connUiState();
        if (ui.state === 'device_offline' || ui.state === 'network_error') return;
      }
      const now = Date.now();
      if (this.tab === 'library') {
        if (this.libSource === 'cloud') this.loadCloudDir(this.cloudPath || '/', !force, false, { force });
        else this.loadLocalDir(this.currentParentId, undefined, { force });
        if (force || this.hasActiveDownloadTasks() || (now - (this._lastDownloadsFetchAtMs || 0) >= 10000)) {
          this.refreshDownloads();
        }
      } else if (this.tab === 'stats') {
        this.ensureStatsRoleFilterValid();
        const curFilter = String(this.statsRoleFilter || 'ALL');
        const cached = this.statsByRole && this.statsByRole[curFilter];
        const fresh = !!(cached && (now - (cached._fetchedAtMs || 0) < 15000));
        if (cached && this._statsAppliedFilter !== curFilter) {
          this._applyCachedRoleBundle(curFilter, cached);
        }
        if (force || !fresh) this.refreshStats();
      } else if (this.tab === 'schedules') {
        const hasLoaded = this._lastScheduleAtMs > 0;
        const fresh = hasLoaded && (now - this._lastScheduleAtMs < 60000);
        if (force || !fresh) this.loadScheduleState();
      }
    },

    // ==================== 乐观保护窗、单调版本防回弹与局部就地更新 ====================

    setOptimisticGuard(field, expectedValue, ttlMs = 2500) {
      if (!this._optimisticGuards) this._optimisticGuards = {};
      this._optimisticGuards[field] = {
        value: expectedValue,
        untilMs: Date.now() + ttlMs
      };
    },

    clearOptimisticGuard(field) {
      if (this._optimisticGuards && this._optimisticGuards[field]) {
        delete this._optimisticGuards[field];
      }
    },

    _checkOptimisticGuard(field, incomingValue) {
      const g = this._optimisticGuards && this._optimisticGuards[field];
      if (!g) return { blocked: false };
      if (Date.now() > g.untilMs || incomingValue === g.value) {
        delete this._optimisticGuards[field];
        return { blocked: false };
      }
      return { blocked: true, value: g.value };
    },

    _evaluateIncomingVersion(channel, incoming) {
      if (!incoming || typeof incoming !== 'object') return { accept: false, reset: false };
      const hasMeta = Number(incoming.rev) > 0 || Number(incoming.tsMs) > 0 || Boolean(incoming.bootId);
      if (!hasMeta) return { accept: true, reset: false };
      const api = typeof window !== 'undefined' && window.XuntingTransport;
      const evaluate = api && typeof api.evaluateMonotonicVersion === 'function'
        ? api.evaluateMonotonicVersion
        : null;
      const stateKey = channel === 'schedules' ? '_scheduleVer' : '_statusVer';
      const curState = this[stateKey] || { bootId: '', rev: 0, tsMs: 0 };
      if (!evaluate) return { accept: true, reset: false };
      const ver = evaluate(curState, incoming);
      if (!ver.accept) return ver;
      if (ver.reset) {
        this._statusVer = { bootId: ver.bootId, rev: channel === 'status' ? ver.rev : 0, tsMs: channel === 'status' ? ver.tsMs : 0 };
        this._scheduleVer = { bootId: ver.bootId, rev: channel === 'schedules' ? ver.rev : 0, tsMs: channel === 'schedules' ? ver.tsMs : 0 };
        this._lastQueueHash = '';
        this._optimisticGuards = {};
        // 播放端重启（bootId 变化）时清空目录 TTL 缓存，确保拿到最新目录状态
        this.invalidateDirCache('all');
      } else {
        this[stateKey] = { bootId: ver.bootId, rev: ver.rev, tsMs: ver.tsMs };
      }
      return ver;
    },

    _ensureFullQueueFromDevice() {
      const now = Date.now();
      if (this._queueSyncInFlight || (now - (this._lastQueueSyncAtMs || 0) < 2000)) return;
      if (!this.transport || typeof this.transport.sendCommand !== 'function') return;
      this._queueSyncInFlight = true;
      this._lastQueueSyncAtMs = now;
      Promise.resolve(this.transport.sendCommand('GET_STATUS', null))
        .then((snap) => {
          if (snap && typeof snap === 'object') {
            this.applyStatusSnapshot(snap);
          }
        })
        .catch(() => {})
        .finally(() => {
          this._queueSyncInFlight = false;
        });
    },

    _clearScheduleFallbackTimer() {
      if (this._scheduleFallbackTimer) {
        clearTimeout(this._scheduleFallbackTimer);
        this._scheduleFallbackTimer = null;
      }
    },

    _schedulePostWriteFallback(baselineRev) {
      this._clearScheduleFallbackTimer();
      this._scheduleFallbackBaseRev = Number(baselineRev != null ? baselineRev : ((this._scheduleVer && this._scheduleVer.rev) || 0));
      this._scheduleFallbackTimer = setTimeout(() => {
        this._scheduleFallbackTimer = null;
        const curRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        if (curRev <= this._scheduleFallbackBaseRev) {
          this.loadScheduleState();
        }
      }, 2000);
    },

    applyStatusSnapshot(snapshot) {
      if (!snapshot || typeof snapshot !== 'object') return false;
      const ver = this._evaluateIncomingVersion('status', snapshot);
      if (!ver.accept) return false;

      if (!this.status || typeof this.status !== 'object') {
        this.status = {};
      }
      const nextPatch = Object.assign({}, snapshot);
      // 队列瘦身与 Retained 空队列防坑兜底
      if (nextPatch.queueUnchanged === true) {
        delete nextPatch.queue;
        const localEmpty = !Array.isArray(this.status.queue) || this.status.queue.length === 0;
        const hasRemoteQueue = Number(nextPatch.queueTotal || 0) > 0;
        const hashMismatch = Boolean(nextPatch.queueHash && nextPatch.queueHash !== this._lastQueueHash);
        if (hasRemoteQueue && (localEmpty || hashMismatch)) {
          this._ensureFullQueueFromDevice();
        }
      } else if (Array.isArray(nextPatch.queue)) {
        this._lastQueueHash = String(nextPatch.queueHash || '');
      }

      // 乐观更新保护窗：避免迟到旧包拽回刚操作的开关/滑块
      if ('playing' in nextPatch) {
        const g = this._checkOptimisticGuard('playing', !!nextPatch.playing);
        if (g.blocked) nextPatch.playing = g.value;
      }
      if ('speed' in nextPatch) {
        const g = this._checkOptimisticGuard('speed', Number(nextPatch.speed));
        if (g.blocked) nextPatch.speed = g.value;
      }
      if (nextPatch.volume && typeof nextPatch.volume === 'object' && 'current' in nextPatch.volume) {
        const g = this._checkOptimisticGuard('volume.current', Number(nextPatch.volume.current));
        if (g.blocked) {
          nextPatch.volume = Object.assign({}, nextPatch.volume, { current: g.value });
        }
      }
      if (nextPatch.settings && typeof nextPatch.settings === 'object' && 'loudnessNorm' in nextPatch.settings) {
        const g = this._checkOptimisticGuard('settings.loudnessNorm', !!nextPatch.settings.loudnessNorm);
        if (g.blocked) {
          nextPatch.settings = Object.assign({}, nextPatch.settings, { loudnessNorm: g.value });
        }
      }
      if (nextPatch.settings && typeof nextPatch.settings === 'object' && 'cacheLimitMb' in nextPatch.settings) {
        const g = this._checkOptimisticGuard('settings.cacheLimitMb', Number(nextPatch.settings.cacheLimitMb));
        if (g.blocked) {
          nextPatch.settings = Object.assign({}, nextPatch.settings, { cacheLimitMb: g.value });
        }
      }
      if (nextPatch.track && typeof nextPatch.track === 'object' && 'posMs' in nextPatch.track) {
        const g = this._checkOptimisticGuard('track.posMs', Number(nextPatch.track.posMs));
        if (g.blocked) {
          nextPatch.track = Object.assign({}, nextPatch.track, { posMs: g.value });
        }
      }

      // 就地浅比较更新子字段，保留 this.status 顶层引用减少 Alpine 无谓重算
      const keys = Object.keys(nextPatch);
      for (let i = 0; i < keys.length; i++) {
        const k = keys[i];
        const v = nextPatch[k];
        if (this.status[k] !== v) {
          this.status[k] = v;
        }
      }
      if (!Array.isArray(this.status.roles)) this.status.roles = [];
      if (!this.status.todayRoleMinutes || typeof this.status.todayRoleMinutes !== 'object' || Array.isArray(this.status.todayRoleMinutes)) {
        this.status.todayRoleMinutes = {};
      }
      this.ensureStatsRoleFilterValid();
      this._receivedLiveSnapshot = true;
      if (Number(snapshot.scheduleSchemaVersion) > 0) {
        this.deviceScheduleSchemaVersion = Math.max(
          Number(this.deviceScheduleSchemaVersion) || 0,
          Number(snapshot.scheduleSchemaVersion)
        );
      }
      if (typeof snapshot.isHolidayMode === 'boolean') {
        const holidayOn = snapshot.isHolidayMode;
        const activeTable = holidayOn ? 'HOLIDAY' : 'REGULAR';
        this.status.isHolidayMode = holidayOn;
        this.status.activeScheduleTable = activeTable;
        if (this.scheduleState) {
          if (!this.scheduleState.control || typeof this.scheduleState.control !== 'object') {
            this.scheduleState.control = {};
          }
          this.scheduleState.control.isHolidayMode = holidayOn;
          this.scheduleState.control.isLongHoliday = holidayOn;
          this.scheduleState.control.activeScheduleTable = activeTable;
          this.scheduleState.isHolidayMode = holidayOn;
          this.scheduleState.activeScheduleTable = activeTable;
        }
      }
      if (typeof snapshot.customModeName === 'string') {
        this.customModeName = snapshot.customModeName.trim().slice(0, 8) || '自定义';
        if (this.scheduleState) this.scheduleState.customModeName = this.customModeName;
      }
      this.saveStatusCacheThrottled();
      return true;
    },

    _readJsonStorage(key) {
      try {
        if (typeof localStorage === 'undefined') return null;
        const raw = localStorage.getItem(key);
        return raw ? JSON.parse(raw) : null;
      } catch (_) {
        return null;
      }
    },

    _cachedStatusPayload() {
      const s = this.status || {};
      const keys = [
        'playing', 'track', 'speed', 'abLoop', 'volume', 'globalPausedUntil',
        'tempPauseUntilMs', 'tempPauseMinutes',
        'activeScheduleName', 'queueIndex', 'queueTotal', 'softStopPendingFinish',
        'lastAlert', 'nextTrigger', 'download', 'health', 'deviceEnv',
        'deviceNetworkLabel', 'currentWifiSsid', 'currentSubnet',
        'isHomeNetworkConfigured', 'audioOutputType', 'audioOutputLabel',
        'audioOutputDeviceName', 'settings', 'roles', 'todayRoleMinutes', 'todayTotalSeconds', 'todayUnassignedSeconds', 'customModeName',
        'scheduleSchemaVersion', 'isHolidayMode', 'activeScheduleTable'
      ];
      const out = {};
      keys.forEach((k) => {
        if (s[k] !== undefined) out[k] = s[k];
      });
      return out;
    },

    saveStatusCacheThrottled() {
      if (this._statusCacheTimer) return;
      this._statusCacheTimer = setTimeout(() => {
        this._statusCacheTimer = null;
        try {
          if (typeof localStorage === 'undefined') return;
          localStorage.setItem('xunting_cached_status_v1', JSON.stringify(this._cachedStatusPayload()));
        } catch (_) {}
      }, 400);
    },

    saveScheduleCacheThrottled() {
      if (this._scheduleCacheTimer) return;
      this._scheduleCacheTimer = setTimeout(() => {
        this._scheduleCacheTimer = null;
        try {
          if (typeof localStorage === 'undefined') return;
          const d = this.scheduleState || {};
          const summary = {
            control: d.control || {},
            weekdays: d.weekdays || {},
            slots: d.slots || [],
            plans: d.plans || [],
            folders: d.folders || [],
            activeModeToday: d.activeModeToday || null,
            nextAlarmAt: d.nextAlarmAt || null,
            customModeName: d.customModeName || this.customModeName || '自定义',
            scheduleSchemaVersion: Number(d.scheduleSchemaVersion || 0),
            isHolidayMode: !!(d.control && d.control.isHolidayMode),
            activeScheduleTable: (d.control && d.control.activeScheduleTable) || 'REGULAR'
          };
          localStorage.setItem('xunting_cached_schedules_v1', JSON.stringify(summary));
        } catch (_) {}
      }, 400);
    },

    markSyncedNow(tsMs) {
      const stamp = Number(tsMs) > 0 ? Number(tsMs) : Date.now();
      this.lastSyncAtMs = stamp;
      try {
        if (typeof localStorage === 'undefined') return;
        const deviceId = String((this.pairForm && this.pairForm.d) || '').trim();
        localStorage.setItem('xunting_last_sync_meta_v1', JSON.stringify({ deviceId, lastSyncAtMs: stamp }));
      } catch (_) {}
    },

    lastSyncTimeText() {
      const ts = Number(this.lastSyncAtMs) || 0;
      if (ts <= 0) return '';
      const d = new Date(ts);
      if (!Number.isFinite(d.getTime())) return '';
      const hh = String(d.getHours()).padStart(2, '0');
      const mm = String(d.getMinutes()).padStart(2, '0');
      return `${hh}:${mm}`;
    },

    clearDeviceDataCaches() {
      this.lastSyncAtMs = 0;
      this.statsByRole = {};
      if (this._statusCacheTimer) { clearTimeout(this._statusCacheTimer); this._statusCacheTimer = null; }
      if (this._scheduleCacheTimer) { clearTimeout(this._scheduleCacheTimer); this._scheduleCacheTimer = null; }
      if (this._statsCacheTimer) { clearTimeout(this._statsCacheTimer); this._statsCacheTimer = null; }
      try {
        if (typeof localStorage === 'undefined') return;
        localStorage.removeItem('xunting_cached_status_v1');
        localStorage.removeItem('xunting_cached_schedules_v1');
        localStorage.removeItem('xunting_cached_stats_v1');
        localStorage.removeItem('xunting_last_sync_meta_v1');
      } catch (_) {}
    },

    saveStatsCacheThrottled() {
      if (this._statsCacheTimer) return;
      this._statsCacheTimer = setTimeout(() => {
        this._statsCacheTimer = null;
        try {
          if (typeof localStorage === 'undefined') return;
          const payload = {
            deviceId: String((this.pairForm && this.pairForm.d) || '').trim(),
            statsRoleFilter: String(this.statsRoleFilter || 'ALL'),
            globalDailyTargetMinutes: this.globalDailyTargetMinutes,
            statsByRole: this.statsByRole || {},
            savedAtMs: Date.now()
          };
          localStorage.setItem('xunting_cached_stats_v1', JSON.stringify(payload));
        } catch (_) {}
      }, 400);
    },

    restoreCachedSnapshots() {
      // 校验缓存归属设备，防止切换配对设备后展示旧设备残留数据
      const currentDeviceId = String((this.pairForm && this.pairForm.d) || '').trim();
      const syncMeta = this._readJsonStorage('xunting_last_sync_meta_v1');
      if (syncMeta && typeof syncMeta === 'object' && !Array.isArray(syncMeta)) {
        const metaDev = String(syncMeta.deviceId || '').trim();
        if (currentDeviceId && metaDev && currentDeviceId !== metaDev) {
          this.clearDeviceDataCaches();
          return;
        }
        const ts = Number(syncMeta.lastSyncAtMs) || 0;
        if (ts > 0) this.lastSyncAtMs = ts;
      }

      const cachedStatus = this._readJsonStorage('xunting_cached_status_v1');
      if (cachedStatus && typeof cachedStatus === 'object' && !Array.isArray(cachedStatus)) {
        const baseStatus = this.status || {};
        this.status = Object.assign({}, baseStatus, cachedStatus);
        this.status.volume = Object.assign({}, baseStatus.volume || {}, cachedStatus.volume || {});
        this.status.health = Object.assign({}, baseStatus.health || {}, cachedStatus.health || {});
        this.status.settings = Object.assign({}, baseStatus.settings || {}, cachedStatus.settings || {});
        if (!Array.isArray(this.status.roles)) this.status.roles = [];
        if (!this.status.todayRoleMinutes || typeof this.status.todayRoleMinutes !== 'object' || Array.isArray(this.status.todayRoleMinutes)) {
          this.status.todayRoleMinutes = {};
        }
        if (typeof cachedStatus.customModeName === 'string') {
          this.customModeName = cachedStatus.customModeName.trim().slice(0, 8) || '自定义';
        }
        const cachedSettings = this.status.settings || {};
        const cachedTarget = Number(
          cachedSettings.globalDailyTargetMinutes != null
            ? cachedSettings.globalDailyTargetMinutes
            : cachedSettings.dailyTargetMinutes
        );
        if (Number.isFinite(cachedTarget) && cachedTarget >= 5 && cachedTarget <= 600) {
          this.globalDailyTargetMinutes = Math.round(cachedTarget);
          this.statsDailyGoalMin = this.globalDailyTargetMinutes;
          this.statsDailyGoalDraft = this.globalDailyTargetMinutes;
        }
        this.cacheHydrated = true;
      }
      const cachedSchedules = this._readJsonStorage('xunting_cached_schedules_v1');
      if (cachedSchedules && typeof cachedSchedules === 'object' && !Array.isArray(cachedSchedules)) {
        try {
          this.applyScheduleSnapshot(cachedSchedules, false, true);
          // 允许首次实时快照按当前生效课表与今天重新校准默认落位
          this.schedModeInitialized = false;
          this.schedDayFilterInitialized = false;
          this.cacheHydrated = true;
        } catch (_) {}
      }
      const cachedStats = this._readJsonStorage('xunting_cached_stats_v1');
      if (cachedStats && typeof cachedStats === 'object' && !Array.isArray(cachedStats)) {
        const statsDev = String(cachedStats.deviceId || '').trim();
        if (!currentDeviceId || !statsDev || currentDeviceId === statsDev) {
          if (cachedStats.statsByRole && typeof cachedStats.statsByRole === 'object' && !Array.isArray(cachedStats.statsByRole)) {
            this.statsByRole = Object.assign({}, cachedStats.statsByRole);
            const savedFilter = String(cachedStats.statsRoleFilter || 'ALL');
            const targetKey = this.statsByRole[savedFilter] ? savedFilter : (this.statsByRole.ALL ? 'ALL' : Object.keys(this.statsByRole)[0]);
            if (targetKey && this.statsByRole[targetKey]) {
              this.statsRoleFilter = targetKey;
              this._applyCachedRoleBundle(targetKey, this.statsByRole[targetKey]);
              this.cacheHydrated = true;
            }
          }
          const savedTarget = Number(cachedStats.globalDailyTargetMinutes);
          if (Number.isFinite(savedTarget) && savedTarget >= 5 && savedTarget <= 600) {
            this.globalDailyTargetMinutes = Math.round(savedTarget);
            this.statsDailyGoalMin = this.globalDailyTargetMinutes;
            this.statsDailyGoalDraft = this.globalDailyTargetMinutes;
          }
        }
      }
      if (this.cacheHydrated) this.ensureStatsRoleFilterValid();
    },

    measureHeaderHeight() {
      try {
        const bar = document.querySelector('.topbar');
        if (!bar) return;
        const h = Math.ceil(bar.getBoundingClientRect().height || 0);
        if (h > 0) document.documentElement.style.setProperty('--header-height', h + 'px');
      } catch (_) {}
    },

    initHeaderHeight() {
      this.measureHeaderHeight();
      window.addEventListener('resize', () => this.measureHeaderHeight());
      const bar = document.querySelector('.topbar');
      if (window.ResizeObserver && bar) {
        try {
          this._headerResizeObserver = new ResizeObserver(() => this.measureHeaderHeight());
          this._headerResizeObserver.observe(bar);
        } catch (_) {}
      }
      if (this.$nextTick) this.$nextTick(() => this.measureHeaderHeight());
    },

    startBootWatchdog() {
      if (this._bootTimer) clearTimeout(this._bootTimer);
      this._bootTimer = setTimeout(() => {
        this._bootTimer = null;
        this.appBooting = false;
      }, 1500);
    },

    finishBoot() {
      if (this._bootTimer) {
        clearTimeout(this._bootTimer);
        this._bootTimer = null;
      }
      if (this.appBooting) this.appBooting = false;
    },

    // ==================== 模式切换目标语义与文案（target=remote | local） ====================

    normalizeModeTarget(raw) {
      const s = String(raw == null ? '' : raw).trim().toLowerCase();
      if (s === 'local' || s === 'lan' || s === 'home') return 'local';
      if (s === 'remote' || s === 'mqtt' || s === 'away') return 'remote';
      return '';
    },

    modeSwitchMaskText(targetMode) {
      return this.normalizeModeTarget(targetMode) === 'local'
        ? '正在切换至居家模式 · 连接局域网…'
        : '正在切换至外出模式 · 连接远程节点…';
    },

    modeSwitchTopbarText(targetMode) {
      return this.normalizeModeTarget(targetMode) === 'local'
        ? '正在连接居家局域网…'
        : '正在连接远程节点…';
    },

    _readTargetModeFromLocation() {
      try {
        if (typeof window === 'undefined' || !window.location) return '';
        const params = new URLSearchParams(window.location.search || '');
        return this.normalizeModeTarget(params.get('target'));
      } catch (_) {
        return '';
      }
    },

    _clearTargetModeFromLocation() {
      try {
        if (typeof window === 'undefined' || !window.location) return;
        const url = new URL(window.location.href);
        if (!url.searchParams.has('target')) return;
        url.searchParams.delete('target');
        if (window.history && window.history.replaceState) {
          window.history.replaceState(null, '', url.pathname + url.search + url.hash);
        }
      } catch (_) {}
    },

    withModeTargetQuery(rawUrl, targetMode, fromMode) {
      const target = this.normalizeModeTarget(targetMode);
      const raw = String(rawUrl || '').trim();
      if (!raw || !target) return raw;
      const from = String(fromMode || '').trim();
      const hashIdx = raw.indexOf('#');
      const base = hashIdx >= 0 ? raw.slice(0, hashIdx) : raw;
      const hash = hashIdx >= 0 ? raw.slice(hashIdx) : '';
      try {
        const origin = (typeof window !== 'undefined' && window.location && window.location.href) || 'http://localhost/';
        const u = new URL(base, origin);
        u.searchParams.set('target', target);
        if (from) u.searchParams.set('from', from);
        else u.searchParams.delete('from');
        return u.toString() + hash;
      } catch (_) {
        const sep = base.includes('?') ? '&' : '?';
        const query = 'target=' + encodeURIComponent(target) + (from ? '&from=' + encodeURIComponent(from) : '');
        return base + sep + query + hash;
      }
    },

    /** 远端页切到局域网页时携带 from=remote：记入会话供返回外出时零弹窗沿用远端配置 */
    markLanFromRemoteFromLocation() {
      try {
        const params = new URLSearchParams(window.location.search || '');
        if (String(params.get('from') || '').trim().toLowerCase() !== 'remote') return false;
        sessionStorage.setItem('xunting_lan_from_remote', '1');
        if (window.history && window.history.replaceState) {
          const url = new URL(window.location.href);
          url.searchParams.delete('from');
          window.history.replaceState(null, '', url.pathname + url.search + url.hash);
        }
        return true;
      } catch (_) {
        return false;
      }
    },

    isLanFromRemoteSession() {
      try {
        return sessionStorage.getItem('xunting_lan_from_remote') === '1';
      } catch (_) {
        return false;
      }
    },

    /**
     * 用播放端 /api/info 的非敏感 mqttMode + pairingRevision 校验局域网缓存：
     * 模式/指纹不一致或旧缓存缺少 rev 时，立即清空凭据（k/wss/u/p/rev）、保留 d/lan/pub/pin。
     */
    applyLocalInfoMetadata(info) {
      const mode = info && info.mqttMode === 'private' ? 'private' : 'pool';
      const rev = String((info && info.pairingRevision) || '').trim();
      this.localMqttMode = mode;
      this.localPairingRevision = rev;
      const cachedRev = String(this.pairForm.rev || '').trim();
      const stale = this.pairForm.m !== mode || !cachedRev || !rev || cachedRev !== rev;
      if (stale) {
        this.pairForm.k = '';
        this.pairForm.wss = '';
        this.pairForm.u = '';
        this.pairForm.p = '';
        this.pairForm.rev = '';
        this.pairForm.m = mode;
      }
      return stale;
    },

    restoreModeSwitchHandshake() {
      try {
        this.resetBatchSelectionState();
        const urlTarget = this._readTargetModeFromLocation();
        if (urlTarget) this._clearTargetModeFromLocation();
        const raw = sessionStorage.getItem('xunting_mode_switch');
        let data = null;
        if (raw) {
          try { data = JSON.parse(raw); } catch (_) { data = null; }
        }
        const ts = Number(data && data.ts) || 0;
        const age = Date.now() - ts;
        const fresh = !!(data && ts > 0 && age >= 0 && age <= 15000);
        const storedTarget = fresh ? this.normalizeModeTarget(data.targetMode || data.target) : '';
        if (!fresh && raw) {
          sessionStorage.removeItem('xunting_mode_switch');
        }
        const targetMode = urlTarget || storedTarget;
        if (!targetMode) {
          if (raw) {
            try { sessionStorage.removeItem('xunting_mode_switch'); } catch (_) {}
          }
          return;
        }
        // 立即按目标模式校准传输层展示态，避免目标页首帧顶栏按默认 MQTT 反向闪烁
        this.transportMode = targetMode === 'local' ? 'LOCAL' : 'MQTT';
        this.switchingHandshake = true;
        this._modeHandshakeFromRestore = true;
        this.modeSwitchTarget = targetMode;
        this.modeSwitchingText = this.modeSwitchMaskText(targetMode);
        this.modeSwitchingLeaving = false;
        this.modeSwitchingMask = true;
        // 1.5s 兜底超时：防止异常卡死在过渡遮罩上
        clearTimeout(this._modeMaskFallbackTimer);
        this._modeMaskFallbackTimer = setTimeout(() => this.finishModeSwitching(), 1500);
      } catch (_) {}
    },

    beginModeSwitch(targetMode, text) {
      this.resetBatchSelectionState();
      const target = this.normalizeModeTarget(targetMode) || 'remote';
      const label = text || this.modeSwitchMaskText(target);
      try {
        sessionStorage.setItem('xunting_mode_switch', JSON.stringify({
          targetMode: target,
          ts: Date.now(),
          text: label
        }));
      } catch (_) {}
      this.modeSwitchTarget = target;
      this.switchingHandshake = true;
      this._modeHandshakeFromRestore = false;
      this.modeSwitchingText = label;
      this.modeSwitchingLeaving = false;
      this.modeSwitchingMask = true;
      clearTimeout(this._modeMaskFallbackTimer);
      // 发起页兜底：覆盖 2s 同网 IP 检测与跳转，避免跳转前遮罩提前消失；保留带时间戳标记供目标页延续
      this._modeMaskFallbackTimer = setTimeout(() => {
        this._modeMaskFallbackTimer = null;
        this.switchingHandshake = false;
        if (!this.modeSwitchingMask) return;
        this.modeSwitchingLeaving = true;
        clearTimeout(this._modeMaskTimer);
        this._modeMaskTimer = setTimeout(() => {
          this._modeMaskTimer = null;
          this.modeSwitchingMask = false;
          this.modeSwitchingLeaving = false;
          this.modeSwitchTarget = '';
        }, 240);
      }, 3000);
    },

    _finishModeSwitchingIfRestored() {
      if (this._modeHandshakeFromRestore) this.finishModeSwitching();
    },

    finishModeSwitching() {
      this.resetBatchSelectionState();
      if (this._modeMaskFallbackTimer) {
        clearTimeout(this._modeMaskFallbackTimer);
        this._modeMaskFallbackTimer = null;
      }
      this._modeHandshakeFromRestore = false;
      this.switchingHandshake = false;
      try {
        sessionStorage.removeItem('xunting_mode_switch');
      } catch (_) {}
      if (!this.modeSwitchingMask) return;
      this.modeSwitchingLeaving = true;
      clearTimeout(this._modeMaskTimer);
      this._modeMaskTimer = setTimeout(() => {
        this._modeMaskTimer = null;
        this.modeSwitchingMask = false;
        this.modeSwitchingLeaving = false;
        this.modeSwitchTarget = '';
      }, 240);
    },

    topbarDetailText() {
      if (this.switchingHandshake) {
        const target = this.modeSwitchTarget || (this.transportMode === 'LOCAL' ? 'local' : 'remote');
        return this.modeSwitchTopbarText(target);
      }
      return this.connUiState().detail;
    },

    syncHintVisible() {
      return !!(this.appBooting && this.cacheHydrated && !this.switchingHandshake && this.connUiState().level === 'ok');
    },

    _clearRemoteTimeoutWatch() {
      if (this._remoteTimeoutTimer) {
        clearTimeout(this._remoteTimeoutTimer);
        this._remoteTimeoutTimer = null;
      }
      const hadBanner = this.remoteTimeoutBanner;
      this.remoteTimeoutBanner = false;
      if (hadBanner && this.$nextTick) this.$nextTick(() => this.measureHeaderHeight());
    },

    _updateRemoteTimeoutWatch() {
      if (this.transportMode !== 'MQTT' || !this.isPaired()) {
        this._clearRemoteTimeoutWatch();
        return;
      }
      if (this.connPhase === 'connected') {
        this._clearRemoteTimeoutWatch();
        return;
      }
      if (this.remoteTimeoutBanner || this._remoteTimeoutTimer) return;
      this._remoteTimeoutTimer = setTimeout(() => {
        this._remoteTimeoutTimer = null;
        if (this.transportMode === 'MQTT' && this.connPhase !== 'connected') {
          this.remoteTimeoutBanner = true;
          if (this.$nextTick) this.$nextTick(() => this.measureHeaderHeight());
        }
      }, 4000);
    },

    // ==================== 日夜护眼主题（zero-flash，同步写入 localStorage） ====================
    applyTheme(mode) {
      const next = (mode === 'dark' || mode === 'light') ? mode : 'light';
      this.theme = next;
      try {
        if (typeof document !== 'undefined' && document.documentElement) {
          if (document.documentElement.dataset) {
            document.documentElement.dataset.theme = next;
          } else if (typeof document.documentElement.setAttribute === 'function') {
            document.documentElement.setAttribute('data-theme', next);
          }
          if (typeof document.querySelector === 'function') {
            const meta = document.querySelector('meta[name="theme-color"]');
            if (meta && typeof meta.setAttribute === 'function') {
              meta.setAttribute('content', next === 'dark' ? '#14120E' : '#F4F0E8');
            }
          }
        }
      } catch (_) {}
      try { localStorage.setItem('xunting_theme_v1', next); } catch (_) {}
    },

    toggleTheme() {
      this.applyTheme(this.theme === 'dark' ? 'light' : 'dark');
    },

    async init() {
      // 幂等防重入：避免 Alpine 自动 init() 与其他入口并发调用两次导致掐断首次 WSS 握手
      if (this._initialized) return;
      this._initialized = true;

      // 同步恢复（任何 await 之前）：主题、标签页、切换遮罩、首屏缓存、顶栏高度与启动兜底
      this.applyTheme(this.theme);
      this.restoreActiveTab();
      this.restoreModeSwitchHandshake();
      this.markLanFromRemoteFromLocation();
      this.restoreCachedSnapshots();
      this.initHeaderHeight();
      this.startBootWatchdog();

      // 仅在 https: 或 localhost 注册离线 Service Worker，局域网 HTTP 跳过避免报错
      this.registerServiceWorker();
      // 桌面指针 / 无摄像头环境检测（用于配对弹窗优先展示粘贴链接与手动参数）
      try {
        this.pointerFine = !!(window.matchMedia && window.matchMedia('(pointer: fine)').matches);
      } catch (_) {}
      this.detectVideoInput();
      // 全局 Esc 关闭最上层弹窗 + 弹窗打开时锁定底层滚动
      this._onGlobalKeydown = (e) => {
        if (e.key !== 'Escape' && e.key !== 'Esc') return;
        if (e.isComposing || e.keyCode === 229) return;
        if (this.closeTopmostModal()) {
          e.preventDefault();
          e.stopPropagation();
        }
      };
      window.addEventListener('keydown', this._onGlobalKeydown);
      // 资源库子目录返回手势：仅监听 popstate 并逐级回退上一级，不修改 URL/# 配对参数
      this._onLibraryPopState = () => this._handleLibraryPopState();
      window.addEventListener('popstate', this._onLibraryPopState);
      // 浏览器网络状态监听：清晰区分手机断网与播放机离线
      this._onBrowserOffline = () => {
        this.browserOnline = false;
        this._finishInitialProbeWindow();
      };
      this._onBrowserOnline = () => {
        this.browserOnline = true;
        if (this.transportMode === 'MQTT' && this.isPaired() && this.transport) {
          if (typeof this.transport.isConnected === 'function' && !this.transport.isConnected()) {
            this.startTransport();
          } else {
            this.recheckDeviceOnline({ silent: true });
          }
        }
      };
      window.addEventListener('offline', this._onBrowserOffline);
      window.addEventListener('online', this._onBrowserOnline);
      // 运行期地址栏收到新 #cfg= 参数时热导入并立即清理地址栏敏感信息
      this._onHashChange = () => {
        const res = window.XuntingTransport.extractAndClearHashPairing();
        if (!res) return;
        if (res._parseError) {
          this.toast('配对链接无效：' + res._parseError);
          return;
        }
        const prevDev = String((this.pairForm && this.pairForm.d) || '').trim();
        this.pairForm = window.XuntingTransport.normalizeConfig(res);
        if (prevDev && this.pairForm.d && prevDev !== this.pairForm.d) {
          this.clearDeviceDataCaches();
        }
        if (this.pairForm.lan) this.savedLanUrl = window.XuntingTransport.saveLanUrl(this.pairForm.lan);
        if (this.pairForm.pub) this.savedRemoteUrl = window.XuntingTransport.saveRemoteUrl(this.pairForm.pub);
        this.transportMode = 'MQTT';
        this.startTransport();
        this.toast('已更新设备连接，正在建立安全连接…');
      };
      window.addEventListener('hashchange', this._onHashChange);
      // 页面从后台回到前台时轻量同步最新状态与当前页数据
      this._onVisibilityChange = () => {
        if (typeof document === 'undefined' || document.hidden || document.visibilityState === 'hidden') return;
        this.refreshVisibleState();
      };
      document.addEventListener('visibilitychange', this._onVisibilityChange);
      // 定时停止 / 临时暂停倒计时用的本地时钟（仅存在活跃倒计时时更新，平时零唤醒）；每 30s 刷新一次相对预告时钟
      this._lastClockMinuteTick = Date.now();
      setInterval(() => {
        const now = Date.now();
        if (now - (this._lastClockMinuteTick || 0) >= 30000) {
          this._lastClockMinuteTick = now;
          this.clockMinuteTick = now;
        }
        const hasTempPause = Number((this.status && this.status.tempPauseUntilMs) || 0) > 0;
        const hasSleepTimer = Number((this.status && this.status.sleepTimerEndAtMs) || 0) > 0;
        if (!hasTempPause && !hasSleepTimer) return;
        this.nowMs = now;
        this._resyncTempPauseExpiryOnce();
      }, 1000);

      // 手机浏览器 vh 含地址栏，实时把真实可视高度写入 --app-vh，供弹层计算最大高度
      const setAppVh = () => {
        const h = (window.visualViewport && window.visualViewport.height) || window.innerHeight;
        document.documentElement.style.setProperty('--app-vh', (h / 100) + 'px');
      };
      setAppVh();
      window.addEventListener('resize', setAppVh);
      if (window.visualViewport) window.visualViewport.addEventListener('resize', setAppVh);

      // 读取持久化的最新局域网地址与远程控制地址
      this.savedLanUrl = window.XuntingTransport.loadSavedLanUrl();
      this.savedRemoteUrl = window.XuntingTransport.loadSavedRemoteUrl();

      // 优先解析地址栏 #cfg= 配对链接并立刻擦除地址栏密钥
      const fromHash = window.XuntingTransport.extractAndClearHashPairing();
      if (fromHash && fromHash._parseError) {
        this.toast('配对链接无效：' + fromHash._parseError);
      }

      const prevDevBeforeHash = String((this.pairForm && this.pairForm.d) || '').trim();
      const saved = (fromHash && !fromHash._parseError) ? fromHash : window.XuntingTransport.loadSavedConfig();
      if (saved) {
        this.pairForm = window.XuntingTransport.normalizeConfig(saved);
        if (prevDevBeforeHash && this.pairForm.d && prevDevBeforeHash !== this.pairForm.d) {
          this.clearDeviceDataCaches();
        }
        if (this.pairForm.lan) this.savedLanUrl = window.XuntingTransport.saveLanUrl(this.pairForm.lan);
        if (this.pairForm.pub) this.savedRemoteUrl = window.XuntingTransport.saveRemoteUrl(this.pairForm.pub);
      }
      // 二次校验缓存归属设备（避免冷启动时先读了旧设备缓存再解析到新设备 #cfg=）
      if (this.pairForm.d) {
        const meta = this._readJsonStorage('xunting_last_sync_meta_v1');
        if (meta && meta.deviceId && String(meta.deviceId).trim() !== String(this.pairForm.d).trim()) {
          this.clearDeviceDataCaches();
        }
      }

      // 云端 HTTPS 入口打开时自动记忆当前站点作为远程控制地址
      if (window.location && window.location.protocol === 'https:' && window.location.origin) {
        this.savedRemoteUrl = window.XuntingTransport.saveRemoteUrl(window.location.origin) || this.savedRemoteUrl;
        if (!this.pairForm.pub) this.pairForm.pub = this.savedRemoteUrl;
      }

      // 按当前打开页面协议自动选择传输层：https: 走远程控制，http: 探测同源局域网直连服务
      const localInfo = await window.XuntingTransport.detectLocalFallback();
      if (localInfo) {
        this.transportMode = 'LOCAL';
        // 播放端当前生效的公网地址（手动填写 > 内置默认）：居家模式下据此记忆「切回外出」目标；局域网地址不得当作公网地址
        const remoteFromServer = window.XuntingTransport.normalizeRemoteUrl(localInfo.remoteUrl || localInfo.publicWebUrl);
        const lanFromServer = localInfo.lanUrl || window.location.origin || '';
        // /api/info 仅返回非敏感基础信息；同步设备 ID、局域网与公网地址，配对密钥改由切换外出时经 PIN 鉴权按需换取
        this.pairForm.d = localInfo.deviceId || this.pairForm.d;
        this.pairForm.lan = lanFromServer;
        if (remoteFromServer) this.pairForm.pub = remoteFromServer;
        // 模式/配置指纹不一致或旧缓存无 rev：立即清除局域网 origin 过期凭据，避免旧公共池缓存被带回远端
        const cacheInvalidated = this.applyLocalInfoMetadata(localInfo);
        if (cacheInvalidated) window.XuntingTransport.saveConfig(this.pairForm);
        if (this.pairForm.lan) this.savedLanUrl = window.XuntingTransport.saveLanUrl(this.pairForm.lan);
        if (this.pairForm.pub) this.savedRemoteUrl = window.XuntingTransport.saveRemoteUrl(this.pairForm.pub);
        this.startTransport();
      } else if (this.pairForm.d && this.pairForm.k && (this.pairForm.m === 'pool' || this.pairForm.wss)) {
        this.transportMode = 'MQTT';
        if (fromHash && !fromHash._parseError) {
          this.toast('扫码配对成功，正在建立加密连接…');
        }
        this.startTransport();
      } else {
        this.transportMode = 'MQTT';
        this.connPhase = 'offline';
        this.connText = '未配对播放端';
        this.tab = 'player';
        this.persistActiveTab();
        // 仅确认确实缺少必要凭证且不在切换握手过渡中，才自动弹出配对弹窗
        if (!this.isPaired() && !this.switchingHandshake) {
          this.pairingOpen = true;
          this.pairingFormExpanded = true;
        } else if (this.switchingHandshake) {
          this.connText = this.modeSwitchTopbarText(this.modeSwitchTarget || 'remote');
        }
      }
      // 页面初始化完成显式置顶，避免浏览器滚动偏移带回刷新前位置
      try { window.scrollTo(0, 0); } catch (_) {}
      if (this.$nextTick) this.$nextTick(() => { try { window.scrollTo(0, 0); } catch (_) {} });
      // 仅当尚未启动连接（未配对）时跳过；已启动连接由 onConnState('connected') 统一按需拉取，消除启动多重叠加请求
    },

    _startInitialProbeWindow() {
      // 仅远程模式启用 <=6 秒首包状态探测宽限窗；居家直连模式永不启用
      if (this.transportMode !== 'MQTT') {
        this._finishInitialProbeWindow();
        return;
      }
      if (this._initialProbeTimer) clearTimeout(this._initialProbeTimer);
      this.initialProbePending = true;
      this._initialProbeTimer = setTimeout(() => {
        this._initialProbeTimer = null;
        this.initialProbePending = false;
      }, 6000);
    },

    _finishInitialProbeWindow() {
      if (this._initialProbeTimer) {
        clearTimeout(this._initialProbeTimer);
        this._initialProbeTimer = null;
      }
      this.initialProbePending = false;
    },

    startTransport() {
      this.resetBatchSelectionState();
      this.invalidateDirCache('all');
      this._finishInitialProbeWindow();
      if (this.transport) this.transport.disconnect();
      this._clearRemoteTimeoutWatch();
      if (this.transportMode === 'LOCAL') {
        // 仅表示传输层重启，必须重新经过带 PIN 的受保护接口验证后才能再次点亮绿灯
        this.localAuthenticated = false;
        this.localAuthError = '';
      }
      const callbacks = {
        onLocalAuthResult: (ok, error) => {
          if (this.transportMode !== 'LOCAL') return;
          if (ok) this.markLocalAuthSuccess();
          else this.markLocalAuthFailed(error || 'PIN_INVALID');
        },
        onConnState: (phase, text, nodeLabel) => {
          this.connPhase = phase;
          this.connText = text;
          if (nodeLabel !== undefined) this.activeNodeLabel = nodeLabel;
          // 每次连接状态变化都从传输层同步当前节点 ID：公共池故障切换后顶栏节点标签随之实时更新
          this.activeNodeId = (this.transport && typeof this.transport.getActiveNodeId === 'function')
            ? this.transport.getActiveNodeId()
            : '';
          if (phase === 'connected' && this.transportMode === 'LOCAL') {
            this.deviceOnline = true;
          }
          if (phase === 'connected' || phase === 'error' || phase === 'auth_error' || phase === 'key_error' || phase === 'crypto_unavailable' || phase === 'offline' || phase === 'unconfigured') {
            this.pending.pairSave = false;
          }
          if (phase === 'connected') {
            this.pairingCheckError = '';
            // 远程模式连上节点但尚未收到在线确认时，开启 <=6 秒首包探测窗并主动发一次 GET_STATUS
            if (this.transportMode === 'MQTT' && !this.deviceOnline) {
              this._startInitialProbeWindow();
              if (this.transport && typeof this.transport.sendCommand === 'function') {
                Promise.resolve(this.transport.sendCommand('GET_STATUS', null))
                  .then((snap) => {
                    if (snap && typeof snap === 'object') {
                      this.deviceOnline = true;
                      this._finishInitialProbeWindow();
                      this.applyStatusSnapshot(snap);
                      this.markSyncedNow();
                    }
                  })
                  .catch(() => {});
              }
            }
            setTimeout(() => {
              this._loadCurrentTabData(false);
              if (this.tab !== 'stats') {
                const curFilter = String(this.statsRoleFilter || 'ALL');
                const cached = this.statsByRole && this.statsByRole[curFilter];
                if (!cached || Date.now() - (cached._fetchedAtMs || 0) > 30000) {
                  this.refreshStats();
                }
              }
            }, 300);
          }
          if (phase === 'auth_error' || phase === 'key_error') {
            this._finishInitialProbeWindow();
            this.deviceOnline = false;
            this.pairingCheckError = text || '认证或密钥校验失败，请重新配对';
            // 切换握手过渡中不误弹配对配置弹窗，仅在顶栏/遮罩展示过渡提示
            if (!this.switchingHandshake) {
              this.pairingOpen = true;
              this.pairingFormExpanded = true;
            }
            this.toast(this.pairingCheckError);
          } else if (phase === 'error' || phase === 'reconnecting' || phase === 'offline' || phase === 'crypto_unavailable') {
            this._finishInitialProbeWindow();
            if (phase === 'error' || (phase === 'reconnecting' && text && text.includes('·'))) {
              this.pairingCheckError = text;
            }
          }
          this._updateRemoteTimeoutWatch();
        },
        onOnline: (payload) => {
          const online = !!(payload && payload.online);
          this.deviceOnline = online;
          if (online) {
            this._finishInitialProbeWindow();
          } else if (payload && Number(payload.ts) > 0) {
            // 收到带真实时间戳的主动下线信号时立即结束探测宽限窗
            this._finishInitialProbeWindow();
          }
        },
        onStatus: (snapshot) => {
          if (!snapshot) return;
          if (!this.applyStatusSnapshot(snapshot)) return;
          this.markSyncedNow();
          if (this.transportMode === 'MQTT' && this.deviceOnline) {
            this._finishInitialProbeWindow();
          }
          // 自动记忆播放端上报的最新局域网直连地址（路由器重分配 IP 后自动更新）
          const reportedLan = snapshot.health && (snapshot.health.lanUrl || snapshot.health.localWebUrl);
          if (reportedLan && String(reportedLan).trim()) {
            const savedLan = window.XuntingTransport.saveLanUrl(reportedLan);
            if (savedLan) {
              this.savedLanUrl = savedLan;
              this.pairForm.lan = savedLan;
            }
          }
          // 局域网直连模式下，播放端经状态推送实时同步当前生效的公网地址（手动填写 > 内置默认）：
          // 在播放端改过公网地址后无需刷新页面，「切回外出」也始终指向最新公网页，不会停留在局域网页。
          // 配对表单展开期间不同步，避免覆盖用户正在手动填写的地址
          const reportedRemote = snapshot.health && snapshot.health.remoteUrl;
          if (this.transportMode === 'LOCAL' && reportedRemote && String(reportedRemote).trim() &&
              !this.pairingFormExpanded && !this.pairingOpen) {
            this.applyReportedRemoteUrl(reportedRemote);
          }
          // 仅更新全局每日目标；绝不覆盖当前角色筛选态下的角色目标分母
          const settingsSnap = snapshot.settings || {};
          const rawGlobal = settingsSnap.globalDailyTargetMinutes != null
            ? settingsSnap.globalDailyTargetMinutes
            : settingsSnap.dailyTargetMinutes;
          const serverGlobalTarget = Number(rawGlobal);
          if (Number.isFinite(serverGlobalTarget) && serverGlobalTarget >= 5 && serverGlobalTarget <= 600 && !this.pending.saveGoal) {
            this.setGlobalDailyTarget(Math.round(serverGlobalTarget));
          }
          if (!this.deviceOnline && this.transportMode === 'LOCAL') {
            this.deviceOnline = true;
          }
          this.finishBoot();
          this._finishModeSwitchingIfRestored();
        },
        onSchedules: (snapshot) => {
          this.applyScheduleSnapshot(snapshot, true);
          this.markSyncedNow();
          this.finishBoot();
          this._finishModeSwitchingIfRestored();
        }
      };

      if (this.transportMode === 'LOCAL') {
        this.transport = new window.XuntingTransport.LocalHttpTransport(this.pairForm.pin, callbacks);
      } else {
        this._startInitialProbeWindow();
        this.transport = new window.XuntingTransport.MqttTransport(this.pairForm, callbacks);
        this._updateRemoteTimeoutWatch();
      }
      this.transport.connect();
      if (this.transportMode === 'LOCAL') {
        // 立即通过受保护指令验证 PIN；/api/info 200 与 SSE onopen 仅代表设备可达，不得直接点亮绿灯
        this.loadScheduleState();
      }
      // MQTT 模式依赖 broker Retained schedules 推送，不再额外盲等 1.5s 强拉 GET_SCHEDULE_STATE
    },

    toast(msg) {
      this.toastText = msg;
      clearTimeout(this.toastTimer);
      this.toastTimer = setTimeout(() => { this.toastText = ''; }, 2600);
    },

    getWriteBlockInfo() {
      // 居家局域网直连模式：绝不启用远程离线拦截，保持原有认证与直连语义
      if (this.transportMode === 'LOCAL') return null;
      if (!this.isPaired() || !this.transport) return null;
      const ui = this.connUiState();
      if (ui.state === 'device_offline') {
        return { code: 'DEVICE_OFFLINE', message: '播放机当前离线，唤醒后可操作' };
      }
      if (ui.state === 'network_error') {
        return {
          code: 'NETWORK_OFFLINE',
          message: this.browserOnline === false ? '当前手机网络已断开，恢复后可操作' : '当前网络异常，恢复连接后可操作'
        };
      }
      if (ui.state === 'connecting') {
        return { code: 'CONNECTING', message: '正在连接播放机，请稍候…' };
      }
      return null;
    },

    _blockWriteWithToast(silent) {
      const blocked = this.getWriteBlockInfo();
      if (!blocked) return false;
      this.lastCmdError = new Error(blocked.code);
      if (!silent) this.toast(blocked.message);
      return true;
    },

    async cmd(action, payload, silent) {
      this.lastCmdError = null;
      if (!this.transport) {
        this.lastCmdError = new Error('尚未配对设备');
        if (!silent) this.toast('请先点击顶部「配对状态」完成设备配对');
        return null;
      }
      const isReadOnly = window.XuntingTransport &&
        typeof window.XuntingTransport.isReadOnlyAction === 'function' &&
        window.XuntingTransport.isReadOnlyAction(action);
      if (!isReadOnly && this._blockWriteWithToast(silent)) {
        return null;
      }
      const upperAction = String(action || '').trim().toUpperCase();
      let sendPayload = payload;
      if (SCHEDULE_WRITE_ACTIONS.has(upperAction)) {
        if (upperAction === 'SET_WEEKDAYS' || upperAction === 'SET_CUSTOM_MODE_NAME') {
          const err = new Error('网页端或 App 排课版本不一致，请刷新页面或更新 App 后再编辑排课');
          err.errorCode = 'SCHEDULE_SCHEMA_MISMATCH';
          this.lastCmdError = err;
          if (!silent) this.toast(err.message);
          return null;
        }
        if (this.isScheduleSchemaLegacy()) {
          const err = new Error('当前设备端 App 版本过旧，请更新 App 后再编辑排课；播控、切音频与文件管理不受影响');
          err.errorCode = 'SCHEDULE_SCHEMA_LEGACY';
          this.lastCmdError = err;
          if (!silent) this.toast(err.message);
          return null;
        }
        sendPayload = Object.assign({}, payload && typeof payload === 'object' ? payload : {}, {
          scheduleSchemaVersion: SCHEDULE_SCHEMA_VERSION_V2
        });
      }
      try {
        const res = await this.transport.sendCommand(action, sendPayload);
        if (this.transportMode === 'MQTT' && !this.deviceOnline) {
          this.deviceOnline = true;
          this._finishInitialProbeWindow();
        }
        this.markSyncedNow();
        return res;
      } catch (e) {
        this.lastCmdError = e;
        if (!silent) {
          const errMsg = String((e && e.message) || '');
          const errCode = String((e && e.errorCode) || '');
          if (errCode === 'SCHEDULE_SCHEMA_MISMATCH') {
            this.toast(errMsg || '网页端或 App 排课版本不一致，请刷新页面或更新 App 后再编辑排课');
          } else if (errMsg.includes('PIN_INVALID') || errMsg.includes('HTTP 401')) {
            this.markLocalAuthFailed('PIN_INVALID');
            this.toast('PIN 码不匹配，请在配对页核对 PIN');
          } else if (errMsg.includes('该目录下暂无直属音视频')) {
            this.toast(errMsg);
          } else {
            this.toast('操作失败：' + (errMsg || '网络异常'));
          }
        } else if (String((e && e.message) || '').includes('PIN_INVALID')) {
          this.markLocalAuthFailed('PIN_INVALID');
        }
        return null;
      }
    },

    isPending(key) {
      return !!this.pending[key];
    },

    async runCmd(key, action, payload, opts) {
      const options = opts || {};
      if (this.pending[key]) return null;
      this.pending[key] = true;
      try {
        this.lastCmdError = null;
        const res = await this.cmd(action, payload, options.silent);
        if (!this.lastCmdError && options.success) this.toast(options.success);
        return res;
      } finally {
        this.pending[key] = false;
      }
    },

    switchTab(nextTab) {
      this.resetBatchSelectionState();
      this.libOpenKey = '';
      const valid = ['player', 'schedules', 'library', 'stats'];
      this.tab = valid.includes(nextTab) ? nextTab : 'player';
      if (this.tab === 'schedules') {
        if (!this.schedModeInitialized) {
          this.schedMode = this.activeScheduleTable();
          this.schedModeInitialized = true;
        }
        if (!this.schedDayFilterInitialized) {
          this.schedDayFilter = this.todayIsoWeekday();
          this.schedDayFilterInitialized = true;
        }
      }
      this.persistActiveTab();
      try { window.scrollTo(0, 0); } catch (_) {}
      this._loadCurrentTabData();
    },

    // ==================== 多孩角色辅助（门禁：roles.length >= 2） ====================

    childRoles() {
      const list = this.status && this.status.roles;
      return Array.isArray(list) ? list : [];
    },

    isMultiRoleEnabled() {
      return this.childRoles().length >= 2;
    },

    roleById(id) {
      const clean = String(id == null ? '' : id);
      if (!clean) return null;
      return this.childRoles().find((r) => r && String(r.id) === clean) || null;
    },

    normalizeRoleIds(ids) {
      if (!Array.isArray(ids)) return [];
      const out = [];
      ids.forEach((raw) => {
        const s = String(raw == null ? '' : raw).trim();
        if (s && !out.includes(s)) out.push(s);
      });
      return out;
    },

    validRolesForIds(ids) {
      return this.normalizeRoleIds(ids).map((id) => this.roleById(id)).filter(Boolean);
    },

    todayRoleMinutesOf(role) {
      const map = (this.status && this.status.todayRoleMinutes) || {};
      const key = role && role.id != null ? String(role.id) : '';
      const value = key ? Number(map[key]) : 0;
      return Number.isFinite(value) ? Math.max(0, Math.round(value)) : 0;
    },

    roleDailyTargetMinutes(role) {
      const n = Math.round(Number(role && role.dailyTargetMinutes) || 0);
      if (n >= 5 && n <= 600) return n;
      if (n > 0) return n;
      return Math.max(5, Number(this.globalDailyTargetMinutes) || Number(this.statsDailyGoalMin) || 60);
    },

    roleTodayProgressPercent(role) {
      const target = Math.max(1, this.roleDailyTargetMinutes(role));
      const minutes = this.todayRoleMinutesOf(role);
      return Math.min(100, Math.round((minutes / target) * 100));
    },

    openRoleTodayStats(role) {
      if (!role) return;
      const id = String(role.id == null ? '' : role.id).trim();
      // 先设角色筛选并尝试本地缓存秒展，再切 Tab，彻底消除首页点孩子发双倍 GET_STATS
      if (id && this.isMultiRoleEnabled() && this.roleById(id)) {
        this.statsRoleFilter = id;
        const cached = this.statsByRole && this.statsByRole[id];
        if (cached) this._applyCachedRoleBundle(id, cached);
      }
      this.switchTab('stats');
    },

    stepRoleBadges(step) {
      return this.validRolesForIds(step && step.roleIds);
    },

    stepRoleBarColors(step) {
      if (!this.isMultiRoleEnabled()) return [];
      const roles = this.stepRoleBadges(step);
      if (!roles.length) return [];
      const toColor = (r) => (r && r.colorHex) || '#6B8E9B';
      if (roles.length <= 4) return roles.map(toColor);
      return roles.slice(0, 3).map(toColor).concat('#9AA5B1');
    },

    /** 多孩模式下未绑定任何有效角色的步骤：展示淡灰色条与「未指定角色」小标签；单孩模式恒为 false */
    stepUnassigned(step) {
      return !!step && this.isMultiRoleEnabled() && this.stepRoleBadges(step).length === 0;
    },

    showStepRoleTip(step) {
      const roles = this.stepRoleBadges(step);
      if (!roles.length) return;
      const names = roles.map((r) => (r && r.name) || '未命名');
      this.toast('听众角色：' + names.join('、'));
    },

    recordValidRoles(rec) {
      return this.validRolesForIds(rec && rec.roleIds);
    },

    roleFilterOptions() {
      const opts = [{ id: 'ALL', label: '全部', colorHex: '' }];
      this.childRoles().forEach((r) => {
        if (r && r.id) opts.push({ id: String(r.id), label: r.name || '未命名', colorHex: r.colorHex || '#6B8E9B' });
      });
      return opts;
    },

    ensureStatsRoleFilterValid() {
      const filter = String(this.statsRoleFilter || 'ALL');
      if (filter === 'ALL') {
        this.statsRoleFilter = 'ALL';
        return;
      }
      if (!this.isMultiRoleEnabled()) {
        this.statsRoleFilter = 'ALL';
        return;
      }
      if (!this.childRoles().some((r) => r && String(r.id) === filter)) {
        this.statsRoleFilter = 'ALL';
      }
    },

    activeStatsRoleId() {
      const filter = String(this.statsRoleFilter || 'ALL');
      if (filter === 'ALL' || !this.isMultiRoleEnabled()) return '';
      return this.roleById(filter) ? filter : '';
    },

    activeStatsRole() {
      const id = this.activeStatsRoleId();
      return id ? this.roleById(id) : null;
    },

    setGlobalDailyTarget(value) {
      const n = Math.round(Number(value));
      if (!Number.isFinite(n) || n < 5 || n > 600) return;
      this.globalDailyTargetMinutes = n;
      this.statsDailyGoalMin = n;
      this.statsDailyGoalDraft = n;
      if (this.status && this.status.settings) {
        this.status.settings.dailyTargetMinutes = n;
        this.status.settings.globalDailyTargetMinutes = n;
      }
    },

    activeStatsDailyTarget() {
      const role = this.activeStatsRole();
      if (role) {
        const roleId = String(role.id);
        const direct = Math.round(Number(role.dailyTargetMinutes) || 0);
        if (direct >= 5 && direct <= 600) return direct;
        const cache = this._statsTargetCache && this._statsTargetCache[roleId];
        if (Number.isFinite(cache) && cache >= 5 && cache <= 600) return Math.round(cache);
        const fromStats = this._statsAppliedFilter === roleId
          ? Math.round(Number(this.stats && this.stats.dailyTargetMinutes) || 0)
          : 0;
        if (fromStats >= 5 && fromStats <= 600) return fromStats;
        if (direct > 0) return direct;
      }
      const globalCandidates = [
        this.globalDailyTargetMinutes,
        this.stats && this.stats.globalDailyTargetMinutes,
        this.statsDailyGoalMin,
        this.status && this.status.settings && this.status.settings.globalDailyTargetMinutes,
        this.status && this.status.settings && this.status.settings.dailyTargetMinutes
      ];
      for (const raw of globalCandidates) {
        const n = Math.round(Number(raw) || 0);
        if (n >= 5 && n <= 600) return n;
      }
      return 60;
    },

    statsTodayTargetLabel() {
      const role = this.activeStatsRole();
      return role ? ((role.name || '角色') + '每日目标') : '全局每日目标';
    },

    statsRoleRequestPayload() {
      const filter = this.statsRoleFilter;
      return filter && filter !== 'ALL' ? { roleId: filter } : {};
    },

    // ==================== 网盘凭证失效主动告警 ====================

    expiredCloudProviders() {
      const health = this.status && this.status.health;
      return health && Array.isArray(health.expiredCloudProviders) ? health.expiredCloudProviders : [];
    },

    hasExpiredCloudProvider() {
      return this.expiredCloudProviders().length > 0;
    },

    expiredCloudAlertText() {
      const names = this.expiredCloudProviders()
        .map((p) => String((p && (p.label || p.provider)) || '').trim())
        .filter(Boolean);
      const who = names.length ? names.join('、') : '网盘';
      return who + '凭证失效，请在播放端 App 重新扫码登录';
    },

    expiredCloudReasonText() {
      return this.expiredCloudProviders()
        .filter((p) => p && p.reason)
        .map((p) => {
          const name = String(p.label || p.provider || '网盘').trim() || '网盘';
          return name + '：' + String(p.reason).trim();
        })
        .join('；');
    },

    cloudServiceLabel() {
      if (this.hasExpiredCloudProvider()) return '凭证失效';
      return this.status && this.status.health && this.status.health.openListAlive ? '运行中' : '未启动';
    },

    cloudServiceStyle() {
      if (this.hasExpiredCloudProvider()) return 'color:var(--danger)';
      return this.status && this.status.health && this.status.health.openListAlive ? 'color:var(--primary)' : 'color:var(--muted)';
    },

    // ==================== 配对状态、双向一键跳转与同网防呆软警告 ====================

    isPaired() {
      return this.transportMode === 'LOCAL' || !!(this.pairForm.d && this.pairForm.k);
    },

    localPinPresent() {
      return !!String((this.pairForm && this.pairForm.pin) || '').trim();
    },

    markLocalAuthSuccess() {
      if (this.transportMode !== 'LOCAL') return;
      if (!this.localPinPresent()) {
        this.localAuthenticated = false;
        this.localAuthError = '';
        return;
      }
      this.localAuthenticated = true;
      this.localAuthError = '';
    },

    markLocalAuthFailed(reason) {
      if (this.transportMode !== 'LOCAL') return;
      this.localAuthenticated = false;
      const raw = String(reason || 'PIN_INVALID');
      this.localAuthError = (raw === 'HTTP_401' || raw === '401' || raw.includes('PIN_INVALID'))
        ? 'PIN_INVALID'
        : raw;
    },

    onPairingPinChanged() {
      this.localAuthenticated = false;
      this.localAuthError = '';
      if (this.transport && this.transport.mode === 'LOCAL' && typeof this.transport.setPin === 'function') {
        this.transport.setPin(this.pairForm && this.pairForm.pin);
      }
    },

    connUiState() {
      return window.XuntingTransport.deriveConnectionUiState(
        this.transportMode,
        this.connPhase,
        this.deviceOnline,
        this.activeNodeLabel,
        this.isPaired(),
        {
          authenticated: this.localAuthenticated === true,
          pinPresent: this.localPinPresent(),
          pinInvalid: this.localAuthError === 'PIN_INVALID'
        },
        {
          browserOnline: this.browserOnline !== false,
          initialProbePending: this.initialProbePending === true
        }
      );
    },

    offlineBannerState() {
      // 居家直连模式永不显示远程离线/断网提示条
      if (this.transportMode === 'LOCAL' || !this.isPaired() || this.switchingHandshake) return '';
      const ui = this.connUiState();
      if (ui.state === 'device_offline') return 'device_offline';
      if (ui.state === 'network_error') {
        return this.browserOnline === false ? 'browser_offline' : 'network_reconnecting';
      }
      return '';
    },

    async recheckDeviceOnline(opts) {
      const silent = !!(opts && opts.silent);
      if (this.recheckingOffline) return false;
      if (this.transportMode !== 'MQTT' || !this.transport) return false;
      if (this.browserOnline === false) {
        if (!silent) this.toast('当前手机网络已断开，恢复后会自动重连');
        return false;
      }
      this.recheckingOffline = true;
      let timer = null;
      try {
        const timeout = new Promise((_, reject) => {
          timer = setTimeout(() => reject(new Error('TIMEOUT')), 6000);
        });
        const probe = Promise.resolve(this.transport.sendCommand('GET_STATUS', null));
        probe.catch(() => {});
        const snap = await Promise.race([probe, timeout]);
        if (snap && typeof snap === 'object') {
          this.deviceOnline = true;
          this._finishInitialProbeWindow();
          this.applyStatusSnapshot(snap);
          this.markSyncedNow();
          this._loadCurrentTabData(true);
          if (!silent) this.toast('播放机已重新上线');
          return true;
        }
        if (!silent) this.toast('播放机仍未响应，请确认设备已开机联网');
        return false;
      } catch (_) {
        if (!silent) this.toast('播放机仍未响应，请确认设备已开机联网');
        return false;
      } finally {
        if (timer) clearTimeout(timer);
        this.recheckingOffline = false;
      }
    },

    retryNetworkConnection() {
      if (this.browserOnline === false) {
        this.toast('当前手机网络已断开，恢复后会自动重连');
        return;
      }
      this.startTransport();
      this.toast('正在重新连接…');
    },

    isControlsDisabled() {
      return this.connUiState().controlsDisabled;
    },

    pairingStateClass() {
      if (this.switchingHandshake) return 'warn';
      const lv = this.connUiState().level;
      if (lv === 'ok') return 'online';
      if (lv === 'warn') return 'warn';
      if (lv === 'error') return 'error';
      return 'offline';
    },

    pairingLabel() {
      if (this.switchingHandshake) return '切换中…';
      return this.connUiState().label;
    },

    maskedAesKey() {
      const k = this.pairForm.k || '';
      if (!k) return '未配置';
      if (k.length < 10) return '已填写';
      return k.slice(0, 4) + '••••' + k.slice(-4) + ' (AES-256)';
    },

    pairingNodeText() {
      if (this.transportMode === 'LOCAL') {
        return this.activeNodeLabel || '局域网直连';
      }
      const node = String(this.activeNodeLabel || '').trim();
      if (node) return node;
      const text = String(this.connText || '').trim();
      return text.replace(/^已连接\s*/, '') || '未连接';
    },

    // ==================== 播放端环境与声音输出（顶栏单行紧凑展示 + 配对弹窗详情） ====================

    _deviceEnvCode() {
      const raw = String((this.status && this.status.deviceEnv) || '').trim().toUpperCase();
      return ['HOME_WIFI', 'OUTSIDE_WIFI', 'CELLULAR', 'WIFI_UNSET', 'OFFLINE'].includes(raw) ? raw : '';
    },

    isDeviceOutside() {
      const env = this._deviceEnvCode();
      return env === 'CELLULAR' || env === 'OUTSIDE_WIFI';
    },

    deviceEnvShort() {
      switch (this._deviceEnvCode()) {
        case 'HOME_WIFI': return '居家 Wi-Fi';
        case 'CELLULAR': return '外出流量';
        case 'OUTSIDE_WIFI': return '外出 Wi-Fi';
        case 'WIFI_UNSET': return '未设居家 Wi-Fi';
        default: return '';
      }
    },

    _truncateDeviceName(name, limit) {
      const text = String(name || '').trim();
      if (!text) return '';
      const max = Number(limit) > 0 ? Number(limit) : 6;
      return text.length > max ? text.slice(0, max) + '…' : text;
    },

    audioOutputShort() {
      const type = String((this.status && this.status.audioOutputType) || '').trim().toUpperCase();
      const shortName = this._truncateDeviceName(this.status && this.status.audioOutputDeviceName, 6);
      const withName = (base) => (shortName ? `${base}(${shortName})` : base);
      switch (type) {
        case 'BLUETOOTH_SPEAKER': return withName('蓝牙音箱');
        case 'BLUETOOTH_HEADPHONES': return withName('蓝牙耳机');
        case 'WIRED_HEADSET': return '有线耳机';
        case 'PHONE_SPEAKER': return '手机外放';
        default: return '';
      }
    },

    /** 播控区下方音箱芯片短标签：蓝牙设备直接展示设备短名，去掉冗余通道前缀 */
    audioOutputChipLabel() {
      const type = String((this.status && this.status.audioOutputType) || '').trim().toUpperCase();
      const rawName = String((this.status && this.status.audioOutputDeviceName) || '').trim();
      if ((type === 'BLUETOOTH_SPEAKER' || type === 'BLUETOOTH_HEADPHONES') && rawName) {
        return this._truncateDeviceName(rawName, 10);
      }
      return this.audioOutputShort() || '设备外放';
    },

    /** 当前公网 MQTT 模式（pool / private）：优先取传输层已规范化的配置 */
    mqttNodeMode() {
      const cfg = this.transport && this.transport.cfg;
      return String((cfg && cfg.m) || this.pairForm.m || '').trim().toLowerCase();
    },

    /** 当前是否运行在已添加到主屏幕的 PWA 独立模式 */
    isStandalonePwa() {
      try {
        const byMedia = typeof window !== 'undefined' &&
          typeof window.matchMedia === 'function' &&
          window.matchMedia('(display-mode: standalone)').matches === true;
        const byIos = typeof window !== 'undefined' &&
          window.navigator &&
          window.navigator.standalone === true;
        return !!(byMedia || byIos);
      } catch (_) {
        return false;
      }
    },

    /** 当前连接模式是否为公共池（排除纯局域网与私有 EMQX） */
    isUsingPublicPoolMode() {
      if (this.transportMode === 'LOCAL') return false;
      const mode = this.mqttNodeMode();
      return mode !== 'private' && (mode === 'pool' || !mode);
    },

    /** 配对弹层底部绿色提示文案：按 PWA 独立模式与公共池状态动态拼接，均不满足时返回空串隐藏整块提示框 */
    pairingFooterTipText() {
      const parts = [];
      if (!this.isStandalonePwa()) {
        parts.push('可添加到手机主屏幕作为独立 App 使用');
      }
      if (this.isUsingPublicPoolMode()) {
        parts.push('公共池仅作个人家用轻量远控，高可用建议自建私有 EMQX。');
      }
      return parts.join('；');
    },

    /** 顶栏通信节点短标签：局域网 / EMQX 国内 / EMQX 国际 / 自建节点，只按节点 ID 映射，不解析节点文案 */
    topbarNodeShort() {
      if (this.transportMode === 'LOCAL') return '局域网';
      // 未配对时公网通道尚未建立，不展示节点
      if (!this.isPaired()) return '';
      return window.XuntingTransport.nodeShortLabel(this.transportMode, this.mqttNodeMode(), this.activeNodeId);
    },

    /** 顶栏跑马灯音频短名：蓝牙设备去掉冗余「蓝牙音箱(…)」外壳，直接滚短设备名 */
    topbarAudioShort() {
      const type = String((this.status && this.status.audioOutputType) || '').trim().toUpperCase();
      const rawName = String((this.status && this.status.audioOutputDeviceName) || '').trim();
      if ((type === 'BLUETOOTH_SPEAKER' || type === 'BLUETOOTH_HEADPHONES') && rawName) {
        return this._truncateDeviceName(rawName, 12);
      }
      return this.audioOutputShort();
    },

    topbarSummaryTail() {
      return [this.topbarAudioShort(), this.topbarNodeShort()].filter(Boolean).join(' · ');
    },

    /** 播控首页顶部眉题：补全当前课表信息（如「已暂停 · 常规 · 早起」） */
    playerEyebrowText() {
      const parts = [this.tempPauseActive() ? '临时暂停中' : (this.status && this.status.playing ? '正在播放' : '已暂停')];
      const schedName = String((this.status && this.status.activeScheduleName) || '').trim();
      if (schedName) {
        let modeName = '';
        if (this.isHolidayModeActive()) {
          modeName = '假期';
        } else if (this.status && this.status.nextTrigger && this.status.nextTrigger.label) {
          modeName = String(this.status.nextTrigger.label).trim();
        } else {
          modeName = '常规';
        }
        if (modeName && schedName.indexOf(modeName) === -1) {
          parts.push(modeName);
        }
        parts.push(schedName);
      }
      if (this.status && this.status.softStopPendingFinish) {
        parts.push('本首播完即停');
      }
      return parts.join(' · ');
    },

    /** 计算下一场与当前本地日历的天数差（0=当天，1=明天，>=2=多天后） */
    nextTriggerDayOffset(epochSec) {
      const ep = Number(epochSec) || 0;
      if (ep <= 0) return 0;
      const now = new Date(Number(this.clockMinuteTick) || Date.now());
      const target = new Date(ep * 1000);
      const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
      const targetStart = new Date(target.getFullYear(), target.getMonth(), target.getDate()).getTime();
      return Math.round((targetStart - todayStart) / 86400000);
    },

    /** 共用跨天日期前缀 helper（明天 / 后天 / MM-DD；当天返回空串） */
    nextTriggerDayLabel(epochSec) {
      const ep = Number(epochSec) || 0;
      if (ep <= 0) return '';
      const dayOffset = this.nextTriggerDayOffset(ep);
      if (dayOffset === 1) return '明天';
      if (dayOffset === 2) return '后天';
      if (dayOffset >= 3) {
        const d = new Date(ep * 1000);
        const mm = String(d.getMonth() + 1).padStart(2, '0');
        const dd = String(d.getDate()).padStart(2, '0');
        return mm + '-' + dd;
      }
      return '';
    },

    /** 共用精确到分钟的时长格式化 helper（双端口径完全一致） */
    formatCountdownDuration(diffSec) {
      const sec = Math.floor(Number(diffSec) || 0);
      if (sec <= 0) return '';
      if (sec < 60) return '即将开始';
      const totalMin = Math.floor(sec / 60);
      if (totalMin < 60) return totalMin + '分钟';
      const totalHours = Math.floor(totalMin / 60);
      const remMin = totalMin % 60;
      if (totalHours >= 24) {
        const days = Math.floor(totalHours / 24);
        const remH = totalHours % 24;
        return remH > 0 ? (days + '天' + remH + '小时') : (days + '天');
      }
      return remMin > 0 ? (totalHours + '小时' + remMin + '分') : (totalHours + '小时');
    },

    /** 「下一场预告」相对倒计时（统一纯粹「还有 + 精确时长」，<60s 为「即将开始」） */
    nextTriggerCountdownText() {
      const now = Number(this.clockMinuteTick) || Date.now();
      const epochSec = Number(this.status && this.status.nextTrigger && this.status.nextTrigger.epochSec) || 0;
      if (epochSec <= 0) return '';
      const diffSec = Math.floor((epochSec * 1000 - now) / 1000);
      const dur = this.formatCountdownDuration(diffSec);
      if (!dur || dur === '即将开始') return dur;
      return '还有 ' + dur;
    },

    /** 播控页单行「下一场预告」时间文字（当天 HH:mm，跨天 明天/后天/MM-DD HH:mm） */
    playerNextTriggerTimeText() {
      const nt = this.status && this.status.nextTrigger;
      const epochSec = Number(nt && nt.epochSec) || 0;
      if (epochSec <= 0) return '--:--';
      const hhmm = this.formatEpochTime(epochSec);
      const prefix = this.nextTriggerDayLabel(epochSec);
      return prefix ? (prefix + ' ' + hhmm) : hhmm;
    },

    /** 播控页单行「下一场预告」右侧摘要（时段名 · 还有 X小时Y分） */
    playerNextTriggerSummaryText() {
      const nt = this.status && this.status.nextTrigger;
      if (!nt) return '';
      const name = String(nt.scheduleName || '').trim();
      const countdown = this.nextTriggerCountdownText();
      return [name, countdown].filter(Boolean).join(' · ');
    },

    /** 真实离线统计字段校验（仅 cachedReady 为有效 X/Y 且分母 > 0 时返回） */
    nextTriggerOfflineBadge() {
      const raw = String((this.status && this.status.nextTrigger && this.status.nextTrigger.cachedReady) || '').trim();
      const m = /^(\d+)\/(\d+)$/.exec(raw);
      if (!m || Number(m[2]) <= 0) return '';
      return raw;
    },

    /** 计划页 Hero 第 3 行左侧倒计时文案（跨天前置日期并以 · 分隔） */
    scheduleHeroSubText() {
      if (this.isSchedulePaused()) return '手动点播不受影响';
      const nt = this.status && this.status.nextTrigger;
      if (!nt || !nt.epochSec) return '暂无下一场排期';
      const cd = this.nextTriggerCountdownText() || '即将开始';
      const prefix = this.nextTriggerDayLabel(nt.epochSec);
      return prefix ? (prefix + ' · ' + cd) : cd;
    },

    /** 判断时间槽是否为下一场触发时段（用于时间线呼吸高亮） */
    isNextSlot(slot) {
      if (!slot || this.isSchedulePaused()) return false;
      const nt = this.status && this.status.nextTrigger;
      if (!nt || nt.scheduleId == null) return false;
      return Number(nt.scheduleId) === Number(slot.id);
    },

    /** 格式化总存储 GB（整数去 .0，否则保留 1 位小数） */
    formatStorageTotalGb(gb) {
      const n = Math.round((Number(gb) || 0) * 10) / 10;
      if (n <= 0) return '0';
      return Number.isInteger(n) ? String(n) : n.toFixed(1);
    },

    /** 体检卡电量百分比（四舍五入为整数） */
    healthBatteryPct() {
      const h = (this.status && this.status.health) || {};
      return Math.round(Number(h.batteryPct) || 0);
    },

    /** 体检卡电池温度（四舍五入为整数 ℃） */
    healthBatteryTempC() {
      const h = (this.status && this.status.health) || {};
      return Math.round(Number(h.batteryTempC) || 0);
    },

    /** 体检卡展开态第二行：纯净三态充电状态 */
    healthChargingLabel() {
      const h = (this.status && this.status.health) || {};
      const pct = this.healthBatteryPct();
      if (h.charging && pct >= 100) return '已充满';
      if (h.charging) return '充电中';
      return '未充电';
    },

    /** 体检异常判定（严格对齐 Android SettingsScreen.kt 口径） */
    healthFlags() {
      const h = (this.status && this.status.health) || {};
      const pct = this.healthBatteryPct();
      const tempRaw = Number(h.batteryTempC) || 0;
      const freeGb = Number(h.freeStorageGb) || 0;
      return {
        lowBattery: pct >= 1 && pct <= 15 && !h.charging,
        highTemp: tempRaw >= 42,
        lowStorage: freeGb > 0 && freeGb < 1,
        expiredCloud: this.hasExpiredCloudProvider()
      };
    },

    /** 体检卡头部主标题（优先级与 Android 设置页一致） */
    healthHeadline() {
      const f = this.healthFlags();
      if (f.expiredCloud) return '网盘服务需留意';
      if (f.lowStorage) return '播放端存储紧张';
      if (f.highTemp) return '播放端温度偏高';
      if (f.lowBattery) return '播放端电量偏低';
      return '播放端体检正常';
    },

    healthHeadlineStyle() {
      const f = this.healthFlags();
      if (f.expiredCloud || f.lowStorage || f.highTemp) return 'color:var(--danger)';
      if (f.lowBattery) return 'color:var(--amber)';
      return '';
    },

    healthBatteryStyle() {
      const f = this.healthFlags();
      if (f.highTemp) return 'color:var(--danger)';
      if (f.lowBattery) return 'color:var(--amber)';
      return '';
    },

    healthHasBatteryTemp() {
      return (Number(((this.status && this.status.health) || {}).batteryTempC) || 0) > 0;
    },

    healthBatteryPctStyle() {
      return this.healthFlags().lowBattery ? 'color:var(--amber)' : '';
    },

    healthTempStyle() {
      return this.healthFlags().highTemp ? 'color:var(--danger)' : '';
    },

    healthBatterySubText() {
      const chg = this.healthChargingLabel();
      return this.healthHasBatteryTemp() ? (chg + ' · ' + this.healthBatteryTempC() + '°C') : chg;
    },

    healthStorageStyle() {
      const f = this.healthFlags();
      if (f.lowStorage) return 'color:var(--danger)';
      return '';
    },

    /** 播控首页底部设备体检精简摘要（区分已充满/充电中，未充电不拼防截断） */
    healthSummaryLine() {
      const h = (this.status && this.status.health) || {};
      const pct = this.healthBatteryPct();
      const temp = this.healthBatteryTempC();
      const free = h.freeStorageGb || 0;
      const chg = h.charging ? (pct >= 100 ? ' · 已充满' : ' · 充电中') : '';
      const cloud = this.hasExpiredCloudProvider() ? '网盘异常' : (h.openListAlive ? '网盘正常' : '网盘未启');
      return '电量 ' + pct + '% · ' + temp + '℃' + chg + ' · 剩 ' + free + 'GB · ' + cloud;
    },

    hasDeviceSummary() {
      if (this.switchingHandshake) return false;
      const ui = this.connUiState();
      if (ui.level !== 'ok' || ui.controlsDisabled) return false;
      return !!(this.deviceEnvShort() || this.audioOutputShort());
    },

    deviceEnvDetailText() {
      const env = this._deviceEnvCode();
      const parts = [];
      const ssid = String((this.status && this.status.currentWifiSsid) || '').trim();
      const subnet = String((this.status && this.status.currentSubnet) || '').trim();
      if (ssid) parts.push(ssid);
      if (subnet) parts.push(subnet);
      const detail = parts.length ? ` (${parts.join(' / ')})` : '';
      switch (env) {
        case 'HOME_WIFI': return '居家 Wi-Fi' + detail;
        case 'OUTSIDE_WIFI': return '外出 · 外部Wi-Fi' + detail;
        case 'CELLULAR': return '外出 · 移动网络';
        case 'WIFI_UNSET': return 'Wi-Fi · 未设居家' + detail;
        case 'OFFLINE': return '未联网';
        default: return '未上报';
      }
    },

    audioOutputDetailText() {
      const type = String((this.status && this.status.audioOutputType) || '').trim().toUpperCase();
      const deviceName = String((this.status && this.status.audioOutputDeviceName) || '').trim();
      const withName = (base) => (deviceName ? `${base} · ${deviceName}` : base);
      switch (type) {
        case 'BLUETOOTH_SPEAKER': return withName('蓝牙音箱');
        case 'BLUETOOTH_HEADPHONES': return withName('蓝牙耳机');
        case 'WIRED_HEADSET': return '有线耳机';
        case 'PHONE_SPEAKER': return '手机外放';
        default: {
          const label = String((this.status && this.status.audioOutputLabel) || '').trim();
          if (label) return deviceName ? `${label} · ${deviceName}` : label;
          return '未上报';
        }
      }
    },

    canSetCurrentNetworkAsHome() {
      const env = this._deviceEnvCode();
      if (!['HOME_WIFI', 'OUTSIDE_WIFI', 'WIFI_UNSET'].includes(env)) return false;
      const ui = this.connUiState();
      return ui.level === 'ok' && !ui.controlsDisabled && !!this.transport;
    },

    async setCurrentNetworkAsHome() {
      if (this.pending.setHomeNet) return null;
      if (!this.canSetCurrentNetworkAsHome()) {
        this.toast('播放端当前未连接 Wi-Fi，无法设为居家网络');
        return null;
      }
      this.pending.setHomeNet = true;
      try {
        this.lastCmdError = null;
        const wasConfigured = !!this.status.isHomeNetworkConfigured;
        const data = await this.cmd('SET_CURRENT_NETWORK_AS_HOME', {}, true);
        if (!data || this.lastCmdError) {
          const msg = (this.lastCmdError && this.lastCmdError.message) || '设为居家网络失败';
          this.toast(msg);
          return null;
        }
        const patch = Object.assign({}, data);
        if (typeof patch.isHomeNetworkConfigured !== 'boolean') patch.isHomeNetworkConfigured = true;
        this.status = Object.assign({}, this.status, patch);
        this.toast(wasConfigured ? '已更新居家网络' : '已将当前 Wi-Fi 设为居家网络');
        // 后台静默拉取一次最新快照，失败不影响已合并结果
        if (this.transport && typeof this.transport.sendCommand === 'function') {
          this.transport.sendCommand('GET_STATUS', null)
            .then((snap) => { if (snap) this.applyStatusSnapshot(snap); })
            .catch(() => {});
        }
        return patch;
      } finally {
        this.pending.setHomeNet = false;
      }
    },

    /** 顶部「外出模式 / 居家模式」胶囊点击入口：已激活一侧不重复跳转，共用同一套安全切换逻辑 */
    async switchTopMode(target) {
      this.resetBatchSelectionState();
      if (target === 'away') {
        if (this.transportMode === 'MQTT') return;
        this.invalidateDirCache('all');
        await this.switchBackToRemote();
        return;
      }
      if (target === 'home') {
        if (this.transportMode === 'LOCAL') return;
        this.invalidateDirCache('all');
        await this.requestSwitchToLan();
      }
    },

    /** 构造「外出 → 居家」跳转地址：裸局域网地址且已配对时附加完整 #cfg= 配对凭据 */
    _buildLanSwitchTargetUrl(rawLanUrl) {
      const raw = String(rawLanUrl || '').trim();
      if (!raw) return '';
      if (raw.includes('#cfg=')) return raw;
      const baseNoHash = raw.split('#')[0].trim();
      const cleanLan = baseNoHash.replace(/\/+$/, '');
      const cfg = this.pairForm || {};
      if (cfg.d && cfg.k) {
        const pubUrl = this.savedRemoteUrl || cfg.pub ||
          (typeof window !== 'undefined' && window.location && window.location.protocol === 'https:' ? window.location.origin : '');
        const hash = window.XuntingTransport.encodePairingHash({
          ...cfg,
          lan: cleanLan || cfg.lan || '',
          pub: pubUrl
        });
        if (hash) return baseNoHash + hash;
      }
      return raw;
    },

    /** 远程控制 -> 局域网直连：按网络/协议策略决定跳过被 Mixed Content 拦截的探活或保留原有同网校验 */
    async requestSwitchToLan() {
      if (this.lanSwitchChecking) return;
      const rawTargetUrl = String(this.savedLanUrl || this.pairForm.lan || '').trim();
      if (!rawTargetUrl) {
        this.toast('尚未获取到播放端局域网地址，请确认播放端已开启局域网服务并连接过一次远程');
        if (!this.pairingOpen && !this.isPaired()) this.openPairing();
        return;
      }
      const targetUrl = this._buildLanSwitchTargetUrl(rawTargetUrl);
      const connection = (typeof navigator !== 'undefined' && navigator && navigator.connection) || null;
      const strategy = window.XuntingTransport.decideLanSwitchStrategy({
        currentProtocol: (typeof window !== 'undefined' && window.location && window.location.protocol) || '',
        targetUrl,
        connectionType: (connection && connection.type) || ''
      });
      this.lanSwitchChecking = true;
      try {
        if (strategy && strategy.action === 'confirm' && strategy.kind === 'CELLULAR') {
          // 明确处于移动蜂窝网络：不发起探活，直接弹出移动数据二次确认
          this.finishModeSwitching();
          this.lanSwitchConfirm = {
            open: true,
            kind: 'CELLULAR',
            targetUrl
          };
          return;
        }
        // 点击/触发后立即按目标模式展示轻量过渡遮罩并写入切换标记
        this.beginModeSwitch('local');
        if (strategy && strategy.action === 'direct') {
          // HTTPS -> HTTP 私有局域网：跳过会被 Mixed Content / PNA 拦截的后台 fetch 探活，直接整页跳转
          window.location.href = this.withModeTargetQuery(targetUrl, 'local', 'remote');
          return;
        }
        const clientIp = await window.XuntingTransport.fetchClientPublicIp(2000);
        const devicePublicIp = (this.status && this.status.health && this.status.health.publicIp) || '';
        const verdict = window.XuntingTransport.evaluateLanSwitchCheck(clientIp, devicePublicIp);
        if (verdict === 'MATCH') {
          this.beginModeSwitch('local');
          window.location.href = this.withModeTargetQuery(targetUrl, 'local', 'remote');
          return;
        }
        // 需要用户确认时先收起过渡遮罩，交给确认弹窗（确认后再进入切换遮罩）
        this.finishModeSwitching();
        this.lanSwitchConfirm = {
          open: true,
          kind: verdict,
          targetUrl
        };
      } finally {
        this.lanSwitchChecking = false;
      }
    },

    cancelLanSwitchConfirm() {
      this.lanSwitchConfirm = { open: false, kind: '', targetUrl: '' };
      if (this.modeSwitchingMask && !this.switchingHandshake) {
        this.finishModeSwitching();
      }
    },

    confirmLanSwitch() {
      const targetUrl = this.lanSwitchConfirm && this.lanSwitchConfirm.targetUrl;
      this.lanSwitchConfirm = { open: false, kind: '', targetUrl: '' };
      if (targetUrl) {
        this.beginModeSwitch('local');
        window.location.href = this.withModeTargetQuery(targetUrl, 'local', 'remote');
      }
    },

    /** 局域网直连 -> 切回远程控制：先实时核对 /api/info 新鲜度，绝不携带过期 LAN 缓存跳远端 */
    async switchBackToRemote() {
      const remoteBase = this.remoteSwitchTargetUrl();
      if (!remoteBase) {
        this.toast('尚未配置公网控制页地址，请先在播放端「远程控制」填写公网地址，或通过公网地址扫码一次后自动记忆');
        this.openPairing();
        this.pairingFormExpanded = true;
        return;
      }
      const info = await window.XuntingTransport.fetchLocalInfo();
      const hasInfo = !!(info && info.mode === 'LOCAL_FALLBACK');
      let cacheCleared = false;
      if (hasInfo) {
        if (!this.pairForm.d && info.deviceId) this.pairForm.d = String(info.deviceId).trim();
        cacheCleared = this.applyLocalInfoMetadata(info);
        if (cacheCleared) {
          const lanFromServer = info.lanUrl || window.location.origin || '';
          const remoteFromServer = window.XuntingTransport.normalizeRemoteUrl(info.remoteUrl || info.publicWebUrl);
          if (lanFromServer) this.pairForm.lan = lanFromServer;
          if (remoteFromServer) this.pairForm.pub = remoteFromServer;
          window.XuntingTransport.saveConfig(this.pairForm);
        }
      }
      const infoMode = hasInfo ? (info.mqttMode === 'private' ? 'private' : 'pool') : '';
      const infoRev = hasInfo ? String(info.pairingRevision || '').trim() : '';
      const cacheRev = String(this.pairForm.rev || '').trim();
      const privateWssOk = this.pairForm.m !== 'private' ||
        !!window.XuntingTransport.parsePrivateWssUrl(this.pairForm.wss);
      const cacheFresh = hasInfo && !cacheCleared && !!infoRev && !!this.pairForm.d && !!this.pairForm.k &&
        this.pairForm.m === infoMode && cacheRev === infoRev && privateWssOk;
      if (cacheFresh) {
        this._navigateToRemoteWithConfig(remoteBase, this.pairForm);
        return;
      }
      // 缓存为空或已过期：优先用本地保存的 PIN（或设备免 PIN）静默拉取设备最新权威快照
      const storedPin = String(this.pairForm.pin || '').trim();
      const pinNotRequired = hasInfo && info.pinRequired === false;
      if (storedPin || pinNotRequired) {
        const applied = await this._tryFetchAndApplyLocalPairing(storedPin, remoteBase);
        if (applied.ok) {
          this._navigateToRemoteWithConfig(applied.remoteBase || remoteBase, this.pairForm);
          return;
        }
      }
      // 本地无 PIN 且本次会话由远端切来：直接打开远端页，不携带任何 #cfg，沿用远端 origin 自己的私有配置
      if (!storedPin && this.isLanFromRemoteSession()) {
        this.beginModeSwitch('remote');
        window.location.href = this.withModeTargetQuery(remoteBase + '/', 'remote');
        return;
      }
      // 否则弹 PIN 校验（弹窗保留「直接打开外出页」次要出口，同样不带 #cfg）
      this.remotePinPrompt = {
        open: true,
        pin: storedPin,
        error: '',
        busy: false,
        remoteBase
      };
    },

    cancelRemotePinPrompt() {
      this.remotePinPrompt = { open: false, pin: '', error: '', busy: false, remoteBase: '', purpose: 'remote' };
    },

    // ==================== 分享连接到其他设备（有什么分享什么） ====================

    canShowShareEntry() {
      const hasLan = !!(this.savedLanUrl || (this.pairForm && this.pairForm.lan));
      return !!(this.isPaired() || hasLan);
    },

    _currentShareLanUrl() {
      const direct = String(this.savedLanUrl || (this.pairForm && this.pairForm.lan) || '').trim();
      if (direct) return direct;
      if (this.transportMode === 'LOCAL' && typeof window !== 'undefined' && window.location && window.location.origin) {
        return window.location.origin;
      }
      return '';
    },

    _presentShareModal(forceLanOnly) {
      const cfg = Object.assign({}, this.pairForm || {});
      const lanUrl = this._currentShareLanUrl();
      const remoteBase = this.remoteSwitchTargetUrl();
      const bundle = window.XuntingTransport.buildSharePairingBundle(cfg, {
        remoteBase,
        lanUrl,
        forceLanOnly: !!forceLanOnly
      });
      if (!bundle || !bundle.ok) {
        this.toast((bundle && bundle.error) || '暂无可分享的连接信息');
        return false;
      }
      let svg = '';
      if (typeof window !== 'undefined' && window.XuntingQrEncoder && typeof window.XuntingQrEncoder.renderQrSvg === 'function') {
        try {
          svg = window.XuntingQrEncoder.renderQrSvg(bundle.shareUrl, { quietZone: 4 });
        } catch (_) {
          svg = '';
        }
      }
      this.shareBundle = bundle;
      this.shareQrSvg = svg;
      this.shareOpen = true;
      return true;
    },

    async openSharePairing() {
      if (this.shareBusy) return;
      this.shareBusy = true;
      try {
        const cfg = this.pairForm || {};
        const hasValidRemote = Boolean(
          cfg.d && cfg.k &&
          (cfg.m !== 'private' || window.XuntingTransport.parsePrivateWssUrl(cfg.wss))
        );
        // 居家直连模式下若本地尚未缓存远程密钥：先复用已存 PIN（或免 PIN）向播放机拉取，不直接报错拦截
        if (this.transportMode === 'LOCAL' && !hasValidRemote) {
          const remoteBase = this.remoteSwitchTargetUrl();
          const info = await window.XuntingTransport.fetchLocalInfo();
          const hasInfo = !!(info && info.mode === 'LOCAL_FALLBACK');
          const storedPin = String(cfg.pin || '').trim();
          const pinNotRequired = hasInfo && info.pinRequired === false;
          if (hasInfo && (storedPin || pinNotRequired)) {
            const res = await this._tryFetchAndApplyLocalPairing(storedPin, remoteBase);
            if (res && res.ok) {
              this._presentShareModal(false);
              return;
            }
            if (res && res.error === 'PIN_INVALID') {
              this.remotePinPrompt = {
                open: true,
                pin: storedPin,
                error: 'PIN 码不正确，也可选择仅分享局域网地址',
                busy: false,
                remoteBase,
                purpose: 'share'
              };
              return;
            }
            // 其他情况（如设备未启用远程控制或网络波动）：自动降级为纯局域网直连分享
            this._presentShareModal(true);
            return;
          }
          if (hasInfo && info.pinRequired !== false && !storedPin) {
            this.remotePinPrompt = {
              open: true,
              pin: '',
              error: '',
              busy: false,
              remoteBase,
              purpose: 'share'
            };
            return;
          }
          this._presentShareModal(true);
          return;
        }
        this._presentShareModal(false);
      } finally {
        this.shareBusy = false;
      }
    },

    closeSharePairing() {
      this.shareOpen = false;
    },

    async copyShareText(text, successMsg) {
      const value = String(text || '');
      if (!value) {
        this.toast('当前没有可复制的内容');
        return false;
      }
      try {
        if (typeof navigator !== 'undefined' && navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
          await navigator.clipboard.writeText(value);
          this.toast(successMsg);
          return true;
        }
      } catch (_) {}
      try {
        if (typeof document !== 'undefined' && document.createElement && document.body) {
          const ta = document.createElement('textarea');
          ta.value = value;
          ta.setAttribute('readonly', 'readonly');
          ta.style.position = 'fixed';
          ta.style.opacity = '0';
          ta.style.left = '-9999px';
          document.body.appendChild(ta);
          ta.select();
          const ok = typeof document.execCommand === 'function' ? document.execCommand('copy') : false;
          document.body.removeChild(ta);
          if (ok) {
            this.toast(successMsg);
            return true;
          }
        }
      } catch (_) {}
      this.toast('复制失败，请长按链接手动复制');
      return false;
    },

    async copyShareUrl() {
      return this.copyShareText(this.shareBundle && this.shareBundle.shareUrl, '直连链接已复制');
    },

    async copyShareJson() {
      if (!this.shareBundle || !this.shareBundle.canCopyJson) return false;
      return this.copyShareText(this.shareBundle.shareJson, '配置信息已复制');
    },

    /**
     * 「切回外出」的目标公网地址：已记忆地址 > 配对表单地址 > 内置默认地址。
     * 未手动填写、或配对 / 缓存被清除时都会自动落到内置默认公网地址，不会停留在局域网页。
     */
    remoteSwitchTargetUrl() {
      return window.XuntingTransport.resolveRemoteUrl(this.savedRemoteUrl, this.pairForm.pub);
    },

    /**
     * 记住播放端上报的当前生效公网地址（/api/info、/api/pairing、状态推送同源），
     * 保证居家模式下随时能一键切回外出；局域网地址不会被当作公网地址记忆。
     */
    applyReportedRemoteUrl(rawUrl) {
      const clean = window.XuntingTransport.normalizeRemoteUrl(rawUrl);
      if (!clean) return '';
      if (this.savedRemoteUrl !== clean || this.pairForm.pub !== clean) {
        this.pairForm.pub = clean;
        this.savedRemoteUrl = window.XuntingTransport.saveRemoteUrl(clean) || clean;
      }
      return clean;
    },

    skipRemotePinAndOpen() {
      const isShare = !!(this.remotePinPrompt && this.remotePinPrompt.purpose === 'share');
      const remoteBase = (this.remotePinPrompt && this.remotePinPrompt.remoteBase) || this.remoteSwitchTargetUrl();
      this.cancelRemotePinPrompt();
      if (isShare) {
        // 跳过 PIN 时不拦截，自动降级为纯局域网直连分享（情况 C）
        this._presentShareModal(true);
        return;
      }
      if (!remoteBase) {
        this.toast('尚未配置公网控制页地址，请先在播放端「远程控制」填写公网地址，或通过公网地址扫码一次后自动记忆');
        this.openPairing();
        this.pairingFormExpanded = true;
        return;
      }
      this.beginModeSwitch('remote');
      window.location.href = this.withModeTargetQuery(remoteBase + '/', 'remote');
    },

    async submitRemotePinPrompt() {
      if (!this.remotePinPrompt || this.remotePinPrompt.busy) return;
      const isShare = this.remotePinPrompt.purpose === 'share';
      const pin = String(this.remotePinPrompt.pin || '').trim();
      if (!pin) {
        this.remotePinPrompt.error = '请输入远程控制 PIN 码';
        return;
      }
      this.remotePinPrompt.busy = true;
      this.remotePinPrompt.error = '';
      try {
        const res = await this._tryFetchAndApplyLocalPairing(pin, this.remotePinPrompt.remoteBase);
        if (!res.ok) {
          if (isShare && res.error !== 'PIN_INVALID') {
            this.cancelRemotePinPrompt();
            this._presentShareModal(true);
            return;
          }
          this.remotePinPrompt.error = res.error === 'PIN_INVALID'
            ? 'PIN 码不正确，请在播放端「系统设置 → 远程控制」查看'
            : (res.error && res.error !== 'PAIRING_FETCH_FAILED' && res.error !== 'PAIRING_PARSE_FAILED'
              ? res.error
              : '无法从播放端获取配对信息，请稍后重试');
          return;
        }
        const targetBase = res.remoteBase || this.remotePinPrompt.remoteBase;
        this.cancelRemotePinPrompt();
        if (isShare) {
          this._presentShareModal(false);
          return;
        }
        this._navigateToRemoteWithConfig(targetBase, this.pairForm);
      } finally {
        if (this.remotePinPrompt) this.remotePinPrompt.busy = false;
      }
    },

    async _tryFetchAndApplyLocalPairing(pin, fallbackRemoteBase) {
      const res = await window.XuntingTransport.fetchLocalPairing(pin);
      if (!res || !res.ok || !res.pairingUrl) {
        return { ok: false, error: (res && res.error) || 'PAIRING_FETCH_FAILED' };
      }
      try {
        const parsed = window.XuntingTransport.parsePairingInput(res.pairingUrl);
        const lanFromServer = res.lanUrl || this.savedLanUrl || window.location.origin || '';
        // 局域网地址不得当作公网地址：播放端未上报有效公网地址时沿用本次切换的目标地址
        const remoteFromServer = window.XuntingTransport.normalizeRemoteUrl(res.remoteUrl || parsed.pub) ||
          window.XuntingTransport.normalizeRemoteUrl(fallbackRemoteBase);
        const incoming = window.XuntingTransport.normalizeConfig({
          ...parsed,
          rev: String(res.pairingRevision || parsed.rev || '').trim(),
          pin: pin || parsed.pin,
          lan: lanFromServer || parsed.lan,
          pub: remoteFromServer || parsed.pub
        });
        const merged = window.XuntingTransport.mergePairingConfig(this.pairForm, incoming);
        if (!merged.ok) return { ok: false, error: merged.error || 'PAIRING_PARSE_FAILED' };
        this.pairForm = merged.cfg;
        window.XuntingTransport.saveConfig(this.pairForm);
        if (this.pairForm.lan) this.savedLanUrl = window.XuntingTransport.saveLanUrl(this.pairForm.lan);
        if (this.pairForm.pub) this.savedRemoteUrl = window.XuntingTransport.saveRemoteUrl(this.pairForm.pub);
        return { ok: true, remoteBase: remoteFromServer || fallbackRemoteBase };
      } catch (err) {
        return { ok: false, error: (err && err.message) || 'PAIRING_PARSE_FAILED' };
      }
    },

    _navigateToRemoteWithConfig(remoteBase, cfg) {
      const cleanBase = String(remoteBase || '').trim().replace(/\/+$/, '');
      if (!cleanBase) return;
      const remoteUrl = cleanBase + '/';
      let targetUrl = this.withModeTargetQuery(remoteUrl, 'remote');
      if (cfg && cfg.d && cfg.k) {
        const cfgWithAddresses = {
          ...cfg,
          lan: this.savedLanUrl || cfg.lan || window.location.origin,
          pub: cleanBase
        };
        const hash = window.XuntingTransport.encodePairingHash(cfgWithAddresses);
        if (!hash) {
          this.toast('配对配置不完整（私有模式缺少有效 WSS 地址），已阻止跳转');
          return;
        }
        targetUrl = this.withModeTargetQuery(remoteUrl + hash, 'remote');
      }
      this.beginModeSwitch('remote');
      window.location.href = targetUrl;
    },

    openPairing() {
      this.resetBatchSelectionState();
      this.pairingOpen = true;
      if (this.connPhase === 'auth_error' || this.connPhase === 'key_error' || this.connPhase === 'crypto_unavailable' || this.connPhase === 'error') {
        this.pairingCheckError = this.connText;
      } else if (this.connPhase === 'connected') {
        this.pairingCheckError = '';
      } else if (this.transport && this.transport.lastDisconnectDetail) {
        this.pairingCheckError = this.transport.lastDisconnectDetail;
      }
      const lv = this.connUiState().level;
      if (!this.isPaired() || lv === 'error' || lv === 'offline' ||
          (this.transportMode === 'LOCAL' && !this.localAuthenticated)) {
        this.pairingFormExpanded = true;
      }
    },

    closePairing() {
      this.stopQrScan();
      this.pairingOpen = false;
      this.pairingFormExpanded = false;
    },

    async checkPairingConnection() {
      if (this.checkingPairing) return;
      if (!this.transport) {
        this.pairingCheckError = '尚未配对，请先扫码或填写连接参数';
        this.toast(this.pairingCheckError);
        return;
      }
      if (typeof this.transport.isConnecting === 'function' && this.transport.isConnecting()) {
        this.pairingCheckError = '节点正在握手连接中，请等待连接完成（不中断当前握手）';
        this.toast(this.pairingCheckError);
        return;
      }
      if (typeof this.transport.isConnected === 'function' && !this.transport.isConnected()) {
        this.pairingCheckError = this.transport.lastDisconnectDetail || this.connText || '尚未连接到远程节点';
        this.toast('尚未连通：' + this.pairingCheckError);
        return;
      }
      this.checkingPairing = true;
      this.pairingCheckError = '';
      if (this.transportMode === 'LOCAL' && this.transport && typeof this.transport.setPin === 'function') {
        this.transport.setPin(this.pairForm && this.pairForm.pin);
      }
      let timer = null;
      try {
        const timeout = new Promise((_, reject) => {
          timer = setTimeout(() => reject(new Error('检测超时（8 秒无响应）')), 8000);
        });
        const probe = this.transport.sendCommand('GET_SCHEDULE_STATE', {});
        probe.catch(() => {});
        const res = await Promise.race([probe, timeout]);
        this.applyScheduleSnapshot(res, false);
        if (this.transportMode === 'LOCAL') this.markLocalAuthSuccess();
        this.toast('连接正常：设备已响应');
      } catch (e) {
        const rawMsg = String((e && e.message) || '检测失败');
        if (this.transportMode === 'LOCAL' && (rawMsg.includes('PIN_INVALID') || rawMsg.includes('HTTP 401'))) {
          this.markLocalAuthFailed('PIN_INVALID');
          this.pairingCheckError = 'PIN_INVALID：PIN 码不正确，请在播放端「系统设置 → 远程控制」查看';
          this.toast('连接检测失败：PIN 码不正确，请检查 PIN');
        } else {
          this.pairingCheckError = rawMsg;
          this.toast('连接检测失败：' + this.pairingCheckError);
        }
      } finally {
        if (timer) clearTimeout(timer);
        this.checkingPairing = false;
      }
    },

    // ==================== Tab 2: 排课（三模式） ====================

    async loadScheduleState() {
      const d = await this.cmd('GET_SCHEDULE_STATE', {}, true);
      if (d) this.applyScheduleSnapshot(d, false);
    },

    /**
     * 应用统一排课快照（GET_SCHEDULE_STATE 与 SSE/MQTT schedules 同构）。
     * 推送更新只做只读渲染，绝不回发写指令。
     */
    applyScheduleSnapshot(d, fromPush, fromCache) {
      if (!d) return;
      const ver = this._evaluateIncomingVersion('schedules', d);
      if (!ver.accept) return;
      const curRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      this._lastScheduleAtMs = Date.now();
      if (this._scheduleFallbackTimer && (fromPush || curRev > (this._scheduleFallbackBaseRev || 0))) {
        this._clearScheduleFallbackTimer();
      }
      if (!fromCache) {
        this._receivedLiveSnapshot = true;
        if (Number(d.scheduleSchemaVersion) > 0) {
          this.deviceScheduleSchemaVersion = Math.max(
            Number(this.deviceScheduleSchemaVersion) || 0,
            Number(d.scheduleSchemaVersion)
          );
        }
      }
      d.plans = d.plans || [];
      d.slots = d.slots || [];
      d.folders = d.folders || [];
      if (typeof d.customModeName === 'string') {
        this.customModeName = d.customModeName.trim().slice(0, 8) || '自定义';
      }
      d.customModeName = this.customModeName;
      if (this.status) this.status.customModeName = this.customModeName;

      const rawCtrl = (d.control && typeof d.control === 'object') ? d.control : {};
      const holidayOn = typeof d.isHolidayMode === 'boolean'
        ? d.isHolidayMode
        : (typeof rawCtrl.isHolidayMode === 'boolean' ? rawCtrl.isHolidayMode : !!rawCtrl.isLongHoliday);
      const activeTable = holidayOn ? 'HOLIDAY' : 'REGULAR';
      d.isHolidayMode = holidayOn;
      d.activeScheduleTable = activeTable;
      d.control = Object.assign({}, rawCtrl, {
        isHolidayMode: holidayOn,
        isLongHoliday: holidayOn,
        activeScheduleTable: activeTable
      });
      if (this.status) {
        this.status.isHolidayMode = holidayOn;
        this.status.activeScheduleTable = activeTable;
      }

      // v2 仅保留 REGULAR / HOLIDAY 双课表时段，补齐规范化 daysOfWeek 并统一稳定排序
      d.slots = d.slots
        .filter((slot) => slot && (slot.mode === 'REGULAR' || slot.mode === 'HOLIDAY'))
        .map((slot) => {
          slot.daysOfWeek = this.normalizeDaysWithFallback(slot.daysOfWeek);
          if (Array.isArray(slot.steps)) {
            slot.steps.forEach((step) => {
              step.slotId = Number(slot.id);
              step.roleIds = this.normalizeRoleIds(step.roleIds);
            });
          } else {
            slot.steps = [];
          }
          return slot;
        });
      d.slots = this.sortSlotsV2(d.slots);

      if (!this.schedModeInitialized) {
        this.schedMode = activeTable;
        this.schedModeInitialized = true;
      } else if (this.schedMode !== 'REGULAR' && this.schedMode !== 'HOLIDAY') {
        this.schedMode = activeTable;
      }
      if (!this.schedDayFilterInitialized) {
        this.schedDayFilter = this.todayIsoWeekday();
        this.schedDayFilterInitialized = true;
      }

      if (fromPush) {
        const hasStep = (id) => d.slots.some((s) =>
          (s.steps || []).some((st) => Number(st.id) === Number(id)));
        const hasSlot = (id) => d.slots.some((s) => Number(s.id) === Number(id));
        if (this.stepEditOpen && !hasStep(this.stepEditDraft.id)) {
          this.stepEditOpen = false;
          this.stepPreview = null;
          this.toast('该步骤已被远程删除');
        }
        if (this.slotEditOpen && !hasSlot(this.slotEditDraft.id)) {
          this.slotEditOpen = false;
          this.toast('该时段已被远程删除');
        }
        if (this.planEditOpen && !d.plans.some((p) => Number(p.id) === Number(this.planEditPlanId))) {
          this.planEditOpen = false;
          this.planEditDraft = null;
          this.planEditPlanId = 0;
          this.planEditStepId = 0;
          this.planDetailDialog = null;
          this.toast('该计划已被远程删除');
        }
        if (this.planLibMenuTarget && !d.plans.some((p) => Number(p.id) === Number(this.planLibMenuTarget.id))) {
          this.planLibMenuTarget = null;
        }
        if (this.planTrackPickerOpen && !d.plans.some((p) => Number(p.id) === Number(this.planTrackPickerPlanId))) {
          this.planTrackPickerOpen = false;
          this.toast('该计划已被远程删除');
        }
        if (this.planFolderPickerOpen && this.planSourceChangePlanId &&
            !d.plans.some((p) => Number(p.id) === Number(this.planSourceChangePlanId))) {
          this.closePlanFolderPicker();
          this.toast('该计划已被远程删除');
        }
        if (this.addStepForSlotId && !hasSlot(this.addStepForSlotId)) {
          this.addStepForSlotId = 0;
        }
      }

      const active = document.activeElement;
      const activeTag = active && active.tagName ? active.tagName : '';
      const isEditingInput = activeTag === 'INPUT' || activeTag === 'TEXTAREA' ||
        activeTag === 'SELECT' || !!(active && active.isContentEditable);
      const activeCard = isEditingInput && active.closest ? active.closest('[id^="plan_card_"]') : null;
      const activePlanId = activeCard ? Number(String(activeCard.id).replace('plan_card_', '')) : 0;
      const oldPlans = new Map((this.scheduleState.plans || []).map((p) => [Number(p.id), p]));

      d.plans.forEach((p) => {
        p.cursorInput = (p.cursorIndex || 0) + 1;
        p.dayInput = (p.ebbinghausDayIndex || 0) + 1;
        p.targetType = p.targetType || 'FOLDER';
        p.rangeStartInput = Math.max(1, Number(p.rangeStart) || 1);
        p.rangeEndInput = Math.max(1, Number(p.rangeEnd) || Number(p.totalTrackCount) || 1);
        p.selectedCount = (p.trackIds || []).length;
        const mp = this.planModeParams(p);
        p.ebDailyNewInput = String(mp.dailyNew);
        p.ebIntervalsInput = (mp.intervals || []).join(', ');
        p.ebReviewRepeatInput = String(mp.reviewRepeat);
        p.ebNewRepeatInput = String(mp.newRepeat == null ? 1 : mp.newRepeat);
        // 正在输入的当前计划：仅在目录与来源均未变更时保留未提交草稿；换目录后强制使用服务端最新重置游标
        const old = oldPlans.get(Number(p.id));
        const sameSource = !!old &&
          String(old.sourceUri || '') === String(p.sourceUri || '') &&
          String(old.source || '') === String(p.source || '');
        if (Number(p.id) === activePlanId && sameSource) {
          p.cursorInput = old.cursorInput;
          p.dayInput = old.dayInput;
          p.ebDailyNewInput = old.ebDailyNewInput;
          p.ebIntervalsInput = old.ebIntervalsInput;
          p.ebReviewRepeatInput = old.ebReviewRepeatInput;
          p.ebNewRepeatInput = old.ebNewRepeatInput;
          if (old.windowSize !== undefined) p.windowSize = old.windowSize;
          if (old.stepSize !== undefined) p.stepSize = old.stepSize;
          if (old.advanceEveryNDays !== undefined) p.advanceEveryNDays = old.advanceEveryNDays;
          if (old.oldTrackRepeat !== undefined) p.oldTrackRepeat = old.oldTrackRepeat;
          if (old.newTrackRepeat !== undefined) p.newTrackRepeat = old.newTrackRepeat;
        }
      });

      this.scheduleState = d;
      this.folders = d.folders;
      this.albums = [];
      this.profiles = [];
      this.schedules = [];
      if (this.selectionMode) {
        const locked = this.selectionMode;
        const validIds = new Set((d.slots || [])
          .filter((s) => s.mode === locked)
          .map((s) => Number(s.id)));
        const filtered = (this.selectedSlotIds || [])
          .map(Number)
          .filter((id) => validIds.has(id));
        if (filtered.length !== (this.selectedSlotIds || []).length) {
          this.selectedSlotIds = filtered;
        }
        if (validIds.size === 0) this.exitSelectionMode();
      }
      if (this.bulkCopyOpen) {
        const src = this.bulkCopySource;
        const validSourceIds = new Set((d.slots || [])
          .filter((s) => s.mode === src)
          .map((s) => Number(s.id)));
        const filteredSelected = (this.bulkCopySlotIds || [])
          .map(Number)
          .filter((id) => validSourceIds.has(id));
        if (filteredSelected.length !== (this.bulkCopySlotIds || []).length) {
          this.bulkCopySlotIds = filteredSelected;
        }
      }
      this.saveScheduleCacheThrottled();
    },

    parsePlanModeRaw(raw) {
      if (!raw) return {};
      try {
        const obj = JSON.parse(raw);
        return obj && typeof obj === 'object' ? obj : {};
      } catch (e) {
        return {};
      }
    },

    planModeParams(p) {
      const obj = this.parsePlanModeRaw(p && p.modeParamsJson);
      const clamp = (v, fallback) => Math.max(1, Number(v) || fallback || 1);
      const intervals = Array.isArray(obj.intervals)
        ? obj.intervals.map((v) => Number(v)).filter((v) => Number.isFinite(v) && v > 0)
        : [];
      return {
        dailyNew: clamp(obj.dailyNew, 1),
        intervals: intervals.length ? Array.from(new Set(intervals)).sort((a, b) => a - b) : [1, 2, 4, 7, 15],
        reviewRepeat: clamp(obj.reviewRepeat, 1),
        newRepeat: obj.newRepeat == null ? 1 : clamp(obj.newRepeat, 1),
        targetRounds: Math.min(99, Math.max(1, Number(obj.targetRounds) || 1)),
        resumeRewindSec: Math.min(600, Math.max(3, Number(obj.resumeRewindSec) || 3)),
        loopAtEnd: obj.loopAtEnd !== false,
        resumeEnabled: obj.resumeEnabled !== false
      };
    },

    isSlidingResumeEnabled(p) {
      if (!p) return true;
      if (typeof p.slidingResumeEnabled === 'boolean') return p.slidingResumeEnabled;
      const obj = this.parsePlanModeRaw(p.modeParamsJson);
      if (typeof obj.resumeEnabled === 'boolean') return obj.resumeEnabled;
      if (typeof p.resumeEnabled === 'boolean') return p.resumeEnabled;
      return true;
    },

    parseIntervalsInput(raw) {
      const values = String(raw == null ? '' : raw)
        .split(/[,，\s]+/)
        .map((v) => Number(v))
        .filter((v) => Number.isFinite(v) && v > 0);
      const unique = Array.from(new Set(values)).sort((a, b) => a - b);
      return unique.length ? unique : [1, 2, 4, 7, 15];
    },

    async saveEbbinghausParams(p) {
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      const base = this.parsePlanModeRaw(p.modeParamsJson);
      base.dailyNew = Math.max(1, Number(p.ebDailyNewInput) || 1);
      base.intervals = this.parseIntervalsInput(p.ebIntervalsInput);
      base.reviewRepeat = Math.max(1, Number(p.ebReviewRepeatInput) || 1);
      base.newRepeat = Math.max(1, Number(p.ebNewRepeatInput) || 1);
      await this.cmd('UPSERT_PLAN', { id: p.id, modeParamsJson: JSON.stringify(base) });
      if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
    },

    // ==================== 排课 v2 纯领域工具与跨版本降级判定 ====================

    todayIsoWeekday() {
      return ((new Date().getDay() + 6) % 7) + 1;
    },

    normalizeDaysOfWeek(days) {
      if (!Array.isArray(days)) return [];
      const set = new Set();
      days.forEach((d) => {
        const n = Number(d);
        if (Number.isInteger(n) && n >= 1 && n <= 7) set.add(n);
      });
      return Array.from(set).sort((a, b) => a - b);
    },

    normalizeDaysWithFallback(days, fallback) {
      const norm = this.normalizeDaysOfWeek(days);
      if (norm.length > 0) return norm;
      const fb = this.normalizeDaysOfWeek(fallback);
      return fb.length > 0 ? fb : ALL_WEEKDAYS.slice();
    },

    defaultDaysForNewSlot(table) {
      return table === 'HOLIDAY' ? ALL_WEEKDAYS.slice() : [];
    },

    weekdayShortName(day) {
      const idx = Number(day) - 1;
      return WEEKDAY_SHORT_NAMES[idx] || '?';
    },

    weekdayFullName(day) {
      return '周' + this.weekdayShortName(day);
    },

    formatDaysBadge(days) {
      const norm = this.normalizeDaysOfWeek(days);
      if (norm.length === 0) return '未选星期';
      if (norm.length === 7) return '每天';
      if (norm.length === 5 && norm.every((d, i) => d === i + 1)) return '工作日';
      if (norm.length === 2 && norm[0] === 6 && norm[1] === 7) return '周末';
      if (norm.length === 1) return '仅周' + WEEKDAY_SHORT_NAMES[norm[0] - 1];
      return '周' + norm.map((d) => WEEKDAY_SHORT_NAMES[d - 1]).join('、');
    },

    sortSlotsV2(slots) {
      if (!Array.isArray(slots)) return [];
      return slots.slice().sort((a, b) => {
        const ta = this.normalizeSlotTimeKey(a && a.startTime);
        const tb = this.normalizeSlotTimeKey(b && b.startTime);
        if (ta !== tb) return ta.localeCompare(tb);
        const da = this.normalizeDaysWithFallback(a && a.daysOfWeek);
        const db = this.normalizeDaysWithFallback(b && b.daysOfWeek);
        const minA = da[0] || 8;
        const minB = db[0] || 8;
        if (minA !== minB) return minA - minB;
        return (Number(a && a.id) || 0) - (Number(b && b.id) || 0);
      });
    },

    oppositeScheduleTable(table) {
      return table === 'HOLIDAY' ? 'REGULAR' : 'HOLIDAY';
    },

    scheduleTableShortLabel(table) {
      return table === 'HOLIDAY' ? '假期' : '常规';
    },

    scheduleTableFullLabel(table) {
      return table === 'HOLIDAY' ? '假期课表' : '常规课表';
    },

    isScheduleSchemaLegacy() {
      return !!this._receivedLiveSnapshot && Number(this.deviceScheduleSchemaVersion || 0) < SCHEDULE_SCHEMA_VERSION_V2;
    },

    isScheduleWriteDisabled() {
      return this.isScheduleSchemaLegacy();
    },

    isHolidayModeActive() {
      const ctrl = (this.scheduleState && this.scheduleState.control) || {};
      if (typeof ctrl.isHolidayMode === 'boolean') return ctrl.isHolidayMode;
      if (this.status && typeof this.status.isHolidayMode === 'boolean') return this.status.isHolidayMode;
      return !!ctrl.isLongHoliday;
    },

    activeScheduleTable() {
      return this.isHolidayModeActive() ? 'HOLIDAY' : 'REGULAR';
    },

    showHomeHolidayBanner() {
      return !this.isScheduleSchemaLegacy() && this.isHolidayModeActive();
    },

    findSlotConflictsV2(targetTable, startTime, daysOfWeek, existingSlots, excludeSlotId) {
      const normTime = this.normalizeSlotTimeKey(startTime);
      const srcDays = this.normalizeDaysOfWeek(daysOfWeek);
      if (!normTime || srcDays.length === 0) return null;
      const srcSet = new Set(srcDays);
      const overlaps = [];
      const unionOverlap = new Set();
      (existingSlots || []).forEach((slot) => {
        if (!slot || slot.mode !== targetTable) return;
        if (excludeSlotId && Number(slot.id) === Number(excludeSlotId)) return;
        if (this.normalizeSlotTimeKey(slot.startTime) !== normTime) return;
        const targetDays = this.normalizeDaysWithFallback(slot.daysOfWeek);
        const hit = targetDays.filter((d) => srcSet.has(d));
        if (hit.length === 0) return;
        hit.forEach((d) => unionOverlap.add(d));
        overlaps.push({
          targetSlotId: Number(slot.id),
          targetLabel: slot.label || '串播',
          targetEnabled: slot.enabled !== false,
          targetDays,
          overlapDays: hit
        });
      });
      if (overlaps.length === 0) return null;
      return {
        normalizedStartTime: normTime,
        sourceDays: srcDays,
        allOverlapDays: Array.from(unionOverlap).sort((a, b) => a - b),
        overlaps
      };
    },

    precheckDirectCopyV2(sourceTable, targetTable, selectedSlots) {
      const sorted = this.sortSlotsV2(selectedSlots);
      const existing = (this.scheduleState && this.scheduleState.slots) || [];
      const conflicts = [];
      sorted.forEach((slot) => {
        const hit = this.findSlotConflictsV2(targetTable, slot.startTime, slot.daysOfWeek, existing, 0);
        if (hit) {
          hit.sourceSlotId = Number(slot.id);
          hit.sourceLabel = slot.label || '串播';
          conflicts.push(hit);
        }
      });
      return {
        sourceTable,
        targetTable,
        sourceSlotIds: sorted.map((s) => Number(s.id)),
        conflicts,
        hasConflicts: conflicts.length > 0
      };
    },

    formatConflictLineV2(targetTable, conflict) {
      if (!conflict) return '';
      return conflict.normalizedStartTime + ' 与' + this.scheduleTableFullLabel(targetTable) +
        '在' + this.formatDaysBadge(conflict.allOverlapDays) + '重叠';
    },

    formatCopyResultToastV2(targetTable, res) {
      const targetName = this.scheduleTableFullLabel(targetTable);
      if (!res || typeof res !== 'object') return '已复制到' + targetName;
      const written = res.written != null
        ? Number(res.written)
        : (Number(res.copiedSlots || 0) + Number(res.replacedSlots || 0));
      const skipped = res.skipped != null ? Number(res.skipped) : Number(res.skippedSlots || 0);
      const shrunk = Number(res.shrunkExistingSlots || 0);
      const deleted = Number(res.deletedExistingSlots || 0);
      if (written === 0 && skipped > 0) {
        return '已跳过 ' + skipped + ' 条冲突时段，' + targetName + '未变动';
      }
      if (written === 0) return '没有可复制的时段';
      const parts = [];
      if (skipped > 0) parts.push('跳过 ' + skipped + ' 条');
      if (shrunk > 0) parts.push('缩减旧时段 ' + shrunk + ' 条');
      if (deleted > 0) parts.push('替换旧时段 ' + deleted + ' 条');
      const base = (written === 1 && parts.length === 0)
        ? ('已复制到' + targetName)
        : ('已复制 ' + written + ' 条时段到' + targetName);
      return parts.length === 0 ? base : (base + '（' + parts.join('，') + '）');
    },

    isSchedulePaused() { return !!this.scheduleState.control.isPaused; },

    scheduleBadge() {
      const c = this.scheduleState.control || {};
      if (c.isPaused) return c.pausedUntilEpochSec ? '已暂停排课 · 到点恢复' : '已暂停排课';
      return this.isHolidayModeActive() ? '假期模式生效中' : '常规课表生效中';
    },

    scheduleNextLabel() {
      const next = this.scheduleState && this.scheduleState.nextAlarmAt;
      return next ? ('下一场：' + this.formatDateTime(next)) : '下一场：暂无';
    },

    async setSchedulePaused(paused, seconds) {
      if (this.pending.schedulePause) return;
      this.pending.schedulePause = true;
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      const ctrl = this.scheduleState.control || (this.scheduleState.control = {});
      const prevPaused = !!ctrl.isPaused;
      const prevUntil = ctrl.pausedUntilEpochSec;
      const until = paused && Number(seconds) > 0 ? Math.floor(Date.now() / 1000) + Number(seconds) : null;
      // 乐观更新
      ctrl.isPaused = !!paused;
      ctrl.pausedUntilEpochSec = until;
      try {
        await this.cmd('SET_SCHEDULE_PAUSED', { isPaused: paused, pausedUntilEpochSec: until });
        if (this.lastCmdError) {
          ctrl.isPaused = prevPaused;
          ctrl.pausedUntilEpochSec = prevUntil;
          return;
        }
        this._schedulePostWriteFallback(baseRev);
        this.toast(paused ? '已暂停排课' : '已恢复排课');
      } finally {
        this.pending.schedulePause = false;
      }
    },

    nextOccurrenceEpoch(hour, minute) {
      const now = new Date();
      const target = new Date(now.getFullYear(), now.getMonth(), now.getDate(), hour, minute, 0, 0);
      if (target.getTime() <= now.getTime()) target.setDate(target.getDate() + 1);
      return Math.floor(target.getTime() / 1000);
    },

    openPauseTimeWheel() {
      const now = new Date();
      this.timeWheelHour = now.getHours();
      this.timeWheelMinute = Math.ceil(now.getMinutes() / 5) * 5 % 60;
      this.timeWheelOnConfirm = (value) => {
        const parts = String(value).split(':').map(Number);
        const target = this.nextOccurrenceEpoch(parts[0], parts[1]);
        this.setSchedulePaused(true, Math.max(60, target - Math.floor(Date.now() / 1000)));
      };
      this.timeWheelOpen = true;
      this.$nextTick(() => {
        if (this.$refs.hourScroller) this.$refs.hourScroller.scrollTop = this.timeWheelHour * 44;
        if (this.$refs.minuteScroller) this.$refs.minuteScroller.scrollTop = (this.timeWheelMinute / 5) * 44;
      });
    },

    openPauseDurationWheel(kind) {
      const isDays = kind === 'days';
      const options = [];
      if (isDays) {
        for (let d = 1; d <= 7; d++) options.push({ value: d * 86400, label: d + ' 天' });
      } else {
        for (let h = 1; h <= 23; h++) options.push({ value: h * 3600, label: h + ' 小时' });
      }
      this.wheelTitle = isDays ? '暂停几天' : '暂停几小时';
      this.wheelHint = '';
      this.wheelOptions = options;
      this.wheelSelectedIdx = 0;
      this.wheelOnConfirm = (value) => this.setSchedulePaused(true, Number(value));
      this.wheelOpen = true;
      this.$nextTick(() => {
        if (this.$refs.wheelScroller) this.$refs.wheelScroller.scrollTop = 0;
      });
    },

    openPauseSheet() {
      this.pauseSheetOpen = true;
    },

    pauseForever() {
      this.pauseSheetOpen = false;
      this.setSchedulePaused(true, 0);
    },

    pauseToTime() {
      this.pauseSheetOpen = false;
      this.openPauseTimeWheel();
    },

    pauseHours() {
      this.pauseSheetOpen = false;
      this.openPauseDurationWheel('hours');
    },

    pauseDays() {
      this.pauseSheetOpen = false;
      this.openPauseDurationWheel('days');
    },

    openScheduleVolWheel(kind) {
      const isHeadset = kind === 'headset';
      const settings = (this.status && this.status.settings) || {};
      const max = isHeadset
        ? Math.min(100, Math.max(10, Number(settings.headsetMaxVol) || 45))
        : 100;
      const current = isHeadset
        ? Number(settings.scheduleHeadsetVol == null ? 45 : settings.scheduleHeadsetVol)
        : Number(settings.speakerDefaultVol == null ? 50 : settings.speakerDefaultVol);
      const options = [];
      for (let v = 0; v <= max; v += 1) options.push({ value: v, label: v + '%' });
      let idx = options.findIndex((o) => o.value === Math.round(current));
      if (idx < 0) idx = 0;
      this.wheelTitle = isHeadset ? '耳机音量上限' : '外放音量上限';
      // 耳机安全上限提示收进耳机调节弹窗内部
      this.wheelHint = isHeadset ? '耳机不超过系统设置里的安全上限。' : '';
      this.wheelOptions = options;
      this.wheelSelectedIdx = idx;
      this.wheelOnConfirm = (v) => {
        if (isHeadset) this.updateScheduleHeadsetVol(Number(v));
        else this.updateScheduleSpeakerVol(Number(v));
      };
      this.wheelOpen = true;
      this.$nextTick(() => {
        if (this.$refs.wheelScroller) this.$refs.wheelScroller.scrollTop = idx * 44;
      });
    },

    async updateScheduleSpeakerVol(vol) {
      if (this._blockWriteWithToast()) return;
      if (!this.status.settings) this.status.settings = {};
      const prev = this.status.settings.speakerDefaultVol;
      this.status.settings.speakerDefaultVol = vol;
      await this.cmd('UPDATE_SETTINGS', { speakerDefaultVol: vol });
      if (this.lastCmdError) {
        this.status.settings.speakerDefaultVol = prev;
        return;
      }
      this.toast('排课外放音量已设为 ' + vol + '%');
    },

    async updateScheduleHeadsetVol(vol) {
      if (this._blockWriteWithToast()) return;
      if (!this.status.settings) this.status.settings = {};
      const prev = this.status.settings.scheduleHeadsetVol;
      this.status.settings.scheduleHeadsetVol = vol;
      await this.cmd('UPDATE_SETTINGS', { scheduleHeadsetVol: vol });
      if (this.lastCmdError) {
        this.status.settings.scheduleHeadsetVol = prev;
        return;
      }
      this.toast('排课耳机音量已设为 ' + vol + '%');
    },

    async setHolidayMode(enabled) {
      const next = !!enabled;
      if (this.pending.holidayMode) return;
      if (this._blockWriteWithToast()) return;
      if (this.isScheduleWriteDisabled()) {
        this.toast('当前设备端 App 版本过旧，请更新 App 后再编辑排课；播控、切音频与文件管理不受影响');
        return;
      }
      this.pending.holidayMode = true;
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      const ctrl = this.scheduleState.control || (this.scheduleState.control = {});
      const prevHoliday = this.isHolidayModeActive();
      const prevTab = this.schedMode;
      const nextTable = next ? 'HOLIDAY' : 'REGULAR';
      // 乐观更新生效课表，并联动切换查看 Tab（保留当前星期筛选）
      ctrl.isHolidayMode = next;
      ctrl.isLongHoliday = next;
      ctrl.activeScheduleTable = nextTable;
      this.scheduleState.isHolidayMode = next;
      this.scheduleState.activeScheduleTable = nextTable;
      if (this.status) {
        this.status.isHolidayMode = next;
        this.status.activeScheduleTable = nextTable;
      }
      this.schedMode = nextTable;
      this.schedModeInitialized = true;
      try {
        await this.cmd('SET_HOLIDAY_MODE', { isHolidayMode: next, enabled: next });
        if (this.lastCmdError) {
          const prevTable = prevHoliday ? 'HOLIDAY' : 'REGULAR';
          ctrl.isHolidayMode = prevHoliday;
          ctrl.isLongHoliday = prevHoliday;
          ctrl.activeScheduleTable = prevTable;
          this.scheduleState.isHolidayMode = prevHoliday;
          this.scheduleState.activeScheduleTable = prevTable;
          if (this.status) {
            this.status.isHolidayMode = prevHoliday;
            this.status.activeScheduleTable = prevTable;
          }
          this.schedMode = prevTab;
          return;
        }
        this._schedulePostWriteFallback(baseRev);
        this.toast(next ? '已开启假期模式' : '已切回常规课表');
      } finally {
        this.pending.holidayMode = false;
      }
    },

    async toggleHolidayMode() {
      return this.setHolidayMode(!this.isHolidayModeActive());
    },

    async toggleLongHoliday() {
      return this.toggleHolidayMode();
    },

    modeLabel(m) {
      if (!m) return '无排课';
      if (m === 'REGULAR') return '常规';
      if (m === 'HOLIDAY') return '假期';
      if (m === 'SCHOOL_DAY') return '上学日';
      if (m === 'REST_DAY') return '休息日';
      if (m === 'CUSTOM') return String(this.customModeName || '').trim() || '自定义';
      if (m === 'LONG_HOLIDAY') return '长假期';
      return m;
    },

    planCardModeIcon(plan) {
      const m = String((plan && plan.playMode) || '').toUpperCase();
      if (m === 'SLIDING_WINDOW') return '#i-window';
      if (m === 'SHUFFLE' || m === 'RANDOM') return '#i-shuffle';
      if (m === 'EBBINGHAUS') return '#i-curve';
      return '#i-seq';
    },

    toggleLibRow(key) {
      const k = String(key || '');
      this.libOpenKey = this.libOpenKey === k ? '' : k;
    },

    openSchedSlotMenu(slot) {
      this.schedSlotMenuSlot = slot || null;
    },

    closeSchedSlotMenu() {
      this.schedSlotMenuSlot = null;
    },

    openLibFolderMenu(source, item) {
      this.libFolderMenuTarget = item ? { source, item } : null;
    },

    closeLibFolderMenu() {
      this.libFolderMenuTarget = null;
    },

    stepVolumeBy(delta) {
      const cur = Number(this.volumeDraft != null ? this.volumeDraft : ((this.status && this.status.volume && this.status.volume.current) || 0));
      const next = Math.min(100, Math.max(0, Math.round(cur + Number(delta || 0))));
      this.volumeDraft = next;
      return this.setVolume(next);
    },

    stepScheduleDefaultVol(kind, delta) {
      const isHeadset = kind === 'headset';
      const settings = (this.status && this.status.settings) || {};
      const max = isHeadset ? Math.min(100, Math.max(10, Number(settings.headsetMaxVol) || 45)) : 100;
      const cur = isHeadset
        ? Number(settings.scheduleHeadsetVol == null ? 45 : settings.scheduleHeadsetVol)
        : Number(settings.speakerDefaultVol == null ? 50 : settings.speakerDefaultVol);
      const next = Math.min(max, Math.max(10, Math.round(cur + Number(delta || 0))));
      if (isHeadset) return this.updateScheduleHeadsetVol(next);
      return this.updateScheduleSpeakerVol(next);
    },

    /** 主播放按钮外圈圆形进度环：复用当前曲目进度比例，空队列或 0% 时隐藏圆弧防冒点 */
    playRingActive() {
      const t = this.status && this.status.track;
      return !!(t && Number(t.durMs) > 0 && Number(this.seekSliderValue()) > 0);
    },

    playRingOffset() {
      const C = 246.615;
      const t = this.status && this.status.track;
      if (!t || !(Number(t.durMs) > 0)) return C;
      const ratio = Math.min(1, Math.max(0, Number(this.seekSliderValue()) || 0));
      return +(C * (1 - ratio)).toFixed(2);
    },

    sleepTimerRingOffset() {
      const C = 246.615;
      if (!this.sleepTimerActive()) return C;
      if (this.status && this.status.sleepTimerStopAfterTrack) {
        const t = this.status.track;
        const dur = Number((t && t.durMs) || 0);
        const pos = Number(this.seekDisplayPosMs() || 0);
        const ratio = dur > 0 ? Math.min(1, Math.max(0, (dur - pos) / dur)) : 1;
        return +(C * (1 - ratio)).toFixed(2);
      }
      const end = Number((this.status && this.status.sleepTimerEndAtMs) || 0);
      const leftMs = Math.max(0, end - Number(this.nowMs || Date.now()));
      const totalMs = Math.max(leftMs, Number(this.status && this.status.sleepTimerTotalMs) || (30 * 60 * 1000));
      const ratio = totalMs > 0 ? Math.min(1, Math.max(0, leftMs / totalMs)) : 0;
      return +(C * (1 - ratio)).toFixed(2);
    },

    selectScheduleDayFilter(day) {
      if (day === null || day === undefined || day === '') {
        this.schedDayFilter = null;
      } else {
        const n = Number(day);
        this.schedDayFilter = (Number.isInteger(n) && n >= 1 && n <= 7) ? n : null;
      }
      this.schedDayFilterInitialized = true;
    },

    modeSlots() {
      if (this.selectionMode) {
        return this.slotsOfMode(this.selectionMode);
      }
      const table = this.schedMode;
      const day = this.schedDayFilter;
      const matched = (this.scheduleState.slots || []).filter((s) => {
        if (s.mode !== table) return false;
        if (day == null) return true;
        return this.normalizeDaysWithFallback(s.daysOfWeek).includes(Number(day));
      });
      return this.sortSlotsV2(matched);
    },

    planById(id) {
      return (this.scheduleState.plans || []).find((p) => Number(p.id) === Number(id)) || null;
    },

    planName(id) {
      const p = this.planById(id);
      return p ? p.name : '（计划已删除）';
    },

    planModeLabel(m) {
      return {
        ALL: '顺序播放',
        SEQ_RESUME: '顺序播放 · 续播',
        SHUFFLE: '随机抽取',
        SLIDING_WINDOW: '滑动窗口',
        EBBINGHAUS: '艾宾浩斯'
      }[m] || m;
    },

    planEditorModeLabel(m) {
      return {
        SEQUENTIAL: '顺序',
        SLIDING_WINDOW: '滑窗',
        SHUFFLE: '随机',
        EBBINGHAUS: '艾宾浩斯'
      }[m] || m;
    },

    planEditorTitle() {
      const name = String((this.planEditDraft && this.planEditDraft.name) || '').trim();
      return name ? ('计划 · ' + name) : '计划设置';
    },

    planEditorModeDesc(uiMode) {
      return {
        SEQUENTIAL: '按曲目顺序播放；开启断点续播后跨时段共享进度',
        SLIDING_WINDOW: '每天新旧交替往前推进；支持跨时段断点续播',
        SHUFFLE: '每轮基于完整目录重新洗牌，跨轮防首尾重复',
        EBBINGHAUS: '按实际学习日安排新学与复习，支持全部 5 种停止条件'
      }[uiMode] || '';
    },

    splitSourcePath(rawPath) {
      let clean = String(rawPath || '').trim();
      if (clean.length > 1) clean = clean.replace(/\/+$/, '');
      if (!clean) return { prefix: '来源：', tail: '' };
      const lastSlash = clean.lastIndexOf('/');
      if (lastSlash > 0) {
        return {
          prefix: '来源：' + clean.slice(0, lastSlash),
          tail: clean.slice(lastSlash)
        };
      }
      return { prefix: '来源：', tail: clean };
    },

    formatMiddleEllipsisPath(rawPath, maxLen = 28) {
      const clean = String(rawPath || '').trim();
      if (clean.length <= maxLen) return clean;
      const segs = clean.split('/').filter(Boolean);
      if (segs.length >= 3) {
        const head = segs[0];
        const tail = [segs[segs.length - 1]];
        for (let i = segs.length - 2; i >= 1; i--) {
          const cand = head + '/…/' + segs[i] + '/' + tail.join('/');
          if (cand.length <= maxLen) tail.unshift(segs[i]);
          else break;
        }
        const joined = head + '/…/' + tail.join('/');
        if (joined.length <= maxLen + 8) return joined;
      }
      const tailKeep = Math.max(8, Math.floor(maxLen / 2));
      const headKeep = Math.max(4, maxLen - tailKeep - 1);
      return clean.slice(0, headKeep) + '…' + clean.slice(-tailKeep);
    },

    planSharedSlots(p) {
      if (!p) return [];
      return (this.scheduleState.slots || [])
        .filter((s) => (s.steps || []).some((st) => Number(st.planId) === Number(p.id)))
        .sort((a, b) => String(a.startTime || '').localeCompare(String(b.startTime || '')))
        .map((s) => this.modeLabel(s.mode) + ' ' + s.startTime);
    },

    planSharedSummary(p) {
      const slots = this.planSharedSlots(p);
      if (!slots.length) return '';
      return '与 ' + slots.length + ' 处时段共用进度 · 详情 ›';
    },

    openPlanDetailDialog(kind) {
      const d = this.planEditDraft;
      const p = this.planById(this.planEditPlanId);
      if (kind === 'source') {
        this.planDetailDialog = {
          title: '来源路径',
          summary: (d && d.sourceUri) || (p && p.sourceUri) || '',
          items: [],
          note: ''
        };
      } else if (kind === 'shared') {
        const slots = this.planSharedSlots(p);
        this.planDetailDialog = {
          title: '共用进度说明',
          summary: slots.length ? '' : '当前计划暂无其他时段共用。',
          items: slots,
          note: '修改窗口与起始集数将同步生效；更换目录将自动独立拆分。'
        };
      } else if (kind === 'ebbinghaus') {
        this.planDetailDialog = {
          title: '艾宾浩斯记忆曲线说明',
          summary: '系统按实际学习日连续推进（第 1 天、第 2 天……）。中途停听数日后恢复，不会跳过或丢失未完成的复习节点。每日自动组合待复习旧曲与新学曲目，可在高级参数中调整新学集数、重复遍数与复习间隔天数。',
          items: [],
          note: ''
        };
      }
    },

    closePlanDetailDialog() {
      this.planDetailDialog = null;
    },

    stepPlanNumber(field, delta, min, max) {
      if (!this.planEditDraft) return;
      const raw = Number(this.planEditDraft[field]);
      const base = Number.isFinite(raw) ? raw : min;
      const next = Math.min(max, Math.max(min, Math.round(base + delta)));
      this.planEditDraft[field] = next;
    },

    clampPlanNumber(field, min, max, fallback) {
      if (!this.planEditDraft) return;
      const raw = Number(this.planEditDraft[field]);
      const base = Number.isFinite(raw) && this.planEditDraft[field] !== '' ? raw : fallback;
      this.planEditDraft[field] = Math.min(max, Math.max(min, Math.round(base)));
    },

    openPlanLibMenu(p) {
      if (!p) return;
      this.planLibMenuTarget = p;
    },

    closePlanLibMenu() {
      this.planLibMenuTarget = null;
    },

    /** 计划播放模式文案（滑窗开启断点续播时显式拼出「续播」） */
    planModeWithResumeLabel(plan) {
      if (!plan) return '';
      if (plan.playMode === 'SLIDING_WINDOW' && this.isSlidingResumeEnabled(plan)) {
        return '滑动窗口 · 续播';
      }
      return this.planModeLabel(plan.playMode);
    },

    stepSummary(step) {
      const plan = this.planById(step.planId);
      const mode = this.planModeWithResumeLabel(plan);
      return [mode, this.stepStopText(step)].filter(Boolean).join(' · ');
    },

    stepStopText(step) {
      if (step.stopType === 'BY_ROUNDS') return '整体 ' + Math.max(1, Number(step.repeatCount) || 1) + ' 轮';
      if (step.stopType === 'BY_PER_TRACK') return '每首 ' + Math.max(1, Number(step.repeatCount) || 1) + ' 遍';
      if (step.stopType === 'BY_TOTAL_PLAYS') return '累计 ' + Math.max(1, Number(step.repeatCount) || 1) + ' 首';
      if (step.stopType === 'BY_DURATION_HARD') return '到点即停（' + Math.max(1, Number(step.durationLimitMin) || 1) + ' 分钟）';
      return '到点播完（' + Math.max(1, Number(step.durationLimitMin) || 1) + ' 分钟）';
    },

    isDurationStop(type) {
      return type === 'BY_DURATION' || type === 'BY_DURATION_HARD';
    },

    stepStopValue(step) {
      return this.isDurationStop(step.stopType)
        ? Math.max(1, Number(step.durationLimitMin) || 1)
        : Math.max(1, Number(step.repeatCount) || 1);
    },

    stepStopUnit(type) {
      if (type === 'BY_ROUNDS') return '轮';
      if (type === 'BY_PER_TRACK') return '遍/首';
      if (type === 'BY_TOTAL_PLAYS') return '首';
      return '分钟';
    },

    setStepStopValue(step, value) {
      const n = Math.max(1, Number(value) || 1);
      if (this.isDurationStop(step.stopType)) step.durationLimitMin = n;
      else step.repeatCount = n;
      this.updateStep(step);
    },

    formatMinutes(ms) {
      return Math.max(1, Math.round(Number(ms || 0) / 60000));
    },

    stepEditIsSeq() {
      const p = this.planById(this.stepEditDraft.planId);
      return !!p && p.playMode === 'SEQ_RESUME';
    },

    toggleStepEditRole(roleId) {
      const id = String(roleId == null ? '' : roleId).trim();
      if (!id) return;
      const d = this.stepEditDraft;
      const current = this.normalizeRoleIds(d.roleIds);
      const idx = current.indexOf(id);
      if (idx >= 0) current.splice(idx, 1);
      else current.push(id);
      d.roleIds = current;
      d.roleIdsTouched = true;
    },

    isStepEditRoleSelected(roleId) {
      const current = this.normalizeRoleIds(this.stepEditDraft && this.stepEditDraft.roleIds);
      return current.includes(String(roleId == null ? '' : roleId).trim());
    },

    stepEditSpeed() {
      const d = this.stepEditDraft;
      const snapped = Math.round((Math.min(2, Math.max(0.5, Number(d.speed) || 1))) * 20) / 20;
      const fixed = Number(snapped.toFixed(2));
      return Math.abs(fixed - 1) < 0.001 ? null : fixed;
    },

    setStepSpeed(step, value) {
      const raw = String(value == null ? '' : value).trim();
      step.speed = raw === ''
        ? null
        : Math.min(2, Math.max(0.5, Number(raw) || 1));
      this.updateStep(step);
    },

    stepEditValueLabel() {
      if (this.stepEditDraft.stopType === 'BY_ROUNDS') return '播放轮数';
      if (this.stepEditDraft.stopType === 'BY_PER_TRACK') return '每首遍数';
      if (this.stepEditDraft.stopType === 'BY_TOTAL_PLAYS') return '累计首数';
      return '目标时长';
    },

    stepEditStopValue() {
      const d = this.stepEditDraft;
      if (d.stopType === 'BY_ROUNDS') return d.rounds;
      if (d.stopType === 'BY_PER_TRACK') return d.perTrack;
      if (d.stopType === 'BY_TOTAL_PLAYS') return d.totalPlays;
      if (d.stopType === 'BY_DURATION_HARD') return d.hardMinutes;
      return d.softMinutes;
    },

    setStepEditStopValue(value) {
      const d = this.stepEditDraft;
      // 允许暂时为空，保存/预览时按 1 处理，避免清空即变 0 后输入变成几十
      const digits = String(value == null ? '' : value).replace(/\D/g, '').slice(0, 3);
      if (d.stopType === 'BY_ROUNDS') d.rounds = digits;
      else if (d.stopType === 'BY_PER_TRACK') d.perTrack = digits;
      else if (d.stopType === 'BY_TOTAL_PLAYS') d.totalPlays = digits;
      else if (d.stopType === 'BY_DURATION_HARD') d.hardMinutes = digits;
      else d.softMinutes = digits;
    },

    stepEditPlanBrief() {
      const p = this.planById(this.stepEditDraft.planId);
      return p ? this.planPreview(p) : '';
    },

    stepEditStopStep() {
      return this.isDurationStop(this.stepEditDraft.stopType) ? 5 : 1;
    },

    stepEditStopMax() {
      return this.isDurationStop(this.stepEditDraft.stopType) ? 600 : 999;
    },

    stepEditStopUnit() {
      const t = this.stepEditDraft.stopType;
      if (t === 'BY_ROUNDS') return '轮';
      if (t === 'BY_PER_TRACK') return '遍';
      if (t === 'BY_TOTAL_PLAYS') return '首';
      return '分';
    },

    stepEditStopUnitFull() {
      const t = this.stepEditDraft.stopType;
      if (t === 'BY_ROUNDS') return '轮';
      if (t === 'BY_PER_TRACK') return '遍/首';
      if (t === 'BY_TOTAL_PLAYS') return '首';
      return '分钟';
    },

    stepEditStopNumDisplay() {
      return String(Math.max(1, Number(this.stepEditStopValue()) || 1));
    },

    stepEditStopDisplay() {
      const val = Math.max(1, Number(this.stepEditStopValue()) || 1);
      return val + ' ' + this.stepEditStopUnit();
    },

    stepStepStopValue(sign) {
      const step = this.stepEditStopStep();
      const max = this.stepEditStopMax();
      const cur = Math.max(1, Number(this.stepEditStopValue()) || 1);
      const delta = Number(sign) < 0 ? -step : step;
      const next = Math.min(max, Math.max(1, Math.round(cur + delta)));
      this.setStepEditStopValue(String(next));
      this.scheduleStepPreview();
    },

    stepEditMaxDurationDisplay() {
      const v = Number(this.stepEditDraft.maxDuration);
      return v > 0 ? Math.round(v) + '分' : '不限';
    },

    stepStepMaxDuration(delta) {
      const cur = Number(this.stepEditDraft.maxDuration) > 0 ? Math.round(Number(this.stepEditDraft.maxDuration)) : 0;
      const next = Math.min(600, Math.max(0, Math.round(cur + Number(delta || 0))));
      this.stepEditDraft.maxDuration = next <= 0 ? '' : String(next);
    },

    stepStepSpeed(delta) {
      const cur = Number(this.stepEditDraft.speed) || 1;
      const snapped = Math.round((cur + Number(delta || 0)) * 20) / 20;
      const next = Math.min(2, Math.max(0.5, Number(snapped.toFixed(2))));
      this.stepEditDraft.speed = next;
      this.stepEditDraft.followFolderSpeed = Math.abs(next - 1) < 0.001;
      this.scheduleStepPreview();
    },

    stepEditGapSecNum() {
      const raw = Number(this.stepEditDraft.gapMsText);
      if (!Number.isFinite(raw) || raw <= 0) return 0;
      return Math.min(600, Math.max(0, Math.round(raw * 2) / 2));
    },

    stepEditGapDisplay() {
      const sec = this.stepEditGapSecNum();
      if (sec <= 0) return '不停顿';
      return Number.isInteger(sec) ? (sec + '秒') : (sec.toFixed(1) + '秒');
    },

    stepStepGapSec(delta) {
      const next = Math.min(600, Math.max(0, Math.round((this.stepEditGapSecNum() + Number(delta || 0)) * 2) / 2));
      this.stepEditDraft.gapMsText = next <= 0
        ? ''
        : (Number.isInteger(next) ? String(next) : next.toFixed(1));
    },

    stepEditAdvancedSummary() {
      const d = this.stepEditDraft;
      const parts = [];
      if (String(d.stepSpeedsText || '').trim()) parts.push('阶梯变速');
      const sec = this.stepEditGapSecNum();
      if (sec > 0) parts.push('停顿 ' + (Number.isInteger(sec) ? sec : sec.toFixed(1)) + ' 秒');
      return parts.join(' · ');
    },

    _openWheelWithOptions(title, hint, options, selectedValue, onConfirm) {
      let idx = options.findIndex((o) => o.value === selectedValue);
      if (idx < 0) idx = 0;
      this.wheelTitle = title;
      this.wheelHint = hint || '';
      this.wheelOptions = options;
      this.wheelSelectedIdx = idx;
      this.wheelOnConfirm = onConfirm;
      this.wheelOpen = true;
      this.$nextTick(() => {
        if (this.$refs.wheelScroller) this.$refs.wheelScroller.scrollTop = idx * 44;
      });
    },

    openStepValueWheel() {
      const d = this.stepEditDraft;
      const unit = this.stepEditStopUnit();
      const cur = Math.max(1, Number(this.stepEditStopValue()) || 1);
      const values = [];
      if (d.stopType === 'BY_ROUNDS' || d.stopType === 'BY_PER_TRACK') {
        for (let i = 1; i <= 30; i += 1) values.push(i);
      } else if (d.stopType === 'BY_TOTAL_PLAYS') {
        for (let i = 1; i <= 100; i += 1) values.push(i);
      } else {
        for (let m = 1; m <= 60; m += 1) values.push(m);
        for (let m = 65; m <= 240; m += 5) values.push(m);
      }
      if (!values.includes(cur)) {
        values.push(cur);
        values.sort((a, b) => a - b);
      }
      const options = values.map((v) => ({ value: v, label: v + ' ' + unit }));
      this._openWheelWithOptions(this.stepEditValueLabel(), '', options, cur, (v) => {
        this.setStepEditStopValue(String(v));
        this.scheduleStepPreview();
      });
    },

    openStepMaxDurationWheel() {
      const cur = Number(this.stepEditDraft.maxDuration) > 0 ? Math.round(Number(this.stepEditDraft.maxDuration)) : 0;
      const values = [0];
      for (let m = 5; m <= 240; m += 5) values.push(m);
      if (cur > 0 && !values.includes(cur)) {
        values.push(cur);
        values.sort((a, b) => a - b);
      }
      const options = values.map((v) => ({ value: v, label: v <= 0 ? '不限' : (v + ' 分') }));
      this._openWheelWithOptions('时长上限', '可选，防止单步播太久', options, cur, (v) => {
        this.stepEditDraft.maxDuration = Number(v) <= 0 ? '' : String(Number(v));
      });
    },

    openStepSpeedWheel() {
      const curPct = Math.round(Math.min(2, Math.max(0.5, Number(this.stepEditDraft.speed) || 1)) * 20) * 5;
      const options = [];
      for (let pct = 50; pct <= 200; pct += 5) {
        options.push({ value: pct, label: (pct / 100).toFixed(2) + 'x' });
      }
      this._openWheelWithOptions('播放速度', '0.50x – 2.00x', options, curPct, (v) => {
        const next = Number((Number(v) / 100).toFixed(2));
        this.stepEditDraft.speed = next;
        this.stepEditDraft.followFolderSpeed = Math.abs(next - 1) < 0.001;
        this.scheduleStepPreview();
      });
    },

    openStepGapWheel() {
      const curHalf = Math.round(this.stepEditGapSecNum() * 2);
      const values = [0];
      for (let i = 1; i <= 60; i += 1) values.push(i);
      for (let s = 35; s <= 120; s += 5) values.push(s * 2);
      if (curHalf > 0 && !values.includes(curHalf)) {
        values.push(curHalf);
        values.sort((a, b) => a - b);
      }
      const options = values.map((h) => {
        const sec = h / 2;
        return {
          value: h,
          label: sec <= 0 ? '不停顿' : (Number.isInteger(sec) ? (sec + ' 秒') : (sec.toFixed(1) + ' 秒'))
        };
      });
      this._openWheelWithOptions('跟读停顿', '单位：秒（0.5 秒步进）', options, curHalf, (v) => {
        const sec = Number(v) / 2;
        this.stepEditDraft.gapMsText = sec <= 0
          ? ''
          : (Number.isInteger(sec) ? String(sec) : sec.toFixed(1));
      });
    },

    parseModeParams(raw) {
      if (!raw) return { stepSpeeds: [], gapMs: 0 };
      try {
        const obj = JSON.parse(raw) || {};
        const speeds = Array.isArray(obj.stepSpeeds)
          ? obj.stepSpeeds
            .map((v) => Number(v))
            .filter((v) => Number.isFinite(v) && v >= 0.5 && v <= 2)
          : [];
        return { stepSpeeds: speeds, gapMs: Math.max(0, Number(obj.gapMs) || 0) };
      } catch (e) {
        return { stepSpeeds: [], gapMs: 0 };
      }
    },

    buildModeParamsJson(speedsText, gapSecText) {
      const speeds = String(speedsText || '')
        .split(/[,，\s]+/)
        .map((v) => Number(v))
        .filter((v) => Number.isFinite(v) && v >= 0.5 && v <= 2)
        .slice(0, 20)
        .map((v) => Math.round(v * 100) / 100);
      const gapMs = Math.round(Math.max(0, Math.min(600, Number(gapSecText) || 0)) * 1000);
      if (speeds.length === 0 && gapMs === 0) return null;
      const obj = {};
      if (speeds.length) obj.stepSpeeds = speeds;
      if (gapMs > 0) obj.gapMs = gapMs;
      return JSON.stringify(obj);
    },

    todayIso() {
      const d = new Date();
      const m = String(d.getMonth() + 1).padStart(2, '0');
      const day = String(d.getDate()).padStart(2, '0');
      return d.getFullYear() + '-' + m + '-' + day;
    },

    slidingRuntimeMatchesWindow(p) {
      if (!p) return false;
      if (p.windowCursorIndex === null || p.windowCursorIndex === undefined) return true;
      return Number(p.windowCursorIndex) === Math.max(0, Number(p.cursorIndex) || 0);
    },

    planCrossDay(p) {
      const today = this.todayIso();
      const last = p.lastPlayedDate || '';
      if (p.playMode === 'SLIDING_WINDOW' && p.windowAdvance === 'DAILY' && last && last < today) {
        const played = Math.max(1, Number(p.windowPlayedDays) || 0);
        const everyN = Math.max(1, Number(p.advanceEveryNDays) || 1);
        if (played >= everyN) {
          const total = Math.max(0, Number(p.trackCount) || Number(p.totalTrackCount) || 0);
          const win = Math.max(1, Number(p.windowSize) || 1);
          const step = Math.max(1, Number(p.stepSize) || 1);
          const rawCursor = Math.max(0, Number(p.cursorIndex) || 0);
          if (total > 0) {
            const start = Math.min(rawCursor, total - 1);
            // 触底（start + window >= total）时引擎原地停留，不得显示跨日待推进或前移假象
            if (start + win >= total) {
              return { pending: false, cursor: start, day: 0 };
            }
            const nextCursor = Math.min(start + step, total - 1);
            return { pending: nextCursor !== start, cursor: nextCursor, day: 0 };
          }
          return { pending: true, cursor: rawCursor + step, day: 0 };
        }
      }
      if (p.playMode === 'EBBINGHAUS') {
        const ebbLast = [p.ebbinghausLastAdvanceDate, p.lastPlayedDate]
          .filter((s) => typeof s === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(s))
          .sort()
          .pop() || '';
        const baseDay = Math.max(0, Number(p.ebbinghausDayIndex) || 0);
        if (ebbLast && ebbLast < today) {
          return { pending: true, cursor: Math.max(0, Number(p.cursorIndex) || 0), day: baseDay + 1 };
        }
        return { pending: false, cursor: Math.max(0, Number(p.cursorIndex) || 0), day: baseDay };
      }
      return { pending: false, cursor: Math.max(0, Number(p.cursorIndex) || 0), day: Math.max(0, Number(p.ebbinghausDayIndex) || 0) };
    },

    slidingWindowPreview(p) {
      const total = Number(p.trackCount) || Number(p.totalTrackCount) || 0;
      if (!total) return '';
      const w = Math.max(1, Number(p.windowSize) || 1);
      const s = Math.max(1, Number(p.stepSize) || 1);
      const cross = this.planCrossDay(p);
      const c = cross.pending
        ? cross.cursor
        : Math.min(total - 1, Math.max(0, (Number(p.cursorInput) || 1) - 1));
      const endEx = Math.min(c + w, total);
      const count = Math.max(0, endEx - c);
      let oldCount = 0;
      let newCount = count;
      if (c > 0 && s < w) {
        const prevEnd = Math.max(0, c - s) + w;
        oldCount = 0;
        for (let i = c; i < endEx; i++) {
          if (i < prevEnd) oldCount++;
        }
        newCount = count - oldCount;
      }
      const oldRep = Math.max(1, Number(p.oldTrackRepeat) || 1);
      const newRep = Math.max(1, Number(p.newTrackRepeat) || 1);
      return '本次窗口：旧曲 ' + oldCount + ' 首、新曲 ' + newCount + ' 首，共 ' + (oldCount * oldRep + newCount * newRep) + ' 首';
    },

    planPreview(p) {
      const effectiveMode = p.uiMode === 'SEQUENTIAL'
        ? (p.resumeEnabled ? 'SEQ_RESUME' : 'ALL')
        : p.playMode;
      const cross = this.planCrossDay(p);
      if (effectiveMode === 'SLIDING_WINDOW') {
        const total = Number(p.trackCount) || 0;
        const start = cross.pending
          ? cross.cursor + 1
          : Math.max(1, Number(p.cursorInput) || 1);
        const w = Math.max(1, Number(p.windowSize) || 3);
        const step = Math.max(1, Number(p.stepSize) || 1);
        const end = total > 0 ? Math.min(start + w - 1, total) : start + w - 1;
        const atEnd = total > 0 && start + w - 1 >= total;
        const next = atEnd ? ('停留在第 ' + start + '~' + end + ' 集（已到末尾）')
          : ('下次推进：第 ' + Math.min(start + step, total || start + step) + ' 集起');
        const runtimeOk = this.slidingRuntimeMatchesWindow(p);
        const roundSuffix = p.windowAdvance === 'BY_ROUNDS'
          ? ('｜第 ' + Math.min(Math.max(1, Number(p.targetRounds) || 1), (runtimeOk ? (Number(p.currentRound) || 0) : 0) + 1) + '/' + Math.max(1, Number(p.targetRounds) || 1) + ' 遍')
          : '';
        const winIdx = runtimeOk ? (Number(p.trackIndexInWindow) || 0) : 0;
        const slidingResume = this.isSlidingResumeEnabled(p);
        const winSuffix = (slidingResume && !cross.pending && winIdx > 0) ? ('｜窗内第 ' + (winIdx + 1) + ' 首') : '';
        return '共 ' + total + ' 集｜本次第 ' + start + '~' + end + ' 集' + roundSuffix + winSuffix + '｜' + next +
          (cross.pending ? '｜跨日待推进' : '');
      }
      if (effectiveMode === 'EBBINGHAUS') {
        const day = cross.pending ? cross.day + 1 : Math.max(0, Number(p.ebbinghausDayIndex) || 0) + 1;
        return '当前学习日：第 ' + day + ' 天' + (cross.pending ? '｜跨日待推进' : '');
      }
      if (effectiveMode === 'SEQ_RESUME') {
        return '当前进度：第 ' + (Math.max(1, Number(p.cursorInput) || 1)) + ' 集';
      }
      return '从头播放';
    },

    planTotalCount(p) {
      return Math.max(0, Number(p && p.trackCount) || Number(p && p.totalTrackCount) || 0);
    },

    planStepperHasTotal(p) {
      return this.planTotalCount(p) > 0;
    },

    planStepperValue(p) {
      const rawCur = (Number(p && p.cursorIndex) || 0) + 1;
      const total = this.planTotalCount(p);
      const cur = total > 0 ? Math.min(total, Math.max(1, rawCur)) : Math.max(1, rawCur);
      return total > 0 ? (cur + '/' + total) : ('第' + cur + '集');
    },

    planLibModeLabel(plan) {
      if (!plan) return '';
      if (plan.playMode === 'ALL') return '顺序';
      if (plan.playMode === 'SEQ_RESUME') return '顺序 · 续播';
      if (plan.playMode === 'SHUFFLE') return '随机';
      if (plan.playMode === 'SLIDING_WINDOW') {
        return this.isSlidingResumeEnabled(plan) ? '滑窗 · 续播' : '滑窗';
      }
      if (plan.playMode === 'EBBINGHAUS') return '艾宾浩斯';
      return plan.playMode || '';
    },

    planProgressText(p) {
      if (!p) return '';
      if (p.playMode === 'SEQ_RESUME') {
        return '第 ' + ((Number(p.cursorIndex) || 0) + 1) + ' 集 ' + this.formatMs(Number(p.positionMs) || 0);
      }
      if (p.playMode === 'SLIDING_WINDOW') {
        const slidingResume = this.isSlidingResumeEnabled(p);
        const runtimeOk = this.slidingRuntimeMatchesWindow(p);
        const winIdx = runtimeOk ? (Number(p.trackIndexInWindow) || 0) : 0;
        const winText = (slidingResume && winIdx > 0) ? (' · 窗内第 ' + (winIdx + 1) + ' 首') : '';
        const posMs = Number(p.positionMs) || 0;
        const posText = (slidingResume && posMs > 0) ? (' · ' + this.formatMs(posMs)) : '';
        if (p.windowAdvance === 'BY_ROUNDS') {
          const mp = this.planModeParams(p);
          const target = Math.max(1, Number(p.targetRounds) || mp.targetRounds || 1);
          const cur = Math.min(target, (runtimeOk ? (Number(p.currentRound) || 0) : 0) + 1);
          return '起始第 ' + ((Number(p.cursorIndex) || 0) + 1) + ' 集 · 第 ' + cur + '/' + target + ' 遍' + winText + posText;
        }
        return '起始第 ' + ((Number(p.cursorIndex) || 0) + 1) + ' 集' + winText + posText;
      }
      if (p.playMode === 'EBBINGHAUS') {
        return '学习日 ' + (Math.max(0, Number(p.ebbinghausDayIndex) || 0) + 1);
      }
      return '从头播放';
    },

    planEditorProgressText() {
      const saved = this.planById(this.planEditPlanId);
      if (!saved) return '';
      return '当前进度：' + this.planProgressText(saved);
    },

    planCardMeta(p) {
      const mode = this.planLibModeLabel(p);
      const slotCount = this.planSharedSlots(p).length;
      const slotSuffix = slotCount > 0 ? (slotCount + '处时段') : '未排程';
      if (p.playMode === 'EBBINGHAUS') {
        const cross = this.planCrossDay(p);
        const day = cross.pending ? cross.day + 1 : Math.max(0, Number(p.ebbinghausDayIndex) || 0) + 1;
        return mode + ' · 学习日 ' + day + (cross.pending ? ' · 跨日待推进' : '') + ' · ' + slotSuffix;
      }
      return mode + ' · ' + slotSuffix;
    },

    openPlanEditor(p, stepId) {
      if (!p) return;
      const mp = this.planModeParams(p);
      const savedAdvance = p.windowAdvance || 'DAILY';
      const savedTargetRounds = Math.min(99, Math.max(1, Number(p.targetRounds) || mp.targetRounds || 1));
      const savedRewindSec = Math.min(600, Math.max(3, Number(p.resumeRewindSec) || mp.resumeRewindSec || 3));
      const rawMode = p.playMode || 'ALL';
      const uiMode = (rawMode === 'ALL' || rawMode === 'SEQ_RESUME') ? 'SEQUENTIAL' : rawMode;
      const resumeEnabled = rawMode === 'SEQ_RESUME';
      const slidingResumeEnabled = rawMode === 'SLIDING_WINDOW'
        ? this.isSlidingResumeEnabled(p)
        : true;
      const runtimeMatches = this.slidingRuntimeMatchesWindow(p);
      this.planEditPlanId = Number(p.id);
      this.planEditStepId = Number(stepId) || 0;
      this.planEditDraft = {
        id: Number(p.id),
        name: p.name || '',
        sourceUri: p.sourceUri || '',
        targetType: p.targetType || 'FOLDER',
        rangeStart: Math.max(1, Number(p.rangeStart) || 1),
        rangeEnd: Math.max(1, Number(p.rangeEnd) || Number(p.totalTrackCount) || 1),
        trackIds: Array.isArray(p.trackIds) ? p.trackIds.map(Number) : [],
        selectedCount: Array.isArray(p.trackIds) ? p.trackIds.length : 0,
        playMode: rawMode,
        uiMode: uiMode,
        originalUiMode: uiMode,
        draftByMode: {},
        resumeEnabled: resumeEnabled,
        slidingResumeEnabled: slidingResumeEnabled,
        windowSize: Math.max(1, Number(p.windowSize) || 3),
        originalWindowSize: Math.max(1, Number(p.windowSize) || 3),
        stepSize: Math.max(1, Number(p.stepSize) || 1),
        originalStepSize: Math.max(1, Number(p.stepSize) || 1),
        cursorInput: (Number(p.cursorIndex) || 0) + 1,
        originalCursorInput: (Number(p.cursorIndex) || 0) + 1,
        dayInput: Math.max(0, Number(p.ebbinghausDayIndex) || 0) + 1,
        windowAdvance: savedAdvance,
        originalWindowAdvance: savedAdvance,
        advanceEveryNDays: Math.min(99, Math.max(1, Number(p.advanceEveryNDays) || 1)),
        targetRounds: savedAdvance === 'BY_ROUNDS' ? savedTargetRounds : (savedTargetRounds > 1 ? savedTargetRounds : 3),
        currentRound: runtimeMatches ? (Number(p.currentRound) || 0) : 0,
        trackIndexInWindow: runtimeMatches ? (Number(p.trackIndexInWindow) || 0) : 0,
        windowCursorIndex: p.windowCursorIndex == null ? null : Number(p.windowCursorIndex),
        resumeRewindSec: savedRewindSec,
        rawModeParamsJson: p.modeParamsJson || '',
        oldTrackRepeat: Math.min(10, Math.max(1, Number(p.oldTrackRepeat) || 1)),
        originalOldTrackRepeat: Math.min(10, Math.max(1, Number(p.oldTrackRepeat) || 1)),
        newTrackRepeat: Math.min(10, Math.max(1, Number(p.newTrackRepeat) || 1)),
        originalNewTrackRepeat: Math.min(10, Math.max(1, Number(p.newTrackRepeat) || 1)),
        continueDaily: false,
        ebDailyNewInput: Math.min(99, Math.max(1, Number(mp.dailyNew) || 1)),
        ebIntervalsInput: (mp.intervals || []).join(', '),
        ebReviewRepeatInput: Math.min(10, Math.max(1, Number(mp.reviewRepeat) || 1)),
        ebNewRepeatInput: Math.min(10, Math.max(1, Number(mp.newRepeat == null ? 1 : mp.newRepeat) || 1)),
        // 供 planPreview / slidingWindowPreview 复用
        cursorIndex: Number(p.cursorIndex) || 0,
        ebbinghausDayIndex: Math.max(0, Number(p.ebbinghausDayIndex) || 0),
        lastPlayedDate: p.lastPlayedDate || '',
        ebbinghausLastAdvanceDate: p.ebbinghausLastAdvanceDate || '',
        windowPlayedDays: Math.min(99, Math.max(0, Number(p.windowPlayedDays) || 0)),
        trackCount: Number(p.trackCount) || 0,
        totalTrackCount: Number(p.totalTrackCount) || Number(p.trackCount) || 0
      };
      this.planSlidingAdvOpen = false;
      this.planEbAdvOpen = false;
      this.planDetailDialog = null;
      this.planTargetBeforePicker = p.targetType || 'FOLDER';
      this.planEditOpen = true;
    },

    _snapshotPlanModeDraft(d) {
      return {
        resumeEnabled: !!d.resumeEnabled,
        slidingResumeEnabled: d.slidingResumeEnabled !== false,
        windowSize: d.windowSize,
        stepSize: d.stepSize,
        cursorInput: d.cursorInput,
        dayInput: d.dayInput,
        windowAdvance: d.windowAdvance,
        advanceEveryNDays: d.advanceEveryNDays,
        targetRounds: d.targetRounds,
        resumeRewindSec: d.resumeRewindSec,
        oldTrackRepeat: d.oldTrackRepeat,
        newTrackRepeat: d.newTrackRepeat,
        ebDailyNewInput: d.ebDailyNewInput,
        ebIntervalsInput: d.ebIntervalsInput,
        ebReviewRepeatInput: d.ebReviewRepeatInput,
        ebNewRepeatInput: d.ebNewRepeatInput
      };
    },

    _cleanPlanModeDraft(uiMode) {
      return {
        resumeEnabled: uiMode === 'SEQUENTIAL',
        slidingResumeEnabled: true,
        windowSize: 3,
        stepSize: 1,
        cursorInput: 1,
        dayInput: 1,
        windowAdvance: 'DAILY',
        advanceEveryNDays: 1,
        targetRounds: 3,
        resumeRewindSec: 3,
        oldTrackRepeat: 1,
        newTrackRepeat: 1,
        ebDailyNewInput: 1,
        ebIntervalsInput: '1, 2, 4, 7, 15',
        ebReviewRepeatInput: 1,
        ebNewRepeatInput: 1
      };
    },

    selectPlanEditorMode(uiMode) {
      const d = this.planEditDraft;
      if (!d || d.uiMode === uiMode) return;
      if (!d.draftByMode || typeof d.draftByMode !== 'object') d.draftByMode = {};
      // 仅在弹窗内存暂存当前大模式草稿，绝不提前写库；切回原模式时完整还原
      d.draftByMode[d.uiMode] = this._snapshotPlanModeDraft(d);
      const next = d.draftByMode[uiMode] || this._cleanPlanModeDraft(uiMode);
      d.resumeEnabled = next.resumeEnabled;
      d.slidingResumeEnabled = next.slidingResumeEnabled;
      d.windowSize = next.windowSize;
      d.stepSize = next.stepSize;
      d.cursorInput = next.cursorInput;
      d.dayInput = next.dayInput;
      d.windowAdvance = next.windowAdvance;
      d.advanceEveryNDays = next.advanceEveryNDays;
      d.targetRounds = next.targetRounds;
      d.resumeRewindSec = next.resumeRewindSec;
      d.oldTrackRepeat = next.oldTrackRepeat;
      d.newTrackRepeat = next.newTrackRepeat;
      d.ebDailyNewInput = next.ebDailyNewInput;
      d.ebIntervalsInput = next.ebIntervalsInput;
      d.ebReviewRepeatInput = next.ebReviewRepeatInput;
      d.ebNewRepeatInput = next.ebNewRepeatInput;
      d.uiMode = uiMode;
      d.playMode = uiMode === 'SEQUENTIAL'
        ? (d.resumeEnabled ? 'SEQ_RESUME' : 'ALL')
        : uiMode;
      this.planSlidingAdvOpen = false;
      this.planEbAdvOpen = false;
    },

    planEditorMaxCursor() {
      const d = this.planEditDraft;
      if (!d) return 9999;
      let total = 0;
      if (d.targetType === 'SPECIFIC_TRACKS') {
        total = Array.isArray(d.trackIds) ? d.trackIds.length : (Number(d.selectedCount) || 0);
      } else if (d.targetType === 'TRACK_RANGE') {
        const s = Math.max(1, Number(d.rangeStart) || 1);
        const e = Math.max(s, Number(d.rangeEnd) || Number(d.totalTrackCount) || s);
        const cap = Number(d.totalTrackCount) || 0;
        total = cap > 0 ? Math.max(0, Math.min(e, cap) - s + 1) : (e - s + 1);
      } else {
        total = Number(d.trackCount) || Number(d.totalTrackCount) || 0;
      }
      return total > 0 ? total : 9999;
    },

    planEditorWillResetSliding() {
      const d = this.planEditDraft;
      if (!d || d.uiMode !== 'SLIDING_WINDOW') return false;
      if (d.originalUiMode && d.originalUiMode !== 'SLIDING_WINDOW') return true;
      const win = Math.min(99, Math.max(1, Number(d.windowSize) || 1));
      const step = Math.min(99, Math.max(1, Number(d.stepSize) || 1));
      const oldRep = Math.min(10, Math.max(1, Number(d.oldTrackRepeat) || 1));
      const newRep = Math.min(10, Math.max(1, Number(d.newTrackRepeat) || 1));
      const cur = Math.min(this.planEditorMaxCursor(), Math.max(1, Number(d.cursorInput) || 1));
      return d.windowAdvance !== d.originalWindowAdvance ||
        win !== Number(d.originalWindowSize) ||
        step !== Number(d.originalStepSize) ||
        oldRep !== Number(d.originalOldTrackRepeat) ||
        newRep !== Number(d.originalNewTrackRepeat) ||
        cur !== Number(d.originalCursorInput);
    },

    planEditorWindowWillResetDays() {
      const d = this.planEditDraft;
      if (!d || d.uiMode !== 'SLIDING_WINDOW') return false;
      if (d.originalWindowAdvance !== 'DAILY' && d.windowAdvance !== 'DAILY') return false;
      return this.planEditorWillResetSliding();
    },

    planEditorRoundsSubtitle() {
      const d = this.planEditDraft;
      if (!d) return '';
      const target = Math.max(1, Number(d.targetRounds) || 1);
      if (this.planEditorWillResetSliding()) {
        return '第 1/' + target + ' 遍 · 跨天不清零';
      }
      const cur = Math.min(target, (Number(d.currentRound) || 0) + 1);
      return '第 ' + cur + '/' + target + ' 遍 · 跨天不清零';
    },

    planEditorCanResetWindow() {
      const d = this.planEditDraft;
      if (!d || d.uiMode !== 'SLIDING_WINDOW') return false;
      if (d.originalUiMode && d.originalUiMode !== 'SLIDING_WINDOW') return false;
      return d.windowAdvance === d.originalWindowAdvance &&
        (d.windowAdvance === 'DAILY' || d.windowAdvance === 'BY_ROUNDS');
    },

    planEditorPlayedDaysText() {
      const d = this.planEditDraft;
      if (!d) return '';
      const everyN = Math.max(1, Number(d.advanceEveryNDays) || 1);
      if (this.planEditorWindowWillResetDays()) {
        return '保存后 0 / ' + everyN + ' 天';
      }
      return '本窗已播 ' + Math.min(99, Math.max(0, Number(d.windowPlayedDays) || 0)) + ' / ' + everyN + ' 天';
    },

    selectPlanWindowAdvance(adv) {
      if (!this.planEditDraft) return;
      this.planEditDraft.windowAdvance = adv;
      if (adv === 'BY_ROUNDS' && this.planEditDraft.originalWindowAdvance !== 'BY_ROUNDS' && (Number(this.planEditDraft.targetRounds) || 0) <= 1) {
        this.planEditDraft.targetRounds = 3;
      }
      if (adv !== 'DAILY') {
        this.planEditDraft.continueDaily = false;
      }
    },

    stepPlanTargetRounds(delta) {
      if (!this.planEditDraft) return;
      const cur = Number(this.planEditDraft.targetRounds) || 3;
      this.planEditDraft.targetRounds = Math.min(99, Math.max(1, cur + delta));
    },

    closePlanEditor() {
      this.planEditOpen = false;
      this.planEditDraft = null;
      this.planEditPlanId = 0;
      this.planEditStepId = 0;
      this.planSlidingAdvOpen = false;
      this.planEbAdvOpen = false;
      this.planDetailDialog = null;
    },

    selectPlanTarget(type) {
      if (!this.planEditDraft) return;
      if (type === 'SPECIFIC_TRACKS') {
        this.planTargetBeforePicker = this.planEditDraft.targetType || 'FOLDER';
        this.planEditDraft.targetType = 'SPECIFIC_TRACKS';
        this.openPlanTrackPickerFromEditor();
        return;
      }
      this.planEditDraft.targetType = type;
    },

    closePlanTrackPicker() {
      this.planTrackPickerOpen = false;
      if (this.planEditOpen && this.planEditDraft &&
          this.planEditDraft.targetType === 'SPECIFIC_TRACKS' &&
          this.planTargetBeforePicker && this.planTargetBeforePicker !== 'SPECIFIC_TRACKS' &&
          (this.planEditDraft.selectedCount || 0) === 0) {
        this.planEditDraft.targetType = this.planTargetBeforePicker;
      }
    },

    changePlanSourceFromEditor() {
      const p = this.planById(this.planEditPlanId);
      if (!p) return;
      const stepId = this.planEditStepId;
      this.closePlanEditor();
      this.openPlanSourcePicker(p, stepId);
    },

    openPlanTrackPickerFromEditor() {
      const p = this.planById(this.planEditPlanId);
      if (!p || !this.planEditDraft) return;
      this.openTrackPicker(p, this.planEditDraft.trackIds);
    },

    async resetEbbinghausProgressDraft() {
      const p = this.planById(this.planEditPlanId);
      if (!p) return;
      await this.resetEbbinghausProgress(p);
      if (this.planEditDraft) {
        this.planEditDraft.dayInput = 1;
        this.planEditDraft.ebbinghausDayIndex = 0;
      }
    },

    async resetSlidingWindowProgressDraft() {
      const d = this.planEditDraft;
      if (!d) return;
      const planId = Number(this.planEditPlanId || d.id);
      if (!planId) return;
      const adv = d.windowAdvance || d.originalWindowAdvance || 'DAILY';
      this.openConfirmDialog({
        title: '重置本窗进度',
        message: '将清零当前窗口的已播遍数、已播天数与曲目断点，起始集数保持不变。',
        confirmText: '重置',
        danger: true,
        onConfirm: async () => {
          const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
          await this.cmd('RESET_SLIDING_PROGRESS', { planId: planId });
          if (this.lastCmdError) return;
          // 立刻刷新当前打开的编辑弹窗与内存计划进度，无需关窗重开
          if (this.planEditDraft && Number(this.planEditDraft.id) === planId) {
            this.planEditDraft.currentRound = 0;
            this.planEditDraft.trackIndexInWindow = 0;
            this.planEditDraft.windowPlayedDays = 0;
            this.planEditDraft.lastPlayedDate = '';
            this.planEditDraft.windowCursorIndex = null;
          }
          if (this.scheduleState && Array.isArray(this.scheduleState.plans)) {
            this.scheduleState.plans = this.scheduleState.plans.map((item) =>
              Number(item.id) === planId
                ? { ...item, currentRound: 0, trackIndexInWindow: 0, windowPlayedDays: 0, lastPlayedDate: null, positionMs: 0, windowCursorIndex: null }
                : item
            );
          }
          this._schedulePostWriteFallback(baseRev);
          if (adv === 'BY_ROUNDS') {
            this.toast('已重置本窗进度，将从第 1 遍重头播放');
          } else if (adv === 'DAILY') {
            this.toast('已重置本窗进度，将从第 1 天重头计次');
          } else {
            this.toast('已重置本窗进度');
          }
        }
      });
    },

    async savePlanEditor() {
      const d = this.planEditDraft;
      if (!d) return;
      const isSeq = d.uiMode === 'SEQUENTIAL';
      const effectivePlayMode = isSeq
        ? (d.resumeEnabled ? 'SEQ_RESUME' : 'ALL')
        : d.uiMode;
      const mergedParams = this.parsePlanModeRaw(d.rawModeParamsJson);
      const safeRewind = Math.min(600, Math.max(3, Number(d.resumeRewindSec) || 3));
      mergedParams.resumeRewindSec = safeRewind;
      if (isSeq) {
        mergedParams.loopAtEnd = true;
        mergedParams.resumeEnabled = !!d.resumeEnabled;
      } else if (effectivePlayMode === 'SLIDING_WINDOW') {
        mergedParams.resumeEnabled = d.slidingResumeEnabled !== false;
      }
      const payload = {
        id: d.id,
        name: String(d.name || '').trim(),
        playMode: effectivePlayMode,
        continueDaily: false,
        resumeRewindSec: safeRewind
      };
      if (isSeq) {
        payload.resumeEnabled = !!d.resumeEnabled;
      } else if (effectivePlayMode === 'SLIDING_WINDOW') {
        payload.resumeEnabled = d.slidingResumeEnabled !== false;
      }
      if (d.targetType === 'TRACK_RANGE') {
        payload.targetType = 'TRACK_RANGE';
        payload.rangeStart = Math.max(1, Number(d.rangeStart) || 1);
        payload.rangeEnd = Math.max(1, Number(d.rangeEnd) || Number(d.totalTrackCount) || 1);
      } else if (d.targetType === 'SPECIFIC_TRACKS') {
        payload.targetType = 'SPECIFIC_TRACKS';
        payload.trackIds = (d.trackIds || []).map(Number);
      } else {
        payload.targetType = 'FOLDER';
      }
      const crossGroupModeChanged = d.originalUiMode && d.originalUiMode !== d.uiMode;
      if (effectivePlayMode === 'SLIDING_WINDOW') {
        const rawCur = Math.max(0, (Number(d.cursorInput) || 1) - 1);
        const maxCur = this.planEditorMaxCursor();
        payload.cursorIndex = maxCur < 9999 ? Math.min(maxCur - 1, rawCur) : rawCur;
      } else if (crossGroupModeChanged) {
        payload.cursorIndex = 0;
      }
      if (effectivePlayMode === 'SLIDING_WINDOW') {
        payload.windowSize = Math.min(99, Math.max(1, Number(d.windowSize) || 1));
        payload.stepSize = Math.min(99, Math.max(1, Number(d.stepSize) || 1));
        payload.windowAdvance = d.windowAdvance || 'DAILY';
        payload.advanceEveryNDays = Math.min(99, Math.max(1, Number(d.advanceEveryNDays) || 1));
        // 已播天数为只读进度，编辑器不再回传覆盖库内值
        payload.oldTrackRepeat = Math.min(10, Math.max(1, Number(d.oldTrackRepeat) || 1));
        payload.newTrackRepeat = Math.min(10, Math.max(1, Number(d.newTrackRepeat) || 1));
        if (payload.windowAdvance === 'BY_ROUNDS') {
          const safeRounds = Math.min(99, Math.max(1, Number(d.targetRounds) || 3));
          mergedParams.targetRounds = safeRounds;
          payload.targetRounds = safeRounds;
        }
      }
      if (effectivePlayMode === 'EBBINGHAUS') {
        payload.ebbinghausDayIndex = Math.min(9998, Math.max(0, (Number(d.dayInput) || 1) - 1));
        mergedParams.dailyNew = Math.min(99, Math.max(1, Number(d.ebDailyNewInput) || 1));
        mergedParams.intervals = this.parseIntervalsInput(d.ebIntervalsInput);
        mergedParams.reviewRepeat = Math.min(10, Math.max(1, Number(d.ebReviewRepeatInput) || 1));
        mergedParams.newRepeat = Math.min(10, Math.max(1, Number(d.ebNewRepeatInput) || 1));
      }
      payload.modeParamsJson = JSON.stringify(mergedParams);
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      await this.runCmd('savePlan', 'UPSERT_PLAN', payload, { success: '计划已保存' });
      if (this.lastCmdError) return;
      this.closePlanEditor();
      this._schedulePostWriteFallback(baseRev);
    },

    openActionMenu(title, items) {
      this.actionMenuTitle = title;
      this.actionMenuItems = items || [];
      this.actionMenuOpen = true;
    },

    runActionMenuItem(item) {
      this.actionMenuOpen = false;
      if (item && typeof item.action === 'function') item.action();
    },

    scheduleSlotTemplates(table) {
      const target = table || this.schedMode;
      return target === 'HOLIDAY' ? SCHEDULE_HOLIDAY_TEMPLATES : SCHEDULE_REGULAR_TEMPLATES;
    },

    hasAnyScheduleSlots() {
      return ((this.scheduleState && this.scheduleState.slots) || []).length > 0;
    },

    scheduleEmptyState() {
      if (this.selectionMode) return 'none';
      if (this.slotsOfMode(this.schedMode).length === 0) return 'whole_empty';
      if (this.modeSlots().length === 0) return 'day_empty';
      return 'none';
    },

    showEmptyScheduleTemplates() {
      return this.scheduleEmptyState() === 'whole_empty';
    },

    showEmptyDayHint() {
      return this.scheduleEmptyState() === 'day_empty';
    },

    showHomeTemplateGuide() {
      return !this.isGloballyPaused() && !this.hasAnyScheduleSlots();
    },

    /** 仅预填新建时段弹层（含样板 daysOfWeek），绝不自动向设备发送写库指令 */
    applyScheduleTemplate(tpl) {
      if (!tpl || !tpl.startTime || !tpl.name) return;
      this.newSlotTime = tpl.startTime;
      this.newSlotLabel = tpl.name;
      this.newSlotDays = this.normalizeDaysWithFallback(tpl.daysOfWeek);
      this.newSlotError = '';
      this.newSlotSpeakerVol = '';
      this.newSlotHeadsetVol = '';
      const badge = this.formatDaysBadge(this.newSlotDays);
      this.newSlotTemplateHint = '已套用样板 · 建议 ' + tpl.startTime + ' - ' + tpl.endTime + '（' + badge + '，添加后生效）';
      this.addSlotSheetOpen = true;
    },

    openAddSlotSheet() {
      this.newSlotDays = this.defaultDaysForNewSlot(this.schedMode);
      this.newSlotError = '';
      this.newSlotSpeakerVol = '';
      this.newSlotHeadsetVol = '';
      this.newSlotTemplateHint = '';
      this.addSlotSheetOpen = true;
    },

    isSlotDraftDaySelected(target, day) {
      const arr = target === 'add' ? this.newSlotDays : (this.slotEditDraft && this.slotEditDraft.daysOfWeek);
      return this.normalizeDaysOfWeek(arr).includes(Number(day));
    },

    toggleSlotDraftDay(target, day) {
      const n = Number(day);
      if (!Number.isInteger(n) || n < 1 || n > 7) return;
      const cur = this.normalizeDaysOfWeek(
        target === 'add' ? this.newSlotDays : (this.slotEditDraft && this.slotEditDraft.daysOfWeek)
      );
      const next = cur.includes(n) ? cur.filter((x) => x !== n) : cur.concat(n).sort((a, b) => a - b);
      if (target === 'add') {
        this.newSlotDays = next;
        this.newSlotError = '';
      } else if (this.slotEditDraft) {
        this.slotEditDraft.daysOfWeek = next;
        this.slotEditError = '';
      }
    },

    setSlotDraftDaysPreset(target, preset) {
      let next = [];
      if (preset === 'all') next = ALL_WEEKDAYS.slice();
      else if (preset === 'weekdays') next = WORK_WEEKDAYS.slice();
      else if (preset === 'weekend') next = WEEKEND_DAYS.slice();
      if (target === 'add') {
        this.newSlotDays = next;
        this.newSlotError = '';
      } else if (this.slotEditDraft) {
        this.slotEditDraft.daysOfWeek = next;
        this.slotEditError = '';
      }
    },

    async addSlot() {
      if (this.pending.addSlot) return;
      if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(this.newSlotTime || '')) {
        this.newSlotError = '请先选择触发时间';
        this.toast(this.newSlotError);
        return;
      }
      const daysOfWeek = this.normalizeDaysOfWeek(this.newSlotDays);
      if (daysOfWeek.length === 0) {
        this.newSlotError = '请至少选择一天';
        return;
      }
      const parseVol = (v, max) => {
        if (v === '' || v === null || v === undefined) return null;
        const n = Number(v);
        return Number.isFinite(n) ? Math.min(max, Math.max(0, Math.round(n))) : null;
      };
      const safetyCap = this.slotHeadsetSafetyCap();
      this.newSlotError = '';
      this.pending.addSlot = true;
      try {
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        const res = await this.cmd('UPSERT_SLOT', {
          table: this.schedMode,
          mode: this.schedMode,
          startTime: this.newSlotTime,
          daysOfWeek,
          label: this.newSlotLabel,
          enabled: true,
          speakerVolOverride: parseVol(this.newSlotSpeakerVol, 100),
          headsetVolOverride: parseVol(this.newSlotHeadsetVol, safetyCap)
        }, true);
        if (this.lastCmdError || !res) {
          this.newSlotError = (this.lastCmdError && this.lastCmdError.message) || '添加失败，请检查时间和星期';
          return;
        }
        this.newSlotLabel = '';
        this.newSlotDays = [];
        this.newSlotError = '';
        this.newSlotSpeakerVol = '';
        this.newSlotHeadsetVol = '';
        this.newSlotTemplateHint = '';
        this.addSlotSheetOpen = false;
        this._schedulePostWriteFallback(baseRev);
        this.toast('时段已添加');
      } finally {
        this.pending.addSlot = false;
      }
    },

    // ==================== 通用居中确认框 ====================

    openConfirmDialog(opts) {
      const cfg = opts || {};
      this.confirmDialog = {
        open: true,
        title: cfg.title || '请确认',
        message: cfg.message || '',
        details: Array.isArray(cfg.details) ? cfg.details : [],
        note: cfg.note || '',
        confirmText: cfg.confirmText || '确认',
        cancelText: cfg.cancelText || '取消',
        danger: cfg.danger !== false,
        onConfirm: typeof cfg.onConfirm === 'function' ? cfg.onConfirm : null
      };
    },

    closeConfirmDialog() {
      this.confirmDialog = {
        open: false,
        title: '',
        message: '',
        details: [],
        note: '',
        confirmText: '确认',
        cancelText: '取消',
        danger: true,
        onConfirm: null
      };
    },

    async submitConfirmDialog() {
      const fn = this.confirmDialog && this.confirmDialog.onConfirm;
      this.closeConfirmDialog();
      if (typeof fn === 'function') await fn();
    },

    // ==================== 时段：时/分双轮盘与本场音量 ====================

    openSlotTimeWheel(currentTime, onConfirm) {
      const source = typeof currentTime === 'string' && currentTime ? currentTime : this.newSlotTime;
      const parts = String(source || '16:25').split(':');
      const h = Number(parts[0]);
      const m = Number(parts[1]);
      this.timeWheelHour = Number.isFinite(h) ? Math.min(23, Math.max(0, Math.trunc(h))) : 16;
      this.timeWheelMinute = Number.isFinite(m) ? Math.min(55, Math.max(0, Math.round(m / 5) * 5)) : 25;
      this.timeWheelOnConfirm = typeof onConfirm === 'function'
        ? onConfirm
        : (v) => { this.newSlotTime = v; };
      this.timeWheelOpen = true;
      this.$nextTick(() => {
        if (this.$refs.hourScroller) this.$refs.hourScroller.scrollTop = this.timeWheelHour * 44;
        if (this.$refs.minuteScroller) this.$refs.minuteScroller.scrollTop = (this.timeWheelMinute / 5) * 44;
      });
    },

    onHourScroll(e) {
      const idx = Math.max(0, Math.min(23, Math.round(e.target.scrollTop / 44)));
      this.timeWheelHour = idx;
    },

    tapHourItem(h) {
      this.timeWheelHour = h;
      const el = this.$refs.hourScroller;
      if (el) el.scrollTo({ top: h * 44, behavior: 'smooth' });
    },

    onMinuteScroll(e) {
      const idx = Math.max(0, Math.min(11, Math.round(e.target.scrollTop / 44)));
      this.timeWheelMinute = idx * 5;
    },

    tapMinuteItem(m) {
      this.timeWheelMinute = m;
      const el = this.$refs.minuteScroller;
      if (el) el.scrollTo({ top: (m / 5) * 44, behavior: 'smooth' });
    },

    confirmTimeWheel() {
      const value = String(this.timeWheelHour).padStart(2, '0') + ':' +
        String(this.timeWheelMinute).padStart(2, '0');
      if (this.timeWheelOnConfirm) this.timeWheelOnConfirm(value);
      else this.newSlotTime = value;
      this.timeWheelOpen = false;
    },

    slotHeadsetSafetyCap() {
      const settings = (this.status && this.status.settings) || {};
      return Math.min(100, Math.max(10, Number(settings.headsetMaxVol) || 45));
    },

    _slotVolRef(target) {
      return target === 'add' ? 'add' : 'edit';
    },

    getSlotVolumeField(target, kind) {
      if (this._slotVolRef(target) === 'add') {
        return kind === 'headset' ? this.newSlotHeadsetVol : this.newSlotSpeakerVol;
      }
      return kind === 'headset' ? this.slotEditDraft.headsetVol : this.slotEditDraft.speakerVol;
    },

    _setSlotVolumeField(target, kind, value) {
      if (this._slotVolRef(target) === 'add') {
        if (kind === 'headset') this.newSlotHeadsetVol = value;
        else this.newSlotSpeakerVol = value;
      } else {
        if (kind === 'headset') this.slotEditDraft.headsetVol = value;
        else this.slotEditDraft.speakerVol = value;
      }
    },

    isSlotVolumeCustom(target = 'edit') {
      const spk = this.getSlotVolumeField(target, 'speaker');
      const hs = this.getSlotVolumeField(target, 'headset');
      return spk !== '' || hs !== '';
    },

    setSlotVolumeGlobal(target = 'edit') {
      this._setSlotVolumeField(target, 'speaker', '');
      this._setSlotVolumeField(target, 'headset', '');
    },

    setSlotVolumeCustom(target = 'edit') {
      const settings = (this.status && this.status.settings) || {};
      const defaultSpk = settings.speakerDefaultVol == null ? 50 : Number(settings.speakerDefaultVol);
      const defaultHs = settings.scheduleHeadsetVol == null ? 45 : Number(settings.scheduleHeadsetVol);
      if (this.getSlotVolumeField(target, 'speaker') === '') {
        this._setSlotVolumeField(target, 'speaker', Math.min(100, Math.max(0, Math.round(Number.isFinite(defaultSpk) ? defaultSpk : 50))));
      }
      if (this.getSlotVolumeField(target, 'headset') === '') {
        const safety = this.slotHeadsetSafetyCap();
        this._setSlotVolumeField(target, 'headset', Math.min(safety, Math.max(0, Math.round(Number.isFinite(defaultHs) ? defaultHs : 45))));
      }
    },

    stepSlotVolume(target, kind, delta) {
      const isHeadset = kind === 'headset';
      const max = isHeadset ? this.slotHeadsetSafetyCap() : 100;
      const settings = (this.status && this.status.settings) || {};
      const fallback = isHeadset
        ? Math.min(max, settings.scheduleHeadsetVol == null ? 45 : Number(settings.scheduleHeadsetVol))
        : (settings.speakerDefaultVol == null ? 50 : Number(settings.speakerDefaultVol));
      const raw = this.getSlotVolumeField(target, kind);
      const cur = (raw === '' || raw === null || raw === undefined) ? fallback : Number(raw);
      const next = Math.min(max, Math.max(0, Math.round((Number.isFinite(cur) ? cur : fallback) + Number(delta || 0))));
      this._setSlotVolumeField(target, kind, next);
    },

    openSlotVolumeWheel(kind, target = 'edit') {
      const isHeadset = kind === 'headset';
      const settings = (this.status && this.status.settings) || {};
      const max = isHeadset ? this.slotHeadsetSafetyCap() : 100;
      const defaultHs = settings.scheduleHeadsetVol == null ? 45 : Number(settings.scheduleHeadsetVol);
      const defaultSpk = settings.speakerDefaultVol == null ? 50 : Number(settings.speakerDefaultVol);
      const raw = this.getSlotVolumeField(target, kind);
      const current = (raw === '' || raw === null || raw === undefined)
        ? (isHeadset ? Math.min(max, defaultHs) : defaultSpk)
        : Number(raw);
      const options = [];
      for (let v = 0; v <= max; v += 1) options.push({ value: v, label: v + '%' });
      let idx = options.findIndex((o) => o.value === Math.round(current));
      if (idx < 0) idx = 0;
      this.wheelTitle = isHeadset ? '本场耳机音量' : '本场外放音量';
      this.wheelHint = isHeadset ? ('不超过安全上限 ' + max + '%') : '';
      this.wheelOptions = options;
      this.wheelSelectedIdx = idx;
      this.wheelOnConfirm = (v) => {
        this._setSlotVolumeField(target, kind, Number(v));
      };
      this.wheelOpen = true;
      this.$nextTick(() => {
        if (this.$refs.wheelScroller) this.$refs.wheelScroller.scrollTop = idx * 44;
      });
    },

    async toggleSlotEnabled(slot, enabled) {
      const key = 'slotEnabled_' + slot.id;
      if (this.pending[key]) return;
      if (this._blockWriteWithToast()) return;
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      const prev = !!slot.enabled;
      // 乐观更新开关态，失败自动回滚
      slot.enabled = !!enabled;
      this.pending[key] = true;
      try {
        await this.cmd('SET_SLOT_ENABLED', { slotId: slot.id, enabled: enabled });
        if (this.lastCmdError) {
          slot.enabled = prev;
          return;
        }
        this._schedulePostWriteFallback(baseRev);
        this.toast(enabled ? '时段已启用' : '时段已停用');
      } finally {
        this.pending[key] = false;
      }
    },

    async packSlot(slot) {
      const key = 'packSlot_' + slot.id;
      if (this.pending[key]) return;
      this.pending[key] = true;
      try {
        const res = await this.cmd('PACK_SCHEDULE_OFFLINE', { slotId: slot.id });
        if (res) this.toast('已加入预缓存队列：' + (res.enqueuedCount || 0) + ' 首');
      } finally {
        this.pending[key] = false;
      }
    },

    planSharedHint(p) {
      const refs = (this.scheduleState.slots || [])
        .filter((s) => (s.steps || []).some((st) => Number(st.planId) === Number(p.id)));
      if (refs.length === 0) return '';
      const labels = refs.slice(0, 3).map((s) => this.modeLabel(s.mode) + ' ' + s.startTime);
      const suffix = refs.length > 3 ? (' 等 ' + refs.length + ' 处') : ' 等';
      return '与 ' + labels.join('、') + suffix + '共用进度，修改窗口与起始集数将同步生效；更换目录将自动独立拆分';
    },

    openSlotEditor(slot) {
      this.slotEditDraft = {
        id: Number(slot.id),
        mode: slot.mode,
        startTime: slot.startTime,
        daysOfWeek: this.normalizeDaysWithFallback(slot.daysOfWeek),
        label: slot.label || '',
        enabled: slot.enabled !== false,
        speakerVol: slot.speakerVolOverride == null ? '' : String(slot.speakerVolOverride),
        headsetVol: slot.headsetVolOverride == null ? '' : String(slot.headsetVolOverride)
      };
      this.slotEditError = '';
      this.slotEditOpen = true;
    },

    async saveSlotEdit() {
      if (this.pending.saveSlot) return;
      const d = this.slotEditDraft;
      if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(d.startTime || '')) {
        this.slotEditError = '请选择触发时间';
        return;
      }
      const daysOfWeek = this.normalizeDaysOfWeek(d.daysOfWeek);
      if (daysOfWeek.length === 0) {
        this.slotEditError = '请至少选择一天';
        return;
      }
      this.slotEditError = '';
      this.pending.saveSlot = true;
      try {
        const parseVol = (v, max) => {
          if (v === '' || v === null || v === undefined) return null;
          const n = Number(v);
          return Number.isFinite(n) ? Math.min(max, Math.max(0, Math.round(n))) : null;
        };
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        await this.cmd('UPSERT_SLOT', {
          id: d.id,
          table: d.mode,
          mode: d.mode,
          startTime: d.startTime,
          daysOfWeek,
          label: d.label,
          enabled: d.enabled !== false,
          speakerVolOverride: parseVol(d.speakerVol, 100),
          headsetVolOverride: parseVol(d.headsetVol, this.slotHeadsetSafetyCap())
        }, true);
        if (this.lastCmdError) {
          this.slotEditError = (this.lastCmdError && this.lastCmdError.message) || '保存失败，请检查时间和星期';
          return;
        }
        this.slotEditOpen = false;
        this.slotEditError = '';
        this._schedulePostWriteFallback(baseRev);
        this.toast('时段已更新');
      } finally {
        this.pending.saveSlot = false;
      }
    },

    async deleteSlot(slot) {
      const key = 'deleteSlot_' + slot.id;
      if (this.pending[key]) return;
      this.openConfirmDialog({
        title: '删除时段',
        message: '确认删除时段 ' + slot.startTime + ' 及其全部步骤？删除后不可恢复。',
        confirmText: '删除',
        danger: true,
        onConfirm: async () => {
          this.pending[key] = true;
          const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
          try {
            await this.cmd('DELETE_SLOT', { slotId: slot.id });
            if (this.lastCmdError) return;
            this._schedulePostWriteFallback(baseRev);
            this.toast('时段已删除');
          } finally {
            this.pending[key] = false;
          }
        }
      });
    },

    scheduleModeList() {
      return ['REGULAR', 'HOLIDAY'];
    },

    /** 单条时段直达复制：无冲突零弹窗直写，有冲突按需弹出精确重叠星期确认框 */
    async directCopySingleSlot(slot) {
      if (!slot) return;
      const sourceTable = slot.mode === 'HOLIDAY' ? 'HOLIDAY' : 'REGULAR';
      await this.triggerDirectCopy(sourceTable, [slot], false);
    },

    /** 批量底栏直达复制：无冲突零弹窗直写并退出选择，有冲突按需弹出确认框 */
    async directCopyFromSelection() {
      if (!this.selectionMode) return;
      if (this.pending.bulkCopy || this.pending.batchDelete) return;
      const sourceTable = this.selectionMode;
      const selected = this.selectedSlotsInSelectionMode();
      if (!selected.length) return;
      await this.triggerDirectCopy(sourceTable, selected, true);
    },

    async triggerDirectCopy(sourceTable, slotsToCopy, exitSelectionAfter) {
      if (!Array.isArray(slotsToCopy) || slotsToCopy.length === 0) return;
      if (this._blockWriteWithToast()) return;
      if (this.isScheduleWriteDisabled()) {
        this.toast('当前设备端 App 版本过旧，请更新 App 后再编辑排课；播控、切音频与文件管理不受影响');
        return;
      }
      const targetTable = this.oppositeScheduleTable(sourceTable);
      const precheck = this.precheckDirectCopyV2(sourceTable, targetTable, slotsToCopy);
      if (precheck.hasConflicts) {
        this.directCopyPrecheck = precheck;
        this.directCopyExitSelection = !!exitSelectionAfter;
        this.directCopyConflictOpen = true;
        return;
      }
      await this._executeCopyScheduleSlots(
        sourceTable,
        targetTable,
        precheck.sourceSlotIds,
        'MERGE',
        'SKIP',
        exitSelectionAfter
      );
    },

    closeDirectCopyConflict() {
      this.directCopyConflictOpen = false;
      this.directCopyPrecheck = null;
      this.directCopyExitSelection = false;
    },

    async confirmDirectCopyConflict(policy) {
      const precheck = this.directCopyPrecheck;
      const exitAfter = this.directCopyExitSelection;
      this.closeDirectCopyConflict();
      if (!precheck) return;
      const safePolicy = policy === 'REPLACE' ? 'REPLACE' : 'SKIP';
      await this._executeCopyScheduleSlots(
        precheck.sourceTable,
        precheck.targetTable,
        precheck.sourceSlotIds,
        'MERGE',
        safePolicy,
        exitAfter
      );
    },

    async _executeCopyScheduleSlots(sourceTable, targetTable, slotIds, strategy, conflictPolicy, exitSelectionAfter) {
      if (this.pending.bulkCopy) return;
      this.pending.bulkCopy = true;
      try {
        const res = await this.cmd('COPY_SCHEDULE_SLOTS', {
          sourceTable,
          targetTable,
          slotIds,
          strategy,
          conflictPolicy
        }, true);
        if (this.lastCmdError) {
          this.toast('复制失败：' + ((this.lastCmdError && this.lastCmdError.message) || '通信失败'));
          return;
        }
        if (res && (res.ok === false || res.error)) {
          this.toast('复制失败：' + (res.error || '服务端拒绝复制'));
          return;
        }
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        this.closeBulkCopyDialog();
        if (exitSelectionAfter) this.exitSelectionMode();
        this._schedulePostWriteFallback(baseRev);
        this.toast(this.formatCopyResultToastV2(targetTable, res));
      } finally {
        this.pending.bulkCopy = false;
      }
    },

    openCopyModeFromSource(sourceTable) {
      const src = sourceTable === 'HOLIDAY' ? 'HOLIDAY' : 'REGULAR';
      const tgt = this.oppositeScheduleTable(src);
      const srcSlots = this.slotsOfMode(src);
      this.closeModeMenu();
      if (!srcSlots.length) {
        this.toast(this.scheduleTableFullLabel(src) + '暂无排课');
        return;
      }
      this.bulkCopyTitle = '复制到' + this.scheduleTableShortLabel(tgt);
      this.bulkCopySource = src;
      this.bulkCopyTarget = tgt;
      this.bulkCopySlotIds = srcSlots.map((s) => Number(s.id));
      this.bulkCopyStrategy = 'MERGE';
      this.bulkCopyConflictPolicy = 'SKIP';
      this.bulkCopyOpen = true;
    },

    openCopyModeFromEmpty() {
      this.closeModeMenu();
      const target = this.schedMode === 'HOLIDAY' ? 'HOLIDAY' : 'REGULAR';
      const source = this.oppositeScheduleTable(target);
      const srcSlots = this.slotsOfMode(source);
      if (!srcSlots.length) {
        this.toast(this.scheduleTableFullLabel(source) + '暂无排课');
        return;
      }
      this.bulkCopyTitle = '从' + this.scheduleTableShortLabel(source) + '导入';
      this.bulkCopySource = source;
      this.bulkCopyTarget = target;
      this.bulkCopySlotIds = srcSlots.map((s) => Number(s.id));
      this.bulkCopyStrategy = 'MERGE';
      this.bulkCopyConflictPolicy = 'SKIP';
      this.bulkCopyOpen = true;
    },

    openCopyModeFromCurrent() {
      this.openCopyModeFromSource(this.schedMode);
    },

    closeBulkCopyDialog() {
      this.bulkCopyOpen = false;
      this.bulkCopyTitle = '';
      this.bulkCopySource = '';
      this.bulkCopyTarget = '';
      this.bulkCopySlotIds = [];
      this.bulkCopyStrategy = 'MERGE';
      this.bulkCopyConflictPolicy = 'SKIP';
    },

    toggleModeMenu() {
      this.modeMenuOpen = !this.modeMenuOpen;
    },

    closeModeMenu() {
      this.modeMenuOpen = false;
    },

    slotsOfMode(mode) {
      const target = mode === 'HOLIDAY' ? 'HOLIDAY' : 'REGULAR';
      return this.sortSlotsV2((this.scheduleState.slots || []).filter((s) => s.mode === target));
    },

    normalizeSlotTimeKey(raw) {
      const s = String(raw == null ? '' : raw).trim();
      const m = /^(\d{1,2}):(\d{2})$/.exec(s);
      if (!m) return s;
      const h = Number(m[1]);
      const mi = Number(m[2]);
      if (!Number.isInteger(h) || !Number.isInteger(mi) || h < 0 || h > 23 || mi < 0 || mi > 59) return s;
      return String(h).padStart(2, '0') + ':' + String(mi).padStart(2, '0');
    },

    enterSelectionMode() {
      this.closeModeMenu();
      if (this.slotsOfMode(this.schedMode).length === 0) return;
      this.selectionMode = this.schedMode;
      this.selectedSlotIds = [];
      this.batchDeleteOpen = false;
    },

    exitSelectionMode() {
      this.selectionMode = '';
      this.selectedSlotIds = [];
      this.batchDeleteOpen = false;
    },

    /** 跨页/切 Tab/重新配对/重拉全量状态时立即退出批量选择并清空残留弹窗状态 */
    resetBatchSelectionState() {
      this.exitSelectionMode();
      this.closeBulkCopyDialog();
      this.closeDirectCopyConflict();
      this.clearModeOpen = false;
      this.modeMenuOpen = false;
    },

    isSlotSelected(id) {
      return (this.selectedSlotIds || []).map(Number).includes(Number(id));
    },

    toggleSlotSelected(id) {
      const num = Number(id);
      const list = (this.selectedSlotIds || []).map(Number);
      if (list.includes(num)) {
        this.selectedSlotIds = list.filter((x) => x !== num);
      } else {
        this.selectedSlotIds = list.concat(num);
      }
    },

    allModeSlotsSelected() {
      const slots = this.modeSlots();
      if (!slots.length) return false;
      const ids = new Set((this.selectedSlotIds || []).map(Number));
      return slots.every((s) => ids.has(Number(s.id)));
    },

    toggleSelectAllModeSlots() {
      const slots = this.modeSlots();
      if (!slots.length) return;
      if (this.allModeSlotsSelected()) {
        this.selectedSlotIds = [];
      } else {
        this.selectedSlotIds = slots.map((s) => Number(s.id));
      }
    },

    selectedSlotsInSelectionMode() {
      const mode = this.selectionMode || this.schedMode;
      const wanted = new Set((this.selectedSlotIds || []).map(Number));
      return this.slotsOfMode(mode).filter((s) => wanted.has(Number(s.id)));
    },

    openClearModeConfirm() {
      this.closeModeMenu();
      if (this.modeSlots().length === 0) return;
      this.clearModeTargetMode = this.selectionMode || this.schedMode;
      this.clearModeOpen = true;
    },

    closeClearModeConfirm() {
      this.clearModeOpen = false;
    },

    clearModeConfirmText() {
      const mode = this.clearModeTargetMode || this.schedMode;
      const slots = this.slotsOfMode(mode);
      if (!slots.length) return '「' + this.modeLabel(mode) + '」当前没有时段。';
      const steps = slots.reduce((n, s) => n + ((s.steps || []).length), 0);
      return '确认清空「' + this.modeLabel(mode) + '」的全部 ' + slots.length +
        ' 个时段（共 ' + steps + ' 个步骤）？清空后不可恢复。';
    },

    async confirmClearMode() {
      if (this.pending.clearMode) return;
      const mode = this.clearModeTargetMode || this.schedMode;
      if (!mode) return;
      this.pending.clearMode = true;
      try {
        const res = await this.cmd('CLEAR_SCHEDULE_TABLE', { table: mode, mode }, true);
        if (this.lastCmdError) {
          this.toast('清空失败：' + ((this.lastCmdError && this.lastCmdError.message) || '通信失败'));
          return;
        }
        if (res && (res.ok === false || res.error)) {
          this.toast('清空失败：' + (res.error || '服务端拒绝'));
          return;
        }
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        const deleted = Number(res && res.deletedSlots != null ? res.deletedSlots : 0);
        this.clearModeOpen = false;
        this._schedulePostWriteFallback(baseRev);
        this.toast(deleted > 0
          ? ('已清空' + this.scheduleTableFullLabel(mode) + '：删除 ' + deleted + ' 个时段')
          : (this.scheduleTableFullLabel(mode) + '没有时段'));
      } finally {
        this.pending.clearMode = false;
      }
    },

    openBatchDeleteConfirm() {
      if (!this.selectionMode || (this.selectedSlotIds || []).length === 0) return;
      this.closeModeMenu();
      this.batchDeleteOpen = true;
    },

    closeBatchDeleteConfirm() {
      this.batchDeleteOpen = false;
    },

    batchDeleteConfirmText() {
      const selected = this.selectedSlotsInSelectionMode();
      const steps = selected.reduce((n, s) => n + ((s.steps || []).length), 0);
      return '确认删除已选的 ' + selected.length + ' 个时段（共 ' + steps + ' 个步骤）？删除后不可恢复。';
    },

    async confirmBatchDeleteSlots() {
      if (this.pending.batchDelete) return;
      const mode = this.selectionMode || this.schedMode;
      const selected = this.selectedSlotsInSelectionMode();
      if (!mode || !selected.length) return;
      const slotIds = selected.map((s) => Number(s.id));
      this.pending.batchDelete = true;
      try {
        const res = await this.cmd('BATCH_DELETE_SLOTS', { mode, slotIds }, true);
        if (this.lastCmdError) {
          this.toast('删除失败：' + ((this.lastCmdError && this.lastCmdError.message) || '通信失败'));
          return;
        }
        if (res && (res.ok === false || res.error)) {
          this.toast('删除失败：' + (res.error || '服务端拒绝'));
          return;
        }
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        const deleted = Number(res && res.deletedSlots != null ? res.deletedSlots : slotIds.length);
        this.batchDeleteOpen = false;
        this.exitSelectionMode();
        this._schedulePostWriteFallback(baseRev);
        this.toast('已删除 ' + deleted + ' 个时段');
      } finally {
        this.pending.batchDelete = false;
      }
    },

    bulkSourceSlots() {
      return this.slotsOfMode(this.bulkCopySource);
    },

    bulkTargetSlots() {
      return this.slotsOfMode(this.bulkCopyTarget);
    },

    bulkTargetEmpty() {
      return !this.bulkCopyTarget || this.bulkTargetSlots().length === 0;
    },

    isBulkSlotSelected(id) {
      return (this.bulkCopySlotIds || []).map(Number).includes(Number(id));
    },

    toggleBulkSlotSelected(id) {
      const num = Number(id);
      const list = (this.bulkCopySlotIds || []).map(Number);
      if (list.includes(num)) {
        this.bulkCopySlotIds = list.filter((x) => x !== num);
      } else {
        this.bulkCopySlotIds = list.concat(num);
      }
    },

    bulkAllSourceSelected() {
      const source = this.bulkSourceSlots();
      if (!source.length) return false;
      const selected = this.bulkSelectedSourceSlots();
      return selected.length === source.length;
    },

    toggleAllBulkSourceSlots() {
      if (this.bulkAllSourceSelected()) {
        this.bulkCopySlotIds = [];
      } else {
        this.bulkCopySlotIds = this.bulkSourceSlots().map((s) => Number(s.id));
      }
    },

    bulkSelectedSourceSlots() {
      const ids = new Set((this.bulkCopySlotIds || []).map(Number));
      return this.bulkSourceSlots().filter((s) => ids.has(Number(s.id)));
    },

    bulkCopyPrecheck() {
      return this.precheckDirectCopyV2(
        this.bulkCopySource,
        this.bulkCopyTarget,
        this.bulkSelectedSourceSlots()
      );
    },

    bulkShowConflictBlock() {
      return !this.bulkTargetEmpty() &&
        this.bulkCopyStrategy === 'MERGE' &&
        this.bulkCopyPrecheck().hasConflicts;
    },

    canConfirmBulkCopy() {
      return !this.isPending('bulkCopy') && this.bulkSelectedSourceSlots().length > 0;
    },

    async submitBulkCopy() {
      if (!this.canConfirmBulkCopy()) return;
      const selected = this.bulkSelectedSourceSlots();
      const strategy = this.bulkTargetEmpty() ? 'MERGE' : this.bulkCopyStrategy;
      const conflictPolicy = strategy === 'MERGE' ? this.bulkCopyConflictPolicy : 'SKIP';
      await this._executeCopyScheduleSlots(
        this.bulkCopySource,
        this.bulkCopyTarget,
        selected.map((s) => Number(s.id)),
        strategy,
        conflictPolicy,
        false
      );
    },

    /** 纯切查看/编辑视图，绝不改动假期模式开关，且保留当前星期筛选 */
    switchScheduleMode(table) {
      if (this.selectionMode) return;
      this.modeMenuOpen = false;
      this.schedMode = table === 'HOLIDAY' ? 'HOLIDAY' : 'REGULAR';
      this.schedModeInitialized = true;
    },

    openPlanLibrary() {
      this.modeMenuOpen = false;
      this.exitSelectionMode();
      this.planSeg = 'lib';
    },

    closePlanLibrary() {
      this.planSeg = 'sched';
    },

    planUsageCount(planId) {
      return (this.scheduleState.slots || [])
        .reduce((count, slot) => count + (slot.steps || []).filter((st) => Number(st.planId) === Number(planId)).length, 0);
    },

    planOptionLabel(p) {
      return p.name + ' · ' + this.planPreview(p) + ' · 引用 ' + this.planUsageCount(p.id) + ' 处';
    },

    async startNewPlanForSlot(slot) {
      await this.loadPlanFolders();
      this.addStepForSlotId = Number(slot.id);
    },

    async attachPlanToSlot(slotId, planId) {
      const payload = {
        slotId: slotId, planId: planId,
        stopType: 'BY_DURATION', repeatCount: 1, durationLimitMin: 20, maxDurationMin: null
      };
      if (this.isMultiRoleEnabled()) payload.roleIds = [];
      const res = await this.cmd('UPSERT_STEP', payload);
      if (this.lastCmdError) return;
      this.addStepForSlotId = 0;
      await this.loadScheduleState();
      const stepId = res && res.stepId ? Number(res.stepId) : 0;
      const freshSlot = (this.scheduleState.slots || []).find((s) => Number(s.id) === Number(slotId));
      const step = freshSlot && (freshSlot.steps || []).find((st) => Number(st.id) === stepId);
      if (step) this.openStepEditor(step, slotId);
      this.toast('已新建计划并添加到当前时段');
    },

    addStep(slot) {
      const plans = this.scheduleState.plans || [];
      const firstPlan = plans.length > 0 ? plans[0] : null;
      const planId = firstPlan ? Number(firstPlan.id) : 0;
      this.stepEditDraft = {
        id: 0,
        slotId: Number(slot.id),
        planId: planId,
        stopType: 'BY_DURATION',
        rounds: '1',
        perTrack: '1',
        totalPlays: '10',
        softMinutes: '20',
        hardMinutes: '20',
        maxDuration: '',
        followFolderSpeed: true,
        speed: 1,
        enabled: true,
        stepSpeedsText: '',
        gapMsText: '',
        roleIds: [],
        roleIdsTouched: false
      };
      this.stepPreview = null;
      this.stepAdvancedOpen = false;
      this.stepEditOpen = true;
      if (planId > 0) this.refreshStepPreview();
    },

    onStepPlanChange(rawPlanId) {
      const pid = Number(rawPlanId) || 0;
      this.stepEditDraft.planId = pid;
      if (pid > 0) {
        this.scheduleStepPreview();
      } else {
        this.stepPreview = null;
      }
    },

    stepEditPlanHint() {
      const p = this.planById(this.stepEditDraft.planId);
      if (!p) return '';
      return '计划摘要：' + this.planPreview(p) + ' · ' + this.planContentText(p);
    },

    async startNewPlanFromStepModal() {
      const slotId = Number(this.stepEditDraft.slotId) || 0;
      this.stepEditOpen = false;
      this.stepPreview = null;
      if (slotId > 0) {
        await this.startNewPlanForSlot({ id: slotId });
      } else {
        await this.loadPlanFolders();
      }
    },

    openStepEditor(step, slotId) {
      const type = step.stopType || 'BY_DURATION';
      const params = this.parseModeParams(step.modeParamsJson);
      this.stepEditDraft = {
        id: Number(step.id),
        slotId: Number(slotId || step.slotId),
        planId: Number(step.planId),
        stopType: type,
        rounds: type === 'BY_ROUNDS' ? String(Math.max(1, Number(step.repeatCount) || 1)) : '1',
        perTrack: type === 'BY_PER_TRACK' ? String(Math.max(1, Number(step.repeatCount) || 1)) : '1',
        totalPlays: type === 'BY_TOTAL_PLAYS' ? String(Math.max(1, Number(step.repeatCount) || 1)) : '10',
        softMinutes: type === 'BY_DURATION' ? String(Math.max(1, Number(step.durationLimitMin) || 1)) : '20',
        hardMinutes: type === 'BY_DURATION_HARD' ? String(Math.max(1, Number(step.durationLimitMin) || 1)) : '20',
        maxDuration: step.maxDurationMin == null ? '' : String(step.maxDurationMin),
        followFolderSpeed: step.speed == null,
        speed: step.speed == null ? 1 : Number(step.speed),
        enabled: step.enabled !== false,
        stepSpeedsText: params.stepSpeeds.length ? params.stepSpeeds.join(', ') : '',
        gapMsText: params.gapMs > 0 ? String(Number((params.gapMs / 1000).toFixed(1))) : '',
        roleIds: this.validRolesForIds(step.roleIds).map((r) => String(r.id)),
        roleIdsTouched: false
      };
      this.stepPreview = null;
      this.stepAdvancedOpen = false;
      this.stepEditOpen = true;
      this.refreshStepPreview();
    },

    scheduleStepPreview() {
      if (this.stepPreviewTimer) clearTimeout(this.stepPreviewTimer);
      this.stepPreviewTimer = setTimeout(() => this.refreshStepPreview(), 250);
    },

    async refreshStepPreview() {
      if (!this.stepEditOpen) return;
      const d = this.stepEditDraft;
      if (!Number(d.planId) || Number(d.planId) <= 0) {
        this.stepPreview = null;
        return;
      }
      const type = d.stopType || 'BY_DURATION';
      const value = Math.max(1, Number(this.stepEditStopValue()) || 1);
      this.stepPreviewLoading = true;
      try {
        const isDuration = this.isDurationStop(type);
        const res = await this.cmd('PREVIEW_STEP', {
          planId: d.planId,
          stopType: type,
          repeatCount: isDuration ? 1 : value,
          durationLimitMin: isDuration ? value : 0,
          speed: this.stepEditSpeed()
        }, true);
        this.stepPreview = res || null;
      } finally {
        this.stepPreviewLoading = false;
      }
    },

    async saveStepEdit() {
      if (this.pending.saveStep) return;
      const d = this.stepEditDraft;
      const type = d.stopType || 'BY_DURATION';
      const value = Math.max(1, Number(this.stepEditStopValue()) || 1);
      const isDuration = this.isDurationStop(type);
      const isCreate = !Number(d.id) || Number(d.id) <= 0;
      if (!Number.isFinite(Number(d.slotId)) || Number(d.slotId) <= 0) {
        this.toast('时段信息缺失，请刷新后重试');
        return;
      }
      if (!Number.isFinite(Number(d.planId)) || Number(d.planId) <= 0) {
        this.toast('请先选择一个共享计划，或点击「+ 新建计划」');
        return;
      }
      this.pending.saveStep = true;
      try {
        const payload = {
          slotId: d.slotId,
          planId: d.planId,
          stopType: type,
          repeatCount: isDuration ? 1 : value,
          durationLimitMin: isDuration ? value : 0,
          maxDurationMin: isDuration
            ? null
            : (Number(d.maxDuration) > 0 ? Math.round(Number(d.maxDuration)) : null),
          speed: this.stepEditSpeed(),
          enabled: d.enabled !== false,
          modeParamsJson: this.buildModeParamsJson(d.stepSpeedsText, d.gapMsText)
        };
        if (!isCreate) payload.id = d.id;
        if (this.isMultiRoleEnabled() || d.roleIdsTouched) {
          payload.roleIds = this.normalizeRoleIds(d.roleIds);
        }
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        await this.cmd('UPSERT_STEP', payload);
        if (this.lastCmdError) return;
        this.stepEditOpen = false;
        this.stepPreview = null;
        this._schedulePostWriteFallback(baseRev);
        this.toast(isCreate ? '已添加播放步骤' : '步骤参数已保存');
      } finally {
        this.pending.saveStep = false;
      }
    },

    async updateStep(step) {
      const type = step.stopType || 'BY_DURATION';
      const isDuration = this.isDurationStop(type);
      const payload = {
        id: step.id,
        slotId: step.slotId,
        planId: step.planId,
        stopType: type,
        repeatCount: isDuration ? 1 : Math.max(1, Number(step.repeatCount) || 1),
        durationLimitMin: isDuration ? Math.max(1, Number(step.durationLimitMin) || 1) : 0,
        maxDurationMin: isDuration
          ? null
          : (Number(step.maxDurationMin) > 0 ? Math.round(Number(step.maxDurationMin)) : null),
        speed: step.speed == null ? null : Math.min(2, Math.max(0.5, Number(step.speed) || 1)),
        enabled: step.enabled !== false,
        modeParamsJson: step.modeParamsJson || null
      };
      if (this.isMultiRoleEnabled() && Array.isArray(step.roleIds)) {
        payload.roleIds = this.normalizeRoleIds(step.roleIds);
      }
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      await this.cmd('UPSERT_STEP', payload);
      if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
    },

    async deleteStep(step) {
      const key = 'deleteStep_' + step.id;
      if (this.pending[key]) return;
      this.openConfirmDialog({
        title: '删除播放步骤',
        message: '确认删除步骤「' + this.planName(step.planId) + '」？此操作不可恢复。',
        confirmText: '删除',
        danger: true,
        onConfirm: async () => {
          this.pending[key] = true;
          const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
          try {
            await this.cmd('DELETE_STEP', { stepId: step.id });
            if (this.lastCmdError) return;
            this._schedulePostWriteFallback(baseRev);
            this.toast('步骤已删除');
          } finally {
            this.pending[key] = false;
          }
        }
      });
    },

    async moveStep(step, up) {
      const key = 'moveStep_' + step.id;
      if (this.pending[key]) return;
      this.pending[key] = true;
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      try {
        await this.cmd('MOVE_STEP', { stepId: step.id, up: up });
        if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
      } finally {
        this.pending[key] = false;
      }
    },

    async setPlanMode(p, mode) {
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      await this.cmd('UPSERT_PLAN', { id: p.id, playMode: mode });
      if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
    },

    async setPlanAdvance(p, windowAdvance) {
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      p.windowAdvance = windowAdvance;
      await this.cmd('UPSERT_PLAN', { id: p.id, windowAdvance: windowAdvance });
      if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
    },

    async savePlan(p) {
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      await this.cmd('UPSERT_PLAN', {
        id: p.id,
        windowSize: Math.max(1, Number(p.windowSize) || 1),
        stepSize: Math.max(1, Number(p.stepSize) || 1),
        windowAdvance: p.windowAdvance || 'DAILY',
        advanceEveryNDays: Math.max(1, Number(p.advanceEveryNDays) || 1),
        oldTrackRepeat: Math.min(10, Math.max(1, Number(p.oldTrackRepeat) || 1)),
        newTrackRepeat: Math.min(10, Math.max(1, Number(p.newTrackRepeat) || 1)),
        cursorIndex: (() => {
          const raw = Math.max(0, (Number(p.cursorInput) || 1) - 1);
          const total = this.planTotalCount(p);
          return total > 0 ? Math.min(total - 1, raw) : raw;
        })(),
        ebbinghausDayIndex: Math.max(0, (Number(p.dayInput) || 1) - 1)
      });
      if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
    },

    async togglePlanContinueDaily(p, checked) {
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      p.continueDaily = !!checked;
      await this.cmd('UPSERT_PLAN', { id: p.id, continueDaily: !!checked });
      if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
    },

    planContentText(p) {
      if (p.targetType === 'TRACK_RANGE') {
        const start = Math.max(1, Number(p.rangeStart) || 1);
        const end = Math.max(1, Number(p.rangeEnd) || Number(p.totalTrackCount) || 1);
        return '第 ' + start + '~' + end + ' 首';
      }
      if (p.targetType === 'SPECIFIC_TRACKS') {
        return '已选 ' + ((p.trackIds || []).length) + ' 首';
      }
      return '整个目录';
    },

    async setPlanTarget(p, type) {
      const payload = { id: p.id, targetType: type };
      if (type === 'TRACK_RANGE') {
        payload.rangeStart = Math.max(1, Number(p.rangeStartInput) || 1);
        payload.rangeEnd = Math.max(1, Number(p.rangeEndInput) || Number(p.totalTrackCount) || 1);
      }
      await this.cmd('UPSERT_PLAN', payload);
      await this.loadScheduleState();
      if (type === 'SPECIFIC_TRACKS' && (!p.trackIds || p.trackIds.length === 0)) {
        const fresh = (this.scheduleState.plans || []).find((x) => Number(x.id) === Number(p.id));
        if (fresh) this.openTrackPicker(fresh);
      }
    },

    async savePlanRange(p) {
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      await this.cmd('UPSERT_PLAN', {
        id: p.id,
        targetType: 'TRACK_RANGE',
        rangeStart: Math.max(1, Number(p.rangeStartInput) || 1),
        rangeEnd: Math.max(1, Number(p.rangeEndInput) || Number(p.totalTrackCount) || 1)
      });
      if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
    },

    async openTrackPicker(p, selectedIds) {
      this.planTrackPickerPlanId = Number(p.id);
      this.planTrackPickerOpen = true;
      this.planTrackLoading = true;
      this.planTracks = [];
      const source = Array.isArray(selectedIds) ? selectedIds : (p.trackIds || []);
      this.planTrackSelected = new Set(source.map(Number));
      try {
        const list = await this.cmd('LIST_PLAN_TRACKS', { planId: p.id }, true);
        this.planTracks = list || [];
      } finally {
        this.planTrackLoading = false;
      }
    },

    togglePlanTrack(id) {
      const next = new Set(this.planTrackSelected);
      const key = Number(id);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      this.planTrackSelected = next;
    },

    selectAllPlanTracks() {
      this.planTrackSelected = new Set(this.planTracks.map((t) => Number(t.id)));
    },

    clearPlanTracks() {
      this.planTrackSelected = new Set();
    },

    async savePlanTracks() {
      const plan = this.planById(this.planTrackPickerPlanId);
      if (!plan) return;
      const ids = this.planTracks
        .filter((t) => this.planTrackSelected.has(Number(t.id)))
        .map((t) => Number(t.id));
      if (this.planEditOpen && Number(this.planEditPlanId) === Number(plan.id) && this.planEditDraft) {
        this.planEditDraft.trackIds = ids;
        this.planEditDraft.selectedCount = ids.length;
        this.planEditDraft.targetType = 'SPECIFIC_TRACKS';
        this.planTrackPickerOpen = false;
        this.toast('已更新点选音频，保存计划后生效');
        return;
      }
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      await this.cmd('UPSERT_PLAN', {
        id: plan.id,
        targetType: 'SPECIFIC_TRACKS',
        trackIds: ids
      });
      if (this.lastCmdError) return;
      this.planTrackPickerOpen = false;
      this._schedulePostWriteFallback(baseRev);
      this.toast('已保存点选音频（' + ids.length + ' 首）');
    },

    async advancePlan(p, delta) {
      const total = this.planTotalCount(p);
      const cur = Math.max(0, Number(p && p.cursorIndex) || 0);
      if (total > 0 && ((delta > 0 && cur >= total - 1) || (delta < 0 && cur <= 0))) {
        return;
      }
      const key = 'advancePlan_' + p.id;
      if (this.pending[key]) return;
      this.pending[key] = true;
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      try {
        await this.cmd('ADVANCE_PLAN', { planId: p.id, delta: delta });
        if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
      } finally {
        this.pending[key] = false;
      }
    },

    async resetEbbinghausProgress(p) {
      this.openConfirmDialog({
        title: '重置学习进度',
        message: '将清零学习日、起始集数与断点，并清空该计划的艾宾浩斯复习历史。此操作不可撤销。',
        confirmText: '重置',
        danger: true,
        onConfirm: async () => {
          const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
          await this.cmd('RESET_EBBINGHAUS_PROGRESS', { planId: p.id });
          if (this.lastCmdError) return;
          this._schedulePostWriteFallback(baseRev);
          this.toast('已重置学习进度');
        }
      });
    },

    planRefSlotTimes(p) {
      return (this.scheduleState.slots || [])
        .filter((s) => (s.steps || []).some((st) => Number(st.planId) === Number(p.id)))
        .map((s) => s.startTime)
        .sort();
    },

    async deletePlan(p) {
      const key = 'deletePlan_' + p.id;
      if (this.pending[key]) return;
      const refs = this.planRefSlotTimes(p);
      const msg = refs.length
        ? '该计划已被 ' + refs.join('、') + ' 的时段引用，删除会同时移除这些时段里的播放步骤。确定删除「' + p.name + '」？'
        : '删除计划「' + p.name + '」？此操作不可恢复。';
      this.openConfirmDialog({
        title: '删除共享计划',
        message: msg,
        confirmText: '删除',
        danger: true,
        onConfirm: async () => {
          this.pending[key] = true;
          const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
          try {
            await this.cmd('DELETE_PLAN', { planId: p.id });
            if (this.lastCmdError) return;
            if (this.focusPlanId === Number(p.id)) this.focusPlanId = null;
            if (this.planEditPlanId === Number(p.id)) this.closePlanEditor();
            this._schedulePostWriteFallback(baseRev);
            this.toast('已删除计划');
          } finally {
            this.pending[key] = false;
          }
        }
      });
    },

    async startSlot(slot) {
      const key = 'startSlot_' + slot.id;
      if (this.pending[key]) return;
      this.pending[key] = true;
      try {
        await this.cmd('START_SLOT', { slotId: slot.id });
        if (this.lastCmdError) return;
        this.toast('已开始执行 ' + slot.startTime);
      } finally {
        this.pending[key] = false;
      }
    },

    async playStep(slotId, stepId) {
      const key = 'playStep_' + stepId;
      if (this.pending[key]) return;
      this.pending[key] = true;
      try {
        await this.cmd('START_STEP', { slotId: slotId, stepId: stepId });
        if (this.lastCmdError) return;
        this.toast('正在试播该步骤');
      } finally {
        this.pending[key] = false;
      }
    },

    async loadPlanFolders() {
      await this.loadScheduleState();
      this.planSourceChangePlanId = 0;
      this.planSourceChangeStepId = 0;
      this.addStepForSlotId = 0;
      this.planFolderParentId = null;
      this.planCloudMode = false;
      this.planFolderPickerOpen = true;
    },

    openPlanSourcePicker(p, stepId) {
      if (!p) return;
      const step = Number(stepId) || 0;
      const openPicker = () => {
        this.planSourceChangePlanId = Number(p.id);
        this.planSourceChangeStepId = step;
        this.addStepForSlotId = 0;
        this.planFolderParentId = null;
        this.planCloudMode = false;
        this.planFolderPickerOpen = true;
      };
      if (!step) {
        this.openConfirmDialog({
          title: '更换计划目录',
          message: '更换目录将影响所有引用该计划的时段，并重置进度与内容选择。确定继续？',
          confirmText: '确定更换',
          danger: false,
          onConfirm: openPicker
        });
        return;
      }
      openPicker();
    },

    closePlanFolderPicker() {
      this.planFolderPickerOpen = false;
      this.planSourceChangePlanId = 0;
      this.planSourceChangeStepId = 0;
      this.addStepForSlotId = 0;
    },

    async openPlanCloud() {
      this.planCloudMode = true;
      await this.loadPlanCloudDir('/');
    },

    async loadPlanCloudDir(path) {
      this.planCloudPath = path || '/';
      this.planCloudLoading = true;
      this.planCloudError = '';
      this.planCloudEntries = [];
      try {
        const data = await this.cmd('LIST_CLOUD_DIR', { remotePath: this.planCloudPath }, true);
        if (data) {
          this.planCloudEntries = (data.entries || []).filter((e) => e.isDirectory);
        } else {
          this.planCloudError = '无法连接网盘服务，请先在设备「系统设置」页确认网盘服务为运行中';
        }
      } finally {
        this.planCloudLoading = false;
      }
    },

    planCloudUp() {
      const trimmed = String(this.planCloudPath || '/').replace(/\/+$/, '');
      if (!trimmed || trimmed === '/') {
        this.loadPlanCloudDir('/');
        return;
      }
      const idx = trimmed.lastIndexOf('/');
      this.loadPlanCloudDir(idx <= 0 ? '/' : trimmed.slice(0, idx));
    },

    enterPlanCloudDir(d) {
      this.loadPlanCloudDir(d.remotePath);
    },

    findExistingPlanByDir(source, sourceUri) {
      const normSrc = String(source || 'LOCAL').toUpperCase() === 'NETDISK' ? 'NETDISK' : 'LOCAL';
      const normUri = String(sourceUri || '').replace(/^\/+|\/+$/g, '');
      return (this.scheduleState.plans || []).find((p) => {
        const ps = String(p.source || 'LOCAL').toUpperCase() === 'NETDISK' ? 'NETDISK' : 'LOCAL';
        const pu = String(p.sourceUri || '').replace(/^\/+|\/+$/g, '');
        return ps === normSrc && pu === normUri;
      }) || null;
    },

    closeDuplicatePlanPrompt() {
      this.duplicatePlanPromptOpen = false;
      this.duplicatePlanPrompt = null;
    },

    async confirmReuseExistingPlan() {
      const prompt = this.duplicatePlanPrompt;
      this.closeDuplicatePlanPrompt();
      if (!prompt || !prompt.slotId || !prompt.existingPlan) return;
      this.planFolderPickerOpen = false;
      await this.attachPlanToSlot(prompt.slotId, Number(prompt.existingPlan.id));
    },

    async confirmCreateSeparatePlan() {
      const prompt = this.duplicatePlanPrompt;
      this.closeDuplicatePlanPrompt();
      if (!prompt) return;
      await this.finalizeCreatePlan(prompt.source, prompt.sourceUri, prompt.name, prompt.slotId);
    },

    async finalizeCreatePlan(source, sourceUri, planName, attachSlotId) {
      const created = await this.cmd('CREATE_PLAN', {
        sourceUri: sourceUri,
        source: source,
        name: planName
      });
      this.planFolderPickerOpen = false;
      if (attachSlotId && created && created.planId) {
        await this.attachPlanToSlot(attachSlotId, Number(created.planId));
        return;
      }
      this.addStepForSlotId = 0;
      this.focusPlanId = created && created.planId ? Number(created.planId) : null;
      await this.loadScheduleState();
      if (this.focusPlanId) {
        const plan = this.planById(this.focusPlanId);
        if (plan) this.openPlanEditor(plan);
        this.toast('已创建计划「' + planName + '」，请设置播放模式');
      }
    },

    async createPlanFromPlanCloud() {
      const path = this.planCloudPath || '/';
      const name = path.trim().replace(/\/+$/, '').split('/').filter(Boolean).pop() || '网盘目录';
      const synced = await this.cmd('SYNC_CLOUD_PLAN_FOLDER', { remotePath: path });
      if (!synced) return;
      if (!synced.folderPath) {
        this.toast('该网盘目录下没有可用音频');
        return;
      }
      if (this.planSourceChangePlanId) {
        const planId = this.planSourceChangePlanId;
        const stepId = this.planSourceChangeStepId;
        this.planSourceChangePlanId = 0;
        this.planSourceChangeStepId = 0;
        this.planFolderPickerOpen = false;
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        await this.cmd('CHANGE_PLAN_SOURCE', {
          planId: planId,
          stepId: stepId || undefined,
          sourceUri: synced.folderPath,
          source: 'NETDISK'
        });
        if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
        this.toast(stepId ? '已更换当前步骤目录，其他时段不受影响' : '已更换目录，进度与内容选择已重置');
        return;
      }
      const planName = synced.folderName || name;
      const attachSlotId = Number(this.addStepForSlotId) || 0;
      if (attachSlotId) {
        const existing = this.findExistingPlanByDir('NETDISK', synced.folderPath);
        if (existing) {
          this.planFolderPickerOpen = false;
          this.duplicatePlanPrompt = {
            slotId: attachSlotId,
            existingPlan: existing,
            source: 'NETDISK',
            sourceUri: synced.folderPath,
            name: planName
          };
          this.duplicatePlanPromptOpen = true;
          return;
        }
      }
      await this.finalizeCreatePlan('NETDISK', synced.folderPath, planName, attachSlotId);
    },

    planFolderChildren() {
      const parent = this.planFolderParentId === null ? null : Number(this.planFolderParentId);
      return (this.scheduleState.folders || [])
        .filter((f) => (f.parentId === null || f.parentId === undefined ? null : Number(f.parentId)) === parent)
        .sort((a, b) => String(a.name).localeCompare(String(b.name), 'zh-Hans-CN'));
    },

    planFolderHasChildren(f) {
      return (this.scheduleState.folders || []).some((x) => Number(x.parentId) === Number(f.id));
    },

    planFolderPath() {
      const chain = [];
      let id = this.planFolderParentId;
      const all = this.scheduleState.folders || [];
      while (id !== null && id !== undefined) {
        const f = all.find((x) => Number(x.id) === Number(id));
        if (!f) break;
        chain.unshift(f.name);
        id = f.parentId;
      }
      return chain.length ? chain.join(' / ') : '全部目录';
    },

    upPlanFolder() {
      const all = this.scheduleState.folders || [];
      const cur = all.find((x) => Number(x.id) === Number(this.planFolderParentId));
      this.planFolderParentId = cur && cur.parentId !== null && cur.parentId !== undefined
        ? Number(cur.parentId) : null;
    },

    onPlanFolderTap(f) {
      if (this.planFolderHasChildren(f)) {
        this.planFolderParentId = Number(f.id);
      } else if (f.isAlbum && f.playable) {
        this.createPlanFromFolder(f);
      }
    },

    async createPlanFromFolder(f) {
      if (this.planSourceChangePlanId) {
        const planId = this.planSourceChangePlanId;
        const stepId = this.planSourceChangeStepId;
        this.planSourceChangePlanId = 0;
        this.planSourceChangeStepId = 0;
        this.planFolderPickerOpen = false;
        const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
        await this.cmd('CHANGE_PLAN_SOURCE', {
          planId: planId,
          stepId: stepId || undefined,
          sourceUri: f.path,
          source: f.source || 'LOCAL'
        });
        if (!this.lastCmdError) this._schedulePostWriteFallback(baseRev);
        this.toast(stepId ? '已更换当前步骤目录，其他时段不受影响' : '已更换目录，进度与内容选择已重置');
        return;
      }
      const attachSlotId = Number(this.addStepForSlotId) || 0;
      const folderSource = f.source || 'LOCAL';
      if (attachSlotId) {
        const existing = this.findExistingPlanByDir(folderSource, f.path);
        if (existing) {
          this.planFolderPickerOpen = false;
          this.duplicatePlanPrompt = {
            slotId: attachSlotId,
            existingPlan: existing,
            source: folderSource,
            sourceUri: f.path,
            name: f.name
          };
          this.duplicatePlanPromptOpen = true;
          return;
        }
      }
      await this.finalizeCreatePlan(folderSource, f.path, f.name, attachSlotId);
    },

    formatDateTime(iso) {
      if (!iso) return '';
      const m = String(iso).match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/);
      return m ? (m[2] + '-' + m[3] + ' ' + m[4] + ':' + m[5]) : iso;
    },

    // ==================== Tab 1: 播控台 ====================

    isGloballyPaused() {
      const ctrl = (this.scheduleState && this.scheduleState.control) || {};
      const nowSec = Math.floor(Date.now() / 1000);
      if (ctrl.isPaused) {
        const until = Number(ctrl.pausedUntilEpochSec || 0);
        return until <= 0 || until > nowSec;
      }
      // 兼容尚未拉取排课快照时仅依赖 status.globalPausedUntil 的场景
      const statusUntil = Number((this.status && this.status.globalPausedUntil) || 0);
      const statusUntilSec = statusUntil > 1e12 ? Math.floor(statusUntil / 1000) : statusUntil;
      return statusUntilSec > nowSec;
    },

    async toggleGlobalPause() {
      if (this.pending.globalPause) return;
      this.pending.globalPause = true;
      const baseRev = Number((this._scheduleVer && this._scheduleVer.rev) || 0);
      const ctrl = this.scheduleState.control || (this.scheduleState.control = {});
      const prevPaused = !!ctrl.isPaused;
      const prevUntil = ctrl.pausedUntilEpochSec || null;
      const currentlyPaused = this.isGloballyPaused();
      let payload;
      if (currentlyPaused) {
        payload = { isPaused: false, pausedUntilEpochSec: null };
        ctrl.isPaused = false;
        ctrl.pausedUntilEpochSec = null;
      } else {
        const end = new Date();
        end.setHours(23, 59, 59, 0);
        const endOfToday = Math.floor(end.getTime() / 1000);
        payload = { isPaused: true, pausedUntilEpochSec: endOfToday };
        ctrl.isPaused = true;
        ctrl.pausedUntilEpochSec = endOfToday;
      }
      try {
        await this.cmd('SET_SCHEDULE_PAUSED', payload);
        if (this.lastCmdError) {
          ctrl.isPaused = prevPaused;
          ctrl.pausedUntilEpochSec = prevUntil;
          return;
        }
        this._schedulePostWriteFallback(baseRev);
        this.toast(currentlyPaused ? '已恢复排课' : '今日排课已暂停，明早自动恢复');
      } finally {
        this.pending.globalPause = false;
      }
    },

    async togglePlayPause() {
      const now = Date.now();
      if (now - (this._lastPlayToggleAtMs || 0) < 180) return;
      this._lastPlayToggleAtMs = now;
      if (!this.transport) {
        this.toast('请先点击顶部「配对状态」完成设备配对');
        return;
      }
      if (this._blockWriteWithToast()) return;
      const prev = !!(this.status && this.status.playing);
      const next = !prev;
      this.status.playing = next;
      this.setOptimisticGuard('playing', next, 2500);
      await this.cmd('PAUSE_RESUME');
      if (this.lastCmdError) {
        this.clearOptimisticGuard('playing');
        this.status.playing = prev;
      }
    },

    // 播控滑块防误触状态机（支持进度条/倍速/音量，纵向优先滚屏、禁用轨道单点跳变）
    activeSliderKind: null,
    _sliderGesture: null,
    _speedCommitTimer: null,
    _volumeCommitTimer: null,

    /** 倍速按 0.05x 步进吸附（0.50x ~ 2.00x） */
    snapSpeed(val) {
      const snapped = Math.round(Number(val) * 20) / 20;
      return Math.min(2.0, Math.max(0.5, Number(snapped.toFixed(2))));
    },

    /** 音量按 5% 步进吸附（0% ~ 100%） */
    snapVolume(val) {
      const snapped = Math.round(Number(val) / 5) * 5;
      return Math.min(100, Math.max(0, snapped));
    },

    /** 获取指定滑块的当前 0..100 填充百分比 */
    sliderPercent(kind) {
      if (kind === 'seek') {
        const r = Math.min(1, Math.max(0, Number(this.seekSliderValue()) || 0));
        return r * 100;
      }
      if (kind === 'speed') {
        const v = this.speedDraft != null ? Number(this.speedDraft) : Number(this.status.speed || 1.0);
        return Math.min(100, Math.max(0, ((v - 0.5) / 1.5) * 100));
      }
      if (kind === 'volume') {
        const v = this.volumeDraft != null ? Number(this.volumeDraft) : Number((this.status.volume && this.status.volume.current) || 0);
        return Math.min(100, Math.max(0, v));
      }
      return 0;
    },

    /** 由水平指针坐标换算 0..1 滑块比例（两端各留 11px 拇指半径） */
    _sliderRatioFromClientX(rect, clientX) {
      const radius = 11;
      const usable = Math.max(1, rect.width - radius * 2);
      return Math.min(1, Math.max(0, (clientX - rect.left - radius) / usable));
    },

    /** 播控滑块 pointerdown：触摸/笔仅记录起点防误触；鼠标允许点击轨道直接定位并立即拖动 */
    sliderPointerDown(kind, e) {
      if (e.button !== undefined && e.button !== 0 && e.pointerType === 'mouse') return;
      if (kind === 'seek' && !this.status.track) return;
      const el = e.currentTarget;
      const rect = el.getBoundingClientRect();
      const currentRatio = this.sliderPercent(kind) / 100;
      const thumbX = rect.left + 11 + currentRatio * Math.max(1, rect.width - 22);
      const onThumb = Math.abs(e.clientX - thumbX) <= 24;
      const isMouse = e.pointerType === 'mouse';
      this._sliderGesture = {
        kind,
        el,
        pointerId: e.pointerId,
        startX: e.clientX,
        startY: e.clientY,
        rect,
        onThumb,
        dragging: isMouse,
        lastSent: null
      };
      if (isMouse) {
        // 桌面鼠标：按下即定位，无需命中拇指热区或长按等待
        this.activeSliderKind = kind;
        try { el.setPointerCapture(e.pointerId); } catch (_) {}
        if (e.cancelable) e.preventDefault();
        this._applySliderPointerPreview(this._sliderGesture, e.clientX);
      }
    },

    _applySliderPointerPreview(g, clientX) {
      const ratio = this._sliderRatioFromClientX(g.rect, clientX);
      if (g.kind === 'seek') {
        this.onSeekInput(ratio);
      } else if (g.kind === 'speed') {
        const snapped = this.snapSpeed(0.5 + ratio * 1.5);
        if (this.speedDraft !== snapped) {
          this.speedDraft = snapped;
          this._scheduleDebouncedSpeedCommit(snapped, g);
        }
      } else if (g.kind === 'volume') {
        const snapped = this.snapVolume(ratio * 100);
        if (this.volumeDraft !== snapped) {
          this.volumeDraft = snapped;
          this._scheduleDebouncedVolumeCommit(snapped, g);
        }
      }
    },

    /** 播控滑块 pointermove：纵向划屏放行，仅横向位移超阈值或按住拇指拖动才生效 */
    sliderPointerMove(e) {
      const g = this._sliderGesture;
      if (!g || g.pointerId !== e.pointerId) return;
      const dx = e.clientX - g.startX;
      const dy = e.clientY - g.startY;
      if (!g.dragging) {
        // 纵向滚动主导：立刻放弃跟踪，交给浏览器页面滚动
        if (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > 8) {
          this._sliderGesture = null;
          return;
        }
        const dragThreshold = g.onThumb ? 3 : 8;
        if (Math.abs(dx) < dragThreshold || Math.abs(dx) < Math.abs(dy)) {
          return;
        }
        g.dragging = true;
        this.activeSliderKind = g.kind;
        try { g.el.setPointerCapture(g.pointerId); } catch (_) {}
      }
      if (e.cancelable) e.preventDefault();
      this._applySliderPointerPreview(g, e.clientX);
    },

    /** 播控滑块 pointerup：仅在真实拖拽过的情况下提交最终值，纯点击轨道直接忽略 */
    async sliderPointerUp(e) {
      const g = this._sliderGesture;
      if (!g || g.pointerId !== e.pointerId) return;
      this._sliderGesture = null;
      this.activeSliderKind = null;
      try { if (g.el.hasPointerCapture && g.el.hasPointerCapture(g.pointerId)) g.el.releasePointerCapture(g.pointerId); } catch (_) {}
      if (!g.dragging) return;
      if (this._blockWriteWithToast()) {
        this.seekDragRatio = null;
        this.speedDraft = null;
        this.volumeDraft = null;
        return;
      }
      if (g.kind === 'seek') {
        const ratio = this.seekDragRatio != null ? this.seekDragRatio : this._sliderRatioFromClientX(g.rect, e.clientX);
        await this.onSeekCommit(ratio);
      } else if (g.kind === 'speed') {
        if (this._speedCommitTimer) { clearTimeout(this._speedCommitTimer); this._speedCommitTimer = null; }
        const val = this.speedDraft != null ? this.speedDraft : this.snapSpeed(0.5 + this._sliderRatioFromClientX(g.rect, e.clientX) * 1.5);
        this.speedDraft = null;
        if (g.lastSent !== val) {
          await this.setSpeed(val, { skipGuard: true });
        } else {
          this.status.speed = val;
          this.toast('倍速已设为 ' + val.toFixed(2) + 'x');
        }
      } else if (g.kind === 'volume') {
        if (this._volumeCommitTimer) { clearTimeout(this._volumeCommitTimer); this._volumeCommitTimer = null; }
        const val = this.volumeDraft != null ? this.volumeDraft : this.snapVolume(this._sliderRatioFromClientX(g.rect, e.clientX) * 100);
        this.volumeDraft = null;
        if (g.lastSent !== val) {
          await this.setVolume(val, { skipGuard: true });
        } else {
          this.status.volume.current = val;
          this.toast('音量已设为 ' + val + '%');
        }
      }
    },

    /** 播控滑块手势被系统取消时清理预览态 */
    sliderPointerCancel(e) {
      const g = this._sliderGesture;
      if (!g || (e && g.pointerId !== e.pointerId)) return;
      this._sliderGesture = null;
      this.activeSliderKind = null;
      if (this._speedCommitTimer) { clearTimeout(this._speedCommitTimer); this._speedCommitTimer = null; }
      if (this._volumeCommitTimer) { clearTimeout(this._volumeCommitTimer); this._volumeCommitTimer = null; }
      if (g.kind === 'seek') this.seekDragRatio = null;
      if (g.kind === 'speed') this.speedDraft = null;
      if (g.kind === 'volume') this.volumeDraft = null;
    },

    _scheduleDebouncedSpeedCommit(val, gesture) {
      if (this._speedCommitTimer) clearTimeout(this._speedCommitTimer);
      this._speedCommitTimer = setTimeout(async () => {
        this._speedCommitTimer = null;
        if (gesture) gesture.lastSent = val;
        this.status.speed = val;
        await this.cmd('SET_SPEED', { speed: val }, true);
      }, 150);
    },

    _scheduleDebouncedVolumeCommit(val, gesture) {
      if (this._volumeCommitTimer) clearTimeout(this._volumeCommitTimer);
      this._volumeCommitTimer = setTimeout(async () => {
        this._volumeCommitTimer = null;
        if (gesture) gesture.lastSent = val;
        this.status.volume.current = val;
        await this.cmd('SET_VOLUME', { volume: val }, true);
      }, 150);
    },

    /** 键盘左右方向键微调支持 */
    async sliderKeyDown(kind, e) {
      const dir = (e.key === 'ArrowRight' || e.key === 'ArrowUp') ? 1
        : (e.key === 'ArrowLeft' || e.key === 'ArrowDown') ? -1 : 0;
      if (!dir) return;
      e.preventDefault();
      if (kind === 'seek') {
        if (!this.status.track) return;
        const next = Math.min(1, Math.max(0, this.seekSliderValue() + dir * 0.05));
        await this.onSeekCommit(next);
      } else if (kind === 'speed') {
        await this.adjustSpeed(dir * 0.05);
      } else if (kind === 'volume') {
        const cur = Number((this.status.volume && this.status.volume.current) || 0);
        await this.setVolume(this.snapVolume(cur + dir * 5));
      }
    },

    onSpeedInput(val) {
      this.speedDraft = this.snapSpeed(val);
    },

    async commitSpeed(val) {
      const clamped = this.snapSpeed(val);
      this.speedDraft = null;
      await this.setSpeed(clamped);
    },

    async setSpeed(val, opts) {
      const skipGuard = !!(opts && opts.skipGuard);
      if (!skipGuard && this.pending.speed) return null;
      if (this._blockWriteWithToast()) {
        this.speedDraft = null;
        return null;
      }
      if (!skipGuard) this.pending.speed = true;
      const prev = (this.status && this.status.speed != null) ? this.status.speed : 1.0;
      const clamped = this.snapSpeed(val);
      this.status.speed = clamped;
      this.setOptimisticGuard('speed', clamped, 2500);
      this.speedDraft = null;
      try {
        await this.cmd('SET_SPEED', { speed: clamped });
        if (this.lastCmdError) {
          this.clearOptimisticGuard('speed');
          if (this.status.speed === clamped) this.status.speed = prev;
          return;
        }
        this.toast('倍速已设为 ' + clamped.toFixed(2) + 'x');
      } finally {
        if (!skipGuard) this.pending.speed = false;
      }
    },

    async adjustSpeed(delta) {
      if (this.pending.speed) return;
      const base = this.speedDraft != null ? this.speedDraft : (this.status.speed || 1.0);
      const next = this.snapSpeed(Number(base) + delta);
      await this.setSpeed(next);
    },

    // 播放列表 / 定时播放
    playlistOpen: false,
    clearQueueConfirmOpen: false,
    sleepTimerOpen: false,
    sleepTimerCustom: 30,
    sleepTimerPresetMin: null,
    nowMs: Date.now(),
    clockMinuteTick: Date.now(),
    // 进度条拖动中的本地比例（null 表示跟随设备状态）
    seekDragRatio: null,

    async seekRatio(ratio) {
      const dur = (this.status.track && this.status.track.durMs) || 0;
      if (dur <= 0) return;
      const posMs = Math.round(Number(ratio) * dur);
      await this.cmd('SEEK', { posMs }, true);
    },

    /** 进度条显示值：拖动中优先用本地值，松手后跟回设备状态 */
    seekSliderValue() {
      if (this.seekDragRatio != null) return this.seekDragRatio;
      const t = this.status.track;
      return t && t.durMs > 0 ? t.posMs / t.durMs : 0;
    },

    seekDisplayPosMs() {
      const t = this.status.track;
      if (!t) return 0;
      if (this.seekDragRatio != null && t.durMs > 0) return Math.round(this.seekDragRatio * t.durMs);
      return t.posMs;
    },

    seekRemainingMs() {
      const t = this.status && this.status.track;
      if (!t || !(Number(t.durMs) > 0)) return 0;
      return Math.max(0, Number(t.durMs) - Number(this.seekDisplayPosMs() || 0));
    },

    onSeekInput(val) {
      this.seekDragRatio = Number(val);
    },

    async onSeekCommit(val) {
      this.seekDragRatio = Number(val);
      const dur = (this.status.track && this.status.track.durMs) || 0;
      if (dur > 0 && this.status.track) {
        const targetPosMs = Math.round(Number(val) * dur);
        this.status.track.posMs = targetPosMs;
        this.setOptimisticGuard('track.posMs', targetPosMs, 2500);
      }
      await this.seekRatio(val);
      // 命令完成后留 800ms 缓冲再释放，避免公网延迟 >500ms 时滑块弹回旧位置
      setTimeout(() => { this.seekDragRatio = null; }, 800);
    },

    // 5 / 10 分钟临时暂停：仅本地 nowMs 倒计时，绝不新增每秒发包
    tempPauseRemainingMs() {
      const until = Number((this.status && this.status.tempPauseUntilMs) || 0);
      if (!(until > 0)) return 0;
      return Math.max(0, until - this.nowMs);
    },

    tempPauseActive() {
      const until = Number((this.status && this.status.tempPauseUntilMs) || 0);
      return until > 0 && this.tempPauseRemainingMs() > 0;
    },

    tempPauseText() {
      const totalSec = Math.max(0, Math.ceil(this.tempPauseRemainingMs() / 1000));
      const h = Math.floor(totalSec / 3600);
      const m = Math.floor((totalSec % 3600) / 60);
      const s = totalSec % 60;
      const mm = String(m).padStart(2, '0');
      const ss = String(s).padStart(2, '0');
      const clock = h > 0 ? (String(h).padStart(2, '0') + ':' + mm + ':' + ss) : (mm + ':' + ss);
      return clock + ' 后自动续播';
    },

    tempPauseTierActive(minutes) {
      return this.tempPauseActive() && Number(this.status && this.status.tempPauseMinutes) === Number(minutes);
    },

    canTriggerTempPause() {
      return Boolean((this.status && this.status.playing) || this.tempPauseActive());
    },

    async triggerTempPause(minutes) {
      const m = Number(minutes) === 10 ? 10 : 5;
      const res = await this.runCmd('tempPause' + m, 'TEMP_PAUSE', { minutes: m, allowToggleOff: true }, { success: '' });
      if (this.lastCmdError) return null;
      if (res && res.active === false) {
        this.toast('已恢复播放');
      } else if (res && res.active === true) {
        this.toast('已临时暂停 ' + m + ' 分钟');
      }
      return res;
    },

    async cancelTempPause(resume) {
      const r = !!resume;
      return this.runCmd(
        r ? 'tempPauseResume' : 'tempPauseCancel',
        'CANCEL_TEMP_PAUSE',
        { resume: r },
        { success: r ? '已立即续播' : '已取消自动续播' }
      );
    },

    // 倒计时归零后静默校正一次 GET_STATUS（按 tempPauseUntilMs 仅触发一次，防漏收推送且绝不循环请求）
    _resyncTempPauseExpiryOnce() {
      const until = Number((this.status && this.status.tempPauseUntilMs) || 0);
      if (!(until > 0) || this.nowMs < until + 1500) return;
      if (!this.transport || typeof this.transport.sendCommand !== 'function') return;
      if (this._tempPauseResyncUntilMs === until) return;
      this._tempPauseResyncUntilMs = until;
      try {
        Promise.resolve(this.transport.sendCommand('GET_STATUS', null))
          .then((snap) => {
            if (snap && typeof snap === 'object') this.applyStatusSnapshot(snap);
          })
          .catch(() => {});
      } catch (_) {}
    },

    sleepTimerActive() {
      const end = Number(this.status.sleepTimerEndAtMs || 0);
      const active = end > 0 || !!this.status.sleepTimerStopAfterTrack;
      if (!active && this.sleepTimerPresetMin !== null) this.sleepTimerPresetMin = null;
      return active;
    },

    sleepTimerText() {
      if (this.status.sleepTimerStopAfterTrack) return '定时停止：播完当前这首后停止';
      const end = Number(this.status.sleepTimerEndAtMs || 0);
      if (!end) return '';
      const leftSec = Math.max(0, Math.floor((end - this.nowMs) / 1000));
      const mm = String(Math.floor(leftSec / 60)).padStart(2, '0');
      const ss = String(leftSec % 60).padStart(2, '0');
      return `定时停止：还剩 ${mm}:${ss}`;
    },

    closePlaylistSheet() {
      this.playlistOpen = false;
      this.clearQueueConfirmOpen = false;
    },

    isUnsupportedClearQueueError(err) {
      const raw = String((err && err.message) || err || '').trim();
      if (!raw) return false;
      const upper = raw.toUpperCase();
      if (upper.includes('PIN_INVALID') || upper.includes('HTTP 401')) return false;
      const lower = raw.toLowerCase();
      return raw.includes('未知指令') ||
        lower.includes('unknown') ||
        lower.includes('unsupported') ||
        lower.includes('not found') ||
        lower.includes('http 404') ||
        /\b404\b/.test(lower);
    },

    async clearQueue() {
      if (this.isPending('clearQueue')) return false;
      const queue = this.status && this.status.queue;
      if (!Array.isArray(queue) || queue.length === 0) {
        this.clearQueueConfirmOpen = false;
        return false;
      }
      this.pending.clearQueue = true;
      try {
        this.lastCmdError = null;
        await this.cmd('CLEAR_QUEUE', null, true);
        if (this.lastCmdError) {
          const errMsg = String((this.lastCmdError && this.lastCmdError.message) || '');
          if (errMsg.includes('PIN_INVALID') || errMsg.includes('HTTP 401')) {
            this.markLocalAuthFailed('PIN_INVALID');
            this.toast('PIN 码不匹配，请在配对页核对 PIN');
          } else if (this.isUnsupportedClearQueueError(this.lastCmdError)) {
            this.clearQueueConfirmOpen = false;
            this.toast('当前设备版本暂不支持远程清空队列，请更新「拾级伴听」App');
          } else {
            this.toast('操作失败：' + (errMsg || '网络异常'));
          }
          return false;
        }
        this.status.playing = false;
        this.status.track = null;
        this.status.activeScheduleName = null;
        this.status.queue = [];
        this.status.queueIndex = 0;
        this.status.queueTotal = 0;
        this.status.sleepTimerEndAtMs = 0;
        this.status.sleepTimerStopAfterTrack = false;
        this.status.tempPauseUntilMs = null;
        this.status.tempPauseMinutes = 0;
        this.status.abLoop = { active: false, aMs: 0, bMs: 0 };
        this._lastQueueHash = '';
        this.clearQueueConfirmOpen = false;
        this.playlistOpen = false;
        this.toast('已清空播放列表');
        return true;
      } finally {
        this.pending.clearQueue = false;
      }
    },

    async playQueueIndex(index) {
      await this.cmd('PLAY_QUEUE_INDEX', { index: Number(index) }, true);
      if (this.lastCmdError) return;
      this.playlistOpen = false;
    },

    async startSleepTimer(minutes) {
      const m = Math.max(1, Math.round(Number(minutes) || 0));
      await this.cmd('SET_SLEEP_TIMER', { minutes: m });
      if (this.lastCmdError) return;
      this.sleepTimerPresetMin = m;
      this.sleepTimerOpen = false;
      this.toast('已开始定时：' + m + ' 分钟后停止');
    },

    /** 自定义定时分钟数：复用上下滚动轮盘选择器并直接启动定时 */
    openSleepTimerWheel() {
      const options = [];
      for (let m = 1; m <= 180; m++) options.push({ value: m, label: m + ' 分钟' });
      const current = Math.max(1, Math.min(180, Math.round(Number(this.sleepTimerCustom) || 30)));
      const initIdx = current - 1;
      this.wheelTitle = '定时停止（分钟）';
      this.wheelOptions = options;
      this.wheelSelectedIdx = initIdx;
      this.wheelOnConfirm = async (val) => {
        const m = Number(val);
        this.sleepTimerCustom = m;
        await this.startSleepTimer(m);
      };
      this.wheelOpen = true;
      this.$nextTick(() => {
        if (this.$refs.wheelScroller) this.$refs.wheelScroller.scrollTop = initIdx * 44;
      });
    },

    async startSleepTimerFinishTrack() {
      await this.cmd('SET_SLEEP_TIMER_FINISH_TRACK');
      if (this.lastCmdError) return;
      this.sleepTimerPresetMin = null;
      this.sleepTimerOpen = false;
      this.toast('已设置：播完当前这首后停止');
    },

    async cancelSleepTimer() {
      await this.cmd('CANCEL_SLEEP_TIMER', {});
      if (this.lastCmdError) return;
      this.sleepTimerPresetMin = null;
      this.toast('已取消定时停止');
    },

    onVolumeInput(val) {
      this.volumeDraft = this.snapVolume(val);
    },

    async commitVolume(val) {
      const v = this.snapVolume(val);
      this.volumeDraft = null;
      await this.setVolume(v);
    },

    async setVolume(val, opts) {
      const skipGuard = !!(opts && opts.skipGuard);
      if (!skipGuard && this.pending.volume) return null;
      if (this._blockWriteWithToast()) {
        this.volumeDraft = null;
        return null;
      }
      if (!skipGuard) this.pending.volume = true;
      const prev = Number((this.status.volume && this.status.volume.current) || 0);
      const v = this.snapVolume(val);
      this.status.volume.current = v;
      this.setOptimisticGuard('volume.current', v, 2500);
      this.volumeDraft = null;
      try {
        await this.cmd('SET_VOLUME', { volume: v });
        if (this.lastCmdError) {
          this.clearOptimisticGuard('volume.current');
          if (this.status.volume.current === v) this.status.volume.current = prev;
          return;
        }
        this.toast('音量已设为 ' + v + '%');
      } finally {
        if (!skipGuard) this.pending.volume = false;
      }
    },

    async toggleLoudnessNorm() {
      if (this.pending.loudness) return;
      if (this._blockWriteWithToast()) return;
      this.pending.loudness = true;
      const prev = !!(this.status.settings && this.status.settings.loudnessNorm);
      const next = !prev;
      if (!this.status.settings) this.status.settings = {};
      this.status.settings.loudnessNorm = next;
      this.setOptimisticGuard('settings.loudnessNorm', next, 2500);
      try {
        await this.cmd('UPDATE_SETTINGS', { loudnessNorm: next });
        if (this.lastCmdError) {
          this.clearOptimisticGuard('settings.loudnessNorm');
          this.status.settings.loudnessNorm = prev;
          return;
        }
        this.toast(next ? '已开启实时响度均衡' : '已关闭实时响度均衡');
      } finally {
        this.pending.loudness = false;
      }
    },

    cacheUsageSummaryText() {
      const usedMb = Number(this.status.settings && this.status.settings.cacheUsedMb) || 0;
      if (usedMb <= 0) return '';
      const usedStr = usedMb >= 1024 ? (usedMb / 1024).toFixed(2) + ' GB' : usedMb + ' MB';
      return `已缓存 ${usedStr}`;
    },

    async setCacheLimitMb(val) {
      if (this.pending.cacheLimit) return;
      if (this._blockWriteWithToast()) return;
      this.pending.cacheLimit = true;
      const limitMb = Math.max(0, Math.round(Number(val) || 0));
      if (!this.status.settings) this.status.settings = {};
      const prev = this.status.settings.cacheLimitMb;
      this.status.settings.cacheLimitMb = limitMb;
      this.setOptimisticGuard('settings.cacheLimitMb', limitMb, 2500);
      try {
        await this.cmd('UPDATE_SETTINGS', { cacheLimitMb: limitMb });
        if (this.lastCmdError) {
          this.clearOptimisticGuard('settings.cacheLimitMb');
          this.status.settings.cacheLimitMb = prev;
          return;
        }
        this.toast('缓存上限已设为 ' + (limitMb <= 0 ? '不限' : (limitMb / 1024) + ' GB'));
      } finally {
        this.pending.cacheLimit = false;
      }
    },

    async evictCacheLruNow() {
      const res = await this.runCmd('evictLru', 'EVICT_CACHE_LRU', null);
      if (res) {
        if (this.status.settings) this.status.settings.cacheUsedMb = res.remainingUsedMb || 0;
        if (res.evictedFiles > 0) {
          const mb = Math.max(1, Math.round((res.freedBytes || 0) / (1024 * 1024)));
          this.toast(`已清理 ${res.evictedFiles} 个最久没听的本地副本，释放约 ${mb} MB`);
          if (this.libSource === 'local') this.loadLocalDir(this.currentParentId);
        } else {
          this.toast('当前缓存未超上限，无需清理');
        }
      }
    },

    // ==================== Tab 1 长曲名跑马灯 ====================

    /**
     * 曲名行单行不换行；超出卡片宽度时首尾相接循环左移（第二份曲名为接续副本），放得下则静止。
     * 曲名变化或卡片宽度变化时由 ResizeObserver 自动重算。
     */
    initTitleMarquee(wrap) {
      const inner = wrap.firstElementChild;
      const first = inner.children[0];
      const second = inner.children[1];
      let anim = null;
      const restart = () => {
        if (anim) anim.cancel();
        anim = null;
        const overflow = first.getBoundingClientRect().width > wrap.getBoundingClientRect().width + 2;
        wrap.classList.toggle('is-looping', overflow);
        if (!overflow || !inner.animate) return;
        // 一个循环周期 = 曲名宽度 + 间隔：位移到这里时接续副本恰好回到起始位置
        const segment = second.getBoundingClientRect().left - first.getBoundingClientRect().left;
        anim = inner.animate(
          [
            { transform: 'translateX(0)' },
            { transform: `translateX(-${segment}px)` }
          ],
          { duration: Math.max(1200, segment * 25), iterations: Infinity } // 约 40px/秒
        );
      };
      if (window.ResizeObserver) {
        const observer = new ResizeObserver(restart);
        observer.observe(wrap);
        observer.observe(inner);
      } else {
        window.addEventListener('resize', restart);
      }
      restart();
    },

    /** 顶栏副标防硬切舒缓跑马灯：仅溢出时滚动；停顿期无左侧渐隐，避免首字左侧泛白 */
    initSubMarquee(wrap) {
      const inner = wrap.firstElementChild;
      if (!inner || inner.children.length < 2) return;
      const first = inner.children[0];
      const second = inner.children[1];
      let anim = null;
      let pauseTimer = null;
      let runToken = 0;
      const pauseMs = 1800;
      const reducedQuery = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)');
      const stop = () => {
        runToken += 1;
        if (pauseTimer !== null) {
          clearTimeout(pauseTimer);
          pauseTimer = null;
        }
        if (anim) {
          anim.onfinish = null;
          anim.cancel();
          anim = null;
        }
        wrap.classList.remove('is-scrolling');
      };
      const restart = () => {
        stop();
        if (reducedQuery && reducedQuery.matches) {
          wrap.classList.remove('is-looping');
          return;
        }
        const wrapWidth = wrap.getBoundingClientRect().width;
        const textWidth = first.getBoundingClientRect().width;
        const overflow = wrapWidth > 0 && textWidth > wrapWidth + 2;
        wrap.classList.toggle('is-looping', overflow);
        if (!overflow || !inner.animate) return;
        const segment = second.getBoundingClientRect().left - first.getBoundingClientRect().left;
        if (!(segment > 0)) return;
        const moveMs = Math.max(2600, segment * 45); // 约 22px/秒，比曲名更舒缓
        const scheduleCycle = (token) => {
          if (token !== runToken || wrap.isConnected === false) return;
          // 停顿在起点：去掉 is-scrolling，仅保留右侧渐隐，首字左侧清晰无遮罩
          wrap.classList.remove('is-scrolling');
          pauseTimer = setTimeout(() => {
            pauseTimer = null;
            if (token !== runToken || wrap.isConnected === false) return;
            wrap.classList.add('is-scrolling');
            anim = inner.animate(
              [
                { transform: 'translateX(0)' },
                { transform: `translateX(-${segment}px)` }
              ],
              { duration: moveMs, iterations: 1, easing: 'linear' }
            );
            anim.onfinish = () => {
              if (token !== runToken) return;
              anim = null;
              scheduleCycle(token);
            };
          }, pauseMs);
        };
        scheduleCycle(runToken);
      };
      if (window.ResizeObserver) {
        const ro = new ResizeObserver(restart);
        ro.observe(wrap);
        ro.observe(inner);
      } else {
        window.addEventListener('resize', restart);
      }
      if (window.MutationObserver) {
        const mo = new MutationObserver(restart);
        mo.observe(first, { childList: true, characterData: true, subtree: true });
      }
      if (reducedQuery && reducedQuery.addEventListener) {
        reducedQuery.addEventListener('change', restart);
      }
      requestAnimationFrame(restart);
    },

    // ==================== Tab 2: 播放计划与同构预览 ====================

// ==================== 步骤高级策略参数读写 (modeParamsJson) ====================

// ==================== 双列时间轮盘选择器（时 : 分） ====================

// ==================== 计划编辑器：目录逐级选择器 ====================

    /** 可直接选择的目录：本地有文件的专辑 + 本次编辑临时加入的云端目录 */
/** 已有步骤引用的纯云端目录也放进候选，避免回显成「目录已失效」 */
/** 当前层级的子目录：只保留自身可选或子树里有可选目录的分支 */
/** 步骤上显示的已选目录名；目录已被清空时提示重新选择 */
// ==================== 指定曲目勾选与排序 ====================

// ==================== 计划编辑器内直选网盘目录 ====================

async addCurrentCloudDirToNewSchedule() {
      if (!this.cloudPath || this.cloudPath === '/') {
        this.toast('请先进入包含音频的网盘文件夹');
        return;
      }
      this.toast('正在同步网盘专辑...');
      const res = await this.cmd('ENQUEUE_DOWNLOAD', {
        sourceId: this.cloudSource ? this.cloudSource.id : null,
        remoteDirPath: this.cloudPath,
        recursive: false,
        syncOnly: true,
        entries: []
      });
      if (!res || !res.folderId) {
        this.toast('当前目录未找到音频文件');
        return;
      }
      const name = this.cloudPath.replace(/\/+$/, '').split('/').pop() || '网盘计划';
      const created = await this.cmd('CREATE_PLAN', {
        sourceUri: this.cloudPath.replace(/^\/+/, ''),
        source: 'NETDISK',
        name: name
      });
      if (created) {
        this.toast('已创建计划，请到「播放计划」添加时段');
        this.tab = 'schedules';
        this.persistActiveTab();
        try { window.scrollTo(0, 0); } catch (_) {}
        await this.loadScheduleState();
      }
    },

    // ==================== 上下滑动轮盘选择器 ====================

onWheelScroll(e) {
      const top = e.target.scrollTop;
      const idx = Math.max(0, Math.min(this.wheelOptions.length - 1, Math.round(top / 44)));
      this.wheelSelectedIdx = idx;
    },

    tapWheelItem(idx) {
      this.wheelSelectedIdx = idx;
      const scroller = this.$refs.wheelScroller;
      if (scroller) scroller.scrollTo({ top: idx * 44, behavior: 'smooth' });
    },

    confirmWheel() {
      const opt = this.wheelOptions[this.wheelSelectedIdx];
      if (this.wheelOnConfirm && opt !== undefined) {
        this.wheelOnConfirm(opt.value);
      }
      this.wheelOpen = false;
    },

// ==================== Tab 3: 资源库与网盘 ====================

    /** 统一失效目录 TTL 缓存（scope: 'all' | 'local' | 'cloud'） */
    invalidateDirCache(scope = 'all') {
      if (scope === 'all' || scope === 'local') {
        this._localDirCache = {};
      }
      if (scope === 'all' || scope === 'cloud') {
        this._cloudDirCache = {};
      }
    },

    async loadLocalDir(parentId, crumbs, opts) {
      this.libOpenKey = '';
      const options = opts || {};
      const LOCAL_DIR_TTL_MS = 60 * 1000;
      const cacheKey = String(parentId || 0);
      this.currentParentId = parentId || null;
      if (Array.isArray(crumbs)) {
        this.localBreadcrumbs = crumbs;
      } else if (!parentId) {
        this.localBreadcrumbs = [];
      }
      const cached = this._localDirCache && this._localDirCache[cacheKey];
      const hasCached = !!cached;
      const hasVisible = hasCached || this.dirFolders.length > 0 || this.dirTracks.length > 0;
      if (hasCached) {
        this.currentParentFolder = cached.parentFolder || null;
        this.dirFolders = cached.folders || [];
        this.dirTracks = cached.tracks || [];
        const cachedTs = Number(cached.ts || cached.fetchedAtMs || 0);
        if (!options.force && cachedTs > 0 && (Date.now() - cachedTs < LOCAL_DIR_TTL_MS)) {
          return;
        }
      }
      if (hasVisible) {
        this.localSyncing = true;
      } else {
        this.localLoading = true;
      }
      let data = null;
      try {
        data = await this.cmd('LIST_LOCAL_DIR', { parentId: parentId || 0 }, true);
      } finally {
        this.localSyncing = false;
        this.localLoading = false;
      }
      if (data) {
        const filteredTracks = (data.tracks || []).filter((t) => !t.remotePath && t.localPath);
        const now = Date.now();
        if (!this._localDirCache) this._localDirCache = {};
        this._localDirCache[cacheKey] = {
          parentFolder: data.parentFolder || null,
          folders: data.folders || [],
          tracks: filteredTracks,
          ts: now,
          fetchedAtMs: now
        };
        if (String(this.currentParentId || 0) === cacheKey) {
          this.currentParentFolder = data.parentFolder || null;
          this.dirFolders = data.folders || [];
          this.dirTracks = filteredTracks;
        }
        if (parentId) {
          this.tracksCacheByFolder[parentId] = filteredTracks;
        }
        if (!parentId) this.localBreadcrumbs = [];
        // 来源隔离升级后首次进入设备本地页：若列表为空自动补扫一次，让旧缓存文件以 LOCAL 展示
        if (!parentId && this.dirFolders.length === 0 && this.dirTracks.length === 0 && !this.localAutoScanned) {
          this.localAutoScanned = true;
          await this.refreshLocalLibrary(false);
        }
      }
    },

    async openLocalFolder(folder) {
      if (!folder) return;
      await this.loadLocalDir(folder.id, this.localBreadcrumbs.concat([{ id: folder.id, name: folder.name, relativePath: folder.relativePath }]));
      this._recordLibraryHistoryEntry('local');
    },

    async openLocalCrumb(index) {
      const stack = Array.isArray(this.localBreadcrumbs) ? this.localBreadcrumbs : [];
      const target = stack[index];
      if (!target) {
        await this.loadLocalDir(0, []);
        return;
      }
      await this.loadLocalDir(target.id, stack.slice(0, index + 1));
    },

    localParentLabel() {
      const stack = Array.isArray(this.localBreadcrumbs) ? this.localBreadcrumbs : [];
      if (stack.length <= 1) return '全部目录';
      const parent = stack[stack.length - 2];
      return (parent && parent.name) ? String(parent.name) : '全部目录';
    },

    async goLocalUp() {
      const stack = Array.isArray(this.localBreadcrumbs) ? this.localBreadcrumbs : [];
      if (!stack.length) return;
      const parentIndex = stack.length - 2;
      if (parentIndex < 0) {
        await this.loadLocalDir(0, []);
        return;
      }
      const parent = stack[parentIndex];
      await this.loadLocalDir(parent.id, stack.slice(0, parentIndex + 1));
    },

    localWriteAvailable() {
      return this.transportMode === 'LOCAL';
    },

    localAuthHeaders() {
      const pin = String((this.pairForm && this.pairForm.pin) || '').trim();
      return pin ? { 'X-Xunting-Pin': pin } : {};
    },

    currentLocalRelativeDir() {
      const stack = Array.isArray(this.localBreadcrumbs) ? this.localBreadcrumbs : [];
      let raw = '';
      if (stack.length) {
        raw = String(stack[stack.length - 1].relativePath || '');
      } else if (this.currentParentFolder && this.currentParentFolder.relativePath) {
        raw = String(this.currentParentFolder.relativePath);
      }
      const clean = raw.replace(/\\/g, '/').replace(/^\/+|\/+$/g, '');
      if (!clean || clean === '_根目录') return '';
      return clean;
    },

    localUploadTargetPathLabel() {
      const stack = Array.isArray(this.localBreadcrumbs) ? this.localBreadcrumbs : [];
      const names = stack.map((c) => String((c && c.name) || '').trim()).filter(Boolean);
      if (!names.length && this.currentParentFolder && this.currentParentFolder.name) {
        names.push(String(this.currentParentFolder.name).trim());
      }
      return '设备本地 / ' + (names.length ? names.join(' / ') : '全部目录');
    },

    resolveLocalUploadTargetDir(currentRelativeDir) {
      const clean = String(currentRelativeDir == null ? '' : currentRelativeDir)
        .replace(/\\/g, '/')
        .replace(/^\/+|\/+$/g, '');
      if (!clean || clean === '_根目录') return '手动推送';
      return clean;
    },

    localUploadDialogTargetLabel() {
      const raw = this.currentLocalRelativeDir();
      if (!raw) return '设备本地 / 手动推送（根目录上传默认归档）';
      return '设备本地 / ' + raw;
    },

    localFolderNameError(rawName) {
      const name = String(rawName == null ? '' : rawName).trim();
      if (!name) return '请输入目录名称';
      if (name === '.' || name === '..') return '目录名称不能为 . 或 ..';
      if (name.startsWith('.')) return '目录名称不能以 . 开头';
      if (name.length > 80) return '目录名称过长（最多 80 个字符）';
      if (/[\\/:*?"<>|\u0000-\u001f]/.test(name)) {
        return '目录名称不能包含 \\ / : * ? " < > | 等非法字符';
      }
      return '';
    },

    openLocalMkdirDialog() {
      if (!this.localWriteAvailable()) {
        this.toast(this.localWriteUnavailableTip);
        return;
      }
      this.localMkdirName = '';
      this.localMkdirError = '';
      this.localMkdirBusy = false;
      this.localMkdirTargetLabel = this.localUploadTargetPathLabel();
      this.localMkdirOpen = true;
    },

    closeLocalMkdirDialog() {
      if (this.localMkdirBusy) return;
      this.localMkdirOpen = false;
      this.localMkdirError = '';
    },

    async submitLocalMkdir() {
      if (this.localMkdirBusy) return;
      if (!this.localWriteAvailable()) {
        this.toast(this.localWriteUnavailableTip);
        return;
      }
      const error = this.localFolderNameError(this.localMkdirName);
      if (error) {
        this.localMkdirError = error;
        return;
      }
      const name = String(this.localMkdirName || '').trim();
      this.localMkdirBusy = true;
      this.localMkdirError = '';
      try {
        const resp = await fetch('/api/local/mkdir', {
          method: 'POST',
          headers: Object.assign({ 'Content-Type': 'application/json' }, this.localAuthHeaders()),
          body: JSON.stringify({ parentDir: this.currentLocalRelativeDir(), name })
        });
        let data = null;
        try { data = await resp.json(); } catch (_) {}
        if (!resp.ok || !data || !data.ok) {
          const rawErr = (data && data.error) ? data.error : ('HTTP ' + resp.status);
          if (resp.status === 401 || rawErr === 'PIN_INVALID' || rawErr === 'HTTP_401') {
            this.markLocalAuthFailed('PIN_INVALID');
          }
          this.localMkdirError = rawErr === 'PIN_INVALID' ? 'PIN 码不匹配，请在配对页核对 PIN' : rawErr;
          return;
        }
        this.markLocalAuthSuccess();
        this.localMkdirOpen = false;
        this.localMkdirName = '';
        this.toast(data.alreadyExists ? '目录已存在，已刷新当前列表' : ('已创建目录：' + (data.path || name)));
        this.invalidateDirCache('local');
        await this.loadLocalDir(this.currentParentId, undefined, { force: true });
      } catch (e) {
        this.localMkdirError = '创建失败：' + ((e && e.message) || '网络异常');
      } finally {
        this.localMkdirBusy = false;
      }
    },

    resetLocalUploadState() {
      this.localUploadDir = this.resolveLocalUploadTargetDir(this.currentLocalRelativeDir());
      this.localUploadTargetLabel = this.localUploadDialogTargetLabel();
      this.localUploadConflictPolicy = 'skip';
      this.localUploadSelected = [];
      this.localUploadFilteredCount = 0;
      this.localUploadRunning = false;
      this.localUploadCancelled = false;
      this.localUploadFinished = false;
      this.localUploadCurrentName = '';
      this.localUploadCurrentProgress = 0;
      this.localUploadCurrentSize = 0;
      this.localUploadCompletedBytes = 0;
      this.localUploadTotalBytes = 0;
      this.localUploadTotalCount = 0;
      this.localUploadProcessedCount = 0;
      this.localUploadSuccessCount = 0;
      this.localUploadSkippedCount = 0;
      this.localUploadFailedCount = 0;
      this.localUploadErrors = [];
      this._localUploadXhr = null;
    },

    openLocalUploadDialog() {
      if (!this.localWriteAvailable()) {
        this.toast(this.localWriteUnavailableTip);
        return;
      }
      this.resetLocalUploadState();
      this.localUploadOpen = true;
    },

    closeLocalUploadDialog() {
      if (this.localUploadRunning) return;
      this.localUploadOpen = false;
    },

    normalizeLocalUploadRelativePath(raw) {
      return String(raw || '').replace(/\\/g, '/').replace(/^\/+|\/+$/g, '');
    },

    isAllowedLocalUploadFile(file) {
      const name = String((file && file.name) || '');
      if (!name || name.startsWith('.')) return false;
      const idx = name.lastIndexOf('.');
      if (idx <= 0 || idx === name.length - 1) return false;
      const ext = name.slice(idx + 1).toLowerCase();
      return ['mp3', 'm4a', 'aac', 'flac', 'wav', 'ogg', 'opus', 'wma', 'ape', 'alac',
        'mp4', 'mkv', 'mov', 'webm', 'm4v', 'avi', 'ts', 'flv'].includes(ext);
    },

    onLocalUploadFilesPicked(event, isFolder) {
      const input = event && event.target;
      const files = Array.from((input && input.files) || []);
      if (input) {
        try { input.value = ''; } catch (_) {}
      }
      const selected = [];
      let filtered = 0;
      files.forEach((file) => {
        if (!file || !this.isAllowedLocalUploadFile(file)) {
          filtered += 1;
          return;
        }
        let relativePath = '';
        if (isFolder) {
          relativePath = this.normalizeLocalUploadRelativePath(file.webkitRelativePath || file.name || '');
        }
        selected.push({ file, relativePath });
      });
      this.localUploadSelected = selected;
      this.localUploadFilteredCount = filtered;
      this.localUploadRunning = false;
      this.localUploadCancelled = false;
      this.localUploadFinished = false;
      this.localUploadCurrentName = '';
      this.localUploadCurrentProgress = 0;
      this.localUploadCurrentSize = 0;
      this.localUploadCompletedBytes = 0;
      this.localUploadProcessedCount = 0;
      this.localUploadSuccessCount = 0;
      this.localUploadSkippedCount = 0;
      this.localUploadFailedCount = 0;
      this.localUploadErrors = [];
      this.localUploadTotalCount = selected.length;
      this.localUploadTotalBytes = selected.reduce((sum, item) => sum + Number((item.file && item.file.size) || 0), 0);
      if (filtered > 0) this.toast(`已过滤 ${filtered} 个非音频文件`);
      if (selected.length === 0 && files.length > 0) this.toast('未选择可上传的音频文件');
    },

    localUploadOverallPercent() {
      const total = Number(this.localUploadTotalBytes || 0);
      const completed = Number(this.localUploadCompletedBytes || 0);
      const currentSize = Number(this.localUploadCurrentSize || 0);
      const currentLoaded = this.localUploadRunning
        ? currentSize * (Number(this.localUploadCurrentProgress || 0) / 100)
        : 0;
      if (total <= 0) return this.localUploadFinished ? 100 : 0;
      return Math.max(0, Math.min(100, Math.round(((completed + currentLoaded) / total) * 100)));
    },

    localUploadStatusText() {
      return `已处理 ${this.localUploadProcessedCount || 0} / ${this.localUploadTotalCount || 0}，成功 ${this.localUploadSuccessCount || 0} · 跳过 ${this.localUploadSkippedCount || 0} · 失败 ${this.localUploadFailedCount || 0}`;
    },

    uploadSingleLocalFile(item) {
      return new Promise((resolve) => {
        let xhr = null;
        let settled = false;
        const finish = (result) => {
          if (settled) return;
          settled = true;
          if (this._localUploadXhr === xhr) this._localUploadXhr = null;
          resolve(result);
        };
        try {
          xhr = new XMLHttpRequest();
        } catch (_) {
          resolve({ status: 'failed', error: '当前浏览器不支持上传' });
          return;
        }
        const params = new URLSearchParams();
        const baseDir = this.localUploadDir || this.resolveLocalUploadTargetDir(this.currentLocalRelativeDir());
        params.set('dir', baseDir);
        if (item.relativePath) {
          params.set('relativePath', item.relativePath);
        } else {
          params.set('filename', item.file.name);
        }
        params.set('conflictPolicy', this.localUploadConflictPolicy === 'overwrite' ? 'overwrite' : 'skip');
        params.set('fileSize', String(Number(item.file.size || 0)));
        xhr.open('POST', '/api/local/upload?' + params.toString(), true);
        xhr.setRequestHeader('Content-Type', 'application/octet-stream');
        const pin = String((this.pairForm && this.pairForm.pin) || '').trim();
        if (pin) xhr.setRequestHeader('X-Xunting-Pin', pin);
        xhr.upload.onprogress = (e) => {
          if (!e || !e.lengthComputable || !e.total) return;
          this.localUploadCurrentProgress = Math.max(0, Math.min(100, Math.round((e.loaded / e.total) * 100)));
        };
        xhr.onload = () => {
          let data = null;
          try { data = JSON.parse(xhr.responseText || '{}'); } catch (_) {}
          if (xhr.status >= 200 && xhr.status < 300 && data && data.ok) {
            this.markLocalAuthSuccess();
            finish({ status: data.status || 'uploaded', data });
          } else {
            const err = (data && data.error) ? data.error : ('HTTP ' + xhr.status);
            if (xhr.status === 401 || err === 'PIN_INVALID' || err === 'HTTP_401') {
              this.markLocalAuthFailed('PIN_INVALID');
            }
            finish({
              status: 'failed',
              error: err === 'PIN_INVALID' ? 'PIN 码不匹配，请在配对页核对 PIN' : err
            });
          }
        };
        xhr.onerror = () => finish({ status: 'failed', error: '网络错误或连接中断' });
        xhr.onabort = () => finish({ status: 'aborted' });
        xhr.onloadend = () => {
          if (this._localUploadXhr === xhr) this._localUploadXhr = null;
        };
        try {
          try { Object.defineProperty(xhr, '__v_skip', { value: true, enumerable: false, configurable: false }); } catch (_) {}
          this._localUploadXhr = xhr;
          xhr.send(item.file);
        } catch (e) {
          finish({ status: 'failed', error: '上传失败：' + ((e && e.message) || '未知错误') });
        }
      });
    },

    async startLocalUploadQueue() {
      if (!this.localWriteAvailable()) {
        this.toast(this.localWriteUnavailableTip);
        return;
      }
      if (this.localUploadRunning) return;
      const queue = (this.localUploadSelected || []).slice();
      if (!queue.length) {
        this.toast('请先选择音频文件或文件夹');
        return;
      }
      this.localUploadRunning = true;
      this.localUploadCancelled = false;
      this.localUploadFinished = false;
      this.localUploadProcessedCount = 0;
      this.localUploadSuccessCount = 0;
      this.localUploadSkippedCount = 0;
      this.localUploadFailedCount = 0;
      this.localUploadErrors = [];
      this.localUploadCompletedBytes = 0;
      this.localUploadCurrentName = '';
      this.localUploadCurrentProgress = 0;
      this.localUploadCurrentSize = 0;
      this.localUploadTotalCount = queue.length;
      this.localUploadTotalBytes = queue.reduce(
        (sum, item) => sum + Number((item.file && item.file.size) || 0),
        0
      );
      try {
        for (let i = 0; i < queue.length; i++) {
          if (this.localUploadCancelled) break;
          const item = queue[i];
          this.localUploadCurrentName = item.file.name || item.relativePath || '';
          this.localUploadCurrentSize = Number(item.file.size || 0);
          this.localUploadCurrentProgress = 0;
          const result = await this.uploadSingleLocalFile(item);
          if (this.localUploadCancelled || result.status === 'aborted') {
            this.localUploadCancelled = true;
            break;
          }
          this.localUploadProcessedCount += 1;
          this.localUploadCompletedBytes += this.localUploadCurrentSize;
          this.localUploadCurrentProgress = 100;
          if (result.status === 'skipped') {
            this.localUploadSkippedCount += 1;
          } else if (result.status === 'failed') {
            this.localUploadFailedCount += 1;
            this.localUploadErrors.push(
              (item.relativePath || item.file.name || '文件') + '：' + (result.error || '上传失败')
            );
          } else {
            this.localUploadSuccessCount += 1;
          }
        }
      } finally {
        this.localUploadRunning = false;
        this.localUploadFinished = true;
        this._localUploadXhr = null;
        this.invalidateDirCache('local');
        await this.loadLocalDir(this.currentParentId, undefined, { force: true });
        if (this.localUploadCancelled) {
          this.toast('已取消上传，已上传成功的文件已保留');
        } else if (this.localUploadFailedCount > 0) {
          this.toast(`上传完成：成功 ${this.localUploadSuccessCount}，跳过 ${this.localUploadSkippedCount}，失败 ${this.localUploadFailedCount}`);
        } else if (this.localUploadSuccessCount > 0 || this.localUploadSkippedCount > 0) {
          this.toast(`上传完成：成功 ${this.localUploadSuccessCount}，跳过 ${this.localUploadSkippedCount}`);
        }
      }
    },

    cancelLocalUpload() {
      if (!this.localUploadRunning) return;
      this.localUploadCancelled = true;
      const xhr = this._localUploadXhr;
      this._localUploadXhr = null;
      if (xhr) {
        try { xhr.abort(); } catch (_) {}
      }
    },

    parentCloudPath(path) {
      const segments = String(path || '/').replace(/^\/+|\/+$/g, '').split('/').filter(Boolean);
      if (segments.length <= 1) return '/';
      return '/' + segments.slice(0, -1).join('/');
    },

    cloudParentLabel(path) {
      const parent = this.parentCloudPath(path != null ? path : this.cloudPath);
      if (parent === '/') return '全部网盘';
      const segments = parent.split('/').filter(Boolean);
      return segments.length ? segments[segments.length - 1] : '全部网盘';
    },

    async goCloudUp() {
      const current = String(this.cloudPath || '/').trim() || '/';
      if (current === '/') return;
      await this.loadCloudDir(this.parentCloudPath(current));
    },

    async openCloudFolder(path) {
      const target = String(path || '').trim() || '/';
      if (target === '/') {
        await this.loadCloudDir('/');
        return;
      }
      await this.loadCloudDir(target);
      this._recordLibraryHistoryEntry('cloud');
    },

    _recordLibraryHistoryEntry(source) {
      if (typeof window === 'undefined' || !window.history || typeof window.history.pushState !== 'function') return;
      try {
        // 不传 URL 参数：原样保留 pathname/search/hash（含 #cfg 配对参数）
        window.history.pushState({
          __xuntingLibraryBack: true,
          source: source === 'cloud' ? 'cloud' : 'local'
        }, '');
      } catch (_) {}
    },

    _handleLibraryPopState() {
      if (this.tab !== 'library') return Promise.resolve();
      if (this.switchingHandshake || this.modeSwitchingMask) return Promise.resolve();
      return this._goLibraryUpFromHistory();
    },

    _goLibraryUpFromHistory() {
      if (this.libSource === 'cloud') {
        if (String(this.cloudPath || '/').trim() !== '/') return this.goCloudUp();
        return Promise.resolve();
      }
      if (Array.isArray(this.localBreadcrumbs) && this.localBreadcrumbs.length > 0) return this.goLocalUp();
      return Promise.resolve();
    },

    async refreshLocalLibrary(showToast = true) {
      if (this.pending.localScan) return;
      this.pending.localScan = true;
      try {
        this.invalidateDirCache('local');
        const res = await this.cmd('SCAN_LOCAL_DIR', {}, true);
        if (showToast && res) {
          this.toast(`本地目录已刷新：${res.foldersFound || 0} 个目录，${res.tracksFound || 0} 首音频`);
        }
        await this.loadLocalDir(this.currentParentId, undefined, { force: true });
      } finally {
        this.pending.localScan = false;
      }
    },

    async switchLibrarySource(source) {
      this.libOpenKey = '';
      const next = source === 'cloud' ? 'cloud' : 'local';
      this.libSource = next;
      if (next === 'local') {
        await this.loadLocalDir(this.currentParentId);
        if (!this.dirFolders.length && !this.dirTracks.length && !this.localAutoScanned) {
          this.localAutoScanned = true;
          await this.refreshLocalLibrary(false);
        }
      } else {
        await this.loadCloudDir(this.cloudPath || '/');
        await this.refreshDownloads();
      }
    },

    /**
     * 安全删除弹窗的正文摘要：风险提示单独渲染在高亮块中，不放进普通行。
     */
    buildLocalDeleteSummary(preview, isFolder) {
      const lines = [];
      if (isFolder) {
        lines.push(`将处理该目录及 ${Math.max(0, (preview.folderCount || 1) - 1)} 个子目录。`);
        lines.push(`将删除 ${preview.fileCount || 0} 个本地文件，释放 ${this.formatBytes(preview.freedBytes || 0)}。`);
      } else {
        lines.push(`将删除 ${preview.fileCount || 0} 个本地文件，释放 ${this.formatBytes(preview.freedBytes || 0)}。`);
      }
      if (preview.fileCount === 0 && (preview.cloudOnlyTrackCount || 0) > 0) {
        lines.push(`该目录只有 ${preview.cloudOnlyTrackCount} 首网盘曲目，本地没有已下载的文件，无需删除。`);
      }
      if ((preview.cachedTrackCount || 0) > 0) {
        lines.push(`其中 ${preview.cachedTrackCount} 首为网盘缓存：仅清除本地缓存，保留曲目记录、播放进度与账本。`);
      }
      if ((preview.pureLocalTrackCount || 0) > 0) {
        lines.push(`其中 ${preview.pureLocalTrackCount} 首为纯本地曲目：将同时删除曲目记录。`);
      }
      return lines;
    },

    /**
     * 删除结果提示：什么都没删时明确说明本地没有可删的内容，避免看起来像失败
     */
    localDeleteToast(res) {
      const nothingDone = !res.deletedFiles && !res.removedTrackRecords &&
        !res.clearedCacheRecords && !res.removedFolderRecords;
      const err = (res.errors && res.errors.length) ? `；${res.errors.length} 项失败` : '';
      if (nothingDone) return `没有可删除的本地文件：这里只有网盘条目，本地未下载${err}`;
      return `已删除 ${res.deletedFiles} 个文件，释放 ${this.formatBytes(res.freedBytes)}${err}`;
    },

    async previewDeleteLocalPath(rawPath, name, isFolder) {
      if (!rawPath) {
        this.toast('本地路径无效，无法删除');
        return;
      }
      const preview = await this.cmd('PREVIEW_DELETE_LOCAL_PATH', { path: rawPath }, true);
      if (!preview) return;
      this.localDeleteOpen = true;
      this.localDeleteIsFolder = !!isFolder;
      this.localDeletePath = rawPath;
      this.localDeleteTarget = { path: rawPath };
      this.localDeleteTargetName = name || (rawPath.split('/').pop() || '本地文件');
      this.localDeleteLines = this.buildLocalDeleteSummary(preview, !!isFolder);
      this.localDeleteAffected = preview.affectedScheduleNames || [];
      this.localDeleteAffectedCount = Number(preview.affectedScheduleStepCount) || 0;
    },

    async deleteLocalTrack(t) {
      await this.previewDeleteLocalPath(t && t.localPath, (t && (t.title || t.fileName)) || '本地音频', false);
    },

    async deleteLocalFolder(f) {
      await this.previewDeleteLocalPath(f && f.relativePath, (f && f.name) || '本地文件夹', true);
    },

    cancelLocalDelete() {
      this.localDeleteOpen = false;
      this.localDeleteTarget = null;
      this.localDeletePath = '';
      this.localDeleteTargetName = '';
      this.localDeleteLines = [];
      this.localDeleteAffected = [];
      this.localDeleteAffectedCount = 0;
    },

    async confirmLocalDelete() {
      if (!this.localDeletePath || this.pending.deleteLocal) return;
      this.pending.deleteLocal = true;
      try {
        const res = await this.cmd('DELETE_LOCAL_PATH', { path: this.localDeletePath });
        if (res) {
          this.toast(this.localDeleteToast(res));
          this.cancelLocalDelete();
          this.invalidateDirCache('local');
          await this.loadLocalDir(this.currentParentId, undefined, { force: true });
          // 删除本地缓存后同步刷新网盘“已缓存”状态与已联动清理的缓存任务列表
          if (this.cloudLoadedOnce || this.libSource === 'cloud') {
            this.invalidateDirCache('cloud');
            await this.loadCloudDir(this.cloudPath || '/', true, false, { force: true });
          }
          await this.refreshDownloads();
        }
      } finally {
        this.pending.deleteLocal = false;
      }
    },

    async refreshCloudDir() {
      await this.loadCloudDir(this.cloudPath || '/', false, true);
    },

    async loadCloudDir(path, silent, forceRefresh = false, opts) {
      this.libOpenKey = '';
      const options = opts || {};
      const CLOUD_DIR_TTL_MS = 120 * 1000;
      const targetPath = path || this.cloudPath || '/';
      this.cloudPath = targetPath;
      const cached = this._cloudDirCache && this._cloudDirCache[targetPath];
      const hasCached = !!cached;
      const hasVisible = hasCached || this.cloudEntries.length > 0;
      if (hasCached && !forceRefresh) {
        this.cloudSource = cached.source || null;
        this.cloudEntries = cached.entries || [];
        this.cloudLoadedOnce = true;
        this.cloudError = '';
        const cachedTs = Number(cached.ts || cached.fetchedAtMs || 0);
        if (!options.force && cachedTs > 0 && (Date.now() - cachedTs < CLOUD_DIR_TTL_MS)) {
          if (!silent) this.refreshDownloads();
          return;
        }
        // 缓存过期：保留列表可见，仅触发右上角刷新图标原地旋转
        this.cloudSyncing = true;
      } else if (hasCached && forceRefresh) {
        // 手动刷新且已有列表时，保留列表可见并触发右上角刷新图标原地旋转
        this.cloudSyncing = true;
      } else if (!hasVisible) {
        this.cloudLoading = true;
      } else {
        this.cloudSyncing = true;
      }
      this.cloudError = '';
      try {
        const data = await this.cmd('LIST_CLOUD_DIR', {
          remotePath: targetPath,
          forceRefresh: !!forceRefresh,
        }, true);
        if (data) {
          const entryPath = data.currentPath || targetPath;
          const entries = data.entries || [];
          const now = Date.now();
          if (!this._cloudDirCache) this._cloudDirCache = {};
          this._cloudDirCache[entryPath] = {
            source: data.source || null,
            entries,
            ts: now,
            fetchedAtMs: now
          };
          if (entryPath !== targetPath) {
            this._cloudDirCache[targetPath] = this._cloudDirCache[entryPath];
          }
          if (this.cloudPath === targetPath || this.cloudPath === entryPath) {
            this.cloudSource = data.source || null;
            this.cloudPath = entryPath;
            this.cloudEntries = entries;
          }
          this.cloudLoadedOnce = true;
        } else if (!hasCached || forceRefresh) {
          this.cloudError = '无法连接网盘服务，请先在设备「系统设置」页确认网盘服务为运行中';
          if (!hasCached) this.cloudEntries = [];
        }
      } finally {
        this.cloudLoading = false;
        this.cloudSyncing = false;
      }
      if (!silent) this.refreshDownloads();
    },

    cloudBreadcrumbs() {
      const path = String(this.cloudPath || '/').trim();
      if (!path || path === '/') return [];
      const segs = path.replace(/^\/+|\/+$/g, '').split('/').filter(Boolean);
      let acc = '';
      return segs.map((seg) => {
        acc += '/' + seg;
        return { name: seg, path: acc };
      });
    },

    cloudEntryDownloading(entry) {
      if (!entry) return false;
      const active = (this.downloadTasks || []).filter((t) => t.status === 'DOWNLOADING' || t.status === 'QUEUED');
      return active.some((t) => t.remotePath === entry.remotePath ||
        (entry.isDirectory && String(t.remotePath || '').startsWith(String(entry.remotePath).replace(/\/+$/, '') + '/')));
    },

    cloudEntryScanning(entry) {
      return !!entry && !!this.cacheScanPath && this.cacheScanPath === entry.remotePath;
    },

    cancelCloudCacheScan() {
      this.cacheScanToken = (this.cacheScanToken || 0) + 1;
      this.cacheScanPath = '';
      this.toast('已取消目录扫描');
    },

    cancelCacheCloudConfirm() {
      this.cacheConfirm = { open: false, entry: null, preview: null };
    },

    isLargeOrVideoCloud(entry) {
      if (!entry || entry.isDirectory || entry.isCached) return false;
      if (Number(entry.fileSize || 0) >= 50 * 1024 * 1024) return true;
      const ext = String(entry.format || (entry.name || '').split('.').pop() || '').toLowerCase();
      return ['mp4', 'mkv', 'mov', 'webm', 'm4v', 'avi', 'ts', 'flv'].includes(ext);
    },

    handleCloudPlay(entry) {
      if (!entry) return;
      if (this.isLargeOrVideoCloud(entry)) {
        this.cloudLargeConfirm = { open: true, entry };
        return;
      }
      this.playCloudEntry(entry);
    },

    cancelLargeCloudConfirm() {
      this.cloudLargeConfirm = { open: false, entry: null };
    },

    confirmLargeCloudCache() {
      const entry = this.cloudLargeConfirm && this.cloudLargeConfirm.entry;
      this.cancelLargeCloudConfirm();
      if (entry) this.cacheCloudEntry(entry);
    },

    confirmLargeCloudStream() {
      const entry = this.cloudLargeConfirm && this.cloudLargeConfirm.entry;
      this.cancelLargeCloudConfirm();
      if (entry) this.playCloudEntry(entry);
    },

    async playCloudEntry(entry) {
      if (!entry) return;
      if (this._blockWriteWithToast()) return;
      if (entry.isDirectory) {
        const res = await this.cmd('PLAY_CLOUD_DIR', {
          sourceId: this.cloudSource ? this.cloudSource.id : null,
          remotePath: entry.remotePath,
          name: entry.name
        });
        if (res) this.toast('已发送网盘目录播放指令');
        return;
      }
      this.toast(`正在试播网盘音频：${entry.name}`);
      await this.cmd('PLAY_CLOUD_TRACK', {
        sourceId: this.cloudSource ? this.cloudSource.id : null,
        remotePath: entry.remotePath,
        name: entry.name,
        fileSize: entry.fileSize || 0
      });
    },

    async cacheCloudEntry(entry) {
      if (!entry) return;
      if (this._blockWriteWithToast()) return;
      if (!entry.isDirectory) {
        if (this.pending.cacheCloudFile) return;
        this.pending.cacheCloudFile = true;
        this.toast(`正在加入缓存队列：${entry.name}`);
        try {
          const res = await this.cmd('ENQUEUE_DOWNLOAD', {
            sourceId: this.cloudSource ? this.cloudSource.id : null,
            recursive: false,
            syncOnly: false,
            entries: [entry]
          });
          if (res) {
            const added = Number(res.enqueuedCount) || 0;
            this.toast(added > 0 ? `已加入缓存队列：${entry.name}` : '该曲目已缓存或已在缓存队列');
            this.invalidateDirCache('all');
            await this.refreshDownloads();
            await this.loadCloudDir(this.cloudPath || '/', true, false, { force: true });
          }
        } finally {
          this.pending.cacheCloudFile = false;
        }
        return;
      }
      if (this.cloudEntryScanning(entry)) {
        this.cancelCloudCacheScan();
        return;
      }
      const token = (this.cacheScanToken || 0) + 1;
      this.cacheScanToken = token;
      this.cacheScanPath = entry.remotePath;
      try {
        const preview = await this.cmd('PREVIEW_CACHE_CLOUD_DIR', {
          sourceId: this.cloudSource ? this.cloudSource.id : null,
          remotePath: entry.remotePath
        });
        if (token !== this.cacheScanToken) return;
        if (!preview) return;
        if (Number(preview.scannedMediaFiles) === 0) {
          this.toast('该目录及子目录下暂无可缓存音视频');
          return;
        }
        if (Number(preview.pendingCount) === 0) {
          this.toast('该目录已全部缓存');
          this.invalidateDirCache('cloud');
          await this.loadCloudDir(this.cloudPath || '/', true, false, { force: true });
          return;
        }
        if (!preview.needsConfirm) {
          await this.enqueueCacheCloudDir(entry);
          return;
        }
        this.cacheConfirm = { open: true, entry, preview };
      } finally {
        if (token === this.cacheScanToken) this.cacheScanPath = '';
      }
    },

    async enqueueCacheCloudDir(entry) {
      if (!entry || this.pending.cacheCloudDir) return;
      this.pending.cacheCloudDir = true;
      try {
        const res = await this.cmd('CACHE_CLOUD_DIR', {
          sourceId: this.cloudSource ? this.cloudSource.id : null,
          remotePath: entry.remotePath,
          recursive: true,
          maxDepth: 3,
          maxFiles: 200
        });
        if (!res) return;
        if (res.message) {
          this.toast(res.message);
        } else {
          this.toast(`已加入 ${Number(res.enqueuedCount) || 0} 个文件到缓存队列`);
        }
        this.invalidateDirCache('all');
        await this.refreshDownloads();
        await this.loadCloudDir(this.cloudPath || '/', true, false, { force: true });
      } finally {
        this.pending.cacheCloudDir = false;
      }
    },

    async confirmCacheCloudDir() {
      const confirm = this.cacheConfirm;
      if (!confirm || !confirm.open || !confirm.entry || this.pending.cacheCloudDir) return;
      const entry = confirm.entry;
      this.cacheConfirm = { open: false, entry: null, preview: null };
      await this.enqueueCacheCloudDir(entry);
    },

    async createLibraryPlan(payload) {
      const res = await this.cmd('CREATE_PLAN', payload);
      if (res && res.planId) {
        this.toast(`已创建计划「${payload.name || ''}」，请到「播放计划」添加时段`);
      }
    },

    async playLocalFolder(f) {
      if (!f) return;
      await this.runCmd('playLocalFolder_' + f.id, 'PLAY_FOLDER', { folderId: f.id, source: 'LOCAL' }, { success: '已发送本地播放指令' });
    },

    async playLocalTrack(t) {
      if (!t) return;
      await this.runCmd('playLocalTrack_' + t.id, 'PLAY_TRACK', { trackId: t.id, source: 'LOCAL' }, { success: '已发送本地播放指令' });
    },

    async addLocalFolderToPlan(f) {
      if (!f) return;
      await this.createLibraryPlan({
        sourceUri: f.relativePath || '',
        source: 'LOCAL',
        name: f.name || '本地计划'
      });
    },

    async addLocalTrackToPlan(t) {
      const parent = this.currentParentFolder;
      if (!parent) {
        this.toast('请先进入音频所在目录');
        return;
      }
      await this.createLibraryPlan({
        sourceUri: parent.relativePath || '',
        source: 'LOCAL',
        name: parent.name || '本地计划'
      });
    },

    async addCloudEntryToPlan(entry) {
      if (!entry) return;
      const dirPath = entry.isDirectory
        ? entry.remotePath
        : (entry.remotePath.substring(0, entry.remotePath.lastIndexOf('/')) || '/');
      const name = entry.isDirectory
        ? entry.name
        : (dirPath.split('/').filter(Boolean).pop() || '网盘计划');
      const synced = await this.cmd('ENQUEUE_DOWNLOAD', {
        sourceId: this.cloudSource ? this.cloudSource.id : null,
        remoteDirPath: dirPath,
        recursive: false,
        syncOnly: true,
        entries: []
      });
      if (!synced || !synced.syncedCount) {
        this.toast('该目录下暂无直属音视频，请进入子目录操作');
        return;
      }
      await this.createLibraryPlan({
        sourceUri: dirPath.replace(/^\/+/, ''),
        source: 'NETDISK',
        name: name
      });
    },

    async cacheCurrentCloudDir(syncOnly) {
      this.toast(syncOnly ? '正在同步当前网盘目录入库...' : '正在将当前目录全部加入离线下载队列...');
      const res = await this.cmd('ENQUEUE_DOWNLOAD', {
        sourceId: this.cloudSource ? this.cloudSource.id : null,
        remoteDirPath: this.cloudPath,
        recursive: false,
        syncOnly: !!syncOnly,
        entries: []
      });
      if (res) {
        if (syncOnly) {
          this.toast(`已同步 ${res.syncedCount} 首曲目入库，可直接排入课表`);
        } else {
          this.toast(`已同步 ${res.syncedCount} 首，新增 ${res.enqueuedCount} 条下载任务`);
        }
      }
    },

    // ==================== 资源库下载任务（单实例队列管理） ====================

    async refreshDownloads() {
      try {
        this._lastDownloadsFetchAtMs = Date.now();
        let summary = await this.cmd('LIST_DOWNLOAD_TASKS', {}, true);
        if (!summary || !Array.isArray(summary.tasks)) {
          const tasks = await this.cmd('LIST_DOWNLOADS', {}, true);
          const list = Array.isArray(tasks) ? tasks : [];
          summary = {
            tasks: list,
            activeCount: list.filter((t) => t.status === 'DOWNLOADING').length,
            queuedCount: list.filter((t) => t.status === 'QUEUED' || t.status === 'PENDING').length,
            failedCount: list.filter((t) => t.status === 'FAILED').length,
            completedCount: list.filter((t) => t.status === 'COMPLETED' || t.status === 'DONE').length,
            cancelledCount: list.filter((t) => t.status === 'CANCELLED').length
          };
        }
        this.downloadTaskSummary = {
          tasks: summary.tasks || [],
          activeCount: Number(summary.activeCount) || 0,
          queuedCount: Number(summary.queuedCount) || 0,
          failedCount: Number(summary.failedCount) || 0,
          completedCount: Number(summary.completedCount) || 0,
          cancelledCount: Number(summary.cancelledCount) || 0
        };
        this.downloadTasks = this.downloadTaskSummary.tasks;
        if (this.downloadActiveCount() <= 0) this.cancelAllConfirmOpen = false;
        const terminalSig = this.downloadTasks
          .filter((t) => t.status === 'COMPLETED' || t.status === 'DONE' || t.status === 'FAILED' || t.status === 'CANCELLED')
          .map((t) => `${t.taskId}:${t.status}:${t.downloadedBytes}`)
          .join(',');
        if (this._taskTerminalSig !== undefined && this._taskTerminalSig !== terminalSig && this.cloudLoadedOnce) {
          this.invalidateDirCache('all');
          this.loadCloudDir(this.cloudPath || '/', true, false, { force: true });
        }
        this._taskTerminalSig = terminalSig;
      } catch (_) {
      } finally {
        this.syncDownloadPolling();
      }
    },

    hasActiveDownloadTasks() {
      return this.downloadActiveCount() > 0;
    },

    downloadActiveCount() {
      const tasks = this.downloadTasks || [];
      const active = tasks.filter((t) =>
        t.status === 'DOWNLOADING' || t.status === 'QUEUED' || t.status === 'PENDING').length;
      if (active > 0) return active;
      const s = this.downloadTaskSummary || {};
      return (Number(s.activeCount) || 0) + (Number(s.queuedCount) || 0);
    },

    downloadFinishedCount() {
      const tasks = this.downloadTasks || [];
      const finished = tasks.filter((t) =>
        t.status === 'COMPLETED' || t.status === 'DONE' ||
        t.status === 'FAILED' || t.status === 'CANCELLED').length;
      if (finished > 0) return finished;
      const s = this.downloadTaskSummary || {};
      return (Number(s.completedCount) || 0) +
        (Number(s.failedCount) || 0) +
        (Number(s.cancelledCount) || 0);
    },

    async cancelAllDownloads() {
      if (this.pending.cancelAllDownloads) return;
      this.pending.cancelAllDownloads = true;
      this.cancelAllConfirmOpen = false;
      try {
        const res = await this.cmd('CANCEL_ALL_DOWNLOAD_TASKS', {});
        if (res) {
          const count = Number(res.cancelledCount) || Number(res.terminatedCount) || 0;
          this.toast(count > 0
            ? `已终止并移除 ${count} 个缓存任务，未完成临时文件已清理`
            : '当前没有进行中或排队中的缓存任务');
        }
        await this.refreshDownloads();
      } finally {
        this.pending.cancelAllDownloads = false;
      }
    },

    syncDownloadPolling() {
      const shouldPoll = !!this.cacheTaskPanelOpen || this.hasActiveDownloadTasks();
      if (shouldPoll) {
        if (!this._downloadPollTimer) {
          this._downloadPollTimer = setInterval(() => { this.refreshDownloads(); }, 1200);
        }
      } else if (this._downloadPollTimer) {
        clearInterval(this._downloadPollTimer);
        this._downloadPollTimer = null;
      }
    },

    openCacheTaskPanel() {
      this.cacheTaskPanelOpen = true;
      this.cancelAllConfirmOpen = false;
      this.refreshDownloads();
    },

    closeCacheTaskPanel() {
      this.cacheTaskPanelOpen = false;
      this.cancelAllConfirmOpen = false;
      this.syncDownloadPolling();
    },

    downloadBadgeCount() {
      const s = this.downloadTaskSummary || {};
      const computed = (Number(s.activeCount) || 0) + (Number(s.queuedCount) || 0) + (Number(s.failedCount) || 0);
      if (computed > 0) return computed;
      return (this.downloadTasks || []).filter((t) =>
        t.status === 'DOWNLOADING' || t.status === 'QUEUED' || t.status === 'PENDING' || t.status === 'FAILED').length;
    },

    downloadBadgeHasFailure() {
      return (this.downloadTasks || []).some((t) => t.status === 'FAILED');
    },

    sortedDownloadTasks() {
      const rank = {
        DOWNLOADING: 0,
        QUEUED: 1,
        PENDING: 1,
        FAILED: 2,
        COMPLETED: 3,
        DONE: 3,
        CANCELLED: 3
      };
      return (this.downloadTasks || []).slice().sort((a, b) => {
        const ra = rank[a.status] != null ? rank[a.status] : 9;
        const rb = rank[b.status] != null ? rank[b.status] : 9;
        if (ra !== rb) return ra - rb;
        return Number(b.updatedAt || 0) - Number(a.updatedAt || 0);
      });
    },

    downloadStatusLabel(status) {
      switch (status) {
        case 'DOWNLOADING': return '下载中';
        case 'QUEUED':
        case 'PENDING': return '排队中';
        case 'FAILED': return '失败';
        case 'COMPLETED':
        case 'DONE': return '已完成';
        case 'CANCELLED': return '已取消';
        default: return status || '';
      }
    },

    downloadTaskTitle(task) {
      return (task && (task.title || String(task.remotePath || '').split('/').pop())) || '音频';
    },

    downloadTaskProgressPercent(task) {
      if (!task) return 0;
      if (task.status === 'COMPLETED' || task.status === 'DONE') return 100;
      const total = Number(task.totalBytes || task.expectedSize || 0);
      const done = Number(task.downloadedBytes || 0);
      if (total <= 0) return 0;
      return Math.max(0, Math.min(100, Math.round((done * 100) / total)));
    },

    downloadTaskBytesText(task) {
      if (!task) return '';
      const total = Number(task.totalBytes || task.expectedSize || 0);
      const done = Number(task.downloadedBytes || 0);
      const filePart = `${Number(task.completedFiles) || 0}/${Math.max(1, Number(task.totalFiles) || 1)}`;
      const sizePart = `${this.formatBytes(done)} / ${total > 0 ? this.formatBytes(total) : '--'}`;
      const speed = Number(task.speedBytesPerSec || 0);
      const speedPart = speed > 0 ? ` · ${this.formatBytes(speed)}/s` : '';
      return `文件 ${filePart} · ${sizePart}${speedPart}`;
    },

    async cancelDownloadTask(taskId) {
      const res = await this.cmd('CANCEL_DOWNLOAD_TASK', { taskId });
      if (res) {
        this.toast(res.cancelled
          ? '已取消并从列表移除缓存任务'
          : '任务已结束或不存在，任务列表已刷新');
      }
      await this.refreshDownloads();
    },

    async retryDownloadTask(taskId) {
      const res = await this.cmd('RETRY_DOWNLOAD_TASK', { taskId });
      if (res) this.toast('已重新排队缓存任务');
      await this.refreshDownloads();
    },

    async deleteDownloadTask(taskId) {
      const res = await this.cmd('DELETE_DOWNLOAD_TASK', { taskId });
      if (res) {
        this.toast(res.deleted
          ? '已移除任务记录，不会删除已缓存的本地文件'
          : '任务记录已不存在，任务列表已刷新');
      }
      await this.refreshDownloads();
    },

    async clearFinishedDownloads() {
      const res = await this.cmd('CLEAR_FINISHED_DOWNLOADS', {});
      if (res) {
        const count = Number(res.clearedCount) || 0;
        this.toast(count > 0
          ? `已清空 ${count} 条历史记录，不会删除已缓存的本地文件`
          : '当前没有可清空的历史记录');
      }
      await this.refreshDownloads();
    },

    // ==================== 多孩角色管理（UPSERT_ROLE / DELETE_ROLE） ====================

    defaultRoleTargetMinutes() {
      const settings = (this.status && this.status.settings) || {};
      const fromSettings = Number(
        settings.globalDailyTargetMinutes != null
          ? settings.globalDailyTargetMinutes
          : (settings.dailyTargetMinutes != null ? settings.dailyTargetMinutes : this.globalDailyTargetMinutes)
      );
      if (Number.isFinite(fromSettings) && fromSettings >= 5 && fromSettings <= 600) return Math.round(fromSettings);
      const fromGlobal = Number(this.globalDailyTargetMinutes);
      if (Number.isFinite(fromGlobal) && fromGlobal >= 5 && fromGlobal <= 600) return Math.round(fromGlobal);
      const fromStats = Number(this.statsDailyGoalMin);
      if (Number.isFinite(fromStats) && fromStats >= 5 && fromStats <= 600) return Math.round(fromStats);
      return 60;
    },

    resetRoleForm() {
      this.roleForm = {
        id: '',
        name: '',
        colorHex: this.rolePresetColors[0] || '#B45F3E',
        dailyTargetMinutes: this.defaultRoleTargetMinutes()
      };
    },

    openRoleManage() {
      this.roleManageOpen = true;
      this.roleFormOpen = false;
      this.roleFormError = '';
      this.roleDeleteConfirmId = '';
      this.resetRoleForm();
    },

    closeRoleManage() {
      this.roleManageOpen = false;
      this.roleFormOpen = false;
      this.roleFormError = '';
      this.roleDeleteConfirmId = '';
    },

    openRoleCreate() {
      const roles = this.childRoles();
      const color = this.rolePresetColors[roles.length % this.rolePresetColors.length] || '#B45F3E';
      this.roleForm = {
        id: '',
        name: '',
        colorHex: color,
        dailyTargetMinutes: this.defaultRoleTargetMinutes()
      };
      this.roleFormError = '';
      this.roleDeleteConfirmId = '';
      this.roleFormOpen = true;
    },

    openRoleEditor(role) {
      if (!role) return;
      this.roleForm = {
        id: String(role.id || ''),
        name: String(role.name || ''),
        colorHex: role.colorHex || this.rolePresetColors[0] || '#B45F3E',
        dailyTargetMinutes: Number(role.dailyTargetMinutes) || this.defaultRoleTargetMinutes()
      };
      this.roleFormError = '';
      this.roleDeleteConfirmId = '';
      this.roleFormOpen = true;
    },

    closeRoleForm() {
      this.roleFormOpen = false;
      this.roleFormError = '';
    },

    applyRolesList(roles) {
      if (!Array.isArray(roles)) return;
      this.status.roles = roles;
      this.ensureStatsRoleFilterValid();
    },

    applyRolesMutationResponse(res) {
      if (!res) return;
      if (Number.isFinite(Number(res.globalDailyTargetMinutes))) {
        this.setGlobalDailyTarget(res.globalDailyTargetMinutes);
      }
      if (Array.isArray(res.roles)) {
        this.applyRolesList(res.roles);
        return;
      }
      if (res.role && res.role.id) {
        const next = this.childRoles().slice();
        const idx = next.findIndex((r) => r && String(r.id) === String(res.role.id));
        if (idx >= 0) next[idx] = res.role;
        else next.push(res.role);
        this.applyRolesList(next);
      }
    },

    async saveRoleForm() {
      if (this.pending.saveRole) return;
      const f = this.roleForm || {};
      const name = String(f.name || '').trim().slice(0, 8);
      if (!name) {
        this.roleFormError = '请输入角色名称（最多 8 个字）';
        this.toast(this.roleFormError);
        return;
      }
      const target = Math.round(Number(f.dailyTargetMinutes));
      if (!Number.isFinite(target) || target < 5 || target > 600) {
        this.roleFormError = '每日目标需在 5～600 分钟之间';
        this.toast(this.roleFormError);
        return;
      }
      this.roleFormError = '';
      this.pending.saveRole = true;
      try {
        const wasEditing = !!f.id;
        const payload = {
          name: name,
          colorHex: f.colorHex || this.rolePresetColors[0] || '#B45F3E',
          dailyTargetMinutes: target
        };
        if (f.id) payload.id = String(f.id);
        const res = await this.cmd('UPSERT_ROLE', payload);
        if (this.lastCmdError || !res) return;
        this.applyRolesMutationResponse(res);
        this.closeRoleForm();
        this.statsByRole = {};
        this.dayLogsCache = {};
        this.toast(wasEditing ? '角色已保存' : '已添加角色');
        await this.refreshStats();
      } finally {
        this.pending.saveRole = false;
      }
    },

    askDeleteRole(role) {
      if (!role) return;
      this.roleDeleteConfirmId = String(role.id || '');
      if (this.roleFormOpen && String(this.roleForm.id || '') === this.roleDeleteConfirmId) {
        this.roleFormOpen = false;
        this.roleFormError = '';
      }
    },

    cancelDeleteRole() {
      this.roleDeleteConfirmId = '';
    },

    roleDeleteName() {
      const role = this.roleById(this.roleDeleteConfirmId);
      return role ? (role.name || '') : '';
    },

    async confirmDeleteRole() {
      if (this.pending.deleteRole) return;
      const id = String(this.roleDeleteConfirmId || '');
      if (!id) return;
      this.pending.deleteRole = true;
      try {
        const res = await this.cmd('DELETE_ROLE', { id: id });
        if (this.lastCmdError || !res) return;
        if (Array.isArray(res.roles)) {
          this.applyRolesList(res.roles);
        } else {
          this.applyRolesList(this.childRoles().filter((r) => r && String(r.id) !== id));
        }
        this.roleDeleteConfirmId = '';
        if (String(this.roleForm.id || '') === id) {
          this.roleFormOpen = false;
          this.roleFormError = '';
        }
        if (this.statsRoleFilter === id || !this.isMultiRoleEnabled()) {
          this.statsRoleFilter = 'ALL';
        }
        this.ensureStatsRoleFilterValid();
        this.statsByRole = {};
        this.dayLogsCache = {};
        this.toast('角色已删除，历史播放记录不受影响');
        await this.refreshStats();
        if (this.statsSelectedDate) await this.loadDayLogs(this.statsSelectedDate);
      } finally {
        this.pending.deleteRole = false;
      }
    },

    _normalizeRoleBundle(raw, fallbackTargetMinutes) {
      const bundle = Object.assign({
        todayMinutes: 0, weekMinutes: 0, totalMinutes: 0,
        todayBySubject: [], weekBySubject: [], topTracks: [],
        daily: [], monthly: [], weekStats: null, monthStats: null, allStats: null, albums: []
      }, raw || {});
      if (!Array.isArray(bundle.daily)) bundle.daily = [];
      if (!Array.isArray(bundle.monthly)) bundle.monthly = [];
      if (!Array.isArray(bundle.albums)) bundle.albums = [];
      if (!Array.isArray(bundle.topTracks)) bundle.topTracks = [];
      if (!Array.isArray(bundle.weekBySubject)) bundle.weekBySubject = [];
      if (!Array.isArray(bundle.todayBySubject)) bundle.todayBySubject = [];
      if (!Array.isArray(bundle.todayAlbums)) bundle.todayAlbums = [];
      if (bundle.todayRecords !== undefined && !Array.isArray(bundle.todayRecords)) {
        bundle.todayRecords = [];
      }
      if (fallbackTargetMinutes != null && bundle.dailyTargetMinutes == null) {
        bundle.dailyTargetMinutes = fallbackTargetMinutes;
      }
      return bundle;
    },

    _applyCachedRoleBundle(filterKey, cached) {
      if (!cached) return false;
      const clean = Object.assign({}, cached);
      delete clean._fetchedAtMs;
      this.stats = this._normalizeRoleBundle(clean);
      this._statsAppliedFilter = filterKey;
      this._statsTodayMinutesCache = this._statsTodayMinutesCache || {};
      this._statsTodayMinutesCache[filterKey] = this.statsTodayMinutesRaw();
      const rawTarget = Number(clean.dailyTargetMinutes);
      if (filterKey !== 'ALL' && Number.isFinite(rawTarget) && rawTarget >= 5 && rawTarget <= 600) {
        this._statsTargetCache = this._statsTargetCache || {};
        this._statsTargetCache[filterKey] = Math.round(rawTarget);
      }
      return true;
    },

    async selectStatsRoleFilter(roleId) {
      const raw = String(roleId == null ? 'ALL' : roleId).trim() || 'ALL';
      const next = raw === 'ALL' ? 'ALL' : raw;
      if (next === this.statsRoleFilter) return;
      const valid = next === 'ALL' ||
        (this.isMultiRoleEnabled() && !!this.roleById(next));
      const target = valid ? next : 'ALL';
      this.statsRoleFilter = target;
      const cached = this.statsByRole && this.statsByRole[target];
      if (cached) {
        // 命中分角色缓存（含后端 byRole 一次下发）：0ms 完整秒切
        this._applyCachedRoleBundle(target, cached);
        const stale = (Date.now() - (cached._fetchedAtMs || 0)) >= 15000;
        if (stale) this.refreshStats();
      } else {
        await this.refreshStats();
      }
      if (this.statsSelectedDate) {
        await this.loadDayLogs(this.statsSelectedDate);
      }
    },

    // ==================== 账本记录角色改标（UPDATE_PLAY_LOG_ROLES） ====================

    openRecordRolePicker(rec) {
      if (!rec || !rec.logId || !this.isMultiRoleEnabled()) return;
      this.roleTagTarget = rec;
      this.roleTagDraft = this.recordValidRoles(rec).map((r) => String(r.id));
      this.roleTagPickerOpen = true;
    },

    closeRecordRolePicker() {
      this.roleTagPickerOpen = false;
      this.roleTagTarget = null;
      this.roleTagDraft = [];
    },

    toggleRoleTagDraft(roleId) {
      const id = String(roleId == null ? '' : roleId).trim();
      if (!id) return;
      const next = this.roleTagDraft.slice();
      const idx = next.indexOf(id);
      if (idx >= 0) next.splice(idx, 1);
      else next.push(id);
      this.roleTagDraft = next;
    },

    isRoleTagDraftSelected(roleId) {
      const id = String(roleId == null ? '' : roleId).trim();
      return this.roleTagDraft.includes(id);
    },

    roleTagTargetTitle() {
      return (this.roleTagTarget && this.roleTagTarget.title) || '';
    },

    async saveRecordRoleTags() {
      if (this.pending.updateLogRoles) return;
      const rec = this.roleTagTarget;
      if (!rec || !rec.logId) return;
      this.pending.updateLogRoles = true;
      try {
        const roleIds = this.normalizeRoleIds(this.roleTagDraft);
        const res = await this.cmd('UPDATE_PLAY_LOG_ROLES', { logId: Number(rec.logId), roleIds: roleIds });
        if (this.lastCmdError || res == null) return;
        const savedIds = res && Array.isArray(res.roleIds) ? this.normalizeRoleIds(res.roleIds) : roleIds;
        rec.roleIds = savedIds;
        if (this.roleTagTarget && String(this.roleTagTarget.logId) === String(rec.logId)) {
          this.roleTagTarget.roleIds = savedIds;
        }
        this.closeRecordRolePicker();
        this.statsByRole = {};
        this.dayLogsCache = {};
        this.toast('角色标签已保存');
        await this.refreshStats();
        if (this.statsSelectedDate) await this.loadDayLogs(this.statsSelectedDate);
      } finally {
        this.pending.updateLogRoles = false;
      }
    },

    // ==================== 账本与备份 ====================

    applyStats(res, filterAtRequest) {
      if (!res) return;
      const appliedFilter = filterAtRequest != null ? String(filterAtRequest) : String(this.statsRoleFilter || 'ALL');
      const now = Date.now();
      this._statsAppliedFilter = appliedFilter;
      const normalized = this._normalizeRoleBundle(res);
      delete normalized.byRole;
      this.stats = normalized;
      if (!this.statsByRole) this.statsByRole = {};
      this.statsByRole[appliedFilter] = Object.assign({}, normalized, { _fetchedAtMs: now });
      // 若后端一次查库附带了 byRole 多孩统计包，一次性写入各角色本地缓存，保证首次切孩子 0ms 秒切
      if (res.byRole && typeof res.byRole === 'object' && !Array.isArray(res.byRole)) {
        const sharedTopTracks = Array.isArray(res.topTracks) ? res.topTracks : [];
        const sharedGlobalTarget = res.globalDailyTargetMinutes != null ? res.globalDailyTargetMinutes : this.globalDailyTargetMinutes;
        const sharedRoles = Array.isArray(res.roles) ? res.roles : this.status.roles;
        const sharedTodayRoleMin = res.todayRoleMinutes && typeof res.todayRoleMinutes === 'object' ? res.todayRoleMinutes : this.status.todayRoleMinutes;
        Object.keys(res.byRole).forEach((rid) => {
          const b = res.byRole[rid];
          if (!b || typeof b !== 'object') return;
          const merged = this._normalizeRoleBundle(Object.assign({}, b, {
            topTracks: Array.isArray(b.topTracks) ? b.topTracks : sharedTopTracks,
            globalDailyTargetMinutes: sharedGlobalTarget,
            roles: sharedRoles,
            todayRoleMinutes: sharedTodayRoleMin,
            todayTotalSeconds: res.todayTotalSeconds,
            todayUnassignedSeconds: res.todayUnassignedSeconds
          }));
          this.statsByRole[String(rid)] = Object.assign({}, merged, { _fetchedAtMs: now });
          this._statsTodayMinutesCache = this._statsTodayMinutesCache || {};
          this._statsTodayMinutesCache[String(rid)] = merged.todayStats && typeof merged.todayStats.minutes === 'number'
            ? merged.todayStats.minutes
            : (Number(merged.todayMinutes) || 0);
          const rTarget = Number(merged.dailyTargetMinutes);
          if (Number.isFinite(rTarget) && rTarget >= 5 && rTarget <= 600) {
            this._statsTargetCache = this._statsTargetCache || {};
            this._statsTargetCache[String(rid)] = Math.round(rTarget);
          }
        });
      }
      // 同步角色列表与今日各角色分钟数（老版 App 未返回时不覆盖状态快照已有值）
      if (Array.isArray(res.roles)) this.status.roles = res.roles;
      if (res.todayRoleMinutes && typeof res.todayRoleMinutes === 'object' && !Array.isArray(res.todayRoleMinutes)) {
        this.status.todayRoleMinutes = res.todayRoleMinutes;
      }
      // 同步今日总计 / 未分配秒数（多孩首页「今日总计」行；老版 App 未返回时不覆盖状态快照已有值）
      if (res.todayTotalSeconds != null && Number.isFinite(Number(res.todayTotalSeconds))) {
        this.status.todayTotalSeconds = Math.max(0, Number(res.todayTotalSeconds));
        this.status.todayUnassignedSeconds = Math.max(0, Number(res.todayUnassignedSeconds) || 0);
      }
      if (!Array.isArray(this.status.roles)) this.status.roles = [];
      if (!this.status.todayRoleMinutes || typeof this.status.todayRoleMinutes !== 'object' || Array.isArray(this.status.todayRoleMinutes)) {
        this.status.todayRoleMinutes = {};
      }
      this.ensureStatsRoleFilterValid();
      const currentFilter = String(this.statsRoleFilter || 'ALL');
      let effectiveAppliedFilter = appliedFilter;
      if (currentFilter !== appliedFilter) {
        const cachedCurrent = this.statsByRole && this.statsByRole[currentFilter];
        if (cachedCurrent) {
          this._applyCachedRoleBundle(currentFilter, cachedCurrent);
          effectiveAppliedFilter = currentFilter;
        }
      }
      // 全局每日目标只取 globalDailyTargetMinutes（筛选 ALL 时也可回退 dailyTargetMinutes）
      const rawGlobal = Number(res.globalDailyTargetMinutes);
      const rawFiltered = Number(res.dailyTargetMinutes);
      if (Number.isFinite(rawGlobal) && rawGlobal >= 5 && rawGlobal <= 600) {
        this.setGlobalDailyTarget(rawGlobal);
      } else if (currentFilter === 'ALL' && Number.isFinite(rawFiltered) && rawFiltered >= 5 && rawFiltered <= 600) {
        this.setGlobalDailyTarget(rawFiltered);
      }
      // 缓存当前筛选口径的今日分钟数与目标，用于切换筛选时即时预显示
      if (currentFilter === effectiveAppliedFilter) {
        this._statsTodayMinutesCache = this._statsTodayMinutesCache || {};
        this._statsTodayMinutesCache[currentFilter] = this.statsTodayMinutesRaw();
        if (currentFilter !== 'ALL' && Number.isFinite(rawFiltered) && rawFiltered >= 5 && rawFiltered <= 600) {
          this._statsTargetCache = this._statsTargetCache || {};
          this._statsTargetCache[currentFilter] = Math.round(rawFiltered);
          const matched = this.roleById(currentFilter);
          if (matched && !(Number(matched.dailyTargetMinutes) >= 5 && Number(matched.dailyTargetMinutes) <= 600)) {
            matched.dailyTargetMinutes = Math.round(rawFiltered);
          }
        }
      } else {
        this.refreshStats();
      }
      this.saveStatusCacheThrottled();
      this.saveStatsCacheThrottled();
      this.markSyncedNow();
      this.finishBoot();
      this._finishModeSwitchingIfRestored();
    },

    async refreshStats() {
      const seq = (this._statsRefreshSeq = (this._statsRefreshSeq || 0) + 1);
      const filter = String(this.statsRoleFilter || 'ALL');
      const res = await this.cmd('GET_STATS', this.statsRoleRequestPayload(), true);
      if (res && seq === this._statsRefreshSeq) this.applyStats(res, filter);
    },

    async refreshStatsWithFeedback() {
      if (this.pending.stats) return;
      this.pending.stats = true;
      try {
        const filter = String(this.statsRoleFilter || 'ALL');
        const res = await this.cmd('GET_STATS', this.statsRoleRequestPayload());
        if (res) {
          this.applyStats(res, filter);
          this.toast('统计已刷新');
        }
      } finally {
        this.pending.stats = false;
      }
    },

    // ==================== 账本可视化（今日 / 近7天 / 本月 / 全部） ====================

    selectStatsPeriod(period) {
      this.statsPeriod = period;
      this.statsSelectedDate = null;
      this.statsSelectedMonth = null;
      this.dayLogsRecords = [];
      this.dayLogsError = '';
      this.dayLogsLoading = false;
    },

    statsPeriodLabel() {
      return { today: '今日', week: '近7天', month: '本月', all: '全部' }[this.statsPeriod] || '今日';
    },

    statsTodayMinutesRaw() {
      if (this.stats.todayStats && typeof this.stats.todayStats.minutes === 'number') {
        return this.stats.todayStats.minutes;
      }
      return Number(this.stats.todayMinutes) || 0;
    },

    statsTodayMinutes() {
      const role = this.activeStatsRole();
      if (role) {
        const roleId = String(role.id);
        if (this._statsAppliedFilter === roleId) return this.statsTodayMinutesRaw();
        // 切换筛选后 GET_STATS 返回前先用 todayRoleMinutes 即时预显示，避免跳变
        return this.todayRoleMinutesOf(role);
      }
      if (this._statsAppliedFilter === 'ALL') return this.statsTodayMinutesRaw();
      const cached = this._statsTodayMinutesCache && this._statsTodayMinutesCache.ALL;
      if (typeof cached === 'number') return cached;
      return this.statsTodayMinutesRaw();
    },

    statsTodayReached() {
      const target = this.activeStatsDailyTarget();
      return target > 0 && this.statsTodayMinutes() >= target;
    },

    statsTodayProgressPercent() {
      const target = Number(this.activeStatsDailyTarget()) || 0;
      if (target <= 0) return 0;
      return Math.min(100, Math.round((this.statsTodayMinutes() * 100) / target));
    },

    statsTodayRemaining() {
      return Math.max(0, this.activeStatsDailyTarget() - this.statsTodayMinutes());
    },

    statsTodayAlbums() {
      return Array.isArray(this.stats.todayAlbums) ? this.stats.todayAlbums : [];
    },

    statsTodayRecords() {
      return Array.isArray(this.stats.todayRecords) ? this.stats.todayRecords : [];
    },

    statsTodayRecordCount() {
      return this.statsTodayRecords().length;
    },

    statsTodayVisibleRecords() {
      const list = this.statsTodayRecords();
      return this.statsTodayExpanded ? list : list.slice(0, 12);
    },

    /**
     * 基于 stats.daily 与本地 statsDailyGoalMin 实时计算连续达标天数与历史最长连续天数。
     * 修改每日目标后立即重算；若今日尚未达标，从昨日起倒推当前连续天数。
     */
    statsStreakInfo() {
      const goal = Math.max(1, Number(this.activeStatsDailyTarget()) || 60);
      const daily = Array.isArray(this.stats.daily) ? this.stats.daily : [];
      if (!daily.length) {
        const hit = this.statsTodayMinutes() >= goal ? 1 : 0;
        return { current: hit, longest: hit };
      }
      const todayKey = this.statsDateKey(new Date());
      const byDate = new Map();
      daily.forEach((d) => {
        byDate.set(d.date, Number(d.minutes) || 0);
      });
      // 用最新 todayMinutes 同步兜底今日值
      byDate.set(todayKey, Math.max(byDate.get(todayKey) || 0, this.statsTodayMinutes()));

      const sortedDates = Array.from(byDate.keys()).sort();
      let longest = 0;
      let run = 0;
      let prevTime = null;
      for (const dk of sortedDates) {
        const mins = byDate.get(dk) || 0;
        const dt = this.statsParseDate(dk).getTime();
        const isConsecutive = prevTime !== null && Math.round((dt - prevTime) / 86400000) === 1;
        if (mins >= goal) {
          run = isConsecutive ? run + 1 : 1;
          if (run > longest) longest = run;
        } else {
          run = 0;
        }
        prevTime = dt;
      }

      // 当前连续：从今天倒推；若今天还没达标则从昨天起算，避免白天未听完归零
      const now = new Date();
      let cursor = new Date(now.getFullYear(), now.getMonth(), now.getDate());
      if ((byDate.get(this.statsDateKey(cursor)) || 0) < goal) {
        cursor.setDate(cursor.getDate() - 1);
      }
      let current = 0;
      while (true) {
        const k = this.statsDateKey(cursor);
        if (!byDate.has(k) || (byDate.get(k) || 0) < goal) break;
        current++;
        cursor.setDate(cursor.getDate() - 1);
      }
      if (current > longest) longest = current;
      return { current, longest };
    },

    statsScheduleHealth() {
      const h = this.stats.scheduleHealth;
      if (!h) return null;
      const autoMin = Math.max(0, Number(h.autoMinutes) || 0);
      const manualMin = Math.max(0, Number(h.manualMinutes) || 0);
      const total = autoMin + manualMin;
      const autoPct = total > 0 ? Math.round((autoMin / total) * 100) : 0;
      const manualPct = total > 0 ? Math.max(0, 100 - autoPct) : 0;
      const rawHits = Array.isArray(h.slotHits) ? h.slotHits : [];
      if (total === 0 && rawHits.length === 0) return null;
      const modeShort = {
        SCHOOL_DAY: '学',
        REST_DAY: '休',
        CUSTOM: '自',
        LONG_HOLIDAY: '假'
      };
      const baseCounts = {};
      const prepared = rawHits.map((hit) => {
        const name = String(hit.slotName || '').trim();
        const time = String(hit.startTime || '').trim();
        const baseLabel = (time && name && name !== time) ? (time + ' ' + name) : (name || time || '时段');
        baseCounts[baseLabel] = (baseCounts[baseLabel] || 0) + 1;
        return { hit, baseLabel };
      });
      const slotHits = prepared.map(({ hit, baseLabel }) => {
        const mTag = modeShort[String(hit.mode || '').toUpperCase()];
        const displayLabel = (baseCounts[baseLabel] > 1 && mTag) ? (baseLabel + '(' + mTag + ')') : baseLabel;
        const expectedDays = Number(hit.expectedDays) > 0 ? Number(hit.expectedDays) : 7;
        return {
          ...hit,
          displayLabel,
          expectedDays
        };
      });
      return { autoMinutes: autoMin, manualMinutes: manualMin, autoPct, manualPct, slotHits };
    },

    formatRecordTime(epochMs) {
      if (!epochMs) return '--:--';
      const d = new Date(Number(epochMs));
      const hh = String(d.getHours()).padStart(2, '0');
      const mi = String(d.getMinutes()).padStart(2, '0');
      return hh + ':' + mi;
    },

    formatRecordDuration(sec) {
      const s = Math.max(0, Math.round(Number(sec) || 0));
      if (s < 60) return s + '秒';
      const m = Math.floor(s / 60);
      const r = s % 60;
      return r > 0 ? (m + '分' + r + '秒') : (m + '分钟');
    },

    async selectStatsHistoryDate(dateStr) {
      if (!dateStr) return;
      this.statsSelectedDate = dateStr;
      this.statsSelectedMonth = null;
      await this.loadDayLogs(dateStr);
    },

    async loadDayLogs(dateStr) {
      if (!dateStr) return;
      const filter = String(this.statsRoleFilter || 'ALL');
      const cacheKey = dateStr + '|' + filter;
      const seq = (this._dayLogsSeq = (this._dayLogsSeq || 0) + 1);
      const cached = this.dayLogsCache && this.dayLogsCache[cacheKey];
      if (cached && Array.isArray(cached.records)) {
        this.dayLogsRecords = cached.records;
        this.dayLogsError = '';
        if (Date.now() - (cached.fetchedAtMs || 0) < 15000) {
          this.dayLogsLoading = false;
          return;
        }
      } else {
        this.dayLogsLoading = true;
        this.dayLogsRecords = [];
      }
      this.dayLogsError = '';
      try {
        const payload = { date: dateStr };
        if (filter && filter !== 'ALL') payload.roleId = filter;
        const res = await this.cmd('GET_DAY_LOGS', payload, true);
        if (seq !== this._dayLogsSeq) return;
        if (Array.isArray(res)) {
          this.dayLogsRecords = res;
          if (!this.dayLogsCache) this.dayLogsCache = {};
          this.dayLogsCache[cacheKey] = { records: res, fetchedAtMs: Date.now() };
        } else if (this.lastCmdError) {
          this.dayLogsError = '当前设备版本暂不支持按日明细查询';
        }
      } finally {
        if (seq === this._dayLogsSeq) {
          this.dayLogsLoading = false;
        }
      }
    },

    openDeletePlayLogConfirm(rec, historyDate) {
      if (!rec || !rec.logId) return;
      this.deletePlayLogTarget = rec;
      this.deletePlayLogDate = historyDate || null;
      this.deletePlayLogOpen = true;
    },

    cancelDeletePlayLog() {
      this.deletePlayLogOpen = false;
      this.deletePlayLogTarget = null;
      this.deletePlayLogDate = null;
    },

    async confirmDeletePlayLog() {
      const target = this.deletePlayLogTarget;
      const historyDate = this.deletePlayLogDate;
      if (!target || !target.logId) return;
      const res = await this.runCmd('deletePlayLog', 'DELETE_PLAY_LOG', { logId: target.logId });
      if (res !== null || !this.lastCmdError) {
        this.cancelDeletePlayLog();
        this.statsByRole = {};
        this.dayLogsCache = {};
        this.toast('已删除该条收听记录');
        await this.refreshStats();
        if (historyDate && this.statsSelectedDate === historyDate) {
          await this.loadDayLogs(historyDate);
        }
      }
    },

    statsHasDaily() {
      return Array.isArray(this.stats.daily) && this.stats.daily.length > 0;
    },

    statsHasListeningData() {
      return this.statsHasDaily() && this.stats.daily.some((d) => (Number(d.minutes) || 0) > 0);
    },

    statsDailyEmptyText() {
      return this.statsHasDaily()
        ? '近90天还没有熏听记录，播放后会自动生成。'
        : '当前设备版本暂未提供按日明细，升级 App 后显示。';
    },

    statsHasMonthly() {
      return Array.isArray(this.stats.monthly) && this.stats.monthly.length > 0;
    },

    statsPeriodData() {
      const s = this.stats;
      if (this.statsPeriod === 'today') {
        if (s.todayStats) return s.todayStats;
        return { minutes: s.todayMinutes || 0, bySubject: s.todayBySubject || [], timeOfDay: [] };
      }
      if (this.statsPeriod === 'week') {
        if (s.weekStats) return s.weekStats;
        return { minutes: s.weekMinutes || 0, bySubject: s.weekBySubject || [], timeOfDay: [] };
      }
      if (this.statsPeriod === 'month') {
        if (s.monthStats) return s.monthStats;
        return { minutes: 0, bySubject: [], timeOfDay: [] };
      }
      if (s.allStats) return s.allStats;
      return { minutes: s.totalMinutes || 0, bySubject: [], timeOfDay: [] };
    },

    formatStatsDuration(minutes) {
      const m = Math.max(0, Math.round(Number(minutes) || 0));
      if (m < 60) return m + ' 分钟';
      const h = Math.floor(m / 60);
      const r = m % 60;
      return r > 0 ? h + ' 小时 ' + r + ' 分钟' : h + ' 小时';
    },

    formatStatsCompactDuration(minutes) {
      const m = Math.max(0, Math.round(Number(minutes) || 0));
      if (m < 60) return m + '分';
      return (m / 60).toFixed(1).replace(/\.0$/, '') + 'h';
    },

    statsPeriodTotalText() {
      return this.formatStatsCompactDuration(this.statsPeriodData().minutes || 0);
    },

    statsPeriodAvgLabel() {
      return this.statsPeriod === 'all' ? '近90天日均' : '日均';
    },

    statsPeriodAvgParts() {
      if (this.statsPeriod === 'week') {
        return { val: String(Math.round((this.statsPeriodData().minutes || 0) / 7)), unit: '分' };
      }
      if (this.statsPeriod === 'month') {
        const elapsed = new Date().getDate();
        return { val: String(Math.round((this.statsPeriodData().minutes || 0) / elapsed)), unit: '分' };
      }
      if (!this.statsHasDaily()) return { val: '—', unit: '' };
      const total = this.stats.daily.reduce((sum, d) => sum + (Number(d.minutes) || 0), 0);
      return { val: String(Math.round(total / this.stats.daily.length)), unit: '分' };
    },

    statsPeriodAvgText() {
      const parts = this.statsPeriodAvgParts();
      return parts.unit ? (parts.val + ' ' + parts.unit) : parts.val;
    },

    statsPeriodExtraLabel() {
      return this.statsPeriod === 'all' ? '记录月份' : '达标天数';
    },

    statsPeriodExtraParts() {
      if (this.statsPeriod === 'all') {
        return this.statsHasMonthly() ? { val: String(this.stats.monthly.length), unit: '个月' } : { val: '—', unit: '' };
      }
      if (!this.statsHasDaily()) return { val: '—', unit: '' };
      const goal = this.activeStatsDailyTarget();
      if (this.statsPeriod === 'week') {
        const hit = this.statsWeekDays().filter((d) => d.minutes >= goal).length;
        return { val: hit + '/7', unit: '天' };
      }
      const monthKey = this.statsDateKey(new Date()).slice(0, 7);
      const days = this.stats.daily.filter((d) => String(d.date).startsWith(monthKey));
      const elapsed = new Date().getDate();
      const hit = days.filter((d) => (Number(d.minutes) || 0) >= goal).length;
      return { val: hit + '/' + elapsed, unit: '天' };
    },

    statsPeriodExtraText() {
      const parts = this.statsPeriodExtraParts();
      return parts.unit ? (parts.val + ' ' + parts.unit) : parts.val;
    },

    statsWeekDeltaText() {
      const prev = this.statsPreviousWeekMinutes();
      if (prev === null || prev === 0) return '较前7天 —';
      const current = this.statsWeekDays().reduce((sum, d) => sum + d.minutes, 0);
      const delta = Math.round(((current - prev) / prev) * 100);
      return '较前7天 ' + (delta >= 0 ? '+' : '') + delta + '%';
    },

    statsDateKey(date) {
      const y = date.getFullYear();
      const m = String(date.getMonth() + 1).padStart(2, '0');
      const d = String(date.getDate()).padStart(2, '0');
      return y + '-' + m + '-' + d;
    },

    statsParseDate(key) {
      const parts = String(key || '').split('-').map(Number);
      return new Date(parts[0] || 1970, (parts[1] || 1) - 1, parts[2] || 1);
    },

    statsWeekDays() {
      const byDate = new Map(this.stats.daily.map((d) => [d.date, d]));
      const today = new Date();
      const labels = ['日', '一', '二', '三', '四', '五', '六'];
      return Array.from({ length: 7 }, (_, i) => {
        const date = new Date(today.getFullYear(), today.getMonth(), today.getDate() - (6 - i));
        const key = this.statsDateKey(date);
        const row = byDate.get(key);
        return {
          date: key,
          label: labels[date.getDay()],
          minutes: row ? (Number(row.minutes) || 0) : 0,
          bySubject: row ? (row.bySubject || []) : [],
          isToday: i === 6
        };
      });
    },

    statsPreviousWeekMinutes() {
      if (!this.statsHasDaily()) return null;
      const byDate = new Map(this.stats.daily.map((d) => [d.date, d]));
      const today = new Date();
      let total = 0;
      for (let i = 13; i >= 7; i--) {
        const date = new Date(today.getFullYear(), today.getMonth(), today.getDate() - i);
        const row = byDate.get(this.statsDateKey(date));
        total += row ? (Number(row.minutes) || 0) : 0;
      }
      return total;
    },

    statsWeeklySvg() {
      const days = this.statsWeekDays();
      const goal = this.activeStatsDailyTarget();
      const sig = 'w3|' + goal + '|' + days.map((d) => d.date + ':' + d.minutes).join(',');
      if (!this._svgCache) this._svgCache = {};
      if (this._svgCache.weeklySig === sig && this._svgCache.weeklyHtml) {
        return this._svgCache.weeklyHtml;
      }
      const W = 316, H = 168, left = 10, right = 10, top = 30, bottom = 28;
      const chartW = W - left - right;
      const chartH = H - top - bottom;
      const maxVal = Math.max(goal * 1.25, ...days.map((d) => d.minutes), 30);
      const gap = 9;
      const barW = (chartW - gap * 6) / 7;
      const yOf = (v) => top + chartH - (Math.min(v, maxVal) / maxVal) * chartH;
      const baseline = top + chartH;
      let bars = '';
      days.forEach((d, i) => {
        const x = left + i * (barW + gap);
        const y = yOf(d.minutes);
        const height = Math.max(4, baseline - y);
        const reached = d.minutes >= goal;
        const labelY = Math.max(24, y - 5);
        bars += '<g class="stats-bar-group">' +
          '<rect data-stat-date="' + d.date + '" x="' + x.toFixed(1) + '" y="' + y.toFixed(1) +
          '" width="' + barW.toFixed(1) + '" height="' + height.toFixed(1) +
          '" rx="7" fill="' + (reached ? 'url(#hearthBarG)' : 'var(--accent-soft)') + '" class="stats-bar ' + (reached ? 'reached' : 'empty') + '"></rect>' +
          (d.minutes > 0 ? '<text x="' + (x + barW / 2).toFixed(1) + '" y="' + labelY.toFixed(1) +
            '" text-anchor="middle" font-size="9.5" font-weight="600" fill="var(--ink-2)" paint-order="stroke" stroke="var(--surface)" stroke-width="4" stroke-linejoin="round" style="paint-order:stroke">' + d.minutes + '</text>' : '') +
          '<text x="' + (x + barW / 2).toFixed(1) + '" y="' + (H - 8) +
          '" text-anchor="middle" class="stats-axis-text" fill="var(--ink-2)">' + d.label + '</text>' +
          '</g>';
      });
      const targetY = yOf(goal).toFixed(1);
      const defs = '<defs><linearGradient id="hearthBarG" x1="0" y1="0" x2="0" y2="1">' +
        '<stop offset="0%" stop-color="var(--accent)"/>' +
        '<stop offset="100%" stop-color="var(--accent)" stop-opacity="0.68"/>' +
        '</linearGradient></defs>';
      const legendTextX = W - right;
      const legendLineX2 = legendTextX - 58;
      const legendLineX1 = legendLineX2 - 14;
      const html = '<svg viewBox="0 0 ' + W + ' ' + H + '" role="img" aria-label="近7天每日熏听柱状图">' +
        defs +
        '<line x1="' + legendLineX1 + '" y1="8.5" x2="' + legendLineX2 + '" y2="8.5" stroke="var(--amber)" stroke-width="1.4" stroke-dasharray="3 3"></line>' +
        '<text x="' + legendTextX + '" y="12" text-anchor="end" class="stats-target-text" fill="var(--amber)">目标 ' + goal + ' 分</text>' +
        '<line x1="' + left + '" y1="' + baseline + '" x2="' + (W - right) + '" y2="' + baseline +
        '" class="stats-axis-line" stroke="var(--line-strong)" stroke-width="1"></line>' +
        '<line x1="' + left + '" y1="' + targetY + '" x2="' + (W - right) + '" y2="' + targetY +
        '" class="stats-target-line" stroke="var(--amber)" stroke-width="1.2" stroke-dasharray="4 4"></line>' +
        bars +
        '</svg>';
      this._svgCache.weeklySig = sig;
      this._svgCache.weeklyHtml = html;
      return html;
    },

    statsWeekTrend() {
      if (!this.statsHasDaily()) return [];
      const byDate = new Map(this.stats.daily.map((d) => [d.date, d]));
      const today = new Date();
      const points = [];
      for (let i = 4; i >= 0; i--) {
        const end = new Date(today.getFullYear(), today.getMonth(), today.getDate() - i * 7);
        const start = new Date(end.getFullYear(), end.getMonth(), end.getDate() - 6);
        let minutes = 0;
        for (let d = new Date(start); d <= end; d.setDate(d.getDate() + 1)) {
          const row = byDate.get(this.statsDateKey(d));
          minutes += row ? (Number(row.minutes) || 0) : 0;
        }
        points.push({
          label: (start.getMonth() + 1) + '/' + start.getDate(),
          minutes
        });
      }
      return points;
    },

    statsWeeklyTrendSvg() {
      const points = this.statsWeekTrend();
      if (!points.length) return '';
      const sig = 't2|' + points.map((p) => p.label + ':' + p.minutes).join(',');
      if (!this._svgCache) this._svgCache = {};
      if (this._svgCache.trendSig === sig && this._svgCache.trendHtml) {
        return this._svgCache.trendHtml;
      }
      const W = 316, H = 108, left = 18, right = 18, top = 16, bottom = 24;
      const chartW = W - left - right;
      const chartH = H - top - bottom;
      const baseline = top + chartH;
      const maxVal = Math.max(1, ...points.map((p) => p.minutes));
      const coords = points.map((p, i) => ({
        ...p,
        x: left + (chartW * i) / Math.max(1, points.length - 1),
        y: top + chartH - (p.minutes / maxVal) * chartH
      }));
      const polyline = coords.map((p) => p.x.toFixed(1) + ',' + p.y.toFixed(1)).join(' ');
      const area = coords[0].x.toFixed(1) + ',' + baseline + ' ' + polyline + ' ' +
        coords[coords.length - 1].x.toFixed(1) + ',' + baseline;
      let body = '<defs><linearGradient id="hearthAreaG" x1="0" y1="0" x2="0" y2="1">' +
        '<stop offset="0%" stop-color="var(--accent)" stop-opacity="0.28"/>' +
        '<stop offset="100%" stop-color="var(--accent)" stop-opacity="0"/>' +
        '</linearGradient></defs>';
      body += '<polygon points="' + area + '" fill="url(#hearthAreaG)"></polygon>';
      body += '<polyline points="' + polyline + '" class="stats-line" fill="none" stroke="var(--accent)" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"></polyline>';
      coords.forEach((p) => {
        body += '<circle cx="' + p.x.toFixed(1) + '" cy="' + p.y.toFixed(1) + '" r="4" class="stats-dot" fill="var(--surface)" stroke="var(--accent)" stroke-width="2"></circle>';
        body += '<text x="' + p.x.toFixed(1) + '" y="' + (H - 5) +
          '" text-anchor="middle" class="stats-axis-text" fill="var(--ink-3)">' + p.label + '</text>';
      });
      const html = '<svg viewBox="0 0 ' + W + ' ' + H + '" role="img" aria-label="近5周熏听趋势">' + body + '</svg>';
      this._svgCache.trendSig = sig;
      this._svgCache.trendHtml = html;
      return html;
    },

    statsMonthCells() {
      const now = new Date();
      const year = now.getFullYear();
      const month = now.getMonth();
      const todayKey = this.statsDateKey(now);
      const daysInMonth = new Date(year, month + 1, 0).getDate();
      const offset = (new Date(year, month, 1).getDay() + 6) % 7;
      const byDate = new Map(this.stats.daily.map((d) => [d.date, d]));
      const goal = this.activeStatsDailyTarget();
      const cells = [];
      for (let i = 0; i < offset; i++) cells.push({ blank: true, key: 'blank_' + i });
      for (let day = 1; day <= daysInMonth; day++) {
        const date = new Date(year, month, day);
        const key = this.statsDateKey(date);
        const row = byDate.get(key);
        const minutes = row ? (Number(row.minutes) || 0) : 0;
        let level = 0;
        if (minutes > 0) {
          if (minutes < goal * 0.5) level = 1;
          else if (minutes < goal) level = 2;
          else if (minutes < goal * 1.5) level = 3;
          else level = 4;
        }
        cells.push({
          blank: false,
          key,
          date: key,
          day,
          minutes,
          level,
          isToday: key === todayKey,
          isFuture: key > todayKey
        });
      }
      return cells;
    },

    statsMonthLabel() {
      const now = new Date();
      return (now.getMonth() + 1) + '月打卡';
    },

    statsMonthlyBarsSvg() {
      const list = this.stats.monthly || [];
      if (!list.length) return '';
      const sig = 'm2|' + list.map((m) => (m.month || '') + ':' + (Number(m.minutes) || 0)).join(',');
      if (!this._svgCache) this._svgCache = {};
      if (this._svgCache.monthlySig === sig && this._svgCache.monthlyHtml) {
        return this._svgCache.monthlyHtml;
      }
      const W = 316, H = 152, left = 10, right = 10, top = 22, bottom = 26;
      const chartW = W - left - right;
      const chartH = H - top - bottom;
      const baseline = top + chartH;
      const slotW = chartW / list.length;
      const barW = Math.min(54, Math.max(18, slotW * 0.62));
      const maxVal = Math.max(1, ...list.map((m) => Number(m.minutes) || 0));
      let body = '<defs><linearGradient id="hearthMonthG" x1="0" y1="0" x2="0" y2="1">' +
        '<stop offset="0%" stop-color="var(--accent)"/>' +
        '<stop offset="100%" stop-color="var(--accent)" stop-opacity="0.58"/>' +
        '</linearGradient></defs>';
      body += '<line x1="' + left + '" y1="' + baseline + '" x2="' + (W - right) + '" y2="' + baseline +
        '" class="stats-axis-line" stroke="var(--line-strong)" stroke-width="1"></line>';
      list.forEach((item, i) => {
        const minutes = Number(item.minutes) || 0;
        const hoursText = (minutes / 60).toFixed(minutes >= 60 ? 0 : 1) + 'h';
        const height = Math.max(4, (minutes / maxVal) * chartH);
        const x = left + i * slotW + (slotW - barW) / 2;
        const y = baseline - height;
        const opacity = (0.62 + (i / Math.max(1, list.length - 1)) * 0.38).toFixed(2);
        const monthLabel = String(item.month || '').slice(5) + '月';
        body += '<rect data-stat-month="' + item.month + '" x="' + x.toFixed(1) + '" y="' + y.toFixed(1) +
          '" width="' + barW.toFixed(1) + '" height="' + height.toFixed(1) +
          '" rx="7" fill="url(#hearthMonthG)" opacity="' + opacity + '" class="stats-bar reached"></rect>';
        if (minutes > 0) {
          body += '<text x="' + (x + barW / 2).toFixed(1) + '" y="' + (y - 5).toFixed(1) +
            '" text-anchor="middle" font-size="10" fill="var(--ink-2)">' + hoursText + '</text>';
        }
        body += '<text x="' + (x + barW / 2).toFixed(1) + '" y="' + (H - 6) +
          '" text-anchor="middle" class="stats-axis-text" fill="var(--ink-3)">' + monthLabel + '</text>';
      });
      const html = '<svg viewBox="0 0 ' + W + ' ' + H + '" role="img" aria-label="近6个月熏听柱状图">' + body + '</svg>';
      this._svgCache.monthlySig = sig;
      this._svgCache.monthlyHtml = html;
      return html;
    },

    onStatsChartClick(event) {
      const dateEl = event.target.closest('[data-stat-date]');
      if (dateEl) {
        const picked = dateEl.getAttribute('data-stat-date');
        this.selectStatsHistoryDate(picked);
        return;
      }
      const monthEl = event.target.closest('[data-stat-month]');
      if (monthEl) {
        this.statsSelectedMonth = monthEl.getAttribute('data-stat-month');
        this.statsSelectedDate = null;
        this.dayLogsRecords = [];
      }
    },

    statsSelectedDetailText() {
      if (this.statsSelectedDate) {
        const row = this.stats.daily.find((d) => d.date === this.statsSelectedDate);
        if (!row || !(Number(row.minutes) > 0)) return this.statsSelectedDate + ' · 无有效熏听';
        const parts = (row.bySubject || []).filter((s) => s.minutes > 0).slice(0, 3)
          .map((s) => s.subject + ' ' + s.minutes + ' 分').join(' / ');
        return this.statsSelectedDate + ' · ' + row.minutes + ' 分钟' + (parts ? ' · ' + parts : '');
      }
      if (this.statsSelectedMonth) {
        const row = this.stats.monthly.find((m) => m.month === this.statsSelectedMonth);
        return this.statsSelectedMonth + ' · ' + this.formatStatsDuration(row ? row.minutes : 0);
      }
      return '';
    },

    statsMilestone() {
      const totalH = (Number(this.stats.totalMinutes) || 0) / 60;
      const tiers = [50, 100, 300, 500, 1000];
      const next = tiers.find((t) => totalH < t);
      if (next === undefined) {
        return {
          achieved: true,
          progress: 100,
          label: '已达成 1000 小时',
          caption: '累计 ' + totalH.toFixed(1) + ' 小时',
          scaleMarks: ['0h', '500h', '1000h'],
          badges: tiers.map((t) => ({ target: t, label: t + 'h', state: 'done' }))
        };
      }
      const progress = Math.max(0, Math.min(100, Math.round((totalH / next) * 100)));
      return {
        achieved: false,
        progress,
        label: '下一目标 ' + next + ' 小时',
        caption: '累计 ' + totalH.toFixed(1) + ' 小时 · 还差 ' + (next - totalH).toFixed(1) + ' 小时',
        scaleMarks: ['0h', (next / 2) + 'h', next + 'h'],
        badges: tiers.map((t) => ({
          target: t,
          label: t + 'h',
          state: totalH >= t ? 'done' : (t === next ? 'cur' : 'todo')
        }))
      };
    },

    statsSubjectBreakdown() {
      const list = (this.statsPeriodData().bySubject || []).filter((s) => Number(s.minutes) > 0);
      const total = list.reduce((sum, s) => sum + Number(s.minutes), 0);
      if (!total) return { total: 0, items: [] };
      const colors = ['var(--accent)', 'var(--kid-2)', 'var(--kid-1)', 'var(--kid-3)', 'var(--kid-4)', 'var(--kid-5)'];
      let items = list.slice(0, 5).map((s) => ({ name: s.subject, minutes: Number(s.minutes) }));
      if (list.length > 5) {
        const rest = list.slice(5).reduce((sum, s) => sum + Number(s.minutes), 0);
        if (rest > 0) items.push({ name: '其他', minutes: rest });
      }
      let used = 0;
      items = items.map((item, i) => {
        const percent = i === items.length - 1 ? 100 - used : Math.round((item.minutes / total) * 100);
        used += percent;
        return {
          ...item,
          percent: Math.max(0, percent),
          hours: (item.minutes / 60).toFixed(1),
          color: colors[i % colors.length]
        };
      });
      return { total, items };
    },

    statsTimeOfDayRows() {
      const rows = this.statsPeriodData().timeOfDay || [];
      const total = rows.reduce((sum, r) => sum + Number(r.minutes), 0);
      if (!total) return [];
      const labels = {
        morning: '清晨 05–09',
        noon: '午间 10–14',
        evening: '晚间 15–19',
        bedtime: '睡前 20–04'
      };
      let used = 0;
      return rows.map((row, i) => {
        const percent = i === rows.length - 1 ? 100 - used : Math.round((Number(row.minutes) / total) * 100);
        used += percent;
        return {
          key: row.bucket,
          label: labels[row.bucket] || row.bucket,
          minutes: Number(row.minutes) || 0,
          percent: Math.max(0, percent)
        };
      });
    },

    _isStatsMatchingActiveRole() {
      const activeFilter = String(this.statsRoleFilter || 'ALL');
      if (!this._statsAppliedFilter) return true;
      return String(this._statsAppliedFilter) === activeFilter;
    },

    statsAlbums() {
      if (!this._isStatsMatchingActiveRole()) return [];
      const nowMs = Date.now();
      const idleThresholdMs = 14 * 24 * 60 * 60 * 1000;
      return (this.stats.albums || []).map((album) => {
        const percent = album.trackCount > 0 ? Math.round((album.listenedCount / album.trackCount) * 100) : 0;
        const avg = Number(album.avgPlays) || 0;
        const mastered = avg >= 10 && percent >= 80;
        const lastAt = Number(album.lastPlayedAt) || 0;
        const idle = !mastered && lastAt > 0 && (nowMs - lastAt) > idleThresholdMs;
        return {
          ...album,
          percent,
          statusBadge: mastered ? 'mastered' : (idle ? 'idle' : '')
        };
      });
    },

    statsTopTracks() {
      if (!this._isStatsMatchingActiveRole()) return [];
      const list = Array.isArray(this.stats && this.stats.topTracks) ? this.stats.topTracks : [];
      return list.slice(0, 8);
    },

    statsAlbumsEmptyText() {
      const role = this.activeStatsRole();
      return role ? ('「' + (role.name || '当前角色') + '」暂无专辑听熟记录') : '暂无专辑/目录听熟数据';
    },

    statsTopTracksEmptyText() {
      const role = this.activeStatsRole();
      return role ? ('「' + (role.name || '当前角色') + '」暂无单曲听熟记录') : '还没有单曲听熟数据';
    },

    openStatsGoalEditor() {
      const role = this.activeStatsRole();
      this.statsGoalEditScope = role ? 'role' : 'global';
      this.statsGoalEditRoleId = role ? String(role.id) : '';
      this.statsGoalEditValue = this.activeStatsDailyTarget();
      this.statsGoalEditOpen = true;
    },

    closeStatsGoalEditor() {
      this.statsGoalEditOpen = false;
    },

    statsGoalEditTitle() {
      if (this.statsGoalEditScope === 'role') {
        const role = this.roleById(this.statsGoalEditRoleId);
        return '修改「' + ((role && role.name) || '角色') + '」每日目标';
      }
      return '修改全局每日目标';
    },

    statsGoalEditHint() {
      if (this.statsGoalEditScope === 'role') {
        return '仅修改该角色自己的每日目标，其他角色与全局每日目标保持不变。';
      }
      return this.isMultiRoleEnabled()
        ? '修改全局每日目标；未单独设置目标的角色会沿用此值。'
        : '修改后立即生效，并同步重算今日进度与连续达标天数。';
    },

    async saveStatsGoal(value) {
      if (this.pending.saveGoal) return;
      const parsed = Math.round(Number(value));
      if (!Number.isFinite(parsed) || parsed < 5 || parsed > 600) {
        this.toast('每日目标需在 5～600 分钟之间');
        return;
      }
      const role = this.statsGoalEditScope === 'role' ? this.roleById(this.statsGoalEditRoleId) : null;
      if (this.statsGoalEditScope === 'role' && !role) {
        this.toast('该角色已不存在，请关闭弹窗后重试');
        return;
      }
      this.pending.saveGoal = true;
      try {
        if (role) {
          const payload = {
            id: String(role.id),
            name: role.name || '未命名',
            colorHex: role.colorHex || '#4E8A6E',
            dailyTargetMinutes: parsed
          };
          const res = await this.cmd('UPSERT_ROLE', payload, true);
          if (this.lastCmdError || !res) {
            const errDetail = (this.lastCmdError && this.lastCmdError.message) || '设备离线或通信失败';
            this.toast('角色目标保存失败：' + errDetail);
            return;
          }
          if (res.ok === false || res.error) {
            this.toast('角色目标保存失败：' + (res.error || '服务端拒绝'));
            return;
          }
          role.dailyTargetMinutes = parsed;
          this.applyRolesMutationResponse(res);
          if (Number.isFinite(Number(res.globalDailyTargetMinutes))) {
            this.setGlobalDailyTarget(res.globalDailyTargetMinutes);
          }
          this._statsTargetCache = this._statsTargetCache || {};
          this._statsTargetCache[String(role.id)] = parsed;
          this.statsByRole = {};
          this.statsGoalEditOpen = false;
          this.toast('已将「' + (role.name || '角色') + '」每日目标设为 ' + parsed + ' 分钟');
          await this.refreshStats();
          return;
        }
        const res = await this.cmd('SET_DAILY_TARGET_MINUTES', { dailyTargetMinutes: parsed }, true);
        if (this.lastCmdError || !res) {
          const errDetail = (this.lastCmdError && this.lastCmdError.message) || '设备离线或通信失败';
          this.toast('每日目标保存失败：' + errDetail);
          return;
        }
        if (res.ok === false || res.error) {
          this.toast('每日目标保存失败：' + (res.error || '服务端拒绝'));
          return;
        }
        const saved = Math.round(Number(
          res.globalDailyTargetMinutes != null ? res.globalDailyTargetMinutes : res.dailyTargetMinutes
        ));
        if (!Number.isFinite(saved) || saved < 5 || saved > 600) {
          this.toast('每日目标保存失败：设备返回数据异常');
          return;
        }
        this.setGlobalDailyTarget(saved);
        this.statsByRole = {};
        this.statsGoalEditOpen = false;
        this.toast('每日目标已设为 ' + saved + ' 分钟');
      } finally {
        this.pending.saveGoal = false;
      }
    },

    savePairingAndConnect() {
      this.resetBatchSelectionState();
      this.invalidateDirCache('all');
      const prevDev = String((this.pairForm && this.pairForm.d) || '').trim();
      const normalized = window.XuntingTransport.normalizeConfig(this.pairForm);
      if (normalized.m === 'private' && !window.XuntingTransport.parsePrivateWssUrl(normalized.wss)) {
        this.toast('私有模式请填写有效的 WSS 地址后再保存');
        return;
      }
      if (prevDev && normalized.d && prevDev !== normalized.d) {
        this.clearDeviceDataCaches();
      }
      this.pairForm = normalized;
      window.XuntingTransport.saveConfig(this.pairForm);
      if (this.pairForm.lan) this.savedLanUrl = window.XuntingTransport.saveLanUrl(this.pairForm.lan);
      if (this.pairForm.pub) this.savedRemoteUrl = window.XuntingTransport.saveRemoteUrl(this.pairForm.pub);
      if (this.transportMode === 'LOCAL') {
        this.startTransport();
        this.toast('连接配置已保存');
        return;
      }
      this.transportMode = 'MQTT';
      this.deviceOnline = false;
      this.pending.pairSave = true;
      this.startTransport();
      this.toast('配对参数已存入浏览器，正在建立加密连接…');
      setTimeout(() => { this.pending.pairSave = false; }, 12000);
    },

    clearPairingConfig() {
      this.openConfirmDialog({
        title: '清除配对信息',
        message: '确定清除当前浏览器的配对密钥与配置吗？清除后需重新扫码配对。',
        confirmText: '确认清除',
        danger: true,
        onConfirm: () => {
          this.resetBatchSelectionState();
          this.invalidateDirCache('all');
          this._clearRemoteTimeoutWatch();
          if (this.transport) this.transport.disconnect();
          this.transport = null;
          window.XuntingTransport.clearConfig();
          this.clearDeviceDataCaches();
          this.shareOpen = false;
          this.shareBundle = null;
          this.shareQrSvg = '';
          this._finishInitialProbeWindow();
          this.pairForm = { v: 2, m: 'pool', d: '', k: '', lan: this.savedLanUrl || '', pub: this.savedRemoteUrl || window.XuntingTransport.DEFAULT_REMOTE_URL || '', wss: '', u: '', p: '', pin: '', rev: '' };
          this.localAuthenticated = false;
          this.localAuthError = '';
          this.deviceOnline = false;
          this.connPhase = 'offline';
          this.connText = '已清除配对';
          this.pairingFormExpanded = true;
          this.toast('已清除配对信息');
        }
      });
    },

    applyPairingJsonText() {
      try {
        const parsed = window.XuntingTransport.parsePairingInput(this.pairPasteText);
        const merged = window.XuntingTransport.mergePairingConfig(this.pairForm, parsed);
        if (!merged.ok) {
          this.toast('配对内容无效：' + (merged.error || '配置不完整'));
          return;
        }
        this.pairForm = merged.cfg;
        this.pairPasteText = '';
        this.savePairingAndConnect();
      } catch (e) {
        this.toast('配对内容格式错误：' + (e && e.message ? e.message : '请检查链接或 JSON'));
      }
    },

    /**
     * 实时扫码不可用的原因（空串表示可用）：
     * - insecure：页面经局域网 http:// 等非安全上下文打开，浏览器禁止网页调用摄像头；
     * - unsupported：当前浏览器不提供 getUserMedia。
     */
    liveQrScanBlockReason() {
      if (typeof window !== 'undefined' && !window.isSecureContext) return 'insecure';
      if (!(navigator.mediaDevices && typeof navigator.mediaDevices.getUserMedia === 'function')) return 'unsupported';
      return '';
    },

    canLiveQrScan() {
      return this.liveQrScanBlockReason() === '';
    },

    /** 实时扫码不可用时在原位置展示的引导：说明原因，并引导用系统相机扫码或切回 HTTPS 外出地址 */
    liveQrScanHint() {
      switch (this.liveQrScanBlockReason()) {
        case 'insecure':
          return '当前经局域网 http:// 地址打开，浏览器安全限制不允许网页调用摄像头，「实时扫码」已置灰。' +
            '可点「拍照 / 相册扫码」用系统相机拍屏识别，或直接用系统相机扫播放端配对码、切回 HTTPS 外出地址后再实时扫码。';
        case 'unsupported':
          return '当前浏览器不支持网页调用摄像头，「实时扫码」已置灰。' +
            '可点「拍照 / 相册扫码」用系统相机拍屏识别，或改用系统浏览器 / Chrome / Safari。';
        default:
          return '';
      }
    },

    triggerQrImagePick() {
      if (this.qrDecoding) return;
      if (this.qrScanning) this.stopQrScan();
      this.openActionMenu('选择二维码来源', [
        { label: '拍照扫码', action: () => this.triggerQrCameraInput() },
        { label: '从相册选择', action: () => this.triggerQrAlbumInput() }
      ]);
    },

    triggerQrCameraInput() {
      if (this.qrDecoding) return;
      const input = this.$refs && this.$refs.qrCameraInput;
      if (!input) return;
      input.value = '';
      // 在用户点击手势栈内同步触发，防止手机浏览器拦截系统相机弹窗
      input.click();
    },

    triggerQrAlbumInput() {
      if (this.qrDecoding) return;
      const input = this.$refs && this.$refs.qrFileInput;
      if (!input) return;
      input.value = '';
      // 在用户点击手势栈内同步触发，防止手机浏览器拦截系统相册选择器
      input.click();
    },

    async onQrImageSelected(event) {
      const input = event && event.target ? event.target : this.$refs.qrFileInput;
      const file = input && input.files && input.files[0];
      if (!file) {
        if (input) input.value = '';
        return;
      }
      if (this.qrDecoding) {
        if (input) input.value = '';
        return;
      }
      this.qrDecoding = true;
      this.pairingCheckError = '';
      try {
        const decoder = window.XuntingQrDecoder && window.XuntingQrDecoder.decodeQrFromImageFile;
        if (typeof decoder !== 'function') {
          throw new Error('离线二维码解码模块未加载');
        }
        const decodedText = await decoder(file);
        if (!decodedText) {
          const failMsg = '未识别到二维码，请靠近屏幕居中拍摄并避开反光重试';
          this.pairingCheckError = failMsg;
          this.toast(failMsg);
          return;
        }
        this.pairPasteText = decodedText;
        this.applyPairingJsonText();
      } catch (e) {
        const errMsg = (e && e.message) ? e.message : '图片识别失败，请重试';
        this.pairingCheckError = errMsg;
        this.toast(errMsg);
      } finally {
        this.qrDecoding = false;
        if (input) input.value = '';
      }
    },

    async startQrScan() {
      if (!this.canLiveQrScan()) {
        // 不支持实时摄像头（如 HTTP 局域网或部分手机浏览器）时无缝降级至拍照 / 相册扫码
        this.triggerQrImagePick();
        return;
      }
      try {
        this.qrScanning = true;
        const stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } });
        this.qrStream = stream;
        this.qrCameraUnavailable = false;
        this.hasVideoInput = true;
        this.$nextTick(() => {
          const video = this.$refs.qrVideo;
          const canvas = this.$refs.qrCanvas;
          video.srcObject = stream;
          video.setAttribute('playsinline', true);
          video.play();

          const scanLoop = () => {
            if (!this.qrScanning) return;
            if (video.readyState === video.HAVE_ENOUGH_DATA) {
              canvas.width = video.videoWidth;
              canvas.height = video.videoHeight;
              const ctx = canvas.getContext('2d');
              ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
              const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
              const code = window.jsQR(imgData.data, imgData.width, imgData.height, { inversionAttempts: 'attemptBoth' });
              if (code && code.data) {
                this.stopQrScan();
                this.pairPasteText = code.data;
                this.applyPairingJsonText();
                return;
              }
            }
            this.qrRafId = requestAnimationFrame(scanLoop);
          };
          this.qrRafId = requestAnimationFrame(scanLoop);
        });
      } catch (e) {
        this.qrScanning = false;
        const errName = (e && e.name) || '';
        this.qrCameraUnavailable = true;
        if (errName === 'NotFoundError' || errName === 'DevicesNotFoundError' || errName === 'OverconstrainedError') {
          this.hasVideoInput = false;
          this.toast('当前设备无可用摄像头，请直接粘贴配对链接或填写下方参数');
        } else if (errName === 'NotAllowedError' || errName === 'SecurityError') {
          this.toast('摄像头权限未开启，请直接粘贴配对链接或填写下方参数');
        } else if (errName === 'NotReadableError' || errName === 'AbortError') {
          this.toast('摄像头暂不可用，请直接粘贴配对链接或填写下方参数');
        } else {
          this.toast('无法开启实时摄像头，请直接粘贴配对链接或填写下方参数');
        }
      }
    },

    stopQrScan() {
      this.qrScanning = false;
      if (this.qrRafId) cancelAnimationFrame(this.qrRafId);
      if (this.qrStream) {
        this.qrStream.getTracks().forEach(t => t.stop());
        this.qrStream = null;
      }
    },

    // ==================== 格式化辅助 ====================

    formatMs(ms) {
      const sec = Math.max(0, Math.floor((Number(ms) || 0) / 1000));
      const m = String(Math.floor(sec / 60)).padStart(2, '0');
      const s = String(sec % 60).padStart(2, '0');
      return `${m}:${s}`;
    },

    formatEpoch(epochSec) {
      if (!epochSec) return '--';
      const d = new Date(epochSec * 1000);
      const mm = String(d.getMonth() + 1).padStart(2, '0');
      const dd = String(d.getDate()).padStart(2, '0');
      const hh = String(d.getHours()).padStart(2, '0');
      const mi = String(d.getMinutes()).padStart(2, '0');
      return `${mm}-${dd} ${hh}:${mi}`;
    },

    formatEpochTime(epochSec) {
      if (!epochSec) return '--:--';
      const d = new Date(epochSec * 1000);
      const hh = String(d.getHours()).padStart(2, '0');
      const mi = String(d.getMinutes()).padStart(2, '0');
      return `${hh}:${mi}`;
    },

    formatBytes(bytes) {
      const b = Number(bytes) || 0;
      if (b < 1024 * 1024) return (b / 1024).toFixed(1) + ' KB';
      if (b < 1024 * 1024 * 1024) return (b / (1024 * 1024)).toFixed(1) + ' MB';
      return (b / (1024 * 1024 * 1024)).toFixed(2) + ' GB';
    },

abButtonText() {
      const ab = this.status.abLoop || {};
      if (ab.active) return '复读中';
      if (ab.aMs > 0) return '定B点';
      return 'A-B';
    },

    maxSubjectMinutes(list) {
      if (!list || list.length === 0) return 1;
      return Math.max(1, ...list.map(i => i.minutes || 0));
    }
  };
}
