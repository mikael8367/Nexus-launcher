package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

import br.com.nexuslauncher.game.runtime.PojavRuntimeSourceCatalog;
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
            "lib/libjli.so",
            "lib/aarch64/libjli.so",
            "lib/arm64-v8a/libjli.so",
            "lib/jli/libjli.so",
            "lib/aarch64/jli/libjli.so",
            "lib/arm64-v8a/jli/libjli.so",
            "jre/lib/aarch64/jli/libjli.so"
    };

    private RuntimeTrustMaterial() { }

    /** Locates libjli.so without accepting aliases or paths outside the verified runtime. */
    public static File findLibJli(File javaHome) throws IOException {
        if (javaHome == null) throw new IOException("JAVA_HOME ausente.");
        File home = javaHome.getCanonicalFile();
        if (!home.isDirectory() || !javaHome.getAbsoluteFile().equals(home)) {
            throw new IOException("JAVA_HOME não é um diretório canônico.");
        }
        for (String layout : LIBJLI_LAYOUTS) {
            File candidate = new File(home, layout);
            if (!candidate.exists()) continue;
            File canonical = candidate.getCanonicalFile();
            if (!candidate.getAbsoluteFile().equals(canonical) || !isInside(home, canonical)
                    || !canonical.isFile() || !canonical.canRead() || canonical.length() == 0) {
                throw new IOException("libjli.so contém alias, caminho externo ou arquivo inválido.");
            }
            return canonical;
        }
        throw new IOException("libjli.so não foi encontrada nas layouts conhecidas do runtime verificado.");
    }

    /** Digest of the libjli.so inside a verified runtime. */
    public static String libJliDigest(File javaHome) throws IOException {
        return sha256(findLibJli(javaHome));
    }

    /**
     * Resolves JLI trust only for the app's known Pojav packages. The archive SHA-256 is pinned
     * in the APK, the install receipt is authenticated by Android Keystore, and RuntimeRegistry
     * has revalidated the complete tree in this process. The individual libjli digest is then
     * calculated from the canonical file and checked again by RegisteredJliLaunchGate.
     */
    public static PinnedMaterial capturePinnedMaterial(RuntimeRegistry.Entry entry) throws IOException {
        if (entry == null || !entry.validatedForUse || !entry.deviceCompatible
                || entry.javaHome == null || entry.sourceArchiveSha256 == null) {
            throw new IOException("O runtime não possui registro autenticado e compatível nesta sessão.");
        }
        PojavRuntimeSourceCatalog.Source source = PojavRuntimeSourceCatalog.get(entry.javaMajor);
        if (!PojavRuntimeSourceCatalog.runtimeId(entry.javaMajor).equals(entry.id)
                || !source.sha256.equalsIgnoreCase(entry.sourceArchiveSha256)) {
            throw new IOException("O runtime não corresponde ao pacote ARM64 fixado pelo Nexus.");
        }
        File home = entry.javaHome.getCanonicalFile();
        if (!entry.javaHome.getAbsoluteFile().equals(home) || !home.isDirectory()) {
            throw new IOException("A pasta do runtime não é canônica ou não existe.");
        }
        File libJli = findLibJli(home);
        RuntimeDependencyManifest manifest = captureManifest(entry);
        if (!entry.id.equals(manifest.runtimeId) || entry.javaMajor != manifest.javaMajor) {
            throw new IOException("O manifesto capturado não corresponde ao runtime fixado.");
        }
        String digest = sha256(libJli);
        if (digest.equalsIgnoreCase(source.sha256)) {
            throw new IOException("O digest individual de libjli não pode ser confundido com o digest do pacote.");
        }
        return new PinnedMaterial(manifest, digest, source.sha256, libJli);
    }

    private static boolean isInside(File root, File child) {
        String rootPath = root.getPath();
        String childPath = child.getPath();
        return childPath.startsWith(rootPath.endsWith(File.separator)
                ? rootPath : rootPath + File.separator);
    }

    public static final class PinnedMaterial {
        public final RuntimeDependencyManifest manifest;
        public final String libJliSha256;
        public final String sourceArchiveSha256;
        public final File libJli;

        private PinnedMaterial(RuntimeDependencyManifest manifest, String libJliSha256,
                String sourceArchiveSha256, File libJli) {
            this.manifest = manifest;
            this.libJliSha256 = libJliSha256;
            this.sourceArchiveSha256 = sourceArchiveSha256;
            this.libJli = libJli;
        }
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
