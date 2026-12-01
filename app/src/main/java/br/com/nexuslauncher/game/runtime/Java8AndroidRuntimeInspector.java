package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Read-only structural inspection of an untrusted Java 8 ARM64 runtime candidate.
 *
 * <p>This does not verify provenance, authenticate a manifest, install, chmod, load, execute,
 * or authorize launching a runtime. Success means only that bounded release metadata and a
 * small set of expected Java 8/AArch64 files passed structural checks. The caller must keep
 * the candidate private and unchanged during inspection: java.io path checks are not an
 * atomic no-follow snapshot and cannot eliminate concurrent replacement (TOCTOU). ELF
 * structure alone does not prove Android API 23/Bionic compatibility.</p>
 */
public final class Java8AndroidRuntimeInspector {
    public static final int MAX_RELEASE_BYTES = 8192;
    private static final int ELF_HEADER_BYTES = 64;
    private static final int ELF64_PROGRAM_HEADER_BYTES = 56;
    private static final int ELF_ET_EXEC = 2;
    private static final int ELF_ET_DYN = 3;
    private static final long MAX_REQUIRED_FILE_BYTES = 512L * 1024L * 1024L;
    private static final Pattern KEY = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Pattern JAVA8_VERSION = Pattern.compile(
            "1\\.8\\.0(?:_[0-9]+)?(?:[-+][A-Za-z0-9._-]+(?:\\+[A-Za-z0-9._-]+)?)?");

    private Java8AndroidRuntimeInspector() { }

    /** Inspect an already-extracted candidate without modifying it. */
    public static Assessment inspect(File candidateRoot) throws IOException {
        if (candidateRoot == null) throw new IllegalArgumentException("candidateRoot is required");
        File canonicalRoot = candidateRoot.getCanonicalFile();
        if (!canonicalRoot.isDirectory()) throw invalid("Raiz candidata não é um diretório.");

        // Java 8 archives may expose the JRE itself or a JDK root containing jre/.
        File runtimeHome = new File(canonicalRoot, "release").isFile()
                ? canonicalRoot : new File(canonicalRoot, "jre").getCanonicalFile();
        if (!runtimeHome.isDirectory() || !isInside(canonicalRoot, runtimeHome)) {
            throw invalid("Não foi encontrado um runtime Java 8 nem uma subpasta jre/.");
        }
        File releaseFile = requireRegularFile(runtimeHome, "release", "release", true);
        InputStream releaseInput = new FileInputStream(releaseFile);
        Map<String, String> release;
        try { release = parseRelease(releaseInput); }
        finally { releaseInput.close(); }

        String version = release.get("JAVA_VERSION");
        if (version == null || !JAVA8_VERSION.matcher(version).matches()) {
            throw invalid("release não declara uma versão Java 8 reconhecida.");
        }
        String architecture = release.get("OS_ARCH");
        if (!"aarch64".equals(architecture)) {
            throw invalid("release deve declarar OS_ARCH=\"aarch64\".");
        }

        File java = requireRegularFile(runtimeHome, "bin/java", "bin/java", true);
        // The official Pojav buildjre8 universal repack converts each *.jar to *.jar.pack
        // and removes the original .jar. The assembled runtime can therefore contain either.
        File rtJar = firstExisting(runtimeHome, new String[] {
                "lib/rt.jar", "lib/rt.jar.pack"
        }, "lib/rt.jar or lib/rt.jar.pack");
        File vm = firstExisting(runtimeHome, new String[] {
                "lib/server/libjvm.so", "lib/client/libjvm.so",
                "lib/aarch64/server/libjvm.so", "lib/aarch64/client/libjvm.so",
                "lib/arm64-v8a/server/libjvm.so", "lib/arm64-v8a/client/libjvm.so"
        }, "libjvm.so");
        File jli = firstExisting(runtimeHome, new String[] {
                "lib/libjli.so", "lib/aarch64/libjli.so", "lib/arm64-v8a/libjli.so",
                "lib/jli/libjli.so", "lib/aarch64/jli/libjli.so",
                "lib/arm64-v8a/jli/libjli.so"
        }, "libjli.so");
        requireAarch64Elf(java, "bin/java", true);
        requireAarch64Elf(vm, "libjvm.so", false);
        requireAarch64Elf(jli, "libjli.so", false);

        return new Assessment(runtimeHome, version, architecture, vm, jli);
    }

