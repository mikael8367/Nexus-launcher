package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.List;

/** Standalone JDK 8 tests for the registered-runtime static preflight; no SDK, network, or native code. */
public final class RegisteredRuntimeLibraryPreflightSelfTest {
    private static final String ID = "java-17-preflight";
    private static final String SHA = repeat('b', 64);
    private static int assertions;

    private RegisteredRuntimeLibraryPreflightSelfTest() { }

    public static void main(String[] args) throws Exception {
        testRegisteredRuntimePassesAndDiscoveryDoesNot();
        testMissingAndAmbiguousJliRejected();
        testMalformedAndWrongArchitectureJliRejected();
        testSymlinkedJliCannotBeRegistered();
        testRegistryDetectsPostRegistrationMutation();
        testMalformedProgramHeadersAndRevocation();
        testRegistrationFailureDoesNotLeaveTrust();
        testApiAndPathGates();
        System.out.println("RegisteredRuntimeLibraryPreflightSelfTest: PASS (" + assertions + " assertions)");
    }

    private static void testRegisteredRuntimePassesAndDiscoveryDoesNot() throws Exception {
        File root = temp("good");
        try {
            File home = makeRuntime(root, ID, true);
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            RegisteredRuntimeLibraryPreflight.RegistrationReport registration =
                    RegisteredRuntimeLibraryPreflight.registerAndInspect(registry, result(home));
            RuntimeRegistry.Entry entry = registration.registeredEntry;
            RegisteredRuntimeLibraryPreflight.Report report = registration.preflight;
            check(entry.validatedForUse && report.artifactsValidated, "installed runtime registers and passes static preflight");
            check("libjli.so".equals(report.libjli.getName()), "libjli candidate selected");
            check("libjvm.so".equals(report.libjvm.getName()), "registered libjvm selected");
            check(report.sourceArchiveSha256.equals(SHA), "archive digest carried through registration");
            check(report.launchStatus().contains("NOT_LAUNCHABLE"), "positive preflight explicitly is not launchable");

            RuntimeRegistry discoveryOnly = new RuntimeRegistry(root, 35, true);
            List<RuntimeRegistry.Entry> discovered = discoveryOnly.discover();
            check(discovered.size() == 1 && !discovered.get(0).validatedForUse,
                    "filesystem discovery is not authorization");
            RegisteredRuntimeLibraryPreflight.Report denied =
                    RegisteredRuntimeLibraryPreflight.inspect(discoveryOnly, ID, 17);
            check(!denied.artifactsValidated && !denied.problems.isEmpty(),
                    "discovery-only runtime cannot pass handoff preflight");
        } finally { deleteTree(root); }
    }

    private static void testMissingAndAmbiguousJliRejected() throws Exception {
        File missingRoot = temp("missing-jli");
        try {
            File home = makeRuntime(missingRoot, ID, false);
            RuntimeRegistry registry = new RuntimeRegistry(missingRoot, 35, true);
            try {
                registry.registerVerified(result(home));
                throw new AssertionError("runtime without libjli must not be registered");
            } catch (IOException expected) { assertions++; }
            check(registry.snapshot().isEmpty(), "missing libjli never receives registry authorization");
            RegisteredRuntimeLibraryPreflight.Report report =
                    RegisteredRuntimeLibraryPreflight.inspect(registry, ID, 17);
            check(!report.artifactsValidated && !report.problems.isEmpty(),
                    "missing libjli remains blocked at handoff");
        } finally { deleteTree(missingRoot); }

        File ambiguousRoot = temp("ambiguous-jli");
        try {
            File home = makeRuntime(ambiguousRoot, ID, true);
            File second = new File(home, "jre/lib/aarch64/jli/libjli.so");
            mkdirs(second.getParentFile());
            write(second, elf(3, 183));
            RuntimeRegistry registry = new RuntimeRegistry(ambiguousRoot, 35, true);
            try {
                registry.registerVerified(result(home));
                throw new AssertionError("ambiguous libjli must not be registered");
            } catch (IOException expected) { assertions++; }
            check(registry.snapshot().isEmpty(), "ambiguous libjli never receives registry authorization");
        } finally { deleteTree(ambiguousRoot); }
    }

