package br.com.nexuslauncher.game.launch;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-wide single-flight guard for game launches. The isolated JLI service has its
 * own per-instance claim; this guard additionally prevents a second UI flow from even
 * preparing a request while one is in progress.
 */
public final class LaunchSingleFlight {
    private static final AtomicBoolean CLAIMED = new AtomicBoolean(false);

    private LaunchSingleFlight() { }

    /** @return true exactly when this caller acquired the single launch slot. */
    public static boolean tryClaim() {
        return CLAIMED.compareAndSet(false, true);
    }

    public static boolean isClaimed() {
        return CLAIMED.get();
    }

    /** Releases the slot; safe to call even when this caller does not hold it. */
    public static void release() {
        CLAIMED.set(false);
    }
}
