package br.com.nexuslauncher.game.launch;

import java.util.Arrays;
import java.util.List;

/** Host checks for the dedicated-process pid lookup. */
public final class ProcessTableSelfTest {
    private ProcessTableSelfTest() { }

    public static void main(String[] args) {
        List<String[]> rows = Arrays.asList(
                new String[] { "br.com.nexuslauncher", "1000" },
                new String[] { "br.com.nexuslauncher:jli_runtime", "1001" },
                new String[] { "com.android.systemui", "777" });
        check(ProcessTable.findPid(rows, "br.com.nexuslauncher:jli_runtime") == 1001, "finds jli pid");
        check(ProcessTable.findPid(rows, "br.com.nexuslauncher") == 1000, "finds main pid");
        check(ProcessTable.findPid(rows, "br.com.nexuslauncher:missing") == -1, "absent name");
        check(ProcessTable.findPid(rows, null) == -1, "null name");
        check(ProcessTable.findPid(null, "x") == -1, "null rows");
        check(ProcessTable.findPid(Arrays.<String[]>asList(
                new String[] { "bad", "not-a-pid" }), "bad") == -1, "malformed pid");
        check(ProcessTable.findPid(Arrays.asList(
                new String[] { null, "5" },
                new String[] { "br.com.nexuslauncher:jli_runtime", "42" }),
                "br.com.nexuslauncher:jli_runtime") == 42, "skips malformed rows");
        System.out.println("ProcessTableSelfTest: OK");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
