package com.yousheng.live.feature.playback

import com.yousheng.live.engine.model.LocalTtsBootstrap
import kotlinx.coroutines.flow.distinctUntilChanged
import com.yousheng.live.engine.playback.QueueProjection
import com.yousheng.live.engine.playback.filterPlayableTargets

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.ListenableFuture
import com.yousheng.live.MainActivity
import com.yousheng.live.R
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.BuiltinMusic
import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.data.Settings
import com.yousheng.live.core.model.AudioCache
import com.yousheng.live.core.model.AudioState
import com.yousheng.live.core.model.Material
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.core.model.PlayEvent
import com.yousheng.live.core.model.PlayEventType
import com.yousheng.live.core.model.SkipReason
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.SegmentUnit
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.QueueItem
import com.yousheng.live.core.model.QueueItemStatus
import com.yousheng.live.core.model.Session
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.command.Command
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.GenerationMode
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.engine.command.CommandDispatcher
import com.yousheng.live.engine.command.VoiceRejectedException
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.PlaybackControl
import com.yousheng.live.engine.command.VolumeChannel
import com.yousheng.live.engine.ai.ContentSpec
import com.yousheng.live.engine.inventory.InventoryManager
import com.yousheng.live.engine.scheduler.MaterialPool
import com.yousheng.live.engine.scheduler.ProgramScheduler
import com.yousheng.live.engine.scheduler.ScheduleEvent
import com.yousheng.live.engine.scheduler.ScheduleState
import com.yousheng.live.engine.scheduler.Step
import com.yousheng.live.engine.tts.AudioPost
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.CloudTtsErrorText
import com.yousheng.live.engine.tts.PcmDecoder
import com.yousheng.live.engine.tts.NumberSpeech
import com.yousheng.live.engine.tts.PolyphoneFixer
import com.yousheng.live.engine.tts.SoundScriptRenderer
import com.yousheng.live.engine.tts.SpeechParts
import com.yousheng.live.engine.tts.SpokenText
import com.yousheng.live.engine.tts.SuxinLightTtsEngine
import com.yousheng.live.engine.tts.MatchaTtsEngine
import com.yousheng.live.engine.tts.FixedLocalEngines
import com.yousheng.live.engine.tts.moss.MossTtsEngine
import com.yousheng.live.engine.tts.TtsCoverageVerifier
import com.yousheng.live.engine.tts.TtsFaultPolicy
import com.yousheng.live.engine.tts.TtsFaultTracker
import com.yousheng.live.engine.tts.SpeechPart
import com.yousheng.live.engine.tts.TtsCapabilities
import com.yousheng.live.engine.tts.TtsEngine
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.TtsParams
import com.yousheng.live.engine.tts.TtsSanity
import com.yousheng.live.engine.tts.ZipVoicePrep
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.engine.audio.WavIo
import com.yousheng.live.core.diag.SystemMonitor
import com.yousheng.live.engine.model.ModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * 阶段 01 核心播讲服务（真相源，ADR 0003）。
 * 所有队列项（播讲 / 只听音乐 / 留白）都经会话播放器 [speech] 播出，保证 Media3 始终持有前台与通知；
 * 背景底乐走独立 [music] 播放器，播讲时压低 12 dB（×0.25）。
 * 播放与生成解耦：当前条按需合成，后台按库存目标补货；温控到 Settings.thermalGuard 阈值（默认 ≥4 CRITICAL）即暂停本地补货。
 */
