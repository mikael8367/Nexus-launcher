package br.com.nexuslauncher.game.launch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;

/** Standalone host fixtures: never starts Minecraft or executes downloaded binaries. */
public final class LaunchInvocationPreparerIntegritySelfTest {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static int checks;

    public static void main(String[] args) throws Exception {
        testVerifiedArtifactsAccepted();
        testLegacyMetadataWithoutHashesAccepted();
        testMissingAssetRejected();
        testCorruptedLibraryRejected();
        testMalformedAndPartialMetadataRejected();
        testExcessiveDeclaredSizeRejected();
        testAssetWithoutIntegrityRejected();
        testConflictingRepeatedLibraryRejected();
        System.out.println("PASS: " + checks + " integrity assertions (success, legacy, missing, corrupt, malformed)");
    }

    private static void testVerifiedArtifactsAccepted() throws Exception {
        Fixture fixture = new Fixture(true);
        try {
            LaunchPlan plan = LaunchInvocationPreparer.prepare(fixture.request());
            check("fixture".equals(plan.versionId), "metadata-verified fixture prepares a non-executable plan");
        } finally { fixture.close(); }
    }

    private static void testLegacyMetadataWithoutHashesAccepted() throws Exception {
        Fixture fixture = new Fixture(false);
        try {
            LaunchInvocationPreparer.prepare(fixture.request());
            check(true, "old metadata without checksum/size pairs remains supported");
        } finally { fixture.close(); }
    }

