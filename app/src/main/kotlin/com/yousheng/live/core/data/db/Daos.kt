package com.yousheng.live.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import com.yousheng.live.core.model.AiCallLog
import com.yousheng.live.core.model.AudioCache
import com.yousheng.live.core.model.AudioState
import com.yousheng.live.core.model.BlockedMaterial
import com.yousheng.live.core.model.CommandLog
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.GenerationJob
import com.yousheng.live.core.model.KnowledgeItem
import com.yousheng.live.core.model.PlatformMetric
import com.yousheng.live.core.model.ProductionStatus
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialFts
import com.yousheng.live.core.model.MusicAsset
import com.yousheng.live.core.model.PlayEvent
import com.yousheng.live.core.model.PlanRevision
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.core.model.QueueItem
import com.yousheng.live.core.model.QueueItemStatus
import com.yousheng.live.core.model.Session
import com.yousheng.live.core.model.VoiceProfile
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(items: List<Category>)
    @Query("SELECT * FROM categories ORDER BY sortOrder, id") fun observeAll(): Flow<List<Category>>
    @Query("SELECT * FROM categories ORDER BY sortOrder, id") suspend fun all(): List<Category>
    @Query("SELECT COUNT(*) FROM categories") suspend fun count(): Int
    @Query("SELECT * FROM categories WHERE id = :id") suspend fun byId(id: String): Category?
    @Update suspend fun update(item: Category)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(item: Category)
    /** 只允许删除自定义栏目；内置栏目保留 */
    @Query("DELETE FROM categories WHERE id = :id AND builtin = 0") suspend fun deleteCustom(id: String)
    @Query("DELETE FROM categories WHERE id = :id") suspend fun deleteAny(id: String)
}


@Dao
interface MaterialDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(items: List<Material>): List<Long>
    @Update suspend fun update(item: Material)
    @Query("UPDATE materials SET categoryId = :categoryId WHERE id = :id") suspend fun setCategory(id: String, categoryId: String)

    @Query("SELECT * FROM materials WHERE categoryId = :categoryId AND deletedAt IS NULL AND reviewStatus = 'APPROVED' ORDER BY createdAt, id")
    suspend fun byCategory(categoryId: String): List<Material>

    @Query("SELECT * FROM materials WHERE id = :id")
    suspend fun byId(id: String): Material?

    @Query("SELECT * FROM materials WHERE deletedAt IS NULL AND reviewStatus = 'APPROVED' ORDER BY createdAt, id")
    suspend fun allPlayable(): List<Material>

    @Query("SELECT COUNT(*) FROM materials WHERE deletedAt IS NULL")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM materials WHERE deletedAt IS NULL")
    fun observeLiveCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM materials WHERE deletedAt IS NULL AND categoryId = :categoryId")
    suspend fun countByCategory(categoryId: String): Int

    @Query("UPDATE materials SET playCount = playCount + 1, lastPlayedAt = :at WHERE id = :id")
    suspend fun markPlayed(id: String, at: Long)

    @Query("UPDATE materials SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query("SELECT id FROM materials WHERE favorite = 1 AND deletedAt IS NULL")
    suspend fun favoriteIds(): List<String>

    @Query("UPDATE materials SET deletedAt = :at WHERE id = :id")
    suspend fun softDelete(id: String, at: Long)

    @Query("SELECT * FROM materials WHERE deletedAt IS NULL AND reviewStatus = 'APPROVED' ORDER BY createdAt, id")
    fun observeAll(): Flow<List<Material>>

    // ---- 阶段 02 素材库（F-10）：组合筛选在内存里做，这里只提供全量读写与精确去重 ----
    @Query("SELECT * FROM materials WHERE deletedAt IS NULL ORDER BY createdAt DESC, id")
    fun observeAllLive(): Flow<List<Material>>

    /** 含回收站（deletedAt != null）：素材页「回收站」视图与计数用（observeAllLive 会把回收站过滤成空） */
    @Query("SELECT * FROM materials ORDER BY createdAt DESC, id")
    fun observeAllWithTrash(): Flow<List<Material>>

    @Query("SELECT * FROM materials WHERE deletedAt IS NULL ORDER BY createdAt DESC, id")
    suspend fun allLive(): List<Material>

    @Query("SELECT * FROM materials WHERE id IN (:ids)")
    suspend fun byIds(ids: List<String>): List<Material>

    // ---- 阶段 03 审核（F-13）：AI 产物默认 UNREVIEWED，只有 APPROVED 才进素材池 ----
    @Query("SELECT * FROM materials WHERE deletedAt IS NULL AND reviewStatus = 'UNREVIEWED' ORDER BY createdAt DESC, id")
    fun observeUnreviewed(): Flow<List<Material>>

    @Query("SELECT * FROM materials WHERE deletedAt IS NULL AND reviewStatus = 'UNREVIEWED' ORDER BY createdAt DESC, id")
    suspend fun unreviewed(): List<Material>

    @Query("UPDATE materials SET reviewStatus = :status WHERE id IN (:ids)")
    suspend fun setReviewStatus(ids: List<String>, status: ReviewStatus)

    @Query("SELECT * FROM materials WHERE normalizedHash = :hash AND deletedAt IS NULL LIMIT 1")
    suspend fun byHash(hash: String): Material?

    /** 含回收站：normalizedHash 唯一索引覆盖软删行，写入前要按它判重，否则撞索引直接闪退（第五轮审计 D1） */
    @Query("SELECT * FROM materials WHERE normalizedHash = :hash LIMIT 1")
    suspend fun byHashAny(hash: String): Material?

    @Query("SELECT * FROM materials WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC")
    suspend fun deleted(): List<Material>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(item: Material)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(items: List<Material>)

    @Query("UPDATE materials SET tags = :tags WHERE id = :id")
    suspend fun setTags(id: String, tags: String)

    @Query("UPDATE materials SET deletedAt = :at WHERE id IN (:ids)")
    suspend fun softDeleteAll(ids: List<String>, at: Long)

    @Query("UPDATE materials SET deletedAt = NULL WHERE id IN (:ids)")
    suspend fun restoreAll(ids: List<String>)

    @Query("DELETE FROM materials WHERE id = :id")
    suspend fun hardDelete(id: String)
}

