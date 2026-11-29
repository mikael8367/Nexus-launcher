package br.com.nexuslauncher.accounts.ely;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Official Ely.by Yggdrasil-compatible launcher authentication client.
 * All methods are synchronous: call them on a worker thread, never the Android UI thread.
 * Passwords are used only for the request and are never retained by this class.
 */
public final class ElyByAuthClient {
    private static final String BASE = "https://authserver.ely.by";
    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** First attempt without a code returns AuthResult.isTwoFactorRequired(); retry with TOTP. */
    public AuthResult authenticate(String usernameOrEmail, char[] password, String totp,
                                   String clientToken) throws ElyByException {
        requireText(usernameOrEmail, "Informe seu e-mail ou nome de usuário.", 320);
        if (password == null || password.length == 0) throw new IllegalArgumentException("Informe sua senha.");
        requireToken(clientToken);
        if (totp != null && !totp.trim().isEmpty() && (totp.trim().length() > 64 || containsControl(totp)))
            throw new IllegalArgumentException("Código de autenticação inválido.");

        JSONObject body = new JSONObject();
        try {
            body.put("username", usernameOrEmail.trim());
            StringBuilder secret = new StringBuilder(password.length + (totp == null ? 0 : totp.length()) + 1);
            for (char c : password) secret.append(c);
            String code = totp == null ? "" : totp.trim();
            if (!code.isEmpty()) secret.append(':').append(code);
            body.put("password", secret.toString());
            body.put("clientToken", clientToken);
            body.put("requestUser", true);
            // Best-effort wipe temporary mutable copy; Java's JSON/string internals are immutable.
            for (int i = 0; i < secret.length(); i++) secret.setCharAt(i, '\0');
        } catch (JSONException e) {
            throw new ElyByException(ElyByException.Kind.PROTOCOL, "Não foi possível preparar a autenticação.", 0, null, e);
        }

        Response response = post("/auth/authenticate", body);
        if (isTwoFactorPrompt(response)) return AuthResult.twoFactorRequired();
        if (response.status < 200 || response.status >= 300) throw error(response, "Não foi possível entrar na conta Ely.by.");
        try {
            JSONObject json = new JSONObject(response.body);
            String token = requiredString(json, "accessToken");
            String returnedClientToken = requiredString(json, "clientToken");
            if (!clientToken.equals(returnedClientToken)) throw protocol("O servidor retornou um clientToken inesperado.");
            JSONObject selected = json.optJSONObject("selectedProfile");
            if (selected == null) throw protocol("A conta não retornou um perfil Minecraft selecionado.");
            Profile profile = parseProfile(selected);
            List<Profile> available = parseProfiles(json.optJSONArray("availableProfiles"));
            return AuthResult.success(new Session(token, clientToken, profile), available);
        } catch (JSONException e) {
            throw new ElyByException(ElyByException.Kind.PROTOCOL, "Resposta de autenticação Ely.by inválida.", response.status, null, e);
        }
    }

    /** Exchanges a still-valid access token for a refreshed one; persist the returned session. */
    public Session refresh(Session oldSession) throws ElyByException {
        if (oldSession == null) throw new IllegalArgumentException("Sessão ausente.");
        JSONObject body = new JSONObject();
        try {
            body.put("accessToken", oldSession.accessToken);
            body.put("clientToken", oldSession.clientToken);
            body.put("requestUser", true);
        } catch (JSONException e) {
            throw new ElyByException(ElyByException.Kind.PROTOCOL, "Não foi possível preparar a renovação.", 0, null, e);
        }
        Response response = post("/auth/refresh", body);
        if (response.status < 200 || response.status >= 300) throw error(response, "A sessão expirou; entre novamente.");
        try {
            JSONObject json = new JSONObject(response.body);
            String token = requiredString(json, "accessToken");
            String client = requiredString(json, "clientToken");
            if (!oldSession.clientToken.equals(client)) throw protocol("O servidor retornou um clientToken inesperado.");
            JSONObject selected = json.optJSONObject("selectedProfile");
            Profile profile = selected == null ? oldSession.profile : parseProfile(selected);
            return new Session(token, client, profile);
        } catch (JSONException e) {
            throw new ElyByException(ElyByException.Kind.PROTOCOL, "Resposta de renovação Ely.by inválida.", response.status, null, e);
        }
    }

    /** Returns true only for HTTP success; false means the token is invalid/expired. */
    public boolean validate(Session session) throws ElyByException {
        if (session == null) throw new IllegalArgumentException("Sessão ausente.");
        JSONObject body = new JSONObject();
        try { body.put("accessToken", session.accessToken); }
        catch (JSONException e) { throw protocol("Não foi possível preparar a validação."); }
        Response response = post("/auth/validate", body);
        if (response.status >= 200 && response.status < 300) return true;
        if (response.status == 400 || response.status == 401 || response.status == 403) return false;
        throw error(response, "Não foi possível validar a sessão Ely.by.");
    }

    /** Revoke this launcher's token; call before deleting the locally stored session. */
    public void invalidate(Session session) throws ElyByException {
        if (session == null) return;
        JSONObject body = new JSONObject();
        try {
            body.put("accessToken", session.accessToken);
            body.put("clientToken", session.clientToken);
        } catch (JSONException e) { throw protocol("Não foi possível preparar o encerramento da sessão."); }
        Response response = post("/auth/invalidate", body);
        if (response.status < 200 || response.status >= 300) throw error(response, "Não foi possível encerrar a sessão Ely.by.");
    }

    public static String newClientToken() { return UUID.randomUUID().toString(); }

