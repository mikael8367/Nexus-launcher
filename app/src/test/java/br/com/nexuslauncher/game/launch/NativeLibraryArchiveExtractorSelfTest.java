package br.com.nexuslauncher.game.launch;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Standalone host tests only: extracted bytes are never loaded or executed. */
public final class NativeLibraryArchiveExtractorSelfTest {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static int checks;

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("native-extractor-selftest-").toFile();
        try {
            testValidSelectiveExtraction(root);
            testDigestRequiredAndMismatch(root);
            testZipSlipRejectedAndRolledBack(root);
            testOtherUnsafePathsRejected(root);
            testSymlinkRejected(root);
            testAliasedDuplicateRejected(root);
            testExistingDestinationPreserved(root);
            testLimitsAndNoNativeEntries(root);
            System.out.println("PASS: " + checks + " native archive extractor host assertions");
        } finally { deleteTree(root); }
    }

    private static void testValidSelectiveExtraction(File root) throws Exception {
        File archive = zip(root, "valid.zip", new String[] {"META-INF/info.txt", "lib/arm64-v8a/libfixture.so"},
                new byte[][] {bytes("ignore me"), bytes("native-bytes-fixture")});
        File destination = new File(root, "valid-out");
        NativeLibraryArchiveExtractor.Result result = NativeLibraryArchiveExtractor.extract(
                archive, destination, sha256(archive));
        check(result.fileCount() == 1, "only .so content is reported");
        check(result.relativePaths().contains("lib/arm64-v8a/libfixture.so"), "nested native path preserved");
        check(Arrays.equals(bytes("native-bytes-fixture"), Files.readAllBytes(
                new File(destination, "lib/arm64-v8a/libfixture.so").toPath())), "native bytes preserved exactly");
        check(!new File(destination, "META-INF/info.txt").exists(), "non-.so archive entry is not extracted");
    }

    private static void testDigestRequiredAndMismatch(File root) throws Exception {
        File archive = zip(root, "digest.zip", new String[] {"lib.so"}, new byte[][] {bytes("x")});
        File missing = new File(root, "missing-digest-out");
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(archive, missing, null);
        }}, "missing digest rejected");
        check(!missing.exists(), "missing digest creates no output");
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(archive, new File(root, "bad-digest-out"), repeat('0', 64));
        }}, "digest mismatch rejected");
        check(noStagingDirectories(root), "digest failures clean their staging trees");
    }

    private static void testZipSlipRejectedAndRolledBack(File root) throws Exception {
        File archive = zip(root, "slip.zip", new String[] {"first.so", "../escape.so"},
                new byte[][] {bytes("first"), bytes("escape")});
        File destination = new File(root, "slip-out");
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(archive, destination, sha256(archive));
        }}, "ZIP traversal rejected");
        check(!destination.exists(), "failed extraction is not promoted");
        check(!new File(root.getParentFile(), "escape.so").exists(), "no traversal output created");
        check(noStagingDirectories(root), "failed extraction staging is rolled back");
    }

    private static void testOtherUnsafePathsRejected(File root) throws Exception {
        String[] unsafe = new String[] {"/absolute.so", "C:/drive.so", "..\\\\windows.so", "lib/./dot.so"};
        for (int i = 0; i < unsafe.length; i++) {
            final File archive = zip(root, "unsafe-" + i + ".zip", new String[] {unsafe[i]},
                    new byte[][] {bytes("x")});
            final File destination = new File(root, "unsafe-out-" + i);
            fails(new Attempt() { public void run() throws Exception {
                NativeLibraryArchiveExtractor.extract(archive, destination, sha256(archive));
            }}, "unsafe path rejected: " + unsafe[i]);
            check(!destination.exists(), "unsafe path has no committed destination");
        }
        check(noStagingDirectories(root), "unsafe path staging rolled back");
    }

    private static void testSymlinkRejected(File root) throws Exception {
        File archive = zip(root, "symlink.zip", new String[] {"liblink.so"}, new byte[][] {bytes("target")});
        markCentralEntryAsUnixSymlink(archive, "liblink.so");
        File destination = new File(root, "symlink-out");
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(archive, destination, sha256(archive));
        }}, "Unix symlink metadata rejected");
        check(!destination.exists(), "symlink archive does not commit");
    }

    private static void testAliasedDuplicateRejected(File root) throws Exception {
        File archive = zip(root, "alias.zip", new String[] {"same.so", "same.so/"},
                new byte[][] {bytes("file"), new byte[0]});
        File destination = new File(root, "alias-out");
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(archive, destination, sha256(archive));
        }}, "file/directory alias rejected");
        check(!destination.exists(), "aliased paths do not commit");
    }

    private static void testExistingDestinationPreserved(File root) throws Exception {
        File archive = zip(root, "existing.zip", new String[] {"lib.so"}, new byte[][] {bytes("new")});
        File destination = new File(root, "existing-out");
        check(destination.mkdir(), "prepare pre-existing destination");
        File sentinel = new File(destination, "keep.txt");
        Files.write(sentinel.toPath(), bytes("keep"));
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(archive, destination, sha256(archive));
        }}, "existing destination rejected");
        check(Arrays.equals(bytes("keep"), Files.readAllBytes(sentinel.toPath())), "existing artifact preserved");
    }

    private static void testLimitsAndNoNativeEntries(File root) throws Exception {
        File archive = zip(root, "large.zip", new String[] {"lib.so"}, new byte[][] {bytes("123456")});
        NativeLibraryArchiveExtractor.Limits limits = new NativeLibraryArchiveExtractor.Limits(
                1024 * 1024, 4, 16, 8);
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(archive, new File(root, "large-out"), sha256(archive), limits);
        }}, "entry output limit enforced");
        File onlyText = zip(root, "text-only.zip", new String[] {"readme.txt"}, new byte[][] {bytes("text")});
        fails(new Attempt() { public void run() throws Exception {
            NativeLibraryArchiveExtractor.extract(onlyText, new File(root, "text-out"), sha256(onlyText));
        }}, "archive without regular .so rejected");
        check(noStagingDirectories(root), "limit and empty-selection failures clean staging");
    }

    private static File zip(File root, String filename, String[] names, byte[][] contents) throws Exception {
        File file = new File(root, filename);
        ZipOutputStream output = new ZipOutputStream(new FileOutputStream(file));
        try {
            for (int i = 0; i < names.length; i++) {
                output.putNextEntry(new ZipEntry(names[i]));
                output.write(contents[i]);
                output.closeEntry();
            }
        } finally { output.close(); }
        return file;
    }

    private static void markCentralEntryAsUnixSymlink(File archive, String wanted) throws Exception {
        byte[] data = Files.readAllBytes(archive.toPath());
        boolean marked = false;
        for (int i = 0; i + 46 <= data.length; i++) {
            if (u32(data, i) != 0x02014b50L) continue;
            int nameLength = u16(data, i + 28);
            int extraLength = u16(data, i + 30);
            int commentLength = u16(data, i + 32);
            if (i + 46 + nameLength + extraLength + commentLength > data.length) continue;
            String name = new String(data, i + 46, nameLength, UTF8);
            if (wanted.equals(name)) {
                data[i + 5] = 3; // made-by host = Unix
                int mode = (0120000 | 0777) << 16;
                put32(data, i + 38, mode & 0xffffffffL);
                marked = true;
                break;
            }
        }
        check(marked, "fixture central record found");
        Files.write(archive.toPath(), data);
    }

    private static boolean noStagingDirectories(File root) {
        File[] children = root.listFiles();
        if (children == null) return false;
        for (File child : children) if (child.getName().startsWith(".native-so-stage-")) return false;
        return true;
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] data = Files.readAllBytes(file.toPath());
        byte[] hash = digest.digest(data);
        StringBuilder out = new StringBuilder();
        for (byte value : hash) out.append(String.format("%02x", value & 0xff));
        return out.toString();
    }

    private static int u16(byte[] bytes, int index) {
        return (bytes[index] & 0xff) | ((bytes[index + 1] & 0xff) << 8);
    }

    private static long u32(byte[] bytes, int index) {
        return u16(bytes, index) | ((long) u16(bytes, index + 2) << 16);
    }

    private static void put32(byte[] bytes, int index, long value) {
        bytes[index] = (byte) value;
        bytes[index + 1] = (byte) (value >>> 8);
        bytes[index + 2] = (byte) (value >>> 16);
        bytes[index + 3] = (byte) (value >>> 24);
    }

    private static byte[] bytes(String value) { return value.getBytes(UTF8); }
    private static String repeat(char c, int length) {
        char[] chars = new char[length];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static void fails(Attempt attempt, String message) throws Exception {
        boolean failed = false;
        try { attempt.run(); } catch (IOException expected) { failed = true; }
        check(failed, message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static void deleteTree(File root) throws IOException {
        if (!root.exists()) return;
        File[] children = root.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        Files.deleteIfExists(root.toPath());
    }

    private interface Attempt { void run() throws Exception; }
}
