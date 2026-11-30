package br.com.nexuslauncher.accounts.microsoft;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONObject;
import java.nio.charset.Charset;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** App-private AES-GCM encrypted Microsoft refresh credential and profile summary. */
public final class MicrosoftAccountStore {
    private static final String PREFS="nexus_ms_account_v1", RECORD="account", ALIAS="br.com.nexuslauncher.ms.account.v1", AAD="nexus-launcher-ms-account-v1";
    private static final Charset UTF8=Charset.forName("UTF-8");
    private final SharedPreferences prefs;
    public MicrosoftAccountStore(Context context) { Context app=context.getApplicationContext(); prefs=(app==null?context:app).getSharedPreferences(PREFS,Context.MODE_PRIVATE); }
    public synchronized void save(MicrosoftMinecraftAuthenticator.MinecraftAccount account) throws Exception {
        // Keep only the long-lived credential needed for a later refresh; short-lived access tokens stay in memory.
        JSONObject data=new JSONObject(); data.put("refresh",account.getMicrosoftRefreshToken()); data.put("uuid",account.getUuid()); data.put("name",account.getUsername()); data.put("ownsJava",account.hasJavaEntitlement());
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,key()); c.updateAAD(AAD.getBytes(UTF8));
        JSONObject record=new JSONObject(); record.put("iv",Base64.encodeToString(c.getIV(),Base64.NO_WRAP)); record.put("data",Base64.encodeToString(c.doFinal(data.toString().getBytes(UTF8)),Base64.NO_WRAP));
        if(!prefs.edit().putString(RECORD,record.toString()).commit()) throw new IllegalStateException("Falha ao gravar conta protegida.");
    }
    public synchronized String getProfileName() { try { return decrypt().optString("name",""); } catch(Exception e) { clear(); return ""; } }
    /** UUID belongs to the authenticated Minecraft profile; never derive it from a player name. */
    public synchronized String getProfileUuid() { try { return decrypt().optString("uuid",""); } catch(Exception e) { clear(); return ""; } }
    public synchronized boolean hasAccount() { return !getProfileName().isEmpty(); }
    public synchronized boolean clear() { return prefs.edit().remove(RECORD).commit(); }
    private JSONObject decrypt() throws Exception {
        String raw=prefs.getString(RECORD,null); if(raw==null) return new JSONObject(); JSONObject rec=new JSONObject(raw);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(rec.getString("iv"),Base64.NO_WRAP))); c.updateAAD(AAD.getBytes(UTF8));
        return new JSONObject(new String(c.doFinal(Base64.decode(rec.getString("data"),Base64.NO_WRAP)),UTF8));
    }
    private static SecretKey key() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null); java.security.Key old=ks.getKey(ALIAS,null); if(old instanceof SecretKey)return (SecretKey)old;
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore"); gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).setKeySize(256).build()); return gen.generateKey();
    }
}
