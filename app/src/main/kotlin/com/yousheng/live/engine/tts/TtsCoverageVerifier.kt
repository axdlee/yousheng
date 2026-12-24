package com.yousheng.live.engine.tts

import android.os.SystemClock
import android.util.Log
import com.yousheng.live.engine.asr.AsrEngine
import com.yousheng.live.engine.tts.moss.ChunkVerifier
import kotlinx.coroutines.CancellationException

/**
 * 合成结果回识别校验（ADR 0028 A3 / ADR 0029）：把刚合成的 PCM 按静音分句送 ASR（与按住说话共用 AppGraph.asr，默认 Paraformer），
 * 用 [TtsCoverage] 比对送引擎的文本。ASR 不可用、加载失败、识别异常、什么都没听到，一律放行——校验是兜底，不能反过来把合成拖垮。
 * MOSS 每块都查（块级漏读是它的已知问题）；其它本地引擎只在时长「疑似偏短」时抽查一次（[TtsSanity.suspiciouslyShort]）。
 */
class TtsCoverageVerifier(private val asr: () -> AsrEngine?) : ChunkVerifier {
    override fun verify(text: String, pcm: FloatArray, sampleRate: Int): String? {
        val r = TtsCoverage.readable(text)
        if (r.length < TtsCoverage.MIN_CHARS || TtsCoverage.cjkRatio(r) < TtsCoverage.CJK_MIN) return null
        val engine = try { asr() } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val t0 = SystemClock.elapsedRealtime()
        try {
            if (!engine.isLoaded && !engine.load()) {
                Log.i(TAG, "回识别模型不可用，跳过漏读校验")
                return null
            }
            val heard = StringBuilder()
            val segs = SilenceTrimmer.segments(pcm, sampleRate)
            for (seg in segs) {
                val s = engine.recognize(toShorts(seg), sampleRate)
                if (s.isNotBlank()) heard.append(s)
            }
            val verdict = TtsCoverage.check(text, heard.toString())
            Log.i(TAG, "回识别校验 chars=" + r.length + " segments=" + segs.size + " whole=" + fmt(verdict.whole) +
                " final=" + (verdict.finalCoverage?.let { fmt(it) } ?: "-") + " reason=" + (verdict.reason ?: "-") + " ms=" + (SystemClock.elapsedRealtime() - t0))
            return verdict.reason
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "回识别校验异常，放行: " + e.message)
            return null
        }
    }

    private fun toShorts(x: FloatArray) = ShortArray(x.size) { (x[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }

    private fun fmt(v: Double) = ((v * 100).toLong() / 100.0).toString()

    private companion object {
        const val TAG = "YS/TTS"
    }
}