class PlaybackService : MediaSessionService() {
    // 协程里没接住的异常（IO / 编解码）只记日志：SupervisorJob 下未捕获异常会直接杀进程（第十一轮审计）
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Log.e(TAG, "播讲服务协程未捕获异常", e) })
    private val db get() = AppGraph.db
    private val monitor by lazy { SystemMonitor(this) }
    private val scheduler = ProgramScheduler(idGen = { UUID.randomUUID().toString() })
    private val inventory = InventoryManager(targetMinutes = STOCK_TARGET_MINUTES)

    private lateinit var speech: ExoPlayer
    private lateinit var music: ExoPlayer
    private var mediaSession: MediaSession? = null
    private lateinit var dispatcher: CommandDispatcher

    private var settings: Settings = Settings()
    /** 上一次看到的读法指纹；null = 进程起来后还没收到过设置。首次发射不触发核对——启动块已按落盘的指纹核对过，
     *  否则规则关着的用户每次启动都会白核对一遍（服务字段默认值是「开」，与实际设置不等） */
    private var lastPolySig: String? = null
    /** 云端 TTS 配置快照（ADR 0008 / 0009）：云端是唯一 TTS 路径，未配置则为 null */
    private var cloudCfg: CloudTtsConfig? = null
    private var session: Session? = null
    private var plan: ProgramPlan? = null
    private var segments: List<ProgramSegment> = emptyList()
    private var schedule = ScheduleState.of(ProgramPlan("id", "name", segmentsJson = "[]", createdAt = 0, updatedAt = 0), emptyList())
    private var pool = MaterialPool(emptyMap())
    private var categoryNames: Map<String, String> = emptyMap()
    private var voice: VoiceProfile? = null
    private var phase = SessionState.IDLE
    private var phaseBeforePause: SessionState = SessionState.PLAYING
    /** 来电等短暂丢失导致的暂停：焦点还回来才自动恢复（永久丢失不恢复） */
    private var pausedByTransientFocus = false
    private var currentItem: QueueItem? = null
    /** 临时插播队列：下一条播完（或 now=true 立即）后优先播出，不进入方案。 */
    private val pendingInserts = ArrayDeque<QueueItem>()
    /** 已出现过的素材快照（含方案外插播素材）：materialById 先查它，避免插播条在首页标题回退成方案名 */
    private val materialCache = java.util.concurrent.ConcurrentHashMap<String, com.yousheng.live.core.model.Material>()
    @Volatile private var positionSeq: Int = 0
    private var placeholder = false   // speech 当前播的是「准备中」静音占位
    private var statusText = ""
    @Volatile private var refreshStatusText = ""
    @Volatile private var stageNow: String = com.yousheng.live.core.model.StageRules.DEFAULT_KEY
    @Volatile private var stageLoaded = false
    private var tickerJob: Job? = null
    private var phaseTimer: Job? = null
    @Volatile private var aiRatioPending: Float? = null
    @Volatile private var lastRefreshError: String? = null
    private var replenishJob: Job? = null
    private var advanceJob: Job? = null
    private val advanceMutex = Mutex()
    /** 当前条目播放/按需合成的协程：跳过或切条目时立即取消，绝不让它跨条目占着模型；advanceMutex 不跨 playItem 持有 */
    private var playJob: Job? = null
    private val playAdvanceGuard = com.yousheng.live.engine.playback.PlayAdvanceGuard()

    private var engine: TtsEngine? = null
    /** 本地与云端引擎各自一个实例：补货与按需合成可能同时用不同引擎，不能互相释放 */
    private var zipInst: ZipVoiceTtsEngine? = null
    private var suxinInst: SuxinLightTtsEngine? = null
    private var matchaInst: MatchaTtsEngine? = null
    private var mossInst: MossTtsEngine? = null
    private var cloudInst: CloudTtsEngine? = null
    /** 云端音色表变了（音色管理页克隆 / 删除了云端音色）：下次取云端引擎时丢掉缓存实例，重新拉 voice/list */
    @Volatile private var cloudVoicesStale = false
    /** 引擎加载互斥：试听/预加载/合成可能同时要引擎，避免并发加载两份模型 */
    private val engineMutex = kotlinx.coroutines.sync.Mutex()
    /** 崩溃恢复是否已完成：ACTION_START 必须等它，否则会绕过未结束会话直接新开（2026-12-19 真机发现） */
    private val restored = kotlinx.coroutines.CompletableDeferred<Unit>()
    /** 按需合成计数（前台条目 / 试听 / 补货各占 1）：被抢占的后台任务只能减掉自己那一份，不能把前台还在等的合成判成没人要 */
    private val onDemand = AtomicInteger(0)
    /** 后台合成（补货循环 / 前瞻合成）计数：与 onDemand 分开，前台按需合成不用等后台；后台之间用 localSynth 串行本地模型 */
    private val bgDemand = AtomicInteger(0)
    private val localSynth = Mutex()

    /** 「写音频文件 + 写缓存行」与「整库作废 / 按签名巡检 / 单行作废」互斥：巡检按快照删文件时，正写到一半的那条不会落成「行在、文件没了」（复审 L1） */
    private val cacheWriteMutex = Mutex()
    private val previewing = AtomicBoolean(false)   // 试听合成进行中：不算播讲的按需合成，换音色不该取消它
    /** 试听代次：每点一次试听 +1。连点时旧的那次作废（合成结果不出声也不报错），正在合成的那一路只掐它自己用的引擎 */
    private val previewGen = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var previewEng: TtsEngine? = null   // 正在为试听合成的引擎；合成一结束就清空，免得误掐同一实例上的后台合成
    /** 试听为播讲按下的暂停：哪一代试听按的（previewGen）+ 按之前用户暂停计数是多少。试听结束且期间用户没再暂停/接管才自动恢复 */
    private val previewPause = java.util.concurrent.atomic.AtomicReference<Pair<Long, Int>?>(null)
    /** 用户（非试听）发起的暂停次数：试听期间变过，试听结束就不再自动恢复（2026-12-23 复审 H2：此前试听完会把用户的暂停顶掉） */
    private val pauseRequests = AtomicInteger(0)
    /** 合成代次：按需合成开始/换音色/停止时 +1，旧合成任务据此识别「被抢占」而不是故障 */
    private val synthGen = java.util.concurrent.atomic.AtomicInteger(0)
    /** 补货循环正在合成的素材 id：按需播放撞上时等它合成完，而不是取消掉几十秒的云端请求重来 */
    private val synthesizing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val PREEMPTED = "合成被抢占"
    private var lastNotifKey = ""
    private var lastNotifFavorite: Boolean? = null   // 上次写进媒体通知自定义按钮的收藏态
    /** 焕新产物首批音频就绪后，在下一条边界重载素材池（原子切换）。 */
    @Volatile private var poolDirty = false
    /** 按住说话期间为 true：合成循环在条目边界前等待，不起新的 TTS 任务。 */
    @Volatile private var pttHold = false
    private var itemStartedAt = 0L   // 当前条目实际开始时间，用于计算音乐/留白段被跳过时的真实时长
    private var nonSpeechAccumMs = 0L   // 音乐/留白段的已播时长（暂停时不累加，供进度条每秒走字）
    private var itemAudioMs = 0L     // 当前语音条目缓存音频的真实时长（播完统计用它，不用估算的 durationMs）
    private var musicVolumeBeforePtt: Float? = null
    private var refreshJob: Job? = null
    private var lastSynthAt = 0L
    /** 时长类判断一律用单调钟（elapsedRealtime）：系统时间被回拨/前调时，冷却、空闲释放、补货节流不会卡死或提前（第六轮审计） */
    private fun nowMs(): Long = android.os.SystemClock.elapsedRealtime()
    private var lastReplenishEl = 0L
    // 自动补货失败后的退避截止（单调钟）：每日 token 用量到顶这种今天都不会变的错，不该每 20 秒再撞一次（第十轮模拟器实测：连撞 4 次）
    private var replenishBackoffUntil = 0L
    private var engineFailLogged = false

    private val audioDir by lazy { File(filesDir, "audio").apply { mkdirs() } }
    /** 60 秒静音文件：只拼路径、不碰磁盘（silenceItem 在主线程调用）；不用 filesDir，它首次访问会检查目录是否存在 */
    private val silenceFile: File get() = File(applicationInfo.dataDir, "files/silence_60s_8k.wav")

    /** 存储满时写不出静音文件：留白段会播不出声，但不能让整个服务在初始化时崩掉；读盘写盘都在 IO 线程 */
    private fun ensureSilenceFile() {
        runCatching { if (!silenceFile.exists() || silenceFile.length() < 1_000) WavIo.write(silenceFile, ShortArray(60 * 8000), 8000) }
            .onFailure { Log.e(TAG, "静音文件写失败，留白段可能无声", it) }
    }
    private var bedMusicItem: MediaItem? = null
    /** 当前底乐是按哪条音乐提示选的（方案段 musicHint，如「古风」）；提示没变就不换曲 */
    private var bedMusicHint: String? = null

    /** 底乐：库里按当前栏目音乐提示选中的曲子（会话建立/换栏目时预取），缺省回落到探针资产。 */
    private fun bedMusic(): MediaItem = bedMusicItem ?: bedMusicFallback()

    private fun bedMusicFallback(): MediaItem =
        MediaItem.Builder().setUri(BuiltinMusic.defaultBed.assetPath).setMediaMetadata(MediaMetadata.Builder().setTitle("只听音乐").setArtist("有声小筑").setArtworkUri(mediaArtUri).build()).build()

    /**
     * 音乐「自动搭配」：取当前栏目的 musicHint，在音乐库里找分类或标题含该词的曲子，收藏优先、其次随机；
     * 没写提示或没有匹配则不限分类；库里没有曲子就沿用探针资产。提示没变时不重选，避免播讲中途换曲。
     */
    private suspend fun prefetchBedMusic(force: Boolean = false) {
        val seg = segments.getOrNull(schedule.segmentIndex)
        // 优先用方案段的音乐提示；段没写就用栏目规则里的音乐提示（PRD「每个分类可定义：音乐」）
        val hint = seg?.musicHint?.trim()?.takeIf { it.isNotEmpty() } ?: seg?.categoryId?.takeIf { it.isNotEmpty() }?.let { cid ->
            withContext(Dispatchers.IO) { db.categoryDao().byId(cid)?.musicHint?.trim()?.takeIf { it.isNotEmpty() } }
        }
        if (!force && bedMusicItem != null && bedMusicHint == hint) return

        val asset = withContext(Dispatchers.IO) { BedMusicPicker.pick(db.musicAssetDao().all(), hint) }
        if (asset == null) {
            if (bedMusicItem == null) music.setMediaItem(bedMusicFallback())
            return
        }
        // 表里只存文件名（内置底乐是 asset:/// 路径）：绝对路径含包名，换包恢复备份后会指到别人的目录（第十轮审计）
        val uri = if (asset.path.startsWith("asset://")) asset.path else File(File(filesDir, "music"), asset.path).toURI().toString()
        val changed = bedMusicItem?.localConfiguration?.uri?.toString() != uri
        bedMusicItem = MediaItem.Builder().setUri(uri).setMediaMetadata(MediaMetadata.Builder().setTitle(asset.title).setArtist("有声小筑").setArtworkUri(mediaArtUri).build()).build()
        bedMusicHint = hint
        if (!changed) return
        val wasPlaying = music.isPlaying
        music.setMediaItem(bedMusicItem!!)
        // 播讲中途换栏目（提示变了）：底乐换曲后接着放，音量与播讲状态对齐
        if (wasPlaying) { music.prepare(); music.play(); music.volume = if (speech.isPlaying) bedDucked() else bedFull() }
        log("BED", "选底乐", mapOf("hint" to hint, "track" to asset.title, "category" to asset.category, "resumed" to wasPlaying))
    }

    // ------------------------------------------------------------------ 生命周期

    override fun onCreate() {
        super.onCreate()
        speech = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply { addListener(playerListener) }
        music = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply { repeatMode = Player.REPEAT_MODE_ONE; volume = 0f }
        // 系统媒体卡片 / 耳机键的播放暂停走服务状态机（第五轮审计 A1/B1/L7）：直接绑 speech 时，通知栏暂停只停了播放器、
        // phase 仍是「播讲中」，在途合成完成后会自己恢复出声；播放键恢复不重起底乐、不记 RESUME；按住说话期间人声会压过录音
        val sessionPlayer = object : androidx.media3.common.ForwardingPlayer(speech) {
            override fun play() { if (pttHold) return; scope.launch { control.resume() } }
            override fun setPlayWhenReady(playWhenReady: Boolean) { if (playWhenReady) play() else pause() }
            override fun pause() { scope.launch { control.pause() } }
        }
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setId("playback")   // 同进程还有探针会话：Media3 1.11 要求会话 ID 唯一，空 ID 第二个会话会直接崩溃
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(sessionCallback)
            .setCustomLayout(notificationButtons(false))
            .build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).setChannelName(R.string.notif_channel_playback).build())
        // Media3 只管理已 addSession 的会话：不加的话媒体通知永远不会替换自建的「正在准备播讲」通知（真机 2026-12-19 09:40 实测）
        mediaSession?.let { addSession(it) }
        // 留白段要播的静音文件：服务一起来就在 IO 线程备好，主线程只拿路径；顺带把 filesDir / cacheDir 首次访问（查目录、建目录）也放在这里
        scope.launch { withContext(Dispatchers.IO) { ensureSilenceFile(); filesDir; cacheDir } }
        startTicker()
        // 多音字规则升级（ADR 0017）：旧缓存是按旧读法合成的，整体作废、按新规则重合成；这是用户听到「改了规则还是旧读法」的根因
        scope.launch {
            val cur = com.yousheng.live.core.data.AppGraph.settings.settings.first()
            // 缓存规则版本 = 读法版本 × 100 + 音频后处理版本（ADR 0018：响度/去毛刺改了也要重合成）
            // 这里只管后处理链（AudioPost / 云端响度归一）：它变了所有缓存都作废。读法规则的版本变化走下面的按签名核对，不再整库作废
            val rule = com.yousheng.live.engine.tts.AudioPost.VERSION * 100 + com.yousheng.live.engine.tts.AudioPost.CLOUD_NORM_VERSION
            if (cur.pronVersion != rule) {
                // 与「写文件 + 写行」互斥（cacheWriteMutex，复审 L1）：删文件按快照来，正写着的那条要么在拿锁前排干净、要么在锁后完整写下
                val old = cacheWriteMutex.withLock {
                    val rows = db.audioCacheDao().all()
                    // 规则升级可能有几百个文件：删文件放 IO 线程，服务主线程只做状态切换（第五轮审计 L8'）
                    withContext(Dispatchers.IO) { rows.forEach { c -> runCatching { File(c.path).delete() } }; db.audioCacheDao().clear() }
                    rows
                }
                com.yousheng.live.core.data.AppGraph.settings.setPronVersion(rule)
                log("CACHE", "后处理规则升级到 v$rule（后处理 v${com.yousheng.live.engine.tts.AudioPost.VERSION} + 云端响度 v${com.yousheng.live.engine.tts.AudioPost.CLOUD_NORM_VERSION}），作废全部音频缓存", mapOf("作废缓存" to old.size))
                statusText = "音频规则已更新，正在重新合成音频"; publish()
            }
            // 读法规则 / 内置规则版本 / 补充词典版本变了（首启盘查 ⑨）：按签名逐行核对，只作废真的受影响的条目；指纹落盘，服务重启不会重复核对
            if (cur.polySig != polySigOf(cur)) {
                revalidateAudioCache("读法规则已改", cur)
                com.yousheng.live.core.data.AppGraph.settings.setPolySig(polySigOf(cur))
            }
        }
        dispatcher = CommandDispatcher(control)
        PlaybackLink.attach(dispatcher)
        scope.launch {
            AppGraph.settings.settings.collectLatest { s ->
                val prevThreads = settings.zipThreads
                val prevSteps = settings.zipSteps
                val prevVoiceId = settings.voiceId
                val prevTtsEngine = settings.ttsEngine
                val prevSig = lastPolySig
                lastPolySig = polySigOf(s)
                settings = s
                aiRatioPending?.let { p -> if (kotlin.math.abs(s.aiRatio - p) < 0.001f) aiRatioPending = null }
                // 直播阶段：当前 key 不在生效的阶段里（旧版「选材」等手作 key，或阶段被删）就按设置里的上次选择回退
                val liveStages = com.yousheng.live.core.model.StageRules.of(s.profile)
                if (!stageLoaded || liveStages.none { it.key == stageNow }) {
                    stageNow = liveStages.firstOrNull { it.key == s.craftStage }?.key ?: liveStages.firstOrNull()?.key ?: com.yousheng.live.core.model.StageRules.DEFAULT_KEY
                    if (!stageLoaded) log("STAGE", "恢复上次直播阶段", mapOf("stage" to stageNow))
                    stageLoaded = true
                }
                if (prevSig != null && prevSig != polySigOf(s)) scope.launch { revalidateAudioCache("读法规则已改", s); AppGraph.settings.setPolySig(polySigOf(s)) }
                // 线程数或步数改了都要重载引擎（构造时固定）。有合成在飞时不能 free 原生模型（use-after-free）：只记脏，等空闲再换（第五轮审计 L1）
                if (s.zipThreads != prevThreads || s.zipSteps != prevSteps) { zipParamsDirty = true; scope.launch { reloadZipIfIdle() } }
                val nextCloud = AppGraph.settings.cloudTts.first()
                val cloudChangedInSettings = nextCloud != cloudCfg
                if (cloudChangedInSettings) {
                    // Key / 模型 / 音色 / 语速变了：作废缓存的 CloudTtsEngine 并清掉失败冷却，否则保存后开播仍在用旧引擎
                    cloudVoicesStale = true
                    cloudCooldownUntil = 0L
                }
                cloudCfg = nextCloud
                publish()   // 云端 TTS 配置变化要立刻反映到首页「云端 TTS 已配置/未配置」
                com.yousheng.live.core.model.BroadcasterProfileRuntime.current = s.profile
                applyVolumes()
                maybeLeaveTtsFallback(relevantChange = prevVoiceId != s.voiceId || prevTtsEngine != s.ttsEngine || cloudChangedInSettings)
            }
        }
        // 云端 TTS 配置独立订阅（ADR 0030）：只保存 cloudTts（填 Key / 换云端音色）时 settings 主表不变，若只挂在 settings.collectLatest 里，
        // 正在运行的服务 cloudCfg 永远不刷新 → 配了 Key 仍报未配置、卡底乐垫场。这里单独收 distinctUntilChanged 保证保存即生效。
        scope.launch {
            AppGraph.settings.cloudTts.distinctUntilChanged().collect { c ->
                val changed = cloudCfg != c
                cloudCfg = c
                if (changed) { cloudVoicesStale = true; cloudCooldownUntil = 0L }
                publish()
                maybeLeaveTtsFallback(relevantChange = changed)
            }
        }
        // 一次性初始化独立于设置流：collectLatest 会在新值到来时取消上一个块，放在里面的话用户启动期间改任何设置
        // 都会把恢复/补货初始化打断且不再重跑，restored 永远不完成 → 之后点「开始」永远卡在待命（真机 2026-12-20 复现）
        scope.launch {
            try {
                val s = AppGraph.settings.settings.first()
                settings = s; cloudCfg = AppGraph.settings.cloudTts.first()
                com.yousheng.live.core.model.BroadcasterProfileRuntime.current = s.profile
                applyVolumes(); publish()
                purgeLegacyVoices(); syncCloudPresetVoices(); restoreIfPossible(); startReplenish()
            } catch (t: Throwable) {
                Log.e(TAG, "播放服务初始化失败", t)
            } finally {
                if (!restored.isCompleted) restored.complete(Unit)
            }
        }
        Log.i(TAG, "onCreate")
    }

    /** 读法指纹：内置多音字规则版本 + 补充词典版本 + 自定义规则与开关。任一项变了缓存都可能是按旧读法合成的，按签名逐行核对（2026-12-23 起不再整库作废） */
    private fun polySigOf(s: com.yousheng.live.core.data.Settings): String {
        val rules = s.polyphoneRules.trim()
        return "pf${PolyphoneFixer.VERSION}|lx${ZipVoiceTtsEngine.LEXICON_EXTRA_VERSION}|" +
            (if (s.polyphoneFix) "" else "off") + if (rules.isEmpty() || rules == "[]") "" else "|" + rules
    }

    /** 读法规则变了：不整库作废，逐行按签名核对，只删真的受影响的条目——改一条多音字规则通常只影响几条素材（此前一次规则升版整库重合成）。
     *  素材或音色已被删除的行一并清掉。签名按传入的设置快照算；素材 / 音色一次查齐，作废的行文件一个 IO 块、删行一次事务 */
    private suspend fun revalidateAudioCache(reason: String, s: Settings) {
        val t0 = nowMs()
        // 整段与「写文件 + 写行」互斥（cacheWriteMutex，复审 L1）：核对按快照算，期间新写进去的行不会被当成签名不符误删
        val (before, dead) = cacheWriteMutex.withLock {
            val before = db.audioCacheDao().all()
            if (before.isEmpty()) return
            // 素材、音色一次查齐，不在循环里逐行查库（素材 id 分批取：SQLite 绑定变量有上限）
            val mats = before.map { it.materialId }.distinct().chunked(500).flatMap { db.materialDao().byIds(it) }.associateBy { it.id }
            val voices = db.voiceProfileDao().all().associateBy { it.id }
            val duo = if (s.duoVoiceId.isNotBlank()) voices[s.duoVoiceId] else null
            val dead = before.filter { c ->
                val mat = mats[c.materialId]
                val v = voices[c.voiceId]?.copy(engineId = c.engineId, modelVersion = c.modelVersion)
                mat == null || v == null || c.sig != cacheSigOf(mat, v, if (duo != null && SoundScriptRenderer.hasRoles(mat)) duo else null, s)
            }
            if (dead.isNotEmpty()) {
                // 删文件合成一个 IO 块、删行一次事务（此前逐行切 IO + 逐行开事务，模拟器实测约 1 ms/行）
                withContext(Dispatchers.IO) { dead.forEach { c -> runCatching { File(c.path).delete() } } }
                dead.map { it.id }.chunked(500).forEach { db.audioCacheDao().deleteIds(it) }
            }
            before to dead
        }
        log("CACHE", reason + "：按签名核对" + if (dead.isNotEmpty()) "，作废受影响的音频" else "，全部保留",
            mapOf("作废缓存" to dead.size, "保留" to before.size - dead.size, "耗时ms" to nowMs() - t0))
        if (dead.isNotEmpty()) refreshReadyAudio()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // 先于任何耗时工作同步进入前台：Media3 只在播放器真正出声后才提升前台，
                // 准备阶段（建库/装池/合成）一旦超过系统时限就会 ForegroundServiceDidNotStartInTimeException（2026-12-19 08:23 真机崩溃）。
                promoteForeground()
                scope.launch {
                AppGraph.ensureSeeded()
                val planId = intent.getStringExtra(EXTRA_PLAN_ID)
                // 一律先等崩溃恢复完成再决定续播还是新开（第十轮审计：带方案 id 时曾跳过等待，恢复协程随后把新开的会话覆盖回旧的）
                restored.await()
                // 恢复出来的是另一套方案：先把旧会话收口，再按用户点的方案新开一场
                if (planId != null && session != null && session?.planId != planId && phase != SessionState.STOPPED) endSession()
                if (session != null && phase != SessionState.STOPPED) {
                    if (phase != SessionState.PLAYING) control.resume() else Log.i(TAG, "已在播讲中")
                } else startSession(planId)
                // 没方案 / 起播失败：不能挂着「正在准备播讲…」的前台通知常驻（第五轮审计 L10）
                if (session == null) retireIfIdle()
                }
            }
            ACTION_STOP -> scope.launch { control.stop() }
            ACTION_PREPARE -> scope.launch { acquireEngine() }   // 只拉起引擎（试听/预加载），不开会话
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** 用自建通知立即进入前台（与 Media3 默认通知同一 id 1001，播放后由 Media3 的媒体通知原位替换）。 */
    private fun promoteForeground() {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(FOREGROUND_CHANNEL, getString(R.string.notif_channel_playback), android.app.NotificationManager.IMPORTANCE_LOW))
        val tap = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = androidx.core.app.NotificationCompat.Builder(this, FOREGROUND_CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("有声小筑")
            .setContentText("正在准备播讲…")
            .setOngoing(true)
            .setContentIntent(tap)
            .build()
        androidx.core.app.ServiceCompat.startForeground(this, FOREGROUND_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        Log.i(TAG, "已进入前台（准备播讲）")
    }

    override fun onDestroy() {
        phaseTimer?.cancel(); tickerJob?.cancel(); replenishJob?.cancel(); refreshJob?.cancel(); prefetchJob?.cancel()
        stopPlayJob()
        mediaSession?.release()
        speech.release(); music.release()
        previewPlayer?.release(); previewPlayer = null
        cloudPreviewEp = null; cloudPreviewMy = -1L; cloudPreviewJob?.cancel(); cloudPreviewJob = null; runCatching { cloudPreviewEng?.release() }; cloudPreviewEng = null
        // 先取消协程：合成线程可能还在原生模型里跑，等它们退出（finally 里会减计数）再 release，否则 use-after-free（第十轮审计）
        scope.cancel()
        val engines = listOf(zipInst, suxinInst, matchaInst, mossInst, cloudInst)
        zipInst = null; suxinInst = null; matchaInst = null; mossInst = null; cloudInst = null
        engine = null
        fun releaseAll() = engines.forEach { runCatching { it?.release() } }
        if (onDemand.get() + bgDemand.get() > 0) {
            // 服务已销毁，不能卡主线程：先让各引擎停掉当前合成（回调返回 0 / 帧循环抛取消），最多等 10 s；
            // ZipVoice / Matcha 的 release 自己还会再等在途 3 s（InflightGuard），MOSS 一次长稿分块可达十几秒，所以要放宽
            engines.forEach { runCatching { it?.cancel() } }
            Thread {
                val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
                while (onDemand.get() + bgDemand.get() > 0 && android.os.SystemClock.elapsedRealtime() < deadline) {
                    try { Thread.sleep(50) } catch (_: InterruptedException) { return@Thread }
                }
                releaseAll()
            }.start()
        } else releaseAll()
        PlaybackLink.detach(dispatcher)
        super.onDestroy()
    }

    /** 停播后还有在途的后台合成 / 试听 / 预合成：盯到它们收尾再退出（复审 M1：此前只有「停止」那一刻空闲才退出，停止后在途合成跑完后服务与常驻通知一直留着） */
    private var retireWatch: Job? = null

    /** 停播且没有任何在途合成 / 试听 / 预合成：退出前台并结束服务，不留常驻通知（第五轮审计 B2/L10）。下次「开始」由 PlaybackLink 重新拉起。 */
    private fun retireIfIdle() {
        // 任一在途合成 / 试听 / 预合成都不能退出（此前 && 优先级高于 ||：后台补货合成中 session==null 就把服务停掉，第十轮审计）
        if (session != null) return
        if (onDemand.get() + bgDemand.get() > 0 || previewing.get() || preSynthing.get() || previewPlayer != null) {
            if (retireWatch?.isActive != true) retireWatch = scope.launch {
                while (session == null && (onDemand.get() + bgDemand.get() > 0 || previewing.get() || preSynthing.get() || previewPlayer != null)) delay(500)
                retireIfIdle()
            }
            return
        }
        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        Log.i(TAG, "播讲已停，服务退出")
    }
    // ------------------------------------------------------------------ 会话

    /** 新开场：方案 → 素材池 → 会话 → 第一条。启动后立即让会话播放器出声（占位静音），Media3 据此提升前台，避免 startForegroundService 超时 ANR。 */
    private val startMutex = kotlinx.coroutines.sync.Mutex()

    private suspend fun startSession(planId: String?, playFirst: List<String> = emptyList()): Unit = startMutex.withLock {
        contentFailed.clear()   // 新一场：上次读不出来的素材给机会重试（素材可能已改过）
        // 「开始」快速双击 / 首页与浮窗连点会并发进来：锁内二次判定，不再落第二条孤儿会话（第五轮审计 L3）
        if (session != null && phase != SessionState.STOPPED) {
            // 已有会话（含刚恢复出的暂停会话）：点播登记成插播并立即恢复播放，不再另开一场（第二十轮）
            if (playFirst.isNotEmpty()) control.insertItems(playFirst, now = true)
            return@withLock
        }
        val s = settings
        val p = withContext(Dispatchers.IO) { (planId ?: s.lastPlanId).let { db.planDao().byId(it) } ?: db.planDao().all().firstOrNull() }
            ?: run {
                // 点灯却没方案：必须给浮窗/首页一个明确回执，不能静默停在「待命」（2026-12-21 模拟器：用户以为播放按钮坏了）
                log("PLAN", "没有可用方案")
                statusText = ""
                publish()
                PlaybackLink.emitResult(CommandResult("", com.yousheng.live.core.model.CommandStatus.FAILED, "还没有节目方案：先在首页放入示例内容，或到 AI 创作室建一个节目"))
                return@withLock
            }
        if (s.lastPlanId != p.id) withContext(Dispatchers.IO) { runCatching { com.yousheng.live.core.data.AppGraph.settings.setPlan(p.id) } }
        val segs = PlanCodec.decodeSegments(p.segmentsJson)
        plan = p; segments = segs
        pool = loadPool(segs)
        voice = resolveVoice(p.defaultVoiceId ?: s.voiceId)
        refreshReadyAudio()
        prefetchBedMusic()
        val now = System.currentTimeMillis()
        val sess = Session(UUID.randomUUID().toString(), p.id, p.revision, now, state = SessionState.PLAYING)
        resetPositionSeq(0)
        materialCache.clear()
        synchronized(sessionExcludedIds) { sessionExcludedIds.clear() }
        currentItem = null
        cancelOngoingPlay()
        session = sess
        withContext(Dispatchers.IO) { db.sessionDao().insert(sess) }
        schedule = ScheduleState.of(p, segs)
        phase = SessionState.PLAYING
        phaseBeforePause = SessionState.PLAYING
        statusText = ""
        log("SESSION", "开始播讲", mapOf("plan" to p.id, "planName" to p.name, "segments" to segs.size, "voice" to voice?.id))
        publish()
        playPlaceholder("正在准备播讲…")
        // 点播开场：先登记插播再推进，否则首条会被调度器的选条抢先，点播的要等一条播完才轮到（第二十轮）
        if (playFirst.isNotEmpty()) control.insertItems(playFirst, now = false)
        advance()
    }

    /** 会话状态落库：播放历史按 sessions.state 判断这场怎么结束的，此前只有恢复与结束会写（第十轮审计）。 */
    private suspend fun persistState(state: SessionState) { session?.let { s -> withContext(Dispatchers.IO) { db.sessionDao().setState(s.id, state.name) } } }

    /** 进程被杀后重建：恢复最近未结束的会话为 PAUSED，等用户点继续。 */
    private suspend fun restoreIfPossible() {
        val latest = withContext(Dispatchers.IO) { db.sessionDao().latest() } ?: return
        if (latest.state == SessionState.STOPPED || latest.endedAt != null) return
        val p = withContext(Dispatchers.IO) { db.planDao().byId(latest.planId) } ?: return
        val segs = PlanCodec.decodeSegments(p.segmentsJson)
        plan = p; segments = segs
        pool = loadPool(segs)
        voice = resolveVoice(p.defaultVoiceId ?: settings.voiceId)
        refreshReadyAudio()
        prefetchBedMusic()
        val played = withContext(Dispatchers.IO) {
            db.queueDao().bySession(latest.id).filter { it.status == QueueItemStatus.DONE || it.status == QueueItemStatus.SKIPPED }.mapNotNull { it.materialId }
        }.toSet()
        schedule = ScheduleState.of(p, segs, played)
        withContext(Dispatchers.IO) { db.queueDao().markInterrupted(latest.id) }   // 上次播到一半的那条收口成跳过，不再挂着 PLAYING（第十轮审计）
        session = latest
        withContext(Dispatchers.IO) { db.sessionDao().setState(latest.id, SessionState.PAUSED.name) }
        if (latest.state == SessionState.TAKEOVER) logEvent(PlayEventType.TAKEOVER_END, null, 0, "进程被杀，恢复为暂停")
        phase = SessionState.PAUSED
        phaseBeforePause = SessionState.PLAYING
        statusText = "上次播讲已恢复，点一下继续"
        currentItem = null
        resetPositionSeq(withContext(Dispatchers.IO) { db.queueDao().maxPosition(latest.id) ?: 0 })
        materialCache.clear()
        placeholder = true
        speech.volume = 0f
        speech.setMediaItem(silenceItem("有声小筑", "上次播讲已恢复，点一下继续"))
        speech.prepare()
        publish()
        log("SESSION", "恢复会话", mapOf("session" to latest.id, "played" to played.size))
    }

    private val sessionExcludedIds = mutableSetOf<String>()

    private suspend fun endSession(state: SessionState = SessionState.STOPPED) {
        val sess = session ?: return
        phaseTimer?.cancel()
        withContext(Dispatchers.IO) {
            db.queueDao().markInterrupted(sess.id)
            db.sessionDao().end(sess.id, System.currentTimeMillis())
        }
        session = null
        currentItem = null
        cancelOngoingPlay()
        scope.launch { dispatcher.clearQueued() }   // 独立协程清边界队列：调用方可能正持 dispatcher.mutex，同步调用会自死锁
        synchronized(pendingInserts) { pendingInserts.clear() }   // 插播属于这一场：不清的话下一场会先播上一场的点播（第五轮审计 L6）
        synchronized(sessionExcludedIds) { sessionExcludedIds.clear() }   // 本场不再播放只限本场
        resetPositionSeq(0)
        materialCache.clear()
        schedule = ScheduleState.of(schedule.plan, segments)
        phase = state
        statusText = ""
        publish()
    }

    private suspend fun loadPool(segs: List<ProgramSegment>): MaterialPool {
        val cats = segs.filter { it.kind == SegmentKind.SPEECH }.map { it.categoryId }.distinct()
        val by = HashMap<String, List<Material>>()
        val categories = withContext(Dispatchers.IO) { db.categoryDao().all() }
        // 简注（只有原文/一句话的诗词、典故）不进播讲池：用户 2026-12-20「没有讲解的诗词不要播」；人工固定的放行
        var sketches = 0
        var sketchFallback = 0
        val blockedIds = withContext(Dispatchers.IO) { db.blockedMaterialDao().ids().toSet() }
        withContext(Dispatchers.IO) { for (c in cats) { val all = db.materialDao().byCategory(c).filter { it.id !in blockedIds }; sketches += all.count { ContentSpec.isSketch(it) && !it.pinned }; by[c] = all.filter { !ContentSpec.isSketch(it) || it.pinned } } }
        // 栏目里只剩简注（刚「放入示例内容」、还没写讲解稿）：一条不播会让点灯直接掉进「只听音乐」，用户以为播放坏了（2026-12-21 模拟器复现）。
        // 这种栏目退一步按原文播，状态行说明是简注；写了讲解稿后正式稿优先、简注自然被挤出去。
        for (c in cats) { val full = by[c]?.takeIf { it.isNotEmpty() } ?: withContext(Dispatchers.IO) { db.materialDao().byCategory(c).filter { it.id !in blockedIds } }; if (full.isNotEmpty()) { by[c] = full; sketchFallback += full.size } }
        if (sketches > 0) log("POOL", "简注不播", mapOf("count" to sketches, "放行为空栏目兜底" to sketchFallback))
        categoryNames = categories.associate { it.id to it.name }
        val stats = withContext(Dispatchers.IO) { db.playEventDao().categorySkipStats() }
        val disliked = withContext(Dispatchers.IO) { db.playEventDao().repeatedlySkipped(2).toSet() }
        by.values.forEach { list -> list.forEach { materialCache[it.id] = it } }
        return MaterialPool(
            byCategory = by,
            cooldownDays = categories.associate { it.id to it.cooldownDays },
            classicCategories = categories.filter { it.cooldownDays <= 1 }.map { it.id }.toSet(),
            skipRate = stats.associate { it.categoryId to com.yousheng.live.engine.preference.PreferenceMath.skipRate(it.skips, it.total) }.filterValues { it > 0f },
            dislikedIds = disliked,
        )
    }

    /** 刷新「本场音色已有音频」的素材集合，调度器据此优先播现成的（ProgramScheduler.pickMaterial 第 5 步） */
    private suspend fun refreshReadyAudio() {
        val v = voice ?: return
        val ids = withContext(Dispatchers.IO) {
            // 文件已经不在的行顺手删掉（「清理缓存」/ 外部删文件后留下只有行的孤儿，会被一直算成「已有音频」，复审 L3）
            val rows = audioRowsFor(v)
            val gone = rows.filter { !File(it.path).exists() }.map { it.id }
            if (gone.isNotEmpty()) db.audioCacheDao().deleteIds(gone)
            val voices = db.voiceProfileDao().all().associateBy { it.id }
            // 只算现在真能播的：音色还在且没被禁用（与 findCached 同口径；签名留给播放入口与前瞻去核，这里每个条目边界都跑，要便宜）；
            // 带第二音色的稿子只认带当前第二音色的缓存（文件名后缀），否则刚设置第二音色时会先播旧的单音色版本
            rows.filter { it.durationMs > 0 && File(it.path).exists() && voices[it.voiceId]?.disabled == false }.filter { c -> pool.find(c.materialId)?.let { duoCurrent(it, c) } ?: false }.map { it.materialId }.toSet()
        }
        if (pool.readyAudio != ids) pool = pool.copy(readyAudio = ids)
    }

    private suspend fun resolveVoice(preferred: String?, hints: List<String> = emptyList(), eng: TtsEngine? = null): VoiceProfile? {
        val all = withContext(Dispatchers.IO) { db.voiceProfileDao().allActive() }
        if (eng == null) return com.yousheng.live.engine.tts.VoicePicker.pick(settings.voiceMode, all, preferred, settings.voiceId, hints)
        // 随机 / AI 搭配只在该引擎家族内选（云端引擎别挑中本地克隆），家族内没人选才退回全量
        val pool = all.filter { sameFamily(it, eng) }
        return com.yousheng.live.engine.tts.VoicePicker.pick(settings.voiceMode, pool, preferred, settings.voiceId, hints)
            ?: com.yousheng.live.engine.tts.VoicePicker.pick(settings.voiceMode, all, preferred, settings.voiceId, hints)
    }

    // ------------------------------------------------------------------ 队列推进

    /**
     * 向调度器要下一条并播出。
     * advanceMutex 只锁「检查可推进 → 原子消费 AFTER_ITEM → 选条 → 占位 currentItem」，锁外才启动 playItem/playJob：
     * 锁绝不跨 TTS 按需合成持有（旧写法持锁跑 playItem，本地慢合成几分钟内所有跳过推进都被 tryLock 吞掉，播讲卡死在底乐空档）。
     */
    private fun advance() {
        scope.launch {
            val picked = try {
                playAdvanceGuard.selectAndClaim(
                    mutex = advanceMutex,
                    sessionActive = { session != null },
                    phaseIsPlaying = { phase == SessionState.PLAYING },
                    currentItemId = { currentItem?.id },
                    drainBoundary = {
                        val results = runCatching { dispatcher.onItemBoundary() }.getOrElse {
                            Log.w(TAG, "边界消费指令异常：" + it.message)
                            emptyList()
                        }
                        results.forEach {
                            log("PLAY", "边界执行指令结果", mapOf("status" to it.status.name, "message" to it.message))
                            PlaybackLink.emitResult(it)
                        }
                    },
                    choose = { chooseNextItemLocked() },
                    claimItem = { item, _ -> currentItem = item.copy(status = QueueItemStatus.PLAYING) },
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "推进选条异常", e)
                null
            }
            if (picked != null) {
                val (chosen, pg) = picked
                // 锁外切换 playJob：以下全是非挂起调用且在主线程执行，与并发推进之间没有交错窗口
                val oldJob = playJob
                playJob = null
                oldJob?.cancel()
                synthGen.incrementAndGet()
                cancelLocalEngines()
                if (!playAdvanceGuard.canPlay(chosen.id, currentItem?.id, pg, kotlinx.coroutines.currentCoroutineContext().isActive)) return@launch
                playJob = scope.launch { playItem(chosen, pg) }
            }
        }
    }

    /** 只能在 advanceMutex 内、且 selectAndClaim 已确认可推进时调用：返回要播的条目（currentItem 由外层占位），底乐垫场/结束会话自行处理并返回 null。 */
    private suspend fun chooseNextItemLocked(): QueueItem? {
        if (session == null || phase != SessionState.PLAYING || currentItem != null) return null
        // 焕新/补货产物已就绪：条目边界原子换池，旧队列不丢
        if (poolDirty) {
            pool = loadPool(segments)
            poolDirty = false
            log("REFRESH", "切换到新内容", mapOf("categories" to pool.byCategory.size))
        }
        // 方案在编辑页被保存：在条目边界原子切换到新 revision（本场去重保留）
        plan?.let { cur ->
            val fresh = withContext(Dispatchers.IO) { db.planDao().byId(cur.id) }
            if (fresh != null && fresh.revision != cur.revision) {
                val segs = PlanCodec.decodeSegments(fresh.segmentsJson)
                plan = fresh; segments = segs
                pool = loadPool(segs)
                schedule = scheduler.applyPlan(schedule, fresh, segs)
                log("PLAN", "方案已更新，热切换", mapOf("plan" to fresh.id, "revision" to fresh.revision))
            }
        }
        // 临时插播优先于调度：此分支弹出后到 selectAndClaim 占位 currentItem 之间没有任何挂起点，插播不会丢
        val nextInsert = synchronized(pendingInserts) { pendingInserts.removeFirstOrNull() }
        if (nextInsert != null) {
            log("PLAY", "临时插播", mapOf("material" to nextInsert.materialId))
            return nextInsert
        }
        val cal = Calendar.getInstance()
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        // 现成音频按磁盘实况刷新：「清理缓存」/ 外部删文件后 readyAudio 还是旧集合的话，调度会一直优先挑放不出来的条目、到边界才现合成
        refreshReadyAudio()
        val exclNow = synchronized(sessionExcludedIds) { sessionExcludedIds.toSet() }
        val favIdsNow = withContext(Dispatchers.IO) { db.materialDao().favoriteIds().toSet() }
        val activeSession = session ?: return null
        pool = pool.excludingSession(exclNow).copy(favoriteIds = favIdsNow, preferredCategories = control.stageRule(control.currentStageKey())?.categories?.toSet() ?: emptySet())
        val step = scheduler.next(schedule, pool, System.currentTimeMillis(), activeSession.id, nextPosition(), minuteOfDay)
        return when (step) {
            is Step.Next -> {
                schedule = step.state
                exhaustedWaits = 0
                step.events.forEach { ev ->
                    when (ev) {
                        is ScheduleEvent.SegmentChanged -> {
                            log("PLAN", "进入栏目", mapOf("from" to ev.from, "to" to ev.to, "category" to segments.getOrNull(ev.to)?.categoryId, "musicHint" to segments.getOrNull(ev.to)?.musicHint))
                            prefetchBedMusic()   // 新栏目的音乐提示不同才换底乐
                        }
                        is ScheduleEvent.SegmentExhausted -> log("PLAN", "栏目无可用素材，跳过", mapOf("index" to ev.segmentIndex, "category" to ev.categoryId))
                        is ScheduleEvent.CooldownRelaxed -> log("PLAN", "库存不足，放宽冷却", mapOf("category" to ev.categoryId))
                        is ScheduleEvent.RoundRestarted -> { log("PLAN", "本轮素材已全部播过，开始新一轮", mapOf("category" to ev.categoryId)); statusText = "素材已播完一轮，按最久未播继续" }
                        is ScheduleEvent.QuotaRelaxed -> { log("PLAN", "配额放宽", mapOf("category" to ev.categoryId, "reason" to ev.reason)); statusText = ev.reason }
                        is ScheduleEvent.SegmentNotInWindow -> log("PLAN", "不在可用时间段，跳过栏目", mapOf("index" to ev.segmentIndex))
                        is ScheduleEvent.SegmentDeprioritized -> log("PREF", "栏目近期跳过率高，先让位", mapOf("category" to ev.categoryId, "skipRate" to "%.2f".format(ev.skipRate)))
                        is ScheduleEvent.StagePreferred -> log("PREF", "阶段偏向栏目，优先排入", mapOf("from" to ev.from, "to" to ev.to, "category" to ev.categoryId))
                    }
                }
                // 顶替：现在播的是现成的，被顶替的那条马上在后台合成（循环可能正在睡），下一条调度就能补播
                step.state.wanted?.let { w ->
                    if (w != step.item.materialId && w !in synthesizing) {
                        val m = pool.find(w)
                        if (m != null && onDemand.get() == 0) {
                            // 走后台计数与串行入口（此前冒充按需合成：试听的抢占会跳过它，本地也不与补货互斥，复审 L4）；登记 synthesizing，补货 / 前瞻不会重排一遍
                            synthesizing += w; bgDemand.incrementAndGet()
                            scope.launch { try { log("TTS", "顶替期间后台合成", mapOf("material" to m.title)); synthSerialized(m) } finally { synthesizing -= w; bgDemand.decrementAndGet() } }
                        }
                    }
                }
                step.item
            }
            is Step.Done -> {
                schedule = step.state
                // 不直接停播：底乐垫场等补货/合成，连续几轮仍没有才结束
                exhaustedWaits++
                log("PLAN", "方案无可播内容", mapOf("reason" to step.reason, "wait" to exhaustedWaits))
                val workInFlight = synthesizing.isNotEmpty() || preSynthing.get() || refreshing()
                if (exhaustedWaits > MAX_EXHAUSTED_WAITS && !workInFlight) {
                    statusText = "方案可播内容已播完，垫场 " + MAX_EXHAUSTED_WAITS * EXHAUSTED_WAIT_MIN + " 分钟仍没有新内容，播讲结束"
                    endSession(SessionState.STOPPED)
                } else {
                    bedOnly(EXHAUSTED_WAIT_MIN, "方案可播内容已播完：底乐垫场 " + EXHAUSTED_WAIT_MIN + " 分钟，补货或合成好后自动继续（第 " + exhaustedWaits + "/" + MAX_EXHAUSTED_WAITS + " 次）")
                }
                null
            }
        }
    }

    /** 非推进型边界（只听音乐/留白铺好后）：在独立协程消费 AFTER_ITEM，避免与调用方持有的 dispatcher.mutex 死锁。 */
    private fun drainAfterItemAsync() {
        scope.launch {
            runCatching { dispatcher.onItemBoundary() }.getOrDefault(emptyList()).forEach {
                log("PLAY", "边界执行指令结果", mapOf("status" to it.status.name, "message" to it.message))
                PlaybackLink.emitResult(it)
            }
        }
    }

    /** 非挂起版：取消 playJob（可传 excludeJob 排除调用者自身）并作废代次。 */
    private fun stopPlayJob(excludeJob: kotlinx.coroutines.Job? = null) {
        playAdvanceGuard.invalidate()
        val old = playJob
        playJob = null
        if (old != null && old !== excludeJob) old.cancel()
        synthGen.incrementAndGet()
        cancelLocalEngines()
    }

    /** 取消当前条目在途的播放/按需合成协程并作废其代次。可从 playJob 自己内部调用（如条目读不出来自跳），绝不取消调用者自己。 */
    private suspend fun cancelOngoingPlay() = stopPlayJob(kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job])


    @Synchronized private fun nextPosition(): Int {
        positionSeq = QueueProjection.nextPosition(positionSeq, currentItem?.position)
        return positionSeq
    }
    @Synchronized private fun resetPositionSeq(v: Int) { positionSeq = v }

    /** 底乐整段播出（只听音乐 / 素材耗尽垫场共用），计时结束后走正常调度；不含上一条的收尾逻辑 */
    @Volatile private var leavingTtsFallback = false

    /**
     * 无 TTS 时底乐垫场（statusText 以「播讲引擎暂不可用」开头，区别于用户手动点的「只听音乐」）在模型下好 / 在线 TTS 配好后自动结束恢复人声。
     * 只在相关配置变化（relevantChange=true）且当前仍处故障垫场时触发；重算 voice、清故障冷却并走标准 finishItem(advance=true) 推进。
     */
    private fun maybeLeaveTtsFallback(relevantChange: Boolean) {
        if (leavingTtsFallback) return
        if (!LocalTtsBootstrap.shouldRecheckAfterFallback(phase == SessionState.MUSIC_ONLY, statusText, relevantChange)) return
        leavingTtsFallback = true
        scope.launch {
            try {
                val ctx = applicationContext
                val ready = withContext(Dispatchers.IO) {
                    cloudCfg?.isConfigured == true ||
                        runCatching { ZipVoiceTtsEngine.isModelReady(ctx) }.getOrDefault(false) ||
                        runCatching { SuxinLightTtsEngine.isModelReady(ctx) }.getOrDefault(false) ||
                        runCatching { MatchaTtsEngine.isModelReady(ctx) }.getOrDefault(false) ||
                        runCatching { MossTtsEngine.isModelReady(ctx) }.getOrDefault(false)
                }
                if (!ready || session == null) return@launch
                // IO 查盘回来再复核一次：用户在等查盘期间手动点了「只听音乐」或切了阶段就不能打断
                if (!LocalTtsBootstrap.shouldRecheckAfterFallback(phase == SessionState.MUSIC_ONLY, statusText, true)) return@launch
                zipCooldownUntil = 0L; cloudCooldownUntil = 0L
                voice = resolveVoice(settings.voiceId.ifBlank { null }) ?: voice
                cloudBridgeCount = 0
                log("TTS", "播讲声音已就绪，结束底乐垫场恢复播讲", mapOf("engine" to settings.ttsEngine, "voice" to (voice?.id ?: "")))
                publish()
                if (currentItem != null) finishItem(skipped = true, note = "播讲声音已就绪", advance = true, reason = SkipReason.MODE_SWITCH)
            } finally {
                leavingTtsFallback = false
            }
        }
    }

    private suspend fun bedOnly(minutes: Int, status: String) {
        phaseBeforePause = SessionState.PLAYING
        phase = SessionState.MUSIC_ONLY
        stopBed()
        speech.repeatMode = Player.REPEAT_MODE_ONE
        speech.setMediaItem(bedMusic())
        // 底乐音量被调到 0 时只听音乐会一片死寂：本段临时按 60% 播，并在状态里说明
        val boosted = bedFull() <= 0.02f
        speech.volume = if (boosted) 0.6f else bedFull()
        speech.prepare(); speech.play()
        val qi = QueueItem(UUID.randomUUID().toString(), session!!.id, plan?.revision ?: 1, "music-only", schedule.segmentIndex, SegmentKind.MUSIC, plannedMs = minutes * 60_000L, audioState = AudioState.NOT_REQUIRED, status = QueueItemStatus.PLAYING, position = nextPosition(), enqueuedAt = System.currentTimeMillis())
        currentItem = qi
        // 与 playItem 一致落库 queue_items：否则只听音乐/耗尽垫场期间表里没有 PLAYING 行，结束时 setStatus 更新 0 行
        withContext(Dispatchers.IO) { db.queueDao().upsertAll(listOf(qi)) }
        itemStartedAt = nowMs(); nonSpeechAccumMs = 0L; placeholder = false
        statusText = status
        startTicker()
        publish()
        startPhaseTimer(minutes * 60_000L)
        log("PLAY", "底乐段", mapOf("minutes" to minutes, "status" to status))
    }

    private fun thermalPauseStatus() = pauseStatus(settings.thermalGuard)

    private suspend fun playItem(item: QueueItem, playGenToken: Int) {
        log("PLAY", "条目处理开始", mapOf("material" to item.materialId, "kind" to item.kind.name))
        if (!playAdvanceGuard.canPlay(item.id, currentItem?.id, playGenToken, kotlinx.coroutines.currentCoroutineContext().isActive)) return
        val playingItem = item.copy(status = QueueItemStatus.PLAYING)
        currentItem = playingItem
        withContext(Dispatchers.IO) { db.queueDao().upsertAll(listOf(playingItem)) }
        if (!playAdvanceGuard.canPlay(item.id, currentItem?.id, playGenToken, kotlinx.coroutines.currentCoroutineContext().isActive)) return
        itemStartedAt = nowMs()
        startTicker()
        placeholder = false
        when (item.kind) {
            SegmentKind.MUSIC -> {
                nonSpeechAccumMs = 0L
                val minutes = ((item.plannedMs ?: 60_000L) / 60_000f).roundToInt()
                stopBed()
                speech.setMediaItem(bedMusic())
                speech.repeatMode = Player.REPEAT_MODE_ONE
                speech.volume = bedFull().takeIf { it > 0.02f } ?: 0.6f   // 底乐 0% 时方案里的音乐段临时按 60% 播，避免一片死寂
                speech.prepare(); speech.play()
                statusText = "只听音乐 · " + minutes + " 分钟" + (if (bedFull() <= 0.02f) "（底乐音量是 0%，本段临时 60%）" else "")
                publish()
                startPhaseTimer(item.plannedMs ?: 60_000L)
            }
            SegmentKind.SILENCE -> {
                nonSpeechAccumMs = 0L
                val minutes = ((item.plannedMs ?: 60_000L) / 60_000f).roundToInt()
                stopBed()
                speech.setMediaItem(silenceItem("留白", "静享 " + minutes + " 分钟"))
                speech.repeatMode = Player.REPEAT_MODE_ONE
                speech.volume = 1f
                speech.prepare(); speech.play()
                statusText = "留白 " + minutes + " 分钟"
                publish()
                startPhaseTimer(item.plannedMs ?: 60_000L)
            }
            SegmentKind.SPEECH -> {
                val mat = withContext(Dispatchers.IO) { item.materialId?.let { db.materialDao().byId(it) } }
                if (mat == null) {
                    log("QUEUE", "素材不存在，跳过", mapOf("id" to item.materialId))
                    return finishItem(skipped = true, note = "素材不存在", reason = SkipReason.MISSING)
                }
                val cached = findCached(mat)
                if (cached != null) {
                    startSpeech(item, mat, cached, playGenToken)
                } else if (mat.id in contentFailed) {
                    // 这一场里所有引擎都读不出它（纯英文、空文本…）：再试只是白烧 CPU，直接跳过（复审 H8）
                    log("PLAY", "内容读不出来，跳过", mapOf("material" to mat.title))
                    statusText = "这条内容读不出来，跳过：" + mat.title; publish()
                    return finishItem(skipped = true, note = "内容读不出来", reason = SkipReason.UNREADABLE)
                } else {
                    playPlaceholder("正在合成：" + mat.title)
                    statusText = "合成中…"
                    publish()
                    // 这条正被补货 / 前瞻合成：等它完成直接播（真机 2026-12-20：取消正在进行的 80 秒云端请求再重来，白等一分钟）。
                    // 上限只是保险：Ace 3 本地 RTF 1.5–2.5，一条两三分钟的稿子要合四到七分钟，原来 90 秒就掐掉重来等于永远从头合（复审 M2）
                    if (mat.id in synthesizing) {
                        val waitUntil = nowMs() + WAIT_INFLIGHT_MS
                        while (mat.id in synthesizing && session != null && currentItem?.id == item.id && nowMs() < waitUntil) delay(250)
                        if (!playAdvanceGuard.canPlay(item.id, currentItem?.id, playGenToken, kotlinx.coroutines.currentCoroutineContext().isActive)) return
                        findCached(mat)?.let { startSpeech(item, mat, it, playGenToken); return }
                    }
                    onDemand.incrementAndGet()
                    val gen = synthGen.incrementAndGet()
                    // 只掐本地引擎：云端断开照样计费，而且几秒就回的结果会直接进缓存留给下一条用；synthGen 代次已变时 synthesizeMaterial 自己会按 PREEMPTED 丢弃
                    cancelLocalEngines()
                    val result = try { synthesizeMaterial(mat) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        // 引擎抛出的不是 TtsException（WAV 解析 / 写盘 / 原生层异常）：此前直接穿出去，占位停在「合成中…」再也不推进（复审 H7）
                        Log.e(TAG, "按需合成异常 " + mat.title, e)
                        lastSynthError = "合成异常：" + (e.message ?: e.javaClass.simpleName)
                        null
                    } finally { onDemand.decrementAndGet() }
                    // 被下一条/停止/插播抢占：这条已不属于当前，什么都不报，由新条目的流程接管
                    if (!playAdvanceGuard.canPlay(item.id, currentItem?.id, playGenToken, kotlinx.coroutines.currentCoroutineContext().isActive)) return
                    // 只有真的被抢占（换音色/取消让 synthGen 变了）才重来；同一代合成返回 null 而没有原因也不再递归（第六轮审计：无限重试）
                    if (result == null && lastSynthError == PREEMPTED && synthGen.get() != gen) {
                        if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) throw kotlinx.coroutines.CancellationException()
                        return playItem(item, playGenToken)
                    }
                    val voiceErr = lastSynthError?.takeIf { it.startsWith("音色「") }
                    if (result == null && voiceErr != null) {
                        // 音色本身坏了（参考文本为空/含英文）：等一分钟再试还是它，垫场只会无限循环——直接停下并把原因说清楚
                        log("PLAY", "音色不可用，播讲停止", mapOf("error" to voiceErr))
                        control.stop()
                        if (session == null) { statusText = voiceErr + "；请到音色管理修正，或换一个音色"; publish() }
                        return
                    }
                    if (result == null && lastSynthError?.startsWith(CONTENT_PREFIX) == true) {
                        // 所有引擎都读不出这条内容：换引擎没用，垫场一分钟再试还是它——直接跳过（复审 H8）
                        log("PLAY", "内容读不出来，跳过", mapOf("material" to mat.title, "error" to lastSynthError))
                        statusText = "这条内容读不出来，跳过：" + mat.title; publish()
                        return finishItem(skipped = true, note = "内容读不出来", reason = SkipReason.UNREADABLE)
                    }
                    if (result == null) {
                        // 云端暂不可用（未配 Key / 断网 / 限流 / 鉴权 / 冷却中）：连跳多条只会更快冷场，改底乐垫场后再试，时长逐次加长
                        val minutes = (cloudBridgeCount + 1).coerceIn(1, 5)
                        cloudBridgeCount++
                        log("TTS", "TTS 不可用，底乐垫场", mapOf("error" to lastSynthError, "minutes" to minutes, "streak" to cloudBridgeCount, "cloud" to (cloudCfg?.isConfigured == true), "zipvoice" to ZipVoiceTtsEngine.isModelReady(applicationContext)))
                        control.musicOnly(minutes)
                        statusText = "播讲引擎暂不可用，先用底乐垫场 " + minutes + " 分钟后重试：" + bridgeReason(lastSynthError)
                        publish()
                        return
                    }
                    if (!playAdvanceGuard.canPlay(item.id, currentItem?.id, playGenToken, kotlinx.coroutines.currentCoroutineContext().isActive)) return
                    cloudBridgeCount = 0
                    withContext(Dispatchers.IO) { db.queueDao().setAudio(item.id, result.path, result.durationMs, AudioState.READY) }
                    if (!playAdvanceGuard.canPlay(item.id, currentItem?.id, playGenToken, kotlinx.coroutines.currentCoroutineContext().isActive)) return
                    startSpeech(item.copy(audioPath = result.path, durationMs = result.durationMs), mat, result, playGenToken)
                }
            }
        }
    }

    private fun startSpeech(item: QueueItem, mat: Material, audio: AudioCache, playGenToken: Int) {
        // 双保险：代次已变或 currentItem 已换/被清空时绝不复活已跳过条目（即便云端非可取消 HTTP 晚返回也不出声）
        if (!playAdvanceGuard.canStartSpeech(item.id, currentItem?.id, playGenToken, true) || session == null) {
            Log.i(TAG, "忽略过期起播请求 " + item.id + "（已被跳过或替换）")
            return
        }
        // 命中即 touch：trimAudioCache 按 lastUsedAt 淘汰，不 touch 的话常听的条目也会被当成最久未用（第十一轮审计）
        val readyItem = item.copy(status = QueueItemStatus.PLAYING, audioPath = audio.path, durationMs = audio.durationMs, audioState = AudioState.READY)
        currentItem = readyItem
        materialCache[mat.id] = mat
        scope.launch(Dispatchers.IO) {
            runCatching { db.audioCacheDao().touch(audio.id, System.currentTimeMillis()) }
            runCatching { db.queueDao().markPlayingAudio(readyItem.id, audio.path, audio.durationMs) }
        }
        itemAudioMs = audio.durationMs
        val meta = MediaMetadata.Builder()
            .setTitle(mat.title)
            .setArtist("有声小筑 · " + (categoryNames[mat.categoryId] ?: "") + " · " + (voice?.displayName ?: ""))
            .setArtworkUri(mediaArtUri)
            .build()
        speech.repeatMode = Player.REPEAT_MODE_OFF
        speech.volume = 1f
        applyPlaybackSpeed("起播")
        speech.setMediaItem(MediaItem.Builder().setUri("file://" + audio.path).setMediaId(mat.id).setMediaMetadata(meta).build())
        speech.prepare(); speech.play()
        placeholder = false
        statusText = ""
        // 合成期间被暂停/接管：音频就绪但不播出，等恢复后再 play；这时不起底乐（原来先起再压回去，600 ms 内又拉起会叠）（第五轮审计 B7）
        if (phase == SessionState.PAUSED) speech.pause()
        else if (phase == SessionState.TAKEOVER) stopSpeechOnly()
        else startBed()
        publish()
        log("PLAY", "开始播讲", mapOf("material" to mat.id, "title" to mat.title, "durationMs" to audio.durationMs, "kind" to item.kind.name))
        scope.launch { logEvent(PlayEventType.START, mat.id, positionMs = 0) }
        startTicker()
        prefetchUpcoming()
    }

    /** 占位静音：让会话播放器处于播放态 → Media3 立即提升前台并显示通知。 */
    private fun playPlaceholder(title: String) {
        placeholder = true
        speech.repeatMode = Player.REPEAT_MODE_ONE
        speech.setMediaItem(silenceItem(title, "有声小筑"))
        speech.volume = 0f
        speech.prepare(); speech.play()
        startBed()
        publish()
    }

    /** 播放语速 = 方案语速 × 主音色语速，用 Media3 变速（保持音高）实现，不重新合成（ADR 0021）。缓存音频都是 1.0× 合成的。 */
    private fun applyPlaybackSpeed(why: String) {
        val speed = ((plan?.speed ?: 1f) * (voice?.speed ?: 1f)).coerceIn(0.7f, 1.4f)
        if (speech.playbackParameters.speed != speed) {
            speech.playbackParameters = PlaybackParameters(speed)
            log("PLAY", "播放语速 " + "%.2f".format(speed) + "×（播放器变速）", mapOf("why" to why))
        }
    }
    private fun silenceItem(title: String, artist: String): MediaItem = MediaItem.Builder()
        .setUri("file://" + silenceFile.absolutePath)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setArtworkUri(mediaArtUri).build())
        .build()

    /** 系统媒体卡片 / 锁屏封面：纸灯插画（Media3 用 BitmapLoader 按 android.resource:// 读取并缓存）。 */
    private val mediaArtUri: Uri by lazy {
        Uri.parse("android.resource://" + packageName + "/" + R.drawable.ys_media_art)
    }

    /**
     * 音乐/留白段结束计时：按「实际播放中的累计时长」nonSpeechAccumMs（由常驻 ticker 累计）判断。
     * 旧写法 delay(ms) 一次性定时有两个坑：暂停期间照样计时；到点时若恰好暂停则跳过推进、恢复后再也没人结束这一段。
     */
    private fun startPhaseTimer(ms: Long) {
        phaseTimer?.cancel()
        phaseTimer = scope.launch {
            while (isActive) {
                delay(500)
                val cur = currentItem ?: return@launch
                if (cur.kind == SegmentKind.SPEECH) return@launch
                val active = phase == SessionState.PLAYING || phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE
                if (active && nonSpeechAccumMs >= (cur.plannedMs ?: ms)) {
                    log("PLAY", "段落计时结束", mapOf("kind" to cur.kind.name, "ms" to nonSpeechAccumMs))
                    phaseTimer = null
                    // 不在 phaseTimer 自身协程里直接 finishItem：避免后续挂起被自己的取消打断
                    scope.launch { finishItem(skipped = false) }
                    return@launch
                }
            }
        }
    }

    /** advance=false：调用方自行推进（插播立即播放、手动结束栏目），避免二次推进。 */
    private suspend fun finishItem(skipped: Boolean, note: String? = null, advance: Boolean = true, reason: SkipReason? = null) {
        val item = currentItem ?: return
        // 进入即同步置空：播完 / 出错 / 跳过同时触发时第二次调用直接返回，不会双写 PlayEvent、两次 onItemFinished（第五轮审计 L5）
        currentItem = null
        cancelOngoingPlay()   // 立即取消本条在途的按需合成协程，不让被跳过的慢合成继续占模型/事后复活
        phaseTimer?.cancel()
        if (item.kind == SegmentKind.SPEECH) releaseBed(if (skipped) "跳过" else "播完")
        val durationMs = if (item.kind == SegmentKind.SPEECH) {
            if (placeholder) 0L else if (skipped) speech.currentPosition.coerceAtLeast(0L) else (itemAudioMs.takeIf { it > 0 } ?: item.durationMs ?: speech.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
        } else if (skipped) (nowMs() - itemStartedAt).coerceIn(0L, item.plannedMs ?: Long.MAX_VALUE) else item.plannedMs ?: 0L
        val mat = item.materialId?.let { withContext(Dispatchers.IO) { db.materialDao().byId(it) } }
        // 先用播前状态把素材归入滚动窗口象限，再写 lastPlayedAt
        if (session != null) schedule = scheduler.onItemFinished(schedule, skipped, item, durationMs, pool)
        if (mat != null && durationMs > 0) {
            val now = System.currentTimeMillis()
            withContext(Dispatchers.IO) { db.materialDao().markPlayed(mat.id, now) }
            pool = pool.copy(byCategory = pool.byCategory.mapValues { (_, list) -> list.map { if (it.id == mat.id) it.copy(lastPlayedAt = now, playCount = it.playCount + 1) else it } })
        }
        withContext(Dispatchers.IO) {
            db.queueDao().setStatus(item.id, if (skipped) QueueItemStatus.SKIPPED.name else QueueItemStatus.DONE.name)
            db.playEventDao().insert(PlayEvent(0, item.sessionId, item.materialId, if (skipped) PlayEventType.SKIP else PlayEventType.COMPLETE, System.currentTimeMillis(), durationMs, note, if (skipped) (reason ?: SkipReason.USER_NEXT).name else null))
        }
        log("PLAY", if (skipped) "跳过" else "播完", mapOf("material" to item.materialId, "durationMs" to durationMs, "kind" to item.kind.name))
        if (session == null) return
        stopSpeechOnly()
        if (!advance) {
            // 调用方自行铺段（musicOnly/silence 铺好后各自 drain）或紧接着调 advance()（点播立即插播/结束栏目，由 advance() 锁内原子消费）
            return
        }
        // 先留段间间隔再推进：留白期间 afterItem 仍在队列里、用户还能撤销；advance() 在 advanceMutex 内原子消费 afterItem 并紧接选条，
        // 杜绝「异步先选好了普通下一条、插播随后才进 pendingInserts 被压到更后面」的错序。放独立协程避免与 dispatcher.mutex 死锁。
        scope.launch {
            val segNow = schedule.segments.getOrNull(schedule.segmentIndex)
            var gap = segNow?.takeIf { schedule.completedInSegment > 0 }?.gapSeconds ?: 0
            if (segNow?.kind == SegmentKind.SPEECH && schedule.completedInSegment > 0 && control.stageRule(control.currentStageKey())?.let { com.yousheng.live.core.model.StageRules.isMaking(it) } == true) {
                if (gap < 20) gap = 20
            }
            delay(maxOf(gap * 1000L, 100L))
            if (session == null) return@launch
            // 间隙里若已被跳过 / 点播推进到新条目，这次延迟推进作废，否则连跳两条（第十轮审计）
            if (currentItem != null) return@launch
            // 只听音乐/留白期间按「下一条」：结束该模式，回到正常播讲并推进
            if (phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE) { phase = SessionState.PLAYING; phaseBeforePause = SessionState.PLAYING }
            if (phase != SessionState.PLAYING) { publish(); return@launch }
            advance()
        }
    }

    /** 试听用的素材副本：只取开头 ≤110 字并单独缓存（id 加 :preview），不动原素材 */
    private fun Material.previewTarget(): Material =
        // 试听副本去掉声音剧本/分段（它们带全文），让渲染器按截断后的 speechText 朗读
        if (speechText.length <= 110) this else copy(id = id + ":preview", soundScriptJson = null, segmentsJson = null, speechText = speechText.trim().take(110).let { t ->
            val cut = t.lastIndexOfAny(charArrayOf('。', '！', '？', '；', '\n', '.', '!', '?'))
            if (cut >= 30) t.take(cut + 1) else t
        })

    private fun stopSpeechOnly() {
        speech.repeatMode = Player.REPEAT_MODE_OFF
        speech.stop()
        speech.volume = 1f
    }

    /** 失去音频焦点 / 拔耳机：播放器已被 ExoPlayer 停下，状态机跟着进「已暂停」，底乐也要停——否则首页仍显示直播中、只剩音乐在响（第五轮审计 A1/A2）。 */
    private suspend fun onExternalPause(why: String) {
        if (phase != SessionState.PLAYING && phase != SessionState.MUSIC_ONLY && phase != SessionState.SILENCE) return
        phaseBeforePause = phase
        phase = SessionState.PAUSED
        stopBed()
        logEvent(PlayEventType.PAUSE, currentItem?.materialId, speech.currentPosition, why)
        log("PLAY", "系统暂停：" + why, mapOf("phase" to phaseBeforePause.name))
        publish()
    }

    /** 点播等「必须出声」的操作前，把暂停 / 接管 / 只听音乐 / 留白态拉回播讲态；按住说话中不动（松手由 pttEnd 恢复）。 */
    private suspend fun resumeToPlaying(why: String) {
        if (phase == SessionState.PLAYING || pttHold) return
        val from = phase
        if (from == SessionState.TAKEOVER) logEvent(PlayEventType.TAKEOVER_END, currentItem?.materialId, speech.currentPosition)
        phaseBeforePause = SessionState.PLAYING
        phase = SessionState.PLAYING
        log("PLAY", why + "：回到播讲态", mapOf("from" to from.name))
        publish()
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            var last = nowMs()
            while (isActive) {
                delay(1000)
                val now = nowMs()
                val dt = (now - last).coerceIn(0L, 5_000L)
                last = now
                if (session != null || phase != SessionState.IDLE) {
                    val active = phase == SessionState.PLAYING || phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE
                    val speechRunning = currentItem?.kind == SegmentKind.SPEECH && !placeholder
                    if (active && !speechRunning) nonSpeechAccumMs += dt
                    publish()
                }
            }
        }
    }

    // ------------------------------------------------------------------ 合成

    /** 这个引擎现在配置齐全吗：云端要填了 Key，本地要模型文件齐。只做便宜检查，不加载模型；要读盘，调用方放 IO */
    private fun engineConfigured(id: String): Boolean = when (id) {
        CloudTtsEngine.ID -> cloudCfg?.isConfigured == true
        ZipVoiceTtsEngine.ID -> ZipVoiceTtsEngine.modelStatus(applicationContext).second.isEmpty()
        SuxinLightTtsEngine.ID -> SuxinLightTtsEngine.modelStatus(applicationContext).second.isEmpty()
        MatchaTtsEngine.ID -> MatchaTtsEngine.modelStatus(applicationContext).ready
        MossTtsEngine.ID -> MossTtsEngine.modelStatus(applicationContext).ready
        else -> false
    }

    /** 这个引擎是不是在故障冷却里。冷却只管「现在别再拿它合成」，它以前合成的音频照样能播 */
    private fun engineCooling(id: String): Boolean = when (id) {
        CloudTtsEngine.ID -> nowMs() < cloudCooldownUntil
        ZipVoiceTtsEngine.ID -> nowMs() < zipCooldownUntil
        SuxinLightTtsEngine.ID -> nowMs() < suxinCooldownUntil
        MatchaTtsEngine.ID -> nowMs() < matchaCooldownUntil
        MossTtsEngine.ID -> nowMs() < mossCooldownUntil
        else -> false
    }

    /** 现在真要合成会先用哪个引擎：按 engineOrder 跳过冷却中 / 模型缺失 / 云端未配置的；只做便宜检查，不加载模型。
     *  全都不行时退回顺序里的第一个（只当标签用；真去合成时 synthesizeMaterial 仍按 engineOrder 逐个试） */
    private suspend fun plannedEngineId(mat: Material? = null): String? = withContext(Dispatchers.IO) {
        engineOrder(mat).firstOrNull { id -> engineConfigured(id) && !engineCooling(id) }
    } ?: engineOrder(mat).firstOrNull()

    /** 当前引擎顺序里配置齐全的引擎 → 优先级（越小越优先），不看冷却；[mat] 给出时按这条素材的引擎顺序（MOSS 超短句排到最后） */
    private suspend fun playableEngineRank(mat: Material? = null): Map<String, Int> = withContext(Dispatchers.IO) {
        engineOrder(mat).distinct().mapIndexed { i, id -> id to i }.filter { engineConfigured(it.first) }.toMap()
    }

    /** 现在算「本场音色的音频」能直接播的缓存行，按引擎优先级从高到低排。
     *  不看引擎冷却（2026-12-23 复审 H5：此前只认「计划引擎」的行，首选引擎一次故障冷却 45 秒，它合成的整库缓存就都「看不见」，前瞻 / 补货 /
     *  按需拿回退引擎重合成一遍——云端计费、固定音色下还换了声；冷却一结束这些行又成了没人认领的行）。引擎要在当前引擎顺序里且配置齐全
     *  （云端没 Key、本地模型缺失的不算）；固定音色且与行的引擎家族相符时必须是会话音色本身（换了主音色就不能播旧声音，12-21「变女声」
     *  同类问题）；随机 / AI 搭配或家族不符时，该引擎的任一音色都算。播放入口、前瞻、readyAudio、库存统计都必须用这一个口径，
     *  否则会各算各的：前瞻以为缺音频每 30 秒重合成一遍、补货以为一条音频都没有 */
    private suspend fun audioRowsFor(v: VoiceProfile): List<com.yousheng.live.core.model.AudioCache> {
        val rank = playableEngineRank()
        if (rank.isEmpty()) return emptyList()
        return rowsPlayableBy(withContext(Dispatchers.IO) { db.audioCacheDao().all() }, v, rank)
    }

    /** [audioRowsFor] 的筛选与排序，单独抽出来给只查一条素材的路径用（findCached 只读这条素材的行，不必每次全表，复审 L2） */
    private fun rowsPlayableBy(rows: List<com.yousheng.live.core.model.AudioCache>, v: VoiceProfile, rank: Map<String, Int>): List<com.yousheng.live.core.model.AudioCache> =
        rows
            .filter { c -> c.engineId in rank && (settings.voiceMode != "fixed" || !sameFamilyId(v.engineId, c.engineId) || c.voiceId == v.id) }
            .sortedBy { rank.getValue(it.engineId) }

    /** 查这条素材现在能不能直接播的缓存，取优先级最高、现在真能播的那一行（行怎么筛见 [audioRowsFor]） */
    private suspend fun findCached(mat: Material): AudioCache? {
        val v = voice ?: return null
        // 只读这条素材的行再按同一口径筛（此前每次条目边界 / 前瞻 / 补货查缓存都把整张 audio_cache 读出来，大库上白读，复审 L2）
        val rank = playableEngineRank(mat)
        val allRows = withContext(Dispatchers.IO) { db.audioCacheDao().byMaterial(mat.id) }
        val rows = if (rank.isEmpty()) emptyList() else rowsPlayableBy(allRows, v, rank)
        if (rows.isEmpty() && com.yousheng.live.BuildConfig.DEBUG) Log.i("YS/CACHE", "缓存未命中 material=" + mat.title + " voice=" + v.id + " mode=" + settings.voiceMode + " engine=" + settings.ttsEngine + " planned=" + plannedEngineId(mat) + " allRows=" + allRows.map { it.voiceId + "@" + it.engineId })
        val voices = allRows.map { it.voiceId }.distinct().mapNotNull { withContext(Dispatchers.IO) { db.voiceProfileDao().byId(it) } }.associateBy { it.id }
        for (c in rows) rowPlayable(mat, c, voices)?.let { return it }
        return null
    }

    /** 这一行现在能不能播：音色还在且没被禁用（已禁用音色的旧音频不再照播，复审 L3）、签名相符、文件在、时长 > 0、第二音色对得上。
     *  签名不符 / 文件已经不在的行顺手删掉不留孤儿（此前文件丢了只返回 null，行永远留着被算成「已有音频」，复审 L3） */
    private suspend fun rowPlayable(mat: Material, c: AudioCache, voices: Map<String, VoiceProfile>): AudioCache? {
        val rv = voices[c.voiceId]?.takeIf { !it.disabled }?.copy(engineId = c.engineId, modelVersion = c.modelVersion) ?: return null
        // 签名不符（语速/情绪/第二音色/停顿倍率/读法规则/引擎版本变了）：旧音频不能复用，顺手删掉不留孤儿（PRD F-13 cacheKey）
        if (c.sig != cacheSigOf(mat, rv, expectedDuo(mat), settings)) {
            cacheWriteMutex.withLock {             withContext(Dispatchers.IO) { runCatching { File(c.path).delete() }; db.audioCacheDao().delete(c.id) }}
            log("CACHE", "缓存签名已变，旧音频作废", mapOf("material" to mat.id))
            return null
        }
        // 文件存在性要读盘：放 IO 线程
        return withContext(Dispatchers.IO) {
            // 文件不在时删行也拿着写锁：否则正重写到一半（临时文件还没改名）的那条，旧行刚删、新行随后写回，文件却已不在
            cacheWriteMutex.withLock {             if (!File(c.path).exists()) { db.audioCacheDao().delete(c.id); null } else c.takeIf { it.durationMs > 0 && duoCurrent(mat, it) } }
        }
    }

    /** 后台合成（前瞻 / 补货）眼里这条还要不要合成：能播的行里最好的那个，引擎优先级不低于现在能用来合成的引擎才算够。
     *  首选引擎冷却期间由回退引擎合成（固定音色下甚至换了声）的行照播、不重复合成；首选引擎一恢复，这里就返回 true，后台重合成换回来（复审 H5） */
    private suspend fun needsSynthesis(mat: Material): Boolean {
        if (mat.id in contentFailed) return false   // 所有引擎都读不出来，这场里不再重试（复审 H8）
        val best = findCached(mat) ?: return true
        val order = engineOrder(mat)
        val planned = plannedEngineId(mat) ?: return false
        fun rank(id: String) = order.indexOf(id).let { if (it < 0) Int.MAX_VALUE else it }
        return rank(best.engineId) > rank(planned)
    }

    /** 算「期望的签名」时该按哪个第二音色算：设了第二音色且它的引擎现在能用 → 真的双音色；引擎不可用（冷却 / 模型缺失）→ 按「没有第二音色」算，
     *  与合成侧降级时写进行的签名一致（复审 M3）。引擎恢复后期望签名变了，降级版自然作废、由前瞻重合成回双音色 */
    private suspend fun expectedDuo(mat: Material): VoiceProfile? = withContext(Dispatchers.IO) {
        duoVoiceFor(mat, settings)?.takeIf { engineConfigured(it.engineId) && !engineCooling(it.engineId) }
    }

    /** 双人对话稿的缓存文件名带第二音色 id；刚设置或更换第二音色后，旧的单音色缓存不能再用（缓存键 = 素材 + 主音色 + 第二音色，ADR 0013 补充） */
    private fun duoCurrent(mat: Material, c: com.yousheng.live.core.model.AudioCache): Boolean {
        val duoId = settings.duoVoiceId
        if (duoId.isBlank() || !SoundScriptRenderer.hasRoles(mat)) return true
        return c.path.endsWith("_" + duoId + ".wav")
    }
    /** 送引擎文本的指纹（多音字规则按设置快照 s 施加）；是否合并段、吃不吃 pace 由 [SpeechParts] 按引擎家族静态判定 */
    private fun spokenPartsSig(mat: Material, v: VoiceProfile, duo: VoiceProfile?, s: Settings): String =
        SpeechParts.fingerprint(mat, v, duo, s.pauseScale / 100f,
            { spoken(it, s, v.engineId) }, { spoken(it, s, (duo ?: v).engineId) })

    /** 缓存签名（PRD F-13 cacheKey）：实际送引擎的每段文本 + 引擎与模型版本 + 主/第二音色与表演参数（第二音色的语速参与合成）+ 停顿倍率 + 补充词典版本 + 后处理版本。
     *  方案语速与主音色语速不在签名里：它们由播放器变速实现（第十轮，ADR 0021），改语速不作废音频。
     *  文本按送引擎前的最终形态算（2026-12-23）：改一条多音字规则或补充词典，只有真的被改写到的素材签名才变，其余缓存照常命中 */
    private suspend fun cacheSigOf(mat: Material, v: VoiceProfile, duo: VoiceProfile?, s: Settings): String = withContext(Dispatchers.IO) {
        val raw = listOf("v4", spokenPartsSig(mat, v, duo, s),
            v.id, v.speakerId, v.params, v.engineId, v.modelVersion,
            duo?.let { it.id + "|" + it.speakerId + "|" + "%.2f".format(it.speed) + "|" + it.params } ?: "-",
            s.pauseScale.toString(), ZipVoiceTtsEngine.LEXICON_EXTRA_VERSION.toString(),
            AudioPost.VERSION.toString(), AudioPost.CLOUD_NORM_VERSION.toString(),
            // 云端合成语速（云端音色才生效）、ZipVoice 步数（ZipVoice 音色才生效）、文本归一规则版本（复审 M5：改了这些，旧音频此前不作废）
            if (v.engineId == CloudTtsEngine.ID || duo?.engineId == CloudTtsEngine.ID) "%.2f".format(cloudSpeedForSig()) else "-",
            // MOSS 数字读法规则版本只在 MOSS 行占位，非 MOSS 非 ZipVoice 行保持 "-"，不改动其它引擎既有签名（2026-12-23）
            if (v.engineId == ZipVoiceTtsEngine.ID || duo?.engineId == ZipVoiceTtsEngine.ID) "z" + s.zipSteps + "o" + ZipVoicePrep.OUTPUT_VERSION
            else if (v.engineId == MossTtsEngine.ID || duo?.engineId == MossTtsEngine.ID) "mnum" + NumberSpeech.VERSION else "-",
            "st" + SpokenText.VERSION).joinToString("\u0001")
        com.yousheng.live.core.data.TextNormalizer.sha256(raw)
    }

    /** 算签名用的云端语速：云引擎还没建（服务刚起）时直接读配置，签名不会因为「读得早」少一项 */
    private suspend fun cloudSpeedForSig(): Float = cloudCfg?.speed ?: AppGraph.settings.cloudTts.first().speed

    /** 素材带角色且设了第二音色时取第二音色：它的语速参与合成，所以进签名 */
    private suspend fun duoVoiceFor(mat: Material, s: Settings): VoiceProfile? =
        if (s.duoVoiceId.isNotBlank() && SoundScriptRenderer.hasRoles(mat)) db.voiceProfileDao().byId(s.duoVoiceId) else null

    private suspend fun cacheSig(mat: Material, v: VoiceProfile): String = cacheSigOf(mat, v, duoVoiceFor(mat, settings), settings)

    /** 音频缓存上限（PRD F-13 LRU 淘汰）：超过 Settings.audioCacheMaxMb 时从最久未用删起，当前条目与接下来几条不动。 */
    private suspend fun trimAudioCache() {
        val capMb = settings.audioCacheMaxMb
        if (capMb <= 0) return
        val cap = capMb * 1024L * 1024L
        val rows = withContext(Dispatchers.IO) { db.audioCacheDao().all() }   // 已按 lastUsedAt 升序
        var total = rows.sumOf { it.sizeBytes }
        if (total <= cap) return
        val keep = HashSet<String>()
        currentItem?.materialId?.let { keep.add(it) }
        synthesizing.forEach { keep.add(it) }   // 正在合成的素材不删，否则写完就被淘汰
        preSynthQueue.forEach { keep.add(it) }
        session?.let { s -> withContext(Dispatchers.IO) { db.queueDao().bySession(s.id) }.filter { it.status == QueueItemStatus.PENDING }.take(6).mapNotNull { it.materialId }.forEach { keep.add(it) } }
        var dropped = 0
        for (r in rows) {
            if (total <= cap * 9 / 10) break
            if (r.materialId in keep) continue
            withContext(Dispatchers.IO) { runCatching { File(r.path).delete() }; db.audioCacheDao().delete(r.id) }
            total -= r.sizeBytes; dropped++
        }
        if (dropped > 0) log("CACHE", "缓存超上限，按最久未用淘汰", mapOf("条数" to dropped, "上限MB" to capMb, "剩余MB" to total / 1024 / 1024))
    }

    /** 按素材分段合成并用静音拼接（谜语留 3 秒再揭答案；V1.2：有声音剧本时按剧本分段，表演提示按引擎能力降级）。返回 null 表示失败或被抢占。 */
    /** 云端 TTS 请求失败后的冷却：期间不再发请求（断网/限流时每条都等超时等于冷场），由底乐垫场度过 */
    private var cloudCooldownUntil = 0L
    /** 最近一次合成失败的原因（被抢占/取消不算），用于垫场提示与日志 */
    @Volatile private var lastSynthError: String? = null
    /** 最近一段合成里引擎没记成故障的失败原因，分两类：内容读不出来（空文本 / 合成结果为空）与其它（未加载 / 输出异常…）；外层据此定性（复审 H8） */
    @Volatile private var lastContentError: String? = null
    @Volatile private var lastUnknownError: String? = null
    /** 这一场里所有引擎都读不出来的素材：补货 / 前瞻不再重试（每轮再撞一遍只是白烧 CPU），播到直接跳过；换一场清空 */
    private val contentFailed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** 连续垫场次数：云端一直不可用时垫场时长逐次加长（1→5 分钟），成功一次即归零 */
    private var cloudBridgeCount = 0
    /** 方案可播内容耗尽后已垫场的次数：调度出下一条就归零；超过上限才真正结束会话 */
    private var exhaustedWaits = 0

    /** 方案耗尽、底乐垫场期间，补货状态前面带上垫场说明，否则用户只看到「生成 0 条」不知道在等什么 */
    private fun bedPrefix(): String = when {
        exhaustedWaits > MAX_EXHAUSTED_WAITS -> "方案可播内容已播完，垫场 " + MAX_EXHAUSTED_WAITS * EXHAUSTED_WAIT_MIN + " 分钟仍没有新内容，播讲结束 · "
        exhaustedWaits > 0 && session != null -> "方案可播内容已播完，底乐垫场中（第 " + exhaustedWaits + "/" + MAX_EXHAUSTED_WAITS + " 次）· "
        else -> ""
    }
    /** 上一次进入冷却的原因（冷却期内每次垫场都提示） */
    private var cloudLastFault: String = ""
    /** 本地 ZipVoice 的冷却与上次失败原因（ADR 0010） */
    private var zipCooldownUntil = 0L
    private var zipLastFault: String = ""
    private var suxinCooldownUntil = 0L
    private var suxinLastFault: String = ""
    private var matchaCooldownUntil = 0L
    private var matchaLastFault: String = ""
    private var mossCooldownUntil = 0L
    private var mossLastFault: String = ""
    private var zipFailLogged = false
    /** 每引擎连续失败计数（ADR 0029）：冷却分级与成功清零，只在服务主线程的合成协程里读写 */
    private val engineFaults = TtsFaultTracker()
    /** 其它本地引擎「疑似偏短」时的回识别抽查（与 MOSS 块级校验同一个实现，共用按住说话的 ASR） */
    private val localCoverage = TtsCoverageVerifier { AppGraph.asr }

    /**
     * 本地模型文件就绪快照（引擎 id → 目录与缺失文件）：读盘只在 IO 线程做，主线程里的 publish() 与 unavailableReason() 只读缓存
     * （debug StrictMode 基线：主线程不碰磁盘）。下载 / 导入完成时服务收不到通知，所以快照超过 TTL 就由 IO 任务重读、有变化再 publish。
     */
    private data class ModelFiles(val dir: File, val missing: List<String>) { val ready get() = missing.isEmpty() }
    @Volatile private var modelFiles: Map<String, ModelFiles>? = null   // null = 服务启动后还没读过
    @Volatile private var modelFilesAt = 0L
    private val modelFilesRefreshing = AtomicBoolean(false)

    /**
     * 按设置与温控依次尝试引擎（ADR 0010）：auto = 跟随所选音色家族（选了云端音色先云端、选了本地克隆先本地；没选固定音色时云端优先）；
     * zipvoice / cloud 只用指定的一个。任一引擎成功即返回；失败者进入冷却并释放，全部失败交给调用方垫场。
     */
    /** 引擎在本次合成里记了故障（lastFaultAt ≥ t0，两者都是单调钟 nowMs）：进冷却、写 lastSynthError。主音色与第二音色引擎共用，返回是否记了故障。 */
    private fun penalize(e: TtsEngine, t0: Long): Boolean {
        val faultAt = (e as? com.yousheng.live.engine.tts.FaultReportingTtsEngine)?.lastFaultAt ?: 0L
        if (faultAt < t0) return false
        val why = (e as? com.yousheng.live.engine.tts.FaultReportingTtsEngine)?.lastFault ?: "合成失败"
        // ADR 0029：同一引擎连续失败冷却升级 45 s → 2 → 5 → 10 分钟（OOM 5 分钟起），成功一次清零
        val coolMs = engineFaults.recordFailure(e.id, why)
        val streak = engineFaults.consecutive(e.id)
        when (e) {
            is CloudTtsEngine -> { cloudCooldownUntil = nowMs() + coolMs; cloudLastFault = why; log("TTS", "云端 TTS 合成失败，进入冷却", mapOf("error" to why, "cooldownMs" to coolMs, "streak" to streak)) }
            is ZipVoiceTtsEngine -> { zipCooldownUntil = nowMs() + coolMs; zipLastFault = why; log("TTS", "ZipVoice 合成失败，进入冷却", mapOf("error" to why, "cooldownMs" to coolMs, "streak" to streak)) }
            is SuxinLightTtsEngine -> { suxinCooldownUntil = nowMs() + coolMs; suxinLastFault = why; log("TTS", "Suxin-Light 合成失败，进入冷却", mapOf("error" to why, "cooldownMs" to coolMs, "streak" to streak)) }
            is MatchaTtsEngine -> { matchaCooldownUntil = nowMs() + coolMs; matchaLastFault = why; log("TTS", "Matcha-Baker 合成失败，进入冷却", mapOf("error" to why, "cooldownMs" to coolMs, "streak" to streak)) }
            is MossTtsEngine -> { mossCooldownUntil = nowMs() + coolMs; mossLastFault = why; log("TTS", "MOSS-TTS-Nano 合成失败，进入冷却", mapOf("error" to why, "cooldownMs" to coolMs, "streak" to streak)) }
            else -> return false
        }
        lastSynthError = why
        return true
    }

    /** 「内容读不出来」类失败的文案：引擎没记故障，换个引擎可能读得出来；所有引擎都读不出来才是内容本身的问题（纯英文、空文本…） */
    private fun isContentError(msg: String?): Boolean =
        msg != null && msg in setOf("合成结果为空", "空文本", "没有可合成的文本", "文本没有可用音素", "文本分词为空", "MOSS 没有生成任何音频帧")

    private suspend fun synthesizeMaterial(mat: Material): AudioCache? {
        val t0 = nowMs()
        val gen = synthGen.get()
        lastSynthError = null
        var contentError: String? = null     // 这一轮里遇到过的「内容读不出来」
        var otherError: String? = null       // 这一轮里遇到过的、引擎没记故障的其它失败（未加载 / 输出异常…）
        var infraError: String? = null       // 这一轮里遇到过的引擎 / 配置故障（进了冷却，或模型 / 云端不可用）
        for (engineId in engineOrder(mat)) {
            // 没人要这份音频了（播讲已停，也不是试听 / 预合成）：不再逐个引擎试。
            // 实测：补货在本地锁后面排到停止之后，锁一放开就接着合成，每个引擎都瞬间失败，却把 Matcha / MOSS / Suxin 逐个加载了一遍
            if (onDemand.get() + bgDemand.get() == 0 || (session == null && !previewing.get() && !preSynthing.get())) { lastSynthError = PREEMPTED; return null }
            val eng = acquireEngine(engineId)
            if (eng == null) {
                if (lastSynthError == null) { refreshModelFiles(); lastSynthError = unavailableReason(engineId) }   // 先在 IO 线程读一次模型文件，原因才是准的
                infraError = lastSynthError
                continue
            }
            lastContentError = null; lastUnknownError = null
            val r = synthesizeWith(eng, mat)
            if (r != null) { cloudBridgeCount = 0; pool = pool.copy(readyAudio = pool.readyAudio + mat.id); return r }
            // 被抢占：不再试下一个引擎（省一次云端调用），也不算故障
            if (synthGen.get() != gen) { lastSynthError = PREEMPTED; return null }
            // 音色配置问题（参考文本为空/含英文）：引擎没记故障，错误文案由 synthesizeWith 写好；本地用不了换云端是换成别人的声音，不再往下试
            val faultAt = (eng as? com.yousheng.live.engine.tts.FaultReportingTtsEngine)?.lastFaultAt ?: 0L
            if (r == null && lastSynthError != null && lastSynthError != PREEMPTED && faultAt < t0) return null
            // 单条失败（异常/空结果）：按真正记了故障的引擎进冷却并释放，换下一个引擎；被抢占（session 变化）不算故障。
            // 第二音色引擎在 synthesizeWith 里失败也走 penalize（第六轮审计：此前 engine 字段已被 duo 引擎占用，engine === eng 为假 →
            // 不冷却、lastSynthError 置成「被抢占」→ playItem 无限重试同一条）
            if (r == null && penalize(eng, t0)) {
                eng.release()
                if (eng is CloudTtsEngine) cloudInst = null
                if (eng is ZipVoiceTtsEngine) zipInst = null
                if (eng is SuxinLightTtsEngine) suxinInst = null
                if (eng is MatchaTtsEngine) matchaInst = null
                if (eng is MossTtsEngine) mossInst = null
                if (engine === eng) engine = null
                infraError = lastSynthError
            }
            // 引擎没记故障、也没写原因（或只是上一个引擎留下的「被抢占」占位）：多半是这段内容它读不出来（空结果 / 空文本 / 音素为空），
            // 不算引擎故障，记下原因换下一个引擎试
            if (r == null && (lastSynthError == null || lastSynthError == PREEMPTED)) {
                lastContentError?.let { contentError = it }
                lastUnknownError?.let { otherError = it }
                lastSynthError = PREEMPTED
            }
        }
        // 所有引擎都没合成出来，按这一轮见过的失败定性（复审 H8：此前一律当「引擎不可用」，垫场 1–5 分钟后撞同一条、还被记成一次跳过）：
        // 只有内容类失败 → 这条读不出来，交给播放入口直接跳过；有引擎 / 配置故障 → 引擎暂不可用，照旧垫场后重试
        if (infraError == null && contentError != null && otherError == null) {
            contentFailed += mat.id
            lastSynthError = CONTENT_PREFIX + contentError
            log("TTS", "所有引擎都读不出这条内容", mapOf("material" to mat.title, "error" to contentError))
        } else if (lastSynthError == PREEMPTED && otherError != null) lastSynthError = otherError
        return null
    }
    /**
     * 引擎尝试顺序：音色家族优先（选了云端音色先试云端，选了本地克隆先试本地）；
     * 没有固定音色时「自动」= 云端优先（已配置 Key）：Ace 3 真机实测本地 ZipVoice int8 合成 RTF 1.5–2.5 跑不过实时、
     * 两分钟内温控升到 3、输出带杂音，云端 CosyVoice2 音质与延迟都更好；本地只做离线/失败兜底（ADR 0010 修订）。
     */
    private fun engineOrder(mat: Material? = null): List<String> {
        val base = when (settings.ttsEngine) {
        "zipvoice" -> listOf(ZipVoiceTtsEngine.ID)
        "suxin-light" -> listOf(SuxinLightTtsEngine.ID)
        MatchaTtsEngine.ID -> listOf(MatchaTtsEngine.ID)
        MossTtsEngine.ID -> listOf(MossTtsEngine.ID)
        "cloud" -> listOf(CloudTtsEngine.ID)
        else -> {
            val id = voice?.id ?: settings.voiceId
            val local = listOf(ZipVoiceTtsEngine.ID, MatchaTtsEngine.ID, MossTtsEngine.ID, SuxinLightTtsEngine.ID)
            val voiceIsCloud = id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX)
            val voiceIsLocal = id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) || FixedLocalEngines.isVoice(id)
            // MOSS 内置音色只有 MOSS 引擎能播：别的本地引擎没有这个人的提示码，退到云端就是换成别人的声音，所以失败后不再往下试
            val mossVoice = FixedLocalEngines.specOfVoice(id)?.id == MossTtsEngine.ID
            when {
                voiceIsCloud -> listOf(CloudTtsEngine.ID) + local
                id == SuxinLightTtsEngine.VOICE_ID -> listOf(SuxinLightTtsEngine.ID, CloudTtsEngine.ID, ZipVoiceTtsEngine.ID)
                id == MatchaTtsEngine.VOICE_ID -> listOf(MatchaTtsEngine.ID, CloudTtsEngine.ID, ZipVoiceTtsEngine.ID)
                mossVoice -> listOf(MossTtsEngine.ID)
                voiceIsLocal -> listOf(ZipVoiceTtsEngine.ID, CloudTtsEngine.ID, MatchaTtsEngine.ID, MossTtsEngine.ID, SuxinLightTtsEngine.ID)
                cloudCfg?.isConfigured == true -> listOf(CloudTtsEngine.ID) + local
                else -> local + CloudTtsEngine.ID
            }
        }
        }
        var out = base
        // 「固定音色不换声」（ADR 0029，默认关）：固定模式只留在当前音色的引擎上——首选引擎失败宁可垫场，也不悄悄换成别人的声音。
        // 随机 / AI 搭配本来就会换音色，不受此限；过滤后为空（音色引擎与显式指定的引擎不符）时退回原顺序
        if (settings.voiceStrict && settings.voiceMode == "fixed") voice?.engineId?.let { ve ->
            out.filter { it == ve }.takeIf { it.isNotEmpty() }?.let { out = it }
        }
        // MOSS 超短句不稳（实测 2–6 字 6 条里 5 条续说 / 幻听）：自动兜底链里把它排到最后；显式指定 MOSS 引擎或固定 MOSS 音色的顺序本来只有 MOSS，不动
        if (mat != null && out.size > 1 && out.contains(MossTtsEngine.ID) && settings.ttsEngine != MossTtsEngine.ID &&
            TtsSanity.tooShortForMoss(mat.speechText.ifBlank { mat.displayText })) out = out.filter { it != MossTtsEngine.ID } + MossTtsEngine.ID
        return out
    }

    /** 音色现在能不能用；不能用时返回给用户看的原因（云端没配 Key / 参考文本含英文 / 模型缺失 / 已停用引擎） */
    private suspend fun voiceRejectReason(v: VoiceProfile): String? {
        val cur = voice?.displayName ?: "当前音色"
        val cloud = v.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX)
        // 模型就绪与参考文本检查都要读盘：放 IO 线程（debug StrictMode 基线：主线程不碰磁盘）
        val (fixedReady, zipReady, zipUsable) = withContext(Dispatchers.IO) {
            Triple(
                FixedLocalEngines.spec(v.engineId)?.let { FixedLocalEngines.isReady(applicationContext, it.id) },
                ZipVoiceTtsEngine.isModelReady(applicationContext),
                ZipVoiceTtsEngine.voiceUsable(applicationContext, v.id),
            )
        }
        return when {
            v.disabled -> "「" + v.displayName + "」已禁用：到「音色管理」点「启用」后再选（现在继续用「" + cur + "」）"
            com.yousheng.live.core.data.isLegacyVoiceId(v.id) -> "「" + v.displayName + "」来自已停用的引擎，用不了了，请换一个音色"
            // 设置里固定了本地引擎时只有它的音色能播（voiceFor 会换成固定音色，回执却写「已切换」）：提示先改回自动
            FixedLocalEngines.spec(settings.ttsEngine)?.let { s -> !s.isVoice(v.id) } == true -> "当前只用「" + FixedLocalEngines.spec(settings.ttsEngine)!!.label + "」，用不了「" + v.displayName + "」：到「语音控制」把播讲引擎改回「自动」后再选它（现在继续用「" + cur + "」）"
            cloud && cloudCfg?.isConfigured != true -> "「" + v.displayName + "」是云端音色：先到「AI 设置」或「音色管理」填好硅基流动 API Key 再选它（现在继续用「" + cur + "」）"
            !cloud && fixedReady == false -> FixedLocalEngines.spec(v.engineId)!!.label + " 模型缺失，本地音色暂时用不了（现在继续用「" + cur + "」）"
            !cloud && !FixedLocalEngines.isFixed(v.engineId) && !zipReady -> "本地模型缺失，本地音色暂时用不了：到「语音控制」下载本地离线模型或配置在线 TTS（现在继续用「" + cur + "」）"
            !cloud && !FixedLocalEngines.isFixed(v.engineId) && !zipUsable -> "「" + v.displayName + "」的参考文本为空或含英文，本地引擎用不了：到「音色管理」改成中文参考文本，或先选别的音色（现在继续用「" + cur + "」）"
            else -> null
        }
    }

    /** 清掉已停用引擎（Kokoro / CosyVoice3）留在库里的音色，避免首页还能选到 */
    private suspend fun purgeLegacyVoices() = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        dao.all().filter { com.yousheng.live.core.data.isLegacyVoiceId(it.id) }.forEach { dao.delete(it) }
    }

    private fun cloudUnavailableReason(): String =
        if (cloudCfg?.isConfigured != true) "未配置云端 TTS" else if (nowMs() < cloudCooldownUntil) "云端冷却中（上次失败：" + cloudLastFault + "）" else "云端未就绪"

    /** 在 IO 线程重读四个本地引擎的模型文件；返回快照是否变了（首次填充也算变），读失败保留旧快照 */
    private suspend fun refreshModelFiles(): Boolean {
        val before = modelFiles
        val now = runCatching {
            withContext(Dispatchers.IO) {
                mapOf(
                    ZipVoiceTtsEngine.ID to ZipVoiceTtsEngine.modelStatus(applicationContext).let { ModelFiles(it.first, it.second) },
                    SuxinLightTtsEngine.ID to SuxinLightTtsEngine.modelStatus(applicationContext).let { ModelFiles(it.first, it.second) },
                    MatchaTtsEngine.ID to MatchaTtsEngine.modelStatus(applicationContext).let { ModelFiles(it.dir, it.missing) },
                    MossTtsEngine.ID to MossTtsEngine.modelStatus(applicationContext).let { ModelFiles(it.dir, it.missing) },
                )
            }
        }.getOrElse { Log.w(TAG, "读取模型文件状态失败，沿用上次快照", it); return false }
        modelFiles = now
        modelFilesAt = nowMs()
        return before != now
    }

    /** 快照过期就在后台重读（同一时刻只跑一个），读出变化再 publish；主线程从不读盘 */
    private fun refreshModelFilesIfStale() {
        if (modelFiles != null && nowMs() - modelFilesAt < MODEL_FILES_TTL_MS) return
        if (!modelFilesRefreshing.compareAndSet(false, true)) return
        scope.launch {
            try { if (refreshModelFiles()) publish() } finally { modelFilesRefreshing.set(false) }
        }
    }

    /** 引擎现在不可用的原因（合成失败后给用户看）。模型文件读缓存（见 refreshModelFiles），冷却与否按单调钟现算 */
    /** 垫场原因给用户看：逐引擎的「模型缺失 + 文件清单 + 目录」又长又误导（瘦身包没装任何模型时显示成「MOSS-TTS-Nano 模型缺失」，像是要去装 MOSS）。
     *  一个本地模型都没装且云端没配时直说；否则只留「某引擎 模型缺失」这半句，文件清单去日志里找。模型就绪检查读盘，放 IO 线程 */
    private suspend fun bridgeReason(err: String?): String {
        if (err == null) return "未配置引擎或冷却中"
        if (!err.contains("模型缺失")) return err
        val anyLocal = withContext(Dispatchers.IO) {
            ZipVoiceTtsEngine.isModelReady(applicationContext) || FixedLocalEngines.all.any { FixedLocalEngines.isReady(applicationContext, it.id) }
        }
        if (!anyLocal && cloudCfg?.isConfigured != true) return "本地模型未安装、云端 TTS 也没配置（下载本地模型或填 Key 后自动恢复）"
        return err.substringBefore(" 模型缺失").substringBefore("：").substringBefore(":") + " 模型缺失"
    }

    private fun unavailableReason(id: String): String {
        if (id == CloudTtsEngine.ID) return cloudUnavailableReason()
        val (label, cooldownUntil, lastFault) = when (id) {
            ZipVoiceTtsEngine.ID -> Triple("ZipVoice", zipCooldownUntil, zipLastFault)
            SuxinLightTtsEngine.ID -> Triple("Suxin-Light", suxinCooldownUntil, suxinLastFault)
            MatchaTtsEngine.ID -> Triple("Matcha-Baker", matchaCooldownUntil, matchaLastFault)
            MossTtsEngine.ID -> Triple("MOSS-TTS-Nano", mossCooldownUntil, mossLastFault)
            else -> return "TTS 引擎未注册：" + id
        }
        val files = modelFiles?.get(id)
        return when {
            files != null && !files.ready -> label + " 模型缺失 " + files.missing.joinToString(",") + "（" + files.dir.absolutePath + "）"
            nowMs() < cooldownUntil -> label + " 冷却中（上次失败：" + lastFault + "）"
            else -> label + " 未就绪"
        }
    }

    /** 按设置与温控选一个就绪引擎（试听等单次合成用） */
    private suspend fun acquireEngine(): TtsEngine? {
        for (id in engineOrder()) {
            acquireEngine(id)?.let { return it }
        }
        return null
    }

    private suspend fun acquireEngine(engineId: String): TtsEngine? = when (engineId) {
        CloudTtsEngine.ID -> cloudEngine()
        ZipVoiceTtsEngine.ID -> zipEngine()
        SuxinLightTtsEngine.ID -> suxinEngine()
        MatchaTtsEngine.ID -> matchaEngine()
        MossTtsEngine.ID -> mossEngine()
        else -> null
    }

    /** 音色与引擎不属同一家族时，退到该引擎的第一个音色，避免 speakerId 越界；退回必须留日志，用户选的音色不能被悄悄换掉 */
    @Volatile private var lastFallbackKey: String = ""
    private fun voiceFor(v: VoiceProfile, eng: TtsEngine): VoiceProfile {
        if (sameFamily(v, eng)) {
            // speakerId 是引擎音色表里的下标，库里存的可能过期：云端克隆的下标按 id 排序分配（刚克隆 / 删过别的音色），
            // 本地克隆按名字排序（导入 / 改名 / 删除后整体重排）——所有引擎都按 id 对一次下标（2026-12-23 复审 H4）
            eng.listVoices().firstOrNull { it.id == v.id }?.let { if (it.speakerId != v.speakerId) return v.copy(speakerId = it.speakerId) }
            return v
        }
        // 家族不符（如云端音色 + 只用本地）：不静默换成引擎第一个音色——那会在用户没察觉时变成另一个人的声音（12-21 男声克隆「变女声」根因之一）。
        // 退回该引擎按设置/收藏/克隆顺序挑的音色；一个都没有才用引擎默认，并把实际用的声音写进日志
        val picked = pickVoiceForBlocking(eng, v.id)
        val key = v.id + ">" + eng.id + ">" + picked.id
        if (lastFallbackKey != key) {
            lastFallbackKey = key
            log("TTS", "音色与引擎不匹配，已换用", mapOf("voice" to v.displayName, "family" to com.yousheng.live.engine.tts.VoiceCatalog.familyOf(v.engineId), "engine" to eng.id, "actual" to picked.displayName))
        }
        return picked
    }

    /** voiceFor 不是挂起函数，这里用 runBlocking 读一次库（只在家族不符时走到，频率极低） */
    private fun pickVoiceForBlocking(eng: TtsEngine, excludeId: String): VoiceProfile = runBlocking {
        pickVoiceFor(eng)?.takeIf { it.id != excludeId } ?: eng.listVoices().firstOrNull()?.let { fv ->
            VoiceProfile(id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName, tags = "zh", builtin = true)
        } ?: VoiceProfile(id = "", engineId = eng.id, modelVersion = eng.modelVersion, speakerId = 0, displayName = "默认", tags = "zh", builtin = true)
    }

    /** 用户多音字规则的解析缓存：规则 JSON 不变就不重复反序列化 */
    @Volatile private var polyRulesKey: String? = null
    @Volatile private var polyRules: List<PolyphoneFixer.Rule> = emptyList()

    /** 送给 TTS 的文本：先 [SpokenText.clean] 去 Markdown/emoji/网址（所有引擎，云端会念星号），再多音字消歧；只改朗读文本，不动素材、不进提示词（ADR 0015）。
     *  数字/字母翻中文读法（[SpokenText.localize]）在本地引擎入口做，云端 CosyVoice 自己会读。
     *  多音字同音替换只给 ZipVoice（[engineId] 是引擎 id）：它的中文 G2P 完全靠词典、没有词级消歧（ADR 0015）；
     *  Suxin / Matcha 自带词级 G2P，MOSS 用官方文本归一，换字会绕过它们自己的词级读音（ADR 0027 遗留，ADR 0029 收口）。 */
    private fun spoken(text: String, s: Settings, engineId: String? = null): String {
        if (s.polyphoneRules != polyRulesKey) { polyRulesKey = s.polyphoneRules; polyRules = PolyphoneFixer.decode(s.polyphoneRules) }
        val clean = SpokenText.clean(text)
        if (engineId != null && engineId != ZipVoiceTtsEngine.ID) return clean
        val out = PolyphoneFixer.apply(clean, s.polyphoneFix, polyRules)
        if (out != text && com.yousheng.live.BuildConfig.DEBUG) Log.i("YS/TTS", "多音字消歧：" + text + " → " + out)
        return out
    }

    /** 本地克隆的 speakerId 是引擎音色表里的下标：音色页导入 / 改名 / 删除后，服务里已加载的实例还是旧表——合成前按磁盘现状重扫（表很小，IO 上做） */
    private suspend fun rescanZipVoices(vararg engines: TtsEngine?) = withContext(Dispatchers.IO) {
        engines.filterNotNull().filterIsInstance<ZipVoiceTtsEngine>().distinct().forEach { it.refreshVoices() }
    }

    private suspend fun synthesizeWith(eng: TtsEngine, mat: Material): AudioCache? {
        // 设置快照：文本渲染与签名都用同一拍设置（此前文本用开始时的、签名用结束时的，中途改设置会让写进去的签名对不上这段音频，复审 M6）
        val s0 = settings
        rescanZipVoices(eng)
        val fixed = voice?.let { voiceFor(it, eng) } ?: eng.listVoices().firstOrNull()?.let { fv ->
            VoiceProfile(id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName, tags = "zh", builtin = true)
        } ?: return null
        // 固定模式用会话音色；随机池用素材 id 做稳定种子；AI 搭配按素材 voiceHint 与标签匹配；随机/AI 搭配选出的音色也过家族校验
        val v = (if (s0.voiceMode == "fixed") fixed else resolveVoice(mat.id, listOfNotNull(mat.voiceHint) + mat.tagList, eng) ?: fixed).let { voiceFor(it, eng) }
        // 本地克隆的参考文本不可用：这是音色配置问题，不是引擎故障——不进冷却、不换引擎（换了也还是这个音色），直接给用户可操作的提示
        if (eng is ZipVoiceTtsEngine) withContext(Dispatchers.IO) { ZipVoiceTtsEngine.voiceProblem(applicationContext, v.id) }?.let { why ->   // 音色参考文本检查要读盘
            lastSynthError = "音色「" + v.displayName + "」" + why
            log("TTS", "音色不可用，拒绝合成", mapOf("voice" to v.id, "reason" to why))
            return null
        }
        val caps = eng.capabilities()
        val scale = s0.pauseScale / 100f
        val rendered = SpeechParts.render(mat, caps, scale)
        // 本地 ZipVoice 每次合成都要重新编码参考音频（约 0.5–1 s 固定开销）：同音色相邻段合并成一次合成，段间用句号衔接
        // 双人对话：素材分段带角色且设置了第二音色时，非「主播」角色用第二音色合成
        val duoRaw = if (rendered.any { it.role != null } && s0.duoVoiceId.isNotBlank()) withContext(Dispatchers.IO) { db.voiceProfileDao().byId(s0.duoVoiceId) } else null
        // 第二音色与当前引擎不同家族时按家族换引擎（云端主音色 + 本地克隆第二音色同台）；另一引擎不可用才退回主音色家族
        val duoEng = duoRaw?.let { d -> if (sameFamily(d, eng)) eng else runCatching { acquireEngine(d.engineId) }.getOrNull()?.takeIf { sameFamily(d, it) } }
        rescanZipVoices(duoEng)
        val duo = duoRaw?.let { voiceFor(it, duoEng ?: eng) }
        // 第二音色的引擎暂时不可用（冷却 / 模型缺失）：对白段先由主音色家族顶上。文件名仍带设置里的第二音色 id（降级版能照播，不用每到条目边界
        // 重合成一遍），签名按「没有第二音色」记——引擎恢复后期望的签名变了，前瞻把它重合成回真正的双音色（复审 M3）
        val duoSig = if (duoEng == null) null else duoRaw
        if (duoRaw != null && duoEng == null) log("TTS", "第二音色引擎不可用，本条对白先用主音色合成", mapOf("duo" to duoRaw.displayName, "engine" to eng.id))
        // 本地引擎段合并（同角色相邻段一次合成，省掉每段 0.5–1 s 的参考编码）
        val parts = if (eng is ZipVoiceTtsEngine || duoEng is ZipVoiceTtsEngine) SpeechParts.mergeForLocal(rendered) else rendered
        // 角色分配在合成前一次算好（并行时首段角色即主播）
        var mainRole: String? = null
        val roleVoices = parts.map { part ->
            when {
                duo == null || part.role == null -> v
                // 叙事稿切出来的引号对白固定用第二音色（旁白一直是主音色，不存在「第一个角色=主播」的推断）
                part.role == SoundScriptRenderer.DIALOGUE_ROLE -> duo
                part.role == "搭档" -> duo
                else -> { if (mainRole == null) mainRole = part.role; if (part.role == mainRole) v else duo }
            }
        }
        // 送引擎文本只算一次，合成用的就是它；多音字同音替换按每段实际用的音色家族引擎决定（只给 ZipVoice，ADR 0029）
        val texts = parts.mapIndexed { i, p -> spoken(p.text, s0, roleVoices[i].engineId) }
        // 建目录、清 10 分钟前的半截临时文件都在 IO 线程（主线程碰盘会触发 StrictMode）
        val (target, tmpDir) = withContext(Dispatchers.IO) {
            File(audioDir, mat.id + "_" + v.id + (duoRaw?.let { "_" + it.id } ?: "") + ".wav") to
                File(cacheDir, "tts").apply { mkdirs(); listFiles()?.filter { (System.currentTimeMillis() - it.lastModified()).coerceAtLeast(0L) > 10 * 60_000L }?.forEach { it.delete() } }
        }
        val rate = eng.capabilities().sampleRate.takeIf { it > 0 } ?: 24000
        val chunks = ArrayList<ShortArray>()
        val t0 = nowMs()
        if (duo != null && parts.any { it.role != null }) Log.i("YS/TTS", "双人对话 segments=" + parts.size + " 主音色=" + v.displayName + " 第二音色=" + duo.displayName + " 对白段=" + parts.count { it.role == SoundScriptRenderer.DIALOGUE_ROLE })
        val rawRate = intArrayOf(0)
        /** 合成一段并重采样到引擎输出率；失败返回 null。第二音色那段用它自己家族的引擎。 */
        suspend fun synthPart(i: Int): ShortArray? {
            val part = parts[i]; val roleVoice = roleVoices[i]
            val pe = if (roleVoice === duo && duoEng != null) duoEng else eng
            val tmp = File(tmpDir, mat.id + "_" + i + ".wav")
            val pp = partParams(roleVoice, pe.capabilities())
            val chars = ZipVoicePrep.readableCount(texts[i])
            var attempt = 0
            while (true) {
            val r = try {
                pe.synthesize(texts[i], TtsParams(roleVoice.speakerId, ((if (duo != null && roleVoice.id == duo.id) roleVoice.speed else 1f) * part.speedScale).coerceIn(0.6f, 1.5f), emotion = pp.first, instruction = pp.second, pauseScale = scale, attempt = attempt), tmp)
            } catch (e: com.yousheng.live.engine.tts.TtsException) {
                if (e.message != "已取消") {
                    Log.e(TAG, "合成失败 " + mat.title + ": " + e.message)
                    // 引擎没把它记成故障（没进冷却）的失败记下原因，外层据此决定是换引擎再试、还是这条内容读不出来（复审 H8）
                    if (isContentError(e.message)) lastContentError = e.message else lastUnknownError = e.message
                }
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e   // 协程取消（MOSS 帧循环按 isActive 抛出）不是引擎故障，不能记冷却
            } catch (e: Exception) {
                Log.e(TAG, "合成失败 " + mat.title + ": " + e); null
            }
            if (r == null || !withContext(Dispatchers.IO) { tmp.exists() && tmp.length() >= 1000 }) {
                // 第二音色那段用的是别的引擎：它失败要记冷却并把原因带回，否则外层把 null 当「被抢占」无限重来（第六轮审计）
                if (r == null && pe !== eng && penalize(pe, t0)) Log.i("YS/TTS", "第二音色引擎失败：" + lastSynthError)
                return null
            }
            if (r.sampleRate > 0 && rawRate[0] == 0) rawRate[0] = r.sampleRate
            // 引擎写出的 WAV 解析失败（云端回了 24-bit 等不支持的格式）也算这一段失败，不能让异常穿出去（复审 M9）
            val data = try { withContext(Dispatchers.IO) { WavIo.read(tmp) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.e(TAG, "合成结果不是可读的 WAV " + mat.title + ": " + e.message); null }
            withContext(Dispatchers.IO) { tmp.delete() }
            if (data == null) { if (pe !== eng && penalize(pe, t0)) Log.i("YS/TTS", "第二音色引擎失败：" + lastSynthError); return null }
            // 带限重采样：云端可能回 44.1k，线性插值会把高频折成杂音
            val pcm = if (data.sampleRate == rate) data.samples else PcmDecoder.resample(data.samples, data.sampleRate, rate)
            // 时长兜底（A1，2026-12-24；ADR 0029 统一上下限）：模型续说 / 复读（MOSS 超短句「下一首。」实测 7.1 s / 4 字）或明显过短（吞字 / 空转）重抽一次，仍异常按「输出异常」失败换下一个引擎
            val durationMs = pcm.size * 1000L / rate
            var problem = TtsSanity.problem(durationMs, chars)
            // 其它本地引擎没有 MOSS 的块级回识别：只在时长「疑似偏短」时抽查一次内容覆盖率（历史正常样本最短 0.13 秒/字，不会触发）
            if (problem == null && pe !is MossTtsEngine && pe !is CloudTtsEngine && TtsSanity.suspiciouslyShort(durationMs, chars)) {
                val bad = try { localCoverage.verify(texts[i], FloatArray(pcm.size) { pcm[it] / 32768f }, rate) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "回识别抽查异常，放行: " + e.message); null }
                if (bad != null) problem = "回识别校验未过（" + bad + "）"
            }
            if (problem != null) {
                if (attempt == 0 && onDemand.get() + bgDemand.get() > 0 && (session != null || previewing.get() || preSynthing.get())) {
                    attempt = 1
                    log("TTS", "输出时长异常，重抽一次", mapOf("engine" to pe.id, "title" to mat.title, "chars" to chars, "durationMs" to durationMs, "problem" to problem, "capMs" to TtsSanity.maxDurationMs(chars), "floorMs" to TtsSanity.minDurationMs(chars)))
                    continue
                }
                lastUnknownError = problem
                Log.e(TAG, "合成失败 " + mat.title + ": " + problem + "（时长 " + durationMs + " ms，" + chars + " 字，引擎 " + pe.id + "，上限 " + TtsSanity.maxDurationMs(chars) + " ms，下限 " + TtsSanity.minDurationMs(chars) + " ms），重抽后仍异常")
                if (pe !== eng && penalize(pe, t0)) Log.i("YS/TTS", "第二音色引擎失败：" + lastSynthError)
                return null
            }
            // 云端段与本地段同一响度口径：本地引擎各自已归到有效帧 -18 dBFS，云端直出的响度随音色 / 模型走，来回兜底时一条响一条轻
            return if (pe is CloudTtsEngine) withContext(Dispatchers.Default) { com.yousheng.live.engine.tts.AudioPost.matchLoudness(pcm, rate) } else pcm
            }
        }
        /** 按序拼入：段音频 + 段间停顿 */
        suspend fun assemble(i: Int, pcm: ShortArray) {
            val part = parts[i]
            chunks += pcm
            // 换角色（主播 ↔ 搭档 / 旁白 ↔ 引号对白）至少留 TURN_GAP_MS：段落自带的 pauseMs 多为 0，只剩 TTS 句尾那点静音，听着像一个人自问自答（用户 2026-12-20）
            val gap = SoundScriptRenderer.turnGapMs(part, parts.getOrNull(i + 1), duoOn = duo != null, scale = scale)
            if (gap > 0 && i < parts.lastIndex) chunks += ShortArray((gap * rate / 1000).toInt())
        }
        val aborted = AtomicBoolean(false)
        // 试听也会置 onDemand，但没有播放会话（待命时也能试听）：session 判定要放开 previewing（真机 12-20：停止播讲后随机试听报「合成失败」）
        fun live(): Boolean = onDemand.get() + bgDemand.get() > 0 && (session != null || previewing.get() || preSynthing.get())
        if (parts.size > 1 && eng is CloudTtsEngine && (duoEng == null || duoEng is CloudTtsEngine)) {
            // 云端每段一次 HTTPS 往返：多段并行请求（限并发）再按序拼接，整条音频就绪后再起播
            val gate = Semaphore(CLOUD_SYNTH_CONCURRENCY)
            val pcms: List<ShortArray?> = coroutineScope {
                parts.indices.map { i ->
                    async {
                        if (aborted.get() || !live()) { aborted.set(true); return@async null }
                        gate.withPermit { synthPart(i) } ?: run { aborted.set(true); null }
                    }
                }.awaitAll()
            }
            if (aborted.get()) { lastSynthAt = nowMs(); Log.i(TAG, "合成被抢占或失败: " + mat.title); return null }
            parts.indices.forEach { i -> assemble(i, pcms[i]!!) }
        } else {
            // 本地引擎单模型串行：逐段合成、按序拼入（ZipVoice 内部对同一 Generate 已复用参考特征，这里段数已被合并到最少）
            for (i in parts.indices) {
                if (aborted.get() || !live()) { aborted.set(true); break }
                val pcm = synthPart(i)
                if (pcm == null) aborted.set(true) else assemble(i, pcm)
            }
        }
        if (aborted.get()) {
            lastSynthAt = nowMs()
            Log.i(TAG, "合成被抢占或失败: " + mat.title)
            return null
        }
        lastSynthAt = nowMs()
        val samples = concat(chunks)
        val durationMs = samples.size * 1000L / rate
        val now = System.currentTimeMillis()
        // 存储满 / IO 错误不能让播讲协程崩掉：删掉半截文件、报错走底乐垫场（第十一轮审计）
        val cache = AudioCache(mat.id + ":" + v.id, mat.id, v.id, eng.id, eng.modelVersion, target.absolutePath, durationMs, rate, withContext(Dispatchers.IO) { target.length() }, now, now, sig = cacheSigOf(mat, v, duoSig, s0))
        // 写文件与写行拿同一把写锁（cacheWriteMutex）：整库作废 / 按签名巡检要删文件时会等它写完，不会落成「行在、文件没了」（复审 L1）
        val writeError: Throwable? = cacheWriteMutex.withLock<Throwable?> {
            val wf = runCatching { withContext(Dispatchers.IO) { WavIo.write(target, samples, rate) } }.exceptionOrNull()
            if (wf != null) return@withLock wf
            try {
                withContext(Dispatchers.IO) {
                    // 同一素材换过第二音色后文件名不同：旧行指向的旧文件顺手删掉，不留孤儿音频
                    db.audioCacheDao().find(mat.id, v.id)?.takeIf { it.path != target.absolutePath }?.let { old -> File(old.path).delete(); log("CACHE", "换第二音色，旧缓存作废", mapOf("material" to mat.title, "old" to File(old.path).name)) }
                    db.audioCacheDao().upsert(cache)
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.e(TAG, "写音频缓存记录失败（音频文件已在，下次会重合成）", e) }
            null
        }
        if (writeError != null) {
            val e = writeError
            if (e is kotlinx.coroutines.CancellationException) throw e
            target.delete()
            lastSynthError = "音频写不进存储（检查手机剩余空间）：" + (e.message ?: e.javaClass.simpleName)
            Log.e(TAG, "写音频缓存失败 " + target.absolutePath, e)
            log("TTS", "写音频缓存失败", mapOf("material" to mat.title, "error" to (e.message ?: "")))
            return null
        }
        trimAudioCache()
        // 成功一次就把该引擎的连续失败计数清零（ADR 0029）
        engineFaults.recordSuccess(eng.id)
        if (duoEng != null) engineFaults.recordSuccess(duoEng.id)
        log("TTS", "合成完成", mapOf("engine" to eng.id, "duo" to duoEng?.id, "material" to mat.title, "durationMs" to durationMs, "wallMs" to nowMs() - t0, "srcRate" to rawRate[0], "rtf" to "%.2f".format((nowMs() - t0).toFloat() / durationMs.coerceAtLeast(1))))
        return cache
    }

    /** 音色预设里的表演参数（params JSON：emotion / instruction），只透传给支持该能力的引擎。 */
    private fun partParams(v: VoiceProfile, caps: TtsCapabilities? = engine?.capabilities()): Pair<String?, String?> {
        if (caps == null) return null to null
        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(v.params).let { it as? kotlinx.serialization.json.JsonObject } }.getOrNull() ?: return null to null
        fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return s("emotion").takeIf { caps.supportsEmotion } to s("instruction").takeIf { caps.supportsInstruction }
    }

    private var previewPlayer: ExoPlayer? = null
    private var cloudPreviewEp: ExoPlayer? = null
    private var cloudPreviewMy: Long = -1L
    private var cloudPreviewResume: Boolean = false
    private var cloudPreviewJob: kotlinx.coroutines.Job? = null
    @Volatile private var cloudPreviewEng: CloudTtsEngine? = null   // 试听用独立 ExoPlayer：MediaPlayer 在部分系统上 prepare 直接报 UNKNOWN

    private fun concat(chunks: List<ShortArray>): ShortArray {
        val out = ShortArray(chunks.sumOf { it.size })
        var p = 0
        for (c in chunks) { c.copyInto(out, p); p += c.size }
        return out
    }

    /** 云端 TTS（ADR 0008；ADR 0010 起为兜底/可选引擎）：未配置 Key 或冷却期内返回 null；已就绪直接复用；克隆音色列表来自服务商 voice/list。 */
    private suspend fun cloudEngine(): TtsEngine? = engineMutex.withLock { cloudEngineLocked() }

    private suspend fun cloudEngineLocked(): TtsEngine? {
        if (nowMs() < cloudCooldownUntil) return null
        val cfg = cloudCfg?.takeIf { it.isConfigured } ?: return null
        if (cloudVoicesStale) {
            cloudVoicesStale = false
            cloudInst?.release(); cloudInst = null
            if (engine is CloudTtsEngine) engine = null
            log("TTS", "云端音色表已变，重新拉取克隆音色")
        }
        cloudInst?.takeIf { it.isPrepared }?.let { engine = it; return it }
        val t0 = System.currentTimeMillis()
        // 阻塞网络调用，服务协程在主线程。拉不到（null）就沿用库里上次同步的克隆音色：syncCloudVoices 会按 fresh 删行，传空表等于一次网络抖动删光全部克隆
        val fetched = withContext(Dispatchers.IO) { runCatching { CloudTtsEngine.fetchCustomVoices(cfg) } }
            .onFailure { Log.w(TAG, "拉取云端克隆音色失败: " + it.message) }
            .getOrNull()
        // 用户复制的预设副本不在服务器 voice/list 里，拉没拉到克隆列表都要把它们并进引擎音色表，否则只能靠旧 speakerId 下标碰巧命中
        val presetCopies = cachedPresetCopies(cfg)
        val custom = if (fetched != null) (fetched + presetCopies).distinctBy { it.id } else cachedCustomVoices(cfg).also { if (it.isNotEmpty()) log("TTS", "云端音色表没拉到，沿用库里的克隆与副本音色", mapOf("count" to it.size)) }
        val eng = CloudTtsEngine(cfg, custom)
        try { eng.prepare() } catch (e: Exception) {
            if (!engineFailLogged) { Log.e(TAG, "云端 TTS 初始化失败", e); engineFailLogged = true }
            return null
        }
        engineFailLogged = false
        cloudInst = eng; engine = eng
        syncCloudVoices(eng)
        // 只在本场音色本就属于云端（或还没定）时才重新选：试听/补货拉起云端不能把本场音色从本地换成云端
        if (voice == null || sameFamily(voice!!, eng)) { voice = pickVoiceFor(eng) ?: voice; refreshReadyAudio() }
        log("TTS", "引擎就绪", mapOf("engine" to eng.id, "model" to cfg.model, "voice" to voice?.displayName, "customVoices" to custom.size, "loadMs" to (System.currentTimeMillis() - t0)))
        publish()
        return eng
    }

    /** 云端音色（预设 + 克隆）同步进 voice_profiles；用户改的收藏/速度保留。 */
    private suspend fun syncCloudVoices(eng: CloudTtsEngine) = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        val existing = dao.all().filter { it.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX) }.associateBy { it.id }
        val fresh = eng.listVoices().map { fv ->
            val old = existing[fv.id]
            VoiceProfile(
                id = fv.id, engineId = eng.id, modelVersion = fv.model ?: eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName,
                tags = old?.tags?.takeIf { it.isNotBlank() } ?: listOfNotNull(fv.lang, "云端", fv.gender).joinToString(","),
                speed = old?.speed ?: cfgSpeed(eng), builtin = old?.builtin ?: true, params = fv.ref ?: "", capabilities = "",
                favorite = old?.favorite ?: false,
            )
        }
        fresh.forEach { dao.upsert(it) }
        // 只清原生云端音色；builtin=false 的用户副本不在服务器列表里，绝不能删（此前复制云端音色后一同步就被连带清音频删掉）
        val gone = com.yousheng.live.engine.tts.VoiceCatalog.staleCloudIds(existing.values, fresh.map { it.id }.toSet())
        gone.forEach { k -> dao.deleteById(k) }
        // 被服务商删掉 / 换模型后不存在的云端音色：连带清掉它们合成的音频行，否则这些行会被算成「已有音频」不预合成，播到才发现音色没了（复审 M13）
        if (gone.isNotEmpty()) com.yousheng.live.engine.tts.ZipVoiceProfiles.purgeAudio(db, gone)
    }

    private fun cfgSpeed(eng: CloudTtsEngine): Float = cloudCfg?.speed ?: 1f

    /** 库里上次同步成功的云端克隆音色（params 存服务商 uri，预设音色没有 uri） */
    private suspend fun cachedCustomVoices(cfg: CloudTtsConfig): List<TtsVoice> {
        val presets = CloudTtsEngine.presetVoices(cfg.model).map { it.id }.toSet()
        return db.voiceProfileDao().all().filter { it.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX) && it.id !in presets && it.params.isNotBlank() }
            .map { TtsVoice(id = it.id, speakerId = 0, displayName = it.displayName, lang = "zh", ref = it.params, model = it.modelVersion.takeIf { mv -> mv != "cloud" }) }
    }

    /** 用户复制的云端预设副本（params 是「模型:发音人」，非 speech: uri）：服务器 voice/list 不含它们，需本地并进来 */
    private suspend fun cachedPresetCopies(cfg: CloudTtsConfig): List<TtsVoice> {
        val presets = CloudTtsEngine.presetVoices(cfg.model).map { it.id }.toSet()
        return db.voiceProfileDao().all().filter { it.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX) && it.id !in presets && it.params.isNotBlank() && !it.params.startsWith("speech:") }
            .map { TtsVoice(id = it.id, speakerId = 0, displayName = it.displayName, lang = "zh", ref = it.params, model = it.modelVersion.takeIf { mv -> mv != "cloud" && mv.isNotBlank() }) }
    }

    /**
     * 云端预设音色在服务启动时就同步进库（没配 Key 也同步，音色管理页要能列出并标「未配置」）：
     * 显示名用中文雅名，每次都刷新；用户改的收藏/语速/标签保留。
     */
    private suspend fun syncCloudPresetVoices() = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        val existing = dao.all().filter { it.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX) }.associateBy { it.id }
        CloudTtsEngine.presetVoices(CloudTtsConfig.MODEL_COSYVOICE2).forEach { fv ->
            val old = existing[fv.id]
            dao.upsert(VoiceProfile(id = fv.id, engineId = CloudTtsEngine.ID, modelVersion = old?.modelVersion ?: CloudTtsConfig.MODEL_COSYVOICE2, speakerId = fv.speakerId, displayName = fv.displayName,
                tags = old?.tags?.takeIf { it.isNotBlank() } ?: listOfNotNull(fv.lang, "云端", fv.gender).joinToString(","), speed = old?.speed ?: (cloudCfg?.speed ?: 1f), builtin = true, params = fv.ref ?: "", capabilities = "",
                favorite = old?.favorite ?: false))
        }
        // 云端克隆音色旧行的显示名去掉「（克隆）」后缀（归属信息改由 VoiceCatalog.note 提供）
        existing.values.filter { it.params.startsWith("speech:") && it.displayName.endsWith("（克隆）") }.forEach { dao.upsert(it.copy(displayName = it.displayName.removeSuffix("（克隆）"))) }
    }

    /** 本地 ZipVoice（ADR 0010，主引擎）：模型缺失或冷却期内返回 null；已就绪直接复用。 */
    private suspend fun suxinEngine(): TtsEngine? = engineMutex.withLock { suxinEngineLocked() }

    private suspend fun suxinEngineLocked(): TtsEngine? {
        if (nowMs() < suxinCooldownUntil) return null
        suxinInst?.takeIf { it.isPrepared }?.let { engine = it; return it }
        val (dir, missing) = withContext(Dispatchers.IO) { SuxinLightTtsEngine.modelStatus(applicationContext) }   // 读盘放 IO：这把锁常在主线程拿
        if (missing.isNotEmpty()) {
            log("TTS", "Suxin-Light 模型缺失", mapOf("dir" to dir.absolutePath, "missing" to missing))
            return null
        }
        val eng = SuxinLightTtsEngine(applicationContext, settings.zipThreads.coerceIn(1, 8))
        return try {
            eng.prepare()
            suxinInst = eng
            engineFaults.recordSuccess(SuxinLightTtsEngine.ID)
            engine = eng
            withContext(Dispatchers.IO) { FixedLocalEngines.syncAll(applicationContext, db.voiceProfileDao()) }   // 内部按模型文件决定建不建音色行：读盘放 IO
            if (voice == null || sameFamily(voice!!, eng)) { voice = pickVoiceFor(eng) ?: voice; refreshReadyAudio() }
            publish()
            eng
        } catch (e: Exception) {
            suxinInst = null
            if (engine === eng) engine = null
            suxinCooldownUntil = nowMs() + engineFaults.recordFailure(SuxinLightTtsEngine.ID, e.message)   // ADR 0029：连续失败冷却升级
            suxinLastFault = e.message.orEmpty()
            Log.e(TAG, "Suxin-Light 初始化失败", e)
            eng.release()
            null
        }
    }

    /** Matcha-Baker 固定中文女声（本地备用）：与 Suxin-Light 同一套约束——模型缺失/冷却返回 null，已就绪直接复用。 */
    private suspend fun matchaEngine(): TtsEngine? = engineMutex.withLock { matchaEngineLocked() }

    private suspend fun matchaEngineLocked(): TtsEngine? {
        if (nowMs() < matchaCooldownUntil) return null
        matchaInst?.takeIf { it.isPrepared }?.let { engine = it; return it }
        val st = withContext(Dispatchers.IO) { MatchaTtsEngine.modelStatus(applicationContext) }
        if (!st.ready) {
            log("TTS", "Matcha-Baker 模型缺失", mapOf("dir" to st.dir.absolutePath, "missing" to st.missing))
            return null
        }
        val eng = MatchaTtsEngine(applicationContext, settings.zipThreads.coerceIn(1, 8))
        return try {
            eng.prepare()
            matchaInst = eng
            engineFaults.recordSuccess(MatchaTtsEngine.ID)
            engine = eng
            withContext(Dispatchers.IO) { FixedLocalEngines.syncAll(applicationContext, db.voiceProfileDao()) }   // 内部按模型文件决定建不建音色行：读盘放 IO
            if (voice == null || sameFamily(voice!!, eng)) { voice = pickVoiceFor(eng) ?: voice; refreshReadyAudio() }
            publish()
            eng
        } catch (e: Exception) {
            matchaInst = null
            if (engine === eng) engine = null
            matchaCooldownUntil = nowMs() + engineFaults.recordFailure(MatchaTtsEngine.ID, e.message)   // ADR 0029：连续失败冷却升级
            matchaLastFault = e.message.orEmpty()
            Log.e(TAG, "Matcha-Baker 初始化失败", e)
            eng.release()
            null
        }
    }

    /** MOSS-TTS-Nano（18 个内置音色，本地备用）：与 Matcha 同一套约束——模型缺失/冷却返回 null，已就绪直接复用；线程数复用 zipThreads。 */
    private suspend fun mossEngine(): TtsEngine? = engineMutex.withLock { mossEngineLocked() }

    /** 系统当前可用内存（ActivityManager.MemoryInfo.availMem，含可回收缓存）；系统自报低内存时按 0 算 */
    private fun memoryAvailBytes(): Long {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return Long.MAX_VALUE
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return if (mi.lowMemory) 0L else mi.availMem
    }

    private suspend fun mossEngineLocked(): TtsEngine? {
        if (nowMs() < mossCooldownUntil) return null
        mossInst?.takeIf { it.isPrepared }?.let { engine = it; return it }
        val st = withContext(Dispatchers.IO) { MossTtsEngine.modelStatus(applicationContext) }
        if (!st.ready) {
            log("TTS", "MOSS-TTS-Nano 模型缺失", mapOf("dir" to st.dir.absolutePath, "missing" to st.missing))
            return null
        }
        // 加载前先看可用内存（ADR 0029）：MOSS 冷启动峰值 RSS 1.8–1.9 GB，余量不够硬加载会被 lmkd 杀掉或把直播 App 挤掉
        val avail = withContext(Dispatchers.IO) { memoryAvailBytes() }
        if (!TtsFaultPolicy.enoughForMoss(avail)) {
            mossCooldownUntil = nowMs() + TtsFaultPolicy.MOSS_LOW_MEM_COOLDOWN_MS
            mossLastFault = "可用内存不足（剩 " + avail / 1024 / 1024 + " MB，MOSS 需要约 2.2 GB）"
            log("TTS", "MOSS 可用内存不足，暂不加载", mapOf("availMb" to avail / 1024 / 1024, "needMb" to TtsFaultPolicy.MOSS_MIN_AVAIL_BYTES / 1024 / 1024))
            return null
        }
        val eng = MossTtsEngine(applicationContext, settings.zipThreads.coerceIn(1, 8), TtsCoverageVerifier { AppGraph.asr })   // 回识别校验复用按住说话的 ASR（默认 Paraformer）
        return try {
            eng.prepare()
            mossInst = eng
            engineFaults.recordSuccess(MossTtsEngine.ID)
            engine = eng
            withContext(Dispatchers.IO) { FixedLocalEngines.syncAll(applicationContext, db.voiceProfileDao()) }   // 内部按模型文件决定建不建音色行：读盘放 IO
            if (voice == null || sameFamily(voice!!, eng)) { voice = pickVoiceFor(eng) ?: voice; refreshReadyAudio() }
            publish()
            eng
        } catch (e: Exception) {
            mossInst = null
            if (engine === eng) engine = null
            mossCooldownUntil = nowMs() + engineFaults.recordFailure(MossTtsEngine.ID, e.message)   // ADR 0029：连续失败冷却升级
            mossLastFault = e.message.orEmpty()
            Log.e(TAG, "MOSS-TTS-Nano 初始化失败", e)
            eng.release()
            null
        }
    }

    private suspend fun zipEngine(): TtsEngine? = engineMutex.withLock { zipEngineLocked() }

    private suspend fun zipEngineLocked(): TtsEngine? {
        if (nowMs() < zipCooldownUntil) return null
        zipInst?.takeIf { it.isPrepared }?.let { engine = it; return it }
        val (dir, missing) = withContext(Dispatchers.IO) { ZipVoiceTtsEngine.modelStatus(applicationContext) }
        if (missing.isNotEmpty()) {
            if (!zipFailLogged) { log("TTS", "ZipVoice 模型缺失", mapOf("dir" to dir.absolutePath, "missing" to missing)); zipFailLogged = true }
            return null
        }
        val t0 = System.currentTimeMillis()
        val eng = ZipVoiceTtsEngine(applicationContext, settings.zipThreads.coerceIn(1, 8), settings.zipSteps)
        try { eng.prepare() } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!zipFailLogged) { Log.e(TAG, "ZipVoice 初始化失败", e); zipFailLogged = true }
            // 进冷却（与合成失败同一档）：此前加载失败不冷却，模型损坏时每条素材都再加载一遍、几个引擎轮着白试（复审 M10）
            zipCooldownUntil = nowMs() + engineFaults.recordFailure(ZipVoiceTtsEngine.ID, e.message)   // ADR 0029：连续失败冷却升级
            zipLastFault = "初始化失败：" + (e.message ?: e.javaClass.simpleName)
            runCatching { eng.release() }
            return null
        }
        zipFailLogged = false
        engineFaults.recordSuccess(ZipVoiceTtsEngine.ID)
        zipInst = eng; engine = eng
        syncZipVoices(eng)
        if (voice == null || sameFamily(voice!!, eng)) { voice = pickVoiceFor(eng) ?: voice; refreshReadyAudio() }
        log("TTS", "引擎就绪", mapOf("engine" to eng.id, "model" to eng.modelVersion, "voice" to voice?.displayName, "voices" to eng.listVoices().size, "loadMs" to (System.currentTimeMillis() - t0)))
        publish()
        return eng
    }

    /** 本地参考音色同步进 voice_profiles（与音色管理页共用同一口径） */
    private suspend fun syncZipVoices(eng: ZipVoiceTtsEngine) = withContext(Dispatchers.IO) {
        val r = com.yousheng.live.engine.tts.ZipVoiceProfiles.sync(applicationContext, db.voiceProfileDao(), eng.listVoices())
        if (r.removed.isNotEmpty()) com.yousheng.live.engine.tts.ZipVoiceProfiles.purgeAudio(db, r.removed.map { it.id })
        if (!r.changed) return@withContext
        // 被删 / 被停用的克隆若正是主音色或对话音色：清掉设置，不让后续播讲悄悄退回别的音色（2026-12-21 男声克隆变女声事故）
        val hit = (r.removed + r.disabled).distinctBy { it.id }
        val touched = listOfNotNull(settings.voiceId.takeIf { id -> hit.any { it.id == id } }, settings.duoVoiceId.takeIf { id -> hit.any { it.id == id } })
        if (touched.isNotEmpty()) {
            if (settings.voiceId in touched) AppGraph.settings.setVoice("")
            if (settings.duoVoiceId in touched) AppGraph.settings.setDuoVoiceId("")
            val removedIds = r.removed.map { it.id }.toSet()
            val brokenIds = r.disabled.map { it.id }.toSet()
            val retiredOnly = touched.all { tid -> hit.first { it.id == tid }.let { it.builtin && it.id in removedIds && it.id !in brokenIds } }
            if (retiredOnly) {
                // 下架示例（如语晴）：静默切到默认音色（远山），不弹「参考音频丢失」报错
                AppGraph.ensureDefaultVoice()
                log("VOICE", "示例音色已下架，已切换默认音色", mapOf("voices" to touched.joinToString(",")))
            } else {
                val why = hit.filter { it.id in touched }.joinToString("、") {
                    "「" + it.displayName + "」" + (if (it.id in brokenIds) "的参考文本为空或含英文" else "的参考音频已丢失")
                }
                log("VOICE", "主音色不可用，已清空", mapOf("voices" to touched.joinToString(","), "reason" to why))
                PlaybackLink.emitResult(CommandResult("voice:" + System.currentTimeMillis(), CommandStatus.FAILED, why + "，已从主音色移除；请到音色管理重新克隆或修正参考文本"), sticky = true)
            }
        }
        if (voice != null && hit.any { it.id == voice!!.id }) { voice = pickVoiceFor(eng); refreshReadyAudio() }
    }

    private fun sameFamily(v: VoiceProfile, eng: TtsEngine): Boolean = sameFamilyId(v.engineId, eng.id)

    /** 音色与引擎是否同一家族：Suxin-Light 只认它自己（ZipVoice 的参考音频它用不了），其余按 VoiceCatalog 家族（zv 前缀与本地引擎、云端两大类） */
    private fun sameFamilyId(voiceEngineId: String, engineId: String): Boolean =
        if (FixedLocalEngines.isFixed(voiceEngineId) || FixedLocalEngines.isFixed(engineId)) {
            voiceEngineId == engineId
        } else {
            com.yousheng.live.engine.tts.VoiceCatalog.familyOf(voiceEngineId) == com.yousheng.live.engine.tts.VoiceCatalog.familyOf(engineId)
        }

    /** 引擎切换后为会话选音色：设置里选的 → 收藏的 → 该引擎自家第一个 → 引擎列表第一个 */
    private suspend fun pickVoiceFor(eng: TtsEngine): VoiceProfile? = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        val ids = eng.listVoices().map { it.id }.toSet()
        val all = dao.allActive().filter { it.id in ids }
        // 本地 ZipVoice：参考文本含英文的音色不可用（引擎会拒绝），一律跳过
        val usable = all.filter { v -> eng !is ZipVoiceTtsEngine || ZipVoiceTtsEngine.voiceUsable(applicationContext, v.id) }
        settings.voiceId.takeIf { it.isNotBlank() }?.let { sid -> usable.firstOrNull { it.id == sid } }?.let { return@withContext it }
        // 固定引擎没选它自家音色时用引擎默认（MOSS 默认灵语，2026-12-23 用户指定），别落到列表第一个
        FixedLocalEngines.spec(eng.id)?.let { s -> usable.firstOrNull { it.id == s.defaultVoiceId } }?.let { return@withContext it }
        usable.firstOrNull { it.favorite }?.let { return@withContext it }
        usable.firstOrNull { it.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) && !it.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) && it.engineId == eng.id }?.let { return@withContext it }
        usable.firstOrNull { it.id == ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX + "leijun-1" }?.let { return@withContext it }
        eng.listVoices().firstOrNull()?.let { fv -> all.firstOrNull { it.id == fv.id } } ?: all.firstOrNull()
    }

    @Volatile private var zipParamsDirty = false
    /** 本地引擎参数（线程 / 步数）改了：等没有合成在飞（按需 / 后台 / 试听 / 预合成）再释放旧实例，下次使用按新参数加载；
     *  在途合成正拿着原生模型，直接 release 会 use-after-free（第五轮审计 L1）。 */
    /** 线程数/步数改了：空闲时把本地引擎实例放掉，下次使用按新参数重建。Suxin-Light 的线程数也是构造时固定的（第六轮审计：此前只管 ZipVoice） */
    private suspend fun reloadZipIfIdle() {
        if (!zipParamsDirty || (zipInst == null && suxinInst == null && matchaInst == null && mossInst == null)) return
        if (onDemand.get() + bgDemand.get() > 0 || previewing.get() || preSynthing.get()) return
        if (!engineMutex.tryLock()) return
        try {
            if (!zipParamsDirty || (zipInst == null && suxinInst == null && matchaInst == null && mossInst == null) || onDemand.get() + bgDemand.get() > 0) return
            zipParamsDirty = false
            val oldZip = zipInst
            val oldSuxin = suxinInst
            val oldMatcha = matchaInst
            val oldMoss = mossInst
            zipInst = null
            suxinInst = null
            matchaInst = null
            mossInst = null
            if (engine === oldZip || engine === oldSuxin || engine === oldMatcha || engine === oldMoss) engine = null
            oldZip?.release()
            oldSuxin?.release()
            oldMatcha?.release()
            oldMoss?.release()
            log("TTS", "本地引擎参数改为 " + settings.zipThreads + " 线程 / " + settings.zipSteps + " 步，下次使用时按新参数重新加载", emptyMap())
        } finally { engineMutex.unlock() }
    }

    private fun releaseEngineIfIdle() {
        scope.launch { reloadZipIfIdle() }   // 补货循环常来这儿：参数改了但一直有合成在飞，空闲时在这里换
        val idle = onDemand.get() + bgDemand.get() == 0 && lastSynthAt > 0 && nowMs() - lastSynthAt > ENGINE_IDLE_RELEASE_MS
        if (!idle) return
        val eng = engine ?: return
        if (eng.isPrepared) {
            // 先摘引用再在 IO 线程释放：Suxin 的 release 会持锁等正在跑的合成，主线程上等不得（第六轮审计）
            val z = zipInst; val sx = suxinInst; val mt = matchaInst; val ms = mossInst; val c = cloudInst
            zipInst = null; suxinInst = null; matchaInst = null; mossInst = null; cloudInst = null
            engine = null
            scope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { z?.release() }; runCatching { sx?.release() }; runCatching { mt?.release() }; runCatching { ms?.release() }; runCatching { c?.release() } }
            log("TTS", "引擎空闲释放", mapOf("idleMs" to (nowMs() - lastSynthAt)))
            publish()
        }
    }

    /** 后台补货：库存目标音频 30 分钟（每栏目均分）/ 文字 60 分钟，温控 ≥ Settings.thermalGuard 阈值（默认 ≥4 CRITICAL）暂停本地补货，按需合成可随时抢占。 */
    private fun refreshing() = refreshJob?.isActive == true

    /**
     * 发起生成作业（F-13 三种焕新 + 补货）：进行中状态文案「正在准备新内容…」；成功后若产物可直接播（自动审核通过）
     * 先合成首批音频，就绪再换池；失败只记状态与作业，不影响当前播放。
     */
    private fun refreshContent(mode: GenerationMode, categoryId: String?, theme: String?, count: Int, config: com.yousheng.live.engine.ai.LlmConfig, sketches: Boolean = false): Boolean {
        if (refreshing()) return true
        refreshJob?.cancel()
        val manual = mode != GenerationMode.REPLENISH   // 自动补货不弹全局 snackbar 打扰直播，只写焕新卡状态行
        val modeLabel = if (mode == GenerationMode.REPLENISH) "自动补货" else if (mode == GenerationMode.THEME) "换主题" else if (mode == GenerationMode.FRESH) "换一批" else if (sketches) "简注改写" else "轻焕新"
        val targetCat = categoryId ?: schedule.segments.getOrNull(schedule.segmentIndex)?.categoryId
        val themeLabel = when {
            !theme.isNullOrBlank() -> theme
            mode == GenerationMode.THEME && !targetCat.isNullOrBlank() -> categoryNames[targetCat] ?: targetCat
            else -> ""
        }
        refreshJob = scope.launch {
            val startMsg = when {
                mode == GenerationMode.REPLENISH -> "自动补货：写稿与合成中…"
                sketches -> "简注改写：正在把简注写成节目稿…"
                mode == GenerationMode.THEME && themeLabel.isNotBlank() -> "正在准备「" + themeLabel + "」主题内容…"
                mode == GenerationMode.FRESH -> "正在准备今天的全新内容…"
                else -> "正在轻焕新当前方案内容…"
            }
            statusText = bedPrefix() + startMsg
            refreshStatusText = startMsg
            publish()
            try {
                val r = if (sketches && categoryId != null) {
                    AppGraph.director.rewrite(categoryId, limit = count.coerceIn(1, 10), config = config, autoReview = settings.aiAutoReview, onlySketches = true)
                } else AppGraph.director.refresh(
                    mode, targetCat, theme,
                    count = count.coerceIn(1, 10), sessionId = session?.id, config = config, autoReview = settings.aiAutoReview,
                )
                r.onSuccess { out ->
                    statusText = bedPrefix() + (out.job.message ?: "")
                    log("REFRESH", "生成完成", mapOf("mode" to mode, "got" to out.items.size, "rejected" to out.rejected.size, "job" to out.job.id))
                    val got = out.items.size
                    val rej = out.rejected.size
                    var cachedN = 0
                    if (got > 0 && out.items.all { it.reviewStatus == ReviewStatus.APPROVED }) {
                        refreshStatusText = modeLabel + "：已写好 " + got + " 条，正在预合成语音…"
                        publish()
                        for (m in out.items) {
                            if (!isActive || onDemand.get() > 0) break
                            while (pttHold && isActive) delay(100)   // 录音期间暂缓新的合成
                            if (m.id in synthesizing) continue   // 前瞻 / 补货正在合的同一条不重排
                            if (engineOrder().firstOrNull() != CloudTtsEngine.ID && localTooHot()) break   // 首批合成同样受温控（复审 L5）
                            bgDemand.incrementAndGet(); synthesizing += m.id
                            val c = try { synthSerialized(m) } finally { bgDemand.decrementAndGet(); synthesizing -= m.id }
                            if (c != null) { cachedN++; AppGraph.director.markAudioReady(out.job.id) }
                        }
                        if (cachedN > 0) poolDirty = true
                    }
                    val tag = if (modeLabel == "换主题" && themeLabel.isNotBlank()) "换主题「" + themeLabel + "」" else modeLabel
                    val tail = when {
                        got == 0 -> "未产出可用稿件" + (out.job.message?.takeIf { it.isNotBlank() }?.let { "（" + it + "）" } ?: "")
                        out.items.all { it.reviewStatus == ReviewStatus.APPROVED } -> "已生成 " + got + " 条并入库" + (if (cachedN > 0) "，预合成语音 " + cachedN + "/" + got else "") + (if (rej > 0) "（拒绝 " + rej + " 条不合规稿）" else "")
                        else -> "已生成 " + got + " 条进待审核，确认后参与排播" + (if (rej > 0) "（拒绝 " + rej + " 条）" else "")
                    }
                    refreshStatusText = tag + "：" + tail
                    if (manual) PlaybackLink.emitResult(com.yousheng.live.engine.command.CommandResult("refresh-" + out.job.id, if (got > 0) com.yousheng.live.core.model.CommandStatus.APPLIED else com.yousheng.live.core.model.CommandStatus.FAILED, refreshStatusText))
                }.onFailure { e ->
                    statusText = bedPrefix() + refreshErrText(e)
                    refreshStatusText = refreshErrText(e)
                    log("REFRESH", "失败", mapOf("mode" to mode, "error" to com.yousheng.live.engine.ai.LlmClient.redact(e.message ?: "")))
                    backoffReplenish(mode, e)
                    if (manual && e !is kotlinx.coroutines.CancellationException) PlaybackLink.emitResult(com.yousheng.live.engine.command.CommandResult("refresh-err", com.yousheng.live.core.model.CommandStatus.FAILED, refreshStatusText))
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                statusText = bedPrefix() + refreshErrText(e)
                refreshStatusText = refreshErrText(e)
                log("REFRESH", "异常", mapOf("error" to com.yousheng.live.engine.ai.LlmClient.redact(e.message ?: "")))
                backoffReplenish(mode, e)
                if (manual) PlaybackLink.emitResult(com.yousheng.live.engine.command.CommandResult("refresh-err", com.yousheng.live.core.model.CommandStatus.FAILED, refreshStatusText))
            }
            publish()
        }
        return true
    }

    /** 自动补货失败后退避：每日 token 上限这种今天不会变的错退 30 分钟，其余 3 分钟；用户手动点焕新不受影响 */
    private fun backoffReplenish(mode: GenerationMode, e: Throwable) {
        if (mode != GenerationMode.REPLENISH || e is kotlinx.coroutines.CancellationException) return
        val msg = e.message ?: ""
        replenishBackoffUntil = nowMs() + if ("上限" in msg) REPLENISH_BACKOFF_LIMIT_MS else REPLENISH_BACKOFF_MS
        statusText = bedPrefix() + refreshErrText(e) + "；" + (if ("上限" in msg) "30 分钟" else "3 分钟") + "后再自动补货"
    }

    /** 协程被取消（换音色/停播/页面重建）不是「准备失败」：此前首页显示「准备新内容失败：StandaloneCoroutine was cancelled」（第六轮实测） */
    private fun refreshErrText(e: Throwable): String =
        if (e is kotlinx.coroutines.CancellationException || e.message == "已取消") "已取消准备新内容" else "准备新内容失败：" + (e.message ?: e.javaClass.simpleName)

    private suspend fun cancelRefresh(): Boolean {
        val wasRunning = refreshing()
        val active = withContext(Dispatchers.IO) { db.generationJobDao().active() }
        active.forEach { AppGraph.director.cancel(it.id); db.generationJobDao().updateStatus(it.id, com.yousheng.live.core.model.ProductionStatus.CANCELLED, System.currentTimeMillis(), "已取消") }
        refreshJob?.cancel(); refreshJob = null
        if (wasRunning || active.isNotEmpty()) {
            statusText = "已取消准备新内容"
            refreshStatusText = "已取消准备新内容，继续按原内容播放"
            publish()
        }
        return wasRunning || active.isNotEmpty()
    }

    private fun startReplenish() {
        replenishJob?.cancel()
        replenishJob = scope.launch {
            // 一轮里的意外异常不能让循环死掉：它只在这里启动一次，死了就再也不补货（复审 H6）。记日志、隔一轮再来
            while (isActive) {
                try { replenishOnce() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.e(TAG, "补货循环异常，下一轮继续", e); delay(REPLENISH_INTERVAL_MS) }
            }
        }
    }

    /** 本地引擎现在是否该退让：系统温控状态达到用户的过热保护档位 */
    private suspend fun localTooHot(): Boolean = (withContext(Dispatchers.IO) { monitor.sample() }.thermalStatus ?: 0) >= thermalPauseStatus()

    /** 补货一轮：估库存 → 文字不够让 LLM 写稿 → 挑一批缺音频的素材在后台合成（合成走 synthSerialized，自己不抛） */
    private suspend fun CoroutineScope.replenishOnce() {
        delay(REPLENISH_INTERVAL_MS)
        if (!settings.autogen || session == null) { releaseEngineIfIdle(); return }
        // 温控只拦本地引擎的补货合成（云端补货几乎不占 CPU）；文字补货（LLM）不受影响
        val localFirst = engineOrder().firstOrNull() != CloudTtsEngine.ID
        val hot = localFirst && localTooHot()
        if (hot) {
            if (statusText.isEmpty()) { statusText = "机身较热，本地合成暂停补货"; publish() }
        } else if (statusText == "机身较热，本地合成暂停补货") { statusText = ""; publish() }
        val segs = segments.filter { it.kind == SegmentKind.SPEECH }
        if (segs.isEmpty()) return
        // 只认本场音色能播的缓存（与 findCached 同一口径 audioRowsFor）：别的引擎/音色合成的播不出来，不能算作库存，否则补货循环以为都有音频一条都不合成
        val vv = voice
        val cachedMs = if (vv == null) withContext(Dispatchers.IO) { db.audioCacheDao().all() }.associate { it.materialId to it.durationMs } else {
            // 行已按引擎优先级排好：最好的那行还不如现在能用的引擎（首选引擎冷却时由回退引擎合成的），这条等着重合成换回来，不算库存（复审 H5）
            val order = engineOrder()
            fun rank(id: String) = order.indexOf(id).let { if (it < 0) Int.MAX_VALUE else it }
            val planned = plannedEngineId()?.let(::rank) ?: Int.MAX_VALUE
            audioRowsFor(vv).groupBy { it.materialId }.mapNotNull { (mid, rs) ->
                val best = rs.first()
                if (pool.find(mid) == null || rank(best.engineId) > planned) null else mid to best.durationMs
            }.toMap()
        }
        val report = inventory.report(segs, pool.byCategory, cachedMs)
        // 文本库存不足且原创比例 > 0：交给内容导演补货（自动审核关时产物进「未审核」等人工放行）
        // 文字库存（非简注估算时长）不足才让 LLM 写稿；音频不足只是还没合成，不该再生成更多长稿把本地合成压垮
        if (settings.aiRatio > 0f && !poolDirty && report.textReadyMs < report.textTargetMs && !refreshing()) {
            val cfg = AppGraph.settings.llmConfig()
            val last = AppGraph.director.lastJob()
            if (cfg.isConfigured && nowMs() >= replenishBackoffUntil && (last == null || nowMs() - lastReplenishEl > REPLENISH_INTERVAL_MS)) {
                lastReplenishEl = nowMs()
                // 方案里有还没讲解的简注（诗词原文、典故梗概）时，补货优先把它们写成节目，而不是凭空新写
                val cur = schedule.segments.getOrNull(schedule.segmentIndex)?.categoryId
                val sketchCat = withContext(Dispatchers.IO) {
                    segs.map { it.categoryId }.distinct().sortedBy { it != cur }.firstOrNull { c ->
                        db.materialDao().byCategory(c).any { ContentSpec.isSketch(it) && !it.pinned && "已讲解" !in it.tagList && "解读" !in it.tagList }
                    }
                }
                refreshContent(GenerationMode.REPLENISH, sketchCat ?: cur, null, if (sketchCat != null) 3 else 3, cfg, sketches = sketchCat != null)
            }
        }
        val wantedMat = schedule.wanted?.let { w -> pool.find(w) }?.takeIf { it.id !in cachedMs }
        val batch = (inventory.selectBatch(report, pool.byCategory, cachedMs.keys, schedule.segments.getOrNull(schedule.segmentIndex)?.categoryId)
            .let { if (wantedMat != null) listOf(wantedMat) + it.filter { o -> o.id != wantedMat.id } else it })
            .filter { onDemand.get() == 0 && it.id !in contentFailed }
        if (hot) { releaseEngineIfIdle(); return }
        for (mat in batch) {
            if (!isActive || onDemand.get() > 0) break
            while (pttHold && isActive) delay(100)   // 录音期间暂缓新的合成
            // 前瞻 / 预合成正在合的同一条不再排一遍（本地会排在锁后面白合成一次）
            if (mat.id in synthesizing) continue
            // 温控每条合成前现查：一批本地合成要跑好几分钟，只在批前查一次会热了还接着合（复审 L5）
            if (localFirst && localTooHot()) break
            bgDemand.incrementAndGet(); synthesizing += mat.id
            val r = try { synthSerialized(mat) } finally { bgDemand.decrementAndGet(); synthesizing -= mat.id }
            if (r == null) break
        }
        publish()
    }

    // ------------------------------------------------------------------ 前瞻合成

    /** 后台合成入口：云端直接合成（HTTPS 可并行），本地单模型用 localSynth 串行，补货循环与前瞻合成互不撞模型。
     *  不向外抛非取消异常：补货循环只启动一次，一次意外异常会让它整个死掉、此后再也不补货（复审 H6） */
    private suspend fun synthSerialized(mat: Material): AudioCache? = try {
        if (engineOrder().firstOrNull() == CloudTtsEngine.ID) synthesizeMaterial(mat) else localSynth.withLock { synthesizeMaterial(mat) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "后台合成异常 " + mat.title, e)
        lastSynthError = "合成异常：" + (e.message ?: e.javaClass.simpleName)
        null
    }

    /** 前瞻条数：跨过当前条目后往后看的语音条目数。云端合成 10–60 s 一条，往前看 4 条足够把边界处的等待藏起来。 */
    private val PREFETCH_LOOKAHEAD = 4
    /** 按需播放到一条正在后台合成的素材时最多等多久（只是保险，正常等后台那条合完就直接播） */
    private val WAIT_INFLIGHT_MS = 10 * 60_000L
    /** 前瞻最多模拟多少步：音乐 / 留白段也占步数，留出余量才看得到 4 条语音 */
    private val PREFETCH_MAX_STEPS = 16
    private var prefetchJob: Job? = null
    /** 前瞻代数：每次起播新的前瞻 +1，上一轮剩下的条目不再发起；正在合成的那条让它做完（边界处取消会白扔几十秒的合成） */
    private val prefetchGen = AtomicInteger(0)
    /** 云端前瞻的并发上限跨轮共用：上一轮未完的那条 + 新一轮合计仍不超过 2 路 */
    private val prefetchCloudSem = Semaphore(2)
    /** 预合成队列（素材页批量「合成语音」/ 栏目「合成语音」）：用户主动要求把语音提前合进缓存，逐条后台合成；与补货、前瞻共用 bgDemand / localSynth 口径 */
    private val preSynthQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private var preSynthJob: Job? = null
    private var preSynthTotal = 0
    /** 预合成进行中：合成管线的「仍然有效」判定要把待命状态下的预合成当成活的（没有播放会话也不算被抢占） */
    private val preSynthing = AtomicBoolean(false)

    /** 逐条合成队列里的素材；已有当前音色缓存的跳过，补货/前瞻正在合成的不重复发起；本地引擎过热时暂停等待。 */
    private fun startPreSynth() {
        preSynthJob = scope.launch {
            preSynthing.set(true)
            try {
            val total = preSynthTotal
            var done = 0; var made = 0; var failed = 0; var skipped = 0
            while (isActive) {
                val id = preSynthQueue.poll() ?: break
                val mat = withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: continue
                done++
                if (session == null) { statusText = "预合成语音 " + done + "/" + total; publish() }
                // 按住说话 / 本地引擎过热时让路，云端合成不受温控影响
                while (pttHold && isActive) delay(200)
                while ((withContext(Dispatchers.IO) { monitor.sample() }.thermalStatus ?: 0) >= thermalPauseStatus() && engineOrder().firstOrNull() != CloudTtsEngine.ID && isActive) {
                    if (session == null) { statusText = "机身较热，预合成暂停中 " + done + "/" + total; publish() }
                    delay(3_000)
                }
                val cached = findCached(mat)
                if (cached != null && duoCurrent(mat, cached)) { skipped++; continue }
                if (id in synthesizing) { skipped++; continue }
                synthesizing += id; bgDemand.incrementAndGet()
                val r = try { runCatching { synthSerialized(mat) }.getOrNull() } finally { bgDemand.decrementAndGet(); synthesizing -= id }
                if (r != null) made++ else failed++
            }
            log("PRESYNTH", "预合成结束", mapOf("总计" to total, "新合成" to made, "已有跳过" to skipped, "失败" to failed))
            val msg = "语音已备好：" + made + " 条新合成" + (if (skipped > 0) "，" + skipped + " 条已有" else "") + (if (failed > 0) "，" + failed + " 条失败（可看运行诊断）" else "")
            if (session == null) { statusText = ""; publish() }
            PlaybackLink.emitResult(CommandResult("presynth:" + System.currentTimeMillis(), if (failed == 0) CommandStatus.APPLIED else CommandStatus.FAILED, msg))
            releaseEngineIfIdle()
            } finally { preSynthing.set(false) }
        }
    }

    /**
     * 前瞻合成：沿调度器在当前状态的副本上往后看几条，没有当前音色缓存的语音条目先在后台合成好，
     * 边界处只剩段间隔（用户 12-20：合成要跑在播报前面好几步，不能到边界才等）。
     * 只是预判，真正的调度仍在边界时重算；多合成的音频留在缓存里以后照用（键 = 素材 + 音色）。
     */
    private fun prefetchUpcoming() {
        val s = session ?: return
        val gen = prefetchGen.incrementAndGet()   // 不 cancel 上一轮：正在合成的那条做完，剩下的按代数跳过
        prefetchJob = scope.launch {
            delay(2_000)   // 起播稳定后再看，不跟起播抢 CPU
            if (session !== s || !isActive) return@launch
            voice ?: return@launch
            // 缓存文件可能在播讲中被「清理缓存」或外部删掉：先按磁盘实况刷新现成音频集合，否则调度会一直优先挑那些放不出来的条目
            val had = pool.readyAudio.size
            refreshReadyAudio()
            if (pool.readyAudio.size < had) log("PREFETCH", "现成音频里有文件已不在，按磁盘实况刷新", mapOf("原有" to had, "剩余" to pool.readyAudio.size))
            val cal = java.util.Calendar.getInstance()
            val minute = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
            val now = System.currentTimeMillis() + (currentItem?.durationMs ?: 0L)
            // 逐条模拟「每条都播完」往后看，缺音频的先在后台合成；只是预判，真正的调度仍在边界时重算，多合成的留在缓存里以后照用
            val upcoming = scheduler.lookahead(schedule, pool, now, s.id, nextPosition(), minute, PREFETCH_LOOKAHEAD, PREFETCH_MAX_STEPS, currentItem)
            val todo = LinkedHashSet<String>()
            for (id in upcoming) {
                if (id in synthesizing) continue
                // 与播放入口同一套查法：按引擎优先级 + 解析后的音色 + 签名 + 文件在不在（换了第二音色、规则版本升级都要在这里重合成）；
                // 已有的行是回退引擎在首选引擎冷却时合成的、现在首选引擎可用了，也在这里重合成换回来（needsSynthesis，复审 H5）
                val mat = pool.find(id) ?: continue
                if (needsSynthesis(mat)) todo += id
            }
            if (session !== s) return@launch
            if (todo.isEmpty()) { log("PREFETCH", "前瞻：接下来 " + upcoming.size + " 条语音都已有音频", emptyMap()); return@launch }
            val mats = todo.mapNotNull { pool.find(it) }
            if (mats.isEmpty()) return@launch
            val cloudFirst = engineOrder().firstOrNull() == CloudTtsEngine.ID
            val hot = (withContext(Dispatchers.IO) { monitor.sample() }.thermalStatus ?: 0) >= thermalPauseStatus() && !cloudFirst
            log("PREFETCH", "前瞻合成", mapOf("count" to mats.size, "titles" to mats.joinToString("、") { it.title }, "cloudFirst" to cloudFirst, "hot" to hot))
            coroutineScope {
                // 云端可并行（限 2 路，补货循环另算）；本地单模型串行
                val sem = if (cloudFirst) prefetchCloudSem else Semaphore(1)
                mats.map { mat -> async {
                    sem.withPermit {
                        if (gen != prefetchGen.get()) return@withPermit
                        // 温控每条重查一次：一轮要合成好几条，中途过热要停下让路
                        val hotNow = !cloudFirst && (withContext(Dispatchers.IO) { monitor.sample() }.thermalStatus ?: 0) >= thermalPauseStatus()
                        if (!isActive || onDemand.get() > 0 || hotNow || session !== s || mat.id in synthesizing) return@withPermit
                        while (pttHold && isActive && onDemand.get() == 0) delay(200)
                        if (onDemand.get() > 0 || session !== s) return@withPermit
                        bgDemand.incrementAndGet(); synthesizing += mat.id
                        val r = try { synthSerialized(mat) } finally { bgDemand.decrementAndGet(); synthesizing -= mat.id }
                        if (r != null) log("PREFETCH", "前瞻合成完成", mapOf("title" to mat.title, "durationMs" to r.durationMs))
                    }
                } }.awaitAll()
            }
        }
    }

    // ------------------------------------------------------------------ 底乐与音量

    /** 底乐满音量 = 音乐音量 × 4（+12 dB）：音乐音量是「播讲时的底乐电平」，无播讲时回升 12 dB。 */
    private fun bedFull() = (settings.musicVolume * 4f).coerceIn(0f, 1f)
    private fun bedDucked() = settings.musicVolume
    /** 闪避渐变时长（PRD F-17 可配置，语音控制页「底乐闪避」；默认压低 250 ms / 回升 600 ms） */
    private fun duckAttackMs() = settings.duckAttackMs.coerceIn(50, 2000).toLong()
    private fun duckReleaseMs() = settings.duckReleaseMs.coerceIn(100, 4000).toLong()

    private fun startBed() {
        if (music.currentMediaItem == null) music.setMediaItem(bedMusic())
        val wasPlaying = music.isPlaying
        if (!wasPlaying) { music.prepare(); music.play() }
        val to = if (placeholder) bedFull() else bedDucked()
        rampMusic(to, duckAttackMs())
        // PRD F-17：语音开始前渐降；这里记一行便于真机核对时序（ColorOS 上 ValueAnimator 的实际时长）
        log("BED", if (wasPlaying) "压低底乐" else "底乐起播", mapOf("from" to music.volume, "to" to to, "rampMs" to duckAttackMs(), "item" to currentItem?.materialId.orEmpty()))
    }

    private fun stopBed() {
        if (!music.isPlaying && music.volume == 0f) return
        log("BED", "底乐停", mapOf("from" to music.volume, "rampMs" to duckReleaseMs()))
        rampMusic(0f, duckReleaseMs()) { music.pause() }
    }

    /** 语音结束/暂停：底乐平滑回到满音量（+12 dB），下一段语音开始时再压低。 */
    private fun releaseBed(reason: String) {
        if (!music.isPlaying) return
        log("BED", "底乐回升", mapOf("from" to music.volume, "to" to bedFull(), "rampMs" to duckReleaseMs(), "reason" to reason))
        rampMusic(bedFull(), duckReleaseMs())
    }

    private fun applyVolumes() {
        speech.volume = when (currentItem?.kind) {
            SegmentKind.MUSIC -> bedFull().takeIf { it > 0.02f } ?: 0.6f   // 与 bedOnly/playItem 一致：底乐音量为 0 时只听音乐段临时给 0.6
            SegmentKind.SILENCE -> 1f
            else -> if (placeholder) 0f else settings.voiceVolume
        }
        if (music.isPlaying) music.volume = if (speech.isPlaying && !placeholder) bedDucked() else bedFull()
    }

    /** 当前底乐音量动画：新动画开始前取消上一个，被取消的那个不再触发 onEnd（否则 stopBed 的「动画结束后 pause」会把刚 startBed 拉起的底乐按停） */
    private var bedAnimator: android.animation.ValueAnimator? = null
    private fun rampMusic(to: Float, durationMs: Long, onEnd: (() -> Unit)? = null) {
        bedAnimator?.cancel()
        var cancelled = false
        val anim = android.animation.ValueAnimator.ofFloat(music.volume, to).apply {
            duration = durationMs.coerceAtLeast(1)
            addUpdateListener { music.volume = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) onEnd?.invoke() }
            })
        }
        bedAnimator = anim
        anim.start()
    }

    // ------------------------------------------------------------------ 命令：PlaybackControl

    /** 只掐本地引擎的在途生成：云端断开照样计费，而且几秒就回的结果会直接进缓存留给下一条用 */
    private fun cancelLocalEngines() {
        engine?.takeIf { it !is CloudTtsEngine }?.cancel(); zipInst?.cancel(); suxinInst?.cancel(); matchaInst?.cancel(); mossInst?.cancel()
    }

    /**
     * 用户在等的合成（试听）要用本地引擎，而后台合成（补货 / 前瞻 / 预合成）正占着它：后台那一路作废让路——代次 +1 让它按「被抢占」收场
     * （不进冷却、不换引擎），再掐掉在途生成，试听最多等当前这一句。播讲正在等的按需合成（onDemand 里除自己以外还有人）不掐，试听排在它后面。
     */
    private fun preemptBackgroundForPreview() {
        if (bgDemand.get() == 0 || onDemand.get() > 1) return
        synthGen.incrementAndGet()
        cancelLocalEngines()
    }

    private val control = object : PlaybackControl {
        override suspend fun findPlan(query: String): ProgramPlan? = withContext(Dispatchers.IO) {
            val all = db.planDao().all()
            all.firstOrNull { it.id == query } ?: all.firstOrNull { it.name.contains(query, true) }
        }

        override suspend fun findVoice(query: String): VoiceProfile? = withContext(Dispatchers.IO) {
            val all = db.voiceProfileDao().allActive()
            val q = query.trim()
            if (q.isEmpty()) return@withContext null
            // 卡片展示的是 VoiceCatalog 雅名（如「远山」「墨川」），用户照卡片名字说「换成××」时按雅名/原名也能找到，与解析器词表同口径
            fun metas(v: VoiceProfile) = com.yousheng.live.engine.tts.VoiceCatalog.meta(v)
            all.firstOrNull { it.id == q || it.id.endsWith("-" + q) }
                ?: all.firstOrNull { val m = metas(it); m.name == q || m.original == q || it.displayName == q }
                ?: all.firstOrNull { val m = metas(it); it.displayName.contains(q, true) || m.name.contains(q, true) || (m.original?.contains(q, true) == true) }
        }

        override suspend fun findVoiceByTags(gender: String?, tag: String?): VoiceProfile? = withContext(Dispatchers.IO) {
            val all = db.voiceProfileDao().allActive().filter { v ->
                                val g = gender ?: return@filter true
                // 性别：标签里的 female/male、中文「女/男」，或英文音色名里的 female/male（ZipVoice 测试参考 news-female）
                (v.tags.split(',').map { it.trim() }.contains(g) || v.tags.contains(g, true) || v.displayName.contains(g, true) || v.tags.contains(if (g == "female") "女" else "男") || v.displayName.contains(if (g == "female") "女" else "男")) &&
                    // 本地克隆音色参考文本含英文的用不了，不参与匹配
                    !(v.id.startsWith("zv:") && !ZipVoiceTtsEngine.voiceUsable(applicationContext, v.id)) &&
                    (tag == null || v.displayName.contains(tag, true) || v.tags.contains(tag, true))
            }
            // 同样匹配时优先「精选」
            all.firstOrNull { it.tags.contains("精选") } ?: all.firstOrNull()
        }

        override suspend fun listVoiceNames(): List<String> = withContext(Dispatchers.IO) {
            db.voiceProfileDao().allActive().map {
                val m = com.yousheng.live.engine.tts.VoiceCatalog.meta(it)
                if (m.name.isNotBlank() && m.name != it.displayName) m.name else it.displayName
            }
        }
        override fun currentMaterialId(): String? = currentItem?.materialId

        override fun volume(channel: VolumeChannel): Float = when (channel) {
            VolumeChannel.VOICE -> settings.voiceVolume
            VolumeChannel.MUSIC -> settings.musicVolume
        }

        override fun pttBegin(): Boolean {
            pttHold = true
            if (phase != SessionState.PLAYING) { publish(); return false }
            phaseBeforePause = phase
            phase = SessionState.PAUSED
            speech.pause()
            // 音乐压低而不是暂停，直播观众听起来只是人声停了
            if (musicVolumeBeforePtt == null) musicVolumeBeforePtt = music.volume
            music.volume = musicVolumeBeforePtt!! * 0.3f
            scope.launch { logEvent(PlayEventType.PAUSE, currentItem?.materialId, speech.currentPosition, "ptt") }
            log("PTT", "按住说话开始", mapOf("wasPlaying" to true))
            publish()
            return true
        }

        override suspend fun pttEnd(restore: Boolean) {
            pttHold = false
            musicVolumeBeforePtt?.let { music.volume = it; musicVolumeBeforePtt = null }
            if (restore && phase == SessionState.PAUSED && phaseBeforePause == SessionState.PLAYING) resume()
            log("PTT", "按住说话结束", mapOf("restore" to restore, "phase" to phase.name))
            publish()
        }

        override fun setPttHold(held: Boolean) { pttHold = held }

        override suspend fun pause() {
            pauseRequests.incrementAndGet()   // 用户按的暂停（已暂停时再按也算）：试听结束后的自动恢复不得把它顶掉（2026-12-23 复审 H2）
            pausePlayback()
        }

        /** 暂停的实现。试听走这里、不计入 pauseRequests，否则试听自己按的暂停会让它结束后的自动恢复失效 */
        private suspend fun pausePlayback() {
            if (phase != SessionState.PLAYING && phase != SessionState.MUSIC_ONLY && phase != SessionState.SILENCE) return
            phaseBeforePause = phase
            phase = SessionState.PAUSED
            persistState(SessionState.PAUSED)
            speech.pause()
            releaseBed("暂停")   // 暂停播讲时底乐继续（满音量），与首页文案一致
            logEvent(PlayEventType.PAUSE, currentItem?.materialId, speech.currentPosition)
            publish()
        }

        override suspend fun resume() {
            when (phase) {
                SessionState.PAUSED, SessionState.TAKEOVER -> {
                    val wasTakeover = phase == SessionState.TAKEOVER
                    val target = phaseBeforePause
                    if (currentItem == null && target == SessionState.PLAYING) {
                        phase = target
                        persistState(target)
                        publish(); advance(); return
                    }
                    phase = target
                    persistState(target)
                    // 人工接管会把 speech 播放器 stop 成 IDLE；从接管恢复时同一个条目还在，要重新 prepare 才出声（审计 A4）
                    if (speech.playbackState == Player.STATE_IDLE && speech.mediaItemCount > 0) speech.prepare()
                    speech.play()
                    // 只听音乐/留白段由 speech 播放器自己出声，不能再起底乐播放器（会叠两路音乐）
                    if (currentItem?.kind == SegmentKind.SPEECH) startBed()
                    logEvent(if (wasTakeover) PlayEventType.TAKEOVER_END else PlayEventType.RESUME, currentItem?.materialId, speech.currentPosition)
                    publish()
                }
                // 待命/已停止时说「继续」「开始播放」= 直接开播（副机遥控与语音都走这里，与首页播放钮一致）
                SessionState.STOPPED, SessionState.IDLE -> {
                    promoteForeground()
                    restored.await()
                    if (session != null && phase != SessionState.STOPPED && phase != SessionState.IDLE) return resume()   // 崩溃恢复出一场未结束的会话：按它处理
                    startSession(null)
                }
                else -> Unit
            }
        }

        override suspend fun skip() {
            if (currentItem == null) { advance(); return }
            finishItem(skipped = true)
        }

        override suspend fun setPlan(id: String) {
            val p = withContext(Dispatchers.IO) { db.planDao().byId(id) } ?: throw IllegalArgumentException("方案不存在：" + id)
            val segs = PlanCodec.decodeSegments(p.segmentsJson)
            plan = p; segments = segs
            pool = loadPool(segs)
            schedule = scheduler.applyPlan(schedule, p, segs)
            AppGraph.settings.setPlan(p.id)
            applyPlaybackSpeed("切方案")
            log("PLAN", "切换方案", mapOf("plan" to p.id, "planName" to p.name))
            publish()
        }

        override suspend fun setVoice(id: String): String {
            val v = withContext(Dispatchers.IO) { db.voiceProfileDao().byId(id) } ?: throw VoiceRejectedException("音色不存在：" + id)
            voiceRejectReason(v)?.let { log("VOICE", "拒绝切换音色", mapOf("voice" to v.id, "reason" to it)); throw VoiceRejectedException(it) }
            voice = v
            AppGraph.settings.setVoice(v.id)
            refreshReadyAudio()
            // 当前条目正在按需合成：取消它，playItem 会用新音色重合成
            val resynth = onDemand.get() > 0 && !previewing.get() && currentItem?.kind == SegmentKind.SPEECH
            if (resynth) { synthGen.incrementAndGet(); engine?.cancel(); zipInst?.cancel(); suxinInst?.cancel(); matchaInst?.cancel(); mossInst?.cancel() }
            log("VOICE", "切换音色", mapOf("voice" to v.id, "name" to v.displayName, "resynth" to resynth))
            publish()
            return "已切换音色「" + v.displayName + "」，" + (if (resynth) "本条马上用新音色" else "下一条生效")
        }

        override suspend fun setDuoVoice(id: String): String {
            if (id.isBlank()) { AppGraph.settings.setDuoVoiceId(""); log("VOICE", "对话第二音色", mapOf("voice" to "")); return "对话第二音色：无（全部用主音色）" }
            val v = withContext(Dispatchers.IO) { db.voiceProfileDao().byId(id) } ?: throw VoiceRejectedException("音色不存在：" + id)
            voiceRejectReason(v)?.let { log("VOICE", "拒绝设置对话第二音色", mapOf("voice" to v.id, "reason" to it)); throw VoiceRejectedException(it) }
            AppGraph.settings.setDuoVoiceId(v.id)
            log("VOICE", "对话第二音色", mapOf("voice" to v.id, "name" to v.displayName))
            return "对话第二音色：「" + v.displayName + "」"
        }

        override fun afterItemQueued() {
            // 音乐/留白只是填充：有命令在等边界就立刻结束它；播讲条目照常等播完
            if (session == null || phase == SessionState.IDLE || phase == SessionState.STOPPED || phase == SessionState.PAUSED || phase == SessionState.TAKEOVER) return
            // 段间间隙（currentItem 为空）没有任何条目可等：立即触发推进，由 advance() 在锁内消费 afterItem，避免空档里排队石沉大海
            if (phase == SessionState.PLAYING && currentItem == null) { advance(); return }
            if (phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE || currentItem?.kind?.let { it != SegmentKind.SPEECH } == true) {
                scope.launch { finishItem(skipped = true, note = "让排队的命令立即生效", reason = SkipReason.STOP) }
            }
        }

        override fun setVolume(channel: VolumeChannel, value: Float) {
            scope.launch {
                when (channel) {
                    VolumeChannel.VOICE -> AppGraph.settings.setVoiceVolume(value)
                    VolumeChannel.MUSIC -> AppGraph.settings.setMusicVolume(value)
                }
            }
        }

        override suspend fun musicOnly(minutes: Int): Boolean {
            if (session == null) return false
            if (phase == SessionState.TAKEOVER) logEvent(PlayEventType.TAKEOVER_END, currentItem?.materialId, speech.currentPosition)   // 接管中切只听音乐：把「接管中」记成正常结束，否则偏好统计里永远挂着一个没收尾的接管
            if (currentItem != null) finishItem(skipped = true, note = "切到只听音乐", reason = SkipReason.MODE_SWITCH, advance = false)
            if (session == null) return false
            bedOnly(minutes, "只听音乐 · " + minutes + " 分钟" + (if (bedFull() <= 0.02f) "（底乐音量是 0%，本段临时 60%）" else ""))
            drainAfterItemAsync()
            return true
        }


        override suspend fun silence(minutes: Int): Boolean {
            if (session == null) return false
            if (phase == SessionState.TAKEOVER) logEvent(PlayEventType.TAKEOVER_END, currentItem?.materialId, speech.currentPosition)
            if (currentItem != null) finishItem(skipped = true, note = "切到留白", reason = SkipReason.MODE_SWITCH, advance = false)
            if (session == null) return false
            phaseBeforePause = SessionState.PLAYING
            phase = SessionState.SILENCE
            stopBed()
            speech.repeatMode = Player.REPEAT_MODE_ONE
            speech.setMediaItem(silenceItem("留白", "静享 " + minutes + " 分钟"))
            speech.volume = 1f
            speech.prepare(); speech.play()
            val qi = QueueItem(UUID.randomUUID().toString(), session!!.id, plan?.revision ?: 1, "silence", schedule.segmentIndex, SegmentKind.SILENCE, plannedMs = minutes * 60_000L, audioState = AudioState.NOT_REQUIRED, status = QueueItemStatus.PLAYING, position = nextPosition(), enqueuedAt = System.currentTimeMillis())
            currentItem = qi
            // 与 playItem 一致落库 queue_items：留白期间也能查到当前段 PLAYING，结束时状态可正常收口
            withContext(Dispatchers.IO) { db.queueDao().upsertAll(listOf(qi)) }
            itemStartedAt = nowMs(); nonSpeechAccumMs = 0L; placeholder = false
            statusText = "留白 · " + minutes + " 分钟"
            publish()
            startPhaseTimer(minutes * 60_000L)
            log("PLAY", "留白", mapOf("minutes" to minutes))
            drainAfterItemAsync()
            return true
        }

        /** 人工接管提醒（PRD F-19）：接管期间每 N 秒提醒一次「直播间现在只有底乐」，只提醒不自动恢复；离开接管态后循环自己结束。 */
        private fun scheduleTakeoverReminder() {
            val sec = settings.takeoverRemindSec
            if (sec <= 0) return
            scope.launch {
                var waited = 0
                while (phase == SessionState.TAKEOVER) {
                    delay(sec * 1000L); waited += sec
                    if (phase != SessionState.TAKEOVER) break
                    statusText = "已接管 " + (if (waited % 60 == 0) (waited / 60).toString() + " 分钟" else waited.toString() + " 秒") + "：直播间现在只有底乐，说完记得点「恢复」"
                    log("PLAY", "接管提醒", mapOf("已接管秒" to waited))
                    publish()
                }
            }
        }

        override suspend fun takeover(): Boolean {
            if (session == null) return false
            if (phase != SessionState.TAKEOVER) phaseBeforePause = phase
            phase = SessionState.TAKEOVER
            persistState(SessionState.TAKEOVER)
            speech.pause(); music.pause()
            logEvent(PlayEventType.TAKEOVER_BEGIN, currentItem?.materialId, speech.currentPosition)
            scheduleTakeoverReminder()
            publish()
            log("PLAY", "人工接管")
            return true
        }

        override suspend fun stop() {
            // 在途合成（按需，非试听）已无人要：作废这一代结果并通知引擎中止，云端请求不再白跑到底
            if (onDemand.get() > 0 && !previewing.get()) {
                synthGen.incrementAndGet(); engine?.cancel(); zipInst?.cancel(); suxinInst?.cancel(); matchaInst?.cancel(); mossInst?.cancel()
            }
            stopSpeechOnly()
            stopBed()
            speech.playWhenReady = false
            speech.clearMediaItems()
            synchronized(pendingInserts) { pendingInserts.clear() }
            if (session == null) { phase = SessionState.STOPPED; publish(); retireIfIdle(); return }
            endSession(SessionState.STOPPED)
            log("SESSION", "停止播讲")
            publish()
            retireIfIdle()
        }

        /** 按栏目挑素材：先看本场素材池；池里没有（都在冷却 / 池未含该栏目）就退回素材库全量，插播和试听不该被冷却挡住 */
        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> = withContext(Dispatchers.IO) {
            val blockedIds = db.blockedMaterialDao().ids().toSet()
            fun playable(l: List<Material>, allowSketch: Boolean) = l.filter {
                it.deletedAt == null && it.id !in blockedIds && (it.reviewStatus == com.yousheng.live.core.model.ReviewStatus.APPROVED || it.pinned) && (allowSketch || !ContentSpec.isSketch(it) || it.pinned)
            }
            val allSrc = AppGraph.materials.allLive()
            val basePool = if (categoryId.isBlank()) pool.byCategory.values.flatten().distinctBy { it.id }.ifEmpty { allSrc } else pool.byCategory[categoryId].orEmpty().ifEmpty { allSrc.filter { it.categoryId == categoryId } }
            val strict = playable(basePool, false)
            val candidates = when {
                strict.isNotEmpty() -> strict
                playable(basePool, true).isNotEmpty() -> playable(basePool, true)
                categoryId.isNotBlank() -> playable(allSrc.filter { it.categoryId == categoryId }, true)
                else -> playable(allSrc, true)   // 兜底也守住已审核 + 未软删 + 未屏蔽底线，不把未审核草稿插进直播
            }
            val fresh = candidates.filter { it.id !in schedule.playedThisSession }
            (fresh.ifEmpty { candidates }).shuffled().take(n)
        }

        override fun hasActiveSession(): Boolean = session != null && phase != SessionState.IDLE && phase != SessionState.STOPPED
        override fun playbackAdvancing(): Boolean = session != null && (phase == SessionState.PLAYING || phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE)

        override suspend fun categoryName(id: String): String? = withContext(Dispatchers.IO) {
            db.categoryDao().all().firstOrNull { it.id == id }?.name ?: com.yousheng.live.core.data.SeedData.categories.firstOrNull { it.id == id }?.name
        }

        override suspend fun pickMaterialsForMinutes(categoryId: String?, minutes: Int): List<Material> = withContext(Dispatchers.IO) {
            val targetMs = minutes.coerceIn(1, 60) * 60_000L
            val blockedIds = db.blockedMaterialDao().ids().toSet()
            val poolItems = if (categoryId.isNullOrBlank()) pool.byCategory.values.flatten().distinctBy { it.id } else pool.byCategory[categoryId].orEmpty()
            val dbItems = if (poolItems.size < 5) (if (categoryId.isNullOrBlank()) AppGraph.materials.allLive() else db.materialDao().byCategory(categoryId)) else emptyList()
            val merged = (poolItems + dbItems).distinctBy { it.id }.filter {
                it.deletedAt == null && it.id !in blockedIds && (it.reviewStatus == com.yousheng.live.core.model.ReviewStatus.APPROVED || it.pinned)
            }
            val nonSketch = merged.filter { !ContentSpec.isSketch(it) || it.pinned }.shuffled()
            val src = nonSketch.ifEmpty { merged.shuffled() }
            val picked = mutableListOf<Material>()
            var total = 0L
            for (m in src) {
                if (total >= targetMs && picked.isNotEmpty()) break
                if (picked.size >= 30) break
                picked.add(m)
                total += (m.durationMs?.takeIf { it > 0 } ?: com.yousheng.live.core.data.TextNormalizer.estimateSpeechMs(m.speechText))
            }
            picked
        }

        override suspend fun pickRescueMaterials(n: Int): List<Material> = withContext(Dispatchers.IO) {
            val want = n.coerceIn(1, 30)
            val blockedIds = db.blockedMaterialDao().ids().toSet()
            val cats = db.categoryDao().all()
            val rescueIds = cats.filter { it.id in setOf("jokes", "riddles", "warm") || Regex("笑话|段子|幽默|趣闻|谜语|轻松").containsMatchIn(it.name) }.map { it.id }.toSet()
            val all = AppGraph.materials.allLive().filter {
                it.deletedAt == null && it.id !in blockedIds && (it.reviewStatus == com.yousheng.live.core.model.ReviewStatus.APPROVED || it.pinned)
            }
            val rescueNonSketch = all.filter { it.categoryId in rescueIds && (!ContentSpec.isSketch(it) || it.pinned) }
            (rescueNonSketch.ifEmpty { all.filter { !ContentSpec.isSketch(it) || it.pinned } }.ifEmpty { all }).shuffled().take(want)
        }
        override suspend fun removeQueueItem(itemId: String): Boolean {
            session ?: return false
            if (currentItem?.id == itemId) return false
            var removedPending = false
            synchronized(pendingInserts) {
                val before = pendingInserts.size
                pendingInserts.removeAll { it.id == itemId }
                removedPending = pendingInserts.size != before
            }
            // 原子条件更新只动 PENDING 行，与 advance() 的 PLAYING 写入并发也不会互相覆盖
            val skippedInDb = withContext(Dispatchers.IO) { db.queueDao().skipIfPending(itemId) } > 0
            if (currentItem?.id == itemId) return false   // DB 往返期间刚好开播：以正在播事实为准，如实报未撤回
            if (!skippedInDb && !removedPending) return false
            log("PLAY", if (removedPending) "队列移除（插播）" else "队列移除", mapOf("item" to itemId))
            publish()
            return true
        }
        override suspend fun insertItems(materialIds: List<String>, now: Boolean): Int = insertItemsWithIds(materialIds, now).first
        override suspend fun insertItemsWithIds(materialIds: List<String>, now: Boolean): Pair<Int, List<String>> {
            val s = session ?: return 0 to emptyList()
            val items = materialIds.mapNotNull { id ->
                val m = withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: return@mapNotNull null
                if (m.deletedAt != null) return@mapNotNull null
                materialCache[m.id] = m
                QueueItem(UUID.randomUUID().toString(), s.id, plan?.revision ?: 1, "insert", schedule.segmentIndex, SegmentKind.SPEECH, materialId = m.id,
                    audioState = AudioState.PENDING, status = QueueItemStatus.PENDING, position = nextPosition(), enqueuedAt = System.currentTimeMillis())
            }
            synchronized(pendingInserts) { pendingInserts.addAll(items) }
            // 入队即落库（PENDING）：队列卡与诊断能立即看到待播插播；弹出播放时由 playItem 更新为 PLAYING
            if (items.isNotEmpty()) withContext(Dispatchers.IO) { db.queueDao().upsertAll(items) }
            if (now && items.isNotEmpty()) { resumeToPlaying("点播"); finishItem(skipped = true, note = "被插播打断", reason = SkipReason.PREEMPTED, advance = false); advance() }
            else publish()
            log("PLAY", "插播入队", mapOf("count" to items.size, "now" to now))
            return items.size to items.map { it.id }
        }

        /** 点名的笑话/谜语/寄语缺货时，只在名称确实对得上的栏目里找（如「每日一笑」），绝不跨主题拿读诗/知识冒充 */
        override suspend fun pickTypedRescue(categoryId: String, n: Int): List<Material> = withContext(Dispatchers.IO) {
            val kw = when (categoryId) {
                "jokes" -> Regex("笑话|段子|幽默|搞笑|趣闻|一笑")
                "riddles" -> Regex("谜语|猜谜|灯谜")
                "warm" -> Regex("寄语|暖心|祝福|温暖")
                else -> return@withContext emptyList()
            }
            val want = n.coerceIn(1, 30)
            val matchIds = db.categoryDao().all().filter { it.id == categoryId || kw.containsMatchIn(it.name) }.map { it.id }.toSet()
            if (matchIds.isEmpty()) return@withContext emptyList()
            val picked = matchIds.flatMap { id -> pickMaterials(id, want) }.distinctBy { it.id }
            picked.take(want)
        }

        override suspend fun adjustPlan(action: String, minutes: Int, categoryId: String, delta: Int): Boolean {
            if (session == null) return false
            var applied = true
            when (action) {
                "weights" -> {
                    // 语音「多讲一些葫芦的知识」：当前场次的栏目比重临时 ±1（按条）或 ±5 分钟，不改方案库
                    if (categoryId.isBlank()) throw IllegalArgumentException("weights 需要 categoryId")
                    var changed = 0
                    val next = schedule.segments.map { seg ->
                        if (seg.categoryId != categoryId) seg else {
                            changed++
                            seg.copy(value = if (seg.unit == SegmentUnit.MINUTES) (seg.value + delta * 5).coerceAtLeast(1) else (seg.value + delta).coerceAtLeast(1))
                        }
                    }
                    schedule = schedule.copy(segments = next)
                    applied = changed > 0
                    log("PLAN", "临时调整：栏目比重", mapOf("categoryId" to categoryId, "delta" to delta, "segments" to changed))
                    publish()
                }
                "skip_segment" -> {
                    schedule = schedule.copy(completedInSegment = Int.MAX_VALUE, elapsedInSegmentMs = Long.MAX_VALUE)
                    log("PLAN", "临时调整：结束当前栏目", mapOf("segmentIndex" to schedule.segmentIndex))
                    finishItem(skipped = false, note = "栏目被手动结束", advance = false)
                    advance()
                }
                "add_music", "add_silence" -> {
                    val kind = if (action == "add_music") SegmentKind.MUSIC else SegmentKind.SILENCE
                    val seg = ProgramSegment(id = "tmp-" + UUID.randomUUID().toString().take(6), kind = kind, unit = SegmentUnit.MINUTES, value = minutes)
                    val at = (schedule.segmentIndex + 1).coerceAtMost(schedule.segments.size)
                    schedule = schedule.copy(segments = schedule.segments.subList(0, at) + seg + schedule.segments.subList(at, schedule.segments.size))
                    log("PLAN", "临时调整：加一段", mapOf("kind" to kind.name, "minutes" to minutes, "at" to at))
                    publish()
                }
                else -> throw IllegalArgumentException("不支持的调整：" + action)
            }
            return applied
        }

        override fun setAutogen(enabled: Boolean): Boolean {
            scope.launch { AppGraph.settings.setAutogen(enabled) }
            return true
        }

        override val lastFailureReason: String? get() = lastRefreshError

        override suspend fun refresh(mode: GenerationMode, categoryId: String?, theme: String?, count: Int): Boolean {
            lastRefreshError = null
            if (session == null) {
                lastRefreshError = "当前还没有开播：先点首页「开始」开播再焕新；也可以到「创作室」直接生成素材"
                return false
            }
            val config = AppGraph.settings.llmConfig()
            if (!config.isConfigured) {
                lastRefreshError = "尚未配置 AI 服务：请到「AI 设置」填写服务地址、模型和 Key"
                statusText = lastRefreshError!!
                publish(); return false
            }
            if (AppGraph.director.hasActive()) {
                lastRefreshError = "已有 AI 生成任务正在进行，可到「创作室」查看进度或取消后再试"
                statusText = bedPrefix() + lastRefreshError!!
                publish(); return false
            }
            return refreshContent(mode, categoryId, theme, count, config)
        }
        override suspend fun cancelRefresh(): Boolean = cancelRefresh()

        override fun aiRatio(): Float = aiRatioPending ?: settings.aiRatio

        override fun stageRule(key: String) = com.yousheng.live.core.model.StageRules.resolve(settings.profile, key)
        override fun currentStageKey(): String = stageNow ?: settings.craftStage
        override fun currentPlanId(): String? = plan?.id ?: session?.planId
        override fun currentVoiceId(): String = settings.voiceId

        override suspend fun setStage(key: String): Boolean {
            val rule = stageRule(key) ?: return false
            AppGraph.settings.setCraftStage(rule.key)
            stageNow = rule.key
            // 幂等：只改阶段键、栏目偏向集合与段间停顿，绝不累加方案段长或重复插入静音段
            val applied = session != null
            pool = pool.copy(preferredCategories = rule.categories.toSet())
            if (session != null) {
                statusText = "直播阶段：" + rule.label + (if (rule.note.isNotBlank()) "（" + rule.note + "）" else "")
            }
            log("STAGE", "切换直播阶段", mapOf("stage" to rule.key, "applied" to applied))
            publish()
            return applied
        }

    /** F-16 试听：独立 MediaPlayer 播放，不进入直播队列；按音色所属引擎合成，播讲中自动暂停/继续。 */
    override suspend fun invalidateCloudVoices() { cloudVoicesStale = true; cloudCooldownUntil = 0L }

    override suspend fun refreshTtsEngines() {
        zipCooldownUntil = 0L; suxinCooldownUntil = 0L; matchaCooldownUntil = 0L; mossCooldownUntil = 0L; cloudCooldownUntil = 0L
        cloudVoicesStale = true
        voice = resolveVoice(settings.voiceId.ifBlank { null }) ?: voice
        publish()
        maybeLeaveTtsFallback(relevantChange = true)
    }

    /** 上一代试听按下的暂停还在（它被本次顶掉了）：由本次接手。没得接手返回 false */
    private fun inheritPreviewPause(my: Long): Boolean {
        val held = previewPause.get() ?: return false
        if (held.first == my) return true
        if (phase != SessionState.PAUSED) { previewPause.compareAndSet(held, null); return false }
        previewPause.set(my to held.second)
        return true
    }

    /** 试听音频准备好了、要出声了：正在播的先暂停，并记下「这次暂停是本代试听按的」。返回这次试听结束时该不该自动恢复 */
    private suspend fun pauseForPreview(my: Long): Boolean {
        val live = session != null && (phase == SessionState.PLAYING || phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE)
        if (!live) return inheritPreviewPause(my)
        val seq = pauseRequests.get()
        pausePlayback()
        previewPause.set(my to seq)
        return true
    }

    /** 试听结束：只有暂停仍是本代试听按的、期间用户没再暂停、播讲还停在「已暂停」（没被接管 / 停止），才自动继续 */
    private fun resumeAfterPreview(my: Long, resumeAfter: Boolean) {
        val held = previewPause.get()
        if (!resumeAfter || held?.first != my) return
        previewPause.compareAndSet(held, null)
        if (held.second == pauseRequests.get() && phase == SessionState.PAUSED) scope.launch { resume() }
    }

    // 云端好声音弹层专用试听（不发全局 snackbar；专用 CloudTtsEngine 实例合成，与直播引擎互不影响）

    private fun cancelCloudPreviewPlayback(restoreSpeech: Boolean) {
        val ep = cloudPreviewEp
        cloudPreviewEp = null
        val prevMy = cloudPreviewMy
        val prevResume = cloudPreviewResume
        cloudPreviewMy = -1L
        cloudPreviewResume = false
        if (ep != null) runCatching { ep.release() }
        if (prevMy > 0L && restoreSpeech) resumeAfterPreview(prevMy, prevResume)
    }

    override suspend fun previewCloudVoice(
        cfg: CloudTtsConfig,
        voiceRef: String,
        voiceModel: String?,
        label: String,
        text: String,
    ) {
        val t = text.trim()
        if (t.isEmpty()) { PlaybackLink.publishCloudPreview(CloudPreviewState.Failed("试听文本是空的，先填一句想听的话。")); return }
        val key = cfg.apiKey.trim()
        if (key.isEmpty() || cfg.baseUrl.isBlank()) { PlaybackLink.publishCloudPreview(CloudPreviewState.Failed(CloudTtsErrorText.humanize("还没填 Key"))); return }

        cloudPreviewJob?.cancel()
        cloudPreviewEng?.cancel()
        cancelCloudPreviewPlayback(restoreSpeech = false)
        previewEng?.cancel()
        val my = previewGen.incrementAndGet()
        cloudPreviewMy = my
        PlaybackLink.publishCloudPreview(CloudPreviewState.Synthesizing(label, t.length))

        cloudPreviewJob = scope.launch {
            previewing.set(true); onDemand.incrementAndGet()
            val effectiveModel = (voiceModel?.trim()?.takeIf { it.isNotEmpty() } ?: cfg.model.trim()).ifEmpty { CloudTtsConfig.MODEL_COSYVOICE2 }
            val ref = voiceRef.ifBlank { cfg.voice }
            val runCfg = cfg.copy(baseUrl = cfg.baseUrl.trim(), apiKey = key, model = effectiveModel, voice = ref)
            val eng = CloudTtsEngine(runCfg, customVoices = emptyList())
            val out = File(File(cacheDir, "preview").apply { mkdirs() }, "cloud_sheet_" + my + ".wav")
            try {
                promoteForeground()
                preemptBackgroundForPreview()
                previewEng = eng; cloudPreviewEng = eng
                val r = try {
                    eng.synthesize(t, TtsParams(0, 1f), out)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.e(TAG, "云端好声音试听合成失败", e)
                    if (my == previewGen.get()) {
                        resumeAfterPreview(my, inheritPreviewPause(my))
                        PlaybackLink.publishCloudPreview(CloudPreviewState.Failed(CloudTtsErrorText.humanize(e.message, key)))
                    }
                    null
                }
                if (r == null || my != previewGen.get()) return@launch
                val resumeAfter = pauseForPreview(my)
                cloudPreviewResume = resumeAfter
                PlaybackLink.publishCloudPreview(CloudPreviewState.Playing(label, System.currentTimeMillis(), resumeAfter))
                playCloudPreviewFile(out, my, label, resumeAfter, r.rtf, r.wallMs)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "云端好声音试听异常", e)
                if (my == previewGen.get()) {
                    resumeAfterPreview(my, inheritPreviewPause(my))
                    PlaybackLink.publishCloudPreview(CloudPreviewState.Failed(CloudTtsErrorText.humanize(e.message, key)))
                }
            } finally {
                if (previewEng === eng) previewEng = null
                if (cloudPreviewEng === eng) cloudPreviewEng = null
                runCatching { eng.release() }
                onDemand.decrementAndGet()
                if (my == previewGen.get()) previewing.set(false)
                if (PlaybackLink.cloudPreview.value !is CloudPreviewState.Playing) retireIfIdle()
            }
        }
    }

    private fun playCloudPreviewFile(out: File, my: Long, label: String, resumeAfter: Boolean, rtf: Float, wallMs: Long) {
        previewPlayer?.release()
        previewPlayer = null
        cloudPreviewEp = ExoPlayer.Builder(applicationContext).build().also { ep ->
            ep.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            ep.setMediaItem(MediaItem.fromUri(Uri.fromFile(out)))
            ep.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED && cloudPreviewMy == my) {
                        ep.release(); if (cloudPreviewEp === ep) cloudPreviewEp = null
                        cloudPreviewMy = -1L; cloudPreviewResume = false
                        resumeAfterPreview(my, resumeAfter)
                        PlaybackLink.publishCloudPreview(CloudPreviewState.Done(label))
                        runCatching { out.delete() }
                        retireIfIdle()
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    Log.e(TAG, "云端好声音试听播放失败", error)
                    if (cloudPreviewMy != my) return
                    ep.release(); if (cloudPreviewEp === ep) cloudPreviewEp = null
                    cloudPreviewMy = -1L; cloudPreviewResume = false
                    resumeAfterPreview(my, resumeAfter)
                    PlaybackLink.publishCloudPreview(CloudPreviewState.Failed("声音文件播不出来（" + (error.message ?: "解码失败") + "），请换一句再试"))
                    runCatching { out.delete() }
                    retireIfIdle()
                }
            })
            ep.prepare(); ep.play()
        }
        log("PREVIEW", "云端好声音试听开始播放", mapOf("bytes" to out.length(), "rtf" to "%.2f".format(rtf), "wallMs" to wallMs, "pausedPlayback" to resumeAfter))
    }

    override fun stopCloudPreview() {
        previewGen.incrementAndGet()
        previewing.set(false)
        cloudPreviewJob?.cancel(); cloudPreviewJob = null
        cloudPreviewEng?.cancel(); cloudPreviewEng = null
        if (previewEng is CloudTtsEngine) previewEng = null
        cancelCloudPreviewPlayback(restoreSpeech = true)
        val held = previewPause.get()
        if (held != null && phase == SessionState.PAUSED) resumeAfterPreview(held.first, true)
        PlaybackLink.publishCloudPreview(CloudPreviewState.Idle)
        retireIfIdle()
    }

    override suspend fun previewVoice(voiceId: String, text: String, force: Boolean): Pair<CommandStatus, String> {
        // 选引擎（可能要加载模型，慢的十几秒）、等后台合成让路、合成本身都放到独立协程：此前整段挂在指令互斥锁上，
        // 「暂停」等指令要等试听合成完才执行；播讲还会先被暂停、再去本地引擎后面排一整条素材的队（2026-12-23 复审 H1）
        val t = text.trim()
        val my = previewGen.incrementAndGet()
        cancelCloudPreviewPlayback(restoreSpeech = false)
        PlaybackLink.publishCloudPreview(CloudPreviewState.Idle)
        previewEng?.cancel()   // 连点两次：上一次还在合成的那路作废。只掐它用的那个引擎实例，不碰播讲正在等的按需合成
        scope.launch {
            previewing.set(true); onDemand.incrementAndGet()
            try {
                val fail = previewVoiceNow(voiceId, t, my)
                if (fail != null && my == previewGen.get()) {
                    resumeAfterPreview(my, inheritPreviewPause(my))
                    PlaybackLink.emitResult(CommandResult("preview:" + System.currentTimeMillis(), CommandStatus.FAILED, fail))
                }
            } finally { onDemand.decrementAndGet(); if (my == previewGen.get()) previewing.set(false) }
        }
        return CommandStatus.QUEUED to ""
    }

    /** [previewVoice] 的主体，在独立协程里跑：返回 null 表示已经出声，否则是给用户看的失败原因（被新的试听顶掉也返回 null，不报错） */
    private suspend fun previewVoiceNow(voiceId: String, t: String, my: Long): String? {
        // 按音色所属引擎合成，不再「静默换成当前引擎的第一个音色」
        val cloud = voiceId.startsWith(CloudTtsEngine.VOICE_ID_PREFIX)
        // 设置里固定了本地引擎（Suxin-Light / Matcha-Baker / MOSS）时，别的音色播不了：主音色试听听到的就该是它会播的那条固定音色；
        // MOSS 有 18 个内置音色，试听本身是 MOSS 音色就照播，不是才退到默认音色
        val wantId = if (!cloud) FixedLocalEngines.spec(settings.ttsEngine)?.let { s -> if (s.isVoice(voiceId)) voiceId else s.defaultVoiceId } ?: voiceId else voiceId
        val profileEngine = withContext(Dispatchers.IO) { db.voiceProfileDao().byId(wantId)?.engineId }
        val eng = when { cloud -> cloudEngine(); profileEngine == SuxinLightTtsEngine.ID -> suxinEngine(); profileEngine == MatchaTtsEngine.ID -> matchaEngine(); profileEngine == MossTtsEngine.ID -> mossEngine(); else -> zipEngine() }
            ?: return "所选音色对应的声音引擎还没准备好"
        // 先有引擎再查音色：新导入的本地音色靠引擎拉起时同步进 voice_profiles
        if (com.yousheng.live.core.data.isLegacyVoiceId(voiceId)) return "这个音色来自已停用的引擎，用不了了，请换一个音色"
        val v = withContext(Dispatchers.IO) { db.voiceProfileDao().byId(wantId) } ?: run { Log.e(TAG, "试听失败：音色不存在 " + wantId); return "音色不存在：" + wantId }
        if (eng is ZipVoiceTtsEngine) withContext(Dispatchers.IO) { ZipVoiceTtsEngine.voiceProblem(applicationContext, v.id) }?.let { why ->   // 音色参考文本检查要读盘
            Log.e(TAG, "试听失败：" + why + " " + v.id)
            return "「" + v.displayName + "」" + why + "，本地引擎用不了：到音色管理点「编辑」改成中文参考文本"
        }
        if (my != previewGen.get()) return null   // 加载模型这几秒里用户又点了一次：这一次作废
        // cacheDir 首次访问会查目录并建目录：放 IO 线程
        val out = withContext(Dispatchers.IO) { File(File(cacheDir, "preview").apply { mkdirs() }, "voice_" + v.id.replace('/', '_') + ".wav") }
        // 试听必须忠实于用户点的那个音色：家族不符（如云端音色 + 本地未就绪时退到本地）不换声，直接说明
        rescanZipVoices(eng)
        val pv0 = if (sameFamily(v, eng)) voiceFor(v, eng) else v
        val pv = eng.listVoices().firstOrNull { it.id == pv0.id }?.let { fv -> pv0.copy(speakerId = fv.speakerId) } ?: pv0
        val pp = partParams(v)
        var err = "试听合成失败，请看运行诊断日志"
        // 试听合成同样计入在途（previewing / onDemand 在调用方置位）：空闲释放 / 线程步数重载都按 onDemand 判定，不计入会在生成中 free 原生模型（复审修复）
        preemptBackgroundForPreview()
        previewEng = eng
        val ptext = spoken(t, settings, eng.id)
        val pchars = ZipVoicePrep.readableCount(ptext)
        val pscale = settings.pauseScale / 100f
        var r: com.yousheng.live.engine.tts.SynthesisResult? = null
        try {
            // 时长兜底与正式合成同一口径（A1，2026-12-24）：超长重抽一次，仍异常直接报错，不把续说的半截话放给用户听
            var attempt = 0
            while (true) {
                val one = eng.synthesize(ptext, TtsParams(pv.speakerId, 1f, emotion = pp.first, instruction = pp.second, pauseScale = pscale, attempt = attempt), out)
                val problem = TtsSanity.problem(one.durationMs, pchars)
                if (problem == null) { r = one; break }
                if (attempt++ == 0 && my == previewGen.get()) {
                    log("PREVIEW", "输出时长异常，重抽一次", mapOf("voice" to v.id, "engine" to eng.id, "chars" to pchars, "durationMs" to one.durationMs, "problem" to problem, "capMs" to TtsSanity.maxDurationMs(pchars), "floorMs" to TtsSanity.minDurationMs(pchars)))
                    continue
                }
                throw com.yousheng.live.engine.tts.TtsException(problem)
            }
        }
        catch (e: com.yousheng.live.engine.tts.TtsException) { Log.e(TAG, "试听合成失败: " + e); err = e.message ?: err; null }
        catch (e: Exception) { Log.e(TAG, "试听合成失败: " + e); null }
        finally { if (previewEng === eng) previewEng = null }
        if (my != previewGen.get()) return null   // 被新的试听顶掉：不出声也不报错
        if (r == null) return err
        engineFaults.recordSuccess(eng.id)
        // 合成好了才暂停播讲（此前先暂停再去排本地引擎的队，慢机上直播要白等一整条素材的合成）
        val resumeAfter = pauseForPreview(my)
        previewPlayer?.release()
        previewPlayer = ExoPlayer.Builder(applicationContext).build().also { ep ->
            ep.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            ep.setMediaItem(MediaItem.fromUri(Uri.fromFile(out)))
            ep.playbackParameters = PlaybackParameters(pv.speed.coerceIn(0.7f, 1.4f))
            ep.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) { ep.release(); if (previewPlayer === ep) previewPlayer = null; resumeAfterPreview(my, resumeAfter) }
                }
                override fun onPlayerError(error: PlaybackException) {
                    Log.e(TAG, "试听播放失败", error); ep.release(); if (previewPlayer === ep) previewPlayer = null; resumeAfterPreview(my, resumeAfter)
                }
            })
            ep.prepare(); ep.play()
        }
        log("PREVIEW", "音色试听", mapOf("voice" to v.id, "engine" to eng.id, "chars" to t.length, "rtf" to "%.2f".format(r.rtf), "pausedPlayback" to resumeAfter))
        val substituted = if (pv.id != v.id) "（" + v.displayName + " 在当前引擎不可用，用 " + pv.displayName + " 代替）" else ""
        PlaybackLink.emitResult(CommandResult("preview:" + System.currentTimeMillis(), CommandStatus.APPLIED, "正在用「" + pv.displayName + "」" + substituted + "试听（" + t.length + " 字）" + (if (resumeAfter) "，播讲已暂停，试听完自动继续" else "")))
        return null
    }

        /** 预合成：所选素材排进后台队列逐条合成进缓存（已有当前音色缓存的跳过）；不进队列、不打断播讲，只提前占住前台服务 */
        override suspend fun preSynthesize(ids: List<String>, force: Boolean): Pair<CommandStatus, String> {
            val want = ids.distinct().take(60)
            val targets = want.mapNotNull { withContext(Dispatchers.IO) { db.materialDao().byId(it) } }.filter { it.deletedAt == null }
            if (targets.isEmpty()) return CommandStatus.FAILED to "素材不存在或已删除"
            // 重新合成：先清掉这些素材的全部音色缓存，预合成循环里 findCached 自然为空（用户 12-22：换音色/修多音字后要能重来）
            if (force) withContext(Dispatchers.IO) {
    // 文件与行一起删（此前只删行：换了引擎 / 第二音色重合成会写出另一个文件名，旧 wav 成了谁也不认的孤儿，复审 M4）
    targets.forEach { t -> db.audioCacheDao().byMaterial(t.id).forEach { c -> runCatching { File(c.path).delete() } }; db.audioCacheDao().deleteByMaterial(t.id) }
}
            preSynthQueue.addAll(targets.map { it.id })
            preSynthTotal = preSynthQueue.size
            if (preSynthJob?.isActive != true) startPreSynth()
            promoteForeground()
            val cap = if (ids.size > 60) "（一次最多 60 条，已取前 60 条）" else ""
            return CommandStatus.QUEUED to (if (force) "正在重新合成：" + targets.size + " 条" else "已加入预合成：" + targets.size + " 条") + cap + "，完成后提示"
        }

        /** 点播：没有会话先按当前方案开场（开场会把正常队列排好），再把所选素材插到最前面立即播；有会话直接打断当前条插播 */
        override suspend fun playMaterials(materialIds: List<String>): Pair<CommandStatus, String> {
            val want = materialIds.distinct().take(60)
            val fetched = want.map { id -> withContext(Dispatchers.IO) { db.materialDao().byId(id) } }.filterNotNull()
            val sel = filterPlayableTargets(want, fetched)
            val targets = sel.items
            if (targets.isEmpty()) {
                return CommandStatus.FAILED to if (sel.reviewRejected > 0) "选中的素材还未审核通过（或已驳回）：请先在素材页审核通过再排进直播；只想听效果可用「试听」" else "素材不存在或已删除"
            }
            val notes = mutableListOf<String>()
            if (sel.reviewRejected > 0) notes += "${sel.reviewRejected} 条未审核/已驳回未播（可在素材页审核）"
            if (sel.missingOrDeleted > 0) notes += "${sel.missingOrDeleted} 条已删除或不存在"
            val tail = if (notes.isEmpty()) "" else "（" + notes.joinToString("；") + "）"
            promoteForeground()
            if (session == null || phase == SessionState.STOPPED) {
                restored.await()
                // 待命时点播：插播随会话一起登记（insertItemsWithIds 对 targets 中非删条目全量入队），开场第一条就是点播的素材
                startSession(null, playFirst = targets.map { it.id })
                if (session == null) return CommandStatus.FAILED to "还没有节目方案：先放一个示例方案或到 AI 创作室建一个"
                val n = targets.size
                log("PLAY", "点播", mapOf("count" to n, "ids" to targets.take(5).joinToString(",") { it.title }))
                return CommandStatus.APPLIED to "正在播放：$n 条$tail"
            }
            val n = insertItems(targets.map { it.id }, now = true)
            if (n <= 0) return CommandStatus.FAILED to "现在无法插入队列：会话未在播讲"
            log("PLAY", "点播", mapOf("count" to n, "ids" to targets.take(5).joinToString(",") { it.title }))
            return CommandStatus.APPLIED to "正在播放：$n 条$tail"
        }

        /** 素材试听：合成（走缓存）后用试听播放器放，不进直播队列、不计播放次数；合成好了才暂停播讲、试完自动继续（期间用户自己暂停 / 接管 / 停止的不恢复） */
        override suspend fun previewMaterial(materialId: String): Pair<CommandStatus, String> {
        // materialId 可用逗号分隔多条（素材库「随机抽取 N 条试听」），按顺序连播
        val mats = materialId.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .mapNotNull { withContext(Dispatchers.IO) { db.materialDao().byId(it) } }
        if (mats.isEmpty()) return CommandStatus.FAILED to "素材不存在或已删除"
        // 试听只合成开头（≤110 字、句末截断），否则一条 300 多字的解读稿要等几分钟才有声音
        val targets = mats.map { it.previewTarget() }
        val my = previewGen.incrementAndGet()
        cancelCloudPreviewPlayback(restoreSpeech = false)
        PlaybackLink.publishCloudPreview(CloudPreviewState.Idle)
        previewEng?.cancel()   // 连点两次：上一次还在合成的那路作废
        // 合成放到独立协程：不占着指令互斥锁（否则试听期间「暂停」等指令要等合成完才执行）
        scope.launch {
            // 合成线程用 onDemand 判定「这次合成是用户在等的」：试听同样置位，否则加载完引擎就被当成没人要而中止；补货也会因此让路
            previewing.set(true); onDemand.incrementAndGet()
            val pairs = try {
                runCatching {
                    targets.mapNotNull { t ->
                        // 同一条的开头别的试听正在合成：等它写完缓存直接用
                        while (t.id in synthesizing) delay(200)
                        // 有会话音色时先查缓存（试听副本也进缓存）：反复试听同一条不再各合成一遍；登记进 synthesizing，后台不会与它重复合成
                        (voice?.let { findCached(t) } ?: run {
                            preemptBackgroundForPreview()
                            synthesizing += t.id
                            try { synthesizeMaterial(t) } finally { synthesizing -= t.id }
                        })?.let { t to it }
                    }
                }.getOrNull()
            } finally { onDemand.decrementAndGet(); if (my == previewGen.get()) previewing.set(false) }
            if (my != previewGen.get()) return@launch   // 被新的试听顶掉
            if (pairs.isNullOrEmpty()) {
                // 没走到出声：若接手了上一代试听按下的暂停，要替它恢复，播讲不能停在「已暂停」
                resumeAfterPreview(my, inheritPreviewPause(my))
                PlaybackLink.emitResult(CommandResult("preview:" + System.currentTimeMillis(), CommandStatus.FAILED, "试听失败：" + (lastSynthError?.takeIf { it != PREEMPTED } ?: "合成失败，请看运行诊断日志")))
                return@launch
            }
            val m = pairs.first().first; val audio = pairs.first().second; val audios = pairs.map { it.second }
            // 合成好了才暂停播讲，直播不用为试听的合成时间留白
            val resumeAfter = pauseForPreview(my)
            previewPlayer?.release()
            previewPlayer = ExoPlayer.Builder(applicationContext).build().also { ep ->
                ep.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
                ep.setMediaItems(audios.map { MediaItem.fromUri(Uri.fromFile(File(it.path))) })
                ep.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED) { ep.release(); if (previewPlayer === ep) previewPlayer = null; resumeAfterPreview(my, resumeAfter) }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        Log.e(TAG, "素材试听播放失败", error); ep.release(); if (previewPlayer === ep) previewPlayer = null; resumeAfterPreview(my, resumeAfter)
                    }
                })
                ep.prepare(); ep.play()
            }
            log("PREVIEW", "素材试听", mapOf("material" to m.id, "count" to pairs.size, "durationMs" to audios.sumOf { it.durationMs }, "pausedPlayback" to resumeAfter))
            val who = if (pairs.size == 1) "「" + m.title + "」的开头（" + (audio.durationMs / 1000) + " 秒）" else pairs.size.toString() + " 条的开头（" + pairs.joinToString("、") { it.first.title } + "）"
            PlaybackLink.emitResult(CommandResult("preview:" + System.currentTimeMillis(), CommandStatus.APPLIED, "正在试听 " + who + (if (resumeAfter) "，播讲已暂停，试听完自动继续" else "")))
        }
        return CommandStatus.QUEUED to ""
    }

        override fun setAiRatio(value: Float): Boolean {
            val v = value.coerceIn(0f, 1f)
            aiRatioPending = v
            scope.launch {
                AppGraph.settings.setAiRatio(v)
                delay(150)
                aiRatioPending?.takeIf { kotlin.math.abs(it - v) < 0.0001f }?.let { aiRatioPending = null }
            }
            return true
        }
        override suspend fun setFavorite(id: String, fav: Boolean): Boolean {
            withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: return false
            withContext(Dispatchers.IO) { AppGraph.materials.setFavorite(id, fav, session?.id) }
            val favIds = withContext(Dispatchers.IO) { db.materialDao().favoriteIds().toSet() }
            pool = pool.copy(byCategory = pool.byCategory.mapValues { (_, l) -> l.map { if (it.id == id) it.copy(favorite = fav) else it } }, favoriteIds = favIds)
            publish()
            return true
        }

        override suspend fun excludeForSession(materialId: String): Boolean {
            withContext(Dispatchers.IO) { db.materialDao().byId(materialId) } ?: return false
            synchronized(sessionExcludedIds) { sessionExcludedIds += materialId }
            schedule = schedule.copy(playedThisSession = schedule.playedThisSession + materialId)
            val qids: List<String>
            synchronized(pendingInserts) {
                qids = pendingInserts.filter { it.materialId == materialId }.map { it.id }
                pendingInserts.removeAll { it.materialId == materialId }
            }
            if (qids.isNotEmpty()) withContext(Dispatchers.IO) { qids.forEach { db.queueDao().skipIfPending(it) } }
            pool = pool.excludingSession(setOf(materialId))
            if (currentItem?.materialId == materialId) finishItem(skipped = true, note = "本场不再播放", reason = SkipReason.SESSION_SKIP)
            publish()
            return true
        }

        override suspend fun restoreSessionMaterial(materialId: String): Boolean {
            val excl = synchronized(sessionExcludedIds) { sessionExcludedIds -= materialId; sessionExcludedIds.toSet() }
            pool = loadPool(segments).excludingSession(excl)
            publish()
            return true
        }

        override fun scheduleCategoryIds(): Set<String> = segments.filter { it.kind == SegmentKind.SPEECH }.map { it.categoryId }.toSet()

        override suspend fun blockMaterial(id: String): Boolean {
            val mat = withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: return false
            // 走仓库：同时写屏蔽表并同步 FTS（审计 D3）
            withContext(Dispatchers.IO) { AppGraph.materials.block(id, "直播中屏蔽") }
            pool = pool.copy(byCategory = pool.byCategory.mapValues { (_, l) -> l.filter { it.id != id } })
            schedule = schedule.copy(playedThisSession = schedule.playedThisSession + id)
            logEvent(PlayEventType.BLOCK, id, note = "屏蔽 " + mat.title)
            if (currentItem?.materialId == id) finishItem(skipped = true, note = "已屏蔽", reason = SkipReason.BLOCKED)
            publish()
            return true
        }

        override suspend fun unblockMaterial(id: String): Boolean {
            withContext(Dispatchers.IO) { AppGraph.materials.unblock(id) }
            pool = loadPool(segments)
            log("MATERIAL", "解除屏蔽", mapOf("id" to id))
            publish()
            return true
        }
    }

    // ------------------------------------------------------------------ Media3 回调

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED && !placeholder && currentItem?.kind == SegmentKind.SPEECH) {
                scope.launch { finishItem(skipped = false) }
            }
        }

        /** 失去音频焦点 / 拔出耳机时 ExoPlayer 自己会暂停，但播放服务的 phase 还是 PLAYING：这里同步成「已暂停」，底乐也要停，恢复走 resume()（审计 A1/A2） */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) return
            val why = when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "拔出耳机"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "失去音频焦点"
                else -> return
            }
            scope.launch { onExternalPause(why) }
        }

        /**
         * 来电这类「短暂丢失」在 ExoPlayer 1.11 里不改 playWhenReady，只挂 TRANSIENT_AUDIO_FOCUS_LOSS 抑制原因、焦点回来自己恢复：
         * onPlayWhenReadyChanged 根本不回调。状态机必须在这里同步成「已暂停」并停底乐，否则通话里底乐继续响、首页仍显示直播中（第二十三轮模拟器来电实测）。
         */
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
                pausedByTransientFocus = true
                scope.launch { onExternalPause("来电等短暂打断") }
            } else if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && pausedByTransientFocus) {
                // 焦点还回来了：条目在播时 ExoPlayer 自己恢复、onIsPlayingChanged 会走 resume()；只听音乐 / 留白期间 speech 不出声，这里补一次
                pausedByTransientFocus = false
                scope.launch { if (phase == SessionState.PAUSED) control.resume() }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // 按住说话期间（PTT）不该出声：系统播放键/其他控制器把 speech 拉起来也立刻按停
            if (isPlaying && pttHold) { speech.pause(); return }
            if (isPlaying && (phase == SessionState.PAUSED || phase == SessionState.TAKEOVER)) {
                // 通知栏 / 耳机播放键：走 resume()，底乐压回、RESUME 事件与进度条才会跟上
                scope.launch { control.resume() }
                return
            }
            publish()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "播放错误 " + error.errorCodeName + ": " + error.message)
            scope.launch {
                if (currentItem == null || session == null) return@launch
                // 底乐段 / 留白段的音频文件也可能坏：任何条目出错都结束掉，交给调度器往下走（审计 B5）
                finishItem(skipped = true, note = "播放错误 " + error.errorCodeName, reason = SkipReason.PLAY_ERROR)
            }
        }
    }

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            Log.i(TAG, "onConnect pkg=${controller.packageName} notif=${session.isMediaNotificationController(controller)} uid=${controller.uid}")
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            NOTIF_COMMANDS.forEach { commands.add(SessionCommand(it, Bundle.EMPTY)) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands.build())
                .build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            Log.i(TAG, "onPostConnect pkg=${controller.packageName} notif=${session.isMediaNotificationController(controller)}")
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            Log.i(TAG, "onDisconnected pkg=${controller.packageName} notif=${session.isMediaNotificationController(controller)}")
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            val cmd = when (customCommand.customAction) {
                NOTIF_NEXT -> Command.of(CommandAction.SKIP_ITEM, CommandSource.NOTIFICATION)
                NOTIF_FAV -> Command.of(CommandAction.FAVORITE_CURRENT, CommandSource.NOTIFICATION, "value" to (!(materialById(currentItem?.materialId)?.favorite == true)).toString())   // 再点一次 = 取消收藏
                NOTIF_TAKEOVER -> Command.of(CommandAction.HUMAN_TAKEOVER, CommandSource.NOTIFICATION)
                NOTIF_MUSIC -> Command.of(CommandAction.MUSIC_ONLY, CommandSource.NOTIFICATION, "minutes" to "5")
                else -> null
            }
            // 通知栏/锁屏场景看不到首页与浮窗，失败回执必须就地 Toast（例如待命态点「接管」）
            cmd?.let { c -> scope.launch {
                val res = dispatcher.dispatch(c)
                PlaybackLink.emitResult(res)
                if (res != null && res.status == CommandStatus.FAILED) withContext(Dispatchers.Main) { Toast.makeText(applicationContext, res.message, Toast.LENGTH_SHORT).show() }
            } }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /** 通知栏收藏按钮随当前条目收藏态切换：已收藏显示「取消收藏」，再点一次 = 取消（走查第三轮） */
    private fun notificationButtons(fav: Boolean): List<CommandButton> = listOf(
        CommandButton.Builder(CommandButton.ICON_NEXT).setDisplayName("下一条").setSessionCommand(SessionCommand(NOTIF_NEXT, Bundle.EMPTY)).build(),
        CommandButton.Builder(if (fav) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED).setDisplayName(if (fav) "取消收藏" else "收藏").setSessionCommand(SessionCommand(NOTIF_FAV, Bundle.EMPTY)).build(),
        CommandButton.Builder(CommandButton.ICON_STOP).setDisplayName("接管").setSessionCommand(SessionCommand(NOTIF_TAKEOVER, Bundle.EMPTY)).build(),
        CommandButton.Builder(CommandButton.ICON_RADIO).setDisplayName("只听音乐").setSessionCommand(SessionCommand(NOTIF_MUSIC, Bundle.EMPTY)).build(),
    )

    // ------------------------------------------------------------------ 状态与日志

    private suspend fun logEvent(type: PlayEventType, materialId: String?, positionMs: Long = 0, note: String? = null) {
        val sess = session ?: return
        withContext(Dispatchers.IO) { db.playEventDao().insert(PlayEvent(0, sess.id, materialId, type, System.currentTimeMillis(), positionMs, note)) }
    }

    private fun musicTitle(): String = bedMusic().mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() && it != "只听音乐" } ?: "纯音乐"

    private fun materialById(id: String?): Material? = id?.let { materialCache[it] ?: pool.find(it) }

    private fun publish() {
        refreshModelFilesIfStale()   // 模型文件快照过期就在 IO 线程重读（有变化会再 publish 一次）；这里自己不读盘
        val sess = session
        val item = currentItem
        val seg = segments.getOrNull(schedule.segmentIndex)
        val mat = materialById(item?.materialId)
        val isSpeech = item?.kind == SegmentKind.SPEECH
        // 「接下来」：真实待播插播排前面（可移除）+ 调度器内存预告补齐 5 条（只读预告，不提供假移除按钮）；不查库、不动调度状态
        val upcomingList = if (sess != null && phase != SessionState.IDLE && phase != SessionState.STOPPED) {
            val insSnapshot = synchronized(pendingInserts) { pendingInserts.toList() }
            val need = (5 - insSnapshot.size).coerceAtLeast(0)
            val calU = java.util.Calendar.getInstance()
            val minuteU = calU.get(java.util.Calendar.HOUR_OF_DAY) * 60 + calU.get(java.util.Calendar.MINUTE)
            val ids = if (need > 0) runCatching {
                scheduler.lookahead(schedule, pool, System.currentTimeMillis(), sess.id, (item?.position ?: 0) + 1, minuteU, need, 24, item)
            }.getOrDefault(emptyList()) else emptyList()
            QueueProjection.buildUpcoming(
                insSnapshot, ids,
                titleOf = { mid -> materialById(mid)?.title },
                categoryOf = { mid -> materialById(mid)?.categoryId?.let { cid -> categoryNames[cid] ?: cid } },
                readyIds = pool.readyAudio,
                durationOf = { mid -> materialById(mid)?.durationMs },
            )
        } else emptyList()
        PlaybackLink.publish(
            PlaybackSnapshot(
                phase = phase, planId = plan?.id.orEmpty(), planName = plan?.name.orEmpty(), planRevision = plan?.revision ?: 0,
                segmentName = seg?.let { categoryNames[it.categoryId] ?: it.categoryId }.orEmpty(),
                segmentIndex = schedule.segmentIndex, segmentCount = segments.size,
                title = when {
                    item == null && phase != SessionState.MUSIC_ONLY -> plan?.name.orEmpty()
                    item?.kind == SegmentKind.MUSIC -> musicTitle()
                    isSpeech -> mat?.title?.takeIf { it.isNotBlank() } ?: plan?.name.orEmpty()
                    else -> "留白"
                },
                subtitle = when {
                    isSpeech && mat != null -> listOfNotNull(mat.author?.takeIf { it.isNotBlank() && !it.equals("AI", ignoreCase = true) }, categoryNames[mat.categoryId]).joinToString(" · ")
                    item?.kind == SegmentKind.MUSIC -> if (phase == SessionState.MUSIC_ONLY) "只听音乐" else "音乐时间"
                    item?.kind == SegmentKind.SILENCE -> "安静留白"
                    else -> ""
                },
                positionMs = if (isSpeech && !placeholder) speech.currentPosition.coerceAtLeast(0L) else nonSpeechAccumMs.coerceAtLeast(0L),
                durationMs = if (isSpeech) (item?.durationMs ?: 0L) else (item?.plannedMs ?: 0L),
                voiceId = voice?.id.orEmpty(), voiceName = voice?.displayName.orEmpty(),
                voiceVolume = settings.voiceVolume, musicVolume = settings.musicVolume, autogen = settings.autogen,
                engineReady = cloudCfg?.isConfigured == true || (modelFiles?.get(ZipVoiceTtsEngine.ID)?.ready == true),   // 云端已配置或本地模型就位（读缓存，不碰磁盘）
                stockReadyMin = 0, stockTargetMin = STOCK_TARGET_MINUTES,
                sessionId = sess?.id, itemId = item?.id, materialId = item?.materialId,
                favorite = mat?.favorite == true,
                status = statusText,
                refreshStatus = refreshStatusText,
                refreshBusy = refreshing(),
                stage = stageNow,
                itemKind = item?.kind,
                upcoming = upcomingList,
            )
        )
        // Media3 只在自身判定需要时刷新媒体通知；在这里主动触发一次，保证通知标题/按钮与实际条目一致。
        // onUpdateNotificationAsync 的失败（例如通知构建异常）会被 Media3 静默吞掉，必须自己记录，否则永远不知道为什么没有通知。
        // publish() 由 500ms 定时器驱动，通知只在真正变化的字段上刷新，否则系统会限流（enqueue rate 过高直接丢弃）。
        val favNow = mat?.favorite == true
        if (favNow != lastNotifFavorite) { lastNotifFavorite = favNow; runCatching { mediaSession?.setCustomLayout(notificationButtons(favNow)) } }
        val notifKey = listOf(phase, speech.isPlaying, speech.playbackState, currentItem?.id, statusText, session?.planId).joinToString("|")
        if (notifKey == lastNotifKey) return
        lastNotifKey = notifKey
        mediaSession?.let { s ->
            runCatching {
                Futures.addCallback(
                    onUpdateNotificationAsync(s, false),
                    object : FutureCallback<Void?> {
                        override fun onSuccess(result: Void?) {}
                        override fun onFailure(t: Throwable) { Log.e(TAG, "媒体通知更新失败 state=${speech.playbackState} items=${speech.mediaItemCount}", t) }
                    },
                    MoreExecutors.directExecutor(),
                )
            }.onFailure { Log.e(TAG, "媒体通知触发失败", it) }
        }
    }

    private fun log(tag: String, msg: String, args: Map<String, Any?> = emptyMap()) {
        com.yousheng.live.core.data.RunLog.add(tag, msg, args)
    }

    companion object {
        private const val TAG = "YS/Service"
        /** lastSynthError 的前缀：所有引擎都读不出这条内容（播放入口据此直接跳过，不垫场） */
        private const val CONTENT_PREFIX = "内容读不出来："
        const val ACTION_START = "com.yousheng.live.action.START"
    private const val FOREGROUND_ID = 1001
    private const val FOREGROUND_CHANNEL = "playback_prepare"
        const val ACTION_STOP = "com.yousheng.live.action.STOP"
        const val EXTRA_PLAN_ID = "planId"
        const val ACTION_PREPARE = "com.yousheng.live.action.PREPARE"
        const val STOCK_TARGET_MINUTES = 30
        /** 方案可播内容耗尽时每轮底乐垫场的分钟数与最多轮数（补货循环按库存目标工作，云端一条稿子 1–2 分钟就能到） */
        const val EXHAUSTED_WAIT_MIN = 2
        const val MAX_EXHAUSTED_WAITS = 5
        /** 本地合成过热保护阈值（用户反馈「机身不热却停补货」）：off 不拦 / relaxed ≥ 4 CRITICAL（默认）/ standard ≥ 3 SEVERE；只拦本地引擎 */
        fun pauseStatus(guard: String): Int = when (guard) { "off" -> 99; "standard" -> 3; else -> 4 }
        const val REPLENISH_INTERVAL_MS = 20_000L
        const val REPLENISH_BACKOFF_MS = 3 * 60_000L
        const val REPLENISH_BACKOFF_LIMIT_MS = 30 * 60_000L
        const val ENGINE_IDLE_RELEASE_MS = 10 * 60_000L
        const val CLOUD_COOLDOWN_MS = 45_000L   // 短于最短垫场（1 分钟），垫场结束即可重试
        const val ZIP_COOLDOWN_MS = 45_000L
        /** 模型文件就绪快照的有效期：下载 / 导入完成后主线程最迟这么久看到新状态（读盘始终在 IO 线程） */
        const val MODEL_FILES_TTL_MS = 5_000L
        /** 云端 TTS 多段合成的并发请求数（服务商 RPM 1000，3 路足够且不抢带宽） */
        const val CLOUD_SYNTH_CONCURRENCY = 3
        private const val NOTIF_NEXT = "yousheng.NEXT"
        private const val NOTIF_FAV = "yousheng.FAVORITE"
        private const val NOTIF_TAKEOVER = "yousheng.TAKEOVER"
        private const val NOTIF_MUSIC = "yousheng.MUSIC_ONLY"
        private val NOTIF_COMMANDS = listOf(NOTIF_NEXT, NOTIF_FAV, NOTIF_TAKEOVER, NOTIF_MUSIC)
    }
}