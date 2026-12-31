/**
 * 批次二第 3 弹（含 5 项真机精修 + 4 处收尾小修）：Web 共享计划编辑弹层回归测试
 * 1. 版本锁定 v234；DOM 位置与 z-index 链路：plan(60) < step(68) < picker/menu(72) < detail(80) < duplicate(92) < confirm(96)；
 * 2. 动态标题「计划 · <名称>」（空名兜底「计划设置」）；严禁 <details>、时间槽、loopAtEnd、continueDaily、1-based；
 * 3. .plan-editor-sheet 字体层级、对齐、.sw 轨道偏移、两段式弹性省略（flex: 0 1 auto + flex: 0 0 auto; max-width: 55%）；
 * 4. 底部「当前进度」读取真实已落库计划且含精确分秒（改草稿不跳动）；移除编辑弹层底部冗余「删除此计划」；
 * 5. 计划库 .plan-lib-group 紧凑暖灰胶囊步进器、··· 菜单 3 项、副标模式短称对齐（顺序/滑窗/随机/艾宾浩斯）。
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

// 1. 版本锁定 v238
assert.ok(html.includes('js/app.js?v=245') && sw.includes('xunting-shell-v245') && js.includes("webShellVersion: 'v245'"));

// 2. 全局弹层位置与层级关系
const slotMenuPos = html.indexOf('<!-- 时段更多操作弹层 -->');
const planMenuPos = html.indexOf('<!-- 计划库更多操作弹层');
const planPos = html.indexOf('<!-- 共享计划编辑弹层');
const slotEditPos = html.indexOf('<!-- 编辑时段与步骤 -->');
assert.ok(slotMenuPos > 0 && planMenuPos > slotMenuPos && planPos > planMenuPos && planPos < slotEditPos,
  '计划库更多操作弹层与共享计划编辑弹层应位于全局弹层区（时段更多操作之后、编辑时段之前）');
assert.equal(html.indexOf('x-if="planEditOpen && planEditDraft"'), html.lastIndexOf('x-if="planEditOpen && planEditDraft"'), '页面内不应存在重复 planEditOpen 弹层');

const planHtml = html.slice(planPos, slotEditPos);
assert.ok(planHtml.includes('class="modal-sheet tall plan-editor-sheet"'), '应使用 .plan-editor-sheet');
assert.ok(planHtml.includes('style="z-index:60;"'), 'planEditOpen z-index 必须保持 60');
assert.ok(planHtml.includes('x-cloak'), 'planEditOpen backdrop 必须保留 x-cloak');
assert.ok(planHtml.includes('x-text="planEditorTitle()"'), '顶栏标题应为动态 planEditorTitle()');
assert.ok(!planHtml.includes('<details') && !planHtml.includes('<summary'), '禁止残留原生 <details>/<summary>');
assert.ok(!planHtml.includes('时间槽'), '不得残留「时间槽」术语');
assert.ok(!planHtml.includes('1-based'), '艾宾浩斯说明不得残留 1-based 开发术语');
assert.ok(!planHtml.includes('loopAtEnd') && !planHtml.includes('continueDaily'), '不得复活 loopAtEnd / continueDaily');
assert.ok(planHtml.includes('pe-param-card'), '应使用单一暖底参数卡 .pe-param-card');
assert.ok(planHtml.includes('pe-rewind-pill') && planHtml.includes('3秒') && planHtml.includes('10分'), '应保留 6 枚回退预设轻药丸');
assert.ok(planHtml.includes('pe-source-path') && planHtml.includes('pe-source-prefix') && planHtml.includes('pe-source-tail'),
  '来源路径应使用两段式弹性中间省略结构');
assert.ok(planHtml.includes("openPlanDetailDialog('source')") && planHtml.includes("openPlanDetailDialog('shared')") && planHtml.includes("openPlanDetailDialog('ebbinghaus')"), '应接入 3 处详情轻浮层');
assert.ok(planHtml.includes('planSharedSummary(planById(planEditPlanId))'), '应使用单行共用进度摘要');
assert.ok(planHtml.includes('x-show="planEditStepId > 0"'), '应保留从步骤进入的单步更换提示');
assert.ok(planHtml.includes('planEditorProgressText()') && !planHtml.includes('planPreview(planEditDraft)'),
  '编辑弹层底部进度必须通过 planEditorProgressText() 读取真实已落库计划');
assert.ok(!planHtml.includes('deletePlan(') && !planHtml.includes('pe-del-wrap'),
  'Web 编辑弹层底部不应保留冗余删除此计划按钮');
assert.ok(planHtml.includes('resetEbbinghausProgressDraft()'), '应保留艾宾浩斯重置按钮');
assert.ok(planHtml.includes("'保存计划'"), '底栏主按钮应为「保存计划」');

// 统计 .pe-mini 混合可输入步进器数量（顺序模式已移除起始集数，已播天数改为只读展示，剩余 13 个实例）
const miniCount = (planHtml.match(/class="pe-mini"/g) || []).length;
assert.equal(miniCount, 13, `混合可输入步进器数量异常: ${miniCount}`);
const seqStart = planHtml.indexOf("x-if=\"planEditDraft.uiMode === 'SEQUENTIAL'\"");
const seqEnd = planHtml.indexOf('<!-- 滑窗模式 -->', seqStart);
const seqHtml = planHtml.slice(seqStart, seqEnd);
assert.ok(!seqHtml.includes('起始集数'), '顺序模式不应再展示冗余的「起始集数」行');
const slideStart = planHtml.indexOf("x-if=\"planEditDraft.uiMode === 'SLIDING_WINDOW'\"");
const slideEnd = planHtml.indexOf('<!-- 艾宾浩斯模式 -->', slideStart);
assert.ok(planHtml.slice(slideStart, slideEnd).includes('起始集数'), '滑窗模式必须保留「起始集数」');

// 确认 z-index 层级链
const zPlan = Number(planHtml.match(/z-index:(\d+)/)[1]);
const zPlanMenu = Number(html.match(/x-show="!!planLibMenuTarget"[^>]*z-index:(\d+)/)[1]);
const zStep = Number(html.match(/x-show="stepEditOpen"[^>]*z-index:(\d+)/)[1]);
const zFolder = Number(html.match(/x-show="planFolderPickerOpen"[^>]*z-index:(\d+)/)[1]);
const zTrack = Number(html.match(/x-show="planTrackPickerOpen"[^>]*z-index:(\d+)/)[1]);
const zDetail = Number(html.match(/x-show="!!planDetailDialog"[^>]*z-index:(\d+)/)[1]);
const zDup = Number(html.match(/x-show="duplicatePlanPromptOpen"[^>]*z-index:(\d+)/)[1]);
const zConfirm = Number(html.match(/x-show="confirmDialog\.open"[^>]*z-index:(\d+)/)[1]);
assert.ok(zPlan === 60 && zPlan < zStep && zStep < zFolder && zFolder === 72 && zTrack === 72 && zPlanMenu === 72 && zDetail === 80 && zDetail < zDup && zDup < zConfirm,
  `z-index 链路异常: plan=${zPlan} menu=${zPlanMenu} step=${zStep} folder=${zFolder} track=${zTrack} detail=${zDetail} dup=${zDup} confirm=${zConfirm}`);

// 计划库 ··· 按钮、瘦身容器与 3 项快捷菜单断言
assert.ok(html.includes('class="group plan-lib-group"'), '计划库列表容器应使用 .plan-lib-group 作用域');
assert.ok(html.includes('class="lp-step-btn"') && html.includes('openPlanLibMenu(p)'), '计划库应使用紧凑步进器与 ··· 菜单入口');
const planMenuHtml = html.slice(planMenuPos, planPos);
assert.ok(planMenuHtml.includes('编辑计划设置') && planMenuHtml.includes('更换音频目录') && planMenuHtml.includes('删除此计划'),
  '计划库快捷菜单应包含编辑/换目录/删除 3 项');

// 选曲弹层：确定按钮 + 轻圆角方框勾选
const trackStart = html.indexOf('<!-- 点选曲目（三级子弹层） -->');
const trackEnd = html.indexOf('<!-- 共享计划详情轻浮层', trackStart);
const trackHtml = html.slice(trackStart, trackEnd);
assert.ok(trackHtml.includes('class="modal-sheet tall plan-track-picker-sheet"'), '选曲弹层应使用 .plan-track-picker-sheet');
assert.ok(trackHtml.includes('pt-checkbox') && trackHtml.includes('>确定<') && !trackHtml.includes('>保存<'), '选曲弹层应使用轻圆角方框与「确定」主按钮');

// 3. CSS 作用域隔离与关键排版修复核验
const helperCssStart = css.indexOf('/* 批次二第 3 弹配套：计划库列表瘦身');
const cssStart = css.indexOf('/* 批次二第 3 弹：共享计划编辑弹层专属作用域样式');
const cssEnd = css.indexOf('/* 批次二第 2 弹收口：添加 / 编辑步骤弹层专属作用域样式', cssStart);
assert.ok(helperCssStart > 0 && cssStart > helperCssStart && cssEnd > cssStart, 'style.css 第 3 弹区块位置异常');
const helperCss = css.slice(helperCssStart, cssStart);
assert.ok(helperCss.includes('.plan-lib-group .lp-step') && helperCss.includes('height: 30px;') && helperCss.includes('width: 22px;') && helperCss.includes('min-width: 96px;') && helperCss.includes('justify-content: space-between;'),
  '计划库应恢复 30px 高紧凑暖灰胶囊步进器、22px 箭头键、min-width: 96px 对齐');
assert.ok(helperCss.includes('.plan-lib-group .lp-more-btn') && helperCss.includes('width: 28px;'),
  '计划库 ··· 按钮应收紧为 28×30px');

const scopedCss = css.slice(cssStart, cssEnd);
assert.ok(scopedCss.includes('justify-content: space-between;'), '.pe-row 必须强制 justify-content: space-between');
assert.ok(scopedCss.includes('font-size: 15px;') && scopedCss.includes('font-size: 12px;') && scopedCss.includes('color: var(--ink-3);'),
  '参数卡必须明确区分 15px 主标题与 12px ink-3 副标题');
assert.ok(scopedCss.includes('width: 48px;') && scopedCss.includes('translateX(20px)'),
  '必须锁定 .sw 48×28 轨道与 translateX(20px) 滑块偏移');
assert.ok(scopedCss.includes('flex: 0 1 auto;') && scopedCss.includes('flex: 0 0 auto;') && scopedCss.includes('max-width: 55%;'),
  '来源路径必须实现两段式弹性省略（前半 flex: 0 1 auto，末级 flex: 0 0 auto; max-width: 55%）');
assert.ok(!scopedCss.includes('.pe-del-wrap'), 'style.css 不应残留无用的 .pe-del-wrap');
const selectors = [...scopedCss.matchAll(/([^{}]+)\{/g)]
  .map((m) => m[1].replace(/\/\*[\s\S]*?\*\//g, '').trim())
  .filter(Boolean);
selectors.forEach((sel) => {
  sel.split(',').forEach((part) => {
    assert.ok(part.trim().startsWith('.plan-editor-sheet'), `CSS 选择器必须限定在 .plan-editor-sheet 内：${part}`);
  });
});

// 4. VM 运行态行为验证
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
  return { ok: true };
};
app.$nextTick = () => {};
app.$refs = {};
app._schedulePostWriteFallback = () => {};
app.toast = () => {};
app.loadScheduleState = async () => {};

(async () => {
  const samplePlan = {
    id: 12,
    name: 'Raz B 级',
    source: 'NETDISK',
    sourceUri: 'baidu/english/graded/小灶计划/第一辑',
    targetType: 'FOLDER',
    playMode: 'SLIDING_WINDOW',
    windowSize: 4,
    stepSize: 1,
    cursorIndex: 2,
    positionMs: 75000,
    windowAdvance: 'DAILY',
    advanceEveryNDays: 3,
    windowPlayedDays: 1,
    targetRounds: 3,
    currentRound: 0,
    resumeRewindSec: 30,
    trackCount: 20,
    totalTrackCount: 20,
    oldTrackRepeat: 1,
    newTrackRepeat: 2,
    modeParamsJson: JSON.stringify({ resumeEnabled: true, resumeRewindSec: 30, targetRounds: 3 })
  };
  const seqPlan = {
    id: 13,
    name: '睡前故事',
    playMode: 'SEQ_RESUME',
    cursorIndex: 0,
    positionMs: 0,
    trackCount: 10
  };
  app.scheduleState = {
    plans: [samplePlan, seqPlan],
    slots: [
      { id: 1, mode: 'REGULAR', startTime: '07:30', daysOfWeek: [1, 2, 3, 4, 5], steps: [{ id: 11, planId: 12 }] },
      { id: 2, mode: 'HOLIDAY', startTime: '09:00', daysOfWeek: [1, 2, 3, 4, 5, 6, 7], steps: [{ id: 12, planId: 12 }] }
    ],
    folders: []
  };

  // 计划库副标去重并补回关联时段数（不含重复集数，未关联显示「未排程」）
  assert.equal(app.planCardMeta(samplePlan), '滑窗 · 续播 · 2处时段', `滑窗副标异常: ${app.planCardMeta(samplePlan)}`);
  assert.equal(app.planCardMeta(seqPlan), '顺序 · 续播 · 未排程', `顺序副标异常: ${app.planCardMeta(seqPlan)}`);
  assert.equal(app.planCardMeta({ id: 91, playMode: 'ALL', trackCount: 18 }), '顺序 · 未排程');
  assert.equal(app.planCardMeta({ id: 92, playMode: 'SHUFFLE', trackCount: 12 }), '随机 · 未排程');
  assert.equal(app.planCardMeta({ id: 93, playMode: 'SLIDING_WINDOW', modeParamsJson: '{"resumeEnabled":false}', trackCount: 20 }), '滑窗 · 未排程');
  assert.ok(app.planCardMeta({ id: 94, playMode: 'EBBINGHAUS', ebbinghausDayIndex: 0 }).startsWith('艾宾浩斯 · 学习日 1') &&
    app.planCardMeta({ id: 94, playMode: 'EBBINGHAUS', ebbinghausDayIndex: 0 }).endsWith(' · 未排程'));
  assert.equal(app.planLibModeLabel({ playMode: 'ALL' }), '顺序');
  assert.equal(app.planLibModeLabel({ playMode: 'SHUFFLE' }), '随机');
  assert.equal(app.planLibModeLabel({ playMode: 'EBBINGHAUS' }), '艾宾浩斯');

  // 两段式来源路径拆分
  const sp1 = app.splitSourcePath(samplePlan.sourceUri);
  assert.equal(sp1.prefix, '来源：baidu/english/graded/小灶计划');
  assert.equal(sp1.tail, '/第一辑');
  const sp2 = app.splitSourcePath('single-dir');
  assert.equal(sp2.prefix, '来源：');
  assert.equal(sp2.tail, 'single-dir');

  // 底部当前进度读取真实已落库计划（改草稿模式/集数不跳动，含精确分秒）
  app.openPlanEditor(samplePlan, 88);
  assert.equal(app.planEditorProgressText(), '当前进度：起始第 3 集 · 01:15');
  app.selectPlanEditorMode('EBBINGHAUS');
  app.planEditDraft.cursorInput = 99;
  assert.equal(app.planEditorProgressText(), '当前进度：起始第 3 集 · 01:15', '修改草稿不应影响底部真实已落库进度');
  app.openPlanEditor(seqPlan, 0);
  assert.equal(app.planEditorProgressText(), '当前进度：第 1 集 00:00');

  // 默认收起高级折叠 & 切换模式重置
  app.openPlanEditor(samplePlan, 88);
  app.planSlidingAdvOpen = true;
  app.selectPlanEditorMode('EBBINGHAUS');
  assert.equal(app.planSlidingAdvOpen, false);
  assert.equal(app.planEbAdvOpen, false);
  app.selectPlanEditorMode('SLIDING_WINDOW');

  // 已播天数改为只读状态：修改结构后提示重新计天，savePlanEditor 不再回传 windowPlayedDays
  assert.equal(app.planEditorPlayedDaysText(), '本窗已播 1 / 3 天');
  assert.equal(app.planEditorWindowWillResetDays(), false);
  app.planEditDraft.windowSize = 5;
  assert.equal(app.planEditorWindowWillResetDays(), true);
  assert.equal(app.planEditorPlayedDaysText(), '保存后 0 / 3 天');
  app.planEditDraft.windowSize = 4;
  app.planEditDraft.resumeRewindSec = 999;
  await app.savePlanEditor();
  assert.equal(sent[0].name, 'UPSERT_PLAN');
  assert.equal(sent[0].payload.cursorIndex, 2, '滑窗模式保存应携带 cursorIndex');
  assert.equal(Object.prototype.hasOwnProperty.call(sent[0].payload, 'windowPlayedDays'), false, '滑窗模式保存不应回传已播天数');
  assert.equal(sent[0].payload.resumeRewindSec, 600);

  // 顺序模式保存绝不发送 cursorIndex（避免覆盖真实进度）
  app.openPlanEditor(seqPlan, 0);
  app.planEditDraft.cursorInput = 99;
  app.planEditDraft.resumeRewindSec = 60;
  await app.savePlanEditor();
  assert.equal(sent[1].name, 'UPSERT_PLAN');
  assert.equal(sent[1].payload.playMode, 'SEQ_RESUME');
  assert.equal(Object.prototype.hasOwnProperty.call(sent[1].payload, 'cursorIndex'), false, '顺序模式保存不应传递 cursorIndex');

  // 点选音频一步直弹 + 空选取消回退
  app.openPlanEditor(samplePlan, 0);
  let openedPicker = false;
  app.openPlanTrackPickerFromEditor = () => { openedPicker = true; app.planTrackPickerOpen = true; };
  app.selectPlanTarget('SPECIFIC_TRACKS');
  assert.equal(openedPicker, true);
  app.closePlanTrackPicker();
  assert.equal(app.planEditDraft.targetType, 'FOLDER');

  // 计划库 ··· 快捷菜单
  app.openPlanLibMenu(samplePlan);
  assert.equal(app.planLibMenuTarget.id, 12);
  assert.equal(app.hasOpenModal(), true);
  app.closeTopmostModal();
  assert.equal(app.planLibMenuTarget, null);

  console.log('PASS plan-editor-batch2-v234');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
