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

# The host halves of the drivers (native/driver), as PocketNT's kernel/CMakeLists.txt builds them. Each is an ordinary Android
# program that the NT core starts next to itself: pntgpu draws Direct3D with the phone's Vulkan driver, pntvk runs Vulkan for
# Windows programs that draw with it themselves, pntvideo decodes video with MediaCodec and pntsound plays and records with
# AAudio. The app packages them as lib<name>.so so that Android installs them where an app may execute its own files.
set(DESKBOXNT_HOST_COMPILE_OPTIONS
    -Wall
    -Wextra
    -Wno-unused-parameter
    -Wno-missing-field-initializers
    "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}/..=/deskboxnt/native"
    "-fmacro-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}/..=/deskboxnt/native"
)
set(DESKBOXNT_HOST_LINK_OPTIONS
    -static-libstdc++
    -Wl,--build-id=none
    -Wl,-z,noexecstack
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)

# Vulkan 1.3 is Android 13's: on older versions pntgpu does not start, and Windows has only the software adapter.
file(GLOB PNTGPU_SOURCES CONFIGURE_DEPENDS ../driver/gpu/*.cpp)
add_executable(pntgpu ${PNTGPU_SOURCES} ../driver/common/vk_loader.cpp)
target_compile_options(pntgpu PRIVATE --target=aarch64-linux-android33 ${DESKBOXNT_HOST_COMPILE_OPTIONS})
target_link_options(pntgpu PRIVATE --target=aarch64-linux-android33 ${DESKBOXNT_HOST_LINK_OPTIONS})
target_link_libraries(pntgpu PRIVATE dl nativewindow)

add_executable(pntvk ../driver/vulkan/host.cpp ../driver/vulkan/host_loader.cpp ../driver/common/vk_loader.cpp)
target_compile_options(pntvk PRIVATE --target=aarch64-linux-android33 ${DESKBOXNT_HOST_COMPILE_OPTIONS} -fno-rtti)
target_link_options(pntvk PRIVATE --target=aarch64-linux-android33 ${DESKBOXNT_HOST_LINK_OPTIONS})
target_link_libraries(pntvk PRIVATE dl)

add_executable(pntvideo ../driver/video/main.cpp ../driver/video/decoder.cpp)
target_compile_options(pntvideo PRIVATE ${DESKBOXNT_HOST_COMPILE_OPTIONS})
target_link_options(pntvideo PRIVATE ${DESKBOXNT_HOST_LINK_OPTIONS})
target_link_libraries(pntvideo PRIVATE mediandk log dl)

add_executable(pntsound ../driver/sound/main.cpp ../driver/sound/aaudio.cpp)
target_compile_options(pntsound PRIVATE ${DESKBOXNT_HOST_COMPILE_OPTIONS})
target_link_options(pntsound PRIVATE ${DESKBOXNT_HOST_LINK_OPTIONS})
target_link_libraries(pntsound PRIVATE aaudio log)
