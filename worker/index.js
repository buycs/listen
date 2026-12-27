/**
 * 家庭熏听机（Xunting）Cloudflare Workers 入口（Static Assets 模式）
 *
 * 设计原则：
 * 1. 零隐私：绝不读取、记录或存储任何 IP、设备 ID、Cookie 或完整 User-Agent。
 * 2. 高容错：KV 未绑定、读取损坏或写入超限均静默降级，绝不阻断下载跳转与版本清单响应。
 * 3. 低消耗：其余静态资源由 Static Assets 直出，仅 /dl/*、/version.json、/api/* 经过本入口。
 */

const GITHUB_RELEASES_LATEST = 'https://github.com/buycs/listen/releases/latest';

/**
 * 下载渠道白名单与跳转目标（集中管理，方便后续直接替换为网盘分享链接或直链）
 * 说明：目前仅 github 为最终地址，其余渠道暂回落至 GitHub Latest Releases。
 */
export const DOWNLOAD_TARGETS = Object.freeze({
  github: GITHUB_RELEASES_LATEST,
  quark: 'https://pan.quark.cn/s/d2fce36fee85?pwd=DvDL',
  baidu: 'https://pan.baidu.com/s/1JhIE6y8q4pE-OkvVwWfwaw?pwd=5m5x',
  'direct-arm64': 'https://github.com/buycs/listen/releases/download/v1.0.10/ShijiBanting-v1.0.10-arm64-v8a.apk',
  'direct-v7a': 'https://github.com/buycs/listen/releases/download/v1.0.10/ShijiBanting-v1.0.10-armeabi-v7a.apk'
});

const STATS_DL_TOTAL_KEY = 'stats:dl:total';
const STATS_DAY_KEY_PREFIX = 'stats:day:';
const BEIJING_OFFSET_MS = 8 * 60 * 60 * 1000;
const DAY_MS = 24 * 60 * 60 * 1000;
const RECENT_DAYS_COUNT = 7;

/** 允许的版本号查询参数格式（以数字开头，天然规避原型键名，限制最大长度防止脏键膨胀） */
const VERSION_PARAM_RE = /^[0-9]+(?:\.[0-9]+){1,3}(?:-[0-9A-Za-z.-]+)?$/;
const MAX_VERSION_LEN = 32;

/** 常见爬虫 / 自动化拨测 User-Agent 特征 */
const BOT_UA_RE =
  /bot|crawl|spider|slurp|mediapartners|facebookexternalhit|bingpreview|bytespider|semrush|ahrefs|mj12bot|dotbot|petalbot|yandex|headlesschrome|lighthouse|uptimerobot|pingdom|scrapy/i;

const textEncoder = new TextEncoder();

/** 将时间戳转换为北京时间 YYYY-MM-DD（不依赖运行环境本地时区） */
export function formatBeijingDate(nowMs = Date.now()) {
  const d = new Date(nowMs + BEIJING_OFFSET_MS);
  const year = d.getUTCFullYear();
  const month = String(d.getUTCMonth() + 1).padStart(2, '0');
  const day = String(d.getUTCDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}

/** 格式化北京时间时间戳，便于手机浏览器直接阅读 */
function formatBeijingDateTime(nowMs = Date.now()) {
  const d = new Date(nowMs + BEIJING_OFFSET_MS);
  const date = formatBeijingDate(nowMs);
  const hh = String(d.getUTCHours()).padStart(2, '0');
  const mm = String(d.getUTCMinutes()).padStart(2, '0');
  const ss = String(d.getUTCSeconds()).padStart(2, '0');
  return `${date} ${hh}:${mm}:${ss} (UTC+8)`;
}

/** 返回含今日在内的最近 N 天北京时间日期数组（今日在前，便于手机端阅读） */
export function getRecentBeijingDates(days = RECENT_DAYS_COUNT, nowMs = Date.now()) {
  const list = [];
  for (let i = 0; i < days; i += 1) {
    list.push(formatBeijingDate(nowMs - i * DAY_MS));
  }
  return list;
}

/** 校验 ?v= 版本号参数 */
export function isValidVersion(version) {
  if (typeof version !== 'string') return false;
  if (version.length === 0 || version.length > MAX_VERSION_LEN) return false;
  return VERSION_PARAM_RE.test(version);
}

/** 判断是否为明显爬虫 UA（空 UA 或 App 的 OkHttp/浏览器 UA 不误判） */
export function isBotUserAgent(userAgent) {
  if (typeof userAgent !== 'string' || userAgent.length === 0) return false;
  return BOT_UA_RE.test(userAgent);
}

/** 常量时间字符串比较，用于校验个人查询密钥 STATS_KEY */
function timingSafeEqual(a, b) {
  const aBytes = textEncoder.encode(a);
  const bBytes = textEncoder.encode(b);
  const maxLen = Math.max(aBytes.length, bBytes.length);
  let diff = aBytes.length ^ bBytes.length;
  for (let i = 0; i < maxLen; i += 1) {
    diff |= (aBytes[i] ?? 0) ^ (bBytes[i] ?? 0);
  }
  return diff === 0;
}

/** 构造带安全默认值且不可变头部的 JSON 响应 */
function jsonResponse(payload, status = 200) {
  return new Response(JSON.stringify(payload, null, 2), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store'
    }
  });
}

