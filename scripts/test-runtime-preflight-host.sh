#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
if [ -z "${JAVA_HOME:-}" ]; then
    echo "JAVA_HOME must point to the JDK configured by the CI setup." >&2
    exit 2
fi
if [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
    echo "Set JAVA_HOME to a JDK 8 installation." >&2
    exit 2
fi

BUILD_DIR=$(mktemp -d "${TMPDIR:-/tmp}/nexus-runtime-preflight-host.XXXXXX")
cleanup() {
    rm -rf "$BUILD_DIR"
}
trap cleanup 0
trap 'exit 1' HUP INT TERM

STUB_DIR="$BUILD_DIR/stub/android/os"
CLASSES="$BUILD_DIR/classes"
mkdir -p "$STUB_DIR" "$CLASSES"
cat > "$STUB_DIR/Build.java" <<'JAVA'
package android.os;

/** Minimal compile-time Android platform values for standalone host tests. */
public final class Build {
    public static String[] SUPPORTED_ABIS = {"arm64-v8a"};

    public static final class VERSION {
        public static int SDK_INT = 35;

        private VERSION() { }
    }

    private Build() { }
}
JAVA

"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 -d "$CLASSES" \
    "$STUB_DIR/Build.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/Java8AndroidRuntimeInspector.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/VerifiedRuntimeInstaller.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/PojavRuntimeSourceCatalog.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeRegistry.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDependencyManifest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDependencyManifestPreflight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RegisteredRuntimeLibraryPreflight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/RegisteredJliLaunchGate.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidRuntimeInspector.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/AndroidRuntimeInspectorElfHeaderSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/RuntimeRegistrySelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/RegisteredRuntimeLibraryPreflightSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/RegisteredJliLaunchGateHostSelfTest.java"

"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.game.runtime.RegisteredRuntimeLibraryPreflightSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.game.runtime.RuntimeRegistrySelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.runtime.RegisteredJliLaunchGateHostSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.runtime.AndroidRuntimeInspectorElfHeaderSelfTest
