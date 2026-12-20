/**
 * Web 资源库对称 UI 静态回归检查（Node 原生，无 ESLint/JSDOM 依赖）
 * 校验：移除了扫描按钮/网盘配置入口/顶部冗余条；存在统一面包屑、3 键、受控递归预检确认、缓存任务面板、大文件提醒、删除路径接口、子目录返回上一级与 v217 缓存版本。
 */
const assert = require('assert/strict');
const fs = require('fs');
const path = require('path');

const root = path.resolve(__dirname, '..');
const html = fs.readFileSync(path.join(root, 'index.html'), 'utf8');
const js = fs.readFileSync(path.join(root, 'js/app.js'), 'utf8');
const sw = fs.readFileSync(path.join(root, 'sw.js'), 'utf8');
const css = fs.readFileSync(path.join(root, 'css/style.css'), 'utf8');

// 1. 移除冗余入口与文件夹占位副标题
assert.ok(!html.includes('扫描本地'), '本地页不得保留扫描按钮');
assert.ok(!html.includes('网盘配置'), '网盘页不得保留网盘配置入口');
assert.ok(!html.includes('cloudConfigOpen') && !js.includes('cloudConfigOpen'), '网盘配置状态应移除');
assert.ok(!html.includes('cloudForm') && !js.includes('saveCloudSourceConfig'), '网盘配置表单/保存逻辑应移除');
assert.ok(!html.includes('加入排课计划'), '顶部加入排课计划文字按钮行应移除');
assert.ok(!html.includes('缓存本目录'), '顶部缓存本目录文字按钮行应移除');
assert.ok(!html.includes('download-strip'), '顶部旧下载进度条应移除');
assert.ok(!html.includes('\u70b9\u51fb\u8fdb\u5165\u76ee\u5f55'), '不得保留「点击进入目录」占位副标题');
assert.ok(!html.includes('\u5206\u7c7b\u76ee\u5f55'), '不得保留「分类目录」占位副标题');

// 2. 统一面包屑与空态
assert.ok(html.includes('全部目录'), '本地根节点面包屑缺失');
assert.ok(html.includes('全部网盘'), '网盘根节点面包屑缺失');
assert.ok(html.includes('暂未挂载网盘，请在熏听机 App 端完成登录配置'), '网盘未挂载空态文案缺失');
assert.ok(html.includes('刷新状态'), '网盘空态刷新按钮缺失');
assert.ok(html.includes('localBreadcrumbs') && js.includes('localBreadcrumbs'), '本地层级面包屑缺失');
assert.ok(js.includes('cloudBreadcrumbs()'), '网盘层级面包屑缺失');

// 3. 对称 3 键与 source 透传
assert.ok(html.includes('x-show="f.isAlbum === 1"'), '本地文件夹应仅在专辑时展示副标题');
assert.ok(html.includes('playLocalFolder(f)') && html.includes('addLocalFolderToPlan(f)') && html.includes('previewDeleteLocalPath(f.relativePath'), '本地目录 3 键未完整接通');
assert.ok(html.includes('playLocalTrack(t)') && html.includes('addLocalTrackToPlan(t)') && html.includes('previewDeleteLocalPath(t.localPath'), '本地文件 3 键未完整接通');
assert.ok(html.includes('handleCloudPlay(entry)') && html.includes('addCloudEntryToPlan(entry)') && html.includes('cacheCloudEntry(entry)'), '网盘 3 键未完整接通');

const cloudRowStart = html.indexOf('<template x-for="entry in cloudEntries"');
const cloudRowEnd = html.indexOf('<!-- ==================== TAB 4:', cloudRowStart);
assert.ok(cloudRowStart > 0 && cloudRowEnd > cloudRowStart, '未找到网盘资源行模板');
const cloudRow = html.slice(cloudRowStart, cloudRowEnd);
assert.equal((cloudRow.match(/class="lib-act-btn"/g) || []).length, 3, '网盘文件夹/文件行必须完整渲染 3 个操作键');
assert.ok(cloudRow.includes('handleCloudPlay(entry)') && cloudRow.includes('addCloudEntryToPlan(entry)') && cloudRow.includes('cacheCloudEntry(entry)'), '网盘行 3 键必须分别绑定播放/加排课/缓存');
assert.ok(cloudRow.includes('lib-act-cached') && cloudRow.includes('lib-spinner') && cloudRow.includes('M12 4v11M8 11l4 4 4-4M5 19h14'), '第 3 键缺少已缓存/下载中/待缓存三态');
assert.ok(cloudRow.includes('cloudEntryScanning(entry)') && cloudRow.includes('cancelCloudCacheScan()'), '目录缓存按钮缺少扫描态与取消扫描入口');
assert.ok(cloudRow.includes('lib-root-chevron') && cloudRow.includes('\u203a'), '网盘根节点缺少右侧 › 进入指示');
assert.ok(css.includes('.lib-root-chevron'), '网盘根节点进入箭头样式缺失');
assert.ok(!cloudRow.includes('<template x-if'), '网盘行内不得嵌套 x-if 导致第 3 个操作键漏渲染');
assert.ok(cloudRow.includes('x-show="!entry.isDirectory"'), '网盘文件夹行不应渲染冗余副标题');

