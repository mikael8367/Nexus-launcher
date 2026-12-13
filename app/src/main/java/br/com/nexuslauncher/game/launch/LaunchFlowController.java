package br.com.nexuslauncher.game.launch;

import android.content.Context;
import android.os.Build;
import android.view.Surface;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.nio.charset.Charset;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;
import br.com.nexuslauncher.runtime.AndroidJliLaunchOrchestrator;
import br.com.nexuslauncher.runtime.AndroidJliLaunchService;
import br.com.nexuslauncher.runtime.JliLaunchRequest;
import br.com.nexuslauncher.runtime.JliOutputCapture;
import br.com.nexuslauncher.runtime.JliRuntimeTerminator;
import br.com.nexuslauncher.runtime.RuntimeTrustMaterial;
import br.com.nexuslauncher.game.install.MojoLwjgl2GlfwMetadata;

/**
 * Complete vanilla launch pipeline.
 *
 * <p>Wires together the existing, independently validated components: installed-version
 * artifacts, the runtime registry (selection supplied by the runtime installer),
 * {@link LaunchInvocationPreparer}, {@link JliLaunchRequest} and the isolated
 * {@link AndroidJliLaunchService}. It adds: instance directory preparation, runtime
 * trust-material resolution (manifest inventory + libjli digest), single-flight
 * guarding, cancellation, output capture and a detailed final diagnostics report.
 *
 * <p>It never claims a rendered game: an exit code of 0 proves the dispatch into the
 * isolated JLI process, nothing more. All work runs on the supplied background
 * executor; listener callbacks are delivered on the supplied callback executor.
 */
public final class LaunchFlowController {

    /** Supplies the runtime chosen by the runtime installer for this session. */
    public interface RuntimeSelectionSource {
        RuntimeRegistry.Entry select(int requiredJavaMajor) throws IOException;
    }

    /** Immutable launch inputs owned by the caller. */
    public static final class Inputs {
        public final String versionId;
        public final File gameDirectory;
        public final RuntimeRegistry registry;
        public final RuntimeSelectionSource runtimeSource;
        public final String offlinePlayerName;
        public final String pinnedLibJliSha256;
        public final boolean riskAcknowledged;
        public final boolean trustMaterialAcknowledged;
        public final int memoryMb;
        public final int width;
        public final int height;
        public final Surface gameSurface;
        public final int surfaceWidth;
        public final int surfaceHeight;
        public final String rendererId;

        public Inputs(String versionId, File gameDirectory, RuntimeRegistry registry,
                      RuntimeSelectionSource runtimeSource, String offlinePlayerName,
                      String pinnedLibJliSha256, boolean riskAcknowledged,
                      boolean trustMaterialAcknowledged, int memoryMb, int width, int height) {
            this(versionId, gameDirectory, registry, runtimeSource, offlinePlayerName,
                    pinnedLibJliSha256, riskAcknowledged, trustMaterialAcknowledged,
                    memoryMb, width, height, null, 0, 0);
        }

        public Inputs(String versionId, File gameDirectory, RuntimeRegistry registry,
                      RuntimeSelectionSource runtimeSource, String offlinePlayerName,
                      String pinnedLibJliSha256, boolean riskAcknowledged,
                      boolean trustMaterialAcknowledged, int memoryMb, int width, int height,
                      Surface gameSurface, int surfaceWidth, int surfaceHeight) {
            this(versionId, gameDirectory, registry, runtimeSource, offlinePlayerName,
                    pinnedLibJliSha256, riskAcknowledged, trustMaterialAcknowledged,
                    memoryMb, width, height, gameSurface, surfaceWidth, surfaceHeight, "auto");
        }

