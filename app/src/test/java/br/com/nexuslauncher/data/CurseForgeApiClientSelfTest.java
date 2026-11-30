package br.com.nexuslauncher.data;

import java.io.IOException;
import java.util.List;

/** Offline contract/parser checks for official CurseForge API search behavior. */
public final class CurseForgeApiClientSelfTest {
    private CurseForgeApiClientSelfTest() { }

    public static void main(String[] args) throws Exception {
        usesDocumentedOfficialSearchContract();
        validatesApiKeysWithoutEmbeddingThemInUrls();
        if (args != null && args.length > 0 && "contract-only".equals(args[0])) {
            System.out.println("CurseForgeApiClientSelfTest contract-only: OK");
            return;
        }
        parsesOnlySafeProjectResults();
        boundsAndCleansResponseData();
        capsResultsAtPageSize();
        rejectsInvalidInputsAndUrls();
        System.out.println("CurseForgeApiClientSelfTest: OK");
    }

    private static void usesDocumentedOfficialSearchContract() throws Exception {
        String url = CurseForgeApiClient.searchAddress("Create & Fabric");
        check(url.startsWith("https://api.curseforge.com/v1/mods/search?gameId=432&classId=6&searchFilter=Create+%26+Fabric"),
                "use the official endpoint, Minecraft mods classId=6, and UTF-8 encoded searchFilter");
        check(url.endsWith("&index=0&pageSize=20"), "keep pagination bounded within documented maximum");
        check(CurseForgeApiClient.API_HOST.equals("api.curseforge.com"), "API host must be official and fixed");
    }

    private static void validatesApiKeysWithoutEmbeddingThemInUrls() throws Exception {
        check("test-only".equals(CurseForgeApiClient.validateApiKey(" test-only ")),
                "trim surrounding paste whitespace without altering key contents");
        expectIo(() -> CurseForgeApiClient.validateApiKey("bad key"));
        expectIo(() -> CurseForgeApiClient.validateApiKey(null));
        check(!CurseForgeApiClient.searchAddress("safe query").contains("test-only"),
                "API keys must never be query parameters");
    }

    private static void parsesOnlySafeProjectResults() throws Exception {
        String json = "{\"data\":["
                + "{\"id\":123,\"classId\":6,\"name\":\"Create\",\"slug\":\"create\",\"summary\":\"Automation mod\"},"
                + "{\"id\":124,\"name\":\"Invalid slug\",\"slug\":\"https://evil.test\"},"
                + "{\"id\":0,\"name\":\"Invalid id\",\"slug\":\"not-valid\"},"
                + "{\"id\":125,\"name\":\"Bad link chars\",\"slug\":\"bad/slug\"},"
                + "{\"id\":125.9,\"name\":\"Decimal id\",\"slug\":\"decimal\"},"
                + "{\"id\":\"126\",\"name\":\"String id\",\"slug\":\"string\"},"
                + "{\"id\":127,\"classId\":447,\"name\":\"Non-mod class\",\"slug\":\"modpack\"}]}";
        List<CurseForgeApiClient.ModProject> result = CurseForgeApiClient.parseSearchResponse(json);
        check(result.size() == 1, "reject entries with invalid IDs or unsafe slugs");
        check("Create".equals(result.get(0).title), "parse official project name");
        check("https://www.curseforge.com/minecraft/mc-mods/create".equals(
                CurseForgeApiClient.projectUrl(result.get(0))), "project link must use fixed official website host");
    }

    private static void boundsAndCleansResponseData() throws Exception {
        String json = "{\"data\":[{\"id\":100,\"name\":\"A\\nB\",\"slug\":\"safe-mod\",\"summary\":\"Summary\\ttext\"}]}";
        CurseForgeApiClient.ModProject project = CurseForgeApiClient.parseSearchResponse(json).get(0);
        check(project.title.indexOf('\n') < 0, "remove control characters from display names");
        check(project.description.indexOf('\t') < 0, "remove control characters from summaries");
        check(CurseForgeApiClient.parseSearchResponse("{\"data\":[]}").isEmpty(), "parse empty results");
        expectIo(() -> CurseForgeApiClient.parseSearchResponse("{\"data\":null}"));
    }

    private static void capsResultsAtPageSize() throws Exception {
        StringBuilder json = new StringBuilder("{\"data\":[");
        for (int i = 1; i <= 25; i++) {
            if (i > 1) json.append(',');
            json.append("{\"id\":").append(i).append(",\"name\":\"Mod\",\"slug\":\"mod-")
                    .append(i).append("\"}");
        }
        json.append("]}");
        check(CurseForgeApiClient.parseSearchResponse(json.toString()).size() == 20,
                "never expose more than the bounded API page size");
    }

    private static void rejectsInvalidInputsAndUrls() throws Exception {
        expectIo(() -> CurseForgeApiClient.searchAddress("  "));
        expectIo(() -> CurseForgeApiClient.searchAddress("bad\nquery"));
        expectIo(() -> CurseForgeApiClient.searchAddress(repeat('x', 101)));
        expectIo(() -> CurseForgeApiClient.validateApiKey(null));
        expectIo(() -> CurseForgeApiClient.validateApiKey("bad\nkey"));
        expectIo(() -> CurseForgeApiClient.projectUrl(null));
        check(CurseForgeApiClient.parseSearchResponse(
                "{\"data\":[{\"id\":2,\"name\":\"Invalid\",\"slug\":\"evil.test/path\"}]}").isEmpty(),
                "invalid remote slug must not produce a project link");
    }

    private static String repeat(char character, int count) {
        StringBuilder value = new StringBuilder(count);
        for (int i = 0; i < count; i++) value.append(character);
        return value.toString();
    }

    private interface IoAction { void run() throws Exception; }
    private static void expectIo(IoAction action) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("expected IOException");
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
