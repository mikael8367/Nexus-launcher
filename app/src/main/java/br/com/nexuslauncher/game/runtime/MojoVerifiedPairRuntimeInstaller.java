package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Experimental, non-launching transaction for the pinned Mojo Java 17/21/25 ARM64 TAR.XZ pair.
 *
 * <p>Artifacts must already exist locally. They are first copied, with strict size limits, into a
 * fresh operation directory beneath an existing app-private trusted root. The exact private copies
 * are signature/hash verified and then decoded; this avoids verifying one pathname and extracting
 * potentially different bytes later. Extraction uses the bounded XZ and strict USTAR stagers. The
 * merged tree is layout-checked and committed by same-parent directory rename to a fixed,
 * non-reusable runtime ID. Existing IDs are rejected. This class never launches,
 * loads, registers, chmods, or makes a runtime executable.</p>
 *
 * <p>Call synchronously on a worker thread. The trusted root must be an existing, app-private,
 * non-symlink directory (for Android, a private internal files/no-backup directory). Do not supply
 * shared/external storage. This remains experimental until the upstream source, artifacts, layout,
 * and behavior have been independently validated on Android.</p>
 */
public final class MojoVerifiedPairRuntimeInstaller {
    private static final String ID_PREFIX = "mojo-java-";
    private static final String LOCK_NAME = ".mojo-verified-pair-install.lock";
    private static final String WORK_PREFIX = ".mojo-verified-pair-work-";
    private static final String STAGE_PREFIX = ".mojo-tar-stage-";
    private static final int COPY_BUFFER_BYTES = 32768;
    private static final Pattern JAVA_VERSION = Pattern.compile("^JAVA_VERSION=\\\"([^\\\"]+)\\\"$");
    private static final Pattern OS_ARCH_RELEASE = Pattern.compile("^OS_ARCH=\\\"([^\\\"]+)\\\"$");

    private MojoVerifiedPairRuntimeInstaller() { }

    public enum State {
        STARTING, SNAPSHOTTING, VERIFYING, EXTRACTING, VALIDATING, COMMITTING, INSTALLED, FAILED
    }

    public enum Artifact { MANIFEST, CERTIFICATE, UNIVERSAL, ARM64 }

    /** Callbacks run synchronously on the invoking worker thread; callback exceptions are ignored. */
    public interface Listener {
        void onStateChanged(State state);
        void onProgress(Progress progress);
    }

    public static final class Progress {
        public final State state;
        public final Artifact artifact;
        public final long completedBytes;
        public final long totalBytes;

        private Progress(State state, Artifact artifact, long completedBytes, long totalBytes) {
            this.state = state;
            this.artifact = artifact;
            this.completedBytes = completedBytes;
            this.totalBytes = totalBytes;
        }
    }

    /** Result describes files only; launchable is permanently false in this experimental API. */
    public static final class InstallResult {
        public final int javaMajor;
        public final File runtimeDirectory;
        public final String universalSha256;
        public final String arm64Sha256;
        public final boolean pinnedArtifactsVerified;
        public final boolean launchable = false;

        private InstallResult(int javaMajor, File runtimeDirectory, String universalSha256,
                String arm64Sha256, boolean pinnedArtifactsVerified) {
            this.javaMajor = javaMajor;
            this.runtimeDirectory = runtimeDirectory;
            this.universalSha256 = universalSha256;
            this.arm64Sha256 = arm64Sha256;
            this.pinnedArtifactsVerified = pinnedArtifactsVerified;
        }
    }

    /**
     * Install from four already-available artifact files. No network access is performed.
     * The manifest and certificate must be the original upstream manifest and an independently
     * obtained pinned signer certificate; the production verifier enforces the pinned identities.
     */
    public static InstallResult install(int javaMajor, File originalVersionManifest,
            File independentCertificate, File universalTarXz, File arm64TarXz, File trustedRoot,
            Listener listener) throws IOException {
        return installInternal(javaMajor, originalVersionManifest, independentCertificate,
                universalTarXz, arm64TarXz, trustedRoot, listener, PINNED_VERIFIER, true);
    }