@Dao
interface PlanDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(plan: ProgramPlan)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(items: List<ProgramPlan>)
    @Query("SELECT * FROM program_plans ORDER BY builtin DESC, createdAt") fun observeAll(): Flow<List<ProgramPlan>>
    @Query("SELECT * FROM program_plans ORDER BY builtin DESC, createdAt") suspend fun all(): List<ProgramPlan>
    @Query("SELECT * FROM program_plans WHERE id = :id") suspend fun byId(id: String): ProgramPlan?
    @Query("SELECT * FROM program_plans WHERE id = :id") fun observeById(id: String): Flow<ProgramPlan?>
    @Query("SELECT COUNT(*) FROM program_plans") suspend fun count(): Int
    @Query("DELETE FROM program_plans WHERE id = :id") suspend fun delete(id: String)
}

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY startedAt DESC LIMIT :limit") fun observeRecent(limit: Int): Flow<List<Session>>
    @Query("SELECT * FROM sessions ORDER BY startedAt DESC") suspend fun all(): List<Session>
    @Insert suspend fun insert(session: Session)
    @Update suspend fun update(session: Session)
    @Query("SELECT * FROM sessions ORDER BY startedAt DESC LIMIT 1") suspend fun latest(): Session?
    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun byId(id: String): Session?
    @Query("UPDATE sessions SET endedAt = :at, state = 'STOPPED' WHERE id = :id") suspend fun end(id: String, at: Long)
    @Query("UPDATE sessions SET state = :state WHERE id = :id") suspend fun setState(id: String, state: String)
    @Query("SELECT COUNT(*) FROM sessions") fun observeCount(): Flow<Int>
    /** 90 天前的会话连同没写 endedAt 的（崩溃留下的）一起清，否则未结束的旧会话永远留在表里 */
    @Query("SELECT * FROM sessions WHERE startedAt < :before") suspend fun endedBefore(before: Long): List<Session>
    @Query("DELETE FROM sessions WHERE id = :id") suspend fun delete(id: String)
}

