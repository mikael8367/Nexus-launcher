package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Standalone JDK 8 security/lifecycle tests; no JUnit, Android SDK or network required. */
public final class RuntimeRegistrySelfTest {
    private static int assertions;
    private static final String ID = "java-17-test";
    private static final String SHA = repeat('a', 64);

    public static void main(String[] args) throws Exception {
        testDiscoverySelectionAndVersionGates();
        testJava8ClientJvmLayout();
        testMissingJliRejected();
        testPinnedRecoveryFingerprint();
        testTamperingAndPermissions();
        testReleaseSizeLimits();
        testElfHeaderValidation();
        testSymlinkAndTraversal();
        testRootAliasRejected();
        testInstallerArchiveValidation();
        testManagerQueueCancellationAndCallbackExecutor();
        testManagerCloseAndRejectedWorker();
        testManagerCloseSubmitRace();
        System.out.println("PASS: " + assertions + " assertions (registry, tamper, symlink/traversal, versions, ABI/API, installer, manager lifecycle/executors/cancellation/races)");
    }

    private static void testDiscoverySelectionAndVersionGates() throws Exception {
        File root = temp("registry");
        try {
            File home = makeRuntime(root, ID, 17);
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            List<RuntimeRegistry.Entry> found = registry.discover();
            check(found.size() == 1 && found.get(0).javaMajor == 17, "discovery/version metadata");
            check(found.get(0).deviceCompatible && !found.get(0).validatedForUse && !found.get(0).isLaunchable(), "discovery is never authorization");
            fails(() -> registry.select(ID, 17), "discovery-only runtime selected");
            RuntimeRegistry.Entry trusted = registry.registerVerified(result(ID, home, 17));
            check(trusted.validatedForUse && SHA.equals(trusted.sourceArchiveSha256), "verified registration");
            check(registry.select(ID, 17).validatedForUse, "matching selection");
            testConcurrentRegistryReads(registry);
            fails(() -> registry.select(ID, 8), "wrong required Java major");
            fails(() -> registry.select("../" + ID, 17), "unsafe runtime ID");
            fails(() -> new RuntimeRegistry(root, 22, true).registerVerified(result(ID, home, 17)), "old API registration");
            fails(() -> new RuntimeRegistry(root, 35, false).registerVerified(result(ID, home, 17)), "non-ARM64 registration");
            fails(() -> registry.select(ID, 11), "unsupported requested major");
            check(registry.snapshot().size() == 1, "snapshot contains known runtime");
            try { registry.snapshot().clear(); throw new AssertionError("mutable snapshot"); } catch (UnsupportedOperationException expected) { assertions++; }
            for (int major : new int[] {8, 21, 25}) {
                String id = "java-" + major + "-test";
                File other = makeRuntime(root, id, major);
                RuntimeRegistry.Entry added = registry.registerVerified(result(id, other, major));
                check(added.javaMajor == major && registry.select(id, major).validatedForUse, "Java " + major + " parsing and selection");
            }
            check(new RuntimeRegistry(root, 22, false).discover().get(0).deviceCompatible == false, "API/ABI reflected in discovery");
        } finally { deleteTree(root); }
    }

    private static void testJava8ClientJvmLayout() throws Exception {
        File root = temp("java8-client-layout");
        try {
            String id = "java-8-client-layout";
            File home = makeRuntime(root, id, 8);
            File oldJvm = new File(home, "lib/server/libjvm.so");
            File clientJvm = new File(home, "lib/aarch64/client/libjvm.so");
            File parent = clientJvm.getParentFile();
            if (!parent.mkdirs() || !oldJvm.renameTo(clientJvm)) {
                throw new IOException("Could not stage Java 8 ARM64 client JVM layout");
            }
            File oldServer = oldJvm.getParentFile();
            if (oldServer.exists() && !oldServer.delete()) throw new IOException("Could not remove empty server directory");
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            RuntimeRegistry.Entry registered = registry.registerVerified(result(id, home, 8));
            check(registered.javaMajor == 8, "Java 8 client layout registers");
            check(clientJvm.getCanonicalPath().equals(registered.getJvmLibraryPath()),
                    "Java 8 client layout path is returned for launch preflight");
            check(registry.select(id, 8).validatedForUse, "Java 8 client layout remains validated");
        } finally { deleteTree(root); }
    }

