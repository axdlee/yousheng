package com.yousheng.live.feature.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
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
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.PcmDecoder
import com.yousheng.live.engine.tts.PolyphoneFixer
import com.yousheng.live.engine.tts.SoundScriptRenderer
import com.yousheng.live.engine.tts.SuxinLightTtsEngine
import com.yousheng.live.engine.tts.SpeechPart
import com.yousheng.live.engine.tts.TtsCapabilities
import com.yousheng.live.engine.tts.TtsEngine
import com.yousheng.live.engine.tts.TtsParams
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.probe.audio.WavIo
import com.yousheng.live.probe.device.SystemMonitor
import com.yousheng.live.probe.model.ModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
 * 播放与生成解耦：当前条按需合成，后台按库存目标补货；温控到 MODERATE 即暂停补货。
 */
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val db get() = AppGraph.db
    private val monitor by lazy { SystemMonitor(this) }
    private val scheduler = ProgramScheduler(idGen = { UUID.randomUUID().toString() })
    private val inventory = InventoryManager(targetMinutes = STOCK_TARGET_MINUTES)

    private lateinit var speech: ExoPlayer
    private lateinit var music: ExoPlayer
    private var mediaSession: MediaSession? = null
    private lateinit var dispatcher: CommandDispatcher

    private var settings: Settings = Settings()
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
    private var currentItem: QueueItem? = null
    /** 临时插播队列：下一条播完（或 now=true 立即）后优先播出，不进入方案。 */
    private val pendingInserts = ArrayDeque<QueueItem>()
    private var placeholder = false   // speech 当前播的是「准备中」静音占位
    private var statusText = ""
    @Volatile private var stageNow: String = com.yousheng.live.core.model.StageRules.DEFAULT_KEY
    @Volatile private var stageLoaded = false
    private var tickerJob: Job? = null
    private var phaseTimer: Job? = null
    private var replenishJob: Job? = null
    private var advanceJob: Job? = null
    private val advanceMutex = Mutex()

    private var engine: TtsEngine? = null
    /** 本地与云端引擎各自一个实例：补货与按需合成可能同时用不同引擎，不能互相释放 */
    private var zipInst: ZipVoiceTtsEngine? = null
    private var suxinInst: SuxinLightTtsEngine? = null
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
    private val previewing = AtomicBoolean(false)   // 试听合成进行中：不算播讲的按需合成，换音色不该取消它
    /** 合成代次：按需合成开始/换音色/停止时 +1，旧合成任务据此识别「被抢占」而不是故障 */
    private val synthGen = java.util.concurrent.atomic.AtomicInteger(0)
    /** 补货循环正在合成的素材 id：按需播放撞上时等它合成完，而不是取消掉几十秒的云端请求重来 */
    private val synthesizing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val PREEMPTED = "合成被抢占"
    private var lastNotifKey = ""
    /** 焕新产物首批音频就绪后，在下一条边界重载素材池（原子切换）。 */
    @Volatile private var poolDirty = false
    /** 按住说话期间为 true：合成循环在条目边界前等待，不起新的 TTS 任务。 */
    @Volatile private var pttHold = false
    private var itemStartedAt = 0L   // 当前条目实际开始时间，用于计算音乐/留白段被跳过时的真实时长
    private var itemAudioMs = 0L     // 当前语音条目缓存音频的真实时长（播完统计用它，不用估算的 durationMs）
    private var musicVolumeBeforePtt: Float? = null
    private var refreshJob: Job? = null
    private var lastSynthAt = 0L
    private var engineFailLogged = false

    private val audioDir by lazy { File(filesDir, "audio").apply { mkdirs() } }
    private val silenceFile by lazy {
        File(filesDir, "silence_60s_8k.wav").apply {
            if (!exists() || length() < 1_000) WavIo.write(this, ShortArray(60 * 8000), 8000)
        }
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
        val changed = bedMusicItem?.localConfiguration?.uri?.toString() != asset.path
        bedMusicItem = MediaItem.Builder().setUri(asset.path).setMediaMetadata(MediaMetadata.Builder().setTitle(asset.title).setArtist("有声小筑").setArtworkUri(mediaArtUri).build()).build()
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
        mediaSession = MediaSession.Builder(this, speech)
            .setId("playback")   // 同进程还有探针会话：Media3 1.11 要求会话 ID 唯一，空 ID 第二个会话会直接崩溃
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(sessionCallback)
            .setCustomLayout(notificationButtons())
            .build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).setChannelName(R.string.notif_channel_playback).build())
        // Media3 只管理已 addSession 的会话：不加的话媒体通知永远不会替换自建的「正在准备播讲」通知（真机 2026-12-19 09:40 实测）
        mediaSession?.let { addSession(it) }
        // 多音字规则升级（ADR 0017）：旧缓存是按旧读法合成的，整体作废、按新规则重合成；这是用户听到「改了规则还是旧读法」的根因
        scope.launch {
            val cur = com.yousheng.live.core.data.AppGraph.settings.settings.first()
            // 缓存规则版本 = 读法版本 × 100 + 音频后处理版本（ADR 0018：响度/去毛刺改了也要重合成）
            val rule = com.yousheng.live.engine.tts.PolyphoneFixer.VERSION * 100 + com.yousheng.live.engine.tts.AudioPost.VERSION
            if (cur.pronVersion != rule) {
                val old = db.audioCacheDao().all()
                old.forEach { c -> runCatching { File(c.path).delete() } }
                db.audioCacheDao().clear()
                com.yousheng.live.core.data.AppGraph.settings.setPronVersion(rule)
                log("CACHE", "音频规则升级到 v$rule（读法 v${com.yousheng.live.engine.tts.PolyphoneFixer.VERSION} + 后处理 v${com.yousheng.live.engine.tts.AudioPost.VERSION}）", mapOf("作废缓存" to old.size))
                statusText = "音频规则已更新，正在重新合成音频"; publish()
            }
            // 自定义读法规则 / 内置开关变了（首启盘查 ⑨）：缓存是按旧规则合成的，同样作废；签名落盘，服务重启不会重复清
            if (cur.polySig != polySigOf(cur)) {
                invalidateAudioCache("读法规则已改")
                com.yousheng.live.core.data.AppGraph.settings.setPolySig(polySigOf(cur))
            }
        }
        dispatcher = CommandDispatcher(control)
        PlaybackLink.attach(dispatcher)
        scope.launch {
            AppGraph.settings.settings.collectLatest { s ->
                val prevThreads = settings.zipThreads
                val prevSteps = settings.zipSteps
                val prevSig = polySigOf(settings)
                settings = s
                // 直播阶段：当前 key 不在生效的阶段里（旧版「选材」等手作 key，或阶段被删）就按设置里的上次选择回退
                val liveStages = com.yousheng.live.core.model.StageRules.of(s.profile)
                if (!stageLoaded || liveStages.none { it.key == stageNow }) {
                    stageNow = liveStages.firstOrNull { it.key == s.craftStage }?.key ?: liveStages.firstOrNull()?.key ?: com.yousheng.live.core.model.StageRules.DEFAULT_KEY
                    if (!stageLoaded) log("STAGE", "恢复上次直播阶段", mapOf("stage" to stageNow))
                    stageLoaded = true
                }
                if (prevSig != polySigOf(s)) scope.launch { invalidateAudioCache("读法规则已改"); AppGraph.settings.setPolySig(polySigOf(s)) }
                // 线程数或步数改了都要重载引擎（构造时固定）
                if (s.zipThreads != prevThreads || s.zipSteps != prevSteps) scope.launch { engineMutex.withLock { if (zipInst != null) { val old = zipInst!!; zipInst = null; if (engine === old) engine = null; old.release(); log("TTS", "本地引擎参数改为 " + s.zipThreads + " 线程 / " + s.zipSteps + " 步，ZipVoice 下次使用时重新加载", emptyMap()) } } }
                cloudCfg = AppGraph.settings.cloudTts.first()
                publish()   // 云端 TTS 配置变化要立刻反映到首页「云端 TTS 已配置/未配置」
                com.yousheng.live.core.model.BroadcasterProfileRuntime.current = s.profile
                applyVolumes()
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

    /** 读法签名：默认状态（内置开、无自定义规则）为空串，与新装机一致，不会误清缓存 */
    private fun polySigOf(s: com.yousheng.live.core.data.Settings): String {
        val rules = s.polyphoneRules.trim()
        return (if (s.polyphoneFix) "" else "off") + if (rules.isEmpty() || rules == "[]") "" else "|" + rules
    }

    /** 作废全部已合成音频（删文件 + 清表），下次播放按当前规则重合成 */
    private suspend fun invalidateAudioCache(reason: String) {
        val old = db.audioCacheDao().all()
        old.forEach { c -> runCatching { File(c.path).delete() } }
        db.audioCacheDao().clear()
        log("CACHE", reason + "，作废音频缓存", mapOf("条数" to old.size))
        if (old.isNotEmpty()) { statusText = "读法规则已更新，正在重新合成音频"; publish() }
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
                // 没指定方案时先等崩溃恢复完成：有未结束会话就续播，而不是新开一场
                if (planId == null) restored.await()
                if (session != null && phase != SessionState.STOPPED) {
                    if (phase != SessionState.PLAYING) control.resume() else Log.i(TAG, "已在播讲中")
                } else startSession(planId)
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
        mediaSession?.release()
        speech.release(); music.release()
        PlaybackLink.detach(dispatcher)
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 会话

    /** 新开场：方案 → 素材池 → 会话 → 第一条。启动后立即让会话播放器出声（占位静音），Media3 据此提升前台，避免 startForegroundService 超时 ANR。 */
    private suspend fun startSession(planId: String?) {
        val s = settings
        val p = withContext(Dispatchers.IO) { (planId ?: s.lastPlanId).let { db.planDao().byId(it) } ?: db.planDao().all().firstOrNull() }
            ?: run {
                // 点灯却没方案：必须给浮窗/首页一个明确回执，不能静默停在「待命」（2026-12-21 模拟器：用户以为播放按钮坏了）
                log("PLAN", "没有可用方案")
                statusText = ""
                publish()
                PlaybackLink.emitResult(CommandResult("", com.yousheng.live.core.model.CommandStatus.FAILED, "还没有节目方案：先在首页放入示例内容，或到 AI 创作室建一个节目"))
                return
            }
        val segs = PlanCodec.decodeSegments(p.segmentsJson)
        plan = p; segments = segs
        pool = loadPool(segs)
        voice = resolveVoice(p.defaultVoiceId ?: s.voiceId)
        refreshReadyAudio()
        prefetchBedMusic()
        val now = System.currentTimeMillis()
        val sess = Session(UUID.randomUUID().toString(), p.id, p.revision, now, state = SessionState.PLAYING)
        session = sess
        withContext(Dispatchers.IO) { db.sessionDao().insert(sess) }
        schedule = ScheduleState.of(p, segs)
        phase = SessionState.PLAYING
        phaseBeforePause = SessionState.PLAYING
        statusText = ""
        log("SESSION", "开始播讲", mapOf("plan" to p.id, "planName" to p.name, "segments" to segs.size, "voice" to voice?.id))
        publish()
        playPlaceholder("正在准备播讲…")
        advance()
    }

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
        session = latest
        withContext(Dispatchers.IO) { db.sessionDao().setState(latest.id, SessionState.PAUSED.name) }
        phase = SessionState.PAUSED
        phaseBeforePause = SessionState.PLAYING
        statusText = "上次播讲已恢复，点击继续"
        currentItem = null
        placeholder = true
        speech.volume = 0f
        speech.setMediaItem(silenceItem("有声小筑", "上次播讲已恢复，点击继续"))
        speech.prepare()
        publish()
        log("SESSION", "恢复会话", mapOf("session" to latest.id, "played" to played.size))
    }

    private suspend fun endSession(state: SessionState = SessionState.STOPPED) {
        val sess = session ?: return
        phaseTimer?.cancel()
        withContext(Dispatchers.IO) {
            db.queueDao().markInterrupted(sess.id)
            db.sessionDao().end(sess.id, System.currentTimeMillis())
        }
        session = null
        currentItem = null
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
        withContext(Dispatchers.IO) { for (c in cats) { val all = db.materialDao().byCategory(c); sketches += all.count { ContentSpec.isSketch(it) && !it.pinned }; by[c] = all.filter { !ContentSpec.isSketch(it) || it.pinned } } }
        // 栏目里只剩简注（刚「放入示例内容」、还没写讲解稿）：一条不播会让点灯直接掉进「只听音乐」，用户以为播放坏了（2026-12-21 模拟器复现）。
        // 这种栏目退一步按原文播，状态行说明是简注；写了讲解稿后正式稿优先、简注自然被挤出去。
        for (c in cats) { val full = withContext(Dispatchers.IO) { db.materialDao().byCategory(c) }; if (by[c].orEmpty().isEmpty() && full.isNotEmpty()) { by[c] = full; sketchFallback += full.size } }
        if (sketches > 0) log("POOL", "简注不播", mapOf("count" to sketches, "放行为空栏目兜底" to sketchFallback))
        categoryNames = categories.associate { it.id to it.name }
        val stats = withContext(Dispatchers.IO) { db.playEventDao().categorySkipStats() }
        val disliked = withContext(Dispatchers.IO) { db.playEventDao().repeatedlySkipped(2).toSet() }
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
            // 带第二音色的稿子只认带当前第二音色的缓存（文件名后缀），否则刚设置第二音色时会先播旧的单音色版本
            db.audioCacheDao().all().filter { it.voiceId == v.id && it.durationMs > 0 && File(it.path).exists() }.filter { c -> pool.find(c.materialId)?.let { duoCurrent(it, c) } ?: true }.map { it.materialId }.toSet()
        }
        if (pool.readyAudio != ids) pool = pool.copy(readyAudio = ids)
    }

    private suspend fun resolveVoice(preferred: String?, hints: List<String> = emptyList(), eng: TtsEngine? = null): VoiceProfile? {
        val all = withContext(Dispatchers.IO) { db.voiceProfileDao().allActive() }
        if (eng == null) return com.yousheng.live.engine.tts.VoicePicker.pick(settings.voiceMode, all, preferred, settings.voiceId, hints)
        // 随机 / AI 搭配只在该引擎家族内选（云端引擎别挑中本地克隆），家族内没人选才退回全量
        val family = com.yousheng.live.engine.tts.VoiceCatalog.familyOf(eng.id)
        val pool = all.filter { com.yousheng.live.engine.tts.VoiceCatalog.familyOf(it.engineId) == family }
        return com.yousheng.live.engine.tts.VoicePicker.pick(settings.voiceMode, pool, preferred, settings.voiceId, hints)
            ?: com.yousheng.live.engine.tts.VoicePicker.pick(settings.voiceMode, all, preferred, settings.voiceId, hints)
    }

    // ------------------------------------------------------------------ 队列推进

    /** 向调度器要下一条并播出；tryLock 串行化，避免「播完」与「跳过」同时触发双推进。 */
    private fun advance() {
        if (!advanceMutex.tryLock()) { Log.w(TAG, "advance 忙，忽略重复推进"); return }
        scope.launch {
            try {
                if (session == null || phase != SessionState.PLAYING) { publish(); return@launch }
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
                // 临时插播优先于调度
                pendingInserts.removeFirstOrNull()?.let { ins ->
                    withContext(Dispatchers.IO) { db.queueDao().upsertAll(listOf(ins)) }
                    log("PLAY", "临时插播", mapOf("material" to ins.materialId))
                    playItem(ins)
                    return@launch
                }
                val cal = Calendar.getInstance()
                val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                val step = scheduler.next(schedule, pool, System.currentTimeMillis(), session!!.id, nextPosition(), minuteOfDay)
                when (step) {
                    is Step.Next -> {
                        schedule = step.state
                        exhaustedWaits = 0
                        withContext(Dispatchers.IO) { db.queueDao().upsertAll(listOf(step.item)) }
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
                            }
                        }
                        // 顶替：现在播的是现成的，被顶替的那条马上在后台合成（循环可能正在睡），下一条调度就能补播
                        step.state.wanted?.let { w ->
                            if (w != step.item.materialId && w !in synthesizing) {
                                val m = pool.find(w)
                                if (m != null && onDemand.compareAndSet(0, 1)) scope.launch {
                                    synthesizing += w
                                    try { log("TTS", "顶替期间后台合成", mapOf("material" to m.title)); synthesizeMaterial(m) }
                                    finally { synthesizing -= w; onDemand.decrementAndGet() }
                                }
                            }
                        }
                        playItem(step.item)
                    }
                    is Step.Done -> {
                        schedule = step.state
                        // 不直接停播（真机 2026-12-20：几条播完就「方案无可播内容」结束，用户以为应用坏了）：底乐垫场等补货/合成，连续几轮仍没有才结束
                        exhaustedWaits++
                        log("PLAN", "方案无可播内容", mapOf("reason" to step.reason, "wait" to exhaustedWaits))
                        if (exhaustedWaits > MAX_EXHAUSTED_WAITS) {
                            statusText = "方案可播内容已播完，垫场 " + MAX_EXHAUSTED_WAITS * EXHAUSTED_WAIT_MIN + " 分钟仍没有新内容，播讲结束"
                            endSession(SessionState.STOPPED)
                        } else {
                            bedOnly(EXHAUSTED_WAIT_MIN, "方案可播内容已播完：底乐垫场 " + EXHAUSTED_WAIT_MIN + " 分钟，补货或合成好后自动继续（第 " + exhaustedWaits + "/" + MAX_EXHAUSTED_WAITS + " 次）")
                        }
                    }
                }
            } finally {
                advanceMutex.unlock()
            }
        }
    }

    private fun nextPosition(): Int = (currentItem?.position ?: -1) + 1

    /** 底乐整段播出（只听音乐 / 素材耗尽垫场共用），计时结束后走正常调度；不含上一条的收尾逻辑 */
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
        currentItem = QueueItem(UUID.randomUUID().toString(), session!!.id, plan?.revision ?: 1, "music-only", schedule.segmentIndex, SegmentKind.MUSIC, plannedMs = minutes * 60_000L, audioState = AudioState.NOT_REQUIRED, status = QueueItemStatus.PLAYING, position = nextPosition(), enqueuedAt = System.currentTimeMillis())
        statusText = status
        publish()
        startPhaseTimer(minutes * 60_000L)
        log("PLAY", "底乐段", mapOf("minutes" to minutes, "status" to status))
    }

    private fun thermalPauseStatus() = pauseStatus(settings.thermalGuard)

    private suspend fun playItem(item: QueueItem) {
        currentItem = item
        itemStartedAt = System.currentTimeMillis()
        placeholder = false
        when (item.kind) {
            SegmentKind.MUSIC -> {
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
                    return finishItem(skipped = true, note = "素材不存在")
                }
                val cached = findCached(mat)
                if (cached != null) {
                    startSpeech(item, mat, cached)
                } else {
                    playPlaceholder("正在合成：" + mat.title)
                    statusText = "合成中…"
                    publish()
                    // 这条正被补货循环合成：等它完成直接播（真机 2026-12-20：取消正在进行的 80 秒云端请求再重来，白等一分钟）
                    if (mat.id in synthesizing) {
                        val waitUntil = System.currentTimeMillis() + 90_000
                        while (mat.id in synthesizing && session != null && currentItem?.id == item.id && System.currentTimeMillis() < waitUntil) delay(250)
                        if (session == null || currentItem?.id != item.id) return
                        findCached(mat)?.let { startSpeech(item, mat, it); return }
                    }
                    onDemand.incrementAndGet()
                    synthGen.incrementAndGet()
                    engine?.cancel(); zipInst?.cancel(); cloudInst?.cancel()
                    val result = try { synthesizeMaterial(mat) } finally { onDemand.decrementAndGet() }
                    // 被下一条/停止/插播抢占：这条已不属于当前，什么都不报，由新条目的流程接管
                    if (session == null || currentItem?.id != item.id) return
                    if (result == null && lastSynthError == PREEMPTED) return playItem(item)   // 换音色取消了合成：用新音色重来
                    if (result == null) {
                        // 云端暂不可用（未配 Key / 断网 / 限流 / 鉴权 / 冷却中）：连跳多条只会更快冷场，改底乐垫场后再试，时长逐次加长
                        val minutes = (cloudBridgeCount + 1).coerceIn(1, 5)
                        cloudBridgeCount++
                        log("TTS", "TTS 不可用，底乐垫场", mapOf("error" to lastSynthError, "minutes" to minutes, "streak" to cloudBridgeCount, "cloud" to (cloudCfg?.isConfigured == true), "zipvoice" to ZipVoiceTtsEngine.isModelReady(applicationContext)))
                        control.musicOnly(minutes)
                        statusText = "TTS 暂不可用，底乐垫场 " + minutes + " 分钟后重试：" + (lastSynthError ?: "未配置引擎或冷却中")
                        publish()
                        return
                    }
                    if (session == null || currentItem?.id != item.id) return
                    cloudBridgeCount = 0
                    withContext(Dispatchers.IO) { db.queueDao().setAudio(item.id, result.path, result.durationMs, AudioState.READY) }
                    startSpeech(item.copy(audioPath = result.path, durationMs = result.durationMs), mat, result)
                }
            }
        }
    }

    private fun startSpeech(item: QueueItem, mat: Material, audio: AudioCache) {
        itemAudioMs = audio.durationMs
        val meta = MediaMetadata.Builder()
            .setTitle(mat.title)
            .setArtist("有声小筑 · " + (categoryNames[mat.categoryId] ?: "") + " · " + (voice?.displayName ?: ""))
            .setArtworkUri(mediaArtUri)
            .build()
        speech.repeatMode = Player.REPEAT_MODE_OFF
        speech.volume = 1f
        speech.setMediaItem(MediaItem.Builder().setUri("file://" + audio.path).setMediaId(mat.id).setMediaMetadata(meta).build())
        speech.prepare(); speech.play()
        placeholder = false
        statusText = ""
        startBed()
        publish()
        log("PLAY", "开始播讲", mapOf("material" to mat.id, "title" to mat.title, "durationMs" to audio.durationMs, "kind" to item.kind.name))
        scope.launch { logEvent(PlayEventType.START, mat.id, positionMs = 0) }
        startTicker()
        // 合成期间被暂停/接管：音频就绪但不播出，等恢复后再 play
        if (phase == SessionState.PAUSED) { speech.pause(); releaseBed("暂停") }
        else if (phase == SessionState.TAKEOVER) stopSpeechOnly()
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

    private fun silenceItem(title: String, artist: String): MediaItem = MediaItem.Builder()
        .setUri("file://" + silenceFile.absolutePath)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setArtworkUri(mediaArtUri).build())
        .build()

    /** 系统媒体卡片 / 锁屏封面：纸灯插画（Media3 用 BitmapLoader 按 android.resource:// 读取并缓存）。 */
    private val mediaArtUri: Uri by lazy {
        Uri.parse("android.resource://" + packageName + "/" + R.drawable.ys_media_art)
    }

    private fun startPhaseTimer(ms: Long) {
        phaseTimer?.cancel()
        phaseTimer = scope.launch {
            delay(ms)
            if ((phase == SessionState.PLAYING || phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE) && currentItem?.kind?.let { it != SegmentKind.SPEECH } == true) {
                log("PLAY", "段落计时结束", mapOf("kind" to currentItem?.kind?.name, "ms" to ms))
                // finishItem 会 cancel phaseTimer：若直接在本协程里调用就是取消自己，后续所有挂起点静默失败（表现为垫场/留白永远不结束）
                phaseTimer = null
                finishItem(skipped = false)
            }
        }
    }

    /** advance=false：调用方自行推进（插播立即播放、手动结束栏目），避免二次推进。 */
    private suspend fun finishItem(skipped: Boolean, note: String? = null, advance: Boolean = true) {
        val item = currentItem ?: return
        phaseTimer?.cancel()
        tickerJob?.cancel()
        if (item.kind == SegmentKind.SPEECH) releaseBed(if (skipped) "跳过" else "播完")
        val durationMs = if (item.kind == SegmentKind.SPEECH) {
            if (placeholder) 0L else if (skipped) speech.currentPosition.coerceAtLeast(0L) else (itemAudioMs.takeIf { it > 0 } ?: item.durationMs ?: speech.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
        } else if (skipped) (System.currentTimeMillis() - itemStartedAt).coerceIn(0L, item.plannedMs ?: Long.MAX_VALUE) else item.plannedMs ?: 0L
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
            db.playEventDao().insert(PlayEvent(0, item.sessionId, item.materialId, if (skipped) PlayEventType.SKIP else PlayEventType.COMPLETE, System.currentTimeMillis(), durationMs, note))
        }
        log("PLAY", if (skipped) "跳过" else "播完", mapOf("material" to item.materialId, "durationMs" to durationMs, "kind" to item.kind.name))
        currentItem = null
        if (session == null) return
        stopSpeechOnly()
        if (!advance) return
        // 边界分发与推进放到独立协程：skip() 经分发器持锁调用本方法，若在此同步执行 onItemBoundary 会与分发器互斥锁死锁，
        // 且同步合成下一条会让后续指令（暂停等）一直等锁。至少等 100ms，保证外层 advance() 已释放推进锁。
        scope.launch {
            dispatcher.onItemBoundary()
            val gap = segments.getOrNull(schedule.segmentIndex)?.takeIf { schedule.completedInSegment > 0 }?.gapSeconds ?: 0
            delay(maxOf(gap * 1000L, 100L))
            if (session == null) return@launch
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

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive && phase == SessionState.PLAYING && currentItem?.kind == SegmentKind.SPEECH && !placeholder) {
                publish()
                delay(500)
            }
        }
    }

    // ------------------------------------------------------------------ 合成

    private suspend fun findCached(mat: Material): AudioCache? {
        val v = voice ?: return null
        val c = withContext(Dispatchers.IO) { db.audioCacheDao().find(mat.id, v.id) } ?: return null
        return c.takeIf { File(it.path).exists() && it.durationMs > 0 && duoCurrent(mat, it) }
    }

    /** 双人对话稿的缓存文件名带第二音色 id；刚设置或更换第二音色后，旧的单音色缓存不能再用（缓存键 = 素材 + 主音色 + 第二音色，ADR 0013 补充） */
    private fun duoCurrent(mat: Material, c: com.yousheng.live.core.model.AudioCache): Boolean {
        val duoId = settings.duoVoiceId
        if (duoId.isBlank() || !SoundScriptRenderer.hasRoles(mat)) return true
        return c.path.endsWith("_" + duoId + ".wav")
    }

    /** 按素材分段合成并用静音拼接（谜语留 3 秒再揭答案；V1.2：有声音剧本时按剧本分段，表演提示按引擎能力降级）。返回 null 表示失败或被抢占。 */
    /** 云端 TTS 请求失败后的冷却：期间不再发请求（断网/限流时每条都等超时等于冷场），由底乐垫场度过 */
    private var cloudCooldownUntil = 0L
    /** 最近一次合成失败的原因（被抢占/取消不算），用于垫场提示与日志 */
    @Volatile private var lastSynthError: String? = null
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
    private var zipFailLogged = false

    /**
     * 按设置与温控依次尝试引擎（ADR 0010）：auto = 本地 ZipVoice 优先、云端兜底；机身温控 ≥2 且云端已配置时云端优先；
     * zipvoice / cloud 只用指定的一个。任一引擎成功即返回；失败者进入冷却并释放，全部失败交给调用方垫场。
     */
    private suspend fun synthesizeMaterial(mat: Material): AudioCache? {
        val t0 = System.currentTimeMillis()
        val gen = synthGen.get()
        lastSynthError = null
        for (engineId in engineOrder()) {
            val eng = acquireEngine(engineId)
            if (eng == null) {
                if (lastSynthError == null) lastSynthError = unavailableReason(engineId)
                continue
            }
            val r = synthesizeWith(eng, mat)
            if (r != null) { cloudBridgeCount = 0; pool = pool.copy(readyAudio = pool.readyAudio + mat.id); return r }
            // 被抢占：不再试下一个引擎（省一次云端调用），也不算故障
            if (synthGen.get() != gen) { lastSynthError = PREEMPTED; return null }
            // 单条失败（异常/空结果）：记冷却并释放，换下一个引擎；被抢占（session 变化）不算故障
            if (engine === eng) {
                if (eng is CloudTtsEngine && eng.lastFaultAt >= t0) {
                    cloudCooldownUntil = System.currentTimeMillis() + CLOUD_COOLDOWN_MS
                    cloudLastFault = eng.lastFault ?: ""
                    lastSynthError = cloudLastFault
                    log("TTS", "云端 TTS 合成失败，进入冷却", mapOf("error" to cloudLastFault, "cooldownMs" to CLOUD_COOLDOWN_MS))
                } else if (eng is ZipVoiceTtsEngine && eng.lastFaultAt >= t0) {
                    zipCooldownUntil = System.currentTimeMillis() + ZIP_COOLDOWN_MS
                    zipLastFault = eng.lastFault ?: ""
                    lastSynthError = zipLastFault
                    log("TTS", "ZipVoice 合成失败，进入冷却", mapOf("error" to zipLastFault, "cooldownMs" to ZIP_COOLDOWN_MS))
                }
                if (lastSynthError != null) {
                    eng.release()
                    if (eng is CloudTtsEngine) cloudInst = null
                    if (eng is ZipVoiceTtsEngine) zipInst = null
                    if (engine === eng) engine = null
                }
            }
            if (lastSynthError == null) lastSynthError = PREEMPTED
        }
        return null
    }

    /**
     * 引擎尝试顺序：true = 云端。音色家族优先（选了云端音色先试云端，选了本地克隆先试本地）；
     * 没有固定音色时「自动」= 云端优先（已配置 Key）：Ace 3 真机实测本地 ZipVoice int8 合成 RTF 1.5–2.5 跑不过实时、
     * 两分钟内温控升到 3、输出带杂音，云端 CosyVoice2 音质与延迟都更好；本地只做离线/失败兜底（ADR 0010 修订）。
     */
    private fun engineOrder(): List<Boolean> = when (settings.ttsEngine) {
        "zipvoice" -> listOf(false)
        "cloud" -> listOf(true)
        else -> {
            val id = voice?.id ?: ""
            val voiceIsCloud = id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX)
            val voiceIsLocal = id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX)
            when {
                voiceIsCloud -> listOf(true, false)
                voiceIsLocal -> listOf(false, true)
                cloudCfg?.isConfigured == true -> listOf(true, false)
                else -> listOf(false, true)
            }
        }
    }

    /** 音色现在能不能用；不能用时返回给用户看的原因（云端没配 Key / 参考文本含英文 / 模型缺失 / 已停用引擎） */
    private suspend fun voiceRejectReason(v: VoiceProfile): String? {
        val cur = voice?.displayName ?: "当前音色"
        val cloud = v.id.startsWith(CloudTtsEngine.VOICE_ID_PREFIX)
        return when {
            v.disabled -> "「" + v.displayName + "」已禁用：到「音色管理」点「启用」后再选（现在继续用「" + cur + "」）"
            com.yousheng.live.core.data.isLegacyVoiceId(v.id) -> "「" + v.displayName + "」来自已停用的引擎，用不了了，请换一个音色"
            cloud && cloudCfg?.isConfigured != true -> "「" + v.displayName + "」是云端音色：先到「AI 设置」或「音色管理」填好硅基流动 API Key 再选它（现在继续用「" + cur + "」）"
            !cloud && !ZipVoiceTtsEngine.isModelReady(applicationContext) -> "本地模型缺失，本地音色暂时用不了：把 zipvoice-distill-int8 放进 models 目录（现在继续用「" + cur + "」）"
            !cloud && !ZipVoiceTtsEngine.voiceUsable(applicationContext, v.id) -> "「" + v.displayName + "」的参考文本为空或含英文，本地引擎用不了：到「音色管理」改成中文参考文本，或先选别的音色（现在继续用「" + cur + "」）"
            else -> null
        }
    }

    /** 清掉已停用引擎（Kokoro / CosyVoice3）留在库里的音色，避免首页还能选到 */
    private suspend fun purgeLegacyVoices() = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        dao.all().filter { com.yousheng.live.core.data.isLegacyVoiceId(it.id) }.forEach { dao.delete(it) }
    }

    private fun cloudUnavailableReason(): String =
        if (cloudCfg?.isConfigured != true) "未配置云端 TTS" else if (System.currentTimeMillis() < cloudCooldownUntil) "云端冷却中（上次失败：" + cloudLastFault + "）" else "云端未就绪"

    private fun zipUnavailableReason(): String {
        val (dir, missing) = ZipVoiceTtsEngine.modelStatus(applicationContext)
        return when {
            missing.isNotEmpty() -> "ZipVoice 模型缺失 " + missing.joinToString(",") + "（" + dir.absolutePath + "）"
            System.currentTimeMillis() < zipCooldownUntil -> "ZipVoice 冷却中（上次失败：" + zipLastFault + "）"
            else -> "ZipVoice 未就绪"
        }
    }

    /** 按设置与温控选一个就绪引擎（试听等单次合成用） */
    private suspend fun acquireEngine(): TtsEngine? {
        for (engineId in engineOrder()) {
            val eng = acquireEngine(engineId)
            if (eng != null) return eng
        }
        return null
    }

    /** 音色与引擎不属同一家族时，退到该引擎的第一个音色，避免 speakerId 越界；退回必须留日志，用户选的音色不能被悄悄换掉 */
    @Volatile private var lastFallbackKey: String = ""
    private fun voiceFor(v: VoiceProfile, eng: TtsEngine): VoiceProfile {
        if (com.yousheng.live.engine.tts.VoiceCatalog.familyOf(v.engineId) == com.yousheng.live.engine.tts.VoiceCatalog.familyOf(eng.id)) {
            // 云端克隆音色的下标由引擎按 id 排序分配，库里存的 speakerId 可能过期（刚克隆 / 删过别的音色）：同家族也按 id 对一次下标
            if (eng is CloudTtsEngine) eng.listVoices().firstOrNull { it.id == v.id }?.let { return if (it.speakerId == v.speakerId) v else v.copy(speakerId = it.speakerId) }
            return v
        }
        val fv = eng.listVoices().firstOrNull() ?: return v
        val key = v.id + ">" + eng.id
        if (lastFallbackKey != key) {
            lastFallbackKey = key
            log("TTS", "音色与引擎不匹配，已退回", mapOf("voice" to v.displayName, "family" to com.yousheng.live.engine.tts.VoiceCatalog.familyOf(v.engineId), "engine" to eng.id, "fallback" to fv.displayName))
        }
        return VoiceProfile(id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName, tags = "zh", builtin = true)
    }

    /** 用户多音字规则的解析缓存：规则 JSON 不变就不重复反序列化 */
    @Volatile private var polyRulesKey: String? = null
    @Volatile private var polyRules: List<PolyphoneFixer.Rule> = emptyList()

    /** 送给 TTS 的文本：多音字消歧只改朗读文本，不动素材、不进提示词（ADR 0015） */
    private fun spoken(text: String): String {
        val s = settings
        if (s.polyphoneRules != polyRulesKey) { polyRulesKey = s.polyphoneRules; polyRules = PolyphoneFixer.decode(s.polyphoneRules) }
        val out = PolyphoneFixer.apply(text, s.polyphoneFix, polyRules)
        if (out != text) Log.i("YS/TTS", "多音字消歧：" + text + " → " + out)
        return out
    }

    private suspend fun synthesizeWith(eng: TtsEngine, mat: Material): AudioCache? {
        val fixed = voice?.let { voiceFor(it, eng) } ?: eng.listVoices().firstOrNull()?.let { fv ->
            VoiceProfile(id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName, tags = "zh", builtin = true)
        } ?: return null
        // 固定模式用会话音色；随机池用素材 id 做稳定种子；AI 搭配按素材 voiceHint 与标签匹配；随机/AI 搭配选出的音色也过家族校验
        val v = (if (settings.voiceMode == "fixed") fixed else resolveVoice(mat.id, listOfNotNull(mat.voiceHint) + mat.tagList, eng) ?: fixed).let { voiceFor(it, eng) }
        val caps = eng.capabilities()
        val scale = settings.pauseScale / 100f
        val rendered = SoundScriptRenderer.partsOf(mat, caps).filter { it.text.isNotBlank() }
            // 正文含换行（段落）时切段，段落间插入精确静音（F-16 段落/句间停顿）
            .flatMap { p ->
                if (!p.text.contains('\n')) listOf(p) else {
                    val lines = p.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                    if (lines.size <= 1) listOf(p.copy(text = lines.firstOrNull() ?: p.text)) else lines.mapIndexed { i, line ->
                        p.copy(text = line, pauseAfterMs = if (i == lines.lastIndex) p.pauseAfterMs else (600 * scale).toLong())
                    }
                }
            }
        // 本地 ZipVoice 每次合成都要重新编码参考音频（约 0.5–1 s 固定开销）：同音色相邻段合并成一次合成，段间用句号衔接
        // 双人对话：素材分段带角色且设置了第二音色时，非「主播」角色用第二音色合成
        val duoRaw = if (rendered.any { it.role != null } && settings.duoVoiceId.isNotBlank()) withContext(Dispatchers.IO) { db.voiceProfileDao().byId(settings.duoVoiceId) } else null
        // 第二音色与当前引擎不同家族时按家族换引擎（云端主音色 + 本地克隆第二音色同台）；另一引擎不可用才退回主音色家族
        val duoEng = duoRaw?.let { d -> if (sameFamily(d, eng)) eng else runCatching { if (eng is CloudTtsEngine) zipEngine() else cloudEngine() }.getOrNull()?.takeIf { sameFamily(d, it) } }
        val duo = duoRaw?.let { voiceFor(it, duoEng ?: eng) }
        // 本地引擎段合并（同角色相邻段一次合成，省掉每段 0.5–1 s 的参考编码）
        val parts = if (eng is ZipVoiceTtsEngine || duoEng is ZipVoiceTtsEngine) mergeForLocal(rendered) else rendered
        var mainRole: String? = null
        val target = File(audioDir, mat.id + "_" + v.id + (duo?.let { "_" + it.id } ?: "") + ".wav")
        val tmpDir = File(cacheDir, "tts").apply { mkdirs(); listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 10 * 60_000L }?.forEach { it.delete() } }
        val rate = eng.capabilities().sampleRate.takeIf { it > 0 } ?: 24000
        val chunks = ArrayList<ShortArray>()
        val t0 = System.currentTimeMillis()
        // 角色分配在合成前一次算好（并行时首段角色即主播）
        val roleVoices = parts.map { part ->
            when {
                duo == null || part.role == null -> v
                // 叙事稿切出来的引号对白固定用第二音色（旁白一直是主音色，不存在「第一个角色=主播」的推断）
                part.role == SoundScriptRenderer.DIALOGUE_ROLE -> duo
                part.role == "搭档" -> duo
                else -> { if (mainRole == null) mainRole = part.role; if (part.role == mainRole) v else duo }
            }
        }
        if (duo != null && parts.any { it.role != null }) Log.i("YS/TTS", "双人对话 segments=" + parts.size + " 主音色=" + v.displayName + " 第二音色=" + duo.displayName + " 对白段=" + parts.count { it.role == SoundScriptRenderer.DIALOGUE_ROLE })
        val rawRate = intArrayOf(0)
        /** 合成一段并重采样到引擎输出率；失败返回 null。第二音色那段用它自己家族的引擎。 */
        suspend fun synthPart(i: Int): ShortArray? {
            val part = parts[i]; val roleVoice = roleVoices[i]
            val pe = if (roleVoice === duo && duoEng != null) duoEng else eng
            val tmp = File(tmpDir, mat.id + "_" + i + ".wav")
            val pp = partParams(roleVoice, pe.capabilities())
            val r = try {
                pe.synthesize(spoken(part.text), TtsParams(roleVoice.speakerId, ((plan?.speed ?: 1f) * roleVoice.speed * part.speedScale).coerceIn(0.6f, 1.5f), emotion = pp.first, instruction = pp.second), tmp)
            } catch (e: com.yousheng.live.engine.tts.TtsException) {
                if (e.message != "已取消") Log.e(TAG, "合成失败 " + mat.title + ": " + e.message); null
            } catch (e: Exception) {
                Log.e(TAG, "合成失败 " + mat.title + ": " + e); null
            }
            if (r == null || !tmp.exists() || tmp.length() < 1000) return null
            if (r.sampleRate > 0 && rawRate[0] == 0) rawRate[0] = r.sampleRate
            val data = withContext(Dispatchers.IO) { WavIo.read(tmp) }
            tmp.delete()
            // 带限重采样：云端可能回 44.1k，线性插值会把高频折成杂音
            return if (data.sampleRate == rate) data.samples else PcmDecoder.resample(data.samples, data.sampleRate, rate)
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
        if (parts.size > 1 && eng !is ZipVoiceTtsEngine && duoEng !is ZipVoiceTtsEngine) {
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
            if (aborted.get()) { lastSynthAt = System.currentTimeMillis(); Log.i(TAG, "合成被抢占或失败: " + mat.title); return null }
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
            lastSynthAt = System.currentTimeMillis()
            Log.i(TAG, "合成被抢占或失败: " + mat.title)
            return null
        }
        lastSynthAt = System.currentTimeMillis()
        val samples = concat(chunks)
        withContext(Dispatchers.IO) { WavIo.write(target, samples, rate) }
        val durationMs = samples.size * 1000L / rate
        val now = System.currentTimeMillis()
        val cache = AudioCache(mat.id + ":" + v.id, mat.id, v.id, eng.id, eng.modelVersion, target.absolutePath, durationMs, rate, target.length(), now, now)
        withContext(Dispatchers.IO) {
            // 同一素材换过第二音色后文件名不同：旧行指向的旧文件顺手删掉，不留孤儿音频
            db.audioCacheDao().find(mat.id, v.id)?.takeIf { it.path != target.absolutePath }?.let { old -> File(old.path).delete(); log("CACHE", "换第二音色，旧缓存作废", mapOf("material" to mat.title, "old" to File(old.path).name)) }
            db.audioCacheDao().upsert(cache)
        }
        log("TTS", "合成完成", mapOf("engine" to eng.id, "duo" to duoEng?.id, "material" to mat.title, "durationMs" to durationMs, "wallMs" to now - t0, "srcRate" to rawRate[0], "rtf" to "%.2f".format((now - t0).toFloat() / durationMs.coerceAtLeast(1))))
        return cache
    }

    /** 同角色、同语速的相邻段合并（本地引擎用）：前段结尾补句号保证断句，停顿取组内最后一段的 pauseAfterMs */
    private fun mergeForLocal(parts: List<SpeechPart>): List<SpeechPart> {
        val out = ArrayList<SpeechPart>()
        for (p in parts) {
            val last = out.lastOrNull()
            if (last != null && last.role == p.role && last.speedScale == p.speedScale) {
                val head = last.text.trimEnd()
                val bridged = if (head.lastOrNull() in TERMINALS) head + " " else head + "。"
                out[out.lastIndex] = last.copy(text = bridged + p.text, pauseAfterMs = p.pauseAfterMs)
            } else out += p
        }
        return out
    }

    private val TERMINALS = setOf('。', '！', '？', '；', '…', '.', '!', '?', ';', '，', ',', '：', ':')

    /** 音色预设里的表演参数（params JSON：emotion / instruction），只透传给支持该能力的引擎。 */
    private fun partParams(v: VoiceProfile, caps: TtsCapabilities? = engine?.capabilities()): Pair<String?, String?> {
        if (caps == null) return null to null
        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(v.params).let { it as? kotlinx.serialization.json.JsonObject } }.getOrNull() ?: return null to null
        fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return s("emotion").takeIf { caps.supportsEmotion } to s("instruction").takeIf { caps.supportsInstruction }
    }

    private var previewPlayer: ExoPlayer? = null   // 试听用独立 ExoPlayer：MediaPlayer 在部分系统上 prepare 直接报 UNKNOWN

    private fun concat(chunks: List<ShortArray>): ShortArray {
        val out = ShortArray(chunks.sumOf { it.size })
        var p = 0
        for (c in chunks) { c.copyInto(out, p); p += c.size }
        return out
    }

    /** 云端 TTS（ADR 0008；ADR 0010 起为兜底/可选引擎）：未配置 Key 或冷却期内返回 null；已就绪直接复用；克隆音色列表来自服务商 voice/list。 */
    private suspend fun cloudEngine(): TtsEngine? = engineMutex.withLock { cloudEngineLocked() }

    private suspend fun cloudEngineLocked(): TtsEngine? {
        if (System.currentTimeMillis() < cloudCooldownUntil) return null
        val cfg = cloudCfg?.takeIf { it.isConfigured } ?: return null
        if (cloudVoicesStale) {
            cloudVoicesStale = false
            cloudInst?.release(); cloudInst = null
            if (engine is CloudTtsEngine) engine = null
            log("TTS", "云端音色表已变，重新拉取克隆音色")
        }
        cloudInst?.takeIf { it.isPrepared }?.let { engine = it; return it }
        val t0 = System.currentTimeMillis()
        val custom = withContext(Dispatchers.IO) { runCatching { CloudTtsEngine.fetchCustomVoices(cfg) } }  // 阻塞网络调用，服务协程在主线程
            .onFailure { Log.w(TAG, "拉取云端克隆音色失败: " + it.message) }
            .getOrDefault(emptyList())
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
                speed = old?.speed ?: cfgSpeed(eng), builtin = true, params = fv.ref ?: "", capabilities = "",
                favorite = old?.favorite ?: false,
            )
        }
        fresh.forEach { dao.upsert(it) }
        existing.keys.filter { k -> fresh.none { it.id == k } }.forEach { k -> dao.deleteById(k) }
    }

    private fun cfgSpeed(eng: CloudTtsEngine): Float = cloudCfg?.speed ?: 1f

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
    private suspend fun zipEngine(): TtsEngine? = engineMutex.withLock { zipEngineLocked() }

    private suspend fun zipEngineLocked(): TtsEngine? {
        if (System.currentTimeMillis() < zipCooldownUntil) return null
        zipInst?.takeIf { it.isPrepared }?.let { engine = it; return it }
        val (dir, missing) = ZipVoiceTtsEngine.modelStatus(applicationContext)
        if (missing.isNotEmpty()) {
            if (!zipFailLogged) { log("TTS", "ZipVoice 模型缺失", mapOf("dir" to dir.absolutePath, "missing" to missing)); zipFailLogged = true }
            return null
        }
        val t0 = System.currentTimeMillis()
        val eng = ZipVoiceTtsEngine(applicationContext, settings.zipThreads.coerceIn(1, 8), settings.zipSteps)
        try { eng.prepare() } catch (e: Exception) {
            if (!zipFailLogged) { Log.e(TAG, "ZipVoice 初始化失败", e); zipFailLogged = true }
            return null
        }
        zipFailLogged = false
        zipInst = eng; engine = eng
        syncZipVoices(eng)
        if (voice == null || sameFamily(voice!!, eng)) { voice = pickVoiceFor(eng) ?: voice; refreshReadyAudio() }
        log("TTS", "引擎就绪", mapOf("engine" to eng.id, "model" to eng.modelVersion, "voice" to voice?.displayName, "voices" to eng.listVoices().size, "loadMs" to (System.currentTimeMillis() - t0)))
        publish()
        return eng
    }

    /** 本地参考音色同步进 voice_profiles（与音色管理页共用同一口径） */
    private suspend fun syncZipVoices(eng: ZipVoiceTtsEngine) = withContext(Dispatchers.IO) {
        com.yousheng.live.engine.tts.ZipVoiceProfiles.sync(applicationContext, db.voiceProfileDao(), eng.listVoices())
    }

    private fun sameFamily(v: VoiceProfile, eng: TtsEngine): Boolean =
        com.yousheng.live.engine.tts.VoiceCatalog.familyOf(v.engineId) == com.yousheng.live.engine.tts.VoiceCatalog.familyOf(eng.id)

    /** 引擎切换后为会话选音色：设置里选的 → 收藏的 → 该引擎自家第一个 → 引擎列表第一个 */
    private suspend fun pickVoiceFor(eng: TtsEngine): VoiceProfile? = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        val ids = eng.listVoices().map { it.id }.toSet()
        val all = dao.allActive().filter { it.id in ids }
        // 本地 ZipVoice：参考文本含英文的音色不可用（引擎会拒绝），一律跳过
        val usable = all.filter { v -> eng !is ZipVoiceTtsEngine || ZipVoiceTtsEngine.voiceUsable(applicationContext, v.id) }
        settings.voiceId.takeIf { it.isNotBlank() }?.let { sid -> usable.firstOrNull { it.id == sid } }?.let { return@withContext it }
        usable.firstOrNull { it.favorite }?.let { return@withContext it }
        usable.firstOrNull { it.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) && !it.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) && it.engineId == eng.id }?.let { return@withContext it }
        eng.listVoices().firstOrNull()?.let { fv -> all.firstOrNull { it.id == fv.id } } ?: all.firstOrNull()
    }

    private fun releaseEngineIfIdle() {
        val idle = onDemand.get() + bgDemand.get() == 0 && lastSynthAt > 0 && System.currentTimeMillis() - lastSynthAt > ENGINE_IDLE_RELEASE_MS
        if (!idle) return
        val eng = engine ?: return
        if (eng.isPrepared) {
            zipInst?.release(); zipInst = null
            cloudInst?.release(); cloudInst = null
            engine = null
            log("TTS", "引擎空闲释放", mapOf("idleMs" to (System.currentTimeMillis() - lastSynthAt)))
            publish()
        }
    }

    /** 后台补货：库存目标 30 分钟（每栏目均分），温控 ≥ MODERATE 暂停，按需合成可随时抢占。 */
    private fun refreshing() = refreshJob?.isActive == true

    /**
     * 发起生成作业（F-13 三种焕新 + 补货）：进行中状态文案「正在准备新内容…」；成功后若产物可直接播（自动审核通过）
     * 先合成首批音频，就绪再换池；失败只记状态与作业，不影响当前播放。
     */
    private fun refreshContent(mode: GenerationMode, categoryId: String?, theme: String?, count: Int, config: com.yousheng.live.engine.ai.LlmConfig, sketches: Boolean = false): Boolean {
        if (refreshing()) return true
        refreshJob?.cancel()
        refreshJob = scope.launch {
            statusText = bedPrefix() + if (mode == GenerationMode.REPLENISH) (if (sketches) "正在把简注写成节目稿…" else "正在补充库存…") else "正在准备新内容…"
            publish()
            try {
                val r = if (sketches && categoryId != null) {
                    AppGraph.director.rewrite(categoryId, limit = count.coerceIn(1, 10), config = config, autoReview = settings.aiAutoReview, onlySketches = true)
                } else AppGraph.director.refresh(
                    mode, categoryId ?: schedule.segments.getOrNull(schedule.segmentIndex)?.categoryId, theme,
                    count = count.coerceIn(1, 10), sessionId = session?.id, config = config, autoReview = settings.aiAutoReview,
                )
                r.onSuccess { out ->
                    statusText = bedPrefix() + (out.job.message ?: "")
                    log("REFRESH", "生成完成", mapOf("mode" to mode, "got" to out.items.size, "rejected" to out.rejected.size, "job" to out.job.id))
                    if (out.items.isNotEmpty() && out.items.all { it.reviewStatus == ReviewStatus.APPROVED }) {
                        var ready = false
                        for (m in out.items) {
                            if (!isActive || onDemand.get() > 0) break
                            while (pttHold && isActive) delay(100)   // 录音期间暂缓新的合成
                            bgDemand.incrementAndGet()
                            val c = try { synthSerialized(m) } finally { bgDemand.decrementAndGet() }
                            if (c != null) { ready = true; AppGraph.director.markAudioReady(out.job.id) }
                        }
                        if (ready) poolDirty = true
                    }
                }.onFailure { e ->
                    statusText = bedPrefix() + if (e.message == "已取消") "已取消准备新内容" else "准备新内容失败：" + (e.message ?: e.javaClass.simpleName)
                    log("REFRESH", "失败", mapOf("mode" to mode, "error" to com.yousheng.live.engine.ai.LlmClient.redact(e.message ?: "")))
                }
            } catch (e: Exception) {
                statusText = bedPrefix() + "准备新内容失败：" + (e.message ?: e.javaClass.simpleName)
                log("REFRESH", "异常", mapOf("error" to com.yousheng.live.engine.ai.LlmClient.redact(e.message ?: "")))
            }
            publish()
        }
        return true
    }

    private suspend fun cancelRefresh(): Boolean {
        val active = withContext(Dispatchers.IO) { db.generationJobDao().active() }
        active.forEach { AppGraph.director.cancel(it.id); db.generationJobDao().updateStatus(it.id, com.yousheng.live.core.model.ProductionStatus.CANCELLED, System.currentTimeMillis(), "已取消") }
        refreshJob?.cancel(); refreshJob = null
        if (active.isNotEmpty()) { statusText = "已取消准备新内容"; publish() }
        return active.isNotEmpty()
    }

    private fun startReplenish() {
        replenishJob?.cancel()
        replenishJob = scope.launch {
            while (isActive) {
                delay(REPLENISH_INTERVAL_MS)
                if (!settings.autogen || session == null) { releaseEngineIfIdle(); continue }
                // 温控只拦本地引擎的补货合成（云端补货几乎不占 CPU）；文字补货（LLM）不受影响
                val hot = (monitor.sample().thermalStatus ?: 0) >= thermalPauseStatus() && engineOrder().first() == false
                if (hot) {
                    if (statusText.isEmpty()) { statusText = "机身较热，本地合成暂停补货"; publish() }
                } else if (statusText == "机身较热，本地合成暂停补货") { statusText = ""; publish() }
                val segs = segments.filter { it.kind == SegmentKind.SPEECH }
                if (segs.isEmpty()) continue
                // 只认当前音色的缓存：别的音色/旧引擎合成的音频播不出来（findCached 按音色查），不能算作库存，否则补货循环以为都有音频一条都不合成
                val vid = voice?.id
                val cachedMs = withContext(Dispatchers.IO) { db.audioCacheDao().all().filter { vid == null || it.voiceId == vid }.associate { it.materialId to it.durationMs } }
                val report = inventory.report(segs, pool.byCategory, cachedMs)
                // 文本库存不足且原创比例 > 0：交给内容导演补货（自动审核关时产物进「未审核」等人工放行）
                // 文字库存（非简注估算时长）不足才让 LLM 写稿；音频不足只是还没合成，不该再生成更多长稿把本地合成压垮
                if (settings.aiRatio > 0f && !poolDirty && report.textReadyMs < report.targetMs && !refreshing()) {
                    val cfg = AppGraph.settings.llmConfig()
                    val last = AppGraph.director.lastJob()
                    if (cfg.isConfigured && (last == null || System.currentTimeMillis() - last.updatedAt > REPLENISH_INTERVAL_MS)) {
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
                    .filter { onDemand.get() == 0 }
                if (hot) { releaseEngineIfIdle(); continue }
                for (mat in batch) {
                    if (!isActive || onDemand.get() > 0) break
                    while (pttHold && isActive) delay(100)   // 录音期间暂缓新的合成
                    bgDemand.incrementAndGet(); synthesizing += mat.id
                    val r = try { synthSerialized(mat) } finally { bgDemand.decrementAndGet(); synthesizing -= mat.id }
                    if (r == null) break
                }
                publish()
            }
        }
    }

    // ------------------------------------------------------------------ 前瞻合成

    /** 后台合成入口：云端直接合成（HTTPS 可并行），本地单模型用 localSynth 串行，补货循环与前瞻合成互不撞模型 */
    private suspend fun synthSerialized(mat: Material): AudioCache? =
        if (engineOrder().first()) synthesizeMaterial(mat) else localSynth.withLock { synthesizeMaterial(mat) }

    /** 前瞻条数：跨过当前条目后往后看的语音条目数。云端合成 10–60 s 一条，往前看 4 条足够把边界处的等待藏起来。 */
    private val PREFETCH_LOOKAHEAD = 4
    private var prefetchJob: Job? = null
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
                while ((monitor.sample().thermalStatus ?: 0) >= thermalPauseStatus() && !engineOrder().first() && isActive) {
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
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            delay(2_000)   // 起播稳定后再看，不跟起播抢 CPU
            if (session !== s || !isActive) return@launch
            val v = voice ?: return@launch
            var st = schedule
            var pos = nextPosition()
            val cal = java.util.Calendar.getInstance()
            val minute = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
            val now = System.currentTimeMillis() + (currentItem?.durationMs ?: 0L)
            val todo = LinkedHashSet<String>()
            repeat(PREFETCH_LOOKAHEAD) {
                val step = scheduler.next(st, pool, now, s.id, pos, minute)
                if (step !is Step.Next) return@repeat
                st = step.state; pos++
                val id = step.item.takeIf { it.kind == SegmentKind.SPEECH }?.materialId ?: return@repeat
                // 缓存行在但文件被「清理缓存」删掉的也算缺（readyAudio 已按文件存在性过滤，这里再查一次是防止 readyAudio 还没刷新）
                val cached = db.audioCacheDao().find(id, v.id)
                val mat = pool.find(id)
                if (id !in pool.readyAudio && id !in synthesizing && (cached == null || !File(cached.path).exists() || mat == null || !duoCurrent(mat, cached))) todo += id
            }
            if (session !== s) return@launch
            if (todo.isEmpty()) { log("PREFETCH", "前瞻：接下来几条都已有音频", emptyMap()); return@launch }
            val mats = todo.mapNotNull { pool.find(it) }
            if (mats.isEmpty()) return@launch
            val cloudFirst = engineOrder().first()
            val hot = (monitor.sample().thermalStatus ?: 0) >= thermalPauseStatus() && !cloudFirst
            log("PREFETCH", "前瞻合成", mapOf("count" to mats.size, "titles" to mats.joinToString("、") { it.title }, "cloudFirst" to cloudFirst, "hot" to hot))
            coroutineScope {
                // 云端可并行（限 2 路，补货循环另算）；本地单模型串行
                val sem = Semaphore(if (cloudFirst) 2 else 1)
                mats.map { mat -> async {
                    sem.withPermit {
                        if (!isActive || onDemand.get() > 0 || hot || session !== s || mat.id in synthesizing) return@withPermit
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

    private fun startBed() {
        if (music.currentMediaItem == null) music.setMediaItem(bedMusic())
        val wasPlaying = music.isPlaying
        if (!wasPlaying) { music.prepare(); music.play() }
        val to = if (placeholder) bedFull() else bedDucked()
        rampMusic(to, ATTACK_MS)
        // PRD F-17：语音开始前渐降；这里记一行便于真机核对时序（ColorOS 上 ValueAnimator 的实际时长）
        log("BED", if (wasPlaying) "压低底乐" else "底乐起播", mapOf("from" to music.volume, "to" to to, "rampMs" to ATTACK_MS, "item" to currentItem?.materialId.orEmpty()))
    }

    private fun stopBed() {
        if (!music.isPlaying && music.volume == 0f) return
        log("BED", "底乐停", mapOf("from" to music.volume, "rampMs" to RELEASE_MS))
        rampMusic(0f, RELEASE_MS) { music.pause() }
    }

    /** 语音结束/暂停：底乐平滑回到满音量（+12 dB），下一段语音开始时再压低。 */
    private fun releaseBed(reason: String) {
        if (!music.isPlaying) return
        log("BED", "底乐回升", mapOf("from" to music.volume, "to" to bedFull(), "rampMs" to RELEASE_MS, "reason" to reason))
        rampMusic(bedFull(), RELEASE_MS)
    }

    private fun applyVolumes() {
        speech.volume = when (currentItem?.kind) {
            SegmentKind.MUSIC -> bedFull()
            SegmentKind.SILENCE -> 1f
            else -> if (placeholder) 0f else settings.voiceVolume
        }
        if (music.isPlaying) music.volume = if (speech.isPlaying && !placeholder) bedDucked() else bedFull()
    }

    private fun rampMusic(to: Float, durationMs: Long, onEnd: (() -> Unit)? = null) {
        val anim = android.animation.ValueAnimator.ofFloat(music.volume, to).apply {
            duration = durationMs.coerceAtLeast(1)
            addUpdateListener { music.volume = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { onEnd?.invoke() }
            })
        }
        anim.start()
    }

    // ------------------------------------------------------------------ 命令：PlaybackControl

    private val control = object : PlaybackControl {
        override suspend fun findPlan(query: String): ProgramPlan? = withContext(Dispatchers.IO) {
            val all = db.planDao().all()
            all.firstOrNull { it.id == query } ?: all.firstOrNull { it.name.contains(query, true) }
        }

        override suspend fun findVoice(query: String): VoiceProfile? = withContext(Dispatchers.IO) {
            val all = db.voiceProfileDao().allActive()
            all.firstOrNull { it.id == query || it.id.endsWith("-" + query) } ?: all.firstOrNull { it.displayName.contains(query, true) }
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

        override suspend fun listVoiceNames(): List<String> = withContext(Dispatchers.IO) { db.voiceProfileDao().allActive().map { it.displayName } }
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
            if (phase != SessionState.PLAYING && phase != SessionState.MUSIC_ONLY && phase != SessionState.SILENCE) return
            phaseBeforePause = phase
            phase = SessionState.PAUSED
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
                        publish(); advance(); return
                    }
                    phase = target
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
            if (resynth) { synthGen.incrementAndGet(); engine?.cancel(); zipInst?.cancel(); cloudInst?.cancel() }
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
            if (session == null || phase == SessionState.IDLE || phase == SessionState.STOPPED) return
            if (phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE || currentItem?.kind?.let { it != SegmentKind.SPEECH } == true) {
                scope.launch { finishItem(skipped = true, note = "让排队的命令立即生效") }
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
            if (currentItem != null) finishItem(skipped = true, note = "切到只听音乐", advance = false)
            if (session == null) return false
            bedOnly(minutes, "只听音乐 · " + minutes + " 分钟" + (if (bedFull() <= 0.02f) "（底乐音量是 0%，本段临时 60%）" else ""))
            return true
        }


        override suspend fun silence(minutes: Int): Boolean {
            if (session == null) return false
            if (currentItem != null) finishItem(skipped = true, note = "切到留白", advance = false)
            if (session == null) return false
            phaseBeforePause = SessionState.PLAYING
            phase = SessionState.SILENCE
            stopBed()
            speech.repeatMode = Player.REPEAT_MODE_ONE
            speech.setMediaItem(silenceItem("留白", "静享 " + minutes + " 分钟"))
            speech.volume = 1f
            speech.prepare(); speech.play()
            currentItem = QueueItem(UUID.randomUUID().toString(), session!!.id, plan?.revision ?: 1, "silence", schedule.segmentIndex, SegmentKind.SILENCE, plannedMs = minutes * 60_000L, audioState = AudioState.NOT_REQUIRED, status = QueueItemStatus.PLAYING, position = nextPosition(), enqueuedAt = System.currentTimeMillis())
            statusText = "留白 · " + minutes + " 分钟"
            publish()
            startPhaseTimer(minutes * 60_000L)
            log("PLAY", "留白", mapOf("minutes" to minutes))
            return true
        }

        override suspend fun takeover(): Boolean {
            if (session == null) return false
            if (phase != SessionState.TAKEOVER) phaseBeforePause = phase
            phase = SessionState.TAKEOVER
            speech.pause(); music.pause()
            logEvent(PlayEventType.TAKEOVER_BEGIN, currentItem?.materialId, speech.currentPosition)
            publish()
            log("PLAY", "人工接管")
            return true
        }

        override suspend fun stop() {
            stopSpeechOnly()
            stopBed()
            speech.clearMediaItems()
            if (session == null) { phase = SessionState.STOPPED; publish(); return }
            endSession(SessionState.STOPPED)
            log("SESSION", "停止播讲")
        }

        /** 按栏目挑素材：先看本场素材池；池里没有（都在冷却 / 池未含该栏目）就退回素材库全量，插播和试听不该被冷却挡住 */
        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> = withContext(Dispatchers.IO) {
            val fromPool = pool.byCategory[categoryId].orEmpty().filter { it.deletedAt == null }
            val src = if (fromPool.isNotEmpty()) fromPool else db.materialDao().byCategory(categoryId)
            src.shuffled().take(n)
        }

        override suspend fun insertItems(materialIds: List<String>, now: Boolean): Int {
            val s = session ?: return 0
            var pos = nextPosition() + pendingInserts.size
            val items = materialIds.mapNotNull { id ->
                val m = withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: return@mapNotNull null
                QueueItem(UUID.randomUUID().toString(), s.id, plan?.revision ?: 1, "insert", schedule.segmentIndex, SegmentKind.SPEECH, materialId = m.id,
                    audioState = AudioState.PENDING, status = QueueItemStatus.PENDING, position = pos++, enqueuedAt = System.currentTimeMillis())
            }
            pendingInserts.addAll(items)
            if (now && items.isNotEmpty()) { finishItem(skipped = true, note = "被插播打断", advance = false); advance() }
            else publish()
            log("PLAY", "插播入队", mapOf("count" to items.size, "now" to now))
            return items.size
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

        override suspend fun refresh(mode: GenerationMode, categoryId: String?, theme: String?, count: Int): Boolean {
            if (session == null) return false
            val config = AppGraph.settings.llmConfig()
            if (!config.isConfigured) { statusText = "尚未配置 AI 服务：请在「AI 设置」填写 Base URL、模型和 Key"; publish(); return false }
            if (AppGraph.director.hasActive()) { statusText = "已有生成任务进行中"; publish(); return true }
            return refreshContent(mode, categoryId, theme, count, config)
        }

        override suspend fun cancelRefresh(): Boolean = cancelRefresh()

        override fun aiRatio(): Float = settings.aiRatio

        override fun stageRule(key: String) = com.yousheng.live.core.model.StageRules.resolve(settings.profile, key)

        override suspend fun setStage(key: String): Boolean {
            val rule = stageRule(key) ?: return false
            AppGraph.settings.setCraftStage(rule.key)
            stageNow = rule.key
            // 会话进行中切阶段立即生效（权重 / 留白按规则尝试）；没在播时只记住，开播后生效
            val applied = session != null
            if (session != null) {
                for (c in rule.categories) adjustPlan("weights", 0, c, 1)
                // 多留白阶段（StageRule.moreSilence）：补一段 2 分钟静音
                if (com.yousheng.live.core.model.StageRules.isMaking(rule)) adjustPlan("add_silence", 2, "", 0)
                statusText = "直播阶段：" + rule.label + (if (rule.note.isNotBlank()) "（" + rule.note + "）" else "")
            }
            log("STAGE", "切换直播阶段", mapOf("stage" to rule.key, "applied" to applied))
            publish()
            return applied
        }

    /** F-16 试听：独立 MediaPlayer 播放，不进入直播队列；按音色所属引擎合成，播讲中自动暂停/继续。 */
    override suspend fun invalidateCloudVoices() { cloudVoicesStale = true }

    override suspend fun previewVoice(voiceId: String, text: String, force: Boolean): Pair<CommandStatus, String> {
            // 按音色所属引擎合成，不再「静默换成当前引擎的第一个音色」
            val cloud = voiceId.startsWith(CloudTtsEngine.VOICE_ID_PREFIX)
            val eng = (if (cloud) cloudEngine() else zipEngine())
                ?: return CommandStatus.FAILED to (if (cloud) "云端音色需要先在「语音 / 浮窗」页填好硅基流动 API Key" else ZipVoiceTtsEngine.modelStatus(applicationContext).let { (d, miss) ->
                    if (miss.isEmpty()) "本地引擎没就绪（冷却中或内存不足），稍后再试" else "本地模型缺失：" + miss.joinToString(",") + "（" + d.absolutePath + "）"
                })
            // 先有引擎再查音色：新导入的本地音色靠引擎拉起时同步进 voice_profiles
            if (com.yousheng.live.core.data.isLegacyVoiceId(voiceId)) return CommandStatus.FAILED to "这个音色来自已停用的引擎，用不了了，请换一个音色"
            val v = withContext(Dispatchers.IO) { db.voiceProfileDao().byId(voiceId) } ?: run { Log.e(TAG, "试听失败：音色不存在 " + voiceId); return CommandStatus.FAILED to "音色不存在：" + voiceId }
            if (!cloud && !ZipVoiceTtsEngine.voiceUsable(applicationContext, v.id)) {
                Log.e(TAG, "试听失败：参考文本为空或含英文 " + v.id)
                return CommandStatus.FAILED to "「" + v.displayName + "」的参考文本为空或含英文，本地引擎用不了：到「语音 / 浮窗」页改成中文参考文本"
            }
            // 直播进行中：先暂停播讲，试听完自动继续，不再要用户点两次确认
            val resumeAfter = session != null && (phase == SessionState.PLAYING || phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE)
            if (resumeAfter) pause()
            val out = File(File(cacheDir, "preview").apply { mkdirs() }, "voice_" + v.id.replace('/', '_') + ".wav")
            val pv0 = voiceFor(v, eng)
            val pv = eng.listVoices().firstOrNull { it.id == pv0.id }?.let { fv -> pv0.copy(speakerId = fv.speakerId) } ?: pv0
            val pp = partParams(v)
            var err = "试听合成失败，请看运行诊断日志"
            val r = try { eng.synthesize(spoken(text.trim()), TtsParams(pv.speakerId, pv.speed, emotion = pp.first, instruction = pp.second), out) }
            catch (e: com.yousheng.live.engine.tts.TtsException) { Log.e(TAG, "试听合成失败: " + e); err = e.message ?: err; null }
            catch (e: Exception) { Log.e(TAG, "试听合成失败: " + e); null }
                ?: run { if (resumeAfter) scope.launch { resume() }; return CommandStatus.FAILED to err }
            previewPlayer?.release()
            previewPlayer = ExoPlayer.Builder(applicationContext).build().also { ep ->
                ep.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
                ep.setMediaItem(MediaItem.fromUri(Uri.fromFile(out)))
                ep.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED) { ep.release(); previewPlayer = null; if (resumeAfter) scope.launch { resume() } }
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        Log.e(TAG, "试听播放失败", error); ep.release(); previewPlayer = null; if (resumeAfter) scope.launch { resume() }
                    }
                })
                ep.prepare(); ep.play()
            }
            log("PREVIEW", "音色试听", mapOf("voice" to v.id, "engine" to eng.id, "chars" to text.length, "rtf" to "%.2f".format(r.rtf), "pausedPlayback" to resumeAfter))
            val substituted = if (pv.id != v.id) "（" + v.displayName + " 在当前引擎不可用，用 " + pv.displayName + " 代替）" else ""
            return CommandStatus.APPLIED to "正在用「" + pv.displayName + "」" + substituted + "试听（" + text.length + " 字）" + (if (resumeAfter) "，播讲已暂停，试听完自动继续" else "")
        }

        /** 预合成：所选素材排进后台队列逐条合成进缓存（已有当前音色缓存的跳过）；不进队列、不打断播讲，只提前占住前台服务 */
        override suspend fun preSynthesize(ids: List<String>): Pair<CommandStatus, String> {
            val want = ids.distinct().take(60)
            val targets = want.mapNotNull { withContext(Dispatchers.IO) { db.materialDao().byId(it) } }.filter { it.deletedAt == null }
            if (targets.isEmpty()) return CommandStatus.FAILED to "素材不存在或已删除"
            preSynthQueue.addAll(targets.map { it.id })
            preSynthTotal = preSynthQueue.size
            if (preSynthJob?.isActive != true) startPreSynth()
            promoteForeground()
            val cap = if (ids.size > 60) "（一次最多 60 条，已取前 60 条）" else ""
            return CommandStatus.QUEUED to "已加入预合成：" + targets.size + " 条" + cap + "，完成后提示"
        }

        /** 素材试听：合成（走缓存）后用试听播放器放，不进直播队列、不计播放次数；播讲中先暂停、试完自动继续 */
        override suspend fun previewMaterial(materialId: String): Pair<CommandStatus, String> {
            // materialId 可用逗号分隔多条（素材库「随机抽取 N 条试听」），按顺序连播
            val mats = materialId.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                .mapNotNull { withContext(Dispatchers.IO) { db.materialDao().byId(it) } }
            if (mats.isEmpty()) return CommandStatus.FAILED to "素材不存在或已删除"
            val resumeAfter = session != null && (phase == SessionState.PLAYING || phase == SessionState.MUSIC_ONLY || phase == SessionState.SILENCE)
            if (resumeAfter) pause()
            // 试听只合成开头（≤110 字、句末截断），否则一条 300 多字的解读稿要等几分钟才有声音
            val targets = mats.map { it.previewTarget() }
            // 合成放到独立协程：不占着指令互斥锁（否则试听期间「暂停」等指令要等合成完才执行）
            scope.launch {
                // 合成线程用 onDemand 判定「这次合成是用户在等的」：试听同样置位，否则加载完引擎就被当成没人要而中止；补货也会因此让路
                previewing.set(true); onDemand.incrementAndGet()
                val pairs = try { runCatching { targets.map { it to synthesizeMaterial(it) } }.getOrNull() } finally { onDemand.decrementAndGet(); previewing.set(false) }
                    ?.mapNotNull { p -> p.second?.let { p.first to it } }
                if (pairs.isNullOrEmpty()) {
                    if (resumeAfter) scope.launch { resume() }
                    PlaybackLink.emitResult(CommandResult("preview:" + System.currentTimeMillis(), CommandStatus.FAILED, "试听失败：" + (lastSynthError?.takeIf { it != PREEMPTED } ?: "合成失败，请看运行诊断日志")))
                    return@launch
                }
                val m = pairs.first().first; val audio = pairs.first().second; val audios = pairs.map { it.second }
                previewPlayer?.release()
                previewPlayer = ExoPlayer.Builder(applicationContext).build().also { ep ->
                    ep.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
                    ep.setMediaItems(audios.map { MediaItem.fromUri(Uri.fromFile(File(it.path))) })
                    ep.addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_ENDED) { ep.release(); previewPlayer = null; if (resumeAfter) scope.launch { resume() } }
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            Log.e(TAG, "素材试听播放失败", error); ep.release(); previewPlayer = null; if (resumeAfter) scope.launch { resume() }
                        }
                    })
                    ep.prepare(); ep.play()
                }
                log("PREVIEW", "素材试听", mapOf("material" to m.id, "count" to pairs.size, "durationMs" to audios.sumOf { it.durationMs }, "pausedPlayback" to resumeAfter))
                val who = if (pairs.size == 1) "「" + m.title + "」的开头（" + (audio.durationMs / 1000) + " 秒）" else pairs.size.toString() + " 条的开头（" + pairs.joinToString("、") { it.first.title } + "）"
                PlaybackLink.emitResult(CommandResult("preview:" + System.currentTimeMillis(), CommandStatus.APPLIED, "正在试听 " + who + (if (resumeAfter) "，播讲已暂停，试听完自动继续" else "")))
            }
            return CommandStatus.QUEUED to "正在合成试听（" + targets.size + " 条，只读开头），合成好就开始播…"
        }

        override fun setAiRatio(value: Float): Boolean {
            scope.launch { AppGraph.settings.setAiRatio(value) }
            return true
        }

        override suspend fun setFavorite(id: String, fav: Boolean): Boolean {
            withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: return false
            withContext(Dispatchers.IO) { db.materialDao().setFavorite(id, fav) }
            pool = pool.copy(byCategory = pool.byCategory.mapValues { (_, l) -> l.map { if (it.id == id) it.copy(favorite = fav) else it } })
            logEvent(if (fav) PlayEventType.FAVORITE else PlayEventType.BLOCK, id, note = if (fav) "收藏" else "取消收藏")
            publish()
            return true
        }

        override suspend fun blockMaterial(id: String): Boolean {
            val mat = withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: return false
            withContext(Dispatchers.IO) { db.materialDao().softDelete(id, System.currentTimeMillis()) }
            pool = pool.copy(byCategory = pool.byCategory.mapValues { (_, l) -> l.filter { it.id != id } })
            schedule = schedule.copy(playedThisSession = schedule.playedThisSession + id)
            logEvent(PlayEventType.BLOCK, id, note = "屏蔽 " + mat.title)
            if (currentItem?.materialId == id) finishItem(skipped = true, note = "已屏蔽")
            publish()
            return true
        }

        override suspend fun unblockMaterial(id: String): Boolean {
            val mat = withContext(Dispatchers.IO) { db.materialDao().byId(id) } ?: return false
            withContext(Dispatchers.IO) { db.materialDao().update(mat.copy(deletedAt = null)) }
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

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && phase == SessionState.PAUSED) {
                // 通知栏 / 耳机播放键：恢复到暂停前的阶段
                phase = phaseBeforePause
            }
            publish()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "播放错误 " + error.errorCodeName + ": " + error.message)
            scope.launch {
                if (currentItem?.kind == SegmentKind.SPEECH) finishItem(skipped = true, note = "播放错误 " + error.errorCodeName)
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
                NOTIF_FAV -> Command.of(CommandAction.FAVORITE_CURRENT, CommandSource.NOTIFICATION, "value" to "true")
                NOTIF_TAKEOVER -> Command.of(CommandAction.HUMAN_TAKEOVER, CommandSource.NOTIFICATION)
                NOTIF_MUSIC -> Command.of(CommandAction.MUSIC_ONLY, CommandSource.NOTIFICATION, "minutes" to "5")
                else -> null
            }
            cmd?.let { c -> scope.launch { PlaybackLink.emitResult(dispatcher.dispatch(c)) } }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private fun notificationButtons(): List<CommandButton> = listOf(
        CommandButton.Builder(CommandButton.ICON_NEXT).setDisplayName("下一条").setSessionCommand(SessionCommand(NOTIF_NEXT, Bundle.EMPTY)).build(),
        CommandButton.Builder(CommandButton.ICON_HEART_UNFILLED).setDisplayName("收藏").setSessionCommand(SessionCommand(NOTIF_FAV, Bundle.EMPTY)).build(),
        CommandButton.Builder(CommandButton.ICON_STOP).setDisplayName("接管").setSessionCommand(SessionCommand(NOTIF_TAKEOVER, Bundle.EMPTY)).build(),
        CommandButton.Builder(CommandButton.ICON_RADIO).setDisplayName("只听音乐").setSessionCommand(SessionCommand(NOTIF_MUSIC, Bundle.EMPTY)).build(),
    )

    // ------------------------------------------------------------------ 状态与日志

    private suspend fun logEvent(type: PlayEventType, materialId: String?, positionMs: Long = 0, note: String? = null) {
        val sess = session ?: return
        withContext(Dispatchers.IO) { db.playEventDao().insert(PlayEvent(0, sess.id, materialId, type, System.currentTimeMillis(), positionMs, note)) }
    }

    private fun materialById(id: String?): Material? = id?.let { i -> pool.byCategory.values.firstOrNull { l -> l.any { it.id == i } }?.firstOrNull { it.id == i } }

    private fun publish() {
        val sess = session
        val item = currentItem
        val seg = segments.getOrNull(schedule.segmentIndex)
        val mat = materialById(item?.materialId)
        val isSpeech = item?.kind == SegmentKind.SPEECH
        PlaybackLink.publish(
            PlaybackSnapshot(
                phase = phase, planId = plan?.id.orEmpty(), planName = plan?.name.orEmpty(), planRevision = plan?.revision ?: 0,
                segmentName = seg?.let { categoryNames[it.categoryId] ?: it.categoryId }.orEmpty(),
                segmentIndex = schedule.segmentIndex, segmentCount = segments.size,
                title = when {
                    placeholder -> statusText.ifEmpty { plan?.name.orEmpty() }
                    item == null -> plan?.name.orEmpty()
                    isSpeech -> mat?.title.orEmpty()
                    item.kind == SegmentKind.MUSIC -> "只听音乐"
                    else -> "留白"
                },
                subtitle = if (isSpeech && mat != null) listOfNotNull(mat.author?.takeIf { it.isNotBlank() }, categoryNames[mat.categoryId]).joinToString(" · ") else "",
                positionMs = if (isSpeech && !placeholder) speech.currentPosition.coerceAtLeast(0L) else 0L,
                durationMs = if (isSpeech) item?.durationMs ?: 0L else item?.plannedMs ?: 0L,
                voiceId = voice?.id.orEmpty(), voiceName = voice?.displayName.orEmpty(),
                voiceVolume = settings.voiceVolume, musicVolume = settings.musicVolume, autogen = settings.autogen,
                engineReady = cloudCfg?.isConfigured == true || ZipVoiceTtsEngine.isModelReady(applicationContext),   // 云端已配置或本地模型就位
                stockReadyMin = 0, stockTargetMin = STOCK_TARGET_MINUTES,
                sessionId = sess?.id, itemId = item?.id, materialId = item?.materialId,
                favorite = mat?.favorite == true,
                status = statusText,
                stage = stageNow,
            )
        )
        // Media3 只在自身判定需要时刷新媒体通知；在这里主动触发一次，保证通知标题/按钮与实际条目一致。
        // onUpdateNotificationAsync 的失败（例如通知构建异常）会被 Media3 静默吞掉，必须自己记录，否则永远不知道为什么没有通知。
        // publish() 由 500ms 定时器驱动，通知只在真正变化的字段上刷新，否则系统会限流（enqueue rate 过高直接丢弃）。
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
        const val ACTION_START = "com.yousheng.live.action.START"
    private const val FOREGROUND_ID = 1001
    private const val FOREGROUND_CHANNEL = "playback_prepare"
        const val ACTION_STOP = "com.yousheng.live.action.STOP"
        const val EXTRA_PLAN_ID = "planId"
        const val ACTION_PREPARE = "com.yousheng.live.action.PREPARE"
        const val STOCK_TARGET_MINUTES = 30
        const val ATTACK_MS = 250L
        /** 方案可播内容耗尽时每轮底乐垫场的分钟数与最多轮数（补货循环按库存目标工作，云端一条稿子 1–2 分钟就能到） */
        const val EXHAUSTED_WAIT_MIN = 2
        const val MAX_EXHAUSTED_WAITS = 3
        const val RELEASE_MS = 600L
        /** 本地合成过热保护阈值（用户反馈「机身不热却停补货」）：off 不拦 / relaxed ≥ 4 CRITICAL（默认）/ standard ≥ 3 SEVERE；只拦本地引擎 */
        fun pauseStatus(guard: String): Int = when (guard) { "off" -> 99; "standard" -> 3; else -> 4 }
        const val REPLENISH_INTERVAL_MS = 20_000L
        const val ENGINE_IDLE_RELEASE_MS = 10 * 60_000L
        const val CLOUD_COOLDOWN_MS = 45_000L   // 短于最短垫场（1 分钟），垫场结束即可重试
        const val ZIP_COOLDOWN_MS = 45_000L
        /** 云端 TTS 多段合成的并发请求数（服务商 RPM 1000，3 路足够且不抢带宽） */
        const val CLOUD_SYNTH_CONCURRENCY = 3
        private const val NOTIF_NEXT = "yousheng.NEXT"
        private const val NOTIF_FAV = "yousheng.FAVORITE"
        private const val NOTIF_TAKEOVER = "yousheng.TAKEOVER"
        private const val NOTIF_MUSIC = "yousheng.MUSIC_ONLY"
        private val NOTIF_COMMANDS = listOf(NOTIF_NEXT, NOTIF_FAV, NOTIF_TAKEOVER, NOTIF_MUSIC)
    }
}