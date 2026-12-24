---
name: yousheng-local-ai
ddescription: 有声小筑端侧 AI 的选型结论与实测数据：TTS 云端 CosyVoice2（硅基流动）优先 + 本地 ZipVoice-Distill INT8 / Suxin-Light 兜底（ADR 0010/0016，模型随 APK 内置；云端克隆与本地零样本克隆口径 ADR 0019），CosyVoice3 / Kokoro / VoiceBag 已移除；ASR 定稿 Paraformer-Small int8（POC-08 真机 CER 0.037，ADR 0005）；多音字消歧与补充词典、文本归一、声音剧本协议、sherpa-onnx 调用方式、资源调度与温控退让、本地指令引擎。改 TTS/ASR 引擎、做语音导演/剧本转译、做语音指令解析、选线程或温控退让时读。
---

# 端侧 AI（有声小筑）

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
- 验收口径：指令执行成功率 = 动作一致且无需确认 / 总数，目标 ≥97%；`docs/testing/poc08-指令集.json` 129 条文本级预演 **100%**（`CommandSetBenchmarkTest`，JVM，178 µs/条）；机器口播 wav 由 `scripts/poc08-make-wavs.sh` 生成到 models/downloads/poc08，探针 ASR 页「POC-08 三模型对比」逐模型跑；真人口令 100–200 条待主播实录。
- 分发统一走 `PlaybackLink.dispatch(Command)`，结果经 `PlaybackLink.results` 回 UI；否定句误执行视为严重错误，因此否定形式规则必须先于肯定形式。

## 资源调度原则（需求硬约束）
直播期间直播流畅与音频优先：推理任务排队、限制线程 ≤4、看 `SystemMonitor.headroomC`/`thermalStatus` 退让（thermal ≥ MODERATE 暂停补货）；TTS 采取「提前合成 + 播放队列」抵消 RTF；语音控制期间暂缓新的合成；ASR 直播前预加载、结束后释放。

## 2026-12-19 CosyVoice3 真机复核补充（Ace 3）
- ggml 必须带 `-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+i8mm`（scripts/build-native.sh 已加）；验证：`llvm-objdump -d libggml-cpu.so | grep -cE "\b(smmla|sdot|udot)\b"` 应 > 0。引擎启动时检查 /proc/cpuinfo 的 `i8mm` + `asimddp`，缺则不可用。
- 合成线程绑大核（JNI pin_to_big_cores），Ace 3 绑到 5 核；合成后恢复亲和。
- 真机热态（Thermal Status 3，skin 44–50 °C）RTF 7.7、PSS 1.0–1.2 GB、首段 20 多秒起播；冷态数据待补（见 docs/testing/CosyVoice3-内置TTS接入记录.md 第 6 节）。ColorOS skin 43 °C 就报 SEVERE，边充电边用会一直在 3。
- 温控退让：预合成 ≥ MODERATE 暂停；按需合成 ≥ SEVERE 回退云端 TTS（已配置时），降温后自动换回内置。
- 云端 WAV 读取：服务商流式写出的 wav 长度字段可能是 0xFFFFFFFF，读取器必须按实际文件长度截断（WavIo.read / CloudTtsEngine.WavHeader.read 已修）。
- 云端 API 事实（2026-12-19）：硅基流动 `GET /v1/audio/voice/list` 取克隆音色 uri（`speech:...`）；预设音色 8 个 alex/anna/bella/benjamin/charles/claire/david/diana；MOSS-TTSD id 为 `fnlp/MOSS-TTSD-v0.5`、音色名未核实；429 为 TPM 限制；智谱 TTS 模型名 `glm-tts`。

## 2026-12-19 POC-09 轻量本地 TTS 候选（探针已接入；Suxin-Light 后由另一会话接入为第二本地引擎，见 SuxinLexicon 节）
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

## ZipVoice 词典 G2P、多音字规则版本与轻声结论（2026-12-20，ADR 0017）
- ZipVoice 中文读音**完全靠词典**：`models/zipvoice-distill-int8/lexicon.txt` 68037 条、单字 20924 条且每个单字只有一种读法（干 gàn、地 dì、得 dé、着 zháo、了 le、还 hái、重 zhòng、长 cháng、行 xíng、乐 lè、数 shù、教 jiào、觉 jué、角 jiǎo）；词在词典里用词读法，否则按单字读法拼。所以「晒干了 / 水干了」读 gàn、「慢慢地」读 dì。tokens.txt 360 个单元只是声母/韵母/声调。
- 改读法只能改**送 TTS 的文本**：`PolyphoneFixer` 三层——CONTEXT 正则（干 gān/gàn、地→的、教 jiāo、中 zhòng）→ `BUILTIN_WORDS` 词级同音替换（替换字的单字读法必须等于目标读法）→ 副词「地」→「的」。规则来源：`uv run --with pypinyin python tools/tts-eval/polyphone-gen.py < tools/tts-eval/polyphone-candidates.txt`（只生成词典会读错的），`polyphone-audit.py` 核对；歧义词（背着 / 折了 / 长相 / 干将）刻意不加。
- **规则带版本号 `PolyphoneFixer.VERSION`，改任何规则必须 +1**：播放服务启动时与 `Settings.pronVersion` 不一致就删全部音频缓存重合成（读法替换发生在合成那一刻，旧缓存永远不会变——用户 12-20 听到的「改了没变」就是这个）。
- 生僻字不需要映射表：词典单字覆盖全部测试句（爨/饕餮/耄耋/齉…），`uv run --with sherpa-onnx --with numpy --with soundfile --with pypinyin python tools/tts-eval/rare_chars.py` 回环 PER ≤ 0.06（CER 偏高全是 SenseVoice 写成同音字）。
- 轻声/语气词是本地模型的短板：词典里 的/了/着/吗 都已是轻声（de5/le5…），但 ZipVoice 把「想的」读成二声「得」、语气助词声调不稳——规则救不了模型；云端 CosyVoice2 明显更好，语音控制页默认「自动（云端优先）」。「糟蹋」zāo tà 蹋本来就是四声，不是错误。
- 语音控制页「多音字纠正」卡的试听走正式合成链路，日志 `YS/TTS 多音字消歧：原文 → 替换后`；排查读法先看这行，再看缓存文件时间。

## ZipVoice 线程数与步数（2026-12-20，一加 Ace 3 实测）

- 线程不是越多越快：2/4/6/8 线程 RTF 1.69 / 1.23–1.40 / 1.50 / 1.98（8 Gen 2 只有 1 大 3 中核能用，小核拖后腿），默认 4 是最优；`Settings.zipThreads` 可调，改了要重载引擎（构造时固定）。
- 步数是真正的速度杠杆：2 步 0.75 倍实时、4 步 1.23、8 步 2.75；2 步回环 CER 与 4 步相同（0.065），自然度需人耳判断；`Settings.zipSteps` 默认 3（2 步 0.75 倍实时、3 步约 0.9–1.0 倍实时、4 步 1.2–1.4；12-20 晚用户要求 2→3，语音控制页标「3 步 · 均衡（默认）」）。
- 测基准用探针 TTS 页（线程芯片 1/2/4/6/8、步数 2/4/8、46 字固定文本），换线程后要「释放 → 加载」才会生效（加载按钮只在换模型时重新启用）。
- TTS 里的「呲啦」是 ZipVoice int8 合成信号内部毛刺（audio_flinger 我方 track Underruns=0，跳变成簇远离静音边界），别去改播放管线；根治走云端。

