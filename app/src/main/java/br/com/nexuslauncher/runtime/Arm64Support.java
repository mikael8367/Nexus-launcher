package br.com.nexuslauncher.runtime;

import android.os.Build;
import android.os.Process;

/** ARM64 ABI checks kept separate from runtime-artifact availability. */
public final class Arm64Support {
    private Arm64Support() {
    }

    /** Pure check over Android's 64-bit ABI list, delegated to Mojo-derived classification. */
    public static boolean containsArm64Abi(String[] supported64BitAbis) {
        return AndroidRuntimeArchitecture.supportsArm64(supported64BitAbis);
    }

    /**
     * Returns whether this process is 64-bit and the device advertises arm64-v8a.
     * Process.is64Bit() is available from API 23; the app minSdk is 23.
     */
    public static boolean deviceSupportsArm64() {
        return AndroidRuntimeArchitecture.supportsArm64Runtime(
                Process.is64Bit(), Build.SUPPORTED_64_BIT_ABIS);
    }
}
