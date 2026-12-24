package com.yousheng.live.engine.model

/**
 * 官方 sherpa-onnx release 归档。URL 是 GitHub Releases（HTTPS，会 302 到 objects.githubusercontent.com）；
 * SHA256 与大小取自 scripts/fetch-models.sh 下载到 models/downloads 后的 shasum 记录，装机前下载器会再校验一次。
 * 官方 TTS 归档不带声码器：ZipVoice 的 vocos_24khz 与 Matcha 的 vocos-22khz-univ 要单独下（见 filePath）。
 */
object ModelDownloadCatalog {
    enum class Kind { TTS, ASR }

    /** filePath 为 null = 归档，解包进模型包目录；非 null = 单文件，放到模型包目录下的这个相对路径 */
    data class Entry(
        val id: String, val title: String, val kind: Kind, val url: String, val sha256: String, val bytes: Long,
        val targetPackageId: String, val filePath: String? = null,
        /** 备用直链（魔搭等）：下载器按「魔搭 → 加速镜像 → 官方」逐个试，内容仍按 sha256/bytes 校验，所以个人转存仓库换了文件也装不进来 */
        val altUrls: List<String> = emptyList(),
    ) {
        val isArchive: Boolean get() = filePath == null
    }

    private const val TTS = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"
    private const val VOC = "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models"
    private const val ASR = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"
    private const val MOSS_TTS = "https://huggingface.co/OpenMOSS-Team/MOSS-TTS-Nano-100M-ONNX/resolve/main"
    private const val MOSS_TTS_MS = "https://www.modelscope.cn/models/OpenMOSS/MOSS-TTS-Nano-100M-ONNX/resolve/master"
    private const val MOSS_CODEC = "https://huggingface.co/OpenMOSS-Team/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/main"
    private const val MOSS_CODEC_MS = "https://www.modelscope.cn/models/OpenMOSS/MOSS-Audio-Tokenizer-Nano-ONNX/resolve/master"

