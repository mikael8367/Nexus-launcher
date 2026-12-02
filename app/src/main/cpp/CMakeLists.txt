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
