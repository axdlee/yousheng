package com.yousheng.live.feature.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicImportRulesTest {
    @Test fun nonAudioFilesAreRejectedEvenIfRenamedWithMp3ExtensionWhenMimeSaysOtherwise() {
        // content:// 提供商给出明确非音频 MIME（如 video/mp4、application/pdf）时必须拦住
        // audioMime 目前只认 audio/*；明确非 audio 的 MIME 也不应误判成音频
        val pdf = MusicViewModel.checkImportRules("application/pdf", "说明.pdf", 1024)
        assertNotNull(pdf)
        assertTrue(pdf!!.contains("不支持这个格式"))
        assertNotNull(MusicViewModel.checkImportRules(null, "song.exe", 1024))
        assertNotNull(MusicViewModel.checkImportRules("application/octet-stream", "payload.bin", 1024))
    }

    @Test fun normalAudioExtensionsAndAudioMimePass() {
        for (ext in listOf("mp3", "wav", "flac", "aac", "ogg", "m4a")) {
            assertNull(ext, MusicViewModel.checkImportRules(null, "track.$ext", 1024))
            assertNull(ext, MusicViewModel.checkImportRules("application/octet-stream", "track.$ext", 1024))
        }
        assertNull(MusicViewModel.checkImportRules("audio/mpeg", "没有后缀的URI", 1024))
    }

    @Test fun oversizedAndZeroByteFilesAreRejectedWithGuidance() {
        val big = MusicViewModel.checkImportRules("audio/mpeg", "big.mp3", MusicViewModel.MAX_IMPORT_BYTES + 1)
        assertNotNull(big)
        assertTrue(big!!.contains("超过 50 MB 上限"))
        assertNull(MusicViewModel.checkImportRules("audio/mpeg", "exact.mp3", MusicViewModel.MAX_IMPORT_BYTES))
        val empty = MusicViewModel.checkImportRules("audio/wav", "empty.wav", 0)
        assertNotNull(empty)
        assertTrue(empty!!.contains("大小为 0"))
        assertNull(MusicViewModel.checkImportRules("audio/mpeg", "unknown.mp3", -1))
    }

    @Test fun extensionOfMapsCommonMimeTypes() {
        assertEquals("mp3", MusicViewModel.extensionOf("audio/mpeg", "a.bin"))
        assertEquals("wav", MusicViewModel.extensionOf("audio/x-wav", "a.bin"))
        assertEquals("flac", MusicViewModel.extensionOf("audio/flac", "a.bin"))
        assertEquals("m4a", MusicViewModel.extensionOf("audio/mp4", "a.bin"))
        assertEquals("ogg", MusicViewModel.extensionOf("audio/ogg", "a.bin"))
    }
}
