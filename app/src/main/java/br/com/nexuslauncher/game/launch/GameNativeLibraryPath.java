package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.IOException;
import java.util.Collections;

/** Builds a deterministic Java native-library search path for the Android game JVM. */
public final class GameNativeLibraryPath {
    private GameNativeLibraryPath() { }

    /**
     * Puts the app-packaged Android libraries first so an incompatible desktop
     * libopenal.so extracted from a Minecraft library cannot shadow OpenAL Soft.
     */
    public static String compose(File gameNatives, File appNativeLibraries) throws IOException {
        return compose(gameNatives, appNativeLibraries, Collections.<File>emptyList());
    }

    /** Include every verified extracted library parent; java.library.path is not recursive. */
    public static String compose(File gameNatives, File appNativeLibraries,
                                 java.util.List<File> extractedNativeFiles) throws IOException {
        if (gameNatives == null || !gameNatives.isDirectory()) {
            throw new IOException("Game natives directory is missing.");
        }
        File game = gameNatives.getCanonicalFile();
        java.util.LinkedHashSet<String> paths = new java.util.LinkedHashSet<String>();
        if (appNativeLibraries != null) {
            if (!appNativeLibraries.isDirectory()) {
                throw new IOException("App native libraries directory is missing.");
            }
            paths.add(appNativeLibraries.getCanonicalPath());
        }
        if (extractedNativeFiles != null) {
            for (File nativeFile : extractedNativeFiles) {
                if (nativeFile == null || !nativeFile.isFile())
                    throw new IOException("An extracted native library is missing.");
                File safe = nativeFile.getCanonicalFile();
                String prefix = game.getPath() + File.separator;
                if (!safe.getPath().startsWith(prefix))
                    throw new IOException("An extracted native library escaped the game natives directory.");
                paths.add(safe.getParentFile().getCanonicalPath());
            }
        }
        // Keep the root itself in the search path for legacy root-level libraries and
        // preserve the previous app-first, game-directory-second behavior.
        paths.add(game.getPath());
        StringBuilder result = new StringBuilder();
        for (String path : paths) {
            if (result.length() > 0) result.append(File.pathSeparator);
            result.append(path);
        }
        return result.toString();
    }
}
