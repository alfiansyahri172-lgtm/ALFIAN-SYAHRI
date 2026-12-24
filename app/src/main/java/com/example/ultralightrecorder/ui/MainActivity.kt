package com.example.ultralightrecorder.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import com.example.ultralightrecorder.R
import com.example.ultralightrecorder.databinding.ActivityMainBinding
import com.example.ultralightrecorder.jni.RustCoreBridge
import com.example.ultralightrecorder.media.EncoderCapabilityInspector
import com.example.ultralightrecorder.media.EncoderCheckResult
import com.example.ultralightrecorder.service.RecordingService
import com.example.ultralightrecorder.settings.RecordingConfig
import com.example.ultralightrecorder.settings.SettingsRepository
import com.example.ultralightrecorder.settings.ThemeOption
import java.util.Locale

class MainActivity : AppCompatActivity(), RecordingService.UiCallback {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settingsRepo: SettingsRepository
    private var recordingService: RecordingService? = null
    private var serviceBound = false
    private val uiHandler = Handler(Looper.getMainLooper())
    private var elapsedRunnable: Runnable? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? RecordingService.LocalBinder ?: return
            recordingService = binder.getService().also { it.setUiCallback(this@MainActivity) }
            serviceBound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            recordingService = null
            serviceBound = false
        }
    }

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionStatus()
        requestScreenCaptureIntent()
    }

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, RecordingService::class.java).apply {
                action = RecordingService.ACTION_START
                putExtra(RecordingService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RecordingService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            bindService(Intent(this, RecordingService::class.java), connection, Context.BIND_AUTO_CREATE)
        } else {
            val lang = settingsRepo.load().language.code
            Toast.makeText(
                this,
                RustCoreBridge.errorMessage(RustCoreBridge.ERROR_PERMISSION_DENIED, lang),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        settingsRepo = SettingsRepository(this)
        applyTheme(settingsRepo.load().theme)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnRecord.setOnClickListener { onPrimaryRecordClicked() }
        binding.btnPauseResume.setOnClickListener { onPauseResumeClicked() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnRecordings.setOnClickListener {
            startActivity(Intent(this, RecordingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val config = settingsRepo.load()
        applyTheme(config.theme)
        refreshProfileSummary(config)
        updatePermissionStatus()
        // Ikatan ringan hanya jika service sedang aktif.
        bindService(Intent(this, RecordingService::class.java), connection, 0)
    }

    override fun onPause() {
        stopElapsedTicker()
        if (serviceBound) {
            recordingService?.setUiCallback(null)
            unbindService(connection)
            serviceBound = false
        }
        super.onPause()
    }

    private fun applyTheme(theme: ThemeOption) {
        val mode = when (theme) {
            ThemeOption.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeOption.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            ThemeOption.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun refreshProfileSummary(config: RecordingConfig) {
        binding.tvProfileSummary.text = config.summaryText()
        val (w, h) = displaySize()
        val check = EncoderCapabilityInspector.resolveForSession(config, w, h)
        when (check) {
            is EncoderCheckResult.Supported -> {
                val p = check.profile
                binding.tvEncoderStatus.text = getString(
                    R.string.encoder_ready_format,
                    p.width,
                    p.height,
                    p.fps,
                    if (p.isHardwareAccelerated) "HW" else "SW",
                    p.encoderName
                )
            }
            is EncoderCheckResult.Unsupported -> {
                binding.tvEncoderStatus.text = buildString {
                    append(check.reason)
                    if (!check.suggestedProfile.isNullOrBlank()) {
                        append("\n")
                        append(check.suggestedProfile)
                    }
                }
            }
        }
        binding.tvNativeStatus.text = if (RustCoreBridge.isNativeLoaded) {
            getString(R.string.native_core_ok)
        } else {
            getString(R.string.native_core_missing, RustCoreBridge.loadError ?: "unknown")
        }
    }

    private fun updatePermissionStatus() {
        val config = settingsRepo.load()
        val missing = mutableListOf<String>()

        if (config.audioSource.needsRecordAudioPermission &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            missing += getString(R.string.perm_audio)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing += getString(R.string.perm_notification)
        }
        if (config.showFloatingControl && !Settings.canDrawOverlays(this)) {
            missing += getString(R.string.perm_overlay)
        }

        binding.tvPermissionStatus.text = if (missing.isEmpty()) {
            getString(R.string.perm_all_ready)
        } else {
            getString(R.string.perm_missing_format, missing.joinToString(", "))
        }
    }

    private fun onPrimaryRecordClicked() {
        val state = recordingService?.getRecordingState() ?: RustCoreBridge.STATE_IDLE
        if (state == RustCoreBridge.STATE_RECORDING || state == RustCoreBridge.STATE_PAUSED) {
            if (settingsRepo.load().confirmBeforeStop) {
                AlertDialog.Builder(this)
                    .setTitle(R.string.confirm_stop_title)
                    .setMessage(R.string.confirm_stop_message)
                    .setPositiveButton(R.string.action_stop) { _, _ -> sendServiceAction(RecordingService.ACTION_STOP) }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            } else {
                sendServiceAction(RecordingService.ACTION_STOP)
            }
            return
        }

        if (state == RustCoreBridge.STATE_COUNTDOWN) {
            sendServiceAction(RecordingService.ACTION_CANCEL_COUNTDOWN)
            return
        }

        val config = settingsRepo.load()
        val needed = mutableListOf<String>()
        if (config.audioSource.needsRecordAudioPermission &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            permissionsLauncher.launch(needed.toTypedArray())
        } else {
            requestScreenCaptureIntent()
        }
    }

    private fun onPauseResumeClicked() {
        val state = recordingService?.getRecordingState() ?: RustCoreBridge.STATE_IDLE
        when (state) {
            RustCoreBridge.STATE_RECORDING -> sendServiceAction(RecordingService.ACTION_PAUSE)
            RustCoreBridge.STATE_PAUSED -> sendServiceAction(RecordingService.ACTION_RESUME)
        }
    }

    private fun requestScreenCaptureIntent() {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mpManager.createScreenCaptureIntent())
    }

    private fun sendServiceAction(action: String) {
        startService(Intent(this, RecordingService::class.java).setAction(action))
    }

    private fun displaySize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    override fun onRecordingState(state: Int, profileSummary: String?) {
        when (state) {
            RustCoreBridge.STATE_IDLE -> {
                stopElapsedTicker()
                binding.tvSessionState.setText(R.string.state_idle)
                binding.btnRecord.setText(R.string.action_start_recording)
                binding.btnPauseResume.visibility = View.GONE
                binding.tvTimer.text = "00:00"
            }
            RustCoreBridge.STATE_PREPARING -> {
                binding.tvSessionState.setText(R.string.state_preparing)
                binding.btnRecord.isEnabled = false
            }
            RustCoreBridge.STATE_COUNTDOWN -> {
                binding.tvSessionState.setText(R.string.state_countdown)
                binding.btnRecord.setText(R.string.action_cancel)
                binding.btnRecord.isEnabled = true
                binding.btnPauseResume.visibility = View.GONE
            }
            RustCoreBridge.STATE_RECORDING -> {
                binding.tvSessionState.text = profileSummary ?: getString(R.string.state_recording)
                binding.btnRecord.setText(R.string.action_stop)
                binding.btnRecord.isEnabled = true
                binding.btnPauseResume.visibility = View.VISIBLE
                binding.btnPauseResume.setText(R.string.action_pause)
                startElapsedTicker()
            }
            RustCoreBridge.STATE_PAUSED -> {
                stopElapsedTicker()
                binding.tvSessionState.setText(R.string.state_paused)
                binding.btnRecord.setText(R.string.action_stop)
                binding.btnRecord.isEnabled = true
                binding.btnPauseResume.visibility = View.VISIBLE
                binding.btnPauseResume.setText(R.string.action_resume)
            }
            RustCoreBridge.STATE_STOPPING -> {
                stopElapsedTicker()
                binding.tvSessionState.setText(R.string.state_stopping)
                binding.btnRecord.isEnabled = false
                binding.btnPauseResume.visibility = View.GONE
            }
        }
    }

    override fun onCountdownTick(secondsLeft: Int) {
        if (secondsLeft > 0) {
            binding.tvTimer.text = secondsLeft.toString()
        }
    }

    override fun onRecordingFinished(displayName: String?, errorCode: Int, message: String?) {
        binding.btnRecord.isEnabled = true
        if (errorCode == RustCoreBridge.ERROR_OK && displayName != null) {
            Toast.makeText(this, getString(R.string.saved_format, displayName), Toast.LENGTH_LONG).show()
            if (settingsRepo.load().openGalleryOnFinish) {
                startActivity(Intent(this, RecordingsActivity::class.java))
            }
        } else if (!message.isNullOrBlank()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.error_dialog_title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    override fun onThermalAlert(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun startElapsedTicker() {
        stopElapsedTicker()
        val task = object : Runnable {
            override fun run() {
                val ms = recordingService?.getEffectiveDurationMs() ?: 0L
                val totalSec = ms / 1_000L
                val mins = totalSec / 60L
                val secs = totalSec % 60L
                binding.tvTimer.text = String.format(Locale.US, "%02d:%02d", mins, secs)
                uiHandler.postDelayed(this, 1_000L)
            }
        }
        elapsedRunnable = task
        uiHandler.post(task)
    }

    private fun stopElapsedTicker() {
        elapsedRunnable?.let { uiHandler.removeCallbacks(it) }
        elapsedRunnable = null
    }
}
