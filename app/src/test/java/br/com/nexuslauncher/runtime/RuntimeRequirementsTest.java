package br.com.nexuslauncher.runtime;

/** Lightweight test harness; invoke main() with Android and org.json classes available. */
public final class RuntimeRequirementsTest {
    private RuntimeRequirementsTest() {
    }

    public static void main(String[] args) {
        parsesOfficialJavaMajors();
        fallsBackOnlyWhenJavaVersionIsAbsent();
        rejectsMalformedPresentJavaVersion();
        rejectsOutOfRangeJavaMajor();
        detectsArm64OnlyFromThe64BitAbiList();
        reportsEveryRequestedRuntimeAsPending();
    }

    private static void parsesOfficialJavaMajors() {
        assertMajor("{\"id\":\"1.16.5\",\"javaVersion\":{\"component\":\"jre-legacy\",\"majorVersion\":8}}", 8,
                VersionRequirements.Source.OFFICIAL_METADATA);
        assertMajor("{\"javaVersion\":{\"component\":\"java-runtime-gamma\",\"majorVersion\":17}}", 17,
                VersionRequirements.Source.OFFICIAL_METADATA);
        assertMajor("{\"javaVersion\":{\"majorVersion\":21}}", 21,
                VersionRequirements.Source.OFFICIAL_METADATA);
        assertMajor("{\"javaVersion\":{\"majorVersion\":25}}", 25,
                VersionRequirements.Source.OFFICIAL_METADATA);
    }

    private static void fallsBackOnlyWhenJavaVersionIsAbsent() {
        assertMajor("{\"id\":\"old-version\"}", VersionRequirements.LEGACY_JAVA_MAJOR_VERSION,
                VersionRequirements.Source.LEGACY_DEFAULT);
    }

    private static void rejectsMalformedPresentJavaVersion() {
        expectIllegalArgument("{\"javaVersion\":null}");
        expectIllegalArgument("{\"javaVersion\":{}}");
        expectIllegalArgument("{\"javaVersion\":{\"majorVersion\":\"17\"}}");
        expectIllegalArgument("{\"javaVersion\":{\"majorVersion\":17.5}}");
        expectIllegalArgument("{\"javaVersion\":{\"majorVersion\":17.0}}");
        expectIllegalArgument("{\"javaVersion\":{\"majorVersion\":999999999999999999999}}");
        expectIllegalArgument("not-json");
    }

    private static void rejectsOutOfRangeJavaMajor() {
        expectIllegalArgument("{\"javaVersion\":{\"majorVersion\":0}}");
        expectIllegalArgument("{\"javaVersion\":{\"majorVersion\":101}}");
    }

    private static void detectsArm64OnlyFromThe64BitAbiList() {
        check(Arm64Support.containsArm64Abi(new String[] {"arm64-v8a", "armeabi-v7a"}),
                "arm64-v8a should be detected");
        check(!Arm64Support.containsArm64Abi(new String[] {"armeabi-v7a", "x86_64"}),
                "a 32-bit ABI list must not count as arm64");
        check(!Arm64Support.containsArm64Abi(null), "null ABI list should be unsupported");
    }

    private static void reportsEveryRequestedRuntimeAsPending() {
        String[] expectedIds = {
                "java-8-arm64", "java-17-arm64", "java-21-arm64", "java-25-arm64", "lwjgl-2", "lwjgl-3",
                "glfw", "openal", "gl4es", "zink", "caciocavallo-awt", "arm64-native-libraries"
        };
        check(RuntimeInventory.entries().size() == expectedIds.length, "inventory size differs");
        for (int i = 0; i < expectedIds.length; i++) {
            RuntimeInventory.Entry entry = RuntimeInventory.entries().get(i);
            check(expectedIds[i].equals(entry.id), "missing inventory entry " + expectedIds[i]);
            check(entry.status == RuntimeInventory.Status.PENDING, "entry must remain pending: " + entry.id);
            for (int previous = 0; previous < i; previous++) {
                check(!entry.id.equals(RuntimeInventory.entries().get(previous).id),
                        "duplicate inventory entry: " + entry.id);
            }
        }
    }

    private static void assertMajor(String json, int expectedMajor, VersionRequirements.Source expectedSource) {
        VersionRequirements.JavaRequirement requirement =
                VersionRequirements.fromOfficialMetadataJson(json);
        check(requirement.majorVersion == expectedMajor, "unexpected Java major version");
        check(requirement.source == expectedSource, "unexpected requirement provenance");
    }

    private static void expectIllegalArgument(String json) {
        try {
            VersionRequirements.fromOfficialMetadataJson(json);
            throw new AssertionError("Expected malformed metadata to be rejected");
        } catch (IllegalArgumentException expected) {
            // Expected: malformed/present-but-invalid metadata must not trigger the legacy fallback.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
