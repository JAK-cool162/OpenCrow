# Native parts of OpenCrow's Linux environment: proot (runs Linux programs without root),
# its loader, and the two libraries proot needs. Built from third_party/ sources.
cmake_minimum_required(VERSION 3.22.1)
project(opencrow_native C ASM)

if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "The Linux environment supports arm64-v8a only")
endif()

set(TP "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party")
set(PROOT "${TP}/proot/src")
set(SHM "${TP}/libandroid-shmem")
set(TALLOC "${TP}/talloc")

# --- libraries ---
add_library(talloc SHARED "${TALLOC}/talloc.c")
target_include_directories(talloc PUBLIC "${TALLOC}")
target_compile_definitions(talloc PRIVATE _GNU_SOURCE
    TALLOC_BUILD_VERSION_MAJOR=2 TALLOC_BUILD_VERSION_MINOR=4 TALLOC_BUILD_VERSION_RELEASE=3)

add_library(android-shmem SHARED "${SHM}/shmem.c")
target_include_directories(android-shmem PUBLIC "${SHM}")
target_compile_definitions(android-shmem PRIVATE _PATH_TMP="/data/data/dev.opencrow.app/cache/")
target_link_libraries(android-shmem PRIVATE log android)

# --- loader: maps programs into memory for proot ---
add_executable(prootloader "${PROOT}/loader/loader.c" "${PROOT}/loader/assembly.S")
target_include_directories(prootloader PRIVATE "${PROOT}")
target_compile_options(prootloader PRIVATE -fPIC -ffreestanding)
target_link_options(prootloader PRIVATE -static -nostdlib
    "-Wl,--build-id=none,--rosegment,-Ttext=0x5400000000,-z,noexecstack,-u,pokedata_workaround")
set_target_properties(prootloader PROPERTIES OUTPUT_NAME "prootloader-bin" SUFFIX "")

add_custom_command(
    OUTPUT "${CMAKE_CURRENT_BINARY_DIR}/loader-info.c"
    COMMAND "${CMAKE_COMMAND}" "-DREADELF=${CMAKE_READELF}" "-DLOADER=$<TARGET_FILE:prootloader>"
            "-DOUTPUT=${CMAKE_CURRENT_BINARY_DIR}/loader-info.c" -P "${CMAKE_CURRENT_SOURCE_DIR}/LoaderInfo.cmake"
    DEPENDS prootloader "${CMAKE_CURRENT_SOURCE_DIR}/LoaderInfo.cmake"
    VERBATIM)

# --- proot ---
file(GLOB_RECURSE PROOT_SOURCES CONFIGURE_DEPENDS "${PROOT}/*.c")
list(FILTER PROOT_SOURCES EXCLUDE REGEX "/loader/|/\\.check_|/test/")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/build.h"
    "#ifndef BUILD_H\n#define BUILD_H\n#define VERSION \"5.1.107-opencrow\"\n#define HAVE_PROCESS_VM 1\n#define HAVE_SECCOMP_FILTER 1\n#endif\n")

add_executable(proot ${PROOT_SOURCES} "${CMAKE_CURRENT_BINARY_DIR}/loader-info.c")
target_include_directories(proot PRIVATE "${PROOT}" "${CMAKE_CURRENT_BINARY_DIR}" "${TALLOC}" "${SHM}")
target_compile_definitions(proot PRIVATE _FILE_OFFSET_BITS=64 _GNU_SOURCE ARG_MAX=131072
    WITH_LIBANDROID_SHMEM PROOT_UNBUNDLE_LOADER=".")
target_compile_options(proot PRIVATE -O2 -Wno-unused-parameter
    "SHELL:-include string.h" "SHELL:-include ${SHM}/shm.h")
target_link_options(proot PRIVATE "-Wl,-z,noexecstack")
target_link_libraries(proot PRIVATE talloc android-shmem)
set_target_properties(proot PROPERTIES OUTPUT_NAME "proot-bin" SUFFIX "")

# --- package the two programs as libproot.so and libprootloader.so ---
foreach(prog proot prootloader)
    add_library(${prog}-carrier SHARED carrier.c)
    set_target_properties(${prog}-carrier PROPERTIES OUTPUT_NAME ${prog})
    add_dependencies(${prog}-carrier ${prog})
    add_custom_command(TARGET ${prog}-carrier POST_BUILD
        COMMAND "${CMAKE_COMMAND}" -E copy "$<TARGET_FILE:${prog}>" "$<TARGET_FILE:${prog}-carrier>")
endforeach()

# 16 KB pages (Android 15+ devices)
foreach(t talloc android-shmem prootloader proot proot-carrier prootloader-carrier)
    target_link_options(${t} PRIVATE "-Wl,-z,max-page-size=16384")
endforeach()
