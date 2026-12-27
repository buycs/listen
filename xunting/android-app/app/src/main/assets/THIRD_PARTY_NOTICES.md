# 第三方开源组件声明（Third-Party Notices）

本项目以 **GNU Affero General Public License v3.0（AGPL-3.0）** 发布（见根目录 [`LICENSE`](LICENSE)）。
AGPL-3.0 与下列第三方组件的许可证（GPL-3.0、AGPL-3.0、Apache-2.0、MIT、EPL-1.0）均兼容：
GPLv3 与 AGPLv3 依 AGPLv3 第 13 条互相兼容，Apache-2.0 与 GPLv3/AGPLv3 兼容，MIT 与上述许可证均兼容。
各组件的版权归其各自作者所有，并继续遵循其原有许可证条款。

## 强传染性（Copyleft）许可证组件与对应源码

以下组件采用 GPL-3.0 / AGPL-3.0 许可证，与本项目整体 AGPL-3.0 协议兼容。公开发行包若包含未修改的对应二进制，
其对应源码可从上游官方仓库及对应版本 tag 获取，本项目未对二进制做任何修改：

| 组件 | 版本 | 许可证 | 上游官方源码仓库 | 打包方式 |
| --- | --- | --- | --- | --- |
| Jellyfin Media3 FFmpeg Decoder（`org.jellyfin.media3:media3-ffmpeg-decoder`，内含 `libffmpegJNI.so`） | 1.5.0+1 | **GPL-3.0** | <https://github.com/jellyfin/jellyfin-androidx-media>（对应版本 tag / release：`1.5.0+1`） | Gradle 依赖，提供音频软件解码扩展（内置 FLAC、ALAC、AAC、MP3、AC-3/E-AC-3、DTS、MLP/TrueHD 等解码器） |
| OpenList（`libopenlist.so`，OpenListTeam/OpenList） | v4.2.10（按 ABI 分包内置） | **AGPL-3.0** | <https://github.com/OpenListTeam/OpenList>（Releases 对应版本 tag） | 可选内置可执行文件：`arm64-v8a` 与 `armeabi-v7a` 分包各自内置对应架构的上游未修改二进制；不放置该二进制时应用仍可纯本地曲库运行或连接外部 OpenList；该文件已在 `.gitignore` 中排除 |

合规说明：

- **Jellyfin Media3 FFmpeg Decoder**：公开发行包中 `libffmpegJNI.so` 为未修改的上游构建产物，对应源码可从上游仓库
  <https://github.com/jellyfin/jellyfin-androidx-media> 的对应版本 tag（`1.5.0+1`）及其构建脚本引用的 FFmpeg 源码获取；
  GPL-3.0 许可证全文见 <https://www.gnu.org/licenses/gpl-3.0.html>。
- **OpenList**：公开发行包中 `libopenlist.so` 为未修改的上游 release 二进制（`arm64-v8a` 与 `armeabi-v7a` 两个分包各自内置对应架构，版本均为 v4.2.10），对应源码可从
  <https://github.com/OpenListTeam/OpenList> 的对应版本 tag 获取；AGPL-3.0 许可证全文见
  <https://www.gnu.org/licenses/agpl-3.0.html>。
- **ABI 分包说明**：Release 产物按 CPU 架构分包为 `arm64-v8a` 与 `armeabi-v7a` 两个独立 APK（64 位设备选 `arm64-v8a`，老旧 32 位设备选 `armeabi-v7a`），每个包仅包含对应架构的 `libffmpegJNI.so` 与 `libopenlist.so`。
- 本项目的完整对应源码即本仓库（<https://github.com/buycs/listen>）；依据 AGPL-3.0 第 13 条，通过网络提供本应用服务时同样向用户提供对应源码的获取方式。

## Android 应用直接依赖

