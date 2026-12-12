package br.com.nexuslauncher.runtime;

import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.IOException;

/**
 * Explicit loader for the OpenAL Soft Android native library.
 *
 * <p>Call only after the game process/native-library path is prepared. Loading
 * this library does not by itself connect LWJGL's OpenAL binding or prove audio
 * playback; callers must still verify the binding and an actual audio device.
 */
public final class OpenALRuntime {
    private static boolean loaded;
    private static String failure;

    private OpenALRuntime() { }

    public static synchronized boolean load() {
        if (loaded) return true;
        if (!supportsArm64()) {
            failure = "OpenAL Android foi compilado somente para ARM64 (arm64-v8a).";
            return false;
        }
        // OpenAL Soft must select Android's OpenSL ES backend before it is loaded.
        // This is the same process-wide setup used by Android Minecraft launchers.
        // Do not make a failed early attempt permanent: native search paths may
        // be prepared later by the runtime bootstrap, so a subsequent call retries.
        try {
            Os.setenv("ALSOFT_DRIVERS", "opensl", true);
            System.loadLibrary("openal");
            loaded = true;
            failure = null;
            return true;
        } catch (ErrnoException error) {
            failure = "Não foi possível selecionar o backend OpenSL ES do OpenAL: " + safeMessage(error);
            return false;
        } catch (UnsatisfiedLinkError error) {
            failure = "Não foi possível carregar libopenal.so: " + safeMessage(error);
            return false;
        } catch (SecurityException error) {
            failure = "O Android bloqueou o carregamento do OpenAL: " + safeMessage(error);
            return false;
        }
    }

    /**
     * Opens and closes the default Android OpenAL device once as a native smoke test.
     * This verifies the OpenSL ES backend can create a device; it does not play audio.
     */
    public static synchronized boolean probeDevice(File nativeLibraryDirectory) {
        if (!load()) return false;
        if (nativeLibraryDirectory == null || !nativeLibraryDirectory.isDirectory()) {
            failure = "Diretório nativo do aplicativo indisponível para o teste de áudio.";
            return false;
        }
        try {
            System.loadLibrary("nexus_jvm_probe");
            File library = new File(nativeLibraryDirectory, "libopenal.so").getCanonicalFile();
            if (!library.isFile() || !library.canRead()) {
                failure = "libopenal.so não foi encontrada no diretório nativo do aplicativo.";
                return false;
            }
            boolean openedAndClosed = nativeProbeDevice(library.getPath());
            failure = openedAndClosed ? null
                    : "OpenAL foi carregado, mas não conseguiu abrir e fechar o dispositivo Android.";
            return openedAndClosed;
        } catch (IOException | SecurityException | UnsatisfiedLinkError error) {
            failure = "Falha no teste do dispositivo OpenAL: " + safeMessage(error);
            return false;
        }
    }

    private static native boolean nativeProbeDevice(String canonicalLibraryPath);

    public static synchronized boolean isLoaded() { return loaded; }
    public static synchronized String getFailure() { return failure; }

    private static boolean supportsArm64() {
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi)) return true;
        }
        return false;
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null ? error.getClass().getSimpleName() : message;
    }
}