    private static void testMissingJliRejected() throws Exception {
        File root = temp("missing-jli");
        try {
            File home = makeRuntime(root, ID, 17);
            File jli = new File(home, "lib/libjli.so");
            check(jli.delete(), "remove only test JLI fixture");
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            RuntimeRegistry.Entry discovered = registry.discover().get(0);
            check(!discovered.validatedForUse && !discovered.problems.isEmpty(),
                    "registry refuses runtime without libjli.so");
            fails(() -> registry.registerVerified(result(ID, home, 17)),
                    "registration refuses runtime without libjli.so");
            expectInvocationIOException(() -> invokeInstaller("validateRuntime",
                    new Class<?>[] {File.class, int.class}, home, 17),
                    "installer refuses runtime without libjli.so");
        } finally { deleteTree(root); }
    }

    private static void testPinnedRecoveryFingerprint() throws Exception {
        File firstRoot = temp("recovery-fingerprint-a");
        File secondRoot = temp("recovery-fingerprint-b");
        try {
            File first = makeRuntime(firstRoot, "first-runtime", 17);
            File second = makeRuntime(secondRoot, "second-runtime", 17);
            String firstHash = RuntimeRegistry.fingerprintPackageTree(first);
            String secondHash = RuntimeRegistry.fingerprintPackageTree(second);
            check(firstHash.matches("[0-9a-f]{64}") && firstHash.equals(secondHash),
                    "equal runtime trees have the same content fingerprint");
            check(RuntimeRegistry.packageTreeBytes(first) == RuntimeRegistry.packageTreeBytes(second)
                    && RuntimeRegistry.packageTreeBytes(first) > 0,
                    "recovery space estimate measures the actual preserved tree bytes");
            writeText(new File(second, "lib/extra.bin"), "modified");
            check(!firstHash.equals(RuntimeRegistry.fingerprintPackageTree(second)),
                    "changed runtime tree cannot pass pinned recovery comparison");
        } finally {
            deleteTree(firstRoot);
            deleteTree(secondRoot);
        }
    }

    private static void testTamperingAndPermissions() throws Exception {
        File root = temp("tamper");
        try {
            File home = makeRuntime(root, ID, 17);
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            registry.registerVerified(result(ID, home, 17));
            writeText(new File(home, "lib/extra.bin"), "changed after trust");
            fails(() -> registry.select(ID, 17), "content tampering must be rejected");
            check(registry.snapshot().isEmpty(), "tamper removes authorization and stale entry");
        } finally { deleteTree(root); }

        File perms = temp("perms");
        try {
            File home = makeRuntime(perms, ID, 17);
            RuntimeRegistry registry = new RuntimeRegistry(perms, 35, true);
            registry.registerVerified(result(ID, home, 17));
            File java = new File(home, "bin/java");
            java.setExecutable(false, false);
            java.setExecutable(false, true);
            if (!java.canExecute()) fails(() -> registry.select(ID, 17), "execution bit removal must be rejected");
        } finally { deleteTree(perms); }

        File bad = temp("version");
        try {
            File home = makeRuntime(bad, ID, 17);
            writeText(new File(home, "release"), "JAVA_VERSION=\"not-a-version\"\n");
            RuntimeRegistry.Entry entry = new RuntimeRegistry(bad, 35, true).discover().get(0);
            check(!entry.validatedForUse && !entry.problems.isEmpty(), "malformed release version rejected");
        } finally { deleteTree(bad); }
    }

    private static void testReleaseSizeLimits() throws Exception {
        File root = temp("oversized-release");
        try {
            File home = makeRuntime(root, ID, 17);
            byte[] oversized = new byte[65537];
            java.util.Arrays.fill(oversized, (byte) 'A');
            writeBytes(new File(home, "release"), oversized);
            RuntimeRegistry.Entry entry = new RuntimeRegistry(root, 35, true).discover().get(0);
            check(!entry.validatedForUse && !entry.problems.isEmpty(),
                    "registry rejects oversized release metadata");
            expectInvocationIOException(() -> invokeInstaller("validateRuntime",
                    new Class<?>[] {File.class, int.class}, home, 17),
                    "installer rejects oversized release metadata");
        } finally { deleteTree(root); }
    }

