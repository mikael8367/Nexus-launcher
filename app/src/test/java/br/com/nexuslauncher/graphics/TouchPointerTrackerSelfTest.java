package br.com.nexuslauncher.graphics;

/** Pure-Java host checks for the adapted Mojo pointer-tracking component. */
public final class TouchPointerTrackerSelfTest {
    private TouchPointerTrackerSelfTest() { }

    public static void main(String[] args) {
        tracksTheSamePointerAcrossIndexReordering();
        rebasesWhenPointerSetChangesOrTrackingIsCancelled();
        rejectsMalformedFramesWithoutMutatingState();
        rejectsOverflowingDeltasWithoutMutatingState();
    }

    private static void tracksTheSamePointerAcrossIndexReordering() {
        TouchPointerTracker tracker = new TouchPointerTracker();
        check(tracker.update(new int[]{7, 9}, new float[]{10, 20}, new float[]{30, 40}) == 0,
                "first frame should track the first pointer");
        check(tracker.getDeltaX() == 0f && tracker.getDeltaY() == 0f, "initial frame must be a zero-delta baseline");
        check(tracker.update(new int[]{9, 7}, new float[]{22, 13}, new float[]{44, 35}) == 1,
                "tracked pointer should be found after index reordering");
        check(tracker.getTrackedPointerId() == 7, "tracking should follow pointer ID, not its array index");
        check(tracker.getDeltaX() == 3f && tracker.getDeltaY() == 5f, "movement delta should use tracked pointer coordinates");
    }

    private static void rebasesWhenPointerSetChangesOrTrackingIsCancelled() {
        TouchPointerTracker tracker = new TouchPointerTracker();
        tracker.update(new int[]{4}, new float[]{1}, new float[]{2});
        tracker.update(new int[]{4}, new float[]{5}, new float[]{8});
        check(tracker.getDeltaX() == 4f && tracker.getDeltaY() == 6f, "single pointer movement mismatch");
        tracker.update(new int[]{4, 5}, new float[]{100, 200}, new float[]{300, 400});
        check(tracker.getTrackedPointerId() == 4 && tracker.getDeltaX() == 0f && tracker.getDeltaY() == 0f,
                "pointer-count change should safely rebase to the first pointer");
        tracker.update(new int[]{5, 6}, new float[]{8, 9}, new float[]{10, 11});
        check(tracker.getTrackedPointerId() == 5 && tracker.getDeltaX() == 0f,
                "disappearing tracked ID should safely rebase");
        tracker.cancel();
        check(tracker.getTrackedIndex() == -1, "cancel should clear the tracked index");
        tracker.update(new int[]{6}, new float[]{-3}, new float[]{-4});
        check(tracker.getDeltaX() == 0f && tracker.getDeltaY() == 0f, "post-cancel frame should be a fresh baseline");
    }

    private static void rejectsMalformedFramesWithoutMutatingState() {
        TouchPointerTracker tracker = new TouchPointerTracker();
        tracker.update(new int[]{2}, new float[]{1}, new float[]{1});
        expectInvalid(() -> tracker.update(new int[]{2}, new float[]{2, 3}, new float[]{2}));
        expectInvalid(() -> tracker.update(new int[]{2, 2}, new float[]{2, 3}, new float[]{2, 3}));
        expectInvalid(() -> tracker.update(new int[]{2}, new float[]{Float.NaN}, new float[]{2}));
        expectInvalid(() -> tracker.update(new int[]{2}, new float[]{Float.POSITIVE_INFINITY}, new float[]{2}));
        expectInvalid(() -> tracker.update(null, new float[]{2}, new float[]{2}));
        expectInvalid(() -> tracker.update(new int[0], new float[0], new float[0]));
        check(tracker.getDeltaX() == 0f && tracker.getDeltaY() == 0f && tracker.getTrackedPointerId() == 2,
                "invalid frame must not mutate existing tracking state");
    }

    private static void rejectsOverflowingDeltasWithoutMutatingState() {
        TouchPointerTracker tracker = new TouchPointerTracker();
        tracker.update(new int[]{3}, new float[]{-Float.MAX_VALUE}, new float[]{0});
        tracker.update(new int[]{3}, new float[]{-Float.MAX_VALUE / 2f}, new float[]{2});
        float previousDeltaX = tracker.getDeltaX();
        float previousDeltaY = tracker.getDeltaY();

        expectInvalid(() -> tracker.update(
                new int[]{3}, new float[]{Float.MAX_VALUE}, new float[]{9}));
        check(tracker.getTrackedIndex() == 0 && tracker.getTrackedPointerId() == 3,
                "overflowing delta must not change tracked pointer state");
        check(tracker.getDeltaX() == previousDeltaX && tracker.getDeltaY() == previousDeltaY,
                "overflowing delta must preserve prior deltas");

        tracker.update(new int[]{3}, new float[]{-Float.MAX_VALUE / 2f}, new float[]{2});
        check(tracker.getDeltaX() == 0f && tracker.getDeltaY() == 0f,
                "overflowing delta must not advance the coordinate baseline");
    }

    private static void expectInvalid(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected invalid pointer frame to be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
