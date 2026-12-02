package br.com.nexuslauncher.game.launch;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Experimental, host-tested extraction of regular .so ZIP entries; not integrated with launch.
 * ZIP local headers and data ranges are checked against the central directory. Android API 23
 * behavior remains unverified; do not integrate until Android device tests are complete.
 * SHA-256 is supplied by the caller and checked against a private archive snapshot before parsing.
 * No libraries are loaded; this does not establish provenance, compatibility, or loadability.
 *
 * Security boundary and limits: use only under an app-private, non-shared directory whose parent
 * cannot be modified by another process, and serialize writers to that parent. Java File APIs on
 * API 23 provide neither openat/O_NOFOLLOW nor atomic no-replace directory rename, so this class
 * cannot prove absence of hostile symlink/parent races or guarantee crash-atomic promotion on every
 * filesystem. It detects path/metadata violations, refuses pre-existing targets, stages the whole
 * result, and promotes by same-parent rename; if these caller-side filesystem assumptions cannot
 * be guaranteed, do not call it. Failures detected before promotion remove the staging tree.
 */
public final class NativeLibraryArchiveExtractor {
    public static final long DEFAULT_MAX_ARCHIVE_BYTES = 64L * 1024L * 1024L;
    public static final long DEFAULT_MAX_ENTRY_BYTES = 32L * 1024L * 1024L;
    public static final long DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES = 48L * 1024L * 1024L;
    public static final int DEFAULT_MAX_ENTRIES = 1024;
    private static final Object COMMIT_LOCK = new Object();
    private static final int BUFFER_SIZE = 8192;
    // Bound filesystem object creation independently of uncompressed byte limits.
    private static final int MAX_PATH_COMPONENTS = 32;
    private static final int MAX_OUTPUT_DIRECTORIES = 2048;

    private NativeLibraryArchiveExtractor() { }

    public static final class Limits {
        public final long maxArchiveBytes;
        public final long maxEntryBytes;
        public final long maxTotalUncompressedBytes;
        public final int maxEntries;

        public Limits(long maxArchiveBytes, long maxEntryBytes, long maxTotalUncompressedBytes,
                      int maxEntries) {
            if (maxArchiveBytes <= 0 || maxEntryBytes <= 0 || maxTotalUncompressedBytes <= 0 || maxEntries <= 0)
                throw new IllegalArgumentException("All extraction limits must be positive");
            this.maxArchiveBytes = maxArchiveBytes;
            this.maxEntryBytes = maxEntryBytes;
            this.maxTotalUncompressedBytes = maxTotalUncompressedBytes;
            this.maxEntries = maxEntries;
        }
        public static Limits defaults() {
            return new Limits(DEFAULT_MAX_ARCHIVE_BYTES, DEFAULT_MAX_ENTRY_BYTES,
                    DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES, DEFAULT_MAX_ENTRIES);
        }
    }

    public static final class Result {
        private final File destination;
        private final Set<String> relativePaths;
        private Result(File destination, Set<String> paths) {
            this.destination = destination;
            this.relativePaths = Collections.unmodifiableSet(new HashSet<String>(paths));
        }
        public File destination() { return destination; }
        public Set<String> relativePaths() { return relativePaths; }
        public int fileCount() { return relativePaths.size(); }
    }

    public static Result extract(File archive, File destination, String expectedSha256) throws IOException {
        return extract(archive, destination, expectedSha256, Limits.defaults());
    }

