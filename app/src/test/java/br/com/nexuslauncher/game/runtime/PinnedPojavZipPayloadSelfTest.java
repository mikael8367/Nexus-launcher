package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Host tests for the multi-architecture ZIP payload filter used by the production installer. */
public final class PinnedPojavZipPayloadSelfTest {
    private static int assertions;

    private PinnedPojavZipPayloadSelfTest() { }

    public static void main(String[] args) throws Exception {
        testRealisticMultiarchLayoutExtractsOnlyArm64();
        testUnknownEntryRejected();
        testVersionMetadataLimitEnforced();
        testMissingArm64Rejected();
        testDirectoryEntryRejected();
        System.out.println("PinnedPojavZipPayloadSelfTest: PASS (" + assertions + " assertions)");
    }

    private static void testRealisticMultiarchLayoutExtractsOnlyArm64() throws Exception {
        File root = temp("multiarch");
        try {
            File archive = new File(root, "jre17-pojav.zip");
            byte[] universal = {1, 2, 3, 4, 5};
            byte[] arm64 = {6, 7, 8, 9};
            writeZip(archive, new String[] {
                    "version", "bin-arm.tar.xz", "universal.tar.xz", "bin-x86.tar.xz",
                    "bin-arm64.tar.xz", "bin-x86_64.tar.xz"
            }, new byte[][] {
                    "build-revision".getBytes("UTF-8"), new byte[] {10, 11}, universal,
                    new byte[] {12, 13}, arm64, new byte[] {14, 15}
            });
            File universalOut = new File(root, "selected-universal.tar.xz");
            File arm64Out = new File(root, "selected-bin-arm64.tar.xz");
            extract(archive, universalOut, arm64Out);
            check(Arrays.equals(universal, read(universalOut)),
                    "universal payload copied byte-for-byte");
            check(Arrays.equals(arm64, read(arm64Out)),
                    "ARM64 payload copied byte-for-byte");
            check(root.listFiles().length == 3,
                    "other architecture payloads and version metadata were not extracted");
        } finally { deleteTree(root); }
    }

    private static void testUnknownEntryRejected() throws Exception {
        File root = temp("unknown");
        try {
            File archive = new File(root, "unknown.zip");
            writeZip(archive, new String[] {"universal.tar.xz", "bin-arm64.tar.xz", "README.txt"},
                    new byte[][] {{1}, {2}, {3}});
            expectFailure(() -> extract(archive, new File(root, "universal"), new File(root, "arm64")),
                    "unknown extra ZIP entry must be rejected");
        } finally { deleteTree(root); }
    }

    private static void testVersionMetadataLimitEnforced() throws Exception {
        File root = temp("large-version");
        try {
            File archive = new File(root, "large-version.zip");
            byte[] largeVersion = new byte[4097];
            Arrays.fill(largeVersion, (byte) 'x');
            writeZip(archive, new String[] {"universal.tar.xz", "bin-arm64.tar.xz", "version"},
                    new byte[][] {{1}, {2}, largeVersion});
            expectFailure(() -> extract(archive, new File(root, "universal"), new File(root, "arm64")),
                    "oversized version metadata must be rejected");
        } finally { deleteTree(root); }
    }

    private static void testMissingArm64Rejected() throws Exception {
        File root = temp("missing-arm64");
        try {
            File archive = new File(root, "missing.zip");
            writeZip(archive, new String[] {"universal.tar.xz", "bin-x86_64.tar.xz"},
                    new byte[][] {{1}, {2}});
            expectFailure(() -> extract(archive, new File(root, "universal"), new File(root, "arm64")),
                    "missing ARM64 payload must be rejected");
        } finally { deleteTree(root); }
    }

    private static void testDirectoryEntryRejected() throws Exception {
        File root = temp("directory");
        try {
            File archive = new File(root, "directory.zip");
            ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive));
            try {
                zip.putNextEntry(new ZipEntry("universal.tar.xz"));
                zip.write(1);
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry("unexpected/"));
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry("bin-arm64.tar.xz"));
                zip.write(2);
                zip.closeEntry();
            } finally { zip.close(); }
            expectFailure(() -> extract(archive, new File(root, "universal"), new File(root, "arm64")),
                    "directory entries must be rejected");
        } finally { deleteTree(root); }
    }

    private static void extract(File archive, File universal, File arm64) throws Exception {
        Method method = PinnedPojavRuntimeInstaller.class.getDeclaredMethod("extractPayloads",
                File.class, File.class, File.class, int.class,
                PinnedPojavRuntimeInstaller.Cancellation.class);
        method.setAccessible(true);
        try {
            method.invoke(null, archive, universal, arm64, 17,
                    new PinnedPojavRuntimeInstaller.Cancellation() {
                        @Override public boolean isCancelled() { return false; }
                    });
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof Exception) throw (Exception) cause;
            throw error;
        }
    }

    private static void writeZip(File file, String[] names, byte[][] contents) throws IOException {
        ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file));
        try {
            for (int i = 0; i < names.length; i++) {
                zip.putNextEntry(new ZipEntry(names[i]));
                zip.write(contents[i]);
                zip.closeEntry();
            }
        } finally { zip.close(); }
    }

    private static byte[] read(File file) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        java.io.FileInputStream input = new java.io.FileInputStream(file);
        try {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        } finally { input.close(); }
        return output.toByteArray();
    }

    private static File temp(String label) throws IOException {
        File root = File.createTempFile("nexus-pinned-zip-" + label + "-", ".tmp");
        if (!root.delete() || !root.mkdir()) throw new IOException("Could not create test directory.");
        return root;
    }

    private static void expectFailure(Action action, String message) throws Exception {
        try { action.run(); } catch (IOException expected) { assertions++; return; }
        throw new AssertionError(message);
    }

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private interface Action { void run() throws Exception; }
}
