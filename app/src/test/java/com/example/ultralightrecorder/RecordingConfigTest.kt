package com.example.ultralightrecorder

import com.example.ultralightrecorder.settings.AudioSourceOption
import com.example.ultralightrecorder.settings.FpsOption
import com.example.ultralightrecorder.settings.PresetOption
import com.example.ultralightrecorder.settings.RecordingConfig
import com.example.ultralightrecorder.settings.ResolutionOption
import com.example.ultralightrecorder.settings.VideoCodecOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingConfigTest {

    @Test
    fun highQualityPresetConfigures1080p60Hardware() {
        val cfg = RecordingConfig().applyPreset(PresetOption.HIGH_QUALITY)
        assertEquals(ResolutionOption.P1080, cfg.resolution)
        assertEquals(FpsOption.FPS_60, cfg.fps)
        assertEquals(VideoCodecOption.H264, cfg.codec)
        assertEquals(16, cfg.videoBitrateMbps)
        assertTrue(cfg.preferHardwareEncoder)
    }

    @Test
    fun powerSavePresetLowersTargetTo720p30() {
        val cfg = RecordingConfig().applyPreset(PresetOption.POWER_SAVE)
        assertEquals(ResolutionOption.P720, cfg.resolution)
        assertEquals(FpsOption.FPS_30, cfg.fps)
        assertEquals(6, cfg.videoBitrateMbps)
    }

    @Test
    fun audioNoneRequiresNoMicPermission() {
        assertFalse(AudioSourceOption.NONE.needsRecordAudioPermission)
        assertTrue(AudioSourceOption.MIC.needsRecordAudioPermission)
        assertTrue(AudioSourceOption.INTERNAL.needsInternalCapture)
        assertTrue(AudioSourceOption.MIC_AND_INTERNAL.needsInternalCapture)
    }
}
