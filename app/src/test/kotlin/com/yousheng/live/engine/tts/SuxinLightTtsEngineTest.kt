package com.yousheng.live.engine.tts

import com.yousheng.live.engine.model.ModelPackages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuxinLightTtsEngineTest {
    @Test fun groupPaddingAndToneChanges() {
        val front = SuxinFrontend(sequenceOf("你好 n i 3 h ao 3", "不 b u 4", "是 sh i 4", "hello h ə l ˈ o ʊ"),
            mapOf("^" to 1, "$" to 2, "_" to 0, "n" to 10, "i" to 39, "3" to 66, "h" to 14, "ao" to 32,
                "b" to 4, "u" to 49, "4" to 67, "2" to 65, "sh" to 20, "。" to 69,
                "ə" to 78, "l" to 11, "ˈ" to 104, "o" to 28, "ʊ" to 82))
        assertEquals(listOf(1,10,39,66,0,14,32,66,0,69,0,2), front.encode("你好。").single().map { it.toInt() })
        assertEquals(listOf(1,4,49,65,0,20,39,67,0,2), front.encode("不是").single().map { it.toInt() })
        assertEquals(listOf(1,14,78,11,104,28,82,0,2), front.encode("hello").single().map { it.toInt() })
        // 没有标点的 200 字：只有超过音素上限才兜底切开（官方分句最长 120 字，整句一次送，不逢标点硬切）
        val long = front.encode("你好".repeat(100))
        assertTrue(long.all { it.size <= SuxinFrontend.MAX_PHONEMES + 1 && it.first() == 1L && it.last() == 2L })
        assertEquals(1, front.encode("你好。你好。你好。").size)
        assertEquals(2, long.size)
    }

    @Test fun modelPackage_isRegisteredWithRuntimeFiles() {
        val pkg = ModelPackages.SUXIN_LIGHT
        assertEquals(SuxinLightTtsEngine.ID, pkg.id)
        assertEquals(SuxinLightTtsEngine.MODEL_DIR, pkg.dirName)
        assertTrue(pkg.required.contains("model.int8.onnx"))
        assertTrue(pkg.required.contains("tokens.txt"))
        assertTrue(pkg.required.contains("lexicon.txt"))
    }

    @Test fun voiceAndIdentity_areStable() {
        assertTrue(!com.yousheng.live.core.data.isLegacyVoiceId(SuxinLightTtsEngine.VOICE_ID))
        assertEquals("sx:light", SuxinLightTtsEngine.VOICE_ID)
        assertEquals(22050, SuxinLightTtsEngine.SAMPLE_RATE)
        assertEquals("suxin-light", SuxinLightTtsEngine.ID)
        assertEquals(0.88f, SuxinLightTtsEngine.DEFAULT_SPEED, 0.001f)
    }
}
