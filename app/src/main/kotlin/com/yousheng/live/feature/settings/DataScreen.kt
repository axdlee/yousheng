package com.yousheng.live.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.BackupManager
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.engine.command.Command
import com.yousheng.live.engine.ai.AiJobRunner
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import com.yousheng.live.ui.components.YsPill
import kotlinx.coroutines.flow.map

/** 数据管理（PRD 470）：备份/恢复（不含 Key）、缓存空间、清理、重置；版本随备份 meta 走。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DataScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mgr = remember { BackupManager(ctx, AppGraph.settings) }
    var cache by remember { mutableStateOf(0L) }
    var msg by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { cache = withContext(Dispatchers.IO) { mgr.cacheBytes() } }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let { u -> scope.launch { runCatching { val out = ctx.contentResolver.openOutputStream(u) ?: error("打不开目标文件（换个位置再试）"); out.use { mgr.exportTo(it) } }.onSuccess { msg = "已备份到 " + displayName(ctx, u) }.onFailure { msg = "备份失败：" + it.message } } }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { u -> scope.launch { ctx.contentResolver.openInputStream(u)?.use { ins -> val r = mgr.restoreFrom(ins); msg = r.fold({
                    val ok = "已恢复（schema " + it.schemaVersion + "，导出于 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(it.exportedAt)) + "）；备份不含 Key 与遥控配对，本机已有的保持不变"
                    PlaybackLink.info(ok)
                    // 库已整体换掉：各页面 ViewModel 不能再拿着旧库，交给 MainActivity 按次数重建导航并退回首页（提示走首页金色条）
                    AppGraph.resetEpoch.value += 1
                    msg = ok
                    ok }, { "恢复失败：" + it.message }) } } }
    }
    val cs = MaterialTheme.colorScheme

    YsScaffold(title = "数据管理", onBack = onBack) { padding ->
        YsScrollColumn(padding) {
            YsCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("备份与恢复", style = YsCardTitleStyle())
                    Spacer(Modifier.width(6.dp))
                    YsHelpTip("备份包含素材、方案、知识库、播放历史，以及主播档案、多音字规则、引擎与语音等非敏感偏好；不含 API Key、AI 服务商与云端 TTS 配置、遥控配对。恢复会覆盖当前数据")
                }
                // 同清理 / 重置：窄屏大字号下叠成整行（1.3× 360dp 曾省略成「备份到…」「从文件…」，第十四轮）
                com.yousheng.live.ui.components.YsButtonRow(
                    left = { m -> YsSecondaryButton("备份到文件", onClick = { exportLauncher.launch("yousheng-backup-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".zip") }, icon = Icons.Rounded.Upload, modifier = m, fill = true) },
                    right = { m -> YsSecondaryButton("从文件恢复", onClick = { confirm = "恢复" }, icon = Icons.Rounded.Download, modifier = m, fill = true) },
                )
                if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodyMedium, color = if (msg.contains("失败")) cs.error else cs.primary)
            }
            YsCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("缓存空间：" + cache / 1024 / 1024 + " MB", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), modifier = Modifier.alignByBaseline())
                    YsHelpTip("已合成音频与临时文件；不含模型")
                }
                // PRD F-13 LRU 淘汰：超过上限按最久未用自动删，当前播讲与接下来几条不动（第九轮审计）
                val capFlow = remember { AppGraph.settings.settings.map { it.audioCacheMaxMb } }
                val cacheCap by capFlow.collectAsState(initial = 2048)
                Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Text("缓存上限", style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1024, 2048, 4096, 8192, 0).forEach { mb ->
                            YsPill(text = if (mb <= 0) "不限" else (mb / 1024).toString() + " GB", selected = cacheCap == mb, onClick = { scope.launch { AppGraph.settings.setAudioCacheMaxMb(mb) } })
                        }
                    }
                }
                // 窄屏 / 大字号下两个按钮放不下就上下叠成整行（此前 FlowRow 把第二枚压成「从文件…」）
                com.yousheng.live.ui.components.YsButtonRow(
                    left = { m -> YsSecondaryButton("清理缓存", onClick = { confirm = "清理缓存" }, modifier = m, fill = true) },
                    right = { m -> YsSecondaryButton("重置全部数据", onClick = { confirm = "重置" }, icon = Icons.Rounded.DeleteOutline, modifier = m, fill = true, danger = true) },
                )
            }
        }
    }
    if (confirm.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { confirm = "" },
            title = { Text(when (confirm) { "重置" -> "重置全部数据？"; "恢复" -> "从备份恢复？"; else -> confirm }) },
            // 真机 12-20：恢复对话框把「恢复会覆盖当前数据，继续？」又套进「确定执行「…」？」，变成一句话问两遍
            text = { Text(when (confirm) {
                "重置" -> "删除所有素材、方案、历史与设置（含 Key），恢复到首次安装状态；内置模型与本地克隆音色保留。此操作不可撤销，建议先备份。"
                "恢复" -> "选一个备份文件，用它覆盖当前的素材、方案、知识库、播放历史与偏好（含主播档案、多音字规则、引擎参数）。备份里不含 API Key、AI 服务商与云端 TTS 配置、遥控配对，这些保持不变。"
                else -> "删除已合成的音频与临时文件；下次播放时重新合成，不影响素材和设置。"
            }) },
            confirmButton = {
                val reset = confirm == "重置"
                TextAction("确定", {
                    val which = confirm; confirm = ""
                    scope.launch {
                        // 2026-12-21 闭环审计 B2：这三个操作会删音频文件或换数据库，执行前先停播（会话/队列不能指向旧库）
                        val wasPlaying = haltPlaybackIfRunning()
                        if (PlaybackLink.isAttached && !wasPlaying) {
                            msg = "未能停止当前播讲，未执行「" + which + "」"
                            return@launch
                        }
                        // 数据库/音频变更前取消后台 AI 作业，避免旧作业完成后把数据写回。
                        AiJobRunner.cancelAllAndWait()
                        when (which) {
                            "清理缓存" -> {
                                cache -= withContext(Dispatchers.IO) { mgr.clearCache() }
                                if (wasPlaying) msg = "已停止播讲并清理缓存，点「开始」可重新播讲"
                            }
                            "恢复" -> importLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                            "重置" -> withContext(Dispatchers.IO) {
                                AppGraph.settings.clearAll()
                                val target = ctx.getDatabasePath(com.yousheng.live.core.data.db.YouShengDatabase.NAME)
                                AppGraph.rebuildDb { close -> close(); target.delete(); java.io.File(target.absolutePath + "-wal").delete(); java.io.File(target.absolutePath + "-shm").delete() }
                                ctx.cacheDir.deleteRecursively(); java.io.File(ctx.filesDir, "audio").deleteRecursively()
                                // 用户导入的音乐文件、克隆参考音频也是用户数据，重置一并清；内置底乐随后从 APK 补回
                                java.io.File(ctx.filesDir, "music").deleteRecursively(); java.io.File(ctx.filesDir, "voices").deleteRecursively()
                                // 内置模型属于安装包、不是用户数据：重置不动 filesDir/models；万一有缺失按 APK 清单补回（debug 包没有内置模型）
                                if (com.yousheng.live.BuildConfig.BUNDLE_MODELS) com.yousheng.live.engine.model.BundledModels.ensure(ctx)
                                // 通知界面：引导页回到欢迎、返回栈回首页（否则会复用上一次引导的「已完成」进度）
                                AppGraph.resetEpoch.value += 1
                            }
                        }
                    }
                }, danger = reset)
            },
            dismissButton = { TextAction("取消", { confirm = "" }, color = cs.onSurface) },
        )
    }
}

/** 播讲中执行清理缓存/恢复/重置前先停播：走同一条命令通道，返回时会话已结束、播放器已释放。未在播讲返回 false。 */
private suspend fun haltPlaybackIfRunning(): Boolean {
    if (!PlaybackLink.isAttached) return false
    val r = runCatching { PlaybackLink.dispatch(Command(CommandAction.STOP, CommandSource.UI)) }.getOrNull()
    return r?.status == CommandStatus.APPLIED
}

/** SAF 地址的 lastPathSegment 是 "msf:17" 这种内部编号，给人看的要用显示名。 */
private fun displayName(ctx: android.content.Context, u: android.net.Uri): String = runCatching {
    ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull() ?: u.lastPathSegment.orEmpty()
