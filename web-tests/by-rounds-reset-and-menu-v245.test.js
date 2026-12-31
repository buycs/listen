/**
 * Web 回归测试：
 * 1. 单条时段菜单恢复为「编辑时段与步骤」与「删除此时段」；
 * 2. 版本保持 v245、SPDX 版权头、style.css 首条 [x-cloak]、全文零「切歌」；
 * 3. 弹窗内无损草稿切换（切至非原大模式预览默认第 1 集与干净参数，切回原模式完整还原，零写库）；
 * 4. 第 1/2 档显示「保存后将从第 1 遍重新计次」，第 3 档仅调目标不提示归零并预览新目标；
 * 5. 「重置本窗进度」入口、确认后发送 RESET_SLIDING_PROGRESS、弹窗不关且即时归零并区分 Toast 文案。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const webRoot = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(webRoot, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(webRoot, 'css/style.css'), 'utf8');
const js = fs.readFileSync(path.join(webRoot, 'js/app.js'), 'utf8');
const sw = fs.readFileSync(path.join(webRoot, 'sw.js'), 'utf8');

// 1. 单条时段菜单文案恢复断言
const menuStart = html.indexOf('<!-- 时段更多操作弹层 -->');
const menuEnd = html.indexOf('<!-- 计划库更多操作弹层', menuStart);
assert.ok(menuStart > 0 && menuEnd > menuStart, '缺少时段更多操作弹层');
const menuHtml = html.slice(menuStart, menuEnd);
assert.ok(menuHtml.includes('<div class="r-t">编辑时段与步骤</div>'), '时段菜单应恢复为「编辑时段与步骤」');
assert.ok(menuHtml.includes('>删除此时段</div>'), '时段菜单应恢复为「删除此时段」');
assert.ok(!menuHtml.includes('<div class="r-t">编辑</div>'), '时段菜单不应简写为「编辑」');

// 2. 版本、版权头、首条 [x-cloak]、禁词校验
assert.ok(html.includes('js/app.js?v=245') && sw.includes("xunting-shell-v245") && js.includes("webShellVersion: 'v245'"), 'Web 版本应保持 v245');
const cssNoLead = css.replace(/^\uFEFF/, '').replace(/^\s*(?:\/\*[\s\S]*?\*\/\s*)*/, '');
assert.ok(cssNoLead.startsWith('[x-cloak] { display: none !important; }'), 'style.css 首条规则必须为 [x-cloak]');
assert.ok(!html.includes('切歌') && !js.includes('切歌'), 'Web 文案/代码严禁出现「切歌」');
assert.ok(html.includes('保存后将从第 1 遍重新计次'), 'index.html 缺少 BY_ROUNDS 重置轻提示');
assert.ok(html.includes('resetSlidingWindowProgressDraft()'), 'index.html 缺少「重置本窗进度」入口');
assert.ok(css.includes('.plan-editor-sheet .pe-reset-inline'), 'style.css 缺少 .pe-reset-inline 样式');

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

