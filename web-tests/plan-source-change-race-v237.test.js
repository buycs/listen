/**
 * Web 计划卡片换目录前端竞态回归测试（v237）
 * 1. 同一 sourceUri 与 source 聚焦编辑时，保留未提交草稿（cursorInput / dayInput / windowSize）
 * 2. sourceUri 变更后，强制丢弃旧草稿并使用服务端最新重置后的游标与参数
 * 3. source 变更（如 LOCAL -> NETDISK）后，同样强制覆盖为服务端最新游标与参数
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');

// 1. 壳版本一致性校验
assert.ok(html.includes('css/style.css?v=246') && html.includes('js/app.js?v=246'), 'index.html 版本号应为 v237');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v246';"), 'sw.js CACHE_NAME 应为 xunting-shell-v246');
assert.ok(sw.includes('./js/app.js?v=246'), 'sw.js SHELL_ASSETS 应为 v237');
assert.ok(js.includes("webShellVersion: 'v246'"), 'app.js webShellVersion 应为 v237');

// 2. 构建带焦点输入框的 VM 环境
const fakeInput = {
  tagName: 'INPUT',
  isContentEditable: false,
  closest(selector) {
    return selector === '[id^="plan_card_"]' ? { id: 'plan_card_12' } : null;
  }
};

const ctx = {
  console,
  setTimeout: () => 0,
  clearTimeout: () => {},
  setInterval: () => 0,
  clearInterval: () => {},
  requestAnimationFrame: (cb) => cb(),
  Date,
  Math,
  JSON,
  Number,
  String,
  Boolean,
  Array,
  Object,
  RegExp,
  Promise,
  Error,
  Map,
  Set,
  localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  location: { protocol: 'https:', hostname: 'listen.xtbox.top', href: 'https://listen.xtbox.top/', hash: '' },
  navigator: {},
  history: { replaceState: () => {}, pushState: () => {} },
  window: null,
  addEventListener: () => {},
  matchMedia: () => ({ matches: false, addEventListener: () => {} }),
  document: {
    activeElement: fakeInput,
    addEventListener: () => {},
    querySelector: () => null,
    body: { classList: { toggle: () => {}, add: () => {}, remove: () => {} } },
    documentElement: { setAttribute: () => {}, getAttribute: () => null }
  },
  Alpine: { data: () => {} }
};
ctx.window = ctx;
ctx.window.XuntingTransport = {
  DEFAULT_REMOTE_URL: 'https://listen.xtbox.top',
  loadConfig: () => null,
  clearConfig: () => {}
};
vm.runInNewContext(js, ctx, { filename: 'app.js' });

const app = ctx.xuntingApp();
app.saveScheduleCacheThrottled = () => {};

function makeSnapshot(rev, planOverrides = {}) {
  return {
    bootId: 'boot-v237',
    rev,
    activeModeToday: 'SCHOOL_DAY',
    weekdays: { SCHOOL_DAY: 31, REST_DAY: 96, CUSTOM: 0, LONG_HOLIDAY: 127 },
    folders: [],
    slots: [],
    plans: [
      Object.assign({
        id: 12,
        name: '牛津树',
        sourceUri: 'english/oxford-3',
        source: 'LOCAL',
        cursorIndex: 4,
        ebbinghausDayIndex: 2,
        windowSize: 5,
        stepSize: 1,
        advanceEveryNDays: 1,
        oldTrackRepeat: 1,
        newTrackRepeat: 2,
        modeParamsJson: '{"dailyNew":1,"intervals":[1,2,4],"reviewRepeat":1,"newRepeat":1}'
      }, planOverrides)
    ]
  };
}

// 初始化旧快照并模拟用户在聚焦输入中修改草稿
app.applyScheduleSnapshot(makeSnapshot(1), false);
const current = app.scheduleState.plans[0];
assert.equal(current.cursorInput, 5);
assert.equal(current.dayInput, 3);
current.cursorInput = 9;
current.dayInput = 7;
current.windowSize = 8;

// 场景 1：同一目录与来源收到新快照 -> 保留草稿
app.applyScheduleSnapshot(makeSnapshot(2, {
  sourceUri: 'english/oxford-3',
  source: 'LOCAL',
  cursorIndex: 6,
  ebbinghausDayIndex: 4,
  windowSize: 4
}), true);
assert.equal(app.scheduleState.plans[0].cursorInput, 9, '同目录同来源聚焦时应保留 cursorInput 草稿');
assert.equal(app.scheduleState.plans[0].dayInput, 7, '同目录同来源聚焦时应保留 dayInput 草稿');
assert.equal(app.scheduleState.plans[0].windowSize, 8, '同目录同来源聚焦时应保留 windowSize 草稿');

// 场景 2：sourceUri 变更 -> 强制覆盖为服务端最新重置值
app.applyScheduleSnapshot(makeSnapshot(3, {
  sourceUri: 'english/oxford-4',
  source: 'LOCAL',
  cursorIndex: 0,
  ebbinghausDayIndex: 0,
  windowSize: 3
}), true);
assert.equal(app.scheduleState.plans[0].cursorInput, 1, '换目录后必须丢弃旧 cursorInput 并使用服务端重置值');
assert.equal(app.scheduleState.plans[0].dayInput, 1, '换目录后必须丢弃旧 dayInput 并使用服务端重置值');
assert.equal(app.scheduleState.plans[0].windowSize, 3, '换目录后必须丢弃旧 windowSize 并使用服务端值');

// 再次修改草稿，验证场景 3：仅 source 变更（LOCAL -> NETDISK）
app.scheduleState.plans[0].cursorInput = 11;
app.scheduleState.plans[0].dayInput = 6;
app.scheduleState.plans[0].windowSize = 9;

app.applyScheduleSnapshot(makeSnapshot(4, {
  sourceUri: 'english/oxford-4',
  source: 'NETDISK',
  cursorIndex: 0,
  ebbinghausDayIndex: 0,
  windowSize: 4
}), true);
assert.equal(app.scheduleState.plans[0].cursorInput, 1, '仅来源变更后必须丢弃旧 cursorInput');
assert.equal(app.scheduleState.plans[0].dayInput, 1, '仅来源变更后必须丢弃旧 dayInput');
assert.equal(app.scheduleState.plans[0].windowSize, 4, '仅来源变更后必须丢弃旧 windowSize');

console.log('plan-source-change-race-v237.test.js PASS');
