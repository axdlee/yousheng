package com.yousheng.live.engine.model

import android.content.Context
import com.yousheng.live.engine.command.CommandResult
import com.yousheng.live.core.model.CommandStatus
import com.yousheng.live.feature.playback.PlaybackLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 模型下载安装：仅接受 HTTPS，支持断点续传、SHA-256 校验、解包与原子切换；真实源只来自 ModelDownloadCatalog。
 * install 的核心是纯 JVM（fetch 可替换），方便单测；start() 把整条链路放到应用级作用域，离开页面不中断。
 */
object ModelDownloadManager {
    enum class State { IDLE, DOWNLOADING, VERIFYING, READY, FAILED, CANCELLED ;
        val inProgress: Boolean get() = this == DOWNLOADING || this == VERIFYING
    }
    data class Manifest(val id: String, val version: String, val url: String, val sha256: String, val bytes: Long)
    /** 失败原因分类：换源时 NETWORK/HTTP 保留 .part 续传，CONTENT（大小/SHA 不对）删 .part 重下 */
    enum class Failure { NONE, NETWORK, HTTP, CONTENT, OTHER }
    data class Progress(val state: State = State.IDLE, val downloaded: Long = 0, val total: Long = 0, val message: String = "", val source: String = "", val failure: Failure = Failure.NONE)

    private class SourceHttp(val code: Int) : IllegalStateException("下载源返回 HTTP $code")
    private class BadContent(msg: String) : IllegalStateException(msg)
    data class InstallResult(val pkg: ModelPackage, val dir: File, val missing: List<String>, val state: State, val message: String) {
        val ok: Boolean get() = state == State.READY && missing.isEmpty() // 整包就绪；state 单看这条目是否装好
    }

    /** 当前（或最近一次）下载任务；页面退出不中断，再进来还能看到进度与结果 */
    data class Active(val pkg: ModelPackage, val entry: ModelDownloadCatalog.Entry, val progress: Progress, val cancel: (() -> Unit)?)
    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active.asStateFlow()
    private var job: Job? = null
    private val _finished = MutableStateFlow(0)
    /** 下载任务进入终态（就绪 / 失败 / 取消）的次数，页面以它为键重查磁盘上的模型状态。
     *  逐条目上报的 READY 发生在文件真正落位之前，不能当终态用：最后一次落位后 state 与条目都不再变化，页面会一直停在「还没就绪」 */
    val finished: StateFlow<Int> = _finished.asStateFlow()

    fun isBusy(): Boolean = _active.value?.progress?.state?.inProgress == true

    /** 某条目安装后能补齐的必需文件：单文件条目就是它自己；归档条目 = 包里不由其它单文件条目提供的那些 */
    fun provides(entry: ModelDownloadCatalog.Entry, pkg: ModelPackage): List<String> {
        val files = ModelDownloadCatalog.forPackage(pkg.id).mapNotNull { it.filePath }
        return if (entry.filePath != null) listOf(entry.filePath) else pkg.required.filter { it !in files }
    }

    /** 在应用级作用域里把一个模型包缺的条目依次下载安装（归档在前、声码器在后）；同一时间只跑一个，避免抢带宽和磁盘。 */
    /** 下载源计划：preferred = 用户选的源（DownloadMirrors.AUTO = 按测速排名）；rank / testedAt = 最近一次测速 */
    data class MirrorPlan(val preferred: String = DownloadMirrors.AUTO, val rank: List<String> = emptyList(), val testedAt: Long = 0L)

