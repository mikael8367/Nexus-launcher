package br.com.nexuslauncher.game.launch;

import br.com.nexuslauncher.runtime.VersionRequirements;
import br.com.nexuslauncher.game.install.MojoLwjgl2GlfwCatalog;
import br.com.nexuslauncher.game.install.MojoLwjgl2GlfwMetadata;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.Set;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Safely prepares a vanilla-style invocation from installed official launcher metadata.
 * This does not download, authenticate, start Java or claim Android runtime compatibility.
 * All paths, runtime details, credentials and platform are supplied explicitly for independent
 * installer/runtime/UI integration. Invoke off the UI thread. Tokens are never logged. A returned
 * plan is not launchable until a validated Android JNI/runtime adapter exists.
 */
public final class LaunchInvocationPreparer {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_JSON = 4 * 1024 * 1024, MAX_LIBRARIES = 4096;
    // Integrity work is bounded: 1 GiB per client/library/asset object, 2 GiB across
    // classpath library reads, 1 GiB across native archive reads, a 4 MiB index, 100,000 assets,
    // and 4 GiB total unique asset bytes per preparation.
    private static final long MAX_CHECKED_ARTIFACT = 1024L * 1024L * 1024L;
    private static final long MAX_LIBRARY_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final long MAX_NATIVE_ARCHIVE_BYTES = 1024L * 1024L * 1024L;
    private static final long MAX_NATIVE_EXTRACTION_ARCHIVE_BYTES = 128L * 1024L * 1024L;
    private static final long MAX_ASSET_BYTES = 4L * 1024L * 1024L * 1024L;
    private static final int MAX_ASSET_OBJECTS = 100000;
    private static final int MAX_ARGUMENTS = 4096, MAX_ARGUMENT_LENGTH = 16384, MAX_DEPTH = 16;
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,127}");
    private LaunchInvocationPreparer() { }

    /** Requires all referenced artifacts to be installed and verifies them before returning. */
    public static LaunchPlan prepare(Request r) throws IOException {
        if (r == null) throw new IllegalArgumentException("Request is required");
        File versions = dir(r.versionsDirectory, "versions directory");
        File libraries = dir(r.librariesDirectory, "libraries directory");
        File assets = dir(r.assetsDirectory, "assets directory");
        File game = dir(r.gameDirectory, "game directory");
        File natives = dir(r.nativesDirectory, "native directory");
        File selected = contained(versions, r.versionJson, "version JSON");
        JSONObject metadata = effective(selected, versions, new HashSet<String>(), 0);
        String id = string(metadata, "id", "version id"); validId(id);
        String main = string(metadata, "mainClass", "mainClass");
        if (!main.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*"))
            throw new IOException("Invalid mainClass");
        int javaMajor = javaRequirement(metadata);
        validateRuntime(r.runtime, javaMajor, r.platform);
        if (r.memoryMb < 512 || r.memoryMb > 4096) throw new IOException("Memory must be 512–4096 MB");
        validateName(r.identity.username);
        validateFeatures(r.features);

        JSONObject assetIndex = metadata.optJSONObject("assetIndex");
        String assetId = assetIndex == null ? null : assetIndex.optString("id", null);
        if (assetId == null || !ID.matcher(assetId).matches()) throw new IOException("Missing or invalid assetIndex id");
        File indexFile = contained(assets, new File(new File(assets, "indexes"), assetId + ".json"), "asset index");
        verifyArtifact(indexFile, assetIndex, "asset index", MAX_JSON, false);
        JSONObject parsedAssetIndex = readJson(indexFile, "asset index");
        verifyAssetObjects(parsedAssetIndex, assets);

        String inheritedGame = metadata.optString("inheritsFrom", null);
        String defaultJarId = inheritedGame == null || inheritedGame.length() == 0 ? id : inheritedGame;
        String jarId = metadata.optString("jar", defaultJarId);
        validId(jarId);
        File client = contained(versions, new File(new File(versions, jarId), jarId + ".jar"), "client jar");
        JSONObject downloads = metadata.optJSONObject("downloads");
        if (metadata.has("downloads") && downloads == null) throw new IOException("Malformed client downloads metadata");
        JSONObject clientInfo = downloads == null ? null : downloads.optJSONObject("client");
        if (downloads != null && downloads.has("client") && clientInfo == null)
            throw new IOException("Malformed client artifact metadata");
        verifyArtifact(client, clientInfo, "client jar", MAX_CHECKED_ARTIFACT, false);

        List<File> jars = libraryFiles(metadata, libraries, r.platform, r.features);
        jars.add(0, client);
        String classpath = join(jars, r.platform.classpathSeparator);
        validateNatives(metadata, libraries, natives, r.extractedNativeFiles, r.platform, r.features);
        File additionalNativeLibraries = r.additionalNativeLibraryDirectory == null ? null
                : dir(r.additionalNativeLibraryDirectory, "additional native library directory");
        String javaLibraryPath = GameNativeLibraryPath.compose(natives, additionalNativeLibraries,
                r.extractedNativeFiles);
        Map<String,String> vars = placeholders(r, id, assetId, game, assets, natives, libraries, classpath);
        List<String> jvm = arguments(metadata, "jvm", r.platform, r.features, vars);
        String loggingArgument = loggingArgument(metadata, assets);
        if (loggingArgument != null) {
            for (String arg : jvm) {
                if (arg.startsWith("-Dlog4j.configurationFile"))
                    throw new IOException("Conflicting logging configuration in JVM arguments");
            }
            jvm.add(loggingArgument);
        }
        List<String> gameArgs;
        JSONObject modern = metadata.optJSONObject("arguments");
        boolean hasModernGame = modern != null && modern.has("game");
        if (hasModernGame && metadata.has("minecraftArguments"))
            throw new IOException("Ambiguous modern and legacy Minecraft arguments");
        if (hasModernGame) {
            gameArgs = arguments(metadata, "game", r.platform, r.features, vars);
        } else {
            Object legacyValue = metadata.opt("minecraftArguments");
            if (!(legacyValue instanceof String))
                throw new IOException("No valid modern or legacy Minecraft arguments");
            gameArgs = new ArrayList<String>();
            for (String token : splitLegacy((String) legacyValue)) gameArgs.add(expand(token, vars));
        }
        rejectUnsafeJvm(jvm, classpath);
        List<String> finalJvm = new ArrayList<String>();
        finalJvm.add("-Xms256M"); finalJvm.add("-Xmx" + r.memoryMb + "M");
        finalJvm.add("-Djava.library.path=" + javaLibraryPath);
        // LWJGL 2 uses its own extraction/lookup property for platform natives. Keep it
        // pointed at the complete checked search path (including content-addressed extraction
        // subdirectories), while java.library.path uses the same app-first ordering.
        addProtectedRuntimeProperty(finalJvm, "org.lwjgl.librarypath", javaLibraryPath);
        finalJvm.add("-cp"); finalJvm.add(classpath);
        for (int i = 0; i < jvm.size(); i++) {
            String arg = jvm.get(i);
            if ("-cp".equals(arg) || "-classpath".equals(arg)) {
                if (i + 1 >= jvm.size() || !classpath.equals(jvm.get(i + 1)))
                    throw new IOException("Metadata contains a noncanonical classpath");
                i++; continue;
            }
            if (arg.startsWith("-Djava.library.path=")) {
                // Metadata may name only the checked instance natives directory.
                // Its value is replaced by our app-first combined path above.
                if (!("-Djava.library.path=" + natives.getCanonicalPath()).equals(arg))
                    throw new IOException("Metadata attempted to replace the checked native directory");
                continue;
            }
            if ("-Djava.library.path".equals(arg))
                throw new IOException("Metadata attempted to replace the checked native directory");
            if (arg.startsWith("-Dorg.lwjgl.librarypath=")) {
                // Same protection as java.library.path: metadata may name only the checked
                // instance natives directory; our app-first path above always wins.
                if (!("-Dorg.lwjgl.librarypath=" + natives.getCanonicalPath()).equals(arg))
                    throw new IOException("Metadata attempted to replace the checked LWJGL native directory");
                continue;
            }
            if ("-Dorg.lwjgl.librarypath".equals(arg))
                throw new IOException("Metadata attempted to replace the checked LWJGL native directory");
            finalJvm.add(arg);
        }

        // Java 8 on Android needs explicit homes and process settings. These values are derived
        // from canonical app-private paths, never accepted blindly from version metadata.
        File javaExecutable = r.runtime.javaExecutable.getCanonicalFile();
        File javaBin = javaExecutable.getParentFile();
        File javaHome = javaBin == null ? null : javaBin.getParentFile();
        if (javaHome == null || !javaHome.isDirectory()
                || !r.runtime.javaExecutable.getAbsoluteFile().equals(javaExecutable)) {
            throw new IOException("JAVA_HOME não pôde ser derivado do bin/java verificado.");
        }
        if (r.temporaryDirectory == null) throw new IOException("A pasta temporária do aplicativo não foi informada.");
        File temporaryDirectory = r.temporaryDirectory.getCanonicalFile();
        if (!r.temporaryDirectory.getAbsoluteFile().equals(temporaryDirectory)
                || !temporaryDirectory.isDirectory() || !temporaryDirectory.canWrite()) {
            throw new IOException("A pasta temporária do aplicativo é inválida ou não permite escrita.");
        }
        addProtectedRuntimeProperty(finalJvm, "java.home", javaHome.getPath());
        addProtectedRuntimeProperty(finalJvm, "java.io.tmpdir", temporaryDirectory.getPath());
        addProtectedRuntimeProperty(finalJvm, "user.home", game.getCanonicalPath());
        addProtectedRuntimeProperty(finalJvm, "user.dir", game.getCanonicalPath());
        addProtectedRuntimeProperty(finalJvm, "user.language", "en");
        addProtectedRuntimeProperty(finalJvm, "user.country", "US");
        addProtectedRuntimeProperty(finalJvm, "os.name", "Linux");
        addProtectedRuntimeProperty(finalJvm, "os.version", r.platform.osVersion);
        addProtectedRuntimeProperty(finalJvm, "user.timezone", TimeZone.getDefault().getID());
        addProtectedRuntimeProperty(finalJvm, "log4j2.formatMsgNoLookups", "true");
        addProtectedRuntimeProperty(finalJvm, "jdk.lang.Process.launchMechanism", "FORK");
        if (r.additionalNativeLibraryDirectory != null) {
            File appNatives = r.additionalNativeLibraryDirectory.getCanonicalFile();
            if (!r.additionalNativeLibraryDirectory.getAbsoluteFile().equals(appNatives)
                    || !appNatives.isDirectory()) {
                throw new IOException("O diretório nativo Android do aplicativo é inválido.");
            }
            addProtectedRuntimeProperty(finalJvm, "jna.boot.library.path", appNatives.getPath());
        }
        noPlaceholders(finalJvm); noPlaceholders(gameArgs);
        validateJniArgumentVector(finalJvm, main, gameArgs);
        return new LaunchPlan(id, javaMajor, r.runtime.javaExecutable.getCanonicalFile(), main,
                game, assets, indexFile, assetId, natives, classpath, finalJvm, gameArgs);
    }

    private static JSONObject effective(File file, File root, Set<String> visited, int depth) throws IOException {
        if (depth >= MAX_DEPTH) throw new IOException("Version inheritance exceeds safety limit");
        String canonical = file.getCanonicalPath();
        if (!visited.add(canonical)) throw new IOException("Version inheritance cycle detected");
        JSONObject child = readJson(file, "version metadata");
        validateArgumentMetadata(child);
        String id = string(child, "id", "version id"); validId(id);
        String parentId = child.optString("inheritsFrom", null);
        JSONObject result;
        if (parentId == null || parentId.length() == 0) result = copy(child);
        else {
            validId(parentId);
            File parentOfficial = contained(root,
                    new File(new File(root, parentId), parentId + ".json"), "parent metadata");
            if (!parentOfficial.isFile())
                throw new IOException("Inherited version metadata missing: " + parentId);
            File parentFile = MojoLwjgl2GlfwMetadata.selectForLaunch(parentOfficial, parentId);
            JSONObject effectiveParent = effective(parentFile, root, visited, depth + 1);
            if (!parentId.equals(effectiveParent.optString("id", null)))
                throw new IOException("Inherited metadata id does not match its requested parent");
            result = merge(effectiveParent, child);
        }
        visited.remove(canonical);
        return MojoLwjgl2GlfwMetadata.applyForEffectiveLaunch(result);
    }

    /** Validate both modern and legacy argument schemas before inheritance can hide malformed data. */
    private static void validateArgumentMetadata(JSONObject metadata) throws IOException {
        JSONObject modern = metadata.optJSONObject("arguments");
        if (metadata.has("minecraftArguments") && modern != null && modern.has("game"))
            throw new IOException("Ambiguous modern and legacy Minecraft arguments");
        if (metadata.has("minecraftArguments")) {
            Object legacy = metadata.opt("minecraftArguments");
            if (!(legacy instanceof String) || ((String) legacy).length() > 256 * 1024)
                throw new IOException("Malformed legacy Minecraft arguments");
        }
        if (!metadata.has("arguments")) return;
        Object raw = metadata.opt("arguments");
        if (!(raw instanceof JSONObject)) throw new IOException("Malformed modern arguments metadata");
        JSONObject args = (JSONObject) raw;
        validateArgumentList(args, "jvm");
        validateArgumentList(args, "game");
    }

    private static void validateArgumentList(JSONObject args, String key) throws IOException {
        if (!args.has(key)) return;
        Object raw = args.opt(key);
        if (!(raw instanceof JSONArray)) throw new IOException("Malformed " + key + " arguments metadata");
        JSONArray list = (JSONArray) raw;
        if (list.length() > MAX_ARGUMENTS) throw new IOException("Too many metadata arguments");
        for (int i = 0; i < list.length(); i++) {
            Object item = list.opt(i);
            if (item instanceof String) {
                if (((String) item).length() > MAX_ARGUMENT_LENGTH)
                    throw new IOException("Metadata argument is too long");
                continue;
            }
            if (!(item instanceof JSONObject)) throw new IOException("Argument must be string or rule object");
            JSONObject conditional = (JSONObject) item;
            if (!conditional.has("value")) throw new IOException("Conditional argument has no value");
            Object value = conditional.opt("value");
            if (value instanceof String) {
                if (((String) value).length() > MAX_ARGUMENT_LENGTH)
                    throw new IOException("Metadata argument is too long");
            } else if (value instanceof JSONArray) {
                JSONArray values = (JSONArray) value;
                if (values.length() > MAX_ARGUMENTS) throw new IOException("Too many conditional arguments");
                for (int j = 0; j < values.length(); j++) {
                    Object one = values.opt(j);
                    if (!(one instanceof String) || ((String) one).length() > MAX_ARGUMENT_LENGTH)
                        throw new IOException("Argument list must contain bounded strings");
                }
            } else throw new IOException("Conditional argument value must be a string or string array");
            validateRules(conditional);
        }
    }

    private static void validateRules(JSONObject conditional) throws IOException {
        if (!conditional.has("rules")) return;
        Object raw = conditional.opt("rules");
        if (!(raw instanceof JSONArray)) throw new IOException("Malformed argument rules");
        JSONArray rules = (JSONArray) raw;
        if (rules.length() > 128) throw new IOException("Too many argument rules");
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null) throw new IOException("Malformed argument rule");
            String action = rule.optString("action", null);
            if (!"allow".equals(action) && !"disallow".equals(action))
                throw new IOException("Malformed argument rule action");
            if (rule.has("os")) {
                JSONObject os = rule.optJSONObject("os");
                if (os == null) throw new IOException("Malformed operating-system rule");
                validateRulePattern(os, "arch");
                validateRulePattern(os, "version");
                if (os.has("name") && !(os.opt("name") instanceof String))
                    throw new IOException("Malformed operating-system name rule");
            }
            if (rule.has("features")) {
                JSONObject features = rule.optJSONObject("features");
                if (features == null) throw new IOException("Malformed feature rule");
                JSONArray names = features.names();
                for (int j = 0; j < features.length(); j++) {
                    String name = names == null ? null : names.optString(j, null);
                    if (name == null || !(features.opt(name) instanceof Boolean))
                        throw new IOException("Malformed feature rule value");
                }
            }
        }
    }

    private static void validateRulePattern(JSONObject os, String key) throws IOException {
        if (!os.has(key)) return;
        Object raw = os.opt(key);
        if (!(raw instanceof String)) throw new IOException("Malformed operating-system pattern");
        try { Pattern.compile((String) raw); }
        catch (RuntimeException e) { throw new IOException("Invalid operating-system pattern", e); }
    }

    /** Child scalar values override parent; ordered library/argument lists are inherited then appended. */
    private static JSONObject merge(JSONObject parent, JSONObject child) throws IOException {
        try {
            JSONObject out = copy(parent);
            JSONArray pl = parent.optJSONArray("libraries"), cl = child.optJSONArray("libraries");
            JSONArray pArgs = null, cArgs = null;
            JSONObject pa = parent.optJSONObject("arguments"), ca = child.optJSONObject("arguments");
            if (pa != null) pArgs = pa.optJSONArray("jvm");
            if (ca != null) cArgs = ca.optJSONArray("jvm");
            for (int i = 0; i < child.length(); i++) {
                String key = child.names().getString(i);
                if (!"libraries".equals(key) && !"arguments".equals(key)) out.put(key, child.get(key));
            }
            if (pl != null || cl != null) out.put("libraries", concat(pl, cl));
            if (pa != null || ca != null) {
                JSONObject args = pa == null ? new JSONObject() : copy(pa);
                if (child.has("minecraftArguments")) args.remove("game");
                if (ca != null) for (int i=0; i<ca.length(); i++) {
                    String key=ca.names().getString(i); JSONArray a=args.optJSONArray(key), b=ca.optJSONArray(key);
                    if (a != null && b != null) args.put(key, concat(a,b)); else args.put(key, ca.get(key));
                }
                out.put("arguments", args);
            }
            // A child game argument list replaces an inherited legacy argument string.
            if (ca != null && ca.has("game")) out.remove("minecraftArguments");
            // Legacy arguments are inherited only if the child did not define its own.
            if (child.has("minecraftArguments")) out.put("minecraftArguments", child.get("minecraftArguments"));
            return out;
        } catch (JSONException e) { throw new IOException("Could not merge inherited metadata", e); }
    }
    private static JSONArray concat(JSONArray a, JSONArray b) throws JSONException {
        JSONArray out=new JSONArray(); append(out,a); append(out,b); return out;
    }
    private static void append(JSONArray out, JSONArray in) throws JSONException {
        if(in!=null) for(int i=0;i<in.length();i++) out.put(in.get(i));
    }
    private static JSONObject copy(JSONObject in) throws IOException {
        try { return new JSONObject(in.toString()); } catch(JSONException e) { throw new IOException("Invalid metadata",e); }
    }

    private static int javaRequirement(JSONObject m) throws IOException {
        if (!m.has("javaVersion")) return VersionRequirements.LEGACY_JAVA_MAJOR_VERSION;
        JSONObject j=m.optJSONObject("javaVersion"); Object raw=j==null?null:j.opt("majorVersion");
        if (!(raw instanceof Number) || !raw.toString().matches("[0-9]{1,3}")) throw new IOException("Malformed Java version requirement");
        int n; try { n=Integer.parseInt(raw.toString()); } catch(NumberFormatException e) { throw new IOException("Invalid Java requirement",e); }
        if(n!=8 && n!=17 && n!=21 && n!=25) throw new IOException("Unsupported Android runtime requirement: Java "+n);
        return n;
    }
    private static void validateRuntime(RuntimeInfo r,int required,Platform p) throws IOException {
        if(r==null || r.javaExecutable==null || !r.javaExecutable.isFile()
                || r.javaExecutable.length()==0 || !r.javaExecutable.canExecute())
            throw new IOException("Selected Java runtime executable is missing or not executable");
        if(!r.arm64) throw new IOException("Refusing an unverified non-ARM64 Java runtime");
        if(!"linux".equals(p.minecraftOsName) || !":".equals(p.classpathSeparator)
                || !("aarch64".equalsIgnoreCase(p.architecture)||"arm64".equalsIgnoreCase(p.architecture)))
            throw new IOException("Android launch preparation requires the Linux ARM64 platform");
        if(r.majorVersion!=required) throw new IOException("This version requires Java "+required+"; refusing a different runtime");
    }

    private static List<File> libraryFiles(JSONObject m,File root,Platform platform,Map<String,Boolean> features) throws IOException {
        JSONArray list=m.optJSONArray("libraries");
        if(list==null || list.length()==0 || list.length()>MAX_LIBRARIES) throw new IOException("No valid library list");
        List<File> result=new ArrayList<File>(); Set<String> seen=new LinkedHashSet<String>();
        long totalLibraryBytes = 0;
        for(int i=0;i<list.length();i++) {
            JSONObject lib=list.optJSONObject(i); if(lib==null) throw new IOException("Malformed library entry");
            if(!rules(lib.optJSONArray("rules"),platform,features)) continue;
            String libraryName = lib.optString("name", null);
            // Mojo's replacement platform coordinate represents only the separately downloaded
            // ARM64 native classifier; it is deliberately absent from the Java classpath.
            if (MojoLwjgl2GlfwCatalog.isMojoPlatformCoordinate(libraryName)) continue;
            JSONObject dl=lib.optJSONObject("downloads");
            if (lib.has("downloads") && dl == null) throw new IOException("Malformed library downloads metadata");
            JSONObject art=dl==null?null:dl.optJSONObject("artifact");
            if (dl != null && dl.has("artifact") && art == null) throw new IOException("Malformed library artifact metadata");
            String path=art==null?null:art.optString("path",null);
            if(path==null) path=maven(lib.optString("name",null),null);
            if(path==null) { if(nativeClassifier(lib,platform)!=null) continue; throw new IOException("Library artifact path is missing"); }
            File f=relativeFile(root,path,"library artifact");
            long length = f.length();
            if (length > MAX_LIBRARY_BYTES - totalLibraryBytes)
                throw new IOException("Classpath library reads exceed total integrity size limit");
            totalLibraryBytes += length;
            verifyArtifact(f, art, "library artifact", MAX_CHECKED_ARTIFACT, false);
            String cp=f.getCanonicalPath();
            if(seen.add(cp)) result.add(f);
        }
        if(result.isEmpty()) throw new IOException("No compatible installed libraries");
        return result;
    }

    /**
     * Optional native classifiers the installer deliberately does not download.
     * Mojang's text2speech ships only desktop (x86) natives; its Java jar stays
     * on the classpath and the narrator fails soft when the native is absent,
     * so requiring its classifier would block every otherwise-valid launch.
     */
    private static boolean isOptionalNativeClassifier(String coordinate) {
        return coordinate != null && coordinate.startsWith("com.mojang:text2speech:");
    }

    /**
     * Verify native classifier JARs against the installed version metadata, then extract
     * their ARM64 ELF shared objects into content-addressed private cache directories.
     */
    public static NativeExtractionResult extractNatives(Request request) throws IOException {
        if (request == null) throw new IllegalArgumentException("Request is required");
        File versions = dir(request.versionsDirectory, "versions directory");
        File libraries = dir(request.librariesDirectory, "libraries directory");
        File nativeRoot = dir(request.nativesDirectory, "native cache root");
        File selected = contained(versions, request.versionJson, "version JSON");
        JSONObject metadata = effective(selected, versions, new HashSet<String>(), 0);
        JSONArray list = metadata.optJSONArray("libraries");
        if (list == null || list.length() == 0 || list.length() > MAX_LIBRARIES)
            throw new IOException("No valid library list for native extraction.");
        List<File> archives = new ArrayList<File>();
        Set<String> seen = new HashSet<String>();
        long totalBytes = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject library = list.optJSONObject(i);
            if (library == null) throw new IOException("Malformed library entry during native extraction.");
            if (!rules(library.optJSONArray("rules"), request.platform, request.features)) continue;
            String classifier = nativeClassifier(library, request.platform);
            if (classifier == null) continue;
            if (isOptionalNativeClassifier(library.optString("name", null))) continue;
            JSONObject downloads = library.optJSONObject("downloads");
            if (library.has("downloads") && downloads == null)
                throw new IOException("Malformed native downloads metadata.");
            JSONObject classifiers = downloads == null ? null : downloads.optJSONObject("classifiers");
            if (downloads != null && downloads.has("classifiers") && classifiers == null)
                throw new IOException("Malformed native classifiers metadata.");
            JSONObject artifact = classifiers == null ? null : classifiers.optJSONObject(classifier);
            if (classifiers != null && classifiers.has(classifier) && artifact == null)
                throw new IOException("Malformed native classifier artifact metadata.");
            String path = artifact == null ? null : artifact.optString("path", null);
            if (path == null) path = maven(library.optString("name", null), classifier);
            if (path == null) throw new IOException("Required native classifier path is missing.");
            if (artifact == null || !artifact.has("sha1") || !artifact.has("size"))
                throw new IOException("Native classifier must declare SHA-1 and size metadata.");
            File archive = relativeFile(libraries, path, "native artifact");
            long length = archive.length();
            if (length > MAX_NATIVE_EXTRACTION_ARCHIVE_BYTES - totalBytes)
                throw new IOException("Native archives exceed the Android extraction size limit.");
            totalBytes += length;
            verifyArtifact(archive, artifact, "native library artifact", MAX_CHECKED_ARTIFACT, false);
            verifyNativeArchive(archive);
            String canonical = archive.getCanonicalPath();
            if (seen.add(canonical)) archives.add(archive);
            if (archives.size() > 128) throw new IOException("Too many native classifier archives.");
        }
        if (archives.isEmpty())
            return new NativeExtractionResult(nativeRoot, Collections.<File>emptyList());
        NativeLibraryArchiveSetInstaller.Result installed =
                NativeLibraryArchiveSetInstaller.install(archives, nativeRoot);
        return new NativeExtractionResult(nativeRoot, installed.files);
    }

    public static final class NativeExtractionResult {
        public final File nativesDirectory;
        public final List<File> files;
        NativeExtractionResult(File directory, List<File> files) {
            if (directory == null || files == null) throw new IllegalArgumentException("Native extraction result is incomplete.");
            this.nativesDirectory = directory;
            this.files = Collections.unmodifiableList(new ArrayList<File>(files));
        }
    }

    private static void validateNatives(JSONObject m,File libs,File nativeDir,List<File> extracted,
                                        Platform p,Map<String,Boolean> features) throws IOException {
        JSONArray list=m.optJSONArray("libraries"); boolean required=false;
        long totalNativeArchiveBytes = 0;
        for(int i=0;list!=null && i<list.length();i++) {
            JSONObject lib=list.optJSONObject(i); if(lib==null || !rules(lib.optJSONArray("rules"),p,features)) continue;
            String classifier=nativeClassifier(lib,p); if(classifier==null) continue;
            if (isOptionalNativeClassifier(lib.optString("name", null))) continue;
            required=true;
            JSONObject dl=lib.optJSONObject("downloads");
            if (lib.has("downloads") && dl == null) throw new IOException("Malformed native downloads metadata");
            JSONObject cls=dl==null?null:dl.optJSONObject("classifiers");
            if (dl != null && dl.has("classifiers") && cls == null) throw new IOException("Malformed native classifiers metadata");
            JSONObject item=cls==null?null:cls.optJSONObject(classifier);
            if (cls != null && cls.has(classifier) && item == null) throw new IOException("Malformed native artifact metadata");
            String path=item==null?null:item.optString("path",null);
            if(path==null) path=maven(lib.optString("name",null),classifier);
            if(path==null) throw new IOException("Required native classifier missing");
            File nativeJar=relativeFile(libs,path,"native artifact");
            long archiveLength = nativeJar.length();
            if (archiveLength > MAX_NATIVE_ARCHIVE_BYTES - totalNativeArchiveBytes)
                throw new IOException("Native archives exceed total integrity size limit");
            totalNativeArchiveBytes += archiveLength;
            verifyArtifact(nativeJar, item, "native library artifact", MAX_CHECKED_ARTIFACT, false);
            verifyNativeArchive(nativeJar);
        }
        List<File> checked=new ArrayList<File>(); Set<String> unique=new HashSet<String>();
        if(extracted!=null) {
            if(extracted.size()>512) throw new IOException("Too many extracted native files");
            for(File f:extracted) {
                File safe=contained(nativeDir,f,"native file");
                if(!safe.isFile() || safe.length()<=0) throw new IOException("Extracted native file missing or empty");
                String name=safe.getName().toLowerCase(Locale.US);
                if(name.contains("dummy") || name.contains("placeholder") || name.contains("stub")) throw new IOException("Refusing dummy native file");
                if(unique.add(safe.getCanonicalPath())) checked.add(safe);
            }
        }
        if(required) {
            if(checked.isEmpty()) throw new IOException("Required natives have not been extracted");
            for(File f:checked) {
                if(!f.getName().toLowerCase(Locale.US).endsWith(".so"))
                    throw new IOException("Android ARM64 requires Linux .so native libraries");
                verifyArm64Elf(f);
            }
        }
    }
    /** Inspect native archives themselves so x86_64 official classifiers cannot masquerade as ARM64. */
    private static void verifyNativeArchive(File archiveFile) throws IOException {
        ZipFile archive = new ZipFile(archiveFile);
        int entries = 0, soFiles = 0;
        try {
            Enumeration<? extends ZipEntry> all = archive.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                if (++entries > 8192) throw new IOException("Native archive contains too many entries");
                String name = entry.getName();
                if (name.startsWith("/") || name.indexOf('\\') >= 0) throw new IOException("Unsafe path in native archive");
                for (String part : name.split("/")) if ("..".equals(part)) throw new IOException("Path traversal in native archive");
                if (entry.isDirectory() || !name.toLowerCase(Locale.US).endsWith(".so")) continue;
                if (entry.getSize() > 128L * 1024L * 1024L) throw new IOException("Native library archive entry is too large");
                InputStream input = archive.getInputStream(entry);
                try { verifyArm64ElfHeader(input); } finally { input.close(); }
                soFiles++;
            }
        } finally { archive.close(); }
        if (soFiles == 0) throw new IOException("Required native archive has no Linux shared libraries");
    }
    /** Rejects empty/fake text files and wrong-architecture desktop libraries before launch. */
    private static void verifyArm64Elf(File file) throws IOException {
        if(file.length()<24) throw new IOException("Native library is too short to be a valid ELF shared object");
        FileInputStream in=new FileInputStream(file);
        try { verifyArm64ElfHeader(in); } finally { in.close(); }
    }
    private static void verifyArm64ElfHeader(InputStream in) throws IOException {
        byte[] header=new byte[24]; int count=0;
        while(count<header.length) { int n=in.read(header,count,header.length-count); if(n<0) break; count+=n; }
        if(count!=header.length || (header[0]&255)!=0x7f || header[1]!='E' || header[2]!='L' || header[3]!='F'
                || header[4]!=2 || header[5]!=1 || header[6]!=1
                || (header[16]&255)!=3 || header[17]!=0
                || (header[18]&255)!=0xb7 || header[19]!=0
                || header[20]!=1 || header[21]!=0 || header[22]!=0 || header[23]!=0)
            throw new IOException("Native library is not an ARM64 little-endian ELF shared object");
    }
    private static String nativeClassifier(JSONObject lib,Platform p) throws IOException {
        JSONObject n=lib.optJSONObject("natives"); if(n==null) return null;
        String value=n.optString(p.minecraftOsName,null); if(value==null) return null;
        value=value.replace("${arch}",p.nativeArchToken);
        if(!value.matches("[A-Za-z0-9_.+-]{1,160}")) throw new IOException("Malformed native classifier in metadata");
        return value;
    }

    private static List<String> arguments(JSONObject m,String key,Platform p,Map<String,Boolean> features,
                                           Map<String,String> vars) throws IOException {
        JSONObject args=m.optJSONObject("arguments"); JSONArray a=args==null?null:args.optJSONArray(key);
        List<String> out=new ArrayList<String>(); if(a==null) return out;
        if(a.length()>MAX_ARGUMENTS) throw new IOException("Too many metadata arguments");
        for(int i=0;i<a.length();i++) {
            Object v=a.opt(i);
            if(v instanceof String) out.add(expand((String)v,vars));
            else if(v instanceof JSONObject) {
                JSONObject condition=(JSONObject)v; if(!rules(condition.optJSONArray("rules"),p,features)) continue;
                Object value=condition.opt("value");
                if(value instanceof String) out.add(expand((String)value,vars));
                else if(value instanceof JSONArray) for(int j=0;j<((JSONArray)value).length();j++) {
                    Object one=((JSONArray)value).opt(j); if(!(one instanceof String)) throw new IOException("Argument list must contain strings");
                    out.add(expand((String)one,vars));
                } else throw new IOException("Conditional argument has no value");
            } else throw new IOException("Argument must be string or rule object");
            if(out.size()>MAX_ARGUMENTS) throw new IOException("Expanded arguments exceed limit");
        }
        return out;
    }

    private static boolean rules(JSONArray list,Platform p,Map<String,Boolean> features) {
        if(list==null || list.length()==0) return true; boolean allowed=false;
        for(int i=0;i<list.length();i++) {
            JSONObject r=list.optJSONObject(i); if(r==null || !matches(r,p,features)) continue;
            String action=r.optString("action",""); if("allow".equals(action)) allowed=true; else if("disallow".equals(action)) allowed=false;
        }
        return allowed;
    }
    private static boolean matches(JSONObject r,Platform p,Map<String,Boolean> features) {
        JSONObject os=r.optJSONObject("os"); if(os!=null) {
            String name=os.optString("name",null); if(name!=null&&!name.equals(p.minecraftOsName)) return false;
            String arch=os.optString("arch",null); if(arch!=null) try { if(!Pattern.matches(arch,p.architecture)) return false; } catch(RuntimeException e){return false;}
            String ver=os.optString("version",null); if(ver!=null) try { if(!Pattern.compile(ver).matcher(p.osVersion).find()) return false; } catch(RuntimeException e){return false;}
        }
        JSONObject f=r.optJSONObject("features"); if(f!=null) for(int i=0;i<f.length();i++) {
            String key=f.names().optString(i,null); Object expected=key==null?null:f.opt(key); Boolean actual=key==null?null:features.get(key);
            boolean actualValue=actual!=null&&actual.booleanValue();
            if(!(expected instanceof Boolean)||actualValue!=((Boolean)expected).booleanValue()) return false;
        }
        return true;
    }

    private static Map<String,String> placeholders(Request r,String id,String assetId,File game,File assets,File natives,File libs,String cp) throws IOException {
        Identity a=r.identity; Map<String,String> v=new HashMap<String,String>();
        v.put("auth_player_name",a.username); v.put("auth_uuid",a.uuid); v.put("auth_access_token",a.accessToken);
        v.put("auth_session",a.accessToken); v.put("auth_xuid",a.xuid==null?"0":a.xuid);
        v.put("user_type",a.userType); v.put("user_properties","{}"); v.put("clientid",a.clientId==null?"":a.clientId);
        v.put("version_name",id); v.put("version_type",r.versionType); v.put("game_directory",game.getCanonicalPath());
        v.put("assets_root",assets.getCanonicalPath()); v.put("assets_index_name",assetId); v.put("natives_directory",natives.getCanonicalPath());
        v.put("library_directory",libs.getCanonicalPath()); v.put("classpath",cp); v.put("classpath_separator",r.platform.classpathSeparator);
        v.put("launcher_name","NexusLauncher"); v.put("launcher_version","0.1.0");
        v.put("resolution_width",Integer.toString(r.width)); v.put("resolution_height",Integer.toString(r.height)); return v;
    }
    private static String expand(String s,Map<String,String> vars) throws IOException {
        if(s==null||s.length()>MAX_ARGUMENT_LENGTH) throw new IOException("Argument missing or too long");
        Matcher m=PLACEHOLDER.matcher(s); StringBuffer out=new StringBuffer();
        while(m.find()) { String replacement=vars.get(m.group(1)); if(replacement==null) throw new IOException("Unsupported launch placeholder: ${"+m.group(1)+"}"); m.appendReplacement(out,Matcher.quoteReplacement(replacement)); }
        m.appendTail(out); if(out.length()>MAX_ARGUMENT_LENGTH||out.indexOf("${")>=0) throw new IOException("Malformed launch placeholder"); return out.toString();
    }
    /** Resolves the official client logging configuration without downloading or executing it.
     * Hashes check consistency with metadata, not authenticity; callers must trust metadata separately. */
    private static String loggingArgument(JSONObject metadata, File assets) throws IOException {
        if (!metadata.has("logging")) return null;
        Object raw = metadata.opt("logging");
        if (!(raw instanceof JSONObject)) throw new IOException("Malformed logging metadata");
        JSONObject logging = (JSONObject) raw;
        Object clientValue = logging.opt("client");
        if (!(clientValue instanceof JSONObject)) throw new IOException("Missing client logging metadata");
        JSONObject client = (JSONObject) clientValue;
        if (!"log4j2-xml".equals(client.opt("type")) ||
                !"-Dlog4j.configurationFile=${path}".equals(client.opt("argument")))
            throw new IOException("Unsupported client logging configuration");
        Object fileValue = client.opt("file");
        if (!(fileValue instanceof JSONObject)) throw new IOException("Malformed logging file metadata");
        JSONObject descriptor = (JSONObject) fileValue;
        Object idValue = descriptor.opt("id");
        if (!(idValue instanceof String) || !ID.matcher((String) idValue).matches())
            throw new IOException("Invalid logging file id");
        if (!descriptor.has("sha1") || !descriptor.has("size"))
            throw new IOException("Logging file integrity metadata required");
        File file = relativeFile(assets, "log_configs/" + (String) idValue, "logging configuration");
        verifyArtifact(file, descriptor, "logging configuration", MAX_JSON, false);
        String result = "-Dlog4j.configurationFile=" + file.getCanonicalPath();
        if (result.length() > MAX_ARGUMENT_LENGTH || result.contains("${"))
            throw new IOException("Invalid logging configuration path");
        return result;
    }

    /** Adds one launcher-owned -D property, rejecting metadata that tries to override it. */
    private static void addProtectedRuntimeProperty(List<String> arguments, String name, String value)
            throws IOException {
        if (name == null || !name.matches("[A-Za-z0-9_.-]{1,128}")
                || value == null || value.length() == 0 || value.length() > MAX_ARGUMENT_LENGTH
                || value.indexOf('\u0000') >= 0 || value.contains("${")) {
            throw new IOException("Propriedade Android da JVM inválida: " + name);
        }
        String property = "-D" + name;
        String expected = property + "=" + value;
        boolean alreadyPresent = false;
        for (String argument : arguments) {
            if (property.equals(argument)) {
                throw new IOException("Metadados tentaram separar uma propriedade protegida da JVM: " + name);
            }
            if (argument.startsWith(property + "=")) {
                if (!expected.equals(argument)) {
                    throw new IOException("Metadados tentaram substituir uma propriedade protegida da JVM: " + name);
                }
                alreadyPresent = true;
            }
        }
        if (!alreadyPresent) arguments.add(expected);
    }

    private static void rejectUnsafeJvm(List<String> args, String classpath) throws IOException {
        for(int i=0;i<args.size();i++) { String a=args.get(i), low=a.toLowerCase(Locale.US);
            if(a.startsWith("@")||low.startsWith("-javaagent")||low.startsWith("-agentlib")||low.startsWith("-agentpath")
                    ||low.startsWith("-xbootclasspath")||low.startsWith("-xmx")||low.startsWith("-xms")||"-jar".equals(a))
                throw new IOException("Unsafe or conflicting JVM option in metadata");
            if("-cp".equals(a)||"-classpath".equals(a)) if(i+1>=args.size()||!classpath.equals(args.get(i+1))) throw new IOException("Noncanonical classpath in metadata");
        }
    }
    private static void noPlaceholders(List<String> list) throws IOException { for(String s:list) if(s==null||s.contains("${")) throw new IOException("Unexpanded launch placeholder"); }

    /** Reject strings that cannot be represented safely at the experimental JNI argv boundary. */
    private static void validateJniArgumentVector(List<String> jvm, String mainClass,
                                                  List<String> game) throws IOException {
        validateJniArgumentList(jvm);
        validateJniArgument(mainClass);
        validateJniArgumentList(game);
    }

    private static void validateJniArgumentList(List<String> arguments) throws IOException {
        for (String argument : arguments) validateJniArgument(argument);
    }

    private static void validateJniArgument(String argument) throws IOException {
        if (argument == null) throw new IOException("Invalid JNI argument");
        for (int i = 0; i < argument.length(); i++) {
            char c = argument.charAt(i);
            if (c == 0) throw new IOException("Invalid JNI argument");
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= argument.length() || !Character.isLowSurrogate(argument.charAt(++i)))
                    throw new IOException("Invalid JNI argument");
            } else if (Character.isLowSurrogate(c)) {
                throw new IOException("Invalid JNI argument");
            }
        }
    }

    private static List<String> splitLegacy(String s) throws IOException {
        if(s.length()>256*1024) throw new IOException("Legacy argument string too long");
        List<String> out=new ArrayList<String>(); StringBuilder token=new StringBuilder(); boolean quote=false,escape=false,started=false;
        for(int i=0;i<s.length();i++) { char c=s.charAt(i); if(escape){token.append(c);escape=false;started=true;continue;}
            if(c=='\\'&&quote){escape=true;continue;} if(c=='"'){quote=!quote;started=true;continue;}
            if(Character.isWhitespace(c)&&!quote){if(started){out.add(token.toString());token.setLength(0);started=false;}} else {token.append(c);started=true;}
            if(out.size()>MAX_ARGUMENTS) throw new IOException("Too many legacy arguments"); }
        if(quote||escape) throw new IOException("Unclosed quote in legacy arguments"); if(started)out.add(token.toString());
        if(out.isEmpty()||out.size()>MAX_ARGUMENTS) throw new IOException("Empty or excessive legacy arguments"); return out;
    }

    private static String maven(String coordinate,String classifier) {
        if(coordinate==null||coordinate.length()>512)return null; String[] p=coordinate.split(":",-1);
        if(p.length<3||p.length>4)return null; String group=p[0],artifact=p[1],version=p[2];
        String coordinateClassifier=p.length==4?p[3]:null;
        if(!mavenToken(group)||!mavenToken(artifact)||!mavenToken(version)
                ||(coordinateClassifier!=null&&!mavenToken(coordinateClassifier)))return null;
        String path=group.replace('.','/')+'/'+artifact+'/'+version+'/'+artifact+'-'+version;
        String selected=classifier==null?coordinateClassifier:classifier;
        if(selected!=null&&!selected.isEmpty())path+='-'+selected;
        return path+".jar";
    }
    private static boolean mavenToken(String s){return s!=null&&s.matches("[A-Za-z0-9_.+-]{1,160}")&&!s.contains("..");}
    private static void validateFeatures(Map<String,Boolean> f)throws IOException {
        if(f.size()>64)throw new IOException("Too many launcher feature flags");
        for(Map.Entry<String,Boolean> e:f.entrySet())if(e.getKey()==null||!e.getKey().matches("[A-Za-z0-9_.-]{1,80}")||e.getValue()==null)throw new IOException("Invalid launcher feature flag");
    }
    private static void validateName(String name)throws IOException {
        if(name==null||name.length()<3||name.length()>16)throw new IOException("Player name must be 3–16 ASCII characters");
        for(int i=0;i<name.length();i++){char c=name.charAt(i);if(!((c>='a'&&c<='z')||(c>='A'&&c<='Z')||(c>='0'&&c<='9')||c=='_'))throw new IOException("Invalid Minecraft player name");}
    }
    private static File dir(File f,String label)throws IOException {if(f==null||!f.isDirectory())throw new IOException("Missing "+label);return f.getCanonicalFile();}
    private static File contained(File root,File f,String label)throws IOException {
        if(f==null)throw new IOException("Missing "+label); File base=root.getCanonicalFile(), result=f.getCanonicalFile();
        if(!isStrictChild(base.getPath(),result.getPath()))throw new IOException(label+" escapes its configured root");return result;
    }
    private static boolean isStrictChild(String rootPath,String candidatePath) {
        String prefix=rootPath.endsWith(File.separator)?rootPath:rootPath+File.separator;
        return candidatePath.startsWith(prefix);
    }
    private static File relativeFile(File root,String relative,String label)throws IOException {
        if(relative==null||relative.isEmpty()||relative.startsWith("/")||relative.indexOf('\\')>=0||relative.matches("^[A-Za-z]:.*"))throw new IOException("Unsafe "+label+" path");
        String[] pieces=relative.split("/",-1);for(String p:pieces)if(p.isEmpty()||".".equals(p)||"..".equals(p))throw new IOException("Unsafe "+label+" path");
        return contained(root,new File(root,relative),label);
    }
    /** Missing legacy checksum metadata is tolerated; partial, malformed or mismatching metadata is not. */
    private static void verifyArtifact(File file, JSONObject descriptor, String label, long maximum,
                                       boolean allowEmpty) throws IOException {
        if (file == null || !file.isFile()) throw new IOException("Missing " + label);
        long actualLength = file.length();
        if ((!allowEmpty && actualLength <= 0) || actualLength > maximum)
            throw new IOException(label + " is empty or exceeds the integrity size limit");
        if (descriptor == null) return;
        boolean hasHash = descriptor.has("sha1"), hasSize = descriptor.has("size");
        if (!hasHash && !hasSize) return;
        if (!hasHash || !hasSize) throw new IOException("Incomplete integrity metadata for " + label);
        Object hashValue = descriptor.opt("sha1");
        if (!(hashValue instanceof String) || !((String) hashValue).matches("(?i)[0-9a-f]{40}"))
            throw new IOException("Malformed SHA-1 metadata for " + label);
        long expectedSize = metadataSize(descriptor.opt("size"), label);
        if ((!allowEmpty && expectedSize == 0) || expectedSize > maximum)
            throw new IOException("Declared size for " + label + " exceeds integrity limits");
        if (actualLength != expectedSize) throw new IOException("Size mismatch for " + label);
        verifySha1(file, (String) hashValue, expectedSize, maximum, label);
    }

    private static long metadataSize(Object value, String label) throws IOException {
        if (!(value instanceof Number) || !value.toString().matches("[0-9]{1,19}"))
            throw new IOException("Malformed size metadata for " + label);
        try { return Long.parseLong(value.toString()); }
        catch (NumberFormatException e) { throw new IOException("Invalid size metadata for " + label, e); }
    }

    private static void verifyAssetObjects(JSONObject index, File assets) throws IOException {
        JSONObject objects = index.optJSONObject("objects");
        if (objects == null || objects.length() > MAX_ASSET_OBJECTS)
            throw new IOException("Asset index has no valid objects map or exceeds object limit");
        Map<String, Long> verified = new HashMap<String, Long>();
        long total = 0;
        JSONArray names = objects.names();
        for (int i = 0; i < objects.length(); i++) {
            String key = names.optString(i, null);
            JSONObject entry = key == null ? null : objects.optJSONObject(key);
            if (key == null || key.length() == 0 || key.length() > 4096 || entry == null)
                throw new IOException("Malformed asset index entry");
            boolean hasHash = entry.has("hash"), hasSize = entry.has("size");
            if (!hasHash || !hasSize) throw new IOException("Incomplete integrity metadata for asset object");
            Object hashValue = entry.opt("hash");
            if (!(hashValue instanceof String) || !((String) hashValue).matches("(?i)[0-9a-f]{40}"))
                throw new IOException("Malformed SHA-1 for asset object");
            String hash = ((String) hashValue).toLowerCase(Locale.US);
            long size = metadataSize(entry.opt("size"), "asset object");
            if (size > MAX_CHECKED_ARTIFACT) throw new IOException("Asset object exceeds integrity size limit");
            Long prior = verified.get(hash);
            if (prior != null) {
                if (prior.longValue() != size) throw new IOException("Conflicting sizes for asset object hash");
                continue;
            }
            if (size > MAX_ASSET_BYTES - total) throw new IOException("Asset objects exceed total integrity size limit");
            File object = relativeFile(assets, "objects/" + hash.substring(0, 2) + "/" + hash, "asset object");
            verifySha1(object, hash, size, MAX_CHECKED_ARTIFACT, "asset object");
            verified.put(hash, Long.valueOf(size));
            total += size;
        }
    }

    private static void verifySha1(File file, String expectedHash, long expectedSize, long maximum,
                                   String label) throws IOException {
        if (file == null || !file.isFile()) throw new IOException("Missing " + label);
        if (expectedSize > maximum || file.length() != expectedSize)
            throw new IOException("Size mismatch or limit exceeded for " + label);
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-1"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-1 is unavailable", e); }
        FileInputStream in = new FileInputStream(file);
        long count = 0;
        byte[] buffer = new byte[32768];
        try {
            int read;
            while ((read = in.read(buffer)) != -1) {
                count += read;
                if (count > maximum || count > expectedSize)
                    throw new IOException(label + " changed or exceeds integrity limit while reading");
                digest.update(buffer, 0, read);
            }
        } finally { in.close(); }
        if (count != expectedSize || !toHex(digest.digest()).equalsIgnoreCase(expectedHash))
            throw new IOException("SHA-1 mismatch for " + label);
    }

    private static String toHex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 255;
            out[i * 2] = digits[value >>> 4];
            out[i * 2 + 1] = digits[value & 15];
        }
        return new String(out);
    }

    private static String join(List<File> files,String separator)throws IOException {
        if(files.isEmpty())throw new IOException("Classpath is empty");StringBuilder out=new StringBuilder();
        for(File f:files){if(out.length()>0)out.append(separator);out.append(f.getCanonicalPath());}return out.toString();
    }
    private static JSONObject readJson(File f,String label)throws IOException {
        if(!f.isFile()||f.length()<=0||f.length()>MAX_JSON)throw new IOException(label+" is missing, empty, or too large");
        FileInputStream in=new FileInputStream(f);ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[8192];int n,total=0;
        try{while((n=in.read(buf))!=-1){total+=n;if(total>MAX_JSON)throw new IOException(label+" exceeds size limit");out.write(buf,0,n);}}finally{in.close();}
        CharsetDecoder decoder=UTF8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try{return new JSONObject(decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString());}
        catch(CharacterCodingException e){throw new IOException(label+" is not UTF-8",e);}catch(JSONException e){throw new IOException("Invalid "+label+" JSON",e);}
    }
    private static String string(JSONObject o,String key,String label)throws IOException {String s=o.optString(key,null);if(s==null||s.length()==0||s.length()>4096)throw new IOException("Missing or invalid "+label);return s;}
    private static void validId(String s)throws IOException {if(s==null||!ID.matcher(s).matches()||s.contains(".."))throw new IOException("Invalid version identifier");}

    /** Complete caller-owned inputs for preparation; token contents are kept only in memory. */
    public static final class Request {
        public final File versionJson,versionsDirectory,librariesDirectory,assetsDirectory,gameDirectory,nativesDirectory;
        public final RuntimeInfo runtime; public final Platform platform; public final Identity identity;
        public final Map<String,Boolean> features; public final List<File> extractedNativeFiles;
        public final int memoryMb,width,height; public final String versionType;
        public final File additionalNativeLibraryDirectory;
        public final File temporaryDirectory;
        public Request(File versionJson,File versionsDirectory,File librariesDirectory,File assetsDirectory,
                File gameDirectory,File nativesDirectory,RuntimeInfo runtime,Platform platform,Identity identity,
                Map<String,Boolean> features,List<File> extractedNativeFiles,int memoryMb,int width,int height,String versionType){
            this(versionJson, versionsDirectory, librariesDirectory, assetsDirectory, gameDirectory,
                    nativesDirectory, runtime, platform, identity, features, extractedNativeFiles,
                    memoryMb, width, height, versionType, null, defaultTemporaryDirectory());
        }
        public Request(File versionJson,File versionsDirectory,File librariesDirectory,File assetsDirectory,
                File gameDirectory,File nativesDirectory,RuntimeInfo runtime,Platform platform,Identity identity,
                Map<String,Boolean> features,List<File> extractedNativeFiles,int memoryMb,int width,int height,
                String versionType, File additionalNativeLibraryDirectory){
            this(versionJson, versionsDirectory, librariesDirectory, assetsDirectory, gameDirectory,
                    nativesDirectory, runtime, platform, identity, features, extractedNativeFiles,
                    memoryMb, width, height, versionType, additionalNativeLibraryDirectory,
                    defaultTemporaryDirectory());
        }
        public Request(File versionJson,File versionsDirectory,File librariesDirectory,File assetsDirectory,
                File gameDirectory,File nativesDirectory,RuntimeInfo runtime,Platform platform,Identity identity,
                Map<String,Boolean> features,List<File> extractedNativeFiles,int memoryMb,int width,int height,
                String versionType, File additionalNativeLibraryDirectory, File temporaryDirectory){
            if(platform==null||identity==null)throw new IllegalArgumentException("Platform and identity are required");
            if(width<1||width>16384||height<1||height>16384)throw new IllegalArgumentException("Resolution must be 1–16384 pixels");
            this.versionJson=versionJson;this.versionsDirectory=versionsDirectory;this.librariesDirectory=librariesDirectory;
            this.assetsDirectory=assetsDirectory;this.gameDirectory=gameDirectory;this.nativesDirectory=nativesDirectory;
            this.runtime=runtime;this.platform=platform;this.identity=identity;
            this.features=Collections.unmodifiableMap(new HashMap<String,Boolean>(features==null?Collections.<String,Boolean>emptyMap():features));
            this.extractedNativeFiles=extractedNativeFiles==null?Collections.<File>emptyList():Collections.unmodifiableList(new ArrayList<File>(extractedNativeFiles));
            this.memoryMb=memoryMb;this.width=width;this.height=height;
            this.versionType=versionType==null?"release":versionType;
            this.additionalNativeLibraryDirectory=additionalNativeLibraryDirectory;
            this.temporaryDirectory=temporaryDirectory;
            if(this.versionType.length()>64||this.versionType.contains("${"))throw new IllegalArgumentException("Invalid versionType");
        }
        private static File defaultTemporaryDirectory() {
            String path = System.getProperty("java.io.tmpdir");
            return path == null || path.length() == 0 ? null : new File(path);
        }
        public Request withNativeExtraction(NativeExtractionResult result) {
            if (result == null) throw new IllegalArgumentException("Native extraction result is required");
            return new Request(versionJson, versionsDirectory, librariesDirectory, assetsDirectory,
                    gameDirectory, result.nativesDirectory, runtime, platform, identity, features,
                    result.files, memoryMb, width, height, versionType,
                    additionalNativeLibraryDirectory, temporaryDirectory);
        }
    }
    /** Runtime manager provides a verified executable, exact major and ARM64 verification result. */
    public static final class RuntimeInfo {
        public final File javaExecutable;public final int majorVersion;public final boolean arm64;
        public RuntimeInfo(File javaExecutable,int majorVersion,boolean arm64){this.javaExecutable=javaExecutable;this.majorVersion=majorVersion;this.arm64=arm64;}
    }
    /** OS values must reflect the actual target runtime; the preparer never guesses host values. */
    public static final class Platform {
        public final String minecraftOsName,architecture,osVersion,nativeArchToken,classpathSeparator;
        public Platform(String minecraftOsName,String architecture,String osVersion,String nativeArchToken,String classpathSeparator){
            if(!("linux".equals(minecraftOsName)||"windows".equals(minecraftOsName)||"osx".equals(minecraftOsName)))throw new IllegalArgumentException("Unsupported launcher OS name");
            if(architecture==null||architecture.length()>128||osVersion==null||osVersion.length()>256||nativeArchToken==null||!nativeArchToken.matches("[A-Za-z0-9_+-]{1,32}"))throw new IllegalArgumentException("Invalid platform details");
            if(!":".equals(classpathSeparator)&&!";".equals(classpathSeparator))throw new IllegalArgumentException("Invalid classpath separator");
            this.minecraftOsName=minecraftOsName;this.architecture=architecture;this.osVersion=osVersion;this.nativeArchToken=nativeArchToken;this.classpathSeparator=classpathSeparator;
        }
    }
    /** Supply auth/session UUID as 32 hex digits or canonical UUID; access token is never logged. */
    public static final class Identity {
        public final String username,uuid,accessToken,userType,clientId,xuid;
        public Identity(String username,String uuid,String accessToken,String userType,String clientId,String xuid){
            if(username==null||uuid==null||accessToken==null||accessToken.length()==0||accessToken.length()>8192)throw new IllegalArgumentException("Player identity and access token are required");
            String compact=uuid;
            if(uuid.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) compact=uuid.replace("-","");
            if(!compact.matches("(?i)[0-9a-f]{32}"))throw new IllegalArgumentException("UUID must be a canonical UUID");
            for(int i=0;i<accessToken.length();i++) if(accessToken.charAt(i)<0x21||accessToken.charAt(i)>0x7e) throw new IllegalArgumentException("Access token contains unsupported characters");
            String type=userType==null?"msa":userType;if(!"msa".equals(type)&&!"legacy".equals(type))throw new IllegalArgumentException("Unsupported user type");
            if(clientId!=null&&clientId.length()>256)throw new IllegalArgumentException("clientId is too long");
            if(xuid!=null&&xuid.length()>64)throw new IllegalArgumentException("xuid is too long");
            this.username=username;this.uuid=compact.toLowerCase(Locale.US);this.accessToken=accessToken;this.userType=type;this.clientId=clientId;this.xuid=xuid;
        }
        /** Conventional offline UUID; callers must still provide an explicit token (e.g. "0"). */
        public static String offlineUuid(String username){
            if(username==null||username.length()<3||username.length()>16)throw new IllegalArgumentException("Invalid player name");
            for(int i=0;i<username.length();i++){char c=username.charAt(i);if(!((c>='A'&&c<='Z')||(c>='a'&&c<='z')||(c>='0'&&c<='9')||c=='_'))throw new IllegalArgumentException("Invalid player name");}
            return java.util.UUID.nameUUIDFromBytes(("OfflinePlayer:"+username).getBytes(UTF8)).toString().replace("-","");
        }
    }
}
