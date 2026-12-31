/**
 * Web 播控页「播放端体检」卡片精修 + 顶栏跑马灯首字遮罩修复回归测试（v234）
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

// 1. 版本号保持 v234
assert.ok(html.includes('css/style.css?v=244') && html.includes('js/app.js?v=244'), 'index.html 版本号应保持 v234');
assert.ok(sw.includes("CACHE_NAME = 'xunting-shell-v244'"), 'sw.js 版本号应保持 v234');
assert.ok(js.includes("webShellVersion: 'v244'"), 'app.js 版本号应保持 v234');

// 2. HTML 与 CSS 契约
assert.ok(html.includes('class="row health-row" :class="healthOpen ? \'is-open\' : \'\'"'), '体检卡头部应绑定展开态紧凑 class');
assert.ok(html.includes('<div class="r-t" :style="healthHeadlineStyle()" x-text="healthHeadline()"></div>'), '头部主标题应绑定 healthHeadline 与样式');
assert.ok(html.includes('<div class="r-s ellipsis num" x-show="!healthOpen" x-text="healthSummaryLine()"></div>'), '展开态应隐藏头部复读副标');
assert.ok(html.includes('<div class="hl">电量 · 温度</div>'), '展开态第一格标题应为 电量 · 温度');
assert.ok(html.includes('<div class="hv num" :style="healthBatteryPctStyle()" x-text="healthBatteryPct() + \'%\'"></div>'), '展开态第一格主行应仅显示电量百分比防截断');
assert.ok(html.includes('<div class="hs num"><span x-text="healthChargingLabel()"></span><span x-show="healthHasBatteryTemp()"><span aria-hidden="true"> · </span><span :style="healthTempStyle()" x-text="healthBatteryTempC() + \'°C\'"></span></span></div>'), '展开态第一格副行应拼为 <充电状态> · <温度> 且无温度时隐藏温度');
assert.ok(html.includes('<div class="hv num" :style="healthStorageStyle()" x-text="(status.health.freeStorageGb || 0) + \' GB\'"></div>'), '展开态第二格应绑定 healthStorageStyle');

assert.ok(css.includes('.health-row.is-open { min-height: 44px; padding-top: 10px; padding-bottom: 10px; }'), '展开态头部应收紧高度与上下内边距');
assert.ok(css.includes('.health-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); padding: 0 14px; border-top: 1px solid var(--line); }'), '体检卡三列应严格等宽三等分并保留左右留白');
assert.ok(css.includes('.health-grid > div { padding: 11px 8px 12px 10px; position: relative; min-width: 0; }'), '体检卡列内边距应紧凑对称');
assert.ok(css.includes('.health-grid > div:first-child { padding-left: 0; }'), '体检卡第一列左内边距应为 0');
assert.ok(css.includes('.health-grid > div:last-child { padding-right: 0; }'), '体检卡第三列右内边距应为 0');
assert.ok(css.includes('.health-grid .hv { font-size: 15.5px; line-height: 21px; font-weight: 600; margin-top: 3px; white-space: nowrap; }'), '体检卡三列大字应统一 15.5px / 21px 且单行不折行');
assert.ok(css.includes('.health-grid .hv-dot { display: inline-block; margin: 0 1px; opacity: .55; font-weight: 500; }'), '缺少紧凑 .hv-dot 样式');

// 顶栏跑马灯渐隐遮罩契约：停顿期左侧不渐隐，仅滚动期开启左侧渐隐
const loopingRule = css.match(/^\.t-sub-viewport\.is-looping\s*\{([^}]*)\}/m);
assert.ok(loopingRule && loopingRule[1].includes('linear-gradient(90deg, #000 0, #000 calc(100% - 14px), transparent 100%)'), 'is-looping 停顿期应仅保留右侧渐隐');
const scrollingRule = css.match(/^\.t-sub-viewport\.is-looping\.is-scrolling\s*\{([^}]*)\}/m);
assert.ok(scrollingRule && scrollingRule[1].includes('linear-gradient(90deg, transparent 0, #000 10px, #000 calc(100% - 14px), transparent 100%)'), 'is-looping.is-scrolling 滚动期应开启左右柔和渐隐');
assert.ok(css.includes('.t-sub-viewport.is-looping, .t-sub-viewport.is-looping.is-scrolling { -webkit-mask-image: none; mask-image: none; }'), 'reduced-motion 下应关闭两态遮罩');

// 3. VM 运行时验证（体检逻辑 + 跑马灯两阶段状态机）
const timers = [];
let nextTimerId = 1;
const fakeSetTimeout = (fn, ms) => {
  const id = nextTimerId++;
  timers.push({ id, fn, ms, cleared: false });
  return id;
};
const fakeClearTimeout = (id) => {
  const t = timers.find((x) => x.id === id);
  if (t) t.cleared = true;
};

const ctx = {
  console,
  setTimeout: fakeSetTimeout,
  clearTimeout: fakeClearTimeout,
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

// 3.1 纯净三态充电状态 + 展开态副行温度下沉 + 折叠态副标
app.status.health = { batteryPct: 100, charging: true, batteryTempC: 26.4, freeStorageGb: 87.5, totalStorageGb: 128, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthChargingLabel(), '已充满');
assert.equal(app.healthHasBatteryTemp(), true);
assert.equal(app.healthBatterySubText(), '已充满 · 26°C');
assert.equal(app.healthBatteryPctStyle(), '');
assert.equal(app.healthTempStyle(), '');
assert.equal(app.healthSummaryLine(), '电量 100% · 26℃ · 已充满 · 剩 87.5GB · 网盘正常');

app.status.health = { batteryPct: 100, charging: true, batteryTempC: 28, freeStorageGb: 87.5, totalStorageGb: 128, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthBatterySubText(), '已充满 · 28°C');

app.status.health = { batteryPct: 85, charging: true, batteryTempC: 0, freeStorageGb: 12.4, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthChargingLabel(), '充电中');
assert.equal(app.healthHasBatteryTemp(), false);
assert.equal(app.healthBatterySubText(), '充电中');

app.status.health = { batteryPct: 85, charging: true, batteryTempC: 31.2, freeStorageGb: 12.4, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthChargingLabel(), '充电中');
assert.equal(app.healthSummaryLine(), '电量 85% · 31℃ · 充电中 · 剩 12.4GB · 网盘正常');

app.status.health = { batteryPct: 100, charging: false, batteryTempC: 25, freeStorageGb: 87.5, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthChargingLabel(), '未充电');
assert.equal(app.healthSummaryLine(), '电量 100% · 25℃ · 剩 87.5GB · 网盘正常');

app.status.health = { batteryPct: 50, charging: false, batteryTempC: 25, freeStorageGb: 87.5, openListAlive: false, expiredCloudProviders: [] };
assert.equal(app.healthChargingLabel(), '未充电');
assert.equal(app.healthSummaryLine(), '电量 50% · 25℃ · 剩 87.5GB · 网盘未启');

// 3.2 异常判定边界值与 5 级优先级
// 正常边界：pct=0 不报低电量；pct=15 充电中不报低电量；pct=16 未充不报低电量；tempC=41.9 不报高温；freeStorageGb=0 / 1.0 不报紧张
app.status.health = { batteryPct: 0, charging: false, batteryTempC: 41.9, freeStorageGb: 0, openListAlive: true, expiredCloudProviders: [] };
assert.deepEqual({ ...app.healthFlags() }, { lowBattery: false, highTemp: false, lowStorage: false, expiredCloud: false });
assert.equal(app.healthHeadline(), '播放端体检正常');
assert.equal(app.healthHeadlineStyle(), '');
assert.equal(app.healthBatteryStyle(), '');
assert.equal(app.healthStorageStyle(), '');

app.status.health = { batteryPct: 15, charging: true, batteryTempC: 41.9, freeStorageGb: 1.0, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthHeadline(), '播放端体检正常');

app.status.health = { batteryPct: 16, charging: false, batteryTempC: 30, freeStorageGb: 10, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthHeadline(), '播放端体检正常');

// 4. 低电量（pct=15 未充）
app.status.health = { batteryPct: 15, charging: false, batteryTempC: 30, freeStorageGb: 10, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthHeadline(), '播放端电量偏低');
assert.equal(app.healthHeadlineStyle(), 'color:var(--amber)');
assert.equal(app.healthBatteryStyle(), 'color:var(--amber)');
assert.equal(app.healthBatteryPctStyle(), 'color:var(--amber)');
assert.equal(app.healthTempStyle(), '');
assert.equal(app.healthStorageStyle(), '');

// 3. 高温 > 低电量（tempC=42.0）：仅温度文本标红，主行仅随低电量标橙
app.status.health = { batteryPct: 10, charging: false, batteryTempC: 42.0, freeStorageGb: 10, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthHeadline(), '播放端温度偏高');
assert.equal(app.healthHeadlineStyle(), 'color:var(--danger)');
assert.equal(app.healthBatteryStyle(), 'color:var(--danger)');
assert.equal(app.healthBatteryPctStyle(), 'color:var(--amber)');
assert.equal(app.healthTempStyle(), 'color:var(--danger)');
assert.equal(app.healthStorageStyle(), '');

// 正常电量 + 高温：主行无告警色，温度文本标红
app.status.health = { batteryPct: 88, charging: false, batteryTempC: 42.0, freeStorageGb: 10, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthBatteryPctStyle(), '');
assert.equal(app.healthTempStyle(), 'color:var(--danger)');

// 2. 存储紧张 > 高温（freeStorageGb=0.9）
app.status.health = { batteryPct: 10, charging: false, batteryTempC: 45, freeStorageGb: 0.9, openListAlive: true, expiredCloudProviders: [] };
assert.equal(app.healthHeadline(), '播放端存储紧张');
assert.equal(app.healthHeadlineStyle(), 'color:var(--danger)');
assert.equal(app.healthBatteryStyle(), 'color:var(--danger)');
assert.equal(app.healthStorageStyle(), 'color:var(--danger)');

// 1. 网盘失效 > 存储紧张
app.status.health = { batteryPct: 10, charging: false, batteryTempC: 45, freeStorageGb: 0.5, openListAlive: true, expiredCloudProviders: [{ provider: 'aliyun', label: '阿里云盘' }] };
assert.equal(app.healthHeadline(), '网盘服务需留意');
assert.equal(app.healthHeadlineStyle(), 'color:var(--danger)');

// 3.3 initSubMarquee 两阶段状态机验证
function makeClassList() {
  const set = new Set();
  return {
    add: (c) => set.add(c),
    remove: (c) => set.delete(c),
    toggle: (c, force) => {
      if (force === undefined) {
        if (set.has(c)) { set.delete(c); return false; }
        set.add(c); return true;
      }
      if (force) set.add(c); else set.delete(c);
      return !!force;
    },
    contains: (c) => set.has(c)
  };
}

let wrapWidth = 100;
let textWidth = 180;
let lastAnim = null;
const animateCalls = [];
const first = { getBoundingClientRect: () => ({ width: textWidth, left: 0 }) };
const second = { getBoundingClientRect: () => ({ width: textWidth, left: textWidth + 36 }) };
const inner = {
  children: [first, second],
  animate: (keyframes, opts) => {
    const anim = { keyframes, opts, onfinish: null, cancelled: false, cancel() { this.cancelled = true; } };
    lastAnim = anim;
    animateCalls.push(anim);
    return anim;
  }
};
const wrap = {
  firstElementChild: inner,
  isConnected: true,
  classList: makeClassList(),
  getBoundingClientRect: () => ({ width: wrapWidth, left: 0 })
};

app.initSubMarquee(wrap);
// 溢出态刚启动：有 is-looping，但处于 1800ms 停顿期，无 is-scrolling 且未开始动画
assert.equal(wrap.classList.contains('is-looping'), true, '溢出时应加 is-looping');
assert.equal(wrap.classList.contains('is-scrolling'), false, '停顿期不得加 is-scrolling');
assert.equal(animateCalls.length, 0, '停顿期尚未启动位移');

// 触发停顿定时器 → 进入滚动期
const t1 = timers.find((t) => !t.cleared);
assert.ok(t1 && t1.ms === 1800, '应注册 1800ms 停顿定时器');
t1.cleared = true;
t1.fn();
assert.equal(wrap.classList.contains('is-scrolling'), true, '滚动期应加 is-scrolling');
assert.equal(animateCalls.length, 1, '滚动期应启动单次位移');
assert.equal(animateCalls[0].opts.iterations, 1, '单次位移 iterations 应为 1');

// 位移结束 → 退回停顿期并移除 is-scrolling
lastAnim.onfinish();
assert.equal(wrap.classList.contains('is-scrolling'), false, '滚动结束归位停顿应移除 is-scrolling');

// 不溢出时：通过 resize 重算，两态均应移除
wrapWidth = 240;
textWidth = 120;
ctx.window.addEventListener = () => {};
// 触发一次新的 initSubMarquee 检验不溢出路径
const wrapNoOverflow = {
  firstElementChild: inner,
  isConnected: true,
  classList: makeClassList(),
  getBoundingClientRect: () => ({ width: 240, left: 0 })
};
wrapNoOverflow.classList.add('is-looping');
wrapNoOverflow.classList.add('is-scrolling');
app.initSubMarquee(wrapNoOverflow);
assert.equal(wrapNoOverflow.classList.contains('is-looping'), false, '不溢出时应移除 is-looping');
assert.equal(wrapNoOverflow.classList.contains('is-scrolling'), false, '不溢出时应移除 is-scrolling');

console.log('PASS health and marquee v234 regression');