    /** Existing destinations are never intentionally replaced; parent must satisfy the class contract. */
    public static Result extract(File archive, File destination, String expectedSha256, Limits limits)
            throws IOException {
        if (archive == null || destination == null || limits == null)
            throw new IllegalArgumentException("Archive, destination, and limits are required");
        String expected = normalizeSha256(expectedSha256);
        File archiveFile = archive.getAbsoluteFile();
        if (!archiveFile.isFile() || !archiveFile.canRead() || !sameCanonicalLeaf(archiveFile))
            throw new IOException("Archive must be a readable regular file without a detected symlink");
        long inputLength = archiveFile.length();
        if (inputLength <= 0 || inputLength > limits.maxArchiveBytes)
            throw new IOException("Archive is empty or exceeds the configured size limit");

        File requested = destination.getAbsoluteFile();
        File parent = requested.getParentFile();
        if (parent == null || !parent.isDirectory() || !parent.canWrite())
            throw new IOException("Destination parent must be an existing writable directory");
        File canonicalParent = parent.getCanonicalFile();
        String leaf = requested.getName();
        if (leaf.length() == 0 || ".".equals(leaf) || "..".equals(leaf))
            throw new IOException("Destination must name a new child directory");
        File dest = new File(canonicalParent, leaf);
        if (dest.exists() || !sameCanonicalLeaf(dest))
            throw new IOException("Destination exists or cannot be verified as a new path");

        File stage = createPrivateStage(canonicalParent);
        boolean committed = false;
        try {
            File snapshot = new File(stage, ".verified-archive.zip");
            copyAndVerify(archiveFile, snapshot, expected, limits.maxArchiveBytes);
            List<CentralEntry> metadata = readCentralDirectory(snapshot, limits.maxEntries);
            validateOutputDirectoryBudget(metadata);
            Set<String> allNames = new HashSet<String>();
            Set<String> outputs = new HashSet<String>();
            Set<String> outputKeys = new HashSet<String>();
            long total = 0;
            int seen = 0;
            ZipFile zip = new ZipFile(snapshot);
            try {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                for (CentralEntry central : metadata) {
                    if (!entries.hasMoreElements()) throw new IOException("ZIP directory mismatch");
                    ZipEntry entry = entries.nextElement();
                    if (++seen > limits.maxEntries) throw new IOException("Too many ZIP entries");
                    String name = validateName(entry.getName());
                    if (!name.equals(central.name) || !allNames.add(normalizeName(name)))
                        throw new IOException("ZIP entries are duplicated, aliased, or inconsistent");
                    if (entry.isDirectory() != central.directory)
                        throw new IOException("ZIP entry type and path disagree");
                    long size = entry.getSize();
                    if (size < 0 || size != central.size || entry.getCompressedSize() != central.compressedSize ||
                            entry.getCrc() != central.crc || entry.getMethod() != central.method ||
                            size > limits.maxEntryBytes)
                        throw new IOException("Missing, inconsistent, or excessive entry metadata");
                    if (entry.isDirectory()) {
                        if (size != 0) throw new IOException("Directory entry contains data");
                        continue;
                    }
                    if (!name.endsWith(".so")) continue;
                    total = checkedAdd(total, size);
                    if (total > limits.maxTotalUncompressedBytes)
                        throw new IOException("Native payload exceeds the configured total limit");
                    registerOutputPath(name, outputs, outputKeys);
                    File output = resolveUnder(stage, name);
                    makeDirectories(output.getParentFile(), stage);
                    if (!output.createNewFile()) throw new IOException("Native output path already exists");
                    long copied = copyEntry(zip.getInputStream(entry), output, size, limits.maxEntryBytes, central.crc);
                    if (copied != size) throw new IOException("Entry size differs from ZIP metadata");
                    // Restrict staged file permissions where supported; no executable bit is needed for extraction.
                    if (!output.setReadable(true, true) || !output.setWritable(true, true))
                        throw new IOException("Could not set private native-file permissions");
                }
                if (entries.hasMoreElements() || seen != metadata.size())
                    throw new IOException("ZIP entry list does not match its central directory");
            } finally { zip.close(); }
            if (outputs.isEmpty()) throw new IOException("Archive contains no regular .so entries");
            if (!snapshot.delete()) throw new IOException("Could not remove verified archive snapshot");
            synchronized (COMMIT_LOCK) {
                if (dest.exists() || !sameCanonicalLeaf(dest))
                    throw new IOException("Destination appeared before promotion");
                if (!stage.renameTo(dest)) throw new IOException("Could not promote complete extraction stage");
                committed = true;
            }
            return new Result(dest, outputs);
        } finally {
            if (!committed) deleteTree(stage, stage.getCanonicalFile(), new HashSet<String>());
        }
    }

