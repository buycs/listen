import assert from 'node:assert/strict';
import { test } from 'node:test';
import worker, {
  DOWNLOAD_TARGETS,
  formatBeijingDate,
  getRecentBeijingDates,
  isBotUserAgent,
  isValidVersion
} from './index.js';

/** 创建内存 KV mock */
function createMockKv(initial = {}, { failGet = false, failPut = false } = {}) {
  const store = new Map(Object.entries(initial));
  const puts = [];
  return {
    store,
    puts,
    async get(key) {
      if (failGet) throw new Error('KV get failed');
      return store.has(key) ? store.get(key) : null;
    },
    async put(key, value) {
      if (failPut) throw new Error('KV put failed');
      puts.push({ key, value });
      store.set(key, value);
    }
  };
}

/** 创建可等待后台任务的 ctx mock */
function createMockCtx() {
  const pending = [];
  return {
    pending,
    waitUntil(promise) {
      pending.push(promise);
    },
    async flush() {
      await Promise.all(pending);
    }
  };
}

/** 创建 Static Assets mock */
function createMockAssets(versionBody = JSON.stringify({ latestVersionName: '1.0.9' })) {
  const calls = [];
  return {
    calls,
    async fetch(request) {
      const url = new URL(request.url);
      calls.push(url.pathname);
      if (url.pathname === '/version.json') {
        return new Response(versionBody, {
          status: 200,
          headers: {
            'Content-Type': 'application/json',
            'Cache-Control': 'public, max-age=3600'
          }
        });
      }
      return new Response(`ASSET:${url.pathname}`, { status: 200 });
    }
  };
}

test('helper functions handle Beijing date, version validation and bot UA', () => {
  // 2026-12-26T20:00:00Z 对应北京时间 2026-12-27 04:00:00
  const ms = Date.parse('2026-12-26T20:00:00Z');
  assert.equal(formatBeijingDate(ms), '2026-12-27');
  assert.deepEqual(getRecentBeijingDates(3, ms), ['2026-12-27', '2026-12-26', '2026-12-25']);

  assert.equal(isValidVersion('1.0.9'), true);
  assert.equal(isValidVersion('1.0.10-beta.1'), true);
  assert.equal(isValidVersion(''), false);
  assert.equal(isValidVersion('__proto__'), false);
  assert.equal(isValidVersion('1'.repeat(40)), false);

  assert.equal(isBotUserAgent('Googlebot/2.1'), true);
  assert.equal(isBotUserAgent('okhttp/4.12.0'), false);
  assert.equal(isBotUserAgent(''), false);
});

test('GET /dl/:channel redirects valid channels and records KV stats asynchronously', async () => {
  const kv = createMockKv();
  const ctx = createMockCtx();
  const env = { ASSETS: createMockAssets(), XUNTING_STATS: kv };

  assert.equal(DOWNLOAD_TARGETS.quark, 'https://pan.quark.cn/s/d2fce36fee85?pwd=DvDL');
  assert.equal(DOWNLOAD_TARGETS.baidu, 'https://pan.baidu.com/s/1JhIE6y8q4pE-OkvVwWfwaw?pwd=5m5x');
  assert.equal(
    DOWNLOAD_TARGETS['direct-arm64'],
    'https://github.com/buycs/listen/releases/download/v1.0.10/ShijiBanting-v1.0.10-arm64-v8a.apk'
  );
  assert.equal(
    DOWNLOAD_TARGETS['direct-v7a'],
    'https://github.com/buycs/listen/releases/download/v1.0.10/ShijiBanting-v1.0.10-armeabi-v7a.apk'
  );

  for (const channel of ['github', 'quark', 'baidu', 'direct-arm64', 'direct-v7a', 'github']) {
    const res = await worker.fetch(new Request(`https://listen.xtbox.top/dl/${channel}`), env, ctx);
    assert.equal(res.status, 302);
    assert.equal(res.headers.get('Location'), DOWNLOAD_TARGETS[channel]);
    assert.equal(res.headers.get('Cache-Control'), 'no-store');
    await ctx.flush();
  }

  const total = JSON.parse(kv.store.get('stats:dl:total'));
  assert.deepEqual(total, {
    github: 2,
    quark: 1,
    baidu: 1,
    'direct-arm64': 1,
    'direct-v7a': 1
  });

  const todayKey = `stats:day:${formatBeijingDate()}`;
  const day = JSON.parse(kv.store.get(todayKey));
  assert.equal(day.dau, 0);
  assert.deepEqual(day.dl, total);
});

test('GET /dl/:channel returns 404 for unknown, nested, or prototype-like channels', async () => {
  const kv = createMockKv();
  const ctx = createMockCtx();
  const env = { ASSETS: createMockAssets(), XUNTING_STATS: kv };

  for (const path of ['/dl/unknown', '/dl/', '/dl/github/extra', '/dl/toString', '/dl/__proto__']) {
    const res = await worker.fetch(new Request(`https://listen.xtbox.top${path}`), env, ctx);
    assert.equal(res.status, 404, `expected 404 for ${path}`);
  }
  await ctx.flush();
  assert.equal(kv.puts.length, 0);
});

test('GET /dl/:channel succeeds with 302 even when KV is missing or throws', async () => {
  const ctx1 = createMockCtx();
  const resNoKv = await worker.fetch(
    new Request('https://listen.xtbox.top/dl/github'),
    { ASSETS: createMockAssets() },
    ctx1
  );
  assert.equal(resNoKv.status, 302);
  await ctx1.flush();

  const ctx2 = createMockCtx();
  const resFailPut = await worker.fetch(
    new Request('https://listen.xtbox.top/dl/quark'),
    { ASSETS: createMockAssets(), XUNTING_STATS: createMockKv({}, { failPut: true }) },
    ctx2
  );
  assert.equal(resFailPut.status, 302);
  await ctx2.flush();

  const ctx3 = createMockCtx();
  const resFailGet = await worker.fetch(
    new Request('https://listen.xtbox.top/dl/baidu'),
    { ASSETS: createMockAssets(), XUNTING_STATS: createMockKv({}, { failGet: true }) },
    ctx3
  );
  assert.equal(resFailGet.status, 302);
  await ctx3.flush();
});

