#include "video_output.h"

#include "../core/log.h"

namespace pn {

VideoOutput::~VideoOutput() {
    if (pendingWindow_) ANativeWindow_release(pendingWindow_);
}

void VideoOutput::destroy() {
    if (pendingWindow_) ANativeWindow_release(pendingWindow_);
    pendingWindow_ = nullptr;
    vk_.setWindow(nullptr);
    gl_.destroy();
}

bool VideoOutput::acceptHwRender(const retro_hw_render_callback& request) {
    if (request.context_type == RETRO_HW_CONTEXT_VULKAN) {
        vulkanRequested_ = true;
        if (!preferVulkan_ || !vk_.acceptHwRender(request)) {
            vulkanRefusal_ = !preferVulkan_ ? "OpenGL ES chosen in settings"
                             : vk_.unavailableReason().empty() ? "refused" : vk_.unavailableReason();
            PN_LOGI("Refusing Vulkan (%s); the core will fall back to OpenGL ES", vulkanRefusal_.c_str());
            return false;
        }
        backend_ = Backend::Vulkan;
        hardware_ = true;
        return true;
    }
    if (!gl_.acceptHwRender(request)) return false;
    backend_ = Backend::OpenGl;
    hardware_ = true;
    return true;
}

bool VideoOutput::setContextNegotiation(const retro_hw_render_context_negotiation_interface* iface) {
    return vk_.setContextNegotiation(iface);
}

const retro_hw_render_interface* VideoOutput::hwRenderInterface() {
    return vulkan() ? vk_.hwRenderInterface() : nullptr;
}

bool VideoOutput::begin(CoreHost& host, std::string* error) {
    if (backend_ == Backend::None) backend_ = Backend::OpenGl; // software core
    if (!vulkan()) gl_.setPixelFormat(host.pixelFormat());
    bool ok = true;
    if (hardware_) ok = vulkan() ? vk_.beginHw(host, error) : gl_.beginHw(host, error);
    if (!ok && vulkan()) *error += " (try OpenGL ES in Emulator settings)";
    if (ok) PN_LOGI("Video: %s", describe().c_str());
    settled_ = true;
    if (pendingWindow_) {
        ANativeWindow* window = pendingWindow_;
        pendingWindow_ = nullptr;
        setWindow(window);
    }
    return ok;
}

void VideoOutput::end(CoreHost& host) {
    if (!hardware_) return;
    if (vulkan()) vk_.endHw(host);
    else gl_.endHw(host);
}

void VideoOutput::setWindow(ANativeWindow* window) {
    if (!settled_) {
        if (pendingWindow_) ANativeWindow_release(pendingWindow_);
        pendingWindow_ = window;
        return;
    }
    if (vulkan()) vk_.setWindow(window);
    else gl_.setWindow(window);
}

bool VideoOutput::hasWindow() const {
    if (!settled_) return pendingWindow_ != nullptr;
    return vulkan() ? vk_.hasWindow() : gl_.hasWindow();
}

bool VideoOutput::present() { return vulkan() ? vk_.present() : gl_.present(); }

void VideoOutput::onVideoFrame(const void* data, unsigned width, unsigned height, size_t pitch) {
    if (vulkan()) vk_.onVideoFrame(data, width, height);
    else gl_.onVideoFrame(data, width, height, pitch);
}

void VideoOutput::onGeometryChanged(const retro_game_geometry& geometry) {
    // Both: a core reports geometry before it has picked a renderer.
    gl_.onGeometryChanged(geometry);
    vk_.onGeometryChanged(geometry);
}

std::string VideoOutput::describe() const {
    switch (backend_) {
        case Backend::Vulkan: return "Vulkan" + (vk_.deviceName().empty() ? "" : " (" + vk_.deviceName() + ")");
        case Backend::OpenGl: {
            if (!hardware_) return "Software";
            if (!preferVulkan_) return vulkanRequested_ ? "OpenGL ES (chosen in settings)" : "OpenGL ES";
            // Vulkan was wanted: say why it isn't in use, so a photo of the overlay tells us.
            const std::string why = !vulkanRefusal_.empty() ? vulkanRefusal_
                                    : vulkanRequested_      ? "refused"
                                                            : "core didn't ask for it";
            return "OpenGL ES (no Vulkan: " + why + ")";
        }
        default: return "";
    }
}

} // namespace pn
