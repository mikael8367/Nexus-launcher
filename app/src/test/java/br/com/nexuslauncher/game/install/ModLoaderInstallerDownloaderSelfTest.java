package br.com.nexuslauncher.game.install;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;

/** Standalone offline tests for official Forge/NeoForge installer coordinates and file safety. */
public final class ModLoaderInstallerDownloaderSelfTest {
    private static int checks;

    private ModLoaderInstallerDownloaderSelfTest() { }

    public static void main(String[] args) throws Exception {
        check(("https://maven.neoforged.net/releases/net/neoforged/forge/"
                        + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar")
                        .equals(ModLoaderInstallerDownloader.installerUrlForTest(
                                "1.20.1", "neoforge", "1.20.1-47.1.106")),
                "NeoForge 1.20.1 uses official legacy forge coordinate");
        check(("https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                        + "21.1.268/neoforge-21.1.268-installer.jar")
                        .equals(ModLoaderInstallerDownloader.installerUrlForTest(
                                "1.21.1", "neoforge", "21.1.268")),
                "modern NeoForge coordinate remains unchanged");
        check(("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                        + "1.20.1-47.4.0/forge-1.20.1-47.4.0-installer.jar")
                        .equals(ModLoaderInstallerDownloader.installerUrlForTest(
                                "1.20.1", "forge", "47.4.0")),
                "Forge coordinate remains unchanged");

        final byte[] installer = "offline installer fixture".getBytes("UTF-8");
        final String hash = sha1(installer);
        File gameDir = Files.createTempDirectory("installer-loader-test").toFile();
        try {
            ModLoaderInstallerDownloader.DownloadResult first =
                    ModLoaderInstallerDownloader.downloadForTest("1.20.1", "neoforge",
                            "1.20.1-47.1.106", gameDir,
                            (game, loader, version) -> "1.20.1".equals(game)
                                    && "neoforge".equals(loader)
                                    && "1.20.1-47.1.106".equals(version),
                            (url, limit) -> url.endsWith(".sha1")
                                    ? hash.getBytes("US-ASCII") : installer);
            check(!first.reusedExistingFile && !first.installerExecuted,
                    "fixture downloaded without executing installer");
            check("forge-1.20.1-47.1.106-installer.jar".equals(first.installerFile.getName()),
                    "legacy installer filename matches artifact coordinate");
            check(hash.equals(first.sha1) && first.bytes == installer.length,
                    "downloaded fixture matches Maven SHA-1 and length");
            check(java.util.Arrays.equals(installer, Files.readAllBytes(first.installerFile.toPath())),
                    "downloaded fixture bytes saved");

            ModLoaderInstallerDownloader.DownloadResult reused =
                    ModLoaderInstallerDownloader.downloadForTest("1.20.1", "neoforge",
                            "1.20.1-47.1.106", gameDir,
                            (game, loader, version) -> true,
                            (url, limit) -> hash.getBytes("US-ASCII"));
            check(reused.reusedExistingFile, "existing installer reused only after checksum match");

            final String wrongHash = sha1("other content".getBytes("UTF-8"));
            fails(() -> ModLoaderInstallerDownloader.downloadForTest("1.20.1", "neoforge",
                    "1.20.1-47.1.106", gameDir, (game, loader, version) -> true,
                    (url, limit) -> wrongHash.getBytes("US-ASCII")),
                    "conflicting installer never overwritten");
            check(java.util.Arrays.equals(installer, Files.readAllBytes(first.installerFile.toPath())),
                    "conflicting existing installer remains untouched");
        } finally {
            delete(gameDir);
        }
        System.out.println("PASS: " + checks + " assertions");
    }

    private static String sha1(byte[] data) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-1").digest(data);
        StringBuilder result = new StringBuilder(hash.length * 2);
        for (byte value : hash) result.append(String.format(Locale.US, "%02x", value & 0xff));
        return result.toString();
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    private static void fails(Checked action, String message) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected failure: " + message);
        } catch (IOException expected) {
            checks++;
        }
    }

    private interface Checked { void run() throws Exception; }

    private static void delete(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) delete(child);
        }
        file.delete();
    }
}
