/**
 * Web 控制台 v229 清空播放队列回归测试（Node 原生，无第三方依赖）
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
const manifest = JSON.parse(fs.readFileSync(path.join(webRoot, 'manifest.json'), 'utf8'));

// 1. 三处版本号同步为 v234 + 品牌更名为「拾级远控」（保留手机端「拾级伴听」）
assert.ok(html.includes('css/style.css?v=244'), 'index.html style.css 版本应为 v234');
assert.ok(html.includes('js/crypto.js?v=244'), 'index.html crypto.js 版本应为 v234');
assert.ok(html.includes('js/transport.js?v=244'), 'index.html transport.js 版本应为 v234');
assert.ok(html.includes('js/qr-decoder.js?v=244'), 'index.html qr-decoder.js 版本应为 v234');
assert.ok(html.includes('js/app.js?v=244'), 'index.html app.js 版本应为 v234');
assert.ok(sw.includes("const CACHE_NAME = 'xunting-shell-v244';"), 'sw.js CACHE_NAME 应为 xunting-shell-v244');
assert.ok(sw.includes('./js/app.js?v=244'), 'sw.js SHELL_ASSETS 应为 v234');
assert.ok(appSource.includes("webShellVersion: 'v244'"), 'app.js webShellVersion 应为 v234');
assert.ok(html.includes('<meta name="apple-mobile-web-app-title" content="拾级远控" />'), 'apple-mobile-web-app-title 应为拾级远控');
assert.ok(html.includes('<title>拾级远控</title>'), '<title> 应为拾级远控');
assert.ok(html.includes('<b>拾级远控</b>'), '顶栏标题应为拾级远控');
assert.ok(html.includes('<span>拾级远控 </span>'), '页脚品牌名应为拾级远控');
assert.equal(manifest.name, '拾级远控', 'manifest.name 应为拾级远控');
assert.equal(manifest.short_name, '拾级远控', 'manifest.short_name 应为拾级远控');
assert.ok(String(manifest.description || '').includes('拾级伴听'), 'manifest.description 应保留手机端「拾级伴听」');

// 2. 校验播放列表标题栏「清空」按钮与确认框
assert.ok(html.includes('x-show="status.queue && status.queue.length > 0" :disabled="isPending(\'clearQueue\')" @click="clearQueueConfirmOpen = true">清空</button>'), '播放列表标题栏缺少受空队列与禁用态控制的清空按钮');
assert.ok(html.includes('x-show="clearQueueConfirmOpen"'), '缺少清空确认弹窗');
assert.ok(html.includes('清空当前待播队列？'), '确认弹窗文案不正确');
assert.ok(html.includes('@click="clearQueueConfirmOpen = false">取消</button>'), '确认弹窗缺少取消按钮');
assert.ok(html.includes('@click="clearQueue()" x-text="isPending(\'clearQueue\') ? \'清空中…\' : \'清空\'"'), '确认弹窗缺少防连点清空按钮');

// 2b. 校验公共 .info 自然折行修复及移除局部补丁 pair-foot-tip
assert.ok(!css.includes('.info > span { text-wrap: balance; }'), '公共 .info > span 不应再包含 text-wrap: balance;');
assert.ok(css.includes('.info > svg { flex-shrink: 0; margin-top: 1px; }'), '公共 .info > svg 应禁止收缩并对齐首行');
assert.ok(css.includes('.info > span { flex: 1; min-width: 0; text-wrap: wrap; }'), '公共 .info > span 应具备 flex: 1; min-width: 0; 与自然折行');
assert.ok(!css.includes('pair-foot-tip') && !html.includes('pair-foot-tip'), '应彻底清理局部补丁 pair-foot-tip');
assert.ok(
  html.includes('<div class="info calm" x-show="!!pairingFooterTipText()"><svg class="i sm" aria-hidden="true"><use href="#i-info"/></svg><span x-text="pairingFooterTipText()"></span></div>'),
  '配对弹层底部绿框应直接走公共 .info 并保留动态显示与文案绑定'
);

function createApp(opts) {
  const options = opts || {};
  const win = {
    location: { protocol: 'https:', hostname: 'listen.xtbox.top', href: 'https://listen.xtbox.top/', hash: '' },
    navigator: options.iosStandalone ? { standalone: true } : {},
    matchMedia: (q) => ({ matches: q === '(display-mode: standalone)' && !!options.standaloneMedia }),
    addEventListener() {},
    removeEventListener() {},
    scrollTo() {}
  };
  const doc = {
    hidden: false,
    addEventListener() {},
    removeEventListener() {},
    getElementById() { return null; },
    querySelector() { return null; },
    documentElement: { dataset: {} },
    body: { classList: { toggle() {} } }
  };
  const storage = { getItem: () => null, setItem() {}, removeItem() {} };
  const sandbox = {
    window: win,
    document: doc,
    localStorage: storage,
    sessionStorage: storage,
    console,
    setTimeout: () => 0,
    clearTimeout: () => {},
    setInterval: () => 0,
    clearInterval: () => {}
  };
  vm.runInNewContext(appSource, sandbox);
  return sandbox.xuntingApp();
}

(async () => {
  // 3. 正常发送 CLEAR_QUEUE 并同步为空闲态
  {
    const app = createApp();
    assert.equal(app.webShellVersion, 'v244');
    const sent = [];
    const toasts = [];
    app.toast = (msg) => toasts.push(msg);
    app.transport = {
      sendCommand: async (action, payload) => {
        sent.push({ action, payload });
        return null;
      }
    };
    app.status.playing = true;
    app.status.track = { id: 1, title: '测试曲目', posMs: 12000, durMs: 60000 };
    app.status.activeScheduleName = '早间熏听';
    app.status.queue = [{ trackId: 1, title: '测试曲目' }, { trackId: 2, title: '测试曲目2' }];
    app.status.queueIndex = 1;
    app.status.queueTotal = 2;
    app.playlistOpen = true;
    app.clearQueueConfirmOpen = true;

    const ok = await app.clearQueue();
    assert.equal(ok, true);
    assert.deepEqual(sent, [{ action: 'CLEAR_QUEUE', payload: null }]);
    assert.equal(app.status.playing, false);
    assert.equal(app.status.track, null);
    assert.equal(app.status.activeScheduleName, null);
    assert.ok(Array.isArray(app.status.queue) && app.status.queue.length === 0);
    assert.equal(app.status.queueIndex, 0);
    assert.equal(app.status.queueTotal, 0);
    assert.equal(app.clearQueueConfirmOpen, false);
    assert.equal(app.playlistOpen, false);
    assert.equal(app.pending.clearQueue, false);
    assert.ok(toasts.includes('已清空播放列表'));
  }

  // 4. 防连点：pending.clearQueue === true 时直接拦截
  {
    const app = createApp();
    let calls = 0;
    app.transport = { sendCommand: async () => { calls++; } };
    app.status.queue = [{ trackId: 1, title: 'A' }];
    app.pending.clearQueue = true;
    const ok = await app.clearQueue();
    assert.equal(ok, false);
    assert.equal(calls, 0);
  }

  // 5. 旧版手机端不支持 / 404 降级提示（文案需明确指代手机端「拾级伴听」）
  for (const msg of ['未知指令: CLEAR_QUEUE', 'HTTP 404']) {
    const app = createApp();
    const toasts = [];
    app.toast = (m) => toasts.push(m);
    app.transport = { sendCommand: async () => { throw new Error(msg); } };
    app.status.queue = [{ trackId: 1, title: 'A' }];
    app.playlistOpen = true;
    app.clearQueueConfirmOpen = true;

    assert.equal(app.isUnsupportedClearQueueError(new Error(msg)), true);
    const ok = await app.clearQueue();
    assert.equal(ok, false);
    assert.equal(app.clearQueueConfirmOpen, false);
    assert.equal(app.status.queue.length, 1, '失败时不应清空本地既有队列');
    assert.ok(
      toasts.includes('当前设备版本暂不支持远程清空队列，请更新「拾级伴听」App'),
      `异常 "${msg}" 应给出旧版降级提示`
    );
  }

  // 5b. 超时错误走常规网络/设备提示，绝不误判为旧版不支持
  for (const msg of ['设备响应超时，请确认熏听机在线', 'Request timeout']) {
    const app = createApp();
    const toasts = [];
    app.toast = (m) => toasts.push(m);
    app.transport = { sendCommand: async () => { throw new Error(msg); } };
    app.status.queue = [{ trackId: 1, title: 'A' }];
    app.playlistOpen = true;
    app.clearQueueConfirmOpen = true;

    assert.equal(app.isUnsupportedClearQueueError(new Error(msg)), false, `超时错误 "${msg}" 不应命中旧版不支持`);
    const ok = await app.clearQueue();
    assert.equal(ok, false);
    assert.equal(app.status.queue.length, 1, '失败时不应清空本地既有队列');
    assert.ok(toasts.some((t) => t.startsWith('操作失败：')), `超时错误 "${msg}" 应走常规错误提示`);
    assert.ok(toasts.every((t) => !t.includes('暂不支持') && !t.includes('请更新')), `超时错误 "${msg}" 不应提示更新 App`);
  }

  // 6. PIN_INVALID 鉴权失败提示
  {
    const app = createApp();
    const toasts = [];
    let authFailed = '';
    app.toast = (m) => toasts.push(m);
    app.markLocalAuthFailed = (code) => { authFailed = code; };
    app.transport = { sendCommand: async () => { throw new Error('PIN_INVALID'); } };
    app.status.queue = [{ trackId: 1, title: 'A' }];
    app.clearQueueConfirmOpen = true;

    const ok = await app.clearQueue();
    assert.equal(ok, false);
    assert.equal(authFailed, 'PIN_INVALID');
    assert.ok(toasts.includes('PIN 码不匹配，请在配对页核对 PIN'));
  }

  // 7. 配对弹层底部绿框条件文案组合
  {
    // 非 standalone + 公共池：两条用中文分号拼接
    const a1 = createApp({ standaloneMedia: false, iosStandalone: false });
    a1.transportMode = 'MQTT';
    a1.pairForm.m = 'pool';
    assert.equal(
      a1.pairingFooterTipText(),
      '可添加到手机主屏幕作为独立 App 使用；公共池仅作个人家用轻量远控，高可用建议自建私有 EMQX。'
    );

    // 非 standalone + 私有 EMQX / 纯局域网：仅主屏幕引导
    const a2 = createApp({ standaloneMedia: false, iosStandalone: false });
    a2.transportMode = 'MQTT';
    a2.pairForm.m = 'private';
    assert.equal(a2.pairingFooterTipText(), '可添加到手机主屏幕作为独立 App 使用');

    const a3 = createApp({ standaloneMedia: false, iosStandalone: false });
    a3.transportMode = 'LOCAL';
    a3.pairForm.m = 'pool';
    assert.equal(a3.pairingFooterTipText(), '可添加到手机主屏幕作为独立 App 使用');

    // standalone（matchMedia 或 iOS navigator.standalone）+ 公共池：仅公共池提示
    const a4 = createApp({ standaloneMedia: true, iosStandalone: false });
    a4.transportMode = 'MQTT';
    a4.pairForm.m = 'pool';
    assert.equal(a4.pairingFooterTipText(), '公共池仅作个人家用轻量远控，高可用建议自建私有 EMQX。');

    const a5 = createApp({ standaloneMedia: false, iosStandalone: true });
    a5.transportMode = 'MQTT';
    a5.pairForm.m = 'pool';
    assert.equal(a5.pairingFooterTipText(), '公共池仅作个人家用轻量远控，高可用建议自建私有 EMQX。');

    // standalone + 私有 EMQX / 纯局域网：空串（整块隐藏）
    const a6 = createApp({ standaloneMedia: true, iosStandalone: false });
    a6.transportMode = 'MQTT';
    a6.pairForm.m = 'private';
    assert.equal(a6.pairingFooterTipText(), '');

    const a7 = createApp({ standaloneMedia: false, iosStandalone: true });
    a7.transportMode = 'LOCAL';
    a7.pairForm.m = 'pool';
    assert.equal(a7.pairingFooterTipText(), '');
  }

  console.log('PASS clear-queue-v229-regression.test.js');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
