// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (c) 2026 buycs (拾级伴听 / 拾级远控) — https://github.com/buycs/listen
/**
 * 统一双模传输抽象层（支持居家 Ktor HTTP + 外出公共节点池 / 私有 EMQX + AES-256-GCM + URL Hash 配对）：
 * - https: 协议直接跳过局域网 /api/info 探测，直入外出模式（MqttTransport）
 * - http: 协议优先探测同源 /api/info，命中本机局域网直连服务时切入 LocalHttpTransport（POST /api/cmd + SSE）
 * - 外出模式下所有业务 Topic（cmd / resp / status / schedules）统一走 AES-256-GCM 密文信封，online 遗嘱保持极简明文
 */
(function (root) {
  const STORAGE_KEY = 'xunting_pairing_v1';
  const LAN_URL_STORAGE_KEY = 'xunting_saved_lan_url';
  const REMOTE_URL_STORAGE_KEY = 'xunting_saved_remote_url';
  /** 品牌与内置默认端点（与 Android AppBrandConfig 保持一致） */
  const BRAND_CONFIG = Object.freeze({
    // 内置默认公网控制页地址：未手动填写、或配对 / 缓存被清除时自动以此地址兜底
    defaultRemoteUrl: 'https://listen.xtbox.top',
    remoteUrlPlaceholder: 'https://listen.xtbox.top',
  });
  const DEFAULT_REMOTE_URL = BRAND_CONFIG.defaultRemoteUrl;
  /** 历史默认公网地址：仅用于浏览器 localStorage 一次性自动迁移识别 */
  const LEGACY_DEFAULT_REMOTE_URL = 'https://listen.xunting.workers.dev';
  const AUTH_ERROR_MSG = '节点认证失败，请核对账密或重新配对';
  const KEY_ERROR_MSG = '配对密钥不匹配，请重新扫码配对';
  const PRIVATE_BACKOFF_MS = [2000, 5000, 10000, 30000];
  const PRIVATE_CONNECT_TIMEOUT_MS = 15000;
  const PROBE_TIMEOUT_MS = 3500;
  const PROBE_SETTLE_GRACE_MS = 600;
  const POOL_OFFLINE_REPROBE_DELAY_MS = 6000;
  const POOL_OFFLINE_BACKOFF_MS = [15000, 30000, 60000];
  const LWT_STALE_GUARD_MS = 12000;
  const STATUS_FRESH_WINDOW_SEC = 90;

  const CONNACK_REASONS = {
    0: '连接已接受',
    1: '协议版本不支持',
    2: '客户端 ID 被拒绝',
    3: '服务暂不可用',
    4: '用户名或密码错误',
    5: '未授权（请检查账号权限或 ACL）',
    134: '用户名或密码错误',
    135: '未授权（请检查账号权限或 ACL）'
  };

  function describeConnackCode(code) {
    const n = Number(code);
    if (!Number.isFinite(n)) return '未知返回码';
    return CONNACK_REASONS[n] ? `CONNACK ${n}（${CONNACK_REASONS[n]}）` : `CONNACK ${n}`;
  }

  function markNonReactive(obj, tag) {
    // 防止 Alpine.js / Vue reactive() 将 transport 或内部 MqttClient 包成 Proxy 破坏对象引用与事件回调
    try {
      Object.defineProperty(obj, '__v_skip', { value: true, enumerable: false, configurable: false });
      if (typeof Symbol !== 'undefined' && Symbol.toStringTag && tag) {
        Object.defineProperty(obj, Symbol.toStringTag, { value: tag, enumerable: false, configurable: false });
      }
    } catch (_) {}
    return obj;
  }

  /** 与 Android MqttNodePool.DEFAULT_NODES 保持完全一致的默认顺序（仅保留 2 个主力 EMQX 节点） */
  const PUBLIC_POOL = [
    { id: 'emqx-cn', label: 'EMQX 国内节点', host: 'broker-cn.emqx.io', wssPort: 8084, path: '/mqtt' },
    { id: 'emqx-global', label: 'EMQX 国际节点', host: 'broker.emqx.io', wssPort: 8084, path: '/mqtt' }
  ];

  /** 兼容旧版缓存：若传入已移除的旧节点 ID 或空值，平滑回退到首个主力节点（EMQX 国内节点） */
  function resolvePoolNodeOrDefault(nodeId) {
    const clean = String(nodeId || '').trim();
    return PUBLIC_POOL.find((n) => n.id === clean) || PUBLIC_POOL[0];
  }

  /** 公共池节点 ID → 顶栏短标签（与 Android ConnectionNodeLabels 保持一致） */
  const POOL_NODE_SHORT_LABELS = { 'emqx-cn': 'EMQX 国内', 'emqx-global': 'EMQX 国际' };

  /**
   * 通信节点展示短标签（与 Android 端 ConnectionNodeLabels 保持完全一致的映射）。
   * 纯函数：只依赖（传输模式, MQTT 模式, 节点 ID），不解析节点文案，
   * 公共池故障切换到另一节点时随节点 ID 实时变化。
   */
  function nodeShortLabel(transportMode, mqttMode, nodeId) {
    if (String(transportMode || '').trim().toUpperCase() === 'LOCAL') return '局域网';
    if (String(mqttMode || '').trim().toLowerCase() === 'private') return '自建节点';
    const id = String(nodeId || '').trim().toLowerCase();
    if (POOL_NODE_SHORT_LABELS[id]) return POOL_NODE_SHORT_LABELS[id];
    // 公共池尚未探测出具体节点（探测中 / 节点 ID 未知）时的兜底
    return '公共节点';
  }

  function getCrypto() {
    if (root && root.XuntingCrypto) return root.XuntingCrypto;
    if (typeof require === 'function') {
      try { return require('./crypto.js'); } catch (_) {}
    }
    return null;
  }

  function normalizeUrlBase(raw) {
    const text = String(raw || '').trim();
    if (!text) return '';
    return text.replace(/\/+$/, '');
  }

  function isLegacyDefaultRemoteUrl(raw) {
    const clean = normalizeUrlBase(raw).toLowerCase();
    return !!clean && clean === LEGACY_DEFAULT_REMOTE_URL;
  }

  /**
   * 浏览器 localStorage 一次性平滑迁移：
   * - 旧默认 workers.dev 地址（兼容末尾有无 /、大小写）→ https://listen.xtbox.top；
   * - 用户自定义自建地址严格保留不覆盖。
   */
  function migrateStoredLegacyRemoteUrls() {
    if (typeof localStorage === 'undefined') return false;
    let changed = false;
    try {
      const rawRemote = localStorage.getItem(REMOTE_URL_STORAGE_KEY);
      if (rawRemote && isLegacyDefaultRemoteUrl(rawRemote)) {
        localStorage.setItem(REMOTE_URL_STORAGE_KEY, DEFAULT_REMOTE_URL);
        changed = true;
      }
      const rawCfg = localStorage.getItem(STORAGE_KEY);
      if (rawCfg) {
        const parsed = JSON.parse(rawCfg);
        if (parsed && typeof parsed === 'object' && isLegacyDefaultRemoteUrl(parsed.pub)) {
          parsed.pub = DEFAULT_REMOTE_URL;
          localStorage.setItem(STORAGE_KEY, JSON.stringify(parsed));
          changed = true;
        }
      }
    } catch (_) {}
    return changed;
  }

  /**
   * 「切回外出」的目标公网地址（纯函数，便于 Node 单测）：
   * 已记忆地址 > 配对表单地址 > 内置默认地址；局域网直连地址一律跳过，避免原地跳回局域网页。
   * 旧默认 workers.dev 视为未自定义，自动让位于新默认地址或表单中的自定义地址。
   */
  function resolveRemoteUrl(savedUrl, formUrl) {
    const rawSaved = normalizeUrlBase(savedUrl);
    const saved = rawSaved && !isLegacyDefaultRemoteUrl(rawSaved) ? normalizeRemoteUrl(savedUrl) : '';
    if (saved) return saved;
    const form = normalizeRemoteUrl(formUrl);
    if (form) return form;
    return DEFAULT_REMOTE_URL;
  }

  /** 局域网直连地址（http + 私网 / 本机主机名）不能被当作公网远控地址记忆，否则「切回外出」会原地跳回局域网页 */
  function isLanUrl(raw) {
    const text = String(raw || '').trim();
    if (!/^http:\/\//i.test(text)) return false;
    let host = '';
    try {
      host = new URL(text).hostname.toLowerCase();
    } catch (_) {
      return false;
    }
    if (!host) return false;
    return host === 'localhost' || host.endsWith('.local') || host.endsWith('.lan') ||
      host === '[::1]' || /^\[f[cd]/.test(host) || /^\[fe[89ab]/.test(host) ||
      /^127\./.test(host) || /^10\./.test(host) || /^192\.168\./.test(host) ||
      /^172\.(1[6-9]|2\d|3[01])\./.test(host) || /^169\.254\./.test(host);
  }

  /**
   * 规范化可记忆的公网远控地址：去掉首尾空白与末尾斜杠；局域网直连地址一律视为无效（返回空串）。
   * 用于清理旧版本在「默认公网地址为空」期间把局域网地址误存为远控地址的缓存。
   */
  function normalizeRemoteUrl(raw) {
    const clean = normalizeUrlBase(raw);
    if (!clean || isLanUrl(clean)) return '';
    if (isLegacyDefaultRemoteUrl(clean)) return DEFAULT_REMOTE_URL;
    return clean;
  }

  function loadSavedLanUrl() {
    try {
      if (typeof localStorage === 'undefined') return '';
      const direct = normalizeUrlBase(localStorage.getItem(LAN_URL_STORAGE_KEY));
      if (direct) return direct;
      const cfg = loadSavedConfig();
      return normalizeUrlBase(cfg && cfg.lan);
    } catch (_) {
      return '';
    }
  }

  function saveLanUrl(url) {
    const clean = normalizeUrlBase(url);
    if (!clean || typeof localStorage === 'undefined') return '';
    try {
      localStorage.setItem(LAN_URL_STORAGE_KEY, clean);
      const raw = localStorage.getItem(STORAGE_KEY);
      if (raw) {
        const parsed = normalizeConfig(JSON.parse(raw));
        if (parsed.lan !== clean) {
          parsed.lan = clean;
          localStorage.setItem(STORAGE_KEY, JSON.stringify(parsed));
        }
      }
    } catch (_) {}
    return clean;
  }

  function loadSavedRemoteUrl() {
    try {
      if (typeof localStorage === 'undefined') return DEFAULT_REMOTE_URL;
      migrateStoredLegacyRemoteUrls();
      // 旧版本可能把局域网地址误存为远控地址：一律忽略，回退内置默认公网地址
      const direct = normalizeRemoteUrl(localStorage.getItem(REMOTE_URL_STORAGE_KEY));
      if (direct) return direct;
      const cfg = loadSavedConfig();
      return normalizeRemoteUrl(cfg && cfg.pub) || DEFAULT_REMOTE_URL;
    } catch (_) {
      return DEFAULT_REMOTE_URL;
    }
  }

  function saveRemoteUrl(url) {
    const clean = normalizeRemoteUrl(url);
    if (!clean || typeof localStorage === 'undefined') return '';
    try {
      localStorage.setItem(REMOTE_URL_STORAGE_KEY, clean);
      const raw = localStorage.getItem(STORAGE_KEY);
      if (raw) {
        const parsed = normalizeConfig(JSON.parse(raw));
        if (parsed.pub !== clean) {
          parsed.pub = clean;
          localStorage.setItem(STORAGE_KEY, JSON.stringify(parsed));
        }
      }
    } catch (_) {}
    return clean;
  }

  function loadSavedConfig() {
    try {
      if (typeof localStorage === 'undefined') return null;
      migrateStoredLegacyRemoteUrls();
      const raw = localStorage.getItem(STORAGE_KEY);
      if (!raw) return null;
      return normalizeConfig(JSON.parse(raw));
    } catch (_) {
      return null;
    }
  }

  /**
   * 局域网直连模式下通过 PIN 校验换取完整配对链接（用于居家 -> 外出免二次扫码跳转）
   */
  async function fetchLocalPairing(pin) {
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 3000);
      const res = await fetch('/api/pairing', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: String(pin || '').trim() }),
        signal: ctrl.signal
      });
      clearTimeout(timer);
      let data = null;
      try { data = await res.json(); } catch (_) {}
      if (res.ok && data && data.ok && data.pairingUrl) {
        return {
          ok: true,
          pairingUrl: data.pairingUrl,
          remoteUrl: data.remoteUrl || '',
          lanUrl: data.lanUrl || '',
          pairingRevision: data.pairingRevision || ''
        };
      }
      return {
        ok: false,
        status: res.status,
        error: (data && data.error) || (res.status === 401 ? 'PIN_INVALID' : 'PAIRING_FETCH_FAILED')
      };
    } catch (_) {
      return { ok: false, status: 0, error: 'NETWORK_ERROR' };
    }
  }

  function saveConfig(cfg) {
    if (typeof localStorage === 'undefined') return;
    const normalized = normalizeConfig(cfg);
    localStorage.setItem(STORAGE_KEY, JSON.stringify(normalized));
    if (normalized.lan) localStorage.setItem(LAN_URL_STORAGE_KEY, normalizeUrlBase(normalized.lan));
    if (normalized.pub) localStorage.setItem(REMOTE_URL_STORAGE_KEY, normalizeUrlBase(normalized.pub));
  }

  function clearConfig() {
    if (typeof localStorage === 'undefined') return;
    localStorage.removeItem(STORAGE_KEY);
  }

  /** 从 Cloudflare /cdn-cgi/trace 纯文本解析出口 IP */
  function parseCloudflareTraceIp(body) {
    if (!body) return '';
    const lines = String(body).split(/\r?\n/);
    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (line.toLowerCase().startsWith('ip=')) {
        const ip = line.slice(3).trim();
        if (ip && !/\s/.test(ip) && (ip.includes('.') || ip.includes(':'))) {
          return ip;
        }
      }
    }
    return '';
  }

  /** 请求同源 /cdn-cgi/trace 获取当前控制端公网出口 IP（默认 2 秒超时） */
  async function fetchClientPublicIp(timeoutMs) {
    const ms = Number(timeoutMs) > 0 ? Number(timeoutMs) : 2000;
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), ms);
      const res = await fetch('/cdn-cgi/trace', {
        method: 'GET',
        cache: 'no-store',
        signal: ctrl.signal
      });
      clearTimeout(timer);
      if (!res.ok) return '';
      const text = await res.text();
      return parseCloudflareTraceIp(text);
    } catch (_) {
      return '';
    }
  }

  /**
   * 切换局域网直连前的同网校验结果：
   * - MATCH：两端出口 IP 均非空且相等，直接无弹窗跳转
   * - MISMATCH：两端出口 IP 均非空且不相等，弹出网络不一致软警告（允许用户选择仍要切换）
   * - UNKNOWN：无法获取当前控制端出口 IP 或播放端尚未上报 publicIp，弹出无法检测外网软警告
   */
  function evaluateLanSwitchCheck(clientIp, devicePublicIp) {
    const c = String(clientIp || '').trim();
    const d = String(devicePublicIp || '').trim();
    if (!c || !d) return 'UNKNOWN';
    return c === d ? 'MATCH' : 'MISMATCH';
  }

  /**
   * 点击「居家模式」切换局域网直连的前置策略（纯函数，便于 Node 单测）：
   * 1. 明确处于移动蜂窝网络（navigator.connection.type === 'cellular'）→ 弹出移动数据二次确认；
   * 2. HTTPS 页面切 HTTP 私有局域网 → 跳过会被 Mixed Content / PNA 拦截的后台 fetch 探活，直接整页跳转；
   * 3. HTTP 页面切 HTTP 局域网 → 保留原有连通性探活及不可达/不一致时的二次确认弹窗。
   * 返回 { action: 'confirm' | 'direct' | 'probe', kind, skipProbe, reason }。
   */
  function decideLanSwitchStrategy(options) {
    const opts = options || {};
    const currentProtocol = String(opts.currentProtocol || '').trim().toLowerCase();
    const targetUrl = String(opts.targetUrl || '').trim();
    let targetProtocol = '';
    try {
      targetProtocol = new URL(targetUrl, 'http://localhost/').protocol.toLowerCase();
    } catch (_) {
      targetProtocol = /^https:\/\//i.test(targetUrl)
        ? 'https:'
        : (/^http:\/\//i.test(targetUrl) ? 'http:' : '');
    }
    const targetIsLan = isLanUrl(targetUrl);
    const connectionType = String(opts.connectionType || '').trim().toLowerCase();
    if (connectionType === 'cellular' || opts.cellular === true) {
      return { action: 'confirm', kind: 'CELLULAR', skipProbe: true, reason: 'cellular' };
    }
    if (currentProtocol === 'https:' && targetProtocol === 'http:' && targetIsLan) {
      return { action: 'direct', kind: 'CROSS_PROTOCOL', skipProbe: true, reason: 'https-to-http-lan' };
    }
    if (currentProtocol === 'http:' && targetProtocol === 'http:' && targetIsLan) {
      return { action: 'probe', kind: 'SAME_PROTOCOL', skipProbe: false, reason: 'http-to-http-lan' };
    }
    return { action: 'probe', kind: 'SAME_PROTOCOL', skipProbe: false, reason: 'legacy-probe' };
  }

  /**
   * 处理 xunting/{id}/online 消息时的防覆写判定：
   * - 带时间戳的 online:true / online:false 必须不早于当前已知最新时间戳；
   * - Broker LWT 遗嘱（ts <= 0）若在刚收到有效在线/心跳后的保护窗（12s）内到达，判定为旧半开会话被踢的滞后遗嘱，忽略不覆写。
   */
  function evaluateOnlineEvent(state, incoming, nowMs) {
    const cur = state || {};
    const now = Number(nowMs) || Date.now();
    const incomingOnline = !!(incoming && incoming.online);
    const incomingTs = Number(incoming && incoming.ts) || 0;
    const prevTs = Number(cur.lastOnlineTs) || 0;
    const prevAtMs = Number(cur.lastOnlineReceivedAtMs) || 0;

    if (incomingOnline) {
      if (incomingTs > 0 && prevTs > 0 && incomingTs < prevTs) {
        return { apply: false, reason: 'stale_online_ts' };
      }
      return {
        apply: true,
        online: true,
        lastOnlineTs: Math.max(prevTs, incomingTs),
        lastOnlineReceivedAtMs: now
      };
    }

    // 主动下线（带真实秒级时间戳）
    if (incomingTs > 0) {
      if (prevTs > 0 && incomingTs < prevTs) {
        return { apply: false, reason: 'stale_offline_ts' };
      }
      return {
        apply: true,
        online: false,
        lastOnlineTs: incomingTs,
        lastOnlineReceivedAtMs: prevAtMs
      };
    }

    // LWT 遗嘱（ts === 0）：若刚确认在线不久，忽略滞后到达的旧连接 LWT，防止在线/离线反复闪烁
    if (cur.deviceOnline && prevAtMs > 0 && (now - prevAtMs) <= LWT_STALE_GUARD_MS) {
      return { apply: false, reason: 'stale_lwt_guard' };
    }
    return {
      apply: true,
      online: false,
      lastOnlineTs: prevTs,
      lastOnlineReceivedAtMs: prevAtMs
    };
  }

  /**
   * 单调递增版本号校验（防旧包回弹 + 防 App 重启后旧版本锁死）：
   * - incoming.bootId 与 state.bootId 均非空且不同 → 判定播放端 App 已重启，重置本地版本并放行；
   * - 同 bootId（或任一缺省 bootId）下，若 rev 均 > 0 且 incoming.rev < state.rev → 丢弃旧包；
   * - 无 rev 时退化按毫秒级 tsMs 判断，若 incoming.tsMs < state.tsMs → 丢弃旧包。
   */
  function evaluateMonotonicVersion(state, incoming) {
    const cur = state || {};
    const curBoot = String(cur.bootId || '').trim();
    const curRev = Number(cur.rev) || 0;
    const curTsMs = Number(cur.tsMs) || 0;
    const incBoot = String((incoming && incoming.bootId) || '').trim();
    const incRev = Number(incoming && incoming.rev) || 0;
    const incTsMs = Number(incoming && incoming.tsMs) || 0;

    if (incBoot && curBoot && incBoot !== curBoot) {
      return {
        accept: true,
        reset: true,
        bootId: incBoot,
        rev: incRev > 0 ? incRev : 0,
        tsMs: incTsMs > 0 ? incTsMs : 0
      };
    }

    if (incRev > 0 && curRev > 0 && incRev < curRev) {
      return { accept: false, reset: false, reason: 'stale_rev', bootId: curBoot, rev: curRev, tsMs: curTsMs };
    }
    if (incRev === 0 && incTsMs > 0 && curTsMs > 0 && incTsMs < curTsMs) {
      return { accept: false, reset: false, reason: 'stale_tsMs', bootId: curBoot, rev: curRev, tsMs: curTsMs };
    }

    return {
      accept: true,
      reset: false,
      bootId: incBoot || curBoot,
      rev: incRev > 0 ? Math.max(curRev, incRev) : curRev,
      tsMs: incTsMs > 0 ? Math.max(curTsMs, incTsMs) : curTsMs
    };
  }

  /**
   * 收到已通过 AES-256-GCM 解密校验的 status 心跳包时，判断是否足够新鲜以自愈在线态：
   * - 严禁被关机前数小时遗留的陈旧 Retained status 误判在线；
   * - 若 ts 严格递增（会话内新产生）或距当前时间不超过 90 秒，视为实时有效心跳并自愈在线。
   */
  function canHealOnlineFromStatus(snapshot, lastStatusTs, nowSec) {
    const ts = Number(snapshot && snapshot.ts) || 0;
    if (ts <= 0) return false;
    const prev = Number(lastStatusTs) || 0;
    if (prev > 0 && ts > prev) return true;
    const now = Number(nowSec) || Math.floor(Date.now() / 1000);
    return Math.abs(now - ts) <= STATUS_FRESH_WINDOW_SEC;
  }

  /**
   * 公共池多节点并发探活择优：
   * - 优先选出 deviceOnline === true 且 onlineTs 最新的节点，防止被已离开旧节点残留的较老 Retained 抢跑误锁；
   * - 均不在线时回退首个已成功连通的节点。
   */
  function pickBestProbeCandidate(entries) {
    const list = Array.isArray(entries) ? entries : [];
    const onlineOnes = list.filter((e) => e && e.connected && e.deviceOnline);
    if (onlineOnes.length > 0) {
      onlineOnes.sort((a, b) => {
        const diff = (Number(b.onlineTs) || 0) - (Number(a.onlineTs) || 0);
        if (diff !== 0) return diff;
        return (Number(a.order) || 0) - (Number(b.order) || 0);
      });
      return onlineOnes[0];
    }
    return list.find((e) => e && e.connected) || null;
  }

  function genReqId() {
    return 'r_' + Date.now().toString(36) + '_' + Math.random().toString(36).slice(2, 7);
  }

  function isMqttAuthError(err) {
    if (!err) return false;
    const code = Number(err.code !== undefined ? err.code : err.reasonCode);
    if (code === 4 || code === 5 || code === 134 || code === 135) return true;
    const msg = String(err.message || err).toLowerCase();
    return msg.includes('not authorized') ||
      msg.includes('not_authorized') ||
      msg.includes('bad username or password') ||
      msg.includes('bad user name or password') ||
      msg.includes('bad_user_name_or_password');
  }

  function buildPrivateWssUrl(b) {
    if (!b || !b.h) return '';
    const host = String(b.h).trim();
    const port = Number(b.p) || 8084;
    const rawPath = b.path ? String(b.path).trim() : '';
    const path = (!rawPath || rawPath === '/')
      ? '/mqtt'
      : (rawPath.startsWith('/') ? rawPath : '/' + rawPath);
    return `wss://${host}:${port}${path}`;
  }

  function parsePrivateWssUrl(wss) {
    if (!wss) return null;
    const trimmed = String(wss).trim();
    if (!trimmed) return null;
    try {
      const u = new URL(trimmed.includes('://') ? trimmed : 'wss://' + trimmed);
      const rawPath = u.pathname && u.pathname !== '' && u.pathname !== '/' ? u.pathname : '/mqtt';
      return {
        h: u.hostname,
        p: Number(u.port) || 8084,
        path: rawPath
      };
    } catch (_) {
      return null;
    }
  }

  /**
   * 局域网直连模式下通过 PIN 校验换取完整配对链接（用于居家 -> 外出免二次扫码跳转）
   */
  async function fetchLocalPairing(pin) {
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 3000);
      const res = await fetch('/api/pairing', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: String(pin || '').trim() }),
        signal: ctrl.signal
      });
      clearTimeout(timer);
      let data = null;
      try { data = await res.json(); } catch (_) {}
      if (res.ok && data && data.ok && data.pairingUrl) {
        return {
          ok: true,
          pairingUrl: data.pairingUrl,
          remoteUrl: data.remoteUrl || '',
          lanUrl: data.lanUrl || '',
          pairingRevision: data.pairingRevision || ''
        };
      }
      return {
        ok: false,
        status: res.status,
        error: (data && data.error) || (res.status === 401 ? 'PIN_INVALID' : 'PAIRING_FETCH_FAILED')
      };
    } catch (_) {
      return { ok: false, status: 0, error: 'NETWORK_ERROR' };
    }
  }

  /**
   * 将任意来源（v2 URL Hash / 旧版 v1 JSON / 本地存储）规范化为统一配置对象
   */
  function normalizeConfig(obj) {
    const src = obj || {};
    const mode = src.m === 'private' || (!src.m && (src.wss || (src.b && src.b.h))) ? 'private' : 'pool';
    const bFromObj = src.b && typeof src.b === 'object' ? src.b : null;
    const parsedWss = src.wss ? parsePrivateWssUrl(src.wss) : null;
    const b = parsedWss
      ? { ...(bFromObj || {}), h: parsedWss.h, p: parsedWss.p, path: parsedWss.path }
      : bFromObj;
    const wss = b ? buildPrivateWssUrl(b) : String(src.wss || '').trim();
    // 兼容 src.u / src.p 与紧凑载荷 b.u / b.w：避免空字符串覆盖 b 中携带的真实账密
    const hasExplicitU = typeof src.u === 'string' && src.u.trim() !== '';
    const hasExplicitP = typeof src.p === 'string' && src.p !== '';
    const u = hasExplicitU ? src.u : (bFromObj && bFromObj.u !== undefined ? bFromObj.u : (src.u || ''));
    const p = hasExplicitP ? src.p : (bFromObj && bFromObj.w !== undefined ? bFromObj.w : (src.p || ''));
    return {
      v: src.v || 2,
      m: mode,
      d: String(src.d || src.deviceId || '').trim(),
      k: String(src.k || src.aesKey || '').trim(),
      lan: normalizeUrlBase(src.lan || src.lanUrl || ''),
      pub: normalizeRemoteUrl(src.pub || src.remoteUrl || src.publicWebUrl || ''),
      wss: String(wss || '').trim(),
      u: String(u || '').trim(),
      p: String(p || ''),
      pin: String(src.pin || '').trim(),
      rev: String(src.rev || src.pairingRevision || '').trim()
    };
  }

  /**
   * 构造与 encodePairingHash 完全同构的紧凑 v2 配对对象（私有模式无有效地址时返回 null）
   */
  function buildCompactPairingObject(cfg) {
    const cryptoApi = getCrypto();
    const n = normalizeConfig(cfg);
    if (!n.d || !cryptoApi || !cryptoApi.isValidKeyBase64(n.k)) return null;
    const compact = { v: 2, m: n.m, d: n.d, k: n.k };
    if (n.lan) compact.lan = n.lan;
    if (n.pub) compact.pub = n.pub;
    if (n.pin) compact.pin = n.pin;
    if (n.rev) compact.rev = n.rev;
    if (n.m === 'private') {
      const parsed = parsePrivateWssUrl(n.wss);
      if (!parsed) return null;
      compact.b = { h: parsed.h, p: parsed.p, u: n.u || '', w: n.p || '', path: parsed.path || '/mqtt' };
    }
    return compact;
  }

  /**
   * 编码为紧凑 v2 `#cfg=<base64url>`（用于居家切外出免二次扫码携带参数）
   * 私有模式缺少有效 WSS 时返回空串，严禁生成缺少 b 的残缺 hash。
   */
  function encodePairingHash(cfg) {
    const cryptoApi = getCrypto();
    const n = normalizeConfig(cfg);
    if (!n.d || !n.k || !cryptoApi) return '';
    const compact = { v: 2, m: n.m, d: n.d, k: n.k };
    if (n.lan) compact.lan = n.lan;
    if (n.pub) compact.pub = n.pub;
    if (n.pin) compact.pin = n.pin;
    if (n.rev) compact.rev = n.rev;
    if (n.m === 'private') {
      const parsed = parsePrivateWssUrl(n.wss);
      if (!parsed) return '';
      compact.b = { h: parsed.h, p: parsed.p, u: n.u || '', w: n.p || '', path: parsed.path || '/mqtt' };
    }
    return '#cfg=' + cryptoApi.encodeBase64UrlUtf8(JSON.stringify(compact));
  }

  /**
   * 生成「分享连接到其他设备」数据包（遵循“有什么分享什么”原则）：
   * - 情况 A（有远程 + 有局域网）：完整 #cfg= 直连链接 + 同构 JSON（含 lan / pin / 远程参数）
   * - 情况 B（仅有远程、无局域网）：不含 lan 的 #cfg= 直连链接 + 同构 JSON
   * - 情况 C（仅有局域网、无有效远程配置）：不报错拦截，降级为纯局域网直连分享，隐藏配置 JSON 按钮
   */
  function buildSharePairingBundle(cfg, options) {
    const opts = options || {};
    const cryptoApi = getCrypto();
    const forceLanOnly = opts.forceLanOnly === true;
    const n = normalizeConfig(cfg);
    const cleanLan = normalizeUrlBase(opts.lanUrl !== undefined ? opts.lanUrl : n.lan);
    const privateNodeOk = n.m !== 'private' || !!parsePrivateWssUrl(n.wss);
    const hasRemote = !forceLanOnly && Boolean(n.d && cryptoApi && cryptoApi.isValidKeyBase64(n.k) && privateNodeOk);

    if (hasRemote) {
      const remoteBase = normalizeUrlBase(resolveRemoteUrl(opts.remoteBase, n.pub));
      const fullCfg = {
        ...n,
        lan: cleanLan || '',
        pub: remoteBase || n.pub || ''
      };
      const compact = buildCompactPairingObject(fullCfg);
      const hash = encodePairingHash(fullCfg);
      if (!compact || !hash || !remoteBase) {
        return { ok: false, error: '当前连接信息不完整，请先重新配对后再分享' };
      }
      const lineLabel = n.m === 'private' ? '私有 EMQX' : '公共节点池';
      const shareKind = cleanLan ? 'remote_and_lan' : 'remote_only';
      return {
        ok: true,
        shareKind,
        mode: n.m,
        deviceId: n.d,
        shareUrl: remoteBase + '/' + hash,
        shareJson: JSON.stringify(compact, null, 2),
        canCopyJson: true,
        subtitle: `设备 ${n.d} · ${lineLabel}`,
        safetyTip: '包含远控密码，仅限发给自己或家人使用，请勿发到公开群或朋友圈。'
      };
    }

    if (cleanLan) {
      return {
        ok: true,
        shareKind: 'lan_only',
        mode: 'local',
        deviceId: n.d || '',
        shareUrl: cleanLan,
        shareJson: '',
        canCopyJson: false,
        subtitle: '仅居家局域网可用 · 同一 Wi-Fi 下可直接访问',
        safetyTip: '仅限连接同一家庭 Wi-Fi 的设备访问。'
      };
    }

    return { ok: false, error: '暂无可分享的连接信息，请先完成设备配对' };
  }

  /**
   * 判定命令是否为只读/探活类动作（离线拦截时仅放行只读命令）
   */
  const READ_ONLY_ACTIONS = new Set([
    'GET_STATUS',
    'GET_SCHEDULE_STATE',
    'GET_STATS',
    'GET_DAY_LOGS',
    'LIST_LOCAL_DIR',
    'LIST_CLOUD_DIR',
    'LIST_PLAN_TRACKS',
    'LIST_DOWNLOADS',
    'LIST_DOWNLOAD_TASKS',
    'PREVIEW_STEP',
    'PREVIEW_CACHE_CLOUD_DIR',
    'PREVIEW_DELETE_LOCAL_PATH'
  ]);

  function isReadOnlyAction(action) {
    const clean = String(action || '').trim().toUpperCase();
    return READ_ONLY_ACTIONS.has(clean);
  }

  /** 私有模式配置必须能解析出有效 WSS，杜绝残缺私有载荷被应用 */
  function assertValidPairingConfig(cfg) {
    if (cfg && cfg.m === 'private' && !parsePrivateWssUrl(cfg.wss)) {
      throw new Error('私有模式缺少有效 WSS 地址');
    }
    return cfg;
  }

  /**
   * 安全合并：残缺私有载荷（m=private 但 wss 无效/为空）绝不覆盖现有配置；
   * - 不同 deviceId：仅保留站点级 pub，绝不串用旧设备的 pin / k / lan / rev / wss / u / p；
   * - 同 deviceId 切换 MQTT 模式：严格采用 incoming 的 m / k / rev 与节点配置，仅保留同设备 lan / pub / pin；
   * - 同 deviceId 同模式：仅缺失的 d/k/lan/pub/pin/rev 回退沿用 existing。
   */
  function mergePairingConfig(existing, incoming) {
    const base = normalizeConfig(existing);
    const inc = normalizeConfig(incoming);
    if (inc.m === 'private' && !parsePrivateWssUrl(inc.wss)) {
      return { ok: false, error: '私有模式缺少有效 WSS 地址', cfg: base };
    }
    if (!inc.d) {
      return { ok: false, error: '配对信息缺少设备 ID', cfg: base };
    }
    const poolClear = inc.m === 'pool' ? { wss: '', u: '', p: '' } : {};
    const sameDevice = !base.d || base.d === inc.d;
    if (!sameDevice) {
      const switched = normalizeConfig({
        ...inc,
        pub: inc.pub || base.pub,
        ...poolClear
      });
      return { ok: true, error: '', cfg: switched };
    }
    const sameMode = base.m === inc.m;
    if (!sameMode) {
      const modeSwitched = normalizeConfig({
        ...inc,
        d: inc.d || base.d,
        lan: inc.lan || base.lan,
        pub: inc.pub || base.pub,
        pin: inc.pin || base.pin,
        ...poolClear
      });
      return { ok: true, error: '', cfg: modeSwitched };
    }
    const merged = normalizeConfig({
      ...inc,
      d: inc.d || base.d,
      k: inc.k || base.k,
      lan: inc.lan || base.lan,
      pub: inc.pub || base.pub,
      pin: inc.pin || base.pin,
      rev: inc.rev || base.rev,
      ...poolClear
    });
    return { ok: true, error: '', cfg: merged };
  }

  /**
   * 解析用户输入的任意配对字符串：
   * 1. 完整 URL（如 https://listen.example.com/#cfg=...）
   * 2. 纯片段（#cfg=... 或 cfg=...）
   * 3. 旧版/新版 JSON 文本
   */
  function parsePairingInput(raw) {
    const text = String(raw || '').trim();
    if (!text) throw new Error('配对内容为空');

    const cryptoApi = getCrypto();
    const hashIdx = text.indexOf('#cfg=');
    if (hashIdx >= 0 || text.startsWith('cfg=')) {
      const encoded = (hashIdx >= 0 ? text.slice(hashIdx + 5) : text.slice(4)).split('&')[0].trim();
      if (!cryptoApi) throw new Error('缺少加密解码模块');
      const jsonStr = cryptoApi.decodeBase64UrlUtf8(encoded);
      const parsed = JSON.parse(jsonStr);
      const cfg = normalizeConfig(parsed);
      if (!cfg.d) throw new Error('配对信息缺少设备 ID');
      if (!cryptoApi.isValidKeyBase64(cfg.k)) throw new Error('配对信息 AES 密钥无效');
      return assertValidPairingConfig(cfg);
    }

    if (text.startsWith('{')) {
      const parsed = JSON.parse(text);
      const cfg = normalizeConfig(parsed);
      if (!cfg.d) throw new Error('配对 JSON 缺少设备 ID');
      if (cryptoApi && !cryptoApi.isValidKeyBase64(cfg.k)) throw new Error('配对信息 AES 密钥无效');
      return assertValidPairingConfig(cfg);
    }

    // 尝试按纯 Base64URL 解析
    if (cryptoApi) {
      const jsonStr = cryptoApi.decodeBase64UrlUtf8(text);
      const parsed = JSON.parse(jsonStr);
      const cfg = normalizeConfig(parsed);
      if (!cfg.d) throw new Error('配对信息缺少设备 ID');
      if (!cryptoApi.isValidKeyBase64(cfg.k)) throw new Error('配对信息 AES 密钥无效');
      return assertValidPairingConfig(cfg);
    }
    throw new Error('无法识别的配对格式');
  }

  /**
   * 清理地址栏中的 #cfg= 敏感参数（优先 replaceState，异常时降级清空 hash）
   */
  function clearLocationHashSafely() {
    try {
      if (window.history && window.history.replaceState) {
        window.history.replaceState(null, '', window.location.pathname + window.location.search);
        return;
      }
    } catch (_) {}
    try {
      if (window.location) window.location.hash = '';
    } catch (_) {}
  }

  /**
   * 启动时从 location.hash 提取 #cfg= 并立即用 history.replaceState 擦除地址栏中的敏感密钥
   */
  function extractAndClearHashPairing() {
    if (typeof window === 'undefined' || !window.location) return null;
    const hash = window.location.hash || '';
    if (!hash.includes('cfg=')) return null;
    try {
      const cfg = parsePairingInput(hash);
      if (cfg.m === 'private' && !parsePrivateWssUrl(cfg.wss)) {
        throw new Error('私有模式缺少有效 WSS 地址');
      }
      const existing = loadSavedConfig();
      let finalCfg = cfg;
      if (existing) {
        const merged = mergePairingConfig(existing, cfg);
        if (!merged.ok) {
          throw new Error(merged.error || '配对链接解析失败');
        }
        finalCfg = merged.cfg;
      }
      saveConfig(finalCfg);
      clearLocationHashSafely();
      return finalCfg;
    } catch (err) {
      // 解析失败也尽快清理无效 hash，避免污染地址栏
      clearLocationHashSafely();
      return { _parseError: err && err.message ? err.message : '配对链接解析失败' };
    }
  }

  /**
   * 统一连接 UI 状态推导（纯函数，供 UI 与 Node.js 自动化测试复用）
   * 第 7 参数 runtimeOpts 可选：{ browserOnline, initialProbePending }（完全向后兼容旧 6 参数调用）
   * 返回 { level: 'ok'|'warn'|'offline'|'error', state?, label, detail, controlsDisabled }
   */
  function deriveConnectionUiState(transportMode, connPhase, deviceOnline, activeNodeLabel, paired, localAuth, runtimeOpts) {
    if (transportMode === 'LOCAL') {
      const auth = localAuth && typeof localAuth === 'object' ? localAuth : {};
      const pinPresent = auth.pinPresent === true;
      const authenticated = auth.authenticated === true;
      const pinInvalid = auth.pinInvalid === true;
      if (!pinPresent) {
        return {
          level: 'warn',
          label: '待输 PIN',
          detail: '请输入播放端 4 位 PIN 完成局域网认证',
          controlsDisabled: true
        };
      }
      if (authenticated && connPhase === 'connected') {
        return { level: 'ok', label: '居家已连', detail: '居家局域网直连中', controlsDisabled: false };
      }
      if (connPhase === 'connecting' || connPhase === 'reconnecting') {
        return { level: 'warn', label: '直连连接中', detail: '正在连接居家局域网…', controlsDisabled: false };
      }
      if (connPhase !== 'connected') {
        return { level: 'error', label: '直连异常', detail: '居家局域网服务未响应', controlsDisabled: true };
      }
      if (pinInvalid) {
        return {
          level: 'error',
          label: 'PIN 无效',
          detail: 'PIN 码不正确，请在播放端「系统设置 → 远程控制」查看',
          controlsDisabled: true
        };
      }
      return {
        level: 'warn',
        label: '待输 PIN',
        detail: '请点击「检测连接」验证当前 PIN 完成局域网认证',
        controlsDisabled: true
      };
    }

    const opts = runtimeOpts && typeof runtimeOpts === 'object' ? runtimeOpts : {};
    const browserOnline = opts.browserOnline !== false;
    const initialProbePending = opts.initialProbePending === true;

    // 远程控制硬错误优先：认证/密钥错误、非 HTTPS
    if (connPhase === 'auth_error') {
      return { level: 'error', state: 'auth_error', label: '认证失败', detail: AUTH_ERROR_MSG, controlsDisabled: true };
    }
    if (connPhase === 'key_error') {
      return { level: 'error', state: 'key_error', label: '密钥不匹配', detail: KEY_ERROR_MSG, controlsDisabled: true };
    }
    if (connPhase === 'crypto_unavailable') {
      return { level: 'error', state: 'crypto_unavailable', label: '需 HTTPS', detail: '加密通道需在 HTTPS 域名下使用', controlsDisabled: true };
    }
    if (!paired) {
      return { level: 'offline', state: 'unpaired', label: '未配对', detail: '请扫码或粘贴配对链接', controlsDisabled: true };
    }
    // 浏览器本机断网：与播放机离线明确区分
    if (!browserOnline) {
      return {
        level: 'error',
        state: 'network_error',
        label: '网络异常',
        detail: '当前手机网络已断开，恢复后自动重连',
        controlsDisabled: true
      };
    }
    // 建连中，或刚连上节点仍处于 <=6 秒首次状态探测宽限窗内：保持「连接中」态防误报离线
    if (connPhase === 'connecting' || (connPhase === 'connected' && !deviceOnline && initialProbePending)) {
      const nodeTip = activeNodeLabel ? `（${activeNodeLabel}）` : '';
      return {
        level: 'warn',
        state: 'connecting',
        label: '连接中',
        detail: `正在连接播放端${nodeTip}…`,
        controlsDisabled: true
      };
    }
    // 节点不可达 / 断线重连中：与播放机离线明确区分
    if (connPhase === 'reconnecting' || connPhase === 'error') {
      return {
        level: 'warn',
        state: 'network_error',
        label: '网络重连中',
        detail: '网络连接异常，正在自动重连…',
        controlsDisabled: true
      };
    }
    if (connPhase === 'connected') {
      if (deviceOnline) {
        const nodeTip = activeNodeLabel ? ` · ${activeNodeLabel}` : '';
        return { level: 'ok', state: 'online', label: '远程已连', detail: `远程控制已连接${nodeTip}`, controlsDisabled: false };
      }
      return { level: 'offline', state: 'device_offline', label: '播放端离线', detail: '播放端当前离线', controlsDisabled: true };
    }
    return { level: 'offline', state: 'offline', label: '未连接', detail: '远程连接未建立', controlsDisabled: true };
  }

  class LocalHttpTransport {
    constructor(pin, callbacks) {
      markNonReactive(this, 'XuntingLocalHttpTransport');
      this.mode = 'LOCAL';
      this.pin = String(pin || '').trim();
      this.cb = callbacks;
      this.es = null;
    }

    setPin(pin) {
      this.pin = String(pin || '').trim();
    }

    connect() {
      this.disconnect();
      this.cb.onConnState('connecting', '连接本地局域网服务...', '局域网直连');
      const es = new EventSource('/api/events');
      this.es = es;

      es.onopen = () => {
        this.cb.onConnState('connected', '本地局域网直连', '局域网直连');
      };
      es.onerror = () => {
        this.cb.onConnState('reconnecting', '本地服务重连中...', '局域网直连');
      };
      es.addEventListener('online', (e) => {
        try { this.cb.onOnline(JSON.parse(e.data)); } catch (_) {}
      });
      es.addEventListener('status', (e) => {
        try { this.cb.onStatus(JSON.parse(e.data)); } catch (_) {}
      });
      es.addEventListener('schedules', (e) => {
        try { this.cb.onSchedules(JSON.parse(e.data)); } catch (_) {}
      });
    }

    disconnect() {
      if (this.es) {
        this.es.close();
        this.es = null;
      }
    }

    async sendCommand(action, payload) {
      const req = {
        reqId: genReqId(),
        pin: this.pin,
        action,
        payload: payload || null
      };
      if (payload && typeof payload === 'object' && payload.scheduleSchemaVersion != null) {
        req.scheduleSchemaVersion = Number(payload.scheduleSchemaVersion);
      }
      const notifyAuth = (ok, error) => {
        if (this.cb && typeof this.cb.onLocalAuthResult === 'function') {
          try { this.cb.onLocalAuthResult(!!ok, error || ''); } catch (_) {}
        }
      };
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 10000);
      try {
        const resp = await fetch('/api/cmd', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(req),
          signal: ctrl.signal
        });
        if (resp.status === 401) {
          let errData = null;
          try { errData = await resp.json(); } catch (_) {}
          const code = (errData && errData.error) || 'PIN_INVALID';
          notifyAuth(false, code === 'PIN_INVALID' ? 'PIN_INVALID' : 'HTTP_401');
          throw new Error(code === 'PIN_INVALID' ? 'PIN_INVALID' : 'HTTP 401');
        }
        if (!resp.ok) throw new Error('HTTP ' + resp.status);
        const data = await resp.json();
        if (!data.ok) {
          const code = data.error || '指令执行失败';
          if (code === 'PIN_INVALID' || code === 'HTTP_401' || code === '401') {
            notifyAuth(false, 'PIN_INVALID');
          }
          const err = new Error(code);
          err.errorCode = data.errorCode || '';
          err.data = data.data != null ? data.data : null;
          throw err;
        }
        notifyAuth(true, '');
        return data.data;
      } catch (e) {
        if ((e && e.name === 'AbortError') || ctrl.signal.aborted) {
          throw new Error('设备响应超时，请确认播放端在线');
        }
        throw e;
      } finally {
        clearTimeout(timer);
      }
    }
  }

  class MqttTransport {
    constructor(cfg, callbacks) {
      markNonReactive(this, 'XuntingMqttTransport');
      this.mode = 'MQTT';
      this.cfg = normalizeConfig(cfg);
      this.cb = callbacks;
      this.client = null;
      this.pending = new Map();
      this.authFailed = false;
      this.keyFailed = false;
      this.closed = false;
      this.connecting = false;
      this.connectSeq = 0;
      this.deviceOnline = false;
      this.lastOnlineTs = 0;
      this.lastOnlineReceivedAtMs = 0;
      this.lastStatusTs = 0;
      this.statusVer = { bootId: '', rev: 0, tsMs: 0 };
      this.scheduleVer = { bootId: '', rev: 0, tsMs: 0 };
      this.activeNodeLabel = '';
      // 当前实际承载连接的节点 ID（emqx-cn / emqx-global / private），供顶栏精确展示节点短标签
      this.activeNodeId = '';
      this.lastDisconnectDetail = '';
      this.lastConnackCode = null;
      this.reconnectTimer = null;
      this.offlineReprobeTimer = null;
      this.offlineReprobeAttempt = 0;
      this.retryAttempt = 0;
      this.probeClients = [];
      this.boundVisibility = this._onVisibilityOrOnline.bind(this);
    }

    isConnecting() {
      return !!this.connecting;
    }

    isConnected() {
      return !!(this.client && this.client.connected);
    }

    connect() {
      // 防重入：若已有连接正在建立或已连通且未被显式断开，避免重复建连掐断正在进行的 WSS 握手
      if (!this.closed && (this.connecting || (this.client && this.client.connected))) {
        console.info('[XuntingMQTT] 忽略重复 connect() 调用（当前已连接或正在握手中）');
        return;
      }
      this.disconnect();
      this.closed = false;
      this.authFailed = false;
      this.keyFailed = false;
      this.connecting = false;
      this.deviceOnline = false;
      this.lastOnlineTs = 0;
      this.lastOnlineReceivedAtMs = 0;
      this.lastStatusTs = 0;
      this.statusVer = { bootId: '', rev: 0, tsMs: 0 };
      this.scheduleVer = { bootId: '', rev: 0, tsMs: 0 };
      this.lastDisconnectDetail = '';
      this.lastConnackCode = null;
      this.offlineReprobeAttempt = 0;
      this.retryAttempt = 0;
      this.connectSeq++;

      if (!root.mqtt) {
        this.cb.onConnState('error', 'mqtt.min.js 未加载', '');
        return;
      }
      if (!this.cfg.d) {
        this.cb.onConnState('unconfigured', '请先扫码或配置设备', '');
        return;
      }
      const cryptoApi = getCrypto();
      if (!cryptoApi || !cryptoApi.isSupported()) {
        this.cb.onConnState('crypto_unavailable', '请通过 HTTPS 公网地址打开以启用 AES-256 端到端加密', '');
        return;
      }
      if (!cryptoApi.isValidKeyBase64(this.cfg.k)) {
        this.keyFailed = true;
        this.cb.onConnState('key_error', KEY_ERROR_MSG, '');
        return;
      }

      this._attachResumeListeners();

      if (this.cfg.m === 'private') {
        if (!this.cfg.wss) {
          this.cb.onConnState('unconfigured', '缺少私有 EMQX WSS 地址', '');
          return;
        }
        this._connectPrivate(this.connectSeq);
      } else {
        this._probeAndConnectPool(this.connectSeq);
      }
    }

    _attachResumeListeners() {
      if (typeof document !== 'undefined') {
        document.removeEventListener('visibilitychange', this.boundVisibility);
        document.addEventListener('visibilitychange', this.boundVisibility);
      }
      if (typeof window !== 'undefined') {
        window.removeEventListener('online', this.boundVisibility);
        window.addEventListener('online', this.boundVisibility);
      }
    }

    _detachResumeListeners() {
      if (typeof document !== 'undefined') {
        document.removeEventListener('visibilitychange', this.boundVisibility);
      }
      if (typeof window !== 'undefined') {
        window.removeEventListener('online', this.boundVisibility);
      }
    }

    _onVisibilityOrOnline() {
      if (this.closed || this.authFailed || this.keyFailed) return;
      if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
      // 正在握手中绝不打断（避免切回页面时掐断刚完成 101 升级的连接或正在进行的探活）
      if (this.connecting) {
        console.info('[XuntingMQTT] 页面恢复前台时连接仍在握手中，保持当前连接不中断');
        return;
      }
      if (this.client && this.client.connected) {
        // 公共节点池模式下，若当前仍处于「设备离线」（可能播控机已切去备用节点），回前台立即重探一次追查新节点
        if (this.cfg.m !== 'private' && !this.deviceOnline) {
          console.info('[XuntingMQTT] 公共池模式回前台且设备离线，触发一次跨节点重探');
          this._clearOfflineReprobeTimer();
          this.offlineReprobeAttempt = 0;
          clearTimeout(this.reconnectTimer);
          const seq = ++this.connectSeq;
          this._probeAndConnectPool(seq);
          return;
        }
        // 已连接且设备在线时切回前台由 app.js 的 refreshVisibleState() 统一发一次 GET_STATUS，避免重复拉取
        return;
      }
      // 断开状态切回前台或网络恢复：立即清退避并秒连
      this._clearOfflineReprobeTimer();
      this.offlineReprobeAttempt = 0;
      clearTimeout(this.reconnectTimer);
      this.retryAttempt = 0;
      const seq = ++this.connectSeq;
      if (this.cfg.m === 'private') {
        this._connectPrivate(seq);
      } else {
        this._probeAndConnectPool(seq);
      }
    }

    _clearOfflineReprobeTimer() {
      if (this.offlineReprobeTimer) {
        clearTimeout(this.offlineReprobeTimer);
        this.offlineReprobeTimer = null;
      }
    }

    /**
     * 仅限公共节点池模式：当常开页面收到 online:false（或本轮探活全池均未命中 online:true）时，
     * 先延迟 6s 确认非瞬断；若持续离线则关闭旧连接并重新探活，连续未命中按 15s -> 30s -> 60s 退避防风暴。
     */
    _schedulePoolOfflineReprobe(seq, customDelayMs) {
      if (this.closed || this.cfg.m === 'private' || seq !== this.connectSeq) return;
      if (this.offlineReprobeTimer) return;
      let delayMs;
      if (typeof customDelayMs === 'number') {
        delayMs = customDelayMs;
      } else {
        const idx = Math.min(this.offlineReprobeAttempt, POOL_OFFLINE_BACKOFF_MS.length - 1);
        delayMs = POOL_OFFLINE_BACKOFF_MS[idx];
        this.offlineReprobeAttempt++;
      }
      console.info(`[XuntingMQTT] 公共池模式设备离线，计划 ${delayMs / 1000}s 后跨节点重探`);
      this.offlineReprobeTimer = setTimeout(() => {
        this.offlineReprobeTimer = null;
        if (this.closed || this.cfg.m === 'private' || this.deviceOnline || this.connecting) return;
        if (seq !== this.connectSeq) return;
        console.info('[XuntingMQTT] 延迟重探到期仍离线，关闭旧连接并重新探活公共节点池');
        const nextSeq = ++this.connectSeq;
        this._destroyClientOnly();
        this._probeAndConnectPool(nextSeq);
      }, delayMs);
    }

    _buildPrivateConnectOptions() {
      const safeDev = String(this.cfg.d || 'dev').replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 16) || 'dev';
      const opts = {
        clientId: `xunting-web-${safeDev}-${Math.random().toString(16).slice(2, 8)}`,
        clean: true,
        protocolId: 'MQTT',
        protocolVersion: 4,
        reconnectPeriod: 0, // 由本层按 2s->5s->10s->30s 指数退避与鉴权熔断统一接管
        connectTimeout: PRIVATE_CONNECT_TIMEOUT_MS,
        keepalive: 45,
        timerVariant: 'native'
      };
      if (typeof this.cfg.u === 'string' && this.cfg.u.length > 0) {
        opts.username = this.cfg.u;
      }
      if (typeof this.cfg.p === 'string' && this.cfg.p.length > 0) {
        opts.password = this.cfg.p;
      }
      return opts;
    }

    _connectPrivate(seq) {
      if (this.closed || this.authFailed || seq !== this.connectSeq) return;
      if (this.connecting && this.client) {
        console.info('[XuntingMQTT] _connectPrivate 已有在途握手，跳过重入');
        return;
      }
      const wss = this.cfg.wss;
      const parsed = parsePrivateWssUrl(wss);
      const label = parsed ? `私有节点 ${parsed.h}` : '私有 EMQX';
      this.activeNodeLabel = label;
      this.activeNodeId = 'private';
      this.connecting = true;
      this.lastConnackCode = null;
      this.lastDisconnectDetail = '';
      this.cb.onConnState(this.retryAttempt === 0 ? 'connecting' : 'reconnecting', `连接 ${label}...`, label);

      this._destroyClientOnly();
      const opts = this._buildPrivateConnectOptions();
      console.info('[XuntingMQTT] 开始连接私有节点', {
        url: wss,
        clientId: opts.clientId,
        clean: opts.clean,
        protocolVersion: opts.protocolVersion,
        connectTimeout: opts.connectTimeout,
        hasUsername: Boolean(opts.username),
        hasPassword: Boolean(opts.password)
      });

      let client;
      try {
        client = root.mqtt.connect(wss, opts);
      } catch (err) {
        this.connecting = false;
        const msg = `私有 WSS 地址或参数无效：${err && err.message ? err.message : String(err)}`;
        console.error('[XuntingMQTT] mqtt.connect 同步抛出异常:', err);
        this.lastDisconnectDetail = msg;
        this.cb.onConnState('error', msg, label);
        return;
      }
      this.client = client;

      let hadConnected = false;
      let reconnectScheduled = false;

      const triggerPrivateReconnect = (reasonText) => {
        if (this.closed || this.authFailed || seq !== this.connectSeq || this.client !== client) return;
        if (reconnectScheduled) return;
        reconnectScheduled = true;
        this.connecting = false;
        this._schedulePrivateReconnect(seq, label, reasonText);
      };

      client.on('packetreceive', (packet) => {
        if (seq !== this.connectSeq || this.client !== client) return;
        if (packet && packet.cmd === 'connack') {
          const code = packet.returnCode !== undefined ? packet.returnCode : packet.reasonCode;
          this.lastConnackCode = code;
          const desc = describeConnackCode(code);
          if (Number(code) === 0) {
            console.info('[XuntingMQTT] 收到 CONNACK 成功:', { code, sessionPresent: packet.sessionPresent });
          } else {
            console.error('[XuntingMQTT] Broker 拒绝连接:', { code, desc, packet });
            this.lastDisconnectDetail = `Broker 拒绝连接：${desc}`;
            if (isMqttAuthError({ code })) {
              this.authFailed = true;
              this.connecting = false;
              const authDetail = `${AUTH_ERROR_MSG}（${desc}）`;
              this.disconnect();
              this.cb.onConnState('auth_error', authDetail, label);
            }
          }
        }
      });

      client.on('connect', (connack) => {
        if (this.closed || seq !== this.connectSeq || this.client !== client) return;
        hadConnected = true;
        this.connecting = false;
        this.retryAttempt = 0;
        this.lastDisconnectDetail = '';
        console.info('[XuntingMQTT] 私有节点连接建立成功:', {
          url: wss,
          clientId: opts.clientId,
          returnCode: connack && (connack.returnCode !== undefined ? connack.returnCode : connack.reasonCode)
        });
        this._bindActiveClientTopics(client, label);
      });

      client.on('error', (err) => {
        if (this.closed || seq !== this.connectSeq || this.client !== client) return;
        const code = err && (err.code !== undefined ? err.code : err.reasonCode);
        const rawMsg = err && err.message ? err.message : String(err || '未知错误');
        const detail = code !== undefined ? `${rawMsg}（${describeConnackCode(code)}）` : rawMsg;
        console.error('[XuntingMQTT] 私有节点连接错误:', { code, message: rawMsg, err });
        this.lastDisconnectDetail = detail;

        if (isMqttAuthError(err)) {
          this.authFailed = true;
          this.connecting = false;
          const authDetail = `${AUTH_ERROR_MSG}（${code !== undefined ? describeConnackCode(code) : rawMsg}）`;
          this.disconnect();
          this.cb.onConnState('auth_error', authDetail, label);
          return;
        }
        triggerPrivateReconnect(detail);
      });

      client.on('close', () => {
        if (this.closed || this.authFailed || seq !== this.connectSeq || this.client !== client) return;
        const reason = this.lastDisconnectDetail || (
          this.lastConnackCode !== null && Number(this.lastConnackCode) !== 0
            ? `Broker 拒绝连接：${describeConnackCode(this.lastConnackCode)}`
            : (!hadConnected
              ? 'WebSocket 握手或 MQTT 认证后被服务端关闭（请核对用户名、密码与 /mqtt 路径）'
              : '连接已断开')
        );
        console.warn('[XuntingMQTT] 私有节点连接关闭:', {
          hadConnected,
          lastConnackCode: this.lastConnackCode,
          reason
        });
        this.lastDisconnectDetail = reason;
        triggerPrivateReconnect(reason);
      });
    }

    _schedulePrivateReconnect(seq, label, reasonText) {
      if (this.closed || this.authFailed || seq !== this.connectSeq) return;
      clearTimeout(this.reconnectTimer);
      const waitMs = PRIVATE_BACKOFF_MS[Math.min(this.retryAttempt, PRIVATE_BACKOFF_MS.length - 1)];
      this.retryAttempt++;
      const reasonSuffix = reasonText ? ` · ${reasonText}` : '';
      this.cb.onConnState('reconnecting', `公网节点重连中（${label}，${waitMs / 1000}s 后）${reasonSuffix}`, label);
      this.reconnectTimer = setTimeout(() => {
        if (!this.closed && !this.authFailed && seq === this.connectSeq) {
          this._connectPrivate(seq);
        }
      }, waitMs);
    }

    /** 当前实际承载连接的节点 ID：emqx-cn / emqx-global / private；公共池探测中或未连接时为空串 */
    getActiveNodeId() {
      return this.activeNodeId || '';
    }

    /**
     * 模式 1 公共节点池并发探活（仅 m === 'pool' 使用，私有模式绝不走此分支）：
     * - 并发探测全部 2 个主力公共节点（EMQX 国内 / EMQX 国际，单轮 3.5s 超时）；
     * - 锁定首个收到 online:true Retained 消息的节点并立刻关闭其他连接；
     * - 若全部节点均无 online:true，保持连接在首个成功连通的节点上并显示「播放端离线」。
     */
    async _probeAndConnectPool(seq) {
      if (this.closed || seq !== this.connectSeq) return;
      this.connecting = true;
      // 重新探活期间节点未定：清空旧节点 ID，待锁定胜出节点后再回填，保证顶栏节点标签与实际连接一致
      this.activeNodeId = '';
      this._destroyClientOnly();
      this._destroyProbes();
      this.cb.onConnState('connecting', '正在探测公共节点池…', '公共节点池');

      const candidates = PUBLIC_POOL.map((n) => ({
        id: n.id,
        url: `wss://${n.host}:${n.wssPort}${n.path}`,
        label: n.label
      }));
      const winner = await this._raceProbeBatch(candidates);
      if (this.closed || seq !== this.connectSeq) {
        if (winner && winner.client) try { winner.client.end(true); } catch (_) {}
        return;
      }

      if (winner && winner.client) {
        this._adoptWinner(winner, seq);
      } else {
        this.connecting = false;
        // 全部主力节点暂不可达，按指数退避重试
        const waitMs = PRIVATE_BACKOFF_MS[Math.min(this.retryAttempt, PRIVATE_BACKOFF_MS.length - 1)];
        this.retryAttempt++;
        this.cb.onConnState('reconnecting', `公共节点池暂不可达，${waitMs / 1000}s 后重试…`, '公共节点池');
        clearTimeout(this.reconnectTimer);
        this.reconnectTimer = setTimeout(() => {
          if (!this.closed && seq === this.connectSeq) this._probeAndConnectPool(seq);
        }, waitMs);
      }
    }

    _raceProbeBatch(candidates) {
      const base = `xunting/${this.cfg.d}`;
      return new Promise((resolve) => {
        let settled = false;
        let graceTimer = null;
        let remaining = candidates.length;
        const probes = [];

        const finish = (winner) => {
          if (settled) return;
          settled = true;
          clearTimeout(overallTimer);
          if (graceTimer) { clearTimeout(graceTimer); graceTimer = null; }
          const picked = winner || pickBestProbeCandidate(probes);
          for (const item of probes) {
            if (!picked || item.client !== picked.client) {
              try { item.client.end(true); } catch (_) {}
            }
          }
          this.probeClients = this.probeClients.filter((c) => picked && c === picked.client);
          resolve(picked);
        };

        const checkEarlySettle = () => {
          if (settled) return;
          const alive = probes.filter((p) => !p.dead);
          if (alive.length === 0) {
            finish(null);
            return;
          }
          // 所有仍在存活探测的节点都已收到 online 状态（或已明确报在线），直接择优结算无需等满宽限期
          const allReportedOnlineTopic = alive.every((p) => p.onlineReceived);
          if (allReportedOnlineTopic && alive.some((p) => p.deviceOnline)) {
            finish(null);
          }
        };

        const overallTimer = setTimeout(() => {
          finish(null);
        }, PROBE_TIMEOUT_MS);

        candidates.forEach((cand, order) => {
          const c = root.mqtt.connect(cand.url, {
            clientId: `xunting-probe-${Math.random().toString(16).slice(2, 10)}`,
            clean: true,
            protocolId: 'MQTT',
            protocolVersion: 4,
            reconnectPeriod: 0,
            connectTimeout: PROBE_TIMEOUT_MS - 300,
            keepalive: 45,
            timerVariant: 'native'
          });
          const entry = {
            client: c,
            id: cand.id,
            label: cand.label,
            order,
            connected: false,
            dead: false,
            onlineReceived: false,
            deviceOnline: false,
            onlineTs: 0,
            buffered: []
          };
          probes.push(entry);
          this.probeClients.push(c);

          const markDead = () => {
            if (entry.dead || settled) return;
            entry.dead = true;
            entry.connected = false;
            try { c.end(true); } catch (_) {}
            remaining--;
            if (remaining <= 0) {
              finish(null);
            } else {
              checkEarlySettle();
            }
          };

          c.on('connect', () => {
            if (settled) {
              try { c.end(true); } catch (_) {}
              return;
            }
            entry.connected = true;
            c.subscribe([`${base}/online`, `${base}/status`, `${base}/schedules`, `${base}/resp/+`], { qos: 1 });
          });

          c.on('message', (topic, buf) => {
            if (settled) return;
            const text = buf.toString();
            entry.buffered.push({ topic, text });
            if (topic === `${base}/online`) {
              try {
                const parsed = JSON.parse(text);
                entry.onlineReceived = true;
                entry.onlineTs = Number(parsed && parsed.ts) || 0;
                entry.deviceOnline = !!(parsed && parsed.online === true);
                if (entry.deviceOnline && !graceTimer) {
                  // 首个节点报在线后短等 600ms 让另一节点回报时间戳，避免旧节点残留 Retained 抢跑误锁
                  graceTimer = setTimeout(() => finish(null), PROBE_SETTLE_GRACE_MS);
                }
                checkEarlySettle();
              } catch (_) {}
            }
          });

          c.on('error', markDead);
          c.on('close', () => {
            if (!entry.connected) markDead();
          });
        });
      });
    }

    _adoptWinner(winner, seq) {
      if (this.closed || seq !== this.connectSeq) {
        if (winner && winner.client) try { winner.client.end(true); } catch (_) {}
        return;
      }
      this.connecting = false;
      this.retryAttempt = 0;
      this._clearOfflineReprobeTimer();
      const client = winner.client;
      const label = winner.label;
      this.client = client;
      this.activeNodeLabel = label;
      this.activeNodeId = winner.id || '';
      this.lastOnlineTs = 0;
      this.lastOnlineReceivedAtMs = 0;
      this.lastStatusTs = 0;
      this.statusVer = { bootId: '', rev: 0, tsMs: 0 };
      this.scheduleVer = { bootId: '', rev: 0, tsMs: 0 };
      this.deviceOnline = !!winner.deviceOnline;
      if (winner.deviceOnline) {
        this.offlineReprobeAttempt = 0;
        this.lastOnlineTs = Number(winner.onlineTs) || 0;
        this.lastOnlineReceivedAtMs = Date.now();
      }

      // 移除探活期旧监听并挂接正式消息与断线重连监听
      client.removeAllListeners('message');
      client.removeAllListeners('error');
      client.removeAllListeners('close');

      this.cb.onConnState('connected', winner.deviceOnline ? `已连接 ${label}` : `公网已连（${label}）· 播放端离线`, label);
      if (!winner.deviceOnline) {
        this.cb.onOnline({ online: false });
        // 全池探活未命中 online:true 时按 15s -> 30s -> 60s 退避重探，防止设备真关机时死循环风暴
        this._schedulePoolOfflineReprobe(seq);
      }

      client.on('message', (topic, buf) => {
        this._handleMessage(topic, buf.toString());
      });
      client.on('error', (err) => {
        if (this.closed || seq !== this.connectSeq || this.client !== client) return;
        console.warn('[XuntingMQTT] 公共节点连接异常:', err);
        this._schedulePoolReconnect(seq, label);
      });
      client.on('close', () => {
        if (this.closed || seq !== this.connectSeq || this.client !== client) return;
        console.warn('[XuntingMQTT] 公共节点连接关闭:', label);
        this._schedulePoolReconnect(seq, label);
      });

      // 重放探活期间已经收到的 Retained 消息（online / status / schedules）
      for (const msg of winner.buffered || []) {
        this._handleMessage(msg.topic, msg.text);
      }
    }

    _schedulePoolReconnect(seq, label) {
      if (this.closed || seq !== this.connectSeq) return;
      this.connecting = false;
      clearTimeout(this.reconnectTimer);
      const waitMs = PRIVATE_BACKOFF_MS[Math.min(this.retryAttempt, PRIVATE_BACKOFF_MS.length - 1)];
      this.retryAttempt++;
      this.cb.onConnState('reconnecting', `公网节点重连中（${label}，${waitMs / 1000}s 后）…`, label);
      this.reconnectTimer = setTimeout(() => {
        if (!this.closed && seq === this.connectSeq) this._probeAndConnectPool(seq);
      }, waitMs);
    }

    _bindActiveClientTopics(client, label) {
      const base = `xunting/${this.cfg.d}`;
      this.cb.onConnState('connected', `已连接 ${label}`, label);
      client.subscribe([
        `${base}/online`,
        `${base}/status`,
        `${base}/schedules`,
        `${base}/resp/+`
      ], { qos: 1 });
      client.removeAllListeners('message');
      client.on('message', (topic, messageBuf) => {
        this._handleMessage(topic, messageBuf.toString());
      });
    }

    async _handleMessage(topic, rawText) {
      const base = `xunting/${this.cfg.d}`;
      // 在线状态遗嘱主题保持极简明文，并做时间戳/LWT 防覆写校验
      if (topic === `${base}/online`) {
        try {
          const parsed = JSON.parse(rawText);
          const decision = evaluateOnlineEvent(
            {
              deviceOnline: this.deviceOnline,
              lastOnlineTs: this.lastOnlineTs,
              lastOnlineReceivedAtMs: this.lastOnlineReceivedAtMs
            },
            parsed,
            Date.now()
          );
          if (!decision.apply) {
            console.info('[XuntingMQTT] 忽略过期/滞后在线事件:', decision.reason, parsed);
            return;
          }
          this.deviceOnline = decision.online;
          this.lastOnlineTs = decision.lastOnlineTs;
          this.lastOnlineReceivedAtMs = decision.lastOnlineReceivedAtMs;
          if (decision.online) {
            this._clearOfflineReprobeTimer();
            this.offlineReprobeAttempt = 0;
          } else if (this.cfg.m !== 'private' && this.client && this.client.connected) {
            // 公共池模式收到有效离线事件：延迟 6s 确认非瞬断后再关闭旧连接跨节点重探
            this._schedulePoolOfflineReprobe(this.connectSeq, POOL_OFFLINE_REPROBE_DELAY_MS);
          }
          this.cb.onOnline(parsed);
        } catch (_) {}
        return;
      }

      // 业务通道统一 AES-256-GCM 解密
      const cryptoApi = getCrypto();
      let plainText;
      try {
        plainText = await cryptoApi.decryptEnvelope(rawText, this.cfg.k);
      } catch (_) {
        this.keyFailed = true;
        this.cb.onConnState('key_error', KEY_ERROR_MSG, this.activeNodeLabel);
        return;
      }

      if (this.keyFailed) {
        this.keyFailed = false;
        this.cb.onConnState('connected', `已连接 ${this.activeNodeLabel}`, this.activeNodeLabel);
      }

      let parsed = null;
      try { parsed = JSON.parse(plainText); } catch (_) { return; }

      if (topic === `${base}/status`) {
        const ver = evaluateMonotonicVersion(this.statusVer, parsed);
        if (ver.reset) {
          this.statusVer = { bootId: ver.bootId, rev: ver.rev, tsMs: ver.tsMs };
          this.scheduleVer = { bootId: ver.bootId, rev: 0, tsMs: 0 };
          this.lastStatusTs = 0;
        } else if (!ver.accept) {
          return;
        } else {
          this.statusVer = { bootId: ver.bootId, rev: ver.rev, tsMs: ver.tsMs };
        }
        const statusTs = Number(parsed && parsed.ts) || 0;
        const nowMs = Date.now();
        const nowSec = Math.floor(nowMs / 1000);
        const fresh = canHealOnlineFromStatus(parsed, this.lastStatusTs, nowSec);
        if (statusTs > this.lastStatusTs) {
          this.lastStatusTs = statusTs;
        }
        if (fresh) {
          this.lastOnlineTs = Math.max(this.lastOnlineTs, statusTs);
          this.lastOnlineReceivedAtMs = nowMs;
          if (!this.deviceOnline) {
            // 收到有效、新鲜的加密心跳包：自愈恢复在线态，避免因滞后 LWT 卡死在「播放端离线」
            console.info('[XuntingMQTT] 收到新鲜 status 心跳，自愈恢复在线状态 (ts=' + statusTs + ')');
            this.deviceOnline = true;
            this._clearOfflineReprobeTimer();
            this.offlineReprobeAttempt = 0;
            this.cb.onOnline({ online: true, ts: statusTs, healedByStatus: true });
          }
        }
        this.cb.onStatus(parsed);
      } else if (topic === `${base}/schedules`) {
        const ver = evaluateMonotonicVersion(this.scheduleVer, parsed);
        if (ver.reset) {
          this.scheduleVer = { bootId: ver.bootId, rev: ver.rev, tsMs: ver.tsMs };
          this.statusVer = { bootId: ver.bootId, rev: 0, tsMs: 0 };
          this.lastStatusTs = 0;
        } else if (!ver.accept) {
          return;
        } else {
          this.scheduleVer = { bootId: ver.bootId, rev: ver.rev, tsMs: ver.tsMs };
        }
        this.cb.onSchedules(parsed);
      } else if (topic.startsWith(`${base}/resp/`)) {
        const reqId = topic.slice(`${base}/resp/`.length);
        const waiter = this.pending.get(reqId);
        if (waiter) {
          clearTimeout(waiter.timer);
          this.pending.delete(reqId);
          if (parsed.ok) waiter.resolve(parsed.data);
          else {
            const err = new Error(parsed.error || '设备返回错误');
            err.errorCode = parsed.errorCode || '';
            err.data = parsed.data != null ? parsed.data : null;
            waiter.reject(err);
          }
        }
      }
    }

    _destroyClientOnly() {
      if (this.client) {
        const old = this.client;
        this.client = null;
        try {
          if (typeof old.removeAllListeners === 'function') {
            old.removeAllListeners();
            old.on('error', () => {});
          }
          old.end(true);
        } catch (_) {}
      }
    }

    _destroyProbes() {
      const list = this.probeClients.splice(0);
      for (const c of list) {
        try {
          if (typeof c.removeAllListeners === 'function') {
            c.removeAllListeners();
            c.on('error', () => {});
          }
          c.end(true);
        } catch (_) {}
      }
    }

    disconnect() {
      this.closed = true;
      this.connecting = false;
      this.deviceOnline = false;
      this.connectSeq++;
      clearTimeout(this.reconnectTimer);
      this._clearOfflineReprobeTimer();
      this._detachResumeListeners();
      this._destroyProbes();
      this._destroyClientOnly();
      for (const [, w] of this.pending.entries()) {
        clearTimeout(w.timer);
        w.reject(new Error('连接已断开'));
      }
      this.pending.clear();
    }

    sendCommand(action, payload) {
      // 用户主动操作时重置公共池离线退避计数
      if (this.cfg.m !== 'private') {
        this.offlineReprobeAttempt = 0;
      }
      return new Promise(async (resolve, reject) => {
        if (!this.client || !this.client.connected) {
          reject(new Error('尚未连接到远程节点'));
          return;
        }
        const cryptoApi = getCrypto();
        if (!cryptoApi || !cryptoApi.isValidKeyBase64(this.cfg.k)) {
          reject(new Error(KEY_ERROR_MSG));
          return;
        }
        const reqId = genReqId();
        const reqObj = {
          reqId,
          pin: this.cfg.pin || '',
          action,
          payload: payload || null
        };
        if (payload && typeof payload === 'object' && payload.scheduleSchemaVersion != null) {
          reqObj.scheduleSchemaVersion = Number(payload.scheduleSchemaVersion);
        }
        const plainBody = JSON.stringify(reqObj);

        let encryptedBody;
        try {
          encryptedBody = await cryptoApi.encryptEnvelope(plainBody, this.cfg.k);
        } catch (err) {
          reject(err);
          return;
        }

        const timer = setTimeout(() => {
          this.pending.delete(reqId);
          reject(new Error('设备响应超时，请确认播放端在线'));
        }, 12000);

        this.pending.set(reqId, { resolve, reject, timer });

        const base = `xunting/${this.cfg.d}`;
        this.client.publish(`${base}/cmd`, encryptedBody, { qos: 1 }, (err) => {
          if (err) {
            clearTimeout(timer);
            this.pending.delete(reqId);
            reject(err);
          }
        });
      });
    }
  }

  async function fetchLocalInfo(timeoutMs) {
    const ms = Number(timeoutMs) > 0 ? Number(timeoutMs) : 1500;
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), ms);
      const res = await fetch('/api/info', { cache: 'no-store', signal: ctrl.signal });
      clearTimeout(timer);
      if (!res.ok) return null;
      const info = await res.json();
      return info && typeof info === 'object' ? info : null;
    } catch (_) {
      return null;
    }
  }

  async function detectLocalFallback() {
    // 公网 HTTPS 页面直接跳过局域网 /api/info 探测，消除首屏 404 并直入外出模式
    if (typeof window !== 'undefined' && window.location && window.location.protocol === 'https:') {
      return null;
    }
    const info = await fetchLocalInfo(1500);
    return info && info.mode === 'LOCAL_FALLBACK' ? info : null;
  }

  /**
   * 局域网直连模式下通过 PIN 校验换取完整配对链接（用于居家 -> 外出免二次扫码跳转）
   */
  async function fetchLocalPairing(pin) {
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 3000);
      const res = await fetch('/api/pairing', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: String(pin || '').trim() }),
        signal: ctrl.signal
      });
      clearTimeout(timer);
      let data = null;
      try { data = await res.json(); } catch (_) {}
      if (res.ok && data && data.ok && data.pairingUrl) {
        return {
          ok: true,
          pairingUrl: data.pairingUrl,
          remoteUrl: data.remoteUrl || '',
          lanUrl: data.lanUrl || '',
          pairingRevision: data.pairingRevision || ''
        };
      }
      return {
        ok: false,
        status: res.status,
        error: (data && data.error) || (res.status === 401 ? 'PIN_INVALID' : 'PAIRING_FETCH_FAILED')
      };
    } catch (_) {
      return { ok: false, status: 0, error: 'NETWORK_ERROR' };
    }
  }

  const api = {
    PUBLIC_POOL,
    resolvePoolNodeOrDefault,
    nodeShortLabel,
    resolveRemoteUrl,
    isLanUrl,
    normalizeRemoteUrl,
    BRAND_CONFIG,
    DEFAULT_REMOTE_URL,
    LEGACY_DEFAULT_REMOTE_URL,
    isLegacyDefaultRemoteUrl,
    migrateStoredLegacyRemoteUrls,
    PRIVATE_CONNECT_TIMEOUT_MS,
    POOL_OFFLINE_REPROBE_DELAY_MS,
    POOL_OFFLINE_BACKOFF_MS,
    describeConnackCode,
    loadSavedLanUrl,
    saveLanUrl,
    loadSavedRemoteUrl,
    saveRemoteUrl,
    parseCloudflareTraceIp,
    fetchClientPublicIp,
    evaluateLanSwitchCheck,
    decideLanSwitchStrategy,
    evaluateOnlineEvent,
    evaluateMonotonicVersion,
    canHealOnlineFromStatus,
    pickBestProbeCandidate,
    LWT_STALE_GUARD_MS,
    STATUS_FRESH_WINDOW_SEC,
    loadSavedConfig,
    saveConfig,
    clearConfig,
    normalizeConfig,
    mergePairingConfig,
    parsePrivateWssUrl,
    encodePairingHash,
    buildSharePairingBundle,
    isReadOnlyAction,
    parsePairingInput,
    extractAndClearHashPairing,
    deriveConnectionUiState,
    fetchLocalInfo,
    detectLocalFallback,
    fetchLocalPairing,
    isMqttAuthError,
    LocalHttpTransport,
    MqttTransport
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  }
  if (root) {
    root.XuntingTransport = api;
    root.XUNTING_BRAND_CONFIG = BRAND_CONFIG;
  }
})(typeof window !== 'undefined' ? window : globalThis);
