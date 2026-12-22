package com.yousheng.live.engine.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.net.HttpURLConnection
import java.net.URL

/**
 * 国内下载源：GitHub 官方 + 加速镜像（镜像地址 = 前缀 + 原始 GitHub 地址）+ 用户自填的镜像前缀。
 * 只改写 https://github.com/ 开头的地址，其它来源（魔搭等按条目单独登记的直链）原样保留。
 * 哪个源快只能由手机当时的网络决定（开发机走代理，测出来的不作数），所以提供：应用内测速 → 按结果排序 → 下载失败自动换源。
 */
object DownloadMirrors {
    const val AUTO = "auto"
    const val CUSTOM = "custom"
    /** 魔搭直连：不是前缀镜像，地址按条目登记在 ModelDownloadCatalog.Entry.altUrls（魔搭上没有的条目它不出力） */
    const val MODELSCOPE_ID = "modelscope"
    private const val MODELSCOPE_HOST = "https://www.modelscope.cn/"
    /** 测速结果多久算过期（超过就在下次下载前重测） */
    const val RANK_TTL_MS: Long = 24L * 60 * 60 * 1000

    data class Mirror(val id: String, val title: String, val note: String, val prefix: String)

    val OFFICIAL = Mirror("official", "GitHub 官方", "直连 github.com；国内网络常连不上或极慢", "")
    val MODELSCOPE = Mirror(MODELSCOPE_ID, "魔搭直连", "modelscope.cn 国内 CDN，不用科学上网；条目在魔搭有一致副本时才可用", "")
    val presets: List<Mirror> = listOf(
        MODELSCOPE,
        OFFICIAL,
        Mirror("gh-proxy", "gh-proxy.com", "加速镜像", "https://gh-proxy.com/"),
        Mirror("gh-proxy-org", "gh-proxy.org", "加速镜像", "https://gh-proxy.org/"),
        Mirror("ghproxy-net", "ghproxy.net", "加速镜像", "https://ghproxy.net/"),
        Mirror("ghfast", "ghfast.top", "加速镜像", "https://ghfast.top/"),
        Mirror("gitmirror", "hub.gitmirror.com", "加速镜像", "https://hub.gitmirror.com/"),
        Mirror("mirror-ghproxy", "mirror.ghproxy.com", "加速镜像", "https://mirror.ghproxy.com/"),
        Mirror("moeyy", "github.moeyy.xyz", "加速镜像", "https://github.moeyy.xyz/"),
    )

    /** 用户自填的镜像前缀（语音控制页）：AppGraph 启动后从设置同步进来，为空 = 没有自定义源 */
    @Volatile var customPrefix: String = ""
        private set

    fun setCustomPrefix(raw: String?) { customPrefix = raw?.trim().orEmpty() }

