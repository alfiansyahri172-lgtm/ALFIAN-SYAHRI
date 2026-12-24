package com.example.ultralightrecorder.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Koordinator thread-safe untuk MediaMuxer MP4.
 * Menunggu seluruh track aktif siap (video + audio opsional), menjaga PTS tetap monoton,
 * dan menjamin penutupan/finalisasi idempotent di semua jalur keluar.
 */
class Mp4MuxerCoordinator(
    fileDescriptor: FileDescriptor,
    private val expectedTrackCount: Int,
    private val maxFileSizeBytes: Long = 0L,
    private val maxDurationUs: Long = 0L,
    private val onLimitReached: () -> Unit = {}
) {
    private val lock = Any()
    private val muxer = MediaMuxer(fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var addedTrackCount = 0
    private var started = false
    private var released = false

    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L
    private var firstVideoPtsUs = -1L
    private var totalBytesWritten = 0L
    private val limitTriggered = AtomicBoolean(false)

    fun isStarted(): Boolean = synchronized(lock) { started }

    fun addVideoTrack(format: MediaFormat): Int = synchronized(lock) {
        if (released || videoTrackIndex != -1) return videoTrackIndex
        videoTrackIndex = muxer.addTrack(format)
        addedTrackCount++
        maybeStartLocked()
        videoTrackIndex
    }

    fun addAudioTrack(format: MediaFormat): Int = synchronized(lock) {
        if (released || audioTrackIndex != -1) return audioTrackIndex
        audioTrackIndex = muxer.addTrack(format)
        addedTrackCount++
        maybeStartLocked()
        audioTrackIndex
    }

    private fun maybeStartLocked() {
        if (!started && addedTrackCount >= expectedTrackCount) {
            muxer.start()
            started = true
        }
    }

    fun writeVideoSample(buffer: ByteBuffer, rawInfo: MediaCodec.BufferInfo, pauseOffsetUs: Long) {
        if ((rawInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return
        if (rawInfo.size <= 0) return

        var shouldTriggerLimit = false
        synchronized(lock) {
            if (!started || released || videoTrackIndex < 0) return

            val adjustedPts = (rawInfo.presentationTimeUs - pauseOffsetUs).coerceAtLeast(0L)
            val monotonicPts = if (lastVideoPtsUs >= 0L && adjustedPts <= lastVideoPtsUs) {
                lastVideoPtsUs + 1L
            } else {
                adjustedPts
            }
            lastVideoPtsUs = monotonicPts
            if (firstVideoPtsUs < 0L) {
                firstVideoPtsUs = monotonicPts
            }

            val copyInfo = MediaCodec.BufferInfo().apply {
                set(rawInfo.offset, rawInfo.size, monotonicPts, rawInfo.flags)
            }
            buffer.position(copyInfo.offset)
            buffer.limit(copyInfo.offset + copyInfo.size)
            muxer.writeSampleData(videoTrackIndex, buffer, copyInfo)
            totalBytesWritten += copyInfo.size

            if (!limitTriggered.get()) {
                val hitSize = maxFileSizeBytes > 0L && totalBytesWritten >= maxFileSizeBytes
                val hitDuration = maxDurationUs > 0L && (monotonicPts - firstVideoPtsUs) >= maxDurationUs
                if (hitSize || hitDuration) {
                    limitTriggered.set(true)
                    shouldTriggerLimit = true
                }
            }
        }
        if (shouldTriggerLimit) {
            onLimitReached()
        }
    }

    fun writeAudioSample(buffer: ByteBuffer, rawInfo: MediaCodec.BufferInfo, pauseOffsetUs: Long) {
        if ((rawInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return
        if (rawInfo.size <= 0) return

        synchronized(lock) {
            if (!started || released || audioTrackIndex < 0) return

            val adjustedPts = (rawInfo.presentationTimeUs - pauseOffsetUs).coerceAtLeast(0L)
            val monotonicPts = if (lastAudioPtsUs >= 0L && adjustedPts <= lastAudioPtsUs) {
                lastAudioPtsUs + 1L
            } else {
                adjustedPts
            }
            lastAudioPtsUs = monotonicPts

            val copyInfo = MediaCodec.BufferInfo().apply {
                set(rawInfo.offset, rawInfo.size, monotonicPts, rawInfo.flags)
            }
            buffer.position(copyInfo.offset)
            buffer.limit(copyInfo.offset + copyInfo.size)
            muxer.writeSampleData(audioTrackIndex, buffer, copyInfo)
            totalBytesWritten += copyInfo.size
        }
    }

    /**
     * Menghentikan dan menutup MediaMuxer secara aman.
     * Mengembalikan true jika file valid berhasil difinalisasi.
     */
    fun releaseSafely(): Boolean = synchronized(lock) {
        if (released) return false
        released = true
        var finalized = false
        try {
            if (started) {
                muxer.stop()
                finalized = lastVideoPtsUs >= 0L
            }
        } catch (_: Throwable) {
            finalized = false
        } finally {
            try {
                muxer.release()
            } catch (_: Throwable) {
                // Abaikan error saat pelepasan akhir.
            }
            started = false
        }
        finalized
    }
}
