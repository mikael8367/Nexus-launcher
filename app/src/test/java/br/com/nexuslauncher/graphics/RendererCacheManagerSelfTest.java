package br.com.nexuslauncher.graphics;

import java.io.File;
import java.io.FileOutputStream;

/** Host regression tests for the isolated 100 MiB renderer cache. */
public final class RendererCacheManagerSelfTest {
    private static int assertions;
    private RendererCacheManagerSelfTest() { }

    public static void main(String[] args) throws Exception {
        File base = new File(System.getProperty("java.io.tmpdir"),
                "nexus-renderer-cache-test-" + System.nanoTime());
        check(base.mkdir(), "temporary test root created");
        File outside = new File(base.getParentFile(), "nexus-renderer-cache-outside-" + System.nanoTime());
        try {
            check(outside.mkdir(), "outside directory created");
            File cache = new File(base, "mobileglues");
            RendererCacheManager manager = new RendererCacheManager(cache, 100);
            check(manager.getLimitBytes() == 100, "configured limit retained");
            write(new File(cache, "old.bin"), 70);
            File nested = new File(cache, "new");
            check(nested.mkdir(), "nested cache directory created");
            write(new File(nested, "data.bin"), 60);
            new File(cache, "old.bin").setLastModified(1L);
            new File(nested, "data.bin").setLastModified(2L);
            write(new File(outside, "keep.bin"), 90);
            RendererCacheManager.TrimResult result = manager.trimToLimit();
            check(result.bytesBefore == 130, "recursive cache size measured");
            check(result.bytesAfter <= 100, "cache trimmed to configured cap");
            check(result.entriesRemoved == 1, "oldest top-level cache entry evicted");
            check(!new File(cache, "old.bin").exists(), "old cache entry removed");
            check(new File(nested, "data.bin").exists(), "new cache entry retained");
            check(new File(outside, "keep.bin").exists(), "outside data untouched");
            check(manager.trimToLimit().entriesRemoved == 0, "second trim is idempotent");
        } finally {
            remove(base);
            remove(outside);
        }
        System.out.println("RendererCacheManagerSelfTest: PASS (" + assertions + " assertions)");
    }

    private static void write(File file, int bytes) throws Exception {
        FileOutputStream out = new FileOutputStream(file);
        try { byte[] data = new byte[bytes]; out.write(data); } finally { out.close(); }
    }
    private static void remove(File file) {
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) remove(child);
        }
        file.delete();
    }
    private static void check(boolean ok, String message) {
        assertions++;
        if (!ok) throw new AssertionError(message);
    }
}
