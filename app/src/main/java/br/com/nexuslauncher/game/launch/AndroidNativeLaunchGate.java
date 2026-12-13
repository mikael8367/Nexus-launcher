package br.com.nexuslauncher.game.launch;

import br.com.nexuslauncher.graphics.AndroidGlfwRuntime;
import br.com.nexuslauncher.graphics.RendererBackend;
import br.com.nexuslauncher.runtime.OpenALRuntime;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Process-local readiness gate for the Android ARM64 game-native stack.
 *
 * <p>Readiness is granted only inside the isolated JLI process after the packaged
 * ELF files are present, LWJGL is actually loaded by Android's linker, the GLFW
 * JNI bridge has initialized and accepted the Android surface, GL4ES/EGL preparation
 * succeeded, and OpenAL opened and closed the Android audio device. The actual
 * glfwInit() call is made later by Minecraft through LWJGL, after JLI_Launch starts;
 * it cannot be required before launching the JVM. Static metadata alone never grants
 * readiness. The UI process cannot pre-authorize the isolated process.
 */
public final class AndroidNativeLaunchGate {
    private static final String BLOCKER = "Nativos Android/ARM64 ainda não foram preparados neste processo: é necessário carregar LWJGL, inicializar GLFW/GL4ES e validar o dispositivo OpenAL.";
    private static volatile Status verifiedStatus;

    public static final class Status {
        private final List<String> blockers;
        private Status(List<String> blockers) {
            this.blockers = Collections.unmodifiableList(new ArrayList<String>(blockers));
        }
        public boolean isReady() { return blockers.isEmpty(); }
        public List<String> getBlockers() { return blockers; }
    }

    private AndroidNativeLaunchGate() { }

    /** Returns only evidence established in the current process. */
    public static Status inspect() {
        Status current = verifiedStatus;
        return current == null ? new Status(Collections.singletonList(BLOCKER)) : current;
    }

    /**
     * Runs in :jli_runtime after AndroidGlfwRuntime.prepare().
     * System.loadLibrary is intentional: a file existing on disk is not proof that
     * Bionic can load it or resolve its transitive dependencies.
     */
    public static synchronized Status verifyInProcess(File nativeLibraryDirectory) throws IOException {
        return verifyInProcess(nativeLibraryDirectory, RendererBackend.AUTO);
    }

    public static synchronized Status verifyInProcess(File nativeLibraryDirectory,
            String rendererId) throws IOException {
        verifiedStatus = null;
        File root = validateNativeDirectory(nativeLibraryDirectory);

        RendererBackend.Plan plan = RendererBackend.resolve(rendererId, root);
        if (plan.isBlocked()) {
            throw new IOException(plan.blockedReason);
        }
        for (String required : plan.requiredLibraries) {
            requirePackaged(root, required);
        }
        requirePackaged(root, "libmojoexec.so");
        requirePackaged(root, "libglfw.so");
        requirePackaged(root, "liblwjgl64.so");
        requirePackaged(root, "libopenal.so");
        requirePackaged(root, "libjawt.so");

        if (!AndroidGlfwRuntime.isPrepared()) {
            throw new IOException("GLFW Android não concluiu a preparação da superfície.");
        }
        // GLFW.initialize() only registers the JNI bridge callbacks. The actual
        // glfwInit() happens inside Minecraft's LWJGL startup, after JLI_Launch.
        // Requiring isGlfwInitialized() here would deadlock startup by rejecting
        // the JVM before Minecraft gets a chance to call glfwInit().

        try {
            System.loadLibrary("lwjgl64");
        } catch (UnsatisfiedLinkError | SecurityException error) {
            throw new IOException("O Android não conseguiu carregar liblwjgl64.so e suas dependências.", error);
        }

        if (!OpenALRuntime.probeDevice(root)) {
            String detail = OpenALRuntime.getFailure();
            throw new IOException("OpenAL ARM64 não passou no teste real do dispositivo."
                    + (detail == null ? "" : " " + detail));
        }

        // The GLFW preparation path returns only after MojoExec has loaded GL4ES,
        // configured EGL, initialized the GLFW JNI bridge, and attached the Android Surface.
        // Minecraft performs the actual glfwInit() later through LWJGL.
        verifiedStatus = new Status(Collections.<String>emptyList());
        return verifiedStatus;
    }

    /** Invalidates readiness when the native surface or process launch session ends. */
    public static void invalidate() {
        verifiedStatus = null;
    }

    public static void requireReady() throws IOException {
        Status status = inspect();
        if (!status.isReady()) throw new IOException(BLOCKER);
    }

    private static File validateNativeDirectory(File directory) throws IOException {
        if (directory == null || !directory.isDirectory()) {
            throw new IOException("O diretório de bibliotecas nativas do aplicativo não existe.");
        }
        File root = directory.getCanonicalFile();
        if (!root.equals(directory.getAbsoluteFile())) {
            throw new IOException("O diretório nativo do aplicativo não é canônico.");
        }
        return root;
    }

    private static void requirePackaged(File root, String name) throws IOException {
        File file = new File(root, name).getCanonicalFile();
        if (!root.equals(file.getParentFile()) || !file.isFile() || !file.canRead() || file.length() < 64) {
            throw new IOException("Biblioteca Android/ARM64 ausente ou inválida: " + name);
        }
    }
}
