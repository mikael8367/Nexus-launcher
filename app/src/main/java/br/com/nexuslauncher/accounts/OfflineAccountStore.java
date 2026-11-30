package br.com.nexuslauncher.accounts;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Stores local-only Offline player profiles; it does not authenticate or launch Minecraft. */
public final class OfflineAccountStore {
    private static final String PREFS = "nexus_launcher_offline_accounts";
    private static final String PROFILES_KEY = "profiles_json";
    private static final String SELECTED_KEY = "selected_profile_id";

    private final SharedPreferences preferences;

    public OfflineAccountStore(Context context) {
        if (context == null) throw new IllegalArgumentException("Context não pode ser nulo.");
        Context appContext = context.getApplicationContext();
        preferences = (appContext == null ? context : appContext)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Returns a snapshot of saved profiles, ignoring malformed persisted entries. */
    public synchronized List<Profile> getProfiles() {
        try {
            String raw = readString(PROFILES_KEY, "[]");
            JSONArray array = new JSONArray(raw == null ? "[]" : raw);
            List<Profile> profiles = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                Object rawId = item.opt("id");
                Object rawName = item.opt("name");
                if (!(rawId instanceof String) || !(rawName instanceof String)) continue;
                String id = (String) rawId;
                String name = (String) rawName;
                if (isCanonicalUuid(id) && isValidPlayerName(name)
                        && indexOf(profiles, id) < 0 && !containsName(profiles, name, null))
                    profiles.add(new Profile(id, name));
            }
            return Collections.unmodifiableList(profiles);
        } catch (JSONException | ClassCastException ignored) {
            return Collections.emptyList();
        }
    }

    public synchronized Profile getSelectedProfile() {
        String selectedId = readString(SELECTED_KEY, "");
        for (Profile profile : getProfiles()) {
            if (profile.id.equals(selectedId)) return profile;
        }
        return null;
    }

    /** Creates and selects a new local profile. */
    public synchronized Profile createProfile(String name) {
        validateName(name);
        List<Profile> profiles = new ArrayList<>(getProfiles());
        if (containsName(profiles, name, null))
            throw new IllegalArgumentException("Já existe um perfil com esse nome.");
        Profile profile = new Profile(UUID.randomUUID().toString(), name);
        profiles.add(profile);
        persist(profiles, profile.id);
        return profile;
    }

    /** Renames a saved profile without changing its local profile ID. */
    public synchronized Profile renameProfile(String id, String name) {
        validateName(name);
        List<Profile> profiles = new ArrayList<>(getProfiles());
        int index = indexOf(profiles, id);
        if (index < 0) throw new IllegalArgumentException("Perfil não encontrado.");
        if (containsName(profiles, name, id))
            throw new IllegalArgumentException("Já existe um perfil com esse nome.");
        Profile renamed = new Profile(id, name);
        profiles.set(index, renamed);
        String selectedId = readString(SELECTED_KEY, "");
        persist(profiles, selectedId);
        return renamed;
    }

    public synchronized boolean selectProfile(String id) {
        List<Profile> profiles = getProfiles();
        if (indexOf(profiles, id) < 0) return false;
        return preferences.edit().putString(SELECTED_KEY, id).commit();
    }

    public static boolean isValidPlayerName(String name) {
        if (name == null || name.length() < 3 || name.length() > 16) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_')) return false;
        }
        return true;
    }

    /** Minecraft's conventional offline UUID for the supplied player name. */
    public static UUID offlineUuid(String name) {
        validateName(name);
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static void validateName(String name) {
        if (!isValidPlayerName(name))
            throw new IllegalArgumentException("Use 3–16 caracteres ASCII: letras, números ou underline (_).");
    }

    private void persist(List<Profile> profiles, String selectedId) {
        JSONArray array = new JSONArray();
        try {
            for (Profile profile : profiles) {
                JSONObject item = new JSONObject();
                item.put("id", profile.id);
                item.put("name", profile.name);
                array.put(item);
            }
        } catch (JSONException e) {
            throw new IllegalStateException("Não foi possível salvar o perfil local.", e);
        }
        boolean saved = preferences.edit().putString(PROFILES_KEY, array.toString())
                .putString(SELECTED_KEY, selectedId == null ? "" : selectedId).commit();
        if (!saved) throw new IllegalStateException("Não foi possível gravar os perfis locais.");
    }

    private String readString(String key, String fallback) {
        try {
            return preferences.getString(key, fallback);
        } catch (ClassCastException ignored) {
            // Old/corrupt preference values must not crash account rendering.
            return fallback;
        }
    }

    private static boolean containsName(List<Profile> profiles, String name, String exceptId) {
        for (Profile profile : profiles) {
            if (profile.name.equalsIgnoreCase(name) && (exceptId == null || !profile.id.equals(exceptId)))
                return true;
        }
        return false;
    }

    private static int indexOf(List<Profile> profiles, String id) {
        if (id == null) return -1;
        for (int i = 0; i < profiles.size(); i++)
            if (profiles.get(i).id.equals(id)) return i;
        return -1;
    }

    private static boolean isCanonicalUuid(String value) {
        if (value == null || value.isEmpty()) return false;
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public static final class Profile {
        public final String id;
        public final String name;

        private Profile(String id, String name) {
            this.id = id;
            this.name = name;
        }

        public UUID getOfflineUuid() {
            return offlineUuid(name);
        }
    }
}
