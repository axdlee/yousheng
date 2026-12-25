package com.yousheng.live

import com.yousheng.live.engine.model.LocalTtsBootstrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/** 瘦身包无模型引导与「装好/配好立即生效」决策测试（ADR 0030） */
class LocalTtsBootstrapTest {
    private val defaultLocal = LocalTtsBootstrap.PREFERRED_LOCAL_VOICE_ID

    @Test
    fun defaultLocalVoiceIdMatchesZipVoiceSampleConvention() {
        assertEquals("zv:" + "test-" + "lei" + "jun-1", defaultLocal)
        assertTrue(defaultLocal.startsWith("zv:test-"))
    }

    @Test
    fun pickDefaultLocalVoicePrefersYuanshanThenUserCloneThenAnyLocal() {
        val ids = listOf("zv:my-clone", defaultLocal, "zv:test-other")
        assertEquals(defaultLocal, LocalTtsBootstrap.pickDefaultLocalVoice(ids))
        assertEquals("zv:my-clone", LocalTtsBootstrap.pickDefaultLocalVoice(listOf("zv:test-other", "zv:my-clone")))
        assertEquals("zv:test-other", LocalTtsBootstrap.pickDefaultLocalVoice(listOf("zv:test-other")))
        assertNull(LocalTtsBootstrap.pickDefaultLocalVoice(emptyList()))
    }

    @Test
    fun zipInstallKeepsExistingValidLocalOrCloudVoice() {
        val active = listOf("zv:my-clone", defaultLocal, "cloud-anna")
        assertNull(LocalTtsBootstrap.voiceAfterZipInstall("zv:my-clone", active, active.filter { it.startsWith("zv:") }))
        assertNull(LocalTtsBootstrap.voiceAfterZipInstall("cloud-anna", active, active.filter { it.startsWith("zv:") }))
    }

    @Test
    fun zipInstallFillsBlankOrStaleVoiceWithLocalDefault() {
        val locals = listOf(defaultLocal, "zv:test-other")
        assertEquals(defaultLocal, LocalTtsBootstrap.voiceAfterZipInstall("", activeVoiceIds = listOf(defaultLocal, "cloud-anna"), localVoiceIds = locals))
        // 瘦身包升级前指向已删除本地模型的音色：已不在 activeIds 里，应换成刚下好的本地音色
        assertEquals(defaultLocal, LocalTtsBootstrap.voiceAfterZipInstall("zv:deleted-one", activeVoiceIds = listOf(defaultLocal), localVoiceIds = locals))
        // 本地列表为空时兜底用任意启用音色
        assertEquals("cloud-anna", LocalTtsBootstrap.voiceAfterZipInstall("", activeVoiceIds = listOf("cloud-anna"), localVoiceIds = emptyList()))
        assertNull(LocalTtsBootstrap.voiceAfterZipInstall("", activeVoiceIds = emptyList<String>(), localVoiceIds = emptyList<String>()))
    }

    @Test
    fun engineAfterLocalInstallOnlySwitchesUnusableFixedEnginesToAuto() {
        assertNull(LocalTtsBootstrap.engineAfterLocalInstall("auto", fixedEngineReady = false))
        assertNull(LocalTtsBootstrap.engineAfterLocalInstall("cloud", fixedEngineReady = false))
        assertNull(LocalTtsBootstrap.engineAfterLocalInstall("zipvoice", fixedEngineReady = true))
        assertEquals("auto", LocalTtsBootstrap.engineAfterLocalInstall("zipvoice", fixedEngineReady = false))
        assertEquals("auto", LocalTtsBootstrap.engineAfterLocalInstall("suxin-light", fixedEngineReady = false))
    }

    @Test
    fun cloudSaveKeepsValidMainVoiceButFixesBlankOrInvalid() {
        assertNull(LocalTtsBootstrap.voiceAfterCloudSave("zv:my-clone", listOf("zv:my-clone", "cloud-anna"), "cloud-anna"))
        assertNull(LocalTtsBootstrap.voiceAfterCloudSave("cloud-anna", listOf("cloud-anna"), "cloud-anna"))
        assertEquals("cloud-anna", LocalTtsBootstrap.voiceAfterCloudSave("", listOf("cloud-anna"), "cloud-anna"))
        assertEquals("cloud-anna", LocalTtsBootstrap.voiceAfterCloudSave("zv:missing", listOf("cloud-anna"), "cloud-anna"))
    }

    @Test
    fun cloudSaveRespectsWorkingFixedEngineButRescuesBrokenFixedEngine() {
        assertNull(LocalTtsBootstrap.engineAfterCloudSave("auto", fixedEngineReady = true))
        assertNull(LocalTtsBootstrap.engineAfterCloudSave("zipvoice", fixedEngineReady = true))
        assertEquals("auto", LocalTtsBootstrap.engineAfterCloudSave("zipvoice", fixedEngineReady = false))
        assertEquals("auto", LocalTtsBootstrap.engineAfterCloudSave("moss-nano", fixedEngineReady = false))
    }

    @Test
    fun fallbackRecheckOnlyFiresForTtsOutageMusicBedNotManualMusicOrSilence() {
        val outage = LocalTtsBootstrap.FALLBACK_MUSIC_PREFIX + "，先用底乐垫场 1 分钟后重试：模型未就绪"
        assertTrue(LocalTtsBootstrap.shouldRecheckAfterFallback(phaseIsMusicOnly = true, statusText = outage, relevantChange = true))
        assertFalse(LocalTtsBootstrap.shouldRecheckAfterFallback(phaseIsMusicOnly = true, statusText = outage, relevantChange = false))
        // 用户手动点的「只听音乐」不能被打断
        assertFalse(LocalTtsBootstrap.shouldRecheckAfterFallback(phaseIsMusicOnly = true, statusText = "只听音乐 · 5 分钟", relevantChange = true))
        // 留白或正常播讲中不动
        assertFalse(LocalTtsBootstrap.shouldRecheckAfterFallback(phaseIsMusicOnly = false, statusText = outage, relevantChange = true))
        assertFalse(LocalTtsBootstrap.shouldRecheckAfterFallback(phaseIsMusicOnly = true, statusText = "", relevantChange = true))
    }

    @Test
    fun 默认远山音色id与示例前缀一致() {
        assertEquals("zv:test-lei" + "jun-1", LocalTtsBootstrap.PREFERRED_LOCAL_VOICE_ID)
    }

    @Test
    fun zipInstallReplacesUnusableCloudVoiceWhenCloudKeyMissing() {
        assertEquals(
            defaultLocal,
            LocalTtsBootstrap.voiceAfterZipInstall("cloud-anna", listOf("cloud-anna", defaultLocal), listOf(defaultLocal), cloudConfigured = false),
        )
        assertNull(
            LocalTtsBootstrap.voiceAfterZipInstall("cloud-anna", listOf("cloud-anna", defaultLocal), listOf(defaultLocal), cloudConfigured = true),
        )
    }

    @Test
    fun localInstallSwitchesCloudOnlyEngineToAutoWhenCloudKeyMissing() {
        assertEquals("auto", LocalTtsBootstrap.engineAfterLocalInstall("cloud", fixedEngineReady = false, cloudConfigured = false))
        assertNull(LocalTtsBootstrap.engineAfterLocalInstall("cloud", fixedEngineReady = false, cloudConfigured = true))
        assertNull(LocalTtsBootstrap.engineAfterLocalInstall("auto", fixedEngineReady = false, cloudConfigured = false))
    }
}