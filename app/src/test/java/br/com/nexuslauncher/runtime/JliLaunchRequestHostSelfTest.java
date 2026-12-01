package br.com.nexuslauncher.runtime;

import br.com.nexuslauncher.game.launch.LaunchPlan;
import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host-only handoff tests. The fixture executable is inert and is never executed. */
public final class JliLaunchRequestHostSelfTest {
    private static int checks;
    private static final String HASH = "0000000000000000000000000000000000000000000000000000000000000000";

    private JliLaunchRequestHostSelfTest() { }

    public static void main(String[] args) throws Exception {
        File scratch = Files.createTempDirectory("jli-request-host").toFile();
        try {
            File executable = new File(scratch, "bin/java-fixture");
            if (!executable.getParentFile().mkdirs()) throw new IOException("fixture mkdir failed");
            Files.write(executable.toPath(), new byte[] {1});
            if (!executable.setExecutable(true, false) || !executable.canExecute()) {
                throw new IOException("could not mark inert fixture executable");
            }
            RuntimeDependencyManifest manifest = manifest("runtime-fixture", 17);
            LaunchPlan plan = plan(executable, 17);

            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "runtime-fixture", HASH, manifest, false);
            }}, "risk acknowledgement is mandatory");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "runtime-fixture", "not-a-digest", manifest, true);
            }}, "digest syntax is mandatory");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "different-runtime", HASH, manifest, true);
            }}, "manifest runtime identity must agree");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan(executable, 8), "runtime-fixture", HASH, manifest, true);
            }}, "manifest Java major must agree");

            final JliLaunchRequest request = JliLaunchRequest.prepare(plan, "runtime-fixture",
                    HASH, manifest, true);
            String[] copy = request.copyArgv();
            check(copy.length == 3, "request stores executable plus ordered plan arguments");
            check(executable.getCanonicalPath().equals(copy[0]) && "example.Main".equals(copy[2]),
                    "request preserves the planned executable and main class");
            copy[0] = "mutated";
            check(executable.getCanonicalPath().equals(request.copyArgv()[0]),
                    "caller cannot mutate the request argv");
            check("runtime-fixture".equals(request.consumeForDispatch()), "first dispatch claim succeeds");
            fails(new Action() { @Override public void run() throws Exception {
                request.consumeForDispatch();
            }}, "request is one-shot");
        } finally {
            deleteTree(scratch);
        }
        System.out.println("JliLaunchRequestHostSelfTest: " + checks + " checks passed");
    }

    private static RuntimeDependencyManifest manifest(String runtimeId, int major) throws IOException {
        return RuntimeDependencyManifest.parse(RuntimeDependencyManifest.HEADER + "\n"
                + "runtime\t" + runtimeId + "\t" + major + "\n"
                + "component\tcore\n"
                + "file\tcore\tlib/libjli.so\t" + HASH + "\n");
    }

    @SuppressWarnings("unchecked")
    private static LaunchPlan plan(File executable, int major) throws Exception {
        Constructor<LaunchPlan> constructor = (Constructor<LaunchPlan>) LaunchPlan.class
                .getDeclaredConstructor(String.class, int.class, File.class, String.class,
                        File.class, File.class, File.class, String.class, File.class, String.class,
                        List.class, List.class);
        constructor.setAccessible(true);
        return constructor.newInstance("fixture", Integer.valueOf(major), executable, "example.Main",
                new File("/inert/game"), new File("/inert/assets"), new File("/inert/assets/indexes/fixture.json"),
                "fixture", new File("/inert/natives"), "/inert/classpath",
                Arrays.asList("-Xms128M"), Collections.<String>emptyList());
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
