#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${RUNNER_TEMP:-/tmp}/nexus-lwjgl-pojav"
UPSTREAM="https://github.com/FCL-Team/LWJGL-Pojav.git"
PIN="e7131bc67d2adcfe9b98a6482474a87bf3dd413f"

rm -rf "$WORK"
git init "$WORK"
git -C "$WORK" remote add origin "$UPSTREAM"
git -C "$WORK" fetch --depth 1 origin "$PIN"
git -C "$WORK" checkout --detach FETCH_HEAD

if [ "$(git -C "$WORK" rev-parse HEAD)" != "$PIN" ]; then
  echo "LWJGL-Pojav checkout did not match the pinned commit" >&2
  exit 1
fi

: "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must point to the Android NDK}"
: "${JAVA8_HOME:?JAVA8_HOME must point to a Java 8 JDK}"
export LWJGL_BUILD_ARCH=arm64
export ANDROID_NDK_HOME JAVA8_HOME
export PATH="$JAVA8_HOME/bin:$PATH"

command -v ant >/dev/null
command -v readelf >/dev/null
java -version 2>&1 | grep -q '1\.8\|version "8'
ant -version

cd "$WORK"
bash ci_build_android.bash

OUT="$WORK/bin/out"
JARS="$WORK/bin/RELEASE"
test -d "$OUT"
test -d "$JARS"

# Validate every produced ELF as Android ARM64 before publishing the bundle.
find "$OUT" -maxdepth 1 -type f -name '*.so' -print -quit | grep -q .
while IFS= read -r so; do
  readelf -h "$so" | grep -q 'AArch64'
done < <(find "$OUT" -maxdepth 1 -type f -name '*.so' -print)

# The compatibility layer is the critical part for Minecraft 1.12.2.
find "$JARS" -maxdepth 1 -type f -name '*.jar' -print -quit | grep -q .
if ! find "$JARS" -maxdepth 1 -type f -name '*.jar' -print0 |
    xargs -0 -r -n1 sh -c 'jar tf "$1" 2>/dev/null | grep -q "^org/lwjglx/"' _; then
  echo "No built LWJGL jar contains the required lwjglx compatibility classes" >&2
  exit 1
fi

DEST="$ROOT/build/pojav-lwjgl-arm64"
rm -rf "$DEST"
mkdir -p "$DEST/natives" "$DEST/libraries"
cp "$OUT"/*.so "$DEST/natives/"
cp "$JARS"/*.jar "$DEST/libraries/"
cat > "$DEST/BUILD-METADATA.txt" <<META
Upstream: $UPSTREAM
Commit: $PIN
Target: Android arm64-v8a
Purpose: LWJGL 3.3.3 + lwjglx compatibility for Minecraft 1.12.2 and older
Important: build artifact only; not yet activated by the launch pipeline.
META
(
  cd "$DEST"
  find natives libraries -type f -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS
)
mkdir -p "$ROOT/build"
tar -C "$ROOT/build" -czf "$ROOT/build/nexus-lwjgl-pojav-arm64.tar.gz" pojav-lwjgl-arm64
sha256sum "$ROOT/build/nexus-lwjgl-pojav-arm64.tar.gz" > "$ROOT/build/nexus-lwjgl-pojav-arm64.tar.gz.sha256"
echo "Created and validated build/nexus-lwjgl-pojav-arm64.tar.gz"
