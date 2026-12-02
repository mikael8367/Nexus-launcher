package br.com.nexuslauncher.game.launch;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Host-side, non-loading extraction primitive for SHA-256-pinned ZIP/JAR archives.
 * It extracts regular .so files into a fresh sibling staging directory and promotes the complete
 * tree only if every check succeeds. It does not download, inspect ELF compatibility, call
 * System.load, configure a linker, or establish Android/native loadability.
 * Experimental host-only prototype: not integrated into launch and not suitable for Android
 * API 23-25 (java.nio.file requires API 26). Its staging parent must be private to the process;
 * concurrent writers can race filesystem checks. File promotion is not guaranteed atomic by
 * every filesystem provider. Do not use this as an Android trust or launch gate.
 */
public final class NativeLibraryArchiveExtractor {
    public static final long DEFAULT_MAX_ARCHIVE_BYTES = 256L * 1024L * 1024L;
    public static final long DEFAULT_MAX_ENTRY_BYTES = 128L * 1024L * 1024L;
    public static final long DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES = 512L * 1024L * 1024L;
    public static final int DEFAULT_MAX_ENTRIES = 4096;

    private NativeLibraryArchiveExtractor() { }

    /** Resource limits for one archive; all values are validated as positive. */
    public static final class Limits {
        public final long maxArchiveBytes;
        public final long maxEntryBytes;
        public final long maxTotalUncompressedBytes;
        public final int maxEntries;

