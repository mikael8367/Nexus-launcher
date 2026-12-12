package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/** Host checks for stdout/stderr capture around the JLI launch. */
public final class JliOutputCaptureSelfTest {
    private JliOutputCaptureSelfTest() { }

    public static void main(String[] args) throws Exception {
        capturesAndRestores();
        liveListenerReceivesUtf8Lines();
        doubleStartIsIgnoredAndStopIsIdempotent();
        System.out.println("JliOutputCaptureSelfTest: OK");
    }

    private static void capturesAndRestores() throws Exception {
        File log = tempFile("jli-output-capture");
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        JliOutputCapture.clearTail();
        JliOutputCapture.start(log);
        try {
            System.out.println("linha de saida do jogo");
            System.err.println("linha de erro do jogo");
            System.out.flush();
            System.err.flush();
        } finally {
            JliOutputCapture.stop();
        }
        check(System.out == originalOut, "stdout restored");
        check(System.err == originalErr, "stderr restored");
        List<String> tail = JliOutputCapture.lastTail();
        check(tail.contains("linha de saida do jogo"), "stdout captured in ring");
        check(tail.contains("linha de erro do jogo"), "stderr captured in ring");
        String text = readUtf8(log);
        check(text.contains("linha de saida do jogo"), "stdout captured in file");
        check(text.contains("linha de erro do jogo"), "stderr captured in file");
        log.delete();
    }

    private static void liveListenerReceivesUtf8Lines() throws Exception {
        File log = tempFile("jli-output-live");
        final List<String> live = new ArrayList<String>();
        JliOutputCapture.setLineListener(new JliOutputCapture.LineListener() {
            @Override public void onLine(String line) { live.add(line); }
        });
        JliOutputCapture.start(log);
        try {
            System.out.println("saída de áudio e configuração");
            System.err.println("toque do jogo");
            System.out.flush();
            System.err.flush();
        } finally {
            JliOutputCapture.stop();
        }
        check(live.contains("saída de áudio e configuração"),
                "live listener preserves UTF-8 stdout");
        check(live.contains("toque do jogo"),
                "live listener receives stderr");
        check(!live.contains(null), "live listener never receives null lines");
        log.delete();
    }

    private static void doubleStartIsIgnoredAndStopIsIdempotent() throws Exception {
        File log = tempFile("jli-output-capture-2");
        JliOutputCapture.start(log);
        try {
            JliOutputCapture.start(log); // ignored: already capturing
            System.out.println("segunda sessao");
            System.out.flush();
        } finally {
            JliOutputCapture.stop();
            JliOutputCapture.stop(); // idempotent
        }
        List<String> tail = JliOutputCapture.lastTail();
        check(tail.contains("segunda sessao"), "second session captured");
        log.delete();
    }

    private static File tempFile(String prefix) throws IOException {
        File file = File.createTempFile(prefix, ".log");
        file.delete();
        return file;
    }

    private static String readUtf8(File file) throws IOException {
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            StringBuilder builder = new StringBuilder();
            int count;
            while ((count = input.read(buffer)) != -1) {
                builder.append(new String(buffer, 0, count, Charset.forName("UTF-8")));
            }
            return builder.toString();
        } finally {
            input.close();
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
