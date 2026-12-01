#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/javac" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
    echo "Set JAVA_HOME to a JDK 8 installation." >&2
    exit 2
fi

BUILD_DIR=$(mktemp -d "${TMPDIR:-/tmp}/nexus-mojo-tar-host.XXXXXX")
cleanup() { rm -rf "$BUILD_DIR"; }
trap cleanup 0
trap 'exit 1' HUP INT TERM
STUBS="$BUILD_DIR/stubs/org/tukaani/xz"
CLASSES="$BUILD_DIR/classes"
mkdir -p "$STUBS" "$CLASSES"

# Minimal API-only stubs: --tar-only deliberately never constructs an XZ decoder or encoder.
cat > "$STUBS/ArrayCache.java" <<'JAVA'
package org.tukaani.xz;
public abstract class ArrayCache {
    public static ArrayCache getDummyCache() { return new ArrayCache() { }; }
}
JAVA
cat > "$STUBS/LZMA2Options.java" <<'JAVA'
package org.tukaani.xz;
public final class LZMA2Options {
    public LZMA2Options(int preset) { }
    public void setDictSize(int size) { }
}
JAVA
cat > "$STUBS/XZInputStream.java" <<'JAVA'
package org.tukaani.xz;
import java.io.IOException;
import java.io.InputStream;
public final class XZInputStream extends InputStream {
    private final InputStream input;
    public XZInputStream(InputStream input, int memoryLimitKiB, boolean verifyCheck, ArrayCache cache) {
        this.input = input;
    }
    @Override public int read() throws IOException { return input.read(); }
    @Override public int read(byte[] b, int off, int len) throws IOException { return input.read(b, off, len); }
    @Override public void close() throws IOException { input.close(); }
}
JAVA
cat > "$STUBS/XZOutputStream.java" <<'JAVA'
package org.tukaani.xz;
import java.io.IOException;
import java.io.OutputStream;
public final class XZOutputStream extends OutputStream {
    private final OutputStream output;
    public XZOutputStream(OutputStream output, LZMA2Options options) { this.output = output; }
    @Override public void write(int value) throws IOException { output.write(value); }
    @Override public void write(byte[] b, int off, int len) throws IOException { output.write(b, off, len); }
    @Override public void close() throws IOException { output.close(); }
}
JAVA

"$JAVA_HOME/bin/javac" -source 1.8 -target 1.8 -encoding UTF-8 -d "$CLASSES" \
    "$STUBS/ArrayCache.java" "$STUBS/LZMA2Options.java" \
    "$STUBS/XZInputStream.java" "$STUBS/XZOutputStream.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/MojoTarRuntimeStager.java" \
    "$ROOT/app/src/main/java/br/com/nexuslauncher/game/runtime/MojoXzRuntimeStager.java" \
    "$ROOT/app/src/test/java/br/com/nexuslauncher/game/runtime/MojoTarRuntimeStagerSelfTest.java"
"$JAVA_HOME/bin/java" -cp "$CLASSES" \
    br.com.nexuslauncher.game.runtime.MojoTarRuntimeStagerSelfTest --tar-only
