package com.yousheng.live.engine.tts.moss

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.yousheng.live.engine.model.ModelPackages
import com.yousheng.live.engine.tts.FaultReportingTtsEngine
import com.yousheng.live.engine.tts.NumberSpeech
import com.yousheng.live.engine.tts.SynthesisResult
import com.yousheng.live.engine.tts.TtsCapabilities
import com.yousheng.live.engine.tts.SentencePacing
import com.yousheng.live.engine.tts.SilenceTrimmer
import com.yousheng.live.engine.tts.TtsEngine
import com.yousheng.live.engine.tts.TtsException
import com.yousheng.live.engine.tts.TtsParams
import com.yousheng.live.engine.tts.TtsVoice
import com.yousheng.live.engine.tts.ZipVoicePrep
import com.yousheng.live.engine.tts.TtsSanity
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
 * 推理 = prefill（提示模板 + 音色提示码 + 文本）→ 逐帧 [采样一帧 16 个码本 → decode_step 推进一步 KV] → 声码器 decode_step 按 8 帧流式解成 48 kHz（[MossCodecStream]，ADR 0027）；
 * 全部走 ys_ort（OrtGraphNative），KV cache 在原生侧按索引直通，只有小张量过 JNI。
 * 模型权重（global_shared 441 MB + local_shared 230 MB + 声码器 44 MB）由模型包按需下载，不进 APK。
 */
/** 块级合成后校验（ADR 0028 A3）：返回不合格原因，合格或没法校验返回 null。MOSS 是自回归模型，EOS 会在句中提前收束，时长仍在正常范围，只能回识别看内容。 */
fun interface ChunkVerifier {
    fun verify(text: String, pcm: FloatArray, sampleRate: Int): String?
}

