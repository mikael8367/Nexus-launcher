package br.com.nexuslauncher.runtime;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Data-only Android ARM64 native inventory validator. It compares caller-declared dependency edges
 * with bounded ELF64/AArch64 metadata and caller-supplied hashes. This is analysis only: ELF
 * metadata, DT_NEEDED and SHA-256 do not prove Android Bionic provenance, Android ABI/runtime
 * compatibility, symbol availability or compatibility, or successful loading. It does not
 * authenticate declarations, load code, authorize execution, or permit game release. An ELF's ARM
 * machine type is not an Android-vs-Linux discriminator.
 *
 * Manifest grammar (ASCII, LF):
 * NEXUS-ANDROID-NATIVE-DECLARATION<TAB>1
 * target<TAB>android<TAB>arm64-v8a
 * library<TAB>id<TAB>relative-path<TAB>ELF-soname<TAB>sha256
 * dependency<TAB>source-id<TAB>bundled:target-id | platform:soname
 *
 * Platform edges are explicitly unresolved assertions: this validator cannot confirm Android
 * system API level, linker namespace, or provider. No download, supplier, or version pin is implied.
 */
public final class AndroidNativeDependencyValidator {
    public static final String HEADER = "NEXUS-ANDROID-NATIVE-DECLARATION\t1";
    public static final int MAX_MANIFEST_CHARS = 256 * 1024;
    public static final int MAX_LIBRARIES = 512;
    public static final int MAX_DEPENDENCIES = 4096;
    public static final int MAX_ELF_BYTES = 128 * 1024 * 1024;
    /** Aggregate byte budget bounds hashing/parsing work across one caller-supplied inventory. */
    public static final long MAX_TOTAL_ELF_BYTES = 512L * 1024L * 1024L;
    private static final int MAX_PROGRAM_HEADERS = 1024;
    private static final int MAX_DYNAMIC_ENTRIES = 65536;
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}");
    private static final Pattern SONAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+@-]{0,254}");
    private static final Pattern HASH = Pattern.compile("(?i)[0-9a-f]{64}");
    private static final Pattern PATH_SEGMENT = Pattern.compile("[A-Za-z0-9._+@-]{1,255}");
    private static final Set<String> DESKTOP_GLIBC_MARKERS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("libc.so.6", "libpthread.so.0", "libdl.so.2",
                    "librt.so.1", "libm.so.6", "ld-linux-aarch64.so.1", "ld-linux-x86-64.so.2")));

    private AndroidNativeDependencyValidator() { }

    public static Manifest parse(String text) throws IOException {
        if (text == null || text.length() == 0 || text.length() > MAX_MANIFEST_CHARS)
            throw invalid("Declaração ausente ou acima do limite.");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\n' && c != '\t' && (c < 0x20 || c > 0x7e)) throw invalid("Declaração deve ser ASCII com LF.");
        }
        String[] lines = text.split("\n", -1);
        int count = lines.length - (lines[lines.length - 1].length() == 0 ? 1 : 0);
        if (count < 3 || !HEADER.equals(lines[0])) throw invalid("Cabeçalho/linhas inválidos.");
        for (int i = 0; i < count; i++) if (lines[i].length() == 0) throw invalid("Linha vazia não permitida.");
        String[] target = fields(lines[1]);
        if (target.length != 3 || !"target".equals(target[0]) || !"android".equals(target[1])
                || !"arm64-v8a".equals(target[2])) throw invalid("O alvo deve declarar exatamente Android arm64-v8a.");
        List<Library> libraries = new ArrayList<Library>();
        List<Dependency> dependencies = new ArrayList<Dependency>();
        Set<String> ids = new HashSet<String>(), paths = new HashSet<String>(), sonames = new HashSet<String>();
        Set<String> dependencyKeys = new HashSet<String>();
        boolean sawDependency = false;
        for (int i = 2; i < count; i++) {
            String[] row = fields(lines[i]);
            if (row.length == 5 && "library".equals(row[0]) && !sawDependency) {
                String id = row[1], path = row[2], soname = row[3], hash = row[4];
                if (!ID.matcher(id).matches() || !validPath(path) || !SONAME.matcher(soname).matches()
                        || !HASH.matcher(hash).matches() || !ids.add(id) || !paths.add(path)
                        || !sonames.add(soname)) throw invalid("Declaração de biblioteca inválida/duplicada.");
                if (libraries.size() >= MAX_LIBRARIES) throw invalid("Bibliotecas demais.");
                libraries.add(new Library(id, path, soname, hash.toLowerCase(Locale.ROOT)));
            } else if (row.length == 3 && "dependency".equals(row[0])) {
                sawDependency = true;
                String from = row[1], targetValue = row[2];
                int colon = targetValue.indexOf(':');
                if (!ID.matcher(from).matches() || colon <= 0 || colon == targetValue.length() - 1)
                    throw invalid("Aresta de dependência inválida.");
                String kind = targetValue.substring(0, colon), value = targetValue.substring(colon + 1);
                if (!ids.contains(from) || !("bundled".equals(kind) ? ID.matcher(value).matches()
                        : "platform".equals(kind) && SONAME.matcher(value).matches()))
                    throw invalid("Origem/tipo/alvo de dependência inválido.");
                String key = from + "\u0000" + kind + "\u0000" + value;
                if (!dependencyKeys.add(key)) throw invalid("Aresta duplicada.");
                if (dependencies.size() >= MAX_DEPENDENCIES) throw invalid("Dependências demais.");
                dependencies.add(new Dependency(from, kind, value));
            } else throw invalid("Campo, ordem ou quantidade de colunas inválida.");
        }
        if (libraries.isEmpty()) throw invalid("Nenhuma biblioteca declarada.");
        for (Dependency edge : dependencies) if ("bundled".equals(edge.kind) && !ids.contains(edge.value))
            throw invalid("Aresta bundled aponta para ID ausente.");
        return new Manifest(libraries, dependencies);
    }

    /**
     * Validates copied byte arrays keyed by exact declared relative path. This method never opens,
     * loads, or executes a path. Callers should not interpret a passing report as runtime readiness.
     */
    public static Report validate(Manifest manifest, Map<String, byte[]> suppliedFiles) {
        List<String> problems = new ArrayList<String>();
        List<String> platformEdges = new ArrayList<String>();
        if (manifest == null || suppliedFiles == null) {
            problems.add("Manifesto ou mapa de bytes ausente.");
            return new Report(false, 0, platformEdges, problems);
        }
        if (suppliedFiles.size() != manifest.libraries.size()) problems.add("Conjunto de arquivos difere da declaração.");
        long totalBytes = 0;
        for (Map.Entry<String, byte[]> entry : suppliedFiles.entrySet()) {
            String path = entry.getKey();
            if (!manifest.libraryByPath.containsKey(path)) problems.add("Arquivo não declarado: " + safe(path));
            byte[] value = entry.getValue();
            if (value != null) {
                if (value.length > MAX_TOTAL_ELF_BYTES - totalBytes) {
                    problems.add("Inventário excede o limite agregado de bytes.");
                    return new Report(false, 0, platformEdges, problems);
                }
                totalBytes += value.length;
            }
        }
        Map<String, ElfInfo> inspected = new HashMap<String, ElfInfo>();
        for (Library library : manifest.libraries) {
            byte[] bytes = suppliedFiles.get(library.path);
            if (bytes == null) { problems.add("Arquivo ausente: " + library.path); continue; }
            if (bytes.length < 64 || bytes.length > MAX_ELF_BYTES) {
                problems.add("Tamanho ELF inválido: " + library.path); continue;
            }
            // Hash and inspect the same private snapshot, not a mutable caller-owned array.
            bytes = bytes.clone();
            if (!constantTimeEquals(library.sha256, sha256(bytes))) {
                problems.add("SHA-256 não corresponde: " + library.path); continue;
            }
            try {
                ElfInfo info = inspectElf(bytes);
                if (!library.soname.equals(info.soname)) {
                    problems.add("DT_SONAME difere da declaração: " + library.path); continue;
                }
                inspected.put(library.id, info);
            } catch (IOException e) { problems.add(library.path + ": " + e.getMessage()); }
        }
        Map<String, Library> byId = manifest.libraryById;
        Map<String, Library> bySoname = manifest.libraryBySoname;
        Map<String, Set<String>> edgesBySource = new HashMap<String, Set<String>>();
        for (Dependency edge : manifest.dependencies) {
            Library source = byId.get(edge.from);
            if (source == null) { problems.add("Origem de aresta ausente: " + edge.from); continue; }
            String neededName;
            if ("bundled".equals(edge.kind)) {
                Library target = byId.get(edge.value);
                if (target == null) { problems.add("Destino bundled ausente: " + edge.value); continue; }
                neededName = target.soname;
            } else {
                neededName = edge.value;
                platformEdges.add(source.id + " -> platform:" + neededName);
                if (bySoname.containsKey(neededName))
                    problems.add("Dependência de plataforma colide com biblioteca empacotada: " + neededName);
                if (DESKTOP_GLIBC_MARKERS.contains(neededName))
                    problems.add("Dependência típica de glibc/Linux desktop incompatível com alvo declarado: " + neededName);
            }
            Set<String> names = edgesBySource.get(edge.from);
            if (names == null) { names = new LinkedHashSet<String>(); edgesBySource.put(edge.from, names); }
            if (!names.add(neededName)) problems.add("Resolução ambígua para " + source.id + ": " + neededName);
        }
        for (Library library : manifest.libraries) {
            ElfInfo info = inspected.get(library.id);
            if (info == null) continue;
            Set<String> declared = edgesBySource.containsKey(library.id)
                    ? edgesBySource.get(library.id) : Collections.<String>emptySet();
            Set<String> actual = new HashSet<String>(info.needed);
            if (!actual.equals(declared)) {
                Set<String> missing = new HashSet<String>(actual); missing.removeAll(declared);
                Set<String> extra = new HashSet<String>(declared); extra.removeAll(actual);
                if (!missing.isEmpty()) problems.add("DT_NEEDED sem resolução declarada em " + library.id + ": " + missing);
                if (!extra.isEmpty()) problems.add("Arestas declaradas sem DT_NEEDED em " + library.id + ": " + extra);
            }
            for (String needed : actual) {
                if (DESKTOP_GLIBC_MARKERS.contains(needed))
                    problems.add("DT_NEEDED indica runtime glibc/Linux desktop, não Android: " + needed);
                if (bySoname.containsKey(needed) && !declared.contains(needed))
                    problems.add("Biblioteca empacotada mas não ligada na declaração: " + needed);
            }
        }
        return new Report(problems.isEmpty(), inspected.size(), platformEdges, problems);
    }

    private static ElfInfo inspectElf(byte[] b) throws IOException {
        if ((b[0] & 255) != 0x7f || b[1] != 'E' || b[2] != 'L' || b[3] != 'F'
                || (b[4] & 255) != 2 || (b[5] & 255) != 1 || (b[6] & 255) != 1)
            throw invalid("não é ELF64 little-endian válido");
        if (u16(b, 16) != 3 || u16(b, 18) != 183 || u32(b, 20) != 1 || u16(b, 52) != 64)
            throw invalid("esperado ELF ET_DYN AArch64");
        long phoff = u64(b, 32); int phentsize = u16(b, 54), phnum = u16(b, 56);
        if (phentsize != 56 || phnum < 1 || phnum > MAX_PROGRAM_HEADERS
                || phoff < 64 || phoff > b.length || (long) phentsize * phnum > b.length - phoff)
            throw invalid("tabela de program headers truncada/inválida");
        long dynOff = -1, dynSize = -1, dynVaddr = -1;
        List<LoadSegment> loadSegments = new ArrayList<LoadSegment>();
        for (int i = 0; i < phnum; i++) {
            int p = (int) (phoff + (long) i * phentsize); long type = u32(b, p);
            long offset = u64(b, p + 8), vaddr = u64(b, p + 16), filesz = u64(b, p + 32), memsz = u64(b, p + 40);
            if (offset > b.length || filesz > b.length - offset || memsz < filesz)
                throw invalid("segmento ELF fora dos limites");
            if (type == 1) { // PT_LOAD
                loadSegments.add(new LoadSegment(vaddr, offset, filesz));
            } else if (type == 2) { // PT_DYNAMIC
                if (dynOff >= 0) throw invalid("múltiplos PT_DYNAMIC");
                dynOff = offset; dynSize = filesz; dynVaddr = vaddr;
            }
        }
        if (dynOff < 0 || dynSize < 16 || dynSize % 16 != 0 || loadSegments.isEmpty())
            throw invalid("PT_DYNAMIC/PT_LOAD ausente ou inválido");
        boolean dynamicMapped = false;
        for (LoadSegment segment : loadSegments) {
            if (dynOff >= segment.offset && dynOff - segment.offset <= segment.filesz
                    && dynSize <= segment.filesz - (dynOff - segment.offset)
                    && dynVaddr >= segment.vaddr
                    && dynVaddr - segment.vaddr == dynOff - segment.offset) dynamicMapped = true;
        }
        if (!dynamicMapped) throw invalid("PT_DYNAMIC não está contido em PT_LOAD");
        if (dynSize / 16 > MAX_DYNAMIC_ENTRIES) throw invalid("entradas PT_DYNAMIC demais");
        long strtab = -1, strsz = -1, sonameIndex = -1;
        List<Long> neededIndexes = new ArrayList<Long>(); boolean ended = false;
        for (long p = dynOff; p < dynOff + dynSize; p += 16) {
            long tag = u64(b, (int) p), value = u64(b, (int) p + 8);
            if (tag == 0) { ended = true; break; }
            if (tag == 1) {
                if (neededIndexes.size() >= MAX_DEPENDENCIES) throw invalid("DT_NEEDED demais");
                neededIndexes.add(value);
            }
            else if (tag == 5) { if (strtab >= 0) throw invalid("DT_STRTAB duplicado"); strtab = value; }
            else if (tag == 10) { if (strsz >= 0) throw invalid("DT_STRSZ duplicado"); strsz = value; }
            else if (tag == 14) { if (sonameIndex >= 0) throw invalid("DT_SONAME duplicado"); sonameIndex = value; }
        }
        if (!ended || strtab < 0 || strsz < 1 || strsz > b.length || sonameIndex < 0)
            throw invalid("dynamic string table/SONAME incompleto");
        long tableOffset = -1;
        for (LoadSegment segment : loadSegments) {
            if (strtab >= segment.vaddr && strtab - segment.vaddr <= segment.filesz
                    && strsz <= segment.filesz - (strtab - segment.vaddr)) {
                long candidate = segment.offset + strtab - segment.vaddr;
                if (tableOffset >= 0 && tableOffset != candidate)
                    throw invalid("DT_STRTAB mapeia ambiguamente em PT_LOAD");
                tableOffset = candidate;
            }
        }
        if (tableOffset < 0 || tableOffset > b.length - strsz) throw invalid("DT_STRTAB não mapeia em PT_LOAD");
        int table = (int) tableOffset, tableSize = (int) strsz;
        String soname = elfString(b, table, tableSize, sonameIndex);
        if (!SONAME.matcher(soname).matches()) throw invalid("DT_SONAME inválido");
        Set<String> needed = new LinkedHashSet<String>();
        for (Long index : neededIndexes) {
            String name = elfString(b, table, tableSize, index.longValue());
            if (!SONAME.matcher(name).matches() || !needed.add(name)) throw invalid("DT_NEEDED inválido/duplicado");
        }
        return new ElfInfo(soname, needed);
    }

    private static String elfString(byte[] b, int start, int size, long index) throws IOException {
        if (index < 0 || index >= size) throw invalid("índice ELF string fora da tabela");
        int begin = start + (int) index, end = begin;
        while (end < start + size && b[end] != 0) {
            int c = b[end] & 255;
            if (c < 0x21 || c > 0x7e) throw invalid("string ELF fora do ASCII seguro");
            end++;
        }
        if (end == start + size || end == begin) throw invalid("string ELF vazia/não terminada");
        return new String(b, begin, end - begin, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static String[] fields(String line) throws IOException {
        String[] fields = line.split("\\t", -1);
        for (String field : fields) if (field.length() == 0) throw invalid("Campo vazio.");
        return fields;
    }
    private static boolean validPath(String path) {
        if (path.length() == 0 || path.length() > 1024 || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0) return false;
        for (String part : path.split("/", -1))
            if (".".equals(part) || "..".equals(part) || !PATH_SEGMENT.matcher(part).matches()) return false;
        return true;
    }
    private static int u16(byte[] b, int o) throws IOException { bounds(b, o, 2); return (b[o] & 255) | ((b[o+1] & 255) << 8); }
    private static long u32(byte[] b, int o) throws IOException { bounds(b, o, 4); return ((long)b[o]&255) | (((long)b[o+1]&255)<<8) | (((long)b[o+2]&255)<<16) | (((long)b[o+3]&255)<<24); }
    private static long u64(byte[] b, int o) throws IOException {
        long lo = u32(b, o), hi = u32(b, o+4);
        if ((hi & 0x80000000L) != 0) throw invalid("offset ELF unsigned fora do limite suportado");
        return lo | (hi << 32);
    }
    private static void bounds(byte[] b, int o, int n) throws IOException { if (o < 0 || o > b.length - n) throw invalid("ELF truncado"); }
    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data); StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(java.nio.charset.StandardCharsets.US_ASCII), b.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
    private static String safe(String value) { return value == null ? "<null>" : value.replace('\n', '?'); }
    private static IOException invalid(String text) { return new IOException(text); }

    public static final class Manifest {
        public final List<Library> libraries;
        public final List<Dependency> dependencies;
        private final Map<String, Library> libraryById, libraryByPath, libraryBySoname;
        private Manifest(List<Library> libs, List<Dependency> deps) {
            libraries = Collections.unmodifiableList(new ArrayList<Library>(libs));
            dependencies = Collections.unmodifiableList(new ArrayList<Dependency>(deps));
            Map<String, Library> ids = new HashMap<String, Library>(), paths = new HashMap<String, Library>(), names = new HashMap<String, Library>();
            for (Library l : libs) { ids.put(l.id, l); paths.put(l.path, l); names.put(l.soname, l); }
            libraryById = Collections.unmodifiableMap(ids); libraryByPath = Collections.unmodifiableMap(paths); libraryBySoname = Collections.unmodifiableMap(names);
        }
    }
    public static final class Library {
        public final String id, path, soname, sha256;
        private Library(String id, String path, String soname, String sha256) { this.id=id; this.path=path; this.soname=soname; this.sha256=sha256; }
    }
    public static final class Dependency {
        public final String from, kind, value;
        private Dependency(String from, String kind, String value) { this.from=from; this.kind=kind; this.value=value; }
    }
    public static final class Report {
        /** Structural declaration/ELF checks only; true does not mean Android-loadable. */
        public final boolean staticChecksPassed;
        /** Always false: this validator has no execution authority. */
        public final boolean launchAuthorized = false;
        /** Always false: static analysis is never evidence sufficient to release a game build. */
        public final boolean gameReleaseAllowed = false;
        public final int inspectedLibraries;
        /** These external Android platform edges are assertions and remain unverified. */
        public final List<String> unverifiedPlatformDependencies;
        public final List<String> problems;
        private Report(boolean passed, int inspected, List<String> platform, List<String> problems) {
            staticChecksPassed=passed; inspectedLibraries=inspected;
            unverifiedPlatformDependencies=Collections.unmodifiableList(new ArrayList<String>(platform));
            this.problems=Collections.unmodifiableList(new ArrayList<String>(problems));
        }
    }
    private static final class LoadSegment {
        final long vaddr, offset, filesz;
        LoadSegment(long vaddr, long offset, long filesz) { this.vaddr=vaddr; this.offset=offset; this.filesz=filesz; }
    }
    private static final class ElfInfo {
        final String soname; final Set<String> needed;
        ElfInfo(String soname, Set<String> needed) { this.soname=soname; this.needed=needed; }
    }
}