    private static void testElfHeaderValidation() throws Exception {
        File root = temp("elf-header");
        try {
            File home = makeRuntime(root, ID, 17);
            File[] binaries = {new File(home, "bin/java"), new File(home, "lib/server/libjvm.so"),
                    new File(home, "lib/libjli.so")};
            for (File binary : binaries) {
                int type = binary.getName().equals("java") ? 2 : 3;
                for (int length : new int[] {20, 24, 63}) {
                    assertElfRejected(home, binary, java.util.Arrays.copyOf(elf(type), length),
                            binary.getName() + " truncated to " + length + " bytes");
                }
                byte[] invalidHeaderSize = elf(type);
                invalidHeaderSize[52] = 63;
                assertElfRejected(home, binary, invalidHeaderSize,
                        binary.getName() + " with invalid e_ehsize");
            }
        } finally { deleteTree(root); }
    }

    private static void assertElfRejected(File home, File binary, byte[] malformed, String label) throws Exception {
        int type = binary.getName().equals("java") ? 2 : 3;
        try {
            writeBytes(binary, malformed);
            if (type == 2 && !binary.setExecutable(true, false) && !binary.canExecute()) {
                throw new IOException("set executable failed");
            }
            RuntimeRegistry registry = new RuntimeRegistry(home.getParentFile(), 35, true);
            fails(() -> registry.registerVerified(result(ID, home, 17)), "registry accepted " + label);
            expectInvocationIOException(() -> invokeInstaller("validateRuntime",
                    new Class<?>[] {File.class, int.class}, home, 17), "installer accepted " + label);
        } finally {
            writeBytes(binary, elf(type));
            if (type == 2 && !binary.setExecutable(true, false) && !binary.canExecute()) {
                throw new IOException("restore executable failed");
            }
        }
    }

    private static void testSymlinkAndTraversal() throws Exception {
        File root = temp("symlink");
        File external = temp("outside");
        try {
            File home = makeRuntime(root, ID, 17);
            writeText(new File(external, "secret"), "outside");
            File link = new File(home, "leak");
            try { Files.createSymbolicLink(link.toPath(), new File(external, "secret").toPath()); }
            catch (UnsupportedOperationException e) { return; }
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            RuntimeRegistry.Entry bad = registry.discover().get(0);
            check(!bad.validatedForUse && !bad.problems.isEmpty(), "discovery rejects symlink");
            fails(() -> registry.registerVerified(result(ID, home, 17)), "registration rejects symlink");
            check(new File(external, "secret").exists(), "symlink validation leaves external target unchanged");
        } finally { deleteTree(root); deleteTree(external); }
    }

    private static void testRootAliasRejected() throws Exception {
        File root = temp("root-alias");
        File alias = new File(root, ID);
        try {
            File home = makeRuntime(root, ID, 17);
            RuntimeRegistry registry = new RuntimeRegistry(root, 35, true);
            registry.registerVerified(result(ID, home, 17));
            File moved = new File(root, "other-runtime");
            check(home.renameTo(moved), "move only the temporary fixture");
            try { Files.createSymbolicLink(alias.toPath(), moved.toPath()); }
            catch (UnsupportedOperationException e) { return; }
            fails(() -> registry.select(ID, 17), "registered runtime root alias rejected");
            check(registry.snapshot().isEmpty(), "redirected runtime authorization revoked");
            boolean rejected = false;
            for (RuntimeRegistry.Entry entry : registry.discover()) {
                if (ID.equals(entry.id)) rejected = !entry.validatedForUse && !entry.problems.isEmpty();
            }
            check(rejected, "discovery rejects alias to sibling runtime");
            check(new File(moved, "release").isFile(), "alias rejection leaves target untouched");
        } finally {
            if (Files.isSymbolicLink(alias.toPath())) Files.delete(alias.toPath());
            deleteTree(root);
        }
    }

