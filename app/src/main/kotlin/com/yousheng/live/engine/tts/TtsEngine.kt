package com.yousheng.live.engine.tts

import java.io.File

/** 音色（F-16 VoiceProfile 的引擎侧视图：id 与数据库 voice_profiles.id 一致）。 */
data class TtsVoice(val id: String, val speakerId: Int, val displayName: String, val lang: String, val gender: String? = null, /** 引擎侧的音色引用（云端 voice 串），本地引擎为 null */ val ref: String? = null, /** 云端克隆音色所属模型（硅基流动 voice/list 每条带 model，合成时按音色选模型）；预设与本地音色为 null = 用引擎配置的模型 */ val model: String? = null)

data class TtsParams(
    val speakerId: Int,
    val speed: Float = 1.0f,
    val lang: String = "zh",
    val emotion: String? = null,
    val instruction: String? = null,
    /** 段内句间停顿倍率（= Settings.pauseScale / 100，A2 节奏统一）：引擎自己分句合成时按句末 350 ms / 分号 150 ms × 该倍率拼接；默认 1 */
    val pauseScale: Float = 1f,
    /** 同一次合成的第几次重抽（A1 时长兜底，0 = 首次）：随机种子按文本固定的引擎（MOSS）据此换一份采样，否则重抽会得到逐样本相同的音频 */
    val attempt: Int = 0,
)

data class TtsCapabilities(
    val engineId: String,
    val modelVersion: String,
    val sampleRate: Int,
    val numSpeakers: Int,
    val supportsSpeed: Boolean,
    val supportsPitch: Boolean = false,
    /** V1.2：声音剧本能力位。不支持的项由 SoundScriptRenderer 明确降级，禁止把标签读成正文。 */
    val supportsInstruction: Boolean = false,
    val supportsEmotion: Boolean = false,
    val supportsParalinguistic: Boolean = false,
    val supportsEmphasis: Boolean = false,
    val supportsPace: Boolean = false,
)

/**
 * 渲染后的一段朗读：text 永远是干净正文（不含任何标签）；表演提示按引擎能力保留在字段里，
 * 由各 Adapter 决定如何映射（云端 CosyVoice2：只认 speed；其余提示按能力位降级）。
 * pauseAfterMs 由音频引擎插入精确静音，不交给模型。
 */
data class SpeechPart(
    val text: String,
    val pauseAfterMs: Long = 0,
    val emotion: String? = null,
    val emphasis: List<String> = emptyList(),
    val paralinguistic: String? = null,
    val instruction: String? = null,
    val speedScale: Float = 1f,
    /** 说话人角色（双人对话：非「主播」的角色用第二音色），null 表示主音色 */
    val role: String? = null,
)

data class SynthesisResult(val file: File, val durationMs: Long, val sampleRate: Int, val wallMs: Long, val rtf: Float)

class TtsException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** F-15 TtsEngine 契约：云端 TTS 按此接口接入（本地引擎已于 ADR 0009 移除，接口保留便于日后换服务商或再接入）。 */
/** 故障时间戳统一记 SystemClock.elapsedRealtime()（单调钟）：播放服务用「lastFaultAt ≥ 合成开始时刻」判断本次是否真故障，系统时间回拨不会把真故障误判成音色配置问题（第十一轮）。 */
interface FaultReportingTtsEngine {
    val lastFaultAt: Long
    val lastFault: String?
}

interface TtsEngine {
    val id: String
    val modelVersion: String
    val isPrepared: Boolean
    suspend fun prepare()
    fun listVoices(): List<TtsVoice>
    fun capabilities(): TtsCapabilities
    /** 同步合成到目标文件；调用方应保证已在 IO 线程，并按需用 cancel() 中断。 */
    suspend fun synthesize(text: String, params: TtsParams, target: File): SynthesisResult
    fun cancel()
    fun release()
}
