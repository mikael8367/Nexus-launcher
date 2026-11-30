package br.com.nexuslauncher.data;

import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;

/** Offline round-trip, nonce, corruption, and bounds tests for the key ciphertext format. */
public final class CurseForgeKeyCryptoSelfTest {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private CurseForgeKeyCryptoSelfTest() { }

    public static void main(String[] args) throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(128);
        SecretKey key = generator.generateKey();
        byte[] plaintext = "offline-test-value".getBytes(UTF8);
        byte[] encrypted = CurseForgeKeyCrypto.encrypt(plaintext, key, new SecureRandom());
        byte[] second = CurseForgeKeyCrypto.encrypt(plaintext, key, new SecureRandom());
        check(!Arrays.equals(encrypted, second), "each save must use a fresh IV");
        byte[] decoded = CurseForgeKeyCrypto.decrypt(encrypted, key);
        check(Arrays.equals(plaintext, decoded), "AES/GCM round trip");
        Arrays.fill(decoded, (byte) 0);
        check(!Arrays.equals(Arrays.copyOfRange(encrypted, 1, 13), Arrays.copyOfRange(second, 1, 13)),
                "provider must generate a fresh nonce");

        // Compatibility: version 1 blobs produced before this fix remain readable.
        byte[] oldIv = new byte[12];
        new SecureRandom().nextBytes(oldIv);
        Cipher oldCipher = Cipher.getInstance("AES/GCM/NoPadding");
        oldCipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, oldIv));
        oldCipher.updateAAD(new byte[]{1});
        byte[] oldCiphertext = oldCipher.doFinal(plaintext);
        byte[] oldBlob = new byte[1 + oldIv.length + oldCiphertext.length];
        oldBlob[0] = 1;
        System.arraycopy(oldIv, 0, oldBlob, 1, oldIv.length);
        System.arraycopy(oldCiphertext, 0, oldBlob, 1 + oldIv.length, oldCiphertext.length);
        check(Arrays.equals(plaintext, CurseForgeKeyCrypto.decrypt(oldBlob, key)), "legacy v1 blob");
        byte[] max = new byte[CurseForgeKeyCrypto.MAX_PLAINTEXT_BYTES];
        Arrays.fill(max, (byte) 42);
        check(Arrays.equals(max, CurseForgeKeyCrypto.decrypt(
                CurseForgeKeyCrypto.encrypt(max, key, new SecureRandom()), key)), "maximum length");

        byte[] corrupt = encrypted.clone();
        corrupt[1 + 12] ^= 0x20;
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(corrupt, key), "tampering must fail authentication");
        byte[] corruptNonce = encrypted.clone();
        corruptNonce[1] ^= 1;
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(corruptNonce, key), "nonce tampering must fail");
        byte[] corruptTag = encrypted.clone();
        corruptTag[corruptTag.length - 1] ^= 1;
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(corruptTag, key), "tag tampering must fail");
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(null, key), "null blob must fail closed");
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(new byte[CurseForgeKeyCrypto.MAX_PLAINTEXT_BYTES + 65], key),
                "oversize blob must fail closed");
        byte[] wrongVersion = encrypted.clone();
        wrongVersion[0] = 2;
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(wrongVersion, key), "unsupported version must fail closed");
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(new byte[5], key), "truncated blob must fail closed");
        expectCrypto(() -> CurseForgeKeyCrypto.encrypt(new byte[0], key, new SecureRandom()), "empty keys must be rejected");
        expectCrypto(() -> CurseForgeKeyCrypto.encrypt(new byte[CurseForgeKeyCrypto.MAX_PLAINTEXT_BYTES + 1], key,
                new SecureRandom()), "oversize keys must be rejected");
        KeyGenerator anotherGenerator = KeyGenerator.getInstance("AES");
        anotherGenerator.init(128);
        expectCrypto(() -> CurseForgeKeyCrypto.decrypt(encrypted, anotherGenerator.generateKey()),
                "ciphertext must be bound to its Keystore key");
        System.out.println("CurseForgeKeyCryptoSelfTest: OK");
    }

    private interface CryptoAction { void run() throws Exception; }
    private static void expectCrypto(CryptoAction action, String message) throws Exception {
        try { action.run(); } catch (GeneralSecurityException expected) { return; }
        throw new AssertionError(message);
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
