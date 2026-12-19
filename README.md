# 家庭熏听机（Xunting）

把闲置 Android 手机改造成一台**本地优先**的儿童熏听 / 精听设备：排课定时自动播放、全熄屏后台运行、家长用手机浏览器即可远程控制，居家局域网直连、外出端到端加密远控。

---

## 核心特性

- **本地优先，离线可用**：曲库、排课、播放进度与账本全部保存在旧手机本地（Room + DataStore + Media3），断网不影响定时播放与闹钟触发。
- **四模式排课**：上学日 / 休息日 / 自定义 / 长假期；时间槽 + 多步骤计划（顺序、随机、滑动窗口、艾宾浩斯等），支持暂停排课、长假期接管、临时暂停。
- **双端一致体验**：
  - **Android App**：播控首页 / 播放计划 / 资源库 / 系统设置（分组管理）。
  - **Web 控制台**：零构建离线 PWA，内嵌在 App 的 `assets/web` 中（局域网直连），也可部署到 Cloudflare Pages（公网 HTTPS）。底部 4 个标签页与 App 对齐。
- **居家 / 外出双模式**：
  - 居家：同一 Wi-Fi 下直连旧手机 `http://<手机IP>:8080`（Ktor + SSE 实时同步）。
  - 外出：公网 HTTPS 控制页 + MQTT 通道，业务消息使用 **AES-256-GCM** 端到端加密，公共节点只转发密文。
  - 顶栏 `[ 外出模式 | 居家模式 ]` 双向切换；居家切外出自动携带配对参数，免二次扫码。
- **权限与保活体检**：首次全新安装弹出轻量权限向导（可跳过），系统设置内随时复查存储 / 通知 / 电池优化 / 精确闹钟四项状态，一键跳转授权。
- **自动备份与恢复**：进度、排课、账本自动备份到外置共享目录，卸载重装不丢进度；手动导出会脱敏，不含密码与密钥。
- **多孩角色**：0/1 个角色为单孩模式；2 个及以上角色启用分角色计划、账本筛选与今日进度。
- **可选网盘挂载**：内置 OpenList（`libopenlist.so`，需自行放置）配合 WebView 一键登录主流网盘；不绑网盘时纯本地曲库完全可用。
- **关于与更新**：App「系统设置 → 关于」与 Web「连接与配对」底部均提供版本信息、开源协议、项目链接；App 支持手动检查更新。

---

## 快速上手（旧手机部署 + 配对）

