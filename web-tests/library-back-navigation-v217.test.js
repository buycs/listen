/**
 * Web v217 资源库返回上一级与浏览器历史栈回归测试（Node 原生，无第三方依赖）
 * 覆盖：
 * 1. 「设备本地」分段文案与 v217 版本号同步；
 * 2. 钻入本地/网盘子目录时 pushState 只记录轻量状态，不传 URL，严格保留 #cfg 配对参数；
 * 3. popstate 优先逐级回退上一级目录，不 push 新历史、根层级不误触发；
 * 4. 离开资源库 Tab 或模式切换握手期间不误拦截返回键，本地/网盘状态互不串目录。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webDir = path.resolve(__dirname, '../app/src/main/assets/web');
const appSource = fs.readFileSync(path.join(webDir, 'js/app.js'), 'utf8');
const html = fs.readFileSync(path.join(webDir, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(webDir, 'sw.js'), 'utf8');
const css = fs.readFileSync(path.join(webDir, 'css/style.css'), 'utf8');

assert.ok(html.includes('?v=246') && sw.includes('xunting-shell-v246') && appSource.includes("webShellVersion: 'v246'"), 'Web 壳版本应为 v234');
assert.ok(html.includes('>设备本地</button>') && !html.includes('>本地资源</button>'), 'Web 资源库本地标签应统一为「设备本地」');
assert.ok(html.includes('class="back-btn"') && html.includes('goLocalUp()') && html.includes('goCloudUp()'), '设备本地/网盘缺少返回上一级入口');
assert.ok(css.includes('.back-btn') && css.includes('height: 36px'), '返回上一级药丸样式缺失');

const pushCalls = [];
const pageHref = 'https://listen.example/?from=remote#cfg=paired-payload';
global.window = {
  location: {
    href: pageHref,
    hash: '#cfg=paired-payload',
    pathname: '/',
    search: '?from=remote',
    protocol: 'https:',
    origin: 'https://listen.example'
  },
  history: {
    pushState(state, title) {
      pushCalls.push({ state, title, argc: arguments.length, url: arguments[2] });
    },
    replaceState() {}
  },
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

const localLoads = [];
const cloudLoads = [];
app.tab = 'library';
app.libSource = 'local';
app.pending = {};
app.tracksCacheByFolder = {};
app.localAutoScanned = true;
app.localBreadcrumbs = [];
app.currentParentId = null;
app.dirFolders = [];
app.dirTracks = [];
app.cloudPath = '/';
app.cloudEntries = [];
app.cloudLoading = false;
app.cloudLoadedOnce = false;
app.switchingHandshake = false;
app.modeSwitchingMask = false;
app.toast = () => {};
app.refreshDownloads = async () => {};
app.refreshLocalLibrary = async () => {};
app.cmd = async (action, payload) => {
  if (action === 'LIST_LOCAL_DIR') {
    localLoads.push(payload);
    return { parentFolder: null, folders: [], tracks: [] };
  }
  if (action === 'LIST_CLOUD_DIR') {
    cloudLoads.push(payload);
    return { source: null, currentPath: payload.remotePath, entries: [] };
  }
  return null;
};

(async () => {
  assert.equal(app.webShellVersion, 'v246');

  // 1. 本地逐级进入：每次仅 push 轻量状态且不改变 URL
  await app.openLocalFolder({ id: 11, name: 'A', relativePath: 'A' });
  await app.openLocalFolder({ id: 12, name: 'B', relativePath: 'A/B' });
  assert.deepEqual(app.localBreadcrumbs.map((c) => c.id), [11, 12]);
  assert.equal(pushCalls.length, 2, '每次钻入子目录记录一条历史状态');
  assert.equal(pushCalls[0].state.__xuntingLibraryBack, true);
  assert.equal(pushCalls[0].state.source, 'local');
  assert.equal(pushCalls[0].argc, 2, 'pushState 不得传入 URL 参数');
  assert.equal(pushCalls[0].url, undefined);
  assert.equal(global.window.location.href, pageHref, '地址栏与 #cfg 配对参数必须保持不变');
  assert.equal(global.window.location.hash, '#cfg=paired-payload');
  assert.equal(app.localParentLabel(), 'A');

  // 2. 大热区返回上一级按钮直连调用逐级回退，不新增历史
  await app.goLocalUp();
  assert.deepEqual(app.localBreadcrumbs.map((c) => c.id), [11]);
  assert.equal(app.localParentLabel(), '全部目录');
  assert.equal(pushCalls.length, 2);

  // 3. popstate 逐级回退：B -> A（命中 60s 新鲜缓存不发请求） -> 根（冷路径触发拉取），根层级不误触发加载
  app.localBreadcrumbs = [
    { id: 11, name: 'A', relativePath: 'A' },
    { id: 12, name: 'B', relativePath: 'A/B' }
  ];
  const beforePop = localLoads.length;
  await app._handleLibraryPopState();
  assert.deepEqual(app.localBreadcrumbs.map((c) => c.id), [11]);
  assert.equal(localLoads.length, beforePop, '60s 新鲜期内回退 A 应直接命中缓存秒开');

  // 缓存过期后再进入 B 并回退 A：正常触发 LIST_LOCAL_DIR
  app._localDirCache['11'].ts = Date.now() - 61000;
  app._localDirCache['11'].fetchedAtMs = app._localDirCache['11'].ts;
  app.localBreadcrumbs = [
    { id: 11, name: 'A', relativePath: 'A' },
    { id: 12, name: 'B', relativePath: 'A/B' }
  ];
  await app._handleLibraryPopState();
  assert.deepEqual(app.localBreadcrumbs.map((c) => c.id), [11]);
  assert.equal(localLoads.length, beforePop + 1, '过期缓存回退应触发 LIST_LOCAL_DIR');

  // 回退到冷路径根目录 0：触发 LIST_LOCAL_DIR
  await app._handleLibraryPopState();
  assert.deepEqual(app.localBreadcrumbs, []);
  assert.equal(localLoads.length, beforePop + 2);
  await app._handleLibraryPopState();
  assert.equal(localLoads.length, beforePop + 2, '根层级不得继续拦截或重复加载');

  // 4. 非资源库 Tab / 模式切换握手期不误拦截
  app.localBreadcrumbs = [{ id: 11, name: 'A', relativePath: 'A' }];
  app.tab = 'player';
  await app._handleLibraryPopState();
  assert.equal(localLoads.length, beforePop + 2, '其他 Tab 不得响应资源库返回');
  app.tab = 'library';
  app.switchingHandshake = true;
  await app._handleLibraryPopState();
  assert.equal(localLoads.length, beforePop + 2, '模式切换握手期间不得响应资源库返回');
  app.switchingHandshake = false;
  app.modeSwitchingMask = true;
  await app._handleLibraryPopState();
  assert.equal(localLoads.length, beforePop + 2, '模式切换遮罩期间不得响应资源库返回');
  app.modeSwitchingMask = false;

  // 5. 网盘逐级进入与 popstate 返回上一级，不串本地目录状态
  app.libSource = 'cloud';
  app.cloudPath = '/';
  app.currentParentId = 99;
  app.localBreadcrumbs = [{ id: 99, name: 'KeepLocal', relativePath: 'KeepLocal' }];
  await app.openCloudFolder('/quark');
  assert.equal(app.cloudPath, '/quark');
  assert.equal(app.cloudParentLabel(), '全部网盘');
  await app.openCloudFolder('/quark/music');
  assert.equal(app.cloudPath, '/quark/music');
  assert.equal(app.cloudParentLabel(), 'quark');
  const cloudPushCount = pushCalls.length;
  assert.equal(pushCalls[cloudPushCount - 1].state.source, 'cloud');
  assert.equal(pushCalls[cloudPushCount - 1].argc, 2);
  assert.equal(global.window.location.href, pageHref);

  await app._handleLibraryPopState();
  assert.equal(app.cloudPath, '/quark');
  await app._handleLibraryPopState();
  assert.equal(app.cloudPath, '/');
  await app._handleLibraryPopState();
  assert.equal(app.cloudPath, '/');
  assert.equal(pushCalls.length, cloudPushCount, 'popstate 回退不得新增历史条目');
  assert.deepEqual(app.localBreadcrumbs.map((c) => c.id), [99], '网盘返回不得改动本地目录状态');

  // 6. 切换本地/网盘来源不 push 历史、不重置现有目录状态
  const beforeSwitchPush = pushCalls.length;
  await app.switchLibrarySource('local');
  await app.switchLibrarySource('cloud');
  assert.equal(pushCalls.length, beforeSwitchPush);
  assert.deepEqual(app.localBreadcrumbs.map((c) => c.id), [99]);
  assert.equal(global.window.location.href, pageHref);

  console.log('PASS web library back navigation v217 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
