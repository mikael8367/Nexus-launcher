package br.com.nexuslauncher.game.runtime;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Asynchronous, serialized facade for UI callers. It delegates all downloads to the existing
 * VerifiedRuntimeInstaller and never starts a JVM. Callbacks are always posted to the caller's
 * executor; cancellation is cooperative and never interrupts/deletes an installer transaction.
 */
public final class RuntimeManager implements AutoCloseable {
    private final RuntimeRegistry registry;
    private final ExecutorService worker;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final PinnedRuntimeReceiptStore receiptStore;

    /** Uses a private, single-thread worker so scans/install/selection do not race one another. */
    public RuntimeManager(File runtimesDirectory) throws IOException {
        this(runtimesDirectory, Executors.newSingleThreadExecutor(), null);
    }

    /** Android UI constructor with durable, Keystore-authenticated pinned-runtime receipts. */
    public RuntimeManager(Context context, File runtimesDirectory) throws IOException {
        this(runtimesDirectory, Executors.newSingleThreadExecutor(),
                new PinnedRuntimeReceiptStore(context));
    }

    /** Test/integration constructor; pass a serialized executor if sharing worker lifecycle. */
    public RuntimeManager(File runtimesDirectory, ExecutorService worker) throws IOException {
        this(runtimesDirectory, worker, null);
    }

    private RuntimeManager(File runtimesDirectory, ExecutorService worker,
            PinnedRuntimeReceiptStore receiptStore) throws IOException {
        if (worker == null) throw new IllegalArgumentException("Worker executor is required.");
        this.worker = worker;
        this.receiptStore = receiptStore;
        this.registry = new RuntimeRegistry(runtimesDirectory, Build.VERSION.SDK_INT,
                VerifiedRuntimeInstaller.deviceSupportsArm64());
    }

    public RuntimeRegistry registry() { return registry; }

    /** Keystore receipt protection failure detail, or null when receipts persist normally. */
    public String receiptProtectionError() {
        return receiptStore == null ? null : receiptStore.protectionError();
    }

    public Operation refreshAsync(Executor callbackExecutor, Callback<List<RuntimeRegistry.Entry>> callback) {
        return submit(callbackExecutor, callback, new Work<List<RuntimeRegistry.Entry>>() {
            @Override public List<RuntimeRegistry.Entry> run(Operation operation) throws Exception {
                operation.throwIfCancelled();
                registry.discover();
                if (receiptStore != null) receiptStore.restore(registry);
                operation.throwIfCancelled();
                return registry.snapshot();
            }
        });
    }

    public Operation selectAsync(final String runtimeId, final int requiredJavaMajor,
            Executor callbackExecutor, Callback<RuntimeRegistry.Entry> callback) {
        return submit(callbackExecutor, callback, new Work<RuntimeRegistry.Entry>() {
            @Override public RuntimeRegistry.Entry run(Operation operation) throws Exception {
                operation.throwIfCancelled();
                RuntimeRegistry.Entry selected = registry.select(runtimeId, requiredJavaMajor);
                operation.throwIfCancelled();
                return selected;
            }
        });
    }

    /**
     * Installs only with the caller's explicitly supplied HTTPS URL and independently trusted
     * archive digest. No URL, vendor, version mapping, or checksum is embedded here.
     */
    public Operation installAsync(final String sourceUrl, final String runtimeId,
            final int expectedJavaMajor, final String expectedSha256, final String archiveRoot,
            Executor callbackExecutor, Callback<RuntimeRegistry.Entry> callback) {
        return submit(callbackExecutor, callback, new Work<RuntimeRegistry.Entry>() {
            @Override public RuntimeRegistry.Entry run(Operation operation) throws Exception {
                operation.throwIfCancelled();
                VerifiedRuntimeInstaller.InstallResult installed = VerifiedRuntimeInstaller.installHttps(
                        sourceUrl, registryRoot(), runtimeId, expectedJavaMajor, expectedSha256, archiveRoot);
                // If cancellation arrived while the installer was running, preserve the committed
                // runtime but do not register it as selectable or pretend cancellation rolled it back.
                operation.throwIfCancelled();
                return registry.registerVerified(installed);
            }
        });
    }

