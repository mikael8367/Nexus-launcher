package br.com.nexuslauncher.game.runtime;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only runtime catalog. Discovery is deliberately not sufficient to authorize a runtime:
 * only a result returned by VerifiedRuntimeInstaller in this process can be registered for use.
 * Every selection revalidates the runtime tree and compares a full content fingerprint captured
 * immediately after the verified install. No manifest, URL, provider, or digest is synthesized.
 */
public final class RuntimeRegistry {
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    private static final Pattern JAVA_VERSION = Pattern.compile("(?m)^JAVA_VERSION=\"([^\"]+)\"$");
    private static final long MAX_TREE_BYTES = 1536L * 1024L * 1024L;
    // Pinned Pojav TAR staging hard limit; kept local so the registry remains host-testable alone.
    private static final long MAX_PACKAGE_TREE_BYTES = 512L * 1024L * 1024L;
    private static final int MAX_TREE_ENTRIES = 100000;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final File root;
    private final int androidApi;
    private final boolean arm64Supported;
    private final Map<String, Entry> entries = new HashMap<String, Entry>();
    private final Map<String, String> trustedFingerprints = new HashMap<String, String>();
    private final Map<String, String> trustedArchiveDigests = new HashMap<String, String>();

    /** @param root app-private runtime directory; construction never creates or changes it. */
    public RuntimeRegistry(File root, int androidApi, boolean arm64Supported) throws IOException {
        if (root == null) throw new IllegalArgumentException("Runtime directory is required.");
        this.root = root.getCanonicalFile();
        this.androidApi = androidApi;
        this.arm64Supported = arm64Supported;
    }

    File installDirectory() { return root; }

    /**
     * Enumerates immediate child directories. Unknown/corrupt entries are retained as unavailable
     * descriptors for UI diagnostics; they are never silently repaired or overwritten.
     */
    public synchronized List<Entry> discover() throws IOException {
        if (!root.exists()) {
            entries.clear();
            trustedFingerprints.clear();
            trustedArchiveDigests.clear();
            return Collections.emptyList();
        }
        if (!root.isDirectory()) throw new IOException("Diretório de runtimes inválido.");
        File[] children = root.listFiles();
        if (children == null) throw new IOException("Não foi possível listar o diretório de runtimes.");
        List<Entry> found = new ArrayList<Entry>();
        for (File child : children) {
            if (!child.isDirectory() || !SAFE_ID.matcher(child.getName()).matches()) continue;
            String id = child.getName();
            try {
                File canonical = child.getCanonicalFile();
                if (!root.equals(canonical.getParentFile()) || !id.equals(canonical.getName())) {
                    entries.remove(id);
                    trustedFingerprints.remove(id);
                    trustedArchiveDigests.remove(id);
                    found.add(unavailable(id, canonical, "Runtime fora da pasta autorizada ou redirecionado."));
                    continue;
                }
                Validation validation = validate(canonical, -1, false);
                String trusted = trustedFingerprints.get(id);
                boolean verified = validation.fingerprint != null && validation.fingerprint.equals(trusted)
                        && validation.compatible && validation.problems.isEmpty();
                List<String> problems = new ArrayList<String>(validation.problems);
                if (!verified) problems.add("Instalação não autenticada nesta sessão; reinstale pelo instalador verificado.");
                Entry entry = new Entry(id, canonical, validation.major, trustedArchiveDigests.get(id),
                        verified, validation.compatible, problems, validation.fingerprint);
                entries.put(id, entry);
                if (trusted != null && !verified) {
                    trustedFingerprints.remove(id);
                    trustedArchiveDigests.remove(id);
                }
                found.add(entry);
            } catch (IOException e) {
                entries.remove(id);
                trustedFingerprints.remove(id);
                trustedArchiveDigests.remove(id);
                found.add(unavailable(id, child, safeMessage(e)));
            }
        }
        Collections.sort(found, new Comparator<Entry>() {
            @Override public int compare(Entry left, Entry right) { return left.id.compareTo(right.id); }
        });
        return Collections.unmodifiableList(found);
    }

