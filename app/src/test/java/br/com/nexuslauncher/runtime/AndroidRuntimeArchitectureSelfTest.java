package br.com.nexuslauncher.runtime;

/** Pure-Java checks for Mojo-derived Android ABI classification. */
public final class AndroidRuntimeArchitectureSelfTest {
    private AndroidRuntimeArchitectureSelfTest() { }

    public static void main(String[] args) {
        mapsKnownAbiNamesExactly();
        unknownAndMisleadingNamesFailClosed();
        scansAll64BitAbisButDoesNotTrust32BitLists();
    }

    private static void mapsKnownAbiNamesExactly() {
        check(AndroidRuntimeArchitecture.classify("arm64-v8a")
                == AndroidRuntimeArchitecture.Architecture.ARM64, "Android ARM64 ABI not recognized");
        check(AndroidRuntimeArchitecture.classify(" AARCH64 ")
                == AndroidRuntimeArchitecture.Architecture.ARM64, "ARM64 alias not recognized");
        check(AndroidRuntimeArchitecture.classify("armeabi-v7a")
                == AndroidRuntimeArchitecture.Architecture.ARM32, "Android ARM32 ABI not recognized");
        check(AndroidRuntimeArchitecture.classify("x86_64")
                == AndroidRuntimeArchitecture.Architecture.X86_64, "Android x86_64 ABI not recognized");
        check(AndroidRuntimeArchitecture.classify("i686")
                == AndroidRuntimeArchitecture.Architecture.X86, "x86 alias not recognized");
    }

    private static void unknownAndMisleadingNamesFailClosed() {
        check(AndroidRuntimeArchitecture.classify(null)
                == AndroidRuntimeArchitecture.Architecture.UNSUPPORTED, "null must be unsupported");
        check(AndroidRuntimeArchitecture.classify("mips64")
                == AndroidRuntimeArchitecture.Architecture.UNSUPPORTED, "unsupported ABI must be rejected");
        check(AndroidRuntimeArchitecture.classify("not-arm64-v8a")
                == AndroidRuntimeArchitecture.Architecture.UNSUPPORTED, "substring must not imply ARM64");
        check(AndroidRuntimeArchitecture.classify("x86_64-runtime")
                == AndroidRuntimeArchitecture.Architecture.UNSUPPORTED, "suffix must not imply x86_64");
    }

    private static void scansAll64BitAbisButDoesNotTrust32BitLists() {
        check(AndroidRuntimeArchitecture.supportsArm64(new String[] {"x86_64", "arm64-v8a"}),
                "secondary 64-bit ABI should be detected");
        check(!AndroidRuntimeArchitecture.supportsArm64(new String[] {"armeabi-v7a", "x86_64"}),
                "non-ARM64 ABI entries must not authorize ARM64");
        check(!AndroidRuntimeArchitecture.supportsArm64(new String[] {"aarch64"}),
                "architecture alias must not authorize Android-specific JLI");
        check(!AndroidRuntimeArchitecture.supportsArm64(null), "null ABI list must be unsupported");
        check(!AndroidRuntimeArchitecture.supportsArm64(new String[0]), "empty ABI list must be unsupported");
        check(AndroidRuntimeArchitecture.supportsArm64Runtime(true,
                new String[] {"arm64-v8a"}), "64-bit process on ARM64 device should be allowed");
        check(!AndroidRuntimeArchitecture.supportsArm64Runtime(false,
                new String[] {"arm64-v8a"}), "32-bit process must not load ARM64 runtime");
        check(!AndroidRuntimeArchitecture.supportsArm64Runtime(true,
                new String[] {"x86_64"}), "non-ARM64 device must not load ARM64 runtime");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
