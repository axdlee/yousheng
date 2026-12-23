package com.yousheng.live.core.model

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

/** 栏目：一类内容的集合（古诗、手作知识、感悟……）。 */
@Entity(tableName = "categories")
data class Category(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val sortOrder: Int = 0,
    val builtin: Boolean = true,
    /** 冷却天数（PRD 推荐：普通 7 天、经典 1 天）；库存不足时放宽而不是生成伪内容。 */
    val cooldownDays: Int = 7,
    // —— 栏目规则（PRD「每个分类可定义」）：空串 = 沿用引擎按栏目类型的默认值；生成提示词与底乐选曲会读取这些字段 ——
    /** 内容目的，如「让观众学会一个打磨小常识」 */
    val purpose: String = "",
    /** 默认长度，如「500-900」字 */
    val defaultLength: String = "",
    /** 语气 */
    val tone: String = "",
    /** 语速 */
    val pace: String = "",
    /** 音色提示 */
    val voiceHint: String = "",
    /** 音乐提示（底乐选曲用，如「古风」） */
    val musicHint: String = "",
    /** 原创比例，如「7 成原创、3 成引用」 */
    val originalRatio: String = "",
    /** 事实规则，如「不编价格与承诺」 */
    val factRule: String = "",
    /** 禁止内容 */
    val forbidden: String = "",
    /** 示例 */
    val example: String = "",
) {
    /** 规则里是否有任何一项被用户定义过 */
    val hasRules: Boolean get() = listOf(purpose, defaultLength, tone, pace, voiceHint, musicHint, originalRatio, factRule, forbidden, example).any { it.isNotBlank() }
}


/**
 * 素材：一条可播内容。字段按 PRD F-10 全量定义，阶段 01 只填必需字段，其余留空以免后续迁移改表。
 * - displayText 原文 / speechText 朗读文分离，支持纠音与停顿；segmentsJson 存双人/互动素材的分段。
 * - normalizedHash 用于精确去重（唯一索引）。
 */
@Entity(
    tableName = "materials",
    indices = [Index("categoryId"), Index(value = ["normalizedHash"], unique = true), Index("deletedAt"), Index(value = ["reviewStatus", "deletedAt"])], // 第八轮审计：可播池按 审核状态+未删 取
)
data class Material(
    @PrimaryKey val id: String,
    val title: String,
    val displayText: String,
    val speechText: String,
    val categoryId: String,
    val tags: String = "",
    val origin: MaterialOrigin = MaterialOrigin.CURATED,
    val author: String? = null,
    val sourceUrl: String? = null,
    val rightsStatus: String? = null,
    val factRefs: String? = null,
    val emotion: String? = null,
    val tone: String? = null,
    val durationMs: Long? = null,
    val voiceHint: String? = null,
    val musicHint: String? = null,
    val themeIds: String = "",
    val normalizedHash: String,
    val similaritySignature: String? = null,
    val createdAt: Long,
    val reviewStatus: ReviewStatus = ReviewStatus.APPROVED,
    val favorite: Boolean = false,
    /** 必播：人工固定，可覆盖新鲜度/冷却策略。 */
    val pinned: Boolean = false,
    val playCount: Int = 0,
    val lastPlayedAt: Long? = null,
    val deletedAt: Long? = null,
    val segmentsJson: String? = null,
    /** 声音剧本 JSON（F-12 V1.2）：AI 生成时一并产出，TTS Adapter 据此转成模型参数；无则按纯文本朗读。 */
    val soundScriptJson: String? = null,
) {
    val tagList: List<String> get() = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}

/** 双人/互动素材的一段：角色、正文、段后留白、音乐 cue。谜题与答案算一组原子内容。 */
@kotlinx.serialization.Serializable
data class MaterialSegment(
    val role: String,
    val text: String,
    val pauseMs: Long = 0,
    val musicCue: String? = null,
)

