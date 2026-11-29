package br.com.nexuslauncher.install;

import java.io.IOException;

/**
 * Builds a non-executing reference to the official Forge installer artifact in Forge Maven.
 * Creating this value does not download the installer, run it, install Forge, or imply that a
 * Java runtime/launcher engine is available. The caller must obtain the exact version pair from
 * trusted Forge version metadata before calling this factory.
 */
public final class ForgeInstallerReference {
    private static final String MAVEN_BASE =
            "https://maven.minecraftforge.net/net/minecraftforge/forge/";

    public final String minecraftVersion;
    public final String forgeVersion;
    public final String mavenCoordinateVersion;
    public final String installerUrl;
    public final boolean installationPerformed = false;

    private ForgeInstallerReference(String minecraftVersion, String forgeVersion,
                                    String coordinateVersion, String installerUrl) {
        this.minecraftVersion = minecraftVersion;
        this.forgeVersion = forgeVersion;
        this.mavenCoordinateVersion = coordinateVersion;
        this.installerUrl = installerUrl;
    }

    /**
     * Returns the URL for {@code net.minecraftforge:forge:<minecraft>-<forge>-installer.jar}.
     * Both version strings are treated as single Maven/path components; arbitrary URLs and path
     * fragments are not accepted. This method intentionally performs no network request.
     */
    public static ForgeInstallerReference forVersions(String minecraftVersion, String forgeVersion)
            throws IOException {
        String game = validateToken(minecraftVersion, "Minecraft version");
        String forge = validateToken(forgeVersion, "Forge version");
        String coordinate = game + "-" + forge;
        String encodedCoordinate = encodePathSegment(coordinate);
        String encodedArtifact = encodePathSegment("forge-" + coordinate + "-installer.jar");
        String url = MAVEN_BASE + encodedCoordinate + "/" + encodedArtifact;
        return new ForgeInstallerReference(game, forge, coordinate, url);
    }

    private static String validateToken(String value, String label) throws IOException {
        if (value == null || !value.equals(value.trim()) || value.length() == 0
                || value.length() > 64 || !value.matches("[A-Za-z0-9][A-Za-z0-9._+-]*")
                || value.contains("..")) {
            throw new IOException("Invalid " + label + "; provide an exact version from Forge metadata");
        }
        return value;
    }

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
}
