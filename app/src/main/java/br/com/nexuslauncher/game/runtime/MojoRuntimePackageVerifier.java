package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Read-only verifier for the published MojoLauncher Java 17/21/25 ARM64 archives. The caller supplies
 * the original upstream {@code version} manifest and the signer certificate from a source
 * independent of the package download. No archive is opened, extracted, installed or executed.
 *
 * <p>The certificate DER and public-key SPKI fingerprints are pinned independently. Only the
 * fixed Java 17/21 package names and SHA-256 digests below are accepted; signatures are checked
 * over archive bytes using SHA256withRSA. The pinned fingerprint, not a device clock or a
 * certificate bundled with a package, is the trust anchor.</p>
 */
public final class MojoRuntimePackageVerifier {
    public static final int MAX_VERSION_BYTES = 8192;
    public static final int MAX_CERTIFICATE_BYTES = 16384;
    public static final long MAX_UNIVERSAL_BYTES = 32L * 1024L * 1024L;
    public static final long MAX_ARM64_BYTES = 8L * 1024L * 1024L;
    private static final int STREAM_BUFFER_BYTES = 8192;

    /** SHA-256 of the X.509 DER certificate in third_party/mojolauncher-runtimes/cert.pem. */
    public static final String PINNED_CERTIFICATE_SHA256 =
            "1898586e410b91ff6697d344eb371ece02c556df2c8b4a8713f66affc0ec6f1b";
    /** SHA-256 of X.509 SubjectPublicKeyInfo DER confirmed from that certificate. */
    public static final String PINNED_PUBLIC_KEY_SHA256 =
            "c376fb3a63dafecc24dbed737a2ab7457a5f81cf1d158798b55c0f2b824babfd";

