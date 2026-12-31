/**
 * 艾宾浩斯跨日预览口径与 v224 版本回归测试
 * - 统一取 ebbinghausLastAdvanceDate 与 lastPlayedDate 中较新的有效 ISO 日期
 * - 全新计划（两字段均为空）绝不误标「跨日待推进」且从第 1 天开始
 * - 时钟回拨（有效日期晚于 today）绝不误标「跨日待推进」
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webRoot = path.resolve(__dirname, '../app/src/main/assets/web');
const appSource = fs.readFileSync(path.join(webRoot, 'js/app.js'), 'utf8');

function loadApp() {
  const ctx = {
    window: {},
    localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    document: { addEventListener: () => {}, querySelector: () => null, body: { classList: { toggle: () => {} } } },
    navigator: { userAgent: 'node' },
    location: { protocol: 'https:', hostname: 'example.com', href: 'https://example.com/' },
    fetch: () => Promise.resolve({ ok: true, json: () => Promise.resolve({}) }),
    setTimeout,
    clearTimeout,
    setInterval,
    clearInterval,
    console
  };
  ctx.window = ctx;
  vm.createContext(ctx);
  vm.runInContext(appSource, ctx);
  return ctx.xuntingApp();
}

const app = loadApp();
assert.equal(app.webShellVersion, 'v245');
app.todayIso = () => '2026-12-22';

// 1. 全新计划：两日期均为空 -> 不误报跨日待推进，展示第 1 天
const brandNew = {
  id: 1,
  playMode: 'EBBINGHAUS',
  ebbinghausDayIndex: 0,
  cursorIndex: 0,
  lastPlayedDate: null,
  ebbinghausLastAdvanceDate: null,
  trackCount: 10
};
assert.deepEqual({ ...app.planCrossDay(brandNew) }, { pending: false, cursor: 0, day: 0 });
assert.equal(app.planPreview(brandNew), '当前学习日：第 1 天');
assert.ok(app.planCardMeta(brandNew).includes('学习日 1'));
assert.ok(!app.planCardMeta(brandNew).includes('跨日待推进'));

// 2. 仅 strategy_states.lastAdvanceDate 有值且早于今天 -> 待跨日，天数连续 +1
const onlyState = { ...brandNew, ebbinghausDayIndex: 1, ebbinghausLastAdvanceDate: '2026-12-20' };
assert.deepEqual({ ...app.planCrossDay(onlyState) }, { pending: true, cursor: 0, day: 2 });
assert.equal(app.planPreview(onlyState), '当前学习日：第 3 天｜跨日待推进');
assert.ok(app.planCardMeta(onlyState).includes('学习日 3 · 跨日待推进'));

// 3. 仅 plan.lastPlayedDate 有值且早于今天 -> 待跨日
const onlyPlan = { ...brandNew, ebbinghausDayIndex: 2, lastPlayedDate: '2026-12-21' };
assert.deepEqual({ ...app.planCrossDay(onlyPlan) }, { pending: true, cursor: 0, day: 3 });

// 4. 两者并存：一个为昨天、一个为今天 -> 取较新日期（今天），不再重复提示跨日
const bothMixed = {
  ...brandNew,
  ebbinghausDayIndex: 3,
  lastPlayedDate: '2026-12-21',
  ebbinghausLastAdvanceDate: '2026-12-22'
};
assert.deepEqual({ ...app.planCrossDay(bothMixed) }, { pending: false, cursor: 0, day: 3 });
assert.equal(app.planPreview(bothMixed), '当前学习日：第 4 天');

// 5. 系统时钟回拨（有效日期晚于今天）-> 不误标待跨日
const rollback = {
  ...brandNew,
  ebbinghausDayIndex: 4,
  ebbinghausLastAdvanceDate: '2026-12-25'
};
assert.deepEqual({ ...app.planCrossDay(rollback) }, { pending: false, cursor: 0, day: 4 });

// 6. 负数脏值兜底：绝不出现「第 0 天」
const negativeDirty = { ...brandNew, ebbinghausDayIndex: -2 };
assert.equal(app.planPreview(negativeDirty), '当前学习日：第 1 天');

console.log('PASS web ebbinghaus cross-day preview v224');
