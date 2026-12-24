package com.example.ultralightrecorder.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import com.example.ultralightrecorder.R

/**
 * Toolbar melayang opsional yang sangat ringan (nonaktif secara default).
 * Hanya menampilkan tombol Pause/Resume dan Stop — tanpa grafik atau pemantauan performa.
 */
class FloatingControlService : Service() {

    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private var pauseButton: ImageButton? = null
    private var isPaused: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val view = LayoutInflater.from(this).inflate(R.layout.view_floating_controls, null)
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 220
        }

        val btnToggle = view.findViewById<ImageButton>(R.id.btn_float_toggle)
        val btnStop = view.findViewById<ImageButton>(R.id.btn_float_stop)
        pauseButton = btnToggle

        btnToggle.setOnClickListener {
            val action = if (isPaused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE
            startService(Intent(this, RecordingService::class.java).setAction(action))
        }

        btnStop.setOnClickListener {
            startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        }

        // Dukungan drag sederhana tanpa alokasi objek tambahan.
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    try {
                        wm.updateViewLayout(view, params)
                    } catch (_: Throwable) {}
                    true
                }
                else -> false
            }
        }

        wm.addView(view, params)
        rootView = view
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_STATE) {
            isPaused = intent.getBooleanExtra(EXTRA_IS_PAUSED, false)
            pauseButton?.setImageResource(
                if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
            )
            pauseButton?.contentDescription = getString(
                if (isPaused) R.string.action_resume else R.string.action_pause
            )
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        rootView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (_: Throwable) {}
        }
        rootView = null
        pauseButton = null
        super.onDestroy()
    }

    companion object {
        private const val ACTION_UPDATE_STATE = "com.example.ultralightrecorder.floating.UPDATE_STATE"
        private const val EXTRA_IS_PAUSED = "is_paused"

        fun updateState(context: Context, isPaused: Boolean) {
            val intent = Intent(context, FloatingControlService::class.java)
                .setAction(ACTION_UPDATE_STATE)
                .putExtra(EXTRA_IS_PAUSED, isPaused)
            try {
                context.startService(intent)
            } catch (_: Throwable) {
                // Service belum aktif (floating control opsional sedang nonaktif).
            }
        }
    }
}