class MossTtsEngine(private val context: Context, private val numThreads: Int = DEFAULT_THREADS, private val verifier: ChunkVerifier? = null) : TtsEngine, FaultReportingTtsEngine {
    override val id = ID
    override val modelVersion = MODEL_VERSION
    private var graph = 0L
    private var tokenizer: MossTokenizer? = null
    private var manifest: MossManifest? = null
    private var meta: MossTtsMeta? = null
    private var codecPlan: MossCodecPlan? = null
    private var voices: List<MossManifest.BuiltinVoice> = emptyList()
    // 原生侧的图输出跨调用共享（prefill → decode 直通、KV cache 留在原生），加载 / 合成 / 释放必须串行，否则两路合成会互相释放对方在用的张量
    private val nativeLock = Any()
    override val isPrepared: Boolean get() = graph != 0L && tokenizer != null && manifest != null && codecPlan != null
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
        // 声码器喂法（张量名 / 状态形状）先于建图读好：meta 不对就不白加载 670 MB 权重
        val cp = MossCodecPlan(MossCodecMeta.load(File(st.dir, FILE_CODEC_META)))
        synchronized(nativeLock) {
            if (graph != 0L) return@withContext // 并发 prepare 只加载一份
            val g = OrtGraphNative.create(numThreads)
            try {
                OrtGraphNative.load(g, PREFILL, File(st.dir, FILE_PREFILL).absolutePath)
                OrtGraphNative.load(g, DECODE, File(st.dir, FILE_DECODE_STEP).absolutePath)
                OrtGraphNative.load(g, FRAME, File(st.dir, FILE_FRAME).absolutePath)
                OrtGraphNative.load(g, CODEC, File(st.dir, FILE_CODEC_STEP).absolutePath)
            } catch (e: Throwable) {
                OrtGraphNative.close(g)
                throw e
            }
            graph = g
            tokenizer = tk
            manifest = m
            meta = mt
            codecPlan = cp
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
                    var pcm = synthesizeChunk(g, tk, m, voice, chunk, params.attempt) { job?.isActive != false && cancelGen.get() == myGen }
                    // 空块不能悄悄跳过：整段里少一块就是漏读一段正文，按失败交给调用方重抽 / 换引擎（A1）
                    if (pcm.isEmpty()) throw TtsException("MOSS 第 " + (ci + 1) + " 块没有生成音频（" + chunk.length + " 字）")
                    // 漏读校验（A3）：自回归 EOS 会在句中提前收束（实测 147 字长稿丢了末句、三句样本丢一句），时长 0.18 s/字判不出来，
                    // 只能回识别看内容；不合格换种子重抽这一块，仍不合格按失败交给调用方换引擎
                    if (verifier != null) {
                        val bad = verifier.verify(chunk, pcm, SAMPLE_RATE)
                        if (bad != null) {
                            Log.i(TAG, "MOSS 回识别校验未过（" + bad + "），第 " + (ci + 1) + " 块换种子重抽")
                            val again = synthesizeChunk(g, tk, m, voice, chunk, params.attempt + 1) { job?.isActive != false && cancelGen.get() == myGen }
                            if (again.isEmpty()) throw TtsException("MOSS 第 " + (ci + 1) + " 块重抽后没有生成音频")
                            val bad2 = verifier.verify(chunk, again, SAMPLE_RATE)
                            if (bad2 != null) throw TtsException("MOSS 漏读或读坏（" + bad2 + "），重抽后仍未过")
                            pcm = again
                        }
                    }
                    acc += pcm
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
            // A2 节奏统一：模型自带的停顿偏长（实测句内中位 480 ms、最长 2.8 s），段内超过 700 ms 的压到句末口径 350 ms × 倍率，尾部静音裁到 120 ms
            val keepMs = (SentencePacing.SENTENCE_MS * params.pauseScale).toInt()
            val paced = SilenceTrimmer.trimTail(
                SilenceTrimmer.compress(pcm, SAMPLE_RATE, keepMs, maxOf(700, keepMs + 250)), SAMPLE_RATE)
            writeLocalSpeech(target, paced, SAMPLE_RATE, SystemClock.elapsedRealtime() - t0)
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
    private fun synthesizeChunk(g: Long, tk: MossTokenizer, m: MossManifest, voice: MossManifest.BuiltinVoice, chunk: String, attempt: Int, active: () -> Boolean): FloatArray {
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
        // 种子固定：同一文本同一音色得到同一份音频，缓存才可靠；重抽（attempt>0）换种子——种子不变时重抽结果逐样本相同，兜底等于没做（乘数是 64 位黄金比例奇常数 0x9E3779B97F4A7C15 的有符号写法）
        val random = java.util.Random((chunk.hashCode().toLong() shl 32) xor voice.voice.hashCode().toLong() xor (attempt.toLong() * -7046029254386353131L))
        val frames = ArrayList<IntArray>()
        var pastLength = seq
        // 帧数上限按这块文本的长度收口（A1）：续说时会一路生成到 30 s 上限，白烧十几秒；超过「时长上限」还没停就不再往下生成，
        // 交给调用方的时长检查去重抽或换引擎（上限与 TtsSanity 同一口径，正常语音 0.6 s/字 + 1.5 s 远够用）
        val frameCap = ((TtsSanity.maxDurationMs(ZipVoicePrep.readableCount(chunk)) + FRAME_MS - 1) / FRAME_MS)
            .toInt().coerceIn(1, m.generationDefaults.maxNewFrames)
        for (step in 0 until frameCap) {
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
        // 声码器走官方流式会话（8 帧一块，状态留在原生侧），与整块解码位级相同；分窗 decode_full 硬拼已废（ADR 0027）
        val plan = codecPlan ?: throw TtsException("MOSS 声码器未加载")
        return MossCodecStream(g, CODEC, plan).decode(frames, active)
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
            codecPlan = null
            voices = emptyList()
            if (g != 0L) runCatching { OrtGraphNative.close(g) }
        }
    }

    class Status(val ready: Boolean, val missing: List<String>, val dir: File)

    companion object {
        const val ID = "moss-nano"
        // v2：声码器改官方流式 decode_step（此前分窗 decode_full 硬拼，窗边 SNR 只 6.5 dB）——旧缓存按版本作废重合成
        const val MODEL_VERSION = "moss-tts-nano-100m-onnx-fixed-v4"   // 4：漏读回识别校验 + 重抽（A3），此前缓存里可能有漏读末句的音频，作废重合成；3：停顿压缩与尾部静音裁剪（A2）
        const val MODEL_DIR = "moss-tts-nano"
        const val VOICE_ID_PREFIX = "moss:"
        const val SAMPLE_RATE = 48000
        /** 一帧 = 3840 样本（12.5 Hz，80 ms）：375 帧就是官方的 30 s 上限 */
        private const val FRAME_MS = 80L
        const val DEFAULT_THREADS = 4
        private const val TAG = "YS/TTS"
        private const val LAYERS = 12
        const val FILE_PREFILL = "moss_tts_prefill.onnx"
        const val FILE_DECODE_STEP = "moss_tts_decode_step.onnx"
        const val FILE_FRAME = "moss_tts_local_fixed_sampled_frame.onnx"
        const val FILE_GLOBAL_DATA = "moss_tts_global_shared.data"
        const val FILE_LOCAL_DATA = "moss_tts_local_shared.data"
        const val FILE_CODEC_STEP = "moss_audio_tokenizer_decode_step.onnx"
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
