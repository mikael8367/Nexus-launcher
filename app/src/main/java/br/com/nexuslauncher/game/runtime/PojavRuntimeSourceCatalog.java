package br.com.nexuslauncher.game.runtime;

import java.io.IOException;

/**
 * Immutable source pins for Mojo/Pojav Android ARM64 OpenJDK packages.
 *
 * <p>The digests are copied from scripts/prepare-java-arm64-runtimes.sh and are verified
 * against the complete upstream release ZIP before any inner TAR.XZ member is extracted.
 * The upstream release tag is mutable, but a changed asset cannot pass these pins.</p>
 */
public final class PojavRuntimeSourceCatalog {
    private static final String BASE =
            "https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/download/rolling/";

    private PojavRuntimeSourceCatalog() { }

    public static Source get(int javaMajor) throws IOException {
        switch (javaMajor) {
            case 8:
                return source(8, "jre8-pojav.zip",
                        "a97cf40dc2eb1e642c3b5188260d7c42908a8f603556cc52492bf29d03eab6b3");
            case 17:
                return source(17, "jre17-pojav.zip",
                        "c0f1cf02a567b07ea1e3bba2114eec1657b6e51513c9af7958cae27e4f614440");
            case 21:
                return source(21, "jre21-pojav.zip",
                        "66f909c75319ba538b3181da15b6bf2ec3419f9628b9e9e0670a1bf2de5d7550");
            case 25:
                return source(25, "jre25-pojav.zip",
                        "2fcdc78670a728d10328da77660e9fc092f766e1e92d83ec242c27f0735f5c7e");
            default:
                throw new IOException("Java deve ser 8, 17, 21 ou 25.");
        }
    }

    /** Stable app-private directory name for the pinned package of one Java major. */
    public static String runtimeId(int javaMajor) throws IOException {
        get(javaMajor); // Reject unsupported versions before composing an identifier.
        return "nexus-pojav-java-" + javaMajor + "-arm64-v1";
    }

    private static Source source(int major, String asset, String sha256) {
        return new Source(major, asset, BASE + asset, sha256);
    }

    public static final class Source {
        public final int javaMajor;
        public final String assetName;
        public final String downloadUrl;
        public final String sha256;

        private Source(int javaMajor, String assetName, String downloadUrl, String sha256) {
            this.javaMajor = javaMajor;
            this.assetName = assetName;
            this.downloadUrl = downloadUrl;
            this.sha256 = sha256;
        }
    }
}
