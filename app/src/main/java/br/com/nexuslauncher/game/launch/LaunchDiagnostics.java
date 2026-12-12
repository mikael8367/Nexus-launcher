package br.com.nexuslauncher.game.launch;

import java.util.List;

/**
 * Host-testable builder of the detailed launch report shown to the user and used
 * for support. It never logs tokens and never invents success: an exit code of
 * zero proves the JLI dispatch, not a rendered game.
 */
public final class LaunchDiagnostics {

    public static final String STAGE_FILES = "arquivos instalados";
    public static final String STAGE_RUNTIME = "seleção do runtime";
    public static final String STAGE_NATIVES = "extração das bibliotecas nativas";
    public static final String STAGE_PLAN = "plano de invocação";
    public static final String STAGE_DISPATCH = "despacho JLI";

    private LaunchDiagnostics() { }

    /**
     * @param stage one of the STAGE_* constants (or a short caller label)
     * @param detail failure message; may be null
     * @param jliExitCode code returned by the isolated JLI process; null when dispatch never happened
     * @param outputTail last captured output lines; may be null or empty
     * @param cancelled true when the user requested cancellation
     */
    public static String describe(String stage, String detail, Integer jliExitCode,
                                  List<String> outputTail, boolean cancelled) {
        StringBuilder report = new StringBuilder();
        report.append("Diagnóstico da inicialização\n");
        report.append("Etapa: ").append(stage == null || stage.length() == 0 ? "desconhecida" : stage).append('\n');
        if (cancelled) {
            report.append("Resultado: cancelado pelo usuário. O processo de execução foi encerrado quando possível.\n");
        } else if (jliExitCode != null) {
            report.append("Código retornado pelo processo JLI: ").append(jliExitCode.intValue()).append('\n');
            report.append(jliExitCode.intValue() == 0
                    ? "O processo JLI aceitou e concluiu o despacho. Isso comprova o dispatch, não um jogo renderizado.\n"
                    : "O processo JLI recusou ou não concluiu o lançamento.\n");
        } else {
            report.append("O despacho não chegou ao processo JLI isolado.\n");
        }
        if (detail != null && detail.trim().length() > 0) {
            report.append("Motivo: ").append(detail.trim().replace('\n', ' ').replace('\r', ' ')).append('\n');
        }
        if (outputTail != null && !outputTail.isEmpty()) {
            report.append("Últimas linhas de saída capturadas:\n");
            int shown = 0;
            for (int i = outputTail.size() - 1; i >= 0 && shown < 40; i--, shown++) {
                report.append("  | ").append(outputTail.get(i)).append('\n');
            }
        }
        report.append("Sugestão: ").append(suggestion(stage, jliExitCode));
        return report.toString();
    }

    private static String suggestion(String stage, Integer jliExitCode) {
        if (STAGE_FILES.equals(stage)) {
            return "prepare a versão novamente na aba Versões e confira o espaço em disco.";
        }
        if (STAGE_RUNTIME.equals(stage)) {
            return "instale e registre um runtime verificado nesta sessão (instalador de runtimes) antes de jogar.";
        }
        if (STAGE_NATIVES.equals(stage)) {
            return "confira os classificadores ARM64 da versão instalada e a integridade dos JARs em libraries; bibliotecas desktop x86/x86_64 são recusadas.";
        }
        if (STAGE_PLAN.equals(stage)) {
            return "confira a integridade dos arquivos da versão e o runtime selecionado; o plano recusa placeholder não resolvido ou argumento inválido.";
        }
        if (jliExitCode != null && jliExitCode.intValue() != 0) {
            return "confirme o SHA-256 confiável de libjli.so, o manifesto do runtime e a ABI arm64-v8a do dispositivo.";
        }
        if (jliExitCode != null && jliExitCode.intValue() == 0) {
            return "se o jogo não apareceu, o runtime iniciou mas a renderização/entrada ainda não está integrada; consulte o log de saída capturado.";
        }
        return "verifique o runtime registrado nesta sessão, o manifesto de dependências e o SHA-256 de libjli.so.";
    }
}