## 响度漂移、参考底噪与后处理（2026-12-20，ADR 0018）
- 真机拉回的合成 WAV 证明「声音越来越远 / 突然变小」是 ZipVoice 输出本身：一句话中间 1–2 s 掉到 −30…−40 dB；段间响度差 15 dB。播放管线无关（audio_flinger Underruns=0）。
- 「第二音色电磁音」= 参考音频底噪被零样本克隆复刻：模型自带示例 leijun-1（远山）参考是现场录音，底噪 −42 dB；温言克隆（云端合成的干净参考）−89 dB。正式播讲用「借云端的声音」做干净克隆；噪声参考的底噪在浊音期间压不掉。
- `AudioPost`（engine/tts/AudioPost.kt）替代峰值归一：门限 + **周期性有声判定**（8 kHz 自相关 70–400 Hz，峰值比 >0.5 且高于底噪 +8 → 语音，只抬不压）→ 短语响度归一 + 慢速自动增益（掉 ≤8 dB 补六成、更多补八成最多 16 dB）→ 扩张器压停顿底噪 → −18 dBFS 归一 → 软限幅。v1 只看电平会把下坠的浊音当停顿压得更小，v2 已修。
- 缓存规则版本 = `PolyphoneFixer.VERSION × 100 + AudioPost.VERSION`（当前 402）；改任何读法规则或后处理参数都要升版本，否则旧缓存继续播旧读法。
- 多音字规则 v4：推倒/打倒/晕倒/倒下… → 岛（三声）。**「得」děi 没有同音字**（词典单字 得=dé、嘚=dē），改走补充词典 `assets/tts/lexicon-extra.txt`（那得/就得/还得/得看/得去… 59 条，`tools/tts-eval/lexicon-extra-gen.py` 生成），`ZipVoiceTtsEngine.mergedLexicon` 首次合并（最长匹配，新词无冲突）。新读法问题先查词典：`grep -n '^词 ' models/zipvoice-distill-int8/lexicon.txt`（格式 `词 声母 韵母`，去 q0 u4、给 g0 ei3）。
- 步数对照（Mac，温言克隆，607 字）：2 步句内漂移 mean 2.5 / max 6.7 dB vs 4 步 1.6 / 4.2，不是「突然变小」主因；默认步数先改 2、12-20 晚最终 3（真机 2 步 0.75 倍实时）。sherpa-onnx 2.0.4 引擎未改，所有处理都在引擎外（文本、词典数据、输出 PCM、拼接静音）。

## 「电流呲啦 / 爆裂音」排查口径（2026-12-20 第二次归因）
- 先分清是播放还是合成：拉 `files/audio/*.wav` 逐样本算相邻样本突变（>0.3 满幅 = 大跳变，脚本思路见 docs/testing/阶段00-真机测试记录.md「电流呲啦第二次归因」）。文件里就有 → 合成；文件干净但听感有 → 再查拼接/输出层（接缝经 6 ms 淡入淡出、audio_flinger 我方 track Underruns）。
- 爆裂密度跟着参考音频走：示例 news-female 参考 84 大跳变/秒、leijun-1 底噪 -42 dB；用它们当主音色/搭档必然带杂音。干净克隆（云端预设念参考句生成）≈0。
- AudioPost v2 只能减不能消（54.7→23.6/秒），declick 再收紧会误伤齿音；要彻底没有走云端。


## 云端音色克隆（2026-12-20，ADR 0019）
- 硅基流动 API（Mac curl + 模拟器真实调用核对，文档站是 Next.js SPA，看 `docs.siliconflow.com/llms.txt` 索引与 `.md` 页）：`POST {base}/uploads/audio/voice` multipart（model / customName / text 必填；file 二进制或 `audio=data:audio/mpeg;base64,…`）→ `{uri: "speech:<customName>:<模型id>:<音色id>"}`；`GET {base}/audio/voice/list` → `{result:[{model, customName, text, uri}]}`（文档写 results，实测键是 result）；`POST {base}/audio/voice/deletions` JSON `{uri}`；合成 `voice = uri`。参考音频 <30 s、建议 8–10 s、单人无底噪，格式 mp3/wav/pcm/opus；text 必须是音频原文。CosyVoice2 与 MOSS-TTSD 都接受上传。
- 代码：`TtsVoice.model`（克隆所属模型，预设/本地为 null）；`CloudTtsEngine.cloneVoice / deleteCustomVoice / wavBytes`；`fetchCustomVoices` 读 `model`；`synthesize` 用 `v.model ?: cfg.model`（MOSS 请求体不带 CosyVoice 的 speed / sample_rate）；`PlaybackService.invalidateCloudVoices()` 置 `cloudVoicesStale`，下次 `cloudEngineLocked` 时释放 cloudInst 重拉；`VoiceProfileViewModel.cloneToCloud / toggleRecord(name, text, cloudModel)`；删除云端克隆 = 先服务商后本地，预设只能禁用。
- 单测：`CloudTtsEngineTest` 用 `com.sun.net.httpserver.HttpServer` 本机桩（respond 回 ByteArray，别把 wav 走字符串），为此 app/build.gradle.kts 开了 `unitTests.isReturnDefaultValues = true`（JUnit 断言顺序是 (message, cond)）。
- 模拟器坑：pm clear 会清掉 /sdcard/Android/data/<pkg>/files/（本地模型要重推 `adb push models/zipvoice-distill-int8 …/files/models/` + chmod -R a+rX）；模拟器没有默认输入法时 `input text` 直接进焦点框、无键盘，`KEYCODE_BACK` 会关掉 ModalBottomSheet；`input text` 不能带逗号（逗号后内容丢），空格写 %s。

## 本地克隆音色的可用性口径（2026-12-22，男声克隆「变女声」事故）

- ZipVoice 零样本克隆有效上限：合成 vs 参考声纹余弦相似度 0.40–0.45（int8 蒸馏版），「像但不像本人」是模型上限。声纹比对用 sherpa-onnx `SpeakerEmbeddingExtractor` + wespeaker_zh_cnceleb_resnet34（>0.7 同一人、<0.3 不同人）；**不要用基频/倒谱/LTAS 判男女**（24 kHz 语音上男女均值只差 6 Hz）。
- 参考文本含任何英文字母即不可用（ZipVoice 中文 G2P 完全靠词典）：用户念了品牌名、「OK」都会触发。`ZipVoiceTtsEngine.voiceProblem(context, id)` 是唯一判定入口（参考音频不存在 / 为空 / 含英文）。
- **禁止静默换声**：`synthesize` 指定音色不可用直接抛 `TtsException`；`PlaybackService.synthesizeWith` 入口拦截、`synthesizeMaterial` 不换引擎、`playItem` 直接停播并写原因（坏音色不会自愈，垫场只会无限循环）；`voiceFor` 家族不符走 `pickVoiceFor` 并在日志写 `actual=`；试听永远忠实于用户点的音色。
- `ZipVoiceProfiles.sync` 返回 `SyncResult(removed, disabled)`：参考音频丢了才删行；参考文本不可用保留行并 `disabled=true`，broken 之外一律 `disabled=false`。播放服务据此清空主/第二音色设置并 `PlaybackLink.emitResult(FAILED)` → 首页粘性红卡（`PlaybackLink.notice`）。
- 音色管理页：停用的克隆显示「需修正 · <原因> — 点「编辑」改成中文参考文本」，「编辑」可点；编辑页与克隆录音入口都当场拦截英文参考文本。
- 排查口径：合成文件名 `_<voiceId>.wav` 只记缓存键，**不代表实际用的音色**；以日志 `引擎就绪 voice=` / `actual=` 与声纹比对为准。