(async () => {
  const app = ctx.xuntingApp();
  const sent = [];
  const toasts = [];
  let confirmReq = null;
  app.toast = (m) => toasts.push(m);
  app._schedulePostWriteFallback = () => {};
  app.openConfirmDialog = (cfg) => { confirmReq = cfg; };
  app.cmd = async (name, payload) => {
    sent.push({ name, payload });
    app.lastCmdError = null;
    return { ok: true };
  };

  const slidingPlan = {
    id: 42,
    name: '精听滑窗',
    sourceUri: 'english/l1',
    playMode: 'SLIDING_WINDOW',
    windowAdvance: 'BY_ROUNDS',
    windowSize: 4,
    stepSize: 2,
    cursorIndex: 4,
    positionMs: 32000,
    windowPlayedDays: 0,
    advanceEveryNDays: 1,
    targetRounds: 3,
    currentRound: 2,
    trackIndexInWindow: 1,
    windowCursorIndex: 4,
    trackCount: 10,
    totalTrackCount: 10,
    modeParamsJson: '{"targetRounds":3,"resumeRewindSec":15,"resumeEnabled":true}'
  };
  app.scheduleState = { plans: [{ ...slidingPlan }], slots: [] };

  // 无损草稿切换：滑窗 -> 随机（干净默认） -> 切回滑窗（完整还原原参数与起始集数），期间零写库
  app.openPlanEditor(slidingPlan, 0);
  assert.equal(app.planEditDraft.cursorInput, 5);
  assert.equal(app.planEditDraft.windowSize, 4);
  assert.equal(app.planEditDraft.windowAdvance, 'BY_ROUNDS');
  assert.equal(app.planEditorWillResetSliding(), false);
  assert.equal(app.planEditorRoundsSubtitle(), '第 3/3 遍 · 跨天不清零');
  assert.equal(app.planEditorCanResetWindow(), true);

  // 第 3 档：仅调 targetRounds 3 -> 4，不提示归零，直接预览 第 3/4 遍
  app.planEditDraft.targetRounds = 4;
  assert.equal(app.planEditorWillResetSliding(), false);
  assert.equal(app.planEditorRoundsSubtitle(), '第 3/4 遍 · 跨天不清零');

  // 切到 SHUFFLE 再切回 SLIDING_WINDOW
  app.selectPlanEditorMode('SHUFFLE');
  assert.equal(app.planEditDraft.cursorInput, 1, '切至非原大模式应展示默认第 1 集');
  assert.equal(app.planEditDraft.windowSize, 3, '切至非原大模式应展示干净默认窗口大小');
  app.selectPlanEditorMode('SLIDING_WINDOW');
  assert.equal(app.planEditDraft.cursorInput, 5, '切回原模式应完整还原原起始集数');
  assert.equal(app.planEditDraft.windowSize, 4, '切回原模式应完整还原原窗口大小');
  assert.equal(app.planEditDraft.targetRounds, 4, '切回原模式应完整还原草稿目标遍数');
  assert.equal(sent.length, 0, '弹窗内切换模式绝不得发送写库命令');

  // 第 2 档：切换推进方式 -> 触发重置提示且预览 第 1 遍
  app.selectPlanWindowAdvance('DAILY');
  assert.equal(app.planEditorWillResetSliding(), true);
  assert.equal(app.planEditorCanResetWindow(), false);
  app.selectPlanWindowAdvance('BY_ROUNDS');
  assert.equal(app.planEditorWillResetSliding(), false);

  // 重置本窗进度（BY_ROUNDS）：发 RESET_SLIDING_PROGRESS、不关弹窗、立刻归零、提示第 1 遍
  await app.resetSlidingWindowProgressDraft();
  assert.ok(confirmReq && confirmReq.title === '重置本窗进度', '应先弹二次确认框');
  await confirmReq.onConfirm();
  assert.equal(sent.length, 1);
  assert.equal(sent[0].name, 'RESET_SLIDING_PROGRESS');
  assert.equal(sent[0].payload.planId, 42);
  assert.equal(app.planEditOpen, true, '重置本窗进度不应关闭编辑弹窗');
  assert.equal(app.planEditDraft.currentRound, 0);
  assert.equal(app.planEditDraft.trackIndexInWindow, 0);
  assert.equal(app.planEditorRoundsSubtitle(), '第 1/4 遍 · 跨天不清零');
  assert.equal(toasts[toasts.length - 1], '已重置本窗进度，将从第 1 遍重头播放');

  // 重置本窗进度（DAILY）：提示第 1 天
  const dailyPlan = { ...slidingPlan, id: 43, windowAdvance: 'DAILY', windowPlayedDays: 2 };
  app.scheduleState.plans.push(dailyPlan);
  app.openPlanEditor(dailyPlan, 0);
  await app.resetSlidingWindowProgressDraft();
  await confirmReq.onConfirm();
  assert.equal(app.planEditDraft.windowPlayedDays, 0);
  assert.equal(toasts[toasts.length - 1], '已重置本窗进度，将从第 1 天重头计次');

  console.log('PASS by-rounds-reset-and-menu-v245');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
