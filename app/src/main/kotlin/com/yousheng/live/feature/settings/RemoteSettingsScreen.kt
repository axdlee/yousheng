package com.yousheng.live.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yousheng.live.core.data.AppGraph
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.engine.remote.RemoteControlServer
import com.yousheng.live.feature.remote.RemoteControl
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsScrollColumn
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSwitchRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 副机遥控设置：总开关卡 → 地址卡（复制 / 生成配对码）→ 配对码卡 → 已配对设备卡；全部解除。 */
@Composable
fun RemoteSettingsScreen(onBack: () -> Unit) {
    val running by RemoteControl.running.collectAsStateWithLifecycle()
    val url by RemoteControl.url.collectAsStateWithLifecycle()
    val pairing by RemoteControl.pairing.collectAsStateWithLifecycle()
    val paired by RemoteControl.pairedCount.collectAsStateWithLifecycle()
    val err by RemoteControl.lastError.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    // 开关状态以持久化设置为准（running 只是「此刻有没有服务」）：启动失败时 start() 会把设置落回关，开关与真实状态才一致（12-22 第五轮审计）
    val persisted by remember { AppGraph.settings.settings }.collectAsState(initial = com.yousheng.live.core.data.Settings())
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.CHINA) }
    val cs = MaterialTheme.colorScheme

    YsScaffold(title = "遥控配对", onBack = onBack) { padding ->
        YsScrollColumn(padding) {
            YsCard {
                YsSwitchRow("副机遥控", help = "同一 Wi-Fi 下，用另一台手机浏览器打开地址即可遥控；打开开关后在本页生成配对码", checked = persisted.remoteEnabled, onChange = { RemoteControl.setEnabled(it) })
                err?.let { Text("错误：" + it, style = MaterialTheme.typography.bodyMedium, color = cs.error) }
                if (persisted.remoteEnabled && !running && err == null) Text("正在启动…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                if (running && RemoteControlServer.localAddress() == null) Text("本机没有连 Wi-Fi：遥控地址将是移动网络或热点地址，副机多半连不上；请先连上与副机相同的 Wi-Fi。", style = MaterialTheme.typography.bodySmall, color = cs.error)
            }
            if (running) {
                YsCard {
                    Text("副机地址", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Text(url ?: "", style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium), color = cs.onSurface)
                    Text("本机 Wi-Fi：" + (RemoteControlServer.localAddress() ?: "未连接"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    com.yousheng.live.ui.components.YsButtonRow(
                        left = { m -> YsSecondaryButton("复制地址", onClick = { url?.let { clipboard.setText(AnnotatedString(it)) } }, icon = Icons.Outlined.ContentCopy, modifier = m, fill = true) },
                        right = { m -> YsSecondaryButton("生成配对码", onClick = { RemoteControl.newPairingCode() }, icon = Icons.Outlined.VpnKey, modifier = m, fill = true) },
                    )
                }
                pairing?.let { p ->
                    YsCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("配对码 · " + fmt.format(Date(p.expiresAt)) + " 前有效", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            YsHelpTip("输错 3 次作废，过期后重新生成")
                        }
                        Text(
                            p.code,
                            style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, letterSpacing = 10.sp),
                            color = cs.primary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                YsCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("已配对设备：" + paired, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                        YsHelpTip("只接受已配对令牌与白名单命令；重复 commandId 忽略；300ms 内限速；默认不传语音，只上传转写文本")
                        TextAction("全部解除", { RemoteControl.revokeAll() }, danger = true)
                    }
                }
            }
        }
    }
}
