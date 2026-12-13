#!/usr/bin/env bash
# Build FCL-Team/LWJGL-Pojav at the pinned commit for Android arm64-v8a.
#
# The upstream entrypoint is ci_build.bash, but it is hardcoded for
# armeabi-v7a (dyncall) and $ANDROID_SDK_ROOT/ndk-bundle. This script
# therefore replays its steps with the ABI switched to arm64-v8a:
#   1. ant -Dbinding.driftfx=false compile-templates compile
#      (LWJGL_BUILD_ARCH=arm64 is honored by config/build-definitions.xml)
#   2. build dyncall 1.0 for arm64-v8a with the NDK CMake toolchain
#   3. ndk-build in android_build/ with APP_ABI=arm64-v8a
# Requires a JDK 11 JAVA_HOME (Nashorn template generation) and
# ANDROID_NDK_HOME pointing at an installed NDK.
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
: "${JAVA_HOME:?JAVA_HOME must point to a JDK 11 installation}"
export LWJGL_BUILD_ARCH=arm64
export ANDROID_NDK_HOME JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

command -v ant >/dev/null
command -v cmake >/dev/null
command -v readelf >/dev/null
command -v wget >/dev/null
java -version 2>&1 | grep -q '"11' || {
  echo "LWJGL template generation requires JDK 11 (Nashorn); got:" >&2
  java -version 2>&1 >&2
  exit 1
}
ant -version

cd "$WORK"
ANT_OPTS="-Dnashorn.args=\"--no-deprecation-warning\"" \
  ant -Dbinding.driftfx=false compile-templates compile

# dyncall 1.0 for arm64-v8a (upstream build_dyncall.bash targets armeabi-v7a).
cd "$WORK/android_build"
wget -nv -O dyncall-1.0.tar.gz "https://www.dyncall.org/r1.0/dyncall-1.0.tar.gz"
tar xf dyncall-1.0.tar.gz
rm -rf dyncall-1.0/android_arm_build
mkdir -p dyncall-1.0/android_arm_build
cmake -S dyncall-1.0 -B dyncall-1.0/android_arm_build \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_NATIVE_API_LEVEL=21 \
  -DBUILD_SHARED_LIBS=ON
cmake --build dyncall-1.0/android_arm_build
mkdir -p jni/arm64-v8a
cp dyncall-1.0/android_arm_build/dyncall/libdyncall_s.a jni/arm64-v8a/
cp dyncall-1.0/android_arm_build/dyncallback/libdyncallback_s.a jni/arm64-v8a/
cp dyncall-1.0/android_arm_build/dynload/libdynload_s.a jni/arm64-v8a/

# Android.mk already resolves the prebuilts via $(TARGET_ARCH_ABI).
sed -i 's/^APP_ABI := armeabi-v7a$/APP_ABI := arm64-v8a/' jni/Application.mk
grep -q '^APP_ABI := arm64-v8a$' jni/Application.mk
"$ANDROID_NDK_HOME/ndk-build"

OUT="$WORK/android_build/libs/arm64-v8a"
test -d "$OUT"
find "$OUT" -maxdepth 1 -type f -name '*.so' -print -quit | grep -q .
while IFS= read -r so; do
  readelf -h "$so" | grep -q 'AArch64' || {
    echo "Not an AArch64 ELF: $so" >&2
    exit 1
  }
done < <(find "$OUT" -maxdepth 1 -type f -name '*.so' -print)

# The ant build leaves compiled classes under bin/classes (no jars). The
# lwjglx compatibility classes are NOT part of this upstream repo (they live
# in PojavLauncher), so validate the LWJGL3 classes actually produced here.
echo "Ant output layout under bin/:"
find "$WORK/bin" -maxdepth 2 | sort | head -50
test -d "$WORK/bin/classes/lwjgl"
find "$WORK/bin/classes/lwjgl" -name '*.class' -print -quit | grep -q .

DEST="$ROOT/build/pojav-lwjgl-arm64"
rm -rf "$DEST"
mkdir -p "$DEST/natives" "$DEST/libraries"
cp "$OUT"/*.so "$DEST/natives/"
find "$WORK/bin" -name '*.jar' -exec cp {} "$DEST/libraries/" \; || true
if [ ! -n "$(ls -A "$DEST/libraries" 2>/dev/null)" ]; then
  jar --create --file "$DEST/libraries/lwjgl-classes.jar" \
    -C "$WORK/bin/classes/lwjgl" .
fi
cat > "$DEST/BUILD-METADATA.txt" <<META
Upstream: $UPSTREAM
Commit: $PIN
Target: Android arm64-v8a
Purpose: LWJGL 3 arm64 natives and classes for Minecraft 1.12.2 and older
Notes: upstream ci_build.bash replayed with APP_ABI=arm64-v8a and a
dyncall 1.0 build for arm64-v8a (upstream defaults to armeabi-v7a).
The lwjglx compatibility layer is not part of this upstream repository.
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