    private static File createPrivateStage(File parent) throws IOException {
        for (int i = 0; i < 32; i++) {
            File stage = new File(parent, ".native-stage-" + UUID.randomUUID().toString());
            if (stage.mkdir()) {
                if (!stage.isDirectory() || !stage.canWrite() || !sameCanonicalLeaf(stage)) {
                    stage.delete();
                    throw new IOException("Could not verify newly created staging directory");
                }
                return stage;
            }
        }
        throw new IOException("Could not create a unique staging directory");
    }

    private static boolean sameCanonicalLeaf(File file) throws IOException {
        File parent = file.getParentFile();
        return parent != null && parent.isDirectory() &&
                file.getCanonicalFile().equals(new File(parent.getCanonicalFile(), file.getName()));
    }

    private static String normalizeSha256(String value) throws IOException {
        if (value == null || !value.matches("(?i)[0-9a-f]{64}"))
            throw new IOException("A caller-provided SHA-256 digest is required");
        return value.toLowerCase(Locale.ROOT);
    }

    private static void copyAndVerify(File source, File snapshot, String expected, long max) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 unavailable", e); }
        if (!snapshot.createNewFile()) throw new IOException("Could not create archive snapshot exclusively");
        long total = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        InputStream in = new BufferedInputStream(new FileInputStream(source));
        FileOutputStream raw = new FileOutputStream(snapshot);
        try {
            int n;
            while ((n = in.read(buffer)) != -1) {
                total = checkedAdd(total, n);
                if (total > max) throw new IOException("Archive exceeds configured limit");
                digest.update(buffer, 0, n);
                raw.write(buffer, 0, n);
            }
            raw.getFD().sync();
        } finally {
            try { in.close(); } finally { raw.close(); }
        }
        if (total == 0 || !constantTimeEquals(expected, hex(digest.digest())))
            throw new IOException("Archive SHA-256 mismatch or empty archive");
    }

    private static long copyEntry(InputStream source, File output, long declared, long max,
                                  long expectedCrc) throws IOException {
        InputStream in = new BufferedInputStream(source);
        BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(output));
        CRC32 crc = new CRC32();
        long total = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        try {
            int n;
            while ((n = in.read(buffer)) != -1) {
                total = checkedAdd(total, n);
                if (total > declared || total > max) throw new IOException("Entry expands beyond allowed size");
                crc.update(buffer, 0, n);
                out.write(buffer, 0, n);
            }
            out.flush();
            if (crc.getValue() != expectedCrc) throw new IOException("Extracted entry CRC mismatch");
            return total;
        } finally { try { in.close(); } finally { out.close(); } }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 255;
            out.append("0123456789abcdef".charAt(v >>> 4));
            out.append("0123456789abcdef".charAt(v & 15));
        }
        return out.toString();
    }

    private static boolean constantTimeEquals(String a, String b) {
        int diff = a.length() ^ b.length();
        for (int i = 0; i < a.length(); i++) diff |= a.charAt(i) ^ b.charAt(i);
        return diff == 0;
    }

    private static long checkedAdd(long a, long b) throws IOException {
        if (b < 0 || a > Long.MAX_VALUE - b) throw new IOException("Size arithmetic overflow");
        return a + b;
    }

    private static String normalizeName(String name) { return name.endsWith("/") ? name.substring(0, name.length() - 1) : name; }

    private static String validateName(String name) throws IOException {
        if (name == null || name.length() == 0 || name.length() > 1024 || name.startsWith("/") ||
                name.indexOf('\\') >= 0 || name.indexOf(':') >= 0)
            throw new IOException("Unsafe ZIP entry name");
        for (int i = 0; i < name.length(); i++)
            if (name.charAt(i) == 0 || Character.isISOControl(name.charAt(i))) throw new IOException("Control character in ZIP path");
        String body = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        if (body.length() == 0) throw new IOException("Empty ZIP path");
        String[] parts = body.split("/", -1);
        for (String part : parts)
            if (part.length() == 0 || ".".equals(part) || "..".equals(part) || part.length() > 255)
                throw new IOException("ZIP path traversal or invalid component");
        return name;
    }

    /** Count actual output parents before creating any extracted file or directory. */
    private static void validateOutputDirectoryBudget(List<CentralEntry> entries) throws IOException {
        Set<String> directories = new HashSet<String>();
        for (CentralEntry entry : entries) {
            if (entry.directory || !entry.name.endsWith(".so")) continue;
            int components = 1;
            for (int i = 0; i < entry.name.length(); i++) {
                if (entry.name.charAt(i) != '/') continue;
                if (++components > MAX_PATH_COMPONENTS)
                    throw new IOException("Native output path is too deep");
                directories.add(entry.name.substring(0, i));
                if (directories.size() > MAX_OUTPUT_DIRECTORIES)
                    throw new IOException("Too many native output directories");
            }
        }
    }

    private static void registerOutputPath(String name, Set<String> paths, Set<String> fileKeys) throws IOException {
        String[] parts = name.split("/");
        StringBuilder prefix = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) prefix.append('/');
            prefix.append(parts[i]);
            String key = prefix.toString().toLowerCase(Locale.ROOT);
            if (i < parts.length - 1 && fileKeys.contains(key))
                throw new IOException("Native file/directory collision");
            if (i == parts.length - 1) {
                for (String existing : fileKeys)
                    if (existing.equals(key) || existing.startsWith(key + "/") || key.startsWith(existing + "/"))
                        throw new IOException("Native file/directory or case-alias collision");
                if (!paths.add(name)) throw new IOException("Duplicate native output path");
                fileKeys.add(key);
            }
        }
    }

    private static File resolveUnder(File root, String relative) throws IOException {
        File result = new File(root, relative.replace('/', File.separatorChar));
        String rootPath = root.getCanonicalPath();
        String resultPath = result.getCanonicalPath();
        if (!resultPath.startsWith(rootPath + File.separator)) throw new IOException("Output escaped staging root");
        return result;
    }

    private static void makeDirectories(File directory, File root) throws IOException {
        if (directory == null) throw new IOException("Missing output parent");
        File canonicalRoot = root.getCanonicalFile();
        File cursor = directory;
        List<File> missing = new ArrayList<File>();
        while (!cursor.exists()) {
            missing.add(cursor);
            cursor = cursor.getParentFile();
            if (cursor == null) throw new IOException("Output parent escaped stage");
        }
        if (!cursor.isDirectory() || !inside(canonicalRoot, cursor.getCanonicalFile()))
            throw new IOException("Output parent is not a verified staging directory");
        for (int i = missing.size() - 1; i >= 0; i--) {
            File next = missing.get(i);
            if (!next.mkdir() && !next.isDirectory()) throw new IOException("Could not create output directory");
            if (!inside(canonicalRoot, next.getCanonicalFile())) throw new IOException("Output directory escaped stage");
        }
    }

    private static boolean inside(File root, File child) {
        return child.equals(root) || child.getPath().startsWith(root.getPath() + File.separator);
    }

    private static final class CentralEntry {
        final String name;
        final byte[] rawName;
        final boolean directory;
        final long size;
        final long compressedSize;
        final long crc;
        final long localOffset;
        final int method;
        final int flags;
        CentralEntry(String name, byte[] rawName, boolean directory, long size, long compressedSize,
                     long crc, long localOffset, int method, int flags) {
            this.name = name; this.rawName = rawName; this.directory = directory; this.size = size;
            this.compressedSize = compressedSize; this.crc = crc; this.localOffset = localOffset;
            this.method = method; this.flags = flags;
        }
    }

    private static final class LocalRange implements Comparable<LocalRange> {
        final long start;
        final long end;
        LocalRange(long start, long end) { this.start = start; this.end = end; }
        public int compareTo(LocalRange other) { return start < other.start ? -1 : (start == other.start ? 0 : 1); }
    }

    /** ZIP parser: rejects ZIP64, encryption, multi-disk, ambiguous names and special files. */
    private static List<CentralEntry> readCentralDirectory(File file, int maxEntries) throws IOException {
        RandomAccessFile in = new RandomAccessFile(file, "r");
        try {
            long length = in.length();
            int tailLength = (int) Math.min(length, 65557L);
            byte[] tail = new byte[tailLength];
            in.seek(length - tailLength); in.readFully(tail);
            int eocd = -1;
            for (int i = tail.length - 22; i >= 0; i--) {
                if (u32(tail, i) == 0x06054b50L && (long) i + 22 + u16(tail, i + 20) == tail.length) { eocd = i; break; }
            }
            if (eocd < 0) throw new IOException("Missing/malformed ZIP end record");
            int disk = u16(tail, eocd + 4), centralDisk = u16(tail, eocd + 6);
            int diskCount = u16(tail, eocd + 8), count = u16(tail, eocd + 10);
            long centralSize = u32(tail, eocd + 12), centralOffset = u32(tail, eocd + 16);
            long absoluteEnd = length - tailLength + eocd;
            if (absoluteEnd >= 20) {
                in.seek(absoluteEnd - 20);
                if (readU32(in) == 0x07064b50L) throw new IOException("ZIP64 locator is unsupported");
            }
            long centralEnd = checkedAdd(centralOffset, centralSize);
            if (disk != 0 || centralDisk != 0 || diskCount != count || count == 0xffff ||
                    centralSize == 0xffffffffL || centralOffset == 0xffffffffL || count > maxEntries ||
                    centralEnd != absoluteEnd)
                throw new IOException("Unsupported ZIP64/multi-disk archive or invalid central-directory bounds");
            List<CentralEntry> result = new ArrayList<CentralEntry>(count);
            Set<String> names = new HashSet<String>();
            in.seek(centralOffset);
            for (int i = 0; i < count; i++) {
                long recordStart = in.getFilePointer();
                if (checkedAdd(recordStart, 46) > absoluteEnd || in.readInt() != 0x504b0102)
                    throw new IOException("Malformed ZIP central directory");
                int madeBy = readU16(in); readU16(in);
                int flags = readU16(in); int method = readU16(in);
                readU16(in); readU16(in); // DOS time/date
                long crc = readU32(in), compressedSize = readU32(in), uncompressedSize = readU32(in);
                int nameLength = readU16(in), extraLength = readU16(in), commentLength = readU16(in);
                int startDisk = readU16(in); readU16(in); // internal attributes
                long external = readU32(in), localOffset = readU32(in);
                long recordEnd = checkedAdd(in.getFilePointer(), (long) nameLength + extraLength + commentLength);
                if ((flags & ~0x080e) != 0 || (method != 0 && method != 8) ||
                        (method == 0 && ((flags & 6) != 0 || compressedSize != uncompressedSize)) || startDisk != 0 ||
                        compressedSize == 0xffffffffL || uncompressedSize == 0xffffffffL || localOffset == 0xffffffffL ||
                        localOffset >= centralOffset || nameLength == 0 || recordEnd > absoluteEnd)
                    throw new IOException("Unsupported ZIP features or malformed ZIP metadata");
                byte[] bytes = new byte[nameLength]; in.readFully(bytes);
                String name = decodeName(bytes, (flags & 0x800) != 0);
                validateName(name);
                byte[] extra = new byte[extraLength]; in.readFully(extra); validateExtraFields(extra);
                boolean unix = ((madeBy >>> 8) & 255) == 3;
                int type = (int) ((external >>> 16) & 0170000);
                if (unix && type != 0 && type != 0100000 && type != 0040000)
                    throw new IOException("Symbolic links and special ZIP entries are forbidden");
                boolean pathDirectory = name.endsWith("/");
                boolean directory = pathDirectory || (unix && type == 0040000) || (!unix && (external & 0x10L) != 0);
                if ((unix && type == 0040000 && !pathDirectory) || (unix && type == 0100000 && pathDirectory) ||
                        (!unix && (external & 0x10L) != 0 && !pathDirectory))
                    throw new IOException("ZIP directory attributes disagree with entry path");
                if (!names.add(normalizeName(name))) throw new IOException("Duplicate or aliased ZIP path");
                result.add(new CentralEntry(name, bytes, directory, uncompressedSize, compressedSize,
                        crc, localOffset, method, flags));
                skip(in, commentLength);
            }
            if (in.getFilePointer() != centralEnd) throw new IOException("Central-directory size mismatch");
            validateLocalRecords(in, result, centralOffset, length);
            return result;
        } finally { in.close(); }
    }

    /** Verify local headers, payload extents and any required data descriptor against the directory. */
    private static void validateLocalRecords(RandomAccessFile in, List<CentralEntry> entries,
                                             long centralOffset, long archiveLength) throws IOException {
        List<LocalRange> ranges = new ArrayList<LocalRange>(entries.size());
        for (CentralEntry entry : entries) {
            long start = entry.localOffset;
            if (start < 0 || checkedAdd(start, 30) > centralOffset)
                throw new IOException("Local ZIP header overlaps central directory");
            in.seek(start);
            if (readU32(in) != 0x04034b50L) throw new IOException("Missing local ZIP header");
            readU16(in); // version needed
            int flags = readU16(in), method = readU16(in);
            readU16(in); readU16(in); // DOS time/date
            long localCrc = readU32(in), localCompressed = readU32(in), localSize = readU32(in);
            int nameLength = readU16(in), extraLength = readU16(in);
            long nameEnd = checkedAdd(in.getFilePointer(), nameLength);
            long dataStart = checkedAdd(nameEnd, extraLength);
            if (nameLength != entry.rawName.length || flags != entry.flags || method != entry.method ||
                    dataStart > centralOffset || dataStart > archiveLength)
                throw new IOException("Local ZIP name, method, flags, or bounds disagree with central directory");
            byte[] localName = new byte[nameLength]; in.readFully(localName);
            if (!Arrays.equals(localName, entry.rawName)) throw new IOException("Raw local and central ZIP names differ");
            byte[] extra = new byte[extraLength]; in.readFully(extra); validateExtraFields(extra);
            boolean descriptor = (flags & 8) != 0;
            if (descriptor) {
                if (!zeroOrEqual(localCrc, entry.crc) || !zeroOrEqual(localCompressed, entry.compressedSize) ||
                        !zeroOrEqual(localSize, entry.size))
                    throw new IOException("Local ZIP placeholders disagree with central metadata");
            } else if (localCrc != entry.crc || localCompressed != entry.compressedSize || localSize != entry.size) {
                throw new IOException("Local ZIP CRC or sizes differ from central directory");
            }
            long dataEnd = checkedAdd(dataStart, entry.compressedSize);
            if (dataEnd > centralOffset || dataEnd > archiveLength)
                throw new IOException("ZIP entry data overlaps central directory or exceeds archive");
            long rangeEnd = dataEnd;
            if (descriptor) rangeEnd = verifyDataDescriptor(in, dataEnd, entry, centralOffset, archiveLength);
            ranges.add(new LocalRange(start, rangeEnd));
        }
        Collections.sort(ranges);
        long previousEnd = -1;
        for (LocalRange range : ranges) {
            if (range.start < previousEnd) throw new IOException("Overlapping ZIP local records");
            previousEnd = range.end;
        }
    }

    private static boolean zeroOrEqual(long local, long central) { return local == 0 || local == central; }

    private static long verifyDataDescriptor(RandomAccessFile in, long offset, CentralEntry entry,
                                             long centralOffset, long archiveLength) throws IOException {
        boolean plain = descriptorMatches(in, offset, entry, false, centralOffset, archiveLength);
        boolean signed = descriptorMatches(in, offset, entry, true, centralOffset, archiveLength);
        if (plain == signed) throw new IOException("Missing or ambiguous ZIP data descriptor");
        return checkedAdd(offset, signed ? 16 : 12);
    }

    private static boolean descriptorMatches(RandomAccessFile in, long offset, CentralEntry entry,
                                             boolean signature, long centralOffset, long archiveLength) throws IOException {
        long length = signature ? 16 : 12;
        long end = checkedAdd(offset, length);
        if (end > centralOffset || end > archiveLength) return false;
        in.seek(offset);
        if (signature && readU32(in) != 0x08074b50L) return false;
        return readU32(in) == entry.crc && readU32(in) == entry.compressedSize && readU32(in) == entry.size;
    }

    /** Parse extra fields and reject ZIP64 and alternate Unicode path encodings. */
    private static void validateExtraFields(byte[] extra) throws IOException {
        Set<Integer> identifiers = new HashSet<Integer>();
        int offset = 0;
        while (offset < extra.length) {
            if (extra.length - offset < 4) throw new IOException("Truncated ZIP extra field");
            int id = u16(extra, offset), size = u16(extra, offset + 2);
            if (size > extra.length - offset - 4) throw new IOException("Malformed ZIP extra field length");
            if (id == 0x0001) throw new IOException("ZIP64 extra fields are unsupported");
            if (id == 0x7075) throw new IOException("Unicode path extra fields are ambiguous and unsupported");
            if (!identifiers.add(id)) throw new IOException("Duplicate ZIP extra field identifier");
            offset += 4 + size;
        }
    }

    private static String decodeName(byte[] bytes, boolean utf8) throws IOException {
        try {
            java.nio.charset.Charset charset = java.nio.charset.Charset.forName(utf8 ? "UTF-8" : "Cp437");
            return charset.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (Exception invalid) { throw new IOException("Invalid ZIP entry encoding", invalid); }
    }
    private static int readU16(RandomAccessFile in) throws IOException { int a = in.readUnsignedByte(); return a | (in.readUnsignedByte() << 8); }
    private static long readU32(RandomAccessFile in) throws IOException { return readU16(in) | ((long) readU16(in) << 16); }
    private static int u16(byte[] b, int p) { return (b[p] & 255) | ((b[p + 1] & 255) << 8); }
    private static long u32(byte[] b, int p) { return (u16(b, p) & 65535L) | ((long) u16(b, p + 2) << 16); }
    private static void skip(RandomAccessFile in, long amount) throws IOException {
        long next = in.getFilePointer() + amount;
        if (amount < 0 || next < in.getFilePointer() || next > in.length()) throw new IOException("Truncated ZIP metadata");
        in.seek(next);
    }

    private static void deleteTree(File file, File root, Set<String> visited) throws IOException {
        if (!file.exists()) return;
        File canonical;
        try { canonical = file.getCanonicalFile(); }
        catch (IOException e) { throw new IOException("Cannot verify cleanup path", e); }
        if (inside(root, canonical) && file.isDirectory() && visited.add(canonical.getPath())) {
            File[] children = file.listFiles();
            if (children == null) throw new IOException("Cannot enumerate staging directory during cleanup");
            for (File child : children) deleteTree(child, root, visited);
        }
        if (!file.delete() && file.exists()) throw new IOException("Could not clean staging path: " + file.getName());
    }
}
