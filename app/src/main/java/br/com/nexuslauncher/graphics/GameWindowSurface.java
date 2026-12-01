package br.com.nexuslauncher.graphics;

import android.content.Context;
import android.graphics.PixelFormat;
import android.opengl.EGL14;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;

/**
 * Window surface host for the future game view.
 *
 * <p>Creates a dedicated render thread that owns the EGL context, drives one
 * diagnostic clear frame, and validates its entire lifecycle through
 * {@link EglSurfaceStateMachine}, plus a device report through
 * {@link GraphicsPreflight} and a symbol probe of the packaged GL4ES.
 *
 * <p>Status: diagnostic foundation. It proves on a real device that display +
 * config + context + window surface + swap work together. It does not render
 * Minecraft and is not yet wired into {@code LauncherActivity} or a JVM loop.
 */
public final class GameWindowSurface extends SurfaceView implements SurfaceHolder.Callback {

    /** Receives human-readable status; always invoked on the main thread. */
    public interface Listener {
        void onGraphicsStatus(String message);
    }

    private final EglSurfaceStateMachine states = new EglSurfaceStateMachine();
    private final HandlerThread renderThread;
    private final Handler renderHandler;
    private final Listener listener;
    private final GameInputController inputController;

    private EglCore core;
    private EGLSurface surface;
    private volatile int surfaceWidth;
    private volatile int surfaceHeight;
    private volatile boolean released;

    private volatile float clearRed = 0.05f;
    private volatile float clearGreen = 0.07f;
    private volatile float clearBlue = 0.10f;

    public GameWindowSurface(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        this.inputController = new GameInputController();
        this.inputController.attach(this);
        renderThread = new HandlerThread("nexus-gl-render");
        renderThread.start();
        renderHandler = new Handler(renderThread.getLooper());
        getHolder().setFormat(PixelFormat.RGBA_8888);
        getHolder().addCallback(this);
    }

    /**
     * Drain normalized Android input on the Minecraft/LWJGL game thread.
     * The caller must translate each event into the active LWJGL input backend;
     * this surface intentionally does not fake GLFW callbacks.
     */
    public int drainGameInput(GameInputQueue.EventConsumer consumer, int maxEvents) {
        return inputController.drainTo(consumer, maxEvents);
    }

    /** Forward gamepad keys from a host Activity dispatchKeyEvent override. */
    public boolean onGamepadKey(int deviceId, int keyCode, android.view.KeyEvent event) {
        return inputController.onGamepadKey(deviceId, keyCode, event);
    }

    /** Release held keys/buttons/axes before a game session or surface is destroyed. */
    public void resetGameInput() {
        inputController.reset();
    }

    /** Updates the diagnostic clear color; safe from any thread. */
    public void setDiagnosticClearColor(float red, float green, float blue) {
        clearRed = red;
        clearGreen = green;
        clearBlue = blue;
        if (states.state() == EglSurfaceStateMachine.State.RENDERING) {
            renderHandler.post(new Runnable() { @Override public void run() { renderDiagnosticFrame(); } });
        }
    }

