package br.com.nexuslauncher.game.install;

import br.com.nexuslauncher.data.CatalogClient;
import br.com.nexuslauncher.data.LoaderEntry;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/** Downloads a validated Forge or NeoForge installer for later user-directed installation. */
public final class ModLoaderInstallerDownloader {
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_HASH_BYTES = 256;
    private static final int MAX_REDIRECTS = 3;
    private static final long MAX_INSTALLER_BYTES = 128L * 1024L * 1024L;
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}");
    private static final Pattern SHA1 = Pattern.compile("[0-9a-fA-F]{40}");

    private ModLoaderInstallerDownloader() { }

    /**
     * Fetches the selected official installer only. It never runs it or changes game version files.
     * Existing installer files are reused only when their bytes match the current official Maven
     * SHA-1; all other pre-existing files are left untouched and cause an IOException.
     */
    public static DownloadResult download(String gameVersion, String loaderId,
            String loaderVersion, File gameDir) throws IOException {
        return downloadInternal(gameVersion, loaderId, loaderVersion, gameDir,
                new CatalogCompatibility(), new OfficialResources());
    }

    private static DownloadResult downloadInternal(String gameVersion, String loaderId,
            String loaderVersion, File gameDir, CompatibilitySource compatibility,
            ResourceSource resources) throws IOException {
        gameVersion = validateVersion(gameVersion, "Minecraft version");
        loaderVersion = validateVersion(loaderVersion, "loader version");
        if (!"forge".equals(loaderId) && !"neoforge".equals(loaderId)) {
            throw new IOException("Only official Forge and NeoForge installers are supported");
        }
        if (gameDir == null || !gameDir.isDirectory()) {
            throw new IOException("Minecraft directory must already exist");
        }
        File root = gameDir.getCanonicalFile();
        InstallerAddress address = installerAddress(gameVersion, loaderId, loaderVersion);
        if (!compatibility.isOfficiallyListed(gameVersion, loaderId, loaderVersion)) {
            throw new IOException("Loader version is not officially listed for this Minecraft version");
        }

        byte[] hashBytes = resources.get(address.sha1Url, MAX_HASH_BYTES);
        String digest = parseSha1(hashBytes);
        File target = installerFile(root, loaderId, gameVersion, loaderVersion, address.fileName);
        if (target.exists()) {
            assertDirectChild(target.getParentFile(), target);
            if (!target.isFile() || !digestFile(target).equals(digest)) {
                throw new IOException("Existing installer does not match the current official Maven checksum");
            }
            return new DownloadResult(target, gameVersion, loaderId, loaderVersion,
                    address.installerUrl, digest, target.length(), true);
        }

        File temp = File.createTempFile(".nexus-installer-", ".part", target.getParentFile());
        boolean reserved = false;
        boolean complete = false;
        try {
            resources.download(address.installerUrl, MAX_INSTALLER_BYTES, temp);
            long length = temp.length();
            if (length == 0 || length > MAX_INSTALLER_BYTES) {
                throw new IOException("Installer is empty or exceeds the configured size limit");
            }
            if (!digestFile(temp).equals(digest)) {
                throw new IOException("Installer checksum does not match the official Maven SHA-1");
            }
            if (!target.createNewFile()) {
                throw new IOException("Refusing to replace an existing installer file");
            }
            reserved = true;
            copy(temp, target);
            if (!digestFile(target).equals(digest)) {
                throw new IOException("Saved installer checksum verification failed");
            }
            complete = true;
            return new DownloadResult(target, gameVersion, loaderId, loaderVersion,
                    address.installerUrl, digest, length, false);
        } finally {
            if (temp.exists() && !temp.delete()) temp.deleteOnExit();
            if (reserved && !complete && target.exists()) target.delete();
        }
    }

    private static InstallerAddress installerAddress(String game, String loader, String version)
            throws IOException {
        final String url;
        final String name;
        if ("forge".equals(loader)) {
            String coordinateVersion = game + "-" + version;
            name = "forge-" + coordinateVersion + "-installer.jar";
            url = "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + coordinateVersion + "/" + name;
        } else if ("neoforge".equals(loader) && "1.20.1".equals(game)) {
            // NeoForge's 1.20.1 builds are published under the legacy `forge` Maven
            // artifact and retain the full game-loader coordinate from CatalogClient.
            name = "forge-" + version + "-installer.jar";
            url = "https://maven.neoforged.net/releases/net/neoforged/forge/"
                    + version + "/" + name;
        } else if ("neoforge".equals(loader)) {
            name = "neoforge-" + version + "-installer.jar";
            url = "https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                    + version + "/" + name;
        } else {
            throw new IOException("Unsupported installer loader");
        }
        validateOfficialUrl(url, url);
        return new InstallerAddress(url, url + ".sha1", name);
    }

    private static boolean isListed(List<LoaderEntry> entries, String game, String loader,
            String version) {
        for (LoaderEntry entry : entries) {
            if (entry != null && loader.equals(entry.loaderId) && game.equals(entry.gameVersion)
                    && version.equals(entry.version)) return true;
        }
        return false;
    }

    private static String validateVersion(String value, String label) throws IOException {
        if (value == null || !value.equals(value.trim()) || !VERSION.matcher(value).matches()
                || value.contains("..")) {
            throw new IOException("Invalid " + label);
        }
        return value;
    }

    private static String parseSha1(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_HASH_BYTES) {
            throw new IOException("Official Maven checksum is missing or too large");
        }
        String value;
        try {
            value = new String(bytes, "US-ASCII").trim();
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IOException("ASCII charset unavailable", impossible);
        }
        if (!SHA1.matcher(value).matches()) {
            throw new IOException("Official Maven SHA-1 checksum is malformed");
        }
        return value.toLowerCase(Locale.US);
    }

    private static File installerFile(File root, String loader, String game, String version,
            String fileName) throws IOException {
        File current = root;
        String[] components = {"nexus-prepared", "modloaders", "installers", loader, game,
                version};
        for (String component : components) {
            File next = new File(current, component);
            if (!next.exists() && !next.mkdir() && !next.isDirectory()) {
                throw new IOException("Could not create installer directory");
            }
            assertDirectChild(current, next);
            if (!next.isDirectory()) throw new IOException("Installer path is not a directory");
            current = next;
        }
        File target = new File(current, fileName);
        assertDirectChild(current, target);
        return target;
    }

    private static void assertDirectChild(File parent, File child) throws IOException {
        String expected = new File(parent.getCanonicalFile(), child.getName()).getAbsolutePath();
        if (!expected.equals(child.getCanonicalPath())) {
            throw new IOException("Symlink or escaped installer path refused");
        }
    }

    private static String digestFile(File file) throws IOException {
        MessageDigest digest = messageDigest();
        InputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[32768];
            int count;
            long total = 0;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_INSTALLER_BYTES) throw new IOException("Existing installer exceeds size limit");
                digest.update(buffer, 0, count);
            }
        } finally {
            input.close();
        }
        return hex(digest.digest());
    }

    private static String sha1(byte[] bytes) throws IOException {
        return hex(messageDigest().digest(bytes));
    }

    private static MessageDigest messageDigest() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-1 is unavailable", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.US, "%02x", value & 0xff));
        return result.toString();
    }

    private static void copy(File source, File target) throws IOException {
        InputStream input = new FileInputStream(source);
        FileOutputStream output = new FileOutputStream(target, false);
        try {
            byte[] buffer = new byte[32768];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
            output.getFD().sync();
        } finally {
            try { input.close(); } finally { output.close(); }
        }
    }

    /** Validates fixed HTTPS host/path and permits only same-host, same-path HTTPS redirects. */
    private static URL validateOfficialUrl(String value, String expected) throws IOException {
        URL url;
        URL reference;
        try {
            url = new URL(value);
            reference = new URL(expected);
        } catch (java.net.MalformedURLException e) {
            throw new IOException("Malformed official Maven URL", e);
        }
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null
                || url.getQuery() != null || url.getRef() != null || url.getHost().length() == 0
                || url.getPort() != -1 && url.getPort() != 443
                || !url.getHost().equalsIgnoreCase(reference.getHost())
                || !url.getPath().equals(reference.getPath())) {
            throw new IOException("Maven URL is outside the fixed official HTTPS path");
        }
        return url;
    }

    private static void downloadOfficialFile(String address, long maxBytes, File destination)
            throws IOException {
        URL initial = new URL(address);
        String expectedHost = initial.getHost();
        String expectedPath = initial.getPath();
        URL current = validateOfficialUrl(address, address);
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            HttpsURLConnection connection = null;
            InputStream input = null;
            FileOutputStream output = null;
            try {
                connection = (HttpsURLConnection) current.openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                connection.setUseCaches(false);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "NexusLauncher-installer-downloader/1.0");
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_MOVED_PERM
                        || status == HttpURLConnection.HTTP_MOVED_TEMP || status == 307 || status == 308) {
                    if (redirects == MAX_REDIRECTS) throw new IOException("Too many Maven redirects");
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.length() == 0) throw new IOException("Maven redirect has no Location");
                    URL next = new URL(current, location);
                    URL expected = new URL("https://" + expectedHost + expectedPath);
                    current = validateOfficialUrl(next.toExternalForm(), expected.toExternalForm());
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("Official Maven server returned HTTP " + status);
                }
                if (connection.getContentLength() > maxBytes) {
                    throw new IOException("Official Maven response exceeds size limit");
                }
                input = connection.getInputStream();
                output = new FileOutputStream(destination, false);
                byte[] buffer = new byte[32768];
                int count;
                long total = 0;
                while ((count = input.read(buffer)) != -1) {
                    if (count > maxBytes - total) throw new IOException("Official Maven response exceeds size limit");
                    total += count;
                    output.write(buffer, 0, count);
                }
                output.flush();
                output.getFD().sync();
                return;
            } finally {
                if (input != null) try { input.close(); } catch (IOException ignored) { }
                if (output != null) try { output.close(); } catch (IOException ignored) { }
                if (connection != null) connection.disconnect();
            }
        }
        throw new IOException("Maven redirect limit exceeded");
    }

    private static byte[] getOfficialBytes(String address, int maxBytes) throws IOException {
        URL initial = new URL(address);
        String expectedHost = initial.getHost();
        String expectedPath = initial.getPath();
        URL current = validateOfficialUrl(address, address);
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            HttpsURLConnection connection = null;
            InputStream input = null;
            try {
                connection = (HttpsURLConnection) current.openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                connection.setUseCaches(false);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "NexusLauncher-installer-downloader/1.0");
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_MOVED_PERM
                        || status == HttpURLConnection.HTTP_MOVED_TEMP
                        || status == 307 || status == 308) {
                    if (redirects == MAX_REDIRECTS) throw new IOException("Too many Maven redirects");
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.length() == 0) throw new IOException("Maven redirect has no Location");
                    URL next = new URL(current, location);
                    URL expected = new URL("https://" + expectedHost + expectedPath);
                    current = validateOfficialUrl(next.toExternalForm(), expected.toExternalForm());
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("Official Maven server returned HTTP " + status);
                }
                if (connection.getContentLength() > maxBytes) {
                    throw new IOException("Official Maven response exceeds size limit");
                }
                input = connection.getInputStream();
                ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (count > maxBytes - output.size()) throw new IOException("Official Maven response exceeds size limit");
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            } finally {
                if (input != null) try { input.close(); } catch (IOException ignored) { }
                if (connection != null) connection.disconnect();
            }
        }
        throw new IOException("Maven redirect limit exceeded");
    }

    /** Result of the download step; no installer has been executed. */
    public static final class DownloadResult {
        public final File installerFile;
        public final String gameVersion;
        public final String loaderId;
        public final String loaderVersion;
        public final String officialUrl;
        public final String sha1;
        public final long bytes;
        public final boolean reusedExistingFile;
        public final boolean installerExecuted = false;

        private DownloadResult(File file, String game, String loader, String version,
                String url, String digest, long length, boolean reused) {
            installerFile = file;
            gameVersion = game;
            loaderId = loader;
            loaderVersion = version;
            officialUrl = url;
            sha1 = digest;
            bytes = length;
            reusedExistingFile = reused;
        }
    }

    private static final class InstallerAddress {
        final String installerUrl;
        final String sha1Url;
        final String fileName;
        InstallerAddress(String url, String hash, String name) {
            installerUrl = url;
            sha1Url = hash;
            fileName = name;
        }
    }

    private static final class CatalogCompatibility implements CompatibilitySource {
        @Override public boolean isOfficiallyListed(String game, String loader, String version)
                throws IOException {
            return isListed(CatalogClient.loaders(game, loader), game, loader, version);
        }
    }

    interface CompatibilitySource {
        boolean isOfficiallyListed(String gameVersion, String loaderId, String loaderVersion)
                throws IOException;
    }

    interface ResourceSource {
        byte[] get(String officialUrl, long maxBytes) throws IOException;
        default void download(String officialUrl, long maxBytes, File destination) throws IOException {
            byte[] content = get(officialUrl, maxBytes);
            if (content == null || content.length > maxBytes) throw new IOException("Test resource exceeds limit");
            FileOutputStream output = new FileOutputStream(destination, false);
            try { output.write(content); output.flush(); output.getFD().sync(); }
            finally { output.close(); }
        }
    }

    /** Offline-test seam: still exercises validation, URL construction, hashing, and file safety. */
    static DownloadResult downloadForTest(String game, String loader, String version, File gameDir,
            CompatibilitySource compatibility, ResourceSource resources) throws IOException {
        return downloadInternal(game, loader, version, gameDir, compatibility, resources);
    }

    static String installerUrlForTest(String game, String loader, String version) throws IOException {
        validateVersion(game, "Minecraft version");
        validateVersion(version, "loader version");
        return installerAddress(game, loader, version).installerUrl;
    }

    static URL validateRedirectForTest(String original, String redirect) throws IOException {
        return validateOfficialUrl(redirect, original);
    }

    private static final class OfficialResources implements ResourceSource {
        @Override public byte[] get(String officialUrl, long maxBytes) throws IOException {
            return getOfficialBytes(officialUrl, (int) Math.min(maxBytes, Integer.MAX_VALUE));
        }
        @Override public void download(String officialUrl, long maxBytes, File destination)
                throws IOException {
            downloadOfficialFile(officialUrl, maxBytes, destination);
        }
    }
}
