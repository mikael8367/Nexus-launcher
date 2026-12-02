package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Fail-closed, read-only checks for Android ARM64 JVM artifacts. This class does not load native
 * code, execute a JVM, or claim that a runtime is launchable; a real JNI/native launcher bridge is
 * still required.
 */
public final class AndroidRuntimeInspector {
    private static final int MIN_ANDROID_API = 23;
    private static final int ELFCLASS64 = 2;
    private static final int ELFDATA2LSB = 1;
    private static final int ET_DYN = 3;
    private static final int EM_AARCH64 = 183;
    private static final int EV_CURRENT = 1;
    private static final int ELF_HEADER_BYTES = 64;

    private AndroidRuntimeInspector() {
    }

    /**
     * Inspect a runtime's libjvm and the actual ARM64 shared libraries the installer says it needs.
     * The JVM path is relative to javaHome and is canonicalized to reject path traversal and
     * symlinks escaping that directory. The bridge path must name the native bridge shipped by the
     * app; it is inspected, never loaded. Caller-provided major versions are declarations, not
     * discovered by running untrusted binaries.
     */
    public static Inspection inspect(File javaHome, String jvmRelativePath, File bridgeLibrary,
            List<File> requiredNativeLibraries, int declaredJavaMajor, int requiredJavaMajor,
            int androidApi, boolean deviceHasArm64Abi) {
        List<String> problems = new ArrayList<String>();
        if (androidApi < MIN_ANDROID_API) {
            problems.add("Android API " + MIN_ANDROID_API + " ou superior é necessário.");
        }
        if (!deviceHasArm64Abi) {
            problems.add("Este dispositivo não anuncia a ABI arm64-v8a.");
        }
        if (!isSupportedJavaMajor(declaredJavaMajor)) {
            problems.add("O runtime deve declarar Java 8, 17, 21 ou 25.");
        }
        if (!isSupportedJavaMajor(requiredJavaMajor)) {
            problems.add("A versão Java exigida deve ser Java 8, 17, 21 ou 25.");
        }
        if (isSupportedJavaMajor(requiredJavaMajor) && declaredJavaMajor != requiredJavaMajor) {
            problems.add("A versão Java do runtime não corresponde à exigida pelos metadados do jogo.");
        }

        File canonicalHome = canonicalDirectory(javaHome, "JAVA_HOME", problems);
        File jvm = resolveInside(canonicalHome, jvmRelativePath, "libjvm", problems);
        if (jvm != null) {
            inspectElf(jvm, "libjvm", problems);
        }
        inspectElf(bridgeLibrary, "ponte JNI do app", problems);
        if (requiredNativeLibraries == null || requiredNativeLibraries.isEmpty()) {
            problems.add("A lista de bibliotecas nativas obrigatórias não foi fornecida.");
        } else {
            for (int i = 0; i < requiredNativeLibraries.size(); i++) {
                inspectElf(requiredNativeLibraries.get(i), "biblioteca nativa " + (i + 1), problems);
            }
        }

        return new Inspection(problems.isEmpty(), problems);
    }

    private static boolean isSupportedJavaMajor(int major) {
        return major == 8 || major == 17 || major == 21 || major == 25;
    }

    private static File canonicalDirectory(File directory, String label, List<String> problems) {
        if (directory == null) {
            problems.add(label + " não foi configurado.");
            return null;
        }
        try {
            File canonical = directory.getCanonicalFile();
            if (!canonical.isDirectory()) {
                problems.add(label + " não aponta para uma pasta existente.");
                return null;
            }
            return canonical;
        } catch (IOException e) {
            problems.add("Não foi possível verificar " + label + ".");
            return null;
        }
    }

    private static File resolveInside(File root, String relativePath, String label,
            List<String> problems) {
        if (root == null || relativePath == null || relativePath.length() == 0) {
            problems.add("O caminho de " + label + " não foi configurado.");
            return null;
        }
        try {
            File candidate = new File(root, relativePath).getCanonicalFile();
            String rootPath = root.getCanonicalPath();
            String candidatePath = candidate.getCanonicalPath();
            if (!isStrictChild(rootPath, candidatePath)) {
                problems.add("O caminho de " + label + " sai da pasta do runtime.");
                return null;
            }
            if (!candidate.isFile()) {
                problems.add(label + " não foi encontrado como arquivo regular.");
                return null;
            }
            return candidate;
        } catch (IOException e) {
            problems.add("Não foi possível verificar o caminho de " + label + ".");
            return null;
        }
    }

    private static boolean isStrictChild(String rootPath, String candidatePath) {
        String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        return candidatePath.startsWith(prefix);
    }

    private static void inspectElf(File file, String label, List<String> problems) {
        if (file == null) {
            problems.add(label + " não foi configurada.");
            return;
        }
        try {
            File canonical = file.getCanonicalFile();
            if (!canonical.isFile()) {
                problems.add(label + " não existe como arquivo regular.");
                return;
            }
            byte[] header = new byte[ELF_HEADER_BYTES];
            FileInputStream input = new FileInputStream(canonical);
            int offset = 0;
            try {
                while (offset < header.length) {
                    int count = input.read(header, offset, header.length - offset);
                    if (count < 0) {
                        break;
                    }
                    offset += count;
                }
            } finally {
                input.close();
            }
            if (offset < ELF_HEADER_BYTES || header[0] != 0x7f || header[1] != 'E'
                    || header[2] != 'L' || header[3] != 'F'
                    || (header[4] & 0xff) != ELFCLASS64
                    || (header[5] & 0xff) != ELFDATA2LSB
                    || (header[6] & 0xff) != EV_CURRENT
                    || ((header[16] & 0xff) | ((header[17] & 0xff) << 8)) != ET_DYN
                    || ((header[18] & 0xff) | ((header[19] & 0xff) << 8)) != EM_AARCH64
                    || (header[20] & 0xff) != EV_CURRENT || header[21] != 0
                    || header[22] != 0 || header[23] != 0
                    || ((header[52] & 0xff) | ((header[53] & 0xff) << 8)) != ELF_HEADER_BYTES) {
                problems.add(label + " não tem cabeçalho ELF64 little-endian AArch64 ET_DYN válido.");
            }
        } catch (IOException e) {
            problems.add("Não foi possível ler " + label + ".");
        }
    }

    /** Artifact-level result only: even a clean result is not permission to launch. */
    public static final class Inspection {
        public final boolean artifactsPassBasicChecks;
        public final List<String> problems;

        private Inspection(boolean artifactsPassBasicChecks, List<String> problems) {
            this.artifactsPassBasicChecks = artifactsPassBasicChecks;
            this.problems = Collections.unmodifiableList(new ArrayList<String>(problems));
        }

        /** Always present, so callers cannot accidentally advertise this as a launch result. */
        public String launchStatus() {
            return "NOT_LAUNCHABLE_NO_VALIDATED_JNI_RUNTIME_ADAPTER";
        }
    }
}
