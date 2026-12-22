package com.yousheng.live.feature.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.core.data.RunLog
import com.yousheng.live.core.model.SessionState
import com.yousheng.live.core.model.ProductionStatus
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.theme.GoldPrimary
import java.io.File

/** 后台运行诊断（PRD 469/549）：权限、电池、服务、音频路由、麦克风、温度、库存、错误日志；导出不含 Key。 */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val snap by PlaybackLink.state.collectAsStateWithLifecycle()
    var lines by remember { mutableStateOf(listOf<String>()) }
    var refresh by remember { mutableStateOf(0) }
    LaunchedEffect(refresh) { lines = RunLog.snapshot().asReversed().take(200) }
    val notif = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val mic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val overlay = Settings.canDrawOverlays(ctx)
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    val batteryOk = pm.isIgnoringBatteryOptimizations(ctx.packageName)
    val thermal = pm.currentThermalStatus
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { d -> when (d.type) { AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "扬声器"; AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET -> "有线耳机"; AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET -> "蓝牙"; AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"; else -> null } }.distinct()
    val recordings = am.activeRecordingConfigurations
    // 模拟器等读不到 cpufreq 时为 0/空/1（goldfish 恒返回 1 kHz），低于 10 MHz 一律视为读不到，显示「—」而不是误导性的 0 MHz
    val cpuFreq = runCatching { (0 until 8).mapNotNull { File("/sys/devices/system/cpu/cpu" + it + "/cpufreq/scaling_cur_freq").takeIf { f -> f.exists() }?.readText()?.trim()?.toIntOrNull() } }.getOrDefault(emptyList()).filter { it >= 10_000 }
    val pss = Debug.getPss() / 1024
    // 固定拒绝时系统不弹窗：改引到应用信息页（第十九轮）
    val askNotif = com.yousheng.live.ui.components.rememberPermissionRequest(Manifest.permission.POST_NOTIFICATIONS, "通知") { _, _ -> refresh++ }
    val askMic = com.yousheng.live.ui.components.rememberPermissionRequest(Manifest.permission.RECORD_AUDIO, "麦克风") { _, _ -> refresh++ }
    var exportMsg by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        // 导出失败（用户取消不算）要在页面上说出来，不能静默
        if (uri == null) return@rememberLauncherForActivityResult
        exportMsg = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { os -> os.write(lines.asReversed().joinToString("\n").toByteArray()) }
                ?: throw IllegalStateException("打不开文件")
            "已导出 " + lines.size + " 行诊断日志"
        }.getOrElse { "导出失败：" + (it.message ?: it.javaClass.simpleName) }
    }
    val jobs by AppGraph.director.recentJobs(5).collectAsStateWithLifecycle(initialValue = emptyList())
    val active = jobs.count { it.status in setOf(ProductionStatus.GENERATING, ProductionStatus.REVIEWING, ProductionStatus.SYNTHESIZING) }

    YsScaffold(title = "后台运行诊断", onBack = onBack) { padding ->
        YsScrollColumn(padding) {
            YsCard {
                Column(Modifier.fillMaxWidth()) {
                    Item("通知权限", if (notif) "已授权" else "未授权", notif) { if (Build.VERSION.SDK_INT >= 33) askNotif() }
                    Item("麦克风权限", if (mic) "已授权" else "未授权", mic) { askMic() }
                    Item("悬浮窗权限", if (overlay) "已授权" else "未授权", overlay) { ctx.startActivity(android.content.Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    Item("电池优化白名单", if (batteryOk) "已忽略电池优化" else "受限制（ColorOS 可能冻结后台）", batteryOk) { ctx.startActivity(android.content.Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + ctx.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    Item("自启动管理", "ColorOS 需允许自启动 / 关联启动，被杀后才会自己回来", true, alwaysFix = true) {
                        // 自启动列表在「手机管家」里，ColorOS 版本间组件名可能变：打不开就退到应用详情页
                        val Startup = android.content.Intent().setComponent(android.content.ComponentName("com.oplus.safe", "com.oplus.safe.permission.startup.StartupAppListActivity"))
                        runCatching { ctx.startActivity(Startup) }.onFailure { ctx.startActivity(android.content.Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName))) }
                    }
                    Item("播放服务", if (snap.phase != SessionState.IDLE) "运行中 · " + snap.phase else "待命（点「开始」或试听时自动启动）", true)
                    Item("音频输出", outputs.joinToString("/").ifEmpty { "未知" }, true)
                    Item("当前录音会话数", recordings.size.toString() + (if (recordings.isEmpty()) "（待机麦克风占用 0）" else "（有 App 在用麦克风）"), recordings.isEmpty())
                    Item("温控状态", thermalStatus(thermal) + "  CPU " + (cpuFreq.maxOrNull()?.let { (it / 1000).toString() } ?: "—") + (if (cpuFreq.isEmpty()) "" else " MHz"), thermal < 3)
                    Item("内存", "PSS " + pss + " MB", true)
                    Item("库存", "已就绪 " + snap.stockReadyMin + " 分钟 / 目标 " + snap.stockTargetMin + " 分钟", snap.stockReadyMin >= snap.stockTargetMin)
                    Item("AI 生成", if (active > 0) active.toString() + " 个任务进行中" else "空闲", true, divider = false)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsSecondaryButton("刷新", onClick = { refresh++ }, modifier = Modifier.weight(1f), fill = true)
                    YsSecondaryButton("清空日志", onClick = { confirmClear = true }, modifier = Modifier.weight(1f), fill = true)
                    YsSecondaryButton("导出诊断", onClick = { exportMsg = null; exportLauncher.launch("yousheng-diag.txt") }, modifier = Modifier.weight(1f), fill = true)
                }
                exportMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (exportMsg!!.startsWith("导出失败")) cs.error else cs.onSurfaceVariant) }
            }
            if (confirmClear) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmClear = false },
                    title = { Text("清空运行日志？") },
                    text = { Text("只清本机的运行日志（最近 200 行），不影响素材、方案与设置；排问题时建议先「导出诊断」再清。") },
                    confirmButton = { TextAction("清空", onClick = { confirmClear = false; RunLog.clear(); refresh++ }) },
                    dismissButton = { TextAction("取消", onClick = { confirmClear = false }) },
                )
            }
            YsSectionLabel("运行日志", help = "最近 200 行；导出诊断已脱敏，不含 Key")
            YsCard {
                // 设计稿 .logs：行距 6
                // 日志可长按选中复制（排问题时把一行贴给 AI 看）
                androidx.compose.foundation.text.selection.SelectionContainer(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) { lines.forEach { LogLine(it) } }
                }
            }
        }
    }
}

