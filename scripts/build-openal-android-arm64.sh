#!/usr/bin/env bash
# Build OpenAL Soft 1.24.3 for Android ARM64 using the upstream source tag.
# The script intentionally does not reuse the unlicensed MojoLauncher wrapper.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
[[ -n "$NDK" && -f "$NDK/build/cmake/android.toolchain.cmake" ]] || {
  echo "Set ANDROID_NDK_HOME to an installed Android NDK." >&2
  exit 2
}
command -v git >/dev/null 2>&1 || { echo "git is required." >&2; exit 2; }
command -v cmake >/dev/null 2>&1 || { echo "cmake is required." >&2; exit 2; }
command -v ninja >/dev/null 2>&1 || { echo "ninja is required." >&2; exit 2; }

WORK="$(mktemp -d "${TMPDIR:-/tmp}/nexus-openal-arm64.XXXXXX")"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT HUP INT TERM
SOURCE="$WORK/openal-soft"
BUILD="$WORK/build"
STAGE="$WORK/stage"

git clone --quiet --depth 1 --branch 1.24.3 https://github.com/kcat/openal-soft.git "$SOURCE"
git -C "$SOURCE" describe --tags --exact-match | grep -Fx "1.24.3" >/dev/null || {
  echo "The checked out OpenAL Soft source is not the expected 1.24.3 tag." >&2
  exit 3
}
EXPECTED_COMMIT="dc7d7054a5b4f3bec1dc23a42fd616a0847af948"
ACTUAL_COMMIT="$(git -C "$SOURCE" rev-parse HEAD)"
[[ "$ACTUAL_COMMIT" == "$EXPECTED_COMMIT" ]] || {
  echo "OpenAL Soft tag resolved to an unexpected commit: $ACTUAL_COMMIT" >&2
  exit 3
}

cmake -S "$SOURCE" -B "$BUILD" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-23 \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$STAGE" \
  -DLIBTYPE=SHARED \
  -DALSOFT_BACKEND_OBOE=OFF -DALSOFT_BACKEND_OPENSL=ON \
  -DALSOFT_REQUIRE_OPENSL=ON -DALSOFT_BACKEND_WAVE=OFF \
  -DALSOFT_BACKEND_PIPEWIRE=OFF -DALSOFT_BACKEND_PULSEAUDIO=OFF \
  -DALSOFT_BACKEND_ALSA=OFF -DALSOFT_BACKEND_OSS=OFF \
  -DALSOFT_BACKEND_SOLARIS=OFF -DALSOFT_BACKEND_SNDIO=OFF \
  -DALSOFT_BACKEND_JACK=OFF -DALSOFT_BACKEND_PORTAUDIO=OFF \
  -DALSOFT_BACKEND_SDL2=OFF -DALSOFT_BACKEND_SDL3=OFF \
  -DALSOFT_UTILS=OFF -DALSOFT_EXAMPLES=OFF -DALSOFT_TESTS=OFF \
  -DALSOFT_INSTALL_UTILS=OFF -DALSOFT_INSTALL_EXAMPLES=OFF
cmake --build "$BUILD" --parallel
cmake --install "$BUILD"

LIB="$STAGE/lib/libopenal.so"
[[ -s "$LIB" ]] || { echo "OpenAL build did not produce lib/libopenal.so." >&2; exit 4; }
READELF="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
[[ -x "$READELF" ]] || READELF="$(command -v readelf || true)"
[[ -n "$READELF" ]] || { echo "llvm-readelf/readelf is required." >&2; exit 5; }
HEADER="$("$READELF" -h "$LIB")"
grep -q 'Class:.*ELF64' <<<"$HEADER"
grep -q 'Machine:.*AArch64' <<<"$HEADER"
DYNAMIC="$("$READELF" -d "$LIB")"
if grep -qi 'liboboe' <<<"$DYNAMIC"; then
  echo "OpenAL binary unexpectedly depends on Oboe." >&2
  exit 7
fi
command -v strings >/dev/null 2>&1 || { echo "strings is required for backend verification." >&2; exit 8; }
strings "$LIB" | grep -F 'libOpenSLES.so' >/dev/null || {
  echo "OpenAL binary does not contain the required OpenSL ES backend loader." >&2
  exit 6
}
SYMBOLS="$("$READELF" --dyn-syms "$LIB")"
grep -q 'alcOpenDevice' <<<"$SYMBOLS"
grep -q 'alSourcePlay' <<<"$SYMBOLS"

DEST="${OPENAL_OUTPUT_DIR:-$ROOT/build/openal-arm64}"
mkdir -p "$DEST"
install -m 0644 "$LIB" "$DEST/libopenal.so"
echo "Built OpenAL Soft 1.24.3 ARM64 (OpenSL ES); ELF64/AArch64 verified: $DEST/libopenal.so"
