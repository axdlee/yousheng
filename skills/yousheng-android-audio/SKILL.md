---
name: yousheng-android-audio
description: 有声小筑的 Android 音频实现事实：Media3 MediaSessionService 双播放器（人声 SPEECH + 底乐 MUSIC）、音频焦点与闪避（ValueAnimator ramp）、按条目边界换队列、AudioTrack 级静音插入、试听播放器、ColorOS 下的并发结论与 POC-05 实测数据。改播放服务、混音、闪避、底乐、音频焦点或排查直播同机播放时读。
---

# Android 音频（yousheng-android-audio）

> 代码：`app/src/main/kotlin/com/yousheng/live/feature/playback/PlaybackService.kt`（唯一真相源）、`engine/tts/*`、`probe/audio/*`。实测数据来自 2026-12-18 一加 Ace 3 / ColorOS V16。

## 播放器拓扑
- 服务是 `MediaSessionService` + 前台服务类型 `mediaPlayback`（AndroidManifest 已声明；导出供 adb 驱动需 `android:permission="android.permission.DUMP"`）。
- 两个 ExoPlayer：**人声播放器** `USAGE_MEDIA + CONTENT_TYPE_SPEECH`，`handleAudioFocus = true`，`handleAudioBecomingNoisy = true`，`WAKE_MODE_LOCAL`；**底乐播放器** `USAGE_MEDIA + CONTENT_TYPE_MUSIC`，不处理焦点（由人声播放器统一持有焦点，底乐只做音量 ramp）。
- 播放单元是合成好的整条 wav（`AudioCache`，按 materialId+voiceId 缓存）；段内停顿 = 拼接 `ShortArray` 静音（`WavIo`，24 kHz 单声道），剧本 Pause 段与段落间停顿都这样插入，不交给模型。
- 试听（F-16）用独立 `MediaPlayer` 播 `cacheDir/preview`，不进队列、不抢焦点。

## 音频焦点与闪避
- 人声开始：`requestAudioFocus` 返回 `AUDIOFOCUS_REQUEST_GRANTED`，ColorOS 策略 `OBEY`；底乐目标音量 = 设置值 × 0.25（默认闪避深度）。
- 闪避用 `ValueAnimator`（`rampMusic(to, durationMs)`）：首次实现 `delay(16)` 循环在 ColorOS 上每步实际 ~45 ms，250 ms 目标拖到 731 ms；改 ValueAnimator 后待真机复测（POC-05 恢复段未验证：当时进程被我们自己的主线程合成 ANR 杀死）。
- 人声结束后底乐恢复 `ramp(目标, 600 ms)`；`MUSIC_ONLY` 与 `SILENCE` 走同一套音量，不改焦点。
- 实测时序：music_start → play_sample 请求焦点 granted → 255 ms 后开始压低。

## 直播同机播放（POC-01/02/06，真机待做）
- 目标：直播 App 持有录音时，本 App 的 mediaPlayback 播放仍可被直播采集（系统内录/麦克风外放两条路径分别验证）。
- 已知限制：Android 14+ 后台启动 microphone FGS 受限，仅 mediaPlayback 服务内 `AudioRecord.read` 返回 -3；录音必须由可见界面发起 microphone 类型 FGS（`PttMicService`）。`PttRecorder` 监听 `isClientSilenced` 判断麦克风被抢占。
- 结论未出前，语音控制默认关闭（设置页有说明），不虚假默认开启。

## 调试方法
- `adb logcat | grep YS/`（`RunLog.add` 环形 300 行 + `Log.i`，ColorOS 丢弃 `Log.d`）；标签：PLAYBACK / FOCUS / RAMP / TTS / PREVIEW / STAGE。
- 证据：`scripts/collect-probe.sh` 导出 `docs/testing/evidence/<时间>/`；音频文件用 `adb exec-out run-as com.yousheng.live.debug cat cache/probe/tts/<file> > x.wav`，用 SoX/FFmpeg 看峰值与时长。
- adb 驱动服务：`am start-foreground-service` + `ProbeCommands`（play_sample / music_start / set_repeat / synth_loop），锁屏时也能跑音频测试。

## 实测数据（2026-12-18）
- 样本 `sample_voice_1.wav` 14.16 s，底乐 `music_bed.mp3` 60 s；蓝牙 FreeBuds 5i 路由下 `ROUTE` 输出设备 isSink=true。
- 媒体音量曾为 0（`media volume --stream 3 --set 2` 恢复），排查无声先看音量。


