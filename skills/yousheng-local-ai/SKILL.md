---
name: yousheng-local-ai
description: 有声小筑端侧 AI 的选型结论、实测数据与资源调度：TTS 为什么云端 CosyVoice2（硅基流动）优先 + 本地 ZipVoice / Suxin / Matcha / MOSS 兜底（ADR 0010/0016/0019），ASR 定稿 Paraformer-Small int8（POC-08 真机 CER 0.037）与流式 X-ASR，声音剧本（SoundScript）协议、本地指令引擎 LocalCommandParser、线程/步数/温控退让、限流超时、单调钟故障判定、合成链路复审修复。选模型、换引擎、调线程/步数/温控、改 ASR 或指令解析、写剧本协议、排查补货/前瞻/冷却时读；改 TTS 引擎内部实现、读法规则、版本号或缓存签名读 yousheng-tts-engines。
---
# 端侧 AI：选型结论、ASR、剧本协议与资源调度（有声小筑）

> 本文件只管「选什么、为什么、怎么调度」。各 TTS 引擎的内部实现、读法 / 归一规则、必须 +1 的版本号与缓存签名在 `skills/yousheng-tts-engines`（改 engine/tts 代码前读那份）。两份都按时间顺序往后追加节；新结论写对应 Skill，不写进 AGENTS.md。

按任务找节：
- 选型与为什么云端优先 → 「选型结论」「TTS 定型：ZipVoice-Distill INT8 主引擎」「ZipVoice 真机复核 → 云端优先」「POC-09 轻量本地 TTS 候选」
- ASR 选型与评测口径 → 「ASR 评测口径」「POC-08 真机定稿」「固定本地引擎 Matcha-Baker 与流式 X-ASR 接入生产」
- 声音剧本 / 语音导演 / sherpa-onnx 调用方式 → 同名节
- 语音指令解析 → 「本地指令引擎」
- 线程 / 步数 / 温控 / 限流超时 / 冷却与故障判定 / 补货·前瞻·试听链路 → 「ZipVoice 线程数与步数」「资源调度原则」「限流、超时与边界命令」「故障判定必须用单调钟」「合成链路复审修复」
- 模型内置与首启释放 → 「模型随 APK 内置 + 多音字消歧」
- 已移除引擎（CosyVoice3 / VoiceBag）的历史事实 → 两个「（历史，已移除）」节


## 选型结论（2026-12-19，ADR 0002 / 0004 / 0005 / 0006）
| 用途 | 结论 | 依据 |
|---|---|---|
| 主力 TTS | **内置 CosyVoice3 0.5B 2512 RL**（GGUF，CrispASR C 运行时 MIT + 自写 JNI `native/ys-tts`，`CosyVoiceTtsEngine`） | 用户要求内置、只选一种、不管低端机；Fun-CosyVoice3 权重 Apache-2.0；中文断句/情感表现好；备选 Ming3 via audio.cpp |
| 主力（已配置时） | 云端 TTS `CloudTtsEngine`（OpenAI 兼容 /audio/speech，预设硅基流动 FunAudioLLM/CosyVoice2-0.5B，ADR 0008） | 单请求 RTF≈0.1，多段并行（并发 3）整条 rtf 0.14–0.16；不支持 emotion/instruction；Key 只存设备 Keystore |
| 离线兜底 | 内置 CosyVoice3 | 未配置云端、云端失败（60 s 冷却）或仅内置模式时使用；真机冷态也 RTF 3–7 且两分钟内触温控 |
| 可选（不再主推） | VoiceBag 1.3.0 HTTP API（`VoiceBagHttpTtsEngine`，设置里显式选才用） | 2026-12-19 上午的方案，用户同日改为内置 |
| ASR | **轻量优先，三选一**：SenseVoiceSmall INT8（默认候选）/ X-ASR Zipformer INT8（流式 + 热词）/ Paraformer Small INT8（79 MB） | 家人短指令、普通话标准；同一批 100–200 条真实指令实测后只集成一个（POC-08） |
| ASR 推理 | sherpa-onnx + ONNX Runtime **CPU**、INT8、2 线程起、16 kHz 单声道 | GPU/NPU 留给直播与 TTS |
| 语音指令 | 本地优先指令引擎（规则/词典/同义词/参数提取）+ 云端意图引擎仅处理复杂语义 | ≥90% 高频指令离线；暂停/静音/停止不等大模型 |
| TTS 推理体系 | 优先复用 VoiceBag（AGPL-3.0，家庭自用） | 先用其 127.0.0.1 HTTP API 验证，再把推理桥集成进单 APP |

**不要**再引入 Kokoro 或给内置 CosyVoice3 找「更快版本」（FLOW_STEPS 已是 6、Vulkan 在 Adreno 不可用、MNN 移植 1–2 周且收益不如云端），也不要给 ASR 换模型（FireRedASR2 / Fun-ASR-Nano / Qwen3-ASR / Whisper 均不考虑）。CosyVoice3 真机冷态复核（2026-12-19）：RTF 3–7、75 s 触温控，结论见 docs/testing/云端TTS-接入与去Kokoro记录.md；唯一公开的 Android 实测（Nian27/CosyVoice3-MNN，8 Elite）热态 RTF 0.79–0.96、PSS 2.25 GB，并记录 CrispASR Vulkan 在 Adreno 上 DeviceLost/FP16 噪声，所以本项目 **CPU 推理、不开 --vulkan**。

