package com.yousheng.live.core.data

import android.content.Context
import android.os.Build
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.BroadcasterProfile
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
 * 数据管理（PRD 470/547）：备份 = 数据库快照（VACUUM INTO，Room 版本随文件走）+ 非敏感偏好 + 本地克隆音色参考音频（files/voices）+ 导入的底乐（files/music）；
 * **不含 API Key 与遥控令牌**（都在 DataStore，不进备份，恢复后重新配置）。
 * 恢复后重建数据库单例（含内容导演），Room 自动按迁移升级旧备份；旧备份没有 voices/music 条目时保留本机现有文件。
 */
class BackupManager(private val context: Context, private val settings: SettingsRepository) {
    @Serializable
    data class Meta(val format: Int = FORMAT, val schemaVersion: Int, val appVersion: String, val exportedAt: Long, val counts: Map<String, Int>)

    /**
     * 备份里的非敏感偏好。2026-12-21（闭环审计 B1）补齐：主播档案、自定义多音字规则、本地引擎参数、停顿倍率、引擎/音色模式、
     * 温控档位、阶段、AI 自动入库、PTT 开关。新字段全部可空：旧备份里没有的字段保持本机现值，不用默认值覆盖用户当前设置。
     * 不备份：API Key、AI 服务商与云端 TTS 配置、遥控开关与配对令牌（安全）。
     */
    @Serializable
    data class Prefs(
        val planId: String, val voiceId: String, val duoVoiceId: String,
        val voiceVolume: Float, val musicVolume: Float, val autogen: Boolean, val aiRatio: Float,
        // 旧版导出留下的两个本地引擎字段（引擎已移除，只为读旧备份形状保留，恢复时忽略）
        val ttsThreads: Int = 0, val ttsVariant: String = "",
        val profile: String? = null,
        val voiceMode: String? = null,
        val ttsEngine: String? = null,
        val thermalGuard: String? = null,
        val zipThreads: Int? = null,
        val zipSteps: Int? = null,
        val voiceStrict: Boolean? = null,
        val pauseScale: Int? = null,
        val craftStage: String? = null,
        val aiAutoReview: Boolean? = null,
        val polyphoneFix: Boolean? = null,
        val polyphoneRules: String? = null,
        val pttEnabled: Boolean? = null,
        val pttMaxSeconds: Int? = null,
        val pttKeepAsr: Boolean? = null,
        // 2026-12-25 补齐：离线 ASR 选择、底乐闪避渐变、接管提醒、音频缓存上限、模型下载源（同样可空，旧备份缺省保持本机值）
        val asrModel: String? = null,
        val duckAttackMs: Int? = null,
        val duckReleaseMs: Int? = null,
        val takeoverRemindSec: Int? = null,
        val audioCacheMaxMb: Int? = null,
        val mirrorId: String? = null,
        val mirrorCustom: String? = null,
    )

