package br.com.nexuslauncher.game.runtime;

import org.tukaani.xz.ArrayCache;
import org.tukaani.xz.XZInputStream;

import java.io.IOException;
import java.io.InputStream;

/**
 * Bounded TAR.XZ-to-staging adapter for Mojo payload streams. This does not authenticate a
 * download, install a runtime, set executable bits, or make the staged result launchable.
 */
final class MojoXzRuntimeStager {
    static final int MAX_XZ_MEMORY_KIB = 64 * 1024;
    // Match the bounded TAR framing budget; XZ can add framing but may not inflate the TAR quota.
    static final long MAX_COMPRESSED_BYTES = MojoTarRuntimeStager.MAX_TAR_STREAM_BYTES;
    static final long MAX_DECOMPRESSED_TAR_BYTES = MojoTarRuntimeStager.MAX_TAR_STREAM_BYTES;

    private static final Limits DEFAULT_LIMITS = new Limits(MAX_XZ_MEMORY_KIB,
            MAX_COMPRESSED_BYTES, MAX_DECOMPRESSED_TAR_BYTES);

    private MojoXzRuntimeStager() { }

    /**
     * Decodes each TAR.XZ stream only as the TAR stager consumes it. The XZ decoder's dictionary
     * memory, compressed bytes, and decoded TAR bytes are independently bounded. Input streams
     * remain caller-owned; a failed decode is rejected by the TAR stager and its partial tree is
     * cleaned there.
     */
    static MojoTarRuntimeStager.StagedPair stageXzTarPair(InputStream universalXz,
            InputStream arm64Xz, java.io.File privateStagingParent) throws IOException {
        return stageXzTarPair(universalXz, arm64Xz, privateStagingParent, DEFAULT_LIMITS,
                MojoTarRuntimeStager.DEFAULT_STAGE_PREFIX);
    }

    /** Stages under a caller-specific prefix to keep independent installers isolated. */
    static MojoTarRuntimeStager.StagedPair stageXzTarPair(InputStream universalXz,
            InputStream arm64Xz, java.io.File privateStagingParent, String stagePrefix)
            throws IOException {
        return stageXzTarPair(universalXz, arm64Xz, privateStagingParent, DEFAULT_LIMITS, stagePrefix);
    }

    // Package-private lower-only limits enable small, deterministic host tests. Values above the
    // production ceilings are rejected, so this overload cannot weaken production bounds.
    static MojoTarRuntimeStager.StagedPair stageXzTarPair(InputStream universalXz,
            InputStream arm64Xz, java.io.File privateStagingParent, Limits limits) throws IOException {
        return stageXzTarPair(universalXz, arm64Xz, privateStagingParent, limits,
                MojoTarRuntimeStager.DEFAULT_STAGE_PREFIX);
    }

    static MojoTarRuntimeStager.StagedPair stageXzTarPair(InputStream universalXz,
            InputStream arm64Xz, java.io.File privateStagingParent, Limits limits,
            String stagePrefix) throws IOException {
        if (universalXz == null || arm64Xz == null || privateStagingParent == null || limits == null
                || stagePrefix == null) {
            throw new IOException("Os dois fluxos XZ, a pasta temporária, prefixo e limites são obrigatórios.");
        }
        try (BoundedXzInputStream universal = new BoundedXzInputStream(universalXz, limits);
             BoundedXzInputStream arm64 = new BoundedXzInputStream(arm64Xz, limits)) {
            return MojoTarRuntimeStager.stageUncompressedTarPair(universal, arm64,
                    privateStagingParent, stagePrefix);
        }
    }

    static final class Limits {
        final int memoryLimitKiB;
        final long compressedLimitBytes;
        final long decompressedLimitBytes;

        Limits(int memoryLimitKiB, long compressedLimitBytes, long decompressedLimitBytes) {
            if (memoryLimitKiB < 1 || memoryLimitKiB > MAX_XZ_MEMORY_KIB
                    || compressedLimitBytes < 1 || compressedLimitBytes > MAX_COMPRESSED_BYTES
                    || decompressedLimitBytes < 1
                    || decompressedLimitBytes > MAX_DECOMPRESSED_TAR_BYTES) {
                throw new IllegalArgumentException("Limites XZ fora das cotas máximas permitidas.");
            }
            this.memoryLimitKiB = memoryLimitKiB;
            this.compressedLimitBytes = compressedLimitBytes;
            this.decompressedLimitBytes = decompressedLimitBytes;
        }
    }

