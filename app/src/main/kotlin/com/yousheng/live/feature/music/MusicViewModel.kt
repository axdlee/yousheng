package com.yousheng.live.feature.music

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.MusicAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/** 音乐中心（PRD 467）：导入本地音频、分类、收藏（收藏的作为底乐优先）、删除。 */
class MusicViewModel(private val db: YouShengDatabase, private val ctx: Context) : ViewModel() {
    val items: StateFlow<List<MusicAsset>> = db.musicAssetDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    /** 一次性提示：必须用 SharedFlow + 页面 LaunchedEffect(Unit) collect；此前用 StateFlow<String?> + consume() 置空会让 LaunchedEffect(msg) 重启并取消 showSnackbar，音乐中心所有提示都看不到（v0.4.3 实测发现）。 */
    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val message: SharedFlow<String> = _message
    val importing = MutableStateFlow(false)
    /** 导入失败原因：在导入对话框与曲库顶部内联红卡展示，不自动关弹窗、不和 snackbar 重复弹 */
    val importError = MutableStateFlow<String?>(null)

    data class FileProbe(val displayName: String, val sizeBytes: Long, val ext: String, val error: String?)

    suspend fun byId(id: String): MusicAsset? = withContext(Dispatchers.IO) { db.musicAssetDao().byId(id) }

