package com.yousheng.live.engine.model

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/**
 * 随 APK 打包的内置模型（ADR 0016，用户 12-20：装上就能用，不再单独导入）。
 * release 构建把 app/bundled-models/ 当 assets 根（scripts/bundle-models.sh 从 models/ 克隆），
 * 首次启动在后台把 assets/models/<目录>/… 释放到 filesDir/models/（各引擎只认这个位置）。
 * 只按「文件存在且大小一致」判断：覆盖升级不动已释放的文件；清理缓存 / 重装后自动重做。
 */
object BundledModels {
    private const val TAG = "YS/Model"
    /** assets 内的根目录名：filesDir 下同名，ModelStore / ZipVoiceTtsEngine 直接按原路径识别 */
    const val ASSET_ROOT = "models"

    data class Entry(val path: String, val size: Long)

    data class Progress(
        val running: Boolean = false,
        val filesDone: Int = 0,
        val filesTotal: Int = 0,
        val bytesDone: Long = 0,
        val bytesTotal: Long = 0,
        val current: String = "",
    ) {
        val percent: Int get() = if (bytesTotal <= 0) 100 else (bytesDone * 100 / bytesTotal).toInt().coerceIn(0, 100)
        /** 已释放过的文件总数（完成态仍保留，供页面判断「刚释放完」） */
        val finished: Boolean get() = !running && filesTotal > 0 && filesDone == filesTotal
    }

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress
    private val mutex = Mutex()

    /** APK 里打包的全部模型文件（uncompressed size）；没打包的构建返回空列表 */
    fun list(context: Context): List<Entry> {
        val apk = context.applicationInfo.sourceDir ?: return emptyList()
        return runCatching {
            ZipFile(apk).use { z ->
                z.entries().asSequence()
                    .filter { !it.isDirectory && it.name.startsWith("assets/$ASSET_ROOT/") }
                    .map { Entry(it.name.removePrefix("assets/"), it.size) }
                    .sortedBy { it.path }
                    .toList()
            }
        }.onFailure { Log.w(TAG, "读不到 APK 内置模型清单", it) }.getOrNull().orEmpty()
    }

    /** 需要释放的文件 = 目标不存在或大小不一致（纯函数，便于单测） */
    fun plan(entries: List<Entry>, filesRoot: File): List<Entry> = entries.filter { e ->
        val f = File(filesRoot, e.path)
        !f.isFile || f.length() != e.size
    }

    /** 幂等：没打包 / 已全部就位时直接返回；并发调用串行执行 */
    suspend fun ensure(context: Context) = mutex.withLock {
        val entries = withContext(Dispatchers.IO) { list(context) }
        if (entries.isEmpty()) return@withLock
        val filesRoot = context.filesDir
        val todo = plan(entries, filesRoot)
        if (todo.isEmpty()) {
            Log.i(TAG, "内置模型已就位：${entries.size} 个文件")
            _progress.value = Progress(filesDone = entries.size, filesTotal = entries.size, bytesDone = entries.sumOf { it.size }, bytesTotal = entries.sumOf { it.size })
            return@withLock
        }
        val total = todo.sumOf { it.size }
        var done = 0L
        Log.i(TAG, "开始释放内置模型：${todo.size}/${entries.size} 个文件，${total / 1_000_000} MB")
        _progress.value = Progress(running = true, filesTotal = todo.size, bytesTotal = total, current = todo.first().path)
        try {
            withContext(Dispatchers.IO) {
                // 按路径排序释放：必需文件（decoder/encoder/lexicon/tokens/vocos）里 vocos_24khz.onnx 排最后，
                // 引擎的 REQUIRED 判定只在整包写完后才成立，不会读到半截模型
                todo.forEachIndexed { i, e ->
                    val dst = File(filesRoot, e.path)
                    dst.parentFile?.mkdirs()
                    val part = File(dst.parentFile, dst.name + ".part")
                    context.assets.open(e.path).use { ins -> part.outputStream().use { out -> ins.copyTo(out, 1 shl 20) } }
                    if (dst.exists()) dst.delete()
                    if (!part.renameTo(dst)) { part.copyTo(dst, overwrite = true); part.delete() }
                    done += e.size
                    _progress.value = Progress(running = true, filesDone = i + 1, filesTotal = todo.size, bytesDone = done, bytesTotal = total, current = e.path)
                }
            }
            Log.i(TAG, "内置模型释放完成：${todo.size} 个文件，${total / 1_000_000} MB")
            _progress.value = Progress(filesDone = todo.size, filesTotal = todo.size, bytesDone = total, bytesTotal = total)
        } catch (t: Throwable) {
            Log.e(TAG, "内置模型释放失败（下次启动重试）：${t.message}", t)
            _progress.value = Progress()
        }
    }
}
