package com.yousheng.live.core.data

import com.yousheng.live.core.model.BroadcasterProfile
import com.yousheng.live.core.model.StageRule
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 闭环审计 B1：备份偏好要把主播档案/多音字规则/本地引擎参数一起带走；旧备份缺的字段为 null（恢复时保持本机现值，不用默认值覆盖）。 */
class BackupPrefsTest {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun richSettings() = Settings(
        lastPlanId = "plan-a", voiceId = "zv:test-news-female", duoVoiceId = "cloud-anna",
        voiceVolume = 0.6f, musicVolume = 0.3f, autogen = false, aiRatio = 0.7f,
        voiceMode = "random", ttsEngine = "zipvoice", thermalGuard = "standard",
        zipThreads = 6, zipSteps = 4, voiceStrict = true, pauseScale = 170, craftStage = "make",
        aiAutoReview = false, polyphoneFix = false, polyphoneRules = "[{\"from\":\"转\",\"to\":\"赚\"}]",
        asrModel = "paraformer", duckAttackMs = 180, duckReleaseMs = 900, takeoverRemindSec = 30,
        audioCacheMaxMb = 4096, mirrorId = "ms", mirrorCustom = "https://mirror.example/",
        onboarded = true,
        profile = BroadcasterProfile(name = "小筑", topics = listOf("葫芦手作"), background = "做了八年。", tone = "像老朋友", stages = listOf(StageRule("open", "开场", listOf("thoughts"), "轻一点"))),
    )

    @Test fun roundTripCarriesEveryNonSecretPreference() {
        val p = BackupManager.prefsOf(richSettings(), PttSettings(enabled = false, maxSeconds = 20, keepAsrLoaded = true))
        val back = json.decodeFromString<BackupManager.Prefs>(json.encodeToString(p))
        assertEquals(p, back)
        assertEquals("小筑", BroadcasterProfile.decode(back.profile).name)
        assertEquals("standard", back.thermalGuard)
        assertEquals(170, back.pauseScale ?: -1)
        assertEquals(false, back.aiAutoReview)
        assertEquals(true, back.pttKeepAsr)
        assertEquals(4, back.zipSteps ?: -1)
        assertEquals(true, back.voiceStrict)
        assertEquals("paraformer", back.asrModel)
        assertEquals(180, back.duckAttackMs ?: -1)
        assertEquals(900, back.duckReleaseMs ?: -1)
        assertEquals(30, back.takeoverRemindSec ?: -1)
        assertEquals(4096, back.audioCacheMaxMb ?: -1)
        assertEquals("ms", back.mirrorId)
        assertEquals("https://mirror.example/", back.mirrorCustom)
    }

    @Test fun oldBackupWithoutNewFieldsDecodesToNulls() {
        val old = "{\"planId\":\"p1\",\"voiceId\":\"zv:test-leijun-1\",\"duoVoiceId\":\"\",\"voiceVolume\":0.75,\"musicVolume\":0.2,\"autogen\":true,\"aiRatio\":0.5,\"ttsThreads\":0,\"ttsVariant\":\"\"}"
        val p = json.decodeFromString<BackupManager.Prefs>(old)
        assertEquals("p1", p.planId)
        assertNull(p.profile); assertNull(p.zipSteps); assertNull(p.polyphoneRules); assertNull(p.aiAutoReview); assertNull(p.pttEnabled)
        assertNull(p.asrModel); assertNull(p.duckAttackMs); assertNull(p.duckReleaseMs); assertNull(p.takeoverRemindSec); assertNull(p.audioCacheMaxMb); assertNull(p.mirrorId); assertNull(p.mirrorCustom)
    }

    @Test fun exportedJsonNeverCarriesKeysOrTokens() {
        val text = json.encodeToString(BackupManager.prefsOf(richSettings(), PttSettings()))
        assertFalse(text.contains("apiKey", ignoreCase = true))
        assertFalse(text.contains("sk-"))
        assertFalse(text.contains("remoteTokens"))
        assertTrue(text.contains("\"profile\""))
    }
}
