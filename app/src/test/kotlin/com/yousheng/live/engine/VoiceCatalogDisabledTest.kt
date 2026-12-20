package com.yousheng.live.engine

import com.yousheng.live.core.model.VoiceProfile
import com.yousheng.live.engine.tts.VoiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}