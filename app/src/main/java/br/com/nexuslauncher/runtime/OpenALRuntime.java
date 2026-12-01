package br.com.nexuslauncher.runtime;

import android.os.Build;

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
        // Do not make a failed early attempt permanent: native search paths may
        // be prepared later by the runtime bootstrap, so a subsequent call retries.
        try {
            System.loadLibrary("openal");
            loaded = true;
            failure = null;
            return true;
        } catch (UnsatisfiedLinkError error) {
            failure = "Não foi possível carregar libopenal.so: " + safeMessage(error);
            return false;
        } catch (SecurityException error) {
            failure = "O Android bloqueou o carregamento do OpenAL: " + safeMessage(error);
            return false;
        }
    }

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
