package br.com.nexuslauncher.game.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Host-only regression tests; synthetic headers are not executable runtime binaries. */
public final class RuntimePackageMetadataSelectorSelfTest {
    private static final String HASH_A = repeat('a', 64);
    private static final String HASH_B = repeat('b', 64);
    private static int assertions;

    public static void main(String[] args) throws Exception {
        testSuccessfulSelectionAndNoInstallClaim();
        testSelectionRejectsIncompleteAmbiguousAndUnsafeMetadata();
        testFormatDiagnosisOnSyntheticFiles();
        System.out.println("Runtime package metadata tests passed (" + assertions + " assertions).");
    }

    private static void testSuccessfulSelectionAndNoInstallClaim() throws Exception {
        List<RuntimePackageMetadataSelector.AssetMetadata> assets = new ArrayList<RuntimePackageMetadataSelector.AssetMetadata>();
        assets.add(asset("universal.tar.xz", HASH_A));
        assets.add(asset("bin-arm64.tar.xz", HASH_B));
        assets.add(asset("version", "not-a-hash-is-irrelevant"));
        RuntimePackageMetadataSelector.Selection selected = RuntimePackageMetadataSelector.selectPojavArm64(assets, 8);
        check(selected.javaMajor == 8, "Java major retained");
        check("universal.tar.xz".equals(selected.universal.name), "universal selected");
        check("bin-arm64.tar.xz".equals(selected.arm64.name), "arm64 selected");
        check(selected.orderedAssets().size() == 2, "selection is exactly two payloads");
        check(!selected.installable, "selection must never imply installability");
        check(selected.diagnostic.contains("não instalável"), "diagnostic explains non-installability");
        List<RuntimePackageMetadataSelector.AssetMetadata> rootUrl = Arrays.asList(
                new RuntimePackageMetadataSelector.AssetMetadata("universal.tar.xz", "https://example.invalid", HASH_A),
                asset("bin-arm64.tar.xz", HASH_B));
        check(!RuntimePackageMetadataSelector.selectPojavArm64(rootUrl, 8).installable,
                "HTTPS URL with empty path remains valid metadata");

        List<RuntimePackageMetadataSelector.AssetMetadata> alias = Arrays.asList(
                asset("UNIVERSAL.TAR.XZ", HASH_A), asset("bin-aarch64.tar.xz", HASH_B));
        check(RuntimePackageMetadataSelector.selectPojavArm64(alias, 17).arm64.name.equals("bin-aarch64.tar.xz"),
                "legacy aarch64 alias accepted");
        check(RuntimePackageMetadataSelector.selectPojavArm64(assets, 25).javaMajor == 25,
                "Java 25 package metadata accepted");
    }