## 同机直播实测结论（POC-01，2026-12-19 真机）
- 抖音视频直播 + 本应用后台播讲（云端 CosyVoice2）：直播间能听清播讲，无中断、无变小声 → 声音路径 A（直播 App 用麦克风采集外放）可行并已选定为最终路径。
- 音频焦点：抖音直播期间不申请焦点；本应用在条目边界 abandon→request 一次（1–2 s 间隔），直播不受影响。开屏短视频会申请焦点（AUDIOFOCUS_GAIN），本应用按既有策略暂时让出后 15 s 内夺回。
- 待测 POC-01b：抖音「录屏直播」能否内录设备音频（若可，则无需外放采集，音质更好）；非直播的短视频录制场景先开本应用麦是否两路都收音。
- 本地 ZipVoice 补货合成温控：Thermal Status ≥ 3（SEVERE）且本地引擎优先时才暂停，云端补货与 LLM 文字补货不受影响（Ace 3 亮屏空闲就在 1–2，MODERATE 就停太保守）。

## 底乐自动搭配（2026-12-20）
- 方案段 / 素材的 `musicHint`（如「古风」）由 `feature/playback/BedMusicPicker.pick(assets, hint)` 映射到音乐库曲子：分类或标题含提示词的曲子里收藏优先、同级随机；没写提示或没匹配则不限分类；库空返回 null（回落探针资产）。
- `PlaybackService.prefetchBedMusic()` 在会话建立 / 恢复 / 方案热切换 / `SegmentChanged` 时重选；提示没变不换曲（换曲会断一下），换曲后若底乐正在放则 prepare+play 并按播讲状态恢复音量。媒体卡片标题 = 曲名。
- 单测 `BedMusicPickerTest` 6 条；内置曲现有 7 首（见「内置底乐库」），匹配路径可在模拟器实测。

## 内置底乐库（2026-12-20，用户决定不做 AI 配乐）
- 7 首 Kevin MacLeod（CC BY 4.0）在 `app/src/main/assets/music/`（31 MB，mp3 128k，loudnorm -18 LUFS），`core/data/BuiltinMusic.kt` 定义并在 `AppGraph.ensureSeeded` 同步进 `music_assets`（id `music-builtin-01..07`，不可删）；默认垫场底乐 = 静思（Deliberate Thought）。
- 雅名/原曲名：夜琴 Meditation Impromptu 02 · 静思 Deliberate Thought · 流光 Fluidscape · 暖日 Wholesome · 午后 Lobby Time · 筝城 Guzheng City · 川火 River Fire。音乐中心底部「署名」卡可展开，许可证要求署名，不能删。
- `BedMusicPicker` 对内置曲同样按分类/标题匹配（钢琴、轻音乐、环境、欢快、古风），收藏优先；模拟器走查时现在有 7 首可测，不再只有一首。
- 音乐中心导入上限 `MusicViewModel.MAX_IMPORT_BYTES` = 50 MB，超限在拷贝阶段抛中文提示。

## 播放流水线：不断档规则（2026-12-20，ADR 0013，真机 + 云端 CosyVoice2）

- 音频缓存键 = `素材 id:音色 id`（`audio_cache`），只取决于稿子 + 音色 + 语速；主播档案 / 风格 / 栏目规则只影响写稿，不会让已有音频失效。改稿子（正文 / 分段 / 声音剧本）→ `MaterialRepository.save` 清该素材全部缓存；改音色语速 → 清该音色缓存。方案级语速变化不失效（已知限制）。
- 库存与补货只认 **当前音色** 的缓存（换音色后别的音色的缓存不算库存，否则补货循环一条都不合成）。LLM 写稿门槛看 `textReadyMs`（非简注文字估算 + 真实音频），音频不足只触发合成。
- 调度顺序：必播 → 已合成音频优先（`MaterialPool.readyAudio`，在配额之前）→ 配额 → 最久未播/随机/循环。
- 顶替补播：选中的条目没音频且不是必播 → 先播同栏目「已合成、最近 5 条没播过、最久未播」的一条（日志 `YS/PLAN 配额放宽 reason=顶替：先播现成的「X」，「Y」合成好下一条播`），服务立刻后台合成被顶替条目（`YS/TTS 顶替期间后台合成`），下一轮 `reason=合成好了，补播「Y」`；连续两轮没好 → `放弃等待`。
- 按需播放撞上补货循环正在合成的素材时等它（≤90 s），不取消重来（真机 12-20 13:00 取消 80 s 云端请求重来白等一分钟）。
- 云端 CosyVoice2 真机数据：短条 1–4 s、长稿 200 s 音频 9–60 s（同长度波动来自服务商；多段并发 3 路）；本地 ZipVoice int8 RTF 1.5–2.5 跑不过实时、两分钟触温控 3，只做离线兜底。