## 文本归一（2026-12-22 第六轮审计）
- ZipVoice / Suxin-Light 的词典里没有数字、字母、百分号：OOV 会被 sherpa 静默吞掉，实测「2024年他50岁，卖25%」读成「年他岁，卖」。所有送本地引擎的文本必须先过 `SpokenText.localize`（在 `ZipVoiceTtsEngine.synthesize` / `SuxinLightTtsEngine.synthesize` 入口），云端引擎只过 `SpokenText.clean`（`PlaybackService.spoken` 里）。
- `clean`：剥 Markdown 标记 / emoji / URL，「——」「…」「-」归中文标点；`localize`：时间、零下温度、百分比、范围、分数、年份与手机号逐位、小数、万/亿进位、ABBR 表（AI/APP/PPT/OK/CV/GDP/UFO…）、≤4 字母逐字母，更长英文词丢弃并 Log.w。
- 验证口径：模拟器合成后拉 WAV 到 Mac 用 SenseVoice 回识别（`uv run --with sherpa-onnx --with numpy --with soundfile`，`OfflineRecognizer.from_sense_voice(..., use_itn=True)`，24k 用 np.interp 重采样到 16k）。改 localize 规则必须补 `SpokenTextTest` 并 `PolyphoneFixer.VERSION` +1（作废旧音频缓存）。
- 正则坑：增补平面 emoji 必须写 `\x{1F000}-\x{1FAFF}`，`\u1F000` 五位写法会变成吃掉数字字母的大区间；JVM 正则没有 `\p{Han}`。

## Suxin-Light 合并补充词典与文本归一边界（2026-12-22 第七轮审计）
- 同一份 `assets/tts/lexicon-extra.txt` 现在也给 Suxin-Light 用：`SuxinLexicon.convert` 把 ZipVoice 格式（零声母留空：「那得 n0 a4 d0 ei3」）转成 Suxin 格式（零声母写 Ø、每字 3 个符号：「那得 n a 4 d ei 3」），`SuxinFrontend.load(dir, extra)` 把它排在模型词典之后，同名后者覆盖；字数与符号数不符的行整条丢弃。改了补充词典不用改版本号（每次加载都重新合并）。
- Suxin 自己也有 normalize（数字→中文），但 SpokenText.localize 仍然先跑：统一口径、两边结果一致。
- SpokenText 第七轮边界：「第二天 / 第二点」的「二」保留 èr（lookbehind 含「第」）；U+2212 / ﹣ / － 统一成「-」再走负号规则（emoji 规则不再吃负号）；带单位/百分号的范围读「到」不读「负」；数字后的 kg/km/cm/mm/ml/GB/MB/KB/g/k/min/h/L/t 读单位；ISO 日期读年月日。
- TimeMention：钟点后的逗号可省（「晚上八点开播」也抹），守卫不成立时整段原样保留；「早上好 / 晚上好」这类问候语先剥掉再判时段。
- 云端音色表：`CloudTtsEngine.fetchCustomVoices` 返回 null 表示「没拉到」，服务沿用库里的克隆音色，绝不能按空表删克隆；合成时 speakerId 不在表里直接报错。

## 限流、超时与边界命令（2026-12-22 第八轮审计）
- LlmClient：HTTP 429 / 503 带 `Retry-After`（整数秒或 RFC 1123 日期）时按它等待（封顶 60 s），否则才指数退避；失败文案带「（服务商要求 N s 后再试）」。AI 设置「超时」= 两段数据之间的最长等待（`stallMsFor`，夹到 30–300 s），连接超时 = min(20 s, 超时)。
- Room v9：play_events(type)、sessions(startedAt)、materials(reviewStatus,deletedAt) 三个索引由 MIGRATION_8_9 建；旧备份恢复走迁移链。

## 音频缓存的查找口径与签名（2026-12-22，第九轮审计）

- 写缓存用的是**引擎解析后的音色**（`synthesizeWith` 里 `voiceFor(it, eng)`：会话音色与引擎家族不符时换成该引擎的音色，例如 晓岚 zv:… + 「只用本地 Suxin-Light」→ 实际写 sx:light）。所有读缓存的地方（findCached / refreshReadyAudio / 库存统计 / 前瞻）必须走 `audioRowsFor(voice)`：先按 `plannedEngineId()` 过滤引擎，`voiceMode == "fixed"` 且同家族时再按音色 id；不要直接 `find(materialId, voiceId)`——此前就是这样永远不命中，前瞻/补货每 30 秒重复合成、云端反复计费。
- Suxin 家族在 `sameFamilyId` 里单独判等（`VoiceCatalog.familyOf` 把 zv/本地/Suxin 归同族，不能拿来判引擎匹配）。
- 缓存签名 `audio_cache.sig`（Room v10）——**2026-12-23 起口径已变，以文末「缓存签名按实际文本与读法规则按签名核对（ADR 0025）」节为准**；旧口径 = sha256(素材原文 + 引擎 + 模型版本 + 音色 + duo + 语速 + 停顿倍率 + polySig + PolyphoneFixer.VERSION + AudioPost.VERSION)；`findCached` 发现 sig 不符就删文件删行并打「缓存签名已变，旧音频作废」。升级前旧行 sig 为空，首次用到会作废重合成一次。
- LRU：`Settings.audioCacheMaxMb`（默认 2 GB，数据管理页可选 1/2/4/8 GB/不限），`trimAudioCache` 按 lastUsedAt 淘汰并保留当前与接下来条目。
- 排查缓存问题的日志：debug 包 `YS/CACHE 缓存未命中 material= voice= mode= engine= planned= allRows=[...]`；修复正确的标志是「开始播讲」前没有「合成完成」且前瞻日志为「接下来几条都已有音频」。

## 固定本地引擎 Matcha-Baker 与流式 X-ASR 接入生产（2026-12-22）

- `FixedLocalEngines`（engine/tts）统一登记两个固定音色本地引擎：Suxin-Light（id `suxin-light`，音色 `sx:light`「苏心·轻量」）与 Matcha-Baker（id `matcha-baker`，音色 `mt:baker`「抹茶·女声」，固定中文女声，不做克隆，模拟器 rtf 0.05）；`syncAll` 在启动/音色页同步音色表行。`Settings.ttsEngine` 新增 `matcha-baker`；auto 本地顺序 ZipVoice → Matcha → Suxin；固定引擎时 `voiceFor` 把主音色换成它的固定音色（日志「音色与引擎不匹配，已换用 …」），试听（`previewVoice`）同样按 `FixedLocalEngines.spec(settings.ttsEngine)?.voiceId` 取音色。
- 引擎的冷却/释放/重载与 ZipVoice、Suxin 同一套（`matchaCooldownUntil`、`reloadZipIfIdle`/`releaseEngineIfIdle` 带三实例）；模型缺失时引擎初始化失败 → 冷却 + 底乐垫场，与其它本地引擎一致。
- ASR：`XAsrEngine`（流式 Zipformer，`Settings.asrModel = auto|paraformer|sensevoice|x-asr`），X-ASR 需先「预加载」（模拟器 loadMs≈5 s）；缺失时按住说话回退 Paraformer/SenseVoice。默认仍 auto（Paraformer 优先）。
- 下载：`DownloadMirrors` 新增魔搭直连（不经 GitHub，`ModelDownloadCatalog` 按包登记直链）与用户自填镜像前缀（`Settings.mirrorCustom`）；模拟器实测魔搭直连 14.2 MB/s 排第一（开发机走代理，不代表国内裸网），应用内测速自动选最快、失败换源、跨源续传。记录见 docs/testing/模型镜像测速与可用性核验-2026-12-22.md。

