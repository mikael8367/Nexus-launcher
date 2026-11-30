package br.com.nexuslauncher.data;

import java.io.IOException;
import java.util.List;

/** Deterministic parser and URL-safety tests; does not contact any service. */
public final class ModSearchClientSelfTest {
    private ModSearchClientSelfTest() { }

    public static void main(String[] args) throws Exception {
        buildsEncodedOfficialSearchUrl();
        buildsOfficialLoaderAndVersionFacets();
        parsesOnlyValidModProjects();
        boundsAndCleansUntrustedDisplayText();
        capsResultCount();
        rejectsInvalidQueriesAndProjectIds();
    }

    private static void buildsEncodedOfficialSearchUrl() throws Exception {
        String url = ModSearchClient.searchAddress("create & fabric");
        check(url.startsWith("https://api.modrinth.com/v2/search?query=create+%26+fabric&"),
                "query must be encoded into the official HTTPS endpoint");
        check(url.contains("&limit=20&"), "search must keep the result count bounded");
        check(url.contains("facets=%5B%5B%22project_type%3Amod%22%5D%5D"),
                "search must filter for mods using the official API facet");
        check(url.endsWith("&index=relevance"), "search ordering should be deterministic");
    }

    private static void buildsOfficialLoaderAndVersionFacets() throws Exception {
        String url = ModSearchClient.searchAddress("create", "Fabric", "1.20.1");
        check(url.contains("facets=%5B%5B%22project_type%3Amod%22%5D%2C%5B%22categories%3Afabric%22%5D%2C%5B%22versions%3A1.20.1%22%5D%5D"),
                "loader and Minecraft version must be encoded as official Modrinth facets");
        expectIo(() -> ModSearchClient.searchAddress("create", "unknown-loader", "1.20.1"));
        expectIo(() -> ModSearchClient.searchAddress("create", "fabric&evil", "1.20.1"));
        expectIo(() -> ModSearchClient.searchAddress("create", "fabric", "1.20.1&evil=true"));
    }

    private static void parsesOnlyValidModProjects() throws Exception {
        String json = "{\"hits\":["
                + "{\"project_type\":\"mod\",\"project_id\":\"abc12345\",\"slug\":\"create-mod\",\"title\":\"Create\",\"description\":\"Mechanical mods\"},"
                + "{\"project_type\":\"modpack\",\"project_id\":\"pack0001\",\"slug\":\"pack\",\"title\":\"Pack\"},"
                + "{\"project_type\":\"mod\",\"project_id\":\"idonly01\",\"slug\":null,\"title\":\"Slugless project\"},"
                + "{\"project_type\":\"mod\",\"project_id\":\"https://evil.test\",\"slug\":\"evil\",\"title\":\"Bad ID\"}]}";
        List<ModSearchClient.ModProject> result = ModSearchClient.parseSearchResponse(json);
        check(result.size() == 2, "only well-formed mod projects should be returned, including nullable slugs");
        check("Create".equals(result.get(0).title), "title should be parsed");
        check("https://modrinth.com/mod/abc12345".equals(ModSearchClient.projectUrl(result.get(0))),
                "result navigation must use the fixed official host and stable project ID");
        check("https://modrinth.com/mod/idonly01".equals(ModSearchClient.projectUrl(result.get(1))),
                "a null vanity slug must not prevent navigation by project ID");
    }

    private static void boundsAndCleansUntrustedDisplayText() throws Exception {
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 500; i++) longText.append('x');
        String json = "{\"hits\":[{\"project_type\":\"mod\",\"project_id\":\"safe0001\","
                + "\"slug\":\"safe\",\"title\":\"A\\nB\",\"description\":\"" + longText + "\"}]}";
        ModSearchClient.ModProject project = ModSearchClient.parseSearchResponse(json).get(0);
        check(project.title.indexOf('\n') < 0, "line breaks must be cleaned from titles");
        check(project.description.length() <= 360, "description must be bounded");
        check(ModSearchClient.parseSearchResponse("{\"hits\":[]}").isEmpty(), "empty response should parse cleanly");
    }

    private static void capsResultCount() throws Exception {
        StringBuilder json = new StringBuilder("{\"hits\":[");
        for (int i = 0; i < 25; i++) {
            if (i > 0) json.append(',');
            json.append("{\"project_type\":\"mod\",\"project_id\":\"")
                    .append(String.format("%08d", i))
                    .append("\",\"title\":\"Mod\"}");
        }
        json.append("]}");
        check(ModSearchClient.parseSearchResponse(json.toString()).size() == 20,
                "response parsing must never return more than the client limit");
    }

    private static void rejectsInvalidQueriesAndProjectIds() throws Exception {
        expectIo(() -> ModSearchClient.searchAddress("  "));
        expectIo(() -> ModSearchClient.searchAddress("bad\nquery"));
        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < 101; i++) tooLong.append('a');
        expectIo(() -> ModSearchClient.searchAddress(tooLong.toString()));
        check(ModSearchClient.parseSearchResponse(
                "{\"hits\":[{\"project_type\":\"mod\",\"project_id\":\"..\",\"slug\":\"odd\",\"title\":\"x\"}]} ").isEmpty(),
                "invalid project IDs must be dropped");
        expectIo(() -> ModSearchClient.parseSearchResponse("{\"results\":[]}"));
        expectIo(() -> ModSearchClient.projectUrl(null));
    }

    private interface IoAction { void run() throws Exception; }
    private static void expectIo(IoAction action) throws Exception {
        try { action.run(); throw new AssertionError("expected invalid input to be rejected"); }
        catch (IOException expected) { }
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
