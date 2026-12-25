# ZipVoice 本地主引擎接入记录（ADR 0010）

日期：2026-12-19　对应 ADR：docs/decisions/0010-TTS架构-ZipVoice本地主引擎与云端兜底.md　前置：ADR 0008（云端）、0009（云端唯一，已被 0010 取代）

## 1. 决策来源
- 用户盲听（POC-09）：ZipVoice-Distill INT8（雷军克隆）「几乎像真人」，排序 ZipVoice > Pocket > Suxin > Matcha；用户两次明确押注 ZipVoice-Distill INT8 为主引擎、云端兜底，不得改步数/精度（POC-09 记录 §5.2）。
- 音质基准固定：encoder.int8.onnx + decoder.int8.onnx + vocos_24khz.onnx，num_steps=4，参考音频 + 参考文本，输出峰值归一 -1 dBFS。

## 2. 代码改动
- `engine/tts/ZipVoiceTtsEngine.kt`（新）：`TtsEngine` 实现。模型目录 `files/models/zipvoice-distill-int8`（或 getExternalFilesDir 同名，`modelStatus()` 返回目录 + 缺失文件）；音色 = `files/voices/<id>.wav|.txt|.name`（用户导入，speakerId 为列表下标，按名字排序在前）+ 模型包 `test_wavs/prompt.txt` 的测试参考（id `zv:test-*`，不可删）。合成：`GenerationConfig{referenceAudio/referenceSampleRate/referenceText/numSteps=4/speed}` + `generateWithConfigAndCallback`，回调返回 1 继续 / 0 停止；`lastFaultAt/lastFault` 供服务记冷却。`PcmDecoder`（同文件）：MediaExtractor + MediaCodec 解任意音频 → 单声道 24 kHz PCM16（参考音频 ≤12 s 截断）。
- `core/data/SettingsRepository.kt`：`Settings.ttsEngine`（auto | zipvoice | cloud，默认 auto）。
- `feature/playback/PlaybackService.kt`：
  - `engineOrder()`：zipvoice→[本地]；cloud→[云端]；auto→本地优先，机身温控 ≥ MODERATE 且云端已配置时云端优先。
  - `synthesizeMaterial` 依次尝试：失败者按 `lastFaultAt` 记 45 s 冷却并释放，换下一个；全部失败 → 底乐垫场（分钟数递增，文案「TTS 暂不可用，底乐垫场 N 分钟后重试：<原因>」）。
  - `zipEngine()` / `cloudEngine()` 用 `engineMutex` 互斥（试听 + 预加载并发曾加载两份模型 → 1.1 GB 被模拟器 lmkd 杀掉）；`syncZipVoices` 把音色同步进 voice_profiles；`pickVoiceFor(eng)`：设置选定 → 收藏 → 引擎自家第一个 → 列表第一个。
  - `mergeForLocal`：本地引擎把同角色、同语速相邻段合并成一次合成（前段补句号），减少参考音频重复编码；本地走逐段串行，云端仍 3 路并行。
  - `ACTION_PREPARE`（`PlaybackLink.prepare`）：只拉起服务预加载引擎，不开会话，供设置页试听。
  - `previewVoice`：先引擎后查音色（新导入音色靠引擎加载时的同步写库），speakerId 以引擎当前列表为准。
- `feature/settings/VoiceSettingsScreen.kt`：首卡「播讲引擎」：引擎选择胶囊、本地模型状态 + 路径、参考音色列表（文本 / 试听 / 删除）、导入区（名字 + 参考文本 + SAF 选音频）；云端卡改为「云端 TTS（兜底 / 可选）」。
- `MainActivity.kt`：`popBack` 只弹到首页为止（模拟器曾出现「NavDisplay backstack cannot be empty」崩溃）。
- 脚本：`scripts/fetch-models.sh` 组装 `models/zipvoice-distill-int8`（197 MB，SHA256SUMS.zipvoice），`scripts/push-models.sh` 推送。

