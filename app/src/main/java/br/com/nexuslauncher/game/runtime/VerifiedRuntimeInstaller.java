package br.com.nexuslauncher.game.runtime;

import android.os.Build;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads and safely stages a ZIP-packaged OpenJDK-style runtime for Android ARM64.
 *
 * <p>This is an installer component, not a JVM loader: it never executes downloaded code and does
 * not make an installed runtime launchable. Call from a worker thread. The expected SHA-256 must
 * come from an independently trusted, authenticated release manifest; HTTPS and a caller-supplied
 * digest do not themselves establish who published an artifact.</p>
 *
 * <p>ZIP contract: {@code archiveRoot} selects the runtime home inside the archive (empty means
 * archive root); that home must contain {@code release}, {@code bin/java}, and
 * {@code lib/server/libjvm.so}. Symbolic links are not recreated. Existing runtime IDs are never
 * overwritten.</p>
 */
public final class VerifiedRuntimeInstaller {
    private static final long MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L;
    private static final long MAX_EXPANDED_BYTES = 1536L * 1024L * 1024L;
    private static final int MAX_ENTRIES = 30000;
    private static final int MAX_REDIRECTS = 5;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final Pattern RUNTIME_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    private static final Pattern JAVA_VERSION = Pattern.compile("(?m)^JAVA_VERSION=\\\"([^\\\"]+)\\\"$");

    private VerifiedRuntimeInstaller() {
    }