## MOSS 数字读法 NumberSpeech（2026-12-23）
- 背景：MOSS 官方 Python 管线用 WeTextProcessing 展开数字（注释明说不做语义展开的 `normalize_tts_text` 之外还有 `tn.chinese.normalizer.Normalizer`），而 App 原生 C/Kotlin 管线此前只过 `SpokenText.clean`；官方 `tokenizer.model` BPE 实测把 `1234` 切成 `[▁12,3,4]`、`2024年` 切成 `[▁202,4,年]`、`13812345678` 碎成多位数字片，模型顺着碎片逐位念。
- 落点：`engine/tts/NumberSpeech.kt`（纯 Kotlin 正则规则库，零第三方依赖、无 JNI/FST；不要引入 sherpa-onnx 的 `itn`，那是 ASR 逆归一方向相反）。`MossTtsEngine.synthesize` 在 `MossTextSplitter.split` **之前**调 `NumberSpeech.normalize(text)`（服务层已做 `SpokenText.clean` 与多音字替换，不再走 `SpokenText.localize`）。
- 与 `SpokenText.localize` 的区别：**只展开数字与单位，绝不翻译英文**。拉丁串先放 Vault 占位（中文序号占位符）保护，还原后英文词照原样给多语模型读；整句无汉字但有字母（纯英文句）直接返回 clean 原文（纯英文数字 TN 未做，是已知边界）。`SpokenText.localize` 与 `SpokenText.VERSION` 保持不变，ZipVoice/Suxin 缓存不受波及。
- 覆盖类别：日期（`2024-12-23`/`2024/12/23`/`2月28日`/`2月28天` 防回溯）/年份朝代（公元前、现代年份逐位）/时间（`14:30`→十四点三十分、`13:05` 补零、`25:30` 留给比分）/比分比例分数（`3:2` 三比二、`3/10` 十分之三、四位数比四位数读「到」）/货币（¥$€£ 元美元欧元英镑）/百分比千分比（`+3.2%` 百分之三点二、`-1.5%` 负百分之一点五）/折扣（`95折`→九五折、`8.5折`→八点五折）/温度（`零下` 不叠负号、`℃`/`°`→摄氏度/度）/面积体积速度单位（`km/h`→千米每小时、大小写敏感：`g`→克而 `G/GB`→字母 G、`65W`→六十五瓦而月薪/结尾 `65W` 语境→万）/万+与小数万（`1.2万`→一万二千，`3万~5万元`→三万到五万元）/电话编号（手机、座机、400/800、`120/110` 只在呼叫语境逐位以免「120厘米」误读、123xx/955xx 排除计量单位、身份证 X→叉、IP 逐段逐位、多横线 ISBN 去横线、关键词后编号）/型号（`GPT-4`→GPT四、`XR-2000`→XR杠二零零零）/序号房间（`No.1`→编号一、`1204室` 逐位）/算式（`+` `=`）/「二」在量词前读两。
- 缓存与版本：改 `normalize` 任何规则必须 `NumberSpeech.VERSION` +1；`PlaybackService.cacheSigOf` 只在主/第二音色为 MOSS 时把 zipSteps 槽位换成 `"mnum" + NumberSpeech.VERSION`（非 MOSS 非 ZipVoice 仍为 `"-"`，列表长度不变，不动其它引擎缓存 sha256）。
- 实测验证（2026-12-23，独立 AVD `YsMossNumCheck` / `emulator-5558`，非 Ace 3）：MOSS `moss:Junhao` 合成 4 句 + Mac Paraformer-small 回识别——纯日期时间/折扣/分数/年份两句 CER 0.000；`120厘米` 读「一百二十厘米」（不误触急救逐位）、`1234克` 读「一千二百三十四克」（不逐位）、`3.5%` 读「百分之三点五」、英文 `iPhone`/`SF` 保留英文；试听 rtf 0.69–1.06（首句含模型加载 1.99）。证据 `docs/testing/evidence/2026-12-23/moss-number-speech/`。

## MOSS-TTS-Nano 本地备用引擎接入（2026-12-22）

