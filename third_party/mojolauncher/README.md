# MojoLauncher JNI/JVM source reference (not integrated)

Status: **source-only reference snapshot**. These upstream files have not been compiled, tested, adapted, or integrated into Nexus Launcher. They are not a working runtime, and inclusion here does not prove that JVM creation or Minecraft startup works. No build, executable, runtime, or binary was downloaded or run for this task.

## Provenance

- Upstream project: [MojoLauncher](https://github.com/MojoLauncher/MojoLauncher)
- Pinned upstream commit: [`510e12ee6825c77f6db61b8d3025841ef7b6c1e9`](https://github.com/MojoLauncher/MojoLauncher/commit/510e12ee6825c77f6db61b8d3025841ef7b6c1e9)
- Raw source base: `https://raw.githubusercontent.com/MojoLauncher/MojoLauncher/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/`
- Upstream license: GNU LGPL v3, as declared by the upstream `LICENSE`; the license text already present in this repository at `third_party/licenses/MojoLauncher-LGPL-3.0.txt` was checked byte-for-byte against that upstream file (SHA-256 `e3a994d82e644b03a792a930f574002658412f62407f5fee083f2555c5f23118`). Keep attribution and applicable LGPL notices if these files are reused or modified. This source-only copy does not itself satisfy any future distribution obligations; review the license and provide corresponding source/notices if distributing a derivative.
- Each included file is preserved unmodified from that commit. Files follow their upstream relative paths below `upstream/`.

## What is included

The central JNI implementation is `upstream/app_mojo/src/main/jni/jre_launcher/jre_launcher.c`: it resolves a runtime's `JNI_CreateJavaVM` symbol with `dlopen`/`dlsym`, prepares `JavaVMInitArgs`, calls the function, and enters the configured Java main class. Alongside it are the direct local helper/header sources for argument conversion, error stages, ELF dependency hints, abort/exit handling, logging, and the hook declarations needed to read the initialization flow. This is a deliberately small reference subset, **not a complete upstream checkout**.

## Required integration dependencies (not bundled here)

- Android NDK toolchain and Android's JNI headers/ABI, Bionic/POSIX interfaces (`dlopen`/`dlsym`, `sigaction`, futex/syscalls, pthread), ELF headers, and Android logging (`<android/log.h>`).
- A compatible Java runtime/JVM shared library that exports `JNI_CreateJavaVM`; this repository contains no runtime or JVM binaries.
- The upstream hook implementations and their dependencies, including `native_library_hook.c`, the `jvm_hooks` C implementations (class-loader, `exec`, LWJGL/EMUI hooks), and MojoExec. They are intentionally omitted, so references such as `installClassLoaderHooks` and `hookExec` are not resolved by this subset. `setup_abort_wait` and `abort_call` are defined in the included `abort_wait.c`.
- The upstream Java side and application classes, including `git.artdeell.mojo.utils.jre.JavaRunner` (whose JNI symbols are exported here), `VMLoadException`, and Android `ExitActivity`; Java source is not copied in this minimal C-focused slice.
- The upstream CMake setup/submodules, app manifest, native libraries, and the rest of the launcher/runtime integration. None is included.

Do not treat the files as safe or ready to execute merely because they are source. Review the implementation, provenance, dependencies, Android/API/ABI assumptions, and LGPL obligations before any future build or integration. In particular, the copied abort path uses a futex wake count of zero and may leave a waiting thread blocked; the ELF parser and dynamic linker helpers also need bounds and failure handling audits. These findings concern the reference source, not a demonstrated issue in Nexus's active flow. This task did not compile or execute them.

## Included upstream source files

- `upstream/app_mojo/src/main/jni/jre_launcher/jre_launcher.c` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/jre_launcher/jre_launcher.c)
- `upstream/app_mojo/src/main/jni/jre_launcher/abort_wait.c` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/jre_launcher/abort_wait.c)
- `upstream/app_mojo/src/main/jni/jre_launcher/elf_hinter.c` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/jre_launcher/elf_hinter.c)
- `upstream/app_mojo/src/main/jni/jre_launcher/elf_hinter.h` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/jre_launcher/elf_hinter.h)
- `upstream/app_mojo/src/main/jni/jre_launcher/load_stages.h` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/jre_launcher/load_stages.h)
- `upstream/app_mojo/src/main/jni/utils.c` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/utils.c)
- `upstream/app_mojo/src/main/jni/utils.h` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/utils.h)
- `upstream/app_mojo/src/main/jni/log.h` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/log.h)
- `upstream/app_mojo/src/main/jni/elf_defs.h` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/elf_defs.h)
- `upstream/app_mojo/src/main/jni/jvm_hooks/jvm_hooks.h` — [pinned upstream file](https://github.com/MojoLauncher/MojoLauncher/blob/510e12ee6825c77f6db61b8d3025841ef7b6c1e9/app_mojo/src/main/jni/jvm_hooks/jvm_hooks.h)

## Verified source checksums

SHA-256 of the downloaded UTF-8 text files:

- `app_mojo/src/main/jni/jre_launcher/jre_launcher.c` — `b00eb41947a8bfce2819ec8477b161b2d74d0fa501743242cedd4f29cefbe4b7` (8458 bytes)
- `app_mojo/src/main/jni/jre_launcher/abort_wait.c` — `3389f89d9319969575a1c2b577b6fba9f11c8ec727fea55470d7ca33cc939734` (2257 bytes)
- `app_mojo/src/main/jni/jre_launcher/elf_hinter.c` — `cb307cabe93400293f335ceec6a671f9020d4f30097d522480f131b69f68ac54` (3920 bytes)
- `app_mojo/src/main/jni/jre_launcher/elf_hinter.h` — `e063a054b3f30970221ec637707c912c13ab682bbd91768e7c0799ac28359f59` (315 bytes)
- `app_mojo/src/main/jni/jre_launcher/load_stages.h` — `047c4988c496de80d27582a3aa4a5ffb85f1a73fa273ca5fd40a8823f44edfa4` (472 bytes)
- `app_mojo/src/main/jni/utils.c` — `fc10a25d5222ad1e46802935b20fdf3fbc38a0100820b57274eb3239a02fdad9` (4406 bytes)
- `app_mojo/src/main/jni/utils.h` — `1d3d4e8367ca9259bbc98d6bd47766fb0f87daa8bd7a20e0d509afc7023d2448` (468 bytes)
- `app_mojo/src/main/jni/log.h` — `2cbc6931afe0ddfc4a1b93b8dfc6dfcfbdb7c38e569c35425a805e7697cd7bd6` (512 bytes)
- `app_mojo/src/main/jni/elf_defs.h` — `4a0f99c55924be68d00d190c187d09f12b68c65cdc54f2c60c2eb4937e34e724` (677 bytes)
- `app_mojo/src/main/jni/jvm_hooks/jvm_hooks.h` — `5e004dd26eec37080998931b49dd43f17cadae5351eab9445c114e2dcfed65cd` (284 bytes)