    /** 自填前缀 → 镜像；为空或不是 https:// 开头返回 null（download() 只走 HTTPS，http 的源放进来也会在下载时被拒） */
    fun parseCustom(raw: String): Mirror? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("https://", ignoreCase = true)) return null
        val host = s.substringAfter("://").substringBefore('/')
        if (host.isEmpty() || host.contains(' ')) return null
        return Mirror(CUSTOM, "自定义镜像", host, if (s.endsWith('/')) s else s + "/")
    }

    /** 页面即时校验：合法或留空返回 null，否则返回原因 */
    fun customProblem(raw: String): String? = when {
        raw.isBlank() -> null
        parseCustom(raw) == null -> "镜像地址要以 https:// 开头，例如 https://gh-proxy.com/"
        else -> null
    }

    val all: List<Mirror> get() = presets + listOfNotNull(custom())

    fun custom(): Mirror? = parseCustom(customPrefix)

    fun byId(id: String?): Mirror? = all.firstOrNull { it.id == id }

    /** 把 GitHub 地址换成走某个源；非 GitHub 地址或官方源原样返回 */
    fun resolve(url: String, mirror: Mirror): String =
        if (mirror.prefix.isNotEmpty() && url.startsWith("https://github.com/")) mirror.prefix + url else url

    /** 某个实际地址属于哪个源（给页面显示「正在从 xx 下载」） */
    fun titleOf(url: String): String = when {
        url.startsWith(MODELSCOPE_HOST) -> MODELSCOPE.title
        url.startsWith("https://huggingface.co/") -> "Hugging Face 官方"
        else -> all.lastOrNull { it.prefix.isNotEmpty() && url.startsWith(it.prefix) }?.title ?: OFFICIAL.title
    }

    /** 一个条目实际要试的地址顺序：魔搭的备用直链 → 各镜像改写后的 GitHub 地址（魔搭只对登记了 altUrls 的条目出力），去重 */
    fun sourcesFor(entryUrl: String, altUrls: List<String>, order: List<Mirror>): List<String> = order
        .flatMap { m -> if (m.id == MODELSCOPE_ID) altUrls else listOf(resolve(entryUrl, m)) }
        .distinct()

    /**
     * 一次下载要试的源顺序：用户指定的排第一，其余按最近测速排名（快的在前、测速失败的排后），没参加排名的排最后。
     * 用户固定了某个源时，失败后仍顺着列表换源，不会一个源卡死。
     */
    fun order(preferred: String, rank: List<String>): List<Mirror> {
        val rest = (rank.mapNotNull { byId(it) } + all.filter { it.id !in rank }).distinctBy { it.id }
        val first = byId(preferred)?.takeIf { preferred != AUTO } ?: return rest
        return (listOf(first) + rest).distinctBy { it.id }
    }

    /** 单个源测速结果：ok=false 时 note 是原因（HTTP 码 / 超时 / 返回网页） */
    data class Probe(val mirror: Mirror, val ok: Boolean, val bytesPerSec: Long, val ms: Long, val http: Int, val note: String)

    /**
     * 各源并行拉样本文件的前 [bytes] 字节（Range 请求）；结果快的在前、失败的在后。样本取 1 MiB：太小会被握手和首包等待淹没。
     * [altUrl] 是样本条目在魔搭的直链（有才测），魔搭和镜像一起排名，自动模式才会真的选到最快的那个。
     */
    suspend fun speedTest(sampleUrl: String, bytes: Int = 1024 * 1024, connectMs: Int = 5_000, readMs: Int = 6_000, altUrl: String? = null): List<Probe> = coroutineScope {
        // 样本地址按各前缀镜像去拉；魔搭不是前缀镜像，只测它自己的直链。
        // 样本不是 GitHub 地址时镜像改写不了（resolve 原样返回）：8 个镜像探同一个 URL 只是白耗流量还把排名变成噪声，只测官方
        (all.filter { it.id != MODELSCOPE_ID && (it.id == OFFICIAL.id || resolve(sampleUrl, it) != sampleUrl) }
            .map { m -> async(Dispatchers.IO) { probe(sampleUrl, m, bytes, connectMs, readMs) } } +
            listOfNotNull(altUrl?.let { a -> async(Dispatchers.IO) { probe(a, MODELSCOPE, bytes, connectMs, readMs) } })).awaitAll()
            .sortedWith(compareByDescending<Probe> { it.ok }.thenByDescending { it.bytesPerSec })
    }

    fun probe(sampleUrl: String, mirror: Mirror, bytes: Int = 1024 * 1024, connectMs: Int = 5_000, readMs: Int = 6_000): Probe {
        var conn: HttpURLConnection? = null
        val t0 = System.nanoTime()
        fun elapsed() = (System.nanoTime() - t0) / 1_000_000
        try {
            conn = (URL(resolve(sampleUrl, mirror)).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectMs; readTimeout = readMs; instanceFollowRedirects = true
                setRequestProperty("Range", "bytes=0-" + (bytes - 1))
            }
            val code = conn.responseCode
            if (code !in 200..299 && code != HttpURLConnection.HTTP_PARTIAL) return Probe(mirror, false, 0, elapsed(), code, "HTTP $code")
            var got = 0
            var head = ""
            var firstMs = 0L
            conn.inputStream.use { s ->
                val buf = ByteArray(64 * 1024)
                while (got < bytes) {
                    val n = s.read(buf, 0, minOf(buf.size, bytes - got))
                    if (n < 0) break
                    if (got == 0) { head = String(buf, 0, minOf(n, 8), Charsets.ISO_8859_1); firstMs = elapsed() }
                    got += n
                }
            }
            val ms = elapsed()
            // 速度按首块到达后的吞吐算：小样本若把 TLS 握手和首包等待算进去，几 MB/s 的源会被压成几十 KB/s
            val bodyMs = (ms - firstMs).coerceAtLeast(1)
            val bodyBytes = (got - minOf(got, 64 * 1024)).toLong().coerceAtLeast(1)
            // 镜像挂掉时常用 200 返回一张网页，按「不是文件」处理
            val html = (conn.contentType ?: "").contains("text/html", true) || head.startsWith("<!DO") || head.startsWith("<htm")
            if (got <= 0 || html) return Probe(mirror, false, 0, ms, code, if (html) "返回网页而不是文件" else "无内容")
            val speed = if (got > 64 * 1024) bodyBytes * 1000L / bodyMs else got * 1000L / maxOf(1L, ms)
            return Probe(mirror, true, speed, ms, code, "")
        } catch (e: Exception) {
            return Probe(mirror, false, 0, elapsed(), 0, when (e) {
                is java.net.SocketTimeoutException -> "超时"
                is java.net.UnknownHostException -> "域名解析失败"
                is javax.net.ssl.SSLException -> "证书/握手失败"
                else -> e.message?.take(40) ?: e.javaClass.simpleName
            })
        } finally { conn?.disconnect() }
    }
}