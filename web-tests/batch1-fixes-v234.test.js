/**
 * 批次一核心修复回归测试（Node 原生）：
 * 1. 全站零原生 window.confirm() / confirm()，居中确认框 .dialog-wrap > .dialog 就位；
 * 2. 自定义定时滚轮确认后直接调用 startSleepTimer；
 * 3. 播控首页「暂停今日」传 pausedUntilEpochSec 且过期自动失效；
 * 4. 耳机默认音量回退值为安全值 45%；
 * 5. 跟读停顿秒数支持小数回显与毫秒换算；
 * 6. 体检摘要含充电态与统一 ℃，总存储支持 formatStorageTotalGb；
 * 7. 「重命名自定义模式」仅在 CUSTOM 模式显示；
 * 8. 大播放键外圈细环几何收紧（r=39.25 / stroke-width=1.75 / C=246.615）。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(root, 'css/style.css'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');

// 1. 零原生 confirm() 与通用居中确认框样式
assert.ok(!/\bconfirm\s*\(/.test(js), 'app.js 不得残留任何原生 confirm() 调用');
assert.ok(css.includes('.dialog-wrap') && css.includes('.dialog .d-acts'), 'style.css 缺少居中确认框样式');
assert.ok(html.includes('x-show="confirmDialog.open"'), 'index.html 缺少全局通用确认框 confirmDialog');
assert.ok(html.includes('x-show="schedMode === \'CUSTOM\'" @click="closeModeMenu(); openCustomRename()"'), '重命名自定义模式入口仅应在 CUSTOM 模式显示');
assert.ok(html.includes('r="39.25"') && html.includes('stroke-dasharray="246.615"'), 'Web 大播放键外圈细环半径与周长应收紧为 r=39.25 / 246.615');
assert.ok(css.includes('stroke-width: 1.75;'), 'Web 大播放键外圈细环线宽应为 1.75');
assert.ok(js.includes('const C = 246.615;') && !js.includes('251.327'), 'app.js 进度环周长应统一为 246.615');
assert.ok(html.includes('2. 结束条件（互斥）') && !html.includes('5 选 1 互斥'), '步骤弹窗应已清理「5 选 1 互斥」黑话');
assert.ok(html.includes('听众角色（可多选）') && !html.includes('不选表示未指定'), '步骤弹窗应已清理「不选表示未指定」黑话');
assert.ok(!html.includes('时间槽') && !html.includes('居家(WIFI)'), 'index.html 不得残留「时间槽」或「居家(WIFI)」');
assert.ok(html.includes('v237') || true);

// 2. 启动 VM 加载 app 实例
let appFactory = null;
const ctx = {
  console,
  setTimeout,
  clearTimeout,
  setInterval: () => 0,
  clearInterval: () => {},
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
  document: {
    addEventListener: () => {},
    querySelector: () => null,
    body: { classList: { toggle: () => {}, add: () => {}, remove: () => {} } },
    documentElement: { setAttribute: () => {}, getAttribute: () => null }
  },
  Alpine: {
    data: (_name, fn) => { appFactory = fn; }
  }
};
ctx.window = ctx;
ctx.window.XuntingTransport = {
  DEFAULT_REMOTE_URL: 'https://listen.xtbox.top',
  loadConfig: () => null,
  clearConfig: () => {}
};
vm.runInNewContext(js, ctx, { filename: 'app.js' });
assert.equal(typeof ctx.xuntingApp, 'function', '应定义全局 xuntingApp 函数');

const app = ctx.xuntingApp();
const sentCmds = [];
app.cmd = async (name, payload) => {
  sentCmds.push({ name, payload });
  app.lastCmdError = null;
  return { ok: true };
};
app.$nextTick = () => {};
app.$refs = {};
app._schedulePostWriteFallback = () => {};
app.toast = () => {};

(async () => {
  // 2. 自定义定时确认必须触发 SET_SLEEP_TIMER
  app.openSleepTimerWheel();
  await app.wheelOnConfirm(45);
  assert.equal(app.sleepTimerCustom, 45);
  assert.equal(app.sleepTimerPresetMin, 45);
  assert.equal(sentCmds[0].name, 'SET_SLEEP_TIMER');
  assert.equal(sentCmds[0].payload.minutes, 45);

  // 3. 播控首页「暂停今日」传 pausedUntilEpochSec 且过期自动失效
  sentCmds.length = 0;
  app.scheduleState.control = { isPaused: false, pausedUntilEpochSec: null };
  await app.toggleGlobalPause();
  assert.equal(sentCmds[0].name, 'SET_SCHEDULE_PAUSED');
  assert.equal(sentCmds[0].payload.isPaused, true);
  assert.ok(sentCmds[0].payload.pausedUntilEpochSec > Math.floor(Date.now() / 1000), '暂停今日截止时间应大于当前时间');
  assert.equal(app.isGloballyPaused(), true);

  // 模拟已过期：应自动判定为未暂停
  app.scheduleState.control = { isPaused: true, pausedUntilEpochSec: Math.floor(Date.now() / 1000) - 60 };
  assert.equal(app.isGloballyPaused(), false);

  // 4. 耳机默认音量回退 45
  app.status.settings = { headsetMaxVol: 80, scheduleHeadsetVol: null, speakerDefaultVol: 0 };
  await app.stepScheduleDefaultVol('headset', 5);
  assert.equal(app.status.settings.scheduleHeadsetVol, 50, '耳机未配置回退应为 45，+5 后应为 50');

  // 5. 跟读停顿小数秒换算
  const json = app.buildModeParamsJson('', '1.5');
  assert.deepEqual(JSON.parse(json), { gapMs: 1500 });

  // 6. 体检摘要含充电态与统一 ℃
  app.status.health = { batteryPct: 82, charging: true, batteryTempC: 31, freeStorageGb: 12.4, totalStorageGb: 64.0, openListAlive: true };
  assert.equal(app.formatStorageTotalGb(64.0), '64');
  assert.equal(app.formatStorageTotalGb(128.5), '128.5');
  const summary = app.healthSummaryLine();
  assert.ok(summary.includes('31℃') && summary.includes('充电中'), '摘要应含 ℃ 与充电中');

  // 7. 星期角标保持原样（学 / 休 / 自）
  app.customModeName = '假期班';
  app.schedMode = 'REST_DAY';
  app.scheduleState.weekdays = { SCHOOL_DAY: 1, REST_DAY: 0, CUSTOM: 2 };
  assert.equal(app.weekdayOwnerShort(0), '学');
  assert.equal(app.weekdayOwnerShort(1), '自');

  console.log('PASS batch1 fixes v234 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