/** 诊断项行：标题 + 状态值（异常红字）+ 未通过时的「修复」 */
@Composable
private fun Item(label: String, value: String, ok: Boolean, divider: Boolean = true, alwaysFix: Boolean = false, fix: (() -> Unit)? = null) {
    // 顶对齐：窄屏下副标题折成多行时，「去设置」仍贴着标题那一行（居中会夹在两行副标题中间）
    // 有「修复」入口时整行可点（用户多半点的是标题那一行，第十九轮）
    val canFix = fix != null && (!ok || alwaysFix)
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 6.dp).then(if (canFix) Modifier.clickable { fix?.invoke() } else Modifier), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
            Spacer(Modifier.height(3.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
        // alwaysFix：查不到系统开关状态的项（如 ColorOS 自启动）不管合不合格都给「去设置」入口
        // 「去设置」与标题首行基线对齐：窄屏下副标题折成多行时，居中会夹在两行副标题之间
        if (fix != null && (!ok || alwaysFix)) Box(Modifier.padding(top = 3.dp, start = 10.dp)) { TextAction(if (alwaysFix) "去设置" else "修复", fix) }
    }
    if (divider) Hairline()
}

/** 日志行：时间灰、[TAG] 金、正文按关键词标红；整段等宽 */
@Composable
private fun LogLine(line: String) {
    val cs = MaterialTheme.colorScheme
    val p = parseLog(line)
    val text = if (p == null) AnnotatedString(line, SpanStyle(color = cs.onSurfaceVariant)) else buildAnnotatedString {
        withStyle(SpanStyle(color = cs.onSurfaceVariant)) { append(p.first); append("  ") }
        withStyle(SpanStyle(color = GoldPrimary, fontWeight = FontWeight.Medium)) { append(p.second) }
        withStyle(SpanStyle(color = if (ErrorWords.any { p.third.contains(it) }) cs.error else cs.onSurfaceVariant)) { append(" "); append(p.third) }
    }
    Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, lineHeight = 19.sp))
}

private val ErrorWords = listOf("故障", "失败", "错误", "异常", "回退", "超时")

/** RunLog 行格式："时间 [TAG] 正文" → (时间, [TAG], 正文)；不匹配返回 null */
private fun parseLog(line: String): Triple<String, String, String>? {
    val tagStart = line.indexOf(" [")
    if (tagStart <= 0) return null
    val tagEnd = line.indexOf(']', tagStart + 2)
    if (tagEnd < 0) return null
    return Triple(line.substring(0, tagStart), line.substring(tagStart + 1, tagEnd + 1), line.substring(tagEnd + 1).trimStart())
}

/** 行间发丝线（设计稿 .it 的 border-bottom） */
@Composable
private fun Hairline() = HorizontalDivider(color = LineSubtle, thickness = 1.dp)

private fun thermalStatus(s: Int) = when (s) { 0 -> "正常"; 1 -> "轻微"; 2 -> "中等"; 3 -> "严重"; 4 -> "临界"; 5 -> "紧急"; 6 -> "关机"; else -> "未知(" + s + ")" }