    /**
     * 在应用级作用域里把一个模型包缺的条目依次下载安装（归档在前、声码器在后）；同一时间只跑一个，避免抢带宽和磁盘。
     * 选「自动」且没有测速排名或排名已过期时，先在手机当前网络上测速（约 6 s），再从最快的源开始下；
     * 每个条目都带完整的源顺序，某个源连不上/报错/内容不对就自动换下一个（见 downloadMirrored）。
     */
    fun start(scope: CoroutineScope, context: Context, pkg: ModelPackage, allowInsecureHttp: Boolean = false, plan: MirrorPlan = MirrorPlan(), onRanked: (List<String>) -> Unit = {}) {
        if (isBusy()) return
        val entries = ModelDownloadCatalog.forPackage(pkg.id)
        if (entries.isEmpty()) return
        val first = entries.first()
        _active.value = Active(pkg, first, Progress(State.DOWNLOADING, 0, 0, "正在检查已安装文件"), null)
        job = scope.launch(Dispatchers.IO) { // 缺哪些文件要查磁盘，放进 IO 线程（主线程只负责发起）
            val report: (ModelDownloadCatalog.Entry, Progress) -> Unit = { e, p -> _active.value = Active(pkg, e, p) { job?.cancel() } }
            val stale = plan.rank.isEmpty() || System.currentTimeMillis() - plan.testedAt > DownloadMirrors.RANK_TTL_MS
            val order = if (plan.preferred == DownloadMirrors.AUTO && stale) {
                report(first, Progress(State.DOWNLOADING, 0, 0, "正在测速选下载源…"))
                val probes = DownloadMirrors.speedTest(first.url, altUrl = first.altUrls.firstOrNull())
                DownloadMirrors.order(DownloadMirrors.AUTO, probes.map { it.mirror.id }).also { onRanked(it.map { m -> m.id }) }
            } else DownloadMirrors.order(plan.preferred, plan.rank)
            if (!isActive) {
                _active.value = Active(pkg, first, Progress(State.CANCELLED, 0, 0, "已取消"), null)
                _finished.value++
                return@launch
            }
            val r = installMissing(pkg, entries, File(context.filesDir, "models"), File(context.cacheDir, "model-dl").apply { mkdirs() }, isActive = { isActive }, onProgress = report,
                fetch = { e, target -> downloadMirrored(e, DownloadMirrors.sourcesFor(e.url, e.altUrls, order), target, { p -> report(e, p) }, { !isActive }, allowInsecureHttp) })
            if (r.state == State.READY && pkg.id == ModelPackages.ZIPVOICE.id) {
                // 先发 READY 前把音色同步/默认音色/引擎修正做完：放在应用级协程里，不受引导卡因「已就绪」卸载影响
                val syncOk = try {
                    LocalTtsBootstrap.syncAfterZipInstall(context.applicationContext)
                    true
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) { false }
                if (syncOk) {
                    PlaybackLink.refreshTtsEngines()
                    PlaybackLink.emitResult(CommandResult("zipvoice-dl-ready", CommandStatus.APPLIED, "本地离线声音已下载并生效，已自动备好可用音色"))
                }
            }
            _active.value = Active(pkg, r.entry, Progress(r.state, 0, 0, r.message), null)
            _finished.value++
        }
    }

    fun cancel() { job?.cancel() }

    /** 清掉已结束任务的结果文案（进行中的不能清） */
    fun clear() { if (!isBusy()) _active.value = null }

    /** 调用方把该函数设为 true 即可在下一个读取块结束后取消；已下载 .part 会保留以便下次续传。 */
    fun download(entry: ModelDownloadCatalog.Entry, target: File, onProgress: (Progress) -> Unit = {}, isCancelled: () -> Boolean = { false }, allowInsecureHttp: Boolean = false): Progress =
        download(Manifest(entry.targetPackageId, entry.id, entry.url, entry.sha256, entry.bytes), target, onProgress, isCancelled, allowInsecureHttp)

