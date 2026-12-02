package br.com.nexuslauncher.game.launch;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Host-only extraction regression tests; extracted bytes are never executed or loaded. */
public final class NativeLibraryArchiveExtractorSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testSuccessfulTransactionalExtraction();
        testDigestAndDestinationFailures();
        testTraversalCollisionAndNoNativePayload();
        testSymlinkMetadataRejected();
        testLimitsAndCorruption();
        testDirectoryBudgets();
        testLocalHeaderDivergenceRejected();
        testOffsetsAndOverlapsRejected();
        testZip64AndMultiDiskRejected();
        testTruncationsRejected();
        testDataDescriptorAndValidExtraction();
        System.out.println("NativeLibraryArchiveExtractorSelfTest: " + checks + " checks passed.");
    }

    private static void testSuccessfulTransactionalExtraction() throws Exception {
        File root = temp("success");
        try {
            File zip = archive(root, zip(entry("META-INF/data", bytes("ignored")),
                    entry("lib/arm64-v8a/libone.so", bytes("native-bytes")), entry("libtwo.so", bytes("two"))));
            File dest = new File(root, "out");
            NativeLibraryArchiveExtractor.Result result = NativeLibraryArchiveExtractor.extract(zip, dest, sha(zip));
            check(dest.isDirectory(), "complete stage promoted to destination");
            check(result.fileCount() == 2, "only .so payloads extracted");
            check(result.relativePaths().contains("lib/arm64-v8a/libone.so"), "nested native path reported");
            check(read(new File(dest, "lib/arm64-v8a/libone.so")).equals("native-bytes"), "native bytes match");
            check(!new File(dest, ".verified-archive.zip").exists(), "verified ZIP snapshot removed");
            check(!new File(root, "libtwo.so").exists(), "files are contained by destination");
        } finally { delete(root); }
    }

    private static void testDigestAndDestinationFailures() throws Exception {
        File root = temp("digest");
        try {
            File zip = archive(root, zip(entry("lib.so", bytes("x"))));
            expectFailure(zip, new File(root, "bad"), new String(repeat('0', 64), java.nio.charset.Charset.forName("US-ASCII")), NativeLibraryArchiveExtractor.Limits.defaults(),
                    "wrong caller digest rejected");
            check(root.list().length == 1, "failed digest leaves no stage");
            File existing = new File(root, "existing"); check(existing.mkdir(), "test destination created");
            File sentinel = new File(existing, "keep.txt"); Files.write(sentinel.toPath(), bytes("keep"));
            expectFailure(zip, existing, sha(zip), NativeLibraryArchiveExtractor.Limits.defaults(),
                    "pre-existing destination rejected");
            check(read(sentinel).equals("keep"), "pre-existing destination preserved");
        } finally { delete(root); }
    }

    private static void testTraversalCollisionAndNoNativePayload() throws Exception {
        File root = temp("paths");
        try {
            rejectArchive(root, zip(entry("../escape.so", bytes("x"))), "parent traversal rejected");
            rejectArchive(root, zip(entry("/absolute.so", bytes("x"))), "absolute path rejected");
            rejectArchive(root, zip(entry("safe\\escape.so", bytes("x"))), "backslash path rejected");
            rejectArchive(root, zip(entry("same.so", bytes("a")), entry("SAME.so", bytes("b"))),
                    "case-aliased native outputs rejected");
            rejectArchive(root, zip(entry("parent.so", bytes("file")),
                    entry("PARENT.so/child.so", bytes("nested"))), "case-aliased file/directory conflict rejected");
            rejectArchive(root, zip(entry("metadata.txt", bytes("not native"))), "archive without .so rejected");
        } finally { delete(root); }
    }

    private static void testSymlinkMetadataRejected() throws Exception {
        File root = temp("symlink");
        try {
            byte[] bytes = zip(entry("lib.so", bytes("target")));
            markCentralUnixType(bytes, 0120000);
            rejectArchive(root, bytes, "Unix symlink entry rejected");
        } finally { delete(root); }
    }

    private static void testLimitsAndCorruption() throws Exception {
        File root = temp("limits");
        try {
            byte[] data = zip(entry("big.so", bytes("12345678")));
            File zip = archive(root, data);
            NativeLibraryArchiveExtractor.Limits tiny = new NativeLibraryArchiveExtractor.Limits(
                    data.length + 1L, 4, 20, 10);
            expectFailure(zip, new File(root, "limited"), sha(zip), tiny, "per-entry limit enforced");
            byte[] corrupt = data.clone(); corrupt[corrupt.length - 8] ^= 0x40;
            rejectArchive(root, corrupt, "corrupt archive/digest rejected");
            check(root.list().length == 0, "limit/corruption failures leave no archive or stage");
        } finally { delete(root); }
    }

    private static void testDirectoryBudgets() throws Exception {
        File root = temp("directory-budgets");
        try {
            StringBuilder deep = new StringBuilder();
            for (int i = 0; i < 32; i++) deep.append("d/");
            rejectArchive(root, zip(entry(deep.toString() + "lib.so", bytes(""))),
                    "output path deeper than 32 components rejected");
            Entry[] many = new Entry[67];
            for (int i = 0; i < many.length; i++) {
                StringBuilder path = new StringBuilder("root" + i + "/");
                for (int j = 0; j < 30; j++) path.append("d/");
                many[i] = entry(path.toString() + "lib.so", bytes(""));
            }
            rejectArchive(root, zip(many), "more than 2048 output directories rejected before extraction");
            check(root.list().length == 0, "directory budget failures leave no stage");
        } finally { delete(root); }
    }

    private static void testLocalHeaderDivergenceRejected() throws Exception {
        File root = temp("local-header");
        try {
            byte[] original = zipStored("lib.so", bytes("local-header-check"));
            byte[][] mutations = new byte[6][];
            for (int i = 0; i < mutations.length; i++) mutations[i] = original.clone();
            mutations[0][30] ^= 1; // local filename differs from central filename
            write16(mutations[1], 8, 8); // local method differs from STORED central method
            write16(mutations[2], 6, u16(mutations[2], 6) ^ 1); // local encryption flag differs
            write32(mutations[3], 14, u32(mutations[3], 14) ^ 1); // local CRC differs
            write32(mutations[4], 18, u32(mutations[4], 18) + 1); // local compressed size differs
            write32(mutations[5], 22, u32(mutations[5], 22) + 1); // local uncompressed size differs
            String[] labels = {"local filename mismatch rejected", "local method mismatch rejected",
                    "local flags mismatch rejected", "local CRC mismatch rejected",
                    "local compressed-size mismatch rejected", "local uncompressed-size mismatch rejected"};
            for (int i = 0; i < mutations.length; i++) rejectArchive(root, mutations[i], labels[i]);
        } finally { delete(root); }
    }

    private static void testOffsetsAndOverlapsRejected() throws Exception {
        File root = temp("offsets");
        try {
            byte[] one = zipStored("lib.so", bytes("one"));
            byte[] outside = one.clone();
            int central = centralOffsets(outside).get(0);
            write32(outside, central + 42, one.length + 1L);
            rejectArchive(root, outside, "local header offset beyond archive rejected");

            byte[] two = zipStoredEntries(new Entry[] {entry("first.so", bytes("first")),
                    entry("second.so", bytes("second"))});
            List<Integer> records = centralOffsets(two);
            byte[] overlap = two.clone();
            write32(overlap, records.get(1) + 42, u32(overlap, records.get(0) + 42));
            rejectArchive(root, overlap, "overlapping entries sharing a local header rejected");
        } finally { delete(root); }
    }

    private static void testZip64AndMultiDiskRejected() throws Exception {
        File root = temp("zip-features");
        try {
            byte[] standard = zipStored("lib.so", bytes("zip-feature"));
            byte[] zip64Sentinels = standard.clone();
            int eocd = eocdOffset(zip64Sentinels);
            write16(zip64Sentinels, eocd + 8, 0xffff);
            write16(zip64Sentinels, eocd + 10, 0xffff);
            write32(zip64Sentinels, eocd + 12, 0xffffffffL);
            write32(zip64Sentinels, eocd + 16, 0xffffffffL);
            rejectArchive(root, zip64Sentinels, "ZIP64 sentinel metadata rejected");

            byte[] multiDisk = standard.clone();
            write16(multiDisk, eocdOffset(multiDisk) + 4, 1);
            rejectArchive(root, multiDisk, "multi-disk end record rejected");

            byte[] nonzeroEntryDisk = standard.clone();
            write16(nonzeroEntryDisk, centralOffsets(nonzeroEntryDisk).get(0) + 34, 1);
            rejectArchive(root, nonzeroEntryDisk, "nonzero central-entry disk number rejected");
        } finally { delete(root); }
    }

    private static void testTruncationsRejected() throws Exception {
        File root = temp("truncated");
        try {
            byte[] complete = zip(entry("lib.so", bytes("truncation-sensitive-data")));
            int nameLength = u16(complete, 26);
            int localDataStart = 30 + nameLength + u16(complete, 28);
            int central = (int) u32(complete, eocdOffset(complete) + 16);
            int descriptor = localDataStart + (int) u32(complete, central + 20);
            int eocd = eocdOffset(complete);
            int[] cuts = {0, 1, 29, localDataStart - 1, localDataStart + 1,
                    descriptor, descriptor + 7, central + 1, eocd + 1, complete.length - 1};
            List<Integer> uniqueCuts = new ArrayList<Integer>();
            for (int cut : cuts) if (cut >= 0 && cut < complete.length && !uniqueCuts.contains(cut)) uniqueCuts.add(cut);
            for (int cut : uniqueCuts) {
                byte[] truncated = new byte[cut];
                System.arraycopy(complete, 0, truncated, 0, cut);
                rejectArchive(root, truncated, "truncated ZIP prefix rejected at byte " + cut);
            }
        } finally { delete(root); }
    }

    private static void testDataDescriptorAndValidExtraction() throws Exception {
        File root = temp("descriptor");
        try {
            byte[] payload = bytes("valid-deflated-payload-with-descriptor");
            byte[] withDescriptor = zip(entry("lib/arm64-v8a/libdescriptor.so", payload));
            check((u16(withDescriptor, 6) & 8) != 0, "fixture uses a data descriptor");
            File archive = archive(root, withDescriptor);
            File destination = new File(root, "valid-out");
            NativeLibraryArchiveExtractor.Result result = NativeLibraryArchiveExtractor.extract(
                    archive, destination, sha(archive));
            check(result.fileCount() == 1, "valid data-descriptor entry extracted");
            check(read(new File(destination, "lib/arm64-v8a/libdescriptor.so")).equals(
                    new String(payload, java.nio.charset.Charset.forName("UTF-8"))),
                    "valid descriptor payload matches");
            delete(destination);
            check(archive.delete(), "descriptor fixture removed before negative case");

            byte[] corruptDescriptor = withDescriptor.clone();
            int central = (int) u32(corruptDescriptor, eocdOffset(corruptDescriptor) + 16);
            int descriptor = 30 + u16(corruptDescriptor, 26) + u16(corruptDescriptor, 28)
                    + (int) u32(corruptDescriptor, central + 20);
            if (u32(corruptDescriptor, descriptor) == 0x08074b50L) descriptor += 4;
            corruptDescriptor[descriptor] ^= 1;
            rejectArchive(root, corruptDescriptor, "data descriptor CRC mismatch rejected");
        } finally { delete(root); }
    }

    private static byte[] zipStored(String name, byte[] value) throws IOException {
        return zipStoredEntries(new Entry[] {entry(name, value)});
    }
    private static byte[] zipStoredEntries(Entry[] entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ZipOutputStream out = new ZipOutputStream(bytes);
        for (Entry entry : entries) {
            CRC32 crc = new CRC32(); crc.update(entry.value);
            ZipEntry zipEntry = new ZipEntry(entry.name);
            zipEntry.setMethod(ZipEntry.STORED);
            zipEntry.setSize(entry.value.length);
            zipEntry.setCompressedSize(entry.value.length);
            zipEntry.setCrc(crc.getValue());
            out.putNextEntry(zipEntry); out.write(entry.value); out.closeEntry();
        }
        out.close(); return bytes.toByteArray();
    }
    private static int eocdOffset(byte[] data) throws IOException {
        for (int i = data.length - 22; i >= Math.max(0, data.length - 65557); i--)
            if (u32(data, i) == 0x06054b50L) return i;
        throw new IOException("test ZIP has no EOCD");
    }
    private static List<Integer> centralOffsets(byte[] data) throws IOException {
        int eocd = eocdOffset(data);
        int count = u16(data, eocd + 10);
        int cursor = (int) u32(data, eocd + 16);
        List<Integer> offsets = new ArrayList<Integer>();
        for (int i = 0; i < count; i++) {
            if (u32(data, cursor) != 0x02014b50L) throw new IOException("test ZIP has malformed central directory");
            offsets.add(cursor);
            cursor += 46 + u16(data, cursor + 28) + u16(data, cursor + 30) + u16(data, cursor + 32);
        }
        return offsets;
    }
    private static void write16(byte[] data, int offset, int value) {
        data[offset] = (byte) value; data[offset + 1] = (byte) (value >>> 8);
    }
    private static void write32(byte[] data, int offset, long value) {
        for (int i = 0; i < 4; i++) data[offset + i] = (byte) (value >>> (8 * i));
    }

    private static void rejectArchive(File root, byte[] contents, String message) throws Exception {
        File zip = archive(root, contents);
        expectFailure(zip, new File(root, "out"), sha(zip), NativeLibraryArchiveExtractor.Limits.defaults(), message);
        check(!new File(root, "out").exists(), "rejected extraction does not publish destination");
        check(root.list().length == 1, "rejected extraction cleans its staging directory");
        check(zip.delete(), "test archive removed");
    }

    private static void expectFailure(File zip, File dest, String digest,
                                      NativeLibraryArchiveExtractor.Limits limits, String message) throws Exception {
        try {
            NativeLibraryArchiveExtractor.extract(zip, dest, digest, limits);
            throw new AssertionError(message);
        } catch (IOException expected) { checks++; }
    }

    private static byte[] zip(Entry... entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ZipOutputStream out = new ZipOutputStream(bytes);
        for (Entry entry : entries) {
            out.putNextEntry(new ZipEntry(entry.name)); out.write(entry.value); out.closeEntry();
        }
        out.close(); return bytes.toByteArray();
    }
    private static Entry entry(String name, byte[] value) { return new Entry(name, value); }
    private static final class Entry {
        final String name; final byte[] value;
        Entry(String name, byte[] value) { this.name = name; this.value = value; }
    }
    private static byte[] bytes(String value) { return value.getBytes(java.nio.charset.Charset.forName("UTF-8")); }
    private static File temp(String prefix) throws IOException { return Files.createTempDirectory("native-extractor-" + prefix).toFile(); }
    private static File archive(File dir, byte[] contents) throws IOException {
        File file = new File(dir, "input.zip"); Files.write(file.toPath(), contents); return file;
    }
    private static String sha(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        FileInputStream in = new FileInputStream(file); byte[] buffer = new byte[1024]; int n;
        try { while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n); } finally { in.close(); }
        StringBuilder result = new StringBuilder();
        for (byte b : digest.digest()) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }
    private static String read(File file) throws IOException {
        byte[] data = Files.readAllBytes(file.toPath()); return new String(data, java.nio.charset.Charset.forName("UTF-8"));
    }
    private static void markCentralUnixType(byte[] zip, int type) throws IOException {
        int eocd = -1;
        for (int i = zip.length - 22; i >= Math.max(0, zip.length - 65557); i--)
            if (u32(zip, i) == 0x06054b50L) { eocd = i; break; }
        if (eocd < 0) throw new IOException("test ZIP has no EOCD");
        int offset = (int) u32(zip, eocd + 16);
        if (u32(zip, offset) != 0x02014b50L) throw new IOException("test ZIP has no central entry");
        zip[offset + 5] = 3; // made-by OS = Unix
        long attrs = ((long) type | 0777L) << 16;
        for (int i = 0; i < 4; i++) zip[offset + 38 + i] = (byte) (attrs >>> (8 * i));
    }
    private static int u16(byte[] b, int p) { return (b[p] & 255) | ((b[p + 1] & 255) << 8); }
    private static long u32(byte[] b, int p) { return (u16(b, p) & 65535L) | ((long) u16(b, p + 2) << 16); }
    private static byte[] repeat(char c, int n) { byte[] b = new byte[n]; java.util.Arrays.fill(b, (byte) c); return b; }
    private static void check(boolean okay, String message) { checks++; if (!okay) throw new AssertionError(message); }
    private static void delete(File file) throws IOException {
        if (!file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        if (!file.delete()) throw new IOException("test cleanup failed: " + file);
    }
}
