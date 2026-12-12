package br.com.nexuslauncher.graphics;

/**
 * Single-pointer touchscreen adapter for a GLFW game window.
 *
 * <p>It deliberately exposes no virtual buttons or control layout. A finger
 * press/release is forwarded as a primary mouse-button press/release, while
 * movement is forwarded as pointer motion.
 */
public final class GameTouchInput {
    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_MOVE = 2;
    public static final int ACTION_CANCEL = 3;
    private static final int NO_POINTER = -1;

    public interface Sink {
        void sendTouch(int action, float x, float y);
    }

    private Sink sink;
    private int activePointerId = NO_POINTER;
    private float lastX;
    private float lastY;

    public synchronized void setSink(Sink nextSink) {
        cancelActivePointer();
        sink = nextSink;
    }

    public synchronized boolean onDown(int pointerId, float x, float y) {
        if (pointerId < 0 || !finite(x) || !finite(y) || sink == null) return false;
        cancelActivePointer();
        activePointerId = pointerId;
        lastX = x;
        lastY = y;
        sink.sendTouch(ACTION_DOWN, x, y);
        return true;
    }

    public synchronized boolean onMove(int pointerId, float x, float y) {
        if (pointerId != activePointerId || sink == null || !finite(x) || !finite(y)) return false;
        lastX = x;
        lastY = y;
        sink.sendTouch(ACTION_MOVE, x, y);
        return true;
    }

    public synchronized boolean onUp(int pointerId, float x, float y) {
        if (pointerId != activePointerId || sink == null) return false;
        if (finite(x) && finite(y)) {
            lastX = x;
            lastY = y;
        }
        sink.sendTouch(ACTION_UP, lastX, lastY);
        activePointerId = NO_POINTER;
        return true;
    }

    public synchronized boolean onPointerLost(int pointerId) {
        if (pointerId != activePointerId) return false;
        cancelActivePointer();
        return true;
    }

    public synchronized void cancel() {
        cancelActivePointer();
    }

    public synchronized boolean isPressed() {
        return activePointerId != NO_POINTER;
    }

    public synchronized int getActivePointerId() {
        return activePointerId;
    }

    private void cancelActivePointer() {
        if (activePointerId != NO_POINTER && sink != null) {
            sink.sendTouch(ACTION_CANCEL, lastX, lastY);
        }
        activePointerId = NO_POINTER;
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }
}