1. **准备旧手机**：Android 8.0 及以上。64 位设备请选择 `arm64-v8a` 安装包，老旧 32 位设备请选择 `armeabi-v7a` 安装包（两个分包 `versionCode` 均为 10，支持同一架构内覆盖升级）。把音频文件放到 `/sdcard/Xunting/` 下（可在「系统设置 → 播放设置」调整根目录），或改用网盘挂载。
2. **安装**：从 [Releases](https://github.com/buycs/listen/releases) 按设备架构下载对应 APK（64 位选 `arm64-v8a`，老旧 32 位设备选 `armeabi-v7a`）安装。首次启动若缺少关键权限会自动弹出「权限与保活体检」向导——可一键「跳过，稍后在设置里处理」，不影响先体验。
3. **开启权限与保活**（系统设置 → 权限与保活体检）：
   - 本地音频存储（Android 13+ 为媒体音频权限或所有文件访问；低版本为存储权限）；
   - 通知权限（Android 13+）——保证前台播控常驻通知不被拦截；
   - 电池优化白名单——防夜间休眠杀后台；不同品牌还需在系统设置里开启「自启动 / 后台锁定」；
   - 精确闹钟（Android 12+）——保证定时计划准点触发。
4. **外出配对**：App「系统设置 → 远程控制 → 展示配对码」，用家人手机扫码（相机或浏览器均可）打开 Web 控制台，自动完成配对并建立加密连接。默认公网地址为 `https://listen.xunting.workers.dev`，也可在「公网遥控页网址」填写自己的部署地址或自建域名。
5. **居家直连**：旧手机与手机浏览器处于同一 Wi-Fi 时，直接打开 App 首页显示的局域网地址（`http://<旧手机IP>:8080`），或在 Web 顶栏点「居家模式」；切回「外出模式」自动带上配对参数，无需重新扫码。
6. **暂停 / 恢复排课**：在「播放计划」页顶部切换「暂停排课」或「长假期」。

> 构建源码、固定签名与 OpenList 二进制放置方式见 [`xunting/README.md`](xunting/README.md)。

---

## 隐私与数据安全

- **数据留在本机**：曲库索引、排课、账本、角色配置均保存在旧手机本地数据库与偏好设置中，不上传任何云端服务器。
- **端到端加密**：公网模式下所有业务消息（指令 / 响应 / 状态 / 排课）均以 AES-256-GCM 密文信封传输，公共 MQTT 节点只能看到密文；仅设备在线状态使用极简明文主题。
- **配对链接含密钥**：`#cfg=` 配对链接等同于访问钥匙，Web 端解析后立即从地址栏擦除，请勿截图或转发给他人。
- **备份脱敏**：手动导出的备份不包含任何密码、PIN、AES 密钥、网盘 Cookie / Token 与 Wi-Fi 信息；自动备份仅写入本机共享目录。
- **家庭内部使用**：局域网直连服务请在家庭网络内使用；公共远程节点仅供个人家用轻量远控，不保证 100% 永久可用（无 SLA）。

---

## 自建远程节点指引

公共免费节点适合轻量家用；如需长期高可用，可切换为自建 MQTT 节点：

1. 部署支持 WebSocket + TLS 的 MQTT Broker（例如 EMQX），开放 TLS 端口（如 `8883`）与 WSS 端口（如 `8084`，路径 `/mqtt`），并准备可信证书。
2. 在 App「系统设置 → 远程控制 → 远程高级设置」选择「私有 EMQX」，填写 WSS 地址（如 `wss://mqtt.example.com:8084/mqtt`）、TLS 地址（如 `ssl://mqtt.example.com:8883`）、用户名、密码与 PIN，保存。
3. Web 配对弹窗选择「私有 EMQX」，或直接用新生成的配对码扫码（自动带入私有节点参数）。
4. 公网静态控制页可自行部署到 Cloudflare Pages：Root directory 填 `xunting/web-console`，构建命令留空，输出目录 `.`。

---

## 目录结构

```text
.
├── LICENSE                   开源协议（AGPL-3.0）
├── THIRD_PARTY_NOTICES.md    第三方组件与许可证声明
├── README.md                 本文件
└── xunting/
    ├── README.md             构建、签名与部署细节
    ├── android-app/          Android 应用（Kotlin / Compose / Room / Media3）
    └── web-console/          Web 控制台（零构建 PWA，同步至 App assets/web）
```

## 构建与测试

```bash
cd xunting/android-app
gradle :app:syncWebConsoleAssets :app:testDebugUnitTest :app:assembleRelease --no-daemon
```

需要 JDK 17 与 Android SDK；签名密钥与 `libopenlist.so` 不入库，详见 [`xunting/README.md`](xunting/README.md)。

## 开源协议与第三方声明

本项目以 **GNU Affero General Public License v3.0（AGPL-3.0）** 发布，完整协议全文见 [`LICENSE`](LICENSE)。
本项目与 GPL-3.0（Jellyfin Media3 FFmpeg Decoder）、AGPL-3.0（OpenList）、Apache-2.0（AndroidX / Compose / Room / Media3 等）、MIT（Alpine.js / MQTT.js）等第三方组件许可证完全兼容；
第三方组件清单、上游源码仓库与对应版本 tag 获取方式详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 问题反馈

请通过 GitHub Issues 反馈：<https://github.com/buycs/listen/issues>
