package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Installs verified native classifier archives into per-archive content-addressed directories.
 * The caller must verify each source archive against the version metadata before calling install.
 * Extracted libraries are never loaded by this class.
 */
public final class NativeLibraryArchiveSetInstaller {
    private static final int MAX_ARCHIVES = 128;
    private static final int MAX_FILES = 512;
    private static final long MAX_TOTAL_BYTES = 128L * 1024L * 1024L;
    private static final int BUFFER = 8192;

    private NativeLibraryArchiveSetInstaller() { }

    public static final class Result {
        public final File root;
        public final List<File> files;
        Result(File root, List<File> files) {
            this.root = root;
            this.files = Collections.unmodifiableList(new ArrayList<File>(files));
        }
    }

    private static final class EntryInfo {
        final long size;
        final String sha256;
        EntryInfo(long size, String sha256) { this.size = size; this.sha256 = sha256; }
    }

    public static Result install(List<File> archives, File nativeRoot) throws IOException {
        if (archives == null || archives.isEmpty() || archives.size() > MAX_ARCHIVES)
            throw new IOException("Native classifier archive list is empty or excessive.");
        if (nativeRoot == null || !nativeRoot.isDirectory() || !nativeRoot.canWrite()
                || !nativeRoot.getAbsolutePath().equals(nativeRoot.getCanonicalPath()))
            throw new IOException("Native cache root must be an existing app-private directory.");

        List<File> extracted = new ArrayList<File>();
        Set<String> uniqueFiles = new HashSet<String>();
        Map<String, String> basenameHashes = new HashMap<String, String>();
        long totalBytes = 0;
        for (File archive : archives) {
            if (archive == null || !archive.isFile() || !archive.canRead())
                throw new IOException("Native classifier archive is missing or unreadable.");
            if (archive.length() <= 0
                    || archive.length() > NativeLibraryArchiveExtractor.DEFAULT_MAX_ARCHIVE_BYTES)
                throw new IOException("Native classifier archive exceeds the extraction size limit.");
            String archiveSha256 = sha256File(archive);
            File destination = new File(nativeRoot, "archive-" + archiveSha256.substring(0, 32));
            Map<String, EntryInfo> expected = inspectArchive(archive);
            Set<String> relativePaths;
            if (destination.exists()) {
                verifyExistingCache(destination, expected);
                relativePaths = expected.keySet();
            } else {
                NativeLibraryArchiveExtractor.Limits limits = new NativeLibraryArchiveExtractor.Limits(
                        NativeLibraryArchiveExtractor.DEFAULT_MAX_ARCHIVE_BYTES,
                        NativeLibraryArchiveExtractor.DEFAULT_MAX_ENTRY_BYTES,
                        NativeLibraryArchiveExtractor.DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES,
                        NativeLibraryArchiveExtractor.DEFAULT_MAX_ENTRIES);
                NativeLibraryArchiveExtractor.Result result =
                        NativeLibraryArchiveExtractor.extract(archive, destination, archiveSha256, limits);
                relativePaths = result.relativePaths();
                if (!relativePaths.equals(expected.keySet()))
                    throw new IOException("Extracted native files differ from the verified source archive.");
                verifyExistingCache(destination, expected);
            }
            List<String> orderedPaths = new ArrayList<String>(relativePaths);
            Collections.sort(orderedPaths);
            for (String relative : orderedPaths) {
                File file = new File(destination, relative.replace('/', File.separatorChar)).getCanonicalFile();
                if (!file.isFile()) throw new IOException("Extracted native file is missing.");
                if (!uniqueFiles.add(file.getCanonicalPath())) continue;
                String basename = file.getName().toLowerCase(java.util.Locale.ROOT);
                String hash = sha256File(file);
                String priorHash = basenameHashes.get(basename);
                if (priorHash != null) {
                    if (!priorHash.equals(hash))
                        throw new IOException("Different native archives provide conflicting libraries with the same filename.");
                    continue;
                }
                basenameHashes.put(basename, hash);
                if (extracted.size() >= MAX_FILES || file.length() > MAX_TOTAL_BYTES - totalBytes)
                    throw new IOException("Native library set exceeds configured limits.");
                totalBytes += file.length();
                extracted.add(file);
            }
        }
        if (extracted.isEmpty()) throw new IOException("Native archives contain no shared libraries.");
        return new Result(nativeRoot.getCanonicalFile(), extracted);
    }

    private static void verifyExistingCache(File destination, Map<String, EntryInfo> expected)
            throws IOException {
        if (!destination.isDirectory()
                || !destination.getAbsolutePath().equals(destination.getCanonicalPath()))
            throw new IOException("Existing native cache is not a safe directory.");
        Set<String> seen = new HashSet<String>();
        verifyTree(destination, destination, expected, seen);
        if (!seen.equals(expected.keySet()))
            throw new IOException("Existing native cache does not match the source archive.");
    }

