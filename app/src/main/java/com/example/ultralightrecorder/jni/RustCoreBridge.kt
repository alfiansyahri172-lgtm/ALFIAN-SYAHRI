package com.example.ultralightrecorder.jni

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

/**
 * Bridge JNI minimal ke library native Rust (`libultralight_core.so`).
 * Frame video TIDAK PERNAH melewati bridge ini — hanya transisi state,
 * validasi konfigurasi, pemformatan nama file, sinkronisasi jeda, dan
 * pencampuran PCM16 opsional (saat Mic + Internal aktif bersamaan).
 */
object RustCoreBridge {

    const val STATE_IDLE = 0
    const val STATE_PREPARING = 1
    const val STATE_COUNTDOWN = 2
    const val STATE_RECORDING = 3
    const val STATE_PAUSED = 4
    const val STATE_STOPPING = 5
    const val STATE_ERROR = 6

    const val ERROR_OK = 0
    const val ERROR_PERMISSION_DENIED = 3001
    const val ERROR_PROJECTION_REVOKED = 3002
    const val ERROR_ENCODER_UNAVAILABLE = 3003
    const val ERROR_UNSUPPORTED_CODEC_CONFIG = 3004
    const val ERROR_STORAGE_FULL = 3005
    const val ERROR_FILE_CREATE_FAILED = 3006
    const val ERROR_AUDIO_SOURCE_UNAVAILABLE = 3007
    const val ERROR_MIC_IN_USE = 3008
    const val ERROR_THERMAL_THROTTLING = 3009
    const val ERROR_PROCESS_INTERRUPTED = 3010
    const val ERROR_MUXER_FINALIZE_FAILED = 3011

    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("ultralight_core")
            isNativeLoaded = true
        } catch (t: UnsatisfiedLinkError) {
            isNativeLoaded = false
            loadError = t.message
        }
    }

    @JvmStatic
    external fun nativeCreateSession(): Long

    @JvmStatic
    external fun nativeDestroySession(handle: Long)

    @JvmStatic
    external fun nativeGetState(handle: Long): Int

    @JvmStatic
    external fun nativeTransition(handle: Long, targetState: Int): Int

    @JvmStatic
    external fun nativeResetClock(handle: Long, startNs: Long)

    @JvmStatic
    external fun nativeRecordPause(handle: Long, nowNs: Long): Boolean

    @JvmStatic
    external fun nativeRecordResume(handle: Long, nowNs: Long): Boolean

    @JvmStatic
    external fun nativeGetTotalPausedUs(handle: Long): Long

    @JvmStatic
    external fun nativeGetEffectiveDurationMs(handle: Long, nowNs: Long): Long

    @JvmStatic
    external fun nativeValidateConfig(
        width: Int,
        height: Int,
        fps: Int,
        videoBitrateBps: Int,
        audioSampleRate: Int,
        audioChannels: Int,
        audioBitrateBps: Int,
        keyframeIntervalSec: Int,
        maxDurationSec: Int,
        maxFileSizeMb: Int
    ): Int

    @JvmStatic
    external fun nativeFormatFileName(
        pattern: String,
        timestamp: String,
        width: Int,
        height: Int,
        fps: Int,
        codec: String
    ): String

    @JvmStatic
    external fun nativeErrorMessage(code: Int, langCode: String): String

    @JvmStatic
    external fun nativeMixPcm16Into(
        micBuffer: ByteBuffer,
        internalBuffer: ByteBuffer,
        outBuffer: ByteBuffer,
        byteCount: Int,
        micGain: Float,
        internalGain: Float
    ): Int

    fun errorMessage(code: Int, langCode: String = "id"): String {
        return if (isNativeLoaded) {
            nativeErrorMessage(code, langCode)
        } else {
            "Modul native Rust tidak termuat (${loadError ?: "unknown"})."
        }
    }

    /**
     * Pembungkus aman dengan lifecycle deterministik dan jaminan anti double-free.
     */
    class NativeSession : AutoCloseable {
        private val handle = AtomicLong(
            if (isNativeLoaded) nativeCreateSession() else 0L
        )

        val state: Int
            get() {
                val ptr = handle.get()
                return if (ptr != 0L) nativeGetState(ptr) else STATE_IDLE
            }

        fun transition(targetState: Int): Int {
            val ptr = handle.get()
            if (ptr == 0L) return ERROR_OK
            return nativeTransition(ptr, targetState)
        }

        fun resetClock(startNs: Long) {
            val ptr = handle.get()
            if (ptr != 0L) nativeResetClock(ptr, startNs)
        }

        fun recordPause(nowNs: Long): Boolean {
            val ptr = handle.get()
            return if (ptr != 0L) nativeRecordPause(ptr, nowNs) else false
        }

        fun recordResume(nowNs: Long): Boolean {
            val ptr = handle.get()
            return if (ptr != 0L) nativeRecordResume(ptr, nowNs) else false
        }

        fun totalPausedUs(): Long {
            val ptr = handle.get()
            return if (ptr != 0L) nativeGetTotalPausedUs(ptr) else 0L
        }

        fun effectiveDurationMs(nowNs: Long): Long {
            val ptr = handle.get()
            return if (ptr != 0L) nativeGetEffectiveDurationMs(ptr, nowNs) else 0L
        }

        override fun close() {
            val ptr = handle.getAndSet(0L)
            if (ptr != 0L && isNativeLoaded) {
                nativeDestroySession(ptr)
            }
        }
    }
}
