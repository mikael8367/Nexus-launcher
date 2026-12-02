package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Read-only handoff preflight for a runtime already authenticated by RuntimeRegistry this session.
 * It reselects through the registry (therefore rechecking its tree fingerprint), then requires one
 * libjli.so and a libjvm.so in a recognized JDK/Pojav layout to be bounded, non-symlink ELF64 AArch64 shared
 * objects. It does not load them, resolve dependencies, initialize a VM, or launch a game.
 */
public final class RegisteredRuntimeLibraryPreflight {
    private static final Pattern SHA256 = Pattern.compile("(?i)[0-9a-f]{64}");
    private static final int MAX_ENTRIES = 30000;
    private static final int MAX_DEPTH = 64;
    private static final int ELF_HEADER_SIZE = 64;
    private static final int PROGRAM_HEADER_SIZE = 56;
    private static final int MAX_PROGRAM_HEADERS = 1024;

    private RegisteredRuntimeLibraryPreflight() { }

    /**
     * Connects the existing verified-install result to registration and preflight in one worker-side
     * call. A failed preflight does not delete or rewrite the newly installed runtime; callers must
     * treat the report as a blocker and must not hand the files to a loader.
     */
    public static RegistrationReport registerAndInspect(RuntimeRegistry registry,
            VerifiedRuntimeInstaller.InstallResult installResult) throws IOException {
        if (registry == null || installResult == null) throw new IOException("Registro e resultado de instalação são obrigatórios.");
        synchronized (registry) {
            RuntimeRegistry.Entry registered = registry.registerVerified(installResult);
            Report report = inspect(registry, registered.id, registered.javaMajor);
            return new RegistrationReport(report.artifactsValidated ? registered : null, report);
        }
    }

    /**
     * Run after installation/registration, on a worker thread. Discovery-only or tampered entries
     * are rejected by RuntimeRegistry.select before any candidate can be reported as validated.
     */
    public static Report inspect(RuntimeRegistry registry, String runtimeId, int requiredJavaMajor) {
        if (registry == null) return failed(null, "Registro de runtimes ausente.");
        synchronized (registry) {
            final RuntimeRegistry.Entry selected;
            try {
                selected = registry.select(runtimeId, requiredJavaMajor);
            } catch (IOException | SecurityException e) {
                return failed(runtimeId, safeMessage(e));
            }
            try {
                Report report = inspectSelected(registry, selected);
                if (!report.artifactsValidated) registry.revokeAfterPreflightFailure(selected.id);
                return report;
            } catch (IOException | SecurityException e) {
                registry.revokeAfterPreflightFailure(selected.id);
                return failed(selected.id, safeMessage(e));
            }
        }
    }

