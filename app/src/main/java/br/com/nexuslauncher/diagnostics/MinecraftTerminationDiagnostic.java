package br.com.nexuslauncher.diagnostics;

/**
 * Pure-Java, Android-independent classifier for a Minecraft process termination.
 *
 * <p>This class does not start, stop, inspect, or infer anything about a process. Its factory
 * methods are an evidence boundary: callers must only report a started process after the real
 * process-start API returned successfully, and must only report an exit code obtained from that
 * process after it was observed to exit (for example, from {@code Process.waitFor()}). A failed
 * start attempt is not an observed process failure.</p>
 *
 * <p>Reports contain only fixed labels/reasons and an integer exit code, never logs, exception
 * messages, arguments, paths, account information, or caller-provided text.</p>
 */
public final class MinecraftTerminationDiagnostic {
    public enum Outcome {
        SUCCESS("Sucesso"),
        CANCELLED("Cancelado"),
        FAILURE("Falha"),
        UNKNOWN("Desconhecido");

        private final String label;
        Outcome(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    public enum Reason {
        EXIT_CODE_ZERO("O processo iniciou e terminou com código de saída zero."),
        EXIT_CODE_NON_ZERO("O processo iniciou e terminou com código de saída diferente de zero."),
        CANCELLED_BEFORE_START("O início foi cancelado antes de existir um processo."),
        CANCELLED_AFTER_START("O cancelamento do processo após o início foi confirmado."),
        START_NOT_CONFIRMED("Não há confirmação de que o processo do jogo tenha iniciado."),
        EXIT_CODE_NOT_OBSERVED("O processo iniciou, mas seu código de saída não foi observado.");

        private final String description;
        Reason(String description) { this.description = description; }
        public String getDescription() { return description; }
    }

    private enum Evidence {
        NOT_STARTED,
        STARTED_EXIT_UNKNOWN,
        EXITED,
        CANCELLED_BEFORE_START,
        CANCELLED_AFTER_START_UNKNOWN,
        CANCELLED_AFTER_START_EXITED
    }

    private final Evidence evidence;
    private final Integer exitCode;

    private MinecraftTerminationDiagnostic(Evidence evidence, Integer exitCode) {
        this.evidence = evidence;
        this.exitCode = exitCode;
    }

    /** Use when no successful process-start confirmation exists. */
    public static MinecraftTerminationDiagnostic startNotConfirmed() {
        return new MinecraftTerminationDiagnostic(Evidence.NOT_STARTED, null);
    }

    /** Use only after a process really started, when its exit code is not yet known/observed. */
    public static MinecraftTerminationDiagnostic startedExitCodeUnknown() {
        return new MinecraftTerminationDiagnostic(Evidence.STARTED_EXIT_UNKNOWN, null);
    }

    /**
     * Use only after a real process start and an observed process exit; {@code exitCode} must be
     * the actual code returned by the process API, not a guessed or synthesized value.
     */
    public static MinecraftTerminationDiagnostic processExited(int exitCode) {
        return new MinecraftTerminationDiagnostic(Evidence.EXITED, Integer.valueOf(exitCode));
    }

    /** Use only when cancellation was confirmed before any process was started. */
    public static MinecraftTerminationDiagnostic cancelledBeforeStart() {
        return new MinecraftTerminationDiagnostic(Evidence.CANCELLED_BEFORE_START, null);
    }

    /** Use only when cancellation after process start was confirmed; no exit code was observed. */
    public static MinecraftTerminationDiagnostic cancelledAfterStart() {
        return new MinecraftTerminationDiagnostic(Evidence.CANCELLED_AFTER_START_UNKNOWN, null);
    }

    /** Use only when cancellation after process start and the actual exit code were both observed. */
    public static MinecraftTerminationDiagnostic cancelledAfterStart(int exitCode) {
        return new MinecraftTerminationDiagnostic(Evidence.CANCELLED_AFTER_START_EXITED,
                Integer.valueOf(exitCode));
    }

    public Outcome getOutcome() {
        switch (evidence) {
            case EXITED:
                return exitCode.intValue() == 0 ? Outcome.SUCCESS : Outcome.FAILURE;
            case CANCELLED_BEFORE_START:
            case CANCELLED_AFTER_START_UNKNOWN:
            case CANCELLED_AFTER_START_EXITED:
                return Outcome.CANCELLED;
            case NOT_STARTED:
            case STARTED_EXIT_UNKNOWN:
            default:
                return Outcome.UNKNOWN;
        }
    }

    public Reason getReason() {
        switch (evidence) {
            case EXITED:
                return exitCode.intValue() == 0 ? Reason.EXIT_CODE_ZERO : Reason.EXIT_CODE_NON_ZERO;
            case CANCELLED_BEFORE_START:
                return Reason.CANCELLED_BEFORE_START;
            case CANCELLED_AFTER_START_UNKNOWN:
            case CANCELLED_AFTER_START_EXITED:
                return Reason.CANCELLED_AFTER_START;
            case STARTED_EXIT_UNKNOWN:
                return Reason.EXIT_CODE_NOT_OBSERVED;
            case NOT_STARTED:
            default:
                return Reason.START_NOT_CONFIRMED;
        }
    }

    /** True only for evidence states whose factory requires confirmed process start. */
    public boolean wasProcessStartConfirmed() {
        return evidence == Evidence.STARTED_EXIT_UNKNOWN || evidence == Evidence.EXITED
                || evidence == Evidence.CANCELLED_AFTER_START_UNKNOWN
                || evidence == Evidence.CANCELLED_AFTER_START_EXITED;
    }

    /** Returns null unless a real exit code was supplied through an observed-exit factory. */
    public Integer getExitCode() { return exitCode; }

    /**
     * Returns a deterministic, plain-text report made exclusively from fixed strings and the
     * numeric process exit code. This deliberately does not accept or attach raw logs.
     */
    public String toSanitizedTextReport() {
        StringBuilder report = new StringBuilder(256);
        report.append("Nexus Launcher — diagnóstico de término do Minecraft\n");
        report.append("Resultado: ").append(getOutcome().getLabel()).append('\n');
        report.append("Motivo: ").append(getReason().getDescription()).append('\n');
        report.append("Processo iniciado: ").append(wasProcessStartConfirmed() ? "sim" : "não confirmado").append('\n');
        if (exitCode == null) {
            report.append("Código de saída: não observado\n");
        } else {
            report.append("Código de saída: ").append(exitCode.intValue()).append('\n');
        }
        report.append("Logs brutos: não incluídos\n");
        return report.toString();
    }
}
