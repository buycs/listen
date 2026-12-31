# 拾级伴听 & 拾级远控

> **循声而行，拾级而上**

把闲置 Android 手机改造成一台**本地优先**的儿童熏听 / 精听设备：排课定时自动播放、全熄屏后台运行；家长可通过同一 Wi-Fi 局域网直连或端到端加密公网远控进行远程操控。

**开源协议：AGPL-3.0** ｜ **零账号 · 零追踪 · 本地优先**

| 入口 | 地址 |
| --- | --- |
| 使用文档与下载安装 | <https://docs.xtbox.top/listen> |
| GitHub 安装包发布页 | <https://github.com/buycs/listen/releases> |
| 官方公网遥控托管入口 | <https://listen.xtbox.top>（同源开源前端部署，方便免自建，非强制依赖） |
| 赞赏支持 | <https://docs.xtbox.top/sponsor> |
| 问题反馈 / 邮箱 | [GitHub Issues](https://github.com/buycs/listen/issues) · `support@xtbox.top` · 公众号「拾级伴学」 |

> **选包提示（双架构）**：主力 64 位设备请选择 **`arm64-v8a`** 安装包，老旧 32 位设备请选择 **`armeabi-v7a`** 安装包（双架构保持相同版本编号，支持同架构内直接覆盖升级）。

---

## 核心特性

- **本地优先，断网可用**：曲库、排课、播放进度与熏听账本全部保存在旧手机本地，断网不影响定时播放与闹钟准点触发。
- **四模式排课**：支持上学日 / 休息日 / 自定义 / 长假期；按时段编排多步骤播放计划（顺序、随机、滑动窗口、艾宾浩斯等），随时一键暂停排课、切换长假期或临时暂停。
- **多孩角色**：0/1 个角色为单孩模式；2 个及以上角色自动启用分角色计划、账本筛选与今日进度。
- **双端协同与远程控制**：
  - **拾级伴听（旧手机端）**：提供播控首页、播放计划、资源库、系统设置与独立「熏听账本」页。
  - **远程控制（家长手机浏览器）**：
    - **居家直连**：同一 Wi-Fi 下直接打开旧手机局域网地址即可操控（使用随本仓库开源内嵌的 `app/src/main/assets/web/` 通用控制台，当前 `v244`）；
    - **外出远控**：支持端到端加密公网远控，可搭配基于本仓同源开源前端部署的官方免费托管入口 <https://listen.xtbox.top>（方便家长免自建直接使用，非强制依赖；本应用可纯本地或居家局域网独立使用），也可搭配自建私有 MQTT 节点或自行托管前端；居家切外出自动携带配对信息，免二次扫码。
- **2×2 模块化备份与恢复**：在「系统设置 → 数据备份与恢复」中提供 **备份与分享**（**本地备份** / **分享配置**）与 **恢复配置**（**本地恢复** / **网络恢复**）四项入口，可按需勾选 **计划库与进度**、**排课日程**、**熏听账本**、**播控与角色偏好** 四个模块：
  - **本地备份**：保存文件到手机本地，默认不含密码；仅在自己换机需要并经二次确认后，才可额外包含 **网盘与远控密码**；
  - **分享配置**：按需勾选内容发给其他家长，自动移除网盘登录态、远控密码与居家 Wi-Fi 信息；
  - **本地恢复 / 网络恢复**：支持从手机本地文件或公网分享链接导入（严格限制仅允许公网 `http/https` 地址、拦截本机与内网地址、校验 5 MB 上限），先预览清单再确认；
  - **追加合并 / 全量覆盖**：支持保留本机原有数据的**追加合并**（同名计划自动加 `(导入)` 后缀、撞时间排课自动顺延并默认关闭、账本自动去重，并自动关联计划库防止空排课），也支持按所选模块**全量覆盖**（默认保留本机现有网盘与远控密码不被清空）。
  - 同时保留日常**自动备份**到 `/sdcard/Xunting/_backup/`（同样自动移除网盘登录态与远控密码），卸载重装后可一键找回数据。
- **权限与保活体检**：首次全新安装弹出轻量权限向导（可跳过），设置页随时复查存储、通知、电池优化与精确闹钟状态，一键跳转授权。
- **可选网盘挂载**：内置网盘挂载服务，支持在 App 内直接登录主流网盘并挂载；不绑网盘时纯本地曲库完全可用。
- **轻量更新提示**：每日最多在后台静默检查一次新版本，有新版时仅在「系统设置 → 关于」展示轻量提示，不自动弹窗打扰日常播放。

---

## 快速上手（旧手机部署 + 配对）

1. **准备旧手机**：Android 8.0 及以上。把音频文件放到 `/sdcard/Xunting/` 下（可在「系统设置 → 播放设置」调整根目录），或改用网盘挂载。
2. **下载安装**：前往 [使用文档与下载页](https://docs.xtbox.top/listen) 或 [GitHub Releases](https://github.com/buycs/listen/releases)，按设备架构下载对应 APK（**主力 64 位选 `arm64-v8a`，老旧 32 位选 `armeabi-v7a`**）安装。首次启动若缺少关键权限会自动弹出「权限与保活体检」向导——可一键「跳过，稍后在设置里处理」。
3. **开启权限与保活**（系统设置 → 权限与保活体检）：
   - 本地音频存储（Android 11+ 为所有文件访问权限；Android 10 及以下为存储权限）；
   - 通知权限（Android 13+）——保证前台播控常驻通知不被拦截；
   - 电池优化白名单——防夜间休眠杀后台；不同品牌还需在系统设置里开启「自启动 / 后台锁定」；
   - 精确闹钟（Android 12+）——保证定时计划准点触发。
4. **外出配对**：App「系统设置 → 远程控制 → 展示配对码」，用家人手机扫码（相机或浏览器均可）打开远控页面，自动完成配对并建立加密连接。默认公网地址为 `https://listen.xtbox.top`（基于本仓同源开源前端部署的官方免费托管入口，方便免自建直接使用，非强制依赖）；如需自建也可填写自己的地址。
5. **居家直连**：旧手机与手机浏览器处于同一 Wi-Fi 时，直接打开 App 首页显示的局域网地址（`http://<旧手机IP>:8080`），或在连接弹层切换为「居家模式」；切回「外出模式」自动带上配对信息，无需重新扫码。
6. **暂停 / 恢复排课**：在「播放计划」页顶部切换「暂停排课」或「长假期」。

> 更多图文教程见 [使用文档](https://docs.xtbox.top/listen)；开发者源码编译与适配说明见下方「架构与源码构建」。

---

## 隐私、权限与安全承诺

- **本地优先，数据留在本机**：曲库索引、排课、账本与角色配置均保存在旧手机本地，不依赖云端存储。
- **无账号，无追踪**：无需注册登录，不采集设备编号、IMEI、MAC、曲目内容等个人身份信息，不含任何第三方统计 / 埋点 / Crash SDK。
- **网络出口 IP 临时比对**：仅在开启远程控制时，播放端会通过端到端加密通道临时获取并比对公网出口 IP，用于识别家长手机与播放端是否处于同一家庭网络（以便安全提示局域网直连切换），该信息不落盘、不上报任何服务器。
- **轻量检查更新**：App 每日最多在后台静默检查一次新版本，仅携带当前版本号，不含任何设备标识或个人隐私，失败静默冷却，不打扰日常播放。
- **端到端加密**：外出远控全程采用端到端加密传输，中转服务器无法看到控制指令、排课与曲目信息。
- **关键敏感权限用途说明**：
  - 所有文件访问（`MANAGE_EXTERNAL_STORAGE`）：用于直接扫描与管理 `/sdcard/Xunting/` 下的本地音频目录与备份文件；
  - 精确闹钟（`SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM`）：用于保证定时熏听计划在熄屏休眠状态下准点触发；
  - 忽略电池优化（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）：用于防止系统夜间清理后台播控与定时服务；
  - 全屏通知 / 悬浮窗（`USE_FULL_SCREEN_INTENT` / `SYSTEM_ALERT_WINDOW`）：仅用于可选的锁屏快捷播控页展示，不解除系统锁屏保护，可按需开启。
- **妥善保管配对信息**：配对链接与二维码等同于设备访问钥匙，请仅分享给信任的家人，切勿公开发布。
- **自动备份与分享安全**：自动备份与配置分享均自动移除网盘登录态、远控密码与居家网络信息；仅在手动「本地备份」且您二次确认开启后，才会写入网盘与远控密码。
- **家庭内部使用**：局域网直连限可信家庭内网使用；公共远程中转节点仅供个人家用轻量远控，不承诺 100% 永久在线。
- **安全漏洞上报**：如发现安全隐患，请勿在公开 Issue 披露利用细节，详见 [`SECURITY.md`](SECURITY.md)。

---

## 免责与内容中立声明

- **纯工具中立性**：拾级伴听是一款本地优先与个人音频定时播放工具，**不内置、不提供、不传播任何受版权保护的音频、绘本或教材资源**。
- **网盘接入说明**：可选网盘挂载功能仅用于连接用户自行拥有并合法登录的网盘账号。用户应自行确保所访问、存储与播放的音频内容来源合法，并遵守所在地区版权法规及对应网盘服务商的使用条款。

---

## 架构与源码构建

> 以下内容面向开发者与自建用户。

### 仓库边界说明

- **本仓库（`buycs/listen`）**：Android 播放端与 Web 远控前端的**唯一开源主仓**（统一采用 **AGPL-3.0**）。`app/src/main/assets/web/` 为局域网/公网通用的 Web 远控前端源码（当前 `v244`，零构建离线 PWA，随 APK 内置并可通过脚本单向同步至部署仓）。
- **官方公网托管入口（<https://listen.xtbox.top>）**：基于本仓库同源开源前端部署的免费公网遥控托管入口，方便家长免自建直接使用（非强制依赖；本应用可纯本地、居家局域网或自建托管独立运行）。独立私有运维仓仅承接静态网页发布、下载分流 Worker、`version.json` 版本清单等云端托管运维配置，不单独修改 Web 前端业务代码。

### 架构要点与安全防护设计

- **单源双向同步**：`ScheduleSnapshotRepository` 单源聚合 Room 排课表、DataStore 暂停 / 长假期控制状态、单链闹钟与全局音量，通过 `XuntingApplication.notifyRemoteChannels()` 向局域网 Ktor CIO `8080`（`POST /api/cmd` + SSE `/api/events`）与公网 MQTT 双通道同步。
- **双模远控与加密**：
  - 默认公共 MQTT 节点池：`broker-cn.emqx.io` → `broker.emqx.io`；同时支持自建私有 EMQX。
  - 所有业务 Topic（`cmd` / `resp` / `status` / `schedules`）强制使用 **AES-256-GCM**（12B 随机 IV + 16B Tag）密文信封；`online` 遗嘱 Topic 保持极简明文，精确区分「播放端离线」与「配对密钥不匹配」。
  - `URL Hash #cfg=<base64url>` 配对码自动存入 `localStorage` 并立即擦除地址栏密钥；双端捕获 MQTT 鉴权失败（CONNACK 4/5）即熔断重连并提示核对账密；局域网 `8080` PIN 校验内置防暴力枚举冷却锁（连续错 5 次锁定 60 秒）。
- **模块化备份与隐私保护**：
  - 采用 **`v3` 结构扩展**（`BackupModularModels.kt`，向下兼容历史 `v2/v3` 并支持 `v4` 模块化结构）；
  - `PortableBackupSanitizer` 统一对 `LOCAL_AUTO`、`LOCAL_SANITIZED` 与 `SHARE` 配置执行隐私清理与敏感值泄露自检；`SHARE` 额外剥离曲目 `localPath` 与队列快照，杜绝本机绝对路径外泄；
  - `BackupRemoteFetcher` 在初始请求、DNS 解析及每次 HTTP 重定向时均严格拦截本机回环、链路本地、内网私有网段与非 `http/https` 协议，并限制 5 MB 流式上限；
  - `BackupLocalPathGuard` 对 `REMOTE_URL` / `SHARE` 导入强制忽略 `localPath`，并对 `LOCAL_FILE` 校验 `canonicalFile` 严格位于曲库根目录之内；
  - `BackupAppendMerger` 实现事务型追加合并与跨自增 ID 重映射，并通过 `BackupSelectionPolicy` 强制防止孤儿排课追加。
- **零外部 CDN**：局域网内置控制页 `app/src/main/assets/web/` 内置 `alpine.min.js`、`mqtt.min.js`、`jsQR.js`，无外部 CDN 依赖。
- **媒体过滤与缓存治理**：
  - `MediaFilter` 支持 10 种音频后缀及 `mp4/mkv/mov/webm/m4v/avi/ts/flv` 8 种视频容器（仅播音轨），自动过滤 `__MACOSX`、`.nfo/.txt/.jpg/.lrc`、`._*` 及 `<10KB` 碎片文件。
  - 网盘缓存 LRU 上限默认 `5GB`（可选 `2GB / 5GB / 10GB / 20GB / 不限`），自动保护正在播放与正在下载曲目，仅删本地缓存不删网盘源文件。
- **内嵌 OpenList（仅监听本机回环）**：`OpenListProcessManager` 启动前强制确保 `filesDir/openlist/config.json` 中 `scheme.address` 为 `127.0.0.1`，守护本机 `127.0.0.1:5244`，通过 WebView 登录凭证调用本地 API 挂载并自动配置 WebDAV（`native_proxy`）；不绑网盘时纯本地曲库完全可用。
- **轻量更新检查**：每日最多请求一次 `version.json?v=<versionName>`（仅含纯版本号，无 SLA 依赖）。

### 自建远程节点指引

公共免费节点适合轻量家用；如需长期高可用，可切换为自建私有 MQTT 节点：

1. 部署支持 WebSocket + TLS 的 MQTT Broker（例如 EMQX），开放 TLS 端口（如 `8883`）与 WSS 端口（如 `8084`，路径 `/mqtt`），并准备可信证书。
2. 在 App「系统设置 → 远程控制 → 远程高级设置」选择「私有 EMQX」，填写 WSS 地址（如 `wss://mqtt.example.com:8084/mqtt`）、TLS 地址（如 `ssl://mqtt.example.com:8883`）、用户名、密码与 PIN，保存。
3. 在控制端配对弹窗选择「私有 EMQX」，或直接用新生成的配对码扫码（自动带入私有节点参数）。
4. 如需自行托管远程控制页面，可直接使用本仓开源的局域网/公网通用 Web 远控前端（`app/src/main/assets/web/`，零构建静态资源，排除仅属于发布仓的运维文件后即可托管至任意 HTTPS 静态服务），并在 App 设置页将公网地址修改为你自己的 HTTPS 地址。

### 目录结构

```text
.
├── app/                                拾级伴听 Android 应用模块（Kotlin / Compose / Room / Media3）
│   └── src/main/
│       ├── java/com/xunting/           应用源码（播控、排课、备份恢复、网盘挂载、双通道远控）
│       ├── assets/web/                 局域网/公网通用 Web 远控前端（v244，AGPL-3.0，唯一真源）
│       ├── assets/THIRD_PARTY_NOTICES.md 随包分发的第三方组件声明副本
│       └── jniLibs/                    构建前按 ABI 自行放置 libopenlist.so（已忽略，不入库）
├── web-tests/                          Web 远控前端回归测试（27 个文件，运行 node web-tests/run-all.js）
├── scripts/
│   └── sync-web-to-deploy.ps1          将 assets/web/ 单向同步至部署仓的安全脚本（保护 version.json 等运维文件）
├── gradle/                             Gradle Wrapper 配置
├── build.gradle.kts                    根级 Gradle 构建配置
├── settings.gradle.kts                 Gradle 工程与仓库源配置
├── gradle.properties                   Gradle 与 Android 构建属性
├── keystore.properties.example         Release 签名配置示例模板
├── .github/FUNDING.yml                 GitHub Sponsor 链接配置
├── LICENSE                             开源协议（AGPL-3.0）
├── SECURITY.md                         安全漏洞私密报告政策
├── THIRD_PARTY_NOTICES.md              第三方组件、许可证与源码复现声明
└── README.md                           本文件
```

### 自行编译、`libopenlist.so` 准备与 16 KB 适配

> 环境要求：**JDK 17** 与 **Android SDK**。仓库根目录无 `gradlew`，请使用本机全局 `gradle` 命令。出于安全与 GitHub 100MB 限制，`keystore/` 与 **`libopenlist.so` 均已加入 `.gitignore`，不随仓库分发**。

1. **准备并放置 `libopenlist.so`（含 Android 15/16 16 KB 内存页适配）**：
   分别放入以下路径（不放置时仍可正常编译和运行纯本地曲库功能）：
   ```text
   app/src/main/jniLibs/arm64-v8a/libopenlist.so
   app/src/main/jniLibs/armeabi-v7a/libopenlist.so
   ```
   - **Android 15/16 16 KB 内存页兼容说明（`arm64-v8a`）**：为兼容 Android 15/16 的 16 KB 内存页设备，`arm64-v8a` 需使用 **NDK r28+** 与 **Go 1.27+** 基于 OpenList 上游精确版本 **`v4.2.10`（commit `7c26f10`）** 未修改源码交叉编译，链接参数携带：
     ```text
     -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
     ```
     并打包对应版本（`v4.2.10`）的 OpenList 前端 `dist` 静态资源。
   - **`armeabi-v7a`**：可使用 OpenList `v4.2.10`（commit `7c26f10`）对应 32 位 Android 构建或交叉编译产物，重命名为 `libopenlist.so`。
   - **子进程启动打包约束**：必须保留 `app/build.gradle.kts` 中的 `useLegacyPackaging = true`（以及 `keepDebugSymbols += "**/libopenlist.so"`，防止被 AGP 误 strip）与 `app/src/main/AndroidManifest.xml` 中的 `extractNativeLibs="true"`，以确保应用安装时解压 `libopenlist.so` 并赋予可执行权限，保障内嵌 OpenList 子进程正常启动。

2. **可选固定签名（免卸载覆盖升级）**：
   在仓库根目录 `keystore/` 下放置 `xunting-release.jks` 与 `keystore.properties`（含 `storeFile / storePassword / keyAlias / keyPassword`，参考 `keystore.properties.example`）；也可通过环境变量 `XUNTING_STORE_FILE`、`XUNTING_STORE_PASSWORD`、`XUNTING_KEY_ALIAS`、`XUNTING_KEY_PASSWORD` 注入。未配置时自动回退 debug 签名。

3. **单测与构建**：
   ```bash
   # 日常单元测试与调试构建
   gradle :app:testDebugUnitTest :app:assembleDebug

   # 正式双架构分包 Release 构建
   gradle :app:testDebugUnitTest :app:assembleRelease --no-daemon
   ```
   Release 构建开启 `arm64-v8a` 与 `armeabi-v7a` 双架构分包（共享同一 `versionCode`，确保 `version.json` 检查更新双架构一致），不生成超大 universal 包。

### 开源协议与第三方声明

本项目以 **GNU Affero General Public License v3.0（AGPL-3.0）** 发布，完整协议全文见 [`LICENSE`](LICENSE)。
本项目与 GPL-3.0（Jellyfin Media3 FFmpeg Decoder）、AGPL-3.0（OpenList `v4.2.10` / `7c26f10`）、Apache-2.0（AndroidX / Compose / Room / Media3 等）、MIT（Alpine.js 3.14.8 / MQTT.js 5.10.3）等第三方组件许可证完全兼容；
第三方组件清单、上游源码仓库与对应版本 tag / commit 获取方式详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

### 支持与反馈

- 使用文档与下载：<https://docs.xtbox.top/listen>
- 官方公网遥控托管入口：<https://listen.xtbox.top>（同源开源前端部署，方便免自建，非强制依赖）
- 赞赏支持：<https://docs.xtbox.top/sponsor>
- 邮箱反馈：`support@xtbox.top`
- 公众号：「拾级伴学」
- 技术问题与建议：<https://github.com/buycs/listen/issues>
