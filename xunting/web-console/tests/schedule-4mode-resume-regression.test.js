/**
 * Wave 2 回归：4 模式收口、全停止条件放开、同目录三选一页内弹窗与 v224 资产同步断言
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');

const webRoot = path.resolve(__dirname, '..');
const assetsRoot = path.resolve(webRoot, '../android-app/app/src/main/assets/web');

const html = fs.readFileSync(path.join(webRoot, 'index.html'), 'utf8');
const js = fs.readFileSync(path.join(webRoot, 'js/app.js'), 'utf8');
const css = fs.readFileSync(path.join(webRoot, 'css/style.css'), 'utf8');
const sw = fs.readFileSync(path.join(webRoot, 'sw.js'), 'utf8');

// 1. 三处版本号必须同步递增为 v234
assert.ok(html.includes('css/style.css?v=235'), 'index.html style.css 版本未更新至 v234');
assert.ok(html.includes('js/crypto.js?v=235'), 'index.html crypto.js 版本未更新至 v234');
assert.ok(html.includes('js/transport.js?v=235'), 'index.html transport.js 版本未更新至 v234');
assert.ok(html.includes('js/qr-decoder.js?v=235'), 'index.html qr-decoder.js 版本未更新至 v234');
assert.ok(html.includes('js/app.js?v=235'), 'index.html app.js 版本未更新至 v234');
assert.ok(js.includes("webShellVersion: 'v235'"), 'app.js webShellVersion 未更新至 v234');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v235';"), 'sw.js CACHE_NAME 未更新至 v234');
assert.ok(sw.includes('./js/app.js?v=235'), 'sw.js SHELL_ASSETS 未更新至 v234');

// 2. 计划编辑弹窗已收口为 1x4 单行 4 模式且下线 continueDaily / 播完到尾循环 开关
assert.ok(html.includes("['SEQUENTIAL', 'SLIDING_WINDOW', 'SHUFFLE', 'EBBINGHAUS']"), '计划编辑弹窗应为 4 模式');
assert.ok(!html.includes('x-model="planEditDraft.continueDaily"'), '计划编辑弹窗应下线旧 continueDaily 复选框');
assert.ok(html.includes('x-model="planEditDraft.resumeEnabled"'), '顺序播放下缺少断点续播开关');
assert.ok(html.includes('x-model="planEditDraft.slidingResumeEnabled"'), '滑动窗口下缺少断点续播开关');
assert.ok(html.includes('(planEditDraft.uiMode === \'SLIDING_WINDOW\' && planEditDraft.slidingResumeEnabled)'), '续播回退显隐未绑定滑窗续播开关');
assert.ok(js.includes('isSlidingResumeEnabled('), 'app.js 缺少 isSlidingResumeEnabled');
assert.ok(!html.includes('planEditDraft.loopAtEnd'), '计划编辑弹窗应移除 loopAtEnd UI 绑定');
assert.ok(!js.includes('planEditDraft.loopAtEnd'), 'app.js 不应保留 planEditDraft.loopAtEnd');
assert.ok(!html.includes('播完到尾循环'), 'index.html 不应保留「播完到尾循环」文案');
assert.ok(!js.includes('到尾循环') && !js.includes('到尾停止'), 'app.js 不应保留「到尾循环/到尾停止」预览文案');
assert.ok(html.includes('class="segmented-1x4"'), '4 模式应使用 1x4 单行排版');
assert.ok(css.includes('.segmented-1x4'), 'style.css 缺少 .segmented-1x4 样式');
assert.ok(css.includes('.modal-actions-stack'), 'style.css 缺少 .modal-actions-stack 样式');

// 3. 步骤弹窗已解除对 SEQ_RESUME 的停止条件封杀
assert.ok(!html.includes(":disabled=\"stepEditIsSeq() && opt.v !== 'BY_DURATION'\""), '步骤弹窗仍存在 SEQ_RESUME 禁用逻辑');
assert.ok(!js.includes("if (this.stepEditIsSeq()) this.stepEditDraft.stopType = 'BY_DURATION';"), 'app.js 仍强改 SEQ_RESUME 为 BY_DURATION');

// 4. 同目录计划复用三选一页内居中弹窗（严禁原生 confirm）
const dupModalMatch = html.match(/<div[^>]*class="(?:modal-backdrop|dialog-wrap)"[^>]*x-show="duplicatePlanPromptOpen"[^>]*>/s);
assert.ok(dupModalMatch, '缺少同目录计划复用页内弹窗 duplicatePlanPromptOpen');
assert.ok(dupModalMatch[0].includes('x-cloak'), 'duplicatePlanPromptOpen 必须带 x-cloak');
assert.ok(html.includes('直接复用共享进度（推荐）'), '三选一弹窗缺少「直接复用共享进度（推荐）」按钮');
assert.ok(html.includes('仍新建独立计划'), '三选一弹窗缺少「仍新建独立计划」按钮');
assert.ok(html.includes('closeDuplicatePlanPrompt()'), '三选一弹窗缺少取消处理');
assert.ok(!js.slice(js.indexOf('findExistingPlanByDir'), js.indexOf('formatDateTime')).includes('confirm('), '同目录复用提示严禁使用原生 confirm()');

// 5. 嵌套弹窗 DOM 顺序、z-index 层级与滚动锁回归（修复时段弹层内打开步骤子弹层被压在底下的问题）
function extractModalZIndex(flag) {
  const re = new RegExp(`<div[^>]*class="(?:modal-backdrop|dialog-wrap)"[^>]*x-show="${flag}"[^>]*style="[^"]*z-index:\\s*(\\d+)`, 's');
  const m = html.match(re);
  assert.ok(m, `弹窗 ${flag} 缺少显式 z-index`);
  return Number(m[1]);
}
const zSlotEdit = extractModalZIndex('slotEditOpen');
const zStepEdit = extractModalZIndex('stepEditOpen');
const zFolderPicker = extractModalZIndex('planFolderPickerOpen');
const zTrackPicker = extractModalZIndex('planTrackPickerOpen');
const zDupPrompt = extractModalZIndex('duplicatePlanPromptOpen');
assert.ok(zStepEdit > zSlotEdit, `stepEditOpen z-index(${zStepEdit}) 必须高于 slotEditOpen(${zSlotEdit})`);
assert.ok(zFolderPicker > zStepEdit, `planFolderPickerOpen z-index(${zFolderPicker}) 必须高于 stepEditOpen(${zStepEdit})`);
assert.ok(zTrackPicker > zStepEdit, `planTrackPickerOpen z-index(${zTrackPicker}) 必须高于 stepEditOpen(${zStepEdit})`);
assert.ok(zDupPrompt > zFolderPicker, `duplicatePlanPromptOpen z-index(${zDupPrompt}) 必须高于 planFolderPickerOpen(${zFolderPicker})`);
assert.ok(html.indexOf('x-show="stepEditOpen"') > html.indexOf('x-show="slotEditOpen"'), 'stepEditOpen 应位于 slotEditOpen DOM 之后');
const wheelZMatch = css.match(/\.wheel-backdrop\s*\{\s*z-index:\s*(\d+)\s*;/);
assert.ok(wheelZMatch && Number(wheelZMatch[1]) >= 80 && Number(wheelZMatch[1]) > zStepEdit, '.wheel-backdrop 应具备独立且高于步骤弹窗的 z-index (>= 80)');
const slotAddBtnBlock = html.slice(html.indexOf('x-show="slotEditOpen"'), html.indexOf('x-show="timeWheelOpen"'));
assert.ok(!slotAddBtnBlock.includes('slotEditOpen = false; addStep(cur)'), '时段编辑弹窗内添加步骤不应关闭父时段弹窗');
const hasOpenBlock = js.slice(js.indexOf('hasOpenModal() {'), js.indexOf('syncModalScrollLock() {'));
assert.ok(hasOpenBlock.includes('this.duplicatePlanPromptOpen'), 'hasOpenModal() 应包含 duplicatePlanPromptOpen');
const closeTopBlock = js.slice(js.indexOf('closeTopmostModal() {'), js.indexOf('refreshVisibleState() {'));
assert.ok(closeTopBlock.includes('this.duplicatePlanPromptOpen'), 'closeTopmostModal() 应包含 duplicatePlanPromptOpen');
assert.ok(closeTopBlock.indexOf('this.stepEditOpen') < closeTopBlock.indexOf('this.slotEditOpen'), 'closeTopmostModal() 中 stepEditOpen 必须排在 slotEditOpen 之前');

// 6. assets/web 与 web-console 镜像一致
['index.html', 'sw.js', 'css/style.css', 'js/app.js'].forEach((rel) => {
  const src = fs.readFileSync(path.join(webRoot, rel), 'utf8');
  const dst = fs.readFileSync(path.join(assetsRoot, rel), 'utf8');
  assert.equal(dst, src, `assets/web/${rel} 与 web-console/${rel} 未同步一致`);
});

console.log('PASS web schedule 4-mode unified resume regression');
