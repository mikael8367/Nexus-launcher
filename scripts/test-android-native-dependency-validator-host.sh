#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
if [ -z "${JAVA_HOME:-}" ]; then
    echo "Set JAVA_HOME to the configured JDK." >&2
    exit 2
fi
if [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
    echo "JAVA_HOME must contain javac and java." >&2
    exit 2
fi

BUILD_DIR=$(mktemp -d "${TMPDIR:-/tmp}/nexus-android-native-validator.XXXXXX")
cleanup() { rm -rf "$BUILD_DIR"; }
trap cleanup 0
trap 'exit 1' HUP INT TERM
mkdir -p "$BUILD_DIR/classes"
"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 -d "$BUILD_DIR/classes" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/runtime/AndroidNativeDependencyValidator.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/runtime/AndroidNativeDependencyValidatorSelfTest.java"
"$JAVA_HOME/bin/java" -cp "$BUILD_DIR/classes" br.com.nexuslauncher.runtime.AndroidNativeDependencyValidatorSelfTest
