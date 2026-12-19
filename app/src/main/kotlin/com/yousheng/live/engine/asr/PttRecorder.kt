package com.yousheng.live.engine.asr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.util.Log
import java.io.ByteArrayOutputStream
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 按住说话录音：AudioRecord 16 kHz 单声道 PCM16，到 maxSeconds 自动结束；
 * 记录 RMS 与系统是否把我们静音（isClientSilenced，麦克风被直播 App 独占时会出现）。
 */
class PttRecorder(private val context: Context, private val maxSeconds: Int = 30) {
    data class Result(
        val samples: ShortArray,
        val sampleRate: Int,
        val durationMs: Long,
        val rmsDb: Double,
        val peak: Int,
        val silenced: Boolean,
    )

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var silenced = false
    private var callback: AudioManager.AudioRecordingCallback? = null
    private val buffer = ByteArrayOutputStream()

    val isRunning: Boolean get() = running
    /** 每 100 ms 回传一次电平（0..1，-60 dB..0 dB 线性映射），供浮窗画波形。 */
    var onLevel: ((Float) -> Unit)? = null

    /** 开始录音；返回 null 表示成功，否则为错误说明。 */
    @SuppressLint("MissingPermission")
    fun start(source: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION): String? {
        if (running) return "正在录音"
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return "AudioRecord.getMinBufferSize 失败: " + minBuf
        buffer.reset()
        silenced = false
        val rec = try {
            AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
        } catch (e: SecurityException) {
            return "没有麦克风权限"
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return "AudioRecord 未初始化 state=" + rec.state + "（麦克风可能被其他应用独占）"
        }
        record = rec
        callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == rec.audioSessionId }
                silenced = mine?.isClientSilenced == true
                Log.i(TAG, "RecordingConfig silenced=" + silenced + " source=" + mine?.clientAudioSource)
            }
        }.also { am.registerAudioRecordingCallback(it, null) }
        rec.startRecording()
        running = true
        thread = Thread({
            val chunk = ShortArray(1600)
            val maxSamples = SAMPLE_RATE * maxSeconds
            var total = 0
            while (running && total < maxSamples) {
                val n = rec.read(chunk, 0, chunk.size)
                if (n <= 0) { Log.i(TAG, "read 返回 " + n + "，停止录音"); break }
                val b = ByteArray(n * 2)
                for (i in 0 until n) { b[2 * i] = (chunk[i].toInt() and 0xFF).toByte(); b[2 * i + 1] = (chunk[i].toInt() shr 8).toByte() }
                buffer.write(b)
                total += n
                var peak = 0
                for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(chunk[i].toInt()))
                onLevel?.invoke(((20 * log10(peak.coerceAtLeast(1) / 32768.0)) + 60.0).div(60.0).coerceIn(0.0, 1.0).toFloat())
            }
            if (total >= maxSamples) Log.i(TAG, "到达 " + maxSeconds + " 秒上限，自动结束")
            running = false
        }, "ptt-record")
        thread?.start()
        return null
    }

    /** 结束并返回录音；没有在录音返回 null。 */
    fun stop(): Result? {
        val rec = record ?: return null
        running = false
        thread?.join(1000)
        callback?.let { (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).unregisterAudioRecordingCallback(it) }
        callback = null
        runCatching { rec.stop() }
        rec.release()
        record = null
        val bytes = buffer.toByteArray()
        val samples = ShortArray(bytes.size / 2) { i -> ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort() }
        var sum = 0.0
        var peak = 0
        for (s in samples) { val v = s.toDouble(); sum += v * v; if (Math.abs(s.toInt()) > peak) peak = Math.abs(s.toInt()) }
        val rms = if (samples.isNotEmpty()) sqrt(sum / samples.size) else 0.0
        val rmsDb = if (rms > 0) 20 * log10(rms / 32768.0) else -120.0
        return Result(samples, SAMPLE_RATE, samples.size * 1000L / SAMPLE_RATE, rmsDb, peak, silenced)
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val TAG = "YS/PttRec"
    }
}
