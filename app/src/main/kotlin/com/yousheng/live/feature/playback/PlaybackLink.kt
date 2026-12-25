package com.yousheng.live.feature.playback

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandDispatcher
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.core.model.CommandSource
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.runtime.Immutable
import androidx.compose.material3.SnackbarHostState
import com.yousheng.live.core.model.SegmentKind

/** 播放快照全是不可变值：标 @Immutable 让首页卡片在无关重组时可以跳过（第五轮审计 P3） */
@Immutable
data class PlaybackSnapshot(
    val phase: SessionState = SessionState.IDLE,
    val planId: String = "",
    val planName: String = "",
    val planRevision: Long = 0,
    val segmentName: String = "",
    val segmentIndex: Int = 0,
    val segmentCount: Int = 0,
    val title: String = "",
    val subtitle: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val voiceId: String = "",
    val voiceName: String = "",
    val voiceVolume: Float = 0.75f,
    val musicVolume: Float = 0.20f,
    val autogen: Boolean = true,
    val engineReady: Boolean = false,
    val stockReadyMin: Int = 0,
    val stockTargetMin: Int = 30,
    val sessionId: String? = null,
    val itemId: String? = null,
    val materialId: String? = null,
    val favorite: Boolean = false,
    val status: String = "",
    /** 焕新卡专用状态行（进行中 / 完成结果含条数与主题 / 失败原因）；与 HeroCard 播讲状态 status 分开，避免点焕新看不到结果 */
    val refreshStatus: String = "",
    /** 是否正在焕新 / 写稿预合成：用于「取消」按钮显隐，不再靠 status 文案里有没有「准备」二字猜 */
    val refreshBusy: Boolean = false,
    /** 当前直播阶段 key（StageRules.DEFAULT_KEY 或档案自定义阶段） */
    val stage: String = "",
    /** 当前条目类型：SPEECH / MUSIC / SILENCE，首页据此显示人声进度还是音乐/留白进度 */
    val itemKind: SegmentKind? = null,
    /** 真实「接下来」列表：待播插播（可移除）在前 + 调度器内存预告在后，不含当前正在播的条目与历史僵尸行 */
    val upcoming: List<com.yousheng.live.engine.playback.UpcomingItem> = emptyList(),
)

/** UI / 通知 / 语音只通过这里读状态、投递命令；PlaybackService 是唯一写入者（真相源）。 */
object PlaybackLink {
    val state: StateFlow<PlaybackSnapshot> get() = _state
    private val _state = MutableStateFlow(PlaybackSnapshot())
    val results: SharedFlow<CommandResult> get() = _results
    private val _results = MutableSharedFlow<CommandResult>(extraBufferCapacity = 16)
    private val dispatcher = MutableStateFlow<CommandDispatcher?>(null)

    internal fun publish(s: PlaybackSnapshot) { _state.value = s }
    /** 全应用唯一的消息条宿主：由 MainActivity 统一收集 results 投递，YsScaffold 负责挂在本地 snackbar 上方（不重叠） */
    val snackbar = SnackbarHostState()

    internal fun emitResult(r: CommandResult, sticky: Boolean = false) {
        if (r.message.isBlank()) return
        _results.tryEmit(r)
        // 只有明确要求粘性展示的后台故障才上首页红卡（试听失败等临时结果只走 snackbar，不留下关不掉的红卡）
        if (sticky && r.status == com.yousheng.live.core.model.CommandStatus.FAILED) _notice.value = r.message
    }
    /** 最近一条需要用户处理的失败提示；首页显示，用户看到后 clearNotice() */
    val notice: StateFlow<String?> get() = _notice
    private val _notice = MutableStateFlow<String?>(null)
    fun clearNotice() { _notice.value = null }
    /** 需要用户看到但不是错误的回执（如恢复备份完成）：首页金色提示条，用户看到后 clearInfo() */
    private val _info = MutableStateFlow<String?>(null)
    val info: StateFlow<String?> get() = _info
    fun info(text: String) { _info.value = text }
    fun clearInfo() { _info.value = null }
    internal fun attach(d: CommandDispatcher) { dispatcher.value = d }
    internal fun detach(d: CommandDispatcher) { dispatcher.compareAndSet(d, null) }

