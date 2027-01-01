/**
 * Web v245 排课重构阶段四专项回归测试（Node 原生，零依赖）
 * 覆盖：
 * 1. 三处版本号同步 v245、AGPL-3.0 SPDX 版权头、页脚「拾级远控 v245 · AGPL-3.0」、全文零「切歌」；
 * 2. 纯领域函数：normalizeDaysOfWeek / defaultDaysForNewSlot / formatDaysBadge / sortSlotsV2；
 * 3. 协议双向护栏：排课写命令强制带 scheduleSchemaVersion: 2、旧 SET_WEEKDAYS 拦截、
 *    连旧版 APK 降级只读提示条且 100% 放行播控/切音频/音量/网盘命令、SCHEDULE_SCHEMA_MISMATCH 透出；
 * 4. 双课表 UI 状态机：默认落位 (activeScheduleTable, today)、切 Tab 不改假期开关且保留星期筛选、
 *    拨动假期开关联动切换查看 Tab、首页假期防忘条显隐与一键切回常规；
 * 5. 旧入口清理 & 极简红线 & 窄屏/桌面响应式 CSS 规则核查。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const webRoot = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(webRoot, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(webRoot, 'css/style.css'), 'utf8');
const sw = fs.readFileSync(path.join(webRoot, 'sw.js'), 'utf8');
const appJs = fs.readFileSync(path.join(webRoot, 'js/app.js'), 'utf8');
const transportJs = fs.readFileSync(path.join(webRoot, 'js/transport.js'), 'utf8');

// 1. 版本号、版权头、页脚、禁词校验
for (const asset of ['css/style.css?v=245', 'js/crypto.js?v=245', 'js/transport.js?v=245', 'js/qr-decoder.js?v=245', 'js/qr-encoder.js?v=245', 'js/app.js?v=245']) {
  assert.ok(html.includes(asset), `index.html 缺少 ${asset}`);
  assert.ok(sw.includes('./' + asset), `sw.js 缺少 ./${asset}`);
}
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v245';"), 'sw.js 缓存名应为 xunting-shell-v245');
assert.ok(appJs.includes("webShellVersion: 'v245'"), 'app.js webShellVersion 应为 v245');
assert.ok(html.includes('<span>拾级远控 </span><span x-text="webShellVersion"></span><span> · AGPL-3.0</span>'), '页脚应保留 AGPL-3.0');
assert.ok(html.includes('https://xtbox.top/sponsor'), '页脚应保留赞助链接');
assert.ok(html.indexOf('<!DOCTYPE html>') < html.indexOf('SPDX-License-Identifier: AGPL-3.0-only'), 'index.html SPDX 头应位于 DOCTYPE 之后');
for (const rel of ['index.html', 'sw.js', 'css/style.css', 'js/app.js', 'js/crypto.js', 'js/transport.js', 'js/qr-decoder.js', 'js/qr-encoder.js']) {
  const c = fs.readFileSync(path.join(webRoot, rel), 'utf8');
  assert.ok(c.includes('SPDX-License-Identifier: AGPL-3.0-only'), `${rel} 缺少 AGPL-3.0 版权头`);
}
for (const [name, content] of [['index.html', html], ['js/app.js', appJs], ['js/transport.js', transportJs]]) {
  assert.ok(!content.includes('切歌'), `${name} 禁止使用「切歌」，须统一为「切音频」`);
}

// 2. 旧入口清理 & 极简红线 & 响应式 CSS 核查
for (const forbidden of [
  'onModePointerDown', 'onModeTouchStart', 'startModeLongPress', 'contextmenu.prevent="onModeContextMenu',
  'toggleWeekday', 'unassignedWeekdaysText', 'customRenameOpen', 'copySlotTarget',
  '复制为新时段', '批量改星期', '统一设为每天', '套用推荐模板'
]) {
  assert.ok(!html.includes(forbidden), `index.html 不得残留旧入口或超纲项：${forbidden}`);
}
const modeMenuStart = html.indexOf('<!-- 播放计划课表更多操作底部 Sheet');
const modeMenuEnd = html.indexOf('<!-- 通用更多操作面板', modeMenuStart);
assert.ok(modeMenuStart > 0 && modeMenuEnd > modeMenuStart);
const modeMenuHtml = html.slice(modeMenuStart, modeMenuEnd);
assert.equal((modeMenuHtml.match(/<button type="button" class="row"/g) || []).length, 4, '右上角 ⋯ 菜单应精确收口为 4 项');

const cssNoLead = css.replace(/^\uFEFF/, '').replace(/^\s*(?:\/\*[\s\S]*?\*\/\s*)*/, '');
assert.ok(cssNoLead.startsWith('[x-cloak] { display: none !important; }'), 'style.css 首条规则必须为 [x-cloak]');
assert.ok(css.includes('grid-template-columns: repeat(2, minmax(0, 1fr));'), '双 Tab 应为 2 等宽网格');
assert.ok(css.includes('grid-template-columns: 1.35fr repeat(7, minmax(0, 1fr));'), '星期筛选条应为 8 格单行网格');
assert.ok(css.includes('grid-template-columns: repeat(7, minmax(0, 1fr));'), '编辑器星期选择器应为 7 格单行网格');
assert.ok(css.includes('@media (min-width: 768px)'), '应保留 PC 端响应式居中卡片壳规则');
// 计划库入口收口至顶栏右上角，其余排课页结构/文案保持 c6d2625 原样
const schedMainStart = html.indexOf('<main class="page" x-show="tab === \'schedules\'"');
const schedMainEnd = html.indexOf('<!-- ==================== TAB 3:', schedMainStart);
assert.ok(schedMainStart > 0 && schedMainEnd > schedMainStart);
const schedMainHtml = html.slice(schedMainStart, schedMainEnd);
assert.ok(!schedMainHtml.includes('class="seg"') && !schedMainHtml.includes('>日程时间线</button>'), '排课页已移除原分段胶囊行');
assert.ok(schedMainHtml.includes('class="hero" x-show="planSeg === \'sched\'"'), '原 Hero 预告卡应保留且仅在日程视图展示');
assert.ok(schedMainHtml.includes('class="chip surface hero-vol-chip"') && schedMainHtml.includes('class="dual-tabs"'), '原默认音量胶囊与双表大胶囊应完整保留');
const dualTabsStart = schedMainHtml.indexOf('<div class="dual-tabs"');
const dualTabsEnd = schedMainHtml.indexOf('</div>', dualTabsStart);
const dualTabsHtml = schedMainHtml.slice(dualTabsStart, dualTabsEnd);
assert.ok(dualTabsHtml.includes('scheduleTableFullLabel(t)') && !dualTabsHtml.includes('scheduleTableShortLabel(t)'), '双课表大胶囊应使用 scheduleTableFullLabel(t) 显示「常规课表 / 假期课表」');
const topbarStart = html.indexOf('<header class="topbar"');
const topbarEnd = html.indexOf('</header>', topbarStart);
const topbarHtml = html.slice(topbarStart, topbarEnd);
assert.ok(topbarHtml.includes('openPlanLibrary()') && topbarHtml.includes('<span>计划库</span>'), '顶栏右上角应提供计划库入口');
assert.ok(topbarHtml.includes('closePlanLibrary()') && topbarHtml.includes('#i-chev-l'), '计划库子视图顶栏应提供返回按钮');

