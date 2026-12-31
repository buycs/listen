/**
 * Web v220 网盘手动刷新穿透 OpenList 缓存回归测试（Node 原生）
 * 覆盖：
 * 1. Web 壳版本号 v220 与刷新入口绑定 refreshCloudDir；
 * 2. 点击显式刷新发送 LIST_CLOUD_DIR + forceRefresh:true；
 * 3. 进出子目录、返回上一级、切根目录等日常浏览保持 forceRefresh:false。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webDir = path.resolve(__dirname, '../app/src/main/assets/web');
const appSource = fs.readFileSync(path.join(webDir, 'js/app.js'), 'utf8');
const html = fs.readFileSync(path.join(webDir, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(webDir, 'sw.js'), 'utf8');

assert.ok(
  html.includes('?v=244') && sw.includes('xunting-shell-v244') && appSource.includes("webShellVersion: 'v244'"),
  'Web 壳版本应为 v234'
);
assert.ok(html.includes('@click.stop="refreshCloudDir()"'), '网盘刷新按钮应调用 refreshCloudDir()');
assert.ok(html.includes('刷新网盘目录') && html.includes('刷新状态'), '网盘刷新入口缺失');

global.window = {
  location: {
    href: 'https://listen.xtbox.top/#cfg=paired-payload',
    hash: '#cfg=paired-payload',
    pathname: '/',
    search: '',
    protocol: 'https:',
    origin: 'https://listen.xtbox.top'
  },
  history: { pushState() {}, replaceState() {} },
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
  documentElement: { style: { setProperty() {} } }
};
global.sessionStorage = { getItem() { return null; }, setItem() {}, removeItem() {} };
global.localStorage = { getItem() { return null; }, setItem() {}, removeItem() {} };
global.navigator = { mediaDevices: undefined };

vm.runInThisContext(`${appSource}\n;globalThis.__xuntingApp = xuntingApp;`, { filename: 'web-console/js/app.js' });
const app = global.__xuntingApp();

const cloudCalls = [];
app.tab = 'library';
app.libSource = 'cloud';
app.pending = {};
app.cloudPath = '/quark';
app.cloudEntries = [];
app.cloudLoading = false;
app.cloudLoadedOnce = true;
app.cloudError = '';
app.switchingHandshake = false;
app.modeSwitchingMask = false;
app.toast = () => {};
app.refreshDownloads = async () => {};
app.cmd = async (action, payload) => {
  if (action === 'LIST_CLOUD_DIR') {
    cloudCalls.push({ ...payload });
    return { source: null, currentPath: payload.remotePath, entries: [] };
  }
  return null;
};

(async () => {
  assert.equal(app.webShellVersion, 'v244');

  // 1. 显式点击刷新：发送 forceRefresh:true
  await app.refreshCloudDir();
  assert.equal(cloudCalls.length, 1);
  assert.equal(cloudCalls[0].remotePath, '/quark');
  assert.equal(cloudCalls[0].forceRefresh, true);

  // 2. 进入子目录：forceRefresh:false
  await app.openCloudFolder('/quark/music');
  assert.equal(cloudCalls.length, 2);
  assert.equal(cloudCalls[1].remotePath, '/quark/music');
  assert.equal(cloudCalls[1].forceRefresh, false);

  // 3. 新鲜期内返回上一级：命中 120s TTL 缓存秒开，不发请求
  await app.goCloudUp();
  assert.equal(cloudCalls.length, 2, '120s 新鲜期内返回上一级应直接命中缓存不发请求');
  assert.equal(app.cloudPath, '/quark');

  // 3b. 缓存过期后再返回上一级：仍透传 forceRefresh:false
  app._cloudDirCache['/quark'].ts = Date.now() - 121000;
  app._cloudDirCache['/quark'].fetchedAtMs = app._cloudDirCache['/quark'].ts;
  app.cloudPath = '/quark/music';
  await app.goCloudUp();
  assert.equal(cloudCalls.length, 3);
  assert.equal(cloudCalls[2].remotePath, '/quark');
  assert.equal(cloudCalls[2].forceRefresh, false);

  // 4. 面包屑/根目录浏览：forceRefresh:false
  await app.loadCloudDir('/');
  assert.equal(cloudCalls.length, 4);
  assert.equal(cloudCalls[3].remotePath, '/');
  assert.equal(cloudCalls[3].forceRefresh, false);

  // 5. 根目录显式刷新：仍发送 forceRefresh:true
  await app.refreshCloudDir();
  assert.equal(cloudCalls.length, 5);
  assert.equal(cloudCalls[4].remotePath, '/');
  assert.equal(cloudCalls[4].forceRefresh, true);

  console.log('PASS web cloud refresh v220 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
