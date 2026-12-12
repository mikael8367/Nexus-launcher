#!/bin/sh
# Host-only test; never builds an APK or loads native libraries.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "JAVA_HOME must point to a JDK with javac and java." >&2
  exit 2
fi
TMP=$(mktemp -d "${TMPDIR:-/tmp}/native-set-installer-test.XXXXXX")
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
mkdir -p "$TMP/classes"
"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 -d "$TMP/classes" \
  "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveExtractor.java" \
  "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveSetInstaller.java" \
  "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveSetInstallerSelfTest.java"
"$JAVA_HOME/bin/java" -cp "$TMP/classes" br.com.nexuslauncher.game.launch.NativeLibraryArchiveSetInstallerSelfTest