    /** True only when Android advertises a 64-bit ARM ABI. */
    public static boolean deviceSupportsArm64() {
        if (Build.SUPPORTED_ABIS == null) return false;
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi)) return true;
        }
        return false;
    }

    /**
     * Downloads an HTTPS ZIP, verifies its pinned SHA-256 before extraction, validates the runtime
     * layout and AArch64 ELF headers, then atomically renames the staged runtime into place.
     *
     * @param sourceUrl HTTPS URL; HTTPS-only redirects are followed, at most five
     * @param runtimesDirectory app-private parent directory for installed runtimes
     * @param runtimeId unique safe directory name, e.g. {@code java-17-arm64-build123}; never replaced
     * @param expectedJavaMajor exactly 8, 17, or 21
     * @param expectedSha256 64 hexadecimal digits, obtained from a trusted release source
     * @param archiveRoot ZIP path to runtime home, e.g. {@code jre/} or empty
     * @return immutable details about the installed files
     * @throws IOException on unsupported device/API, network, hash, archive, or layout failures
     */
    public static synchronized InstallResult installHttps(String sourceUrl, File runtimesDirectory,
            String runtimeId, int expectedJavaMajor, String expectedSha256, String archiveRoot)
            throws IOException {
        requireInputs(sourceUrl, runtimesDirectory, runtimeId, expectedJavaMajor,
                expectedSha256, archiveRoot);
        if (!deviceSupportsArm64()) throw new IOException("Dispositivo sem ABI arm64-v8a.");
        if (Build.VERSION.SDK_INT < 23) throw new IOException("Android API 23 ou superior é necessário.");

        File parent = runtimesDirectory.getCanonicalFile();
        if (parent.exists() && !parent.isDirectory()) throw new IOException("Diretório de runtimes inválido.");
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Não foi possível criar o diretório de runtimes.");
        }
        File finalDir = new File(parent, runtimeId).getCanonicalFile();
        if (!parent.equals(finalDir.getParentFile())) throw new IOException("Destino fora do diretório de runtimes.");
        if (finalDir.exists()) throw new IOException("Este runtime já existe; não será substituído.");

        String nonce = UUID.randomUUID().toString();
        File archive = new File(parent, ".download-" + nonce + ".zip");
        File stage = new File(parent, ".stage-" + nonce);
        boolean committed = false;
        try {
            String actualHash = downloadAndHash(sourceUrl, archive);
            if (!constantTimeHexEquals(expectedSha256.toLowerCase(Locale.ROOT), actualHash)) {
                throw new IOException("SHA-256 do runtime não corresponde ao valor confiável informado.");
            }
            ArchiveDiagnosis diagnosis = diagnoseArchive(archive, sourceUrl);
            if (diagnosis.kind != ArchiveKind.ZIP) {
                throw new IOException(diagnosis.message);
            }
            if (!stage.mkdir()) throw new IOException("Não foi possível criar a pasta temporária.");
            extractSafely(archive, stage, normalizeArchiveRoot(archiveRoot));
            File javaHome = stage.getCanonicalFile();
            if ((!stage.equals(javaHome) && !isInside(stage, javaHome)) || !javaHome.isDirectory()) {
                throw new IOException("A raiz do runtime não existe no arquivo.");
            }
            validateRuntime(javaHome, expectedJavaMajor);
            makeExecutables(javaHome);
            if (!stage.renameTo(finalDir)) throw new IOException("Não foi possível finalizar a instalação atomicamente.");
            committed = true;
            File installedHome = finalDir;
            return new InstallResult(runtimeId, installedHome, expectedJavaMajor, actualHash);
        } finally {
            archive.delete();
            if (!committed) deleteTree(stage);
        }
    }

    static ArchiveDiagnosis diagnoseArchive(File archive, String sourceUrl) throws IOException {
        String path = new URL(sourceUrl).getPath();
        int slash = path.lastIndexOf('/');
        String filename = (slash < 0 ? path : path.substring(slash + 1)).toLowerCase(Locale.ROOT);
        byte[] prefix = new byte[8];
        int offset = 0;
        FileInputStream input = new FileInputStream(archive);
        try {
            while (offset < prefix.length) {
                int count = input.read(prefix, offset, prefix.length - offset);
                if (count < 0) break;
                offset += count;
            }
        } finally {
            input.close();
        }
        boolean xzMagic = offset >= 6 && (prefix[0] & 255) == 0xfd && prefix[1] == 0x37
                && prefix[2] == 0x7a && prefix[3] == 0x58 && prefix[4] == 0x5a && prefix[5] == 0;
        boolean zipMagic = offset >= 4 && prefix[0] == 'P' && prefix[1] == 'K'
                && ((prefix[2] == 3 && prefix[3] == 4) || (prefix[2] == 5 && prefix[3] == 6)
                || (prefix[2] == 7 && prefix[3] == 8));
        boolean xzName = filename.endsWith(".tar.xz") || filename.endsWith(".txz");
        boolean zipName = filename.endsWith(".zip");
        if (xzMagic || xzName) {
            if (xzName && !xzMagic) {
                return new ArchiveDiagnosis(ArchiveKind.INVALID, "Extensão TAR.XZ, mas assinatura XZ ausente.");
            }
            return new ArchiveDiagnosis(ArchiveKind.POJAV_TAR_XZ,
                    "Formato TAR.XZ detectado. O Pojav exige os payloads universal.tar.xz e bin-arm64.tar.xz "
                            + "(ou bin-aarch64.tar.xz); o instalador verificado atual aceita somente ZIP autocontido. "
                            + "Instalação bloqueada sem extrator TAR.XZ validado.");
        }
        if (zipMagic) return new ArchiveDiagnosis(ArchiveKind.ZIP, "Assinatura ZIP reconhecida.");
        if (zipName) return new ArchiveDiagnosis(ArchiveKind.INVALID, "Extensão ZIP, mas assinatura ZIP ausente.");
        return new ArchiveDiagnosis(ArchiveKind.UNKNOWN, "Formato de runtime desconhecido; instalação recusada.");
    }

    enum ArchiveKind { ZIP, POJAV_TAR_XZ, INVALID, UNKNOWN }

    static final class ArchiveDiagnosis {
        final ArchiveKind kind;
        final String message;
        ArchiveDiagnosis(ArchiveKind kind, String message) {
            this.kind = kind;
            this.message = message;
        }
    }

    private static void requireInputs(String url, File parent, String id, int major, String sha, String root)
            throws IOException {
        if (url == null || parent == null) throw new IOException("URL e diretório são obrigatórios.");
        validateHttpsUrl(url);
        if (id == null || !RUNTIME_ID.matcher(id).matches() || ".".equals(id) || "..".equals(id)) {
            throw new IOException("Identificador de runtime inválido.");
        }
        if (major != 8 && major != 17 && major != 21 && major != 25) throw new IOException("Java deve ser 8, 17, 21 ou 25.");
        if (sha == null || !sha.matches("(?i)[0-9a-f]{64}")) throw new IOException("SHA-256 esperado inválido.");
        normalizeArchiveRoot(root);
    }

    private static String downloadAndHash(String source, File target) throws IOException {
        URL url = new URL(source);
        for (int redirects = 0; ; redirects++) {
            validateHttpsUrl(url.toExternalForm());
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", "NexusLauncher-runtime-installer/1");
            int status;
            try {
                status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_MOVED_PERM || status == HttpURLConnection.HTTP_MOVED_TEMP
                        || status == HttpURLConnection.HTTP_SEE_OTHER || status == 307 || status == 308) {
                    if (redirects >= MAX_REDIRECTS) throw new IOException("Redirecionamentos demais no download.");
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Redirecionamento sem destino.");
                    url = new URL(url, location);
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) throw new IOException("Download falhou (HTTP " + status + ").");
                long declared = connection.getContentLength();
                if (declared > MAX_ARCHIVE_BYTES) throw new IOException("Arquivo do runtime excede o limite.");
                MessageDigest digest = sha256();
                long total = 0;
                InputStream input = new BufferedInputStream(connection.getInputStream());
                FileOutputStream file = null;
                try {
                    file = new FileOutputStream(target);
                    byte[] buffer = new byte[32768];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > MAX_ARCHIVE_BYTES) throw new IOException("Arquivo do runtime excede o limite.");
                        digest.update(buffer, 0, count);
                        file.write(buffer, 0, count);
                    }
                    file.getFD().sync();
                } finally {
                    try { input.close(); } finally { if (file != null) file.close(); }
                }
                return toHex(digest.digest());
            } finally {
                connection.disconnect();
            }
        }
    }

    private static void extractSafely(File archive, File stage, String root) throws IOException {
        String prefix = root.length() == 0 ? "" : root + "/";
        Set<String> seen = new HashSet<String>();
        long expanded = 0;
        int entries = 0;
        ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)));
        try {
            ZipEntry entry;
            byte[] buffer = new byte[32768];
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) throw new IOException("ZIP contém entradas demais.");
                String name = entry.getName();
                validateZipName(name);
                if (!seen.add(name)) throw new IOException("ZIP contém caminhos duplicados.");
                if (entry.getSize() > MAX_EXPANDED_BYTES) throw new IOException("Entrada ZIP excede o limite.");
                boolean directory = entry.isDirectory() || name.endsWith("/");
                String normalizedName = directory ? name.substring(0, name.length() - 1) : name;
                String relative = null;
                if (root.length() == 0) {
                    relative = normalizedName;
                } else if (normalizedName.equals(root)) {
                    relative = "";
                } else if (normalizedName.startsWith(prefix)) {
                    relative = normalizedName.substring(prefix.length());
                }

                File output = null;
                FileOutputStream file = null;
                if (relative != null && relative.length() > 0) {
                    output = new File(stage, relative).getCanonicalFile();
                    if (!isInside(stage, output)) throw new IOException("Caminho ZIP sai da pasta temporária.");
                    if (directory) {
                        if (output.exists() && !output.isDirectory()) throw new IOException("Conflito de arquivos no ZIP.");
                        if (!output.exists() && !output.mkdirs() && !output.isDirectory()) throw new IOException("Falha ao criar pasta extraída.");
                    } else {
                        File parent = output.getParentFile();
                        if (parent == null || (!parent.exists() && !parent.mkdirs() && !parent.isDirectory())) {
                            throw new IOException("Falha ao criar pasta extraída.");
                        }
                        if (output.exists()) throw new IOException("Conflito de arquivos no ZIP.");
                        file = new FileOutputStream(output);
                    }
                } else if (relative != null && !directory) {
                    throw new IOException("Raiz do runtime não é diretório.");
                }

                try {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        expanded += count;
                        if (expanded > MAX_EXPANDED_BYTES) throw new IOException("Conteúdo descompactado excede o limite.");
                        if (directory && count > 0) throw new IOException("Entrada de diretório contém dados.");
                        if (file != null) file.write(buffer, 0, count);
                    }
                } finally {
                    if (file != null) file.close();
                }
                zip.closeEntry();
            }
        } finally {
            zip.close();
        }
    }

    private static void validateZipName(String name) throws IOException {
        if (name == null || name.length() == 0 || name.startsWith("/") || name.indexOf('\\') >= 0
                || name.indexOf('\u0000') >= 0 || name.matches("^[A-Za-z]:.*")) {
            throw new IOException("Nome de caminho ZIP inválido.");
        }
        String[] pieces = name.split("/", -1);
        for (int i = 0; i < pieces.length; i++) {
            if ("..".equals(pieces[i]) || ".".equals(pieces[i])) throw new IOException("ZIP contém traversal.");
            if (pieces[i].length() == 0 && i != pieces.length - 1) throw new IOException("ZIP contém caminho ambíguo.");
        }
    }

    private static String normalizeArchiveRoot(String root) throws IOException {
        if (root == null || root.length() == 0) return "";
        if (root.startsWith("/") || root.indexOf('\\') >= 0 || root.indexOf('\u0000') >= 0) {
            throw new IOException("Raiz do runtime inválida.");
        }
        String normalized = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        if (normalized.length() == 0) return "";
        String[] pieces = normalized.split("/", -1);
        for (String piece : pieces) {
            if (piece.length() == 0 || ".".equals(piece) || "..".equals(piece) || piece.matches("^[A-Za-z]:.*")) {
                throw new IOException("Raiz do runtime inválida.");
            }
        }
        return normalized;
    }

    private static void validateRuntime(File home, int expectedMajor) throws IOException {
        if (expectedMajor == 8) {
            // Pojav's Android Java 8 ARM64 layout may keep libjvm/libjli under lib/aarch64/.
            // Require the dedicated structural inspection; this still does not authorize launch.
            Java8AndroidRuntimeInspector.inspect(home);
            return;
        }
        File release = new File(home, "release");
        if (!release.isFile() || release.length() > 65536) throw new IOException("Runtime sem arquivo release válido.");
        long releaseLength = release.length();
        long releaseModified = release.lastModified();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) releaseLength);
        FileInputStream in = new FileInputStream(release);
        int total = 0;
        try {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > 65536) throw new IOException("Arquivo release excede o limite.");
                bytes.write(buffer, 0, count);
            }
        } finally {
            in.close();
        }
        if (total != releaseLength || release.length() != releaseLength
                || release.lastModified() != releaseModified) {
            throw new IOException("Arquivo release mudou durante a validação.");
        }
        String text = new String(bytes.toByteArray(), "UTF-8");
        Matcher matcher = JAVA_VERSION.matcher(text);
        if (!matcher.find() || parseJavaMajor(matcher.group(1)) != expectedMajor) {
            throw new IOException("A versão declarada em release não corresponde ao Java esperado.");
        }
        File java = new File(home, "bin/java");
        String[] jvmLayouts = {
                "lib/server/libjvm.so",
                "lib/aarch64/server/libjvm.so",
                "lib/client/libjvm.so",
                "lib/aarch64/client/libjvm.so",
                "lib/arm64-v8a/server/libjvm.so",
                "lib/arm64-v8a/client/libjvm.so",
                "jre/lib/aarch64/server/libjvm.so",
                "jre/lib/aarch64/client/libjvm.so"
        };
        File jvm = null;
        for (String layout : jvmLayouts) {
            File candidate = new File(home, layout);
            if (candidate.exists()) {
                if (jvm != null) throw new IOException("Runtime contém múltiplas bibliotecas libjvm.so.");
                jvm = candidate;
            }
        }
        if (!isAarch64Elf(java, true)) throw new IOException("bin/java não é executável ELF AArch64.");
        if (jvm == null || !isAarch64Elf(jvm, false)) {
            throw new IOException("libjvm.so ausente ou não é ELF AArch64 em layout reconhecido.");
        }
        String[] jliLayouts = {
                "lib/libjli.so",
                "lib/aarch64/libjli.so",
                "lib/arm64-v8a/libjli.so",
                "lib/jli/libjli.so",
                "lib/aarch64/jli/libjli.so",
                "lib/arm64-v8a/jli/libjli.so",
                "jre/lib/aarch64/jli/libjli.so"
        };
        File jli = null;
        for (String layout : jliLayouts) {
            File candidate = new File(home, layout);
            if (candidate.exists()) {
                if (jli != null) throw new IOException("Runtime contém múltiplas bibliotecas libjli.so.");
                jli = candidate;
            }
        }
        if (jli == null || !isAarch64Elf(jli, false)) {
            throw new IOException("libjli.so ausente ou não é ELF AArch64 em layout reconhecido.");
        }
    }

    private static int parseJavaMajor(String version) {
        if (version.startsWith("1.8.") || "1.8".equals(version)) return 8;
        int dot = version.indexOf('.');
        String major = dot < 0 ? version : version.substring(0, dot);
        try { return Integer.parseInt(major); } catch (NumberFormatException e) { return -1; }
    }

    private static boolean isAarch64Elf(File file, boolean executable) throws IOException {
        if (!file.isFile() || file.length() < 64) return false;
        FileInputStream in = new FileInputStream(file);
        byte[] h = new byte[64];
        int offset = 0;
        try {
            while (offset < h.length) {
                int n = in.read(h, offset, h.length - offset);
                if (n < 0) return false;
                offset += n;
            }
        } finally { in.close(); }
        int type = (h[16] & 255) | ((h[17] & 255) << 8);
        int headerSize = (h[52] & 255) | ((h[53] & 255) << 8);
        return h[0] == 0x7f && h[1] == 'E' && h[2] == 'L' && h[3] == 'F'
                && (h[4] & 255) == 2 && (h[5] & 255) == 1 && (h[6] & 255) == 1
                && (executable ? (type == 2 || type == 3) : type == 3)
                && ((h[18] & 255) | ((h[19] & 255) << 8)) == 183
                && (h[20] & 255) == 1 && h[21] == 0 && h[22] == 0 && h[23] == 0
                && headerSize == 64;
    }

    private static void makeExecutables(File home) throws IOException {
        File bin = new File(home, "bin");
        File[] files = bin.listFiles();
        if (files == null) throw new IOException("Não foi possível acessar bin do runtime.");
        for (File file : files) {
            if (file.isFile() && !file.setExecutable(true, false) && !file.canExecute()) {
                throw new IOException("Não foi possível habilitar execução para " + file.getName() + ".");
            }
        }
    }

    private static void validateHttpsUrl(String value) throws IOException {
        URL url = new URL(value);
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost() == null || url.getHost().length() == 0
                || url.getUserInfo() != null) throw new IOException("Somente URL HTTPS segura é aceita.");
    }

    private static boolean isInside(File root, File child) throws IOException {
        String rootPath = root.getCanonicalPath();
        String childPath = child.getCanonicalPath();
        return childPath.startsWith(rootPath + File.separator);
    }

    private static MessageDigest sha256() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 indisponível.", e); }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    private static boolean constantTimeHexEquals(String expected, String actual) {
        if (expected.length() != actual.length()) return false;
        int diff = 0;
        for (int i = 0; i < expected.length(); i++) diff |= expected.charAt(i) ^ actual.charAt(i);
        return diff == 0;
    }

    private static void deleteTree(File file) {
        if (file == null) return;
        if (isSymbolicLink(file)) {
            file.delete();
            return;
        }
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }

    /** API 23 has no java.nio.file.Files.isSymbolicLink; canonical paths detect links here. */
    private static boolean isSymbolicLink(File file) {
        try {
            return !file.getCanonicalPath().equals(file.getAbsolutePath());
        } catch (IOException ignored) {
            return false;
        }
    }

    /**
     * Validates a TAR.XZ-staged Android runtime and restores executable flags lost by safe TAR
     * extraction. The caller must have authenticated the complete upstream package independently.
     */
    static void prepareStagedRuntime(File javaHome, int expectedJavaMajor) throws IOException {
        if (javaHome == null || !javaHome.isDirectory()
                || (expectedJavaMajor != 8 && expectedJavaMajor != 17
                    && expectedJavaMajor != 21 && expectedJavaMajor != 25)) {
            throw new IOException("Runtime temporário ou versão Java inválidos.");
        }
        File canonical = javaHome.getCanonicalFile();
        if (!canonical.equals(javaHome.getAbsoluteFile())) {
            throw new IOException("Runtime temporário contém alias simbólico.");
        }
        makeExecutables(canonical);
        validateRuntime(canonical, expectedJavaMajor);
    }

    /**
     * Creates the same in-memory trust result used by RuntimeRegistry after a separate installer
     * has authenticated and atomically committed the package. This method revalidates the final
     * tree and never discovers or authorizes arbitrary pre-existing directories.
     */
    static InstallResult createPinnedInstallResult(String runtimeId, File javaHome,
            int expectedJavaMajor, String sourceSha256) throws IOException {
        if (runtimeId == null || !RUNTIME_ID.matcher(runtimeId).matches()
                || javaHome == null || sourceSha256 == null
                || !sourceSha256.matches("(?i)[0-9a-f]{64}")) {
            throw new IOException("Identidade do runtime verificado inválida.");
        }
        File canonical = javaHome.getCanonicalFile();
        if (!canonical.equals(javaHome.getAbsoluteFile()) || !canonical.isDirectory()
                || !canonical.getName().equals(runtimeId)) {
            throw new IOException("Pasta final do runtime inválida.");
        }
        validateRuntime(canonical, expectedJavaMajor);
        return new InstallResult(runtimeId, canonical, expectedJavaMajor,
                sourceSha256.toLowerCase(Locale.ROOT));
    }

    /** Installed paths and pinned source digest; does not certify that Android can load or launch it. */
    public static final class InstallResult {
        public final String runtimeId;
        public final File javaHome;
        public final int javaMajor;
        public final String sha256;

        private InstallResult(String runtimeId, File javaHome, int javaMajor, String sha256) {
            this.runtimeId = runtimeId;
            this.javaHome = javaHome;
            this.javaMajor = javaMajor;
            this.sha256 = sha256;
        }
    }
}
