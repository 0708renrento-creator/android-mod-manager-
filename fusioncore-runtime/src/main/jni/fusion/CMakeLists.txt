cmake_minimum_required(VERSION 3.22.1)
project(fusion)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED True)

set(UPSTREAM_FUSION_DIR "${UPSTREAM_JNI_DIR}/fusion")
set(LIB_FOLDER "${UPSTREAM_JNI_DIR}/../jniLibs/${CMAKE_ANDROID_ARCH_ABI}")

add_library(fusion SHARED
        fusion.cpp
        "${UPSTREAM_FUSION_DIR}/src/fusion_config.cpp"
        "${UPSTREAM_FUSION_DIR}/src/dotnet.cpp"
        "${UPSTREAM_FUSION_DIR}/src/exports.cpp"
        "${UPSTREAM_FUSION_DIR}/src/logger.cpp"
        "${UPSTREAM_FUSION_DIR}/src/hooking/allocator.cpp"
        "${UPSTREAM_FUSION_DIR}/src/hooking/il2cpp.cpp"
        "${UPSTREAM_FUSION_DIR}/src/hooking/safehook.cpp"
        "${UPSTREAM_FUSION_DIR}/src/hooking/libunity.cpp"
        "${UPSTREAM_FUSION_DIR}/src/utilities/asm.cpp"
        "${UPSTREAM_FUSION_DIR}/src/utilities/elf.cpp"
        "${UPSTREAM_FUSION_DIR}/src/utilities/library.cpp"
        "${UPSTREAM_FUSION_DIR}/src/utilities/java.cpp"
)

target_include_directories(fusion PUBLIC "${UPSTREAM_FUSION_DIR}/include")

target_link_libraries(
        fusion
        PUBLIC
        main
        android
        log
        "${LIB_FOLDER}/libdobby.so"
        "${LIB_FOLDER}/libcoreclr.so"
)