## 3. 模拟器验证（emulator-5554，M4 宿主实跑，只作功能验证）
- 主引擎：ZipVoice 就绪 loadMs≈1.8–2.9 s voices=3；合成 咏鹅 durationMs=13247 wall=10024 rtf=0.76，鹿柴 13176/11280 rtf=0.86；整条素材一次合成。
- 云端兜底：模型目录改名后 → 「ZipVoice 模型缺失 missing=[…]」→ 引擎就绪 engine=cloud → 合成 rtf=0.06；目录改回后恢复本地。
- 导入：云端生成的英文 mp3（24 kHz 128 kbps，7 s）经 SAF 导入 → files/voices/mxu4lcjv_Alex.wav 338732 B + .txt + .name；列表显示「Alex · 导入的克隆音色」。
- 试听：服务未运行时自动 PREPARE 拉起 → ZipVoice 就绪 voice=Alex → 合成。
- 证据：docs/testing/evidence/2026-12-19/zipvoice/settings_top.png、ref_alex.mp3。

## 4. 补充（2026-12-19 16:18）：英文参考文本失控与闭环验证
- **sherpa-onnx ZipVoice 对英文参考文本会失控**（Mac 复现：Alex 英文参考 + 英文参考文本 → 21 字生成 69.9 s 音频、wall 48 s、RSS 3.3 GB；同一音频 + 中文参考文本 → 6.2 s / 679 MB；目标文本含 AI/VR/TTS 等英文单词 → 正常）。模拟器上表现为试听时进程 rss 飙到 4.3 GB 被 lmkd 杀。处理：引擎在合成前拒绝含英文字母的参考文本（TtsException 说明原因）；回调累计样本数超过「字数×0.4 s + 15 s」即停止并报错；导入时同样校验；导入说明改为要求中文语音 + 中文参考文本。
- 闭环验证（模拟器 6 GB）：run-as 放入 files/voices/xiaoya.wav（云端 alex-joke.wav，8 s 中文）+ xiaoya.txt + xiaoya.name → 语音页列出「小雅 · 导入的克隆音色」→ 点「试听」→ 服务自动拉起、ZipVoice 就绪 voices=5 → cache/preview/voice_zv:xiaoya.wav 3.78 s / 峰值 −1.2 dBFS / RMS −22.3 dBFS，PSS 675 MB → SenseVoice 回识别「晚上好，欢迎来到直播间。今晚我们一起慢慢聊。」一字不差。
- 残留：英文参考音色（Alex）保留在列表里，试听会得到明确报错；可在页面「删除」。

## 5. 真实播讲链路验证与修复（2026-12-19 16:22–16:28，模拟器 6 GB）
- 第一次点「继续」：`合成失败 小池: 参考文本含英文` → 自动回退云端 MOSS-TTSD（rtf 0.06）→ 100 ms 内 ZipVoice 就绪又被云端替换。根因两个：① 自动选音色选到了用户音色列表第一个「Alex」（英文参考文本），本地引擎拒绝合成；② 本地与云端共用一个 `engine` 槽，补货协程加载 ZipVoice 的同时按需合成协程走云端并把它 release 掉（互踩）。
- 修复：`zipInst` / `cloudInst` 各留一个实例互不释放（故障只释放对应实例，`releaseEngineIfIdle` 两者都释放，按需合成取消时两者都 cancel）；`pickVoiceFor` 对本地引擎先用 `ZipVoiceTtsEngine.voiceUsable()`（参考文本非空且无英文字母）过滤；引擎 `synthesize` 指定音色不可用时退到第一个可用音色而不是抛错。
- 顺带修「播完 durationMs 偏短」：原来用估算的 `item.durationMs`，现在 `startSpeech` 记录缓存音频真实时长 `itemAudioMs`，完成统计优先用它。
- 复测（点「开始」）：`引擎就绪 engine=zipvoice voice=小雅 voices=5 loadMs=1716` → 赋得古原草送别 13666 ms / wall 12672 / rtf 0.93 → 夜宿山寺 10012 ms / rtf 0.93，播完 durationMs 与音频一致，PSS 723 MB，无引擎互踩；随后进入方案里的「静享手作」只听音乐段。模拟器 RTF 0.93 是 M4 宿主仿真实跑，不代表 Ace 3。
- 观察（既有行为）：素材池播完一轮后补货先走 LLM 生成（`generate:poetry` 在模拟器上两次网络超时 30 s），库存补不上时下一条只能按需合成，条目间约 10 s 空白；真机上需结合网络与 LLM 时延再看。

