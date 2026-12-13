package br.com.nexuslauncher.graphics;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.system.ErrnoException;
import android.system.Os;
import android.view.MotionEvent;
import android.view.Surface;

import git.artdeell.dnbootstrap.glfw.GLFW;
import git.artdeell.dnbootstrap.glfw.GLFWClipboard;
import git.artdeell.dnbootstrap.glfw.MouseCodes;
import git.artdeell.dnbootstrap.glfw.GamepadEnableHandler;
import git.artdeell.dnbootstrap.glfw.GrabListener;
import git.artdeell.mojoexec.MojoExec;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Initializes the pinned MojoLauncher Android GLFW backend inside the isolated JLI process.
 *
 * <p>GLFW owns EGL and creates its context on the Minecraft/LWJGL render thread. This class
 * only prepares GL4ES and hands the Android Surface to the native GLFW platform backend; it
 * deliberately does not create a second EGL context with EglCore.
 */
public final class AndroidGlfwRuntime {
    public static final String GL4ES_LIBRARY = "libgl4es_114.so";

    private static final AtomicBoolean PREPARED = new AtomicBoolean(false);
    private static final AtomicBoolean GLFW_INITIALIZED = new AtomicBoolean(false);
    private static volatile String clipboardText = "";
    // Accessed only from synchronized touch/surface lifecycle methods.
    private static boolean touchButtonDown;

    private AndroidGlfwRuntime() { }

    /** Prepares with the default (auto -> Holy GL4ES) renderer. */
    public static void prepare(Context context, Surface surface, int width, int height) throws IOException {
        prepare(context, surface, width, height, RendererBackend.AUTO);
    }

    /**
     * Configures the selected renderer's EGL provider, installs all JNI callbacks, and
     * transfers a valid Surface to GLFW. Must be called in the :jli_runtime process
     * before JLI_Launch. Fails closed when the selected renderer is not packaged.
     */
    public static void prepare(Context context, Surface surface, int width, int height,
            String rendererId) throws IOException {
        if (context == null || surface == null || !surface.isValid()) {
            throw new IOException("A superfície Android do jogo não está válida.");
        }
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
            throw new IOException("A dimensão da superfície Android é inválida.");
        }
        if (!PREPARED.compareAndSet(false, true)) {
            throw new IOException("O backend GLFW Android já foi inicializado neste processo.");
        }
        // GLFW's real glfwInit() is called later by Minecraft/LWJGL inside JLI.
        // Reset this diagnostic for every preparation attempt; do not use it as
        // a pre-JLI readiness condition.
        GLFW_INITIALIZED.set(false);

        boolean success = false;
        boolean surfaceAttached = false;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            File nativeDir = new File(app.getApplicationInfo().nativeLibraryDir).getCanonicalFile();
            RendererBackend.Plan plan = RendererBackend.resolve(rendererId, nativeDir);
            if (plan.isBlocked()) {
                throw new IOException(plan.blockedReason);
            }

            // MojoExec is the pinned Android loader bridge required by Mojo's GLFW platform.
            System.loadLibrary("mojoexec");
            MojoExec.setNativeLibraryDir(nativeDir.getAbsolutePath());

            // Zink additionally needs its glX shim loaded so LWJGL's GL entry-point
            // lookup resolves through Mesa/Zink instead of the system GL.
            if (plan.glShimLibrary != null) {
                String stem = plan.glShimLibrary;
                if (stem.startsWith("lib")) stem = stem.substring(3);
                if (stem.endsWith(".so")) stem = stem.substring(0, stem.length() - 3);
                System.loadLibrary(stem);
            }

            for (java.util.Map.Entry<String, String> env : plan.environment.entrySet()) {
                try {
                    Os.setenv(env.getKey(), env.getValue(), true);
                } catch (ErrnoException failure) {
                    throw new IOException("Não foi possível configurar o ambiente do renderizador "
                            + RendererBackend.label(plan.effectiveId) + ".", failure);
                }
            }

            // The selected renderer provides the EGL implementation GLFW creates
            // its context through (GL4ES, MobileGlues or Mesa/Zink).
            File eglProvider = new File(nativeDir, plan.eglProviderLibrary).getCanonicalFile();
            if (!MojoExec.prepareEgl(eglProvider.getAbsolutePath(), false,
                    plan.useGles, plan.glesMajor)) {
                throw new IOException("MojoExec não conseguiu preparar o EGL via "
                        + RendererBackend.label(plan.effectiveId) + ".");
            }
            MojoExec.setDisplayParams(width, height, 60.0f);

