package br.com.nexuslauncher.game.launch;

/** Host checks for the process-wide single-flight launch guard. */
public final class LaunchSingleFlightSelfTest {
    private LaunchSingleFlightSelfTest() { }

    public static void main(String[] args) {
        LaunchSingleFlight.release();
        check(LaunchSingleFlight.tryClaim(), "first claim succeeds");
        check(LaunchSingleFlight.isClaimed(), "claimed state visible");
        check(!LaunchSingleFlight.tryClaim(), "second claim refused");
        LaunchSingleFlight.release();
        check(!LaunchSingleFlight.isClaimed(), "released state visible");
        check(LaunchSingleFlight.tryClaim(), "claim again after release");
        LaunchSingleFlight.release();
        LaunchSingleFlight.release(); // idempotent
        check(!LaunchSingleFlight.isClaimed(), "double release is safe");
        System.out.println("LaunchSingleFlightSelfTest: OK");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
