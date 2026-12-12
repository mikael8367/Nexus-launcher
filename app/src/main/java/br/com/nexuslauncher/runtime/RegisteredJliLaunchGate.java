package br.com.nexuslauncher.runtime;

import br.com.nexuslauncher.game.runtime.RegisteredRuntimeLibraryPreflight;
import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifestPreflight;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Host-testable, fail-closed gate from a registered runtime to the isolated JLI service. */
final class RegisteredJliLaunchGate {
    private static final Pattern SHA256 = Pattern.compile("(?i)[0-9a-f]{64}");

    private RegisteredJliLaunchGate() { }

    /**
     * Legacy callers without a manifest are deliberately denied. This preserves source
     * compatibility while preventing a caller from silently skipping the independent inventory
     * check. A missing manifest rejects the request without revoking registry authorization.
     */
    static LaunchSpec prepare(RuntimeRegistry registry, String runtimeId, int requiredJavaMajor,
            String trustedLibJliSha256, String[] argv) throws IOException {
        return prepare(registry, runtimeId, requiredJavaMajor, trustedLibJliSha256, argv, null);
    }

    /**
     * Prepares a JLI handoff only after both independent checks pass: the caller-supplied manifest
     * matches the registered tree, and the separately trusted libjli digest matches the selected
     * library. The manifest is an inventory, never an authority for origin or execution.
     */
    static LaunchSpec prepare(RuntimeRegistry registry, String runtimeId, int requiredJavaMajor,
            String trustedLibJliSha256, String[] argv, RuntimeDependencyManifest manifest) throws IOException {
        if (registry == null) throw new IOException("Registro de runtimes ausente.");
        if (runtimeId == null || runtimeId.length() == 0
                || (requiredJavaMajor != 8 && requiredJavaMajor != 17 && requiredJavaMajor != 21 && requiredJavaMajor != 25)) {
            throw new IOException("Runtime ou versão Java solicitada inválida.");
        }
        if (!SHA256.matcher(trustedLibJliSha256 == null ? "" : trustedLibJliSha256).matches()) {
            throw new IOException("É obrigatório fornecer o SHA-256 confiável do próprio libjli.so.");
        }
        // Snapshot before validation: callers may retain and mutate their argv array while the
        // potentially long filesystem preflight/hash is running.
        String[] arguments = argv == null ? null : argv.clone();
        validateArguments(arguments);
        if (manifest == null) throw new IOException("Manifesto de dependências ausente.");

        RuntimeDependencyManifestPreflight.RegisteredReport manifestCheck =
                RuntimeDependencyManifestPreflight.inspectRegistered(registry, runtimeId,
                        requiredJavaMajor, manifest);
        if (!manifestCheck.manifestMatched || manifestCheck.registeredEntry == null
                || manifestCheck.manifestReport == null) {
            String detail = manifestCheck.problem == null ? "manifesto não validado" : manifestCheck.problem;
            throw new IOException("Pré-voo do manifesto falhou: " + detail);
        }
        // Matching hashes/inventory does not attest who supplied the manifest. Keep the registry's
        // in-process verified-install trust and the separately provisioned libjli digest mandatory.
        if (!runtimeId.equals(manifestCheck.registeredEntry.id)
                || manifestCheck.registeredEntry.javaMajor != requiredJavaMajor
                || !runtimeId.equals(manifestCheck.manifestReport.runtimeId)
                || manifestCheck.manifestReport.javaMajor != requiredJavaMajor) {
            // inspectRegistered owns revocation within the registry package. This redundant
            // boundary check still denies the handoff if an inconsistent report ever appears.
            throw new IOException("O manifesto validado pertence a outro runtime.");
        }

        RegisteredRuntimeLibraryPreflight.Report report =
                RegisteredRuntimeLibraryPreflight.inspect(registry, runtimeId, requiredJavaMajor);
        if (!report.artifactsValidated || report.libjli == null || report.libjvm == null) {
            String detail = report.problems.isEmpty() ? "artefatos não validados" : report.problems.get(0);
            throw new IOException("Pré-voo estático do runtime falhou: " + detail);
        }
        if (report.javaMajor != requiredJavaMajor || !runtimeId.equals(report.runtimeId)) {
            throw new IOException("O pré-voo retornou um runtime diferente do solicitado.");
        }

        RuntimeRegistry.Entry entry = registry.select(runtimeId, requiredJavaMajor);
        File home = entry.javaHome.getCanonicalFile();
        File jli = report.libjli.getCanonicalFile();
        File jvm = report.libjvm.getCanonicalFile();
        if (!isInside(home, jli) || !"libjli.so".equals(jli.getName())
                || !isInside(home, jvm) || !"libjvm.so".equals(jvm.getName())) {
            throw new IOException("O pré-voo retornou bibliotecas fora do JAVA_HOME selecionado.");
        }

        File javaPath = new File(home, "bin/java").getAbsoluteFile();
        File java = javaPath.getCanonicalFile();
        if (!javaPath.equals(java) || !java.isFile() || !java.canExecute()
                || !java.getPath().equals(arguments[0])) {
            throw new IOException("argv[0] precisa apontar para bin/java regular do runtime selecionado.");
        }

        String expected = trustedLibJliSha256.toLowerCase(Locale.US);
        if (sameDigest(expected, report.sourceArchiveSha256)) {
            throw new IOException("O digest informado corresponde ao arquivo de origem, não a um atestado separado de libjli.so.");
        }
        String actual = sha256(jli);
        if (!constantTimeEquals(actual, expected)) {
            throw new IOException("O SHA-256 informado não corresponde ao libjli.so selecionado pelo pré-voo.");
        }
        String libJvmDigest = sha256(jvm);
        if (sameDigest(libJvmDigest, report.sourceArchiveSha256)) {
            throw new IOException("O digest informado para libjvm não pode ser o digest do pacote de origem.");
        }

        // The preflight checks the registry fingerprint around its ELF inspection. Re-select after
        // hashing too, so changes during this gate fail before binding the native service.
        RuntimeRegistry.Entry after = registry.select(runtimeId, requiredJavaMajor);
        if (!home.equals(after.javaHome.getCanonicalFile())
                || !sameDigest(entry.sourceArchiveSha256, after.sourceArchiveSha256)) {
            throw new IOException("Runtime mudou durante a validação para JLI; solicitação recusada.");
        }
        return new LaunchSpec(home, jli, expected, jvm, libJvmDigest, arguments);
    }

