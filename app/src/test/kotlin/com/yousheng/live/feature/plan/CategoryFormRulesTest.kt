package com.yousheng.live.feature.plan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryFormRulesTest {
    private fun v(name: String = "诗词", len: String = "") = CategoryFormRules.validate(name, len)

    @Test fun normalNameAndEmptyLengthPass() {
        val r = v()
        assertNull(r.nameError); assertNull(r.nameHint); assertNull(r.lengthError)
        assertTrue(r.canSave)
    }

    @Test fun singleCharNameIsBlockedButLongNameOnlyWarns() {
        val one = v(name = "诗")
        assertTrue(one.nameError!!.contains("至少 2 个字")); assertFalse(one.canSave)
        val long = v(name = "生活小知识感悟")
        assertNull(long.nameError); assertTrue(long.nameHint!!.contains("7 个字")); assertTrue(long.canSave)
        // 首尾空白不算字数：带空格的单字名照样拦；空名由页面的 isNotBlank 另拦
        assertNotNull(v(name = "  诗 ").nameError)
        assertNull(v(name = "").nameError)
    }

    @Test fun defaultLengthMustBeLowerDashUpper() {
        val bad = v(len = "约 500 字")
        assertTrue(bad.lengthError!!.contains("下限-上限")); assertFalse(bad.canSave)
        val eq = v(len = "900-900")
        assertTrue(eq.lengthError!!.contains("下限要比上限小")); assertFalse(eq.canSave)
        val rev = v(len = "900-500")
        assertTrue(rev.lengthError!!.contains("下限要比上限小"))
        val ok = v(len = " 500 - 900 ")
        assertNull(ok.lengthError); assertTrue(ok.canSave)
    }
}
