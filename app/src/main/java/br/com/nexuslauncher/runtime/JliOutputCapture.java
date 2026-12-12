package br.com.nexuslauncher.runtime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.util.List;

import br.com.nexuslauncher.game.launch.OutputRing;

/**
 * Redirects System.out/System.err of the dedicated JLI process into a bounded log
 * file while preserving the original streams. The launched JVM inherits these
 * streams, so the game's real stdout/stderr land in the capture. Pure java.io:
 * covered by a host self-test. Only the isolated JLI process should call this.
 */
public final class JliOutputCapture {

    private static final long MAX_LOG_BYTES = 2L * 1024L * 1024L;
    private static final int TAIL_LINES = 200;
    private static final OutputRing LAST_TAIL = new OutputRing(TAIL_LINES);

    private static volatile PrintStream originalOut;
    private static volatile PrintStream originalErr;
    private static volatile PrintStream teeOut;
    private static volatile PrintStream teeErr;
    private static volatile LineListener lineListener;

    public interface LineListener {
        void onLine(String line);
    }

    private JliOutputCapture() { }

    /** Installs or clears the live log listener for the current isolated game session. */
    public static void setLineListener(LineListener listener) {
        lineListener = listener;
    }

    private static void notifyLine(String value) {
        LineListener listener = lineListener;
        if (listener == null || value == null) return;
        try { listener.onLine(value); }
        catch (RuntimeException ignored) { }
    }

    /** Starts capture; a second start while active is ignored (one launch per process). */
    public static synchronized void start(File logFile) throws IOException {
        if (teeOut != null) return;
        if (logFile == null) throw new IOException("Arquivo de log de execução é obrigatório.");
        File canonical = logFile.getCanonicalFile();
        File parent = canonical.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Não foi possível criar o diretório do log de execução.");
        }
        if (canonical.isFile() && canonical.length() > MAX_LOG_BYTES && !canonical.delete()) {
            throw new IOException("Não foi possível redefinir o log de execução limitado.");
        }
        originalOut = System.out;
        originalErr = System.err;
        teeOut = new PrintStream(new TeeStream(originalOut, new FileOutputStream(canonical, true), LAST_TAIL),
                true, "UTF-8");
        teeErr = new PrintStream(new TeeStream(originalErr, new FileOutputStream(canonical, true), LAST_TAIL),
                true, "UTF-8");
        System.setOut(teeOut);
        System.setErr(teeErr);
    }

    /** Restores the original streams; idempotent. */
    public static synchronized void stop() {
        // Flush pending partial lines while the live listener is still connected.
        if (teeOut != null) {
            teeOut.flush();
            System.setOut(originalOut);
            teeOut = null;
            originalOut = null;
        }
        if (teeErr != null) {
            teeErr.flush();
            System.setErr(originalErr);
            teeErr = null;
            originalErr = null;
        }
        lineListener = null;
    }

    /** Last captured lines of the most recent session; never null. */
    public static List<String> lastTail() {
        return LAST_TAIL.tail();
    }

    public static void clearTail() {
        LAST_TAIL.clear();
    }

    /** Fan-out stream: keeps the upstream stream alive and appends to the log + ring. */
    static final class TeeStream extends OutputStream {
        private final OutputStream upstream;
        private final OutputStream file;
        private final OutputRing ring;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();

        TeeStream(OutputStream upstream, OutputStream file, OutputRing ring) {
            this.upstream = upstream;
            this.file = file;
            this.ring = ring;
        }

        @Override public void write(int b) throws IOException {
            record(b & 0xff);
            try {
                upstream.write(b);
            } catch (IOException upstreamFailure) {
                // An unavailable upstream (e.g. closed console) must not break the log capture.
            }
            file.write(b);
        }

        @Override public void write(byte[] buffer, int offset, int count) throws IOException {
            for (int i = offset; i < offset + count; i++) record(buffer[i] & 0xff);
            try {
                upstream.write(buffer, offset, count);
            } catch (IOException upstreamFailure) {
                // Same as above: capture continues even if the upstream stream fails.
            }
            file.write(buffer, offset, count);
        }

        @Override public void flush() throws IOException {
            flushLine();
            try {
                upstream.flush();
            } catch (IOException ignored) {
                // Upstream flush failures do not invalidate the file capture.
            }
            file.flush();
        }

        @Override public void close() throws IOException {
            flushLine();
            file.flush();
            file.close();
        }

        private void record(int value) {
            if (value == '\n') {
                flushLine();
            } else if (value != '\r') {
                line.write(value);
                if (line.size() > 16000) flushLine();
            }
        }

        private void flushLine() {
            if (line.size() > 0) {
                // Decode the complete line as UTF-8 so Portuguese text and mod names
                // are not corrupted when a multi-byte character spans write() calls.
                String value = new String(line.toByteArray(), Charset.forName("UTF-8"));
                ring.add(value);
                line.reset();
                notifyLine(value);
            }
        }
    }
}
