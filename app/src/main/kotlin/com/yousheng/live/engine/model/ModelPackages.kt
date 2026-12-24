package com.yousheng.live.engine.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.engine.tts.moss.MossTtsEngine
import com.yousheng.live.engine.model.ModelStore
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * 可导入的本地模型包（PRD 音色中心「模型下载导入校验」）：目录名 + 必需文件是唯一口径；
 * 运行时是否可用仍由各引擎自己的 modelStatus 判定，这里只负责把文件放对位置并校验。
 */
class ModelPackage(val id: String, val title: String, val dirName: String, val required: List<String>) {
    /** 导入目标固定在内部存储 files/models/<dirName>：不依赖外部私有目录，adb push 的目录同样会被引擎优先级规则识别 */
    fun targetDir(context: Context): File = File(context.filesDir, "models/$dirName")

    /** 必需文件缺失或为空都算缺；先做纯词法归一（折叠 ..），包目录本身还不存在时 ../声码器 也能判对 */
    fun missingIn(dir: File): List<String> = required.filter { f -> dir.toPath().resolve(f).normalize().toFile().let { !it.isFile || it.length() == 0L } }
}

object ModelPackages {
    val ZIPVOICE = ModelPackage(
        "zipvoice", "本地 TTS · ZipVoice-Distill INT8", ZipVoiceTtsEngine.MODEL_DIR,
        listOf("encoder.int8.onnx", "decoder.int8.onnx", "vocos_24khz.onnx", "lexicon.txt", "tokens.txt"),
    )
    val SUXIN_LIGHT = ModelPackage(
        "suxin-light", "本地 TTS · Suxin-Light INT8", "suxin-light",
        listOf("model.int8.onnx", "tokens.txt", "lexicon.txt")
    )
    val PARAFORMER = ModelPackage(
        "paraformer", "离线 ASR · Paraformer-Small int8", ModelStore.PARAFORMER_DIR.removePrefix("models/"),
        listOf("model.int8.onnx", "tokens.txt"),
    )
    val SENSEVOICE = ModelPackage(
        "sensevoice", "离线 ASR · SenseVoiceSmall int8（回退）", ModelStore.SENSEVOICE_DIR.removePrefix("models/"),
        listOf("model.int8.onnx", "tokens.txt"),
    )
    /**
     * Matcha-Baker（生产备用引擎，固定中文女声）。官方归档不带 22 kHz 声码器，vocos-22khz-univ.onnx 要单独下载；探针 ModelStore.poc09Config 从 poc09 根（与 matcha 目录平级）读它，
     * 所以必需文件写成 ../vocos-22khz-univ.onnx —— 与探针的既有布局一致，不改已冻结的探针代码。
     * poc09Config 还用 ruleFsts（phone/date/number.fst）与 dictDir（jieba 分词）：缺了它们「张三 2024 年 3 月」这类文本会读错，
     * 目录不能直接进 required（missingIn 只认文件），所以登记 dict 里的两个必需词典文件。
     */
    val MATCHA = ModelPackage(
        "matcha-baker", "本地 TTS 备用 · Matcha-Baker 中文女声", ModelStore.POC09_DIR.removePrefix("models/") + "/matcha-icefall-zh-baker",
        listOf(
            "model-steps-3.onnx", "lexicon.txt", "tokens.txt", "../vocos-22khz-univ.onnx",
            "phone.fst", "date.fst", "number.fst", "dict/jieba.dict.utf8", "dict/hmm_model.utf8",
        ),
    )
    /** X-ASR（生产可选识别模型，流式）：中英 Zipformer，encoder/decoder/joiner 三个 onnx + tokens */
    val XASR = ModelPackage(
        "x-asr", "离线 ASR 可选 · X-ASR Zipformer int8（流式）", ModelStore.XASR_DIR.removePrefix("models/"),
        listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt"),
    )
    /**
     * MOSS-TTS-Nano 100M（OpenMOSS 官方 ONNX 固定采样路径，18 个内置音色，48 kHz）：四张图 + 三份外部权重 + 分词器 + 两份 meta。
     * prefill/decode_step 共用 moss_tts_global_shared.data，采样帧图用 moss_tts_local_shared.data，声码器 decode_step 用 moss_audio_tokenizer_decode_shared.data（ADR 0027：改官方流式解码，decode_full 图不再需要）；
     * 全部放同一目录，ONNX Runtime 按模型文件所在目录解析外部权重。meta 记录张量名，缺失时引擎按 12 层规则生成名字。
     */
    val MOSS_TTS_NANO = ModelPackage(
        MossTtsEngine.ID, "本地 TTS 备用 · MOSS-TTS-Nano 100M（18 个内置音色）", MossTtsEngine.MODEL_DIR,
        listOf(
            MossTtsEngine.FILE_PREFILL, MossTtsEngine.FILE_DECODE_STEP, MossTtsEngine.FILE_FRAME,
            MossTtsEngine.FILE_GLOBAL_DATA, MossTtsEngine.FILE_LOCAL_DATA,
            MossTtsEngine.FILE_CODEC_STEP, MossTtsEngine.FILE_CODEC_DATA,
            MossTtsEngine.FILE_TOKENIZER, MossTtsEngine.FILE_TTS_META, MossTtsEngine.FILE_CODEC_META,
        ),
    )
    val all = listOf(ZIPVOICE, SUXIN_LIGHT, PARAFORMER, SENSEVOICE, MATCHA, MOSS_TTS_NANO, XASR)
    fun byId(id: String) = all.firstOrNull { it.id == id }
    fun byDirName(name: String) = all.firstOrNull { it.dirName == name }
}