    /** Registers only the immutable success object produced by VerifiedRuntimeInstaller. */
    public synchronized Entry registerVerified(VerifiedRuntimeInstaller.InstallResult result) throws IOException {
        if (result == null || result.runtimeId == null || result.javaHome == null || !safeDigest(result.sha256)) {
            throw new IOException("Resultado de instalação verificada inválido.");
        }
        if (androidApi < 23 || !arm64Supported) throw new IOException("Android API 23+ e ABI arm64-v8a são necessários.");
        if (!SAFE_ID.matcher(result.runtimeId).matches() || (result.javaMajor != 8
                && result.javaMajor != 17 && result.javaMajor != 21 && result.javaMajor != 25)) {
            throw new IOException("Metadados do runtime instalado inválidos.");
        }
        File home = result.javaHome.getCanonicalFile();
        if (!root.equals(home.getParentFile()) || !home.getName().equals(result.runtimeId)) {
            throw new IOException("Runtime instalado fora do diretório autorizado.");
        }
        Validation validation = validate(home, result.javaMajor, true);
        if (!validation.problems.isEmpty() || validation.fingerprint == null) {
            throw new IOException("Runtime instalado não passou na validação: " + join(validation.problems));
        }
        trustedFingerprints.put(result.runtimeId, validation.fingerprint);
        trustedArchiveDigests.put(result.runtimeId, result.sha256.toLowerCase(Locale.ROOT));
        Entry entry = new Entry(result.runtimeId, home, result.javaMajor,
                result.sha256.toLowerCase(Locale.ROOT), true, validation.compatible,
                validation.problems, validation.fingerprint);
        entries.put(result.runtimeId, entry);
        return entry;
    }

    /**
     * Re-authenticates an already-installed pinned Pojav runtime using a receipt protected by
     * Android Keystore. The receipt is verified by PinnedRuntimeReceiptStore before this method
     * is called; this method independently checks the source pin, expected ID, runtime layout and
     * complete current tree fingerprint before restoring this session's trust.
     */
    synchronized Entry registerPinnedExisting(String runtimeId, int javaMajor,
            String sourceSha256, String expectedFingerprint) throws IOException {
        if (androidApi < 23 || !arm64Supported) {
            throw new IOException("Android API 23+ e ABI arm64-v8a são necessários.");
        }
        PojavRuntimeSourceCatalog.Source source = PojavRuntimeSourceCatalog.get(javaMajor);
        if (!PojavRuntimeSourceCatalog.runtimeId(javaMajor).equals(runtimeId)
                || !safeDigest(sourceSha256) || !source.sha256.equalsIgnoreCase(sourceSha256)
                || !safeDigest(expectedFingerprint)) {
            throw new IOException("Recibo de runtime fixado inválido.");
        }
        File home = new File(root, runtimeId).getCanonicalFile();
        if (!root.equals(home.getParentFile()) || !runtimeId.equals(home.getName())) {
            throw new IOException("Runtime fixado fora da pasta privada autorizada.");
        }
        Validation validation = validate(home, javaMajor, true);
        if (!validation.problems.isEmpty() || validation.fingerprint == null
                || !constantTimeHexEquals(expectedFingerprint, validation.fingerprint)) {
            throw new IOException("Runtime fixado mudou ou não passou na revalidação completa.");
        }
        trustedFingerprints.put(runtimeId, validation.fingerprint);
        trustedArchiveDigests.put(runtimeId, source.sha256.toLowerCase(Locale.ROOT));
        Entry entry = new Entry(runtimeId, home, javaMajor,
                source.sha256.toLowerCase(Locale.ROOT), true, validation.compatible,
                validation.problems, validation.fingerprint);
        entries.put(runtimeId, entry);
        return entry;
    }

    private static boolean constantTimeHexEquals(String left, String right) {
        if (left == null || right == null || left.length() != right.length()) return false;
        int difference = 0;
        for (int i = 0; i < left.length(); i++) difference |= left.charAt(i) ^ right.charAt(i);
        return difference == 0;
    }

