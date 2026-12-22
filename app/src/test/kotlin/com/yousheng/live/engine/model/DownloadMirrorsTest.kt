package com.yousheng.live.engine.model

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest

class DownloadMirrorsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val gh = DownloadMirrors.all.first { it.id == "gh-proxy" }
    private val ids = listOf("modelscope", "official", "gh-proxy", "gh-proxy-org", "ghproxy-net", "ghfast", "gitmirror", "mirror-ghproxy", "moeyy")

    @Test fun 只改写Github地址() {
        val u = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/a.tar.bz2"
        assertEquals("https://gh-proxy.com/$u", DownloadMirrors.resolve(u, gh))
        assertEquals(u, DownloadMirrors.resolve(u, DownloadMirrors.OFFICIAL))
        assertEquals("https://www.modelscope.cn/models/x", DownloadMirrors.resolve("https://www.modelscope.cn/models/x", gh))
        assertEquals("GitHub 官方", DownloadMirrors.titleOf(u))
        assertEquals("gh-proxy.com", DownloadMirrors.titleOf("https://gh-proxy.com/$u"))
    }

    @Test fun `源顺序：指定源优先、其后按排名、没排名的垫后`() {
        assertEquals(ids, DownloadMirrors.order("auto", emptyList()).map { it.id })
        assertEquals(listOf("ghfast", "official") + ids.filter { it != "ghfast" && it != "official" }, DownloadMirrors.order("auto", listOf("ghfast", "official", "ghost")).map { it.id })
        assertEquals(listOf("moeyy", "ghfast") + ids.filter { it != "moeyy" && it != "ghfast" }, DownloadMirrors.order("moeyy", listOf("ghfast")).map { it.id })
        assertEquals(ids, DownloadMirrors.order("ghost", emptyList()).map { it.id }) // 不认识的 id 当自动
    }

    /** 前两个源连不上（本机 1 端口拒绝），第三个源是本地 HTTP 服务：应换源成功，进度里能看到源名与「换源重试」 */
    @Test fun `换源：前两个源失败第三个成功`() {
        val body = "hello-model".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/m.bin") { ex -> ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
        server.start()
        try {
            val ok = "http://127.0.0.1:" + server.address.port + "/m.bin"
            val bad = "http://127.0.0.1:1/nope"
            val e = ModelDownloadCatalog.Entry("m", "测试", ModelDownloadCatalog.Kind.TTS, bad, sha, body.size.toLong(), ModelPackages.ZIPVOICE.id, "m.bin")
            val target = File(tmp.root, "models/zipvoice-distill-int8/m.bin")
            val seen = mutableListOf<ModelDownloadManager.Progress>()
            val r = ModelDownloadManager.downloadMirrored(e, listOf(bad, bad + "2", ok), target, { seen += it }, allowInsecureHttp = true)
            assertEquals(ModelDownloadManager.State.READY, r.state)
            assertTrue(target.readBytes().contentEquals(body))
            assertEquals(ModelDownloadManager.Failure.NONE, r.failure)
            assertTrue(seen.any { it.message.startsWith("换源重试（2/3）") })
            assertTrue(seen.any { it.message.startsWith("换源重试（3/3）") })
            assertTrue(seen.any { it.state == ModelDownloadManager.State.DOWNLOADING && it.source == "GitHub 官方" && it.downloaded == body.size.toLong() })
        } finally { server.stop(0) }
    }

    @Test fun `条目的地址顺序：魔搭直链在前、镜像只改写GitHub地址`() {
        val gh = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vocos_24khz.onnx"
        val ms = "https://www.modelscope.cn/models/roarson/vocos_24khz.onnx/resolve/master/vocos_24khz.onnx"
        val order = DownloadMirrors.order("auto", listOf("ghfast", "modelscope"))
        val urls = DownloadMirrors.sourcesFor(gh, listOf(ms), order)
        // 排名 ghfast 第一、魔搭第二：魔搭直链紧跟其后，再是其余镜像改写地址，官方原地址垫底
        assertEquals(listOf("https://ghfast.top/$gh", ms), urls.take(2))
        assertTrue(urls.contains(gh)) // 官方源垫底
        assertEquals("魔搭直连", DownloadMirrors.titleOf(ms))
        // 魔搭上没有的条目：不出力，只剩镜像改写地址
        val noAlt = DownloadMirrors.sourcesFor(gh, emptyList(), order)
        // 魔搭上没有副本的条目不出魔搭地址
        assertEquals("https://ghfast.top/$gh", noAlt.first())
        assertTrue(noAlt.none { it == ms })
    }

    @Test fun `自填镜像：合法前缀进源列表并参与排序、非法给原因`() {
        try {
            DownloadMirrors.setCustomPrefix("https://my-mirror.example/api/")
            val c = DownloadMirrors.custom()!!
            assertEquals("custom", c.id)
            assertTrue(DownloadMirrors.all.any { it.id == "custom" })
            assertEquals("custom", DownloadMirrors.order("custom", emptyList()).first().id)
            assertEquals("https://my-mirror.example/api/https://github.com/a/b", DownloadMirrors.resolve("https://github.com/a/b", c))
            DownloadMirrors.setCustomPrefix("")
            assertEquals(null, DownloadMirrors.custom())
            assertEquals("镜像地址要以 https:// 开头，例如 https://gh-proxy.com/", DownloadMirrors.customProblem("gh-proxy.com"))
            assertEquals(null, DownloadMirrors.customProblem(" "))
            assertEquals(null, DownloadMirrors.customProblem("https://gh-proxy.com/"))
            // 下载只走 HTTPS：http 的自填源在下载时会被拒，这里就不放进来（复审修复）
            assertEquals("镜像地址要以 https:// 开头，例如 https://gh-proxy.com/", DownloadMirrors.customProblem("http://127.0.0.1:8787/"))
        } finally { DownloadMirrors.setCustomPrefix("") }
    }

    @Test fun 全部源失败时合并各源原因() {
        val e = ModelDownloadCatalog.Entry("m", "测试", ModelDownloadCatalog.Kind.TTS, "http://127.0.0.1:1/a", "0".repeat(64), 10, ModelPackages.ZIPVOICE.id, "m.bin")
        val r = ModelDownloadManager.downloadMirrored(e, listOf("http://127.0.0.1:1/a", "http://127.0.0.1:1/b"), File(tmp.root, "m.bin"), allowInsecureHttp = true)
        assertEquals(ModelDownloadManager.State.FAILED, r.state)
        assertEquals(ModelDownloadManager.Failure.NETWORK, r.failure)
        assertTrue(r.message, r.message.startsWith("所有下载源都失败：GitHub 官方："))
        assertEquals(2, Regex("GitHub 官方：").findAll(r.message).count())
        // 连不上的源测速 ok=false，且给出原因
        val probe = DownloadMirrors.probe("http://127.0.0.1:1/x", DownloadMirrors.OFFICIAL, connectMs = 500, readMs = 500)
        assertTrue(probe.ok.not())
        assertTrue(probe.note.isNotEmpty())
    }
}
