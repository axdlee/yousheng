package com.yousheng.live.engine.tts

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 云端 TTS 配置（OpenAI 兼容 POST {baseUrl}/audio/speech）。Key 只在内存与 Keystore 密文里，禁止写进代码/文档。 */
data class CloudTtsConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val voice: String = "",
    val speed: Float = 1f,
) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()
    val endpoint: String get() = baseUrl.trimEnd('/') + "/audio/speech"

    companion object {
        /** 硅基流动（2026-12-19 实测：CosyVoice2 预设 8 音色 + 账号自定义克隆音色，24 kHz 单声道 wav，5.5 s 音频约 0.6 s 返回） */
        const val SILICONFLOW_URL = "https://api.siliconflow.cn/v1"
        const val MODEL_COSYVOICE2 = "FunAudioLLM/CosyVoice2-0.5B"
        const val MODEL_MOSS_TTSD = "fnlp/MOSS-TTSD-v0.5"
        /** CosyVoice2 预设音色（接口 voice 形如 "FunAudioLLM/CosyVoice2-0.5B:alex"，8 个均已逐个请求验证返回 200） */
        val COSYVOICE2_PRESETS = listOf("alex", "anna", "bella", "benjamin", "charles", "claire", "david", "diana")
        val PRESET_PROVIDERS = listOf("硅基流动" to SILICONFLOW_URL)
        val PRESET_MODELS = listOf(MODEL_COSYVOICE2, MODEL_MOSS_TTSD)
    }
}

/**
 * 云端 TTS 引擎（ADR 0008 / 0009 / 0010 修订）：云端优先；没配 Key、云端失败或选「只用本地」时由本地 ZipVoice / Suxin-Light 兜底（CosyVoice3 / VoiceBag 已移除）。
 * 合成是整段一次请求、整段返回，不走流水线；speakerId 对应 [voices] 下标（0 = 设置里选定的音色）。
 */
class CloudTtsEngine(val cfg: CloudTtsConfig, customVoices: List<TtsVoice> = emptyList(), private val retryDelayMs: Long = 1_000L) : TtsEngine {
    /** 一次合成允许写盘的最大字节数：24 kHz 16-bit 单声道约合 93 分钟，超出说明服务商返回了异常内容 */
    private val maxAudioBytes = 256L * 1024 * 1024
    override val id: String = ID
    override val modelVersion: String = cfg.model
    @Volatile private var prepared = false
    /** 多段并行合成：每次调用各自一条连接；cancel() 递增代次并断开全部在途连接 */
    private val conns = java.util.concurrent.CopyOnWriteArrayList<HttpURLConnection>()
    private val cancelGen = java.util.concurrent.atomic.AtomicLong(0)
    /** 最近一次非取消的合成失败（HTTP 非 200 / 网络 / 格式），供播放服务决定是否进入冷却 */
    @Volatile var lastFaultAt = 0L; @Volatile var lastFault: String? = null

    /** 引擎侧音色表：设置选定的音色排第 0，之后是该模型的预设，再是账号里的自定义克隆音色（按 id 排序保证下标稳定） */
    val voices: List<TtsVoice> = buildList {
        // 设置选定了音色就排第 0；未选则第 0 个是预设首个音色
        cfg.voice.takeIf { it.isNotBlank() }?.let { ref -> add(TtsVoice(id = voiceIdOf(ref), speakerId = 0, displayName = customVoices.firstOrNull { it.ref == ref }?.displayName ?: displayNameOf(ref), lang = "zh", ref = ref)) }
        (presetVoices(cfg.model) + customVoices.sortedBy { it.id }).forEach { v -> if (none { it.id == v.id }) add(v.copy(speakerId = size)) }
    }

    override val isPrepared: Boolean get() = prepared

    override suspend fun prepare() { prepared = true }

    override fun listVoices(): List<TtsVoice> = voices

    override fun capabilities(): TtsCapabilities = TtsCapabilities(
        engineId = id, modelVersion = modelVersion, sampleRate = 24000, numSpeakers = voices.size, supportsSpeed = true,
    )

