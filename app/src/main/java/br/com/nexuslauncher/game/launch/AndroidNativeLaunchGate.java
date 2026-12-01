package br.com.nexuslauncher.game.launch;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Fail-closed readiness status for the Android native launch stack.
 *
 * <p>This branch has no verified Android/ARM64 LWJGL, GLFW and OpenAL payload or
 * device-side load proof. Version metadata, a successful launch-plan build, or an
 * empty natives directory are deliberately not accepted as readiness evidence.
 * There is no caller-supplied boolean or public constructor that can turn this
 * status green. Replace this fixed blocker only when a real Android native
 * preparer and load validation have been integrated and tested on-device.
 */
public final class AndroidNativeLaunchGate {
    private static final String BLOCKER = "Nativos Android/ARM64 bloqueados: os artefatos LWJGL, GLFW e OpenAL e a carga real no dispositivo ainda não foram verificados; metadados ou diretório vazio não comprovam preparo.";

    /** Immutable display state; currently cannot be constructed as ready. */
    public static final class Status {
        private final List<String> blockers;

        private Status(List<String> blockers) {
            this.blockers = Collections.unmodifiableList(new ArrayList<String>(blockers));
        }

        public boolean isReady() { return blockers.isEmpty(); }
        public List<String> getBlockers() { return blockers; }
    }

    private AndroidNativeLaunchGate() { }

    /** Returns the explicit, read-only blocker for future UI/preparer integration. */
    public static Status inspect() {
        return new Status(Collections.singletonList(BLOCKER));
    }

    /** Refuses the JLI handoff until verified Android native preparation exists. */
    public static void requireReady() throws IOException {
        Status status = inspect();
        if (!status.isReady()) throw new IOException(status.getBlockers().get(0));
    }
}