    /** Lazily creates the decoder so the pair does not hold two decoder dictionaries at once. */
    private static final class BoundedXzInputStream extends InputStream {
        private final InputStream source;
        private final Limits limits;
        private XZInputStream decoder;
        private long decodedBytes;
        private boolean closed;

        BoundedXzInputStream(InputStream source, Limits limits) {
            this.source = source;
            this.limits = limits;
        }

        @Override public int read() throws IOException {
            ensureOpen();
            XZInputStream in = decoder();
            if (decodedBytes == limits.decompressedLimitBytes) return checkDecodedEnd(in);
            int value = in.read();
            if (value >= 0) decodedBytes++;
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (buffer == null) throw new NullPointerException("buffer");
            if (offset < 0 || length < 0 || length > buffer.length - offset) {
                throw new IndexOutOfBoundsException();
            }
            if (length == 0) return 0;
            ensureOpen();
            XZInputStream in = decoder();
            if (decodedBytes == limits.decompressedLimitBytes) return checkDecodedEnd(in);
            int allowed = (int) Math.min((long) length,
                    limits.decompressedLimitBytes - decodedBytes);
            int count = in.read(buffer, offset, allowed);
            if (count > 0) decodedBytes += count;
            else if (count == 0) {
                int one = read();
                if (one < 0) return -1;
                buffer[offset] = (byte) one;
                count = 1;
            }
            return count;
        }

        private int checkDecodedEnd(XZInputStream in) throws IOException {
            if (in.read() < 0) return -1;
            throw new IOException("TAR.XZ excede o limite de bytes descompactados.");
        }

        private XZInputStream decoder() throws IOException {
            if (decoder == null) {
                InputStream compressed = new BoundedInputStream(new NonClosingInputStream(source),
                        limits.compressedLimitBytes);
                decoder = new XZInputStream(compressed, limits.memoryLimitKiB, true,
                        ArrayCache.getDummyCache());
            }
            return decoder;
        }

        private void ensureOpen() throws IOException {
            if (closed) throw new IOException("Fluxo TAR.XZ já foi fechado.");
        }

        @Override public void close() throws IOException {
            if (closed) return;
            closed = true;
            if (decoder != null) decoder.close();
        }
    }

    /** Reads at most the configured amount and probes one byte to reject overflow, never wrap. */
    private static final class BoundedInputStream extends InputStream {
        private final InputStream input;
        private final long limit;
        private long count;

        BoundedInputStream(InputStream input, long limit) {
            this.input = input;
            this.limit = limit;
        }

        @Override public int read() throws IOException {
            if (count == limit) return checkEnd();
            int value = input.read();
            if (value >= 0) count++;
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (buffer == null) throw new NullPointerException("buffer");
            if (offset < 0 || length < 0 || length > buffer.length - offset) {
                throw new IndexOutOfBoundsException();
            }
            if (length == 0) return 0;
            if (count == limit) return checkEnd();
            int allowed = (int) Math.min((long) length, limit - count);
            int read = input.read(buffer, offset, allowed);
            if (read > 0) count += read;
            else if (read == 0) {
                int one = input.read();
                if (one < 0) return -1;
                buffer[offset] = (byte) one;
                count++;
                read = 1;
            }
            return read;
        }

        private int checkEnd() throws IOException {
            if (input.read() < 0) return -1;
            throw new IOException("Fluxo TAR.XZ comprimido excede o limite de bytes.");
        }
    }

    /** Prevents XZInputStream.close() from taking ownership of a caller-provided source. */
    private static final class NonClosingInputStream extends InputStream {
        private final InputStream input;
        NonClosingInputStream(InputStream input) { this.input = input; }
        @Override public int read() throws IOException { return input.read(); }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            return input.read(buffer, offset, length);
        }
        @Override public void close() { }
    }
}
