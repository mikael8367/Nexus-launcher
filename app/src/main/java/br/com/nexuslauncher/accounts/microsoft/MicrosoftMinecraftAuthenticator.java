package br.com.nexuslauncher.accounts.microsoft;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/**
 * Microsoft consumer-account device-code authentication for Minecraft: Java Edition.
 *
 * This class is a backend only: the UI must display DeviceCode.userCode and open
 * DeviceCode.verificationUri (or let the user open it themselves), then call
 * authenticate(). Never collect a Microsoft password in the launcher. Supply a
 * client ID registered for this public/native application; there is deliberately
 * no client secret and no built-in/shared client ID.
 *
 * Calls are synchronous. Run them off the Android main thread. Tokens are kept
 * only in the returned in-memory object; this class does not persist or log them.
 */
public final class MicrosoftMinecraftAuthenticator {
    private static final String TENANT = "consumers";
    private static final String OAUTH_ROOT = "https://login.microsoftonline.com/consumers/oauth2/v2.0/";
    private static final String DEVICE_CODE_URL = OAUTH_ROOT + "devicecode";
    private static final String TOKEN_URL = OAUTH_ROOT + "token";
    private static final String XBL_URL = "https://user.auth.xboxlive.com/user/authenticate";
    private static final String XSTS_URL = "https://xsts.auth.xboxlive.com/xsts/authorize";
    private static final String MC_LOGIN_URL = "https://api.minecraftservices.com/authentication/login_with_xbox";
    private static final String MC_ENTITLEMENTS_URL = "https://api.minecraftservices.com/entitlements/mcstore";
    private static final String MC_PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile";
    private static final String OAUTH_SCOPE = "XboxLive.signin offline_access";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final String DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code";
    private static final String REFRESH_GRANT = "refresh_token";

    private final String clientId;

    /** @param publicClientId Application/client ID from the launcher owner's registration. */
    public MicrosoftMinecraftAuthenticator(String publicClientId) {
        if (publicClientId == null || !publicClientId.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Configure um client ID público válido do Microsoft Entra.");
        }
        this.clientId = publicClientId;
    }

    /** Start device authorization only in response to an explicit sign-in action. */
    public DeviceCode beginDeviceAuthorization() throws IOException {
        JSONObject response = postForm(DEVICE_CODE_URL, form(
                "client_id", clientId,
                "scope", OAUTH_SCOPE,
                "mkt", "pt-BR"));
        try {
            String deviceCode = requiredString(response, "device_code");
            String userCode = requiredString(response, "user_code");
            String verificationUri = requiredString(response, "verification_uri");
            validateVerificationUri(verificationUri);
            long expires = response.getLong("expires_in");
            long interval = response.optLong("interval", 5L);
            if (expires < 1 || expires > 3600 || interval < 1 || interval > 60) {
                throw new AuthException("Resposta de autorização Microsoft fora dos limites esperados.");
            }
            return new DeviceCode(deviceCode, userCode, verificationUri, expires, interval);
        } catch (JSONException e) {
            throw new AuthException("Resposta incompleta ao iniciar a autorização Microsoft.", e);
        }
    }

    /** Poll the device flow, then authenticate Xbox/XSTS and retrieve Java entitlements/profile. */
    public MinecraftAccount authenticate(DeviceCode code) throws IOException {
        if (code == null) throw new IllegalArgumentException("Código de dispositivo ausente.");
        OAuthTokens tokens = pollForTokens(code);
        return authenticateMinecraft(tokens);
    }

    /** Exchange an OAuth refresh token and repeat Xbox/Minecraft authentication. */
    public MinecraftAccount refresh(String microsoftRefreshToken) throws IOException {
        if (microsoftRefreshToken == null || microsoftRefreshToken.trim().isEmpty()) {
            throw new IllegalArgumentException("Refresh token ausente.");
        }
        JSONObject response = postForm(TOKEN_URL, form(
                "grant_type", REFRESH_GRANT,
                "client_id", clientId,
                "scope", OAUTH_SCOPE,
                "refresh_token", microsoftRefreshToken));
        return authenticateMinecraft(parseOAuthTokens(response, microsoftRefreshToken));
    }

