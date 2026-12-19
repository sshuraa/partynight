// Desktop test for GlRenderer (Mesa, headless EGL): a core that caches its GL state must find it
// untouched every frame, and each presented frame must show the core's picture, letterboxed.
// Usage: gl_test <gl_test_core.so> <scratch dir>
#include <dlfcn.h>

#include <cstdio>
#include <cstdlib>
#include <string>

#include "../../main/cpp/android/gl_renderer.h"
#include "../../main/cpp/core/core_host.h"

bool pn_verbose_logging = false;
using namespace pn;

static int failures = 0;
#define CHECK(cond)                                                              \
    do {                                                                         \
        if (!(cond)) {                                                           \
            std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
            ++failures;                                                          \
        }                                                                        \
    } while (0)

namespace {
class NoAudio : public AudioSink {
public:
    void onAudio(const int16_t*, size_t) override {}
    void onSampleRateChanged(double) override {}
};
} // namespace

int main(int argc, char** argv) {
    if (argc < 3) {
        std::fprintf(stderr, "usage: gl_test <gl_test_core.so> <scratch dir>\n");
        return 2;
    }
    setenv("EGL_PLATFORM", "surfaceless", 0);
    GlRenderer renderer;
    std::string error;
    if (!renderer.init(&error)) {
        std::printf("No headless OpenGL ES 3 here (%s); skipping the GL renderer tests\n", error.c_str());
        return 0;
    }
    NoAudio audio;
    CoreHost host(&renderer, &audio, HostPaths{argv[2], argv[2]});
    CHECK(host.loadCore(argv[1], &error));
    CHECK(host.loadGame("", &error));
    CHECK(host.usesHwRender());
    CHECK(renderer.beginHw(host, &error));
    CHECK(renderer.setOffscreenWindow(400, 240)); // wider than 4:3: 40 px bars each side

    void* lib = dlopen(argv[1], RTLD_NOW | RTLD_NOLOAD);
    auto violations = reinterpret_cast<int (*)()>(dlsym(lib, "pn_test_state_violations"));
    auto color = reinterpret_cast<uint32_t (*)()>(dlsym(lib, "pn_test_color"));
    CHECK(violations && color);

    int good = 0;
    for (int i = 0; i < 30; ++i) {
        host.runFrame();
        CHECK(renderer.present());
        uint32_t picture = 0, bar = 1;
        CHECK(renderer.readWindowPixel(200, 120, &picture));
        CHECK(renderer.readWindowPixel(10, 120, &bar));
        const uint32_t want = color();
        auto near = [](uint32_t a, uint32_t b) {
            for (int s = 0; s < 32; s += 8) {
                int d = static_cast<int>((a >> s) & 0xFF) - static_cast<int>((b >> s) & 0xFF);
                if (d < -2 || d > 2) return false;
            }
            return true;
        };
        if (near(picture, want) && (bar & 0xFFFFFF) == 0) ++good;
        else std::fprintf(stderr, "  frame %d: picture %08x bar %08x want %08x\n", i, picture, bar, want);
    }
    CHECK(good == 30);
    CHECK(violations() == 0);
    if (violations()) std::fprintf(stderr, "  core state changed behind its back on %d frames\n", violations());

    // A bigger internal resolution mid-game (FBO regrown) must also leave the core's state alone.
    retro_game_geometry bigger{320, 240, 1280, 960, 4.0f / 3.0f};
    renderer.onGeometryChanged(bigger);
    host.runFrame();
    CHECK(renderer.present());
    CHECK(violations() == 0);

    renderer.endHw(host);
    host.unload();
    renderer.destroy();
    if (failures) {
        std::fprintf(stderr, "%d GL renderer check(s) failed\n", failures);
        return 1;
    }
    std::printf("All GL renderer tests passed\n");
    return 0;
}
