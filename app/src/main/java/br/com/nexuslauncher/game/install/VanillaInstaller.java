package br.com.nexuslauncher.game.install;

import br.com.nexuslauncher.download.LibraryDownloader;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/**
 * Installs official, unmodified Minecraft Java Edition releases into an app-private directory.
 * Downloads data only: no Java runtime, native libraries, process launch, authentication, or loaders.
 * Every saved artifact uses LibraryDownloader's HTTPS, bounds, integrity and atomic no-replace rules.
 * Use installAsync from UI code; its callbacks run on a worker thread and must be marshalled to UI.
 */
public final class VanillaInstaller {
    public static final String VERSION_MANIFEST_URL =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final int CONNECT_TIMEOUT = 10000, READ_TIMEOUT = 20000, BUFFER = 32768;
    private static final long MAX_MANIFEST = 16L * 1024 * 1024;
    private static final long MAX_VERSION_JSON = 32L * 1024 * 1024;
    private static final long MAX_CLIENT = 1024L * 1024 * 1024;
    private static final long MAX_LIBRARY = 512L * 1024 * 1024;
    private static final long MAX_TOTAL_LIBRARIES = 8L * 1024 * 1024 * 1024;
    private static final long MAX_ASSET_INDEX = 64L * 1024 * 1024;
    private static final long MAX_ASSET = 256L * 1024 * 1024;
    private static final long MAX_TOTAL_ASSETS = 12L * 1024 * 1024 * 1024;
    private static final int MAX_ASSET_COUNT = 200000;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._-]{1,80}");
    private static final Pattern HASH = Pattern.compile("[0-9a-fA-F]{40}");
    private static final Pattern MAVEN_PART = Pattern.compile("[A-Za-z0-9_.+-]+");
    private final File gameDirectory;
    private final LibraryDownloader downloader;
    private List<String> unsupportedNatives = Collections.emptyList();

    /** The supplied directory should be the app's private files directory or a child of it. */
    public VanillaInstaller(File gameDirectory) throws IOException {
        if (gameDirectory == null) throw new IllegalArgumentException("Game directory is required");
        if (!gameDirectory.exists() && !gameDirectory.mkdirs() && !gameDirectory.isDirectory())
            throw new IOException("Could not create game directory");
        if (!gameDirectory.isDirectory()) throw new IOException("Game path is not a directory");
        this.gameDirectory = gameDirectory.getCanonicalFile();
        this.downloader = new LibraryDownloader(this.gameDirectory, CONNECT_TIMEOUT, READ_TIMEOUT);
    }

    /** Installs a stable vanilla release synchronously. Run this method on a worker thread. */
    public synchronized InstallResult install(String versionId, CancellationToken cancellation,
                                               ProgressListener progress) throws IOException {
        if (versionId == null || !ID.matcher(versionId).matches())
            throw new IOException("Invalid Minecraft version id");
        CancellationToken token = cancellation == null ? NEVER_CANCELLED : cancellation;
        ProgressListener reporter = progress == null ? NO_PROGRESS : progress;
        unsupportedNatives = Collections.emptyList();
        checkCancelled(token);
        report(reporter, Stage.MANIFEST, versionId, 0, -1);
        JSONObject manifest = fetchJson(new URL(VERSION_MANIFEST_URL), MAX_MANIFEST, token);
        JSONObject entry = findRelease(manifest, versionId);
        String versionUrl = requiredUrl(entry.optString("url", null), "version JSON");
        String versionHash = requiredHash(entry.optString("sha1", null), "version JSON");
        String jsonPath = "versions/" + versionId + "/" + versionId + ".json";
        File jsonFile = new File(new File(gameDirectory, "versions/" + versionId), versionId + ".json");
        report(reporter, Stage.VERSION_JSON, versionId, 0, -1);
        downloader.download(jsonPath, new URL(versionUrl), -1, MAX_VERSION_JSON,
                versionHash, null, token);
        JSONObject version = readJsonFile(jsonFile, MAX_VERSION_JSON, token);
        JSONObject launchVersion = MojoLwjgl2GlfwMetadata.apply(version, versionHash);
        File launchVersionFile = jsonFile;
        if (launchVersion != version) {
            launchVersionFile = writeLaunchMetadata(versionId, launchVersion);
        }
        JSONObject downloads = launchVersion.optJSONObject("downloads");
        JSONObject client = downloads == null ? null : downloads.optJSONObject("client");
        if (client == null) throw new IOException("Version JSON has no client download");
        String clientUrl = requiredUrl(client.optString("url", null), "client JAR");
        String clientHash = requiredHash(client.optString("sha1", null), "client JAR");
        long clientSize = requiredSize(client, "client JAR");
        report(reporter, Stage.CLIENT, versionId, 0, clientSize);
        LibraryDownloader.DownloadResult clientResult = downloader.download(
                "versions/" + versionId + "/" + versionId + ".jar", new URL(clientUrl),
                clientSize, MAX_CLIENT, clientHash, null, token);
        report(reporter, Stage.CLIENT, versionId, clientResult.bytes, clientSize);
        List<String> libraryPaths = installLibraries(launchVersion, versionId, token, reporter);
        AssetInstall assets = installAssets(launchVersion, versionId, token, reporter);
        installLoggingConfig(launchVersion, token);
        String mainClass = launchVersion.optString("mainClass", "");
        if (mainClass.length() == 0) throw new IOException("Version JSON has no mainClass");
        JSONObject java = launchVersion.optJSONObject("javaVersion");
        int javaMajor = java == null ? -1 : java.optInt("majorVersion", -1);
        JSONObject args = launchVersion.optJSONObject("arguments");
        boolean modernArgs = args != null && args.optJSONArray("game") != null
                && args.optJSONArray("jvm") != null;
        boolean legacyArgs = !modernArgs && launchVersion.has("minecraftArguments");
        checkCancelled(token);
        report(reporter, Stage.COMPLETE, versionId, 1, 1);
        return new InstallResult(versionId, launchVersionFile, clientResult.file,
                new File(gameDirectory, "libraries"), assets == null ? null : assets.indexFile,
                assets == null ? "" : assets.indexId, assets == null ? 0 : assets.objectCount,
                mainClass, javaMajor, modernArgs, legacyArgs, libraryPaths,
                unsupportedNatives, assets != null && assets.virtualAssets,
                assets != null && assets.mapToResources);
    }

    /**
     * Downloads the client logging configuration declared by the version metadata.
     * The launch preparer requires this file (assets/log_configs/<id>) and passes
     * it as -Dlog4j.configurationFile; versions without logging metadata skip it.
     */
    private void installLoggingConfig(JSONObject version, CancellationToken token) throws IOException {
        JSONObject logging = version.optJSONObject("logging");
        if (logging == null) return;
        JSONObject client = logging.optJSONObject("client");
        if (client == null) return;
        JSONObject file = client.optJSONObject("file");
        if (file == null) return;
        String id = file.optString("id", null);
        if (id == null || !ID.matcher(id).matches())
            throw new IOException("Invalid logging configuration id");
        String url = requiredUrl(file.optString("url", null), "logging configuration");
        String sha1 = requiredHash(file.optString("sha1", null), "logging configuration");
        long size = requiredSize(file, "logging configuration");
        downloader.download("assets/log_configs/" + id, new URL(url), size,
                MAX_VERSION_JSON, sha1, null, token);
    }

    /**
     * Writes a launch-only overlay beside the official Mojang JSON. The original metadata remains
     * untouched so future updates and diagnostics can still compare against Mojang's source.
     */
    private File writeLaunchMetadata(String versionId, JSONObject metadata) throws IOException {
        File parent = new File(gameDirectory, "versions/" + versionId).getCanonicalFile();
        File expectedParent = new File(gameDirectory, "versions/" + versionId).getCanonicalFile();
        if (!parent.equals(expectedParent) || !parent.isDirectory())
            throw new IOException("Version metadata directory is unavailable");
        byte[] bytes = metadata.toString().getBytes(java.nio.charset.Charset.forName("UTF-8"));
        if (bytes.length == 0 || bytes.length > MAX_VERSION_JSON)
            throw new IOException("Launch metadata overlay exceeds the configured size limit");
        File temporary = File.createTempFile("nexus-version-", ".tmp", parent);
        File destination = new File(parent, versionId + ".nexus.json");
        try {
            FileOutputStream output = new FileOutputStream(temporary, false);
            try {
                output.write(bytes);
                output.flush();
                output.getFD().sync();
            } finally {
                output.close();
            }
            JSONObject verified = readJsonFile(temporary, MAX_VERSION_JSON, NEVER_CANCELLED);
            if (!versionId.equals(verified.optString("id", "")))
                throw new IOException("Launch metadata overlay has an unexpected version id");
            if (destination.exists() && !destination.delete())
                throw new IOException("Could not replace the previous launch metadata overlay");
            if (!temporary.renameTo(destination))
                throw new IOException("Could not publish the launch metadata overlay");
            return destination.getCanonicalFile();
        } finally {
            if (temporary.exists() && !temporary.delete()) {
                // A failed cleanup is reported only when no valid destination was published.
                if (!destination.isFile()) throw new IOException("Could not clean temporary metadata");
            }
        }
    }

    /** Starts one installation on a daemon worker. Listener callbacks execute on that worker. */
    public InstallTask installAsync(final String versionId, final Listener listener) {
        final InstallTask task = new InstallTask();
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    InstallResult result = install(versionId, task, new ProgressListener() {
                        @Override public void onProgress(Progress p) {
                            if (listener != null) try { listener.onProgress(p); }
                            catch (RuntimeException ignored) { }
                        }
                    });
                    // A cancellation arriving after install() has completed must not suppress the
                    // terminal callback: the files are already installed and the task would
                    // otherwise appear to hang forever without success or failure.
                    if (listener != null) try { listener.onSuccess(result); }
                    catch (RuntimeException ignored) { }
                } catch (IOException e) {
                    if (listener != null) try { listener.onFailure(e, task.isCancelled()
                            || e instanceof LibraryDownloader.DownloadCancelledException); }
                    catch (RuntimeException ignored) { }
                } catch (RuntimeException e) {
                    if (listener != null) try { listener.onFailure(
                            new IOException("Unexpected installer failure", e), task.isCancelled()); }
                    catch (RuntimeException ignored) { }
                }
            }
        }, "Nexus-Install-" + (versionId != null && ID.matcher(versionId).matches()
                ? versionId : "version"));
        worker.setDaemon(true);
        task.thread = worker;
        worker.start();
        return task;
    }

    public File getGameDirectory() { return gameDirectory; }

    private List<String> installLibraries(JSONObject version, String versionId,
            CancellationToken token, ProgressListener progress) throws IOException {
        JSONArray libraries = version.optJSONArray("libraries");
        if (libraries == null) return Collections.emptyList();
        if (libraries.length() > 10000) throw new IOException("Too many library entries");
        int selected = 0;
        long totalLibraryBytes = 0;
        for (int i = 0; i < libraries.length(); i++) {
            JSONObject lib = libraries.optJSONObject(i);
            if (lib == null || !rulesAllow(lib.optJSONArray("rules"))) continue;
            selected++;
            JSONObject dls = lib.optJSONObject("downloads");
            JSONObject artifact = dls == null ? null : dls.optJSONObject("artifact");
            boolean legacyMavenMetadata = artifact == null;
            if (legacyMavenMetadata) artifact = mavenArtifact(lib);
            String libraryName = lib.optString("name", String.valueOf(i));
            if (artifact != null && !isNativeArtifact(libraryName, artifact)) {
                // Older Mojang version manifests provide only Maven coordinates and a repository
                // URL for some libraries. Those records legitimately omit size and SHA-1.
                long artifactSize = optionalSize(artifact, "library " + libraryName);
                if (artifactSize >= 0) {
                    if (artifactSize > MAX_LIBRARY
                            || artifactSize > MAX_TOTAL_LIBRARIES - totalLibraryBytes)
                        throw new IOException("Library downloads exceed configured byte limits");
                    totalLibraryBytes += artifactSize;
                }
                String sha1 = optionalHash(artifact.optString("sha1", null),
                        "library " + libraryName);
                if (!legacyMavenMetadata && sha1 == null)
                    throw new IOException("Missing or invalid SHA-1 for library " + libraryName);
            }
            JSONObject classifiers = dls == null ? null : dls.optJSONObject("classifiers");
            if (dls != null && dls.has("classifiers") && classifiers == null)
                throw new IOException("Malformed native classifiers for library " + libraryName);
            if (classifiers != null) {
                Iterator<String> keys = classifiers.keys();
                while (keys.hasNext()) {
                    String classifier = keys.next();
                    if (!MojoLwjgl2GlfwCatalog.isSupportedNativeClassifier(libraryName, classifier))
                        continue;
                    JSONObject nativeArtifact = classifiers.optJSONObject(classifier);
                    if (nativeArtifact == null) throw new IOException("Malformed Mojo LWJGL ARM64 native artifact");
                    long nativeSize = requiredSize(nativeArtifact, "Mojo LWJGL ARM64 native artifact");
                    if (nativeSize > MAX_LIBRARY || nativeSize > MAX_TOTAL_LIBRARIES - totalLibraryBytes)
                        throw new IOException("Native library downloads exceed configured byte limits");
                    requiredHash(nativeArtifact.optString("sha1", null), "Mojo LWJGL ARM64 native artifact");
                    totalLibraryBytes += nativeSize;
                }
            }
        }
        int done = 0;
        long downloadedLibraryBytes = 0;
        List<String> installed = new ArrayList<String>();
        List<String> natives = new ArrayList<String>();
        for (int i = 0; i < libraries.length(); i++) {
            checkCancelled(token);
            JSONObject lib = libraries.optJSONObject(i);
            if (lib == null || !rulesAllow(lib.optJSONArray("rules"))) continue;
            String name = lib.optString("name", "library-" + i);
            JSONObject dls = lib.optJSONObject("downloads");
            JSONObject artifact = dls == null ? null : dls.optJSONObject("artifact");
            boolean legacyMavenMetadata = artifact == null;
            if (legacyMavenMetadata) artifact = mavenArtifact(lib);
            if (artifact != null && !isNativeArtifact(name, artifact)) {
                String path = artifact.optString("path", "");
                String url = requiredUrl(artifact.optString("url", null), "library " + name);
                long size = optionalSize(artifact, "library " + name);
                String sha1 = optionalHash(artifact.optString("sha1", null), "library " + name);
                if (!legacyMavenMetadata && sha1 == null)
                    throw new IOException("Missing or invalid SHA-1 for library " + name);
                if (path.length() == 0) throw new IOException("Library has no artifact path: " + name);
                long remaining = MAX_TOTAL_LIBRARIES - downloadedLibraryBytes;
                if (remaining <= 0) throw new IOException("Library downloads exceed configured byte limits");
                long maxDownload = Math.min(MAX_LIBRARY, remaining);
                if (size > maxDownload)
                    throw new IOException("Library downloads exceed configured byte limits");
                LibraryDownloader.DownloadResult result = downloader.download(
                        "libraries/" + path, new URL(url), size, maxDownload, sha1, null, token);
                if (result.bytes > remaining)
                    throw new IOException("Library downloads exceed configured byte limits");
                downloadedLibraryBytes += result.bytes;
                installed.add(path);
            } else if (artifact != null || isNativeCoordinate(name)) {
                natives.add(name + " [native artifact omitted for Android ARM64]");
            }
            JSONObject classifierMap = dls == null ? null : dls.optJSONObject("classifiers");
            if (classifierMap != null) {
                for (Iterator<String> it = classifierMap.keys(); it.hasNext();) {
                    String key = it.next();
                    if (MojoLwjgl2GlfwCatalog.isSupportedNativeClassifier(name, key)) {
                        JSONObject nativeArtifact = classifierMap.optJSONObject(key);
                        if (nativeArtifact == null)
                            throw new IOException("Malformed Mojo LWJGL ARM64 native artifact");
                        String nativePath = nativeArtifact.optString("path", "");
                        if (nativePath.length() == 0)
                            throw new IOException("Missing Mojo LWJGL ARM64 native path");
                        String nativeUrl = requiredUrl(nativeArtifact.optString("url", null),
                                "Mojo LWJGL ARM64 native archive");
                        long nativeSize = requiredSize(nativeArtifact, "Mojo LWJGL ARM64 native archive");
                        String nativeSha1 = requiredHash(nativeArtifact.optString("sha1", null),
                                "Mojo LWJGL ARM64 native archive");
                        long remaining = MAX_TOTAL_LIBRARIES - downloadedLibraryBytes;
                        if (nativeSize > MAX_LIBRARY || nativeSize > remaining)
                            throw new IOException("Native library downloads exceed configured byte limits");
                        LibraryDownloader.DownloadResult nativeResult = downloader.download(
                                "libraries/" + nativePath, new URL(nativeUrl), nativeSize,
                                Math.min(MAX_LIBRARY, remaining), nativeSha1, null, token);
                        downloadedLibraryBytes += nativeResult.bytes;
                        installed.add(nativePath);
                    } else if (key.toLowerCase(Locale.US).contains("natives")) {
                        natives.add(name + " [" + key + "]");
                    }
                }
            }
            JSONObject nativeMap = lib.optJSONObject("natives");
            if (nativeMap != null && nativeMap.has("linux")) {
                String mapping = nativeMap.optString("linux", "");
                if (mapping.length() > 0
                        && !MojoLwjgl2GlfwCatalog.isSupportedNativeMapping(name, mapping))
                    natives.add(name + " [native mapping: " + mapping + "]");
            }
            done++;
            report(progress, Stage.LIBRARIES, versionId, done, selected);
        }
        unsupportedNatives = Collections.unmodifiableList(natives);
        return Collections.unmodifiableList(installed);
    }

    private AssetInstall installAssets(JSONObject version, String versionId,
            CancellationToken token, ProgressListener progress) throws IOException {
        JSONObject meta = version.optJSONObject("assetIndex");
        if (meta == null) return null;
        String indexId = meta.optString("id", "");
        if (!ID.matcher(indexId).matches()) throw new IOException("Invalid asset index id");
        String url = requiredUrl(meta.optString("url", null), "asset index");
        String hash = requiredHash(meta.optString("sha1", null), "asset index");
        long size = requiredSize(meta, "asset index");
        report(progress, Stage.ASSET_INDEX, versionId, 0, size);
        LibraryDownloader.DownloadResult result = downloader.download(
                "assets/indexes/" + indexId + ".json", new URL(url), size,
                MAX_ASSET_INDEX, hash, null, token);
        JSONObject index = readJsonFile(result.file, MAX_ASSET_INDEX, token);
        JSONObject objects = index.optJSONObject("objects");
        if (objects == null) throw new IOException("Asset index has no objects map");
        if (objects.length() > MAX_ASSET_COUNT) throw new IOException("Too many asset objects");
        long aggregate = 0;
        for (Iterator<String> it = objects.keys(); it.hasNext();) {
            JSONObject object = objects.optJSONObject(it.next());
            if (object == null) throw new IOException("Invalid asset object record");
            long objectSize = requiredSize(object, "asset object");
            if (objectSize > MAX_ASSET || objectSize > MAX_TOTAL_ASSETS - aggregate)
                throw new IOException("Asset index exceeds configured download bounds");
            aggregate += objectSize;
        }
        int count = objects.length(), done = 0;
        for (Iterator<String> it = objects.keys(); it.hasNext();) {
            checkCancelled(token);
            JSONObject object = objects.optJSONObject(it.next());
            String objectHash = requiredHash(object.optString("hash", null), "asset object");
            long objectSize = requiredSize(object, "asset object");
            String prefix = objectHash.substring(0, 2);
            String relative = "assets/objects/" + prefix + "/" + objectHash;
            URL objectUrl = new URL("https://resources.download.minecraft.net/" + prefix
                    + "/" + objectHash);
            downloader.download(relative, objectUrl, objectSize, MAX_ASSET, objectHash, null, token);
            report(progress, Stage.ASSETS, versionId, ++done, count);
        }
        report(progress, Stage.ASSET_INDEX, versionId, result.bytes, size);
        return new AssetInstall(result.file, indexId, count, index.optBoolean("virtual", false),
                index.optBoolean("map_to_resources", false));
    }

    private static boolean isNativeArtifact(String name, JSONObject artifact) {
        if (isNativeCoordinate(name)) return true;
        String path = artifact.optString("path", "").toLowerCase(Locale.US);
        return path.contains("/natives-") || path.contains("-natives-");
    }

    private static boolean isNativeCoordinate(String name) {
        if (name == null) return false;
        String[] parts = name.toLowerCase(Locale.US).split(":", -1);
        return parts.length == 4 && parts[3].contains("natives");
    }

    private static JSONObject mavenArtifact(JSONObject library) throws IOException {
        String coordinate = library.optString("name", "");
        // Mojo's LWJGL2 platform entry contains only an ARM64 native classifier. It is not
        // a classpath JAR and must never fall back to Mojang's desktop Maven artifact.
        if (MojoLwjgl2GlfwCatalog.isMojoPlatformCoordinate(coordinate)) return null;
        if (coordinate.length() == 0) return null;
        String[] parts = coordinate.split(":", -1);
        if (parts.length < 3 || parts.length > 4) return null;
        String group = parts[0], artifact = parts[1], versionExt = parts[2];
        String classifier = parts.length == 4 ? parts[3] : null;
        String version = versionExt, extension = "jar";
        int at = versionExt.lastIndexOf('@');
        if (at >= 0) { version = versionExt.substring(0, at); extension = versionExt.substring(at + 1); }
        if (!safeGroup(group) || !MAVEN_PART.matcher(artifact).matches()
                || !MAVEN_PART.matcher(version).matches()
                || !MAVEN_PART.matcher(extension).matches()
                || (classifier != null && !MAVEN_PART.matcher(classifier).matches()))
            throw new IOException("Unsafe Maven coordinate: " + coordinate);
        String path = group.replace('.', '/') + "/" + artifact + "/" + version + "/"
                + artifact + "-" + version + (classifier == null ? "" : "-" + classifier)
                + "." + extension;
        String repository = library.optString("url", "https://libraries.minecraft.net/");
        if (!repository.endsWith("/")) repository += "/";
        String safeRepository = requiredUrl(repository, "library repository");
        URL base = new URL(safeRepository);
        URL artifactUrl = new URL(base, path);
        JSONObject result = new JSONObject();
        try {
            result.put("path", path);
            result.put("url", artifactUrl.toExternalForm());
            return result;
        } catch (JSONException e) {
            throw new IOException("Could not construct library metadata", e);
        }
    }

    private static boolean safeGroup(String group) {
        if (group.length() == 0) return false;
        for (String part : group.split("\\.", -1))
            if (!MAVEN_PART.matcher(part).matches()) return false;
        return true;
    }

    /** Mojang's rules are ordered; unknown feature flags deliberately fail closed. */
    private static boolean rulesAllow(JSONArray rules) {
        if (rules == null || rules.length() == 0) return true;
        boolean allowed = false;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) continue;
            String action = rule.optString("action", "");
            if (!"allow".equals(action) && !"disallow".equals(action)) continue;
            if (ruleMatches(rule)) allowed = "allow".equals(action);
        }
        return allowed;
    }

    private static boolean ruleMatches(JSONObject rule) {
        JSONObject os = rule.optJSONObject("os");
        if (os != null) {
            String name = os.optString("name", "");
            // Android uses the Linux kernel ABI. This matches Mojang's linux rules while
            // keeping Windows/macOS-only artifacts out of the Android installation.
            if (name.length() > 0 && !"linux".equals(name)) return false;
            String arch = os.optString("arch", "");
            if (arch.length() > 0 && !matchesRegex(arch, normalizedArchitecture())) return false;
            String version = os.optString("version", "");
            if (version.length() > 0
                    && !matchesRegex(version, System.getProperty("os.version", ""))) return false;
        }
        JSONObject features = rule.optJSONObject("features");
        if (features == null) return true;
        // Installation does not enable optional launch-time features. Mojang's ordered
        // rules still need false-valued feature predicates to match (e.g. demo/quick-play).
        for (Iterator<String> it = features.keys(); it.hasNext();) {
            String feature = it.next();
            Object expected = features.opt(feature);
            if (!(expected instanceof Boolean) || ((Boolean) expected).booleanValue()) return false;
        }
        return true;
    }

    private static String normalizedArchitecture() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.US);
        if ("arm64".equals(arch) || "armv8".equals(arch)) return "aarch64";
        if ("amd64".equals(arch)) return "x86_64";
        return arch;
    }

    private static boolean matchesRegex(String regex, String value) {
        try { return Pattern.compile(regex).matcher(value).matches(); }
        catch (RuntimeException e) { return false; }
    }

    private static JSONObject findRelease(JSONObject manifest, String id) throws IOException {
        JSONArray versions = manifest.optJSONArray("versions");
        if (versions == null || versions.length() > 10000)
            throw new IOException("Official version manifest is missing or invalid");
        for (int i = 0; i < versions.length(); i++) {
            JSONObject item = versions.optJSONObject(i);
            if (item != null && id.equals(item.optString("id", ""))) {
                String type = item.optString("type", "");
                if (!("release".equals(type) || "snapshot".equals(type)
                        || "old_beta".equals(type) || "old_alpha".equals(type))) {
                    throw new IOException("Unsupported Mojang version type: " + type);
                }
                return item;
            }
        }
        throw new IOException("Minecraft version not found in the official manifest: " + id);
    }

    private static JSONObject fetchJson(URL url, long limit, CancellationToken token)
            throws IOException {
        try { return new JSONObject(new String(fetchBytes(url, limit, token), "UTF-8")); }
        catch (JSONException e) { throw new IOException("Server returned invalid JSON", e); }
    }

    private static JSONObject readJsonFile(File file, long limit, CancellationToken token)
            throws IOException {
        long length = file.length();
        if (length < 1 || length > limit) throw new IOException("Downloaded JSON has invalid size");
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(length, 1024 * 1024));
        InputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[BUFFER];
            int count;
            while ((count = in.read(buffer)) != -1) {
                checkCancelled(token);
                if ((long) count > limit - out.size()) throw new IOException("JSON exceeds size limit");
                out.write(buffer, 0, count);
            }
        } finally { in.close(); }
        try { return new JSONObject(new String(out.toByteArray(), "UTF-8")); }
        catch (JSONException e) { throw new IOException("Downloaded file is not valid JSON", e); }
    }

    private static byte[] fetchBytes(URL initial, long limit, CancellationToken token)
            throws IOException {
        URL current = initial;
        for (int redirects = 0; ; redirects++) {
            validateHttps(current);
            HttpsURLConnection connection = (HttpsURLConnection) current.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT);
            connection.setReadTimeout(READ_TIMEOUT);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", "NexusLauncher-VanillaInstaller/1");
            try {
                checkCancelled(token);
                int status = connection.getResponseCode();
                if (isRedirect(status)) {
                    String location = connection.getHeaderField("Location");
                    if (redirects >= 5 || location == null || location.trim().length() == 0)
                        throw new IOException("Invalid or excessive HTTPS redirect");
                    current = new URL(current, location.trim());
                    validateHttps(current);
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK)
                    throw new IOException("Official manifest request returned HTTP " + status);
                String encoding = connection.getHeaderField("Content-Encoding");
                if (encoding != null && encoding.trim().length() > 0
                        && !"identity".equalsIgnoreCase(encoding.trim()))
                    throw new IOException("Compressed JSON responses are not accepted");
                long contentLength = parseLength(connection.getHeaderField("Content-Length"));
                if (contentLength > limit) throw new IOException("JSON response exceeds size limit");
                ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(
                        contentLength < 0 ? 8192 : contentLength, 65536));
                InputStream in = connection.getInputStream();
                try {
                    byte[] buffer = new byte[BUFFER];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        checkCancelled(token);
                        if (read == 0) continue;
                        if ((long) read > limit - out.size())
                            throw new IOException("JSON response exceeds size limit");
                        out.write(buffer, 0, read);
                    }
                } finally { in.close(); }
                if (contentLength >= 0 && out.size() != contentLength)
                    throw new IOException("JSON response does not match Content-Length");
                if (out.size() == 0) throw new IOException("Official server returned empty JSON");
                return out.toByteArray();
            } finally { connection.disconnect(); }
        }
    }

    private static void validateHttps(URL url) throws IOException {
        try {
            URI uri = url.toURI();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getHost().length() == 0 || uri.getUserInfo() != null
                    || uri.getFragment() != null)
                throw new IOException("Only credential-free HTTPS URLs are permitted");
        } catch (URISyntaxException e) { throw new IOException("Invalid HTTPS URL", e); }
    }

    private static String requiredUrl(String value, String description) throws IOException {
        if (value == null || value.length() == 0) throw new IOException("Missing URL for " + description);
        try {
            URL url = new URL(value);
            validateHttps(url);
            return url.toExternalForm();
        } catch (IOException e) { throw new IOException("Invalid HTTPS URL for " + description, e); }
    }

    private static String requiredHash(String value, String description) throws IOException {
        if (value == null || !HASH.matcher(value).matches())
            throw new IOException("Missing or invalid SHA-1 for " + description);
        return value.toLowerCase(Locale.US);
    }

    private static String optionalHash(String value, String description) throws IOException {
        return value == null || value.length() == 0 ? null : requiredHash(value, description);
    }

    private static long requiredSize(JSONObject object, String description) throws IOException {
        long size = optionalSize(object, description);
        if (size < 0) throw new IOException("Missing size for " + description);
        return size;
    }

    private static long optionalSize(JSONObject object, String description) throws IOException {
        if (!object.has("size") || object.isNull("size")) return -1;
        Object value = object.opt("size");
        if (!(value instanceof Number)) throw new IOException("Invalid size for " + description);
        long size = ((Number) value).longValue();
        if (size < 0) throw new IOException("Negative size for " + description);
        return size;
    }

    private static long parseLength(String value) throws IOException {
        if (value == null) return -1;
        String s = value.trim();
        if (s.length() == 0) throw new IOException("Invalid Content-Length");
        for (int i = 0; i < s.length(); i++)
            if (s.charAt(i) < '0' || s.charAt(i) > '9') throw new IOException("Invalid Content-Length");
        try { return Long.parseLong(s); }
        catch (NumberFormatException e) { throw new IOException("Invalid Content-Length", e); }
    }

    private static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    private static void checkCancelled(CancellationToken token) throws IOException {
        if (Thread.currentThread().isInterrupted() || token.isCancelled())
            throw new LibraryDownloader.DownloadCancelledException();
    }

    private static void report(ProgressListener listener, Stage stage, String id,
                               long completed, long total) {
        try { listener.onProgress(new Progress(stage, id, completed, total)); }
        catch (RuntimeException ignored) { }
    }

    private static final CancellationToken NEVER_CANCELLED = new CancellationToken() {
        @Override public boolean isCancelled() { return false; }
    };
    private static final ProgressListener NO_PROGRESS = new ProgressListener() {
        @Override public void onProgress(Progress progress) { }
    };

    public interface CancellationToken extends LibraryDownloader.CancellationToken { }
    public interface ProgressListener { void onProgress(Progress progress); }
    public interface Listener extends ProgressListener {
        void onSuccess(InstallResult result);
        void onFailure(IOException error, boolean cancelled);
    }

    public enum Stage { MANIFEST, VERSION_JSON, CLIENT, LIBRARIES, ASSET_INDEX, ASSETS, COMPLETE }

    public static final class Progress {
        public final Stage stage;
        public final String versionId;
        /** Number of completed files/bytes, depending on stage; -1 means unknown. */
        public final long completed;
        public final long total;
        private Progress(Stage stage, String versionId, long completed, long total) {
            this.stage = stage;
            this.versionId = versionId;
            this.completed = completed;
            this.total = total;
        }
    }

    public static final class InstallTask implements CancellationToken {
        private volatile boolean cancelled;
        private volatile Thread thread;
        public void cancel() {
            cancelled = true;
            Thread t = thread;
            if (t != null) t.interrupt();
        }
        @Override public boolean isCancelled() { return cancelled; }
    }

    /** Immutable installation paths and launch metadata; unsupported desktop natives are explicit. */
    public static final class InstallResult {
        public final String versionId;
        public final File versionJson;
        public final File clientJar;
        public final File librariesDirectory;
        public final File assetIndexFile;
        public final String assetIndexId;
        public final int assetObjectCount;
        public final String mainClass;
        /** -1 when the official version JSON does not declare a Java major version. */
        public final int requiredJavaMajor;
        public final boolean hasModernArguments;
        public final boolean hasLegacyArguments;
        /** Paths relative to the libraries directory. */
        public final List<String> libraryPaths;
        public final List<String> unsupportedNativeLibraries;
        public final boolean requiresVirtualAssets;
        public final boolean mapsAssetsToResources;

        private InstallResult(String versionId, File versionJson, File clientJar,
                File librariesDirectory, File assetIndexFile, String assetIndexId,
                int assetObjectCount, String mainClass, int requiredJavaMajor,
                boolean hasModernArguments, boolean hasLegacyArguments, List<String> libraryPaths,
                List<String> unsupportedNativeLibraries, boolean requiresVirtualAssets,
                boolean mapsAssetsToResources) {
            this.versionId = versionId;
            this.versionJson = versionJson;
            this.clientJar = clientJar;
            this.librariesDirectory = librariesDirectory;
            this.assetIndexFile = assetIndexFile;
            this.assetIndexId = assetIndexId;
            this.assetObjectCount = assetObjectCount;
            this.mainClass = mainClass;
            this.requiredJavaMajor = requiredJavaMajor;
            this.hasModernArguments = hasModernArguments;
            this.hasLegacyArguments = hasLegacyArguments;
            this.libraryPaths = Collections.unmodifiableList(new ArrayList<String>(libraryPaths));
            this.unsupportedNativeLibraries = Collections.unmodifiableList(
                    new ArrayList<String>(unsupportedNativeLibraries));
            this.requiresVirtualAssets = requiresVirtualAssets;
            this.mapsAssetsToResources = mapsAssetsToResources;
        }
    }

    private static final class AssetInstall {
        final File indexFile;
        final String indexId;
        final int objectCount;
        final boolean virtualAssets;
        final boolean mapToResources;
        AssetInstall(File indexFile, String indexId, int objectCount,
                     boolean virtualAssets, boolean mapToResources) {
            this.indexFile = indexFile;
            this.indexId = indexId;
            this.objectCount = objectCount;
            this.virtualAssets = virtualAssets;
            this.mapToResources = mapToResources;
        }
    }
}
