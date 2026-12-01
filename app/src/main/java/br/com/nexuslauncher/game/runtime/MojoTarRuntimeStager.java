package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Strict, non-authorizing staging primitive for a pair of already-decompressed Mojo USTAR streams.
 *
 * <p>This deliberately is not an XZ decoder or runtime installer. The caller must not treat a
 * returned stage as authenticated, registered, executable, or launchable. The implementation only
 * accepts ordinary USTAR regular files and directories; links and extension records are rejected.
 * It applies absolute input/entry/expanded-size bounds while reading and never sets execute bits.
 * A future XZ integration must bound decoder output before handing it here and separately bind
 * the exact compressed bytes to an independently authenticated Mojo verification result.</p>
 */
final class MojoTarRuntimeStager {
    static final long MAX_FILE_BYTES = 256L * 1024L * 1024L;
    static final long MAX_EXPANDED_BYTES = 512L * 1024L * 1024L;
    static final int MAX_ENTRIES = 30000;
    private static final int BLOCK_BYTES = 512;
    private static final long MAX_TAR_STREAM_BYTES = MAX_EXPANDED_BYTES
            + ((long) MAX_ENTRIES * BLOCK_BYTES) + 2L * BLOCK_BYTES;
    private static final int COPY_BUFFER_BYTES = 32768;

    private MojoTarRuntimeStager() { }

    /**
     * Extracts the universal and ARM64 payloads into a newly-created, private staging directory.
     * Streams are caller-owned. The two streams must contain raw USTAR bytes, not TAR.XZ bytes.
     * Repeated directories across the pair are allowed for the expected {@code lib} overlay;
     * duplicate paths within either archive and all file/link conflicts are rejected.
     */
    static StagedPair stageUncompressedTarPair(InputStream universalTar, InputStream arm64Tar,
            File privateStagingParent) throws IOException {
        if (universalTar == null || arm64Tar == null || privateStagingParent == null) {
            throw new IOException("Os dois fluxos TAR e a pasta temporária são obrigatórios.");
        }
        File parent = privateStagingParent.getCanonicalFile();
        if (!parent.equals(privateStagingParent.getAbsoluteFile()) || !parent.isDirectory()) {
            throw new IOException("A pasta temporária deve existir e não pode ser um alias simbólico.");
        }

        File stage = createStage(parent);
        boolean complete = false;
        try {
            Map<String, Boolean> paths = new HashMap<String, Boolean>();
            Budget budget = new Budget();
            extractOne(universalTar, stage, paths, budget);
            extractOne(arm64Tar, stage, paths, budget);
            complete = true;
            return new StagedPair(stage);
        } finally {
            if (!complete) deleteOwnedTree(stage);
        }
    }

