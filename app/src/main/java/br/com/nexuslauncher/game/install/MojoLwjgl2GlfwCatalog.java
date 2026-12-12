package br.com.nexuslauncher.game.install;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Pinned Android ARM64 LWJGL 2 replacement published by MojoLauncher/lwjgl2-glfw.
 * The upstream port README explicitly reports testing with Minecraft 1.12.2 and Forge 1.12.2.
 */
public final class MojoLwjgl2GlfwCatalog {
    public static final String VERSION = "2.9.4-mojo";
    public static final String RELEASE_BASE =
            "https://github.com/MojoLauncher/lwjgl2-glfw/releases/download/vv8m/";
    public static final String NATIVE_CLASSIFIER = "natives-linux-arm64";

    private static final Set<String> MAPPED_VERSIONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "2.9.4-nightly-20150209",
                    "2.9.4+legacyfabric.17",
                    "2.9.4-babric.1",
                    "2.9.3",
                    "2.9.1",
                    "2.9.1-nightly-20131120",
                    "2.9.0")));

    private MojoLwjgl2GlfwCatalog() { }

    /** Returns the upstream replacement coordinate, or null for an unknown library/version. */
    public static String replacementCoordinate(String coordinate) {
        if (coordinate == null) return null;
        String[] parts = coordinate.split(":", -1);
        if (parts.length != 3 || !"org.lwjgl.lwjgl".equals(parts[0])
                || !MAPPED_VERSIONS.contains(parts[2])) return null;
        if (!("lwjgl".equals(parts[1]) || "lwjgl-platform".equals(parts[1])
                || "lwjgl_util".equals(parts[1]))) return null;
        return parts[0] + ":" + parts[1] + ":" + VERSION;
    }

    public static boolean isSkippedCoordinate(String coordinate) {
        return "net.java.jinput:jinput-platform:2.0.5".equals(coordinate);
    }

    public static boolean isSupportedNativeClassifier(String coordinate, String classifier) {
        return replacementCoordinate(coordinate) != null
                && coordinate.startsWith("org.lwjgl.lwjgl:lwjgl-platform:")
                && NATIVE_CLASSIFIER.equals(classifier);
    }

    public static boolean isSupportedNativeMapping(String coordinate, String mapping) {
        return replacementCoordinate(coordinate) != null
                && coordinate.startsWith("org.lwjgl.lwjgl:lwjgl-platform:")
                && NATIVE_CLASSIFIER.equals(mapping);
    }

    public static boolean isLwjgl2Coordinate(String coordinate) {
        return replacementCoordinate(coordinate) != null;
    }

    public static boolean hasSupportedLwjgl2(java.util.List<String> coordinates) {
        if (coordinates == null) return false;
        for (String coordinate : coordinates) {
            if (isLwjgl2Coordinate(coordinate)) return true;
        }
        return false;
    }
}
