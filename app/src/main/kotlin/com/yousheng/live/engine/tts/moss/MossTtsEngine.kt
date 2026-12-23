package com.yousheng.live.engine.tts.moss

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.yousheng.live.engine.model.ModelPackages
import com.yousheng.live.engine.tts.FaultReportingTtsEngine
import com.yousheng.live.engine.tts.NumberSpeech
import com.yousheng.live.engine.tts.SynthesisResult
import com.yousheng.live.engine.tts.TtsCapabilities
import com.yousheng.live.engine.tts.TtsEngine
import com.yousheng.live.engine.tts.TtsException
import com.yousheng.live.engine.tts.TtsParams
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.writeLocalSpeech
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

/**
 * MOSS-TTS-Nano-100M（OpenMOSS 官方 ONNX，固定采样路径）：LLM 式语音模型，18 个内置音色靠「提示音频码」选定，不克隆、不吃参考音频。
 * 推理 = prefill（提示模板 + 音色提示码 + 文本）→ 逐帧 [采样一帧 16 个码本 → decode_step 推进一步 KV] → 声码器 decode_full 解成 48 kHz；
 * 全部走 ys_ort（OrtGraphNative），KV cache 在原生侧按索引直通，只有小张量过 JNI。
 * 模型权重（global_shared 441 MB + local_shared 230 MB + 声码器 44 MB）由模型包按需下载，不进 APK。
 */
class MossTtsEngine(private val context: Context, private val numThreads: Int = DEFAULT_THREADS) : TtsEngine, FaultReportingTtsEngine {
    override val id = ID
    override val modelVersion = MODEL_VERSION
    private var graph = 0L
    private var tokenizer: MossTokenizer? = null
    private var manifest: MossManifest? = null
    private var meta: MossTtsMeta? = null
    private var voices: List<MossManifest.BuiltinVoice> = emptyList()
    // 原生侧的图输出跨调用共享（prefill → decode 直通、KV cache 留在原生），加载 / 合成 / 释放必须串行，否则两路合成会互相释放对方在用的张量
    private val nativeLock = Any()
    override val isPrepared: Boolean get() = graph != 0L && tokenizer != null && manifest != null
    // 取消用代次而不是布尔（与 ZipVoice / Matcha 相同）：布尔得在每次合成开头复位，等原生锁的那一路会把前一路刚收到的取消清掉（复审 M11）
    private val cancelGen = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile override var lastFaultAt = 0L
        private set
    @Volatile override var lastFault: String? = null
        private set

    override suspend fun prepare() = withContext(Dispatchers.IO) {
        if (isPrepared) return@withContext
        val st = modelStatus(context)
        if (!st.ready) throw TtsException("MOSS-TTS-Nano 模型缺失：" + st.missing.joinToString(",") + "（" + st.dir.absolutePath + "）")
        val t0 = SystemClock.elapsedRealtime()
        val m = MossManifest.load(context)
        val tk = MossTokenizer.load(File(st.dir, FILE_TOKENIZER).readBytes())
        val mt = runCatching { MossTtsMeta.load(File(st.dir, FILE_TTS_META)) }.getOrNull()
        synchronized(nativeLock) {
            if (graph != 0L) return@withContext // 并发 prepare 只加载一份
            val g = OrtGraphNative.create(numThreads)
            try {
                OrtGraphNative.load(g, PREFILL, File(st.dir, FILE_PREFILL).absolutePath)
                OrtGraphNative.load(g, DECODE, File(st.dir, FILE_DECODE_STEP).absolutePath)
                OrtGraphNative.load(g, FRAME, File(st.dir, FILE_FRAME).absolutePath)
                OrtGraphNative.load(g, CODEC, File(st.dir, FILE_DECODE_FULL).absolutePath)
            } catch (e: Throwable) {
                OrtGraphNative.close(g)
                throw e
            }
            graph = g
            tokenizer = tk
            manifest = m
            meta = mt
            voices = m.builtinVoices.filter { it.promptAudioCodes.isNotEmpty() }
            Log.i(TAG, "MOSS-TTS-Nano 就绪 loadMs=" + (SystemClock.elapsedRealtime() - t0) + " threads=" + numThreads + " voices=" + voices.size)
            Unit
        }
    }

    override fun listVoices(): List<TtsVoice> = voices.mapIndexed { i, v ->
        TtsVoice(VOICE_ID_PREFIX + v.voice, i, prettyName(v), v.lang, if (v.female) "female" else "male")
    }

    override fun capabilities() = TtsCapabilities(id, modelVersion, SAMPLE_RATE, voices.size, supportsSpeed = false)

