package br.com.nexuslauncher.game.install;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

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

    private MojoLwjgl2GlfwMetadata() { }

    public static JSONObject apply(JSONObject official) throws IOException {
        if (official == null) throw new IllegalArgumentException("Version metadata is required");
        try {
            JSONObject copy = new JSONObject(official.toString());
            JSONArray source = copy.optJSONArray("libraries");
            if (source == null) return copy;
            JSONArray replacement = new JSONArray();
            boolean foundLwjgl = false;
            boolean foundPlatform = false;
            boolean changed = false;
            for (int i = 0; i < source.length(); i++) {
                JSONObject original = source.optJSONObject(i);
                if (original == null) throw new IOException("Malformed Minecraft library metadata");
                String coordinate = original.optString("name", "");
                if (MojoLwjgl2GlfwCatalog.isSkippedCoordinate(coordinate)) {
                    changed = true;
                    continue;
                }
                String mapped = MojoLwjgl2GlfwCatalog.replacementCoordinate(coordinate);
                if (mapped == null) {
                    replacement.put(original);
                    continue;
                }
                changed = true;
                String artifact = coordinate.split(":", -1)[1];
                JSONObject item = new JSONObject(original.toString());
                item.put("name", mapped);
                if ("lwjgl".equals(artifact)) {
                    item.put("downloads", downloads(artifact(LWJGL_PATH, LWJGL_SHA1,
                            LWJGL_SIZE, "lwjgl.jar")));
                    foundLwjgl = true;
                } else if ("lwjgl_util".equals(artifact)) {
                    item.put("downloads", downloads(artifact(UTIL_PATH, UTIL_SHA1,
                            UTIL_SIZE, "lwjgl_util.jar")));
                } else if ("lwjgl-platform".equals(artifact)) {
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
            if (foundLwjgl != foundPlatform) {
                throw new IOException("LWJGL 2 metadata is incomplete: both the Java artifact and Android ARM64 platform artifact are required.");
            }
            if (!changed) return official;
            copy.put("libraries", replacement);
            return copy;
        } catch (JSONException error) {
            throw new IOException("Could not build the pinned Mojo LWJGL 2 metadata overlay", error);
        }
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
