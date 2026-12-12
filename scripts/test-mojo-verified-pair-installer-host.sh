#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
    echo "Set JAVA_HOME to a configured JDK 8 installation." >&2
    exit 2
fi

# No network access: use an explicitly supplied jar or an already-cached Maven/Gradle artifact.
XZ_JAR=${XZ_JAR:-}
if [ -z "$XZ_JAR" ]; then
    for candidate in \
        "$HOME/.m2/repository/org/tukaani/xz/1.12/xz-1.12.jar" \
        "$HOME/.gradle/caches/modules-2/files-2.1/org.tukaani/xz/1.12"/*/xz-1.12.jar; do
        if [ -f "$candidate" ]; then XZ_JAR=$candidate; break; fi
    done
fi
if [ -z "$XZ_JAR" ] || [ ! -f "$XZ_JAR" ]; then
    echo "XZ 1.12 jar is not cached. Set XZ_JAR to the existing org.tukaani:xz:1.12 jar; this script does not download." >&2
    exit 2
fi
EXPECTED_XZ_SHA256=3e158a87bd73d8afb4b6e8239c013b7d049c48563f45860ce99cd2e448cf4a6b
ACTUAL_XZ_SHA256=$(sha256sum "$XZ_JAR" | cut -d ' ' -f 1)
if [ "$ACTUAL_XZ_SHA256" != "$EXPECTED_XZ_SHA256" ]; then
    echo "XZ 1.12 jar SHA-256 mismatch." >&2
    exit 2
fi

BUILD_DIR=$(mktemp -d "${TMPDIR:-/tmp}/nexus-mojo-pair-host.XXXXXX")
cleanup() { rm -rf "$BUILD_DIR"; }
trap cleanup 0
trap 'exit 1' HUP INT TERM

CLASSES="$BUILD_DIR/classes"
mkdir -p "$CLASSES"
"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 \
    -cp "$XZ_JAR" -d "$CLASSES" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/MojoRuntimePackageVerifier.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/MojoTarRuntimeStager.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/MojoXzRuntimeStager.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/MojoVerifiedPairRuntimeInstaller.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/MojoVerifiedPairRuntimeInstallerSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/MojoTarRuntimeStagerSelfTest.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/MojoRuntimePackageAssetSelfTest.java"
"$JAVA_HOME/bin/java" -cp "$CLASSES:$XZ_JAR" \
    br.com.nexuslauncher.game.runtime.MojoTarRuntimeStagerSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES:$XZ_JAR" \
    br.com.nexuslauncher.game.runtime.MojoVerifiedPairRuntimeInstallerSelfTest
"$JAVA_HOME/bin/java" -cp "$CLASSES:$XZ_JAR" \
    br.com.nexuslauncher.game.runtime.MojoRuntimePackageAssetSelfTest "$ROOT"
