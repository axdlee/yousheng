# 有声小筑（YouSheng）— Coding Agent 协作约定

> 本文件是所有 Coding Agent 接续开发的入口。需求唯一来源：`docs/有声小筑.产品需求与技术实施方案 V1.2.docx`（V1.1 + 2026-12-19 TTS/ASR 选型修订；纯文本版 `docs/PRD-V1.2.txt`；由 `scripts/prd-make-v12.py` 从 V1.1 生成，改需求先改脚本再重跑）。

## 项目概况
- 中文名「有声小筑」，英文名 YouSheng，根目录 `yousheng/`，正式包名 `com.yousheng.live`，Debug 包名 `com.yousheng.live.debug`（同机共存，便于分别 dumpsys）。
- 用途：家庭自用的「AI 主播」Android 应用——离线 TTS 播讲 + 背景音乐 + 本地 ASR 语音指令，可在直播（抖音/视频号等）时作为同机声源。
- 设备：开发调试机 一加 Ace 3（骁龙 8 Gen 2）、正式机 一加 Ace 3 Pro（8 Gen 3），均 ARM64 / ColorOS。只针对这两台深度适配。
- 开发机：Mac mini M4（macOS）。

## 技术栈（阶段 00 基线，详见 docs/decisions/0001）
- Kotlin 2.3 + Jetpack Compose（BOM 2026.03）+ Material3 + Navigation 3；AGP 9.0.1 / Gradle 9.1 / JDK 21（Android Studio 内置 JBR）。
- minSdk 31 / targetSdk 36 / compileSdk 36；仅 arm64-v8a。
- 媒体：androidx.media3 1.11（ExoPlayer + MediaSessionService）；前台服务类型 mediaPlayback。
- 端侧 AI（ADR 0002/0004/0005/0008/0010）：TTS **云端 CosyVoice2 优先 + 本地 ZipVoice-Distill INT8 兜底**（ADR 0010 修订：Ace 3 真机实测本地 RTF 1.5–2.5 跑不过实时、两分钟触温控 3、int8 有底噪；本地只做离线/失败兜底）：`ZipVoiceTtsEngine`（sherpa-onnx AAR 2.0.4，encoder/decoder int8 + vocos_24khz，num_steps 默认 3 = 约 0.9–1.0 倍实时（语音控制页 `zipSteps` 可切 2/3/4：2 步 0.75 倍实时、4 步 1.2–1.4；12-20 晚用户要求 2→3）；引擎输出经 `AudioPost` 后处理（ADR 0018：去毛刺 → 门限 + 8 kHz 自相关周期性有声判定 → 短语响度归一 + 慢速自动增益抬回句中「越说越远」的下坠 → 扩张器压停顿底噪 → −18 dBFS 归一 → 软限幅；真机原始输出里句中 1–2 s 掉 20 dB、噪声参考音色底噪被克隆，都是模型输出本身，与播放无关）；模型 `models/zipvoice-distill-int8` 197 MB，`scripts/fetch-models.sh` 组装；零样本克隆，音色 = `files/voices/<id>.wav|.txt|.name` 用户导入的参考音频 + 一字不差的参考文本，模型包 test_wavs 只作基准）；`CloudTtsEngine`（OpenAI 兼容 `/audio/speech`，预设硅基流动 FunAudioLLM/CosyVoice2-0.5B）为兜底/可选；`Settings.ttsEngine = auto|zipvoice|cloud`，auto = 音色家族优先（选了云端音色先云端、本地克隆先本地），无固定音色时云端优先；本地补货/前瞻合成在系统 Thermal Status 达到 `Settings.thermalGuard`（relaxed 默认 ≥4 / standard ≥3 / off，语音控制页可选）且本地引擎优先时暂停，云端补货不受影响；句间停顿 = 剧本停顿或按标点补的基础停顿（句末 350 / 句中 150 ms）× 停顿倍率（默认 150%）；本地引擎参数可在语音控制页调：`Settings.zipThreads`（默认 4，真机实测 4 最优：2/6/8 线程 RTF 1.69/1.50/1.98 vs 4 线程 1.23–1.40）与 `Settings.zipSteps`（默认 3；2 步 0.75 倍实时、3 步约 0.9–1.0 倍、4 步 1.2–1.4，句内漂移由 AudioPost 兜住），改了即重载引擎（阶段00记录「ZipVoice 线程数与步数基准」）；TTS 里的「呲啦」电流音已定位为 ZipVoice int8 合成信号自身毛刺（audio_flinger 我方 track Underruns=0），不是播放管线问题；双人对话第二音色可跨家族各用各的引擎，失败 45 s 冷却互为回退，全部不可用底乐垫场；CosyVoice3 / Kokoro / VoiceBag 已移除（归档 docs/archive/local-tts-removed-2026-12-19.tar.gz）；ASR **Paraformer-Small int8**（ADR 0005 修订，POC-08 真机 135 条定稿：CER 0.037、40 ms/句、缺模型时回退 SenseVoice；默认不预加载，按住说话时加载）；推理 ONNX Runtime CPU。**模型随 release APK 内置**（ADR 0016：ZipVoice + Paraformer 共 288 MB 在 assets/models，首启 `BundledModels.ensure()` 只复制缺失/大小不符的文件，幂等；debug 默认不带，`-PysBundleModels=true|false` 强制；`scripts/bundle-models.sh` 从 models/ 克隆并校验）。送 TTS 前做**多音字消歧**（`PolyphoneFixer`，ADR 0015/0017：上下文正则层（干 gān/gàn、地→的、教 jiāo、中 zhòng）+ 词典核对过的词级同音替换（v2/v3 共约 300 条，`tools/tts-eval/polyphone-gen.py` 生成、`polyphone-audit.py` 核对，替换字必须在 ZipVoice lexicon 里且单字读法等于目标）+ 副词「地」→「的」，只改送 TTS 的文本；**规则带版本号 `PolyphoneFixer.VERSION`（当前 5），改任何规则必须 +1**；没有同音字可替换的读法（「得」děi：那得/就得/得看…）走补充词典 `app/src/main/assets/tts/lexicon-extra.txt`（`tools/tts-eval/lexicon-extra-gen.py` 生成，`ZipVoiceTtsEngine.mergedLexicon` 首次与模型词典合并，改了要 `LEXICON_EXTRA_VERSION` +1；Suxin-Light 由 `SuxinLexicon.convert` 把同一份补充词典转成它的格式、排在模型词典之后同名覆盖，第七轮审计）；音频缓存规则版本 = `PolyphoneFixer.VERSION × 100 + AudioPost.VERSION`（当前 502），播放服务启动时与 `Settings.pronVersion` 不一致就作废全部音频缓存；ZipVoice 中文 G2P 完全靠词典，单字 20924 个覆盖全部生僻字，不做生僻字映射表；**送引擎前做文本归一 `engine/tts/SpokenText`（2026-12-22 第六轮）**：`clean` 给所有引擎（剥 Markdown/emoji/URL、「——」「…」归中文标点），`localize` 只给本地引擎（数字/百分比/温度/范围/分数/年份与手机号逐位→中文，ABBR 表与 ≤4 字母逐字母，更长英文词丢弃并 Log.w）——ZipVoice 词典里没有数字字母，OOV 会被静默吞掉，实测「2024年他50岁」曾读成「年他岁」；本地模型对轻声/语气词表现弱是模型问题，规则救不了）；**叙事对白走「对话第二音色」**（ADR 0015：`deriveScript` 保留 speaker；`DialogueSplitter` 把「某某说：“…”」切成 role=对话 段，旁白主音色、引号对白第二音色；ADR 0017：配置了第二音色时 `GenerationRequest.duoHost` 让 LLM 写「主播/搭档」交替稿，搭档固定第二音色，换角色间隙 ≥600 ms × 倍率，双音色缓存文件名必须带 `_<duoId>`）。模型不入库（源码），云端/LLM Key 只存在设备 Keystore，绝不写进仓库。
- 云端 LLM：**OpenAI 与 Anthropic 双协议**（engine/ai/LlmClient，`LlmProtocol`），AI 设置页 13 个国内/国外预设 + 自定义服务商（engine/ai/LlmProviders），可「拉取模型列表」后选择（`listModels` 读 `/models`，缓存 ≤500 条，`ModelPickerSheet`）；默认智谱编码套餐 **glm-5.3-flash**（用户口径：glm-5.4 思考太慢）；**生成是应用级后台作业**（engine/ai/AiJobRunner + dataSync 前台服务 feature/ai/AiJobService + 进度通知「全部取消」）：创作室生成/改写、素材页整库写成节目稿、首次引导初始化都走它，退出页面/切后台不中断；取消时正在飞的 HTTP 打断不了但结果丢弃；SSE 流式输出 + 90 s 卡住检测（ADR 0014）、生成超时下限 480 s、max_tokens 下限 1000+4200×条数（≤32000）、截断自动翻倍、严格 JSON 失败逐条宽松恢复、截断 JSON `JsonSalvage` 保留完整 item / max_tokens 翻倍重试、失败全文落盘 files/ai-failures（详见 skills/yousheng-content-engine）。
- 讲解口径（用户 12-20 要求）：诗词/典故等只有原文的条目是「简注」，不直接播；素材页「待讲解」筛选 + 「AI 写成节目稿」（整库按栏目/条数/风格，或编辑页就地起草），产物进「未审核」，源标「已讲解」；全部页面说明文字改为标题旁「?」按需展开。
- 权限（F-25，已用 aapt2 核对 release APK）：INTERNET 仅用于云端 LLM；RECORD_AUDIO + microphone FGS 仅语音功能；FOREGROUND_SERVICE_DATA_SYNC + dataSync FGS 仅 AI 生成后台作业；浮窗可选；无账号/遥测/定位/存储权限，文件走 SAF。

