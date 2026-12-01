# Mojo Java 17/21 ARM64 pair installer — experimental

`MojoVerifiedPairRuntimeInstaller` is a file-only, opt-in transaction over **already-downloaded** Mojo artifacts. It does not fetch anything, execute or load code, alter launcher UI, register a runtime, set execute permissions, or imply that Minecraft can launch with the installed result. Keep this component explicitly experimental until the upstream source and artifact provenance, exact layouts, and behavior are independently reviewed and Android-device validation succeeds.

## Contract and safe use

- Call `install(...)` from a worker thread; it is synchronous and performs bounded disk I/O, RSA verification, XZ decoding and TAR extraction.
- Pass the original upstream Java 17 or 21 `version` manifest, the independently obtained signer certificate, and the already-available `universal.tar.xz` and `bin-arm64.tar.xz` files. The certificate must not come from the package being verified. The production path calls `MojoRuntimePackageVerifier.verify` over private snapshots of all four inputs; the same snapshot bytes are then used for XZ extraction, avoiding a verify/reopen path substitution.
- `trustedRoot` must already exist and be an app-private, internal, non-symlink directory. On Android, use a private internal files/no-backup location, never shared/external storage. Root creation and Android storage policy remain the caller's responsibility. The implementation checks canonical path identity and stages/commits only as direct children of that root.
- Successful IDs are fixed: `mojo-java-17-arm64` or `mojo-java-21-arm64`. An existing file, directory, alias or ID is a hard failure; no overwrite, merge, replacement, or automatic cleanup of existing IDs occurs. A private lock excludes concurrent cooperating calls. A same-root directory rename commits the complete validated tree; incomplete snapshots/stages are cleaned on failure where possible.
- Listen for `STARTING → SNAPSHOTTING → VERIFYING → EXTRACTING → VALIDATING → COMMITTING → INSTALLED`, or `FAILED`. Progress is reported while snapshotting. Callbacks execute on the invoking worker thread; UI callers must marshal updates to their UI executor. Callback runtime exceptions are ignored so a UI observer cannot interrupt filesystem cleanup/commit.
- Result `pinnedArtifactsVerified` is true only for the production verifier. `launchable` is always false. Do not hand this result to launch/registry code as authorization.

The accepted package verifier pins the original manifests, artifact digests, certificate DER and public key. Staging accepts ordinary USTAR files and directories and copies safe file symlinks to previously extracted regular files; directory links and extensions are rejected. It bounds XZ memory (64 MiB), compressed/decompressed streams, entries (30,000), individual files (256 MiB), and total expanded data (512 MiB). Layout validation requires `release`, `lib/modules` and ELF64 AArch64 headers for `bin/java`, `libjvm.so` and `lib/libjli.so`. Header checks do not establish loadability, Android compatibility, or dependency completeness. No runtime file is executed during validation.

## Host test

`sh scripts/test-mojo-verified-pair-installer-host.sh` compiles with JDK 8 and requires the already-cached `org.tukaani:xz:1.12` jar (`XZ_JAR=/path/to/xz-1.12.jar` may select it). The script intentionally performs no network requests. Host fixtures are tiny text/empty-byte payloads; the success-path test injects a package-private test verifier solely to exercise the transaction and must **not** be read as evidence of pinned package authentication. Production authenticity remains enforced only by `install(...)` and the pinned upstream verifier. No Android build/device evidence is claimed.

## Integration status

This is a standalone new class. No changes are made here to `RuntimeManager`, `VerifiedRuntimeInstaller`, launcher UI, registry, or application wiring. Before wiring it into the app, independently confirm that the approved files are present in the actual internal cache, decide how that cache and the trusted root are created, review the upstream source and pins, then test storage permissions, same-filesystem rename and runtime layout on Android API 23+ ARM64. Do not use network-sourced or user-shared files as the trusted root.
