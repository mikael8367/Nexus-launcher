package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host-only tests; never creates a JVM through JNI or starts Minecraft. */
public final class JniLaunchSpecificationSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testClasspathIsConvertedAndArgumentsRemainSeparated();
        testSecretsAreExcludedFromDiagnostics();
        testMalformedClasspathAndOptionsFailClosed();
        testBounds();
        testNullAndBadMainClassFailClosed();
        System.out.println("PASS: " + checks + " JNI specification assertions (classpath conversion, separation, immutability, diagnostics, fail-closed)");
    }

    private static void testClasspathIsConvertedAndArgumentsRemainSeparated() throws Exception {
        String classpath = "/private/game/client.jar:/private/game/libraries/a.jar";
        LaunchPlan plan = plan("net.minecraft.client.main.Main", classpath,
                Arrays.asList("-Xmx1024M", "-cp", classpath, "-Djava.library.path=/private/game/natives"),
                Arrays.asList("--username", "Mikael", "", "--gameDir", "/private/game with spaces"));
        JniLaunchSpecification spec = JniLaunchSpecification.fromResolvedPlan(plan);

        check(Arrays.asList("-Xmx1024M", "-Djava.class.path=" + classpath,
                        "-Djava.library.path=/private/game/natives").equals(spec.javaVmOptions()),
                "-cp pair becomes one JavaVM classpath property at the same position");
        check("net.minecraft.client.main.Main".equals(spec.mainClass()), "main class is separated from JVM options");
        check(plan.gameArguments.equals(spec.applicationArguments()), "application arguments retain order and empty tokens");
        check(!spec.isExecutable(), "projection does not authorize or execute a JVM");
        try { spec.javaVmOptions().add("-Dunexpected=true"); throw new AssertionError("mutable JavaVM options"); }
        catch (UnsupportedOperationException expected) { checks++; }
        try { spec.applicationArguments().clear(); throw new AssertionError("mutable application args"); }
        catch (UnsupportedOperationException expected) { checks++; }
    }

    private static void testSecretsAreExcludedFromDiagnostics() throws Exception {
        String secret = "session-token-DO-NOT-LOG";
        JniLaunchSpecification spec = JniLaunchSpecification.fromResolvedPlan(plan(
                "net.minecraft.client.main.Main", "/private/client.jar",
                Arrays.asList("-cp", "/private/client.jar"),
                Arrays.asList("--accessToken", secret)));
        String summary = spec.safeDiagnosticSummary();
        check(!summary.contains(secret) && !summary.contains("/private"),
                "diagnostics omit tokens and filesystem paths");
        check(summary.contains("javaVmOptionCount=1") && summary.contains("applicationArgumentCount=2")
                        && summary.contains("executable=false"),
                "diagnostics report only safe counts and execution disclaimer");
    }

    private static void testMalformedClasspathAndOptionsFailClosed() throws Exception {
        final String cp = "/safe/client.jar";
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("net.minecraft.Main", cp,
                Collections.<String>emptyList(), Collections.<String>emptyList())), "missing classpath option rejected");
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("net.minecraft.Main", cp,
                Arrays.asList("-cp", "/other/client.jar"), Collections.<String>emptyList())),
                "mismatched classpath rejected");
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("net.minecraft.Main", cp,
                Arrays.asList("-cp", cp, "-classpath", cp), Collections.<String>emptyList())),
                "duplicate classpath rejected");
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("net.minecraft.Main", cp,
                Arrays.asList("-cp", cp, "-Djava.class.path=/attacker.jar"), Collections.<String>emptyList())),
                "metadata classpath override rejected");
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("net.minecraft.Main", cp,
                Arrays.asList("-cp", cp, "-Dfixture=bad\u0000value"), Collections.<String>emptyList())),
                "control character in JVM option rejected");
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("net.minecraft.Main", "/safe/\nclient.jar",
                Arrays.asList("-cp", "/safe/\nclient.jar"), Collections.<String>emptyList())),
                "control character in classpath rejected");
    }

    private static void testBounds() throws Exception {
        List<String> tooManyArguments = new java.util.ArrayList<String>();
        for (int i = 0; i < 8193; i++) tooManyArguments.add("arg");
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("net.minecraft.Main", "/safe/client.jar",
                Arrays.asList("-cp", "/safe/client.jar"), tooManyArguments)),
                "excessive application argument count rejected");
    }

    private static void testNullAndBadMainClassFailClosed() throws Exception {
        invalidArgument(() -> JniLaunchSpecification.fromResolvedPlan(null), "null plan rejected");
        fails(() -> JniLaunchSpecification.fromResolvedPlan(plan("not a class", "/safe/client.jar",
                Arrays.asList("-cp", "/safe/client.jar"), Collections.<String>emptyList())),
                "invalid main class rejected");
    }

    private static LaunchPlan plan(String mainClass, String classpath, List<String> jvm, List<String> game) {
        return new LaunchPlan("1.20.1", 17, new File("/runtime/bin/java"), mainClass,
                new File("/game"), new File("/game/assets"), new File("/game/assets/indexes/1.json"),
                "1", new File("/game/natives"), classpath, jvm, game);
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

    private interface Checked { void run() throws Exception; }
}
