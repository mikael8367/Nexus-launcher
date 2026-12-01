package br.com.nexuslauncher.game.runtime;

import java.io.File;

/** Host-only tests for read-only, overflow-safe disk-space checks. */
public final class RuntimeDiskSpaceSelfTest {
    private static int assertions;

    public static void main(String[] args) throws Exception {
        File base = new File(System.getProperty("java.io.tmpdir"), "nexus-disk-space-test-" + System.nanoTime());
        check(base.mkdir(), "test directory created");
        try {
            testExistingAndMissingDestination(base);
            testInvalidAndOverflowInputs(base);
        } finally {
            check(base.delete(), "only test-created directory removed");
        }
        System.out.println("Runtime disk-space tests passed (" + assertions + " assertions).");
    }

    private static void testExistingAndMissingDestination(File base) throws Exception {
        File notYetCreated = new File(base, "runtime-parent/not-created");
        RuntimeDiskSpace.Check measured = RuntimeDiskSpace.inspect(notYetCreated, 1, 0);
        check(measured.measured, "nearest existing ancestor measured");
        check(measured.measuredAt.getCanonicalFile().equals(base.getCanonicalFile()), "measurement uses existing ancestor");
        check(!notYetCreated.exists(), "preflight created no destination directories");
        check(measured.enough == (measured.usableBytes >= 1), "enough matches measured values");
        check(measured.requiredWithMarginBytes == 1, "required bytes retained");

        RuntimeDiskSpace.Check tooMuch = RuntimeDiskSpace.inspect(base, Long.MAX_VALUE, 0);
        check(tooMuch.measured && !tooMuch.enough, "huge requirement safely reports insufficient space");
        RuntimeDiskSpace.Check exactMaximum = RuntimeDiskSpace.inspect(base, Long.MAX_VALUE - 1, 1);
        check(exactMaximum.measured && exactMaximum.requiredWithMarginBytes == Long.MAX_VALUE,
                "exact maximum combined requirement is accepted without overflow");
        RuntimeDiskSpace.Check withMargin = RuntimeDiskSpace.inspect(base, 3, 7);
        check(withMargin.measured && withMargin.requiredWithMarginBytes == 10, "safety margin included");
    }

    private static void testInvalidAndOverflowInputs(File base) throws Exception {
        check(!RuntimeDiskSpace.inspect(null, 0, 0).measured, "null destination rejected");
        check(!RuntimeDiskSpace.inspect(base, -1, 0).measured, "negative required bytes rejected");
        check(!RuntimeDiskSpace.inspect(base, 0, -1).measured, "negative margin rejected");
        check(RuntimeDiskSpace.saturatedAdd(Long.MAX_VALUE - 1, 1) == Long.MAX_VALUE,
                "exact maximum sum is represented without wraparound");
        check(RuntimeDiskSpace.saturatedAdd(Long.MAX_VALUE, 1) == Long.MAX_VALUE,
                "overflow saturates safely");
        check(RuntimeDiskSpace.saturatedAdd(-1, 2) == Long.MAX_VALUE, "negative addition input fails closed");
        check(!RuntimeDiskSpace.inspect(base, Long.MAX_VALUE, 1).measured,
                "overflowing combined requirement rejected");
        File regularFile = File.createTempFile("runtime-disk-space-file", ".tmp", base);
        check(!RuntimeDiskSpace.inspect(regularFile, 0, 0).measured, "existing non-directory rejected");
        check(regularFile.delete(), "only test-created file removed");
    }

    private static void check(boolean condition, String label) {
        assertions++;
        if (!condition) throw new AssertionError(label);
    }
}
