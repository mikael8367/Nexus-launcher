package br.com.nexuslauncher.data;

import java.io.IOException;
import java.util.List;

/** Lightweight catalog tests; invoke main() with org.json on the classpath. */
public final class CatalogClientSelfTest {
    private CatalogClientSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        exposesConfiguredOfficialLoaderIds();
        exposesVerifiedOptiFineCatalogFor1122();
        rejectsUnsupportedLegacyFabricAndQuiltVersionsBeforeNetwork();
        parsesAllManifestEntriesInOrder();
        doesNotTruncateLargeCatalogResponses();
        parsesAllJsonLoaderBuildsAndKeepsCompatibility();
        filtersNeoForgeByOfficialCoordinatePrefix();
        mapsKnownNeoForgeCoordinateConventions();
        preservesLoaderVersionsWithClassifiers();
        rejectsOversizedLoaderLists();
        parsesNeoForgeLegacyCoordinates();
        rejectsExternalEntityMetadata();
    }

    private static void exposesConfiguredOfficialLoaderIds() {
        List<String> ids = CatalogClient.loaderIds();
        check(ids.size() == 5, "loader catalog IDs should contain five sources");
        check(ids.contains("neoforge"), "NeoForge must be available to the dynamic loader UI");
        check(ids.contains("optifine"), "OptiFine must be available to the dynamic loader UI");
        try {
            ids.add("invented");
            throw new AssertionError("loader IDs must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected.
        }
    }

    private static void exposesVerifiedOptiFineCatalogFor1122() throws Exception {
        List<LoaderEntry> entries = CatalogClient.loaders("1.12.2", "optifine");
        check(entries.size() == 2, "verified OptiFine 1.12.2 catalog should expose two builds");
        check("HD_U_G6_pre1".equals(entries.get(0).version), "OptiFine preview build mismatch");
        check("HD_U_G5".equals(entries.get(1).version), "OptiFine stable build mismatch");
        check("optifine".equals(entries.get(0).loaderId), "OptiFine loader ID mismatch");
        try {
            CatalogClient.loaders("1.20.1", "optifine");
            throw new AssertionError("unverified OptiFine game versions must fail closed");
        } catch (IOException expected) {
            check(expected.getMessage().contains("1.12.2"),
                    "unsupported OptiFine version should explain current catalog scope");
        }
    }

    private static void rejectsUnsupportedLegacyFabricAndQuiltVersionsBeforeNetwork() throws Exception {
        check(CatalogClient.compatibilityMessage("1.12.2", "fabric") != null,
                "Fabric 1.12.2 must be rejected before catalog request");
        check(CatalogClient.compatibilityMessage("1.13.2", "fabric") != null,
                "Fabric 1.13.2 must be rejected before catalog request");
        check(CatalogClient.compatibilityMessage("1.12.2", "quilt") != null,
                "Quilt 1.12.2 must be rejected before catalog request");
        check(CatalogClient.compatibilityMessage("1.14", "fabric") == null,
                "Fabric 1.14 must remain eligible for official catalog");
        check(CatalogClient.compatibilityMessage("1.20.1", "quilt") == null,
                "modern Quilt version must remain eligible for official catalog");
        check(CatalogClient.compatibilityMessage("1.12.2", "forge") == null,
                "Forge compatibility must not be changed by Fabric/Quilt guard");
        try {
            CatalogClient.loaders("1.12.2", "fabric");
            throw new AssertionError("legacy Fabric request must fail before network access");
        } catch (IOException expected) {
            check(expected.getMessage().contains("Minecraft 1.12.2"),
                    "legacy Fabric error must explain the unsupported Minecraft version");
        }
    }

    private static void parsesAllManifestEntriesInOrder() throws Exception {
        String json = "{\"versions\":["
                + "{\"id\":\"1.21.1\",\"type\":\"release\",\"releaseTime\":\"2024-08-08T00:00:00+00:00\"},"
                + "{\"id\":\"24w33a\",\"type\":\"snapshot\",\"releaseTime\":\"2024-08-08T00:00:00+00:00\"},"
                + "{\"id\":\"b1.7.3\",\"type\":\"old_beta\",\"releaseTime\":\"2011-07-08T00:00:00+00:00\"}]}";
        List<VersionEntry> versions = CatalogClient.parseManifestJson(json);
        check(versions.size() == 3, "manifest entries must not be filtered or truncated");
        check("1.21.1".equals(versions.get(0).id), "manifest order changed");
        check("24w33a".equals(versions.get(1).id), "snapshot was omitted");
        check("old_beta".equals(versions.get(2).type), "legacy version was omitted");
    }

    private static void doesNotTruncateLargeCatalogResponses() throws Exception {
        StringBuilder manifest = new StringBuilder("{\"versions\":[");
        StringBuilder loaders = new StringBuilder("[");
        final int count = 1200;
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                manifest.append(',');
                loaders.append(',');
            }
            manifest.append("{\"id\":\"v").append(i)
                    .append("\",\"type\":\"release\",\"releaseTime\":\"2024-01-01T00:00:00Z\"}");
            loaders.append("{\"loader\":{\"version\":\"build-").append(i).append("\"}}");
        }
        manifest.append("]}");
        loaders.append(']');
        check(CatalogClient.parseManifestJson(manifest.toString()).size() == count,
                "large Mojang manifest must not be truncated");
        check(CatalogClient.parseJsonLoaderVersions(loaders.toString(), "fabric", "1.21.1").size() == count,
                "large official loader response must not be truncated");
    }

    private static void parsesAllJsonLoaderBuildsAndKeepsCompatibility() throws Exception {
        String json = "[{\"loader\":{\"version\":\"0.16.5\"}},"
                + "{\"loader\":{\"version\":\"0.16.4\"}},"
                + "{\"loader\":{\"version\":\"0.16.3\"}}]";
        List<LoaderEntry> entries = CatalogClient.parseJsonLoaderVersions(json, "fabric", "1.21.1");
        check(entries.size() == 3, "loader response must not be page-truncated");
        check("fabric".equals(entries.get(0).loaderId), "loader ID missing");
        check("1.21.1".equals(entries.get(0).gameVersion), "game version provenance missing");
        check("0.16.3".equals(entries.get(2).version), "loader response order changed");
        check("legacy".equals(new LoaderEntry("legacy").version), "legacy constructor broke");
    }

    private static void filtersNeoForgeByOfficialCoordinatePrefix() throws Exception {
        String xml = "<metadata><versioning><versions>"
                + "<version>21.1.1</version><version>21.1.268</version>"
                + "<version>21.3.100</version><version>20.4.253</version>"
                + "</versions></versioning></metadata>";
        List<LoaderEntry> entries = CatalogClient.parseMavenVersions(
                xml, "1.21.1", "neoforge", CatalogClient.neoForgePrefix("1.21.1"));
        check(entries.size() == 2, "NeoForge list must match only the exact game release prefix");
        check("21.1.268".equals(entries.get(1).version), "NeoForge coordinate was altered");
        check("neoforge".equals(entries.get(0).loaderId), "NeoForge identity missing");
        check("1.21.1".equals(entries.get(0).gameVersion), "NeoForge game compatibility missing");

        String forgeXml = "<metadata><versioning><versions>"
                + "<version>1.20.1-47.4.0</version><version>1.20.2-48.0.1</version>"
                + "</versions></versioning></metadata>";
        List<LoaderEntry> forge = CatalogClient.parseMavenVersions(
                forgeXml, "1.20.1", "forge", "1.20.1-");
        check(forge.size() == 1 && "47.4.0".equals(forge.get(0).version),
                "Forge compatibility must remain based on its official coordinates");
    }

    private static void mapsKnownNeoForgeCoordinateConventions() throws Exception {
        check("21.0.".equals(CatalogClient.neoForgePrefix("1.21")), "1.21 mapping mismatch");
        check("20.4.".equals(CatalogClient.neoForgePrefix("1.20.4")), "1.20.4 mapping mismatch");
        check("26.1.2.".equals(CatalogClient.neoForgePrefix("26.1.2")), "year-version mapping mismatch");
        check("26.3.0.".equals(CatalogClient.neoForgePrefix("26.3")),
                "two-component year-version mapping must include the .0 hotfix component");
        check("26.1.0.".equals(CatalogClient.neoForgePrefix("26.1")),
                "two-component year-version mapping mismatch");
        try {
            CatalogClient.neoForgePrefix("1.20.1");
            throw new AssertionError("1.20.1 must not use modern NeoForge coordinates");
        } catch (IOException expected) {
            // Expected: 1.20.1 has a distinct legacy Maven coordinate scheme.
        }
        check(CatalogClient.loaders("24w33a", "neoforge").isEmpty(),
                "unknown snapshot naming must report no compatible builds");
        try {
            CatalogClient.neoForgePrefix("1.21.1/../../other");
            throw new AssertionError("unsafe version must not map to a NeoForge coordinate");
        } catch (IOException expected) {
            // Expected.
        }
    }

    private static void preservesLoaderVersionsWithClassifiers() throws Exception {
        String json = "[{\"loader\":{\"version\":\"0.14.0+build.12\"}},"
                + "{\"loader\":{\"version\":\"0.14.0+build.12\"}},"
                + "{\"loader\":{\"version\":\"0.14.0+build.13\"}}]";
        List<LoaderEntry> entries = CatalogClient.parseJsonLoaderVersions(json, "fabric", "1.20.1");
        check(entries.size() == 2, "duplicate loader identifiers should be removed without dropping distinct builds");
        check("0.14.0+build.12".equals(entries.get(0).version),
                "Maven classifier/build suffix must remain unchanged");
        check("0.14.0+build.13".equals(entries.get(1).version),
                "distinct Maven build suffix must remain available");
    }

    private static void rejectsOversizedLoaderLists() throws Exception {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < 10001; i++) {
            if (i > 0) json.append(',');
            json.append("{\"loader\":{\"version\":\"build-").append(i).append("\"}}");
        }
        json.append(']');
        try {
            CatalogClient.parseJsonLoaderVersions(json.toString(), "fabric", "1.21.1");
            throw new AssertionError("oversized loader lists must fail closed, not truncate");
        } catch (IOException expected) {
            // Expected: catalog entry cap protects memory and avoids partial results.
        }
    }

    private static void parsesNeoForgeLegacyCoordinates() throws Exception {
        String xml = "<metadata><versioning><versions>"
                + "<version>1.20.1-47.1.5</version><version>1.20.1-47.1.106</version>"
                + "<version>1.20.2-48.0.0</version>"
                + "</versions></versioning></metadata>";
        List<LoaderEntry> entries = CatalogClient.parseMavenVersions(
                xml, "1.20.1", "neoforge", "1.20.1-");
        check(entries.size() == 2, "legacy NeoForge 1.20.1 entries must match their full game prefix");
        check("1.20.1-47.1.106".equals(entries.get(1).version),
                "legacy NeoForge coordinate must be preserved for existing installer consumers");
    }

    private static void rejectsExternalEntityMetadata() throws Exception {
        String hostile = "<!DOCTYPE metadata [<!ENTITY xxe SYSTEM 'file:///etc/passwd'>]>"
                + "<metadata><versioning><versions><version>&xxe;</version></versions>"
                + "</versioning></metadata>";
        try {
            CatalogClient.parseMavenVersions(hostile, "1.21.1", "neoforge", "21.1.");
            throw new AssertionError("XML external entities must be rejected");
        } catch (IOException expected) {
            // Expected: secure parser rejects DTD/external entities.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