    fun download(manifest: Manifest, target: File, onProgress: (Progress) -> Unit = {}, isCancelled: () -> Boolean = { false }, allowInsecureHttp: Boolean = false): Progress {
        val https = manifest.url.startsWith("https://", ignoreCase = true)
        val http = manifest.url.startsWith("http://", ignoreCase = true)
        require(https || (allowInsecureHttp && http)) { "模型下载必须使用 HTTPS；仅在用户明确允许时才可使用 HTTP" }
        require(manifest.sha256.matches(Regex("[0-9a-fA-F]{64}"))) { "manifest SHA-256 无效" }
        require(manifest.bytes > 0) { "manifest 模型大小无效" }
        val parent = target.parentFile ?: error("模型目标目录无效")
        parent.mkdirs()
        require(parent.usableSpace >= manifest.bytes + 16L * 1024 * 1024) { "存储空间不足，至少需要 ${manifest.bytes / 1_048_576 + 16} MB" }
        val part = File(parent, target.name + ".part")
        var raf: RandomAccessFile? = null
        var conn: HttpURLConnection? = null
        return try {
            val existing = if (part.isFile) part.length() else 0L
            conn = (URL(manifest.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 30_000; requestMethod = "GET"
                instanceFollowRedirects = true
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            conn.connect()
            if (conn.responseCode !in 200..299 && conn.responseCode != HttpURLConnection.HTTP_PARTIAL) {
                throw SourceHttp(conn.responseCode)
            }
            val append = existing > 0 && conn.responseCode == HttpURLConnection.HTTP_PARTIAL
            val start = if (append) existing else 0L
            if (!append && existing > 0) part.delete()
            val total = manifest.bytes
            onProgress(Progress(State.DOWNLOADING, start, total, "正在下载"))
            raf = RandomAccessFile(part, "rw").apply { setLength(start); seek(start) }
            conn.inputStream.use { input ->
                val buf = ByteArray(1024 * 1024); var done = start
                while (true) {
                    if (isCancelled()) {
                        val cancelled = Progress(State.CANCELLED, done, total, "已取消，已下载部分保留，下次续传")
                        onProgress(cancelled); return cancelled
                    }
                    val n = input.read(buf); if (n < 0) break
                    raf.write(buf, 0, n); done += n
                    if (done > manifest.bytes) throw BadContent("下载内容超过声明大小")
                    onProgress(Progress(State.DOWNLOADING, done, total, "正在下载"))
                }
            }
            raf.close(); raf = null
            if (part.length() != manifest.bytes) throw BadContent("文件大小不匹配：${part.length()} / ${manifest.bytes}")
            onProgress(Progress(State.VERIFYING, part.length(), manifest.bytes, "正在校验 SHA-256"))
            if (!sha256(part).equals(manifest.sha256, true)) { part.delete(); throw BadContent("SHA-256 校验失败：文件与目录登记不一致，已删除，请重新下载") }
            val old = File(parent, target.name + ".old")
            old.delete()
            val hadTarget = target.exists()
            if (hadTarget && !target.renameTo(old)) throw IllegalStateException("旧文件无法暂存，已保留原文件")
            if (!part.renameTo(target)) { old.takeIf { it.exists() }?.renameTo(target); throw IllegalStateException("文件切换失败，已恢复旧文件") }
            old.delete()
            val ready = Progress(State.READY, target.length(), target.length(), "下载完成")
            onProgress(ready); ready
        } catch (e: Throwable) {
            raf?.close()
            val failure = when (e) {
                is SourceHttp -> Failure.HTTP
                is BadContent -> Failure.CONTENT
                is java.io.IOException -> Failure.NETWORK
                else -> Failure.OTHER
            }
            val failed = Progress(State.FAILED, if (part.isFile) part.length() else 0L, manifest.bytes, e.message ?: "下载失败", DownloadMirrors.titleOf(manifest.url), failure)
            onProgress(failed); failed
        } finally { conn?.disconnect() }
    }

    /**
     * 多源下载：按 urls 顺序试。网络/HTTP 失败保留 .part 换下一个源续传；内容不对（大小/SHA）的 .part 删掉再换源。
     * 进度文案带源名，页面能看出正在从哪个镜像下；全部失败时把每个源的原因合在一句里。
     */
    fun downloadMirrored(entry: ModelDownloadCatalog.Entry, urls: List<String>, target: File, onProgress: (Progress) -> Unit = {}, isCancelled: () -> Boolean = { false }, allowInsecureHttp: Boolean = false): Progress {
        if (urls.isEmpty()) return Progress(State.FAILED, 0, entry.bytes, "没有可用的下载源", failure = Failure.OTHER).also(onProgress)
        val part = File(target.parentFile, target.name + ".part")
        val tried = mutableListOf<String>()
        urls.distinct().forEachIndexed { i, url ->
            val title = DownloadMirrors.titleOf(url)
            val p = download(Manifest(entry.targetPackageId, entry.id, url, entry.sha256, entry.bytes), target, { onProgress(it.copy(source = title)) }, isCancelled, allowInsecureHttp)
            if (p.state != State.FAILED) return p.copy(source = title)
            tried += "$title：${p.message}"
            if (p.failure == Failure.CONTENT) part.delete()
            if (i < urls.lastIndex) onProgress(Progress(State.DOWNLOADING, if (part.isFile) part.length() else 0L, entry.bytes, "换源重试（${i + 2}/${urls.size}）", title))
        }
        val failed = Progress(State.FAILED, if (part.isFile) part.length() else 0L, entry.bytes, "所有下载源都失败：" + tried.joinToString("；"), DownloadMirrors.titleOf(urls.last()), Failure.NETWORK)
        onProgress(failed)
        return failed
    }

    fun install(context: Context, entry: ModelDownloadCatalog.Entry, onProgress: (Progress) -> Unit = {}, isCancelled: () -> Boolean = { false }, allowInsecureHttp: Boolean = false): InstallResult =
        install(entry, File(context.filesDir, "models"), File(context.cacheDir, "model-dl").apply { mkdirs() }, onProgress) { e, target ->
            download(e, target, onProgress, isCancelled, allowInsecureHttp)
        }

    /** 一次安装的整包结论：entry 是最后处理的那条，供页面展示 */
    data class PackageResult(val entry: ModelDownloadCatalog.Entry, val missing: List<String>, val state: State, val message: String)

    /**
     * 依次装上包里缺的条目（归档在前、声码器在后）：某条目自身装好就继续下一条，下载失败或取消才停；
     * 纯 JVM，start() 把它放到应用级作用域里跑，单测用本地归档驱动。
     */
    fun installMissing(pkg: ModelPackage, entries: List<ModelDownloadCatalog.Entry>, modelsRoot: File, work: File, isActive: () -> Boolean = { true }, onProgress: (ModelDownloadCatalog.Entry, Progress) -> Unit = { _, _ -> }, fetch: (ModelDownloadCatalog.Entry, File) -> Progress): PackageResult {
        val dir = File(modelsRoot, pkg.dirName)
        var cur = entries.first()
        var last: InstallResult? = null
        for (e in entries) {
            if (!isActive()) break
            if (provides(e, pkg).none { it in pkg.missingIn(dir) }) continue
            cur = e
            last = install(e, modelsRoot, work, { onProgress(e, it) }, fetch)
            if (last.state != State.READY) break
        }
        val missing = pkg.missingIn(dir)
        val state = when {
            missing.isEmpty() -> State.READY
            last?.state == State.CANCELLED -> State.CANCELLED
            last?.state == State.FAILED -> State.FAILED
            else -> if (isActive()) State.FAILED else State.CANCELLED
        }
        val stillMissing = "「${pkg.title}」还缺：" + missing.joinToString("、")
        val msg = when {
            missing.isEmpty() -> "「${pkg.title}」已就绪"
            state == State.CANCELLED -> stillMissing + "（已取消，已下载部分保留，可续传）"
            last?.state == State.FAILED -> last.message + "；" + stillMissing // 把下载失败的原因带出来，页面只显示这一句
            else -> stillMissing
        }
        return PackageResult(cur, missing, state, msg)
    }

    /**
     * 纯 JVM 核心：fetch 负责把 entry 下载到给定归档文件（生产走 download()，测试可直接拷一个本地归档）。
     * 归档 → 解到缓存 → ModelInstaller 装进 files/models/<dirName>；单文件（声码器）→ .part 原子替换到位；最后按包的必需文件复核。
     */
    fun install(entry: ModelDownloadCatalog.Entry, modelsRoot: File, work: File, onProgress: (Progress) -> Unit = {}, fetch: (ModelDownloadCatalog.Entry, File) -> Progress): InstallResult {
        val pkg = ModelPackages.byId(entry.targetPackageId)
            ?: throw IllegalArgumentException("下载条目 ${entry.id} 指向未注册的模型包 ${entry.targetPackageId}")
        val dir = File(modelsRoot, pkg.dirName)
        val archive = File(work.apply { mkdirs() }, entry.id + ".download")
        try {
            // 归档：压缩包 + 解压副本 + 装进模型目录，按 3 倍压缩大小留空间
            if (entry.isArchive) require(work.usableSpace >= entry.bytes * 3 + (64L shl 20)) { "存储空间不足，解包 ${entry.title} 至少需要 ${entry.bytes * 3 / 1_048_576 + 64} MB" }
            val d = fetch(entry, archive)
            if (d.state != State.READY) return InstallResult(pkg, dir, pkg.missingIn(dir), d.state, d.message)
            if (entry.filePath != null) {
                val dst = File(dir, entry.filePath).canonicalFile
                if (!dst.path.startsWith(modelsRoot.canonicalPath + File.separator)) throw IllegalStateException("下载条目 ${entry.id} 的目标路径越出模型目录：${entry.filePath}")
                dst.parentFile?.mkdirs()
                val part = File(dst.parentFile, dst.name + ".part")
                archive.copyTo(part, overwrite = true)
                // 旧文件先改名暂存、新文件到位后再删：rename 失败（存储满 / 文件被占）不能把已经能用的旧文件弄丢
                val old = File(dst.parentFile, dst.name + ".old")
                old.delete()
                val hadOld = dst.exists() && dst.renameTo(old)
                if (!part.renameTo(dst)) {
                    part.delete()
                    if (hadOld) old.renameTo(dst)
                    throw IllegalStateException("无法写入 ${dst.name}，请检查存储空间")
                }
                if (hadOld) old.delete()
            } else {
                onProgress(Progress(State.VERIFYING, 0, entry.bytes, "正在解包"))
                val tmp = File(work, entry.id + ".extract").apply { deleteRecursively(); mkdirs() }
                val src = ModelArchive.extract(archive, tmp) { w -> onProgress(Progress(State.VERIFYING, w, entry.bytes, "正在解包")) }
                ModelImporter.installFrom(src, modelsRoot, pkg)
            }
            val missing = pkg.missingIn(dir)
            // 条目自己负责的文件都到位就算这条装好（READY）：包还缺别的条目要接着下，不能在这里判失败把后面的声码器挡掉
            val state = if (provides(entry, pkg).none { it in missing }) State.READY else State.FAILED
            val others = ModelDownloadCatalog.forPackage(pkg.id).filter { it.id != entry.id }.flatMap { provides(it, pkg) }
            val msg = if (missing.isEmpty()) "「${pkg.title}」已就绪" else "「${pkg.title}」还缺：" + missing.joinToString("、") + (if (state == State.READY && missing.any { it in others }) "（继续下载其余条目）" else "")
            onProgress(Progress(state, 0, 0, msg))
            return InstallResult(pkg, dir, missing, state, msg)
        } catch (e: Throwable) {
            val msg = e.message ?: e.javaClass.simpleName
            onProgress(Progress(State.FAILED, 0, 0, msg))
            return InstallResult(pkg, dir, pkg.missingIn(dir), State.FAILED, msg)
        } finally {
            archive.delete()
            File(work, entry.id + ".extract").deleteRecursively()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val b = ByteArray(1024 * 1024); while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
