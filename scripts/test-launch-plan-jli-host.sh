#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
if [ -z "${JAVA_HOME:-}" ]; then
    echo "JAVA_HOME must point to the host JDK used for Java-only tests." >&2
    exit 2
fi
if [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
    echo "Set JAVA_HOME to an installed host JDK." >&2
    exit 2
fi

BUILD_DIR=$(mktemp -d "${TMPDIR:-/tmp}/nexus-launch-plan-jli-host.XXXXXX")
cleanup() { rm -rf "$BUILD_DIR"; }
trap cleanup 0
trap 'exit 1' HUP INT TERM

STUB_DIR="$BUILD_DIR/stub"
CLASSES="$BUILD_DIR/classes"
mkdir -p "$STUB_DIR/android/os" "$STUB_DIR/android/content" "$STUB_DIR/android/view" \
    "$STUB_DIR/br/com/nexuslauncher/runtime" "$CLASSES"
cat > "$STUB_DIR/android/view/Surface.java" <<'JAVA'
package android.view;

/** Test-only type stub; no Android operations are modeled. */
public class Surface {
    public boolean isValid() { return false; }
}
JAVA
cat > "$STUB_DIR/android/os/Build.java" <<'JAVA'
package android.os;

/** Compile-time platform values only; the host test does not simulate Android execution. */
public final class Build {
    public static String[] SUPPORTED_ABIS = {"arm64-v8a"};
    public static final class VERSION {
        public static int SDK_INT = 35;
        private VERSION() { }
    }
    private Build() { }
}
JAVA
cat > "$STUB_DIR/android/content/Context.java" <<'JAVA'
package android.content;

/** Test-only type stub; no Android operations are modeled. */
public class Context { }
JAVA
cat > "$STUB_DIR/br/com/nexuslauncher/runtime/AndroidJliLaunchService.java" <<'JAVA'
package br.com.nexuslauncher.runtime;

import android.content.Context;
import android.view.Surface;
import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;
import java.io.IOException;
import java.util.concurrent.Executor;

/** Capturing boundary stub. It never binds, starts a process, or loads a library. */
public final class AndroidJliLaunchService {
    public static int hostCallCount;
    public static String hostRuntimeId;
    public static int hostJavaMajor;
    public static String[] hostArgv;
    public static RuntimeDependencyManifest hostManifest;
    public static String hostRendererId;
    public static boolean hostAllowRisk;
    public static IOException hostFailure;
    public interface Callback { void onComplete(Integer result, IOException error); }
    public static void resetHostCapture() {
        hostCallCount = 0; hostRuntimeId = null; hostJavaMajor = -1; hostArgv = null;
        hostManifest = null; hostAllowRisk = false; hostFailure = null;
    }
    static boolean isRuntimeVersionProbe(String[] argv) {
        return argv != null && argv.length == 2 && "-version".equals(argv[1]);
    }
    static boolean isRuntimeVersionProbe(String[] argv, String expectedJavaPath) {
        return expectedJavaPath != null && isRuntimeVersionProbe(argv)
                && expectedJavaPath.equals(argv[0]);
    }
    public static void launch(Context context, RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, String independentlyTrustedLibJliSha256, String[] argv,
            RuntimeDependencyManifest manifest, boolean allowRiskOfProcessExit,
            Executor callbackExecutor, Callback callback) throws IOException {
        hostCallCount++;
        hostRuntimeId = runtimeId; hostJavaMajor = requiredJavaMajor;
        hostArgv = argv == null ? null : argv.clone(); hostManifest = manifest;
        hostAllowRisk = allowRiskOfProcessExit;
        if (hostFailure != null) throw hostFailure;
    }
    public static void launch(Context context, RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, String independentlyTrustedLibJliSha256, String[] argv,
            RuntimeDependencyManifest manifest, Surface gameSurface,
            int surfaceWidth, int surfaceHeight,
            boolean allowRiskOfProcessExit, Executor callbackExecutor, Callback callback) throws IOException {
        launch(context, registry, runtimeId, requiredJavaMajor, independentlyTrustedLibJliSha256,
                argv, manifest, allowRiskOfProcessExit, callbackExecutor, callback);
    }
    public static void launch(Context context, RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, String independentlyTrustedLibJliSha256, String[] argv,
            RuntimeDependencyManifest manifest, Surface gameSurface,
            int surfaceWidth, int surfaceHeight, String rendererId,
            boolean allowRiskOfProcessExit, Executor callbackExecutor, Callback callback) throws IOException {
        hostRendererId = rendererId;
        launch(context, registry, runtimeId, requiredJavaMajor, independentlyTrustedLibJliSha256,
                argv, manifest, allowRiskOfProcessExit, callbackExecutor, callback);
    }
}
JAVA

set --
if [ -f "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeInstallProgress.java" ]; then
    set -- "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeInstallProgress.java"
fi
"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 -d "$CLASSES" \
    "$@" \
    "$STUB_DIR/android/os/Build.java" \
    "$STUB_DIR/android/content/Context.java" \
    "$STUB_DIR/android/view/Surface.java" \
    "$STUB_DIR/br/com/nexuslauncher/runtime/AndroidJliLaunchService.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/LaunchPlan.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/VerifiedRuntimeInstaller.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/Java8AndroidRuntimeInspector.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/PojavRuntimeSourceCatalog.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeRegistry.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDependencyManifest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDependencyManifestPreflight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RegisteredRuntimeLibraryPreflight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/RegisteredJliLaunchGate.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/LaunchPlanJliCoordinator.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/JliLaunchRequest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidJliLaunchOrchestrator.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/LaunchPlanJliCoordinatorHostSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/JliLaunchRequestHostSelfTest.java"

"$JAVA_HOME/bin/java" -cp "$CLASSES" \
    br.com.nexuslauncher.runtime.LaunchPlanJliCoordinatorHostSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES" \
    br.com.nexuslauncher.runtime.JliLaunchRequestHostSelfTest