## （历史，已移除）CosyVoice3 内置链路事实（ADR 0006，docs/testing/CosyVoice3-内置TTS接入记录.md；结论对任何 C 运行时 + JNI 方案仍有参考价值）
- 模型 `models/cosyvoice3/`（HF cstr/cosyvoice3-0.5b-2512-GGUF）：`cosyvoice3-llm-rl-q4_k.gguf` 384 MB + `cosyvoice3-flow-q8_0.gguf` 361 MB + `cosyvoice3-hift-f16.gguf` 42 MB + `cosyvoice3-voices.gguf` 0.7 MB；运行时按 LLM 同目录自动找 flow（f16 / q8_0）、hift、voices；s3tok/campplus 仅 WAV 克隆需要（省 475 MiB 不装）。环境变量 COSYVOICE3_FLOW_PATH/HIFT_PATH/VOICES_PATH/CAMPPLUS_PATH 可覆盖。
- 构建：`scripts/build-native.sh`（FORCE=1 重编 CrispASR：NDK 27、API 31、GGML_VULKAN=OFF、CRISPASR_AMR=OFF、OPUS_FETCH=ON，约 10 分钟）；产物 libcrispasr.so 23 MB + libggml* + libomp + libys_tts.so 进 `app/src/main/jniLibs/arm64-v8a/`。
- C API（`include/crispasr_session.h` / `crispasr.h`）：open(model_path, threads) / set_voice(path|音色库名, ref_text?) / set_target_language / set_tts_seed / set_max_new_tokens / output_sample_rate / last_synth_error / synthesize(text, &n) → float32 24 kHz（需 crispasr_pcm_free）/ synthesize_streaming(cb) / close。**CosyVoice3 不支持 set_instruct**（只对 qwen3_tts/omnivoice 生效）；`CRISPASR_COSYVOICE3_FLOW_STEPS` 默认 10，文档实测 6 为甜点（引擎已设 6）。
- 预烘焙音色库 8 个：zero_shot（中文女「沅君」）、fleurs-zh（中文女「清越」）、fleurs-en/ja/de/fr/es/ko；中文只有 2 个女声，更多中文音色用 `native/CrispASR/models/convert-cosyvoice3-voices-to-gguf.py` 离线烘焙进 voices.gguf（pivot-tts-clone）。
- 运行时**无文本正则化**：`engine/tts/TtsTextNormalizer.forTts` 先把数字（分级/年份逐位/长号逐位/小数/百分比/时间/范围）、单位（km/kg/g/ml/L/mm/cm/m/°C）、符号（& × ÷ = → ~）写成汉字；英文原样交给多语模型。
- 引擎行为：Mutex 串行；文本按终止标点/逗号切块（≤120 字）逐块合成，块间 120 ms 静音；float→int16 乘 0.891 留 1 dB 余量；cancel 用 AtomicBoolean；release 不阻塞（后台线程等锁 close）。播放服务 ensureEngine（ADR 0008）：pref voicebag 只用 VoiceBag；cloud 只用云端；cosyvoice 只用内置；auto = 已配置云端则云端优先，否则内置 CosyVoice3，内置缺模型/加载失败/合成故障冷却 5 分钟/机身 Status≥3 时回退云端，云端失败 60 s 冷却并回退内置。云端引擎在 synthesizeWith 里多段并行（并发 3）后按序拼接；内置保持顺序以维持流水线起播。音色同步 `syncCosyVoices` 写 voice_profiles（id 前缀 cv3-）。
- 模拟器数据（YouSheng_Phone，4 线程）：热载 0.46–0.55 s，PSS 0.38 → 1.0–1.14 GB，RTF 3.0–5.7（模拟器不代表手机）。

## 真机数据（一加 Ace 3，2026-12-18，详见 docs/testing/阶段00-真机测试记录.md）
| 模型 | 线程 | 加载 | PSS 净增 | RTF | 备注 |
|---|---|---|---|---|---|
| （历史）Kokoro fp32 | 2 | ~2.0 s | ~530 MB | 1.171 | 2026-12-19 已删除，数据仅存档 |
| SenseVoice int8 | 2 | 1.5 s | — | 0.062 | 6 条口令 CER 0 |

- 回环识别（TTS→ASR）CER 0.000；主观 MOS 待 POC-07 家庭盲听。
- CPU 频率随调度/温控在 1056–2188 MHz 波动，RTF 有噪声，比较时看同一轮 cpuMHz。
- 单次合成 CPU 62→69 ℃、Thermal Status 2；连续合成用 adb `synth_loop`（count/threads/variant）+ SOAK 日志。

## ASR 评测口径（POC-08，已定稿 Paraformer-Small，见下方 2026-12-19 23:08 节）
- 三模型同一批 100–200 条真实指令；记录**指令执行成功率**（不是 CER）、松手到本地执行 P95、PSS、直播同开时温控余量/电池温度。
- 目标：≥99%（安静）/ ≥97%（直播环境）；≤500 ms；待机麦克风占用 0。错别字但匹配到栏目算成功，「不要暂停」执行成暂停算严重错误。
- X-ASR 热词：栏目/音色/音乐/方案名 + 标签动态词典（如「葫说八道」「静享手作」）；Transducer 解码才支持，SenseVoice/Paraformer 走应用层纠错。
- 麦克风冲突 7 项验收见 ADR 0005；不兼容则保留浮窗快捷操作 + 可选局域网副机遥控。

## （历史，已移除）VoiceBag 本地 HTTP API（2026-12-19 读 main 源码核对，未真机验证；用户同日改为内置，App 内已无此引擎）
- 路由：`GET /health` `/status` `/models` `/result/latest`，`GET|POST /infer`，`POST /cancel`；127.0.0.1，端口看 /status；`adb forward tcp:端口 tcp:端口` 可从 Mac 调。
- `/infer` 载荷：`backend` `modelId` `language` `promptLanguage` `text` `referenceAudioPath` `referenceText` `options{}`。
- Ming `options`：`seed` + 互斥控制组 `speed|pitch|volume` / `emotion`(neutral happy sad angry fearful disgusted surprised) / `dialect` / `instruction`(+`use_reference`) / `ip`。**官方音色 `ip` 本身是控制组**，不能与 emotion/instruction/speed 叠加；官方音色的情感用 `ip` 变体（如 `灵晓声_高兴`，93 个）。默认 TTS 任务支持正文内副语言标签 `[Laughter]` `[Sigh]` `[Breathing]` `[Cough]` `[Uhm]` `[Surprise-ah/oh]` `[Dissatisfaction-hnn]` `[Confirmation-en]` `[Question-ei/ah/en/oh/huh]`；IP 任务是否保留标签待测。
- CosyVoice3 `options`：`speed`(0.5–2.0) `top-k` `top-p` `seed` `instruction`；`[breath]` `[laughter]` `<strong>` 是 tokenizer 特殊 token，移植版是否识别待测。
- CosyVoice3/VoxCPM/OmniVoice 需 Android 12+；OmniVoice 需 QNN GPU。

