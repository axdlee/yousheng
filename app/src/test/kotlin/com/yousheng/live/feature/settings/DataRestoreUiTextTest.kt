package com.yousheng.live.feature.settings

import com.yousheng.live.core.data.BackupManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataRestoreUiTextTest {
    @Test fun sizeTextFormatsUnitsAndClampsNegative() {
        assertEquals("0 B", DataRestoreUiText.sizeText(0))
        assertEquals("0 B", DataRestoreUiText.sizeText(-100))
        assertEquals("1 KB", DataRestoreUiText.sizeText(1024))
        assertEquals("2.0 MB", DataRestoreUiText.sizeText(2L * 1024 * 1024))
        assertEquals("1.50 GB", DataRestoreUiText.sizeText((1.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test fun backupSummaryIncludesCountsAndKeyExclusionNotice() {
        val meta = BackupManager.Meta(
            schemaVersion = 12, appVersion = "0.4.2", exportedAt = 1700000000000L,
            counts = mapOf("materials" to 128, "plans" to 5, "categories" to 13, "voiceFiles" to 3, "musicFiles" to 9, "key" to 1),
        )
        val s = DataRestoreUiText.backupSummary(meta)
        assertTrue(s.contains("v0.4.2"))
        assertTrue(s.contains("素材 128 条"))
        assertTrue(s.contains("方案 5 个"))
        assertTrue(s.contains("栏目 13 个"))
        assertTrue(s.contains("本机声音文件 3 个"))
        assertTrue(s.contains("音乐文件 9 首"))
        assertTrue(s.contains("不含 API Key"))
        assertFalse(s.contains("key 1"))
    }

    @Test fun cleanCacheDoneTellsTruthWhenNothingFreedAndWhenPaused() {
        val freed = DataRestoreUiText.cleanCacheDone(5L * 1024 * 1024, 1024, wasPlaying = false)
        assertTrue(freed.contains("已清理 5.0 MB"))
        assertTrue(freed.contains("不受影响"))
        assertFalse(freed.contains("已暂停"))
        val nothing = DataRestoreUiText.cleanCacheDone(0, 2048, wasPlaying = true)
        assertTrue(nothing.contains("已经是干净的"))
        assertTrue(nothing.contains("播讲已暂停"))
    }
}
