package br.com.nexuslauncher.game.validation;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Standalone Java 8 regression tests; run this class with assertions enabled or disabled. */
public final class ArtifactIntegrityAuditorSelfTest {
    private ArtifactIntegrityAuditorSelfTest() { }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("nexus-artifact-audit-");
        File root = temp.resolve("game").toFile();
        check(root.mkdir(), "create game root");
        try {
            testValidAssetAndLibrary(root);
            testFailureClassification(root);
            testDuplicateAndCancellation(root);
            testMetadataRejectionAndMidAuditCancellation(root);
            testSymlinkRejected(temp, root);
            System.out.println("ArtifactIntegrityAuditorSelfTest: PASS (5 test groups)");
        } finally {
            deleteTree(temp.toFile());
        }
    }

    private static void testValidAssetAndLibrary(File root) throws Exception {
        byte[] assetBytes = bytes("verified asset bytes");
        String assetHash = sha1(assetBytes);
        String assetPath = "assets/objects/" + assetHash.substring(0, 2) + "/" + assetHash;
        write(new File(root, assetPath), assetBytes);

        byte[] libraryBytes = bytes("verified library bytes");
        String libraryHash = sha1(libraryBytes);
        String libraryPath = "libraries/org/example/demo/1.0/demo-1.0.jar";
        write(new File(root, libraryPath), libraryBytes);

        List<ArtifactIntegrityAuditor.Artifact> artifacts = Arrays.asList(
                artifact(ArtifactIntegrityAuditor.Kind.ASSET, assetPath, assetHash,
                        assetBytes.length, "https://resources.download.minecraft.net/"
                                + assetHash.substring(0, 2) + "/" + assetHash),
                artifact(ArtifactIntegrityAuditor.Kind.LIBRARY, libraryPath, libraryHash,
                        libraryBytes.length, "https://libraries.minecraft.net/" + libraryPath));
        ArtifactIntegrityAuditor.AuditReport report = auditor(root).audit(artifacts, null);
        check(report.allVerified(), "valid manifest asset and library verify");
        check(report.results.size() == 2 && report.count(ArtifactIntegrityAuditor.Status.VERIFIED) == 2,
                "both artifact results returned");
        check(report.expectedBytes == assetBytes.length + libraryBytes.length,
                "expected byte total is reported");
        check(Arrays.equals(assetBytes, Files.readAllBytes(new File(root, assetPath).toPath())),
                "audit leaves installed bytes unchanged");
    }

    private static void testFailureClassification(File root) throws Exception {
        String wrongSizeContent = "abc";
        String mismatchContent = "bad";
        write(new File(root, "libraries/org/test/size.jar"), bytes(wrongSizeContent));
        write(new File(root, "libraries/org/test/hash.jar"), bytes(mismatchContent));
        String expected = sha1(bytes("good"));
        String missingHash = sha1(bytes("missing"));
        List<ArtifactIntegrityAuditor.Artifact> artifacts = new ArrayList<ArtifactIntegrityAuditor.Artifact>();
        artifacts.add(artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                "libraries/org/test/size.jar", sha1(bytes(wrongSizeContent)), 4,
                "https://libraries.minecraft.net/size.jar"));
        artifacts.add(artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                "libraries/org/test/hash.jar", expected, mismatchContent.length(),
                "https://libraries.minecraft.net/hash.jar"));
        artifacts.add(artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                "libraries/org/test/not-installed.jar", missingHash, 7,
                "https://libraries.minecraft.net/not-installed.jar"));
        artifacts.add(artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                "../outside.jar", expected, 4, "https://libraries.minecraft.net/outside.jar"));
        artifacts.add(artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                "libraries/org/test/untrusted.jar", expected, 4,
                "https://evil.invalid/untrusted.jar"));
        ArtifactIntegrityAuditor.AuditReport report = auditor(root).audit(artifacts, null);
        check(status(report, 0) == ArtifactIntegrityAuditor.Status.WRONG_SIZE,
                "size mismatch detected before hashing");
        check(status(report, 1) == ArtifactIntegrityAuditor.Status.HASH_MISMATCH,
                "SHA-1 mismatch detected");
        check(status(report, 2) == ArtifactIntegrityAuditor.Status.MISSING,
                "missing artifact detected");
        check(status(report, 3) == ArtifactIntegrityAuditor.Status.INVALID_PATH,
                "path traversal rejected");
        check(status(report, 4) == ArtifactIntegrityAuditor.Status.INVALID_METADATA,
                "non-official library source rejected");
        check(!report.allVerified(), "any failed artifact prevents allVerified");
    }

    private static void testDuplicateAndCancellation(File root) throws Exception {
        byte[] content = bytes("one library");
        String path = "libraries/org/test/duplicate.jar";
        String hash = sha1(content);
        write(new File(root, path), content);
        ArtifactIntegrityAuditor.Artifact first = artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                path, hash, content.length, "https://libraries.minecraft.net/duplicate.jar");
        ArtifactIntegrityAuditor.AuditReport duplicate = auditor(root).audit(
                Arrays.asList(first, first), null);
        check(status(duplicate, 0) == ArtifactIntegrityAuditor.Status.VERIFIED
                        && status(duplicate, 1) == ArtifactIntegrityAuditor.Status.DUPLICATE_PATH,
                "repeated manifest path is not silently accepted");

        ArtifactIntegrityAuditor.AuditReport cancelled = auditor(root).audit(
                Arrays.asList(first), new ArtifactIntegrityAuditor.Cancellation() {
                    @Override public boolean isCancelled() { return true; }
                });
        check(cancelled.cancelled && !cancelled.isComplete() && !cancelled.allVerified()
                && cancelled.results.isEmpty(), "pre-cancel stops before file access");
    }

    private static void testMetadataRejectionAndMidAuditCancellation(File root) throws Exception {
        byte[] content = bytes("cancel this audit");
        String hash = sha1(content);
        String assetUrl = "https://resources.download.minecraft.net/" + hash.substring(0, 2)
                + "/" + hash;
        List<ArtifactIntegrityAuditor.Artifact> invalid = Arrays.asList(
                artifact(ArtifactIntegrityAuditor.Kind.LIBRARY, "libraries/org/test/bad.jar",
                        "not-a-sha1", content.length, "https://libraries.minecraft.net/bad.jar"),
                artifact(ArtifactIntegrityAuditor.Kind.ASSET,
                        "assets/objects/" + (hash.startsWith("00") ? "01" : "00") + "/" + hash,
                        hash, content.length, assetUrl),
                artifact(ArtifactIntegrityAuditor.Kind.LIBRARY, "libraries/org/test/huge.jar",
                        hash, ArtifactIntegrityAuditor.MAX_LIBRARY_BYTES + 1,
                        "https://libraries.minecraft.net/huge.jar"),
                artifact(ArtifactIntegrityAuditor.Kind.LIBRARY, "libraries/org/test/http.jar",
                        hash, content.length, "http://libraries.minecraft.net/http.jar"));
        ArtifactIntegrityAuditor.AuditReport rejected = auditor(root).audit(invalid, null);
        for (int i = 0; i < rejected.results.size(); i++)
            check(status(rejected, i) == (i == 1 ? ArtifactIntegrityAuditor.Status.INVALID_PATH
                            : ArtifactIntegrityAuditor.Status.INVALID_METADATA),
                    "malformed metadata rejected at index " + i);

        String path = "libraries/org/test/cancel.jar";
        write(new File(root, path), content);
        final int[] checks = {0};
        ArtifactIntegrityAuditor.AuditReport cancelled = auditor(root).audit(
                Arrays.asList(artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                        path, hash, content.length, "https://libraries.minecraft.net/cancel.jar")),
                new ArtifactIntegrityAuditor.Cancellation() {
                    @Override public boolean isCancelled() { return ++checks[0] >= 2; }
                });
        check(cancelled.cancelled && status(cancelled, 0) == ArtifactIntegrityAuditor.Status.CANCELLED,
                "cancellation during streamed verification is surfaced");
    }

    private static void testSymlinkRejected(Path temp, File root) throws Exception {
        Path outside = temp.resolve("outside");
        Files.createDirectories(outside);
        Path protectedFile = outside.resolve("secret.jar");
        Files.write(protectedFile, bytes("outside"));
        Path link = root.toPath().resolve("linked-libraries");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            System.out.println("  symlink case skipped: " + e.getClass().getSimpleName());
            return;
        }
        byte[] content = bytes("outside");
        ArtifactIntegrityAuditor.Artifact linked = artifact(ArtifactIntegrityAuditor.Kind.LIBRARY,
                "linked-libraries/secret.jar", sha1(content), content.length,
                "https://libraries.minecraft.net/secret.jar");
        ArtifactIntegrityAuditor.AuditReport report = auditor(root).audit(Arrays.asList(linked), null);
        check(status(report, 0) == ArtifactIntegrityAuditor.Status.SYMBOLIC_LINK,
                "symlinked parent rejected");
        check(Files.exists(protectedFile), "auditing symlink never changes outside file");
    }

    private static ArtifactIntegrityAuditor auditor(File root) throws IOException {
        return new ArtifactIntegrityAuditor(root);
    }

    private static ArtifactIntegrityAuditor.Artifact artifact(ArtifactIntegrityAuditor.Kind kind,
            String path, String hash, long size, String url) {
        return new ArtifactIntegrityAuditor.Artifact(kind, path, hash, size, url);
    }

    private static ArtifactIntegrityAuditor.Status status(
            ArtifactIntegrityAuditor.AuditReport report, int index) {
        return report.results.get(index).status;
    }

    private static byte[] bytes(String value) throws Exception { return value.getBytes("UTF-8"); }

    private static String sha1(byte[] content) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(content);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int value = digest[i] & 0xff;
            out[2 * i] = hex[value >>> 4];
            out[2 * i + 1] = hex[value & 15];
        }
        return new String(out);
    }

    private static void write(File file, byte[] content) throws IOException {
        File parent = file.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())
            throw new IOException("Could not create test directory " + parent);
        FileOutputStream output = new FileOutputStream(file);
        try { output.write(content); } finally { output.close(); }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void deleteTree(File file) throws IOException {
        if (!file.exists() && !java.nio.file.Files.isSymbolicLink(file.toPath())) return;
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) {
            if (!file.delete()) throw new IOException("Could not delete test symlink");
            return;
        }
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (!file.delete()) throw new IOException("Could not delete test file " + file);
    }
}
