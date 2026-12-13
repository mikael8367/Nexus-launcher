package br.com.nexuslauncher.game.launch;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;

/** Standalone host fixtures: never starts Minecraft or executes downloaded binaries. */
public final class LaunchInvocationPreparerIntegritySelfTest {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static int checks;

    public static void main(String[] args) throws Exception {
        testVerifiedArtifactsAccepted();
        testAdditionalNativeLibraryDirectoryIncluded();
        testLwjglNativeLookupPathIsPreparedAndProtected();
        testLegacyMetadataWithoutHashesAccepted();
        testMissingAssetRejected();
        testCorruptedLibraryRejected();
        testMalformedAndPartialMetadataRejected();
        testExcessiveDeclaredSizeRejected();
        testAssetWithoutIntegrityRejected();
        testConflictingRepeatedLibraryRejected();
        testMixedInheritancePrecedence();
        testInheritedArgumentsPreserveOrderAndPlaceholders();
        testLegacyArgumentsExpandKnownPlaceholders();
        testAmbiguousModernArgumentsRejectedEvenWithLegacyFallback();
        testMalformedInheritedArgumentsCannotBeHidden();
        testUnknownLegacyPlaceholderRejected();
        testJniArgumentVectorValidation();
        testLoggingConfiguration();
        System.out.println("PASS: " + checks + " preparation assertions (integrity, inheritance, modern/legacy arguments, placeholders)");
    }

    private static void testVerifiedArtifactsAccepted() throws Exception {
        Fixture fixture = new Fixture(true);
        try {
            LaunchPlan plan = LaunchInvocationPreparer.prepare(fixture.request());
            check("fixture".equals(plan.versionId), "metadata-verified fixture prepares a non-executable plan");
        } finally { fixture.close(); }
    }

    private static void testAdditionalNativeLibraryDirectoryIncluded() throws Exception {
        Fixture fixture = new Fixture(true);
        try {
            File appNativeLibraries = fixture.mkdir("app-native-libraries");
            fixture.metadata.getJSONObject("arguments").put("jvm",
                    new JSONArray().put("-Djava.library.path=${natives_directory}"));
            writeJson(fixture.versionJson, fixture.metadata);
            LaunchPlan plan = LaunchInvocationPreparer.prepare(fixture.request(appNativeLibraries));
            String expected = "-Djava.library.path=" + appNativeLibraries.getCanonicalPath()
                    + File.pathSeparator + new File(fixture.root, "natives").getCanonicalPath();
            check(plan.jvmArguments.contains(expected),
                    "packaged Android native libraries are appended to the checked game natives path");
            check(plan.jvmArguments.contains("-Dorg.lwjgl.librarypath=" + expected.substring("-Djava.library.path=".length())),
                    "LWJGL 2 receives the same verified app-first native search path");
        } finally { fixture.close(); }
    }

