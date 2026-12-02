package br.com.nexuslauncher.download;

import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

/**
 * Bounded HTTPS downloader for launcher libraries and other manifest artifacts.
 *
 * <p>The caller supplies a path relative to a private download root, a per-file byte ceiling,
 * and optional manifest size and SHA-1/SHA-256 values. Downloads are streamed to a uniquely
 * created sibling temporary file; only a fully received and verified file is published. Existing
 * destination files are never replaced: an existing file is accepted only when at least one
 * supplied digest matches and all supplied checks pass.</p>
 *
 * <p>Use a private app-owned directory for {@code rootDirectory}. Cancellation is cooperative:
 * the token is checked before requests and between reads, while blocking I/O is bounded by the
 * configured timeouts. This class does not schedule threads or grant Android storage/network
 * permissions.</p>
 */
public final class LibraryDownloader {
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 10000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 15000;
    private static final int MAX_REDIRECTS = 5;
    private static final int BUFFER_SIZE = 32 * 1024;
    private static final String TEMP_PREFIX = ".nexus-download-";

    private final File root;
    private final String rootPath;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    /** Creates a downloader with 10 s connect and 15 s read timeouts. */
    public LibraryDownloader(File rootDirectory) throws IOException {
        this(rootDirectory, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    /** Creates a downloader with bounded, caller-selected connection and read timeouts. */
    public LibraryDownloader(File rootDirectory, int connectTimeoutMs, int readTimeoutMs)
            throws IOException {
        if (rootDirectory == null) {
            throw new IllegalArgumentException("Download root is required");
        }
        checkTimeout(connectTimeoutMs, "connect");
        checkTimeout(readTimeoutMs, "read");
        if (!rootDirectory.exists() && !rootDirectory.mkdirs() && !rootDirectory.isDirectory()) {
            throw new IOException("Could not create download root");
        }
        if (!rootDirectory.isDirectory()) {
            throw new IOException("Download root is not a directory");
        }
        this.root = rootDirectory.getCanonicalFile();
        this.rootPath = root.getPath();
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    /**
     * Downloads one artifact.
     *
     * @param relativePath safe slash-separated path below this downloader's root
     * @param source HTTPS URL; redirects are followed only when they also use HTTPS
     * @param expectedSize expected byte count, or -1 when absent
     * @param maxBytes mandatory positive upper bound for downloaded and existing files
     * @param expectedSha1 optional 40-character hexadecimal SHA-1 from a manifest
     * @param expectedSha256 optional 64-character hexadecimal SHA-256 from a manifest
     * @param cancellation cooperative cancellation token; null means never cancelled
     * @return verified file information; {@link DownloadResult#alreadyPresent} indicates reuse
     * @throws IOException for network, integrity, path, cancellation, or publication failures
     */
    public DownloadResult download(String relativePath, URL source, long expectedSize,
                                   long maxBytes, String expectedSha1, String expectedSha256,
                                   CancellationToken cancellation) throws IOException {
        validateArguments(source, expectedSize, maxBytes);
        final String sha1Expected = normalizeHash(expectedSha1, 40, "SHA-1");
        final String sha256Expected = normalizeHash(expectedSha256, 64, "SHA-256");
        final File target = resolveTarget(relativePath);
        final CancellationToken token = cancellation == null ? NEVER_CANCELLED : cancellation;
        checkCancelled(token);

        File parent = target.getParentFile();
        if (parent == null) {
            throw new IOException("Destination has no parent directory");
        }
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Could not create destination directory");
        }
        verifyInsideRoot(parent);

        if (target.exists()) {
            return verifyExisting(target, expectedSize, maxBytes, sha1Expected, sha256Expected,
                    token);
        }

        File temporary = File.createTempFile(TEMP_PREFIX, ".part", parent);
        Throwable operationFailure = null;
        try {
            Transfer transfer = streamToTemporary(source, temporary, expectedSize, maxBytes,
                    sha1Expected, sha256Expected, token);
            checkCancelled(token);
            try {
                publishWithoutReplacement(temporary, target);
            } catch (IOException publicationFailure) {
                // Another installer may have atomically published the same destination while
                // this download was in flight. Reuse it only after the usual manifest checks;
                // never overwrite it or treat mere existence as proof of correctness.
                if (!target.exists()) {
                    throw publicationFailure;
                }
                try {
                    return verifyExisting(target, expectedSize, maxBytes, sha1Expected,
                            sha256Expected, token);
                } catch (IOException verificationFailure) {
                    verificationFailure.addSuppressed(publicationFailure);
                    throw verificationFailure;
                }
            }
            return new DownloadResult(target, transfer.bytes, transfer.sha1, transfer.sha256,
                    false);
        } catch (IOException e) {
            operationFailure = e;
            throw e;
        } catch (RuntimeException e) {
            operationFailure = e;
            throw e;
        } catch (Error e) {
            operationFailure = e;
            throw e;
        } finally {
            // Delete only the uniquely created sibling temp; never touch an existing destination.
            if (temporary.exists() && !temporary.delete()) {
                IOException cleanupFailure = new IOException(
                        "Could not remove temporary download file");
                if (operationFailure != null) {
                    operationFailure.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private Transfer streamToTemporary(URL initialUrl, File temporary, long expectedSize,
                                       long maxBytes, String expectedSha1, String expectedSha256,
                                       CancellationToken token) throws IOException {
        MessageDigest sha1 = digest("SHA-1");
        MessageDigest sha256 = digest("SHA-256");
        long received = 0;
        HttpsURLConnection connection = openHttps(initialUrl);
        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTPS download returned HTTP status " + status);
            }
            String encoding = connection.getHeaderField("Content-Encoding");
            if (encoding != null && encoding.trim().length() != 0
                    && !"identity".equalsIgnoreCase(encoding.trim())) {
                throw new IOException("Compressed HTTP response is not accepted for manifest files");
            }
            long contentLength = parseContentLength(connection.getHeaderField("Content-Length"));
            if (contentLength > maxBytes) {
                throw new IOException("Server-declared file size exceeds configured limit");
            }
            if (expectedSize >= 0 && contentLength >= 0 && contentLength != expectedSize) {
                throw new IOException("Server-declared size does not match manifest");
            }

            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(temporary, false)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    checkCancelled(token);
                    if (read == 0) {
                        continue;
                    }
                    if ((long) read > maxBytes - received) {
                        throw new IOException("Downloaded file exceeds configured byte limit");
                    }
                    if (expectedSize >= 0 && (long) read > expectedSize - received) {
                        throw new IOException("Downloaded file is larger than manifest size");
                    }
                    output.write(buffer, 0, read);
                    sha1.update(buffer, 0, read);
                    sha256.update(buffer, 0, read);
                    received += read;
                }
                if (contentLength >= 0 && received != contentLength) {
                    throw new IOException("Downloaded byte count does not match Content-Length");
                }
                if (expectedSize >= 0 && received != expectedSize) {
                    throw new IOException("Downloaded file size does not match manifest");
                }
                String actualSha1 = hex(sha1.digest());
                String actualSha256 = hex(sha256.digest());
                verifyHashes(actualSha1, actualSha256, expectedSha1, expectedSha256);
                output.flush();
                output.getFD().sync();
                return new Transfer(received, actualSha1, actualSha256);
            }
        } finally {
            connection.disconnect();
        }
    }

    private HttpsURLConnection openHttps(URL initialUrl) throws IOException {
        URL current = initialUrl;
        for (int redirects = 0; ; redirects++) {
            validateHttpsUrl(current);
            HttpsURLConnection connection = (HttpsURLConnection) current.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(connectTimeoutMs);
            connection.setReadTimeout(readTimeoutMs);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", "NexusLauncher-LibraryDownloader/1");
            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException e) {
                connection.disconnect();
                throw e;
            }
            if (isRedirect(status)) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (redirects >= MAX_REDIRECTS) {
                    throw new IOException("Too many HTTPS redirects");
                }
                if (location == null || location.trim().length() == 0) {
                    throw new IOException("HTTPS redirect has no Location header");
                }
                try {
                    current = new URL(current, location.trim());
                } catch (Exception e) {
                    throw new IOException("Invalid HTTPS redirect URL", e);
                }
                validateHttpsUrl(current);
                continue;
            }
            return connection;
        }
    }

