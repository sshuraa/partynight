#pragma once
// Vulkan video output for cores that render with Vulkan (Dolphin).
//
// Follows libretro's Vulkan contract (libretro_vulkan.h):
//  - We create the VkInstance; the core creates its VkDevice on it through its negotiation interface
//    (Dolphin needs that to pick its own extensions), or we create a plain one if it has none.
//  - Each frame the core waits for a "sync index" to be free (wait_sync_index), renders into its own
//    image for that index, hands it over with set_image and calls video_refresh with
//    RETRO_HW_FRAME_BUFFER_VALID. present() then copies that image onto the window's swapchain and
//    arms the index's fence, so the core can't overwrite the image before we've read it.
//  - Queue access is shared with the core, guarded by lock_queue/unlock_queue.
//
// Everything runs on the emulation thread, like the GL renderer. Vulkan is loaded at runtime
// (dlopen), so the app still starts on devices without it; acceptHwRender() then refuses and the
// core falls back to OpenGL ES. Off Android (desktop tests) there is no window: an offscreen target
// stands in for the swapchain so tests can read the picture back.

#ifndef VK_NO_PROTOTYPES
#define VK_NO_PROTOTYPES
#endif
#ifdef __ANDROID__
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include <android/native_window.h>
#else
struct ANativeWindow; // no windows off Android (desktop tests)
#endif
#include <vulkan/vulkan.h>

#include <mutex>
#include <string>
#include <vector>

#include "../core/core_host.h"
#include "../libretro/libretro_vulkan.h"

namespace pn {

using NativeWindow = ANativeWindow;

class VkRenderer {
public:
    VkRenderer() = default;
    ~VkRenderer();
    VkRenderer(const VkRenderer&) = delete;
    VkRenderer& operator=(const VkRenderer&) = delete;

    /** Vulkan is installed and has at least one GPU we can present with. Cheap after the first call. */
    bool available();
    /** Why available() said no (empty when it said yes or hasn't run). */
    const std::string& unavailableReason() const { return unavailableReason_; }
    /** Turns on the Khronos validation layer (desktop tests); call before beginHw. */
    void enableValidation(bool on) { validation_ = on; }
    /** Validation messages of severity "error" seen so far (tests assert zero). */
    int validationErrors() const { return validationErrors_; }

    bool acceptHwRender(const retro_hw_render_callback& request);
    bool setContextNegotiation(const retro_hw_render_context_negotiation_interface* iface);
    const retro_hw_render_interface* hwRenderInterface() { return device_ ? reinterpret_cast<const retro_hw_render_interface*>(&iface_) : nullptr; }

    /** After retro_load_game: create instance and device, then tell the core its context is ready. */
    bool beginHw(CoreHost& host, std::string* error);
    /** Core frees its Vulkan objects first (context_destroy), then we tear everything down. */
    void endHw(CoreHost& host);

    /** Takes ownership of one reference (Android). Null detaches. Emulation thread only. */
    void setWindow(NativeWindow* window);
    bool hasWindow() const { return window_ != nullptr || offscreenImage_ != VK_NULL_HANDLE; }

    void onVideoFrame(const void* data, unsigned width, unsigned height);
    void onGeometryChanged(const retro_game_geometry& geometry);
    /** Copies the latest frame to the window. Returns true if a frame was shown. */
    bool present();

    unsigned frameWidth() const { return frameW_; }
    unsigned frameHeight() const { return frameH_; }
    std::string deviceName() const { return deviceName_; }

    // ---- tests (desktop) ----
    /** Stand-in for a swapchain: one RGBA8 image of this size that present() draws into. */
    bool setOffscreenTarget(unsigned width, unsigned height);
    /** Reads one RGBA8 pixel of the offscreen target (waits for the GPU). */
    bool readOffscreenPixel(unsigned x, unsigned y, uint32_t* rgba);

    static constexpr uint32_t kSyncCount = 2;

private:
    struct Target {
        VkImage image = VK_NULL_HANDLE;
        VkFormat format = VK_FORMAT_UNDEFINED;
        VkExtent2D extent{};
        VkImageLayout finalLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        VkSemaphore renderDone = VK_NULL_HANDLE; // swapchain only
    };

