package com.yousheng.live.feature.playback

import android.app.PendingIntent
import android.content.Intent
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
import com.yousheng.live.core.data.PlanCodec
import com.yousheng.live.core.data.Settings
import com.yousheng.live.core.model.AudioCache
import com.yousheng.live.core.model.AudioState
import com.yousheng.live.core.model.Material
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
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.engine.command.PlaybackControl
import com.yousheng.live.engine.command.VolumeChannel
import com.yousheng.live.engine.inventory.InventoryManager
import com.yousheng.live.engine.scheduler.MaterialPool
import com.yousheng.live.engine.scheduler.ProgramScheduler
import com.yousheng.live.engine.scheduler.ScheduleEvent
import com.yousheng.live.engine.scheduler.ScheduleState
import com.yousheng.live.engine.scheduler.Step
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.CloudTtsEngine
import com.yousheng.live.engine.tts.SoundScriptRenderer
import com.yousheng.live.engine.tts.SpeechPart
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
    @Volatile private var stageNow: String = com.yousheng.live.core.model.CraftStage.SELECT.key
    private var tickerJob: Job? = null
    private var phaseTimer: Job? = null
    private var replenishJob: Job? = null
    private var advanceJob: Job? = null
    private val advanceMutex = Mutex()

    private var engine: TtsEngine? = null
    /** 引擎加载互斥：试听/预加载/合成可能同时要引擎，避免并发加载两份模型 */
    private val engineMutex = kotlinx.coroutines.sync.Mutex()
    /** 崩溃恢复是否已完成：ACTION_START 必须等它，否则会绕过未结束会话直接新开（2026-12-19 真机发现） */
    private val restored = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val onDemand = AtomicBoolean(false)
    private var lastNotifKey = ""
    /** 焕新产物首批音频就绪后，在下一条边界重载素材池（原子切换）。 */
    @Volatile private var poolDirty = false
    /** 按住说话期间为 true：合成循环在条目边界前等待，不起新的 TTS 任务。 */
    @Volatile private var pttHold = false
    private var itemStartedAt = 0L   // 当前条目实际开始时间，用于计算音乐/留白段被跳过时的真实时长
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

    /** 底乐：优先库里第一条内置音乐（会话建立时预取），缺省回落到探针资产。 */
    private fun bedMusic(): MediaItem = bedMusicItem ?: bedMusicFallback()

    private fun bedMusicFallback(): MediaItem =
        MediaItem.Builder().setUri("asset:///probe/music_bed.mp3").setMediaMetadata(MediaMetadata.Builder().setTitle("只听音乐").setArtist("有声小筑").build()).build()

    /** 从库里预取底乐；之后 bedMusic() 可同步调用。 */
    private suspend fun prefetchBedMusic() {
        // 收藏的底乐优先；否则取第一条（内置）
        val path = withContext(Dispatchers.IO) { db.musicAssetDao().all().let { all -> all.firstOrNull { it.favorite } ?: all.firstOrNull() }?.path } ?: return
        bedMusicItem = MediaItem.Builder().setUri(path).setMediaMetadata(MediaMetadata.Builder().setTitle("只听音乐").setArtist("有声小筑").build()).build()
        music.setMediaItem(bedMusicItem!!)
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
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(sessionCallback)
            .setCustomLayout(notificationButtons())
            .build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).setChannelName(R.string.notif_channel_playback).build())
        // Media3 只管理已 addSession 的会话：不加的话媒体通知永远不会替换自建的「正在准备播讲」通知（真机 2026-12-19 09:40 实测）
        mediaSession?.let { addSession(it) }
        dispatcher = CommandDispatcher(control)
        PlaybackLink.attach(dispatcher)
        scope.launch {
            var first = true
            AppGraph.settings.settings.collectLatest { s ->
                settings = s
                cloudCfg = AppGraph.settings.cloudTts.first()
                publish()   // 云端 TTS 配置变化要立刻反映到首页「云端 TTS 已配置/未配置」
                com.yousheng.live.core.model.BroadcasterProfileRuntime.current = s.profile
                applyVolumes()
                if (first) { first = false; restoreIfPossible(); startReplenish(); restored.complete(Unit) }
            }
        }
        Log.i(TAG, "onCreate")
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
        phaseTimer?.cancel(); tickerJob?.cancel(); replenishJob?.cancel(); refreshJob?.cancel()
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
            ?: return log("PLAN", "没有可用方案")
        val segs = PlanCodec.decodeSegments(p.segmentsJson)
        plan = p; segments = segs
        pool = loadPool(segs)
        voice = resolveVoice(p.defaultVoiceId ?: s.voiceId)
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
        withContext(Dispatchers.IO) { for (c in cats) by[c] = db.materialDao().byCategory(c) }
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

    private suspend fun resolveVoice(preferred: String?, hints: List<String> = emptyList()): VoiceProfile? {
        val all = withContext(Dispatchers.IO) { db.voiceProfileDao().all() }
        return com.yousheng.live.engine.tts.VoicePicker.pick(settings.voiceMode, all, preferred, settings.voiceId, hints)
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
                        withContext(Dispatchers.IO) { db.queueDao().upsertAll(listOf(step.item)) }
                        step.events.forEach { ev ->
                            when (ev) {
                                is ScheduleEvent.SegmentChanged -> log("PLAN", "进入栏目", mapOf("from" to ev.from, "to" to ev.to, "category" to segments.getOrNull(ev.to)?.categoryId))
                                is ScheduleEvent.SegmentExhausted -> log("PLAN", "栏目无可用素材，跳过", mapOf("index" to ev.segmentIndex, "category" to ev.categoryId))
                                is ScheduleEvent.CooldownRelaxed -> log("PLAN", "库存不足，放宽冷却", mapOf("category" to ev.categoryId))
                                is ScheduleEvent.RoundRestarted -> { log("PLAN", "本轮素材已全部播过，开始新一轮", mapOf("category" to ev.categoryId)); statusText = "素材已播完一轮，按最久未播继续" }
                                is ScheduleEvent.QuotaRelaxed -> { log("PLAN", "配额放宽", mapOf("category" to ev.categoryId, "reason" to ev.reason)); statusText = ev.reason }
                                is ScheduleEvent.SegmentNotInWindow -> log("PLAN", "不在可用时间段，跳过栏目", mapOf("index" to ev.segmentIndex))
                                is ScheduleEvent.SegmentDeprioritized -> log("PREF", "栏目近期跳过率高，先让位", mapOf("category" to ev.categoryId, "skipRate" to "%.2f".format(ev.skipRate)))
                            }
                        }
                        playItem(step.item)
                    }
                    is Step.Done -> {
                        schedule = step.state
                        log("PLAN", "方案无可播内容", mapOf("reason" to step.reason))
                        statusText = step.reason
                        endSession(SessionState.STOPPED)
                    }
                }
            } finally {
                advanceMutex.unlock()
            }
        }
    }

    private fun nextPosition(): Int = (currentItem?.position ?: -1) + 1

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
                speech.volume = bedFull()
                speech.prepare(); speech.play()
                statusText = "只听音乐 · " + minutes + " 分钟"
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
                    onDemand.set(true)
                    engine?.cancel()
                    val result = synthesizeMaterial(mat)
                    onDemand.set(false)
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
        val meta = MediaMetadata.Builder()
            .setTitle(mat.title)
            .setArtist("有声小筑 · " + (categoryNames[mat.categoryId] ?: "") + " · " + (voice?.displayName ?: ""))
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
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build())
        .build()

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
            if (placeholder) 0L else if (skipped) speech.currentPosition.coerceAtLeast(0L) else (item.durationMs ?: speech.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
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
        return c.takeIf { File(it.path).exists() && it.durationMs > 0 }
    }

    /** 按素材分段合成并用静音拼接（谜语留 3 秒再揭答案；V1.2：有声音剧本时按剧本分段，表演提示按引擎能力降级）。返回 null 表示失败或被抢占。 */
    /** 云端 TTS 请求失败后的冷却：期间不再发请求（断网/限流时每条都等超时等于冷场），由底乐垫场度过 */
    private var cloudCooldownUntil = 0L
    /** 最近一次合成失败的原因（被抢占/取消不算），用于垫场提示与日志 */
    @Volatile private var lastSynthError: String? = null
    /** 连续垫场次数：云端一直不可用时垫场时长逐次加长（1→5 分钟），成功一次即归零 */
    private var cloudBridgeCount = 0
    /** 上一次进入冷却的原因（冷却期内每次垫场都提示） */
    private var cloudLastFault: String = ""
    /** 本地 ZipVoice 的冷却与上次失败原因（ADR 0010） */
    private var zipCooldownUntil = 0L
    private var zipLastFault: String = ""
    private var zipFailLogged = false

    /**
     * 按设置与温控依次尝试引擎（ADR 0010）：auto = 本地 ZipVoice 优先、云端兜底；机身温控 ≥2 且云端已配置时云端优先；
     * zipvoice / cloud 只用指定的一个。任一引擎成功即返回；失败者进入冷却并释放，全部失败交给调用方垫场。
     */
    private suspend fun synthesizeMaterial(mat: Material): AudioCache? {
        val t0 = System.currentTimeMillis()
        lastSynthError = null
        for (useCloud in engineOrder()) {
            val eng = if (useCloud) cloudEngine() else zipEngine()
            if (eng == null) {
                if (lastSynthError == null) lastSynthError = if (useCloud) cloudUnavailableReason() else zipUnavailableReason()
                continue
            }
            val r = synthesizeWith(eng, mat)
            if (r != null) { cloudBridgeCount = 0; return r }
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
                if (lastSynthError != null) { eng.release(); engine = null }
            }
            if (lastSynthError == null) lastSynthError = "合成被抢占"
        }
        return null
    }

    /** 引擎尝试顺序：true = 云端 */
    private fun engineOrder(): List<Boolean> = when (settings.ttsEngine) {
        "zipvoice" -> listOf(false)
        "cloud" -> listOf(true)
        else -> {
            val hot = (monitor.sample().thermalStatus ?: 0) >= THERMAL_PAUSE_STATUS
            if (hot && cloudCfg?.isConfigured == true) listOf(true, false) else listOf(false, true)
        }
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
        for (useCloud in engineOrder()) {
            val eng = if (useCloud) cloudEngine() else zipEngine()
            if (eng != null) return eng
        }
        return null
    }

    /** 音色与引擎不属同一家族时，退到该引擎的第一个音色，避免 speakerId 越界 */
    private fun voiceFor(v: VoiceProfile, eng: TtsEngine): VoiceProfile {
        if (v.engineId.substringBefore('-') == eng.id.substringBefore('-')) return v
        val fv = eng.listVoices().firstOrNull() ?: return v
        return VoiceProfile(id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName, tags = "zh", builtin = true)
    }

    private suspend fun synthesizeWith(eng: TtsEngine, mat: Material): AudioCache? {
        val fixed = voice?.let { voiceFor(it, eng) } ?: eng.listVoices().firstOrNull()?.let { fv ->
            VoiceProfile(id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName, tags = "zh", builtin = true)
        } ?: return null
        // 固定模式用会话音色；随机池用素材 id 做稳定种子；AI 搭配按素材 voiceHint 与标签匹配；随机/AI 搭配选出的音色也过家族校验
        val v = (if (settings.voiceMode == "fixed") fixed else resolveVoice(mat.id, listOfNotNull(mat.voiceHint) + mat.tagList) ?: fixed).let { voiceFor(it, eng) }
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
        val parts = if (eng is ZipVoiceTtsEngine) mergeForLocal(rendered) else rendered
        // 双人对话：素材分段带角色且设置了第二音色时，非「主播」角色用第二音色合成
        val duo = if (parts.any { it.role != null } && settings.duoVoiceId.isNotBlank()) withContext(Dispatchers.IO) { db.voiceProfileDao().byId(settings.duoVoiceId)?.let { voiceFor(it, eng) } } else null
        var mainRole: String? = null
        val target = File(audioDir, mat.id + "_" + v.id + (duo?.let { "_" + it.id } ?: "") + ".wav")
        val tmpDir = File(cacheDir, "tts").apply { mkdirs(); listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 10 * 60_000L }?.forEach { it.delete() } }
        val rate = eng.capabilities().sampleRate.takeIf { it > 0 } ?: 24000
        val chunks = ArrayList<ShortArray>()
        val t0 = System.currentTimeMillis()
        // 角色分配在合成前一次算好（并行时首段角色即主播）
        val roleVoices = parts.map { part ->
            if (duo != null && part.role != null) { if (mainRole == null) mainRole = part.role; if (part.role == mainRole) v else duo } else v
        }
        /** 合成一段并重采样到引擎输出率；失败返回 null。 */
        suspend fun synthPart(i: Int): ShortArray? {
            val part = parts[i]; val roleVoice = roleVoices[i]
            val tmp = File(tmpDir, mat.id + "_" + i + ".wav")
            val pp = partParams(roleVoice)
            val r = try {
                eng.synthesize(part.text, TtsParams(roleVoice.speakerId, ((plan?.speed ?: 1f) * roleVoice.speed * part.speedScale).coerceIn(0.6f, 1.5f), emotion = pp.first, instruction = pp.second), tmp)
            } catch (e: Exception) {
                Log.e(TAG, "合成失败 " + mat.title + ": " + e); null
            }
            if (r == null || !tmp.exists() || tmp.length() < 1000) return null
            val data = withContext(Dispatchers.IO) { WavIo.read(tmp) }
            tmp.delete()
            return if (data.sampleRate == rate) data.samples else WavIo.resample(data.samples, data.sampleRate, rate)
        }
        /** 按序拼入：段音频 + 段间停顿 */
        suspend fun assemble(i: Int, pcm: ShortArray) {
            val part = parts[i]
            chunks += pcm
            if (part.pauseAfterMs > 0 && i < parts.lastIndex) chunks += ShortArray((part.pauseAfterMs * scale * rate / 1000).toInt())
        }
        val aborted = AtomicBoolean(false)
        fun live(): Boolean = onDemand.get() && session != null
        if (parts.size > 1 && eng !is ZipVoiceTtsEngine) {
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
        withContext(Dispatchers.IO) { db.audioCacheDao().upsert(cache) }
        log("TTS", "合成完成", mapOf("engine" to eng.id, "material" to mat.title, "durationMs" to durationMs, "wallMs" to now - t0, "rtf" to "%.2f".format((now - t0).toFloat() / durationMs.coerceAtLeast(1))))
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
    private fun partParams(v: VoiceProfile): Pair<String?, String?> {
        val caps = engine?.capabilities() ?: return null to null
        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(v.params).let { it as? kotlinx.serialization.json.JsonObject } }.getOrNull() ?: return null to null
        fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return s("emotion").takeIf { caps.supportsEmotion } to s("instruction").takeIf { caps.supportsInstruction }
    }

    private var previewPlayer: android.media.MediaPlayer? = null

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
        engine?.takeIf { it is CloudTtsEngine && it.isPrepared }?.let { return it }
        engine?.release(); engine = null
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
        engine = eng
        syncCloudVoices(eng)
        // 云端模式下当前音色切到云端选定的音色（设置里的「音色」），缓存查找按它取键
        voice = pickVoiceFor(eng) ?: voice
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
                id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName,
                tags = old?.tags?.takeIf { it.isNotBlank() } ?: listOfNotNull(fv.lang, "云端", fv.gender).joinToString(","),
                speed = old?.speed ?: cfgSpeed(eng), builtin = true, params = fv.ref ?: "", capabilities = "",
                favorite = old?.favorite ?: false,
            )
        }
        fresh.forEach { dao.upsert(it) }
        existing.keys.filter { k -> fresh.none { it.id == k } }.forEach { k -> dao.deleteById(k) }
    }

    private fun cfgSpeed(eng: CloudTtsEngine): Float = cloudCfg?.speed ?: 1f

    /** 本地 ZipVoice（ADR 0010，主引擎）：模型缺失或冷却期内返回 null；已就绪直接复用。 */
    private suspend fun zipEngine(): TtsEngine? = engineMutex.withLock { zipEngineLocked() }

    private suspend fun zipEngineLocked(): TtsEngine? {
        if (System.currentTimeMillis() < zipCooldownUntil) return null
        engine?.takeIf { it is ZipVoiceTtsEngine && it.isPrepared }?.let { return it }
        val (dir, missing) = ZipVoiceTtsEngine.modelStatus(applicationContext)
        if (missing.isNotEmpty()) {
            if (!zipFailLogged) { log("TTS", "ZipVoice 模型缺失", mapOf("dir" to dir.absolutePath, "missing" to missing)); zipFailLogged = true }
            return null
        }
        engine?.release(); engine = null
        val t0 = System.currentTimeMillis()
        val eng = ZipVoiceTtsEngine(applicationContext)
        try { eng.prepare() } catch (e: Exception) {
            if (!zipFailLogged) { Log.e(TAG, "ZipVoice 初始化失败", e); zipFailLogged = true }
            return null
        }
        zipFailLogged = false
        engine = eng
        syncZipVoices(eng)
        voice = pickVoiceFor(eng) ?: voice
        log("TTS", "引擎就绪", mapOf("engine" to eng.id, "model" to eng.modelVersion, "voice" to voice?.displayName, "voices" to eng.listVoices().size, "loadMs" to (System.currentTimeMillis() - t0)))
        publish()
        return eng
    }

    /** 本地参考音色同步进 voice_profiles（用户导入的收藏/速度保留；已删除的音色移除） */
    private suspend fun syncZipVoices(eng: ZipVoiceTtsEngine) = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        val existing = dao.all().filter { it.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) }.associateBy { it.id }
        val fresh = eng.listVoices().map { fv ->
            val old = existing[fv.id]
            val test = fv.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX)
            VoiceProfile(
                id = fv.id, engineId = eng.id, modelVersion = eng.modelVersion, speakerId = fv.speakerId, displayName = fv.displayName,
                tags = old?.tags?.takeIf { it.isNotBlank() } ?: listOfNotNull(fv.lang, "本地", if (test) "测试基准" else "克隆").joinToString(","),
                speed = old?.speed ?: 1f, builtin = !test, params = "", capabilities = "",
                favorite = old?.favorite ?: false,
            )
        }
        fresh.forEach { dao.upsert(it) }
        existing.keys.filter { k -> fresh.none { it.id == k } }.forEach { k -> dao.deleteById(k) }
    }

    /** 引擎切换后为会话选音色：设置里选的 → 收藏的 → 该引擎自家第一个 → 引擎列表第一个 */
    private suspend fun pickVoiceFor(eng: TtsEngine): VoiceProfile? = withContext(Dispatchers.IO) {
        val dao = db.voiceProfileDao()
        val ids = eng.listVoices().map { it.id }.toSet()
        val all = dao.all().filter { it.id in ids }
        settings.voiceId.takeIf { it.isNotBlank() }?.let { sid -> all.firstOrNull { it.id == sid } }?.let { return@withContext it }
        all.firstOrNull { it.favorite }?.let { return@withContext it }
        all.firstOrNull { it.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) && !it.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) && it.engineId == eng.id }?.let { return@withContext it }
        eng.listVoices().firstOrNull()?.let { fv -> all.firstOrNull { it.id == fv.id } } ?: all.firstOrNull()
    }

    private fun releaseEngineIfIdle() {
        val eng = engine ?: return
        if (!onDemand.get() && lastSynthAt > 0 && System.currentTimeMillis() - lastSynthAt > ENGINE_IDLE_RELEASE_MS && eng.isPrepared) {
            eng.release(); engine = null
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
    private fun refreshContent(mode: GenerationMode, categoryId: String?, theme: String?, count: Int, config: com.yousheng.live.engine.ai.LlmConfig): Boolean {
        if (refreshing()) return true
        refreshJob?.cancel()
        refreshJob = scope.launch {
            statusText = if (mode == GenerationMode.REPLENISH) "正在补充库存…" else "正在准备新内容…"
            publish()
            try {
                val r = AppGraph.director.refresh(
                    mode, categoryId ?: schedule.segments.getOrNull(schedule.segmentIndex)?.categoryId, theme,
                    count = count.coerceIn(1, 10), sessionId = session?.id, config = config, autoReview = settings.aiAutoReview,
                )
                r.onSuccess { out ->
                    statusText = out.job.message ?: ""
                    log("REFRESH", "生成完成", mapOf("mode" to mode, "got" to out.items.size, "rejected" to out.rejected.size, "job" to out.job.id))
                    if (out.items.isNotEmpty() && out.items.all { it.reviewStatus == ReviewStatus.APPROVED }) {
                        var ready = false
                        for (m in out.items) {
                            if (!isActive || onDemand.get()) break
                            while (pttHold && isActive) delay(100)   // 录音期间暂缓新的合成
                            onDemand.set(true)
                            val c = synthesizeMaterial(m)
                            onDemand.set(false)
                            if (c != null) { ready = true; AppGraph.director.markAudioReady(out.job.id) }
                        }
                        if (ready) poolDirty = true
                    }
                }.onFailure { e ->
                    statusText = if (e.message == "已取消") "已取消准备新内容" else "准备新内容失败：" + (e.message ?: e.javaClass.simpleName)
                    log("REFRESH", "失败", mapOf("mode" to mode, "error" to com.yousheng.live.engine.ai.LlmClient.redact(e.message ?: "")))
                }
            } catch (e: Exception) {
                statusText = "准备新内容失败：" + (e.message ?: e.javaClass.simpleName)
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
                val status = monitor.sample().thermalStatus ?: 0
                if (status >= THERMAL_PAUSE_STATUS) {
                    if (statusText.isEmpty()) { statusText = "机身较热，暂停补货"; publish() }
                    releaseEngineIfIdle()
                    continue
                } else if (statusText == "机身较热，暂停补货") { statusText = ""; publish() }
                val segs = segments.filter { it.kind == SegmentKind.SPEECH }
                if (segs.isEmpty()) continue
                val cachedMs = withContext(Dispatchers.IO) { db.audioCacheDao().all().associate { it.materialId to it.durationMs } }
                val report = inventory.report(segs, pool.byCategory, cachedMs)
                // 文本库存不足且原创比例 > 0：交给内容导演补货（自动审核关时产物进「未审核」等人工放行）
                if (settings.aiRatio > 0f && !poolDirty && report.totalReadyMs < report.targetMs && !refreshing()) {
                    val cfg = AppGraph.settings.llmConfig()
                    val last = AppGraph.director.lastJob()
                    if (cfg.isConfigured && (last == null || System.currentTimeMillis() - last.updatedAt > REPLENISH_INTERVAL_MS)) {
                        refreshContent(GenerationMode.REPLENISH, schedule.segments.getOrNull(schedule.segmentIndex)?.categoryId, null, 3, cfg)
                    }
                }
                val batch = inventory.selectBatch(report, pool.byCategory, cachedMs.keys, schedule.segments.getOrNull(schedule.segmentIndex)?.categoryId)
                    .filter { !onDemand.get() }
                for (mat in batch) {
                    if (!isActive || onDemand.get()) break
                    while (pttHold && isActive) delay(100)   // 录音期间暂缓新的合成
                    onDemand.set(true)
                    val r = synthesizeMaterial(mat)
                    onDemand.set(false)
                    if (r == null) break
                }
                publish()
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
            val all = db.voiceProfileDao().all()
            all.firstOrNull { it.id == query || it.id.endsWith("-" + query) } ?: all.firstOrNull { it.displayName.contains(query, true) }
        }

        override suspend fun findVoiceByTags(gender: String?, tag: String?): VoiceProfile? = withContext(Dispatchers.IO) {
            val all = db.voiceProfileDao().all().filter { v ->
                (gender == null || v.tags.split(',').map { it.trim() }.contains(gender)) && (tag == null || v.displayName.contains(tag, true) || v.tags.contains(tag, true))
            }
            // 同样匹配时优先「精选」
            all.firstOrNull { it.tags.contains("精选") } ?: all.firstOrNull()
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

        override suspend fun setVoice(id: String) {
            val v = withContext(Dispatchers.IO) { db.voiceProfileDao().byId(id) } ?: throw IllegalArgumentException("音色不存在：" + id)
            voice = v
            AppGraph.settings.setVoice(v.id)
            log("VOICE", "切换音色", mapOf("voice" to v.id, "name" to v.displayName))
            publish()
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
            phaseBeforePause = SessionState.PLAYING
            phase = SessionState.MUSIC_ONLY
            stopBed()
            speech.repeatMode = Player.REPEAT_MODE_ONE
            speech.setMediaItem(bedMusic())
            speech.volume = bedFull()
            speech.prepare(); speech.play()
            currentItem = QueueItem(UUID.randomUUID().toString(), session!!.id, plan?.revision ?: 1, "music-only", schedule.segmentIndex, SegmentKind.MUSIC, plannedMs = minutes * 60_000L, audioState = AudioState.NOT_REQUIRED, status = QueueItemStatus.PLAYING, position = nextPosition(), enqueuedAt = System.currentTimeMillis())
            statusText = "只听音乐 · " + minutes + " 分钟"
            publish()
            startPhaseTimer(minutes * 60_000L)
            log("PLAY", "只听音乐", mapOf("minutes" to minutes))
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

        override suspend fun pickMaterials(categoryId: String, n: Int): List<Material> =
            pool.byCategory[categoryId].orEmpty().filter { it.deletedAt == null }.shuffled().take(n)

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
            var applied = false
            if (session != null) {
                for (c in rule.categories) if (adjustPlan("weights", 0, c, 1)) applied = true
                // 制作类阶段：真实制作过程多留白，补一段 2 分钟静音
                if (com.yousheng.live.core.model.StageRules.isMaking(rule)) adjustPlan("add_silence", 2, "", 0)
                statusText = "直播阶段：" + rule.label + (if (rule.note.isNotBlank()) "（" + rule.note + "）" else "")
            }
            log("STAGE", "切换直播阶段", mapOf("stage" to rule.key, "applied" to applied))
            publish()
            return applied
        }

    /** F-16 试听：独立 MediaPlayer 播放，不进入直播队列；直播进行中需 force（UI 确认后）。 */
    override suspend fun previewVoice(voiceId: String, text: String, force: Boolean): Pair<CommandStatus, String> {
        if (session != null && phase == SessionState.PLAYING && !force) {
            return CommandStatus.NEED_CONFIRM to "直播进行中：试听会混进直播声音。请先暂停，或点「仍然试听」"
        }
        // 先把引擎拉起来（新导入的本地音色要靠这一步同步进 voice_profiles），再查音色
        val eng = acquireEngine() ?: return CommandStatus.FAILED to "TTS 未就绪（本地模型缺失或云端未配置 Key / 冷却中），请到「语音 / 浮窗」页检查"
        val v = withContext(Dispatchers.IO) { db.voiceProfileDao().byId(voiceId) } ?: return CommandStatus.FAILED to "音色不存在：" + voiceId
        val out = File(File(cacheDir, "preview").apply { mkdirs() }, "voice_" + v.id + ".wav")
        val pv0 = voiceFor(v, eng)
        val pv = eng.listVoices().firstOrNull { it.id == pv0.id }?.let { fv -> pv0.copy(speakerId = fv.speakerId) } ?: pv0
        val pp = partParams(v)
        val r = try { eng.synthesize(text.trim(), TtsParams(pv.speakerId, pv.speed, emotion = pp.first, instruction = pp.second), out) } catch (e: Exception) { Log.e(TAG, "试听合成失败: $e"); null }
            ?: return CommandStatus.FAILED to "试听合成失败，请看运行诊断日志"
        previewPlayer?.release()
        previewPlayer = android.media.MediaPlayer().apply {
            setDataSource(out.absolutePath)
            setOnCompletionListener { it.release(); previewPlayer = null }
            prepare(); start()
        }
        log("PREVIEW", "音色试听", mapOf("voice" to v.id, "chars" to text.length, "rtf" to "%.2f".format(r.rtf)))
        val substituted = if (pv.id != v.id) "（" + v.displayName + " 不属于当前 TTS 引擎，当前用 " + eng.id + " 的默认音色）" else ""
        return CommandStatus.APPLIED to "正在用「" + pv.displayName + "」" + substituted + "试听（" + text.length + " 字）"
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
        const val RELEASE_MS = 600L
        const val THERMAL_PAUSE_STATUS = 2   // PowerManager.THERMAL_STATUS_MODERATE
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