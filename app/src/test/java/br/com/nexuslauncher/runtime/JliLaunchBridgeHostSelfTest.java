package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;

/** Host test for argument forwarding and fail-closed native loader paths. */
public final class JliLaunchBridgeHostSelfTest {
    private JliLaunchBridgeHostSelfTest() { }

    public static void main(final String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("fake JLI, missing-symbol and invalid ELF paths required");
        final File fake = new File(args[0]);
        expectFailure(new Action() { @Override public void run() throws Exception {
            JliLaunchBridge.launch(fake, repeat('0', 64), new String[] {"java.fake"});
        }}, "digest mismatch must fail before dlopen");
        expectFailure(new Action() { @Override public void run() throws Exception {
            JliLaunchBridge.launch(fake, sha256(fake), new String[] {"java.fake", "bad\u0000arg"});
        }}, "NUL argument must be rejected");
        File aliasDir = new File(fake.getParentFile(), "jli-symlink-test");
        check(aliasDir.mkdir(), "symlink test directory must be created");
        final File alias = new File(aliasDir, "libjli.so");
        Files.createSymbolicLink(alias.toPath(), fake.toPath());
        try {
            expectFailure(new Action() { @Override public void run() throws Exception {
                JliLaunchBridge.launch(alias, sha256(fake), new String[] {"java.fake"});
            }}, "symlinked libjli must be rejected before loading");
        } finally {
            Files.delete(alias.toPath());
            check(aliasDir.delete(), "symlink test directory must be removed");
        }
        expectFailureContaining(new Action() { @Override public void run() throws Exception {
            JliLaunchBridge.launch(new File(args[1]), sha256(new File(args[1])),
                    new String[] {"java.fake"});
        }}, "código 3", "library without JLI_Launch must fail closed");
        expectFailureContaining(new Action() { @Override public void run() throws Exception {
            JliLaunchBridge.launch(new File(args[2]), sha256(new File(args[2])),
                    new String[] {"java.fake"});
        }}, "código 2", "non-ELF library must fail closed");
        int status = JliLaunchBridge.launch(fake, sha256(fake),
                new String[] {"java.fake", "-Xmx512m", "✓", "sample.Main"});
        check(status == 73, "fake JLI must observe argc/argv and return its sentinel");
        System.out.println("JliLaunchBridgeHostSelfTest: OK");
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[8192]; int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        } finally { input.close(); }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) result.append(String.format("%02x", value & 255));
        return result.toString();
    }
    private static String repeat(char c, int count) {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < count; i++) value.append(c);
        return value.toString();
    }
    private static void expectFailure(Action action, String message) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError(message);
    }
    private static void expectFailureContaining(Action action, String text, String message) throws Exception {
        try { action.run(); }
        catch (IOException expected) {
            if (expected.getMessage() != null && expected.getMessage().contains(text)) return;
            throw new AssertionError(message + ": " + expected.getMessage());
        }
        throw new AssertionError(message);
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private interface Action { void run() throws Exception; }
}
