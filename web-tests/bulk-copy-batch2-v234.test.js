/**
 * Web v245 瘦身双课表勾选复制/导入弹窗 & 直达复制冲突预检回归测试
 * 1. 版本号同步 v245；z-index 与 x-cloak 严格保留；零「时间槽」黑话；
 * 2. 彻底移除 3 步进度条与源/目标模式选择区，单屏呈现带星期徽章的勾选列表；
 * 3. 单条/批量直达复制：无冲突零弹窗直写，有冲突（含已停用目标时段）弹按需重叠星期确认框；
 * 4. COPY_SCHEDULE_SLOTS 载荷与 Toast 汇总（写入/跳过/缩减/替换）与 Android 1:1 一致。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(root, 'css/style.css'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');

// 1. 版本号同步 v245
assert.ok(html.includes('js/app.js?v=245') && sw.includes('xunting-shell-v245') && js.includes("webShellVersion: 'v245'"));

// 2. 直达复制冲突确认框与瘦身统一勾选弹窗 HTML 结构校验
assert.ok(!html.includes('copySlotTarget'), '已下线的多模式单时段复制弹窗 copySlotTarget 不得残留');
assert.ok(!html.includes('class="bc-progress"'), '瘦身弹窗不得保留 3 步进度条');
assert.ok(!html.includes('复制到哪个模式') && !html.includes('从哪个模式导入'), '瘦身弹窗不得保留源/目标模式选择区');
assert.ok(!html.includes('APPEND_STEPS'), 'v2 精准扣减内核不再提供旧 APPEND_STEPS 策略');
assert.ok(html.includes('x-show="directCopyConflictOpen"') && html.includes('覆盖替换（仅替换重叠星期）'), '应包含按需冲突确认框与精准扣减选项');

const bulkStart = html.indexOf('<!-- 瘦身统一勾选弹窗');
const bulkEnd = html.indexOf('<!-- 批量选择操作栏：', bulkStart);
assert.ok(bulkStart > 0 && bulkEnd > bulkStart, '缺少瘦身统一勾选弹窗');
const bulkHtml = html.slice(bulkStart, bulkEnd);
assert.ok(bulkHtml.includes('class="modal-sheet bulk-copy-sheet"'), '应沿用 .bulk-copy-sheet');
assert.ok(bulkHtml.includes('style="z-index:67;"'), 'bulkCopyOpen z-index 应保持 67');
assert.ok(bulkHtml.includes('x-cloak'), 'bulkCopyOpen backdrop 必须带 x-cloak');
assert.ok(bulkHtml.includes('原样保留每条时段的星期'), '副标题应明示原样保留星期');
assert.ok(bulkHtml.includes('formatDaysBadge(slot.daysOfWeek)'), '每行应展示星期徽章');
assert.ok(!bulkHtml.includes('时间槽'), '弹窗不得残留「时间槽」');

// 3. CSS 新增双课表样式位于第 1 弹作用域块之前
const dualCssPos = css.indexOf('.dual-tabs {');
const slotEditorCssPos = css.indexOf('/* 批次二第 1 弹：时段新增 / 编辑弹层专属作用域样式');
assert.ok(dualCssPos > 0 && slotEditorCssPos > dualCssPos, '双课表样式应位于 .slot-editor-sheet 作用域块之前');

// 4. VM 运行态验证
const ctx = {
  console, setTimeout, clearTimeout,
  setInterval: () => 0, clearInterval: () => {},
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
ctx.window.XuntingTransport = require(path.join(root, 'js/transport.js'));
vm.runInNewContext(js, ctx, { filename: 'app.js' });

const app = ctx.xuntingApp();
const sent = [];
const toasts = [];
app.transport = {
  async sendCommand(action, payload) {
    sent.push({ action, payload });
    return {
      written: payload.slotIds.length,
      skipped: payload.conflictPolicy === 'SKIP' ? 1 : 0,
      shrunkExistingSlots: payload.conflictPolicy === 'REPLACE' ? 1 : 0,
      deletedExistingSlots: 0
    };
  }
};
app._schedulePostWriteFallback = () => {};
app.toast = (msg) => toasts.push(msg);

(async () => {
  app.applyScheduleSnapshot({
    bootId: 'b1', rev: 1, tsMs: 1000,
    scheduleSchemaVersion: 2,
    isHolidayMode: false,
    activeScheduleTable: 'REGULAR',
    slots: [
      { id: 1, mode: 'REGULAR', startTime: '07:30', daysOfWeek: [1, 3, 5], label: '晨读', enabled: true, steps: [{ id: 101 }] },
      { id: 2, mode: 'REGULAR', startTime: '8:05', daysOfWeek: [1, 2, 4], label: '早听', enabled: true, steps: [{ id: 102 }] },
      { id: 10, mode: 'HOLIDAY', startTime: '08:05', daysOfWeek: [2, 4, 6], label: '旧假期', enabled: false, steps: [{ id: 201 }] },
      { id: 11, mode: 'HOLIDAY', startTime: '15:00', daysOfWeek: [1, 2, 3, 4, 5, 6, 7], label: '午后', enabled: true, steps: [{ id: 202 }] }
    ],
    plans: []
  }, false);

  // 无冲突单条直达复制：零弹窗直写
  await app.directCopySingleSlot(app.scheduleState.slots[0]);
  assert.equal(app.directCopyConflictOpen, false, '无冲突应零弹窗直写');
  assert.equal(sent[0].action, 'COPY_SCHEDULE_SLOTS');
  assert.deepEqual(JSON.parse(JSON.stringify(sent[0].payload)), {
    sourceTable: 'REGULAR',
    targetTable: 'HOLIDAY',
    slotIds: [1],
    strategy: 'MERGE',
    conflictPolicy: 'SKIP',
    scheduleSchemaVersion: 2
  });

  // 含已停用目标时段的冲突单条直达复制：弹出按需确认框，精确重叠星期 [2, 4]
  sent.length = 0;
  await app.directCopySingleSlot(app.scheduleState.slots[1]);
  assert.equal(app.directCopyConflictOpen, true, '已停用目标时段仍须触发冲突确认');
  assert.deepEqual(JSON.parse(JSON.stringify(app.directCopyPrecheck.conflicts[0].allOverlapDays)), [2, 4]);
  assert.equal(
    app.formatConflictLineV2('HOLIDAY', app.directCopyPrecheck.conflicts[0]),
    '08:05 与假期课表在周二、四重叠'
  );
  assert.equal(sent.length, 0);

  // 选择精准扣减覆盖替换
  await app.confirmDirectCopyConflict('REPLACE');
  assert.equal(app.directCopyConflictOpen, false);
  assert.equal(sent[0].payload.conflictPolicy, 'REPLACE');
  assert.equal(sent[0].payload.scheduleSchemaVersion, 2);
  assert.ok(toasts[toasts.length - 1].includes('缩减旧时段 1 条'));

  // 瘦身勾选弹窗：默认全选，无源/目标选择逻辑，空表轻提示不弹空窗
  app.openCopyModeFromCurrent();
  assert.equal(app.bulkCopyOpen, true);
  assert.equal(app.bulkCopyTitle, '复制到假期');
  assert.equal(app.bulkAllSourceSelected(), true);
  assert.equal(app.bulkShowConflictBlock(), true);
  app.closeBulkCopyDialog();

  app.scheduleState.slots = [{ id: 1, mode: 'REGULAR', startTime: '07:30', daysOfWeek: [1, 2, 3, 4, 5], label: '晨读', enabled: true, steps: [] }];
  app.schedMode = 'REGULAR';
  toasts.length = 0;
  app.openCopyModeFromEmpty();
  assert.equal(app.bulkCopyOpen, false, '对方课表为空时不得弹空窗');
  assert.equal(toasts[toasts.length - 1], '假期课表暂无排课');

  console.log('PASS bulk copy v245 streamlined dual-table regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
