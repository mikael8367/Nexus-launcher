#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${JAVA_HOME:=/home/daytona/workspace/nexus-test/jdk}"
if [[ ! -x "$JAVA_HOME/bin/javac" || ! -x "$JAVA_HOME/bin/java" ]]; then
  echo "Required host JDK not found at $JAVA_HOME" >&2
  exit 2
fi
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

"$JAVA_HOME/bin/javac" -source 8 -target 8 -Xlint:all -d "$OUT" \
  "$ROOT/app/src/main/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveExtractor.java" \
  "$ROOT/app/src/test/java/br/com/nexuslauncher/game/launch/NativeLibraryArchiveExtractorSelfTest.java"
"$JAVA_HOME/bin/java" -cp "$OUT" br.com.nexuslauncher.game.launch.NativeLibraryArchiveExtractorSelfTest
