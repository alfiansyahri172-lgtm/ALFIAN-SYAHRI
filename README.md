# ULTRA LIGHT RECORDER — Android Screen Recorder (Rust + Kotlin Native)

> **Status Lingkungan Build (Penting & Transparan):**  
> Source project ini disusun di lingkungan web AI Studio yang **tidak memiliki Android SDK/NDK, JDK, Gradle, Rust/Cargo, atau perangkat Android fisik**. Karena itu:
> - Kompilasi APK, `cargo test`, `cargo ndk`, dan benchmark 1080p60 **belum dijalankan di sini**.
> - Tidak ada APK atau hasil benchmark palsu yang diklaim selesai.
> - Seluruh source code disusun lengkap, konsisten, dan siap dibuka di **Android Studio** atau dibangun menggunakan `./scripts/build_and_test.sh`.

---

## 1. Analisis Arsitektur (Tahap 1)

### Target SDK & Trade-off
| Parameter | Nilai | Alasan |
|---|---|---|
| `minSdk` | **26 (Android 8.0)** | Menjamin `NotificationChannel`, stabilitas `MediaMuxer`, `MediaCodec.Callback`, dan API permission modern. Audio internal (`AudioPlaybackCapture`) otomatis dibatasi hanya untuk Android 10+ (API 29+). |
| `compileSdk` / `targetSdk` | **35 (Android 15)** | Patuh pada kebijakan `foregroundServiceType="mediaProjection\|microphone"`, token `MediaProjection` sekali pakai, `POST_NOTIFICATIONS` (API 33+), dan callback pencabutan `MediaProjection.Callback.onStop()`. |
| UI Layer | **Views/XML + ViewBinding** | Lebih ringan RAM dan cold-start dibandingkan Compose runtime, tanpa alokasi recomposition atau kompleksitas plugin compiler tambahan. |
| ABI Native | `arm64-v8a`, `armeabi-v7a`, `x86_64` | Mencakup mayoritas ponsel modern 64-bit, perangkat lama 32-bit, serta emulator Android Studio. |

### Jalur Capture-to-Encoder Paling Efisien (Zero-Copy Surface Pipeline)
```text
MediaProjection
   └─> VirtualDisplay (AUTO_MIRROR)
         └─> MediaCodec.createInputSurface()   [HW Encoder H.264 / H.265]
               └─> MediaCodec.Callback (HandlerThread "UlcVideoEncoder")
                     └─> Mp4MuxerCoordinator (MediaMuxer MP4)
                           └─> MediaStore (IS_PENDING -> finalized)
```
- **Tidak ada `ImageReader`**, **tidak ada salinan piksel melalui CPU**, dan **tidak ada JNI per-frame video**.
- Encoder hardware dipilih melalui `MediaCodecList(REGULAR_CODECS)` + validasi `isHardwareAccelerated` (API 29+) dan `VideoCapabilities.isSizeAndRateSupported(w, h, fps)`.
- Audio berjalan di thread terpisah (`Process.THREAD_PRIORITY_AUDIO`) memakai `ByteBuffer.allocateDirect()` pra-alokasi agar tidak memicu alokasi heap berulang.

### Pembagian Tanggung Jawab Kotlin vs Rust
| Lapisan | Tanggung Jawab |
|---|---|
| **Kotlin / Android** | Lifecycle Activity/Service, izin `MediaProjection` & `RECORD_AUDIO`, `ForegroundService`, notifikasi, `VirtualDisplay`, `MediaCodec`, `AudioRecord`/`AudioPlaybackCapture`, `MediaMuxer`, `MediaStore`, overlay opsional. |
| **Rust Core (`libultralight_core.so`)** | State machine sesi deterministik (`session.rs`), akumulator timestamp Pause/Resume, validasi konfigurasi (`config.rs`), pembersihan/format nama file, kode & pesan error terlokalisasi ID/EN (`error.rs`), serta pencampuran PCM16 bebas alokasi untuk mode Mic + Internal (`buffer.rs`) memakai direct `ByteBuffer`. |

