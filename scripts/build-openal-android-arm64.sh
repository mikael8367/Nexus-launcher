#!/usr/bin/env bash
# Build OpenAL Soft 1.24.3 for Android ARM64 without the MojoLauncher wrapper or Oboe.
set -euo pipefail
ROOT="$(cd "$(dirname "\${BASH_SOURCE[0]}")/.." && pwd)"
NDK="\${ANDROID_NDK_HOME:-\${ANDROID_NDK_ROOT:-}}"
[[ -n "$NDK" && -f "$NDK/build/cmake/android.toolchain.cmake" ]] || { echo "Set ANDROID_NDK_HOME to an installed Android NDK." >&2; exit 2; }
SOURCE_ARCHIVE="$ROOT/third_party/openal/openal-soft-1.24.3-source.tar.gz"
EXPECTED_SHA="304fadc32dfee8f7cf2e08636e4fa940b9f27f8df205fcd352c792105bd8c345"
[[ -f "$SOURCE_ARCHIVE" ]] || { echo "Missing pinned OpenAL Soft source archive." >&2; exit 2; }
printf '%s  %s\n' "$EXPECTED_SHA" "$SOURCE_ARCHIVE" | sha256sum --check --status || { echo "OpenAL source SHA-256 mismatch." >&2; exit 3; }
WORK="\${OPENAL_BUILD_DIR:-$ROOT/.build/openal-arm64}"
rm -rf "$WORK"
mkdir -p "$WORK/source" "$WORK/build" "$WORK/stage"
tar -xzf "$SOURCE_ARCHIVE" -C "$WORK/source" --strip-components=1
cmake -S "$WORK/source" -B "$WORK/build" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-23 \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$WORK/stage" \
  -DBUILD_SHARED_LIBS=ON -DLIBTYPE=SHARED \
  -DALSOFT_BACKEND_OBOE=OFF -DALSOFT_BACKEND_OPENSL=ON \
  -DALSOFT_REQUIRE_OPENSL=ON -DALSOFT_BACKEND_WAVE=OFF \
  -DALSOFT_BACKEND_PIPEWIRE=OFF -DALSOFT_BACKEND_PULSEAUDIO=OFF \
  -DALSOFT_BACKEND_ALSA=OFF -DALSOFT_BACKEND_OSS=OFF \
  -DALSOFT_BACKEND_SOLARIS=OFF -DALSOFT_BACKEND_SNDIO=OFF \
  -DALSOFT_BACKEND_JACK=OFF -DALSOFT_BACKEND_PORTAUDIO=OFF \
  -DALSOFT_BACKEND_SDL2=OFF -DALSOFT_BACKEND_SDL3=OFF \
  -DALSOFT_UTILS=OFF -DALSOFT_EXAMPLES=OFF -DALSOFT_TESTS=OFF
cmake --build "$WORK/build" --parallel
cmake --install "$WORK/build"
LIB="$WORK/stage/lib/libopenal.so"
[[ -s "$LIB" ]] || { echo "OpenAL build did not produce lib/libopenal.so." >&2; exit 4; }
READELF="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
[[ -x "$READELF" ]] || READELF="$(command -v readelf || true)"
[[ -n "$READELF" ]] || { echo "llvm-readelf/readelf is required." >&2; exit 5; }
HEADER="$("$READELF" -h "$LIB")"
grep -q 'Class:.*ELF64' <<<"$HEADER"
grep -q 'Machine:.*AArch64' <<<"$HEADER"
DEST="\${OPENAL_OUTPUT_DIR:-$ROOT/app/src/main/jniLibs/arm64-v8a}"
mkdir -p "$DEST"
install -m 0644 "$LIB" "$DEST/libopenal.so"
echo "Built OpenAL Soft ARM64 with OpenSL ES; ELF64/AArch64 verified: $DEST/libopenal.so"
