/**
 * Web v239 / v244 回归测试：
 * 1. 三处壳版本同步递增至 v245；
 * 2. transport.js 超时文案改为「播放端在线」，不再含「熏听机」；
 * 3. 连接弹层底部保留「使用文档」与「支持项目」灰字外链（target="_blank" rel="noopener noreferrer"）；
 * 4. AGPL-3.0 开源统一校验：页脚包含 AGPL-3.0 与「项目主页」，原创前端文件均含 SPDX 开源版权头且无闭源声明。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');
const appJs = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');
const transportJs = fs.readFileSync(path.join(root, 'js/transport.js'), 'utf8');

// 1. 版本号同步递增至 v245
assert.ok(html.includes('css/style.css?v=246'), 'index.html style.css 应为 v244');
assert.ok(html.includes('js/crypto.js?v=246'), 'index.html crypto.js 应为 v244');
assert.ok(html.includes('js/transport.js?v=246'), 'index.html transport.js 应为 v244');
assert.ok(html.includes('js/qr-decoder.js?v=246'), 'index.html qr-decoder.js 应为 v244');
assert.ok(html.includes('js/qr-encoder.js?v=246'), 'index.html qr-encoder.js 应为 v244');
assert.ok(html.includes('js/app.js?v=246'), 'index.html app.js 应为 v244');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v246';"), 'sw.js CACHE_NAME 应为 xunting-shell-v246');
assert.ok(sw.includes('./js/transport.js?v=246') && sw.includes('./js/app.js?v=246'), 'sw.js SHELL_ASSETS 应为 v244');
assert.ok(appJs.includes("webShellVersion: 'v246'"), 'app.js webShellVersion 应为 v244');

// 2. transport.js 超时提示文案
assert.ok(transportJs.includes('设备响应超时，请确认播放端在线'), 'transport.js 应提示播放端在线');
assert.ok(!transportJs.includes('熏听机'), 'transport.js 不应再包含「熏听机」');

// 3. 连接弹层底部极轻灰字外链
assert.ok(
  html.includes('<a href="https://docs.xtbox.top/listen/" target="_blank" rel="noopener noreferrer" style="color:inherit;text-decoration:none">使用文档</a>'),
  '连接弹层底部缺少「使用文档」灰字外链'
);
assert.ok(
  html.includes('<a href="https://xtbox.top/sponsor" target="_blank" rel="noopener noreferrer" style="color:inherit;text-decoration:none">支持项目</a>'),
  '连接弹层底部缺少「支持项目」灰字外链'
);

// 4. AGPL-3.0 开源统一校验
assert.ok(
  html.includes('<span>拾级远控 </span><span x-text="webShellVersion"></span><span> · AGPL-3.0</span>'),
  '页脚应显示 AGPL-3.0 标识'
);
assert.ok(html.includes('>开源仓库</a>'), '页脚链接文案应为「开源仓库」');
assert.ok(!html.includes('播放端开源仓库'), '页脚不应再使用「播放端开源仓库」旧文案');

const firstPartyFiles = [
  'index.html',
  'sw.js',
  'css/style.css',
  'js/app.js',
  'js/crypto.js',
  'js/transport.js',
  'js/qr-decoder.js',
  'js/qr-encoder.js'
];
for (const rel of firstPartyFiles) {
  const content = fs.readFileSync(path.join(root, rel), 'utf8');
  assert.ok(content.includes('SPDX-License-Identifier: AGPL-3.0-only'), `${rel} 缺少 AGPL-3.0 SPDX 版权头`);
  assert.ok(!content.includes('All Rights Reserved'), `${rel} 不应包含 All Rights Reserved`);
}

console.log('PASS footer-links-and-copy-v239 (v245 + AGPL-3.0 unified)');