    val entries = listOf(
        Entry("zipvoice", "ZipVoice-Distill INT8（中英、零样本克隆）", Kind.TTS, "$TTS/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2", "77219c8b40f4ee8d73a7f902305ff6c1128ef9b54461c41b4ca6ed890b6c2803", 109162785, ModelPackages.ZIPVOICE.id, altUrls = listOf("https://www.modelscope.cn/models/zyaztec/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/resolve/05b93686f3199f7ae5aa1e4ba039b9832305d11e/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2")),
        Entry("vocos-24k", "ZipVoice 声码器 vocos 24 kHz", Kind.TTS, "$VOC/vocos_24khz.onnx", "bcb3b970e384161c4d634f0bb9e999ff1c471b34c9bc0b1049a5014065ed3cc0", 54157409, ModelPackages.ZIPVOICE.id, filePath = "vocos_24khz.onnx", altUrls = listOf("https://www.modelscope.cn/models/roarson/vocos_24khz.onnx/resolve/master/vocos_24khz.onnx")),
        Entry("matcha-baker", "Matcha-Baker（中文固定音色）", Kind.TTS, "$TTS/matcha-icefall-zh-baker.tar.bz2", "5708a0b818481bc1b3c00c5a6af60b59f37729ae21465aeeb10384a534414ef3", 75447964, ModelPackages.MATCHA.id),
        Entry("vocos-22k", "Matcha 声码器 vocos 22 kHz", Kind.TTS, "$VOC/vocos-22khz-univ.onnx", "0574a135aa1db2de6e181050db2ec528496cacd4a4701fc5d7faf9f9804c0081", 53884024, ModelPackages.MATCHA.id, filePath = "../vocos-22khz-univ.onnx", altUrls = listOf("https://www.modelscope.cn/models/bujidc/matcha-icefall-zh-baker/resolve/master/vocos-22khz-univ.onnx")),
        Entry("paraformer", "Paraformer-Small INT8（中文 ASR）", Kind.ASR, "$ASR/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2", "da92b3db5218c5be53aad53e57d1b6e63e7fc98a0e054fbdd6dbe18e9c6b1450", 77920048, ModelPackages.PARAFORMER.id, altUrls = listOf("https://www.modelscope.cn/models/TinyQMagic/sherpa-onnx-paraformer-zh-small/resolve/master/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2")),
        Entry("sensevoice", "SenseVoice INT8（多语种 ASR，回退）", Kind.ASR, "$ASR/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2", "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e", 163002883, ModelPackages.SENSEVOICE.id),
        // MOSS-TTS-Nano：HF 官方仓库为主源、魔搭官方镜像为备用（魔搭 meta 是旧版、哈希不同，不给 alt）；大文件在前，测速探针才有足够字节
        Entry("moss-global-data", "MOSS 全局层权重 moss_tts_global_shared.data", Kind.TTS, "$MOSS_TTS/moss_tts_global_shared.data", "bce8312c3df6a44545302cae229b61054fe0672e0b252ba59cba47adeed831dc", 440813568, ModelPackages.MOSS_TTS_NANO.id, filePath = "moss_tts_global_shared.data", altUrls = listOf("$MOSS_TTS_MS/moss_tts_global_shared.data")),
        Entry("moss-local-data", "MOSS 本地解码层权重 moss_tts_local_shared.data", Kind.TTS, "$MOSS_TTS/moss_tts_local_shared.data", "bae7782032c0fb12490ab42afe009f87ae6c75a0f0596fc7b5c08e4d5ee93916", 229678080, ModelPackages.MOSS_TTS_NANO.id, filePath = "moss_tts_local_shared.data", altUrls = listOf("$MOSS_TTS_MS/moss_tts_local_shared.data")),
        Entry("moss-codec-data", "MOSS 声码器权重 moss_audio_tokenizer_decode_shared.data", Kind.TTS, "$MOSS_CODEC/moss_audio_tokenizer_decode_shared.data", "e69d52e0f4e84ca27850557ee54face46632d3a5a16c89bd246c7c408466dcad", 44198912, ModelPackages.MOSS_TTS_NANO.id, filePath = "moss_audio_tokenizer_decode_shared.data", altUrls = listOf("$MOSS_CODEC_MS/moss_audio_tokenizer_decode_shared.data")),
        Entry("moss-prefill", "MOSS 预填充图 moss_tts_prefill.onnx", Kind.TTS, "$MOSS_TTS/moss_tts_prefill.onnx", "d56126dcd0574c2f15d98fc6b35eda68d0386b5bd9c5e38e28548d6f2ea8f3db", 283305, ModelPackages.MOSS_TTS_NANO.id, filePath = "moss_tts_prefill.onnx", altUrls = listOf("$MOSS_TTS_MS/moss_tts_prefill.onnx")),
        Entry("moss-decode-step", "MOSS 单步解码图 moss_tts_decode_step.onnx", Kind.TTS, "$MOSS_TTS/moss_tts_decode_step.onnx", "698cbc2fc1c2feca16e5895614ed52bbb32ded10f236c076f477b2e69abf32d8", 291483, ModelPackages.MOSS_TTS_NANO.id, filePath = "moss_tts_decode_step.onnx", altUrls = listOf("$MOSS_TTS_MS/moss_tts_decode_step.onnx")),
        Entry("moss-frame", "MOSS 采样帧图 moss_tts_local_fixed_sampled_frame.onnx", Kind.TTS, "$MOSS_TTS/moss_tts_local_fixed_sampled_frame.onnx", "40cdb00efc171c450cf91468e01429caa41b0252222cd308e978f58fe354afa8", 471262, ModelPackages.MOSS_TTS_NANO.id, filePath = "moss_tts_local_fixed_sampled_frame.onnx", altUrls = listOf("$MOSS_TTS_MS/moss_tts_local_fixed_sampled_frame.onnx")),
        // 声码器流式解码图（ADR 0027）：与 decode_full 共用 decode_shared.data，HF 与魔搭同一份哈希
        Entry("moss-codec-step", "MOSS 声码器流式解码图 moss_audio_tokenizer_decode_step.onnx", Kind.TTS, "$MOSS_CODEC/moss_audio_tokenizer_decode_step.onnx", "9527c86a29e1837edec1f74db57d5eeaadb3a715af3382703566460afed25855", 351400, ModelPackages.MOSS_TTS_NANO.id, filePath = "moss_audio_tokenizer_decode_step.onnx", altUrls = listOf("$MOSS_CODEC_MS/moss_audio_tokenizer_decode_step.onnx")),
        Entry("moss-tokenizer", "MOSS 分词器 tokenizer.model", Kind.TTS, "$MOSS_TTS/tokenizer.model", "c353ee1479b536bf414c1b247f5542b6607fb8ae91320e5af1781fee200fddff", 470897, ModelPackages.MOSS_TTS_NANO.id, filePath = "tokenizer.model", altUrls = listOf("$MOSS_TTS_MS/tokenizer.model")),
        Entry("moss-tts-meta", "MOSS TTS 张量名 tts_browser_onnx_meta.json", Kind.TTS, "$MOSS_TTS/tts_browser_onnx_meta.json", "3edf25232dcd0af3d061c837e9a968a39e2f8592e06777d740503c4f2244f95c", 4487, ModelPackages.MOSS_TTS_NANO.id, filePath = "tts_browser_onnx_meta.json"),
        Entry("moss-codec-meta", "MOSS 声码器配置 codec_browser_onnx_meta.json", Kind.TTS, "$MOSS_CODEC/codec_browser_onnx_meta.json", "3e291c883bb7d11ff2fe8e964e3e495519760358859f35c951254c7741592731", 17036, ModelPackages.MOSS_TTS_NANO.id, filePath = "codec_browser_onnx_meta.json"),
        Entry("x-asr", "X-ASR Zipformer INT8（中英流式 ASR）", Kind.ASR, "$ASR/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05.tar.bz2", "14919f03b74d9001fc8f2689c2ab1ea42c436db269e8c809144492f41612bfff", 134369642, ModelPackages.XASR.id, altUrls = listOf("https://www.modelscope.cn/models/adaada88/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8/resolve/master/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05.tar.bz2")),
    )

    fun byId(id: String): Entry? = entries.firstOrNull { it.id == id }
    /** 某模型包需要的全部下载条目，按安装顺序（归档在前、声码器在后） */
    fun forPackage(pkgId: String): List<Entry> = entries.filter { it.targetPackageId == pkgId }
    /** 有官方下载源的模型包（Suxin-Light 是魔搭自组包，没有单归档，走 zip 导入） */
    val packagesWithSource: List<ModelPackage> get() = ModelPackages.all.filter { p -> forPackage(p.id).isNotEmpty() }
}