    private static Map<String, EntryInfo> inspectArchive(File archiveFile) throws IOException {
        Map<String, EntryInfo> expected = new HashMap<String, EntryInfo>();
        Set<String> normalized = new HashSet<String>();
        ZipFile zip = new ZipFile(archiveFile);
        try {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            long total = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++count > NativeLibraryArchiveExtractor.DEFAULT_MAX_ENTRIES)
                    throw new IOException("Native archive contains too many entries.");
                String name = entry.getName();
                validateName(name);
                if (entry.isDirectory() || !name.endsWith(".so")) continue;
                if (!normalized.add(name.toLowerCase(java.util.Locale.ROOT)))
                    throw new IOException("Native archive contains case-aliased shared-library paths.");
                if (entry.getSize() <= 0 || entry.getSize() > NativeLibraryArchiveExtractor.DEFAULT_MAX_ENTRY_BYTES
                        || entry.getSize() > NativeLibraryArchiveExtractor.DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES - total)
                    throw new IOException("Native archive entry exceeds extraction limits.");
                EntryInfo info = digestEntry(zip.getInputStream(entry), entry.getSize());
                total += info.size;
                if (expected.put(name, info) != null)
                    throw new IOException("Native archive contains duplicate shared-library paths.");
            }
        } finally { zip.close(); }
        if (expected.isEmpty()) throw new IOException("Native archive contains no .so files.");
        return expected;
    }

    private static EntryInfo digestEntry(InputStream input, long declared) throws IOException {
        MessageDigest digest = sha256();
        byte[] header = new byte[24];
        int headerCount = 0;
        long total = 0;
        byte[] buffer = new byte[BUFFER];
        try {
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count == 0) continue;
                if (count > declared - total) throw new IOException("Native entry exceeds declared size.");
                if (headerCount < header.length) {
                    int take = Math.min(header.length - headerCount, count);
                    System.arraycopy(buffer, 0, header, headerCount, take);
                    headerCount += take;
                }
                digest.update(buffer, 0, count);
                total += count;
            }
        } finally { input.close(); }
        if (total != declared || headerCount != 24) throw new IOException("Native entry is truncated.");
        verifyArm64Elf(header);
        return new EntryInfo(total, hex(digest.digest()));
    }

    private static void verifyTree(File root, File directory, Map<String, EntryInfo> expected,
                                   Set<String> seen) throws IOException {
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("Cannot list native cache directory.");
        for (File child : children) {
            if (!child.getAbsolutePath().equals(child.getCanonicalPath()))
                throw new IOException("Symlink found in native cache.");
            if (child.isDirectory()) {
                verifyTree(root, child, expected, seen);
                continue;
            }
            String relative = root.toURI().relativize(child.toURI()).getPath();
            EntryInfo info = expected.get(relative);
            if (info == null || !child.isFile() || child.length() != info.size
                    || !info.sha256.equals(sha256File(child)) || !seen.add(relative))
                throw new IOException("Native cache file failed integrity validation.");
            FileInputStream input = new FileInputStream(child);
            try {
                byte[] header = new byte[24];
                int count = 0, read;
                while (count < header.length && (read = input.read(header, count, header.length - count)) != -1)
                    count += read;
                if (count != 24) throw new IOException("Cached native ELF header is truncated.");
                verifyArm64Elf(header);
            } finally { input.close(); }
        }
    }

    private static void validateName(String name) throws IOException {
        if (name == null || name.length() == 0 || name.length() > 1024 || name.startsWith("/")
                || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0)
            throw new IOException("Unsafe native archive path.");
        for (int i = 0; i < name.length(); i++)
            if (Character.isISOControl(name.charAt(i)))
                throw new IOException("Control character in native archive path.");
        String body = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        if (body.length() == 0) throw new IOException("Empty native archive path.");
        for (String part : body.split("/", -1))
            if (part.length() == 0 || ".".equals(part) || "..".equals(part) || part.length() > 255)
                throw new IOException("Native archive path traversal rejected.");
    }

    private static void verifyArm64Elf(byte[] h) throws IOException {
        if (h.length < 24 || (h[0] & 255) != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F'
                || h[4] != 2 || h[5] != 1 || h[6] != 1 || (h[16] & 255) != 3 || h[17] != 0
                || (h[18] & 255) != 0xb7 || h[19] != 0 || h[20] != 1 || h[21] != 0
                || h[22] != 0 || h[23] != 0)
            throw new IOException("Native library is not a little-endian ARM64 ELF shared object.");
    }

    private static String sha256File(File file) throws IOException {
        MessageDigest digest = sha256();
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[BUFFER];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        } finally { input.close(); }
        return hex(digest.digest());
    }

    private static MessageDigest sha256() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new IOException("SHA-256 is unavailable.", error); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            int v = value & 255;
            out.append("0123456789abcdef".charAt(v >>> 4));
            out.append("0123456789abcdef".charAt(v & 15));
        }
        return out.toString();
    }
}
