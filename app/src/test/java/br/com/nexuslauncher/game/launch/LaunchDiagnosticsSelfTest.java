package br.com.nexuslauncher.game.launch;

import java.util.Arrays;

/** Host checks for the launch diagnostics report builder. */
public final class LaunchDiagnosticsSelfTest {
    private LaunchDiagnosticsSelfTest() { }

    public static void main(String[] args) {
        noFalseSuccessClaim();
        cancelledReport();
        dispatchFailureReport();
        outputTailIncluded();
        System.out.println("LaunchDiagnosticsSelfTest: OK");
    }

    private static void noFalseSuccessClaim() {
        String report = LaunchDiagnostics.describe(LaunchDiagnostics.STAGE_DISPATCH, null, 0, null, false);
        check(report.contains("Código retornado pelo processo JLI: 0"), "exit code shown");
        check(report.contains("não um jogo renderizado"), "zero exit does not claim a rendered game");
    }

    private static void cancelledReport() {
        String report = LaunchDiagnostics.describe(LaunchDiagnostics.STAGE_DISPATCH, null, null, null, true);
        check(report.contains("cancelado pelo usuário"), "cancelled stated");
        check(!report.contains("Código retornado"), "no exit code when cancelled");
    }

    private static void dispatchFailureReport() {
        String report = LaunchDiagnostics.describe(LaunchDiagnostics.STAGE_DISPATCH,
                "O processo JLI recusou", -1, null, false);
        check(report.contains("recusou ou não concluiu"), "failure stated");
        check(report.contains("libjli.so"), "failure suggestion mentions trust material");
    }

    private static void outputTailIncluded() {
        String report = LaunchDiagnostics.describe(LaunchDiagnostics.STAGE_PLAN, null, null,
                Arrays.asList("primeira", "última"), false);
        check(report.contains("| primeira"), "tail oldest line");
        check(report.contains("| última"), "tail newest line");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
