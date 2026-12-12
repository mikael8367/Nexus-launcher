package br.com.nexuslauncher.graphics;

import android.content.Context;
import android.graphics.PixelFormat;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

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
    private boolean surfaceReady;
    private boolean surfaceAnnounced;
    private boolean released;

    public GlfwGameSurfaceView(Context context, Listener listener) {
        super(context);
        if (listener == null) throw new IllegalArgumentException("A surface listener is required.");
        this.listener = listener;
        setFocusable(true);
        setFocusableInTouchMode(true);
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
        surfaceReady = false;
        surfaceAnnounced = false;
        listener.onSurfaceDestroyed();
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
        released = true;
        getHolder().removeCallback(this);
        setKeepScreenOn(false);
    }
}
