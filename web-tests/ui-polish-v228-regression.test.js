/**
 * Web 控制台 v228 10 项视觉与交互细节优化回归测试（Node 原生，无第三方依赖）
 * 覆盖：
 * 1. 播放计划 Hero 音量胶囊补齐耳机图标（#i-headphones 与喇叭同尺寸）；
 * 2. 播控首页「远程连接超时，在家可切直连」精简文案与单行防换行；
 * 3. 播放计划模式菜单 `···` 从顶栏下移至小标题行最右侧并与时间槽 34px 右对齐；
 * 4. 时间线节点 `.s-body::before` 呼吸断触（`z-index: 1` + `4px var(--bg)`）及 `.is-next` 高亮；
 * 5. 资源库 TTL 缓存（本地 60s / 网盘 120s）、全事件失效（手动刷新/写操作/切线路/重配对/bootId）、移除 `.lib-sync-strip` 与 `↻` 旋转态 `finally` 复位；
 * 6. 资源库外出模式提示条 `#i-info` + 新文案 + `切换`；
 * 7. 全站空状态精简文案（含计划库文案更新）、横向单行省略与移除 `.empty p` 的 `text-wrap: balance;`；
 * 8. 熏听账本移除 `.album-mono` 首字母方块与第 3 行 `.kid-btn`，改左侧紧凑色点按钮（保留透明热区与点击切换）；
 * 9. 精听工具抽屉改回横向单行胶囊；
 * 10. 播控页单行「下一场预告」与计划页 3 行 Hero 布局、`nextTriggerOfflineBadge` 真实字段校验（无假数据）。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webRoot = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(webRoot, 'index.html'), 'utf8');
const css = fs.readFileSync(path.join(webRoot, 'css/style.css'), 'utf8');
const sw = fs.readFileSync(path.join(webRoot, 'sw.js'), 'utf8');
const appSource = fs.readFileSync(path.join(webRoot, 'js/app.js'), 'utf8');

// 0. 版本号三处同步 v244
assert.ok(html.includes('css/style.css?v=246') && html.includes('js/app.js?v=246'));
assert.ok(sw.includes("CACHE_NAME = 'xunting-shell-v246'"));
assert.ok(appSource.includes("webShellVersion: 'v246'"));

// 1. 计划 Hero 音量胶囊补齐耳机图标与文字
assert.ok(html.includes('<symbol id="i-headphones" viewBox="0 0 24 24">'), '缺少 #i-headphones SVG 图标');
const heroChipMatch = html.match(/class="chip surface hero-vol-chip"[\s\S]*?<\/button>/);
assert.ok(heroChipMatch, '缺少 .hero-vol-chip');
assert.ok(heroChipMatch[0].includes('#i-speaker') && heroChipMatch[0].includes('#i-headphones'), 'Hero 音量胶囊应同时包含喇叭与耳机图标');
assert.ok(heroChipMatch[0].includes('外放 ') && heroChipMatch[0].includes('耳机 '), 'Hero 音量胶囊应同时包含「外放」与「耳机」文字');

// 2. 播控首页超时提示条单行精简
assert.ok(html.includes('class="notice-pill single-line" x-show="transportMode === \'MQTT\''), '超时提示条应使用 single-line');
assert.ok(html.includes('远程连接超时，在家可切直连'), '超时提示条文案应精简为「远程连接超时，在家可切直连」');
assert.ok(!html.includes('远程连接超时，若在家中局域网可切换直连'), '不应残留旧超时长文案');

// 3. 播放计划模式菜单 `···` 从顶栏下移至小标题行并与时间槽 34px 对齐
const topbarMatch = html.match(/<header class="topbar"[^>]*>[\s\S]*?<\/header>/);
assert.ok(topbarMatch && !topbarMatch[0].includes('toggleModeMenu()'), '播放计划顶栏不应再保留模式菜单 ··· 按钮');
const secActsMatch = html.match(/<div class="sec-h-acts" x-show="!selectionMode">[\s\S]*?<\/div>/);
assert.ok(secActsMatch && secActsMatch[0].includes('加时段') && secActsMatch[0].includes('toggleModeMenu()'), '小标题行右侧应包含 + 加时段 与 ··· 按钮');
assert.ok(css.includes('.sec-h-acts') && css.includes('gap: 6px;'), '小标题行操作区应保留 6px 间距');
assert.ok(css.includes('.mode-more-btn { width: 34px; height: 34px;'), '模式 ··· 按钮宽度应为 34px');
assert.ok(html.includes('style="width:34px;height:34px" x-show="!selectionMode"\n                          @click.stop="openSchedSlotMenu(slot)"') || html.includes('width:34px;height:34px" x-show="!selectionMode"'), '时间槽 ··· 按钮应统一为 34px 宽度');

// 4. 时间线节点呼吸断触 + is-next 高亮 + v234 右侧留白与层级防遮挡
assert.ok(css.includes('.slot::before { content: ""; position: absolute; left: 69px;'), '.slot::before 竖线应对齐 54px 时间列与 12px 圆圈中心');
assert.ok(css.includes('.s-body { position: relative; padding-left: 25px;'), '.s-body 左侧内边距应为 25px（节点右侧净空 13px）');
assert.ok(css.includes('z-index: 1;'), '.s-body::before 必须带 z-index: 1');
assert.ok(css.includes('pointer-events: none;'), '.s-body::before 应禁止拦截点击');
assert.ok(css.includes('box-shadow: inset 0 0 0 2.5px var(--accent), 0 0 0 3.5px var(--bg);'), '.s-body::before 应叠加 3.5px var(--bg) 留白');
assert.ok(css.includes('.slot.off .s-body::before { box-shadow: inset 0 0 0 2.5px var(--offline), 0 0 0 3.5px var(--bg); }'), '.slot.off 节点应叠加 3.5px var(--bg)');
assert.ok(css.includes('.slot.is-next .s-body::before { box-shadow: inset 0 0 0 2.5px var(--accent), 0 0 0 3px var(--accent-soft), 0 0 0 5px var(--bg); }'), '.slot.is-next 节点应有收紧后的呼吸高亮');
assert.ok(css.includes('.s-head { position: relative; z-index: 2;'), '.s-head 必须在光晕层之上');
assert.ok(css.includes('.s-meta { position: relative; z-index: 2;'), '.s-meta 必须在光晕层之上');
assert.ok(css.includes('.steps {\n  position: relative;\n  z-index: 2;') || css.includes('.steps {\r\n  position: relative;\r\n  z-index: 2;'), '.steps 卡片必须在光晕层之上');
assert.ok(html.includes("isNextSlot(slot) ? 'is-next' : ''"), '时间槽应绑定 is-next');

// 5. 资源库移除 .lib-sync-strip，改右上角旋转图标
assert.ok(!html.includes('lib-sync-strip'), 'index.html 不应再保留 .lib-sync-strip');
assert.ok(!css.includes('.lib-sync-strip'), 'style.css 不应再保留 .lib-sync-strip');
assert.ok(css.includes('svg.i.is-spinning'), 'style.css 应定义旋转图标样式');
assert.ok(html.includes("(localSyncing || isPending('localScan')) ? 'is-spinning' : ''"), '本地刷新图标应绑定旋转态');
assert.ok(html.includes("(cloudSyncing || cloudLoading) ? 'is-spinning' : ''"), '网盘刷新图标应绑定旋转态');

// 6. 资源库外出模式提示条优化
assert.ok(html.includes('外出模式仅浏览，居家模式可新建/上传'), '资源库外出提示文案应更新');
assert.ok(html.includes('@click="switchTopMode(\'home\')">切换</button>'), '资源库外出提示右侧按钮应精简为「切换」');
assert.ok(!html.includes('切居家</button>'), '不应残留旧「切居家」按钮文案');
const libNotice = html.match(/外出模式仅浏览[\s\S]{0,200}/);
const libNoticeBlock = html.match(/<div class="notice-pill single-line" style="margin-top:10px"[\s\S]*?<\/div>\s*\n/);
assert.ok(libNotice && libNoticeBlock && libNoticeBlock[0].includes('#i-info'), '资源库外出提示左侧应为 #i-info 图标');

// 7. 全站空状态精简与防孤字/单行省略规则
assert.ok(html.includes('点「+ 加时段」新建，或一键套用常用排课样板') && html.includes('可新增此时段，或切到全部查看整套课表'), '排课空状态应使用统一精简双空态模板');
assert.ok(css.includes('.empty p { font-size: 13.5px; color: var(--ink-3); }'), '空状态副文案应恢复自然换行（移除 text-wrap: balance;）');
assert.ok(!css.includes('text-wrap: balance'), '全站样式不应再包含 text-wrap: balance');
assert.ok(html.includes('<h2>跨时段共享进度</h2>'), '计划库副标应更新为「跨时段共享进度」');
assert.ok(html.includes('<b>暂无共享计划</b>') && html.includes('<p>可关联至多个时段，跨时段自动续播。</p>'), '计划库空状态应更新为精简文案');
assert.ok(!html.includes('共享进度计划 · 共用进度') && !html.includes('新建后可被多个时间槽共同引用并共享断点进度。'), '不应残留计划库旧文案');
assert.ok(!css.includes('.info > span { text-wrap: balance; }'), '公共 .info > span 不应再包含 text-wrap: balance;');
assert.ok(css.includes('.info > svg { flex-shrink: 0; margin-top: 1px; }'), '公共 .info > svg 应禁止收缩并对齐首行');
assert.ok(css.includes('.info > span { flex: 1; min-width: 0; text-wrap: wrap; }'), '公共 .info > span 应具备 flex: 1; min-width: 0; 与自然折行');
assert.ok(css.includes('.notice-pill:has(.n-act) .n-body'), '带按钮的横向提示条应启用单行省略防撑高');

// 8. 熏听账本瘦身（无 album-mono、流水改左侧紧凑色点 + 透明点击热区）
assert.ok(!html.includes('album-mono') && !css.includes('.album-mono'), '今日听过专辑应移除首字母方块');
const todayLogBlock = html.slice(html.indexOf('<h2>今日收听流水</h2>'), html.indexOf('<!-- 近7天 -->'));
assert.ok(todayLogBlock.includes('class="log-left"') && todayLogBlock.includes('class="log-role-btn"'), '今日流水左侧时间下方应放置紧凑色点按钮');
assert.ok(todayLogBlock.includes('openRecordRolePicker(rec)'), '色点按钮应保留 openRecordRolePicker 点击交互');
assert.ok(!todayLogBlock.includes('class="kid-btn"'), '今日流水底部不应再保留第 3 行姓名药丸');
assert.ok(css.includes('.log-role-btn::after { content: ""; position: absolute; inset: -6px -10px; }'), '色点按钮应保留透明点击热区');

// 9. 精听工具抽屉改回横向单行胶囊
const toolBlock = css.match(/\.tool \{[\s\S]*?\}/);
assert.ok(toolBlock && toolBlock[0].includes('flex-direction: row;') && toolBlock[0].includes('height: 36px;'), '精听工具按钮应为横向单行 36px 胶囊');

// 10. 播控页单行下一场预告与计划页 3 行 Hero 布局
assert.ok(html.includes('class="next-inline"'), '播控页应使用单行 .next-inline');
assert.ok(html.includes('恢复排课'), '播控页暂停态按钮文案应为「恢复排课」');
assert.ok(html.includes('class="hero-main-line"') && html.includes('class="hero-foot"'), '计划页 Hero 应为 3 行结构（通栏时间+时段名、底行左倒计时右暂停）');
assert.ok(!html.includes('hero-day-prefix') && !css.includes('.hero-day-prefix'), '计划页 Hero 第 2 行大时钟前不应再保留日期前缀');
assert.ok(css.includes('.hero-foot { display: flex; align-items: flex-end;'), '计划页 Hero 第 3 行应底边对齐 align-items: flex-end');
assert.ok(css.includes('.hero-foot .btn.sm { height: 30px;'), '计划页 Hero 右侧暂停按钮高度应收紧至 30–32px');

// 11. 顶栏与外壳 FOUC 防护及品牌元信息一致性
const manifest = JSON.parse(fs.readFileSync(path.join(webRoot, 'manifest.json'), 'utf8'));
assert.ok(html.includes('<meta name="apple-mobile-web-app-title" content="拾级远控" />'), '缺少 apple-mobile-web-app-title 元标签');
assert.ok(/<div class="app-shell"[^>]*x-cloak>/.test(html), '.app-shell 必须带 x-cloak 防止 Alpine 初始化前闪烁');
assert.ok(html.includes('<header class="topbar" x-cloak>'), '.topbar 必须带 x-cloak');
assert.ok(html.includes('<h1 x-show="tab === \'schedules\' && planSeg !== \'lib\'" x-cloak>播放计划</h1>'), '播放计划顶栏 h1 必须带 x-cloak');
assert.ok(html.includes('<h1 x-show="tab === \'library\'" x-cloak>资源库</h1>'), '资源库顶栏 h1 必须带 x-cloak');
assert.ok(html.includes('<h1 x-show="tab === \'stats\'" x-cloak>熏听账本</h1>'), '熏听账本顶栏 h1 必须带 x-cloak');
assert.ok(topbarMatch && !topbarMatch[0].includes('refreshStatsWithFeedback()') && !topbarMatch[0].includes('aria-label="刷新账本"'), '顶栏不应再保留统计圆底刷新按钮');
const statsTodayEyeMatch = html.match(/<div class="hero-eye stats-hero-eye">\s*<span class="ellipsis">今日有效熏听<\/span>([\s\S]*?)<\/div>/);
assert.ok(statsTodayEyeMatch, '「今日有效熏听」行应使用 .hero-eye.stats-hero-eye 布局');
assert.ok(statsTodayEyeMatch[1].includes('class="ibtn faint stats-refresh-btn"'), '账本刷新按钮应复用 .ibtn.faint 轻量图标样式');
assert.ok(statsTodayEyeMatch[1].includes(':disabled="isPending(\'stats\')"'), '账本刷新按钮应保留防连点禁用态');
assert.ok(statsTodayEyeMatch[1].includes('@click="refreshStatsWithFeedback()"'), '账本刷新按钮应保留刷新事件');
assert.ok(statsTodayEyeMatch[1].includes(":class=\"isPending('stats') ? 'is-spinning' : ''\"") && statsTodayEyeMatch[1].includes('<use href="#i-refresh"/>'), '账本刷新按钮应保留旋转动画与刷新图标');
assert.ok(!/>[^<]*刷新[^<]*</.test(statsTodayEyeMatch[1]), '账本刷新按钮不应带“刷新”文字');
assert.ok(css.includes('.stats-hero-eye { justify-content: space-between; }') && css.includes('.stats-refresh-btn { width: 36px; height: 36px; margin: -6px 0; }'), 'style.css 应定义账本刷新按钮对齐样式');
const titleMatch = html.match(/<title>([^<]+)<\/title>/);
assert.ok(titleMatch && titleMatch[1].includes('拾级远控'), '<title> 应为拾级远控');
['寻听', '寻播', '小寻'].forEach((oldBrand) => {
  assert.ok(!titleMatch[1].includes(oldBrand), `<title> 不应残留旧品牌「${oldBrand}」`);
  assert.ok(!String(manifest.name || '').includes(oldBrand), `manifest.name 不应残留旧品牌「${oldBrand}」`);
  assert.ok(!String(manifest.short_name || '').includes(oldBrand), `manifest.short_name 不应残留旧品牌「${oldBrand}」`);
});

// 运行时行为验证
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
  documentElement: { dataset: {}, style: { setProperty() {} } },
  body: { classList: { toggle() {} } }
};
global.localStorage = { getItem: () => null, setItem() {}, removeItem() {} };
global.sessionStorage = { getItem: () => null, setItem() {}, removeItem() {} };
global.confirm = () => true;

const sandbox = {
  window: global.window,
  document: global.document,
  localStorage: global.localStorage,
  sessionStorage: global.sessionStorage,
  confirm: global.confirm,
  Date,
  URLSearchParams,
  console,
  setTimeout: () => 0,
  clearTimeout: () => {},
  setInterval: () => 0,
  clearInterval: () => {}
};
vm.runInNewContext(appSource, sandbox);

(async () => {
  const app = sandbox.xuntingApp();
  app.toast = () => {};
  app.refreshDownloads = async () => {};

  // A. TTL 缓存命中 + 过期后台刷新 + finally 复位旋转态
  let localCalls = 0;
  let cloudCalls = 0;
  let throwErr = false;
  app.localAutoScanned = true;
  app.cmd = async (action, payload) => {
    if (throwErr) throw new Error('network down');
    if (action === 'LIST_LOCAL_DIR') {
      localCalls++;
      return { parentFolder: null, folders: [{ id: 1, name: 'F1', relativePath: 'F1' }], tracks: [] };
    }
    if (action === 'LIST_CLOUD_DIR') {
      cloudCalls++;
      return { source: null, currentPath: payload.remotePath, entries: [{ name: 'C1', remotePath: '/C1', isDirectory: true }] };
    }
    return {};
  };

  await app.loadLocalDir(0, []);
  assert.equal(localCalls, 1);
  assert.ok(app._localDirCache['0'].ts > 0, '_localDirCache 应记录 ts');
  await app.loadLocalDir(0, []);
  assert.equal(localCalls, 1, '本地 60s 内应命中缓存不发请求');
  app._localDirCache['0'].ts = Date.now() - 61000;
  app._localDirCache['0'].fetchedAtMs = app._localDirCache['0'].ts;
  await app.loadLocalDir(0, []);
  assert.equal(localCalls, 2, '本地超过 60s 应触发后台刷新');

  await app.loadCloudDir('/quark');
  assert.equal(cloudCalls, 1);
  assert.ok(app._cloudDirCache['/quark'].ts > 0, '_cloudDirCache 应记录 ts');
  await app.loadCloudDir('/quark');
  assert.equal(cloudCalls, 1, '网盘 120s 内应命中缓存不发请求');
  app._cloudDirCache['/quark'].ts = Date.now() - 121000;
  app._cloudDirCache['/quark'].fetchedAtMs = app._cloudDirCache['/quark'].ts;
  await app.loadCloudDir('/quark');
  assert.equal(cloudCalls, 2, '网盘超过 120s 应触发后台刷新');

  // 报错时 finally 必须复位旋转态
  throwErr = true;
  await assert.rejects(() => app.loadLocalDir(0, [], { force: true }));
  assert.equal(app.localSyncing, false, '本地请求报错后 localSyncing 必须复位');
  assert.equal(app.localLoading, false, '本地请求报错后 localLoading 必须复位');
  await assert.rejects(() => app.loadCloudDir('/quark', true, true));
  assert.equal(app.cloudSyncing, false, '网盘请求报错后 cloudSyncing 必须复位');
  assert.equal(app.cloudLoading, false, '网盘请求报错后 cloudLoading 必须复位');
  throwErr = false;

  // 事件失效：bootId 变化清空整份目录缓存
  app._evaluateIncomingVersion('status', { bootId: 'bootA', rev: 1, tsMs: 1000 });
  app.invalidateDirCache('all');
  await app.loadLocalDir(0, []);
  await app.loadCloudDir('/quark');
  assert.equal(localCalls, 3);
  assert.equal(cloudCalls, 3);
  // 模拟 bootId 变化（不直接调用 invalidateDirCache）
  app.window = undefined;
  global.window.XuntingTransport = {
    evaluateMonotonicVersion: (cur, inc) => ({ accept: true, reset: cur.bootId !== inc.bootId, bootId: inc.bootId, rev: inc.rev, tsMs: inc.tsMs })
  };
  app._evaluateIncomingVersion('status', { bootId: 'bootB', rev: 1, tsMs: 2000 });
  assert.deepEqual({ ...app._localDirCache }, {}, 'bootId 变化必须清空 _localDirCache');
  assert.deepEqual({ ...app._cloudDirCache }, {}, 'bootId 变化必须清空 _cloudDirCache');

  // B. 下一场预告格式化与离线进度真实字段校验
  const baseNow = new Date(2026, 11, 23, 14, 9, 0);
  app.clockMinuteTick = baseNow.getTime();
  app.scheduleState.control.isPaused = false;
  app.status.nextTrigger = {
    scheduleId: 42,
    scheduleName: '放学',
    label: '上学日',
    epochSec: Math.floor(new Date(2026, 11, 23, 16, 20, 0).getTime() / 1000),
    cachedReady: '22/22'
  };
  assert.equal(app.isNextSlot({ id: 42 }), true);
  assert.equal(app.isNextSlot({ id: 43 }), false);
  assert.equal(app.playerNextTriggerTimeText(), '16:20');
  assert.equal(app.playerNextTriggerSummaryText(), '放学 · 还有 2小时11分');
  assert.equal(app.scheduleHeroSubText(), '还有 2小时11分');
  assert.equal(app.nextTriggerOfflineBadge(), '22/22');

  // 无有效离线进度时不得伪造占位
  app.status.nextTrigger.cachedReady = '0/0';
  assert.equal(app.nextTriggerOfflineBadge(), '');
  app.status.nextTrigger.cachedReady = '';
  assert.equal(app.nextTriggerOfflineBadge(), '');

  // 跨天：第 2 行保持干净时间+时段名，第 3 行前置日期并用 · 分隔（双端共用 formatCountdownDuration）
  app.clockMinuteTick = new Date(2026, 11, 23, 22, 0, 0).getTime();
  app.status.nextTrigger.scheduleName = '早起·大宝';
  app.status.nextTrigger.epochSec = Math.floor(new Date(2026, 11, 24, 7, 10, 0).getTime() / 1000);
  assert.equal(app.formatCountdownDuration(9 * 3600 + 10 * 60), '9小时10分');
  assert.equal(app.playerNextTriggerTimeText(), '明天 07:10');
  assert.equal(app.scheduleHeroSubText(), '明天 · 还有 9小时10分');
  assert.equal(app.playerNextTriggerSummaryText(), '早起·大宝 · 还有 9小时10分');

  // 跨天整点（无余分钟不带 0 分）
  app.status.nextTrigger.epochSec = Math.floor(new Date(2026, 11, 24, 7, 0, 0).getTime() / 1000);
  assert.equal(app.scheduleHeroSubText(), '明天 · 还有 9小时');
  assert.equal(app.playerNextTriggerSummaryText(), '早起·大宝 · 还有 9小时');

  // 不足 1 小时跨天统一为「明天 · 还有 XX分钟」
  app.clockMinuteTick = new Date(2026, 11, 23, 23, 30, 0).getTime();
  app.status.nextTrigger.epochSec = Math.floor(new Date(2026, 11, 24, 0, 15, 0).getTime() / 1000);
  assert.equal(app.scheduleHeroSubText(), '明天 · 还有 45分钟');
  assert.equal(app.playerNextTriggerSummaryText(), '早起·大宝 · 还有 45分钟');

  // 后天与 3 天后（dayOffset=2 / dayOffset=3）
  app.clockMinuteTick = new Date(2026, 11, 23, 12, 0, 0).getTime();
  app.status.nextTrigger.epochSec = Math.floor(new Date(2026, 11, 25, 15, 0, 0).getTime() / 1000);
  assert.equal(app.playerNextTriggerTimeText(), '后天 15:00');
  assert.equal(app.scheduleHeroSubText(), '后天 · 还有 2天3小时');

  app.status.nextTrigger.epochSec = Math.floor(new Date(2026, 11, 26, 12, 0, 0).getTime() / 1000);
  assert.equal(app.playerNextTriggerTimeText(), '12-26 12:00');
  assert.equal(app.scheduleHeroSubText(), '12-26 · 还有 3天');

  // <60s 边界：直接输出「即将开始」，不得拼出「还有 即将开始」
  app.clockMinuteTick = new Date(2026, 11, 23, 12, 0, 0).getTime();
  app.status.nextTrigger.epochSec = Math.floor(new Date(2026, 11, 23, 12, 0, 30).getTime() / 1000);
  assert.equal(app.nextTriggerCountdownText(), '即将开始');
  assert.equal(app.scheduleHeroSubText(), '即将开始');
  assert.ok(!app.scheduleHeroSubText().includes('还有'));

  // 暂停与无排期
  app.scheduleState.control.isPaused = true;
  assert.equal(app.isNextSlot({ id: 42 }), false);
  assert.equal(app.scheduleHeroSubText(), '手动点播不受影响');
  app.scheduleState.control.isPaused = false;
  app.status.nextTrigger = null;
  assert.equal(app.scheduleHeroSubText(), '暂无下一场排期');

  // C. 跨页切换第 0 帧初始态（未调用 init() 前即生效，避免首帧闪现旧顶栏）
  sandbox.window.location.search = '?target=local';
  const localSwitchApp = sandbox.xuntingApp();
  assert.equal(localSwitchApp.transportMode, 'LOCAL');
  assert.equal(localSwitchApp.switchingHandshake, true);
  assert.equal(localSwitchApp.modeSwitchingMask, true);
  assert.equal(localSwitchApp.pairingLabel(), '切换中…');

  sandbox.window.location.search = '?target=remote';
  const remoteSwitchApp = sandbox.xuntingApp();
  assert.equal(remoteSwitchApp.transportMode, 'MQTT');
  assert.equal(remoteSwitchApp.modeSwitchingMask, true);
  assert.ok(remoteSwitchApp.modeSwitchingText.includes('外出模式'));

  sandbox.window.location.search = '';
  const normalApp = sandbox.xuntingApp();
  assert.equal(normalApp.modeSwitchingMask, false);
  assert.equal(normalApp.switchingHandshake, false);

  // D. v231 三处克制微调校验
  assert.ok(html.includes('<div class="r-t">加入排课计划</div>') && !html.includes('>入排课计划<') && !html.includes('加加入'), '目录操作菜单应补全为「加入排课计划」且无重复字');
  assert.ok(css.includes('.sh-b:has(> .q-item) { gap: 2px; }'), '播放列表弹层条目间距应收紧至 2px');
  const qItemBlock = css.match(/\.q-item \{[\s\S]*?\}/);
  assert.ok(qItemBlock && qItemBlock[0].includes('padding: 8px 10px 8px 6px;') && !qItemBlock[0].includes('border-bottom'), '播放列表单项 padding 应收紧且不得新增分隔线');
  assert.ok(css.includes('.q-item .qt b { display: block; font-size: 14.5px; line-height: 20px; font-weight: 500; }') && css.includes('.q-item .qt span { display: block; font-size: 12px; line-height: 16px; color: var(--ink-3); }'), '播放列表曲名与元信息应收紧行高');
  const gbtnBlock = css.match(/\.gbtn \{[\s\S]*?\}/);
  assert.ok(gbtnBlock && gbtnBlock[0].includes('flex-direction: row;') && gbtnBlock[0].includes('min-height: 48px;') && gbtnBlock[0].includes('align-items: baseline;') && gbtnBlock[0].includes('gap: 3px;'), '定时停止预设按钮应改为单行基线对齐且高度约 48px');
  assert.ok(html.includes('class="gbtn gbtn-custom"') && html.includes('<use href="#i-edit"/>'), '定时停止自定义按钮应保留原 SVG 细线图标');

  console.log('PASS ui-polish-v228-regression.test.js');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
