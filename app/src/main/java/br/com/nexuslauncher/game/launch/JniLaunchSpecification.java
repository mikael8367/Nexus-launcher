package br.com.nexuslauncher.game.launch;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Non-executing projection of a resolved game invocation into the pieces a future JNI adapter
 * needs: JavaVM options, a main class, and application arguments. Unlike a shell/JLI argv, a
 * JNI_CreateJavaVM call cannot consume the executable, main-class token, or the -cp pair as one
 * command line; this projection converts the checked classpath to java.class.path instead.
 *
 * This class does not load a JVM, configure Android's dynamic linker, load graphics natives, or
 * authorize a launch. Callers must still supply a reviewed Android/JNI runtime adapter.
 */
public final class JniLaunchSpecification {
    private static final int MAX_OPTIONS = 8192;
    private static final int MAX_APPLICATION_ARGUMENTS = 8192;
    private static final long MAX_TOTAL_CHARACTERS = 16L * 1024L * 1024L;

    private final String versionId;
    private final int requiredJavaMajor;
    private final List<String> javaVmOptions;
    private final String mainClass;
    private final List<String> applicationArguments;

    private JniLaunchSpecification(String versionId, int requiredJavaMajor,
                                   List<String> javaVmOptions, String mainClass,
                                   List<String> applicationArguments) {
        this.versionId = versionId;
        this.requiredJavaMajor = requiredJavaMajor;
        this.javaVmOptions = Collections.unmodifiableList(new ArrayList<String>(javaVmOptions));
        this.mainClass = mainClass;
        this.applicationArguments = Collections.unmodifiableList(
                new ArrayList<String>(applicationArguments));
    }

    /**
     * Projects only an already-resolved plan. The classpath must occur once as the canonical
     * -cp/-classpath pair; conflicting properties and malformed/control-bearing strings fail closed.
     */
    public static JniLaunchSpecification fromResolvedPlan(LaunchPlan resolved) throws IOException {
        if (resolved == null) throw new IllegalArgumentException("Resolved launch plan is required");
        if (resolved.jvmArguments == null || resolved.gameArguments == null)
            throw new IOException("Resolved launch arguments are missing");
        if (resolved.mainClass == null || !resolved.mainClass.matches(
                "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*"))
            throw new IOException("Resolved main class is invalid");
        if (resolved.classpath == null || resolved.classpath.length() == 0)
            throw new IOException("Resolved classpath is missing");
        validateString(resolved.classpath, "Resolved classpath", true);
        if (resolved.jvmArguments.size() > MAX_OPTIONS ||
                resolved.gameArguments.size() > MAX_APPLICATION_ARGUMENTS)
            throw new IOException("Resolved invocation has too many options or arguments");

        List<String> options = new ArrayList<String>(resolved.jvmArguments.size());
        boolean classpathSeen = false;
        long totalCharacters = resolved.mainClass.length();
        for (int i = 0; i < resolved.jvmArguments.size(); i++) {
            String option = resolved.jvmArguments.get(i);
            validateString(option, "Resolved JVM option", true);
            totalCharacters += option.length();
            if (totalCharacters > MAX_TOTAL_CHARACTERS)
                throw new IOException("Resolved invocation exceeds the safe size limit");

            if ("-cp".equals(option) || "-classpath".equals(option)) {
                if (classpathSeen || i + 1 >= resolved.jvmArguments.size())
                    throw new IOException("Resolved classpath option is missing or duplicated");
                String value = resolved.jvmArguments.get(++i);
                validateString(value, "Resolved classpath option", true);
                if (!resolved.classpath.equals(value))
                    throw new IOException("Resolved classpath option does not match the checked classpath");
                String classpathProperty = "-Djava.class.path=" + resolved.classpath;
                totalCharacters += classpathProperty.length();
                if (totalCharacters > MAX_TOTAL_CHARACTERS)
                    throw new IOException("Resolved invocation exceeds the safe size limit");
                options.add(classpathProperty);
                classpathSeen = true;
                continue;
            }
            if (option.startsWith("-Djava.class.path=") || "-Djava.class.path".equals(option))
                throw new IOException("Resolved JVM options attempted to replace the checked classpath");
            options.add(option);
        }
        if (!classpathSeen) throw new IOException("Resolved invocation has no canonical classpath option");

        List<String> applicationArguments = new ArrayList<String>(resolved.gameArguments.size());
        for (String argument : resolved.gameArguments) {
            validateString(argument, "Resolved application argument", false);
            totalCharacters += argument.length();
            if (totalCharacters > MAX_TOTAL_CHARACTERS)
                throw new IOException("Resolved invocation exceeds the safe size limit");
            applicationArguments.add(argument);
        }
        if (options.size() > MAX_OPTIONS)
            throw new IOException("Resolved invocation has too many JavaVM options");

        return new JniLaunchSpecification(resolved.versionId, resolved.requiredJavaMajor,
                options, resolved.mainClass, applicationArguments);
    }

    /** JavaVMOption strings only; credentials may be present, so never log or persist this list. */
    public List<String> javaVmOptions() { return javaVmOptions; }

    public String mainClass() { return mainClass; }

    /** Exact game/application arguments; credentials may be present. */
    public List<String> applicationArguments() { return applicationArguments; }

    public int requiredJavaMajor() { return requiredJavaMajor; }

    /** Always false: this data projection does not create or invoke a JavaVM. */
    public boolean isExecutable() { return false; }

    /** Diagnostic summary omits option values, paths, usernames, and session credentials. */
    public String safeDiagnosticSummary() {
        String safeVersion = versionId != null && versionId.matches("[A-Za-z0-9._+-]{1,128}")
                ? versionId : "<invalid>";
        return "version=" + safeVersion
                + " javaMajor=" + requiredJavaMajor
                + " javaVmOptionCount=" + javaVmOptions.size()
                + " applicationArgumentCount=" + applicationArguments.size()
                + " executable=false";
    }

    private static void validateString(String value, String label, boolean nonEmpty) throws IOException {
        if (value == null || (nonEmpty && value.length() == 0))
            throw new IOException(label + " is missing");
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i)))
                throw new IOException(label + " contains a control character");
        }
    }
}
