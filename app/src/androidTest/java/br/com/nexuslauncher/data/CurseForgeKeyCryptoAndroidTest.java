package br.com.nexuslauncher.data;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.test.AndroidTestCase;

import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** Device-only regression test: Android Keystore requires provider-generated encryption IVs. */
public final class CurseForgeKeyCryptoAndroidTest extends AndroidTestCase {
    public void testKeystoreGeneratedNonceRoundTrip() throws Exception {
        String alias = "nexus.test.curseforge." + UUID.randomUUID().toString();
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        try {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build());
            SecretKey key = generator.generateKey();
            byte[] plain = "offline-device-test".getBytes("UTF-8");
            byte[] first = CurseForgeKeyCrypto.encrypt(plain, key, new SecureRandom());
            byte[] second = CurseForgeKeyCrypto.encrypt(plain, key, new SecureRandom());
            assertFalse(Arrays.equals(Arrays.copyOfRange(first, 1, 13), Arrays.copyOfRange(second, 1, 13)));
            SecretKey reloaded = (SecretKey) store.getKey(alias, null);
            assertTrue(Arrays.equals(plain, CurseForgeKeyCrypto.decrypt(first, reloaded)));
            first[first.length - 1] ^= 1;
            try {
                CurseForgeKeyCrypto.decrypt(first, reloaded);
                fail("A changed ciphertext must not authenticate");
            } catch (java.security.GeneralSecurityException expected) { }
        } finally {
            if (store.containsAlias(alias)) store.deleteEntry(alias);
        }
    }
}