assert.ok(js.includes("PLAY_FOLDER', { folderId: f.id, source: 'LOCAL'"), '本地播放未显式传 source=LOCAL');
assert.ok(js.includes("PLAY_TRACK', { trackId: t.id, source: 'LOCAL'"), '本地单曲未显式传 source=LOCAL');
assert.ok(js.includes("PLAY_CLOUD_DIR") && js.includes("source: 'NETDISK'"), '网盘播放/排课未显式传 NETDISK');
assert.ok(js.includes("PREVIEW_DELETE_LOCAL_PATH") && js.includes("DELETE_LOCAL_PATH"), '本地删除未对接路径级安全删除协议');
assert.ok(js.includes("affectedScheduleStepCount") && html.includes("localDeleteAffectedCount"), '删除弹窗未展示受影响排课步骤数量');

// 4. 顶部缓存任务入口不得与行内下载箭头撞脸
const taskPillStart = html.indexOf('class="lib-task-pill"');
assert.ok(taskPillStart > 0, '顶部缓存任务入口缺失');
const taskPill = html.slice(html.lastIndexOf('<button', taskPillStart), html.indexOf('</button>', taskPillStart) + '</button>'.length);
assert.ok(taskPill.includes('\u4efb\u52a1'), '顶部任务入口应展示「任务」胶囊');
assert.ok(taskPill.includes('downloadBadgeCount()') && taskPill.includes('downloadBadgeHasFailure()'), '顶部任务入口缺少角标与失败标红绑定');
assert.ok(taskPill.includes('openCacheTaskPanel()'), '顶部任务入口未打开任务面板');
assert.ok(taskPill.includes('M4 6h16M4 12h16M4 18h10'), '顶部任务入口应使用队列图标');
assert.ok(!taskPill.includes('M12 4v11M8 11l4 4 4-4M5 19h14'), '顶部任务入口不得复用裸下载箭头');

// 5. 缓存任务面板、受控递归确认与大文件提醒
const taskPanelStart = html.indexOf('<!-- 缓存任务管理面板 -->');
const taskPanelEnd = html.indexOf('<!-- 网盘大文件直连播放确认 -->', taskPanelStart);
assert.ok(taskPanelStart > 0 && taskPanelEnd > taskPanelStart, '任务面板模板缺失');
const taskPanel = html.slice(taskPanelStart, taskPanelEnd);
assert.ok(html.includes('缓存任务管理') && html.includes('CANCEL_DOWNLOAD_TASK') === false, '任务面板缺失');
assert.ok(js.includes('LIST_DOWNLOAD_TASKS') && js.includes('CANCEL_DOWNLOAD_TASK') && js.includes('RETRY_DOWNLOAD_TASK') && js.includes('DELETE_DOWNLOAD_TASK') && js.includes('CLEAR_FINISHED_DOWNLOADS'), '缓存任务管理协议未接通');
assert.ok(taskPanel.includes('全部终止') && taskPanel.includes('x-show="downloadActiveCount() > 0"'), '「全部终止」仅应在存在进行中/排队任务时展示');
assert.ok(taskPanel.includes('清空记录') && !taskPanel.includes('清空已结束') && taskPanel.includes('x-show="downloadFinishedCount() > 0"'), '「清空记录」应独立按需展示，禁止旧文案');
assert.ok(taskPanel.includes('仅清空历史记录，不会删除已缓存的本地文件'), '任务面板缺少清空记录范围提示');
assert.ok(taskPanel.includes('终止全部进行中与排队中的缓存任务并清理未完成临时文件？'), '全部终止轻确认文案缺失');
assert.ok(taskPanel.includes('当前暂无缓存任务') && !taskPanel.includes('>暂无缓存任务<'), '任务面板空态文案应统一为「当前暂无缓存任务」');
assert.ok(taskPanel.includes('>取消</button>') && !taskPanel.includes('取消/强行终止'), '活动任务行只应保留「取消」');
assert.ok(taskPanel.includes('>移除</button>') && taskPanel.includes('>重试</button>'), '终态任务行应只保留「重试 / 移除」语义');
assert.ok(js.includes('CANCEL_ALL_DOWNLOAD_TASKS') && js.includes('cancelAllDownloads') && js.includes('downloadFinishedCount'), '缓存任务面板缺少全部终止/清空记录辅助逻辑');
assert.ok(js.includes('confirmLocalDelete') && js.includes('await this.refreshDownloads()'), '本地删除后应刷新任务列表避免前端过期条目');
assert.ok(js.includes('PREVIEW_CACHE_CLOUD_DIR') && js.includes('CACHE_CLOUD_DIR') && js.includes('needsConfirm'), '目录缓存未先预检再按需确认');
assert.ok(html.includes('cacheConfirm.open') && html.includes('缓存网盘目录？') && html.includes('开始缓存') && html.includes('扫描子目录'), '目录缓存确认弹窗缺失');
assert.ok(html.includes('已达单次递归上限（最多 3 层 / 200 个文件）') && html.includes('空间不足警告'), '确认弹窗缺少递归上限/空间不足提示');
assert.ok(js.includes('cloudEntryScanning') && js.includes('cancelCloudCacheScan') && js.includes('confirmCacheCloudDir'), '目录缓存扫描态/确认逻辑缺失');
assert.ok(js.includes('downloadBadgeCount') && js.includes('downloadBadgeHasFailure'), '任务角标未实现');
assert.ok(js.includes('syncDownloadPolling') && js.includes('setInterval') && js.includes('clearInterval'), '条件轮询未实现');
assert.ok(html.includes('大文件直连播放提醒') && js.includes('isLargeOrVideoCloud') && html.includes('仍要直连试播'), '大文件直连提醒缺失');
assert.ok(html.includes('改为缓存'), '大文件提醒缺少改为缓存操作');
assert.ok(css.includes('.lib-act-btn') && css.includes('width: 32px'), '紧凑图标样式缺失');
assert.ok(css.includes('.lib-task-pill') && css.includes('.lib-task-badge'), '顶部任务胶囊样式缺失');