    /**
     * Returns a freshly revalidated candidate. This is not a promise that ART/Linux or a game
     * launcher can execute it; a compatible Android JNI/process adapter is still required.
     */
    public synchronized Entry select(String runtimeId, int requiredJavaMajor) throws IOException {
        if (androidApi < 23) throw new IOException("Android API 23 ou superior é necessário.");
        if (!arm64Supported) throw new IOException("O dispositivo não anuncia a ABI arm64-v8a.");
        if (requiredJavaMajor != 8 && requiredJavaMajor != 17
                && requiredJavaMajor != 21 && requiredJavaMajor != 25) {
            throw new IOException("A versão Java exigida deve ser 8, 17, 21 ou 25.");
        }
        if (runtimeId == null || !SAFE_ID.matcher(runtimeId).matches()) throw new IOException("ID de runtime inválido.");
        Entry known = entries.get(runtimeId);
        String trusted = trustedFingerprints.get(runtimeId);
        if (known == null || trusted == null) throw new IOException("Runtime não registrado por instalação verificada nesta sessão.");
        if (known.javaMajor != requiredJavaMajor) {
            throw new IOException("A versão Java instalada não corresponde à exigida.");
        }
        File home = new File(root, runtimeId).getCanonicalFile();
        if (!root.equals(home.getParentFile()) || !runtimeId.equals(home.getName())) {
            revokeAfterPreflightFailure(runtimeId);
            throw new IOException("Caminho do runtime inválido ou redirecionado.");
        }
        Validation validation = validate(home, requiredJavaMajor, true);
        if (!validation.problems.isEmpty() || validation.fingerprint == null
                || !trusted.equals(validation.fingerprint) || !known.javaHome.equals(home)) {
            trustedFingerprints.remove(runtimeId);
            trustedArchiveDigests.remove(runtimeId);
            entries.remove(runtimeId);
            throw new IOException("Runtime mudou ou falhou na validação; seleção recusada.");
        }
        Entry selected = new Entry(runtimeId, home, validation.major, trustedArchiveDigests.get(runtimeId),
                true, validation.compatible, validation.problems, validation.fingerprint);
        entries.put(runtimeId, selected);
        return selected;
    }

    /**
     * Public so the preflight gate in the runtime package can revoke trust across package boundaries;
     * this method cannot grant authorization or modify installed files.
     */
    public synchronized void revokeAfterPreflightFailure(String runtimeId) {
        if (runtimeId == null) return;
        entries.remove(runtimeId);
        trustedFingerprints.remove(runtimeId);
        trustedArchiveDigests.remove(runtimeId);
    }

    private Validation validate(File home, int expectedMajor, boolean requireCompatible) throws IOException {
        List<String> problems = new ArrayList<String>();
        int major = -1;
        if (!home.isDirectory()) problems.add("Pasta do runtime não existe.");
        File release = new File(home, "release");
        if (!release.isFile() || release.length() == 0 || release.length() > 65536) {
            problems.add("Arquivo release ausente ou inválido.");
        } else {
            String releaseText = readUtf8(release);
            Matcher matcher = JAVA_VERSION.matcher(releaseText);
            if (!matcher.find()) problems.add("JAVA_VERSION ausente no release.");
            else {
                major = parseMajor(matcher.group(1));
                if (major != 8 && major != 17 && major != 21 && major != 25) problems.add("Versão Java não suportada.");
                if (expectedMajor > 0 && major != expectedMajor) problems.add("Versão Java não corresponde à exigida.");
            }
        }
        File java = new File(home, "bin/java");
        String[] jvmRelativePaths = {
                "lib/server/libjvm.so",
                "lib/aarch64/server/libjvm.so",
                "lib/client/libjvm.so",
                "lib/aarch64/client/libjvm.so",
                "lib/arm64-v8a/server/libjvm.so",
                "lib/arm64-v8a/client/libjvm.so",
                "jre/lib/aarch64/server/libjvm.so",
                "jre/lib/aarch64/client/libjvm.so"
        };
        List<File> jvmCandidates = new ArrayList<File>();
        for (String relativePath : jvmRelativePaths) {
            File candidate = new File(home, relativePath);
            if (candidate.exists()) jvmCandidates.add(candidate);
        }
        if (!isElf(java, true)) problems.add("bin/java não é executável ELF64 AArch64 compatível.");
        if (!java.canExecute()) problems.add("bin/java não tem permissão de execução.");
        if (jvmCandidates.size() != 1 || !isElf(jvmCandidates.isEmpty()
                ? new File(home, "lib/server/libjvm.so") : jvmCandidates.get(0), false)) {
            problems.add("libjvm.so ausente, ambíguo ou não é ELF64 AArch64 compartilhado em layout reconhecido.");
        }
        String[] jliRelativePaths = {
                "lib/libjli.so",
                "lib/aarch64/libjli.so",
                "lib/arm64-v8a/libjli.so",
                "lib/jli/libjli.so",
                "lib/aarch64/jli/libjli.so",
                "lib/arm64-v8a/jli/libjli.so",
                "jre/lib/aarch64/jli/libjli.so"
        };
        List<File> jliCandidates = new ArrayList<File>();
        for (String relativePath : jliRelativePaths) {
            File candidate = new File(home, relativePath);
            if (candidate.exists()) jliCandidates.add(candidate);
        }
        if (jliCandidates.size() != 1 || !isElf(jliCandidates.isEmpty()
                ? new File(home, "lib/libjli.so") : jliCandidates.get(0), false)) {
            problems.add("libjli.so ausente, ambíguo ou não é ELF64 AArch64 compartilhado em layout reconhecido.");
        }
        boolean compatible = androidApi >= 23 && arm64Supported && (major == 8 || major == 17 || major == 21 || major == 25);
        if (requireCompatible && !compatible) problems.add("Runtime incompatível com API/ABI deste dispositivo.");
        String fingerprint = null;
        if (problems.isEmpty()) fingerprint = fingerprintTree(home);
        return new Validation(major, compatible, fingerprint, problems);
    }

