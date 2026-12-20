package com.yousheng.live.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * F-12 文本生成 JSON 契约与「声音剧本 SoundScript」（V1.2）。
 * 这些结构既用于与 OpenAI-compatible 模型的 JSON 交换，也作为素材上的持久化字段（soundScriptJson）。
 */

@Serializable
data class GenerationRequest(
    val categoryId: String,
    val theme: String = "",
    val goal: String = "",
    val count: Int = 3,
    val style: String = "",
    val lengthRange: String = "",
    val sourceRefs: List<String> = emptyList(),
    val referenceExamples: List<String> = emptyList(),
    val excludeFingerprints: List<String> = emptyList(),
    val voiceHints: List<String> = emptyList(),
    val forbiddenTopics: List<String> = emptyList(),
    /** 主播确认过的事实（知识库），生成时可直接引用；为空表示不引用 */
    val knowledgeFacts: List<String> = emptyList(),
    /** 主播人设与语言风格（知识库 persona，已确认）；生成内容需保持一致 */
    val persona: String = "",
    /** 直播主题 / 产品（来自主播档案）：解读时的类比与关联只围绕它们，不再写死任何行业 */
    val topics: List<String> = emptyList(),
    val language: String = "zh-CN",
    /** 已确认的解读风格（知识库 style：风格名：提示词）；解读式播讲从中选一种 */
    val styles: List<String> = emptyList(),
    /** 解读式播讲：不是朗读，而是像解读主播一样带理解、情感与语气来讲 */
    val interpret: Boolean = false,
    /** 改写用：要解读的原作 */
    val sourceTitle: String = "",
    val sourceText: String = "",
    /** 时段：早上 / 下午 / 晚上 / 深夜，影响语气与节奏 */
    val timeOfDay: String = "",
    /** 配置了对话第二音色：写成双主持交替（segments 带 speaker 主播/搭档），PRD「双主持人分段并绑定音色」 */
    val duoHost: Boolean = false,
)

@Serializable
data class GeneratedSegment(val speaker: String = "主播", val text: String, val pauseAfterMs: Int = 0)

@Serializable
data class GeneratedItem(
    val title: String,
    val displayText: String = "",
    val speechText: String,
    val tags: List<String> = emptyList(),
    val origin: String = "ai",
    val emotion: String = "",
    val estimatedSeconds: Int = 0,
    val sourceRefs: List<String> = emptyList(),
    val segments: List<GeneratedSegment> = emptyList(),
    val factClaims: List<String> = emptyList(),
    /** 模型直接给出的声音剧本；缺省时由生成器按栏目策略与 segments 推导。 */
    val soundScript: SoundScript? = null,
)

@Serializable
data class GenerationResponse(val schemaVersion: Int = 1, val items: List<GeneratedItem> = emptyList())

/** 声音剧本的表演指令；与具体 TTS 模型解耦，由各 Adapter 转成模型参数或标签，不支持的能力明确降级。 */
@Serializable
data class SoundDelivery(
    val emotion: String = "自然",
    val intensity: Float = 0.6f,
    val style: String = "聊天感",
    val pace: Float = 1.0f,
)

@Serializable
sealed class SoundScriptSegment {
    @Serializable @SerialName("speech")
    data class Speech(
        val text: String,
        val emotion: String? = null,
        val emphasis: List<String> = emptyList(),
        val paralinguistic: String? = null,
        /** 说话人（双人对话栏目用「主播」「搭档」等），空=主音色 */
        val speaker: String? = null,
    ) : SoundScriptSegment()

    @Serializable @SerialName("pause")
    data class Pause(val durationMs: Int) : SoundScriptSegment()

    @Serializable @SerialName("expression")
    data class Expression(val expression: String, val intensity: Float = 0.6f) : SoundScriptSegment()
}

@Serializable
data class SoundScript(
    val categoryId: String = "",
    val voiceProfileId: String = "",
    val delivery: SoundDelivery = SoundDelivery(),
    val segments: List<SoundScriptSegment> = emptyList(),
)

/** F-14 三种焕新 + 库存补货 + 创作室手动生成。 */
enum class GenerationMode { LIGHT, FRESH, THEME, REPLENISH, MANUAL, REWRITE }

/** F-13 生产状态机。 */
enum class ProductionStatus { PENDING, GENERATING, REVIEWING, TEXT_READY, SYNTHESIZING, AUDIO_READY, FAILED, CANCELLED }