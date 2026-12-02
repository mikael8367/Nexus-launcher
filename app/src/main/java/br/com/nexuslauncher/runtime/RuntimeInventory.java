package br.com.nexuslauncher.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Explicit inventory of requested runtime pieces; this project currently bundles none of them. */
public final class RuntimeInventory {
    private static final List<Entry> ENTRIES;

    static {
        List<Entry> entries = new ArrayList<Entry>();
        entries.add(new Entry("java-8-arm64", "Java 8 ARM64 runtime"));
        entries.add(new Entry("java-17-arm64", "Java 17 ARM64 runtime"));
        entries.add(new Entry("java-21-arm64", "Java 21 ARM64 runtime"));
        entries.add(new Entry("java-25-arm64", "Java 25 ARM64 runtime (experimental)"));
        entries.add(new Entry("lwjgl-2", "LWJGL 2"));
        entries.add(new Entry("lwjgl-3", "LWJGL 3"));
        entries.add(new Entry("glfw", "GLFW"));
        entries.add(new Entry("openal", "OpenAL"));
        entries.add(new Entry("gl4es", "GL4ES"));
        entries.add(new Entry("zink", "Zink"));
        entries.add(new Entry("caciocavallo-awt", "Caciocavallo (AWT)"));
        entries.add(new Entry("arm64-native-libraries", "ARM64 native libraries"));
        ENTRIES = Collections.unmodifiableList(entries);
    }

    private RuntimeInventory() {
    }

    /** Immutable, explicit status list. Pending means neither bundled nor integrated here. */
    public static List<Entry> entries() {
        return ENTRIES;
    }

    public enum Status {
        PENDING
    }

    public static final class Entry {
        public final String id;
        public final String name;
        public final Status status;
        public final String detail;

        private Entry(String id, String name) {
            this.id = id;
            this.name = name;
            this.status = Status.PENDING;
            this.detail = "Pendente: não incluído nem integrado nesta base.";
        }
    }
}
