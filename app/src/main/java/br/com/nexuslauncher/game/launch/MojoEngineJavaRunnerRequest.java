package br.com.nexuslauncher.game.launch;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Non-executing adapter from Nexus's checked invocation to Mojo's real JavaRunner.startJvm
 * argument contract. This deliberately does not construct Mojo Runtime objects or call JNI.
 *
 * Mojo JavaRunner builds -Djava.class.path itself from classpathEntries, so the checked classpath
 * property is removed from javaVmArguments and losslessly split into that separate list. The
 * upstream JavaRunner mutates/clears all three lists while preparing the VM; each toJavaRunner*
 * method therefore returns a fresh mutable copy, never this object's stored data.
 */
public final class MojoEngineJavaRunnerRequest {
    private static final String CLASSPATH_PROPERTY = "-Djava.class.path=";
    private static final String CLASSPATH_KEY = "-Djava.class.path";
    private static final int MAX_ARGUMENTS = 8192;
    private static final long MAX_TOTAL_CHARACTERS = 16L * 1024L * 1024L;

    private final int requiredJavaMajor;
    private final List<String> javaVmArguments;
    private final List<String> classpathEntries;
    private final String mainClass;
    private final List<String> applicationArguments;

    private MojoEngineJavaRunnerRequest(int requiredJavaMajor, List<String> javaVmArguments,
                                        List<String> classpathEntries, String mainClass,
                                        List<String> applicationArguments) {
        this.requiredJavaMajor = requiredJavaMajor;
        this.javaVmArguments = immutableCopy(javaVmArguments);
        this.classpathEntries = immutableCopy(classpathEntries);
        this.mainClass = mainClass;
        this.applicationArguments = immutableCopy(applicationArguments);
    }

    /** Projects only a resolved plan and retains all validation performed by the Nexus projection. */
    public static MojoEngineJavaRunnerRequest fromResolvedPlan(LaunchPlan resolved)
            throws IOException {
        return fromLaunchSpecification(JniLaunchSpecification.fromResolvedPlan(resolved));
    }

    /**
     * Produces the five non-Runtime values consumed by Mojo's actual JavaRunner.startJvm method:
     * vm arguments, classpath entries, main class, and application arguments. No launch occurs.
     */
    public static MojoEngineJavaRunnerRequest fromLaunchSpecification(
            JniLaunchSpecification specification) throws IOException {
        if (specification == null) {
            throw new IllegalArgumentException("A checked JNI launch specification is required");
        }
        List<String> sourceOptions = specification.javaVmOptions();
        List<String> application = specification.applicationArguments();
        if (sourceOptions == null || application == null || sourceOptions.size() > MAX_ARGUMENTS
                || application.size() > MAX_ARGUMENTS) {
            throw new IOException("The checked invocation exceeds Mojo's safe argument bounds");
        }

        List<String> vmArguments = new ArrayList<String>(sourceOptions.size());
        List<String> classpath = null;
        long totalCharacters = specification.mainClass().length();
        for (String option : sourceOptions) {
            validateText(option, "JavaVM option");
            if (option.length() == 0) throw new IOException("An empty JavaVM option is invalid");
            totalCharacters = addBounded(totalCharacters, option.length());
            if (option.startsWith(CLASSPATH_PROPERTY)) {
                if (classpath != null) {
                    throw new IOException("The checked classpath property is duplicated");
                }
                classpath = splitAndroidClasspath(option.substring(CLASSPATH_PROPERTY.length()));
                continue;
            }
            if (option.equals(CLASSPATH_KEY) || option.startsWith(CLASSPATH_KEY + "=")) {
                throw new IOException("The checked classpath property is malformed");
            }
            vmArguments.add(option);
        }
        if (classpath == null) {
            throw new IOException("The checked invocation has no classpath for Mojo JavaRunner");
        }
        for (String argument : application) {
            validateText(argument, "Application argument");
            totalCharacters = addBounded(totalCharacters, argument.length());
        }
        if (vmArguments.size() > MAX_ARGUMENTS || classpath.size() > MAX_ARGUMENTS) {
            throw new IOException("The checked invocation exceeds Mojo's safe argument bounds");
        }
        return new MojoEngineJavaRunnerRequest(specification.requiredJavaMajor(), vmArguments,
                classpath, specification.mainClass(), application);
    }

    private static List<String> splitAndroidClasspath(String joined) throws IOException {
        validateText(joined, "Checked classpath");
        if (joined.length() == 0) throw new IOException("The checked classpath is empty");
        int entryCount = 1;
        for (int i = 0; i < joined.length(); i++) {
            if (joined.charAt(i) == ':' && ++entryCount > MAX_ARGUMENTS) {
                throw new IOException("The checked classpath has too many entries");
            }
        }
        List<String> result = new ArrayList<String>(entryCount);
        int entryStart = 0;
        for (int i = 0; i <= joined.length(); i++) {
            if (i != joined.length() && joined.charAt(i) != ':') continue;
            if (i == entryStart || joined.charAt(entryStart) != '/') {
                throw new IOException("Mojo classpath entries must be non-empty absolute Android paths");
            }
            String entry = joined.substring(entryStart, i);
            validateText(entry, "Classpath entry");
            result.add(entry);
            entryStart = i + 1;
        }
        return result;
    }

    private static void validateText(String value, String label) throws IOException {
        if (value == null) throw new IOException(label + " is missing");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\0') throw new IOException(label + " contains NUL");
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
                    throw new IOException(label + " contains malformed Unicode");
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                throw new IOException(label + " contains malformed Unicode");
            }
        }
    }

    private static long addBounded(long current, long addition) throws IOException {
        if (addition < 0 || addition > MAX_TOTAL_CHARACTERS - current) {
            throw new IOException("The checked invocation exceeds the safe size limit");
        }
        return current + addition;
    }

    private static List<String> immutableCopy(List<String> values) {
        return Collections.unmodifiableList(new ArrayList<String>(values));
    }

    /** Fresh mutable copy: Mojo's implementation preprocesses and clears this list. */
    public List<String> toJavaRunnerVmArguments() {
        return new ArrayList<String>(javaVmArguments);
    }

    /** Fresh mutable copy: Mojo's implementation clears this list after classpath construction. */
    public List<String> toJavaRunnerClasspathEntries() {
        return new ArrayList<String>(classpathEntries);
    }

    public String mainClass() { return mainClass; }

    /** Fresh mutable copy: JNI argument transfer consumes and clears this list. */
    public List<String> toJavaRunnerApplicationArguments() {
        return new ArrayList<String>(applicationArguments);
    }

    public int requiredJavaMajor() { return requiredJavaMajor; }

    /** Always false; only a future reviewed Android adapter may invoke JavaRunner/JNI. */
    public boolean isExecutable() { return false; }

    /** Omits all paths, JVM values, player identifiers, and session credentials. */
    public String safeDiagnosticSummary() {
        return "javaMajor=" + requiredJavaMajor
                + " vmArgumentCount=" + javaVmArguments.size()
                + " classpathEntryCount=" + classpathEntries.size()
                + " applicationArgumentCount=" + applicationArguments.size()
                + " executable=false";
    }
}