    // 控制动作会直接碰 ExoPlayer（必须在主线程）：副机遥控在 socket 线程、探针在 IO 线程调用，统一切到主线程再分发
    // （真机 12-20：遥控 STOP 报 Player is accessed on the wrong thread）
    suspend fun dispatch(c: Command, quiet: Boolean = false): CommandResult? {
        // 服务还没挂上时走 send 拉起服务再投递：浮窗 PTT / 副机遥控在待机冷启动下直接调 dispatch，不能返回 null 后被界面拿解析器的乐观文案冒充「已执行」
        if (dispatcher.value == null) return send(AppGraph.appCtx, c, quiet)
        return withContext(Dispatchers.Main) { dispatcher.value?.dispatch(c) }?.also { if (!quiet) emitResult(it) }
    }
/** 撤销上一条可撤销命令（回执里的 undoToken）；首页 snackbar「撤销」与遥控网页共用 */
suspend fun undo(token: String): CommandResult? {
        val r = withContext(Dispatchers.Main) { dispatcher.value?.undo(token) }
            ?: CommandResult(token, com.yousheng.live.core.model.CommandStatus.FAILED, "这条操作已不能撤销（可能已撤销过，或播放服务已重启）")
        emitResult(r)
        return r
    }
    /** 云端音色表变了：让播放服务下次用云端引擎时重新拉取克隆音色（服务没在跑就不用管，它启动时本来就会拉） */
    suspend fun invalidateCloudVoices() = withContext(Dispatchers.Main) { dispatcher.value?.invalidateCloudVoices() }
    /** 仅通知已运行的播放服务（dispatcher 为 null 说明服务没起，下次开播自然读到新模型/新配置，不为了通知把服务拉起来） */
    suspend fun refreshTtsEngines() = withContext(Dispatchers.Main) { dispatcher.value?.refreshTtsEngines() }
    private val _cloudPreview = MutableStateFlow<CloudPreviewState>(CloudPreviewState.Idle)
    val cloudPreview: StateFlow<CloudPreviewState> get() = _cloudPreview
    internal fun publishCloudPreview(s: CloudPreviewState) { _cloudPreview.value = s }

    /** 云端好声音弹层内试听：不弹全局 snackbar；合成与错误只回报到 [cloudPreview]。 */
    suspend fun startCloudPreview(
        context: Context,
        cfg: com.yousheng.live.engine.tts.CloudTtsConfig,
        voiceRef: String,
        voiceModel: String?,
        label: String,
        text: String,
    ) {
        val app = context.applicationContext
        val d = withContext(Dispatchers.Main) {
            if (dispatcher.value == null) runCatching { prepare(app) }
            val t0 = android.os.SystemClock.uptimeMillis()
            while (dispatcher.value == null && android.os.SystemClock.uptimeMillis() - t0 < 4_000) kotlinx.coroutines.delay(100)
            dispatcher.value
        }
        if (d == null) {
            _cloudPreview.value = CloudPreviewState.Failed("播放服务没能启动：请回首页点一次「开始」后再试")
            return
        }
        withContext(Dispatchers.Main) { d.previewCloudVoice(cfg, voiceRef, voiceModel, label, text) }
    }

    /** 非挂起：关弹层、点「停止试听」或按返回时立即停掉云试听并恢复直播（若直播是被它暂停的） */
    fun stopCloudPreview() {
        kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate).launch {
            withContext(Dispatchers.Main) { dispatcher.value?.stopCloudPreview() }
        }
    }

    /**
     * UI 投递入口：服务没在跑就先把它拉起来（只预加载引擎，不开会话），最多等 4 秒再投递。
     * 永远返回结果而不返回 null——页面不该再出现「播放服务未运行」。
     */
    suspend fun send(context: Context, c: Command, quiet: Boolean = false): CommandResult {
        if (dispatcher.value == null) {
            runCatching { prepare(context) }
            val t0 = android.os.SystemClock.uptimeMillis()
            while (dispatcher.value == null && android.os.SystemClock.uptimeMillis() - t0 < 4_000) kotlinx.coroutines.delay(100)
        }
        val r = withContext(Dispatchers.Main) { dispatcher.value?.dispatch(c) }
            ?: CommandResult(c.id, com.yousheng.live.core.model.CommandStatus.FAILED, "播放服务没能启动：请回到首页点一次「开始」，再到「运行诊断」看日志")
        if (!quiet) emitResult(r)
        return r
    }

    /** 非挂起上下文（浮窗/通知按钮）投递：同样自动拉起服务。 */
    fun dispatchBlocking(action: com.yousheng.live.core.model.CommandAction, args: Map<String, String> = emptyMap(), quiet: Boolean = false) {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch { send(AppGraph.appCtx, Command(action, CommandSource.UI, args = args), quiet = quiet) }
    }

    /** 启动播讲：前台服务由 Media3 在播放开始后自动提升。 */
    fun start(context: Context, planId: String? = null) {
        val i = Intent(context, PlaybackService::class.java).setAction(PlaybackService.ACTION_START)
        planId?.let { i.putExtra(PlaybackService.EXTRA_PLAN_ID, it) }
        ContextCompat.startForegroundService(context, i)
    }

    /** 播放服务是否已挂上调度器（服务在跑） */
    val isAttached: Boolean get() = dispatcher.value != null

    /** 拉起播放服务但不播讲：只预加载引擎，供设置页试听用。 */
    fun prepare(context: Context) {
        context.startService(Intent(context, PlaybackService::class.java).setAction(PlaybackService.ACTION_PREPARE))
    }

    fun stop(context: Context) {
        context.startService(Intent(context, PlaybackService::class.java).setAction(PlaybackService.ACTION_STOP))
    }
}
