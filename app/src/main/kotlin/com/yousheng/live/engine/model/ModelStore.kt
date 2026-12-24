package com.yousheng.live.engine.model

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.yousheng.live.core.diag.ProbeLog
import java.io.File
import java.security.MessageDigest

/**
 * 本地模型仓库：模型放在应用外部私有目录 files/models/（由 scripts/push-models.sh 通过 adb 推送，不打包进 APK）。
 * 选型依据与备选见 docs/decisions/0002-本地模型选型.md。
 */
object ModelStore {
    const val SENSEVOICE_DIR = "models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
    /** POC-08 候选（ADR 0005）：Paraformer 小模型 int8、X-ASR Zipformer 流式 int8（480 ms chunk，Transducer 支持热词）。 */
    const val PARAFORMER_DIR = "models/sherpa-onnx-paraformer-zh-small-2024-03-09"
    const val XASR_DIR = "models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05"
    /** 参考音频降噪（ADR 0024）：DPDFNet2 48 kHz，导入克隆参考且停顿底噪偏高时才跑一次；release 随 APK 内置，debug 由 scripts/push-models.sh 推送 */
    const val DPDFNET_DIR = "models/dpdfnet2-48k"
    /** POC-09 轻量本地 TTS 候选（ADR 0010 候选）：放在 models/poc09/ 下，声码器与模型目录同级。 */
    const val POC09_DIR = "models/poc09"

    data class ModelStatus(val name: String, val dir: File, val missing: List<String>, val totalBytes: Long) {
        val ready: Boolean get() = missing.isEmpty()
    }

    /** 模型根目录候选：内部 files/ 优先，其次外部私有目录 getExternalFilesDir（adb push 更方便）。 */
    fun modelRoots(context: Context): List<File> =
        listOfNotNull(context.filesDir, context.getExternalFilesDir(null))

    private fun resolve(context: Context, sub: String): File {
        modelRoots(context).forEach { root ->
            val d = File(root, sub)
            // 逐项记录判定依据：真机上曾出现"文件齐全却识别为缺失"，需要区分 isDirectory / 可读性 / 列表结果
            val listed = runCatching { d.listFiles()?.size }
            val usable = d.isDirectory && listed.getOrNull()?.let { it > 0 } == true
            // 目录存在却不可用时留下判定依据（真机上 adb 推送目录权限为 drwxrws--- 时 App 会看到 exists=false）
            if (d.exists() && !usable) {
                ProbeLog.add("MODEL", "候选目录不可用", mapOf(
                    "dir" to d.absolutePath, "isDir" to d.isDirectory, "canRead" to d.canRead(),
                    "listSize" to listed.getOrNull(), "listErr" to listed.exceptionOrNull()?.message,
                ))
            }
            if (usable) return d
        }
        return File(context.filesDir, sub)
    }

    /** POC-09 候选模型：Matcha-Baker 中文固定女声（非商用数据集）；ZipVoice distill int8 零样本克隆（需参考音频）。 */
    enum class Poc09Model(val key: String, val label: String, val dir: String, val vocoder: String, val files: List<String>) {
        SUXIN("suxin", "Suxin-Light 苏心（固定音色）", "../suxin-light", "", listOf("model.int8.onnx", "tokens.txt", "lexicon.txt")),
        MATCHA("matcha", "Matcha-Baker 中文女声", "matcha-icefall-zh-baker", "vocos-22khz-univ.onnx",
            listOf("model-steps-3.onnx", "lexicon.txt", "tokens.txt", "dict", "date.fst", "number.fst", "phone.fst")),
        ZIPVOICE("zipvoice", "ZipVoice distill int8 克隆", "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia", "vocos_24khz.onnx",
            listOf("encoder.int8.onnx", "decoder.int8.onnx", "lexicon.txt", "tokens.txt", "test_wavs/prompt.txt", "test_wavs/news-female.wav")),
    }

    fun poc09Root(context: Context): File = resolve(context, POC09_DIR)
    fun poc09Dir(context: Context, model: Poc09Model): File = if (model == Poc09Model.SUXIN) File(context.filesDir, "models/suxin-light") else File(poc09Root(context), model.dir)
    fun senseVoiceDir(context: Context) = resolve(context, SENSEVOICE_DIR)

    private fun statusOf(name: String, dir: File, required: List<String>): ModelStatus {
        val missing = required.filter { !File(dir, it).exists() }
        var total = 0L
        if (dir.isDirectory) dir.walkTopDown().filter { it.isFile }.forEach { total += it.length() }
        return ModelStatus(name, dir, missing, total)
    }

    /** 候选模型完整性：模型目录内文件 + 同级声码器文件都要在。 */
    fun poc09Status(context: Context, model: Poc09Model): ModelStatus {
        val d = poc09Dir(context, model)
        val missing = model.files.filter { !File(d, it).exists() } +
            listOfNotNull(model.vocoder.takeIf { it.isNotBlank() && !File(poc09Root(context), it).exists() })
        return ModelStatus(model.key, d, missing, if (d.isDirectory) d.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L)
    }