    companion object {
        private const val MAX_BACKUP_FILE_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_EXTRACT_BYTES = 4L * 1024 * 1024 * 1024
        const val FORMAT = 1
        /** 把当前偏好整理成备份形状（纯函数，单测直接比对字段是否漏带）。 */
        fun prefsOf(s: Settings, ptt: PttSettings): Prefs = Prefs(
            planId = s.lastPlanId, voiceId = s.voiceId, duoVoiceId = s.duoVoiceId,
            voiceVolume = s.voiceVolume, musicVolume = s.musicVolume, autogen = s.autogen, aiRatio = s.aiRatio,
            profile = BroadcasterProfile.encode(s.profile), voiceMode = s.voiceMode, ttsEngine = s.ttsEngine,
            thermalGuard = s.thermalGuard, zipThreads = s.zipThreads, zipSteps = s.zipSteps, voiceStrict = s.voiceStrict, pauseScale = s.pauseScale,
            craftStage = s.craftStage, aiAutoReview = s.aiAutoReview, polyphoneFix = s.polyphoneFix, polyphoneRules = s.polyphoneRules,
            pttEnabled = ptt.enabled, pttMaxSeconds = ptt.maxSeconds, pttKeepAsr = ptt.keepAsrLoaded,
            asrModel = s.asrModel, duckAttackMs = s.duckAttackMs, duckReleaseMs = s.duckReleaseMs, takeoverRemindSec = s.takeoverRemindSec,
            audioCacheMaxMb = s.audioCacheMaxMb, mirrorId = s.mirrorId, mirrorCustom = s.mirrorCustom,
        )
    }

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    suspend fun exportTo(out: OutputStream): Meta = withContext(Dispatchers.IO) {
        val db = AppGraph.db
        val tmp = File(context.cacheDir, "backup").apply { mkdirs() }
        val snapshot = File(tmp, "db.sqlite")
        if (snapshot.exists()) snapshot.delete()
        // 快照只是导出用的临时副本：中途失败（SAF 拒绝、空间不足）也不能留在 cache 里占几百 MB
        try {
        // VACUUM INTO 不能在事务里跑；Room 的 query 默认不开事务
        db.openHelper.writableDatabase.query("VACUUM INTO '" + snapshot.absolutePath + "'").use { it.moveToFirst() }
        val meta = Meta(
            schemaVersion = YouShengDatabase.VERSION,
            appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?" }.getOrDefault("?"),
            exportedAt = System.currentTimeMillis(),
            counts = mapOf(
                "materials" to db.materialDao().count(), "plans" to db.planDao().count(), "categories" to db.categoryDao().count(),
                "knowledge" to db.knowledgeDao().confirmed().size, "voices" to db.voiceProfileDao().count(),
                "voiceFiles" to (File(context.filesDir, "voices").listFiles()?.count { it.isFile } ?: 0),
                "musicFiles" to (File(context.filesDir, "music").listFiles()?.count { it.isFile } ?: 0),
            ),
        )
        val s = settings.settings.first()
        val ptt = settings.pttSettings.first()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("meta.json")); zip.write(json.encodeToString(meta).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("prefs.json")); zip.write(json.encodeToString(prefsOf(s, ptt)).toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("db.sqlite")); snapshot.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            zip.putNextEntry(ZipEntry("runlog.txt")); zip.write(RunLog.snapshot().joinToString("\n").toByteArray()); zip.closeEntry()
            // 用户数据文件：本地克隆音色的参考音频（wav/txt/name）与导入的底乐；缺了它们恢复后音色会被判不可用、导入的底乐变成死条目
            for ((dirName, prefix) in listOf("voices" to "voices/", "music" to "music/")) {
                File(context.filesDir, dirName).listFiles()?.filter { it.isFile }?.forEach { f ->
                    zip.putNextEntry(ZipEntry(prefix + f.name))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        snapshot.delete()
        meta
        } finally { snapshot.delete() }
    }

    private data class Extracted(
        val meta: Meta, val prefs: Prefs?, val dbFile: File,
        val voicesTmp: File, val musicTmp: File,
        val voiceFiles: Int, val musicFiles: Int,
        val planOk: Boolean, val voiceOk: Boolean, val duoOk: Boolean,
    )

    /** 只读预检：解压到独立临时目录并做与正式恢复完全相同的完整性校验，绝不触碰用户当前数据库；调用方负责清理返回临时目录 */
    suspend fun inspect(file: File): Result<Meta> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.isFile && file.length() > 0) { "文件不存在或是空的" }
            require(file.length() <= MAX_BACKUP_FILE_BYTES) { "文件超过 2 GB，不像是有声小筑的备份包" }
            val ex = extractAndVerify(file.inputStream(), "backup-inspect")
            ex.meta
        }.also { File(context.cacheDir, "backup-inspect").deleteRecursively() }
    }

    /** 解压备份到 cacheDir/<dirName> 并做全部安全与完整性校验（不碰正式库） */
    private fun extractAndVerify(input: InputStream, dirName: String): Extracted {
        val tmp = File(context.cacheDir, dirName).apply { deleteRecursively(); mkdirs() }
        var meta: Meta? = null
        var prefs: Prefs? = null
        val dbFile = File(tmp, "restore.sqlite")
        val voicesTmp = File(tmp, "voices").apply { mkdirs() }
        val musicTmp = File(tmp, "music").apply { mkdirs() }
        var voiceFiles = 0
        var musicFiles = 0
        var totalBytes = 0L
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    when (entry.name) {
                        "meta.json" -> meta = json.decodeFromString(zip.readBytes().decodeToString())
                        "prefs.json" -> prefs = json.decodeFromString(zip.readBytes().decodeToString())
                        "db.sqlite" -> {
                            val before = dbFile.length()
                            dbFile.outputStream().use { out -> zip.copyTo(out) }
                            totalBytes += (dbFile.length() - before).coerceAtLeast(0L)
                        }
                        else -> {
                            val name = entry.name
                            val dir = when { name.startsWith("voices/") -> voicesTmp; name.startsWith("music/") -> musicTmp; else -> null }
                            val leaf = name.substringAfter('/', "")
                            if (dir != null && leaf.isNotEmpty() && leaf == File(leaf).name && leaf != "." && leaf != "..") {
                                val f = File(dir, leaf)
                                f.outputStream().use { out -> zip.copyTo(out) }
                                totalBytes += f.length()
                                if (dir === voicesTmp) voiceFiles++ else musicFiles++
                            }
                        }
                    }
                    require(totalBytes <= MAX_EXTRACT_BYTES) { "备份解压后体积异常（超过 4 GB），文件已损坏或被篡改" }
                }
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
        val m = meta ?: error("这不是有声小筑的备份文件（缺少 meta.json）")
        require(m.schemaVersion <= YouShengDatabase.VERSION) { "备份来自更新的 App 版本（schema " + m.schemaVersion + "，本机支持到 " + YouShengDatabase.VERSION + "），请先升级 App" }
        require(dbFile.length() > 0) { "备份缺少数据库文件" }
        require(dbFile.inputStream().use { s -> val h = ByteArray(16); s.read(h); String(h, Charsets.US_ASCII).startsWith("SQLite format 3") }) { "数据库文件损坏（不是有效的 SQLite 库）" }
        var planOk = true; var voiceOk = true; var duoOk = true
        runCatching {
            android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { d ->
                d.rawQuery("PRAGMA integrity_check", null).use { c ->
                    val rows = ArrayList<String>()
                    while (c.moveToNext() && rows.size < 5) rows += c.getString(0)
                    require(rows.size == 1 && rows[0] == "ok") { "数据库完整性检查未通过：" + (if (rows.isEmpty()) "没有返回结果" else rows.joinToString(" | ")) }
                }
                d.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='materials'", null).use { require(it.moveToFirst()) { "备份里没有素材表" } }
                prefs?.let { p ->
                    fun has(table: String, id: String?): Boolean = !id.isNullOrBlank() && runCatching { d.rawQuery("SELECT 1 FROM " + table + " WHERE id = ? LIMIT 1", arrayOf(id)).use { it.moveToFirst() } }.getOrDefault(false)
                    planOk = has("program_plans", p.planId); voiceOk = has("voice_profiles", p.voiceId); duoOk = has("voice_profiles", p.duoVoiceId)
                }
            }
        }.onFailure { e -> if (e is IllegalArgumentException) throw e else throw IllegalStateException("备份数据库打不开：" + (e.message ?: "文件不完整"), e) }
        // 关闭临时库后清掉可能生成的 wal/shm，避免占着临时目录
        File(dbFile.absolutePath + "-wal").delete(); File(dbFile.absolutePath + "-shm").delete()
        return Extracted(m, prefs, dbFile, voicesTmp, musicTmp, voiceFiles, musicFiles, planOk, voiceOk, duoOk)
    }

    /** 校验、替换数据库文件、恢复偏好；返回旧备份的元信息。 */
    suspend fun restoreFrom(input: InputStream): Result<Meta> = withContext(Dispatchers.IO) {
        runCatching {
            val ex = extractAndVerify(input, "backup")
            val m = ex.meta; val prefs = ex.prefs; val dbFile = ex.dbFile
            val voicesTmp = ex.voicesTmp; val musicTmp = ex.musicTmp
            val voiceFiles = ex.voiceFiles; val musicFiles = ex.musicFiles
            val planOk = ex.planOk; val voiceOk = ex.voiceOk; val duoOk = ex.duoOk
            val target = context.getDatabasePath(YouShengDatabase.NAME)
            val bak = File(target.absolutePath + ".bak")
            AppGraph.rebuildDb { close ->
                close()
                File(target.absolutePath + "-wal").delete(); File(target.absolutePath + "-shm").delete()
                target.parentFile?.mkdirs()
                // 旧库先挪到 .bak：复制失败就原样挪回去，不能把用户留在「新库没进来、旧库也没了」的状态
                bak.delete()
                if (target.exists()) target.renameTo(bak)
                // 先拷到 .tmp 再改名：复制中途进程被杀时主库最多缺一个 .tmp，旧库还完整躺在 .bak（YouShengApp 启动时检测还原）
                val tmp = File(target.absolutePath + ".tmp")
                try { dbFile.copyTo(tmp, overwrite = true); tmp.renameTo(target) } catch (e: Exception) { tmp.delete(); bak.renameTo(target); throw e }
            }
            bak.delete()
            prefs?.let { p ->
                settings.setPlan(if (planOk) p.planId else ""); settings.setVoice(if (voiceOk) p.voiceId else ""); settings.setDuoVoiceId(if (duoOk) p.duoVoiceId else "")
                settings.setVoiceVolume(p.voiceVolume); settings.setMusicVolume(p.musicVolume); settings.setAutogen(p.autogen)
                settings.setAiRatio(p.aiRatio)   // ttsThreads/ttsVariant 仅为兼容旧备份 JSON 形状，本地引擎已移除（ADR 0009）
                // 2026-12-21（闭环审计 B1）：补齐的非敏感偏好；旧备份里没有的字段是 null，保持本机现值
                p.profile?.let { settings.setProfile(BroadcasterProfile.decode(it)) }
                p.voiceMode?.let { settings.setVoiceMode(it) }
                p.ttsEngine?.let { settings.setTtsEngine(it) }
                p.thermalGuard?.let { settings.setThermalGuard(it) }
                p.zipThreads?.let { settings.setZipThreads(it) }
                p.zipSteps?.let { settings.setZipSteps(it) }
                p.voiceStrict?.let { settings.setVoiceStrict(it) }
                p.pauseScale?.let { settings.setPauseScale(it) }
                p.craftStage?.let { settings.setCraftStage(it) }
                p.aiAutoReview?.let { settings.setAutoReview(it) }
                p.polyphoneFix?.let { settings.setPolyphoneFix(it) }
                p.polyphoneRules?.let { settings.setPolyphoneRules(it) }
                p.pttEnabled?.let { settings.setPttEnabled(it) }
                p.pttMaxSeconds?.let { settings.setPttMaxSeconds(it) }
                p.pttKeepAsr?.let { settings.setPttKeepAsr(it) }
                p.asrModel?.let { settings.setAsrModel(it) }
                p.duckAttackMs?.let { settings.setDuckAttackMs(it) }
                p.duckReleaseMs?.let { settings.setDuckReleaseMs(it) }
                p.takeoverRemindSec?.let { settings.setTakeoverRemindSec(it) }
                p.audioCacheMaxMb?.let { settings.setAudioCacheMaxMb(it) }
                p.mirrorId?.let { settings.setMirror(it) }
                p.mirrorCustom?.let { settings.setMirrorCustom(it) }
                // 备份里已有内容，恢复后不应再回到首次引导
                settings.setOnboarded(true)
            }
            dbFile.delete()
            // 用备份里的本地文件覆盖：备份带了这类文件才替换（旧备份没有 voices/music 条目时保留本机现有文件）
            if (voiceFiles > 0) replaceDir(voicesTmp, File(context.filesDir, "voices"))
            if (musicFiles > 0) replaceDir(musicTmp, File(context.filesDir, "music"))
            // 库换了，旧音色/旧素材合成的音频不再对应：缓存与记录一并清掉，下次播放重新合成
            File(context.filesDir, "audio").deleteRecursively()
            AppGraph.db.audioCacheDao().clear()
            m
        }.also { File(context.cacheDir, "backup").deleteRecursively() }
    }

    /** 用备份解出的目录内容整体替换目标目录（先删旧内容，避免恢复后残留旧参考音频）。 */
    private fun replaceDir(from: File, to: File) {
        // 先拷到同级 .tmp 再整目录交换：拷贝中途失败/被杀时旧参考音频、旧音乐还在，不会留下半个空目录
        val tmp = File(to.parentFile, to.name + ".tmp")
        tmp.deleteRecursively()
        to.parentFile?.mkdirs()
        from.copyRecursively(tmp, overwrite = true)
        to.deleteRecursively()
        if (!tmp.renameTo(to)) { tmp.copyRecursively(to, overwrite = true); tmp.deleteRecursively() }
        from.deleteRecursively()
    }

    /** 缓存占用：已合成音频 + 临时目录（字节）。 */
    fun cacheBytes(): Long = listOf(File(context.filesDir, "audio"), context.cacheDir).sumOf { dir -> dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    /** 清理已合成音频与临时文件，保留模型；返回释放的字节数。audio_cache 表里指向已删文件的记录一并清掉。 */
    suspend fun clearCache(): Long {
        var freed = 0L
        // cacheDir 整个清（试听 voice_*.wav / preview_*.mp3 / cloud-preview.wav / 模型导入临时目录都在里面，cacheBytes 本来就统计整个 cacheDir）；ai-failures 只在排查模型问题时有用，也一并清
        for (dir in listOf(File(context.filesDir, "audio"), File(context.filesDir, "ai-failures"), context.cacheDir)) {
            dir.walkTopDown().filter { it.isFile }.forEach { f -> freed += f.length(); f.delete() }
        }
        AppGraph.db.audioCacheDao().clear()
        return freed
    }

}
