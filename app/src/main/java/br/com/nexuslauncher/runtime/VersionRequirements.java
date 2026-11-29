package br.com.nexuslauncher.runtime;

import org.json.JSONException;
import org.json.JSONObject;

/** Reads Java requirements from Mojang version metadata without guessing from version names. */
public final class VersionRequirements {
    /** Safe legacy default for official version JSON predating the javaVersion field. */
    public static final int LEGACY_JAVA_MAJOR_VERSION = 8;

    private VersionRequirements() {
    }

    /**
     * Parses the Java major version from one official version metadata JSON document.
     * A missing javaVersion field uses the historical Java 8 default; a present but malformed
     * field is rejected rather than silently downgraded. The method has no side effects.
     *
     * @throws IllegalArgumentException if JSON is malformed or a present requirement is invalid
     */
    public static JavaRequirement fromOfficialMetadataJson(String metadataJson) {
        if (metadataJson == null || metadataJson.trim().length() == 0) {
            throw new IllegalArgumentException("Version metadata JSON is required");
        }
        try {
            JSONObject root = new JSONObject(metadataJson);
            if (!root.has("javaVersion")) {
                return new JavaRequirement(LEGACY_JAVA_MAJOR_VERSION, Source.LEGACY_DEFAULT);
            }

            Object rawJavaVersion = root.get("javaVersion");
            if (!(rawJavaVersion instanceof JSONObject)) {
                throw new IllegalArgumentException("javaVersion must be an object");
            }
            Object rawMajor = ((JSONObject) rawJavaVersion).get("majorVersion");
            if (!(rawMajor instanceof Number)) {
                throw new IllegalArgumentException("javaVersion.majorVersion must be an integer");
            }
            String encodedMajor = rawMajor.toString();
            if (!encodedMajor.matches("-?[0-9]+")) {
                throw new IllegalArgumentException("javaVersion.majorVersion must be an integer");
            }
            final long parsedMajor;
            try {
                parsedMajor = Long.parseLong(encodedMajor);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("javaVersion.majorVersion is out of range", e);
            }
            if (parsedMajor < 1 || parsedMajor > 100) {
                throw new IllegalArgumentException("javaVersion.majorVersion is out of range");
            }
            return new JavaRequirement((int) parsedMajor, Source.OFFICIAL_METADATA);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Could not parse official version metadata JSON", e);
        }
    }

    /** Provenance distinguishes an official requirement from the legacy compatibility default. */
    public enum Source {
        OFFICIAL_METADATA,
        LEGACY_DEFAULT
    }

    /** Immutable Java requirement and its provenance. */
    public static final class JavaRequirement {
        public final int majorVersion;
        public final Source source;

        private JavaRequirement(int majorVersion, Source source) {
            this.majorVersion = majorVersion;
            this.source = source;
        }
    }
}
