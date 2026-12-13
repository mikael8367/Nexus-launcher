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

# Exercise JLI_Launch itself in a fresh native process, not inside the host JVM process.
JLI_LIB=$(find "$JAVA_HOME" -type f -name libjli.so -print -quit)
test -n "$JLI_LIB" && test -s "$JLI_LIB"
mkdir -p "$TMP/real-jli-classes"
cat > "$TMP/NexusRealJvmSmoke.java" <<'JAVA'
public final class NexusRealJvmSmoke {
    public static void main(String[] args) throws Exception {
        System.out.println("NEXUS_REAL_JLI_VM_STARTED");
        // Prove the VM keeps executing main (not just that JLI_Launch returned):
        // stay alive across heartbeats, then complete normally.
        for (int i = 1; i <= 2; i++) {
            Thread.sleep(1000);
            System.out.println("NEXUS_REAL_JLI_VM_TICK=" + i);
        }
        System.out.println("NEXUS_REAL_JLI_VM_COMPLETED");
    }
}
JAVA
"$JAVA_HOME/bin/javac" -source 7 -target 7 -d "$TMP/real-jli-classes" \
    "$TMP/NexusRealJvmSmoke.java"
# Put the helper beside the resolved java executable: JLI derives its JRE from /proc/self/exe.
JAVA_EXECUTABLE=$(readlink -f "$JAVA_HOME/bin/java")
JAVA_EXEC_DIR=$(dirname "$JAVA_EXECUTABLE")
REAL_JLI_HELPER="$JAVA_EXEC_DIR/nexus-jli-host-smoke"
"$CXX" -std=c++11 -Wall -Wextra -Werror \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    "$ROOT/app/src/test/cpp/real_jli_host_launch.cpp" -ldl \
    -o "$REAL_JLI_HELPER"
# Do not export a broad LD_LIBRARY_PATH: pointing it at the JDK lib dirs makes
# JLI_Launch hang on JDK 17 (verified locally), while the launcher resolves
# libjvm relative to the executable home on its own. Bound the run so a
# launcher hang fails fast instead of consuming the whole CI job timeout.
if ! timeout 120 env NEXUS_TEST_JLI_PATH="$JLI_LIB" \
    "$REAL_JLI_HELPER" -cp "$TMP/real-jli-classes" NexusRealJvmSmoke \
    > "$TMP/real-jli.log" 2>&1; then
    cat "$TMP/real-jli.log" >&2
    exit 1
fi
grep -F "NEXUS_REAL_JLI_VM_STARTED" "$TMP/real-jli.log"
grep -F "NEXUS_REAL_JLI_VM_TICK=1" "$TMP/real-jli.log"
grep -F "NEXUS_REAL_JLI_VM_TICK=2" "$TMP/real-jli.log"
grep -F "NEXUS_REAL_JLI_VM_COMPLETED" "$TMP/real-jli.log"
grep -F "HOST_JLI_RETURN=0" "$TMP/real-jli.log"
