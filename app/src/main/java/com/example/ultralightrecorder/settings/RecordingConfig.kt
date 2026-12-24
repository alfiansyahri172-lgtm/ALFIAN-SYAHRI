package com.example.ultralightrecorder.settings

import android.media.MediaFormat

enum class ResolutionOption(val id: String, val width: Int, val height: Int, val label: String) {
    AUTO("auto", 0, 0, "Auto"),
    P480("480p", 854, 480, "480p"),
    P720("720p", 1280, 720, "720p"),
    P1080("1080p", 1920, 1080, "1080p");

    companion object {
        fun fromId(id: String): ResolutionOption =
            entries.firstOrNull { it.id == id } ?: P1080
    }
}

enum class FpsOption(val value: Int, val label: String) {
    AUTO(0, "Auto"),
    FPS_24(24, "24 FPS"),
    FPS_30(30, "30 FPS"),
    FPS_60(60, "60 FPS"),
    FPS_90(90, "90 FPS"),
    FPS_120(120, "120 FPS");

    companion object {
        fun fromValue(v: Int): FpsOption =
            entries.firstOrNull { it.value == v } ?: FPS_60
    }
}

enum class VideoCodecOption(val id: String, val mimeType: String, val label: String) {
    H264("h264", MediaFormat.MIMETYPE_VIDEO_AVC, "H.264 (AVC)"),
    H265("h265", MediaFormat.MIMETYPE_VIDEO_HEVC, "H.265 (HEVC)");

    companion object {
        fun fromId(id: String): VideoCodecOption =
            entries.firstOrNull { it.id == id } ?: H264
    }
}

enum class AudioSourceOption(val id: String, val labelId: String, val labelEn: String) {
    NONE("none", "Nonaktif", "Off"),
    MIC("mic", "Mikrofon", "Microphone"),
    INTERNAL("internal", "Audio internal", "Internal audio"),
    MIC_AND_INTERNAL("both", "Mikrofon + Internal", "Microphone + Internal");

    fun label(lang: LanguageOption): String = if (lang == LanguageOption.EN) labelEn else labelId

    val needsRecordAudioPermission: Boolean
        get() = this != NONE

    val needsInternalCapture: Boolean
        get() = this == INTERNAL || this == MIC_AND_INTERNAL

    companion object {
        fun fromId(id: String): AudioSourceOption =
            entries.firstOrNull { it.id == id } ?: MIC
    }
}

enum class OrientationOption(val id: String, val labelId: String, val labelEn: String) {
    AUTO("auto", "Ikuti layar", "Follow screen"),
    PORTRAIT("portrait", "Portrait", "Portrait"),
    LANDSCAPE("landscape", "Landscape", "Landscape");

    fun label(lang: LanguageOption): String = if (lang == LanguageOption.EN) labelEn else labelId

    companion object {
        fun fromId(id: String): OrientationOption =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class PresetOption(val id: String, val labelId: String, val labelEn: String) {
    POWER_SAVE("power_save", "Hemat Daya", "Power Save"),
    BALANCED("balanced", "Seimbang", "Balanced"),
    HIGH_QUALITY("high_quality", "Kualitas Tinggi", "High Quality"),
    MANUAL("manual", "Manual", "Manual");

    fun label(lang: LanguageOption): String = if (lang == LanguageOption.EN) labelEn else labelId

    companion object {
        fun fromId(id: String): PresetOption =
            entries.firstOrNull { it.id == id } ?: HIGH_QUALITY
    }
}

enum class ThemeOption(val id: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromId(id: String): ThemeOption =
            entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

enum class LanguageOption(val code: String) {
    ID("id"),
    EN("en");

    companion object {
        fun fromCode(code: String): LanguageOption =
            entries.firstOrNull { it.code == code } ?: ID
    }
}

enum class SortOption(val id: String) {
    DATE_DESC("date_desc"),
    NAME_ASC("name_asc"),
    SIZE_DESC("size_desc");

    companion object {
        fun fromId(id: String): SortOption =
            entries.firstOrNull { it.id == id } ?: DATE_DESC
    }
}

data class RecordingConfig(
    val preset: PresetOption = PresetOption.HIGH_QUALITY,
    val resolution: ResolutionOption = ResolutionOption.P1080,
    val fps: FpsOption = FpsOption.FPS_60,
    val codec: VideoCodecOption = VideoCodecOption.H264,
    val preferHardwareEncoder: Boolean = true,
    val videoBitrateMbps: Int = 16,
    val keyframeIntervalSec: Int = 2,
    val orientation: OrientationOption = OrientationOption.AUTO,
    val fileNamePattern: String = "ULR_{date}_{res}_{fps}fps",
    val albumName: String = "UltraLightRecorder",
    val maxDurationSec: Int = 0,
    val maxFileSizeMb: Int = 0,
    val audioSource: AudioSourceOption = AudioSourceOption.MIC,
    val audioSampleRate: Int = 48_000,
    val audioChannels: Int = 2,
    val audioBitrateKbps: Int = 192,
    val countdownSec: Int = 3,
    val showFloatingControl: Boolean = false,
    val confirmBeforeStop: Boolean = false,
    val openGalleryOnFinish: Boolean = false,
    val theme: ThemeOption = ThemeOption.SYSTEM,
    val language: LanguageOption = LanguageOption.ID
) {
    val videoBitrateBps: Int
        get() = videoBitrateMbps * 1_000_000

    val audioBitrateBps: Int
        get() = audioBitrateKbps * 1_000

    fun applyPreset(target: PresetOption): RecordingConfig {
        return when (target) {
            PresetOption.POWER_SAVE -> copy(
                preset = target,
                resolution = ResolutionOption.P720,
                fps = FpsOption.FPS_30,
                codec = VideoCodecOption.H264,
                videoBitrateMbps = 6,
                keyframeIntervalSec = 2,
                audioBitrateKbps = 128,
                preferHardwareEncoder = true
            )
            PresetOption.BALANCED -> copy(
                preset = target,
                resolution = ResolutionOption.P1080,
                fps = FpsOption.FPS_30,
                codec = VideoCodecOption.H264,
                videoBitrateMbps = 10,
                keyframeIntervalSec = 2,
                audioBitrateKbps = 160,
                preferHardwareEncoder = true
            )
            PresetOption.HIGH_QUALITY -> copy(
                preset = target,
                resolution = ResolutionOption.P1080,
                fps = FpsOption.FPS_60,
                codec = VideoCodecOption.H264,
                videoBitrateMbps = 16,
                keyframeIntervalSec = 2,
                audioBitrateKbps = 192,
                preferHardwareEncoder = true
            )
            PresetOption.MANUAL -> copy(preset = target)
        }
    }

    fun summaryText(): String {
        val resText = if (resolution == ResolutionOption.AUTO) "Auto" else resolution.label
        val fpsText = if (fps == FpsOption.AUTO) "Auto FPS" else fps.label
        val audioText = audioSource.label(language)
        return "$resText · $fpsText · ${codec.label} · ${videoBitrateMbps} Mbps · $audioText"
    }
}
