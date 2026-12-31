/**
 * 熏听账本「听熟度排行」跟随听众角色切换回归测试（保持 Web 壳 v234）：
 * 1. index.html / js/app.js / sw.js 版本号均保持 v234；
 * 2. index.html 听熟度排行绑定 statsTopTracks()、statsAlbumsEmptyText()、statsTopTracksEmptyText()；
 * 3. applyStats 保留 byRole[rid].topTracks（含空数组 []），不被 sharedTopTracks 覆盖；
 * 4. 切换角色 ALL -> r_1 -> r_2 -> r_3（空记录）时，albums/topTracks/空态文案均准确更新；
 * 5. 切换角色未命中缓存且请求未返回时，不残留上一角色排行数据；
 * 6. 兼容老版 App byRole 无 topTracks 字段时平滑回退。
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');

// 1. 保持 v234 版本一致性
assert.ok(html.includes('css/style.css?v=244'), 'index.html CSS 版本应保持 v234');
assert.ok(html.includes('js/app.js?v=244'), 'index.html JS 版本应保持 v234');
assert.ok(js.includes("webShellVersion: 'v244'"), 'app.js webShellVersion 应保持 v234');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v244';"), 'sw.js 缓存名应保持 xunting-shell-v244');

// 2. HTML 模板绑定核验
assert.ok(html.includes('x-text="statsAlbumsEmptyText()"'), '专辑空态应绑定 statsAlbumsEmptyText()');
assert.ok(html.includes('x-for="(tr, i) in statsTopTracks()"'), '单曲排行应绑定 statsTopTracks()');
assert.ok(html.includes('x-show="statsTopTracks().length === 0"'), '单曲空态显示条件应基于 statsTopTracks()');
assert.ok(html.includes('x-text="statsTopTracksEmptyText()"'), '单曲空态应绑定 statsTopTracksEmptyText()');

// 3. VM 加载 app 实例
const ctx = {
  console,
  setTimeout,
  clearTimeout,
  setInterval: () => 0,
  clearInterval: () => {},
  Date,
  Math,
  JSON,
  Number,
  String,
  Boolean,
  Array,
  Object,
  RegExp,
  Promise,
  Error,
  Map,
  Set,
  localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
  location: { protocol: 'https:', hostname: 'listen.xtbox.top', href: 'https://listen.xtbox.top/', hash: '' },
  navigator: {},
  history: { replaceState: () => {}, pushState: () => {} },
  window: null,
  document: {
    addEventListener: () => {},
    querySelector: () => null,
    body: { classList: { toggle: () => {}, add: () => {}, remove: () => {} } },
    documentElement: { setAttribute: () => {}, getAttribute: () => null }
  },
  Alpine: { data: () => {} }
};
ctx.window = ctx;
ctx.window.XuntingTransport = {
  DEFAULT_REMOTE_URL: 'https://listen.xtbox.top',
  loadConfig: () => null,
  clearConfig: () => {}
};
vm.runInNewContext(js, ctx, { filename: 'app.js' });

const app = ctx.xuntingApp();
app.saveStatusCacheThrottled = () => {};
app.finishBoot = () => {};
app._finishModeSwitchingIfRestored = () => {};
app.toast = () => {};

const roles = [
  { id: 'r_1', name: '大宝', colorHex: '#4E8A6E', dailyTargetMinutes: 120 },
  { id: 'r_2', name: '二宝', colorHex: '#5B7FA6', dailyTargetMinutes: 90 },
  { id: 'r_3', name: '三宝', colorHex: '#C2845A', dailyTargetMinutes: 60 }
];

(async () => {
  app.status.roles = roles;
  app.statsRoleFilter = 'ALL';

  const allStatsResponse = {
    todayMinutes: 40,
    weekMinutes: 60,
    totalMinutes: 100,
    dailyTargetMinutes: 60,
    globalDailyTargetMinutes: 60,
    roles,
    todayRoleMinutes: { r_1: 20, r_2: 20, r_3: 0 },
    todayTotalSeconds: 2400,
    todayUnassignedSeconds: 0,
    albums: [
      { folderId: 10, name: '英语', trackCount: 2, listenedCount: 2, totalPlays: 5, avgPlays: 2.5 },
      { folderId: 20, name: '语文', trackCount: 1, listenedCount: 1, totalPlays: 1, avgPlays: 1.0 }
    ],
    topTracks: [
      { trackId: 1, title: '英语第一课', playCount: 3 },
      { trackId: 2, title: '英语第二课', playCount: 2 },
      { trackId: 3, title: '语文古诗', playCount: 1 }
    ],
    byRole: {
      r_1: {
        todayMinutes: 20, weekMinutes: 20, totalMinutes: 20, dailyTargetMinutes: 120,
        todayBySubject: [], weekBySubject: [], daily: [], monthly: [],
        albums: [{ folderId: 10, name: '英语', trackCount: 2, listenedCount: 1, totalPlays: 2, avgPlays: 1.0 }],
        topTracks: [{ trackId: 1, title: '英语第一课', playCount: 2 }]
      },
      r_2: {
        todayMinutes: 20, weekMinutes: 20, totalMinutes: 20, dailyTargetMinutes: 90,
        todayBySubject: [], weekBySubject: [], daily: [], monthly: [],
        albums: [
          { folderId: 20, name: '语文', trackCount: 1, listenedCount: 1, totalPlays: 1, avgPlays: 1.0 },
          { folderId: 10, name: '英语', trackCount: 2, listenedCount: 1, totalPlays: 1, avgPlays: 0.5 }
        ],
        topTracks: [
          { trackId: 3, title: '语文古诗', playCount: 1 },
          { trackId: 1, title: '英语第一课', playCount: 1 }
        ]
      },
      r_3: {
        todayMinutes: 0, weekMinutes: 0, totalMinutes: 0, dailyTargetMinutes: 60,
        todayBySubject: [], weekBySubject: [], daily: [], monthly: [],
        albums: [],
        topTracks: []
      }
    }
  };

  app.applyStats(allStatsResponse, 'ALL');
  assert.deepEqual(Array.from(app.statsAlbums().map((a) => a.folderId)), [10, 20]);
  assert.deepEqual(Array.from(app.statsTopTracks().map((t) => `${t.trackId}:${t.playCount}`)), ['1:3', '2:2', '3:1']);
  assert.equal(app.statsAlbumsEmptyText(), '暂无专辑/目录听熟数据');
  assert.equal(app.statsTopTracksEmptyText(), '还没有单曲听熟数据');

  // 切到 r_1
  await app.selectStatsRoleFilter('r_1');
  assert.deepEqual(Array.from(app.statsAlbums().map((a) => `${a.folderId}:${a.totalPlays}`)), ['10:2']);
  assert.deepEqual(Array.from(app.statsTopTracks().map((t) => `${t.trackId}:${t.playCount}`)), ['1:2']);

  // 切到 r_2
  await app.selectStatsRoleFilter('r_2');
  assert.deepEqual(Array.from(app.statsAlbums().map((a) => `${a.folderId}:${a.totalPlays}`)), ['20:1', '10:1']);
  assert.deepEqual(Array.from(app.statsTopTracks().map((t) => `${t.trackId}:${t.playCount}`)), ['3:1', '1:1']);

  // 切到空角色 r_3：空数组必须生效，不被 sharedTopTracks 覆盖
  await app.selectStatsRoleFilter('r_3');
  assert.deepEqual(Array.from(app.statsAlbums()), []);
  assert.deepEqual(Array.from(app.statsTopTracks()), []);
  assert.equal(app.statsAlbumsEmptyText(), '「三宝」暂无专辑听熟记录');
  assert.equal(app.statsTopTracksEmptyText(), '「三宝」暂无单曲听熟记录');

  // 未命中缓存且请求未返回时，不得残留上一角色的排行数据
  app.statsByRole = {};
  app.stats = Object.assign({}, app.stats, {
    albums: [{ folderId: 10, name: '英语', trackCount: 2, listenedCount: 1, totalPlays: 2, avgPlays: 1.0 }],
    topTracks: [{ trackId: 1, title: '英语第一课', playCount: 2 }]
  });
  app._statsAppliedFilter = 'r_1';
  app.statsRoleFilter = 'r_1';
  let resolveSlow;
  app.cmd = () => new Promise((resolve) => { resolveSlow = resolve; });
  const pendingSwitch = app.selectStatsRoleFilter('r_2');
  assert.deepEqual(Array.from(app.statsAlbums()), [], '切角色等待响应期间不应残留上一角色专辑排行');
  assert.deepEqual(Array.from(app.statsTopTracks()), [], '切角色等待响应期间不应残留上一角色单曲排行');
  resolveSlow({
    todayMinutes: 10, weekMinutes: 10, totalMinutes: 10, dailyTargetMinutes: 90,
    globalDailyTargetMinutes: 60, roles, todayRoleMinutes: { r_1: 20, r_2: 10, r_3: 0 },
    albums: [{ folderId: 20, name: '语文', trackCount: 1, listenedCount: 1, totalPlays: 1, avgPlays: 1.0 }],
    topTracks: [{ trackId: 3, title: '语文古诗', playCount: 1 }]
  });
  await pendingSwitch;
  assert.deepEqual(Array.from(app.statsAlbums().map((a) => a.folderId)), [20]);
  assert.deepEqual(Array.from(app.statsTopTracks().map((t) => t.trackId)), [3]);

  // 竞态场景：请求 ALL 返回时用户已切到 r_1 且 response.byRole 含 r_1 -> 直接应用 r_1 缓存
  app.statsByRole = {};
  app.statsRoleFilter = 'r_1';
  app._statsAppliedFilter = 'ALL';
  app.refreshStats = () => { throw new Error('命中 byRole 时不应重复发请求'); };
  app.applyStats(allStatsResponse, 'ALL');
  assert.equal(app._statsAppliedFilter, 'r_1');
  assert.deepEqual(app.statsTopTracks().map((t) => `${t.trackId}:${t.playCount}`), ['1:2']);

  // 兼容老版 App：byRole 中缺失 topTracks 字段时平滑回退 sharedTopTracks
  app.statsByRole = {};
  app.statsRoleFilter = 'ALL';
  app.applyStats({
    todayMinutes: 20, weekMinutes: 20, totalMinutes: 20, dailyTargetMinutes: 60,
    globalDailyTargetMinutes: 60, roles, todayRoleMinutes: { r_1: 20, r_2: 0, r_3: 0 },
    albums: [],
    topTracks: [{ trackId: 9, title: '旧版共享曲目', playCount: 4 }],
    byRole: {
      r_1: { todayMinutes: 20, weekMinutes: 20, totalMinutes: 20, dailyTargetMinutes: 120, albums: [] }
    }
  }, 'ALL');
  await app.selectStatsRoleFilter('r_1');
  assert.deepEqual(app.statsTopTracks().map((t) => t.trackId), [9]);

  console.log('PASS ledger mastery role filter v234 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
