package com.yousheng.live.engine.command

import com.yousheng.live.core.model.ApplyMode
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.core.model.Material
import com.yousheng.live.core.model.ProgramPlan
import com.yousheng.live.core.model.VoiceProfile
import java.util.UUID

/** F-20 命令契约：UI / 通知 / 浮窗 / 语音 / 副机 / adb 全部走同一结构，服务是唯一执行者。 */
data class Command(
    val action: CommandAction,
    val source: CommandSource,
    val applyMode: ApplyMode = ApplyMode.NOW,
    val args: Map<String, String> = emptyMap(),
    val id: String = UUID.randomUUID().toString(),
    val at: Long = System.currentTimeMillis(),
) {
    companion object {
        fun of(action: CommandAction, source: CommandSource, vararg args: Pair<String, String>) =
            Command(action = action, source = source, args = args.toMap())
    }
}

data class CommandResult(
    val commandId: String,
    val status: CommandStatus,
    val message: String,
    val undoToken: String? = null,
    val at: Long = System.currentTimeMillis(),
)

enum class VolumeChannel(val key: String, val label: String) { VOICE("voice", "人声"), MUSIC("music", "音乐") }

/** 播放控制面：由 PlaybackService 实现；调度器与分发器只依赖这个接口，便于 JVM 测试。 */
interface PlaybackControl {
    suspend fun findPlan(query: String): ProgramPlan?
    suspend fun findVoice(query: String): VoiceProfile?
    /** 按标签找音色（gender=female|male，tag=风格词），用于语音「换个温柔的女声」；找不到返回 null。 */
    suspend fun findVoiceByTags(gender: String?, tag: String?): VoiceProfile?
    /** 现有音色的展示名（给用户看的提示用） */
    suspend fun listVoiceNames(): List<String> = emptyList()
    fun currentMaterialId(): String?
    fun volume(channel: VolumeChannel): Float
    suspend fun pause()
    suspend fun resume()
    suspend fun skip()
    suspend fun setPlan(id: String)
    /** 切换会话音色：立即生效（下一条合成即用新音色，正在合成的条目会重合成）；返回给用户看的说明，例如云端音色但云端未配置。 */
    suspend fun setVoice(id: String): String
    /** 对话第二音色（双人对话栏目里捧哏/提问的那个）；空串 = 全部用主音色 */
    suspend fun setDuoVoice(id: String): String = "对话第二音色已设为「" + id + "」"
    fun setVolume(channel: VolumeChannel, value: Float)
    suspend fun musicOnly(minutes: Int): Boolean
    suspend fun silence(minutes: Int): Boolean
    suspend fun takeover(): Boolean
    suspend fun stop()
    fun setAutogen(enabled: Boolean): Boolean
    /** 焕新/换主题/补货：发起生成作业；返回 false 表示未配置 AI 或参数无效。 */
    suspend fun refresh(mode: com.yousheng.live.core.model.GenerationMode, categoryId: String?, theme: String?, count: Int): Boolean
    suspend fun cancelRefresh(): Boolean
    fun setAiRatio(value: Float): Boolean
    /** 直播阶段定义（来自主播档案：自定义阶段优先，默认四阶段兜底）；未知 key 返回 null */
    fun stageRule(key: String): com.yousheng.live.core.model.StageRule?
    /** 切换直播阶段：持久化并设置本场栏目偏向（跨段优先）与多留白停顿（幂等，不改方案段长）；返回是否立即应用到当前播讲 */
    suspend fun setStage(key: String): Boolean
    /** F-16 音色试听：按音色所属引擎合成；直播进行中自动暂停播讲、试听完自动继续（force 仅兼容旧调用）；不进入直播队列。 */
    suspend fun previewVoice(voiceId: String, text: String, force: Boolean): Pair<CommandStatus, String>
    /** 素材试听：合成（走缓存）后用试听播放器放，不进直播队列、不计播放次数；播讲中先暂停、试完自动继续 */
    suspend fun previewMaterial(materialId: String): Pair<CommandStatus, String> = CommandStatus.FAILED to "当前版本不支持素材试听"
    /** 预合成：把素材的语音提前合成进缓存（不播、不进队列）；返回 (状态, 文案)，通常先返回排队。 */
    suspend fun preSynthesize(ids: List<String>, force: Boolean = false): Pair<CommandStatus, String> = CommandStatus.FAILED to "当前版本不支持预合成"
    /** 点播：所选素材按顺序插到当前条之前立即播；没有会话时先按当前方案开场。返回 (状态, 文案)。 */
    suspend fun playMaterials(materialIds: List<String>): Pair<CommandStatus, String> = CommandStatus.FAILED to "当前版本不支持点播"
    /** 队列里一条还没播的条目移出（已开播的不能移） */
    suspend fun removeQueueItem(itemId: String): Boolean = false
    /** 云端音色表变了（音色管理页克隆 / 删除）：播放服务下次用云端引擎时重新拉 voice/list */
    suspend fun invalidateCloudVoices() {}
    /** 本地模型下好 / zip 导入完成 / 云端 Key 保存后调用：立即清引擎冷却、重算主音色并尝试结束无 TTS 故障垫场 */
    suspend fun refreshTtsEngines() {}
    suspend fun previewCloudVoice(cfg: com.yousheng.live.engine.tts.CloudTtsConfig, voiceRef: String, voiceModel: String?, label: String, text: String) {}
    fun stopCloudPreview() {}
    /** 有 AFTER_ITEM 命令在排队：若当前只是音乐/留白填充段，立刻结束它让命令生效（播讲条目照常等边界）。 */
    fun afterItemQueued() {}
    fun aiRatio(): Float
    /** 当前直播阶段 / 方案 / 固定主音色：供切阶段、切方案、换音色的「撤销」记下原值（接口给默认值便于测试桩） */
    fun currentStageKey(): String? = null
    fun currentPlanId(): String? = null
    fun currentVoiceId(): String? = null
    /** 按住说话开始：暂停播讲、压低音乐（不暂停）；返回之前是否正在播放。 */
    fun pttBegin(): Boolean
    /** 按住说话结束：restore=true 且之前在播放则恢复。 */
    suspend fun pttEnd(restore: Boolean)
    /** 录音期间暂缓新的 TTS 合成任务（V1.2）。 */
    fun setPttHold(held: Boolean)
    suspend fun setFavorite(materialId: String, favorite: Boolean): Boolean
    suspend fun blockMaterial(materialId: String): Boolean
    /** 「本场不再播放」：只在当前这场排除（不写 blocked_materials，下一场自动恢复）；接口带默认实现避免破坏测试桩 */
    suspend fun excludeForSession(materialId: String): Boolean = blockMaterial(materialId)
    /** 撤销本场不再播放，恢复本场排播 */
    suspend fun restoreSessionMaterial(materialId: String): Boolean = true
    /** 当前方案语音段包含的栏目 id（供切阶段回执判断偏向栏目是否真在方案里） */
    fun scheduleCategoryIds(): Set<String> = emptySet()
    suspend fun unblockMaterial(materialId: String): Boolean
    /** 临时插播：materialIds 按顺序插入；now=true 打断当前条立即播，否则排在当前条之后。返回入队条数（0=当前没有会话）。 */
    /** 从栏目库存随机挑 n 条（临时插播用）。 */
    suspend fun pickMaterials(categoryId: String, n: Int): List<Material>
    suspend fun insertItems(materialIds: List<String>, now: Boolean): Int
    /** 临时插播并返回（实际入队条数, 入队的 QueueItem.id 列表），供「撤销插播」按 id 撤回尚未开播的条目 */
    suspend fun insertItemsWithIds(materialIds: List<String>, now: Boolean): Pair<Int, List<String>> = insertItems(materialIds, now) to emptyList()
    /** 指定笑话/谜语/寄语类别的同名或近义栏目补缺：绝不跨到无关主题（如点名冷笑话时拿读诗冒充） */
    suspend fun pickTypedRescue(categoryId: String, n: Int): List<Material> = emptyList()
    /** 临时调整编排（不改方案库）：skip_segment 结束当前栏目；add_music / add_silence 在当前栏目后临时加一段。 */
    suspend fun adjustPlan(action: String, minutes: Int, categoryId: String = "", delta: Int = 0): Boolean

