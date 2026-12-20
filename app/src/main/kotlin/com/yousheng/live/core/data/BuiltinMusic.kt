package com.yousheng.live.core.data

import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.MusicAsset

/**
 * 内置底乐库：真正的音乐，来自 Kevin MacLeod（incompetech.com），CC BY 4.0（允许商用与再分发，须署名）。
 * 文件在 assets/music/（128 kbps mp3，loudnorm 统一到 -18 LUFS；30 分钟的 Fluidscape 截了前 5 分钟并加淡入淡出）。
 * 曲目与署名清单也是音乐中心「关于内置底乐」的数据源；署名是许可证要求，不能删。
 */
object BuiltinMusic {
    const val AUTHOR = "Kevin MacLeod（incompetech.com）"
    const val LICENSE = "CC BY 4.0"
    const val LICENSE_URL = "https://creativecommons.org/licenses/by/4.0/"
    const val LEGACY_ID = "music-bed-probe"

    data class Track(
        val id: String,
        val file: String,
        /** 中文雅名 */
        val title: String,
        val category: String,
        val durationMs: Long,
        /** 原曲名（署名用） */
        val origin: String,
    ) {
        val assetPath: String get() = "asset:///music/" + file
        val sourceUrl: String get() = "https://incompetech.com/music/royalty-free/mp3-royaltyfree/" + origin.replace(" ", "%20") + ".mp3"
        fun toAsset() = MusicAsset(id = id, title = title, category = category, path = assetPath, durationMs = durationMs, builtin = true)
    }

    val tracks = listOf(
        Track("music-builtin-01", "01-night-piano.mp3", "夜琴", "钢琴", 249_077, "Meditation Impromptu 02"),
        Track("music-builtin-02", "02-quiet-thought.mp3", "静思", "轻音乐", 177_391, "Deliberate Thought"),
        Track("music-builtin-03", "03-flowing.mp3", "流光", "环境", 300_000, "Fluidscape"),
        Track("music-builtin-04", "04-warm-sun.mp3", "暖日", "欢快", 363_750, "Wholesome"),
        Track("music-builtin-05", "05-lobby.mp3", "午后", "欢快", 193_125, "Lobby Time"),
        Track("music-builtin-06", "06-guzheng-city.mp3", "筝城", "古风", 114_000, "Guzheng City"),
        Track("music-builtin-07", "07-river-fire.mp3", "川火", "古风", 400_000, "River Fire"),
    )

    /** 条目间隙垫底 / 库里没歌时的默认底乐：最不抢戏的一首 */
    val defaultBed: Track get() = tracks[1]

    /** 按曲目 id 幂等同步：老库升级也能拿到新内置曲（不动收藏状态），并清掉早期合成版「小筑底乐」 */
    suspend fun sync(db: YouShengDatabase) {
        val dao = db.musicAssetDao()
        val missing = tracks.filter { dao.byId(it.id) == null }.map { it.toAsset() }
        if (missing.isNotEmpty()) dao.insertAll(missing)
        dao.byId(LEGACY_ID)?.let { dao.delete(it) }
    }
}

