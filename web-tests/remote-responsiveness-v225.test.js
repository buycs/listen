/**
 * Web 控制台 v225 远控响应提速与防回弹回归测试（Node 原生，无第三方依赖）
 * 覆盖：
 * 1. v225 三处壳版本号同步；
 * 2. bootId + rev 单调版本校验（旧包拦截 + App 重启自动重置防锁死）；
 * 3. queueUnchanged 心跳瘦身 + 本地空队列/哈希不匹配防重入兜底；
 * 4. 多孩 byRole 一次下发 0ms 秒切 + openRoleTodayStats 单次请求；
 * 5. loadDayLogs 并发序号防串台；
 * 6. 切 Tab SWR 缓存命中不重复发包；
 * 7. 播控/排课开关乐观更新、旧包保护窗与失败回滚；
 * 8. 排课写操作后 2 秒未收到新 rev 推送自动补拉，收到更高 rev 自动取消；
 * 9. crypto.js CryptoKey 缓存复用。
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

// 1. 三处版本号同步为 v234
assert.ok(html.includes('js/app.js?v=246'), 'index.html app.js 版本应为 v234');
assert.ok(html.includes('js/transport.js?v=246'), 'index.html transport.js 版本应为 v234');
assert.ok(html.includes('js/crypto.js?v=246'), 'index.html crypto.js 版本应为 v234');
assert.ok(sw.includes("CACHE_NAME = 'xunting-shell-v246'"), 'sw.js CACHE_NAME 应为 xunting-shell-v246');
assert.ok(appSource.includes("webShellVersion: 'v246'"), 'app.js webShellVersion 应为 v234');

// 运行环境桩
global.crypto = webcrypto;
const timers = [];
let nextTimerId = 1;
global.setTimeout = (fn, ms) => {
  const id = nextTimerId++;
  timers.push({ id, fn, ms, cleared: false });
  return id;
};
global.clearTimeout = (id) => {
  const t = timers.find((x) => x.id === id);
  if (t) t.cleared = true;
};
global.setInterval = () => 0;
global.clearInterval = () => {};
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
  documentElement: { style: { setProperty() {} } }
};
global.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
global.sessionStorage = { getItem: () => null, setItem() {}, removeItem() {} };
global.confirm = () => true;

const cryptoApi = require(path.join(webRoot, 'js/crypto.js'));
const transport = require(path.join(webRoot, 'js/transport.js'));
global.window.XuntingCrypto = cryptoApi;
global.window.XuntingTransport = transport;

vm.runInThisContext(`${appSource}\n;globalThis.__xuntingApp = xuntingApp;`, { filename: 'web-console/js/app.js' });
const xuntingApp = global.__xuntingApp;

async function flush(n = 10) {
  for (let i = 0; i < n; i++) await Promise.resolve();
}

(async () => {
  // 2. bootId + rev 单调版本校验
  const v1 = transport.evaluateMonotonicVersion({ bootId: '', rev: 0, tsMs: 0 }, { bootId: 'bootA', rev: 10, tsMs: 1000 });
  assert.equal(v1.accept, true);
  assert.equal(v1.reset, false);
  assert.equal(v1.rev, 10);

  const stale = transport.evaluateMonotonicVersion(v1, { bootId: 'bootA', rev: 9, tsMs: 900 });
  assert.equal(stale.accept, false);
  assert.equal(stale.reason, 'stale_rev');

  const reboot = transport.evaluateMonotonicVersion(v1, { bootId: 'bootB', rev: 1, tsMs: 2000 });
  assert.equal(reboot.accept, true);
  assert.equal(reboot.reset, true);
  assert.equal(reboot.bootId, 'bootB');
  assert.equal(reboot.rev, 1);

  const tsStale = transport.evaluateMonotonicVersion({ bootId: '', rev: 0, tsMs: 5000 }, { bootId: '', rev: 0, tsMs: 4999 });
  assert.equal(tsStale.accept, false);
  assert.equal(tsStale.reason, 'stale_tsMs');

  // 3. queueUnchanged 空队列与哈希不匹配防重入兜底
  const sent = [];
  const app = xuntingApp();
  assert.equal(app.webShellVersion, 'v246');
  app.transport = {
    async sendCommand(action, payload) {
      sent.push({ action, payload });
      if (action === 'GET_STATUS') {
        return {
          bootId: 'bootA',
          rev: 5,
          tsMs: 5000,
          playing: false,
          queueTotal: 2,
          queueHash: 'hash_abc',
          queueUnchanged: false,
          queue: [
            { trackId: 1, title: 'T1', speed: 1, stepOrder: 1, durationMs: 1000 },
            { trackId: 2, title: 'T2', speed: 1, stepOrder: 2, durationMs: 2000 }
          ]
        };
      }
      return {};
    }
  };
  app.status.queue = [];
  app.applyStatusSnapshot({ bootId: 'bootA', rev: 4, tsMs: 4000, queueTotal: 2, queueHash: 'hash_abc', queueUnchanged: true, queue: [] });
  // 连续来两条空队列心跳：防重入只发一次 GET_STATUS
  app.applyStatusSnapshot({ bootId: 'bootA', rev: 4, tsMs: 4100, queueTotal: 2, queueHash: 'hash_abc', queueUnchanged: true, queue: [] });
  await flush(20);
  assert.equal(sent.filter((x) => x.action === 'GET_STATUS').length, 1, 'queueUnchanged 空队列兜底应防重入只拉一次');
  assert.equal(app.status.queue.length, 2, '兜底拉回后应补齐完整播放队列');
  assert.equal(app._lastQueueHash, 'hash_abc');

  // 队列哈希未变心跳不得清空本地队列
  app.applyStatusSnapshot({ bootId: 'bootA', rev: 6, tsMs: 6000, queueTotal: 2, queueHash: 'hash_abc', queueUnchanged: true, queue: [] });
  assert.equal(app.status.queue.length, 2);

  // bootId 切换后应重置版本并接受低 rev 新包
  app.applyStatusSnapshot({ bootId: 'bootC', rev: 1, tsMs: 10000, playing: true, queueTotal: 0, queue: [] });
  assert.equal(app._statusVer.bootId, 'bootC');
  assert.equal(app._statusVer.rev, 1);
  assert.equal(app.status.playing, true);

  // 4. 多孩 byRole 一次下发 0ms 秒切 + openRoleTodayStats 单次请求
  const roleApp = xuntingApp();
  const roleCmds = [];
  roleApp.transport = {
    async sendCommand(action, payload) {
      roleCmds.push({ action, payload });
      if (action === 'GET_STATS') {
        return {
          todayMinutes: 30,
          weekMinutes: 45,
          totalMinutes: 45,
          todayBySubject: [],
          weekBySubject: [],
          topTracks: [{ trackId: 1, title: '英语', playCount: 3 }],
          daily: [],
          monthly: [],
          todayStats: { minutes: 30, bySubject: [], timeOfDay: [] },
          todayAlbums: [],
          todayRecords: [{ logId: 1, title: '共享', roleIds: ['r_1', 'r_2'] }],
          dailyTargetMinutes: 60,
          globalDailyTargetMinutes: 60,
          roles: [
            { id: 'r_1', name: '大宝', colorHex: '#4E8A6E', dailyTargetMinutes: 90 },
            { id: 'r_2', name: '二宝', colorHex: '#5B7FA6', dailyTargetMinutes: 60 }
          ],
          todayRoleMinutes: { r_1: 15, r_2: 20 },
          byRole: {
            r_1: { todayMinutes: 15, weekMinutes: 25, totalMinutes: 25, todayBySubject: [], weekBySubject: [], daily: [], monthly: [], todayStats: { minutes: 15, bySubject: [], timeOfDay: [] }, todayAlbums: [{ name: '英语', minutes: 15, playCount: 1 }], todayRecords: [{ logId: 1, title: '大宝专属', roleIds: ['r_1'] }], albums: [], dailyTargetMinutes: 90 },
            r_2: { todayMinutes: 20, weekMinutes: 20, totalMinutes: 20, todayBySubject: [], weekBySubject: [], daily: [], monthly: [], todayStats: { minutes: 20, bySubject: [], timeOfDay: [] }, todayAlbums: [{ name: '语文', minutes: 20, playCount: 1 }], todayRecords: [{ logId: 2, title: '二宝专属', roleIds: ['r_2'] }], albums: [], dailyTargetMinutes: 60 }
          }
        };
      }
      return {};
    }
  };
  await roleApp.refreshStats();
  assert.equal(roleCmds.length, 1);
  // 首次切大宝：直接命中 byRole 缓存，0 次网络请求
  await roleApp.selectStatsRoleFilter('r_1');
  assert.equal(roleCmds.length, 1, '切大宝应命中 byRole 缓存，不发额外 GET_STATS');
  assert.equal(roleApp.stats.todayMinutes, 15);
  assert.equal(roleApp.stats.todayRecords[0].title, '大宝专属');
  assert.equal(roleApp.activeStatsDailyTarget(), 90);

  // 首页点二宝进账本：先设角色再切 Tab，命中缓存，0 次额外请求
  roleApp.tab = 'player';
  roleApp.openRoleTodayStats({ id: 'r_2' });
  await flush(10);
  assert.equal(roleApp.tab, 'stats');
  assert.equal(roleApp.statsRoleFilter, 'r_2');
  assert.equal(roleApp.stats.todayMinutes, 20);
  assert.equal(roleCmds.length, 1, 'openRoleTodayStats 命中缓存时不得发双倍请求');

  // 未命中缓存时 openRoleTodayStats 也只发 1 次 GET_STATS
  roleApp.statsByRole = {};
  roleApp.statsRoleFilter = 'ALL';
  roleApp.tab = 'player';
  roleApp.openRoleTodayStats({ id: 'r_1' });
  await flush(10);
  assert.equal(roleCmds.filter((c) => c.action === 'GET_STATS').length, 2, '未命中缓存时 openRoleTodayStats 仅应发 1 次 GET_STATS');
  assert.equal(roleCmds[1].payload.roleId, 'r_1');

  // 5. loadDayLogs 并发序号防串台
  const logApp = xuntingApp();
  const pendingResolvers = [];
  logApp.transport = {
    sendCommand(action, payload) {
      return new Promise((resolve) => {
        pendingResolvers.push({ payload, resolve });
      });
    }
  };
  logApp.statsRoleFilter = 'ALL';
  const p1 = logApp.loadDayLogs('2026-12-20');
  logApp.statsRoleFilter = 'r_1';
  const p2 = logApp.loadDayLogs('2026-12-21');
  // 后发请求先返回
  pendingResolvers[1].resolve([{ logId: 2, title: '新日期' }]);
  await p2;
  // 先发请求后返回（应被 seq 拦截丢弃）
  pendingResolvers[0].resolve([{ logId: 1, title: '旧日期' }]);
  await p1;
  assert.equal(logApp.dayLogsRecords.length, 1);
  assert.equal(logApp.dayLogsRecords[0].title, '新日期', '迟到的旧 GET_DAY_LOGS 不得覆盖新日期');

  // 6. 切 Tab SWR 缓存（排课快照 60s 内不重复拉）
  const tabApp = xuntingApp();
  let schCalls = 0;
  tabApp.transport = {
    async sendCommand(action) {
      if (action === 'GET_SCHEDULE_STATE') schCalls++;
      return { bootId: 'b1', rev: 2, tsMs: Date.now(), plans: [], slots: [], folders: [], weekdays: {} };
    }
  };
  tabApp.applyScheduleSnapshot({ bootId: 'b1', rev: 2, tsMs: Date.now(), plans: [], slots: [], folders: [], weekdays: {} }, true);
  tabApp.switchTab('schedules');
  await flush(10);
  assert.equal(schCalls, 0, '刚收到 schedules 推送后切 Tab 不应重复发 GET_SCHEDULE_STATE');

  // 7. 乐观更新 + 旧包保护窗 + 失败回滚
  const optApp = xuntingApp();
  let failCmd = false;
  optApp.status.playing = false;
  optApp.transport = {
    async sendCommand(action) {
      if (failCmd) throw new Error('boom');
      return {};
    }
  };
  const playPromise = optApp.togglePlayPause();
  assert.equal(optApp.status.playing, true, 'PAUSE_RESUME 应 0ms 乐观翻转 playing');
  // 保护窗内到达旧包 playing=false，不得回弹
  optApp.applyStatusSnapshot({ bootId: 'b1', rev: 10, tsMs: 1000, playing: false, queue: [] });
  assert.equal(optApp.status.playing, true, '乐观保护窗内旧包不得拽回 playing');
  await playPromise;

  // 失败自动回滚
  optApp._lastPlayToggleAtMs = 0;
  optApp.clearOptimisticGuard('playing');
  optApp.status.playing = false;
  failCmd = true;
  await optApp.togglePlayPause();
  assert.equal(optApp.status.playing, false, 'PAUSE_RESUME 失败后应自动回滚 playing');

  // 排课开关乐观更新与写后 2s 兜底取消/触发
  const schApp = xuntingApp();
  let schPullCount = 0;
  schApp.transport = {
    async sendCommand(action) {
      if (action === 'GET_SCHEDULE_STATE') {
        schPullCount++;
        return { bootId: 'b1', rev: 6, tsMs: Date.now(), plans: [], slots: [], folders: [], weekdays: {} };
      }
      return {};
    }
  };
  schApp.applyScheduleSnapshot({ bootId: 'b1', rev: 5, tsMs: Date.now(), scheduleSchemaVersion: 2, plans: [], slots: [{ id: 1, mode: 'REGULAR', startTime: '08:00', daysOfWeek: [1, 2, 3, 4, 5], enabled: true, steps: [] }], folders: [], weekdays: {} }, true);
  const slot = schApp.scheduleState.slots[0];
  timers.length = 0;
  await schApp.toggleSlotEnabled(slot, false);
  assert.equal(slot.enabled, false);
  assert.equal(schPullCount, 0, '写排课成功后不得同步强拉 GET_SCHEDULE_STATE');
  const fbTimer1 = timers.find((t) => t.ms === 2000 && !t.cleared);
  assert.ok(fbTimer1, '写排课成功后应注册 2s 兜底定时器');
  // 模拟 2s 内收到更高 rev 推送 → 自动取消兜底
  schApp.applyScheduleSnapshot({ bootId: 'b1', rev: 6, tsMs: Date.now(), scheduleSchemaVersion: 2, plans: [], slots: [{ id: 1, mode: 'REGULAR', startTime: '08:00', daysOfWeek: [1, 2, 3, 4, 5], enabled: false, steps: [] }], folders: [], weekdays: {} }, true);
  assert.equal(fbTimer1.cleared, true, '收到新 rev 推送后应取消 2s 兜底定时器');

  // 模拟 2s 内未收到新 rev → 到点自动补拉
  timers.length = 0;
  await schApp.toggleSlotEnabled(schApp.scheduleState.slots[0], true);
  const fbTimer2 = timers.find((t) => t.ms === 2000 && !t.cleared);
  assert.ok(fbTimer2);
  fbTimer2.fn();
  await flush(10);
  assert.equal(schPullCount, 1, '2s 未收到新推送应触发兜底 GET_SCHEDULE_STATE');

  // 9. crypto.js CryptoKey 缓存复用
  const keyBytes = webcrypto.getRandomValues(new Uint8Array(32));
  const keyB64 = Buffer.from(keyBytes).toString('base64');
  const origImport = webcrypto.subtle.importKey.bind(webcrypto.subtle);
  let importCount = 0;
  webcrypto.subtle.importKey = (...args) => {
    importCount++;
    return origImport(...args);
  };
  const env1 = await cryptoApi.encryptEnvelope('{"a":1}', keyB64);
  const env2 = await cryptoApi.encryptEnvelope('{"a":2}', keyB64);
  assert.equal(importCount, 1, '同一密钥连续加密应复用缓存 CryptoKey');
  assert.equal(await cryptoApi.decryptEnvelope(env1, keyB64), '{"a":1}');
  assert.equal(await cryptoApi.decryptEnvelope(env2, keyB64), '{"a":2}');
  assert.equal(importCount, 2, '同一密钥连续解密应复用缓存 CryptoKey');
  webcrypto.subtle.importKey = origImport;

  console.log('PASS web remote responsiveness v225');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