@Dao
interface QueueDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(items: List<QueueItem>)
    @Update suspend fun update(item: QueueItem)

    @Query("SELECT * FROM queue_items WHERE sessionId = :sessionId ORDER BY position")
    suspend fun bySession(sessionId: String): List<QueueItem>

    @Query("SELECT * FROM queue_items WHERE sessionId = :sessionId ORDER BY position")
    fun observeBySession(sessionId: String): Flow<List<QueueItem>>

    @Query("SELECT * FROM queue_items WHERE sessionId = :sessionId AND status IN ('PENDING', 'PLAYING') ORDER BY position")
    suspend fun active(sessionId: String): List<QueueItem>

    @Query("SELECT * FROM queue_items WHERE sessionId = :sessionId AND status = 'PLAYING' ORDER BY position LIMIT 1")
    suspend fun current(sessionId: String): QueueItem?

    @Query("UPDATE queue_items SET status = :status WHERE id = :id")
    suspend fun setStatus(id: String, status: String)

    /** 原子 PENDING → SKIPPED：只允许未播行变跳过，绝不覆盖已开播 PLAYING / 已结束行；返回影响行数（0 = 已非未播）。 */
    @Query("UPDATE queue_items SET status = 'SKIPPED' WHERE id = :id AND status = 'PENDING'")
    suspend fun skipIfPending(id: String): Int

    @Query("UPDATE queue_items SET audioPath = :path, durationMs = :durationMs, audioState = :state WHERE id = :id")
    suspend fun setAudio(id: String, path: String?, durationMs: Long?, state: AudioState)

    @Query("DELETE FROM queue_items WHERE sessionId = :sessionId AND status = 'PENDING'")
    suspend fun clearPending(sessionId: String)

    /** 会话结束或崩溃恢复：把未完成的队列（播放中 PLAYING 与尚未播的 PENDING 插播/条目）一并收口为跳过，防僵尸行残留。 */
    @Query("UPDATE queue_items SET status = 'SKIPPED' WHERE sessionId = :sessionId AND status IN ('PENDING', 'PLAYING')")
    suspend fun markInterrupted(sessionId: String)

    /** 命中缓存开始播讲时回填真实音频与时长；仅当该行仍是未播/播放中时更新，避免异步落库把已 SKIPPED/DONE 的行改回 PLAYING。 */
    @Query("UPDATE queue_items SET status = 'PLAYING', audioPath = :audioPath, durationMs = :durationMs, audioState = 'READY' WHERE id = :id AND status IN ('PENDING', 'PLAYING')")
    suspend fun markPlayingAudio(id: String, audioPath: String, durationMs: Long)

    @Query("SELECT MAX(position) FROM queue_items WHERE sessionId = :sessionId")
    suspend fun maxPosition(sessionId: String): Int?

    @Query("DELETE FROM queue_items WHERE sessionId = :sessionId") suspend fun deleteBySession(sessionId: String): Int
}

@Dao
interface PlayEventDao {
    @Query("SELECT * FROM play_events WHERE sessionId = :sessionId ORDER BY at DESC, rowid DESC") fun observeBySession(sessionId: String): Flow<List<PlayEvent>>
    /** 只数观众不爱听的跳过：手动换下一条 / 被点播打断（第十轮结构化 reason）；旧行按 note 排除系统与模式原因；回收站素材不计。 */
    @Query("SELECT e.materialId FROM play_events e JOIN materials m ON m.id = e.materialId AND m.deletedAt IS NULL WHERE e.type = 'SKIP' AND (e.reason = 'USER_NEXT' OR (e.reason IS NULL AND (e.note IS NULL OR (e.note NOT IN ('合成失败','素材不存在','让排队的命令立即生效','切到只听音乐','切到留白','被插播打断','已屏蔽') AND e.note NOT LIKE '播放错误%')))) GROUP BY e.materialId HAVING COUNT(*) >= :times") suspend fun repeatedlySkipped(times: Int): List<String>
    @Query("SELECT m.categoryId AS categoryId, SUM(CASE WHEN e.type = 'SKIP' AND (e.reason = 'USER_NEXT' OR (e.reason IS NULL AND (e.note IS NULL OR (e.note NOT IN ('合成失败','素材不存在','让排队的命令立即生效','切到只听音乐','切到留白','被插播打断','已屏蔽') AND e.note NOT LIKE '播放错误%')))) THEN 1 ELSE 0 END) AS skips, COUNT(*) AS total FROM play_events e JOIN materials m ON m.id = e.materialId AND m.deletedAt IS NULL WHERE e.type IN ('SKIP','COMPLETE') GROUP BY m.categoryId") suspend fun categorySkipStats(): List<CategorySkipStat>
    /** 跳过原因分布 + 平均听到第几秒跳过（按秒统计）。 */
    @Query("SELECT e.reason AS reason, COUNT(*) AS count, AVG(e.positionMs) AS avgPosMs FROM play_events e JOIN materials m ON m.id = e.materialId AND m.deletedAt IS NULL WHERE e.type = 'SKIP' GROUP BY e.reason") suspend fun skipReasonStats(): List<SkipReasonStat>
    @Query("DELETE FROM play_events WHERE materialId = :materialId") suspend fun deleteByMaterial(materialId: String)
    @Query("SELECT * FROM play_events WHERE materialId IS NOT NULL AND type = 'COMPLETE' ORDER BY at DESC LIMIT :limit") suspend fun recentCompletes(limit: Int): List<PlayEvent>
    @Query("DELETE FROM play_events WHERE type = 'SKIP'") suspend fun deleteSkips()
    @Query("DELETE FROM play_events") suspend fun deleteAll()
    @Insert suspend fun insert(event: PlayEvent)
    @Insert suspend fun insertAll(events: List<PlayEvent>)
    @Query("SELECT * FROM play_events WHERE sessionId = :sessionId ORDER BY at") suspend fun bySession(sessionId: String): List<PlayEvent>
    @Query("SELECT * FROM play_events WHERE materialId = :materialId AND type = 'COMPLETE' ORDER BY at DESC")
    suspend fun completesFor(materialId: String): List<PlayEvent>
    @Query("SELECT MAX(at) FROM play_events") suspend fun newestAt(): Long?
    @Query("DELETE FROM play_events WHERE at < :before") suspend fun prune(before: Long): Int
}

