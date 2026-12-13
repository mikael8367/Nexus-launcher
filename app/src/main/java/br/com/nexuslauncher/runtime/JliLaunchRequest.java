package br.com.nexuslauncher.runtime;

import android.view.Surface;

import br.com.nexuslauncher.game.launch.LaunchPlan;
import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Immutable, one-shot handoff assembled from an explicitly acknowledged launch plan.
 * This request is not a trust token: the manifest and libjli digest are still revalidated by the
 * registered-runtime gate immediately before the isolated service is bound.
 */
public final class JliLaunchRequest {
    private static final Pattern SHA256 = Pattern.compile("(?i)[0-9a-f]{64}");

    private final String runtimeId;
    private final int requiredJavaMajor;
    private final String independentlyTrustedLibJliSha256;
    private final String[] argv;
    private final RuntimeDependencyManifest manifest;
    private final Surface gameSurface;
    private final int surfaceWidth;
    private final int surfaceHeight;
    private final String rendererId;
    private final AtomicBoolean dispatched = new AtomicBoolean(false);

    private JliLaunchRequest(String runtimeId, int requiredJavaMajor,
            String independentlyTrustedLibJliSha256, String[] argv,
            RuntimeDependencyManifest manifest, Surface gameSurface, int surfaceWidth,
            int surfaceHeight, String rendererId) {
        this.runtimeId = runtimeId;
        this.requiredJavaMajor = requiredJavaMajor;
        this.independentlyTrustedLibJliSha256 = independentlyTrustedLibJliSha256;
        this.argv = argv.clone();
        this.manifest = manifest;
        this.gameSurface = gameSurface;
        this.surfaceWidth = surfaceWidth;
        this.surfaceHeight = surfaceHeight;
        this.rendererId = (rendererId == null || rendererId.trim().length() == 0)
                ? "auto" : rendererId.trim();
    }

    /**
     * Prepares a launch handoff only after separate explicit acknowledgements of process-exit risk
     * and the provenance of the supplied trust material. The provenance acknowledgement is only a
     * caller assertion, not authentication: this method checks digest syntax and manifest identity,
     * while the service compares runtime contents but cannot authenticate either supplied source.
     */
    public static JliLaunchRequest prepare(LaunchPlan plan, String runtimeId,
            String independentlyTrustedLibJliSha256, RuntimeDependencyManifest manifest,
            boolean explicitRiskAcknowledgement,
            boolean explicitIndependentTrustMaterialAcknowledgement) throws IOException {
        if (!explicitRiskAcknowledgement) {
            throw new IOException("A inicialização JLI exige confirmação explícita do risco de encerramento do processo.");
        }
        if (!explicitIndependentTrustMaterialAcknowledgement) {
            throw new IOException("A origem independente do manifesto e do digest de libjli.so precisa ser confirmada explicitamente.");
        }
        if (plan == null || runtimeId == null || runtimeId.length() == 0) {
            throw new IOException("Plano ou identidade do runtime ausente.");
        }
        if (manifest == null) throw new IOException("Manifesto independente do runtime ausente.");
        if (!runtimeId.equals(manifest.runtimeId) || plan.requiredJavaMajor != manifest.javaMajor) {
            throw new IOException("O manifesto não corresponde ao runtime e à versão Java solicitados.");
        }
        if (!SHA256.matcher(independentlyTrustedLibJliSha256 == null
                ? "" : independentlyTrustedLibJliSha256).matches()) {
            throw new IOException("É obrigatório fornecer o SHA-256 independente de libjli.so.");
        }
        String[] argv = LaunchPlanJliCoordinator.composeArgv(plan);
        return new JliLaunchRequest(runtimeId, plan.requiredJavaMajor,
                independentlyTrustedLibJliSha256, argv, manifest, null, 0, 0, "auto");
    }

    /** Creates a renderer-capable request with the actual Android window surface. */
    public static JliLaunchRequest prepare(LaunchPlan plan, String runtimeId,
            String independentlyTrustedLibJliSha256, RuntimeDependencyManifest manifest,
            boolean explicitRiskAcknowledgement,
            boolean explicitIndependentTrustMaterialAcknowledgement,
            Surface gameSurface, int surfaceWidth, int surfaceHeight) throws IOException {
        return prepare(plan, runtimeId, independentlyTrustedLibJliSha256, manifest,
                explicitRiskAcknowledgement, explicitIndependentTrustMaterialAcknowledgement,
                gameSurface, surfaceWidth, surfaceHeight, "auto");
    }

    /** Renderer-capable request carrying the user's renderer preference. */
    public static JliLaunchRequest prepare(LaunchPlan plan, String runtimeId,
            String independentlyTrustedLibJliSha256, RuntimeDependencyManifest manifest,
            boolean explicitRiskAcknowledgement,
            boolean explicitIndependentTrustMaterialAcknowledgement,
            Surface gameSurface, int surfaceWidth, int surfaceHeight,
            String rendererId) throws IOException {
        if (gameSurface == null || !gameSurface.isValid()) {
            throw new IOException("A superfície Android do jogo precisa estar válida para iniciar o GLFW.");
        }
        if (surfaceWidth <= 0 || surfaceHeight <= 0 || surfaceWidth > 16384 || surfaceHeight > 16384) {
            throw new IOException("As dimensões da janela GLFW são inválidas.");
        }
        JliLaunchRequest base = prepare(plan, runtimeId, independentlyTrustedLibJliSha256,
                manifest, explicitRiskAcknowledgement, explicitIndependentTrustMaterialAcknowledgement);
        return new JliLaunchRequest(base.runtimeId, base.requiredJavaMajor,
                base.independentlyTrustedLibJliSha256, base.argv, base.manifest,
                gameSurface, surfaceWidth, surfaceHeight,
                rendererId == null ? "auto" : rendererId);
    }

    String consumeForDispatch() throws IOException {
        if (!dispatched.compareAndSet(false, true)) {
            throw new IOException("Esta solicitação JLI já foi despachada.");
        }
        return runtimeId;
    }

    int requiredJavaMajor() { return requiredJavaMajor; }
    String independentlyTrustedLibJliSha256() { return independentlyTrustedLibJliSha256; }
    RuntimeDependencyManifest manifest() { return manifest; }
    String[] copyArgv() { return argv.clone(); }
    Surface gameSurface() { return gameSurface; }
    int surfaceWidth() { return surfaceWidth; }
    int surfaceHeight() { return surfaceHeight; }
    String rendererId() { return rendererId; }
}
