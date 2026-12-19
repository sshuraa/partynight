#pragma once
// Routes a core's video to OpenGL ES (GlRenderer) or Vulkan (VkRenderer).
//
// The core picks while it loads: it asks which API we prefer (GET_PREFERRED_HW_RENDER), then asks
// for one (SET_HW_RENDER). We accept Vulkan only when it's preferred and the device has a working
// driver; otherwise the core falls back to GLES. Software cores always go through GL.
//
// An Android window can be connected to EGL or to Vulkan, never both, so a window that arrives
// before the core has chosen is held here and handed to the right renderer afterwards.
// Emulation thread only.

#include <android/native_window.h>

#include <string>

#include "../core/core_host.h"
#include "gl_renderer.h"
#include "vk_renderer.h"

namespace pn {

class VideoOutput : public VideoSink {
public:
    enum class Backend : int { None = 0, OpenGl = 1, Vulkan = 2 }; // stats index 6, matches VideoBackend.kt

    ~VideoOutput() override;

    bool init(std::string* error) { return gl_.init(error); }
    void destroy();

    /** Offer Vulkan to cores that support it. Set before the core loads. */
    void setPreferVulkan(bool prefer) { preferVulkan_ = prefer; }
    bool prefersVulkan() const { return preferVulkan_; }

    /** After retro_load_game: settles the backend and starts hardware rendering if the core uses it. */
    bool begin(CoreHost& host, std::string* error);
    void end(CoreHost& host);

    /** Takes ownership of one window reference (null = detach). */
    void setWindow(ANativeWindow* window);
    bool hasWindow() const;
    bool present();

    Backend backend() const { return backend_; }
    bool hardware() const { return hardware_; }
    std::string describe() const;
    unsigned frameWidth() const { return vulkan() ? vk_.frameWidth() : gl_.frameWidth(); }
    unsigned frameHeight() const { return vulkan() ? vk_.frameHeight() : gl_.frameHeight(); }

    // VideoSink
    bool acceptHwRender(const retro_hw_render_callback& request) override;
    uintptr_t currentFramebuffer() override { return vulkan() ? 0 : gl_.currentFramebuffer(); }
    retro_proc_address_t procAddress(const char* sym) override { return vulkan() ? nullptr : gl_.procAddress(sym); }
    void onVideoFrame(const void* data, unsigned width, unsigned height, size_t pitch) override;
    void onGeometryChanged(const retro_game_geometry& geometry) override;
    bool setContextNegotiation(const retro_hw_render_context_negotiation_interface* iface) override;
    const retro_hw_render_interface* hwRenderInterface() override;

private:
    bool vulkan() const { return backend_ == Backend::Vulkan; }

    GlRenderer gl_;
    VkRenderer vk_;
    bool preferVulkan_ = false;
    Backend backend_ = Backend::None; // None until the core has chosen
    bool hardware_ = false;
    bool settled_ = false;            // windows go straight to the renderer from now on
    ANativeWindow* pendingWindow_ = nullptr;
    bool vulkanRequested_ = false;    // the core asked for Vulkan at some point
    std::string vulkanRefusal_;       // why we said no (shown in the overlay)
};

} // namespace pn
