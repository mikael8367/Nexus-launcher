package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.nio.file.Files;

/** Host-side tests for Android native-library lookup ordering. */
public final class GameNativeLibraryPathSelfTest {
    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("nexus-native-path-").toFile();
        try {
            File game = new File(root, "game-natives");
            File app = new File(root, "app-native-libraries");
            check(game.mkdir(), "create game natives");
            check(app.mkdir(), "create app natives");
            String expected = app.getCanonicalPath() + File.pathSeparator + game.getCanonicalPath();
            check(expected.equals(GameNativeLibraryPath.compose(game, app)),
                    "app native libraries must be searched before game natives");
            check(game.getCanonicalPath().equals(GameNativeLibraryPath.compose(game, game)),
                    "duplicate directory is not repeated");
            check(game.getCanonicalPath().equals(GameNativeLibraryPath.compose(game, null)),
                    "legacy game-only path remains supported");
            File nested = new File(game, "archive-one");
            check(nested.mkdir(), "create extracted archive directory");
            File library = new File(nested, "libtest.so");
            check(library.createNewFile(), "create extracted native file");
            String withExtracted = app.getCanonicalPath() + File.pathSeparator
                    + nested.getCanonicalPath() + File.pathSeparator + game.getCanonicalPath();
            check(withExtracted.equals(GameNativeLibraryPath.compose(game, app,
                    java.util.Collections.singletonList(library))),
                    "extracted library parent is included without recursive lookup");
            System.out.println("GameNativeLibraryPathSelfTest: OK");
        } finally {
            deleteTree(root);
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