    private OAuthTokens pollForTokens(DeviceCode code) throws IOException {
        long deadlineNanos = System.nanoTime() + code.expiresInSeconds * 1000000000L;
        long intervalSeconds = code.intervalSeconds;
        while (true) {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0) throw new AuthException("O código de autorização expirou. Inicie um novo login.");
            long sleepMillis = Math.min(intervalSeconds * 1000L, Math.max(1L, remaining / 1000000L));
            try {
                Thread.sleep(sleepMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AuthException("Autorização Microsoft cancelada.", e);
            }
            if (System.nanoTime() >= deadlineNanos) throw new AuthException("O código de autorização expirou. Inicie um novo login.");

            JSONObject response;
            try {
                response = postForm(TOKEN_URL, form(
                        "grant_type", DEVICE_GRANT,
                        "client_id", clientId,
                        "device_code", code.deviceCode));
            } catch (AuthException e) {
                if ("authorization_pending".equals(e.getOAuthError())) continue;
                if ("slow_down".equals(e.getOAuthError())) {
                    intervalSeconds += 5L;
                    continue;
                }
                if ("authorization_declined".equals(e.getOAuthError())) throw new AuthException("O login Microsoft foi recusado.", e);
                if ("expired_token".equals(e.getOAuthError()) || "bad_verification_code".equals(e.getOAuthError())) {
                    throw new AuthException("O código Microsoft expirou ou não é válido. Inicie um novo login.", e);
                }
                throw e;
            }
            return parseOAuthTokens(response, null);
        }
    }

    private MinecraftAccount authenticateMinecraft(OAuthTokens oauth) throws IOException {
        JSONObject xblBody = new JSONObject();
        JSONObject xblProperties = new JSONObject();
        put(xblProperties, "AuthMethod", "RPS");
        put(xblProperties, "SiteName", "user.auth.xboxlive.com");
        put(xblProperties, "RpsTicket", "d=" + oauth.accessToken);
        put(xblBody, "Properties", xblProperties);
        put(xblBody, "RelyingParty", "http://auth.xboxlive.com");
        put(xblBody, "TokenType", "JWT");
        JSONObject xbl = postJson(XBL_URL, xblBody);
        String xblToken = requiredString(xbl, "Token");
        String userHash = firstXuiString(xbl, "uhs");

        JSONObject xstsBody = new JSONObject();
        JSONObject xstsProperties = new JSONObject();
        JSONArray userTokens = new JSONArray();
        userTokens.put(xblToken);
        put(xstsProperties, "SandboxId", "RETAIL");
        put(xstsProperties, "UserTokens", userTokens);
        put(xstsBody, "Properties", xstsProperties);
        put(xstsBody, "RelyingParty", "rp://api.minecraftservices.com/");
        put(xstsBody, "TokenType", "JWT");
        JSONObject xsts = postJson(XSTS_URL, xstsBody);
        String xstsToken = requiredString(xsts, "Token");
        // The Xbox user hash is taken from XBL, and must correspond to this XSTS identity.
        String xstsUserHash = firstXuiString(xsts, "uhs");
        if (!userHash.equals(xstsUserHash)) throw new AuthException("A identidade Xbox retornada não corresponde à sessão iniciada.");

        JSONObject mcLogin = new JSONObject();
        put(mcLogin, "identityToken", "XBL3.0 x=" + userHash + ";" + xstsToken);
        JSONObject mcAuth = postJson(MC_LOGIN_URL, mcLogin);
        String mcAccessToken = requiredString(mcAuth, "access_token");
        long mcExpires = mcAuth.optLong("expires_in", 0L);
        if (mcExpires < 1 || mcExpires > 7L * 24L * 3600L) throw new AuthException("Expiração do token Minecraft inválida.");

        JSONObject entitlements = getJson(MC_ENTITLEMENTS_URL, mcAccessToken);
        boolean ownsJava = hasJavaEntitlement(entitlements);
        JSONObject profile = getJson(MC_PROFILE_URL, mcAccessToken);
        String rawUuid = requiredString(profile, "id").toLowerCase(Locale.ROOT);
        String username = requiredString(profile, "name");
        String canonicalUuid = canonicalUuid(rawUuid);
        return new MinecraftAccount(oauth.accessToken, oauth.refreshToken, mcAccessToken,
                canonicalUuid, username, ownsJava, mcExpires);
    }

    private JSONObject postForm(String endpoint, String encodedForm) throws IOException {
        byte[] body = encodedForm.getBytes(StandardCharsets.UTF_8);
        return request(endpoint, "POST", body, "application/x-www-form-urlencoded; charset=UTF-8", null);
    }