/** 安全解析 KV 中的 JSON 对象，损坏或非对象均回退为空对象 */
function parseJsonObject(raw) {
  if (typeof raw !== 'string' || raw.trim() === '') return {};
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      return parsed;
    }
  } catch {
    // 静默忽略损坏 JSON，避免影响主流程
  }
  return {};
}

/** 安全读取 KV JSON 对象（KV 未绑定或读取异常时返回 null 或空对象） */
async function readKvObject(kv, key) {
  if (!kv || typeof kv.get !== 'function') return {};
  try {
    const raw = await kv.get(key);
    return parseJsonObject(raw);
  } catch {
    return {};
  }
}

/** 规范化单日统计结构，确保字段完整且均为安全非负计数 */
function normalizeDayStats(raw) {
  const src = raw && typeof raw === 'object' ? raw : {};
  const dl = src.dl && typeof src.dl === 'object' && !Array.isArray(src.dl) ? { ...src.dl } : {};
  const versions =
    src.versions && typeof src.versions === 'object' && !Array.isArray(src.versions)
      ? { ...src.versions }
      : {};
  const dau = typeof src.dau === 'number' && Number.isFinite(src.dau) && src.dau >= 0 ? src.dau : 0;
  return { dl, dau, versions };
}

/** 安全累加对象中指定键的计数（规避原型属性污染） */
function incrementCounter(map, key) {
  const prev = Object.hasOwn(map, key) && typeof map[key] === 'number' ? map[key] : 0;
  map[key] = prev + 1;
}

/** 调度后台异步任务，确保绝不因缺少 ctx 或异步抛错影响响应 */
function scheduleBackground(ctx, task) {
  const safePromise = Promise.resolve()
    .then(task)
    .catch(() => {
      // KV 写入失败、超限或未绑定时静默跳过
    });
  if (ctx && typeof ctx.waitUntil === 'function') {
    ctx.waitUntil(safePromise);
  }
}

/** 异步累加下载计数：总计 Key 与北京时间当日 Key */
async function recordDownload(kv, channel, nowMs) {
  if (!kv || typeof kv.get !== 'function' || typeof kv.put !== 'function') return;
  const dayKey = `${STATS_DAY_KEY_PREFIX}${formatBeijingDate(nowMs)}`;
  const [totalRaw, dayRaw] = await Promise.all([kv.get(STATS_DL_TOTAL_KEY), kv.get(dayKey)]);

  const totalObj = parseJsonObject(totalRaw);
  incrementCounter(totalObj, channel);

  const dayObj = normalizeDayStats(parseJsonObject(dayRaw));
  incrementCounter(dayObj.dl, channel);

  await Promise.all([
    kv.put(STATS_DL_TOTAL_KEY, JSON.stringify(totalObj)),
    kv.put(dayKey, JSON.stringify(dayObj))
  ]);
}

