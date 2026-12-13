package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Read-only, fail-closed inventory of Android ARM64 runtime artifacts. It parses ELF headers but
 * never loads or executes a library, detects a JVM build, or claims that Minecraft can launch.
 * A clean result only means that the requested files passed these limited static checks.
 */
public final class AndroidNativeRuntimeAnalyzer {
    private static final int MIN_ANDROID_API = 23;
    private static final int MAX_SCAN_ENTRIES = 20000;
    private static final int MAX_SCAN_DEPTH = 64;
    private static final int MAX_PROGRAM_HEADERS = 1024;
    private static final int ELF_HEADER_SIZE = 64;
    private static final int ET_DYN = 3;
    private static final int EM_AARCH64 = 183;

    private AndroidNativeRuntimeAnalyzer() {
    }

    /**
     * Analyze two roots independently: Java home can have layouts such as lib/server/libjvm.so,
     * jre/lib/aarch64/server/libjvm.so, or lib/aarch64/server/libjvm.so; nativeRoot may use any
     * nested directory layout. Symlinks resolving outside their respective roots are rejected.
     */
    public static Report analyze(File javaHome, int declaredJavaMajor, File nativeRoot,
            Requirements requirements, int androidApi, boolean deviceHasArm64Abi) {
        List<String> problems = new ArrayList<String>();
        List<Component> components = new ArrayList<Component>();
        if (requirements == null) {
            requirements = Requirements.defaults(8, GraphicsBridge.GL4ES);
            problems.add("Os requisitos não foram configurados; nenhum resultado pode ser considerado completo.");
        }
        if (androidApi < MIN_ANDROID_API) {
            problems.add("Android API 23 ou superior é necessário (API informada: " + androidApi + ").");
        }
        if (!deviceHasArm64Abi) {
            problems.add("O dispositivo não anuncia a ABI arm64-v8a.");
        }
        if (!isSupportedJavaMajor(declaredJavaMajor)) {
            problems.add("Versão Java declarada inválida: são aceitos Java 8, 17, 21 ou 25.");
        }
        if (!isSupportedJavaMajor(requirements.requiredJavaMajor)) {
            problems.add("Versão Java exigida inválida: são aceitos Java 8, 17, 21 ou 25.");
        } else if (declaredJavaMajor != requirements.requiredJavaMajor) {
            problems.add("Java " + requirements.requiredJavaMajor + " é exigido, mas foi declarado Java "
                    + declaredJavaMajor + ".");
        }

        File canonicalJavaHome = canonicalDirectory(javaHome, "JAVA_HOME", problems);
        File canonicalNativeRoot = canonicalDirectory(nativeRoot, "pasta de bibliotecas", problems);
        Map<String, File> javaFiles = canonicalJavaHome == null
                ? Collections.<String, File>emptyMap() : collectFiles(canonicalJavaHome, problems);
        Map<String, File> nativeFiles = canonicalNativeRoot == null
                ? Collections.<String, File>emptyMap() : collectFiles(canonicalNativeRoot, problems);

        List<File> jvms = matching(javaFiles, "libjvm.so");
        if (jvms.size() != 1) {
            String detail = jvms.isEmpty() ? "libjvm.so não encontrado em JAVA_HOME (layouts comuns são aceitos)."
                    : "Mais de um libjvm.so foi encontrado; selecione um JAVA_HOME sem JVM ambígua.";
            components.add(new Component("jvm", "JVM ARM64", State.MISSING, detail));
            problems.add(detail);
        } else {
            String error = validateElf(jvms.get(0), canonicalJavaHome);
            if (error == null) {
                components.add(new Component("jvm", "JVM ARM64", State.VALIDATED,
                        "libjvm.so tem cabeçalho ELF64 AArch64 válido; a JVM não foi executada."));
            } else {
                String detail = "libjvm.so inválido: " + error;
                components.add(new Component("jvm", "JVM ARM64", State.INVALID, detail));
                problems.add(detail);
            }
        }

        List<File> sharedLibraries = sharedLibraries(nativeFiles);
        if (sharedLibraries.isEmpty()) {
            String detail = "Nenhuma biblioteca nativa .so foi encontrada na pasta de bibliotecas.";
            components.add(new Component("arm64-native-libraries", "Bibliotecas nativas ARM64",
                    State.MISSING, detail));
            problems.add(detail);
        } else {
            boolean allValid = true;
            for (int i = 0; i < sharedLibraries.size(); i++) {
                File library = sharedLibraries.get(i);
                String error = validateElf(library, canonicalNativeRoot);
                if (error != null) {
                    allValid = false;
                    problems.add("Biblioteca nativa inválida (" + relative(canonicalNativeRoot, library)
                            + "): " + error);
                }
            }
            String detail = allValid
                    ? sharedLibraries.size() + " biblioteca(s) .so passaram pela validação ELF AArch64."
                    : "Uma ou mais bibliotecas .so não passaram pela validação ELF AArch64.";
            components.add(new Component("arm64-native-libraries", "Bibliotecas nativas ARM64",
                    allValid ? State.VALIDATED : State.INVALID, detail));
        }

        if (requirements.requireOpenAl) {
            requireOne(components, problems, nativeFiles, canonicalNativeRoot, "audio-openal", "OpenAL",
                    new String[] {"libopenal.so", "libopenal64.so"});
        }
        if (requirements.requireLwjgl2) {
            requireOne(components, problems, nativeFiles, canonicalNativeRoot, "lwjgl-2", "LWJGL 2",
                    new String[] {"liblwjgl.so", "liblwjgl64.so"});
        }
        if (requirements.requireLwjgl3) {
            requireOne(components, problems, nativeFiles, canonicalNativeRoot, "lwjgl-3-core", "LWJGL 3 (core)",
                    new String[] {"liblwjgl.so"});
            requireOne(components, problems, nativeFiles, canonicalNativeRoot, "lwjgl-3-opengl", "LWJGL 3 (OpenGL)",
                    new String[] {"liblwjgl_opengl.so"});
            if (requirements.requireLwjgl3Glfw) {
                requireOne(components, problems, nativeFiles, canonicalNativeRoot, "lwjgl-3-glfw", "LWJGL 3 (GLFW)",
                        new String[] {"liblwjgl_glfw.so"});
            }
        }

        if (requirements.graphicsBridge == GraphicsBridge.GL4ES) {
            requireOne(components, problems, nativeFiles, canonicalNativeRoot, "graphics-gl4es", "Ponte gráfica GL4ES",
                    new String[] {"libgl4es.so", "libgl4es_114.so"});
        } else if (requirements.graphicsBridge == GraphicsBridge.ZINK) {
            requireOne(components, problems, nativeFiles, canonicalNativeRoot, "graphics-zink-loader", "Loader Vulkan para Zink",
                    new String[] {"libvulkan.so", "libvulkan.so.1"});
            requireOne(components, problems, nativeFiles, canonicalNativeRoot, "graphics-zink-driver", "Driver Zink",
                    new String[] {"libvulkan_zink.so", "libzink.so", "zink_dri.so"});
        } else {
            problems.add("A ponte gráfica exigida não foi especificada (GL4ES ou Zink).");
        }

        for (String requiredName : requirements.requiredNativeLibraryNames) {
            if (requiredName == null || requiredName.length() == 0) {
                problems.add("Há um nome de biblioteca nativa obrigatório vazio.");
            } else {
                requireOne(components, problems, nativeFiles, canonicalNativeRoot, "native:" + requiredName,
                        "Biblioteca nativa exigida " + requiredName, new String[] {requiredName});
            }
        }

        if (requirements.requireCaciocavallo) {
            Map<String, File> javaAndNativeFiles = new LinkedHashMap<String, File>(javaFiles);
            javaAndNativeFiles.putAll(nativeFiles);
            List<File> cacio = matchingPrefixSuffix(javaAndNativeFiles, "caciocavallo", ".jar");
            cacio.addAll(matchingPrefixSuffix(javaAndNativeFiles, "cacio-shared", ".jar"));
            cacio.addAll(matchingPrefixSuffix(javaAndNativeFiles, "cacio-tta", ".jar"));
            if (cacio.isEmpty()) {
                String detail = "JAR do Caciocavallo/AWT não encontrado; isso não é uma biblioteca ELF.";
                components.add(new Component("caciocavallo-awt", "Caciocavallo (AWT)", State.MISSING, detail));
                problems.add(detail);
            } else {
                String detail = "JAR encontrado, mas dependências, classes e compatibilidade não foram executadas.";
                components.add(new Component("caciocavallo-awt", "Caciocavallo (AWT)", State.PRESENT_UNVERIFIED,
                        detail));
                problems.add("Caciocavallo/AWT está presente, mas não validado: " + detail);
            }
        }

        return new Report(problems.isEmpty(), components, problems);
    }

