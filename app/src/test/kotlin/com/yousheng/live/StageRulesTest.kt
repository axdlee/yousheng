package com.yousheng.live

import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.StageRule
import com.yousheng.live.core.model.StageRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StageRulesTest {
    @Test
    fun defaultsAreGenericAndUnbound() {
        val d = StageRules.DEFAULTS
        assertEquals(listOf("开场", "正题", "互动", "收尾"), d.map { it.label })
        assertTrue(d.all { it.categories.isEmpty() })
        assertEquals(4, d.map { it.key }.toSet().size)
        // 不再写死任何主题词（旧版 CraftStage 绑了「葫芦手作」示例栏目）
        assertTrue(d.none { it.label.contains("葫芦") || it.label.contains("手作") || it.note.contains("葫芦") || it.note.contains("手作") })
        assertEquals("open", StageRules.DEFAULT_KEY)
    }

    @Test
    fun ofUsesProfileStagesOrFallsBackToDefaults() {
        assertEquals(StageRules.DEFAULTS, StageRules.of(BroadcasterProfile()))
        val custom = listOf(StageRule("st-a", "讲茶", listOf("cat-1"), "慢慢讲"), StageRule("st-b", "泡茶"))
        assertEquals(custom, StageRules.of(BroadcasterProfile(stages = custom)))
        // 只有空白阶段时仍回默认
        assertEquals(StageRules.DEFAULTS, StageRules.of(BroadcasterProfile(stages = listOf(StageRule("", " ")))))
    }

    @Test
    fun resolveOnlyLooksAtEffectiveStages() {
        val p = BroadcasterProfile()
        assertEquals("开场", StageRules.resolve(p, "open")?.label)
        // 旧版手作阶段 key 不再能被解析
        assertNull(StageRules.resolve(p, "select"))
        assertNull(StageRules.resolve(p, "make"))
        val custom = BroadcasterProfile(stages = listOf(StageRule("st-a", "讲茶")))
        assertEquals("讲茶", StageRules.resolve(custom, "st-a")?.label)
        assertNull(StageRules.resolve(custom, "open"))
    }

    @Test
    fun isMakingReadsExplicitFlag() {
        assertTrue(StageRules.isMaking(StageRule("main", "正题", moreSilence = true)))
        assertFalse(StageRules.isMaking(StageRule("chat", "互动")))
        // 兼容旧数据：key=make 的阶段仍算多留白
        assertTrue(StageRules.isMaking(StageRule("make", "制作")))
        // 名称里带「制作」但没开多留白的不算（不再靠正则猜）
        assertFalse(StageRules.isMaking(StageRule("st-x", "制作心得")))
    }
}