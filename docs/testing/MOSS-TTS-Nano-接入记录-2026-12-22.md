# MOSS-TTS-Nano · 2026-12-22 接入记录

目标：把 OpenMOSS 官方 [MOSS-TTS-Nano-100M-ONNX](https://huggingface.co/OpenMOSS-Team/MOSS-TTS-Nano-100M-ONNX) 作为第三个本地备用 TTS 引擎接进有声小筑（前两个是 Suxin-Light、Matcha-Baker），与云端优先 + 本地兜底的既有架构（ADR 0010）同口径：不做克隆、不用参考音频，18 个官方内置音色靠提示音频码选人。代码已随 `1ff1b80 feat: 接入 MOSS-TTS-Nano 并完善本地语音引擎体验` 入库。

## 一、它是什么

- LLM 式自回归语音模型（0.1B）+ 16 码本音频 tokenizer（12.5 Hz 帧），ONNX 固定采样路径：`moss_tts_prefill.onnx` → 逐帧 `moss_tts_local_fixed_sampled_frame.onnx`（采样一帧 16 个码本）+ `moss_tts_decode_step.onnx`（推进 KV）→ 声码器 `moss_audio_tokenizer_decode_full.onnx` 解成 48 kHz。
- 官方导出把权重外置：`moss_tts_global_shared.data` 441 MB（prefill / decode_step 共用）、`moss_tts_local_shared.data` 230 MB（采样帧图）、`moss_audio_tokenizer_decode_shared.data` 44 MB（声码器），ONNX Runtime 按模型文件所在目录解析。
- 内置音色 18 个：6 个中文（欢迎关注模思智能 / 京味胡同闲聊 / 说书 / 明星 / 机车 / 深夜电台）、5 个英文、7 个日文；应用默认 `moss:Junhao`，中文播讲建议选「CN 说书」或「CN 深夜电台」。

## 二、实现

| 层 | 文件 | 要点 |
|---|---|---|
| 原生跑图 | `app/src/main/cpp/moss.c`（与 `suxin.c` 同编进 `libys_ort.so`，Gradle externalNativeBuild） | KV cache 按索引留在原生侧，只有小张量过 JNI；12 个 JNI 符号 |
| Kotlin 封装 | `engine/tts/moss/OrtGraphNative.kt` | create / load / prefill / sample / decodeStep / decodeFull / close |
| 分词器 | `engine/tts/moss/MossTokenizer.kt` | 纯 Kotlin SentencePiece（BPE），`MossTokenizerTest` 用 `tokenizer_golden.json` 对齐官方输出 |
| 切块 | `engine/tts/moss/MossTextSplitter.kt` | 移植官方 `split_voice_clone_text(max_tokens=75)`：单次最多 375 帧（≈30 s），句 → 子句 → token 预算三级切，相邻句贪心合并，合成后拼接 |
| 引擎 | `engine/tts/moss/MossTtsEngine.kt` | id `moss-nano`，`modelVersion = moss-tts-nano-100m-onnx-fixed-v1`，音色 id `moss:<名>`，48 kHz 立体声下混单声道 → `writeLocalSpeech`；`modelStatus` 列出缺哪些文件 |
| 清单 / 张量名 | `MossManifest.kt`（读 `assets/tts/moss_voices.json`，由 `tools/tts-eval/moss-asset-gen.py` 从官方 browser_poc_manifest.json 提炼）、`MossTtsMeta.kt` | meta 缺失时按 12 层规则生成张量名 |
| 登记 | `engine/tts/FixedLocalEngines.kt` | `Spec` 多音色化（`voiceIds` / `voiceNameOf` / `isVoice` 认 `moss:` 前缀）；`syncAll` 多调 `VoiceCatalog.syncMoss` |
| 播放服务 | `PlaybackService.kt` | `mossInst` 与 Matcha 同一套约束：模型缺失 / 冷却返回 null，就绪直接复用；线程数复用 `zipThreads`；`plannedEngineId` 的本地顺序 ZipVoice → Matcha → MOSS → Suxin |
| 设置 / UI | `Settings.ttsEngine = auto|zipvoice|suxin-light|matcha-baker|moss-nano|cloud`；语音控制页、首页、音色管理、选声音表 | 「只用本地 MOSS-TTS-Nano（18 个内置音色）」胶囊 + 就绪/缺失状态行；固定引擎时主音色自动换成它的默认音色 |
| 模型包 | `ModelPackages.MOSS_TTS_NANO` | 10 个必需文件，`ModelDownloadManagerTest`「MOSS下载条目与模型包必需文件一一对应」守住 |
| 下载 | `ModelDownloadCatalog.kt` | 10 条单文件条目（不走归档），HF 官方仓库主源 + 魔搭 `OpenMOSS` 镜像备用；大文件在前让测速探针有足够字节；meta 两份只从 HF 取（魔搭是旧版、哈希不同） |

## 三、验证

- 编译与单测：`compileDebugKotlin` / `assembleDebug` 通过，`libys_ort.so` 含 12 个 JNI 符号；`testDebugUnitTest` 241 个全过（新增 `MossTokenizerTest`、`ModelDownloadManagerTest` MOSS 条目）。
- 模拟器（emulator-5554，Android 16，debug 包 `com.yousheng.live.debug`，APK 157,220,763 B）：
  - 语音控制页出现「只用本地 MOSS-TTS-Nano（18 个内置音色）」胶囊与红字状态行「MOSS-TTS-Nano 模型缺失（可选备用，下方可下载）」；按需下载列表出现「本地 TTS 备用 · MOSS-TTS-Nano 100M（18 个内置音色）· 683 MB / 未安装 · 缺 10 个文件 / 下载」。
  - 23:35:44 点「下载」→ 按钮变「取消」、「正在检查已安装文件」→ 4 s 后 9%；`moss_tts_global_shared.data` 440,813,568 B 于 23:36 落盘（441 MB 约 1.5 min，下载源「自动（测速选最快）」）。`cache/model-dl/moss-local-data.download.part` 续到 45,988,700 B。
  - **中断**：23:37:38 debug 任务被外部关闭并重新启动（`START … from uid 2000`，非崩溃：logcat 无 FATAL/ANR），下载随之停止；同一时段正式包出现「删除栏目「诗词」？」对话框、debug 包恢复出一场「人间烟火」会话——判断为模拟器同时被其它来源操作，已停止设备交互。
- 12-23 续传：`cache/model-dl/moss-local-data.download.part` 45,988,700 B → 重新点「下载」后 36 s 内续完，10 个文件齐（`files/models/moss-tts-nano/`，主权重 440,813,568 B），`cache/model-dl` 清空。
- 12-23 试听（debug 包，引擎「只用本地 MOSS-TTS-Nano」，`moss:Junhao`，20 字）：`YS/PREVIEW 音色试听 voice=moss:Junhao engine=moss-nano chars=20 rtf=0.63`（第二次 rtf=0.70），`cache/preview/voice_moss:Junhao.wav` 437,804 B = 48 kHz 单声道 4.56 s，峰值 0.92 / RMS 0.098，45 个 100 ms 窗里 30 个有声；模型加载 `loadMs` 2,280–16,276（模拟器冷热差很大）。模拟器 rtf 不代表 Ace 3。
- 首页在固定 MOSS 引擎时显示「当前只用 MOSS-TTS-Nano / 晓岚」与「本地 MOSS」，固定引擎的主音色替换口径与 Matcha 一致。

### 本次修掉的两个阻断 Bug（试听之前原生链路从未跑通过）

1. **`invalid tensor shape`（moss.c）**：`run` 里 `int64_t dims[]` 却用 `GetIntArrayRegion` 按 32 位写入，秩 ≥ 2 的形状被拼成一个超大 int64（`[1,seq,rowWidth]` → `1 | seq<<32`）→ 维度检查必失败。修法：先落 `jint jdims[]` 再逐维扩展成 int64。
2. **`SIGABRT … Scudo ERROR: invalid chunk state when deallocating`（并发合成）**：原生图的输出是跨调用共享的（prefill 的 present 整组 adopt 给 decode_step 当 past、KV cache 留在原生），`MossTtsEngine` 没有串行保护；播放服务的预合成与「试听」同时在跑时，后完成的 `run` 会 `releaseOuts` 释放另一路正在当输入用的 OrtValue → 堆损坏 → 进程被 SIGABRT（crash 缓冲区 `Fatal signal 6 … in tid … (DefaultDispatch)`，栈在 `libonnxruntime`/`libys_ort`）。修法：`MossTtsEngine.nativeLock` 把 `prepare` / 合成循环 / `release` 串行（`synchronized`，原生调用本身是阻塞的）。修后单路试听两次无崩溃；并发压测因模拟器被别的脚本反复 force-stop 未跑完，待空闲时补。
- 顺带加了脚本试听入口（debug 包）：`adb shell am start -n com.yousheng.live.debug/com.yousheng.live.MainActivity --es debugPreview "<voiceId>|<文本>"`（设备 shell 要再加一层引号，否则 `|` 被当成管道），走与多音字卡「试听」同一条 `previewVoice` 链路，日志 `YS/DEBUG 脚本试听 …` 与 `YS/PREVIEW … rtf=`。
- 未验证：Ace 3 / Ace 3 Pro 真机 rtf、温控与内存（441 + 230 MB 权重加载后的 PSS）、主观音质盲听、英文/日文音色。

### 第三个阻断 Bug：长文本合成内存冲到 3.4 GB 被 lmkd 杀（声码器整块解码）

- 现象：20 字试听正常，145 字试听在第一块（≤375 帧 ≈ 30 s）合成完、进声码器时 PSS 从 1.55 GB 两秒内冲到 3.4 GB，进程被 lmkd 杀（`dumpsys activity exit-info` 全是 `reason=3 (LOW_MEMORY)`，rss 4.1–4.6 GB，伴随 `am_low_memory`；模拟器 MemTotal 6 GB），服务 `START_STICKY` 拉起一个 130 MB 的空进程，没有崩溃日志。帧循环阶段 PSS 平稳（KV cache 不是大头）。
- 根因（Mac M4 用设备拉下来的 `moss_audio_tokenizer_decode_full.onnx` 实测）：声码器 `decode_full` 的内存与耗时随帧数**超线性**增长——25 帧 170 MB / 0.05 s，50 帧 300 MB / 0.11 s，100 帧 820 MB / 0.51 s，200 帧 2.4 GB / 2.9 s，375 帧 4.2 GB / 22 s。30 s 一块整块解，在手机上既放不下也来不及（光声码器就 RTF ≥ 2）。官方 Android 示例 `MossOnnxDemoEngine.kt` 默认 `maxFrames = 160`，也避开了这个区间。
- 排除：关 ORT CPU EP arena（`session.disable_cpu_ep_arena=1`）曲线不变，不是 arena 不还内存；已删掉该配置。
- 官方包另有流式声码器 `moss_audio_tokenizer_decode_step.onnx`（与 decode_full 共用权重；meta `streaming_decode` 给了 4 个 transformer_offset + 12 组 attn cache 的名字/形状，环形上下文 500/800/1200/1600）。Mac 上按 `_out_` → `_` 回灌能跑通、任意步长都行、耗时线性（342 帧 1.7 s），但与 decode_full 的波形相关只有 0.28（频谱距离 3.17），官方仓库里没找到它的调用示例（HF Space 的 `nano_tts_runtime.py` 走的是 PyTorch tokenizer），语义没对上，**没采用**。
- 采用：**分窗解码**（`MossTtsEngine.decodeAudio`）：每窗 25 帧（2 s）带 16 帧左侧上下文送 decode_full，解完丢掉上下文段再拼接。Mac 上用设备真实码（57 帧，`Log.v YS/TTS codes[...]` 留痕）对比整块解码：波形相关 0.98，窗边样本跳变低于信号自身 p99.9；342 帧（真实码重复 6 倍）相关 0.95、0.8 s 解完（整块 19 s）。A/B 样本在 `docs/testing/evidence/2026-12-22/moss-codec-ab/`（`junhao-full.wav` / `junhao-win25-ctx8.wav` / `junhao-stream-step8.wav` / `junhao-x6-*.wav` / `junhao-145chars-device-windowed.wav`）。
- 复验（模拟器，上下文 16 帧）：同一句 145 字试听 `rtf=0.67`、36.08 s 音频、峰值 PSS 1.82 GB（模型约 1.5 GB + 声码器约 0.3 GB）、无崩溃；设备产出的 WAV 窗边跳变 max 0.13 ≈ 信号 p99.9（0.127）、均值 0.017，100 ms 窗有声占比 0.61。

### 复审修复（2026-12-23，四路只读复审后逐条读码核实）

- 生命周期：`previewVoice` 合成此前不计入 `onDemand` / `previewing`，试听生成中改线程/步数或空闲释放会 free 正在用的原生模型 → 与素材试听同样置位、结束减计数；`onDestroy` 先 `cancel()` 各引擎再等在途（上限 3 s → 10 s，MOSS 一次分块可达十几秒）；ZipVoice / Matcha 新增 `InflightGuard`（合成先登记再取实例，release 先摘实例、等在途 ≤3 s 再 free，`InflightGuardTest`）。
- MOSS：实例读取与分块循环都在 `nativeLock` 内、`release()` 全程持锁（此前锁外清字段，等锁的那一路可能拿已 close 的 handle）；帧循环没有挂起点，协程取消改为按 `isActive` 每步检查抛 `CancellationException`（服务侧 `synthPart` 对取消原样上抛、不记冷却）；码序列留痕默认关闭（`Log.isLoggable`，需要时 `adb shell setprop log.tag.YS/TTS VERBOSE`）；分窗裁剪按每窗样本数算（不再套首窗的每帧样本数）；各码本尺寸不一致直接抛错。
- 引擎状态：ZipVoice `modelStatus` 0 字节不算就绪；合并词典先写 `.tmp` 再改名；Suxin `modelStatus` 改双根（内部 files 优先，其次 adb push 的外部私有目录——此前只查内部，推好的模型被报全缺）；X-ASR `recognize` 的流在 `finally` 释放；四个引擎获取函数与音色拒绝原因里的读盘挪到 IO（StrictMode）；固定本地引擎时选别家音色会被拒绝并提示改回「自动」（此前回执「已切换」但实际换成固定音色）。
- 模型分发：Matcha 包必需文件补 `phone/date/number.fst` 与 `dict/jieba.dict.utf8`、`dict/hmm_model.utf8`（缺了日期数字读错，但此前导入照样判「就绪」）；zip 导入解压总量上限 3 GB；单文件安装先 `.old` 暂存旧文件、rename 失败恢复（此前先删旧文件，失败即丢）；自填镜像只收 https（提示文案同步）；测速只探能改写样本地址的镜像（HF 样本此前 8 个镜像探同一个 URL）。
- 不改：Range 续传无 If-Range/ETag（跨镜像 ETag 不同反而整段重下，SHA-256 兜底）、`MossTextSplitter` 单块返回归一化文本（与官方 onnx_tts_runtime.py:435 一致）、`plannedEngineId` 全不可用时回退第一个引擎（缓存行按它过滤是对的）。
- 主线程读盘（2026-12-23 补）：服务内模型文件状态改为快照 `modelFiles`——四个引擎的 `modelStatus` 在 IO 读一次，`MODEL_FILES_TTL_MS` = 5 s 过期，`publish()` 开头 `refreshModelFilesIfStale()` 异步刷新、快照变了再 publish 一次；`unavailableReason()` 与 `engineReady` 只读快照，合成失败取原因前先同步刷新一次（原因才准）；`FixedLocalEngines.syncAll`、试听与合成里的 `voiceProblem` 挪到 IO。顺带清掉同一类主线程碰盘：静音文件只拼路径（`applicationInfo.dataDir`，`filesDir` 首次访问会查目录），服务创建时在 IO 备好并预热 `filesDir` / `cacheDir`；试听输出目录、合成落盘目录与 10 分钟临时文件清理、缓存命中后的文件存在性、分段临时 WAV 的检查与删除、`target.length()`、温控采样 `monitor.sample()` 都挪到 IO；「合成完成」日志的 rtf 此前混用了单调钟 `t0` 与墙上钟 `now`（打出 11970692.00），改回同一口钟。StrictMode（debug 包 penaltyLog）实测：冷启动 + 一次试听 34 → 0，恢复播讲 12 → 0，清缓存后真实合成 4 → 0。代价：`engineReady` 最多滞后 5 s，而页面本来就自己在 IO 算就绪，没有读取方受影响。

## 四、风险与口径

- 包体与流量：683 MB 只能按需下载，不进 APK；release 仍只内置 ZipVoice + Paraformer（ADR 0016）。首次使用要等下载 + 校验 SHA-256。
- 内存：模型常驻约 1.5 GB PSS（三份外部权重 715 MB 走 mmap + 会话），长稿合成峰值 1.8 GB（模拟器实测）；声码器必须分窗解——整块解 30 s 要 4 GB，这条已由 `decodeAudio` 的分窗逻辑守住，改窗口/上下文前先看第三节。低端机吃紧，直播同开时建议只在预合成时用。
- 自回归逐帧采样 = 延迟随文本长度线性增长，不像 Matcha 那样「秒出」；模拟器 rtf 0.63–0.88（20 字）/ 0.65–0.67（145 字）。auto 顺序里它和 Matcha 谁先，等 Ace 3 真机 rtf 再定（当前顺序 ZipVoice → Matcha → MOSS → Suxin）。
- 许可证：模型卡口径为 Apache-2.0（OpenMOSS）；公开/收费分发前仍要逐项核对 MOSS-TTS-Nano 与 Audio Tokenizer 两个仓库的 LICENSE，与 ZipVoice（CC-BY-NC 训练数据限制）不同，但结论以仓库页面为准。

## 五、遗留

- 试听 rtf、续传、145 字长稿（分窗声码器）已补（见三）；仍待补：音色管理 18 个 `moss:` 行的 UI 核对、分窗声码器与整块解码的主观音质盲听（A/B 样本已放 evidence，Mac 上相关 0.98 但没用人耳听过）、并发合成的压测（单路已稳；多路排队期间曾被 lmkd 杀，修内存后没重跑）、Ace 3 真机 rtf 与 PSS。
- 主线程读盘：已清零（2026-12-23 补，见「复审修复」最后一条）；StrictMode 实测冷启动 + 一次试听 34 → 0 条、恢复播讲 12 → 0、清缓存后真实合成 4 → 0。
- `tools/tts-eval/model-audit.py` 尚未支持 MOSS（目前只跑 ZipVoice / Matcha），音质/CER 自动对比待加。
