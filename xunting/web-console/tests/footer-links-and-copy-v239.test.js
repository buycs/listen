/**
 * Web v239 回归测试：
 * 1. 三处壳版本同步递增至 v239 且与 Android assets/web 完全一致；
 * 2. transport.js 超时文案改为「播放端在线」，不再含「熏听机」；
 * 3. 连接弹层底部新增极轻灰字外链「使用文档」与「支持项目」（target="_blank" rel="noopener noreferrer"）。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const assetsRoot = path.resolve(root, '../android-app/app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');
const appJs = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');
const transportJs = fs.readFileSync(path.join(root, 'js/transport.js'), 'utf8');

// 1. 版本号同步递增至 v239
assert.ok(html.includes('css/style.css?v=240'), 'index.html style.css 应为 v239');
assert.ok(html.includes('js/crypto.js?v=240'), 'index.html crypto.js 应为 v239');
assert.ok(html.includes('js/transport.js?v=240'), 'index.html transport.js 应为 v239');
assert.ok(html.includes('js/qr-decoder.js?v=240'), 'index.html qr-decoder.js 应为 v239');
assert.ok(html.includes('js/app.js?v=240'), 'index.html app.js 应为 v239');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v240';"), 'sw.js CACHE_NAME 应为 xunting-shell-v240');
assert.ok(sw.includes('./js/transport.js?v=240') && sw.includes('./js/app.js?v=240'), 'sw.js SHELL_ASSETS 应为 v239');
assert.ok(appJs.includes("webShellVersion: 'v240'"), 'app.js webShellVersion 应为 v239');

// 2. 与 Android assets/web 逐文件完全一致
['index.html', 'sw.js', 'js/app.js', 'js/transport.js'].forEach((rel) => {
  assert.equal(
    fs.readFileSync(path.join(assetsRoot, rel), 'utf8'),
    fs.readFileSync(path.join(root, rel), 'utf8'),
    `assets/web/${rel} 与 web-console/${rel} 未同步一致`
  );
});

// 3. transport.js 超时提示文案
assert.ok(transportJs.includes('设备响应超时，请确认播放端在线'), 'transport.js 应提示播放端在线');
assert.ok(!transportJs.includes('熏听机'), 'transport.js 不应再包含「熏听机」');

// 4. 连接弹层底部极轻灰字外链
assert.ok(
  html.includes('<a href="https://docs.xtbox.top/listen/" target="_blank" rel="noopener noreferrer" style="color:inherit;text-decoration:none">使用文档</a>'),
  '连接弹层底部缺少「使用文档」灰字外链'
);
assert.ok(
  html.includes('<a href="https://docs.xtbox.top/sponsor" target="_blank" rel="noopener noreferrer" style="color:inherit;text-decoration:none">支持项目</a>'),
  '连接弹层底部缺少「支持项目」灰字外链'
);

console.log('PASS footer-links-and-copy-v239');
