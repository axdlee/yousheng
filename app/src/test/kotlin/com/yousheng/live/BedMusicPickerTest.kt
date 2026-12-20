package com.yousheng.live

import com.yousheng.live.core.model.MusicAsset
import com.yousheng.live.feature.playback.BedMusicPicker
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BedMusicPickerTest {
    private fun asset(id: String, category: String, title: String = id, favorite: Boolean = false) =
        MusicAsset(id, title, category, "/m/$id.mp3", 60_000L, builtin = true, favorite = favorite)
    private val light = asset("light", "轻音乐", "小筑底乐")
    private val gufeng = asset("gufeng", "古风", "烟雨江南")
    private val piano = asset("piano", "钢琴", "夜曲")
    private val all = listOf(light, gufeng, piano)

    @Test fun 分类匹配提示词() {
        assertEquals(gufeng, BedMusicPicker.pick(all, "古风", Random(1)))
    }

    @Test fun 标题包含提示词也算匹配() {
        // 「江南」不在任何分类里，只有 古风 那首的标题「烟雨江南」含它
        assertEquals(gufeng, BedMusicPicker.pick(all, "江南", Random(1)))
    }

    @Test fun 没有匹配则不限分类且收藏优先() {
        val fav = asset("fav", "环境", "溪流", favorite = true)
        assertEquals(fav, BedMusicPicker.pick(all + fav, "爵士", Random(1)))
    }

    @Test fun 空提示等价于不限分类() {
        val picks = (1..20).map { BedMusicPicker.pick(all, null, Random(it)) }
        assertTrue(picks.all { it in all })
        assertTrue(BedMusicPicker.pick(all, "   ", Random(3)) in all)
    }

    @Test fun 匹配到多首时收藏的必中() {
        val fav = asset("fav2", "古风", "明月", favorite = true)
        val picks = (1..20).map { BedMusicPicker.pick(all + fav, "古风", Random(it)) }
        assertTrue(picks.all { it == fav })
    }

    @Test fun 库为空返回null() {
        assertNull(BedMusicPicker.pick(emptyList(), "古风", Random(1)))
    }
}
