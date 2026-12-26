package com.example.ultralightrecorder.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import com.example.ultralightrecorder.settings.FpsOption
import com.example.ultralightrecorder.settings.OrientationOption
import com.example.ultralightrecorder.settings.RecordingConfig
import com.example.ultralightrecorder.settings.ResolutionOption
import com.example.ultralightrecorder.settings.VideoCodecOption

data class ResolvedEncoderProfile(
    val encoderName: String,
    val isHardwareAccelerated: Boolean,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateBps: Int,
    val keyframeIntervalSec: Int,
    val supportedBitrateMinBps: Int,
    val supportedBitrateMaxBps: Int
)

sealed class EncoderCheckResult {
    data class Supported(val profile: ResolvedEncoderProfile) : EncoderCheckResult()
    data class Unsupported(
        val reason: String,
        val suggestedProfile: String?
    ) : EncoderCheckResult()
}

/**
 * Memeriksa kemampuan encoder aktual secara singkat saat konfigurasi atau sebelum mulai merekam.
 * Tidak pernah mengklaim dukungan berdasarkan nama chipset dan tidak pernah melakukan polling.
 */
object EncoderCapabilityInspector {

    fun isHardwareEncoder(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            val lower = info.name.lowercase()
            !lower.startsWith("omx.google.") &&
                !lower.startsWith("c2.android.") &&
                !lower.contains("sw")
        }
    }

    fun supportsCodec(codec: VideoCodecOption, requireHardware: Boolean = false): Boolean {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return list.codecInfos.any { info ->
            if (!info.isEncoder) return@any false
            if (requireHardware && !isHardwareEncoder(info)) return@any false
            info.supportedTypes.any { it.equals(codec.mimeType, ignoreCase = true) }
        }
    }

    fun supportedHighRefreshFps(codec: VideoCodecOption, width: Int, height: Int): List<FpsOption> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val result = mutableListOf(FpsOption.AUTO, FpsOption.FPS_24, FpsOption.FPS_30, FpsOption.FPS_60)
        val caps = findBestEncoderCapabilities(list, codec.mimeType, preferHardware = true) ?: return result
        val videoCaps = caps.second.videoCapabilities ?: return result
        val (w, h) = alignToEven(width, height)
        if (videoCaps.areSizeAndRateSupported(w, h, 90.0)) {
            result += FpsOption.FPS_90
        }
        if (videoCaps.areSizeAndRateSupported(w, h, 120.0)) {
            result += FpsOption.FPS_120
        }
        return result
    }

    fun resolveForSession(
        config: RecordingConfig,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): EncoderCheckResult {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val (targetWidth, targetHeight) = computeTargetDimensions(
            resolution = config.resolution,
            orientation = config.orientation,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx
        )
        val targetFps = if (config.fps == FpsOption.AUTO) 60 else config.fps.value

        val encoderMatch = findBestEncoderCapabilities(
            list = list,
            mimeType = config.codec.mimeType,
            preferHardware = config.preferHardwareEncoder
        ) ?: return EncoderCheckResult.Unsupported(
            reason = "Encoder ${config.codec.label} tidak tersedia pada perangkat ini.",
            suggestedProfile = if (config.codec == VideoCodecOption.H265 && supportsCodec(VideoCodecOption.H264)) {
                "Ganti codec ke H.264 (AVC)."
            } else {
                null
            }
        )

        val (info, codecCaps) = encoderMatch
        val isHw = isHardwareEncoder(info)
        val videoCaps = codecCaps.videoCapabilities
            ?: return EncoderCheckResult.Unsupported(
                reason = "Encoder ${info.name} tidak menyediakan metadata kapabilitas video.",
                suggestedProfile = null
            )

        val wAlign = videoCaps.widthAlignment.coerceAtLeast(2)
        val hAlign = videoCaps.heightAlignment.coerceAtLeast(2)
        val alignedW = alignDown(targetWidth, wAlign).coerceAtLeast(160)
        val alignedH = alignDown(targetHeight, hAlign).coerceAtLeast(160)

        val supported = videoCaps.areSizeAndRateSupported(alignedW, alignedH, targetFps.toDouble())
        if (!supported) {
            // Untuk mode Auto, kita cari profil terdekat yang benar-benar didukung.
            if (config.resolution == ResolutionOption.AUTO || config.fps == FpsOption.AUTO) {
                val fallback = findNearestSupported(videoCaps, alignedW, alignedH, targetFps, wAlign, hAlign)
                if (fallback != null) {
                    val (fbW, fbH, fbFps) = fallback
                    val bitrateRange = videoCaps.bitrateRange
                    val clampedBitrate = config.videoBitrateBps.coerceIn(bitrateRange.lower, bitrateRange.upper)
                    return EncoderCheckResult.Supported(
                        ResolvedEncoderProfile(
                            encoderName = info.name,
                            isHardwareAccelerated = isHw,
                            mimeType = config.codec.mimeType,
                            width = fbW,
                            height = fbH,
                            fps = fbFps,
                            bitrateBps = clampedBitrate,
                            keyframeIntervalSec = config.keyframeIntervalSec,
                            supportedBitrateMinBps = bitrateRange.lower,
                            supportedBitrateMaxBps = bitrateRange.upper
                        )
                    )
                }
            }

            // Jangan diam-diam menurunkan kualitas pada profil manual/eksplisit.
            val suggestion = findNearestSupported(videoCaps, alignedW, alignedH, targetFps, wAlign, hAlign)
                ?.let { "${it.first}×${it.second} @ ${it.third} FPS" }
            return EncoderCheckResult.Unsupported(
                reason = "Encoder ${info.name} (${if (isHw) "hardware" else "software"}) tidak mendukung " +
                    "${alignedW}×${alignedH} @ ${targetFps} FPS untuk ${config.codec.label}.",
                suggestedProfile = suggestion?.let { "Profil terdekat yang didukung: $it (atau gunakan mode Auto)." }
            )
        }

        val bitrateRange = videoCaps.bitrateRange
        if (config.videoBitrateBps < bitrateRange.lower || config.videoBitrateBps > bitrateRange.upper) {
            val minMbps = (bitrateRange.lower / 1_000_000f).coerceAtLeast(0.5f)
            val maxMbps = bitrateRange.upper / 1_000_000f
            return EncoderCheckResult.Unsupported(
                reason = "Bitrate ${config.videoBitrateMbps} Mbps berada di luar batas encoder " +
                    "(%.1f–%.1f Mbps).".format(minMbps, maxMbps),
                suggestedProfile = "Sesuaikan bitrate ke rentang yang didukung encoder."
            )
        }

        return EncoderCheckResult.Supported(
            ResolvedEncoderProfile(
                encoderName = info.name,
                isHardwareAccelerated = isHw,
                mimeType = config.codec.mimeType,
                width = alignedW,
                height = alignedH,
                fps = targetFps,
                bitrateBps = config.videoBitrateBps,
                keyframeIntervalSec = config.keyframeIntervalSec,
                supportedBitrateMinBps = bitrateRange.lower,
                supportedBitrateMaxBps = bitrateRange.upper
            )
        )
    }

    private fun findBestEncoderCapabilities(
        list: MediaCodecList,
        mimeType: String,
        preferHardware: Boolean
    ): Pair<MediaCodecInfo, MediaCodecInfo.CodecCapabilities>? {
        val candidates = list.codecInfos.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
        }
        if (candidates.isEmpty()) return null

        val ordered = if (preferHardware) {
            candidates.sortedByDescending { isHardwareEncoder(it) }
        } else {
            candidates.sortedBy { isHardwareEncoder(it) }
        }
        val selected = ordered.first()
        return selected to selected.getCapabilitiesForType(mimeType)
    }

    private fun findNearestSupported(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        targetW: Int,
        targetH: Int,
        targetFps: Int,
        wAlign: Int,
        hAlign: Int
    ): Triple<Int, Int, Int>? {
        val isLandscape = targetW >= targetH
        val candidates = listOf(
            Triple(1920, 1080, 60),
            Triple(1920, 1080, 30),
            Triple(1280, 720, 60),
            Triple(1280, 720, 30),
            Triple(854, 480, 30)
        ).filter { it.third <= targetFps }

        for ((longSide, shortSide, fps) in candidates) {
            val rawW = if (isLandscape) longSide else shortSide
            val rawH = if (isLandscape) shortSide else longSide
            val w = alignDown(rawW, wAlign).coerceAtLeast(160)
            val h = alignDown(rawH, hAlign).coerceAtLeast(160)
            if (videoCaps.areSizeAndRateSupported(w, h, fps.toDouble())) {
                return Triple(w, h, fps)
            }
        }
        return null
    }

    private fun computeTargetDimensions(
        resolution: ResolutionOption,
        orientation: OrientationOption,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): Pair<Int, Int> {
        val screenLandscape = screenWidthPx >= screenHeightPx
        val wantLandscape = when (orientation) {
            OrientationOption.LANDSCAPE -> true
            OrientationOption.PORTRAIT -> false
            OrientationOption.AUTO -> screenLandscape
        }

        if (resolution == ResolutionOption.AUTO) {
            val maxLong = maxOf(screenWidthPx, screenHeightPx).coerceAtMost(1920)
            val minShort = minOf(screenWidthPx, screenHeightPx).coerceAtMost(1080)
            val ratio = minOf(screenWidthPx, screenHeightPx).toDouble() /
                maxOf(screenWidthPx, screenHeightPx).coerceAtLeast(1).toDouble()
            val shortEdge = (maxLong * ratio).toInt().coerceAtMost(minShort)
            val pair = if (wantLandscape) maxLong to shortEdge else shortEdge to maxLong
            return alignToEven(pair.first, pair.second)
        }

        val longEdge = resolution.width
        val shortEdge = resolution.height
        val aspect = minOf(screenWidthPx, screenHeightPx).toDouble() /
            maxOf(screenWidthPx, screenHeightPx).coerceAtLeast(1).toDouble()
        val computedShort = (longEdge * aspect).toInt().coerceIn(240, shortEdge)
        val pair = if (wantLandscape) longEdge to computedShort else computedShort to longEdge
        return alignToEven(pair.first, pair.second)
    }

    private fun alignToEven(w: Int, h: Int): Pair<Int, Int> =
        (w and 1.inv()) to (h and 1.inv())

    private fun alignDown(value: Int, alignment: Int): Int =
        (value / alignment) * alignment

    fun buildVideoMediaFormat(profile: ResolvedEncoderProfile): MediaFormat {
        return MediaFormat.createVideoFormat(profile.mimeType, profile.width, profile.height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, profile.bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, profile.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, profile.keyframeIntervalSec)
            // Minta encoder mempertahankan pace frame konstan tanpa buffer berlebih.
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
            if (profile.mimeType == MediaFormat.MIMETYPE_VIDEO_AVC) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            }
            setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000 / profile.fps)
        }
    }
}