test('GET /version.json sets no-store, counts valid non-bot ?v=, and ignores bots/missing v', async () => {
  const kv = createMockKv();
  const ctx = createMockCtx();
  const env = { ASSETS: createMockAssets(), XUNTING_STATS: kv };

  // 正常 App 检查更新
  const res1 = await worker.fetch(
    new Request('https://listen.xtbox.top/version.json?v=1.0.9', {
      headers: { 'User-Agent': 'okhttp/4.12.0' }
    }),
    env,
    ctx
  );
  assert.equal(res1.status, 200);
  assert.equal(res1.headers.get('Cache-Control'), 'no-store');
  assert.deepEqual(await res1.json(), { latestVersionName: '1.0.9' });

  // 爬虫 UA 不计入
  const resBot = await worker.fetch(
    new Request('https://listen.xtbox.top/version.json?v=1.0.9', {
      headers: { 'User-Agent': 'Mozilla/5.0 (compatible; Googlebot/2.1)' }
    }),
    env,
    ctx
  );
  assert.equal(resBot.status, 200);

  // 无 ?v= 或非法 ?v= 不计入
  await worker.fetch(new Request('https://listen.xtbox.top/version.json'), env, ctx);
  await worker.fetch(new Request('https://listen.xtbox.top/version.json?v=invalid!'), env, ctx);

  await ctx.flush();

  const todayKey = `stats:day:${formatBeijingDate()}`;
  const day = JSON.parse(kv.store.get(todayKey));
  assert.equal(day.dau, 1);
  assert.deepEqual(day.versions, { '1.0.9': 1 });
  assert.deepEqual(day.dl, {});
});

test('GET /version.json remains 200 even if KV fails', async () => {
  const ctx = createMockCtx();
  const res = await worker.fetch(
    new Request('https://listen.xtbox.top/version.json?v=1.0.9'),
    { ASSETS: createMockAssets(), XUNTING_STATS: createMockKv({}, { failGet: true, failPut: true }) },
    ctx
  );
  assert.equal(res.status, 200);
  assert.equal(res.headers.get('Cache-Control'), 'no-store');
  await ctx.flush();
});

test('GET /api/stats enforces STATS_KEY with 403 and returns 7-day summary when authorized', async () => {
  const today = formatBeijingDate();
  const kv = createMockKv({
    'stats:dl:total': JSON.stringify({ github: 7, quark: 3 }),
    [`stats:day:${today}`]: JSON.stringify({
      dau: 12,
      dl: { github: 2 },
      versions: { '1.0.9': 10, '1.0.8': 2 }
    })
  });
  const assets = createMockAssets();

  // 未配置 STATS_KEY -> 403
  const resUnset = await worker.fetch(
    new Request('https://listen.xtbox.top/api/stats?key=secret'),
    { ASSETS: assets, XUNTING_STATS: kv },
    createMockCtx()
  );
  assert.equal(resUnset.status, 403);

  // 缺失或错误密钥 -> 403
  const env = { ASSETS: assets, XUNTING_STATS: kv, STATS_KEY: 'my-secret-key' };
  const resMissing = await worker.fetch(new Request('https://listen.xtbox.top/api/stats'), env, createMockCtx());
  assert.equal(resMissing.status, 403);
  const resWrong = await worker.fetch(
    new Request('https://listen.xtbox.top/api/stats?key=wrong'),
    env,
    createMockCtx()
  );
  assert.equal(resWrong.status, 403);

  // 正确密钥 -> 200 精简可读 JSON
  const resOk = await worker.fetch(
    new Request('https://listen.xtbox.top/api/stats?key=my-secret-key'),
    env,
    createMockCtx()
  );
  assert.equal(resOk.status, 200);
  assert.equal(resOk.headers.get('Cache-Control'), 'no-store');
  const data = await resOk.json();
  assert.equal(data.downloads.total, 10);
  assert.deepEqual(data.downloads.byChannel, { github: 7, quark: 3 });
  assert.equal(data.last7Days.length, 7);
  assert.equal(data.last7Days[0].date, today);
  assert.equal(data.last7Days[0].dau, 12);
  assert.deepEqual(data.last7Days[0].versions, { '1.0.9': 10, '1.0.8': 2 });
});

test('non-matching paths fall back directly to env.ASSETS.fetch and wrong methods return 405', async () => {
  const assets = createMockAssets();
  const env = { ASSETS: assets, XUNTING_STATS: createMockKv(), STATS_KEY: 'k' };

  const resStatic = await worker.fetch(new Request('https://listen.xtbox.top/index.html'), env, createMockCtx());
  assert.equal(resStatic.status, 200);
  assert.equal(await resStatic.text(), 'ASSET:/index.html');
  assert.deepEqual(assets.calls, ['/index.html']);

  const resPostDl = await worker.fetch(
    new Request('https://listen.xtbox.top/dl/github', { method: 'POST' }),
    env,
    createMockCtx()
  );
  assert.equal(resPostDl.status, 405);

  const resPostStats = await worker.fetch(
    new Request('https://listen.xtbox.top/api/stats?key=k', { method: 'POST' }),
    env,
    createMockCtx()
  );
  assert.equal(resPostStats.status, 405);
});
