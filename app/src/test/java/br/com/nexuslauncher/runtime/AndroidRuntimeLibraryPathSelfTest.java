package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.IOException;

/** Host tests for the bounded Android ARM64 runtime linker search path. */
public final class AndroidRuntimeLibraryPathSelfTest {
    private AndroidRuntimeLibraryPathSelfTest() { }

    public static void main(String[] args) throws Exception {
        final File root = File.createTempFile("nexus-ldpath", "test");
        if (!root.delete() || !root.mkdir()) throw new IOException("Could not create fixture root");
        final File home = new File(root, "runtime");
        final File app = new File(root, "app-lib");
        mkdir(new File(home, "lib/server"));
        mkdir(new File(home, "lib/aarch64"));
        mkdir(app);
        try {
            String result = AndroidRuntimeLibraryPath.compose(home, app);
            String[] paths = result.split(java.util.regex.Pattern.quote(File.pathSeparator));
            check(paths.length == 4, "only existing directories included");
            check(paths[0].equals(app.getCanonicalPath()), "app native library dir is first");
            check(paths[1].equals(new File(home, "lib").getCanonicalPath()), "runtime base dir included");
            check(paths[2].equals(new File(home, "lib/aarch64").getCanonicalPath()),
                    "ARM64 library dir included");
            check(paths[3].equals(new File(home, "lib/server").getCanonicalPath()),
                    "JVM server library dir included");
            expectFailure(new Action() {
                @Override public void run() throws Exception {
                    AndroidRuntimeLibraryPath.compose(home, new File(root, "missing"));
                }
            }, "missing app native directory");
            expectFailure(new Action() {
                @Override public void run() throws Exception {
                    AndroidRuntimeLibraryPath.compose(root, app);
                }
            }, "runtime without Java library directories");
            System.out.println("AndroidRuntimeLibraryPathSelfTest: PASS");
        } finally {
            delete(root);
        }
    }

    private static void mkdir(File file) throws IOException {
        if (!file.isDirectory() && !file.mkdirs()) throw new IOException("mkdir failed");
    }
    private static void expectFailure(Action action, String label) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Expected failure: " + label);
    }
    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        if (file.exists() && !file.delete()) throw new AssertionError("delete failed: " + file);
    }
    private interface Action { void run() throws Exception; }
}