## 前瞻合成与后台合成计数（2026-12-20，ADR 0013 补充 7/8）

- `PlaybackService.prefetchUpcoming()`：每次 `startSpeech` 后 2 s，用 `scheduler.lookahead()`（纯函数，可单测）逐条模拟「每条都播完」往后看 4 条语音（最多 16 步，音乐/留白段也占步数；正在播的那条先标记播完；被顶替的 `wanted` 紧跟在顶替条后面），缺当前音色音频（`findCached == null`：缓存行缺失 / 签名不符 / **文件不存在**）的素材后台合成；云端 2 路并行，本地串行（`localSynth`）。日志 `YS/PREFETCH 前瞻：接下来 N 条语音都已有音频` / `前瞻合成 count=N …` / `前瞻合成完成`。
- 2026-12-23 修复的两个坑：① 旧实现手写 `repeat(4) { scheduler.next(st…) }` 却不调 `onItemFinished`，`playedThisSession` 不推进 → 调度器「已合成音频优先」每步把同一条再挑一遍 → 4 步全是它 → 记「都已有音频」；实际是会话里只要有一条现成音频（开场按需合成的那条）就再也不前瞻，每条都到边界才现合成。② `pool.readyAudio` 只在会话开始/换引擎/合成完成时刷新，「清理缓存」或外部删文件后调度一直优先挑放不出来的条目 → 现在每个条目边界（`advance()`）与每次前瞻前都 `refreshReadyAudio()`（IO 读表 + File.exists，开销可忽略）。
- 边界不 `cancel` 上一轮前瞻：正在合成的那条做完（取消会白扔几十秒 CPU），剩余条目按 `prefetchGen` 代数跳过；云端并发上限跨轮共用 `prefetchCloudSem`(2)，本地靠 `localSynth` 串行。RANDOM/SMART 顺序下预判的 4 条与实际选条可能不同，靠调度器的顶替机制（没音频的先用现成的顶替 + `advance()` 里「顶替期间后台合成」）兜底。
- 模拟器验证法：`adb shell "run-as com.yousheng.live.debug find files/audio -name '*.wav' -delete"` 清缓存 → `am start … --es debugCommand '开始播讲'` → 看 `YS/PREFETCH`：实测（ZipVoice，rtf 0.3）起播 2 s 后「前瞻合成 count=4」，第一条播完到下一条「开始播讲」只隔 1.0 s（段间隔），此前这里会多一次 47 s 的按需合成。
- 计数口径：`onDemand` 只给用户正在等的合成（按需播放 / 试听），`bgDemand` 给补货循环、焕新首批、前瞻；`live()` 看两者之和。后台合成之间不再互相让路，只有前台在等、PTT 按住、温控（本地优先且 ≥ SEVERE）时让路。
- 真机边界数据（云端，缓存命中）：播完 → 10.08 s（段间隔设计值 10 s）→ 开始播讲；笑话段 5.1 s（gap 5 s）。**用户听到的「一段段之间的停顿」大部分是段间隔底乐，不是卡顿**；要更连贯改方案段 gap（编排页）即可。
- 本地引擎真机 12-20 14:28（只用本地 + 本地克隆）：108 s 音频合成 196 s（RTF 1.81）、125 s 合成 253 s（RTF 2.03），CPU 405%，两分钟 Thermal Status 3——预取深度再大也追不上实时，这是「自动 = 云端优先」的直接证据。排查「播讲卡住」先看 `YS/TTS 合成完成 engine=` 是 cloud 还是 zipvoice。

## 叙事对白走「对话第二音色」（2026-12-20，ADR 0015）

