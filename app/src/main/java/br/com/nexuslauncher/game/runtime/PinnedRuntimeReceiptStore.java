package br.com.nexuslauncher.game.runtime;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Locale;

import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;

/**
 * Persists install receipts for the four pinned Android ARM64 Pojav runtimes.
 *
 * <p>The receipt body is authenticated with an HMAC key held by Android Keystore, then the
 * RuntimeRegistry independently re-hashes and validates the entire installed tree on restore.
 * A preferences value by itself can never authorize a runtime. If the Keystore itself cannot
 * prepare an HMAC key on this device, receipts degrade to session-only (see
 * {@link #isAvailable()}) instead of blocking installs; a missing/corrupt/invalid receipt
 * still fails closed on restore and runtime files are never overwritten.</p>
 */
public final class PinnedRuntimeReceiptStore {
    private static final String PREFS = "nexus_pinned_runtime_receipts";
    private static final String KEY_ALIAS = "br.com.nexuslauncher.pinned-runtime-receipt.hmac.v1";
    private static final String PREFIX = "NEXUS-PINNED-RUNTIME-RECEIPT";
    private static final String ANDROID_KEY_STORE = "AndroidKeyStore";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final SharedPreferences preferences;
    private volatile boolean keyUnavailable;
    private volatile String protectionError;

    public PinnedRuntimeReceiptStore(Context context) {
        if (context == null) throw new IllegalArgumentException("Context obrigatório.");
        this.preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Creates or loads the non-exportable HMAC key before a multi-megabyte install begins.
     * If this device's Android Keystore cannot prepare an HMAC key at all, receipts
     * degrade to session-only instead of blocking every install: the runtime is still
     * fully revalidated (pinned digest + complete tree fingerprint) whenever it is
     * registered or restored in a session, so no trust decision depends on the receipt.
     */
    public void ensureReady() {
        if (keyUnavailable) return;
        try {
            getOrCreateKey();
        } catch (GeneralSecurityException | RuntimeException e) {
            keyUnavailable = true;
            protectionError = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
        }
    }

    /** False when Keystore HMAC protection is unavailable and receipts are session-only. */
    public boolean isAvailable() { return !keyUnavailable; }

    /** Sanitized description of the Keystore failure, or null when protection works. */
    public String protectionError() { return protectionError; }

    /** Saves only a runtime whose full tree was already validated by RuntimeRegistry. */
    void save(RuntimeRegistry.Entry entry) throws IOException {
        if (entry == null || !entry.validatedForUse || entry.verifiedTreeFingerprint() == null) {
            throw new IOException("Somente runtime validado pode receber um recibo persistente.");
        }
        PojavRuntimeSourceCatalog.Source source = PojavRuntimeSourceCatalog.get(entry.javaMajor);
        if (!source.sha256.equalsIgnoreCase(entry.sourceArchiveSha256)
                || !PojavRuntimeSourceCatalog.runtimeId(entry.javaMajor).equals(entry.id)) {
            throw new IOException("O runtime não corresponde a um pacote Android ARM64 fixado.");
        }
        if (keyUnavailable) return;
        String body = PREFIX + "\t1\t" + entry.javaMajor + "\t" + entry.id + "\t"
                + source.sha256.toLowerCase(Locale.ROOT) + "\t" + entry.verifiedTreeFingerprint();
        try {
            byte[] signature = hmac(body.getBytes(UTF8));
            String record = Base64.encodeToString(body.getBytes(UTF8), Base64.NO_WRAP) + "."
                    + Base64.encodeToString(signature, Base64.NO_WRAP);
            boolean saved = preferences.edit().putString(receiptKey(entry.javaMajor), record).commit();
            if (!saved) throw new IOException("Não foi possível gravar o recibo protegido do runtime.");
        } catch (GeneralSecurityException | RuntimeException e) {
            // The runtime is already installed and registered for this session;
            // losing receipt persistence must not retroactively fail that install.
            keyUnavailable = true;
            protectionError = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
        }
    }

    /**
     * Restores known runtimes after rechecking HMAC, pinned upstream digest, exact directory ID,
     * ABI, Java version, ELF headers and complete tree fingerprint. Invalid receipts are ignored.
     */
    public void restore(RuntimeRegistry registry) {
        if (registry == null || keyUnavailable) return;
        for (int major : new int[] {8, 17, 21, 25}) {
            String record = preferences.getString(receiptKey(major), null);
            if (record == null || record.length() > 4096) continue;
            try {
                String[] pieces = record.split("\\.", -1);
                if (pieces.length != 2) continue;
                byte[] bodyBytes = Base64.decode(pieces[0], Base64.NO_WRAP);
                byte[] suppliedMac = Base64.decode(pieces[1], Base64.NO_WRAP);
                if (bodyBytes.length == 0 || bodyBytes.length > 1024 || suppliedMac.length != 32) continue;
                byte[] expectedMac = hmac(bodyBytes);
                if (!MessageDigest.isEqual(expectedMac, suppliedMac)) continue;
                String body = new String(bodyBytes, UTF8);
                String[] fields = body.split("\\t", -1);
                if (fields.length != 6 || !PREFIX.equals(fields[0]) || !"1".equals(fields[1])) continue;
                int declaredMajor;
                try { declaredMajor = Integer.parseInt(fields[2]); }
                catch (NumberFormatException ignored) { continue; }
                if (declaredMajor != major) continue;
                PojavRuntimeSourceCatalog.Source source = PojavRuntimeSourceCatalog.get(major);
                if (!source.sha256.equalsIgnoreCase(fields[4])
                        || !PojavRuntimeSourceCatalog.runtimeId(major).equals(fields[3])
                        || !fields[5].matches("(?i)[0-9a-f]{64}")) continue;
                registry.registerPinnedExisting(fields[3], major, fields[4], fields[5]);
            } catch (Exception ignored) {
                // A missing key, malformed receipt or changed runtime must fail closed. Keep the
                // receipt for diagnostics/recovery; never delete runtime files or bless the tree.
            }
        }
    }

    private static String receiptKey(int javaMajor) { return "java_" + javaMajor; }

    private static byte[] hmac(byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEY_STORE);
        mac.init(getOrCreateKey());
        return mac.doFinal(data);
    }

