package com.yousheng.live.core.data

import com.yousheng.live.core.model.MaterialSegment
import com.yousheng.live.core.model.ProgramSegment
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 方案段 / 素材分段的 JSON 编解码；段整体存一列，保证 revision 原子切换。 */
object PlanCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encodeSegments(segments: List<ProgramSegment>): String = json.encodeToString(segments)
    fun decodeSegments(text: String): List<ProgramSegment> = json.decodeFromString(text)
    fun encodeMaterialSegments(segments: List<MaterialSegment>): String = json.encodeToString(segments)
    fun decodeMaterialSegments(text: String): List<MaterialSegment> = json.decodeFromString(text)
}
