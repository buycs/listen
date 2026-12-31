/**
 * 批次二第 4 弹（定稿 3 步向导）：Web 跨模式复制与单时段复制弹层回归测试
 * 1. 版本锁定 v234；z-index 与 x-cloak 严格保留；零「时间槽」黑话；
 * 2. CSS 专属块位于第 3 弹配套区块之前，且所有选择器严格限定在 .copy-slot-sheet / .bulk-copy-sheet 作用域内；
 * 3. 单时段复制：规范化时间冲突判断（8:05 vs 08:05）、琥珀冲突胶囊、覆盖确认文案与 COPY_SLOT 协议透传；
 * 4. 跨模式 3 步向导：3 段进度条、3 模式单行等宽网格、第 2 步竖排单选卡且条件隐藏冲突块、第 3 步纯结果预览无单选控件、
 *    合并（无冲突/跳过/替换/追加）与覆盖（空/非空目标）结果推演与 Android 100% 一致、COPY_MODE 载荷与 Toast。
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

// 1. 版本锁定 v234
assert.ok(html.includes('js/app.js?v=244') && sw.includes('xunting-shell-v244') && js.includes("webShellVersion: 'v244'"));

// 2. 单时段复制弹层（原样保留）
const singleStart = html.indexOf('<!-- 复制单时段到 -->');
const singleEnd = html.indexOf('<!-- 清空当前模式确认（居中对话框） -->', singleStart);
assert.ok(singleStart > 0 && singleEnd > singleStart, '缺少复制单时段弹层');
const singleHtml = html.slice(singleStart, singleEnd);
assert.ok(singleHtml.includes('class="modal-sheet copy-slot-sheet"'), '单时段复制弹层应使用 .copy-slot-sheet');
assert.ok(singleHtml.includes('style="z-index:65;"'), 'copySlotTarget z-index 应保持 65');
assert.ok(singleHtml.includes('x-cloak'), 'copySlotTarget backdrop 必须带 x-cloak');
assert.ok(singleHtml.includes('copySlotSubtitle()'), '单时段复制弹层应展示副标题');
assert.ok(singleHtml.includes('cs-conflict-pill') && singleHtml.includes('同时间将覆盖'), '单时段复制弹层应提示同时间冲突覆盖胶囊');
assert.ok(!singleHtml.includes('时间槽'), '单时段复制弹层不得残留「时间槽」');

// 3. 跨模式 3 步向导 HTML 结构校验
const bulkStart = html.indexOf('<!-- 统一复制配置弹窗 -->');
const bulkEnd = html.indexOf('<!-- 批量选择操作栏：', bulkStart);
assert.ok(bulkStart > 0 && bulkEnd > bulkStart, '缺少跨模式复制弹层');
const bulkHtml = html.slice(bulkStart, bulkEnd);
assert.ok(bulkHtml.includes('class="modal-sheet bulk-copy-sheet"'), '跨模式复制弹层应使用 .bulk-copy-sheet');
assert.ok(bulkHtml.includes('style="z-index:67;"'), 'bulkCopyOpen z-index 应保持 67');
assert.ok(bulkHtml.includes('x-cloak'), 'bulkCopyOpen backdrop 必须带 x-cloak');
assert.ok(bulkHtml.includes('class="bc-progress"'), '顶栏应包含 3 段式进度条');
assert.ok(bulkHtml.includes('bulkCopyStepSubtitle()'), '副标应为单行第 X/3 步 · 源 → 目标');
assert.ok(bulkHtml.includes('class="bc-mode-grid"') && bulkHtml.includes('bulkModePillLabel(m)'), '第 1 步应使用 3 列单行等宽模式胶囊');
assert.ok(bulkHtml.includes('复制到哪个模式') && bulkHtml.includes('从哪个模式导入'), '第 1 步应兼容锁定来源/目标文案');
assert.ok(bulkHtml.includes('该模式暂无可复制时段'), '第 1 步应包含单行空态提示');
assert.ok(bulkHtml.includes('同时段冲突（') && bulkHtml.includes('x-if="bulkShowConflictBlock()"'), '第 2 步冲突块应条件展开');
assert.ok(bulkHtml.includes('保留原排课，按冲突策略合入') && bulkHtml.includes('追加到目标同时段末尾'), '第 2 步竖排单选卡文案应与 Android 一致');
assert.ok(!bulkHtml.includes('class="seg"'), '第 2 步严禁使用横向分段切换');
assert.ok(!bulkHtml.includes('时间槽'), '跨模式复制弹层不得残留「时间槽」');

// 第 3 步必须为纯结果预览，不含任何单选/输入控件
const step3Start = bulkHtml.indexOf('<!-- 第 3/3 步：纯结果预览');
const step3End = bulkHtml.indexOf('<div class="sh-f">', step3Start);
assert.ok(step3Start > 0 && step3End > step3Start, '缺少第 3 步区块');
const step3Html = bulkHtml.slice(step3Start, step3End);
assert.ok(!step3Html.includes('<input') && !step3Html.includes('<select') && !step3Html.includes('bc-radio'), '第 3 步严禁包含任何单选/切换控件');
assert.ok(step3Html.includes('bc-summary') && step3Html.includes('bc-result-list') && step3Html.includes('bc-badge'), '第 3 步应展示汇总条与紧凑结果清单');
assert.ok(step3Html.includes('共用原计划进度'), '第 3 步底部应附轻提示共用原计划进度');

// 4. CSS 作用域隔离与插入位置校验
const cssStart = css.indexOf('/* 批次二第 4 弹：跨模式复制与单时段复制弹层专属作用域样式 */');
const cssEnd = css.indexOf('/* 批次二第 3 弹配套：计划库列表瘦身', cssStart);
assert.ok(cssStart > 0 && cssEnd > cssStart, 'style.css 第 4 弹作用域块必须插入在第 3 弹配套块之前');
const scopedCss = css.slice(cssStart, cssEnd);
assert.ok(scopedCss.includes('grid-template-columns: repeat(3, minmax(0, 1fr))'), 'CSS 必须强制 3 列等分模式网格');
assert.ok(scopedCss.includes('white-space: nowrap;') && scopedCss.includes('text-overflow: ellipsis;'), '模式胶囊必须单行省略防折行');
assert.ok(scopedCss.includes('height: 78dvh;'), '3 步抽屉必须统一等高防跳动');
const selectors = [...scopedCss.matchAll(/([^{}]+)\{/g)]
  .map((m) => m[1].replace(/\/\*[\s\S]*?\*\//g, '').trim())
  .filter(Boolean);
assert.ok(selectors.length >= 20, `第 4 弹作用域样式规则数量异常：${selectors.length}`);
selectors.forEach((sel) => {
  sel.split(',').forEach((part) => {
    const trimmed = part.trim();
    assert.ok(
      trimmed.startsWith('.copy-slot-sheet') ||
      trimmed.startsWith('.bulk-copy-sheet') ||
      trimmed.startsWith('[data-theme="dark"] .copy-slot-sheet') ||
      trimmed.startsWith('[data-theme="dark"] .bulk-copy-sheet'),
      `选择器必须严格限定在 .copy-slot-sheet / .bulk-copy-sheet 作用域内：${trimmed}`
    );
  });
});

// 5. VM 运行态验证
const ctx = {
  console,
  setTimeout,
  clearTimeout,
  setInterval: () => 0,
  clearInterval: () => {},
  Date, Math, JSON, Number, String, Boolean, Array, Object, RegExp, Promise, Error, Map, Set,
  localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  location: { protocol: 'https:', hostname: 'listen.xtbox.top', href: 'https://listen.xtbox.top/', hash: '' },
  navigator: {},
  history: { replaceState: () => {}, pushState: () => {} },
  window: null,
  document: {
    addEventListener: () => {},
    querySelector: () => null,
    body: { classList: { toggle: () => {}, add: () => {}, remove: () => {} } },
    documentElement: { setAttribute: () => {}, getAttribute: () => null }
  }
};
ctx.window = ctx;
ctx.window.XuntingTransport = {
  DEFAULT_REMOTE_URL: 'https://listen.xtbox.top',
  loadConfig: () => null,
  clearConfig: () => {}
};
vm.runInNewContext(js, ctx, { filename: 'app.js' });

const app = ctx.xuntingApp();
const sent = [];
const toasts = [];
let lastConfirm = null;
app.cmd = async (name, payload) => {
  sent.push({ name, payload });
  app.lastCmdError = null;
  if (name === 'COPY_MODE') {
    return { ok: true, copiedSlots: 1, replacedSlots: 0, appendedSlots: 1, skippedSlots: 0, copiedSteps: 3 };
  }
  return { ok: true, slotId: 99 };
};
app.$nextTick = (cb) => { if (typeof cb === 'function') cb(); };
app.$refs = { bulkCopyBody: { scrollTop: 99 } };
app._schedulePostWriteFallback = () => {};
app.toast = (msg) => toasts.push(msg);
app.openConfirmDialog = (cfg) => { lastConfirm = cfg; };

(async () => {
  app.scheduleState = {
    slots: [
      { id: 1, mode: 'SCHOOL_DAY', startTime: '07:30', label: '晨读', steps: [{ id: 101 }, { id: 102 }] },
      { id: 2, mode: 'SCHOOL_DAY', startTime: '8:05', label: '上学', steps: [{ id: 103 }] },
      { id: 10, mode: 'REST_DAY', startTime: '08:05', label: '早听', steps: [{ id: 201 }, { id: 202 }] },
      { id: 11, mode: 'REST_DAY', startTime: '15:00', label: '午后', steps: [{ id: 203 }] }
    ]
  };
  app.schedMode = 'SCHOOL_DAY';

  // 单时段复制回归（规范化时间冲突判断 8:05 vs 08:05）
  app.copySlot(app.scheduleState.slots[1]);
  assert.equal(app.copySlotSubtitle(), '复制 8:05 · 上学（共 1 个步骤），共用原计划学习进度。');
  assert.equal(app.copySlotTargetHasConflict('REST_DAY'), true);
  assert.equal(app.copySlotTargetMeta('REST_DAY'), '已有 2 个时段 · 同时间将覆盖');
  await app.doCopySlot('REST_DAY');
  assert.equal(lastConfirm.title, '覆盖目标时段');
  await lastConfirm.onConfirm();
  assert.deepEqual(JSON.parse(JSON.stringify(sent[0].payload)), { slotId: 2, targetMode: 'REST_DAY', overwrite: true });
  assert.equal(toasts[toasts.length - 1], '已复制到休息日');

  // 跨模式 3 步向导流转
  app.openCopyModeFromCurrent();
  assert.equal(app.bulkCopyOpen, true);
  assert.equal(app.bulkCopyStep, 1);
  assert.equal(app.bulkCopyStepSubtitle(), '第 1/3 步 · 上学日 → 休息日');
  assert.equal(app.bulkModePillLabel('REST_DAY'), '休息日(2)');
  assert.equal(app.bulkModePillLabel('LONG_HOLIDAY'), '长假期(空)');

  // 清空选中时禁止进入第 2 步
  app.clearBulkSelectedSlots();
  assert.equal(app.canProceedBulkCopyStep1(), false);
  app.goBulkCopyStep(2);
  assert.equal(app.bulkCopyStep, 1, '未选时段时不应进入第 2 步');

  // 全选并进入第 2 步（覆盖非空目标，冲突块隐藏）
  app.selectAllBulkSourceSlots();
  app.goBulkCopyStep(2);
  assert.equal(app.bulkCopyStep, 2);
  assert.equal(app.$refs.bulkCopyBody.scrollTop, 0, '切步骤应将滚动条归零');
  assert.equal(app.bulkEffectiveStrategy(), 'OVERWRITE');
  assert.equal(app.bulkShowConflictBlock(), false);

  // 进入第 3 步：覆盖非空目标预览
  app.goBulkCopyStep(3);
  assert.equal(app.bulkCopyStepSubtitle(), '第 3/3 步 · 上学日 → 休息日');
  let plan = app.bulkCopyResultPlan();
  assert.equal(plan.summaryText, '清空「休息日」原有 2 个时段，写入 2 个');
  assert.equal(plan.summaryTone, 'danger');
  assert.equal(plan.isDestructiveOverwrite, true);
  assert.equal(app.bulkCopyConfirmLabel(), '确认覆盖 (2)');
  assert.deepEqual(JSON.parse(JSON.stringify(plan.items.map((x) => x.time))), ['07:30', '8:05']);
  assert.deepEqual(JSON.parse(JSON.stringify(plan.items.map((x) => x.badgeText))), ['写入', '写入']);

  // 返回第 2 步切换为合并 → 冲突块展开（1 处 08:05）
  app.goBulkCopyStep(2);
  app.bulkCopyManualStrategy = 'MERGE';
  assert.equal(app.bulkShowConflictBlock(), true);
  assert.deepEqual(JSON.parse(JSON.stringify(app.bulkConflictTimes())), ['08:05']);

  // 合并 - 跳过
  app.bulkCopyConflictPolicy = 'SKIP';
  plan = app.bulkCopyResultPlan();
  assert.equal(plan.summaryText, '合入「休息日」：新增 1 · 保留 2');
  assert.equal(plan.summaryTone, 'calm');
  assert.equal(plan.isDestructiveOverwrite, false);
  assert.equal(app.bulkCopyConfirmLabel(), '确认复制 (2)');
  assert.deepEqual(JSON.parse(JSON.stringify(plan.items.map((x) => x.badgeText))), ['新增', '保留', '保留']);

  // 合并 - 替换
  app.bulkCopyConflictPolicy = 'REPLACE';
  plan = app.bulkCopyResultPlan();
  assert.equal(plan.summaryText, '合入「休息日」：新增 1 · 替换 1 · 保留 1');
  assert.equal(plan.items[1].subtitle, '替换原「早听」');
  assert.equal(plan.items[1].badgeKind, 'replace');

  // 合并 - 追加步骤 + 提交 COPY_MODE
  app.bulkCopyConflictPolicy = 'APPEND_STEPS';
  plan = app.bulkCopyResultPlan();
  assert.equal(plan.summaryText, '合入「休息日」：新增 1 · 追加 1 · 保留 1');
  assert.equal(plan.items[1].subtitle, '原 2 步 + 新 1 步');
  assert.equal(plan.items[1].badgeKind, 'append');

  sent.length = 0;
  app.goBulkCopyStep(3);
  await app.submitBulkCopy();
  assert.equal(sent[0].name, 'COPY_MODE');
  assert.deepEqual(JSON.parse(JSON.stringify(sent[0].payload)), {
    sourceMode: 'SCHOOL_DAY',
    targetMode: 'REST_DAY',
    slotIds: [1, 2],
    strategy: 'MERGE',
    conflictPolicy: 'APPEND_STEPS'
  });
  assert.equal(app.bulkCopyOpen, false);
  assert.equal(app.bulkCopyStep, 1);

  // 切换空目标模式（覆盖空目标为温和态）
  app.openCopyModeFromCurrent();
  app.selectBulkCopyTarget('LONG_HOLIDAY');
  assert.equal(app.bulkTargetEmpty(), true);
  plan = app.bulkCopyResultPlan();
  assert.equal(plan.summaryText, '将写入 2 个时段到「长假期」');
  assert.equal(plan.summaryTone, 'calm');
  assert.equal(plan.isDestructiveOverwrite, false);
  assert.equal(app.bulkCopyConfirmLabel(), '确认复制 (2)');

  // 合并无冲突场景
  app.selectBulkCopyTarget('REST_DAY');
  app.clearBulkSelectedSlots();
  app.toggleBulkSlotSelected(1);
  assert.equal(app.bulkEffectiveStrategy(), 'MERGE');
  assert.equal(app.bulkShowConflictBlock(), false);
  plan = app.bulkCopyResultPlan();
  assert.equal(plan.summaryText, '合入「休息日」：新增 1 · 保留 2');

  // 导入入口（锁定目标）切换源模式
  app.schedMode = 'CUSTOM';
  app.openCopyModeFromEmpty();
  assert.equal(app.bulkCopyStep, 1);
  assert.equal(app.bulkCopyTarget, 'CUSTOM');
  assert.equal(app.bulkCopySource, 'SCHOOL_DAY');
  app.selectBulkCopySource('REST_DAY');
  assert.equal(app.bulkCopySource, 'REST_DAY');
  assert.equal(app.bulkCopyManualStrategy, '');
  assert.deepEqual(JSON.parse(JSON.stringify(app.bulkCopySlotIds)), [10, 11]);

  console.log('PASS bulk copy 3-step wizard batch2 v234 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