@Dao
interface AudioCacheDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(item: AudioCache)
    @Query("SELECT * FROM audio_cache WHERE materialId = :materialId AND voiceId = :voiceId LIMIT 1")
    suspend fun find(materialId: String, voiceId: String): AudioCache?
    @Query("SELECT * FROM audio_cache ORDER BY lastUsedAt") suspend fun all(): List<AudioCache>
    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM audio_cache") suspend fun totalBytes(): Long
    @Query("SELECT * FROM audio_cache WHERE materialId = :materialId") suspend fun byMaterial(materialId: String): List<AudioCache>
    @Query("SELECT DISTINCT materialId FROM audio_cache") fun observeMaterialIds(): Flow<List<String>>
    @Query("UPDATE audio_cache SET lastUsedAt = :at WHERE id = :id") suspend fun touch(id: String, at: Long)
    @Query("DELETE FROM audio_cache WHERE id = :id") suspend fun delete(id: String)
    /** 批量删行：一次事务写一次 WAL（按签名核对一次可能作废几百行） */
    @Query("DELETE FROM audio_cache WHERE id IN (:ids)") suspend fun deleteIds(ids: List<String>): Int
    @Query("DELETE FROM audio_cache WHERE materialId = :materialId") suspend fun deleteByMaterial(materialId: String): Int
    @Query("DELETE FROM audio_cache WHERE voiceId = :voiceId") suspend fun deleteByVoice(voiceId: String): Int
    @Query("SELECT * FROM audio_cache WHERE voiceId = :voiceId") suspend fun byVoiceRows(voiceId: String): List<AudioCache>
    @Query("DELETE FROM audio_cache") suspend fun clear(): Int
}

@Dao
interface VoiceProfileDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(items: List<VoiceProfile>)
    @Query("SELECT * FROM voice_profiles ORDER BY builtin DESC, speakerId") fun observeAll(): Flow<List<VoiceProfile>>
    @Query("SELECT * FROM voice_profiles ORDER BY builtin DESC, speakerId") suspend fun all(): List<VoiceProfile>
    @Query("SELECT * FROM voice_profiles WHERE id = :id") suspend fun byId(id: String): VoiceProfile?
    @androidx.room.Upsert suspend fun upsert(item: VoiceProfile)
    @androidx.room.Delete suspend fun delete(item: VoiceProfile)
    @Query("DELETE FROM voice_profiles WHERE id = :id") suspend fun deleteById(id: String)
    @Query("UPDATE voice_profiles SET favorite = :on WHERE id = :id") suspend fun setFavorite(id: String, on: Boolean)
    @Query("UPDATE voice_profiles SET disabled = :on, userDisabled = :on WHERE id = :id") suspend fun setDisabled(id: String, on: Boolean)
    /** 启用中的音色：选音色、随机池、AI 搭配、遥控都只从这里取 */
    @Query("SELECT * FROM voice_profiles WHERE disabled = 0 ORDER BY builtin DESC, speakerId") suspend fun allActive(): List<VoiceProfile>
    @Query("SELECT * FROM voice_profiles WHERE disabled = 0 ORDER BY builtin DESC, speakerId") fun observeActive(): Flow<List<VoiceProfile>>
    @Query("SELECT COUNT(*) FROM voice_profiles") suspend fun count(): Int
    /** ADR 0008：Kokoro 已移除，升级时清掉它种下的音色行 */
    @Query("DELETE FROM voice_profiles WHERE id LIKE 'kokoro-%' OR engineId LIKE 'kokoro%'") suspend fun deleteKokoro(): Int
}

