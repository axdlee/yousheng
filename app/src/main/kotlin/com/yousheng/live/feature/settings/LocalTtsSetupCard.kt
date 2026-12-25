package com.yousheng.live.feature.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.engine.model.BundledModels
import com.yousheng.live.engine.model.LocalTtsBootstrap
import com.yousheng.live.engine.model.ModelDownloadCatalog
import com.yousheng.live.engine.model.ModelDownloadManager
import com.yousheng.live.engine.model.ModelPackages
import com.yousheng.live.engine.tts.CloudTtsConfig
import com.yousheng.live.engine.tts.ZipVoiceTtsEngine
import com.yousheng.live.feature.playback.PlaybackLink
import com.yousheng.live.ui.components.LineSubtle
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsCardTitleStyle
import com.yousheng.live.ui.components.YsPrimaryButton
import com.yousheng.live.ui.components.YsRow
import com.yousheng.live.ui.components.YsSecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 无模型时的播讲声音引导卡（ADR 0030）：两条并列路径——应用内下载本地 ZipVoice，或配置在线 TTS。
 * 本地模型下好后自动同步音色、补默认音色并通知播放服务立刻重查（正在故障垫场的直接恢复人声，无需重启服务）。
 */
@Composable
fun LocalTtsSetupCard(
    onOpenVoiceSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    title: String = "播讲声音（下载本地模型或配在线 TTS）",
    refreshKey: Any? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val cs = MaterialTheme.colorScheme
    val cloud by AppGraph.settings.cloudTts.collectAsState(initial = CloudTtsConfig("", ""))
    val prefs by AppGraph.settings.settings.collectAsState(initial = com.yousheng.live.core.data.Settings())
    val active by ModelDownloadManager.active.collectAsState()
    val bundle by BundledModels.progress.collectAsState()
    val mine = active?.takeIf { it.pkg.id == ModelPackages.ZIPVOICE.id }
    val p = mine?.progress
    val dlBusy = active?.progress?.state?.inProgress == true
    val mineBusy = p?.state?.inProgress == true
    val mb = remember { ModelDownloadCatalog.forPackage(ModelPackages.ZIPVOICE.id).sumOf { it.bytes } / 1_048_576 }
    var showCloud by remember { mutableStateOf(false) }
    var doneMsg by remember { mutableStateOf<String?>(null) }
    var applyingReady by remember { mutableStateOf(false) }

    // 模型文件是否就绪走 IO 实查磁盘；下载进入终态、内置释放变化、导入完成（refreshKey）后重查
    val zipReady by produceState(initialValue = false, p?.state, mine?.entry?.id, bundle.running, refreshKey) {
        value = withContext(Dispatchers.IO) { runCatching { ZipVoiceTtsEngine.isModelReady(app) }.getOrDefault(false) }
    }

    // 下载整包 READY：同步 zv: 音色进库、补默认音色并通知播放服务。key 全用值类型（Active 含 lambda 字段，equals 恒 false，绝不能拿 active 当 key）
    LaunchedEffect(mine?.pkg?.id, p?.state, mine?.entry?.id) {
        if (mine?.pkg?.id == ModelPackages.ZIPVOICE.id && p?.state == ModelDownloadManager.State.READY) {
            applyingReady = true
            val ok = withContext(Dispatchers.IO) {
                runCatching { LocalTtsBootstrap.syncAfterZipInstall(app); true }.getOrDefault(false)
            }
            if (ok) {
                PlaybackLink.refreshTtsEngines()
                doneMsg = "本地离线声音已装好并生效（已自动备好可用音色，可在「音色管理」更换），不用重启应用。"
            } else {
                doneMsg = "模型已下载，但音色初始化没成功：请到「语音控制 → 音色管理」重新打开一次或重启应用。"
            }
            applyingReady = false
        }
    }

    YsCard(modifier = modifier) {
        Text(title, style = YsCardTitleStyle())
        Spacer(Modifier.height(6.dp))
        val (headline, headOk) = when {
            bundle.running -> Pair("正在释放内置模型（" + bundle.percent + "%）…", true)
            zipReady && cloud.isConfigured -> Pair("本地离线声音与云端好声音都已就绪", true)
            zipReady -> Pair("本地离线声音（ZipVoice）已就绪，离线也能播讲", true)
            cloud.isConfigured -> Pair("在线 TTS（云端好声音）已配置，可直接播讲", true)
            else -> Pair("还没有可用的播讲声音：下面两种方式任选一种配好即可开播", false)
        }
        Text(headline, fontSize = 13.sp, lineHeight = 19.sp, color = if (headOk) cs.primary else cs.onSurface, fontWeight = FontWeight.Medium)

        // 方式一：应用内下载本地离线模型
        if (!zipReady || p?.state == ModelDownloadManager.State.FAILED) {
            Spacer(Modifier.height(12.dp))
            Text("方式一 · 下载本地离线模型（推荐）", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
            Text(
                "ZipVoice 下载后永久离线使用、不用填 Key，首次下载约 " + mb + " MB；下好后自动选好音色并立即生效。",
                fontSize = 12.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.height(8.dp))
            if (mineBusy) {
                val frac = if (p.total > 0) (p.downloaded.toFloat() / p.total).coerceIn(0f, 1f) else 0f
                val pct = (frac * 100).toInt()
                val dlText = when {
                    p.total > 0 -> "正在下载：" + (p.downloaded / 1_048_576) + " / " + (p.total / 1_048_576) + " MB（" + pct + "%）"
                    p.message.isNotBlank() -> p.message
                    else -> "正在准备下载…"
                }
                Text(dlText, fontSize = 12.sp, color = cs.primary)
                Spacer(Modifier.height(6.dp))
                YsSecondaryButton("取消下载（已下部分下次自动续传）", onClick = { ModelDownloadManager.cancel() }, modifier = Modifier.fillMaxWidth(), fill = true)
            } else {
                val label = when {
                    dlBusy -> "正在下载其它模型（请稍候或先配在线 TTS）"
                    applyingReady -> "正在准备本地音色…"
                    p?.state == ModelDownloadManager.State.FAILED -> "重试下载本地离线声音（约 " + mb + " MB）"
                    else -> "下载本地离线声音（约 " + mb + " MB）"
                }
                YsPrimaryButton(
                    text = label,
                    onClick = {
                        doneMsg = null
                        ModelDownloadManager.start(
                            AppGraph.scope, app, ModelPackages.ZIPVOICE,
                            plan = ModelDownloadManager.MirrorPlan(prefs.mirrorId, prefs.mirrorRank, prefs.mirrorTestedAt),
                        ) { rank -> AppGraph.scope.launch { AppGraph.settings.saveMirrorRank(rank) } }
                    },
                    enabled = !dlBusy && !applyingReady,
                    icon = Icons.Rounded.CloudDownload,
                    fill = true,
                )
                if (p?.state == ModelDownloadManager.State.FAILED && p.message.isNotBlank()) {
                    Text("上次下载未完成：" + p.message, fontSize = 12.sp, lineHeight = 18.sp, color = cs.error, modifier = Modifier.padding(top = 6.dp))
                } else if (p?.state == ModelDownloadManager.State.CANCELLED) {
                    Text("已取消下载，已下载部分已保留；点上方按钮可继续。", fontSize = 12.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }

        // 方式二：配置在线 TTS（始终可点，下载中也能先配）
        Spacer(Modifier.height(12.dp))
        Text("方式二 · 配置在线 TTS", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
        Text("填云端服务商 Key 用在线好声音（如硅基流动 CosyVoice2），声音更干净细腻，需要联网。保存后立即生效。", fontSize = 12.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
        Spacer(Modifier.height(8.dp))
        YsSecondaryButton(
            text = if (cloud.isConfigured) "修改在线 TTS 配置" else "配置在线 TTS（填 Key）",
            onClick = { showCloud = true },
            icon = Icons.Rounded.Cloud,
            modifier = Modifier.fillMaxWidth(),
            fill = true,
        )

        doneMsg?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, fontSize = 12.sp, lineHeight = 18.sp, color = cs.primary)
        }

        if (onOpenVoiceSettings != null) {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = LineSubtle, thickness = 1.dp)
            YsRow(
                title = "更多本地模型 / 导入模型 zip",
                subtitle = "Matcha / MOSS / Suxin，或从电脑导入模型压缩包",
                onClick = onOpenVoiceSettings,
                showChevron = true,
            )
        }
    }
    if (showCloud) CloudTtsSheet(onDismiss = { showCloud = false })
}