    private static void requireOne(List<Component> components, List<String> problems,
            Map<String, File> files, File requiredRoot, String id, String label, String[] aliases) {
        Map<String, File> uniqueFound = new LinkedHashMap<String, File>();
        for (String alias : aliases) {
            for (File file : matching(files, alias)) uniqueFound.put(file.getPath(), file);
        }
        List<File> found = new ArrayList<File>(uniqueFound.values());
        if (found.isEmpty()) {
            String detail = label + " não encontrado (nomes aceitos: " + join(aliases) + ").";
            components.add(new Component(id, label, State.MISSING, detail));
            problems.add(detail);
            return;
        }
        boolean valid = true;
        for (File file : found) {
            String error = validateElf(file, requiredRoot);
            if (error != null) {
                valid = false;
                problems.add(label + " inválido (" + file.getName() + "): " + error);
            }
        }
        String detail = valid
                ? "Encontrado(s) " + found.size() + " artefato(s) com cabeçalho ELF64 AArch64 válido; não carregado(s)."
                : "Um ou mais artefatos encontrados não passaram pela validação ELF AArch64.";
        components.add(new Component(id, label, valid ? State.VALIDATED : State.INVALID, detail));
    }

    private static String validateElf(File file, File requiredRoot) {
        try {
            File canonical = file.getCanonicalFile();
            if (requiredRoot != null && !isInside(requiredRoot, canonical)) {
                return "caminho simbólico resolve para fora da pasta permitida";
            }
            if (!canonical.isFile()) {
                return "não é arquivo regular";
            }
            long length = canonical.length();
            if (length < ELF_HEADER_SIZE) {
                return "arquivo truncado (" + length + " bytes; ELF64 exige ao menos 64)";
            }
            byte[] h = new byte[ELF_HEADER_SIZE];
            FileInputStream input = new FileInputStream(canonical);
            try {
                int offset = 0;
                while (offset < h.length) {
                    int count = input.read(h, offset, h.length - offset);
                    if (count < 0) {
                        return "arquivo truncado durante a leitura";
                    }
                    offset += count;
                }
            } finally {
                input.close();
            }
            if ((h[0] & 255) != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') {
                return "assinatura ELF ausente";
            }
            if ((h[4] & 255) != 2) return "não é ELFCLASS64";
            if ((h[5] & 255) != 1) return "não é little-endian";
            if ((h[6] & 255) != 1 || uint32(h, 20) != 1) return "versão ELF inválida";
            if (uint16(h, 16) != ET_DYN) return "tipo ELF não é ET_DYN (biblioteca compartilhada)";
            if (uint16(h, 18) != EM_AARCH64) return "máquina ELF não é AArch64";
            if (uint16(h, 52) != ELF_HEADER_SIZE) return "tamanho do cabeçalho ELF64 inválido";
            long phoff = uint64(h, 32);
            int phentsize = uint16(h, 54);
            int phnum = uint16(h, 56);
            if (phoff < ELF_HEADER_SIZE || phentsize != 56 || phnum == 0
                    || phnum > MAX_PROGRAM_HEADERS || phnum == 0xffff) {
                return "tabela de segmentos ELF ausente ou inválida";
            }
            long tableBytes = (long) phentsize * (long) phnum;
            if (phoff > length - tableBytes) return "tabela de segmentos excede o tamanho do arquivo";
            java.io.RandomAccessFile random = new java.io.RandomAccessFile(canonical, "r");
            boolean hasLoadSegment = false;
            try {
                random.seek(phoff);
                byte[] segment = new byte[phentsize];
                for (int i = 0; i < phnum; i++) {
                    random.readFully(segment);
                    long fileOffset = uint64(segment, 8);
                    long fileSize = uint64(segment, 32);
                    if (fileOffset < 0 || fileSize < 0 || fileOffset > length
                            || fileSize > length - fileOffset) {
                        return "segmento ELF excede o tamanho do arquivo";
                    }
                    if (uint32(segment, 0) == 1) {
                        long memorySize = uint64(segment, 40);
                        if (memorySize < 0 || memorySize < fileSize) {
                            return "segmento PT_LOAD ELF tem tamanhos inconsistentes";
                        }
                        hasLoadSegment = true;
                    }
                }
            } finally {
                random.close();
            }
            if (!hasLoadSegment) return "ELF não contém segmento PT_LOAD";
            return null;
        } catch (IOException e) {
            return "falha ao ler ou canonicalizar o arquivo";
        } catch (SecurityException e) {
            return "acesso ao arquivo negado";
        }
    }

