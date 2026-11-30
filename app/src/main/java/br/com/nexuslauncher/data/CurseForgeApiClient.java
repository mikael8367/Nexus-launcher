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

/** Search-only client for CurseForge's documented official API. Does not download or install mods. */
public final class CurseForgeApiClient {
    static final String API_HOST = "api.curseforge.com";
    private static final String SEARCH_ENDPOINT = "https://api.curseforge.com/v1/mods/search";
    private static final int MINECRAFT_GAME_ID = 432;
    private static final int MINECRAFT_MOD_CLASS_ID = 6;
    private static final int PAGE_SIZE = 20;
    private static final int MAX_QUERY_LENGTH = 100;
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 12000;

    private CurseForgeApiClient() { }

    /** Requests only the official CurseForge API host using the API key as the documented header. */
    public static List<ModProject> search(String query, String apiKey) throws IOException {
        String address = searchAddress(query);
        String key = validateApiKey(apiKey);
        HttpURLConnection connection = null;
        InputStream input = null;
        try {
            URLConnection raw = new URL(address).openConnection();
            if (!(raw instanceof HttpsURLConnection) || !API_HOST.equalsIgnoreCase(raw.getURL().getHost()))
                throw new IOException("Refusing a non-official CurseForge API address");
            connection = (HttpsURLConnection) raw;
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("x-api-key", key);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300)
                throw new IOException(httpStatusMessage(status));
            int length = connection.getContentLength();
            if (length > MAX_RESPONSE_BYTES) throw new IOException("Resposta da busca excedeu o limite seguro");
            input = connection.getInputStream();
            return parseSearchResponse(decodeUtf8(readBounded(input, MAX_RESPONSE_BYTES)));
        } finally {
            if (input != null) try { input.close(); } catch (IOException ignored) { }
            if (connection != null) connection.disconnect();
        }
    }

    /** Official GET /v1/mods/search parameters with Minecraft game and mod-class filters. */
    static String searchAddress(String query) throws IOException {
        String safe = validateQuery(query);
        try {
            return SEARCH_ENDPOINT + "?gameId=" + MINECRAFT_GAME_ID
                    + "&classId=" + MINECRAFT_MOD_CLASS_ID
                    + "&searchFilter=" + URLEncoder.encode(safe, "UTF-8")
                    + "&index=0&pageSize=" + PAGE_SIZE;
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IOException("UTF-8 is unavailable", impossible);
        }
    }

    static List<ModProject> parseSearchResponse(String json) throws IOException {
        if (json == null || json.length() > MAX_RESPONSE_BYTES)
            throw new IOException("Resposta da busca inválida ou muito grande");
        try {
            JSONObject root = new JSONObject(json);
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() > 1000)
                throw new IOException("Resposta CurseForge sem lista de resultados válida");
            List<ModProject> results = new ArrayList<ModProject>(Math.min(data.length(), PAGE_SIZE));
            for (int i = 0; i < data.length() && results.size() < PAGE_SIZE; i++) {
                JSONObject entry = data.optJSONObject(i);
                if (entry == null) continue;
                long id = positiveInteger(entry.opt("id"));
                String title = cleanText(entry.optString("name", ""), 120);
                String slug = entry.optString("slug", "");
                boolean hasClassId = entry.has("classId") && !entry.isNull("classId");
                if (id <= 0 || (hasClassId && positiveInteger(entry.opt("classId")) != 6)
                        || title.length() == 0
                        || !slug.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,199}")) continue;
                String summary = cleanText(entry.optString("summary", ""), 360);
                results.add(new ModProject(id, slug, title, summary));
            }
            return Collections.unmodifiableList(results);
        } catch (JSONException error) {
            throw new IOException("Não foi possível interpretar a resposta do CurseForge", error);
        }
    }

    /** Accept only integral JSON numbers; optLong() would truncate decimals and coerce strings. */
    private static long positiveInteger(Object value) {
        if (!(value instanceof Number)) return -1L;
        String text = value.toString();
        if (!text.matches("[1-9][0-9]{0,18}")) return -1L;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException invalid) {
            return -1L;
        }
    }

    /** Builds links from a constrained slug on the fixed official CurseForge web host. */
    public static String projectUrl(ModProject project) throws IOException {
        if (project == null || project.id <= 0 || project.slug == null
                || !project.slug.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,199}"))
            throw new IOException("Identificador de projeto inválido");
        return "https://www.curseforge.com/minecraft/mc-mods/" + project.slug;
    }

    public static String validateApiKey(String apiKey) throws IOException {
        if (apiKey == null) throw new IOException("Configure sua chave oficial CurseForge primeiro");
        String value = apiKey.trim();
        if (value.length() == 0 || value.length() > 4096)
            throw new IOException("Chave CurseForge vazia ou inválida");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7e) throw new IOException("Chave CurseForge inválida");
        }
        return value;
    }

    private static String validateQuery(String query) throws IOException {
        if (query == null) throw new IOException("Digite o nome de um mod para buscar");
        String value = query.trim();
        if (value.length() == 0 || value.length() > MAX_QUERY_LENGTH)
            throw new IOException("A busca deve ter entre 1 e 100 caracteres");
        for (int i = 0; i < value.length(); i++)
            if (Character.isISOControl(value.charAt(i))) throw new IOException("A busca contém caracteres inválidos");
        return value;
    }

    private static String httpStatusMessage(int status) {
        if (status == 401 || status == 403) return "CurseForge recusou a chave ou ela não tem permissão (HTTP " + status + ")";
        if (status == 429) return "Limite temporário de buscas CurseForge atingido (HTTP 429)";
        return "Busca CurseForge indisponível (HTTP " + status + ")";
    }

    private static byte[] readBounded(InputStream input, int maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(8192);
        byte[] buffer = new byte[4096];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > maximum - total) throw new IOException("Resposta da busca excedeu o limite seguro");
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
            throw new IOException("Resposta CurseForge não está em UTF-8 válido", error);
        }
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

    private static String boundedError(String value) {
        return value == null ? "" : value.substring(0, Math.min(value.length(), 90));
    }

    public static final class ModProject {
        public final long id;
        public final String slug;
        public final String title;
        public final String description;

        private ModProject(long id, String slug, String title, String description) {
            this.id = id;
            this.slug = slug;
            this.title = title;
            this.description = description;
        }
    }
}
