package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Strict, non-authorizing staging primitive for a pair of already-decompressed Mojo USTAR streams.
 *
 * <p>This deliberately is not a runtime installer. The caller must not treat a
 * returned stage as authenticated, registered, executable, or launchable. The implementation
 * accepts ordinary USTAR files/directories and materializes safe, ordered file symlinks as regular
 * copies; directory links and extension records are rejected. It applies absolute input, entry,
 * expanded-size and copy bounds and never sets execute bits.
 * {@link MojoXzRuntimeStager} bounds XZ decoding before handing data here; neither layer binds the
 * exact compressed bytes to an independently authenticated Mojo verification result.</p>
 */
final class MojoTarRuntimeStager {
    static final long MAX_FILE_BYTES = 256L * 1024L * 1024L;
    static final long MAX_EXPANDED_BYTES = 512L * 1024L * 1024L;
    static final int MAX_ENTRIES = 30000;
    static final int MAX_FILE_SYMLINKS = 4096;
    static final long MAX_SYMLINK_COPY_BYTES = 64L * 1024L * 1024L;
    private static final int BLOCK_BYTES = 512;
    // Each TAR member consumes a 512-byte header and up to 511 bytes of zero padding.
    // Include both per-entry costs so valid archives at the expanded-byte/entry ceilings fit.
    static final long MAX_TAR_STREAM_BYTES = MAX_EXPANDED_BYTES
            + ((long) MAX_ENTRIES * 2L * BLOCK_BYTES) + 2L * BLOCK_BYTES;
    private static final int COPY_BUFFER_BYTES = 32768;

    private MojoTarRuntimeStager() { }

    /**
     * Extracts the universal and ARM64 payloads into a newly-created, private staging directory.
     * Streams are caller-owned. The two streams must contain raw USTAR bytes, not TAR.XZ bytes.
     * Repeated directories across the pair are allowed for the expected {@code lib} overlay;
     * duplicate paths within either archive and all file/link conflicts are rejected. Relative
     * file symlinks are deferred until both archives are extracted, then materialized as ordinary
     * copies. Forward references and chains are supported; dangling links, cycles, and directory
     * links fail closed.
     */
    static final String DEFAULT_STAGE_PREFIX = ".mojo-tar-stage-";

    static StagedPair stageUncompressedTarPair(InputStream universalTar, InputStream arm64Tar,
            File privateStagingParent) throws IOException {
        return stageUncompressedTarPair(universalTar, arm64Tar, privateStagingParent,
                DEFAULT_STAGE_PREFIX);
    }

    /** Uses an isolated caller-owned prefix so independent installer transactions never clean each other's staging. */
    static StagedPair stageUncompressedTarPair(InputStream universalTar, InputStream arm64Tar,
            File privateStagingParent, String stagePrefix) throws IOException {
        if (universalTar == null || arm64Tar == null || privateStagingParent == null) {
            throw new IOException("Os dois fluxos TAR e a pasta temporária são obrigatórios.");
        }
        if (stagePrefix == null || !stagePrefix.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IOException("Prefixo da pasta temporária inválido.");
        }
        File parent = privateStagingParent.getCanonicalFile();
        if (!parent.equals(privateStagingParent.getAbsoluteFile()) || !parent.isDirectory()) {
            throw new IOException("A pasta temporária deve existir e não pode ser um alias simbólico.");
        }

        File stage = createStage(parent, stagePrefix);
        boolean complete = false;
        try {
            Map<String, Boolean> paths = new HashMap<String, Boolean>();
            List<PendingLink> pendingLinks = new java.util.ArrayList<PendingLink>();
            Budget budget = new Budget();
            extractOne(universalTar, stage, paths, pendingLinks, budget);
            extractOne(arm64Tar, stage, paths, pendingLinks, budget);
            materializePendingLinks(stage, paths, pendingLinks, budget);
            complete = true;
            return new StagedPair(stage);
        } finally {
            if (!complete) deleteOwnedTree(stage);
        }
    }