// 3. VM 运行态验证
const ctx = {
  console,
  setTimeout: () => 0,
  clearTimeout: () => {},
  setInterval: () => 0,
  clearInterval: () => {},
  Date, Math, JSON, Number, String, Boolean, Array, Object, RegExp, Promise, Error, Map, Set,
  localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  sessionStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  location: { protocol: 'https:', hostname: 'listen.xtbox.top', href: 'https://listen.xtbox.top/', hash: '' },
  navigator: {},
  history: { replaceState: () => {}, pushState: () => {} },
  window: null,
  document: {
    activeElement: null,
    addEventListener: () => {},
    querySelector: () => null,
    body: { classList: { toggle: () => {}, add: () => {}, remove: () => {} } },
    documentElement: { setAttribute: () => {}, getAttribute: () => null }
  }
};
ctx.window = ctx;
ctx.window.XuntingTransport = require(path.join(webRoot, 'js/transport.js'));
vm.runInNewContext(appJs, ctx, { filename: 'app.js' });

(async () => {
  const app = ctx.xuntingApp();
  const sent = [];
  const toasts = [];
  app.toast = (m) => toasts.push(m);
  app._schedulePostWriteFallback = () => {};
  app.transport = {
    async sendCommand(action, payload) {
      sent.push({ action, payload });
      return { ok: true, slotId: 50 };
    }
  };

  // 纯函数全分支
  assert.deepEqual(JSON.parse(JSON.stringify(app.normalizeDaysOfWeek([5, 1, 3, 1, 9, 0, 'x']))), [1, 3, 5]);
  assert.deepEqual(JSON.parse(JSON.stringify(app.defaultDaysForNewSlot('REGULAR'))), []);
  assert.deepEqual(JSON.parse(JSON.stringify(app.defaultDaysForNewSlot('HOLIDAY'))), [1, 2, 3, 4, 5, 6, 7]);
  assert.equal(app.formatDaysBadge([1, 2, 3, 4, 5, 6, 7]), '每天');
  assert.equal(app.formatDaysBadge([1, 2, 3, 4, 5]), '工作日');
  assert.equal(app.formatDaysBadge([6, 7]), '周末');
  assert.equal(app.formatDaysBadge([3]), '仅周三');
  assert.equal(app.formatDaysBadge([1, 3, 5]), '周一、三、五');

  const sorted = app.sortSlotsV2([
    { id: 3, startTime: '08:30', daysOfWeek: [2, 4] },
    { id: 2, startTime: '08:30', daysOfWeek: [1, 3] },
    { id: 4, startTime: '08:30', daysOfWeek: [1, 5] },
    { id: 1, startTime: '7:05', daysOfWeek: [6, 7] }
  ]);
  assert.deepEqual(JSON.parse(JSON.stringify(sorted.map((s) => s.id))), [1, 2, 4, 3]);

  // 协议 v2 快照与默认落位
  app.applyScheduleSnapshot({
    bootId: 'b1', rev: 1, tsMs: 1000,
    scheduleSchemaVersion: 2,
    isHolidayMode: true,
    activeScheduleTable: 'HOLIDAY',
    control: { isPaused: false, isHolidayMode: true, activeScheduleTable: 'HOLIDAY' },
    slots: [
      { id: 10, mode: 'REGULAR', startTime: '07:30', daysOfWeek: [1, 2, 3, 4, 5], label: '上学', steps: [] },
      { id: 20, mode: 'HOLIDAY', startTime: '09:00', daysOfWeek: [1, 2, 3, 4, 5, 6, 7], label: '假期早听', steps: [] }
    ],
    plans: []
  }, false);
  assert.equal(app.isScheduleSchemaLegacy(), false);
  assert.equal(app.showHomeHolidayBanner(), true);
  assert.equal(app.schedMode, 'HOLIDAY', '默认应落位到 activeScheduleTable');
  assert.equal(app.schedDayFilter, app.todayIsoWeekday(), '默认应落位到今天');

  // 切 Tab 不改假期开关，且保留星期筛选（包括「全部」）
  app.selectScheduleDayFilter(null);
  app.switchScheduleMode('REGULAR');
  assert.equal(app.schedMode, 'REGULAR');
  assert.equal(app.isHolidayModeActive(), true, '切 Tab 不得修改假期模式开关');
  assert.equal(app.schedDayFilter, null, '切 Tab 应保留当前星期筛选');

  // 拨动假期开关同步切换查看 Tab，且强制携带 scheduleSchemaVersion: 2
  sent.length = 0;
  await app.setHolidayMode(false);
  assert.equal(app.isHolidayModeActive(), false);
  assert.equal(app.schedMode, 'REGULAR');
  assert.equal(app.showHomeHolidayBanner(), false);
  assert.equal(sent[0].action, 'SET_HOLIDAY_MODE');
  assert.equal(sent[0].payload.scheduleSchemaVersion, 2);

  await app.setHolidayMode(true);
  assert.equal(app.schedMode, 'HOLIDAY', '开启假期模式应联动切到假期 Tab');
  assert.equal(sent[1].payload.scheduleSchemaVersion, 2);

  // 旧版 SET_WEEKDAYS 被拦截
  sent.length = 0;
  await app.cmd('SET_WEEKDAYS', { mode: 'SCHOOL_DAY', mask: 31 });
  assert.equal(sent.length, 0);
  assert.equal(app.lastCmdError.errorCode, 'SCHEDULE_SCHEMA_MISMATCH');

  // 服务端返回 SCHEDULE_SCHEMA_MISMATCH 应透出明确提示
  app.transport.sendCommand = async () => {
    const err = new Error('网页端或 App 排课版本不一致，请刷新页面或更新 App 后再编辑排课');
    err.errorCode = 'SCHEDULE_SCHEMA_MISMATCH';
    throw err;
  };
  toasts.length = 0;
  await app.cmd('UPSERT_SLOT', { table: 'REGULAR', startTime: '08:00', daysOfWeek: [1] });
  assert.ok(toasts[toasts.length - 1].includes('排课版本不一致'));

  // 连到旧版 APK（实时快照无 scheduleSchemaVersion）：排课写命令拦截，播控/切音频/音量/网盘 100% 放行
  const legacyApp = ctx.xuntingApp();
  const legacySent = [];
  legacyApp.toast = () => {};
  legacyApp.transport = {
    async sendCommand(action, payload) {
      legacySent.push({ action, payload });
      return { ok: true };
    }
  };
  legacyApp.applyStatusSnapshot({ bootId: 'old', rev: 1, tsMs: 1000, playing: false, queue: [] });
  assert.equal(legacyApp.isScheduleSchemaLegacy(), true);
  assert.equal(legacyApp.isScheduleWriteDisabled(), true);
  await legacyApp.cmd('UPSERT_SLOT', { table: 'REGULAR', startTime: '08:00', daysOfWeek: [1] });
  await legacyApp.cmd('SET_HOLIDAY_MODE', { enabled: true });
  assert.equal(legacySent.length, 0, '旧版 APK 不得收到排课写命令');
  await legacyApp.cmd('PAUSE_RESUME', null);
  await legacyApp.cmd('NEXT_TRACK', null);
  await legacyApp.cmd('SET_VOLUME', { volume: 40 });
  assert.deepEqual(legacySent.map((x) => x.action), ['PAUSE_RESUME', 'NEXT_TRACK', 'SET_VOLUME']);

  // 计划库入口收口：进入自动收起菜单并退出多选，返回切回日程视图
  app.modeMenuOpen = true;
  app.selectionMode = 'REGULAR';
  app.selectedSlotIds = [10];
  app.openPlanLibrary();
  assert.equal(app.planSeg, 'lib');
  assert.equal(app.modeMenuOpen, false);
  assert.equal(app.selectionMode, '');
  app.closePlanLibrary();
  assert.equal(app.planSeg, 'sched');

  // 缓存快照不误判为旧版 APK
  const freshApp = ctx.xuntingApp();
  freshApp.applyScheduleSnapshot({ bootId: 'c1', rev: 1, tsMs: 1000, slots: [], plans: [] }, false, true);
  assert.equal(freshApp.isScheduleSchemaLegacy(), false, '缓存快照不应触发旧版降级横幅');

  console.log('PASS schedule-v2-v245 (schema guard + dual table + daysOfWeek + AGPL-3.0)');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
