/**
 * Web v245 排课双空态与推荐样板引导回归测试
 * 1. REGULAR 课表展示 4 条样板（工作日/周末/每天），HOLIDAY 课表展示 3 条样板（全部每天）；
 * 2. 点击「套用」预填时间、名称与 daysOfWeek，绝不提前发 cmd 写库；
 * 3. 整表非空但当前筛选星期无排课时进入 day_empty（不展示模板，展示添加时段与查看全部）。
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

// 1. 版本号同步 v245
assert.ok(html.includes('css/style.css?v=246') && html.includes('js/app.js?v=246'));
assert.ok(sw.includes("CACHE_NAME = 'xunting-shell-v246'"));
assert.ok(js.includes("webShellVersion: 'v246'"));

// 2. HTML 与 CSS 契约
assert.ok(html.includes('x-show="showEmptyScheduleTemplates()"'), '排期页应挂载整表空态样板区块');
assert.ok(html.includes('x-show="showEmptyDayHint()"'), '排期页应挂载单日无课空态区块');
assert.ok(html.includes('applyScheduleTemplate(tpl)'), '样板行应绑定 applyScheduleTemplate');
assert.ok(html.includes('x-show="!!newSlotTemplateHint"'), '新建时段弹层应显示样板预填提示');
assert.ok(html.includes('showHomeTemplateGuide()'), '播控页空态应接入轻量样板引导');
assert.ok(css.includes('.tpl-guide') && css.includes('.tpl-prefill-tip') && css.includes('.day-empty-box'));

// 3. VM 行为验证
const ctx = {
  console,
  setTimeout: () => 0, clearTimeout: () => {},
  setInterval: () => 0, clearInterval: () => {},
  requestAnimationFrame: (cb) => cb(),
  Date, Math, JSON, Number, String, Boolean, Array, Object, RegExp, Promise, Error, Map, Set,
  localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  sessionStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  location: { protocol: 'https:', hostname: 'listen.xtbox.top', href: 'https://listen.xtbox.top/', hash: '' },
  navigator: {},
  history: { replaceState: () => {}, pushState: () => {} },
  window: null,
  addEventListener: () => {},
  matchMedia: () => ({ matches: false, addEventListener: () => {} }),
  document: {
    activeElement: null,
    addEventListener: () => {},
    querySelector: () => null,
    body: { classList: { toggle: () => {}, add: () => {}, remove: () => {} } },
    documentElement: { setAttribute: () => {}, getAttribute: () => null }
  },
  Alpine: { data: () => {} }
};
ctx.window = ctx;
ctx.window.XuntingTransport = require(path.join(root, 'js/transport.js'));
vm.runInNewContext(js, ctx, { filename: 'app.js' });

const app = ctx.xuntingApp();
let cmdCalls = 0;
app.cmd = async () => { cmdCalls += 1; return { ok: true }; };

// 场景 1：REGULAR 全空态 -> 4 条样板
app.schedMode = 'REGULAR';
app.schedDayFilter = 1;
app.selectionMode = '';
app.scheduleState = { control: { isPaused: false, isHolidayMode: false }, slots: [], plans: [] };
const regTpls = app.scheduleSlotTemplates('REGULAR');
assert.equal(regTpls.length, 4);
assert.equal(app.formatDaysBadge(regTpls[0].daysOfWeek), '工作日');
assert.equal(app.formatDaysBadge(regTpls[1].daysOfWeek), '周末');
assert.equal(app.showEmptyScheduleTemplates(), true);
assert.equal(app.showEmptyDayHint(), false);
assert.equal(app.showHomeTemplateGuide(), true);

// HOLIDAY 课表样板：3 条全部每天
const holTpls = app.scheduleSlotTemplates('HOLIDAY');
assert.equal(holTpls.length, 3);
assert.ok(holTpls.every((t) => app.formatDaysBadge(t.daysOfWeek) === '每天'));

// 场景 2：点击套用仅预填时间、名称和 daysOfWeek，不发写库指令
app.applyScheduleTemplate(regTpls[0]);
assert.equal(app.addSlotSheetOpen, true);
assert.equal(app.newSlotTime, '07:15');
assert.equal(app.newSlotLabel, '早起磨耳朵');
assert.deepEqual(JSON.parse(JSON.stringify(app.newSlotDays)), [1, 2, 3, 4, 5]);
assert.ok(app.newSlotTemplateHint.includes('工作日'));
assert.equal(cmdCalls, 0);

// 手动打开加时段：常规默认空星期、清除样板提示；假期默认全选
app.schedMode = 'REGULAR';
app.openAddSlotSheet();
assert.equal(app.newSlotTemplateHint, '');
assert.deepEqual(JSON.parse(JSON.stringify(app.newSlotDays)), []);

app.schedMode = 'HOLIDAY';
app.openAddSlotSheet();
assert.deepEqual(JSON.parse(JSON.stringify(app.newSlotDays)), [1, 2, 3, 4, 5, 6, 7]);

// 场景 3：整表非空但当前筛选星期无排课 -> day_empty
app.schedMode = 'REGULAR';
app.scheduleState.slots = [{ id: 1, mode: 'REGULAR', startTime: '08:00', daysOfWeek: [1, 2, 3, 4, 5], label: '工作日', steps: [] }];
app.selectScheduleDayFilter(6);
assert.equal(app.showEmptyScheduleTemplates(), false);
assert.equal(app.showEmptyDayHint(), true);
assert.equal(app.showHomeTemplateGuide(), false);

// 切到「全部」或命中日 -> 两者皆隐藏
app.selectScheduleDayFilter(null);
assert.equal(app.showEmptyDayHint(), false);

console.log('schedule-empty-templates-v237.test.js PASS');
