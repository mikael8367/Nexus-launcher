package br.com.nexuslauncher.graphics;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java resolution of the configured renderer preference into a concrete
 * native launch plan: which EGL provider library to hand to MojoExec, which
 * extra libraries must be packaged, which GLES context to force and which
 * process environment to set. Fail-closed: a renderer whose libraries are
 * missing from the APK resolves to a blocked plan with the reason, never to a
 * silent fallback that would mislabel the backend actually in use.
 *
 * <p>Modelled on the glName/eglName pairing used by peer launchers: each
 * renderer supplies its own EGL provider loaded through
 * {@code MojoExec.prepareEgl}.
 */
public final class RendererBackend {
    public static final String AUTO = "auto";
    public static final String HOLY_GL4ES = "holy_gl4es";
    public static final String MOBILEGLUES = "mobileglues";
    public static final String ZINK = "zink";
    public static final String LTW = "ltw";

    private RendererBackend() { }

    /** Immutable launch plan; {@code blockedReason} is null iff launchable. */
    public static final class Plan {
        public final String requestedId;
        public final String effectiveId;
        /** EGL provider library file name inside the app native library dir. */
        public final String eglProviderLibrary;
        /** Extra GL shim library to load before the provider, or null. */
        public final String glShimLibrary;
        /** All libraries that must be packaged for this renderer. */
        public final List<String> requiredLibraries;
        public final boolean useGles;
        public final int glesMajor;
        public final Map<String, String> environment;
        public final String blockedReason;

        private Plan(String requestedId, String effectiveId, String eglProviderLibrary,
                String glShimLibrary, List<String> requiredLibraries, boolean useGles,
                int glesMajor, Map<String, String> environment, String blockedReason) {
            this.requestedId = requestedId;
            this.effectiveId = effectiveId;
            this.eglProviderLibrary = eglProviderLibrary;
            this.glShimLibrary = glShimLibrary;
            this.requiredLibraries =
                    Collections.unmodifiableList(new ArrayList<String>(requiredLibraries));
            this.useGles = useGles;
            this.glesMajor = glesMajor;
            this.environment =
                    Collections.unmodifiableMap(new LinkedHashMap<String, String>(environment));
            this.blockedReason = blockedReason;
        }

        public boolean isBlocked() { return blockedReason != null; }
    }

    /** Unknown preferences fall back to auto, mirroring the settings layer. */
    public static String normalize(String rendererId) {
        if (rendererId == null) return AUTO;
        String id = rendererId.trim();
        if (HOLY_GL4ES.equals(id) || MOBILEGLUES.equals(id) || ZINK.equals(id)
                || LTW.equals(id)) {
            return id;
        }
        return AUTO;
    }

    public static Plan resolve(String rendererId, File nativeLibraryDirectory) throws IOException {
        String requested = normalize(rendererId);
        String effective = AUTO.equals(requested) ? HOLY_GL4ES : requested;
        if (LTW.equals(effective)) {
            return blocked(requested, effective, null, null,
                    Collections.<String>emptyList(), false, 0,
                    Collections.<String, String>emptyMap(),
                    "LTW requer a pilha LWJGL3 e nao se aplica ao pipeline LWJGL2 atual"
                            + " (Minecraft 1.12.2 via Mojo); nenhum artefato LTW esta empacotado.");
        }

        String provider;
        String glShim = null;
        List<String> required = new ArrayList<String>();
        Map<String, String> env = new LinkedHashMap<String, String>();
        boolean useGles = true;
        int glesMajor;
        if (HOLY_GL4ES.equals(effective)) {
            provider = "libgl4es_114.so";
            required.add(provider);
            env.put("LIBGL_EGL", "libEGL.so");
            env.put("LIBGL_GLES", "libGLESv2.so");
            env.put("LIBGL_NOERROR", "1");
            env.put("force_glsl_extensions_warn", "true");
            env.put("allow_higher_compat_version", "true");
            env.put("allow_glsl_extension_directive_midshader", "true");
            glesMajor = 2;
        } else if (MOBILEGLUES.equals(effective)) {
            provider = "libmobileglues.so";
            required.add(provider);
            // MobileGlues sits on the host GLES 3.x driver; no LIBGL_* env.
            glesMajor = 3;
        } else if (ZINK.equals(effective)) {
            provider = "libEGL_mesa.so";
            glShim = "libglxshim.so";
            required.add(provider);
            required.add(glShim);
            required.add("libglapi.so");
            required.add("libzink_dri.so");
            env.put("MESA_LOADER_DRIVER_OVERRIDE", "zink");
            glesMajor = 2;
        } else {
            return blocked(requested, effective, null, null, required, false, 0, env,
                    "Renderizador desconhecido: " + requested);
        }

        if (nativeLibraryDirectory == null) {
            return blocked(requested, effective, provider, glShim, required, useGles,
                    glesMajor, env, "Diretorio de bibliotecas nativas do app indisponivel.");
        }
        File root = nativeLibraryDirectory.getCanonicalFile();
        for (String name : required) {
            File file = new File(root, name).getCanonicalFile();
            if (!root.equals(file.getParentFile()) || !file.isFile() || !file.canRead()
                    || file.length() < 64) {
                return blocked(requested, effective, provider, glShim, required, useGles,
                        glesMajor, env,
                        "Renderizador " + label(effective) + " nao esta empacotado neste APK ("
                                + name + " ausente no diretorio nativo).");
            }
        }
        return new Plan(requested, effective, provider, glShim, required, useGles,
                glesMajor, env, null);
    }

    private static Plan blocked(String requested, String effective, String provider,
            String glShim, List<String> required, boolean useGles, int glesMajor,
            Map<String, String> env, String reason) {
        return new Plan(requested, effective, provider, glShim, required, useGles,
                glesMajor, env, reason);
    }

    public static String label(String effectiveId) {
        if (HOLY_GL4ES.equals(effectiveId)) return "Holy GL4ES";
        if (MOBILEGLUES.equals(effectiveId)) return "MobileGlues";
        if (ZINK.equals(effectiveId)) return "Zink (Mesa/Kopper)";
        if (LTW.equals(effectiveId)) return "LTW";
        return "Automatico";
    }
}
