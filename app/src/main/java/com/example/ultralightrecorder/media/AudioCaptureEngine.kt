package com.example.ultralightrecorder.media

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import com.example.ultralightrecorder.jni.RustCoreBridge
import com.example.ultralightrecorder.settings.AudioSourceOption
import com.example.ultralightrecorder.settings.RecordingConfig
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pipeline capture & encoding audio AAC-LC terpisah.
 * Memakai direct ByteBuffer pra-alokasi agar tidak memicu alokasi berulang di hot path.
 * Pencampuran Mic + Internal menggunakan RustCoreBridge.nativeMixPcm16Into secara zero-copy.
 */
class AudioCaptureEngine(
    private val config: RecordingConfig,
    private val mediaProjection: MediaProjection?,
    private val muxer: Mp4MuxerCoordinator,
    private val isPausedProvider: () -> Boolean,
    private val pauseOffsetUsProvider: () -> Long,
    private val onError: (Int) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null

    private var micRecord: AudioRecord? = null
    private var internalRecord: AudioRecord? = null
    private var audioCodec: MediaCodec? = null

    @SuppressLint("MissingPermission")
    fun prepare(): Int {
        if (config.audioSource == AudioSourceOption.NONE) {
            return RustCoreBridge.ERROR_OK
        }

        val sampleRate = config.audioSampleRate
        val channelMask = if (config.audioChannels == 1) {
            AudioFormat.CHANNEL_IN_MONO
        } else {
            AudioFormat.CHANNEL_IN_STEREO
        }
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            return RustCoreBridge.ERROR_AUDIO_SOURCE_UNAVAILABLE
        }
        val bufferSize = (minBuf * 2).coerceAtLeast(4096)

        if (config.audioSource == AudioSourceOption.MIC || config.audioSource == AudioSourceOption.MIC_AND_INTERNAL) {
            val mic = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            } catch (_: Throwable) {
                null
            }
            if (mic == null || mic.state != AudioRecord.STATE_INITIALIZED) {
                mic?.release()
                return RustCoreBridge.ERROR_MIC_IN_USE
            }
            micRecord = mic
        }

        if (config.audioSource.needsInternalCapture) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || mediaProjection == null) {
                release()
                return RustCoreBridge.ERROR_AUDIO_SOURCE_UNAVAILABLE
            }
            val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build()
            val internal = try {
                AudioRecord.Builder()
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(playbackConfig)
                    .build()
            } catch (_: Throwable) {
                null
            }
            if (internal == null || internal.state != AudioRecord.STATE_INITIALIZED) {
                internal?.release()
                release()
                return RustCoreBridge.ERROR_AUDIO_SOURCE_UNAVAILABLE
            }
            internalRecord = internal
        }

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRate,
            config.audioChannels
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, config.audioBitrateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufferSize)
        }

        return try {
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            audioCodec = encoder
            RustCoreBridge.ERROR_OK
        } catch (_: Throwable) {
            release()
            RustCoreBridge.ERROR_ENCODER_UNAVAILABLE
        }
    }

    fun start() {
        val encoder = audioCodec ?: return
        if (!running.compareAndSet(false, true)) return

        micRecord?.startRecording()
        internalRecord?.startRecording()

        val bytesPerFrame = config.audioChannels * 2 // PCM16
        val readChunkSize = 1024 * bytesPerFrame

        val micBuf = ByteBuffer.allocateDirect(readChunkSize)
        val internalBuf = ByteBuffer.allocateDirect(readChunkSize)
        val mixedBuf = ByteBuffer.allocateDirect(readChunkSize)
        val bufferInfo = MediaCodec.BufferInfo()

        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            try {
                while (running.get()) {
                    val paused = isPausedProvider()
                    val micBytes = readFrom(micRecord, micBuf, readChunkSize)
                    val intBytes = readFrom(internalRecord, internalBuf, readChunkSize)

                    if (!paused) {
                        val (sourceBuf, byteCount) = when (config.audioSource) {
                            AudioSourceOption.MIC -> micBuf to micBytes
                            AudioSourceOption.INTERNAL -> internalBuf to intBytes
                            AudioSourceOption.MIC_AND_INTERNAL -> {
                                val count = maxOf(micBytes, intBytes)
                                if (count > 0 && RustCoreBridge.isNativeLoaded) {
                                    // Jika salah satu stream lebih pendek dalam iterasi ini, nolkan sisa buffer.
                                    if (micBytes < count) zeroTail(micBuf, micBytes.coerceAtLeast(0), count)
                                    if (intBytes < count) zeroTail(internalBuf, intBytes.coerceAtLeast(0), count)
                                    val written = RustCoreBridge.nativeMixPcm16Into(
                                        micBuf,
                                        internalBuf,
                                        mixedBuf,
                                        count,
                                        1.0f,
                                        1.0f
                                    )
                                    mixedBuf to written
                                } else {
                                    micBuf to micBytes
                                }
                            }
                            AudioSourceOption.NONE -> mixedBuf to 0
                        }

                        if (byteCount > 0) {
                            feedEncoder(encoder, sourceBuf, byteCount)
                        }
                    }

                    drainEncoder(encoder, bufferInfo, endOfStream = false)
                }

                // Kirim EOS agar sisa sample audio diflush rapi ke muxer.
                val eosIndex = encoder.dequeueInputBuffer(10_000)
                if (eosIndex >= 0) {
                    encoder.queueInputBuffer(
                        eosIndex,
                        0,
                        0,
                        System.nanoTime() / 1_000L,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                }
                drainEncoder(encoder, bufferInfo, endOfStream = true)
            } catch (_: Throwable) {
                if (running.get()) {
                    onError(RustCoreBridge.ERROR_AUDIO_SOURCE_UNAVAILABLE)
                }
            }
        }, "UlcAudioCapture").apply {
            isDaemon = true
            start()
        }
    }

    private fun readFrom(record: AudioRecord?, target: ByteBuffer, maxBytes: Int): Int {
        if (record == null) return 0
        target.clear()
        val read = record.read(target, maxBytes, AudioRecord.READ_BLOCKING)
        return read.coerceAtLeast(0)
    }

    private fun zeroTail(buf: ByteBuffer, from: Int, to: Int) {
        buf.position(from)
        for (i in from until to) {
            buf.put(0)
        }
        buf.position(0)
    }

    private fun feedEncoder(encoder: MediaCodec, source: ByteBuffer, byteCount: Int) {
        val inputIndex = encoder.dequeueInputBuffer(10_000)
        if (inputIndex < 0) return
        val inputBuffer = encoder.getInputBuffer(inputIndex) ?: return
        inputBuffer.clear()
        source.position(0)
        source.limit(byteCount.coerceAtMost(inputBuffer.remaining()))
        inputBuffer.put(source)
        val ptsUs = System.nanoTime() / 1_000L
        encoder.queueInputBuffer(inputIndex, 0, source.limit(), ptsUs, 0)
    }

    private fun drainEncoder(
        encoder: MediaCodec,
        info: MediaCodec.BufferInfo,
        endOfStream: Boolean
    ) {
        while (true) {
            val outIndex = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000L else 0L)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    muxer.addAudioTrack(encoder.outputFormat)
                }
                outIndex >= 0 -> {
                    val encoded = encoder.getOutputBuffer(outIndex)
                    if (encoded != null && info.size > 0 && !isPausedProvider()) {
                        muxer.writeAudioSample(encoded, info, pauseOffsetUsProvider())
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    fun stopAndJoin() {
        if (!running.getAndSet(false)) return
        try {
            workerThread?.join(1_500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        workerThread = null
        release()
    }

    fun release() {
        running.set(false)
        try {
            micRecord?.stop()
        } catch (_: Throwable) {}
        try {
            micRecord?.release()
        } catch (_: Throwable) {}
        micRecord = null

        try {
            internalRecord?.stop()
        } catch (_: Throwable) {}
        try {
            internalRecord?.release()
        } catch (_: Throwable) {}
        internalRecord = null

        try {
            audioCodec?.stop()
        } catch (_: Throwable) {}
        try {
            audioCodec?.release()
        } catch (_: Throwable) {}
        audioCodec = null
    }
}
