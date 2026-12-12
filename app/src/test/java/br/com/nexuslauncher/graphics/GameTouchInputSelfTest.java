package br.com.nexuslauncher.graphics;

import java.util.ArrayList;
import java.util.List;

/** Host-only regression checks for single-pointer touch forwarding. */
public final class GameTouchInputSelfTest {
    public static void main(String[] args) {
        forwardsPressMoveAndReleaseInOrder();
        ignoresSecondaryPointers();
        cancelsOnPointerLossAndSurfaceReset();
        replacesAnActiveSinkWithoutStickingTheButton();
        rejectsInvalidCoordinates();
        System.out.println("GameTouchInputSelfTest: OK");
    }

    private static void forwardsPressMoveAndReleaseInOrder() {
        final List<Integer> actions = new ArrayList<Integer>();
        final List<Float> xs = new ArrayList<Float>();
        GameTouchInput input = new GameTouchInput();
        input.setSink(new GameTouchInput.Sink() {
            @Override public void sendTouch(int action, float x, float y) {
                actions.add(action);
                xs.add(x);
            }
        });
        check(input.onDown(4, 12f, 20f), "primary pointer down is accepted");
        check(input.onMove(4, 16f, 23f), "active pointer move is accepted");
        check(input.onUp(4, 19f, 27f), "active pointer up is accepted");
        check(actions.size() == 3, "exactly three input events are sent");
        check(actions.get(0) == GameTouchInput.ACTION_DOWN, "down is first");
        check(actions.get(1) == GameTouchInput.ACTION_MOVE, "move is second");
        check(actions.get(2) == GameTouchInput.ACTION_UP, "up is last");
        near(12f, xs.get(0), "down coordinate");
        near(16f, xs.get(1), "move coordinate");
        near(19f, xs.get(2), "up coordinate");
        check(!input.isPressed(), "pointer is released after up");
    }

    private static void ignoresSecondaryPointers() {
        final List<Integer> actions = new ArrayList<Integer>();
        GameTouchInput input = recording(actions);
        check(input.onDown(1, 1f, 1f), "primary pointer starts");
        check(!input.onMove(2, 5f, 5f), "secondary pointer movement is ignored");
        check(!input.onUp(2, 5f, 5f), "secondary pointer release is ignored");
        check(input.isPressed(), "secondary pointer cannot release the primary press");
        check(input.onUp(1, 2f, 2f), "primary pointer releases");
        check(actions.size() == 2, "only primary down/up are forwarded");
    }

    private static void cancelsOnPointerLossAndSurfaceReset() {
        final List<Integer> actions = new ArrayList<Integer>();
        GameTouchInput input = recording(actions);
        check(input.onDown(7, 10f, 11f), "pointer down");
        check(input.onPointerLost(8) == false, "unrelated pointer loss is ignored");
        check(input.onPointerLost(7), "active pointer loss is handled");
        check(actions.get(1) == GameTouchInput.ACTION_CANCEL, "pointer loss sends cancellation");
        check(!input.isPressed(), "pointer loss clears pressed state");

        check(input.onDown(7, 10f, 11f), "new pointer down");
        input.cancel();
        check(actions.get(3) == GameTouchInput.ACTION_CANCEL, "surface/session cancel releases pointer");
        check(!input.isPressed(), "cancel clears pressed state");
    }

    private static void replacesAnActiveSinkWithoutStickingTheButton() {
        final List<Integer> oldSink = new ArrayList<Integer>();
        final List<Integer> newSink = new ArrayList<Integer>();
        GameTouchInput input = recording(oldSink);
        input.onDown(2, 3f, 4f);
        input.setSink(new GameTouchInput.Sink() {
            @Override public void sendTouch(int action, float x, float y) {
                newSink.add(action);
            }
        });
        check(oldSink.size() == 2 && oldSink.get(1) == GameTouchInput.ACTION_CANCEL,
                "replacing the sink cancels the previous press");
        check(!input.isPressed(), "sink replacement clears pointer state");
        input.onDown(2, 3f, 4f);
        check(newSink.size() == 1 && newSink.get(0) == GameTouchInput.ACTION_DOWN,
                "new sink receives later gestures");
    }

    private static void rejectsInvalidCoordinates() {
        final List<Integer> actions = new ArrayList<Integer>();
        GameTouchInput input = recording(actions);
        check(!input.onDown(1, Float.NaN, 1f), "NaN down is rejected");
        check(!input.onDown(1, 1f, Float.POSITIVE_INFINITY), "infinite down is rejected");
        check(actions.isEmpty() && !input.isPressed(), "invalid down does not change state");
        input.onDown(1, 5f, 6f);
        check(!input.onMove(1, Float.NaN, 6f), "invalid move is rejected");
        check(input.isPressed(), "invalid move does not release an active pointer");
        check(input.onUp(1, Float.NaN, Float.NaN), "up still releases after an invalid final coordinate");
        check(actions.get(actions.size() - 1) == GameTouchInput.ACTION_UP,
                "up uses the last valid coordinates");
        check(!input.isPressed(), "invalid final position cannot leave the button stuck");
    }

    private static GameTouchInput recording(final List<Integer> actions) {
        GameTouchInput input = new GameTouchInput();
        input.setSink(new GameTouchInput.Sink() {
            @Override public void sendTouch(int action, float x, float y) { actions.add(action); }
        });
        return input;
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