- 第二音色只在 `rendered.any { it.role != null }` 且设置了 `settings.duoVoiceId` 时启用；role 来源三选一：`soundScriptJson` 的 `speaker`（空或「主播」= null）> `segmentsJson` 的 role > `DialogueSplitter` 切出的 `role="对话"`（素材完全没角色分段时才切；「某某说：“…”」/ 引号前是冒号或说话动词 / 引号独立成句 ≥6 字含句末标点；引用词语不切）。
- 角色分配：`role == DIALOGUE_ROLE` 固定第二音色（旁白一直是主音色）；显式 speaker 的条目「首个带角色段 = 主音色，其他角色 = 第二音色」。日志 `YS/TTS 双人对话 segments=N 主音色=X 第二音色=Y 对白段=K`（在合成前打印；被抢占的前瞻合成也会打这一行但随后跟 `合成被抢占或失败`）。
- 本地引擎先把相邻同角色同语速段合并（`mergeForLocal`）再逐段串行合成，不同角色不合并；目标文件名 `<mat>_<主音色>[_<第二音色>].wav`。
- 多音字消歧在 `spoken()` 里做，只对送 TTS 的文本；素材/去重哈希/提示词不受影响。

## 读法版本缓存作废、句间停顿、方案耗尽垫场（2026-12-20，ADR 0017）
- 缓存键不变（materialId:voiceId），但音频还取决于读法规则版本：`PolyphoneFixer.VERSION` 变化 → 服务启动删全部缓存（日志 `YS/CACHE 多音字规则升级到 vN 作废缓存=N`，状态栏「读音规则已更新，正在重新合成音频」）。双音色素材的缓存文件名必须带 `_<duoId>`，否则视为缺音频；换第二音色时旧文件删除（`YS/CACHE 换第二音色，旧缓存作废`）。
- 句间停顿 = 剧本 pauseAfterMs 或按标点补的基础停顿（句末 350 ms / 句中 150 ms）× 停顿倍率（默认 150%）；换角色至少 600 ms × 倍率。排查「停顿太急」先看 `YS/TTS` 日志里的 scale 与 segments。
- 方案可播内容播完不再直接停播：`bedOnly(2 分钟)` 底乐垫场等补货，最多 3 次，仍无新内容才 endSession(STOPPED)；`bedOnly` 必须是服务类层级函数（control 匿名对象里定义外面调不到）。
- 温控退让：`Settings.thermalGuard` relaxed(默认 ≥4)/standard(≥3)/off，只拦本地引擎的补货与前瞻合成；真机 Thermal Status 3 时电池只有 28°C，用户要求不要过严。
## 本地 TTS 输出后处理与缓存规则版本（2026-12-20，ADR 0018）
- `ZipVoiceTtsEngine.synthesize` 输出经 `AudioPost.process`（纯 Kotlin、不改采样率，每 100 s 音频约 0.1–0.2 s）；不再做峰值归一。
- 音频缓存规则版本 `PolyphoneFixer.VERSION × 100 + AudioPost.VERSION` 存 `Settings.pronVersion`，PlaybackService 启动时不一致就删文件 + 清表 + 日志「音频规则升级到 vN（读法 vN + 后处理 vM）」。
- 「电流音 / 越来越远」排查口径：先拉 `files/audio/*.wav` 看模型原始输出（段内包络、参考音频底噪 5% 分位），再看 audio_flinger Underruns；本例两者都指向模型输出。

## 方案耗尽垫场（2026-12-20，ADR 0017 第 7 条补充）
- `ProgramScheduler.next` 返回 `Step.Done`（方案所有栏目都没有可自动选的素材：简注、冷却、未审核、全部播过）不再直接停播：`PlaybackService.bedOnly(EXHAUSTED_WAIT_MIN=2, …)` 用底乐垫场 2 分钟，等补货/前瞻合成出音频后自动续播；连续 3 次（`MAX_EXHAUSTED_WAITS`）仍无新内容才 `endSession(STOPPED)`。
- 模拟器强制复现（软删 poetry/craft/thoughts 全部素材）：18:35:07 第 1/3 次 → 18:37:08 第 2/3 次 → 18:39:08 第 3/3 次 → 18:41:11 `wait=4` 结束回待命，与设计一致；真机因补货总先填满未触发。
- 垫场期间首页状态必须保留垫场说明：补货循环四处写 `statusText` 都要先加 `bedPrefix()`（垫场中「方案可播内容已播完，底乐垫场中（第 n/3 次）· 」，结束后「…垫场 6 分钟仍没有新内容，播讲结束 · 」），否则用户只看到「生成 0 条，拒绝 1 条…」不知道在等什么（走查第 76 条）。
- 排查口径：日志 `YS/PLAN 方案无可播内容 reason=… wait=n` 计数垫场轮次；`YS/PLAY 底乐段 minutes=2` 是垫场段。

