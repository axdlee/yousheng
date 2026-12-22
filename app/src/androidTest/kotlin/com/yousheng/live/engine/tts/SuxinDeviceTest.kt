package com.yousheng.live.engine.tts

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.yousheng.live.engine.asr.ParaformerAsrEngine
import com.yousheng.live.engine.model.BundledModels
import com.yousheng.live.engine.audio.WavIo
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/** 使用带模型的 Debug 包，直连生产适配器，不允许调度器回退。 */
class SuxinDeviceTest {
    @Test fun synthesizeAndRecognize() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BundledModels.ensure(context)
        val engine = SuxinLightTtsEngine(context)
        val asr = ParaformerAsrEngine(context)
        try {
            engine.prepare()
            engine.prepare()
            check(engine.isPrepared)
            check(asr.load())
            val texts = listOf("大家好，欢迎收听有声小筑。今天我们一起来读一首唐诗。",
                "床前明月光，疑是地上霜。举头望明月，低头思故乡。",
                "Hello world，今天是2026年，欢迎来到有声小筑。")
            for ((index, text) in texts.withIndex()) {
                val file = File(context.cacheDir, "suxin-$index.wav")
                val result = engine.synthesize(text, TtsParams(0), file)
                val wav = WavIo.read(file)
                check(wav.sampleRate == 22050 && wav.channels == 1 && wav.durationSec in 2f..30f)
                check(wav.samples.any { it > 1000 })
                val transcript = asr.recognize(wav.samples, wav.sampleRate)
                Log.i("YS/SuxinTest", "$index ms=${result.wallMs} duration=${result.durationMs} rtf=${result.rtf} 回识=$transcript")
                check(transcript.length >= 6)
                if (index == 1) check("明月" in transcript && "故乡" in transcript)
            }
        } finally {
            asr.release()
            engine.release()
            check(!engine.isPrepared)
        }
    }
}
