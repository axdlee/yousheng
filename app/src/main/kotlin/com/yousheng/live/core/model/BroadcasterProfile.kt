package com.yousheng.live.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 主播档案：使用者自己定义直播主题/产品（可多个）、背景、特长、语气、观众与禁忌；默认全空（ADR 0019：不随包带任何行业示例，首次引导由 AI 按使用者的一句话整理）。
 * 云端 LLM 的所有风格/内容提示都从这里取上下文，不再把任何行业写死。
 * 直播阶段（[stages]）也由使用者定义：每阶段偏向哪些栏目、是否多留白；为空时首页不显示阶段切换。
 */
@Serializable
data class BroadcasterProfile(
    val name: String = "",
    /** 直播主题 / 产品，一到多个，如「葫芦手作」「手工皮具」 */
    val topics: List<String> = emptyList(),
    val background: String = "",
    val specialties: List<String> = emptyList(),
    /** 语气风格一句话，如「温柔慢声，像深夜电台」 */
    val tone: String = "",
    /** 观众是谁，如「喜欢手作的年轻人」 */
    val audience: String = "",
    /** 不想提的话题或说法 */
    val avoid: List<String> = emptyList(),
    /** 自定义直播阶段；空 = 默认四阶段 */
    val stages: List<StageRule> = emptyList(),
) {
    /** 是否仍是默认档案（没人改过）：首页与 AI 一键填以此判断要不要提示 */
    val isDefault: Boolean get() = this == BroadcasterProfile()

    fun topicLine(): String = topics.filter { it.isNotBlank() }.joinToString("、").ifBlank { "日常陪伴" }

    /** 进提示词的人设块：每行一条，空字段不出现 */
    fun personaBlock(): String = buildList {
        if (name.isNotBlank()) add("主播名：" + name)
        add("直播主题/产品：" + topicLine())
        if (factualBackground().isNotBlank()) add("背景介绍：" + factualBackground())
        if (specialties.any { it.isNotBlank() }) add("特长：" + specialties.filter { it.isNotBlank() }.joinToString("、"))
        if (tone.isNotBlank()) add("语气与风格：" + tone)
        if (audience.isNotBlank()) add("观众：" + audience)
        if (avoid.any { it.isNotBlank() }) add("不要提到：" + avoid.filter { it.isNotBlank() }.joinToString("、"))
    }.joinToString("\n")

    /** 只保留陈述事实的背景句：AI 整理档案时常夹带「待补充」「做这行几年了？」这类追问，不能原样送进提示词 */
    fun factualBackground(): String =
        Regex("[^。！？!?]+[。！？!?]?").findAll(background).map { it.value.trim() }
            .filter { it.isNotBlank() && !it.endsWith("？") && !it.endsWith("?") }
            // 占位词通常和事实写在同一句里（「我是小筑…，待补充。」），按子句剔除而不是整句丢掉
            .map { s ->
                val end = s.lastOrNull()?.takeIf { it == '。' || it == '！' || it == '!' } ?: '。'
                s.dropLast(1).split('，', ',', '、').map { it.trim() }.filter { it.isNotBlank() && !it.contains("待补充") }.joinToString("，") + end
            }.filter { it != "。" && it != "！" }.joinToString("")

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val DEFAULT = BroadcasterProfile()
        fun decode(s: String?): BroadcasterProfile = s?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString<BroadcasterProfile>(it) }.getOrNull() } ?: DEFAULT
        fun encode(p: BroadcasterProfile): String = json.encodeToString(p)
    }
}

/** 进程内当前档案的只读镜像：播放服务在启动与设置变化时写入，语音解析器、浮窗、遥控直接读，不必各自订阅 DataStore */
object BroadcasterProfileRuntime {
    @Volatile var current: BroadcasterProfile = BroadcasterProfile.DEFAULT
}

/** 一个直播阶段：偏向的栏目、提示与是否多留白（ADR 0020：阶段由使用者定义，默认给不含主题词的通用四段） */
@Serializable
data class StageRule(val key: String, val label: String, val categories: List<String> = emptyList(), val note: String = "", val moreSilence: Boolean = false)

object StageRules {
    const val DEFAULT_KEY = "open"

    /** 通用默认四阶段：不含主题词、不绑定栏目；使用者可在「主播设定 → 直播阶段」里改名称、偏向栏目与多留白 */
    val DEFAULTS: List<StageRule> = listOf(
        StageRule("open", "开场", emptyList(), "轻松开场，先热热身"),
        StageRule("main", "正题", emptyList(), "进入今天的主题"),
        StageRule("chat", "互动", emptyList(), "回应观众，聊几句"),
        StageRule("close", "收尾", emptyList(), "轻松收尾"),
    )

    /** 使用者自定义优先；没定义时用通用四阶段 */
    fun of(profile: BroadcasterProfile): List<StageRule> =
        profile.stages.filter { it.key.isNotBlank() && it.label.isNotBlank() }.ifEmpty { DEFAULTS }

    fun resolve(profile: BroadcasterProfile, key: String?): StageRule? = of(profile).firstOrNull { it.key == key }

    /** 「多留白」阶段：读显式开关（旧数据里 key=make 的阶段仍按制作阶段处理） */
    fun isMaking(rule: StageRule): Boolean = rule.moreSilence || rule.key == "make"
}