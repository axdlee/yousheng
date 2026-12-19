# 有声小筑（YouSheng）术语表

| 术语 | 英文 / 代码名 | 含义 |
| --- | --- | --- |
| 栏目 | Category | 一类内容的集合（古诗、手作知识、感悟、笑话、留白……），方案按栏目编排 |
| 素材 | Material | 一条可播内容：原文 `displayText` 与朗读文 `speechText` 分离；双人/互动素材含 `segments` |
| 方案 | ProgramPlan | 一键直播方案（静享手作、人间烟火…），由多个 `ProgramSegment` 组成，带 `revision` |
| 段 | ProgramSegment | 方案中的一个栏目块：栏目、顺序模式、条数或分钟、音色/音乐提示 |
| 队列项 | QueueItem | 调度器产出的待播条目，引用素材与其合成音频 |
| 库存 | Inventory | 已合成、随时可播的音频量（目标 30 分钟） |
| 补货 | Replenish | InventoryManager 为队列前方条目预合成的动作；受温控退让约束 |
| 调度器 | ProgramScheduler | 把方案 + 素材池 + 历史变成队列项的纯逻辑状态机 |
| 命令 | Command | UI/通知/浮窗/语音统一发出的操作契约，经 CommandDispatcher 校验执行 |
| 接管 | HUMAN_TAKEOVER / 我要说话 | 主播立即接管：暂停语音、压低音乐，手动恢复 |
| 闪避 | Ducking | 播讲时压低背景音乐（−12 dB，攻 250 ms / 释 600 ms） |
| 真相源 | Source of truth | PlaybackService 持有的播放状态；其他入口只读镜像、只发命令 |
| 精选 / 原创 | curated / ai | 素材来源；AI 原创须标注，不得伪装为精选 |
| 声音剧本 | SoundScript | 与 TTS 模型解耦的结构化表演协议：情绪/强度/风格/节奏 + 片段（speech / pause / expression / emphasis），由语音导演产出，TTS Adapter 转译为模型标签或参数 |
| 语音导演 | VoiceDirector | 阶段 03 的 AI 引擎：文本模型同时担任编剧与语音导演，按栏目表演策略为内容生成 SoundScript 并缓存 |
| TTS Adapter | ScriptAdapter / TtsEngine 实现 | 把 SoundScript 转成某个模型可接受的输入：Ming 用 ip 变体/情绪任务/正文内副语言标签，CosyVoice3 用 instruction/<strong>/[laughter]，Kokoro 仅语速；不支持的能力明确降级，不得把标签读成正文 |
| 副语言标签 | Paralinguistic tag | 模型在正文里识别的表演记号（Ming：[Laughter] [Sigh] [Breathing] …；CosyVoice：[breath] [laughter] <strong>），是否被移植版识别须真机验证 |
| 朗读指令 | instruction | 自然语言描述读法（如「像讲睡前故事一样轻声读」）；Ming 与 emotion/dialect/speed 互斥，CosyVoice3 可与采样参数并用 |
| 栏目表演策略 | Category delivery policy | 每类内容的默认情绪/节奏/断句策略（12 类，见 ADR 0004），AI 生成时写入 SoundScript |
| 本地指令引擎 | LocalCommandParser | 离线的语音指令解析层：词典（栏目/音色/音乐/方案/标签）+ 规则 + 同义词 + 参数提取，输出白名单 Command；云端 AI 只接复杂语义 |
| 热词增强 | Hotwords / keyword boosting | Transducer 解码器（X-ASR）提升专属词概率的机制；非 Transducer 模型用应用层纠错替代 |
| 指令执行成功率 | Command success rate | 语音控制验收口径：以是否执行了正确命令计，而非字面准确率 |
| 按住说话 | PTT / Push-to-talk | 悬浮窗长按录音、松手执行、上滑取消；录音期间暂停播讲、压低音乐并暂缓 TTS 合成 |
| 手作阶段 | CraftStage | 选材/制作/展示/包装四阶段，各自偏好一组栏目；切换只调本场比重并持久化，不改方案库 |
| 音色随机池 | Random voice pool | 从收藏音色中按素材 id 稳定随机选音色（同一条始终同音色以命中缓存），无收藏回退自定义 |
| AI 智能搭配 | AI voice match | 按素材 voiceHint 与标签和音色标签交集计分选音色，匹配不到回退固定音色 |
| 停顿倍率 | Pause scale | 50–200%，作用于剧本 Pause 段与段落间静音；句间停顿由 TTS 引擎按标点处理 |
| 栏目让位 | Segment deprioritization | 当前栏目跳过率 ≥ 0.6（样本 ≥ 3）且存在其他未完成栏目时先播别的栏目，记 ScheduleEvent |
