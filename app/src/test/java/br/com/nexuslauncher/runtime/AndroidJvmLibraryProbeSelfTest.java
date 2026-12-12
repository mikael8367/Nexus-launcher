package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;

/** Pure-Java checks for the trust gate; optional argument runs native host-JVM symbol smoke test. */
public final class AndroidJvmLibraryProbeSelfTest {
    private AndroidJvmLibraryProbeSelfTest() { }

    public static void main(String[] args) throws Exception {
        testDigestGate();
        if (args.length > 0) {
            testNativeProbe(new File(args[0]));
            testNativeUsesVerifiedDescriptor(new File(args[0]));
        }
        if (args.length > 1) testNativeRejectsMissingSymbols(new File(args[1]));
        if (args.length > 2) testNativeRejectsInvalidElf(new File(args[2]));
        if (args.length > 3) testNativeRejectsMissingCreatedVms(new File(args[3]));
        if (args.length > 0) testHostLibrarySearchPath();
        System.out.println("AndroidJvmLibraryProbeSelfTest: OK");
    }

    private static void testDigestGate() throws Exception {
        File directory = createTempDirectory();
        final File fake = new File(directory, "libjvm.so");
        FileOutputStream output = new FileOutputStream(fake);
        try { output.write(new byte[] {1, 2, 3, 4, 5}); }
        finally { output.close(); }
        final String digest = sha256(fake);
        AndroidJvmLibraryProbe.ValidatedArtifact valid =
                AndroidJvmLibraryProbe.validateArtifact(fake, digest.toUpperCase(java.util.Locale.US));
        check(valid.canonicalFile.equals(fake.getCanonicalFile()), "canonical file");
        check(digest.equals(valid.sha256), "validated digest");
        expectIOException(new IoAction() {
            @Override public void run() throws IOException {
                AndroidJvmLibraryProbe.validateArtifact(fake, repeat('0', 64));
            }
        }, "digest mismatch");
        expectIOException(new IoAction() {
            @Override public void run() throws IOException {
                AndroidJvmLibraryProbe.validateArtifact(fake, "not-a-digest");
            }
        }, "malformed digest");
        final File wrongName = new File(directory, "not-libjvm.so");
        check(fake.renameTo(wrongName), "rename fixture");
        expectIOException(new IoAction() {
            @Override public void run() throws IOException {
                AndroidJvmLibraryProbe.validateArtifact(wrongName, digest);
            }
        }, "wrong library name");
        delete(directory);
    }

    private static void testHostLibrarySearchPath() throws Exception {
        AndroidJvmLibraryProbe.configureLibrarySearchPath("/tmp:/usr/lib", 23);
        expectIOException(new IoAction() {
            @Override public void run() throws IOException {
                AndroidJvmLibraryProbe.configureLibrarySearchPath(repeat('x', 32769), 23);
            }
        }, "oversized linker search path");
    }

    private static void testNativeProbe(File libJvm) throws Exception {
        String digest = sha256(libJvm);
        AndroidJvmLibraryProbe.ProbeSession session =
                AndroidJvmLibraryProbe.loadValidatedLibrary(libJvm, digest);
        check(session.isOpen(), "probe open");
        check("JNI_SYMBOLS_PRESENT_NO_VM_CREATED_MAIN_NOT_CALLED".equals(session.status()),
                "probe does not claim a JVM or main");
        session.close();
        session.close();
        check(!session.isOpen(), "explicit close is idempotent");
        check("PROBE_CLOSED_NO_VM_CREATED".equals(session.status()), "closed status");
    }

    private static void testNativeUsesVerifiedDescriptor(File trustedLibrary) throws Exception {
        File directory = createTempDirectory();
        File replacement = new File(directory, "libjvm.so");
        FileOutputStream output = new FileOutputStream(replacement);
        try { output.write(new byte[] {9, 8, 7, 6, 5}); }
        finally { output.close(); }

        java.io.FileInputStream trustedInput = new java.io.FileInputStream(trustedLibrary);
        try {
            long handle = AndroidJvmLibraryProbe.nativeOpen(
                    replacement.getCanonicalPath(), trustedInput.getFD());
            check(handle > 0, "native loader must use the already verified descriptor, not replacement path");
            AndroidJvmLibraryProbe.nativeClose(handle);
        } finally {
            trustedInput.close();
            delete(directory);
        }
    }

    private static void testNativeRejectsMissingSymbols(File libJvm) throws Exception {
        try {
            AndroidJvmLibraryProbe.loadValidatedLibrary(libJvm, sha256(libJvm));
        } catch (AndroidJvmLibraryProbe.ProbeException expected) {
            check(expected.nativeErrorCode == 3, "missing JNI_CreateJavaVM error code");
            return;
        }
        throw new AssertionError("Expected rejection of library without JNI symbols");
    }

    private static void testNativeRejectsInvalidElf(File libJvm) throws Exception {
        try {
            AndroidJvmLibraryProbe.loadValidatedLibrary(libJvm, sha256(libJvm));
        } catch (AndroidJvmLibraryProbe.ProbeException expected) {
            check(expected.nativeErrorCode >= 1 && expected.nativeErrorCode <= 6,
                    "invalid ELF must be rejected by the native loader with a documented error");
            return;
        }
        throw new AssertionError("Expected rejection of malformed libjvm ELF");
    }

    private static void testNativeRejectsMissingCreatedVms(File libJvm) throws Exception {
        try {
            AndroidJvmLibraryProbe.loadValidatedLibrary(libJvm, sha256(libJvm));
        } catch (AndroidJvmLibraryProbe.ProbeException expected) {
            check(expected.nativeErrorCode >= 1 && expected.nativeErrorCode <= 6,
                    "libjvm without JNI_GetCreatedJavaVMs must be rejected by the native loader");
            return;
        }
        throw new AssertionError("Expected rejection when JNI_GetCreatedJavaVMs is missing");
    }

    private static File createTempDirectory() throws IOException {
        File f = File.createTempFile("nexus-jvm-probe", "test");
        if (!f.delete() || !f.mkdir()) throw new IOException("Could not create test directory");
        return f;
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        java.io.FileInputStream input = new java.io.FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        } finally { input.close(); }
        byte[] bytes = digest.digest();
        final char[] hex = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            result[i * 2] = hex[value >>> 4];
            result[i * 2 + 1] = hex[value & 0x0f];
        }
        return new String(result);
    }

    private static String repeat(char value, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }

    private static void expectIOException(IoAction action, String label) throws Exception {
        try { action.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError("Expected IOException: " + label);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        if (file.exists() && !file.delete()) throw new AssertionError("Could not delete test fixture");
    }

    private interface IoAction { void run() throws IOException; }
}
