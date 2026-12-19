#!/usr/bin/env bash
# Builds and runs the desktop tests for the libretro host (Linux/macOS, needs a C++17 compiler).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
cpp="$here/../../main/cpp"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT

CC="${CC:-cc}"
CXX="${CXX:-c++}"
"$CC" -std=gnu11 -O1 -fPIC -shared -o "$out/test_core.so" "$cpp/testcore/test_core.c" -lm
"$CXX" -std=c++17 -O1 -Wall -Wextra -o "$out/host_test" \
  "$here/host_test.cpp" "$cpp/core/core_host.cpp" "$cpp/core/input_mapper.cpp" -ldl -lpthread
"$out/host_test" "$out/test_core.so" "$out"

# Vulkan renderer (skips itself when there's no Vulkan driver; install mesa-vulkan-drivers for lavapipe,
# and the Khronos validation layer to have it checked).
if [ -f /usr/include/vulkan/vulkan.h ]; then
  "$CXX" -std=c++17 -O1 -fPIC -shared -o "$out/vk_test_core.so" "$here/vk_test_core.cpp"
  "$CXX" -std=c++17 -O1 -Wall -o "$out/vk_test" \
    "$here/vk_test.cpp" "$cpp/android/vk_renderer.cpp" "$cpp/core/core_host.cpp" "$cpp/core/input_mapper.cpp" -ldl -lpthread
  "$out/vk_test" "$out/vk_test_core.so" "$out"
else
  echo "Vulkan headers not installed; skipping the Vulkan renderer tests"
fi

# OpenGL ES renderer, headless through Mesa (needs libegl-dev and libgles-dev).
if [ -f /usr/include/EGL/egl.h ] && [ -f /usr/include/GLES3/gl3.h ]; then
  "$CXX" -std=c++17 -O1 -fPIC -shared -o "$out/gl_test_core.so" "$here/gl_test_core.cpp" -lGLESv2
  "$CXX" -std=c++17 -O1 -Wall -I"$here/stubs" -o "$out/gl_test" \
    "$here/gl_test.cpp" "$cpp/android/gl_renderer.cpp" "$cpp/core/core_host.cpp" "$cpp/core/input_mapper.cpp" \
    -lEGL -lGLESv2 -ldl -lpthread
  "$out/gl_test" "$out/gl_test_core.so" "$out"
else
  echo "EGL/GLES headers not installed; skipping the GL renderer tests"
fi

# Backend choice (needs both of the above).
if [ -f "$out/vk_test_core.so" ] && [ -f "$out/gl_test_core.so" ]; then
  "$CXX" -std=c++17 -O1 -Wall -I"$here/stubs" -o "$out/video_output_test" "$here/video_output_test.cpp" \
    "$cpp/android/video_output.cpp" "$cpp/android/gl_renderer.cpp" "$cpp/android/vk_renderer.cpp" \
    "$cpp/core/core_host.cpp" "$cpp/core/input_mapper.cpp" -lEGL -lGLESv2 -ldl -lpthread
  "$out/video_output_test" "$out/vk_test_core.so" "$out/gl_test_core.so" "$out"
fi
