package br.com.nexuslauncher.accounts.ely;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.Charset;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Optional encrypted persistence for Ely.by bearer sessions. Passwords and TOTP codes are never stored.
 * Uses an app-private preference record encrypted with an AES-256 key held by Android Keystore.
 */
public final class ElyBySessionStore {
    private static final String PREFS = "nexus_elyby_session_v1";
    private static final String RECORD = "encrypted_session";
    private static final String KEY_ALIAS = "br.com.nexuslauncher.ely.session.v1";
    private static final String AAD = "nexus-launcher-elyby-session-v1";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final SharedPreferences preferences;

    public ElyBySessionStore(Context context) {
        if (context == null) throw new IllegalArgumentException("Context não pode ser nulo.");
        Context app = context.getApplicationContext();
        preferences = (app == null ? context : app).getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Save only after successful authentication/refresh. Returns false if disk persistence fails. */
    public synchronized boolean save(ElyByAuthClient.Session session) throws ElyByException {
        if (session == null || session.profile == null) throw new IllegalArgumentException("Sessão inválida.");
        try {
            JSONObject json = new JSONObject();
            json.put("accessToken", session.getAccessToken());
            json.put("clientToken", session.getClientToken());
            json.put("uuid", session.profile.uuid);
            json.put("uuidNoDashes", session.profile.uuidNoDashes);
            json.put("name", session.profile.name);
            byte[] iv;
            byte[] encrypted;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            cipher.updateAAD(AAD.getBytes(UTF8));
            iv = cipher.getIV();
            encrypted = cipher.doFinal(json.toString().getBytes(UTF8));
            JSONObject record = new JSONObject();
            record.put("iv", Base64.encodeToString(iv, Base64.NO_WRAP));
            record.put("data", Base64.encodeToString(encrypted, Base64.NO_WRAP));
            return preferences.edit().putString(RECORD, record.toString()).commit();
        } catch (Exception e) {
            throw new ElyByException(ElyByException.Kind.PROTOCOL, "Não foi possível proteger a sessão Ely.by neste aparelho.", 0, null, e);
        }
    }

    /** Returns null when no session exists; corrupt or un-decryptable records are discarded safely. */
    public synchronized ElyByAuthClient.Session load() throws ElyByException {
        String raw;
        try { raw = preferences.getString(RECORD, null); }
        catch (ClassCastException e) { clear(); return null; }
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject record = new JSONObject(raw);
            byte[] iv = Base64.decode(record.getString("iv"), Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(record.getString("data"), Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
            cipher.updateAAD(AAD.getBytes(UTF8));
            JSONObject json = new JSONObject(new String(cipher.doFinal(encrypted), UTF8));
            String token = json.getString("accessToken");
            String client = json.getString("clientToken");
            String uuid = json.getString("uuid");
            String compact = json.getString("uuidNoDashes");
            String name = json.getString("name");
            if (token.isEmpty() || client.isEmpty() || !compact.matches("(?i)[0-9a-f]{32}")
                    || !uuid.equals(toDashed(compact)) || name.length() < 1 || name.length() > 16)
                throw new JSONException("Invalid stored session fields");
            ElyByAuthClient.Profile profile = new ElyByAuthClient.Profile(uuid, compact, name);
            return new ElyByAuthClient.Session(token, client, profile);
        } catch (Exception e) {
            clear();
            // Keystore invalidation/backup restore is expected to require a fresh login, not crash the UI.
            if (e instanceof java.security.GeneralSecurityException || e instanceof JSONException
                    || e instanceof IllegalArgumentException || e instanceof ClassCastException) return null;
            throw new ElyByException(ElyByException.Kind.PROTOCOL, "Não foi possível ler a sessão Ely.by protegida.", 0, null, e);
        }
    }

    /** Removes the locally stored encrypted bearer token. Does not call the remote revoke endpoint. */
    public synchronized boolean clear() { return preferences.edit().remove(RECORD).commit(); }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key existing = store.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    private static String toDashed(String compact) {
        String value = compact.toLowerCase(java.util.Locale.ROOT);
        return value.substring(0, 8) + "-" + value.substring(8, 12) + "-" + value.substring(12, 16)
                + "-" + value.substring(16, 20) + "-" + value.substring(20);
    }
}