### Risiko Teknis Utama
1. **Perilaku encoder berbeda antar vendor SoC** — beberapa perangkat mengklaim dukungan 1080p60 namun mengalami drop frame saat panas; diatasi dengan verifikasi `VideoCapabilities`, `PowerManager.OnThermalStatusChangedListener`, dan opsi Auto.
2. **Audio internal dibatasi aplikasi sumber** — aplikasi yang menyetel `allowAudioPlaybackCapture="false"` atau audio DRM tidak dapat direkam.
3. **Orientasi berubah saat merekam** — versi awal menjaga ukuran `VirtualDisplay` konstan sejak sesi dimulai agar encoder hardware tidak mengalami reset mid-stream; rotasi dinamis memerlukan recreasi encoder atau komposisi GPU tambahan.
4. **Pause/Resume di chipset lama** — diterapkan dengan melepas/memasang ulang `VirtualDisplay.setSurface(null / inputSurface)`, meminta sync frame saat resume, dan mengurangkan total jeda (`totalPausedUs`) dari PTS video/audio.

---

## 2. Struktur Folder
```text
android-project/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── local.properties.example
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/gradle-wrapper.properties
├── scripts/
│   └── build_and_test.sh
├── rust/
│   ├── Cargo.toml
│   ├── rust-toolchain.toml
│   └── src/
│       ├── lib.rs          # Bridge JNI panic-safe (tanpa frame video)
│       ├── config.rs       # Validasi parameter & sanitizer nama file
│       ├── session.rs      # State machine & PauseClock sinkronisasi
│       ├── buffer.rs       # Mixer PCM16 zero-alloc untuk audio ganda
│       └── error.rs        # Kode & pesan error ID/EN
└── app/
    ├── build.gradle.kts    # ViewBinding, ABI filters, task cargo-ndk
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── java/com/example/ultralightrecorder/
        │   │   ├── jni/RustCoreBridge.kt
        │   │   ├── media/
        │   │   │   ├── AudioCaptureEngine.kt
        │   │   │   ├── EncoderCapabilityInspector.kt
        │   │   │   └── Mp4MuxerCoordinator.kt
        │   │   ├── recording/ScreenRecorderEngine.kt
        │   │   ├── service/
        │   │   │   ├── RecordingService.kt
        │   │   │   └── FloatingControlService.kt
        │   │   ├── settings/
        │   │   │   ├── RecordingConfig.kt
        │   │   │   └── SettingsRepository.kt
        │   │   ├── storage/MediaStoreRepository.kt
        │   │   └── ui/
        │   │       ├── MainActivity.kt
        │   │       ├── SettingsActivity.kt
        │   │       ├── RecordingsActivity.kt
        │   │       └── RecordingsAdapter.kt
        │   └── res/ (layout, values, values-en, values-night, xml, drawable, mipmap)
        └── test/java/com/example/ultralightrecorder/RecordingConfigTest.kt
```

---

## 3. Cara Mendapatkan APK

### Opsi A — Tanpa Install Android Studio (GitHub Actions)
1. Unduh proyek lewat tombol **Unduh Proyek (.zip)** lalu ekstrak isinya (pastikan folder `.github/workflows/build-apk.yml` ikut masuk ke root repositori).
2. Buat repositori baru di GitHub, lalu unggah/push seluruh isi folder `ultra-light-recorder-android/` ke branch `main`.
3. Buka tab **Actions** → tunggu workflow **Build Android APK** selesai → unduh **UltraLightRecorder-debug-apk** di bagian **Artifacts**, ekstrak, lalu pasang file `.apk` di HP Android.

### Opsi B — Build Lokal di Android Studio
1. Pastikan terpasang:
   - **Android Studio** (Ladybug/Meerkat atau terbaru) dengan **JDK 17**.
   - **Android SDK 35** dan **NDK 27.1.12297006** (via SDK Manager).
   - **Rust stable** (`rustup`) + target Android + `cargo-ndk`:
     ```bash
     rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
     cargo install cargo-ndk
     ```
2. Buka folder `android-project/` di Android Studio (atau salin `local.properties.example` ke `local.properties` dan sesuaikan `sdk.dir`).
3. Jalankan Gradle Sync — task `buildRustLibs` otomatis memanggil `cargo ndk` dan menaruh `.so` ke `app/build/generated/jniLibs/main/`.
4. Untuk membuat wrapper `gradlew` lokal jika belum ada: `gradle wrapper --gradle-version 8.10.2`.
5. Jalankan skrip uji & build:
   ```bash
   chmod +x scripts/build_and_test.sh
   ./scripts/build_and_test.sh
   ```
