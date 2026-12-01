# Third-party notices

## MojoLauncher architecture classification

- Upstream project: [MojoLauncher/MojoLauncher](https://github.com/MojoLauncher/MojoLauncher)
- Source file: `app_mojo/src/main/java/git/artdeell/mojo/Architecture.java`
- Pinned upstream revision: `510e12ee6825c77f6db61b8d3025841ef7b6c1e9`
- Upstream license: GNU Lesser General Public License v3.0 (LGPL-3.0-only); the upstream license text at that revision is preserved in `third_party/licenses/MojoLauncher-LGPL-3.0.txt`.
- Integration: `app/src/main/java/br/com/nexuslauncher/runtime/AndroidRuntimeArchitecture.java` is a narrow adaptation of the upstream architecture-name classification. It recognizes canonical Android ABIs and common aliases by exact match, and fails closed for unknown names. `Arm64Support` uses this helper to require both a 64-bit app process and canonical `arm64-v8a` device ABI; the experimental JLI service has not yet been connected to this helper. A source-only reference snapshot of MojoLauncher's JNI/JVM code is preserved in `third_party/mojolauncher/`; it is not compiled or integrated. No runtime, renderer, or native binary has been imported.

The adaptation is intentionally limited to architecture classification and does not imply that any Java runtime or Minecraft version has been started or validated.

## XZ for Java

- Artifact: `org.tukaani:xz:1.12` ([upstream](https://tukaani.org/xz/java.html)); license: 0BSD, preserved in `third_party/licenses/XZ-for-Java-0BSD.txt`.
- Used by `MojoXzRuntimeStager` to decode bounded TAR.XZ payloads before the existing non-installable TAR staging checks. This does not authenticate or launch a runtime.

## OpenAL Soft and bundled dependencies

- Project: [OpenAL Soft](https://github.com/kcat/openal-soft), version 1.24.3, pinned to commit `dc7d7054a5b4f3bec1dc23a42fd616a0847af948` by the Android CMake build.
- OpenAL Soft license: LGPL-2.0-or-later; license text preserved in `third_party/licenses/OpenAL-Soft-LGPL-2.0.txt` and app assets.
- PFFFT license notice: BSD; preserved in `third_party/licenses/OpenAL-Soft-PFFFT-BSD.txt` and app assets.
- fmt license notice: MIT; preserved in `third_party/licenses/OpenAL-Soft-fmt-MIT.txt` and app assets.
- Android build enables OpenSL ES and disables Oboe. The native library is loaded before the experimental JLI call. This is not proof that LWJGL's OpenAL binding or in-game audio playback works.
