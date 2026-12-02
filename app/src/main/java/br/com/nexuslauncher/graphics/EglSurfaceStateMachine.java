package br.com.nexuslauncher.graphics;

/**
 * Host-testable state machine for the future game render surface lifecycle.
 *
 * <p>Pure Java on purpose: the Android shell ({@code GameWindowSurface}) validates
 * every transition through this class so lifecycle bugs surface as explicit
 * failures instead of silent EGL misuse. It imports no Android classes and is
 * covered by {@code EglSurfaceStateMachineSelfTest} on the host JDK.
 *
 * <p>Current status: diagnostic foundation only. Nothing renders Minecraft;
 * there is no JVM, LWJGL, or game window integration yet.
 */
public final class EglSurfaceStateMachine {

    /** Lifecycle states of the render surface. */
    public enum State {
        IDLE, SURFACE_AVAILABLE, EGL_READY, RENDERING, PAUSED, RELEASED
    }

    private State state = State.IDLE;

    /** Current state; thread-safe because every mutation is synchronized. */
    public synchronized State state() {
        return state;
    }

    /** Android surface became available. Valid from IDLE or PAUSED. */
    public synchronized State surfaceCreated() {
        return to(State.SURFACE_AVAILABLE, from(State.IDLE, State.PAUSED));
    }

    /** Android surface was taken away. Valid from any live state. */
    public synchronized State surfaceDestroyed() {
        return to(State.IDLE, from(State.SURFACE_AVAILABLE, State.EGL_READY, State.RENDERING, State.PAUSED));
    }

    /** EGL display, config and context are ready. Valid from SURFACE_AVAILABLE. */
    public synchronized State eglReady() {
        return to(State.EGL_READY, from(State.SURFACE_AVAILABLE));
    }

    /** Context is current and the first frame was submitted. Valid from EGL_READY or PAUSED. */
    public synchronized State startRendering() {
        return to(State.RENDERING, from(State.EGL_READY, State.PAUSED));
    }

    /** App paused; context stays owned by the render thread. Valid from RENDERING. */
    public synchronized State pause() {
        return to(State.PAUSED, from(State.RENDERING));
    }

    /** Final teardown. Idempotent from RELEASED. */
    public synchronized State release() {
        if (state == State.RELEASED) return state;
        return to(State.RELEASED, from(State.IDLE, State.SURFACE_AVAILABLE, State.EGL_READY, State.RENDERING, State.PAUSED));
    }

    private State to(State target, State[] allowed) {
        for (State candidate : allowed) {
            if (state == candidate) {
                state = target;
                return state;
            }
        }
        throw new IllegalStateException(
                "Transicao de estado grafica invalida: " + state + " -> " + target);
    }

    private static State[] from(State... allowed) {
        return allowed;
    }
}
