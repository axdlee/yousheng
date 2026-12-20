package com.yousheng.live.probe.audio

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.os.PowerManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.yousheng.live.MainActivity
import com.yousheng.live.R
import com.yousheng.live.probe.device.SystemMonitor
import com.yousheng.live.probe.model.ModelStore
import com.yousheng.live.probe.tts.Poc09TtsEngine
import com.yousheng.live.probe.report.ProbeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 阶段 00 播放服务：Media3 MediaSessionService + 两个 ExoPlayer。
 * - speechPlayer：播讲（USAGE_MEDIA + CONTENT_TYPE_SPEECH），不自动处理焦点，改为手动 AudioFocusRequest 以记录每次焦点变化；
 * - musicPlayer：背景音乐，不参与焦点，由说话闪避（ducking）协程控制音量。
 * 重点验证 POC-01（直播时能否继续播讲）与 POC-05（闪避/音量/连续播放）。
 */
@UnstableApi
class ProbePlaybackService : MediaSessionService() {
    private lateinit var speechPlayer: ExoPlayer
    private lateinit var musicPlayer: ExoPlayer
    private var mediaSession: MediaSession? = null
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var pausedByFocus = false
    /** 连续合成压测（synth_loop）专用引擎与任务，避免与 UI 的 TTS 实例互相干扰 */
    private var soakEngine: Poc09TtsEngine? = null
    private var soakJob: Job? = null
    private var inForeground = false

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val monitor by lazy { SystemMonitor(this) }
    private val observer by lazy { FocusAndRoutingObserver(this) }
    /** 录音探针由服务持有：直播 App 在前台时，录音必须来自后台服务（POC-02 的真实形态）。 */
    private val recorder by lazy { RecordingProbe(this) }

    var focusPolicy: FocusPolicy = FocusPolicy.OBEY
        private set
    var duckVolume: Float = 0.25f
        private set
    private val speechActive = MutableStateFlow(false)
    private var lastSampleIndex = 0
    val state = MutableStateFlow(State())

