package com.yousheng.live.engine.ai

import com.yousheng.live.core.model.Material

/**
 * 栏目内容规格（用户 2026-12-20：素材太短、诗词只有原文没有讲解、「没有讲解的诗词不要播」）。
 * 讲解类素材按「撑得起一段节目」定篇幅；正文短于 [Spec.playableMinChars] 的条目视为「简注」
 * （种子诗词的「原文 + 一句话」、素材包里的纯原文），调度与库存都不再自动选用，
 * 只能经 AI 讲解（ContentDirector.rewrite）写成正式节目后才进入播讲；人工固定的素材不受此限。
 */
object ContentSpec {
    data class Spec(val minChars: Int, val maxChars: Int, val playableMinChars: Int) {
        val range: String get() = "$minChars–$maxChars"
    }

    /** 诗词 / 历史典故 / 文化 / 审美：一篇讲透，约 3–5 分钟 */
    private val deep = Spec(700, 1200, 300)
    /** 手艺 / 感悟 / 怀旧 / 暖声 / 作品故事：约 2–4 分钟 */
    private val medium = Spec(500, 900, 250)
    private val byCategory: Map<String, Spec> = mapOf(
        "poetry" to deep, "history" to deep, "gourd-culture" to deep, "aesthetics" to deep,
        "gourd-craft" to medium, "craft" to medium, "thoughts" to medium, "nostalgia" to medium, "warm" to medium, "work-story" to medium,
        "dialogue" to Spec(450, 900, 50),
        "jokes" to Spec(150, 350, 40),
        "riddles" to Spec(80, 200, 30),
    )

    /** 自定义栏目：没有明确篇幅要求时给一个温和下限，只挡住明显残缺的条目 */
    val fallback = Spec(400, 800, 60)

    /** 讲解类栏目：生成走解读式播讲、补货优先把简注写成节目 */
    val interpretive: Set<String> = setOf("poetry", "history", "gourd-culture", "aesthetics", "gourd-craft", "craft", "thoughts", "nostalgia", "warm", "work-story")

    fun of(categoryId: String): Spec = byCategory[categoryId] ?: fallback
    fun rangeOf(categoryId: String): String = of(categoryId).range

    /** 简注：正文短到撑不起讲解。人工固定（pinned）的素材由调用方放行。 */
    fun isSketch(m: Material): Boolean = m.speechText.trim().length < of(m.categoryId).playableMinChars
}
