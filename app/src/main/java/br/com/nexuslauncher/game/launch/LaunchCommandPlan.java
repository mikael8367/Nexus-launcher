package br.com.nexuslauncher.game.launch;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Non-executing, validated full argv projection of a manifest-resolved LaunchPlan.
 * Manifest parsing, Mojang rules and placeholder expansion stay in LaunchInvocationPreparer;
 * this class only freezes its resolved output for a future runtime adapter. It never starts Java.
 */
public final class LaunchCommandPlan {
    private static final int MAX_ARGUMENTS = 8194; // 4096 JVM + main class + 4096 game + executable
    private static final long MAX_TOTAL_CHARACTERS = 16L * 1024L * 1024L;

    private final File javaExecutable;
    private final List<String> argv;
    private final String versionId;
    private final String mainClass;
    private final int jvmArgumentCount;
    private final int gameArgumentCount;

    private LaunchCommandPlan(File javaExecutable, List<String> argv, LaunchPlan resolved) {
        this.javaExecutable = javaExecutable;
        this.argv = Collections.unmodifiableList(new ArrayList<String>(argv));
        this.versionId = resolved.versionId;
        this.mainClass = resolved.mainClass;
        this.jvmArgumentCount = resolved.jvmArguments.size();
        this.gameArgumentCount = resolved.gameArguments.size();
    }

    /**
     * Create the exact argv sequence (executable first) without executing it. The executable is
     * rechecked at projection time, and malformed/control-character arguments fail closed.
     */
    public static LaunchCommandPlan fromResolvedPlan(LaunchPlan resolved) throws IOException {
        if (resolved == null) throw new IllegalArgumentException("Resolved launch plan is required");
        if (resolved.javaExecutable == null) throw new IOException("Java executable is missing");
        File executable = resolved.javaExecutable.getCanonicalFile();
        if (!executable.isFile() || executable.length() == 0 || !executable.canExecute())
            throw new IOException("Java executable is missing or not executable");
        if (resolved.mainClass == null || resolved.mainClass.length() == 0)
            throw new IOException("Resolved main class is missing");

        List<String> tail = resolved.toArgumentVector();
        if (tail == null || tail.isEmpty()) throw new IOException("Resolved argument vector is empty");
        if (tail.size() + 1 > MAX_ARGUMENTS) throw new IOException("Resolved command has too many arguments");
        List<String> full = new ArrayList<String>(tail.size() + 1);
        full.add(executable.getPath());
        full.addAll(tail);
        long characters = 0;
        for (String argument : full) {
            if (argument == null || argument.length() == 0)
                throw new IOException("Resolved command contains a missing argument");
            for (int i = 0; i < argument.length(); i++) {
                if (Character.isISOControl(argument.charAt(i)))
                    throw new IOException("Resolved command contains a control character");
            }
            characters += argument.length();
            if (characters > MAX_TOTAL_CHARACTERS)
                throw new IOException("Resolved command exceeds the safe size limit");
        }
        return new LaunchCommandPlan(executable, full, resolved);
    }

    /**
     * Full immutable argv for a future process/runtime adapter; this method does not execute it.
     * The vector may contain authentication/session tokens: never log, persist or display it.
     */
    public List<String> argv() { return argv; }

    public File javaExecutable() { return javaExecutable; }

    /** Always false: command planning alone is not proof that an Android JNI runtime is usable. */
    public boolean isExecutable() { return false; }

    /** Diagnostic summary intentionally omits all argument values, paths and credentials. */
    public String safeDiagnosticSummary() {
        String executableName = javaExecutable.getName();
        if (!executableName.matches("[A-Za-z0-9._+-]{1,128}")) executableName = "<unusual-name>";
        return "version=" + safeIdentifier(versionId)
                + " java=" + executableName
                + " mainClass=" + safeIdentifier(mainClass)
                + " argvCount=" + argv.size()
                + " jvmArgCount=" + jvmArgumentCount
                + " gameArgCount=" + gameArgumentCount
                + " executable=false";
    }

    private static String safeIdentifier(String value) {
        if (value != null && value.matches("[A-Za-z0-9._$+-]{1,256}")) return value;
        return "<invalid>";
    }
}
