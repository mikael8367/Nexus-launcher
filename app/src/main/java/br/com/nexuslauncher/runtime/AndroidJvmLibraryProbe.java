package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Narrow Android JNI bridge for loading a caller-validated libjvm and checking its invocation ABI.
 * It deliberately does NOT create a second JVM, invoke Java main, or launch Minecraft.
 *
 * The expected SHA-256 must come from a source the caller independently trusts. This class hashes
 * and loads the same open file descriptor, preventing a pathname replacement between verification
 * and dlopen. A digest copied from the same untrusted file is not an authenticity check. Keep the
 * file and its complete native dependency closure in private, immutable app storage: dlopen executes
 * ELF constructors and does not authenticate DT_NEEDED dependencies.
 */
public final class AndroidJvmLibraryProbe {
    private static volatile boolean nativeLoaded;
    private static final int ERROR_INVALID_LIBRARY = 1;
    private static final int ERROR_LOAD_FAILED = 2;
    private static final int ERROR_MISSING_CREATE_VM = 3;
    private static final int ERROR_MISSING_DEFAULT_ARGS = 4;
    private static final int ERROR_INTERNAL = 5;
    private static final int ERROR_MISSING_CREATED_VMS = 6;

    private AndroidJvmLibraryProbe() { }

    /**
     * Updates Bionic's linker search path before libjvm/libjli are opened. Android 7+ requires
     * the linker updater exported by libdl; unavailable updater APIs fail closed.
     */
    public static void configureLibrarySearchPath(String searchPath, int sdkLevel) throws IOException {
        if (searchPath == null || searchPath.length() == 0 || searchPath.length() > 32768
                || sdkLevel < 23 || searchPath.indexOf('\\u0000') >= 0) {
            throw new IOException("O caminho de bibliotecas do runtime é inválido.");
        }
        ensureNativeLoaded();
        int result = nativeConfigureLibrarySearchPath(searchPath, sdkLevel);
        if (result != 0) {
            throw new IOException(result == -2
                    ? "O atualizador do linker Android não está disponível."
                    : "Não foi possível configurar o caminho de bibliotecas do runtime.");
        }
    }

    private static synchronized void ensureNativeLoaded() throws IOException {
        if (nativeLoaded) return;
        try {
            System.loadLibrary("nexus_jvm_probe");
            nativeLoaded = true;
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("A ponte JNI do aplicativo não está disponível.", error);
        }
    }

    /**
     * Hash-checks before any runtime native code is loaded, then dlopen()s libjvm and checks for
     * JNI_CreateJavaVM, JNI_GetDefaultJavaVMInitArgs and JNI_GetCreatedJavaVMs. It never calls these symbols directly.
     */
    public static ProbeSession loadValidatedLibrary(File libJvm, String independentlyTrustedSha256)
            throws IOException {
        File canonical = validatePath(libJvm, independentlyTrustedSha256);
        ProbeSession session = null;
        try (FileInputStream input = new FileInputStream(canonical)) {
            String actual = sha256(input);
            if (!constantTimeEquals(actual, independentlyTrustedSha256.toLowerCase(Locale.US))) {
                throw new IOException("O SHA-256 de libjvm não corresponde ao valor confiável fornecido.");
            }

            ensureNativeLoaded();

            // Keep this descriptor open through dlopen. Native code consumes this exact inode,
            // not a second pathname lookup that could race with the digest check.
            long result = nativeOpen(canonical.getPath(), input.getFD());
            if (result <= 0) {
                int code = (int) -result;
                throw new ProbeException(code, describeError(code));
            }
            session = new ProbeSession(result);
            return session;
        } catch (IOException e) {
            // A close failure after successful dlopen must not strand a native handle.
            if (session != null) session.close();
            throw e;
        }
    }

    static ValidatedArtifact validateArtifact(File libJvm, String expectedSha256) throws IOException {
        File canonical = validatePath(libJvm, expectedSha256);
        String actual = sha256(canonical);
        if (!constantTimeEquals(actual, expectedSha256.toLowerCase(Locale.US))) {
            throw new IOException("O SHA-256 de libjvm não corresponde ao valor confiável fornecido.");
        }
        return new ValidatedArtifact(canonical, actual);
    }