- 选型：OpenMOSS 官方 `MOSS-TTS-Nano-100M-ONNX` + `MOSS-Audio-Tokenizer-Nano-ONNX`（HF OpenMOSS-Team 仓库；魔搭 OpenMOSS 镜像备用，meta 是旧版哈希不同、不给 alt）。LLM 式自回归语音模型：prefill（提示模板 + 音色提示码 + 文本）→ 逐帧 [采样 16 个码本 → decode_step 推进 KV] → 声码器 decode_full 出 48 kHz。不做克隆、不吃参考音频，18 个内置音色靠提示音频码选人（6 中 5 英 7 日，`assets/tts/moss_voices.json` 由 `tools/tts-eval/moss-asset-gen.py` 从官方 browser_poc_manifest.json 提炼）。
- 代码：`engine/tts/moss/`——`MossTtsEngine`（id `moss-nano`，音色 id `moss:<名>`，默认 `moss:Junhao`，雅名 `MossTtsEngine.PRETTY`）、`MossTokenizer`（纯 Kotlin SentencePiece，`MossTokenizerTest` 用 `tokenizer_golden.json` 对齐官方输出）、`MossTextSplitter`（移植官方 split_voice_clone_text：75 token ≈ 30 s 上限，句 → 子句 → token 预算三级切，相邻句贪心合并）、`MossManifest` / `MossTtsMeta`（张量名，缺失按 12 层规则生成）、`OrtGraphNative` → `libys_ort`（`app/src/main/cpp/moss.c`，KV cache 按索引留在原生侧，只有小张量过 JNI）。
- 接线：`FixedLocalEngines` 多音色化（`Spec.voiceIds` + `voiceNameOf`，`isVoice` 认 `moss:` 前缀），`Settings.ttsEngine` 新增 `moss-nano`，auto 本地顺序 ZipVoice → Matcha → MOSS → Suxin；`PlaybackService` 的冷却/释放/重载/试听与 Matcha 同一套（线程数复用 `zipThreads`）；`VoiceCatalog.syncMoss` 把 18 个音色同步进音色表（模型没装不建行）；首页/语音控制/音色页/选声音表都有「只用本地 MOSS-TTS-Nano（18 个内置音色）」与就绪行。
- 模型包：`ModelPackages.MOSS_TTS_NANO` 11 个必需文件（5 张图 + 3 份外部权重 441/230/44 MB + tokenizer + 2 份 meta，共 683 MB；2026-12-24 起声码器图换成官方流式 `moss_audio_tokenizer_decode_step.onnx` 351 KB、复用 `decode_shared.data`，`ModelDownloadCatalog` 条目 `moss-codec-step`，老安装只补下它，见 ADR 0027），**按需下载、不进 APK**；下载条目与必需文件一一对应（`ModelDownloadManagerTest` 守住）。语音控制页「按需下载」一行，HTTPS + SHA-256 校验、续传、离开页面不中断；进程被杀后再点「下载」从 .part 续传。
- 验证口径（模拟器 emulator-5554，不代表 Ace 3）：下载 441 MB 主权重约 1.5 min，`.part` 续传可用；`moss:Junhao` 20 字试听 rtf 0.63–0.88、145 字 rtf 0.65–0.67、模型加载 2.3–16 s、常驻 PSS 约 1.5 GB、冷启动峰值 RSS 1.8–1.9 GB 且连续 8 次合成不累积（2026-12-24）；18 音色行、分窗 vs 整块的主观盲听、并发压测、真机 rtf 待补（见 docs/testing/MOSS-TTS-Nano-接入记录-2026-12-22.md）。上架/公开分发前按 HF 模型卡复核 MOSS-TTS-Nano 与 Audio Tokenizer 的许可证。
- 复审修复（2026-12-23）：ZipVoice/Matcha 的合成走 `InflightGuard`（release 先摘实例、等在途 ≤3 s 再 free），试听合成也计入 `onDemand`；MOSS 实例读取与释放全在 `nativeLock` 内、协程取消按 `isActive` 每步抛 `CancellationException`（服务侧不记冷却）、留痕日志要 `setprop log.tag.YS/TTS VERBOSE`；Suxin `modelStatus` 双根、ZipVoice 0 字节不算就绪、合并词典原子写；Matcha 包必需文件含 `phone/date/number.fst` 与 jieba 词典；zip 导入解压上限 3 GB；单文件安装 `.old` 暂存；自填镜像仅 https；测速只探能改写样本地址的镜像。详见 docs/testing/MOSS-TTS-Nano-接入记录-2026-12-22.md「复审修复」。
- 主线程读盘（2026-12-23 补）：`PlaybackService` 里模型文件状态走快照 `modelFiles`（IO 读、5 s TTL、`refreshModelFilesIfStale()` 异步刷新），`unavailableReason()` / `publish()` 不再读盘；静音文件只拼路径、`filesDir` / `cacheDir` 在服务创建时预热；试听与合成的目录和临时文件、缓存命中后的文件检查、温控采样都在 IO。改服务代码时主线程别碰 `modelStatus`、`File.exists / mkdirs / listFiles / length` 与 `filesDir` / `cacheDir` 的首次访问——debug 包开着 StrictMode，冷启动 + 试听 + 播讲 + 真实合成现在都是 0 条，新增的主线程读盘会在 logcat 里直接看到（`grep Violation`）。
- 原生链路的两个坑（2026-12-23，此前只有分词器单测跑过、真机侧一次都没成功）：① `GetIntArrayRegion` 按 32 位写入，接到 `int64_t dims[]` 上会把秩 ≥ 2 的形状拼成超大数 → `invalid tensor shape`，必须先落 `jint` 缓冲再扩展；② 原生图输出跨调用共享（prefill → decode 直通、KV cache 留原生），两路合成并发时后一路的 `releaseOuts` 会释放另一路正在用的张量 → `Scudo ERROR: invalid chunk state` SIGABRT（不是 Java 崩溃，logcat 主缓冲区看不到，要看 `-b crash`），`MossTtsEngine.nativeLock` 串行加载/合成/释放；③ 声码器 `moss_audio_tokenizer_decode_full.onnx` 的内存与耗时随帧数超线性（Mac 实测 25 帧 170 MB / 0.05 s，375 帧 4.2 GB / 22 s），30 s 一块整块解会在进声码器那一刻 PSS 冲到 3.4 GB 被 lmkd 杀（`dumpsys activity exit-info` reason=3 LOW_MEMORY，没有崩溃日志）——`decodeAudio` 按 25 帧窗 + 16 帧左侧上下文分窗解、丢上下文段拼接（与整块波形相关 0.98，窗边跳变低于信号 p99.9；证据 docs/testing/evidence/2026-12-22/moss-codec-ab/），改窗口前先用真实码在 Mac 上复算；关 ORT arena 无效。**2026-12-24 已改官方流式 decode_step（ADR 0027）**：当年「相关只有 0.28」是把注意力 `positions` 初值写成 0 的用法错——官方 `onnx_tts_runtime.py` 的 `streaming_decode` 初值是 **−1**、8 帧一块；初值 −1 时与 decode_full 位级相同（maxabs 0），初值 0 时 corr 0.77 / SNR 3.9 dB；25/16 分窗硬拼同码 SNR 仅 6.5 dB。现状 `engine/tts/moss/MossCodecStream.kt`（读 `codec_browser_onnx_meta.json` 状态表，状态经 `passThrough` 留原生侧，内存不随帧数增长），`decode_full` 图已不在包里。排查顺序：设备输出可疑时先抓码（`setprop log.tag VERBOSE`）在 Mac 上解同一份码对照，再怀疑 ASR 链路——回识别脚本若写死按 24 kHz 重采样，48 kHz 的 MOSS 会被压成 2 倍速、满屏乱码（2026-12-24 踩过，`/tmp/zv-audit/asr_any.py` 按真实采样率重采样）。排查工具：debug 包 `--es debugPreview "<voiceId>|<文本>"` 脚本试听（设备 shell 要再加一层引号），`PlaybackService` 被 START_STICKY 拉起后每次都会重跑预合成，进程反复重启不等于崩溃。


## 故障判定必须用单调钟（第十一轮，2026-12-22）

- 四个 TTS 引擎的 @lastFaultAt@（ZipVoice / Suxin / Matcha / Cloud）与 @PlaybackService.synthesizeMaterial / synthesizeWith@ 的 @t0@ 都是 @SystemClock.elapsedRealtime()@（服务里是 @nowMs()@）。此前是 @System.currentTimeMillis()@：系统时间回拨后 @lastFaultAt >= t0@ 永不成立，故障引擎不进冷却每条都撞失败；时间往前跳则所有引擎瞬间「故障」全部进冷却。
- 冷却、节流、空闲释放、云端冷却、遥控请求头 deadline、@AiJobRunner@ 都已经是单调钟；新增任何「过了多久」判断一律用单调钟，墙上钟只用于给人看的时间和落库时间戳。
- 落库的播放/调用时间戳仍是墙上钟，但读的地方要 @coerceAtLeast(0L)@（冷却、「N 天内播过」、历史时长），启动清理以最近一条播放事件为基准而不是当前时间。
- @AiCallLog.at@ 记完成时刻（不是请求开始时刻），否则跨零点的大稿算进昨天。
- 「今日已用 token」「今日主题日期」用 @core/data/DayFlow.dayStartFlow()@：页面停过午夜会刷新；以前只发一次。

## 参考音频导入体检与条件降噪（2026-12-23，ADR 0024）

- 文件导入与录音导入都汇到 `ZipVoiceTtsEngine.saveVoicePcm`，体检在落盘前：`RefAudioCheck.measure/judge`（20 ms 帧；停顿底噪 = 比中位电平低 15 dB 以上帧的中位数；单步大跳变 = 相邻样本差 > 0.6 满幅的次数/秒，按原始电平不归一；另有 `flatTopPerSec` 平顶平台段指标——2026-12-24 ADR 0026 修订，旧 >0.3 判据把官方干净人声 news-female 误判削顶，见文末 ADR 0026 节）。
- 判定：大跳变 > 40 次/秒拒绝（削顶/爆裂，降噪救不了，文案要求离远一点或调低增益重录）；停顿底噪 > −55 dB 落盘前降噪一次；< 3 秒只提醒；拒绝优先。阈值标定数据见 ADR 0024。
- 降噪：`RefAudioDenoiser` = sherpa-onnx `OfflineSpeechDenoiser` + DPDFNet2 48 kHz（`models/dpdfnet2-48k`，10.6 MB，随 release 内置），不限幅（E3：不限幅的输出端停顿底噪 −61.9 dB / 爆裂 3.8 次/秒 / 声纹 0.736，优于限幅 6 dB 与不降噪）；输出是 48 kHz，要 `PcmDecoder.resample` 回 24 kHz；模型缺失或异常 → 原样导入并在界面提示。
- 阈值的来路：削顶比例、平台段长度在真实文件上分不开（有损解码已把削顶抹平），别再试；只有「原始电平的大跳变密度」能分开削顶参考（84 次/秒）与真人录音（13–21），按峰值归一后就分不开了。
- 合成输出后降噪不要做（E2 会把语音当噪声吃掉）；按住说话前置降噪、VAD 裁剪暂不做，等真机出问题。
- 模拟器实测：leijun-1 停顿 −45.0 → −51.7 dB（6.1 秒参考耗时 1.24 秒），设备降噪输出与 Mac 端同模型输出相关 0.9999996；A/B 合成声纹相似度 0.697 vs 0.761（不伤音色），输出停顿底噪 −58.0 vs −59.7 dB。单次对比的噪声底很大（同配置两次生成的相似度差 0.05–0.2、输出停顿底噪随文本能差 50 dB），别拿一次结果下结论。
- 脚本验证：debug 包 `am start --es debugImportVoice '<设备路径>|<参考文本>|<名字>'`（adb shell 外层要加引号，否则 | 被当管道）；外部目录 `files/models/` 不存在时 `adb push 目录 目标/` 会把文件直接放进目标而不建子目录，先 mkdir。
- 接口坑：sherpa-onnx Python 的 `SpeakerEmbeddingExtractor` 没有 `destroy_stream`；kotlin.random.Random 没有 `nextGaussian`（单测用 Box–Muller）。