    private static void testMalformedAndWrongArchitectureJliRejected() throws Exception {
        for (int kind = 0; kind < 2; kind++) {
            File root = temp(kind == 0 ? "truncated-jli" : "wrong-abi-jli");
            try {
                File home = makeRuntime(root, ID, true);
                File jli = new File(home, "lib/jli/libjli.so");
                if (kind == 0) write(jli, new byte[] {0x7f, 'E', 'L', 'F'});
                else write(jli, elf(3, 62));
                RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
                try {
                    registry.registerVerified(result(home));
                    throw new AssertionError("invalid libjli must not be registered");
                } catch (IOException expected) { assertions++; }
                check(registry.snapshot().isEmpty(),
                        kind == 0 ? "truncated ELF does not receive trust" : "non-AArch64 library does not receive trust");
            } finally { deleteTree(root); }
        }
    }

    private static void testSymlinkedJliCannotBeRegistered() throws Exception {
        File root = temp("symlink-jli");
        File outside = temp("outside-jli");
        try {
            File home = makeRuntime(root, ID, true);
            File outsideJli = new File(outside, "libjli.so");
            write(outsideJli, elf(3, 183));
            File inHome = new File(home, "lib/jli/libjli.so");
            check(inHome.delete(), "remove ordinary libjli for symlink fixture");
            try { Files.createSymbolicLink(inHome.toPath(), outsideJli.toPath()); }
            catch (UnsupportedOperationException e) { return; }
            catch (IOException e) { return; }
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            try {
                registry.registerVerified(result(home));
                throw new AssertionError("symlinked library must not register");
            } catch (IOException expected) { assertions++; }
            check(outsideJli.isFile(), "symlink rejection does not delete or modify external file");
        } finally { deleteTree(root); deleteTree(outside); }
    }

    private static void testRegistryDetectsPostRegistrationMutation() throws Exception {
        File root = temp("tamper");
        try {
            File home = makeRuntime(root, ID, true);
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            registry.registerVerified(result(home));
            write(new File(home, "lib/jli/libjli.so"), elf(3, 183, (byte) 7));
            RegisteredRuntimeLibraryPreflight.Report report =
                    RegisteredRuntimeLibraryPreflight.inspect(registry, ID, 17);
            check(!report.artifactsValidated && !report.problems.isEmpty(),
                    "tree fingerprint recheck rejects mutation before artifact preflight");
        } finally { deleteTree(root); }
    }

    private static void testMalformedProgramHeadersAndRevocation() throws Exception {
        for (int kind = 0; kind < 5; kind++) {
            File root = temp("bad-phdr-" + kind);
            try {
                File home = makeRuntime(root, ID, true);
                File jli = new File(home, "lib/jli/libjli.so");
                byte[] malformed = elf(3, 183);
                if (kind == 0) put32(malformed, 120, 0); // PT_DYNAMIC missing
                else if (kind == 1) put64(malformed, 32, Long.MAX_VALUE); // unrepresentable e_phoff
                else if (kind == 2) put64(malformed, 72, Long.MAX_VALUE); // unrepresentable p_offset
                else if (kind == 3) put64(malformed, 104, 1); // PT_LOAD p_memsz < p_filesz
                else put16(malformed, 54, 64); // wrong e_phentsize
                write(jli, malformed);
                RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
                registry.registerVerified(result(home));
                RegisteredRuntimeLibraryPreflight.Report report =
                        RegisteredRuntimeLibraryPreflight.inspect(registry, ID, 17);
                check(!report.artifactsValidated && !report.problems.isEmpty(),
                        "malformed ELF program-header case " + kind + " rejected");
                try { registry.select(ID, 17); throw new AssertionError("failed preflight retained trust"); }
                catch (IOException expected) { assertions++; }
                check(jli.isFile(), "preflight failure leaves installed artifact untouched");
            } finally { deleteTree(root); }
        }

        File root = temp("bad-jvm");
        try {
            File home = makeRuntime(root, ID, true);
            byte[] malformedJvm = elf(3, 183);
            put16(malformedJvm, 54, 64); // registry checks the ABI header, preflight checks full table
            write(new File(home, "lib/server/libjvm.so"), malformedJvm);
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            registry.registerVerified(result(home));
            RegisteredRuntimeLibraryPreflight.Report report =
                    RegisteredRuntimeLibraryPreflight.inspect(registry, ID, 17);
            check(!report.artifactsValidated && contains(report.problems, "libjvm.so"),
                    "wrong-architecture libjvm rejected by preflight");
            try { registry.select(ID, 17); throw new AssertionError("invalid libjvm retained trust"); }
            catch (IOException expected) { assertions++; }
        } finally { deleteTree(root); }
    }

