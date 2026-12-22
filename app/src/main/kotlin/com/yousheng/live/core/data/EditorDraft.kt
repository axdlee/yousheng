package com.yousheng.live.core.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 编辑页草稿存进 SavedStateHandle（第二十轮审查）：直播中途切出去复制一段文字、系统把进程杀掉再回来，
 * 页面会重建，但 ViewModel 里未保存的修改会丢。编辑页 VM 在每次修改后把草稿序列化到这里，
 * 重建时同一条（或同一个新建页）的草稿优先于库里的内容；保存 / 放弃后清掉。
 * SavedStateHandle 只认 Bundle 能装的类型，所以内容存 JSON 字符串。
 */
object EditorDraft {
    const val KEY = "ys_editor_draft"

    @PublishedApi
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    inline fun <reified T> encode(value: T): String = json.encodeToString(value)

    /** 解析失败（字段改过名）返回 null：宁可不恢复，也不能让页面打不开 */
    inline fun <reified T> decode(text: String?): T? = text?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }
}
