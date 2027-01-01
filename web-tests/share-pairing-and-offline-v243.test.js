/**
 * Web v243 「分享当前连接」与「播放机离线三态兜底」全链路回归测试（Node 原生，无第三方依赖）
 * 覆盖：
 * 1. 壳版本号同步 v243（index.html / sw.js 含 qr-encoder.js / app.js）；
 * 2. UI 结构与去黑话约束（移除播放端环境行、原位替换分享入口、顶栏无新按钮、无研发黑话）；
 * 3. 「有什么分享什么」三分支（A: 远程+局域网 / B: 仅远程 / C: 仅局域网）；
 * 4. qr-encoder.js 真实 RGBA 渲染 -> jsQR.js 反解闭环（公共池短链 + 私有超长链 250+ 字符 + 纯局域网 URL）；
 * 5. 接收端边界校验（残缺私有/无效密钥 JSON 拒绝）与冷启动/hashchange 地址栏清理；
 * 6. 离线三态区分（连接中 <=6s 探测窗 / 播放机离线 + HH:mm + 重新检测 / 本机断网与重连中）；
 * 7. 账本与同步时间缓存持久化、恢复、切设备/清配对自动清理；
 * 8. 离线写操作 0ms 拦截且不跳变/不误弹成功 toast（含 updateScheduleSpeakerVol / HeadsetVol / playCloudEntry）；
 * 9. 居家直连（LOCAL）已连已认证态保护：6s 探测窗、离线条与写拦截绝不误伤。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { webcrypto } = require('crypto');

const webRoot = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(webRoot, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(webRoot, 'sw.js'), 'utf8');
const appSource = fs.readFileSync(path.join(webRoot, 'js/app.js'), 'utf8');
const jsQR = require(path.join(webRoot, 'js/vendor/jsQR.js'));
const cryptoApi = require(path.join(webRoot, 'js/crypto.js'));
const transport = require(path.join(webRoot, 'js/transport.js'));
const qrEncoder = require(path.join(webRoot, 'js/qr-encoder.js'));

// 1. 壳版本号同步 v243
assert.ok(html.includes('css/style.css?v=246'), 'index.html style.css 应为 v244');
assert.ok(html.includes('js/qr-encoder.js?v=246'), 'index.html 应引入 qr-encoder.js?v=246');
assert.ok(html.includes('js/app.js?v=246'), 'index.html app.js 应为 v244');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v246';"), 'sw.js CACHE_NAME 应为 xunting-shell-v246');
assert.ok(sw.includes('./js/qr-encoder.js?v=246'), 'sw.js 应预缓存 qr-encoder.js?v=246');
assert.ok(appSource.includes("webShellVersion: 'v246'"), 'app.js webShellVersion 应为 v244');

// 2. UI 结构与去黑话断言
const headerMatch = html.match(/<header class="topbar"[\s\S]*?<\/header>/);
assert.ok(headerMatch, '应存在顶栏 header');
const headerButtons = headerMatch[0].match(/<button\b[^>]*>/g) || [];
const globalButtons = headerButtons.filter((b) => !b.includes('plan-lib-entry') && !b.includes('sched-back-btn'));
assert.equal(globalButtons.length, 2, '顶栏全局常驻按钮数量应保持 2 个（日夜切换 + 连接胶囊），禁止新增分享等全局顶栏按钮');
assert.ok(!headerMatch[0].includes('openSharePairing'), '顶栏禁止新增分享按钮');

assert.ok(html.includes('设备 ID / 连接密钥'), '应将「设备 ID / 脱敏密钥」改为「设备 ID / 连接密钥」');
assert.ok(!html.includes('设备 ID / 脱敏密钥'), '不应残留「设备 ID / 脱敏密钥」');
assert.ok(!html.includes('播放端环境 / 输出'), '「1. 设备与地址」应移除「播放端环境 / 输出」行');
assert.ok(html.includes('分享连接到其他设备'), '应原位替换为「分享连接到其他设备」入口');
assert.ok(html.includes('二维码 / 直连链接 / 配置信息'), '入口副标题应为「二维码 / 直连链接 / 配置信息」');
assert.ok(html.includes('3. 扫码配对与线路'), '未配对区「3. 扫码配对与线路」应保持不变');

const shareModalMatch = html.match(/<!-- 分享连接到其他设备弹层[\s\S]*?<!-- 居家直连切回外出模式/);
assert.ok(shareModalMatch, '应存在分享弹层');
const bannerMatch = html.match(/<!-- 跨 4 Tab 共享[\s\S]*?<!-- ==================== TAB 1/);
assert.ok(bannerMatch, '应存在跨 Tab 离线提示条');
const newUiText = shareModalMatch[0] + '\n' + bannerMatch[0];
for (const jargon of ['MQTT', 'Schema', '脱敏', 'WSS', '凭据', 'Broker']) {
  assert.ok(!newUiText.includes(jargon), `新增用户向 UI 文案禁止出现研发黑话：${jargon}`);
}

// 辅助函数：将 QR 矩阵按真实像素（含 4 模块白边静区）渲染为 RGBA 缓冲并交给 jsQR 反解
function decodeQrWithJsQr(text, options) {
  const opts = options || {};
  const scale = opts.scale || 4;
  const quiet = opts.quietZone !== undefined ? opts.quietZone : 4;
  const matrix = qrEncoder.encodeQrMatrix(text, opts);
  const imgSize = (matrix.size + quiet * 2) * scale;
  const rgba = new Uint8ClampedArray(imgSize * imgSize * 4);
  rgba.fill(255); // 默认纯白 RGBA(255,255,255,255)
  for (let r = 0; r < matrix.size; r++) {
    for (let c = 0; c < matrix.size; c++) {
      if (matrix.modules[r * matrix.size + c] === 1) {
        const y0 = (r + quiet) * scale;
        const x0 = (c + quiet) * scale;
        for (let dy = 0; dy < scale; dy++) {
          for (let dx = 0; dx < scale; dx++) {
            const p = ((y0 + dy) * imgSize + (x0 + dx)) * 4;
            rgba[p] = 0;
            rgba[p + 1] = 0;
            rgba[p + 2] = 0;
            rgba[p + 3] = 255;
          }
        }
      }
    }
  }
  const decoded = jsQR(rgba, imgSize, imgSize, { inversionAttempts: 'attemptBoth' });
  return { decoded, matrix };
}

// 3 & 4. 「有什么分享什么」三分支 + qr-encoder.js -> jsQR 真实反解闭环红线
const validKeyB64 = Buffer.alloc(32, 0x3b).toString('base64');

// 情况 A：公共节点池 + 局域网（短链接）
const poolCfgWithLan = {
  v: 2,
  m: 'pool',
  d: 'xt-family-a1',
  k: validKeyB64,
  lan: 'http://192.168.31.88:8080',
  pub: 'https://listen.xtbox.top',
  pin: '2468',
  rev: 'rev-pool-01'
};
const bundleA = transport.buildSharePairingBundle(poolCfgWithLan, {
  remoteBase: 'https://listen.xtbox.top',
  lanUrl: 'http://192.168.31.88:8080'
});
assert.equal(bundleA.ok, true);
assert.equal(bundleA.shareKind, 'remote_and_lan');
assert.equal(bundleA.canCopyJson, true);
assert.equal(bundleA.safetyTip, '包含远控密码，仅限发给自己或家人使用，请勿发到公开群或朋友圈。');

const qrA = decodeQrWithJsQr(bundleA.shareUrl);
assert.ok(qrA.decoded && qrA.decoded.data, '情况 A 公共节点池二维码应可被 jsQR 反解');
assert.equal(qrA.decoded.data, bundleA.shareUrl);
const parsedA = transport.parsePairingInput(qrA.decoded.data);
assert.equal(parsedA.m, 'pool');
assert.equal(parsedA.d, 'xt-family-a1');
assert.equal(parsedA.k, validKeyB64);
assert.equal(parsedA.lan, 'http://192.168.31.88:8080');
assert.equal(parsedA.pub, 'https://listen.xtbox.top');
assert.equal(parsedA.pin, '2468');
assert.equal(parsedA.rev, 'rev-pool-01');
assert.equal(parsedA.wss, '');
const parsedAJson = transport.parsePairingInput(bundleA.shareJson);
assert.deepEqual(parsedAJson, parsedA, '情况 A 配置 JSON 往返解析应 100% 一致');

// 情况 B：私有节点超长链接（250+ 字符，含自定义端口/路径/特殊字符账密，无局域网）
const privateCfgNoLan = {
  v: 2,
  m: 'private',
  d: 'xt-private-long-device-99',
  k: validKeyB64,
  lan: '',
  pub: 'https://listen.xtbox.top',
  wss: 'wss://emqx-home.example-family-domain.org:8884/custom/mqtt-ws',
  u: 'parent+kid@home_01',
  p: 'P@ss!w0rd#2026&*=?/+-',
  pin: '9527',
  rev: 'rev-private-long-20261231'
};
const bundleB = transport.buildSharePairingBundle(privateCfgNoLan, {
  remoteBase: 'https://listen.xtbox.top',
  lanUrl: ''
});
assert.equal(bundleB.ok, true);
assert.equal(bundleB.shareKind, 'remote_only');
assert.equal(bundleB.canCopyJson, true);
assert.ok(bundleB.shareUrl.length >= 250, `私有超长直连链接长度应 >= 250，实际为 ${bundleB.shareUrl.length}`);
assert.equal(bundleB.safetyTip, '包含远控密码，仅限发给自己或家人使用，请勿发到公开群或朋友圈。');

const qrB = decodeQrWithJsQr(bundleB.shareUrl);
assert.ok(qrB.matrix.version >= 7, `超长链接应触发高版本 QR（>=7），实际为 V${qrB.matrix.version}`);
assert.ok(qrB.decoded && qrB.decoded.data, `情况 B 私有超长二维码（V${qrB.matrix.version}-${qrB.matrix.ecLevel}）应可被 jsQR 反解`);
assert.equal(qrB.decoded.data, bundleB.shareUrl);
const parsedB = transport.parsePairingInput(qrB.decoded.data);
assert.equal(parsedB.m, 'private');
assert.equal(parsedB.d, privateCfgNoLan.d);
assert.equal(parsedB.k, validKeyB64);
assert.equal(parsedB.lan, '');
assert.equal(parsedB.wss, privateCfgNoLan.wss);
assert.equal(parsedB.u, privateCfgNoLan.u);
assert.equal(parsedB.p, privateCfgNoLan.p);
assert.equal(parsedB.pin, privateCfgNoLan.pin);
assert.equal(parsedB.rev, privateCfgNoLan.rev);
const parsedBJson = transport.parsePairingInput(bundleB.shareJson);
assert.deepEqual(parsedBJson, parsedB, '情况 B 私有配置 JSON 往返解析应 100% 无损保真');

// 验证 SVG 渲染包含纯白静区底与合并 path
const svgB = qrEncoder.renderQrSvg(bundleB.shareUrl, { quietZone: 4 });
assert.ok(svgB.startsWith('<svg ') && svgB.includes('fill="#FFFFFF"') && svgB.includes('<path d="'), 'renderQrSvg 应生成带白底的矢量 SVG');

// 情况 C：仅局域网直连（无远程密钥）
const bundleC = transport.buildSharePairingBundle({ v: 2, m: 'pool', d: 'xt-lan-only', k: '', lan: 'http://192.168.31.88:8080' }, {
  remoteBase: 'https://listen.xtbox.top',
  lanUrl: 'http://192.168.31.88:8080'
});
assert.equal(bundleC.ok, true);
assert.equal(bundleC.shareKind, 'lan_only');
assert.equal(bundleC.shareUrl, 'http://192.168.31.88:8080');
assert.equal(bundleC.shareJson, '');
assert.equal(bundleC.canCopyJson, false);
assert.equal(bundleC.subtitle, '仅居家局域网可用 · 同一 Wi-Fi 下可直接访问');
assert.equal(bundleC.safetyTip, '仅限连接同一家庭 Wi-Fi 的设备访问。');
const qrC = decodeQrWithJsQr(bundleC.shareUrl);
assert.ok(qrC.decoded && qrC.decoded.data, '情况 C 局域网直连二维码应可被 jsQR 反解');
assert.equal(qrC.decoded.data, 'http://192.168.31.88:8080');

// 接收端边界校验：无效密钥 JSON 与残缺私有 JSON 必须拒绝
assert.throws(() => transport.parsePairingInput(JSON.stringify({ v: 2, m: 'pool', d: 'xt-bad', k: 'not-a-valid-32b-key' })), /AES 密钥无效/);
assert.throws(() => transport.parsePairingInput(JSON.stringify({ v: 2, m: 'private', d: 'xt-bad', k: validKeyB64 })), /私有模式缺少有效 WSS 地址/);

// 5. 准备模拟浏览器环境测试地址栏清理、hashchange、离线三态、缓存与写拦截
class MemoryStorage {
  constructor() { this.map = new Map(); }
  getItem(k) { return this.map.has(k) ? this.map.get(k) : null; }
  setItem(k, v) { this.map.set(String(k), String(v)); }
  removeItem(k) { this.map.delete(k); }
  clear() { this.map.clear(); }
}

const localStorage = new MemoryStorage();
const sessionStorage = new MemoryStorage();
const listeners = {};
let replaceCalls = [];
const fakeTimers = [];
let nextTid = 1;

global.crypto = webcrypto;
global.localStorage = localStorage;
global.sessionStorage = sessionStorage;
global.navigator = { onLine: true, mediaDevices: undefined };
global.setTimeout = (fn, ms) => {
  const id = nextTid++;
  fakeTimers.push({ id, fn, ms, cleared: false, fired: false });
  return id;
};
global.clearTimeout = (id) => {
  const t = fakeTimers.find((x) => x.id === id);
  if (t) t.cleared = true;
};
global.setInterval = () => 0;
global.clearInterval = () => {};
global.window = {
  location: {
    href: 'https://listen.xtbox.top/',
    origin: 'https://listen.xtbox.top',
    protocol: 'https:',
    hostname: 'listen.xtbox.top',
    pathname: '/',
    search: '',
    hash: ''
  },
  history: {
    replaceState(_state, _title, url) {
      replaceCalls.push(url);
      const u = new URL(url, 'https://listen.xtbox.top');
      global.window.location.pathname = u.pathname;
      global.window.location.search = u.search;
      global.window.location.hash = u.hash;
      global.window.location.href = u.href;
    },
    pushState() {}
  },
  addEventListener(type, fn) {
    (listeners[type] = listeners[type] || []).push(fn);
  },
  removeEventListener() {},
  matchMedia: () => ({ matches: false }),
  scrollTo() {},
  isSecureContext: true,
  XuntingCrypto: cryptoApi,
  XuntingTransport: transport,
  XuntingQrEncoder: qrEncoder
};
global.document = {
  hidden: false,
  visibilityState: 'visible',
  addEventListener() {},
  removeEventListener() {},
  querySelector() { return null; },
  documentElement: { style: { setProperty() {} } },
  body: { classList: { toggle() {} } }
};

function flushTimersByMs(targetMs) {
  const due = fakeTimers.filter((t) => !t.cleared && !t.fired && t.ms === targetMs);
  for (const t of due) {
    t.fired = true;
    t.fn();
  }
}

// 5a. 冷启动提取并清理 #cfg=
global.window.location.hash = transport.encodePairingHash(privateCfgNoLan);
const extracted = transport.extractAndClearHashPairing();
assert.equal(extracted.m, 'private');
assert.equal(global.window.location.hash, '', '冷启动解析后应立即清空地址栏 hash');
assert.ok(replaceCalls.length >= 1);

vm.runInThisContext(`${appSource}\n;globalThis.__xuntingApp = xuntingApp;`, { filename: 'web/js/app.js' });
const xuntingApp = global.__xuntingApp;

(async () => {
  // 6. 离线三态状态机（deriveConnectionUiState 纯函数 + app 实例行为）
  const sConn = transport.deriveConnectionUiState('MQTT', 'connected', false, 'EMQX 国内', true, null, { browserOnline: true, initialProbePending: true });
  assert.equal(sConn.state, 'connecting', '连上节点 6s 探测窗内应判为连接中');
  assert.equal(sConn.label, '连接中');

  const sOff = transport.deriveConnectionUiState('MQTT', 'connected', false, 'EMQX 国内', true, null, { browserOnline: true, initialProbePending: false });
  assert.equal(sOff.state, 'device_offline', '探测窗结束仍未在线应判为播放机离线');
  assert.equal(sOff.label, '播放端离线');

  const sNet = transport.deriveConnectionUiState('MQTT', 'connected', true, 'EMQX 国内', true, null, { browserOnline: false, initialProbePending: false });
  assert.equal(sNet.state, 'network_error', 'browserOnline=false 应判为网络异常，而非播放机离线');
  assert.equal(sNet.label, '网络异常');

  const sRec = transport.deriveConnectionUiState('MQTT', 'reconnecting', false, 'EMQX 国内', true, null, { browserOnline: true, initialProbePending: false });
  assert.equal(sRec.state, 'network_error', '节点重连中应判为网络异常/重连中');

  // 7. 账本与同步时间缓存持久化、恢复、切设备自动清理
  const app = xuntingApp();
  app.pairForm = transport.normalizeConfig(poolCfgWithLan);
  app.transportMode = 'MQTT';
  app.applyStats({
    todayMinutes: 42,
    weekMinutes: 180,
    totalMinutes: 900,
    globalDailyTargetMinutes: 60
  }, 'ALL');
  assert.ok(app.lastSyncAtMs > 0, 'applyStats 后应自动记录同步时间戳');
  app.markSyncedNow(new Date('2026-12-31T09:05:00+08:00').getTime());
  assert.equal(app.lastSyncTimeText(), '09:05');
  flushTimersByMs(400);
  const rawStatsCache = localStorage.getItem('xunting_cached_stats_v1');
  assert.ok(rawStatsCache, 'applyStats 后应持久化 xunting_cached_stats_v1');
  assert.ok(localStorage.getItem('xunting_last_sync_meta_v1'), '应持久化 xunting_last_sync_meta_v1');

  // 同设备冷启动恢复
  const app2 = xuntingApp();
  app2.pairForm = { d: 'xt-family-a1' };
  app2.restoreCachedSnapshots();
  assert.equal(app2.stats.todayMinutes, 42, '同设备冷启动应恢复缓存账本数据');
  assert.equal(app2.lastSyncTimeText(), '09:05', '同设备冷启动应恢复上次同步时间 HH:mm');

  // 切换新设备自动清理缓存
  const app3 = xuntingApp();
  app3.pairForm = { d: 'xt-other-device' };
  app3.restoreCachedSnapshots();
  assert.equal(app3.lastSyncTimeText(), '', '切换新设备后应丢弃并清理旧设备同步时间');
  assert.equal(localStorage.getItem('xunting_cached_stats_v1'), null, '切换新设备后应清理旧设备账本缓存');

  // 8. 离线写操作 0ms 拦截与防误弹成功提示
  let sendCalls = 0;
  app.transportMode = 'MQTT';
  app.connPhase = 'connected';
  app.deviceOnline = false;
  app.initialProbePending = false;
  app.browserOnline = true;
  app.transport = {
    disconnect() {},
    async sendCommand(action) {
      sendCalls++;
      return { ok: true, action };
    }
  };
  app.status.playing = false;
  app.status.settings = { speakerDefaultVol: 50, scheduleHeadsetVol: 30 };
  app.scheduleState.control = { isLongHoliday: false };
  const slot = { id: 11, enabled: true };

  assert.equal(app.offlineBannerState(), 'device_offline');

  await app.togglePlayPause();
  assert.equal(sendCalls, 0, '离线态 togglePlayPause 应 0ms 拦截');
  assert.equal(app.status.playing, false, '离线拦截时 playing 状态不得跳变');
  assert.equal(app.toastText, '播放端当前离线，唤醒后可操作');

  await app.runCmd('prev', 'PREV_TRACK', null, { success: '已切换上一集' });
  assert.equal(sendCalls, 0, '离线态 PREV_TRACK 应 0ms 拦截');
  assert.equal(app.toastText, '播放端当前离线，唤醒后可操作');

  await app.toggleSlotEnabled(slot, false);
  assert.equal(sendCalls, 0, '离线态 toggleSlotEnabled 应 0ms 拦截');
  assert.equal(slot.enabled, true, '离线拦截时槽位开关不得跳变');

  await app.toggleLongHoliday();
  assert.equal(sendCalls, 0, '离线态 toggleLongHoliday 应 0ms 拦截');
  assert.equal(app.scheduleState.control.isLongHoliday, false);

  await app.updateScheduleSpeakerVol(80);
  assert.equal(sendCalls, 0, '离线态 updateScheduleSpeakerVol 应 0ms 拦截');
  assert.equal(app.status.settings.speakerDefaultVol, 50, '失败/拦截时外放音量不得改变');
  assert.equal(app.toastText, '播放端当前离线，唤醒后可操作', '不得误弹「排课外放音量已设为 80%」');

  await app.updateScheduleHeadsetVol(20);
  assert.equal(sendCalls, 0, '离线态 updateScheduleHeadsetVol 应 0ms 拦截');
  assert.equal(app.status.settings.scheduleHeadsetVol, 30, '失败/拦截时耳机音量不得改变');
  assert.equal(app.toastText, '播放端当前离线，唤醒后可操作', '不得误弹「排课耳机音量已设为 20%」');

  await app.playCloudEntry({ isDirectory: false, remotePath: '/a.mp3', name: 'a.mp3' });
  assert.equal(sendCalls, 0, '离线态 playCloudEntry 应 0ms 拦截');
  assert.equal(app.toastText, '播放端当前离线，唤醒后可操作');

  // 离线态点击「重新检测」应放行只读 GET_STATUS 并恢复在线
  const recheckOk = await app.recheckDeviceOnline();
  assert.equal(recheckOk, true);
  assert.equal(sendCalls, 1, 'recheckDeviceOnline 应放行只读 GET_STATUS');
  assert.equal(app.deviceOnline, true);
  assert.equal(app.offlineBannerState(), '');

  // 8b. 6 秒探测窗超时自动切到播放机离线
  app.deviceOnline = false;
  app._startInitialProbeWindow();
  assert.equal(app.connUiState().state, 'connecting');
  assert.equal(app.offlineBannerState(), '', '6s 探测窗内不展示离线提示条');
  flushTimersByMs(6000);
  assert.equal(app.connUiState().state, 'device_offline');
  assert.equal(app.offlineBannerState(), 'device_offline');

  // 8c. 手机本机断网与播放机离线区分
  app.browserOnline = false;
  assert.equal(app.offlineBannerState(), 'browser_offline');
  app.browserOnline = true;
  app.connPhase = 'reconnecting';
  assert.equal(app.offlineBannerState(), 'network_reconnecting');

  // 9. 居家直连（LOCAL）已连已认证态绝不误拦截
  let localCalls = 0;
  const localApp = xuntingApp();
  localApp.transportMode = 'LOCAL';
  localApp.connPhase = 'connected';
  localApp.deviceOnline = false; // 故意置 false 验证 LOCAL 不受 MQTT 离线逻辑影响
  localApp.initialProbePending = true;
  localApp.browserOnline = false;
  localApp.localAuthenticated = true;
  localApp.pairForm = { v: 2, m: 'pool', d: 'xt-local', k: '', lan: 'http://192.168.31.88:8080', pub: '', wss: '', u: '', p: '', pin: '2468', rev: '' };
  localApp.transport = {
    async sendCommand(action) {
      localCalls++;
      return { ok: true, action };
    }
  };
  localApp._startInitialProbeWindow();
  assert.equal(localApp.initialProbePending, false, 'LOCAL 模式严禁开启 6s 探测窗');
  assert.equal(localApp.offlineBannerState(), '', 'LOCAL 模式绝不展示远程离线提示条');
  assert.equal(localApp.getWriteBlockInfo(), null, 'LOCAL 模式绝不拦截写操作');
  assert.equal(localApp.connUiState().level, 'ok');
  await localApp.togglePlayPause();
  await localApp.updateScheduleSpeakerVol(65);
  await localApp.toggleSlotEnabled({ id: 7, enabled: false }, true);
  assert.equal(localCalls, 3, 'LOCAL 居家直连下 3 个写操作必须全部正常发送');

  // 9b. 运行期 hashchange 热导入并清理地址栏
  await app.init();
  global.window.location.hash = transport.encodePairingHash(poolCfgWithLan);
  replaceCalls = [];
  for (const fn of (listeners.hashchange || [])) fn();
  assert.equal(global.window.location.hash, '', 'hashchange 热导入后应立即清空地址栏 hash');
  assert.ok(replaceCalls.length >= 1);

  // 9c. qr-encoder.js 非法色值注入防御
  const safeSvg = qrEncoder.renderQrSvg('https://listen.xtbox.top', {
    quietZone: 4,
    darkColor: '" onload="alert(1)',
    lightColor: 'red;expression(1)'
  });
  assert.ok(safeSvg.includes('fill="#FFFFFF"'), '非法背景色应回退 #FFFFFF');
  assert.ok(safeSvg.includes('fill="#111111"'), '非法前景色应回退 #111111');
  assert.ok(!safeSvg.includes('onload') && !safeSvg.includes('alert('), '渲染 SVG 不得包含注入属性');

  console.log('PASS share-pairing-and-offline-v243 (all scenarios + jsQR pixel roundtrip + color sanitize)');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
