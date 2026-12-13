package br.com.nexuslauncher.runtime;

import br.com.nexuslauncher.game.launch.LaunchPlan;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host-only adapter tests; temporary files are inert and no runtime/JAR/native code is executed. */
public final class LaunchPlanJliCoordinatorHostSelfTest {
    private static int checks;

    private LaunchPlanJliCoordinatorHostSelfTest() { }

    public static void main(String[] args) throws Exception {
        File scratch = Files.createTempDirectory("launch-plan-jli-adapter").toFile();
        try {
            File java = new File(scratch, "bin/java-fixture");
            File parent = java.getParentFile();
            if (!parent.mkdirs()) throw new IOException("Could not create inert fixture directory");
            Files.write(java.toPath(), new byte[] {1});
            if (!java.setExecutable(true, false) || !java.canExecute())
                throw new IOException("Host could not mark inert fixture executable");

            testExactArgumentComposition(java);
            testJava25PlanComposes(java);
            testMalformedPlanArgumentsRejected(java);
            testManifestRemainsMandatory(java, scratch);
        } finally {
            deleteTree(scratch);
        }
        System.out.println("LaunchPlanJliCoordinatorHostSelfTest: " + checks + " checks passed");
    }

    private static void testExactArgumentComposition(File executable) throws Exception {
        LaunchPlan plan = plan(executable, 17,
                Arrays.asList("-Xms256M", "-cp", "/private/classpath"),
                Arrays.asList("--username", "FixturePlayer"));
        String[] argv = LaunchPlanJliCoordinator.composeArgv(plan);
        check(argv.length == 7, "one executable plus ordered JVM/main/game arguments");
        check(executable.getCanonicalPath().equals(argv[0]), "argv[0] is the canonical planned executable");
        check("-Xms256M".equals(argv[1]) && "-cp".equals(argv[2])
                && "/private/classpath".equals(argv[3]), "JVM arguments preserve order");
        check("example.Main".equals(argv[4]) && "--username".equals(argv[5])
                && "FixturePlayer".equals(argv[6]), "main class and game arguments preserve order");
        argv[1] = "caller-mutation";
        check("-Xms256M".equals(LaunchPlanJliCoordinator.composeArgv(plan)[1]),
                "each handoff gets a fresh argv array; plan remains unchanged");
    }

    private static void testJava25PlanComposes(File executable) throws Exception {
        LaunchPlan plan = plan(executable, 25,
                Arrays.asList("-Xms256M"), Collections.<String>emptyList());
        String[] argv = LaunchPlanJliCoordinator.composeArgv(plan);
        check(argv.length == 3 && executable.getCanonicalPath().equals(argv[0]),
                "Java 25 plans compose like the other supported majors");
    }

    private static void testMalformedPlanArgumentsRejected(File executable) throws Exception {
        final LaunchPlan placeholder = plan(executable, 17, Collections.<String>emptyList(),
                Arrays.asList("${auth_access_token}"));
        fails(new Action() { @Override public void run() throws Exception {
            LaunchPlanJliCoordinator.composeArgv(placeholder);
        }}, "unexpanded placeholders are rejected");

        final LaunchPlan nul = plan(executable, 17, Collections.<String>emptyList(),
                Arrays.asList("bad\u0000argument"));
        fails(new Action() { @Override public void run() throws Exception {
            LaunchPlanJliCoordinator.composeArgv(nul);
        }}, "NUL arguments are rejected");

        final LaunchPlan unsupportedMajor = plan(executable, 19,
                Collections.<String>emptyList(), Collections.<String>emptyList());
        fails(new Action() { @Override public void run() throws Exception {
            LaunchPlanJliCoordinator.composeArgv(unsupportedMajor);
        }}, "unsupported runtime majors are rejected");
    }

    private static void testManifestRemainsMandatory(File executable, File scratch) throws Exception {
        final LaunchPlan plan = plan(executable, 17,
                Collections.<String>emptyList(), Collections.<String>emptyList());
        final RuntimeRegistry emptyRegistry = new RuntimeRegistry(new File(scratch, "empty-runtimes"), 35, true);
        fails(new Action() { @Override public void run() throws Exception {
            LaunchPlanJliCoordinator.prepare(plan, emptyRegistry, "runtime-fixture",
                    "0000000000000000000000000000000000000000000000000000000000000000", null);
        }}, "missing manifest fails closed before any native handoff");
    }

    @SuppressWarnings("unchecked")
    private static LaunchPlan plan(File executable, int major, List<String> jvm, List<String> game)
            throws Exception {
        Constructor<LaunchPlan> constructor = (Constructor<LaunchPlan>) LaunchPlan.class
                .getDeclaredConstructor(String.class, int.class, File.class, String.class,
                        File.class, File.class, File.class, String.class, File.class, String.class,
                        List.class, List.class);
        constructor.setAccessible(true);
        return constructor.newInstance("fixture", Integer.valueOf(major), executable, "example.Main",
                new File("/inert/game"), new File("/inert/assets"), new File("/inert/assets/indexes/fixture.json"),
                "fixture", new File("/inert/natives"), "/inert/classpath", jvm, game);
    }

    private static void fails(Action action, String description) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected IOException: " + description);
        } catch (IOException expected) {
            checks++;
        }
    }

    private static void check(boolean condition, String description) {
        checks++;
        if (!condition) throw new AssertionError(description);
    }

    private static void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }

    private interface Action { void run() throws Exception; }
}
