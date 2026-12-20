package com.yousheng.live.feature.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.model.Category
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.theme.GoldPrimary

private fun Category.hasRules(): Boolean = listOf(purpose, defaultLength, tone, pace, voiceHint, musicHint, originalRatio, factRule, forbidden, example).any { it.isNotBlank() }

/** 栏目管理列表：每个栏目一行，点进去编辑规则；右上角新建。 */
@Composable
fun CategoryListScreen(
    onBack: () -> Unit,
    onEdit: (String?) -> Unit,
    vm: CategoryViewModel = viewModel(factory = CategoryViewModel.factory()),
) {
    val categories by vm.categories.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }
    YsScaffold(title = "栏目管理", onBack = onBack, snackbarHost = { SnackbarHost(snackbar) }, actions = {
        TextAction("新建", onClick = { onEdit(null) })
    }) { padding ->
        YsScrollColumn(padding) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("每个栏目可以定内容目的、长度、语气、语速、音色、音乐、原创比例、重复冷却、事实规则、禁止内容和示例；AI 写稿与选底乐会按这些来。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                YsHelpTip("留空的项沿用引擎按栏目类型的默认值。内置栏目也能改规则，只是不能删。")
            }
            YsCard {
                categories.forEachIndexed { i, c ->
                    if (i > 0) androidx.compose.material3.HorizontalDivider(color = com.yousheng.live.ui.components.LineSubtle)
                    YsRow(
                        title = c.name,
                        subtitle = c.description.ifBlank { "（没有说明）" },
                        value = if (c.hasRules()) "已定规则" else "默认规则",
                        onClick = { onEdit(c.id) },
                    )
                }
            }
        }
    }
}

/** 栏目编辑：基础信息 + 生成规则；「AI 补全规则」只填空着的字段，保存前都是草稿。 */
@Composable
fun CategoryEditScreen(
    categoryId: String?,
    onBack: () -> Unit,
    vm: CategoryViewModel = viewModel(factory = CategoryViewModel.factory()),
) {
    var form by remember { mutableStateOf(CategoryViewModel.Form(categoryId, "", "", "7", "", "", "", "", "", "", "", "", "", "", false)) }
    var loaded by remember { mutableStateOf(false) }
    val busy by vm.busy.collectAsState()
    val aiOk by vm.aiConfigured.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(categoryId) { form = vm.load(categoryId); loaded = true }
    YsScaffold(title = if (categoryId == null) "新建栏目" else "编辑栏目", onBack = onBack, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        YsScrollColumn(padding) {
            if (!loaded) return@YsScrollColumn
            YsCard {
                Text("基础", style = com.yousheng.live.ui.components.YsCardTitleStyle())
                InField("栏目名（2–6 字）") { YsField(form.name, { form = form.copy(name = it) }, "如 手作常识") }
                InField("一句话说明") { YsField(form.description, { form = form.copy(description = it) }, "这个栏目讲什么、给谁听", maxLines = 2) }
                InField("重复冷却（天）") {
                    YsField(form.cooldownDays, { form = form.copy(cooldownDays = it.filter { c -> c.isDigit() }) }, "7")
                    Text("同一条素材多少天内不重复播；库存不足时会放宽而不是生成伪内容。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            YsCard {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("生成规则", style = com.yousheng.live.ui.components.YsCardTitleStyle(), modifier = Modifier.weight(1f))
                    YsHelpTip("这些规则会进 AI 写稿的提示词；音乐提示还会用来选底乐。不确定的留空即可。")
                }
                if (aiOk) {
                    YsSecondaryButton(if (busy) "AI 补全中…" else "AI 补全规则", enabled = !busy && form.name.isNotBlank(), icon = Icons.Outlined.AutoAwesome, onClick = { vm.aiFill(form) { form = it } })
                }
                InField("内容目的") { YsField(form.purpose, { form = form.copy(purpose = it) }, "如 让观众学会一个打磨小常识", maxLines = 2) }
                InField("默认长度（字，区间）") { YsField(form.defaultLength, { form = form.copy(defaultLength = it) }, "如 500-900") }
                InField("语气") { YsField(form.tone, { form = form.copy(tone = it) }, "如 温和、像老朋友聊天", maxLines = 2) }
                InField("语速") { YsField(form.pace, { form = form.copy(pace = it) }, "如 慢 / 中速 / 稍快") }
                InField("音色") { YsField(form.voiceHint, { form = form.copy(voiceHint = it) }, "如 女声、偏暖", maxLines = 2) }
                InField("音乐") { YsField(form.musicHint, { form = form.copy(musicHint = it) }, "如 古风 / 轻音乐；底乐会按这个挑") }
                InField("原创比例") { YsField(form.originalRatio, { form = form.copy(originalRatio = it) }, "如 七成自己写、三成引用", maxLines = 2) }
                InField("事实规则") { YsField(form.factRule, { form = form.copy(factRule = it) }, "如 不编价格和承诺，讲不清就说要查", maxLines = 2) }
                InField("禁止内容（顿号分隔）") { YsField(form.forbidden, { form = form.copy(forbidden = it) }, "如 医疗建议、竞品贬低", maxLines = 2) }
                InField("示例") { YsField(form.example, { form = form.copy(example = it) }, "一句示例开头，给 AI 对味用", maxLines = 2) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                if (categoryId != null && !form.builtin) {
                    YsSecondaryButton("删除", enabled = !busy, onClick = { vm.delete(categoryId, onBack) }, modifier = Modifier.weight(1f), fill = true)
                }
                YsPrimaryButton("保存", enabled = !busy && form.name.isNotBlank(), onClick = { vm.save(form, onBack) }, modifier = Modifier.weight(2f))
            }
        }
    }
}
