package br.com.nexuslauncher.graphics;

/** Standalone regression tests for the Android-to-game input handoff queue. */
public final class GameInputQueueSelfTest {
    public static void main(String[] args) {
        preservesDiscreteEventOrder();
        doesNotCoalesceAcrossDiscreteEvents();
        coalescesPointerMotionAndScroll();
        coalescesAxesPerDevice();
        coalescesJoystickFramesWithoutGrowingQueue();
        boundsQueueAndCountsDrops();
        rejectsInvalidCapacity();
        drainsOnlyRequestedBatchSize();
        rejectsInvalidMotionValues();
        System.out.println("GameInputQueueSelfTest: OK");
    }

    private static void preservesDiscreteEventOrder() {
        GameInputQueue queue = new GameInputQueue(16);
        queue.onKey(29, 'a', 0, true, 0);
        queue.onKey(29, 'a', 0, false, 0);
        GameInputQueue.Event down = queue.poll();
        GameInputQueue.Event up = queue.poll();
        check(down != null && down.type == GameInputQueue.Type.KEY && down.pressed, "key down order");
        check(up != null && up.type == GameInputQueue.Type.KEY && !up.pressed, "key up order");
        check(queue.poll() == null, "queue empty");
    }

    private static void doesNotCoalesceAcrossDiscreteEvents() {
        GameInputQueue queue = new GameInputQueue(16);
        queue.onJoystickAxis(2, 0, 0.1f);
        queue.onKey(30, 0, 0, true, 0);
        queue.onJoystickAxis(2, 0, 0.9f);
        check(queue.size() == 3, "axis samples are not moved across key events");
        check(queue.poll().type == GameInputQueue.Type.JOYSTICK_AXIS, "first axis event stays first");
        check(queue.poll().type == GameInputQueue.Type.KEY, "key event remains between axis samples");
        GameInputQueue.Event last = queue.poll();
        check(last.type == GameInputQueue.Type.JOYSTICK_AXIS, "second axis event remains last");
        near(0.9f, last.x, "post-key axis sample is retained");
    }

    private static void coalescesPointerMotionAndScroll() {
        GameInputQueue queue = new GameInputQueue(16);
        queue.onPointerMove(1.5f, 2f);
        queue.onPointerMove(-0.5f, 3f);
        GameInputQueue.Event move = queue.poll();
        check(move != null && move.type == GameInputQueue.Type.POINTER_MOVE, "pointer event");
        near(1f, move.x, "coalesced pointer x");
        near(5f, move.y, "coalesced pointer y");

        queue.onScroll(0f, 1f);
        queue.onScroll(2f, -0.25f);
        GameInputQueue.Event scroll = queue.poll();
        check(scroll != null && scroll.type == GameInputQueue.Type.SCROLL, "scroll event");
        near(2f, scroll.x, "coalesced scroll x");
        near(0.75f, scroll.y, "coalesced scroll y");
    }

    private static void coalescesAxesPerDevice() {
        GameInputQueue queue = new GameInputQueue(16);
        queue.onJoystickAxis(3, 0, 0.25f);
        queue.onJoystickAxis(3, 0, 0.75f);
        queue.onJoystickAxis(4, 0, -0.5f);
        GameInputQueue.Event first = queue.poll();
        GameInputQueue.Event second = queue.poll();
        check(first != null && first.type == GameInputQueue.Type.JOYSTICK_AXIS, "axis event");
        check(first.deviceId == 3, "first device");
        near(0.75f, first.x, "latest axis value");
        check(second != null && second.deviceId == 4, "second device remains independent");
        near(-0.5f, second.x, "second device value");
    }

    private static void coalescesJoystickFramesWithoutGrowingQueue() {
        GameInputQueue queue = new GameInputQueue(16);
        queue.onJoystickAxis(7, 0, 0.1f);
        queue.onJoystickAxis(7, 1, 0.2f);
        queue.onJoystickAxis(7, 0, 0.9f);
        queue.onJoystickAxis(7, 1, 0.8f);
        check(queue.size() == 2, "successive joystick frames coalesce each axis");
        GameInputQueue.Event x = queue.poll();
        GameInputQueue.Event y = queue.poll();
        check(x.code == 0 && y.code == 1, "axis frame ordering remains stable");
        near(0.9f, x.x, "latest x axis sample");
        near(0.8f, y.x, "latest y axis sample");
    }

    private static void boundsQueueAndCountsDrops() {
        GameInputQueue queue = new GameInputQueue(8);
        for (int i = 0; i < 8; i++) queue.onKey(i, 0, 0, true, 0);
        queue.onGamepadButton(1, 96, true);
        check(queue.size() == 8, "capacity is enforced");
        check(queue.getDroppedEventCount() == 1L, "drop count increments");
        check(queue.poll().code == 1, "oldest event is removed when queue is saturated with discrete input");
    }

    private static void rejectsInvalidCapacity() {
        boolean lowRejected = false;
        boolean highRejected = false;
        try { new GameInputQueue(7); }
        catch (IllegalArgumentException expected) { lowRejected = true; }
        try { new GameInputQueue(GameInputQueue.MAX_CAPACITY + 1); }
        catch (IllegalArgumentException expected) { highRejected = true; }
        check(lowRejected && highRejected, "queue capacity is bounded");
    }

    private static void drainsOnlyRequestedBatchSize() {
        GameInputQueue queue = new GameInputQueue(16);
        queue.onKey(10, 0, 0, true, 0);
        queue.onKey(11, 0, 0, true, 0);
        final int[] received = new int[2];
        int count = queue.drainTo(new GameInputQueue.EventConsumer() {
            @Override public void onEvent(GameInputQueue.Event event) {
                received[0]++;
                received[1] = event.code;
            }
        }, 1);
        check(count == 1 && received[0] == 1, "drain respects batch limit");
        check(received[1] == 10 && queue.size() == 1, "drain preserves remaining event order");
    }

    private static void rejectsInvalidMotionValues() {
        GameInputQueue queue = new GameInputQueue(8);
        queue.onPointerMove(Float.NaN, 1f);
        queue.onJoystickAxis(1, 0, Float.POSITIVE_INFINITY);
        check(queue.size() == 0, "invalid samples are not enqueued");
        check(queue.getInvalidEventCount() == 2L, "invalid sample count increments");
    }

    private static void near(float expected, float actual, String message) {
        if (Math.abs(expected - actual) > 0.0001f) {
            throw new AssertionError(message + ": expected " + expected + " but got " + actual);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