        public Inputs(String versionId, File gameDirectory, RuntimeRegistry registry,
                      RuntimeSelectionSource runtimeSource, String offlinePlayerName,
                      String pinnedLibJliSha256, boolean riskAcknowledged,
                      boolean trustMaterialAcknowledged, int memoryMb, int width, int height,
                      Surface gameSurface, int surfaceWidth, int surfaceHeight,
                      String rendererId) {
            if (versionId == null || versionId.trim().length() == 0) {
                throw new IllegalArgumentException("A versão do Minecraft é obrigatória.");
            }
            if (gameDirectory == null) throw new IllegalArgumentException("O diretório do jogo é obrigatório.");
            if (registry == null) throw new IllegalArgumentException("O registro de runtimes é obrigatório.");
            if (runtimeSource == null) throw new IllegalArgumentException("A fonte do runtime é obrigatória.");
            if (offlinePlayerName == null || offlinePlayerName.trim().length() < 3) {
                throw new IllegalArgumentException("Um perfil de jogador é obrigatório.");
            }
            if (memoryMb < 256 || memoryMb > 8192) throw new IllegalArgumentException("Memória fora dos limites.");
            if (width < 1 || width > 16384 || height < 1 || height > 16384) {
                throw new IllegalArgumentException("Resolução fora dos limites.");
            }
            if (gameSurface != null && (!gameSurface.isValid()
                    || surfaceWidth < 1 || surfaceWidth > 16384
                    || surfaceHeight < 1 || surfaceHeight > 16384)) {
                throw new IllegalArgumentException("A superfície Android do jogo está inválida.");
            }
            this.versionId = versionId.trim();
            this.gameDirectory = gameDirectory;
            this.registry = registry;
            this.runtimeSource = runtimeSource;
            this.offlinePlayerName = offlinePlayerName.trim();
            this.pinnedLibJliSha256 = pinnedLibJliSha256;
            this.riskAcknowledged = riskAcknowledged;
            this.trustMaterialAcknowledged = trustMaterialAcknowledged;
            this.memoryMb = memoryMb;
            this.width = width;
            this.height = height;
            this.gameSurface = gameSurface;
            this.surfaceWidth = surfaceWidth;
            this.surfaceHeight = surfaceHeight;
            this.rendererId = (rendererId == null || rendererId.trim().length() == 0)
                    ? "auto" : rendererId.trim();
        }
    }

    /** Progress listener; callbacks arrive on the supplied callback executor. */
    public interface Listener {
        void onStage(String stage);
        void onFinished(LaunchResult result);
        /** Optional input channel, delivered after the isolated GLFW surface is ready. */
        default void onInputReady(AndroidJliLaunchService.InputSender sender) { }
        /** Receives live stdout/stderr lines from the isolated game process. */
        default void onLog(String line) { }
    }

    /** Terminal outcome of one launch attempt; never claims a rendered game. */
    public static final class LaunchResult {
        public final String stage;
        public final boolean cancelled;
        public final Integer jliExitCode;
        public final IOException error;
        public final String diagnostics;
        public final List<String> outputTail;

        LaunchResult(String stage, boolean cancelled, Integer jliExitCode, IOException error,
                     String diagnostics, List<String> outputTail) {
            this.stage = stage;
            this.cancelled = cancelled;
            this.jliExitCode = jliExitCode;
            this.error = error;
            this.diagnostics = diagnostics;
            this.outputTail = outputTail == null
                    ? Collections.<String>emptyList() : Collections.unmodifiableList(outputTail);
        }
    }

    /** Cancellation handle returned to the UI. */
    public interface Handle {
        void cancel();
        boolean isFinished();
    }

    private LaunchFlowController() { }

