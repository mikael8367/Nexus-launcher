#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd "$(dirname "$0")" && pwd)
ROOT=$(CDPATH= cd "$SCRIPT_DIR/.." && pwd)
BUILD_DIR=$(mktemp -d "${TMPDIR:-/tmp}/nexus-launcher-jdk8-tests.XXXXXX")

cleanup() {
    rm -rf "$BUILD_DIR"
}
trap cleanup 0
trap 'exit 1' HUP INT TERM

# Guard the Mojo GLFW JNI initialization order: native callbacks must never run
# from a Java static initializer before AndroidGlfwRuntime installs their handlers.
GLFW_SOURCE="$ROOT/app/src/main/java/git/artdeell/dnbootstrap/glfw/GLFW.java"
GLFW_RUNTIME="$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/AndroidGlfwRuntime.java"
grep -q 'System.loadLibrary("glfw");' "$GLFW_SOURCE"
if grep -q 'GLFW.initialize();' "$GLFW_SOURCE"; then
    echo "GLFW.initialize must not run from the GLFW class static initializer" >&2
    exit 1
fi
CALLBACK_LINE=$(grep -n 'installCallbacks();' "$GLFW_RUNTIME" | head -n 1 | cut -d: -f1)
INIT_LINE=$(grep -n 'GLFW.initialize();' "$GLFW_RUNTIME" | head -n 1 | cut -d: -f1)
if [ -z "$CALLBACK_LINE" ] || [ -z "$INIT_LINE" ] || [ "$CALLBACK_LINE" -ge "$INIT_LINE" ]; then
    echo "GLFW callbacks must be installed before native initialization" >&2
    exit 1
fi

CLASSES="$BUILD_DIR/classes"
mkdir -p "$CLASSES"

javac -source 1.8 -target 1.8 -encoding UTF-8 -d "$CLASSES" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/install/MojoLwjgl2GlfwCatalog.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/install/MojoLwjgl2GlfwCatalogSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/GameNativeLibraryPath.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/GameNativeLibraryPathSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/RendererCacheManager.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/graphics/RendererCacheManagerSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/RendererBackend.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/graphics/RendererBackendSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/GameInputSink.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/GameInputQueue.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/graphics/GameInputQueueSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/GameTouchInput.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/graphics/GameTouchInputSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/LaunchPlan.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/LaunchCommandPlan.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/LaunchCommandPlanSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/validation/ArtifactIntegrityAuditor.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/validation/ArtifactIntegrityAuditorSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidJvmLibraryProbe.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/AndroidJvmLibraryProbeSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidRuntimeArchitecture.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/AndroidRuntimeArchitectureSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/EglSurfaceStateMachine.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/GraphicsPreflight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/graphics/RenderThreadTaskRunner.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/graphics/EglSurfaceStateMachineSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/graphics/GraphicsPreflightSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/graphics/RenderThreadTaskRunnerSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/LaunchSingleFlight.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/ProcessTable.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/OutputRing.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/LaunchDiagnostics.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/PojavRuntimeSourceCatalog.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/PojavRuntimeSourceCatalogSelfTest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeDependencyManifest.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/RuntimeManifestCapture.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/JliOutputCapture.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/JavaVersionOutput.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/JavaVersionOutputSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/LaunchSingleFlightSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/ProcessTableSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/OutputRingSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/LaunchDiagnosticsSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/RuntimeManifestCaptureSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/JliOutputCaptureSelfTest.java"

java -cp "$CLASSES" br.com.nexuslauncher.game.install.MojoLwjgl2GlfwCatalogSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.launch.GameNativeLibraryPathSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.graphics.GameInputQueueSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.graphics.GameTouchInputSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.graphics.RendererCacheManagerSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.graphics.RendererBackendSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.runtime.AndroidRuntimeArchitectureSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.graphics.EglSurfaceStateMachineSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.graphics.GraphicsPreflightSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.graphics.RenderThreadTaskRunnerSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.launch.LaunchCommandPlanSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.validation.ArtifactIntegrityAuditorSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.runtime.AndroidJvmLibraryProbeSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.launch.LaunchSingleFlightSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.launch.ProcessTableSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.launch.OutputRingSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.launch.LaunchDiagnosticsSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.runtime.RuntimeManifestCaptureSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.runtime.JliOutputCaptureSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.launch.JavaVersionOutputSelfTest
java -cp "$CLASSES" br.com.nexuslauncher.game.runtime.PojavRuntimeSourceCatalogSelfTest
