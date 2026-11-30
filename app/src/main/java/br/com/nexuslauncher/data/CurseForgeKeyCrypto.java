package br.com.nexuslauncher.data;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** JDK-only authenticated-encryption format, testable offline without an Android runtime. */
final class CurseForgeKeyCrypto {
    static final int MAX_PLAINTEXT_BYTES = 4096;
    private static final int FORMAT_VERSION = 1;
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private CurseForgeKeyCrypto() { }

    static byte[] encrypt(byte[] plaintext, SecretKey key, SecureRandom random) throws GeneralSecurityException {
        if (plaintext == null || plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES)
            throw new GeneralSecurityException("Invalid plaintext size");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        // Let the provider generate the nonce. Android Keystore rejects caller-supplied
        // encryption IVs when randomized encryption is required (the secure default).
        cipher.init(Cipher.ENCRYPT_MODE, key, random);
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_LENGTH)
            throw new GeneralSecurityException("Unexpected GCM nonce length");
        if (cipher.getParameters() == null ||
                cipher.getParameters().getParameterSpec(GCMParameterSpec.class).getTLen() != TAG_BITS)
            throw new GeneralSecurityException("Unexpected GCM authentication tag length");
        byte[] ciphertext = null;
        try {
            cipher.updateAAD(new byte[]{(byte) FORMAT_VERSION});
            ciphertext = cipher.doFinal(plaintext);
            byte[] output = new byte[1 + IV_LENGTH + ciphertext.length];
            output[0] = (byte) FORMAT_VERSION;
            System.arraycopy(iv, 0, output, 1, IV_LENGTH);
            System.arraycopy(ciphertext, 0, output, 1 + IV_LENGTH, ciphertext.length);
            return output;
        } finally {
            Arrays.fill(iv, (byte) 0);
            if (ciphertext != null) Arrays.fill(ciphertext, (byte) 0);
        }
    }

    static byte[] decrypt(byte[] blob, SecretKey key) throws GeneralSecurityException {
        if (blob == null || blob.length < 1 + IV_LENGTH + 16 || blob.length > MAX_PLAINTEXT_BYTES + 64
                || (blob[0] & 0xff) != FORMAT_VERSION)
            throw new GeneralSecurityException("Invalid encrypted key format");
        byte[] iv = Arrays.copyOfRange(blob, 1, 1 + IV_LENGTH);
        byte[] ciphertext = Arrays.copyOfRange(blob, 1 + IV_LENGTH, blob.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(new byte[]{(byte) FORMAT_VERSION});
            return cipher.doFinal(ciphertext);
        } finally {
            Arrays.fill(iv, (byte) 0);
            Arrays.fill(ciphertext, (byte) 0);
        }
    }
}