    bool loadLoader();
    bool createInstance(std::string* error);
    bool pickGpu(std::string* error);
    bool createDevice(std::string* error);
    bool createFrameObjects(std::string* error);
    void destroyAll();
    bool createSurfaceAndSwapchain();
    bool createSwapchain();
    void destroySwapchain();
    void destroySurface();
    void destroyOffscreen();
    void recordCopy(VkCommandBuffer cmd, const Target& target);
    uint32_t findMemoryType(uint32_t bits, VkMemoryPropertyFlags props) const;

    // libretro_vulkan.h callbacks (handle = this)
    // A stand-in surface for the core (see vk_renderer.cpp, "Core surface").
    static PFN_vkVoidFunction VKAPI_CALL coreGetInstanceProcAddr(VkInstance instance, const char* name);
    static VkSurfaceKHR coreSurface();

    static void cbSetImage(void* h, const retro_vulkan_image* image, uint32_t n, const VkSemaphore* sems, uint32_t family);
    static uint32_t cbGetSyncIndex(void* h);
    static uint32_t cbGetSyncIndexMask(void* h);
    static void cbSetCommandBuffers(void* h, uint32_t n, const VkCommandBuffer* cmds);
    static void cbWaitSyncIndex(void* h);
    static void cbLockQueue(void* h);
    static void cbUnlockQueue(void* h);
    static void cbSetSignalSemaphore(void* h, VkSemaphore semaphore);
    static VKAPI_ATTR VkBool32 VKAPI_CALL onDebugMessage(VkDebugUtilsMessageSeverityFlagBitsEXT severity,
                                                         VkDebugUtilsMessageTypeFlagsEXT type,
                                                         const VkDebugUtilsMessengerCallbackDataEXT* data, void* user);

    // loader + entry points
    void* library_ = nullptr;
    int availability_ = -1; // -1 unknown, 0 no, 1 yes
    std::string unavailableReason_;
    PFN_vkGetInstanceProcAddr getInstanceProcAddr_ = nullptr;
    PFN_vkGetDeviceProcAddr getDeviceProcAddr_ = nullptr;
#define PN_VK_FN(name) PFN_##name name##_ = nullptr;
#include "vk_functions.inc"
#undef PN_VK_FN

    bool validation_ = false;
    int validationErrors_ = 0;
    VkDebugUtilsMessengerEXT messenger_ = VK_NULL_HANDLE;

    const retro_hw_render_context_negotiation_interface_vulkan* negotiation_ = nullptr;
    VkInstance instance_ = VK_NULL_HANDLE;
    VkPhysicalDevice gpu_ = VK_NULL_HANDLE;
    VkDevice device_ = VK_NULL_HANDLE;
    VkQueue queue_ = VK_NULL_HANDLE;
    uint32_t queueFamily_ = 0;
    std::string deviceName_;
    retro_hw_render_interface_vulkan iface_{};
    std::mutex queueMutex_;

    // per sync index
    VkCommandPool pool_ = VK_NULL_HANDLE;
    VkCommandBuffer cmds_[kSyncCount]{};
    VkFence fences_[kSyncCount]{};
    VkSemaphore acquired_[kSyncCount]{};
    uint32_t syncIndex_ = 0;

    // what the core handed over for the current frame
    retro_vulkan_image image_{};
    bool haveImage_ = false;
    uint32_t imageFamily_ = VK_QUEUE_FAMILY_IGNORED;
    std::vector<VkSemaphore> waitSemaphores_;
    std::vector<VkCommandBuffer> coreCommands_;
    VkSemaphore signalSemaphore_ = VK_NULL_HANDLE;
    unsigned frameW_ = 0, frameH_ = 0;
    float aspect_ = 4.0f / 3.0f;
    bool newFrame_ = false;

    // presentation
    NativeWindow* window_ = nullptr;
    VkSurfaceKHR surface_ = VK_NULL_HANDLE;
    VkSwapchainKHR swapchain_ = VK_NULL_HANDLE;
    std::vector<Target> swapTargets_;
    bool swapchainBroken_ = false;

    // offscreen target (tests)
    Target offscreen_;
    VkImage offscreenImage_ = VK_NULL_HANDLE;
    VkDeviceMemory offscreenMemory_ = VK_NULL_HANDLE;
};

} // namespace pn
