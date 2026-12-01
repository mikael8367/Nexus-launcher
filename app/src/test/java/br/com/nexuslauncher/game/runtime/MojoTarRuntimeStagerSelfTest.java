package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Host-only TAR parser/staging tests; never load or execute extracted files. */
public final class MojoTarRuntimeStagerSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testValidPairAndOverlayDirectories();
        testTraversalAndAbsolutePath();
        testLinksAndUnknownTypes();
        testDuplicatesAndConflicts();
        testCorruptAndTruncatedTar();
        testSizeAndTrailingDataLimits();
        testXzIsNotMistakenForTar();
        System.out.println("MojoTarRuntimeStagerSelfTest: " + checks + " checks passed.");
    }

    private static void testValidPairAndOverlayDirectories() throws Exception {
        File parent = temp("good");
        try {
            byte[] universal = tar(entry("./", '5', new byte[0]),
                    entry("lib/", '5', new byte[0]), entry("release", '0', bytes("metadata")));
            byte[] arm64 = tar(entry("./", '5', new byte[0]), entry("./lib/", '5', new byte[0]),
                    entry("./bin/java", '0', bytes("not executed")));
            MojoTarRuntimeStager.StagedPair staged = stage(universal, arm64, parent);
            check(!staged.installable, "result is explicitly non-installable");
            check(read(new File(staged.directory, "release")).equals("metadata"), "universal file staged");
            check(read(new File(staged.directory, "bin/java")).equals("not executed"), "ARM64 payload staged");
            check(new File(staged.directory, "lib").isDirectory(), "shared overlay directory accepted");
            check(!new File(staged.directory, "bin/java").canExecute(), "staged files are not made executable");
            deleteTree(staged.directory);
            check(isEmpty(parent), "only isolated stage was created under parent");
        } finally { deleteTree(parent); }
    }

    private static void testTraversalAndAbsolutePath() throws Exception {
        expectFailure(tar(entry("../escape", '0', bytes("x"))), emptyTar(), "parent traversal rejected");
        expectFailure(tar(entry("/absolute", '0', bytes("x"))), emptyTar(), "absolute path rejected");
        expectFailure(tar(entry("C:/drive", '0', bytes("x"))), emptyTar(), "drive path rejected");
        expectFailure(tar(entry("safe/./ambiguous", '0', bytes("x"))), emptyTar(), "dot component rejected");
    }

    private static void testLinksAndUnknownTypes() throws Exception {
        expectFailure(tar(entry("link", '2', new byte[0])), emptyTar(), "symbolic link rejected");
        expectFailure(tar(entry("hard", '1', new byte[0])), emptyTar(), "hard link rejected");
        expectFailure(tar(entry("device", '3', new byte[0])), emptyTar(), "device entry rejected");
        expectFailure(tar(entry("pax", 'x', bytes("extension"))), emptyTar(), "PAX extension rejected");
    }

    private static void testDuplicatesAndConflicts() throws Exception {
        expectFailure(tar(entry("same", '0', bytes("a")), entry("same", '0', bytes("b"))),
                emptyTar(), "duplicate path within one archive rejected");
        expectFailure(tar(entry("shared", '0', bytes("universal"))),
                tar(entry("shared", '0', bytes("arm64"))), "file collision across archives rejected");
        expectFailure(tar(entry("collision", '0', bytes("file"))),
                tar(entry("collision/child", '0', bytes("child"))), "file/directory conflict rejected");
    }

    private static void testCorruptAndTruncatedTar() throws Exception {
        byte[] badChecksum = tar(entry("file", '0', bytes("payload")), entry("", '5', new byte[0]));
        badChecksum[0] ^= 1;
        expectFailure(badChecksum, emptyTar(), "invalid header checksum rejected");
        byte[] truncated = tar(entry("file", '0', bytes("payload")));
        truncated = java.util.Arrays.copyOf(truncated, 600);
        expectFailure(truncated, emptyTar(), "truncated TAR rejected");
        byte[] oneZeroEnd = java.util.Arrays.copyOf(tar(), 512);
        expectFailure(oneZeroEnd, emptyTar(), "single end block rejected");
    }

    private static void testSizeAndTrailingDataLimits() throws Exception {
        byte[] tooLarge = rawEntry("oversized", '0', MojoTarRuntimeStager.MAX_FILE_BYTES + 1L, new byte[0]);
        expectFailure(concat(tooLarge, new byte[1024]), emptyTar(), "oversized entry refused before payload read");
        byte[] trailing = concat(emptyTar(), new byte[] {1});
        expectFailure(trailing, emptyTar(), "trailing bytes rejected");
    }

    private static void testXzIsNotMistakenForTar() throws Exception {
        byte[] xzMagic = new byte[] {(byte) 0xfd, 0x37, 0x7a, 0x58, 0x5a, 0x00, 0x00, 0x00};
        expectFailure(xzMagic, emptyTar(), "TAR.XZ bytes refused without a bounded XZ decoder");
    }

    private static MojoTarRuntimeStager.StagedPair stage(byte[] universal, byte[] arm64, File parent)
            throws IOException {
        return MojoTarRuntimeStager.stageUncompressedTarPair(new ByteArrayInputStream(universal),
                new ByteArrayInputStream(arm64), parent);
    }

    private static void expectFailure(byte[] universal, byte[] arm64, String message) throws Exception {
        File parent = temp("reject");
        try {
            try {
                MojoTarRuntimeStager.stageUncompressedTarPair(new ByteArrayInputStream(universal),
                        new ByteArrayInputStream(arm64), parent);
                throw new AssertionError(message);
            } catch (IOException expected) {
                checks++;
                check(isEmpty(parent), "failed stage is cleaned without touching parent contents");
            }
        } finally { deleteTree(parent); }
    }

    private static byte[] emptyTar() throws IOException { return tar(); }

    private static byte[] tar(Entry... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Entry item : entries) out.write(rawEntry(item.name, item.type, item.data.length, item.data));
        out.write(new byte[1024]);
        return out.toByteArray();
    }

    private static byte[] rawEntry(String name, char type, long size, byte[] data) throws IOException {
        byte[] header = new byte[512];
        put(header, 0, 100, name);
        put(header, 100, 8, "0000644\0");
        put(header, 108, 8, "0000000\0");
        put(header, 116, 8, "0000000\0");
        put(header, 124, 12, octal(size, 11) + "\0");
        put(header, 136, 12, "00000000000\0");
        for (int i = 148; i < 156; i++) header[i] = (byte) ' ';
        header[156] = (byte) type;
        put(header, 257, 6, "ustar ");
        put(header, 263, 2, " \0");
        long checksum = 0;
        for (byte value : header) checksum += value & 255;
        put(header, 148, 8, octal(checksum, 6) + "\0 ");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(header);
        if (data.length > 0) out.write(data);
        int padding = (int) ((512 - (data.length % 512)) % 512);
        if (padding > 0) out.write(new byte[padding]);
        return out.toByteArray();
    }

    private static String octal(long value, int width) throws IOException {
        String digits = Long.toOctalString(value);
        if (digits.length() > width) throw new IOException("test fixture field too large");
        StringBuilder out = new StringBuilder();
        for (int i = digits.length(); i < width; i++) out.append('0');
        return out.append(digits).toString();
    }

    private static void put(byte[] target, int offset, int length, String text) throws IOException {
        byte[] value = text.getBytes("US-ASCII");
        if (value.length > length) throw new IOException("test fixture field too wide");
        System.arraycopy(value, 0, target, offset, value.length);
    }

    private static Entry entry(String name, char type, byte[] bytes) {
        return new Entry(name, type, bytes);
    }

    private static byte[] concat(byte[] left, byte[] right) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(left.length + right.length);
        out.write(left); out.write(right); return out.toByteArray();
    }

    private static byte[] bytes(String value) throws IOException { return value.getBytes("UTF-8"); }
    private static String read(File file) throws IOException { return new String(Files.readAllBytes(file.toPath()), "UTF-8"); }
    private static File temp(String label) throws IOException {
        File file = File.createTempFile("mojo-tar-" + label + "-", "");
        if (!file.delete() || !file.mkdir()) throw new IOException("Cannot create test directory");
        return file;
    }
    private static boolean isEmpty(File directory) {
        File[] children = directory.listFiles();
        return children != null && children.length == 0;
    }
    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    private static final class Entry {
        final String name; final char type; final byte[] data;
        Entry(String name, char type, byte[] data) { this.name = name; this.type = type; this.data = data; }
    }
}
