package com.yousheng.live.feature.playback

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.CommandDispatcher
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.core.model.CommandSource
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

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
    /** 当前手作阶段 key（CraftStage），空=默认选材 */
    val stage: String = "",
)

/** UI / 通知 / 语音只通过这里读状态、投递命令；PlaybackService 是唯一写入者（真相源）。 */
object PlaybackLink {
    val state: StateFlow<PlaybackSnapshot> get() = _state
    private val _state = MutableStateFlow(PlaybackSnapshot())
    val results: SharedFlow<CommandResult> get() = _results
    private val _results = MutableSharedFlow<CommandResult>(extraBufferCapacity = 16)
    private val dispatcher = MutableStateFlow<CommandDispatcher?>(null)

    internal fun publish(s: PlaybackSnapshot) { _state.value = s }
    internal fun emitResult(r: CommandResult) { _results.tryEmit(r) }
    internal fun attach(d: CommandDispatcher) { dispatcher.value = d }
    internal fun detach(d: CommandDispatcher) { dispatcher.compareAndSet(d, null) }

    suspend fun dispatch(c: Command): CommandResult? = dispatcher.value?.dispatch(c)?.also { emitResult(it) }

    /** 非挂起上下文（按钮回调）投递：有服务才投，没服务静默忽略。 */
    fun dispatchBlocking(action: com.yousheng.live.core.model.CommandAction, args: Map<String, String> = emptyMap()) {
        dispatcher.value?.let { d -> kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch { d.dispatch(Command(action, CommandSource.UI, args = args))?.also { emitResult(it) } } }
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