package br.com.nexuslauncher.game.launch;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Host-testable result of a real java -version check dispatched through the JLI
 * path. It reports exactly what happened: dispatch failure, the returned exit
 * code, the parsed runtime version (when the captured output declares one) and
 * the captured lines. It never claims more than the evidence supports.
 */
public final class JavaVersionOutput {

    private static final Pattern VERSION = Pattern.compile("version \"([^\"]+)\"");

    /** Code returned by the isolated JLI process; null when dispatch never completed. */
    public final Integer jliExitCode;
    /** Dispatch/diagnostic error; null on a completed dispatch. */
    public final IOException dispatchError;
    /** Version string parsed from the captured output; null when absent. */
    public final String runtimeVersion;
    /** Captured output lines, oldest first. */
    public final List<String> outputLines;

    private JavaVersionOutput(Integer jliExitCode, IOException dispatchError,
                              String runtimeVersion, List<String> outputLines) {
        this.jliExitCode = jliExitCode;
        this.dispatchError = dispatchError;
        this.runtimeVersion = runtimeVersion;
        this.outputLines = outputLines;
    }

    /** True when the dispatch completed and returned a code, regardless of the version string. */
    public boolean dispatchCompleted() {
        return dispatchError == null && jliExitCode != null;
    }

    /** Builds the outcome from captured lines plus the terminal callback values. */
    public static JavaVersionOutput parse(List<String> lines, Integer exitCode, IOException error) {
        String found = null;
        if (lines != null) {
            for (String line : lines) {
                if (line == null) continue;
                Matcher matcher = VERSION.matcher(line);
                if (matcher.find()) {
                    found = matcher.group(1);
                    break;
                }
            }
        }
        List<String> copy = lines == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(lines));
        return new JavaVersionOutput(exitCode, error, found, copy);
    }
}
