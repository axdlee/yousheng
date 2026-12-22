package com.yousheng.live.engine.tts.moss

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 模型包里的 tts_browser_onnx_meta.json：只取张量名（层数、KV 直通顺序以文件为准） */
@Serializable
internal data class MossTtsMeta(val onnx: Onnx) {
    @Serializable
    data class Onnx(
        @SerialName("decode_input_names") val decodeInputNames: List<String>,
        @SerialName("decode_output_names") val decodeOutputNames: List<String>,
        @SerialName("local_fixed_sampled_frame_input_names") val localInputNames: List<String>,
        @SerialName("local_fixed_sampled_frame_output_names") val localOutputNames: List<String>,
    )

    companion object {
        fun load(file: File): MossTtsMeta = Json { ignoreUnknownKeys = true }.decodeFromString(file.readText())
    }
}
