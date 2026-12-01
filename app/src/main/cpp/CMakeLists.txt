cmake_minimum_required(VERSION 3.22.1)
project(nexus_jvm_probe LANGUAGES CXX)

add_library(nexus_jvm_probe SHARED
        android_jvm_library_probe.cpp
        android_jli_launch.cpp
        graphics_gl4es_probe.cpp)
target_compile_features(nexus_jvm_probe PRIVATE cxx_std_11)
target_compile_options(nexus_jvm_probe PRIVATE -Wall -Wextra -Werror)
target_link_libraries(nexus_jvm_probe PRIVATE ${CMAKE_DL_LIBS})