    override suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult = withContext(Dispatchers.IO) {
        // 指定的音色不在表里（服务商删了克隆 / 表没刷新）就报错让上层回退，不静默换成第 0 个音色（对白双音色会变成同一人）
        val v = voices.firstOrNull { it.speakerId == params.speakerId } ?: throw TtsException("云端音色（speakerId=" + params.speakerId + "）不在当前音色表里，请刷新音色表或换一个音色")
        // 克隆音色可能属于另一个云端模型（CosyVoice2 / MOSS-TTSD 都能克隆）：按音色选模型，预设音色沿用配置的模型
        val model = v.model ?: cfg.model
        val cosy = model.contains("CosyVoice", ignoreCase = true)
        val body = buildJsonObject {
            put("model", model)
            put("input", text)
            put("voice", v.ref ?: cfg.voice)
            put("response_format", "wav")
            if (cosy) { put("speed", (params.speed * cfg.speed).coerceIn(0.25f, 4f)); put("sample_rate", 24000) }
        }.toString()
        val gen = cancelGen.get()
        val t0 = System.currentTimeMillis()
        fun cancelled() = cancelGen.get() != gen
        if (cancelled()) throw TtsException("已取消")
        val first: Any = try { requestOnce(body, text.length, gen, t0, target) } catch (e: Retryable) { e }
        if (first is SynthesisResult) return@withContext first
        val retry = first as Retryable
        // 被 cancel() 断开导致的失败不是故障，也不重试
        if (cancelled()) throw TtsException("已取消", retry)
        Log.w(TAG, "云端 TTS 首次失败，" + retry.delayMs + " ms 后重试一次: " + retry.message)
        delay(retry.delayMs)
        if (cancelled()) throw TtsException("已取消", retry)
        try {
            requestOnce(body, text.length, gen, t0, target)
        } catch (e: Retryable) {
            if (cancelled()) throw TtsException("已取消", e)
            lastFaultAt = android.os.SystemClock.elapsedRealtime(); lastFault = (e.message ?: e.javaClass.simpleName).take(200)
            throw TtsException(e.message ?: "云端 TTS 失败", e)
        }
    }