/** 方案中的一个段：栏目、顺序、条数或分钟、音色/音乐提示、间隔、必播/排除、可用时间段。 */
@kotlinx.serialization.Serializable
data class ProgramSegment(
    val id: String,
    val kind: SegmentKind = SegmentKind.SPEECH,
    val categoryId: String = "",
    val orderMode: OrderMode = OrderMode.SMART,
    val unit: SegmentUnit = SegmentUnit.COUNT,
    val value: Int = 3,
    val gapSeconds: Int = 0,
    val voiceHint: String? = null,
    val musicHint: String? = null,
    val pinnedMaterialIds: List<String> = emptyList(),
    val excludedMaterialIds: List<String> = emptyList(),
    val allowedStartMinutes: Int? = null,
    val allowedEndMinutes: Int? = null,
    /** 标签筛选（任一匹配即入选，空=不限） */
    val tagFilter: List<String> = emptyList(),
    /** AI 原创比例目标 0–100（F-09），null = 用方案默认 */
    val aiRatio: Int? = null,
    /** 新鲜度目标 0–100（F-09），null = 用方案默认 */
    val freshness: Int? = null,
) {
    val targetMs: Long
        get() = when (unit) {
            SegmentUnit.MINUTES -> value * 60_000L
            SegmentUnit.COUNT -> 0L
        }
}

/** 节目方案：一键直播方案，segments 以 JSON 整体存储，保证 revision 原子切换。 */
@Entity(tableName = "program_plans", indices = [Index("revision")])
data class ProgramPlan(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val builtin: Boolean = true,
    val schemaVersion: Int = 1,
    val revision: Long = 1,
    val speed: Float = 1.0f,
    val defaultVoiceId: String? = null,
    val segmentsJson: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** 方案级默认（F-09），null = 用全局设置默认 */
    val defaultAiRatio: Int? = null,
    val defaultFreshness: Int? = null,
)

/** 一场直播陪伴会话。 */
@Entity(tableName = "sessions", indices = [Index("startedAt")]) // 第八轮审计：按开始时间清理/排序
data class Session(
    @PrimaryKey val id: String,
    val planId: String,
    val planRevision: Long,
    val startedAt: Long,
    val endedAt: Long? = null,
    val state: SessionState = SessionState.IDLE,
)

/** 队列项：调度器产出、播放服务消费的最小单位。 */
@Entity(
    tableName = "queue_items",
    indices = [Index("sessionId"), Index(value = ["sessionId", "position"])],
)
data class QueueItem(
    @PrimaryKey val id: String,
    val sessionId: String,
    val planRevision: Long,
    val segmentId: String,
    val segmentIndex: Int,
    val kind: SegmentKind,
    val materialId: String? = null,
    val plannedMs: Long? = null,
    val audioPath: String? = null,
    val durationMs: Long? = null,
    val audioState: AudioState = AudioState.PENDING,
    val status: QueueItemStatus = QueueItemStatus.PENDING,
    val position: Int,
    val enqueuedAt: Long,
)

@Entity(tableName = "play_events", indices = [Index("sessionId"), Index("materialId"), Index("type")]) // 第八轮审计：按类型统计跳过率
data class PlayEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val materialId: String?,
    val type: PlayEventType,
    val at: Long,
    val positionMs: Long = 0,
    val note: String? = null,
    val reason: String? = null, // SkipReason.name；旧行为空时按 note 判断（Room v11）
)

/** 已合成音频缓存：文本与音频分别缓存，可追溯模型/音色。 */
@Entity(tableName = "audio_cache", indices = [Index(value = ["materialId", "voiceId"], unique = true)])
data class AudioCache(
    @PrimaryKey val id: String,
    val materialId: String,
    val voiceId: String,
    val engineId: String,
    val modelVersion: String,
    val path: String,
    val durationMs: Long,
    val sampleRate: Int,
    val sizeBytes: Long,
    val createdAt: Long,
    val lastUsedAt: Long,
    /** 缓存签名（PRD F-13 cacheKey，第九轮审计）：不符即作废，见 PlaybackService.cacheSigOf */
    val sig: String = "",
)