    private static Report inspectSelected(RuntimeRegistry registry, RuntimeRegistry.Entry entry)
            throws IOException {
        List<String> problems = new ArrayList<String>();
        if (entry == null || !entry.validatedForUse || !entry.deviceCompatible
                || !SHA256.matcher(entry.sourceArchiveSha256 == null ? "" : entry.sourceArchiveSha256).matches()) {
            problems.add("Runtime sem registro verificado nesta sessão ou sem digest de origem válido.");
            return new Report(entry == null ? null : entry.id, entry == null ? -1 : entry.javaMajor,
                    null, null, null, problems);
        }

        File root = registry.installDirectory().getCanonicalFile();
        File home = entry.javaHome.getCanonicalFile();
        File expectedHome = new File(root, entry.id).getCanonicalFile();
        if (!root.equals(expectedHome.getParentFile()) || !expectedHome.equals(home)
                || !entry.id.equals(home.getName())) {
            problems.add("JAVA_HOME não é o diretório privado autorizado para este runtime.");
            return new Report(entry.id, entry.javaMajor, entry.sourceArchiveSha256, null, null, problems);
        }

        // Pojav's ARM64 runtime layout (including Java 8) keeps both libraries under
        // lib/aarch64/{jli,server}; conventional JDK 9+ uses lib/{server}. Some Java 8
        // distributions retain the nested JRE layout. Accept only these known layouts and
        // reject ambiguity instead of selecting a library by directory traversal order.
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
        File jvm = null;
        if (jvmCandidates.isEmpty()) {
            problems.add("libjvm.so não encontrado em um layout JDK/Pojav ARM64 reconhecido.");
        } else if (jvmCandidates.size() != 1) {
            problems.add("Há mais de um libjvm.so em layouts reconhecidos; runtime ambíguo recusado.");
        } else if (!validateLibrary(jvmCandidates.get(0), home)) {
            problems.add("libjvm.so é link simbólico ou ELF64 AArch64 compartilhado inválido.");
        } else {
            jvm = jvmCandidates.get(0).getCanonicalFile();
        }

        List<File> jliCandidates = new ArrayList<File>();
        collectJli(home, home, 0, new int[] {0}, jliCandidates);
        File jli = null;
        if (jliCandidates.isEmpty()) {
            problems.add("libjli.so não encontrado dentro de JAVA_HOME.");
        } else if (jliCandidates.size() != 1) {
            problems.add("Há mais de um libjli.so; o runtime é ambíguo e foi recusado.");
        } else if (!validateLibrary(jliCandidates.get(0), home)) {
            problems.add("libjli.so não é um ELF64 AArch64 compartilhado válido dentro de JAVA_HOME.");
        } else {
            jli = jliCandidates.get(0).getCanonicalFile();
        }

        if (!problems.isEmpty()) {
            return new Report(entry.id, entry.javaMajor, entry.sourceArchiveSha256,
                    null, null, problems);
        }

        // The registry's first fingerprint check precedes these independent ELF reads. Re-select
        // after inspection to detect changes that raced those reads. Returned paths are advisory:
        // loading by path still needs an atomic/descriptor-based handoff to eliminate TOCTOU.
        RuntimeRegistry.Entry after = registry.select(entry.id, entry.javaMajor);
        if (!entry.fingerprintForTestsAndInternalUse().equals(after.fingerprintForTestsAndInternalUse())
                || !sameDigest(entry.sourceArchiveSha256, after.sourceArchiveSha256)) {
            throw new IOException("Runtime mudou durante o pré-voo; entrega recusada.");
        }
        return new Report(entry.id, entry.javaMajor, entry.sourceArchiveSha256,
                jli, jvm, problems);
    }

