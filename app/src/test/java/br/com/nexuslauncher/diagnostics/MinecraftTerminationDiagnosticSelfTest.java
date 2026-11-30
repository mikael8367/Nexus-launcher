package br.com.nexuslauncher.diagnostics;

/** Dependency-free JVM regression tests; run with the adjacent run-tests.sh script. */
public final class MinecraftTerminationDiagnosticSelfTest {
    private static int assertions;

    private MinecraftTerminationDiagnosticSelfTest() { }

    public static void main(String[] args) {
        testUnknownStates();
        testCancellationStates();
        testObservedExitCodesExhaustivelyForByteRange();
        testExitCodeBoundaries();
        testReportsAreFixedAndSanitized();
        System.out.println("PASS: " + assertions + " assertions; all diagnostic cases passed.");
    }

    private static void testUnknownStates() {
        MinecraftTerminationDiagnostic beforeStart =
                MinecraftTerminationDiagnostic.startNotConfirmed();
        equal(MinecraftTerminationDiagnostic.Outcome.UNKNOWN, beforeStart.getOutcome(), "not started outcome");
        equal(MinecraftTerminationDiagnostic.Reason.START_NOT_CONFIRMED, beforeStart.getReason(), "not started reason");
        equal(false, beforeStart.wasProcessStartConfirmed(), "not started confirmation");
        equal(null, beforeStart.getExitCode(), "not started code");

        MinecraftTerminationDiagnostic running =
                MinecraftTerminationDiagnostic.startedExitCodeUnknown();
        equal(MinecraftTerminationDiagnostic.Outcome.UNKNOWN, running.getOutcome(), "running outcome");
        equal(MinecraftTerminationDiagnostic.Reason.EXIT_CODE_NOT_OBSERVED, running.getReason(), "running reason");
        equal(true, running.wasProcessStartConfirmed(), "running start confirmation");
        equal(null, running.getExitCode(), "running code");
    }

    private static void testCancellationStates() {
        MinecraftTerminationDiagnostic before =
                MinecraftTerminationDiagnostic.cancelledBeforeStart();
        equal(MinecraftTerminationDiagnostic.Outcome.CANCELLED, before.getOutcome(), "pre-start cancel outcome");
        equal(MinecraftTerminationDiagnostic.Reason.CANCELLED_BEFORE_START, before.getReason(), "pre-start cancel reason");
        equal(false, before.wasProcessStartConfirmed(), "pre-start cancel did not create process");
        equal(null, before.getExitCode(), "pre-start cancel code");

        MinecraftTerminationDiagnostic afterUnknown =
                MinecraftTerminationDiagnostic.cancelledAfterStart();
        equal(MinecraftTerminationDiagnostic.Outcome.CANCELLED, afterUnknown.getOutcome(), "post-start cancel outcome");
        equal(MinecraftTerminationDiagnostic.Reason.CANCELLED_AFTER_START, afterUnknown.getReason(), "post-start cancel reason");
        equal(true, afterUnknown.wasProcessStartConfirmed(), "post-start cancel start confirmation");
        equal(null, afterUnknown.getExitCode(), "post-start cancel unknown code");

        // An intentional, confirmed cancellation remains cancellation even if the OS reports nonzero.
        MinecraftTerminationDiagnostic afterNonzero =
                MinecraftTerminationDiagnostic.cancelledAfterStart(143);
        equal(MinecraftTerminationDiagnostic.Outcome.CANCELLED, afterNonzero.getOutcome(), "cancel precedence");
        equal(MinecraftTerminationDiagnostic.Reason.CANCELLED_AFTER_START, afterNonzero.getReason(), "cancel reason precedence");
        equal(Integer.valueOf(143), afterNonzero.getExitCode(), "cancel actual code retained");
    }

    private static void testObservedExitCodesExhaustivelyForByteRange() {
        for (int code = 0; code <= 255; code++) {
            MinecraftTerminationDiagnostic result = MinecraftTerminationDiagnostic.processExited(code);
            MinecraftTerminationDiagnostic.Outcome expected = code == 0
                    ? MinecraftTerminationDiagnostic.Outcome.SUCCESS
                    : MinecraftTerminationDiagnostic.Outcome.FAILURE;
            MinecraftTerminationDiagnostic.Reason expectedReason = code == 0
                    ? MinecraftTerminationDiagnostic.Reason.EXIT_CODE_ZERO
                    : MinecraftTerminationDiagnostic.Reason.EXIT_CODE_NON_ZERO;
            equal(expected, result.getOutcome(), "byte-range outcome code=" + code);
            equal(expectedReason, result.getReason(), "byte-range reason code=" + code);
            equal(Integer.valueOf(code), result.getExitCode(), "byte-range retained code=" + code);
            equal(true, result.wasProcessStartConfirmed(), "byte-range process-start evidence code=" + code);
        }
    }

    private static void testExitCodeBoundaries() {
        int[] boundaryCodes = new int[] { Integer.MIN_VALUE, -1, 0, 1, 255, 256, Integer.MAX_VALUE };
        for (int code : boundaryCodes) {
            MinecraftTerminationDiagnostic result = MinecraftTerminationDiagnostic.processExited(code);
            equal(code == 0 ? MinecraftTerminationDiagnostic.Outcome.SUCCESS
                            : MinecraftTerminationDiagnostic.Outcome.FAILURE,
                    result.getOutcome(), "boundary outcome code=" + code);
            equal(Integer.valueOf(code), result.getExitCode(), "boundary code round-trip=" + code);
            check(result.toSanitizedTextReport().contains("Código de saída: " + code + "\n"),
                    "boundary report code=" + code);
        }
    }

    private static void testReportsAreFixedAndSanitized() {
        MinecraftTerminationDiagnostic failure = MinecraftTerminationDiagnostic.processExited(17);
        String expected = "Nexus Launcher — diagnóstico de término do Minecraft\n"
                + "Resultado: Falha\n"
                + "Motivo: O processo iniciou e terminou com código de saída diferente de zero.\n"
                + "Processo iniciado: sim\n"
                + "Código de saída: 17\n"
                + "Logs brutos: não incluídos\n";
        equal(expected, failure.toSanitizedTextReport(), "exact sanitized failure report");
        check(!expected.contains("java.lang"), "report contains no stack trace");
        check(!expected.contains("access_token"), "report contains no token field");
        check(!expected.contains("/home/"), "report contains no local paths");

        String unknown = MinecraftTerminationDiagnostic.startNotConfirmed().toSanitizedTextReport();
        check(unknown.contains("Resultado: Desconhecido\n"), "unknown labeled distinctly");
        check(unknown.contains("Código de saída: não observado\n"), "unknown omits fabricated code");
        check(!unknown.contains("Código de saída: 0\n"), "unknown does not imply success");

        String cancellation = MinecraftTerminationDiagnostic.cancelledAfterStart().toSanitizedTextReport();
        check(cancellation.contains("Resultado: Cancelado\n"), "cancellation labeled distinctly");
        check(cancellation.contains("Logs brutos: não incluídos\n"), "cancellation excludes raw logs");
    }

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }

    private static void equal(Object expected, Object actual, String message) {
        assertions++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