/** 配音预设（PRD F-16）：名称、适用场景、参数与真实能力。 */
@Entity(tableName = "voice_profiles")
data class VoiceProfile(
    @PrimaryKey val id: String,
    val engineId: String,
    val modelVersion: String,
    val speakerId: Int,
    val displayName: String,
    val tags: String = "",
    val speed: Float = 1.0f,
    val builtin: Boolean = true,
    /** V1.2 F-16：表演参数预设 JSON（emotion / instruction / paralinguistic），由 Adapter 按引擎能力使用 */
    val params: String = "",
    /** 模型支持的表演能力（逗号分隔：emotion,instruction,paralinguistic,emphasis） */
    val capabilities: String = "",
    val favorite: Boolean = false,
    /** 用户禁用（12-20 要求）：不删除但不参与固定音色 / 随机池 / AI 搭配 / 遥控选音色，随时可启用 */
    val disabled: Boolean = false,
    /** 用户手动点的禁用，与 disabled 分开记：同步只管系统停用（参考文本不可用），不会把用户禁用的音色恢复回来（2026-12-23 复审 H3） */
    val userDisabled: Boolean = false,
)

@Entity(tableName = "music_assets")
data class MusicAsset(
    @PrimaryKey val id: String,
    val title: String,
    val category: String,
    val path: String,
    val durationMs: Long,
    val builtin: Boolean = true,
    val favorite: Boolean = false,
)
/** 屏蔽（黑名单）：本场与长期都不再出现，记录原因便于回看（F-10 收藏/屏蔽/历史）。 */
@Entity(tableName = "blocked_materials")
data class BlockedMaterial(
    @PrimaryKey val materialId: String,
    val at: Long,
    val reason: String? = null,
)

/** 命令日志（F-20）：所有入口的命令与结果，用于排查与「最近操作」；按 command id 去重。 */
@Entity(tableName = "command_log", indices = [Index("at")])
data class CommandLog(
    @PrimaryKey val id: String,
    val action: String,
    val source: String,
    val status: String,
    val message: String,
    val at: Long,
    val sessionId: String? = null,
)

/** 方案修订历史：revision 原子切换后可撤销（F-08）。 */
@Entity(tableName = "plan_revisions", indices = [Index("planId")])
data class PlanRevision(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val planId: String,
    val revision: Long,
    val name: String,
    val segmentsJson: String,
    val savedAt: Long,
    val reason: String? = null,
)

/** 中文 trigram 全文索引（FTS4 + simple 分词）：写入前把正文切成字符三元组用空格分开，查询同样切分后 AND。 */
@Fts4(tokenizer = FtsOptions.TOKENIZER_SIMPLE)
@Entity(tableName = "material_fts")
data class MaterialFts(
    val materialId: String,
    val title: String,
    val tokens: String,
)

/** F-12 调用记录：只记 tokens/请求与脱敏错误；不提供价格时不算费用。 */
@Entity(tableName = "ai_call_log", indices = [Index("at")])
data class AiCallLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val model: String,
    val purpose: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val latencyMs: Long,
    val ok: Boolean,
    val error: String? = null,
)

/** F-13 生产状态机的一条任务：焕新 / 补货 / 创作室手动生成。 */
/** 主播专属知识库条目（手艺经历/制作方法/工艺/商品参数与价格）；只有人工确认过的条目才会进入 AI 生成参考。 */
@Entity(tableName = "knowledge_items", indices = [Index("category"), Index("updatedAt")])
data class KnowledgeItem(
    @PrimaryKey val id: String,
    val title: String,
    val content: String,
    /** story 手艺经历 / method 制作方法 / craft 工艺 / product 商品参数与价格 / other */
    val category: String = "craft",
    val confirmed: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 直播平台数据（手工录入/导入，PRD 492：复盘起步不编造观众数据）。 */
@Entity(tableName = "platform_metrics", indices = [Index("sessionId"), Index("at")])
data class PlatformMetric(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val at: Long,
    val viewers: Int = 0,
    val likes: Int = 0,
    val comments: Int = 0,
    val note: String = "",
)

@Entity(tableName = "generation_jobs", indices = [Index("at"), Index("status")])
data class GenerationJob(
    @PrimaryKey val id: String,
    val at: Long,
    val updatedAt: Long,
    val mode: GenerationMode,
    val categoryId: String,
    val theme: String,
    val goal: String,
    val requestedCount: Int,
    val gotCount: Int = 0,
    val status: ProductionStatus,
    val message: String? = null,
    val materialIds: String = "",
    val sessionId: String? = null,
)
