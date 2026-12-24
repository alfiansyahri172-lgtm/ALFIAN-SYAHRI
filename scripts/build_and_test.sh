#!/usr/bin/env bash
set -euo pipefail

# Skrip build & pengujian bertahap untuk ULTRA LIGHT RECORDER (Rust + Kotlin Android Native).
# Jalankan di mesin pengembang yang memiliki JDK 17, Android SDK/NDK 27, Rust, dan cargo-ndk.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

echo "=== [1/4] Uji unit Rust core (host) ==="
(cd "$PROJECT_ROOT/rust" && cargo test)

echo "=== [2/4] Pastikan target Android Rust & cargo-ndk tersedia ==="
if ! command -v cargo-ndk >/dev/null 2>&1; then
  echo "cargo-ndk belum terpasang. Pasang dengan: cargo install cargo-ndk"
  exit 1
fi
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

echo "=== [3/4] Uji unit JVM Kotlin ==="
if [ -x "$PROJECT_ROOT/gradlew" ]; then
  GRADLE_CMD="$PROJECT_ROOT/gradlew"
else
  GRADLE_CMD="gradle"
fi
(cd "$PROJECT_ROOT" && "$GRADLE_CMD" testDebugUnitTest)

echo "=== [4/4] Build APK Debug (termasuk buildRustLibs via cargo-ndk) ==="
(cd "$PROJECT_ROOT" && "$GRADLE_CMD" assembleDebug)

echo "Selesai. APK Debug tersedia di: app/build/outputs/apk/debug/"
