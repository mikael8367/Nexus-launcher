package br.com.nexuslauncher.data;

import java.io.IOException;
import java.util.List;

/** Lightweight catalog tests; invoke main() with org.json on the classpath. */
public final class CatalogClientSelfTest {
    private CatalogClientSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        exposesConfiguredOfficialLoaderIds();
        parsesAllManifestEntriesInOrder();
        doesNotTruncateLargeCatalogResponses();
        parsesAllJsonLoaderBuildsAndKeepsCompatibility();
        filtersNeoForgeByOfficialCoordinatePrefix();
        mapsKnownNeoForgeCoordinateConventions();
        rejectsExternalEntityMetadata();
    }

    private static void exposesConfiguredOfficialLoaderIds() {
        List<String> ids = CatalogClient.loaderIds();
        check(ids.size() == 4, "loader catalog IDs should contain four sources");
        check(ids.contains("neoforge"), "NeoForge must be available to the dynamic loader UI");
        try {
            ids.add("invented");
            throw new AssertionError("loader IDs must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected.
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
        check(CatalogClient.loaders("24w33a", "neoforge").isEmpty(),
                "unknown snapshot naming must report no compatible builds");
        try {
            CatalogClient.neoForgePrefix("1.21.1/../../other");
            throw new AssertionError("unsafe version must not map to a NeoForge coordinate");
        } catch (IOException expected) {
            // Expected.
        }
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
