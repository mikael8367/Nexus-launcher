package br.com.nexuslauncher.data;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/** Fetches Minecraft and supported mod-loader catalogs from their official HTTPS APIs. */
public final class CatalogClient {
    private static final String MOJANG_MANIFEST =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final String FABRIC_META = "https://meta.fabricmc.net/v2/versions/loader/";
    private static final String QUILT_META = "https://meta.quiltmc.org/v3/versions/loader/";
    private static final String FORGE_META =
            "https://maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml";
    private static final String NEOFORGE_META =
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml";
    private static final String NEOFORGE_LEGACY_META =
            "https://maven.neoforged.net/releases/net/neoforged/forge/maven-metadata.xml";
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;
    private static final int MAX_MANIFEST_BYTES = 8 * 1024 * 1024;
    private static final int MAX_LOADER_BYTES = 2 * 1024 * 1024;
    private static final int MAX_FORGE_METADATA_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ENTRIES = 10000;
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private CatalogClient() {
    }

    /** Returns the official Mojang Java Edition version catalog in manifest order. */
    public static List<VersionEntry> versions() throws IOException {
        return parseManifestJson(getHttpsText(MOJANG_MANIFEST, MAX_MANIFEST_BYTES));
    }

    static List<VersionEntry> parseManifestJson(String json) throws IOException {
        try {
            JSONObject root = new JSONObject(json);
            JSONArray entries = root.optJSONArray("versions");
            if (entries == null) {
                throw new IOException("Mojang version manifest is missing its versions array");
            }
            if (entries.length() > MAX_ENTRIES) {
                throw new IOException("Mojang version manifest contains too many entries");
            }

            List<VersionEntry> result = new ArrayList<VersionEntry>(entries.length());
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.optJSONObject(i);
                if (item == null) {
                    throw new IOException("Invalid Mojang version manifest entry at index " + i);
                }
                String id = requiredString(item, "id", "Mojang version entry " + i);
                String type = requiredString(item, "type", "Mojang version entry " + i);
                String releaseTime = requiredString(item, "releaseTime", "Mojang version entry " + i);
                result.add(new VersionEntry(id, type, releaseTime));
            }
            return result;
        } catch (JSONException e) {
            throw new IOException("Could not parse Mojang version manifest JSON", e);
        }
    }

    /**
     * Stable IDs for loaders with configured official version catalogs. Callers should use
     * {@link #loaders(String, String)} for game-version-specific builds.
     */
    public static List<String> loaderIds() {
        List<String> ids = new ArrayList<String>(5);
        ids.add("fabric");
        ids.add("quilt");
        ids.add("forge");
        ids.add("neoforge");
        ids.add("optifine");
        return Collections.unmodifiableList(ids);
    }

    /**
     * Returns every catalog build supported for {@code gameVersion}. Fabric and Quilt use
     * their game-version-specific APIs; Forge and NeoForge use official Maven metadata.
     * Results are not paginated or truncated; oversized/malformed responses fail closed.
     */
    public static List<LoaderEntry> loaders(String gameVersion, String loader) throws IOException {
        String safeGameVersion = validateGameVersion(gameVersion);
        if (loader == null || loader.trim().length() == 0) {
            throw new IOException("Loader name is required (fabric, quilt, forge or neoforge)");
        }
        String normalizedLoader = loader.trim().toLowerCase(Locale.US);
        String compatibility = compatibilityMessage(safeGameVersion, normalizedLoader);
        if (compatibility != null) {
            throw new IOException(compatibility);
        }
        if ("optifine".equals(normalizedLoader)) {
            return optiFineVersions(safeGameVersion);
        } else if ("fabric".equals(normalizedLoader)) {
            return jsonLoaderVersions(FABRIC_META + encodePathSegment(safeGameVersion), normalizedLoader, safeGameVersion);
        } else if ("quilt".equals(normalizedLoader)) {
            return jsonLoaderVersions(QUILT_META + encodePathSegment(safeGameVersion), normalizedLoader, safeGameVersion);
        } else if ("forge".equals(normalizedLoader)) {
            return forgeVersions(safeGameVersion);
        } else if ("neoforge".equals(normalizedLoader)) {
            return neoForgeVersions(safeGameVersion);
        }
        throw new IOException("Unsupported loader '" + loader
                + "'; supported loaders: fabric, quilt, forge, neoforge");
    }

    /**
     * OptiFine's legacy download page is not a versioned JSON API. Until a safe official
     * HTML parser and installer pipeline are integrated, expose only the two 1.12.2
     * builds verified against the official downloads page. This is catalog-only support.
     */
    private static List<LoaderEntry> optiFineVersions(String gameVersion) throws IOException {
        if (!"1.12.2".equals(gameVersion)) {
            throw new IOException("O catálogo OptiFine ainda está verificado somente para Minecraft 1.12.2.");
        }
        List<LoaderEntry> result = new ArrayList<LoaderEntry>(2);
        result.add(new LoaderEntry("optifine", gameVersion, "HD_U_G6_pre1"));
        result.add(new LoaderEntry("optifine", gameVersion, "HD_U_G5"));
        return Collections.unmodifiableList(result);
    }

    /**
     * Fabric and Quilt's official loader catalogs do not provide builds for Minecraft
     * versions older than 1.14. Return a user-facing explanation before making an
     * HTTP request, instead of asking meta.fabricmc.net for an unsupported game version.
     *
     * @return a compatibility explanation, or null when the official catalog may be queried
     */
    public static String compatibilityMessage(String gameVersion, String loader) {
        if (gameVersion == null || loader == null) return null;
        String normalizedLoader = loader.trim().toLowerCase(Locale.US);
        if (!"fabric".equals(normalizedLoader) && !"quilt".equals(normalizedLoader)) return null;
        String value = gameVersion.trim();
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("^1\\.(\\d+)(?:\\.\\d+)?(?:[-+].*)?$").matcher(value);
        if (!matcher.matches()) return null;
        try {
            int minor = Integer.parseInt(matcher.group(1));
            if (minor < 14) {
                String label = "fabric".equals(normalizedLoader) ? "Fabric" : "Quilt";
                return label + " oficial não oferece suporte ao Minecraft " + value
                        + " (suporte oficial a partir da versão 1.14).";
            }
        } catch (NumberFormatException ignored) {
            // An unusually large version component is left to the official catalog.
        }
        return null;
    }

    private static List<LoaderEntry> jsonLoaderVersions(String address, String loaderName,
            String gameVersion) throws IOException {
        return parseJsonLoaderVersions(getHttpsText(address, MAX_LOADER_BYTES), loaderName, gameVersion);
    }

    static List<LoaderEntry> parseJsonLoaderVersions(String json, String loaderName,
            String gameVersion) throws IOException {
        try {
            JSONArray entries = new JSONArray(json);
            if (entries.length() > MAX_ENTRIES) {
                throw new IOException("Loader API returned too many entries");
            }
            List<LoaderEntry> result = new ArrayList<LoaderEntry>(entries.length());
            Set<String> seen = new HashSet<String>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.optJSONObject(i);
                if (item == null) {
                    throw new IOException("Invalid " + loaderName + " API entry at index " + i);
                }
                JSONObject loaderObject = item.optJSONObject("loader");
                if (loaderObject == null) {
                    throw new IOException("Missing loader object in " + loaderName
                            + " API entry at index " + i);
                }
                String version = requiredString(loaderObject, "version", loaderName + " loader entry " + i);
                if (seen.add(version)) {
                    result.add(new LoaderEntry(loaderName, gameVersion, version));
                }
            }
            return result;
        } catch (JSONException e) {
            throw new IOException("Could not parse " + loaderName + " loader API JSON", e);
        }
    }

    private static List<LoaderEntry> forgeVersions(String gameVersion) throws IOException {
        String xml = getHttpsText(FORGE_META, MAX_FORGE_METADATA_BYTES);
        return parseMavenVersions(xml, gameVersion, "forge", gameVersion + "-");
    }

    private static List<LoaderEntry> neoForgeVersions(String gameVersion) throws IOException {
        // NeoForged published 1.20.1 builds under the legacy "forge" artifact, with
        // full game-loader coordinates (for example 1.20.1-47.1.106). The modern
        // "neoforge" artifact starts at 1.20.2; interpreting 1.20.1 as 20.1.x
        // silently produces an empty catalog and loses the official legacy builds.
        if ("1.20.1".equals(gameVersion)) {
            String xml = getHttpsText(NEOFORGE_LEGACY_META, MAX_FORGE_METADATA_BYTES);
            return parseMavenVersions(xml, gameVersion, "neoforge", gameVersion + "-");
        }
        final String prefix;
        try {
            prefix = neoForgePrefix(gameVersion);
        } catch (IOException unsupportedGameVersion) {
            // Snapshots and unknown naming schemes have no verified coordinate mapping.
            return Collections.emptyList();
        }
        String xml = getHttpsText(NEOFORGE_META, MAX_FORGE_METADATA_BYTES);
        return parseMavenVersions(xml, gameVersion, "neoforge", prefix);
    }

    /** Package-private so official Maven compatibility filtering can be covered by self-tests. */
    static List<LoaderEntry> parseMavenVersions(String xml, String gameVersion, String loaderId,
            String prefix) throws IOException {
        final Document document;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setExpandEntityReferences(false);
            factory.setXIncludeAware(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            document = builder.parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException e) {
            throw new IOException("Secure XML parser is unavailable for official " + loaderId
                    + " metadata", e);
        } catch (SAXException e) {
            throw new IOException("Could not parse official " + loaderId + " Maven metadata XML", e);
        } catch (RuntimeException e) {
            throw new IOException("Secure XML parser is unavailable for official " + loaderId
                    + " metadata", e);
        }

        Element root = document.getDocumentElement();
        if (root == null || !"metadata".equals(root.getTagName())) {
            throw new IOException("Official " + loaderId + " Maven metadata has an unexpected root element");
        }
        Element versioning = directChild(root, "versioning");
        Element versions = directChild(versioning, "versions");
        if (versions == null) {
            throw new IOException("Official " + loaderId + " Maven metadata is missing its versions list");
        }

        List<LoaderEntry> result = new ArrayList<LoaderEntry>();
        Set<String> seen = new HashSet<String>();
        NodeList children = versions.getChildNodes();
        int versionCount = 0;
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            if (!(node instanceof Element) || !"version".equals(((Element) node).getTagName())) {
                throw new IOException("Unexpected element in official " + loaderId
                        + " versions metadata");
            }
            versionCount++;
            if (versionCount > MAX_ENTRIES) {
                throw new IOException("Official " + loaderId + " metadata contains too many versions");
            }
            String coordinateVersion = node.getTextContent().trim();
            if (coordinateVersion.startsWith(prefix)) {
                String version = "neoforge".equals(loaderId)
                        ? coordinateVersion : coordinateVersion.substring(prefix.length());
                if (version.length() == 0 || !version.matches("[A-Za-z0-9._+-]+")) {
                    throw new IOException("Invalid " + loaderId + " version coordinate in official metadata");
                }
                if (seen.add(version)) {
                    result.add(new LoaderEntry(loaderId, gameVersion, version));
                }
            }
        }
        return result;
    }

    /**
     * NeoForge Maven coordinates use 20.4.x for Minecraft 1.20.4, 21.0.x for 1.21,
     * and four numeric components for year-based releases (26.3 maps to 26.3.0.x;
     * 26.1.2 maps to 26.1.2.x). Minecraft 1.20.1 has a separate legacy artifact
     * and is handled directly by {@link #neoForgeVersions(String)}. A matching
     * official coordinate is still required before a build is returned.
     */
    static String neoForgePrefix(String gameVersion) throws IOException {
        String value = validateGameVersion(gameVersion);
        if (value.startsWith("1.")) {
            String[] parts = value.split("\\.");
            if ((parts.length == 2 || parts.length == 3) && "1".equals(parts[0])
                    && isNumeric(parts[1]) && (parts.length == 2 || isNumeric(parts[2]))) {
                if ("1.20.1".equals(value)) {
                    throw new IOException("Minecraft 1.20.1 uses the legacy NeoForge Maven artifact");
                }
                return parts[1] + "." + (parts.length == 3 ? parts[2] : "0") + ".";
            }
        }
        if (value.matches("[0-9]{2,}\\.[0-9]+(?:\\.[0-9]+)?")) {
            // Year-based NeoForge coordinates include all three numeric game
            // components before the loader build (e.g. 26.3.0.118 for MC 26.3).
            return value + (value.indexOf('.') == value.lastIndexOf('.') ? ".0." : ".");
        }
        throw new IOException("Minecraft version has no verified NeoForge coordinate mapping");
    }

    private static boolean isNumeric(String value) {
        return value.matches("[0-9]+");
    }

    private static Element directChild(Element parent, String name) {
        if (parent == null) {
            return null;
        }
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && name.equals(node.getNodeName())) {
                return (Element) node;
            }
        }
        return null;
    }

    private static String validateGameVersion(String gameVersion) throws IOException {
        if (gameVersion == null) {
            throw new IOException("Minecraft game version is required");
        }
        String value = gameVersion.trim();
        if (value.length() == 0 || value.length() > 128 || !value.matches("[A-Za-z0-9][A-Za-z0-9._+ -]*")) {
            throw new IOException("Invalid Minecraft game version");
        }
        return value;
    }

    private static String requiredString(JSONObject object, String key, String context) throws IOException {
        Object value = object.opt(key);
        if (!(value instanceof String) || ((String) value).trim().length() == 0) {
            throw new IOException("Missing or invalid '" + key + "' in " + context);
        }
        return (String) value;
    }

    /** Percent-encodes a validated path component as UTF-8 (not form/query encoding). */
    private static String encodePathSegment(String value) throws IOException {
        final byte[] bytes;
        try {
            bytes = value.getBytes("UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IOException("UTF-8 is unavailable", e);
        }
        StringBuilder encoded = new StringBuilder(bytes.length * 3);
        final char[] hex = "0123456789ABCDEF".toCharArray();
        for (byte item : bytes) {
            int b = item & 0xff;
            if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z')
                    || (b >= '0' && b <= '9') || b == '-' || b == '.' || b == '_' || b == '~') {
                encoded.append((char) b);
            } else {
                encoded.append('%').append(hex[(b >>> 4) & 0x0f]).append(hex[b & 0x0f]);
            }
        }
        return encoded.toString();
    }

    private static String getHttpsText(String address, int maxBytes) throws IOException {
        HttpURLConnection connection = null;
        InputStream input = null;
        try {
            URLConnection rawConnection = new URL(address).openConnection();
            if (!(rawConnection instanceof HttpsURLConnection)) {
                throw new IOException("Refusing non-HTTPS catalog URL");
            }
            connection = (HttpsURLConnection) rawConnection;
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json, application/xml, text/xml;q=0.9, */*;q=0.8");
            connection.setRequestProperty("User-Agent", "NexusLauncher/1.0");

            int status = connection.getResponseCode();
            if (status < HttpURLConnection.HTTP_OK || status >= HttpURLConnection.HTTP_MULT_CHOICE) {
                throw new IOException("Catalog server returned HTTP " + status + " for "
                        + connection.getURL().getHost());
            }
            int contentLength = connection.getContentLength();
            if (contentLength > maxBytes) {
                throw new IOException("Catalog response exceeds the " + maxBytes + " byte limit");
            }
            input = connection.getInputStream();
            byte[] bytes = readBounded(input, maxBytes);
            return decodeUtf8(bytes);
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {
                    // Preserve the original response or parse error.
                }
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > maxBytes - total) {
                throw new IOException("Catalog response exceeds the " + maxBytes + " byte limit");
            }
            output.write(buffer, 0, count);
            total += count;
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
            throw new IOException("Catalog response is not valid UTF-8", e);
        }
    }
}
