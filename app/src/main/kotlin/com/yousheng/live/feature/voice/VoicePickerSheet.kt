package com.yousheng.live.feature.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.VoiceCatalog
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsEmpty
import com.yousheng.live.ui.components.YsPrimaryButton

/** 一行音色：名字 / 原名与归属 / 可用性 */
data class VoiceEntry(val profile: VoiceProfile, val meta: VoiceCatalog.Meta, val reason: String?) {
    val usable: Boolean get() = reason == null
}

/** 按当前设置算出每个音色能不能用；本地与云端分组，组内保持目录顺序 */
@Composable
fun rememberVoiceEntries(voices: List<VoiceProfile>, ttsEngine: String): List<VoiceEntry> {
    val context = LocalContext.current
    val cloud by AppGraph.settings.cloudTts.collectAsState(initial = com.yousheng.live.engine.tts.CloudTtsConfig())
    val bundle by com.yousheng.live.engine.model.BundledModels.progress.collectAsState()
    val localReady = remember(voices, bundle.running, bundle.finished) { ZipVoiceTtsEngine.isModelReady(context) }
    return remember(voices, ttsEngine, cloud.isConfigured, localReady) {
        voices.map { v ->
            val m = VoiceCatalog.meta(v)
            val localUsable = m.family != VoiceCatalog.FAMILY_LOCAL || VoiceCatalog.isLocalSample(v.id) || ZipVoiceTtsEngine.voiceUsable(context, v.id)
            VoiceEntry(v, m, VoiceCatalog.unavailableReason(v, ttsEngine, localReady, cloud.isConfigured, localUsable))
        }.sortedWith(compareBy({ it.meta.family != VoiceCatalog.FAMILY_LOCAL }, { it.meta.sample }, { it.meta.name }))
    }
}

/**
 * 音色选择抽屉（原生 App 的选择器形态）：分组列出本地 / 云端音色，不能用置灰并写明原因；
 * 顶部「管理音色」直达音色管理页（克隆 / 导入 / 试听）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerSheet(
    title: String,
    entries: List<VoiceEntry>,
    selectedId: String?,
    allowNone: Boolean,
    onPick: (String) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val cs = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = cs.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 6.dp, bottom = 16.dp).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = YsCardTitleStyle())
                    Text("本地音色离线可用；云端音色需网络与 API Key", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
                TextAction("管理音色", onManage)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).padding(top = 8.dp)) {
                if (allowNone) item("none") { PickRow("无", "全部用主音色", null, selectedId.isNullOrEmpty(), true, { onPick("") }) }
                if (entries.none { it.usable && it.meta.family == VoiceCatalog.FAMILY_LOCAL }) item("local-empty") {
                    YsEmpty("还没有本地音色：录 12 秒或选一段音频就能克隆一个（离线可用）")
                }
                val groups = listOf(
                    VoiceCatalog.FAMILY_LOCAL to "本地 · ZipVoice",
                    VoiceCatalog.FAMILY_CLOUD to "云端 · CosyVoice2",
                )
                groups.forEach { (family, label) ->
                    val list = entries.filter { it.meta.family == family }
                    if (list.isNotEmpty()) {
                        item("h-" + family) {
                            Text(label, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.sp), color = cs.primary, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                        }
                        items(list, key = { it.profile.id }) { e ->
                            PickRow(e.meta.name, e.meta.original?.let { "原名 " + it }, e.meta.note, selectedId == e.profile.id, e.usable, { onPick(e.profile.id) }, e.reason)
                            HorizontalDivider(color = LineSubtle)
                        }
                    }
                }
            }
            if (entries.none { it.usable }) YsPrimaryButton("去克隆一个本地音色", icon = Icons.Outlined.RecordVoiceOver, onClick = onManage, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

@Composable
private fun PickRow(name: String, sub: String?, note: String?, selected: Boolean, usable: Boolean, onClick: () -> Unit, reason: String? = null) {
    val cs = MaterialTheme.colorScheme
    val subText = listOfNotNull(sub?.takeIf { it.isNotBlank() }, note).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = usable, onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VoiceAvatar(name, dim = !usable)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, lineHeight = 22.sp), color = cs.onSurface.copy(alpha = if (usable) 1f else 0.5f))
            if (subText.isNotBlank()) Text(subText, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp), color = cs.onSurfaceVariant, maxLines = 2)
            if (reason != null) Text(reason, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp), color = cs.error, maxLines = 2)
        }
        Spacer(Modifier.width(8.dp))
        if (selected) Icon(Icons.Outlined.Check, contentDescription = "已选", tint = cs.primary, modifier = Modifier.size(20.dp))
    }
}

/** 音色头像：名字首字 + 金字深底（示例音色用描边空心） */
@Composable
fun VoiceAvatar(name: String, dim: Boolean = false, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.size(40.dp).background(cs.primary.copy(alpha = if (dim) 0.18f else 0.22f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(name.take(1), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = if (dim) cs.onSurfaceVariant else cs.primary)
    }
}