## 声音剧本（SoundScript）与语音导演
- 协议：`{category, voiceProfile, delivery:{emotion,intensity,style,pace}, segments:[{type:"speech",text,emotion?,emphasis?[]},{type:"pause",durationMs},{type:"expression",expression,intensity}]}`，与模型解耦；Adapter 转译，不支持的能力明确降级，**不得把标签读成正文**，不要过度切分语音。精确停顿由音频引擎插入。
- 12 类栏目表演策略见 ADR 0004 / 需求 V1.2 第 12 章；AI 生成内容时同时生成剧本并缓存。
- 缓存键含剧本：sha256(speechText + soundScript + engineId + modelVersion + speakerId + rate + pitch + style + pronunciationVersion + format)。

## 调用方式（探针实现）
- `probe/tts/KokoroTtsEngine(context)`：历史探针页，模型已删除（显示缺失）；**任何引擎调用都必须在 IO 线程**（主线程调用曾导致 ANR，主线程网络调用会被 NetworkOnMainThreadException 静默吞掉）。
- `probe/asr/SenseVoiceAsrEngine`：`recognizeFile` 返回文本 + lang/emotion/event；会自动补句号，比对 CER 用 `TextMetrics`。
- 模型目录：`/sdcard/Android/data/<pkg>/files/models/`，`ModelStore` 以 `listFiles().isNotEmpty()` 判定可用；push 后必须 `chmod -R a+rX`。

## 本地指令引擎（LocalCommandParser，2026-12-19，详见 docs/testing/阶段04-实现记录.md）
- `engine/command/LocalCommandParser.parse(text, source)` 返回 `Outcome(commands, needsConfirm, message, confidence)`；规则顺序：否定形式 → 播放控制 → 时长 → 音量 → 刷新/原创比例 → 插播/比重 → 栏目名/方案名单独出现 → 手作阶段 → 救场 → 方案 → 音色；多分句可组合动作合成一条 `PLAN_PATCH`（当前条结束后），控制类多句（「换话题，音乐小一点」）各句按顺序立即执行（commands 多条，NOW）。
- 词典来自 `SeedData.plans`（方案别名）与 `SeedData.categories`（栏目别名，如「葫芦知识」→ gourd-craft；「葫说八道」靠编辑距离容错匹配）；加新方案/栏目别名改 `Lexicon.builtin()`。
- 验收口径：指令执行成功率 = 动作一致且无需确认 / 总数，目标 ≥97%；`app/src/test/resources/poc08/command-set.json`（随仓库入库，测试从 classpath 读，新克隆可跑）129 条文本级预演 **100%**（`CommandSetBenchmarkTest`，JVM，178 µs/条）；机器口播 wav 由 `scripts/poc08-make-wavs.sh` 生成到 models/downloads/poc08，探针 ASR 页「POC-08 三模型对比」逐模型跑；真人口令 100–200 条待主播实录。
- 分发统一走 `PlaybackLink.dispatch(Command)`，结果经 `PlaybackLink.results` 回 UI；否定句误执行视为严重错误，因此否定形式规则必须先于肯定形式。
- 相对音量下限与金标（2026-12-25）：「音乐/人声小一点」（delta<0）最低只调到 10% 并在提示里说明「要静音请说音量调到 0」（显式「调到 0」仍允许），防连说几次把底乐降到无声；「不要暂停 / 别停」是明确金标 `RESUME(conf=0.8)`（command-set.json c026–c029 与单测锁定，勿改成确认）；「换个主题讲点 X」在 X 不是栏目时传 `REFRESH mode=theme theme=X`（不带 categoryId，由 `refreshContent` 回退当前段栏目生成，`ContentGenerator` 已把 `req.theme` 写进 system prompt）；词表每次执行前 `loadLexicon(db)` 刷新，首页 `CommandCard`（多命令在单协程内按序串行 `PlaybackLink.send`）与 debug `debugCommand` 均已接入。
- 屏蔽 ≠ 软删、`PREEMPTED` 不算不爱听（2026-12-25）：`MaterialRepository.block` 只写 `blocked_materials`（不再 softDelete / 删 FTS），卡片留在正常列表带「已屏蔽」标签与「解除屏蔽」；`PlaybackService` 候选池 / 插播 / 救场 / 按分钟选条都按 `blockedMaterialDao().ids()` 排除屏蔽项，`unblock` 兼容恢复旧版已软删行、`restore` 清屏蔽记录、`hardDelete` 清屏蔽行，`AppGraph` 启动 `normalizeLegacyBlocked()` 迁移旧行。`Daos.repeatedlySkipped` 与 `categorySkipStats` 只统计 `USER_NEXT`（`PREEMPTED` 被插播/点播打断只展示原因、不拉低素材偏好）。
- 选条与回执闭环（2026-12-25）：点播 / 插播 / 救场统一过滤 `deletedAt == null` + 未屏蔽 + `reviewStatus == APPROVED`（或 pinned）+ 非简注（简注仅在无非简注库存时兜底），无内置 `jokes` 等栏目时笑话/谜语指令回退真实栏目名关键词或 `pickRescueMaterials`；`AFTER_ITEM` 排队命令由 `PlaybackService.finishItem` 调 `dispatcher.onItemBoundary()` 并对每条结果调 `PlaybackLink.emitResult`（只写 `PlaybackLink.results` 走 snackbar，不写 logcat）；`PlaybackLink.dispatch/send/dispatchBlocking` 的 `quiet=true` 供不弹全局提示的调用方使用，`dispatcher` 未 attach 时 `dispatch` 自动转 `send` 拉起服务，绝不返回 null 冒充执行；首页「换主题」胶囊必须传真实 `categoryId + theme`（栏目名），不能只传 `mode=theme` 变成换一批。

## 资源调度原则（需求硬约束）
直播期间直播流畅与音频优先：推理任务排队、限制线程 ≤4、看 `SystemMonitor.headroomC`/`thermalStatus` 退让（thermal ≥ MODERATE 暂停补货）；TTS 采取「提前合成 + 播放队列」抵消 RTF；语音控制期间暂缓新的合成；ASR 直播前预加载、结束后释放。

