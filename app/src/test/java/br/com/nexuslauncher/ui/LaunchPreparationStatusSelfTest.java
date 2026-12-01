package br.com.nexuslauncher.ui;

import java.util.List;

/** Host-side regression checks for the UI's display-only, fail-closed play checklist. */
public final class LaunchPreparationStatusSelfTest {
    public static void main(String[] args) {
        LaunchPreparationStatus blocked = LaunchPreparationStatus.inspect(
                false, false, false, false, false, false);
        check(!blocked.isReady(), "empty evidence must stay blocked");
        check(blocked.getBlockers().size() == 6, "each missing prerequisite must be reported");
        checkContains(blocked.getBlockers(), "Conta:");
        checkContains(blocked.getBlockers(), "Versão:");
        checkContains(blocked.getBlockers(), "Arquivos:");
        checkContains(blocked.getBlockers(), "Java:");
        checkContains(blocked.getBlockers(), "Execução:");
        checkContains(blocked.getBlockers(), "Gráficos:");

        LaunchPreparationStatus filesOnly = LaunchPreparationStatus.inspect(
                false, true, true, false, false, false);
        check(!filesOnly.isReady(), "prepared game files must not imply launch readiness");
        check(filesOnly.getBlockers().size() == 4, "account, runtime, bridge and graphics remain blockers");
        checkContains(filesOnly.getBlockers(), "Conta:");
        checkContains(filesOnly.getBlockers(), "Java:");
        checkContains(filesOnly.getBlockers(), "Execução:");
        checkContains(filesOnly.getBlockers(), "Gráficos:");

        LaunchPreparationStatus allEvidence = LaunchPreparationStatus.inspect(
                true, true, true, true, true, true);
        check(allEvidence.isReady(), "all explicit positive evidence should clear the checklist model");
        check(allEvidence.getBlockers().isEmpty(), "ready checklist has no blockers");
        try {
            allEvidence.getBlockers().add("tamper");
            throw new AssertionError("blocker snapshot must be immutable");
        } catch (UnsupportedOperationException expected) { }
        System.out.println("LaunchPreparationStatusSelfTest: OK");
    }

    private static void checkContains(List<String> values, String prefix) {
        for (String value : values) if (value.startsWith(prefix)) return;
        throw new AssertionError("missing blocker " + prefix + " in " + values);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
