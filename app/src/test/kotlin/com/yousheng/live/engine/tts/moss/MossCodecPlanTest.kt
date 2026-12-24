package com.yousheng.live.engine.tts.moss

import com.yousheng.live.engine.tts.TtsException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** 声码器流式喂法对着模型包里的真实 codec_browser_onnx_meta.json 验（张量名与状态形状以文件为准）；原生部分在模拟器 / 真机验 */
class MossCodecPlanTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun real(): MossCodecMeta = json.decodeFromString(javaClass.getResourceAsStream("/moss/codec_browser_onnx_meta.json")!!.readBytes().decodeToString())

    @Test fun realMeta_54进54出_52个状态直通ByName() {
        val plan = MossCodecPlan(real())
        assertEquals(16, plan.nVq)
        assertEquals(54, plan.inputCount)
        assertEquals(54, plan.outputCount)
        assertEquals(52, plan.stateCount)
        // 4 个 transformer 偏移 + 12 层 × (offset / keys / values / positions)
        assertEquals("audio", plan.outputName(0))
        assertEquals("audio_lengths", plan.outputName(1))
        val keysOut = (0 until plan.outputCount).first { plan.outputName(it) == "attn_cached_keys_out_0" }
        assertEquals(keysOut, plan.loopTarget("attn_cached_keys_0"))
        assertEquals(-1, plan.loopTarget("audio_codes"))
        assertEquals(-1, plan.loopTarget("audio_code_lengths"))
    }

    @Test fun realMeta_状态初值按官方reset_偏移KV为0位置为负1() {
        val plan = MossCodecPlan(real())
        assertTrue((plan.initialOf("transformer_offset_0") as IntArray).contentEquals(IntArray(1)))
        assertTrue((plan.initialOf("attn_offset_5") as IntArray).contentEquals(IntArray(1)))
        assertTrue((plan.initialOf("attn_cached_keys_0") as FloatArray).all { it == 0f })
        assertEquals(1 * 4 * 500 * 64, (plan.initialOf("attn_cached_values_0") as FloatArray).size)
        assertEquals(1 * 4 * 1600 * 64, (plan.initialOf("attn_cached_keys_11") as FloatArray).size)
        // positions 初值 -1：喂 0 会把注意力位置错一位（Mac 同码 SNR 只剩 3.9 dB）
        // 上下文依次 500,500,500,500,800,800,1200,1200,1600,1600,1600,1600
        val pos = plan.initialOf("attn_cached_positions_4") as IntArray
        assertEquals(800, pos.size)
        assertTrue(pos.all { it == -1 })
        assertEquals(500, (plan.initialOf("attn_cached_positions_3") as IntArray).size)
        assertEquals(1600, (plan.initialOf("attn_cached_positions_11") as IntArray).size)
        assertEquals(OrtGraphNative.INT32, plan.typeOf("attn_cached_positions_3"))
        assertEquals(OrtGraphNative.FLOAT, plan.typeOf("attn_cached_keys_3"))
        assertEquals(OrtGraphNative.INT32, plan.typeOf("audio_codes"))
        assertTrue(plan.shapeOf("audio_codes").contentEquals(intArrayOf(1, 0, 16)))
        assertTrue(plan.shapeOf("attn_cached_values_7").contentEquals(intArrayOf(1, 4, 1200, 64)))
        // 12 层 KV 上下文 500,500,500,500,800,800,1200,1200,1600,1600,1600,1600：状态约 25.4 MB，全部留在原生侧
        assertTrue("stateBytes=${plan.stateBytes}", plan.stateBytes in 25_000_000L..25_500_000L)
    }

    @Test fun 输出名乱序也按名字对上() {
        val m = real()
        val shuffled = m.copy(onnx = m.onnx.copy(decodeStepOutputNames = m.onnx.decodeStepOutputNames.reversed()))
        val plan = MossCodecPlan(shuffled)
        assertEquals(52, plan.stateCount)
        for (i in 0 until plan.inputCount) {
            val t = plan.loopTarget(m.onnx.decodeStepInputNames[i])
            if (t >= 0) assertTrue(plan.outputName(t).endsWith("_out_" + m.onnx.decodeStepInputNames[i].substringAfterLast('_')) || plan.outputName(t).startsWith("transformer_offset_out_"))
        }
        // 原下标 2（audio, audio_lengths 之后第一个）倒序后落在倒数第 3 个
        assertEquals(plan.outputCount - 3, plan.loopTarget("transformer_offset_0"))
    }

    private fun synthetic(streaming: String, outputs: String = "[\"a\",\"audio\",\"audio_lengths\",\"o_out\",\"k_out\"]"): String = """{"codec_config":{"num_quantizers":4},"onnx":{"decode_step_input_names":["audio_codes","audio_code_lengths","o","k"],"decode_step_output_names":$outputs},"streaming_decode":$streaming}"""

    @Test fun 缺状态输出或多出未知输入都报清楚() {
        val tf = """{"transformer_offsets":[{"input_name":"o","output_name":"missing_out","shape":[1]}],"attention_caches":[]}"""
        try { MossCodecPlan(json.decodeFromString(synthetic(tf))); fail("应当报状态输出不存在") } catch (e: TtsException) { assertTrue(e.message!!, e.message!!.contains("missing_out")) }
        val unknown = """{"transformer_offsets":[],"attention_caches":[]}"""
        try { MossCodecPlan(json.decodeFromString(synthetic(unknown))); fail("应当报未知输入") } catch (e: TtsException) { assertTrue(e.message!!, e.message!!.contains("未知输入")) }
    }

    @Test fun 旧版meta没有streaming_decode_报配置读不出来() {
        val f = File.createTempFile("codec_meta", ".json")
        try {
            f.writeText("""{"codec_config":{"num_quantizers":16},"onnx":{}}""")
            try { MossCodecMeta.load(f); fail("应当报读不出来") } catch (e: TtsException) { assertTrue(e.message!!, e.message!!.contains("声码器配置读不出来")) }
        } finally { f.delete() }
    }
}
