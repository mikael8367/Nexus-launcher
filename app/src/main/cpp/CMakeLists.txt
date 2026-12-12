cmake_minimum_required(VERSION 3.22.1)
project(nexus_jvm_probe LANGUAGES C CXX)

add_library(nexus_jvm_probe SHARED
        android_jvm_library_probe.cpp
        android_jli_launch.cpp
        graphics_gl4es_probe.cpp
        openal_device_probe.cpp)
target_compile_features(nexus_jvm_probe PRIVATE cxx_std_11)
target_compile_options(nexus_jvm_probe PRIVATE -Wall -Wextra -Werror)
target_link_libraries(nexus_jvm_probe PRIVATE ${CMAKE_DL_LIBS})

# Build OpenAL Soft as part of the Android native build so libopenal.so is
# packaged into the app's arm64-v8a native library directory. Do not use the
# prebuilt MojoLauncher wrapper/Oboe bundle (see third_party/openal audit).
include(FetchContent)
set(ALSOFT_BACKEND_OBOE OFF CACHE BOOL "Disable Oboe backend" FORCE)
set(ALSOFT_BACKEND_OPENSL ON CACHE BOOL "Enable OpenSL ES backend" FORCE)
set(ALSOFT_REQUIRE_OPENSL ON CACHE BOOL "Require OpenSL ES backend" FORCE)
set(ALSOFT_UTILS OFF CACHE BOOL "Disable OpenAL utilities" FORCE)
set(ALSOFT_EXAMPLES OFF CACHE BOOL "Disable OpenAL examples" FORCE)
set(ALSOFT_TESTS OFF CACHE BOOL "Disable OpenAL tests" FORCE)
set(ALSOFT_INSTALL_UTILS OFF CACHE BOOL "Disable OpenAL utility install" FORCE)
set(ALSOFT_INSTALL_EXAMPLES OFF CACHE BOOL "Disable OpenAL example install" FORCE)

FetchContent_Declare(openal_soft
        GIT_REPOSITORY https://github.com/kcat/openal-soft.git
        GIT_TAG 1.24.3
        GIT_SHALLOW TRUE)
FetchContent_MakeAvailable(openal_soft)

find_package(Git REQUIRED)
execute_process(
        COMMAND "${GIT_EXECUTABLE}" -C "${openal_soft_SOURCE_DIR}" rev-parse HEAD
        RESULT_VARIABLE OPENAL_GIT_RESULT
        OUTPUT_VARIABLE OPENAL_GIT_COMMIT
        OUTPUT_STRIP_TRAILING_WHITESPACE)
if(NOT OPENAL_GIT_RESULT EQUAL 0 OR
        NOT OPENAL_GIT_COMMIT STREQUAL "dc7d7054a5b4f3bec1dc23a42fd616a0847af948")
    message(FATAL_ERROR "OpenAL Soft 1.24.3 resolved to an unexpected source commit: ${OPENAL_GIT_COMMIT}")
endif()

if(TARGET OpenAL)
    set_target_properties(OpenAL PROPERTIES OUTPUT_NAME openal)
else()
    message(FATAL_ERROR "OpenAL Soft did not define its shared OpenAL target.")
endif()

# Android GLFW backend used by Mojang/LWJGL game windows.
# Keep both upstreams pinned to immutable commits; this is not desktop GLFW.
include(FetchContent)

set(GLFW_BUILD_ANDROID ON CACHE BOOL "Build GLFW Android platform" FORCE)
set(GLFW_BUILD_X11 OFF CACHE BOOL "Disable X11 on Android" FORCE)
set(GLFW_BUILD_WAYLAND OFF CACHE BOOL "Disable Wayland on Android" FORCE)
set(GLFW_BUILD_EXAMPLES OFF CACHE BOOL "Disable GLFW examples" FORCE)
set(GLFW_BUILD_TESTS OFF CACHE BOOL "Disable GLFW tests" FORCE)
set(GLFW_BUILD_DOCS OFF CACHE BOOL "Disable GLFW docs" FORCE)
set(GLFW_INSTALL OFF CACHE BOOL "Disable GLFW install rules" FORCE)
set(BUILD_SHARED_LIBS ON CACHE BOOL "Build shared GLFW library" FORCE)

FetchContent_Declare(mojoexec_upstream
        GIT_REPOSITORY https://github.com/MojoLauncher/mojoexec.git
        GIT_TAG 9ec4b836e93900135bad823eaac16ebc81cf6b98
        GIT_PROGRESS TRUE)
