package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZOutputStream;

/** Host-only TAR parser/staging tests; never load or execute extracted files. */
public final class MojoTarRuntimeStagerSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--tar-only".equals(args[0])) {
            testValidPairAndOverlayDirectories();
            testSafeFileSymlinkCopies();
            testDeferredSymlinkTargetsAndOrdering();
            testSymlinkTypeConflictsAndQuota();
            testTraversalAndAbsolutePath();
            testLinksAndUnknownTypes();
            testDuplicatesAndConflicts();
            testCorruptAndTruncatedTar();
            testSizeAndTrailingDataLimits();
            testStreamLimitIncludesWorstCasePadding();
            System.out.println("MojoTarRuntimeStagerSelfTest (TAR-only): " + checks + " checks passed.");
            return;
        }
        testValidPairAndOverlayDirectories();
        testSafeFileSymlinkCopies();
        testDeferredSymlinkTargetsAndOrdering();
        testSymlinkTypeConflictsAndQuota();
        testValidXzPair();
        testXzFailureAndBounds();
        testTraversalAndAbsolutePath();
        testLinksAndUnknownTypes();
        testDuplicatesAndConflicts();
        testCorruptAndTruncatedTar();
        testSizeAndTrailingDataLimits();
        testStreamLimitIncludesWorstCasePadding();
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

    private static void testValidXzPair() throws Exception {
        File parent = temp("xz-good");
        TrackingInputStream universal = new TrackingInputStream(xz(tar(
                entry("release", '0', bytes("xz metadata")))));
        TrackingInputStream arm64 = new TrackingInputStream(xz(tar(
                entry("bin/java", '0', bytes("not executed")))));
        try {
            MojoTarRuntimeStager.StagedPair staged = MojoXzRuntimeStager.stageXzTarPair(
                    universal, arm64, parent);
            check(!staged.installable, "XZ stage remains explicitly non-installable");
            check(read(new File(staged.directory, "release")).equals("xz metadata"),
                    "universal XZ payload reaches TAR stager");
            check(read(new File(staged.directory, "bin/java")).equals("not executed"),
                    "ARM64 XZ payload reaches TAR stager");
            check(!new File(staged.directory, "bin/java").canExecute(),
                    "XZ staged files are not made executable");
            check(!universal.closed && !arm64.closed, "caller-owned XZ streams stay open");
            deleteTree(staged.directory);
            check(isEmpty(parent), "successful XZ stage stays isolated");
        } finally { deleteTree(parent); }
    }

    private static void testXzFailureAndBounds() throws Exception {
        byte[] valid = xz(tar(entry("file", '0', bytes("fixture"))));
        byte[] empty = xz(emptyTar());
        byte[] truncated = java.util.Arrays.copyOf(valid, valid.length - 4);
        expectXzFailure(truncated, empty, new MojoXzRuntimeStager.Limits(
                MojoXzRuntimeStager.MAX_XZ_MEMORY_KIB,
                MojoXzRuntimeStager.MAX_COMPRESSED_BYTES,
                MojoXzRuntimeStager.MAX_DECOMPRESSED_TAR_BYTES), "truncated XZ rejected");
        byte[] corrupt = valid.clone();
        corrupt[corrupt.length - 1] ^= 1;
        expectXzFailure(corrupt, empty, new MojoXzRuntimeStager.Limits(
                MojoXzRuntimeStager.MAX_XZ_MEMORY_KIB,
                MojoXzRuntimeStager.MAX_COMPRESSED_BYTES,
                MojoXzRuntimeStager.MAX_DECOMPRESSED_TAR_BYTES), "corrupt XZ footer rejected");
        expectXzFailure(xz(tar(entry("../escape", '0', bytes("x")))), empty,
                new MojoXzRuntimeStager.Limits(MojoXzRuntimeStager.MAX_XZ_MEMORY_KIB,
                        MojoXzRuntimeStager.MAX_COMPRESSED_BYTES,
                        MojoXzRuntimeStager.MAX_DECOMPRESSED_TAR_BYTES),
                "decoded TAR traversal rejected");
        expectXzFailure(valid, empty, new MojoXzRuntimeStager.Limits(
                MojoXzRuntimeStager.MAX_XZ_MEMORY_KIB, 1,
                MojoXzRuntimeStager.MAX_DECOMPRESSED_TAR_BYTES), "compressed byte limit enforced");
        expectXzFailure(valid, empty, new MojoXzRuntimeStager.Limits(
                MojoXzRuntimeStager.MAX_XZ_MEMORY_KIB,
                MojoXzRuntimeStager.MAX_COMPRESSED_BYTES, 100), "decompressed byte limit enforced");

        LZMA2Options largeDictionary = new LZMA2Options(0);
        largeDictionary.setDictSize(8 * 1024 * 1024);
        byte[] highMemory = xz(tar(entry("file", '0', bytes("fixture"))), largeDictionary);
        expectXzFailure(highMemory, empty, new MojoXzRuntimeStager.Limits(1024,
                MojoXzRuntimeStager.MAX_COMPRESSED_BYTES,
                MojoXzRuntimeStager.MAX_DECOMPRESSED_TAR_BYTES), "XZ dictionary memory limit enforced");

        try {
            new MojoXzRuntimeStager.Limits(MojoXzRuntimeStager.MAX_XZ_MEMORY_KIB + 1,
                    MojoXzRuntimeStager.MAX_COMPRESSED_BYTES,
                    MojoXzRuntimeStager.MAX_DECOMPRESSED_TAR_BYTES);
            throw new AssertionError("limits above production ceilings must be rejected");
        } catch (IllegalArgumentException expected) { checks++; }
    }

    private static void expectXzFailure(byte[] universal, byte[] arm64,
            MojoXzRuntimeStager.Limits limits, String message) throws Exception {
        File parent = temp("xz-reject");
        TrackingInputStream first = new TrackingInputStream(universal);
        TrackingInputStream second = new TrackingInputStream(arm64);
        try {
            try {
                MojoXzRuntimeStager.stageXzTarPair(first, second, parent, limits);
                throw new AssertionError(message);
            } catch (IOException expected) {
                checks++;
                check(isEmpty(parent), "failed XZ stage is cleaned");
                check(!first.closed && !second.closed, "failed XZ decode preserves source ownership");
            }
        } finally { deleteTree(parent); }
    }

    private static void testTraversalAndAbsolutePath() throws Exception {
        expectFailure(tar(entry("../escape", '0', bytes("x"))), emptyTar(), "parent traversal rejected");
        expectFailure(tar(entry("/absolute", '0', bytes("x"))), emptyTar(), "absolute path rejected");
        expectFailure(tar(entry("C:/drive", '0', bytes("x"))), emptyTar(), "drive path rejected");
        expectFailure(tar(entry("safe/./ambiguous", '0', bytes("x"))), emptyTar(), "dot component rejected");
    }

    private static void testLinksAndUnknownTypes() throws Exception {
        expectFailure(tar(entry("hard", '1', new byte[0])), emptyTar(), "hard link rejected");
        expectFailure(tar(entry("device", '3', new byte[0])), emptyTar(), "device entry rejected");
        expectFailure(tar(entry("pax", 'x', bytes("extension"))), emptyTar(), "PAX extension rejected");
    }


    private static void testSafeFileSymlinkCopies() throws Exception {
        File parent = temp("links-good");
        try {
            byte[] archive = tarRaw(
                    rawEntry("LICENSE", '0', bytes("license!").length, bytes("license!")),
                    rawLinkEntry("licenses/NOTICE", "../LICENSE"),
                    rawLinkEntry("licenses/NOTICE-copy", "NOTICE"));
            MojoTarRuntimeStager.StagedPair staged = stage(archive, emptyTar(), parent);
            File original = new File(staged.directory, "LICENSE");
            File first = new File(staged.directory, "licenses/NOTICE");
            File chained = new File(staged.directory, "licenses/NOTICE-copy");
            check(read(first).equals("license!"), "relative file link materialized from an earlier target");
            check(read(chained).equals("license!"), "link chain is materialized without native symlinks");
            check(first.isFile() && first.getCanonicalFile().equals(first.getAbsoluteFile()),
                    "materialized link is an ordinary in-stage file");
            check(!first.getCanonicalFile().equals(original.getCanonicalFile()), "link materialization is a distinct copy");
            check(!first.canExecute(), "link copies are not marked executable");
            try (java.io.FileOutputStream changedCopy = new java.io.FileOutputStream(first)) {
                changedCopy.write(bytes("changed"));
            }
            check(read(original).equals("license!"), "materialized copy does not alias its source");
            deleteTree(staged.directory);
            check(isEmpty(parent), "successful copied-link stage remains isolated");
        } finally { deleteTree(parent); }

        File crossParent = temp("links-cross");
        try {
            MojoTarRuntimeStager.StagedPair staged = stage(
                    tar(entry("LICENSE", '0', bytes("universal"))),
                    tarRaw(rawLinkEntry("arm-license", "LICENSE")), crossParent);
            check(read(new File(staged.directory, "arm-license")).equals("universal"),
                    "ARM64 link may copy an earlier universal-payload file");
        } finally { deleteTree(crossParent); }
    }

    private static void testDeferredSymlinkTargetsAndOrdering() throws Exception {
        File parent = temp("links-forward-same-archive");
        try {
            MojoTarRuntimeStager.StagedPair staged = stage(
                    tarRaw(rawLinkEntry("alias", "target"),
                            rawEntry("target", '0', 1, bytes("x"))), emptyTar(), parent);
            check(read(new File(staged.directory, "alias")).equals("x"),
                    "forward link target later in the same TAR is materialized safely");
            check(new File(staged.directory, "alias").getCanonicalFile()
                    .equals(new File(staged.directory, "alias").getAbsoluteFile()),
                    "forward link becomes a regular file, not a filesystem symlink");
            deleteTree(staged.directory);
            check(isEmpty(parent), "forward-link staging leaves no extra files");
        } finally { deleteTree(parent); }

        File crossArchive = temp("links-forward-cross-archive");
        try {
            MojoTarRuntimeStager.StagedPair staged = stage(
                    tarRaw(rawLinkEntry("alias", "target")),
                    tar(entry("target", '0', bytes("second archive"))), crossArchive);
            check(read(new File(staged.directory, "alias")).equals("second archive"),
                    "universal TAR link can resolve to a later ARM64 TAR file");
        } finally { deleteTree(crossArchive); }

        File chainParent = temp("links-forward-chain");
        try {
            MojoTarRuntimeStager.StagedPair staged = stage(
                    tarRaw(rawLinkEntry("first", "second"), rawLinkEntry("second", "actual"),
                            rawEntry("actual", '0', 7, bytes("payload"))), emptyTar(), chainParent);
            check(read(new File(staged.directory, "first")).equals("payload")
                    && read(new File(staged.directory, "second")).equals("payload"),
                    "forward link chains resolve iteratively to their regular target");
        } finally { deleteTree(chainParent); }

        expectFailure(tarRaw(rawLinkEntry("self", "self")), emptyTar(), "self-cycle rejected");
        expectFailure(tarRaw(rawLinkEntry("a", "b"), rawLinkEntry("b", "a")),
                emptyTar(), "multi-link cycle rejected");
        expectFailure(tarRaw(rawLinkEntry("inside/alias", "../../escape")),
                emptyTar(), "link traversal outside stage rejected");
        expectFailure(tarRaw(rawLinkEntry("alias", "/absolute")), emptyTar(), "absolute link target rejected");
        expectFailure(tarRaw(rawLinkEntry("alias", "C:/drive")), emptyTar(), "drive-style link target rejected");
        expectFailure(tarRaw(rawLinkEntry("alias", "dir/")), emptyTar(), "directory-shaped target rejected");
        expectFailure(tarRaw(rawLinkEntry("alias", "missing")), emptyTar(), "dangling target rejected");
    }

    private static void testSymlinkTypeConflictsAndQuota() throws Exception {
        expectFailure(tarRaw(rawEntry("directory/", '5', 0, new byte[0]),
                rawLinkEntry("alias", "directory")), emptyTar(), "link to an explicit directory rejected");
        expectFailure(tar(entry("same", '0', bytes("file"))),
                tarRaw(rawLinkEntry("same", "same")), "cross-archive file/link collision rejected");
        expectFailure(tarRaw(rawEntry("bad-size", '2', 1, bytes("x"), "target")),
                emptyTar(), "link with nonzero payload size rejected");
        expectFailure(tarRaw(rawEntry("target", '0', 1, bytes("x")), rawLinkEntry("directory", "target"),
                rawEntry("directory/child", '0', 1, bytes("x"))), emptyTar(),
                "no archive member can be created through a materialized file link");
        expectFailure(tarRaw(rawEntry("base", '0', 1, bytes("x")), rawLinkEntry("duplicate", "base"),
                rawLinkEntry("duplicate", "base")), emptyTar(), "duplicate symlink path rejected");

        ByteArrayOutputStream many = new ByteArrayOutputStream();
        many.write(rawEntry("base", '0', 1, bytes("x")));
        for (int i = 0; i <= MojoTarRuntimeStager.MAX_FILE_SYMLINKS; i++) {
            many.write(rawLinkEntry("copy" + i, "base"));
        }
        many.write(new byte[1024]);
        expectFailure(many.toByteArray(), emptyTar(), "symlink-copy count quota enforced");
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

    private static void testStreamLimitIncludesWorstCasePadding() {
        long framing = ((long) MojoTarRuntimeStager.MAX_ENTRIES * (512L + 511L)) + 1024L;
        long expectedTarLimit = MojoTarRuntimeStager.MAX_EXPANDED_BYTES + framing;
        check(MojoTarRuntimeStager.MAX_TAR_STREAM_BYTES >= expectedTarLimit
                        && MojoTarRuntimeStager.MAX_TAR_STREAM_BYTES <= expectedTarLimit + MojoTarRuntimeStager.MAX_ENTRIES,
                "TAR stream limit covers framing with at most one rounding byte per entry");
        check(MojoXzRuntimeStager.MAX_DECOMPRESSED_TAR_BYTES == MojoTarRuntimeStager.MAX_TAR_STREAM_BYTES,
                "XZ decoded-byte limit matches the bounded TAR envelope");
        check(MojoXzRuntimeStager.MAX_COMPRESSED_BYTES >= expectedTarLimit,
                "XZ compressed-byte cap does not undercut the maximum valid TAR envelope");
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

    private static byte[] xz(byte[] input) throws IOException {
        return xz(input, new LZMA2Options(0));
    }

    private static byte[] xz(byte[] input, LZMA2Options options) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XZOutputStream encoder = new XZOutputStream(out, options)) {
            encoder.write(input);
        }
        return out.toByteArray();
    }

    private static byte[] emptyTar() throws IOException { return tar(); }

    private static byte[] tar(Entry... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Entry item : entries) out.write(rawEntry(item.name, item.type, item.data.length, item.data));
        out.write(new byte[1024]);
        return out.toByteArray();
    }

    private static byte[] rawLinkEntry(String name, String target) throws IOException {
        byte[] header = rawEntry(name, '2', 0, new byte[0]);
        put(header, 157, 100, target);
        for (int i = 148; i < 156; i++) header[i] = (byte) ' ';
        long checksum = 0;
        for (byte value : header) checksum += value & 255;
        put(header, 148, 8, octal(checksum, 6) + "\0 ");
        return header;
    }

    private static byte[] tarRaw(byte[]... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] raw : entries) out.write(raw);
        out.write(new byte[1024]);
        return out.toByteArray();
    }

    private static byte[] rawEntry(String name, char type, long size, byte[] data) throws IOException {
        return rawEntry(name, type, size, data, "");
    }

    private static byte[] rawEntry(String name, char type, long size, byte[] data, String linkName)
            throws IOException {
        byte[] header = new byte[512];
        put(header, 0, 100, name);
        put(header, 100, 8, "0000644\0");
        put(header, 108, 8, "0000000\0");
        put(header, 116, 8, "0000000\0");
        put(header, 124, 12, octal(size, 11) + "\0");
        put(header, 136, 12, "00000000000\0");
        for (int i = 148; i < 156; i++) header[i] = (byte) ' ';
        header[156] = (byte) type;
        if (linkName.length() != 0) put(header, 157, 100, linkName);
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

    private static final class TrackingInputStream extends ByteArrayInputStream {
        boolean closed;
        TrackingInputStream(byte[] bytes) { super(bytes); }
        @Override public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    private static final class Entry {
        final String name; final char type; final byte[] data;
        Entry(String name, char type, byte[] data) { this.name = name; this.type = type; this.data = data; }
    }
}
