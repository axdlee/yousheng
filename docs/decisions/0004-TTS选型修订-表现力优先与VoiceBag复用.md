# ADR 0004：TTS 选型修订——表现力优先，复用 VoiceBag 推理体系

- 日期：2026-12-19　状态：**已决策**（用户指令），主力模型待 POC-07 真机盲听定稿
- 取代：ADR 0002 中「TTS = Kokoro v1.1 默认」的结论；ASR（SenseVoice int8）不变
- 需求来源：用户 2026-12-19 00:51 修订指令；需求文档已同步为 V1.2（第 04/12/14/15/16/23/25/26/27 章）

## 背景

- Kokoro v1.1 在 Ace 3 上清晰、快（fp32 4 线程 RTF 0.893）、省内存，但只是「朗读」：没有情绪、语气与表演能力，无法支撑「有情绪、有感染力、有趣味性的声音电台」。
- 用户决策原则：**宁可牺牲一倍甚至三倍的 TTS 生成速度，也不牺牲中文语音的感染力**。应用不需要实时合成，可用「提前预合成 + 缓存 + 播放队列」抵消慢速。

## 决策

1. **Kokoro 降级为可选的低资源故障兜底**（保留 `engine/tts/KokoroTtsAdapter`，不再做语速/音调调优）。
2. **主力 TTS 候选：Ming-3.0-TTS 0.5B（蚂蚁 inclusionAI，MIT）与 CosyVoice3 0.5B（阿里）**，二选一或并存；两者若够好则不再集成其它。备选优先级：GPT-SoVITS V5 Turbo（高）、VoxCPM 1.5（高）、OmniVoice（较高）、Qwen3-TTS 0.6B Base（中）、IndexTTS 2.5（观察，手机方案不成熟）。
3. **推理体系优先复用 VoiceBag 1.3.0（AGPL-3.0，家庭自用不分发，合规）**：第一步用其本地 HTTP API（127.0.0.1）完成效果验证与对接；主力模型确定后，再把推理桥（`Android/model/<model>` + `bridge-api`）集成进有声小筑单 APP 部署。
4. **新增「AI 语音导演引擎」与「声音剧本（SoundScript）协议」**：文本模型（GLM-5.4 / GLM-5.3 Flash / 自定义）同时担任编剧与语音导演，输出与 TTS 模型解耦的结构化声音剧本；各 TTS Adapter 把剧本转成模型参数/标签；模型不支持的能力明确降级，**不得把标签读成正文**；不要过度切分语音。
5. **每栏目表演策略**（AI 生成内容时同时生成并缓存）：古典诗词 典雅沉静/舒缓/韵律断句留白；人生哲理 真诚感慨/中慢/重音余韵；冷笑话 一本正经俏皮/先慢后快/包袱反转；搞笑故事 活泼惊讶/动态/笑声感叹；温暖治愈 温柔亲切/舒缓/轻声自然呼吸；悬念故事 好奇紧张/渐变/停顿压低声音；葫芦知识 自然热情/中速/聊天感强调；怀旧故事 怀念感慨/中慢/情绪递进；猜谜 调皮神秘/分段/等待揭晓；双人对话 动态/自然交替/接话反问笑声；东方美学 从容典雅/慢/诗意留白；日常陪伴 随和轻松/自然/口语语气词。
6. **音频缓存键加入剧本哈希**：cacheKey = sha256(speechText + soundScriptJson + engineId + modelVersion + speakerId + rate + pitch + style + pronunciationVersion + format)。

## VoiceBag 事实核对（2026-12-19 读 main 分支源码，未经真机验证）

