cmake_minimum_required(VERSION 3.20)
project(deskboxnt_ntcore LANGUAGES CXX ASM)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

file(GLOB NTCORE_SOURCES CONFIGURE_DEPENDS
    src/*.cpp
    src/*.S
    src/nt/*.cpp
    src/win32k/*.cpp
)

add_executable(ntcore ${NTCORE_SOURCES})
set_target_properties(ntcore PROPERTIES OUTPUT_NAME ntcore)

if(NOT CMAKE_SYSTEM_PROCESSOR STREQUAL "x86_64")
    target_compile_options(ntcore PRIVATE -ffixed-x18 -fno-sanitize=shadow-call-stack)
endif()

target_compile_options(ntcore PRIVATE
    -Wall
    -Wextra
    -Wno-unused-parameter
    -Wno-missing-field-initializers
    -fno-rtti
    "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}/..=/deskboxnt/native"
    "-fmacro-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}/..=/deskboxnt/native"
)

target_link_options(ntcore PRIVATE
    -static
    -Wl,--build-id=none
    -Wl,-z,noexecstack
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
    -Wl,--image-base=0x1F00000000
    -Wl,--wrap=mmap
    -Wl,--wrap=mmap64
)
