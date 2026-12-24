package com.yousheng.live.engine.tts.moss

import com.yousheng.live.engine.tts.TtsException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 模型包里的 codec_browser_onnx_meta.json：只取流式解码要用的张量名、状态形状与码本数（以文件为准，不写死层名） */
@Serializable
internal data class MossCodecMeta(
    @SerialName("codec_config") val codecConfig: CodecConfig,
    val onnx: Onnx,
    @SerialName("streaming_decode") val streamingDecode: StreamingDecode,
) {
    @Serializable
    data class CodecConfig(@SerialName("num_quantizers") val numQuantizers: Int)

    @Serializable
    data class Onnx(
        @SerialName("decode_step_input_names") val decodeStepInputNames: List<String>,
        @SerialName("decode_step_output_names") val decodeStepOutputNames: List<String>,
    )

    @Serializable
    data class TransformerOffset(
        @SerialName("input_name") val inputName: String,
        @SerialName("output_name") val outputName: String,
        val shape: List<Int>,
    )

    @Serializable
    data class AttentionCache(
        @SerialName("offset_input_name") val offsetInputName: String,
        @SerialName("offset_output_name") val offsetOutputName: String,
        @SerialName("cached_keys_input_name") val cachedKeysInputName: String,
        @SerialName("cached_keys_output_name") val cachedKeysOutputName: String,
        @SerialName("cached_values_input_name") val cachedValuesInputName: String,
        @SerialName("cached_values_output_name") val cachedValuesOutputName: String,
        @SerialName("cached_positions_input_name") val cachedPositionsInputName: String,
        @SerialName("cached_positions_output_name") val cachedPositionsOutputName: String,
        @SerialName("offset_shape") val offsetShape: List<Int>,
        @SerialName("cache_shape") val cacheShape: List<Int>,
        @SerialName("positions_shape") val positionsShape: List<Int>,
    )

    @Serializable
    data class StreamingDecode(
        @SerialName("transformer_offsets") val transformerOffsets: List<TransformerOffset>,
        @SerialName("attention_caches") val attentionCaches: List<AttentionCache>,
    )

    companion object {
        /** 旧版 meta 没有 streaming_decode 段（魔搭镜像那份），解码图就喂不起来，直接报清楚 */
        fun load(file: File): MossCodecMeta = try {
            Json { ignoreUnknownKeys = true }.decodeFromString(file.readText())
        } catch (e: Exception) {
            throw TtsException("MOSS 声码器配置读不出来：" + file.name + "（" + (e.message ?: e.javaClass.simpleName).take(160) + "）")
        }
    }
}

/**
 * MOSS 声码器流式解码：官方 CodecStreamingDecodeSession（OpenMOSS/MOSS-TTS onnx_runtime/ort_cpu_runtime.py）的 Kotlin 版，ADR 0027。
 * - 此前用 decode_full 分窗硬拼（25 帧窗 + 16 帧左上下文），窗边没有右侧注意力上下文，同码对照相关只有 0.894 / SNR 6.5 dB；
 * - decode_step 与 decode_full 共用同一份权重，按 8 帧（官方文件合成的块大小）喂码，状态 = 4 个 transformer 偏移 + 12 层注意力
 *   offset / KV / 位置（约 25.4 MB），初值按官方 reset()：偏移与 KV 全 0、位置全 -1；
 * - 状态走 ys_ort 的 passThrough 留在原生侧回灌，不过 JNI；Mac 同码对照与整块 decode_full 位级相同（maxabs ≤ 2e-6，含非整块尾块），
 *   耗时约 1/4（240 帧 0.53 s 对 2.2 s），内存恒定——decode_full 整块解 375 帧要 4 GB / 22 s，手机上会被 lmkd 杀。
 * 张量名、形状全按 meta，不写死；[MossCodecPlan] 是纯 Kotlin，JVM 单测可直接对着真实 meta 文件验。
 */
internal class MossCodecPlan(meta: MossCodecMeta) {
    private class State(val type: Int, val shape: IntArray, val initial: Any, val outputName: String)

