package br.com.nexuslauncher.game.launch;

import java.util.List;

/**
 * Host-testable lookup of a dedicated app-process pid from a snapshot of the
 * process table. The Android shell (JliRuntimeTerminator) supplies the snapshot;
 * this class owns only the matching rules so they can be unit-tested on the host.
 */
public final class ProcessTable {

    private ProcessTable() { }

    /**
     * Each row is a two-element array: exact process name and pid as decimal text.
     * Returns the first matching pid, or -1 when the name is absent or malformed.
     */
    public static int findPid(List<String[]> rows, String expectedName) {
        if (rows == null || expectedName == null) return -1;
        for (String[] row : rows) {
            if (row == null || row.length < 2 || row[0] == null || row[1] == null) continue;
            if (!expectedName.equals(row[0])) continue;
            try {
                return Integer.parseInt(row[1].trim());
            } catch (NumberFormatException malformed) {
                return -1;
            }
        }
        return -1;
    }
}
