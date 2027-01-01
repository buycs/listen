/**
 * Web v218 设备本地新建目录 / 局域网上传队列回归测试（Node 原生，无第三方依赖）
 * 覆盖：
 * 1. v218 版本号、设备本地入口按钮与弹窗静态结构；
 * 2. 居家 LOCAL / 外出 MQTT 模式边界提示且不发起无效请求；
 * 3. 新建目录名称校验、PIN Header 与请求参数；
 * 4. 文件夹上传按音频白名单过滤非音频并保留相对路径；
 * 5. 串行 XHR 队列（并发=1）、跳过/失败统计、进度与取消 abort 清理剩余队列。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const webDir = path.resolve(__dirname, '../app/src/main/assets/web');
const appSource = fs.readFileSync(path.join(webDir, 'js/app.js'), 'utf8');
const html = fs.readFileSync(path.join(webDir, 'index.html'), 'utf8');
const sw = fs.readFileSync(path.join(webDir, 'sw.js'), 'utf8');
const css = fs.readFileSync(path.join(webDir, 'css/style.css'), 'utf8');

assert.ok(html.includes('?v=246') && sw.includes('xunting-shell-v246') && appSource.includes("webShellVersion: 'v246'"), 'Web 壳版本应为 v234');
assert.ok(html.includes('openLocalMkdirDialog()') && html.includes('openLocalUploadDialog()'), '设备本地缺少新建目录/上传入口');
assert.ok(html.includes('webkitdirectory') && html.includes('同名跳过') && html.includes('同名覆盖'), '上传弹窗缺少文件夹/同名策略控件');
assert.ok(css.includes('.upload-progress-track'), '上传进度样式缺失');

const fetchCalls = [];
let fetchResponder = async () => ({ ok: true, status: 200, json: async () => ({ ok: true }) });

const xhrLog = [];
let xhrBehavior = () => ({ status: 200, body: { ok: true, status: 'uploaded' } });
class FakeXHR {
  constructor() {
    this.upload = {};
    this.headers = {};
    this.status = 0;
    this.responseText = '';
    this.aborted = false;
    xhrLog.push(this);
  }
  open(method, url, async) {
    this.method = method;
    this.url = url;
    this.async = async;
  }
  setRequestHeader(k, v) {
    this.headers[k] = v;
  }
  send(file) {
    this.file = file;
    const behavior = xhrBehavior(this, file) || {};
    if (behavior.manual) return;
    this.upload.onprogress && this.upload.onprogress({ lengthComputable: true, loaded: 50, total: 100 });
    const status = behavior.status || 200;
    const body = behavior.body || { ok: true, status: 'uploaded' };
    setTimeout(() => {
      this.status = status;
      this.responseText = JSON.stringify(body);
      if (this.onload) this.onload();
      if (this.onloadend) this.onloadend();
    }, 0);
  }
  abort() {
    this.aborted = true;
    if (this.onabort) this.onabort();
    if (this.onloadend) this.onloadend();
  }
}

global.window = {
  location: { href: 'http://192.168.1.9:8080/', hash: '', pathname: '/', search: '', protocol: 'http:', origin: 'http://192.168.1.9:8080' },
  history: { pushState() {}, replaceState() {} },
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
global.sessionStorage = { getItem() { return null; }, setItem() {}, removeItem() {} };
global.localStorage = { getItem() { return null; }, setItem() {}, removeItem() {} };
global.navigator = { mediaDevices: undefined };
global.XMLHttpRequest = FakeXHR;
global.fetch = async (url, options = {}) => {
  fetchCalls.push({ url, options });
  return fetchResponder(url, options);
};

vm.runInThisContext(`${appSource}\n;globalThis.__xuntingApp = xuntingApp;`, { filename: 'web-console/js/app.js' });
const app = global.__xuntingApp();

app.transportMode = 'LOCAL';
app.pairForm = { pin: '1234' };
app.pending = {};
app.localAutoScanned = true;
app.localBreadcrumbs = [{ id: 5, name: '英语启蒙', relativePath: '英语启蒙' }];
app.currentParentId = 5;
app.currentParentFolder = { id: 5, name: '英语启蒙', relativePath: '英语启蒙' };
app.toastMessages = [];
app.toast = function (msg) { this.toastMessages.push(msg); };
app.loadLocalDir = async function (id) {
  this.reloadCount = (this.reloadCount || 0) + 1;
  this.lastReloadParentId = id;
};

(async () => {
  assert.equal(app.webShellVersion, 'v246');
  assert.equal(app.currentLocalRelativeDir(), '英语启蒙');
  assert.equal(app.localUploadTargetPathLabel(), '设备本地 / 英语启蒙');

  // 1. 外出 MQTT 模式：按钮弱化展示、点击仅提示且不请求
  app.transportMode = 'MQTT';
  app.toastMessages = [];
  fetchCalls.length = 0;
  app.openLocalMkdirDialog();
  app.openLocalUploadDialog();
  assert.equal(app.localMkdirOpen, false);
  assert.equal(app.localUploadOpen, false);
  assert.equal(app.toastMessages.length, 2);
  app.toastMessages.forEach((msg) => {
    assert.equal(msg, '新建与上传仅支持居家 Wi-Fi，外出可先存网盘再缓存到本地');
  });
  assert.equal(fetchCalls.length, 0);

  // 2. 新建目录名称校验与提交
  app.transportMode = 'LOCAL';
  assert.ok(app.localFolderNameError(''));
  assert.ok(app.localFolderNameError('  '));
  assert.ok(app.localFolderNameError('..'));
  assert.ok(app.localFolderNameError('.hidden'));
  assert.ok(app.localFolderNameError('a/b'));
  assert.ok(app.localFolderNameError('a:b'));
  assert.equal(app.localFolderNameError(' 英语启蒙 '), '');

  fetchResponder = async () => ({
    ok: true,
    status: 200,
    json: async () => ({ ok: true, path: '英语启蒙/新目录', alreadyExists: false })
  });
  app.openLocalMkdirDialog();
  app.localMkdirName = '新目录';
  assert.equal(app.localMkdirOpen, true);
  await app.submitLocalMkdir();
  assert.equal(app.localMkdirOpen, false);
  assert.equal(fetchCalls.length, 1);
  assert.equal(fetchCalls[0].url, '/api/local/mkdir');
  assert.equal(fetchCalls[0].options.method, 'POST');
  assert.equal(fetchCalls[0].options.headers['X-Xunting-Pin'], '1234');
  assert.deepEqual(JSON.parse(fetchCalls[0].options.body), { parentDir: '英语启蒙', name: '新目录' });
  assert.equal(app.reloadCount, 1);
  assert.ok(app.toastMessages.some((m) => m.includes('已创建目录')));

  // 3. 文件夹选择：过滤非音频并保留 webkitRelativePath
  app.openLocalUploadDialog();
  assert.equal(app.localUploadOpen, true);
  assert.equal(app.localUploadDir, '英语启蒙');
  assert.equal(app.localUploadConflictPolicy, 'skip');
  app.toastMessages = [];
  const picked = [
    { name: 'song.mp3', size: 1000, webkitRelativePath: 'Album/Disc1/song.mp3' },
    { name: '.DS_Store', size: 10, webkitRelativePath: 'Album/.DS_Store' },
    { name: 'Thumbs.db', size: 10, webkitRelativePath: 'Album/Thumbs.db' },
    { name: 'cover.jpg', size: 10, webkitRelativePath: 'Album/cover.jpg' },
    { name: 'book.M4A', size: 2000, webkitRelativePath: 'Album\\Disc2\\book.M4A' }
  ];
  app.onLocalUploadFilesPicked({ target: { files: picked, value: 'C:\\fakepath\\x' } }, true);
  assert.equal(app.localUploadFilteredCount, 3);
  assert.equal(app.localUploadSelected.length, 2);
  assert.equal(app.localUploadSelected[0].relativePath, 'Album/Disc1/song.mp3');
  assert.equal(app.localUploadSelected[1].relativePath, 'Album/Disc2/book.M4A');
  assert.equal(app.localUploadTotalBytes, 3000);
  assert.ok(app.toastMessages.some((m) => m.includes('已过滤 3 个非音频文件')));

  // 4. 串行 XHR 队列：并发=1，成功/跳过/失败统计与 PIN/相对路径透传
  xhrLog.length = 0;
  app.reloadCount = 0;
  app.localUploadSelected = [
    { file: { name: 'a.mp3', size: 100 }, relativePath: '' },
    { file: { name: 'b.mp3', size: 200 }, relativePath: 'Album/b.mp3' },
    { file: { name: 'c.mp3', size: 300 }, relativePath: 'Album/c.mp3' }
  ];
  app.localUploadConflictPolicy = 'overwrite';
  xhrBehavior = (xhr, file) => {
    if (file.name === 'a.mp3') return { status: 200, body: { ok: true, status: 'uploaded' } };
    if (file.name === 'b.mp3') return { status: 200, body: { ok: true, status: 'skipped' } };
    return { status: 400, body: { ok: false, error: '不支持的文件类型' } };
  };
  const queuePromise = app.startLocalUploadQueue();
  await Promise.resolve();
  assert.equal(xhrLog.length, 1, '串行队列首个文件发送前不得并发创建第二个 XHR');
  assert.equal(app.localUploadRunning, true);
  await queuePromise;
  assert.equal(xhrLog.length, 3);
  assert.equal(app.localUploadRunning, false);
  assert.equal(app.localUploadFinished, true);
  assert.equal(app.localUploadProcessedCount, 3);
  assert.equal(app.localUploadSuccessCount, 1);
  assert.equal(app.localUploadSkippedCount, 1);
  assert.equal(app.localUploadFailedCount, 1);
  assert.equal(app.localUploadOverallPercent(), 100);
  assert.equal(app.localUploadStatusText(), '已处理 3 / 3，成功 1 · 跳过 1 · 失败 1');
  assert.equal(app.localUploadErrors.length, 1);
  assert.equal(app.reloadCount, 1);
  assert.equal(app.lastReloadParentId, 5);

  const firstParams = new URL(xhrLog[0].url, 'http://localhost').searchParams;
  assert.equal(firstParams.get('dir'), '英语启蒙');
  assert.equal(firstParams.get('filename'), 'a.mp3');
  assert.equal(firstParams.get('conflictPolicy'), 'overwrite');
  assert.equal(firstParams.get('fileSize'), '100');
  assert.equal(xhrLog[0].headers['X-Xunting-Pin'], '1234');
  assert.equal(xhrLog[0].headers['Content-Type'], 'application/octet-stream');
  const secondParams = new URL(xhrLog[1].url, 'http://localhost').searchParams;
  assert.equal(secondParams.get('dir'), '英语启蒙');
  assert.equal(secondParams.get('relativePath'), 'Album/b.mp3');
  assert.equal(secondParams.get('filename'), null);

  // 5. 取消上传：立即 abort 当前文件、清空剩余队列、保留已完成计数并刷新
  xhrLog.length = 0;
  app.reloadCount = 0;
  app.localUploadConflictPolicy = 'skip';
  app.localUploadSelected = [
    { file: { name: 'first.mp3', size: 100 }, relativePath: '' },
    { file: { name: 'second.mp3', size: 200 }, relativePath: '' },
    { file: { name: 'third.mp3', size: 300 }, relativePath: '' }
  ];
  xhrBehavior = (xhr, file) => {
    if (file.name === 'first.mp3') return { status: 200, body: { ok: true, status: 'uploaded' } };
    if (file.name === 'second.mp3') return { manual: true };
    return { status: 200, body: { ok: true, status: 'uploaded' } };
  };
  const cancelPromise = app.startLocalUploadQueue();
  while (xhrLog.length < 2) {
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
  assert.equal(app.localUploadRunning, true);
  assert.equal(app.localUploadProcessedCount, 1);
  app.cancelLocalUpload();
  assert.equal(xhrLog[1].aborted, true);
  await cancelPromise;
  assert.equal(xhrLog.length, 2, '取消后剩余队列不得继续发送');
  assert.equal(app.localUploadRunning, false);
  assert.equal(app.localUploadCancelled, true);
  assert.equal(app.localUploadFinished, true);
  assert.equal(app.localUploadProcessedCount, 1);
  assert.equal(app.localUploadSuccessCount, 1);
  assert.equal(app.localUploadFailedCount, 0);
  assert.equal(app.localUploadStatusText(), '已处理 1 / 3，成功 1 · 跳过 0 · 失败 0');
  assert.equal(app.reloadCount, 1);
  assert.ok(app.toastMessages.some((m) => m.includes('已取消上传')));

  // 6. 根目录上传默认归档到「手动推送」：单文件与整夹都不得直接落在根目录
  app.localBreadcrumbs = [];
  app.currentParentId = null;
  app.currentParentFolder = null;
  app.openLocalUploadDialog();
  assert.equal(app.localUploadDir, '手动推送');
  assert.equal(app.localUploadTargetLabel, '设备本地 / 手动推送（根目录上传默认归档）');
  app.onLocalUploadFilesPicked({ target: { files: [{ name: 'root.mp3', size: 100 }], value: '' } }, false);
  xhrLog.length = 0;
  xhrBehavior = () => ({ status: 200, body: { ok: true, status: 'uploaded' } });
  await app.startLocalUploadQueue();
  const rootFileParams = new URL(xhrLog[0].url, 'http://localhost').searchParams;
  assert.equal(rootFileParams.get('dir'), '手动推送');
  assert.equal(rootFileParams.get('filename'), 'root.mp3');
  assert.equal(rootFileParams.get('relativePath'), null);

  app.openLocalUploadDialog();
  app.onLocalUploadFilesPicked({
    target: { files: [{ name: 'folder-song.mp3', size: 200, webkitRelativePath: 'MyFolder/Sub/folder-song.mp3' }], value: '' }
  }, true);
  xhrLog.length = 0;
  await app.startLocalUploadQueue();
  const rootFolderParams = new URL(xhrLog[0].url, 'http://localhost').searchParams;
  assert.equal(rootFolderParams.get('dir'), '手动推送');
  assert.equal(rootFolderParams.get('relativePath'), 'MyFolder/Sub/folder-song.mp3');
  assert.equal(rootFolderParams.get('filename'), null);

  // 7. 已进入子目录 / 已在「手动推送」内：保持当前目录，不重复套一层
  app.localBreadcrumbs = [{ id: 9, name: '手动推送', relativePath: '手动推送' }];
  app.currentParentId = 9;
  app.currentParentFolder = { id: 9, name: '手动推送', relativePath: '手动推送' };
  app.openLocalUploadDialog();
  assert.equal(app.localUploadDir, '手动推送');
  assert.equal(app.localUploadTargetLabel, '设备本地 / 手动推送');
  app.onLocalUploadFilesPicked({ target: { files: [{ name: 'inner.mp3', size: 100 }], value: '' } }, false);
  xhrLog.length = 0;
  await app.startLocalUploadQueue();
  const innerParams = new URL(xhrLog[0].url, 'http://localhost').searchParams;
  assert.equal(innerParams.get('dir'), '手动推送');
  assert.equal(innerParams.get('filename'), 'inner.mp3');

  app.localBreadcrumbs = [{ id: 5, name: '英语启蒙', relativePath: '英语启蒙' }];
  app.currentParentId = 5;
  app.currentParentFolder = { id: 5, name: '英语启蒙', relativePath: '英语启蒙' };
  app.openLocalUploadDialog();
  assert.equal(app.localUploadDir, '英语启蒙');
  assert.equal(app.localUploadTargetLabel, '设备本地 / 英语启蒙');

  // 8. 根目录「+ 新建目录」仍直接创建在根目录（parentDir 为空）
  app.localBreadcrumbs = [];
  app.currentParentId = null;
  app.currentParentFolder = null;
  fetchCalls.length = 0;
  fetchResponder = async () => ({
    ok: true,
    status: 200,
    json: async () => ({ ok: true, path: '新分类', alreadyExists: false })
  });
  app.openLocalMkdirDialog();
  assert.equal(app.localMkdirTargetLabel, '设备本地 / 全部目录');
  app.localMkdirName = '新分类';
  await app.submitLocalMkdir();
  assert.equal(JSON.parse(fetchCalls[0].options.body).parentDir, '');
  assert.equal(JSON.parse(fetchCalls[0].options.body).name, '新分类');

  console.log('PASS web local mkdir/upload queue v218 regression');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
