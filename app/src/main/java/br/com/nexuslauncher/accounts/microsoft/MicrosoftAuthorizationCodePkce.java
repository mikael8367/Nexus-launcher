package br.com.nexuslauncher.accounts.microsoft;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Microsoft consumer-account authorization-code + PKCE sign-in for Android.
 *
 * The UI opens {@link AuthorizationRequest#getAuthorizationUrl()} in a system
 * browser/custom tab, receives the registered app-link callback, then calls
 * {@link #completeSignIn(String)} off the main thread. No password is collected
 * by this app. Each instance supports one outstanding request; starting another
 * invalidates the first. PKCE state is memory-only and callbacks are single-use.
 */
public final class MicrosoftAuthorizationCodePkce {
    private static final String AUTHORIZATION_ENDPOINT =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize";
    private static final String TOKEN_ENDPOINT =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/token";
    private static final String SCOPE = "XboxLive.signin offline_access";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final long REQUEST_LIFETIME_MS = 10L * 60L * 1000L;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] BASE64_URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    private final String clientId;
    private final String redirectUri;
    private PendingRequest pending;

    /**
     * @param publicClientId UUID client/application ID from your Entra app registration.
     * @param registeredRedirectUri exact Android redirect URI registered for this app,
     *                               normally msauth://<package-name>/<signature-hash>.
     */
    public MicrosoftAuthorizationCodePkce(String publicClientId, String registeredRedirectUri) {
        if (publicClientId == null || !publicClientId.matches(
                "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Configure um client ID público válido do Microsoft Entra.");
        }
        validateAndroidRedirect(registeredRedirectUri);
        this.clientId = publicClientId;
        this.redirectUri = registeredRedirectUri;
    }

    /** Create an authorization URL and replace any previously pending request. */
    public synchronized AuthorizationRequest createAuthorizationRequest() throws IOException {
        byte[] verifierBytes = randomBytes(32);
        String verifier = base64Url(verifierBytes); // RFC 7636 length: 43 chars.
        String state = base64Url(randomBytes(32));
        String challenge = base64Url(sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
        long createdAt = System.nanoTime();
        String url = AUTHORIZATION_ENDPOINT + "?" + form(
                "client_id", clientId,
                "response_type", "code",
                "redirect_uri", redirectUri,
                "response_mode", "query",
                "scope", SCOPE,
                "code_challenge", challenge,
                "code_challenge_method", "S256",
                "state", state,
                "prompt", "select_account",
                "mkt", "pt-BR");
        pending = new PendingRequest(verifier, state, createdAt);
        return new AuthorizationRequest(url);
    }

    /**
     * Validate and consume the browser callback, exchange the code using PKCE,
     * then reuse the existing Xbox/XSTS/Minecraft conversion via its refresh flow.
     * Run this method on a worker thread, never the Android UI thread.
     *
     * @param callbackUri full data URI received by the app's redirect activity.
     * @return authenticated Minecraft account and in-memory Microsoft/Minecraft tokens.
     */
    public MicrosoftMinecraftAuthenticator.MinecraftAccount completeSignIn(String callbackUri) throws IOException {
        PendingRequest request;
        synchronized (this) { request = pending; }
        if (request == null) throw new SignInException("Nenhuma solicitação de login está pendente. Inicie novamente.");
        if (System.nanoTime() - request.createdAtNs > REQUEST_LIFETIME_MS * 1000000L) {
            synchronized (this) { if (pending == request) pending = null; }
            throw new SignInException("O login expirou. Inicie uma nova tentativa.");
        }

        Map<String, String> parameters = parseCallback(callbackUri);
        String returnedState = parameters.get("state");
        if (returnedState == null || !constantTimeEquals(request.state, returnedState)) {
            throw new SignInException("Resposta de login inválida (state não corresponde). Inicie novamente.");
        }
        String oauthError = parameters.get("error");
        String code = parameters.get("code");
        if (oauthError != null && code != null) throw new SignInException("Callback Microsoft ambíguo.");
        if (oauthError == null && (code == null || code.length() > 8192)) {
            throw new SignInException("A Microsoft não retornou um código de autorização válido.");
        }
        if (oauthError != null && !oauthError.matches("[A-Za-z0-9_.-]{1,80}")) {
            throw new SignInException("A Microsoft recusou o login.");
        }
        synchronized (this) {
            if (pending != request) throw new SignInException("Esta solicitação foi substituída ou já foi usada. Inicie novamente.");
            pending = null; // Consume only a correctly bound callback, before any token exchange.
        }
        if (oauthError != null) {
            if ("access_denied".equals(oauthError)) throw new SignInException("O login Microsoft foi cancelado ou recusado.");
            throw new SignInException("A Microsoft recusou o login (" + oauthError + ").");
        }

        JSONObject tokenResponse = exchangeCode(code, request.verifier);
        String refreshToken = requiredString(tokenResponse, "refresh_token");
        // The existing authenticator safely refreshes the Microsoft token and performs
        // Xbox/XSTS/Minecraft profile and entitlement conversion; no duplicate protocol.
        return new MicrosoftMinecraftAuthenticator(clientId).refresh(refreshToken);
    }

    /** Clear the in-memory PKCE transaction, e.g. when the user closes the browser. */
    public synchronized void cancelPendingSignIn() {
        pending = null;
    }

    private JSONObject exchangeCode(String code, String verifier) throws IOException {
        String body = form(
                "grant_type", "authorization_code",
                "client_id", clientId,
                "code", code,
                "redirect_uri", redirectUri,
                "code_verifier", verifier,
                "scope", SCOPE);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = null;
        try {
            URL url = new URL(TOKEN_ENDPOINT);
            if (!"https".equalsIgnoreCase(url.getProtocol())) throw new SignInException("Conexão insegura recusada.");
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            connection.setRequestProperty("User-Agent", "NexusLauncher/0.1.0");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            OutputStream output = connection.getOutputStream();
            try { output.write(bytes); } finally { output.close(); }

            int status = connection.getResponseCode();
            InputStream input = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            String text = input == null ? "{}" : readBounded(input);
            JSONObject response;
            try { response = new JSONObject(text); }
            catch (JSONException e) { throw new SignInException("Resposta inválida do serviço de login Microsoft (HTTP " + status + ").", e); }
            if (status < 200 || status >= 300) {
                String error = response.optString("error", "");
                if (error.matches("[A-Za-z0-9_.-]{1,80}")) {
                    throw new SignInException("A Microsoft recusou a troca do código (" + error + ", HTTP " + status + ").");
                }
                throw new SignInException("Falha na troca do código Microsoft (HTTP " + status + ").");
            }
            // Fail early with a safe error if a misconfigured app did not receive a refresh token.
            requiredString(response, "refresh_token");
            requiredString(response, "access_token");
            return response;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private Map<String, String> parseCallback(String callbackUri) throws IOException {
        if (callbackUri == null || callbackUri.length() > 16384) throw new SignInException("Callback de login ausente ou inválido.");
        try {
            URI callback = new URI(callbackUri);
            URI expected = new URI(redirectUri);
            if (!same(callback.getScheme(), expected.getScheme())
                    || !equalsNullable(callback.getRawAuthority(), expected.getRawAuthority())
                    || !equalsNullable(callback.getRawPath(), expected.getRawPath())
                    || callback.getRawFragment() != null) {
                throw new SignInException("O callback recebido não corresponde ao redirect registrado.");
            }
            Map<String, String> values = new LinkedHashMap<String, String>();
            String query = callback.getRawQuery();
            if (query == null || query.isEmpty()) throw new SignInException("Callback Microsoft sem parâmetros.");
            String[] pairs = query.split("&", -1);
            for (String pair : pairs) {
                if (pair.isEmpty()) continue;
                int split = pair.indexOf('=');
                String key = URLDecoder.decode(split < 0 ? pair : pair.substring(0, split), "UTF-8");
                String value = URLDecoder.decode(split < 0 ? "" : pair.substring(split + 1), "UTF-8");
                if (values.containsKey(key)) throw new SignInException("Callback Microsoft contém parâmetros duplicados.");
                values.put(key, value);
            }
            return values;
        } catch (URISyntaxException e) {
            throw new SignInException("Callback de login inválido.", e);
        } catch (IllegalArgumentException e) {
            throw new SignInException("Callback de login inválido.", e);
        }
    }

    private static void validateAndroidRedirect(String value) {
        if (value == null || value.length() > 1024) throw new IllegalArgumentException("Configure o redirect Android registrado no Microsoft Entra.");
        try {
            URI uri = new URI(value);
            // Microsoft Android redirect format: msauth://<package-name>/<signature-hash>.
            if (!"msauth".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getRawPath() == null || uri.getRawPath().length() < 2
                    || uri.getUserInfo() != null || uri.getPort() != -1
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("Use o redirect Microsoft Android msauth://<package-name>/<signature-hash>, exatamente como registrado.");
            }
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Redirect Microsoft Android inválido.", e);
        }
    }

    private static String readBounded(InputStream input) throws IOException {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_RESPONSE_BYTES) throw new SignInException("Resposta Microsoft excede o limite permitido.");
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        } finally { input.close(); }
    }

    private static String requiredString(JSONObject object, String key) throws IOException {
        String value = object.optString(key, null);
        if (value == null || value.trim().isEmpty() || "null".equals(value)) {
            throw new SignInException("A Microsoft não retornou o campo obrigatório '" + key + "'.");
        }
        return value;
    }

    private static String form(String... pairs) throws IOException {
        if ((pairs.length & 1) != 0) throw new IllegalArgumentException("Campos OAuth inválidos.");
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            if (i > 0) result.append('&');
            result.append(URLEncoder.encode(pairs[i], "UTF-8"));
            result.append('=').append(URLEncoder.encode(pairs[i + 1], "UTF-8"));
        }
        return result.toString();
    }

    private static byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static byte[] sha256(byte[] bytes) throws IOException {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (Exception e) { throw new SignInException("SHA-256 não está disponível neste Android.", e); }
    }

    /** RFC 4648 URL-safe Base64 without padding; avoids java.util.Base64 (API 26+). */
    private static String base64Url(byte[] input) {
        StringBuilder output = new StringBuilder((input.length * 4 + 2) / 3);
        int i = 0;
        while (i + 3 <= input.length) {
            int n = ((input[i++] & 0xff) << 16) | ((input[i++] & 0xff) << 8) | (input[i++] & 0xff);
            output.append(BASE64_URL[(n >>> 18) & 63]).append(BASE64_URL[(n >>> 12) & 63])
                    .append(BASE64_URL[(n >>> 6) & 63]).append(BASE64_URL[n & 63]);
        }
        int remaining = input.length - i;
        if (remaining == 1) {
            int n = (input[i] & 0xff) << 16;
            output.append(BASE64_URL[(n >>> 18) & 63]).append(BASE64_URL[(n >>> 12) & 63]);
        } else if (remaining == 2) {
            int n = ((input[i] & 0xff) << 16) | ((input[i + 1] & 0xff) << 8);
            output.append(BASE64_URL[(n >>> 18) & 63]).append(BASE64_URL[(n >>> 12) & 63]).append(BASE64_URL[(n >>> 6) & 63]);
        }
        return output.toString();
    }

    private static boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean same(String left, String right) {
        return left == null ? right == null : left.equalsIgnoreCase(right);
    }

    private static boolean equalsNullable(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }

    private static final class PendingRequest {
        final String verifier;
        final String state;
        final long createdAtNs;
        PendingRequest(String verifier, String state, long createdAtNs) {
            this.verifier = verifier;
            this.state = state;
            this.createdAtNs = createdAtNs;
        }
    }

    /** Authorization URL only; PKCE verifier/state are deliberately never exposed to the UI. */
    public static final class AuthorizationRequest {
        private final String authorizationUrl;
        private AuthorizationRequest(String authorizationUrl) { this.authorizationUrl = authorizationUrl; }
        public String getAuthorizationUrl() { return authorizationUrl; }
    }

    /** Safe-to-display protocol failure; never contains a response body or token. */
    public static final class SignInException extends IOException {
        SignInException(String message) { super(message); }
        SignInException(String message, Throwable cause) { super(message, cause); }
    }
}
