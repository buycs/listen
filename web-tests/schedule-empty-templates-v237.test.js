/**
 * Web 空白页排课样板引导回归测试（保持 v238）
 * 1. 全空态展示 3 条样板并隐藏「从其他模式复制排课」入口
 * 2. 点击「套用」仅预填新建时段弹层，绝不提前发 cmd 写库
 * 3. 其他模式已有排期时自动隐藏样板并恢复复制入口；当前模式有排期时两者皆隐藏
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(root, 'css/style.css'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');

// 1. 保持 v238 版本不变
assert.ok(html.includes('css/style.css?v=244') && html.includes('js/app.js?v=244'), 'index.html 应保持 v238');
assert.ok(sw.includes("CACHE_NAME = 'xunting-shell-v244'"), 'sw.js 应保持 v238');
assert.ok(js.includes("webShellVersion: 'v244'"), 'app.js 应保持 v238');

// 2. HTML 与 CSS 契约
assert.ok(html.includes('x-show="showEmptyScheduleTemplates()"'), '排期页应挂载全空态样板区块');
assert.ok(html.includes('x-show="showEmptyCopyFromOther()"'), '排期页复制入口应仅在非全空态展示');
assert.ok(html.includes('applyScheduleTemplate(tpl)'), '样板行应绑定 applyScheduleTemplate');
assert.ok(html.includes('x-show="!!newSlotTemplateHint"'), '新建时段弹层应显示样板预填提示');
assert.ok(html.includes('showHomeTemplateGuide()'), '播控页空态应接入轻量样板引导');
assert.ok(css.includes('.tpl-guide') && css.includes('.tpl-prefill-tip'), 'CSS 应包含样板样式');

// 3. VM 行为验证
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
let cmdCalls = 0;
app.cmd = async () => {
  cmdCalls += 1;
  return { ok: true };
};

// 场景 1：全部模式均为空
app.schedMode = 'SCHOOL_DAY';
app.selectionMode = null;
app.scheduleState = { control: { schedulePaused: false }, weekdays: {}, slots: [], plans: [] };
app.status.schedulePaused = false;

const tpls = app.scheduleSlotTemplates();
assert.equal(tpls.length, 3);
assert.deepEqual(
  JSON.parse(JSON.stringify(tpls.map((t) => [t.name, t.startTime, t.endTime]))),
  [
    ['早起磨耳朵', '07:15', '07:45'],
    ['放学熏听', '17:30', '18:10'],
    ['睡前故事', '20:30', '21:00']
  ]
);
assert.equal(app.showEmptyScheduleTemplates(), true, '全空态应展示样板');
assert.equal(app.showEmptyCopyFromOther(), false, '全空态应隐藏复制入口');
assert.equal(app.showHomeTemplateGuide(), true, '首页全空未暂停应展示轻量引导');

// 场景 2：点击套用仅预填，不发写库请求
app.applyScheduleTemplate(tpls[0]);
assert.equal(app.addSlotSheetOpen, true, '点击样板应打开新建时段弹层');
assert.equal(app.newSlotTime, '07:15', '应预填开始时间');
assert.equal(app.newSlotLabel, '早起磨耳朵', '应预填时段名称');
assert.ok(app.newSlotTemplateHint.includes('07:15 - 07:45'), '应显示建议起止时间提示');
assert.equal(cmdCalls, 0, '套用样板绝不能提前发送写库指令');

// 普通手动打开新建时段应清掉样板提示
app.openAddSlotSheet();
assert.equal(app.newSlotTemplateHint, '', '手动打开加时段应清除样板提示');

// 场景 3：其他模式已有排期 -> 隐藏样板、恢复复制入口
app.scheduleState.slots = [{ id: 1, mode: 'REST_DAY', startTime: '09:00', label: '周末晨读', steps: [] }];
assert.equal(app.showEmptyScheduleTemplates(), false, '有排期时必须隐藏样板');
assert.equal(app.showEmptyCopyFromOther(), true, '其他模式有排期时应显示复制入口');
assert.equal(app.showHomeTemplateGuide(), false, '有排期时首页隐藏引导');

// 场景 4：当前模式已有排期 -> 两者均隐藏
app.schedMode = 'REST_DAY';
assert.equal(app.showEmptyScheduleTemplates(), false);
assert.equal(app.showEmptyCopyFromOther(), false);

console.log('schedule-empty-templates-v237.test.js PASS');
