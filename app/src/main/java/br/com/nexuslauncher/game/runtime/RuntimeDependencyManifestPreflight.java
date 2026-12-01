package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Read-only, fail-closed comparison of a runtime tree with a caller-supplied manifest.
 * This compares bytes and inventory only. It does not authenticate the manifest, parse ELF, test
 * Bionic compatibility, load libraries, or authorize execution. A matching manifest is not a trust
 * decision: hashes are useful only when the caller obtained the manifest from an independent trusted source.
 */
public final class RuntimeDependencyManifestPreflight {
    private static final long MAX_TREE_BYTES = 1536L * 1024L * 1024L;
    private static final int MAX_TREE_ENTRIES = 100000;
    private static final int MAX_DEPTH = 64;

    private RuntimeDependencyManifestPreflight() { }

    /**
     * Verifies every manifest hash and requires that the tree contain exactly those files. Any
     * unexpected/missing file, extra directory, symlink, identity mismatch or changed file fails.
     * The manifest itself must be held outside {@code runtimeHome}.
     */
    public static Report verify(File runtimeHome, RuntimeDependencyManifest manifest,
            String expectedRuntimeId, int expectedJavaMajor) throws IOException {
        if (runtimeHome == null || manifest == null || expectedRuntimeId == null) {
            throw new IOException("Runtime e manifesto são obrigatórios.");
        }
        if (!expectedRuntimeId.equals(manifest.runtimeId) || expectedJavaMajor != manifest.javaMajor) {
            throw new IOException("Identidade ou versão Java não corresponde ao manifesto.");
        }
        File absoluteRoot = runtimeHome.getAbsoluteFile();
        File root = runtimeHome.getCanonicalFile();
        if (!root.equals(absoluteRoot) || !root.isDirectory()) {
            throw new IOException("Raiz ausente, inválida ou simbólica.");
        }

        Map<String, RuntimeDependencyManifest.FileEntry> expected =
                new HashMap<String, RuntimeDependencyManifest.FileEntry>();
        Set<String> expectedDirectories = new HashSet<String>();
        for (RuntimeDependencyManifest.FileEntry entry : manifest.files) {
            expected.put(entry.path, entry);
            int slash = entry.path.lastIndexOf('/');
            while (slash >= 0) {
                expectedDirectories.add(entry.path.substring(0, slash));
                slash = entry.path.lastIndexOf('/', slash - 1);
            }
        }
        Scan scan = new Scan(expected, expectedDirectories, root);
        scanDirectory(root, "", 0, scan);
        if (scan.seenFiles.size() != expected.size()) {
            for (String path : expected.keySet()) {
                if (!scan.seenFiles.contains(path)) throw new IOException("Arquivo declarado ausente: " + path);
            }
            throw new IOException("Inventário de arquivos incompleto.");
        }
        // Catch ordinary changes to inventory or file metadata after an earlier entry was hashed.
        // This is not an atomic snapshot: the tree must remain private/stable, and a hostile writer
        // that restores metadata may still race the check.
        FinalState finalState = new FinalState();
        verifyFinalState(root, "", 0, scan, finalState);
        if (!finalState.files.equals(scan.seenFiles)
                || !finalState.directories.equals(scan.seenDirectories)) {
            throw new IOException("Árvore do runtime mudou durante a verificação.");
        }
        return new Report(manifest.runtimeId, manifest.javaMajor, scan.seenFiles.size(),
                manifest.components.size(), scan.totalBytes);
    }

    /**
     * Integration point for the existing session-authenticated RuntimeRegistry. Call on a worker
     * thread; select() rechecks the registered tree before this independent strict inventory pass.
     * Manifest failure revokes only in-memory registry authorization; installed files are untouched.
     */
    public static RegisteredReport inspectRegistered(RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, RuntimeDependencyManifest manifest) {
        if (registry == null) return RegisteredReport.failed(runtimeId, "Registro de runtimes ausente.");
        synchronized (registry) {
            final RuntimeRegistry.Entry entry;
            try {
                entry = registry.select(runtimeId, requiredJavaMajor);
            } catch (IOException | SecurityException e) {
                return RegisteredReport.failed(runtimeId, safeMessage(e));
            }
            try {
                if (manifest == null) throw new IOException("Manifesto ausente.");
                if (!entry.id.equals(runtimeId) || entry.javaMajor != requiredJavaMajor) {
                    throw new IOException("O registro retornou outro runtime ou versão Java.");
                }
                Report report = verify(entry.javaHome, manifest, entry.id, entry.javaMajor);
                if (!entry.id.equals(report.runtimeId) || entry.javaMajor != report.javaMajor) {
                    throw new IOException("O manifesto validado pertence a outro runtime.");
                }
                return RegisteredReport.passed(entry, report);
            } catch (IOException | SecurityException e) {
                registry.revokeAfterPreflightFailure(entry.id);
                return RegisteredReport.failed(entry.id, safeMessage(e));
            }
        }
    }

