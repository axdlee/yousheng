package com.yousheng.live.feature.plan

/** 栏目编辑表单的本地校验（纯函数，JVM 单测覆盖，v0.4.4）：错在哪、怎么改都说清楚，保存按钮随之禁用；只提醒不拦的用 hint。 */
object CategoryFormRules {
    data class Result(
        val nameError: String?,
        val nameHint: String?,
        val lengthError: String?,
    ) {
        val canSave: Boolean get() = nameError == null && lengthError == null
    }

    private val RANGE = Regex("^(\\d+)\\s*-\\s*(\\d+)$")

    fun validate(name: String, defaultLength: String): Result {
        val nameLen = name.trim().length
        val nameError = if (nameLen == 1) "栏目名至少 2 个字，现在只有 1 个字。" else null
        val nameHint = if (nameLen > 6) "栏目名超过 6 个字（现在 " + nameLen + " 个字），列表和方案段落里可能显示不全。" else null
        val lengthError = defaultLength.trim().takeIf { it.isNotEmpty() }?.let { v ->
            val m = RANGE.find(v)
            when {
                m == null -> "默认长度要写成「下限-上限」，比如 500-900；当前是「" + v.take(20) + "」。"
                // 下限 ≥ 上限会让 AI 写稿时收到一个空区间
                m.groupValues[1].toLong() >= m.groupValues[2].toLong() -> "默认长度的下限要比上限小，比如 500-900。"
                else -> null
            }
        }
        return Result(nameError, nameHint, lengthError)
    }
}