        public Limits(long maxArchiveBytes, long maxEntryBytes,
                      long maxTotalUncompressedBytes, int maxEntries) {
            if (maxArchiveBytes <= 0 || maxEntryBytes <= 0 ||
                    maxTotalUncompressedBytes <= 0 || maxEntries <= 0)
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

    /** Immutable result contains only the committed destination and extracted relative paths. */
    public static final class Result {
        private final File destination;
        private final Set<String> relativePaths;

        private Result(File destination, Set<String> relativePaths) {
            this.destination = destination;
            this.relativePaths = Collections.unmodifiableSet(new HashSet<String>(relativePaths));
        }

        public File destination() { return destination; }
        public Set<String> relativePaths() { return relativePaths; }
        public int fileCount() { return relativePaths.size(); }
    }

    /**
     * Verifies the entire archive SHA-256 before parsing or writing, then extracts safely.
     * The destination must not already exist: existing files are never replaced or removed.
     */
    public static Result extract(File archive, File destination, String expectedSha256)
            throws IOException {
        return extract(archive, destination, expectedSha256, Limits.defaults());
    }

    public static Result extract(File archive, File destination, String expectedSha256, Limits limits)
            throws IOException {
        if (archive == null || destination == null || limits == null)
            throw new IllegalArgumentException("Archive, destination, and limits are required");
        String expected = normalizeSha256(expectedSha256);
        Path archivePath = archive.toPath();
        if (!Files.isRegularFile(archivePath, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Archive must be a regular file, not a symlink");
        long archiveSize = Files.size(archivePath);
        if (archiveSize <= 0 || archiveSize > limits.maxArchiveBytes)
            throw new IOException("Archive size is empty or exceeds the configured limit");
        Path requestedDest = destination.toPath().toAbsolutePath().normalize();
        Path requestedParent = requestedDest.getParent();
        if (requestedParent == null || !Files.isDirectory(requestedParent))
            throw new IOException("Destination parent must already be a directory");
        Path realParent = requestedParent.toRealPath();
        Path leaf = requestedDest.getFileName();
        if (leaf == null) throw new IOException("Destination must name a new child directory");
        Path dest = realParent.resolve(leaf).normalize();
        if (!realParent.equals(dest.getParent())) throw new IOException("Destination must be a direct child directory");
        if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Destination already exists; refusing to replace existing files");

        Path staging = Files.createTempDirectory(realParent, ".native-so-stage-");
        Set<String> extracted = new HashSet<String>();
        boolean committed = false;
        try {
            Path snapshot = staging.resolve(".verified-archive.zip");
            copyVerifiedArchive(archivePath, snapshot, expected, limits.maxArchiveBytes);
            CentralDirectory central = readCentralDirectory(snapshot.toFile(), limits.maxEntries);
            long totalUncompressed = 0;
            int seen = 0;
            Set<String> seenNames = new HashSet<String>();
            Set<String> filesAndDirectories = new HashSet<String>();
            ZipFile zip = new ZipFile(snapshot.toFile());
            try {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (++seen > limits.maxEntries) throw new IOException("Archive has too many entries");
                    String name = validateEntryName(entry.getName());
                    if (!seenNames.add(normalizedEntryName(name)))
                        throw new IOException("Archive contains duplicate or aliased entry paths");
                    CentralEntry metadata = central.entries.get(normalizedEntryName(name));
                    if (metadata == null) throw new IOException("ZIP central directory is inconsistent");
                    if (metadata.directory != entry.isDirectory())
                        throw new IOException("ZIP entry type and path disagree");
                    long declaredSize = entry.getSize();
                    if (declaredSize < 0 || declaredSize > limits.maxEntryBytes)
                        throw new IOException("Entry size is missing or exceeds the configured limit");
                    if (entry.isDirectory()) {
                        if (declaredSize != 0) throw new IOException("Directory entry has content");
                        continue;
                    }
                    if (!name.endsWith(".so")) continue;
                    totalUncompressed = checkedAdd(totalUncompressed, declaredSize);
                    if (totalUncompressed > limits.maxTotalUncompressedBytes)
                        throw new IOException("Uncompressed native files exceed the configured limit");
                    ensureNoPathConflict(name, filesAndDirectories);
                    Path output = resolveUnder(staging, name);
                    Path outputParent = output.getParent();
                    if (outputParent == null) throw new IOException("Invalid native library path");
                    Files.createDirectories(outputParent);
                    if (!outputParent.toRealPath().startsWith(staging.toRealPath()))
                        throw new IOException("Output path escaped staging directory");
                    if (Files.exists(output, LinkOption.NOFOLLOW_LINKS))
                        throw new IOException("Duplicate native output path");
                    long copied = copyLimited(zip.getInputStream(entry), output.toFile(), declaredSize,
                            limits.maxEntryBytes);
                    if (copied != declaredSize) throw new IOException("Entry size does not match ZIP metadata");
                    extracted.add(name);
                }
            } finally {
                zip.close();
            }
            if (!seenNames.equals(central.entries.keySet()))
                throw new IOException("ZIP entries do not match the central directory");
            if (extracted.isEmpty()) throw new IOException("Archive contains no regular .so files");
            Files.delete(snapshot);
            if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Destination appeared during extraction; refusing to replace it");
            // Default move is deliberately non-replacing; ATOMIC_MOVE may replace an appearing target.
            Files.move(staging, dest);
            committed = true;
            return new Result(dest.toFile(), extracted);
        } finally {
            if (!committed) deleteTreeWithoutFollowingLinks(staging);
        }
    }

    private static String normalizeSha256(String value) throws IOException {
        if (value == null || !value.matches("(?i)[0-9a-f]{64}"))
            throw new IOException("A valid expected SHA-256 digest is required for every extraction");
        return value.toLowerCase(Locale.ROOT);
    }

    private static void copyVerifiedArchive(Path source, Path snapshot, String expected,
                                            long maximumBytes) throws IOException {
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IOException("SHA-256 is unavailable", impossible); }
        byte[] buffer = new byte[16384];
        long total = 0;
        try (InputStream input = new BufferedInputStream(new FileInputStream(source.toFile()));
             java.io.OutputStream output = new BufferedOutputStream(Files.newOutputStream(snapshot,
                     java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE,
                     LinkOption.NOFOLLOW_LINKS))) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                total = checkedAdd(total, count);
                if (total > maximumBytes) throw new IOException("Archive exceeds the configured limit");
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
        }
        StringBuilder result = new StringBuilder(64);
        for (byte b : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        if (!constantTimeEquals(expected, result.toString())) throw new IOException("Archive SHA-256 mismatch");
    }

    private static boolean constantTimeEquals(String a, String b) {
        int diff = a.length() ^ b.length();
        for (int i = 0; i < Math.min(a.length(), b.length()); i++) diff |= a.charAt(i) ^ b.charAt(i);
        return diff == 0;
    }

    private static String normalizedEntryName(String name) {
        return name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
    }

    private static String validateEntryName(String name) throws IOException {
        if (name == null || name.length() == 0 || name.length() > 4096 || name.startsWith("/") ||
                name.indexOf('\\') >= 0 || name.indexOf(':') >= 0)
            throw new IOException("Unsafe ZIP entry name");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == 0 || Character.isISOControl(c)) throw new IOException("Unsafe ZIP entry name");
        }
        boolean directory = name.endsWith("/");
        String body = directory ? name.substring(0, name.length() - 1) : name;
        if (body.length() == 0) throw new IOException("Unsafe ZIP entry name");
        String[] segments = body.split("/", -1);
        for (String segment : segments) {
            if (segment.length() == 0 || ".".equals(segment) || "..".equals(segment))
                throw new IOException("Unsafe ZIP entry path traversal");
        }
        return name;
    }