    private File resolveTarget(String relativePath) throws IOException {
        if (relativePath == null || relativePath.length() == 0 || relativePath.startsWith("/")) {
            throw new IOException("A non-empty relative destination path is required");
        }
        String[] segments = relativePath.split("/", -1);
        for (String segment : segments) {
            if (segment.length() == 0 || ".".equals(segment) || "..".equals(segment)
                    || segment.indexOf('\\') >= 0 || segment.indexOf(':') >= 0) {
                throw new IOException("Unsafe destination path");
            }
            for (int i = 0; i < segment.length(); i++) {
                if (segment.charAt(i) == 0 || Character.isISOControl(segment.charAt(i))) {
                    throw new IOException("Unsafe character in destination path");
                }
            }
        }
        File target = new File(root, relativePath).getCanonicalFile();
        if (!isBelowRoot(target.getPath())) {
            throw new IOException("Destination escapes download root");
        }
        verifyInsideRoot(target.getParentFile());
        return target;
    }

    private void verifyInsideRoot(File file) throws IOException {
        if (file == null) {
            throw new IOException("Invalid destination path");
        }
        String canonicalPath = file.getCanonicalPath();
        if (!canonicalPath.equals(rootPath) && !isBelowRoot(canonicalPath)) {
            throw new IOException("Destination path escapes download root");
        }
    }

