package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.io.RandomAccessFile;

/** Host-only tests: synthetic bytes only; never downloads, executes or loads runtime code. */
public final class RuntimeDependencyManifestSelfTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        File temp = Files.createTempDirectory("nexus-runtime-manifest-").toFile();
        try {
            testValidInventory(temp);
            testTamperExtraMissingAndIdentity(temp);
            testSymlinkFilesAndDirectories(temp);
            testParserRefusals();
            testParserUnicodeAndBounds();
            testRuntimeBoundsAndConcurrentMutation(temp);
            testRegistryIntegrationFailsClosed(temp);
            System.out.println("RuntimeDependencyManifestSelfTest: " + passed + " checks passed.");
        } finally {
            deleteTree(temp);
        }
    }

    private static void testValidInventory(File temp) throws Exception {
        File home = new File(temp, "java-17-arm64-test");
        write(new File(home, "bin/java"), "synthetic executable bytes");
        write(new File(home, "lib/server/libjvm.so"), "synthetic jvm bytes");
        write(new File(home, "lib/libjli.so"), "synthetic jli bytes");
        RuntimeDependencyManifest manifest = manifestFor(home);
        RuntimeDependencyManifestPreflight.Report report = RuntimeDependencyManifestPreflight.verify(
                home, manifest, "java-17-arm64-test", 17);
        check(report.manifestMatched && report.matchedFiles == 3 && report.matchedComponents == 2,
                "valid full inventory accepted");
        check(report.matchedBytes == totalBytes(home), "matched byte count exact");
    }

    private static void testTamperExtraMissingAndIdentity(File temp) throws Exception {
        File home = new File(temp, "java-17-arm64-test");
        RuntimeDependencyManifest manifest = manifestFor(home);
        File jli = new File(home, "lib/libjli.so");
        long originalModified = jli.lastModified();
        write(jli, "tampered jli bytes!");
        jli.setLastModified(originalModified);
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "java-17-arm64-test", 17);
        }}, "same-size tamper rejected even with restored mtime");

        write(jli, "synthetic jli bytes");
        write(new File(home, "unexpected.bin"), "unlisted");
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "java-17-arm64-test", 17);
        }}, "extra file rejected");
        new File(home, "unexpected.bin").delete();

        new File(home, "bin/java").delete();
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "java-17-arm64-test", 17);
        }}, "missing file rejected");
        write(new File(home, "bin/java"), "synthetic executable bytes");

        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "other-runtime", 17);
        }}, "runtime ID binding enforced");
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "java-17-arm64-test", 21);
        }}, "Java major binding enforced");

        File empty = new File(home, "empty-extra-dir");
        check(empty.mkdir(), "create empty directory fixture");
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "java-17-arm64-test", 17);
        }}, "unlisted empty directory rejected");
        deleteTree(empty);
    }

    private static void testSymlinkFilesAndDirectories(File temp) throws Exception {
        final File home = new File(temp, "java-17-arm64-test");
        final RuntimeDependencyManifest manifest = manifestFor(home);
        Path link = new File(home, "linked.so").toPath();
        Files.createSymbolicLink(link, new File(home, "lib/libjli.so").toPath());
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "java-17-arm64-test", 17);
        }}, "file symlink rejected");
        Files.delete(link);

        Path dirLink = new File(home, "linked-dir").toPath();
        Files.createSymbolicLink(dirLink, new File(home, "lib").toPath());
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(home, manifest, "java-17-arm64-test", 17);
        }}, "directory symlink rejected");
        Files.delete(dirLink);

        Path rootLink = new File(temp, "root-link").toPath();
        Files.createSymbolicLink(rootLink, home.toPath());
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(rootLink.toFile(), manifest, "java-17-arm64-test", 17);
        }}, "symlink root rejected");
        Files.delete(rootLink);
    }

    private static void testParserRefusals() throws Exception {
        final String valid = sampleManifest();
        RuntimeDependencyManifest parsed = RuntimeDependencyManifest.parse(valid);
        check(parsed.files.size() == 1 && parsed.javaMajor == 17, "strict manifest parses");
        RuntimeDependencyManifest java25 = RuntimeDependencyManifest.parse(
                valid.replace("java-17-arm64-test", "java-25-arm64-test").replace("\\t17\\n", "\\t25\\n"));
        check(java25.javaMajor == 25, "Java 25 manifest major accepted");
        expectParseFailure(valid + "file\topenjdk\tbin/java\t" + hash("same") + "\n", "duplicate path rejected");
        expectParseFailure(valid.replace("bin/java", "../java"), "traversal rejected");
        expectParseFailure(valid.replace(hash("same"), "xyz"), "bad digest rejected");
        expectParseFailure(valid + "unknown\tfield\n", "unknown field rejected");
        expectParseFailure(valid.replace("component\topenjdk\n", "component\topenjdk\ncomponent\topenjdk\n"),
                "duplicate component rejected");
        expectParseFailure(valid.replace("file\topenjdk", "file\tmissing"), "undeclared dependency rejected");
        expectParseFailure(valid + "component\tunused\n", "unused dependency rejected");
        expectParseFailure(valid.replace("\nfile", "\n\nfile"), "blank line rejected");
        expectParseFailure(valid.replace("\n", "\r\n"), "CRLF ambiguity rejected");
        expectParseFailure(valid + "\u00e9", "non-ASCII text rejected");
        expectParseFailure(valid + "file\topenjdk\tbin/java\t" + hash("same") + "\n", "duplicate declaration rejected");
    }

    private static void testParserUnicodeAndBounds() throws Exception {
        final String valid = sampleManifest();
        expectParseFailure(null, "null input rejected");
        expectParseFailure(new String(new char[RuntimeDependencyManifest.MAX_MANIFEST_CHARS + 1]),
                "oversized manifest rejected");
        expectParseFailure("\ufeff" + valid, "UTF-8 BOM rejected");
        expectParseFailure(valid + "\u0000", "NUL rejected");
        expectParseFailure(valid + "\u007f", "DEL rejected");
        expectParseFailure(valid + "\ud800", "unpaired surrogate rejected");
        expectParseFailure(valid.replace("bin/java", "bin/é"), "Unicode path rejected");
        expectParseFailure(valid.replace("bin/java", "bin//java"), "empty path segment rejected");
        expectParseFailure(valid.replace("bin/java", "bin/./java"), "dot path segment rejected");
        expectParseFailure(valid.replace("bin/java", "C:/java"), "drive path rejected");

        String upperDigest = valid.replace(hash("same"), hash("same").toUpperCase(Locale.ROOT));
        check(RuntimeDependencyManifest.parse(upperDigest).files.get(0).sha256.equals(hash("same")),
                "uppercase digest normalized");
    }

    private static void testRuntimeBoundsAndConcurrentMutation(File temp) throws Exception {
        File empty = new File(temp, "empty-runtime");
        check(empty.mkdir(), "create empty runtime root");
        final RuntimeDependencyManifest oneFile = RuntimeDependencyManifest.parse(sampleManifest());
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(empty, oneFile, "java-17-arm64-test", 17);
        }}, "empty runtime rejected");

        File deep = new File(temp, "deep-runtime");
        check(deep.mkdir(), "create deep runtime root");
        File cursor = deep;
        StringBuilder deepPath = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            cursor = new File(cursor, "d");
            if (!cursor.mkdir()) throw new IOException("depth fixture mkdir failed");
            if (deepPath.length() > 0) deepPath.append('/');
            deepPath.append('d');
        }
        deepPath.append("/leaf");
        write(new File(cursor, "leaf"), "x");
        final RuntimeDependencyManifest deepManifest = RuntimeDependencyManifest.parse(
                "NEXUS-RUNTIME-MANIFEST\t1\n"
                + "runtime\tjava-17-arm64-test\t17\ncomponent\topenjdk\n"
                + "file\topenjdk\t" + deepPath + "\t" + hash("x") + "\n");
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(deep, deepManifest, "java-17-arm64-test", 17);
        }}, "tree depth limit enforced");

        File oversized = new File(temp, "oversized-runtime");
        File oversizedFile = new File(oversized, "bin/java");
        oversizedFile.getParentFile().mkdirs();
        RandomAccessFile sparse = new RandomAccessFile(oversizedFile, "rw");
        try { sparse.setLength(1536L * 1024L * 1024L + 1L); } finally { sparse.close(); }
        final RuntimeDependencyManifest oversizedManifest = RuntimeDependencyManifest.parse(
                "NEXUS-RUNTIME-MANIFEST\t1\n"
                + "runtime\tjava-17-arm64-test\t17\ncomponent\topenjdk\n"
                + "file\topenjdk\tbin/java\t" + hash("unused") + "\n");
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifestPreflight.verify(oversized, oversizedManifest,
                    "java-17-arm64-test", 17);
        }}, "oversized sparse file rejected before hashing");
        oversizedFile.delete();

        final File changingHome = new File(temp, "changing-runtime");
        File changingFile = new File(changingHome, "bin/java");
        changingFile.getParentFile().mkdirs();
        RandomAccessFile changing = new RandomAccessFile(changingFile, "rw");
        try { changing.setLength(32L * 1024L * 1024L); } finally { changing.close(); }
        final RuntimeDependencyManifest changingManifest = RuntimeDependencyManifest.parse(
                "NEXUS-RUNTIME-MANIFEST\t1\n"
                + "runtime\tjava-17-arm64-test\t17\ncomponent\topenjdk\n"
                + "file\topenjdk\tbin/java\t" + hashZeroBytes(32 * 1024 * 1024) + "\n");
        final CountDownLatch changed = new CountDownLatch(1);
        final AtomicBoolean stopWriter = new AtomicBoolean(false);
        Thread writer = new Thread(new Runnable() {
            @Override public void run() {
                RandomAccessFile output = null;
                try {
                    output = new RandomAccessFile(new File(changingHome, "bin/java"), "rw");
                    long position = 0;
                    while (!stopWriter.get()) {
                        output.seek(position);
                        output.write(1);
                        changed.countDown();
                        position = (position + 65536) % (32L * 1024L * 1024L);
                        Thread.yield();
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                } finally {
                    if (output != null) try { output.close(); } catch (IOException ignored) { }
                }
            }
        }, "runtime-manifest-mutator");
        writer.start();
        check(changed.await(5, TimeUnit.SECONDS), "concurrent writer started");
        try {
            expectFailure(new Check() { public void run() throws Exception {
                RuntimeDependencyManifestPreflight.verify(changingHome, changingManifest,
                        "java-17-arm64-test", 17);
            }}, "concurrent same-size mutation rejected");
        } finally {
            stopWriter.set(true);
            writer.join(5000);
        }
        check(!writer.isAlive(), "concurrent writer stopped");
    }

    private static void testRegistryIntegrationFailsClosed(File temp) throws Exception {
        RuntimeRegistry registry = new RuntimeRegistry(new File(temp, "unregistered-runtimes"), 35, true);
        RuntimeDependencyManifest manifest = RuntimeDependencyManifest.parse(sampleManifest());
        RuntimeDependencyManifestPreflight.RegisteredReport report =
                RuntimeDependencyManifestPreflight.inspectRegistered(registry, "java-17-arm64-test", 17, manifest);
        check(!report.manifestMatched && report.registeredEntry == null && report.problem != null,
                "registry refuses runtime not authenticated this session");
    }

    private static RuntimeDependencyManifest manifestFor(File home) throws Exception {
        return RuntimeDependencyManifest.parse("NEXUS-RUNTIME-MANIFEST\t1\n"
                + "runtime\tjava-17-arm64-test\t17\n"
                + "component\topenjdk\ncomponent\tlauncher\n"
                + "file\topenjdk\tbin/java\t" + hash("synthetic executable bytes") + "\n"
                + "file\topenjdk\tlib/server/libjvm.so\t" + hash("synthetic jvm bytes") + "\n"
                + "file\tlauncher\tlib/libjli.so\t" + hash("synthetic jli bytes") + "\n");
    }

    private static String sampleManifest() throws Exception {
        return "NEXUS-RUNTIME-MANIFEST\t1\n"
                + "runtime\tjava-17-arm64-test\t17\n"
                + "component\topenjdk\n"
                + "file\topenjdk\tbin/java\t" + hash("same") + "\n";
    }

    private static long totalBytes(File root) {
        long sum = 0;
        for (File file : new File[] {new File(root, "bin/java"), new File(root, "lib/server/libjvm.so"),
                new File(root, "lib/libjli.so")}) sum += file.length();
        return sum;
    }

    private static String hashZeroBytes(int length) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] zeros = new byte[32768];
        int remaining = length;
        while (remaining > 0) {
            int count = Math.min(remaining, zeros.length);
            digest.update(zeros, 0, count);
            remaining -= count;
        }
        StringBuilder out = new StringBuilder();
        for (byte b : digest.digest()) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }

    private static String hash(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes("UTF-8"));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }

    private static void write(File file, String value) throws IOException {
        File parent = file.getParentFile();
        if (!parent.exists() && !parent.mkdirs()) throw new IOException("fixture mkdir failed");
        FileOutputStream output = new FileOutputStream(file);
        try { output.write(value.getBytes("UTF-8")); } finally { output.close(); }
    }

    private static void expectParseFailure(final String text, String label) throws Exception {
        expectFailure(new Check() { public void run() throws Exception {
            RuntimeDependencyManifest.parse(text);
        }}, label);
    }

    private static void expectFailure(Check check, String label) throws Exception {
        try { check.run(); } catch (IOException expected) { passed++; return; }
        throw new AssertionError("Expected rejection: " + label);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        passed++;
    }

    private static void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }

    private interface Check { void run() throws Exception; }
}
