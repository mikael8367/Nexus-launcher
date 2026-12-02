package br.com.nexuslauncher.graphics;

import android.view.KeyEvent;
import android.view.View;

/**
 * Owns the Android input adapter and its thread-safe queue for one game session.
 * Attach it to the actual game surface when that surface is created. The render
 * loop should call drainTo() and translate each event into LWJGL/GLFW input.
 */
public final class GameInputController {
    private final GameInputQueue queue;
    private final AndroidGameInputBridge bridge;

    public GameInputController() {
        this(new GameInputQueue());
    }

    public GameInputController(GameInputQueue queue) {
        if (queue == null) throw new IllegalArgumentException("input queue is required");
        this.queue = queue;
        this.bridge = new AndroidGameInputBridge(queue);
    }

    public void attach(View gameView) { bridge.attach(gameView); }

    /** Forward this from a host dispatchKeyEvent override if the View key listener misses a pad. */
    public boolean onGamepadKey(int deviceId, int keyCode, KeyEvent event) {
        return bridge.onGamepadKey(deviceId, keyCode, event);
    }

    /** Call when the game surface loses focus or the game session ends. */
    public void reset() { bridge.reset(); }

    /** Call on the game/render thread to process a bounded batch of pending input. */
    public int drainTo(GameInputQueue.EventConsumer consumer, int maxEvents) {
        return queue.drainTo(consumer, maxEvents);
    }

    public long getDroppedEventCount() { return queue.getDroppedEventCount(); }
    public long getInvalidEventCount() { return queue.getInvalidEventCount(); }
    public int pendingEventCount() { return queue.size(); }
}