    override suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult = withContext(Dispatchers.IO) {
        // 分词前做数字读法归一（BPE 会把 1234 切成 [12,3,4] 碎片导致逐位念）；只动数字，英文单词原样保留，展开后再按 75 token 切块
        val clean = NumberSpeech.normalize(text)
        if (clean.isEmpty()) throw TtsException("空文本")
        // 帧循环里没有挂起点：协程取消只能靠 isActive 每步检查，抛 CancellationException 原样上抛（不算引擎故障）
        val job = coroutineContext[Job]
        val myGen = cancelGen.get()
        val t0 = SystemClock.elapsedRealtime()
        try {
            val parts = synchronized(nativeLock) {
                // handle 的读取与分块循环都在原生锁内：release() 也在锁内清字段并 close，锁外读到的 handle 可能已被释放
                val g = graph
                val tk = tokenizer
                val m = manifest
                if (g == 0L || tk == null || m == null) throw TtsException("MOSS-TTS-Nano 未加载")
                // 等锁期间被 cancel() 过：不再开跑
                if (cancelGen.get() != myGen) throw CancellationException("已取消")
                // 下标越界直接报错，不静默退回第一个音色（那是另一个人的声音，2026-12-23 复审 H4）
                val voice = voices.getOrNull(params.speakerId) ?: throw TtsException("MOSS-TTS-Nano 音色 #" + params.speakerId + " 不存在（内置音色 " + voices.size + " 个）")
                val splitter = MossTextSplitter({ tk.encodeIds(it).size })
                val chunks = splitter.split(clean)
                val acc = ArrayList<FloatArray>()
                for ((ci, chunk) in chunks.withIndex()) {
                    val pcm = synthesizeChunk(g, tk, m, voice, chunk) { job?.isActive != false && cancelGen.get() == myGen }
                    if (pcm.isNotEmpty()) acc += pcm
                    // 块间停顿按官方口径补静音，交给后处理统一压底噪
                    if (ci < chunks.lastIndex) acc += FloatArray((splitter.pauseSeconds(chunk) * SAMPLE_RATE).toInt())
                }
                acc
            }
            val total = parts.sumOf { it.size }
            if (total == 0) throw TtsException("合成结果为空")
            val pcm = FloatArray(total)
            var offset = 0
            for (p in parts) { p.copyInto(pcm, offset); offset += p.size }
            writeLocalSpeech(target, pcm, SAMPLE_RATE, SystemClock.elapsedRealtime() - t0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TtsException) {
            throw e
        } catch (e: Throwable) {
            lastFaultAt = SystemClock.elapsedRealtime()
            lastFault = e.message?.take(200) ?: e.javaClass.simpleName
            throw TtsException("MOSS-TTS-Nano 合成失败: " + lastFault, e)
        }
    }

    /** 一段（≤75 token）文本 → 48 kHz 单声道 PCM */
    private fun synthesizeChunk(g: Long, tk: MossTokenizer, m: MossManifest, voice: MossManifest.BuiltinVoice, chunk: String, active: () -> Boolean): FloatArray {
        val cfg = m.ttsConfig
        val rowWidth = cfg.nVq + 1
        val textIds = tk.encodeIds(chunk)
        val prefix = m.promptTemplates.userPromptPrefixTokenIds + cfg.audioStartTokenId
        val suffix = intArrayOf(cfg.audioEndTokenId) +
            m.promptTemplates.userPromptAfterReferenceTokenIds +
            textIds +
            m.promptTemplates.assistantPromptPrefixTokenIds +
            intArrayOf(cfg.audioStartTokenId)
        val rows = ArrayList<IntArray>(prefix.size + voice.promptAudioCodes.size + suffix.size)
        for (t in prefix) rows += textRow(t, cfg, rowWidth)
        for (code in voice.promptAudioCodes) rows += audioRow(code, cfg.audioPadTokenId, cfg.audioUserSlotTokenId, rowWidth)
        for (t in suffix) rows += textRow(t, cfg, rowWidth)
        val seq = rows.size
        val inputIds = IntArray(seq * rowWidth)
        var offset = 0
        for (r in rows) for (v in r) inputIds[offset++] = v

        val outNames = presentNames()
        OrtGraphNative.run(
            g, PREFILL, PREFILL_IN, intArrayOf(OrtGraphNative.INT32, OrtGraphNative.INT32),
            arrayOf(intArrayOf(1, seq, rowWidth), intArrayOf(1, seq)), arrayOf(inputIds, IntArray(seq) { 1 }),
            intArrayOf(-1, -1), outNames,
        )
        // prefill 的 present 整组交给 decode_step 当 past（零拷贝）
        OrtGraphNative.adopt(g, DECODE, PREFILL)
        var hidden = OrtGraphNative.lastStep(g, DECODE, 0)

        val decodeIn = pastInputNames()
        val kvCount = decodeIn.size - 2
        // past_key_i / past_value_i 直接用本图上一轮第 i+1 个输出（present_key_i / present_value_i）
        val passThrough = IntArray(decodeIn.size) { if (it < 2) -1 else it - 1 }
        val inTypes = IntArray(decodeIn.size) { if (it < 2) OrtGraphNative.INT32 else OrtGraphNative.FLOAT }
        val inShapes = Array(decodeIn.size) { if (it == 0) intArrayOf(1, 1, rowWidth) else if (it == 1) intArrayOf(1) else IntArray(0) }
        // 各码本尺寸不一致时采样出的码会按错误的词表偏移被 mask；官方包是统一的，留一道闸
        val sizes = cfg.audioCodebookSizes
        if (sizes.any { it != sizes.first() }) throw TtsException("MOSS 码本尺寸不一致: " + sizes.joinToString(","))
        val codebook = sizes.firstOrNull() ?: 1024
        val seen = Array(cfg.nVq) { BooleanArray(codebook) }
        // 种子固定：同一文本同一音色得到同一份音频，缓存才可靠
        val random = java.util.Random((chunk.hashCode().toLong() shl 32) xor voice.voice.hashCode().toLong())
        val frames = ArrayList<IntArray>()
        var pastLength = seq
        for (step in 0 until m.generationDefaults.maxNewFrames) {
            if (!active()) throw CancellationException("已取消")
            val seenMask = IntArray(cfg.nVq * codebook)
            for (q in 0 until cfg.nVq) {
                val base = q * codebook
                for (t in 0 until codebook) if (seen[q][t]) seenMask[base + t] = 1
            }
            val assistantU = floatArrayOf(random.nextDouble().coerceIn(1e-6, 1.0 - 1e-6).toFloat())
            val audioU = FloatArray(cfg.nVq) { random.nextDouble().coerceIn(1e-6, 1.0 - 1e-6).toFloat() }
            OrtGraphNative.run(
                g, FRAME, FRAME_IN,
                intArrayOf(OrtGraphNative.FLOAT, OrtGraphNative.INT32, OrtGraphNative.FLOAT, OrtGraphNative.FLOAT),
                arrayOf(intArrayOf(1, hidden.size), intArrayOf(1, cfg.nVq, codebook), intArrayOf(1), intArrayOf(1, cfg.nVq)),
                arrayOf<Any>(hidden, seenMask, assistantU, audioU), intArrayOf(-1, -1, -1, -1), FRAME_OUT,
            )
            if (OrtGraphNative.outInts(g, FRAME, 0)[0] <= 0) break
            val frame = OrtGraphNative.outInts(g, FRAME, 1)
            frames += frame.copyOf(cfg.nVq)
            for (q in 0 until min(cfg.nVq, frame.size)) if (frame[q] in 0 until codebook) seen[q][frame[q]] = true
            val inData = arrayOf<Any>(audioRow(frame, cfg.audioPadTokenId, cfg.audioAssistantSlotTokenId, rowWidth), intArrayOf(pastLength), *Array(kvCount) { IntArray(0) })
            OrtGraphNative.run(g, DECODE, decodeIn, inTypes, inShapes, inData, passThrough, outNames)
            pastLength += 1
            hidden = OrtGraphNative.lastStep(g, DECODE, 0)
        }
        if (frames.isEmpty()) return FloatArray(0)
        // 码序列留痕：Mac 端离线复算声码器（对比整块 / 分窗 / 流式解码）时直接用它
        // 留痕量不小（每块约 10 行 × 2.6 KB），默认不打印：需要时 adb shell setprop log.tag.YS/TTS VERBOSE
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "frames=" + frames.size)
            // logcat 单行上限约 4 KB，每 40 帧一行
            frames.chunked(40).forEachIndexed { i, part -> Log.v(TAG, "codes[$i]=" + part.joinToString(";") { it.joinToString(",") }) }
        }
        return decodeAudio(g, frames, cfg.nVq)
    }

