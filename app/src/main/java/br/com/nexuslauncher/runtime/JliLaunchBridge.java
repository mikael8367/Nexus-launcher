package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Low-level JLI_Launch bridge. Call only from AndroidJliLaunchService's dedicated process.
 * Loading libjli executes native constructors; expectedSha256 must come from an independent,
 * trusted source. This class does not enable or initiate launch by itself.
 */
final class JliLaunchBridge {
    private static final long NATIVE_ERROR_LIMIT = (long) Integer.MIN_VALUE;
    private static volatile boolean loaded;

    private JliLaunchBridge() { }

    /** Hashes and loads the same open file descriptor; argv[0] must be the matching bin/java. */
    static int launch(File libJli, String expectedSha256, String[] argv) throws IOException {
        validate(libJli, expectedSha256, argv);
        File canonical = libJli.getCanonicalFile();
        try (FileInputStream input = new FileInputStream(canonical)) {
            String actual = sha256(input);
            if (!constantTimeEquals(actual, expectedSha256.toLowerCase(Locale.US))) {
                throw new IOException("O SHA-256 confiável de libjli não confere.");
            }
            ensureNativeLoaded();
            long result = nativeLaunch(canonical.getPath(), input.getFD(), argv);
            if (result < NATIVE_ERROR_LIMIT) {
                throw new IOException("O carregador nativo recusou libjli (código "
                        + (int) (result - Long.MIN_VALUE) + ").");
            }
            return (int) result;
        }
    }

    private static synchronized void ensureNativeLoaded() throws IOException {
        if (loaded) return;
        try {
            System.loadLibrary("nexus_jvm_probe");
            loaded = true;
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("A ponte nativa do Nexus Launcher não está disponível.");
        }
    }

    static void validate(File library, String digest, String[] argv) throws IOException {
        if (library == null || digest == null || !digest.matches("(?i)[0-9a-f]{64}")) {
            throw new IOException("libjli e um SHA-256 confiável são obrigatórios.");
        }
        File canonical = library.getCanonicalFile();
        // Never follow a mutable symlink in a runtime tree. The caller supplies a canonical,
        // absolute runtime path; reject a changed link rather than hashing/loading its target.
        if (!library.getAbsoluteFile().equals(canonical)) {
            throw new IOException("Links simbólicos não são permitidos para libjli.so.");
        }
        if (!canonical.isFile() || !canonical.canRead() || canonical.length() == 0
                || !"libjli.so".equals(canonical.getName())) {
            throw new IOException("O arquivo selecionado não é um libjli.so legível.");
        }
        validateArguments(argv);
    }

    /** Validates exactly the UTF-8 byte representation built by the native bridge. */
    static void validateArguments(String[] argv) throws IOException {
        if (argv == null || argv.length == 0 || argv.length > 256 || argv[0] == null
                || argv[0].length() == 0) {
            throw new IOException("A lista de argumentos JLI é inválida.");
        }
        long totalBytes = 0;
        for (String argument : argv) {
            long argumentBytes = utf8PayloadBytes(argument);
            if (argumentBytes > 65536L - totalBytes) {
                throw new IOException("Os argumentos JLI excedem o limite permitido.");
            }
            totalBytes += argumentBytes;
        }
    }

    private static long utf8PayloadBytes(String value) throws IOException {
        if (value == null) throw invalidArgument();
        long bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char unit = value.charAt(i);
            if (unit == '\u0000') throw invalidArgument();
            if (unit >= '\ud800' && unit <= '\udbff') {
                if (i + 1 >= value.length()) throw invalidArgument();
                char low = value.charAt(++i);
                if (low < '\udc00' || low > '\udfff') throw invalidArgument();
                bytes += 4;
            } else if (unit >= '\udc00' && unit <= '\udfff') {
                throw invalidArgument();
            } else if (unit <= 0x7f) {
                bytes++;
            } else if (unit <= 0x7ff) {
                bytes += 2;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    private static IOException invalidArgument() {
        return new IOException("A lista de argumentos JLI contém um valor inválido.");
    }

    private static String sha256(FileInputStream input) throws IOException {
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 indisponível."); }
        byte[] buffer = new byte[32768];
        int count;
        while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        byte[] bytes = digest.digest();
        char[] hex = "0123456789abcdef".toCharArray();
        char[] output = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 255;
            output[i * 2] = hex[value >>> 4];
            output[i * 2 + 1] = hex[value & 15];
        }
        return new String(output);
    }

    private static boolean constantTimeEquals(String left, String right) {
        int difference = left.length() ^ right.length();
        for (int i = 0; i < left.length(); i++) difference |= left.charAt(i) ^ right.charAt(i);
        return difference == 0;
    }

    /**
     * Changes the current working directory of the isolated JLI process. Android's Os wrapper
     * does not expose chdir() on all supported SDK stubs, so use the JNI library already loaded
     * for JLI.
     */
    static void changeWorkingDirectory(File directory) throws IOException {
        if (directory == null) throw new IOException("Diretório de trabalho ausente.");
        File canonical = directory.getCanonicalFile();
        if (!directory.isAbsolute() || !directory.getAbsoluteFile().equals(canonical)
                || !canonical.isDirectory()) {
            throw new IOException("Diretório de trabalho não canônico ou indisponível.");
        }
        ensureNativeLoaded();
        int error = nativeChangeWorkingDirectory(canonical.getPath());
        if (error != 0) {
            throw new IOException("Não foi possível alterar o diretório de trabalho do Minecraft (errno "
                    + error + ").");
        }
    }

    private static native int nativeChangeWorkingDirectory(String canonicalPath);
    private static native long nativeLaunch(String path, java.io.FileDescriptor verifiedFile,
            String[] argv);
}
