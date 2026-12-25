# 云端 TTS 接入与去 Kokoro · 实现记录

- 日期：2026-12-19 13:08–13:45
- 依据：用户指令（去 Kokoro、允许云端 TTS、合成提速、ASR 不再对比）、ADR 0008
- 密钥约定：用户提供的硅基流动 / GLM Key 只用于本次验证，存于开发机 /tmp（未进仓库）；模拟器上仅存应用 DataStore（Keystore 加密）。本文不含任何密钥。

## 1. 事实核对（开发机 curl，2026-12-19 13:10）

| 项目 | 结果 |
| --- | --- |
| `GET /v1/audio/voice/list` | 账号已有 2 个克隆音色（customName quanjie / dong1，uri `speech:<name>:<id>:<hash>`） |
| `POST /v1/audio/speech` CosyVoice2 预设 `FunAudioLLM/CosyVoice2-0.5B:alex` | 200，首字节 0.27 s、总 0.59 s，输出 pcm_s16le 24 kHz 单声道 5.52 s |
| 克隆音色 uri 作 voice | 200，总 1.87 s，7.76 s 音频 |
| 8 个预设 alex / anna / bella / benjamin / charles / claire / david / diana | 逐个请求均 200 |
| MOSS-TTSD | 模型 id 必须是 `fnlp/MOSS-TTSD-v0.5`（写 `MOSS-TTSD-v0.5` 报 20012）；voice 名 announcer / male / female / cheerful-girly / sweet-goddess / custgirl / custman 全部 400 20047，正确音色名待查 |
| 智谱 `/api/paas/v4/audio/speech` model=cogtts | 429 code 1113（模型名实为 glm-tts；该 Key 无 TTS 权限） |
| 智谱 `/api/coding/paas/v4/chat/completions` glm-5.3-flash | 200（reasoning 模型，答案在 reasoning_content，max_tokens 要给大），1.88 s |

返回的 wav 是流式写出的：RIFF 长度 0xFFFFFFA6、data 长度 0xFFFFFFFF、带 LIST/INFO 块——两个读取器都必须按实际文件长度截断。

## 2. 真机冷态复核（一加 Ace 3，拔电静置 20 分钟）

开始前 Thermal Status 0、电池 32.7°C、skin 41.5°C。13:22:13 引擎就绪 loadMs=350 pssKb=435799 → 13:22:29 开始播讲（木兰花慢·卢祖皋 2.24 s）→ 13:22:31 等待合成 pending=9 → 13:22:51 追加 p1（+21.8 s）→ 13:22:55 等待 pending=8 → 13:23:14 追加 p2（+23.8 s）。每段 5–8 s 音频要 20–24 s，冷态 RTF≈3–7；75 s 后 Status 2、skin 45°C、PSS 1156 MB；采样时 cpu7(X3)=1843/3187 MHz、governor uag、Status 3、cpuss-0..3 80.5–83.2°C、cpu-1-10 95.1°C。

结论：不是冷热差异，是持续负载立刻触温控降频；开关（FLOW_STEPS=6 已是默认）与 Vulkan（Adreno 不可用）都到头，提速只能靠云端 + 预合成 + 缓存。

## 3. 代码改动

- `engine/tts/CloudTtsEngine.kt`（新）：`CloudTtsConfig`（isConfigured = baseUrl+apiKey+model）、预设服务商/模型/音色表、`fetchCustomVoices`、`WavHeader.read`（逐块解析、未知长度按文件长度截断）；`synthesize` POST JSON → .part → 校验 → rename；并发安全（连接列表 + 取消代次）。
- `core/data/SettingsRepository.kt`：`ttsEngine` 允许集 auto / cosyvoice / cloud / voicebag；`cloudTts: Flow<CloudTtsConfig>`、`saveCloudTts`、`clearCloudTtsKey`；`voiceId` 默认空且 kokoro id 视为未选；`PttSettings.keepAsrLoaded` 默认 false。
- `feature/playback/PlaybackService.kt`：`cloudCfg` 快照；`ensureEngine` 云端优先链（见 ADR 0008 决策 3）；`cloudEngine()`（克隆音色列表在 IO 线程拉取——首版在主线程阻塞被 NetworkOnMainThread 吞掉，表现为 customVoices=0）；`cloudCooldownUntil` 60 s；`synthesizeWith` 云端多段并行（并发 3）+ 顺序拼接，内置引擎保持顺序以维持流水线；音色家族校验对随机/AI 搭配也生效。
- `probe/audio/WavIo.kt`：chunk 长度按无符号 + 剩余文件长度截断（修复 13:34:07 的 NegativeArraySizeException -256 崩溃）。
- `core/data/AppGraph.kt` / `db/Daos.kt`：去 Kokoro 种子音色；启动清理 `deleteKokoro()`。
- `feature/settings/VoiceSettingsScreen.kt`：引擎芯片 自动 / 仅内置 / 仅云端 / VoiceBag；新增「云端 TTS」卡（注册引导、Key 掩码保存/清除、模型芯片、音色芯片、拉取克隆音色、试听）。
- `feature/overlay/FloatingWindow.kt` / `PttController.kt`：去掉 PTT 开启时的 ASR 预加载，首次按住说话时加载。
- 删除 `engine/tts/KokoroTtsAdapter.kt`；`scripts/fetch-models.sh`、`scripts/push-models.sh` 去 Kokoro；本地 models/ 与手机上的 Kokoro 目录已删除（手机模型目录现 1.2 GB：cosyvoice3 751M、sensevoice 230M、x-asr 163M、paraformer 80M、poc08 6M）。

## 4. 模拟器验证（emulator-5554）

| 时间 | 现象 |
| --- | --- |
| 13:29 | 设置页输入 Key → 「API Key 已保存」；试听显示「89478480 ms 音频」→ WavHeader 按 0xFFFFFFFF 长度算的，已修 |
| 13:34:07 | 点开始 → 崩溃 NegativeArraySizeException -256（WavIo.read），已修 |
| 13:35:50 | 引擎就绪 engine=cloud model=FunAudioLLM/CosyVoice2-0.5B voice=speech:quanjie:… customVoices=0（主线程网络被吞）|
| 13:35:56 | 鹿柴 15.8 s 音频 / 6.19 s（串行多段，rtf 0.39） |
| 13:39:09 | 如梦令 19.2 s / 2.87 s（并行，rtf 0.15）；小池 16.3 s / 2.64 s |
| 13:42:03 | 引擎就绪 customVoices=2（修复后）；夜宿山寺 14.7 s / 2.19 s |

## 5. 已知问题 / 待办

- MOSS-TTSD 预设音色名未核实，选中时页面给红色提示；CosyVoice2 8 个预设已验证。
- 云端引擎不支持 emotion / instruction（声音剧本自动降级为干净正文）；需要表现力时用克隆音色或内置 CosyVoice3。
- 真机复核：云端链路在 Ace 3 上的出稿时延、弱网/429 表现（真机验证清单新增一条）。
- 阶段 00 探针的 Kokoro 页仍在（模型已删，显示缺失）；探针冻结后不再维护。