## 缓存签名按实际文本与读法规则按签名核对（2026-12-23，ADR 0025）

- 签名 = sha256("v3" + `SpeechParts.fingerprint` + 音色 / 第二音色 / 停顿倍率 / `ZipVoiceTtsEngine.LEXICON_EXTRA_VERSION` / `AudioPost.VERSION` / `AudioPost.CLOUD_NORM_VERSION`)。文本部分只认「实际送引擎的每段」：`SpeechParts.render`（去空段、按换行拆段、主或第二音色是 ZipVoice 家族就合并相邻段）→ 每段 `角色 m/d | speedScale | PolyphoneFixer 改写后的文本`。合成（`synthesizeWith`）与签名共用这一个渲染，别在两边各写一份。
- 为什么：以前文本取素材原文、再把 polySig 整串拼进每行签名，改一条读法规则 / 开关内置规则 / 规则版本升级都整库作废，ZipVoice 全部重合成。现在规则变化走 `PlaybackService.revalidateAudioCache(reason, settings)`：IO 线程逐行重算签名、只删不符的行与文件，日志「读法规则已改：按签名核对，作废受影响的音频 作废缓存=N 保留=M」，随后 `refreshReadyAudio()`。polySig 串本身不再进行签名，只当触发器（前缀 `pf<PolyphoneFixer.VERSION>|lx<LEXICON_EXTRA_VERSION>|`）。
- 整库作废只剩后处理链：`Settings.pronVersion = AudioPost.VERSION × 100 + CLOUD_NORM_VERSION`（当前 201；v0.4.1 及之前存的是 502，升级后整库作废一次）。
- 两个坑：① 启动核对时服务字段 `settings` 还是默认值，`cacheSigOf` / `revalidateAudioCache` 必须把 Settings 当参数传；② 读签名时引擎实例可能没加载，能力位按家族静态取（现有引擎只有 MOSS 不吃 pace：`supportsSpeed = engineId != MossTtsEngine.ID`）。
- 第三个坑（2026-12-23 补测时发现）：设置收集器里「上一拍签名」不能取服务字段 `settings`——进程刚起时它是默认值（内置规则默认开），规则关着的用户每次服务启动首次发射都会白跑一遍全量核对；用可空的 `lastPolySig`，首次发射不触发。
- 耗时（模拟器 debug 包）：算签名约 0.5 毫秒 / 行，1080 行 0.56 秒、3348 行 1.7 秒，不上主线程。别逐行删：每行一次 `withContext(IO)` + 一次 Room 写事务就是 1 毫秒 / 行（初版 1080 行 1.42 秒）；素材 / 音色一次查齐（`MaterialDao.byIds` 按 500 分批，SQLite 绑定变量有上限）、文件一个 IO 块、删行 `AudioCacheDao.deleteIds` 一次事务。
- 设备上没有 sqlite3：改库走 force-stop → `run-as cat` 拉出 db/wal → Mac 上 `PRAGMA wal_checkpoint(TRUNCATE)` 后改 → push 到 /data/local/tmp → `run-as cp` 覆盖 → 删 -wal/-shm。
- 「保留」路径验证法：库里留几条真实签名行，再追加假签名种子行（同素材 × 其它音色，sig 随便填，path 以 /seed/ 开头）；加一条不匹配任何素材的自定义规则（ASCII 即可，`input text` 只支持 ASCII）→ 日志应是「作废缓存=种子行数 保留=真实行数」；删掉 → 「全部保留」。实测 285 / 488 毫秒（131 行）。
- UI 自动化坑：语音控制页上有两个覆盖窗口——「按住说话」说话条（frame=[157,800][1049,1588]）和浮球（[870,800][1074,1004]），落在里面的 tap / swipe 起手会被吞（输入框能点、「添加」点不动、滚动不动）。把目标控件慢速滚到 y 250–720 再点：`input swipe 300 2000 300 700 1200`（1200 毫秒不 fling；300 毫秒会 fling，落点不可控）；`appops set … SYSTEM_ALERT_WINDOW deny` 不会让已存在的覆盖窗口消失，别走这条路。
- 预期行为：开关「内置规则」时口语素材几乎都含「地 / 得 / 干」，实测 6/6 作废——这是对的，不是没生效；要验证「部分作废」用单测「改一条读法规则只让被改写到的素材变签名」，或加一条只命中一条素材的自定义规则。再打开时没有日志也是对的（行已删光）。
- 脚本验证：python3 工具（uiautomator dump + input tap）首页 → 底栏「更多」（重名取最后一个）→「语音控制」→ 上滑到「内置规则」点两次，每次先 `logcat -c` 再看 `YS/CACHE`；证据与脚本在 docs/testing/evidence/2026-12-23/tts-eng-opt/。
- 同批落地（ADR 0025 第 6 条）：`CloudTtsEngine` 连接失败 / 5xx / 429 重试一次（4xx 与读阶段异常不重试，Retry-After 封顶 10 秒）；云端段合成后 `AudioPost.matchLoudness` 归到与本地同口径的有效帧 −18 dBFS；ZipVoice / Matcha 取消用 `cancelGen` 代次 + `synthLock`（同一 OfflineTts 对象上不重叠两路 generate）；按需合成起手不取消在途云端请求（断开也计费，结果照样进缓存）；补货循环登记 synthesizing 前查重。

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