| 组件 | 版本 | 用途 | 许可证 | 归属 |
| --- | --- | --- | --- | --- |
| AndroidX Core KTX | 1.15.0 | 核心扩展 | Apache-2.0 | Google / Android Open Source Project |
| AndroidX Lifecycle（runtime-ktx / runtime-compose / viewmodel-compose） | 2.8.7 | 生命周期与 ViewModel | Apache-2.0 | Google / Android Open Source Project |
| AndroidX Activity Compose | 1.9.3 | Compose 宿主 | Apache-2.0 | Google / Android Open Source Project |
| Jetpack Compose（UI / Foundation / Material3 / material-icons-extended） | BOM 2024.12.01（UI 1.7.6、Material3 1.3.1） | 声明式界面 | Apache-2.0 | Google / Android Open Source Project |
| AndroidX Media3（ExoPlayer / Session / Common / DataSource / DataSource-OkHttp） | 1.5.1 | 本地音频播放 | Apache-2.0 | Google / Android Open Source Project |
| Jellyfin Media3 FFmpeg Decoder | 1.5.0+1 | 音频软件解码扩展（FLAC、ALAC、AAC、MP3、AC-3/E-AC-3、DTS、MLP/TrueHD 等） | GPL-3.0 | Jellyfin 项目（源码见上） |
| AndroidX Room（runtime / ktx / compiler） | 2.6.1 | 本地 SQLite 数据库 | Apache-2.0 | Google / Android Open Source Project |
| AndroidX DataStore Preferences | 1.1.1 | 本地偏好设置存储 | Apache-2.0 | Google / Android Open Source Project |
| Kotlin Coroutines Android | 1.9.0 | 协程并发 | Apache-2.0 | JetBrains |
| Kotlinx Serialization JSON | 1.8.1 | JSON 序列化 | Apache-2.0 | JetBrains |
| OkHttp | 4.12.0 | HTTP 客户端（WebDAV / 更新检查） | Apache-2.0 | Square |
| HiveMQ MQTT Client | 1.3.3 | MQTT 远程通道 | Apache-2.0 | HiveMQ |
| Ktor Server Core / CIO | 2.3.12 | 局域网直连 HTTP / SSE 服务 | Apache-2.0 | JetBrains |
| ZXing Core | 3.5.3 | 配对二维码生成 | Apache-2.0 | ZXing 项目 |
| OpenList（`libopenlist.so`） | 外部二进制 | 可选内嵌网盘挂载服务 | AGPL-3.0 | OpenListTeam（源码见上） |
| JUnit | 4.13.2 | 单元测试（仅测试期） | EPL-1.0 | JUnit 团队 |
| kotlinx-coroutines-test | 1.9.0 | 协程单元测试（仅测试期） | Apache-2.0 | JetBrains |

## Web 控制台内置前端库（零构建 PWA）

| 组件 | 用途 | 许可证 | 归属 |
| --- | --- | --- | --- |
| Alpine.js（`js/vendor/alpine.min.js`） | 轻量响应式 UI 状态机 | MIT | Alpine.js 贡献者（Caleb Porzio） |
| MQTT.js（`js/vendor/mqtt.min.js`） | 浏览器端 MQTT 客户端 | MIT | MQTT.js 贡献者 |
| jsQR（`js/vendor/jsQR.js`） | 离线二维码识别 | Apache-2.0 | jsQR 贡献者 |

## 外部公共服务（非随包分发）

- **EMQX 公共 MQTT 节点**（`broker-cn.emqx.io` / `broker.emqx.io`）：由 EMQX 提供的免费公共测试服务，仅供个人家用轻量远控，不提供 SLA 可用性保证；可随时在应用「系统设置 → 远程控制 → 远程高级设置」切换为自建 MQTT 节点。
- **默认公网控制页**（`https://listen.xtbox.top`）：静态页面入口，仅为默认便捷地址，不承诺永久可用。

## 许可证全文参考

- GNU Affero General Public License v3.0：<https://www.gnu.org/licenses/agpl-3.0.html>（完整文本见本仓库根目录 `LICENSE`）
- GNU General Public License v3.0：<https://www.gnu.org/licenses/gpl-3.0.html>
- Apache License 2.0：<https://www.apache.org/licenses/LICENSE-2.0>
- MIT License：<https://opensource.org/licenses/MIT>
- Eclipse Public License 1.0：<https://www.eclipse.org/legal/epl-v10.html>
