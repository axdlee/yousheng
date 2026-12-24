package com.yousheng.live.feature.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.Category
import com.yousheng.live.core.model.StageRule
import com.yousheng.live.core.model.StageRules
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.ui.components.YsBannerTone
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsConfirmDialog
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsInlineBanner
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsRows
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsStatusPill
import com.yousheng.live.ui.components.YsSwitchRow
import java.util.UUID

/**
 * 主播设定（更多 → 直播）：一句话介绍 → AI 填档案；档案字段可改，顶栏「保存」只在改过且合法时可用（v0.4.5）；
 * 另有 AI 生成知识库初稿 / 解读风格 / 一键编排方案，结果先进草稿区，确认后入库。
 */
@Composable
fun ProfileScreen(onBack: () -> Unit, onOpenKnowledge: () -> Unit, onOpenAiSettings: () -> Unit, vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory())) {
    val profile by vm.profile.collectAsState()
    val configured by vm.configured.collectAsState()
    val busy by vm.busy.collectAsState()
    val draft by vm.draft.collectAsState()
    val knowledgeDraft by vm.knowledgeDraft.collectAsState()
    val styleDraft by vm.styleDraft.collectAsState()
    val planDraft by vm.planDraft.collectAsState()
    val categories by vm.categories.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }

    // 一句话 AI 填写的输入与未保存的档案草稿都进 SavedStateHandle：旋转、进程被回收后重建都原样回来（第二十轮审查）
    var sentence by rememberSaveable { mutableStateOf("") }
    var draftJson by rememberSaveable { mutableStateOf<String?>(null) }
    var form by remember { mutableStateOf(draftJson?.let(BroadcasterProfile::decode) ?: profile.normalized()) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmBack by remember { mutableStateOf(false) }
    var deleteStage by remember { mutableStateOf<Int?>(null) }
    // 没定义过阶段时给通用四段（不含主题词、不绑栏目），保存时一并写进档案；库里那份只在没有未保存草稿时覆盖表单
    LaunchedEffect(profile) { if (draftJson == null) form = profile.normalized() }
    LaunchedEffect(form) { draftJson = if (form != profile.normalized()) BroadcasterProfile.encode(form) else null }
    // AI 草稿到达：直接填进表单，使用者改完再保存
    LaunchedEffect(draft) {
        val d = draft ?: return@LaunchedEffect
        form = d.profile
        if (d.knowledge.isNotEmpty()) vm.knowledgeDraft.value = d.knowledge
        if (d.styles.isNotEmpty()) vm.styleDraft.value = d.styles
    }
    // 改过没保存就返回（顶栏箭头、系统返回键、返回手势）都要确认，与素材 / 方案 / 栏目编辑页同口径
    val dirty = form != profile.normalized()
    // 本地校验（v0.4.5）：主播名 / 阶段名超长不再静默截断，就地提示并禁用保存
    val rules = ProfileFormRules.validate(form.name, form.stages)
    BackHandler(enabled = dirty) { confirmBack = true }

    YsScaffold(
        title = "主播设定",
        onBack = { if (dirty) confirmBack = true else onBack() },
        snackbarHost = { SnackbarHost(snackbar) },
        actions = { TextAction("保存", { vm.save(form) }, enabled = !busy && rules.canSave && dirty) },
    ) { padding ->
        YsScrollColumn(padding) {
            // 未保存提示放内容第一项：改主播名 / 阶段名时首屏就能看见（顶栏「保存」同时由灰变金）
            if (dirty) YsInlineBanner("有未保存的修改：点右上角「保存」生效", YsBannerTone.Info)
            if (!configured) {
                YsCard {
                    Text("还没配置 AI 服务", style = YsCardTitleStyle(), color = MaterialTheme.colorScheme.onSurface)
                    Text("AI 帮你填档案、写知识库、定风格、排节目都需要一个云端大模型。填一次服务地址和 Key 就行。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    YsPrimaryButton("去 AI 设置", onOpenAiSettings)
                }
            }
            YsCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("一句话介绍自己", style = YsCardTitleStyle(), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    YsHelpTip("不用通顺、不用专业，说说你是谁、直播卖什么或做什么、观众是什么人，AI 帮你整理成主播档案")
                }
                YsField(sentence, { sentence = it }, "例如：我叫小雅，做手工银饰十年了，边打边聊，观众多是喜欢手作的上班族", singleLine = false, maxLines = 5, label = "你是谁、做什么、观众是谁")
                YsPrimaryButton(if (busy) "AI 正在填…" else "AI 帮我填", { vm.aiFill(sentence) }, enabled = sentence.isNotBlank() && !busy && configured)
                draft?.let { d ->
                    if (d.categories.isNotEmpty()) {
                        Text("顺便建议的栏目", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            d.categories.take(3).forEach { c -> YsPill(c.name, selected = true, onClick = {}, soft = true) }
                        }
                        YsSecondaryButton("把这 " + d.categories.size + " 个栏目加进栏目库", { vm.addCategories(d.categories) })
                    }
                    if (d.planTheme.isNotBlank()) Text("节目主题建议：" + d.planTheme, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            YsCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("主播档案", style = YsCardTitleStyle(), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    YsHelpTip("生成播讲稿、排节目、定风格都按这份档案来；没写的就不提")
                }
                YsField(form.name, { form = form.copy(name = it) }, "小筑", label = "主播名（最多 " + ProfileFormRules.NAME_MAX + " 个字）")
                rules.nameError?.let { YsInlineBanner(it, YsBannerTone.Error) }
                YsField(form.topics.joinToString("、"), { form = form.copy(topics = it.split('、', ',', '，').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) }, "手工银饰、耳环定制", singleLine = true, label = "直播主题 / 产品（逗号隔开，可多个）")
                YsField(form.background, { form = form.copy(background = it) }, "做了十年手工银饰，从爱好变成职业……", singleLine = false, maxLines = 5, label = "背景介绍")
                YsField(form.specialties.joinToString("、"), { form = form.copy(specialties = it.split('、', ',', '，').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) }, "焊接、镶嵌、聊聊材料真假", singleLine = true, label = "特长 / 拿手话题")
                YsField(form.tone, { form = form.copy(tone = it) }, "温柔慢聊，偶尔幽默", singleLine = false, maxLines = 2, label = "语气与风格")
                YsField(form.audience, { form = form.copy(audience = it) }, "25–40 岁、对这个主题感兴趣的普通人", singleLine = false, maxLines = 2, label = "观众是谁")
                YsField(form.avoid.joinToString("、"), { form = form.copy(avoid = it.split('、', ',', '，').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) }, "竞品、政治、价格以外的隐私", singleLine = true, label = "不要提到的")
                YsSecondaryButton("清空档案", { confirmReset = true }, enabled = !profile.isDefault, danger = true)
                    if (confirmReset) YsConfirmDialog(
                        title = "清空主播档案？", text = "主播名、主题、背景、语气、观众和直播阶段全部回到默认的「小筑 · 葫芦手作」；已生成的方案、素材、风格与知识库不动。",
                        confirmLabel = "清空", onConfirm = { confirmReset = false; vm.resetToDefault() }, onDismiss = { confirmReset = false },
                    )
                Text("预览：" + form.personaBlock().replace("\n", " / "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }

            // 直播阶段：首页的「直播阶段」胶囊来自这里；默认通用四段，可改名称、偏向栏目、多留白
            YsCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("直播阶段", style = YsCardTitleStyle(), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    YsHelpTip("直播中可随时切换的阶段（首页胶囊，或说「切到正题阶段」）。每个阶段可以偏向几个栏目（调高它们在当前方案里的比重），也可以多留白；改完点右上角「保存」。")
                }
                form.stages.forEachIndexed { i, st ->
                    StageEditor(
                        st = st,
                        labelError = rules.stageErrors[i],
                        categories = categories,
                        onChange = { next -> form = form.copy(stages = form.stages.toMutableList().also { it[i] = next }) },
                        onDelete = if (form.stages.size > 1) ({ deleteStage = i }) else null,
                    )
                }
                YsSecondaryButton("添加阶段", {
                    form = form.copy(stages = form.stages + StageRule("st-" + UUID.randomUUID().toString().take(6), "新阶段", emptyList(), ""))
                }, modifier = Modifier.fillMaxWidth())
            }
            deleteStage?.let { i ->
                YsConfirmDialog(
                    title = "删除阶段「" + form.stages.getOrNull(i)?.label.orEmpty() + "」？",
                    text = "删掉后首页的直播阶段胶囊少一个；点右上角「保存」才生效，返回不保存可以撤销。",
                    onConfirm = { form = form.copy(stages = form.stages.filterIndexed { j, _ -> j != i }); deleteStage = null },
                    onDismiss = { deleteStage = null },
                )
            }

            YsCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("AI 帮你准备内容", style = YsCardTitleStyle(), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    YsHelpTip("按上面的档案生成，结果先给你过目，确认后才会用到直播里")
                }
                YsSecondaryButton("生成知识库初稿", { vm.aiKnowledge() }, enabled = !busy && configured, modifier = Modifier.fillMaxWidth())
                YsSecondaryButton("生成解读风格", { vm.aiStyles() }, enabled = !busy && configured, modifier = Modifier.fillMaxWidth())
                YsSecondaryButton("一键编排节目方案", { vm.aiPlan() }, enabled = !busy && configured, modifier = Modifier.fillMaxWidth())
                if (knowledgeDraft.isNotEmpty()) {
                    Text("知识库初稿（" + knowledgeDraft.size + " 条，入库后待确认）", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    YsRows { knowledgeDraft.forEach { k -> YsRow(title = k.title, subtitle = k.content, icon = Icons.Rounded.Face) } }
                    YsPrimaryButton("加入知识库", { vm.applyKnowledge(knowledgeDraft) })
                    YsSecondaryButton("去知识库核对", onOpenKnowledge)
                }
                if (styleDraft.isNotEmpty()) {
                    Text("解读风格（" + styleDraft.size + " 个）", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    YsRows { styleDraft.forEach { s -> YsRow(title = s.title, subtitle = s.prompt) } }
                    YsPrimaryButton("加入知识库（风格）", { vm.applyStyles(styleDraft) })
                }
                planDraft?.let { p ->
                    Text("节目方案草案", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    YsRows {
                        YsRow(title = p.name, subtitle = p.description)
                        p.segments.forEach { s ->
                            val cat = categories.firstOrNull { it.id == s.categoryId }?.name ?: s.categoryId
                            YsRow(title = cat, value = if (s.unit.name == "MINUTES") s.value.toString() + " 分钟" else s.value.toString() + " 条")
                        }
                    }
                    YsPrimaryButton("保存这个方案", { vm.applyPlan() })
                    YsSecondaryButton("不要了", { vm.discardPlan() })
                }
            }
            if (busy) YsStatusPill("AI 正在生成，通常十几秒", live = true)
        }
    }
    if (confirmBack) YsConfirmDialog(
        title = "放弃未保存的修改？", text = "主播档案和直播阶段的改动不会保存。", confirmLabel = "放弃",
        onConfirm = { confirmBack = false; onBack() }, onDismiss = { confirmBack = false },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StageEditor(st: StageRule, labelError: String?, categories: List<Category>, onChange: (StageRule) -> Unit, onDelete: (() -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                YsField(st.label, { onChange(st.copy(label = it)) }, "阶段名", label = "阶段名（最多 " + ProfileFormRules.STAGE_LABEL_MAX + " 个字）")
                labelError?.let { YsInlineBanner(it, YsBannerTone.Error) }
            }
            if (onDelete != null) TextAction("删除", onClick = onDelete, danger = true)
        }
        YsField(st.note, { onChange(st.copy(note = it)) }, "这一阶段想怎么播（可选）", label = "提示")
        if (categories.isNotEmpty()) {
            Text("偏向的栏目（可不选）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                categories.forEach { c ->
                    val on = c.id in st.categories
                    YsPill(c.name, selected = on, onClick = { onChange(st.copy(categories = if (on) st.categories - c.id else st.categories + c.id)) })
                }
            }
        }
        YsSwitchRow("多留白", "这个阶段多留白，少打断手上的事", st.moreSilence, { onChange(st.copy(moreSilence = it)) })
    }
}

/** 没定义过阶段时补通用四段：表单、草稿比对都用归一化后的档案 */
private fun BroadcasterProfile.normalized() = if (stages.isEmpty()) copy(stages = StageRules.DEFAULTS) else this