## 媒体会话与系统暂停（2026-12-22 第五轮审计）
- `MediaSession` 必须绑 `ForwardingPlayer`：`play()` → `control.resume()`（按住说话期间忽略）、`pause()` → `control.pause()`。直接把 ExoPlayer 交给 MediaSession 的后果：媒体卡片/耳机键只停播放器，`phase` 仍是 PLAYING——首页显示直播中、底乐继续响、再按播放绕过 resume。
- 失去音频焦点 / 拔耳机（`onPlayWhenReadyChanged` reason = AUDIO_FOCUS_LOSS / AUDIO_BECOMING_NOISY）→ `onExternalPause(why)`：进 PAUSED、`stopBed()`、记 PAUSE 事件；焦点回来不自动续播，点「继续」。
- 人工接管把 speech `stop()` 成 IDLE，`resume()` 前要 `prepare()` 才出声。
- 合成期间被暂停/接管：音频就绪先不起底乐（先判 PAUSED/TAKEOVER 再 `startBed`），否则 600 ms 内又拉起一层；`rampMusic` 持有 `bedAnimator`，新的先 cancel 旧的。
- 停播且无在途合成/试听/预合成 → `retireIfIdle()` 退出前台服务，不留常驻通知。
- 验证手段：`adb shell cmd media_session dispatch pause` / `play`（`KEYCODE_MEDIA_PAUSE` 不走会话）；`AUDIO_BECOMING_NOISY` 是受保护广播，shell 发不了，拔耳机只能真机。

## 闪避时长与接管提醒（2026-12-22，第九轮审计）

- 底乐压低/回升的 ramp 不再写死：`Settings.duckAttackMs`（默认 250）/ `Settings.duckReleaseMs`（默认 600），语音控制页「底乐闪避」两滑杆；日志 `YS/BED … rampMs=N` 应等于设置值。
- 「我要说话」接管后 `Settings.takeoverRemindSec`（关/30/60/120 秒，默认 60）循环提醒，只改 statusText + publish，不自动恢复播讲（PRD F-19 不抢话）；离开接管态取消 job。

## 语速走播放器与跳过原因（第十轮，2026-12-22）
- 语速不再进合成参数与缓存签名（ADR 0023）：合成固定 1.0×，方案语速 × 主音色语速由 @PlaybackService.applyPlaybackSpeed@ 设 Media3 @PlaybackParameters(speed)@（夹 0.7–1.4，保音高），起播与切方案时各算一次；改语速 = 下一条即时生效、不重合成。只有对话第二音色的语速与剧本段 @speedScale@ 仍参与合成。
- 跳过事件带 @SkipReason@（USER_NEXT / PREEMPTED / MODE_SWITCH / BLOCKED / MISSING / PLAY_ERROR / STOP）写进 @play_events.reason@；「连续被跳过」只算 USER_NEXT 与 PREEMPTED，切音乐 / 留白 / 点播打断不再把素材判死，回收站素材不计。
- REPLENISH 失败有退避：撞每日 token 上限 30 分钟、其它错误 3 分钟内不再自动补货（@replenishBackoffUntil@，单调钟）。


## 音频缓存的 LRU 与写盘失败（第十一轮，2026-12-22）

- @startSpeech@ 命中缓存即 @audioCacheDao().touch(id, now)@：@trimAudioCache@ 按 @lastUsedAt@ 淘汰，此前 @touch@ 全仓没人调用，LRU 实为 FIFO（按首次合成时间淘汰，常听条目照样被删）。
- @trimAudioCache@ 的 keep 含 @currentItem@、接下来 6 条、@synthesizing@ 里的素材与 @preSynthQueue@：正在合成的不会被写完就淘汰。
- 写 wav 失败（存储满）：删半截文件、@lastSynthError = 「音频写不进存储（检查手机剩余空间）…」@、返回 null 走底乐垫场；写缓存记录失败只记日志（音频在，下次重合成）。服务 scope 带 @CoroutineExceptionHandler@，静音文件写失败 @runCatching@ 不让 lazy 初始化崩。
- @WavIo.write@ 先写 @.tmp@ 再 @renameTo@；克隆三件套（wav/txt/name）先写临时名再整体改名，失败删三件；内置底乐预览与复制音色同理。所有「写成一半也不留下半个文件」的场景都照这个做。