    private static void testSelectionRejectsIncompleteAmbiguousAndUnsafeMetadata() throws Exception {
        expectFailure(null, 8, "null inventory");
        expectFailure(Arrays.<RuntimePackageMetadataSelector.AssetMetadata>asList(asset("universal.tar.xz", HASH_A)),
                8, "missing arm64");
        expectFailure(Arrays.<RuntimePackageMetadataSelector.AssetMetadata>asList(asset("bin-arm64.tar.xz", HASH_A)),
                8, "missing universal");
        expectFailure(Arrays.asList(asset("universal.tar.xz", HASH_A), asset("UNIVERSAL.TAR.XZ", HASH_B),
                asset("bin-arm64.tar.xz", HASH_A)), 8, "duplicate universal");
        expectFailure(Arrays.asList(asset("universal.tar.xz", HASH_A), asset("bin-arm64.tar.xz", HASH_A),
                asset("bin-aarch64.tar.xz", HASH_B)), 8, "ambiguous architecture aliases");
        expectFailure(Arrays.asList(asset("universal.tar.xz", "bad"), asset("bin-arm64.tar.xz", HASH_B)),
                8, "invalid digest rejected");
        expectFailure(Arrays.asList(new RuntimePackageMetadataSelector.AssetMetadata("universal.tar.xz",
                "http://example.invalid/universal.tar.xz", HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                8, "non-HTTPS rejected");
        expectFailure(Arrays.asList(new RuntimePackageMetadataSelector.AssetMetadata("universal.tar.xz",
                "https://user@example.invalid/universal.tar.xz", HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                8, "userinfo in URL rejected");
        expectFailure(Arrays.asList(new RuntimePackageMetadataSelector.AssetMetadata("universal.tar.xz",
                "https://example.invalid:65536/universal.tar.xz", HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                8, "out-of-range URL port rejected");
        expectFailure(Arrays.asList(new RuntimePackageMetadataSelector.AssetMetadata("universal.tar.xz",
                "https://example.invalid/universal.tar.xz#fragment", HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                8, "fragment in download URL rejected");
        expectFailure(Arrays.asList(new RuntimePackageMetadataSelector.AssetMetadata("universal.tar.xz",
                "https://example.invalid/universal.tar.xz\r\nInjected: value", HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                8, "control characters in download URL rejected");
        expectFailure(Arrays.asList(new RuntimePackageMetadataSelector.AssetMetadata("universal.tar.xz",
                "https://example.invalid/" + repeat('x', 4097), HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                8, "oversized URL rejected");
        expectFailure(Arrays.asList(asset("../universal.tar.xz", HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                8, "path-like asset rejected");
        expectFailure(Arrays.asList(asset("universal.tar.xz", HASH_A), asset("bin-arm64.tar.xz", HASH_B)),
                11, "unsupported Java rejected");
        List<RuntimePackageMetadataSelector.AssetMetadata> withNull = new ArrayList<RuntimePackageMetadataSelector.AssetMetadata>();
        withNull.add(null);
        expectFailure(withNull, 8, "null asset rejected");
        withNull.clear();
        withNull.add(new RuntimePackageMetadataSelector.AssetMetadata(null, "https://example.invalid/x", HASH_A));
        expectFailure(withNull, 8, "null asset name rejected");
    }

    private static void testFormatDiagnosisOnSyntheticFiles() throws Exception {
        File temp = File.createTempFile("nexus-format-test", ".tmp");
        try {
            byte[] xz = new byte[] {(byte) 0xfd, 0x37, 0x7a, 0x58, 0x5a, 0x00, 1, 2};
            write(temp, xz);
            VerifiedRuntimeInstaller.ArchiveDiagnosis xzResult =
                    VerifiedRuntimeInstaller.diagnoseArchive(temp, "https://example.invalid/universal.tar.xz");
            check(xzResult.kind == VerifiedRuntimeInstaller.ArchiveKind.POJAV_TAR_XZ,
                    "actual installer preflight recognizes XZ");
            check(xzResult.message.contains("bin-arm64.tar.xz") && xzResult.message.contains("bloqueada"),
                    "XZ diagnosis names pair and fail-closed behavior");

            byte[] zip = new byte[] {'P', 'K', 3, 4, 0, 0, 0, 0};
            write(temp, zip);
            VerifiedRuntimeInstaller.ArchiveDiagnosis zipResult =
                    VerifiedRuntimeInstaller.diagnoseArchive(temp, "https://example.invalid/runtime.zip");
            check(zipResult.kind == VerifiedRuntimeInstaller.ArchiveKind.ZIP, "ZIP signature recognized");

            check(diagnoseFile(temp, "https://example.invalid/bad.tar.xz", zip).kind
                    == VerifiedRuntimeInstaller.ArchiveKind.INVALID, "suffix/signature mismatch rejected");
            check(diagnoseFile(temp, "https://example.invalid/bad.zip", xz).kind
                    == VerifiedRuntimeInstaller.ArchiveKind.POJAV_TAR_XZ, "magic beats misleading ZIP name safely");
            check(diagnoseFile(temp, "https://example.invalid/mystery.bin", new byte[] {1, 2, 3}).kind
                    == VerifiedRuntimeInstaller.ArchiveKind.UNKNOWN, "unknown format rejected");
            check(diagnoseFile(temp, "https://example.invalid/empty.zip", new byte[0]).kind
                    == VerifiedRuntimeInstaller.ArchiveKind.INVALID, "empty ZIP rejected");
        } finally {
            temp.delete();
        }
    }

    private static RuntimePackageMetadataSelector.AssetMetadata asset(String name, String digest) {
        return new RuntimePackageMetadataSelector.AssetMetadata(name,
                "https://github.com/example/repo/releases/download/tag/" + name, digest);
    }

    private static void expectFailure(List<RuntimePackageMetadataSelector.AssetMetadata> assets, int major,
            String label) throws Exception {
        boolean failed = false;
        try {
            RuntimePackageMetadataSelector.selectPojavArm64(assets, major);
        } catch (IOException expected) {
            failed = true;
        }
        check(failed, label);
    }

    private static VerifiedRuntimeInstaller.ArchiveDiagnosis diagnoseFile(File file, String url, byte[] bytes)
            throws IOException {
        write(file, bytes);
        return VerifiedRuntimeInstaller.diagnoseArchive(file, url);
    }

    private static void write(File file, byte[] bytes) throws IOException {
        FileOutputStream out = new FileOutputStream(file);
        try { out.write(bytes); } finally { out.close(); }
    }

    private static String repeat(char value, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }

    private static void check(boolean condition, String label) {
        assertions++;
        if (!condition) throw new AssertionError(label);
    }
}