    private static void testLwjglNativeLookupPathIsPreparedAndProtected() throws Exception {
        Fixture fixture = new Fixture(true);
        try {
            LaunchPlan plan = LaunchInvocationPreparer.prepare(fixture.request());
            String expected = "-Dorg.lwjgl.librarypath="
                    + GameNativeLibraryPath.compose(new File(fixture.root, "natives"), null);
            check(plan.jvmArguments.contains(expected),
                    "LWJGL 2 receives the checked native lookup path");
        } finally { fixture.close(); }

        final Fixture conflicting = new Fixture(true);
        try {
            conflicting.metadata.getJSONObject("arguments").put("jvm",
                    new JSONArray().put("-Dorg.lwjgl.librarypath=/tmp/untrusted-natives"));
            writeJson(conflicting.versionJson, conflicting.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(conflicting.request());
            }}, "version metadata cannot redirect LWJGL native loading outside the verified extraction root");
        } finally { conflicting.close(); }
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

    private static void testMixedInheritancePrecedence() throws Exception {
        java.lang.reflect.Method merge = LaunchInvocationPreparer.class.getDeclaredMethod("merge", JSONObject.class, JSONObject.class);
        merge.setAccessible(true);
        JSONObject legacy = new JSONObject().put("minecraftArguments", "--legacy");
        JSONObject modern = new JSONObject().put("arguments", new JSONObject()
                .put("game", new JSONArray().put("--modern"))
                .put("jvm", new JSONArray().put("-Dfixture=true")));
        JSONObject modernChild = (JSONObject) merge.invoke(null, legacy, modern);
        check(!modernChild.has("minecraftArguments") && modernChild.getJSONObject("arguments").has("game"),
                "modern child replaces inherited legacy game arguments");
        JSONObject legacyChild = (JSONObject) merge.invoke(null, modern, legacy);
        check(legacyChild.has("minecraftArguments") && !legacyChild.getJSONObject("arguments").has("game")
                && legacyChild.getJSONObject("arguments").has("jvm"),
                "legacy child replaces inherited modern game arguments without losing JVM arguments");
    }

    private static void testInheritedArgumentsPreserveOrderAndPlaceholders() throws Exception {
        Fixture fixture = new Fixture(true);
        try {
            File parentDirectory = new File(fixture.root, "versions/parent");
            if (!parentDirectory.mkdirs()) throw new IOException("Could not create parent version fixture");
            write(new File(parentDirectory, "parent.jar"), fixture.clientBytes);

            JSONObject parent = new JSONObject(fixture.metadata.toString()).put("id", "parent");
            JSONObject parentArgs = new JSONObject()
                    .put("jvm", new JSONArray().put("-Dfixture.parent=true"))
                    .put("game", new JSONArray().put("--username").put("${auth_player_name}")
                            .put("--versionType").put("${version_type}"));
            parent.put("arguments", parentArgs);
            writeJson(new File(parentDirectory, "parent.json"), parent);

            fixture.metadata.put("inheritsFrom", "parent");
            fixture.metadata.put("arguments", new JSONObject()
                    .put("jvm", new JSONArray())
                    .put("game", new JSONArray().put("--resolution")
                            .put("${resolution_width}x${resolution_height}")));
            writeJson(fixture.versionJson, fixture.metadata);

            LaunchPlan plan = LaunchInvocationPreparer.prepare(fixture.request());
            check(plan.jvmArguments.contains("-Dfixture.parent=true"),
                    "inherited JVM arguments precede child arguments");
            check(Arrays.asList("--username", "Mikael", "--versionType", "test",
                    "--resolution", "1280x720").equals(plan.gameArguments),
                    "parent and child release/snapshot-style arguments retain order and expand placeholders");
        } finally { fixture.close(); }
    }

    private static void testLegacyArgumentsExpandKnownPlaceholders() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            fixture.metadata.remove("arguments");
            fixture.metadata.put("minecraftArguments", "--username \"${auth_player_name}\" "
                    + "--versionType ${version_type} --resolution \"${resolution_width} ${resolution_height}\"");
            writeJson(fixture.versionJson, fixture.metadata);
            LaunchPlan plan = LaunchInvocationPreparer.prepare(fixture.request());
            check(Arrays.asList("--username", "Mikael", "--versionType", "test",
                    "--resolution", "1280 720").equals(plan.gameArguments),
                    "legacy quoted arguments become exact tokens with known placeholder expansion");
        } finally { fixture.close(); }
    }

    private static void testAmbiguousModernArgumentsRejectedEvenWithLegacyFallback() throws Exception {
        final Fixture mixed = new Fixture(true);
        try {
            mixed.metadata.put("minecraftArguments", "--username Mikael");
            writeJson(mixed.versionJson, mixed.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(mixed.request());
            }}, "simultaneous valid modern and legacy game arguments are rejected as ambiguous");
        } finally { mixed.close(); }

        final Fixture fixture = new Fixture(true);
        try {
            fixture.metadata.getJSONObject("arguments").put("game", "not-an-array");
            fixture.metadata.put("minecraftArguments", "--username Mikael");
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "malformed modern arguments cannot silently fall back to legacy arguments");
        } finally { fixture.close(); }
    }

    private static void testMalformedInheritedArgumentsCannotBeHidden() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            File parentDirectory = new File(fixture.root, "versions/parent");
            if (!parentDirectory.mkdirs()) throw new IOException("Could not create parent version fixture");
            write(new File(parentDirectory, "parent.jar"), fixture.clientBytes);
            JSONObject parent = new JSONObject(fixture.metadata.toString()).put("id", "parent");
            parent.put("arguments", new JSONObject().put("game", "not-an-array"));
            writeJson(new File(parentDirectory, "parent.json"), parent);

            fixture.metadata.put("inheritsFrom", "parent");
            fixture.metadata.put("arguments", new JSONObject().put("game", new JSONArray().put("--username")
                    .put("${auth_player_name}")));
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "malformed parent arguments cannot be masked by a valid child");
        } finally { fixture.close(); }
    }

    private static void testUnknownLegacyPlaceholderRejected() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            fixture.metadata.remove("arguments");
            fixture.metadata.put("minecraftArguments", "--username ${unknown_placeholder}");
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "unsupported legacy placeholder is rejected");
        } finally { fixture.close(); }
    }

    private static void testJniArgumentVectorValidation() throws Exception {
        final Fixture control = new Fixture(true);
        try {
            control.metadata.put("arguments", new JSONObject()
                    .put("jvm", new JSONArray())
                    .put("game", new JSONArray().put("--username").put("${auth_player_name}")
                            .put("bad" + (char) 0 + "argument")));
            writeJson(control.versionJson, control.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(control.request());
            }}, "NUL in an argument is rejected during preparation");
        } finally { control.close(); }

        final Fixture empty = new Fixture(true);
        try {
            empty.metadata.put("arguments", new JSONObject()
                    .put("jvm", new JSONArray())
                    .put("game", new JSONArray().put("--username").put("${auth_player_name}").put("")));
            writeJson(empty.versionJson, empty.metadata);
            check(LaunchInvocationPreparer.prepare(empty.request()).gameArguments.contains(""),
                    "empty metadata argument remains valid");
        } finally { empty.close(); }
    }

    private static void testLoggingConfiguration() throws Exception {
        final Fixture fixture = new Fixture(true);
        try {
            File dir = new File(fixture.root, "assets/log_configs");
            if (!dir.mkdirs()) throw new IOException("Could not create logging fixture directory");
            final byte[] data = bytes("<Configuration/>");
            final File log = new File(dir, "client.xml");
            write(log, data);
            final JSONObject file = new JSONObject().put("id", "client.xml")
                    .put("sha1", sha1(data)).put("size", data.length);
            final JSONObject client = new JSONObject().put("type", "log4j2-xml")
                    .put("argument", "-Dlog4j.configurationFile=${path}").put("file", file);
            fixture.metadata.put("logging", new JSONObject().put("client", client));
            writeJson(fixture.versionJson, fixture.metadata);
            LaunchPlan plan = LaunchInvocationPreparer.prepare(fixture.request());
            check(plan.jvmArguments.contains("-Dlog4j.configurationFile=" + log.getCanonicalPath()),
                    "verified logging configuration is included in JVM arguments");
            byte[] corrupt = data.clone(); corrupt[0] ^= 1; write(log, corrupt);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "corrupted logging configuration rejected");
            write(log, data);
            file.remove("sha1"); writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "missing logging hash rejected");
            file.put("sha1", sha1(data)).put("id", "../outside.xml");
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "logging path traversal rejected");
            file.put("id", "client.xml"); client.put("argument", "-javaagent:${path}");
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "unsafe logging argument rejected");
            client.put("argument", "-Dlog4j.configurationFile=${path}");
            fixture.metadata.getJSONObject("arguments").getJSONArray("jvm")
                    .put("-Dlog4j.configurationFile=other.xml");
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "conflicting JVM logging argument rejected");
            fixture.metadata.getJSONObject("arguments").put("jvm", new JSONArray());
            if (!log.delete()) throw new IOException("Could not remove logging fixture");
            writeJson(fixture.versionJson, fixture.metadata);
            fails(new Checked() { public void run() throws Exception {
                LaunchInvocationPreparer.prepare(fixture.request());
            }}, "missing logging file rejected");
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

        LaunchInvocationPreparer.Request request() { return request(null); }

        LaunchInvocationPreparer.Request request(File additionalNativeLibraryDirectory) {
            File versions = new File(root, "versions");
            return new LaunchInvocationPreparer.Request(versionJson, versions, new File(root, "libraries"),
                    new File(root, "assets"), new File(root, "game"), new File(root, "natives"),
                    new LaunchInvocationPreparer.RuntimeInfo(new File(root, "runtime/java-fixture"), 17, true),
                    new LaunchInvocationPreparer.Platform("linux", "aarch64", "test", "64", ":"),
                    new LaunchInvocationPreparer.Identity("Mikael",
                            LaunchInvocationPreparer.Identity.offlineUuid("Mikael"), "0", "legacy", null, null),
                    Collections.<String, Boolean>emptyMap(), Collections.<File>emptyList(), 1024, 1280, 720,
                    "test", additionalNativeLibraryDirectory);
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