@Dao
interface MusicAssetDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAll(items: List<MusicAsset>)
    @Query("SELECT * FROM music_assets ORDER BY favorite DESC, builtin DESC, title") fun observeAll(): Flow<List<MusicAsset>>
    @Query("SELECT * FROM music_assets ORDER BY favorite DESC, builtin DESC, title") suspend fun all(): List<MusicAsset>
    @Query("SELECT COUNT(*) FROM music_assets") suspend fun count(): Int
    @Upsert suspend fun upsert(item: MusicAsset)
    @Query("UPDATE music_assets SET favorite = :on WHERE id = :id") suspend fun setFavorite(id: String, on: Boolean)
    @Delete suspend fun delete(item: MusicAsset)
    @Query("SELECT * FROM music_assets WHERE id = :id") suspend fun byId(id: String): MusicAsset?
}

/** trigram 全文索引的维护由 MaterialRepository 负责（素材增删改时同步）。 */
@Dao
interface MaterialFtsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(items: List<MaterialFts>)
    @Query("DELETE FROM material_fts WHERE materialId = :materialId") suspend fun delete(materialId: String)
    @Query("SELECT materialId FROM material_fts WHERE material_fts MATCH :match") suspend fun search(match: String): List<String>
    @Query("SELECT COUNT(*) FROM material_fts") suspend fun count(): Int
    @Query("DELETE FROM material_fts") suspend fun clear()
}

@Dao
interface BlockedMaterialDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(item: BlockedMaterial)
    @Query("SELECT * FROM blocked_materials ORDER BY at DESC") fun observeAll(): Flow<List<BlockedMaterial>>
    @Query("SELECT * FROM blocked_materials") suspend fun all(): List<BlockedMaterial>
    @Query("SELECT materialId FROM blocked_materials") suspend fun ids(): List<String>
    @Query("DELETE FROM blocked_materials WHERE materialId = :materialId") suspend fun delete(materialId: String)
}

@Dao
interface CommandLogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(item: CommandLog)
    @Query("SELECT * FROM command_log ORDER BY at DESC LIMIT :limit") fun observeRecent(limit: Int): Flow<List<CommandLog>>
    @Query("SELECT * FROM command_log ORDER BY at DESC LIMIT :limit") suspend fun recent(limit: Int): List<CommandLog>
    @Query("DELETE FROM command_log WHERE at < :before") suspend fun prune(before: Long)
}

@Dao
interface PlanRevisionDao {
    @Insert suspend fun insert(item: PlanRevision)
    @Query("SELECT * FROM plan_revisions WHERE planId = :planId ORDER BY savedAt DESC LIMIT :limit") suspend fun byPlan(planId: String, limit: Int): List<PlanRevision>
    @Query("SELECT * FROM plan_revisions WHERE planId = :planId ORDER BY savedAt DESC LIMIT 1") suspend fun latest(planId: String): PlanRevision?
    @Query("SELECT COUNT(*) FROM plan_revisions") suspend fun count(): Int
    @Query("DELETE FROM plan_revisions WHERE id = :id") suspend fun delete(id: Long)
    /** 每个方案只留最近 N 个版本：方案编排反复保存时版本表不该无限长（第五轮审计 D6） */
    @Query("DELETE FROM plan_revisions WHERE planId = :planId AND id NOT IN (SELECT id FROM plan_revisions WHERE planId = :planId ORDER BY savedAt DESC LIMIT :keep)")
    suspend fun pruneBeyond(planId: String, keep: Int): Int
    @Query("DELETE FROM plan_revisions WHERE planId = :planId") suspend fun deleteByPlan(planId: String): Int
}

@Dao
abstract class SeedDao {
    /** 首次导入在一个事务里完成：素材、栏目、方案、音色、音乐要么全有要么全无。 */
    @Transaction
    open suspend fun importSeed(
        categories: List<Category>, materials: List<Material>, plans: List<ProgramPlan>,
        voices: List<VoiceProfile>, music: List<MusicAsset>,
        categoryDao: CategoryDao, materialDao: MaterialDao, planDao: PlanDao, voiceDao: VoiceProfileDao, musicDao: MusicAssetDao,
    ) {
        categoryDao.insertAll(categories)
        materialDao.insertAll(materials)
        planDao.insertAll(plans)
        voiceDao.insertAll(voices)
        musicDao.insertAll(music)
    }
}

