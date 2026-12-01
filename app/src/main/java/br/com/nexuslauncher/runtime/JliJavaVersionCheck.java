package br.com.nexuslauncher.runtime;

import android.content.Context;

import java.io.IOException;
import java.util.concurrent.Executor;

import br.com.nexuslauncher.game.launch.JavaVersionOutput;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

/**
 * Real runtime verification on Android: dispatches argv [bin/java, -version]
 * through the isolated JLI service and reports the captured output and exit code.
 *
 * <p>This is the strongest in-app check that a runtime actually starts on this
 * device. It still does not prove game rendering, and it requires a runtime
 * registered by a verified install in this session.
 *
 * <p>Must be called off the main thread (the service binds from the caller thread).
 */
public final class JliJavaVersionCheck {

    /** Receives the outcome on the supplied callback executor. */
    public interface Listener {
        void onComplete(JavaVersionOutput result);
    }

    private JliJavaVersionCheck() { }

    public static void run(Context context, RuntimeRegistry registry, RuntimeRegistry.Entry entry,
                           Executor callbackExecutor, final Listener listener) throws IOException {
        if (context == null || registry == null || entry == null
                || callbackExecutor == null || listener == null) {
            throw new IllegalArgumentException("Contexto, registro, runtime, executor e listener são obrigatórios.");
        }
        if (!entry.validatedForUse || !entry.deviceCompatible) {
            throw new IOException("Somente um runtime verificado nesta sessão pode ser testado.");
        }
        RuntimeTrustMaterial.captureManifest(entry); // fail closed before binding the service
        String digest = RuntimeTrustMaterial.libJliDigest(entry.javaHome);
        String[] argv = { entry.getJavaExecutablePath(), "-version" };
        JliOutputCapture.clearTail();
        AndroidJliLaunchService.launch(context, registry, entry.id, entry.javaMajor, digest, argv,
                RuntimeTrustMaterial.captureManifest(entry), true, callbackExecutor,
                new AndroidJliLaunchService.Callback() {
                    @Override public void onComplete(Integer jliExitCode, IOException error) {
                        listener.onComplete(JavaVersionOutput.parse(JliOutputCapture.lastTail(), jliExitCode, error));
                    }
                });
    }
}
