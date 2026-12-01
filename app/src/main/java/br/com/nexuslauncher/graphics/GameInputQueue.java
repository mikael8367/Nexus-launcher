package br.com.nexuslauncher.graphics;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Thread-safe bounded handoff from Android UI callbacks to the game/render
 * thread. The render loop must poll and translate events into the active
 * LWJGL/GLFW input backend; this queue is not itself a GLFW implementation.
 */
public final class GameInputQueue implements GameInputSink {
    public static final int DEFAULT_CAPACITY = 4096;
    public static final int MAX_CAPACITY = 65536;

    public enum Type { POINTER_MOVE, MOUSE_BUTTON, SCROLL, KEY, JOYSTICK_AXIS, GAMEPAD_BUTTON }

    /** Immutable event payload. Unused fields are zero/false. */
    public static final class Event {
        public final Type type;
        public final int deviceId;
        public final int code;
        public final int unicodeChar;
        public final int metaState;
        public final boolean pressed;
        public final int repeatCount;
        public final float x;
        public final float y;

        private Event(Type type, int deviceId, int code, int unicodeChar, int metaState,
                boolean pressed, int repeatCount, float x, float y) {
            this.type = type;
            this.deviceId = deviceId;
            this.code = code;
            this.unicodeChar = unicodeChar;
            this.metaState = metaState;
            this.pressed = pressed;
            this.repeatCount = repeatCount;
            this.x = x;
            this.y = y;
        }
    }

    private final int capacity;
    private final ArrayDeque<Event> events;
    private long droppedEventCount;
    private long invalidEventCount;

    public GameInputQueue() { this(DEFAULT_CAPACITY); }

    public GameInputQueue(int capacity) {
        if (capacity < 8 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("capacity must be between 8 and " + MAX_CAPACITY);
        }
        this.capacity = capacity;
        this.events = new ArrayDeque<Event>(capacity);
    }

    @Override public synchronized void onPointerMove(float deltaX, float deltaY) {
        if (!finite(deltaX) || !finite(deltaY)) { invalidEventCount++; return; }
        enqueue(new Event(Type.POINTER_MOVE, 0, 0, 0, 0, false, 0, deltaX, deltaY));
    }

    @Override public synchronized void onMouseButton(int button, boolean pressed) {
        enqueue(new Event(Type.MOUSE_BUTTON, 0, button, 0, 0, pressed, 0, 0f, 0f));
    }

    @Override public synchronized void onScroll(float horizontal, float vertical) {
        if (!finite(horizontal) || !finite(vertical)) { invalidEventCount++; return; }
        enqueue(new Event(Type.SCROLL, 0, 0, 0, 0, false, 0, horizontal, vertical));
    }

    @Override public synchronized void onKey(int keyCode, int unicodeChar, int metaState,
            boolean pressed, int repeatCount) {
        enqueue(new Event(Type.KEY, 0, keyCode, unicodeChar, metaState, pressed,
                Math.max(0, repeatCount), 0f, 0f));
    }

    @Override public synchronized void onJoystickAxis(int deviceId, int axis, float value) {
        if (!finite(value)) { invalidEventCount++; return; }
        enqueue(new Event(Type.JOYSTICK_AXIS, deviceId, axis, 0, 0, false, 0,
                clamp(value), 0f));
    }

    @Override public synchronized void onGamepadButton(int deviceId, int keyCode, boolean pressed) {
        enqueue(new Event(Type.GAMEPAD_BUTTON, deviceId, keyCode, 0, 0, pressed, 0, 0f, 0f));
    }

    /** Returns the next event, or null when the queue is empty. */
    public synchronized Event poll() { return events.pollFirst(); }

    /** Delivers at most maxEvents to a consumer on the caller's thread. */
    public int drainTo(EventConsumer consumer, int maxEvents) {
        if (consumer == null) throw new IllegalArgumentException("consumer is required");
        if (maxEvents < 1) throw new IllegalArgumentException("maxEvents must be positive");
        int delivered = 0;
        while (delivered < maxEvents) {
            Event event = poll();
            if (event == null) break;
            consumer.onEvent(event);
            delivered++;
        }
        return delivered;
    }

    public interface EventConsumer { void onEvent(Event event); }

    public synchronized int size() { return events.size(); }
    public synchronized long getDroppedEventCount() { return droppedEventCount; }
    public synchronized long getInvalidEventCount() { return invalidEventCount; }

    /** Clears pending input when the game session is stopped or loses ownership. */
    public synchronized void clear() { events.clear(); }

    private void enqueue(Event next) {
        // Coalesce adjacent/nearby high-frequency events so slow frames do not
        // accumulate thousands of obsolete pointer/axis samples.
        if (next.type == Type.POINTER_MOVE || next.type == Type.SCROLL) {
            Event previous = events.peekLast();
            if (previous != null && sameCoalescingKey(previous, next)) {
                events.removeLast();
                events.addLast(merge(previous, next));
                return;
            }
        } else if (next.type == Type.JOYSTICK_AXIS) {
            // One Android joystick MotionEvent emits several axis samples in a
            // contiguous block. Replace the previous sample for this axis
            // within that block, but never move it across a key/button event.
            Iterator<Event> iterator = events.descendingIterator();
            while (iterator.hasNext()) {
                Event previous = iterator.next();
                if (previous.type != Type.JOYSTICK_AXIS) break;
                if (sameCoalescingKey(previous, next)) {
                    iterator.remove();
                    events.addLast(next);
                    return;
                }
            }
        }
        if (events.size() >= capacity) {
            boolean removed = false;
            Iterator<Event> iterator = events.iterator();
            while (iterator.hasNext()) {
                if (isCoalescible(iterator.next().type)) {
                    iterator.remove();
                    removed = true;
                    break;
                }
            }
            if (!removed) events.removeFirst();
            droppedEventCount++;
        }
        events.addLast(next);
    }

    private static Event merge(Event old, Event next) {
        if (next.type == Type.POINTER_MOVE || next.type == Type.SCROLL) {
            return new Event(next.type, next.deviceId, next.code, next.unicodeChar,
                    next.metaState, next.pressed, next.repeatCount,
                    old.x + next.x, old.y + next.y);
        }
        return next; // latest joystick axis sample supersedes older samples.
    }

    private static boolean sameCoalescingKey(Event left, Event right) {
        if (left.type != right.type) return false;
        return left.type != Type.JOYSTICK_AXIS
                || (left.deviceId == right.deviceId && left.code == right.code);
    }

    private static boolean isCoalescible(Type type) {
        return type == Type.POINTER_MOVE || type == Type.SCROLL || type == Type.JOYSTICK_AXIS;
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private static float clamp(float value) {
        return Math.max(-1f, Math.min(1f, value));
    }
}