    private static void testMissingAssetRejected() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            check(fixture.assetObject.delete(), "remove asset fixture");
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "missing indexed asset is rejected");
        } finally { fixture.close(); }
    }

    private static void testCorruptedLibraryRejected() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            byte[] corrupted = bytes("library-fixture");
            corrupted[0] ^= 1; // Keep the declared length, so the checksum comparison is exercised.
            Files.write(fixture.library.toPath(), corrupted);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "library SHA-1 mismatch is rejected");
        } finally { fixture.close(); }
    }

    private static void testMalformedAndPartialMetadataRejected() throws Exception {
        final Fixture malformed = new Fixture(true);
        try {
            malformed.metadata.getJSONObject("assetIndex").put("sha1", "not-a-sha1");
            writeJson(malformed.versionJson, malformed.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(malformed.request());
            }}, "malformed index checksum is rejected");
        } finally { malformed.close(); }

        final Fixture partial = new Fixture(true);
        try {
            JSONObject artifact = partial.metadata.getJSONArray("libraries").getJSONObject(0)
                    .getJSONObject("downloads").getJSONObject("artifact");
            artifact.remove("size");
            writeJson(partial.versionJson, partial.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(partial.request());
            }}, "partial checksum metadata is rejected");
        } finally { partial.close(); }
    }

    private static void testExcessiveDeclaredSizeRejected() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            JSONObject artifact = fixture.metadata.getJSONArray("libraries").getJSONObject(0)
                    .getJSONObject("downloads").getJSONObject("artifact");
            artifact.put("size", 1024L * 1024L * 1024L + 1L);
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "excessive declared artifact size is rejected");
        } finally { fixture.close(); }
    }

    private static void testAssetWithoutIntegrityRejected() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            JSONObject index = new JSONObject().put("objects", new JSONObject().put("missing", new JSONObject()));
            byte[] indexBytes = index.toString().getBytes(UTF8);
            write(new File(fixture.root, "assets/indexes/fixture.json"), indexBytes);
            fixture.metadata.getJSONObject("assetIndex").put("sha1", sha1(indexBytes)).put("size", indexBytes.length);
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "asset without hash and size is rejected");
        } finally { fixture.close(); }
    }

    private static void testConflictingRepeatedLibraryRejected() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            JSONArray libraries = fixture.metadata.getJSONArray("libraries");
            JSONObject duplicate = new JSONObject(libraries.getJSONObject(0).toString());
            duplicate.getJSONObject("downloads").getJSONObject("artifact")
                    .put("sha1", "0000000000000000000000000000000000000000");
            libraries.put(duplicate);
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "conflicting metadata for a repeated library is rejected");
        } finally { fixture.close(); }
    }

    private static final class Fixture {
        final File root, versionJson, library, assetObject;
        final JSONObject metadata;
        private final byte[] clientBytes = bytes("client-fixture");
        private final byte[] libraryBytes = bytes("library-fixture");
        private final byte[] assetBytes = bytes("asset-fixture");

        Fixture(boolean withIntegrity) throws Exception {
            root = Files.createTempDirectory("launch-integrity-fixture").toFile();
            File versions = mkdir("versions/fixture");
            File libraries = mkdir("libraries/test/lib/1");
            File assets = mkdir("assets");
            mkdir("assets/indexes");
            File assetObjects = mkdir("assets/objects/" + sha1(assetBytes).substring(0, 2));
            mkdir("game"); mkdir("natives");
            versionJson = new File(versions, "fixture.json");
            write(new File(versions, "fixture.jar"), clientBytes);
            library = new File(libraries, "lib-1.jar"); write(library, libraryBytes);
            assetObject = new File(assetObjects, sha1(assetBytes)); write(assetObject, assetBytes);

            JSONObject object = new JSONObject().put("hash", sha1(assetBytes)).put("size", assetBytes.length);
            JSONObject objects = new JSONObject().put("assets/example.txt", object);
            JSONObject index = new JSONObject().put("objects", objects);
            byte[] indexBytes = index.toString().getBytes(UTF8);
            write(new File(assets, "indexes/fixture.json"), indexBytes);

            JSONObject assetInfo = new JSONObject().put("id", "fixture");
            if (withIntegrity) assetInfo.put("sha1", sha1(indexBytes)).put("size", indexBytes.length);
            JSONObject artifact = new JSONObject().put("path", "test/lib/1/lib-1.jar");
            if (withIntegrity) artifact.put("sha1", sha1(libraryBytes)).put("size", libraryBytes.length);
            JSONObject libraryEntry = new JSONObject().put("name", "test:lib:1")
                    .put("downloads", new JSONObject().put("artifact", artifact));
            JSONObject clientInfo = new JSONObject();
            if (withIntegrity) clientInfo.put("sha1", sha1(clientBytes)).put("size", clientBytes.length);
            metadata = new JSONObject().put("id", "fixture")
                    .put("mainClass", "example.Main")
                    .put("javaVersion", new JSONObject().put("majorVersion", 17))
                    .put("assetIndex", assetInfo)
                    .put("downloads", new JSONObject().put("client", clientInfo))
                    .put("libraries", new JSONArray().put(libraryEntry))
                    .put("arguments", new JSONObject().put("jvm", new JSONArray())
                            .put("game", new JSONArray().put("--username").put("${auth_player_name}")));
            writeJson(versionJson, metadata);
            File runtime = new File(mkdir("runtime"), "java-fixture");
            write(runtime, new byte[] {1});
            if (!runtime.setExecutable(true, false) || !runtime.canExecute())
                throw new IOException("Host could not mark fixture runtime executable");
        }

        LaunchInvocationPreparer.Request request() {
            File versions = new File(root, "versions");
            return new LaunchInvocationPreparer.Request(versionJson, versions, new File(root, "libraries"),
                    new File(root, "assets"), new File(root, "game"), new File(root, "natives"),
                    new LaunchInvocationPreparer.RuntimeInfo(new File(root, "runtime/java-fixture"), 17, true),
                    new LaunchInvocationPreparer.Platform("linux", "aarch64", "test", "64", ":"),
                    new LaunchInvocationPreparer.Identity("Mikael",
                            LaunchInvocationPreparer.Identity.offlineUuid("Mikael"), "0", "legacy", null, null),
                    Collections.<String, Boolean>emptyMap(), Collections.<File>emptyList(), 1024, 1280, 720, "test");
        }

        private File mkdir(String relative) throws IOException {
            File file = new File(root, relative);
            if (!file.isDirectory() && !file.mkdirs()) throw new IOException("Could not create fixture directory " + relative);
            return file;
        }

        void close() { deleteTree(root); }
    }

    private static void writeJson(File file, JSONObject value) throws IOException {
        write(file, value.toString().getBytes(UTF8));
    }
    private static void write(File file, byte[] value) throws IOException { Files.write(file.toPath(), value); }
    private static byte[] bytes(String value) { return value.getBytes(UTF8); }
    private static String sha1(byte[] value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(value);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] output = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int v = digest[i] & 255;
            output[i * 2] = hex[v >>> 4]; output[i * 2 + 1] = hex[v & 15];
        }
        return new String(output);
    }
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static void fails(Checked action, String message) throws Exception {
        try { action.run(); throw new AssertionError("Expected IOException: " + message); }
        catch (IOException expected) { checks++; }
    }
    private static void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }
    private interface Checked { void run() throws Exception; }
}