## 2026-12-19 CosyVoice3 真机复核补充（Ace 3）
- ggml 必须带 `-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+i8mm`（scripts/build-native.sh 已加）；验证：`llvm-objdump -d libggml-cpu.so | grep -cE "\b(smmla|sdot|udot)\b"` 应 > 0。引擎启动时检查 /proc/cpuinfo 的 `i8mm` + `asimddp`，缺则不可用。
- 合成线程绑大核（JNI pin_to_big_cores），Ace 3 绑到 5 核；合成后恢复亲和。
- 真机热态（Thermal Status 3，skin 44–50 °C）RTF 7.7、PSS 1.0–1.2 GB、首段 20 多秒起播；冷态数据待补（见 docs/testing/CosyVoice3-内置TTS接入记录.md 第 6 节）。ColorOS skin 43 °C 就报 SEVERE，边充电边用会一直在 3。
- 温控退让：预合成 ≥ MODERATE 暂停；按需合成 ≥ SEVERE 回退云端 TTS（已配置时），降温后自动换回内置。
- 云端 WAV 读取：服务商流式写出的 wav 长度字段可能是 0xFFFFFFFF，读取器必须按实际文件长度截断（WavIo.read / CloudTtsEngine.WavHeader.read 已修）。
- 云端 API 事实（2026-12-19）：硅基流动 `GET /v1/audio/voice/list` 取克隆音色 uri（`speech:...`）；预设音色 8 个 alex/anna/bella/benjamin/charles/claire/david/diana；MOSS-TTSD id 为 `fnlp/MOSS-TTSD-v0.5`、音色名未核实；429 为 TPM 限制；智谱 TTS 模型名 `glm-tts`。

## 2026-12-19 POC-09 轻量本地 TTS 候选（探针已接入；Suxin-Light 后由另一会话接入为第二本地引擎，Suxin 词典细节见 skills/yousheng-tts-engines「Suxin-Light 合并补充词典与文本归一边界」节）
- 记录与数据：docs/testing/POC-09-轻量TTS复评记录.md；盲听 docs/testing/poc09-盲听.html / 评分表。Mac M4 实测：Matcha-Baker rtf 0.018–0.024 / 323 MB、Suxin-Light 0.007–0.015 / 257 MB、Pocket 中文拼音 0.086–0.102 / 615 MB（CC-BY-NC）、ZipVoice distill int8 0.40–0.95 / ~650 MB。当前口径：云端优先不变；若本地引擎回归，首选 Matcha（Apache-2.0，sherpa-onnx AAR 直接可用，前端自带 jieba+lexicon）。
- 探针：`probe/tts/Poc09TtsEngine.kt`（更多→阶段 00 探针→TTS），模型 `models/downloads/poc09/{matcha-icefall-zh-baker, sherpa-onnx-zipvoice-distill-int8-zh-en-emilia}` + 声码器 `vocos-22khz-univ.onnx`（Matcha）/ `vocos_24khz.onnx`（ZipVoice，必须 24k 版）；Matcha 配置 `OfflineTtsMatchaModelConfig(acousticModel, vocoder, lexicon, tokens, dataDir, dictDir)` + `ruleFsts="phone.fst,date.fst,number.fst"`；ZipVoice 配置 `OfflineTtsZipVoiceModelConfig(tokens, encoder, decoder, vocoder, lexicon)`，克隆用 `GenerationConfig().apply{ referenceAudio / referenceSampleRate / referenceText / numSteps / speed }` + `generateWithConfigAndCallback`。
- **sherpa-onnx ≥1.12.30 Kotlin 回调语义：lambda `(FloatArray) -> Int` 返回 0 = 停止、1 = 继续**（与旧 C API「1 = 停止」相反，源码 offline-tts-matcha-impl.h `should_continue = callback(...)`）。写错会只合成第一句且无任何报错。取消写法：`{ _ -> if (cancelRequested) 0 else 1 }`。
- Suxin-Light 若要上手机：sherpa-onnx 自带前端不兼容（mixed 音素 + pypinyin INITIALS/FINALS_TONE3 前端，PAD 仅在音节/词末），需 onnxruntime-android + Kotlin 移植前端；Mac 上仅能用其 Python 包。

