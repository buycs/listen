/**
 * Web v211 私有 EMQX 跨 origin 切换防回归测试（Node 原生脚本，无第三方依赖）
 * 覆盖：
 * 1. Remote(私有) -> 居家(旧公共池缓存) -> 外出 来回两轮：Remote 私有 m/wss/u/p 100% 保留；
 * 2. 旧局域网缓存含 PIN 时，经 /api/pairing 刷新后带新鲜私有 #cfg= 回远端；第二轮命中快路径；
 * 3. 残缺私有 #cfg=（无 b/wss）被拒收，不洗白本地已有私有凭据；
 * 4. encodePairingHash 对非法私有 WSS 返回空串；
 * 5. 合法的新鲜 pool 快照仍可规范切回公共池。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webDir = path.resolve(__dirname, '../app/src/main/assets/web');
const LAN_ORIGIN = 'http://192.168.1.50:8080';
const REMOTE_ORIGIN = 'https://listen.xtbox.top';
const PRIVATE_KEY = Buffer.alloc(32, 1).toString('base64');
const OLD_POOL_KEY = Buffer.alloc(32, 2).toString('base64');
const DEVICE_REV = 'a1b2c3d4e5f6';
const DEVICE_WSS = 'wss://private.example.com:8084/mqtt';

class MemoryStorage {
  constructor() { this.map = new Map(); }
  getItem(key) { return this.map.has(key) ? this.map.get(key) : null; }
  setItem(key, value) { this.map.set(String(key), String(value)); }
  removeItem(key) { this.map.delete(String(key)); }
  clear() { this.map.clear(); }
}

class MockLocation {
  constructor(url, onNavigate) {
    this._onNavigate = onNavigate || null;
    this.replaceUrl(url);
  }
  replaceUrl(url) {
    const u = new URL(url);
    this._href = u.href;
    this._protocol = u.protocol;
    this._origin = u.origin;
    this._hostname = u.hostname;
    this._pathname = u.pathname;
    this._search = u.search;
    this._hash = u.hash;
  }
  get href() { return this._href; }
  set href(value) {
    this.replaceUrl(new URL(String(value), this._href).href);
    if (this._onNavigate) this._onNavigate(this._href);
  }
  get protocol() { return this._protocol; }
  get origin() { return this._origin; }
  get hostname() { return this._hostname; }
  get pathname() { return this._pathname; }
  get search() { return this._search; }
  get hash() { return this._hash; }
}

// 固定确定性时钟/计时器，避免测试挂起与定时器回调干扰
const realNow = Date.now;
Date.now = () => 1765900000000;
global.setTimeout = () => 0;
global.clearTimeout = () => {};
global.setInterval = () => 0;
global.clearInterval = () => {};

const cryptoApi = require(path.join(webDir, 'js/crypto.js'));
const windowObj = {
  XuntingCrypto: cryptoApi,
  matchMedia: () => ({ matches: false }),
  addEventListener: () => {},
  removeEventListener: () => {},
  scrollTo: () => {},
  visualViewport: null,
  isSecureContext: true
};
global.window = windowObj;
const transport = require(path.join(webDir, 'js/transport.js'));
windowObj.XuntingTransport = transport;

let pendingNavigation = null;
let currentOrigin = LAN_ORIGIN;

windowObj.history = {
  replaceState(_state, _title, url) {
    if (!url) return;
    windowObj.location.replaceUrl(new URL(url, windowObj.location.href).href);
  }
};
global.document = {
  hidden: false,
  visibilityState: 'visible',
  addEventListener: () => {},
  querySelector: () => null,
  documentElement: { style: { setProperty: () => {} } }
};
global.navigator = { mediaDevices: undefined };

const appCode = fs.readFileSync(path.join(webDir, 'js/app.js'), 'utf8') +
  '\n;globalThis.__xuntingApp = xuntingApp;';
vm.runInThisContext(appCode, { filename: 'web-console/js/app.js' });
const xuntingApp = globalThis.__xuntingApp;
assert.equal(typeof xuntingApp, 'function');

const originStorages = new Map();
function resetOrigins() {
  originStorages.clear();
  pendingNavigation = null;
}
function originStorage(origin) {
  if (!originStorages.has(origin)) {
    originStorages.set(origin, { local: new MemoryStorage(), session: new MemoryStorage() });
  }
  return originStorages.get(origin);
}

let deviceInfo = null;
let devicePin = '1234';
let devicePairingPayload = null;

function makeDevicePairingUrl() {
  const payload = devicePairingPayload || {};
  const encoded = cryptoApi.encodeBase64UrlUtf8(JSON.stringify(payload));
  return `${deviceInfo.remoteUrl}/#cfg=${encoded}`;
}

global.fetch = async (rawUrl, options = {}) => {
  const u = new URL(String(rawUrl), `${currentOrigin}/`);
  if (u.pathname === '/cdn-cgi/trace') {
    return { ok: true, status: 200, text: async () => 'ip=1.2.3.4\n', json: async () => ({}) };
  }
  if (u.pathname === '/api/info') {
    if (currentOrigin !== LAN_ORIGIN) return { ok: false, status: 404, json: async () => ({}) };
    return { ok: true, status: 200, json: async () => ({ ...deviceInfo }) };
  }
  if (u.pathname === '/api/pairing') {
    if (currentOrigin !== LAN_ORIGIN) return { ok: false, status: 404, json: async () => ({}) };
    let body = {};
    try { body = JSON.parse(options.body || '{}'); } catch (_) {}
    if (String(body.pin || '') !== devicePin) {
      return { ok: false, status: 401, json: async () => ({ ok: false, error: 'PIN_INVALID' }) };
    }
    if (deviceInfo.mqttMode === 'private' && !devicePairingPayload) {
      return {
        ok: true,
        status: 200,
        json: async () => ({ ok: false, error: '私有模式未配置有效 WSS 地址' })
      };
    }
    return {
      ok: true,
      status: 200,
      json: async () => ({
        ok: true,
        pairingUrl: makeDevicePairingUrl(),
        remoteUrl: deviceInfo.remoteUrl,
        lanUrl: deviceInfo.lanUrl,
        pairingRevision: deviceInfo.pairingRevision
      })
    };
  }
  return { ok: false, status: 404, json: async () => ({}), text: async () => '' };
};

function seedPrivateFixture() {
  devicePin = '1234';
  deviceInfo = {
    mode: 'LOCAL_FALLBACK',
    deviceId: 'dev1',
    pinRequired: true,
    lanUrl: LAN_ORIGIN,
    publicWebUrl: REMOTE_ORIGIN,
    remoteUrl: REMOTE_ORIGIN,
    mqttMode: 'private',
    pairingRevision: DEVICE_REV
  };
  devicePairingPayload = {
    v: 2,
    m: 'private',
    d: 'dev1',
    k: PRIVATE_KEY,
    lan: LAN_ORIGIN,
    pub: REMOTE_ORIGIN,
    b: { h: 'private.example.com', p: 8084, path: '/mqtt', u: 'private_user', w: 'private_password' },
    pin: '1234',
    rev: DEVICE_REV
  };
}

const remotePrivateCfg = () => ({
  v: 2,
  m: 'private',
  d: 'dev1',
  k: PRIVATE_KEY,
  lan: LAN_ORIGIN,
  pub: REMOTE_ORIGIN,
  wss: DEVICE_WSS,
  u: 'private_user',
  p: 'private_password',
  pin: '1234',
  rev: DEVICE_REV
});

const lanOldPoolCfg = (withPin) => ({
  v: 2,
  m: 'pool',
  d: 'dev1',
  k: OLD_POOL_KEY,
  lan: LAN_ORIGIN,
  pub: REMOTE_ORIGIN,
  wss: '',
  u: '',
  p: '',
  pin: withPin ? '1234' : '',
  rev: ''
});

function assertPrivateCfg(cfg, label) {
  assert.equal(cfg.m, 'private', `${label}: mode must remain private`);
  assert.equal(cfg.wss, DEVICE_WSS, `${label}: wss must be preserved`);
  assert.equal(cfg.u, 'private_user', `${label}: username must be preserved`);
  assert.equal(cfg.p, 'private_password', `${label}: password must be preserved`);
  assert.equal(cfg.k, PRIVATE_KEY, `${label}: AES key must be preserved`);
  assert.equal(cfg.rev, DEVICE_REV, `${label}: revision must be preserved`);
}

function createApp() {
  const app = xuntingApp();
  // 隔离真实网络 transport/UI 副作用，仅执行配置与切换状态机
  app.startTransport = () => {};
  app.initHeaderHeight = () => {};
  app.startBootWatchdog = () => {};
  app.registerServiceWorker = () => {};
  app.detectVideoInput = () => {};
  app.restoreCachedSnapshots = () => {};
  app._loadCurrentTabData = () => {};
  app.openPairing = () => { app.pairingOpen = true; };
  return app;
}

async function openPage(url) {
  pendingNavigation = null;
  const absolute = new URL(url).href;
  currentOrigin = new URL(absolute).origin;
  const storage = originStorage(currentOrigin);
  global.localStorage = storage.local;
  global.sessionStorage = storage.session;
  windowObj.location = new MockLocation(absolute, (next) => { pendingNavigation = next; });
  const app = createApp();
  await app.init();
  return app;
}

async function clickHomeFromRemote(remoteApp) {
  remoteApp.status.health = remoteApp.status.health || {};
  remoteApp.status.health.publicIp = '1.2.3.4';
  await remoteApp.switchTopMode('home');
  assert.ok(pendingNavigation, 'Remote -> 居家 应触发跳转');
  const navUrl = pendingNavigation;
  pendingNavigation = null;
  const u = new URL(navUrl);
  assert.equal(u.origin, LAN_ORIGIN);
  assert.equal(u.searchParams.get('target'), 'local');
  assert.equal(u.searchParams.get('from'), 'remote');
  assert.ok(u.hash.startsWith('#cfg='), '切入局域网必须透传当前配对 #cfg= 配置');
  const decoded = transport.parsePairingInput(u.hash);
  assert.equal(decoded.d, remoteApp.pairForm.d);
  assert.equal(decoded.k, remoteApp.pairForm.k);
  assert.equal(decoded.m, remoteApp.pairForm.m);
  assert.equal(decoded.pin, remoteApp.pairForm.pin);
  if (remoteApp.pairForm.m === 'private') {
    assert.equal(decoded.wss, remoteApp.pairForm.wss);
    assert.equal(decoded.u, remoteApp.pairForm.u);
    assert.equal(decoded.p, remoteApp.pairForm.p);
  }
  return openPage(navUrl);
}

async function clickAwayFromLan(lanApp) {
  await lanApp.switchTopMode('away');
  assert.ok(pendingNavigation, '居家 -> 外出 应触发跳转');
  const navUrl = pendingNavigation;
  pendingNavigation = null;
  const nextApp = await openPage(navUrl);
  return { navUrl, app: nextApp };
}

async function scenarioRemoteToLanSyncedPrivateConfig() {
  resetOrigins();
  seedPrivateFixture();
  originStorage(REMOTE_ORIGIN).local.setItem('xunting_pairing_v1', JSON.stringify(remotePrivateCfg()));
  originStorage(LAN_ORIGIN).local.setItem('xunting_pairing_v1', JSON.stringify(lanOldPoolCfg(false)));

  let remoteApp = await openPage(`${REMOTE_ORIGIN}/`);
  assertPrivateCfg(remoteApp.pairForm, 'synced scenario initial remote');

  for (let round = 1; round <= 2; round++) {
    const lanApp = await clickHomeFromRemote(remoteApp);
    assert.equal(lanApp.isLanFromRemoteSession(), true, `round ${round}: 应记录 from=remote 会话标记`);
    assertPrivateCfg(lanApp.pairForm, `round ${round}: 局域网应经 #cfg= 同步为最新私有配置`);
    assert.equal(lanApp.pairForm.pin, '1234', `round ${round}: 局域网应经 #cfg= 同步到 pin`);
    assertPrivateCfg(JSON.parse(originStorage(LAN_ORIGIN).local.getItem('xunting_pairing_v1')), `round ${round} lan storage`);

    const away = await clickAwayFromLan(lanApp);
    assert.equal(new URL(away.navUrl).searchParams.get('target'), 'remote');
    assert.ok(away.navUrl.includes('#cfg='), `round ${round}: 同步后的新鲜配置回远端应携带权威 hash`);
    assertPrivateCfg(away.app.pairForm, `round ${round} remote after away`);
    assertPrivateCfg(JSON.parse(originStorage(REMOTE_ORIGIN).local.getItem('xunting_pairing_v1')), `round ${round} remote storage`);
    remoteApp = away.app;
  }
}

async function scenarioWithoutLanPin() {
  resetOrigins();
  seedPrivateFixture();
  originStorage(REMOTE_ORIGIN).local.setItem('xunting_pairing_v1', JSON.stringify(remotePrivateCfg()));
  originStorage(LAN_ORIGIN).local.setItem('xunting_pairing_v1', JSON.stringify(lanOldPoolCfg(false)));

  // 独立保留安全不变量：直接打开不带 #cfg= 的局域网页（且 from=remote）
  const lanApp = await openPage(`${LAN_ORIGIN}/?target=local&from=remote`);
  assert.equal(lanApp.isLanFromRemoteSession(), true, '应记录 from=remote 会话标记');
  assert.equal(lanApp.pairForm.m, 'private', '局域网模式应校准为设备当前 private');
  assert.equal(lanApp.pairForm.k, '', '旧池 k 应被清空');
  assert.equal(lanApp.pairForm.wss, '', '旧池 wss 应被清空');
  assert.equal(lanApp.pairForm.u, '', '旧池 u 应被清空');
  assert.equal(lanApp.pairForm.p, '', '旧池 p 应被清空');
  assert.equal(lanApp.pairForm.d, 'dev1', 'd 应保留');
  assert.equal(lanApp.pairForm.lan, LAN_ORIGIN, 'lan 应保留');
  assert.equal(lanApp.pairForm.pub, REMOTE_ORIGIN, 'pub 应保留');

  const lanSaved = JSON.parse(originStorage(LAN_ORIGIN).local.getItem('xunting_pairing_v1'));
  assert.equal(lanSaved.m, 'private');
  assert.equal(lanSaved.k, '');
  assert.equal(lanSaved.wss, '');

  const away = await clickAwayFromLan(lanApp);
  assert.equal(new URL(away.navUrl).searchParams.get('target'), 'remote');
  assert.ok(!away.navUrl.includes('#cfg='), '无 PIN 且 from=remote 应裸跳远端，不携带旧缓存 hash');
  assertPrivateCfg(away.app.pairForm, 'remote after away without cfg');
  assertPrivateCfg(JSON.parse(originStorage(REMOTE_ORIGIN).local.getItem('xunting_pairing_v1')), 'remote storage');
}

async function scenarioWithLanPinAndPairingRefresh() {
  resetOrigins();
  seedPrivateFixture();
  originStorage(REMOTE_ORIGIN).local.setItem('xunting_pairing_v1', JSON.stringify(remotePrivateCfg()));
  originStorage(LAN_ORIGIN).local.setItem('xunting_pairing_v1', JSON.stringify(lanOldPoolCfg(true)));

  // 独立保留安全不变量：直接打开不带 #cfg= 的局域网页，旧缓存含 PIN -> 经 /api/pairing 刷新回远端
  let lanApp = await openPage(`${LAN_ORIGIN}/?target=local&from=remote`);
  assert.equal(lanApp.pairForm.m, 'private');
  assert.equal(lanApp.pairForm.k, '');
  assert.equal(lanApp.pairForm.pin, '1234', '清凭据时应保留 pin');
  let away = await clickAwayFromLan(lanApp);
  assert.ok(away.navUrl.includes('#cfg='), '有 PIN 刷新成功应携带权威配置 hash');
  assertPrivateCfg(away.app.pairForm, 'round 1 remote after pairing refresh');
  assertPrivateCfg(JSON.parse(originStorage(REMOTE_ORIGIN).local.getItem('xunting_pairing_v1')), 'round 1 remote storage');
  assertPrivateCfg(JSON.parse(originStorage(LAN_ORIGIN).local.getItem('xunting_pairing_v1')), 'round 1 lan refreshed storage');

  // 第二轮：LAN 刷新后的缓存 rev/mode 与设备一致 -> 快路径携带新鲜私有 hash
  lanApp = await openPage(`${LAN_ORIGIN}/?target=local&from=remote`);
  assertPrivateCfg(lanApp.pairForm, 'round 2 lan fresh cache');
  away = await clickAwayFromLan(lanApp);
  assert.ok(away.navUrl.includes('#cfg='), '新鲜缓存应走快路径携带 hash');
  assertPrivateCfg(away.app.pairForm, 'round 2 remote after fast path');
  assertPrivateCfg(JSON.parse(originStorage(REMOTE_ORIGIN).local.getItem('xunting_pairing_v1')), 'round 2 remote storage');
}

async function scenarioRejectIncompletePrivateHash() {
  resetOrigins();
  seedPrivateFixture();
  originStorage(REMOTE_ORIGIN).local.setItem('xunting_pairing_v1', JSON.stringify(remotePrivateCfg()));
  const incomplete = {
    v: 2,
    m: 'private',
    d: 'dev1',
    k: PRIVATE_KEY,
    rev: 'incomplete',
    lan: LAN_ORIGIN,
    pub: REMOTE_ORIGIN
  };
  const badHash = '#cfg=' + cryptoApi.encodeBase64UrlUtf8(JSON.stringify(incomplete));
  const app = await openPage(`${REMOTE_ORIGIN}/?target=remote${badHash}`);

  assertPrivateCfg(app.pairForm, 'incomplete private hash must not wipe existing private config');
  assertPrivateCfg(JSON.parse(originStorage(REMOTE_ORIGIN).local.getItem('xunting_pairing_v1')), 'incomplete hash storage');
  assert.ok(String(app.toastText).includes('配对链接无效'), '应提示配对链接无效');
}

async function scenarioEncodeAndFreshPoolSnapshot() {
  resetOrigins();
  seedPrivateFixture();

  const badHash = transport.encodePairingHash({
    v: 2,
    m: 'private',
    d: 'dev1',
    k: PRIVATE_KEY,
    wss: '',
    u: 'private_user',
    p: 'private_password'
  });
  assert.equal(badHash, '', '私有模式非法 WSS 不得生成残缺 hash');

  const poolCfg = {
    v: 2,
    m: 'pool',
    d: 'dev1',
    k: PRIVATE_KEY,
    lan: LAN_ORIGIN,
    pub: REMOTE_ORIGIN,
    pin: '1234',
    rev: 'poolrev12345'
  };
  const merged = transport.mergePairingConfig(remotePrivateCfg(), poolCfg);
  assert.equal(merged.ok, true, '合法 pool 权威快照应允许合并');
  assert.equal(merged.cfg.m, 'pool');
  assert.equal(merged.cfg.wss, '');
  assert.equal(merged.cfg.u, '');
  assert.equal(merged.cfg.p, '');

  // 合法新鲜 pool hash 仍可解析/应用
  const poolHash = transport.encodePairingHash(poolCfg);
  assert.ok(poolHash.startsWith('#cfg='));
  const parsedPool = transport.parsePairingInput(poolHash);
  assert.equal(parsedPool.m, 'pool');
  assert.equal(parsedPool.rev, 'poolrev12345');

  // 应用 JSON 文本：合法 pool 可切回；残缺私有 JSON 拒收且不洗白本地私有凭据
  const storage = originStorage(REMOTE_ORIGIN);
  global.localStorage = storage.local;
  global.sessionStorage = storage.session;
  currentOrigin = REMOTE_ORIGIN;
  const app = createApp();
  app.transportMode = 'MQTT';
  app.pairForm = transport.normalizeConfig(remotePrivateCfg());
  app.pairPasteText = JSON.stringify({ v: 2, m: 'private', d: 'dev1', k: PRIVATE_KEY });
  app.applyPairingJsonText();
  assertPrivateCfg(app.pairForm, 'incomplete private JSON must not wipe existing config');

  app.pairPasteText = JSON.stringify(poolCfg);
  app.applyPairingJsonText();
  assert.equal(app.pairForm.m, 'pool');
  assert.equal(app.pairForm.wss, '');
  assert.equal(JSON.parse(storage.local.getItem('xunting_pairing_v1')).m, 'pool');
}

async function main() {
  await scenarioRemoteToLanSyncedPrivateConfig();
  await scenarioWithoutLanPin();
  await scenarioWithLanPinAndPairingRefresh();
  await scenarioRejectIncompletePrivateHash();
  await scenarioEncodeAndFreshPoolSnapshot();
  console.log('PASS web pairing switch regression: 5 scenarios, 2-round switch preserved private config');
}

main().catch((err) => {
  console.error(err && err.stack ? err.stack : err);
  process.exit(1);
});
