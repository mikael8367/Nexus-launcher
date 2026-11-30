package br.com.nexuslauncher.data;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;

/** Search-only client for the official Modrinth API. It never downloads mod files. */
public final class ModSearchClient {
    private static final String API_HOST = "api.modrinth.com";
    private static final String SEARCH_URL = "https://api.modrinth.com/v2/search";
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 12000;
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RESULTS = 20;
    private static final int MAX_QUERY_LENGTH = 100;

    private ModSearchClient() { }

    /** Makes one bounded HTTPS request to Modrinth's public API. */
    public static List<ModProject> search(String query) throws IOException {
        return search(query, null, null);
    }

    /** Searches mods optionally filtered by an official Modrinth loader and Minecraft version facet. */
    public static List<ModProject> search(String query, String loader, String gameVersion) throws IOException {
        String address = searchAddress(query, loader, gameVersion);
        HttpURLConnection connection = null;
        InputStream input = null;
        try {
            URLConnection raw = new URL(address).openConnection();
            if (!(raw instanceof HttpsURLConnection)
                    || !API_HOST.equalsIgnoreCase(raw.getURL().getHost())) {
                throw new IOException("Refusing a non-official Modrinth API address");
            }
            connection = (HttpsURLConnection) raw;
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "NexusLauncher/0.1.0 (mod search)");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300)
                throw new IOException("Modrinth respondeu HTTP " + status);
            int length = connection.getContentLength();
            if (length > MAX_RESPONSE_BYTES)
                throw new IOException("Resposta da busca excedeu o limite seguro");
            input = connection.getInputStream();
            return parseSearchResponse(decodeUtf8(readBounded(input, MAX_RESPONSE_BYTES)));
        } finally {
            if (input != null) try { input.close(); } catch (IOException ignored) { }
            if (connection != null) connection.disconnect();
        }
    }

    /** Package-private for deterministic tests; query values are encoded as UTF-8. */
    static String searchAddress(String query) throws IOException {
        return searchAddress(query, null, null);
    }

    /** Builds an official Modrinth search URL with optional loader and game-version facets. */
    static String searchAddress(String query, String loader, String gameVersion) throws IOException {
        String safe = validateQuery(query);
        String safeLoader = validateLoader(loader);
        String safeVersion = validateGameVersion(gameVersion);
        StringBuilder facets = new StringBuilder("[[\"project_type:mod\"]");
        if (safeLoader != null) facets.append(",[\"categories:").append(safeLoader).append("\"]");
        if (safeVersion != null) facets.append(",[\"versions:").append(safeVersion).append("\"]");
        facets.append(']');
        try {
            return SEARCH_URL + "?query=" + URLEncoder.encode(safe, "UTF-8")
                    + "&limit=" + MAX_RESULTS
                    + "&facets=" + URLEncoder.encode(facets.toString(), "UTF-8")
                    + "&index=relevance";
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IOException("UTF-8 is unavailable", impossible);
        }
    }

    private static String validateLoader(String loader) throws IOException {
        if (loader == null || loader.trim().isEmpty()) return null;
        String value = loader.trim().toLowerCase(java.util.Locale.US);
        if (!("fabric".equals(value) || "forge".equals(value) || "neoforge".equals(value)
                || "quilt".equals(value) || "liteloader".equals(value)))
            throw new IOException("Loader Modrinth inválido");
        return value;
    }

    private static String validateGameVersion(String gameVersion) throws IOException {
        if (gameVersion == null || gameVersion.trim().isEmpty()) return null;
        String value = gameVersion.trim();
        if (!value.matches("[0-9]+(?:\\.[0-9]+){1,3}"))
            throw new IOException("Versão do Minecraft inválida");
        return value;
    }

    static List<ModProject> parseSearchResponse(String json) throws IOException {
        if (json == null || json.length() > MAX_RESPONSE_BYTES)
            throw new IOException("Resposta da busca inválida ou muito grande");
        try {
            JSONObject root = new JSONObject(json);
            JSONArray hits = root.optJSONArray("hits");
            if (hits == null || hits.length() > 1000)
                throw new IOException("Resposta Modrinth sem lista de resultados válida");
            List<ModProject> result = new ArrayList<ModProject>(Math.min(hits.length(), MAX_RESULTS));
            for (int i = 0; i < hits.length() && result.size() < MAX_RESULTS; i++) {
                JSONObject hit = hits.optJSONObject(i);
                if (hit == null || !"mod".equals(hit.optString("project_type", ""))) continue;
                String projectId = hit.optString("project_id", "");
                String title = cleanText(hit.optString("title", ""), 120);
                if (!projectId.matches("[A-Za-z0-9]{8}") || title.isEmpty()) continue;
                // Search results may have a null slug; links use the stable API ID instead.
                String slug = hit.isNull("slug") ? "" : bounded(hit.optString("slug", ""), 64);
                String description = cleanText(hit.optString("description", ""), 360);
                result.add(new ModProject(projectId, slug, title, description));
            }
            return Collections.unmodifiableList(result);
        } catch (JSONException error) {
            throw new IOException("Não foi possível interpretar a resposta do Modrinth", error);
        }
    }

    /** Builds a stable official Modrinth project URL from its base62 project ID. */
    public static String projectUrl(ModProject project) throws IOException {
        if (project == null || project.projectId == null
                || !project.projectId.matches("[A-Za-z0-9]{8}"))
            throw new IOException("Identificador de projeto inválido");
        return "https://modrinth.com/mod/" + project.projectId;
    }

    private static String validateQuery(String query) throws IOException {
        if (query == null) throw new IOException("Digite o nome de um mod para buscar");
        String value = query.trim();
        if (value.isEmpty() || value.length() > MAX_QUERY_LENGTH)
            throw new IOException("A busca deve ter entre 1 e 100 caracteres");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c)) throw new IOException("A busca contém caracteres inválidos");
        }
        return value;
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(8192);
        byte[] buffer = new byte[4096];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > maxBytes - total) throw new IOException("Resposta da busca excedeu o limite seguro");
            output.write(buffer, 0, count);
            total += count;
        }
        return output.toByteArray();
    }

    private static String decodeUtf8(byte[] bytes) throws IOException {
        try {
            return java.nio.charset.Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException error) {
            throw new IOException("Resposta Modrinth não está em UTF-8 válido", error);
        }
    }

    private static String bounded(String value, int limit) {
        if (value == null) return "";
        return value.length() <= limit ? value : value.substring(0, limit);
    }

    private static String cleanText(String value, int limit) {
        if (value == null) return "";
        StringBuilder clean = new StringBuilder(Math.min(value.length(), limit));
        boolean previousSpace = false;
        for (int i = 0; i < value.length() && clean.length() < limit; i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c)) {
                if (!previousSpace && clean.length() > 0) clean.append(' ');
                previousSpace = true;
            } else {
                clean.append(c);
                previousSpace = Character.isWhitespace(c);
            }
        }
        return clean.toString().trim();
    }

    public static final class ModProject {
        public final String projectId;
        public final String slug;
        public final String title;
        public final String description;

        private ModProject(String projectId, String slug, String title, String description) {
            this.projectId = projectId;
            this.slug = slug;
            this.title = title;
            this.description = description;
        }
    }
}
