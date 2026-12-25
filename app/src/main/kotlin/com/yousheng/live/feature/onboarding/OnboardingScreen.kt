package com.yousheng.live.feature.onboarding

import com.yousheng.live.feature.settings.LocalTtsSetupCard
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.Image
import com.yousheng.live.R
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.tts.VoiceCatalog
import com.yousheng.live.engine.tts.ZipVoiceProfiles
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.feature.settings.CloudTtsSheet
import com.yousheng.live.feature.settings.ModelPickerSheet
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTitle
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.theme.CandleAccent
import com.yousheng.live.ui.theme.Danger
import com.yousheng.live.ui.theme.GoldPrimary
import com.yousheng.live.ui.theme.YsSerif
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 首次引导：欢迎 → 1 云端 AI → 2 主播档案 → 3 一键初始化 → 4 选声音；「先逛逛」同样标记已完成。
 *  返回：顶栏箭头与系统返回在向导内走上一步，首屏交给外层（重看引导退出、首次退桌面）。
 *  提示：所有校验失败/操作回执统一走 PlaybackLink.snackbar（由 YsScaffold 弹在底部操作条正上方）。 */
@Composable
fun OnboardingScreen(
    onBack: (() -> Unit)? = null,
    onFinish: () -> Unit = {},
    onOpenVoices: (() -> Unit)? = null,
    vm: OnboardingViewModel = viewModel(factory = OnboardingViewModel.factory()),
) {
    val step by vm.step.collectAsState()
    val finishAll = { vm.finish(); onFinish() }
    val isWelcome = step == OnboardStep.WELCOME
    BackHandler(enabled = !isWelcome) { vm.goPrev() }
    YsScaffold(
        title = "首次设置",
        showTopBar = !isWelcome || onBack != null,
        onBack = when {
            !isWelcome -> ({ vm.goPrev() })
            onBack != null -> onBack
            else -> null
        },
        bottomBar = {
            StepActionBar {
                when (step) {
                    OnboardStep.WELCOME -> {
                        YsPrimaryButton("开始设置", onClick = { vm.goTo(OnboardStep.AI) })
                        Spacer(Modifier.height(10.dp))
                        YsSecondaryButton("先逛逛", onClick = finishAll, modifier = Modifier.fillMaxWidth())
                    }
                    OnboardStep.AI -> AiActions(vm)
                    OnboardStep.PROFILE -> ProfileActions(vm)
                    OnboardStep.INIT -> InitActions(vm)
                    OnboardStep.DONE -> YsPrimaryButton("完成，开始使用", onClick = finishAll)
                }
            }
        },
    ) { padding ->
        YsScrollColumn(padding = padding, bottomSpace = 20.dp) {
            if (!isWelcome) WizardBar(step)
            when (step) {
                OnboardStep.WELCOME -> WelcomeStep(vm)
                OnboardStep.AI -> AiStep(vm)
                OnboardStep.PROFILE -> ProfileStep(vm)
                OnboardStep.INIT -> InitStep(vm)
                OnboardStep.DONE -> DoneStep(vm, onOpenVoices)
            }
        }
    }
}

