package br.com.nexuslauncher.game.install;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Builds a local launch-only metadata overlay; the official Mojang JSON is never modified. */
public final class MojoLwjgl2GlfwMetadata {
    private static final String LWJGL_PATH =
            "org/lwjgl/lwjgl/2.9.4-mojo/lwjgl.jar";
    private static final String LWJGL_SHA1 = "aff6d7e63df7bae082bc8bae3b205205390d6406";
    private static final int LWJGL_SIZE = 1052773;
    private static final String UTIL_PATH =
            "org/lwjgl/lwjgl_util/2.9.4-mojo/lwjgl_util.jar";
    private static final String UTIL_SHA1 = "2540e8010d285cae2cab843c8f88fdf7749aeec8";
    private static final int UTIL_SIZE = 180578;
    private static final String NATIVE_PATH =
            "org/lwjgl/lwjgl-platform/2.9.4-mojo/lwjgl-native-arm64-v8a.jar";
    private static final String NATIVE_SHA1 = "6b98abaa91daa753717c73d93f7c2b2e9b773351";
    private static final int NATIVE_SIZE = 99240;

    private static final long MAX_METADATA_BYTES = 32L * 1024L * 1024L;
    private static final String OVERLAY_MARKER = "nexusMojoLwjgl2Glfw";

    private MojoLwjgl2GlfwMetadata() { }

    public static JSONObject apply(JSONObject official, String sourceSha1) throws IOException {
        if (sourceSha1 == null || !sourceSha1.matches("(?i)[0-9a-f]{40}"))
            throw new IOException("Official version metadata SHA-1 is invalid");
        JSONObject transformed = transform(official);
        if (transformed == official) return official;
        try {
            JSONObject marker = new JSONObject();
            marker.put("sourceSha1", sourceSha1.toLowerCase(Locale.US));
            marker.put("upstreamRelease", "vv8m");
            transformed.put(OVERLAY_MARKER, marker);
            return transformed;
        } catch (JSONException error) {
            throw new IOException("Could not add Mojo metadata provenance", error);
        }
    }

    /** Applies the pinned replacement after inherited metadata has been merged in memory. */
    public static JSONObject applyForEffectiveLaunch(JSONObject metadata) throws IOException {
        return transform(metadata);
    }