    private static File validatePath(File libJvm, String expectedSha256) throws IOException {
        if (libJvm == null || expectedSha256 == null
                || !expectedSha256.matches("[0-9a-fA-F]{64}")) {
            throw new IOException("Arquivo libjvm e SHA-256 confiável são obrigatórios.");
        }
        File canonical = libJvm.getCanonicalFile();
        if (!libJvm.getAbsoluteFile().equals(canonical)) {
            throw new IOException("Links simbólicos não são permitidos para libjvm.so.");
        }
        if (!canonical.isFile() || !"libjvm.so".equals(canonical.getName())
                || canonical.length() <= 0 || !canonical.canRead()) {
            throw new IOException("O caminho não é um arquivo libjvm.so legível.");
        }
        return canonical;
    }

    private static String sha256(File file) throws IOException {
        FileInputStream input = new FileInputStream(file);
        try {
            return sha256(input);
        } finally {
            input.close();
        }
    }

    private static String sha256(FileInputStream input) throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 não está disponível.", e);
        }
        byte[] buffer = new byte[32768];
        int count;
        while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        byte[] bytes = digest.digest();
        final char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = hex[value >>> 4];
            out[i * 2 + 1] = hex[value & 0x0f];
        }
        return new String(out);
    }

    private static boolean constantTimeEquals(String left, String right) {
        int difference = left.length() ^ right.length();
        int count = Math.min(left.length(), right.length());
        for (int i = 0; i < count; i++) difference |= left.charAt(i) ^ right.charAt(i);
        return difference == 0;
    }

    private static String describeError(int code) {
        switch (code) {
            case ERROR_INVALID_LIBRARY: return "O arquivo libjvm não passou nas verificações nativas.";
            case ERROR_LOAD_FAILED: return "O carregador Android não conseguiu carregar libjvm.";
            case ERROR_MISSING_CREATE_VM: return "JNI_CreateJavaVM não foi exportado por libjvm.";
            case ERROR_MISSING_DEFAULT_ARGS: return "JNI_GetDefaultJavaVMInitArgs não foi exportado por libjvm.";
            case ERROR_MISSING_CREATED_VMS: return "JNI_GetCreatedJavaVMs não foi exportado por libjvm.";
            default: return "Falha interna ao inspecionar a ABI de libjvm.";
        }
    }

    static native int nativeConfigureLibrarySearchPath(String searchPath, int sdkLevel);
    static native long nativeOpen(String canonicalPath, java.io.FileDescriptor verifiedFile);
    static native void nativeClose(long handle);

    /** Holds a loaded, symbol-checked library until the caller explicitly closes it. */
    public static final class ProbeSession implements AutoCloseable {
        private final long handle;
        private boolean closed;

        private ProbeSession(long handle) { this.handle = handle; }

        /** No Java VM was created; this reports only the result of the native symbol check. */
        public synchronized String status() {
            return closed ? "PROBE_CLOSED_NO_VM_CREATED"
                    : "JNI_SYMBOLS_PRESENT_NO_VM_CREATED_MAIN_NOT_CALLED";
        }

        public synchronized boolean isOpen() { return !closed; }

        /** Explicitly releases this dlopen reference; no JVM shutdown is implied. */
        @Override public synchronized void close() {
            if (!closed) {
                nativeClose(handle);
                closed = true;
            }
        }
    }

    static final class ValidatedArtifact {
        final File canonicalFile;
        final String sha256;
        ValidatedArtifact(File canonicalFile, String sha256) {
            this.canonicalFile = canonicalFile;
            this.sha256 = sha256;
        }
    }

    public static final class ProbeException extends IOException {
        public final int nativeErrorCode;
        ProbeException(int code, String message) {
            super(message);
            this.nativeErrorCode = code;
        }
    }
}
