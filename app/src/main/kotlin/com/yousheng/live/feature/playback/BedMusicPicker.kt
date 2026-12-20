package com.yousheng.live.feature.playback

import com.yousheng.live.core.model.MusicAsset
import kotlin.random.Random

/** 底乐「自动搭配」：把方案栏目的音乐提示（如「古风」）映射到音乐库里的一首曲子。纯函数，便于单测。 */
object BedMusicPicker {
    /**
     * 先取分类或标题含提示词的曲子；没写提示或没有匹配则不限分类。候选里收藏优先，同级随机。
     * 返回 null 表示库里一首都没有（调用方回落到内置资产）。
     */
    fun pick(assets: List<MusicAsset>, hint: String?, random: Random = Random.Default): MusicAsset? {
        val h = hint?.trim()?.takeIf { it.isNotEmpty() }
        val matched = h?.let { k -> assets.filter { it.category == k || it.title.contains(k) } }.orEmpty()
        val pool = matched.ifEmpty { assets }
        val favorites = pool.filter { it.favorite }
        return (if (favorites.isNotEmpty()) favorites else pool).randomOrNull(random)
    }
}