    val nVq = meta.codecConfig.numQuantizers
    private val inNames = meta.onnx.decodeStepInputNames.toTypedArray()
    private val outNames = meta.onnx.decodeStepOutputNames.toTypedArray()
    private val inTypes = IntArray(inNames.size)
    private val inShapes = Array(inNames.size) { IntArray(1) }
    /** 首块喂的显式状态（官方 reset()）；ORT 只读它，跨会话复用 */
    private val first = arrayOfNulls<Any>(inNames.size)
    /** 首块：全部显式输入 */
    private val explicit: IntArray = IntArray(inNames.size) { -1 }
    /** 之后各块：状态输入直通本图上一轮的对应输出，码输入仍显式 */
    private val loop = IntArray(inNames.size) { -1 }
    private val codeIndex = inNames.indexOf(CODES_IN).also { if (it < 0) throw TtsException("MOSS 声码器 meta 缺少输入 $CODES_IN") }
    private val lengthIndex = inNames.indexOf(LENGTHS_IN).also { if (it < 0) throw TtsException("MOSS 声码器 meta 缺少输入 $LENGTHS_IN") }
    private val audioIndex = outNames.indexOf(AUDIO_OUT).takeIf { it >= 0 } ?: 0
    private val audioLengthIndex = outNames.indexOf(AUDIO_LENGTHS_OUT).takeIf { it >= 0 } ?: 1
    private val lengths = IntArray(1)

    init {
        val outIndex = outNames.withIndex().associate { it.value to it.index }
        val states = HashMap<String, State>()
        fun add(name: String, output: String, type: Int, shape: List<Int>, initial: Any) {
            if (outIndex[output] == null) throw TtsException("MOSS 声码器 meta 的状态输出不存在：$output")
            states[name] = State(type, shape.toIntArray(), initial, output)
        }
        for (t in meta.streamingDecode.transformerOffsets) {
            add(t.inputName, t.outputName, OrtGraphNative.INT32, t.shape, IntArray(t.shape.fold(1) { a, b -> a * b }))
        }
        for (a in meta.streamingDecode.attentionCaches) {
            val cacheCount = a.cacheShape.fold(1) { x, y -> x * y }
            add(a.offsetInputName, a.offsetOutputName, OrtGraphNative.INT32, a.offsetShape, IntArray(a.offsetShape.fold(1) { x, y -> x * y }))
            add(a.cachedKeysInputName, a.cachedKeysOutputName, OrtGraphNative.FLOAT, a.cacheShape, FloatArray(cacheCount))
            add(a.cachedValuesInputName, a.cachedValuesOutputName, OrtGraphNative.FLOAT, a.cacheShape, FloatArray(cacheCount))
            // 位置缓存初值 -1：官方 reset() 就是 -1；喂 0 会把注意力位置整体错一位，同码 SNR 只剩 3.9 dB
            add(a.cachedPositionsInputName, a.cachedPositionsOutputName, OrtGraphNative.INT32, a.positionsShape, IntArray(a.positionsShape.fold(1) { x, y -> x * y }) { -1 })
        }
        inTypes[codeIndex] = OrtGraphNative.INT32
        inTypes[lengthIndex] = OrtGraphNative.INT32
        inShapes[codeIndex] = intArrayOf(1, 0, nVq)
        inShapes[lengthIndex] = intArrayOf(1)
        for (i in inNames.indices) {
            if (i == codeIndex || i == lengthIndex) continue
            val s = states[inNames[i]] ?: throw TtsException("MOSS 声码器 meta 里多出未知输入：${inNames[i]}")
            inTypes[i] = s.type
            inShapes[i] = s.shape
            first[i] = s.initial
            loop[i] = outIndex.getValue(s.outputName)
        }
        if (states.size + 2 != inNames.size) throw TtsException("MOSS 声码器 meta 的状态张量与输入名对不上：${states.size} 对 ${inNames.size}")
    }

    /** 跑一块：[codes] 是本块 n 帧 × nVq 个码平铺，[firstBlock] = 本会话首块（喂 reset() 初值，之后状态直通） */
    internal fun runBlock(g: Long, graph: String, codes: IntArray, n: Int, firstBlock: Boolean) {
        inShapes[codeIndex][1] = n
        lengths[0] = n
        val data = if (firstBlock) Array<Any>(inNames.size) { i -> when (i) { codeIndex -> codes; lengthIndex -> lengths; else -> first[i]!! } }
        else Array<Any>(inNames.size) { i -> when (i) { codeIndex -> codes; lengthIndex -> lengths; else -> INT_EMPTY } }
        OrtGraphNative.run(g, graph, inNames, inTypes, inShapes, data, if (firstBlock) explicit else loop, outNames)
    }