    private static void testInstallerArchiveValidation() throws Exception {
        File temp = temp("installer");
        try {
            File archive = new File(temp, "good.zip");
            java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(new FileOutputStream(archive));
            try {
                zip.putNextEntry(new java.util.zip.ZipEntry("bundle/release")); zip.write("JAVA_VERSION=\"17.0.1\"\n".getBytes("UTF-8")); zip.closeEntry();
                zip.putNextEntry(new java.util.zip.ZipEntry("bundle/bin/java")); zip.write(elf(2)); zip.closeEntry();
                zip.putNextEntry(new java.util.zip.ZipEntry("bundle/lib/server/libjvm.so")); zip.write(elf(3)); zip.closeEntry();
                zip.putNextEntry(new java.util.zip.ZipEntry("bundle/lib/libjli.so")); zip.write(elf(3)); zip.closeEntry();
            } finally { zip.close(); }
            File stage = new File(temp, "stage"); check(stage.mkdir(), "create stage");
            invokeInstaller("extractSafely", new Class<?>[] {File.class, File.class, String.class}, archive, stage, "bundle");
            invokeInstaller("validateRuntime", new Class<?>[] {File.class, int.class}, stage, 17);
            check(new File(stage, "bin/java").isFile(), "archiveRoot selection");
            deleteTree(stage);

            File malicious = new File(temp, "bad.zip");
            zip = new java.util.zip.ZipOutputStream(new FileOutputStream(malicious));
            try { zip.putNextEntry(new java.util.zip.ZipEntry("../escape")); zip.write(1); zip.closeEntry(); } finally { zip.close(); }
            File badStage = new File(temp, "bad-stage"); check(badStage.mkdir(), "create bad stage");
            expectInvocationIOException(() -> invokeInstaller("extractSafely", new Class<?>[] {File.class, File.class, String.class}, malicious, badStage, ""), "ZIP traversal rejected");
            check(!new File(temp.getParentFile(), "escape").exists(), "traversal did not write outside staging");
            expectInvocationIOException(() -> invokeInstaller("normalizeArchiveRoot", new Class<?>[] {String.class}, "../escape"), "archiveRoot traversal rejected");
            expectInvocationIOException(() -> invokeInstaller("validateHttpsUrl", new Class<?>[] {String.class}, "http://example.invalid/file.zip"), "HTTP downgrade rejected");
            String[] oldAbis = android.os.Build.SUPPORTED_ABIS;
            int oldApi = android.os.Build.VERSION.SDK_INT;
            try {
                android.os.Build.SUPPORTED_ABIS = new String[] {"x86_64"};
                expectDirectIOException(() -> VerifiedRuntimeInstaller.installHttps("https://example.invalid/runtime.zip", temp, "id", 17, SHA, ""), "installer ABI gate before network");
                android.os.Build.SUPPORTED_ABIS = new String[] {"arm64-v8a"};
                android.os.Build.VERSION.SDK_INT = 22;
                expectDirectIOException(() -> VerifiedRuntimeInstaller.installHttps("https://example.invalid/runtime.zip", temp, "id", 17, SHA, ""), "installer API gate before network");
            } finally { android.os.Build.SUPPORTED_ABIS = oldAbis; android.os.Build.VERSION.SDK_INT = oldApi; }
        } finally { deleteTree(temp); }
    }

    private static void testManagerQueueCancellationAndCallbackExecutor() throws Exception {
        File root = temp("manager");
        ManualExecutor worker = new ManualExecutor();
        RuntimeManager manager = new RuntimeManager(root, worker);
        final List<Runnable> callbacks = new ArrayList<Runnable>();
        Executor callbackExecutor = callbacks::add;
        final AtomicInteger calls = new AtomicInteger();
        RuntimeManager.Operation canceled = manager.refreshAsync(callbackExecutor, (value, error) -> calls.incrementAndGet());
        check(canceled.cancel(), "first cancellation accepted");
        check(!canceled.cancel(), "second cancellation idempotent");
        worker.runNext();
        check(callbacks.size() == 1 && calls.get() == 0, "callback routed through provided executor");
        callbacks.remove(0).run();
        check(calls.get() == 1, "cancel callback exactly once");
        RuntimeManager.Operation completed = manager.refreshAsync(callbackExecutor, (value, error) -> calls.incrementAndGet());
        worker.runNext();
        check(!completed.cancel(), "completed operation cannot report a false successful cancellation");
        callbacks.remove(0).run();
        check(calls.get() == 2, "completed operation callback exactly once");
        manager.close();
        check(worker.isShutdown(), "manager closes its supplied worker");
        deleteTree(root);

        File root2 = temp("manager-callback");
        java.util.concurrent.ExecutorService real = java.util.concurrent.Executors.newSingleThreadExecutor();
        RuntimeManager manager2 = new RuntimeManager(root2, real);
        final CountDownLatch queued = new CountDownLatch(1);
        final List<Runnable> posted = new ArrayList<Runnable>();
        final AtomicInteger callbackThread = new AtomicInteger();
        manager2.refreshAsync(task -> { synchronized (posted) { posted.add(task); } queued.countDown(); }, (value, error) -> callbackThread.set(1));
        check(queued.await(5, TimeUnit.SECONDS), "worker posted callback");
        check(callbackThread.get() == 0, "callback not invoked directly on worker");
        synchronized (posted) { posted.remove(0).run(); }
        check(callbackThread.get() == 1, "callback runs only after callback executor dispatch");
        manager2.close(); deleteTree(root2);
    }