## 常用命令
```bash
scripts/fetch-models.sh        # 下载模型（含 sha256）
scripts/build-install.sh      # assembleDebug + 覆盖安装 + 推模型 + 启动（SKIP_MODELS=1 跳过推模型）
scripts/push-models.sh        # 仅推送模型到 /sdcard/Android/data/com.yousheng.live.debug/files/models/
scripts/device-info.sh        # 型号/系统/SoC/OPLUS 版本/温控/内存
scripts/collect-probe.sh      # 收集证据到 docs/testing/evidence/<时间>/
./gradlew assembleDebug       # 仅构建
scripts/make-launcher-icon.py  # 从 design/assets/icon-cand-c.png 重生成全套启动图标（需 Pillow，用 DSH runtime python 在项目根跑）
scripts/build-native.sh      # 交叉编译 CrispASR + JNI 桥到 app/src/main/jniLibs/arm64-v8a（FORCE=1 重编 CrispASR，约 10 分钟）
scripts/import-pack.sh        # 推送素材包并触发 App 自动导入（scripts/import-pack.sh <serial> content/poetry/poetry-001.json）
uv run tools/content/build-poetry-pack.py   # Mac 端：从 chinese-poetry 生成诗词素材包（见 tools/content/README.md）
scripts/soak-monitor.sh       # POC-06 长跑采样（每分钟一行 CSV）
scripts/poc07-voicebag.sh     # POC-07 VoiceBag 试听批量合成（adb forward + /infer）
scripts/poc08-make-wavs.sh    # POC-08 指令集 → macOS 合成 16k wav 到 models/downloads/poc08
./gradlew testDebugUnitTest   # 单元测试（212 个，含 SpokenTextTest 文本归一 10 条、SuxinLexiconTest 补充词典转换 3 条、TimeMentionTest 钟点与问候语 5 条、ModelDownloadManagerTest 下载器 3 条，含 RemoteControlServerTest 遥控配对/令牌/限速/文字指令 10 条、LlmFriendlyErrorTest AI 失败友好文案 4 条、DispatcherTest 预合成 force / 点播 1 条 / 撤销令牌与可撤销切阶段切方案 1 条、LimitPagerTest 分页 2 条、AudioPostTest 后处理 5 条 + AudioPostOfflineTest 真机 WAV 离线对比、LexiconExtraTest 补充词典格式、PolyphoneFixerTest 干上下文/转转/选中/倒/第二版规则、TimeMentionTest 钟点软化与时段判定、SoundScriptRendererTest 换角色间隙与基础停顿、LlmClientTest JSON 截断修复、含 BundledModelsTest 3、DialogueSplitterTest 7、PolyphoneFixerTest 5、含 LlmClientTest 流式 SSE 3 条、调度器已合成优先/顶替补播 SchedulerTest、音色禁用态 VoiceCatalogDisabledTest（含停用克隆真实原因/修好即恢复 3 条）、 LlmClientTest 双协议/模型列表、播放历史统计 HistorySummaryTest、今日主题/栏目规则解析 CreativeAssistantTest、 129 条指令集文本预演 CommandSetBenchmarkTest、ProfileAssistantTest、带限重采样 PcmDecoderTest、LocalCommandParserTest 句尾标点兼容、ModelImporterTest、ContentSpecTest、底乐自动搭配 BedMusicPickerTest、云端克隆接口 CloudTtsEngineTest 5 条；app/build.gradle.kts 开了 unitTests.isReturnDefaultValues，引擎里的 android.util.Log 在 JVM 测试里不抛）
# 模拟器填字：Gboard 促销层会吞掉 input text，先 ime disable com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME（测完 ime enable/ime set 恢复），再 input text（仅 ASCII，空格 %s）
python3 tools/testing/walk.py --serial <serial> --out docs/testing/evidence/<时间> --script tools/testing/pages.walk   # 模拟器/真机逐页脚本走查（tap=文案/scroll/shot/assert；fails>0 退出码 1；加 --pkg com.yousheng.live 走 release 包，首启先点掉通知权限弹窗）
(nohup python3 tools/testing/mock-llm.py 8787 > /tmp/mock-llm.log 2>&1 &) && adb -s emulator-5554 reverse tcp:8787 tcp:8787   # 无 Key 时起 OpenAI/Anthropic 兼容模拟 LLM（支持 GET /models；`YS_MOCK_DELAY_MS=30000` 启动可模拟云端耗时，验证后台作业/等待态；`YS_MOCK_DIALOGUE=1` 让稿子开头带「某某说：“…”」并换种子，验证对话第二音色；启动后用 curl 发一次 generate 请求确认环境变量生效），App AI 设置填 http://127.0.0.1:8787 / mock-explain 即可跑完整生成链路
./gradlew lintDebug           # Android Lint（Media3 UnstableApi 已在 app/build.gradle.kts 项目级 opt-in；基线 0 errors）
./gradlew assembleRelease     # Release（当前用 debug 签名，家庭自用；已装正式包后不可再换签名；v0.3.0 起默认带内置模型约 364 MB，缺 app/bundled-models 会构建失败→先跑 scripts/bundle-models.sh；-PysBundleModels=false 出不带模型的包）
scripts/bundle-models.sh    # 把 models/ 里的 ZipVoice + Paraformer 克隆到 app/bundled-models/（APFS clonefile，校验 SHA256）；改模型后重跑再 assembleRelease
adb logcat | grep YS/         # 探针日志（ProbeLog 同步输出到 logcat）
```
所有脚本支持第一个参数为 adb serial（多设备时）。

