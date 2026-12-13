# Third-party notices

License texts are preserved in `third_party/licenses/` (repository) and, for
the renderer/audio components shipped in the APK, in
`app/src/main/assets/licenses/`.

## MojoLauncher (architecture, JNI shims, jawt, GLFW/MojoExec sources)
- Upstream: https://github.com/MojoLauncher/MojoLauncher — LGPL-3.0-only
  (`third_party/licenses/MojoLauncher-LGPL-3.0.txt`).
- GLFW Android backend, MojoExec and the LWJGL2-GLFW port are fetched at
  pinned commits by CMake (`app/src/main/cpp/CMakeLists.txt`); the AWT
  headless shims are no-op compatibility stubs.

## Holy GL4ES
- `libgl4es_114.so` in `app/src/main/jniLibs/arm64-v8a/` — MIT
  (`third_party/licenses/GL4ES-MIT.txt`).

## MobileGlues (vendored binary)
- `libmobileglues.so` (arm64-v8a), extracted from
  `MobileGlues-release.aar` in FoldCraftLauncher
  (https://github.com/FCL-Team/FoldCraftLauncher) at commit
  `5b503c050b011566ab5d5f9357300365dfcd3874`.
- SHA-256: `04099b0bb8ac8e6a1ccd0761e4cb1ff0de24a75b9502d99931b62f7ebbf21bed`
- License: LGPL-2.1 (`app/src/main/assets/licenses/mobileglues-lgplv2.1-license.txt`).
  Upstream source: https://github.com/MobileGL-Dev/MobileGlues

## Mesa / Kopper Zink (vendored binaries)
- `libEGL_mesa.so`, `libglapi.so`, `libglxshim.so`, `libzink_dri.so`
  (arm64-v8a), extracted from `kopper-zink-release.aar` in FoldCraftLauncher
  at commit `5b503c050b011566ab5d5f9357300365dfcd3874`.
- SHA-256:
  - `libEGL_mesa.so` `8fa8b21185a75506e28cd7020d9b8551c013afc1f3b227c028e038516c173f1e`
  - `libglapi.so` `4e790174e44ce55507b522840e757dba54d1c838d2df9650cfc33e41b616388b`
  - `libglxshim.so` `de28da7dad5c44377e65b1ff3d119a5ac382563b4df427aea6ad5d51121924ec`
  - `libzink_dri.so` `585fbd021a1195465d1f42c2be8d8aa3b770bda4155d4c7dd16a9dac08f3fff0`
- License: MIT (Mesa) — `app/src/main/assets/licenses/mesa-licenses.txt`.
  Upstream source: https://gitlab.freedesktop.org/mesa/mesa

## LWJGL2-GLFW compatibility port
- Upstream: https://github.com/MojoLauncher/lwjgl2-glfw (release `vv8m`) —
  BSD-3-Clause (`third_party/licenses/LWJGL2-GLFW-BSD-3-Clause.txt`).
  The original Mojang version JSON is kept unchanged; installation uses a
  separate local overlay pointing at the pinned ARM64 artifacts.

## OpenAL Soft
- Built by CMake at pinned commit `dc7d7054a5b4f3bec1dc23a42fd616a0847af948`
  (1.24.3) — LGPL-2.0-or-later, with PFFFT (BSD) and fmt (MIT) notices in
  `app/src/main/assets/licenses/`.

## XZ for Java
- `org.tukaani:xz:1.12` — 0BSD (`third_party/licenses/XZ-for-Java-0BSD.txt`).

## Java runtimes (ARM64)
- OpenJDK-style Android ARM64 packages produced by the MojoLauncher/Pojav
  multiarch build, preserved under `third_party/mojolauncher-runtimes/`
  (GPL-2.0 with classpath exception; see each package's `LICENSE`/`release`).
  They are downloaded/staged by the app from pinned SHA-256 sources and are
  not embedded in the APK.
