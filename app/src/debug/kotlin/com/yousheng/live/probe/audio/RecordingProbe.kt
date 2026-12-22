package com.yousheng.live.probe.audio

import com.yousheng.live.engine.audio.WavIo
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import com.yousheng.live.core.diag.ProbeLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 麦克风探针：AudioRecord 16 kHz 单声道 PCM16，实时 RMS/峰值，并记录系统是否把我们静音（isClientSilenced）。
 * 用于 POC-02：直播 App 占用麦克风时，我们能否录到真实声音。
 */
class RecordingProbe(private val context: Context) {
    enum class Source(val api: Int, val label: String) {
        MIC(MediaRecorder.AudioSource.MIC, "MIC"),
        VOICE_RECOGNITION(MediaRecorder.AudioSource.VOICE_RECOGNITION, "VOICE_RECOGNITION"),
        CAMCORDER(MediaRecorder.AudioSource.CAMCORDER, "CAMCORDER"),
        VOICE_COMMUNICATION(MediaRecorder.AudioSource.VOICE_COMMUNICATION, "VOICE_COMMUNICATION"),
    }

    data class State(
        val running: Boolean = false,
        val source: Source = Source.VOICE_RECOGNITION,
        val rmsDb: Double = -120.0,
        val peak: Int = 0,
        val silenced: Boolean = false,
        val elapsedMs: Long = 0,
        val error: String? = null,
        val lastFile: File? = null,
        val lastDurationSec: Float = 0f,
    )

    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_SECONDS = 120
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val running = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private val executor: Executor = Executors.newSingleThreadExecutor()
    private var startAt = 0L
    private var buffer = ShortArray(SAMPLE_RATE * MAX_SECONDS)
    private var bufferLen = 0

    private val recordCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>) {
            val mine = configs.firstOrNull { it.clientAudioSessionId == record?.audioSessionId }
            val silenced = mine?.isClientSilenced ?: false
            if (silenced != _state.value.silenced) {
                ProbeLog.add("RECORD", "本应用录音静音状态变化", mapOf("silenced" to silenced, "configs" to configs.size))
            }
            _state.value = _state.value.copy(silenced = silenced)
        }
    }

    @SuppressLint("MissingPermission")
    fun start(source: Source) {
        if (!running.compareAndSet(false, true)) return
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord.Builder()
                .setAudioSource(source.api)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, SAMPLE_RATE * 2))
                .build()
        } catch (e: Throwable) {
            running.set(false)
            _state.value = State(source = source, error = "创建 AudioRecord 失败: " + e.message)
            ProbeLog.add("RECORD", "创建 AudioRecord 失败", mapOf("source" to source.label, "error" to e.message))
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            running.set(false)
            _state.value = State(source = source, error = "AudioRecord 未初始化 state=" + rec.state)
            ProbeLog.add("RECORD", "AudioRecord 未初始化", mapOf("source" to source.label, "state" to rec.state))
            return
        }
        record = rec
        bufferLen = 0
        startAt = SystemClock.elapsedRealtime()
        runCatching { rec.registerAudioRecordingCallback(executor, recordCallback) }
        _state.value = State(running = true, source = source)
        ProbeLog.add("RECORD", "开始录音", mapOf("source" to source.label, "sessionId" to rec.audioSessionId, "minBuf" to minBuf))
        executor.execute { readLoop(rec, source) }
    }

    private fun readLoop(rec: AudioRecord, source: Source) {
        val chunk = ShortArray(320) // 20 ms
        var window = ShortArray(1600) // 100 ms
        var windowPos = 0
        var lastEmit = 0L
        while (running.get()) {
            val n = rec.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
            if (n <= 0) {
                ProbeLog.add("RECORD", "read 返回异常", mapOf("n" to n))
                break
            }
            if (bufferLen + n <= buffer.size) {
                System.arraycopy(chunk, 0, buffer, bufferLen, n)
                bufferLen += n
            }
            System.arraycopy(chunk, 0, window, windowPos, n)
            windowPos += n
            val now = SystemClock.elapsedRealtime()
            if (windowPos >= window.size || now - lastEmit >= 100) {
                val rms = WavIo.rmsDb(window, 0, windowPos)
                val pk = WavIo.peak(window, 0, windowPos)
                val silenced = runCatching {
                    (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager)
                        .activeRecordingConfigurations.firstOrNull { c -> c.clientAudioSessionId == rec.audioSessionId }?.isClientSilenced
                }.getOrNull() ?: _state.value.silenced
                _state.value = _state.value.copy(rmsDb = rms, peak = pk, silenced = silenced, elapsedMs = now - startAt)
                lastEmit = now
                windowPos = 0
            }
            if (bufferLen >= buffer.size) {
                ProbeLog.add("RECORD", "达到最大时长，自动停止", mapOf("maxSec" to MAX_SECONDS))
                break
            }
        }
        finish(rec, source)
    }

    private fun finish(rec: AudioRecord, source: Source) {
        running.set(false)
        runCatching { rec.unregisterAudioRecordingCallback(recordCallback) }
        runCatching { rec.stop() }
        rec.release()
        record = null
        val file = if (bufferLen > 0) {
            val f = File(File(context.cacheDir, "probe/recordings").apply { mkdirs() }, "rec_" + source.label + "_" + System.currentTimeMillis() + ".wav")
            runCatching { WavIo.write(f, buffer.copyOf(bufferLen), SAMPLE_RATE) }.onFailure { Log.e("YS/RECORD", "写 WAV 失败", it) }
            f
        } else null
        val dur = bufferLen / SAMPLE_RATE.toFloat()
        _state.value = _state.value.copy(running = false, elapsedMs = SystemClock.elapsedRealtime() - startAt, lastFile = file, lastDurationSec = dur)
        ProbeLog.add("RECORD", "录音结束", mapOf("source" to source.label, "sec" to "%.2f".format(dur), "file" to (file?.name ?: "none")))
    }

    fun stop() {
        if (!running.get()) return
        running.set(false)
    }

    /** 取最近一次录音的样本（供 ASR 识别）。 */
    fun lastSamples(): ShortArray = buffer.copyOf(bufferLen)
}