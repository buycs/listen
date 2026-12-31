/**
 * Web 控制台 v227 Bug 专项修复回归测试（Node 原生，无第三方依赖）
 * 覆盖：
 * 1. v227 三处壳版本号同步；
 * 2. Bug 2：连接与配对「拍照/相册」双独立隐藏 input（相机 capture="environment" + 相册无 capture）、
 *    actionMenuOpen 层级高于 pairingOpen、以及点击弹出操作菜单后同步调用 input.click()；
 * 3. Bug 3：播放计划「长假期」Tab 开启/未开启接管时的动态提示文案与非长假期 Tab 精简单行文案。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webRoot = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(webRoot, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(webRoot, 'sw.js'), 'utf8');
const appSource = fs.readFileSync(path.join(webRoot, 'js/app.js'), 'utf8');

// 1. 三处版本号同步为 v234
assert.ok(html.includes('css/style.css?v=244'), 'index.html style.css 版本应为 v234');
assert.ok(html.includes('js/crypto.js?v=244'), 'index.html crypto.js 版本应为 v234');
assert.ok(html.includes('js/transport.js?v=244'), 'index.html transport.js 版本应为 v234');
assert.ok(html.includes('js/qr-decoder.js?v=244'), 'index.html qr-decoder.js 版本应为 v234');
assert.ok(html.includes('js/app.js?v=244'), 'index.html app.js 版本应为 v234');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v244';"), 'sw.js CACHE_NAME 应为 xunting-shell-v244');
assert.ok(sw.includes('./js/app.js?v=244'), 'sw.js SHELL_ASSETS 应为 v234');
assert.ok(appSource.includes("webShellVersion: 'v244'"), 'app.js webShellVersion 应为 v234');

// 2. Bug 2 HTML 结构与层级断言
const cameraInputMatch = html.match(/<input[^>]*x-ref="qrCameraInput"[^>]*>/);
assert.ok(cameraInputMatch, '应存在独立的 qrCameraInput 隐藏文件输入框');
assert.ok(cameraInputMatch[0].includes('accept="image/*"'), 'qrCameraInput 应限定 accept="image/*"');
assert.ok(cameraInputMatch[0].includes('capture="environment"'), 'qrCameraInput 应指定 capture="environment" 调用后置相机');

const albumInputMatch = html.match(/<input[^>]*x-ref="qrFileInput"[^>]*>/);
assert.ok(albumInputMatch, '应存在独立的 qrFileInput 隐藏文件输入框');
assert.ok(albumInputMatch[0].includes('accept="image/*"'), 'qrFileInput 应限定 accept="image/*"');
assert.ok(!albumInputMatch[0].includes('capture='), 'qrFileInput 不应带 capture 属性，用于打开相册');

const actionMenuBackdrop = html.match(/x-show="actionMenuOpen"[^>]*z-index:(\d+)/);
const pairingBackdrop = html.match(/x-show="pairingOpen"[^>]*z-index:(\d+)/);
assert.ok(actionMenuBackdrop && pairingBackdrop, '应能提取 actionMenuOpen 与 pairingOpen 的 z-index');
assert.ok(
  Number(actionMenuBackdrop[1]) > Number(pairingBackdrop[1]),
  `actionMenuOpen z-index(${actionMenuBackdrop[1]}) 必须高于 pairingOpen z-index(${pairingBackdrop[1]})`
);

// 3. Bug 3 HTML 文案与状态绑定断言
assert.ok(
  html.includes("scheduleState.control.isLongHoliday ? '长假期接管中，当前全周正按此模式执行' : '开启「长假期接管」后，全周按此模式执行'"),
  '长假期 Tab 提示横幅应根据 isLongHoliday 动态切换文案'
);
assert.ok(
  !html.includes('打开上方「长假期接管」后，全周按此模式执行。'),
  '不应再残留写死的旧长假期提示文案'
);
assert.ok(
  html.includes('x-show="scheduleState.control.isLongHoliday"'),
  '非长假期 Tab 提示横幅应仅在 isLongHoliday 开启时显示'
);
assert.ok(
  html.includes('长假期接管中，全周排课优先按长假期执行'),
  '非长假期 Tab 已开启接管时应显示精简单行文案'
);

// 4. Bug 2 运行时行为断言：打开操作菜单并在点击菜单项时同步清空 value 并调用 click()
global.window = {
  location: { href: 'https://listen.xtbox.top/', origin: 'https://listen.xtbox.top', protocol: 'https:', hostname: 'listen.xtbox.top', pathname: '/', search: '', hash: '' },
  history: { replaceState() {}, pushState() {} },
  addEventListener() {},
  removeEventListener() {},
  matchMedia: () => ({ matches: false }),
  scrollTo() {}
};
global.document = {
  hidden: false,
  visibilityState: 'visible',
  addEventListener() {},
  removeEventListener() {},
  querySelector() { return null; },
  documentElement: { dataset: {} },
  body: { classList: { toggle() {} } }
};
global.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
global.sessionStorage = { getItem: () => null, setItem() {}, removeItem() {} };

const sandbox = {
  window: global.window,
  document: global.document,
  localStorage: global.localStorage,
  sessionStorage: global.sessionStorage,
  console,
  setTimeout: () => { throw new Error('triggerQrImagePick/菜单点击不应使用 setTimeout'); },
  clearTimeout: () => {},
  setInterval: () => 0,
  clearInterval: () => {}
};
vm.runInNewContext(appSource, sandbox);
const app = sandbox.xuntingApp();
assert.equal(app.webShellVersion, 'v244');

const calls = [];
app.$refs = {
  qrCameraInput: {
    value: 'old-cam.jpg',
    click() {
      assert.equal(this.value, '', '点击相机 input 前应先清空 value');
      calls.push('camera');
    }
  },
  qrFileInput: {
    value: 'old-album.jpg',
    click() {
      assert.equal(this.value, '', '点击相册 input 前应先清空 value');
      calls.push('album');
    }
  }
};

// 点「拍照/相册」应弹出包含两项的操作菜单，而非直接触发 input
app.triggerQrImagePick();
assert.equal(app.actionMenuOpen, true);
assert.equal(app.actionMenuItems.length, 2);
assert.equal(app.actionMenuItems[0].label, '拍照扫码');
assert.equal(app.actionMenuItems[1].label, '从相册选择');
assert.deepEqual(calls, []);

// 同步点击「拍照扫码」
app.runActionMenuItem(app.actionMenuItems[0]);
assert.equal(app.actionMenuOpen, false);
assert.deepEqual(calls, ['camera']);

// 再次打开并同步点击「从相册选择」
app.triggerQrImagePick();
app.runActionMenuItem(app.actionMenuItems[1]);
assert.equal(app.actionMenuOpen, false);
assert.deepEqual(calls, ['camera', 'album']);

// 确认 closeTopmostModal 会先关闭 actionMenuOpen，再关闭 pairingOpen
app.pairingOpen = true;
app.actionMenuOpen = true;
app.closeTopmostModal();
assert.equal(app.actionMenuOpen, false);
assert.equal(app.pairingOpen, true);

console.log('bugfix-v227-regression.test.js PASS');
