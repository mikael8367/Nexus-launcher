package br.com.nexuslauncher.runtime;

import android.content.Context;

import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

import java.io.IOException;
import java.util.concurrent.Executor;

/**
 * One-shot entry point from LaunchFlowController to the real isolated Android JLI service.
 * LaunchFlowController calls this only after runtime, trust and native-stack gates pass. The
 * current AndroidNativeLaunchGate intentionally remains closed until Android ARM64 game natives
 * and their device-side load checks are integrated; this orchestrator does not bypass that gate.
 */
public final class AndroidJliLaunchOrchestrator {
    private AndroidJliLaunchOrchestrator() { }

    /**
     * Dispatches a request created with explicit risk acknowledgement. The service repeats the
     * registry, ABI, manifest, library hash, canonical-path and argument preflights before binding.
     * The request can be dispatched once only. The isolated service calls JLI_Launch with the
     * Minecraft LaunchPlan argument vector; real rendering still depends on the separate native gate.
     */
    public static void launch(Context context, RuntimeRegistry registry, JliLaunchRequest request,
            Executor callbackExecutor, AndroidJliLaunchService.Callback callback) throws IOException {
        if (context == null || registry == null || request == null
                || callbackExecutor == null || callback == null) {
            throw new IllegalArgumentException("Contexto, registro, solicitação e callback são obrigatórios.");
        }
        String runtimeId = request.consumeForDispatch();
        AndroidJliLaunchService.launch(context, registry, runtimeId,
                request.requiredJavaMajor(), request.independentlyTrustedLibJliSha256(),
                request.copyArgv(), request.manifest(), request.gameSurface(),
                request.surfaceWidth(), request.surfaceHeight(), request.rendererId(),
                true, callbackExecutor, callback);
    }
}