FetchContent_MakeAvailable(mojoexec_upstream)

# This pinned MojoExec revision includes the header in its C sources but not in
# its repository tree. The header has no declarations in this revision; provide
# the empty compatibility include rather than silently compiling against an
# unpinned local file.
set(MOJOEXEC_COMPAT_INCLUDE "${CMAKE_CURRENT_BINARY_DIR}/mojoexec-compat")
file(MAKE_DIRECTORY "${MOJOEXEC_COMPAT_INCLUDE}")
file(WRITE "${MOJOEXEC_COMPAT_INCLUDE}/paths.h"
        "/* Empty compatibility header for pinned MojoExec 9ec4b836e939. */\n")
target_include_directories(mojoexec PRIVATE "${MOJOEXEC_COMPAT_INCLUDE}")
# The pinned fake_dlfcn.c uses bool/true/false without importing stdbool.h.
target_compile_options(mojoexec PRIVATE -include stdbool.h)

# This pinned MojoExec source uses linker_ns_load() from nsbypass.h in
# vulkan_loader.c without including its declaration. Force-include that exact
# upstream header for this translation unit only.
set_source_files_properties(
        "${mojoexec_upstream_SOURCE_DIR}/vulkan_loader.c"
        PROPERTIES COMPILE_OPTIONS "-include${mojoexec_upstream_SOURCE_DIR}/driver_helper/nsbypass.h")

FetchContent_Declare(glfw_android
        GIT_REPOSITORY https://github.com/MojoLauncher/glfw.git
        GIT_TAG 7a6c6ceb51f20cd0db84dec2914ac1a0237051f6
        GIT_PROGRESS TRUE)
FetchContent_MakeAvailable(glfw_android)

if(NOT TARGET glfw OR NOT TARGET mojoexec)
    message(FATAL_ERROR "The Android GLFW/MojoExec targets were not created.")
endif()

target_compile_options(glfw PRIVATE -Wno-nullability-completeness)

# Build the actual LWJGL 2 JNI bridge used by Minecraft 1.12.2. The Mojo
# lwjgl2-glfw project is separate from GLFW itself: compiling GLFW alone does
# not provide org.lwjgl.opengl.* native methods (liblwjgl64.so).
FetchContent_Declare(mojo_lwjgl2_glfw_source
        GIT_REPOSITORY https://github.com/MojoLauncher/lwjgl2-glfw.git
        GIT_TAG bf01b1b05c417b55cffc04d85dbc3a9cfa3b93df
        GIT_SHALLOW TRUE
        GIT_PROGRESS TRUE)
FetchContent_GetProperties(mojo_lwjgl2_glfw_source)
if(NOT mojo_lwjgl2_glfw_source_POPULATED)
    FetchContent_Populate(mojo_lwjgl2_glfw_source)
endif()

find_package(Threads REQUIRED)
set(MOJO_LWJGL_NATIVE "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/native")
set(MOJO_LWJGL_GLFW_BASE "${MOJO_LWJGL_NATIVE}/common/glfw")
file(GLOB_RECURSE MOJO_LWJGL_OPENAL_SRC "${MOJO_LWJGL_NATIVE}/generated/openal/*.c")
file(GLOB_RECURSE MOJO_LWJGL_OPENCL_SRC "${MOJO_LWJGL_NATIVE}/generated/opencl/*.c")
file(GLOB_RECURSE MOJO_LWJGL_OPENGL_SRC "${MOJO_LWJGL_NATIVE}/generated/opengl/*.c")
file(GLOB MOJO_LWJGL_COMMON_SRC "${MOJO_LWJGL_NATIVE}/common/*.c")
file(GLOB MOJO_LWJGL_COMMON_GL_SRC "${MOJO_LWJGL_NATIVE}/common/opengl/*.c")
file(GLOB MOJO_LWJGL_LINUX_SRC "${MOJO_LWJGL_NATIVE}/linux/*.c")
set(MOJO_LWJGL_GLFW_SRC
        "${MOJO_LWJGL_GLFW_BASE}/org_lwjgl_opengl_GLFWPeerInfo.c"
        "${MOJO_LWJGL_GLFW_BASE}/org_lwjgl_opengl_GLFWContextImplementation.c"
        "${MOJO_LWJGL_GLFW_BASE}/org_lwjgl_opengl_GLFWDisplay.c"
        "${MOJO_LWJGL_GLFW_BASE}/glfw_hints.c"
        "${MOJO_LWJGL_GLFW_BASE}/extgl_glfw.c")