assert.ok(html.includes('>设备本地</button>') && !html.includes('>本地资源</button>'), 'Web 资源库本地标签应统一为「设备本地」');
assert.ok(html.includes('lib-up-row') && html.includes('← 返回上一级') && html.includes('goLocalUp()') && html.includes('goCloudUp()'), '设备本地/网盘子目录缺少整行返回上一级入口');
assert.ok(html.includes('openCloudFolder(entry.remotePath)') && !html.includes('loadCloudDir(entry.remotePath)'), '网盘进入子目录应统一走可记录历史栈的入口');
assert.ok(html.includes('localParentLabel()') && html.includes('cloudParentLabel()'), '返回上一级缺少上级目录名称提示');
assert.ok(js.includes('_recordLibraryHistoryEntry') && js.includes("addEventListener('popstate'") && js.includes('_handleLibraryPopState'), 'Web 资源库缺少 popstate 返回上一级历史栈处理');
assert.ok(css.includes('.lib-up-row') && css.includes('.lib-up-main') && css.includes('.lib-up-target'), '返回上一级整行热区样式缺失');

// 6. 版本号
assert.ok(html.includes('?v=218') && sw.includes('xunting-shell-v218') && js.includes("webShellVersion: 'v218'"), 'Web 壳版本未升级至 v218');

// 7. 设备本地新建目录 / 上传入口（v218）
assert.ok(html.includes('+ 新建目录') && html.includes('↑ 上传'), '设备本地顶栏缺少新建目录/上传按钮');
assert.ok(html.includes('openLocalMkdirDialog()') && html.includes('openLocalUploadDialog()'), '新建目录/上传按钮未绑定入口');
assert.ok(html.includes('lib-write-btn') && css.includes('.lib-write-btn'), '设备本地写入按钮样式缺失');
assert.ok(html.includes('localMkdirOpen') && html.includes('localUploadOpen'), '新建目录/上传弹窗缺失');
assert.ok(html.includes('webkitdirectory') && html.includes('localUploadFolderInput'), '上传弹窗缺少文件夹选择输入');
assert.ok(html.includes('同名跳过') && html.includes('同名覆盖'), '上传弹窗缺少同名处理选项');
assert.ok(html.includes('取消上传') && html.includes('upload-progress-track'), '上传队列取消与进度 UI 缺失');
assert.ok(js.includes('/api/local/mkdir') && js.includes('/api/local/upload'), 'Web 未对接局域网新建目录/流式上传接口');
assert.ok(js.includes('XMLHttpRequest') && js.includes('xhr.abort()') && js.includes('onprogress'), 'Web 上传队列未使用串行 XHR + 进度/取消');
assert.ok(js.includes("transportMode === 'LOCAL'") && js.includes('新建目录与上传本地音频仅支持居家 Wi-Fi'), '居家/外出模式边界提示缺失');

console.log('PASS web library symmetric UI regression');
