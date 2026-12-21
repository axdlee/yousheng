package com.yousheng.live.core.data

import androidx.room.withTransaction
import com.yousheng.live.core.model.MaterialFts
import com.yousheng.live.core.model.MaterialSegment
import com.yousheng.live.core.data.db.YouShengDatabase
import com.yousheng.live.core.model.BlockedMaterial
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.ReviewStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** 栏目删除后从回收站找回的素材归入这个栏目（没有就懒创建） */
const val UNCATEGORIZED_ID = "uncategorized"

/** 导入/导出的 JSON 结构：字段与 Material 一一对应，缺省值兼容旧文件。 */
@Serializable
data class MaterialJson(
    val id: String? = null,
    val title: String,
    val displayText: String = "",
    val speechText: String = "",
    val categoryId: String = "user",
    val tags: List<String> = emptyList(),
    val origin: String = "USER",
    val author: String? = null,
    val sourceUrl: String? = null,
    val rightsStatus: String? = null,
    val factRefs: String? = null,
    val emotion: String? = null,
    val tone: String? = null,
    val voiceHint: String? = null,
    val musicHint: String? = null,
    val segments: List<MaterialSegment>? = null,
)

@Serializable
data class MaterialPack(val version: Int = 1, val exportedAt: Long = 0, val materials: List<MaterialJson> = emptyList())

/** 导入预览的一行：与库内 normalizedHash 精确重复的标记 duplicate；近重复的标记 near。 */
data class ImportRow(val material: Material, val duplicate: Boolean, val near: List<String>)

/**
 * F-10 素材库仓库：保存时同步哈希/指纹与 FTS；中文三元组搜索；屏蔽；近重复；JSON/CSV/TXT 导入导出。
 */
