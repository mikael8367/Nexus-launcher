package br.com.nexuslauncher.data;

/** A Minecraft version published in Mojang's version manifest. */
public final class VersionEntry {
    public final String id;
    public final String type;
    public final String releaseTime;

    public VersionEntry(String id, String type, String releaseTime) {
        if (id == null || type == null || releaseTime == null) {
            throw new IllegalArgumentException("Version fields must not be null");
        }
        this.id = id;
        this.type = type;
        this.releaseTime = releaseTime;
    }
}
