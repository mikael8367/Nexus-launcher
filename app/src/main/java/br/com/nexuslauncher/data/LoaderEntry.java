package br.com.nexuslauncher.data;

/** A loader version compatible with the requested Minecraft version. */
public final class LoaderEntry {
    public final String version;

    public LoaderEntry(String version) {
        if (version == null) {
            throw new IllegalArgumentException("Loader version must not be null");
        }
        this.version = version;
    }
}
