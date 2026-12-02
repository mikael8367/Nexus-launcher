package br.com.nexuslauncher.graphics;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Bounded private cache area reserved for graphics renderers such as MobileGlues.
 *
 * <p>This class does not claim that a renderer is installed or connected. It only provides a
 * dedicated cache directory and a safe 100 MiB eviction operation for cache files written there.
 * The renderer integration must call trimToLimit after cache writes/session shutdown; this class
 * cannot constrain writes made by an unintegrated third-party renderer. Runtime packages, settings,
 * saves and files outside this directory are never considered.</p>
 */
public final class RendererCacheManager {
    public static final long DEFAULT_LIMIT_BYTES = 100L * 1024L * 1024L;
    private final File root;
    private final long limitBytes;

    public RendererCacheManager(File cacheRoot) throws IOException {
        this(cacheRoot, DEFAULT_LIMIT_BYTES);
    }

    RendererCacheManager(File cacheRoot, long limitBytes) throws IOException {
        if (cacheRoot == null || limitBytes <= 0) throw new IOException("Cache ou limite inválida.");
        if (!cacheRoot.exists() && !cacheRoot.mkdirs()) throw new IOException("Não foi possível criar o cache gráfico.");
        if (!cacheRoot.isDirectory()) throw new IOException("O destino do cache gráfico não é uma pasta.");
        this.root = cacheRoot.getCanonicalFile();
        if (!this.root.equals(cacheRoot.getAbsoluteFile())) {
            throw new IOException("O cache gráfico não pode ser um alias simbólico.");
        }
        this.limitBytes = limitBytes;
    }

    public File getDirectory() { return root; }
    public long getLimitBytes() { return limitBytes; }

    /** Removes least-recently-used cache entries until the dedicated cache fits its limit. */
    public synchronized TrimResult trimToLimit() throws IOException {
        List<File> entries = listOwnedEntries();
        long total = 0;
        for (File entry : entries) total = saturatedAdd(total, size(entry));
        long before = total;
        Collections.sort(entries, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                int time = Long.compare(a.lastModified(), b.lastModified());
                return time != 0 ? time : a.getName().compareTo(b.getName());
            }
        });
        int removed = 0;
        for (File entry : entries) {
            if (total <= limitBytes) break;
            long bytes = size(entry);
            deleteOwned(entry);
            total = Math.max(0, total - bytes);
            removed++;
        }
        if (total > limitBytes) throw new IOException("Não foi possível limitar o cache gráfico com segurança.");
        return new TrimResult(before, total, removed, limitBytes);
    }

    private List<File> listOwnedEntries() throws IOException {
        File[] children = root.listFiles();
        if (children == null) throw new IOException("Não foi possível listar o cache gráfico.");
        List<File> result = new ArrayList<File>();
        for (File child : children) {
            File canonical = child.getCanonicalFile();
            if (!root.equals(canonical.getParentFile()) || !canonical.equals(child.getAbsoluteFile())) {
                throw new IOException("Entrada do cache contém alias ou caminho fora da pasta autorizada.");
            }
            result.add(child);
        }
        return result;
    }

    private long size(File file) throws IOException {
        if (!file.exists()) return 0;
        if (file.isFile()) return Math.max(0, file.length());
        if (!file.isDirectory()) throw new IOException("Tipo de arquivo não suportado no cache.");
        File[] children = file.listFiles();
        if (children == null) throw new IOException("Não foi possível medir uma entrada do cache.");
        long total = 0;
        for (File child : children) {
            File canonical = child.getCanonicalFile();
            if (!file.getCanonicalFile().equals(canonical.getParentFile())
                    || !canonical.equals(child.getAbsoluteFile())) {
                throw new IOException("Cache contém link simbólico ou caminho fora da pasta autorizada.");
            }
            total = saturatedAdd(total, size(child));
        }
        return total;
    }

    private void deleteOwned(File file) throws IOException {
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) throw new IOException("Não foi possível limpar uma entrada do cache.");
            for (File child : children) deleteOwned(child);
        }
        if (!file.delete() && file.exists()) throw new IOException("Falha ao remover entrada antiga do cache.");
    }

    private static long saturatedAdd(long a, long b) {
        if (Long.MAX_VALUE - a < b) return Long.MAX_VALUE;
        return a + b;
    }

    public static final class TrimResult {
        public final long bytesBefore;
        public final long bytesAfter;
        public final int entriesRemoved;
        public final long limitBytes;
        TrimResult(long before, long after, int removed, long limit) {
            bytesBefore = before; bytesAfter = after; entriesRemoved = removed; limitBytes = limit;
        }
    }
}
