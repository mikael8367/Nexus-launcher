package br.com.nexuslauncher.runtime;

import android.os.Build;

/** ARM64 ABI checks kept separate from runtime-artifact availability. */
public final class Arm64Support {
    private static final String ARM64_ABI = "arm64-v8a";

    private Arm64Support() {
    }

    /** Pure check over the ABI list supplied by Android or by a test. */
    public static boolean containsArm64Abi(String[] supported64BitAbis) {
        if (supported64BitAbis == null) {
            return false;
        }
        for (String abi : supported64BitAbis) {
            if (ARM64_ABI.equals(abi)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether this device advertises arm64-v8a among its 64-bit ABIs.
     * Build.SUPPORTED_64_BIT_ABIS is available since API 21, below this app's minSdk 23.
     */
    public static boolean deviceSupportsArm64() {
        return containsArm64Abi(Build.SUPPORTED_64_BIT_ABIS);
    }
}
