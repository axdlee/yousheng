package com.yousheng.live.engine.tts.moss

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对照 sentencepiece 0.2.3 生成的黄金向量（tools/tts-eval/moss-golden-gen.py），逐条比对 pieces 与 ids。
 *  JVM 单测里 android.jar 的 org.json 是空壳（isReturnDefaultValues），所以用 kotlinx.serialization 读黄金文件 */
class MossTokenizerTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream("moss/$name")!!.readBytes()

    private fun tokenizer() = MossTokenizer.load(resource("tokenizer.model"))

    @Test
    fun goldenPiecesAndIds() {
        val tok = tokenizer()
        val cases = Json.parseToJsonElement(String(resource("tokenizer_golden.json"), Charsets.UTF_8)).jsonArray
        assertTrue(cases.size >= 20)
        for (c in cases) {
            val o = c.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val expectIds = o["ids"]!!.jsonArray.map { it.jsonPrimitive.content.toInt() }
            val expectPieces = o["pieces"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertEquals("ids 不一致：$" + text + "\n pieces=" + tok.encodePieces(text), expectIds, tok.encodeIds(text).toList())
            assertEquals("pieces 不一致：$" + text, expectPieces, tok.encodePieces(text))
        }
    }

    @Test
    fun vocabAndSpecials() {
        val tok = tokenizer()
        assertEquals(16384, tok.vocabSize)
        assertEquals(0, tok.unknownId)
        // 句首空白符号之后才是整词放行的用户自定义片段
        assertEquals(listOf(6, 7), listOf(tok.encodeIds("<|audio_start|>").last(), tok.encodeIds("<|audio_end|>").last()))
    }

    @Test
    fun longTextIsDeterministicAndChunkable() {
        val tok = tokenizer()
        val text = ("今天给大家讲一个葫芦的手作故事：选料、打磨、上色，每一步都要耐心。").repeat(40)
        assertEquals(tok.encodeIds(text).toList(), tok.encodeIds(text).toList())
        assertTrue(tok.encodeIds(text).size > 1000)
    }
}