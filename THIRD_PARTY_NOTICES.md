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
