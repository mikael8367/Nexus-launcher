#!/bin/sh
# Host-only test; never builds an APK or loads extracted libraries.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
JDK=${JDK:-/home/daytona/workspace/nexus-test/jdk}
TMP=$(mktemp -d "${TMPDIR:-/tmp}/native-extractor-test.XXXXXX")
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
mkdir -p "$TMP/classes"
"$JDK/bin/javac" -source 1.7 -target 1.7 -d "$TMP/classes" \
  "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveExtractor.java" \
  "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveExtractorSelfTest.java"
"$JDK/bin/java" -cp "$TMP/classes" br.com.nexuslauncher.game.launch.NativeLibraryArchiveExtractorSelfTest
