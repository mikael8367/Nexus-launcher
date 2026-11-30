package br.com.nexuslauncher.game.validation;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Read-only integrity and path audit for artifacts described by Mojang version/asset metadata.
 * The caller supplies already-parsed official metadata; this class does not fetch, install,
 * delete, or modify anything. It is deliberately independent of Android and can be unit-tested
 * with a Java 8 runtime.
 *
 * <p>An audit is a point-in-time check, not a launch authorization or protection against a hostile
 * process changing files after the check. Re-audit immediately before use, and only use this with
 * an app-private game directory.</p>
 */
public final class ArtifactIntegrityAuditor {
    public static final int MAX_ARTIFACT_COUNT = 200000;
    public static final long MAX_TOTAL_BYTES = 20L * 1024L * 1024L * 1024L;
    public static final long MAX_ASSET_BYTES = 256L * 1024L * 1024L;
    public static final long MAX_LIBRARY_BYTES = 512L * 1024L * 1024L;
    private static final int BUFFER_SIZE = 32768;
    private static final Pattern SHA1 = Pattern.compile("[0-9a-fA-F]{40}");
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_.+-]{1,255}");

    public enum Kind { ASSET, LIBRARY }

    public enum Status {
        VERIFIED,
        MISSING,
        INVALID_METADATA,
        INVALID_PATH,
        OUTSIDE_ROOT,
        SYMBOLIC_LINK,
        NOT_REGULAR_FILE,
        WRONG_SIZE,
        HASH_MISMATCH,
        DUPLICATE_PATH,
        UNREADABLE,
        CHANGED_DURING_AUDIT,
        CANCELLED
    }

    /** A single artifact record copied from trusted, already-validated official metadata. */
    public static final class Artifact {
        public final Kind kind;
        public final String relativePath;
        public final String sha1;
        public final long size;
        public final String sourceUrl;

        public Artifact(Kind kind, String relativePath, String sha1, long size, String sourceUrl) {
            this.kind = kind;
            this.relativePath = relativePath;
            this.sha1 = sha1;
            this.size = size;
            this.sourceUrl = sourceUrl;
        }
    }

    /** Optional cooperative cancellation; checked between artifacts and streamed chunks. */
    public interface Cancellation { boolean isCancelled(); }

    public static final class Result {
        public final Artifact artifact;
        public final Status status;
        public final long bytesRead;

        private Result(Artifact artifact, Status status, long bytesRead) {
            this.artifact = artifact;
            this.status = status;
            this.bytesRead = bytesRead;
        }

        public boolean isVerified() { return status == Status.VERIFIED; }
    }

    public static final class AuditReport {
        public final List<Result> results;
        public final boolean cancelled;
        public final long expectedBytes;

        private AuditReport(List<Result> results, boolean cancelled, long expectedBytes) {
            this.results = Collections.unmodifiableList(new ArrayList<Result>(results));
            this.cancelled = cancelled;
            this.expectedBytes = expectedBytes;
        }

        public int count(Status status) {
            int count = 0;
            for (Result result : results) if (result.status == status) count++;
            return count;
        }

        public boolean isComplete() { return !cancelled; }

        public boolean allVerified() {
            if (cancelled) return false;
            for (Result result : results) if (!result.isVerified()) return false;
            return true;
        }
    }

    private final File root;
    private final String rootPath;

    public ArtifactIntegrityAuditor(File gameRoot) throws IOException {
        if (gameRoot == null || !gameRoot.isDirectory())
            throw new IOException("Game root must be an existing directory");
        this.root = gameRoot.getCanonicalFile();
        this.rootPath = root.getPath();
    }

    /** Audits a bounded collection of files without changing them or making network requests. */
    public AuditReport audit(List<Artifact> artifacts, Cancellation cancellation) {
        List<Result> results = new ArrayList<Result>();
        if (artifacts == null || artifacts.size() > MAX_ARTIFACT_COUNT) {
            results.add(new Result(null, Status.INVALID_METADATA, 0));
            return new AuditReport(results, false, 0);
        }
        Cancellation token = cancellation == null ? NEVER_CANCELLED : cancellation;
        Set<String> paths = new HashSet<String>();
        long total = 0;
        for (Artifact artifact : artifacts) {
            if (token.isCancelled()) return new AuditReport(results, true, total);
            Status metadata = validateMetadata(artifact);
            if (metadata != null) {
                results.add(new Result(artifact, metadata, 0));
                continue;
            }
            if (!paths.add(artifact.relativePath)) {
                results.add(new Result(artifact, Status.DUPLICATE_PATH, 0));
                continue;
            }
            if (artifact.size > MAX_TOTAL_BYTES - total) {
                results.add(new Result(artifact, Status.INVALID_METADATA, 0));
                continue;
            }
            total += artifact.size;
            Result result = auditOne(artifact, token);
            results.add(result);
            if (result.status == Status.CANCELLED)
                return new AuditReport(results, true, total);
        }
        return new AuditReport(results, false, total);
    }

    private Result auditOne(Artifact artifact, Cancellation cancellation) {
        try {
            File target = resolve(artifact.relativePath);
            if (!target.exists()) return new Result(artifact, Status.MISSING, 0);
            if (!target.isFile()) return new Result(artifact, Status.NOT_REGULAR_FILE, 0);
            long beforeLength = target.length();
            long beforeModified = target.lastModified();
            if (beforeLength != artifact.size)
                return new Result(artifact, Status.WRONG_SIZE, 0);

            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            long count = 0;
            InputStream input = new FileInputStream(target);
            try {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (cancellation.isCancelled())
                        return new Result(artifact, Status.CANCELLED, count);
                    if (read == 0) continue;
                    if ((long) read > artifact.size - count)
                        return new Result(artifact, Status.CHANGED_DURING_AUDIT, count + read);
                    digest.update(buffer, 0, read);
                    count += read;
                }
            } finally {
                input.close();
            }
            if (count != artifact.size || target.length() != beforeLength
                    || target.lastModified() != beforeModified)
                return new Result(artifact, Status.CHANGED_DURING_AUDIT, count);
            if (!hex(digest.digest()).equals(artifact.sha1.toLowerCase(Locale.US)))
                return new Result(artifact, Status.HASH_MISMATCH, count);
            return new Result(artifact, Status.VERIFIED, count);
        } catch (InvalidPathException e) {
            return new Result(artifact, e.status, 0);
        } catch (IOException e) {
            return new Result(artifact, Status.UNREADABLE, 0);
        } catch (SecurityException e) {
            return new Result(artifact, Status.UNREADABLE, 0);
        } catch (NoSuchAlgorithmException e) {
            return new Result(artifact, Status.UNREADABLE, 0);
        }
    }

    private Status validateMetadata(Artifact artifact) {
        if (artifact == null || artifact.kind == null || artifact.relativePath == null
                || artifact.sha1 == null || !SHA1.matcher(artifact.sha1).matches()
                || artifact.size < 0 || artifact.sourceUrl == null
                || !isOfficialSource(artifact.sourceUrl)) return Status.INVALID_METADATA;
        long perFileMax = artifact.kind == Kind.ASSET ? MAX_ASSET_BYTES : MAX_LIBRARY_BYTES;
        if (artifact.size > perFileMax) return Status.INVALID_METADATA;
        if (!isSafeRelativePath(artifact.relativePath)) return Status.INVALID_PATH;
        if (artifact.kind == Kind.ASSET) {
            String hash = artifact.sha1.toLowerCase(Locale.US);
            if (!artifact.relativePath.equals("assets/objects/" + hash.substring(0, 2)
                    + "/" + hash)) return Status.INVALID_PATH;
            if (!isOfficialAssetUrl(artifact.sourceUrl, hash)) return Status.INVALID_METADATA;
        }
        return null;
    }

    private File resolve(String relativePath) throws IOException, InvalidPathException {
        String[] segments = relativePath.split("/", -1);
        File current = root;
        for (String segment : segments) {
            current = new File(current, segment);
            // Canonical-vs-absolute path comparison detects a symlink without relying on
            // java.nio.file.Files, which is unavailable on some supported Android API levels.
            if (!current.getCanonicalPath().equals(current.getAbsolutePath()))
                throw new InvalidPathException(Status.SYMBOLIC_LINK);
        }
        File target = current.getCanonicalFile();
        String path = target.getPath();
        if (!path.equals(rootPath) && !path.startsWith(rootPath + File.separator))
            throw new InvalidPathException(Status.OUTSIDE_ROOT);
        return target;
    }

    private static boolean isSafeRelativePath(String path) {
        if (path.length() == 0 || path.startsWith("/") || path.indexOf('\\') >= 0
                || path.indexOf(':') >= 0) return false;
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (".".equals(segment) || "..".equals(segment)
                    || !SEGMENT.matcher(segment).matches()) return false;
            for (int i = 0; i < segment.length(); i++)
                if (Character.isISOControl(segment.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isOfficialSource(String source) {
        try {
            URI uri = new URL(source).toURI();
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || uri.getUserInfo() != null || uri.getFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) return false;
            host = host.toLowerCase(Locale.US);
            return host.equals("minecraft.net") || host.endsWith(".minecraft.net")
                    || host.equals("mojang.com") || host.endsWith(".mojang.com")
                    || host.equals("mojang.net") || host.endsWith(".mojang.net")
                    || "repo.maven.apache.org".equals(host) || "repo1.maven.org".equals(host);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isOfficialAssetUrl(String source, String hash) {
        try {
            URI uri = new URL(source).toURI();
            return "resources.download.minecraft.net".equalsIgnoreCase(uri.getHost())
                    && ("/" + hash.substring(0, 2) + "/" + hash).equals(uri.getRawPath())
                    && uri.getRawQuery() == null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String hex(byte[] bytes) {
        char[] alphabet = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            result[i * 2] = alphabet[value >>> 4];
            result[i * 2 + 1] = alphabet[value & 0x0f];
        }
        return new String(result);
    }

    private static final Cancellation NEVER_CANCELLED = new Cancellation() {
        @Override public boolean isCancelled() { return false; }
    };

    private static final class InvalidPathException extends Exception {
        private static final long serialVersionUID = 1L;
        final Status status;
        InvalidPathException(Status status) { this.status = status; }
    }
}