## ZipVoice 电音/爆裂音根修、「干」V6 与 RefAudioCheck 判据修订（2026-12-24，ADR 0026）
- **别再归因成「int8 量化毛刺」**：FP32 同样偶发；`audio_flinger` Underruns=0 只说明不是播放丢帧。真正根因（对照官方 k2-fsa/ZipVoice 源码与 Issue #32/#40/#92、ZipVoice 官方 README、sherpa-onnx v2.0.4 `offline-tts-zipvoice-impl.h` / `onnx_export.py` 逐行核实）：
  1. **sherpa 漏了官方响度回缩**：`ComputePromptFeatures` 在 `prompt_rms < 0.1` 时放大参考算 mel，却不把解码波形乘回 `prompt_rms`（官方 `infer_zipvoice_onnx.py:658-661` 有 `if prompt_rms < target_rms: wav *= prompt_rms/target_rms`）。手机轻声参考（RMS 0.04）输出会被放大 2.5×，波峰实测 >1.0（最高 1.195），再被 `AudioPost` 软限幅压出谐波电音。
  2. **官方 ONNX 导出脚本 `speed` 公式 bug**：`onnx_export.py` 把 `prompt_tokens` 也算进 `tokens_len` 再除 `speed`，导致 `speed≠1` 时参考 P 帧边界错位 `P*(1-1/speed)` 帧（吞句首/串参考词）；且短句 `num_frames <= prompt_feat_len` 时 sherpa 直接返回空并 `continue` **静默吞句**（实测 speed=1.2 参考 6.4s 时「嗯，好。」3/3 返回空，CER 均值 0.40 vs speed=1.0 的 0.0027）。官方 README「超短句用 `--speed 0.3`」**不能照搬到 sherpa ONNX**。
  3. **sherpa 分句/拼接粗糙**：默认 `min_words=5` 切碎逗号句、`max_words=20` 拦腰硬切长句（词中间也切）；块间直接 PCM 硬拼（无 crossfade、无补静音）、vocos 输出不 `clamp`；CFM 初始噪声 `normal_gen_` 非固定种子（每次结果不同，偶发整段噪声对应 sherpa #2687）。
  4. **参考未做官方 `remove_silence(trail_sil=200)` 与补标点**：官方在参考末尾补 200ms 静音专门防参考词泄漏进合成（源码注释写明），Issue #92 确认 prompt 末尾补标点缓解丢字/串词。
  5. **guidance_scale 偏低**：sherpa 默认 1.0，官方 `zipvoice_distill` 训练第二阶段 guidance 采样 U(1,3)、ONNX 默认 `num_step=8, guidance_scale=3.0`。
- **用户提的三点设想结论（用数据说话）**：①参考去底噪有用（ADR 0024 已做），参考去混响/升采样到 48k 没用（模型输入固定 24k/特征 16k）；②「只主干 INT8、声码器 FP16/FP32」**我们本来就是这样**——`vocos_24khz.onnx` 一直是 fp32，毛刺不在量化；③参考统一降音量 3–6 dB 只在个别过响参考有意义，对轻声参考反而更糟，正确做法是官方口径的 `promptScale` 回缩 + 纯线性峰值封顶（不削平顶）。2 步长稿不可用（384 字实测 CER 中位 0.327）。
- **引擎现行链路（`ZipVoiceTtsEngine` + 纯 Kotlin `ZipVoicePrep`）**：
  - 参考：`preparePromptAudio`（中间 ≥1s 且 <-50dB 静音压到 1s、首尾各留 ≤100ms、尾补 200ms 全零静音）+ `promptScale = rms<0.1 ? rms/0.1 : 1`；参考文本 `addPromptPunctuation`（末尾不在 `;:, .!?；：，。！？` 补 `.`）。
  - 参数：`OfflineTtsZipVoiceModelConfig.guidanceScale = ZipVoicePrep.DEFAULT_GUIDANCE_SCALE`（同时 `extra["guidance_scale"]` 显式传），`speed=1.0f` 固定，`supportsSpeed=false`（`SpeechParts.fingerprint` 同步把 ZipVoice 当不吃语速，语速只走播放器 `applyPlaybackSpeed`；代价是 `duo.speed` 不再单独烘进 ZipVoice）。`featScale=0.1 / tShift=0.5 / targetRms=0.1` **绝不动**（模型注释警告改 featScale 会乱语）。
  - 分句：`ZipVoicePrep.splitSentences(clean, MAX_CHUNK_READABLE)`（自然句末 → 逗号贪心 ≤N 可读字 → <6 字并后句 → <4 字尾巴并前句）逐块 `addSentencePunctuation`（中文句末补 `。`，逗号/顿号/分号尾归 `。`），逐句调 `obj.generateWithConfig(s, gc)`（**不用 callback 拼块**：AAR 2.0.4 实测 callback chunk 与返回 `audio.samples` 长度不一致；也别再 `received += chunk.size` 累加回调大小当输出保险，会虚高误判超长）；`extra` 传 `min_words_in_sentence=60, max_words_in_sentence=60` 保证 sherpa 不二次切句（注：`min_words=0` 会让 sherpa 直接返回空，**extra 这两个值必须 >0**）。
  - 取消/兜底：每句前后查 `cancelGen`；坏块（空 / 可读字 ≥2 但 <0.08s / 超单句时长上限 `rd*0.6+8`s）重抽 1 次（重抽即换随机种子），仍空/过短 `Log.w` 跳过，超长抛 `TtsException` 回退；整篇上限 `(clean.length*0.6+15)` 秒。不要用频谱平坦度触发重抽（正常齿音误报 12–20 次/10s）。
  - 拼接：每句 `trimChunkEdges`（头留 ≤40ms、尾留 ≤80ms，10ms 帧 <-50dB 判静音，实测逐句合成前导静音中位 120ms 不归一会句间多出 150ms 死寂）→ `prepareChunkLinearInPlace`（先乘 promptScale，再若峰值超 0.92 整体等比缩——**纯线性增益不削平顶**）→ `crossfadeConcat(20ms)` → 整段 `trimEdgeSilence(100ms)` → 原 `writeLocalSpeech`（`AudioPost` + `WavIo`）。`AudioPost.VERSION` 保持 3（不整库清缓存）。
  - 缓存：`PlaybackService.cacheSigOf` ZipVoice 槽 = `"z" + zipSteps + "o" + ZipVoicePrep.OUTPUT_VERSION`（主或第二音色是 ZipVoice 时），改 ZipVoice 前处理/拼接/输出参数递增 `ZipVoicePrep.OUTPUT_VERSION`，只按签名重合成 ZipVoice 行。
- **「干」读音 V6（`PolyphoneFixer.VERSION=6`）**：模型 `lexicon` 收了「天干/一干/干点」等词而漏口语「干完/干活/干嘛」，且 `TokenizeText` **不支持 `<gan4>` 拼音尖括号**（`<` `>` OOV、`gan4` 按英文查不到丢弃），只能用同音字替换（gān→甘、gàn→赣，二者已核对 lexicon 单字音）。三段固定顺序 `GAN_W_FIRST`（词替换）→ `GAN_CONTEXT`（20 条正则）→ `GAN_W_LAST`（W_LAST+`GAN_BUILTIN`）在非干内置规则前跑，用户自定义规则仍最优先。准确率：主集 210 句 100%、泛化 55 句 96.4%、盲测 37 个「干」94.3%。播讲/补货/预合成/试听（`previewVoiceNow` 走 `spoken()`）都会过 `PolyphoneFixer`。
- **`RefAudioCheck` 新双判据（修订 ADR 0024）**：① `jumpsPerSec` 改记单步差 `>0.6` 满幅次数/秒，>40 拒绝；② 新增 `flatTopPerSec`（相邻差 ≤1 LSB 连续 ≥3 样本且平均幅度 >0.85 满幅的平顶段数/秒；最终判据，`FLAT_TOP_PER_SEC=25.0`、`FLAT_TOP_LEVEL=0.85`，低幅平台不误判）拒绝。两者任一超标才拒。实测 `news-female` 旧指标 84/s（清亮嗓音脉冲+齿音，非削顶）新指标仅 0.59/s 正常通过；硬削顶正弦 360 段/s 仍稳稳拦截。
- 文档与证据：ADR `docs/decisions/0026-ZipVoice电音爆音根因治理与干读音规则.md`、ADR 0024 修订说明、实现与实验报告 `docs/testing/ZipVoice电音爆音根修与干读音V6-实现记录-2026-12-24.md`。

