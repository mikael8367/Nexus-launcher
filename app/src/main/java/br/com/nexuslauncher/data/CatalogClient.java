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
        String json = getHttpsText(MOJANG_MANIFEST, MAX_MANIFEST_BYTES);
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
     * Returns loader builds supported for {@code gameVersion}. Supports Fabric, Quilt and
     * Forge through their official public HTTPS metadata endpoints.
     */
    public static List<LoaderEntry> loaders(String gameVersion, String loader) throws IOException {
        String safeGameVersion = validateGameVersion(gameVersion);
        if (loader == null || loader.trim().length() == 0) {
            throw new IOException("Loader name is required (fabric, quilt, forge or neoforge)");
        }
        String normalizedLoader = loader.trim().toLowerCase(Locale.US);
        if ("fabric".equals(normalizedLoader)) {
            return jsonLoaderVersions(FABRIC_META + encodePathSegment(safeGameVersion), normalizedLoader);
        } else if ("quilt".equals(normalizedLoader)) {
            return jsonLoaderVersions(QUILT_META + encodePathSegment(safeGameVersion), normalizedLoader);
        } else if ("forge".equals(normalizedLoader)) {
            return forgeVersions(safeGameVersion);
        } else if ("neoforge".equals(normalizedLoader)) {
            throw new IOException("No verified public NeoForge version-list API is configured; "
                    + "versions are not fabricated");
        }
        throw new IOException("Unsupported loader '" + loader
                + "'; supported loaders: fabric, quilt, forge (NeoForge catalog unavailable)");
    }

    private static List<LoaderEntry> jsonLoaderVersions(String address, String loaderName)
            throws IOException {
        String json = getHttpsText(address, MAX_LOADER_BYTES);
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
                    result.add(new LoaderEntry(version));
                }
            }
            return result;
        } catch (JSONException e) {
            throw new IOException("Could not parse " + loaderName + " loader API JSON", e);
        }
    }

    private static List<LoaderEntry> forgeVersions(String gameVersion) throws IOException {
        String xml = getHttpsText(FORGE_META, MAX_FORGE_METADATA_BYTES);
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
            throw new IOException("Secure XML parser is unavailable for official Forge metadata", e);
        } catch (SAXException e) {
            throw new IOException("Could not parse official Forge Maven metadata XML", e);
        } catch (RuntimeException e) {
            throw new IOException("Secure XML parser is unavailable for official Forge metadata", e);
        }

        Element root = document.getDocumentElement();
        if (root == null || !"metadata".equals(root.getTagName())) {
            throw new IOException("Official Forge Maven metadata has an unexpected root element");
        }
        Element versioning = directChild(root, "versioning");
        Element versions = directChild(versioning, "versions");
        if (versions == null) {
            throw new IOException("Official Forge Maven metadata is missing its versions list");
        }

        String prefix = gameVersion + "-";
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
                throw new IOException("Unexpected element in official Forge versions metadata");
            }
            versionCount++;
            if (versionCount > MAX_ENTRIES) {
                throw new IOException("Official Forge metadata contains too many versions");
            }
            String coordinateVersion = node.getTextContent().trim();
            if (coordinateVersion.startsWith(prefix)) {
                String version = coordinateVersion.substring(prefix.length());
                if (version.length() == 0 || !version.matches("[A-Za-z0-9._+-]+")) {
                    throw new IOException("Invalid Forge version coordinate in official metadata");
                }
                if (seen.add(version)) {
                    result.add(new LoaderEntry(version));
                }
            }
        }
        return result;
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