    /** Starts one launch attempt; refuses a second concurrent attempt (single flight). */
    public static Handle launch(final Context context, final Inputs inputs,
            final Executor background, final Executor callbackExecutor, final Listener listener) {
        if (context == null || inputs == null || background == null
                || callbackExecutor == null || listener == null) {
            throw new IllegalArgumentException("Contexto, entradas, executores e listener são obrigatórios.");
        }
        final AtomicBoolean cancelRequested = new AtomicBoolean(false);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicReference<String> currentStage = new AtomicReference<String>(LaunchDiagnostics.STAGE_FILES);
        final Handle handle = new Handle() {
            @Override public void cancel() { cancelRequested.set(true); }
            @Override public boolean isFinished() { return finished.get(); }
        };
        if (!LaunchSingleFlight.tryClaim()) {
            finished.set(true);
            deliver(callbackExecutor, listener, new LaunchResult(LaunchDiagnostics.STAGE_DISPATCH,
                    false, null, new IOException("Já existe uma inicialização em andamento."),
                    LaunchDiagnostics.describe(LaunchDiagnostics.STAGE_DISPATCH,
                            "Outra inicialização está em andamento; aguarde o término.", null, null, false),
                    null));
            return handle;
        }
        try {
            background.execute(new Runnable() {
            @Override public void run() {
                String stage = currentStage.get();
                try {
                    reportStage(callbackExecutor, listener, stage);
                    LaunchOutcome outcome = runPipeline(context, inputs, cancelRequested, currentStage, callbackExecutor, listener);
                    LaunchSingleFlight.release();
                    finished.set(true);
                    deliver(callbackExecutor, listener, outcome.toResult());
                } catch (LaunchOutcome early) {
                    LaunchSingleFlight.release();
                    finished.set(true);
                    deliver(callbackExecutor, listener, early.toResult());
                } catch (IOException failure) {
                    LaunchSingleFlight.release();
                    finished.set(true);
                    stage = currentStage.get();
                    deliver(callbackExecutor, listener, new LaunchResult(stage, cancelRequested.get(),
                            null, failure, LaunchDiagnostics.describe(stage, failure.getMessage(),
                            null, JliOutputCapture.lastTail(), cancelRequested.get()),
                            JliOutputCapture.lastTail()));
                } catch (RuntimeException unexpected) {
                    LaunchSingleFlight.release();
                    finished.set(true);
                    stage = currentStage.get();
                    IOException wrapped = new IOException("Falha inesperada no fluxo de inicialização.", unexpected);
                    deliver(callbackExecutor, listener, new LaunchResult(stage, cancelRequested.get(),
                            null, wrapped, LaunchDiagnostics.describe(stage, wrapped.getMessage(),
                            null, JliOutputCapture.lastTail(), cancelRequested.get()),
                            JliOutputCapture.lastTail()));
                }
            }
            });
        } catch (RuntimeException rejected) {
            LaunchSingleFlight.release();
            finished.set(true);
            String stage = currentStage.get();
            IOException failure = new IOException("Executor de inicialização indisponível.", rejected);
            deliver(callbackExecutor, listener, new LaunchResult(stage, cancelRequested.get(),
                    null, failure, LaunchDiagnostics.describe(stage, failure.getMessage(),
                    null, JliOutputCapture.lastTail(), cancelRequested.get()), JliOutputCapture.lastTail()));
        }
        return handle;
    }

    private static final class LaunchOutcome extends IOException {
        private final String stage;
        private final boolean cancelled;
        private final Integer jliExitCode;
        private final IOException error;
        private final List<String> outputTail;

        LaunchOutcome(String stage, boolean cancelled, Integer jliExitCode, IOException error) {
            super(error == null ? "despacho concluído" : error.getMessage(), error);
            this.stage = stage;
            this.cancelled = cancelled;
            this.jliExitCode = jliExitCode;
            this.error = error;
            this.outputTail = JliOutputCapture.lastTail();
        }

        LaunchResult toResult() {
            return new LaunchResult(stage, cancelled, jliExitCode, error,
                    LaunchDiagnostics.describe(stage, error == null ? null : error.getMessage(),
                            jliExitCode, outputTail, cancelled),
                    outputTail);
        }
    }

    private static LaunchOutcome cancelled(String stage) {
        return new LaunchOutcome(stage, true, null, new IOException("Inicialização cancelada pelo usuário."));
    }

