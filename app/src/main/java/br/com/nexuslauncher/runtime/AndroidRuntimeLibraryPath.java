package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Builds the Bionic linker search path for an Android ARM64 OpenJDK runtime.
 * Only known runtime library directories below JAVA_HOME are included.
 */
public final class AndroidRuntimeLibraryPath {
    private static final String[] RUNTIME_LAYOUTS = {
            "lib", "lib/aarch64", "lib/aarch64/server", "lib/aarch64/jli",
            "lib/arm64", "lib/arm64/server", "lib/arm64/jli",
            "lib/server", "lib/jli",
            "jre/lib", "jre/lib/aarch64", "jre/lib/aarch64/server",
            "jre/lib/aarch64/jli", "jre/lib/arm64",
            "jre/lib/arm64/server", "jre/lib/arm64/jli"
    };

    private AndroidRuntimeLibraryPath() { }

    /**
     * App native libraries are first, followed by the runtime's known ARM64 library layouts.
     * Missing directories are skipped; symlinked directories and paths outside JAVA_HOME fail closed.
     */
    public static String compose(File javaHome, File appNativeLibraryDir) throws IOException {
        if (javaHome == null || appNativeLibraryDir == null) {
            throw new IOException("JAVA_HOME e diretório nativo do aplicativo são obrigatórios.");
        }
        File home = javaHome.getCanonicalFile();
        File appNative = appNativeLibraryDir.getCanonicalFile();
        if (!home.isDirectory() || !javaHome.getAbsoluteFile().equals(home)
                || !appNative.isDirectory()
                || !appNativeLibraryDir.getAbsoluteFile().equals(appNative)) {
            throw new IOException("Diretório de runtime ou nativos do aplicativo inválido.");
        }

        List<String> paths = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        add(paths, seen, appNative);
        for (String relative : RUNTIME_LAYOUTS) {
            File candidate = new File(home, relative);
            if (!candidate.exists()) continue;
            File canonical = candidate.getCanonicalFile();
            if (!candidate.getAbsoluteFile().equals(canonical) || !isInside(home, canonical)) {
                throw new IOException("Diretório de bibliotecas do runtime contém link simbólico inválido.");
            }
            if (!canonical.isDirectory()) {
                throw new IOException("Entrada de biblioteca do runtime não é um diretório.");
            }
            add(paths, seen, canonical);
        }
        if (paths.size() < 2) {
            throw new IOException("Nenhum diretório de bibliotecas Android ARM64 foi encontrado no runtime.");
        }

        StringBuilder result = new StringBuilder();
        for (String path : paths) {
            if (result.length() != 0) result.append(File.pathSeparatorChar);
            result.append(path);
        }
        if (result.length() > 32768) {
            throw new IOException("O caminho de bibliotecas do runtime excede o limite.");
        }
        return result.toString();
    }

    private static void add(List<String> paths, Set<String> seen, File directory) {
        String path = directory.getPath();
        if (seen.add(path)) paths.add(path);
    }

    private static boolean isInside(File root, File child) {
        String rootPath = root.getPath();
        String childPath = child.getPath();
        return childPath.startsWith(rootPath.endsWith(File.separator)
                ? rootPath : rootPath + File.separator);
    }
}
