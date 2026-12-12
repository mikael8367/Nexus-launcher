package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZOutputStream;

/** Host-only transaction/security tests. Fixtures contain text/empty bytes, never a real JVM. */
public final class MojoVerifiedPairRuntimeInstallerSelfTest {
    private static int checks;
    private MojoVerifiedPairRuntimeInstallerSelfTest() { }

    public static void main(String[] args) throws Exception {
        testSuccessfulTransactionAndCallbacks();
        testExistingIdIsNeverTouched();
        testExistingLockIsNeverRemoved();
        testDestinationAppearingInCallbackIsPreserved();
        testVerificationFailureRollsBack();
        testLayoutAndTraversalFailuresRollBack();
        testInvalidElfHeadersRollBack();
        testJava25AcceptedByTransaction();
        testWrongJavaMajorAndRootAliasFailClosed();
        testOversizedManifestRejected();
        System.out.println("MojoVerifiedPairRuntimeInstallerSelfTest: " + checks + " checks passed.");
    }

    private static void testSuccessfulTransactionAndCallbacks() throws Exception {
        File root = temp("success-root");
        File inputs = temp("success-inputs");
        try {
            Artifacts a = validArtifacts(inputs, 17);
            Recorder listener = new Recorder();
            MojoVerifiedPairRuntimeInstaller.InstallResult result = installFixture(17, a, root, listener);
            File installed = new File(root, "mojo-java-17-arm64");
            check(result.javaMajor == 17 && result.runtimeDirectory.equals(installed), "fixed Java 17 ID returned");
            check(!result.pinnedArtifactsVerified && !result.launchable,
                    "test-only verifier result is not misrepresented as pinned or launchable");
            check(read(new File(installed, "release")).contains("JAVA_VERSION=\"17."), "release made it to installed tree");
            check(isAarch64Header(new File(installed, "lib/server/libjvm.so")),
                    "tiny AArch64 ELF fixture present but never executed");
            check(!new File(installed, "bin/java").canExecute(), "installer never sets execute permission");
            check(listener.states.equals(asList(MojoVerifiedPairRuntimeInstaller.State.STARTING,
                    MojoVerifiedPairRuntimeInstaller.State.SNAPSHOTTING,
                    MojoVerifiedPairRuntimeInstaller.State.VERIFYING,
                    MojoVerifiedPairRuntimeInstaller.State.EXTRACTING,
                    MojoVerifiedPairRuntimeInstaller.State.VALIDATING,
                    MojoVerifiedPairRuntimeInstaller.State.COMMITTING,
                    MojoVerifiedPairRuntimeInstaller.State.INSTALLED)), "state transitions are ordered");
            check(listener.progressCount > 0, "snapshot byte progress is reported");
            check(isEmptyExcept(root, "mojo-java-17-arm64"), "commit leaves no work, stage, or lock artifacts");
            check(read(a.universal).equals(read(a.universalOriginal)), "source universal artifact unchanged");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testExistingIdIsNeverTouched() throws Exception {
        File root = temp("existing-root");
        File inputs = temp("existing-inputs");
        try {
            File destination = new File(root, "mojo-java-21-arm64");
            check(destination.mkdir(), "existing destination fixture created");
            write(new File(destination, "sentinel"), "user data");
            Artifacts a = validArtifacts(inputs, 21);
            expectFailure(() -> installFixture(21, a, root, new Recorder()), "existing runtime ID rejected");
            check(read(new File(destination, "sentinel")).equals("user data"), "existing runtime data preserved byte-for-byte");
            check(isEmptyExcept(root, "mojo-java-21-arm64"), "existing-ID rejection creates no operation files");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testExistingLockIsNeverRemoved() throws Exception {
        File root = temp("locked-root");
        File inputs = temp("locked-inputs");
        try {
            File lock = new File(root, ".mojo-verified-pair-install.lock");
            write(lock, "existing lock marker");
            Artifacts a = validArtifacts(inputs, 17);
            Recorder listener = new Recorder();
            expectFailure(() -> installFixture(17, a, root, listener), "preexisting lock blocks install");
            check(read(lock).equals("existing lock marker"), "preexisting lock content is preserved");
            check(listener.states.get(listener.states.size() - 1) == MojoVerifiedPairRuntimeInstaller.State.FAILED,
                    "lock conflict emits failure state");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testDestinationAppearingInCallbackIsPreserved() throws Exception {
        File root = temp("commit-race-root");
        File inputs = temp("commit-race-inputs");
        try {
            Artifacts a = validArtifacts(inputs, 17);
            File destination = new File(root, "mojo-java-17-arm64");
            Recorder listener = new Recorder() {
                @Override public void onStateChanged(MojoVerifiedPairRuntimeInstaller.State state) {
                    super.onStateChanged(state);
                    if (state == MojoVerifiedPairRuntimeInstaller.State.COMMITTING) {
                        check(destination.mkdir(), "callback creates late empty destination");
                    }
                }
            };
            expectFailure(() -> installFixture(17, a, root, listener), "late destination blocks commit");
            check(destination.isDirectory() && destination.list().length == 0,
                    "late empty destination is not replaced by rename");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testVerificationFailureRollsBack() throws Exception {
        File root = temp("verify-fail-root");
        File inputs = temp("verify-fail-inputs");
        try {
            Artifacts a = validArtifacts(inputs, 17);
            Recorder listener = new Recorder();
            try {
                MojoVerifiedPairRuntimeInstaller.installForTests(17, a.manifest, a.certificate,
                        a.universal, a.arm64, root, listener, (major, m, c, u, n) -> {
                            check(read(u).equals(read(a.universal)), "verifier sees snapshotted bytes");
                            throw new IOException("fixture verification rejection");
                        });
                throw new AssertionError("verification error must abort transaction");
            } catch (IOException expected) { checks++; }
            check(listener.states.get(listener.states.size() - 1) == MojoVerifiedPairRuntimeInstaller.State.FAILED,
                    "failure callback emitted");
            check(isEmpty(root), "verification failure cleans private snapshot and lock");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testLayoutAndTraversalFailuresRollBack() throws Exception {
        File root = temp("layout-fail-root");
        File inputs = temp("layout-fail-inputs");
        try {
            Artifacts badLayout = artifacts(inputs, 17, tar(entry("release", '0', bytes("JAVA_VERSION=\"21.0.1\"\n"))),
                    tar(entry("bin/java", '0', bytes("java"))));
            expectFailure(() -> installFixture(17, badLayout, root, new Recorder()), "wrong release Java version rejected");
            check(isEmpty(root), "layout failure rolls back stage and snapshots");

            Artifacts wrongElf = validArtifacts(inputs, 17);
            write(wrongElf.universal, runtimeTar(17, true));
            expectFailure(() -> installFixture(17, wrongElf, root, new Recorder()),
                    "non-AArch64 bin/java ELF is rejected");
            check(isEmpty(root), "architecture failure rolls back stage and snapshots");

            Artifacts noJli = artifacts(inputs, 17, runtimeTar(17, false),
                    xz(tar(entry("lib/", '5', new byte[0]), entry("lib/server/", '5', new byte[0]),
                            entry("lib/server/libjvm.so", '0', elf(true)))));
            expectFailure(() -> installFixture(17, noJli, root, new Recorder()), "missing JLI rejected");
            check(isEmpty(root), "missing JLI rolls back transaction");

            Artifacts traversal = artifacts(inputs, 17, runtimeTar(17, false),
                    xz(tar(entry("../escape", '0', bytes("bad")))));
            expectFailure(() -> installFixture(17, traversal, root, new Recorder()), "traversal is rejected by TAR stager");
            check(!new File(root.getParentFile(), "escape").exists(), "traversal did not write outside staging root");
            check(isEmpty(root), "TAR traversal failure rolls back transaction");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testInvalidElfHeadersRollBack() throws Exception {
        File root = temp("elf-invalid-root");
        File inputs = temp("elf-invalid-inputs");
        try {
            for (int target = 0; target < 3; target++) {
                for (int variant = 0; variant < 6; variant++) {
                    int length = new int[] {20, 24, 63, 64, 64, 64}[variant];
                    byte[] bad = java.util.Arrays.copyOf(elf(true), length);
                    if (variant == 3) bad[52] = 63;
                    if (variant == 4) bad[53] = 1;
                    if (variant == 5) bad[20] = 0;
                    byte[] javaHeader = target == 0 ? bad : elf(true);
                    byte[] jvm = target == 1 ? bad : elf(true);
                    byte[] jli = target == 2 ? bad : elf(true);
                    byte[] universal = xz(tar(entry("release", '0', bytes("JAVA_VERSION=\"17.0.1\"\nOS_ARCH=\"aarch64\"\n")),
                            entry("bin/", '5', new byte[0]), entry("bin/java", '0', javaHeader),
                            entry("lib/", '5', new byte[0]), entry("lib/modules", '0', bytes("modules-fixture"))));
                    byte[] arm = xz(tar(entry("lib/", '5', new byte[0]), entry("lib/server/", '5', new byte[0]),
                            entry("lib/server/libjvm.so", '0', jvm), entry("lib/libjli.so", '0', jli)));
                    Artifacts a = artifacts(inputs, 17, universal, arm);
                    expectFailure(() -> installFixture(17, a, root, new Recorder()), "invalid ELF header rejected");
                    check(isEmpty(root), "invalid ELF rolls back transaction");
                }
            }
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testJava25AcceptedByTransaction() throws Exception {
        File root = temp("java25-root");
        File inputs = temp("java25-inputs");
        try {
            Artifacts a = validArtifacts(inputs, 25);
            MojoVerifiedPairRuntimeInstaller.InstallResult result =
                    installFixture(25, a, root, new Recorder());
            File installed = new File(root, "mojo-java-25-arm64");
            check(result.javaMajor == 25 && result.runtimeDirectory.equals(installed),
                    "fixed Java 25 ID returned");
            check(!result.pinnedArtifactsVerified && !result.launchable,
                    "test fixture is not marked authenticated or launchable");
            check(read(new File(installed, "release")).contains("JAVA_VERSION=\\"25."),
                    "Java 25 release metadata retained");
            check(isEmptyExcept(root, "mojo-java-25-arm64"),
                    "Java 25 transaction leaves no work, stage, or lock artifacts");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static void testWrongJavaMajorAndRootAliasFailClosed() throws Exception {
        File root = temp("root-alias-target");
        File inputs = temp("root-alias-inputs");
        File alias = new File(root.getParentFile(), root.getName() + "-link");
        try {
            Artifacts a = validArtifacts(inputs, 17);
            expectIllegalArgument(() -> installFixture(18, a, root, new Recorder()), "other Java majors refused");
            try {
                Files.createSymbolicLink(alias.toPath(), root.toPath());
                expectFailure(() -> installFixture(17, a, alias, new Recorder()), "symlink trusted root refused");
            } catch (UnsupportedOperationException | IOException unsupported) {
                // Host filesystem may prohibit symlinks; the other root checks still run.
                checks++;
            }
            check(isEmpty(root), "root validation creates no artifacts");
        } finally { deleteTree(alias); deleteTree(root); deleteTree(inputs); }
    }

    private static void testOversizedManifestRejected() throws Exception {
        File root = temp("oversize-root");
        File inputs = temp("oversize-inputs");
        try {
            Artifacts a = validArtifacts(inputs, 17);
            write(a.manifest, repeat('X', MojoRuntimePackageVerifier.MAX_VERSION_BYTES + 1));
            expectFailure(() -> installFixture(17, a, root, new Recorder()), "manifest over its byte ceiling rejected");
            check(isEmpty(root), "oversize input leaves trusted root clean");
        } finally { deleteTree(root); deleteTree(inputs); }
    }

    private static MojoVerifiedPairRuntimeInstaller.InstallResult installFixture(int major,
            Artifacts a, File root, Recorder listener) throws IOException {
        return MojoVerifiedPairRuntimeInstaller.installForTests(major, a.manifest, a.certificate,
                a.universal, a.arm64, root, listener,
                (requestedMajor, m, c, universal, arm64) -> {
                    if (requestedMajor != major || read(m).length() == 0 || read(c).length() == 0
                            || !read(universal).equals(read(a.universal)) || !read(arm64).equals(read(a.arm64))) {
                        throw new IOException("snapshot fixture mismatch");
                    }
                    return new MojoVerifiedPairRuntimeInstaller.Outcome("fixture-universal", "fixture-arm64", false);
                });
    }

    private static Artifacts validArtifacts(File directory, int major) throws Exception {
        return artifacts(directory, major, runtimeTar(major, false),
                xz(tar(entry("./", '5', new byte[0]), entry("./lib/", '5', new byte[0]),
                        entry("./lib/server/", '5', new byte[0]),
                        entry("./lib/server/libjvm.so", '0', elf(true)),
                        entry("./lib/libjli.so", '0', elf(true)))));
    }

    private static byte[] runtimeTar(int major, boolean bad) throws Exception {
        String release = "JAVA_VERSION=\"" + major + ".0.1\"\nOS_ARCH=\"aarch64\"\n";
        return xz(tar(entry("release", '0', bytes(release)), entry("bin/", '5', new byte[0]),
                entry("bin/java", '0', elf(!bad)), entry("lib/", '5', new byte[0]),
                entry("lib/modules", '0', bytes("modules-fixture"))));
    }

    private static byte[] elf(boolean aarch64) {
        byte[] header = new byte[64];
        header[0] = 0x7f; header[1] = 'E'; header[2] = 'L'; header[3] = 'F';
        header[4] = 2; header[5] = 1; header[6] = 1;
        header[16] = 3; header[18] = (byte) (aarch64 ? 183 : 62);
        header[20] = 1; header[52] = 64;
        return header;
    }

    private static boolean isAarch64Header(File file) throws IOException {
        byte[] bytes = Files.readAllBytes(file.toPath());
        return bytes.length >= 20 && bytes[0] == 0x7f && bytes[4] == 2
                && bytes[5] == 1 && (bytes[18] & 255) == 183;
    }

    private static Artifacts artifacts(File directory, int major, byte[] universal, byte[] arm64)
            throws Exception {
        File manifest = new File(directory, "version");
        File certificate = new File(directory, "cert.pem");
        File universalFile = new File(directory, "universal.tar.xz");
        File arm64File = new File(directory, "bin-arm64.tar.xz");
        write(manifest, "fixture version " + major);
        write(certificate, "fixture certificate");
        write(universalFile, universal);
        write(arm64File, arm64);
        return new Artifacts(manifest, certificate, universalFile, arm64File, new File(directory, "universal-original"));
    }

    private static byte[] xz(byte[] data) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (XZOutputStream out = new XZOutputStream(bytes, new LZMA2Options(0))) { out.write(data); }
        return bytes.toByteArray();
    }

    private static byte[] tar(Entry... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Entry entry : entries) {
            byte[] header = new byte[512];
            put(header, 0, 100, entry.name);
            put(header, 100, 8, "0000644\0");
            put(header, 108, 8, "0000000\0");
            put(header, 116, 8, "0000000\0");
            put(header, 124, 12, octal(entry.data.length, 11) + "\0");
            put(header, 136, 12, "00000000000\0");
            for (int i = 148; i < 156; i++) header[i] = (byte) ' ';
            header[156] = (byte) entry.type;
            put(header, 257, 6, "ustar ");
            put(header, 263, 2, " \0");
            long checksum = 0;
            for (byte value : header) checksum += value & 255;
            put(header, 148, 8, octal(checksum, 6) + "\0 ");
            out.write(header);
            out.write(entry.data);
            int padding = (512 - entry.data.length % 512) % 512;
            out.write(new byte[padding]);
        }
        out.write(new byte[1024]);
        return out.toByteArray();
    }

    private static Entry entry(String name, char type, byte[] data) { return new Entry(name, type, data); }
    private static byte[] bytes(String value) throws IOException { return value.getBytes("US-ASCII"); }
    private static String octal(long value, int width) throws IOException {
        String digits = Long.toOctalString(value);
        if (digits.length() > width) throw new IOException("fixture numeric field too wide");
        StringBuilder result = new StringBuilder();
        for (int i = digits.length(); i < width; i++) result.append('0');
        return result.append(digits).toString();
    }
    private static void put(byte[] target, int offset, int max, String value) throws IOException {
        byte[] bytes = value.getBytes("US-ASCII");
        if (bytes.length > max) throw new IOException("fixture field too wide");
        System.arraycopy(bytes, 0, target, offset, bytes.length);
    }
    private static File temp(String prefix) throws IOException { return Files.createTempDirectory("nexus-" + prefix).toFile(); }
    private static void write(File file, String data) throws IOException { write(file, data.getBytes("UTF-8")); }
    private static void write(File file, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(data); }
    }
    private static String read(File file) throws IOException { return new String(Files.readAllBytes(file.toPath()), "UTF-8"); }
    private static String repeat(char c, int count) { char[] chars = new char[count]; java.util.Arrays.fill(chars, c); return new String(chars); }
    private static boolean isEmpty(File directory) { String[] files = directory.list(); return files != null && files.length == 0; }
    private static boolean isEmptyExcept(File directory, String only) {
        String[] names = directory.list();
        if (names == null || names.length != 1) return false;
        return only.equals(names[0]);
    }
    private static List<MojoVerifiedPairRuntimeInstaller.State> asList(MojoVerifiedPairRuntimeInstaller.State... states) {
        List<MojoVerifiedPairRuntimeInstaller.State> result = new ArrayList<>();
        java.util.Collections.addAll(result, states); return result;
    }
    private static void expectFailure(ThrowingRunnable action, String label) throws Exception {
        try { action.run(); throw new AssertionError(label); }
        catch (IOException expected) { checks++; }
    }
    private static void expectIllegalArgument(ThrowingRunnable action, String label) throws Exception {
        try { action.run(); throw new AssertionError(label); }
        catch (IllegalArgumentException expected) { checks++; }
    }
    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }
    private static void deleteTree(File file) throws IOException {
        if (file == null) return;
        File absolute = file.getAbsoluteFile();
        if (!absolute.equals(file.getCanonicalFile())) {
            Files.deleteIfExists(file.toPath());
            return;
        }
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        Files.deleteIfExists(file.toPath());
    }
    private interface ThrowingRunnable { void run() throws Exception; }
    private static class Recorder implements MojoVerifiedPairRuntimeInstaller.Listener {
        final List<MojoVerifiedPairRuntimeInstaller.State> states = new ArrayList<>();
        int progressCount;
        @Override public void onStateChanged(MojoVerifiedPairRuntimeInstaller.State state) { states.add(state); }
        @Override public void onProgress(MojoVerifiedPairRuntimeInstaller.Progress progress) { progressCount++; }
    }
    private static final class Entry {
        final String name; final char type; final byte[] data;
        Entry(String name, char type, byte[] data) { this.name = name; this.type = type; this.data = data; }
    }
    private static final class Artifacts {
        final File manifest, certificate, universal, arm64, universalOriginal;
        Artifacts(File manifest, File certificate, File universal, File arm64, File universalOriginal) {
            this.manifest = manifest; this.certificate = certificate; this.universal = universal;
            this.arm64 = arm64; this.universalOriginal = universalOriginal;
            try { write(universalOriginal, read(universal)); } catch (IOException e) { throw new RuntimeException(e); }
        }
    }
}
