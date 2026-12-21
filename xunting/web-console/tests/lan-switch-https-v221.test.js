/**
 * Web v221 HTTPS -> HTTP 切居家模式误报修复回归测试（Node 原生）
 * 覆盖：
 * 1. v222 版本号一致性与移动数据提醒文案/按钮；
 * 2. decideLanSwitchStrategy 三场景纯策略；
 * 3. https + 非移动数据切 http 局域网：跳过 fetch 探活、不弹误报框、直接跳转并保留 #cfg；
 * 4. https + cellular：弹移动数据提醒，点击「仍要切换」正常跳转；
 * 5. http 切 http：仍执行连通性探活，失败/不一致时弹二次确认。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webDir = path.resolve(__dirname, '..');
const appSource = fs.readFileSync(path.join(webDir, 'js/app.js'), 'utf8');
const html = fs.readFileSync(path.join(webDir, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(webDir, 'sw.js'), 'utf8');

const LAN_ORIGIN = 'http://192.168.1.50:8080';
const REMOTE_ORIGIN = 'https://listen.xtbox.top';
const CELLULAR_TEXT = '检测到当前手机正在使用移动数据，切到局域网可能无法打开，是否仍要切换？';

assert.ok(
  html.includes('?v=224') && sw.includes('xunting-shell-v224') && appSource.includes("webShellVersion: 'v224'"),
  'Web 壳版本应为 v224'
);
assert.ok(html.includes(CELLULAR_TEXT), '缺少移动数据二次确认精确文案');
assert.ok(html.includes("lanSwitchConfirm.kind === 'CELLULAR'"), '缺少 CELLULAR 弹窗分支');
assert.ok(html.includes("lanSwitchConfirm.kind === 'MISMATCH' || lanSwitchConfirm.kind === 'CELLULAR' ? '仍要切换'"), '移动数据弹窗缺少「仍要切换」按钮文案');

class MemoryStorage {
  constructor() { this.map = new Map(); }
  getItem(k) { return this.map.has(k) ? this.map.get(k) : null; }
  setItem(k, v) { this.map.set(String(k), String(v)); }
  removeItem(k) { this.map.delete(String(k)); }
  clear() { this.map.clear(); }
}

global.setTimeout = () => 0;
global.clearTimeout = () => {};
global.setInterval = () => 0;
global.clearInterval = () => {};

const localStorageObj = new MemoryStorage();
const sessionStorageObj = new MemoryStorage();
global.localStorage = localStorageObj;
global.sessionStorage = sessionStorageObj;
global.navigator = { mediaDevices: undefined };

let currentHref = `${REMOTE_ORIGIN}/#cfg=paired-payload`;
let navigatedTo = null;
const locationObj = {
  get href() { return currentHref; },
  set href(value) {
    currentHref = new URL(String(value), currentHref).href;
    navigatedTo = currentHref;
  },
  get protocol() { return new URL(currentHref).protocol; },
  get origin() { return new URL(currentHref).origin; },
  get hostname() { return new URL(currentHref).hostname; },
  get pathname() { return new URL(currentHref).pathname; },
  get search() { return new URL(currentHref).search; },
  get hash() { return new URL(currentHref).hash; }
};

const windowObj = {
  location: locationObj,
  history: { replaceState() {}, pushState() {} },
  matchMedia: () => ({ matches: false }),
  addEventListener() {},
  removeEventListener() {},
  scrollTo() {},
  visualViewport: null,
  isSecureContext: true
};
global.window = windowObj;
global.document = {
  hidden: false,
  visibilityState: 'visible',
  addEventListener() {},
  removeEventListener() {},
  querySelector() { return null; },
  documentElement: { style: { setProperty() {} } }
};

const cryptoApi = require(path.join(webDir, 'js/crypto.js'));
windowObj.XuntingCrypto = cryptoApi;
const transport = require(path.join(webDir, 'js/transport.js'));
windowObj.XuntingTransport = transport;

vm.runInThisContext(`${appSource}\n;globalThis.__xuntingApp = xuntingApp;`, { filename: 'web-console/js/app.js' });
const xuntingApp = globalThis.__xuntingApp;

let fetchCalls = [];
let traceResponse = { ok: false, status: 404, text: async () => '' };
global.fetch = async (rawUrl) => {
  const u = new URL(String(rawUrl), currentHref);
  fetchCalls.push(u.pathname);
  if (u.pathname === '/cdn-cgi/trace') return traceResponse;
  return { ok: false, status: 404, json: async () => ({}), text: async () => '' };
};

function resetScenario(href, connectionType, lanUrl) {
  currentHref = href;
  navigatedTo = null;
  fetchCalls = [];
  traceResponse = { ok: false, status: 404, text: async () => '' };
  localStorageObj.clear();
  sessionStorageObj.clear();
  global.navigator.connection = connectionType ? { type: connectionType } : undefined;
  const app = xuntingApp();
  app.savedLanUrl = lanUrl || `${LAN_ORIGIN}/`;
  app.pairForm.lan = app.savedLanUrl;
  app.status.health.publicIp = '1.2.3.4';
  app.toasts = [];
  app.toast = function (msg) { this.toasts.push(msg); };
  return app;
}

function parseNavigated() {
  assert.ok(navigatedTo, '应触发整页跳转');
  return new URL(navigatedTo);
}

(async () => {
  // 1. 纯策略函数三场景
  assert.deepEqual(
    transport.decideLanSwitchStrategy({
      currentProtocol: 'https:',
      targetUrl: LAN_ORIGIN,
      connectionType: ''
    }),
    { action: 'direct', kind: 'CROSS_PROTOCOL', skipProbe: true, reason: 'https-to-http-lan' }
  );
  assert.deepEqual(
    transport.decideLanSwitchStrategy({
      currentProtocol: 'https:',
      targetUrl: LAN_ORIGIN,
      connectionType: 'cellular'
    }),
    { action: 'confirm', kind: 'CELLULAR', skipProbe: true, reason: 'cellular' }
  );
  assert.deepEqual(
    transport.decideLanSwitchStrategy({
      currentProtocol: 'http:',
      targetUrl: LAN_ORIGIN,
      connectionType: 'wifi'
    }),
    { action: 'probe', kind: 'SAME_PROTOCOL', skipProbe: false, reason: 'http-to-http-lan' }
  );

  // 2. https + 非移动数据切 http 局域网：跳过 fetch、不弹误报、直接跳转并保留 #cfg
  {
    const app = resetScenario(`${REMOTE_ORIGIN}/#cfg=paired-payload`, '', `${LAN_ORIGIN}/#cfg=paired-payload`);
    await app.requestSwitchToLan();
    assert.equal(fetchCalls.length, 0, 'HTTPS -> HTTP 局域网不得发起后台 fetch 探活');
    assert.equal(app.lanSwitchConfirm.open, false, '不得弹出网络不一致/无法检测误报框');
    assert.equal(app.modeSwitchingMask, true, '应展示轻量过渡遮罩');
    const u = parseNavigated();
    assert.equal(u.origin, LAN_ORIGIN);
    assert.equal(u.searchParams.get('target'), 'local');
    assert.equal(u.searchParams.get('from'), 'remote');
    assert.equal(u.hash, '#cfg=paired-payload', '必须保留配对参数 #cfg');
  }

  // 3. https + cellular：弹移动数据提醒，不发起探活；点击「仍要切换」正常跳转
  {
    const app = resetScenario(`${REMOTE_ORIGIN}/`, 'cellular', `${LAN_ORIGIN}/#cfg=keep-me`);
    await app.requestSwitchToLan();
    assert.equal(fetchCalls.length, 0, '移动数据场景不发起探活');
    assert.equal(navigatedTo, null, '确认前不得跳转');
    assert.equal(app.lanSwitchConfirm.open, true);
    assert.equal(app.lanSwitchConfirm.kind, 'CELLULAR');
    assert.equal(app.lanSwitchConfirm.targetUrl, `${LAN_ORIGIN}/#cfg=keep-me`);
    app.confirmLanSwitch();
    assert.equal(app.lanSwitchConfirm.open, false);
    const u = parseNavigated();
    assert.equal(u.origin, LAN_ORIGIN);
    assert.equal(u.searchParams.get('target'), 'local');
    assert.equal(u.searchParams.get('from'), 'remote');
    assert.equal(u.hash, '#cfg=keep-me');
  }

  // 4. http 切 http：仍执行原有连通性探活，失败时弹出二次确认
  {
    const app = resetScenario(`${LAN_ORIGIN}/`, 'wifi', `${LAN_ORIGIN}/`);
    traceResponse = { ok: false, status: 404, text: async () => '' };
    await app.requestSwitchToLan();
    assert.ok(fetchCalls.includes('/cdn-cgi/trace'), '同协议切换必须保留原有探活');
    assert.equal(navigatedTo, null, '探活失败不得直接跳转');
    assert.equal(app.lanSwitchConfirm.open, true);
    assert.equal(app.lanSwitchConfirm.kind, 'UNKNOWN');
    assert.equal(app.lanSwitchConfirm.targetUrl, `${LAN_ORIGIN}/`);
  }

  // 5. http 切 http：探活出口 IP 不一致时保留原 MISMATCH 提醒
  {
    const app = resetScenario(`${LAN_ORIGIN}/`, 'wifi', `${LAN_ORIGIN}/`);
    traceResponse = { ok: true, status: 200, text: async () => 'ip=5.6.7.8\n' };
    await app.requestSwitchToLan();
    assert.ok(fetchCalls.includes('/cdn-cgi/trace'));
    assert.equal(app.lanSwitchConfirm.open, true);
    assert.equal(app.lanSwitchConfirm.kind, 'MISMATCH');
    assert.equal(navigatedTo, null);
  }

  console.log('PASS web LAN switch HTTPS-to-HTTP v221 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
