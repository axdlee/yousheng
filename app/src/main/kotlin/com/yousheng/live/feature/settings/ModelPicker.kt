package com.yousheng.live.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsRow

/** 从拉取到的模型列表里选一个（AI 设置页三个模型字段与首次引导共用）；模型多时可直接搜，空态给明确出路。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(models: List<String>, current: String, title: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = remember(models, query) { models.filter { query.isBlank() || it.contains(query, ignoreCase = true) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val keyboard = LocalSoftwareKeyboardController.current
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                TextAction("取消", onClick = { keyboard?.hide(); onDismiss() })
            }
            Text(
                models.size.toString() + " 个模型" + if (current.isNotBlank()) " · 当前 " + current else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            YsField(value = query, onValueChange = { query = it }, placeholder = "搜模型名", singleLine = true)
            Spacer(Modifier.height(6.dp))
            if (shown.isEmpty()) {
                if (models.isEmpty()) {
                    YsEmptyGuide(
                        title = "列表还是空的",
                        text = "先关闭这个窗口，点模型下方的「拉取模型列表」从服务商获取可选模型。",
                        secondary = "关闭" to { keyboard?.hide(); onDismiss() },
                    )
                } else {
                    YsEmptyGuide(
                        title = "没找到含「" + query.trim().take(20) + "」的模型",
                        text = "换个关键词试试，或者清空搜索看全部 " + models.size + " 个模型。",
                        secondary = "清空搜索" to { query = "" },
                    )
                }
            } else {
                // 键盘弹起时只拿剩余空间，避免固定 460dp 列表被软键盘盖住点不到
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 460.dp)) {
                    items(shown, key = { it }) { m ->
                        YsRow(title = m, onClick = { keyboard?.hide(); onPick(m) }, value = if (m == current) "当前" else null, showChevron = false)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
