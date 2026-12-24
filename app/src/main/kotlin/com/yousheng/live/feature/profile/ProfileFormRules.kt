package com.yousheng.live.feature.profile

import com.yousheng.live.core.model.StageRule

/**
 * 主播设定表单的本地校验（v0.4.5）：主播名与阶段名不再静默截断，超长就地提示并禁用顶栏「保存」；
 * 纯函数，页面与单测共用同一套口径。
 */
object ProfileFormRules {
    const val NAME_MAX = 12
    const val STAGE_LABEL_MAX = 8

    data class Result(val nameError: String?, val stageErrors: Map<Int, String>) {
        val canSave: Boolean get() = nameError == null && stageErrors.isEmpty()
    }

    fun validate(name: String, stages: List<StageRule>): Result {
        val n = name.trim()
        val nameError = when {
            n.isEmpty() -> "主播名不能为空"
            n.length > NAME_MAX -> "主播名最多 $NAME_MAX 个字（现在 ${n.length} 个），保存前改短一些"
            else -> null
        }
        val stageErrors = stages.withIndex()
            .mapNotNull { (i, st) ->
                val l = st.label.trim()
                val err = when {
                    l.isEmpty() -> "阶段名不能为空"
                    l.length > STAGE_LABEL_MAX -> "阶段名最多 $STAGE_LABEL_MAX 个字（现在 ${l.length} 个）"
                    else -> null
                }
                if (err == null) null else i to err
            }
            .toMap()
        return Result(nameError, stageErrors)
    }
}
