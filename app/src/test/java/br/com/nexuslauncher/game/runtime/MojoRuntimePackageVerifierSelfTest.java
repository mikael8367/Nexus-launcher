package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;

/** Host-only checks on package bytes; never extracts, installs, loads or executes runtime content. */
public final class MojoRuntimePackageVerifierSelfTest {
    private static int passed;
    private static final String ALTERNATE_CERTIFICATE_BASE64 =
            "MIIDOzCCAiOgAwIBAgIUesb0B2NhZLGTHbZsTrxRbe306d0wDQYJKoZIhvcNAQELBQAwLTErMCkG" +
            "A1UEAwwiTW9qbyB2ZXJpZmllciBzZWxmLXRlc3Qgc3Vic3RpdHV0ZTAeFw0yNjEyMDEwMTI5MzBa" +
            "Fw0yNjEyMzEwMTI5MzBaMC0xKzApBgNVBAMMIk1vam8gdmVyaWZpZXIgc2VsZi10ZXN0IHN1YnN0" +
            "aXR1dGUwggEiMA0GCSqGSIb3DQEBAQUAA4IBDwAwggEKAoIBAQDkP6WWaPw2smd874NXPGnNPq1V" +
            "20GDXK0rdMTKwUoym+t5T5G2/PT8skf22h/0LweaGSD2ZarBIsKBWou5co0T3jwNq+gpgSWnB+rK" +
            "L5vmdj4xIJUvHc5Lf1AHVSpySP28UGVJP024R/jGu6sgMSEd+CQNLca8Yl0avMekV+9FWVZ8ZYYd" +
            "x5d4Q91yT6XGXmv+Asj5wz26ZQ2eRb7faq+R0pniXoAGdvQ3SsOc/zwkSs2UNDdAwZkp+6gjhhHb" +
            "JgNstYnspVe8z+pVbn/sM6NXWZRmYcHzfX6N+cwq0YaM8hSH+dimbAUdkvZI8ZzIB4XF7So3DQtz" +
            "9LklNGaF3m1jAgMBAAGjUzBRMB0GA1UdDgQWBBRrhw3lBNfx2qilaSCzIRd/QKTUWDAfBgNVHSME" +
            "GDAWgBRrhw3lBNfx2qilaSCzIRd/QKTUWDAPBgNVHRMBAf8EBTADAQH/MA0GCSqGSIb3DQEBCwUA" +
            "A4IBAQBQ1zcGJBFUPZB47gpC2C+Qd7SDBlQClGHAEZtxkGLuS5WLFpDmkAZLCm/dL+1VFbj3VjlL" +
            "CwNnAfaOGi48DSR8fAr8sGvGrzHfhjdsFT9bvEc5B7sHVDvTvQCx76Sc/zIudoHH3woo1kX2Edzw" +
            "4LWsSnwQTD53OEQAhEPgMbV2oH5mk1aATVg+O6pKIHxEvrbfayvcHp+XgOr+oJ+0IP1FHRU9Pu0i" +
            "ywDDY6cS9wFeCU6Bg9QM09FlW5MYJ6/VnPzJl2SVN8ZnRV0cVrMXbDJxqF0HxLArDGkwxqzhgqY4" +
            "H6+hdu8qE0iRCqQlO8yDNAFwpv/zdgG6IShmMiridz6J";

    public static void main(String[] args) throws Exception {
        File root = findProjectRoot(args.length == 0 ? new File(System.getProperty("user.dir"))
                : new File(args[0]));
        File runtimes = new File(root, "third_party/mojolauncher-runtimes");
        check(runtimes.isDirectory(), "repository runtime fixtures found");
        testValidPackages(runtimes, 17);
        testValidPackages(runtimes, 21);
        testSignatureTampering(runtimes);
        testCertificateSubstitution(runtimes);
        testHashMismatch(runtimes);
        testVersionsNamesAndDuplicates(runtimes);
        testInputBounds(runtimes);
        System.out.println("MojoRuntimePackageVerifierSelfTest: " + passed + " checks passed.");
    }

    private static void testValidPackages(File runtimes, int major) throws Exception {
        File dir = new File(runtimes, "java" + major);
        MojoRuntimePackageVerifier.Verification result = verify(dir, new File(runtimes, "cert.pem"),
                new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        check(result.verified && !result.installable && result.javaMajor == major,
                "Java " + major + " pair verifies and remains non-installable");
        check(result.universalSha256.length() == 64 && result.arm64Sha256.length() == 64,
                "Java " + major + " returns both pinned hashes");
    }

    private static void testSignatureTampering(File runtimes) throws Exception {
        File dir = new File(runtimes, "java17");
        byte[] version = read(new File(dir, "version"));
        int signatureStart = indexOf(version, (byte) ':') + 1;
        check(signatureStart > 0 && signatureStart < version.length, "version signature fixture located");
        version[signatureStart] = version[signatureStart] == 'A' ? (byte) 'B' : (byte) 'A';
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, version, read(new File(runtimes, "cert.pem")),
                    new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "altered RSA signature rejected");
    }