    private static long uint32(byte[] b, int offset) {
        return ((long) b[offset] & 255L) | (((long) b[offset + 1] & 255L) << 8)
                | (((long) b[offset + 2] & 255L) << 16) | (((long) b[offset + 3] & 255L) << 24);
    }

    /** Returns -1 for unsigned 64-bit values that cannot safely fit in a Java signed long. */
    private static long uint64(byte[] b, int offset) {
        if ((b[offset + 7] & 128) != 0) return -1L;
        long value = 0L;
        for (int i = 7; i >= 0; i--) {
            value |= ((long) b[offset + i] & 255L) << (i * 8);
        }
        return value;
    }

    private static int uint16(byte[] b, int offset) {
        return (b[offset] & 255) | ((b[offset + 1] & 255) << 8);
    }

    private static File canonicalDirectory(File path, String label, List<String> problems) {
        if (path == null) {
            problems.add(label + " não configurado.");
            return null;
        }
        try {
            File canonical = path.getCanonicalFile();
            if (!canonical.isDirectory()) {
                problems.add(label + " não existe como pasta.");
                return null;
            }
            return canonical;
        } catch (IOException e) {
            problems.add("Não foi possível verificar " + label + ".");
            return null;
        } catch (SecurityException e) {
            problems.add("Acesso negado à pasta " + label + ".");
            return null;
        }
    }

