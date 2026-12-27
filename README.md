# 拾级伴听 & 拾级远控

把闲置 Android 手机改造成一台**本地优先**的儿童熏听 / 精听设备：排课定时自动播放、全熄屏后台运行；家长通过手机浏览器即可使用「**拾级远控**」远程操控，居家局域网直连、外出端到端加密远控。

**开源协议：AGPL-3.0** ｜ **零账号 · 零追踪 · 本地优先**

| 入口 | 地址 |
| --- | --- |
| 统一下载与安装页 | <https://docs.xtbox.top/listen/download> |
| 使用文档 | <https://docs.xtbox.top/listen/> |
| 拾级远控（Web 端） | <https://listen.xtbox.top> |
| 支持项目 | <https://docs.xtbox.top/sponsor> |
| 问题反馈 / 邮箱 | [GitHub Issues](https://github.com/buycs/listen/issues) · `support@xtbox.top` |

> **选包提示（双架构）**：主力 64 位设备请选择 **`arm64-v8a`** 安装包，老旧 32 位设备请选择 **`armeabi-v7a`** 安装包（两包保持相同 `versionCode`，支持同架构内覆盖升级）。

---

## 核心特性

- **本地优先，离线可用**：曲库、排课、播放进度与熏听账本全部保存在旧手机本地（Room + DataStore + Media3），断网不影响定时播放与闹钟触发。
- **四模式排课**：上学日 / 休息日 / 自定义 / 长假期；时间槽 + 多步骤计划（顺序、随机、滑动窗口、艾宾浩斯等），支持暂停排课、长假期接管、临时暂停。
- **双端一致体验**：
  - **拾级伴听（Android App）**：播控首页 / 播放计划 / 资源库 / 系统设置（分组管理），另提供独立「熏听账本」页。
  - **拾级远控（Web 控制台）**：零构建离线 PWA，内嵌在 App 的 `assets/web` 中（局域网直连），同时托管于 Cloudflare Workers Static Assets（公网 HTTPS）。底部 4 个标签页与 App 对齐。
- **居家 / 外出双模式**：
  - 居家：同一 Wi-Fi 下直连旧手机 `http://<手机IP>:8080`（Ktor + SSE 实时同步）。
  - 外出：公网 HTTPS 控制页 + MQTT 通道，业务消息使用 **AES-256-GCM** 端到端加密，公共节点只转发密文。
  - 支持外出 / 居家双向切换；居家切外出自动携带配对参数，免二次扫码。
- **权限与保活体检**：首次全新安装弹出轻量权限向导（可跳过），系统设置内随时复查存储 / 通知 / 电池优化 / 精确闹钟状态，一键跳转授权。
- **自动备份与恢复**：进度、排课、账本自动备份到外置共享目录 `/sdcard/Xunting/_backup/`；**自动备份与手动导出统一脱敏**，不含网盘账密、居家网络指纹、密码或密钥，并兼容老版本未脱敏 v2/v3 备份恢复。
- **多孩角色**：0/1 个角色为单孩模式；2 个及以上角色启用分角色计划、账本筛选与今日进度。
- **可选网盘挂载**：内置 OpenList（`libopenlist.so`，构建时需自行放置）配合 WebView 一键登录主流网盘；不绑网盘时纯本地曲库完全可用。
- **轻量更新提示**：每日最多在后台静默检查一次更新清单 `version.json`（仅传递版本号），有新版时仅在「系统设置 → 关于」行展示轻量红点与提示，不自动弹窗打扰；底部导航栏不加红点。

---

## 快速上手（旧手机部署 + 配对）

1. **准备旧手机**：Android 8.0 及以上。把音频文件放到 `/sdcard/Xunting/` 下（可在「系统设置 → 播放设置」调整根目录），或改用网盘挂载。
2. **下载安装**：前往 [统一下载与安装页](https://docs.xtbox.top/listen/download) 或 [GitHub Releases](https://github.com/buycs/listen/releases)，按设备架构下载对应 APK（**主力 64 位选 `arm64-v8a`，老旧 32 位选 `armeabi-v7a`**）安装。首次启动若缺少关键权限会自动弹出「权限与保活体检」向导——可一键「跳过，稍后在设置里处理」。
3. **开启权限与保活**（系统设置 → 权限与保活体检）：
   - 本地音频存储（Android 11+ 为所有文件访问权限；Android 10 及以下为存储权限）；
   - 通知权限（Android 13+）——保证前台播控常驻通知不被拦截；
   - 电池优化白名单——防夜间休眠杀后台；不同品牌还需在系统设置里开启「自启动 / 后台锁定」；
   - 精确闹钟（Android 12+）——保证定时计划准点触发。
4. **外出配对**：App「系统设置 → 远程控制 → 展示配对码」，用家人手机扫码（相机或浏览器均可）打开「拾级远控」，自动完成配对并建立加密连接。默认公网地址为 `https://listen.xtbox.top`，也可填写自己的部署地址或自建域名。
5. **居家直连**：旧手机与手机浏览器处于同一 Wi-Fi 时，直接打开 App 首页显示的局域网地址（`http://<旧手机IP>:8080`），或在 Web 连接弹层切换为「居家模式」；切回「外出模式」自动带上配对参数，无需重新扫码。
6. **暂停 / 恢复排课**：在「播放计划」页顶部切换「暂停排课」或「长假期」。

> 更多图文步骤见 [使用文档](https://docs.xtbox.top/listen/)；源码构建、固定签名与 OpenList 二进制放置方式见下方「构建与测试」。

---

## 隐私与数据安全承诺

- **本地优先，数据留在本机**：曲库索引、排课、账本、角色配置均保存在旧手机本地数据库与偏好设置中，不依赖云端存储。
- **无账号，无追踪**：无需注册登录，不采集设备 ID、IP、Cookie、完整 User-Agent 或曲目内容等任何个人身份信息。
- **每日最多静默查一次更新清单**：App 仅在距上次成功检查满 24 小时后静默请求 `version.json?v=<versionName>`（仅含纯版本号，不含任何设备标识），失败静默冷却，绝不打扰日常播放。
- **端到端加密**：公网模式下所有业务消息（指令 / 响应 / 状态 / 排课）均以 AES-256-GCM 密文信封传输，公共 MQTT 节点只能看到密文；仅设备在线状态使用极简明文主题。
- **配对链接含密钥**：`#cfg=` 配对链接等同于访问钥匙，Web 端解析后立即从地址栏擦除，请勿截图或转发给他人。
- **备份统一脱敏**：自动备份与手动导出均剔除网盘源用户名/密码、居家 Wi-Fi 指纹（SSID/BSSID/网关/子网）、PIN、MQTT 凭据与 AES 密钥。
- **家庭内部使用**：局域网直连服务请在家庭网络内使用；公共远程节点仅供个人家用轻量远控，不保证 100% 永久可用（无 SLA）。

---

## 架构要点与防翻车设计

- **单源双向同步**：`ScheduleSnapshotRepository` 单源聚合 Room 排课表、DataStore 暂停 / 长假期控制状态、单链闹钟与全局音量，通过 `XuntingApplication.notifyRemoteChannels()` 向局域网 Ktor CIO `8080`（`POST /api/cmd` + SSE `/api/events`）与公网 MQTT 双通道同步。
- **双模远控与加密**：
  - 默认公共 MQTT 节点池：`broker-cn.emqx.io` → `broker.emqx.io`；同时支持自建私有 EMQX。
  - 所有业务 Topic（`cmd` / `resp` / `status` / `schedules`）强制使用 **AES-256-GCM**（12B 随机 IV + 16B Tag）密文信封；`online` 遗嘱 Topic 保持极简明文，精确区分「播放端离线」与「配对密钥不匹配」。
  - `URL Hash #cfg=<base64url>` 配对码自动存入 `localStorage` 并立即 `history.replaceState` 擦除地址栏密钥；双端捕获 MQTT 鉴权失败（CONNACK 4/5）即熔断重连并提示核对账密。
- **零外部 CDN**：Web 端内置 `alpine.min.js`、`mqtt.min.js`、`jsQR.js`，无外部 CDN 依赖；`syncWebConsoleAssets` 自动将 `xunting/web-console/` 同步至 `app/src/main/assets/web/`（排除静态托管专用的 `_headers`）。
- **媒体过滤与缓存治理**：
  - `MediaFilter` 支持 10 种音频后缀及 `mp4/mkv/mov/webm/m4v/avi/ts/flv` 8 种视频容器（仅播音轨），自动过滤 `__MACOSX`、`.nfo/.txt/.jpg/.lrc`、`._*` 及 `<10KB` 碎片文件。
  - 网盘缓存 LRU 上限默认 `5GB`（可选 `2GB / 5GB / 10GB / 20GB / 不限`），自动保护正在播放与正在下载曲目，仅删本地缓存不删网盘源文件。
- **内嵌 OpenList**：`OpenListProcessManager` 守护本机 `127.0.0.1:5244`，通过 WebView 登录凭证调用本地 API 挂载并自动配置 WebDAV（`native_proxy`）；不绑网盘时纯本地曲库完全可用。

---

## 自建远程节点与公网静态部署指引

公共免费节点适合轻量家用；如需长期高可用，可切换为自建 MQTT 节点并自行托管 Web 端：

1. 部署支持 WebSocket + TLS 的 MQTT Broker（例如 EMQX），开放 TLS 端口（如 `8883`）与 WSS 端口（如 `8084`，路径 `/mqtt`），并准备可信证书。
2. 在 App「系统设置 → 远程控制 → 远程高级设置」选择「私有 EMQX」，填写 WSS 地址（如 `wss://mqtt.example.com:8084/mqtt`）、TLS 地址（如 `ssl://mqtt.example.com:8883`）、用户名、密码与 PIN，保存。
3. Web 配对弹窗选择「私有 EMQX」，或直接用新生成的配对码扫码（自动带入私有节点参数）。
4. 公网「拾级远控」采用 **Cloudflare Workers Static Assets** 部署（配置见根目录 [`wrangler.jsonc`](wrangler.jsonc) 与 [`worker/index.js`](worker/index.js)）：
   - 入口脚本：`worker/index.js`；静态资源目录：`xunting/web-console`（`binding: "ASSETS"`）；
   - `run_worker_first`：`["/dl/*", "/version.json", "/api/*"]`，其余静态资源直出以节省额度；
   - KV 绑定：`XUNTING_STATS`（零隐私版本分布与下载跳转计数，未绑定时自动静默降级）；
   - 内置 `xunting/web-console/_headers`：业务 HTML/CSS/JS 使用 `Cache-Control: no-cache`，`js/vendor/*` 使用 1 年不可变缓存，避免升级后命中旧缓存。

---

## 目录结构

```text
.
├── LICENSE                   开源协议（AGPL-3.0）
├── THIRD_PARTY_NOTICES.md    第三方组件与许可证声明
├── wrangler.jsonc            Cloudflare Workers Static Assets 配置
├── worker/                   Worker 入口（下载跳转与零隐私统计）及测试
├── .github/FUNDING.yml       GitHub Sponsor 链接配置
├── README.md                 本文件（仓库唯一说明文档）
└── xunting/
    ├── android-app/          拾级伴听 Android 应用（Kotlin / Compose / Room / Media3）
    └── web-console/          拾级远控 Web 控制台（零构建 PWA，同步至 App assets/web）
```

## 构建与测试

> 环境要求：JDK 17 与 Android SDK。出于安全与 GitHub 100MB 限制，`keystore/` 与 `libopenlist.so` 均已加入 `.gitignore`，不会入库。

1. **放置内嵌 OpenList 二进制**：从 `https://github.com/OpenListTeam/OpenList/releases` 按架构下载对应 Android 构建，解压后将 `openlist` 重命名为 `libopenlist.so`，分别放入：
   ```text
   xunting/android-app/app/src/main/jniLibs/arm64-v8a/libopenlist.so
   xunting/android-app/app/src/main/jniLibs/armeabi-v7a/libopenlist.so
   ```
2. **可选固定签名（免卸载覆盖升级）**：在 `xunting/android-app/keystore/` 下放置 `xunting-release.jks` 与 `keystore.properties`（含 `storeFile / storePassword / keyAlias / keyPassword`，参考 `keystore.properties.example`）；也可通过环境变量 `XUNTING_STORE_FILE`、`XUNTING_STORE_PASSWORD`、`XUNTING_KEY_ALIAS`、`XUNTING_KEY_PASSWORD` 注入。未配置时自动回退 debug 签名。
3. **同步、单测与构建**：
   ```bash
   cd xunting/android-app
   gradle :app:syncWebConsoleAssets :app:testDebugUnitTest :app:assembleRelease --no-daemon
   ```
   Release 构建开启 `arm64-v8a` 与 `armeabi-v7a` 双架构分包（共享同一 `versionCode`，确保 `version.json` 检查更新双架构一致），不生成超大 universal 包。

## 开源协议与第三方声明

本项目以 **GNU Affero General Public License v3.0（AGPL-3.0）** 发布，完整协议全文见 [`LICENSE`](LICENSE)。
本项目与 GPL-3.0（Jellyfin Media3 FFmpeg Decoder）、AGPL-3.0（OpenList）、Apache-2.0（AndroidX / Compose / Room / Media3 等）、MIT（Alpine.js / MQTT.js）等第三方组件许可证完全兼容；
第三方组件清单、上游源码仓库与对应版本 tag 获取方式详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 支持与反馈

- 使用文档：<https://docs.xtbox.top/listen/>
- 统一下载页：<https://docs.xtbox.top/listen/download>
- 支持项目：<https://docs.xtbox.top/sponsor>
- 邮箱反馈：`support@xtbox.top`
- 技术问题与建议：<https://github.com/buycs/listen/issues>
