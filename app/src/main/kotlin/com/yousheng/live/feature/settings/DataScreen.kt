package com.yousheng.live.feature.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.BackupManager
import com.yousheng.live.core.model.CommandAction
import com.yousheng.live.core.model.CommandSource
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.engine.ai.AiJobRunner
import com.yousheng.live.engine.command.Command
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.YsBannerTone
import com.yousheng.live.ui.components.YsButtonRow
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsConfirmDialog
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsInlineBanner
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 数据管理（PRD 470）：备份/恢复（不含 Key）、缓存空间、清理、重置。
 * 体验铁律（2026-12-24 对齐克隆面板）：
 * 1. 点「从文件恢复」绝不先停播——先选文件并做只读预检（integrity_check + meta），通过并给用户看清内容摘要二次确认后才停播换库；取消选文件或取消确认零副作用。
 * 2. 每张卡片的结果/错误提示就写在对应卡片内（修掉旧版清理缓存提示写进上面卡片用户看不见的 Bug），清理后用真实重算的 cacheBytes 显示，永不为负。
 * 3. 重置确认文案如实告知会删 Key、导入音乐与本地克隆参考音频，不再写「本地克隆音色保留」误导用户。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DataScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mgr = remember { BackupManager(ctx, AppGraph.settings) }
    val cs = MaterialTheme.colorScheme

    var cache by remember { mutableStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("正在处理…") }
    var confirm by remember { mutableStateOf("") } // "重置" / "清理缓存"
    var backupMsg by remember { mutableStateOf("") }
    var backupTone by remember { mutableStateOf(YsBannerTone.Info) }
    var cacheMsg by remember { mutableStateOf("") }
    var cacheTone by remember { mutableStateOf(YsBannerTone.Info) }
    var cacheResumeHint by remember { mutableStateOf(false) }
    /** 预检通过的待恢复备份：Pair(临时 zip 文件, Meta) */
    var pendingRestore by remember { mutableStateOf<Pair<File, BackupManager.Meta>?>(null) }

    LaunchedEffect(Unit) { cache = withContext(Dispatchers.IO) { mgr.cacheBytes() } }

    fun setBackupResult(text: String, ok: Boolean) { backupMsg = text; backupTone = if (ok) YsBannerTone.Success else YsBannerTone.Error }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true; busyText = "正在打包素材、方案、偏好与参考音频…"
                val name = displayName(ctx, uri)
                val r = runCatching {
                    withContext(Dispatchers.IO) {
                        val out = ctx.contentResolver.openOutputStream(uri) ?: error("打不开目标文件（换个位置或换个文件夹再试）")
                        out.use { mgr.exportTo(it) }
                    }
                }
                busy = false
                r.onSuccess { setBackupResult("备份已存到「" + name + "」（不含 API Key，换手机后记得在新机重新填 Key）", true) }
                    .onFailure { setBackupResult("备份失败：" + (it.message ?: "写入文件时出错，请换个位置再试"), false) }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                // 这里只做拷贝与只读预检，不停播、不碰当前数据库
                busy = true; busyText = "正在检查备份文件是否完整、版本是否兼容（不会改动当前数据）…"
                val picked = File(ctx.cacheDir, "restore-pick.zip")
                val pickResult = runCatching {
                    withContext(Dispatchers.IO) {
                        picked.delete()
                        val ins = ctx.contentResolver.openInputStream(uri) ?: error("打不开这个文件")
                        ins.use { input ->
                            picked.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    total += n
                                    require(total <= 2L * 1024 * 1024 * 1024) { "文件超过 2 GB，不像是有声小筑的备份包" }
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        val res = mgr.inspect(picked).getOrThrow()
                        res to picked
                    }
                }
                busy = false
                pickResult.onSuccess { (m, f) -> pendingRestore = f to m }
                    .onFailure {
                        withContext(Dispatchers.IO) { picked.delete() }
                        setBackupResult("恢复前检查没通过：" + (it.message ?: "文件无法读取") + "。你的现有数据一点都没动过。", false)
                    }
            }
        }
    }

    YsScaffold(title = "数据管理", onBack = onBack) { padding ->
        YsScrollColumn(padding) {
            if (busy) {
                YsInlineBanner(text = busyText, tone = YsBannerTone.Progress)
            }
            YsCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("备份与恢复", style = YsCardTitleStyle())
                    Spacer(Modifier.width(6.dp))
                    YsHelpTip("备份包含素材、方案、栏目、知识库、播放历史，以及主播档案、多音字规则、引擎与语音等非敏感偏好；不含 API Key、云端好声音配置、遥控配对。恢复前会先自动校验文件完整性，确认后才会覆盖当前数据")
                }
                Text("建议换手机、大改方案前或升级前先备份一份到下载目录", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                YsButtonRow(
                    left = { m -> YsSecondaryButton("备份到文件", onClick = {
                        exportLauncher.launch("yousheng-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".zip")
                    }, enabled = !busy, icon = Icons.Rounded.Upload, modifier = m, fill = true) },
                    right = { m -> YsSecondaryButton("从文件恢复", onClick = {
                        backupMsg = ""
                        importLauncher.launch(arrayOf("*/*"))
                    }, enabled = !busy, icon = Icons.Rounded.Download, modifier = m, fill = true) },
                )
                if (backupMsg.isNotBlank()) {
                    YsInlineBanner(text = backupMsg, tone = backupTone, onDismiss = { backupMsg = "" })
                }
            }
            YsCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("缓存空间：" + DataRestoreUiText.sizeText(cache), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                    YsHelpTip("已合成的语音与临时试听文件；不含模型文件，也不含你的文字素材。清理缓存不会删除任何素材或方案。")
                }
                val capFlow = remember { AppGraph.settings.settings.map { it.audioCacheMaxMb } }
                val cacheCap by capFlow.collectAsState(initial = 2048)
                Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text("自动清理上限", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = cs.onSurface)
                    Text("缓存超过上限时自动清理最久没听的语音（正在播和接下来几条保留）", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1024, 2048, 4096, 8192, 0).forEach { mb ->
                            YsPill(text = if (mb <= 0) "不限" else (mb / 1024).toString() + " GB", selected = cacheCap == mb, enabled = !busy, onClick = { scope.launch { AppGraph.settings.setAudioCacheMaxMb(mb) } })
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                YsButtonRow(
                    left = { m -> YsSecondaryButton("清理缓存", onClick = { confirm = "清理缓存" }, enabled = !busy, modifier = m, fill = true) },
                    right = { m -> YsSecondaryButton("重置全部数据", onClick = { confirm = "重置" }, enabled = !busy, icon = Icons.Rounded.DeleteOutline, modifier = m, fill = true, danger = true) },
                )
                if (cacheMsg.isNotBlank()) {
                    YsInlineBanner(
                        text = cacheMsg, tone = cacheTone,
                        actionLabel = if (cacheResumeHint) "回首页继续听" else null,
                        onAction = if (cacheResumeHint) ({ AppGraph.resetEpoch.value += 1 }) else null,
                        onDismiss = { cacheMsg = ""; cacheResumeHint = false },
                    )
                }
            }
        }
    }

    // 预检通过后的二次确认：此时才告知会停播并覆盖，用户点了「停播并恢复」才真正动手
    pendingRestore?.let { (file, meta) ->
        YsConfirmDialog(
            title = "确认恢复这份备份？",
            text = DataRestoreUiText.backupSummary(meta) + "\n\n恢复后，备份里的素材、方案、栏目与偏好会覆盖本机当前内容（Key 与本机遥控配对保持不变）。如果你正在听节目，点「停播并恢复」才会暂停播讲；点「取消」什么都不会改。",
            confirmLabel = "停播并恢复", danger = true,
            onConfirm = {
                pendingRestore = null
                scope.launch {
                    busy = true; busyText = "正在停止播讲并恢复数据，请稍候（别退出或锁屏）…"
                    withContext(Dispatchers.IO) { file.length() } // touch
                    val wasPlaying = haltPlaybackIfRunning()
                    if (PlaybackLink.isAttached && !wasPlaying) {
                        busy = false
                        withContext(Dispatchers.IO) { file.delete() }
                        setBackupResult("没能停下当前的播讲，已取消恢复，你的数据没有改动。可以先回首页手动停止播讲后再恢复。", false)
                        return@launch
                    }
                    AiJobRunner.cancelAllAndWait()
                    val r = withContext(Dispatchers.IO) {
                        runCatching { file.inputStream().use { mgr.restoreFrom(it).getOrThrow() } }
                            .also { file.delete() }
                    }
                    busy = false
                    r.onSuccess { m ->
                        val ok = "已恢复备份（导出于 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(m.exportedAt)) + "），Key 沿用本机已保存的"
                        PlaybackLink.info(ok + "，点「开始」继续听")
                        // 库已整体换掉：回首页并按次数重建导航与 ViewModel，避免旧 VM 持有旧库连接
                        AppGraph.resetEpoch.value += 1
                    }.onFailure {
                        setBackupResult("恢复没成功，原数据保持不变：" + (it.message ?: "未知错误"), false)
                    }
                }
            },
            onDismiss = {
                val f = file
                pendingRestore = null
                scope.launch(Dispatchers.IO) { f.delete() }
            },
        )
    }

    if (confirm.isNotBlank()) {
        val isReset = confirm == "重置"
        YsConfirmDialog(
            title = if (isReset) "重置全部数据？" else "清理缓存？",
            text = if (isReset) {
                "这会删除本机的全部素材、方案、栏目、历史、设置（包括已保存的 API Key）、导入的音乐，以及本机克隆的参考音频，恢复到刚安装时的样子。\n\n已下载或内置的模型文件和 App 自带底乐会保留（不会重下模型）。操作不可撤销，建议先点「备份到文件」。"
            } else {
                "这会删除已合成的语音缓存和临时文件，释放存储空间；文字素材、方案、设置、底乐文件都不受影响。\n\n如果正在播讲，需要先停播再清理，清理完回首页点「开始」即可继续听。"
            },
            confirmLabel = if (isReset) "确认重置全部数据" else "清理缓存", danger = isReset,
            onConfirm = {
                val which = confirm; confirm = ""
                scope.launch {
                    busy = true
                    busyText = if (isReset) "正在清空本机数据并恢复初始状态…" else "正在停播并清理已合成语音…"
                    val wasPlaying = haltPlaybackIfRunning()
                    if (PlaybackLink.isAttached && !wasPlaying) {
                        busy = false
                        if (isReset) setBackupResult("没能停止当前播讲，未执行重置。请先回首页停止播讲。", false)
                        else { cacheMsg = "没能停止当前播讲，没有清理缓存。请先回首页停止播讲再试。"; cacheTone = YsBannerTone.Error; cacheResumeHint = false }
                        return@launch
                    }
                    AiJobRunner.cancelAllAndWait()
                    if (!isReset) {
                        val freed = withContext(Dispatchers.IO) { mgr.clearCache() }
                        val remain = withContext(Dispatchers.IO) { mgr.cacheBytes() }
                        cache = remain
                        cacheMsg = DataRestoreUiText.cleanCacheDone(freed, remain, wasPlaying)
                        cacheTone = YsBannerTone.Success
                        cacheResumeHint = wasPlaying
                        if (wasPlaying) PlaybackLink.info("缓存已清理，点「开始」继续听节目")
                        busy = false
                    } else {
                        val r = runCatching {
                            withContext(Dispatchers.IO) {
                                AppGraph.settings.clearAll()
                                val target = ctx.getDatabasePath(com.yousheng.live.core.data.db.YouShengDatabase.NAME)
                                AppGraph.rebuildDb { close ->
                                    close()
                                    target.delete()
                                    File(target.absolutePath + "-wal").delete()
                                    File(target.absolutePath + "-shm").delete()
                                }
                                ctx.cacheDir.deleteRecursively()
                                File(ctx.filesDir, "audio").deleteRecursively()
                                // 用户导入的音乐文件、克隆参考音频也是用户数据，重置一并清；内置底乐随后从 APK 补回
                                File(ctx.filesDir, "music").deleteRecursively()
                                File(ctx.filesDir, "voices").deleteRecursively()
                                if (com.yousheng.live.BuildConfig.BUNDLE_MODELS) com.yousheng.live.engine.model.BundledModels.ensure(ctx)
                            }
                        }
                        busy = false
                        r.onSuccess {
                            AppGraph.resetEpoch.value += 1
                        }.onFailure {
                            setBackupResult("重置过程中遇到错误：" + (it.message ?: "未知错误") + "。可重启 App 查看状态，或从备份恢复。", false)
                        }
                    }
                }
            },
            onDismiss = { confirm = "" },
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
private fun displayName(ctx: Context, u: Uri): String = runCatching {
    ctx.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull() ?: u.lastPathSegment.orEmpty()