    /**
     * Deterministic tree fingerprint for comparing a possibly interrupted install with a fresh,
     * checksum-pinned extraction. This comparison never registers or authorizes a runtime.
     */
    static String fingerprintPackageTree(File home) throws IOException {
        if (home == null) throw new IOException("Pasta de runtime ausente para comparação.");
        File canonical = home.getCanonicalFile();
        if (!canonical.equals(home.getAbsoluteFile()) || !canonical.isDirectory()) {
            throw new IOException("Pasta candidata inválida ou contém alias simbólico.");
        }
        RuntimeRegistry helper = new RuntimeRegistry(canonical.getParentFile(), 23, true);
        return helper.fingerprintTree(canonical);
    }

    /**
     * Measures an existing runtime tree without following links. The bound matches the maximum
     * extracted package size so recovery space is based on the actual preserved directory.
     */
    static long packageTreeBytes(File home) throws IOException {
        if (home == null) throw new IOException("Pasta de runtime ausente para medição.");
        File canonical = home.getCanonicalFile();
        if (!canonical.equals(home.getAbsoluteFile()) || !canonical.isDirectory()) {
            throw new IOException("Pasta candidata inválida ou contém alias simbólico.");
        }
        long[] counts = new long[] {0L, 0L};
        measurePackageNode(canonical, canonical, counts);
        return counts[1];
    }

    private static void measurePackageNode(File rootHome, File node, long[] counts) throws IOException {
        if (++counts[0] > MAX_TREE_ENTRIES) throw new IOException("Runtime contém arquivos demais para medir.");
        File canonical = node.getCanonicalFile();
        String rootPath = rootHome.getCanonicalPath();
        String canonicalPath = canonical.getCanonicalPath();
        if (!canonicalPath.equals(node.getAbsolutePath())
                || (!rootPath.equals(canonicalPath) && !canonicalPath.startsWith(rootPath + File.separator))) {
            throw new IOException("Link simbólico ou caminho fora do runtime encontrado durante a medição.");
        }
        if (node.isDirectory()) {
            File[] children = node.listFiles();
            if (children == null) throw new IOException("Não foi possível listar arquivos do runtime.");
            java.util.Arrays.sort(children, new Comparator<File>() {
                @Override public int compare(File left, File right) {
                    return left.getName().compareTo(right.getName());
                }
            });
            for (File child : children) measurePackageNode(rootHome, child, counts);
        } else if (node.isFile()) {
            long length = node.length();
            if (length < 0 || length > MAX_PACKAGE_TREE_BYTES - counts[1]) {
                throw new IOException("Runtime existente excede o limite de extração suportado.");
            }
            counts[1] += length;
        } else {
            throw new IOException("Tipo de arquivo não suportado na pasta de runtime.");
        }
    }

