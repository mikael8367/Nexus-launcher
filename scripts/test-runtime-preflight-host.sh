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
RUNTIME_STUB_DIR="$BUILD_DIR/stub/br/com/nexuslauncher/game/runtime"
CLASSES="$BUILD_DIR/classes"
mkdir -p "$STUB_DIR" "$BUILD_DIR/stub/android/content" "$RUNTIME_STUB_DIR" "$CLASSES"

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

cat > "$BUILD_DIR/stub/android/content/Context.java" <<'JAVA'
package android.content;

/** Compile-time context stub; host tests never instantiate the Android setup constructor. */
public abstract class Context { }
JAVA

cat > "$RUNTIME_STUB_DIR/PinnedRuntimeReceiptStore.java" <<'JAVA'
package br.com.nexuslauncher.game.runtime;

import android.content.Context;
import java.io.IOException;

/** Host-test stub for Android Keystore receipt persistence. */
public final class PinnedRuntimeReceiptStore {
    public PinnedRuntimeReceiptStore(Context context) { }
    public void ensureReady() { }
    public boolean isAvailable() { return true; }
    public String protectionError() { return null; }
    void save(RuntimeRegistry.Entry entry) throws IOException { }
    public void restore(RuntimeRegistry registry) { }
}
JAVA

cat > "$RUNTIME_STUB_DIR/MojoTarRuntimeStager.java" <<'JAVA'
package br.com.nexuslauncher.game.runtime;

import java.io.File;

/** Compile-time TAR stager contract; archive staging itself is tested by another host suite. */
public final class MojoTarRuntimeStager {
    public static final long MAX_EXPANDED_BYTES = 512L * 1024L * 1024L;
    public static final class StagedPair {
        public final File directory;
        public StagedPair(File directory) { this.directory = directory; }
    }
}
JAVA

cat > "$RUNTIME_STUB_DIR/MojoXzRuntimeStager.java" <<'JAVA'
package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/** Compile-time XZ stager contract; this test invokes only the ZIP payload filter. */
public final class MojoXzRuntimeStager {
    static MojoTarRuntimeStager.StagedPair stageXzTarPair(InputStream universal,
            InputStream arm64, File parent, String prefix) throws IOException {
        throw new IOException("XZ/TAR staging is not exercised by this test.");
    }
}
JAVA

"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 -d "$CLASSES" \
    "$STUB_DIR/Build.java" \
    "$BUILD_DIR/stub/android/content/Context.java" \
    "$RUNTIME_STUB_DIR/PinnedRuntimeReceiptStore.java" \
    "$RUNTIME_STUB_DIR/MojoTarRuntimeStager.java" \
    "$RUNTIME_STUB_DIR/MojoXzRuntimeStager.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/Java8AndroidRuntimeInspector.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/VerifiedRuntimeInstaller.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/PinnedPojavRuntimeInstaller.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/PojavRuntimeSourceCatalog.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDiskSpace.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeRegistry.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeManager.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDependencyManifest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDependencyManifestPreflight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RegisteredRuntimeLibraryPreflight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/RegisteredJliLaunchGate.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidRuntimeInspector.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/AndroidRuntimeInspectorElfHeaderSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/RuntimeRegistrySelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/RegisteredRuntimeLibraryPreflightSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/RegisteredJliLaunchGateHostSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/PinnedPojavZipPayloadSelfTest.java"

"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.game.runtime.PinnedPojavZipPayloadSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.game.runtime.RegisteredRuntimeLibraryPreflightSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.game.runtime.RuntimeRegistrySelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.runtime.RegisteredJliLaunchGateHostSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" br.com.nexuslauncher.runtime.AndroidRuntimeInspectorElfHeaderSelfTest
