cmake_minimum_required(VERSION 3.22.1)
project(kira_sqlite_vec LANGUAGES C)

# Optional Android NDK build for statically linked sqlite-vec v0.1.9 registered into libsqlcipher.so
# via sqlite3_auto_extension (keeping SQLITE_OMIT_LOAD_EXTENSION intact).
#
# Supply -DKIRA_SQLITE_VEC_SRC_DIR=/path/to/unpacked/sqlite-vec-0.1.9-amalgamation
# and -DKIRA_SQLITE3_INCLUDE_DIR=/path/to/sqlite3-headers when invoking CMake from an NDK build.
# Pinned release checksum (sqlite-vec-0.1.9-amalgamation.zip):
#   SHA-256: b87cdda12112657ba5ab8842f0088a4090982eaf41f22b2bd6d495b81765a8c9

set(KIRA_SQLITE_VEC_SRC_DIR "" CACHE PATH "Directory containing sqlite-vec.c and sqlite-vec.h")
set(KIRA_SQLITE3_INCLUDE_DIR "" CACHE PATH "Directory containing sqlite3.h matching sqlcipher-android")

if(NOT KIRA_SQLITE_VEC_SRC_DIR OR NOT EXISTS "${KIRA_SQLITE_VEC_SRC_DIR}/sqlite-vec.c")
    message(FATAL_ERROR "Set -DKIRA_SQLITE_VEC_SRC_DIR to the unpacked sqlite-vec v0.1.9 amalgamation directory.")
endif()

add_library(kira_sqlite_vec SHARED
    kira_sqlite_vec_jni.c
    "${KIRA_SQLITE_VEC_SRC_DIR}/sqlite-vec.c"
)

target_include_directories(kira_sqlite_vec PRIVATE
    "${KIRA_SQLITE_VEC_SRC_DIR}"
    "${KIRA_SQLITE3_INCLUDE_DIR}"
)

# Compile sqlite-vec using standard loadable extension ABI (pApi jump table) so libkira_sqlite_vec.so
# links without undefined sqlite3_* symbols and binds cleanly to libsqlcipher.so via sqlite3_auto_extension.
target_compile_options(kira_sqlite_vec PRIVATE
    -O2
)

# Android 15+ 16 KB ELF page-size alignment requirement.
target_link_options(kira_sqlite_vec PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)

target_link_libraries(kira_sqlite_vec PRIVATE
    dl
    m
    log
)