    private static void testCertificateSubstitution(File runtimes) throws Exception {
        File dir = new File(runtimes, "java17");
        StringBuilder pem = new StringBuilder("-----BEGIN CERTIFICATE-----\n");
        for (int i = 0; i < ALTERNATE_CERTIFICATE_BASE64.length(); i += 64) {
            pem.append(ALTERNATE_CERTIFICATE_BASE64, i,
                    Math.min(i + 64, ALTERNATE_CERTIFICATE_BASE64.length())).append('\n');
        }
        pem.append("-----END CERTIFICATE-----\n");
        final byte[] alternateCertificate = pem.toString().getBytes("US-ASCII");
        expectFailureContaining(new Action() { @Override public void run() throws Exception {
            verify(17, read(new File(dir, "version")), alternateCertificate,
                    new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "certificado", "valid substituted X.509 certificate rejected by the pinned fingerprint");
    }

    private static void testHashMismatch(File runtimes) throws Exception {
        final File dir = new File(runtimes, "java17");
        final byte[] version = read(new File(dir, "version"));
        final byte[] cert = read(new File(runtimes, "cert.pem"));
        expectFailureContaining(new Action() { @Override public void run() throws Exception {
            InputStream original = new FileInputStream(new File(dir, "universal.tar.xz"));
            try {
                int first = original.read();
                if (first < 0) throw new IOException("fixture unexpectedly empty");
                InputStream altered = new java.io.SequenceInputStream(
                        new ByteArrayInputStream(new byte[] {(byte) (first ^ 1)}), original);
                try {
                    MojoRuntimePackageVerifier.verify(17, new ByteArrayInputStream(version),
                            new ByteArrayInputStream(cert), altered,
                            new FileInputStream(new File(dir, "bin-arm64.tar.xz")));
                } finally { altered.close(); }
            } finally { original.close(); }
        }}, "SHA-256", "one-byte package hash tamper rejected before signature");
    }

    private static void testVersionsNamesAndDuplicates(File runtimes) throws Exception {
        File dir = new File(runtimes, "java17");
        final byte[] version = read(new File(dir, "version"));
        final byte[] cert = read(new File(runtimes, "cert.pem"));
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(8, version, cert, new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "Java 8 not accepted");
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(18, version, cert, new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "unknown Java version not accepted");

        final byte[] wrongName = replace(version, "universal.tar.xz", "universal.bad.xz");
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, wrongName, cert, new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "unexpected package name rejected");
        final byte[] duplicate = replace(version, "bin-x86.tar.xz", "universal.tar.xz");
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, duplicate, cert, new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "duplicate manifest entry rejected");
        final byte[] otherSignature = Arrays.copyOf(version, version.length);
        int nextLine = indexOf(otherSignature, (byte) '\n') + 1;
        int nextColon = nextLine;
        while (nextColon < otherSignature.length && otherSignature[nextColon] != ':') nextColon++;
        if (nextColon + 1 >= otherSignature.length) throw new IOException("invalid test fixture");
        otherSignature[nextColon + 1] = otherSignature[nextColon + 1] == 'A' ? (byte) 'B' : (byte) 'A';
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, otherSignature, cert, new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "unselected signature modification rejected by manifest pin");
        final byte[] wrongOrder = swapFirstTwoLines(version);
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, wrongOrder, cert, new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "reordered package names rejected");
        final byte[] missingFinalLf = Arrays.copyOf(version, version.length - 1);
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, missingFinalLf, cert,
                    new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "modified original manifest line ending rejected");
        final byte[] extra = append(version, "unknown.tar.xz:" + Base64.getEncoder().encodeToString(new byte[512]) + "\n");
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, extra, cert, new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "extra manifest entry rejected");

        final byte[] otherMajorManifest = read(new File(runtimes, "java21/version"));
        expectFailureContaining(new Action() { @Override public void run() throws Exception {
            verify(17, otherMajorManifest, cert,
                    new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "SHA-256", "Java 21 manifest cannot authenticate Java 17 artifacts");
    }

    private static void testInputBounds(File runtimes) throws Exception {
        final File dir = new File(runtimes, "java17");
        final byte[] cert = read(new File(runtimes, "cert.pem"));
        final byte[] version = read(new File(dir, "version"));
        final byte[] oversizedManifest = new byte[MojoRuntimePackageVerifier.MAX_VERSION_BYTES + 1];
        expectFailure(new Action() { @Override public void run() throws Exception {
            verify(17, oversizedManifest, cert,
                    new File(dir, "universal.tar.xz"), new File(dir, "bin-arm64.tar.xz"));
        }}, "oversized version manifest rejected");
        expectFailure(new Action() { @Override public void run() throws Exception {
            MojoRuntimePackageVerifier.verify(17, new ByteArrayInputStream(version),
                    new ByteArrayInputStream(new byte[MojoRuntimePackageVerifier.MAX_CERTIFICATE_BYTES + 1]),
                    new FileInputStream(new File(dir, "universal.tar.xz")),
                    new FileInputStream(new File(dir, "bin-arm64.tar.xz")));
        }}, "oversized certificate rejected");
        expectFailureContaining(new Action() { @Override public void run() throws Exception {
            InputStream tooLarge = new RepeatingInputStream(MojoRuntimePackageVerifier.MAX_UNIVERSAL_BYTES + 1);
            MojoRuntimePackageVerifier.verify(17, new ByteArrayInputStream(version),
                    new ByteArrayInputStream(cert), tooLarge,
                    new FileInputStream(new File(dir, "bin-arm64.tar.xz")));
        }}, "limite", "oversized archive stream rejected");
    }

    private static MojoRuntimePackageVerifier.Verification verify(File dir, File cert,
            File universal, File arm64) throws Exception {
        InputStream versionStream = new FileInputStream(new File(dir, "version"));
        InputStream certStream = new FileInputStream(cert);
        InputStream universalStream = new FileInputStream(universal);
        InputStream arm64Stream = new FileInputStream(arm64);
        try {
            int major = dir.getName().equals("java17") ? 17 : 21;
            return MojoRuntimePackageVerifier.verify(major, versionStream, certStream,
                    universalStream, arm64Stream);
        } finally {
            versionStream.close(); certStream.close(); universalStream.close(); arm64Stream.close();
        }
    }

    private static void verify(int major, byte[] version, byte[] cert, File universal, File arm64)
            throws Exception {
        InputStream universalStream = new FileInputStream(universal);
        InputStream arm64Stream = new FileInputStream(arm64);
        try {
            MojoRuntimePackageVerifier.verify(major, new ByteArrayInputStream(version),
                    new ByteArrayInputStream(cert), universalStream, arm64Stream);
        } finally { universalStream.close(); arm64Stream.close(); }
    }

    private static byte[] read(File file) throws IOException { return Files.readAllBytes(file.toPath()); }

    private static File findProjectRoot(File candidate) throws IOException {
        File cursor = candidate.getCanonicalFile();
        while (cursor != null) {
            if (new File(cursor, "third_party/mojolauncher-runtimes/java17/version").isFile()) return cursor;
            cursor = cursor.getParentFile();
        }
        throw new IOException("Cannot find third_party/mojolauncher-runtimes from " + candidate);
    }

    private static int indexOf(byte[] data, byte value) {
        for (int i = 0; i < data.length; i++) if (data[i] == value) return i;
        return -1;
    }

    private static int indexOf(byte[] data, byte[] needle) {
        outer: for (int i = 0; i <= data.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (data[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static byte[] replace(byte[] input, String before, String after) throws Exception {
        String text = new String(input, "US-ASCII");
        return text.replaceFirst(before, after).getBytes("US-ASCII");
    }

    private static byte[] append(byte[] input, String suffix) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(input.length + suffix.length());
        out.write(input);
        out.write(suffix.getBytes("US-ASCII"));
        return out.toByteArray();
    }

    private static byte[] swapFirstTwoLines(byte[] input) throws Exception {
        String text = new String(input, "US-ASCII");
        int first = text.indexOf('\n');
        int second = text.indexOf('\n', first + 1);
        String line1 = text.substring(0, first);
        String line2 = text.substring(first + 1, second);
        return (line2 + "\n" + line1 + text.substring(second)).getBytes("US-ASCII");
    }

    private static void expectFailure(Action action, String message) throws Exception {
        try { action.run(); }
        catch (IOException expected) { passed++; return; }
        throw new AssertionError(message);
    }

    private static void expectFailureContaining(Action action, String fragment, String message)
            throws Exception {
        try { action.run(); }
        catch (IOException expected) {
            if (expected.getMessage() != null && expected.getMessage().toLowerCase().contains(fragment.toLowerCase())) {
                passed++;
                return;
            }
            throw new AssertionError(message + ": unexpected error " + expected.getMessage(), expected);
        }
        throw new AssertionError(message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }

    private interface Action { void run() throws Exception; }

    private static final class RepeatingInputStream extends InputStream {
        private long remaining;
        RepeatingInputStream(long count) { remaining = count; }
        @Override public int read() {
            if (remaining <= 0) return -1;
            remaining--;
            return 0;
        }
        @Override public int read(byte[] buffer, int offset, int length) {
            if (remaining <= 0) return -1;
            int count = (int) Math.min((long) length, remaining);
            Arrays.fill(buffer, offset, offset + count, (byte) 0);
            remaining -= count;
            return count;
        }
    }
}