## 工程结构
```
app/src/main/kotlin/com/yousheng/live/
  YouShengApp.kt / MainActivity.kt / ui/theme/       # debug 包 autoImport 只在首次创建（savedInstanceState == null）读，旋转重建不再压栈；编辑页 VM 的 open 有「同一条已加载不重载」守卫、栏目表单缓存在 VM，旋转不丢稿；Navigation 3：NavDisplay 必须传 entryDecorators（rememberSaveableStateHolderNavEntryDecorator + rememberViewModelStoreNavEntryDecorator），viewModel() 按导航条目隔离、弹出即清（2026-12-22 走查 139：此前全落 Activity 作用域，恢复备份后列表停在旧库）；debug 包 YouShengApp 开 StrictMode（penaltyLog，基线：冷启动 6 s 内 0 条违例，设置 Flow 已 flowOn(IO)、模型就绪用 rememberLocalReadiness/produceState 在 IO 线程算）；探针服务 ProbePlaybackService 只在 app/src/debug/AndroidManifest.xml 注册，release 清单不含（aapt2 核对）；「深夜书斋」深色主题（夜 #0E0E10 / 乌木 #19191C / 金 #C9A86A / 宋体 res/font/ys_serif.otf）；ui/components/Ys.kt 共享组件库（含 YsEmptyGuide 空态引导；`YsSwitchRow` 整行 toggleable、开关本体不响应点击；`YsHelpTip` 触控 44dp 且 contentDescription 为「说明：前 20 字」；`YsField` 把 label/password 写进语义，第七轮审计）；系统媒体卡片封面 drawable-nodpi/ys_media_art.png；MainActivity 默认首页，探针入口在「更多」页
  core/model/      Enums（F-20 命令/状态枚举）、Entities（Room 实体=领域模型）
  core/data/       LimitPager（记录型长列表「加载更多」：把 LIMIT 调大一页重查，不用 OFFSET）　YouShengDatabase（Room v8：v6→v7 给 categories 加 10 个栏目规则字段（ADR 0012），v7→v8 给 voice_profiles 加 disabled 列＝音色禁用态）+ Daos（SeedDao 导入示例包）、RunLog（环形运行日志）、BackupManager（恢复前 PRAGMA integrity_check —— 快照必须 OPEN_READWRITE 打开，只读会因 FTS 倒排索引校验报 readonly，12-22 第五轮 D2 引入过这个回归；旧库先改名 .bak、新库先拷 .tmp 再改名，启动时发现主库缺失且 .bak 在就还原；voices/music 目录先拷 .tmp 再交换；清理缓存 = files/audio + ai-failures + 整个 cacheDir）、PlanCodec、SettingsRepository（DataStore；三个 Flow flowOn(IO)；Settings.onboarded 记录首次引导是否完成）、
                   SeedData（13 栏目/约 75 条/5 方案，**不再自动入库**：ADR 0019 首启不放种子，老库升级由 SamplePackUpgrade 一次性把 seed- 素材软删进回收站、删内置方案与未引用栏目；首页空库「放入示例内容」/ 栏目页「放入示例栏目」/ 方案页「导入示例方案」才手动导入；`importInto` 会先把同 id 且在回收站里的示例素材 `restoreAll` 再补缺失项，老库升级后点一次「放入示例内容」即得完整 67 条）、SamplePackUpgrade、BuiltinMusic（7 首内置底乐 assets/music，Kevin MacLeod CC BY 4.0，启动时同步进 music_assets）、TextNormalizer（sha256/simhash/时长估算）、AppGraph（单例图）
  engine/scheduler/ ProgramScheduler（F-08/F-09 调度状态机；ADR 0013：已合成音频优先置于配额之前、必播不顶替；选中的条目没音频时先播同栏目已合成的顶替（避开最近 5 条），`ScheduleState.wanted` 记被顶替条目，合成好后下一轮补播，两轮没好放弃）   engine/command/ Command + CommandDispatcher + PlaybackControl + LocalCommandParser（F-20 本地指令引擎；loadLexicon 从库读方案/栏目名，SeedData 只兜底；同义词与按钮文案对齐：「我要说话/接管」= 人工接管、「停止/停播」= 停止，「停止捕货」仍是开关）、PRE_SYNTH 预合成命令（仅 UI 用，一次 ≤60 条；force=true 先删该素材音频缓存再合成 = 「重新合成」）+ PLAY_MATERIALS 点播（仅 UI：无会话先开一场，`insertItems(now=true)` 立即结束当前条后播）
  engine/tts/      TtsEngine 接口 + ZipVoiceTtsEngine（主引擎，ADR 0010；PcmDecoder 参考音频解码）+ VoiceCatalog（原名↔雅名、引擎家族、不可用判定、ZipVoiceProfiles.sync、VoiceClone 借声音）+ CloudTtsEngine（云端兜底，ADR 0008；云端克隆 cloneVoice/deleteCustomVoice：硅基流动 multipart /uploads/audio/voice 与 /audio/voice/deletions，TtsVoice.model 记克隆所属模型 CosyVoice2 / MOSS-TTSD，合成时按音色选模型，ADR 0019）+ SoundScriptRenderer（声音剧本→引擎能力降级）+ VoicePicker（F-16 固定/随机池/AI 搭配）、DialogueSplitter（叙事对白切块，ADR 0015）、PolyphoneFixer（多音字消歧，ADR 0015）
  engine/asr/      AsrEngine 接口 + OfflineAsrEngine（sherpa-onnx 离线封装）+ ParaformerAsrEngine（主）/ SenseVoiceAsrEngine（回退）；默认不预加载，按住说话时加载、PttRecorder（16k 录音/电平/被静音检测）
  engine/model/    ModelStore / ModelPackages / ModelImporter（应用内 zip 导入、校验必需文件）/ BundledModels（APK 内置模型首启释放，progress StateFlow，ADR 0016）
  engine/inventory/ InventoryManager（30 分钟库存目标）
  engine/remote/  RemoteControlServer（副机遥控 HTTP：配对码/令牌/白名单/限速/防重复，纯 Kotlin 可单测；网页除固定按钮外有三行下拉（阶段/方案/音色，`/api/options` 需令牌）与「撤销上一步」，`/api/undo`：撤销令牌只给带逆命令的结果（切阶段/切方案/换音色/收藏/屏蔽可撤销，SKIP 不带））
  engine/preference/ PreferenceMath（跳过率）   engine/ai/CreativeAssistant（AI 建议新栏目 / 作品故事取名）
  engine/ai/       ProfileAssistant（主播档案/知识库/风格/方案一键起草）、LlmClient（OpenAI/Anthropic 双协议、SSE 流式 + 90 s 卡住检测、重试/备用/脱敏、listModels；ADR 0014；`LlmClient.friendly(e)` 把 401/404/429/5xx/连不上/超时翻成带出路的文案，所有 FAILED 写入点统一用它，含「AI 设置」的页面给「去 AI 设置」）、LlmProviders（13 预设 + 自定义）、AiActivity（统一等待态 AiActivity.ops）、AiJobRunner（应用级后台作业队列），SecretStore（Keystore）、ContentGenerator（结构化原创+去重校验；具体钟点 `TimeMention.soften` 抹掉、时段不符的稿调度时排后不停播；超时 ≥480 s、max_tokens 1000+4200×条数 ≤32000，ADR 0014）、ContentDirector（作业状态机/焕新/补货/讲解式改写 rewrite、draftFrom；产物 reviewStatus 由 autoReview 决定，默认 true = 直接入库，ADR 0016；组 GenerationRequest 时读栏目规则：篇幅/语气/禁止项/其余规则）、ContentSpec（栏目篇幅规格：诗词/典故/文化/审美 700–1200 字、感悟/手艺 500–900…；正文短于 playableMinChars = 简注，PlaybackService 候选池不自动选，除非 pinned）
  feature/playback/ PlaybackService（Media3 MediaSessionService，真相源；前瞻合成 prefetchUpcoming：起播后往前看 4 条，云端 2 并行/本地串行；onDemand 前台 / bgDemand 后台合成计数分离，ADR 0013 补充；startPreSynth 预合成队列，preSynthing 计入 live() 否则待命态被判死；云端音色表变化 cloudVoicesStale 下次重建云引擎；polySig/pronVersion 变化作废音频缓存；第六轮 2026-12-22：冷却/等待/节流/空闲释放全部走单调钟 `nowMs()`（elapsedRealtime，系统时间回拨不影响），`penalize(eng, t0)` 让第二音色引擎失败也进冷却（此前会被 PREEMPTED 无限重试），`refreshErrText` 不把 CancellationException 当失败，`reloadZipIfIdle` 同时管 ZipVoice 与 Suxin 实例、释放放 IO 线程；第五轮审计 2026-12-22：MediaSession 绑 ForwardingPlayer，媒体卡片/耳机键与焦点丢失/拔耳机都走 control.pause()/resume() 与 onExternalPause，不绕过状态机；startMutex 防并发开双会话、finishItem 进入即置空 currentItem、endSession 清插播队列；引擎线程/步数改动只记脏，reloadZipIfIdle 等无在途合成再换（原生模型 use-after-free）；retireIfIdle() 停播且无在途合成即退出前台服务，onDestroy 释放试听播放器与三个引擎实例）、PlaybackLink（UI↔服务桥）、BedMusicPicker（底乐按方案段 musicHint 自动搭配：分类/标题含提示词、收藏优先、提示不变不换曲；段没写时回退栏目规则的 musicHint）
  feature/home/    HomeScreen（F-18 子集 + F-20 文字指令栏（成功指令记入 Settings.cmdHistory，卡片下 8 个历史胶囊；「要打开方案列表吗」给 snackbar 动作直达）+ 直播阶段 + 救场助手；入口按钮含方案库/素材库/创作室/知识库/遥控/播放历史/智能偏好/诊断/数据/音乐/语音/AI 设置；播讲中显示「接下来」队列卡 = PENDING 前 5 条；库空时显示「AI 一键建节目 / 放入示例内容」引导卡）
  feature/onboarding/ OnboardingScreen + OnboardingViewModel（首次引导 5 步：欢迎 → 云端 AI（预设/测试连接）→ 主播档案一句话 AI 整理 → 一键初始化（栏目/知识库/风格/方案草案/第一批素材，AI 未配则标跳过）→ 选声音；onboarded=false 时替代主导航；首页「开播前准备」卡 + 更多「使用引导」入口（OnboardingRoute(start) 可直接跳到 INIT 步重跑；AI/档案步按钮在底部固定操作条，服务商胶囊默认只露 4 家；引导完成不再自动放示例包，ADR 0019）；见 docs/testing/首次引导-实现记录.md）
  feature/overlay/ FloatingWindow（TYPE_APPLICATION_OVERLAY 浮球/面板，按钮用 LinearLayout 居中而非 compound drawable）、PttController（按住说话状态机、silenced 静音态）、PttMicService（microphone FGS）；「按住说话」开关默认开，关闭时说话条隐藏；首页头部有显示/隐藏浮窗快捷键；面板标题点击与占麦态短按说话条都回到 App，「风格」只在服务回 APPLIED 后才前进方案游标
  feature/voice/   VoiceProfileScreen（F-16 音色管理：引擎状态三行 / 克隆入口 CloneSheet（目标芯片 本地 ZipVoice / CosyVoice2 / MOSS-TTSD；录 12 秒、选音频、本地目标可借云端预设声音；删除云端克隆连服务商账号一起删）/ 三组列表「本地克隆 · 模型自带示例 · 云端」/ 雅名 + 原名 / 不可用原因 / 「禁用·启用」芯片 → 最后一组「已禁用 · N 个」（`VoiceProfile.disabled`，禁用的不参与固定音色/随机池/AI 搭配/遥控/首页与编排选项，主音色被禁用时自动清空，服务读表走 `allActive()`）；VoiceCatalog.kt 维护原名↔雅名与家族归属，ZipVoiceProfiles.sync 统一口径：参考文本不可用只停用不删行、修好即恢复；rememberLocalReadiness(voices, key) 在 IO 线程算模型就绪与可用克隆（StrictMode）；本地克隆坏了：引擎拒绝合成、主音色自动清空 + 首页粘性红卡、直接停播不垫场、音色页「需修正」指向「编辑」）
  feature/settings/ VoiceSettingsScreen（六节：播讲引擎与云端 TTS / 本地模型状态 + 导入 zip（只收 zip，TTS 与 ASR 包都走这里）/ 多音字规则卡 PolyphoneCard / 浮窗权限 / 麦克风权限与按住说话 / 离线 ASR / 录音能力检查；12-22 恢复了被 fe7d957 误删的 UI，见走查 121）+ CloudTtsSheet（硅基流动 Key / 模型 / 预设与克隆音色 / 试听；AI 设置「播讲声音」、语音控制、音色管理、引导完成页共用，ADR 0019）、RemoteSettingsScreen（遥控配对）
  feature/remote/  RemoteControl（遥控单例：DataStore 令牌、自动启动）   feature/knowledge/ KnowledgeScreen（主播知识库，确认后进生成提示词；页首「AI 快速添加」：新增时口述 → 「AI 写成知识并加入」直接入库待确认，编辑时「AI 融进这条」把补充融进原条目不覆盖；草稿存 VM（`draftLine/styleDesc`）跳去 AI 设置再回来不丢，提示显示在对话框内；新建按标题去重并入同名条目，编辑不去重）
  feature/ai/      AiJobService（AI 生成 dataSync 前台服务 + 进度通知 + 全部取消）   feature/studio/  StudioScreen（AI 创作室，生成任务「清除已结束」、失败任务含「AI 设置」文案时给「去 AI 设置」；12-21 收敛：生成内容（今日主题选题 / 生成任务 30 条/页 / 待审核 / 最近调用 30 条/页）+「更多 AI 能力」三行链接（一句话创建节目→方案页 / AI 写成节目稿→素材页 / AI 建议新栏目→栏目管理）+ 作品故事；方案草案/改写/风格扩展入口在各自页面；生成/改写走 AiJobRunner 后台作业）   feature/settings/ AiSettingsScreen（F-12 Provider 设置/连接测试/调用记录）
  feature/history/  HistoryScreen（播放历史 + 平台数据手工录入；点时间轴里有素材的事件行弹层：重播 / 收藏 / 本场不再播放 / 编辑素材）   feature/music/  MusicScreen（音乐中心：导入 mp3/wav/flac/aac/ogg/m4a 单个 ≤50 MB、试听、收藏、内置底乐署名卡）
  feature/settings/ PreferenceScreen（智能偏好）/ DiagnosticsScreen（运行诊断）/ DataScreen（备份恢复，BackupManager 不含 Key；备份提示显示真实文件名，恢复成功回首页并显示金色提示条 PlaybackLink.info）
  feature/profile/ ProfileScreen（主播设定：BroadcasterProfile 档案 + 一句话 AI 填写 + 一键生成知识库/风格/方案，ADR 0007；含「直播阶段」编辑器：每阶段名称 / 提示 / 偏向栏目 / 多留白，默认通用四段 开场/正题/互动/收尾，ADR 0020）   feature/plan/    PlanScreen / PlanEditorScreen（F-11 编排；页头「一句话创建节目」= PlanViewModel.compose，编辑器「添加栏目 / 音乐段 / 留白段」分三种且删段先确认，低库存「去素材库」直达该栏目，页头「栏目」进 CategoryScreen/CategoryViewModel：栏目 10 项规则 + AI 补全只填空字段、每行「播放（随机 3 条点播）/ AI 写稿 / 合成语音（先弹 PlanWidgets 共享 `SynthDialog`：只补缺的 / 全部重新合成 force=true）/ 看素材 / 删除」、删除级联（素材回收站、方案去段、段删光的方案删、当前方案被删则清空）、空态「新建栏目 / 放入示例栏目」；入口还有 更多「栏目管理」与 素材页「栏目」，ADR 0019）   feature/material/ MaterialScreen / MaterialEditorScreen（F-10 素材库；批量栏 改栏目 batchMove / 播放所选 / 合成语音 PRE_SYNTH（对话框：全部重新合成 / 只补缺的）；卡片「播放」点播 + 「合成语音 / 重新合成语音」；栏目胶囊多选（`MaterialFilter.categoryIds`）、标签墙默认 12 个可展开、筛选默认收起（按钮「筛选 · N」）；选中栏目后「AI 写新内容」给该栏目写 N 条；回执统一走根级 snackbar；MaterialCategoryRoute(categoryId) 从栏目页「看素材」与方案页「去素材库」进入；编辑页有「试听与合成」卡（试听 / 合成语音 / 立即播放，先自动保存），AI 写稿不限栏目；编辑页 dirty 比对打开时的原稿（`MaterialEditorState.original`），系统返回键/返回手势与顶栏箭头一样走「放弃未保存的修改？」确认（素材/方案/栏目三页 `BackHandler`）；素材页搜索 250 ms 防抖 + Default 线程过滤，全表 Flow 只订阅一份（`vm.allLive`）；CSV 导入导出含 origin/voiceHint/musicHint，栏目悬空的导入素材归「未分类」；导出/导入解析/近似重复在 Default 线程；改稿与硬删素材先删 audio_cache 的 wav 再删行（purgeAudio），第七轮审计）
  probe/           阶段 00 探针（验证完成后冻结）：device/ report/ model/ tts/ asr/ audio/ ui/
assets/music/     7 首内置底乐 mp3（31 MB，CC BY 4.0，重做命令见 docs/testing/方向调整-实现记录.md §13）
assets/probe/      三段栏目语音样本、6 条 ASR 口令、60s 背景音乐
tools/tts-eval/    Mac 端读音工具：polyphone-audit.py（词典读法 vs pypinyin）、polyphone-gen.py（生成词级规则）、rare_chars.py（生僻字回环，uv run --with sherpa-onnx）   tools/testing/    walk.py 逐页脚本走查器（tap/tapxy/scroll/swipe/wait/shot/assert/launch/key=KEYCODE_X/type=ascii）+ pages.walk（22 页）+ model-import.walk + fill.py（按顺序往 EditText 填 ASCII 文本，每填一个重新 dump）；mock-llm.py 模拟 LLM（OpenAI / Anthropic 兼容，支持 GET /models，`YS_MOCK_DELAY_MS` 可模拟耗时）；tools/content/     Mac 端内容工具（诗词素材包）；content/poetry/ 生成的素材包（JSON，App 可直接导入）
docs/decisions/    ADR 0001–0020   dist/  交付 APK（v0.2.0 / v0.2.1 / v0.3.0 / v0.3.1 / v0.3.2 / v0.3.3 / v0.4.0 release + debug，debug 签名；发布说明见 docs/testing/发布说明-v0.3.x.md、发布说明-v0.4.0.md；v0.4.0 release 模拟器走查 22 页 fails=0，证据 docs/testing/evidence/2026-12-20/release-v0.4.0-walk/）   design/  设计稿（tokens.css / app.css / 16 屏 HTML + float.html 浮窗 / assets GPT Image 产物）；res/drawable/ys_ic_*.xml 线稿矢量图标（浮窗用，禁止 emoji 当图标）   docs/testing/ 测试方案、真机记录、首次引导-实现记录（5 步引导 + 模拟器 IME 输入坑）、阶段00–05 实现记录（阶段02 为 12-20 补记）、方向调整-实现记录、音色整理-实现记录、ZipVoice主引擎-实现记录、云端TTS唯一化-实现记录、云端TTS-接入与去Kokoro记录、POC-09-轻量TTS复评记录、证据、poc07-试听素材/盲听评分表、poc08-指令集、真机验证清单（手机交回后按序执行）、功能覆盖矩阵（PRD 页面/特色功能逐项状态与缺口）、操作体验走查与修复（177 条体验问题与根因）、全方位审计-2026-12-21（第二轮静态/安全/数据/播放/AI/交互/性能审计）、全方位审计-2026-12-22（第五轮生命周期/数据/音频/遥控/性能：38 项修 33，含 ForwardingPlayer、use-after-free、唯一索引闪退、备份校验、日志保留、StrictMode；第六轮运行时压力与内容质量 §8：文本归一、单调钟、第二音色冷却、去重闪退、旋转丢稿、系统返回确认；第七轮存储/规模/无障碍/内容质量 §9：Suxin 词典合并、恢复校验只读回归、删缓存先删文件、开关整行可点）、新用户首启体验盘查（首启问题清单、修复与模拟器验证、只配 LLM 不配云端 TTS 的行为）   GLOSSARY.md 术语表
scripts/           fetch-models（含 paraformer-zh-small / x-asr-480ms-int8）/ build-install / push-models / device-info / collect-probe / soak-monitor / poc01-live / import-pack / poc07-voicebag / poc08-make-wavs
app/src/test/       WavIoTest、TextMetricsTest、SchedulerTest、DispatcherTest、LocalCommandParserTest、LlmClientTest、ContentGeneratorTest、SoundScriptRendererTest、PlanGeneratorTest、RemoteControlServerTest、PreferenceMathTest、StageAndRescueParserTest、CreativeAssistantTest、VoicePickerTest、CommandSetBenchmarkTest、ProfileAssistantTest、engine/tts/PcmDecoderTest
```