- 本地 HTTP API（`api/LocalHttpApiServer.kt`）：`GET /health`、`GET /status`、`GET /models`、`GET /result/latest`、`GET|POST /infer`、`POST /cancel`；地址 127.0.0.1，端口以 /status 为准，ADB 转发可从 Mac 访问。
- `/infer` 载荷：`backend`、`modelId`、`language`、`promptLanguage`、`text`、`referenceAudioPath`、`referenceText`、`auxiliaryReferenceAudioPaths`、`options: Map<String,String>`。
- Ming 选项（`MingSynthesisOptions.kt`）：`seed` + 五个**互斥**控制组：`speed/pitch/volume`（BASIC）、`emotion`（中性/高兴/悲伤/愤怒/恐惧/厌恶/惊讶）、`dialect`（粤语/川渝话）、`instruction`（自然语言，≤1024 字，可配 `use_reference`）、`ip`（官方音色，任务 IP）。**官方音色 `ip` 本身就是一个控制组，不能与 emotion/instruction/speed 叠加**；官方音色的情感来自 `ip` 变体（如 `灵晓声_高兴`、`灵黛嗔_厌恶`，共 93 个）。未指定控制组时走默认 TTS 任务，官方文档称该任务支持正文内副语言标签（`[Laughter]` `[Sigh]` `[Breathing]` `[Cough]` `[Uhm]` `[Surprise-ah]` … 共 14 个）；**IP 任务是否保留标签、标签会不会被读出，必须真机测试**。
- CosyVoice3 选项（`params/cosyvoice.md`）：`speed` 0.5–2.0、`top-k`、`top-p`、`seed`、`instruction`（自然语言指令）。`[breath]` `[laughter]` `<strong>` `<laughter>` 等标签是 CosyVoice tokenizer 的特殊 token，**移植版是否识别待测**。
- 运行库：ONNX Runtime / ggml / MNN；GPU WebGPU·Vulkan·OpenCL；NPU Qualcomm QNN·Hexagon HTP；Ming 桥 `ming-backend-v9`（18.5 MB zip，含 libonnxruntime 29 MB、libming-*.so）。CosyVoice3/VoxCPM/OmniVoice 需 Android 12+（Ace 3 / Ace 3 Pro 满足）。
- 作者基准（小米 14，骁龙 8 Gen 3，非独立、非直播同时）：长段 RTF VoxCPM 0.462、GPT-SoVITS V2 Pro Plus 0.511、**Ming 0.574（GPU+NPU；纯 GPU 1.055）**、**CosyVoice3 0.610（GPU）**、Qwen3 0.707、V5 Turbo 0.954、OmniVoice 1.019；Ming 冷启动短句 12.87 s，NPU 首次编译 17.53 s 并缓存约 205 MB QNN context，长段端到端 16.42 s / 19.17 s 音频。另参考 CosyVoice3-MNN 项目：热态 RTF 0.79–1.0、PSS 约 2.25 GB、仅 SM8850 验证——内存是 CosyVoice3 路线的最大风险。

## 待验证（POC-07：VoiceBag 试听对比，需手机交回后执行）

1. 在 Ace 3 安装 VoiceBag 1.3.0，装 Ming-TTS 0.5B / CosyVoice3 0.5B / VoxCPM 1.5 模型包；
2. 统一 6 段试听素材：古诗词「明月松间照，清泉石上流。竹喧归浣女，莲动下渔舟。」；人生感悟「唉，有时候啊，人这一辈子，最难的不是拥有多少东西，而是学会放下那些不属于自己的东西。」；冷笑话「哎，你知道为什么葫芦从来不着急吗？因为它肚子大，什么事情都装得下。哈哈！」；情绪转折「啊？真的吗？我还以为这件事情没希望了呢！哎呀，太好了！」；手艺人聊天「你看啊，这个葫芦最有意思的地方，不是它有多圆，而是它身上那些独一无二的纹路。每一个啊，都不一样。」；多音字断句「山重水复疑无路，柳暗花明又一村。春风又绿江南岸，明月何时照我还。」
3. 家庭盲听（媳妇参与）：像不像真人聊天、感染力、长时间听是否舒服，5 分制 ≥10 段，而非清晰度；
4. 每模型每段记录 RTF、端到端耗时、PSS、温控余量、电池温度；直播 App 同时开启时复测一次；
5. 标签与指令测试：正文内 `[Laughter]`/`[Sigh]`、`instruction`、官方 `ip` 变体音色；记录是否被读出、是否可复现（同 seed）；
6. 从 93 个 Ming 官方音色中盲选出 4–8 个，录入 VoiceProfile（含情感变体）。

## 影响与落地

- 需求文档 V1.2：第 04 章复用决策、第 12 章 F-12 增加声音剧本契约与栏目表演策略、第 14 章 TTS 候选表重排（Kokoro 降为兜底）、第 15 章音色策略、第 23 章架构（voice-director、tts adapter）、第 25 章阶段 00 加 POC-07、阶段 03 加语音导演、第 26 章 T04/T07 验收、第 27 章待确认项。
- 代码：`engine/tts/TtsEngine` 接口不变；新增 `engine/director/SoundScript`（协议）+ `VoiceDirector`（文本模型→剧本）+ 各模型 `ScriptAdapter`；新增 `engine/tts/VoiceBagHttpTtsEngine`（HTTP 实现）；`KokoroTtsAdapter` 保留为兜底；`AudioCache`/`Material` 增加剧本字段；直播中温控退让策略不变（thermal ≥ MODERATE 暂停补货）。
- 风险：VoiceBag 作为独立进程需在后台存活（ColorOS Hans 冻结，见 yousheng-coloros）；CosyVoice3 内存占用；HTTP API 无鉴权（仅本机回环，家庭自用可接受）；AGPL 仅在不对外分发时无义务。
