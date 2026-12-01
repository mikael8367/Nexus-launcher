package br.com.nexuslauncher.runtime;

import java.util.Locale;

/**
 * Android ABI-name classification adapted from MojoLauncher Architecture.java.
 * This intentionally recognizes only canonical Android ABI names and common architecture aliases;
 * unknown strings never fall through to ARM. This class describes device ABIs, not runtime binaries.
 *
 * @see <a href="https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/java/git/artdeell/mojo/Architecture.java">MojoLauncher source at 510e12e</a>
 * @see <a href="https://www.gnu.org/licenses/lgpl-3.0.html">GNU LGPL version 3</a>
 */
public final class AndroidRuntimeArchitecture {
    private static final String ANDROID_ARM64_ABI = "arm64-v8a";

    private AndroidRuntimeArchitecture() { }

    public enum Architecture {
        ARM64,
        ARM32,
        X86_64,
        X86,
        UNSUPPORTED
    }

    /** Maps one Android ABI or conventional architecture alias without substring guessing. */
    public static Architecture classify(String abi) {
        if (abi == null) return Architecture.UNSUPPORTED;
        String value = abi.trim().toLowerCase(Locale.ROOT);
        if ("arm64-v8a".equals(value) || "aarch64".equals(value)) return Architecture.ARM64;
        if ("armeabi-v7a".equals(value) || "armeabi".equals(value)
                || "arm".equals(value) || "aarch32".equals(value)) return Architecture.ARM32;
        if ("x86_64".equals(value) || "amd64".equals(value)) return Architecture.X86_64;
        if ("x86".equals(value) || "i386".equals(value) || "i486".equals(value)
                || "i586".equals(value) || "i686".equals(value)) return Architecture.X86;
        return Architecture.UNSUPPORTED;
    }

    /** Scans every ABI in Android's 64-bit list; only the canonical Android ABI authorizes JLI. */
    public static boolean supportsArm64(String[] supported64BitAbis) {
        if (supported64BitAbis == null) return false;
        for (String abi : supported64BitAbis) {
            // Classification is shared with architecture selection, but Android runtime binaries
            // still require the exact ABI tag rather than a generic aarch64 alias.
            if (ANDROID_ARM64_ABI.equals(abi) && classify(abi) == Architecture.ARM64) return true;
        }
        return false;
    }

    /** Both the device ABI and this app process must match the 64-bit runtime binary. */
    public static boolean supportsArm64Runtime(boolean processIs64Bit, String[] supported64BitAbis) {
        return processIs64Bit && supportsArm64(supported64BitAbis);
    }
}