## 6. 已知问题 / 待办
- 真机 Ace 3（14.8 GB）：PSS / 温度 / RTF（1/2/4 线程 sweep）、与直播 App 并发（POC-09 记录 `6）；模拟器 3 GB 时合成峰值 RSS 1.4 GB 会被 lmkd 杀，AVD 已调 6 GB。
- 参考音频长度：ZipVoice 建议单说话人 <3 s，导入上限 12 s；参考文本必须与音频严格对齐、且不能含英文字母。
- 英文参考音色（Alex）保留在语音页列表里供删除；自动选色会跳过它。
- 库存补货依赖 LLM，网络超时会拖慢补货，条目间可能出现约 10 s 空白；待真机看网络与 LLM 时延后决定是否加「池子见底先用底乐垫场」。

- 模拟器 3 GB 内存时合成峰值 RSS 1.4 GB 被 lmkd 杀（LOW_MEMORY），已把 AVD 调到 6 GB；真机 Ace 3（14.8 GB）待实测 PSS/温度/RTF（POC-09 记录 §6）。
- 「播完」时长口径已修（16:28）：finishItem 优先用 itemAudioMs（音频真实时长），16:53 验证 播完 durationMs=11243 与合成时长一致。
- 参考音频长度：ZipVoice 建议单说话人 <3 s，导入上限 12 s；参考文本必须与音频严格对齐。
- 真机：1/2/4 线程 RTF / CPU 时间 / PSS / 温度 sweep；与直播 App 并发。

## 7. 真机复核（一加 Ace 3，2026-12-19 17:06–17:21）
- 配置：最新 APK 安装成功；模型 `models/zipvoice-distill-int8` 197 MB 已推送（adb push + chmod a+rX）；测试音色「小雅」用 run-as 写入 `files/voices/`；两把 Key（硅基流动 / 智谱 glm-5.3-flash）通过 Debug 包 adb 入口写入，未在 UI 手输（Wetype 中文模式会吃字母，`MainActivity.applyDebugKeyIntent`）。
- 结果：试听 3.84 s 正常；首页播讲 `引擎就绪 engine=zipvoice voice=小雅`，合成 rtf 1.71 / 1.81（与播放并发），PSS 781 MB；温控采样 ≥2 时补货自动切云端（rtf 0.10–0.15），日志 `引擎就绪 engine=cloud`；温控回到 1 后本地继续。Thermal Status 全程 1，最热温区 54 °C。
- 线程扫描见 POC-09 记录 `5.3：**4 线程最优（RTF 1.27）**，App 默认 4 线程无需改。
- 遗留：直播 App 并发与长跑温控（poc06）；8 线程未测；真机手输 Key 不可靠，正式包需要 UI 外的配 Key 方式（二维码 / 副机遥控），列入待办。

## 8. 录音导入参考音色（2026-12-19 17:23–17:26，模拟器）
- 用户是技术小白，找音频文件再选参考文本门槛高：语音页导入区加「录 12 秒导入」按钮（与「选音频文件」并排）。流程：填名字 + 参考文本 → 点按钮 → `PttRecorder`（VOICE_RECOGNITION 源，最长 12 s）录音，按钮变「停止并导入」，到 12 s 自动停 → 重采样到 24 kHz → `ZipVoiceTtsEngine.saveVoicePcm` 落盘成新音色 → 列表刷新，点「试听」确认。
- 保护：录音 < 0.8 s 不导入；RMS < -50 dBFS 或被系统静音 → 提示「录音几乎无声，没有导入」不落盘；无 RECORD_AUDIO 权限时先弹系统授权。
- 模拟器验证：按钮切换「停止并导入」正常；模拟器麦克风无声 → 提示「录音几乎无声（-80.6 dBFS），没有导入」，`files/voices` 未新增文件。真机实际人声导入待用户下次使用时验证。
- 正式直播请用主播本人授权的声音；导入的参考文本必须是录音里一字不差的原话。

