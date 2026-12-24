package com.example.ultralightrecorder.recording

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.view.Surface
import com.example.ultralightrecorder.jni.RustCoreBridge
import com.example.ultralightrecorder.media.AudioCaptureEngine
import com.example.ultralightrecorder.media.EncoderCapabilityInspector
import com.example.ultralightrecorder.media.EncoderCheckResult
import com.example.ultralightrecorder.media.Mp4MuxerCoordinator
import com.example.ultralightrecorder.media.ResolvedEncoderProfile
import com.example.ultralightrecorder.settings.AudioSourceOption
import com.example.ultralightrecorder.settings.RecordingConfig
import com.example.ultralightrecorder.storage.MediaStoreRepository
import com.example.ultralightrecorder.storage.OutputTarget
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

interface RecordingSessionListener {
    fun onStateChanged(state: Int, profileSummary: String?)
    fun onFinished(outputDisplayName: String?, errorCode: Int, detailMessage: String?)
    fun onThermalWarning(message: String)
}

/**
 * Mesin perekaman layar utama dengan jalur zero-copy Surface:
 * MediaProjection -> VirtualDisplay -> MediaCodec.createInputSurface() -> MediaMuxer (MP4).
 * Tidak ada salinan piksel melalui CPU atau JNI per-frame.
 */
