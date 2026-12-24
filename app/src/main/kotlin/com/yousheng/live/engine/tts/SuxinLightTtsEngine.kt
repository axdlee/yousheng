package com.yousheng.live.engine.tts

import android.content.Context
import android.util.Log
import com.yousheng.live.engine.model.ModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private object SuxinNative {
    init { System.loadLibrary("ys_ort") }
    external fun open(path: String, threads: Int): Long
    external fun run(handle: Long, ids: LongArray, speed: Float): FloatArray
    external fun close(handle: Long)
}

/** 自定义 Piper 图已包含声码器。会话的创建、推理、关闭互斥，避免释放正在使用的 native 指针。 */
class SuxinLightTtsEngine(private val context: Context, private val numThreads: Int = DEFAULT_THREADS) : TtsEngine, FaultReportingTtsEngine {
    override val id = ID
    override val modelVersion = MODEL_VERSION
    private val lock = Any()
    @Volatile private var driver: Driver? = null
    override val isPrepared get() = driver != null
    @Volatile private var cancelled = false
    @Volatile override var lastFaultAt = 0L
        private set
    @Volatile override var lastFault: String? = null
        private set

    override suspend fun prepare(): Unit = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (driver != null) return@synchronized
            val (dir, missing) = modelStatus(context)
            if (missing.isNotEmpty()) throw TtsException("Suxin-Light 模型缺失：$missing")
            val extra = extraLexiconLines()
            if (extra.isNotEmpty()) Log.i("YS/TTS", "Suxin 词典合并补充词条 " + extra.size + " 条")
            guarded { driver = Driver(dir, numThreads, extra) }
        }
    }

    override fun listVoices() = listOf(TtsVoice(VOICE_ID, 0, "苏心·轻量", "zh/en"))
    override fun capabilities() = TtsCapabilities(id, modelVersion, SAMPLE_RATE, 1, supportsSpeed = true)

    override suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val active = driver ?: throw TtsException("Suxin-Light 未加载")
            cancelled = false
            val start = System.nanoTime()
            guarded {
                // 英文交给模型读（词典有 11.7 万条英文 IPA），数字仍翻成中文；按官方口径分句、裁静音、交叉淡化后再拼（ADR 0027）
                val localized = SpokenText.localize(text, spellEnglish = false)
                val speed = effectiveSpeed(params.speed)
                // 句末停顿按全局倍率补（A2 节奏统一）
                val samples = SuxinStitcher.synthesizeLong(localized, SAMPLE_RATE, (SentencePacing.SENTENCE_MS * params.pauseScale).toInt()) { sentence ->
                    if (cancelled) throw TtsException("已取消")
                    // 一句一次送模型（官方分句最长 120 字）；句内不再逢标点硬切，只有超过音素上限才兜底切开
                    val chunks = active.frontend.encode(sentence).map { active.run(it, speed) }
                    val pcm = FloatArray(chunks.sumOf { it.size })
                    var offset = 0
                    for (chunk in chunks) {
                        chunk.copyInto(pcm, offset)
                        offset += chunk.size
                    }
                    pcm
                }
                if (cancelled) throw TtsException("已取消")
                writeLocalSpeech(target, samples, SAMPLE_RATE, (System.nanoTime() - start) / 1_000_000)
            }
        }
    }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: TtsException) {
        throw e
    } catch (e: Throwable) {
        if (e !is Exception && e !is LinkageError) throw e
        lastFault = (e.message ?: e.javaClass.simpleName).take(240)
        lastFaultAt = android.os.SystemClock.elapsedRealtime()
        throw TtsException("Suxin-Light：$lastFault", e)
    }

    /** Suxin 的默认基准语速略慢于通用 1.0×；用户在方案/音色中调节的 speed 仍按比例生效。 */
    private fun effectiveSpeed(userSpeed: Float): Float = (userSpeed * DEFAULT_SPEED).coerceIn(0.5f, 2f)

    override fun cancel() { cancelled = true }
    override fun release() {
        cancel()
        synchronized(lock) {
            val old = driver
            driver = null
            old?.close()
        }
    }

    /** ZipVoice 口径的补充词典（assets/tts/lexicon-extra.txt）转成 Suxin 三符号格式后追加到模型词典之后，同名后者覆盖 */
    private fun extraLexiconLines(): List<String> = runCatching {
        context.assets.open("tts/lexicon-extra.txt").bufferedReader().useLines { SuxinLexicon.fromZipVoiceLines(it) }
    }.getOrDefault(emptyList())

    private class Driver(dir: File, threads: Int, extraLexicon: List<String>) {
        val frontend = SuxinFrontend.load(dir, extraLexicon)
        private val handle = SuxinNative.open(File(dir, MODEL_FILE).absolutePath, threads.coerceIn(1, 8))
        fun run(ids: LongArray, speed: Float) = SuxinNative.run(handle, ids, speed.coerceIn(0.5f, 2f))
        fun close() = SuxinNative.close(handle)
    }

    companion object {
        const val ID = "suxin-light"
        // v3：英文走模型词典（不再拆字母 / 丢词）+ 官方分句与拼接（ADR 0027）——旧缓存按版本作废重合成
        const val MODEL_VERSION = "suxin-light-int8-4"   // 4：句末停顿按全局倍率补 350 ms（A2），旧缓存作废重合成
        const val MODEL_DIR = "suxin-light"
        const val VOICE_ID = "sx:light"
        const val SAMPLE_RATE = 22050
        const val DEFAULT_THREADS = 4
        const val DEFAULT_SPEED = 0.88f
        private const val MODEL_FILE = "model.int8.onnx"
        private val REQUIRED = listOf(MODEL_FILE, "tokens.txt", "lexicon.txt")

        fun modelStatus(context: Context): Pair<File, List<String>> {
            // 与 ZipVoice 同口径：内部 files/ 优先，其次 adb push 推到的外部私有目录（只查内部会把推好的模型报成全缺）
            val candidates = ModelStore.modelRoots(context).map { File(it, "models/$MODEL_DIR") }
            val ready = candidates.firstOrNull { d -> d.isDirectory && REQUIRED.all { File(d, it).length() > 0L } }
            if (ready != null) return ready to emptyList()
            val dir = candidates.firstOrNull { it.isDirectory } ?: candidates.first()
            return dir to REQUIRED.filter { File(dir, it).length() == 0L }
        }

        fun isModelReady(context: Context) = modelStatus(context).second.isEmpty()
    }
}