    private static SecretKey getOrCreateKey() throws GeneralSecurityException {
        KeyStore store = KeyStore.getInstance(ANDROID_KEY_STORE);
        try {
            store.load(null);

            // Android Keystore entries can survive an app update while the underlying key becomes
            // unusable (for example after a device credential/Keystore reset). Probe the key before
            // returning it. Only this app-owned receipt key may be rotated; runtime files are never
            // touched, and old receipts naturally fail closed until a verified install is recovered.
            java.security.Key existing = null;
            try {
                existing = store.getKey(KEY_ALIAS, null);
            } catch (GeneralSecurityException | RuntimeException unreadableKey) {
                // Fall through to (re)generation below; delete is best-effort.
                try { store.deleteEntry(KEY_ALIAS); } catch (Exception ignored) { }
            }
            if (existing instanceof SecretKey) {
                SecretKey secret = (SecretKey) existing;
                try {
                    Mac probe = Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
                            ANDROID_KEY_STORE);
                    probe.init(secret);
                    probe.doFinal(new byte[] { 0x4e, 0x58, 0x52, 0x31 });
                    return secret;
                } catch (GeneralSecurityException | RuntimeException unusableKey) {
                    // Broad catch on purpose: invalidated keys surface as several
                    // exception types across OEM Keystore implementations. Only
                    // this app-owned receipt key is rotated; files are untouched.
                    try { store.deleteEntry(KEY_ALIAS); } catch (Exception ignored) { }
                }
            } else if (existing != null) {
                store.deleteEntry(KEY_ALIAS);
            }

            KeyGenerator generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEY_STORE);
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(256)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(false)
                    .build();
            generator.init(spec);
            SecretKey generated = generator.generateKey();

            // Verify the newly generated key with the same provider before accepting it.
            Mac probe = Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
                    ANDROID_KEY_STORE);
            probe.init(generated);
            probe.doFinal(new byte[] { 0x4e, 0x58, 0x52, 0x31 });
            return generated;
        } catch (IOException e) {
            throw new GeneralSecurityException("Não foi possível acessar Android Keystore.", e);
        }
    }
}
