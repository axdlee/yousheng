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
                val name = (title.ifBlank { suggestedTitle(uri) }) + "_" + UUID.randomUUID().toString().take(6)
                // 真机 12-20：ColorOS 媒体库 URI 给的 mime 是 audio/x-wav、lastPathSegment 是「audio:1000024835」——扩展名与文件名都要规整，否则 MediaMetadataRetriever 读不到时长
                val ext = extensionOf(ctx.contentResolver.getType(uri))
                val dir = File(ctx.filesDir, "music").apply { mkdirs() }
                val file = File(dir, name.replace(Regex("[^\\p{L}\\p{N}_-]"), "_") + "." + ext)
                try { ctx.contentResolver.openInputStream(uri)?.use { ins ->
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
                } ?: error("无法读取所选文件") } catch (e: Exception) { file.delete(); throw e }

                val dur = runCatching { MediaMetadataRetriever().let { r -> r.setDataSource(file.absolutePath); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L } }.getOrDefault(0L)
                db.musicAssetDao().upsert(MusicAsset(id = "music-" + UUID.randomUUID().toString().take(8), title = title.ifBlank { name }, category = category, path = file.name, durationMs = dur, builtin = false))  // 只存文件名：绝对路径含包名，备份恢复到另一个包（debug↔release）就是死路径（第十轮审计）
            }
            message.value = "已导入「" + title + "」"
        } catch (e: Exception) { message.value = "导入失败：" + e.message } finally { importing.value = false }
    }

    fun setFavorite(m: MusicAsset, on: Boolean) = viewModelScope.launch { db.musicAssetDao().setFavorite(m.id, on); if (on) message.value = "「" + m.title + "」已设为底乐优先（下一段起生效）" }
    fun setCategory(m: MusicAsset, category: String) = viewModelScope.launch { db.musicAssetDao().upsert(m.copy(category = category)) }
    /** 用户导入的音乐都在 files/music/<文件名>（Migration 10→11 已把旧的绝对路径规整成文件名）。 */
    fun fileOf(m: MusicAsset): File = File(File(ctx.filesDir, "music"), m.path)
    fun delete(m: MusicAsset) = viewModelScope.launch(Dispatchers.IO) { if (!m.builtin) fileOf(m).delete(); db.musicAssetDao().delete(m) }
    fun consume() { message.value = null }

    /** 导入对话框预填的名称：文档显示名 → 去掉扩展名；拿不到时用 URI 末段并去掉「audio:12345_」这类前缀。 */
    fun suggestedTitle(uri: Uri): String {
        val shown = runCatching {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.trim().orEmpty()
        val raw = shown.ifEmpty { uri.lastPathSegment?.substringAfterLast('/') ?: "" }
        return raw.replace(Regex("^[a-z]+:\\d+_?"), "").substringBeforeLast('.', raw).ifBlank { "music" }
    }

    companion object {
        val CATEGORIES = listOf("轻音乐", "古风", "环境", "欢快", "钢琴", "其他")
        /** mime 子类型 → 文件扩展名（wav/x-wav → wav，mpeg → mp3 …） */
        fun extensionOf(mime: String?): String = when (mime?.substringAfterLast('/')?.lowercase()) {
            "mpeg", "mp3" -> "mp3"; "wav", "x-wav", "wave" -> "wav"; "mp4", "x-m4a", "m4a" -> "m4a"; "aac" -> "aac"; "flac", "x-flac" -> "flac"; "ogg" -> "ogg"; "amr" -> "amr"; "3gpp" -> "3gp"
            else -> "mp3"
        }
        /** 单个导入文件上限（用户 12-20 定：50 MB） */
        const val MAX_IMPORT_BYTES = 50L * 1024 * 1024
        fun mb(bytes: Long) = String.format(java.util.Locale.US, "%.1f", bytes / 1024.0 / 1024.0)
        fun factory(ctx: Context) = viewModelFactory { initializer { MusicViewModel(AppGraph.db, ctx.applicationContext) } }
    }
}