    private static void ensureNoPathConflict(String name, Set<String> paths) throws IOException {
        String[] segments = name.split("/");
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) current.append('/');
            current.append(segments[i]);
            String path = current.toString();
            if (i < segments.length - 1 && paths.contains(path))
                throw new IOException("Native file conflicts with a directory path");
            if (i == segments.length - 1) {
                for (String existing : paths) {
                    if (existing.startsWith(path + "/"))
                        throw new IOException("Native file conflicts with an existing directory path");
                }
                if (!paths.add(path)) throw new IOException("Duplicate native output path");
            }
        }
    }

    private static Path resolveUnder(Path root, String relative) throws IOException {
        Path output = root.resolve(relative).normalize();
        if (!output.startsWith(root)) throw new IOException("Output path escaped staging directory");
        return output;
    }

    private static long copyLimited(InputStream source, File output, long declared, long maxBytes)
            throws IOException {
        InputStream input = new BufferedInputStream(source);
        OutputStreamHolder holder = null;
        long total = 0;
        try {
            holder = new OutputStreamHolder(output);
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) {
                total = checkedAdd(total, count);
                if (total > declared || total > maxBytes) throw new IOException("Entry expands beyond its declared size");
                holder.write(buffer, 0, count);
            }
            holder.close();
            holder = null;
            return total;
        } finally {
            try { input.close(); } finally { if (holder != null) holder.closeQuietly(); }
        }
    }

    private static long checkedAdd(long a, long b) throws IOException {
        if (b < 0 || a > Long.MAX_VALUE - b) throw new IOException("Archive size overflow");
        return a + b;
    }

    private static final class OutputStreamHolder {
        private final BufferedOutputStream output;
        OutputStreamHolder(File file) throws IOException {
            output = new BufferedOutputStream(Files.newOutputStream(file.toPath(),
                    java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS));
        }
        void write(byte[] bytes, int offset, int length) throws IOException { output.write(bytes, offset, length); }
        void close() throws IOException { output.close(); }
        void closeQuietly() { try { output.close(); } catch (IOException ignored) { } }
    }

    private static final class CentralEntry {
        final boolean directory;
        CentralEntry(boolean directory) { this.directory = directory; }
    }

    private static final class CentralDirectory {
        final java.util.Map<String, CentralEntry> entries = new java.util.HashMap<String, CentralEntry>();
    }

    /** Parses central-directory Unix mode bits because java.util.zip does not expose symlink types. */
    private static CentralDirectory readCentralDirectory(File file, int maxEntries) throws IOException {
        RandomAccessFile input = new RandomAccessFile(file, "r");
        try {
            long length = input.length();
            int tailLength = (int) Math.min(length, 65557L);
            byte[] tail = new byte[tailLength];
            input.seek(length - tailLength);
            input.readFully(tail);
            int eocd = -1;
            for (int i = tail.length - 22; i >= 0; i--) {
                if (u32(tail, i) == 0x06054b50L) {
                    int commentLength = u16(tail, i + 20);
                    if (i + 22 + commentLength == tail.length) { eocd = i; break; }
                }
            }
            if (eocd < 0) throw new IOException("ZIP end record is missing or malformed");
            int disk = u16(tail, eocd + 4);
            int centralDisk = u16(tail, eocd + 6);
            int diskCount = u16(tail, eocd + 8);
            int count = u16(tail, eocd + 10);
            long centralSize = u32(tail, eocd + 12);
            long centralOffset = u32(tail, eocd + 16);
            if (disk != 0 || centralDisk != 0 || diskCount != count || count == 0xffff ||
                    centralSize == 0xffffffffL || centralOffset == 0xffffffffL || count > maxEntries)
                throw new IOException("Multi-disk, ZIP64, or excessive ZIP archives are unsupported");
            long centralEnd = centralOffset + centralSize;
            long absoluteEocd = length - tailLength + eocd;
            if (centralEnd < centralOffset || centralEnd > absoluteEocd)
                throw new IOException("ZIP central directory bounds are invalid");
            CentralDirectory result = new CentralDirectory();
            input.seek(centralOffset);
            for (int i = 0; i < count; i++) {
                if (input.getFilePointer() + 46 > centralEnd || input.readInt() != 0x504b0102)
                    throw new IOException("Malformed ZIP central-directory entry");
                int madeBy = readU16(input);
                readU16(input); // version needed
                int flags = readU16(input);
                readU16(input); // compression method
                skipFully(input, 16); // time/date, CRC, compressed and uncompressed sizes
                int nameLength = readU16(input);
                int extraLength = readU16(input);
                int commentLength = readU16(input);
                readU16(input); // disk start
                readU16(input); // internal attributes
                long external = readU32(input);
                readU32(input); // local-header offset
                if (nameLength == 0 || input.getFilePointer() + nameLength + extraLength + commentLength > centralEnd)
                    throw new IOException("Malformed ZIP entry lengths");
                byte[] rawName = new byte[nameLength];
                input.readFully(rawName);
                String name;
                try {
                    java.nio.charset.Charset charset = (flags & 0x0800) != 0
                            ? java.nio.charset.Charset.forName("UTF-8")
                            : java.nio.charset.Charset.forName("Cp437");
                    name = charset.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(rawName)).toString();
                } catch (java.nio.charset.CharacterCodingException invalidName) {
                    throw new IOException("Malformed ZIP entry name", invalidName);
                }
                boolean unix = ((madeBy >>> 8) & 0xff) == 3;
                int unixType = (int) ((external >>> 16) & 0170000);
                if (unixType == 0120000) throw new IOException("Symbolic-link entries are not allowed");
                if (unix && unixType != 0 && unixType != 0100000 && unixType != 0040000)
                    throw new IOException("Non-regular Unix ZIP entry types are not allowed");
                validateEntryName(name);
                boolean pathDirectory = name.endsWith("/");
                boolean unixDirectory = unix && unixType == 0040000;
                boolean dosDirectory = !unix && (external & 0x10L) != 0;
                if (unix && unixType == 0040000 && !pathDirectory)
                    throw new IOException("ZIP directory type and path disagree");
                if (unix && unixType == 0100000 && pathDirectory)
                    throw new IOException("ZIP regular-file type and path disagree");
                if (dosDirectory && !pathDirectory)
                    throw new IOException("ZIP directory attribute and path disagree");
                if (result.entries.put(normalizedEntryName(name),
                        new CentralEntry(pathDirectory || unixDirectory || dosDirectory)) != null)
                    throw new IOException("Archive contains duplicate or aliased central-directory paths");
                skipFully(input, extraLength + commentLength);
            }
            if (input.getFilePointer() != centralEnd) throw new IOException("ZIP central-directory size mismatch");
            return result;
        } finally { input.close(); }
    }

    private static int readU16(RandomAccessFile input) throws IOException {
        int low = input.readUnsignedByte();
        return low | (input.readUnsignedByte() << 8);
    }

    private static long readU32(RandomAccessFile input) throws IOException {
        long low = readU16(input);
        return low | ((long) readU16(input) << 16);
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static long u32(byte[] bytes, int offset) {
        return (u16(bytes, offset) & 0xffffL) | ((long) u16(bytes, offset + 2) << 16);
    }

    private static void skipFully(RandomAccessFile input, long bytes) throws IOException {
        long position = input.getFilePointer() + bytes;
        if (bytes < 0 || position > input.length()) throw new IOException("Truncated ZIP archive");
        input.seek(position);
    }

    private static void deleteTreeWithoutFollowingLinks(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        IOException failure = null;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            Path[] ordered = paths.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new);
            for (Path path : ordered) {
                try { Files.deleteIfExists(path); }
                catch (IOException problem) { if (failure == null) failure = problem; }
            }
        }
        if (failure != null) throw failure;
    }
}
