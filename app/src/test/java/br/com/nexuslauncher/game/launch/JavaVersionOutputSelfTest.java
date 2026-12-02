package br.com.nexuslauncher.game.launch;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

/** Host checks for the java -version output parser. */
public final class JavaVersionOutputSelfTest {
    private JavaVersionOutputSelfTest() { }

    public static void main(String[] args) {
        parsesJava8();
        parsesModernJava();
        dispatchFailureCarriesError();
        nullInputsAreSafe();
        System.out.println("JavaVersionOutputSelfTest: OK");
    }

    private static void parsesJava8() {
        JavaVersionOutput output = JavaVersionOutput.parse(Arrays.asList(
                "openjdk version \"1.8.0_412\"",
                "OpenJDK Runtime Environment (AdoptOpenJDK)"),
                0, null);
        check(output.dispatchCompleted(), "java8 dispatch completed");
        check("1.8.0_412".equals(output.runtimeVersion), "java8 version parsed");
        check(output.jliExitCode != null && output.jliExitCode.intValue() == 0, "java8 exit code");
    }

    private static void parsesModernJava() {
        JavaVersionOutput output = JavaVersionOutput.parse(Arrays.asList(
                "openjdk version \"17.0.11\" 2024-04-16"), 0, null);
        check("17.0.11".equals(output.runtimeVersion), "java17 version parsed");
    }

    private static void dispatchFailureCarriesError() {
        IOException failure = new IOException("O processo JLI recusou ou não concluiu a solicitação.");
        JavaVersionOutput output = JavaVersionOutput.parse(Collections.<String>emptyList(), -1, failure);
        check(!output.dispatchCompleted(), "failure is not a completed dispatch");
        check(output.dispatchError == failure, "failure carried");
        check(output.runtimeVersion == null, "no version invented");
    }

    private static void nullInputsAreSafe() {
        JavaVersionOutput output = JavaVersionOutput.parse(null, null, null);
        check(output.outputLines.isEmpty(), "null lines become empty list");
        check(output.runtimeVersion == null, "no version from null lines");
        check(!output.dispatchCompleted(), "nulls are not a completed dispatch");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
