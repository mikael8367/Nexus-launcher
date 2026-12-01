package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host-only contract tests; never loads Mojo, JNI, a runtime, or a game JAR. */
public final class MojoEngineJavaRunnerRequestSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        mapsToJavaRunnerContract();
        copiesIsolateMojoMutation();
        diagnosticsOmitSensitiveValues();
        rejectsUnrepresentableClasspath();
        rejectsMalformedUnicode();
        System.out.println("PASS: " + checks + " MojoEngine JavaRunner request assertions");
    }

    private static void mapsToJavaRunnerContract() throws Exception {
        String cp = "/data/game/client.jar:/data/game/libraries/a.jar";
        LaunchPlan plan = plan(cp, Arrays.asList("-Xmx1024M", "-cp", cp,
                "-Djava.library.path=/data/game/natives"),
                Arrays.asList("--username", "Player One", "", "--accessToken", "secret-token"));
        MojoEngineJavaRunnerRequest r = MojoEngineJavaRunnerRequest.fromResolvedPlan(plan);
        check(r.toJavaRunnerVmArguments().equals(Arrays.asList("-Xmx1024M",
                "-Djava.library.path=/data/game/natives")), "classpath removed from VM options");
        check(r.toJavaRunnerClasspathEntries().equals(Arrays.asList(
                "/data/game/client.jar", "/data/game/libraries/a.jar")),
                "Android classpath split into JavaRunner entries");
        check("net.minecraft.client.main.Main".equals(r.mainClass()), "main class separated");
        check(r.toJavaRunnerApplicationArguments().equals(plan.gameArguments),
                "application arguments retain order, spaces, and empty tokens");
        check(r.requiredJavaMajor() == 17, "required Java major retained");
        check(!r.isExecutable(), "projection does not execute JavaRunner");
    }

    private static void copiesIsolateMojoMutation() throws Exception {
        String cp = "/game/client.jar:/game/lib/a.jar";
        MojoEngineJavaRunnerRequest r = MojoEngineJavaRunnerRequest.fromResolvedPlan(plan(cp,
                Arrays.asList("-cp", cp, "-Xmx512M"),
                Arrays.asList("--gameDir", "/game with spaces")));
        r.toJavaRunnerVmArguments().clear();
        r.toJavaRunnerClasspathEntries().remove(0);
        r.toJavaRunnerApplicationArguments().add("mutation");
        check(r.toJavaRunnerVmArguments().equals(Collections.singletonList("-Xmx512M")),
                "Mojo's destructive VM preprocessing gets detached copy");
        check(r.toJavaRunnerClasspathEntries().size() == 2,
                "Mojo cannot mutate stored classpath entries");
        check(r.toJavaRunnerApplicationArguments().size() == 2,
                "JNI argument transfer cannot mutate stored app args");
    }

    private static void diagnosticsOmitSensitiveValues() throws Exception {
        String cp = "/private/Mikael/game/client.jar", token = "secret-session-credential";
        MojoEngineJavaRunnerRequest r = MojoEngineJavaRunnerRequest.fromResolvedPlan(plan(cp,
                Arrays.asList("-cp", cp, "-Duser.home=/private/Mikael"),
                Arrays.asList("--accessToken", token)));
        String summary = r.safeDiagnosticSummary();
        check(!summary.contains(token) && !summary.contains("/private") && !summary.contains("Mikael"),
                "diagnostics omit credentials, paths, and identifiers");
        check(summary.contains("classpathEntryCount=1")
                && summary.contains("applicationArgumentCount=2")
                && summary.contains("executable=false"), "diagnostics expose only safe counts/status");
    }

    private static void rejectsUnrepresentableClasspath() throws Exception {
        fails(() -> request("/game/a.jar::/game/b.jar"), "empty classpath entry rejected");
        fails(() -> request("relative/client.jar"), "relative classpath entry rejected");
        fails(() -> request("/game/client:backup.jar"), "colon-bearing path rejected");
        StringBuilder excessive = new StringBuilder("/game/a.jar");
        for (int i = 1; i < 8193; i++) excessive.append(":/game/a.jar");
        fails(() -> request(excessive.toString()), "excessive classpath entry count rejected");
        String cp = "/game/client.jar";
        fails(() -> MojoEngineJavaRunnerRequest.fromResolvedPlan(plan(cp,
                Arrays.asList("-cp", cp, "-Djava.class.path=/attacker.jar"),
                Collections.<String>emptyList())), "duplicate property rejected upstream");
    }

    private static void rejectsMalformedUnicode() throws Exception {
        fails(() -> MojoEngineJavaRunnerRequest.fromResolvedPlan(plan("/game/client.jar",
                Arrays.asList("-cp", "/game/client.jar"), Arrays.asList("bad\ud800"))),
                "unpaired surrogate rejected at JNI boundary");
    }

    private static MojoEngineJavaRunnerRequest request(String cp) throws Exception {
        return MojoEngineJavaRunnerRequest.fromResolvedPlan(plan(cp,
                Arrays.asList("-cp", cp), Collections.<String>emptyList()));
    }

    private static LaunchPlan plan(String cp, List<String> vm, List<String> app) {
        return new LaunchPlan("1.20.1", 17, new File("/runtime/bin/java"),
                "net.minecraft.client.main.Main", new File("/game"), new File("/game/assets"),
                new File("/game/assets/indexes/1.json"), "1", new File("/game/natives"), cp, vm, app);
    }

    private static void fails(Checked action, String message) throws Exception {
        try { action.run(); throw new AssertionError("Expected IOException: " + message); }
        catch (IOException expected) { checks++; }
    }
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private interface Checked { void run() throws Exception; }
}
