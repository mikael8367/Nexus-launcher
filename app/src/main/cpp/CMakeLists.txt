cmake_minimum_required(VERSION 3.22.1)
project(nexus_jvm_probe LANGUAGES C CXX)

add_library(nexus_jvm_probe SHARED
        android_jvm_library_probe.cpp
        android_jli_launch.cpp)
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
        GIT_TAG dc7d7054a5b4f3bec1dc23a42fd616a0847af948)
FetchContent_MakeAvailable(openal_soft)

if(TARGET OpenAL)
    set_target_properties(OpenAL PROPERTIES OUTPUT_NAME openal)
else()
    message(FATAL_ERROR "OpenAL Soft did not define its shared OpenAL target.")
endif()
