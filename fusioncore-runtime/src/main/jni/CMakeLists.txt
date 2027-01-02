cmake_minimum_required(VERSION 3.22.1)
project(unityLibrary CXX)

if(NOT DEFINED UPSTREAM_JNI_DIR)
    message(FATAL_ERROR "UPSTREAM_JNI_DIR is required to build the pinned FusionCore sources")
endif()

add_subdirectory("${UPSTREAM_JNI_DIR}/main" main)
add_subdirectory(fusion)
