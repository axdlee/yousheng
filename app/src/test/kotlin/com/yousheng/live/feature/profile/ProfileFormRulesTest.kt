package com.yousheng.live.feature.profile

import com.yousheng.live.core.model.StageRule
import com.yousheng.live.core.model.StageRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileFormRulesTest {
    private fun stage(label: String) = StageRule("k", label, emptyList(), "")

    @Test fun defaultProfilePasses() {
        val r = ProfileFormRules.validate("小筑", StageRules.DEFAULTS)
        assertNull(r.nameError); assertTrue(r.stageErrors.isEmpty()); assertTrue(r.canSave)
    }

    @Test fun emptyAndOverlongNameAreBlocked() {
        assertTrue(ProfileFormRules.validate("   ", StageRules.DEFAULTS).nameError!!.contains("不能为空"))
        val long = "一二三四五六七八九十十二三四"
        val r = ProfileFormRules.validate(long, StageRules.DEFAULTS)
        assertEquals(ProfileFormRules.NAME_MAX + 2, long.length)
        assertTrue(r.nameError!!.contains("最多 12 个字（现在 14 个）")); assertFalse(r.canSave)
    }

    @Test fun overlongStageLabelIsReportedByIndex() {
        val r = ProfileFormRules.validate("小筑", listOf(stage("开场"), stage("一二三四五六七八九")))
        assertNull(r.nameError)
        assertEquals(setOf(1), r.stageErrors.keys)
        assertTrue(r.stageErrors[1]!!.contains("最多 8 个字（现在 9 个）"))
        assertFalse(r.canSave)
        // 恰好 8 个字、首尾空白不算：都放行
        assertTrue(ProfileFormRules.validate("小筑", listOf(stage(" 一二三四五六七八 "))).canSave)
        assertFalse(ProfileFormRules.validate("小筑", listOf(stage(" "))).canSave)
    }
}
