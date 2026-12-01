package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.IOException;

/** Builds a deterministic Java native-library search path for the Android game JVM. */
public final class GameNativeLibraryPath {
    private GameNativeLibraryPath() { }

    /**
     * Puts the app-packaged Android libraries first so an incompatible desktop
     * libopenal.so extracted from a Minecraft library cannot shadow OpenAL Soft.
     */
    public static String compose(File gameNatives, File appNativeLibraries) throws IOException {
        if (gameNatives == null || !gameNatives.isDirectory()) {
            throw new IOException("Game natives directory is missing.");
        }
        File game = gameNatives.getCanonicalFile();
        if (appNativeLibraries == null) return game.getPath();
        if (!appNativeLibraries.isDirectory()) {
            throw new IOException("App native libraries directory is missing.");
        }
        File app = appNativeLibraries.getCanonicalFile();
        if (app.equals(game)) return game.getPath();
        return app.getPath() + File.pathSeparator + game.getPath();
    }
}