    /**
     * Downloads one official Mojo/Pojav Android ARM64 runtime from its pinned upstream archive,
     * verifies the complete ZIP digest, stages the TAR.XZ pair safely and registers the result for
     * this process. This still does not establish that Android can launch the JVM.
     */
    public Operation installPinnedPojavAsync(final int javaMajor,
            final PinnedPojavRuntimeInstaller.Listener progressListener,
            Executor callbackExecutor, Callback<RuntimeRegistry.Entry> callback) {
        return submit(callbackExecutor, callback, new Work<RuntimeRegistry.Entry>() {
            @Override public RuntimeRegistry.Entry run(final Operation operation) throws Exception {
                if (receiptStore == null) {
                    throw new IllegalStateException("Instalação automática exige recibo Android Keystore.");
                }
                receiptStore.ensureReady();
                operation.throwIfCancelled();
                registry.discover();
                receiptStore.restore(registry);
                for (RuntimeRegistry.Entry existing : registry.snapshot()) {
                    if (existing != null && existing.javaMajor == javaMajor
                            && existing.validatedForUse && existing.deviceCompatible) {
                        return registry.select(existing.id, javaMajor);
                    }
                }
                VerifiedRuntimeInstaller.InstallResult installed = PinnedPojavRuntimeInstaller.install(
                        javaMajor, registryRoot(), new PinnedPojavRuntimeInstaller.Cancellation() {
                            @Override public boolean isCancelled() { return operation.isCancelled(); }
                        }, progressListener);
                // Persist the authenticated receipt immediately after registering the committed tree.
                RuntimeRegistry.Entry registered = registry.registerVerified(installed);
                receiptStore.save(registered);
                return registered;
            }
        });
    }

    private File registryRoot() { return registry.installDirectory(); }

    private <T> Operation submit(final Executor callbackExecutor, final Callback<T> callback,
            final Work<T> work) {
        if (callbackExecutor == null || callback == null) throw new IllegalArgumentException("Callback and executor are required.");
        final Operation operation = new Operation();
        if (closed.get()) {
            operation.finish();
            post(callbackExecutor, callback, null, new IllegalStateException("RuntimeManager is closed."));
            return operation;
        }
        try {
            worker.execute(new Runnable() {
                @Override public void run() {
                    T value = null;
                    Exception failure = null;
                    try {
                        if (closed.get()) throw new IllegalStateException("RuntimeManager is closed.");
                        value = work.run(operation);
                    } catch (CancellationException e) {
                        failure = e;
                    } catch (Exception e) {
                        failure = e;
                    }
                    if (operation.finishAndIsCancelled() && failure == null) {
                        value = null;
                        failure = new CancellationException("Operação cancelada; dados existentes foram preservados.");
                    }
                    post(callbackExecutor, callback, value, failure);
                }
            });
        } catch (RejectedExecutionException e) {
            operation.finish();
            Exception failure = closed.get()
                    ? new IllegalStateException("RuntimeManager is closed.")
                    : e;
            post(callbackExecutor, callback, null, failure);
        }
        return operation;
    }

    private static <T> void post(Executor executor, final Callback<T> callback,
            final T value, final Exception failure) {
        try {
            executor.execute(new Runnable() {
                @Override public void run() { callback.onComplete(value, failure); }
            });
        } catch (RuntimeException ignored) {
            // A stopped UI executor cannot safely be recovered here. No worker thread invokes UI directly.
        }
    }

    @Override public void close() {
        if (closed.compareAndSet(false, true)) worker.shutdown();
    }

    public interface Callback<T> {
        /** Exactly one callback when the callback executor accepts the posted result. */
        void onComplete(T value, Exception error);
    }

    private interface Work<T> { T run(Operation operation) throws Exception; }

    /** Cancellation before work starts prevents it. During install it is observed after safe commit. */
    public static final class Operation {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private boolean completed;
        public synchronized boolean cancel() {
            return !completed && cancelled.compareAndSet(false, true);
        }
        public boolean isCancelled() { return cancelled.get(); }
        private synchronized void finish() { completed = true; }
        private synchronized boolean finishAndIsCancelled() {
            completed = true;
            return cancelled.get();
        }
        private void throwIfCancelled() {
            if (cancelled.get()) throw new CancellationException("Operação cancelada; dados existentes foram preservados.");
        }
    }
}
