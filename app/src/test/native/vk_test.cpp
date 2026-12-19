// Desktop test for VkRenderer with a software Vulkan driver (Mesa lavapipe) and the Khronos
// validation layer: a Vulkan core (vk_test_core.cpp) renders through CoreHost, the renderer copies
// each frame onto an offscreen stand-in for the swapchain, and we read the pixels back.
// Usage: vk_test <vk_test_core.so> <scratch dir>
#include <dlfcn.h>

#include <cstdio>
#include <cstdlib>
#include <string>

#include "../../main/cpp/android/vk_renderer.h"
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

class Sink : public VideoSink {
public:
    explicit Sink(VkRenderer& r) : r_(r) {}
    bool acceptHwRender(const retro_hw_render_callback& request) override { return r_.acceptHwRender(request); }
    uintptr_t currentFramebuffer() override { return 0; }
    retro_proc_address_t procAddress(const char*) override { return nullptr; }
    void onVideoFrame(const void* data, unsigned w, unsigned h, size_t) override { r_.onVideoFrame(data, w, h); }
    void onGeometryChanged(const retro_game_geometry& g) override { r_.onGeometryChanged(g); }
    bool setContextNegotiation(const retro_hw_render_context_negotiation_interface* iface) override { return r_.setContextNegotiation(iface); }
    const retro_hw_render_interface* hwRenderInterface() override { return r_.hwRenderInterface(); }

private:
    VkRenderer& r_;
};

class NoAudio : public AudioSink {
public:
    void onAudio(const int16_t*, size_t) override {}
    void onSampleRateChanged(double) override {}
};

void runScenario(const char* corePath, const std::string& scratch, const char* name) {
    std::printf("-- %s\n", name);
    VkRenderer renderer;
    renderer.enableValidation(true);
    Sink sink(renderer);
    NoAudio audio;
    CoreHost host(&sink, &audio, HostPaths{scratch, scratch});
    host.setPreferredHwContext(RETRO_HW_CONTEXT_VULKAN);
    std::string error;
    CHECK(renderer.available());
    CHECK(host.loadCore(corePath, &error));
    CHECK(host.loadGame("", &error));
    CHECK(host.usesHwRender());
    if (!renderer.beginHw(host, &error)) {
        std::fprintf(stderr, "beginHw: %s\n", error.c_str());
        ++failures;
        return;
    }
    std::printf("   device: %s\n", renderer.deviceName().c_str());

    void* lib = dlopen(corePath, RTLD_NOW | RTLD_NOLOAD);
    auto expected = reinterpret_cast<uint32_t (*)()>(dlsym(lib, "pn_test_expected_color"));
    CHECK(expected != nullptr);

    // A 4:3 game on a 4:3 target fills it; on a wider target it's letterboxed with black bars.
    CHECK(renderer.setOffscreenTarget(320, 240));
    int matched = 0;
    for (int i = 0; i < 12; ++i) {
        host.runFrame();
        CHECK(renderer.present());
        uint32_t center = 0, corner = 0;
        CHECK(renderer.readOffscreenPixel(160, 120, &center));
        CHECK(renderer.readOffscreenPixel(2, 2, &corner));
        if (center == expected() && corner == expected()) ++matched;
        else std::fprintf(stderr, "   frame %d: center %08x corner %08x expected %08x\n", i, center, corner, expected());
    }
    CHECK(matched == 12); // every frame shows that frame's colour (no stale sync-index image)

    CHECK(renderer.setOffscreenTarget(400, 240)); // 320x240 picture centred: bars at x < 40
    for (int i = 0; i < 3; ++i) {
        host.runFrame();
        CHECK(renderer.present());
    }
    uint32_t bar = 1, picture = 0;
    CHECK(renderer.readOffscreenPixel(10, 120, &bar));
    CHECK(renderer.readOffscreenPixel(200, 120, &picture));
    CHECK(bar == 0xFF000000u || bar == 0u);
    CHECK(picture == expected());

    // Frames without a new picture (the core skipped one) must not deadlock the next.
    host.runFrame();
    CHECK(renderer.present());
    CHECK(!renderer.present()); // nothing new
    host.runFrame();
    CHECK(renderer.present());

    renderer.endHw(host);
    host.unload();
    CHECK(renderer.validationErrors() == 0);
}

} // namespace

int main(int argc, char** argv) {
    if (argc < 3) {
        std::fprintf(stderr, "usage: vk_test <vk_test_core.so> <scratch dir>\n");
        return 2;
    }
    {
        VkRenderer probe;
        if (!probe.available()) {
            std::printf("No Vulkan driver here; skipping the Vulkan renderer tests\n");
            return 0;
        }
    }
    unsetenv("PN_VK_TEST_SEMAPHORE");
    unsetenv("PN_VK_TEST_NO_NEGOTIATION");
    runScenario(argv[1], argv[2], "core creates the device (like Dolphin), queue-order sync");
    setenv("PN_VK_TEST_SEMAPHORE", "1", 1);
    runScenario(argv[1], argv[2], "core hands over a semaphore");
    unsetenv("PN_VK_TEST_SEMAPHORE");
    setenv("PN_VK_TEST_NO_NEGOTIATION", "1", 1);
    runScenario(argv[1], argv[2], "frontend creates the device");
    if (failures) {
        std::fprintf(stderr, "%d Vulkan renderer check(s) failed\n", failures);
        return 1;
    }
    std::printf("All Vulkan renderer tests passed\n");
    return 0;
}
