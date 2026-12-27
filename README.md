<div align="center">

# 有声小筑 · YouSheng

**一个家庭自用的 Android「AI 主播」：AI 写稿 + 云端/本地语音合成 + 节目编排 + 背景音乐闪避 + 本地语音指令，直播时可直接作为同机声源。**

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![CI](https://github.com/axdlee/yousheng/actions/workflows/ci.yml/badge.svg)](https://github.com/axdlee/yousheng/actions/workflows/ci.yml)
![Platform](https://img.shields.io/badge/Android-12%2B%20%C2%B7%20arm64--v8a-3DDC84.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3-7F52FF.svg)
![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4.svg)

</div>

---

## 这是什么

有声小筑是为「一个人也能开一场有内容的直播」做的 Android 应用：把素材库、栏目规则、节目方案、AI 写稿、语音合成、底乐与语音指令串成一台「AI 主播」。定好栏目和方案，点一下「开始播讲」就能持续输出；需要时用悬浮窗按住说话接管，直播 App 在后台照常推流。

它最初是作者为自己家庭自用而写的（一加 Ace 3 / Ace 3 Pro，ColorOS / Android 16），不是面向所有机型的通用产品。把它开源出来，是希望这套「同机直播 + 离线兜底 + 本地语音」的做法、以及踩过的 Android 音频/端侧推理坑，能对别人有参考价值。

## 截图

| 首页 | 素材库 | 节目编排 | 音色管理 |
| :---: | :---: | :---: | :---: |
| ![首页](docs/screenshots/home.png) | ![素材库](docs/screenshots/materials.png) | ![节目编排](docs/screenshots/plans.png) | ![音色管理](docs/screenshots/voices.png) |

> 截图取自 v0.4.4 release 包的模拟器走查记录（1080×2400 缩放）。

## 功能特性

### 播讲与节目编排
- **方案 → 栏目 → 素材** 三层内容模型：方案由「栏目段 / 音乐段 / 留白段」组成，可按直播阶段（开场 / 正题 / 互动 / 收尾）切换偏向栏目与留白。
- **连续播讲**：Media3 `MediaSessionService` 前台服务 + 双播放器（人声 + 底乐）；已合成音频优先，缺稿自动补货，随机模式避重、收藏优先、本场排除与阶段偏向。
- **不断档**：前瞻合成、顶替补播、底乐垫场；播讲时底乐自动闪避、留白时回升。
- **直播特色**：直播阶段、救场助手、本场排除、播放历史与复盘、跳过原因统计；副机网页遥控（局域网 HTTP，配对码 + 令牌）。

### 声音（TTS）
- **云端 CosyVoice2**（硅基流动，OpenAI 兼容 `/audio/speech`）：8 个预设音色 + 云端克隆，作为在线首选。
- **本地 ZipVoice**（零样本克隆，主兜底）；另有 Suxin-Light、Matcha-Baker、MOSS-TTS-Nano 可选引擎，按需下载。
- **对话第二音色**：叙事对白自动切角色，双音色交替播讲。
- **音质工程**：分句合成、响度归一（−18 dBFS）、峰值封顶、多音字消歧词典、数字/符号读法归一、按实际送引擎文本做缓存签名、故障冷却分级；本地推理受系统温控保护（Thermal Status 到阈值即暂停）。

### AI 编导
- **OpenAI / Anthropic 双协议**：13 个国内/国外服务商预设 + 自定义服务商，可拉取模型列表。
- **生成能力**：栏目规则、素材写稿、整库「写成节目稿」、节目方案草案、主播档案 / 知识库 / 风格 / 方案一键起草、AI 建议栏目、作品故事、一句话创建节目。
- **后台作业**：生成是应用级后台作业（dataSync 前台服务 + 进度通知），退出页面不中断；SSE 流式输出 + 卡住检测；失败可恢复。
- 生成稿默认先入「未审核」或直接入库可配置；「简注」类诗词素材不会被直接播讲，需先写成节目稿。

### 语音交互
- **本地 ASR**：Paraformer-Small int8（主）/ SenseVoice（回退）/ X-ASR 流式（可选）；默认按住说话时才加载。
- **两种指令入口**：首页文字指令栏（本地解析 + 历史胶囊）、悬浮窗「按住说话」（PTT 状态机 + 静音降级）。可切方案 / 音色 / 阶段、跳过、收藏、屏蔽、插播、撤销上一步等。
- **不抢直播麦**：直播 App 占用麦克风时，浮窗给出静音提示并降级，不打断直播。

### 数据与隐私
- Room v12 本地数据库 + DataStore；SAF 备份 / 恢复（不含 API Key）；音频缓存上限与清理；音乐中心可导入本地底乐。
- API Key 用 Android Keystore 加密保存；无账号、无遥测、无广告。除用户主动配置的云端 LLM / 云端 TTS 外不联网。
- 权限只有：网络（仅云端 AI/TTS）、录音与麦克风前台服务（仅语音功能）、媒体播放前台服务、dataSync 前台服务（仅 AI 后台生成）、通知、悬浮窗（可选）、唤醒锁、振动。

### 可诊断、可验证
- 442 条 JVM 单元测试；Android Lint；debug 包内置阶段 00 探针与 StrictMode 基线；`tools/testing/` 下有逐页 uiautomator 走查、无障碍 / 触控尺寸审计、mock LLM / mock TTS 等脚本。
- 重要架构决策、真机实测数据与已知问题都写在 `docs/decisions/`（30 篇 ADR）与 `docs/testing/`（70+ 份记录）里，不靠口头传承。

## 技术栈

| 层 | 选型 |
| --- | --- |
| 语言与 UI | Kotlin 2.3.20、Jetpack Compose（BOM 2026.03.01）、Material 3、Navigation 3 |
| 构建 | AGP 9.0.1 / Gradle 9.1 / JDK 21；`minSdk 31`、`targetSdk 36`、仅 `arm64-v8a` |
| 播放 | AndroidX Media3 1.11.1（ExoPlayer + `MediaSessionService`，人声 / 底乐双播放器） |
| 端侧推理 | [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.4（TTS / ASR）、ONNX Runtime（`libys_ort`，CMake + NDK 27） |
| 数据 | Room 2.8.5、DataStore 1.3、SAF、Android Keystore |
| 网络 | `HttpURLConnection` + SSE 流式解析（OpenAI / Anthropic 双协议），无额外 HTTP 依赖 |
| 测试 | JUnit 4（442 条）+ 仪器测试（克隆授权流）+ Python 走查 / 审计脚本 |

## 仓库结构

```text
app/src/main/kotlin/com/yousheng/live/
  core/       领域模型、Room、DataStore、备份、种子数据、内置底乐
  engine/     scheduler（排期）/ command（指令）/ tts / asr / model（下载）/ ai（LLM）/ remote / inventory
  feature/    home / playback / plan / material / voice / settings / overlay / studio / history / ...
  ui/         「深夜书斋」主题与 Ys 共享组件库
app/src/debug/  阶段 00 探针（release 包不含）
app/src/main/cpp/  CMake：libys_ort（Suxin / MOSS 的 ORT 封装）
app/src/test/    单元测试（74 个测试类）
tools/       Mac 端读音 / 素材工具，走查、mock LLM / TTS 脚本
scripts/     构建、装机、推模型、采证、长跑采样
docs/        需求文档、ADR、测试记录、发布说明
skills/      8 个项目专属 Coding Agent Skill
design/      「深夜书斋」HTML/CSS 设计稿与素材
```

## 快速开始

### 下载安装

已发布版本在 [Releases](https://github.com/axdlee/yousheng/releases) 页面（当前最新：**v0.4.7**）：

- 安装包为 **默认瘦身版**（约 125 MiB，不含模型）：首次启动按首页引导下载本地 ZipVoice 模型，或配置云端 TTS。
- 仅 `arm64-v8a`、Android 12+；主要针对一加 Ace 3 / Ace 3 Pro（ColorOS）。
- 发布用 APK 在开发机构建，沿用家庭自用的 debug 证书签名（与 `docs/testing/发布说明-v*.md` 中的大小 / SHA-256 一致），可覆盖升级旧版本；**不要先卸载**，卸载会清空本机数据与 Key。

### 环境要求
- macOS（开发机为 Mac mini M4；其他系统未验证）
- JDK 21（Android Studio 自带 JBR 即可）
- Android SDK：Platform 36、Build-Tools、NDK `27.0.12077973`、CMake `3.22.1`
- `adb`；设备为 Android 12+ 的 arm64 手机（主要针对一加 Ace 3 / Ace 3 Pro 的 ColorOS 调优）
- 可选：Python 3 + Pillow（走查脚本）、ffmpeg（音频分析）

### 构建

```bash
git clone https://github.com/axdlee/yousheng.git
cd yousheng

# 1) 让 Gradle 找到 JDK 21（二选一）
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
# 或在 ~/.gradle/gradle.properties 里写 org.gradle.java.home=<JDK 21 路径>

# 2) 指定 Android SDK 路径（已设 ANDROID_HOME 可跳过）
printf 'sdk.dir=%s\n' "$HOME/Library/Android/sdk" > local.properties

# 3) 构建与测试
./gradlew assembleDebug          # debug 包 com.yousheng.live.debug（默认瘦身，不带模型）
./gradlew installDebug           # 安装到已连接设备
./gradlew testDebugUnitTest      # 442 条单元测试
./gradlew lintDebug              # Android Lint
./gradlew assembleRelease        # release 包 com.yousheng.live（默认瘦身；目前用 debug 签名）
```

> `gradle.properties` 不再写死本机路径；未设置 `JAVA_HOME` 且系统默认 Java 不是 21 时，Gradle 会直接报 JDK 版本不满足。

> 持续集成：`.github/workflows/ci.yml` 在 push 到 `master`、Pull Request 与手动触发时，于 `ubuntu-latest` 上执行 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease`，并上传测试 / Lint 报告与 APK 产物。CI 产出的 APK 只作构建验证（GitHub 托管 runner 每次会生成新的 debug 证书），正式发布仍用开发机构建的 `dist/` 包，保证签名一致、可覆盖升级。

### 模型：默认瘦身包 + 应用内下载

release 默认 `BUNDLE_MODELS=false`，APK 约 125 MiB，不含模型文件（词典与 7 首内置底乐照旧随包）。首次启动时首页会引导：

1. **应用内下载本地 ZipVoice 模型**（约 155 MB，多镜像测速 + 断点续传，下载完自动入库并选好音色）；或
2. **配置在线 TTS**（硅基流动 CosyVoice2，OpenAI 兼容接口，需要自己的 API Key）。

没有声音时，播讲会用底乐垫场并在就绪后自动恢复人声。

需要「开箱即用」的全量包（约 436 MB，内置 ZipVoice + Suxin-Light + Paraformer + DPDFNet2）：

```bash
scripts/fetch-models.sh                      # 下载模型到 models/（含 sha256 校验）
scripts/bundle-models.sh                     # 克隆到 app/bundled-models/
./gradlew assembleRelease -PysBundleModels=true
```

### 真机 / 模拟器调试
- 脚本的第一个参数都是 adb serial，例如 `scripts/build-install.sh <serial>`、`scripts/push-models.sh <serial>`、`scripts/device-info.sh <serial>`、`scripts/collect-probe.sh <serial>`。
- `tools/testing/walk.py --serial <serial> --out <目录> --script tools/testing/pages.walk` 逐页走查 22 页；`tools/testing/mock-llm.py`、`mock-tts.py` 可在没有 API Key 时模拟云端。
- 真机验证结论与已知坑见 `docs/testing/`，尤其是《阶段00-真机测试记录》与各 ADR。

## 文档索引

- 需求文档：[PRD V1.2 纯文本](docs/PRD-V1.2.txt)（正式版 `docs/有声小筑.产品需求与技术实施方案 V1.2.docx`）
- 协作约定（Coding Agent 入口）：[AGENTS.md](AGENTS.md)
- 架构决策记录：[docs/decisions/](docs/decisions/README.md)（0001–0030）
- 测试与验证记录：[docs/testing/](docs/testing/README.md)
- 术语表：[GLOSSARY.md](GLOSSARY.md)
- 项目专属 Skills：[skills/](skills/)（音频、ColorOS、端侧 AI、TTS 引擎、内容引擎、UI 设计、交互、真机测试）
- 设计稿：[design/](design/)（深夜书斋主题；HTML 内容层滞后于实现，对照见 `design/设计稿对照-2026-12-23.md`）

## 开源许可与致谢

本项目代码以 [Apache License 2.0](LICENSE) 开源（见 [NOTICE](NOTICE)）。

| 组件 / 素材 | 许可 | 说明 |
| --- | --- | --- |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.4（`app/libs/sherpa-onnx-2.0.4.aar`） | Apache-2.0 | 本地 TTS / ASR 运行时 |
| AndroidX、Jetpack Compose、Media3、Kotlin、kotlinx、Apache Commons Compress | Apache-2.0 | 应用依赖 |
| 字体 [Noto Serif SC](https://fonts.google.com/noto/specimen/Noto+Serif+SC)（`app/src/main/res/font/ys_serif.otf`） | SIL Open Font License 1.1 | 标题宋体 |
| 内置底乐：Kevin MacLeod（[incompetech.com](https://incompetech.com)） | [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) | 7 首，已重新编码并统一响度 |
| 本地 / 云端模型：ZipVoice、Suxin-Light、Matcha-Baker、MOSS-TTS-Nano、Paraformer、SenseVoice、X-ASR、DPDFNet2、CosyVoice2 | 各自模型卡 | 不随仓库分发（应用内下载）；许可以各上游仓库为准 |
| 界面插图与图标底稿（`design/assets/`） | 随本项目 | 由 GPT Image 生成后人工筛选 |

**内置底乐署名**（Kevin MacLeod，incompetech.com，CC BY 4.0）：

| 应用内名 | 原曲 |
| --- | --- |
| 夜琴 | Meditation Impromptu 02 |
| 静思 | Deliberate Thought |
| 流光 | Fluidscape（截取前 5 分钟） |
| 暖日 | Wholesome |
| 午后 | Lobby Time |
| 筝城 | Guzheng City |
| 川火 | River Fire |

## 免责声明
- 本项目仅供家庭自用，不对外销售或分发；按「现状」提供，不附带任何明示或暗示的担保。
- 同机直播时的音频行为随系统版本、直播 App 而变；`docs/testing/` 里的结论只代表实测设备与版本，不构成对其他机型的保证。
- 云端 LLM / 云端 TTS 需要自备服务商账号与 API Key，费用与条款由服务商决定。
- AI 生成内容需人工审核；使用直播相关功能时请遵守所在平台规则与当地法律法规，发布者自行承担内容责任。
- 本项目与一加 / OPPO、字节跳动、腾讯、硅基流动等公司无关联；文中提及的商标归其各自所有者。

## 参与贡献
欢迎提 Issue 和 PR：先读 [CONTRIBUTING.md](CONTRIBUTING.md)；安全问题请看 [SECURITY.md](SECURITY.md)；版本变更见 [CHANGELOG.md](CHANGELOG.md)。