    /** Package-private, conspicuously test-only injection for transaction tests using tiny fixtures. */
    static InstallResult installForTests(int javaMajor, File originalVersionManifest,
            File independentCertificate, File universalTarXz, File arm64TarXz, File trustedRoot,
            Listener listener, TestVerifier verifier) throws IOException {
        if (verifier == null) throw new IllegalArgumentException("Test verifier obrigatório.");
        return installInternal(javaMajor, originalVersionManifest, independentCertificate,
                universalTarXz, arm64TarXz, trustedRoot, listener, new Verifier() {
                    @Override public Outcome verify(int major, File manifest, File certificate,
                            File universal, File arm64) throws IOException {
                        return verifier.verify(major, manifest, certificate, universal, arm64);
                    }
                }, false);
    }

    private static final Verifier PINNED_VERIFIER = new Verifier() {
        @Override public Outcome verify(int major, File manifest, File certificate, File universal,
                File arm64) throws IOException {
            MojoRuntimePackageVerifier.Verification verification;
            try (InputStream version = new FileInputStream(manifest);
                 InputStream signer = new FileInputStream(certificate);
                 InputStream common = new FileInputStream(universal);
                 InputStream nativePair = new FileInputStream(arm64)) {
                verification = MojoRuntimePackageVerifier.verify(major, version, signer,
                        common, nativePair);
            }
            return new Outcome(verification.universalSha256, verification.arm64Sha256, true);
        }
    };

    private static InstallResult installInternal(int javaMajor, File manifestSource,
            File certificateSource, File universalSource, File arm64Source, File trustedRoot,
            Listener listener, Verifier verifier, boolean requirePinnedVerification) throws IOException {
        if (javaMajor != 17 && javaMajor != 21 && javaMajor != 25) {
            throw new IllegalArgumentException("Somente Java 17, 21 ou 25 são aceitos.");
        }
        if (manifestSource == null || certificateSource == null || universalSource == null
                || arm64Source == null || trustedRoot == null || verifier == null) {
            throw new IllegalArgumentException("Os quatro artefatos e a raiz confiável são obrigatórios.");
        }
        emitState(listener, State.STARTING);
        final File root;
        try {
            root = requireTrustedRoot(trustedRoot);
        } catch (IOException invalidRoot) {
            fail(listener);
            throw invalidRoot;
        }
        File destination = new File(root, ID_PREFIX + javaMajor + "-arm64");
        final boolean destinationExists;
        try {
            destinationExists = existsNoFollow(destination);
        } catch (IOException destinationCheckFailure) {
            fail(listener);
            throw destinationCheckFailure;
        }
        if (destinationExists) {
            fail(listener);
            throw new IOException("Este ID de runtime já existe; nada será substituído.");
        }

        File lock = new File(root, LOCK_NAME);
        boolean lockOwned = false;
        File work = null;
        File extracted = null;
        boolean committed = false;
        try {
            if (!lock.createNewFile()) {
                throw new IOException("Outra instalação está em andamento ou existe um bloqueio; não será removido.");
            }
            lockOwned = true;
            requireTrustedRoot(root);
            if (existsNoFollow(destination)) {
                throw new IOException("Este ID de runtime já existe; nada será substituído.");
            }
            work = createPrivateChild(root, WORK_PREFIX + UUID.randomUUID().toString());

            emitState(listener, State.SNAPSHOTTING);
            long manifestBytes = checkedSourceLength(manifestSource, MojoRuntimePackageVerifier.MAX_VERSION_BYTES);
            long certificateBytes = checkedSourceLength(certificateSource,
                    MojoRuntimePackageVerifier.MAX_CERTIFICATE_BYTES);
            long universalBytes = checkedSourceLength(universalSource,
                    MojoRuntimePackageVerifier.MAX_UNIVERSAL_BYTES);
            long arm64Bytes = checkedSourceLength(arm64Source, MojoRuntimePackageVerifier.MAX_ARM64_BYTES);
            long totalBytes = manifestBytes + certificateBytes + universalBytes + arm64Bytes;
            long[] completed = new long[] {0L};
            File manifest = snapshot(manifestSource, work, "version", Artifact.MANIFEST,
                    manifestBytes, MojoRuntimePackageVerifier.MAX_VERSION_BYTES, completed, totalBytes, listener);
            File certificate = snapshot(certificateSource, work, "signer.pem", Artifact.CERTIFICATE,
                    certificateBytes, MojoRuntimePackageVerifier.MAX_CERTIFICATE_BYTES, completed, totalBytes, listener);
            File universal = snapshot(universalSource, work, "universal.tar.xz", Artifact.UNIVERSAL,
                    universalBytes, MojoRuntimePackageVerifier.MAX_UNIVERSAL_BYTES, completed, totalBytes, listener);
            File arm64 = snapshot(arm64Source, work, "bin-arm64.tar.xz", Artifact.ARM64,
                    arm64Bytes, MojoRuntimePackageVerifier.MAX_ARM64_BYTES, completed, totalBytes, listener);

            emitState(listener, State.VERIFYING);
            Outcome outcome = verifier.verify(javaMajor, manifest, certificate, universal, arm64);
            if (outcome == null || outcome.universalSha256 == null || outcome.arm64Sha256 == null
                    || (requirePinnedVerification && !outcome.pinned)) {
                throw new IOException("Verificador não retornou identidade de artefatos.");
            }

            throwIfInterrupted();
            emitState(listener, State.EXTRACTING);
            try (InputStream common = new FileInputStream(universal);
                 InputStream nativePair = new FileInputStream(arm64)) {
                MojoTarRuntimeStager.StagedPair staged = MojoXzRuntimeStager.stageXzTarPair(
                        common, nativePair, root);
                extracted = staged.directory;
            }
            throwIfInterrupted();
            requireOwnedStage(root, extracted);

            emitState(listener, State.VALIDATING);
            throwIfInterrupted();
            validateRuntimeTree(extracted, javaMajor);
            emitState(listener, State.COMMITTING);
            // Callbacks are synchronous; recheck after them, immediately before rename. File.renameTo
            // has no portable no-replace guarantee, so the private-root/exclusive-lock contract is
            // essential against non-cooperating writers racing this final check.
            requireTrustedRoot(root);
            if (existsNoFollow(destination)) {
                throw new IOException("O ID de destino apareceu durante a operação; nada será substituído.");
            }
            // The stage and destination are direct children of the same trusted directory; rename
            // is therefore a same-filesystem directory transaction, not a copy/overlay operation.
            if (!extracted.renameTo(destination)) {
                throw new IOException("Commit atômico por rename falhou; o ID existente foi preservado.");
            }
            committed = true;
            extracted = null;
            emitState(listener, State.INSTALLED);
            return new InstallResult(javaMajor, destination, outcome.universalSha256,
                    outcome.arm64Sha256, outcome.pinned);
        } catch (IOException failure) {
            fail(listener);
            throw failure;
        } catch (RuntimeException failure) {
            fail(listener);
            throw new IOException("Falha inesperada na instalação experimental; nenhum runtime foi iniciado.", failure);
        } finally {
            if (!committed && extracted != null) deleteOwnedStage(root, extracted);
            if (work != null) deleteOwnedWork(root, work);
            if (lockOwned) {
                // Delete only our lock file after verifying it is still an ordinary child. If an
                // unexpected replacement occurred, leave it in place rather than follow it.
                if (isDirectOwnedChild(root, lock, LOCK_NAME) && lock.isFile()) lock.delete();
            }
        }
    }

