# Pojav runtime package metadata and format gate

`RuntimePackageMetadataSelector` is a fail-closed metadata helper for a single release's split ARM64 package. It requires exactly one `universal.tar.xz` and exactly one `bin-arm64.tar.xz` (or legacy `bin-aarch64.tar.xz`), validates selected HTTPS URLs and SHA-256 syntax, and records the requested Java major. It rejects incomplete or ambiguous pairs. It does not fetch assets, establish publisher identity, or treat a syntactically valid digest as trusted. The caller must bind the list to one release and authenticate the release metadata/digests independently.

Selection is **not installation**: the returned plan always has `installable=false`. `VerifiedRuntimeInstaller` still accepts only a self-contained ZIP with the required JRE layout. After the digest check and before extraction it now checks archive magic and gives a specific fail-closed diagnosis for TAR.XZ, unknown formats, and extension/signature mismatches. It never sends TAR.XZ bytes to `ZipInputStream`.

## Upstream format observations

The upstream `tarjdk.sh` at `MojoLauncher/android-openjdk-build-multiarch` uses `tar cJf` to create XZ-compressed TAR archives from the JRE and JDK image roots (the script changes into each root before archiving `.`). This confirms that these are not ZIP files. The script alone does not specify or verify a secure merging/extraction contract for a paired `universal` plus architecture archive. Pojav-style component packages expose those as separate assets; both would need to be verified and safely merged into one runtime tree.

A real installer is intentionally deferred. Java 8 on Android has no built-in XZ/TAR reader; adding one requires a reviewed, API-23-compatible decompression/TAR implementation and a safe merge policy. That implementation must cap compressed and expanded sizes, entry count and per-entry size; reject duplicate/conflicting paths, traversal, special files and links; verify both package digests against independently authenticated metadata before extraction; stage privately; validate the resulting runtime; and commit without overwriting. No dependency was added and no downloaded runtime/APK was used here.

## Host regression tests

Run `scripts/test-runtime-package-metadata-host.sh` with JDK 8. It compiles against a tiny Android `Build` stub and tests metadata selection, missing/duplicate assets, unsafe names, unsupported Java, malformed digest/URL, and ZIP/XZ/unknown/mismatched magic. The archives are tiny synthetic header files only; no runtime binary is included or executed. The Gradle dependency list was left unchanged.
