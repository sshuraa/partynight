cmake_minimum_required(VERSION 3.22.1)
project(partynight LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Oboe (low-latency audio) comes from the com.google.oboe:oboe AAR via Prefab.
find_package(oboe REQUIRED CONFIG)

# ---------------------------------------------------------------------------------------------
# The libretro frontend bridge, loaded by NativeBridge.kt
# ---------------------------------------------------------------------------------------------
add_library(partynight_bridge SHARED
    core/core_host.cpp
    core/input_mapper.cpp
    android/gl_renderer.cpp
    android/vk_renderer.cpp
    android/video_output.cpp
    android/audio_output.cpp
    android/emulator_runtime.cpp
    android/jni_bridge.cpp
)
target_compile_options(partynight_bridge PRIVATE -Wall -Wextra -Wno-unused-parameter -fvisibility=hidden)
target_link_libraries(partynight_bridge PRIVATE oboe::oboe EGL GLESv3 android log dl)

# ---------------------------------------------------------------------------------------------
# Built-in test core: exercises video, audio, input, save RAM and save states without a ROM.
# Loaded by the bridge with dlopen like any downloaded core.
# ---------------------------------------------------------------------------------------------
add_library(partynight_testcore SHARED testcore/test_core.c)
target_compile_options(partynight_testcore PRIVATE -Wall)
target_link_libraries(partynight_testcore PRIVATE m)