6. Jika ingin menguji kompilasi Kotlin sementara tanpa Rust:
   ```bash
   gradle assembleDebug -Pulr.skipRustBuild=true
   ```

### Cara Mengganti Nama Package
Ganti `com.example.ultralightrecorder` secara konsisten di:
- `app/build.gradle.kts` (`namespace` dan `applicationId`)
- Struktur folder Kotlin dan pernyataan `package`
- `service/RecordingService.kt` (konstanta `ACTION_*`)
- `rust/src/lib.rs` (seluruh prefix fungsi JNI `Java_com_example_ultralightrecorder_jni_RustCoreBridge_*`)
- `app/proguard-rules.pro`

---

## 4. Status Fitur (Jujur & Tanpa Mockup)

### Sudah Diimplementasikan di Source Code
- Pipeline capture zero-copy `MediaProjection -> VirtualDisplay -> MediaCodec Surface -> MediaMuxer (MP4)`
- Deteksi kemampuan hardware encoder aktual (`H.264` & `H.265`, opsi 90/120 FPS hanya jika didukung encoder)
- Preset `Hemat Daya`, `Seimbang`, `Kualitas Tinggi`, dan `Manual`
- Audio opsional: Nonaktif, Mikrofon, Audio Internal (Android 10+), Mikrofon + Internal (mixing PCM16 di Rust)
- Foreground Service patuh Android 8–15 dengan notifikasi Pause/Resume/Stop
- Pause/Resume dengan pelepasan Surface, permintaan keyframe, dan kompensasi timestamp `totalPausedUs`
- EOS flush latch saat Stop dan finalisasi `MediaStore` `IS_PENDING`
- Batas durasi / ukuran file otomatis
- Floating toolbar opsional (Pause/Resume/Stop saja, nonaktif secara default)
- Galeri rekaman lokal (urut tanggal/nama/ukuran, thumbnail lazy + `LruCache`, putar, bagikan, detail, hapus)
- Tema Terang/Gelap/Sistem serta string Bahasa Indonesia (default) dan Bahasa Inggris
- Pemantauan peringatan termal pasif berbasis callback (`PowerManager.OnThermalStatusChangedListener`)

### Sengaja Belum Ditambahkan (Sesuai Spesifikasi & Prioritas Tahap)
- Facecam, watermark, teks banner, logo overlay, sentuhan layar (ditunda hingga jalur dasar 1080p60 lolos uji fisik agar tidak menambah beban jalur frame)
- Screenshot on-demand
- Container MKV / AV1 (tidak ditampilkan agar tidak ada opsi belum siap pakai)
- Pemisahan file otomatis multi-part

### Dilarang & Tidak Ada di Kode
- Tidak ada performance monitor, grafik CPU/RAM, FPS counter in-app, telemetry, analytics, ads, login, cloud sync, atau background update checker.

---

## 5. Langkah Pengujian 1080p60 (Alat Eksternal)
Lakukan **di luar aplikasi** saat menguji pada perangkat fisik kelas menengah:
1. Pasang APK debug: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. Rekam skenario 720p30 → 1080p30 → 1080p60 (dengan mic, internal, keduanya, pause/resume, pencabutan izin, orientasi berubah).
3. Pantau memori PSS/RSS dan CPU:
   ```bash
   adb shell dumpsys meminfo com.example.ultralightrecorder.debug
   adb shell top -n 5 -p $(adb shell pidof com.example.ultralightrecorder.debug)
   ```
4. Pantau status termal:
   ```bash
   adb shell dumpsys thermalservice
   ```
5. Verifikasi file output (FPS aktual, durasi, sync audio-video) menggunakan `ffprobe`:
   ```bash
   ffprobe -v error -show_format -show_streams rekaman.mp4
   ```
6. Rekam jejak Perfetto atau Android Studio Profiler selama sesi 10 menit untuk memastikan tidak ada kenaikan RAM berkelanjutan dan tidak ada thread/service tertinggal setelah Stop.
