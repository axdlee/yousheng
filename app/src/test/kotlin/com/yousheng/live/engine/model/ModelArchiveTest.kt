package com.yousheng.live.engine.model

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 用 commons-compress 现场打 tar.bz2，验证官方归档的解包、去顶层目录与安全限制，再验证下载安装链路的目录映射 */
class ModelArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    /** files: 相对路径 → 内容；按官方归档习惯写成一个顶层目录 + 若干文件 */
    private fun tarBz2(out: File, vararg files: Pair<String, String>, raw: List<Pair<String, String>> = emptyList()) {
        TarArchiveOutputStream(BZip2CompressorOutputStream(out.outputStream().buffered())).use { t ->
            for ((path, content) in files.toList() + raw) {
                val bytes = content.toByteArray()
                val e = TarArchiveEntry(path).apply { size = bytes.size.toLong() }
                t.putArchiveEntry(e); t.write(bytes); t.closeArchiveEntry()
            }
        }
    }

    @Test fun 解包后去掉唯一的顶层目录() {
        val archive = tmp.newFile("m.tar.bz2")
        tarBz2(archive, "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/encoder.int8.onnx" to "enc", "sherpa-onnx-zipvoice-distill-int8-zh-en-emilia/espeak-ng-data/en_dict" to "x")
        val into = tmp.newFolder("x")
        val written = mutableListOf<Long>()
        val root = ModelArchive.extract(archive, into, onProgress = { written += it })
        assertEquals("sherpa-onnx-zipvoice-distill-int8-zh-en-emilia", root.name)
        assertEquals("enc", File(root, "encoder.int8.onnx").readText())
        assertEquals("x", File(root, "espeak-ng-data/en_dict").readText())
        assertEquals(4L, written.last())
    }

    @Test fun 根目录直接放文件时原样返回() {
        val archive = tmp.newFile("flat.tar.bz2")
        tarBz2(archive, "tokens.txt" to "a", "model.int8.onnx" to "b")
        val into = tmp.newFolder("flat")
        val root = ModelArchive.extract(archive, into)
        assertEquals(into.canonicalFile, root.canonicalFile)
        assertTrue(File(root, "model.int8.onnx").isFile)
    }

    @Test fun 拒绝穿越路径() {
        val archive = tmp.newFile("evil.tar.bz2")
        tarBz2(archive, raw = listOf("ok.txt" to "1", "../evil.txt" to "2"))
        try { ModelArchive.extract(archive, tmp.newFolder("e")); fail("应拒绝 ..") } catch (e: ModelArchive.ArchiveException) { assertTrue(e.message!!.contains("不安全")) }
        assertFalse(File(tmp.root, "evil.txt").exists())
    }

    @Test fun 超过解压上限即停() {
        val archive = tmp.newFile("big.tar.bz2")
        tarBz2(archive, "a/one" to "123456", "a/two" to "123456")
        try { ModelArchive.extract(archive, tmp.newFolder("b"), maxBytes = 10); fail("应超限") } catch (e: ModelArchive.ArchiveException) { assertTrue(e.message!!.contains("上限")) }
    }
}