class ScreenRecorderEngine(
    private val context: Context,
    private val mediaStore: MediaStoreRepository,
    private val listener: RecordingSessionListener
) {
    private val nativeSession = RustCoreBridge.NativeSession()
    private val stopping = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    private var encoderThread: HandlerThread? = null
    private var encoderHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var videoCodec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var audioEngine: AudioCaptureEngine? = null
    private var muxer: Mp4MuxerCoordinator? = null
    private var outputTarget: OutputTarget? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    @Volatile
    private var eosLatch: java.util.concurrent.CountDownLatch? = null

    @Volatile
    private var activeProfile: ResolvedEncoderProfile? = null

    fun currentState(): Int = nativeSession.state

    fun effectiveDurationMs(): Long = nativeSession.effectiveDurationMs(System.nanoTime())

    fun start(
        projection: MediaProjection,
        config: RecordingConfig,
        screenWidthPx: Int,
        screenHeightPx: Int,
        screenDensityDpi: Int
    ) {
        if (nativeSession.state != RustCoreBridge.STATE_IDLE) {
            return
        }
        stopping.set(false)
        paused.set(false)
        nativeSession.transition(RustCoreBridge.STATE_PREPARING)
        listener.onStateChanged(RustCoreBridge.STATE_PREPARING, null)

        // 1. Cek ruang penyimpanan minimum.
        if (!mediaStore.hasSufficientStorage()) {
            failStart(RustCoreBridge.ERROR_STORAGE_FULL, config.language.code, null)
            return
        }

        // 2. Periksa kemampuan hardware encoder aktual.
        val check = EncoderCapabilityInspector.resolveForSession(config, screenWidthPx, screenHeightPx)
        val profile = when (check) {
            is EncoderCheckResult.Supported -> check.profile
            is EncoderCheckResult.Unsupported -> {
                val msg = buildString {
                    append(check.reason)
                    if (!check.suggestedProfile.isNullOrBlank()) {
                        append(" ")
                        append(check.suggestedProfile)
                    }
                }
                failStart(RustCoreBridge.ERROR_UNSUPPORTED_CODEC_CONFIG, config.language.code, msg)
                return
            }
        }
        activeProfile = profile

        // 3. Validasi parameter akhir melalui Rust core.
        if (RustCoreBridge.isNativeLoaded) {
            val validationCode = RustCoreBridge.nativeValidateConfig(
                profile.width,
                profile.height,
                profile.fps,
                profile.bitrateBps,
                config.audioSampleRate,
                config.audioChannels,
                config.audioBitrateBps,
                config.keyframeIntervalSec,
                config.maxDurationSec,
                config.maxFileSizeMb
            )
            if (validationCode != RustCoreBridge.ERROR_OK) {
                failStart(validationCode, config.language.code, null)
                return
            }
        }

        // 4. Siapkan file output di MediaStore (IS_PENDING = 1 pada Android 10+).
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val baseName = if (RustCoreBridge.isNativeLoaded) {
            RustCoreBridge.nativeFormatFileName(
                config.fileNamePattern,
                timestamp,
                profile.width,
                profile.height,
                profile.fps,
                config.codec.id.uppercase(Locale.US)
            )
        } else {
            "ULR_${timestamp}_${profile.width}x${profile.height}_${profile.fps}fps"
        }

        val target = mediaStore.createVideoOutput(baseName, config.albumName)
        if (target == null) {
            failStart(RustCoreBridge.ERROR_FILE_CREATE_FAILED, config.language.code, null)
            return
        }
        outputTarget = target

        // 5. Daftarkan callback pencabutan MediaProjection (wajib Android 14+).
        mediaProjection = projection
        val thread = HandlerThread("UlcVideoEncoder").apply { start() }
        encoderThread = thread
        val handler = Handler(thread.looper)
        encoderHandler = handler

        val projCb = object : MediaProjection.Callback() {
            override fun onStop() {
                stop(RustCoreBridge.ERROR_PROJECTION_REVOKED, config.language.code)
            }
        }
        projectionCallback = projCb
        projection.registerCallback(projCb, handler)

        // 6. Siapkan MediaMuxer (menunggu track video + track audio bila aktif).
        val expectAudio = config.audioSource != AudioSourceOption.NONE
        val coordinator = Mp4MuxerCoordinator(
            fileDescriptor = target.fileDescriptor.fileDescriptor,
            expectedTrackCount = if (expectAudio) 2 else 1,
            maxFileSizeBytes = config.maxFileSizeMb.toLong() * 1024L * 1024L,
            maxDurationUs = config.maxDurationSec.toLong() * 1_000_000L,
            onLimitReached = { stop(RustCoreBridge.ERROR_OK, config.language.code) }
        )
        muxer = coordinator

        // 7. Siapkan audio bila diaktifkan.
        if (expectAudio) {
            val audio = AudioCaptureEngine(
                config = config,
                mediaProjection = projection,
                muxer = coordinator,
                isPausedProvider = { paused.get() },
                pauseOffsetUsProvider = { nativeSession.totalPausedUs() },
                onError = { code -> stop(code, config.language.code) }
            )
            val audioErr = audio.prepare()
            if (audioErr != RustCoreBridge.ERROR_OK) {
                failStart(audioErr, config.language.code, null)
                return
            }
            audioEngine = audio
        }

        // 8. Konfigurasi MediaCodec video dengan input Surface (zero-copy) & callback async.
        try {
            val codec = MediaCodec.createByCodecName(profile.encoderName)
            val videoFormat = EncoderCapabilityInspector.buildVideoMediaFormat(profile)
            codec.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(mc: MediaCodec, index: Int) {
                    // Tidak dipakai pada mode COLOR_FormatSurface.
                }

                override fun onOutputBufferAvailable(
                    mc: MediaCodec,
                    index: Int,
                    info: MediaCodec.BufferInfo
                ) {
                    try {
                        val buffer = mc.getOutputBuffer(index)
                        if (buffer != null && !paused.get() && info.size > 0) {
                            coordinator.writeVideoSample(buffer, info, nativeSession.totalPausedUs())
                        }
                        mc.releaseOutputBuffer(index, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            eosLatch?.countDown()
                        }
                    } catch (_: Throwable) {
                        // Hindari crash di thread callback saat pelepasan bersamaan.
                    }
                }

                override fun onError(mc: MediaCodec, e: MediaCodec.CodecException) {
                    stop(RustCoreBridge.ERROR_UNSUPPORTED_CODEC_CONFIG, config.language.code)
                }

                override fun onOutputFormatChanged(mc: MediaCodec, format: MediaFormat) {
                    coordinator.addVideoTrack(format)
                }
            }, handler)

            codec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            videoCodec = codec
            inputSurface = surface
            codec.start()

            // 9. Hubungkan VirtualDisplay langsung ke Surface encoder.
            virtualDisplay = projection.createVirtualDisplay(
                "UltraLightRecorderDisplay",
                profile.width,
                profile.height,
                screenDensityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                handler
            )
        } catch (t: Throwable) {
            failStart(RustCoreBridge.ERROR_ENCODER_UNAVAILABLE, config.language.code, t.message)
            return
        }

        // 10. Pantau status termal OS secara pasif berbasis callback (tanpa polling).
        registerThermalListener(config.language.code)

        nativeSession.resetClock(System.nanoTime())
        nativeSession.transition(RustCoreBridge.STATE_RECORDING)
        audioEngine?.start()

        val summary = "${profile.width}×${profile.height} @ ${profile.fps} FPS · " +
            "${if (profile.isHardwareAccelerated) "HW" else "SW"} (${profile.encoderName})"
        listener.onStateChanged(RustCoreBridge.STATE_RECORDING, summary)
    }

    fun pause() {
        if (nativeSession.state != RustCoreBridge.STATE_RECORDING) return
        val nowNs = System.nanoTime()
        if (nativeSession.recordPause(nowNs)) {
            paused.set(true)
            // Lepas surface dari VirtualDisplay agar encoder berhenti menerima frame baru selama jeda.
            virtualDisplay?.setSurface(null)
            listener.onStateChanged(RustCoreBridge.STATE_PAUSED, null)
        }
    }

    fun resume() {
        if (nativeSession.state != RustCoreBridge.STATE_PAUSED) return
        val nowNs = System.nanoTime()
        if (nativeSession.recordResume(nowNs)) {
            paused.set(false)
            inputSurface?.let { virtualDisplay?.setSurface(it) }
            // Minta keyframe baru agar transisi setelah jeda tetap mulus di player mana pun.
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            try {
                videoCodec?.setParameters(params)
            } catch (_: Throwable) {}
            listener.onStateChanged(RustCoreBridge.STATE_RECORDING, null)
        }
    }

    fun stop(reasonCode: Int = RustCoreBridge.ERROR_OK, langCode: String = "id") {
        if (!stopping.compareAndSet(false, true)) return
        nativeSession.transition(RustCoreBridge.STATE_STOPPING)
        listener.onStateChanged(RustCoreBridge.STATE_STOPPING, null)

        unregisterThermalListener()

        // 1. Hentikan sumber input terlebih dahulu.
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {}
        virtualDisplay = null

        audioEngine?.stopAndJoin()
        audioEngine = null

        // 2. Sinyalkan EOS ke encoder video agar sisa buffer diflush sebelum muxer ditutup.
        val codec = videoCodec
        if (codec != null) {
            val latch = java.util.concurrent.CountDownLatch(1)
            eosLatch = latch
            try {
                codec.signalEndOfInputStream()
                latch.await(500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {}
            eosLatch = null
        }

        // 3. Finalisasi dan tutup seluruh resource secara idempotent.
        val finalized = muxer?.releaseSafely() ?: false
        muxer = null

        releaseVideoResources()
        releaseProjectionResources()
        stopEncoderThread()

        val savedTarget = outputTarget
        outputTarget = null
        if (savedTarget != null) {
            try {
                savedTarget.fileDescriptor.close()
            } catch (_: Throwable) {}
            mediaStore.finalizeOutput(savedTarget.uri, finalized)
        }

        nativeSession.transition(RustCoreBridge.STATE_IDLE)
        activeProfile = null
        paused.set(false)

        val finalError = when {
            reasonCode != RustCoreBridge.ERROR_OK -> reasonCode
            !finalized -> RustCoreBridge.ERROR_MUXER_FINALIZE_FAILED
            else -> RustCoreBridge.ERROR_OK
        }
        val msg = if (finalError != RustCoreBridge.ERROR_OK) {
            RustCoreBridge.errorMessage(finalError, langCode)
        } else null

        listener.onStateChanged(RustCoreBridge.STATE_IDLE, null)
        listener.onFinished(if (finalized) savedTarget?.displayName else null, finalError, msg)
    }

    fun destroy() {
        if (nativeSession.state != RustCoreBridge.STATE_IDLE) {
            stop()
        }
        nativeSession.close()
    }

    private fun failStart(errorCode: Int, langCode: String, detail: String?) {
        unregisterThermalListener()
        audioEngine?.release()
        audioEngine = null
        muxer?.releaseSafely()
        muxer = null
        releaseVideoResources()
        releaseProjectionResources()
        stopEncoderThread()

        outputTarget?.let { target ->
            try {
                target.fileDescriptor.close()
            } catch (_: Throwable) {}
            mediaStore.finalizeOutput(target.uri, success = false)
        }
        outputTarget = null
        activeProfile = null

        nativeSession.transition(RustCoreBridge.STATE_IDLE)
        listener.onStateChanged(RustCoreBridge.STATE_IDLE, null)
        listener.onFinished(
            outputDisplayName = null,
            errorCode = errorCode,
            detailMessage = detail ?: RustCoreBridge.errorMessage(errorCode, langCode)
        )
    }

    private fun releaseVideoResources() {
        try {
            videoCodec?.stop()
        } catch (_: Throwable) {}
        try {
            videoCodec?.release()
        } catch (_: Throwable) {}
        videoCodec = null

        try {
            inputSurface?.release()
        } catch (_: Throwable) {}
        inputSurface = null
    }

    private fun releaseProjectionResources() {
        val proj = mediaProjection
        val cb = projectionCallback
        if (proj != null && cb != null) {
            try {
                proj.unregisterCallback(cb)
            } catch (_: Throwable) {}
        }
        try {
            proj?.stop()
        } catch (_: Throwable) {}
        mediaProjection = null
        projectionCallback = null
    }

    private fun stopEncoderThread() {
        val thread = encoderThread ?: return
        thread.quitSafely()
        try {
            thread.join(1_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        encoderThread = null
        encoderHandler = null
    }

    private fun registerThermalListener(langCode: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val cb = PowerManager.OnThermalStatusChangedListener { status ->
            if (status >= PowerManager.THERMAL_STATUS_SEVERE) {
                listener.onThermalWarning(
                    RustCoreBridge.errorMessage(RustCoreBridge.ERROR_THERMAL_THROTTLING, langCode)
                )
            }
        }
        thermalListener = cb
        pm.addThermalStatusListener(context.mainExecutor, cb)
    }

    private fun unregisterThermalListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val cb = thermalListener ?: return
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        pm.removeThermalStatusListener(cb)
        thermalListener = null
    }
}
