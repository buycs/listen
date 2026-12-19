# 家庭熏听机（Xunting v1.0）

将闲置安卓手机（真我 Q2 / Android 11–12）改造为单 APK 本地优先、免 VPN 端到端加密远控、支持全熄屏后台运行与网盘一键挂载的儿童熏听与精听设备。

---

## 1. v1.0 核心架构与功能概览

- **四 Tab 双端一致架构**：
  - **Android 本地端**：播控首页 / 播放计划（三模式时间槽）/ 资源库（本地 + 网盘）/ 系统设置（分组折叠管理）。
  - **Web 遥控端（零构建离线 PWA）**：播控首页 / 播放计划 / 资源库 / 账本统计；全内置 `alpine.min.js`、`mqtt.min.js`、`jsQR.min.js`，无任何外部 CDN 依赖。
- **本地优先与单源双向同步**：
  - 核心播放与排程引擎（Media3 + FFmpeg + Room + `SlotScheduler`）100% 本地优先，公网/MQTT 异常绝不影响本地播放与定时触发。
  - `ScheduleSnapshotRepository` 单源聚合 5 张 Room 表 + DataStore 暂停/长假期控制状态 + 单链闹钟 + 全局音量，通过 `XuntingApplication.notifyRemoteChannels()` 自动向局域网 Ktor SSE 与公网 MQTT 双通道同步。
- **「居家 / 外出」双模式 + 端到端 AES-256-GCM 加密**：
  - **居家模式（`http:` 局域网）**：通过本机 Ktor CIO `8080` 直连（`POST /api/cmd` + SSE `/api/events`），零外网延迟。
  - **外出模式（`https:` 公网）**：支持 **模式 1（默认·免配置公共 MQTT 节点池）** 与 **模式 2（高级·自建私有 EMQX）**，内置 4 节点有序公共池（`broker-cn.emqx.io` → `broker.emqx.io` → `broker.hivemq.com` → `test.mosquitto.org`）。
  - **端到端加密**：所有业务 Topic（`cmd` / `resp` / `status` / `schedules`）强制使用 **AES-256-GCM**（12B 随机 IV + 16B Tag）密文信封；`online` 遗嘱 Topic 保持极简明文，精确区分「家里设备离线」与「配对密钥不匹配」。
  - **URL Hash `#cfg=` 免二次扫码配对**：App 生成 `{公网域名}/#cfg=<base64url>` 二维码，Web 打开后自动解析存入 `localStorage` 并立即 `history.replaceState` 擦除地址栏密钥；顶栏提供 `[ 外出模式 | 居家模式 ]` 无痛互切（居家切外出自动携带配对参数，外出切居家直跳局域网规避 Mixed Content）。
  - **鉴权失败熔断**：App 与 Web 双端捕获 MQTT 鉴权失败（CONNACK 4/5）立即停止自动重连并提示核对账密。
- **单 APK 内嵌 OpenList + 内置 WebView 一键挂载网盘**：
  - 内嵌 `libopenlist.so` 由 `OpenListProcessManager` 在后台守护监听 `127.0.0.1:5244`。
  - 在「系统设置 → 网盘与同步」可直接点击 **一键登录夸克网盘 / 一键登录百度网盘**，通过内置 WebView 获取凭证后静默调用本地 OpenList API 完成挂载并自动配置 WebDAV（`native_proxy`）；原有 `5244` 外部管理台与手动 WebDAV 表单保留在「高级网盘管理（兜底）」折叠区；不绑网盘时纯本地曲库完全可用。
- **基础防翻车加固**：
  - **自然排序 + 视频音轨白名单**：`MediaFilter` 支持 10 种音频后缀及 `mp4/mkv/mov/webm/m4v/avi/ts/flv` 8 种视频容器（保护视频仅播音轨能力不被扫描误杀），并自动过滤 `__MACOSX`、`.nfo/.txt/.jpg/.lrc`、`._*` 及 `<10KB` 碎片文件。
  - **落盘网盘缓存 LRU 上限清理**：默认 5GB 上限（可设 `2GB / 5GB / 10GB / 20GB / 不限`），下载前、与 `<2GB` 剩余空间熔断协同及播放结束空闲时自动触发；绝对保护「正在播放」与「正在下载」曲目，优先淘汰「非活跃播放计划滑窗内」的旧缓存；仅删本地落盘文件并回写未缓存状态，绝不删网盘源文件。

---

## 2. 构建前准备：内嵌 OpenList 二进制与签名密钥

> 出于安全与 GitHub 100MB 限制，`keystore/` 与 `libopenlist.so` 均已加入 `.gitignore`，不会入库。

1. **下载内嵌 OpenList 二进制**：
   - 从 `https://github.com/OpenListTeam/OpenList/releases` 下载 `openlist-android-arm64.tar.gz`，解压后将 `openlist` 重命名为 `libopenlist.so`，放入：
     ```text
     xunting/android-app/app/src/main/jniLibs/arm64-v8a/libopenlist.so
     ```
2. **可选固定签名（免卸载覆盖升级）**：
   - 在 `xunting/android-app/keystore/` 下放置自己的 `xunting-release.jks` 与 `keystore.properties`（包含 `storeFile / storePassword / keyAlias / keyPassword`）；未配置时仍可正常编译默认 debug 签名包。
3. **构建与单测**：
   ```bash
   cd xunting/android-app
   gradle :app:syncWebConsoleAssets :app:testDebugUnitTest :app:assembleDebug --no-daemon
   ```
   - `syncWebConsoleAssets` 会在每次构建时自动将 `xunting/web-console/` 同步至 `app/src/main/assets/web/`（自动排除 Cloudflare Pages 专用的 `_headers`）。

---

## 3. Cloudflare Pages 公网静态遥控页部署

1. 在 Cloudflare Pages 中连接本 GitHub 仓库（建议使用 **Private 私有仓库**）：
   - **Root directory**：`xunting/web-console`
   - **Build command**：留空（纯静态零构建）
   - **Build output directory**：`.`
2. 仓库已内置 `xunting/web-console/_headers`：业务 HTML/CSS/JS 使用 `Cache-Control: no-cache`，`js/vendor/*` 使用 1 年不可变缓存，避免升级后手机命中旧缓存。
3. 绑定自定义 HTTPS 域名后，在旧机 App「系统设置 → 远程控制」填入该公网网址，点击「展示配对码」，用手机扫码即可完成端到端加密绑定。
