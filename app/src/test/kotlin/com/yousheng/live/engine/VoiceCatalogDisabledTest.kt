package com.yousheng.live.engine

import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.VoiceCatalog
import com.yousheng.live.engine.tts.ZipVoiceProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 音色禁用态（用户 12-20：不想用但不想删）：禁用优先于一切引擎条件 */
class VoiceCatalogDisabledTest {
    private fun voice(disabled: Boolean) = VoiceProfile(
        id = "cloud-anna", engineId = "cloud", modelVersion = "cosyvoice2", speakerId = 0, displayName = "温言", disabled = disabled,
    )

    @Test fun disabledVoice_isUnavailableEvenWhenCloudReady() {
        assertEquals("已禁用", VoiceCatalog.unavailableReason(voice(true), "auto", localReady = true, cloudReady = true))
    }

    @Test fun enabledVoice_passesWhenCloudReady() {
        assertNull(VoiceCatalog.unavailableReason(voice(false), "auto", localReady = true, cloudReady = true))
    }

    /** 12-21 事故：本地克隆参考文本含英文被静默删行，主音色悄悄变成女声示例。现在：停用但要说出真实原因，修好即恢复 */
    private fun clone(disabled: Boolean) = VoiceProfile(
        id = "zv:laoyan", engineId = "zipvoice", modelVersion = "zipvoice-distill-int8-zh-en-emilia", speakerId = 3, displayName = "老严",
        tags = "zh,本地,克隆", builtin = false, disabled = disabled,
    )

    @Test fun brokenClone_isDisabledWithRealReason() {
        assertEquals("参考文本为空或含英文，本地引擎用不了", VoiceCatalog.unavailableReason(clone(true), "zipvoice", localReady = true, cloudReady = false, localUsable = false))
    }

    @Test fun fixedClone_recoversOnceReferenceTextIsUsable() {
        assertNull(VoiceCatalog.unavailableReason(clone(false), "zipvoice", localReady = true, cloudReady = false, localUsable = true))
        assertNull(VoiceCatalog.localProblem(clone(false), localReady = true, localUsable = true))
    }

    /** 2026-12-23 复审 H3：同步只管系统停用——用户手动禁用的不被恢复；系统停用的修好参考文本即恢复 */
    @Test fun syncKeepsManualDisable_andLiftsSystemDisableOnceUsable() {
        assertFalse(ZipVoiceProfiles.disabledAfterSync(userDisabled = false, broken = false))
        assertTrue(ZipVoiceProfiles.disabledAfterSync(userDisabled = false, broken = true))
        assertTrue(ZipVoiceProfiles.disabledAfterSync(userDisabled = true, broken = false))
        assertTrue(ZipVoiceProfiles.disabledAfterSync(userDisabled = true, broken = true))
    }

    @Test fun cloudVoice_hasNoLocalProblem() {
        assertNull(VoiceCatalog.localProblem(voice(true), localReady = true, localUsable = false))
    }
}