class MaterialRepository(private val db: YouShengDatabase) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun observeAll(): Flow<List<Material>> = db.materialDao().observeAllLive()

    /** 含回收站：素材页的回收站视图需要看到 deletedAt != null 的条目 */
    fun observeAllWithTrash(): Flow<List<Material>> = db.materialDao().observeAllWithTrash()
    fun observeCategories(): Flow<List<com.yousheng.live.core.model.Category>> = db.categoryDao().observeAll()
    fun observeBlocked(): Flow<List<BlockedMaterial>> = db.blockedMaterialDao().observeAll()

    suspend fun byId(id: String): Material? = db.materialDao().byId(id)
    suspend fun allLive(): List<Material> = db.materialDao().allLive()
    suspend fun byIds(ids: List<String>): List<Material> = if (ids.isEmpty()) emptyList() else db.materialDao().byIds(ids)
    suspend fun deleted(): List<Material> = db.materialDao().deleted()
    suspend fun blockedIds(): Set<String> = db.blockedMaterialDao().ids().toSet()
    suspend fun categories(): List<com.yousheng.live.core.model.Category> = db.categoryDao().all()

    /** 中文三元组检索：查询与索引同样切分后 AND 匹配；空查询返回空。 */
    suspend fun search(query: String): List<String> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return emptyList()
        return runCatching { db.materialFtsDao().search(tokens.joinToString(" ")) }.getOrDefault(emptyList())
    }

    /** 保存（新建或编辑）：补齐哈希/指纹，写主表并同步 FTS。 */
    suspend fun save(m: Material): Material {
        val now = System.currentTimeMillis()
        // 稿子（正文/分段/声音剧本）变了，旧音频就不能再播：按素材清掉所有音色的缓存，下一条播到时重新合成
        val old = db.materialDao().byId(m.id)
        if (old != null && (old.speechText != m.speechText || old.segmentsJson != m.segmentsJson || old.soundScriptJson != m.soundScriptJson)) {
            db.audioCacheDao().deleteByMaterial(m.id)
        }
        val ready = m.copy(
            displayText = m.displayText.ifBlank { m.title },
            speechText = m.speechText.ifBlank { m.displayText.ifBlank { m.title } },
            normalizedHash = TextNormalizer.sha256(TextNormalizer.normalize(m.title + m.speechText)),
            similaritySignature = TextNormalizer.simhash(TextNormalizer.normalize(m.speechText)).toString(),
            createdAt = if (m.createdAt == 0L) now else m.createdAt,
            deletedAt = null,
        )
        db.materialDao().upsert(ready)
        db.materialFtsDao().delete(ready.id)
        db.materialFtsDao().insertAll(listOf(toFts(ready)))
        return ready
    }

    suspend fun setFavorite(id: String, fav: Boolean) = db.materialDao().setFavorite(id, fav)

    fun observeUnreviewed(): Flow<List<Material>> = db.materialDao().observeUnreviewed()
    suspend fun unreviewed(): List<Material> = db.materialDao().unreviewed()
    /** 审核入库：APPROVED 立即可被调度；REJECTED 留档不再出现在待审列表。 */
    suspend fun setReview(ids: List<String>, status: ReviewStatus) { if (ids.isNotEmpty()) db.materialDao().setReviewStatus(ids, status) }

    suspend fun setPinned(id: String, pinned: Boolean) { db.materialDao().byId(id)?.let { db.materialDao().upsert(it.copy(pinned = pinned)) } }

    /** 批量改栏目（PRD 素材库「批量编辑」）：逐条改 categoryId 并同步全文索引行。 */
    suspend fun setCategory(ids: List<String>, categoryId: String) {
        for (m in byIds(ids)) {
            db.materialDao().setCategory(m.id, categoryId)
            db.materialFtsDao().insertAll(listOf(toFts(m.copy(categoryId = categoryId))))
        }
    }

    suspend fun setTags(ids: List<String>, add: List<String>, remove: List<String>) {

        for (m in byIds(ids)) {
            val tags = (m.tagList + add).filter { it !in remove }.distinct().joinToString(",")
            db.materialDao().setTags(m.id, tags)
            db.materialFtsDao().insertAll(listOf(toFts(m.copy(tags = tags))))
        }
    }

    /** 屏蔽：软删除 + 屏蔽记录（含原因），调度器不再选到。 */
    suspend fun block(id: String, reason: String?) {
        val now = System.currentTimeMillis()
        db.materialDao().softDelete(id, now)
        db.blockedMaterialDao().upsert(BlockedMaterial(materialId = id, at = now, reason = reason))
        db.materialFtsDao().delete(id)
    }

    suspend fun unblock(id: String) {
        db.blockedMaterialDao().delete(id)
        db.materialDao().restoreAll(listOf(id))
        db.materialDao().byId(id)?.let { db.materialFtsDao().insertAll(listOf(toFts(it))) }
    }

    suspend fun delete(ids: List<String>) {
        db.materialDao().softDeleteAll(ids, System.currentTimeMillis())
        for (id in ids) db.materialFtsDao().delete(id)
    }

    suspend fun restore(ids: List<String>) {
        db.materialDao().restoreAll(ids)
        // 栏目被删后再从回收站恢复的素材：原栏目已不存在，categoryId 悬空（列表显示英文 id，调度永远选不到）→ 归到「未分类」栏目，可在素材页批量改栏目
        val liveCats = db.categoryDao().all()
        val liveIds = liveCats.map { it.id }.toSet()
        val orphans = byIds(ids).filter { it.categoryId.isNotBlank() && it.categoryId !in liveIds }
        if (orphans.isNotEmpty()) {
            if (UNCATEGORIZED_ID !in liveIds) {
                db.categoryDao().upsert(Category(id = UNCATEGORIZED_ID, name = "未分类", description = "栏目删除后从回收站找回的素材", sortOrder = (liveCats.maxOfOrNull { it.sortOrder } ?: 0) + 10, builtin = false))
            }
            orphans.forEach { db.materialDao().setCategory(it.id, UNCATEGORIZED_ID) }
        }
        for (m in byIds(ids)) db.materialFtsDao().insertAll(listOf(toFts(m)))
    }

    suspend fun hardDelete(id: String) { db.materialDao().hardDelete(id); db.materialFtsDao().delete(id) }

    /** 重建 FTS（迁移或导入后调用）。 */
    suspend fun rebuildFts() {
        db.materialFtsDao().clear()
        val all = db.materialDao().allLive()
        db.materialFtsDao().insertAll(all.map { toFts(it) })
    }

    /** 近重复分组：SimHash 汉明距离 ≤ 3 视为近似，供「去重」页合并/删除。 */
    fun nearDuplicates(all: List<Material>): List<List<Material>> {
        val sigs = all.mapNotNull { m -> m.similaritySignature?.toLongOrNull()?.let { m to it } }
        val groups = mutableListOf<List<Material>>()
        val used = HashSet<String>()
        for (i in sigs.indices) {
            if (sigs[i].first.id in used) continue
            val group = mutableListOf(sigs[i].first)
            for (j in i + 1 until sigs.size) {
                if (sigs[j].first.id in used) continue
                if (TextNormalizer.hamming(sigs[i].second, sigs[j].second) <= 3) group += sigs[j].first
            }
            if (group.size > 1) { groups += group; used += group.map { it.id } }
        }
        return groups
    }

    fun randomPick(all: List<Material>, n: Int, categoryId: String? = null): List<Material> =
        all.filter { categoryId == null || it.categoryId == categoryId }.shuffled().take(n)

    // ---------------------------------------------------------------- 导入 / 导出

    fun exportJson(list: List<Material>): String {
        val pack = MaterialPack(exportedAt = System.currentTimeMillis(), materials = list.map { toJson(it) })
        return json.encodeToString(pack)
    }

    fun exportCsv(list: List<Material>): String = buildString {
        appendLine("title,displayText,speechText,categoryId,tags,author,sourceUrl,emotion,tone")
        for (m in list) {
            appendLine(listOf(m.title, m.displayText, m.speechText, m.categoryId, m.tags, m.author.orEmpty(), m.sourceUrl.orEmpty(), m.emotion.orEmpty(), m.tone.orEmpty()).joinToString(",") { csv(it) })
        }
    }

    fun parse(text: String, fileName: String): List<Material> = when {
        fileName.endsWith(".json", true) || text.trimStart().startsWith("{") -> parseJson(text)
        fileName.endsWith(".csv", true) -> parseCsv(text)
        else -> parseTxt(text)
    }

    fun parseJson(text: String): List<Material> = runCatching { json.decodeFromString<MaterialPack>(text).materials.map { fromJson(it) } }.getOrElse { emptyList() }

    /** 纯文本：空行分块，每块一条；首行形如「标题：xxx」或「# xxx」时作为标题，其余为正文。 */
    fun parseTxt(text: String): List<Material> = text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }.map { block ->
        val first = block.lineSequence().first().trim()
        val (title, body) = when {
            first.startsWith("#") -> first.removePrefix("#").trim() to block.lineSequence().drop(1).joinToString("\n").trim()
            first.contains("：") && first.length <= 40 -> first.substringAfter("：").trim() to block.lineSequence().drop(1).joinToString("\n").trim()
            else -> first.take(20) to block
        }
        draft(title = title, speechText = body, categoryId = "user")
    }

    /** CSV：首行列头，支持双引号转义；列按列头名匹配。 */
    fun parseCsv(text: String): List<Material> {
        val rows = parseCsvRows(text)
        if (rows.size < 2) return emptyList()
        val header = rows[0].map { it.trim().lowercase() }
        fun row(r: List<String>, name: String) = header.indexOf(name).takeIf { it >= 0 }?.let { r.getOrNull(it)?.trim() } ?: ""
        return rows.drop(1).filter { it.any { c -> c.isNotBlank() } }.map { r ->
            draft(
                title = row(r, "title").ifBlank { row(r, "标题") },
                displayText = row(r, "displaytext"),
                speechText = row(r, "speechtext").ifBlank { row(r, "正文") },
                categoryId = row(r, "categoryid").ifBlank { "user" },
                tags = (row(r, "tags") + "," + row(r, "标签")).split(',', '，').map { it.trim() }.filter { it.isNotEmpty() },
                author = row(r, "author").ifBlank { null },
                sourceUrl = row(r, "sourceurl").ifBlank { null },
                emotion = row(r, "emotion").ifBlank { null },
                tone = row(r, "tone").ifBlank { null },
            )
        }
    }

    /** 导入预览：精确哈希重复 + 近重复（SimHash）提示，不写库。 */
    suspend fun preview(list: List<Material>): List<ImportRow> {
        val live = db.materialDao().allLive()
        val byHash = live.groupBy { it.normalizedHash }
        val near = nearDuplicates(live + list)
        return list.map { m ->
            ImportRow(m, duplicate = byHash.containsKey(m.normalizedHash), near = near.firstOrNull { g -> g.any { it.id == m.id } }?.filter { it.id != m.id }?.map { it.title }.orEmpty())
        }
    }

    /** 事务保存导入；skipDuplicates 跳过与库内哈希相同的条目。返回实际导入数。 */
    suspend fun commit(rows: List<ImportRow>, skipDuplicates: Boolean): Int {
        // 精选（公版/有来源）与用户录入的素材视为已审核，可直接进入库存；AI 生成仍需人工审核后才会被调度使用
        val chosen = rows.filter { !(skipDuplicates && it.duplicate) }.map { it.material }.map { m ->
            if (m.origin == MaterialOrigin.CURATED || m.origin == MaterialOrigin.USER) m.copy(reviewStatus = ReviewStatus.APPROVED) else m
        }
        if (chosen.isEmpty()) return 0
        db.withTransaction {
            db.materialDao().upsertAll(chosen)
            db.materialFtsDao().insertAll(chosen.map { toFts(it) })
        }
        return chosen.size
    }

    // ---------------------------------------------------------------- 转换

    fun draft(
        title: String, displayText: String = "", speechText: String = "", categoryId: String = "user", tags: List<String> = emptyList(),
        origin: MaterialOrigin = MaterialOrigin.USER, author: String? = null, sourceUrl: String? = null, rightsStatus: String? = null,
        emotion: String? = null, tone: String? = null, voiceHint: String? = null, musicHint: String? = null, segments: List<MaterialSegment>? = null,
    ): Material {
        val body = speechText.ifBlank { displayText.ifBlank { title } }
        return Material(
            id = "m-" + UUID.randomUUID().toString().take(12), title = title.trim(), displayText = displayText.ifBlank { title }.trim(), speechText = body.trim(),
            categoryId = categoryId, tags = tags.joinToString(","), origin = origin, author = author, sourceUrl = sourceUrl, rightsStatus = rightsStatus,
            emotion = emotion, tone = tone, voiceHint = voiceHint, musicHint = musicHint,
            normalizedHash = TextNormalizer.sha256(TextNormalizer.normalize(title + body)),
            similaritySignature = TextNormalizer.simhash(TextNormalizer.normalize(body)).toString(),
            createdAt = System.currentTimeMillis(), reviewStatus = if (origin == MaterialOrigin.USER) ReviewStatus.APPROVED else ReviewStatus.UNREVIEWED,
            segmentsJson = segments?.takeIf { it.isNotEmpty() }?.let { PlanCodec.encodeMaterialSegments(it) },
        )
    }

    private fun toJson(m: Material) = MaterialJson(
        id = m.id, title = m.title, displayText = m.displayText, speechText = m.speechText, categoryId = m.categoryId, tags = m.tagList, origin = m.origin.name,
        author = m.author, sourceUrl = m.sourceUrl, rightsStatus = m.rightsStatus, factRefs = m.factRefs, emotion = m.emotion, tone = m.tone,
        voiceHint = m.voiceHint, musicHint = m.musicHint,
        segments = m.segmentsJson?.let { runCatching { PlanCodec.decodeMaterialSegments(it) }.getOrNull() },
    )

    private fun fromJson(j: MaterialJson): Material = draft(
        title = j.title, displayText = j.displayText, speechText = j.speechText, categoryId = j.categoryId, tags = j.tags,
        origin = runCatching { MaterialOrigin.valueOf(j.origin) }.getOrDefault(MaterialOrigin.USER), author = j.author, sourceUrl = j.sourceUrl,
        rightsStatus = j.rightsStatus, emotion = j.emotion, tone = j.tone, voiceHint = j.voiceHint, musicHint = j.musicHint, segments = j.segments,
    )

    private fun toFts(m: Material) = MaterialFts(materialId = m.id, title = m.title, tokens = tokenize(m.title + " " + m.displayText + " " + m.tags).joinToString(" "))

    /** 字符三元组（含中文），不足三字用整段。 */
    private fun tokenize(text: String): List<String> {
        val s = text.filterNot { it.isWhitespace() }
        if (s.length < 3) return if (s.isEmpty()) emptyList() else listOf(s)
        return (0..s.length - 3).map { s.substring(it, it + 3) }.distinct()
    }

    private fun csv(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun parseCsvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted -> if (c == '"') { if (i + 1 < text.length && text[i + 1] == '"') { sb.append('"'); i++ } else quoted = false } else sb.append(c)
                c == '"' -> quoted = true
                c == ',' -> { row += sb.toString(); sb.clear() }
                c == '\n' -> { row += sb.toString(); rows += row; row = mutableListOf(); sb.clear() }
                c != '\r' -> sb.append(c)
            }
            i++
        }
        if (sb.isNotEmpty() || row.isNotEmpty()) { row += sb.toString(); rows += row }
        return rows
    }
}