## 来电与音频焦点（第二十三轮，2026-12-23）
- ExoPlayer 1.11 对 AUDIOFOCUS_LOSS_TRANSIENT（来电 / 通话）不改 playWhenReady，只挂 PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS、焦点回来自己恢复；`onPlayWhenReadyChanged(AUDIO_FOCUS_LOSS)` 只对永久 LOSS 触发。状态机同步暂停要监听 `onPlaybackSuppressionReasonChanged`。
- 只听音乐 / 留白期间条目播放器仍持焦点但不出声，焦点回来不会走 onIsPlayingChanged：抑制原因清回 NONE 时若 `pausedByTransientFocus` 要补 `control.resume()`。永久丢失（别的播放器）不自动恢复。
- 不要给服务再加一份 AudioManager 焦点给底乐：同一 uid 两个请求会互抢，一进只听音乐就「其他应用抢占声音」。
- 模拟器验证法：`adb -s emulator-5554 emu gsm call 5551234` → `gsm accept` → `gsm cancel`，配 `dumpsys audio` 焦点栈与 play_events（拉 db 用 Mac 端 sqlite3，设备没有 sqlite3）。首个来电有时不触发（telephony 未就绪），以焦点栈出现 telecom GAIN_TRANSIENT 为准。

---

## 合成链路复审修复后的播放服务行为（2026-12-23）
- 试听是异步的：命令立即返回「正在准备试听」，合成好才暂停播讲；`pauseRequests` 记用户按的暂停，试听结束的自动恢复不会顶掉它。实测播讲中试听 + 4 s 后「暂停」，暂停立即执行，试听 `pausedPlayback=false`、播完不恢复。
- 前台服务：`retireIfIdle` 遇在途后台合成 / 试听 / 预合成时起 `retireWatch`，收尾后即退出（实测停止后在途合成跑完 0.2 s 后「播讲已停，服务退出」，ServiceRecord 归零；修前服务会一直留着）。
- 停止不掐在途合成：让当前这条合完进缓存；锁后面排队的补货在锁放开时判「没人要了」直接退出，不再逐个加载引擎。
- 顶替期间的后台合成走 bgDemand + `synthSerialized`（不再冒充按需合成）；补货与焕新首批合成每条合成前现查温控。
- `cacheWriteMutex`：「写文件 + 写行」与整库作废 / 按签名巡检互斥，巡检不会把正写着的行当孤儿。
- 按需合成等在途上限 10 分钟（原 90 s 会掐掉重来）；按需合成抛异常不再永久停在「合成中…」；所有引擎都读不出来的内容直接跳过并记 `SkipReason.UNREADABLE`，不垫场。
- 冒烟四段脚本（A 安装迁移 / B 三路试听 / C 清缓存开播 → 前瞻 → 停止 → 服务退出 / D 播讲中试听 + 暂停）与日志在 docs/testing/evidence/2026-12-23/tts-chain-review/fix-smoke.log；C 段停止前要等首条合成完并进入前瞻（sleep 82，首条合成 47–56 s），否则走不到在途路径。

## 音乐/留白段进度与计时（2026-12-24 修复）
- 症状：只听音乐 / 方案内音乐段在首页进度永远 `0:00` 不走、到点不推进下一段（尤其暂停过一次后永远卡死）。
- 根因两条：① `finishItem` 里调了 `tickerJob?.cancel()` 杀掉常驻进度 ticker，而 `playItem` 的 MUSIC/SILENCE 分支与 `bedOnly` 只起 `startPhaseTimer` 不重启 `startTicker()`（只有起播/播讲分支重启了 ticker）；② `startPhaseTimer(ms)` 旧写法是一次性 `delay(ms)`——暂停期间照计时，到点时若状态是 PAUSED 会跳过推进且协程退出，恢复后再也没人结束这一段。
- 修法（`PlaybackService.kt`）：① 常驻 `tickerJob` 只在服务 `onDestroy` 取消（`startTicker()` 本身幂等会取消旧 job 重启），`bedOnly` / `playItem` 确保已启动；② `startPhaseTimer` 改成 `while (isActive)` 每 500 ms 检查当前项与播放态（PLAYING / MUSIC_ONLY / SILENCE 且未暂停），用常驻 ticker 累计的「实际播放时长」`nonSpeechAccumMs >= (plannedMs ?: ms)` 判定结束 → `finishItem(skipped = false)`，暂停不累计、恢复接着算。
- 克隆/音色试听验证口径（防假通过）：试听成功本地会立刻显示「已请求用「X」念试听句」，这**不代表合成完成**。必须查 `files/cache/preview`（实际目录 `cacheDir/preview/voice_<voiceId>.wav`，mtime 为本次点击后且 size > 50 KB）与 logcat `YS/PREVIEW` 的 `音色试听 voice=... engine=zipvoice chars=... rtf=... pausedPlayback=...`（`PlaybackService.log("PREVIEW", ...)`）。模拟器首次加载 ZipVoice 模型后合成 24 字约需 8–12 s（rtf≈0.56），自动化测试点完试听立刻退出 Activity 会让空闲服务 `retireIfIdle()` 销毁并取消合成，导致 preview 目录为空；测试必须轮询等产物（上限 90 s）。

