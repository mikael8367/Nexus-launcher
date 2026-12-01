package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Builds a version-1 dependency manifest from an already-verified runtime tree.
 *
 * <p>The result is an inventory, never proof of origin: it must still be matched
 * against the registry by {@code RuntimeDependencyManifestPreflight}, and the
 * provenance of the trust material must be acknowledged separately by the caller.
 * Capture is bounded (file count and total bytes) and rejects paths that cannot be
 * represented in the strict ASCII manifest grammar.
 */
public final class RuntimeManifestCapture {

    public static final String COMPONENT = "runtime";
    private static final int MAX_FILES = RuntimeDependencyManifest.MAX_FILES;
    private static final long MAX_TOTAL_BYTES = 1536L * 1024L * 1024L;

    private RuntimeManifestCapture() { }

    /**
     * @param javaHome verified runtime home (canonical, inside the registry root)
     * @param runtimeId registered runtime identifier
     * @param javaMajor major version already validated by the registry
     * @return exact version-1 manifest text accepted by {@code RuntimeDependencyManifest.parse}
     */
    public static String capture(File javaHome, String runtimeId, int javaMajor) throws IOException {
        if (javaHome == null || !javaHome.isDirectory()) {
            throw new IOException("Diretório do runtime ausente para captura do manifesto.");
        }
        File root = javaHome.getCanonicalFile();
        List<String> relativePaths = new ArrayList<String>();
        collect(root, root, relativePaths);
        if (relativePaths.isEmpty()) {
            throw new IOException("A árvore do runtime não contém arquivos para o manifesto.");
        }
        Collections.sort(relativePaths);
        StringBuilder text = new StringBuilder();
        text.append(RuntimeDependencyManifest.HEADER).append('\n');
        text.append("runtime\t").append(runtimeId).append('\t').append(javaMajor).append('\n');
        text.append("component\t").append(COMPONENT).append('\n');
        long total = 0;
        for (String relative : relativePaths) {
            File file = new File(root, relative);
            total += file.length();
            if (total > MAX_TOTAL_BYTES) {
                throw new IOException("A árvore do runtime excede o limite do manifesto.");
            }
            text.append("file\t").append(COMPONENT).append('\t').append(relative).append('\t')
                    .append(sha256(file)).append('\n');
        }
        return text.toString();
    }

    private static void collect(File root, File directory, List<String> paths) throws IOException {
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("Não foi possível listar " + directory.getName());
        for (File child : children) {
            if (child.isDirectory()) {
                collect(root, child, paths);
            } else if (child.isFile()) {
                String relative = toRelative(root, child);
                checkRepresentable(relative);
                if (paths.size() >= MAX_FILES) {
                    throw new IOException("A árvore do runtime contém arquivos demais para o manifesto.");
                }
                paths.add(relative);
            }
        }
    }

    private static String toRelative(File root, File file) throws IOException {
        String rootPath = root.getPath();
        String filePath = file.getPath();
        if (!filePath.startsWith(rootPath + File.separator)) {
            throw new IOException("Arquivo do runtime fora da raiz verificada.");
        }
        String relative = filePath.substring(rootPath.length() + 1);
        return relative.replace(File.separatorChar, '/');
    }

    private static void checkRepresentable(String relative) throws IOException {
        for (int i = 0; i < relative.length(); i++) {
            char c = relative.charAt(i);
            if (c < 0x20 || c > 0x7e) {
                throw new IOException("O runtime contém caminho não representável no manifesto ASCII: "
                        + Integer.toHexString(c));
            }
            if (c == '\t') {
                throw new IOException("O runtime contém caminho com tabulação; manifesto recusado.");
            }
        }
        if (relative.startsWith("/")) {
            throw new IOException("Caminho absoluto inesperado na árvore do runtime.");
        }
    }

    private static String sha256(File file) throws IOException {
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
