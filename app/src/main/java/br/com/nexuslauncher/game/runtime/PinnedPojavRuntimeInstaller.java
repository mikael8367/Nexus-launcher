package br.com.nexuslauncher.game.runtime;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads and stages one pinned Mojo/Pojav OpenJDK Android ARM64 package.
 *
 * <p>The full upstream ZIP is checked against a SHA-256 pin embedded in this application before
 * the two expected TAR.XZ members are decoded. The TAR extractor enforces path, type, link,
 * entry-count, expanded-size and XZ-memory limits. The final directory is committed by a
 * same-parent rename and is then registered by RuntimeManager. This installs runtime files only:
 * it does not prove that Android can load the JVM or that Minecraft can launch.</p>
 */
public final class PinnedPojavRuntimeInstaller {
    private static final long MAX_SOURCE_ZIP_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_UNIVERSAL_BYTES = 32L * 1024L * 1024L;
    private static final long MAX_ARM64_BYTES = 8L * 1024L * 1024L;
    private static final int MAX_SOURCE_ZIP_ENTRIES = 16;
    private static final long MAX_IGNORED_ARCHIVE_ENTRY_BYTES = 12L * 1024L * 1024L;
    private static final long MAX_IGNORED_ARCHIVE_BYTES = 24L * 1024L * 1024L;
    private static final long MAX_VERSION_METADATA_BYTES = 4096L;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final int MAX_REDIRECTS = 5;
    private static final String LOCK_NAME = ".nexus-pinned-pojav-install.lock";
    private static final String WORK_PREFIX = ".nexus-pojav-work-";
    private static final String STAGE_PREFIX = ".nexus-pojav-stage-";
    private static final String RUNTIME_PREFIX = "nexus-pojav-java-";

    private PinnedPojavRuntimeInstaller() { }

    /** Conservative per-package working-space bound, including extraction and safety margin. */
    public static long requiredFreeSpaceBytes() {
        return MAX_SOURCE_ZIP_BYTES + MAX_UNIVERSAL_BYTES + MAX_ARM64_BYTES
                + MojoTarRuntimeStager.MAX_EXPANDED_BYTES + 128L * 1024L * 1024L;
    }

    public interface Cancellation {
        boolean isCancelled();
    }

    public interface Listener {
        void onProgress(int javaMajor, String phase, long completedBytes, long totalBytes);
    }