    private static void scanDirectory(File directory, String relativeDirectory, int depth, Scan scan)
            throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("Árvore excede a profundidade permitida.");
        requireNonSymlink(directory, scan.root);
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("Não foi possível enumerar a árvore do runtime.");
        if (!scan.seenDirectories.add(relativeDirectory)) {
            throw new IOException("Diretório repetido durante a verificação.");
        }
        for (File child : children) {
            if (++scan.entryCount > MAX_TREE_ENTRIES) throw new IOException("Árvore contém entradas demais.");
            String name = child.getName();
            String relative = relativeDirectory.length() == 0 ? name : relativeDirectory + "/" + name;
            requireNonSymlink(child, scan.root);
            if (child.isDirectory()) {
                if (!scan.expectedDirectories.contains(relative)) {
                    throw new IOException("Diretório extra não declarado: " + relative);
                }
                scanDirectory(child, relative, depth + 1, scan);
            } else if (child.isFile()) {
                RuntimeDependencyManifest.FileEntry expected = scan.expected.get(relative);
                if (expected == null) throw new IOException("Arquivo extra não declarado: " + relative);
                if (!scan.seenFiles.add(relative)) throw new IOException("Arquivo duplicado no inventário.");
                long length = child.length();
                if (length < 0 || length > MAX_TREE_BYTES - scan.totalBytes) {
                    throw new IOException("Árvore excede o limite de bytes.");
                }
                scan.totalBytes += length;
                FileSnapshot snapshot = hashStableFile(child, scan.root, length);
                if (!constantTimeEquals(expected.sha256, snapshot.sha256)) {
                    throw new IOException("SHA-256 divergente: " + relative);
                }
                scan.snapshots.put(relative, snapshot);
            } else {
                throw new IOException("Entrada não regular ou link inválido: " + relative);
            }
        }
    }

    private static void requireNonSymlink(File file, File root) throws IOException {
        File absolute = file.getAbsoluteFile();
        File canonical = file.getCanonicalFile();
        if (!absolute.equals(canonical) || !insideOrEqual(root, canonical)) {
            throw new IOException("Link simbólico ou caminho fora da raiz recusado.");
        }
    }

    private static FileSnapshot hashStableFile(File file, File root, long initialLength) throws IOException {
        long initialModified = file.lastModified();
        MessageDigest digest = sha256();
        InputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[32768];
            int count;
            long read = 0;
            while ((count = input.read(buffer)) != -1) {
                read += count;
                if (read > initialLength || read > MAX_TREE_BYTES) {
                    throw new IOException("Arquivo mudou durante a verificação.");
                }
                digest.update(buffer, 0, count);
            }
            if (read != initialLength) throw new IOException("Arquivo mudou durante a verificação.");
        } finally {
            input.close();
        }
        requireNonSymlink(file, root);
        if (!file.isFile() || file.length() != initialLength || file.lastModified() != initialModified) {
            throw new IOException("Arquivo mudou durante a verificação.");
        }
        return new FileSnapshot(initialLength, initialModified, toHex(digest.digest()));
    }

    private static void verifyFinalState(File directory, String relativeDirectory, int depth,
            Scan scan, FinalState state) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("Árvore excede a profundidade permitida.");
        requireNonSymlink(directory, scan.root);
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("Não foi possível reenumerar a árvore do runtime.");
        if (!state.directories.add(relativeDirectory)) {
            throw new IOException("Diretório repetido durante a verificação.");
        }
        for (File child : children) {
            if (++state.entryCount > MAX_TREE_ENTRIES) {
                throw new IOException("Árvore contém entradas demais.");
            }
            String name = child.getName();
            String relative = relativeDirectory.length() == 0 ? name : relativeDirectory + "/" + name;
            requireNonSymlink(child, scan.root);
            if (child.isDirectory()) {
                if (!scan.expectedDirectories.contains(relative)) {
                    throw new IOException("Diretório extra durante a verificação: " + relative);
                }
                verifyFinalState(child, relative, depth + 1, scan, state);
            } else if (child.isFile()) {
                FileSnapshot expected = scan.snapshots.get(relative);
                if (expected == null || !state.files.add(relative)) {
                    throw new IOException("Arquivo extra ou repetido durante a verificação: " + relative);
                }
                if (child.length() != expected.length || child.lastModified() != expected.lastModified) {
                    throw new IOException("Arquivo mudou durante a verificação: " + relative);
                }
                requireNonSymlink(child, scan.root);
            } else {
                throw new IOException("Entrada não regular ou link inválido: " + relative);
            }
        }
    }

    private static boolean insideOrEqual(File root, File candidate) {
        String base = root.getPath();
        String path = candidate.getPath();
        return path.equals(base) || path.startsWith(base.endsWith(File.separator)
                ? base : base + File.separator);
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 indisponível.");
        }
    }

    private static String toHex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 255;
            result[i * 2] = digits[value >>> 4];
            result[i * 2 + 1] = digits[value & 15];
        }
        return new String(result);
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null || left.length() != right.length()) return false;
        int difference = 0;
        for (int i = 0; i < left.length(); i++) difference |= left.charAt(i) ^ right.charAt(i);
        return difference == 0;
    }

    private static String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.length() == 0 ? "Pré-voo do manifesto falhou." : message;
    }

    private static final class Scan {
        final Map<String, RuntimeDependencyManifest.FileEntry> expected;
        final Set<String> expectedDirectories;
        final Set<String> seenFiles = new HashSet<String>();
        final Set<String> seenDirectories = new HashSet<String>();
        final Map<String, FileSnapshot> snapshots = new HashMap<String, FileSnapshot>();
        final File root;
        int entryCount;
        long totalBytes;
        Scan(Map<String, RuntimeDependencyManifest.FileEntry> expected,
                Set<String> expectedDirectories, File root) {
            this.expected = expected;
            this.expectedDirectories = expectedDirectories;
            this.root = root;
        }
    }

    private static final class FileSnapshot {
        final long length;
        final long lastModified;
        final String sha256;
        FileSnapshot(long length, long lastModified, String sha256) {
            this.length = length;
            this.lastModified = lastModified;
            this.sha256 = sha256;
        }
    }

    private static final class FinalState {
        final Set<String> files = new HashSet<String>();
        final Set<String> directories = new HashSet<String>();
        int entryCount;
    }

    /** A successful report says only that hashes and inventory matched at inspection. */
    public static final class Report {
        public final String runtimeId;
        public final int javaMajor;
        public final int matchedFiles;
        public final int matchedComponents;
        public final long matchedBytes;
        /** True means hashes/inventory matched; it does not authenticate the manifest. */
        public final boolean manifestMatched;

        private Report(String runtimeId, int javaMajor, int files, int components, long bytes) {
            this.runtimeId = runtimeId;
            this.javaMajor = javaMajor;
            this.matchedFiles = files;
            this.matchedComponents = components;
            this.matchedBytes = bytes;
            this.manifestMatched = files > 0 && components > 0;
        }
    }

    /** Registry integration result; false reports never expose paths for loading. */
    public static final class RegisteredReport {
        public final RuntimeRegistry.Entry registeredEntry;
        public final Report manifestReport;
        public final String problem;
        public final boolean manifestMatched;

        private RegisteredReport(RuntimeRegistry.Entry entry, Report report, String problem) {
            this.registeredEntry = entry;
            this.manifestReport = report;
            this.problem = problem;
            this.manifestMatched = entry != null && report != null && report.manifestMatched;
        }
        private static RegisteredReport passed(RuntimeRegistry.Entry entry, Report report) {
            return new RegisteredReport(entry, report, null);
        }
        private static RegisteredReport failed(String id, String problem) {
            return new RegisteredReport(null, null, problem);
        }
    }
}
