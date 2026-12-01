package br.com.nexuslauncher.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Fail-closed, display-only checklist for the future play action; never starts a process. */
public final class LaunchPreparationStatus {
    private final List<String> blockers;

    private LaunchPreparationStatus(List<String> blockers) {
        this.blockers = Collections.unmodifiableList(new ArrayList<String>(blockers));
    }

    /**
     * Describes prerequisites without performing any launch work. Callers must provide positive
     * evidence for each gate; discovery or a saved account alone is not sufficient evidence.
     */
    public static LaunchPreparationStatus inspect(boolean gameAccountReady,
            boolean gameVersionSelected, boolean versionFilesPrepared,
            boolean runtimeVerifiedAndSelected, boolean androidJvmBridgeReady,
            boolean graphicsStackReady) {
        List<String> missing = new ArrayList<String>();
        if (!gameAccountReady)
            missing.add("Conta: nenhuma sessão de jogo validada e vinculada; perfil Offline/login salvo não basta.");
        if (!gameVersionSelected)
            missing.add("Versão: selecione uma versão do Minecraft no catálogo.");
        if (!versionFilesPrepared)
            missing.add("Arquivos: a versão selecionada ainda não foi preparada e confirmada nesta sessão.");
        if (!runtimeVerifiedAndSelected)
            missing.add("Java: nenhum runtime ARM64 instalado por origem verificada, revalidado e selecionado nesta sessão.");
        if (!androidJvmBridgeReady)
            missing.add("Execução: ponte Android/JNI para iniciar a JVM e encaminhar os argumentos ausente ou não validada.");
        if (!graphicsStackReady)
            missing.add("Gráficos: renderizador e dependências Android compatíveis ausentes ou não validados.");
        return new LaunchPreparationStatus(missing);
    }

    public boolean isReady() { return blockers.isEmpty(); }
    public List<String> getBlockers() { return blockers; }
}