## 阶段划分（与需求文档一致）
- 阶段 00：真机技术验证（POC-01~06 + POC-07 表现力 TTS 试听 + POC-08 ASR 三模型对比）→ 产出《阶段00-真机测试记录》与 A/B/C 声音路径决策。**当前进行中**。
- 方向调整（2026-12-19，用户提出）：TTS 选型经 VoiceBag→CosyVoice3（ADR 0006）→云端唯一（ADR 0009）→**ZipVoice 本地主引擎 + 云端兜底（ADR 0010，模拟器已验证，真机待复核）**；解读风格库 + 主播人设 + LLM 解读式播讲稿（glm-5.3-flash 口径，模拟器已跑通生成→自动入库→ZipVoice 合成）→ UI「深夜书斋」深色重做（设计稿 `design/*.html` 为准，首页/更多/根页导航 + 14 个二级页已按 Ys 组件库重做并装机）→ 去葫芦化：主播档案 BroadcasterProfile + 直播阶段泛化 + 「主播设定」页 AI 一键填写（ADR 0007，图标/插画改为纸灯 + 声波）。进度见 docs/testing/方向调整-实现记录.md。
- 阶段 01 核心播放（代码完成，待真机验证，见 docs/testing/阶段01-实现记录.md）→ 02 素材与编排（编排页、栏目规则、素材库、Navigation 3 路由、诗词素材包与自动导入已实现并真机走查通过，见 docs/testing/阶段02-实现记录.md）→ 03 AI 编导（F-12 Provider、F-13 状态机/焕新/补货、声音剧本渲染、AI 创作室、方案草案生成已实现，见 docs/testing/阶段03-实现记录.md）→ 04 直播特色与交互（本地指令引擎、文字指令、悬浮窗、按住说话 PTT 与安全降级、语音设置页已实现并通过 POC-02 真机验证（不抢直播麦；直播 App 占麦时被系统静音，浮窗提示）；双人对话第二音色、主播知识库、副机遥控已实现待真机，见 docs/testing/阶段04-实现记录.md）→ 05 完善与进化（偏好记忆、播放历史/复盘、诊断、数据管理、音乐中心（含按方案段音乐提示自动搭配）、主播人设、直播阶段、救场助手、AI 建议栏目、作品故事、F-16 音色管理（随机池/AI 搭配/试听）已实现待真机，见 docs/testing/阶段05-实现记录.md；音色克隆/高品质引擎依赖 POC-07，图片理解可选未做）。
- 手机设有锁屏凭据时 adb 无法解锁：需 UI 的验证（素材页、直播 App、POC-07/08、麦克风前台服务）必须等用户解锁；锁屏期间只能用 adb intent 驱动服务做音频/长跑测试。

