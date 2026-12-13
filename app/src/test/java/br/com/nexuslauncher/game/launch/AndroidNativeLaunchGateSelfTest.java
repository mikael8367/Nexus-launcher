package br.com.nexuslauncher.game.launch;

import java.io.IOException;
import java.util.List;

/** Host-only fail-closed checks; does not load Android binaries or launch the game. */
public final class AndroidNativeLaunchGateSelfTest {
    private static int checks;

    private AndroidNativeLaunchGateSelfTest() { }

    public static void main(String[] args) throws Exception {
        AndroidNativeLaunchGate.Status status = AndroidNativeLaunchGate.inspect();
        check(!status.isReady(), "unknown native status must remain blocked");
        List<String> blockers = status.getBlockers();
        check(blockers.size() == 1, "the unresolved native stack has a visible blocker");
        String message = blockers.get(0).toLowerCase(java.util.Locale.ROOT);
        check(message.contains("android/arm64") && message.contains("lwjgl")
                        && message.contains("glfw") && message.contains("openal"),
                "blocker names the Android ARM64 native stack");
        check(message.contains("preparados neste processo")
                        && message.contains("carregar lwjgl")
                        && message.contains("openal"),
                "readiness requires real process-local native loading and device probing");
        try {
            blockers.clear();
            throw new AssertionError("status blockers must be immutable");
        } catch (UnsupportedOperationException expected) {
            check(true, "status cannot be mutated into a false positive");
        }
        try {
            AndroidNativeLaunchGate.requireReady();
            throw new AssertionError("JLI handoff must remain blocked");
        } catch (IOException expected) {
            check(expected.getMessage().contains("Nativos Android/ARM64 ainda não foram preparados"),
                    "handoff refusal explains that process-local validation is missing");
        }
        System.out.println("PASS: " + checks + " Android native launch gate assertions");
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
