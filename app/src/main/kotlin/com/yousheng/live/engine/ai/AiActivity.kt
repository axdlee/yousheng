package com.yousheng.live.engine.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** 一次进行中的云端模型调用 */
data class AiOp(val id: Long, val purpose: String, val startedAt: Long)

/** 所有云端模型调用的进行态汇总：UI 用它画统一的「AI 正在工作」提示，用户不用猜 App 是不是卡死 */
object AiActivity {
    private val _ops = MutableStateFlow<List<AiOp>>(emptyList())
    val ops: StateFlow<List<AiOp>> = _ops
    private var nextId = 0L

    fun begin(purpose: String): AiOp {
        val op = AiOp(nextId++, purpose, System.currentTimeMillis())
        _ops.update { it + op }
        return op
    }

    fun end(op: AiOp) { _ops.update { list -> list.filter { it.id != op.id } } }

    /** 给用户看的动作名 */
    fun label(purpose: String): String = when {
        purpose.startsWith("generate:") -> "写节目稿"
        purpose.startsWith("rewrite") -> "改写讲解稿"
        purpose.startsWith("expand:") -> "扩写节目稿"
        purpose == "plan_generate" -> "编排节目方案"
        purpose == "profile_draft" -> "整理主播档案"
        purpose == "profile_knowledge" -> "整理知识库"
        purpose == "profile_styles" -> "整理解读风格"
        purpose == "category_rule" -> "补全栏目规则"
        purpose == "suggest_categories" -> "建议新栏目"
        purpose == "today_theme" -> "AI 选题"
        purpose == "work_story" -> "写作品故事"
        purpose == "connection_test" -> "测试连接"
        purpose.contains("music") -> "配乐"
        else -> "处理中"
    }
}
