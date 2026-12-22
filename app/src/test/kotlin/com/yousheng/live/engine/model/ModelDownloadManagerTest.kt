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
        assertTrue(File(models, "zipvoice-distill-int8/decoder.int8.onnx").isFile)
        assertFalse(File(work, "zipvoice.download").exists())
        val r2 = ModelDownloadManager.install(ModelDownloadCatalog.byId("vocos-24k")!!, models, work, fetch = fetch)
        assertTrue(r2.ok); assertEquals("v", File(models, "zipvoice-distill-int8/vocos_24khz.onnx").readText())
        val r3 = ModelDownloadManager.install(ModelDownloadCatalog.byId("vocos-22k")!!, models, work, fetch = fetch)
        assertEquals("v", File(models, "poc09/vocos-22khz-univ.onnx").readText())
        assertFalse(r3.ok) // matcha 归档还没下，包仍不完整
    }

    @Test fun 目录里每个条目都指向已注册的模型包() {
        for (e in ModelDownloadCatalog.entries) assertTrue(e.id, ModelPackages.byId(e.targetPackageId) != null)
        assertEquals(setOf("zipvoice", "paraformer", "sensevoice", "x-asr", "matcha-baker"), ModelDownloadCatalog.packagesWithSource.map { it.id }.toSet())
    }

    @Test fun 允许其它模型使用同一下载器() {
        val m = manifest().copy(id = ModelPackages.PARAFORMER.id)
        val p = ModelDownloadManager.download(m, File(tmp.root, "m.tar.bz2"))
        assertEquals(ModelDownloadManager.State.FAILED, p.state)
        assertTrue(p.message.isNotBlank())
    }
}