## queue_items 状态机与「接下来」投影（2026-12-25 实测修复）

- **`queue_items` 行的 status 必须反映真实播放状态**：`playItem` 统一 upsert `status=PLAYING` 的行（不再只写 PENDING 等 finishItem 才改）；缓存命中直接 `startSpeech` 时调 `QueueDao.markPlayingAudio` 回填 audioPath/durationMs/audioState=READY，SQL 限定 `WHERE status IN ('PENDING','PLAYING')`，防止异步落库把刚被跳过的行改回 PLAYING。
- **会话结束/崩溃收口**：`markInterrupted` 必须同时收口 `'PENDING'` 和 `'PLAYING'`（旧版只改 PLAYING，留下一堆 PENDING 僵尸行）。
- **只听音乐 / 留白也要落库**：`bedOnly()`（`musicOnly` 与耗尽垫场共用）和 `silence()` 构造好 `QueueItem(kind=MUSIC/SILENCE, status=PLAYING)` 后必须 `queueDao().upsertAll`，否则 DB 查当前 PLAYING 为空、结束时 setStatus 更新 0 行（已在 D3/D5 实测验证）。
- **待播插播入队即落 `queue_items`（`status=PENDING`）**：`insertItemsWithIds` 生成 `QueueItem` 后立即 `pendingInserts.addAll` 并 `db.queueDao().upsertAll`；`advance()` 弹出交给 `playItem` 时改 `status=PLAYING`；`CANCEL_INSERT` 撤回走 `skipIfPending` 改 `SKIPPED`。所以「待播插播有没有落库」可直接查 `queue_items WHERE status='PENDING'`，首页「接下来」仍以 `snap.upcoming` 为唯一 UI 数据源。
- **`removeQueueItem` 必须原子**：走 `QueueDao.skipIfPending(id)`（`UPDATE ... SET status='SKIPPED' WHERE id=:id AND status='PENDING'` 看影响行数）+ 移除 `pendingInserts` + IO 后复查 `currentItem?.id == itemId`，绝不「先读 status 再无条件 setStatus」（TOCTOU 会把刚开播的 PLAYING 覆盖成 SKIPPED）。
- **首页「接下来」唯一数据源是 `PlaybackSnapshot.upcoming`**（`QueueProjection.buildUpcoming`：`pendingInserts` 快照在前 `removable=true`，不足 5 条用 `scheduler.lookahead` 模拟推进补预告 `removable=false`）。UI 不许再直接订阅 `queue_items` 过滤 PENDING；「从队列移除」按钮只在 `u.removable && u.queueItemId != null` 时画。
- **`position` 单调递增**：用服务侧 `positionSeq`（`QueueProjection.nextPosition`），新会话/结束归零、恢复会话用 `maxPosition` 初始化；不要用 `currentItem?.position + 1`（`finishItem` 置空 currentItem 后全变 0）。`materialById` 先查 `materialCache`（含 pool 外插播素材），避免插播标题回退显示成方案名。


