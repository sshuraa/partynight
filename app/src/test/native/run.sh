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