@Dao
interface AiCallLogDao {
    @Insert suspend fun insert(log: AiCallLog): Long

    @Query("SELECT * FROM ai_call_log ORDER BY at DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<AiCallLog>>

    @Query("SELECT COALESCE(SUM(promptTokens + completionTokens), 0) FROM ai_call_log WHERE at >= :since")
    suspend fun tokensSince(since: Long): Long

    @Query("SELECT COUNT(*) FROM ai_call_log")
    fun observeCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(promptTokens + completionTokens), 0) FROM ai_call_log WHERE at >= :since")
    fun observeTokensSince(since: Long): Flow<Long>

    /** 只保留最近 90 天的调用记录（启动时清理，避免长期使用后表只增不减）。 */
    @Query("DELETE FROM ai_call_log WHERE at < :before") suspend fun prune(before: Long)
}

/** 栏目跳过统计（偏好记忆：跳过率高的栏目让位）。 */
data class CategorySkipStat(val categoryId: String, val skips: Int, val total: Int)

/** 跳过原因统计行（reason 为 SkipReason.name，旧行可能为空）。 */
data class SkipReasonStat(val reason: String?, val count: Int, val avgPosMs: Float?)

@Dao
interface PlatformMetricDao {
    @Insert suspend fun insert(item: PlatformMetric): Long
    @Query("SELECT * FROM platform_metrics WHERE sessionId = :sessionId ORDER BY at") fun observeBySession(sessionId: String): Flow<List<PlatformMetric>>
    @Query("DELETE FROM platform_metrics WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM knowledge_items ORDER BY updatedAt DESC") fun observeAll(): Flow<List<KnowledgeItem>>
    @Query("SELECT * FROM knowledge_items WHERE confirmed = 1 ORDER BY updatedAt DESC") suspend fun confirmed(): List<KnowledgeItem>
    @Query("SELECT title FROM knowledge_items") suspend fun allTitles(): List<String>
    @Query("SELECT * FROM knowledge_items WHERE id = :id") suspend fun byId(id: String): KnowledgeItem?
    @Query("SELECT * FROM knowledge_items WHERE title = :title LIMIT 1") suspend fun byTitle(title: String): KnowledgeItem?
    @Upsert suspend fun upsert(item: KnowledgeItem)
    @Query("DELETE FROM knowledge_items WHERE id IN (:ids)") suspend fun delete(ids: List<String>)
    @Query("UPDATE knowledge_items SET confirmed = :confirmed, updatedAt = :at WHERE id IN (:ids)") suspend fun setConfirmed(ids: List<String>, confirmed: Boolean, at: Long)
}

@Dao
interface GenerationJobDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(job: GenerationJob)

    @Query("SELECT * FROM generation_jobs WHERE id = :id")
    suspend fun byId(id: String): GenerationJob?

    @Query("SELECT * FROM generation_jobs ORDER BY at DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<GenerationJob>>

    @Query("SELECT * FROM generation_jobs WHERE status IN ('PENDING', 'GENERATING', 'REVIEWING', 'SYNTHESIZING') ORDER BY at DESC")
    suspend fun active(): List<GenerationJob>

    @Query("UPDATE generation_jobs SET status = :status, updatedAt = :at, message = :message WHERE id = :id")
    suspend fun updateStatus(id: String, status: ProductionStatus, at: Long, message: String?)

    @Query("SELECT COUNT(*) FROM generation_jobs")
    fun observeCount(): Flow<Int>

    @Query("DELETE FROM generation_jobs WHERE status NOT IN ('PENDING', 'GENERATING', 'REVIEWING', 'SYNTHESIZING')")
    suspend fun deleteFinished(): Int

    /** 已结束的生成记录只保留最近 :keep 条（启动时调用，第十轮）。 */
    @Query("DELETE FROM generation_jobs WHERE status NOT IN ('PENDING', 'GENERATING', 'REVIEWING', 'SYNTHESIZING') AND id NOT IN (SELECT id FROM generation_jobs WHERE status NOT IN ('PENDING', 'GENERATING', 'REVIEWING', 'SYNTHESIZING') ORDER BY updatedAt DESC LIMIT :keep)")
    suspend fun pruneFinished(keep: Int): Int
}