@Composable
private fun WizardBar(step: OnboardStep) {
    val idx = when (step) { OnboardStep.AI -> 0; OnboardStep.PROFILE -> 1; OnboardStep.INIT -> 2; else -> 3 }
    Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(4) { i ->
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
private fun StepHeader(kicker: String, title: String, sub: String, help: String? = null) {
    Column(Modifier.padding(bottom = 16.dp)) {
        Text(kicker, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.sp)
        Spacer(Modifier.height(6.dp))
        YsHelpTitle(
            title, help,
            style = MaterialTheme.typography.headlineSmall.copy(fontFamily = YsSerif, fontSize = 26.sp, lineHeight = 34.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(sub, fontSize = 13.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WelcomeStep(vm: OnboardingViewModel) {
    val ai by vm.ai.collectAsState()
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(
            painter = painterResource(R.drawable.hero_lantern),
            contentDescription = null,
            modifier = Modifier.size(58.dp).clip(RoundedCornerShape(16.dp)),
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopEnd,
        )
        Spacer(Modifier.width(14.dp))
        Column {
            Text("有声小筑", fontFamily = YsSerif, fontSize = 32.sp, lineHeight = 38.sp, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text("夜里的陪伴直播", fontSize = 12.sp, color = GoldPrimary, letterSpacing = 3.sp)
        }
    }
    Spacer(Modifier.height(18.dp))
    Text(
        "离线播讲 + 背景音乐 + 语音指令，不联网也能播。想让它写出贴合你风格的节目稿、听懂更多语音指令，可以花一两分钟做个简单设置。",
        fontSize = 14.sp, lineHeight = 23.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(20.dp))
    YsCard {
        StepLine("1", "接上云端 AI（可跳过，离线也能开播）")
        StepLine("2", "一句话介绍你的直播")
        StepLine("3", "一键建好栏目 / 风格 / 方案")
        StepLine("4", "试听并选一个喜欢的声音")
    }
    if (ai.configured) Text(
        "已配置云端 AI：" + ai.protocol.label + " · " + ai.baseUrl, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun StepLine(label: String, text: String) {
    Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).background(Color(0xFF242428), CircleShape), contentAlignment = Alignment.Center) {
            Text(label, fontSize = 13.sp, lineHeight = 13.sp, textAlign = TextAlign.Center, color = GoldPrimary, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, fontSize = 14.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiStep(vm: OnboardingViewModel) {
    val ai by vm.ai.collectAsState()
    val testing by vm.aiTesting.collectAsState()
    val test by vm.aiTest.collectAsState()
    StepHeader("第 1 步 · 共 4 步", "接上云端 AI", "写节目稿、整理档案都要用大模型。选一家服务商填上 Key（OpenAI 或 Anthropic 格式都行）；没有也可以先跳过，离线声音照样能开播。")
    YsCard {
        Text("服务商", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.sp)
        var more by rememberSaveable { mutableStateOf(false) }
        val shown = if (more) vm.presets else vm.presets.take(4).let { head ->
            if (ai.preset.isNotEmpty() && head.none { it.label == ai.preset }) head + vm.presets.filter { it.label == ai.preset } else head
        }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            shown.forEach { p -> YsPill(p.label, selected = ai.preset == p.label, onClick = { vm.applyPreset(p) }) }
            if (!more) YsPill("更多服务商", selected = false, onClick = { more = true }, soft = true)
        }
        Spacer(Modifier.height(6.dp))
        YsField(ai.baseUrl, { v -> vm.onBaseUrlChange(v) }, placeholder = "接口地址，如 https://open.bigmodel.cn/api/paas/v4", label = "接口地址")
        YsField(ai.apiKey, { v -> vm.ai.value = ai.copy(apiKey = v) }, placeholder = "粘贴你的 API Key", label = "API Key", password = true)
        val models by vm.models.collectAsState()
        val fetching by vm.fetchingModels.collectAsState()
        val modelMsg by vm.modelMsg.collectAsState()
        var picking by remember { mutableStateOf(false) }
        YsField(ai.model, { v -> vm.ai.value = ai.copy(model = v, preset = "") }, placeholder = "模型名，如 glm-5.3-flash", label = "模型", trailing = if (models.isEmpty()) null else ({ TextAction("选", { picking = true }) }))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            YsSecondaryButton(if (fetching) "拉取中…" else "拉取模型列表", onClick = vm::fetchModels, enabled = !fetching)
        }
        modelMsg?.let { Text(it, fontSize = 12.sp, lineHeight = 18.sp, color = if (it.startsWith("已拉取")) GoldPrimary else CandleAccent, modifier = Modifier.padding(top = 6.dp)) }
        if (picking) ModelPickerSheet(models = models, current = ai.model, title = "选模型", onPick = { m -> vm.ai.value = ai.copy(model = m); picking = false }, onDismiss = { picking = false })
        YsField(ai.path, { v -> vm.ai.value = ai.copy(path = v) }, placeholder = ai.protocol.defaultPath, label = "接口路径（一般不用改）")
        Row(verticalAlignment = Alignment.CenterVertically) {
            YsSecondaryButton(if (testing) "测试中…" else "测试连接", onClick = vm::testConnection, enabled = !testing)
        }
        if (test != null) Text(
            test?.second ?: "", fontSize = 12.sp, lineHeight = 18.sp,
            color = if (test?.first == true) GoldPrimary else Danger,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun StepActionBar(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 10.dp),
            content = content,
        )
    }
}

@Composable
private fun AiActions(vm: OnboardingViewModel) {
    YsPrimaryButton("保存，下一步", onClick = vm::saveAiAndNext)
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        YsSecondaryButton("上一步", onClick = { vm.goTo(OnboardStep.WELCOME) }, modifier = Modifier.weight(1f))
        YsSecondaryButton("先跳过", onClick = vm::skipAi, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ProfileStep(vm: OnboardingViewModel) {
    val form by vm.profileForm.collectAsState()
    val sentence by vm.sentence.collectAsState()
    val drafting by vm.drafting.collectAsState()
    val draft by vm.draft.collectAsState()
    val aiReady by vm.savedAiReady.collectAsState()
    StepHeader(
        "第 2 步 · 共 4 步", "先认识一下主播",
        "用一两句话介绍你的直播：聊什么、给谁听、什么语气。AI 会整理成档案，之后写稿都按这份档案来。",
        help = "档案随时能在「更多 · 主播设定」里改；之后还能一键生成知识库、风格和方案。",
    )
    YsCard {
        YsField(
            sentence, { vm.sentence.value = it }, placeholder = "例如：我聊古诗词和历史故事，给下班想放松的人听，说话像老朋友，不端着。",
            label = "一句话介绍", singleLine = false, maxLines = 4,
        )
    }
    Spacer(Modifier.height(12.dp))
    YsPrimaryButton(if (drafting) "整理中…" else "AI 帮我整理", onClick = vm::draftProfile, enabled = !drafting, modifier = Modifier.fillMaxWidth())
    Text(
        if (!aiReady) "还没接云端 AI，可先手动填写下面「主播名」「主题」两项，或点左上角返回去填 Key" else "也可以不点上面的按钮，直接在下方填写「主播名」「主题」后点底部下一步",
        fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
    Spacer(Modifier.height(14.dp))
    Text(
        if (draft != null) "整理结果 · 可改" else "主播档案", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 1.sp, modifier = Modifier.padding(bottom = 8.dp),
    )
    YsCard {
        YsField(form.name, { v -> vm.profileForm.value = form.copy(name = v) }, placeholder = "主播名", label = "主播名")
        YsField(form.topics, { v -> vm.profileForm.value = form.copy(topics = v) }, placeholder = "主题，多个用顿号分开", label = "主题")
        YsField(form.background, { v -> vm.profileForm.value = form.copy(background = v) }, placeholder = "背景、经历", label = "背景", singleLine = false, maxLines = 3)
        YsField(form.tone, { v -> vm.profileForm.value = form.copy(tone = v) }, placeholder = "语气，如 像老朋友聊天，温和不说教", label = "语气", singleLine = false, maxLines = 2)
        YsField(form.audience, { v -> vm.profileForm.value = form.copy(audience = v) }, placeholder = "观众是谁", label = "观众")
    }
}

@Composable
private fun ProfileActions(vm: OnboardingViewModel) {
    val form by vm.profileForm.collectAsState()
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        YsSecondaryButton("上一步", onClick = { vm.goTo(OnboardStep.AI) }, modifier = Modifier.weight(1f))
        YsPrimaryButton("保存并下一步", onClick = vm::useProfileAndNext, enabled = form.filled, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun InitStep(vm: OnboardingViewModel) {
    val items by vm.items.collectAsState()
    val running by vm.initRunning.collectAsState()
    val existing by vm.initExisting.collectAsState()
    val noAi = items.isNotEmpty() && items.all { it.status == ItemStatus.SKIPPED }
    StepHeader(
        "第 3 步 · 共 4 步", "把节目搭起来",
        "按你的档案一次性准备好栏目、知识库、风格、方案和第一批素材，写好的直接入库可播（自动入库可在 AI 设置里关）。",
    )
    if (noAi) {
        YsCard {
            Text("没接云端 AI，这几项先跳过", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(6.dp))
            Text("想完全离线先用起来，可以放入示例内容（含栏目、素材和默认方案），点下一步选个声音就能开播；之后也能随时让 AI 按你的主题写稿。", fontSize = 12.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            YsSecondaryButton("一键放入示例内容（离线可播）", onClick = vm::importSamplePack, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(12.dp))
    }
    if (existing != null) {
        YsCard {
            Text("库里已经有内容了", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "现有 " + existing!!.materials + " 条素材、" + existing!!.plans + " 个方案。重看引导不会改动它们；点「重新初始化」才会再生成一个方案并给栏目各写 1 条素材，已有内容保留。",
                fontSize = 13.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        YsCard {
            if (items.isEmpty()) Text("正在准备…", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            items.forEachIndexed { i, item ->
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(item.status)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        val sub = item.note.ifBlank { item.detail }
                        if (sub.isNotBlank()) Text(sub, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (item.status == ItemStatus.FAILED) {
                        if (!running) Box(
                            Modifier.height(44.dp).clip(CircleShape).clickable { vm.retryItem(i) }.padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text("重试", fontSize = 13.sp, color = GoldPrimary) }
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
        Spacer(Modifier.height(10.dp))
        Text(
            "生成在应用后台继续；中途退回上一页再进来进度还在（别在系统设置里强行清理后台）。失败项可单独重试，不卡住下一步。",
            fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun InitActions(vm: OnboardingViewModel) {
    val items by vm.items.collectAsState()
    val running by vm.initRunning.collectAsState()
    val existing by vm.initExisting.collectAsState()
    var askReinit by remember { mutableStateOf(false) }
    if (existing != null) {
        YsPrimaryButton("下一步", onClick = vm::toDone)
        Spacer(Modifier.height(8.dp))
        YsSecondaryButton("重新初始化…", onClick = { askReinit = true }, modifier = Modifier.fillMaxWidth())
    } else {
        val canContinue = items.isNotEmpty() && items.none { it.status == ItemStatus.WAITING || it.status == ItemStatus.RUNNING }
        YsPrimaryButton(if (running) "正在生成…" else "下一步", onClick = { if (canContinue) vm.toDone() }, enabled = !running && canContinue)
    }
    if (askReinit) AlertDialog(
        onDismissRequest = { askReinit = false },
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("重新初始化？") },
        text = { Text("会再生成一个节目方案（同名就沿用已有的），并给栏目各写 1 条素材，写好的直接入库可播。已有内容保留。") },
        confirmButton = { TextAction("重新初始化", onClick = { askReinit = false; vm.requestReinit() }) },
        dismissButton = { TextAction("取消", onClick = { askReinit = false }, color = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}

@Composable
private fun StatusDot(status: ItemStatus) {
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        when (status) {
            ItemStatus.WAITING -> Icon(Icons.Rounded.RadioButtonUnchecked, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f))
            ItemStatus.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), color = GoldPrimary, strokeWidth = 2.dp)
            ItemStatus.DONE -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp), tint = GoldPrimary)
            ItemStatus.FAILED -> Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(20.dp), tint = Danger)
            ItemStatus.SKIPPED -> Icon(Icons.Rounded.RemoveCircleOutline, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f))
        }
    }
}

@Composable
private fun DoneStep(vm: OnboardingViewModel, onOpenVoices: (() -> Unit)?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCloud by remember { mutableStateOf(false) }
    val cloud by AppGraph.settings.cloudTts.collectAsState(initial = com.yousheng.live.engine.tts.CloudTtsConfig("", ""))
    val cloudReady = cloud.isConfigured
    val s by AppGraph.settings.settings.collectAsState(initial = null)

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                val r = ZipVoiceProfiles.sync(context.applicationContext, AppGraph.db.voiceProfileDao(), ZipVoiceTtsEngine.scanVoices(context.applicationContext))
                if (r.removed.isNotEmpty()) ZipVoiceProfiles.purgeAudio(AppGraph.db, r.removed.map { it.id })
            }
            AppGraph.ensureDefaultVoice()
        }
    }

    val voices by produceState(initialValue = emptyList<VoiceProfile>()) {
        AppGraph.db.voiceProfileDao().observeActive().collect { list ->
            value = list.filter { it.id.startsWith(ZipVoiceTtsEngine.VOICE_ID_PREFIX) }
                .sortedWith(compareBy({ !it.id.startsWith(ZipVoiceTtsEngine.TEST_VOICE_ID_PREFIX) }, { it.speakerId }))
        }
    }
    // 未选音色时不再伪造「远山已选」：瘦身包没下模型前远山并不存在（ADR 0030）
    val curVoice = s?.voiceId.orEmpty()
    val bundle by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()

    StepHeader(
        "第 4 步 · 共 4 步", "选一个声音",
        "本地声音不用填任何 Key，没网也能播。点一行选中它；点右边小喇叭试听效果。想要更干净细腻的声音，也可以用下面的云端好声音。",
    )
    YsCard {
        if (voices.isEmpty()) {
            if (bundle.running) {
                Text("正在释放安装包内置声音（" + bundle.percent + "%）…", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                Text("释放完本地声音会自动出现在这里。", fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            } else {
                Text("当前安装包未附带本地声音模型（瘦身包）", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    if (cloudReady) "你已配置好云端好声音，可直接点下方「完成」用在线声音开播；也可以在这里下载本地离线声音，不用联网也能播。"
                    else "在下方下载本地离线声音（约 155 MB，一次下载永久离线用），或点下方云端好声音填 Key 用在线声音。配好后会自动生效，也可先点底部「完成」稍后再配。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        voices.forEachIndexed { idx, v ->
            val meta = VoiceCatalog.meta(v)
            val selected = v.id == curVoice
            if (idx > 0) HorizontalDivider(color = Color(0x33FFFFFF), thickness = 0.5.dp)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { scope.launch { AppGraph.settings.setVoice(v.id) } }.padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(meta.name, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
                    Text(
                        when {
                            VoiceCatalog.isLocalSample(v.id) -> "内置离线示例"
                            else -> "我的本地克隆"
                        },
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selected) Text("已选", fontSize = 12.sp, color = GoldPrimary)
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable {
                        scope.launch {
                            PlaybackLink.send(context, Command(action = CommandAction.PREVIEW, source = CommandSource.UI, args = mapOf("voiceId" to v.id, "text" to "你好呀，这里是你的有声小筑。夜深了，泡杯热茶，慢慢听。")))
                        }
                    }.semantics { contentDescription = "试听" + meta.name },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(22.dp), tint = GoldPrimary)
                }
            }
        }
    }
    if (voices.isNotEmpty()) Text(
        "提示：内置示例取自公开录音样本，难免带一点原录音环境声；想要干净底噪少的声音，推荐录 12 秒克隆，或用云端好声音。",
        fontSize = 11.5.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
    Spacer(Modifier.height(14.dp))
    YsCard {
        YsRow(
            title = "云端好声音（在线 TTS）",
            subtitle = if (cloudReady && curVoice.startsWith("cloud-")) "当前主音色正在使用云端好声音 · 点这里更换" else if (cloudReady) "已填 Key · 点这里修改或换音色" else "填云端 Key 后声音更干净细腻，点这里填（保存即用）",
            icon = Icons.Rounded.Cloud,
            value = if (cloudReady && curVoice.startsWith("cloud-")) "使用中" else if (cloudReady) "已配置" else "未配置",
            onClick = { showCloud = true },
            showChevron = true,
        )
        if (onOpenVoices != null) {
            HorizontalDivider(color = Color(0x33FFFFFF), thickness = 0.5.dp)
            YsRow(
                title = "克隆自己的声音",
                subtitle = "录 12 秒或选一段音频，生成专属音色",
                icon = Icons.Rounded.RecordVoiceOver,
                onClick = onOpenVoices,
                showChevron = true,
            )
        }
    }
    if (voices.isEmpty() && !bundle.running) {
        Spacer(Modifier.height(14.dp))
        LocalTtsSetupCard(onOpenVoiceSettings = null, title = "下载本地离线声音（或配置在线 TTS）")
    }
    if (showCloud) CloudTtsSheet(onDismiss = { showCloud = false })
}