/** 从 zip 导入模型包：解压到缓存目录 → 按顶层目录名（或必需文件）识别是哪个包 → 拷进 files/models/<dirName> → 校验。 */
object ModelImporter {
    class ImportException(message: String) : Exception(message)

    data class Result(val pkg: ModelPackage, val dir: File, val missing: List<String>, val fileCount: Int, val bytes: Long) {
        val ok: Boolean get() = missing.isEmpty()
    }

    /** Android 入口：SAF 选中的 uri（zip）。pkg 为 null 时按压缩包内容自动识别。 */
    fun import(context: Context, uri: Uri, pkg: ModelPackage?): Result {
        val name = displayName(context, uri) ?: "model.zip"
        val input = context.contentResolver.openInputStream(uri) ?: throw ImportException("无法读取所选文件")
        return input.use { importTo(File(context.filesDir, "models"), File(context.cacheDir, "model-import"), it, name, pkg) }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    /**
     * 纯 JVM 核心，便于单测。modelsRoot 即 files/models，cacheRoot 放解压临时目录（用完即删）。
     * 文件先写 .part 再 rename：引擎可能正 mmap 着旧模型，原地截断重写会让运行中的推理读到脏数据。
     */
    /** 解压总量上限：最大的包解压后也不到 200 MB，超出的只能是坏包或 zip 炸弹（解压会把缓存盘写满） */
    private const val MAX_UNPACK_BYTES = 3L shl 30

    fun importTo(modelsRoot: File, cacheRoot: File, input: InputStream, name: String, pkg: ModelPackage?, maxUnpackBytes: Long = MAX_UNPACK_BYTES): Result {
        if (!name.lowercase().endsWith(".zip")) {
            val p = pkg ?: throw ImportException("单个文件要指定放进哪个模型包；推荐直接导入整个模型目录的 zip")
            val dst = File(modelsRoot, p.dirName).apply { mkdirs() }
            val out = File(dst, File(name).name)
            input.use { ins -> File(dst, out.name + ".part").outputStream().use { ins.copyTo(it) } }
            File(dst, out.name + ".part").renameTo(out)
            return Result(p, dst, p.missingIn(dst), 1, out.length())
        }
        val tmp = File(cacheRoot, System.nanoTime().toString()).apply { mkdirs() }
        var dstDir: File? = null
        val result = try {
            val entries = unzip(input, tmp, maxUnpackBytes)
            if (entries.isEmpty()) throw ImportException("压缩包里没有文件")
            val target = pkg ?: detect(entries, tmp) ?: throw ImportException(
                "认不出这个压缩包：zip 里的顶层目录名需要是 " + ModelPackages.all.joinToString(" / ") { it.dirName } + " 之一，或直接在根目录放齐模型文件",
            )
            installFrom(sourceDir(tmp, target.dirName), modelsRoot, target).also { dstDir = it.dir }
        } catch (e: Exception) {
            // 中途失败不残留 .part（下次导入会把它当旧文件覆盖，但占着几百 MB）
            dstDir?.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            throw e
        } finally {
            tmp.deleteRecursively()
        }
        return result
    }

    /**
     * 把解好的模型目录装进 files/models/<dirName>：zip 导入与官方归档下载共用这一条路。
     * 每个文件先写 .part 再 rename —— 引擎可能正 mmap 着旧模型，原地截断重写会让运行中的推理读到脏数据。
     * 只覆盖同名文件，不删包内其它文件（用户放进模型目录的东西不受影响）；中途失败清掉残留的 .part。
     */
    fun installFrom(src: File, modelsRoot: File, pkg: ModelPackage): Result {
        val dst = File(modelsRoot, pkg.dirName).apply { mkdirs() }
        var n = 0
        var bytes = 0L
        try {
            src.walkTopDown().filter { it.isFile }.forEach { f ->
                val out = File(dst, f.relativeTo(src).path).apply { parentFile?.mkdirs() }
                val part = File(out.parentFile, out.name + ".part")
                f.copyTo(part, overwrite = true)
                if (out.exists()) out.delete()
                if (!part.renameTo(out)) throw ImportException("无法写入 " + out.name + "，请检查存储空间")
                n++; bytes += f.length()
            }
        } catch (e: Exception) {
            dst.walkTopDown().filter { it.isFile && it.name.endsWith(".part") }.forEach { it.delete() }
            throw e
        }
        return Result(pkg, dst, pkg.missingIn(dst), n, bytes)
    }

    /** 解压；拒绝绝对路径与 ..（zip-slip），目录条目跳过，累计写出超过 [maxBytes] 即停。返回写出的相对路径。 */
    private fun unzip(input: InputStream, into: File, maxBytes: Long): List<String> {
        val root = into.canonicalPath
        val written = mutableListOf<String>()
        var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val rel = e.name.replace('\\', '/').removePrefix("./")
                val safe = rel.isNotEmpty() && !rel.startsWith("/") && rel.split('/').none { it == ".." } && !e.isDirectory
                if (safe) {
                    val f = File(into, rel)
                    if (f.canonicalPath.startsWith(root)) {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = zip.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > maxBytes) throw ImportException("压缩包解压后超过上限，不是模型包")
                                out.write(buf, 0, n)
                            }
                        }
                        written += rel
                    }
                }
                zip.closeEntry()
            }
        }
        return written
    }

    /** 识别：zip 只有一个顶层目录且名字匹配 → 该包；否则根目录放齐了某个包的必需文件 → 该包。 */
    private fun detect(entries: List<String>, tmp: File): ModelPackage? {
        val top = entries.map { it.substringBefore('/') }.toSet()
        if (top.size == 1 && entries.any { it.contains('/') }) {
            ModelPackages.byDirName(top.first())?.let { return it }
            // 目录被改过名：按该目录内放齐了哪个包的必需文件来认
            File(tmp, top.first()).let { d -> ModelPackages.all.firstOrNull { p -> p.missingIn(d).isEmpty() }?.let { return it } }
        }
        return ModelPackages.all.firstOrNull { p -> p.required.all { r -> File(tmp, r).let { it.isFile && it.length() > 0 } } }
    }

    /** 源目录：优先 zip 内与包同名的顶层目录；整个 zip 只有一个目录（被改过名）也接受；否则就是根目录。 */
    private fun sourceDir(tmp: File, dirName: String): File {
        File(tmp, dirName).takeIf { it.isDirectory }?.let { return it }
        val children = tmp.listFiles().orEmpty()
        if (children.size == 1 && children[0].isDirectory) return children[0]
        return tmp
    }
}
