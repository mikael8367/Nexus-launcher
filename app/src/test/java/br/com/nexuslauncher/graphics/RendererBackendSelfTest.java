package br.com.nexuslauncher.graphics;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;

/** Host-only tests for renderer resolution; fixture .so files are inert dummies. */
public final class RendererBackendSelfTest {
    private static int checks;

    private RendererBackendSelfTest() { }

    public static void main(String[] args) throws Exception {
        File scratch = Files.createTempDirectory("renderer-backend").toFile();
        try {
            create(scratch, "libgl4es_114.so");
            create(scratch, "libmobileglues.so");
            create(scratch, "libEGL_mesa.so");
            create(scratch, "libglxshim.so");
            create(scratch, "libglapi.so");
            // libzink_dri.so intentionally absent at first.

            RendererBackend.Plan auto = RendererBackend.resolve("auto", scratch);
            check(!auto.isBlocked(), "auto resolves when GL4ES is packaged");
            check(RendererBackend.HOLY_GL4ES.equals(auto.effectiveId), "auto maps to Holy GL4ES");
            check("libgl4es_114.so".equals(auto.eglProviderLibrary), "GL4ES provider");
            check(auto.glesMajor == 2 && auto.useGles, "GL4ES forces a GLES2 context");
            check("libEGL.so".equals(auto.environment.get("LIBGL_EGL")), "GL4ES LIBGL_EGL env");

            RendererBackend.Plan mg = RendererBackend.resolve("mobileglues", scratch);
            check(!mg.isBlocked(), "MobileGlues resolves when packaged");
            check("libmobileglues.so".equals(mg.eglProviderLibrary), "MobileGlues provider");
            check(mg.glesMajor == 3, "MobileGlues requires a GLES3 context");
            check(!mg.environment.containsKey("LIBGL_EGL"), "MobileGlues must not inherit GL4ES LIBGL env");

            RendererBackend.Plan zinkMissing = RendererBackend.resolve("zink", scratch);
            check(zinkMissing.isBlocked(), "Zink fails closed when libzink_dri.so is missing");
            check(zinkMissing.blockedReason.contains("libzink_dri.so"),
                    "blocked reason names the missing library");

            create(scratch, "libzink_dri.so");
            RendererBackend.Plan zink = RendererBackend.resolve("zink", scratch);
            check(!zink.isBlocked(), "Zink resolves when fully packaged");
            check("libEGL_mesa.so".equals(zink.eglProviderLibrary), "Zink EGL provider is Mesa EGL");
            check("libglxshim.so".equals(zink.glShimLibrary), "Zink loads the glX shim");
            check("zink".equals(zink.environment.get("MESA_LOADER_DRIVER_OVERRIDE")),
                    "Zink env selects the zink driver");
            check(zink.requiredLibraries.equals(Arrays.asList(
                    "libEGL_mesa.so", "libglxshim.so", "libglapi.so", "libzink_dri.so")),
                    "Zink requires provider, shim, glapi and dri driver");

            RendererBackend.Plan ltw = RendererBackend.resolve("ltw", scratch);
            check(ltw.isBlocked(), "LTW is blocked on the LWJGL2 pipeline");
            check(ltw.blockedReason.contains("LWJGL3"), "LTW reason mentions LWJGL3");

            RendererBackend.Plan unknown = RendererBackend.resolve("nao-existe", scratch);
            check(!unknown.isBlocked() && RendererBackend.HOLY_GL4ES.equals(unknown.effectiveId),
                    "unknown preference falls back to auto/GL4ES");
            check(RendererBackend.Plan.class != null
                    && "auto".equals(RendererBackend.resolve(null, scratch).requestedId),
                    "null preference is auto");

            // Missing GL4ES in an empty dir blocks even the auto path.
            File empty = new File(scratch, "empty");
            if (!empty.mkdirs()) throw new IOException("fixture dir");
            RendererBackend.Plan missing = RendererBackend.resolve("auto", empty);
            check(missing.isBlocked() && missing.blockedReason.contains("libgl4es_114.so"),
                    "auto fails closed without the GL4ES library");
        } finally {
            deleteTree(scratch);
        }
        System.out.println("RendererBackendSelfTest: PASS (" + checks + " checks)");
    }

    private static void create(File dir, String name) throws IOException {
        File file = new File(dir, name);
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(new byte[128]);
        } finally {
            out.close();
        }
    }

    private static void check(boolean condition, String description) {
        checks++;
        if (!condition) throw new AssertionError(description);
    }

    private static void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }
}