    private static File createStage(File parent, String stagePrefix) throws IOException {
        for (int attempt = 0; attempt < 4; attempt++) {
            File candidate = new File(parent, stagePrefix + UUID.randomUUID().toString());
            if (!candidate.mkdir()) continue;
            File canonical = candidate.getCanonicalFile();
            if (!canonical.equals(candidate.getAbsoluteFile()) || !parent.equals(canonical.getParentFile())) {
                candidate.delete();
                throw new IOException("A pasta temporária não permaneceu isolada.");
            }
            return candidate;
        }
        throw new IOException("Não foi possível criar a pasta isolada de staging.");
    }

    private static void extractOne(InputStream input, File stage, Map<String, Boolean> paths,
            List<PendingLink> pendingLinks, Budget budget) throws IOException {
        TarReader tar = new TarReader(input);
        Set<String> seenInArchive = new HashSet<String>();
        for (;;) {
            byte[] header = tar.readBlock();
            if (isZeroBlock(header)) {
                byte[] second = tar.readBlock();
                if (!isZeroBlock(second)) throw invalid("TAR termina com apenas um bloco zero.");
                int trailing;
                while ((trailing = tar.readByte()) != -1) {
                    if (trailing != 0) throw invalid("Dados excedentes após o fim do TAR.");
                }
                return;
            }
            if (++budget.entries > MAX_ENTRIES) throw invalid("O par TAR contém entradas demais.");
            Header item = parseHeader(header);
            if (!seenInArchive.add(item.path)) throw invalid("TAR contém caminhos duplicados.");
            if (item.size > MAX_FILE_BYTES) throw invalid("Uma entrada TAR excede o limite de tamanho.");
            if (item.directory && item.size != 0) throw invalid("Entrada de diretório TAR contém dados.");
            if (item.symlink && item.size != 0) throw invalid("Link simbólico TAR não pode conter dados.");
            if (!item.directory && item.path.length() == 0) throw invalid("Arquivo TAR aponta para a raiz.");

            Boolean prior = paths.get(item.path);
            if (prior != null) {
                if (!prior.booleanValue() || !item.directory) {
                    throw invalid("Conflito ou duplicata de caminho entre os pacotes TAR.");
                }
            }

            if (item.symlink) {
                if (budget.symlinks >= MAX_FILE_SYMLINKS) {
                    throw invalid("O TAR contém links simbólicos demais.");
                }
                // Reserve the destination immediately so a later archive member cannot replace it.
                pendingLinks.add(new PendingLink(item.path, item.resolvedLinkTarget));
                budget.symlinks++;
            } else if (!item.directory) {
                if (item.size > MAX_EXPANDED_BYTES - budget.expandedBytes
                        || item.size > MAX_EXPANDED_BYTES - budget.stagedBytes) {
                    throw invalid("Conteúdo expandido do TAR excede o limite.");
                }
                budget.expandedBytes += item.size;
                budget.stagedBytes += item.size;
            }

            if (item.path.length() > 0) {
                File output = new File(stage, item.path);
                requirePrivatePath(stage, output);
                if (item.directory) {
                    if (output.exists()) {
                        if (!output.isDirectory()) throw invalid("Conflito de arquivo/diretório no TAR.");
                    } else if (!output.mkdirs() && !output.isDirectory()) {
                        throw invalid("Não foi possível criar uma pasta do TAR.");
                    }
                    requirePrivatePath(stage, output);
                } else {
                    File outputParent = output.getParentFile();
                    if (outputParent == null || (!outputParent.equals(stage) && !isInside(stage, outputParent))) {
                        throw invalid("Pasta pai TAR sai da pasta de staging.");
                    }
                    requirePrivatePath(stage, outputParent);
                    if (!outputParent.exists() && !outputParent.mkdirs() && !outputParent.isDirectory()) {
                        throw invalid("Não foi possível criar a pasta pai do TAR.");
                    }
                    requirePrivatePath(stage, outputParent);
                    if (!outputParent.isDirectory() || output.exists()) {
                        throw invalid("Conflito de caminho no TAR.");
                    }
                    if (!item.symlink) {
                        if (!output.createNewFile()) throw invalid("Não foi possível reservar um arquivo TAR.");
                        requirePrivatePath(stage, output);
                        try (FileOutputStream file = new FileOutputStream(output)) {
                            tar.copyExactly(item.size, file, budget);
                        }
                    }
                }
            }
            if (prior == null) paths.put(item.path, Boolean.valueOf(item.directory));
            tar.skipPadding(item.size);
        }
    }

