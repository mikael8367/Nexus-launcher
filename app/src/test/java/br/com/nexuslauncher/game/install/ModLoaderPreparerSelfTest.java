package br.com.nexuslauncher.game.install;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Standalone JDK 8 security tests; --network checks current official profiles, no artifacts. */
public final class ModLoaderPreparerSelfTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        testJsonAndProfiles();
        testCoordinatesAndUrls();
        testVersionsAndPaths();
        if (args.length > 0 && "--network".equals(args[0])) testOfficialMetadata();
        System.out.println("PASS: " + checks + " assertions (JSON/profile validation, HTTPS allowlist, Maven paths, traversal/version attacks" + (args.length > 0 ? ", official metadata APIs" : "") + ")");
    }
    private static void testJsonAndProfiles() throws Exception {
        Object json = ModLoaderPreparer.parseJsonForTest("{\"id\":\"fabric-loader-0.16.14-1.20.1\",\"n\":12,\"ok\":true,\"s\":\"\\u00e9\",\"a\":[null,false]}");
        check(json instanceof java.util.Map, "JSON object parsed");
        check("é".equals(((java.util.Map<?, ?>) json).get("s")), "unicode escape decoded");
        fails(() -> ModLoaderPreparer.parseJsonForTest("{\"x\":1,\"x\":2}"), "duplicate JSON keys rejected");
        fails(() -> ModLoaderPreparer.parseJsonForTest("{\"x\":01}"), "invalid JSON numbers rejected");
        String fabric = "{\"id\":\"fabric-loader-0.16.14-1.20.1\",\"inheritsFrom\":\"1.20.1\",\"mainClass\":\"net.fabricmc.loader.impl.launch.knot.KnotClient\",\"libraries\":[{\"name\":\"org.ow2.asm:asm:9.8\",\"url\":\"https://maven.fabricmc.net/\",\"sha1\":\"dc19ecb3f7889b7860697215cae99c0f9b6f6b4b\"}]}";
        ModLoaderPreparer.validateProfileForTest(fabric, ModLoaderPreparer.Loader.FABRIC, "1.20.1", "fabric-loader-0.16.14-1.20.1");
        check(true, "official-shape Fabric profile accepted");
        String quilt = "{\"id\":\"quilt-loader-0.26.4-1.20.1\",\"inheritsFrom\":\"1.20.1\",\"mainClass\":\"org.quiltmc.loader.impl.launch.knot.KnotClient\",\"libraries\":[{\"name\":\"org.quiltmc:quilt-json5:1.0.4+final\",\"url\":\"https://maven.quiltmc.org/repository/release/\"}]}";
        ModLoaderPreparer.validateProfileForTest(quilt, ModLoaderPreparer.Loader.QUILT, "1.20.1", "quilt-loader-0.26.4-1.20.1");
        check(true, "official-shape Quilt profile accepted");
        fails(() -> ModLoaderPreparer.validateProfileForTest(fabric, ModLoaderPreparer.Loader.QUILT, "1.20.1", "fabric-loader-0.16.14-1.20.1"), "wrong loader profile rejected");
        fails(() -> ModLoaderPreparer.validateProfileForTest(fabric.replace("1.20.1", "1.20.2"), ModLoaderPreparer.Loader.FABRIC, "1.20.1", "fabric-loader-0.16.14-1.20.1"), "profile version mismatch rejected");
        String malicious = fabric.replace("org.ow2.asm:asm:9.8", "org.bad:asm:../../evil");
        fails(() -> ModLoaderPreparer.validateProfileForTest(malicious, ModLoaderPreparer.Loader.FABRIC, "1.20.1", "fabric-loader-0.16.14-1.20.1"), "malicious coordinate rejected");
        String badRepo = fabric.replace("https://maven.fabricmc.net/", "https://maven.fabricmc.net.attacker.invalid/");
        fails(() -> ModLoaderPreparer.validateProfileForTest(badRepo, ModLoaderPreparer.Loader.FABRIC, "1.20.1", "fabric-loader-0.16.14-1.20.1"), "host suffix spoofing rejected");
    }
    private static void testCoordinatesAndUrls() throws Exception {
        check("org/ow2/asm/asm/9.8/asm-9.8.jar".equals(ModLoaderPreparer.mavenPathForTest("org.ow2.asm:asm:9.8")), "Maven coordinate to path");
        check("org/example/thing/1.0/thing-1.0-natives.jar".equals(ModLoaderPreparer.mavenPathForTest("org.example:thing:1.0:natives")), "classifier path");
        check("https://maven.quiltmc.org/repository/release/org/quiltmc/a/1/a-1.jar".equals(ModLoaderPreparer.repositoryUrlForTest("https://maven.quiltmc.org/repository/release/", "org/quiltmc/a/1/a-1.jar")), "Quilt repository resolution");
        fails(() -> ModLoaderPreparer.mavenPathForTest("org.example:a:../escape"), "version traversal coordinate refused");
        fails(() -> ModLoaderPreparer.mavenPathForTest("org..evil:a:1"), "group traversal coordinate refused");
        fails(() -> ModLoaderPreparer.mavenPathForTest("org.example:a:1/../../x"), "slash in Maven version refused");
        fails(() -> ModLoaderPreparer.repositoryUrlForTest("http://maven.fabricmc.net/", "g/a/1/a.jar"), "HTTP downgrade refused");
        fails(() -> ModLoaderPreparer.repositoryUrlForTest("https://maven.fabricmc.net.attacker.invalid/", "g/a/1/a.jar"), "non-official repository refused");
        fails(() -> ModLoaderPreparer.repositoryUrlForTest("https://maven.fabricmc.net:444/", "g/a/1/a.jar"), "nonstandard HTTPS port refused");
        fails(() -> ModLoaderPreparer.repositoryUrlForTest("https://maven.quiltmc.org/", "g/a/1/a.jar"), "wrong Quilt repository path refused");
        fails(() -> ModLoaderPreparer.safeArtifactUrlForTest("https://maven.fabricmc.net/g/a/1/a.jar?x=1", "https://maven.fabricmc.net/g/a/1/a.jar"), "artifact URL query refused");
        fails(() -> ModLoaderPreparer.safeArtifactUrlForTest("https://evil.invalid/g/a/1/a.jar", "https://maven.fabricmc.net/g/a/1/a.jar"), "artifact URL host spoof rejected");
    }
    private static void testVersionsAndPaths() throws Exception {
        ModLoaderPreparer.validateTokenForTest("1.20.1-pre2"); check(true, "valid prerelease token");
        for (String x : new String[] {"../x", "1.20/evil", "%2e%2e", "..", "1.20.1?x", " version"})
            fails(() -> ModLoaderPreparer.validateTokenForTest(x), "malicious version rejected: " + x);
        File root = Files.createTempDirectory("modloader-safe-path").toFile();
        try {
            String child = ModLoaderPreparer.safePathForTest(root, "org/example/a/1/a-1.jar");
            check(child.startsWith(root.getCanonicalPath() + File.separator), "valid artifact remains below root");
            for (String x : new String[] {"../outside", "org/../../outside", "/absolute/file", "org\\..\\x", "org//a"})
                fails(() -> ModLoaderPreparer.safePathForTest(root, x), "traversal path refused: " + x);
        } finally { delete(root); }
    }
    private static void testOfficialMetadata() throws Exception {
        File fabricDir = Files.createTempDirectory("fabric-metadata-test").toFile();
        File quiltDir = Files.createTempDirectory("quilt-metadata-test").toFile();
        try {
            ModLoaderPreparer.PreparedProfile f = ModLoaderPreparer.prepare(ModLoaderPreparer.Loader.FABRIC, "1.20.1", "0.16.14", fabricDir);
            check(f.profileFile.isFile() && f.metadataFile.isFile() && f.artifactCount() > 0, "live Fabric metadata/profile validated and saved");
            check(!f.installerExecuted && !f.gameVersionFilesModified, "Fabric prepare did not execute/install");
            ModLoaderPreparer.PreparedProfile q = ModLoaderPreparer.prepare(ModLoaderPreparer.Loader.QUILT, "1.20.1", "0.26.4", quiltDir);
            check(q.profileFile.isFile() && q.metadataFile.isFile() && q.artifactCount() > 0, "live Quilt metadata/profile validated and saved");
            check(!q.installerExecuted && !q.gameVersionFilesModified, "Quilt prepare did not execute/install");
        } finally { delete(fabricDir); delete(quiltDir); }
    }
    private static void check(boolean value,String label) { checks++; if(!value)throw new AssertionError(label); }
    private static void fails(Checked action,String label)throws Exception {try{action.run();throw new AssertionError("Expected failure: "+label);}catch(IOException expected){checks++;}}
    private interface Checked {void run()throws Exception;}
    private static void delete(File f) {if(f.isDirectory()){File[] c=f.listFiles();if(c!=null)for(File x:c)delete(x);}f.delete();}
}
