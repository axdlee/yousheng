package com.yousheng.live.feature.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.feature.settings.ModelPickerSheet
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.feature.settings.CloudTtsSheet
import androidx.compose.foundation.clickable
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary
import com.yousheng.live.ui.theme.CandleAccent
import com.yousheng.live.ui.theme.YsSerif

/** 首次引导（设计稿 design/onboarding.html / onboarding-init.html）。 */
@Composable
fun OnboardingScreen(
    onBack: (() -> Unit)? = null,
    onFinish: () -> Unit = {},
    vm: OnboardingViewModel = viewModel(factory = OnboardingViewModel.factory()),
) {
    val step by vm.step.collectAsState()
    val message by vm.message.collectAsState()
    // 引导页两种用法：首次启动替代主导航（onBack 为空）；从「更多 · 使用引导」重看（带返回，完成时关页）
    val finishAll = { vm.finish(); onFinish() }
    YsScaffold(
        title = if (step == OnboardStep.WELCOME) "" else "首次设置",
        onBack = if (onBack != null && step != OnboardStep.WELCOME) onBack else null,
        bottomBar = {
            when (step) {
                OnboardStep.AI -> StepActionBar { AiActions(vm) }
                OnboardStep.PROFILE -> StepActionBar { ProfileActions(vm) }
                else -> Unit
            }
        },
    ) { padding ->
        YsScrollColumn(padding = padding, bottomSpace = 24.dp) {
            if (step != OnboardStep.WELCOME && step != OnboardStep.DONE) WizardBar(step)
            when (step) {
                OnboardStep.WELCOME -> WelcomeStep(vm, finishAll)
                OnboardStep.AI -> AiStep(vm)
                OnboardStep.PROFILE -> ProfileStep(vm)
                OnboardStep.INIT -> InitStep(vm)
                OnboardStep.DONE -> DoneStep(vm, finishAll)
            }
            if (message != null) Text(
                message ?: "", color = CandleAccent, fontSize = 13.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun WizardBar(step: OnboardStep) {
    val idx = when (step) { OnboardStep.AI -> 1; OnboardStep.PROFILE -> 2; else -> 3 }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(5) { i ->
            Box(
                Modifier.weight(1f).height(3.dp).background(
                    when {
                        i < idx -> GoldPrimary.copy(alpha = 0.55f)
                        i == idx -> GoldPrimary
                        else -> Color(0xFF2C2C30)
                    },
                    CircleShape,
                ),
            )
        }
    }
}

@Composable
private fun StepHeader(kicker: String, title: String, sub: String) {
    Column(Modifier.padding(bottom = 18.dp)) {
        Text(kicker, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.sp)
        Spacer(Modifier.height(6.dp))
        Text(title, fontFamily = YsSerif, fontSize = 26.sp, lineHeight = 34.sp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(8.dp))
        Text(sub, fontSize = 13.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WelcomeStep(vm: OnboardingViewModel, onBrowse: () -> Unit) {
    val ai by vm.ai.collectAsState()
    Spacer(Modifier.height(48.dp))
    Text("有声小筑", fontFamily = YsSerif, fontSize = 40.sp, color = MaterialTheme.colorScheme.onSurface)
    Spacer(Modifier.height(10.dp))
    Text(
        "夜里的陪伴直播：离线播讲 + 背景音乐 + 语音指令。开播前先花几分钟，让 AI 认识你、把节目搭起来。",
        fontSize = 14.sp, lineHeight = 23.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(28.dp))
    YsCard {
        StepLine("1", "接上云端 AI（写节目稿、整理档案）")
        StepLine("2", "一句话介绍主播")
        StepLine("3", "一键建好栏目 / 知识库 / 风格 / 方案 / 素材")
        StepLine("4", "选一个声音")
    }
    Spacer(Modifier.height(24.dp))
    YsPrimaryButton("开始设置", onClick = { vm.step.value = OnboardStep.AI })
    Spacer(Modifier.height(10.dp))
    YsSecondaryButton("先逛逛", onClick = onBrowse, modifier = Modifier.fillMaxWidth())
    if (ai.configured) Text(
        "已配置云端 AI：" + ai.protocol.label + " · " + ai.baseUrl, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun StepLine(label: String, text: String) {
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).background(Color(0xFF242428), CircleShape), contentAlignment = Alignment.Center) {
            Text(label, fontSize = 12.sp, color = GoldPrimary)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiStep(vm: OnboardingViewModel) {
    val ai by vm.ai.collectAsState()
    val testing by vm.aiTesting.collectAsState()
    val test by vm.aiTest.collectAsState()
    StepHeader("第 2 步 · 共 5 步", "接上云端 AI", "写节目稿、整理主播档案都要用大模型。选一家服务商（OpenAI 或 Anthropic 格式都行）填上 Key；没有也可以先跳过，只是 AI 功能都用不了，只能播内置素材。")
    YsCard {
        Text("服务商", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.sp)
        // 13 家服务商全铺开会把 Key 输入框和按钮挤出首屏：默认只露前 4 家，其余点「更多服务商」再展开
        var more by rememberSaveable { mutableStateOf(false) }
        val shown = if (more) vm.presets else vm.presets.take(4).let { head ->
            if (ai.preset.isNotEmpty() && head.none { it.label == ai.preset }) head + vm.presets.filter { it.label == ai.preset } else head
        }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            shown.forEach { p -> YsPill(p.label, selected = ai.preset == p.label, onClick = { vm.applyPreset(p) }) }
            if (!more) YsPill("更多服务商", selected = false, onClick = { more = true }, soft = true)
        }
        Spacer(Modifier.height(6.dp))
        YsField(ai.baseUrl, { v -> vm.ai.value = ai.copy(baseUrl = v, preset = "") }, placeholder = "接口地址，如 https://open.bigmodel.cn/api/paas/v4", label = "接口地址")
        val models by vm.models.collectAsState()
        val fetching by vm.fetchingModels.collectAsState()
        val modelMsg by vm.modelMsg.collectAsState()
        var picking by remember { mutableStateOf(false) }
        YsField(ai.model, { v -> vm.ai.value = ai.copy(model = v, preset = "") }, placeholder = "模型名，如 glm-5.3-flash", label = "模型", trailing = if (models.isEmpty()) null else ({ TextAction("选", { picking = true }) }))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            YsSecondaryButton(if (fetching) "拉取中…" else "拉取模型列表", onClick = vm::fetchModels, enabled = !fetching && ai.configured)
            modelMsg?.let { Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = if (it.startsWith("已拉取")) GoldPrimary else Danger, modifier = Modifier.weight(1f)) }
        }
        if (picking) ModelPickerSheet(models = models, current = ai.model, title = "选模型", onPick = { m -> vm.ai.value = ai.copy(model = m); picking = false }, onDismiss = { picking = false })
        YsField(ai.apiKey, { v -> vm.ai.value = ai.copy(apiKey = v) }, placeholder = "API Key", label = "API Key", password = true)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            YsSecondaryButton(if (testing) "测试中…" else "测试连接", onClick = vm::testConnection, enabled = !testing && ai.configured)
            Spacer(Modifier.width(12.dp))
            if (test != null) Text(
                test?.second ?: "", fontSize = 12.sp, lineHeight = 17.sp,
                color = if (test?.first == true) GoldPrimary else Danger,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StepActionBar(content: @Composable ColumnScope.() -> Unit) {
    // 固定在屏幕底部的操作条：自己处理导航栏与输入法 inset，键盘弹出时浮在键盘上方
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 10.dp),
            content = content,
        )
    }
}

@Composable
private fun AiActions(vm: OnboardingViewModel) {
    val ai by vm.ai.collectAsState()
    YsPrimaryButton("保存，下一步", onClick = vm::saveAiAndNext, enabled = ai.configured)
    Spacer(Modifier.height(8.dp))
    YsSecondaryButton("先跳过", onClick = vm::skipAi, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun ProfileStep(vm: OnboardingViewModel) {
    val form by vm.profileForm.collectAsState()
    val sentence by vm.sentence.collectAsState()
    val drafting by vm.drafting.collectAsState()
    val draft by vm.draft.collectAsState()
    StepHeader(
        "第 3 步 · 共 5 步", "先认识一下主播",
        "用一两句话介绍你的直播：做什么、给谁看、什么语气。AI 会整理成档案，之后所有内容都按这份档案来写。",
    )
    YsCard {
        YsField(
            sentence, { vm.sentence.value = it }, placeholder = "例如：我聊历史故事，给下班想放松的人听，说话像老朋友，不端着。",
            label = "一句话介绍", maxLines = 4,
        )
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        YsPrimaryButton(if (drafting) "整理中…" else "AI 帮我整理", onClick = vm::draftProfile, enabled = !drafting, modifier = Modifier.weight(1f))
        YsSecondaryButton("手动填写", onClick = { vm.draft.value = null }, modifier = Modifier.padding(end = 2.dp))
    }
    Spacer(Modifier.height(16.dp))
    Text(
        if (draft != null) "整理结果 · 可改" else "主播档案", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 1.sp, modifier = Modifier.padding(bottom = 8.dp),
    )
    YsCard {
        YsField(form.name, { v -> vm.profileForm.value = form.copy(name = v) }, placeholder = "主播名", label = "主播名")
        YsField(form.topics, { v -> vm.profileForm.value = form.copy(topics = v) }, placeholder = "主题，多个用顿号分开", label = "主题")
        YsField(form.background, { v -> vm.profileForm.value = form.copy(background = v) }, placeholder = "背景、经历", label = "背景", maxLines = 3)
        YsField(form.tone, { v -> vm.profileForm.value = form.copy(tone = v) }, placeholder = "语气，如 像老朋友聊天，温和不说教", label = "语气", maxLines = 2)
        YsField(form.audience, { v -> vm.profileForm.value = form.copy(audience = v) }, placeholder = "观众是谁", label = "观众")
    }
    YsHelpTip("档案随时能在「更多 · 主播设定」里改；之后还能一键生成知识库、风格和方案。")
}

@Composable
private fun ProfileActions(vm: OnboardingViewModel) {
    val form by vm.profileForm.collectAsState()
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        YsSecondaryButton("上一步", onClick = { vm.step.value = OnboardStep.AI })
        YsPrimaryButton("就用这个，下一步", onClick = vm::useProfileAndNext, enabled = form.filled, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun InitStep(vm: OnboardingViewModel) {
    val items by vm.items.collectAsState()
    val running by vm.initRunning.collectAsState()
    val existingState by vm.initExisting.collectAsState()
    val existing = existingState
    var askReinit by remember { mutableStateOf(false) }
    StepHeader(
        "第 4 步 · 共 5 步", "把节目搭起来",
        "按你的档案一次性准备好栏目、知识库、风格、方案和第一批素材，写好的直接入库可播；之后 AI 生成的内容也默认直接入库（不想自动入库可在 AI 设置里关掉）。",
    )
    if (existing != null) {
        // 重看引导（闭环审计 A3）：库里已有内容就不自动重跑，先说清现状再让用户决定
        YsCard {
            Text("库里已经有内容了", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "现有 " + existing.materials + " 条素材、" + existing.plans + " 个方案。重看引导不会改动它们；只有点「重新初始化」才会再生成一个节目方案，并给栏目各写 1 条素材，写好的直接入库可播，已有内容保留。",
                fontSize = 13.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(18.dp))
        YsPrimaryButton("下一步", onClick = { vm.toDone() })
        Spacer(Modifier.height(10.dp))
        YsSecondaryButton("重新初始化…", onClick = { askReinit = true }, modifier = Modifier.fillMaxWidth())
        if (askReinit) AlertDialog(
            onDismissRequest = { askReinit = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("重新初始化？") },
            text = { Text("会再生成一个节目方案（同名就沿用已有的），并给栏目各写 1 条素材，写好的直接入库可播。已有内容保留。") },
            confirmButton = {
                TextButton(onClick = { askReinit = false; vm.confirmInit() }) { Text("重新初始化", color = GoldPrimary) }
            },
            dismissButton = {
                TextButton(onClick = { askReinit = false }) { Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            },
        )
    } else {
        YsCard(contentPadding = 8.dp) {
            items.forEachIndexed { i, item ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(item.status)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        Text(item.note.ifBlank { item.detail }, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (item.status == ItemStatus.FAILED) {
                        // 失败项单独重试，不用从头再走一遍引导
                        if (!running) Text(
                            "重试", fontSize = 12.sp, color = GoldPrimary,
                            modifier = Modifier.clip(CircleShape).clickable { vm.retryItem(i) }.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    } else Text(
                        when (item.status) {
                            ItemStatus.WAITING -> "等待"
                            ItemStatus.RUNNING -> "进行中"
                            ItemStatus.DONE -> "完成"
                            ItemStatus.FAILED -> "未完成"
                            ItemStatus.SKIPPED -> "已跳过"
                        },
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (i < items.lastIndex) HorizontalDivider(color = Color(0x33FFFFFF), thickness = 0.5.dp)
            }
        }
        Spacer(Modifier.height(18.dp))
        // 跑完就能下一步：失败/跳过项不卡人（失败项可单独重试，也能稍后在创作室补做）
        val canContinue = items.isNotEmpty() && items.none { it.status == ItemStatus.WAITING || it.status == ItemStatus.RUNNING }
        YsPrimaryButton(if (running) "正在生成…" else "下一步", onClick = { if (canContinue) vm.toDone() }, enabled = !running && canContinue)
        Text(
            "可以随时离开，进度会保留；失败项点那一行的「重试」，或先下一步、之后在「AI 创作室」补做",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun StatusDot(status: ItemStatus) {
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        when (status) {
            ItemStatus.WAITING -> Box(Modifier.size(18.dp).border(1.5.dp, GoldPrimary.copy(alpha = 0.6f), CircleShape))
            ItemStatus.RUNNING -> CircularProgressIndicator(Modifier.size(18.dp), color = GoldPrimary, strokeWidth = 2.dp)
            ItemStatus.DONE -> Box(Modifier.size(18.dp).background(GoldPrimary, CircleShape), contentAlignment = Alignment.Center) { Text("✓", fontSize = 11.sp, color = Color(0xFF17140E)) }
            ItemStatus.FAILED -> Box(Modifier.size(18.dp).background(Danger.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) { Text("–", fontSize = 11.sp, color = Danger) }
            ItemStatus.SKIPPED -> Box(Modifier.size(18.dp).border(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), CircleShape), contentAlignment = Alignment.Center) { Text("–", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun DoneStep(vm: OnboardingViewModel, onFinish: () -> Unit) {
    var showCloud by remember { mutableStateOf(false) }
    val cloud by com.yousheng.live.core.data.AppGraph.settings.cloudTts.collectAsState(initial = com.yousheng.live.engine.tts.CloudTtsConfig("", ""))
    val cloudReady = cloud.isConfigured
    StepHeader(
        "第 5 步 · 共 5 步", "选一个声音",
        if (com.yousheng.live.BuildConfig.BUNDLE_MODELS) "播讲默认走云端 TTS（音质好、延迟低），需要硅基流动的 Key；本地语音模型已随安装包内置（首次启动后台释放几秒，音色管理页能看进度），没网也能用。云端 Key 现在不填也不影响开始。"
        else "播讲默认走云端 TTS（音质好、延迟低），需要硅基流动的 Key；也能导入本地模型包离线用。这两步现在不做也不影响开始。",
    )
    YsCard {
        NextRow("云端 TTS Key", if (cloudReady) "已配置 · 点这里修改" else "点这里填写", onClick = { showCloud = true })
        if (!com.yousheng.live.BuildConfig.BUNDLE_MODELS) NextRow("导入本地模型包", "更多 · 语音控制 · 导入模型包（zip）")
        NextRow("克隆自己的声音", "更多 · 音色管理 · 克隆（录 12 秒）")
    }
    if (showCloud) CloudTtsSheet(onDismiss = { showCloud = false })
    Spacer(Modifier.height(18.dp))
    YsPrimaryButton("完成，开始使用", onClick = onFinish)
}

@Composable
private fun NextRow(title: String, path: String, onClick: (() -> Unit)? = null) {
    Row(Modifier.padding(vertical = 6.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Text(title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Text(path, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}