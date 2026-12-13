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
if [ -z "${JSON_JAR:-}" ] || [ ! -f "${JSON_JAR:-}" ]; then
    echo "JSON_JAR must point to the pinned org.json jar used for host compilation." >&2
    exit 2
fi

BUILD_DIR=$(mktemp -d "${TMPDIR:-/tmp}/nexus-launch-preparer-host.XXXXXX")
cleanup() { rm -rf "$BUILD_DIR"; }
trap cleanup 0
trap 'exit 1' HUP INT TERM

CLASSES="$BUILD_DIR/classes"
mkdir -p "$CLASSES"

"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 -cp "$JSON_JAR" -d "$CLASSES" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/VersionRequirements.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/install/MojoLwjgl2GlfwCatalog.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/install/MojoLwjgl2GlfwMetadata.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/GameNativeLibraryPath.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveExtractor.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveSetInstaller.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/LaunchPlan.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/LaunchInvocationPreparer.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/LaunchInvocationPreparerIntegritySelfTest.java"

"$JAVA_HOME/bin/java" -cp "$CLASSES:$JSON_JAR" \
    br.com.nexuslauncher.game.launch.LaunchInvocationPreparerIntegritySelfTest