    private String fingerprintTree(File home) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 indisponível.", e); }
        long[] counts = new long[] {0L, 0L};
        hashNode(home, home, digest, counts);
        byte[] bytes = digest.digest();
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }

    private void hashNode(File rootHome, File node, MessageDigest digest, long[] counts) throws IOException {
        if (++counts[0] > MAX_TREE_ENTRIES) throw new IOException("Runtime contém arquivos demais para validar.");
        File canonical = node.getCanonicalFile();
        String rootPath = rootHome.getCanonicalPath();
        String canonicalPath = canonical.getCanonicalPath();
        String absolutePath = node.getAbsolutePath();
        if (!rootPath.equals(canonicalPath) && !canonicalPath.startsWith(rootPath + File.separator)) {
            throw new IOException("Link ou caminho sai da pasta do runtime.");
        }
        if (!canonicalPath.equals(absolutePath)) throw new IOException("Link simbólico no runtime não é permitido.");
        String relative = rootPath.equals(canonicalPath) ? "" : canonicalPath.substring(rootPath.length() + 1);
        byte[] name = relative.getBytes(UTF8);
        digest.update((byte) (node.isDirectory() ? 1 : 2));
        updateInt(digest, name.length);
        digest.update(name);
        if (node.isDirectory()) {
            File[] children = node.listFiles();
            if (children == null) throw new IOException("Não foi possível listar arquivos do runtime.");
            java.util.Arrays.sort(children, new Comparator<File>() {
                @Override public int compare(File left, File right) { return left.getName().compareTo(right.getName()); }
            });
            for (File child : children) hashNode(rootHome, child, digest, counts);
        } else if (node.isFile()) {
            long length = node.length();
            long modified = node.lastModified();
            if (length < 0 || length > MAX_TREE_BYTES - counts[1]) {
                throw new IOException("Runtime excede o limite de verificação.");
            }
            updateLong(digest, length);
            InputStream in = new BufferedInputStream(new FileInputStream(node));
            long readTotal = 0;
            try {
                byte[] buffer = new byte[32768];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    readTotal += read;
                    if (readTotal > length || readTotal > MAX_TREE_BYTES - counts[1]) {
                        throw new IOException("Arquivo mudou ou runtime excedeu o limite durante a verificação.");
                    }
                    digest.update(buffer, 0, read);
                }
            } finally { in.close(); }
            if (readTotal != length || node.length() != length || node.lastModified() != modified
                    || !node.getCanonicalPath().equals(node.getAbsolutePath())) {
                throw new IOException("Arquivo mudou durante a verificação do runtime.");
            }
            counts[1] += readTotal;
        } else {
            throw new IOException("Tipo de arquivo não suportado no runtime.");
        }
    }

    private static boolean isElf(File file, boolean executable) {
        if (!file.isFile() || file.length() < 64) return false;
        FileInputStream in = null;
        try {
            byte[] h = new byte[64];
            in = new FileInputStream(file);
            int offset = 0;
            while (offset < h.length) {
                int count = in.read(h, offset, h.length - offset);
                if (count < 0) return false;
                offset += count;
            }
            int type = (h[16] & 255) | ((h[17] & 255) << 8);
            int headerSize = (h[52] & 255) | ((h[53] & 255) << 8);
            int machine = (h[18] & 255) | ((h[19] & 255) << 8);
            return h[0] == 0x7f && h[1] == 'E' && h[2] == 'L' && h[3] == 'F'
                    && (h[4] & 255) == 2 && (h[5] & 255) == 1 && (h[6] & 255) == 1
                    && (executable ? (type == 2 || type == 3) : type == 3)
                    && machine == 183 && (h[20] & 255) == 1 && h[21] == 0 && h[22] == 0 && h[23] == 0
                    && headerSize == 64;
        } catch (IOException e) { return false; }
        finally { if (in != null) try { in.close(); } catch (IOException ignored) { } }
    }

    private static String readUtf8(File file) throws IOException {
        long length = file.length();
        long modified = file.lastModified();
        if (length <= 0 || length > 65536) throw new IOException("Arquivo release excede o limite.");
        ByteArrayOutputStreamCompat output = new ByteArrayOutputStreamCompat();
        FileInputStream in = new FileInputStream(file);
        int total = 0;
        try {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > 65536) throw new IOException("Arquivo release excede o limite.");
                output.write(buffer, 0, count);
            }
        } finally { in.close(); }
        if (total != length || file.length() != length || file.lastModified() != modified) {
            throw new IOException("Arquivo release mudou durante a leitura.");
        }
        return new String(output.toByteArray(), UTF8);
    }

    private static int parseMajor(String version) {
        if (version.startsWith("1.8.") || "1.8".equals(version)) return 8;
        int dot = version.indexOf('.');
        try { return Integer.parseInt(dot < 0 ? version : version.substring(0, dot)); }
        catch (NumberFormatException e) { return -1; }
    }

    private static void updateInt(MessageDigest d, int value) {
        d.update((byte) (value >>> 24)); d.update((byte) (value >>> 16));
        d.update((byte) (value >>> 8)); d.update((byte) value);
    }
    private static void updateLong(MessageDigest d, long value) {
        updateInt(d, (int) (value >>> 32)); updateInt(d, (int) value);
    }
    private static boolean safeDigest(String value) { return value != null && value.matches("(?i)[0-9a-f]{64}"); }
    private static String join(List<String> values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) { if (result.length() > 0) result.append(" "); result.append(value); }
        return result.toString();
    }
    private static String safeMessage(IOException error) {
        String message = error.getMessage();
        return message == null || message.length() == 0 ? "Não foi possível validar o runtime." : message;
    }
    private static Entry unavailable(String id, File home, String problem) {
        List<String> problems = new ArrayList<String>(); problems.add(problem);
        return new Entry(id, home, -1, null, false, false, problems, null);
    }

    private static final class Validation {
        final int major; final boolean compatible; final String fingerprint; final List<String> problems;
        Validation(int major, boolean compatible, String fingerprint, List<String> problems) {
            this.major = major; this.compatible = compatible; this.fingerprint = fingerprint; this.problems = problems;
        }
    }

    /** Immutable UI-safe description; validatedForUse is not an execution/launch guarantee. */
    public static final class Entry {
        public final String id;
        public final File javaHome;
        public final int javaMajor;
        /** Digest of the downloaded archive, only when installed by the verified installer this session. */
        public final String sourceArchiveSha256;
        public final boolean validatedForUse;
        public final boolean deviceCompatible;
        public final List<String> problems;
        private final String treeFingerprint;

        private Entry(String id, File home, int major, String archiveSha, boolean validated,
                boolean compatible, List<String> problems, String fingerprint) {
            this.id = id; this.javaHome = home; this.javaMajor = major;
            this.sourceArchiveSha256 = archiveSha; this.validatedForUse = validated;
            this.deviceCompatible = compatible;
            this.problems = Collections.unmodifiableList(new ArrayList<String>(problems));
            this.treeFingerprint = fingerprint;
        }
        public String getJavaExecutablePath() { return new File(javaHome, "bin/java").getAbsolutePath(); }
        public String getJvmLibraryPath() {
            String[] layouts = {"lib/server/libjvm.so", "lib/aarch64/server/libjvm.so",
                    "lib/client/libjvm.so", "lib/aarch64/client/libjvm.so",
                    "lib/arm64-v8a/server/libjvm.so", "lib/arm64-v8a/client/libjvm.so",
                    "jre/lib/aarch64/server/libjvm.so", "jre/lib/aarch64/client/libjvm.so"};
            for (String layout : layouts) {
                File candidate = new File(javaHome, layout);
                if (candidate.isFile()) return candidate.getAbsolutePath();
            }
            return new File(javaHome, layouts[0]).getAbsolutePath();
        }
        /** Always false: this catalog does not execute or load an Android JNI launcher. */
        public boolean isLaunchable() { return false; }
        String verifiedTreeFingerprint() {
            return validatedForUse ? treeFingerprint : null;
        }
        String fingerprintForTestsAndInternalUse() { return treeFingerprint; }
    }

    /** Current immutable catalog snapshot, in stable ID order. */
    public synchronized List<Entry> snapshot() {
        List<Entry> copy = new ArrayList<Entry>(entries.values());
        Collections.sort(copy, new Comparator<Entry>() {
            @Override public int compare(Entry left, Entry right) { return left.id.compareTo(right.id); }
        });
        return Collections.unmodifiableList(copy);
    }

    /** Minimal replacement for ByteArrayOutputStream.write(byte[], int, int) checked exception. */
    private static final class ByteArrayOutputStreamCompat extends java.io.ByteArrayOutputStream {
        @Override public synchronized void write(byte[] bytes, int offset, int length) {
            super.write(bytes, offset, length);
        }
    }
}