    private static long checkedSourceLength(File source, long limit) throws IOException {
        File absolute = source.getAbsoluteFile();
        File canonical = source.getCanonicalFile();
        if (!absolute.equals(canonical) || !source.isFile()) {
            throw new IOException("Artefato ausente, não regular ou com alias simbólico.");
        }
        long length = source.length();
        if (length <= 0 || length > limit) throw new IOException("Tamanho do artefato inválido ou acima do limite.");
        return length;
    }

    private static File snapshot(File source, File work, String name, Artifact artifact,
            long expectedBytes, long limit, long[] completed, long total, Listener listener) throws IOException {
        File output = new File(work, name);
        if (!output.createNewFile()) throw new IOException("Não foi possível reservar cópia privada do artefato.");
        if (!output.getCanonicalFile().equals(output.getAbsoluteFile())
                || !work.equals(output.getCanonicalFile().getParentFile())) {
            throw new IOException("Cópia privada escapou da pasta de operação.");
        }
        long copied = 0;
        byte[] buffer = new byte[COPY_BUFFER_BYTES];
        try (InputStream input = new FileInputStream(source);
             FileOutputStream sink = new FileOutputStream(output)) {
            for (;;) {
                throwIfInterrupted();
                int count = input.read(buffer, 0, buffer.length);
                if (count < 0) break;
                if (count == 0) {
                    int one = input.read();
                    if (one < 0) break;
                    if (copied >= limit) throw new IOException("Artefato excedeu o limite durante a cópia.");
                    sink.write(one);
                    copied++;
                } else {
                    if (count > limit - copied) throw new IOException("Artefato excedeu o limite durante a cópia.");
                    sink.write(buffer, 0, count);
                    copied += count;
                }
                completed[0] += count == 0 ? 1 : count;
                emitProgress(listener, new Progress(State.SNAPSHOTTING, artifact, completed[0], total));
            }
            sink.flush();
        }
        if (copied == 0 || copied != expectedBytes) {
            throw new IOException("O tamanho do artefato mudou durante a cópia privada.");
        }
        return output;
    }

