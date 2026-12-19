package com.yousheng.live.core.data

import android.content.Context
import android.os.Build
import com.yousheng.live.core.data.db.YouShengDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 数据管理（PRD 470/547）：备份 = 数据库快照（VACUUM INTO，Room 版本随文件走）+ 非敏感偏好；**不含 API Key 与遥控令牌**（都在 DataStore，不进备份，恢复后重新配置）。
 * 恢复后重建数据库单例，Room 自动按迁移升级旧备份。
 */
class BackupManager(private val context: Context, private val settings: SettingsRepository) {
    @Serializable
    data class Meta(val format: Int = FORMAT, val schemaVersion: Int, val appVersion: String, val exportedAt: Long, val counts: Map<String, Int>)

    @Serializable
    data class Prefs(val planId: String, val voiceId: String, val duoVoiceId: String, val voiceVolume: Float, val musicVolume: Float, val autogen: Boolean, val aiRatio: Float, val ttsThreads: Int, val ttsVariant: String)

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    suspend fun exportTo(out: OutputStream): Meta = withContext(Dispatchers.IO) {
        val db = AppGraph.db
        val tmp = File(context.cacheDir, "backup").apply { mkdirs() }
        val snapshot = File(tmp, "db.sqlite")
        if (snapshot.exists()) snapshot.delete()
        // VACUUM INTO 不能在事务里跑；Room 的 query 默认不开事务
        db.openHelper.writableDatabase.query("VACUUM INTO '" + snapshot.absolutePath + "'").use { it.moveToFirst() }
        val meta = Meta(
            schemaVersion = YouShengDatabase.VERSION,
            appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?" }.getOrDefault("?"),
            exportedAt = System.currentTimeMillis(),
            counts = mapOf(
                "materials" to db.materialDao().count(), "plans" to db.planDao().count(), "categories" to db.categoryDao().count(),
                "knowledge" to db.knowledgeDao().confirmed().size, "voices" to db.voiceProfileDao().count(),
            ),
        )
        val s = settings.settings.first()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("meta.json")); zip.write(json.encodeToString(meta).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("prefs.json")); zip.write(json.encodeToString(Prefs(s.lastPlanId, s.voiceId, s.duoVoiceId, s.voiceVolume, s.musicVolume, s.autogen, s.aiRatio, 0, "")).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("db.sqlite")); snapshot.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            zip.putNextEntry(ZipEntry("runlog.txt")); zip.write(RunLog.snapshot().joinToString("\n").toByteArray()); zip.closeEntry()
        }
        snapshot.delete()
        meta
    }

    /** 校验、替换数据库文件、恢复偏好；返回旧备份的元信息。 */
    suspend fun restoreFrom(input: InputStream): Result<Meta> = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(context.cacheDir, "backup").apply { mkdirs() }
            var meta: Meta? = null
            var prefs: Prefs? = null
            val dbFile = File(tmp, "restore.sqlite")
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    when (entry.name) {
                        "meta.json" -> meta = json.decodeFromString(zip.readBytes().decodeToString())
                        "prefs.json" -> prefs = json.decodeFromString(zip.readBytes().decodeToString())
                        "db.sqlite" -> dbFile.outputStream().use { zip.copyTo(it) }
                    }
                    zip.closeEntry(); entry = zip.nextEntry
                }
            }
            val m = meta ?: error("备份缺少 meta.json")
            require(m.schemaVersion <= YouShengDatabase.VERSION) { "备份来自更新的版本（schema " + m.schemaVersion + "），请先升级 App" }
            require(dbFile.length() > 0) { "备份缺少数据库" }
            // 校验是 SQLite 文件
            require(dbFile.inputStream().use { s -> val h = ByteArray(16); s.read(h); String(h, Charsets.US_ASCII).startsWith("SQLite format 3") }) { "数据库文件损坏" }
            val target = context.getDatabasePath(YouShengDatabase.NAME)
            AppGraph.rebuildDb { close ->
                close()
                File(target.absolutePath + "-wal").delete(); File(target.absolutePath + "-shm").delete()
                target.parentFile?.mkdirs()
                dbFile.copyTo(target, overwrite = true)
            }
            prefs?.let { p ->
                settings.setPlan(p.planId); settings.setVoice(p.voiceId); settings.setDuoVoiceId(p.duoVoiceId)
                settings.setVoiceVolume(p.voiceVolume); settings.setMusicVolume(p.musicVolume); settings.setAutogen(p.autogen)
                settings.setAiRatio(p.aiRatio)   // ttsThreads/ttsVariant 仅为兼容旧备份 JSON 形状，本地引擎已移除（ADR 0009）
            }
            dbFile.delete()
            m
        }
    }

    /** 缓存占用：已合成音频 + 临时目录（字节）。 */
    fun cacheBytes(): Long = listOf(File(context.filesDir, "audio"), context.cacheDir).sumOf { dir -> dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    /** 清理已合成音频与临时文件，保留模型；返回释放的字节数。 */
    fun clearCache(): Long {
        var freed = 0L
        for (dir in listOf(File(context.filesDir, "audio"), File(context.cacheDir, "tts"), File(context.cacheDir, "probe"), File(context.cacheDir, "backup"))) {
            dir.walkTopDown().filter { it.isFile }.forEach { f -> freed += f.length(); f.delete() }
        }
        return freed
    }

    companion object { const val FORMAT = 1 }
}
