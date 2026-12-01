package br.com.nexuslauncher.graphics;

/**
 * Host-testable touch pointer tracker for a future Android-to-GLFW input bridge.
 *
 * <p>Adapted from MojoLauncher's {@code git.artdeell.mojo.input.mouse.PointerTracker}
 * (MojoLauncher commit 510e12ee6825c77f6db61b8d3025841ef7b6c1e9). The upstream
 * implementation is by the MojoLauncher contributors and is licensed under GNU
 * LGPL v3; see {@code third_party/licenses/MojoLauncher-LGPL-3.0.txt}. This
 * adaptation removes the Android MotionEvent dependency, validates frame inputs,
 * and exposes scalar deltas rather than a mutable array. It is not wired to a
 * runtime, renderer, or launcher event path.
 */
public final class TouchPointerTracker {
    private boolean coldStart = true;
    private int trackedPointerId;
    private int pointerCount;
    private float lastX;
    private float lastY;
    private float deltaX;
    private float deltaY;
    private int trackedIndex = -1;

    /**
     * Consume one touch frame. Pointer IDs and coordinates must describe the
     * same non-empty set and pointer IDs must be unique. Returns the tracked
     * pointer's index in this frame; a rebase frame produces zero delta.
     */
    public int update(int[] pointerIds, float[] xs, float[] ys) {
        validate(pointerIds, xs, ys);
        int count = pointerIds.length;
        int index = coldStart || count != pointerCount ? -1 : indexOf(pointerIds, trackedPointerId);
        if (index < 0) {
            trackedPointerId = pointerIds[0];
            pointerCount = count;
            lastX = xs[0];
            lastY = ys[0];
            deltaX = 0f;
            deltaY = 0f;
            trackedIndex = 0;
            coldStart = false;
            return trackedIndex;
        }
        float nextDeltaX = xs[index] - lastX;
        float nextDeltaY = ys[index] - lastY;
        // Two finite float coordinates can still produce an infinite delta
        // when their difference exceeds Float.MAX_VALUE. Reject that frame
        // before changing any tracker state, just like malformed input.
        if (Float.isNaN(nextDeltaX) || Float.isInfinite(nextDeltaX)
                || Float.isNaN(nextDeltaY) || Float.isInfinite(nextDeltaY)) {
            throw new IllegalArgumentException("pointer movement deltas must be finite");
        }
        deltaX = nextDeltaX;
        deltaY = nextDeltaY;
        lastX = xs[index];
        lastY = ys[index];
        trackedIndex = index;
        return trackedIndex;
    }

    /** Forget the active pointer; the next valid frame establishes a baseline. */
    public void cancel() {
        coldStart = true;
        pointerCount = 0;
        trackedIndex = -1;
        deltaX = 0f;
        deltaY = 0f;
    }

    public float getDeltaX() { return deltaX; }
    public float getDeltaY() { return deltaY; }
    public int getTrackedPointerId() { return trackedPointerId; }
    public int getTrackedIndex() { return trackedIndex; }

    private static int indexOf(int[] ids, int id) {
        for (int i = 0; i < ids.length; i++) if (ids[i] == id) return i;
        return -1;
    }

    private static void validate(int[] ids, float[] xs, float[] ys) {
        if (ids == null || xs == null || ys == null || ids.length == 0
                || ids.length != xs.length || ids.length != ys.length) {
            throw new IllegalArgumentException("pointer frame arrays must be non-null, equal-sized, and non-empty");
        }
        for (int i = 0; i < ids.length; i++) {
            if (Float.isNaN(xs[i]) || Float.isInfinite(xs[i])
                    || Float.isNaN(ys[i]) || Float.isInfinite(ys[i])) {
                throw new IllegalArgumentException("pointer coordinates must be finite");
            }
            for (int j = 0; j < i; j++) {
                if (ids[i] == ids[j]) throw new IllegalArgumentException("pointer IDs must be unique");
            }
        }
    }
}