    private boolean isBelowRoot(String path) {
        if (File.separator.equals(rootPath)) {
            return path.startsWith(File.separator) && !File.separator.equals(path);
        }
        return path.startsWith(rootPath + File.separator);
    }

    private DownloadResult verifyExisting(File target, long expectedSize, long maxBytes,
                                          String expectedSha1, String expectedSha256,
                                          CancellationToken token) throws IOException {
        if (!target.isFile()) {
            throw new IOException("Destination already exists and is not a regular file");
        }
        if (expectedSha1 == null && expectedSha256 == null) {
            throw new IOException("Destination exists; a manifest hash is required to reuse it");
        }
        long fileSize = target.length();
        if (fileSize > maxBytes || (expectedSize >= 0 && fileSize != expectedSize)) {
            throw new IOException("Existing destination does not match expected size");
        }
        MessageDigest sha1 = digest("SHA-1");
        MessageDigest sha256 = digest("SHA-256");
        InputStream input = new FileInputStream(target);
        long bytes = 0;
        try {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) != -1) {
                checkCancelled(token);
                if (read == 0) {
                    continue;
                }
                if ((long) read > maxBytes - bytes) {
                    throw new IOException("Existing destination exceeds configured byte limit");
                }
                sha1.update(buffer, 0, read);
                sha256.update(buffer, 0, read);
                bytes += read;
            }
        } finally {
            input.close();
        }
        // Re-check the number of bytes actually read, not only the earlier File.length().
        // The file could have changed between the initial stat and the end of this read.
        if (expectedSize >= 0 && bytes != expectedSize) {
            throw new IOException("Existing destination size changed while being verified");
        }
        String actualSha1 = hex(sha1.digest());
        String actualSha256 = hex(sha256.digest());
        verifyHashes(actualSha1, actualSha256, expectedSha1, expectedSha256);
        return new DownloadResult(target, bytes, actualSha1, actualSha256, true);
    }

    private static void publishWithoutReplacement(File temporary, File target) throws IOException {
        try {
            // link(2) is atomic and fails with EEXIST; unlike renameTo(), it cannot overwrite a
            // destination that appeared concurrently. Temp and target share the same directory.
            Os.link(temporary.getAbsolutePath(), target.getAbsolutePath());
            // File.delete() removes only the temporary directory entry; the target keeps the
            // verified inode. The caller's finally block retries cleanup if this fails.
            temporary.delete();
            return;
        } catch (ErrnoException linkFailure) {
            // Some Android filesystems or app sandboxes reject hard links even inside the same
            // directory. Fall back to an exclusive create (O_EXCL semantics via createNewFile),
            // then copy the already-verified temporary bytes. This never opens an existing
            // destination for writing and therefore cannot replace another installation.
            if (target.exists()) {
                throw new IOException(
                        "Destination appeared before the verified download could be published",
                        linkFailure);
            }
            if (!target.createNewFile()) {
                throw new IOException(
                        "Destination appeared before the verified download could be published",
                        linkFailure);
            }
            boolean published = false;
            try (InputStream input = new FileInputStream(temporary);
                 FileOutputStream output = new FileOutputStream(target, false)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (read > 0) output.write(buffer, 0, read);
                }
                output.flush();
                output.getFD().sync();
                published = true;
            } finally {
                if (!published && target.exists() && !target.delete()) {
                    IOException cleanup = new IOException(
                            "Could not remove incomplete destination after publication failure");
                    cleanup.addSuppressed(linkFailure);
                    throw cleanup;
                }
            }
        }
    }

    private static void validateArguments(URL source, long expectedSize, long maxBytes)
            throws IOException {
        if (source == null) {
            throw new IOException("Download URL is required");
        }
        if (expectedSize < -1) {
            throw new IOException("Expected size must be non-negative or -1 when unknown");
        }
        if (maxBytes <= 0) {
            throw new IOException("A positive maximum file size is required");
        }
        if (expectedSize > maxBytes) {
            throw new IOException("Expected size exceeds configured byte limit");
        }
        validateHttpsUrl(source);
    }

    private static void validateHttpsUrl(URL url) throws IOException {
        try {
            URI uri = url.toURI();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getHost().length() == 0 || uri.getUserInfo() != null
                    || uri.getFragment() != null) {
                throw new IOException("Only credential-free HTTPS URLs without fragments are allowed");
            }
        } catch (URISyntaxException e) {
            throw new IOException("Invalid download URL", e);
        }
    }

    private static String normalizeHash(String value, int expectedLength, String label)
            throws IOException {
        if (value == null || value.length() == 0) {
            return null;
        }
        if (value.length() != expectedLength) {
            throw new IOException("Invalid " + label + " hash length");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F'))) {
                throw new IOException("Invalid " + label + " hash encoding");
            }
        }
        return value.toLowerCase(Locale.US);
    }

    private static void verifyHashes(String actualSha1, String actualSha256,
                                     String expectedSha1, String expectedSha256)
            throws IOException {
        if (expectedSha1 != null && !expectedSha1.equals(actualSha1)) {
            throw new IOException("Downloaded file failed SHA-1 verification");
        }
        if (expectedSha256 != null && !expectedSha256.equals(actualSha256)) {
            throw new IOException("Downloaded file failed SHA-256 verification");
        }
    }

    private static MessageDigest digest(String algorithm) throws IOException {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("Required digest algorithm is unavailable: " + algorithm, e);
        }
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            result[i * 2] = digits[value >>> 4];
            result[i * 2 + 1] = digits[value & 0x0f];
        }
        return new String(result);
    }

    private static long parseContentLength(String value) throws IOException {
        if (value == null) {
            return -1;
        }
        String trimmed = value.trim();
        if (trimmed.length() == 0) {
            throw new IOException("Invalid Content-Length header");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            if (trimmed.charAt(i) < '0' || trimmed.charAt(i) > '9') {
                throw new IOException("Invalid Content-Length header");
            }
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            throw new IOException("Invalid Content-Length header", e);
        }
    }

    private static boolean isRedirect(int status) {
        return status == HttpURLConnection.HTTP_MOVED_PERM
                || status == HttpURLConnection.HTTP_MOVED_TEMP
                || status == HttpURLConnection.HTTP_SEE_OTHER
                || status == 307 || status == 308;
    }

    private static void checkCancelled(CancellationToken token) throws IOException {
        if (Thread.currentThread().isInterrupted() || token.isCancelled()) {
            throw new DownloadCancelledException();
        }
    }

    private static void checkTimeout(int timeout, String name) {
        if (timeout < 1 || timeout > 120000) {
            throw new IllegalArgumentException(name + " timeout must be between 1 and 120000 ms");
        }
    }

    /** Cooperative cancellation hook. Implementations should be thread-safe. */
    public interface CancellationToken {
        boolean isCancelled();
    }

    /** Exception thrown when the token is cancelled or the worker thread is interrupted. */
    public static final class DownloadCancelledException extends IOException {
        public DownloadCancelledException() {
            super("Library download was cancelled");
        }
    }

    /** Immutable result with verified digest values. */
    public static final class DownloadResult {
        public final File file;
        public final long bytes;
        public final String sha1;
        public final String sha256;
        public final boolean alreadyPresent;

        private DownloadResult(File file, long bytes, String sha1, String sha256,
                               boolean alreadyPresent) {
            this.file = file;
            this.bytes = bytes;
            this.sha1 = sha1;
            this.sha256 = sha256;
            this.alreadyPresent = alreadyPresent;
        }
    }

    private static final CancellationToken NEVER_CANCELLED = new CancellationToken() {
        @Override
        public boolean isCancelled() {
            return false;
        }
    };

    private static final class Transfer {
        final long bytes;
        final String sha1;
        final String sha256;

        Transfer(long bytes, String sha1, String sha256) {
            this.bytes = bytes;
            this.sha1 = sha1;
            this.sha256 = sha256;
        }
    }
}
