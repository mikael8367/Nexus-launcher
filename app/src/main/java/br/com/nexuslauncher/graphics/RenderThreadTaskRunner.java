package br.com.nexuslauncher.graphics;

import java.util.concurrent.CountDownLatch;

/** Host-testable wait/dispatch rules for work owned by the EGL render thread. */
final class RenderThreadTaskRunner {
    interface Executor {
        boolean post(Runnable task);
        boolean isCurrentThread();
    }

    private RenderThreadTaskRunner() { }

    /** Returns false only if the executor rejected the task; never waits on rejected work. */
    static boolean runAndWait(Executor executor, final Runnable task) {
        if (executor.isCurrentThread()) {
            task.run();
            return true;
        }
        final CountDownLatch done = new CountDownLatch(1);
        boolean accepted = executor.post(new Runnable() {
            @Override public void run() {
                try { task.run(); }
                finally { done.countDown(); }
            }
        });
        if (!accepted) return false;
        awaitUninterruptibly(done);
        return true;
    }

    /** Waits for a lifecycle barrier without letting interruption release EGL early. */
    static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
