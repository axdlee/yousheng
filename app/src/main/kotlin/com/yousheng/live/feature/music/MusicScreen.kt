package com.yousheng.live.feature.music

import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.core.data.BuiltinMusic
import com.yousheng.live.core.model.MusicAsset
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.clickableNoRipple
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsHelpTip
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.theme.GoldPrimary
import java.io.File

private val PagePadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 72.dp)

/** 音乐中心：导入 / 分类 / 试听 / 收藏为底乐 / 删除（内置底乐不可删）。 */
@Composable
fun MusicScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val vm: MusicViewModel = viewModel(factory = MusicViewModel.factory(ctx))
    val items by vm.items.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var pendingUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var playingId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<MusicAsset?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pendingUri = it }

    DisposableEffect(Unit) { onDispose { player?.release() } }
    LaunchedEffect(msg) { msg?.let { vm.consume(); snackbar.showSnackbar(it) } }

    fun togglePlay(m: MusicAsset) {
        player?.release()
        if (playingId == m.id) { playingId = null; return }
        val p = MediaPlayer()
        val src = if (m.path.startsWith("asset://")) {
            // MediaPlayer 不收 InputStream：内置资产先拷到缓存文件
            val f = File(ctx.cacheDir, "preview_" + m.id + ".mp3")
            // 先写 .tmp 再改名：拷到一半失败不会留下半个 mp3 被当完整文件播
            if (!f.exists()) {
                val t = File(ctx.cacheDir, "preview_" + m.id + ".mp3.tmp")
                ctx.assets.open(m.path.removePrefix("asset:///")).use { ins -> t.outputStream().use { ins.copyTo(it) } }
                if (!t.renameTo(f)) { t.copyTo(f, overwrite = true); t.delete() }
            }
            f.absolutePath
        } else File(File(ctx.filesDir, "music"), m.path).absolutePath
        runCatching { p.setDataSource(src); p.prepare(); p.start(); player = p; playingId = m.id }.onFailure { p.release() }
    }

    YsScaffold(
        title = "音乐中心",
        onBack = onBack,
        actions = {
            TextAction(if (importing) "导入中…" else "导入音频", { picker.launch(arrayOf("audio/*")) }, enabled = !importing)
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PagePadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                YsSectionLabel("曲库", help = "收藏的曲子作为底乐优先播放（下一段起生效）。可导入 mp3 / wav / flac / aac / ogg / m4a，单个不超过 50 MB；内置底乐不可删除。")
            }
            item { YsField(value = query, onValueChange = { query = it }, placeholder = "搜索曲名或分类") }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsPill(text = "全部", selected = filter == null, onClick = { filter = null })
                    MusicViewModel.CATEGORIES.forEach { c -> YsPill(text = c, selected = filter == c, onClick = { filter = c }) }
                }
            }
            items(items.filter { (filter == null || it.category == filter) && (query.isBlank() || it.title.contains(query, true) || it.category.contains(query, true)) }, key = { it.id }) { m ->
                TrackCard(
                    m = m, playing = playingId == m.id, onPlay = { togglePlay(m) }, onFavorite = { vm.setFavorite(m, !m.favorite) },
                    onCategory = { vm.setCategory(m, it) }, onDelete = if (m.builtin) null else { { deleteTarget = m } },
                )
            }
            item { CreditsCard() }
        }
    }

    // 删导入的音乐会连文件一起删，先确认；正在试听的先停
    deleteTarget?.let { m ->
        com.yousheng.live.ui.components.YsConfirmDialog(
            title = "删除「" + m.title + "」？",
            text = "导入的音频文件会一起删掉，无法恢复；内置底乐不受影响。",
            onConfirm = { if (playingId == m.id) player?.release(); playingId = null; deleteTarget = null; vm.delete(m) },
            onDismiss = { deleteTarget = null },
        )
    }
    pendingUri?.let { uri ->
        var title by remember(uri) { mutableStateOf(vm.suggestedTitle(uri)) }
        var category by remember(uri) { mutableStateOf(MusicViewModel.CATEGORIES.first()) }
        AlertDialog(onDismissRequest = { pendingUri = null }, title = { Text("导入音频") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                YsField(value = title, onValueChange = { title = it }, placeholder = "名称")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { MusicViewModel.CATEGORIES.take(3).forEach { c -> YsPill(text = c, selected = category == c, onClick = { category = c }) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { MusicViewModel.CATEGORIES.drop(3).forEach { c -> YsPill(text = c, selected = category == c, onClick = { category = c }) } }
            }
        }, confirmButton = { TextAction("导入", { vm.import(uri, category, title); pendingUri = null }) }, dismissButton = { TextAction("取消", { pendingUri = null }, color = MaterialTheme.colorScheme.onSurface) })
    }
}

/** 曲目卡：标题（收藏时带金星）+ 分类/时长/来源，右侧收藏按钮；下方 试听 / 分类 / 删除（内置不可删） */
/** 署名卡（CC BY 4.0 要求）：默认收起，列出每首内置曲的雅名、原曲名与来源。 */
@Composable
private fun CreditsCard() {
    var open by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    YsCard(Modifier.clickableNoRipple { open = !open }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("关于内置底乐", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                Spacer(Modifier.height(3.dp))
                Text(BuiltinMusic.tracks.size.toString() + " 首 · " + BuiltinMusic.AUTHOR + " · " + BuiltinMusic.LICENSE, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Text(if (open) "收起" else "展开", style = MaterialTheme.typography.labelMedium, color = GoldPrimary, modifier = Modifier.padding(start = 12.dp))
        }
        if (open) {
            Spacer(Modifier.height(10.dp))
            BuiltinMusic.tracks.forEach { t ->
                Text(t.title + " · " + t.origin, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(2.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text("来源 incompetech.com，许可证 CC BY 4.0（creativecommons.org/licenses/by/4.0/）。内置曲已重新编码并统一响度；「流光」截取原曲前 5 分钟。", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun TrackCard(
m: MusicAsset, playing: Boolean, onPlay: () -> Unit, onFavorite: () -> Unit, onCategory: (String) -> Unit, onDelete: (() -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    var cat by remember(m.id) { mutableStateOf(false) }
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (m.favorite) {
                        Icon(Icons.Outlined.Star, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(m.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                }
                Spacer(Modifier.height(3.dp))
                Text(m.category + " · " + m.durationMs / 1000 + " 秒" + (if (m.builtin) " · 内置" else " · 本地"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            YsIconButton(
                icon = if (m.favorite) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                contentDescription = if (m.favorite) "取消收藏" else "收藏",
                onClick = onFavorite, tint = if (m.favorite) GoldPrimary else cs.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YsSecondaryButton(if (playing) "停止" else "试听", onClick = onPlay, icon = if (playing) Icons.Outlined.Stop else Icons.Outlined.PlayArrow)
            YsSecondaryButton("分类", onClick = { cat = true })
            if (onDelete != null) YsSecondaryButton("删除", onClick = onDelete)
        }
    }
    if (cat) {
        AlertDialog(onDismissRequest = { cat = false }, title = { Text("选择分类") }, text = {
            Column { MusicViewModel.CATEGORIES.forEach { c -> TextAction(c, { onCategory(c); cat = false }, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxWidth()) } }
        }, confirmButton = {}, dismissButton = { TextAction("取消", { cat = false }, color = MaterialTheme.colorScheme.onSurface) })
    }
}