    /**
     * 单次请求。可重试的失败（连接 / 发送阶段的 IOException、HTTP 5xx、429）抛 [Retryable] 且不记故障，由 [synthesize] 决定是否再来一次；
     * 4xx、读响应阶段失败、返回的不是 wav 按原样抛并记故障。合成一次可能十几秒，读阶段超时不重试（等待翻倍还可能重复计费）。
     */
    private fun requestOnce(body: String, textLength: Int, gen: Long, t0: Long, target: File): SynthesisResult {
        val c = (URL(cfg.endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 15_000; readTimeout = readTimeoutMs(textLength); doOutput = true
            setRequestProperty("Authorization", "Bearer " + cfg.apiKey)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        conns += c
        return try {
            val code = try {
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                c.responseCode
            } catch (e: IOException) {
                // 还没拿到响应码就断了（连不上 / 连接超时 / 发送失败）：这次没产出音频，可以再来一次
                throw Retryable("云端 TTS 连接失败: " + (e.message ?: e.javaClass.simpleName), retryDelayMs)
            }
            if (code != 200) {
                val msg = com.yousheng.live.engine.ai.LlmClient.redact(c.errorStream?.bufferedReader()?.readText(), cfg.apiKey)
                val retryAfterMs = c.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.times(1000)
                c.disconnect()
                if (code == 429 || code in 500..599) {
                    // 429 按服务商给的 Retry-After 等（夹到 1–10 s），没给就用默认间隔
                    throw Retryable("云端 TTS 失败 HTTP " + code + " " + msg, (retryAfterMs ?: retryDelayMs).coerceIn(1_000L, 10_000L))
                }
                throw TtsException("云端 TTS 失败 HTTP " + code + " " + msg)
            }
            target.parentFile?.mkdirs()
            // .part 只在本函数里存在：成功改名，失败 / 取消一律删掉，不留半截文件占存储（复审 M12）
            val tmp = File(target.parentFile, target.name + ".part")
            val head = try {
                c.inputStream.use { ins ->
                    tmp.outputStream().use { sink ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            total += n
                            // 一条素材的音频正常几十 MB 以内：服务商出错还回 200、给了异常大的内容时，不把它整份写进存储
                            if (total > maxAudioBytes) throw TtsException("云端 TTS 返回的音频超过 " + maxAudioBytes / (1024 * 1024) + " MB，已放弃")
                            sink.write(buf, 0, n)
                        }
                    }
                }
                if (cancelGen.get() != gen) throw TtsException("已取消")
                val parsed = WavHeader.read(tmp) ?: throw TtsException("云端 TTS 返回的不是 wav")
                if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
                parsed
            } finally { tmp.delete() }
            val wall = System.currentTimeMillis() - t0
            val durationMs = head.durationMs
            SynthesisResult(target, durationMs, head.sampleRate, wall, if (durationMs > 0) wall / durationMs.toFloat() else 0f)
        } catch (e: Exception) {
            if (cancelGen.get() != gen) throw TtsException("已取消", e)   // 被抢占后连接被 cancel() 断开：不是故障
            if (e is Retryable) throw e
            lastFaultAt = android.os.SystemClock.elapsedRealtime(); lastFault = (e.message ?: e.javaClass.simpleName).take(200)
            throw e
        } finally {
            runCatching { c.disconnect() }
            conns -= c
        }
    }

    /** 可重试的一次失败（连接阶段 IOException、HTTP 5xx / 429）：不记故障，由 [synthesize] 决定是否再来一次 */
    private class Retryable(message: String, val delayMs: Long) : IOException(message)


    override fun cancel() {
        cancelGen.incrementAndGet()
        conns.forEach { runCatching { it.disconnect() } }
        conns.clear()
    }

    override fun release() { cancel(); prepared = false }

    companion object {
        const val ID = "cloud"
        const val VOICE_ID_PREFIX = "cloud-"
        private const val TAG = "YS/CloudTTS"

        /** 拉取账号自定义克隆音色（硅基流动 GET /audio/voice/list，返回 uri 直接当 voice 用）；失败返回空表并记日志 */
        /** 拉取服务商的克隆音色；返回 null = 这次没拉到（网络 / 非 200），调用方要保留旧表，不能当成「账号没有克隆」 */
        fun fetchCustomVoices(cfg: CloudTtsConfig): List<TtsVoice>? {
            if (!cfg.isConfigured) return emptyList()
            return runCatching {
                val c = (URL(cfg.baseUrl.trimEnd('/') + "/audio/voice/list").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000; readTimeout = 15_000; setRequestProperty("Authorization", "Bearer " + cfg.apiKey)
                }
                try {
                    if (c.responseCode != 200) { Log.w(TAG, "拉取自定义音色失败 HTTP " + c.responseCode + "，保留旧表"); return null }
                    val arr = Json.parseToJsonElement(c.inputStream.bufferedReader().readText()).jsonObject["result"]?.jsonArray ?: return emptyList()
                    arr.mapNotNull { e ->
                        val o = e.jsonObject
                        val uri = o["uri"]?.jsonPrimitive?.content ?: return@mapNotNull null
                        val name = o["customName"]?.jsonPrimitive?.content ?: uri
                        if (!uri.startsWith("speech:")) return@mapNotNull null
                        TtsVoice(id = voiceIdOf(uri), speakerId = 0, displayName = name, lang = "zh", ref = uri, model = o["model"]?.jsonPrimitive?.content)
                    }
                } finally { c.disconnect() }
            }.getOrElse { Log.w(TAG, "拉取自定义音色失败: " + it.message + "，保留旧表"); null }
        }

        /**
         * 上传克隆音色到硅基流动（POST /uploads/audio/voice，multipart：model / customName / text 必填，file 为参考音频）。
         * 2026-12-20 Mac 实测：CosyVoice2 与 MOSS-TTSD 都接受 wav，返回 {uri: "speech:<名>:<id>:<id>"}，uri 直接当合成用的 voice；
         * 同一个 customName 再传一次会生成新的 uri（服务商不去重），要换声音先删旧的。
         */
        fun cloneVoice(cfg: CloudTtsConfig, audio: ByteArray, mime: String, fileName: String, customName: String, text: String, model: String): TtsVoice {
            if (!cfg.isConfigured) throw TtsException("还没配置云端 TTS 的 API Key")
            if (customName.isBlank()) throw TtsException("克隆音色需要一个名字")
            if (text.isBlank()) throw TtsException("克隆音色需要参考音频的原文")
            val boundary = "----YouSheng" + java.util.UUID.randomUUID().toString().replace("-", "")
            val crlf = "\r\n".toByteArray(Charsets.UTF_8)
            fun field(name: String, value: String): ByteArray = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").toByteArray(Charsets.UTF_8) + value.toByteArray(Charsets.UTF_8) + crlf
            // 文件名只留 ASCII：multipart 头是按字节拼的，中文名在部分服务端会被截断
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "ref.wav" }
            val body = java.io.ByteArrayOutputStream().apply {
                write(field("model", model)); write(field("customName", customName.trim())); write(field("text", text.trim()))
                write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + safeName + "\"\r\nContent-Type: " + mime + "\r\n\r\n").toByteArray(Charsets.UTF_8))
                write(audio); write(crlf)
                write(("--" + boundary + "--\r\n").toByteArray(Charsets.UTF_8))
            }.toByteArray()
            val c = (URL(cfg.baseUrl.trimEnd('/') + "/uploads/audio/voice").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 15_000; readTimeout = 120_000; doOutput = true
                setRequestProperty("Authorization", "Bearer " + cfg.apiKey)
                setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary)
                setFixedLengthStreamingMode(body.size)
            }
            try {
                c.outputStream.use { it.write(body) }
                val code = c.responseCode
                val rawTxt = (if (code == 200) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                // 失败体可能回显 Key：脱敏后再拼进异常；成功体要取 uri，不脱敏
                // 成功体要完整解析出 uri：只取前 400 字可能把 uri 截掉，调用方报失败、用户再点一次就是重复克隆（复审 M12）
                val txt = if (code == 200) rawTxt.take(65_536) else com.yousheng.live.engine.ai.LlmClient.redact(rawTxt, cfg.apiKey)
                if (code != 200) throw TtsException("上传克隆音色失败 HTTP " + code + " " + txt)
                val uri = Json.parseToJsonElement(txt).jsonObject["uri"]?.jsonPrimitive?.content ?: throw TtsException("上传克隆音色：服务商没有返回 uri")
                Log.i(TAG, "云端克隆音色已上传 model=" + model + " bytes=" + audio.size + " uri=" + uri)
                return TtsVoice(id = voiceIdOf(uri), speakerId = 0, displayName = customName.trim(), lang = "zh", ref = uri, model = model)
            } finally { c.disconnect() }
        }

        /** 删除账号里的克隆音色（POST /audio/voice/deletions，JSON {uri}）；非 200 抛异常，调用方据此决定要不要删本地这一行 */
        fun deleteCustomVoice(cfg: CloudTtsConfig, uri: String): Boolean {
            if (!cfg.isConfigured) throw TtsException("还没配置云端 TTS 的 API Key")
            val body = buildJsonObject { put("uri", uri) }.toString()
            val c = (URL(cfg.baseUrl.trimEnd('/') + "/audio/voice/deletions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 15_000; readTimeout = 30_000; doOutput = true
                setRequestProperty("Authorization", "Bearer " + cfg.apiKey)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            try {
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                if (code != 200) throw TtsException("删除云端音色失败 HTTP " + code + " " + com.yousheng.live.engine.ai.LlmClient.redact(c.errorStream?.bufferedReader()?.readText(), cfg.apiKey))
                Log.i(TAG, "云端克隆音色已删除 uri=" + uri)
                return true
            } finally { c.disconnect() }
        }

        /**
         * 读超时随文本长度放大（ADR 0027）：服务端合成一段的耗时 ≈ RTF × 音频时长，此前固定 60 s，长段落会在读阶段超时且按口径不重试。
         * 每字 120 ms（中文约 4 字/秒音频 × 云端 RTF 0.1–0.27 再留一倍余量），下限 60 s、上限 5 分钟。
         */
        internal fun readTimeoutMs(textLength: Int): Int = (60_000L + textLength.coerceAtLeast(0) * 120L).coerceAtMost(300_000L).toInt()

        /** 16 位单声道 PCM 封成 wav（录音上传云端克隆用；云端接受任意采样率，不重采样） */
        fun wavBytes(pcm: ShortArray, sampleRate: Int): ByteArray {
            val data = pcm.size * 2
            val b = java.nio.ByteBuffer.allocate(44 + data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()); b.putInt(36 + data); b.put("WAVE".toByteArray()); b.put("fmt ".toByteArray())
            b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(sampleRate); b.putInt(sampleRate * 2); b.putShort(2); b.putShort(16)
            b.put("data".toByteArray()); b.putInt(data)
            pcm.forEach { b.putShort(it) }
            return b.array()
        }

        fun presetVoices(model: String): List<TtsVoice> = when (model) {
            CloudTtsConfig.MODEL_COSYVOICE2 -> CloudTtsConfig.COSYVOICE2_PRESETS.map { n ->
                TtsVoice(id = voiceIdOf(n), speakerId = 0, displayName = presetDisplayName(n), lang = "zh", gender = presetGender(n), ref = model + ":" + n)
            }
            else -> emptyList()
        }

        /** 音色 id 只保留安全字符：既做 VoiceProfile.id，也进音频缓存文件名 */
        fun voiceIdOf(ref: String): String = VOICE_ID_PREFIX + ref.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(80)
        private fun displayNameOf(ref: String): String = ref.substringAfterLast(':').let { n -> presetDisplayName(n).takeIf { ref.count { c -> c == ':' } == 1 && ref.startsWith(CloudTtsConfig.MODEL_COSYVOICE2) && n in VoiceCatalog.CLOUD_PRESETS } ?: n }
        /** 预设显示名用中文雅名（VoiceCatalog）；原名在音色管理页的「原名」栏显示 */
        private fun presetDisplayName(n: String): String = VoiceCatalog.cloudPresetName(n) ?: n
        private fun presetGender(n: String): String? = VoiceCatalog.cloudPresetGender(n)
    }
}

