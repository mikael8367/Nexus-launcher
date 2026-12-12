package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Host tests for native archive cache installation; no library is ever loaded. */
public final class NativeLibraryArchiveSetInstallerSelfTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        testMultipleArchivesAndCacheReuse();
        testConflictingBasenameRejected();
        testWrongArchitectureRejected();
        testTamperedCacheRejectedAndPreserved();
        System.out.println("NativeLibraryArchiveSetInstallerSelfTest: " + checks + " checks passed.");
    }

    private static void testMultipleArchivesAndCacheReuse() throws Exception {
        File root = Files.createTempDirectory("native-set-success-").toFile();
        try {
            File one = archive(root, "one.jar", "lib/arm64-v8a/libfirst.so", elf(1));
            File two = archive(root, "two.jar", "lib/arm64-v8a/libsecond.so", elf(2));
            NativeLibraryArchiveSetInstaller.Result first = NativeLibraryArchiveSetInstaller.install(
                    Arrays.asList(one, two), root);
            check(first.files.size() == 2, "all native libraries extracted");
            check(first.files.get(0).isFile() && first.files.get(1).isFile(), "extracted paths exist");
            NativeLibraryArchiveSetInstaller.Result second = NativeLibraryArchiveSetInstaller.install(
                    Arrays.asList(one, two), root);
            check(first.files.equals(second.files), "content-addressed archives reuse verified cache");
        } finally { delete(root); }
    }

    private static void testConflictingBasenameRejected() throws Exception {
        File root = Files.createTempDirectory("native-set-conflict-").toFile();
        try {
            File one = archive(root, "one.jar", "first/libsame.so", elf(1));
            File two = archive(root, "two.jar", "second/libsame.so", elf(2));
            expectFailure(() -> NativeLibraryArchiveSetInstaller.install(
                    Arrays.asList(one, two), root), "conflicting same-name native libraries rejected");
        } finally { delete(root); }
    }

    private static void testWrongArchitectureRejected() throws Exception {
        File root = Files.createTempDirectory("native-set-x86-").toFile();
        try {
            byte[] x86 = elf(3); x86[18] = 62; x86[19] = 0;
            File archive = archive(root, "x86.jar", "libdesktop.so", x86);
            expectFailure(() -> NativeLibraryArchiveSetInstaller.install(
                    Collections.singletonList(archive), root), "x86_64 library rejected on ARM64");
        } finally { delete(root); }
    }

    private static void testTamperedCacheRejectedAndPreserved() throws Exception {
        File root = Files.createTempDirectory("native-set-tamper-").toFile();
        try {
            File source = archive(root, "source.jar", "libsafe.so", elf(4));
            NativeLibraryArchiveSetInstaller.Result installed = NativeLibraryArchiveSetInstaller.install(
                    Collections.singletonList(source), root);
            File library = installed.files.get(0);
            byte[] tampered = elf(5);
            Files.write(library.toPath(), tampered);
            expectFailure(() -> NativeLibraryArchiveSetInstaller.install(
                    Collections.singletonList(source), root), "tampered cache rejected");
            check(Arrays.equals(tampered, Files.readAllBytes(library.toPath())),
                    "existing tampered cache is preserved and not overwritten");
        } finally { delete(root); }
    }

    private static File archive(File root, String name, String entry, byte[] contents) throws IOException {
        File file = new File(root, name);
        ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file));
        try {
            String[] parts = entry.split("/");
            StringBuilder directory = new StringBuilder();
            for (int i = 0; i < parts.length - 1; i++) {
                directory.append(parts[i]).append('/');
                zip.putNextEntry(new ZipEntry(directory.toString()));
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry(entry)); zip.write(contents); zip.closeEntry();
        } finally { zip.close(); }
        return file;
    }

    private static byte[] elf(int marker) {
        byte[] h = new byte[128];
        h[0] = 0x7f; h[1] = 'E'; h[2] = 'L'; h[3] = 'F';
        h[4] = 2; h[5] = 1; h[6] = 1;
        h[16] = 3; h[17] = 0; h[18] = (byte) 0xb7; h[19] = 0;
        h[20] = 1; h[21] = 0; h[24] = (byte) marker;
        return h;
    }

    private static void expectFailure(Action action, String message) throws Exception {
        try { action.run(); } catch (IOException expected) { checks++; return; }
        throw new AssertionError(message);
    }
    private static void check(boolean okay, String message) {
        checks++; if (!okay) throw new AssertionError(message);
    }
    private static void delete(File file) throws IOException {
        if (!file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        if (!file.delete()) throw new IOException("Could not clean test file " + file);
    }
    private interface Action { void run() throws Exception; }
}
