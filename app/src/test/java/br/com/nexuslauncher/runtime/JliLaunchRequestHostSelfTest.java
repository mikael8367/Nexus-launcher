package br.com.nexuslauncher.runtime;

import android.content.Context;

import br.com.nexuslauncher.game.launch.LaunchPlan;
import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
            testRuntimeVersionProbeArguments(executable.getCanonicalPath());

            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "runtime-fixture", HASH, manifest, false, true);
            }}, "risk acknowledgement is mandatory");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "runtime-fixture", HASH, manifest, true, false);
            }}, "independent trust-material acknowledgement is mandatory");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "runtime-fixture", "not-a-digest", manifest, true, true);
            }}, "digest syntax is mandatory");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "runtime-fixture", HASH, null, true, true);
            }}, "manifest is mandatory");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "different-runtime", HASH, manifest, true, true);
            }}, "manifest runtime identity must agree");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan(executable, 8), "runtime-fixture", HASH, manifest, true, true);
            }}, "manifest Java major must agree");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(null, "runtime-fixture", HASH, manifest, true, true);
            }}, "plan is mandatory");
            fails(new Action() { @Override public void run() throws Exception {
                JliLaunchRequest.prepare(plan, "", HASH, manifest, true, true);
            }}, "runtime identity is mandatory");

            final JliLaunchRequest request = JliLaunchRequest.prepare(plan, "runtime-fixture",
                    HASH, manifest, true, true);
            String[] copy = request.copyArgv();
            check(copy.length == 3, "request stores executable plus ordered plan arguments");
            check(executable.getCanonicalPath().equals(copy[0]) && "example.Main".equals(copy[2]),
                    "request preserves planned executable and main class");
            copy[0] = "mutated";
            check(executable.getCanonicalPath().equals(request.copyArgv()[0]),
                    "caller cannot mutate request argv");
            failsUnsupported(new Action() { @Override public void run() {
                manifest.files.add(null);
            }}, "manifest file inventory is immutable");
            failsUnsupported(new Action() { @Override public void run() {
                manifest.components.add("untrusted");
            }}, "manifest component inventory is immutable");
            check("runtime-fixture".equals(request.consumeForDispatch()), "first dispatch claim succeeds");
            fails(new Action() { @Override public void run() throws Exception {
                request.consumeForDispatch();
            }}, "request is one-shot");

            testConcurrentConsume(plan, manifest);
            testOrchestrator(plan, manifest, scratch);
        } finally {
            deleteTree(scratch);
        }
        System.out.println("JliLaunchRequestHostSelfTest: " + checks + " checks passed");
    }

    private static void testRuntimeVersionProbeArguments(String executable) {
        check(AndroidJliLaunchService.isRuntimeVersionProbe(
                new String[] { executable, "-version" }, executable),
                "the exact java -version diagnostic is allowed without a game Surface");
        check(!AndroidJliLaunchService.isRuntimeVersionProbe(
                new String[] { executable, "-version", "-Xmx1G" }, executable),
                "extra JVM arguments cannot disguise a game launch as a version probe");
        check(!AndroidJliLaunchService.isRuntimeVersionProbe(
                new String[] { executable, "-jar", "game.jar" }, executable),
                "Minecraft jar launches still require a game Surface");
        check(!AndroidJliLaunchService.isRuntimeVersionProbe(
                new String[] { "/different/java", "-version" }, executable),
                "version probes must target the registered Java executable");
        check(!AndroidJliLaunchService.isRuntimeVersionProbe(null, executable),
                "null argv is not a valid version probe");
    }

    private static void testConcurrentConsume(LaunchPlan plan, RuntimeDependencyManifest manifest)
            throws Exception {
        final int contenders = 16;
        final JliLaunchRequest shared = JliLaunchRequest.prepare(plan, "runtime-fixture", HASH,
                manifest, true, true);
        final CountDownLatch ready = new CountDownLatch(contenders);
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        try {
            @SuppressWarnings("unchecked")
            Future<Boolean>[] results = new Future[contenders];
            for (int i = 0; i < contenders; i++) {
                results[i] = pool.submit(new Callable<Boolean>() {
                    @Override public Boolean call() throws Exception {
                        ready.countDown();
                        start.await();
                        try {
                            return Boolean.valueOf("runtime-fixture".equals(shared.consumeForDispatch()));
                        } catch (IOException alreadyConsumed) {
                            return Boolean.FALSE;
                        }
                    }
                });
            }
            ready.await();
            start.countDown();
            int winners = 0;
            for (Future<Boolean> result : results) if (result.get().booleanValue()) winners++;
            check(winners == 1, "concurrent dispatch has exactly one winner");
            check(contenders - winners == contenders - 1,
                    "all concurrent duplicate dispatch attempts are rejected");
        } finally {
            pool.shutdownNow();
        }
    }

    private static void testOrchestrator(LaunchPlan plan, RuntimeDependencyManifest manifest,
            File scratch) throws Exception {
        File registryRoot = new File(scratch, "runtime-registry");
        RuntimeRegistry registry = new RuntimeRegistry(registryRoot, 35, true);
        final JliLaunchRequest request = JliLaunchRequest.prepare(plan, "runtime-fixture", HASH,
                manifest, true, true);
        AndroidJliLaunchService.resetHostCapture();
        failsIllegalArgument(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(null, registry, request, directExecutor(), noopCallback());
        }}, "orchestrator rejects null context before consuming request");
        failsIllegalArgument(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(new Context(), null, request, directExecutor(), noopCallback());
        }}, "orchestrator rejects null registry before consuming request");
        failsIllegalArgument(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(new Context(), registry, null, directExecutor(), noopCallback());
        }}, "orchestrator rejects null request");
        failsIllegalArgument(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(new Context(), registry, request, null, noopCallback());
        }}, "orchestrator rejects null callback executor before consuming request");
        failsIllegalArgument(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(new Context(), registry, request, directExecutor(), null);
        }}, "orchestrator rejects null callback before consuming request");
        check(AndroidJliLaunchService.hostCallCount == 0,
                "invalid orchestrator call does not reach service");

        AndroidJliLaunchOrchestrator.launch(new Context(), registry, request,
                directExecutor(), noopCallback());
        check(AndroidJliLaunchService.hostCallCount == 1,
                "valid orchestration delegates exactly once to service adapter");
        check(AndroidJliLaunchService.hostAllowRisk,
                "orchestrator does not suppress already acknowledged explicit risk");
        check("runtime-fixture".equals(AndroidJliLaunchService.hostRuntimeId)
                        && AndroidJliLaunchService.hostJavaMajor == 17,
                "orchestrator forwards runtime identity and Java major");
        check(AndroidJliLaunchService.hostArgv != null
                        && plan.javaExecutable.getCanonicalPath().equals(AndroidJliLaunchService.hostArgv[0]),
                "orchestrator forwards an independent argv snapshot");
        check(AndroidJliLaunchService.hostManifest == manifest,
                "orchestrator forwards the exact acknowledged manifest without claiming authenticity");
        fails(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(new Context(), registry, request,
                    directExecutor(), noopCallback());
        }}, "orchestrator rejects duplicate dispatch");
        check(AndroidJliLaunchService.hostCallCount == 1,
                "duplicate orchestrator call cannot reach service");

        final JliLaunchRequest failedRequest = JliLaunchRequest.prepare(plan, "runtime-fixture",
                HASH, manifest, true, true);
        AndroidJliLaunchService.hostFailure = new IOException("stub failure");
        fails(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(new Context(), registry, failedRequest,
                    directExecutor(), noopCallback());
        }}, "service setup IOException propagates accurately");
        AndroidJliLaunchService.hostFailure = null;
        fails(new Action() { @Override public void run() throws Exception {
            AndroidJliLaunchOrchestrator.launch(new Context(), registry, failedRequest,
                    directExecutor(), noopCallback());
        }}, "failed dispatch remains consumed and cannot be retried");

        testConcurrentOrchestration(plan, manifest, registry);
    }

    private static void testConcurrentOrchestration(LaunchPlan plan,
            RuntimeDependencyManifest manifest, final RuntimeRegistry registry) throws Exception {
        final int contenders = 12;
        final JliLaunchRequest shared = JliLaunchRequest.prepare(plan, "runtime-fixture", HASH,
                manifest, true, true);
        final CountDownLatch ready = new CountDownLatch(contenders);
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        AndroidJliLaunchService.resetHostCapture();
        try {
            @SuppressWarnings("unchecked")
            Future<Boolean>[] results = new Future[contenders];
            for (int i = 0; i < contenders; i++) {
                results[i] = pool.submit(new Callable<Boolean>() {
                    @Override public Boolean call() throws Exception {
                        ready.countDown();
                        start.await();
                        try {
                            AndroidJliLaunchOrchestrator.launch(new Context(), registry, shared,
                                    directExecutor(), noopCallback());
                            return Boolean.TRUE;
                        } catch (IOException duplicateOrFailure) {
                            return Boolean.FALSE;
                        }
                    }
                });
            }
            ready.await();
            start.countDown();
            int winners = 0;
            for (Future<Boolean> result : results) if (result.get().booleanValue()) winners++;
            check(winners == 1, "concurrent orchestrator calls have exactly one successful dispatch");
            check(AndroidJliLaunchService.hostCallCount == 1,
                    "concurrent duplicate calls reach the service adapter only once");
        } finally {
            pool.shutdownNow();
        }
    }

    private static Executor directExecutor() {
        return new Executor() { @Override public void execute(Runnable command) { command.run(); } };
    }

    private static AndroidJliLaunchService.Callback noopCallback() {
        return new AndroidJliLaunchService.Callback() {
            @Override public void onComplete(Integer result, IOException error) { }
        };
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

    private static void failsIllegalArgument(Action action, String description) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException: " + description);
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    private static void failsUnsupported(Action action, String description) throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected UnsupportedOperationException: " + description);
        } catch (UnsupportedOperationException expected) {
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