    private static File createStage(File parent) throws IOException {
        for (int attempt = 0; attempt < 4; attempt++) {
            File candidate = new File(parent, ".mojo-tar-stage-" + UUID.randomUUID().toString());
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
            Budget budget) throws IOException {
        TarReader tar = new TarReader(input);
        Set<String> seenInArchive = new HashSet<String>();
        for (;;) {
            byte[] header = tar.readBlock();
            if (isZeroBlock(header)) {
                byte[] second = tar.readBlock();
                if (!isZeroBlock(second)) throw invalid("TAR termina com apenas um bloco zero.");
                // TAR writers may pad the final record with additional zero bytes/blocks.
                // Accept only zero padding, still bounded by MAX_TAR_STREAM_BYTES.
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
            if (!item.directory && item.path.length() == 0) throw invalid("Arquivo TAR aponta para a raiz.");
            if (item.size > MAX_EXPANDED_BYTES - budget.expandedBytes) {
                throw invalid("Conteúdo expandido do TAR excede o limite.");
            }
            budget.expandedBytes += item.size;

            Boolean prior = paths.get(item.path);
            if (prior != null) {
                if (!prior.booleanValue() || !item.directory) {
                    throw invalid("Conflito ou duplicata de caminho entre os pacotes TAR.");
                }
            } else {
                paths.put(item.path, Boolean.valueOf(item.directory));
            }

            if (item.path.length() > 0) {
                File output = new File(stage, item.path).getCanonicalFile();
                if (!isInside(stage, output)) throw invalid("Caminho TAR sai da pasta de staging.");
                if (item.directory) {
                    if (output.exists()) {
                        if (!output.isDirectory()) throw invalid("Conflito de arquivo/diretório no TAR.");
                    } else if (!output.mkdirs() && !output.isDirectory()) {
                        throw invalid("Não foi possível criar uma pasta do TAR.");
                    }
                } else {
                    File outputParent = output.getParentFile();
                    if (outputParent == null || (!outputParent.equals(stage) && !isInside(stage, outputParent))) {
                        throw invalid("Pasta pai TAR sai da pasta de staging.");
                    }
                    if (!outputParent.exists() && !outputParent.mkdirs() && !outputParent.isDirectory()) {
                        throw invalid("Não foi possível criar a pasta pai do TAR.");
                    }
                    if (!outputParent.isDirectory() || output.exists()) {
                        throw invalid("Conflito de caminho no TAR.");
                    }
                    FileOutputStream file = new FileOutputStream(output);
                    try {
                        tar.copyExactly(item.size, file, budget);
                    } finally {
                        file.close();
                    }
                }
            }
            tar.skipPadding(item.size);
        }
    }

    private static Header parseHeader(byte[] h) throws IOException {
        if (h.length != BLOCK_BYTES) throw invalid("Cabeçalho TAR truncado.");
        boolean ustar = matches(h, 257, new byte[] {'u','s','t','a','r',0}, 6)
                && h[263] == '0' && h[264] == '0';
        // Mojo's published payloads use the legacy GNU USTAR signature ("ustar ", " \0").
        boolean gnuUstar = matches(h, 257, new byte[] {'u','s','t','a','r',' '}, 6)
                && h[263] == ' ' && h[264] == 0;
        if (!ustar && !gnuUstar) throw invalid("Somente cabeçalhos USTAR reconhecidos são aceitos.");
        long declaredChecksum = parseOctal(h, 148, 8, "checksum");
        long checksum = 0;
        for (int i = 0; i < h.length; i++) {
            checksum += (i >= 148 && i < 156) ? 32 : (h[i] & 255);
        }
        if (checksum != declaredChecksum) throw invalid("Checksum de cabeçalho TAR inválido.");

        String name = field(h, 0, 100);
        String prefix = field(h, 345, 155);
        if (prefix.length() != 0) name = prefix + "/" + name;
        String type = h[156] == 0 ? "0" : new String(new byte[] {h[156]}, "US-ASCII");
        boolean directory;
        if ("0".equals(type)) directory = false;
        else if ("5".equals(type)) directory = true;
        else {
            // Explicitly rejects symlinks, hardlinks, PAX/GNU long-name records, sparse files,
            // devices, FIFOs, and every unknown typeflag instead of trying to reinterpret them.
            throw invalid("Tipo de entrada TAR não permitido (links e extensões são bloqueados).");
        }
        long size = parseOctal(h, 124, 12, "tamanho");
        String path = normalizeName(name, directory);
        return new Header(path, size, directory);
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

    private static final class Budget {
        int entries;
        long expandedBytes;
        long expandedBytesRead;
    }

    private static final class Header {
        final String path;
        final long size;
        final boolean directory;
        Header(String path, long size, boolean directory) {
            this.path = path;
            this.size = size;
            this.directory = directory;
        }
    }

    /** Handle to an untrusted, non-installable staging tree. */
    static final class StagedPair {
        final File directory;
        final boolean installable = false;
        private StagedPair(File directory) { this.directory = directory; }
    }
}
