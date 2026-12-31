/**
 * Web v218 局域网连接状态假阳性修复回归测试（Node 原生，无第三方依赖）
 * 覆盖：
 * 1. /api/info 返回 200 但 PIN 为空：仅代表设备可达，不得显示「居家已连」；
 * 2. 点击检测连接 / 业务请求返回 PIN_INVALID：立即撤销已认证态，不再亮绿灯；
 * 3. 正确 PIN 调用受保护接口成功后，才显示「居家已连」；
 * 4. 修改 PIN 或清除配对同步清除已认证态。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webDir = path.resolve(__dirname, '../app/src/main/assets/web');
const LAN_ORIGIN = 'http://192.168.1.50:8080';
const EXPECTED_PIN = '2468';

class MemoryStorage {
  constructor() { this.map = new Map(); }
  getItem(k) { return this.map.has(k) ? this.map.get(k) : null; }
  setItem(k, v) { this.map.set(String(k), String(v)); }
  removeItem(k) { this.map.delete(k); }
  clear() { this.map.clear(); }
}

const localStorage = new MemoryStorage();
const sessionStorage = new MemoryStorage();
const locationObj = {
  href: LAN_ORIGIN + '/',
  origin: LAN_ORIGIN,
  protocol: 'http:',
  hostname: '192.168.1.50',
  pathname: '/',
  search: '',
  hash: ''
};

const listeners = {};
const windowObj = {
  location: locationObj,
  history: { replaceState() {}, pushState() {} },
  addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); },
  removeEventListener() {},
  matchMedia: () => ({ matches: false }),
  scrollTo() {},
  visualViewport: null,
  isSecureContext: false
};
global.window = windowObj;
global.localStorage = localStorage;
global.sessionStorage = sessionStorage;
global.document = {
  hidden: false,
  visibilityState: 'visible',
  addEventListener() {},
  removeEventListener() {},
  querySelector() { return null; },
  documentElement: { style: { setProperty() {} } }
};
global.navigator = { mediaDevices: undefined };
global.setTimeout = () => 0;
global.clearTimeout = () => {};
global.setInterval = () => 0;
global.clearInterval = () => {};
global.confirm = () => true;

class FakeEventSource {
  constructor(url) {
    this.url = url;
    this.listeners = {};
    this.closed = false;
    FakeEventSource.instances.push(this);
  }
  addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
  close() { this.closed = true; }
}
FakeEventSource.instances = [];
global.EventSource = FakeEventSource;

let forcePinInvalid = false;
global.fetch = async (rawUrl, options = {}) => {
  const u = new URL(String(rawUrl), LAN_ORIGIN + '/');
  if (u.pathname === '/api/info') {
    return {
      ok: true,
      status: 200,
      json: async () => ({
        mode: 'LOCAL_FALLBACK',
        deviceId: 'xt-auth-test',
        pinRequired: true,
        lanUrl: LAN_ORIGIN,
        publicWebUrl: 'https://listen.xtbox.top',
        remoteUrl: 'https://listen.xtbox.top',
        mqttMode: 'pool',
        pairingRevision: 'rev-auth-test'
      })
    };
  }
  if (u.pathname === '/api/cmd') {
    let body = {};
    try { body = JSON.parse(options.body || '{}'); } catch (_) {}
    const pin = String(body.pin || '').trim();
    if (forcePinInvalid || pin !== EXPECTED_PIN) {
      return {
        ok: true,
        status: 200,
        json: async () => ({ reqId: body.reqId || '', ok: false, action: body.action, error: 'PIN_INVALID', data: null })
      };
    }
    const data = body.action === 'GET_SCHEDULE_STATE'
      ? { plans: [], slots: [], folders: [], weekdays: {} }
      : { ok: true };
    return {
      ok: true,
      status: 200,
      json: async () => ({ reqId: body.reqId || '', ok: true, action: body.action, error: null, data })
    };
  }
  return { ok: false, status: 404, json: async () => ({}), text: async () => '' };
};

const cryptoApi = require(path.join(webDir, 'js/crypto.js'));
const transport = require(path.join(webDir, 'js/transport.js'));
windowObj.XuntingCrypto = cryptoApi;
windowObj.XuntingTransport = transport;

const appSource = fs.readFileSync(path.join(webDir, 'js/app.js'), 'utf8');
vm.runInThisContext(`${appSource}\n;globalThis.__xuntingApp = xuntingApp;`, { filename: 'web-console/js/app.js' });
const xuntingApp = global.__xuntingApp;

function createApp() {
  const app = xuntingApp();
  app.startBootWatchdog = () => {};
  app.initHeaderHeight = () => {};
  app.registerServiceWorker = () => {};
  app.detectVideoInput = () => {};
  app.restoreCachedSnapshots = () => {};
  app._loadCurrentTabData = () => {};
  app.openPairing = () => { app.pairingOpen = true; };
  return app;
}

async function flush(times = 30) {
  for (let i = 0; i < times; i++) await Promise.resolve();
}

(async () => {
  const app = createApp();
  await app.init();
  await flush();
  const es = FakeEventSource.instances[FakeEventSource.instances.length - 1];
  assert.ok(es, 'LOCAL 模式应建立 EventSource');
  assert.equal(app.transportMode, 'LOCAL');
  // /api/info 200 + SSE onopen 仅代表设备可达
  if (es.onopen) es.onopen();
  assert.equal(app.connPhase, 'connected');
  assert.equal(app.pairForm.pin, '', '初始 PIN 为空');
  assert.equal(app.localAuthenticated, false, '仅 /api/info 200 不得置为已认证');
  assert.notEqual(app.pairingLabel(), '居家已连', 'PIN 为空时严禁显示居家已连');
  assert.equal(app.pairingLabel(), '待输 PIN');
  assert.notEqual(app.connUiState().level, 'ok');

  // 空 PIN 点击检测连接：明确返回 PIN_INVALID 后仍不得亮绿灯
  await app.checkPairingConnection();
  await flush();
  assert.equal(app.localAuthenticated, false);
  assert.notEqual(app.pairingLabel(), '居家已连');
  assert.equal(app.pairingLabel(), '待输 PIN');

  // 错误 PIN：PIN_INVALID 立即显示 PIN 无效
  app.pairForm.pin = '9999';
  app.onPairingPinChanged();
  assert.equal(app.localAuthenticated, false);
  assert.notEqual(app.pairingLabel(), '居家已连');
  await app.checkPairingConnection();
  await flush();
  assert.equal(app.localAuthenticated, false);
  assert.equal(app.localAuthError, 'PIN_INVALID');
  assert.equal(app.pairingLabel(), 'PIN 无效');
  assert.notEqual(app.connUiState().level, 'ok');

  // 正确 PIN：受保护接口成功后才显示居家已连
  app.pairForm.pin = EXPECTED_PIN;
  app.onPairingPinChanged();
  assert.equal(app.localAuthenticated, false);
  assert.notEqual(app.pairingLabel(), '居家已连');
  await app.checkPairingConnection();
  await flush();
  assert.equal(app.localAuthenticated, true);
  assert.equal(app.localAuthError, '');
  assert.equal(app.pairingLabel(), '居家已连');
  assert.equal(app.connUiState().level, 'ok');
  assert.equal(app.pairingStateClass(), 'online');

  // 已连后业务请求收到 PIN_INVALID 立即撤销绿灯
  forcePinInvalid = true;
  await app.checkPairingConnection();
  await flush();
  assert.equal(app.localAuthenticated, false);
  assert.equal(app.pairingLabel(), 'PIN 无效');
  assert.notEqual(app.connUiState().level, 'ok');
  forcePinInvalid = false;

  // 重新验证通过后，修改 PIN 同步清除已认证态
  await app.checkPairingConnection();
  await flush();
  assert.equal(app.pairingLabel(), '居家已连');
  app.pairForm.pin = '1111';
  app.onPairingPinChanged();
  assert.equal(app.localAuthenticated, false);
  assert.notEqual(app.pairingLabel(), '居家已连');

  // 正确 PIN 重新验证后，清除配对同步清除已认证态
  app.pairForm.pin = EXPECTED_PIN;
  app.onPairingPinChanged();
  await app.checkPairingConnection();
  await flush();
  assert.equal(app.pairingLabel(), '居家已连');
  app.clearPairingConfig();
  assert.equal(app.confirmDialog.open, true);
  await app.submitConfirmDialog();
  assert.equal(app.localAuthenticated, false);
  assert.notEqual(app.pairingLabel(), '居家已连');

  console.log('PASS web local auth status v218 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
