package br.com.nexuslauncher.runtime;

import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;
import br.com.nexuslauncher.game.runtime.VerifiedRuntimeInstaller;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.security.MessageDigest;

/** JDK 8 host tests for the registry-to-isolated-JLI gate; no Android SDK or native loading. */
public final class RegisteredJliLaunchGateHostSelfTest {
    private static final String ARCHIVE_SHA = repeat('a', 64);
    private static int assertions;

    private RegisteredJliLaunchGateHostSelfTest() { }

    public static void main(String[] args) throws Exception {
        testArgumentEncodingLimits();
        testJavaLayouts(8, "lib/aarch64/jli/libjli.so");
        testJavaLayouts(8, "jre/lib/aarch64/jli/libjli.so");
        testJavaLayouts(17, "lib/libjli.so");
        testJavaLayouts(21, "lib/libjli.so");
        testJavaLayouts(25, "lib/libjli.so");
        testMissingJliBlocksGate();
        testManifestIsMandatoryAndMismatchRevokes();
        testWrongDigestAndInvalidArgumentsFailClosed();
        System.out.println("RegisteredJliLaunchGateHostSelfTest: PASS (" + assertions + " assertions)");
    }

    private static void testArgumentEncodingLimits() throws Exception {
        RegisteredJliLaunchGate.validateArguments(new String[] {"java", repeat('a', 65532)});
        RegisteredJliLaunchGate.validateArguments(new String[] {"java", repeat('a', 65530), "é"});
        RegisteredJliLaunchGate.validateArguments(new String[] {"java", repeat('a', 65528), "😀"});
        RegisteredJliLaunchGate.validateArguments(new String[] {"java", "✓", "😀", ""});
        expectFailure(new Action() { @Override public void run() throws Exception {
            RegisteredJliLaunchGate.validateArguments(new String[] {"java", repeat('a', 65533)});
        }}, "combined UTF-8 payload above 65536 bytes rejected");
        expectFailure(new Action() { @Override public void run() throws Exception {
            RegisteredJliLaunchGate.validateArguments(new String[] {"java", repeat('a', 65531), "é"});
        }}, "multibyte payload counted by UTF-8 bytes");
        expectFailure(new Action() { @Override public void run() throws Exception {
            RegisteredJliLaunchGate.validateArguments(new String[] {"java", "arg\u0000bad"});
        }}, "embedded NUL rejected");
        expectFailure(new Action() { @Override public void run() throws Exception {
            RegisteredJliLaunchGate.validateArguments(new String[] {"java", "\ud800"});
        }}, "unpaired high surrogate rejected");
        expectFailure(new Action() { @Override public void run() throws Exception {
            RegisteredJliLaunchGate.validateArguments(new String[] {"java", "\udc00"});
        }}, "unpaired low surrogate rejected");
        expectFailure(new Action() { @Override public void run() throws Exception {
            RegisteredJliLaunchGate.validateArguments(new String[] {"java", "\ud800x"});
        }}, "invalid surrogate pair rejected");
    }

    private static void testJavaLayouts(int major, String jliRelativePath) throws Exception {
        File root = temp("layout-" + major);
        try {
            String id = "java-" + major + "-layout";
            File home = new File(root, id);
            mkdirs(new File(home, "bin"));
            // Do not create an empty lib/server directory for Java 8 layouts: the strict
            // manifest inventories directories through declared files and rejects empty extras.
            File jli = new File(home, jliRelativePath);
            mkdirs(jli.getParentFile());
            write(new File(home, "release"), ("JAVA_VERSION=\"" + version(major) + "\"\n").getBytes("UTF-8"));
            File java = new File(home, "bin/java");
            write(java, elf(2, 183));
            if (!java.setExecutable(true, false) && !java.canExecute()) throw new IOException("chmod failed");
            String jvmRelativePath = major == 8
                    ? (jliRelativePath.startsWith("jre/")
                            ? "jre/lib/aarch64/server/libjvm.so" : "lib/aarch64/server/libjvm.so")
                    : "lib/server/libjvm.so";
            File jvm = new File(home, jvmRelativePath);
            mkdirs(jvm.getParentFile());
            write(jvm, elf(3, 183));
            write(jli, elf(3, 183));

            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            registry.registerVerified(installResult(id, home, major));
            String trustedJliDigest = sha256(jli);
            RuntimeDependencyManifest manifest = runtimeManifest(home, id, major, null);
            String[] suppliedArguments = new String[] {java.getCanonicalPath(), "Main"};
            RegisteredJliLaunchGate.LaunchSpec spec = RegisteredJliLaunchGate.prepare(registry,
                    id, major, trustedJliDigest, suppliedArguments, manifest);
            check(spec.home.equals(home.getCanonicalFile()), "Java " + major + " home selected");
            check(spec.libJli.equals(jli.getCanonicalFile()),
                    "Java " + major + " layout hands off the discovered libjli path");
            check(spec.digest.equals(trustedJliDigest), "Java " + major + " keeps the libjli digest");
            check(spec.libJvm.equals(jvm.getCanonicalFile()),
                    "Java " + major + " passes the discovered libjvm path to the isolated service");
            check(spec.libJvmDigest.equals(sha256(jvm)),
                    "Java " + major + " pins the exact libjvm bytes for the service-side loader");
            suppliedArguments[1] = "mutated-after-prepare";
            check("Main".equals(spec.argv[1]) && spec.argv != suppliedArguments,
                    "Java " + major + " launch spec owns an immutable argv snapshot");
        } finally { deleteTree(root); }
    }

