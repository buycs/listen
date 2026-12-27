# 拾级伴听 & 拾级远控（开发、构建与部署说明）

将闲置安卓手机（Android 8.0+）改造为单 APK 本地优先、免 VPN 端到端加密远控、支持全熄屏后台运行与网盘一键挂载的儿童熏听与精听设备。

- **统一下载与安装页**：<https://docs.xtbox.top/listen/download>（主力 `arm64-v8a` / 老机 `armeabi-v7a`）
- **使用文档**：<https://docs.xtbox.top/listen/>
- **拾级远控（Web 端）**：<https://listen.xtbox.top>
- **支持项目**：<https://docs.xtbox.top/sponsor>
- **反馈邮箱**：`support@xtbox.top` ｜ **开源协议**：AGPL-3.0

---

## 1. 核心架构与功能概览

- **四 Tab 双端一致架构**：
  - **拾级伴听（Android 本地端）**：播控首页 / 播放计划（四模式时间槽：上学日 / 休息日 / 自定义 / 长假期）/ 资源库（本地 + 网盘）/ 系统设置（分组管理），并提供独立「熏听账本」二级页。
  - **拾级远控（Web 零构建离线 PWA）**：播控首页 / 播放计划 / 资源库 / 熏听账本；全内置 `alpine.min.js`、`mqtt.min.js`、`jsQR.js`，无外部 CDN 依赖。
- **本地优先与单源双向同步**：
  - 核心播放与排程引擎（Media3 + FFmpeg + Room + `SlotScheduler`）100% 本地优先，公网/MQTT 异常绝不影响本地播放与定时触发。
  - `ScheduleSnapshotRepository` 单源聚合 Room 表 + DataStore 暂停/长假期控制状态 + 单链闹钟 + 全局音量，通过 `XuntingApplication.notifyRemoteChannels()` 自动向局域网 Ktor SSE 与公网 MQTT 双通道同步。
- **「居家 / 外出」双模式 + 端到端 AES-256-GCM 加密**：
  - **居家模式（`http:` 局域网）**：通过本机 Ktor CIO `8080` 直连（`POST /api/cmd` + SSE `/api/events`），零外网延迟。
  - **外出模式（`https:` 公网）**：支持 **默认公共 MQTT 节点池**（`broker-cn.emqx.io` → `broker.emqx.io`）与 **高级自建私有 EMQX**。
  - **端到端加密**：所有业务 Topic（`cmd` / `resp` / `status` / `schedules`）强制使用 **AES-256-GCM**（12B 随机 IV + 16B Tag）密文信封；`online` 遗嘱 Topic 保持极简明文，精确区分「播放端离线」与「配对密钥不匹配」。
  - **URL Hash `#cfg=` 免二次扫码配对**：App 生成 `{公网域名}/#cfg=<base64url>` 二维码，Web 打开后自动解析存入 `localStorage` 并立即 `history.replaceState` 擦除地址栏密钥；支持外出 / 居家模式无痛互切。
  - **鉴权失败熔断**：App 与 Web 双端捕获 MQTT 鉴权失败（CONNACK 4/5）立即停止自动重连并提示核对账密。
- **单 APK 内嵌 OpenList + 内置 WebView 一键挂载网盘**：
  - 内嵌 `libopenlist.so` 由 `OpenListProcessManager` 在后台守护监听 `127.0.0.1:5244`。
  - 在「系统设置 → 网盘与同步」可直接一键登录夸克网盘 / 百度网盘，通过内置 WebView 获取凭证后静默调用本地 OpenList API 完成挂载并自动配置 WebDAV（`native_proxy`）；不绑网盘时纯本地曲库完全可用。
- **隐私与更新机制**：
  - 零账号、无追踪；自动备份（`/sdcard/Xunting/_backup/`）与手动导出统一脱敏（剔除网盘源账密与居家网络指纹），并兼容老版本未脱敏 v2/v3 备份恢复。
  - 每日最多静默检查一次 `version.json?v=<versionName>`（仅传纯版本号，不含任何设备标识），仅在「系统设置 → 关于」行展示轻量红点与 `有新版 vX.Y.Z`，不自动弹窗、底部导航栏不加红点。
- **基础防翻车加固**：
  - **自然排序 + 视频音轨白名单**：`MediaFilter` 支持 10 种音频后缀及 `mp4/mkv/mov/webm/m4v/avi/ts/flv` 8 种视频容器，并自动过滤 `__MACOSX`、`.nfo/.txt/.jpg/.lrc`、`._*` 及 `<10KB` 碎片文件。
  - **落盘网盘缓存 LRU 上限清理**：默认 5GB 上限（可设 `2GB / 5GB / 10GB / 20GB / 不限`），自动保护「正在播放」与「正在下载」曲目，仅删本地缓存不删网盘源文件。

---

## 2. 构建前准备：内嵌 OpenList 二进制与签名密钥

> 出于安全与 GitHub 100MB 限制，`keystore/` 与 `libopenlist.so` 均已加入 `.gitignore`，不会入库。

1. **下载内嵌 OpenList 二进制**：
   - 从 `https://github.com/OpenListTeam/OpenList/releases` 按目标架构下载对应 Android 构建（主力 64 位 `arm64-v8a` / 老机 32 位 `armeabi-v7a`），解压后将 `openlist` 重命名为 `libopenlist.so`，放入：
     ```text
     xunting/android-app/app/src/main/jniLibs/arm64-v8a/libopenlist.so
     xunting/android-app/app/src/main/jniLibs/armeabi-v7a/libopenlist.so
     ```
2. **可选固定签名（免卸载覆盖升级）**：
   - 在 `xunting/android-app/keystore/` 下放置自己的 `xunting-release.jks` 与 `keystore.properties`（包含 `storeFile / storePassword / keyAlias / keyPassword`）；未配置时仍可正常编译默认 debug 签名包。
3. **构建与单测**：
   ```bash
   cd xunting/android-app
   gradle :app:syncWebConsoleAssets :app:testDebugUnitTest :app:assembleDebug --no-daemon
   ```
   - `syncWebConsoleAssets` 会在每次构建时自动将 `xunting/web-console/` 同步至 `app/src/main/assets/web/`（自动排除静态托管专用的 `_headers`）。
   - Release 构建开启 `arm64-v8a` 与 `armeabi-v7a` 双架构分包（共享同一 `versionCode`，便于 `version.json` 一致检更）。

---

## 3. Cloudflare Workers Static Assets 部署

仓库根目录已提供 [`wrangler.jsonc`](../wrangler.jsonc) 与 [`worker/index.js`](../worker/index.js)，采用 **Cloudflare Workers Static Assets** 模式托管「拾级远控」：

1. 在 Cloudflare 控制台创建 Worker（或使用 `wrangler deploy`）：
   - **入口脚本**：`worker/index.js`
   - **静态资源目录**：`xunting/web-console`（`binding: "ASSETS"`）
   - **`run_worker_first`**：`["/dl/*", "/version.json", "/api/*"]`（其余静态资源直出，降低 Worker 调用消耗）
   - **KV 绑定**：`XUNTING_STATS`（用于零隐私版本分布与下载跳转计数，未绑定时自动静默降级）
2. 仓库已内置 `xunting/web-console/_headers`：业务 HTML/CSS/JS 使用 `Cache-Control: no-cache`，`js/vendor/*` 使用 1 年不可变缓存，避免升级后手机命中旧缓存。
3. 绑定自定义 HTTPS 域名（默认 `https://listen.xtbox.top`）后，在旧机 App「系统设置 → 远程控制」填入该公网网址，点击「展示配对码」，用手机扫码即可完成端到端加密绑定。
