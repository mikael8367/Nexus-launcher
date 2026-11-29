package br.com.nexuslauncher.data;

/** A loader build returned by its official catalog for a Minecraft game version. */
public final class LoaderEntry {
    /** Stable catalog ID: fabric, quilt, forge, or neoforge; null for legacy constructor calls. */
    public final String loaderId;
    /** Requested Minecraft version, or null for legacy constructor calls. */
    public final String gameVersion;
    /** Version string expected by the existing UI and installer APIs. */
    public final String version;

    /** Preserved for source compatibility with existing callers. */
    public LoaderEntry(String version) {
        this(null, null, version);
    }

    public LoaderEntry(String loaderId, String gameVersion, String version) {
        if (version == null) {
            throw new IllegalArgumentException("Loader version must not be null");
        }
        this.loaderId = loaderId;
        this.gameVersion = gameVersion;
        this.version = version;
    }
}
