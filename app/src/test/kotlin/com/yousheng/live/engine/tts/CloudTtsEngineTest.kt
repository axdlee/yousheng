package com.yousheng.live.engine.tts

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

/** 云端克隆接口（硅基流动 /uploads/audio/voice、/audio/voice/deletions、voice/list 的 model 字段、按音色选模型）：本机 HTTP 桩核对请求形状 */
class CloudTtsEngineTest {

    private class Stub {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = mutableListOf<Pair<String, String>>()
        /** 原始请求体（multipart 里的二进制不走字符串） */
        val raw = mutableListOf<ByteArray>()
        var respond: (String) -> Pair<Int, ByteArray> = { 200 to "{}".toByteArray() }
        fun start() {
            server.createContext("/") { ex ->
                val bytes = ex.requestBody.readBytes()
                raw += bytes
                val body = bytes.toString(StandardCharsets.UTF_8)
                requests += (ex.requestMethod + " " + ex.requestURI.path) to body
                val (code, out) = respond(ex.requestURI.path + "\n" + body)
                ex.sendResponseHeaders(code, out.size.toLong())
                ex.responseBody.use { it.write(out) }
            }
            server.start()
        }

        fun stop() = server.stop(0)

        fun cfg(model: String = CloudTtsConfig.MODEL_COSYVOICE2) = CloudTtsConfig(baseUrl = "http://127.0.0.1:" + server.address.port + "/v1", apiKey = "test-key", model = model)
    }

    private fun withStub(block: (Stub) -> Unit) { val s = Stub(); s.start(); try { block(s) } finally { s.stop() } }

    private fun field(body: String, name: String): String? =
        Regex("name=\"" + name + "\"\r\n\r\n(.*?)\r\n", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)

    @Test
    fun cloneVoice_上传multipart并解析uri() = withStub { s ->
        val wav = CloudTtsEngine.wavBytes(ShortArray(1600) { (it * 7).toShort() }, 16000)
        s.respond = { 200 to "{\"uri\":\"speech:老周:clzqkmzkw01wpqr6h8lqco1gs:csiuaaqkrdrjowbzxixt\"}".toByteArray() }
        val v = CloudTtsEngine.cloneVoice(s.cfg(), wav, "audio/wav", "老周.wav", "老周", "晚上好，欢迎来到直播间。", CloudTtsConfig.MODEL_COSYVOICE2)
        val (head, body) = s.requests.single()
        assertEquals("POST /v1/uploads/audio/voice", head)
        assertTrue(head.isNotEmpty())
        assertEquals("FunAudioLLM/CosyVoice2-0.5B", field(body, "model"))
        assertEquals("老周", field(body, "customName"))
        assertEquals("晚上好，欢迎来到直播间。", field(body, "text"))
        // 文件名里的非 ASCII 字符被换成下划线；二进制原样在最后一段
        assertTrue(body.contains("name=\"file\"; filename=\"__.wav\"\r\nContent-Type: audio/wav\r\n\r\n"))
        val tail = s.raw.single().copyOfRange(s.raw.single().size - wav.size, s.raw.single().size)
        assertTrue(body, s.raw.single().let { it.asList().windowed(wav.size, 1, false).any { w -> w == wav.asList() } })
        assertEquals("speech:老周:clzqkmzkw01wpqr6h8lqco1gs:csiuaaqkrdrjowbzxixt", v.ref)
        assertEquals("老周", v.displayName)
        assertEquals(CloudTtsConfig.MODEL_COSYVOICE2, v.model)
        assertEquals(CloudTtsEngine.voiceIdOf(v.ref!!), v.id)
    }

    @Test
    fun cloneVoice_非200抛带状态码的异常() = withStub { s ->
        val wav = CloudTtsEngine.wavBytes(ShortArray(160), 16000)
        s.respond = { 400 to "{\"message\":\"bad audio\"}".toByteArray() }
        val e = assertThrows(TtsException::class.java) { CloudTtsEngine.cloneVoice(s.cfg(), wav, "audio/wav", "a.wav", "x", "y", CloudTtsConfig.MODEL_MOSS_TTSD) }
        assertTrue(e.message!!.contains("HTTP 400") && e.message!!.contains("bad audio"))
    }

    @Test
    fun deleteCustomVoice_按uri发json() = withStub { s ->
        s.respond = { 200 to "{}".toByteArray() }
        assertTrue(CloudTtsEngine.deleteCustomVoice(s.cfg(), "speech:a:b:c"))
        val (head, body) = s.requests.single()
        assertEquals("POST /v1/audio/voice/deletions", head)
        assertEquals("speech:a:b:c", Json.parseToJsonElement(body).jsonObject["uri"]!!.jsonPrimitive.content)
        s.requests.clear()
        s.respond = { 404 to "".toByteArray() }
        assertThrows(TtsException::class.java) { CloudTtsEngine.deleteCustomVoice(s.cfg(), "speech:a:b:c") }
    }

    @Test
    fun fetchCustomVoices_读model字段() = withStub { s ->
        s.respond = { 200 to "{\"result\":[{\"model\":\"fnlp/MOSS-TTSD-v0.5\",\"customName\":\"ys\",\"text\":\"t\",\"uri\":\"speech:ys:m:i\"},{\"model\":\"FunAudioLLM/CosyVoice2-0.5B\",\"customName\":\"leijun\",\"uri\":\"speech:leijun:c:i\"},{\"uri\":\"https://x/y.wav\"}]}".toByteArray() }
        val voices = CloudTtsEngine.fetchCustomVoices(s.cfg())!!
        assertEquals(listOf("speech:ys:m:i", "speech:leijun:c:i"), voices.map { it.ref })
        assertEquals("fnlp/MOSS-TTSD-v0.5", voices[0].model)
        assertEquals("FunAudioLLM/CosyVoice2-0.5B", voices[1].model)
    }

