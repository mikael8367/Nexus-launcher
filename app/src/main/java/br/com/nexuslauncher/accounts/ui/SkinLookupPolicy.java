package br.com.nexuslauncher.accounts.ui;

import java.util.Locale;
import java.util.UUID;

/** Explicit trust boundary for skin lookups. Offline/local profiles never resolve by name or UUID. */
public final class SkinLookupPolicy {
    public enum Source { OFFLINE, MICROSOFT, ELY_BY }

    private SkinLookupPolicy() { }

    /** Returns a normalized dashed UUID only for explicitly authenticated online providers. */
    public static String normalizeOnlineUuid(Source source, String uuid) {
        if (source == null || source == Source.OFFLINE || uuid == null) return null;
        String value = uuid.trim().toLowerCase(Locale.ROOT);
        if (value.matches("[0-9a-f]{32}")) {
            value = value.substring(0, 8) + "-" + value.substring(8, 12) + "-"
                    + value.substring(12, 16) + "-" + value.substring(16, 20) + "-" + value.substring(20);
        }
        // UUID.fromString historically accepted shortened groups on some Java versions. Keep
        // the trust boundary exact instead of relying on that parser's permissive behavior.
        if (!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            return null;
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /** Builds a lookup URL only after the caller has explicitly supplied an online source and UUID. */
    public static String profileUrl(Source source, String canonicalUuid) {
        String normalized = normalizeOnlineUuid(source, canonicalUuid);
        if (normalized == null) return null;
        String compact = normalized.replace("-", "");
        if (source == Source.MICROSOFT)
            return "https://sessionserver.mojang.com/session/minecraft/profile/" + compact;
        return null;
    }
    public static String elySkinUrl(Source source, String uuid, String name) {
        if (source != Source.ELY_BY || normalizeOnlineUuid(source, uuid) == null || name == null
                || !name.matches("[A-Za-z0-9_]{3,16}")) return null;
        return "https://skinsystem.ely.by/skins/" + name + ".png";
    }
    public static String secureElyRedirect(String address) {
        if (address == null) return null;
        try {
            java.net.URL u = new java.net.URL(address);
            if (!("http".equalsIgnoreCase(u.getProtocol()) || "https".equalsIgnoreCase(u.getProtocol()))
                    || !"ely.by".equalsIgnoreCase(u.getHost()) || u.getUserInfo() != null
                    || u.getPort() != -1 || u.getQuery() != null || u.getRef() != null
                    || !u.getPath().matches("/(storage|minecraft)/skins/[a-fA-F0-9]{32,128}\\.png")) return null;
            return "https://ely.by" + u.getPath();
        } catch (Exception ignored) { return null; }
    }
    public static String secureMojangTextureUrl(String address) {
        if (address == null) return null;
        try {
            java.net.URL url = new java.net.URL(address);
            if (!("http".equalsIgnoreCase(url.getProtocol()) || "https".equalsIgnoreCase(url.getProtocol()))
                    || !"textures.minecraft.net".equalsIgnoreCase(url.getHost())
                    || url.getUserInfo() != null || url.getPort() != -1
                    || url.getQuery() != null || url.getRef() != null
                    || !url.getPath().matches("/texture/[0-9a-fA-F]{32,128}")) return null;
            return "https://textures.minecraft.net" + url.getPath();
        } catch (Exception ignored) { return null; }
    }
}
