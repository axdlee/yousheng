package com.yousheng.live.engine.tts

import android.content.Context
import android.util.Log
import com.yousheng.live.engine.tts.moss.MossManifest
import com.yousheng.live.engine.tts.moss.MossTextSplitter
import com.yousheng.live.engine.tts.moss.MossTokenizer
import com.yousheng.live.engine.tts.moss.MossTtsMeta
import com.yousheng.live.engine.tts.moss.OrtGraphNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.random.Random

// 原生侧的图名（同一次 create 内按名索引）
private const val PREFILL = "prefill"
private const val DECODE = "decode"
private const val LOCAL = "local"
private const val CODEC = "codec"

/**
 * MOSS-TTS-Nano（OpenMOSS，Apache-2.0）本地引擎：0.1B 自回归语言模型 + 16 码本音频 tokenizer，18 个官方内置音色，48 kHz。
 * 推理链与官方安卓示例一致：prefill 整段提示 → 每帧先 local_fixed_sampled_frame 采样 16 个码本、再 decode_step 推进 KV →
 * 码序列交声码器 decode_full 出波形。不做语速参数（语速走播放器变速），长稿按官方口径切块再拼接。
 * 会话的创建、推理、关闭互斥，避免释放正在使用的 native 指针。
 */
class MossTtsEngine(private val context: Context, private val numThreads: Int = DEFAULT_THREADS) : TtsEngine, FaultReportingTtsEngine {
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
    private val manifest: MossManifest by lazy { MossManifest.load(context) }

