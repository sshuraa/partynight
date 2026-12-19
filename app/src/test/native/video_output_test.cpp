// Backend choice in VideoOutput: Vulkan only when preferred and available, GL otherwise.
// Usage: video_output_test <vk_test_core.so> <gl_test_core.so> <scratch dir>
#include <cstdio>
#include <cstdlib>
#include <string>

#include "../../main/cpp/android/video_output.h"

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

/** Loads [core] the way EmulatorRuntime does; returns the backend, or -1 if loading failed. */
int run(const char* core, const char* scratch, bool preferVulkan) {
    VideoOutput video;
    std::string error;
    if (!video.init(&error)) return -2;
    video.setPreferVulkan(preferVulkan);
    NoAudio audio;
    CoreHost host(&video, &audio, HostPaths{scratch, scratch});
    if (preferVulkan) host.setPreferredHwContext(RETRO_HW_CONTEXT_VULKAN);
    int result = -1;
    if (host.loadCore(core, &error) && host.loadGame("", &error) && video.begin(host, &error)) {
        result = static_cast<int>(video.backend());
        for (int i = 0; i < 3; ++i) host.runFrame();
        video.end(host);
    }
    host.unload();
    video.destroy();
    return result;
}
} // namespace

int main(int argc, char** argv) {
    if (argc < 4) return 2;
    setenv("EGL_PLATFORM", "surfaceless", 0);
    {
        GlRenderer probe;
        std::string error;
        if (!probe.init(&error)) {
            std::printf("No headless OpenGL ES 3 here; skipping the video output tests\n");
            return 0;
        }
        probe.destroy();
    }
    const int vk = static_cast<int>(VideoOutput::Backend::Vulkan), gl = static_cast<int>(VideoOutput::Backend::OpenGl);
    VkRenderer probe;
    if (probe.available()) CHECK(run(argv[1], argv[3], true) == vk);
    CHECK(run(argv[1], argv[3], false) == -1); // Vulkan-only core is refused when GL is selected
    CHECK(run(argv[2], argv[3], true) == gl);  // a GL core still gets GL when Vulkan is preferred
    CHECK(run(argv[2], argv[3], false) == gl);
    if (failures) {
        std::fprintf(stderr, "%d video output check(s) failed\n", failures);
        return 1;
    }
    std::printf("All video output tests passed\n");
    return 0;
}
