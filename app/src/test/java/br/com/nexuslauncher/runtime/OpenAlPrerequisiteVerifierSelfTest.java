package br.com.nexuslauncher.runtime;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;

/** Self-contained host attack/regression tests for OpenAlPrerequisiteVerifier. */
public final class OpenAlPrerequisiteVerifierSelfTest {
    private static final String[] FILES = new String[] {
        "third_party/openal/libopenal-arm64-v8a.so",
        "third_party/openal/openal-soft-1.24.3-source.tar.gz",
        "third_party/openal/OpenAL-Oboe-b15f5e39-source.tar.gz",
        "third_party/licenses/OpenAL-Soft-LGPL-2.0.txt",
        "third_party/licenses/OpenAL-Soft-PFFFT-BSD.txt",
        "third_party/licenses/OpenAL-Soft-fmt-MIT.txt",
        "third_party/licenses/OpenAL-Oboe-Apache-2.0.txt"
    };

    private OpenAlPrerequisiteVerifierSelfTest() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new AssertionError("expected repository root argument");
        Path repository = Paths.get(args[0]).toAbsolutePath().normalize();
        checkReady(OpenAlPrerequisiteVerifier.verify(repository.toFile()), "checked-in artifact set");

        Path temporary = Files.createTempDirectory("openal-prerequisite-selftest-");
        try {
            Path fixture = temporary.resolve("fixture");
            copyFixture(repository, fixture);
            checkReady(OpenAlPrerequisiteVerifier.verify(fixture.toFile()), "clean fixture");

            Path so = fixture.resolve(FILES[0]);
            try (RandomAccessFile file = new RandomAccessFile(so.toFile(), "rw")) {
                file.seek(0L);
                file.write(0); // Same-length corruption must fail both the digest and ELF checks.
            }
            checkFailure(fixture, "SHA-256 mismatch", "same-length native corruption hash");
            checkFailure(fixture, "invalid ELF magic", "same-length native corruption ELF");
            restore(repository, fixture, FILES[0]);
            checkReady(OpenAlPrerequisiteVerifier.verify(fixture.toFile()), "restored after same-length corruption");

            Path missing = fixture.resolve(FILES[1]);
            Files.delete(missing);
            checkFailure(fixture, "openal-soft-1.24.3-source.tar.gz", "missing file");
            restore(repository, fixture, FILES[1]);
            checkReady(OpenAlPrerequisiteVerifier.verify(fixture.toFile()), "restored fixture");

            Path sourceArchive = fixture.resolve(FILES[2]);
            try (FileChannel channel = FileChannel.open(sourceArchive, StandardOpenOption.WRITE)) {
                channel.truncate(128);
            }
            checkFailure(fixture, "size mismatch", "truncated source archive");
            restore(repository, fixture, FILES[2]);

            try (RandomAccessFile file = new RandomAccessFile(so.toFile(), "rw")) {
                file.seek(18L);
                file.write(3); // EM_386, not EM_AARCH64=183.
                file.write(0);
            }
            checkFailure(fixture, "ELF machine is not AArch64", "wrong ELF architecture");
            restore(repository, fixture, FILES[0]);

            try (RandomAccessFile file = new RandomAccessFile(so.toFile(), "rw")) {
                file.seek(20L);
                file.write(2); // e_version must be EV_CURRENT=1.
            }
            checkFailure(fixture, "ELF header version is not current", "invalid ELF header version");
            restore(repository, fixture, FILES[0]);

            try (RandomAccessFile file = new RandomAccessFile(so.toFile(), "rw")) {
                file.seek(52L);
                file.write(0); // e_ehsize is 64 for ELF64.
                file.write(0);
            }
            checkFailure(fixture, "ELF64 header size is not 64 bytes", "invalid ELF header size");
            restore(repository, fixture, FILES[0]);

            try (RandomAccessFile file = new RandomAccessFile(so.toFile(), "rw")) {
                file.setLength(8L);
            }
            checkFailure(fixture, "truncated ELF header", "short ELF header");
            restore(repository, fixture, FILES[0]);

            try (RandomAccessFile file = new RandomAccessFile(so.toFile(), "rw")) {
                file.setLength(2L * 1024 * 1024 + 1);
            }
            checkFailure(fixture, "exceeds safety limit", "oversized native");
            restore(repository, fixture, FILES[0]);

            try (RandomAccessFile file = new RandomAccessFile(sourceArchive.toFile(), "rw")) {
                file.setLength(8L * 1024 * 1024 + 1);
            }
            checkFailure(fixture, "exceeds safety limit", "oversized source archive");
            restore(repository, fixture, FILES[2]);

            Files.delete(so);
            Files.createSymbolicLink(so, repository.resolve(FILES[0]));
            checkFailure(fixture, "symbolic link", "symlinked native");
            checkNoFollowOpenRejects(so);
            Files.delete(so);
            restore(repository, fixture, FILES[0]);

            Path openalDirectory = fixture.resolve("third_party/openal");
            Path movedDirectory = fixture.resolve("third_party/openal-real");
            Files.move(openalDirectory, movedDirectory);
            Files.createSymbolicLink(openalDirectory, movedDirectory.getFileName());
            checkFailure(fixture, "symbolic link component", "symlinked artifact directory");
            Files.delete(openalDirectory);
            Files.move(movedDirectory, openalDirectory);
            checkReady(OpenAlPrerequisiteVerifier.verify(fixture.toFile()), "restored after directory symlink test");

            Path rootAlias = temporary.resolve("root-alias");
            Files.createSymbolicLink(rootAlias, fixture);
            checkFailure(rootAlias, "unsafe or unavailable repository root", "symlinked repository root");

            System.out.println("PASS: valid set, missing/truncated/corrupt artifacts, ELF architecture, "
                    + "native/source size limits, final/ancestor/root symlink attacks; no OpenAL code loaded.");
        } finally {
            deleteTree(temporary);
        }
    }

    private static void copyFixture(Path sourceRoot, Path destinationRoot) throws IOException {
        for (String relative : FILES) {
            Path destination = destinationRoot.resolve(relative);
            Files.createDirectories(destination.getParent());
            Files.copy(sourceRoot.resolve(relative), destination, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    private static void restore(Path sourceRoot, Path fixtureRoot, String relative) throws IOException {
        Path destination = fixtureRoot.resolve(relative);
        Files.deleteIfExists(destination);
        Files.copy(sourceRoot.resolve(relative), destination, StandardCopyOption.COPY_ATTRIBUTES);
    }

    private static void checkNoFollowOpenRejects(Path path) throws Exception {
        java.lang.reflect.Method opener = OpenAlPrerequisiteVerifier.class
                .getDeclaredMethod("openNoFollow", java.io.File.class);
        opener.setAccessible(true);
        try {
            java.io.InputStream input = (java.io.InputStream) opener.invoke(null, path.toFile());
            input.close();
            throw new AssertionError("no-follow opener followed a final symlink");
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (!(e.getCause() instanceof IOException)) throw e;
        }
    }

    private static void checkReady(OpenAlPrerequisiteVerifier.VerificationResult result, String label) {
        if (!result.isReady()) throw new AssertionError(label + " unexpectedly failed: " + result.getFailures());
        if (result.getCheckedArtifactCount() != FILES.length) {
            throw new AssertionError(label + " checked " + result.getCheckedArtifactCount() + " artifacts");
        }
    }

    private static void checkFailure(Path root, String expectedText, String label) {
        OpenAlPrerequisiteVerifier.VerificationResult result = OpenAlPrerequisiteVerifier.verify(root.toFile());
        if (result.isReady() || !contains(result.getFailures(), expectedText)) {
            throw new AssertionError(label + " did not fail precisely; expected '" + expectedText
                    + "', got " + result.getFailures());
        }
    }

    private static boolean contains(List<String> messages, String fragment) {
        for (String message : messages) if (message.contains(fragment)) return true;
        return false;
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(root)) {
            java.nio.file.DirectoryStream<Path> children = Files.newDirectoryStream(root);
            try {
                for (Path child : children) deleteTree(child);
            } finally {
                children.close();
            }
        }
        Files.deleteIfExists(root);
    }
}