## 硬性约定
1. 以需求文档为唯一主需求；不得以 MVP 为由删除已明确的功能。
2. 对无法实现或受限的功能，必须给出真实验证依据与替代方案，禁止虚假实现。
3. 直播期间直播流畅与音频稳定优先；本地推理必须有资源调度与温控退让。
4. Debug/Release 包名分离，覆盖升级必须保留用户数据。
5. 重要架构决策写 `docs/decisions/NNNN-*.md`；验证结论与已知问题写 `docs/testing/`。
6. 未经用户明确指令，绝不执行 git commit / push / 切分支 / 破坏性重置。
7. 代码注释用中文；只写有价值的注释。
8. 同一报错连续 2 次未解决即停下汇报（防死循环熔断）。
9. 真机截图只存到 docs/testing/evidence/ 作证据，不在对话里读取大图；状态判断优先用 `android_ui_tree` / `adb logcat | grep YS/` 文本。
10. 用户拿回手机期间（用户明确说明时）不得再向设备发任何 adb 操作，只做构建与文档；安装复测等用户交回后再做。
11. 日常验证一律用模拟器 `YouSheng_Phone`（serial emulator-5554，AVD 配置在 ~/.android/avd，10 GB data），手机只在必须真机的项目上由用户交回后使用。启动：`nohup ~/Library/Android/sdk/emulator/emulator -avd YouSheng_Phone -no-snapshot -no-boot-anim -gpu auto > /tmp/emulator-ys.log &`。
12. UI 以 `design/` 设计稿为唯一视觉依据（dsh 设计工作台 + GPT Image 产物），页面只用 `ui/components/Ys.kt` 组件；新屏先出 HTML 设计稿再实现。
13. 不得把葫芦/手作或任何具体主题写死进逻辑：主题、人设、阶段、示例文案一律取自 `BroadcasterProfile`（默认值可仍是葫芦手作）；需要用户填多个字段的地方都要提供 AI 一键生成入口（产物先进草稿/未确认，禁止本地伪生成）。

