package com.yousheng.live.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.migration.Migration
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.TypeConverters
import com.yousheng.live.core.model.AudioCache
import com.yousheng.live.core.model.BlockedMaterial
import com.yousheng.live.core.model.CommandLog
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.GenerationJob
import com.yousheng.live.core.model.KnowledgeItem
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialFts
import com.yousheng.live.core.model.MusicAsset
import com.yousheng.live.core.model.PlayEvent
import com.yousheng.live.core.model.PlanRevision
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.QueueItem
import com.yousheng.live.core.model.Session
import com.yousheng.live.core.model.VoiceProfile

/**
 * 本地库存数据库（Local-first，无云账号）。schema 导出到 app/schemas，作为迁移与备份版本化依据（ADR 0003）。
 * 实体即领域模型；若某实体的存储形态与领域形态分歧，再为该对象引入 mapper。
 */
@Database(
    entities = [
        Category::class, Material::class, ProgramPlan::class, Session::class, QueueItem::class,
        PlayEvent::class, AudioCache::class, VoiceProfile::class, MusicAsset::class,
        BlockedMaterial::class, CommandLog::class, PlanRevision::class, MaterialFts::class,
        AiCallLog::class, GenerationJob::class, KnowledgeItem::class, com.yousheng.live.core.model.PlatformMetric::class,
    ],
    version = 12, // 与 companion VERSION 同步（注解参数不能用伴生常量）
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class YouShengDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun materialDao(): MaterialDao
    abstract fun planDao(): PlanDao
    abstract fun sessionDao(): SessionDao
    abstract fun queueDao(): QueueDao
    abstract fun playEventDao(): PlayEventDao
    abstract fun audioCacheDao(): AudioCacheDao
    abstract fun voiceProfileDao(): VoiceProfileDao
    abstract fun musicAssetDao(): MusicAssetDao
    abstract fun seedDao(): SeedDao
    abstract fun materialFtsDao(): MaterialFtsDao
    abstract fun blockedMaterialDao(): BlockedMaterialDao
    abstract fun commandLogDao(): CommandLogDao
    abstract fun planRevisionDao(): PlanRevisionDao
    abstract fun aiCallLogDao(): AiCallLogDao
    abstract fun generationJobDao(): GenerationJobDao
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun platformMetricDao(): com.yousheng.live.core.data.db.PlatformMetricDao

    companion object {
        /** v5：平台数据表（复盘用，手工录入）。 */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS platform_metrics (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId TEXT NOT NULL, at INTEGER NOT NULL, viewers INTEGER NOT NULL, likes INTEGER NOT NULL, comments INTEGER NOT NULL, note TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_platform_metrics_sessionId ON platform_metrics (sessionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_platform_metrics_at ON platform_metrics (at)")
            }
        }
        /** v6：F-16 音色管理——表演参数预设、能力标注、收藏（随机池）。 */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE voice_profiles ADD COLUMN params TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE voice_profiles ADD COLUMN capabilities TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE voice_profiles ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0")
            }
        }
        /** v6→v7：栏目规则字段（PRD「每个分类可定义」），全部带默认空串，旧行沿用引擎默认值。 */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (col in listOf("purpose", "defaultLength", "tone", "pace", "voiceHint", "musicHint", "originalRatio", "factRule", "forbidden", "example")) {
                    db.execSQL("ALTER TABLE categories ADD COLUMN `" + col + "` TEXT NOT NULL DEFAULT ''")
                }
            }
        }
        const val NAME = "yousheng.db"
        const val VERSION = 12

        /** v7→v8：音色禁用态（用户要求「不想用但不想删」），旧行默认启用。 */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE voice_profiles ADD COLUMN `disabled` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v8→v9（第八轮审计）：只补索引不改表——play_events 按类型算跳过率、materials 按 审核状态+未删 取可播池、sessions 按开始时间清理。备份恢复进来的旧库会走这条迁移。 */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_events_type` ON `play_events` (`type`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_materials_reviewStatus_deletedAt` ON `materials` (`reviewStatus`, `deletedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sessions_startedAt` ON `sessions` (`startedAt`)")
            }
        }

        /** v9→v10：audio_cache 加 sig 列（缓存签名：语速/表演参数/第二音色/停顿倍率/读法规则/引擎版本），旧行签名为空 = 首次命中即作废重合成。 */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `audio_cache` ADD COLUMN `sig` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v10→v11：play_events 加 reason 列 = 结构化跳过原因（SkipReason.name），偏好统计不再靠 note 文案猜（第十轮）。 */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE play_events ADD COLUMN reason TEXT")
                // 用户导入的音乐只存文件名：去掉目录前缀（rtrim 掉所有非 / 字符得到目录前缀，再整段替换掉），内置底乐的 asset:/// 路径不动
                db.execSQL("UPDATE music_assets SET path = replace(path, rtrim(path, replace(path, '/', '')), '') WHERE builtin = 0 AND path LIKE '/%'")
            }
        }

        /** v11→v12（2026-12-23 复审 H3）：voice_profiles 加 userDisabled = 用户手动禁用，与同步写的系统停用分开。旧行按现状继承（禁用的一律先当用户禁用：宁可修好参考文本后要手点一次「启用」，也不能让用户禁用的音色悄悄回到随机池） */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE voice_profiles ADD COLUMN `userDisabled` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE voice_profiles SET userDisabled = disabled")
            }
        }

        /** v1→v2：方案级 AI 比例/新鲜度默认值；新增屏蔽表、命令日志、方案修订历史、trigram 全文索引。段级新字段存于 segmentsJson，无需改表。 */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE program_plans ADD COLUMN defaultAiRatio INTEGER")
                db.execSQL("ALTER TABLE program_plans ADD COLUMN defaultFreshness INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS blocked_materials (materialId TEXT NOT NULL, at INTEGER NOT NULL, reason TEXT, PRIMARY KEY(materialId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS command_log (id TEXT NOT NULL, action TEXT NOT NULL, source TEXT NOT NULL, status TEXT NOT NULL, message TEXT NOT NULL, at INTEGER NOT NULL, sessionId TEXT, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_command_log_at ON command_log (at)")
                db.execSQL("CREATE TABLE IF NOT EXISTS plan_revisions (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, planId TEXT NOT NULL, revision INTEGER NOT NULL, name TEXT NOT NULL, segmentsJson TEXT NOT NULL, savedAt INTEGER NOT NULL, reason TEXT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_plan_revisions_planId ON plan_revisions (planId)")
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS material_fts USING FTS4(materialId TEXT NOT NULL, title TEXT NOT NULL, tokens TEXT NOT NULL)")
            }
        }

        /** v2→v3：AI 编导——素材加声音剧本列，新增调用记录与生成任务表。 */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE materials ADD COLUMN soundScriptJson TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS ai_call_log (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, at INTEGER NOT NULL, model TEXT NOT NULL, purpose TEXT NOT NULL, promptTokens INTEGER NOT NULL, completionTokens INTEGER NOT NULL, latencyMs INTEGER NOT NULL, ok INTEGER NOT NULL, error TEXT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ai_call_log_at ON ai_call_log (at)")
                db.execSQL("CREATE TABLE IF NOT EXISTS generation_jobs (id TEXT NOT NULL PRIMARY KEY, at INTEGER NOT NULL, updatedAt INTEGER NOT NULL, mode TEXT NOT NULL, categoryId TEXT NOT NULL, theme TEXT NOT NULL, goal TEXT NOT NULL, requestedCount INTEGER NOT NULL, gotCount INTEGER NOT NULL, status TEXT NOT NULL, message TEXT, materialIds TEXT NOT NULL, sessionId TEXT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_generation_jobs_at ON generation_jobs (at)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_generation_jobs_status ON generation_jobs (status)")
            }
        }

        /** v3→v4：主播专属知识库（人工确认事实）。 */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS knowledge_items (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, content TEXT NOT NULL, category TEXT NOT NULL, confirmed INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_knowledge_items_category ON knowledge_items (category)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_knowledge_items_updatedAt ON knowledge_items (updatedAt)")
            }
        }

        fun build(context: Context): YouShengDatabase =
            Room.databaseBuilder(context.applicationContext, YouShengDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12).build()
    }
}