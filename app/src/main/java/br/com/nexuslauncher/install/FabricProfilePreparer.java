package br.com.nexuslauncher.install;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;

/**
 * Fetches and safely stores an official Fabric launcher profile for later use.
 * This is preparation only: it does not download game/libraries, create a version JAR,
 * invoke an installer, or make the launcher able to run Minecraft.
 *
 * Network calls are synchronous; callers must run them off the Android main thread.
 */
public final class FabricProfilePreparer {
    private static final String META_BASE = "https://meta.fabricmc.net/v2/versions/loader/";
    private static final String META_HOST = "meta.fabricmc.net";
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int MAX_COMPATIBILITY_BYTES = 1024 * 1024;
    private static final int MAX_PROFILE_BYTES = 4 * 1024 * 1024;
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private FabricProfilePreparer() {
    }

    /**
     * Fetches the official compatibility metadata and profile JSON, then creates a new,
     * non-overwriting file under {@code gameDirectory/nexus-prepared/fabric/}.
     *
     * @throws IOException if the inputs, official response, filesystem path, or write is unsafe
     */
    public static PreparedProfile prepare(String minecraftVersion, String loaderVersion,
                                          File gameDirectory) throws IOException {
        String game = validateGameVersion(minecraftVersion);
        String loader = validateLoaderVersion(loaderVersion);
        if (gameDirectory == null || !gameDirectory.isDirectory()) {
            throw new IOException("The selected Minecraft directory must already exist");
        }

        String encodedGame = encodePathSegment(game);
        String encodedLoader = encodePathSegment(loader);
        ensureCompatible(game, loader, encodedGame);

        String profileUrl = META_BASE + encodedGame + "/" + encodedLoader + "/profile/json";
        String profileText = getHttpsText(profileUrl, MAX_PROFILE_BYTES);
        String expectedId = "fabric-loader-" + loader + "-" + game;
        validateProfile(profileText, game, expectedId);

        File root = gameDirectory.getCanonicalFile();
        File prepared = ensureChildDirectory(root, "nexus-prepared");
        File fabric = ensureChildDirectory(prepared, "fabric");
        File output = new File(fabric, expectedId + ".json");
        ensureDirectChild(fabric, output);

        byte[] bytes;
        try {
            bytes = profileText.getBytes(UTF_8.name());
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IOException("UTF-8 is unavailable", impossible);
        }
        // Make repeated preparation idempotent, but never overwrite a profile. Reuse only
        // when the existing regular file is byte-for-byte identical to the fresh official
        // response; a stale or modified profile remains untouched and is reported clearly.
        if (output.exists()) {
            if (!output.isFile() || output.length() != bytes.length
                    || !java.util.Arrays.equals(readBounded(output, MAX_PROFILE_BYTES), bytes)) {
                throw new IOException("A different prepared profile already exists; refusing to overwrite it");
            }
            return new PreparedProfile(game, loader, expectedId, profileUrl, output);
        }
        // createNewFile reserves the destination atomically without replacing a concurrent file.
        if (!output.createNewFile()) {
            if (output.isFile() && output.length() == bytes.length
                    && java.util.Arrays.equals(readBounded(output, MAX_PROFILE_BYTES), bytes)) {
                return new PreparedProfile(game, loader, expectedId, profileUrl, output);
            }
            throw new IOException("A different prepared profile appeared; refusing to overwrite it");
        }
        boolean complete = false;
        try {
            FileOutputStream stream = new FileOutputStream(output, false);
            try {
                stream.write(bytes);
                stream.flush();
                stream.getFD().sync();
            } finally {
                stream.close();
            }
            complete = true;
        } finally {
            if (!complete && output.isFile()) {
                // This path was exclusively created above; never remove a pre-existing file.
                //noinspection ResultOfMethodCallIgnored
                output.delete();
            }
        }
        return new PreparedProfile(game, loader, expectedId, profileUrl, output);
    }

