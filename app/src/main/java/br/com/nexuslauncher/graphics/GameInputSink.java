package br.com.nexuslauncher.graphics;

/**
 * Receives normalized Android game-input events. Implementations should enqueue
 * events onto the game/render thread; callbacks arrive on Android's UI thread.
 */
public interface GameInputSink {
    void onPointerMove(float deltaX, float deltaY);
    void onMouseButton(int button, boolean pressed);
    void onScroll(float horizontal, float vertical);
    void onKey(int keyCode, int unicodeChar, int metaState, boolean pressed, int repeatCount);
    void onJoystickAxis(int deviceId, int axis, float value);
    void onGamepadButton(int deviceId, int keyCode, boolean pressed);
}
