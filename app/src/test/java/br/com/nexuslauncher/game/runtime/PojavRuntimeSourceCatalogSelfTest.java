package br.com.nexuslauncher.game.runtime;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** Host regression tests for the pinned Android ARM64 runtime source catalog. */
public final class PojavRuntimeSourceCatalogSelfTest {
    private PojavRuntimeSourceCatalogSelfTest() { }

    public static void main(String[] args) throws Exception {
        int[] majors = {8, 17, 21, 25};
        Set<String> ids = new HashSet<String>();
        for (int major : majors) {
            PojavRuntimeSourceCatalog.Source source = PojavRuntimeSourceCatalog.get(major);
            check(source.javaMajor == major, "major matches lookup");
            check(source.downloadUrl.startsWith("https://github.com/MojoLauncher/"
                    + "android-openjdk-build-multiarch/releases/download/rolling/"),
                    "download URL is pinned to upstream repository over HTTPS");
            check(source.assetName.equals("jre" + major + "-pojav.zip"),
                    "expected upstream asset name");
            check(source.sha256.matches("[0-9a-f]{64}"), "SHA-256 has 64 lowercase hexadecimal digits");
            check(PojavRuntimeSourceCatalog.runtimeId(major).equals(
                    "nexus-pojav-java-" + major + "-arm64-v1"), "stable runtime identifier");
            check(ids.add(PojavRuntimeSourceCatalog.runtimeId(major)), "runtime IDs are unique");
        }
        expectUnsupported(11);
        expectUnsupported(0);
        System.out.println("PojavRuntimeSourceCatalogSelfTest: PASS (26 assertions)");
    }

    private static void expectUnsupported(int major) throws Exception {
        boolean rejected = false;
        try { PojavRuntimeSourceCatalog.get(major); }
        catch (IOException expected) { rejected = true; }
        check(rejected, "unsupported Java major rejected");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
