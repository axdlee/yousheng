package com.yousheng.live.feature.overlay

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.content.ContextCompat
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.engine.asr.PttRecorder
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.command.LocalCommandParser
import com.yousheng.live.feature.playback.PlaybackLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PttPhase { IDLE, RECORDING, RECOGNIZING }

/**
 * F-20 按住说话：按下 → 权限/能力检查、触觉反馈、暂停播讲并压低音乐、录音；
 * 上滑 → 立即释放并恢复；松手 → 整句识别 → 本地指令引擎 → 统一分发；无声/失败 → 恢复原状态，不猜测执行。
 * 反馈只振动 + 浮窗文字，不语音播报。
 */
object PttController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _phase = MutableStateFlow(PttPhase.IDLE)
    val phase: StateFlow<PttPhase> = _phase
    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message
    private val _level = MutableStateFlow(0f)
    /** 录音电平 0..1（仅 RECORDING 期间更新，其他相位为 0）。 */
    val level: StateFlow<Float> = _level
    private val _silenced = MutableStateFlow(false)
    /** 上一次按住说话是否被系统静音（直播 App 占麦时 Android 静音第二个录音方）：浮窗据此把说话条换成「直播占麦中」的灰色态。 */
    val silenced: StateFlow<Boolean> = _silenced
    @Volatile private var cancelRequested = false
    @Volatile private var pressing = false
    @Volatile private var releaseRequested = false
    private var recorder: PttRecorder? = null
    private val parser get() = LocalCommandParser()

    fun vibrate(context: Context, ms: Long = 40) {
        val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        else @Suppress("DEPRECATION") v.vibrate(ms)
    }

    fun hasMicPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** 预加载 / 释放 ASR（设置页、浮窗打开时调用）。 */
    fun releaseAsr() { scope.launch { withContext(Dispatchers.IO) { AppGraph.asr.release() } } }

    /** 按下：全部检查与录音启动都在协程里做（浮窗主线程不能阻塞等待 DataStore / AudioRecord）。失败原因写入 message。 */
    fun press(context: Context) {
        if (_phase.value != PttPhase.IDLE || pressing) return
        if (!hasMicPermission(context)) { _message.value = "需要麦克风权限，点这里去授权"; return }
        pressing = true
        _silenced.value = false
        releaseRequested = false
        scope.launch {
            try {
                val cfg = AppGraph.settings.pttSettings.first()
                if (!cfg.enabled) { _message.value = "按住说话未开启（语音设置）"; return@launch }
                if (!PttMicService.start(context)) { _message.value = "无法启动麦克风服务（需先回到应用前台）"; return@launch }
                cancelRequested = false
                val rec = PttRecorder(context, cfg.maxSeconds)
                val err = withContext(Dispatchers.IO) { rec.start() }
                if (err != null) { _message.value = err; Log.i(TAG, "start 失败 " + err); return@launch }
                recorder = rec
                rec.onLevel = { l -> _level.value = l }
                if (releaseRequested) {           // 录音就绪前手指已松开：按无声处理，直接恢复
                    recorder = null
                    withContext(Dispatchers.IO) { rec.stop() }
                    PlaybackLink.dispatch(Command(CommandAction.PTT_END, CommandSource.OVERLAY, args = mapOf("restore" to "true")))
                    return@launch
                }
                vibrate(context)
                scope.launch { PlaybackLink.dispatch(Command(CommandAction.PTT_BEGIN, CommandSource.OVERLAY)) }
                _phase.value = PttPhase.RECORDING
                _message.value = "● 录音中，上滑取消"
            } finally { pressing = false }
        }
    }

    /** 手指上滑：标记取消，立即释放并恢复。 */
    fun requestCancel(context: Context) {
        if (_phase.value != PttPhase.RECORDING) return
        cancelRequested = true
        _phase.value = PttPhase.IDLE
        _level.value = 0f
        val rec = recorder
        recorder = null
        scope.launch { withContext(Dispatchers.IO) { rec?.stop() } }
        scope.launch { PlaybackLink.dispatch(Command(CommandAction.PTT_END, CommandSource.OVERLAY, args = mapOf("restore" to "true"))) }
        vibrate(context, 20)
        _message.value = "已取消"
    }

    /** 松手：结束录音 → 识别 → 解析 → 分发。 */
    fun release(context: Context) {
        if (_phase.value != PttPhase.RECORDING) { if (pressing) releaseRequested = true; return }
        val rec = recorder ?: return
        recorder = null
        _level.value = 0f
        _phase.value = PttPhase.RECOGNIZING
        _message.value = "识别中…"
        vibrate(context, 20)
        scope.launch {
            // 任何异常都不能把按住说话卡在「识别中」：finally 里一定发 PTT_END（默认恢复播讲）并回到 IDLE（第十轮审计）
            var restore = true
            try {
            val result = withContext(Dispatchers.IO) { rec.stop() }
            if (result == null || cancelRequested) {
                restore = true
                _message.value = "已取消"
            } else if (result.durationMs < 300 || result.rmsDb < -55.0) {
                // 无声或被系统静音：恢复原状态，不做推测性执行（F-20）
                restore = true
                _silenced.value = result.silenced
                _message.value = if (result.silenced) "麦克风被直播 App 占用，语音不可用；请用浮窗按钮。已恢复播讲" else "没有听到声音，已恢复"
                Log.i(TAG, "无声 durationMs=" + result.durationMs + " rmsDb=" + result.rmsDb + " silenced=" + result.silenced)
            } else {
                val t0 = System.nanoTime()
                val text = withContext(Dispatchers.IO) { AppGraph.asr.load(); AppGraph.asr.recognize(result.samples, result.sampleRate) }.trim()
                val outcome = parser.parse(text, CommandSource.VOICE)
                val ms = (System.nanoTime() - t0) / 1_000_000
                Log.i(TAG, "识别 len=" + text.length + (if (com.yousheng.live.BuildConfig.DEBUG) " text=" + text else "") + " actions=" + outcome.commands.joinToString(",") { it.action.name } + " confirm=" + outcome.needsConfirm + " ms=" + ms + " audioMs=" + result.durationMs)
                if (outcome.needsConfirm || outcome.commands.isEmpty()) {
                    restore = true
                    _message.value = outcome.message
                } else {
                    val results = outcome.commands.map { PlaybackLink.dispatch(it) }
                    restore = results.all { it == null || it.status == CommandStatus.FAILED }
                    _message.value = results.mapNotNull { it }.joinToString("；") { it.message }.ifEmpty { outcome.message }
                }
            }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "按住说话识别流程异常，已恢复原状态", e)
                _message.value = "识别失败，已恢复"
            } finally {
                withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { if (!AppGraph.settings.pttSettings.first().keepAsrLoaded) withContext(Dispatchers.IO) { AppGraph.asr.release() } }
                    runCatching { PlaybackLink.dispatch(Command(CommandAction.PTT_END, CommandSource.OVERLAY, args = mapOf("restore" to restore.toString()))) }
                    _phase.value = PttPhase.IDLE
                    vibrate(context, 15)
                }
            }
        }
    }

    private const val TAG = "YS/PTT"
}