    override suspend fun prepare(): Unit = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (driver != null) return@synchronized
            val (dir, missing) = modelStatus(context)
            if (missing.isNotEmpty()) throw TtsException("MOSS-TTS-Nano 模型缺失：$missing")
            val t0 = System.nanoTime()
            guarded { driver = Driver(dir, manifest, numThreads) }
            Log.i(TAG, "MOSS-TTS-Nano 就绪 loadMs=" + (System.nanoTime() - t0) / 1_000_000 + " threads=" + numThreads.coerceIn(1, 8) + " rate=" + SAMPLE_RATE + " voices=" + manifest.builtinVoices.size)
        }
    }

    override fun listVoices(): List<TtsVoice> = manifest.builtinVoices.mapIndexed { index, v ->
        TtsVoice(voiceId(v.voice), index, voiceName(v), v.lang, if (v.female) "female" else "male")
    }

    override fun capabilities() = TtsCapabilities(id, modelVersion, SAMPLE_RATE, manifest.builtinVoices.size, supportsSpeed = false)

    override suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val active = driver ?: throw TtsException("MOSS-TTS-Nano 未加载")
            cancelled = false
            val start = System.nanoTime()
            guarded {
                val spoken = SpokenText.clean(text).trim()
                if (spoken.isEmpty()) throw TtsException("没有可合成的文本")
                val voices = manifest.builtinVoices
                val voice = voices.getOrNull(params.speakerId) ?: voices.first()
                val chunks = active.splitter.split(spoken)
                val parts = ArrayList<FloatArray>()
                for ((index, chunk) in chunks.withIndex()) {
                    if (cancelled) throw TtsException("已取消")
                    parts += active.synthesizeChunk(chunk, voice, seedFor(chunk, voice.voice))
                    if (index < chunks.lastIndex) parts += FloatArray((SAMPLE_RATE * active.splitter.pauseSeconds(chunk)).toInt())
                }
                val samples = FloatArray(parts.sumOf { it.size })
                var offset = 0
                for (part in parts) {
                    part.copyInto(samples, offset)
                    offset += part.size
                }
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
        lastFaultAt = System.currentTimeMillis()
        throw TtsException("MOSS-TTS-Nano：$lastFault", e)
    }

    /** 同一段文字 + 同一音色固定种子：重合成结果一致，音频缓存失效重算时不会换成另一种读法 */
    private fun seedFor(chunk: String, voice: String): Long = chunk.hashCode().toLong() * 1_000_003L + voice.hashCode()

    override fun cancel() { cancelled = true }
    override fun release() {
        cancel()
        synchronized(lock) {
            val old = driver
            driver = null
            old?.close()
        }
    }

    private class Driver(dir: File, manifest: MossManifest, threads: Int) {
        private val g = OrtGraphNative.create(threads)
        private val meta = MossTtsMeta.load(File(dir, TTS_META))
        private val tokenizer = MossTokenizer.load(File(dir, TOKENIZER).readBytes())
        val splitter = MossTextSplitter({ tokenizer.encodeIds(it).size })
        private val cfg = manifest.ttsConfig
        private val templates = manifest.promptTemplates
        private val nVq = cfg.nVq
        private val rowWidth = nVq + 1
        private val codebook = cfg.audioCodebookSizes.firstOrNull() ?: cfg.audioPadTokenId
        private val maxFrames = manifest.generationDefaults.maxNewFrames
        private val pastInputNames = meta.onnx.decodeInputNames.drop(2)
        private val presentOutputNames = meta.onnx.decodeOutputNames.drop(1)
        private val decodeInputNames = (listOf("input_ids", "past_valid_lengths") + pastInputNames).toTypedArray()
        private val decodeOutputNames = meta.onnx.decodeOutputNames.toTypedArray()
        private val localInputNames = meta.onnx.localInputNames.toTypedArray()
        private val localOutputNames = meta.onnx.localOutputNames.toTypedArray()

        init {
            try {
                OrtGraphNative.load(g, PREFILL, File(dir, FILE_PREFILL).absolutePath)
                OrtGraphNative.load(g, DECODE, File(dir, FILE_DECODE).absolutePath)
                OrtGraphNative.load(g, LOCAL, File(dir, FILE_LOCAL).absolutePath)
                OrtGraphNative.load(g, CODEC, File(dir, FILE_CODEC).absolutePath)
            } catch (t: Throwable) {
                OrtGraphNative.close(g)
                throw t
            }
        }

        /** 一块文本 → 48 kHz 单声道波形 */
        fun synthesizeChunk(text: String, voice: MossManifest.BuiltinVoice, seed: Long): FloatArray {
            val textIds = tokenizer.encodeIds(text)
            if (textIds.isEmpty()) throw TtsException("文本分词为空")
            val rows = buildRows(textIds, voice.promptAudioCodes)
            val seqLen = rows.size
            val flat = IntArray(seqLen * rowWidth)
            rows.forEachIndexed { r, row -> row.copyInto(flat, r * rowWidth) }

            // 1. prefill：整段提示一次过，拿到末步隐状态与全部层的 KV
            OrtGraphNative.run(
                g, PREFILL, arrayOf("input_ids", "attention_mask"), intArrayOf(OrtGraphNative.INT32, OrtGraphNative.INT32),
                arrayOf(intArrayOf(1, seqLen, rowWidth), intArrayOf(1, seqLen)), arrayOf<Any>(flat, IntArray(seqLen) { 1 }),
                intArrayOf(-1, -1), arrayOf("global_hidden") + presentOutputNames,
            )
            OrtGraphNative.adopt(g, DECODE, PREFILL)

            // 2. 逐帧解码：先按隐状态采样 16 个码本，再把这一帧喂回 decode_step 推进 KV
            val seen = Array(nVq) { BooleanArray(codebook) }
            val random = Random(seed)
            val frames = ArrayList<IntArray>()
            var past = seqLen
            while (frames.size < maxFrames) {
                val hidden = OrtGraphNative.lastStep(g, DECODE, 0)
                val mask = IntArray(nVq * codebook)
                for (q in 0 until nVq) {
                    val base = q * codebook
                    for (t in 0 until codebook) if (seen[q][t]) mask[base + t] = 1
                }
                val assistantRandom = floatArrayOf(random.nextDouble().coerceIn(1e-6, 1.0 - 1e-6).toFloat())
                val audioRandom = FloatArray(nVq) { random.nextFloat() }
                OrtGraphNative.run(
                    g, LOCAL, localInputNames,
                    intArrayOf(OrtGraphNative.FLOAT, OrtGraphNative.INT32, OrtGraphNative.FLOAT, OrtGraphNative.FLOAT),
                    arrayOf(intArrayOf(1, hidden.size), intArrayOf(1, nVq, codebook), intArrayOf(1), intArrayOf(1, nVq)),
                    arrayOf(hidden, mask, assistantRandom, audioRandom), intArrayOf(-1, -1, -1, -1), localOutputNames,
                )
                val shouldContinue = OrtGraphNative.outInts(g, LOCAL, 0).firstOrNull() ?: 0
                if (shouldContinue <= 0) break
                val frame = OrtGraphNative.outInts(g, LOCAL, 1)
                if (frame.size < nVq) throw TtsException("MOSS 帧码本数不对：" + frame.size)
                val codes = frame.copyOf(nVq)
                for (q in 0 until nVq) if (codes[q] in 0 until codebook) seen[q][codes[q]] = true
                frames += codes
                val row = IntArray(rowWidth) { i ->
                    when {
                        i == 0 -> cfg.audioAssistantSlotTokenId
                        i - 1 < nVq -> codes[i - 1]
                        else -> cfg.audioPadTokenId
                    }
                }
                // 前两个是本轮新造的张量，其余全是上一轮 present 输出按索引直通（形状/数据留空）
                val n = 2 + pastInputNames.size
                val decodeShapes = Array(n) { i -> if (i == 0) intArrayOf(1, 1, rowWidth) else if (i == 1) intArrayOf(1) else IntArray(0) }
                val decodeData = Array<Any>(n) { i -> if (i == 0) row else if (i == 1) intArrayOf(past) else IntArray(0) }
                val passThrough = IntArray(n) { i -> if (i < 2) -1 else i - 1 }
                OrtGraphNative.run(g, DECODE, decodeInputNames, IntArray(n) { OrtGraphNative.INT32 }, decodeShapes, decodeData, passThrough, decodeOutputNames)
                past++
            }
            if (frames.isEmpty()) throw TtsException("MOSS 没有生成任何音频帧")

            // 3. 声码器：[1,T,16] 码序列 → [1,2,N] 48 kHz，声道平均成单声道
            val t = frames.size
            val codesFlat = IntArray(t * nVq)
            frames.forEachIndexed { i, f -> f.copyInto(codesFlat, i * nVq) }
            OrtGraphNative.run(
                g, CODEC, arrayOf("audio_codes", "audio_code_lengths"), intArrayOf(OrtGraphNative.INT32, OrtGraphNative.INT32),
                arrayOf(intArrayOf(1, t, nVq), intArrayOf(1)), arrayOf<Any>(codesFlat, intArrayOf(t)), intArrayOf(-1, -1), arrayOf("audio", "audio_lengths"),
            )
            val audio = OrtGraphNative.outFloats(g, CODEC, 0)
            val shape = OrtGraphNative.outShape(g, CODEC, 0)
            if (shape.size != 3 || shape[1] < 1 || shape[2] < 1) throw TtsException("MOSS 声码器输出形状不对：" + shape.contentToString())
            val channels = shape[1]
            val perChannel = shape[2]
            val reported = OrtGraphNative.outScalarInt(g, CODEC, 1)
            val length = minOf(perChannel, if (reported > 0) reported else perChannel, audio.size / channels)
            val mono = FloatArray(length)
            for (i in 0 until length) {
                var sum = 0f
                for (c in 0 until channels) sum += audio[c * perChannel + i]
                mono[i] = sum / channels
            }
            return mono
        }

        /** 提示行：文本前缀 → 音色提示帧（每帧一行）→ 文本后缀 + 要读的文本 */
        private fun buildRows(textIds: IntArray, promptCodes: List<IntArray>): Array<IntArray> {
            val prefix = templates.userPromptPrefixTokenIds + cfg.audioStartTokenId
            val suffix = listOf(cfg.audioEndTokenId) + templates.userPromptAfterReferenceTokenIds + textIds.toList() +
                templates.assistantPromptPrefixTokenIds + cfg.audioStartTokenId
            val rows = ArrayList<IntArray>(prefix.size + promptCodes.size + suffix.size)
            for (token in prefix) rows += textRow(token)
            for (codeRow in promptCodes) {
                rows += IntArray(rowWidth) { i ->
                    when {
                        i == 0 -> cfg.audioUserSlotTokenId
                        i - 1 < minOf(codeRow.size, nVq) -> codeRow[i - 1]
                        else -> cfg.audioPadTokenId
                    }
                }
            }
            for (token in suffix) rows += textRow(token)
            return rows.toTypedArray()
        }

        private fun textRow(token: Int) = IntArray(rowWidth) { i -> if (i == 0) token else cfg.audioPadTokenId }

        fun close() = OrtGraphNative.close(g)
    }

    companion object {
        const val ID = "moss-tts-nano"
        const val MODEL_VERSION = "moss-tts-nano-100m-onnx-v1"
        const val DIR_NAME = "moss-tts-nano"
        const val VOICE_PREFIX = "moss:"
        /** 默认音色：中文女声「深夜电台」，与深夜书斋的播讲气质最贴 */
        const val DEFAULT_VOICE = "Lingyu"
        const val SAMPLE_RATE = 48000
        const val DEFAULT_THREADS = 4
        private const val TAG = "YS/TTS"
        const val TTS_META = "tts_browser_onnx_meta.json"
        const val TOKENIZER = "tokenizer.model"
        const val FILE_PREFILL = "moss_tts_prefill.onnx"
        const val FILE_PREFILL_DATA = "moss_tts_global_shared.data"
        const val FILE_DECODE = "moss_tts_decode_step.onnx"
        const val FILE_LOCAL = "moss_tts_local_fixed_sampled_frame.onnx"
        const val FILE_LOCAL_DATA = "moss_tts_local_shared.data"
        const val FILE_CODEC = "moss_audio_tokenizer_decode_full.onnx"
        const val FILE_CODEC_DATA = "moss_audio_tokenizer_decode_shared.data"
        /** 固定音色不需要 encode / local_decoder / local_cached_step，不装这三个图 */
        val REQUIRED = listOf(
            TTS_META, TOKENIZER, FILE_PREFILL, FILE_PREFILL_DATA, FILE_DECODE, FILE_LOCAL, FILE_LOCAL_DATA, FILE_CODEC, FILE_CODEC_DATA,
        )

        fun voiceId(name: String) = VOICE_PREFIX + name
        internal fun voiceName(v: MossManifest.BuiltinVoice): String = if (v.lang == "zh") "模思·" + v.shortName else v.shortName
        internal fun loadManifest(context: Context): MossManifest = MossManifest.load(context)

        fun modelStatus(context: Context): Pair<File, List<String>> {
            val dir = File(context.filesDir, "models/$DIR_NAME")
            return dir to REQUIRED.filter { File(dir, it).length() == 0L }
        }

        fun isModelReady(context: Context) = modelStatus(context).second.isEmpty()
    }
}