    private static void testManagerCloseAndRejectedWorker() throws Exception {
        File root = temp("manager-close");
        ManualExecutor worker = new ManualExecutor();
        RuntimeManager manager = new RuntimeManager(root, worker);
        manager.close();
        final AtomicInteger errorCount = new AtomicInteger();
        manager.refreshAsync(Runnable::run, (value, error) -> { check(error != null, "closed manager reports error"); errorCount.incrementAndGet(); });
        check(errorCount.get() == 1, "closed manager callback once");
        deleteTree(root);

        File root2 = temp("manager-reject");
        ManualExecutor rejecting = new ManualExecutor(); rejecting.reject = true;
        RuntimeManager rejected = new RuntimeManager(root2, rejecting);
        final AtomicInteger count = new AtomicInteger();
        rejected.refreshAsync(Runnable::run, (value, error) -> { check(error instanceof RejectedExecutionException, "rejected worker error delivered"); count.incrementAndGet(); });
        check(count.get() == 1, "worker rejection callback exactly once");
        rejected.close(); deleteTree(root2);
    }

    private static void testConcurrentRegistryReads(final RuntimeRegistry registry) throws Exception {
        final int threads = 4, iterations = 8;
        final CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(threads);
        final java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        for (int t = 0; t < threads; t++) {
            final int index = t;
            new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        if (((i + index) & 1) == 0) check(registry.select(ID, 17).validatedForUse, "concurrent select stays verified");
                        else check(registry.discover().get(0).validatedForUse, "concurrent discovery preserves trust");
                    }
                } catch (Throwable e) { failure.compareAndSet(null, e); }
                finally { done.countDown(); }
            }, "runtime-registry-reader-" + t).start();
        }
        start.countDown();
        check(done.await(10, TimeUnit.SECONDS), "registry read race completes");
        check(failure.get() == null, "registry read race remains consistent: " + failure.get());
    }

    private static void testManagerCloseSubmitRace() throws Exception {
        File root = temp("manager-race");
        RuntimeManager manager = new RuntimeManager(root);
        final int operations = 64;
        final CountDownLatch start = new CountDownLatch(1), done = new CountDownLatch(operations);
        final AtomicInteger delivered = new AtomicInteger();
        final java.util.concurrent.atomic.AtomicReference<Throwable> unexpected = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread submitter = new Thread(() -> {
            try {
                start.await();
                for (int i = 0; i < operations; i++) {
                    manager.refreshAsync(Runnable::run, (value, error) -> {
                        if (error != null && !(error instanceof IllegalStateException)) unexpected.compareAndSet(null, error);
                        delivered.incrementAndGet(); done.countDown();
                    });
                }
            } catch (Throwable t) { unexpected.compareAndSet(null, t); }
        }, "runtime-submit-race");
        Thread closer = new Thread(() -> {
            try { start.await(); manager.close(); }
            catch (Throwable t) { unexpected.compareAndSet(null, t); }
        }, "runtime-close-race");
        submitter.start(); closer.start(); start.countDown();
        submitter.join(5000); closer.join(5000);
        check(done.await(10, TimeUnit.SECONDS), "close/submit race delivers every callback");
        check(unexpected.get() == null, "close/submit race has no unexpected failure: " + unexpected.get());
        check(delivered.get() == operations, "close/submit race delivers exactly once per operation");
        deleteTree(root);
    }

    private static File makeRuntime(File root, String id, int major) throws IOException {
        File home = new File(root, id);
        check(home.mkdirs(), "create runtime home");
        File bin = new File(home, "bin"), server = new File(home, "lib/server"), lib = new File(home, "lib");
        check(bin.mkdirs() && server.mkdirs(), "create runtime dirs");
        writeText(new File(home, "release"), "JAVA_VERSION=\"" + (major == 8 ? "1.8.0_402" : major + ".0.10") + "\"\n");
        File java = new File(bin, "java"); writeBytes(java, elf(2));
        writeBytes(new File(server, "libjvm.so"), elf(3));
        writeBytes(new File(lib, "libjli.so"), elf(3));
        if (!java.setExecutable(true, false) && !java.canExecute()) throw new IOException("set executable failed");
        return home;
    }

    private static VerifiedRuntimeInstaller.InstallResult result(String id, File home, int major) throws Exception {
        Constructor<?> constructor = VerifiedRuntimeInstaller.InstallResult.class.getDeclaredConstructor(String.class, File.class, int.class, String.class);
        constructor.setAccessible(true);
        return (VerifiedRuntimeInstaller.InstallResult) constructor.newInstance(id, home, major, SHA);
    }
    private static void invokeInstaller(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = VerifiedRuntimeInstaller.class.getDeclaredMethod(name, types); method.setAccessible(true);
        try { method.invoke(null, args); } catch (InvocationTargetException e) { if (e.getCause() instanceof Exception) throw (Exception)e.getCause(); throw e; }
    }
    private static void expectInvocationIOException(Checked action, String message) throws Exception {
        try { action.run(); throw new AssertionError(message); } catch (IOException expected) { assertions++; }
    }
    private static void expectDirectIOException(Checked action, String message) throws Exception {
        try { action.run(); throw new AssertionError(message); } catch (IOException expected) { assertions++; }
    }
    private static byte[] elf(int type) {
        byte[] h = new byte[64]; h[0]=0x7f; h[1]='E'; h[2]='L'; h[3]='F'; h[4]=2; h[5]=1; h[6]=1; h[16]=(byte)type; h[18]=(byte)183; h[20]=1; h[52]=64; return h;
    }
    private static void writeText(File f, String s) throws IOException { writeBytes(f, s.getBytes("UTF-8")); }
    private static void writeBytes(File f, byte[] b) throws IOException { FileOutputStream o = new FileOutputStream(f); try { o.write(b); } finally { o.close(); } }
    private static String repeat(char c, int n) { StringBuilder b=new StringBuilder(); while(n-->0)b.append(c); return b.toString(); }
    private static File temp(String label) throws IOException { File f=File.createTempFile("nx-"+label+"-", ""); if(!f.delete()||!f.mkdir())throw new IOException("temp dir"); return f; }
    private static void fails(Checked action, String message) throws Exception { try { action.run(); throw new AssertionError(message); } catch (IOException expected) { assertions++; } }
    private static void check(boolean value, String message) { assertions++; if(!value)throw new AssertionError(message); }
    private static void deleteTree(File f) { if(f==null||!f.exists())return; File[] c=f.listFiles(); if(c!=null)for(File x:c)deleteTree(x); f.delete(); }
    private interface Checked { void run() throws Exception; }

    private static final class ManualExecutor extends AbstractExecutorService {
        final List<Runnable> queue = new ArrayList<Runnable>(); boolean shutdown; boolean reject;
        @Override public synchronized void execute(Runnable r) { if(reject||shutdown)throw new RejectedExecutionException(); queue.add(r); }
        synchronized void runNext() { if(!queue.isEmpty())queue.remove(0).run(); }
        @Override public synchronized void shutdown() { shutdown=true; }
        @Override public synchronized List<Runnable> shutdownNow() { shutdown=true; List<Runnable> r=new ArrayList<Runnable>(queue); queue.clear(); return r; }
        @Override public synchronized boolean isShutdown() { return shutdown; }
        @Override public synchronized boolean isTerminated() { return shutdown&&queue.isEmpty(); }
        @Override public boolean awaitTermination(long t, TimeUnit u) { return isTerminated(); }
    }
}
