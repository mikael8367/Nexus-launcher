package br.com.nexuslauncher.runtime;

import android.app.ActivityManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.system.ErrnoException;
import android.system.Os;
import android.view.MotionEvent;
import android.view.Surface;

import br.com.nexuslauncher.graphics.AndroidGlfwRuntime;
import br.com.nexuslauncher.graphics.RendererBackend;

import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opt-in remote-process adapter for the risky JLI_Launch call. Its process is deliberately
 * separate from the launcher UI: a runtime calling exit() can kill this service process, not the
 * launcher UI process. LaunchFlowController dispatches here only after all fail-closed launch gates pass.
 */
public final class AndroidJliLaunchService extends Service {
    private static final int MSG_LAUNCH = 1;
    private static final int MSG_RESULT = 2;
    private static final int MSG_INPUT_READY = 3;
    private static final int MSG_TOUCH = 4;
    private static final int MSG_LOG = 5;
    private static final int MSG_KEY = 6;
    private static final int MSG_SURFACE_UPDATED = 7;
    private static final String KEY_HOME = "home";
    private static final String KEY_LIBJLI = "libjli";
    private static final String KEY_DIGEST = "digest";
    private static final String KEY_LIBJVM = "libjvm";
    private static final String KEY_JVM_DIGEST = "jvm_digest";
    private static final String KEY_GAME_SURFACE = "game_surface";
    private static final String KEY_RENDERER = "renderer_id";
    private static final String KEY_SURFACE_WIDTH = "surface_width";
    private static final String KEY_SURFACE_HEIGHT = "surface_height";
    private static final String KEY_TOUCH_ACTION = "touch_action";
    private static final String KEY_TOUCH_X = "touch_x";
    private static final String KEY_TOUCH_Y = "touch_y";
    private static final String KEY_LOG_LINE = "log_line";
    private static final String KEY_KEY_CODE = "key_code";
    private static final String KEY_KEY_CHAR = "key_char";
    private static final String KEY_KEY_META = "key_meta";
    private static final String KEY_ARGV = "argv";
    private static final String KEY_EXPLICIT_OPT_IN = "explicit_opt_in";
    private static final long CONNECTION_TIMEOUT_MILLIS = 30000L;
    private HandlerThread workerThread;
    private HandlerThread inputThread;
    private Handler launchHandler;
    private Messenger serviceMessenger;
    private final AtomicBoolean launchClaimed = new AtomicBoolean(false);
    // Keep the verified libjvm mapping alive for the lifetime of this one-shot service process.
    private static volatile AndroidJvmLibraryProbe.ProbeSession retainedJvmSession;

    /** Launch is disabled unless the caller explicitly passes allowRiskOfProcessExit=true. */
    public static void launch(Context context, RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, String independentlyTrustedLibJliSha256, String[] argv,
            boolean allowRiskOfProcessExit, Executor callbackExecutor, Callback callback) throws IOException {
        launch(context, registry, runtimeId, requiredJavaMajor, independentlyTrustedLibJliSha256,
                argv, null, allowRiskOfProcessExit, callbackExecutor, callback);
    }

    /** The caller supplies an independently sourced manifest; a matching inventory does not
     * authenticate its provenance or prove that Android execution is safe. */
    public static void launch(Context context, RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, String independentlyTrustedLibJliSha256, String[] argv,
            RuntimeDependencyManifest manifest, boolean allowRiskOfProcessExit,
            Executor callbackExecutor, Callback callback) throws IOException {
        launch(context, registry, runtimeId, requiredJavaMajor, independentlyTrustedLibJliSha256,
                argv, manifest, null, 0, 0, allowRiskOfProcessExit, callbackExecutor, callback);
    }

    /** Renderer-capable request (default renderer). A valid Android Surface is mandatory. */
    public static void launch(Context context, RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, String independentlyTrustedLibJliSha256, String[] argv,
            RuntimeDependencyManifest manifest, Surface gameSurface, int surfaceWidth, int surfaceHeight,
            boolean allowRiskOfProcessExit, Executor callbackExecutor, Callback callback) throws IOException {
        launch(context, registry, runtimeId, requiredJavaMajor, independentlyTrustedLibJliSha256,
                argv, manifest, gameSurface, surfaceWidth, surfaceHeight, RendererBackend.AUTO,
                allowRiskOfProcessExit, callbackExecutor, callback);
    }