    // Original upstream manifest order. Java 25 omits the x86 entry in its pinned release.
    private static final String[] VERSION_NAMES_JAVA17_21 = {
        "universal.tar.xz", "bin-x86.tar.xz", "bin-arm64.tar.xz",
        "bin-x86_64.tar.xz", "bin-arm.tar.xz"
    };
    private static final String[] VERSION_NAMES_JAVA25 = {
        "universal.tar.xz", "bin-arm64.tar.xz", "bin-x86_64.tar.xz", "bin-arm.tar.xz"
    };
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]+={0,2}");
    private static final String JAVA17_UNIVERSAL_SHA256 =
            "cc8ba5f996581bfd3d5e0fc9c5d59c137aaf4238bb6b2426652c07d1fe373099";
    private static final String JAVA17_ARM64_SHA256 =
            "26aec7aabfc7e3eefea00b9c5c843fc477630adfb3bfd975d620ba1c9b315b47";
    private static final String JAVA21_UNIVERSAL_SHA256 =
            "d7f40c5baaca5c10e3554c18086e4fe5050f26076218e64fa622bca3aa00351a";
    private static final String JAVA21_ARM64_SHA256 =
            "9f69d81b9aad0eb954351207a57c87c6f2634d235935cb44ae0434692035c658";

    private static final String JAVA17_VERSION_SHA256 =
            "6afaa5812aaf902f0a044df44fcd9a4dc6d6d38a3c81ec7edc1f0738b3b35148";
    private static final String JAVA21_VERSION_SHA256 =
            "2270c4dc5771ab0dcf2aea4bd3db90b6d10f026fbe040d8d00afb7f0cba767d9";
    private static final String JAVA25_UNIVERSAL_SHA256 =
            "b499d888d76a9c5d8fa16dad6515db3b3a706446c79d3bad5981f84cf09f3fab";
    private static final String JAVA25_ARM64_SHA256 =
            "d72f8a4a6d48b170ee26638aa3c31970518cbc2af809df1eed024c5882fb7e09";
    private static final String JAVA25_VERSION_SHA256 =
            "43a93bebe9f9e9edd7c12cd7650deabdbc002e5bf63d65eaa56e95d0b4fe0df3";

    private MojoRuntimePackageVerifier() { }

    /**
     * Verify one Java 17 or Java 21 pair. Streams are caller-owned and are not closed. Every input
     * is bounded and consumed incrementally; invoke this method on a worker thread.
     *
     * @param javaMajor exactly 17 or 21
     * @param originalVersionManifest original upstream {@code version} file bytes
     * @param independentCertificateInput signer PEM/DER obtained independently of package files
     * @param universalInput bytes for the exact {@code universal.tar.xz} entry
     * @param arm64Input bytes for the exact {@code bin-arm64.tar.xz} entry
     */
    public static Verification verify(int javaMajor, InputStream originalVersionManifest,
            InputStream independentCertificateInput, InputStream universalInput,
            InputStream arm64Input) throws IOException {
        if (javaMajor != 17 && javaMajor != 21 && javaMajor != 25) {
            throw invalid("Somente as versões exatas Java 17, 21 e 25 são aceitas.");
        }
        if (originalVersionManifest == null || independentCertificateInput == null
                || universalInput == null || arm64Input == null) {
            throw invalid("Manifesto, certificado e os dois pacotes são obrigatórios.");
        }

        byte[] manifestBytes = readBounded(originalVersionManifest, MAX_VERSION_BYTES,
                "Manifesto version excede o limite.");
        String expectedManifest = javaMajor == 17 ? JAVA17_VERSION_SHA256
                : javaMajor == 21 ? JAVA21_VERSION_SHA256 : JAVA25_VERSION_SHA256;
        if (!expectedManifest.equals(hex(sha256(manifestBytes))))
            throw invalid("SHA-256 do manifesto não corresponde à versão fixada.");
        List<VersionEntry> entries = parseOriginalVersion(manifestBytes, javaMajor);
        byte[] certificateBytes = readBounded(independentCertificateInput, MAX_CERTIFICATE_BYTES,
                "Certificado excede o limite.");
        PublicKey key = readPinnedPublicKey(certificateBytes);

        String universalExpected = javaMajor == 17 ? JAVA17_UNIVERSAL_SHA256
                : javaMajor == 21 ? JAVA21_UNIVERSAL_SHA256 : JAVA25_UNIVERSAL_SHA256;
        String arm64Expected = javaMajor == 17 ? JAVA17_ARM64_SHA256
                : javaMajor == 21 ? JAVA21_ARM64_SHA256 : JAVA25_ARM64_SHA256;
        VersionEntry universal = entryNamed(entries, "universal.tar.xz");
        VersionEntry arm64 = entryNamed(entries, "bin-arm64.tar.xz");

        verifyPackage(universalInput, MAX_UNIVERSAL_BYTES, universal.signature, key,
                universalExpected, "universal.tar.xz");
        verifyPackage(arm64Input, MAX_ARM64_BYTES, arm64.signature, key,
                arm64Expected, "bin-arm64.tar.xz");
        return new Verification(javaMajor, universalExpected, arm64Expected);
    }

    private static List<VersionEntry> parseOriginalVersion(byte[] bytes, int javaMajor) throws IOException {
        if (bytes.length == 0) throw invalid("Manifesto version vazio.");
        String[] expectedNames = javaMajor == 25 ? VERSION_NAMES_JAVA25 : VERSION_NAMES_JAVA17_21;
        String text = ascii(bytes, "Manifesto version deve ser ASCII.");
        if (!text.endsWith("\n")) throw invalid("Manifesto version original deve terminar com LF.");
        if (text.indexOf('\r') >= 0) throw invalid("Manifesto version não pode usar CR/CRLF.");
        String[] lines = text.split("\n", -1);
        int count = lines.length;
        if (count > 0 && lines[count - 1].length() == 0) count--;
        if (count != expectedNames.length) {
            throw invalid("Manifesto version não contém a lista original de pacotes da versão fixada.");
        }
        List<VersionEntry> parsed = new ArrayList<VersionEntry>(count);
        for (int i = 0; i < count; i++) {
            String line = lines[i];
            int colon = line.indexOf(':');
            if (colon <= 0 || colon != line.lastIndexOf(':')) {
                throw invalid("Linha de assinatura inválida no manifesto version.");
            }
            String name = line.substring(0, colon);
            if (!expectedNames[i].equals(name)) {
                throw invalid("Nome, ordem ou versão de pacote não corresponde ao upstream fixado.");
            }
            String encoded = line.substring(colon + 1);
            if (!BASE64.matcher(encoded).matches() || encoded.length() > 2048) {
                throw invalid("Assinatura Base64 ausente ou inválida no manifesto version.");
            }
            final byte[] signature = decodeBase64(encoded);
            if (signature.length != 512 || encoded.length() != 684) {
                throw invalid("Tamanho ou codificação da assinatura upstream inválidos.");
            }
            parsed.add(new VersionEntry(name, signature));
        }
        return parsed;
    }

    private static PublicKey readPinnedPublicKey(byte[] encodedCertificate) throws IOException {
        final X509Certificate certificate;
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            Collection certificates = factory.generateCertificates(new ByteArrayInputStream(encodedCertificate));
            if (certificates == null || certificates.size() != 1) {
                throw invalid("É obrigatório fornecer exatamente um certificado X.509.");
            }
            Object only = certificates.iterator().next();
            if (!(only instanceof X509Certificate)) throw invalid("Certificado X.509 inválido.");
            certificate = (X509Certificate) only;
            byte[] der = certificate.getEncoded();
            byte[] suppliedDer = decodeSingleCertificate(encodedCertificate, der);
            if (!MessageDigest.isEqual(der, suppliedDer)) {
                throw invalid("Dados excedentes ou múltiplos certificados não são aceitos.");
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw invalid("Não foi possível interpretar o certificado X.509.");
        }

        final byte[] der;
        try {
            der = certificate.getEncoded();
        } catch (Exception e) {
            throw invalid("Não foi possível obter o certificado DER.");
        }
        if (!PINNED_CERTIFICATE_SHA256.equals(hex(sha256(der)))) {
            throw invalid("SHA-256 do certificado não corresponde ao certificado fixado.");
        }
        PublicKey key = certificate.getPublicKey();
        if (!(key instanceof RSAPublicKey)) throw invalid("A chave fixada não é RSA.");
        RSAPublicKey rsa = (RSAPublicKey) key;
        if (rsa.getModulus() == null || rsa.getModulus().bitLength() != 4096) {
            throw invalid("Tamanho da chave RSA do certificado não corresponde ao fixado.");
        }
        if (!PINNED_PUBLIC_KEY_SHA256.equals(hex(sha256(key.getEncoded())))
                || !"RSA".equalsIgnoreCase(key.getAlgorithm())) {
            throw invalid("SHA-256 da chave pública não corresponde à chave fixada.");
        }
        return key;
    }

    /** Reject trailing data, additional PEM blocks and non-canonical data around the one cert. */
    private static byte[] decodeSingleCertificate(byte[] input, byte[] der) throws IOException {
        if (MessageDigest.isEqual(input, der)) return der;
        String pem = ascii(input, "Certificado deve ser PEM/DER ASCII.");
        String begin = "-----BEGIN CERTIFICATE-----";
        String end = "-----END CERTIFICATE-----";
        int start = pem.indexOf(begin);
        int finish = pem.indexOf(end);
        if (start < 0 || finish < start || pem.indexOf(begin, start + begin.length()) >= 0
                || pem.indexOf(end, finish + end.length()) >= 0) {
            throw invalid("PEM deve conter um único certificado X.509.");
        }
        String body = pem.substring(start + begin.length(), finish);
        if (!whitespaceOnly(pem.substring(0, start))
                || !whitespaceOnly(pem.substring(finish + end.length()))) {
            throw invalid("Conteúdo excedente ao redor do certificado PEM.");
        }
        StringBuilder base64 = new StringBuilder(body.length());
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') continue;
            if (!(c >= 'A' && c <= 'Z') && !(c >= 'a' && c <= 'z')
                    && !(c >= '0' && c <= '9') && c != '+' && c != '/' && c != '=') {
                throw invalid("Caracteres inválidos no PEM do certificado.");
            }
            base64.append(c);
        }
        byte[] decoded = decodeBase64(base64.toString());
        if (!MessageDigest.isEqual(decoded, der)) throw invalid("PEM não corresponde ao certificado analisado.");
        return decoded;
    }

    /** Strict canonical RFC 4648 Base64 decoder, implemented for Android API 23 compatibility. */
    private static byte[] decodeBase64(String text) throws IOException {
        int length = text.length();
        if (length == 0 || (length & 3) != 0) throw invalid("Comprimento Base64 inválido.");
        int padding = text.charAt(length - 1) == '=' ? 1 : 0;
        if (length > 1 && text.charAt(length - 2) == '=') padding++;
        byte[] decoded = new byte[(length / 4) * 3 - padding];
        int out = 0;
        for (int i = 0; i < length; i += 4) {
            int a = base64Value(text.charAt(i));
            int b = base64Value(text.charAt(i + 1));
            char cChar = text.charAt(i + 2);
            char dChar = text.charAt(i + 3);
            boolean last = i + 4 == length;
            if (a < 0 || b < 0) throw invalid("Base64 inválido.");
            if (cChar == '=') {
                if (!last || dChar != '=' || (b & 15) != 0) throw invalid("Padding Base64 inválido.");
                decoded[out++] = (byte) ((a << 2) | (b >> 4));
            } else {
                int c = base64Value(cChar);
                if (c < 0) throw invalid("Base64 inválido.");
                if (dChar == '=') {
                    if (!last || (c & 3) != 0) throw invalid("Padding Base64 inválido.");
                    decoded[out++] = (byte) ((a << 2) | (b >> 4));
                    decoded[out++] = (byte) ((b << 4) | (c >> 2));
                } else {
                    int d = base64Value(dChar);
                    if (d < 0) throw invalid("Base64 inválido.");
                    decoded[out++] = (byte) ((a << 2) | (b >> 4));
                    decoded[out++] = (byte) ((b << 4) | (c >> 2));
                    decoded[out++] = (byte) ((c << 6) | d);
                }
            }
        }
        return decoded;
    }

    private static int base64Value(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+') return 62;
        if (c == '/') return 63;
        return -1;
    }

    private static boolean whitespaceOnly(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') return false;
        }
        return true;
    }

    private static void verifyPackage(InputStream input, long maxBytes, byte[] signatureBytes,
            PublicKey key, String expectedSha256, String packageName) throws IOException {
        final Signature signature;
        final MessageDigest digest;
        try {
            signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(key);
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw invalid("Provedor criptográfico necessário indisponível.");
        }

        byte[] buffer = new byte[STREAM_BUFFER_BYTES];
        long total = 0;
        try {
            for (;;) {
                int count = input.read(buffer, 0, (int) Math.min((long) buffer.length, maxBytes - total + 1));
                if (count < 0) break;
                if (count == 0) {
                    int one = input.read();
                    if (one < 0) break;
                    if (total >= maxBytes) throw invalid("Pacote excede o limite de tamanho: " + packageName);
                    buffer[0] = (byte) one;
                    count = 1;
                }
                if ((long) count > maxBytes - total) {
                    throw invalid("Pacote excede o limite de tamanho: " + packageName);
                }
                signature.update(buffer, 0, count);
                digest.update(buffer, 0, count);
                total += count;
            }
            if (total == 0) throw invalid("Pacote vazio: " + packageName);
            if (!expectedSha256.equals(hex(digest.digest()))) {
                throw invalid("SHA-256 não corresponde ao pacote fixado: " + packageName);
            }
            if (!signature.verify(signatureBytes)) {
                throw invalid("Assinatura RSA/SHA-256 inválida: " + packageName);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw invalid("Falha ao verificar assinatura RSA/SHA-256: " + packageName);
        }
    }

    private static VersionEntry entryNamed(List<VersionEntry> entries, String name) throws IOException {
        for (VersionEntry entry : entries) if (name.equals(entry.name)) return entry;
        throw invalid("Entrada de pacote ausente no manifesto version: " + name);
    }

    private static byte[] readBounded(InputStream input, int maxBytes, String error) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maxBytes, STREAM_BUFFER_BYTES));
        byte[] buffer = new byte[STREAM_BUFFER_BYTES];
        int total = 0;
        for (;;) {
            int count = input.read(buffer, 0, Math.min(buffer.length, maxBytes - total + 1));
            if (count < 0) break;
            if (count == 0) {
                int one = input.read();
                if (one < 0) break;
                if (total >= maxBytes) throw invalid(error);
                output.write(one);
                total++;
                continue;
            }
            if (count > maxBytes - total) throw invalid(error);
            output.write(buffer, 0, count);
            total += count;
        }
        return output.toByteArray();
    }

    private static String ascii(byte[] bytes, String error) throws IOException {
        StringBuilder text = new StringBuilder(bytes.length);
        for (byte value : bytes) {
            int c = value & 0xff;
            if (c > 0x7f || c == 0) throw invalid(error);
            text.append((char) c);
        }
        return text.toString();
    }

    private static byte[] sha256(byte[] value) throws IOException {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (Exception e) { throw invalid("SHA-256 indisponível."); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            int b = value & 0xff;
            if (b < 16) out.append('0');
            out.append(Integer.toHexString(b));
        }
        return out.toString();
    }

    private static IOException invalid(String message) { return new IOException(message); }

    private static final class VersionEntry {
        final String name;
        final byte[] signature;
        VersionEntry(String name, byte[] signature) { this.name = name; this.signature = signature; }
    }

    public static final class Verification {
        public final int javaMajor;
        public final String universalSha256;
        public final String arm64Sha256;
        public final boolean verified = true;
        public final boolean installable = false;
        private Verification(int javaMajor, String universalSha256, String arm64Sha256) {
            this.javaMajor = javaMajor;
            this.universalSha256 = universalSha256;
            this.arm64Sha256 = arm64Sha256;
        }
    }
}
