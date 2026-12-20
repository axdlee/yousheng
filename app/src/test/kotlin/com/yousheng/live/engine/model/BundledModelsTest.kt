package com.yousheng.live.engine.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 内置模型释放计划（ADR 0016）：只按「存在且大小一致」判断，截断的文件要重做 */
class BundledModelsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun plan_skipsFilesAlreadyInPlace() {
        val root = tmp.newFolder("files")
        val a = java.io.File(root, "models/zipvoice/a.onnx").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        assertTrue(a.isFile)
        val plan = BundledModels.plan(
            listOf(BundledModels.Entry("models/zipvoice/a.onnx", 10), BundledModels.Entry("models/zipvoice/b.txt", 3)),
            root,
        )
        assertEquals(listOf("models/zipvoice/b.txt"), plan.map { it.path })
    }

    @Test fun plan_recopiesTruncatedFile() {
        val root = tmp.newFolder("files")
        java.io.File(root, "models/p/model.int8.onnx").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(5)) }
        val plan = BundledModels.plan(listOf(BundledModels.Entry("models/p/model.int8.onnx", 10)), root)
        assertEquals(1, plan.size)
    }

    @Test fun progressPercentAndFinished() {
        assertEquals(25, BundledModels.Progress(running = true, bytesDone = 50, bytesTotal = 200).percent)
        assertEquals(100, BundledModels.Progress().percent)
        assertFalse(BundledModels.Progress(running = true, filesDone = 2, filesTotal = 2).finished)
        assertTrue(BundledModels.Progress(filesDone = 2, filesTotal = 2).finished)
        assertFalse(BundledModels.Progress().finished)
    }
}
