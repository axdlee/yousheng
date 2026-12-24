package com.yousheng.live.feature.music

import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yousheng.live.core.data.BuiltinMusic
import com.yousheng.live.core.model.MusicAsset
import com.yousheng.live.feature.plan.TextAction
import com.yousheng.live.ui.components.YsBannerTone
import com.yousheng.live.ui.components.YsDialogProps
import com.yousheng.live.ui.components.YsButtonRow
import com.yousheng.live.ui.components.YsCard
import com.yousheng.live.ui.components.clickableNoRipple
import com.yousheng.live.ui.components.YsEmptyGuide
import com.yousheng.live.ui.components.YsField
import com.yousheng.live.ui.components.YsIconButton
import com.yousheng.live.ui.components.YsInlineBanner
import com.yousheng.live.ui.components.YsPill
import com.yousheng.live.ui.components.YsScaffold
import com.yousheng.live.ui.components.YsSecondaryButton
import com.yousheng.live.ui.components.YsSectionLabel
import com.yousheng.live.ui.theme.GoldPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val PagePadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 72.dp)

/** 音乐中心：导入（选完先出文件卡预检）/ 异步试听 / 分类 / 收藏为底乐 / 删除（内置底乐不可删）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val vm: MusicViewModel = viewModel(factory = MusicViewModel.factory(ctx))
    val items by vm.items.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val importError by vm.importError.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var pendingUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var playingId by remember { mutableStateOf<String?>(null) }
    var preparingId by remember { mutableStateOf<String?>(null) }
    var playError by remember { mutableStateOf<Pair<String, String>?>(null) }
    var lastFailedTrack by remember { mutableStateOf<MusicAsset?>(null) }
    var deleteTarget by remember { mutableStateOf<MusicAsset?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playGen by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val snackbar = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { vm.clearImportError(); pendingUri = uri }
    }

    fun stopPlayer() {
        playGen++
        runCatching { player?.release() }
        player = null
        playingId = null
        preparingId = null
    }
    DisposableEffect(Unit) { onDispose { runCatching { player?.release() }; player = null } }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(it) } }

    fun togglePlay(m: MusicAsset) {
        playError = null
        lastFailedTrack = null
        if (playingId == m.id || preparingId == m.id) { stopPlayer(); return }
        stopPlayer()
        preparingId = m.id
        val myGen = playGen
        scope.launch {
            val pathResult: Result<String> = withContext(Dispatchers.IO) {
                runCatching {
                    if (m.path.startsWith("asset://")) {
                        // MediaPlayer 不收 InputStream：内置资产先拷到缓存文件（写 .tmp 再改名，拷到一半失败不留半个 mp3）
                        val f = File(ctx.cacheDir, "preview_" + m.id + ".mp3")
                        if (!f.exists() || f.length() == 0L) {
                            val t = File(ctx.cacheDir, "preview_" + m.id + ".mp3.tmp")
                            ctx.assets.open(m.path.removePrefix("asset:///")).use { ins -> t.outputStream().use { ins.copyTo(it) } }
                            if (!t.renameTo(f)) { t.copyTo(f, overwrite = true); t.delete() }
                        }
                        f.absolutePath
                    } else {
                        val f = File(File(ctx.filesDir, "music"), m.path)
                        if (!f.exists() || f.length() == 0L) throw IllegalStateException("音频文件找不到了（可能被清理或刚拷入失败），请重新导入")
                        f.absolutePath
                    }
                }
            }
            if (myGen != playGen) return@launch
            val preparedPath = pathResult.getOrElse { err ->
                preparingId = null; playError = m.title to (err.message ?: "音频文件读取失败"); lastFailedTrack = m
                return@launch
            }
            try {
                val p = MediaPlayer()
                player = p
                p.setDataSource(preparedPath)
                p.setOnPreparedListener { mp ->
                    if (myGen != playGen) { runCatching { mp.release() }; return@setOnPreparedListener }
                    runCatching { mp.start() }.onSuccess {
                        playingId = m.id; preparingId = null
                    }.onFailure { err ->
                        preparingId = null; playError = m.title to ("播放启动失败：" + (err.message ?: "未知原因")); lastFailedTrack = m
                        runCatching { mp.release() }; if (player === mp) player = null
                    }
                }
                p.setOnCompletionListener { mp ->
                    if (player === mp) player = null
                    if (playingId == m.id) playingId = null
                    runCatching { mp.release() }
                }
                p.setOnErrorListener { mp, what, _ ->
                    if (myGen == playGen) {
                        preparingId = null; playingId = null
                        playError = m.title to ("播放器报错（" + what + "）：格式可能不受支持或文件损坏，建议换一首或转成 MP3 / WAV 再导入")
                        lastFailedTrack = m
                    }
                    if (player === mp) player = null
                    runCatching { mp.release() }
                    true
                }
                p.prepareAsync()
            } catch (e: Exception) {
                preparingId = null
                runCatching { player?.release() }; player = null
                playError = m.title to ("无法播放：" + (e.message ?: "文件损坏或格式不支持"))
                lastFailedTrack = m
            }
        }
    }

    YsScaffold(
        title = "音乐中心",
        onBack = { if (importing) scope.launch { snackbar.showSnackbar("正在导入音频，完成后自动保存") } else onBack() },
        actions = {
            TextAction(if (importing) "导入中…" else "导入音频", { picker.launch(arrayOf("audio/*")) }, enabled = !importing)
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val filtered = items.filter { (filter == null || it.category == filter) && (query.isBlank() || it.title.contains(query, true) || it.category.contains(query, true)) }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PagePadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                YsSectionLabel("曲库", help = "收藏的曲子作为底乐优先播放（下一段起生效）。可导入 mp3 / wav / flac / aac / ogg / m4a，单个不超过 50 MB；内置底乐不可删除。")
            }
            item { YsField(value = query, onValueChange = { query = it }, placeholder = "搜索曲名或分类", label = "搜索") }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    YsPill(text = "全部", selected = filter == null, onClick = { filter = null })
                    MusicViewModel.CATEGORIES.forEach { c -> YsPill(text = c, selected = filter == c, onClick = { filter = c }) }
                }
            }
            val errNow = playError
            if (errNow != null) {
                item {
                    YsInlineBanner(
                        text = "「" + errNow.first + "」试听失败：" + errNow.second,
                        tone = YsBannerTone.Error,
                        actionLabel = if (lastFailedTrack != null) "重试" else null,
                        onAction = lastFailedTrack?.let { t -> ({ togglePlay(t) }) },
                        onDismiss = { playError = null; lastFailedTrack = null },
                    )
                }
            }
            val topImportErr = importError
            if (topImportErr != null && pendingUri == null) {
                item {
                    YsInlineBanner(
                        text = "上次导入未完成：" + topImportErr,
                        tone = YsBannerTone.Error,
                        actionLabel = "重新导入",
                        onAction = { picker.launch(arrayOf("audio/*")) },
                        onDismiss = { vm.clearImportError() },
                    )
                }
            }
            if (importing) {
                item { YsInlineBanner(text = "正在复制音频到曲库，完成后会自动出现在列表里…", tone = YsBannerTone.Progress) }
            }
            if (filtered.isEmpty() && !importing) {
                item {
                    if (items.isEmpty()) {
                        YsEmptyGuide(
                            title = "曲库还是空的",
                            text = "导入手机里的 MP3 / WAV / FLAC 等音频当直播底乐，单个不超过 50 MB。",
                            primary = "导入音频" to { picker.launch(arrayOf("audio/*")) },
                        )
                    } else {
                        YsEmptyGuide(
                            title = "没有匹配的曲子",
                            text = "换个关键词，或清空分类筛选看看（共 " + items.size + " 首）。",
                            primary = "清空筛选" to { query = ""; filter = null },
                            secondary = "导入音频" to { picker.launch(arrayOf("audio/*")) },
                        )
                    }
                }
            }
            items(filtered, key = { it.id }) { m ->
                TrackCard(
                    m = m, playing = playingId == m.id, preparing = preparingId == m.id,
                    onPlay = { togglePlay(m) }, onFavorite = { vm.setFavorite(m, !m.favorite) },
                    onCategory = { vm.setCategory(m, it) }, onDelete = if (m.builtin) null else { { deleteTarget = m } },
                )
            }
            item { CreditsCard() }
        }
    }

    // 删导入的音乐会连文件一起删，先确认；正在试听或准备中的先停
    deleteTarget?.let { m ->
        com.yousheng.live.ui.components.YsConfirmDialog(
            title = "删除「" + m.title + "」？",
            text = "导入的音频文件会一起删掉，无法恢复；内置底乐不受影响。",
            onConfirm = { if (playingId == m.id || preparingId == m.id) stopPlayer(); deleteTarget = null; vm.delete(m) },
            onDismiss = { deleteTarget = null },
        )
    }

    // 导入对话框：选完文件先出文件卡（名称/大小/格式预检），失败留窗给红卡可重试，成功才自动关
    pendingUri?.let { uri ->
        var title by remember(uri) { mutableStateOf(vm.suggestedTitle(uri)) }
        var category by remember(uri) { mutableStateOf(MusicViewModel.CATEGORIES.first()) }
        var probe by remember(uri) { mutableStateOf<MusicViewModel.FileProbe?>(null) }
        var wasImporting by remember(uri) { mutableStateOf(false) }
        LaunchedEffect(uri) { probe = vm.probe(uri); probe?.let { if (title == "music") title = it.displayName.substringBeforeLast('.') } }
        LaunchedEffect(importing) {
            if (importing) wasImporting = true
            else if (wasImporting) {
                wasImporting = false
                if (vm.importError.value == null) { pendingUri = null; vm.clearImportError() }
            }
        }
        AlertDialog(
        modifier = Modifier.imePadding(), properties = YsDialogProps,
            onDismissRequest = { if (!importing) { pendingUri = null; vm.clearImportError() } else scope.launch { snackbar.showSnackbar("正在导入，请稍等片刻") } },
            title = { Text(if (importing) "正在导入音频…" else "导入到底乐库") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val p = probe
                    if (p == null) {
                        YsInlineBanner(text = "正在读取文件信息…", tone = YsBannerTone.Progress)
                    } else {
                        YsCard {
                            Text(p.displayName, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
                            Spacer(Modifier.height(4.dp))
                            Text(p.ext.uppercase() + " · " + MusicViewModel.sizeText(p.sizeBytes) + " / 上限 50 MB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (p.error != null) YsInlineBanner(text = p.error, tone = YsBannerTone.Error)
                    }
                    YsField(value = title, onValueChange = { title = it }, placeholder = "留空用文件名", label = "曲名", enabled = !importing)
                    Text("底乐分类", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MusicViewModel.CATEGORIES.forEach { c -> YsPill(text = c, selected = category == c, onClick = { if (!importing) category = c }, enabled = !importing) }
                    }
                    importError?.let { err ->
                        if (probe?.error == null) YsInlineBanner(text = err, tone = YsBannerTone.Error, onDismiss = { vm.clearImportError() })
                    }
                }
            },
            confirmButton = {
                if (importError != null && !importing && probe?.error == null) {
                    TextAction("重试导入", {
                        keyboard?.hide(); vm.clearImportError(); vm.import(uri, category, title)
                    })
                } else {
                    TextAction(
                        text = if (importing) "导入中…" else "导入",
                        onClick = {
                            keyboard?.hide()
                            vm.clearImportError()
                            vm.import(uri, category, title)
                        },
                        enabled = !importing && probe != null && probe?.error == null,
                    )
                }
            },
            dismissButton = {
                if (!importing) {
                    TextAction(
                        if (importError != null) "换文件" else "取消",
                        {
                            if (importError != null) { pendingUri = null; vm.clearImportError(); picker.launch(arrayOf("audio/*")) }
                            else { pendingUri = null; vm.clearImportError() }
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
    }
}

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

/** 曲目卡：标题（收藏时带金星）+ 分类/时长/来源，右侧收藏按钮；下方 试听 / 分类 / 删除（内置不可删） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackCard(
m: MusicAsset, playing: Boolean, preparing: Boolean, onPlay: () -> Unit, onFavorite: () -> Unit, onCategory: (String) -> Unit, onDelete: (() -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    var cat by remember(m.id) { mutableStateOf(false) }
    YsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (m.favorite) {
                        Icon(Icons.Rounded.Star, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(m.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium))
                }
                Spacer(Modifier.height(3.dp))
                Text(m.category + " · " + m.durationMs / 1000 + " 秒" + (if (m.builtin) " · 内置" else " · 本地"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            YsIconButton(
                icon = if (m.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (m.favorite) "取消收藏" else "收藏",
                onClick = onFavorite, tint = if (m.favorite) GoldPrimary else cs.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            YsSecondaryButton(if (preparing) "取消" else if (playing) "停止" else "试听", onClick = onPlay, icon = if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow)
            YsSecondaryButton("分类", onClick = { cat = true })
            if (onDelete != null) YsSecondaryButton("删除", onClick = onDelete)
        }
    }
    if (cat) {
        AlertDialog(
            onDismissRequest = { cat = false },
            title = { Text("选择分类 · " + m.title) },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MusicViewModel.CATEGORIES.forEach { c -> YsPill(text = c, selected = m.category == c, onClick = { onCategory(c); cat = false }) }
                }
            },
            confirmButton = {},
            dismissButton = { TextAction("取消", { cat = false }, color = cs.onSurface) },
        )
    }
}

private fun ModifierNoop() = Unit