package br.com.nexuslauncher.graphics;

import java.util.ArrayList;
import java.util.List;

/**
 * Host-testable evaluator of blocking conditions for the future graphics path.
 *
 * <p>Mirrors the preflight style of the runtime package ({@code OpenAlPrerequisiteVerifier},
 * {@code RuntimeDependencyManifestPreflight}): given a plain device report, it
 * returns an ordered list of human-readable blocking reasons. An empty list means
 * the graphics foundation may proceed on this device. It performs no I/O.
 */
public final class GraphicsPreflight {

    private GraphicsPreflight() { }

    /** EGL client API bits, as reported by {@code EglCore.clientApiMask()}. */
    public static final int EGL_API_ES2 = 1 << 0;
    public static final int EGL_API_ES3 = 1 << 1;

    /** Plain description of what the Android shell discovered on the device. */
    public static final class DeviceReport {
        public final boolean arm64Process;
        public final boolean gl4esPackaged;
        public final int eglClientApiMask;
        public final boolean es2RenderableConfig;
        public final boolean surfaceAvailable;

        public DeviceReport(boolean arm64Process, boolean gl4esPackaged, int eglClientApiMask,
                            boolean es2RenderableConfig, boolean surfaceAvailable) {
            this.arm64Process = arm64Process;
            this.gl4esPackaged = gl4esPackaged;
            this.eglClientApiMask = eglClientApiMask;
            this.es2RenderableConfig = es2RenderableConfig;
            this.surfaceAvailable = surfaceAvailable;
        }
    }

    /**
     * Ordered blocking reasons in the launcher language. Checks are ordered from
     * most fundamental (process/ABI) to most transient (surface availability).
     */
    public static List<String> blockingReasons(DeviceReport report) {
        if (report == null) throw new IllegalArgumentException("Relatorio do dispositivo e obrigatorio");
        List<String> reasons = new ArrayList<String>();
        if (!report.arm64Process) {
            reasons.add("O processo nao e ARM64 de 64 bits; a fundacao grafica exige arm64-v8a.");
        }
        if (!report.gl4esPackaged) {
            reasons.add("libgl4es_114.so nao foi encontrada no diretorio nativo do aplicativo.");
        }
        if ((report.eglClientApiMask & EGL_API_ES2) == 0) {
            reasons.add("O display EGL nao expoe a client API OpenGL ES 2 exigida pelo GL4ES.");
        }
        if (!report.es2RenderableConfig) {
            reasons.add("Nenhuma configuracao EGL com renderizacao OpenGL ES 2 foi encontrada.");
        }
        if (!report.surfaceAvailable) {
            reasons.add("Nenhuma superficie de janela disponivel para criar o destino de renderizacao.");
        }
        return reasons;
    }

    /** Convenience summary for diagnostics output. */
    public static String describe(DeviceReport report) {
        List<String> reasons = blockingReasons(report);
        if (reasons.isEmpty()) return "Fundacao grafica: sem bloqueios neste dispositivo (diagnostico).";
        StringBuilder builder = new StringBuilder("Fundacao grafica bloqueada (");
        builder.append(reasons.size()).append("):");
        for (String reason : reasons) builder.append(" ").append(reason);
        return builder.toString();
    }
}
