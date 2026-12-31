/**
 * 排课批量选择操作条收口与跨模式/跨 Tab 状态清理回归（Node 原生静态断言）
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');

const root = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');
const css = fs.readFileSync(path.join(root, 'css/style.css'), 'utf8');

// 1. 全局 x-cloak 规则必须位于样式表顶部（忽略首部 SPDX 版权注释）
const cssWithoutLeadingComments = css.replace(/^\uFEFF/, '').replace(/^\s*(?:\/\*[\s\S]*?\*\/\s*)*/, '');
assert.ok(
  cssWithoutLeadingComments.startsWith('[x-cloak] { display: none !important; }'),
  'style.css 顶部缺少 [x-cloak] { display: none !important; }'
);

// 2. 批量操作条必须位于「播放计划」页 main 内，且全页仅有一处
const schedulesStart = html.indexOf('<main class="page" x-show="tab === \'schedules\'"');
const schedulesEnd = html.indexOf('<!-- ==================== TAB 3:', schedulesStart);
assert.ok(schedulesStart > 0 && schedulesEnd > schedulesStart, '未找到播放计划页 main 区块');
const schedulesHtml = html.slice(schedulesStart, schedulesEnd);
assert.ok(schedulesHtml.includes('selection-action-bar'), '批量操作条必须收口在播放计划页 main 内');
assert.equal(
  (html.match(/selection-action-bar/g) || []).length,
  1,
  '批量操作条只允许存在一个页面内实例，禁止在全局框架层重复挂载'
);
assert.ok(!html.slice(0, schedulesStart).includes('selection-action-bar'), '播放计划页之前不得出现批量操作条');
assert.ok(!html.slice(schedulesEnd).includes('selection-action-bar'), '播放计划页之外不得残留批量操作条');

// 3. 三重守卫：计划页 + 批量模式 + x-if / x-cloak 延迟挂载
assert.ok(
  schedulesHtml.includes('<template x-if="tab === \'schedules\' && !!selectionMode">'),
  '批量操作条必须由「计划页 + 批量模式」双条件 x-if 延迟挂载'
);
assert.ok(
  schedulesHtml.includes('x-show="tab === \'schedules\' && !!selectionMode" x-cloak'),
  '批量操作条必须同时带计划页/批量模式 x-show 守卫与 x-cloak'
);
assert.ok(
  html.includes('<nav class="bottom-nav" x-show="!(tab === \'schedules\' && !!selectionMode)">'),
  '全局底部导航应仅由「计划页批量模式」双条件让位，防止残留 selectionMode 隐藏导航'
);

// 4. 所有默认隐藏的弹窗/抽屉/菜单/浮层补齐 x-cloak
const overlayTags = html.match(
  /<div\b[^>]*class="[^"]*(?:modal-backdrop|dialog-wrap|wheel-backdrop|sched-more-menu|toast)[^"]*"[^>]*>/gs
) || [];
assert.ok(overlayTags.length >= 20, 'Web 默认隐藏浮层数量异常');
overlayTags.forEach((tag, index) => {
  assert.ok(tag.includes('x-cloak'), `第 ${index + 1} 个默认隐藏浮层缺少 x-cloak：${tag.slice(0, 120)}`);
});
['clearModeOpen', 'batchDeleteOpen', 'bulkCopyOpen'].forEach((flag) => {
  const match = html.match(new RegExp(`<div[^>]*class="(?:modal-backdrop|dialog-wrap)"[^>]*x-show="${flag}"[^>]*>`, 's'));
  assert.ok(match, `缺少批量弹窗：${flag}`);
  assert.ok(match[0].includes('x-cloak'), `批量弹窗 ${flag} 必须带 x-cloak`);
});

// 5. 批量状态统一重置入口与调用点
const resetStart = js.indexOf('resetBatchSelectionState() {');
assert.ok(resetStart > 0, '缺少 resetBatchSelectionState 统一清理入口');
const resetBody = js.slice(resetStart, resetStart + 900);
assert.ok(resetBody.includes('this.exitSelectionMode()'), '清理入口必须调用 exitSelectionMode()');
const exitStart = js.indexOf('exitSelectionMode() {');
const exitBody = js.slice(exitStart, exitStart + 220);
assert.ok(exitBody.includes("this.selectionMode = ''"), '退出批量模式必须清空 selectionMode');
assert.ok(exitBody.includes('this.selectedSlotIds = []'), '退出批量模式必须清空 selectedSlotIds');
[
  'switchTab',
  'refreshVisibleState',
  'restoreModeSwitchHandshake',
  'beginModeSwitch',
  'finishModeSwitching',
  'startTransport',
  'switchTopMode',
  'openPairing',
  'savePairingAndConnect',
  'clearPairingConfig'
].forEach((fn) => {
  const defPattern = new RegExp(`\\n    (?:async\\s+)?${fn}\\(`);
  const match = defPattern.exec(js);
  assert.ok(match, `未找到状态清理调用点函数定义：${fn}`);
  const head = js.slice(match.index, match.index + 600);
  assert.ok(head.includes('resetBatchSelectionState()'), `${fn} 必须先重置批量选择与弹窗状态`);
});

console.log('PASS web schedule batch selection isolation regression');
