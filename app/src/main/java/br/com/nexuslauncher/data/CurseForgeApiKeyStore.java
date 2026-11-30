package br.com.nexuslauncher.data;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

/** Local-only CurseForge API key storage: AES/GCM under a non-exportable Android Keystore key. */
public final class CurseForgeApiKeyStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "nexus.curseforge.api-key.v1";
    private static final String FILE_NAME = "curseforge-api-key.bin";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final File directory;

    public CurseForgeApiKeyStore(Context context) {
        if (context == null) throw new IllegalArgumentException("Context is required");
        this.directory = context.getNoBackupFilesDir();
    }

    public synchronized boolean hasKey() throws IOException {
        return keyFile().isFile();
    }

    /** Saves only encrypted bytes in the app's no-backup directory; plaintext is never persisted. */
    public synchronized void save(String suppliedKey) throws IOException {
        String value = validate(suppliedKey);
        byte[] plaintext = value.getBytes(UTF8);
        byte[] encrypted = null;
        File temporary = new File(directory, FILE_NAME + ".tmp");
        try {
            if (plaintext.length == 0 || plaintext.length > CurseForgeKeyCrypto.MAX_PLAINTEXT_BYTES)
                throw new IOException("Invalid API key length");
            encrypted = CurseForgeKeyCrypto.encrypt(plaintext, getOrCreateKey(), new java.security.SecureRandom());
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Storage unavailable");
            FileOutputStream output = new FileOutputStream(temporary, false);
            try {
                output.write(encrypted);
                output.getFD().sync();
            } finally { output.close(); }
            android.system.Os.rename(temporary.getAbsolutePath(), keyFile().getAbsolutePath());
        } catch (android.system.ErrnoException error) {
            throw new IOException("Secure storage update failed", error);
        } catch (GeneralSecurityException error) {
            throw new IOException("Secure storage is unavailable", error);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
            if (encrypted != null) Arrays.fill(encrypted, (byte) 0);
            if (temporary.exists()) temporary.delete();
        }
    }

    /** Returns the key briefly in memory for a single HTTPS request. */
    public synchronized String load() throws IOException {
        File file = keyFile();
        if (!file.isFile()) return null;
        byte[] blob = readBounded(file, CurseForgeKeyCrypto.MAX_PLAINTEXT_BYTES + 64);
        byte[] plaintext = null;
        try {
            plaintext = CurseForgeKeyCrypto.decrypt(blob, getExistingKey());
            String result = new String(plaintext, UTF8);
            return validate(result);
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            throw new IOException("Stored API key is unavailable; remove it and enter it again", error);
        } finally {
            Arrays.fill(blob, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    /** Removes both the encrypted value and the dedicated Keystore key. */
    public synchronized void clear() throws IOException {
        File file = keyFile();
        File temporary = new File(directory, FILE_NAME + ".tmp");
        boolean failed = false;
        if (file.exists() && !file.delete()) failed = true;
        if (temporary.exists() && !temporary.delete()) failed = true;
        try {
            KeyStore store = KeyStore.getInstance(KEYSTORE);
            store.load(null);
            if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
        } catch (GeneralSecurityException | java.io.IOException error) {
            throw new IOException("Secure key removal failed", error);
        }
        if (failed) throw new IOException("Encrypted key file could not be removed");
    }

    private File keyFile() { return new File(directory, FILE_NAME); }

    private static String validate(String value) throws IOException {
        if (value == null) throw new IOException("API key is empty");
        String trimmed = value.trim();
        if (trimmed.length() == 0 || trimmed.length() > CurseForgeKeyCrypto.MAX_PLAINTEXT_BYTES)
            throw new IOException("API key is empty or too long");
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x21 || c > 0x7e) throw new IOException("API key contains invalid characters");
        }
        return trimmed;
    }

    private SecretKey getExistingKey() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        try { store.load(null); }
        catch (java.security.cert.CertificateException | java.io.IOException error) {
            throw new IOException("Android Keystore is unavailable", error);
        }
        java.security.Key key = store.getKey(ALIAS, null);
        if (!(key instanceof SecretKey)) throw new IOException("Android Keystore key is missing");
        return (SecretKey) key;
    }

    private SecretKey getOrCreateKey() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        try { store.load(null); }
        catch (java.security.cert.CertificateException | java.io.IOException error) {
            throw new IOException("Android Keystore is unavailable", error);
        }
        if (store.containsAlias(ALIAS)) {
            java.security.Key existing = store.getKey(ALIAS, null);
            if (existing instanceof SecretKey) return (SecretKey) existing;
            throw new IOException("Android Keystore key is unavailable");
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private static byte[] readBounded(File file, int maximum) throws IOException {
        if (file.length() < 1 || file.length() > maximum) throw new IOException("Encrypted key file has invalid size");
        FileInputStream input = new FileInputStream(file);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) file.length());
            byte[] buffer = new byte[1024];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > maximum - total) throw new IOException("Encrypted key file is too large");
                bytes.write(buffer, 0, count);
                total += count;
            }
            return bytes.toByteArray();
        } finally { input.close(); }
    }
}