    private static Response post(String path, JSONObject payload) throws ElyByException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(BASE + path).openConnection();
            connection.setRequestMethod("POST");
            // Never follow a redirect: credentials/tokens must stay on the documented TLS origin.
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setDoOutput(true);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] request = payload.toString().getBytes(UTF8);
            connection.setFixedLengthStreamingMode(request.length);
            OutputStream out = connection.getOutputStream();
            try { out.write(request); out.flush(); } finally { out.close(); }
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            return new Response(status, input == null ? "" : readLimited(input));
        } catch (IOException e) {
            throw new ElyByException(ElyByException.Kind.NETWORK, "Falha de conexão com Ely.by. Verifique a internet e tente novamente.", 0, null, e);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readLimited(InputStream input) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0, count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_RESPONSE_BYTES) throw new IOException("Resposta Ely.by excedeu o limite.");
                out.write(buffer, 0, count);
            }
            return new String(out.toByteArray(), UTF8);
        } finally { input.close(); }
    }

    private static boolean isTwoFactorPrompt(Response response) {
        if (response.status != 401) return false;
        try {
            JSONObject json = new JSONObject(response.body);
            String message = json.optString("errorMessage", "").toLowerCase(java.util.Locale.ROOT);
            return message.contains("account protected with two factor auth");
        } catch (JSONException ignored) { return false; }
    }

    private static ElyByException error(Response response, String fallback) {
        String message = fallback;
        String code = null;
        try {
            JSONObject json = new JSONObject(response.body);
            code = json.optString("error", null);
            String detail = json.optString("errorMessage", "");
            if (response.status == 401 && detail.toLowerCase(java.util.Locale.ROOT).contains("invalid email or password"))
                message = "E-mail, senha ou código de autenticação incorreto.";
            else if (response.status == 401 || response.status == 403)
                message = "A autenticação foi recusada pela Ely.by. Confira os dados e o código de verificação.";
            else if (response.status == 404) message = "O serviço Ely.by não encontrou essa operação.";
            else if (response.status >= 500) message = "O serviço Ely.by está indisponível no momento.";
        } catch (JSONException ignored) {
            if (response.status >= 500) message = "O serviço Ely.by está indisponível no momento.";
        }
        ElyByException.Kind kind = response.status == 401 || response.status == 403
                ? ElyByException.Kind.AUTHENTICATION : ElyByException.Kind.PROTOCOL;
        return new ElyByException(kind, message, response.status, code, null);
    }

    private static Profile parseProfile(JSONObject json) throws JSONException, ElyByException {
        String id = requiredString(json, "id");
        String name = requiredString(json, "name");
        String normalized = id.replace("-", "");
        if (!(id.matches("(?i)[0-9a-f]{32}") || id.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
            throw protocol("A Ely.by retornou um UUID de perfil inválido.");
        if (!name.matches("[A-Za-z0-9_]{1,16}")) throw protocol("A Ely.by retornou um nome de perfil inválido.");
        String dashed = normalized.substring(0, 8) + "-" + normalized.substring(8, 12) + "-" + normalized.substring(12, 16)
                + "-" + normalized.substring(16, 20) + "-" + normalized.substring(20);
        return new Profile(dashed.toLowerCase(java.util.Locale.ROOT), normalized.toLowerCase(java.util.Locale.ROOT), name);
    }

    private static List<Profile> parseProfiles(JSONArray array) throws JSONException, ElyByException {
        if (array == null) return Collections.emptyList();
        List<Profile> profiles = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item != null) profiles.add(parseProfile(item));
        }
        return Collections.unmodifiableList(profiles);
    }

    private static String requiredString(JSONObject json, String key) throws ElyByException {
        String value = json.optString(key, "");
        if (value.isEmpty() || "null".equals(value)) throw protocol("A resposta Ely.by não contém " + key + ".");
        return value;
    }

    private static void requireToken(String value) {
        requireText(value, "Identificador de cliente ausente.", 128);
    }
    private static void requireText(String value, String message, int max) {
        if (value == null || value.trim().isEmpty() || value.length() > max || containsControl(value))
            throw new IllegalArgumentException(message);
    }
    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i))) return true;
        return false;
    }
    private static ElyByException protocol(String message) {
        return new ElyByException(ElyByException.Kind.PROTOCOL, message, 0, null, null);
    }

    private static final class Response {
        final int status; final String body;
        Response(int status, String body) { this.status = status; this.body = body; }
    }

    public static final class AuthResult {
        private final boolean twoFactorRequired;
        private final Session session;
        private final List<Profile> profiles;
        private AuthResult(boolean required, Session session, List<Profile> profiles) {
            this.twoFactorRequired = required; this.session = session; this.profiles = profiles;
        }
        static AuthResult twoFactorRequired() { return new AuthResult(true, null, Collections.<Profile>emptyList()); }
        static AuthResult success(Session session, List<Profile> profiles) { return new AuthResult(false, session, profiles); }
        public boolean isTwoFactorRequired() { return twoFactorRequired; }
        public Session getSession() { return session; }
        public List<Profile> getAvailableProfiles() { return profiles; }
    }

    public static final class Profile {
        public final String uuid;       // canonical UUID with hyphens
        public final String uuidNoDashes;
        public final String name;
        Profile(String uuid, String uuidNoDashes, String name) { this.uuid = uuid; this.uuidNoDashes = uuidNoDashes; this.name = name; }
    }

    /** Contains a bearer credential: do not log, expose to UI, or send to another host. */
    public static final class Session {
        private final String accessToken;
        private final String clientToken;
        public final Profile profile;
        Session(String accessToken, String clientToken, Profile profile) {
            this.accessToken = accessToken; this.clientToken = clientToken; this.profile = profile;
        }
        public String getAccessToken() { return accessToken; }
        public String getClientToken() { return clientToken; }
    }
}
