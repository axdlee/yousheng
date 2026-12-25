package com.yousheng.live.engine.tts

import com.yousheng.live.core.model.VoiceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 云端音色复制 / 删除 / 同步规则（防「复制后一同步就被删」「预设副本误标云端克隆」「误删服务商克隆」回归）。 */
class VoiceCatalogRulesTest {
    private val model = CloudTtsConfig.MODEL_COSYVOICE2
    private val presetRef = model + ":claire"
    private val cloneUri = "speech:xiaozhu:" + model + ":abcd1234"

    private fun cloud(id: String, name: String, builtin: Boolean, params: String) = VoiceProfile(
        id = id, engineId = CloudTtsEngine.ID, modelVersion = model, speakerId = 1, displayName = name,
        builtin = builtin, params = params,
    )

    @Test fun onlyServerSyncedCloneOriginalCountsAsRemoteClone() {
        val original = cloud(CloudTtsEngine.voiceIdOf(cloneUri), "小筑", true, cloneUri)
        val cloneCopy = cloud("cloud-copy01", "小筑 副本", false, cloneUri)
        val presetCopy = cloud("cloud-copy02", "Claire 副本", false, presetRef)
        val preset = cloud(CloudTtsEngine.voiceIdOf("claire"), "Claire", true, presetRef)

        assertTrue(VoiceCatalog.isCloudCloneOriginal(original))
        assertFalse(VoiceCatalog.isCloudCloneOriginal(cloneCopy))
        assertFalse(VoiceCatalog.isCloudCloneOriginal(presetCopy))
        assertFalse(VoiceCatalog.isCloudCloneOriginal(preset))
    }

    @Test fun canDeleteVoiceCoversCopiesAndUserClonesButKeepsBuiltinPresets() {
        assertTrue(VoiceCatalog.canDeleteVoice(cloud("cloud-abc12345", "Claire 副本", false, presetRef)))
        assertTrue(VoiceCatalog.canDeleteVoice(cloud(CloudTtsEngine.voiceIdOf(cloneUri), "小筑", true, cloneUri)))
        assertFalse(VoiceCatalog.canDeleteVoice(cloud(CloudTtsEngine.voiceIdOf("claire"), "Claire", true, presetRef)))

        val localClone = VoiceProfile(id = "zv:mine", engineId = "zv", modelVersion = "m", speakerId = 0, displayName = "我的声音")
        val localSample = VoiceProfile(id = "zv:test-leijun-1", engineId = "zv", modelVersion = "m", speakerId = 0, displayName = "远山")
        assertTrue(VoiceCatalog.canDeleteVoice(localClone))
        assertFalse(VoiceCatalog.canDeleteVoice(localSample))
    }

    @Test fun staleCloudIdsNeverDeletesUserCopiesOnlyMissingBuiltinRows() {
        val preset = cloud(CloudTtsEngine.voiceIdOf("claire"), "Claire", true, presetRef)
        val presetCopy = cloud("cloud-copy02", "Claire 副本", false, presetRef)
        val oldClone = cloud(CloudTtsEngine.voiceIdOf(cloneUri), "已删除的旧克隆", true, cloneUri)
        val cloneCopy = cloud("cloud-copy09", "小筑 副本", false, cloneUri)
        val existing = listOf(preset, presetCopy, oldClone, cloneCopy)

        // 本次云端列表只有 claire 预设（用户换了模型 / 服务商删了克隆，副本不在 freshIds 里）
        val gone = VoiceCatalog.staleCloudIds(existing, setOf(preset.id))
        assertEquals(listOf(oldClone.id), gone)
        // 全部在列表里时零删除
        assertTrue(VoiceCatalog.staleCloudIds(existing, setOf(preset.id, presetCopy.id, oldClone.id, cloneCopy.id)).isEmpty())
    }

    @Test fun presetCopyMetaShowsPresetCopyInsteadOfCloudClone() {
        val copy = cloud("cloud-abcdef12", "晚安女声", false, presetRef)
        val m = VoiceCatalog.meta(copy)
        assertEquals("晚安女声", m.name)
        assertEquals("Claire", m.original)
        assertEquals("CosyVoice2 · 预设副本", m.note)
        assertFalse(m.sample)
        assertEquals(VoiceCatalog.FAMILY_CLOUD, m.family)
    }
}
