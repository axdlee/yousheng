package com.yousheng.live.engine.tts

import android.util.Log
import kotlinx.coroutines.Dispatchers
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
 * 云端 TTS 引擎（ADR 0008 / 0009）：云端是唯一 TTS 路径（本地 CosyVoice3 / VoiceBag 已移除）。
 * 合成是整段一次请求、整段返回，不走流水线；speakerId 对应 [voices] 下标（0 = 设置里选定的音色）。
 */
class CloudTtsEngine(val cfg: CloudTtsConfig, customVoices: List<TtsVoice> = emptyList()) : TtsEngine {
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
        val v = voices.firstOrNull { it.speakerId == params.speakerId } ?: voices.first()
        val cosy = cfg.model.contains("CosyVoice", ignoreCase = true)
        val body = buildJsonObject {
            put("model", cfg.model)
            put("input", text)
            put("voice", v.ref ?: cfg.voice)
            put("response_format", "wav")
            if (cosy) { put("speed", (params.speed * cfg.speed).coerceIn(0.25f, 4f)); put("sample_rate", 24000) }
        }.toString()
        val gen = cancelGen.get()
        val t0 = System.currentTimeMillis()
        val c = (URL(cfg.endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 15_000; readTimeout = 60_000; doOutput = true
            setRequestProperty("Authorization", "Bearer " + cfg.apiKey)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        conns += c
        try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code != 200) {
                val msg = c.errorStream?.bufferedReader()?.readText()?.take(300) ?: ""
                c.disconnect()
                throw TtsException("云端 TTS 失败 HTTP " + code + " " + msg)
            }
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".part")
            c.inputStream.use { ins -> tmp.outputStream().use { ins.copyTo(it) } }
            if (cancelGen.get() != gen) { tmp.delete(); throw TtsException("已取消") }
            val head = WavHeader.read(tmp) ?: run { tmp.delete(); throw TtsException("云端 TTS 返回的不是 wav") }
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            val wall = System.currentTimeMillis() - t0
            val durationMs = head.durationMs
            SynthesisResult(target, durationMs, head.sampleRate, wall, if (durationMs > 0) wall / durationMs.toFloat() else 0f)
        } catch (e: Exception) {
            if (cancelGen.get() == gen) { lastFaultAt = System.currentTimeMillis(); lastFault = (e.message ?: e.javaClass.simpleName).take(200) }
            throw e
        } finally {
            runCatching { c.disconnect() }
            conns -= c
        }
    }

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
        fun fetchCustomVoices(cfg: CloudTtsConfig): List<TtsVoice> {
            if (!cfg.isConfigured) return emptyList()
            return runCatching {
                val c = (URL(cfg.baseUrl.trimEnd('/') + "/audio/voice/list").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000; readTimeout = 15_000; setRequestProperty("Authorization", "Bearer " + cfg.apiKey)
                }
                try {
                    if (c.responseCode != 200) return emptyList()
                    val arr = Json.parseToJsonElement(c.inputStream.bufferedReader().readText()).jsonObject["result"]?.jsonArray ?: return emptyList()
                    arr.mapNotNull { e ->
                        val o = e.jsonObject
                        val uri = o["uri"]?.jsonPrimitive?.content ?: return@mapNotNull null
                        val name = o["customName"]?.jsonPrimitive?.content ?: uri
                        if (!uri.startsWith("speech:")) return@mapNotNull null
                        TtsVoice(id = voiceIdOf(uri), speakerId = 0, displayName = name + "（克隆）", lang = "zh", ref = uri)
                    }
                } finally { c.disconnect() }
            }.getOrElse { Log.w(TAG, "拉取自定义音色失败: " + it.message); emptyList() }
        }

        fun presetVoices(model: String): List<TtsVoice> = when (model) {
            CloudTtsConfig.MODEL_COSYVOICE2 -> CloudTtsConfig.COSYVOICE2_PRESETS.map { n ->
                TtsVoice(id = voiceIdOf(n), speakerId = 0, displayName = presetDisplayName(n), lang = "zh", gender = presetGender(n), ref = model + ":" + n)
            }
            else -> emptyList()
        }

        /** 音色 id 只保留安全字符：既做 VoiceProfile.id，也进音频缓存文件名 */
        fun voiceIdOf(ref: String): String = VOICE_ID_PREFIX + ref.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(80)
        private fun displayNameOf(ref: String): String = ref.substringAfterLast(':').let { n -> presetDisplayName(n).takeIf { ref.count { c -> c == ':' } == 1 && ref.startsWith(CloudTtsConfig.MODEL_COSYVOICE2) } ?: n }
        private fun presetDisplayName(n: String): String = when (n) {
            "alex" -> "Alex（男声·沉稳）"; "benjamin" -> "Benjamin（男声·低音）"; "charles" -> "Charles（男声·叙述）"; "david" -> "David（男声·清朗）"
            "anna" -> "Anna（女声·温柔）"; "bella" -> "Bella（女声·亲切）"; "claire" -> "Claire（女声·知性）"; "diana" -> "Diana（女声·活力）"
            else -> n
        }
        private fun presetGender(n: String): String? = when (n) { "alex", "benjamin", "charles", "david" -> "male"; "anna", "bella", "claire", "diana" -> "female"; else -> null }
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