    data class State(
        val speechPlaying: Boolean = false,
        val speechReady: Boolean = false,
        val sampleIndex: Int = 0,
        val musicPlaying: Boolean = false,
        val musicVolume: Float = 1f,
        val focusPolicy: FocusPolicy = FocusPolicy.OBEY,
        val duckVolume: Float = 0.25f,
        val speechPositionMs: Long = 0,
        val speechDurationMs: Long = 0,
    )

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val name = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
            AudioManager.AUDIOFOCUS_LOSS -> "LOSS"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "LOSS_TRANSIENT"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "CAN_DUCK"
            else -> "change" + change
        }
        ProbeLog.add("FOCUS", "焦点变化", mapOf("change" to name, "policy" to focusPolicy.name, "speechPlaying" to speechPlayer.isPlaying, "musicPlaying" to musicPlayer.isPlaying, "activeRecordings" to observer.recordings.value.size, "output" to observer.outputDevices.value.joinToString("|")))
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedByFocus) { pausedByFocus = false; speechPlayer.play() }
            }
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (focusPolicy == FocusPolicy.OBEY) {
                    if (speechPlayer.isPlaying || speechPlayer.playWhenReady) pausedByFocus = true
                    speechPlayer.pause()
                    musicPlayer.pause()
                }
            }
        }
    }

    private val speechListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            ProbeLog.add("PLAY", "播讲状态", mapOf("isPlaying" to isPlaying, "reason" to speechPlayer.playbackState, "device" to observer.outputDevices.value.joinToString("|")))
            speechActive.value = isPlaying
            publish()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            ProbeLog.add("PLAY", "播放状态", mapOf("state" to stateName(playbackState)))
            if (playbackState == Player.STATE_ENDED) {
                speechActive.value = false
                ProbeLog.add("PLAY", "播放列表结束")
            }
            publish()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            ProbeLog.add("PLAY", "播放错误", mapOf("error" to error.message))
        }

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) {
            ProbeLog.add("ROUTE", "有效音频属性变化", mapOf("usage" to audioAttributes.usage, "contentType" to audioAttributes.contentType))
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            ProbeLog.add("PLAY", "音频会话 ID", mapOf("sessionId" to audioSessionId))
        }
    }

    private val musicListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            ProbeLog.add("MUSIC", "音乐状态", mapOf("isPlaying" to isPlaying, "volume" to musicPlayer.volume))
            publish()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            ProbeLog.add("MUSIC", "播放错误", mapOf("error" to error.message))
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                ProbeLog.add("ROUTE", "AUDIO_BECOMING_NOISY（拔出耳机），Media3 自动暂停", mapOf("wasPlaying" to speechPlayer.isPlaying))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        registerReceiver(becomingNoisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED)
        val speechAttrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
        speechPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(speechAttrs, /* handleAudioFocus= */ false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        speechPlayer.addListener(speechListener)
        speechPlayer.setMediaItems(ProbeSamples.ALL.map { MediaItem.Builder().setUri(ProbeSamples.assetUri(it.asset)).setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(it.title).setArtist("有声小筑·探针").build()).build() })
        speechPlayer.prepare()

        val musicAttrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        musicPlayer = ExoPlayer.Builder(this).setAudioAttributes(musicAttrs, false).build()
        musicPlayer.addListener(musicListener)
        musicPlayer.setMediaItem(MediaItem.fromUri(ProbeSamples.assetUri(ProbeSamples.MUSIC)))
        musicPlayer.repeatMode = Player.REPEAT_MODE_ONE
        musicPlayer.prepare()

        mediaSession = MediaSession.Builder(this, speechPlayer)
            .setId("probe")
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .setCallback(sessionCallback)
            .setCustomLayout(
                listOf(
                    CommandButton.Builder().setDisplayName("下一首").setIconResId(CommandButton.ICON_NEXT).setSessionCommand(SessionCommand(ProbeCommands.NEXT, Bundle.EMPTY)).build(),
                    CommandButton.Builder().setDisplayName("停止").setIconResId(CommandButton.ICON_STOP).setSessionCommand(SessionCommand(ProbeCommands.STOP, Bundle.EMPTY)).build(),
                )
            )
            .build()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).setChannelName(R.string.notif_channel_playback).build()
        )
        observer.start()
        serviceScope.launch {
            // 说话闪避：播讲开始 250ms 内压低音乐到 duckVolume，播讲停顿后 600ms 恢复
            speechActive.collectLatest { active ->
                if (active) {
                    ProbeLog.add("DUCK", "压低音乐", mapOf("from" to musicPlayer.volume, "to" to duckVolume))
                    rampMusic(musicPlayer.volume, duckVolume, 250)
                } else {
                    delay(200)
                    if (!speechActive.value) {
                        ProbeLog.add("DUCK", "恢复音乐", mapOf("to" to 1f))
                        rampMusic(musicPlayer.volume, 1f, 600)
                    }
                }
            }
        }
        ProbeLog.add("SERVICE", "onCreate", mapOf("samples" to ProbeSamples.ALL.size))
        publish()
    }

    /** 用 ValueAnimator 在主线程按真实时间做音量渐变：真机上按 delay(16) 逐步逼近 250ms 实测耗时 731ms，偏差过大。 */
    private suspend fun rampMusic(from: Float, to: Float, durationMs: Long) {
        val t0 = SystemClock.elapsedRealtime()
        suspendCancellableCoroutine<Unit> { cont ->
            val anim = ValueAnimator.ofFloat(from, to).apply {
                duration = durationMs.coerceAtLeast(1)
                addUpdateListener {
                    musicPlayer.volume = it.animatedValue as Float
                    publish()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (cont.isActive) cont.resume(Unit) {}
                    }
                })
            }
            cont.invokeOnCancellation { anim.cancel() }
            anim.start()
        }
        // 记录实际 ramp 耗时，用于核对闪避攻击/释放是否按 250ms/600ms 落地
        ProbeLog.add("DUCK", "ramp 完成", mapOf("from" to from, "to" to to, "targetMs" to durationMs, "actualMs" to (SystemClock.elapsedRealtime() - t0), "speechPlaying" to speechPlayer.isPlaying))
    }

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            ProbeCommands.ALL.forEach { commands.add(SessionCommand(it, Bundle.EMPTY)) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands.build())
                .build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            handleCommand(customCommand.customAction, args)
            val extras = if (customCommand.customAction == ProbeCommands.STATE) Bundle().apply {
                putBoolean("musicPlaying", musicPlayer.isPlaying)
                putFloat("musicVolume", musicPlayer.volume)
                putString("policy", focusPolicy.name)
                putFloat("duckVolume", duckVolume)
                putBoolean("repeat", speechPlayer.repeatMode == Player.REPEAT_MODE_ALL)
                putBoolean("recRunning", recState.running)
                putString("recSource", recState.source.name)
                putDouble("recRmsDb", recState.rmsDb)
                putInt("recPeak", recState.peak)
                putBoolean("recSilenced", recState.silenced)
                putLong("recElapsedMs", recState.elapsedMs)
                putString("recError", recState.error)
                putString("recLastFile", recState.lastFile?.absolutePath)
                putFloat("recLastDurationSec", recState.lastDurationSec)
            } else Bundle.EMPTY
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, extras))
        }
    }

    private fun handleCommand(action: String, args: Bundle) {
        when (action) {
            ProbeCommands.PLAY_SAMPLE -> playSample(args.getInt("index", 0))
            ProbeCommands.PLAY_FILE -> {
                val path = args.getString("path") ?: return
                speechPlayer.setMediaItem(MediaItem.fromUri("file://" + path))
                speechPlayer.prepare()
                playWithFocus()
            }
            ProbeCommands.NEXT -> playSample((lastSampleIndex + 1) % ProbeSamples.ALL.size)
            ProbeCommands.STOP -> {
                speechPlayer.stop()
                speechPlayer.prepare()
                musicPlayer.pause()
                abandonFocus()
                ProbeLog.add("SERVICE", "停止并释放焦点")
                publish()
            }
            ProbeCommands.MUSIC_START -> {
                musicPlayer.volume = 1f
                musicPlayer.play()
                ProbeLog.add("MUSIC", "开始背景音乐")
            }
            ProbeCommands.MUSIC_STOP -> {
                musicPlayer.pause()
                ProbeLog.add("MUSIC", "停止背景音乐")
            }
            ProbeCommands.SET_FOCUS_POLICY -> {
                focusPolicy = runCatching { FocusPolicy.valueOf(args.getString("policy") ?: "") }.getOrDefault(FocusPolicy.OBEY)
                ProbeLog.add("FOCUS", "切换焦点策略", mapOf("policy" to focusPolicy.name))
            }
            ProbeCommands.RECORD_START -> {
                val src = runCatching { RecordingProbe.Source.valueOf(args.getString("source") ?: "") }.getOrDefault(RecordingProbe.Source.VOICE_RECOGNITION)
                ProbeLog.add("RECORD", "服务开始录音", mapOf("source" to src.name, "activeRecordings" to observer.recordings.value.size))
                recorder.start(src)
            }
            ProbeCommands.RECORD_STOP -> recorder.stop()
            ProbeCommands.STATE -> {} // 由 onCustomCommand 读取 state 组装返回值
            ProbeCommands.SYNTH_LOOP -> startSynthLoop(args)
            ProbeCommands.SET_DUCK_VOLUME -> {
                duckVolume = args.getFloat("volume", 0.25f).coerceIn(0f, 1f)
                ProbeLog.add("DUCK", "设置闪避音量", mapOf("volume" to duckVolume))
            }
            ProbeCommands.SET_REPEAT -> {
                val on = args.getBoolean("repeat")
                speechPlayer.repeatMode = if (on) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
                ProbeLog.add("SERVICE", "列表循环", mapOf("repeat" to on))
            }
        }
        publish()
    }

    /** POC-03 连续合成：adb 驱动，逐次记录 RTF/PSS/温控余量/电池温度/CPU 频率，结束后输出汇总。 */
    private fun startSynthLoop(args: Bundle) {
        soakJob?.cancel()
        val count = args.getInt("count", 30).coerceIn(1, 1000)
        val threads = args.getInt("threads", 4)
        val model = ModelStore.Poc09Model.entries.firstOrNull { it.key == args.getString("model") } ?: ModelStore.Poc09Model.MATCHA
        val sid = args.getInt("sid", 0)
        val gapMs = args.getLong("gapMs", 0)
        soakJob = serviceScope.launch(Dispatchers.IO) {
            val engine = soakEngine ?: Poc09TtsEngine(applicationContext).also { soakEngine = it }
            engine.numThreads = threads
            engine.model = model
            val load = engine.load(monitor)
            if (!load.ok) { ProbeLog.add("SOAK", "模型加载失败", mapOf("error" to load.error)); return@launch }
            ProbeLog.add("SOAK", "开始连续合成", mapOf("count" to count, "threads" to threads, "model" to model.label, "sid" to sid, "gapMs" to gapMs, "loadMs" to load.loadMs))
            val rtfs = ArrayList<Float>(count)
            val headrooms = ArrayList<Float>(count)
            var fails = 0
            repeat(count) { i ->
                val r = engine.synthesize(ProbeCommands.SOAK_TEXT, sid, 1f, monitor)
                if (r.ok) rtfs += r.rtf else fails++
                val m = monitor.sample()
                m.headroomC?.let { headrooms += it }
                ProbeLog.add("SOAK", "合成", mapOf("i" to i + 1, "rtf" to r.rtf, "wallMs" to r.wallMs, "audioSec" to r.durationSec, "pssKb" to m.pssTotalKb, "headroomC" to m.headroomC, "thermalStatus" to m.thermalStatus, "batteryC" to m.batteryTempC, "cpuMHz" to m.cpuCurFreqKHz.map { it / 1000 }, "error" to r.error))
                if (gapMs > 0) delay(gapMs)
            }
            ProbeLog.add("SOAK", "连续合成完成", mapOf("count" to count, "fails" to fails, "rtfAvg" to if (rtfs.isEmpty()) null else rtfs.average(), "rtfMax" to rtfs.maxOrNull(), "rtfMin" to rtfs.minOrNull(), "headroomFirst" to headrooms.firstOrNull(), "headroomMin" to headrooms.minOrNull(), "headroomLast" to headrooms.lastOrNull(), "pssKb" to monitor.sample().pssTotalKb))
        }
    }

    private fun playSample(index: Int) {
        val i = index.coerceIn(0, ProbeSamples.ALL.size - 1)
        lastSampleIndex = i
        speechPlayer.seekTo(i, 0)
        playWithFocus()
        ProbeLog.add("SERVICE", "播放样本", mapOf("index" to i, "title" to ProbeSamples.ALL[i].title, "policy" to focusPolicy.name))
    }

    private fun playWithFocus() {
        val granted = requestFocus()
        if (!granted && focusPolicy == FocusPolicy.OBEY) {
            ProbeLog.add("FOCUS", "未获焦点且策略为遵循，仍尝试播放以观察系统行为")
        }
        pausedByFocus = false
        speechPlayer.play()
    }

    private fun requestFocus(): Boolean {
        val attrs = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .setWillPauseWhenDucked(false)
            .build()
        focusRequest = req
        val res = audioManager.requestAudioFocus(req)
        val granted = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        ProbeLog.add("FOCUS", "请求焦点", mapOf("result" to res, "granted" to granted, "policy" to focusPolicy.name, "activeRecordings" to observer.recordings.value.size))
        return granted
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    /** 支持 adb 驱动：am start-foreground-service -n ... --es cmd play_sample --ei index 0（命令短名见 ProbeCommands.SHORT）。 */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val cmd = intent?.getStringExtra("cmd")
        if (cmd != null) {
            // am start-foreground-service 要求 5s 内 startForeground；Media3 只在会话播放器播放时才提升前台，
            // 仅启动音乐时不会提升，真机实测 40s 后触发 "did not then call Service.startForeground()" ANR
            ensureForegroundForAdb()
            val action = ProbeCommands.SHORT[cmd]
            if (action != null) {
                val args = Bundle().apply {
                    intent.getIntExtra("index", 0).let { putInt("index", it) }
                    intent.getStringExtra("path")?.let { putString("path", it) }
                    intent.getStringExtra("source")?.let { putString("source", it) }
                    intent.getStringExtra("policy")?.let { putString("policy", it) }
                    if (intent.hasExtra("volume")) putFloat("volume", intent.getFloatExtra("volume", 0.25f))
                    if (intent.hasExtra("repeat")) putBoolean("repeat", intent.getBooleanExtra("repeat", false))
                    if (intent.hasExtra("count")) putInt("count", intent.getIntExtra("count", 30))
                    if (intent.hasExtra("threads")) putInt("threads", intent.getIntExtra("threads", 4))
                    if (intent.hasExtra("sid")) putInt("sid", intent.getIntExtra("sid", 3))
                    if (intent.hasExtra("gapMs")) putLong("gapMs", intent.getLongExtra("gapMs", 0L))
                    intent.getStringExtra("variant")?.let { putString("variant", it) }
                }
                ProbeLog.add("ADB", "收到 intent 命令", mapOf("cmd" to cmd, "extras" to args.keySet()?.joinToString(",")))
                handleCommand(action, args)
            }
            return super.onStartCommand(null, flags, startId)
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** Service.startForeground 是 final 不能覆写；这里记录我们自己提升前台的时刻，便于核对 adb 驱动链路。 */
    private fun ensureForegroundForAdb() {
        inForeground = true
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(ADB_CHANNEL_ID, "探针 adb 驱动", NotificationManager.IMPORTANCE_LOW).apply {
            description = "由 adb am start-foreground-service 驱动探针时的占位通知"
        }
        nm.createNotificationChannel(channel)
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, ADB_CHANNEL_ID)
            .setContentTitle("有声小筑探针")
            .setContentText("adb 驱动播放中")
            .setContentIntent(pi)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
        startForeground(ADB_NOTIF_ID, n)
        ProbeLog.add("SERVICE", "adb 驱动：已提升前台", mapOf("notifId" to ADB_NOTIF_ID))
    }

    private val recState get() = recorder.state.value

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    private companion object {
        const val ADB_CHANNEL_ID = "probe_adb"
        const val ADB_NOTIF_ID = 2001 // 避开 Media3 默认通知 id
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        ProbeLog.add("SERVICE", "onTaskRemoved", mapOf("playing" to speechPlayer.isPlaying))
        if (!speechPlayer.isPlaying && !musicPlayer.isPlaying) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        ProbeLog.add("SERVICE", "onDestroy")
        recorder.stop()
        observer.stop()
        soakJob?.cancel()
        soakEngine?.release()
        serviceScope.cancel()
        abandonFocus()
        mediaSession?.run { player.release(); release() }
        mediaSession = null
        musicPlayer.release()
        super.onDestroy()
    }

    private fun publish() {
        // speechPlayer.prepare() 会同步回调 onPlaybackStateChanged → publish()，此时 musicPlayer 可能还没创建
        if (!::speechPlayer.isInitialized || !::musicPlayer.isInitialized) return
        state.value = State(
            speechPlaying = speechPlayer.isPlaying,
            speechReady = speechPlayer.playbackState != Player.STATE_IDLE,
            sampleIndex = lastSampleIndex,
            musicPlaying = musicPlayer.isPlaying,
            musicVolume = musicPlayer.volume,
            focusPolicy = focusPolicy,
            duckVolume = duckVolume,
            speechPositionMs = speechPlayer.currentPosition,
            speechDurationMs = speechPlayer.duration.takeIf { it != C.TIME_UNSET } ?: 0L,
        )
    }

    private fun stateName(s: Int) = when (s) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "state" + s
    }

    @Suppress("unused")
    private fun thermalSnapshot(): String = monitor.sample().headroomText + " bat=" + monitor.sample().batteryText

    @Suppress("unused")
    private fun wakeLockNote(): String = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName).toString()
}