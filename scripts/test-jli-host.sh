#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
if [ -z "${JAVA_HOME:-}" ]; then
    echo "JAVA_HOME must point to the JDK configured by the CI setup." >&2
    exit 2
fi
if [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
    echo "Set JAVA_HOME to a JDK 8 installation." >&2
    exit 2
fi
CXX=${CXX:-g++}
TMP=$(mktemp -d "${TMPDIR:-/tmp}/nexus-jli-host.XXXXXX")
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
mkdir -p "$TMP/classes" "$TMP/with-jli" "$TMP/no-jli" "$TMP/invalid" "$TMP/no-jvm" "$TMP/two-jvm-symbols"
"$CXX" -std=c++11 -Wall -Wextra -Werror -fPIC -shared \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    "$ROOT/app/src/main/cpp/android_jvm_library_probe.cpp" \
    "$ROOT/app/src/main/cpp/android_jli_launch.cpp" -ldl \
    -o "$TMP/libnexus_jvm_probe.so"
"$CXX" -std=c++11 -Wall -Wextra -Werror -fPIC -shared \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    "$ROOT/app/src/test/cpp/fake_jli.cpp" -o "$TMP/with-jli/libjli.so"
"$CXX" -std=c++11 -Wall -Wextra -Werror -fPIC -shared \
    -x c++ -o "$TMP/no-jli/libjli.so" - <<'CPP'
extern "C" int unrelated_symbol() { return 1; }
CPP
printf 'not an ELF shared object\n' > "$TMP/invalid/libjli.so"
cp "$TMP/no-jli/libjli.so" "$TMP/no-jvm/libjvm.so"
"$CXX" -std=c++11 -Wall -Wextra -Werror -fPIC -shared -x c++ - \
    -o "$TMP/two-jvm-symbols/libjvm.so" <<'CPP'
extern "C" int JNI_CreateJavaVM() { return 0; }
extern "C" int JNI_GetDefaultJavaVMInitArgs() { return 0; }
CPP
printf 'not an ELF shared object\n' > "$TMP/invalid/libjvm.so"
HOST_LIBJVM=$(find "$JAVA_HOME" -type f -name libjvm.so -print -quit)
test -n "$HOST_LIBJVM" && test -s "$HOST_LIBJVM"
"$JAVA_HOME/bin/javac" -source 7 -target 7 -d "$TMP/classes" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/JliLaunchBridge.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidRuntimeLibraryPath.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidJvmLibraryProbe.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/AndroidRuntimeLibraryPathSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/JliLaunchBridgeHostSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/AndroidJvmLibraryProbeSelfTest.java"
"$JAVA_HOME/bin/java" -Djava.library.path="$TMP" -cp "$TMP/classes" \
    br.com.nexuslauncher.runtime.JliLaunchBridgeHostSelfTest \
    "$TMP/with-jli/libjli.so" "$TMP/no-jli/libjli.so" "$TMP/invalid/libjli.so"
"$JAVA_HOME/bin/java" -cp "$TMP/classes" \
    br.com.nexuslauncher.runtime.AndroidRuntimeLibraryPathSelfTest
"$JAVA_HOME/bin/java" -Djava.library.path="$TMP" -cp "$TMP/classes" \
    br.com.nexuslauncher.runtime.AndroidJvmLibraryProbeSelfTest \
    "$HOST_LIBJVM" "$TMP/no-jvm/libjvm.so" "$TMP/invalid/libjvm.so" \
    "$TMP/two-jvm-symbols/libjvm.so"