    private static File requireTrustedRoot(File supplied) throws IOException {
        File absolute = supplied.getAbsoluteFile();
        File canonical = supplied.getCanonicalFile();
        if (!absolute.equals(canonical) || !canonical.isDirectory()) {
            throw new IOException("A raiz confiável deve existir como diretório privado sem links.");
        }
        return canonical;
    }

    private static File createPrivateChild(File root, String name) throws IOException {
        File child = new File(root, name);
        if (!child.mkdir()) throw new IOException("Não foi possível criar diretório isolado de operação.");
        if (!child.getCanonicalFile().equals(child.getAbsoluteFile())
                || !root.equals(child.getCanonicalFile().getParentFile())) {
            child.delete();
            throw new IOException("Diretório isolado de operação não permaneceu sob a raiz.");
        }
        return child;
    }

    private static boolean existsNoFollow(File file) throws IOException {
        File absolute = file.getAbsoluteFile();
        File canonical = file.getCanonicalFile();
        // Canonical/absolute disagreement also catches dangling symlink aliases on supported
        // filesystems; those must reserve the ID just like an existing file or directory.
        return !absolute.equals(canonical) || file.exists();
    }

    private static void requireOwnedStage(File root, File stage) throws IOException {
        if (stage == null || !isDirectOwnedChild(root, stage, STAGE_PREFIX)) {
            throw new IOException("Staging não pertence à raiz confiável desta transação.");
        }
    }

    private static boolean isDirectOwnedChild(File root, File child, String expectedNameOrPrefix) {
        try {
            File absoluteRoot = root.getAbsoluteFile();
            File absoluteChild = child.getAbsoluteFile();
            String name = absoluteChild.getName();
            boolean nameMatches = expectedNameOrPrefix.endsWith("-")
                    ? name.startsWith(expectedNameOrPrefix) : expectedNameOrPrefix.equals(name);
            return nameMatches && absoluteRoot.equals(absoluteChild.getParentFile())
                    && absoluteRoot.equals(root.getCanonicalFile())
                    && absoluteChild.getCanonicalFile().equals(absoluteChild);
        } catch (IOException ignored) { return false; }
    }