# The upstream LWJGL 2 Ant build generates these JNI headers from the
# compiled Java classes. Ant's legacy <javah> task is not available on JDK 17,
# so reproduce that exact header-generation step with javac -h on the host JDK.
find_program(MOJO_HOST_JAVAC javac HINTS "$ENV{JAVA_HOME}/bin" REQUIRED)
set(MOJO_LWJGL_JNI_HEADERS "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-headers")
set(MOJO_LWJGL_JAVA_CLASSES "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-java-classes")
set(MOJO_LWJGL_DEFAULT_HEADER "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_DefaultSysImplementation.h")
set(MOJO_LWJGL_BUFFER_HEADER "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_BufferUtils.h")
set(MOJO_LWJGL_OPENAL_HEADER "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_openal_AL.h")
# AL.java pulls in the full generated OpenGL capability graph when javac resolves
# its source dependencies. Only JNI declarations are needed for this header, so
# compile a minimal ABI-matching declaration stub instead of the full class.
set(MOJO_LWJGL_AL_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/openal/AL.java")
file(MAKE_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/openal")
file(WRITE "${MOJO_LWJGL_AL_JNI_STUB}" [=[
package org.lwjgl.openal;
public final class AL {
    private static native void nCreate(String oalPath);
    private static native void nCreateDefault();
    private static native void nDestroy();
    private static native void resetNativeStubs(Class clazz);
}
]=])
set(MOJO_LWJGL_CL_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opencl/CL.java")
set(MOJO_LWJGL_OPENCL_CALLBACK_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opencl/CallbackUtil.java")
set(MOJO_LWJGL_AWT_SURFACE_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opengl/AWTSurfaceLock.java")
set(MOJO_LWJGL_GL_CONTEXT_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opengl/GLContext.java")
set(MOJO_LWJGL_OPENGL_CALLBACK_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opengl/CallbackUtil.java")
set(MOJO_LWJGL_NV_PRESENT_VIDEO_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opengl/NVPresentVideoUtil.java")
set(MOJO_LWJGL_NV_VIDEO_CAPTURE_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opengl/NVVideoCaptureUtil.java")
set(MOJO_LWJGL_LINUX_SYS_JNI_STUB "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/LinuxSysImplementation.java")
file(MAKE_DIRECTORY
        "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opencl"
        "${CMAKE_CURRENT_BINARY_DIR}/mojo-lwjgl2-jni-src/org/lwjgl/opengl")
file(WRITE "${MOJO_LWJGL_CL_JNI_STUB}" [=[
package org.lwjgl.opencl;
import java.nio.ByteBuffer;
public final class CL {
    private static native void nCreate(String path);
    private static native void nCreateDefault();
    private static native void nDestroy();
    private static native long ngetFunctionAddress(long name);
    static native ByteBuffer getHostBuffer(long address, int size);
    private static native void resetNativeStubs(Class clazz);
}
]=])
file(WRITE "${MOJO_LWJGL_OPENCL_CALLBACK_JNI_STUB}" [=[
package org.lwjgl.opencl;
public final class CallbackUtil {
    private static native long ncreateGlobalRef(Object obj);
    static native void deleteGlobalRef(long ref);
    static native long getContextCallback();
    static native long getMemObjectDestructorCallback();
    static native long getProgramCallback();
    static native long getNativeKernelCallback();
    static native long getEventCallback();
    static native long getPrintfCallback();
    static native long getLogMessageToSystemLogAPPLE();
    static native long getLogMessageToStdoutAPPLE();
    static native long getLogMessageToStderrAPPLE();
}
]=])
file(WRITE "${MOJO_LWJGL_AWT_SURFACE_JNI_STUB}" [=[
package org.lwjgl.opengl;
import java.awt.Canvas;
import java.nio.ByteBuffer;
final class AWTSurfaceLock {
    private static native ByteBuffer createHandle();
    private static native boolean lockAndInitHandle(ByteBuffer handle, Canvas canvas);
    private static native void nUnlock(ByteBuffer handle);
}
]=])
file(WRITE "${MOJO_LWJGL_GL_CONTEXT_JNI_STUB}" [=[
package org.lwjgl.opengl;
public final class GLContext {
    private static native long ngetFunctionAddress(long functionName);
    private static native void nLoadOpenGLLibrary();
    private static native void nUnloadOpenGLLibrary();
    static native void resetNativeStubs(Class clazz);
}
]=])
file(WRITE "${MOJO_LWJGL_OPENGL_CALLBACK_JNI_STUB}" [=[
package org.lwjgl.opengl;
final class CallbackUtil {
    private static native long ncreateGlobalRef(Object obj);
    private static native void deleteGlobalRef(long globalRef);
    static native long getDebugOutputCallbackARB();
    static native long getDebugOutputCallbackAMD();
    static native long getDebugCallbackKHR();
}
]=])
file(WRITE "${MOJO_LWJGL_LINUX_SYS_JNI_STUB}" [=[
package org.lwjgl;
import java.lang.annotation.Native;
final class LinuxSysImplementation { @Native private static final int JNI_VERSION = 19; }
]=])
file(WRITE "${MOJO_LWJGL_NV_PRESENT_VIDEO_JNI_STUB}" [=[
package org.lwjgl.opengl;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
public final class NVPresentVideoUtil {
    private static native int nglEnumerateVideoDevicesNV(ByteBuffer peerInfo, LongBuffer devices, int devicesPosition);
    private static native boolean nglBindVideoDeviceNV(ByteBuffer peerInfo, int videoSlot, long videoDevice, IntBuffer attributes, int attributesPosition);
    private static native boolean nglQueryContextNV(ByteBuffer peerInfo, ByteBuffer contextHandle, int attribute, IntBuffer value, int valuePosition);
}
]=])
file(WRITE "${MOJO_LWJGL_NV_VIDEO_CAPTURE_JNI_STUB}" [=[
package org.lwjgl.opengl;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
public final class NVVideoCaptureUtil {
    private static native boolean nglBindVideoCaptureDeviceNV(ByteBuffer peerInfo, int videoSlot, long device);
    private static native int nglEnumerateVideoCaptureDevicesNV(ByteBuffer peerInfo, LongBuffer devices, int devicesPosition);
    private static native boolean nglLockVideoCaptureDeviceNV(ByteBuffer peerInfo, long device);
    private static native boolean nglQueryVideoCaptureDeviceNV(ByteBuffer peerInfo, long device, int attribute, IntBuffer value, int valuePosition);
    private static native boolean nglReleaseVideoCaptureDeviceNV(ByteBuffer peerInfo, long device);
}
]=])
add_custom_command(
        OUTPUT "${MOJO_LWJGL_DEFAULT_HEADER}" "${MOJO_LWJGL_BUFFER_HEADER}" "${MOJO_LWJGL_OPENAL_HEADER}"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opencl_CL.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opencl_CallbackUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_AWTSurfaceLock.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_GLContext.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_CallbackUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_NVPresentVideoUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_NVVideoCaptureUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_LinuxSysImplementation.h"
        COMMAND "${CMAKE_COMMAND}" -E make_directory "${MOJO_LWJGL_JNI_HEADERS}" "${MOJO_LWJGL_JAVA_CLASSES}"
        COMMAND "${MOJO_HOST_JAVAC}"
                -encoding UTF-8
                -sourcepath "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/java"
                -h "${MOJO_LWJGL_JNI_HEADERS}"
                -d "${MOJO_LWJGL_JAVA_CLASSES}"
                "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/java/org/lwjgl/DefaultSysImplementation.java"
                "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/java/org/lwjgl/BufferUtils.java"
                "${MOJO_LWJGL_AL_JNI_STUB}"
                "${MOJO_LWJGL_CL_JNI_STUB}"
                "${MOJO_LWJGL_OPENCL_CALLBACK_JNI_STUB}"
                "${MOJO_LWJGL_AWT_SURFACE_JNI_STUB}"
                "${MOJO_LWJGL_GL_CONTEXT_JNI_STUB}"
                "${MOJO_LWJGL_OPENGL_CALLBACK_JNI_STUB}"
                "${MOJO_LWJGL_NV_PRESENT_VIDEO_JNI_STUB}"
                "${MOJO_LWJGL_NV_VIDEO_CAPTURE_JNI_STUB}"
                "${MOJO_LWJGL_LINUX_SYS_JNI_STUB}"
        DEPENDS
                "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/java/org/lwjgl/DefaultSysImplementation.java"
                "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/java/org/lwjgl/BufferUtils.java"
                "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/java/org/lwjgl/SysImplementation.java"
                "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/src/java/org/lwjgl/PointerBuffer.java"
                "${MOJO_LWJGL_AL_JNI_STUB}"
                "${MOJO_LWJGL_CL_JNI_STUB}"
                "${MOJO_LWJGL_OPENCL_CALLBACK_JNI_STUB}"
                "${MOJO_LWJGL_AWT_SURFACE_JNI_STUB}"
                "${MOJO_LWJGL_GL_CONTEXT_JNI_STUB}"
                "${MOJO_LWJGL_OPENGL_CALLBACK_JNI_STUB}"
                "${MOJO_LWJGL_NV_PRESENT_VIDEO_JNI_STUB}"
                "${MOJO_LWJGL_NV_VIDEO_CAPTURE_JNI_STUB}"
                "${MOJO_LWJGL_LINUX_SYS_JNI_STUB}"
        COMMENT "Generating LWJGL 2 JNI headers with javac -h"
        VERBATIM)
add_custom_target(mojo_lwjgl2_jni_headers
        DEPENDS "${MOJO_LWJGL_DEFAULT_HEADER}" "${MOJO_LWJGL_BUFFER_HEADER}" "${MOJO_LWJGL_OPENAL_HEADER}"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opencl_CL.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opencl_CallbackUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_AWTSurfaceLock.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_GLContext.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_CallbackUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_NVPresentVideoUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_opengl_NVVideoCaptureUtil.h"
                "${MOJO_LWJGL_JNI_HEADERS}/org_lwjgl_LinuxSysImplementation.h")

# Android NDK supplies JNI headers through its sysroot. FindJNI is intentionally
# not used: it searches for a desktop JDK/AWT and fails for Android cross builds.
find_path(MOJO_ANDROID_JNI_INCLUDE jni.h
        PATHS "${CMAKE_SYSROOT}/usr/include"
        NO_DEFAULT_PATH)
if(NOT MOJO_ANDROID_JNI_INCLUDE)
    message(FATAL_ERROR "Android NDK JNI headers were not found in CMAKE_SYSROOT.")
endif()

# Mojo's JNI bridge links against the pinned Android GLFW target and the
# arm64-v8a jawt shim shipped by the same upstream project.
set(MOJO_JAWT_LIBRARY "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/arm64-v8a/libjawt.so")
if(NOT EXISTS "${MOJO_JAWT_LIBRARY}")
    message(FATAL_ERROR "The pinned MojoLauncher arm64-v8a libjawt.so is missing.")
endif()
add_library(lwjgl64 SHARED
        ${MOJO_LWJGL_OPENAL_SRC}
        ${MOJO_LWJGL_OPENCL_SRC}
        ${MOJO_LWJGL_OPENGL_SRC}
        ${MOJO_LWJGL_COMMON_SRC}
        ${MOJO_LWJGL_COMMON_GL_SRC}
        ${MOJO_LWJGL_GLFW_SRC}
        ${MOJO_LWJGL_LINUX_SRC})
target_include_directories(lwjgl64 PRIVATE
        "${MOJO_ANDROID_JNI_INCLUDE}"
        "${MOJO_LWJGL_NATIVE}/common"
        "${MOJO_LWJGL_JNI_HEADERS}"
        "${MOJO_LWJGL_NATIVE}/common/opengl"
        "${MOJO_LWJGL_NATIVE}/linux"
        "${mojo_lwjgl2_glfw_source_SOURCE_DIR}/platform_build/glfw-android")
# libjawt.so is packaged once through jniLibs; link it by search path to
# avoid declaring the same .so as both an imported CMake target and jniLibs input.
target_link_directories(lwjgl64 PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/arm64-v8a")
target_link_libraries(lwjgl64 PRIVATE glfw jawt m Threads::Threads)
add_dependencies(lwjgl64 mojo_lwjgl2_jni_headers)
target_compile_options(lwjgl64 PRIVATE -O2 -Wall)
target_link_options(lwjgl64 PRIVATE
        "-Wl,--version-script=${MOJO_LWJGL_NATIVE}/linux/lwjgl.map")
set_property(TARGET lwjgl64 PROPERTY C_STANDARD 99)
set_property(TARGET lwjgl64 PROPERTY C_STANDARD_REQUIRED ON)

# MojoLauncher AWT compatibility shims for Android OpenJDK. These are deliberately
# headless no-op JNI stubs, not a graphical AWT implementation.
set(MOJO_AWT_SHIMS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/mojolauncher/awt_xawt")
add_library(awt_headless SHARED "${MOJO_AWT_SHIMS}/dummy.c")
add_library(awt_xawt SHARED "${MOJO_AWT_SHIMS}/xawt_fake.c")
target_link_libraries(awt_xawt PRIVATE awt_headless)
target_compile_options(awt_xawt PRIVATE -Wno-unused-parameter)