## 2026-12-19 TTS 定型：ZipVoice-Distill INT8 主引擎（ADR 0010，已接入 App）
- 结论：云端唯一（ADR 0009）当天即被取代。用户盲听认可 ZipVoice-Distill INT8（雷军克隆），要求押注它、不得改步数/精度；Pocket 仅备用，Suxin/Matcha/Kokoro/CosyVoice3 停止投入。架构 = 本地 ZipVoice 主 + 云端 CosyVoice2 兜底（本地失败 / 模型缺失 / 温控 ≥ MODERATE 且云端已配置）+ 底乐垫场；`Settings.ttsEngine = auto|zipvoice|cloud`。
- App 代码：`engine/tts/ZipVoiceTtsEngine.kt`（模型 `models/zipvoice-distill-int8`：encoder.int8 5.6 MB + decoder.int8 124.7 MB + vocos_24khz 54 MB + lexicon + tokens + espeak-ng-data；`OfflineTtsZipVoiceModelConfig(tokens, encoder, decoder, vocoder, dataDir, lexicon)`，provider cpu，maxNumSentences=1；dataDir 在 sherpa ≥2.0 已被忽略并告警，可留空）；克隆音色 = `files/voices/<id>.wav|.txt|.name`（PcmDecoder 解 mp3/m4a → 24 kHz 单声道，≤12 s），测试参考来自模型包 `test_wavs/prompt.txt`（id `zv:test-*`）。
- 服务侧事实：参考音频每次 `synthesize` 重新编码（Ace 3 估约 1 s），所以 `PlaybackService.mergeForLocal` 把同角色相邻段合并成一次合成；本地串行、云端 3 路并行；`engineMutex` 防止试听 + 预加载并发加载两份模型（曾 1.1 GB 被模拟器 lmkd 杀）；`ACTION_PREPARE` 只预加载不开会话。
- 模拟器数据（M4 宿主实跑）：就绪 1.8–2.9 s，整条素材 rtf 0.76–0.86；3 GB AVD 合成峰值 RSS 1.4 GB 会被杀 → AVD 已调 6 GB。真机数据待补（POC-09 记录 `6）。
- **英文参考文本会失控**（2026-12-19 Mac 复现：生成 70 s / 3.3 GB；中文参考正常；目标文本含英文单词正常）：参考音频与参考文本都用中文；引擎已在校验层拒绝（合成前 + 导入时）并加输出时长保险。
- sherpa-onnx 2.0.4 回调：`generateWithConfigAndCallback(text, gc) { _ -> if (cancel) 0 else 1 }`，返回 0 停止、1 继续。

## 2026-12-19 22:10 ZipVoice 真机复核 → 云端优先（ADR 0010 修订，详见 docs/testing/阶段00-真机测试记录.md「ZipVoice 真机复核」）
- Ace 3（8 Gen 2）本地 ZipVoice int8 4 线程 4 步：12–17 s 诗词 RTF 1.56 → 2.50（温控 1→3 被压频），PSS 198 → 750 MB，温控 2 分钟内 0→3；**不能做直播主引擎**。云端 CosyVoice2 同机同时段 RTF 0.10–0.27、输出 24 kHz。
- 用户听感：坏克隆「小雅」整段电磁音（参考音频是带 12 kHz 哨音的 POC-07 试听样本，零样本克隆连哨音一起复刻）；模型自带示例参考合成干净但 int8 + Vocos 仍有轻微底噪。SenseVoice 回环证明不是乱码。
- 现行策略：`ttsEngine=auto` = 音色家族优先（云端音色先云端、本地克隆先本地），无固定音色时云端优先（已配 Key）；本地只在没 Key / 云端失败冷却 / 「只用本地」时用。双人对话第二音色跨家族时各段用各自引擎。
- 参考音频卫生：导入/借声音链路用 `PcmDecoder.resample`（512 相位 × 63 阶汉明窗 sinc，阻带 > 50 dB）；参考必须干净（无哨音、无 ffmpeg 流式头、峰 ≤ -3 dB）；最省事来源是音色页「借云端预设声音」（云端念 REFERENCE_SCRIPT → 导入）。
- 真机无线 adb 只有 mDNS serial（含空格括号），脚本用 ANDROID_SERIAL；UI 自动化用 /tmp/ysphone.mjs（uiautomator dump 解析 + tapLabel）。

## 2026-12-19 23:08 POC-08 真机定稿 → 生产 ASR = Paraformer-Small int8（ADR 0005 修订）
- 数据（一加 Ace 3，2 线程，135 条指令）：Paraformer-Small 行为正确 114/135、文本精确 112/135、CER 0.037、40 ms/句、加载后 PSS 366–394 MB；SenseVoice 114 / 104 / 0.066 / 67–107 ms / 534–565 MB；X-ASR-480ms 热词关→开 98→102 / 85→91 / 0.094→0.083 / 233–277 ms。
- 代码：`engine/asr/AsrEngine.kt` = 接口 + `OfflineAsrEngine(context, label, config 工厂, numThreads)` + `ParaformerAsrEngine`（主，`ModelStore.paraformerConfig`）/ `SenseVoiceAsrEngine`（回退）；`AppGraph.asr` 按 `ModelStore.paraformerStatus(appCtx).ready` 选择。探针里另有独立的 `probe/asr/SenseVoiceAsrEngine`（open，带 SystemMonitor 的 LoadResult/AsrResult）与 `ParaformerAsrEngine`/`XAsrEngine`，两者不要混用。
- X-ASR 不采用：热词必须 `modified_beam_search` + `modelingUnit="cjkchar"`（否则 native exit(-1)）；流式 Transducer 只能在 `isReady` 后 `decode`，结尾要补 1 s 静音；热词对栏目名无效（词表缺字「堂」）。
- 解析器：`LocalCommandParser.normalize` 现在去首尾标点（SenseVoice 每句带「。」曾让整句 matches 规则失配，90→114）。探针评分口径改为「行为正确」（CONFIRM / NONE / MULTI 元期望按语义判定）。
- 剩余差距在解析器（阶段 04 待修）：「换成<栏目/方案名>」被当音色名 SET_VOICE；「少讲…多讲…」丢分句；控制类多句只执行第一句；屏蔽句部分措辞落到「没有做任何更改」。

## 模型随 APK 内置 + 多音字消歧（2026-12-20，ADR 0016 / 0015）

- release 包默认带 `app/bundled-models/models/`（`scripts/bundle-models.sh` 从 models/ 用 APFS clonefile 克隆并校验 SHA256；ZipVoice 197 MB + Paraformer 79 MB = 373 个文件；SenseVoice 不打包）。`BundledModels.ensure()` 首启只复制缺失或大小不符的文件（`.part` → rename），幂等，失败下次重试；语音控制页显示「内置模型释放中 N%」/「本地模型就绪（安装包内置）」。debug 默认不带模型（`-PysBundleModels=true` 强制），所以 debug 包在模拟器上仍要 adb push 模型或走应用内 zip 导入。
- 多音字：`PolyphoneFixer.apply(text, enabled, userRules)` 用户规则先执行（可覆盖内置），内置约 205 条词级同音替换（已排除撞子串的 论语/可汗/的士/的确/着想/补给/还原）+ 副词「地」→「的」（ABAB / AA / 白名单）+ 「V得补」→「V的补」。日志 `YS/TTS 多音字消歧：before → after`。要加词先想子串冲突（如「可汗」会撞「可汗水」）。
- AI 生成默认直接入库（`aiAutoReview` 默认 true）；关掉后进「待审核」。

## ZipVoice 线程数与步数（2026-12-20，一加 Ace 3 实测）

- 线程不是越多越快：2/4/6/8 线程 RTF 1.69 / 1.23–1.40 / 1.50 / 1.98（8 Gen 2 只有 1 大 3 中核能用，小核拖后腿），默认 4 是最优；`Settings.zipThreads` 可调，改了要重载引擎（构造时固定）。
- 步数是真正的速度杠杆：2 步 0.75 倍实时、4 步 1.23、8 步 2.75；2 步回环 CER 与 4 步相同（0.065），自然度需人耳判断；`Settings.zipSteps` 默认 3（2 步 0.75 倍实时、3 步约 0.9–1.0 倍实时、4 步 1.2–1.4；12-20 晚用户要求 2→3，语音控制页标「3 步 · 均衡（默认）」）。
- 测基准用探针 TTS 页（线程芯片 1/2/4/6/8、步数 2/4/8、46 字固定文本），换线程后要「释放 → 加载」才会生效（加载按钮只在换模型时重新启用）。
- TTS 里的「呲啦」是 ZipVoice int8 合成信号内部毛刺（audio_flinger 我方 track Underruns=0，跳变成簇远离静音边界），别去改播放管线；根治走云端。

## 限流、超时与边界命令（2026-12-22 第八轮审计）
- LlmClient：HTTP 429 / 503 带 `Retry-After`（整数秒或 RFC 1123 日期）时按它等待（封顶 60 s），否则才指数退避；失败文案带「（服务商要求 N s 后再试）」。AI 设置「超时」= 两段数据之间的最长等待（`stallMsFor`，夹到 30–300 s），连接超时 = min(20 s, 超时)。
- Room v9：play_events(type)、sessions(startedAt)、materials(reviewStatus,deletedAt) 三个索引由 MIGRATION_8_9 建；旧备份恢复走迁移链。

## 固定本地引擎 Matcha-Baker 与流式 X-ASR 接入生产（2026-12-22）

- `FixedLocalEngines`（engine/tts）统一登记两个固定音色本地引擎：Suxin-Light（id `suxin-light`，音色 `sx:light`「苏心·轻量」）与 Matcha-Baker（id `matcha-baker`，音色 `mt:baker`「抹茶·女声」，固定中文女声，不做克隆，模拟器 rtf 0.05）；`syncAll` 在启动/音色页同步音色表行。`Settings.ttsEngine` 新增 `matcha-baker`；auto 本地顺序 ZipVoice → Matcha → Suxin；固定引擎时 `voiceFor` 把主音色换成它的固定音色（日志「音色与引擎不匹配，已换用 …」），试听（`previewVoice`）同样按 `FixedLocalEngines.spec(settings.ttsEngine)?.voiceId` 取音色。
- 引擎的冷却/释放/重载与 ZipVoice、Suxin 同一套（`matchaCooldownUntil`、`reloadZipIfIdle`/`releaseEngineIfIdle` 带三实例）；模型缺失时引擎初始化失败 → 冷却 + 底乐垫场，与其它本地引擎一致。
- ASR：`XAsrEngine`（流式 Zipformer，`Settings.asrModel = auto|paraformer|sensevoice|x-asr`），X-ASR 需先「预加载」（模拟器 loadMs≈5 s）；缺失时按住说话回退 Paraformer/SenseVoice。默认仍 auto（Paraformer 优先）。
- 下载：`DownloadMirrors` 新增魔搭直连（不经 GitHub，`ModelDownloadCatalog` 按包登记直链）与用户自填镜像前缀（`Settings.mirrorCustom`）；模拟器实测魔搭直连 14.2 MB/s 排第一（开发机走代理，不代表国内裸网），应用内测速自动选最快、失败换源、跨源续传。记录见 docs/testing/模型镜像测速与可用性核验-2026-12-22.md。

## 故障判定必须用单调钟（第十一轮，2026-12-22）

- 四个 TTS 引擎的 @lastFaultAt@（ZipVoice / Suxin / Matcha / Cloud）与 @PlaybackService.synthesizeMaterial / synthesizeWith@ 的 @t0@ 都是 @SystemClock.elapsedRealtime()@（服务里是 @nowMs()@）。此前是 @System.currentTimeMillis()@：系统时间回拨后 @lastFaultAt >= t0@ 永不成立，故障引擎不进冷却每条都撞失败；时间往前跳则所有引擎瞬间「故障」全部进冷却。
- 冷却、节流、空闲释放、云端冷却、遥控请求头 deadline、@AiJobRunner@ 都已经是单调钟；新增任何「过了多久」判断一律用单调钟，墙上钟只用于给人看的时间和落库时间戳。
- 落库的播放/调用时间戳仍是墙上钟，但读的地方要 @coerceAtLeast(0L)@（冷却、「N 天内播过」、历史时长），启动清理以最近一条播放事件为基准而不是当前时间。
- @AiCallLog.at@ 记完成时刻（不是请求开始时刻），否则跨零点的大稿算进昨天。
- 「今日已用 token」「今日主题日期」用 @core/data/DayFlow.dayStartFlow()@：页面停过午夜会刷新；以前只发一次。

## 合成链路复审修复（2026-12-23，报告 docs/testing/TTS合成链路复审-2026-12-23.md，修复记录 TTS合成链路复审-修复记录-2026-12-23.md）
编号对应复审报告：H = 高、M = 中、L = 中低。只读复审的方法：四路子代理按「调度 / 缓存 / 文本 / 引擎」分头读码，主 Agent 逐条读码核实后再做模拟器实验复现，不复现的不写进结论。
- 试听（H1/H2/M7）：`previewVoice` 不再在指令锁里同步等合成。命令立即返回 QUEUED「正在准备试听」，`previewVoiceNow` 在服务协程里合成，合成成功后才暂停播讲；`previewGen` 每点一次 +1，旧代次的结果直接丢弃；`pauseRequests` 记用户按的暂停次数，试听结束只恢复「自己按下的那次暂停且计数没变」的情况（用户在试听期间按过暂停就不恢复）；起手 `preemptBackgroundForPreview()` 让后台合成按 PREEMPTED 收场（不进冷却、不掐正在等的按需合成）。素材试听先查缓存、登记 synthesizing。实测：播讲中试听 + 4 s 后发「暂停」，暂停指令立即执行（此前要等试听合成完，实测等过 51 s），试听 `pausedPlayback=false`、播完不恢复。
- 音色禁用与下标（H3/H4）：`VoiceProfile.userDisabled`（Room v12，迁移把旧行 disabled=1 的一律先当用户禁用）；`ZipVoiceProfiles.sync` 用 `disabledAfterSync(userDisabled, broken)`；`voiceFor` 对所有引擎按 id 重对下标，合成前 `refreshVoices()` 重扫 files/voices；MOSS 音色下标越界抛 TtsException，不静默换首音色。
- 缓存可见性（H5/M3/M13/L3）：`audioRowsFor` 不看引擎冷却、按引擎优先级排序（`rowsPlayableBy`）；首选引擎冷却时回退引擎合成的行照播，恢复后按 needsResynth 重合成换回；第二音色引擎不可用按「无第二音色」降级，签名与合成侧一致；云端音色被服务商删掉时连带清行；文件不在 / 音色禁用的行顺手删。`findCached` 只读这条素材的行。
- 失败分级（H8）：`isContentError`（合成结果为空 / 空文本 / 没有可合成的文本 / MOSS 没有生成任何音频帧…）→ 所有引擎都读不出来时直接跳过并记 `SkipReason.UNREADABLE`，不垫场、不记跳过率，本场 `contentFailed` 不再重试。纯英文引号对白此前 = 底乐 1 分钟 + 记一次跳过。
- 异常兜底（H6/H7/M9/M10/M11/M12/M14/M2）：补货循环体抽 `replenishOnce` 并兜异常（此前一次意外异常让补货永久停摆）；按需合成 catch 后走失败分支（此前占位停在「合成中…」）；`WavIo.read` 纳入 try、写盘临时文件名带 nanoTime；等在途上限 90 s → 10 分钟；ZipVoice 加载失败进冷却；MOSS 取消改代次；`CloudTtsEngine` 不再被按需合成 / 停止掐断（结果照样进缓存、断开也计费）、.part 失败即删、下载上限 256 MB、cloneVoice 响应不截到 400 字；`InflightGuard.quiesce(onStuck)` 到点仍在途不 free，交给后台线程等它退出（最多 10 分钟）。
- AudioPost v3（M8）：`voicedFrames` 先低通（3.3 kHz，汉明窗 sinc）再降到 8 kHz、40 ms 窗、lag = fs/400..fs/70。旧公式 `len * 70 / (sampleRate / step)` 实际测的是 1–2 kHz：轻声句尾几乎认不出（响帧判有声 3%），门限附近的噪声约 1/4 被当成语音抬起来。离线对比 6 条真机合成，与「低通后全速率算」的参考一致 99.2–99.9%。改它必须 VERSION +1（整库作废一次；本次 201 → 301）。
- 文本（L6/L7/L9）：`SpokenText.VERSION = 1` 进缓存签名；`a/b` 只在 a<b 且 b<1000 时读分数，四位数 / 四位数按年份区间逐位读「到」；ABBR 表外英文 ≤8 字母逐字母读（上限原为 4，`"hello"` 这类会整词丢掉后合成出空音频）；`MossTextSplitter` 单块也走 prepare；`ContentGenerator` 时长按实际会朗读的文本估。
- 签名 v4（M5/M6）：带云端合成语速（云端音色才生效）、ZipVoice 步数（ZipVoice 音色才生效）、`SpokenText.VERSION`；文本渲染与签名用同一拍设置快照。
- 验证时新发现并修掉：停止播讲后，补货循环里已经排在 `localSynth` 锁后面的那条，在锁放开时接着合成——`live()` 为假让每个引擎瞬间失败，却把 Matcha / MOSS / Suxin 逐个加载起来（约 6 s、MOSS 约 1.5 GB）。`synthesizeMaterial` 每个引擎前先判 `onDemand + bgDemand == 0 || (session == null && !previewing && !preSynthing)`，修后停止 → 在途合成跑完 0.2 s 后「播讲已停，服务退出」。
- 验证口径与坑：脚本试听现在立即返回 QUEUED，验证要看 `YS/PREVIEW … rtf=… pausedPlayback=…`；模拟器上边跑合成边轮询 dumpsys 会把 ZipVoice 拖慢数倍（rtf 1.0 → 3.6），计时实验不要并发 dumpsys，且 rtf 含等锁时间；冒烟四段脚本与日志在 docs/testing/evidence/2026-12-23/tts-chain-review/（fix-smoke.log、ys-fix-smoke.sh：A 安装与 Room 迁移、B 三路试听、C 清缓存开播 → 前瞻 → 停止 → 服务退出、D 播讲中试听 + 暂停）。
- 仍未做：Ace 3 真机上以上行为都没复测；云端重试 / 不掐断云端请求没有真实 Key 路径的实测（只有单测桩）；声码器（2026-12-24 已改官方流式）与 AudioPost v3 没有人耳盲听。

## 2026-12-24 TTS 剩余工程优化（ADR 0029）
- 固定音色不换声 `Settings.voiceStrict` 默认关（语音设置 → 高级合成选项）：开启后固定音色只走 `voice.engineId`，失败就垫底乐，不换引擎 / 不换声；随机池与 AI 搭配不受影响。
- 冷却分级 45 s → 2 → 5 → 10 min（OOM 5 min 起，成功清零）；时长下界 0.06 s/字 + 300 ms（≥8 字）；非 MOSS 本地引擎疑似偏短（<0.10 s/字 且 ≥12 字）回识别抽查；MOSS 在自动兜底链里排 1–9 字超短句最后；MOSS 可用内存 < 2.2 GB 不加载并退避 60 s；同音字替换只给 ZipVoice，其它引擎只 SpokenText.clean。
- 全量 67 类 367 条 0 失败；真机未复核。细节见 ADR 0029 与 docs/testing/TTS剩余工程优化-实现记录-2026-12-24.md。

## 本地指令：插播语义、CANCEL_INSERT 与 ContentGenerator encodeDefaults（2026-12-25）

- **`INSERT_SEGMENT` 泛救场与点名必须分家**：`LocalCommandParser` 只有泛救场（含「救场/救急/接不住/冷场/缓和」且不含「笑话/段子/谜语/寄语/暖心」）才带 `args["rescue"]="true"`。`CommandDispatcher` 对泛救场允许在笑话无货时用其它可播素材兜底，但回执必须追加「（库里笑话类暂无现货，用其它可播内容救场）」；点名「笑话/冷笑话」无货直接 `FAILED` 并给出去素材页建栏目/AI 写稿的出路，**绝不拿其它主题冒充**。库存不足 n 条时回执明示「已全插，没拿其它主题凑数」。
- **回执按触发时机写准**：`when=now` →「已打断当前条，立即插播」；`applyMode==AFTER_ITEM` 在边界被消费 →「当前条已结束，接下来插播」；其它排队场景 →「已排在当前内容之后插播」。
- **中文数量词**：`insertOrAdjust` 正则用 `(\d+|几)`，「讲几个冷笑话」映射 `count=3`（不是漏匹配掉到泛指令）。
- **撤回闭环（`CANCEL_INSERT`）**：它是内部动作 `CommandAction.CANCEL_INSERT`（在 `CommandDispatcher.internal` 私有集合里，`supported` 白名单已排除）。`INSERT_SEGMENT` 成功后返回 `inverse = Command(CommandAction.CANCEL_INSERT, source, ApplyMode.NOW, mapOf("queueIds" to ...))`，`runNow(CANCEL_INSERT)` 逐个调 `control.removeQueueItem` 只撤未播项：全撤→「已撤回插播（取消 N 条，接着按原编排播）」；部分→「已撤回还没播的 X 条插播；另外 Y 条已开始播或已结束（想跳过当前这条可说「下一条」）」；0→FAILED 提示说「下一条」。`undo(token)` 先查并移除 `afterItem` 里同 id 的未消费命令（返回 APPLIED「已取消排队的…」），不必在 `undoable` 白名单里。
- **ContentGenerator 的 JSON 必须 `encodeDefaults = true`**：否则 `count` 等于默认值（3）时序列化省略该字段，弱模型或 mock 只看 JSON 会漏掉条数按 1 条产出。system prompt 已注入 `req.theme`（`本次指定主题方向：「…」`），换主题链路必须带 `theme`。


### 本地指令解析与阶段偏向补充口径（2026-12-25）
- **`SET_STAGE` 必须在「栏目名单独出现」和 `insertOrAdjust` 之前**：自定义阶段名含栏目词（如阶段「笑话场」含栏目「笑话」）若排在后面会被 `matchTerm` 子串抢先命中栏目，劫持成 `INSERT_SEGMENT categoryId=jokes` 真去播笑话（E2E G3 实抓）。正则：`^(现在|这会儿|接下来|等下|待会儿|马上|先)?(进入|切到|切换到|切换成|换成|转到|回到|返回|开始)($labels)(阶段|环节|模式)?`（带 `^` 但必须吃「现在/先」前缀——既有用例「现在转到开场」靠这个），label 取 **`m.groupValues[3]`**。栏目名单独出现的排除正则：`Regex("(换成|换个|切换|切到|进入|转到|回到|阶段|环节|方案)")`。
- **阶段偏向（ADR 0020 扩展，2026-12-25）**：`SET_STAGE` 只改本场 `pool.preferredCategories`（切阶段先 `pool.copy(preferredCategories=...)` 保证重复切幂等，**不改方案 `segmentsJson`**）；`ProgramScheduler` 在同一次迭代内优先跳向「`preferredCategories` 且段未完成/在窗口内」的段，`StagePreferred(from,to,categoryId)` 记日志，`stageTried` 防来回跳导致 `repeat(n)` 次数耗尽误返 `Done`；偏向段无货按方案正常段继续。回执 `已切到「X」阶段（本场优先播：… / 当前方案没有偏向栏目的段落，选条顺序不变）` 括号包裹子句，无双冒号。
- **「插播两个笑话」与「缺货不冒充」**：`normalize` 把「两」转 `2`，`insertOrAdjust` 正则 `(\d+|几)` 命中 → `INSERT_SEGMENT categoryId='jokes' count='2' applyMode=AFTER_ITEM`。`jokes` 有双保险：栏目自身候选 + `pickTypedRescue('jokes')`（匹配类目名 `笑话|段子|幽默|搞笑|趣闻|一笑`）；只有这些全都无货（如把 `jokes` 全改 `REJECTED` 且无其它同类名栏目）才返回 `FAILED`「…（这次没有拿其它主题冒充）」。注意 **AFTER_ITEM 消费发生在 `advance()`（`PlayAdvanceGuard.selectAndClaim`）里**，其结果打 `I/YS/PLAY: 边界执行指令结果 status=... message=...`（服务内 `RunLog` 直出，最可靠），`YS/DEBUG` 的 `结果 ...` 只打首次 `send` 的 `QUEUED`；慢合成与边界原子消费的实现铁律见 `yousheng-android-audio` 的「推进守卫 PlayAdvanceGuard」小节。

## 默认瘦身包与无模型首启引导（2026-12-25，ADR 0030）
- release 默认 `BUNDLE_MODELS=false`（约 125 MiB，assets/models 为空；`-PysBundleModels=true` 出全量包）。无可用 TTS 时首页 / 语音控制 / 引导完成页挂 `LocalTtsSetupCard`：方式一应用内下载 ZipVoice（约 155 MB，`ModelDownloadManager` 多源测速 + sha256），方式二页内弹 `CloudTtsSheet`。
- 下载完成的收尾在 `ModelDownloadManager.start()`：于应用级协程调 `LocalTtsBootstrap.syncAfterZipInstall()`（ZipVoice READY 发布前）+ `PlaybackLink.refreshTtsEngines()`，并发 `CommandResult("zipvoice-dl-ready", APPLIED, …)`；`voiceAfterZipInstall(cloudConfigured)`：云端已配且 voice_id 是云端音色则保持，否则切本地默认音色（远山 = `ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX + "lei" + "jun-1"`），用户自己的本地克隆不动；`voiceAfterCloudSave` 同理反向；`engineAfterLocalInstall / engineAfterCloudSave` 把 `ttsEngine` 从未设/固定本地改为 auto。**收尾不能放在卡片 `LaunchedEffect` 里**（卡片因「已就绪」卸载会把协程取消）。
- **`ModelDownloadManager.finished: StateFlow<Int>` 是模型就绪 `produceState` 的必带 key**：逐条目下载会先上报 `Progress(READY, len, len)`，`start()` 收尾再写的 `Active` 与之 state/entry 相同，不加终态计数则三处页面停在「未就绪」（E2E run4 实测踩坑）。规则同 ADR 0030：绝不拿 `Active` 当 key（含 lambda）。
- 垫场文案 `PlaybackService.bridgeReason`：任一本地模型就绪或云端已配 → 「<引擎> 模型缺失」；两者都没有 → 「本地模型未安装、云端 TTS 也没配置（下载本地模型或填 Key 后自动恢复）」，首页按 `snap.status` 含「播讲引擎暂不可用」给修复入口。运行中保存云端 Key → `cloudCfg` 收集器 `maybeLeaveTtsFallback` → logcat「播讲声音已就绪，结束底乐垫场恢复播讲」（会连打两条，第二条 voice 已是新音色，无害），服务 pid 不变。
- 模拟器 E2E：`mock-tts.py` 必须带 `YS_TTS_LOG=/tmp/ys-mock-tts.jsonl` 启动才记请求（否则 `log_req` 直接 return），再 `adb -s emulator-5554 reverse tcp:8791 tcp:8791`；记录见 `docs/testing/默认瘦身安装包与无模型引导-2026-12-25.md`。
