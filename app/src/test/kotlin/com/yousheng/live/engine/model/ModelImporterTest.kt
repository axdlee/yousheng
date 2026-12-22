package com.yousheng.live.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModelImporterTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(vararg entries: Pair<String, Int>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            entries.forEach { (name, size) ->
                z.putNextEntry(ZipEntry(name))
                z.write(ByteArray(size) { (it % 251).toByte() })
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private var seq = 0
    private fun run(bytes: ByteArray, name: String = "m.zip", pkg: ModelPackage? = null): ModelImporter.Result {
        val n = seq++
        return ModelImporter.importTo(tmp.newFolder("models$n"), tmp.newFolder("cache$n"), ByteArrayInputStream(bytes), name, pkg)
    }

    @Test fun 顶层目录同名则自动识别并校验通过() {
        val r = run(zip(
            "zipvoice-distill-int8/encoder.int8.onnx" to 300, "zipvoice-distill-int8/decoder.int8.onnx" to 200,
            "zipvoice-distill-int8/vocos_24khz.onnx" to 100, "zipvoice-distill-int8/lexicon.txt" to 10,
            "zipvoice-distill-int8/tokens.txt" to 5, "zipvoice-distill-int8/espeak-ng-data/voices/!v/x" to 3,
        ))
        assertEquals(ModelPackages.ZIPVOICE, r.pkg)
        assertTrue(r.missing.joinToString(), r.ok)
        assertEquals(6, r.fileCount)
        assertEquals(618L, r.bytes)
        assertTrue(File(r.dir, "espeak-ng-data/voices/!v/x").isFile)
        // 临时目录必须清掉
        assertEquals(0, File(tmp.root, "cache0").listFiles()?.size ?: 0)
    }

    @Test fun 目录被改名但只有一个顶层目录也能导入() {
        val r = run(zip("my-zipvoice/encoder.int8.onnx" to 1, "my-zipvoice/decoder.int8.onnx" to 1, "my-zipvoice/vocos_24khz.onnx" to 1, "my-zipvoice/lexicon.txt" to 1, "my-zipvoice/tokens.txt" to 1))
        assertTrue(r.ok)
        assertEquals(ModelPackages.ZIPVOICE, r.pkg)
    }

    @Test fun 根目录直接放模型文件按必需文件识别() {
        val r = run(zip("model.int8.onnx" to 50, "tokens.txt" to 5))
        assertEquals(ModelPackages.PARAFORMER, r.pkg)
        assertTrue(r.ok)
    }

    @Test fun 缺必需文件时报告缺失而不是假装成功() {
        val r = run(zip("zipvoice-distill-int8/encoder.int8.onnx" to 1, "zipvoice-distill-int8/tokens.txt" to 1))
        assertFalse(r.ok)
        assertEquals(listOf("decoder.int8.onnx", "vocos_24khz.onnx", "lexicon.txt"), r.missing)
    }

    @Test fun zipSlip条目被拒绝且不落到临时目录之外() {
        val r = run(zip(
            "zipvoice-distill-int8/encoder.int8.onnx" to 1, "zipvoice-distill-int8/decoder.int8.onnx" to 1,
            "zipvoice-distill-int8/vocos_24khz.onnx" to 1, "zipvoice-distill-int8/lexicon.txt" to 1, "zipvoice-distill-int8/tokens.txt" to 1,
            "../evil.txt" to 1, "zipvoice-distill-int8/../../evil2.txt" to 1, "/abs.txt" to 1,
        ))
        assertTrue(r.ok)
        assertEquals(5, r.fileCount)
        assertFalse(File(tmp.root, "evil.txt").exists())
        assertFalse(File(tmp.root, "evil2.txt").exists())
    }

    @Test fun 认不出的压缩包抛明确错误() {
        try { run(zip("foo/bar.bin" to 1)); fail("应当抛 ImportException") } catch (e: ModelImporter.ImportException) {
            assertTrue(e.message!!.contains("认不出"))
        }
    }

    @Test fun 解压总量超过上限即停且清掉临时目录() {
        try {
            ModelImporter.importTo(tmp.newFolder("models"), tmp.newFolder("cache"),
                ByteArrayInputStream(zip("zipvoice-distill-int8/encoder.int8.onnx" to 10, "zipvoice-distill-int8/tokens.txt" to 10)), "m.zip", null, maxUnpackBytes = 15)
            fail("应当抛 ImportException")
        } catch (e: ModelImporter.ImportException) {
            assertTrue(e.message!!.contains("上限"))
        }
        assertEquals(0, File(tmp.root, "cache").listFiles()?.size ?: 0)
    }

    @Test fun Matcha包缺规则fst或分词词典时报告缺失() {
        val d = tmp.newFolder("matcha")
        ModelPackages.MATCHA.required.forEach { f -> File(d, f).also { it.parentFile?.mkdirs() }.writeText("x") }
        assertTrue(ModelPackages.MATCHA.missingIn(d).isEmpty())
        // 0 字节的规则 fst 与只剩空目录的分词词典都算缺（目录本身不能进 required）
        File(d, "date.fst").writeText("")
        File(d, "dict/hmm_model.utf8").delete()
        assertEquals(listOf("date.fst", "dict/hmm_model.utf8"), ModelPackages.MATCHA.missingIn(d))
    }

    @Test fun 单个文件导入要指定包并放进其目录() {
        val r = run(zip().let { "abc".toByteArray() }, name = "tokens.txt", pkg = ModelPackages.SENSEVOICE)
        assertEquals(1, r.fileCount)
        assertTrue(File(r.dir, "tokens.txt").isFile)
        assertEquals(listOf("model.int8.onnx"), r.missing)
        try { run("x".toByteArray(), name = "tokens.txt", pkg = null); fail("应当抛 ImportException") } catch (e: ModelImporter.ImportException) {
            assertTrue(e.message!!.contains("指定"))
        }
    }
}
