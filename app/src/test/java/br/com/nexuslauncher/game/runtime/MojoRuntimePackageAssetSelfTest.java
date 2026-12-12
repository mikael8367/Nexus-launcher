package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;

/**
 * Host integration test for the real, source-pinned Java 17/21/25 Mojo ARM64 package pairs.
 * It verifies signatures and exercises XZ/TAR extraction and layout validation, but never
 * executes the extracted JVM, native libraries, JARs, or Minecraft.
 */
public final class MojoRuntimePackageAssetSelfTest {
    private static int checks;

    private MojoRuntimePackageAssetSelfTest() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Pass the repository root path.");
        File repository = new File(args[0]).getCanonicalFile();
        File packages = new File(repository, "third_party/mojolauncher-runtimes");
        File certificate = new File(packages, "cert.pem");
        check(certificate.isFile(), "pinned MojoLauncher certificate exists");

        File installRoot = Files.createTempDirectory("nexus-mojo-real-runtimes-").toFile();
        File tamperRoot = Files.createTempDirectory("nexus-mojo-tamper-root-").toFile();
        File tamperInput = Files.createTempDirectory("nexus-mojo-tamper-input-").toFile();
        File corruptCopy = new File(tamperInput, "universal-corrupt.tar.xz");
        try {
            for (int major : new int[] {17, 21, 25}) {
                File source = new File(packages, "java" + major);
                File manifest = new File(source, "version");
                File universal = new File(source, "universal.tar.xz");
                File arm64 = new File(source, "bin-arm64.tar.xz");
                check(manifest.isFile() && universal.isFile() && arm64.isFile(),
                        "Java " + major + " has manifest and both ARM64 package files");

                MojoVerifiedPairRuntimeInstaller.InstallResult result =
                        MojoVerifiedPairRuntimeInstaller.install(major, manifest, certificate,
                                universal, arm64, installRoot, null);
                File installed = new File(installRoot, "mojo-java-" + major + "-arm64");
                check(result.javaMajor == major && result.runtimeDirectory.equals(installed),
                        "Java " + major + " committed to its fixed runtime ID");
                check(result.pinnedArtifactsVerified, "Java " + major + " pair signatures verified");
                check(!result.launchable, "Java " + major + " remains non-launchable in this file-only test");
                check(new File(installed, "release").isFile(), "Java " + major + " release metadata extracted");
                check(new File(installed, "lib/modules").isFile(), "Java " + major + " modules extracted");
                check(new File(installed, "bin/java").isFile(), "Java " + major + " ARM64 launcher extracted");
                check(new File(installed, "lib/server/libjvm.so").isFile(),
                        "Java " + major + " ARM64 JVM library extracted");
                check(new File(installed, "lib/libjli.so").isFile(),
                        "Java " + major + " ARM64 JLI library extracted");
            }

            File java25 = new File(packages, "java25");
            File universal = new File(java25, "universal.tar.xz");
            Files.copy(universal.toPath(), corruptCopy.toPath());
            try (RandomAccessFile file = new RandomAccessFile(corruptCopy, "rw")) {
                long last = file.length() - 1L;
                file.seek(last);
                int original = file.read();
                file.seek(last);
                file.write(original ^ 1);
            }
            try {
                MojoVerifiedPairRuntimeInstaller.install(25, new File(java25, "version"), certificate,
                        corruptCopy, new File(java25, "bin-arm64.tar.xz"), tamperRoot, null);
                throw new AssertionError("modified Java 25 archive must fail signature verification");
            } catch (java.io.IOException expected) {
                checks++;
                check(isEmpty(tamperRoot), "tampered Java 25 archive leaves no staged or committed files");
            }
            System.out.println("MojoRuntimePackageAssetSelfTest: " + checks + " checks passed.");
        } finally {
            deleteTree(installRoot);
            deleteTree(tamperRoot);
            deleteTree(tamperInput);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static boolean isEmpty(File directory) {
        String[] children = directory.list();
        return children != null && children.length == 0;
    }

    private static void deleteTree(File file) throws Exception {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) throw new IllegalStateException("Cannot list test directory: " + file);
            for (File child : children) deleteTree(child);
        }
        if (!file.delete()) throw new IllegalStateException("Cannot delete test path: " + file);
    }
}
