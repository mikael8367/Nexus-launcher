package br.com.nexuslauncher.graphics;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.view.Surface;

/**
 * Owns the EGL display, config and context for the future game surface.
 *
 * <p>Status: diagnostic foundation. It creates and tears down a real OpenGL ES 2
 * context bound to an Android {@link Surface}, which is the prerequisite for
 * every later graphics step (renderer integration, LWJGL window mapping, JVM
 * loop). It does not yet connect to a JVM and does not render game content.
 *
 * <p>Threading: every method must run on the render thread that owns this
 * object; {@code GameWindowSurface} enforces that with a dedicated HandlerThread.
 */
public final class EglCore implements AutoCloseable {

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLConfig config;
    private int clientApiMask;
    private int depthBits;

    /** Initializes the display, selects a GLES2 renderable config and creates the context. */
    public void create() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY) throw fail("eglGetDisplay");
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw fail("eglInitialize");

        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        // Some mobile GPUs expose only a 16-bit depth buffer. Prefer 24-bit,
        // then fall back to 16-bit instead of failing the entire EGL startup.
        config = chooseConfig(configs, count, 24);
        depthBits = 24;
        if (config == null) {
            config = chooseConfig(configs, count, 16);
            depthBits = 16;
        }
        if (config == null) throw fail("eglChooseConfig (depth 24/16)");

        int[] contextAttribs = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
        if (context == EGL14.EGL_NO_CONTEXT) throw fail("eglCreateContext");

        int[] renderable = new int[1];
        EGL14.eglGetConfigAttrib(display, config, EGL14.EGL_RENDERABLE_TYPE, renderable, 0);
        clientApiMask = 0;
        if ((renderable[0] & EGL14.EGL_OPENGL_ES2_BIT) != 0) clientApiMask |= GraphicsPreflight.EGL_API_ES2;
        if ((renderable[0] & EGLExt.EGL_OPENGL_ES3_BIT_KHR) != 0) clientApiMask |= GraphicsPreflight.EGL_API_ES3;
    }

    private EGLConfig chooseConfig(EGLConfig[] configs, int[] count, int depth) {
        int[] attribs = {
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, depth,
                EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_NONE
        };
        count[0] = 0;
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0)
                || count[0] < 1) return null;
        return configs[0];
    }

    /** Client API bits supported by the chosen config; see GraphicsPreflight. */
    public int clientApiMask() {
        return clientApiMask;
    }

    /** Selected EGL depth buffer precision (24-bit preferred, 16-bit fallback). */
    public int depthBits() { return depthBits; }

    /** Wraps an Android Surface in an EGL window surface. */
    public EGLSurface createWindowSurface(Surface surface) {
        requireReady();
        int[] attribs = { EGL14.EGL_NONE };
        EGLSurface result = EGL14.eglCreateWindowSurface(display, config, surface, attribs, 0);
        if (result == null || result == EGL14.EGL_NO_SURFACE) throw fail("eglCreateWindowSurface");
        return result;
    }

    /** Makes the context current on the calling (render) thread. */
    public boolean makeCurrent(EGLSurface surface) {
        requireReady();
        return EGL14.eglMakeCurrent(display, surface, surface, context);
    }

    /** Presents the rendered frame. */
    public boolean swapBuffers(EGLSurface surface) {
        requireReady();
        return EGL14.eglSwapBuffers(display, surface);
    }

    /** Releases one window surface and clears the current binding. */
    public void destroySurface(EGLSurface surface) {
        if (display == EGL14.EGL_NO_DISPLAY || surface == null || surface == EGL14.EGL_NO_SURFACE) return;
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        EGL14.eglDestroySurface(display, surface);
    }

    @Override
    public void close() {
        if (display == EGL14.EGL_NO_DISPLAY) return;
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (context != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglDestroyContext(display, context);
            context = EGL14.EGL_NO_CONTEXT;
        }
        EGL14.eglTerminate(display);
        display = EGL14.EGL_NO_DISPLAY;
        config = null;
        clientApiMask = 0;
        depthBits = 0;
    }

    private void requireReady() {
        if (display == EGL14.EGL_NO_DISPLAY || context == EGL14.EGL_NO_CONTEXT) {
            throw new IllegalStateException("EglCore nao foi inicializado; chame create() antes.");
        }
    }

    private IllegalStateException fail(String operation) {
        int error = EGL14.eglGetError();
        return new IllegalStateException(operation + " falhou com erro EGL 0x" + Integer.toHexString(error));
    }
}
