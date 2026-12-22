package com.yousheng.live

import com.yousheng.live.core.data.EditorDraft
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ProgramSegment
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.feature.material.MaterialDraft
import com.yousheng.live.feature.plan.FormDraft
import com.yousheng.live.feature.plan.PlanDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 编辑页草稿（第二十轮）：进程被回收后未保存的修改要原样回来，且只覆盖编辑页能改的字段 */
class EditorDraftTest {
    private fun base() = Material(
        id = "m1", title = "库里的标题", displayText = "原文", speechText = "正文", categoryId = "人生哲理",
        origin = MaterialOrigin.CURATED, normalizedHash = "hash", createdAt = 1L, reviewStatus = ReviewStatus.UNREVIEWED, playCount = 7,
    )

    @Test fun 素材草稿往返_只覆盖可编辑字段() {
        val m = base().copy(
            title = "DRAFTX", displayText = "改过的原文", speechText = "改过的正文", categoryId = "冷知识趣闻", tags = "a,b",
            origin = MaterialOrigin.USER, author = "作者", sourceUrl = "https://x", emotion = "暖", tone = "亲切", voiceHint = "轻", musicHint = "钢琴",
            playCount = 99, reviewStatus = ReviewStatus.APPROVED,
        )
        val back = EditorDraft.decode<MaterialDraft>(EditorDraft.encode(MaterialDraft.from(m, isNew = false)))!!
        val applied = back.applyTo(base())
        assertEquals("DRAFTX", applied.title)
        assertEquals("改过的原文", applied.displayText)
        assertEquals("改过的正文", applied.speechText)
        assertEquals("冷知识趣闻", applied.categoryId)
        assertEquals("a,b", applied.tags)
        assertEquals(MaterialOrigin.USER, applied.origin)
        assertEquals("作者", applied.author)
        assertEquals("https://x", applied.sourceUrl)
        assertEquals("暖", applied.emotion)
        assertEquals("亲切", applied.tone)
        assertEquals("轻", applied.voiceHint)
        assertEquals("钢琴", applied.musicHint)
        // 不在编辑页里的字段以库里为准
        assertEquals(7, applied.playCount)
        assertEquals(ReviewStatus.UNREVIEWED, applied.reviewStatus)
        assertEquals("hash", applied.normalizedHash)
    }

    @Test fun 方案草稿往返_段列表带钉住素材() {
        val d = PlanDraft(
            planId = "p1", newPlan = false, name = "深夜档", description = "慢慢说", speed = 0.9f, defaultVoiceId = "v2",
            defaultAiRatio = 40, defaultFreshness = 3,
            segments = listOf(ProgramSegment(id = "s1", categoryId = "冷知识趣闻", value = 5, pinnedMaterialIds = listOf("a", "b"))),
        )
        val back = EditorDraft.decode<PlanDraft>(EditorDraft.encode(d))!!
        assertEquals(d, back)
    }

    @Test fun 栏目草稿往返_少字段补空串() {
        val f = CategoryFormHolder.form
        val back = EditorDraft.decode<FormDraft>(EditorDraft.encode(FormDraft.of("c1", f)))!!
        assertEquals("c1", back.id)
        assertEquals(f, back.form())
        val short = FormDraft("c1", listOf("只有名字"), builtin = false).form()
        assertEquals("只有名字", short.name)
        assertEquals("", short.example)
    }

    @Test fun 解析失败返回空不抛() {
        assertNull(EditorDraft.decode<PlanDraft>(null))
        assertNull(EditorDraft.decode<PlanDraft>("不是 json"))
        assertTrue(EditorDraft.decode<PlanDraft>("{}").let { it?.planId == null })
    }
}
