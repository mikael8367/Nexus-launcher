package br.com.nexuslauncher.accounts.ui;

/** Pure-Java checks for the offline/online skin lookup trust boundary. */
public final class SkinLookupPolicySelfTest {
    private SkinLookupPolicySelfTest() { }

    public static void main(String[] args) {
        offlineIdentityNeverBuildsNetworkLookup();
        onlineUuidFormsNormalizeSafely();
        invalidAndMissingUuidsAreRejected();
        providerUrlsStayOnExpectedHttpsHosts();
    }

    private static void offlineIdentityNeverBuildsNetworkLookup() {
        String localUuid = "a12b3456-7890-4abc-8def-0123456789ab";
        check(SkinLookupPolicy.normalizeOnlineUuid(SkinLookupPolicy.Source.OFFLINE, localUuid) == null,
                "offline profile UUID must not be treated as a premium identity");
        check(SkinLookupPolicy.profileUrl(SkinLookupPolicy.Source.OFFLINE, localUuid) == null,
                "offline profile must never create a skin request URL");
        check(SkinLookupPolicy.profileUrl(null, localUuid) == null,
                "missing account provider must fail closed");
    }

    private static void onlineUuidFormsNormalizeSafely() {
        String dashed = "A12B3456-7890-4ABC-8DEF-0123456789AB";
        String expected = "a12b3456-7890-4abc-8def-0123456789ab";
        check(expected.equals(SkinLookupPolicy.normalizeOnlineUuid(SkinLookupPolicy.Source.MICROSOFT, dashed)),
                "canonical UUID should normalize to lowercase");
        check(expected.equals(SkinLookupPolicy.normalizeOnlineUuid(SkinLookupPolicy.Source.ELY_BY,
                "a12b345678904abc8def0123456789ab")), "compact UUID should normalize to canonical form");
    }

    private static void invalidAndMissingUuidsAreRejected() {
        check(SkinLookupPolicy.normalizeOnlineUuid(SkinLookupPolicy.Source.MICROSOFT, "Mikael") == null,
                "name lookup must not be used to infer a premium profile");
        check(SkinLookupPolicy.normalizeOnlineUuid(SkinLookupPolicy.Source.MICROSOFT,
                "1-1-1-1-1") == null, "noncanonical UUID must be rejected");
        check(SkinLookupPolicy.normalizeOnlineUuid(SkinLookupPolicy.Source.ELY_BY, "") == null,
                "empty UUID must be rejected");
        check(SkinLookupPolicy.normalizeOnlineUuid(SkinLookupPolicy.Source.MICROSOFT,
                "1-1-1-1-1-00000000000") == null,
                "UUID parser shorthand must not pass the strict UUID boundary");
        check(SkinLookupPolicy.profileUrl(SkinLookupPolicy.Source.ELY_BY,
                "../Mikael") == null, "malformed UUID must not reach provider URL construction");
    }

    private static void providerUrlsStayOnExpectedHttpsHosts() {
        String compact = "a12b345678904abc8def0123456789ab";
        check(("https://sessionserver.mojang.com/session/minecraft/profile/" + compact).equals(
                SkinLookupPolicy.profileUrl(SkinLookupPolicy.Source.MICROSOFT, compact)),
                "Microsoft profile lookup must use the official session server over HTTPS");
        check("https://skinsystem.ely.by/skins/Player_1.png".equals(
                SkinLookupPolicy.elySkinUrl(SkinLookupPolicy.Source.ELY_BY, compact, "Player_1")),
                "Ely.by lookup must use the authenticated nickname over HTTPS");
        check(SkinLookupPolicy.elySkinUrl(SkinLookupPolicy.Source.OFFLINE, compact, "Player_1") == null,
                "offline must not trigger name lookup");
        check(SkinLookupPolicy.elySkinUrl(SkinLookupPolicy.Source.ELY_BY, compact, "../evil") == null,
                "unsafe nickname must fail closed");
        String elyPath = "/storage/skins/0123456789abcdef0123456789abcdef.png";
        check(("https://ely.by" + elyPath).equals(SkinLookupPolicy.secureElyRedirect("http://ely.by" + elyPath)), "secure Ely redirect failed");
        check(SkinLookupPolicy.secureElyRedirect("http://ely.by.evil.test" + elyPath) == null, "untrusted Ely redirect");
        String path = "/texture/0123456789abcdef0123456789abcdef";
        check(("https://textures.minecraft.net" + path).equals(
                SkinLookupPolicy.secureMojangTextureUrl("http://textures.minecraft.net" + path)),
                "Mojang HTTP metadata must be upgraded to HTTPS");
        check(SkinLookupPolicy.secureMojangTextureUrl("http://textures.minecraft.net.evil.test" + path) == null,
                "untrusted texture host must be rejected");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