    /** 当前是否有进行中的播讲会话（「等当前条播完」类命令的前提）；默认 true 兼容测试桩 */
    fun hasActiveSession(): Boolean = true
    /** 当前条目是否正在向结束推进（播放中/音乐/留白为 true；暂停、待命、人工接管为 false，否则 AFTER_ITEM 命令永远等不到边界） */
    fun playbackAdvancing(): Boolean = hasActiveSession()
    /** 栏目显示名（自定义栏目 id 不能裸露给用户）；默认 null 由词表兜底 */
    suspend fun categoryName(id: String): String? = null
    /** 按时长插播：按时长估算挑足条数，不能只插 1 条 */
    suspend fun pickMaterialsForMinutes(categoryId: String?, minutes: Int): List<Material> =
        pickMaterials(categoryId.orEmpty(), (minutes * 60 / 75).coerceAtLeast(2))
    /** 通用救场插播（不限栏目）：优先轻松/笑话/谜语类可播素材，空表时由分发器回退全库 */
    suspend fun pickRescueMaterials(n: Int): List<Material> = emptyList()
    /** 最近一次控制动作失败的具体原因（如焕新未开播 / 未配 Key / 已有生成任务），供分发器给出可操作文案；null 用通用文案 */
    val lastFailureReason: String? get() = null
}

/** 音色当前不可用（云端没配 Key / 参考文本含英文 / 模型缺失 / 已停用引擎）：调度器转成 FAILED 原样展示。 */
class VoiceRejectedException(message: String) : Exception(message)