    /** Renderer-capable request with an explicit renderer preference. */
    public static void launch(Context context, RuntimeRegistry registry, String runtimeId,
            int requiredJavaMajor, String independentlyTrustedLibJliSha256, String[] argv,
            RuntimeDependencyManifest manifest, Surface gameSurface, int surfaceWidth, int surfaceHeight,
            String rendererId,
            boolean allowRiskOfProcessExit, Executor callbackExecutor, Callback callback) throws IOException {
        if (context == null || registry == null || callbackExecutor == null || callback == null) {
            throw new IllegalArgumentException("Context, registry e callback são obrigatórios.");
        }
        boolean runtimeVersionProbe = isRuntimeVersionProbe(argv);
        if (runtimeVersionProbe) {
            if (gameSurface != null || surfaceWidth != 0 || surfaceHeight != 0) {
                throw new IOException("O diagnóstico Java -version não aceita uma Surface de jogo.");
            }
        } else if (gameSurface == null || !gameSurface.isValid()
                || surfaceWidth <= 0 || surfaceHeight <= 0
                || surfaceWidth > 16384 || surfaceHeight > 16384) {
            throw new IOException("A inicialização do Minecraft exige uma Surface Android válida.");
        }
        if (!allowRiskOfProcessExit) throw new IOException("JLI_Launch está desativado por padrão.");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("O pré-voo do runtime precisa ser iniciado fora da thread principal.");
        }
        if (Build.VERSION.SDK_INT < 23 || !Arm64Support.deviceSupportsArm64()) {
            throw new IOException("A execução JLI exige Android API 23+ e arm64-v8a.");
        }
        if (requiredJavaMajor != 8 && requiredJavaMajor != 17 && requiredJavaMajor != 21
                && requiredJavaMajor != 25) {
            throw new IOException("É necessário selecionar um runtime Android ARM64 verificado.");
        }
        if (!runtimeVersionProbe) {
            // Fail fast in this process too: never bind when the selected renderer's
            // libraries are not packaged in the APK.
            Context rendererContext = context.getApplicationContext();
            if (rendererContext == null) rendererContext = context;
            RendererBackend.Plan plan = RendererBackend.resolve(rendererId,
                    new File(rendererContext.getApplicationInfo().nativeLibraryDir));
            if (plan.isBlocked()) throw new IOException(plan.blockedReason);
        }
        // Fail closed before binding: only a registered runtime that passes the ELF/tree preflight
        // can reach the isolated process. The report's actual libjli path handles JDK/JRE layouts.
        RegisteredJliLaunchGate.LaunchSpec request = RegisteredJliLaunchGate.prepare(registry,
                runtimeId, requiredJavaMajor, independentlyTrustedLibJliSha256, argv, manifest);
        JliLaunchBridge.validate(request.libJli, request.digest, request.argv);
        File home = request.home;
        Context appContext = context.getApplicationContext();
        if (appContext == null) appContext = context;
        File appFiles = appContext.getFilesDir().getCanonicalFile();
        String prefix = appFiles.getPath() + File.separator;
        if (!home.getPath().startsWith(prefix)) {
            throw new IOException("O runtime precisa estar no armazenamento privado do aplicativo.");
        }
        final RequestConnection connection = new RequestConnection(appContext, callbackExecutor, callback);
        // Prepare all parcel/callback state before binding, so setup failures cannot leak a bound
        // service. The connection serializes bind completion against onServiceConnected().
        connection.setRequest(home, request.libJli, request.digest,
                request.libJvm, request.libJvmDigest, request.argv,
                gameSurface, surfaceWidth, surfaceHeight, rendererId);
        Intent intent = new Intent(appContext, AndroidJliLaunchService.class);
        final boolean bound;
        try {
            bound = connection.bind(intent);
        } catch (RuntimeException bindFailure) {
            throw new IOException("Não foi possível iniciar o processo isolado de JLI.");
        }
        if (!bound) throw new IOException("Não foi possível iniciar o processo isolado de JLI.");
    }

    @Override public void onCreate() {
        super.onCreate();
        // Keep the JLI call on its dedicated worker, as in the previous pipeline.
        // A separate IPC thread remains responsive while JLI_Launch blocks.
        workerThread = new HandlerThread("nexus-jli-worker");
        workerThread.start();
        launchHandler = new Handler(workerThread.getLooper());
        inputThread = new HandlerThread("nexus-jli-ipc");
        inputThread.start();
        serviceMessenger = new Messenger(new Handler(inputThread.getLooper()) {
            @Override public void handleMessage(Message message) {
                if (message.what == MSG_LAUNCH) {
                    final Message launchMessage = Message.obtain(message);
                    if (!launchHandler.post(new Runnable() {
                        @Override public void run() { handleLaunch(launchMessage); }
                    })) {
                        sendResult(message.replyTo, -1, true);
                    }
                    return;
                }
                if (message.what == MSG_TOUCH) {
                    handleTouch(message);
                    return;
                }
                if (message.what == MSG_KEY) {
                    handleKey(message);
                    return;
                }
                if (message.what == MSG_SURFACE_UPDATED) {
                    handleSurfaceUpdated(message);
                    return;
                }
                super.handleMessage(message);
            }
        });
    }

    @Override public IBinder onBind(Intent intent) { return serviceMessenger.getBinder(); }

    private void handleLaunch(Message message) {
        Messenger reply = message.replyTo;
        Bundle data = message.getData();
        if (reply == null || data == null || !data.getBoolean(KEY_EXPLICIT_OPT_IN, false)
                || Build.VERSION.SDK_INT < 23 || !Arm64Support.deviceSupportsArm64()
                || !isDedicatedServiceProcess() || !launchClaimed.compareAndSet(false, true)) {
            sendResult(reply, -1, true);
            stopSelf();
            return;
        }
        try {
            String requestedHome = data.getString(KEY_HOME, "");
            File home = new File(requestedHome).getCanonicalFile();
            String requestedJli = data.getString(KEY_LIBJLI, "");
            File jli = new File(requestedJli).getCanonicalFile();
            String requestedJvm = data.getString(KEY_LIBJVM, "");
            File jvm = new File(requestedJvm).getCanonicalFile();
            File files = getFilesDir().getCanonicalFile();
            File javaPath = new File(home, "bin/java").getAbsoluteFile();
            File java = javaPath.getCanonicalFile();
            if (!home.getPath().equals(requestedHome)
                    || !home.getPath().startsWith(files.getPath() + File.separator)
                    || !javaPath.equals(java) || !java.isFile() || !java.canExecute()
                    || !jli.getPath().equals(requestedJli) || !isInside(home, jli)
                    || !"libjli.so".equals(jli.getName()) || !jli.isFile() || !jli.canRead()
                    || !jvm.getPath().equals(requestedJvm) || !isInside(home, jvm)
                    || !"libjvm.so".equals(jvm.getName()) || !jvm.isFile() || !jvm.canRead()) {
                sendResult(reply, -1, true);
                stopSelf();
                return;
            }
            ArrayList<String> values = data.getStringArrayList(KEY_ARGV);
            Surface gameSurface = data.getParcelable(KEY_GAME_SURFACE);
            int surfaceWidth = data.getInt(KEY_SURFACE_WIDTH, 0);
            int surfaceHeight = data.getInt(KEY_SURFACE_HEIGHT, 0);
            String rendererId = data.getString(KEY_RENDERER, "auto");
            if (values == null || values.isEmpty()) {
                sendResult(reply, -1, true); stopSelf(); return;
            }
            String[] argv = values.toArray(new String[values.size()]);
            boolean runtimeVersionProbe = isRuntimeVersionProbe(argv, java.getPath());
            boolean validGameSurface = gameSurface != null && gameSurface.isValid()
                    && surfaceWidth > 0 && surfaceHeight > 0
                    && surfaceWidth <= 16384 && surfaceHeight <= 16384;
            boolean surfaceStateMatchesRequest = runtimeVersionProbe
                    ? gameSurface == null && surfaceWidth == 0 && surfaceHeight == 0
                    : validGameSurface;
            if (!java.getPath().equals(values.get(0)) || !surfaceStateMatchesRequest) {
                sendResult(reply, -1, true); stopSelf(); return;
            }
            // Validate and load the exact registered libjvm in this isolated service process.
            // JLI_Launch below owns VM creation; this is not a second JNI_CreateJavaVM call.
            if (retainedJvmSession != null) {
                throw new IOException("Este processo JLI já carregou uma JVM.");
            }
            String runtimeLibraryPath = AndroidRuntimeLibraryPath.compose(home,
                    new File(getApplicationInfo().nativeLibraryDir));
            AndroidJvmLibraryProbe.configureLibrarySearchPath(runtimeLibraryPath, Build.VERSION.SDK_INT);
            if (!runtimeVersionProbe) {
                configureGameProcessEnvironment(home, argv, runtimeLibraryPath);
            }
            AndroidJvmLibraryProbe.ProbeSession verifiedJvm =
                    AndroidJvmLibraryProbe.loadValidatedLibrary(jvm, data.getString(KEY_JVM_DIGEST));
            if (!verifiedJvm.isOpen()) throw new IOException("libjvm não permaneceu carregada.");
            retainedJvmSession = verifiedJvm;

            // The launched JVM inherits this process's stdout/stderr; tee both into a
            // bounded log so the launcher can diagnose real game output and report the
            // last lines in its final diagnostics. Capture is stopped in all paths.
            JliOutputCapture.clearTail();
            JliOutputCapture.start(new File(getFilesDir(), "jli-launch-output.log"));
            if (!runtimeVersionProbe) {
                JliOutputCapture.setLineListener(new JliOutputCapture.LineListener() {
                    @Override public void onLine(String line) { sendLog(reply, line); }
                });
            }
            int result;
            try {
                if (!runtimeVersionProbe) {
                    sendLog(reply, "[Nexus natives] Preparando EGL (" + rendererId + ") e a superfície Android.");
                    AndroidGlfwRuntime.prepare(this, gameSurface, surfaceWidth, surfaceHeight, rendererId);
                    sendLog(reply, "[Nexus natives] Ponte JNI GLFW e superfície Android preparadas.");
                    // Validate the actual ARM64 payload inside :jli_runtime, not in the UI process.
                    // glfwInit() itself is invoked later by Minecraft's LWJGL startup, after JLI_Launch.
                    sendLog(reply, "[Nexus natives] Carregando LWJGL 2 e testando o dispositivo OpenAL.");
                    br.com.nexuslauncher.game.launch.AndroidNativeLaunchGate.verifyInProcess(
                            new File(getApplicationInfo().nativeLibraryDir), rendererId);
                    br.com.nexuslauncher.game.launch.AndroidNativeLaunchGate.requireReady();
                    sendInputReady(reply);
                    sendLog(reply, "[Nexus natives] Pré-requisitos nativos aprovados; iniciando a JVM.");
                }
                result = JliLaunchBridge.launch(jli, data.getString(KEY_DIGEST), argv);
            } finally {
                try {
                    if (!runtimeVersionProbe) AndroidGlfwRuntime.surfaceDestroyed();
                } finally {
                    if (!runtimeVersionProbe) {
                        br.com.nexuslauncher.game.launch.AndroidNativeLaunchGate.invalidate();
                    }
                    JliOutputCapture.stop();
                }
            }
            sendResult(reply, result, false);
        } catch (IOException | RuntimeException | LinkageError failure) {
            // Gate messages in this pipeline are curated, single-line status strings (library
            // or property names, never tokens); forwarding them to the on-device session log
            // is what makes a failed dispatch diagnosable. Keep it bounded and single-line.
            String detail = failure.getMessage();
            if (detail != null) {
                detail = detail.replace('\n', ' ').replace('\r', ' ').trim();
                if (detail.length() > 300) detail = detail.substring(0, 300) + "…";
                if (detail.length() == 0) detail = null;
            }
            sendLog(reply, "[Nexus launch] Preparação interrompida antes do JLI: "
                    + failure.getClass().getSimpleName()
                    + (detail == null ? "." : ": " + detail));
            sendResult(reply, -1, true);
        }
        stopSelf();
    }

    /**
     * Mirrors the Android runtime environment used by Mojo's JavaRunner. Paths are not accepted
     * from arbitrary UI input: they must resolve to this app's registered runtime, game folder
     * and cache directory before the process working directory or environment is changed.
     */
    private void configureGameProcessEnvironment(File runtimeHome, String[] argv,
            String runtimeLibraryPath) throws IOException {
        File files = getFilesDir().getCanonicalFile();
        File expectedGame = new File(files, "minecraft").getCanonicalFile();
        File game = canonicalArgumentDirectory(argv, "user.dir");
        File userHome = canonicalArgumentDirectory(argv, "user.home");
        File javaHome = canonicalArgumentDirectory(argv, "java.home");
        File temporary = canonicalArgumentDirectory(argv, "java.io.tmpdir");
        File cache = getCacheDir().getCanonicalFile();

        if (!runtimeHome.getCanonicalFile().equals(javaHome)
                || !expectedGame.equals(game) || !expectedGame.equals(userHome)
                || !cache.equals(temporary) || !game.isDirectory() || !cache.isDirectory()) {
            throw new IOException("As propriedades de diretório da JVM não correspondem aos caminhos privados verificados.");
        }
        File bin = new File(runtimeHome, "bin").getCanonicalFile();
        if (!isInside(runtimeHome.getCanonicalFile(), bin) || !bin.isDirectory()) {
            throw new IOException("O diretório bin do runtime não é válido.");
        }
        try {
            JliLaunchBridge.changeWorkingDirectory(game);
            Os.setenv("JAVA_HOME", runtimeHome.getCanonicalPath(), true);
            Os.setenv("HOME", game.getPath(), true);
            Os.setenv("TMPDIR", cache.getPath(), true);
            Os.setenv("PATH", bin.getPath() + ":/system/bin:/system/xbin", true);
            Os.setenv("LD_LIBRARY_PATH", runtimeLibraryPath, true);
            Os.setenv("ALSOFT_DRIVERS", "opensl", true);
        } catch (ErrnoException failure) {
            throw new IOException("Não foi possível configurar o ambiente Android do processo Minecraft.", failure);
        }
    }

    private static File canonicalArgumentDirectory(String[] argv, String property) throws IOException {
        String prefix = "-D" + property + "=";
        String value = null;
        for (String argument : argv) {
            if (argument != null && argument.startsWith(prefix)) {
                if (value != null) throw new IOException("Propriedade de diretório duplicada: " + property);
                value = argument.substring(prefix.length());
            }
        }
        if (value == null || value.length() == 0) {
            throw new IOException("Propriedade de diretório ausente: " + property);
        }
        File requested = new File(value);
        File canonical = requested.getCanonicalFile();
        if (!requested.isAbsolute() || !requested.getAbsoluteFile().equals(canonical)
                || !canonical.isDirectory()) {
            throw new IOException("Propriedade de diretório não canônica: " + property);
        }
        return canonical;
    }

    private void handleTouch(Message message) {
        if (!AndroidGlfwRuntime.isPrepared() || message == null) return;
        Bundle data = message.getData();
        if (data == null) return;
        int action = data.getInt(KEY_TOUCH_ACTION, -1);
        float x = data.getFloat(KEY_TOUCH_X, Float.NaN);
        float y = data.getFloat(KEY_TOUCH_Y, Float.NaN);
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) return;
        if (Float.isNaN(x) || Float.isInfinite(x) || Float.isNaN(y) || Float.isInfinite(y)
                || x < 0f || y < 0f || x > 16384f || y > 16384f) return;
        AndroidGlfwRuntime.sendTouch(action, x, y);
    }

    private void handleKey(Message message) {
        if (!AndroidGlfwRuntime.isPrepared() || message == null) return;
        Bundle data = message.getData();
        if (data == null) return;
        int keyCode = data.getInt(KEY_KEY_CODE, 0);
        int unicodeChar = data.getInt(KEY_KEY_CHAR, 0);
        int metaState = data.getInt(KEY_KEY_META, 0);
        if (keyCode <= 0 || keyCode > 400 || unicodeChar < 0 || unicodeChar > Character.MAX_VALUE) return;
        // Send a complete tap (down + up) so no modifier or key can remain stuck.
        AndroidGlfwRuntime.sendKey(keyCode, 1, metaState, unicodeChar);
        AndroidGlfwRuntime.sendKey(keyCode, 0, metaState, 0);
    }

    private void handleSurfaceUpdated(Message message) {
        if (!AndroidGlfwRuntime.isPrepared() || message == null) return;
        Bundle data = message.getData();
        if (data == null) return;
        int width = data.getInt(KEY_SURFACE_WIDTH, 0);
        int height = data.getInt(KEY_SURFACE_HEIGHT, 0);
        try {
            AndroidGlfwRuntime.surfaceUpdated(width, height);
        } catch (IOException ignored) {
            // A stale resize after surface teardown is harmless; the next Surface will be fresh.
        }
    }

    private static void sendLog(Messenger target, String line) {
        if (target == null || line == null || line.length() == 0) return;
        Message message = Message.obtain(null, MSG_LOG);
        Bundle data = new Bundle();
        data.putString(KEY_LOG_LINE, line.length() > 3500 ? line.substring(0, 3500) : line);
        message.setData(data);
        try { target.send(message); }
        catch (RemoteException | RuntimeException ignored) { }
    }

    private static void sendInputReady(Messenger target) {
        if (target == null) return;
        try { target.send(Message.obtain(null, MSG_INPUT_READY)); }
        catch (RemoteException | RuntimeException ignored) { }
    }

    /** Only the exact non-game Java diagnostic command is permitted without a game Surface. */
    private static boolean isRuntimeVersionProbe(String[] argv) {
        return argv != null && argv.length == 2 && "-version".equals(argv[1]);
    }

    static boolean isRuntimeVersionProbe(String[] argv, String expectedJavaPath) {
        return expectedJavaPath != null && isRuntimeVersionProbe(argv)
                && expectedJavaPath.equals(argv[0]);
    }

    private static boolean isInside(File root, File child) {
        String rootPath = root.getPath();
        String childPath = child.getPath();
        return childPath.startsWith(rootPath.endsWith(File.separator)
                ? rootPath : rootPath + File.separator);
    }

    private boolean isDedicatedServiceProcess() {
        try {
            ActivityManager manager = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (manager == null) return false;
            List<ActivityManager.RunningAppProcessInfo> processes = manager.getRunningAppProcesses();
            if (processes == null) return false;
            String expected = getPackageName() + ":jli_runtime";
            for (ActivityManager.RunningAppProcessInfo process : processes) {
                if (process != null && process.pid == android.os.Process.myPid()) {
                    return expected.equals(process.processName);
                }
            }
        } catch (SecurityException unavailable) {
            return false;
        }
        return false;
    }

    private static void sendResult(Messenger target, int result, boolean failure) {
        if (target == null) return;
        try { target.send(Message.obtain(null, MSG_RESULT, result, failure ? 1 : 0)); }
        catch (RemoteException | RuntimeException ignored) { }
    }

    @Override public void onDestroy() {
        if (inputThread != null) inputThread.quitSafely();
        if (workerThread != null) workerThread.quitSafely();
        super.onDestroy();
    }

    public interface InputSender {
        /** Sends one Android MotionEvent action and its absolute game-window coordinates. */
        void sendTouch(int action, float x, float y);
        /** Sends one momentary Android key press through GLFW. */
        void sendKey(int androidKeyCode, int unicodeChar, int metaState);
        /** Notifies GLFW that the SurfaceHolder buffer dimensions changed. */
        void updateSurface(int width, int height);
    }

    public interface Callback {
        void onComplete(Integer jliExitCode, IOException error);
        default void onInputReady(InputSender sender) { }
        default void onLog(String line) { }
    }

    private static final class RequestConnection implements ServiceConnection {
        private final Context context;
        private final Executor callbackExecutor;
        private final Callback callback;
        private final AtomicBoolean completed = new AtomicBoolean(false);
        private final AtomicBoolean callbackDispatched = new AtomicBoolean(false);
        private final AtomicBoolean inputReadyDispatched = new AtomicBoolean(false);
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private final Runnable connectionTimeout = new Runnable() {
            @Override public void run() {
                finish(null, new IOException("O processo JLI não conectou a tempo."));
            }
        };
        private volatile boolean bound;
        private volatile Messenger remote;
        private volatile Messenger response;
        private IBinder remoteBinder;
        private IBinder.DeathRecipient deathRecipient;
        private File home;
        private File libJli;
        private String digest;
        private File libJvm;
        private String libJvmDigest;
        private String[] argv;
        private Surface gameSurface;
        private int surfaceWidth;
        private int surfaceHeight;
        private String rendererId;

        RequestConnection(Context context, Executor callbackExecutor, Callback callback) {
            this.context = context; this.callbackExecutor = callbackExecutor; this.callback = callback;
        }
        synchronized boolean bind(Intent intent) {
            boolean didBind = context.bindService(intent, this, Context.BIND_AUTO_CREATE);
            if (!didBind) return false;
            bound = true;
            if (remote == null && !completed.get()
                    && !mainHandler.postDelayed(connectionTimeout, CONNECTION_TIMEOUT_MILLIS)) {
                finish(null, new IOException("Não foi possível monitorar a conexão com o processo JLI."));
            }
            return true;
        }
        synchronized void setRequest(File runtimeHome, File runtimeLibJli, String trustedDigest,
                File runtimeLibJvm, String trustedJvmDigest, String[] arguments,
                Surface rendererSurface, int width, int height, String rendererId) {
            home = runtimeHome; libJli = runtimeLibJli; digest = trustedDigest;
            libJvm = runtimeLibJvm; libJvmDigest = trustedJvmDigest;
            argv = Arrays.copyOf(arguments, arguments.length);
            gameSurface = rendererSurface; surfaceWidth = width; surfaceHeight = height;
            this.rendererId = rendererId;
            response = new Messenger(new Handler(Looper.getMainLooper()) {
                @Override public void handleMessage(Message message) {
                    if (message.what == MSG_INPUT_READY) {
                        dispatchInputReady();
                    } else if (message.what == MSG_LOG) {
                        Bundle data = message.getData();
                        if (data != null) dispatchLog(data.getString(KEY_LOG_LINE));
                    } else if (message.what == MSG_RESULT) {
                        finish(message.arg1, message.arg2 == 0 ? null
                                : new IOException("O processo JLI recusou ou não concluiu a solicitação."));
                    } else {
                        finish(null, new IOException("O processo JLI retornou uma resposta inválida."));
                    }
                }
            });
            if (remote != null) sendRequest();
        }
        @Override public synchronized void onServiceConnected(ComponentName name, IBinder binder) {
            mainHandler.removeCallbacks(connectionTimeout);
            if (completed.get()) return;
            if (binder == null) {
                finish(null, new IOException("O serviço JLI não forneceu uma conexão."));
                return;
            }
            final IBinder.DeathRecipient recipient = new IBinder.DeathRecipient() {
                @Override public void binderDied() {
                    finish(null, new IOException("O processo JLI terminou sem retornar um resultado."));
                }
            };
            try {
                binder.linkToDeath(recipient, 0);
            } catch (RemoteException | RuntimeException alreadyDead) {
                finish(null, new IOException("O processo JLI terminou antes de aceitar a solicitação."));
                return;
            }
            if (completed.get()) {
                try { binder.unlinkToDeath(recipient, 0); } catch (RuntimeException ignored) { }
                return;
            }
            remoteBinder = binder;
            deathRecipient = recipient;
            remote = new Messenger(binder);
            if (home != null) sendRequest();
        }
        @Override public void onBindingDied(ComponentName name) {
            finish(null, new IOException("A conexão com o processo JLI foi encerrada."));
        }
        @Override public void onNullBinding(ComponentName name) {
            finish(null, new IOException("O serviço JLI não forneceu uma conexão."));
        }
        private void dispatchInputReady() {
            final Messenger target = remote;
            if (target == null || completed.get()
                    || !inputReadyDispatched.compareAndSet(false, true)) return;
            final InputSender sender = new InputSender() {
                @Override public void sendTouch(int action, float x, float y) {
                    if (completed.get() || target == null
                            || (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                            && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL)
                            || Float.isNaN(x) || Float.isInfinite(x) || Float.isNaN(y)
                            || Float.isInfinite(y) || x < 0f || y < 0f || x > 16384f || y > 16384f) return;
                    Message touch = Message.obtain(null, MSG_TOUCH);
                    Bundle data = new Bundle();
                    data.putInt(KEY_TOUCH_ACTION, action);
                    data.putFloat(KEY_TOUCH_X, x);
                    data.putFloat(KEY_TOUCH_Y, y);
                    touch.setData(data);
                    try { target.send(touch); }
                    catch (RemoteException | RuntimeException ignored) { }
                }

                @Override public void sendKey(int androidKeyCode, int unicodeChar, int metaState) {
                    if (completed.get() || target == null || androidKeyCode <= 0
                            || androidKeyCode > 400 || unicodeChar < 0
                            || unicodeChar > Character.MAX_VALUE) return;
                    Message key = Message.obtain(null, MSG_KEY);
                    Bundle data = new Bundle();
                    data.putInt(KEY_KEY_CODE, androidKeyCode);
                    data.putInt(KEY_KEY_CHAR, unicodeChar);
                    data.putInt(KEY_KEY_META, metaState);
                    key.setData(data);
                    try { target.send(key); }
                    catch (RemoteException | RuntimeException ignored) { }
                }

                @Override public void updateSurface(int width, int height) {
                    if (completed.get() || target == null || width < 1 || height < 1
                            || width > 16384 || height > 16384) return;
                    Message update = Message.obtain(null, MSG_SURFACE_UPDATED);
                    Bundle data = new Bundle();
                    data.putInt(KEY_SURFACE_WIDTH, width);
                    data.putInt(KEY_SURFACE_HEIGHT, height);
                    update.setData(data);
                    try { target.send(update); }
                    catch (RemoteException | RuntimeException ignored) { }
                }
            };
            Runnable delivery = new Runnable() {
                @Override public void run() {
                    if (!completed.get()) callback.onInputReady(sender);
                }
            };
            try {
                callbackExecutor.execute(delivery);
            } catch (RuntimeException rejected) {
                if (!mainHandler.post(delivery)) delivery.run();
            }
        }

        private void dispatchLog(final String line) {
            if (line == null || completed.get()) return;
            Runnable delivery = new Runnable() {
                @Override public void run() {
                    if (!completed.get()) callback.onLog(line);
                }
            };
            try {
                callbackExecutor.execute(delivery);
            } catch (RuntimeException rejected) {
                if (!mainHandler.post(delivery)) delivery.run();
            }
        }

        private void sendRequest() {
            if (home == null || libJli == null || libJvm == null || remote == null
                    || completed.get() || (gameSurface == null && !isRuntimeVersionProbe(argv))) return;
            Message message = Message.obtain(null, MSG_LAUNCH);
            message.replyTo = response;
            Bundle data = new Bundle();
            data.putString(KEY_HOME, home.getPath());
            data.putString(KEY_LIBJLI, libJli.getPath());
            data.putString(KEY_DIGEST, digest);
            data.putString(KEY_LIBJVM, libJvm.getPath());
            data.putString(KEY_JVM_DIGEST, libJvmDigest);
            data.putParcelable(KEY_GAME_SURFACE, gameSurface);
            data.putInt(KEY_SURFACE_WIDTH, surfaceWidth);
            data.putInt(KEY_SURFACE_HEIGHT, surfaceHeight);
            data.putString(KEY_RENDERER, rendererId);
            data.putStringArrayList(KEY_ARGV, new ArrayList<String>(Arrays.asList(argv)));
            data.putBoolean(KEY_EXPLICIT_OPT_IN, true);
            message.setData(data);
            try { remote.send(message); }
            catch (RemoteException | RuntimeException error) {
                finish(null, new IOException("Processo JLI indisponível."));
            }
            home = null;
            libJvm = null;
            gameSurface = null;
            rendererId = null;
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            finish(null, new IOException("O processo JLI terminou sem retornar um resultado."));
        }
        private void finish(final Integer result, final IOException error) {
            if (!completed.compareAndSet(false, true)) return;
            mainHandler.removeCallbacks(connectionTimeout);
            IBinder binder;
            IBinder.DeathRecipient recipient;
            synchronized (this) {
                binder = remoteBinder;
                recipient = deathRecipient;
                remoteBinder = null;
                deathRecipient = null;
                remote = null;
            }
            if (binder != null && recipient != null) {
                try { binder.unlinkToDeath(recipient, 0); } catch (RuntimeException ignored) { }
            }
            if (bound) {
                bound = false;
                try { context.unbindService(this); } catch (RuntimeException ignored) { }
            }
            Runnable delivery = new Runnable() {
                @Override public void run() {
                    if (callbackDispatched.compareAndSet(false, true)) callback.onComplete(result, error);
                }
            };
            try {
                callbackExecutor.execute(delivery);
            } catch (RuntimeException rejected) {
                // A rejected/shutdown executor must not silently lose the terminal result. Fall
                // back to the main looper, and preserve exactly-once delivery if execute() ran
                // inline before throwing.
                if (!mainHandler.post(delivery)) delivery.run();
            }
        }
    }
}
