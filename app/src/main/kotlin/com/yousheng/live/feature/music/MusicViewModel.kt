package com.yousheng.live.feature.music

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.MusicAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** 音乐中心（PRD 467）：导入本地音频、分类、收藏（收藏的作为底乐优先）、删除；生成配乐属于后续 AI 项。 */
class MusicViewModel(private val db: YouShengDatabase, private val ctx: Context) : ViewModel() {
    val items: StateFlow<List<MusicAsset>> = db.musicAssetDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val message = MutableStateFlow<String?>(null)
    val importing = MutableStateFlow(false)

    suspend fun byId(id: String): MusicAsset? = withContext(Dispatchers.IO) { db.musicAssetDao().byId(id) }

    /** SAF 选中的音频复制进 files/music，时长用 MediaMetadataRetriever 读取。 */
    fun import(uri: Uri, category: String, title: String) = viewModelScope.launch {
        importing.value = true
        try {
            withContext(Dispatchers.IO) {
                val name = (title.ifBlank { uri.lastPathSegment?.substringAfterLast("/") ?: "music" }) + "_" + UUID.randomUUID().toString().take(6)
                val ext = ctx.contentResolver.getType(uri)?.substringAfterLast('/')?.let { if (it == "mpeg") "mp3" else it } ?: "mp3"
                val dir = File(ctx.filesDir, "music").apply { mkdirs() }
                val file = File(dir, name + "." + ext)
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    // 先看文档提供者报的大小，再在拷贝时硬性截断：两条路都卡 50 MB
                    val declared = runCatching {
                        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                            if (c.moveToFirst()) (c.getLong(0) ?: -1L) else -1L
                        }
                    }.getOrDefault(-1L) ?: -1L
                    if (declared > MAX_IMPORT_BYTES) throw IllegalStateException("文件 " + mb(declared) + " MB，超过 50 MB 上限，换一个更小的文件或先压缩")
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = ins.read(buf); if (n < 0) break
                            total += n
                            if (total > MAX_IMPORT_BYTES) { throw IllegalStateException("文件超过 50 MB 上限，换一个更小的文件或先压缩") }
                            out.write(buf, 0, n)
                        }
                    }
                } ?: error("无法读取所选文件")

                val dur = runCatching { MediaMetadataRetriever().let { r -> r.setDataSource(file.absolutePath); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L } }.getOrDefault(0L)
                db.musicAssetDao().upsert(MusicAsset(id = "music-" + UUID.randomUUID().toString().take(8), title = title.ifBlank { name }, category = category, path = file.absolutePath, durationMs = dur, builtin = false))
            }
            message.value = "已导入「" + title + "」"
        } catch (e: Exception) { message.value = "导入失败：" + e.message } finally { importing.value = false }
    }

    fun setFavorite(m: MusicAsset, on: Boolean) = viewModelScope.launch { db.musicAssetDao().setFavorite(m.id, on); if (on) message.value = "「" + m.title + "」已设为底乐优先（下一段起生效）" }
    fun setCategory(m: MusicAsset, category: String) = viewModelScope.launch { db.musicAssetDao().upsert(m.copy(category = category)) }
    fun delete(m: MusicAsset) = viewModelScope.launch(Dispatchers.IO) { db.musicAssetDao().delete(m); if (!m.builtin) File(m.path).delete() }
    fun consume() { message.value = null }

    companion object {
        val CATEGORIES = listOf("轻音乐", "古风", "环境", "欢快", "钢琴", "其他")
        /** 单个导入文件上限（用户 12-20 定：50 MB） */
        const val MAX_IMPORT_BYTES = 50L * 1024 * 1024
        fun mb(bytes: Long) = String.format(java.util.Locale.US, "%.1f", bytes / 1024.0 / 1024.0)
        fun factory(ctx: Context) = viewModelFactory { initializer { MusicViewModel(AppGraph.db, ctx.applicationContext) } }
    }
}
