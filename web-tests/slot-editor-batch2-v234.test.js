/**
 * 批次二第 1 弹：Web 时段新增 / 编辑弹层回归测试
 * 1. 版本保持 v234，HTML 双弹层回归原设计极简骨架（无 .sh-sub、扁平暖米 .slot-time-box + #i-timer、编辑态并排 .slot-inline-row、零套娃分段、底栏单全宽主按钮）；
 * 2. CSS 新增样式严格限定在 .slot-editor-sheet 作用域内；
 * 3. 新增态支持跟随全局 / 自定义本场音量（默认值 50/45 且受 headsetMaxVol 夹紧）、行内步进、1% 滚轮与提交透传；
 * 4. 编辑态保留 enabled 状态、音量覆盖、安全上限校验与保存透传；
 * 5. 双弹层零「时间槽」黑话且 z-index / DOM 顺序不破坏步骤子弹层层级。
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

// 1. 版本锁定 v234 与 HTML 结构核验
assert.ok(html.includes('js/app.js?v=245') && sw.includes('xunting-shell-v245') && js.includes("webShellVersion: 'v245'"));

const addStart = html.indexOf('<!-- 添加时段弹窗 -->');
const addEnd = html.indexOf('<!-- 时段更多操作弹层 -->', addStart);
assert.ok(addStart > 0 && addEnd > addStart, '缺少添加时段弹窗');
const addHtml = html.slice(addStart, addEnd);
assert.ok(addHtml.includes('class="modal-sheet slot-editor-sheet"'), '添加时段弹层应使用 .slot-editor-sheet');
assert.ok(!addHtml.includes('class="sh-sub"'), '添加时段弹层不应保留冗余副标题 .sh-sub');
assert.ok(addHtml.includes('class="slot-time-box num"') && addHtml.includes('#i-timer'), '添加时段弹层应使用暖米圆角时间框 + 时钟图标');
assert.ok(!addHtml.includes('点击选择时与分'), '添加时段弹层不应残留「点击选择时与分」');
assert.ok(addHtml.includes('<div class="sh-label">本场音量</div>\n        <div class="seg">') || addHtml.includes('<div class="sh-label">本场音量</div>\r\n        <div class="seg">'), '本场音量分段控件不得套外包大卡片');
assert.ok(addHtml.includes("setSlotVolumeCustom('add')") && addHtml.includes("stepSlotVolume('add', 'speaker', -5)"), '添加时段弹层应支持本场音量自定义与行内步进');
assert.ok(addHtml.includes("openSlotVolumeWheel('headset', 'add')"), '添加时段弹层应保留点击数字打开滚轮');
assert.ok(addHtml.includes('class="btn primary block"') && !addHtml.includes('>取消<'), '添加时段弹层底栏应为单全宽主按钮');
assert.ok(!addHtml.includes('时间槽'), '添加时段弹层不得残留「时间槽」');

const editStart = html.indexOf('<!-- 编辑时段与步骤 -->');
const editEnd = html.indexOf('<!-- 编辑播放步骤弹窗', editStart);
assert.ok(editStart > 0 && editEnd > editStart, '缺少编辑时段与步骤弹窗');
const editHtml = html.slice(editStart, editEnd);
assert.ok(editHtml.includes('class="modal-sheet tall slot-editor-sheet"'), '编辑时段弹层应使用 .slot-editor-sheet');
assert.ok(!editHtml.includes('class="sh-sub"'), '编辑时段弹层不应保留冗余副标题 .sh-sub');
assert.ok(editHtml.includes('class="slot-inline-row"') && editHtml.includes('class="slot-time-box num"') && editHtml.includes('#i-timer'), '编辑时段弹层应使用单行并排时间框 + 名称框');
assert.ok(editHtml.includes('<div class="sh-label">本场音量</div>\n        <div class="seg">') || editHtml.includes('<div class="sh-label">本场音量</div>\r\n        <div class="seg">'), '编辑态本场音量分段控件不得套外包大卡片');
assert.ok(editHtml.includes('style="z-index:60;"'), '编辑时段弹层 z-index 应保持 60');
assert.ok(editHtml.includes("setSlotVolumeCustom('edit')") && editHtml.includes("stepSlotVolume('edit', 'headset', 5)"), '编辑时段弹层应使用行内步进');
assert.ok(editHtml.includes('moveStep(step, true)') && editHtml.includes('deleteStep(step)'), '编辑时段弹层应完整保留步骤排序与删除');
assert.ok(editHtml.includes("'保存时段'") && !editHtml.includes('>取消<'), '编辑时段弹层底栏应为单全宽「保存时段」按钮');
assert.ok(!editHtml.includes('时间槽'), '编辑时段弹层不得残留「时间槽」');

// 2. CSS 作用域隔离核验
const cssStart = css.indexOf('/* 批次二第 1 弹：时段新增 / 编辑弹层专属作用域样式');
assert.ok(cssStart > 0, 'style.css 缺少 .slot-editor-sheet 作用域样式块');
const scopedCss = css.slice(cssStart);
const selectors = [...scopedCss.matchAll(/([^{}]+)\{/g)]
  .map((m) => m[1].replace(/\/\*[\s\S]*?\*\//g, '').trim())
  .filter(Boolean);
assert.ok(selectors.length >= 6, '作用域样式规则数量异常');
selectors.forEach((sel) => {
  sel.split(',').forEach((part) => {
    assert.ok(part.trim().startsWith('.slot-editor-sheet'), `样式选择器必须限定在 .slot-editor-sheet 内：${part}`);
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
let mockSendError = null;
app.transport = {
  async sendCommand(name, payload) {
    sent.push({ name, payload });
    if (mockSendError) {
      const err = mockSendError;
      mockSendError = null;
      throw err;
    }
    return { ok: true, id: 101 };
  }
};
app.$nextTick = () => {};
app.$refs = {};
app._schedulePostWriteFallback = () => {};
app.toast = () => {};

(async () => {
  app.status.settings = { speakerDefaultVol: 50, scheduleHeadsetVol: 45, headsetMaxVol: 48 };
  app.schedMode = 'REGULAR';

  // 新增态常规课表默认星期为空，保存时必须拦截并内联提示
  app.openAddSlotSheet();
  assert.equal(app.addSlotSheetOpen, true);
  assert.equal(app.isSlotVolumeCustom('add'), false);
  assert.deepEqual(JSON.parse(JSON.stringify(app.newSlotDays)), []);
  app.newSlotTime = '07:30';
  app.newSlotLabel = '晨读';
  await app.addSlot();
  assert.equal(sent.length, 0, '未选择星期时应拦截保存');
  assert.equal(app.newSlotError, '请至少选择一天');

  // 勾选工作日后正常保存并携带 scheduleSchemaVersion: 2
  app.setSlotDraftDaysPreset('add', 'weekdays');
  await app.addSlot();
  assert.equal(sent[0].name, 'UPSERT_SLOT');
  assert.equal(sent[0].payload.table, 'REGULAR');
  assert.deepEqual(JSON.parse(JSON.stringify(sent[0].payload.daysOfWeek)), [1, 2, 3, 4, 5]);
  assert.equal(sent[0].payload.scheduleSchemaVersion, 2);
  assert.equal(sent[0].payload.speakerVolOverride, null);
  assert.equal(sent[0].payload.headsetVolOverride, null);
  assert.equal(app.addSlotSheetOpen, false);

  // 新增态假期课表默认全选星期 + 自定义音量 + 行内步进 + 安全上限夹紧 + 滚轮回调
  sent.length = 0;
  app.schedMode = 'HOLIDAY';
  app.openAddSlotSheet();
  assert.deepEqual(JSON.parse(JSON.stringify(app.newSlotDays)), [1, 2, 3, 4, 5, 6, 7]);
  app.setSlotVolumeCustom('add');
  assert.equal(app.newSlotSpeakerVol, 50);
  assert.equal(app.newSlotHeadsetVol, 45);
  app.stepSlotVolume('add', 'headset', 10);
  assert.equal(app.newSlotHeadsetVol, 48, '耳机音量应受安全上限 48% 夹紧');
  app.openSlotVolumeWheel('speaker', 'add');
  app.wheelOnConfirm(35);
  assert.equal(app.newSlotSpeakerVol, 35);
  app.newSlotTime = '18:00';
  app.newSlotLabel = '晚间';
  await app.addSlot();
  assert.equal(sent[0].payload.speakerVolOverride, 35);
  assert.equal(sent[0].payload.headsetVolOverride, 48);
  assert.equal(app.newSlotSpeakerVol, '');
  assert.equal(app.newSlotHeadsetVol, '');

  // 编辑态回填 daysOfWeek 并保留停用状态与音量覆写
  sent.length = 0;
  app.openSlotEditor({
    id: 9,
    mode: 'HOLIDAY',
    startTime: '09:15',
    daysOfWeek: [6, 7],
    label: '周六故事',
    enabled: false,
    speakerVolOverride: 40,
    headsetVolOverride: 30
  });
  assert.deepEqual(JSON.parse(JSON.stringify(app.slotEditDraft.daysOfWeek)), [6, 7]);
  app.stepSlotVolume('edit', 'speaker', -5);
  assert.equal(app.slotEditDraft.speakerVol, 35);
  app.stepSlotVolume('edit', 'headset', 30);
  assert.equal(app.slotEditDraft.headsetVol, 48);
  await app.saveSlotEdit();
  assert.equal(sent[0].name, 'UPSERT_SLOT');
  assert.equal(sent[0].payload.id, 9);
  assert.equal(sent[0].payload.enabled, false, '编辑停用时段不得误置为启用');
  assert.deepEqual(JSON.parse(JSON.stringify(sent[0].payload.daysOfWeek)), [6, 7]);
  assert.equal(sent[0].payload.scheduleSchemaVersion, 2);
  assert.equal(sent[0].payload.speakerVolOverride, 35);
  assert.equal(sent[0].payload.headsetVolOverride, 48);

  // 编辑态命中冲突内联展示错误且不关窗
  app.openSlotEditor({ id: 10, mode: 'REGULAR', startTime: '08:30', daysOfWeek: [2, 4], label: '撞车', enabled: true });
  const conflictErr = new Error('08:30 在周二、四已有排课');
  conflictErr.errorCode = 'SCHEDULE_SLOT_CONFLICT';
  mockSendError = conflictErr;
  await app.saveSlotEdit();
  assert.equal(app.slotEditOpen, true, '撞车时应保持编辑弹层不关闭');
  assert.equal(app.slotEditError, '08:30 在周二、四已有排课');

  console.log('PASS slot editor batch2 v234 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
