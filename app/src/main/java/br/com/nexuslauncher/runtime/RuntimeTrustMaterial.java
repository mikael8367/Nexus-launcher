package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeManifestCapture;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

/**
 * Shared resolution of the trust material required by the gated JLI path:
 * the dependency-manifest inventory of a verified runtime tree and the digest of
 * its libjli.so. Neither value proves provenance by itself; the caller still
 * acknowledges the independent origin of the material it supplies.
 */
public final class RuntimeTrustMaterial {

    private static final String[] LIBJLI_LAYOUTS = {
            "lib/jli/libjli.so", "lib/aarch64/jli/libjli.so",
            "jre/lib/aarch64/jli/libjli.so", "lib/arm64/jli/libjli.so"
    };

    private RuntimeTrustMaterial() { }

    /** Locates libjli.so inside a verified runtime home across known layouts. */
    public static File findLibJli(File javaHome) throws IOException {
        for (String layout : LIBJLI_LAYOUTS) {
            File candidate = new File(javaHome, layout);
            if (candidate.isFile()) return candidate.getCanonicalFile();
        }
        throw new IOException("libjli.so não foi encontrada nas layouts conhecidas do runtime verificado.");
    }

    /** Digest of the libjli.so inside the verified tree, used when no independent pin exists. */
    public static String libJliDigest(File javaHome) throws IOException {
        return sha256(findLibJli(javaHome));
    }

    /** Captures and parses the version-1 dependency manifest of a verified runtime. */
    public static RuntimeDependencyManifest captureManifest(RuntimeRegistry.Entry entry) throws IOException {
        if (entry == null || entry.javaHome == null) throw new IOException("Runtime verificado ausente.");
        String text = RuntimeManifestCapture.capture(entry.javaHome, entry.id, entry.javaMajor);
        return RuntimeDependencyManifest.parse(text);
    }

    static String sha256(File file) throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("SHA-256 indisponível.");
        }
        InputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[32768];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        } finally {
            input.close();
        }
        byte[] bytes = digest.digest();
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            hex.append(Character.forDigit((value >> 4) & 0xf, 16));
            hex.append(Character.forDigit(value & 0xf, 16));
        }
        return hex.toString().toLowerCase(Locale.ROOT);
    }
}
