//! Utilitas pencampuran PCM16 bebas alokasi untuk mode audio ganda (Mikrofon + Internal).
//! Frame video TIDAK PERNAH melewati modul ini — video menggunakan jalur Surface zero-copy langsung.

/// Mencampur dua buffer PCM 16-bit little-endian dengan saturasi (clamping) ke buffer output.
/// Mengembalikan jumlah byte valid yang ditulis ke `out`.
pub fn mix_pcm16_clamped(
    mic: &[u8],
    internal: &[u8],
    out: &mut [u8],
    byte_count: usize,
    mic_gain: f32,
    internal_gain: f32,
) -> usize {
    let available = byte_count.min(mic.len()).min(internal.len()).min(out.len());
    let aligned_bytes = available & !1; // Kelipatan 2 byte (PCM16)
    let safe_mic_gain = mic_gain.clamp(0.0, 2.0);
    let safe_int_gain = internal_gain.clamp(0.0, 2.0);

    let mut i = 0;
    while i < aligned_bytes {
        let s_mic = i16::from_le_bytes([mic[i], mic[i + 1]]) as f32;
        let s_int = i16::from_le_bytes([internal[i], internal[i + 1]]) as f32;
        let mixed = (s_mic * safe_mic_gain + s_int * safe_int_gain)
            .round()
            .clamp(i16::MIN as f32, i16::MAX as f32) as i16;
        let bytes = mixed.to_le_bytes();
        out[i] = bytes[0];
        out[i + 1] = bytes[1];
        i += 2;
    }

    aligned_bytes
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mixes_and_clamps_pcm16() {
        let mic = 20_000i16.to_le_bytes();
        let internal = 20_000i16.to_le_bytes();
        let mut out = [0u8; 2];
        let written = mix_pcm16_clamped(&mic, &internal, &mut out, 2, 1.0, 1.0);
        assert_eq!(written, 2);
        assert_eq!(i16::from_le_bytes(out), i16::MAX);
    }

    #[test]
    fn handles_odd_length_safely() {
        let mic = [0u8, 10, 99];
        let internal = [0u8, 5, 99];
        let mut out = [0u8; 3];
        let written = mix_pcm16_clamped(&mic, &internal, &mut out, 3, 1.0, 1.0);
        assert_eq!(written, 2);
    }
}
