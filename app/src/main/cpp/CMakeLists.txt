cmake_minimum_required(VERSION 3.22.1)
project(deskbox_wimextract LANGUAGES C CXX)

set(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../..")
set(WIMLIB_DIR "${REPO_ROOT}/third_party/wimlib")
set(WIMLIB_CONFIG_DIR "${REPO_ROOT}/native/config/android-arm64")

set(WIMLIB_SOURCES
    src/avl_tree.c
    src/blob_table.c
    src/compress_common.c
    src/cpu_features.c
    src/decompress.c
    src/decompress_common.c
    src/dentry.c
    src/encoding.c
    src/error.c
    src/extract.c
    src/file_io.c
    src/header.c
    src/inode.c
    src/inode_fixup.c
    src/inode_table.c
    src/integrity.c
    src/lzms_common.c
    src/lzms_decompress.c
    src/lzx_common.c
    src/lzx_decompress.c
    src/metadata_resource.c
    src/paths.c
    src/pathlist.c
    src/pattern.c
    src/reparse.c
    src/resource.c
    src/security.c
    src/sha1.c
    src/tagged_items.c
    src/textfile.c
    src/threads.c
    src/timestamp.c
    src/util.c
    src/verify.c
    src/wim.c
    src/xml.c
    src/xmlproc.c
    src/xpress_decompress.c
    src/unix_apply.c
)
list(TRANSFORM WIMLIB_SOURCES PREPEND "${WIMLIB_DIR}/")

add_library(wimextract SHARED
    wim_bridge.cpp
    ${WIMLIB_SOURCES}
)

set_target_properties(wimextract PROPERTIES
    C_STANDARD 99
    C_STANDARD_REQUIRED YES
    C_EXTENSIONS YES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED YES
    CXX_EXTENSIONS NO
    C_VISIBILITY_PRESET hidden
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN YES
    POSITION_INDEPENDENT_CODE YES
)

target_include_directories(wimextract PRIVATE
    "${WIMLIB_CONFIG_DIR}"
    "${WIMLIB_DIR}/include"
)

target_compile_definitions(wimextract PRIVATE
    HAVE_CONFIG_H
    BUILDING_WIMLIB
    _GNU_SOURCE
    _LARGEFILE_SOURCE
    _FILE_OFFSET_BITS=64
)

target_compile_options(wimextract PRIVATE
    -fno-common
    -ffunction-sections
    -fdata-sections
    -Wno-pointer-sign
    -Wno-unused-parameter
    $<$<NOT:$<CONFIG:Debug>>:-Oz>
    $<$<NOT:$<CONFIG:Debug>>:-flto=thin>
)

target_link_options(wimextract PRIVATE
    -Wl,--gc-sections
    -Wl,--no-undefined
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/wimextract.map"
    $<$<NOT:$<CONFIG:Debug>>:-flto=thin>
)

target_link_libraries(wimextract PRIVATE log android)

# The GPU's pictures without a copy (desktop/DirectFrame.kt).
add_library(deskboxframe SHARED direct_frame.cpp)
set_target_properties(deskboxframe PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED YES
    CXX_EXTENSIONS NO
    POSITION_INDEPENDENT_CODE YES
)
target_compile_options(deskboxframe PRIVATE -Wall -Wextra -fno-rtti -fno-exceptions)
target_link_options(deskboxframe PRIVATE
    -Wl,--no-undefined
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)
target_link_libraries(deskboxframe PRIVATE android nativewindow)
