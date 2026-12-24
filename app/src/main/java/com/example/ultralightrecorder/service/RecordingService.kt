package com.example.ultralightrecorder.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.ultralightrecorder.R
import com.example.ultralightrecorder.jni.RustCoreBridge
import com.example.ultralightrecorder.recording.RecordingSessionListener
import com.example.ultralightrecorder.recording.ScreenRecorderEngine
import com.example.ultralightrecorder.settings.SettingsRepository
import com.example.ultralightrecorder.storage.MediaStoreRepository
import com.example.ultralightrecorder.ui.MainActivity

/**
 * Foreground Service patuh Android 8–15 untuk sesi perekaman aktif.
 * Tidak berjalan di latar belakang ketika sesi sudah dihentikan.
 */
class RecordingService : Service(), RecordingSessionListener {

    inner class LocalBinder : Binder() {
        fun getService(): RecordingService = this@RecordingService
    }

    interface UiCallback {
        fun onRecordingState(state: Int, profileSummary: String?)
        fun onRecordingFinished(displayName: String?, errorCode: Int, message: String?)
        fun onThermalAlert(message: String)
        fun onCountdownTick(secondsLeft: Int)
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var mediaStore: MediaStoreRepository
    private lateinit var engine: ScreenRecorderEngine

    private var uiCallback: UiCallback? = null
    private var countdownRunnable: Runnable? = null

    @Volatile
    private var currentState: Int = RustCoreBridge.STATE_IDLE

    @Volatile
    private var activeSummary: String? = null

    override fun onCreate() {
        super.onCreate()
        settingsRepo = SettingsRepository(this)
        mediaStore = MediaStoreRepository(this)
        engine = ScreenRecorderEngine(this, mediaStore, this)
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun setUiCallback(callback: UiCallback?) {
        uiCallback = callback
        callback?.onRecordingState(currentState, activeSummary)
    }

    fun getRecordingState(): Int = currentState

    fun getActiveSummary(): String? = activeSummary

    fun getEffectiveDurationMs(): Long = engine.effectiveDurationMs()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_PAUSE -> engine.pause()
            ACTION_RESUME -> engine.resume()
            ACTION_STOP -> {
                cancelCountdown()
                engine.stop(RustCoreBridge.ERROR_OK, settingsRepo.load().language.code)
            }
            ACTION_CANCEL_COUNTDOWN -> {
                cancelCountdown()
                stopForegroundAndSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        if (currentState != RustCoreBridge.STATE_IDLE) return

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            uiCallback?.onRecordingFinished(
                null,
                RustCoreBridge.ERROR_PERMISSION_DENIED,
                RustCoreBridge.errorMessage(RustCoreBridge.ERROR_PERMISSION_DENIED, settingsRepo.load().language.code)
            )
            stopSelf()
            return
        }

        val config = settingsRepo.load()
        val hasAudioPerm = ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        // Android 14+ mewajibkan startForeground dengan tipe mediaProjection sebelum getMediaProjection().
        startForegroundCompat(
            notification = buildNotification(isPaused = false, text = getString(R.string.notif_preparing)),
            includeMicrophone = config.audioSource.needsRecordAudioPermission && hasAudioPerm
        )

        val beginCapture = {
            val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpManager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                onFinished(
                    null,
                    RustCoreBridge.ERROR_PERMISSION_DENIED,
                    RustCoreBridge.errorMessage(RustCoreBridge.ERROR_PERMISSION_DENIED, config.language.code)
                )
            } else {
                val (w, h, dpi) = currentDisplayMetrics()
                engine.start(projection, config, w, h, dpi)
                if (config.showFloatingControl && android.provider.Settings.canDrawOverlays(this)) {
                    startService(Intent(this, FloatingControlService::class.java))
                }
            }
        }

        if (config.countdownSec > 0) {
            runCountdown(config.countdownSec, beginCapture)
        } else {
            beginCapture()
        }
    }

    private fun runCountdown(seconds: Int, onDone: () -> Unit) {
        var remaining = seconds
        onStateChanged(RustCoreBridge.STATE_COUNTDOWN, null)
        val tick = object : Runnable {
            override fun run() {
                if (remaining > 0) {
                    uiCallback?.onCountdownTick(remaining)
                    updateNotification(isPaused = false, text = getString(R.string.notif_countdown, remaining))
                    remaining--
                    mainHandler.postDelayed(this, 1_000L)
                } else {
                    uiCallback?.onCountdownTick(0)
                    countdownRunnable = null
                    onDone()
                }
            }
        }
        countdownRunnable = tick
        mainHandler.post(tick)
    }

    private fun cancelCountdown() {
        countdownRunnable?.let { mainHandler.removeCallbacks(it) }
        countdownRunnable = null
        if (currentState == RustCoreBridge.STATE_COUNTDOWN) {
            onStateChanged(RustCoreBridge.STATE_IDLE, null)
        }
    }

    private fun currentDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            val dpi = resources.configuration.densityDpi
            Triple(bounds.width(), bounds.height(), dpi)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
        }
    }

    override fun onStateChanged(state: Int, profileSummary: String?) {
        currentState = state
        if (profileSummary != null) {
            activeSummary = profileSummary
        } else if (state == RustCoreBridge.STATE_IDLE) {
            activeSummary = null
        }

        mainHandler.post {
            uiCallback?.onRecordingState(state, activeSummary)
            when (state) {
                RustCoreBridge.STATE_RECORDING -> {
                    updateNotification(isPaused = false, text = getString(R.string.notif_recording))
                    FloatingControlService.updateState(this, isPaused = false)
                }
                RustCoreBridge.STATE_PAUSED -> {
                    updateNotification(isPaused = true, text = getString(R.string.notif_paused))
                    FloatingControlService.updateState(this, isPaused = true)
                }
                RustCoreBridge.STATE_STOPPING -> {
                    updateNotification(isPaused = false, text = getString(R.string.notif_finalizing))
                }
            }
        }
    }

    override fun onFinished(outputDisplayName: String?, errorCode: Int, detailMessage: String?) {
        mainHandler.post {
            stopService(Intent(this, FloatingControlService::class.java))
            uiCallback?.onRecordingFinished(outputDisplayName, errorCode, detailMessage)
            stopForegroundAndSelf()
        }
    }

    override fun onThermalWarning(message: String) {
        mainHandler.post {
            uiCallback?.onThermalAlert(message)
        }
    }

    private fun startForegroundCompat(notification: Notification, includeMicrophone: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (includeMicrophone && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundAndSelf() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(isPaused: Boolean, text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(isPaused, text))
    }

    private fun buildNotification(isPaused: Boolean, text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val toggleAction = if (isPaused) {
            val resumeIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, RecordingService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            NotificationCompat.Action(0, getString(R.string.action_resume), resumeIntent)
        } else {
            val pauseIntent = PendingIntent.getService(
                this,
                2,
                Intent(this, RecordingService::class.java).setAction(ACTION_PAUSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            NotificationCompat.Action(0, getString(R.string.action_pause), pauseIntent)
        }

        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(toggleAction)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    override fun onDestroy() {
        cancelCountdown()
        stopService(Intent(this, FloatingControlService::class.java))
        engine.destroy()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.ultralightrecorder.action.START"
        const val ACTION_PAUSE = "com.example.ultralightrecorder.action.PAUSE"
        const val ACTION_RESUME = "com.example.ultralightrecorder.action.RESUME"
        const val ACTION_STOP = "com.example.ultralightrecorder.action.STOP"
        const val ACTION_CANCEL_COUNTDOWN = "com.example.ultralightrecorder.action.CANCEL_COUNTDOWN"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "ulr_recording_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
