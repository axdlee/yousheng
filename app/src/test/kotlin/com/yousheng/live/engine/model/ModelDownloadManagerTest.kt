package com.yousheng.live.engine.model

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelDownloadManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun manifest(url: String = "https://models.example.invalid/zipvoice.zip", sha: String = "0".repeat(64)) =
        ModelDownloadManager.Manifest(ModelPackages.ZIPVOICE.id, "test", url, sha, 1024)

    @Test fun 拒绝非Https下载源() {
        try { ModelDownloadManager.download(manifest("http://example.com/model"), File(tmp.root, "m.zip")); throw AssertionError("应拒绝 HTTP") }
        catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("HTTPS")) }
    }

    @Test fun 拒绝非法Sha或大小() {
        try { ModelDownloadManager.download(manifest(sha = "bad"), File(tmp.root, "m.zip")); throw AssertionError("应拒绝非法 SHA") }
        catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("SHA")) }
        try { ModelDownloadManager.download(manifest().copy(bytes = 0), File(tmp.root, "m2.zip")); throw AssertionError("应拒绝非法大小") }
        catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("大小")) }
    }

    /** fetch 不走网络，直接把本地归档拷过去：验证 zipvoice 条目解包装进 models/zipvoice-distill-int8，声码器条目落到包目录内，Matcha 声码器落到 poc09 根 */
    @Test fun 归档与单文件条目装进各自模型目录() {
        val models = tmp.newFolder("models"); val work = tmp.newFolder("work")
        val archive = tmp.newFile("zipvoice.tar.bz2")
        TarArchiveOutputStream(BZip2CompressorOutputStream(archive.outputStream())).use { t ->
            for ((p, c) in listOf("sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/encoder.int8.onnx" to "e", "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/decoder.int8.onnx" to "d", "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/lexicon.txt" to "l", "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/tokens.txt" to "t")) {
                val b = c.toByteArray(); val en = TarArchiveEntry(p).apply { size = b.size.toLong() }; t.putArchiveEntry(en); t.write(b); t.closeArchiveEntry()
            }
        }
        val vocos = tmp.newFile("vocos_24khz.onnx").apply { writeText("v") }
        val fetch: (ModelDownloadCatalog.Entry, File) -> ModelDownloadManager.Progress = { e, target -> (if (e.isArchive) archive else vocos).copyTo(target, overwrite = true); ModelDownloadManager.Progress(ModelDownloadManager.State.READY, target.length(), target.length()) }
        val r1 = ModelDownloadManager.install(ModelDownloadCatalog.byId("zipvoice")!!, models, work, fetch = fetch)
        assertEquals(listOf("vocos_24khz.onnx"), r1.missing)
        assertEquals(ModelDownloadManager.State.READY, r1.state) // 归档自己装好了就算 READY，否则 start() 不会接着下声码器
        assertFalse(r1.ok) // 但整包还没齐
        assertTrue(File(models, "zipvoice-distill-int8/decoder.int8.onnx").isFile)
        assertFalse(File(work, "zipvoice.download").exists())
        val r2 = ModelDownloadManager.install(ModelDownloadCatalog.byId("vocos-24k")!!, models, work, fetch = fetch)
        assertTrue(r2.ok); assertEquals("v", File(models, "zipvoice-distill-int8/vocos_24khz.onnx").readText())
        val r3 = ModelDownloadManager.install(ModelDownloadCatalog.byId("vocos-22k")!!, models, work, fetch = fetch)
        assertEquals("v", File(models, "poc09/vocos-22khz-univ.onnx").readText())
        assertEquals(ModelDownloadManager.State.READY, r3.state) // 声码器自己落位了
        assertFalse(r3.ok) // matcha 归档还没下，包仍不完整
    }

    /** 整包流程：归档装好后要接着下声码器；声码器下载失败就停在失败并把还缺的文件列出来 */
    @Test fun 归档装好后接着下声码器() {
        val models = tmp.newFolder("models"); val work = tmp.newFolder("work")
        val archive = tmp.newFile("matcha.tar.bz2")
        TarArchiveOutputStream(BZip2CompressorOutputStream(archive.outputStream())).use { t ->
            // 官方归档的文件清单（2026-12-23 核对）：三个规则 fst 与 jieba 词典也在包里，缺了它们导入不能判「就绪」
            for ((p, c) in listOf("matcha-icefall-zh-baker/model-steps-3.onnx" to "m", "matcha-icefall-zh-baker/lexicon.txt" to "l", "matcha-icefall-zh-baker/tokens.txt" to "t",
                "matcha-icefall-zh-baker/phone.fst" to "p", "matcha-icefall-zh-baker/date.fst" to "d", "matcha-icefall-zh-baker/number.fst" to "n",
                "matcha-icefall-zh-baker/dict/jieba.dict.utf8" to "j", "matcha-icefall-zh-baker/dict/hmm_model.utf8" to "h")) {
                val b = c.toByteArray(); val en = TarArchiveEntry(p).apply { size = b.size.toLong() }; t.putArchiveEntry(en); t.write(b); t.closeArchiveEntry()
            }
        }
        val vocos = tmp.newFile("vocos-22khz-univ.onnx").apply { writeText("v") }
        var failVocos = true
        val fetch: (ModelDownloadCatalog.Entry, File) -> ModelDownloadManager.Progress = { e, target ->
            if (e.isArchive) { archive.copyTo(target, overwrite = true); ModelDownloadManager.Progress(ModelDownloadManager.State.READY, target.length(), target.length()) }
            else if (failVocos) ModelDownloadManager.Progress(ModelDownloadManager.State.FAILED, 0, target.length(), "下载源返回 HTTP 503")
            else { vocos.copyTo(target, overwrite = true); ModelDownloadManager.Progress(ModelDownloadManager.State.READY, target.length(), target.length()) }
        }
        val pkg = ModelPackages.MATCHA
        val r1 = ModelDownloadManager.installMissing(pkg, ModelDownloadCatalog.forPackage(pkg.id), models, work, fetch = fetch)
        assertEquals(ModelDownloadManager.State.FAILED, r1.state)
        assertTrue(r1.message, r1.message.contains("../vocos-22khz-univ.onnx") && r1.message.contains("503")) // 失败原因和还缺的文件都在
        assertTrue(File(models, "poc09/matcha-icefall-zh-baker/model-steps-3.onnx").isFile) // 归档已经装进去了，重试只需补声码器
        failVocos = false
        var progressCalls = 0
        val r2 = ModelDownloadManager.installMissing(pkg, ModelDownloadCatalog.forPackage(pkg.id), models, work, onProgress = { _, _ -> progressCalls++ }, fetch = fetch)
        assertEquals(ModelDownloadManager.State.READY, r2.state)
        assertEquals(emptyList<String>(), r2.missing)
        assertEquals("v", File(models, "poc09/vocos-22khz-univ.onnx").readText())
        assertEquals(1, progressCalls) // 归档已就绪不再重下，只走了声码器这一条
    }

    @Test fun 取消后整包标记为已取消() {
        val models = tmp.newFolder("models"); val work = tmp.newFolder("work")
        val pkg = ModelPackages.MATCHA
        val r = ModelDownloadManager.installMissing(pkg, ModelDownloadCatalog.forPackage(pkg.id), models, work, isActive = { false }, fetch = { _, _ -> throw IllegalStateException("不该下载") })
        assertEquals(ModelDownloadManager.State.CANCELLED, r.state)
        assertTrue(r.message.contains("续传"))
    }

    @Test fun 目录里每个条目都指向已注册的模型包() {
        for (e in ModelDownloadCatalog.entries) assertTrue(e.id, ModelPackages.byId(e.targetPackageId) != null)
        assertEquals(setOf("zipvoice", "paraformer", "sensevoice", "x-asr", "matcha-baker", "moss-nano"), ModelDownloadCatalog.packagesWithSource.map { it.id }.toSet())
    }

    /** MOSS 是单文件逐条下载（不走归档）：10 条 filePath 必须与模型包 required 一一对应，缺一条引擎就起不来，多一条白下 */
    @Test fun MOSS下载条目与模型包必需文件一一对应() {
        val pkg = ModelPackages.byId("moss-nano")!!
        val files = ModelDownloadCatalog.forPackage(pkg.id).map { it.filePath }
        assertTrue(files.none { it == null })
        assertEquals(pkg.required.toSet(), files.toSet())
        assertEquals(pkg.required.size, files.size)
        // 大文件在前：测速探针拿第一条
        assertTrue(ModelDownloadCatalog.forPackage(pkg.id).first().bytes > 400_000_000L)
        // 魔搭只给哈希一致的文件做备用源；两份 meta 魔搭是旧版，不能给 alt
        for (e in ModelDownloadCatalog.forPackage(pkg.id)) {
            if (e.filePath!!.endsWith(".json")) assertTrue(e.id, e.altUrls.isEmpty()) else assertTrue(e.id, e.altUrls.any { it.startsWith("https://www.modelscope.cn/") })
        }
    }

    @Test fun 允许其它模型使用同一下载器() {
        val m = manifest().copy(id = ModelPackages.PARAFORMER.id)
        val p = ModelDownloadManager.download(m, File(tmp.root, "m.tar.bz2"))
        assertEquals(ModelDownloadManager.State.FAILED, p.state)
        assertTrue(p.message.isNotBlank())
    }
}
