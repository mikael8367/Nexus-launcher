package br.com.nexuslauncher.graphics;

/** Host checks for the render surface lifecycle rules. */
public final class EglSurfaceStateMachineSelfTest {
    private EglSurfaceStateMachineSelfTest() { }

    public static void main(String[] args) {
        startsIdle();
        happyPathReturnsToIdle();
        pauseAndResume();
        doubleSurfaceCreatedIsInvalid();
        destroyFromIdleIsInvalid();
        readyBeforeSurfaceIsInvalid();
        renderBeforeReadyIsInvalid();
        pauseBeforeRenderingIsInvalid();
        releaseIsIdempotent();
        System.out.println("EglSurfaceStateMachineSelfTest: OK");
    }

    private static void startsIdle() {
        check(new EglSurfaceStateMachine().state() == EglSurfaceStateMachine.State.IDLE, "initial idle");
    }

    private static void happyPathReturnsToIdle() {
        EglSurfaceStateMachine machine = new EglSurfaceStateMachine();
        machine.surfaceCreated();
        machine.eglReady();
        machine.startRendering();
        machine.surfaceDestroyed();
        check(machine.state() == EglSurfaceStateMachine.State.IDLE, "destroy returns to idle");
    }

    private static void pauseAndResume() {
        EglSurfaceStateMachine machine = new EglSurfaceStateMachine();
        machine.surfaceCreated();
        machine.eglReady();
        machine.startRendering();
        machine.pause();
        check(machine.state() == EglSurfaceStateMachine.State.PAUSED, "paused");
        machine.startRendering();
        check(machine.state() == EglSurfaceStateMachine.State.RENDERING, "resumed");
    }

    private static void doubleSurfaceCreatedIsInvalid() {
        expectInvalid(new Runnable() { @Override public void run() {
            EglSurfaceStateMachine machine = new EglSurfaceStateMachine();
            machine.surfaceCreated();
            machine.surfaceCreated();
        } }, "double surfaceCreated");
    }

    private static void destroyFromIdleIsInvalid() {
        expectInvalid(new Runnable() { @Override public void run() {
            new EglSurfaceStateMachine().surfaceDestroyed();
        } }, "surfaceDestroyed from IDLE");
    }

    private static void readyBeforeSurfaceIsInvalid() {
        expectInvalid(new Runnable() { @Override public void run() {
            new EglSurfaceStateMachine().eglReady();
        } }, "eglReady before surface");
    }

    private static void renderBeforeReadyIsInvalid() {
        expectInvalid(new Runnable() { @Override public void run() {
            EglSurfaceStateMachine machine = new EglSurfaceStateMachine();
            machine.surfaceCreated();
            machine.startRendering();
        } }, "startRendering before eglReady");
    }

    private static void pauseBeforeRenderingIsInvalid() {
        expectInvalid(new Runnable() { @Override public void run() {
            EglSurfaceStateMachine machine = new EglSurfaceStateMachine();
            machine.surfaceCreated();
            machine.pause();
        } }, "pause before rendering");
    }

    private static void releaseIsIdempotent() {
        EglSurfaceStateMachine machine = new EglSurfaceStateMachine();
        machine.surfaceCreated();
        machine.release();
        machine.release();
        check(machine.state() == EglSurfaceStateMachine.State.RELEASED, "release is idempotent");
    }

    private static void expectInvalid(Runnable action, String label) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Falhou: transicao deveria ser invalida: " + label);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