/**
     * 声码器：按窗解码后拼接。decode_full 的内存与耗时随帧数超线性增长（Mac 实测 25 帧 170 MB / 0.05 s，375 帧 4 GB / 22 s），
     * 30 s 一块整块解会被 lmkd 杀；每窗 25 帧（2 s）并带 16 帧左侧上下文，解完丢掉上下文段。
     * 与整块解码相比波形相关 0.98–0.99，窗边跳变低于信号自身 p99.9（见 docs/testing/evidence/2026-12-22/moss-codec-ab）。
     */
    private fun decodeAudio(g: Long, frames: List<IntArray>, nVq: Int): FloatArray {
        val n = frames.size
        if (n <= CODEC_WINDOW + CODEC_CONTEXT) return decodeAudioOnce(g, frames, 0, n, nVq)
        val parts = ArrayList<FloatArray>()
        var pos = 0
        while (pos < n) {
            val end = minOf(n, pos + CODEC_WINDOW)
            val begin = maxOf(0, pos - CODEC_CONTEXT)
            val pcm = decodeAudioOnce(g, frames, begin, end, nVq)
            // 每窗按自己的样本数裁掉左侧上下文段（声码器输出长度对窗长不是严格线性，首窗的每帧样本数不能套到后面）
            val drop = if (pos > begin && end > begin) (pcm.size.toLong() * (pos - begin) / (end - begin)).toInt().coerceIn(0, pcm.size) else 0
            parts += if (drop > 0) pcm.copyOfRange(drop, pcm.size) else pcm
            pos = end
        }
        val total = parts.sumOf { it.size }
        val out = FloatArray(total)
        var offset = 0
        for (p in parts) {
            p.copyInto(out, offset)
            offset += p.size
        }
        return out
    }

    /** 声码器 decode_full 一次：frames[from, to) → [1, n, nVq] 码 → 多通道波形取平均 */
    private fun decodeAudioOnce(g: Long, frames: List<IntArray>, from: Int, to: Int, nVq: Int): FloatArray {
        val n = to - from
        val codes = IntArray(n * nVq)
        var offset = 0
        for (i in from until to) for (q in 0 until nVq) codes[offset++] = frames[i][q]
        OrtGraphNative.run(
            g, CODEC, CODEC_IN, intArrayOf(OrtGraphNative.INT32, OrtGraphNative.INT32),
            arrayOf(intArrayOf(1, n, nVq), intArrayOf(1)), arrayOf(codes, intArrayOf(n)), intArrayOf(-1, -1), CODEC_OUT,
        )
        val shape = OrtGraphNative.outShape(g, CODEC, 0)
        val buf = OrtGraphNative.outFloats(g, CODEC, 0)
        val channels = shape.getOrElse(1) { 1 }.coerceAtLeast(1)
        val stride = shape.getOrElse(2) { buf.size / channels }.coerceAtLeast(1)
        val length = min(OrtGraphNative.outScalarInt(g, CODEC, 1), stride)
        if (length <= 0) return FloatArray(0)
        val pcm = FloatArray(length)
        for (i in 0 until length) {
            var sum = 0f
            for (c in 0 until channels) sum += buf[c * stride + i]
            pcm[i] = sum / channels
        }
        return pcm
    }

    private fun textRow(token: Int, cfg: MossManifest.TtsConfig, rowWidth: Int) =
        IntArray(rowWidth) { if (it == 0) token else cfg.audioPadTokenId }

    private fun audioRow(codes: IntArray, pad: Int, slot: Int, rowWidth: Int) =
        IntArray(rowWidth) { i -> when { i == 0 -> slot; i - 1 < codes.size -> codes[i - 1]; else -> pad } }

    /** 张量名以模型包 meta 为准（present_key_i / present_value_i，12 层）；meta 缺失按同名规则生成 */
    private fun presentNames(): Array<String> =
        meta?.onnx?.decodeOutputNames?.takeIf { it.size >= 3 }?.toTypedArray()
            ?: (listOf("global_hidden") + (0 until LAYERS).flatMap { listOf("present_key_$it", "present_value_$it") }).toTypedArray()

    private fun pastInputNames(): Array<String> =
        meta?.onnx?.decodeInputNames?.takeIf { it.size >= 3 }?.toTypedArray()
            ?: (listOf("input_ids", "past_valid_lengths") + (0 until LAYERS).flatMap { listOf("past_key_$it", "past_value_$it") }).toTypedArray()

    override fun cancel() { cancelGen.incrementAndGet() }

    override fun release() {
        // 全程在原生锁内：合成在锁内读 handle，锁外清字段会让等锁的那一路拿着已 close 的 handle 进原生
        synchronized(nativeLock) {
            val g = graph
            graph = 0
            tokenizer = null
            manifest = null
            meta = null
            voices = emptyList()
            if (g != 0L) runCatching { OrtGraphNative.close(g) }
        }
    }

    class Status(val ready: Boolean, val missing: List<String>, val dir: File)

    companion object {
        const val ID = "moss-nano"
        const val MODEL_VERSION = "moss-tts-nano-100m-onnx-fixed-v1"
        const val MODEL_DIR = "moss-tts-nano"
        const val VOICE_ID_PREFIX = "moss:"
        const val SAMPLE_RATE = 48000
        const val DEFAULT_THREADS = 4
        private const val TAG = "YS/TTS"
        private const val LAYERS = 12
        const val FILE_PREFILL = "moss_tts_prefill.onnx"
        const val FILE_DECODE_STEP = "moss_tts_decode_step.onnx"
        const val FILE_FRAME = "moss_tts_local_fixed_sampled_frame.onnx"
        const val FILE_GLOBAL_DATA = "moss_tts_global_shared.data"
        const val FILE_LOCAL_DATA = "moss_tts_local_shared.data"
        const val FILE_DECODE_FULL = "moss_audio_tokenizer_decode_full.onnx"
        const val FILE_CODEC_DATA = "moss_audio_tokenizer_decode_shared.data"
        const val FILE_TOKENIZER = "tokenizer.model"
        const val FILE_TTS_META = "tts_browser_onnx_meta.json"
        const val FILE_CODEC_META = "codec_browser_onnx_meta.json"

        private val PREFILL = "prefill"
        private val DECODE = "decode"
        private val FRAME = "frame"
        private val CODEC = "codec"
        private val PREFILL_IN = arrayOf("input_ids", "attention_mask")
        private val FRAME_IN = arrayOf("global_hidden", "repetition_seen_mask", "assistant_random_u", "audio_random_u")
        private val FRAME_OUT = arrayOf("should_continue", "frame_token_ids")
        private val CODEC_IN = arrayOf("audio_codes", "audio_code_lengths")
        private val CODEC_OUT = arrayOf("audio", "audio_lengths")
        private const val CODEC_WINDOW = 25
        private const val CODEC_CONTEXT = 16

        /** 内置音色雅名：官方 display_name 是示例描述（如「CN 欢迎关注模思智能」），不适合当名字 */
        private val PRETTY = mapOf(
            "Junhao" to "君浩", "Zhiming" to "志明", "Weiguo" to "卫国道", "Xiaoyu" to "小雨", "Yuewen" to "悦文", "Lingyu" to "灵语",
            "Trump" to "特朗普", "Ava" to "艾娃", "Bella" to "贝拉", "Adam" to "亚当", "Nathan" to "内森",
            "Soyo" to "素世", "Saki" to "沙姬", "Mortis" to "莫蒂斯", "Umiri" to "海里", "Mei" to "鸣", "Anon" to "花音", "Arisa" to "有纱",
        )
        // 默认灵语（2026-12-23 用户指定；内置音色列表与 speakerId 下标仍按 manifest 顺序不动）
        const val DEFAULT_VOICE_ID = VOICE_ID_PREFIX + "Lingyu"
        internal fun prettyName(v: MossManifest.BuiltinVoice): String = PRETTY[v.voice] ?: v.voice
        fun prettyNameOf(voiceId: String): String = PRETTY[voiceId.removePrefix(VOICE_ID_PREFIX)] ?: voiceId.removePrefix(VOICE_ID_PREFIX)

        /** 音色表同步用：按 manifest 顺序给每个内置音色编号（speakerId = 引擎 listVoices 的下标，两边同一份过滤规则） */
        fun builtinVoices(context: Context): List<TtsVoice> {
            val list = runCatching { MossManifest.load(context).builtinVoices.filter { it.promptAudioCodes.isNotEmpty() } }.getOrDefault(emptyList())
            return list.mapIndexed { i, v -> TtsVoice(VOICE_ID_PREFIX + v.voice, i, prettyName(v), v.lang, if (v.female) "female" else "male") }
        }

        /** 内部目录优先，其次外部私有目录（adb push 的位置）；只要有一份放齐就算就绪 */
        fun modelStatus(context: Context): Status {
            val pkg = ModelPackages.MOSS_TTS_NANO
            val candidates = listOfNotNull(
                File(context.filesDir, "models/" + pkg.dirName),
                context.getExternalFilesDir(null)?.let { File(it, "models/" + pkg.dirName) },
            )
            for (c in candidates) {
                if (!c.isDirectory) continue
                val missing = pkg.missingIn(c)
                if (missing.isEmpty()) return Status(true, emptyList(), c)
            }
            val dir = candidates.firstOrNull { it.isDirectory } ?: candidates.first()
            return Status(false, pkg.missingIn(dir), dir)
        }

        fun isModelReady(context: Context) = modelStatus(context).ready
    }
}