    private static JSONObject transform(JSONObject official) throws IOException {
        if (official == null) throw new IllegalArgumentException("Version metadata is required");
        try {
            JSONObject copy = new JSONObject(official.toString());
            JSONArray source = copy.optJSONArray("libraries");
            if (source == null) return official;

            boolean hasLwjgl2 = false;
            for (int i = 0; i < source.length(); i++) {
                JSONObject library = source.optJSONObject(i);
                if (library != null) {
                    String coordinate = library.optString("name", "");
                    if (MojoLwjgl2GlfwCatalog.replacementCoordinate(coordinate) != null
                            || "org.lwjgl.lwjgl:lwjgl:2.9.4-mojo".equals(coordinate)
                            || MojoLwjgl2GlfwCatalog.isMojoPlatformCoordinate(coordinate)) {
                        hasLwjgl2 = true;
                        break;
                    }
                }
            }

            JSONArray replacement = new JSONArray();
            boolean foundLwjgl = false;
            boolean foundPlatform = false;
            boolean changed = false;
            for (int i = 0; i < source.length(); i++) {
                JSONObject original = source.optJSONObject(i);
                if (original == null) throw new IOException("Malformed Minecraft library metadata");
                String coordinate = original.optString("name", "");
                if (hasLwjgl2 && MojoLwjgl2GlfwCatalog.isSkippedCoordinate(coordinate)) {
                    changed = true;
                    continue;
                }
                String mapped = MojoLwjgl2GlfwCatalog.replacementCoordinate(coordinate);
                if (mapped == null) {
                    if ("org.lwjgl.lwjgl:lwjgl:2.9.4-mojo".equals(coordinate)) foundLwjgl = true;
                    if (MojoLwjgl2GlfwCatalog.isMojoPlatformCoordinate(coordinate)) foundPlatform = true;
                    replacement.put(original);
                    continue;
                }
                changed = true;
                String artifactName = coordinate.split(":", -1)[1];
                JSONObject item = new JSONObject(original.toString());
                item.put("name", mapped);
                if ("lwjgl".equals(artifactName)) {
                    item.put("downloads", downloads(artifact(LWJGL_PATH, LWJGL_SHA1,
                            LWJGL_SIZE, "lwjgl.jar")));
                    foundLwjgl = true;
                } else if ("lwjgl_util".equals(artifactName)) {
                    item.put("downloads", downloads(artifact(UTIL_PATH, UTIL_SHA1,
                            UTIL_SIZE, "lwjgl_util.jar")));
                } else if ("lwjgl-platform".equals(artifactName)) {
                    JSONObject classifiers = new JSONObject();
                    classifiers.put(MojoLwjgl2GlfwCatalog.NATIVE_CLASSIFIER,
                            artifact(NATIVE_PATH, NATIVE_SHA1, NATIVE_SIZE,
                                    "lwjgl-native-arm64-v8a.jar"));
                    JSONObject downloads = new JSONObject();
                    downloads.put("classifiers", classifiers);
                    item.put("downloads", downloads);
                    JSONObject natives = new JSONObject();
                    natives.put("linux", MojoLwjgl2GlfwCatalog.NATIVE_CLASSIFIER);
                    item.put("natives", natives);
                    JSONArray excludes = new JSONArray().put("META-INF/");
                    JSONObject extract = new JSONObject();
                    extract.put("exclude", excludes);
                    item.put("extract", extract);
                    foundPlatform = true;
                }
                replacement.put(item);
            }
            if (hasLwjgl2 && (!foundLwjgl || !foundPlatform)) {
                throw new IOException("LWJGL 2 metadata is incomplete: both the Java artifact and Android ARM64 platform artifact are required.");
            }
            if (!changed) return official;
            copy.put("libraries", replacement);
            return copy;
        } catch (JSONException error) {
            throw new IOException("Could not build the pinned Mojo LWJGL 2 metadata overlay", error);
        }
    }

    /**
     * Selects the installer's local overlay only when it still matches the exact official
     * version JSON and the pinned Mojo ARM64 artifacts. A stale or malformed overlay fails closed.
     */
    public static File selectForLaunch(File officialJson, String versionId) throws IOException {
        if (officialJson == null || versionId == null
                || !versionId.matches("[A-Za-z0-9._-]{1,80}"))
            throw new IllegalArgumentException("Version metadata selection is invalid");
        File official = officialJson.getCanonicalFile();
        if (!official.isFile()) throw new IOException("Official version metadata is missing");
        File parent = official.getParentFile();
        File overlay = new File(parent, versionId + ".nexus.json").getCanonicalFile();
        if (!parent.equals(overlay.getParentFile()))
            throw new IOException("Launch metadata overlay escaped its version directory");
        if (!overlay.exists()) return official;
        if (!overlay.isFile() || overlay.length() <= 0 || overlay.length() > MAX_METADATA_BYTES)
            throw new IOException("Launch metadata overlay is invalid or too large");
        JSONObject metadata = readJson(overlay);
        if (!versionId.equals(metadata.optString("id", "")))
            throw new IOException("Launch metadata overlay version does not match the selected version");
        JSONObject marker = metadata.optJSONObject(OVERLAY_MARKER);
        if (marker == null || !"vv8m".equals(marker.optString("upstreamRelease", "")))
            throw new IOException("Launch metadata overlay has no recognized Mojo provenance marker");
        String expectedSource = marker.optString("sourceSha1", "");
        if (!expectedSource.matches("(?i)[0-9a-f]{40}")
                || !expectedSource.equalsIgnoreCase(sha1(official)))
            throw new IOException("Launch metadata overlay is stale; reinstall this Minecraft version");
        validatePinnedArtifacts(metadata);
        return overlay;
    }