    /**
     * Resolve symlinks only after both archives have been fully indexed and extracted. Copies are
     * materialized iteratively so forward references and chains work without creating filesystem
     * symlinks. A pass with no progress means the remaining links are dangling or cyclic.
     */
    private static void materializePendingLinks(File stage, Map<String, Boolean> paths,
            List<PendingLink> pendingLinks, Budget budget) throws IOException {
        while (!pendingLinks.isEmpty()) {
            boolean madeProgress = false;
            java.util.Iterator<PendingLink> iterator = pendingLinks.iterator();
            while (iterator.hasNext()) {
                PendingLink pending = iterator.next();
                Boolean targetKind = paths.get(pending.target);
                if (targetKind == null) {
                    // The target may be a regular file appearing later in either TAR archive.
                    continue;
                }
                if (targetKind.booleanValue()) {
                    throw invalid("Link simbólico TAR não pode apontar para um diretório.");
                }

                File source = new File(stage, pending.target);
                requirePrivatePath(stage, source);
                if (!source.exists()) {
                    // The target may itself be a pending link; another pass resolves the chain.
                    continue;
                }
                if (!source.isFile() || source.length() > MAX_FILE_BYTES) {
                    throw invalid("Destino do link TAR não é um arquivo regular interno.");
                }
                long linkBytes = source.length();
                if (linkBytes > MAX_SYMLINK_COPY_BYTES - budget.symlinkCopyBytes
                        || linkBytes > MAX_EXPANDED_BYTES - budget.stagedBytes) {
                    throw invalid("As cópias de links TAR excedem a cota.");
                }

                File output = new File(stage, pending.path);
                requirePrivatePath(stage, output);
                File outputParent = output.getParentFile();
                if (outputParent == null || (!outputParent.equals(stage) && !isInside(stage, outputParent))) {
                    throw invalid("Pasta pai do link TAR sai da pasta de staging.");
                }
                requirePrivatePath(stage, outputParent);
                if (!outputParent.isDirectory() || output.exists()) {
                    throw invalid("Destino reservado do link TAR foi alterado.");
                }
                if (!output.createNewFile()) throw invalid("Não foi possível reservar o destino do link TAR.");
                requirePrivatePath(stage, output);
                copyMaterializedLink(stage, source, output, linkBytes);
                budget.symlinkCopyBytes += linkBytes;
                budget.stagedBytes += linkBytes;
                iterator.remove();
                madeProgress = true;
            }
            if (!madeProgress && !pendingLinks.isEmpty()) {
                throw invalid("Link simbólico TAR contém ciclo ou referência sem arquivo regular.");
            }
        }
    }

    private static Header parseHeader(byte[] h) throws IOException {
        if (h.length != BLOCK_BYTES) throw invalid("Cabeçalho TAR truncado.");
        boolean ustar = matches(h, 257, new byte[] {'u','s','t','a','r',0}, 6)
                && h[263] == '0' && h[264] == '0';
        boolean gnuUstar = matches(h, 257, new byte[] {'u','s','t','a','r',' '}, 6)
                && h[263] == ' ' && h[264] == 0;
        if (!ustar && !gnuUstar) throw invalid("Somente cabeçalhos USTAR reconhecidos são aceitos.");
        long declaredChecksum = parseOctal(h, 148, 8, "checksum");
        long checksum = 0;
        for (int i = 0; i < h.length; i++) checksum += (i >= 148 && i < 156) ? 32 : (h[i] & 255);
        if (checksum != declaredChecksum) throw invalid("Checksum de cabeçalho TAR inválido.");

        String name = field(h, 0, 100);
        String prefix = field(h, 345, 155);
        if (prefix.length() != 0) name = prefix + "/" + name;
        String type = h[156] == 0 ? "0" : new String(new byte[] {h[156]}, "US-ASCII");
        boolean directory;
        boolean symlink = false;
        if ("0".equals(type)) directory = false;
        else if ("5".equals(type)) directory = true;
        else if ("2".equals(type)) { directory = false; symlink = true; }
        else throw invalid("Tipo TAR não permitido (links rígidos, extensões e arquivos especiais são bloqueados).");
        long size = parseOctal(h, 124, 12, "tamanho");
        String path = normalizeName(name, directory);
        String target = null;
        if (symlink) target = resolveRelativeFileLink(path, field(h, 157, 100));
        return new Header(path, size, directory, symlink, target);
    }