    private static void validateRuntimeTree(File stage, int javaMajor) throws IOException {
        File canonicalStage = stage.getCanonicalFile();
        if (!stage.getAbsoluteFile().equals(canonicalStage) || !canonicalStage.isDirectory()) {
            throw new IOException("Raiz extraída não é diretório regular.");
        }
        TreeBudget budget = new TreeBudget();
        validateTreeNode(canonicalStage, canonicalStage, budget);
        File release = new File(canonicalStage, "release");
        if (!regularNonEmptyChild(canonicalStage, release, 8192)) {
            throw new IOException("Runtime não contém arquivo release regular e limitado.");
        }
        String releaseText = readAscii(release, 8192);
        Matcher version = null;
        Matcher architecture = null;
        String[] lines = releaseText.split("\\n", -1);
        for (String line : lines) {
            Matcher candidate = JAVA_VERSION.matcher(line);
            if (candidate.matches()) {
                if (version != null) throw new IOException("release contém JAVA_VERSION duplicado.");
                version = candidate;
            }
            Matcher archCandidate = OS_ARCH_RELEASE.matcher(line);
            if (archCandidate.matches()) {
                if (architecture != null) throw new IOException("release contém OS_ARCH duplicado.");
                architecture = archCandidate;
            }
        }
        if (version == null || !version.group(1).matches("[0-9]+(?:\\.[0-9A-Za-z_-]+)*")
                || !version.group(1).startsWith(Integer.toString(javaMajor) + ".")
                        && !version.group(1).equals(Integer.toString(javaMajor))) {
            throw new IOException("Versão JAVA_VERSION do layout não corresponde ao Java solicitado.");
        }
        if (architecture == null || !"aarch64".equals(architecture.group(1))) {
            throw new IOException("release não declara OS_ARCH=\"aarch64\".");
        }
        File binJava = new File(canonicalStage, "bin/java");
        if (!regularNonEmptyChild(canonicalStage, binJava, MojoTarRuntimeStager.MAX_FILE_BYTES)) {
            throw new IOException("Runtime não contém bin/java regular e não vazio.");
        }
        File modules = new File(canonicalStage, "lib/modules");
        if (!regularNonEmptyChild(canonicalStage, modules, MojoTarRuntimeStager.MAX_FILE_BYTES)) {
            throw new IOException("Runtime não contém lib/modules regular e não vazio.");
        }
        File[] vmCandidates = new File[] {
            new File(canonicalStage, "lib/server/libjvm.so"),
            new File(canonicalStage, "lib/client/libjvm.so"),
            new File(canonicalStage, "lib/aarch64/server/libjvm.so"),
            new File(canonicalStage, "lib/aarch64/client/libjvm.so"),
            new File(canonicalStage, "lib/arm64-v8a/server/libjvm.so"),
            new File(canonicalStage, "lib/arm64-v8a/client/libjvm.so")
        };
        File selectedVm = null;
        for (File candidate : vmCandidates) {
            if (candidate.exists()) {
                if (!regularNonEmptyChild(canonicalStage, candidate, MojoTarRuntimeStager.MAX_FILE_BYTES)) {
                    throw new IOException("libjvm.so não é arquivo regular no layout Mojo esperado.");
                }
                selectedVm = candidate;
                break;
            }
        }
        if (selectedVm == null) throw new IOException("Runtime não contém libjvm.so no layout Mojo esperado.");
        if (!isAarch64Elf(binJava) || !isAarch64Elf(selectedVm)) {
            throw new IOException("bin/java e libjvm.so devem ser ELF64 little-endian AArch64.");
        }
        File jli = new File(canonicalStage, "lib/libjli.so");
        if (!regularNonEmptyChild(canonicalStage, jli, MojoTarRuntimeStager.MAX_FILE_BYTES)
                || !isAarch64Elf(jli)) {
            throw new IOException("lib/libjli.so ausente ou não é ELF64 AArch64.");
        }
    }

    private static void validateTreeNode(File root, File node, TreeBudget budget) throws IOException {
        if (++budget.entries > MojoTarRuntimeStager.MAX_ENTRIES + 1) {
            throw new IOException("Árvore extraída excede a quantidade máxima de entradas.");
        }
        File absolute = node.getAbsoluteFile();
        File canonical = node.getCanonicalFile();
        if (!absolute.equals(canonical) || (!absolute.equals(root) && !isInside(root, canonical))) {
            throw new IOException("Link simbólico ou escape detectado na árvore extraída.");
        }
        if (node.isDirectory()) {
            File[] children = node.listFiles();
            if (children == null) throw new IOException("Não foi possível verificar diretório extraído.");
            for (File child : children) validateTreeNode(root, child, budget);
        } else if (node.isFile()) {
            long length = node.length();
            if (length < 0 || length > MojoTarRuntimeStager.MAX_FILE_BYTES
                    || length > MojoTarRuntimeStager.MAX_EXPANDED_BYTES - budget.fileBytes) {
                throw new IOException("Árvore extraída excede o limite de bytes.");
            }
            budget.fileBytes += length;
        } else {
            throw new IOException("Árvore contém entrada que não é arquivo regular nem diretório.");
        }
    }

    private static boolean regularNonEmptyChild(File root, File file, long maxLength) throws IOException {
        File absolute = file.getAbsoluteFile();
        File canonical = file.getCanonicalFile();
        return absolute.equals(canonical) && !isSymbolicLinkNoFollow(file)
                && isInside(root, canonical) && file.isFile()
                && file.length() > 0 && file.length() <= maxLength;
    }

