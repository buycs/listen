/**
 * 批次二第 2 弹收口：Web 添加 / 编辑步骤（步骤播放方式）弹层回归测试
 * 1. 版本锁定 v234，顶栏副标回归「放什么 · 放多久 · 怎么放」；
 * 2. 恢复 1./2./3. 三段强分区、去掉多余独立「播放预览」行、角色药丸去掉多余勾选、预览卡片恢复 1px 细描边；
 * 3. 编辑态真解绑：开放切计划药丸并实时刷新预览，保存真实持久化新 planId；
 * 4. CSS 严格限定在 .step-editor-sheet 作用域内；保留 z-index:68 与 x-cloak。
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

// 1. 版本锁定 v234 与原型骨架红线检查
assert.ok(html.includes('js/app.js?v=245') && sw.includes('xunting-shell-v245') && js.includes("webShellVersion: 'v245'"));

const stepStart = html.indexOf('<!-- 编辑播放步骤弹窗');
const stepEnd = html.indexOf('<!-- ', stepStart + 10);
assert.ok(stepStart > 0 && stepEnd > stepStart, '缺少编辑播放步骤弹窗区块');
const stepHtml = html.slice(stepStart, stepEnd);

assert.ok(stepHtml.includes('class="modal-sheet tall step-editor-sheet"'), '步骤弹层应使用 .step-editor-sheet');
assert.ok(stepHtml.includes('style="z-index:68;"'), 'stepEditOpen z-index 必须保持 68');
assert.ok(stepHtml.includes('x-cloak'), 'stepEditOpen backdrop 必须保留 x-cloak');
assert.ok(!stepHtml.includes('step-flat-card'), '不得残留描边卡片盒 .step-flat-card');
assert.ok(!stepHtml.includes('segmented-3plus2'), '停播条件不得再用等宽灰砖 .segmented-3plus2');
assert.ok(!stepHtml.includes('class="seg"'), '倍速应合并回原型单行，不得残留 .seg 分段条');
assert.ok(!stepHtml.includes('<select'), '步骤弹层不应残留原生 <select>');
assert.ok(!stepHtml.includes('type="number"'), '步骤弹层不应残留裸数字 <input type="number">');
assert.ok(!stepHtml.includes('type="range"'), '步骤弹层不应残留原生 <input type="range">');
assert.ok(!stepHtml.includes('<details'), '步骤弹层不应残留原生 <details>');
assert.ok(!stepHtml.includes('<summary'), '步骤弹层不应残留原生 <summary>');
assert.ok(!stepHtml.includes('点击数字也可'), '不应残留啰嗦提示语「点击数字也可…」');
assert.ok(!stepHtml.includes('可选，防止单步播太久'), '不应残留啰嗦提示语「可选，防止单步播太久」');
assert.ok(!stepHtml.includes('时间槽'), '步骤弹层不得残留「时间槽」黑话');
assert.ok(stepHtml.includes('class="sh-sub">放什么 · 放多久 · 怎么放</div>'), '顶栏副标应回归「放什么 · 放多久 · 怎么放」');
assert.ok(stepHtml.includes('1. 选择计划'), '应显示一级分区「1. 选择计划」');
assert.ok(stepHtml.includes('2. 结束条件（互斥）'), '应显示一级分区「2. 结束条件（互斥）」');
assert.ok(stepHtml.includes('3. 倍速与预览'), '应显示一级分区「3. 倍速与预览」');
assert.ok(stepHtml.includes('听众角色（可多选）'), '多孩角色子标应为「听众角色（可多选）」');
assert.ok(!stepHtml.includes('x-if="!stepEditDraft.id"'), '编辑态不应隐藏 1. 选择计划药丸区');
assert.ok(stepHtml.includes('x-show="!stepEditDraft.id" @click="startNewPlanFromStepModal()"'), '仅 + 新建计划药丸在新增态显示');
assert.ok(!stepHtml.includes('i-check'), '角色药丸选中应去掉多余勾选图标');
assert.ok(!stepHtml.includes('播放预览'), '不应再单独渲染「播放预览」小标题行');
assert.ok(!stepHtml.includes('step-preview-head'), '应清理独立的 .step-preview-head');
assert.ok(stepHtml.includes('class="chips"') && stepHtml.includes('class="chip"'), '应使用原型流式轻药丸 .chips/.chip');
assert.ok(!stepHtml.includes('stepEditPlanHint'), '1. 选择计划药丸下方不应渲染冗余计划摘要行');
assert.ok(!stepHtml.includes('一起听时按设备实际时长'), '听众角色药丸下方不应渲染冗余说明文案');
assert.ok(stepHtml.includes('step-add-plan-chip') && stepHtml.includes('新建计划'), '新增态计划药丸末尾应带轻量 + 新建计划药丸');
assert.ok(stepHtml.includes('class="kv-row"') && stepHtml.includes('步骤倍速覆盖'), '应使用无框白底直排 .kv-row 与「步骤倍速覆盖」');
assert.ok(stepHtml.includes('<span>逗号分隔</span>') && !stepHtml.includes('逗号分隔，如 0.85, 1.0'), '阶梯变速左侧二级说明应精简为「逗号分隔」');
assert.ok(stepHtml.includes('placeholder="如 0.85, 1.0, 1.1"'), '阶梯变速输入框应保留 placeholder「如 0.85, 1.0, 1.1」');
assert.ok(stepHtml.includes('>取消<') && stepHtml.includes("'保存步骤'") && stepHtml.includes("'添加步骤'"), '底栏应为 Demo 等宽双按钮');
assert.ok(stepHtml.includes('stepStepGapSec(-0.5)') && stepHtml.includes('stepStepGapSec(0.5)'), '跟读停顿应为 0.5 秒步进');
assert.ok(stepHtml.includes('stepStepSpeed(-0.05)') && stepHtml.includes('stepStepSpeed(0.05)'), '倍速应为 0.05 步进');

// 2. CSS 作用域隔离与三档层级/细描边预览卡核验
const cssStart = css.indexOf('/* 批次二第 2 弹收口：添加 / 编辑步骤弹层专属作用域样式');
const cssEnd = css.indexOf('/* 批次二第 1 弹：时段新增 / 编辑弹层专属作用域样式', cssStart);
assert.ok(cssStart > 0 && cssEnd > cssStart, 'style.css 缺少 .step-editor-sheet 作用域样式块或位置不对');
const scopedCss = css.slice(cssStart, cssEnd);
assert.ok(scopedCss.includes('border: 1px solid var(--line);') && scopedCss.includes('.preview-list'), '预览底块应保留极细 1px 浅暖描边');
assert.ok(scopedCss.includes('font-size: 13px;') && scopedCss.includes('color: var(--ink-2);'), '一级分区标题应为 13px 中深暖灰');
assert.ok(scopedCss.includes('font-size: 15px;') && scopedCss.includes('color: var(--ink);'), '配置行名应为 15px 深黑加粗');
assert.ok(!scopedCss.includes('border-top: 1px solid var(--line);'), '正文区不应残留多余横贯分隔线');
assert.ok(/\.step-editor-sheet\s+\.chips\s*\{[^}]*gap:\s*7px;/.test(scopedCss), '.step-editor-sheet .chips 间距应收至 7px');
assert.ok(/\.step-editor-sheet\s+\.chip\s*\{[^}]*padding:\s*0 11px;/.test(scopedCss), '.step-editor-sheet .chip 左右内边距应收至 11px');
assert.ok(/\.step-editor-sheet\s+\.chip\s*\{[^}]*font-size:\s*13px;/.test(scopedCss), '.step-editor-sheet .chip 字号应调为 13px');
assert.ok(/\.step-editor-sheet\s+\.chip\s*\{[^}]*white-space:\s*nowrap;/.test(scopedCss), '.step-editor-sheet .chip 应保持 white-space: nowrap');
assert.ok(/\.step-editor-sheet\s+\.step-speeds-row\s*\{[^}]*flex-direction:\s*row;/.test(scopedCss) && !/\.step-editor-sheet\s+\.step-speeds-row\s*\{[^}]*flex-direction:\s*column;/.test(scopedCss), '阶梯变速行应改为单行左右排布');
assert.ok(/\.step-editor-sheet\s+\.step-text-in\s*\{[^}]*width:\s*160px;/.test(scopedCss) && /\.step-editor-sheet\s+\.step-text-in\s*\{[^}]*height:\s*36px;/.test(scopedCss), '阶梯变速输入框应宽 160px、高 36px 与步进器对齐');
const selectors = [...scopedCss.matchAll(/([^{}]+)\{/g)]
  .map((m) => m[1].replace(/\/\*[\s\S]*?\*\//g, '').trim())
  .filter(Boolean);
assert.ok(selectors.length >= 8, '步骤弹层作用域样式规则数量异常');
selectors.forEach((sel) => {
  sel.split(',').forEach((part) => {
    assert.ok(part.trim().startsWith('.step-editor-sheet'), `样式选择器必须限定在 .step-editor-sheet 内：${part}`);
  });
});

// 3. VM 运行态行为验证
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
app.cmd = async (name, payload) => {
  sent.push({ name, payload });
  app.lastCmdError = null;
  if (name === 'PREVIEW_STEP') {
    return { totalCount: 3, totalWallMs: 600000, items: [{ title: '第1集', durationMs: 200000 }] };
  }
  return { ok: true, stepId: 99 };
};
app.$nextTick = () => {};
app.$refs = {};
app._schedulePostWriteFallback = () => {};
app.toast = () => {};
app.scheduleStepPreview = () => {};

(async () => {
  app.scheduleState.plans = [
    { id: 11, name: '牛津树一级', playMode: 'SEQ_RESUME', trackCount: 20, cursorIndex: 2 },
    { id: 12, name: '章节书', playMode: 'SLIDING_WINDOW', trackCount: 15, windowSize: 3, stepSize: 1 }
  ];
  app.scheduleState.slots = [
    { id: 5, mode: 'REGULAR', startTime: '18:00', daysOfWeek: [1, 2, 3, 4, 5], steps: [] }
  ];
  app.status.roles = [
    { id: 'r1', name: '大宝', colorHex: '#3B6E8C' },
    { id: 'r2', name: '二宝', colorHex: '#8C4B6E' }
  ];

  // 新增态初始化与切换计划
  app.addStep({ id: 5 });
  assert.equal(app.stepEditOpen, true);
  assert.equal(app.stepAdvancedOpen, false);
  assert.equal(app.stepEditDraft.planId, 11);
  app.onStepPlanChange('12');
  assert.equal(app.stepEditDraft.planId, 12);

  // 5 种停播条件数值步进、边界夹紧与切类型记忆
  app.stepEditDraft.stopType = 'BY_DURATION';
  assert.equal(app.stepEditStopNumDisplay(), '20');
  assert.equal(app.stepEditStopUnitFull(), '分钟');
  app.stepStepStopValue(1);
  assert.equal(app.stepEditStopNumDisplay(), '25');
  app.stepEditDraft.softMinutes = '1';
  app.stepStepStopValue(-1);
  assert.equal(app.stepEditStopNumDisplay(), '1');
  app.stepEditDraft.softMinutes = '599';
  app.stepStepStopValue(1);
  assert.equal(app.stepEditStopNumDisplay(), '600');

  app.stepEditDraft.stopType = 'BY_ROUNDS';
  assert.equal(app.stepEditStopNumDisplay(), '1');
  app.stepStepStopValue(1);
  assert.equal(app.stepEditStopNumDisplay(), '2');
  app.stepEditDraft.stopType = 'BY_DURATION';
  assert.equal(app.stepEditStopNumDisplay(), '600', '切换停播类型应保留原填写数值');

  app.stepEditDraft.stopType = 'BY_PER_TRACK';
  assert.equal(app.stepEditStopUnitFull(), '遍/首');
  app.stepStepStopValue(1);
  assert.equal(app.stepEditStopNumDisplay(), '2');

  app.stepEditDraft.stopType = 'BY_TOTAL_PLAYS';
  app.stepStepStopValue(-1);
  assert.equal(app.stepEditStopNumDisplay(), '9');

  // 时长上限步进与回退「不限」
  app.stepEditDraft.stopType = 'BY_ROUNDS';
  assert.equal(app.stepEditMaxDurationDisplay(), '不限');
  app.stepStepMaxDuration(5);
  assert.equal(app.stepEditMaxDurationDisplay(), '5分');
  app.stepStepMaxDuration(-5);
  assert.equal(app.stepEditMaxDurationDisplay(), '不限');
  app.stepStepMaxDuration(5);
  app.stepStepMaxDuration(5);
  assert.equal(app.stepEditDraft.maxDuration, '10');

  // 倍速合并单行：1.00x -> null（跟随默认），调离 -> 自定义生效
  app.stepEditDraft.speed = 1.0;
  assert.equal(app.stepEditSpeed(), null);
  app.stepStepSpeed(0.05);
  assert.equal(app.stepEditDraft.speed, 1.05);
  assert.equal(app.stepEditSpeed(), 1.05);
  assert.equal(app.stepEditDraft.followFolderSpeed, false);
  app.stepStepSpeed(-0.05);
  assert.equal(app.stepEditDraft.speed, 1.0);
  assert.equal(app.stepEditSpeed(), null);
  assert.equal(app.stepEditDraft.followFolderSpeed, true);
  app.stepEditDraft.speed = 0.5;
  app.stepStepSpeed(-0.05);
  assert.equal(app.stepEditDraft.speed, 0.5);
  app.stepEditDraft.speed = 2.0;
  app.stepStepSpeed(0.05);
  assert.equal(app.stepEditDraft.speed, 2.0);
  app.openStepSpeedWheel();
  assert.equal(app.wheelOpen, true);
  app.wheelOnConfirm(125);
  assert.equal(app.stepEditDraft.speed, 1.25);
  assert.equal(app.stepEditSpeed(), 1.25);

  // 跟读停顿 0.5 秒步进与 gapMs 换算
  assert.equal(app.stepEditGapDisplay(), '不停顿');
  app.stepStepGapSec(0.5);
  assert.equal(app.stepEditGapDisplay(), '0.5秒');
  app.stepStepGapSec(0.5);
  app.stepStepGapSec(0.5);
  assert.equal(app.stepEditGapDisplay(), '1.5秒');
  assert.equal(app.stepEditDraft.gapMsText, '1.5');
  assert.equal(app.stepEditAdvancedSummary(), '停顿 1.5 秒');
  app.stepEditDraft.stepSpeedsText = '0.85, 1.0';
  assert.equal(app.stepEditAdvancedSummary(), '阶梯变速 · 停顿 1.5 秒');

  // 多孩角色多选与新增保存 payload 校验
  app.toggleStepEditRole('r1');
  app.toggleStepEditRole('r2');
  sent.length = 0;
  await app.saveStepEdit();
  assert.equal(sent.length, 1);
  assert.equal(sent[0].name, 'UPSERT_STEP');
  assert.equal(sent[0].payload.id, undefined);
  assert.equal(sent[0].payload.planId, 12);
  assert.equal(sent[0].payload.stopType, 'BY_ROUNDS');
  assert.equal(sent[0].payload.repeatCount, 2);
  assert.equal(sent[0].payload.maxDurationMin, 10);
  assert.equal(sent[0].payload.speed, 1.25);
  assert.equal(sent[0].payload.enabled, true);
  assert.deepEqual(JSON.parse(sent[0].payload.modeParamsJson), { stepSpeeds: [0.85, 1], gapMs: 1500 });
  assert.deepEqual(Array.from(sent[0].payload.roleIds), ['r1', 'r2']);
  assert.equal(app.stepEditOpen, false);

  // 编辑态打开：切换计划立即刷新预览，保存真实持久化新 planId；倍速 1.00x 保存为 null，时长类 maxDurationMin 为 null，跟读停顿归零
  app.openStepEditor({
    id: 77,
    slotId: 5,
    planId: 11,
    stopType: 'BY_DURATION_HARD',
    durationLimitMin: 15,
    maxDurationMin: 20,
    speed: 1.0,
    enabled: false,
    modeParamsJson: JSON.stringify({ gapMs: 2500 }),
    roleIds: ['r2']
  }, 5);
  assert.equal(app.stepEditStopNumDisplay(), '15');
  assert.equal(app.stepEditValueLabel(), '目标时长');
  assert.equal(app.stepEditGapDisplay(), '2.5秒');
  assert.equal(app.stepEditSpeed(), null);
  let previewScheduled = 0;
  app.scheduleStepPreview = () => { previewScheduled += 1; };
  sent.length = 0;
  app.onStepPlanChange('12');
  assert.equal(app.stepEditDraft.planId, 12, '编辑态切换计划应更新 draft.planId');
  assert.equal(previewScheduled, 1, '编辑态切换计划应立即触发预览刷新');
  await app.refreshStepPreview();
  const previewCmd = sent.find((c) => c.name === 'PREVIEW_STEP');
  assert.ok(previewCmd && previewCmd.payload.planId === 12, '预览请求应携带切换后的新 planId');
  app.openStepGapWheel();
  app.wheelOnConfirm(0);
  assert.equal(app.stepEditGapDisplay(), '不停顿');

  sent.length = 0;
  await app.saveStepEdit();
  assert.equal(sent[0].payload.id, 77);
  assert.equal(sent[0].payload.planId, 12, '编辑态保存应真实持久化新 planId');
  assert.equal(sent[0].payload.speed, null);
  assert.equal(sent[0].payload.maxDurationMin, null);
  assert.equal(sent[0].payload.enabled, false);
  assert.equal(sent[0].payload.modeParamsJson, null);
  assert.deepEqual(Array.from(sent[0].payload.roleIds), ['r2']);

  console.log('step-editor-batch2-v234 PASS');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