/** 异步累加版本检查日活与版本分布（零隐私） */
async function recordVersionCheck(kv, version, nowMs) {
  if (!kv || typeof kv.get !== 'function' || typeof kv.put !== 'function') return;
  const dayKey = `${STATS_DAY_KEY_PREFIX}${formatBeijingDate(nowMs)}`;
  const dayObj = normalizeDayStats(parseJsonObject(await kv.get(dayKey)));
  dayObj.dau += 1;
  incrementCounter(dayObj.versions, version);
  await kv.put(dayKey, JSON.stringify(dayObj));
}

/** 处理 GET /dl/:channel */
function handleDownload(channel, env, ctx, nowMs) {
  if (!Object.hasOwn(DOWNLOAD_TARGETS, channel)) {
    return jsonResponse({ error: 'Unknown download channel' }, 404);
  }
  const targetUrl = DOWNLOAD_TARGETS[channel];
  scheduleBackground(ctx, () => recordDownload(env?.XUNTING_STATS, channel, nowMs));
  return new Response(null, {
    status: 302,
    headers: {
      Location: targetUrl,
      'Cache-Control': 'no-store'
    }
  });
}

/** 处理 GET /version.json */
async function handleVersionJson(request, url, env, ctx, nowMs) {
  const assetRes = await env.ASSETS.fetch(request);
  // 复制响应头，避免直接修改可能只读的 Static Assets 响应头对象
  const headers = new Headers(assetRes.headers);
  headers.set('Cache-Control', 'no-store');

  if (request.method === 'GET' && assetRes.ok) {
    const version = (url.searchParams.get('v') ?? '').trim();
    const userAgent = request.headers.get('User-Agent') ?? '';
    if (isValidVersion(version) && !isBotUserAgent(userAgent)) {
      scheduleBackground(ctx, () => recordVersionCheck(env?.XUNTING_STATS, version, nowMs));
    }
  }

  return new Response(assetRes.body, {
    status: assetRes.status,
    statusText: assetRes.statusText,
    headers
  });
}

/** 处理 GET /api/stats */
async function handleStatsApi(url, env, nowMs) {
  const expectedKey = typeof env?.STATS_KEY === 'string' ? env.STATS_KEY : '';
  const providedKey = url.searchParams.get('key') ?? '';
  if (!expectedKey || !timingSafeEqual(providedKey, expectedKey)) {
    return jsonResponse({ error: 'Forbidden' }, 403);
  }

  const kv = env?.XUNTING_STATS;
  const dates = getRecentBeijingDates(RECENT_DAYS_COUNT, nowMs);
  const [byChannel, ...dailyRawList] = await Promise.all([
    readKvObject(kv, STATS_DL_TOTAL_KEY),
    ...dates.map((date) => readKvObject(kv, `${STATS_DAY_KEY_PREFIX}${date}`))
  ]);

  let totalDownloads = 0;
  for (const key of Object.keys(byChannel)) {
    const val = byChannel[key];
    if (typeof val === 'number' && Number.isFinite(val) && val > 0) {
      totalDownloads += val;
    }
  }

  const last7Days = dates.map((date, idx) => {
    const normalized = normalizeDayStats(dailyRawList[idx]);
    return {
      date,
      dau: normalized.dau,
      dl: normalized.dl,
      versions: normalized.versions
    };
  });

  return jsonResponse({
    updatedAt: formatBeijingDateTime(nowMs),
    downloads: {
      total: totalDownloads,
      byChannel
    },
    last7Days
  });
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const { pathname } = url;
    const nowMs = Date.now();

    if (pathname.startsWith('/dl/')) {
      if (request.method !== 'GET') {
        return jsonResponse({ error: 'Method Not Allowed' }, 405);
      }
      const channel = pathname.slice('/dl/'.length);
      return handleDownload(channel, env, ctx, nowMs);
    }

    if (pathname === '/version.json') {
      return handleVersionJson(request, url, env, ctx, nowMs);
    }

    if (pathname === '/api/stats') {
      if (request.method !== 'GET') {
        return jsonResponse({ error: 'Method Not Allowed' }, 405);
      }
      return handleStatsApi(url, env, nowMs);
    }

    return env.ASSETS.fetch(request);
  }
};