    public static VerifiedRuntimeInstaller.InstallResult install(int javaMajor, File runtimeRoot,
            Cancellation cancellation, Listener listener) throws IOException {
        PojavRuntimeSourceCatalog.Source source = PojavRuntimeSourceCatalog.get(javaMajor);
        if (runtimeRoot == null) throw new IOException("Pasta privada de runtimes ausente.");
        checkCancelled(cancellation);
        File root = ensurePrivateDirectory(runtimeRoot);
        File lock = new File(root, LOCK_NAME);
        if (!lock.getAbsoluteFile().equals(lock.getCanonicalFile())) {
            throw new IOException("Arquivo de bloqueio contém alias simbólico.");
        }

        File work = null;
        File staged = null;
        RandomAccessFile lockHandle = null;
        FileLock lockLease = null;
        boolean committed = false;
        File destination = new File(root, runtimeId(javaMajor));
        try {
            // OS-managed lock: process death releases the lease automatically, so an interrupted
            // first-run download cannot leave a permanent stale lock file blocking retries.
            lockHandle = new RandomAccessFile(lock, "rw");
            try {
                lockLease = lockHandle.getChannel().tryLock();
            } catch (OverlappingFileLockException busy) {
                throw new IOException("Já existe uma instalação de runtime em andamento.", busy);
            }
            if (lockLease == null) throw new IOException("Já existe uma instalação de runtime em andamento.");
            cleanupAbandonedInstallData(root);
            // Recover only if a previous atomic rename completed but receipt persistence did not.
            // The existing directory is preserved and compared with a fresh pinned extraction.
            boolean recoverExisting = existsNoFollow(destination);
            long requiredBytes = requiredFreeSpaceBytes();
            if (recoverExisting) {
                File canonicalDestination = destination.getCanonicalFile();
                if (!destination.getAbsoluteFile().equals(canonicalDestination)
                        || !canonicalDestination.isDirectory()
                        || !root.equals(canonicalDestination.getParentFile())) {
                    throw new IOException("Já existe um destino de runtime inválido ou redirecionado; ele foi preservado.");
                }
                long existingBytes = RuntimeRegistry.packageTreeBytes(canonicalDestination);
                requiredBytes = RuntimeDiskSpace.saturatedAdd(requiredBytes, existingBytes);
                if (requiredBytes == Long.MAX_VALUE) {
                    throw new IOException("Estimativa de armazenamento para recuperar o runtime excedeu o limite.");
                }
            }
            RuntimeDiskSpace.Check space = RuntimeDiskSpace.inspect(root, requiredBytes, 0L);
            if (!space.measured || !space.enough) {
                throw new IOException("Espaço livre insuficiente para instalar ou recuperar Java " + javaMajor
                        + ". Necessário reservar aproximadamente "
                        + (requiredBytes / (1024L * 1024L)) + " MiB. " + space.diagnostic);
            }
            work = createPrivateChild(root, WORK_PREFIX + UUID.randomUUID().toString());
            File archive = new File(work, source.assetName);
            emit(listener, javaMajor, "Baixando pacote Android ARM64", 0, -1);
            String actualSha = downloadAndHash(source.downloadUrl, archive, javaMajor, cancellation, listener);
            if (!constantTimeEquals(source.sha256, actualSha)) {
                throw new IOException("O SHA-256 do pacote Java " + javaMajor + " não corresponde ao hash fixado no launcher.");
            }
            checkCancelled(cancellation);

            File universal = new File(work, "universal.tar.xz");
            File arm64 = new File(work, "bin-arm64.tar.xz");
            extractPayloads(archive, universal, arm64, javaMajor, cancellation);
            checkCancelled(cancellation);

            emit(listener, javaMajor, "Validando e extraindo bibliotecas ARM64", 0, -1);
            try (InputStream common = new BufferedInputStream(new FileInputStream(universal));
                 InputStream nativePair = new BufferedInputStream(new FileInputStream(arm64))) {
                staged = MojoXzRuntimeStager.stageXzTarPair(common, nativePair, root, STAGE_PREFIX).directory;
            }

            checkCancelled(cancellation);
            emit(listener, javaMajor, "Validando arquivos da JVM", 0, -1);
            VerifiedRuntimeInstaller.prepareStagedRuntime(staged, javaMajor);
            File canonicalStage = staged.getCanonicalFile();
            if (!canonicalStage.equals(staged.getAbsoluteFile())
                    || !root.equals(canonicalStage.getParentFile())
                    || !canonicalStage.getName().startsWith(STAGE_PREFIX)) {
                throw new IOException("A pasta extraída não pertence ao staging privado esperado.");
            }
            if (recoverExisting) {
                String stagedFingerprint = RuntimeRegistry.fingerprintPackageTree(canonicalStage);
                String existingFingerprint = RuntimeRegistry.fingerprintPackageTree(destination);
                if (!constantTimeEquals(stagedFingerprint, existingFingerprint)) {
                    throw new IOException("Já existe uma pasta Java " + javaMajor
                            + " com conteúdo diferente do pacote oficial. Nenhum arquivo existente foi alterado.");
                }
                VerifiedRuntimeInstaller.prepareStagedRuntime(destination, javaMajor);
                emit(listener, javaMajor, "Instalação anterior recuperada sem sobrescrever arquivos", 1, 1);
                return VerifiedRuntimeInstaller.createPinnedInstallResult(
                        destination.getName(), destination, javaMajor, actualSha);
            }
            if (existsNoFollow(destination)) {
                throw new IOException("A pasta de destino apareceu durante a instalação; nada foi substituído.");
            }
            checkCancelled(cancellation);
            emit(listener, javaMajor, "Finalizando instalação", 0, 1);
            if (!staged.renameTo(destination)) {
                throw new IOException("Não foi possível confirmar a instalação por rename atômico.");
            }
            committed = true;
            staged = null;
            emit(listener, javaMajor, "Arquivos instalados e verificados", 1, 1);
            return VerifiedRuntimeInstaller.createPinnedInstallResult(
                    destination.getName(), destination, javaMajor, actualSha);
        } finally {
            if (!committed && staged != null) deleteOwnedChild(root, staged, STAGE_PREFIX);
            if (!committed && destination.exists()) {
                // The destination is removed only if this invocation performed the rename.
                // committed is set immediately after a successful rename, so this branch does not
                // remove a pre-existing or concurrently created directory.
            }
            if (work != null) deleteOwnedChild(root, work, WORK_PREFIX);
            if (lockLease != null) {
                try { lockLease.release(); } catch (IOException ignored) { }
            }
            if (lockHandle != null) {
                try { lockHandle.close(); } catch (IOException ignored) { }
            }
        }
    }

