package com.example.ultralightrecorder.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Penyimpanan pengaturan ringan berbasis SharedPreferences tanpa background listener.
 */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): RecordingConfig {
        return RecordingConfig(
            preset = PresetOption.fromId(prefs.getString(KEY_PRESET, PresetOption.HIGH_QUALITY.id)!!),
            resolution = ResolutionOption.fromId(prefs.getString(KEY_RESOLUTION, ResolutionOption.P1080.id)!!),
            fps = FpsOption.fromValue(prefs.getInt(KEY_FPS, FpsOption.FPS_60.value)),
            codec = VideoCodecOption.fromId(prefs.getString(KEY_CODEC, VideoCodecOption.H264.id)!!),
            preferHardwareEncoder = prefs.getBoolean(KEY_PREFER_HW, true),
            videoBitrateMbps = prefs.getInt(KEY_VIDEO_BITRATE_MBPS, 16).coerceIn(1, 100),
            keyframeIntervalSec = prefs.getInt(KEY_KEYFRAME_SEC, 2).coerceIn(1, 10),
            orientation = OrientationOption.fromId(prefs.getString(KEY_ORIENTATION, OrientationOption.AUTO.id)!!),
            fileNamePattern = prefs.getString(KEY_FILENAME_PATTERN, "ULR_{date}_{res}_{fps}fps")
                ?.takeIf { it.isNotBlank() } ?: "ULR_{date}_{res}_{fps}fps",
            albumName = prefs.getString(KEY_ALBUM_NAME, "UltraLightRecorder")
                ?.takeIf { it.isNotBlank() } ?: "UltraLightRecorder",
            maxDurationSec = prefs.getInt(KEY_MAX_DURATION_SEC, 0).coerceAtLeast(0),
            maxFileSizeMb = prefs.getInt(KEY_MAX_FILE_SIZE_MB, 0).coerceAtLeast(0),
            audioSource = AudioSourceOption.fromId(prefs.getString(KEY_AUDIO_SOURCE, AudioSourceOption.MIC.id)!!),
            audioSampleRate = prefs.getInt(KEY_AUDIO_SAMPLE_RATE, 48_000).let { if (it == 44_100) 44_100 else 48_000 },
            audioChannels = prefs.getInt(KEY_AUDIO_CHANNELS, 2).let { if (it == 1) 1 else 2 },
            audioBitrateKbps = prefs.getInt(KEY_AUDIO_BITRATE_KBPS, 192).coerceIn(64, 320),
            countdownSec = prefs.getInt(KEY_COUNTDOWN_SEC, 3).coerceIn(0, 10),
            showFloatingControl = prefs.getBoolean(KEY_SHOW_FLOATING, false),
            confirmBeforeStop = prefs.getBoolean(KEY_CONFIRM_STOP, false),
            openGalleryOnFinish = prefs.getBoolean(KEY_OPEN_GALLERY_FINISH, false),
            theme = ThemeOption.fromId(prefs.getString(KEY_THEME, ThemeOption.SYSTEM.id)!!),
            language = LanguageOption.fromCode(prefs.getString(KEY_LANGUAGE, LanguageOption.ID.code)!!)
        )
    }

    fun save(config: RecordingConfig) {
        prefs.edit()
            .putString(KEY_PRESET, config.preset.id)
            .putString(KEY_RESOLUTION, config.resolution.id)
            .putInt(KEY_FPS, config.fps.value)
            .putString(KEY_CODEC, config.codec.id)
            .putBoolean(KEY_PREFER_HW, config.preferHardwareEncoder)
            .putInt(KEY_VIDEO_BITRATE_MBPS, config.videoBitrateMbps)
            .putInt(KEY_KEYFRAME_SEC, config.keyframeIntervalSec)
            .putString(KEY_ORIENTATION, config.orientation.id)
            .putString(KEY_FILENAME_PATTERN, config.fileNamePattern)
            .putString(KEY_ALBUM_NAME, config.albumName)
            .putInt(KEY_MAX_DURATION_SEC, config.maxDurationSec)
            .putInt(KEY_MAX_FILE_SIZE_MB, config.maxFileSizeMb)
            .putString(KEY_AUDIO_SOURCE, config.audioSource.id)
            .putInt(KEY_AUDIO_SAMPLE_RATE, config.audioSampleRate)
            .putInt(KEY_AUDIO_CHANNELS, config.audioChannels)
            .putInt(KEY_AUDIO_BITRATE_KBPS, config.audioBitrateKbps)
            .putInt(KEY_COUNTDOWN_SEC, config.countdownSec)
            .putBoolean(KEY_SHOW_FLOATING, config.showFloatingControl)
            .putBoolean(KEY_CONFIRM_STOP, config.confirmBeforeStop)
            .putBoolean(KEY_OPEN_GALLERY_FINISH, config.openGalleryOnFinish)
            .putString(KEY_THEME, config.theme.id)
            .putString(KEY_LANGUAGE, config.language.code)
            .apply()
    }

    fun loadSortOrder(): SortOption =
        SortOption.fromId(prefs.getString(KEY_SORT_ORDER, SortOption.DATE_DESC.id)!!)

    fun saveSortOrder(sort: SortOption) {
        prefs.edit().putString(KEY_SORT_ORDER, sort.id).apply()
    }

    companion object {
        private const val PREFS_NAME = "ulr_settings"
        private const val KEY_PRESET = "preset"
        private const val KEY_RESOLUTION = "resolution"
        private const val KEY_FPS = "fps"
        private const val KEY_CODEC = "codec"
        private const val KEY_PREFER_HW = "prefer_hw"
        private const val KEY_VIDEO_BITRATE_MBPS = "video_bitrate_mbps"
        private const val KEY_KEYFRAME_SEC = "keyframe_sec"
        private const val KEY_ORIENTATION = "orientation"
        private const val KEY_FILENAME_PATTERN = "filename_pattern"
        private const val KEY_ALBUM_NAME = "album_name"
        private const val KEY_MAX_DURATION_SEC = "max_duration_sec"
        private const val KEY_MAX_FILE_SIZE_MB = "max_file_size_mb"
        private const val KEY_AUDIO_SOURCE = "audio_source"
        private const val KEY_AUDIO_SAMPLE_RATE = "audio_sample_rate"
        private const val KEY_AUDIO_CHANNELS = "audio_channels"
        private const val KEY_AUDIO_BITRATE_KBPS = "audio_bitrate_kbps"
        private const val KEY_COUNTDOWN_SEC = "countdown_sec"
        private const val KEY_SHOW_FLOATING = "show_floating"
        private const val KEY_CONFIRM_STOP = "confirm_stop"
        private const val KEY_OPEN_GALLERY_FINISH = "open_gallery_finish"
        private const val KEY_THEME = "theme"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_SORT_ORDER = "sort_order"
    }
}
