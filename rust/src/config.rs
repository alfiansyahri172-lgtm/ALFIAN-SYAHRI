//! Validasi konfigurasi rekaman dan pembuat nama file yang aman.

use crate::error::CoreErrorCode;

pub const MIN_DIMENSION: i32 = 160;
pub const MAX_DIMENSION: i32 = 4096;
pub const MIN_FPS: i32 = 15;
pub const MAX_FPS: i32 = 120;
pub const MIN_VIDEO_BITRATE_BPS: i32 = 500_000;
pub const MAX_VIDEO_BITRATE_BPS: i32 = 100_000_000;
pub const MIN_AUDIO_BITRATE_BPS: i32 = 32_000;
pub const MAX_AUDIO_BITRATE_BPS: i32 = 320_000;
pub const MIN_KEYFRAME_INTERVAL_SEC: i32 = 1;
pub const MAX_KEYFRAME_INTERVAL_SEC: i32 = 10;

#[derive(Debug, Clone, Copy)]
pub struct RecordingConfig {
    pub width: i32,
    pub height: i32,
    pub fps: i32,
    pub video_bitrate_bps: i32,
    pub audio_sample_rate: i32,
    pub audio_channels: i32,
    pub audio_bitrate_bps: i32,
    pub keyframe_interval_sec: i32,
    pub max_duration_sec: i32,
    pub max_file_size_mb: i32,
}

impl RecordingConfig {
    pub fn validate(&self) -> CoreErrorCode {
        if !(MIN_DIMENSION..=MAX_DIMENSION).contains(&self.width)
            || !(MIN_DIMENSION..=MAX_DIMENSION).contains(&self.height)
        {
            return CoreErrorCode::InvalidDimensions;
        }
        if (self.width & 1) != 0 || (self.height & 1) != 0 {
            return CoreErrorCode::OddDimensions;
        }
        if !(MIN_FPS..=MAX_FPS).contains(&self.fps) {
            return CoreErrorCode::InvalidFps;
        }
        if !(MIN_VIDEO_BITRATE_BPS..=MAX_VIDEO_BITRATE_BPS).contains(&self.video_bitrate_bps) {
            return CoreErrorCode::InvalidVideoBitrate;
        }
        if self.audio_sample_rate != 44_100 && self.audio_sample_rate != 48_000 {
            return CoreErrorCode::InvalidAudioSampleRate;
        }
        if self.audio_channels != 1 && self.audio_channels != 2 {
            return CoreErrorCode::InvalidAudioChannels;
        }
        if !(MIN_AUDIO_BITRATE_BPS..=MAX_AUDIO_BITRATE_BPS).contains(&self.audio_bitrate_bps) {
            return CoreErrorCode::InvalidAudioBitrate;
        }
        if !(MIN_KEYFRAME_INTERVAL_SEC..=MAX_KEYFRAME_INTERVAL_SEC)
            .contains(&self.keyframe_interval_sec)
        {
            return CoreErrorCode::InvalidKeyframeInterval;
        }
        if self.max_duration_sec < 0 || self.max_file_size_mb < 0 {
            return CoreErrorCode::InvalidLimit;
        }
        CoreErrorCode::Ok
    }
}

/// Memformat pola nama file (token: `{date}`, `{res}`, `{fps}`, `{codec}`)
/// dan membersihkan karakter ilegal untuk sistem file Android/MediaStore.
pub fn format_file_name(
    pattern: &str,
    timestamp: &str,
    width: i32,
    height: i32,
    fps: i32,
    codec: &str,
) -> String {
    let base_pattern = if pattern.trim().is_empty() {
        "ULR_{date}_{res}_{fps}fps"
    } else {
        pattern.trim()
    };

    let resolution_label = format!("{}x{}", width.max(0), height.max(0));
    let fps_label = fps.max(0).to_string();
    let codec_clean = sanitize_segment(codec);

    let expanded = base_pattern
        .replace("{date}", &sanitize_segment(timestamp))
        .replace("{res}", &resolution_label)
        .replace("{fps}", &fps_label)
        .replace("{codec}", &codec_clean);

    let sanitized = sanitize_segment(&expanded);
    if sanitized.is_empty() {
        format!("ULR_{}", sanitize_segment(timestamp))
    } else {
        sanitized
    }
}

fn sanitize_segment(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut prev_underscore = false;
    for ch in input.chars().take(100) {
        let allowed = ch.is_ascii_alphanumeric() || ch == '-' || ch == '_' || ch == '.';
        if allowed {
            out.push(ch);
            prev_underscore = ch == '_';
        } else if !prev_underscore && !out.is_empty() {
            out.push('_');
            prev_underscore = true;
        }
    }
    out.trim_matches(['_', '.', '-']).to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn valid_1080p60() -> RecordingConfig {
        RecordingConfig {
            width: 1920,
            height: 1080,
            fps: 60,
            video_bitrate_bps: 16_000_000,
            audio_sample_rate: 48_000,
            audio_channels: 2,
            audio_bitrate_bps: 192_000,
            keyframe_interval_sec: 2,
            max_duration_sec: 0,
            max_file_size_mb: 0,
        }
    }

    #[test]
    fn accepts_valid_1080p60() {
        assert_eq!(valid_1080p60().validate(), CoreErrorCode::Ok);
    }

    #[test]
    fn rejects_odd_height() {
        let mut cfg = valid_1080p60();
        cfg.height = 1081;
        assert_eq!(cfg.validate(), CoreErrorCode::OddDimensions);
    }

    #[test]
    fn rejects_excessive_bitrate() {
        let mut cfg = valid_1080p60();
        cfg.video_bitrate_bps = 150_000_000;
        assert_eq!(cfg.validate(), CoreErrorCode::InvalidVideoBitrate);
    }

    #[test]
    fn formats_and_sanitizes_filename() {
        let name = format_file_name(
            "Rekam/{date} {res}_{fps}fps_{codec}?!",
            "20261223_180000",
            1920,
            1080,
            60,
            "H.264",
        );
        assert_eq!(name, "Rekam_20261223_180000_1920x1080_60fps_H.264");
    }
}
