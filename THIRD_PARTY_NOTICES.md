# Third-party notices

## MojoLauncher architecture classification

- Upstream project: [MojoLauncher/MojoLauncher](https://github.com/MojoLauncher/MojoLauncher)
- Source file: `app_mojo/src/main/java/git/artdeell/mojo/Architecture.java`
- Pinned upstream revision: `510e12ee6825c77f6db61b8d3025841ef7b6c1e9`
- Upstream license: GNU Lesser General Public License v3.0 (LGPL-3.0-only); the upstream license text at that revision is preserved in `third_party/licenses/MojoLauncher-LGPL-3.0.txt`.
- Integration: `app/src/main/java/br/com/nexuslauncher/runtime/AndroidRuntimeArchitecture.java` is a narrow adaptation of the upstream architecture-name classification. It recognizes canonical Android ABIs and common aliases by exact match, and fails closed for unknown names. `Arm64Support` uses this helper to require both a 64-bit app process and canonical `arm64-v8a` device ABI; the experimental JLI service has not yet been connected to this helper. A source-only reference snapshot of MojoLauncher's JNI/JVM code is preserved in `third_party/mojolauncher/`; it is not compiled as a replacement JVM launcher. The existing GLFW and MojoExec sources are fetched at pinned commits by CMake. The GL4ES ARM64 file is separately present in the app package; this does not establish a working render path.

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

## MojoLauncher LWJGL2-GLFW compatibility port

- Upstream source: [MojoLauncher/lwjgl2-glfw](https://github.com/MojoLauncher/lwjgl2-glfw), release tag `vv8m`.
- Upstream README reports testing with Minecraft 1.12.2 and Forge 1.12.2. This is upstream test information, not a Nexus device test.
- Upstream license: 3-Clause BSD; the upstream `doc/LICENSE` notice is preserved in `third_party/licenses/LWJGL2-GLFW-BSD-3-Clause.txt`.
- Native source revision: `bf01b1b05c417b55cffc04d85dbc3a9cfa3b93df`. CMake compiles the upstream `src/native` sources into `liblwjgl64.so`, links the separately built Android GLFW target, and links the ARM64 `libjawt.so` binary from the same upstream repository. The `libjawt.so` file is preserved at `app/src/main/jniLibs/arm64-v8a/libjawt.so`.
- Integration: `MojoLwjgl2GlfwCatalog` and `MojoLwjgl2GlfwMetadata` map the specific legacy LWJGL2 coordinates listed by MojoLauncher to `2.9.4-mojo`. `VanillaInstaller` downloads the pinned Java JARs and ARM64 native classifier using the upstream SHA-1 and size values. The original Mojang version JSON is kept unchanged; a separate `.nexus.json` launch overlay is created. The JInput platform-native entry is skipped, matching MojoLauncher's substitution metadata.
- `LaunchInvocationPreparer` keeps the LWJGL2 platform entry out of the Java classpath and validates/extracts its ARM64 native archive through the existing native-archive checks.
- The GLFW Android bridge defers native initialization until its Java callbacks are installed, preventing synchronous native callbacks from dereferencing null callback fields during class initialization.
- The artifacts are pinned to the upstream release/source and built or fetched during installation; the presence of `liblwjgl64.so` in the build output does not establish that the embedded HotSpot JVM successfully loads or uses it. AWT, full graphics, audio and on-device tests remain outstanding.

## MojoLauncher AWT headless compatibility shims

- Upstream: [MojoLauncher/MojoLauncher](https://github.com/MojoLauncher/MojoLauncher), pinned source branch `v3_openjdk`; the copied files are `app_mojo/src/main/jni/awt_xawt/dummy.c` and `xawt_fake.c`.
- License: LGPL-3.0-only; the upstream license is preserved in `third_party/licenses/MojoLauncher-LGPL-3.0.txt`.
- Integration: CMake builds `libawt_headless.so` and `libawt_xawt.so` for the Android native ABI. The XAWT JNI entry points are no-op compatibility stubs and report GTK unavailable. They can satisfy selected native symbol lookups; they do not provide a desktop GUI, full AWT rendering, or proof that Java 8 AWT works on-device.