    private static void ensureCompatible(String game, String loader, String encodedGame)
            throws IOException {
        String address = META_BASE + encodedGame;
        String body = getHttpsText(address, MAX_COMPATIBILITY_BYTES);
        try {
            JSONArray entries = new JSONArray(body);
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                JSONObject loaderObject = entry == null ? null : entry.optJSONObject("loader");
                if (loaderObject != null && loader.equals(loaderObject.optString("version", null))) {
                    return;
                }
            }
        } catch (JSONException e) {
            throw new IOException("Fabric compatibility metadata was not valid JSON", e);
        }
        throw new IOException("Fabric Loader " + loader + " is not listed as compatible with Minecraft " + game);
    }

    private static void validateProfile(String text, String game, String expectedId)
            throws IOException {
        try {
            JSONObject profile = new JSONObject(text);
            if (!expectedId.equals(profile.optString("id", null))) {
                throw new IOException("Fabric profile ID does not match the requested versions");
            }
            if (!game.equals(profile.optString("inheritsFrom", null))) {
                throw new IOException("Fabric profile targets a different Minecraft version");
            }
            String mainClass = profile.optString("mainClass", null);
            // Fabric Loader changed this package in newer releases. Both names are official
            // launcher entry points; rejecting the legacy one breaks valid older profiles.
            if (!"net.fabricmc.loader.impl.launch.knot.KnotClient".equals(mainClass)
                    && !"net.fabricmc.loader.launch.knot.KnotClient".equals(mainClass)) {
                throw new IOException("Fabric profile has an unexpected client entry point");
            }
            JSONArray libraries = profile.optJSONArray("libraries");
            if (libraries == null || libraries.length() == 0 || libraries.length() > 4096) {
                throw new IOException("Fabric profile has a missing or invalid library list");
            }
            for (int i = 0; i < libraries.length(); i++) {
                JSONObject library = libraries.optJSONObject(i);
                if (library == null || !isValidMavenCoordinate(library.optString("name", null))) {
                    throw new IOException("Fabric profile contains an invalid library entry");
                }
                String repository = library.optString("url", null);
                if (repository != null && repository.length() > 0) {
                    URL url = new URL(repository);
                    String host = url.getHost().toLowerCase(Locale.US);
                    if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null
                            || (url.getPort() != -1 && url.getPort() != 443)
                            || url.getQuery() != null || url.getRef() != null
                            || !("/".equals(url.getPath()) || "".equals(url.getPath()))
                            || !("maven.fabricmc.net".equals(host)
                            || "libraries.minecraft.net".equals(host))) {
                        throw new IOException("Fabric profile contains an untrusted library repository");
                    }
                }
            }
        } catch (JSONException e) {
            throw new IOException("Official Fabric profile was not valid JSON", e);
        } catch (java.net.MalformedURLException e) {
            throw new IOException("Fabric profile contains an invalid repository URL", e);
        }
    }

    private static boolean isValidMavenCoordinate(String value) {
        return value != null && value.length() <= 512
                && value.matches("[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+(:[A-Za-z0-9_.+-]+)?");
    }

    private static File ensureChildDirectory(File parent, String name) throws IOException {
        File child = new File(parent, name);
        if (!child.exists() && !child.mkdir() && !child.isDirectory()) {
            throw new IOException("Could not create the profile preparation directory");
        }
        ensureDirectChild(parent, child);
        if (!child.isDirectory()) {
            throw new IOException("Profile preparation path is not a directory");
        }
        return child;
    }

    /** Rejects symbolic-link redirection and any canonical path outside the selected root. */
    private static void ensureDirectChild(File parent, File child) throws IOException {
        File canonicalParent = parent.getCanonicalFile();
        File canonicalChild = child.getCanonicalFile();
        File expected = new File(canonicalParent, child.getName()).getAbsoluteFile();
        if (!canonicalChild.equals(expected)) {
            throw new IOException("Refusing a symbolic link or escaped profile path");
        }
    }

    private static String validateGameVersion(String value) throws IOException {
        // Mojang has historical IDs containing spaces (e.g. named pre-releases); encode them
        // as a path component rather than rejecting or concatenating them into a URL.
        if (value == null || !value.equals(value.trim()) || value.length() == 0
                || value.length() > 64 || !value.matches("[A-Za-z0-9][A-Za-z0-9._+ -]*")
                || value.contains("..")) {
            throw new IOException("Invalid Minecraft version");
        }
        return value;
    }

    private static String validateLoaderVersion(String value) throws IOException {
        if (value == null || !value.equals(value.trim()) || value.length() == 0
                || value.length() > 64 || !value.matches("[A-Za-z0-9][A-Za-z0-9._+-]*")
                || value.contains("..")) {
            throw new IOException("Invalid Fabric Loader version");
        }
        return value;
    }

    /** Percent-encodes a validated path component; '+' is not treated as a space. */
    private static String encodePathSegment(String value) throws IOException {
        final byte[] bytes;
        try {
            bytes = value.getBytes("UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IOException("UTF-8 is unavailable", e);
        }
        StringBuilder result = new StringBuilder(bytes.length * 3);
        char[] hex = "0123456789ABCDEF".toCharArray();
        for (byte item : bytes) {
            int b = item & 0xff;
            if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z')
                    || (b >= '0' && b <= '9') || b == '-' || b == '.' || b == '_' || b == '~') {
                result.append((char) b);
            } else {
                result.append('%').append(hex[b >>> 4]).append(hex[b & 15]);
            }
        }
        return result.toString();
    }

    private static String getHttpsText(String address, int limit) throws IOException {
        HttpsURLConnection connection = null;
        InputStream input = null;
        try {
            URL url = new URL(address);
            if (!"https".equalsIgnoreCase(url.getProtocol()) || !META_HOST.equals(url.getHost())) {
                throw new IOException("Refusing a non-official Fabric metadata URL");
            }
            connection = (HttpsURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "NexusLauncher-preparation/1.0");
            int status = connection.getResponseCode();
            if (status != HttpsURLConnection.HTTP_OK) {
                throw new IOException("Fabric metadata returned HTTP " + status);
            }
            int length = connection.getContentLength();
            if (length > limit) {
                throw new IOException("Fabric metadata response exceeds the size limit");
            }
            input = connection.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(limit, 16384));
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > limit) {
                    throw new IOException("Fabric metadata response exceeds the size limit");
                }
                output.write(buffer, 0, count);
            }
            return decodeUtf8(output.toByteArray());
        } finally {
            if (input != null) {
                try { input.close(); } catch (IOException ignored) { }
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static byte[] readBounded(File file, int limit) throws IOException {
        if (!file.isFile() || file.length() > limit) {
            throw new IOException("Existing prepared profile exceeds the size limit");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(
                (int) Math.min(file.length(), 16384L));
        InputStream input = new java.io.FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            int count;
            int total = 0;
            while ((count = input.read(buffer)) != -1) {
                if (count == 0) continue;
                total += count;
                if (total > limit) throw new IOException("Existing prepared profile exceeds the size limit");
                output.write(buffer, 0, count);
            }
        } finally {
            input.close();
        }
        return output.toByteArray();
    }

    private static String decodeUtf8(byte[] bytes) throws IOException {
        CharsetDecoder decoder = UTF_8.newDecoder();
        decoder.onMalformedInput(CodingErrorAction.REPORT);
        decoder.onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("Fabric metadata was not valid UTF-8", e);
        }
    }

    /** Immutable result showing what was prepared; no installation or execution occurred. */
    public static final class PreparedProfile {
        public final String minecraftVersion;
        public final String loaderVersion;
        public final String profileId;
        public final String sourceUrl;
        public final File profileFile;
        public final boolean installationPerformed = false;

        private PreparedProfile(String minecraftVersion, String loaderVersion, String profileId,
                                String sourceUrl, File profileFile) {
            this.minecraftVersion = minecraftVersion;
            this.loaderVersion = loaderVersion;
            this.profileId = profileId;
            this.sourceUrl = sourceUrl;
            this.profileFile = profileFile;
        }
    }
}