    private static String downloadAndHash(String source, File target, int major,
            Cancellation cancellation, Listener listener) throws IOException {
        URL url = new URL(source);
        for (int redirects = 0; ; redirects++) {
            validateHttps(url);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", "NexusLauncher-PinnedRuntime/1");
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    if (redirects >= MAX_REDIRECTS) throw new IOException("O servidor redirecionou vezes demais.");
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Redirecionamento sem destino.");
                    url = new URL(url, location);
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("Download do Java " + major + " falhou (HTTP " + status + ").");
                }
                long declared = connection.getContentLength();
                if (declared > MAX_SOURCE_ZIP_BYTES) throw new IOException("Pacote Java excede o limite permitido.");
                MessageDigest digest = sha256();
                long total = 0;
                try (InputStream input = new BufferedInputStream(connection.getInputStream());
                     FileOutputStream output = new FileOutputStream(target)) {
                    byte[] buffer = new byte[32768];
                    for (;;) {
                        checkCancelled(cancellation);
                        int count = input.read(buffer);
                        if (count < 0) break;
                        if (count == 0) continue;
                        if (count > MAX_SOURCE_ZIP_BYTES - total) {
                            throw new IOException("Pacote Java excede o limite durante o download.");
                        }
                        output.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                        total += count;
                        emit(listener, major, "Baixando pacote Android ARM64", total,
                                declared > 0 ? declared : -1);
                    }
                    output.getFD().sync();
                }
                if (total == 0 || (declared > 0 && total != declared)) {
                    throw new IOException("O pacote Java foi baixado incompleto.");
                }
                return hex(digest.digest());
            } finally {
                connection.disconnect();
            }
        }
    }

    private static void extractPayloads(File archive, File universal, File arm64, int major,
            Cancellation cancellation) throws IOException {
        boolean sawUniversal = false;
        boolean sawArm64 = false;
        long universalBytes = 0;
        long arm64Bytes = 0;
        long ignoredBytes = 0;
        int entryCount = 0;
        Set<String> seenNames = new HashSet<String>();
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            ZipEntry entry;
            byte[] buffer = new byte[32768];
            while ((entry = zip.getNextEntry()) != null) {
                checkCancelled(cancellation);
                if (++entryCount > MAX_SOURCE_ZIP_ENTRIES) {
                    throw new IOException("O ZIP Java contém entradas demais.");
                }
                if (entry.isDirectory()) throw new IOException("O ZIP Java contém diretório inesperado.");
                String name = entry.getName();
                if (!seenNames.add(name)) {
                    throw new IOException("O ZIP Java contém entrada duplicada: " + safeName(name));
                }

                if ("universal.tar.xz".equals(name) || "bin-arm64.tar.xz".equals(name)) {
                    File output;
                    long limit;
                    if ("universal.tar.xz".equals(name)) {
                        sawUniversal = true;
                        output = universal;
                        limit = MAX_UNIVERSAL_BYTES;
                    } else {
                        sawArm64 = true;
                        output = arm64;
                        limit = MAX_ARM64_BYTES;
                    }
                    if (entry.getSize() > limit) throw new IOException("Payload TAR.XZ excede o limite.");
                    long copied = 0;
                    try (FileOutputStream sink = new FileOutputStream(output)) {
                        for (;;) {
                            checkCancelled(cancellation);
                            int count = zip.read(buffer);
                            if (count < 0) break;
                            if (count == 0) continue;
                            if (count > limit - copied) {
                                throw new IOException("Payload TAR.XZ excede o limite durante a extração.");
                            }
                            sink.write(buffer, 0, count);
                            copied += count;
                        }
                        sink.getFD().sync();
                    }
                    if (copied == 0 || (entry.getSize() >= 0 && copied != entry.getSize())) {
                        throw new IOException("Payload TAR.XZ incompleto.");
                    }
                    if ("universal.tar.xz".equals(name)) universalBytes = copied;
                    else arm64Bytes = copied;
                    zip.closeEntry();
                    continue;
                }

                // The official upstream archive is multi-architecture. Drain only its known
                // non-ARM64 members under strict byte quotas; never extract them into JAVA_HOME.
                if (!isIgnoredMultiarchEntry(name)) {
                    throw new IOException("O ZIP Java contém arquivo ausente ou não permitido: " + safeName(name));
                }
                long limit = "version".equals(name)
                        ? MAX_VERSION_METADATA_BYTES : MAX_IGNORED_ARCHIVE_ENTRY_BYTES;
                if (entry.getSize() > limit) {
                    throw new IOException("Payload de arquitetura não selecionada excede o limite.");
                }
                long copied = 0;
                for (;;) {
                    checkCancelled(cancellation);
                    int count = zip.read(buffer);
                    if (count < 0) break;
                    if (count == 0) continue;
                    if (count > limit - copied
                            || count > MAX_IGNORED_ARCHIVE_BYTES - ignoredBytes - copied) {
                        throw new IOException("Payloads de arquiteturas não selecionadas excedem o limite total.");
                    }
                    copied += count;
                }
                if (copied == 0 || (entry.getSize() >= 0 && copied != entry.getSize())) {
                    throw new IOException("Payload opcional do ZIP Java está vazio ou incompleto.");
                }
                ignoredBytes += copied;
                zip.closeEntry();
            }
        }
        if (!sawUniversal || !sawArm64 || universalBytes == 0 || arm64Bytes == 0) {
            throw new IOException("O ZIP Java " + major + " não contém o par TAR.XZ ARM64 esperado.");
        }
    }

    private static boolean isIgnoredMultiarchEntry(String name) {
        return "bin-arm.tar.xz".equals(name)
                || "bin-x86.tar.xz".equals(name)
                || "bin-x86_64.tar.xz".equals(name)
                || "version".equals(name);
    }

    /** Removes only abandoned temporary directories created by this installer, after taking its OS lock. */
    private static void cleanupAbandonedInstallData(File root) {
        File[] children = root.listFiles();
        if (children == null) return;
        for (File child : children) {
            String name = child.getName();
            if (name.startsWith(WORK_PREFIX)) deleteOwnedChild(root, child, WORK_PREFIX);
            else if (name.startsWith(STAGE_PREFIX)) deleteOwnedChild(root, child, STAGE_PREFIX);
        }
    }

    private static File ensurePrivateDirectory(File directory) throws IOException {
        File absolute = directory.getAbsoluteFile();
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Não foi possível criar a pasta privada de runtimes.");
        }
        File canonical = directory.getCanonicalFile();
        if (!absolute.equals(canonical) || !canonical.isDirectory()) {
            throw new IOException("A pasta de runtimes contém alias simbólico ou não é diretório.");
        }
        return canonical;
    }

    private static File createPrivateChild(File root, String name) throws IOException {
        File child = new File(root, name);
        if (!child.mkdir()) throw new IOException("Não foi possível criar a pasta temporária da instalação.");
        if (!child.getCanonicalFile().equals(child.getAbsoluteFile())
                || !root.equals(child.getCanonicalFile().getParentFile())) {
            child.delete();
            throw new IOException("A pasta temporária saiu da raiz privada.");
        }
        return child;
    }

    private static boolean existsNoFollow(File file) throws IOException {
        return !file.getAbsoluteFile().equals(file.getCanonicalFile()) || file.exists();
    }

    private static void deleteOwnedChild(File root, File child, String prefix) {
        if (root == null || child == null) return;
        try {
            File absolute = child.getAbsoluteFile();
            File canonical = child.getCanonicalFile();
            if (!absolute.equals(canonical)) {
                // Delete an alias itself; never recurse through its target.
                child.delete();
                return;
            }
            if (!root.equals(absolute.getParentFile()) || !root.equals(canonical.getParentFile())
                    || !absolute.getName().startsWith(prefix)) return;
            deleteTree(child);
        } catch (IOException ignored) { }
    }

    private static void deleteTree(File file) {
        if (file == null) return;
        try {
            if (!file.getAbsoluteFile().equals(file.getCanonicalFile())) {
                file.delete();
                return;
            }
            if (!file.exists()) return;
            if (file.isDirectory()) {
                File[] children = file.listFiles();
                if (children == null) return;
                for (File child : children) deleteTree(child);
            }
            file.delete();
        } catch (IOException ignored) { }
    }

    private static String runtimeId(int major) {
        return RUNTIME_PREFIX + major + "-arm64-v1";
    }

    private static void validateHttps(URL url) throws IOException {
        if (url == null || !"https".equalsIgnoreCase(url.getProtocol())
                || url.getHost() == null || url.getHost().length() == 0
                || url.getUserInfo() != null) {
            throw new IOException("O download do runtime exige HTTPS sem credenciais.");
        }
    }

    private static void checkCancelled(Cancellation cancellation) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()
                || (cancellation != null && cancellation.isCancelled())) {
            throw new InterruptedIOException("Download do runtime cancelado.");
        }
    }

    private static void emit(Listener listener, int major, String phase, long complete, long total) {
        if (listener == null) return;
        try { listener.onProgress(major, phase, complete, total); }
        catch (RuntimeException ignored) { }
    }

    private static String safeName(String name) {
        if (name == null) return "(nome ausente)";
        return name.length() > 80 ? name.substring(0, 80) : name;
    }

    private static MessageDigest sha256() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 indisponível."); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value >>> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString().toLowerCase(Locale.ROOT);
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null || expected.length() != actual.length()) return false;
        int difference = 0;
        for (int i = 0; i < expected.length(); i++) difference |= expected.charAt(i) ^ actual.charAt(i);
        return difference == 0;
    }
}
