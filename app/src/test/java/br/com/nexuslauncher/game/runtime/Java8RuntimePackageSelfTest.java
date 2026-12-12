package br.com.nexuslauncher.game.runtime;

import java.io.File;

/** Checks the committed Java 8 ARM64 package structurally; never executes its binaries. */
public final class Java8RuntimePackageSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected extracted runtime directory");
        File root = new File(args[0]);
        Java8AndroidRuntimeInspector.Assessment result = Java8AndroidRuntimeInspector.inspect(root);
        check("1.8.0_512".equals(result.javaVersion), "expected exact Java 8 build");
        check("aarch64".equals(result.architecture), "expected AArch64 runtime");
        check(new File(root, "lib/aarch64/server/libjvm.so").getCanonicalFile()
                .equals(result.vmLibrary.getCanonicalFile()), "expected ARM64 libjvm layout");
        check(new File(root, "lib/aarch64/jli/libjli.so").getCanonicalFile()
                .equals(result.jliLibrary.getCanonicalFile()), "expected ARM64 libjli layout");
        check(new File(root, "lib/rt.jar.pack").isFile(), "packed Java 8 runtime classes are present");
        check(new File(root, "bin/java").isFile(), "Java executable payload is present");
        check(!result.authenticated && !result.launchAuthorized,
                "structural inspection does not independently authenticate or authorize launch");
        System.out.println("Java8RuntimePackageSelfTest: " + checks + " checks passed");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
}