    /** Minimal ELF identity/header check only; this does not establish loadability. */
    private static boolean isAarch64Elf(File file) throws IOException {
        byte[] header = new byte[64];
        try (InputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < header.length) {
                int count = input.read(header, offset, header.length - offset);
                if (count < 0) return false;
                if (count == 0) {
                    int one = input.read();
                    if (one < 0) return false;
                    header[offset++] = (byte) one;
                } else offset += count;
            }
        }
        int type = (header[16] & 255) | ((header[17] & 255) << 8);
        int machine = (header[18] & 255) | ((header[19] & 255) << 8);
        return (header[0] & 255) == 0x7f && header[1] == 'E' && header[2] == 'L'
                && header[3] == 'F' && (header[4] & 255) == 2 && (header[5] & 255) == 1
                && (header[6] & 255) == 1 && (type == 2 || type == 3) && machine == 183
                && (header[20] & 255) == 1 && header[21] == 0 && header[22] == 0 && header[23] == 0
                && (header[52] & 255) == 64 && header[53] == 0;
    }

    private static boolean isSymbolicLinkNoFollow(File file) {
        try { return !file.getAbsoluteFile().equals(file.getCanonicalFile()); }
        catch (IOException ignored) { return true; }
    }

    private static boolean isInside(File root, File child) throws IOException {
        String rootPath = root.getCanonicalPath();
        String childPath = child.getCanonicalPath();
        return childPath.startsWith(rootPath + File.separator);
    }

    private static String readAscii(File file, int limit) throws IOException {
        long length = file.length();
        if (length < 1 || length > limit) throw new IOException("release fora do limite.");
        byte[] bytes = new byte[(int) length];
        try (InputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) throw new IOException("release truncado.");
                if (count == 0) {
                    int one = input.read();
                    if (one < 0) throw new IOException("release truncado.");
                    bytes[offset++] = (byte) one;
                } else offset += count;
            }
            if (input.read() != -1) throw new IOException("release cresceu durante a leitura.");
        }
        StringBuilder text = new StringBuilder(bytes.length);
        for (byte value : bytes) {
            int c = value & 255;
            if (c == 0 || c > 0x7f || c == '\r') throw new IOException("release não é ASCII LF.");
            text.append((char) c);
        }
        return text.toString();
    }

    private static void deleteOwnedStage(File root, File stage) {
        if (!isDirectOwnedChild(root, stage, STAGE_PREFIX)) return;
        deleteNoFollow(stage);
    }

    private static void deleteOwnedWork(File root, File work) {
        if (!isDirectOwnedChild(root, work, WORK_PREFIX)) return;
        deleteNoFollow(work);
    }

    private static void deleteNoFollow(File file) {
        try {
            File absolute = file.getAbsoluteFile();
            File canonical = file.getCanonicalFile();
            if (!absolute.equals(canonical)) {
                file.delete(); // Remove a link itself without traversing its target.
                return;
            }
            if (!file.exists()) return;
            if (file.isDirectory()) {
                File[] children = file.listFiles();
                if (children == null) return;
                for (File child : children) deleteNoFollow(child);
            }
            file.delete();
        } catch (IOException ignored) {
            // A leftover private work/stage tree is not committed or launchable.
        }
    }

    private static void throwIfInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("Instalação cancelada por interrupção; staging será revertido.");
        }
    }

    private static void emitState(Listener listener, State state) {
        if (listener == null) return;
        try { listener.onStateChanged(state); } catch (RuntimeException ignored) { }
    }

    private static void emitProgress(Listener listener, Progress progress) {
        if (listener == null) return;
        try { listener.onProgress(progress); } catch (RuntimeException ignored) { }
    }

    private static void fail(Listener listener) { emitState(listener, State.FAILED); }

    interface TestVerifier {
        Outcome verify(int javaMajor, File manifest, File certificate, File universal, File arm64)
                throws IOException;
    }

    private interface Verifier {
        Outcome verify(int javaMajor, File manifest, File certificate, File universal, File arm64)
                throws IOException;
    }

    static final class Outcome {
        final String universalSha256;
        final String arm64Sha256;
        final boolean pinned;
        Outcome(String universalSha256, String arm64Sha256, boolean pinned) {
            this.universalSha256 = universalSha256;
            this.arm64Sha256 = arm64Sha256;
            this.pinned = pinned;
        }
    }

    private static final class TreeBudget { int entries; long fileBytes; }
}
