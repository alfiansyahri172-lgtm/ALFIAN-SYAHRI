package com.example.ultralightrecorder.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.ultralightrecorder.R
import com.example.ultralightrecorder.databinding.ActivitySettingsBinding
import com.example.ultralightrecorder.media.EncoderCapabilityInspector
import com.example.ultralightrecorder.settings.AudioSourceOption
import com.example.ultralightrecorder.settings.FpsOption
import com.example.ultralightrecorder.settings.LanguageOption
import com.example.ultralightrecorder.settings.OrientationOption
import com.example.ultralightrecorder.settings.PresetOption
import com.example.ultralightrecorder.settings.RecordingConfig
import com.example.ultralightrecorder.settings.ResolutionOption
import com.example.ultralightrecorder.settings.SettingsRepository
import com.example.ultralightrecorder.settings.ThemeOption
import com.example.ultralightrecorder.settings.VideoCodecOption

/**
 * Seluruh opsi di layar ini terhubung langsung ke RecordingConfig nyata.
 * Opsi yang tidak didukung perangkat (mis. audio internal di Android < 10, atau H.265/90-120 FPS
 * bila encoder tidak mendukung) disembunyikan atau diberi penjelasan eksplisit.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var currentConfig: RecordingConfig

    private lateinit var availableCodecs: List<VideoCodecOption>
    private lateinit var availableFps: List<FpsOption>
    private lateinit var availableAudioSources: List<AudioSourceOption>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        settingsRepo = SettingsRepository(this)
        currentConfig = settingsRepo.load()

        setupSpinners()
        bindValues(currentConfig)

        binding.btnPresetPowerSave.setOnClickListener {
            currentConfig = currentConfig.applyPreset(PresetOption.POWER_SAVE)
            bindValues(currentConfig)
        }
        binding.btnPresetBalanced.setOnClickListener {
            currentConfig = currentConfig.applyPreset(PresetOption.BALANCED)
            bindValues(currentConfig)
        }
        binding.btnPresetHigh.setOnClickListener {
            currentConfig = currentConfig.applyPreset(PresetOption.HIGH_QUALITY)
            bindValues(currentConfig)
        }

        binding.switchFloating.setOnCheckedChangeListener { _, checked ->
            if (checked && !Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                Toast.makeText(this, R.string.overlay_permission_hint, Toast.LENGTH_LONG).show()
            }
        }

        binding.btnSaveSettings.setOnClickListener { saveAndClose() }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun setupSpinners() {
        binding.spResolution.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            ResolutionOption.entries.map { it.label }
        )

        availableCodecs = VideoCodecOption.entries.filter {
            it == VideoCodecOption.H264 || EncoderCapabilityInspector.supportsCodec(it)
        }
        binding.spCodec.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            availableCodecs.map { it.label }
        )

        availableFps = EncoderCapabilityInspector.supportedHighRefreshFps(
            currentConfig.codec,
            1920,
            1080
        )
        binding.spFps.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            availableFps.map { it.label }
        )

        binding.spOrientation.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            OrientationOption.entries.map { it.label(currentConfig.language) }
        )

        availableAudioSources = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            AudioSourceOption.entries
        } else {
            listOf(AudioSourceOption.NONE, AudioSourceOption.MIC)
        }
        binding.spAudioSource.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            availableAudioSources.map { it.label(currentConfig.language) }
        )

        binding.spSampleRate.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("48000 Hz", "44100 Hz")
        )

        binding.spChannels.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("Stereo (2)", "Mono (1)")
        )

        binding.spTheme.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf(getString(R.string.theme_system), getString(R.string.theme_light), getString(R.string.theme_dark))
        )

        binding.spLanguage.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("Bahasa Indonesia", "English")
        )
    }

    private fun bindValues(cfg: RecordingConfig) {
        binding.spResolution.setSelection(ResolutionOption.entries.indexOf(cfg.resolution).coerceAtLeast(0))
        binding.spFps.setSelection(availableFps.indexOf(cfg.fps).coerceAtLeast(0))
        binding.spCodec.setSelection(availableCodecs.indexOf(cfg.codec).coerceAtLeast(0))
        binding.spOrientation.setSelection(OrientationOption.entries.indexOf(cfg.orientation).coerceAtLeast(0))
        binding.switchHardwareEncoder.isChecked = cfg.preferHardwareEncoder
        binding.etVideoBitrate.setText(cfg.videoBitrateMbps.toString())
        binding.etKeyframeInterval.setText(cfg.keyframeIntervalSec.toString())
        binding.etFilePattern.setText(cfg.fileNamePattern)
        binding.etAlbumName.setText(cfg.albumName)
        binding.etMaxDuration.setText(cfg.maxDurationSec.toString())
        binding.etMaxSizeMb.setText(cfg.maxFileSizeMb.toString())

        binding.spAudioSource.setSelection(availableAudioSources.indexOf(cfg.audioSource).coerceAtLeast(0))
        binding.spSampleRate.setSelection(if (cfg.audioSampleRate == 44_100) 1 else 0)
        binding.spChannels.setSelection(if (cfg.audioChannels == 1) 1 else 0)
        binding.etAudioBitrate.setText(cfg.audioBitrateKbps.toString())

        binding.etCountdown.setText(cfg.countdownSec.toString())
        binding.switchFloating.isChecked = cfg.showFloatingControl
        binding.switchConfirmStop.isChecked = cfg.confirmBeforeStop
        binding.switchOpenGallery.isChecked = cfg.openGalleryOnFinish

        binding.spTheme.setSelection(
            when (cfg.theme) {
                ThemeOption.SYSTEM -> 0
                ThemeOption.LIGHT -> 1
                ThemeOption.DARK -> 2
            }
        )
        binding.spLanguage.setSelection(if (cfg.language == LanguageOption.EN) 1 else 0)
    }

    private fun saveAndClose() {
        val updated = currentConfig.copy(
            preset = PresetOption.MANUAL,
            resolution = ResolutionOption.entries[binding.spResolution.selectedItemPosition],
            fps = availableFps[binding.spFps.selectedItemPosition],
            codec = availableCodecs[binding.spCodec.selectedItemPosition],
            orientation = OrientationOption.entries[binding.spOrientation.selectedItemPosition],
            preferHardwareEncoder = binding.switchHardwareEncoder.isChecked,
            videoBitrateMbps = (binding.etVideoBitrate.text.toString().toIntOrNull() ?: 16).coerceIn(1, 100),
            keyframeIntervalSec = (binding.etKeyframeInterval.text.toString().toIntOrNull() ?: 2).coerceIn(1, 10),
            fileNamePattern = binding.etFilePattern.text.toString().trim().ifEmpty { "ULR_{date}_{res}_{fps}fps" },
            albumName = binding.etAlbumName.text.toString().trim().ifEmpty { "UltraLightRecorder" },
            maxDurationSec = (binding.etMaxDuration.text.toString().toIntOrNull() ?: 0).coerceAtLeast(0),
            maxFileSizeMb = (binding.etMaxSizeMb.text.toString().toIntOrNull() ?: 0).coerceAtLeast(0),
            audioSource = availableAudioSources[binding.spAudioSource.selectedItemPosition],
            audioSampleRate = if (binding.spSampleRate.selectedItemPosition == 1) 44_100 else 48_000,
            audioChannels = if (binding.spChannels.selectedItemPosition == 1) 1 else 2,
            audioBitrateKbps = (binding.etAudioBitrate.text.toString().toIntOrNull() ?: 192).coerceIn(64, 320),
            countdownSec = (binding.etCountdown.text.toString().toIntOrNull() ?: 3).coerceIn(0, 10),
            showFloatingControl = binding.switchFloating.isChecked && Settings.canDrawOverlays(this),
            confirmBeforeStop = binding.switchConfirmStop.isChecked,
            openGalleryOnFinish = binding.switchOpenGallery.isChecked,
            theme = when (binding.spTheme.selectedItemPosition) {
                1 -> ThemeOption.LIGHT
                2 -> ThemeOption.DARK
                else -> ThemeOption.SYSTEM
            },
            language = if (binding.spLanguage.selectedItemPosition == 1) LanguageOption.EN else LanguageOption.ID
        )

        settingsRepo.save(updated)
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
        finish()
    }
}
