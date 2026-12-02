package br.com.nexuslauncher.graphics;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Plain-JDK regression checks for render-thread dispatch and lifecycle waits. */
public final class RenderThreadTaskRunnerSelfTest {
    private RenderThreadTaskRunnerSelfTest() { }

    public static void main(String[] args) throws Exception {
        rejectedPostDoesNotRunOrWait();
        renderThreadRunsInline();
        acceptedPostWaitsDespiteInterruptAndRestoresFlag();
        System.out.println("RenderThreadTaskRunnerSelfTest: PASS (3 cases)");
    }

    private static void rejectedPostDoesNotRunOrWait() {
        final AtomicInteger runs = new AtomicInteger();
        boolean completed = RenderThreadTaskRunner.runAndWait(new RenderThreadTaskRunner.Executor() {
            @Override public boolean post(Runnable task) { return false; }
            @Override public boolean isCurrentThread() { return false; }
        }, new Runnable() { @Override public void run() { runs.incrementAndGet(); } });
        check(!completed, "rejected post reported completion");
        check(runs.get() == 0, "rejected task ran");
    }

    private static void renderThreadRunsInline() {
        final AtomicInteger runs = new AtomicInteger();
        boolean completed = RenderThreadTaskRunner.runAndWait(new RenderThreadTaskRunner.Executor() {
            @Override public boolean post(Runnable task) { throw new AssertionError("must not post to self"); }
            @Override public boolean isCurrentThread() { return true; }
        }, new Runnable() { @Override public void run() { runs.incrementAndGet(); } });
        check(completed && runs.get() == 1, "same-thread operation was not inline");
    }

    private static void acceptedPostWaitsDespiteInterruptAndRestoresFlag() throws Exception {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch releaseTask = new CountDownLatch(1);
        final CountDownLatch callerDone = new CountDownLatch(1);
        final AtomicBoolean completed = new AtomicBoolean();
        final AtomicBoolean interruptRestored = new AtomicBoolean();
        final RenderThreadTaskRunner.Executor executor = new RenderThreadTaskRunner.Executor() {
            @Override public boolean post(final Runnable task) {
                new Thread(new Runnable() {
                    @Override public void run() {
                        entered.countDown();
                        try { releaseTask.await(); }
                        catch (InterruptedException error) { throw new AssertionError(error); }
                        task.run();
                    }
                }, "host-test-render").start();
                return true;
            }
            @Override public boolean isCurrentThread() { return false; }
        };
        Thread caller = new Thread(new Runnable() {
            @Override public void run() {
                completed.set(RenderThreadTaskRunner.runAndWait(executor, new Runnable() {
                    @Override public void run() { }
                }));
                interruptRestored.set(Thread.currentThread().isInterrupted());
                callerDone.countDown();
            }
        }, "host-test-caller");
        caller.start();
        check(entered.await(2, TimeUnit.SECONDS), "render task did not start");
        caller.interrupt();
        check(callerDone.getCount() == 1, "caller returned before accepted work finished");
        releaseTask.countDown();
        check(callerDone.await(2, TimeUnit.SECONDS), "caller failed to finish after render task");
        check(completed.get(), "accepted task was not reported complete");
        check(interruptRestored.get(), "interrupt status was not restored");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
