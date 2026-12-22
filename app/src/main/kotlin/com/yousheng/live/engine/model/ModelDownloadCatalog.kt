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

    val entries = listOf(
        Entry("zipvoice", "ZipVoice-Distill INT8（中英、零样本克隆）", Kind.TTS, "$TTS/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2", "77219c8b40f4ee8d73a7f902305ff6c1128ef9b54461c41b4ca6ed890b6c2803", 109162785, ModelPackages.ZIPVOICE.id, altUrls = listOf("https://www.modelscope.cn/models/zyaztec/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/resolve/05b93686f3199f7ae5aa1e4ba039b9832305d11e/sherpa-onnx-zipvoice-distill-int8-zh-en-emilia.tar.bz2")),
        Entry("vocos-24k", "ZipVoice 声码器 vocos 24 kHz", Kind.TTS, "$VOC/vocos_24khz.onnx", "bcb3b970e384161c4d634f0bb9e999ff1c471b34c9bc0b1049a5014065ed3cc0", 54157409, ModelPackages.ZIPVOICE.id, filePath = "vocos_24khz.onnx", altUrls = listOf("https://www.modelscope.cn/models/roarson/vocos_24khz.onnx/resolve/master/vocos_24khz.onnx")),
        Entry("matcha-baker", "Matcha-Baker（中文固定音色）", Kind.TTS, "$TTS/matcha-icefall-zh-baker.tar.bz2", "5708a0b818481bc1b3c00c5a6af60b59f37729ae21465aeeb10384a534414ef3", 75447964, ModelPackages.MATCHA.id),
        Entry("vocos-22k", "Matcha 声码器 vocos 22 kHz", Kind.TTS, "$VOC/vocos-22khz-univ.onnx", "0574a135aa1db2de6e181050db2ec528496cacd4a4701fc5d7faf9f9804c0081", 53884024, ModelPackages.MATCHA.id, filePath = "../vocos-22khz-univ.onnx", altUrls = listOf("https://www.modelscope.cn/models/bujidc/matcha-icefall-zh-baker/resolve/master/vocos-22khz-univ.onnx")),
        Entry("paraformer", "Paraformer-Small INT8（中文 ASR）", Kind.ASR, "$ASR/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2", "da92b3db5218c5be53aad53e57d1b6e63e7fc98a0e054fbdd6dbe18e9c6b1450", 77920048, ModelPackages.PARAFORMER.id, altUrls = listOf("https://www.modelscope.cn/models/TinyQMagic/sherpa-onnx-paraformer-zh-small/resolve/master/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2")),
        Entry("sensevoice", "SenseVoice INT8（多语种 ASR，回退）", Kind.ASR, "$ASR/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2", "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e", 163002883, ModelPackages.SENSEVOICE.id),
        Entry("x-asr", "X-ASR Zipformer INT8（中英流式 ASR）", Kind.ASR, "$ASR/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05.tar.bz2", "14919f03b74d9001fc8f2689c2ab1ea42c436db269e8c809144492f41612bfff", 134369642, ModelPackages.XASR.id, altUrls = listOf("https://www.modelscope.cn/models/adaada88/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8/resolve/master/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-int8-2026-06-05.tar.bz2")),
    )

    fun byId(id: String): Entry? = entries.firstOrNull { it.id == id }
    /** 某模型包需要的全部下载条目，按安装顺序（归档在前、声码器在后） */
    fun forPackage(pkgId: String): List<Entry> = entries.filter { it.targetPackageId == pkgId }
    /** 有官方下载源的模型包（Suxin-Light 是魔搭自组包，没有单归档，走 zip 导入） */
    val packagesWithSource: List<ModelPackage> get() = ModelPackages.all.filter { p -> forPackage(p.id).isNotEmpty() }
}
