#!/usr/bin/env bash
# Host-only OpenAL prerequisite checks. Never load or execute the staged ELF or archives.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JDK_HOME="${HOST_JAVA_HOME:-${JAVA_HOME:-}}"
if [[ -n "$JDK_HOME" ]]; then
    JAVAC="${JDK_HOME}/bin/javac"
    JAVA="${JDK_HOME}/bin/java"
else
    JAVAC="$(command -v javac || true)"
    JAVA="$(command -v java || true)"
fi
[[ -x "$JAVAC" && -x "$JAVA" ]] || { echo "Java 8 toolchain not found; set HOST_JAVA_HOME or JAVA_HOME" >&2; exit 2; }
JAVAC_VERSION="$("$JAVAC" -version 2>&1)"
JAVA_VERSION="$("$JAVA" -version 2>&1)"
[[ "$JAVAC_VERSION" == javac\ 1.8.* && "$JAVA_VERSION" == *'version "1.8.'* ]] || {
    echo "Java 8 required; found: $JAVAC_VERSION / ${JAVA_VERSION%%$'\n'*}" >&2
    exit 2
}
WORK="$(mktemp -d "${TMPDIR:-/tmp}/openal-prerequisites-host.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes"
"$JAVAC" -source 1.8 -target 1.8 -encoding UTF-8 -d "$WORK/classes" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/OpenAlPrerequisiteVerifier.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/OpenAlPathChecks.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/OpenAlPrerequisiteVerifierSelfTest.java"
"$JAVA" -cp "$WORK/classes" br.com.nexuslauncher.runtime.OpenAlPrerequisiteVerifier "$ROOT"
"$JAVA" -cp "$WORK/classes" br.com.nexuslauncher.runtime.OpenAlPrerequisiteVerifierSelfTest "$ROOT"