    /** Parse a bounded OpenJDK-style release file. The caller retains ownership of input. */
    public static Map<String, String> parseRelease(InputStream input) throws IOException {
        if (input == null) throw new IllegalArgumentException("release input is required");
        byte[] bytes = readBounded(input, MAX_RELEASE_BYTES);
        if (bytes.length == 0) throw invalid("release está vazio.");
        String text = ascii(bytes);
        if (text.indexOf('\r') >= 0) throw invalid("release deve usar LF, não CR/CRLF.");
        String[] lines = text.split("\n", -1);
        Map<String, String> properties = new LinkedHashMap<String, String>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.length() == 0 && i == lines.length - 1) continue;
            int equals = line.indexOf('=');
            if (equals <= 0) throw invalid("Linha inválida no release.");
            String key = line.substring(0, equals);
            String value = line.substring(equals + 1);
            if (!KEY.matcher(key).matches() || value.length() == 0 || value.length() > 256) {
                throw invalid("Chave ou valor inválido no release.");
            }
            if (value.charAt(0) == '"') {
                if (value.length() < 2 || value.charAt(value.length() - 1) != '"') {
                    throw invalid("Valor entre aspas inválido no release.");
                }
                value = value.substring(1, value.length() - 1);
                if (value.indexOf('"') >= 0) throw invalid("Aspas internas inválidas no release.");
            } else if (value.indexOf('"') >= 0) {
                throw invalid("Aspas inválidas no release.");
            }
            if (properties.put(key, value) != null) throw invalid("Chave duplicada no release: " + key);
        }
        return Collections.unmodifiableMap(properties);
    }

    private static File requireRegularFile(File root, String relative, String label, boolean nonempty)
            throws IOException {
        File file = new File(root, relative).getAbsoluteFile();
        File canonical = file.getCanonicalFile();
        if (!isInside(root, canonical) || !file.equals(canonical) || !canonical.isFile()) {
            throw invalid("Arquivo obrigatório ausente, simbólico ou não regular: " + label);
        }
        long length = canonical.length();
        if (length < 0 || length > MAX_REQUIRED_FILE_BYTES || (nonempty && length == 0)) {
            throw invalid("Tamanho inválido para " + label + ".");
        }
        return canonical;
    }

    private static File firstExisting(File root, String[] candidates, String label) throws IOException {
        for (String relative : candidates) {
            File candidate = new File(root, relative);
            if (candidate.exists()) return requireRegularFile(root, relative, label, true);
        }
        throw invalid("Layout não contém " + label + " em caminho ARM64 reconhecido.");
    }

    private static boolean isInside(File root, File child) {
        String rootPath = root.getAbsolutePath();
        String childPath = child.getAbsolutePath();
        if (childPath.equals(rootPath)) return true;
        String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        return childPath.startsWith(prefix);
    }

    private static void requireAarch64Elf(File file, String label, boolean executable)
            throws IOException {
        byte[] header = new byte[ELF_HEADER_BYTES];
        InputStream input = new FileInputStream(file);
        int count = 0;
        try {
            while (count < header.length) {
                int read = input.read(header, count, header.length - count);
                if (read < 0) break;
                if (read == 0) continue;
                count += read;
            }
        } finally { input.close(); }
        if (count != header.length || header[0] != 0x7f || header[1] != 'E'
                || header[2] != 'L' || header[3] != 'F' || header[4] != 2
                || header[5] != 1 || header[6] != 1
                || unsigned16(header, 18) != 183 || unsigned32(header, 20) != 1
                || unsigned16(header, 52) != ELF_HEADER_BYTES) {
            throw invalid(label + " não tem cabeçalho ELF64 little-endian AArch64 válido.");
        }
        int type = unsigned16(header, 16);
        if (executable ? (type != ELF_ET_EXEC && type != ELF_ET_DYN) : type != ELF_ET_DYN) {
            throw invalid(label + " tem tipo ELF incompatível.");
        }
        long programOffset = unsigned64(header, 32);
        int programEntrySize = unsigned16(header, 54);
        int programCount = unsigned16(header, 56);
        long fileLength = file.length();
        if (programOffset < ELF_HEADER_BYTES || programEntrySize != ELF64_PROGRAM_HEADER_BYTES
                || programCount == 0 || programCount == 0xffff
                || programOffset > fileLength
                || (long) programEntrySize * programCount > fileLength - programOffset) {
            throw invalid(label + " tem tabela ELF de segmentos ausente ou fora do arquivo.");
        }
    }

    private static int unsigned16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static long unsigned32(byte[] bytes, int offset) {
        return ((long) bytes[offset] & 0xff)
                | (((long) bytes[offset + 1] & 0xff) << 8)
                | (((long) bytes[offset + 2] & 0xff) << 16)
                | (((long) bytes[offset + 3] & 0xff) << 24);
    }

    /** Returns -1 for an unsigned ELF64 offset that cannot be represented as a Java long. */
    private static long unsigned64(byte[] bytes, int offset) {
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            if (i == 7 && (bytes[offset + i] & 0x80) != 0) return -1;
            value = (value << 8) | ((long) bytes[offset + i] & 0xff);
        }
        return value;
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read == 0) {
                int one = input.read();
                if (one < 0) break;
                if (total == limit) throw invalid("release excede o limite de bytes.");
                output.write(one);
                total++;
                continue;
            }
            if (read > limit - total) throw invalid("release excede o limite de bytes.");
            output.write(buffer, 0, read);
            total += read;
        }
        return output.toByteArray();
    }

    private static String ascii(byte[] bytes) throws IOException {
        StringBuilder value = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xff;
            if (c > 0x7e || (c < 0x20 && c != '\n')) {
                throw invalid("release deve conter somente ASCII imprimível.");
            }
            value.append((char) c);
        }
        return value.toString();
    }

    private static IOException invalid(String message) { return new IOException(message); }

    /** Structural result only; it deliberately carries no trust or launch authorization. */
    public static final class Assessment {
        public final File runtimeHome;
        public final String javaVersion;
        public final String architecture;
        public final File vmLibrary;
        public final File jliLibrary;
        public final boolean authenticated = false;
        public final boolean launchAuthorized = false;

        private Assessment(File runtimeHome, String javaVersion, String architecture,
                File vmLibrary, File jliLibrary) {
            this.runtimeHome = runtimeHome;
            this.javaVersion = javaVersion;
            this.architecture = architecture;
            this.vmLibrary = vmLibrary;
            this.jliLibrary = jliLibrary;
        }
    }
}
