package br.com.nexuslauncher.runtime;

/**
 * Explicit loader for the OpenAL Soft Android native library.
 *
 * <p>Call only after the game runtime has prepared its native-library path.
 * This class does not claim that Minecraft's LWJGL OpenAL bindings are wired;
 * it only provides a deterministic load/error boundary for libopenal.so.
 */
public final class OpenALRuntime {
    private static boolean loaded;
    private static String failure;

    private OpenALRuntime() { }

    public static synchronized boolean load() {
        if (loaded) return true;
        if (failure != null) return false;
        if (!"arm64-v8a".equals(android.os.Build.SUPPORTED_ABIS.length == 0
                ? "" : android.os.Build.SUPPORTED_ABIS[0])) {
            failure = "OpenAL Android está preparado somente para ARM64 (arm64-v8a).";
            return false;
        }
        try {
            System.loadLibrary("openal");
            loaded = true;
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

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null ? error.getClass().getSimpleName() : message;
    }
}