    private static void collectJli(File root, File directory, int depth, int[] scanned,
            List<File> matches) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("Profundidade excessiva ao procurar libjli.so.");
        File canonicalDirectory = directory.getCanonicalFile();
        if (!root.equals(canonicalDirectory) && !isInside(root, canonicalDirectory)) {
            throw new IOException("Caminho sai de JAVA_HOME durante a procura de libjli.so.");
        }
        if (!canonicalDirectory.equals(directory.getAbsoluteFile())) {
            throw new IOException("Link simbólico encontrado durante a procura de libjli.so.");
        }
        File[] children = canonicalDirectory.listFiles();
        if (children == null) throw new IOException("Não foi possível listar JAVA_HOME.");
        Arrays.sort(children, new Comparator<File>() {
            @Override public int compare(File left, File right) { return left.getName().compareTo(right.getName()); }
        });
        for (File child : children) {
            if (++scanned[0] > MAX_ENTRIES) throw new IOException("Limite de entradas excedido ao procurar libjli.so.");
            File canonical = child.getCanonicalFile();
            if (!canonical.equals(child.getAbsoluteFile())) {
                throw new IOException("Link simbólico no runtime; pré-voo recusado.");
            }
            if (!canonical.equals(root) && !isInside(root, canonical)) {
                throw new IOException("Caminho sai de JAVA_HOME durante a procura de libjli.so.");
            }
            if (canonical.isDirectory()) {
                collectJli(root, canonical, depth + 1, scanned, matches);
            } else if (canonical.isFile() && "libjli.so".equals(canonical.getName())) {
                matches.add(canonical);
            }
        }
    }

    private static boolean validateLibrary(File file, File root) {
        RandomAccessFile input = null;
        try {
            File canonical = file.getCanonicalFile();
            if (!canonical.equals(file.getAbsoluteFile()) || !isInside(root, canonical)
                    || !canonical.isFile() || canonical.length() < ELF_HEADER_SIZE) return false;
            input = new RandomAccessFile(canonical, "r");
            byte[] header = new byte[ELF_HEADER_SIZE];
            input.readFully(header);
            if ((header[0] & 255) != 0x7f || header[1] != 'E' || header[2] != 'L' || header[3] != 'F'
                    || (header[4] & 255) != 2 || (header[5] & 255) != 1 || (header[6] & 255) != 1
                    || uint16(header, 16) != 3 || uint16(header, 18) != 183
                    || uint32(header, 20) != 1 || uint16(header, 52) != ELF_HEADER_SIZE) return false;
            long phoff = uint64(header, 32);
            int phentsize = uint16(header, 54);
            int phnum = uint16(header, 56);
            long length = input.length();
            if (phoff < ELF_HEADER_SIZE || phentsize != PROGRAM_HEADER_SIZE || phnum < 1
                    || phnum > MAX_PROGRAM_HEADERS || phnum == 0xffff
                    || phoff > length || (long) phnum * phentsize > length - phoff) return false;
            boolean hasLoad = false;
            boolean hasDynamic = false;
            input.seek(phoff);
            byte[] segment = new byte[PROGRAM_HEADER_SIZE];
            for (int i = 0; i < phnum; i++) {
                input.readFully(segment);
                long offset = uint64(segment, 8);
                long fileSize = uint64(segment, 32);
                if (offset < 0 || fileSize < 0 || offset > length || fileSize > length - offset) return false;
                long type = uint32(segment, 0);
                if (type == 1) {
                    long memorySize = uint64(segment, 40);
                    if (memorySize < 0 || memorySize < fileSize || fileSize == 0) return false;
                    hasLoad = true;
                } else if (type == 2) {
                    long memorySize = uint64(segment, 40);
                    if (fileSize == 0 || memorySize < fileSize) return false;
                    hasDynamic = true;
                }
            }
            return hasLoad && hasDynamic;
        } catch (IOException | SecurityException e) {
            return false;
        } finally {
            if (input != null) try { input.close(); } catch (IOException ignored) { }
        }
    }

    private static int uint16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }

    private static long uint32(byte[] bytes, int offset) {
        return ((long) bytes[offset] & 255L) | (((long) bytes[offset + 1] & 255L) << 8)
                | (((long) bytes[offset + 2] & 255L) << 16) | (((long) bytes[offset + 3] & 255L) << 24);
    }

    /** Return -1 for unsigned values which cannot be represented safely by a signed long. */
    private static long uint64(byte[] bytes, int offset) {
        if ((bytes[offset + 7] & 128) != 0) return -1L;
        long value = 0L;
        for (int i = 7; i >= 0; i--) value |= ((long) bytes[offset + i] & 255L) << (i * 8);
        return value;
    }

    private static boolean isInside(File root, File file) {
        String rootPath = root.getPath();
        String filePath = file.getPath();
        return filePath.startsWith(rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator);
    }

    private static boolean sameDigest(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private static Report failed(String id, String problem) {
        return new Report(id, -1, null, null, null, Collections.singletonList(problem));
    }

    private static String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.length() == 0 ? "Não foi possível validar o runtime registrado." : message;
    }

    /** Result of registration and limited file preflight; entry is null when preflight revoked trust. */
    public static final class RegistrationReport {
        /** Non-null only when registration and this static preflight both passed. */
        public final RuntimeRegistry.Entry registeredEntry;
        public final Report preflight;
        private RegistrationReport(RuntimeRegistry.Entry entry, Report report) {
            this.registeredEntry = entry;
            this.preflight = report;
        }
    }

    public static final class Report {
        public final String runtimeId;
        public final int javaMajor;
        /** Digest checked at installation; trustworthiness still depends on the caller's source. */
        public final String sourceArchiveSha256;
        public final File libjli;
        public final File libjvm;
        public final List<String> problems;
        public final boolean artifactsValidated;

        private Report(String runtimeId, int javaMajor, String archiveSha256, File jli, File jvm,
                List<String> problems) {
            this.runtimeId = runtimeId;
            this.javaMajor = javaMajor;
            this.sourceArchiveSha256 = archiveSha256;
            this.libjli = jli;
            this.libjvm = jvm;
            this.problems = Collections.unmodifiableList(new ArrayList<String>(problems));
            this.artifactsValidated = this.problems.isEmpty() && jli != null && jvm != null;
        }

        /** Static file preflight only; this state is never a JVM or game launch authorization. */
        public String launchStatus() {
            return artifactsValidated
                    ? "FILES_VALIDATED_NOT_LAUNCHABLE_NO_VM_CREATED_MAIN_NOT_CALLED"
                    : "PREFLIGHT_FAILED_NOT_LAUNCHABLE";
        }
    }
}