## 2026-12-25 推进守卫（PlayAdvanceGuard）与 AFTER_ITEM 边界原子消费
- **事故链（模拟器 logcat 实证，真机本地慢 TTS 会放大成灾难）**：旧 `advance()` 用 `advanceMutex.tryLock()` 后在 `finally` 才解锁，锁跨越整个 `playItem`（含按需 TTS 合成几分钟）。恢复会话起播未缓存稿 → 合成在途时用户「跳过」→ `finishItem` 置 `currentItem=null` 但不取消合成协程 → 段间 `delay(gap)` 后的 `advance()` 撞锁打印 `W/YS/Service: advance 忙，忽略重复推进` 被吞 → 旧云端/本地合成回来后因 `currentItem?.id != item.id` 退出 → `phase=PLAYING` 且 `currentItem=null` 空转 **4.6 秒无任何推进**；期间「插播两个笑话」因 `playbackAdvancing()=true` 收进 `afterItem` 承诺「播完后执行」；再「跳过」走 `currentItem == null` 分支直接 `advance()` 而旧 `advance()` 从不调 `onItemBoundary()` → **排队的 AFTER_ITEM 石沉大海，既不执行也不回执**。
- **铁律（改 `PlaybackService` 推进/播放入口前必读）**：
  1. `advanceMutex` **绝不跨 `playItem` / TTS 按需合成持有**！只锁「入口 `shouldSelect` → `dispatcher.onItemBoundary()` 原子消费 `afterItem` → 复查 `shouldSelect` → `chooseNextItemLocked()` 选条 → `claimItem` 占位 `currentItem`」，释放锁后再在主线程非挂起切换 `playJob` 调 `playItem(chosen, playGenToken)`（`engine/playback/PlayAdvanceGuard.kt` `selectAndClaim`）。
  2. **可取消 `playJob` + 代次防复活**：`playItem` / `startSpeech` 的所有起播点（含缓存命中、等 in-flight、按需合成返回、`setAudio` 后）先查 `playAdvanceGuard.canPlay` / `canStartSpeech`（要求协程 active、`currentItem?.id == item.id`、`gen` 未变）；`startSpeech` 用 `item.copy(...)` 绝不再写 `(currentItem ?: item)`（否则 `currentItem` 被清空后会复活旧条目）。
  3. **`finishItem` 进入即 `currentItem = null; cancelOngoingPlay()`**（取消 `playJob`（`excludeJob` 排除调用者自身协程 Job）、`synthGen++`、`cancelLocalEngines()`），再写库；`onDestroy` 调非挂起 `stopPlayJob()`。
  4. **`finishItem(advance=true)` 不在 `delay(gap)` 前提前 drain `afterItem`**：先 `delay(gap)` 再 `advance()`，让留白期 `afterItem` 留在队列里可被 `undo` 干净取消；推进时由 `advance()` 在锁内原子消费 `afterItem`（插播进 `pendingInserts`，紧跟着在同一次 `chooseNextItemLocked()` 的 `pendingInserts.removeFirstOrNull()` 弹出，先于普通调度第一条播出）。
  5. **`finishItem(advance=false)` 不另起协程 drain**：调用方必须自理——`musicOnly` / `silence` 铺好段后调 `drainAfterItemAsync()`；`insertItemsWithIds(now=true)` / `adjustPlan("skip_segment")` 紧跟 `advance()`（锁内消费）。注意 `Mutex` 不可重入：持锁路径里若触发嵌套 `advance()` 只会起新协程等锁，由外层完成本次推进。
  6. `afterItemQueued()`：`PLAYING && currentItem == null`（段间空档）立即 `advance()` 消费 `afterItem`（不再只处理 MUSIC_ONLY/SILENCE）；排除 `PAUSED`/`TAKEOVER`。`endSession` 取消 `playJob` 并用 `scope.launch { dispatcher.clearQueued() }`（**必须独立协程清**，调用方可能正持 `dispatcher.mutex`）。
  7. `chooseNextItemLocked()` 弹出 `pendingInserts` 后，到 `selectAndClaim` 占位 `currentItem` 之间**不得有任何挂起点**（`claimItem` 用非挂起同步 lambda 占位），否则插播弹出后被抢占会丢插播。
- **单测与 E2E 工具**：`PlayAdvanceGuardTest`（6 条，覆盖慢合成 `NonCancellable` 下跳过立即推进、`currentItem` 未空不消费 AFTER_ITEM、选条挂起期间改 phase 不覆盖占位、FIFO 顺序、间隙撤销不执行、缺货 FAILED 回执）。`tools/testing/mock-tts.py` 支持运行时控文件 `YS_TTS_CTRL_FILE`（默认 `/tmp/ys-mock-tts-ctrl.json`）`{"slowMatch":"子串","slowSec":12}`，命中子串的请求在 `_LOCK` **之前** sleep（不占全局锁，其它请求照常快回），专门用来测「慢合成中跳过/插队」。