    /** Resolve a relative link lexically against its parent, rejecting every escape from staging. */
    private static String resolveRelativeFileLink(String linkPath, String target) throws IOException {
        if (target == null || target.length() == 0 || target.length() > 100 || target.startsWith("/")
                || target.indexOf('\\') >= 0 || target.indexOf(':') >= 0
                || target.indexOf('\u0000') >= 0 || target.endsWith("/")) {
            throw invalid("Destino de link TAR deve ser um caminho relativo de arquivo.");
        }
        java.util.ArrayList<String> parts = new java.util.ArrayList<String>();
        int slash = linkPath.lastIndexOf('/');
        if (slash >= 0) {
            String[] parentParts = linkPath.substring(0, slash).split("/", -1);
            for (String part : parentParts) parts.add(part);
        }
        for (String part : target.split("/", -1)) {
            if (part.length() == 0 || part.length() > 255) throw invalid("Destino de link TAR ambíguo.");
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (c < 0x20 || c > 0x7e) throw invalid("Destino de link TAR não é ASCII imprimível.");
            }
            if (".".equals(part)) continue;
            if ("..".equals(part)) {
                if (parts.isEmpty()) throw invalid("Destino de link TAR escapa da pasta de staging.");
                parts.remove(parts.size() - 1);
            } else parts.add(part);
        }
        if (parts.isEmpty()) throw invalid("Destino de link TAR não pode ser a raiz.");
        StringBuilder result = new StringBuilder();
        for (String part : parts) {
            if (result.length() != 0) result.append('/');
            result.append(part);
        }
        return result.toString();
    }

    private static String normalizeName(String name, boolean directory) throws IOException {
        if (name == null || name.length() == 0 || name.length() > 4096
                || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || name.indexOf('\u0000') >= 0) {
            throw invalid("Nome de caminho TAR inválido.");
        }
        // A single leading ./ is emitted by Mojo's bin-arm64 tar; strip only this harmless prefix.
        if (name.equals(".")) return directory ? "" : invalidPath();
        if (name.startsWith("./")) name = name.substring(2);
        if (name.length() == 0) return directory ? "" : invalidPath();
        if (name.startsWith("/") || name.endsWith("/") && !directory) {
            throw invalid("Caminho TAR absoluto ou ambíguo.");
        }
        if (directory && name.endsWith("/")) name = name.substring(0, name.length() - 1);
        if (name.length() == 0) return directory ? "" : invalidPath();
        String[] parts = name.split("/", -1);
        for (String part : parts) {
            if (part.length() == 0 || part.length() > 255 || ".".equals(part) || "..".equals(part)) {
                throw invalid("TAR contém traversal ou componente ambíguo.");
            }
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (c < 0x20 || c > 0x7e) throw invalid("Nome TAR fora do conjunto ASCII permitido.");
            }
        }
        return name;
    }

    private static String invalidPath() throws IOException {
        throw invalid("Arquivo TAR aponta para a raiz.");
    }

    private static String field(byte[] header, int offset, int length) throws IOException {
        int end = offset + length;
        int nul = end;
        for (int i = offset; i < end; i++) {
            if (header[i] == 0) { nul = i; break; }
        }
        for (int i = nul; i < end; i++) {
            if (header[i] != 0) throw invalid("Campo de nome TAR contém dados após NUL.");
        }
        StringBuilder value = new StringBuilder(nul - offset);
        for (int i = offset; i < nul; i++) {
            int b = header[i] & 255;
            if (b < 0x20 || b > 0x7e) throw invalid("Campo de nome TAR não é ASCII imprimível.");
            value.append((char) b);
        }
        return value.toString();
    }

    private static long parseOctal(byte[] bytes, int offset, int length, String label) throws IOException {
        if ((bytes[offset] & 0x80) != 0) throw invalid("Campo TAR base-256 não permitido: " + label + ".");
        int end = offset + length;
        int cursor = offset;
        while (cursor < end && (bytes[cursor] == 0 || bytes[cursor] == ' ')) cursor++;
        long value = 0;
        int digits = 0;
        while (cursor < end && bytes[cursor] >= '0' && bytes[cursor] <= '7') {
            int digit = bytes[cursor] - '0';
            if (value > (Long.MAX_VALUE - digit) / 8L) throw invalid("Campo TAR numérico grande demais.");
            value = value * 8L + digit;
            cursor++;
            digits++;
        }
        if (digits == 0) throw invalid("Campo octal TAR ausente: " + label + ".");
        while (cursor < end) {
            if (bytes[cursor] != 0 && bytes[cursor] != ' ') throw invalid("Campo octal TAR malformado: " + label + ".");
            cursor++;
        }
        return value;
    }

    private static boolean matches(byte[] bytes, int offset, byte[] expected, int length) {
        if (expected.length != length) return false;
        for (int i = 0; i < length; i++) if (bytes[offset + i] != expected[i]) return false;
        return true;
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte value : block) if (value != 0) return false;
        return true;
    }

    private static boolean isInside(File root, File child) throws IOException {
        String rootPath = root.getCanonicalPath();
        String childPath = child.getCanonicalPath();
        return childPath.startsWith(rootPath + File.separator);
    }

    private static IOException invalid(String message) { return new IOException(message); }

    /** API 23-safe no-follow approximation: reject existing symlink components by canonical path. */
    private static void requirePrivatePath(File root, File path) throws IOException {
        File absoluteRoot = root.getAbsoluteFile();
        File absolute = path.getAbsoluteFile();
        File canonical = path.getCanonicalFile();
        if (!absolute.equals(canonical)
                || !(absolute.equals(absoluteRoot) || isInside(absoluteRoot, canonical))) {
            throw invalid("Caminho TAR contém alias simbólico ou sai da pasta de staging.");
        }
    }

    /** Bounded fixed-buffer copy from a validated ordinary file already in the stage. */
    private static void copyMaterializedLink(File stage, File source, File output, long expected)
            throws IOException {
        requirePrivatePath(stage, source);
        requirePrivatePath(stage, output);
        if (!source.isFile() || source.length() != expected || expected > MAX_FILE_BYTES) {
            throw invalid("Arquivo-fonte do link TAR mudou ou não é regular.");
        }
        byte[] buffer = new byte[COPY_BUFFER_BYTES];
        long copied = 0;
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream sink = new FileOutputStream(output)) {
            while (copied < expected) {
                int want = (int) Math.min((long) buffer.length, expected - copied);
                int count = input.read(buffer, 0, want);
                if (count < 0) throw invalid("Arquivo-fonte do link TAR foi truncado.");
                if (count == 0) {
                    int one = input.read();
                    if (one < 0) throw invalid("Arquivo-fonte do link TAR foi truncado.");
                    sink.write(one);
                    copied++;
                } else {
                    sink.write(buffer, 0, count);
                    copied += count;
                }
            }
            if (input.read() != -1) throw invalid("Arquivo-fonte do link TAR cresceu durante a cópia.");
            sink.flush();
        }
    }

    private static void deleteOwnedTree(File file) {
        if (file == null) return;
        try {
            File absolute = file.getAbsoluteFile();
            File canonical = file.getCanonicalFile();
            if (!absolute.equals(canonical)) {
                file.delete(); // Delete a possible link itself, never follow its target.
                return;
            }
            if (!file.exists()) return;
            if (file.isDirectory()) {
                File[] children = file.listFiles();
                if (children == null) return;
                for (File child : children) deleteOwnedTree(child);
            }
            file.delete();
        } catch (IOException ignored) {
            // Cleanup is best-effort. Failure never upgrades this stage to an installable runtime.
        }
    }

    private static final class TarReader {
        private final InputStream input;
        private long consumed;
        TarReader(InputStream input) { this.input = input; }

        byte[] readBlock() throws IOException {
            byte[] block = new byte[BLOCK_BYTES];
            int offset = 0;
            while (offset < block.length) {
                int count = read(block, offset, block.length - offset);
                if (count < 0) throw invalid("TAR truncado antes dos blocos finais.");
                if (count == 0) {
                    int one = readByte();
                    if (one < 0) throw invalid("TAR truncado antes dos blocos finais.");
                    block[offset++] = (byte) one;
                } else offset += count;
            }
            return block;
        }

        int readByte() throws IOException {
            if (consumed >= MAX_TAR_STREAM_BYTES) throw invalid("Fluxo TAR excede o limite de bytes.");
            int value = input.read();
            if (value >= 0) consumed++;
            return value;
        }

        void copyExactly(long size, FileOutputStream output, Budget budget) throws IOException {
            byte[] buffer = new byte[COPY_BUFFER_BYTES];
            long remaining = size;
            while (remaining > 0) {
                int want = (int) Math.min((long) buffer.length, remaining);
                int count = read(buffer, 0, want);
                if (count < 0) throw invalid("Dados de arquivo TAR truncados.");
                if (count == 0) {
                    int one = readByte();
                    if (one < 0) throw invalid("Dados de arquivo TAR truncados.");
                    output.write(one);
                    remaining--;
                } else {
                    output.write(buffer, 0, count);
                    remaining -= count;
                }
                budget.expandedBytesRead += count == 0 ? 1 : count;
                if (budget.expandedBytesRead > MAX_EXPANDED_BYTES) {
                    throw invalid("Bytes extraídos do TAR excedem o limite.");
                }
            }
        }

        void skipPadding(long size) throws IOException {
            int padding = (int) ((BLOCK_BYTES - (size % BLOCK_BYTES)) % BLOCK_BYTES);
            for (int i = 0; i < padding; i++) {
                int value = readByte();
                if (value < 0) throw invalid("Padding TAR truncado.");
                if (value != 0) throw invalid("Padding TAR deve conter somente zeros.");
            }
        }

        private int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            long remainingLimit = MAX_TAR_STREAM_BYTES - consumed;
            if (remainingLimit <= 0) throw invalid("Fluxo TAR excede o limite de bytes.");
            int bounded = (int) Math.min((long) length, remainingLimit);
            int count = input.read(buffer, offset, bounded);
            if (count > 0) consumed += count;
            return count;
        }
    }

    private static final class PendingLink {
        final String path;
        final String target;
        PendingLink(String path, String target) {
            this.path = path;
            this.target = target;
        }
    }

    private static final class Budget {
        int entries;
        long expandedBytes;
        long expandedBytesRead;
        int symlinks;
        long symlinkCopyBytes;
        long stagedBytes;
    }

    private static final class Header {
        final String path;
        final long size;
        final boolean directory;
        final boolean symlink;
        final String resolvedLinkTarget;
        Header(String path, long size, boolean directory, boolean symlink, String resolvedLinkTarget) {
            this.path = path;
            this.size = size;
            this.directory = directory;
            this.symlink = symlink;
            this.resolvedLinkTarget = resolvedLinkTarget;
        }
    }

    /** Handle to an untrusted, non-installable staging tree. */
    static final class StagedPair {
        final File directory;
        final boolean installable = false;
        private StagedPair(File directory) { this.directory = directory; }
    }
}