    private static void validatePinnedArtifacts(JSONObject metadata) throws IOException {
        JSONArray libraries = metadata.optJSONArray("libraries");
        if (libraries == null) throw new IOException("Launch metadata overlay has no libraries");
        boolean lwjgl = false;
        boolean platform = false;
        for (int i = 0; i < libraries.length(); i++) {
            JSONObject library = libraries.optJSONObject(i);
            if (library == null) throw new IOException("Launch metadata overlay contains an invalid library");
            String name = library.optString("name", "");
            if ("org.lwjgl.lwjgl:lwjgl:2.9.4-mojo".equals(name)) {
                JSONObject downloads = library.optJSONObject("downloads");
                JSONObject artifact = downloads == null ? null : downloads.optJSONObject("artifact");
                lwjgl = artifact != null
                        && LWJGL_PATH.equals(artifact.optString("path", ""))
                        && LWJGL_SHA1.equalsIgnoreCase(artifact.optString("sha1", ""))
                        && artifact.optLong("size", -1) == LWJGL_SIZE;
            } else if (("org.lwjgl.lwjgl:lwjgl-platform:" + MojoLwjgl2GlfwCatalog.VERSION).equals(name)) {
                JSONObject natives = library.optJSONObject("natives");
                JSONObject downloads = library.optJSONObject("downloads");
                JSONObject classifiers = downloads == null ? null : downloads.optJSONObject("classifiers");
                JSONObject artifact = classifiers == null ? null
                        : classifiers.optJSONObject(MojoLwjgl2GlfwCatalog.NATIVE_CLASSIFIER);
                platform = natives != null
                        && MojoLwjgl2GlfwCatalog.NATIVE_CLASSIFIER.equals(natives.optString("linux", ""))
                        && artifact != null
                        && NATIVE_PATH.equals(artifact.optString("path", ""))
                        && NATIVE_SHA1.equalsIgnoreCase(artifact.optString("sha1", ""))
                        && artifact.optLong("size", -1) == NATIVE_SIZE;
            }
        }
        if (!lwjgl || !platform)
            throw new IOException("Launch metadata overlay does not contain the pinned Mojo LWJGL2 ARM64 artifacts");
    }

    private static JSONObject readJson(File file) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            long total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count == 0) continue;
                if (count > MAX_METADATA_BYTES - total)
                    throw new IOException("Launch metadata overlay exceeds its read limit");
                output.write(buffer, 0, count);
                total += count;
            }
        } finally {
            input.close();
        }
        try {
            return new JSONObject(new String(output.toByteArray(), "UTF-8"));
        } catch (JSONException error) {
            throw new IOException("Launch metadata overlay is not valid JSON", error);
        }
    }

    private static String sha1(File file) throws IOException {
        if (file == null || !file.isFile() || file.length() <= 0
                || file.length() > MAX_METADATA_BYTES)
            throw new IOException("Official version metadata is invalid or too large");
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-1 is unavailable", impossible);
        }
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > 0) digest.update(buffer, 0, count);
            }
        } finally {
            input.close();
        }
        StringBuilder result = new StringBuilder(40);
        for (byte value : digest.digest()) {
            result.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        return result.toString();
    }

    private static JSONObject downloads(JSONObject artifact) throws JSONException {
        return new JSONObject().put("artifact", artifact);
    }

    private static JSONObject artifact(String path, String sha1, int size, String filename)
            throws JSONException {
        return new JSONObject()
                .put("path", path)
                .put("sha1", sha1)
                .put("size", size)
                .put("url", MojoLwjgl2GlfwCatalog.RELEASE_BASE + filename);
    }
}
