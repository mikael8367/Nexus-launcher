package br.com.nexuslauncher.graphics;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Narrow JNI bridge that dlopen()s the packaged GL4ES library and reports which
 * required OpenGL entry points it exports.
 *
 * <p>It deliberately does NOT call any GL function: invoking desktop-GL entry
 * points without a current EGL context is undefined behavior. Symbol presence is
 * confirmed with dladdr + stat so a reported symbol resolves into the very file
 * that was probed (same inode-pinning idea as {@code AndroidJvmLibraryProbe}).
 *
 * <p>Status: diagnostic only. GL4ES is not yet connected to a JVM, LWJGL, or any
 * game rendering path.
 */
public final class Gl4esProbeBridge {

    /** Exact packaged artifact this bridge accepts. */
    public static final String LIBRARY_NAME = "libgl4es_114.so";

    // Symbol bits. Must stay in sync with graphics_gl4es_probe.cpp.
    public static final int SYM_GL_GET_STRING = 1 << 0;
    public static final int SYM_GL_CLEAR_COLOR = 1 << 1;
    public static final int SYM_GL_CLEAR = 1 << 2;
    public static final int SYM_GL_VIEWPORT = 1 << 3;
    public static final int SYM_GL_GEN_TEXTURES = 1 << 4;
    public static final int SYM_GL_DELETE_TEXTURES = 1 << 5;
    public static final int SYM_GL_TEX_IMAGE_2D = 1 << 6;
    public static final int SYM_GL_BIND_TEXTURE = 1 << 7;
    public static final int SYM_GL_BEGIN = 1 << 8;
    public static final int SYM_GL_END = 1 << 9;
    public static final int REQUIRED_SYMBOLS_MASK = SYM_GL_GET_STRING | SYM_GL_CLEAR_COLOR
            | SYM_GL_CLEAR | SYM_GL_VIEWPORT | SYM_GL_GEN_TEXTURES | SYM_GL_DELETE_TEXTURES
            | SYM_GL_TEX_IMAGE_2D | SYM_GL_BIND_TEXTURE | SYM_GL_BEGIN | SYM_GL_END;

    private Gl4esProbeBridge() { }

    /**
     * Probes the packaged GL4ES artifact. Name and canonical path are validated
     * here and again natively; nothing user-supplied is ever loaded.
     */
    public static synchronized ProbeResult probe(File packagedLibrary) throws IOException {
        File canonical = validate(packagedLibrary);
        try {
            System.loadLibrary("nexus_jvm_probe");
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("A ponte JNI do aplicativo nao esta disponivel.", error);
        }
        long mask = nativeProbe(canonical.getPath());
        if (mask < 0) {
            int code = (int) -mask;
            throw new ProbeException(code, describeError(code));
        }
        return new ProbeResult((int) mask);
    }

    private static File validate(File library) throws IOException {
        if (library == null) throw new IOException("A biblioteca GL4ES e obrigatoria.");
        if (!LIBRARY_NAME.equals(library.getName())) {
            throw new IOException("Arquivo inesperado para o probe GL4ES: " + library.getName());
        }
        if (!library.isFile()) throw new IOException("A biblioteca GL4ES empacotada nao foi encontrada.");
        try {
            return library.getCanonicalFile();
        } catch (IOException error) {
            throw new IOException("Nao foi possivel resolver o caminho da biblioteca GL4ES.", error);
        }
    }

    static String describeError(int code) {
        switch (code) {
            case 1: return "Caminho da biblioteca GL4ES invalido ou nao canonico.";
            case 2: return "Falha ao carregar a biblioteca GL4ES (dlopen).";
            default: return "Erro interno da ponte de probe GL4ES.";
        }
    }

    /** Result of a successful probe. */
    public static final class ProbeResult {
        public final boolean loaded;
        public final int symbolMask;
        public final boolean allRequiredSymbolsPresent;

        ProbeResult(int symbolMask) {
            this.loaded = true;
            this.symbolMask = symbolMask;
            this.allRequiredSymbolsPresent =
                    (symbolMask & REQUIRED_SYMBOLS_MASK) == REQUIRED_SYMBOLS_MASK;
        }

        /** Names of required symbols the library does not export. */
        public List<String> missingSymbols() {
            List<String> missing = new ArrayList<String>();
            addIfMissing(missing, symbolMask, SYM_GL_GET_STRING, "glGetString");
            addIfMissing(missing, symbolMask, SYM_GL_CLEAR_COLOR, "glClearColor");
            addIfMissing(missing, symbolMask, SYM_GL_CLEAR, "glClear");
            addIfMissing(missing, symbolMask, SYM_GL_VIEWPORT, "glViewport");
            addIfMissing(missing, symbolMask, SYM_GL_GEN_TEXTURES, "glGenTextures");
            addIfMissing(missing, symbolMask, SYM_GL_DELETE_TEXTURES, "glDeleteTextures");
            addIfMissing(missing, symbolMask, SYM_GL_TEX_IMAGE_2D, "glTexImage2D");
            addIfMissing(missing, symbolMask, SYM_GL_BIND_TEXTURE, "glBindTexture");
            addIfMissing(missing, symbolMask, SYM_GL_BEGIN, "glBegin");
            addIfMissing(missing, symbolMask, SYM_GL_END, "glEnd");
            return missing;
        }

        private static void addIfMissing(List<String> missing, int symbolMask, int bit, String name) {
            if ((symbolMask & bit) == 0) missing.add(name);
        }
    }

    /** Thrown when native probing reports an error code. */
    public static final class ProbeException extends IOException {
        public final int code;

        ProbeException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static native long nativeProbe(String canonicalPath);
}
