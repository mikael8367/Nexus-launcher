package br.com.nexuslauncher.game.install;

import java.util.Arrays;
import java.util.Collections;

public final class MojoLwjgl2GlfwCatalogSelfTest {
    private static int checks;
    private MojoLwjgl2GlfwCatalogSelfTest() { }

    public static void main(String[] args) {
        mapsMinecraft112Coordinates();
        rejectsUnknownCoordinates();
        skipsJinputPlatform();
        acceptsOnlyArm64LwjglNative();
        detectsLwjgl2LibrarySets();
        System.out.println("MojoLwjgl2GlfwCatalogSelfTest: OK (" + checks + " checks)");
    }

    private static void mapsMinecraft112Coordinates() {
        String[] oldVersions = {"2.9.4-nightly-20150209", "2.9.3", "2.9.1", "2.9.0"};
        for (String version : oldVersions) {
            check(("org.lwjgl.lwjgl:lwjgl:" + MojoLwjgl2GlfwCatalog.VERSION).equals(
                    MojoLwjgl2GlfwCatalog.replacementCoordinate("org.lwjgl.lwjgl:lwjgl:" + version)),
                    "LWJGL maps " + version);
            check(("org.lwjgl.lwjgl:lwjgl-platform:" + MojoLwjgl2GlfwCatalog.VERSION).equals(
                    MojoLwjgl2GlfwCatalog.replacementCoordinate("org.lwjgl.lwjgl:lwjgl-platform:" + version)),
                    "platform maps " + version);
            check(("org.lwjgl.lwjgl:lwjgl_util:" + MojoLwjgl2GlfwCatalog.VERSION).equals(
                    MojoLwjgl2GlfwCatalog.replacementCoordinate("org.lwjgl.lwjgl:lwjgl_util:" + version)),
                    "util maps " + version);
        }
    }

    private static void rejectsUnknownCoordinates() {
        check(MojoLwjgl2GlfwCatalog.replacementCoordinate(null) == null, "null rejected");
        check(MojoLwjgl2GlfwCatalog.replacementCoordinate("org.lwjgl:lwjgl:3.3.6") == null,
                "LWJGL 3 untouched");
        check(MojoLwjgl2GlfwCatalog.replacementCoordinate("org.lwjgl.lwjgl:lwjgl:2.9.4") == null,
                "unlisted LWJGL 2 version rejected");
        check(MojoLwjgl2GlfwCatalog.replacementCoordinate("org.lwjgl.lwjgl:lwjgl:../../evil") == null,
                "unsafe version rejected");
    }

    private static void skipsJinputPlatform() {
        check(MojoLwjgl2GlfwCatalog.isSkippedCoordinate("net.java.jinput:jinput-platform:2.0.5"),
                "Mojo's Android input backend skips JInput native platform");
        check(!MojoLwjgl2GlfwCatalog.isSkippedCoordinate("net.java.jinput:jinput:2.0.5"),
                "JInput Java API is not skipped");
    }

    private static void acceptsOnlyArm64LwjglNative() {
        String platform = "org.lwjgl.lwjgl:lwjgl-platform:2.9.4-mojo";
        check(MojoLwjgl2GlfwCatalog.isSupportedNativeClassifier(platform, "natives-linux-arm64"),
                "ARM64 classifier accepted");
        check(!MojoLwjgl2GlfwCatalog.isSupportedNativeClassifier(platform, "natives-linux"),
                "desktop classifier rejected");
        check(!MojoLwjgl2GlfwCatalog.isSupportedNativeClassifier("org.lwjgl.lwjgl:lwjgl:2.9.4-mojo",
                "natives-linux-arm64"), "non-platform artifact rejected");
        check(MojoLwjgl2GlfwCatalog.isSupportedNativeMapping(platform, "natives-linux-arm64"),
                "ARM64 native mapping accepted");
    }

    private static void detectsLwjgl2LibrarySets() {
        check(MojoLwjgl2GlfwCatalog.hasSupportedLwjgl2(Arrays.asList(
                "net.java.jinput:jinput:2.0.5", "org.lwjgl.lwjgl:lwjgl:2.9.3")),
                "detects a supported LWJGL 2 dependency");
        check(!MojoLwjgl2GlfwCatalog.hasSupportedLwjgl2(Collections.singletonList(
                "org.lwjgl:lwjgl:3.3.6")), "does not classify LWJGL 3 as LWJGL 2");
    }

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError("Failed: " + message);
    }
}
