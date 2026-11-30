package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Standalone JDK 8 tests; no Android SDK, network, Minecraft or external executable is used. */
public final class LaunchCommandPlanSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testExactFullArgvAndImmutability();
        testCredentialSafeDiagnostic();
        testFailClosedInputs();
        testCommandBounds();
        System.out.println("PASS: " + checks + " assertions (argv ordering, immutability, diagnostics, input validation, non-execution)");
    }

    private static void testExactFullArgvAndImmutability() throws Exception {
        File root = Files.createTempDirectory("launch-command-plan").toFile();
        try {
            File java = executable(root);
            String classpath = "/private/game/client.jar:/private/game/libraries/a.jar";
            LaunchPlan source = plan(java, classpath, Arrays.asList("-Xms256M", "-Xmx1024M", "-cp", classpath),
                    Arrays.asList("--username", "Mikael", "--version", "1.20.1",
                            "--gameDir", "/private/game with spaces"));
            LaunchCommandPlan command = LaunchCommandPlan.fromResolvedPlan(source);
            List<String> expected = Arrays.asList(java.getCanonicalPath(), "-Xms256M", "-Xmx1024M",
                    "-cp", classpath, "net.minecraft.client.main.Main", "--username", "Mikael",
                    "--version", "1.20.1", "--gameDir", "/private/game with spaces");
            check(expected.equals(command.argv()), "argv preserves executable, JVM options, main class and game args as distinct tokens");
            check(command.argv().get(0).equals(command.javaExecutable().getPath()), "argv starts with canonical Java executable");
            try { command.argv().add("must-not-be-added"); throw new AssertionError("mutable argv"); }
            catch (UnsupportedOperationException expectedException) { checks++; }
            check(!command.isExecutable(), "projection is never marked executable");
        } finally { deleteTree(root); }
    }

    private static void testCredentialSafeDiagnostic() throws Exception {
        File root = Files.createTempDirectory("launch-command-secret").toFile();
        try {
            File java = executable(root);
            String secret = "mC-session-secret-DO-NOT-LOG";
            LaunchPlan source = plan(java, "/safe/client.jar", Arrays.asList("-cp", "/safe/client.jar"),
                    Arrays.asList("--accessToken", secret, "--auth_session", secret));
            LaunchCommandPlan command = LaunchCommandPlan.fromResolvedPlan(source);
            String summary = command.safeDiagnosticSummary();
            check(!summary.contains(secret), "diagnostic never includes access/session tokens");
            check(!summary.contains(root.getCanonicalPath()), "diagnostic does not expose executable path");
            check(summary.contains("argvCount=8") && summary.contains("jvmArgCount=2")
                    && summary.contains("gameArgCount=4"), "diagnostic reports counts without argument values");
            check(summary.contains("executable=false"), "diagnostic explicitly disclaims execution");
        } finally { deleteTree(root); }
    }

    private static void testFailClosedInputs() throws Exception {
        File root = Files.createTempDirectory("launch-command-invalid").toFile();
        try {
            File java = executable(root);
            LaunchPlan malformed = plan(java, "/safe/client.jar", Collections.<String>emptyList(),
                    Collections.singletonList("bad\u0000argument"));
            fails(() -> LaunchCommandPlan.fromResolvedPlan(malformed), "control characters rejected");
            invalidArgument(() -> LaunchCommandPlan.fromResolvedPlan(null), "null resolved plan rejected");

            File notExecutable = new File(root, "not-java");
            Files.write(notExecutable.toPath(), new byte[] {1});
            notExecutable.setExecutable(false, false);
            if (!notExecutable.canExecute())
                fails(() -> LaunchCommandPlan.fromResolvedPlan(plan(notExecutable, "/safe/client.jar",
                        Collections.<String>emptyList(), Collections.singletonList("--version"))),
                        "non-executable runtime rejected");
        } finally { deleteTree(root); }
    }

    private static void testCommandBounds() throws Exception {
        File root = Files.createTempDirectory("launch-command-bounds").toFile();
        try {
            File java = executable(root);
            List<String> tooMany = new java.util.ArrayList<String>();
            for (int i = 0; i < 8194; i++) tooMany.add("arg");
            fails(() -> LaunchCommandPlan.fromResolvedPlan(plan(java, "/safe/client.jar",
                    Collections.<String>emptyList(), tooMany)), "excessive argument count rejected");

            String oversized = repeat('x', 16 * 1024 * 1024 + 1);
            fails(() -> LaunchCommandPlan.fromResolvedPlan(plan(java, "/safe/client.jar",
                    Collections.<String>emptyList(), Collections.singletonList(oversized))),
                    "oversized command rejected");
        } finally { deleteTree(root); }
    }

    private static String repeat(char value, int count) {
        char[] chars = new char[count];
        java.util.Arrays.fill(chars, value);
        return new String(chars);
    }

    private static LaunchPlan plan(File java, String classpath, List<String> jvm, List<String> game) {
        return new LaunchPlan("1.20.1", 17, java, "net.minecraft.client.main.Main",
                new File("/private/game"), new File("/private/game/assets"),
                new File("/private/game/assets/indexes/1.json"), "1", new File("/private/game/natives"),
                classpath, jvm, game);
    }

    private static File executable(File root) throws Exception {
        File file = new File(root, "java-fixture");
        Files.write(file.toPath(), new byte[] {1, 2, 3});
        if (!file.setExecutable(true, false) || !file.canExecute())
            throw new IOException("Test filesystem cannot create an executable fixture");
        return file;
    }

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void fails(Checked action, String message) throws Exception {
        try { action.run(); throw new AssertionError("Expected IOException: " + message); }
        catch (IOException expected) { checks++; }
    }

    private static void invalidArgument(Checked action, String message) throws Exception {
        try { action.run(); throw new AssertionError("Expected IllegalArgumentException: " + message); }
        catch (IllegalArgumentException expected) { checks++; }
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