    private static void testMissingJliBlocksGate() throws Exception {
        File root = temp("missing-jli");
        try {
            String id = "java-17-no-jli";
            File home = new File(root, id);
            mkdirs(new File(home, "bin")); mkdirs(new File(home, "lib/server"));
            write(new File(home, "release"), "JAVA_VERSION=\"17.0.10\"\n".getBytes("UTF-8"));
            File java = new File(home, "bin/java");
            write(java, elf(2, 183)); java.setExecutable(true, false);
            write(new File(home, "lib/server/libjvm.so"), elf(3, 183));
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            try {
                registry.registerVerified(installResult(id, home, 17));
                throw new AssertionError("runtime without libjli must not be registered");
            } catch (IOException expected) { assertions++; }
            final RuntimeDependencyManifest manifest = runtimeManifest(home, id, 17, null);
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(registry, id, 17, repeat('b', 64),
                        new String[] {java.getCanonicalPath()}, manifest);
            }}, "missing libjli must block before service handoff");
            expectFailure(new Action() { @Override public void run() throws Exception {
                registry.select(id, 17);
            }}, "runtime without JLI never receives session authorization");
        } finally { deleteTree(root); }
    }

    private static void testManifestIsMandatoryAndMismatchRevokes() throws Exception {
        File root = temp("manifest-gate");
        try {
            final String id = "java-17-manifest";
            File home = new File(root, id);
            mkdirs(new File(home, "bin")); mkdirs(new File(home, "lib/server"));
            File jli = new File(home, "lib/libjli.so");
            mkdirs(jli.getParentFile());
            write(new File(home, "release"), "JAVA_VERSION=\"17.0.10\"\n".getBytes("UTF-8"));
            File java = new File(home, "bin/java");
            write(java, elf(2, 183)); java.setExecutable(true, false);
            write(new File(home, "lib/server/libjvm.so"), elf(3, 183));
            write(jli, elf(3, 183));

            final RuntimeRegistry missingManifestRegistry = new RuntimeRegistry(root, 35, true);
            missingManifestRegistry.registerVerified(installResult(id, home, 17));
            final String jliDigest = sha256(jli);
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(missingManifestRegistry, id, 17, jliDigest,
                        new String[] {java.getCanonicalPath()});
            }}, "legacy gate call without inventory manifest is denied");
            check(missingManifestRegistry.select(id, 17) != null,
                    "missing manifest does not revoke registry authorization");

            final RuntimeRegistry mismatchRegistry = new RuntimeRegistry(root, 35, true);
            mismatchRegistry.registerVerified(installResult(id, home, 17));
            final RuntimeDependencyManifest wrongManifest = runtimeManifest(home, id, 17, "lib/libjli.so");
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(mismatchRegistry, id, 17, jliDigest,
                        new String[] {java.getCanonicalPath()}, wrongManifest);
            }}, "manifest hash mismatch blocks gate");
            expectFailure(new Action() { @Override public void run() throws Exception {
                mismatchRegistry.select(id, 17);
            }}, "manifest mismatch revokes registry authorization");
        } finally { deleteTree(root); }
    }

    private static void testWrongDigestAndInvalidArgumentsFailClosed() throws Exception {
        File root = temp("digest-gate");
        try {
            String id = "java-17-digest";
            File home = new File(root, id);
            mkdirs(new File(home, "bin")); mkdirs(new File(home, "lib/server"));
            File jli = new File(home, "jre/lib/aarch64/jli/libjli.so");
            mkdirs(jli.getParentFile());
            write(new File(home, "release"), "JAVA_VERSION=\"17.0.10\"\n".getBytes("UTF-8"));
            File java = new File(home, "bin/java");
            write(java, elf(2, 183)); java.setExecutable(true, false);
            write(new File(home, "lib/server/libjvm.so"), elf(3, 183));
            write(jli, elf(3, 183));
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            registry.registerVerified(installResult(id, home, 17));
            final String actual = sha256(jli);
            final RuntimeDependencyManifest manifest = runtimeManifest(home, id, 17, null);
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(registry, id, 17, ARCHIVE_SHA,
                        new String[] {java.getCanonicalPath()}, manifest);
            }}, "source archive hash must not stand in for libjli hash");
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(registry, id, 17, repeat('0', 64),
                        new String[] {java.getCanonicalPath()}, manifest);
            }}, "incorrect libjli hash rejected");
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(registry, id, 17, actual,
                        new String[] {new File(home, "bin/other-java").getPath()}, manifest);
            }}, "argv[0] outside selected runtime rejected");
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(registry, id, 17, actual,
                        new String[] {java.getCanonicalPath(), "bad\u0000arg"}, manifest);
            }}, "NUL argument rejected before binding");
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(registry, id, 11, actual,
                        new String[] {java.getCanonicalPath()}, manifest);
            }}, "unsupported Java major rejected before registry selection");
            expectFailure(new Action() { @Override public void run() throws Exception {
                RegisteredJliLaunchGate.prepare(registry, null, 17, actual,
                        new String[] {java.getCanonicalPath()}, manifest);
            }}, "null runtime id rejected as a checked gate failure");
            check(registry.select(id, 17) != null,
                    "invalid request metadata does not revoke the registered runtime");
        } finally { deleteTree(root); }
    }

    private static RuntimeDependencyManifest runtimeManifest(File home, String id, int major,
            String wrongHashPath) throws Exception {
        StringBuilder text = new StringBuilder(RuntimeDependencyManifest.HEADER).append('\n')
                .append("runtime\t").append(id).append('\t').append(major).append('\n')
                .append("component\topenjdk\n");
        appendManifestFiles(home.getCanonicalFile(), home.getCanonicalFile(), wrongHashPath, text);
        return RuntimeDependencyManifest.parse(text.toString());
    }

    private static void appendManifestFiles(File root, File directory, String wrongHashPath,
            StringBuilder text) throws Exception {
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("Cannot list synthetic test runtime.");
        java.util.Arrays.sort(children, new java.util.Comparator<File>() {
            @Override public int compare(File left, File right) { return left.getName().compareTo(right.getName()); }
        });
        for (File child : children) {
            if (child.isDirectory()) {
                appendManifestFiles(root, child, wrongHashPath, text);
            } else if (child.isFile()) {
                String rootPrefix = root.getPath() + File.separator;
                String relative = child.getCanonicalPath().substring(rootPrefix.length())
                        .replace(File.separatorChar, '/');
                String digest = relative.equals(wrongHashPath) ? repeat('0', 64) : sha256(child);
                text.append("file\topenjdk\t").append(relative).append('\t').append(digest).append('\n');
            } else {
                throw new IOException("Unexpected synthetic test runtime entry.");
            }
        }
    }

    private static VerifiedRuntimeInstaller.InstallResult installResult(String id, File home, int major)
            throws Exception {
        Constructor<?> constructor = VerifiedRuntimeInstaller.InstallResult.class
                .getDeclaredConstructor(String.class, File.class, int.class, String.class);
        constructor.setAccessible(true);
        return (VerifiedRuntimeInstaller.InstallResult) constructor.newInstance(id, home, major, ARCHIVE_SHA);
    }

    private static String version(int major) {
        return major == 8 ? "1.8.0_402" : major == 17 ? "17.0.10" : major == 21 ? "21.0.2" : "25.0.1";
    }

    private static byte[] elf(int type, int machine) {
        byte[] bytes = new byte[176];
        bytes[0] = 0x7f; bytes[1] = 'E'; bytes[2] = 'L'; bytes[3] = 'F';
        bytes[4] = 2; bytes[5] = 1; bytes[6] = 1;
        put16(bytes, 16, type); put16(bytes, 18, machine); put32(bytes, 20, 1);
        put64(bytes, 32, 64); put16(bytes, 52, 64); put16(bytes, 54, 56); put16(bytes, 56, 2);
        put32(bytes, 64, 1); put64(bytes, 72, 0); put64(bytes, 96, bytes.length); put64(bytes, 104, bytes.length);
        put32(bytes, 120, 2); put64(bytes, 128, 0); put64(bytes, 152, 16); put64(bytes, 160, 16);
        return bytes;
    }
    private static void put16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) value; bytes[offset + 1] = (byte) (value >>> 8);
    }
    private static void put32(byte[] bytes, int offset, long value) {
        for (int i = 0; i < 4; i++) bytes[offset + i] = (byte) (value >>> (8 * i));
    }
    private static void put64(byte[] bytes, int offset, long value) {
        for (int i = 0; i < 8; i++) bytes[offset + i] = (byte) (value >>> (8 * i));
    }
    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        java.io.FileInputStream input = new java.io.FileInputStream(file);
        try { byte[] buffer = new byte[8192]; int count; while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count); }
        finally { input.close(); }
        StringBuilder out = new StringBuilder();
        for (byte value : digest.digest()) out.append(String.format("%02x", value & 255));
        return out.toString();
    }
    private static File temp(String name) throws IOException {
        File file = File.createTempFile("nexus-jli-gate-" + name, ".tmp");
        if (!file.delete() || !file.mkdir()) throw new IOException("temp directory failed");
        return file;
    }
    private static void mkdirs(File file) throws IOException {
        if (!file.isDirectory() && !file.mkdirs()) throw new IOException("mkdir failed: " + file);
    }
    private static void write(File file, byte[] bytes) throws IOException {
        FileOutputStream output = new FileOutputStream(file);
        try { output.write(bytes); } finally { output.close(); }
    }
    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }
    private static String repeat(char value, int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }
    private static void expectFailure(Action action, String message) throws Exception {
        try { action.run(); } catch (IOException expected) { assertions++; return; }
        throw new AssertionError(message);
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        assertions++;
    }
    private interface Action { void run() throws Exception; }
}