    fun senseVoiceStatus(context: Context): ModelStatus =
        statusOf("sense-voice-int8", senseVoiceDir(context), listOf("model.int8.onnx", "tokens.txt"))

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = ins.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun poc09Config(context: Context, model: Poc09Model, numThreads: Int): OfflineTtsConfig? {
        if (!poc09Status(context, model).ready) return null
        val d = poc09Dir(context, model)
        fun p(name: String) = File(d, name).absolutePath
        val vocoder = File(poc09Root(context), model.vocoder).absolutePath
        val m = when (model) {
            Poc09Model.SUXIN -> error("Suxin 必须使用专用驱动")
            Poc09Model.MATCHA -> com.k2fsa.sherpa.onnx.OfflineTtsModelConfig(
                matcha = com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig(
                    acousticModel = p("model-steps-3.onnx"), vocoder = vocoder, lexicon = p("lexicon.txt"),
                    tokens = p("tokens.txt"), dictDir = p("dict"),
                    // 官方 egs/baker_zh/TTS/matcha/infer.py 写死 temperature=0.667（即 noise_scale）、length_scale=1.0；
                    // sherpa 不传就是 1.0，ODE 终端方差偏大，Baker 女声发飘（2026-12-24 审计，ADR 0027）
                    noiseScale = 0.667f, lengthScale = 1.0f,
                ),
                numThreads = numThreads, provider = "cpu",
            )
            Poc09Model.ZIPVOICE -> com.k2fsa.sherpa.onnx.OfflineTtsModelConfig(
                zipvoice = com.k2fsa.sherpa.onnx.OfflineTtsZipVoiceModelConfig(
                    tokens = p("tokens.txt"), encoder = p("encoder.int8.onnx"), decoder = p("decoder.int8.onnx"),
                    vocoder = vocoder, lexicon = p("lexicon.txt"),
                ),
                numThreads = numThreads, provider = "cpu",
            )
        }
        // 中文 Matcha 需要日期/数字/电话的 fst 规则；ZipVoice 不用 fst
        val ruleFsts = if (model == Poc09Model.MATCHA) listOf("phone.fst", "date.fst", "number.fst").joinToString(",") { p(it) } else ""
        return OfflineTtsConfig(model = m, ruleFsts = ruleFsts, maxNumSentences = 1)
    }

    /** DPDFNet2 48 kHz 模型文件；没装（或文件明显不完整）返回 null，调用方按原样导入 */
    fun dpdfnetModel(context: Context): File? =
        File(resolve(context, DPDFNET_DIR), "dpdfnet2_48khz_hr.onnx").takeIf { it.isFile && it.length() > 1_000_000L }

    fun senseVoiceConfig(context: Context, numThreads: Int): OfflineRecognizerConfig? {
        val d = senseVoiceDir(context)
        if (!senseVoiceStatus(context).ready) return null
        val sv = com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig(
            model = File(d, "model.int8.onnx").absolutePath,
            language = "",
            useInverseTextNormalization = true,
        )
        val model = com.k2fsa.sherpa.onnx.OfflineModelConfig(
            senseVoice = sv,
            tokens = File(d, "tokens.txt").absolutePath,
            numThreads = numThreads,
            provider = "cpu",
        )
        return OfflineRecognizerConfig(modelConfig = model, decodingMethod = "greedy_search")
    }

    fun paraformerDir(context: Context): File = resolve(context, PARAFORMER_DIR)
    fun paraformerStatus(context: Context) = statusOf("paraformer-small-int8", paraformerDir(context), listOf("model.int8.onnx", "tokens.txt"))
    fun paraformerConfig(context: Context, numThreads: Int): OfflineRecognizerConfig? {
        val d = paraformerDir(context)
        if (!paraformerStatus(context).ready) return null
        val model = com.k2fsa.sherpa.onnx.OfflineModelConfig(
            paraformer = com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig(model = File(d, "model.int8.onnx").absolutePath),
            tokens = File(d, "tokens.txt").absolutePath,
            numThreads = numThreads,
            provider = "cpu",
        )
        return OfflineRecognizerConfig(modelConfig = model, decodingMethod = "greedy_search")
    }

    fun xasrDir(context: Context): File = resolve(context, XASR_DIR)
    fun xasrStatus(context: Context) = statusOf("x-asr-480ms-int8", xasrDir(context), listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt"))

    /** X-ASR 流式 Transducer：hotwordsFile 每行「词 :分数」，为空则不带热词。 */
    fun xasrConfig(context: Context, numThreads: Int, hotwordsFile: File?): com.k2fsa.sherpa.onnx.OnlineRecognizerConfig? {
        val d = xasrDir(context)
        if (!xasrStatus(context).ready) return null
        val model = com.k2fsa.sherpa.onnx.OnlineModelConfig(
            transducer = com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig(
                encoder = File(d, "encoder.int8.onnx").absolutePath,
                decoder = File(d, "decoder.onnx").absolutePath,
                joiner = File(d, "joiner.int8.onnx").absolutePath,
            ),
            tokens = File(d, "tokens.txt").absolutePath,
            numThreads = numThreads,
            debug = false,
            provider = "cpu",
            // 热词编码需要建模单元；为空时 sherpa-onnx 在 native 层直接 exit(-1)（真机 22:55 实测）。中文按字切最稳。
            modelingUnit = "cjkchar",
        )
        val hot = hotwordsFile?.takeIf { it.exists() && it.length() > 0 }
        return com.k2fsa.sherpa.onnx.OnlineRecognizerConfig(
            featConfig = com.k2fsa.sherpa.onnx.FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = model,
            // 带热词时 sherpa-onnx 只接受 modified_beam_search（greedy_search 会拒绝创建识别器，真机 22:53 实测）
            decodingMethod = if (hot != null) "modified_beam_search" else "greedy_search",
            hotwordsFile = hot?.absolutePath ?: "",
            hotwordsScore = if (hot != null) 1.5f else 0f,
        )
    }

}