    /** 选完文件先做的只读预检（类型与 50 MB 上限）：超限或格式不对在点「导入」之前就告诉用户 */
    suspend fun probe(uri: Uri): FileProbe = withContext(Dispatchers.IO) {
        val resolver = ctx.contentResolver
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        var shown = ""
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    shown = runCatching { c.getString(0) }.getOrNull().orEmpty()
                    size = runCatching { if (!c.isNull(1)) c.getLong(1) else -1L }.getOrDefault(-1L)
                }
            }
        }
        val nameForExt = if (shown.isNotBlank()) shown else uri.lastPathSegment.orEmpty()
        val finalExt = extensionOf(mime, nameForExt).ifBlank { "mp3" }
        FileProbe(displayName = shown.ifBlank { suggestedTitle(uri) }, sizeBytes = size, ext = finalExt, error = checkImportRules(mime, nameForExt, size))
    }

    /** SAF 选中的音频复制进 files/music，先写临时文件再改名；时长读不出视为坏文件不入库。 */
    fun import(uri: Uri, category: String, title: String) = viewModelScope.launch {
        if (importing.value) { _message.tryEmit("正在导入上一首，请稍等"); return@launch }
        importError.value = null
        importing.value = true
        try {
            val (savedName, savedCat) = withContext(Dispatchers.IO) {
                val p = probe(uri)
                if (p.error != null) throw IllegalStateException(p.error)
                val finalTitle = title.trim().ifBlank { suggestedTitle(uri) }
                val ext = p.ext.takeIf { it in SUPPORTED_EXTS || it in AUDIO_EXTS } ?: "mp3"
                val dir = File(ctx.filesDir, "music").apply { mkdirs() }
                val safeBase = finalTitle.replace(Regex("[^\\p{L}\\p{N}_-]"), "_").trim('_').take(40).ifBlank { "music" }
                val token = UUID.randomUUID().toString().take(6)
                val tmp = File(dir, ".$safeBase$token.tmp")
                val file = File(dir, safeBase + "_" + token + "." + ext)
                try {
                    val ins = ctx.contentResolver.openInputStream(uri) ?: error("打不开所选文件，可能已被移动或删除，请重新选一次")
                    ins.use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                total += n
                                if (total > MAX_IMPORT_BYTES) throw IllegalStateException("文件超过 50 MB 上限：请换一个更小的文件或先压缩")
                                out.write(buf, 0, n)
                            }
                            if (total <= 0L) throw IllegalStateException("没有读到音频数据，文件可能是空的")
                        }
                    }
                    if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
                } catch (e: Exception) { tmp.delete(); file.delete(); throw e }

                val r = MediaMetadataRetriever()
                val dur = runCatching {
                    r.setDataSource(file.absolutePath)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                }.getOrDefault(0L).also { runCatching { r.release() } }
                if (dur <= 0L) {
                    file.delete()
                    throw IllegalStateException("读不出音频时长：文件可能已损坏或不是真正的音频，请换一首试试")
                }
                // 只存文件名：绝对路径含包名，备份恢复到另一个包（debug↔release）就是死路径
                db.musicAssetDao().upsert(MusicAsset(id = "music-" + UUID.randomUUID().toString().take(8), title = finalTitle, category = category, path = file.name, durationMs = dur, builtin = false))
                Pair(finalTitle, category)
            }
            _message.tryEmit("已导入「" + savedName + "」（" + savedCat + "）")
        } catch (e: Exception) {
            importError.value = (e.message ?: "读取文件出错").substringBefore("\n").take(160)
        } finally { importing.value = false }
    }

    fun clearImportError() { importError.value = null }

    fun setFavorite(m: MusicAsset, on: Boolean) = viewModelScope.launch {
        db.musicAssetDao().setFavorite(m.id, on)
        _message.tryEmit(if (on) "「" + m.title + "」已设为底乐优先（下一段起生效）" else "「" + m.title + "」已取消收藏")
    }
    fun setCategory(m: MusicAsset, category: String) = viewModelScope.launch {
        db.musicAssetDao().upsert(m.copy(category = category))
        // 分类弹窗点选即关、没有确认按钮，给一条提示确认已生效
        if (category != m.category) _message.tryEmit("「" + m.title + "」已改分类为「" + category + "」")
    }
    /** 用户导入的音乐都在 files/music/<文件名>（Migration 10→11 已把旧的绝对路径规整成文件名）。 */
    fun fileOf(m: MusicAsset): File = File(File(ctx.filesDir, "music"), m.path)
    fun delete(m: MusicAsset) = viewModelScope.launch(Dispatchers.IO) {
        if (!m.builtin) fileOf(m).delete()
        db.musicAssetDao().delete(m)
        _message.tryEmit("已删除「" + m.title + "」")
    }

    /** 导入对话框预填的名称：文档显示名 → 去掉扩展名；拿不到时用 URI 末段并去掉「audio:12345_」这类前缀。 */
    fun suggestedTitle(uri: Uri): String {
        val shown = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.trim().orEmpty()
        val raw = shown.ifEmpty { uri.lastPathSegment?.substringAfterLast('/') ?: "" }
        return raw.replace(Regex("^[a-z]+:\\d+_?"), "").substringBeforeLast('.', raw).ifBlank { "music" }
    }

    companion object {
        val CATEGORIES = listOf("轻音乐", "古风", "环境", "欢快", "钢琴", "其他")
        val AUDIO_EXTS = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "amr", "3gp")
        val SUPPORTED_EXTS = setOf("mp3", "wav", "flac", "m4a", "aac", "ogg")

        /** mime 子类型（优先）或文件名后缀 → 文件扩展名（wav/x-wav → wav，mpeg → mp3 …） */
        fun extensionOf(mime: String?, fileName: String = ""): String {
            val sub = mime?.substringAfterLast('/')?.lowercase()
            if (!sub.isNullOrBlank() && sub != "octet-stream") {
                return when (sub) {
                    "mpeg", "mp3", "mpg" -> "mp3"; "wav", "x-wav", "wave" -> "wav"; "mp4", "x-m4a", "m4a" -> "m4a"; "aac", "aacp" -> "aac"; "flac", "x-flac" -> "flac"; "ogg", "x-ogg" -> "ogg"; "amr" -> "amr"; "3gpp" -> "3gp"
                    else -> fileName.substringAfterLast('.', "").lowercase().takeIf { it in AUDIO_EXTS } ?: "mp3"
                }
            }
            return fileName.substringAfterLast('.', "").lowercase().takeIf { it in AUDIO_EXTS } ?: "mp3"
        }

        /** 单个导入文件上限（用户 12-20 定：50 MB） */
        const val MAX_IMPORT_BYTES = 50L * 1024 * 1024
        fun mb(bytes: Long) = String.format(Locale.US, "%.1f", bytes / 1024.0 / 1024.0)
        /** 纯函数导入规则校验（JVM 可单测）：类型、50 MB 上限、空文件；sizeBytes < 0 表示未知大小，留到拷贝时硬截断 */
        fun checkImportRules(mime: String?, fileName: String, sizeBytes: Long): String? {
            val audioMime = mime?.takeIf { it.startsWith("audio/") }
            val unknownMime = mime.isNullOrBlank() || mime == "application/octet-stream"
            val extFromName = fileName.substringAfterLast('.', "").lowercase()
            val looksAudio = audioMime != null || (unknownMime && extFromName in AUDIO_EXTS)
            return when {
                !looksAudio -> "不支持这个格式（" + (if (extFromName.isBlank()) (mime ?: "未知类型") else ".$extFromName") + "）：请选择 MP3 / WAV / FLAC / AAC / OGG / M4A 音频文件"
                sizeBytes > MAX_IMPORT_BYTES -> "文件有 " + sizeText(sizeBytes) + "，超过 50 MB 上限：请先剪短或压缩，或换一首小一点的"
                sizeBytes == 0L -> "文件大小为 0，像是空文件：请换一首"
                else -> null
            }
        }
        fun sizeText(bytes: Long): String = when {
            bytes < 0 -> "大小未知"
            bytes >= 1024L * 1024 -> String.format(Locale.CHINA, "%.1f MB", bytes / 1024.0 / 1024.0)
            bytes >= 1024 -> String.format(Locale.CHINA, "%.0f KB", bytes / 1024.0)
            else -> bytes.toString() + " B"
        }
        fun factory(ctx: Context) = viewModelFactory { initializer { MusicViewModel(AppGraph.db, ctx.applicationContext) } }
    }
}