## 项目专属 Skills
源码在仓库 `skills/<name>/SKILL.md`（随验证结果持续更新），通过软链挂到 `~/.dsh/skills/` 供 DSH 加载：
`yousheng-device-testing`（真机调试流程与 ColorOS 坑）、`yousheng-coloros`（后台/保活/悬浮窗）、`yousheng-local-ai`（TTS/ASR 选型结论、VoiceBag API 事实、声音剧本协议、ASR 评测口径与调度）、`yousheng-content-engine`（素材包格式、筛选口径、导入链路、新鲜度/去重）、`yousheng-ui-design`（主题/页面骨架/Navigation 3 与 VM 约定/首页层级）、`yousheng-android-audio`（双播放器、焦点与闪避、静音拼接、同机直播并发结论）。

## Agent skills
### Issue tracker

Local Markdown：议题与规格以 markdown 文件存放在本仓库 `.scratch/` 下。See `docs/agents/issue-tracker.md`.

### Triage labels

沿用默认五角色：`needs-triage`、`needs-info`、`ready-for-agent`、`ready-for-human`、`wontfix`。See `docs/agents/triage-labels.md`.

### Domain docs

single-context：全仓库共用根目录一份 `GLOSSARY.md`，架构决定放 `docs/adr/`。See `docs/agents/domain.md`.