    private static Map<String, File> collectFiles(File root, List<String> problems) {
        Map<String, File> files = new LinkedHashMap<String, File>();
        Set<String> visitedDirectories = new HashSet<String>();
        List<File> pending = new ArrayList<File>();
        pending.add(root);
        int scanned = 0;
        while (!pending.isEmpty()) {
            File directory = pending.remove(pending.size() - 1);
            try {
                File canonicalDirectory = directory.getCanonicalFile();
                if (!isInside(root, canonicalDirectory)) {
                    problems.add("Foi ignorado um diretório simbólico que sai da pasta permitida.");
                    continue;
                }
                String canonicalPath = canonicalDirectory.getPath();
                if (!visitedDirectories.add(canonicalPath)) continue;
                File[] children = canonicalDirectory.listFiles();
                if (children == null) {
                    problems.add("Não foi possível listar um diretório em " + root.getName() + ".");
                    continue;
                }
                java.util.Arrays.sort(children, new Comparator<File>() {
                    public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
                });
                for (File child : children) {
                    scanned++;
                    if (scanned > MAX_SCAN_ENTRIES) {
                        problems.add("Varredura interrompida: limite de " + MAX_SCAN_ENTRIES + " entradas excedido.");
                        return files;
                    }
                    File canonical = child.getCanonicalFile();
                    if (!isInside(root, canonical)) {
                        problems.add("Foi ignorado um caminho simbólico que sai da pasta " + root.getName() + ".");
                        continue;
                    }
                    if (canonical.isDirectory()) {
                        if (depth(root, canonical) <= MAX_SCAN_DEPTH) pending.add(canonical);
                        else problems.add("Varredura interrompida por profundidade excessiva em " + root.getName() + ".");
                    } else if (canonical.isFile()) {
                        files.put(canonical.getPath(), canonical);
                    }
                }
            } catch (IOException e) {
                problems.add("Não foi possível verificar uma entrada em " + root.getName() + ".");
            } catch (SecurityException e) {
                problems.add("Acesso negado durante a varredura de " + root.getName() + ".");
            }
        }
        return files;
    }

    private static int depth(File root, File child) {
        String rootPath = root.getPath();
        String childPath = child.getPath();
        if (rootPath.equals(childPath)) return 0;
        String relative = childPath.substring(rootPath.length());
        int depth = 0;
        for (int i = 0; i < relative.length(); i++) if (relative.charAt(i) == File.separatorChar) depth++;
        return depth;
    }