## 其它 TTS 引擎对齐官方实现（2026-12-24，ADR 0027）
- 起因：ZipVoice 的电音根因是「官方做了、sherpa 与我们的接入漏了」。四路只读审计逐条对照官方源码（Suxin-Light `synthesizer.py` / icefall `matcha/infer.py` / OpenMOSS `onnx_tts_runtime.py` / 硅基流动接口），每条结论两头证据；记录 docs/testing/TTS其它引擎对齐官方-实现与验证记录-2026-12-24.md。
- **MOSS 声码器**：改官方 `decode_step` 流式（见上节「原生链路的两个坑」）。`MODEL_VERSION = "moss-tts-nano-100m-onnx-fixed-v2"`。
- **Matcha `noiseScale`**：sherpa `OfflineTtsMatchaModelConfig.noiseScale` 默认 1.0，icefall 官方 `infer.py` 硬编码 `temperature=0.667, length_scale=1.0`（temperature 即 noise_scale）→ `ModelStore.poc09Config` 显式 `noiseScale = 0.667f, lengthScale = 1.0f`，`MODEL_VERSION = "matcha-zh-baker-3step-vocos-22k-ns667"`。Matcha 仍吃语速参数（ADR 0023 既定）。
- **Suxin 分句与拼接**：此前 `SuxinFrontend` 每逢标点或 128 个音素就 `flush` 硬拼；官方整句送模型（`FORCE_SPLIT_LIMIT=120` 字、超 80 字按子句切，约 0.046 s/音素，Mac 实测 1600 音素仍正常），句间 `_trim_silence` → `_crossfade`（64 样本）→ 50 ms 静音。现状：`MAX_PHONEMES = 768` 只作兜底硬切、不逢标点切；`SuxinStitcher.splitSentences / trimSilence / crossfade / synthesizeLong` 逐行对照官方；英文走 `SpokenText.localize(raw, spellEnglish = false)`（Suxin 词典自带约 11.7 万条英文 IPA，整词查词典，不再 ≤8 字母逐字母拼读）；`MODEL_VERSION = "suxin-light-int8-3"`。
- **云端克隆与读超时**：云端克隆（录音 / 选文件两条路径）上传前走与本地同一条管线 `VoiceProfileViewModel.prepareCloudReference`（重采样 24 kHz → `capAtPause` 截 12 s → `ZipVoiceTtsEngine.refCheckAndDenoise` 体检 + 条件降噪 → `ZipVoicePrep.trimEdgeSilence`），说明随成功文案显示；`CloudTtsEngine.readTimeoutMs(len) = 60 s + 120 ms × 字数`（夹 60 s–5 min），分段与缓存签名不动。
- 审计后确认不改：MOSS 里的 `PolyphoneFixer` 同音替换（同音，无害）、纯英文句数字不展开（多语模型自己读）、`SpokenText.clean` 未做官方 robust 归一的 `【】「」→引号` 等（低）；Matcha `dict/` 仍列必需文件；云端 MOSS-TTSD 的 speed 与 voice 裸名前缀（低）。
- 模拟器回识别（Paraformer，含 ASR 自身近音误识）：MOSS 0.044–0.051、Matcha 0.034、Suxin 0.049、ZipVoice 0.059；rtf MOSS 0.46–0.57（冷启动长稿 0.44–0.57）、Matcha 0.10、Suxin 0.03。真机未复核。
- 新旧包 47 条回识别复核（606b6d0 → c0d026d，Paraformer + SenseVoice 去声调拼音 CER 取小；记录第八节）：Suxin 0.040 → 0.024（>0.15 的 3 → 0 条，中英混排组 0.206 → 0.073：GitHub / Kotlin / Rust 从逐字母拼读变成整词）；MOSS 0.039 → 0.029，rtf 中位 0.55 → 0.46、p90 0.74 → 0.57；Matcha 0.052 → 0.055（字准无差；Mac 同句 5 次合成的时长变异系数 0.0016 → 0.0012、响度包络两两相关 0.871 → 0.909，14 句 10 句更稳）。同一份 LM 码三种解法：官方流式 = 整块 `decode_full` 逐样本相同（maxabs 2.3e-6）；旧 25/16 分窗 SNR 中位 12.9 dB、最低 5.8 dB，回识别 CER 0.086 → 0.105，接缝处叠字吞字（A11 0.451 → 0.769）。
- **MOSS 超短句续说是模型固有行为**（记录第九节）：2–6 字输入（「好的」「下一首」「稍等」）会随机在句尾续说幻听到 10–25 s；官方 `OnnxTtsRuntime`（Mac，默认 `sample_mode='fixed'`）12 次里 7 次同样复现，不是接入错配。长稿按句切块不受影响；只用 MOSS 说极短回执语时会多跑 10–25 s 出一段胡话。要规避只能换引擎（短句跳过 MOSS）或维持现状记为已知限制，重抽一次只能降到约 1/4。官方目录布局要用到我们包里没有的 `browser_poc_manifest.json` / `local_decoder` / `local_cached_step` / `encode.onnx`+`encode.data`（只有自定义音色克隆才需要 encode）；onnxruntime 要求权重外部数据在模型目录内（软链接会被 `.resolve()` 解到目录外而拒绝，用硬链接）。

## 段内停顿归一、时长兜底与 MOSS 回识别校验（2026-12-24，ADR 0028）
- **段内句间停顿统一到剧本口径**：`SentencePacing`（句末 350 / 分号 150 ms × 停顿倍率，带停顿的接缝两侧 10 ms 淡出淡入）。Matcha 逐句合成补停顿；ZipVoice `ZipVoicePrep.splitTagged` 标记块尾是否原文句末标点（句末补停顿，逗号 / 分号处只 crossfade）；Suxin 每个接缝都补停顿（句末 350 × 倍率，子句仍 50 ms）；MOSS 不切句，`SilenceTrimmer.compress` 压超长静音、`trimTail` 裁尾部。改任何停顿规则都要升对应引擎 `MODEL_VERSION`（ZipVoice 升 `ZipVoicePrep.OUTPUT_VERSION`），否则旧缓存不重合成。
- **时长兜底 `TtsSanity`**：上限 = 0.6 s × 可读字 + 1.5 s；超长重抽一次、仍超长按失败换引擎（正式合成走引擎回退，试听直接报错），半截话不进缓存。种子按文本固定的引擎（MOSS）重抽必须换种子——`TtsParams.attempt` 混入种子，否则重抽逐样本相同。
- **MOSS 回识别校验 `MossCoverageVerifier` → `TtsCoverage`**：每块合成后按静音分句逐句送 `AppGraph.asr`（与按住说话共用，默认 Paraformer；ASR 不可用一律放行）。整体覆盖（LCS / 可读字）< 0.70 判读坏；末段覆盖 < 0.50 判漏读——末段 = 最后一个句末标点之后往前并到 ≥6 可读字，只在听到文本末尾 1.5 倍窗口里找（防前面重复过的句子顶替）。可读字 < 12 或汉字占比 < 0.8 不校验。不合格块内 `attempt + 1` 重抽一次，仍不合格抛 `TtsException`。
- 排查口径：MOSS 听着「少一句」先看日志 `YS/TTS MOSS 回识别校验 chars= segments= whole= final= reason=`；Mac 复核必须按静音分句再送 Paraformer（整段送长音频会漏识别，覆盖低到 0.08–0.62 是 ASR 的问题不是模型的）。校验发现不了读错字（同音 / 近音 ASR 听不出，模型错字整体覆盖仍高）。
- MOSS 同一种子的输出只在同一进程内可复现（ORT 多线程浮点归约顺序），跨进程复测结果会变，别拿「上次重抽过」当必然。