    @Test
    fun fetchCustomVoices_拉取失败返回null而不是空表() = withStub { s ->
        // 第七轮审计：以前失败返回 emptyList，调用方按「刷新后的表」去删库里不在表里的克隆，一次网络抖动就删光用户克隆的音色
        s.respond = { 500 to "boom".toByteArray() }
        assertNull(CloudTtsEngine.fetchCustomVoices(s.cfg()))
        s.respond = { 200 to "not json".toByteArray() }
        assertNull(CloudTtsEngine.fetchCustomVoices(s.cfg()))
    }

    @Test
    fun synthesize_克隆音色用自己的模型_预设用配置模型() = withStub { s ->
        val wav = CloudTtsEngine.wavBytes(ShortArray(1600), 16000)
        s.respond = { 200 to wav }
        val custom = listOf(TtsVoice(id = "cloud-speech-ys-m-i", speakerId = 0, displayName = "ys", lang = "zh", ref = "speech:ys:m:i", model = "fnlp/MOSS-TTSD-v0.5"))
        val eng = CloudTtsEngine(s.cfg(), custom)
        runBlocking {
            val out = File.createTempFile("ys-tts", ".wav")
            eng.synthesize("你好", TtsParams(eng.voices.first { it.model != null }.speakerId), out)
            eng.synthesize("你好", TtsParams(eng.voices.first { it.model == null }.speakerId), out)
        }
        val bodies = s.requests.map { Json.parseToJsonElement(it.second).jsonObject }
        assertEquals("fnlp/MOSS-TTSD-v0.5", bodies[0]["model"]!!.jsonPrimitive.content)
        assertEquals(CloudTtsConfig.MODEL_COSYVOICE2, bodies[1]["model"]!!.jsonPrimitive.content)
        // MOSS 请求体不带 CosyVoice 专有的 speed / sample_rate；CosyVoice 预设带 sample_rate
        assertEquals(null, bodies[0]["speed"])
        assertEquals("24000", bodies[1]["sample_rate"]!!.jsonPrimitive.content)
    }

    @Test
    fun synthesize_5xx重试一次后成功且不记故障() = withStub { s ->
        val wav = CloudTtsEngine.wavBytes(ShortArray(1600), 16000)
        var n = 0
        s.respond = { if (n++ == 0) 502 to "bad gateway".toByteArray() else 200 to wav }
        val eng = CloudTtsEngine(s.cfg(), retryDelayMs = 10)
        val out = File.createTempFile("ys-tts", ".wav")
        runBlocking { eng.synthesize("你好", TtsParams(0), out) }
        assertEquals(2, s.requests.size)
        assertEquals(0L, eng.lastFaultAt)
        assertEquals(wav.size.toLong(), out.length())
    }

    @Test
    fun synthesize_连续5xx只试两次并记故障() = withStub { s ->
        s.respond = { 503 to "busy".toByteArray() }
        val eng = CloudTtsEngine(s.cfg(), retryDelayMs = 10)
        val e = assertThrows(TtsException::class.java) { runBlocking { eng.synthesize("你好", TtsParams(0), File.createTempFile("ys-tts", ".wav")) } }
        assertTrue(e.message!!.contains("HTTP 503"))
        assertEquals(2, s.requests.size)
        // JVM 单测里 SystemClock.elapsedRealtime() 恒 0，只看故障文案
        assertTrue(eng.lastFault!!, eng.lastFault!!.contains("503"))
    }

    @Test
    fun synthesize_4xx不重试() = withStub { s ->
        s.respond = { 400 to "bad voice".toByteArray() }
        val eng = CloudTtsEngine(s.cfg(), retryDelayMs = 10)
        val e = assertThrows(TtsException::class.java) { runBlocking { eng.synthesize("你好", TtsParams(0), File.createTempFile("ys-tts", ".wav")) } }
        assertTrue(e.message!!.contains("HTTP 400"))
        assertEquals(1, s.requests.size)
        assertTrue(eng.lastFault!!, eng.lastFault!!.contains("400"))
    }

    @Test
    fun synthesize_连不上重试一次后报错() {
        val s = Stub(); s.start()
        val cfg = s.cfg()
        s.stop()   // 端口已关：每次连接都被拒
        val eng = CloudTtsEngine(cfg, retryDelayMs = 10)
        val e = assertThrows(TtsException::class.java) { runBlocking { eng.synthesize("你好", TtsParams(0), File.createTempFile("ys-tts", ".wav")) } }
        assertTrue(e.message!!, e.message!!.contains("连接失败"))
        assertTrue(eng.lastFault!!, eng.lastFault!!.contains("连接失败"))
    }

    @Test
    fun readTimeoutMs_随字数放大且夹在60秒到5分钟() {
        // 此前固定 60 s：长段落服务端还没合成完就在读阶段超时（ADR 0027）
        assertEquals(60_000, CloudTtsEngine.readTimeoutMs(0))
        assertEquals(60_000, CloudTtsEngine.readTimeoutMs(-5))
        assertEquals(72_000, CloudTtsEngine.readTimeoutMs(100))
        assertEquals(120_000, CloudTtsEngine.readTimeoutMs(500))
        assertEquals(300_000, CloudTtsEngine.readTimeoutMs(10_000))
    }
}
