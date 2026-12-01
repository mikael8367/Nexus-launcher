package br.com.nexuslauncher.runtime;

import android.content.Context;

import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

import java.io.IOException;
import java.util.concurrent.Executor;

/**
 * Actionable, one-shot entry point from a prepared JLI request to the real isolated Android service.
 * Deliberately not connected to the Play button: an app-owned confirmation UI and independently
 * provisioned trust material must exist before a caller can prepare and dispatch a request.
 */
public final class AndroidJliLaunchOrchestrator {
    private AndroidJliLaunchOrchestrator() { }

    /**
     * Dispatches a request created with explicit risk acknowledgement. The service repeats the
     * registry, ABI, manifest, libjli hash, canonical-path and argument preflights before binding.
     * The request can be dispatched once only; no runtime or JAR is launched by this adapter.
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
                request.copyArgv(), request.manifest(), true, callbackExecutor, callback);
    }
}