    private static void testRegistrationFailureDoesNotLeaveTrust() throws Exception {
        File root = temp("register-fail");
        try {
            File home = makeRuntime(root, ID, false);
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            try {
                RegisteredRuntimeLibraryPreflight.registerAndInspect(registry, result(home));
                throw new AssertionError("runtime without JLI must fail registration");
            } catch (IOException expected) { assertions++; }
            check(home.isDirectory(), "failed registration does not delete installed runtime");
            check(registry.snapshot().isEmpty(), "failed registration does not leave trust");
        } finally { deleteTree(root); }
    }

    private static void testApiAndPathGates() throws Exception {
        File root = temp("api-gate");
        try {
            File home = makeRuntime(root, ID, true);
            RuntimeRegistry oldApi = new RuntimeRegistry(root, 22, true);
            try {
                oldApi.registerVerified(result(home));
                throw new AssertionError("API 22 registration accepted");
            } catch (IOException expected) { assertions++; }
            check(!RegisteredRuntimeLibraryPreflight.inspect(oldApi, ID, 17).artifactsValidated,
                    "API below 23 cannot pass preflight");
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            RegisteredRuntimeLibraryPreflight.Report escaped =
                    RegisteredRuntimeLibraryPreflight.inspect(registry, "../" + ID, 17);
            check(!escaped.artifactsValidated && !escaped.problems.isEmpty(),
                    "path-like runtime ID cannot be selected or escape root");
        } finally { deleteTree(root); }
    }

    private static File makeRuntime(File root, String id, boolean withJli) throws Exception {
        File home = new File(root, id);
        mkdirs(new File(home, "bin"));
        mkdirs(new File(home, "lib/server"));
        write(new File(home, "release"), "JAVA_VERSION=\"17.0.10\"\n".getBytes("UTF-8"));
        File java = new File(home, "bin/java");
        write(java, elf(2, 183));
        if (!java.setExecutable(true, false) && !java.canExecute()) throw new IOException("chmod failed");
        write(new File(home, "lib/server/libjvm.so"), elf(3, 183));
        if (withJli) {
            File jli = new File(home, "lib/jli/libjli.so");
            mkdirs(jli.getParentFile());
            write(jli, elf(3, 183));
        }
        return home;
    }

    private static VerifiedRuntimeInstaller.InstallResult result(File home) throws Exception {
        Constructor<?> constructor = VerifiedRuntimeInstaller.InstallResult.class
                .getDeclaredConstructor(String.class, File.class, int.class, String.class);
        constructor.setAccessible(true);
        return (VerifiedRuntimeInstaller.InstallResult) constructor.newInstance(ID, home, 17, SHA);
    }

    /** Minimal valid ELF64 LE AArch64 ET_DYN image with one in-bounds PT_LOAD. */
    private static byte[] elf(int type, int machine) { return elf(type, machine, (byte) 0); }
    private static byte[] elf(int type, int machine, byte marker) {
        byte[] bytes = new byte[176];
        bytes[0] = 0x7f; bytes[1] = 'E'; bytes[2] = 'L'; bytes[3] = 'F';
        bytes[4] = 2; bytes[5] = 1; bytes[6] = 1;
        put16(bytes, 16, type); put16(bytes, 18, machine); put32(bytes, 20, 1);
        put64(bytes, 32, 64); put16(bytes, 52, 64); put16(bytes, 54, 56); put16(bytes, 56, 2);
        put32(bytes, 64, 1); put64(bytes, 72, 0); put64(bytes, 96, bytes.length); put64(bytes, 104, bytes.length);
        put32(bytes, 120, 2); put64(bytes, 128, 0); put64(bytes, 152, 16); put64(bytes, 160, 16);
        bytes[175] = marker;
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
    private static boolean contains(List<String> messages, String fragment) {
        for (String message : messages) if (message.toLowerCase(java.util.Locale.ROOT).contains(fragment.toLowerCase(java.util.Locale.ROOT))) return true;
        return false;
    }
    private static File temp(String name) throws IOException {
        File dir = File.createTempFile("nexus-preflight-" + name, "");
        if (!dir.delete() || !dir.mkdir()) throw new IOException("Could not create temp directory");
        return dir;
    }
    private static void mkdirs(File dir) throws IOException {
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Could not create " + dir);
    }
    private static void write(File file, byte[] bytes) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory()) mkdirs(parent);
        FileOutputStream output = new FileOutputStream(file);
        try { output.write(bytes); } finally { output.close(); }
    }
    private static String repeat(char c, int count) {
        StringBuilder value = new StringBuilder(count);
        while (count-- > 0) value.append(c);
        return value.toString();
    }
    private static void check(boolean value, String label) {
        assertions++;
        if (!value) throw new AssertionError(label);
    }
    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (!file.delete()) throw new AssertionError("Could not delete test fixture: " + file);
    }
}