    // 只读诊断（单测对着真实 meta 验喂法）
    internal val inputCount: Int get() = inNames.size
    internal val outputCount: Int get() = outNames.size
    internal val stateCount: Int get() = loop.count { it >= 0 }
    internal val stateBytes: Long get() = first.filterNotNull().sumOf { if (it is IntArray) it.size * 4L else (it as FloatArray).size * 4L }
    internal fun indexOf(input: String): Int = inNames.indexOf(input)
    /** 该状态输入直通到上一轮第几个输出（-1 = 每块显式喂） */
    internal fun loopTarget(input: String): Int = inNames.indexOf(input).let { if (it < 0) it else loop[it] }
    internal fun typeOf(input: String): Int = inTypes[inNames.indexOf(input)]
    internal fun shapeOf(input: String): IntArray = inShapes[inNames.indexOf(input)]
    internal fun initialOf(input: String): Any? = inNames.indexOf(input).let { if (it < 0) null else first[it] }
    internal fun outputName(index: Int): String = outNames[index]

    internal fun audio(g: Long, graph: String): FloatArray {
        val shape = OrtGraphNative.outShape(g, graph, audioIndex)
        val buf = OrtGraphNative.outFloats(g, graph, audioIndex)
        // [1, channels, stride]：多通道取平均，长度以 audio_lengths 为准
        val channels = shape.getOrElse(1) { 1 }.coerceAtLeast(1)
        val stride = shape.getOrElse(2) { buf.size / channels }.coerceAtLeast(1)
        val length = minOf(OrtGraphNative.outScalarInt(g, graph, audioLengthIndex), stride)
        if (length <= 0) return FloatArray(0)
        val pcm = FloatArray(length)
        for (i in 0 until length) {
            var sum = 0f
            for (c in 0 until channels) sum += buf[c * stride + i]
            pcm[i] = sum / channels
        }
        return pcm
    }

    companion object {
        /** 官方文件合成的块大小（lead ≥ 1.1 s 取 8 帧；4 帧只为降首包延迟，音质相同） */
        const val BLOCK_FRAMES = 8
        private const val CODES_IN = "audio_codes"
        private const val LENGTHS_IN = "audio_code_lengths"
        private const val AUDIO_OUT = "audio"
        private const val AUDIO_LENGTHS_OUT = "audio_lengths"
        private val INT_EMPTY = IntArray(0)
    }
}

/** 一段码的解码会话：状态从 reset() 起，跨块留在原生侧；每块前查一次活性（帧循环没有挂起点） */
internal class MossCodecStream(private val g: Long, private val graph: String, private val plan: MossCodecPlan) {
    private var started = false

    fun decode(frames: List<IntArray>, active: () -> Boolean): FloatArray {
        if (frames.isEmpty()) return FloatArray(0)
        val nVq = plan.nVq
        val parts = ArrayList<FloatArray>((frames.size + MossCodecPlan.BLOCK_FRAMES - 1) / MossCodecPlan.BLOCK_FRAMES)
        var from = 0
        while (from < frames.size) {
            if (!active()) throw CancellationException("已取消")
            val to = minOf(frames.size, from + MossCodecPlan.BLOCK_FRAMES)
            val n = to - from
            val codes = IntArray(n * nVq)
            var o = 0
            for (i in from until to) {
                val f = frames[i]
                if (f.size < nVq) throw TtsException("MOSS 码帧长度不足：${f.size} < $nVq")
                for (q in 0 until nVq) codes[o++] = f[q]
            }
            plan.runBlock(g, graph, codes, n, !started)
            started = true
            parts += plan.audio(g, graph)
            from = to
        }
        val out = FloatArray(parts.sumOf { it.size })
        var offset = 0
        for (p in parts) {
            p.copyInto(out, offset)
            offset += p.size
        }
        return out
    }
}
