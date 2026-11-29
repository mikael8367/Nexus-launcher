package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable launch-preparation data. It contains a selected executable but never starts it. */
public final class LaunchPlan {
    public final String versionId;
    public final int requiredJavaMajor;
    public final File javaExecutable;
    public final String mainClass;
    public final File gameDirectory;
    public final File assetsDirectory;
    public final File assetIndexFile;
    public final String assetIndexId;
    public final File nativesDirectory;
    public final String classpath;
    public final List<String> jvmArguments;
    public final List<String> gameArguments;

    LaunchPlan(String versionId, int requiredJavaMajor, File javaExecutable, String mainClass,
               File gameDirectory, File assetsDirectory, File assetIndexFile,
               String assetIndexId, File nativesDirectory, String classpath,
               List<String> jvmArguments, List<String> gameArguments) {
        this.versionId = versionId;
        this.requiredJavaMajor = requiredJavaMajor;
        this.javaExecutable = javaExecutable;
        this.mainClass = mainClass;
        this.gameDirectory = gameDirectory;
        this.assetsDirectory = assetsDirectory;
        this.assetIndexFile = assetIndexFile;
        this.assetIndexId = assetIndexId;
        this.nativesDirectory = nativesDirectory;
        this.classpath = classpath;
        this.jvmArguments = immutableCopy(jvmArguments);
        this.gameArguments = immutableCopy(gameArguments);
    }

    /** Always non-launchable until a validated Android JNI/runtime adapter is integrated. */
    public String launchStatus() {
        return "NOT_LAUNCHABLE_NO_VALIDATED_JNI_RUNTIME_ADAPTER";
    }

    /** Arguments for the eventual Java invocation, excluding the executable itself. */
    public List<String> toArgumentVector() {
        List<String> result = new ArrayList<String>(jvmArguments.size() + gameArguments.size() + 2);
        result.addAll(jvmArguments);
        result.add(mainClass);
        result.addAll(gameArguments);
        return Collections.unmodifiableList(result);
    }

    private static List<String> immutableCopy(List<String> values) {
        return Collections.unmodifiableList(new ArrayList<String>(values));
    }
}
