package br.com.nexuslauncher.graphics;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Android View adapter for touch, mouse, hardware keyboard and gamepad input.
 * The supplied sink must enqueue events; the game/render thread consumes them
 * and translates them into the active LWJGL/GLFW input implementation.
 */
public final class AndroidGameInputBridge implements View.OnTouchListener,
        View.OnKeyListener, View.OnGenericMotionListener, View.OnFocusChangeListener {
    private static final int MOUSE_LEFT = 0;
    private static final int MOUSE_RIGHT = 1;
    private static final int MOUSE_MIDDLE = 2;

    private final GameInputSink sink;
    private final TouchPointerTracker pointerTracker = new TouchPointerTracker();
    private final Set<Integer> pressedMouseButtons = new HashSet<Integer>();
    private final Set<Integer> pressedKeys = new HashSet<Integer>();
    private final Set<Long> pressedGamepadButtons = new HashSet<Long>();
    private final Map<Long, AxisIdentity> activeAxes = new HashMap<Long, AxisIdentity>();
    private boolean mousePositionKnown;
    private float lastMouseX;
    private float lastMouseY;

    public AndroidGameInputBridge(GameInputSink sink) {
        if (sink == null) throw new IllegalArgumentException("input sink is required");
        this.sink = sink;
    }

    /** Attach to the dedicated game surface/view and request hardware-key focus. */
    public void attach(View view) {
        if (view == null) throw new IllegalArgumentException("game view is required");
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setOnTouchListener(this);
        view.setOnKeyListener(this);
        view.setOnGenericMotionListener(this);
        view.setOnFocusChangeListener(this);
        view.requestFocus();
    }

    /** Release held input when the game view loses focus or its session stops. */
    public synchronized void reset() {
        pointerTracker.cancel();
        mousePositionKnown = false;
        for (Integer button : pressedMouseButtons) sink.onMouseButton(button, false);
        pressedMouseButtons.clear();
        for (Integer key : pressedKeys) sink.onKey(key, 0, 0, false, 0);
        pressedKeys.clear();
        for (Long encoded : pressedGamepadButtons) {
            sink.onGamepadButton((int) (encoded >> 32), (int) (long) encoded, false);
        }
        pressedGamepadButtons.clear();
        for (AxisIdentity axis : activeAxes.values()) {
            sink.onJoystickAxis(axis.deviceId, axis.axis, 0f);
        }
        activeAxes.clear();
    }

    @Override public void synchronized void onFocusChange(View view, boolean hasFocus) {
        if (!hasFocus) reset();
    }

    @Override public boolean synchronized boolean onTouch(View view, MotionEvent event) {
        final int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pointerTracker.cancel();
            emitMouseButton(MOUSE_LEFT, true);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            emitMouseButton(MOUSE_LEFT, false);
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

    @Override public boolean synchronized boolean onKey(View view, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN && event.getAction() != KeyEvent.ACTION_UP) {
            return false;
        }
        if (isVolumeOrPowerKey(keyCode)) return false;
        boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN;
        if (KeyEvent.isGamepadButton(keyCode)) {
            emitGamepadButton(event.getDeviceId(), keyCode, pressed);
            return true;
        }
        // Android's system Back key is the Minecraft Escape key while the game
        // view owns focus, allowing the pause menu to work on touch devices.
        int gameKeyCode = keyCode == KeyEvent.KEYCODE_BACK ? KeyEvent.KEYCODE_ESCAPE : keyCode;
        int unicode = event.getUnicodeChar(event.getMetaState());
        if (pressed) pressedKeys.add(gameKeyCode);
        else pressedKeys.remove(gameKeyCode);
        sink.onKey(gameKeyCode, unicode, event.getMetaState(), pressed, event.getRepeatCount());
        return true;
    }

    @Override public boolean synchronized boolean onGenericMotion(View view, MotionEvent event) {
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
                    emitMouseButton(button, event.getAction() == MotionEvent.ACTION_BUTTON_PRESS);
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
            emitAxis(event, device, MotionEvent.AXIS_X);
            emitAxis(event, device, MotionEvent.AXIS_Y);
            emitAxis(event, device, MotionEvent.AXIS_Z);
            emitAxis(event, device, MotionEvent.AXIS_RX);
            emitAxis(event, device, MotionEvent.AXIS_RY);
            emitAxis(event, device, MotionEvent.AXIS_RZ);
            emitAxis(event, device, MotionEvent.AXIS_HAT_X);
            emitAxis(event, device, MotionEvent.AXIS_HAT_Y);
            emitAxis(event, device, MotionEvent.AXIS_LTRIGGER);
            emitAxis(event, device, MotionEvent.AXIS_RTRIGGER);
            return true;
        }
        return false;
    }

    /** Explicit route for a host that dispatches gamepad keys outside View.OnKeyListener. */
    public synchronized boolean onGamepadKey(int deviceId, int keyCode, KeyEvent event) {
        if (event == null || (event.getAction() != KeyEvent.ACTION_DOWN
                && event.getAction() != KeyEvent.ACTION_UP) || !KeyEvent.isGamepadButton(keyCode)) {
            return false;
        }
        emitGamepadButton(deviceId, keyCode, event.getAction() == KeyEvent.ACTION_DOWN);
        return true;
    }

    private void emitMouseButton(int button, boolean pressed) {
        if (pressed) pressedMouseButtons.add(button);
        else pressedMouseButtons.remove(button);
        sink.onMouseButton(button, pressed);
    }

    private void emitGamepadButton(int deviceId, int keyCode, boolean pressed) {
        long encoded = (((long) deviceId) << 32) | (keyCode & 0xffffffffL);
        if (pressed) pressedGamepadButtons.add(encoded);
        else pressedGamepadButtons.remove(encoded);
        sink.onGamepadButton(deviceId, keyCode, pressed);
    }

    private void emitAxis(MotionEvent event, InputDevice device, int axis) {
        float value = event.getAxisValue(axis);
        if (Float.isNaN(value) || Float.isInfinite(value)) return;
        InputDevice.MotionRange range = device.getMotionRange(axis, event.getSource());
        float flat = range == null ? 0f : Math.max(0f, Math.min(0.95f, range.getFlat()));
        float magnitude = Math.abs(value);
        if (magnitude <= flat) value = 0f;
        else value = Math.signum(value) * ((magnitude - flat) / (1f - flat));
        int deviceId = device.getId();
        long key = (((long) deviceId) << 32) | (axis & 0xffffffffL);
        activeAxes.put(key, new AxisIdentity(deviceId, axis));
        sink.onJoystickAxis(deviceId, axis, clamp(value));
    }

    private static boolean isVolumeOrPowerKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_POWER;
    }

    private static int mapMouseButton(int androidButton) {
        if (androidButton == MotionEvent.BUTTON_PRIMARY) return MOUSE_LEFT;
        if (androidButton == MotionEvent.BUTTON_SECONDARY) return MOUSE_RIGHT;
        if (androidButton == MotionEvent.BUTTON_TERTIARY) return MOUSE_MIDDLE;
        return -1;
    }

    private static float clamp(float value) {
        return Math.max(-1f, Math.min(1f, value));
    }

    private static final class AxisIdentity {
        final int deviceId;
        final int axis;
        AxisIdentity(int deviceId, int axis) { this.deviceId = deviceId; this.axis = axis; }
    }
}