    private JSONObject postJson(String endpoint, JSONObject body) throws IOException {
        return request(endpoint, "POST", body.toString().getBytes(StandardCharsets.UTF_8), "application/json; charset=UTF-8", null);
    }

    private JSONObject getJson(String endpoint, String bearerToken) throws IOException {
        return request(endpoint, "GET", null, null, bearerToken);
    }

    private JSONObject request(String endpoint, String method, byte[] body, String contentType, String bearerToken) throws IOException {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(endpoint);
            if (!"https".equalsIgnoreCase(url.getProtocol())) throw new AuthException("Conexão não segura recusada.");
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod(method);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "NexusLauncher/0.1.0");
            if (contentType != null) connection.setRequestProperty("Content-Type", contentType);
            if (bearerToken != null) connection.setRequestProperty("Authorization", "Bearer " + bearerToken);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                OutputStream output = connection.getOutputStream();
                try { output.write(body); } finally { output.close(); }
            }
            int status = connection.getResponseCode();
            InputStream input = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            String responseText = input == null ? "{}" : readBounded(input);
            JSONObject response;
            try { response = new JSONObject(responseText); }
            catch (JSONException e) {
                throw new AuthException("Servidor de autenticação retornou resposta inválida (HTTP " + status + ").", status, null, null, e);
            }
            if (status < 200 || status >= 300) {
                String oauthError = response.optString("error", null);
                Long xErr = response.has("XErr") ? response.optLong("XErr") : null;
                throw new AuthException(safeServerMessage(status, oauthError, xErr), status, oauthError, xErr, null);
            }
            return response;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readBounded(InputStream input) throws IOException {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_RESPONSE_BYTES) throw new AuthException("Resposta do servidor excede o limite permitido.");
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        } finally { input.close(); }
    }

    private static String form(String... pairs) throws IOException {
        if ((pairs.length & 1) != 0) throw new IllegalArgumentException("Campos de formulário inválidos.");
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            if (i > 0) result.append('&');
            result.append(URLEncoder.encode(pairs[i], "UTF-8"));
            result.append('=');
            result.append(URLEncoder.encode(pairs[i + 1], "UTF-8"));
        }
        return result.toString();
    }

    private static OAuthTokens parseOAuthTokens(JSONObject response, String previousRefreshToken) throws IOException {
        String access = requiredString(response, "access_token");
        String refresh = response.optString("refresh_token", previousRefreshToken);
        if (refresh == null || refresh.length() == 0) throw new AuthException("A Microsoft não retornou refresh token; entre novamente para continuar.");
        return new OAuthTokens(access, refresh);
    }

    private static boolean hasJavaEntitlement(JSONObject response) throws IOException {
        JSONArray items = response.optJSONArray("items");
        if (items == null) throw new AuthException("Resposta de licenças Minecraft inválida.");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String name = item.optString("name", "");
            if ("game_minecraft".equals(name) || "product_minecraft".equals(name)) return true;
        }
        return false;
    }

    private static String firstXuiString(JSONObject response, String field) throws IOException {
        try {
            JSONArray xui = response.getJSONObject("DisplayClaims").getJSONArray("xui");
            if (xui.length() < 1) throw new AuthException("Resposta Xbox sem identidade de usuário.");
            return requiredString(xui.getJSONObject(0), field);
        } catch (JSONException e) { throw new AuthException("Resposta de identidade Xbox inválida.", e); }
    }

    private static String canonicalUuid(String uuid) throws IOException {
        if (uuid == null || !uuid.matches("(?i)[0-9a-f]{32}")) throw new AuthException("UUID de perfil Minecraft inválido.");
        String dashed = uuid.substring(0, 8) + "-" + uuid.substring(8, 12) + "-" + uuid.substring(12, 16)
                + "-" + uuid.substring(16, 20) + "-" + uuid.substring(20);
        try { return UUID.fromString(dashed).toString(); }
        catch (IllegalArgumentException e) { throw new AuthException("UUID de perfil Minecraft inválido.", e); }
    }

    private static void validateVerificationUri(String value) throws IOException {
        try {
            URI uri = new URI(value);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean approvedHost = "microsoft.com".equals(host) || "www.microsoft.com".equals(host)
                    || "login.microsoftonline.com".equals(host);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !approvedHost || uri.getUserInfo() != null || uri.getPort() != -1) {
                throw new AuthException("Endereço de verificação Microsoft inesperado; não abra este link.");
            }
        } catch (java.net.URISyntaxException e) { throw new AuthException("Endereço de verificação inválido.", e); }
    }

    private static String requiredString(JSONObject object, String key) throws IOException {
        String value = object.optString(key, null);
        if (value == null || value.trim().isEmpty() || "null".equals(value)) throw new AuthException("Resposta do serviço sem o campo obrigatório '" + key + "'.");
        return value;
    }

    private static void put(JSONObject object, String key, Object value) throws IOException {
        try { object.put(key, value); }
        catch (JSONException e) { throw new AuthException("Não foi possível preparar a solicitação de autenticação.", e); }
    }

    private static String safeServerMessage(int status, String oauthError, Long xErr) {
        if (xErr != null && xErr.longValue() != 0L) return "Xbox recusou a autenticação (código XErr " + xErr + ", HTTP " + status + ").";
        if (oauthError != null && oauthError.matches("[A-Za-z0-9_.-]{1,80}")) return "Autenticação recusada pelo serviço (" + oauthError + ", HTTP " + status + ").";
        return "Falha na autenticação (HTTP " + status + ").";
    }

    private static final class OAuthTokens {
        final String accessToken;
        final String refreshToken;
        OAuthTokens(String accessToken, String refreshToken) { this.accessToken = accessToken; this.refreshToken = refreshToken; }
    }

    /** Safe-to-display authorization details; deviceCode itself is never exposed. */
    public static final class DeviceCode {
        private final String deviceCode;
        private final String userCode;
        private final String verificationUri;
        private final long expiresInSeconds;
        private final long intervalSeconds;
        private DeviceCode(String deviceCode, String userCode, String verificationUri, long expiresInSeconds, long intervalSeconds) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.verificationUri = verificationUri;
            this.expiresInSeconds = expiresInSeconds;
            this.intervalSeconds = intervalSeconds;
        }
        public String getUserCode() { return userCode; }
        public String getVerificationUri() { return verificationUri; }
        public long getExpiresInSeconds() { return expiresInSeconds; }
        public long getPollingIntervalSeconds() { return intervalSeconds; }
    }

    /** Authenticated Java profile plus in-memory tokens. Treat token getters as secrets. */
    public static final class MinecraftAccount {
        private final String microsoftAccessToken;
        private final String microsoftRefreshToken;
        private final String minecraftAccessToken;
        private final String uuid;
        private final String username;
        private final boolean hasJavaEntitlement;
        private final long minecraftTokenExpiresInSeconds;
        private MinecraftAccount(String microsoftAccessToken, String microsoftRefreshToken, String minecraftAccessToken,
                                 String uuid, String username, boolean hasJavaEntitlement, long minecraftTokenExpiresInSeconds) {
            this.microsoftAccessToken = microsoftAccessToken;
            this.microsoftRefreshToken = microsoftRefreshToken;
            this.minecraftAccessToken = minecraftAccessToken;
            this.uuid = uuid;
            this.username = username;
            this.hasJavaEntitlement = hasJavaEntitlement;
            this.minecraftTokenExpiresInSeconds = minecraftTokenExpiresInSeconds;
        }
        public String getMicrosoftAccessToken() { return microsoftAccessToken; }
        public String getMicrosoftRefreshToken() { return microsoftRefreshToken; }
        public String getMinecraftAccessToken() { return minecraftAccessToken; }
        public String getUuid() { return uuid; }
        public String getUsername() { return username; }
        public boolean hasJavaEntitlement() { return hasJavaEntitlement; }
        public long getMinecraftTokenExpiresInSeconds() { return minecraftTokenExpiresInSeconds; }
    }

    /** Error codes are exposed only as server codes, never with response bodies/tokens. */
    public static final class AuthException extends IOException {
        private final int httpStatus;
        private final String oauthError;
        private final Long xErr;
        AuthException(String message) { this(message, -1, null, null, null); }
        AuthException(String message, Throwable cause) { this(message, -1, null, null, cause); }
        AuthException(String message, int httpStatus, String oauthError, Long xErr, Throwable cause) {
            super(message, cause);
            this.httpStatus = httpStatus;
            this.oauthError = oauthError;
            this.xErr = xErr;
        }
        public int getHttpStatus() { return httpStatus; }
        public String getOAuthError() { return oauthError; }
        public Long getXErr() { return xErr; }
    }
}
