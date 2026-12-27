/**
 * Web 滑窗并发/触底/只读已播天数/窗内归属校验回归测试（v238）
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '..');
const assetsRoot = path.resolve(root, '../android-app/app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(root, 'css/style.css'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');

// 1. 三处版本同步递增至 v238 且镜像一致
assert.ok(html.includes('css/style.css?v=240') && html.includes('js/app.js?v=240'), 'index.html 未递增至 v238');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v240';") && sw.includes('./js/app.js?v=240'), 'sw.js 未递增至 v238');
assert.ok(js.includes("webShellVersion: 'v240'"), 'app.js webShellVersion 未递增至 v238');
['index.html', 'sw.js', 'css/style.css', 'js/app.js'].forEach((rel) => {
  assert.equal(
    fs.readFileSync(path.join(assetsRoot, rel), 'utf8'),
    fs.readFileSync(path.join(root, rel), 'utf8'),
    `assets/web/${rel} 与 web-console/${rel} 未同步一致`
  );
});

// 2. HTML 只读「本窗已播天数」、重新计天提示与上界禁用
assert.ok(html.includes('本窗已播天数'), 'index.html 缺少只读本窗已播天数文案');
assert.ok(html.includes('planEditorPlayedDaysText()'), 'index.html 缺少 planEditorPlayedDaysText()');
assert.ok(html.includes('调整后当前窗口将重新计天'), 'index.html 缺少重新计天提示');
assert.ok(!html.includes("stepPlanNumber('windowPlayedDays'"), 'index.html 不应再保留已播天数可编辑步进器');
assert.ok(html.includes('planEditorMaxCursor()'), 'index.html 起始集数应使用 planEditorMaxCursor()');
assert.ok(html.includes("(Number(p.cursorIndex) || 0) + 1 >= planTotalCount(p)"), '计划库下一集按钮缺少上界禁用');
assert.ok(css.includes('.plan-editor-sheet .pe-ro-val') && css.includes('.plan-editor-sheet .pe-inline-hint'), 'style.css 缺少只读行/提示样式');

// 3. VM 行为测试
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
app.todayIso = () => '2026-12-26';
const sent = [];
app.cmd = async (name, payload) => {
  sent.push({ name, payload });
  app.lastCmdError = null;
  return { ok: true };
};
app._schedulePostWriteFallback = () => {};
app.toast = () => {};

(async () => {
  // 触底停留：不前移、不显示跨日待推进、保留窗内第 2 首
  const tailPlan = {
    id: 1,
    name: '触底计划',
    playMode: 'SLIDING_WINDOW',
    windowAdvance: 'DAILY',
    windowSize: 3,
    stepSize: 2,
    cursorIndex: 7,
    cursorInput: 8,
    trackCount: 10,
    totalTrackCount: 10,
    windowPlayedDays: 1,
    advanceEveryNDays: 1,
    lastPlayedDate: '2026-12-25',
    trackIndexInWindow: 1,
    windowCursorIndex: 7,
    modeParamsJson: '{"resumeEnabled":true}'
  };
  const cross = app.planCrossDay(tailPlan);
  assert.equal(cross.pending, false, '触底时不应显示跨日待推进');
  assert.equal(cross.cursor, 7);
  const preview = app.planPreview(tailPlan);
  assert.ok(!preview.includes('跨日待推进'), `触底预览不应含跨日待推进: ${preview}`);
  assert.ok(preview.includes('窗内第 2 首'), `触底预览应保留窗内第 2 首: ${preview}`);

  // windowCursorIndex 失配时隐藏旧窗口残留的窗内下标与遍数；缺省 null 向后兼容
  const mismatched = {
    ...tailPlan,
    cursorIndex: 4,
    cursorInput: 5,
    windowCursorIndex: 2,
    trackIndexInWindow: 3,
    currentRound: 2,
    windowAdvance: 'BY_ROUNDS',
    targetRounds: 3
  };
  assert.equal(app.slidingRuntimeMatchesWindow(mismatched), false);
  const mismatchedText = app.planProgressText(mismatched);
  assert.ok(!mismatchedText.includes('窗内第'), `windowCursorIndex 不匹配不应显示窗内下标: ${mismatchedText}`);
  assert.ok(mismatchedText.includes('第 1/3 遍'), `windowCursorIndex 不匹配不应显示旧遍数: ${mismatchedText}`);
  assert.equal(app.slidingRuntimeMatchesWindow({ cursorIndex: 4, windowCursorIndex: null }), true);
  assert.equal(app.slidingRuntimeMatchesWindow({ cursorIndex: 4 }), true);

  // 上界钳制：advancePlan 越界不发请求；planStepperValue 不超总数
  await app.advancePlan({ id: 2, cursorIndex: 9, trackCount: 10 }, 1);
  assert.equal(sent.length, 0, '已到末集时 advancePlan(+1) 不应发越界命令');
  assert.equal(app.planStepperValue({ cursorIndex: 15, trackCount: 10 }), '10/10');

  // 编辑器只读已播天数、重新计天提示、不回传 windowPlayedDays、保存游标上界钳制
  app.openPlanEditor(tailPlan, 0);
  assert.equal(app.planEditorMaxCursor(), 10);
  assert.equal(app.planEditorWindowWillResetDays(), false);
  assert.equal(app.planEditorPlayedDaysText(), '本窗已播 1 / 1 天');
  app.selectPlanWindowAdvance('PER_TRIGGER');
  assert.equal(app.planEditorWindowWillResetDays(), true);
  app.selectPlanWindowAdvance('DAILY');
  app.planEditDraft.cursorInput = 99;
  assert.equal(app.planEditorWindowWillResetDays(), true);
  assert.equal(app.planEditorPlayedDaysText(), '保存后 0 / 1 天');
  await app.savePlanEditor();
  assert.equal(sent.length, 1);
  assert.equal(sent[0].payload.cursorIndex, 9, 'savePlanEditor 应按总数 10 钳制 cursorIndex 为 9');
  assert.equal(Object.prototype.hasOwnProperty.call(sent[0].payload, 'windowPlayedDays'), false, 'savePlanEditor 不应回传 windowPlayedDays');

  console.log('PASS sliding-window-hardening-v238');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