/** 最小 RIFF/WAVE 头解析：取采样率、声道数与数据段时长 */
/** 最小 WAV 头解析：服务端流式写出的文件 RIFF/data 长度可能是 0xFFFFFFFF（未知），此时用实际文件长度算时长。 */
internal object WavHeader {
    fun read(f: File): Result? {
        if (!f.exists() || f.length() < 44) return null
        f.inputStream().use { ins ->
            val h = ByteArray(12); if (ins.read(h) != 12) return null
            if (String(h, 0, 4) != "RIFF" || String(h, 8, 4) != "WAVE") return null
            var pos = 12L
            var rate = 0; var ch = 0; var bits = 16; var data = 0L
            while (pos + 8 <= f.length()) {
                val hd = ByteArray(8); if (ins.read(hd) != 8) break
                pos += 8
                val id = String(hd, 0, 4)
                val size = java.nio.ByteBuffer.wrap(hd, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                if (id == "fmt ") {
                    val b = ByteArray(size.toInt()); ins.read(b); pos += size
                    val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    ch = bb.getShort(2).toInt(); rate = bb.getInt(4); bits = bb.getShort(14).toInt()
                } else if (id == "data") {
                    data = if (size == 0xffffffffL || pos + size > f.length()) f.length() - pos else size
                    break
                } else {
                    var left = size
                    while (left > 0) { val n = ins.skip(left); if (n <= 0) break; left -= n; pos += n }
                }
                if (pos % 2 == 1L) { ins.read(); pos++ }
            }
            if (rate <= 0 || ch <= 0 || data <= 0) return null
            return Result(rate, ch, data * 1000 / (rate.toLong() * ch * (bits / 8)))
        }
    }
    class Result(val sampleRate: Int, val channels: Int, val durationMs: Long)
}
