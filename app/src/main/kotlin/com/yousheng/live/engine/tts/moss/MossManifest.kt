package com.yousheng.live.engine.tts.moss

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * assets/tts/moss_voices.json：官方 browser_poc_manifest.json 的提炼（tools/tts-eval/moss-asset-gen.py），
 * 只留运行需要的提示模板、采样默认值与 18 个内置音色的提示音频码；模型权重仍走模型包下载。
 */
@Serializable
internal data class MossManifest(
    @SerialName("format_version") val formatVersion: Int = 1,
    @SerialName("tts_config") val ttsConfig: TtsConfig,
    @SerialName("prompt_templates") val promptTemplates: PromptTemplates,
    @SerialName("generation_defaults") val generationDefaults: GenerationDefaults,
    @SerialName("builtin_voices") val builtinVoices: List<BuiltinVoice>,
    val source: String = "",
) {
    @Serializable
    data class TtsConfig(
        @SerialName("n_vq") val nVq: Int,
        @SerialName("audio_pad_token_id") val audioPadTokenId: Int,
        @SerialName("pad_token_id") val padTokenId: Int,
        @SerialName("audio_start_token_id") val audioStartTokenId: Int,
        @SerialName("audio_end_token_id") val audioEndTokenId: Int,
        @SerialName("audio_user_slot_token_id") val audioUserSlotTokenId: Int,
        @SerialName("audio_assistant_slot_token_id") val audioAssistantSlotTokenId: Int,
        @SerialName("audio_codebook_sizes") val audioCodebookSizes: List<Int>,
        @SerialName("vocab_size") val vocabSize: Int,
    )

    @Serializable
    data class PromptTemplates(
        @SerialName("user_prompt_prefix_token_ids") val userPromptPrefixTokenIds: List<Int>,
        @SerialName("user_prompt_after_reference_token_ids") val userPromptAfterReferenceTokenIds: List<Int>,
        @SerialName("assistant_prompt_prefix_token_ids") val assistantPromptPrefixTokenIds: List<Int>,
    )

    @Serializable
    data class GenerationDefaults(
        @SerialName("max_new_frames") val maxNewFrames: Int,
        @SerialName("do_sample") val doSample: Boolean = true,
        @SerialName("sample_mode") val sampleMode: String = "fixed",
    )

    @Serializable
    data class BuiltinVoice(
        val voice: String,
        @SerialName("display_name") val displayName: String,
        val group: String,
        @SerialName("audio_file") val audioFile: String = "",
        /** 提示音频码：每帧一行、每行 nVq 个码本取值 */
        @SerialName("prompt_audio_codes") val promptAudioCodes: List<IntArray>,
    ) {
        val lang: String get() = when {
            group.startsWith("Chinese") -> "zh"
            group.startsWith("English") -> "en"
            group.startsWith("Japanese") -> "ja"
            else -> group.take(2).lowercase()
        }
        val female: Boolean get() = group.endsWith("Female")
        /** 去掉 "CN "/"EN "/"JP " 分组前缀后的名字 */
        val shortName: String get() = displayName.substringAfter(' ').ifBlank { voice }
    }

    companion object {
        const val ASSET = "tts/moss_voices.json"
        private val json = Json { ignoreUnknownKeys = true }

        fun load(context: Context): MossManifest =
            context.assets.open(ASSET).bufferedReader().use { json.decodeFromString(it.readText()) }
    }
}
