#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVAC="$JAVA_HOME/bin/javac"
  JAVA="$JAVA_HOME/bin/java"
else
  JAVAC="$(command -v javac || true)"
  JAVA="$(command -v java || true)"
fi
if [[ -z "$JAVAC" || -z "$JAVA" || ! -x "$JAVAC" || ! -x "$JAVA" ]]; then
  echo "JDK não encontrado; configure JAVA_HOME ou o PATH." >&2
  exit 2
fi
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
"$JAVAC" -source 8 -target 8 -d "$OUT" \
  "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/Java8AndroidRuntimeInspector.java" \
  "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/Java8AndroidRuntimeInspectorSelfTest.java"
"$JAVA" -cp "$OUT" br.com.nexuslauncher.game.runtime.Java8AndroidRuntimeInspectorSelfTest
