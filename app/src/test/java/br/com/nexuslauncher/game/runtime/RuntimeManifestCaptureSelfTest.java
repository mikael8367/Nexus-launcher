package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Host checks for manifest capture from a verified runtime tree. */
public final class RuntimeManifestCaptureSelfTest {
    private RuntimeManifestCaptureSelfTest() { }

    public static void main(String[] args) throws Exception {
        captureProducesParsableManifest();
        emptyTreeIsRejected();
        nonAsciiPathIsRejected();
        System.out.println("RuntimeManifestCaptureSelfTest: OK");
    }

    private static void captureProducesParsableManifest() throws Exception {
        File root = createTempDirectory();
        try {
            File bin = new File(root, "bin");
            if (!bin.isDirectory() && !bin.mkdirs()) throw new IOException("fixture");
            write(new File(bin, "java"), new byte[] {1, 2, 3});
            File lib = new File(root, "lib/server");
            if (!lib.isDirectory() && !lib.mkdirs()) throw new IOException("fixture");
            write(new File(lib, "libjvm.so"), new byte[70000]);
            write(new File(root, "release"), "JAVA_VERSION=\"1.8.0_412\"\n".getBytes("UTF-8"));
            String text = RuntimeManifestCapture.capture(root, "java8-arm64", 8);
            RuntimeDependencyManifest manifest = RuntimeDependencyManifest.parse(text);
            check("java8-arm64".equals(manifest.runtimeId), "manifest runtime id");
            check(manifest.javaMajor == 8, "manifest java major");
            check(manifest.files.size() == 3, "manifest file count");
            check(manifest.components.size() == 1
                    && RuntimeManifestCapture.COMPONENT.equals(manifest.components.get(0)),
                    "manifest component");
        } finally {
            delete(root);
        }
    }

    private static void emptyTreeIsRejected() throws Exception {
        File root = createTempDirectory();
        try {
            expectIOException(new IoAction() { @Override public void run(String dir) throws IOException {
                RuntimeManifestCapture.capture(new File(dir), "x", 8);
            } }, root.getPath(), "empty tree");
        } finally {
            delete(root);
        }
    }

    private static void nonAsciiPathIsRejected() throws Exception {
        File root = createTempDirectory();
        try {
            write(new File(root, "lib\u00e9 Gil.so"), new byte[] {9});
            expectIOException(new IoAction() { @Override public void run(String dir) throws IOException {
                RuntimeManifestCapture.capture(new File(dir), "x", 8);
            } }, root.getPath(), "non-ascii path");
        } finally {
            delete(root);
        }
    }

    private interface IoAction { void run(String directory) throws IOException; }

    private static void expectIOException(IoAction action, String directory, String label) {
        try {
            action.run(directory);
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Falhou: deveria recusar: " + label);
    }

    private static File createTempDirectory() throws IOException {
        File directory = File.createTempFile("nexus-manifest-capture", null);
        check(directory.delete(), "temp cleanup");
        check(directory.mkdirs(), "temp dir");
        return directory;
    }

    private static void write(File file, byte[] bytes) throws IOException {
        FileOutputStream output = new FileOutputStream(file);
        try { output.write(bytes); } finally { output.close(); }
    }

    private static void delete(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) delete(child);
        }
        file.delete();
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