            installCallbacks();
            touchButtonDown = false;
            // GLFW's JNI library is loaded by the bridge class, but native initialization is
            // deliberately deferred until every callback above is non-null.
            GLFW.initialize();
            // The native backend acquires an ANativeWindow reference from this Surface. It later
            // creates the EGLSurface from the GLFW render thread; no EGL context is shared with ART.
            GLFW.nativeSurfaceCreated(surface);
            surfaceAttached = true;
            GLFW.nativeSurfaceUpdated();
            success = true;
        } catch (IOException error) {
            throw error;
        } catch (Throwable error) {
            throw new IOException("Falha ao preparar o backend GLFW/renderizador Android.", error);
        } finally {
            if (!success) {
                // If attachment succeeded but a later JNI call failed, release the
                // ANativeWindow reference rather than leaving a stale native surface.
                if (surfaceAttached) {
                    try { GLFW.nativeSurfaceDestroyed(); }
                    catch (Throwable ignored) { }
                }
                PREPARED.set(false);
            }
        }
    }

    /** Notify GLFW that Android changed the underlying surface dimensions. */
    public static void surfaceUpdated(Surface surface) throws IOException {
        if (!PREPARED.get() || surface == null || !surface.isValid()) {
            throw new IOException("Não é possível atualizar uma superfície GLFW indisponível.");
        }
        GLFW.nativeSurfaceUpdated();
    }

    /** Updates the native buffer size after the Android SurfaceHolder changes resolution. */
    public static synchronized void surfaceUpdated(Surface surface, int width, int height)
            throws IOException {
        if (!PREPARED.get() || surface == null || !surface.isValid()) {
            throw new IOException("A superfície GLFW não está disponível.");
        }
        surfaceUpdated(width, height);
    }

    /** Updates GLFW after the shared Android Surface buffer size changes. */
    public static synchronized void surfaceUpdated(int width, int height) throws IOException {
        if (!PREPARED.get() || width < 1 || height < 1
                || width > 16384 || height > 16384) {
            throw new IOException("A atualização de resolução GLFW é inválida.");
        }
        MojoExec.setDisplayParams(width, height, 60.0f);
        GLFW.nativeSurfaceUpdated();
    }

    /** Sends a raw Android key transition through the pinned GLFW JNI bridge. */
    public static synchronized boolean sendKey(int androidKeyCode, int state,
            int modifiers, int unicodeChar) {
        if (!PREPARED.get() || androidKeyCode <= 0 || androidKeyCode > 400
                || (state != 0 && state != 1)) return false;
        char codepoint = unicodeChar <= 0 || unicodeChar > Character.MAX_VALUE
                ? (char) 0 : (char) unicodeChar;
        return GLFW.sendRawKeyEvent(androidKeyCode, state, modifiers, codepoint);
    }

    /**
     * Must be called only after the game render thread has stopped using the EGLSurface.
     * The GLFW backend synchronizes native window release with its EGL owner.
     */
    public static synchronized void sendTouch(int action, float x, float y) {
        if (!PREPARED.get() || Float.isNaN(x) || Float.isInfinite(x)
                || Float.isNaN(y) || Float.isInfinite(y)
                || x < 0f || y < 0f || x > 16384f || y > 16384f) return;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                // Recover from a lost/cancelled release before beginning a new gesture.
                releaseTouchButton();
                GLFW.sendMousePosition0(x, y);
                GLFW.sendMouseEvent(MouseCodes.GLFW_MOUSE_BUTTON_LEFT, 1, 0);
                touchButtonDown = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (touchButtonDown) GLFW.sendMousePosition0(x, y);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (touchButtonDown) {
                    GLFW.sendMousePosition0(x, y);
                    releaseTouchButton();
                }
                break;
            default:
                // Secondary pointers and non-touch actions are intentionally not mapped yet.
                break;
        }
    }

    public static synchronized void surfaceDestroyed() {
        if (!PREPARED.get()) return;
        releaseTouchButton();
        if (!PREPARED.compareAndSet(true, false)) return;
        try {
            GLFW.nativeSurfaceDestroyed();
        } finally {
            GLFW_INITIALIZED.set(false);
        }
    }

    private static void releaseTouchButton() {
        if (!touchButtonDown) return;
        GLFW.sendMouseEvent(MouseCodes.GLFW_MOUSE_BUTTON_LEFT, 0, 0);
        touchButtonDown = false;
    }

    public static boolean isPrepared() { return PREPARED.get(); }
    public static boolean isGlfwInitialized() { return GLFW_INITIALIZED.get(); }

    private static void installCallbacks() {
        // The actual cursor/clipboard/gamepad UI bridge is supplied by the host Activity later.
        // Non-null callbacks prevent native GLFW callbacks from dereferencing uninitialized fields.
        GLFW.setInitCallback(new Runnable() {
            @Override public void run() {
                GLFW_INITIALIZED.set(true);
                System.out.println("[Nexus GLFW] glfwInit() foi chamado pelo Minecraft/LWJGL.");
            }
        });
        GLFW.setGrabListener(new GrabListener() {
            @Override public void onGrabState(boolean isGrabbing) { }
        });
        GLFW.setPositionCallback(new GLFW.PosCallback() {
            @Override public void receive(double x, double y) { }
        });
        GLFW.setCursorCallback(new GLFW.CursorCallback() {
            @Override public void onCursorUse(git.artdeell.dnbootstrap.glfw.GLFWCursor cursor) { }
        });
        GLFW.setGamepadEnableHandler(new GamepadEnableHandler() {
            @Override public void onEnableGamepad() { }
        });
        GLFW.setClipboardImpl(new GLFWClipboard() {
            @Override public String getClipboardString() { return clipboardText; }
            @Override public void setClipboardString(String value) {
                clipboardText = value == null ? "" : value;
            }
        });
    }
}
