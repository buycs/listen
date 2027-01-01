/**
 * Web v219 默认公网远控地址切换与 localStorage 平滑迁移回归测试（Node 原生）
 * 覆盖：
 * 1. 全新配置默认使用 https://listen.xtbox.top；
 * 2. 旧默认 workers.dev（末尾有无 /）自动迁移；
 * 3. 自定义自建公网地址严格保留不被覆盖；
 * 4. v222 版本号与输入框占位同步。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');

const webDir = path.resolve(__dirname, '../app/src/main/assets/web');
const html = fs.readFileSync(path.join(webDir, 'index.html'), 'utf8');
const js = fs.readFileSync(path.join(webDir, 'js/app.js'), 'utf8');
const sw = fs.readFileSync(path.join(webDir, 'sw.js'), 'utf8');

const NEW_DEFAULT = 'https://listen.xtbox.top';
const LEGACY_DEFAULT = 'https://listen.xunting.workers.dev';

class MemoryStorage {
  constructor() { this.map = new Map(); }
  getItem(k) { return this.map.has(k) ? this.map.get(k) : null; }
  setItem(k, v) { this.map.set(String(k), String(v)); }
  removeItem(k) { this.map.delete(k); }
  clear() { this.map.clear(); }
}

const storage = new MemoryStorage();
global.localStorage = storage;
const transport = require(path.join(webDir, 'js/transport.js'));

assert.ok(html.includes('?v=246') && sw.includes('xunting-shell-v246') && js.includes("webShellVersion: 'v246'"), 'Web 壳版本应为 v234');
assert.ok(html.includes('placeholder="https://listen.xtbox.top"'), 'Web 配对表单占位应同步新默认域名');
assert.ok(!html.includes(LEGACY_DEFAULT), 'Web 页面占位不得残留旧默认 workers.dev 地址');
assert.equal(transport.DEFAULT_REMOTE_URL, NEW_DEFAULT);
assert.equal(transport.BRAND_CONFIG.defaultRemoteUrl, NEW_DEFAULT);
assert.equal(transport.BRAND_CONFIG.remoteUrlPlaceholder, NEW_DEFAULT);

// 1. 全新配置默认使用新域名
assert.equal(transport.resolveRemoteUrl('', ''), NEW_DEFAULT);
assert.equal(transport.resolveRemoteUrl(null, null), NEW_DEFAULT);
assert.equal(transport.resolveRemoteUrl('', '   '), NEW_DEFAULT);

// 2. 旧默认地址（含末尾斜杠）自动迁移
assert.equal(transport.normalizeRemoteUrl(LEGACY_DEFAULT), NEW_DEFAULT);
assert.equal(transport.normalizeRemoteUrl(LEGACY_DEFAULT + '/'), NEW_DEFAULT);
assert.equal(transport.normalizeRemoteUrl(LEGACY_DEFAULT.toUpperCase() + '///'), NEW_DEFAULT);
assert.equal(transport.resolveRemoteUrl(LEGACY_DEFAULT + '/', ''), NEW_DEFAULT);

// 3. 自定义自建地址不被覆盖；旧默认地址让位于表单中的自定义地址
const custom = 'https://remote.example.com';
assert.equal(transport.normalizeRemoteUrl(custom + '/'), custom);
assert.equal(transport.resolveRemoteUrl(custom + '/', ''), custom);
assert.equal(transport.resolveRemoteUrl(LEGACY_DEFAULT + '/', custom + '/'), custom);

// 4. localStorage 一次性迁移：旧默认 -> 新默认
storage.clear();
storage.setItem('xunting_saved_remote_url', LEGACY_DEFAULT + '/');
storage.setItem('xunting_pairing_v1', JSON.stringify({
  v: 2, m: 'pool', d: 'xt-demo', k: 'demo-key', lan: 'http://192.168.1.50:8080',
  pub: LEGACY_DEFAULT, pin: '2468'
}));
assert.equal(transport.loadSavedRemoteUrl(), NEW_DEFAULT);
assert.equal(storage.getItem('xunting_saved_remote_url'), NEW_DEFAULT);
assert.equal(JSON.parse(storage.getItem('xunting_pairing_v1')).pub, NEW_DEFAULT);
const migratedCfg = transport.loadSavedConfig();
assert.equal(migratedCfg.pub, NEW_DEFAULT);

// 5. localStorage 自定义自建地址严格保留
storage.clear();
storage.setItem('xunting_saved_remote_url', custom + '/');
storage.setItem('xunting_pairing_v1', JSON.stringify({
  v: 2, m: 'pool', d: 'xt-demo', k: 'demo-key', lan: 'http://192.168.1.50:8080',
  pub: custom + '/', pin: '2468'
}));
assert.equal(transport.loadSavedRemoteUrl(), custom);
assert.equal(storage.getItem('xunting_saved_remote_url'), custom + '/');
assert.equal(JSON.parse(storage.getItem('xunting_pairing_v1')).pub, custom + '/');
assert.equal(transport.migrateStoredLegacyRemoteUrls(), false, '自定义地址再次迁移不得产生改写');

// 6. 空 localStorage 回退新默认
storage.clear();
assert.equal(transport.loadSavedRemoteUrl(), NEW_DEFAULT);

console.log('PASS web default domain migration v219 regression');
