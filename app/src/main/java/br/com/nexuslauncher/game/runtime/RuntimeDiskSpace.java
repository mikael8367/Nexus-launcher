package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.IOException;

/**
 * Read-only disk-space preflight for runtime installs. It never creates directories or removes data.
 * Available bytes are reported by the filesystem and may change before an install begins.
 */
public final class RuntimeDiskSpace {
    private RuntimeDiskSpace() { }

    /**
     * Measures the nearest existing directory at or above {@code destination}; this permits checking
     * a not-yet-created app-private runtimes path without creating it. The caller must still enforce
     * that destination is an app-private path before using it for an install.
     */
    public static Check inspect(File destination, long requiredBytes, long safetyMarginBytes) {
        if (destination == null) return Check.failure("Destino de armazenamento ausente.");
        if (requiredBytes < 0 || safetyMarginBytes < 0) {
            return Check.failure("Estimativa de armazenamento inválida.");
        }
        if (safetyMarginBytes > Long.MAX_VALUE - requiredBytes) {
            return Check.failure("Estimativa de armazenamento excede o limite numérico.");
        }
        long total = requiredBytes + safetyMarginBytes;
        File probe = destination;
        try {
            while (probe != null && !probe.exists()) probe = probe.getParentFile();
            if (probe == null || !probe.isDirectory()) {
                return Check.failure("Não foi possível localizar um diretório existente para medir o espaço.");
            }
            File canonical = probe.getCanonicalFile();
            long usable = canonical.getUsableSpace();
            if (usable <= 0) {
                return Check.failure("O sistema de arquivos não informou espaço disponível confiável.");
            }
            return new Check(true, usable, total, usable >= total, canonical,
                    usable >= total ? "Espaço estimado suficiente; a medição pode mudar." :
                            "Espaço insuficiente para o plano, incluindo a margem de segurança.");
        } catch (IOException | SecurityException e) {
            return Check.failure("Falha ao inspecionar espaço livre: " + safeMessage(e));
        }
    }

    /** Overflow-safe nonnegative addition, exposed for callers that combine estimates. */
    public static long saturatedAdd(long left, long right) {
        if (left < 0 || right < 0) return Long.MAX_VALUE;
        if (Long.MAX_VALUE - left < right) return Long.MAX_VALUE;
        return left + right;
    }

    private static String safeMessage(Exception e) {
        // Filesystem exceptions may include private absolute paths; report only the exception type.
        return e.getClass().getSimpleName();
    }

    public static final class Check {
        public final boolean measured;
        public final long usableBytes;
        public final long requiredWithMarginBytes;
        public final boolean enough;
        /** Existing canonical ancestor used for the read-only measurement, or null on failure. */
        public final File measuredAt;
        public final String diagnostic;

        private Check(boolean measured, long usableBytes, long requiredWithMarginBytes,
                boolean enough, File measuredAt, String diagnostic) {
            this.measured = measured;
            this.usableBytes = usableBytes;
            this.requiredWithMarginBytes = requiredWithMarginBytes;
            this.enough = enough;
            this.measuredAt = measuredAt;
            this.diagnostic = diagnostic;
        }

        private static Check failure(String diagnostic) {
            return new Check(false, 0, 0, false, null, diagnostic);
        }
    }
}