    @Override
    protected void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus && !released) requestFocus();
        else if (!hasWindowFocus) inputController.reset();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (released || states.state() == EglSurfaceStateMachine.State.RELEASED
                || states.state() == EglSurfaceStateMachine.State.SURFACE_AVAILABLE) return;
        requestFocus();
        states.surfaceCreated();
        renderHandler.post(new Runnable() { @Override public void run() { prepareEgl(); } });
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        surfaceWidth = Math.max(0, width);
        surfaceHeight = Math.max(0, height);
        if (states.state() == EglSurfaceStateMachine.State.RENDERING) {
            renderHandler.post(new Runnable() { @Override public void run() { renderDiagnosticFrame(); } });
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        inputController.reset();
        // EGL teardown must finish before Android invalidates this Surface.
        runOnRenderThreadAndWait(new Runnable() {
            @Override public void run() { teardownEgl(); }
        });
        EglSurfaceStateMachine.State current = states.state();
        if (current != EglSurfaceStateMachine.State.IDLE
                && current != EglSurfaceStateMachine.State.RELEASED) {
            states.surfaceDestroyed();
        }
    }

    /** Permanent teardown; safe to call repeatedly and from the render thread. */
    public void release() {
        synchronized (this) {
            if (released) return;
            released = true;
        }
        inputController.reset();
        runOnRenderThreadAndWait(new Runnable() {
            @Override public void run() { teardownEgl(); }
        });
        if (states.state() != EglSurfaceStateMachine.State.RELEASED) states.release();
        renderThread.quitSafely();
    }

    /**
     * Runs EGL work on its owner thread and waits for completion. Waiting is
     * uninterruptible because returning early could let Android invalidate a
     * Surface while EGL is still using it; the interrupt flag is restored.
     */
    private void runOnRenderThreadAndWait(final Runnable task) {
        if (Looper.myLooper() == renderThread.getLooper()) {
            task.run();
            return;
        }
        final CountDownLatch done = new CountDownLatch(1);
        boolean posted = renderHandler.post(new Runnable() {
            @Override public void run() {
                try { task.run(); }
                finally { done.countDown(); }
            }
        });
        if (!posted) return;
        boolean interrupted = false;
        while (true) {
            try { done.await(); break; }
            catch (InterruptedException ignored) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
    private void prepareEgl() {
        try {
            core = new EglCore();
            core.create();
            states.eglReady();
            surface = core.createWindowSurface(getHolder().getSurface());
            if (!core.makeCurrent(surface)) {
                throw new IllegalStateException("eglMakeCurrent falhou no contexto de diagnostico.");
            }
            states.startRendering();
            renderDiagnosticFrame();
            reportProbe();
            report(preflightSummary());
        } catch (RuntimeException error) {
            report("Falha na preparacao grafica: " + error.getMessage());
            teardownEgl();
            EglSurfaceStateMachine.State failedState = states.state();
            if (failedState != EglSurfaceStateMachine.State.IDLE
                    && failedState != EglSurfaceStateMachine.State.RELEASED) {
                states.surfaceDestroyed();
            }
        }
    }

    private void reportProbe() {
        try {
            File packaged = new File(getContext().getApplicationInfo().nativeLibraryDir,
                    Gl4esProbeBridge.LIBRARY_NAME);
            Gl4esProbeBridge.ProbeResult gl4es = Gl4esProbeBridge.probe(packaged);
            report(gl4es.allRequiredSymbolsPresent
                    ? "GL4ES: carregada; todos os simbolos obrigatorios exportados."
                    : "GL4ES: carregada; simbolos ausentes: " + gl4es.missingSymbols());
        } catch (IOException probeFailure) {
            report("GL4ES: probe indisponivel: " + probeFailure.getMessage());
        } catch (RuntimeException nativeFailure) {
            report("GL4ES: probe indisponivel: " + nativeFailure.getMessage());
        }
    }

    private String preflightSummary() {
        int mask = core != null ? core.clientApiMask() : 0;
        GraphicsPreflight.DeviceReport report = new GraphicsPreflight.DeviceReport(
                isArm64Process(),
                isGl4esPackaged(),
                mask,
                (mask & GraphicsPreflight.EGL_API_ES2) != 0,
                surface != null && surface != EGL14.EGL_NO_SURFACE);
        return GraphicsPreflight.describe(report);
    }

    private void renderDiagnosticFrame() {
        if (states.state() != EglSurfaceStateMachine.State.RENDERING) return;
        int width = surfaceWidth;
        int height = surfaceHeight;
        if (width > 0 && height > 0) GLES20.glViewport(0, 0, width, height);
        GLES20.glClearColor(clearRed, clearGreen, clearBlue, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (!core.swapBuffers(surface)) {
            report("eglSwapBuffers falhou: 0x" + Integer.toHexString(EGL14.eglGetError()));
        }
    }

    private void teardownEgl() {
        if (core == null) return;
        if (surface != null) core.destroySurface(surface);
        surface = null;
        core.close();
        core = null;
    }

    private static boolean isArm64Process() {
        String arch = System.getProperty("os.arch", "");
        return arch.contains("aarch64") || arch.contains("arm64");
    }

    private boolean isGl4esPackaged() {
        try {
            File nativeDir = new File(getContext().getApplicationInfo().nativeLibraryDir);
            return new File(nativeDir, Gl4esProbeBridge.LIBRARY_NAME).isFile();
        } catch (RuntimeException missingContext) {
            return false;
        }
    }

    private void report(final String message) {
        if (listener == null) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() { listener.onGraphicsStatus(message); }
        });
    }
}
