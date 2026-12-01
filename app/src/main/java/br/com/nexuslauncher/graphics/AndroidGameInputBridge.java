package br.com.nexuslauncher.graphics;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * Android View adapter for mouse-like touch, keyboard, mouse wheel and gamepad
 * input. It is deliberately independent from the renderer: the renderer/JNI
 * layer supplies a GameInputSink when its game surface is ready.
 */
public final class AndroidGameInputBridge implements View.OnTouchListener,
        View.OnKeyListener, View.OnGenericMotionListener {
    private static final int MOUSE_LEFT = 0;
    private static final int MOUSE_RIGHT = 1;
    private static final int MOUSE_MIDDLE = 2;

    private final GameInputSink sink;
    private final TouchPointerTracker pointerTracker = new TouchPointerTracker();
    private boolean touchPressed;\n    private boolean mousePositionKnown;\n    private float lastMouseX;\n    private float lastMouseY;

    public AndroidGameInputBridge(GameInputSink sink) {
        if (sink == null) throw new IllegalArgumentException("input sink is required");
        this.sink = sink;
    }

    /** Attach listeners and request focus so hardware keyboard events can arrive. */
    public void attach(View view) {
        if (view == null) throw new IllegalArgumentException("game view is required");
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setOnTouchListener(this);
        view.setOnKeyListener(this);
        view.setOnGenericMotionListener(this);
        view.requestFocus();
    }

    /** Reset pointer/button state when the game surface loses focus. */
    public void reset() {
        pointerTracker.cancel();
        mousePositionKnown = false;
        if (touchPressed) {
            touchPressed = false;
            sink.onMouseButton(MOUSE_LEFT, false);
        }
    }

    @Override public boolean onTouch(View view, MotionEvent event) {
        final int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pointerTracker.cancel();
            touchPressed = true;
            sink.onMouseButton(MOUSE_LEFT, true);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (touchPressed) sink.onMouseButton(MOUSE_LEFT, false);
            touchPressed = false;
            pointerTracker.cancel();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_POINTER_DOWN
                || action == MotionEvent.ACTION_POINTER_UP) {
            int count = event.getPointerCount();
            int[] ids = new int[count];
            float[] xs = new float[count];
            float[] ys = new float[count];
            for (int i = 0; i < count; i++) {
                ids[i] = event.getPointerId(i);
                xs[i] = event.getX(i);
                ys[i] = event.getY(i);
            }
            pointerTracker.update(ids, xs, ys);
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = pointerTracker.getDeltaX();
                float dy = pointerTracker.getDeltaY();
                if (dx != 0f || dy != 0f) sink.onPointerMove(dx, dy);
            }
            return true;
        }
        return action == MotionEvent.ACTION_OUTSIDE;
    }

    @Override public boolean onKey(View view, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN && event.getAction() != KeyEvent.ACTION_UP) {
            return false;
        }
        if (isSystemKey(keyCode)) return false;
        if (isGamepadKey(keyCode)) {
            sink.onGamepadButton(event.getDeviceId(), keyCode,
                    event.getAction() == KeyEvent.ACTION_DOWN);
            return true;
        }
        int unicode = event.getUnicodeChar(event.getMetaState());
        sink.onKey(keyCode, unicode, event.getMetaState(),
                event.getAction() == KeyEvent.ACTION_DOWN, event.getRepeatCount());
        return true;
    }

    @Override public boolean onGenericMotion(View view, MotionEvent event) {
        int source = event.getSource();
        if ((source & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            if (event.getAction() == MotionEvent.ACTION_HOVER_MOVE
                    || event.getAction() == MotionEvent.ACTION_MOVE) {
                float x = event.getX();
                float y = event.getY();
                if (mousePositionKnown) sink.onPointerMove(x - lastMouseX, y - lastMouseY);
                lastMouseX = x;
                lastMouseY = y;
                mousePositionKnown = true;
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_BUTTON_PRESS
                    || event.getAction() == MotionEvent.ACTION_BUTTON_RELEASE) {
                int button = mapMouseButton(event.getActionButton());
                if (button >= 0) {
                    sink.onMouseButton(button, event.getAction() == MotionEvent.ACTION_BUTTON_PRESS);
                    return true;
                }
            }
            if (event.getAction() == MotionEvent.ACTION_SCROLL) {
                sink.onScroll(event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                        event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                return true;
            }
            return false;
        }
        if ((source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && event.getAction() == MotionEvent.ACTION_MOVE) {
            InputDevice device = event.getDevice();
            if (device == null) return false;
            emitAxis(event, device.getId(), MotionEvent.AXIS_X);
            emitAxis(event, device.getId(), MotionEvent.AXIS_Y);
            emitAxis(event, device.getId(), MotionEvent.AXIS_Z);
            emitAxis(event, device.getId(), MotionEvent.AXIS_RZ);
            emitAxis(event, device.getId(), MotionEvent.AXIS_HAT_X);
            emitAxis(event, device.getId(), MotionEvent.AXIS_HAT_Y);
            return true;
        }
        return false;
    }

    /** Gamepad buttons are delivered through the key listener. */
    public boolean onGamepadKey(int deviceId, int keyCode, KeyEvent event) {
        if (event == null || (event.getAction() != KeyEvent.ACTION_DOWN
                && event.getAction() != KeyEvent.ACTION_UP)) return false;
        if (!isGamepadKey(keyCode)) return false;
        sink.onGamepadButton(deviceId, keyCode, event.getAction() == KeyEvent.ACTION_DOWN);
        return true;
    }

    private void emitAxis(MotionEvent event, int deviceId, int axis) {
        float value = event.getAxisValue(axis);
        if (!Float.isNaN(value) && !Float.isInfinite(value)) {
            sink.onJoystickAxis(deviceId, axis, clamp(value));
        }
    }

    private static float clamp(float value) {
        return Math.max(-1f, Math.min(1f, value));
    }

    private static boolean isSystemKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_POWER;
    }

    private static int mapMouseButton(int androidButton) {
        if (androidButton == MotionEvent.BUTTON_PRIMARY) return MOUSE_LEFT;
        if (androidButton == MotionEvent.BUTTON_SECONDARY) return MOUSE_RIGHT;
        if (androidButton == MotionEvent.BUTTON_TERTIARY) return MOUSE_MIDDLE;
        return -1;
    }

    private static boolean isGamepadKey(int keyCode) {
        return KeyEvent.isGamepadButton(keyCode);
    }
}