    private static boolean isInside(File root, File child) {
        String rootPath = root.getPath();
        String childPath = child.getPath();
        return childPath.equals(rootPath) || childPath.startsWith(rootPath.endsWith(File.separator)
                ? rootPath : rootPath + File.separator);
    }

    private static List<File> matching(Map<String, File> files, String expectedName) {
        List<File> found = new ArrayList<File>();
        String expected = expectedName.toLowerCase(Locale.US);
        for (File file : files.values()) {
            String name = file.getName().toLowerCase(Locale.US);
            if (name.equals(expected) || name.startsWith(expected + ".")) found.add(file);
        }
        return found;
    }

    private static List<File> matchingPrefixSuffix(Map<String, File> files, String prefix, String suffix) {
        List<File> found = new ArrayList<File>();
        for (File file : files.values()) {
            String name = file.getName().toLowerCase(Locale.US);
            if (name.startsWith(prefix) && name.endsWith(suffix)) found.add(file);
        }
        return found;
    }

    private static List<File> sharedLibraries(Map<String, File> files) {
        List<File> result = new ArrayList<File>();
        for (File file : files.values()) {
            String name = file.getName().toLowerCase(Locale.US);
            if (name.endsWith(".so") || name.contains(".so.")) result.add(file);
        }
        return result;
    }

    private static boolean isSupportedJavaMajor(int major) {
        return major == 8 || major == 17 || major == 21 || major == 25;
    }

    private static String relative(File root, File file) {
        if (root == null) return file.getName();
        String base = root.getPath();
        return file.getPath().startsWith(base) ? file.getPath().substring(base.length()) : file.getName();
    }

    private static String join(String[] values) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) result.append(" ou ");
            result.append(values[i]);
        }
        return result.toString();
    }

    public enum GraphicsBridge { GL4ES, ZINK }
    public enum State { VALIDATED, PRESENT_UNVERIFIED, MISSING, INVALID }

    /** Caller supplies game-specific needs; only the selected bridge and requested LWJGLs are required. */
    public static final class Requirements {
        public final int requiredJavaMajor;
        public final boolean requireOpenAl;
        public final boolean requireLwjgl2;
        public final boolean requireLwjgl3;
        public final boolean requireLwjgl3Glfw;
        public final boolean requireCaciocavallo;
        public final GraphicsBridge graphicsBridge;
        public final List<String> requiredNativeLibraryNames;

        public Requirements(int requiredJavaMajor, boolean requireOpenAl, boolean requireLwjgl2,
                boolean requireLwjgl3, boolean requireLwjgl3Glfw, boolean requireCaciocavallo,
                GraphicsBridge graphicsBridge, List<String> requiredNativeLibraryNames) {
            this.requiredJavaMajor = requiredJavaMajor;
            this.requireOpenAl = requireOpenAl;
            this.requireLwjgl2 = requireLwjgl2;
            this.requireLwjgl3 = requireLwjgl3;
            this.requireLwjgl3Glfw = requireLwjgl3Glfw;
            this.requireCaciocavallo = requireCaciocavallo;
            this.graphicsBridge = graphicsBridge;
            this.requiredNativeLibraryNames = requiredNativeLibraryNames == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(requiredNativeLibraryNames));
        }

        public static Requirements defaults(int javaMajor, GraphicsBridge bridge) {
            return new Requirements(javaMajor, true, false, true, true, false, bridge,
                    Collections.<String>emptyList());
        }
    }

    public static final class Component {
        public final String id;
        public final String name;
        public final State state;
        public final String detail;

        private Component(String id, String name, State state, String detail) {
            this.id = id;
            this.name = name;
            this.state = state;
            this.detail = detail;
        }
    }

    /** Even complete artifact checks never represent a launch-ready or loaded runtime. */
    public static final class Report {
        public final boolean requestedArtifactsValidated;
        public final List<Component> components;
        public final List<String> problems;

        private Report(boolean validated, List<Component> components, List<String> problems) {
            this.requestedArtifactsValidated = validated;
            this.components = Collections.unmodifiableList(new ArrayList<Component>(components));
            this.problems = Collections.unmodifiableList(new ArrayList<String>(problems));
        }

        public String launchStatus() {
            return "NOT_LAUNCHABLE_NO_NATIVE_RUNTIME_LOADED_OR_LAUNCH_BRIDGE_VALIDATED";
        }
    }
}
