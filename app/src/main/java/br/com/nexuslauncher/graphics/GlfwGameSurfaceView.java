package br.com.nexuslauncher.graphics;

import android.content.Context;
import android.graphics.PixelFormat;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.MotionEvent;

/**
 * Full-screen game surface for the isolated Minecraft process.
 *
 * <p>This view intentionally does not create an EGL context. It owns only Android's Surface;
 * the service process passes that Surface to Mojo GLFW, which creates and owns EGL on the
 * Minecraft/LWJGL render thread.
 */
public final class GlfwGameSurfaceView extends SurfaceView implements SurfaceHolder.Callback {
    public interface Listener {
        void onSurfaceAvailable(Surface surface, int width, int height);
        void onSurfaceSizeChanged(Surface surface, int width, int height);
        void onSurfaceDestroyed();
    }

    private final Listener listener;
    private final GameTouchInput touchInput = new GameTouchInput();
    private boolean surfaceReady;
    private boolean surfaceAnnounced;
    private boolean released;
    private int resolutionPercent = 100;

    public GlfwGameSurfaceView(Context context, Listener listener) {
        super(context);
        if (listener == null) throw new IllegalArgumentException("A surface listener is required.");
        this.listener = listener;
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setKeepScreenOn(true);
        getHolder().setFormat(PixelFormat.RGBA_8888);
        getHolder().addCallback(this);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        Surface surface = holder.getSurface();
        if (released || surface == null || !surface.isValid()) return;
        surfaceReady = true;
        requestFocus();
        announceSurfaceIfSized(surface);
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        Surface surface = holder.getSurface();
        if (released || !surfaceReady || surface == null || !surface.isValid()) return;
        if (!surfaceAnnounced) {
            if (width > 0 && height > 0) {
                surfaceAnnounced = true;
                listener.onSurfaceAvailable(surface, width, height);
            }
        } else {
            listener.onSurfaceSizeChanged(surface, width, height);
        }
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        if (!surfaceReady) return;
        touchInput.cancel();
        surfaceReady = false;
        surfaceAnnounced = false;
        listener.onSurfaceDestroyed();
    }

    /** Connects the native input channel after GLFW is prepared in the game process. */
    public void setTouchEventSink(GameTouchInput.Sink sink) {
        touchInput.setSink(sink);
    }

    /**
     * Scales the Surface buffer while Android continues displaying it in the full-size view.
     * The SurfaceHolder callback reports the new buffer dimensions to the GLFW session.
     */
    public void setResolutionPercent(int percent) {
        int value = Math.max(1, Math.min(100, percent));
        resolutionPercent = value;
        if (!surfaceReady || released || getWidth() <= 0 || getHeight() <= 0) return;
        int bufferWidth = Math.max(1, Math.round(getWidth() * value / 100f));
        int bufferHeight = Math.max(1, Math.round(getHeight() * value / 100f));
        getHolder().setFixedSize(bufferWidth, bufferHeight);
    }

    public int getResolutionPercent() { return resolutionPercent; }

    /**
     * A finger acts as the primary mouse button: press, move while held, and release.
     * This is basic touch input only; no virtual controls or button overlay is created.
     */
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event == null) return false;
        if (released || !surfaceReady) {
            touchInput.cancel();
            return false;
        }

        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                touchInput.onDown(event.getPointerId(index),
                        scaledTouchX(event.getX(index)), scaledTouchY(event.getY(index)));
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                // Only the first finger is mapped until a multitouch layout is implemented.
                return touchInput.isPressed();
            case MotionEvent.ACTION_MOVE:
                int pointerId = touchInput.getActivePointerId();
                int pointerIndex = pointerId < 0 ? -1 : event.findPointerIndex(pointerId);
                if (pointerIndex >= 0) {
                    touchInput.onMove(pointerId,
                            scaledTouchX(event.getX(pointerIndex)), scaledTouchY(event.getY(pointerIndex)));
                } else if (pointerId >= 0) {
                    touchInput.cancel();
                }
                return pointerId >= 0;
            case MotionEvent.ACTION_POINTER_UP:
                return touchInput.onPointerLost(event.getPointerId(index)) || touchInput.isPressed();
            case MotionEvent.ACTION_UP:
                int active = touchInput.getActivePointerId();
                boolean handled = active >= 0
                        && touchInput.onUp(event.getPointerId(index),
                                scaledTouchX(event.getX(index)), scaledTouchY(event.getY(index)));
                if (handled) performClick();
                return handled;
            case MotionEvent.ACTION_CANCEL:
                boolean wasPressed = touchInput.isPressed();
                touchInput.cancel();
                return wasPressed;
            default:
                return touchInput.isPressed();
        }
    }

    // MotionEvent coordinates are in view pixels; GLFW expects surface-buffer
    // pixels. They differ only when a fixed buffer size is set (resolution <100%).
    private float scaledTouchX(float x) {
        int viewW = getWidth();
        android.graphics.Rect frame = getHolder().getSurfaceFrame();
        if (viewW <= 0 || frame == null || frame.width() <= 0 || frame.width() == viewW) return x;
        return x * frame.width() / (float) viewW;
    }

    private float scaledTouchY(float y) {
        int viewH = getHeight();
        android.graphics.Rect frame = getHolder().getSurfaceFrame();
        if (viewH <= 0 || frame == null || frame.height() <= 0 || frame.height() == viewH) return y;
        return y * frame.height() / (float) viewH;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private void announceSurfaceIfSized(Surface surface) {
        android.graphics.Rect frame = getHolder().getSurfaceFrame();
        int width = frame == null ? getWidth() : frame.width();
        int height = frame == null ? getHeight() : frame.height();
        if (width > 0 && height > 0) {
            surfaceAnnounced = true;
            listener.onSurfaceAvailable(surface, width, height);
        }
    }

    /** Removes callbacks when the game session is finished or cancelled. */
    public void release() {
        if (released) return;
        touchInput.cancel();
        touchInput.setSink(null);
        released = true;
        getHolder().removeCallback(this);
        setKeepScreenOn(false);
    }
}
