package br.com.nexuslauncher.runtime;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Process;

import java.util.ArrayList;
import java.util.List;

import br.com.nexuslauncher.game.launch.ProcessTable;

/**
 * Terminates the dedicated :jli_runtime process. This is the only supported way to
 * stop a JVM already dispatched through the isolated service: the JVM runs inside
 * that process, and killing it releases the game (the launcher UI process is
 * untouched). The pure matching rules live in {@link ProcessTable}.
 */
public final class JliRuntimeTerminator {

    private JliRuntimeTerminator() { }

    /** @return true when a dedicated JLI process was found and a kill was requested. */
    public static boolean terminate(Context context) {
        if (context == null) return false;
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) return false;
        List<ActivityManager.RunningAppProcessInfo> processes;
        try {
            processes = manager.getRunningAppProcesses();
        } catch (SecurityException denied) {
            return false;
        }
        if (processes == null) return false;
        List<String[]> rows = new ArrayList<String[]>();
        for (ActivityManager.RunningAppProcessInfo info : processes) {
            if (info != null) rows.add(new String[] { info.processName, String.valueOf(info.pid) });
        }
        String expected = context.getPackageName() + ":jli_runtime";
        int pid = ProcessTable.findPid(rows, expected);
        if (pid <= 0 || pid == Process.myPid()) return false;
        try {
            Process.killProcess(pid);
            return true;
        } catch (RuntimeException denied) {
            return false;
        }
    }
}