    private static LaunchOutcome runPipeline(Context context, Inputs inputs,
            AtomicBoolean cancelRequested, AtomicReference<String> currentStage,
            Executor callbackExecutor, Listener listener) throws IOException, LaunchOutcome {
        // The renderer path is surface-backed. Never dispatch a JVM request without the
        // Activity-owned Surface that the isolated GLFW process will acquire.
        if (inputs.gameSurface == null || !inputs.gameSurface.isValid()
                || inputs.surfaceWidth <= 0 || inputs.surfaceHeight <= 0) {
            throw new IOException("A janela Android do Minecraft não foi criada ou já foi destruída.");
        }

        // 1) Installed artifacts (instance directories).
        File gameDirectory = new File(inputs.gameDirectory.getPath()).getAbsoluteFile();
        File versions = requireDirectory(new File(gameDirectory, "versions"));
        File officialVersionJson = new File(versions,
                inputs.versionId + File.separator + inputs.versionId + ".json");
        if (!officialVersionJson.isFile()) {
            throw new IOException("A versão " + inputs.versionId + " não está instalada (JSON da versão ausente).");
        }
        // Use the launch-only Mojo overlay only when its SHA-1 still matches the official JSON.
        File versionJson = MojoLwjgl2GlfwMetadata.selectForLaunch(officialVersionJson, inputs.versionId);
        File libraries = requireDirectory(new File(gameDirectory, "libraries"));
        File assets = requireDirectory(new File(gameDirectory, "assets"));
        if (!gameDirectory.isDirectory() && !gameDirectory.mkdirs()) {
            throw new IOException("Não foi possível preparar o diretório da instância.");
        }
        File natives = new File(gameDirectory, "natives");
        if (!natives.isDirectory() && !natives.mkdirs()) {
            throw new IOException("Não foi possível preparar o diretório de nativos da instância.");
        }
        if (cancelRequested.get()) throw cancelled(LaunchDiagnostics.STAGE_FILES);

        // 2) Runtime selection supplied by the runtime installer (IA 1).
        String stage = LaunchDiagnostics.STAGE_RUNTIME;
        currentStage.set(stage);
        reportStage(callbackExecutor, listener, stage);
        int requiredJavaMajor = readRequiredJavaMajor(versionJson);
        RuntimeRegistry.Entry entry = inputs.runtimeSource.select(requiredJavaMajor);
        if (entry == null || !entry.validatedForUse || !entry.deviceCompatible) {
            throw new IOException("O runtime selecionado não está validado para uso neste dispositivo.");
        }
        File javaExecutable = new File(entry.javaHome, "bin/java");
        if (cancelRequested.get()) throw cancelled(stage);

        // 3) Resolve trust from the pinned Pojav archive and this session's Keystore receipt.
        RuntimeTrustMaterial.PinnedMaterial trust =
                RuntimeTrustMaterial.capturePinnedMaterial(entry);
        if (inputs.pinnedLibJliSha256 != null
                && !inputs.pinnedLibJliSha256.equalsIgnoreCase(trust.libJliSha256)) {
            throw new IOException("O SHA-256 externo de libjli não corresponde ao runtime fixado.");
        }
        RuntimeDependencyManifest manifest = trust.manifest;
        String trustedLibJli = trust.libJliSha256;
        if (cancelRequested.get()) throw cancelled(stage);

        // 4) Extract only metadata-pinned ARM64 natives before preparing the invocation.
        LaunchInvocationPreparer.Request request = new LaunchInvocationPreparer.Request(
                versionJson, versions, libraries, assets, gameDirectory, natives,
                new LaunchInvocationPreparer.RuntimeInfo(javaExecutable, entry.javaMajor, true),
                new LaunchInvocationPreparer.Platform("linux", "aarch64",
                        "Android-" + (Build.VERSION.RELEASE == null ? "unknown" : Build.VERSION.RELEASE),
                        "64", ":"),
                offlineIdentity(inputs.offlinePlayerName),
                Collections.<String, Boolean>emptyMap(),
                Collections.<File>emptyList(),
                inputs.memoryMb, inputs.width, inputs.height, "release",
                new File(context.getApplicationInfo().nativeLibraryDir), context.getCacheDir());
        stage = LaunchDiagnostics.STAGE_NATIVES;
        currentStage.set(stage);
        reportStage(callbackExecutor, listener, stage);
        LaunchInvocationPreparer.NativeExtractionResult nativeResult =
                LaunchInvocationPreparer.extractNatives(request);
        if (cancelRequested.get()) throw cancelled(stage);

        // 5) Build the plan with the actual extracted native file list.
        stage = LaunchDiagnostics.STAGE_PLAN;
        currentStage.set(stage);
        reportStage(callbackExecutor, listener, stage);
        final LaunchPlan plan = LaunchInvocationPreparer.prepare(request.withNativeExtraction(nativeResult));
        if (cancelRequested.get()) throw cancelled(stage);

        // 6) One-shot gated handoff and dispatch into the isolated JLI process.
        stage = LaunchDiagnostics.STAGE_DISPATCH;
        currentStage.set(stage);
        reportStage(callbackExecutor, listener, stage);
        JliLaunchRequest jliRequest = JliLaunchRequest.prepare(plan, entry.id, trustedLibJli,
                manifest, inputs.riskAcknowledged, inputs.trustMaterialAcknowledged,
                inputs.gameSurface, inputs.surfaceWidth, inputs.surfaceHeight, inputs.rendererId);
        JliOutputCapture.clearTail();
        final Integer[] exitCode = new Integer[] { null };
        final IOException[] failure = new IOException[] { null };
        final CountDownLatch completed = new CountDownLatch(1);
        try {
            AndroidJliLaunchOrchestrator.launch(context.getApplicationContext(), inputs.registry,
                    jliRequest, callbackExecutor, new AndroidJliLaunchService.Callback() {
                        @Override public void onInputReady(AndroidJliLaunchService.InputSender sender) {
                            // AndroidJliLaunchService already delivers callbacks on callbackExecutor.
                            listener.onInputReady(sender);
                        }

                        @Override public void onLog(String line) {
                            listener.onLog(line);
                        }

                        @Override public void onComplete(Integer jliExitCode, IOException error) {
                            exitCode[0] = jliExitCode;
                            failure[0] = error;
                            completed.countDown();
                        }
                    });
        } catch (IOException preflightRefusal) {
            throw new LaunchOutcome(stage, false, null, preflightRefusal);
        }
        // Cancellation after dispatch terminates the isolated JLI process; its binder death
        // completes the callback, so the wait always ends.
        try {
            while (!completed.await(200, TimeUnit.MILLISECONDS)) {
                if (cancelRequested.get()) JliRuntimeTerminator.terminate(context);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            JliRuntimeTerminator.terminate(context);
            throw cancelled(stage);
        }
        return new LaunchOutcome(stage, cancelRequested.get(), exitCode[0], failure[0]); // error is null on a clean dispatch
    }

    private static LaunchInvocationPreparer.Identity offlineIdentity(String playerName) {
        String uuid = LaunchInvocationPreparer.Identity.offlineUuid(playerName);
        return new LaunchInvocationPreparer.Identity(playerName, uuid, "0", "legacy", null, null);
    }

    /** Reads javaVersion.majorVersion from the installed version JSON; defaults to 8. */
    private static int readRequiredJavaMajor(File versionJson) throws IOException {
        JSONObject version = readJson(versionJson);
        JSONObject java = version == null ? null : version.optJSONObject("javaVersion");
        int major = java == null ? 8 : java.optInt("majorVersion", 8);
        if (major != 8 && major != 17 && major != 21 && major != 25) {
            throw new IOException("A versão exige Java " + major + ", que não é suportado pelo runtime Android.");
        }
        return major;
    }

    private static JSONObject readJson(File file) throws IOException {
        InputStream input = new FileInputStream(file);
        try {
            StringBuilder builder = new StringBuilder();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                builder.append(new String(buffer, 0, count, Charset.forName("UTF-8")));
            }
            try {
                return new JSONObject(builder.toString());
            } catch (org.json.JSONException malformed) {
                throw new IOException("O JSON da versão instalada é inválido.", malformed);
            }
        } finally {
            input.close();
        }
    }

    private static File requireDirectory(File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Diretório da instância ausente: " + directory.getName());
        }
        return directory;
    }

    private static void reportStage(Executor callbackExecutor, final Listener listener, final String stage) {
        try {
            callbackExecutor.execute(new Runnable() {
                @Override public void run() {
                    try { listener.onStage(stage); } catch (RuntimeException ignored) { }
                }
            });
        } catch (RuntimeException rejected) {
            // A shutdown executor must not abort the pipeline for a progress callback.
        }
    }

    private static void deliver(Executor callbackExecutor, final Listener listener, final LaunchResult result) {
        try {
            callbackExecutor.execute(new Runnable() {
                @Override public void run() {
                    try { listener.onFinished(result); } catch (RuntimeException ignored) { }
                }
            });
        } catch (RuntimeException rejected) {
            // Fall back to direct delivery so the terminal result is never lost.
            listener.onFinished(result);
        }
    }
}