    static void validateArguments(String[] argv) throws IOException {
        if (argv == null || argv.length == 0 || argv.length > 256 || argv[0] == null
                || argv[0].length() == 0) {
            throw new IOException("A lista de argumentos JLI é inválida.");
        }
        long totalBytes = 0;
        for (String argument : argv) {
            long argumentBytes = utf8PayloadBytes(argument);
            if (argumentBytes > 65536L - totalBytes) {
                throw new IOException("Os argumentos JLI excedem o limite permitido.");
            }
            totalBytes += argumentBytes;
        }
    }

    private static long utf8PayloadBytes(String value) throws IOException {
        if (value == null) throw invalidArgument();
        long bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char unit = value.charAt(i);
            if (unit == '\u0000') throw invalidArgument();
            if (unit >= '\ud800' && unit <= '\udbff') {
                if (i + 1 >= value.length()) throw invalidArgument();
                char low = value.charAt(++i);
                if (low < '\udc00' || low > '\udfff') throw invalidArgument();
                bytes += 4;
            } else if (unit >= '\udc00' && unit <= '\udfff') {
                throw invalidArgument();
            } else if (unit <= 0x7f) {
                bytes++;
            } else if (unit <= 0x7ff) {
                bytes += 2;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    private static IOException invalidArgument() {
        return new IOException("A lista de argumentos JLI contém um valor inválido.");
    }

    private static String sha256(File file) throws IOException {
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 indisponível."); }
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[32768];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        } finally { input.close(); }
        byte[] bytes = digest.digest();
        char[] hex = "0123456789abcdef".toCharArray();
        char[] output = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 255;
            output[i * 2] = hex[value >>> 4];
            output[i * 2 + 1] = hex[value & 15];
        }
        return new String(output);
    }

    private static boolean constantTimeEquals(String left, String right) {
        int difference = left.length() ^ right.length();
        for (int i = 0; i < left.length(); i++) difference |= left.charAt(i) ^ right.charAt(i);
        return difference == 0;
    }

    private static boolean sameDigest(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private static boolean isInside(File root, File child) {
        String rootPath = root.getPath();
        String childPath = child.getPath();
        return childPath.startsWith(rootPath.endsWith(File.separator)
                ? rootPath : rootPath + File.separator);
    }

    static final class LaunchSpec {
        final File home;
        final File libJli;
        final String digest;
        final File libJvm;
        final String libJvmDigest;
        final String[] argv;

        LaunchSpec(File home, File libJli, String digest, File libJvm,
                String libJvmDigest, String[] argv) {
            this.home = home;
            this.libJli = libJli;
            this.digest = digest;
            this.libJvm = libJvm;
            this.libJvmDigest = libJvmDigest;
            this.argv = argv;
        }
    }
}
