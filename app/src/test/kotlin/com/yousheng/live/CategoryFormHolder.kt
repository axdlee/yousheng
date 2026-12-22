package com.yousheng.live

import com.yousheng.live.feature.plan.CategoryViewModel

/** 测试用：CategoryViewModel.Form 的样例（避免在测试里直接 new ViewModel） */
object CategoryFormHolder {
    val form = CategoryViewModel.Form(
        id = "c1", name = "聊聊", description = "描述", cooldownDays = "7", purpose = "", defaultLength = "", tone = "", pace = "",
        voiceHint = "", musicHint = "钢琴", originalRatio = "", factRule = "", forbidden = "", example = "", builtin = false,
    )
}
