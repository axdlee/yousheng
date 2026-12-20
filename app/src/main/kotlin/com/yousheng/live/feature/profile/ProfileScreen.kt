package com.yousheng.live.feature.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsRows
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsStatusPill

/**
 * 主播设定（更多 → 直播）：一句话介绍 → AI 填档案；档案字段可改可存；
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
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }

    var sentence by remember { mutableStateOf("") }
    var form by remember { mutableStateOf(profile) }
    LaunchedEffect(profile) { form = profile }
    // AI 草稿到达：直接填进表单，使用者改完再保存
    LaunchedEffect(draft) {
        val d = draft ?: return@LaunchedEffect
        form = d.profile
        if (d.knowledge.isNotEmpty()) vm.knowledgeDraft.value = d.knowledge
        if (d.styles.isNotEmpty()) vm.styleDraft.value = d.styles
    }

    YsScaffold(title = "主播设定", onBack = onBack, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        YsScrollColumn(padding) {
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
                YsField(form.name, { form = form.copy(name = it.take(12)) }, "小筑", label = "主播名")
                YsField(form.topics.joinToString("、"), { form = form.copy(topics = it.split('、', ',', '，').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) }, "手工银饰、耳环定制", singleLine = false, maxLines = 2, label = "直播主题 / 产品（逗号隔开，可多个）")
                YsField(form.background, { form = form.copy(background = it) }, "做了十年手工银饰，从爱好变成职业……", singleLine = false, maxLines = 5, label = "背景介绍")
                YsField(form.specialties.joinToString("、"), { form = form.copy(specialties = it.split('、', ',', '，').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) }, "焊接、镶嵌、聊聊材料真假", singleLine = false, maxLines = 2, label = "特长 / 拿手话题")
                YsField(form.tone, { form = form.copy(tone = it) }, "温柔慢聊，偶尔幽默", singleLine = false, maxLines = 2, label = "语气与风格")
                YsField(form.audience, { form = form.copy(audience = it) }, "25–40 岁、喜欢手作的上班族", singleLine = false, maxLines = 2, label = "观众是谁")
                YsField(form.avoid.joinToString("、"), { form = form.copy(avoid = it.split('、', ',', '，').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }) }, "竞品、政治、价格以外的隐私", singleLine = false, maxLines = 2, label = "不要提到的")
                YsPrimaryButton("保存档案", { vm.save(form) }, enabled = !busy)
                YsSecondaryButton("恢复默认（" + BroadcasterProfile.DEFAULT.topicLine() + "）", { vm.resetToDefault() }, enabled = !profile.isDefault)
                Text("预览：" + form.personaBlock().replace("\n", " / "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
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
                    YsRows { knowledgeDraft.forEach { k -> YsRow(title = k.title, subtitle = k.content, icon = Icons.Outlined.Face) } }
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
                            val cat = vm.categories.collectAsState().value.firstOrNull { it.id == s.categoryId }?.name ?: s.categoryId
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
}