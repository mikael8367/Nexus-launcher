package br.com.nexuslauncher.game.runtime;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict, data-only inventory for a runtime tree. The manifest is NOT self-authenticating: callers
 * must obtain it from an independently trusted source. It deliberately has no URL/key/signature
 * discovery and cannot execute or load any listed file.
 */
public final class RuntimeDependencyManifest {
    public static final String HEADER = "NEXUS-RUNTIME-MANIFEST\t1";
    public static final int MAX_MANIFEST_CHARS = 1024 * 1024;
    public static final int MAX_FILES = 50000;
    public static final int MAX_COMPONENTS = 512;

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    private static final Pattern COMPONENT_ID = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private static final Pattern SHA256 = Pattern.compile("(?i)[0-9a-f]{64}");
    // Space is allowed inside a segment: real OpenJDK trees ship files such as
    // "lib/fontconfig.Mac OS X.bfc". Traversal is still rejected segment-exactly
    // ("." / "..") and separators/backslash/colon stay forbidden above.
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9._+@ -]{1,255}");

    public final String runtimeId;
    public final int javaMajor;
    public final List<String> components;
    public final List<FileEntry> files;

    private RuntimeDependencyManifest(String runtimeId, int javaMajor, List<String> components,
            List<FileEntry> files) {
        this.runtimeId = runtimeId;
        this.javaMajor = javaMajor;
        this.components = Collections.unmodifiableList(new ArrayList<String>(components));
        this.files = Collections.unmodifiableList(new ArrayList<FileEntry>(files));
    }

    /** Parses the exact version-1 UTF-8/ASCII grammar; blank lines, comments and unknown fields fail. */
    public static RuntimeDependencyManifest parse(String text) throws IOException {
        if (text == null || text.length() == 0 || text.length() > MAX_MANIFEST_CHARS) {
            throw invalid("Manifesto ausente ou acima do limite.");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || (c != '\n' && c != '\t' && (c < 0x20 || c > 0x7e))) {
                throw invalid("Manifesto deve usar texto ASCII estrito com quebras LF.");
            }
        }
        String[] lines = text.split("\n", -1);
        int lineCount = lines.length;
        if (lineCount > 0 && lines[lineCount - 1].length() == 0) lineCount--;
        if (lineCount < 3 || !HEADER.equals(lines[0])) throw invalid("Cabeçalho ou conteúdo do manifesto inválido.");
        for (int i = 0; i < lineCount; i++) {
            if (lines[i].length() == 0) throw invalid("Manifesto contém linha vazia.");
        }

        String[] runtime = fields(lines[1], 3);
        if (!"runtime".equals(runtime[0]) || !SAFE_ID.matcher(runtime[1]).matches()) {
            throw invalid("Identidade do runtime inválida.");
        }
        int major;
        try {
            major = Integer.parseInt(runtime[2]);
        } catch (NumberFormatException e) {
            throw invalid("Versão Java do manifesto inválida.");
        }
        if (major != 8 && major != 17 && major != 21 && major != 25) throw invalid("Versão Java do manifesto não permitida.");

        List<String> components = new ArrayList<String>();
        Set<String> componentSet = new HashSet<String>();
        List<FileEntry> files = new ArrayList<FileEntry>();
        Set<String> filePaths = new HashSet<String>();
        Set<String> usedComponents = new HashSet<String>();
        boolean sawFile = false;
        for (int i = 2; i < lineCount; i++) {
            String[] row = fields(lines[i], -1);
            if (row.length == 2 && "component".equals(row[0]) && !sawFile) {
                String id = row[1];
                if (!COMPONENT_ID.matcher(id).matches() || !componentSet.add(id)) {
                    throw invalid("Componente inválido ou duplicado.");
                }
                if (components.size() >= MAX_COMPONENTS) throw invalid("Manifesto contém componentes demais.");
                components.add(id);
            } else if (row.length == 4 && "file".equals(row[0])) {
                sawFile = true;
                String component = row[1];
                String path = row[2];
                String hash = row[3];
                if (!componentSet.contains(component)) throw invalid("Arquivo referencia componente não declarado.");
                validateRelativePath(path);
                if (!SHA256.matcher(hash).matches()) throw invalid("SHA-256 inválido no manifesto.");
                if (!filePaths.add(path)) throw invalid("Manifesto contém caminho duplicado.");
                if (files.size() >= MAX_FILES) throw invalid("Manifesto contém arquivos demais.");
                files.add(new FileEntry(component, path, hash.toLowerCase(java.util.Locale.ROOT)));
                usedComponents.add(component);
            } else {
                throw invalid("Campo, ordem ou quantidade de colunas inválida no manifesto.");
            }
        }
        if (components.isEmpty() || files.isEmpty() || usedComponents.size() != componentSet.size()) {
            throw invalid("Manifesto sem arquivos ou com dependência sem arquivos.");
        }
        return new RuntimeDependencyManifest(runtime[1], major, components, files);
    }

    private static String[] fields(String line, int expected) throws IOException {
        String[] result = line.split("\t", -1);
        if (expected >= 0 && result.length != expected) throw invalid("Quantidade de colunas inválida.");
        for (String field : result) if (field.length() == 0) throw invalid("Manifesto contém campo vazio.");
        return result;
    }

    private static void validateRelativePath(String path) throws IOException {
        if (path.length() == 0 || path.length() > 1024 || path.startsWith("/")
                || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0) {
            throw invalid("Caminho de arquivo inválido no manifesto.");
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (".".equals(segment) || "..".equals(segment) || !SEGMENT.matcher(segment).matches()) {
                throw invalid("Manifesto contém traversal ou segmento inválido.");
            }
        }
    }

    private static IOException invalid(String message) { return new IOException(message); }

    public static final class FileEntry {
        public final String componentId;
        public final String path;
        public final String sha256;

        private FileEntry(String componentId, String path, String sha256) {
            this.componentId = componentId;
            this.path = path;
            this.sha256 = sha256;
        }
    }
}
