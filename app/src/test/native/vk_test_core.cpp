// A tiny libretro core that renders with Vulkan the way Dolphin does, for testing VkRenderer:
//  - asks for RETRO_HW_CONTEXT_VULKAN and creates its own VkDevice via the negotiation interface
//    (unless PN_VK_TEST_NO_NEGOTIATION is set, then the frontend creates it), refusing unless it
//    gets a surface it can query (Dolphin's swapchain needs one; without it, Dolphin shows nothing);
//  - owns one image per sync index, waits for the index, clears its image to a per-frame colour,
//    submits under the frontend's queue lock and hands the image over with set_image;
//  - with PN_VK_TEST_SEMAPHORE set it also passes a semaphore the frontend must wait on.
// pn_test_expected_color() tells the test which colour the last frame should show.
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <vector>

#include "../../main/cpp/libretro/libretro.h"
#include "../../main/cpp/libretro/libretro_vulkan.h"

namespace {

constexpr unsigned kW = 160, kH = 120;

retro_environment_t env;
retro_video_refresh_t video;
retro_hw_render_callback hw{};
const retro_hw_render_interface_vulkan* vk = nullptr;
bool useSemaphore = false;
uint32_t frame = 0;
uint32_t expected = 0;

struct Fns {
#define F(n) PFN_##n n = nullptr;
    F(vkGetPhysicalDeviceQueueFamilyProperties) F(vkCreateDevice) F(vkGetDeviceQueue) F(vkEnumerateDeviceExtensionProperties)
    F(vkGetPhysicalDeviceMemoryProperties)
    F(vkCreateImage) F(vkDestroyImage) F(vkGetImageMemoryRequirements) F(vkAllocateMemory) F(vkFreeMemory)
    F(vkBindImageMemory) F(vkCreateImageView) F(vkDestroyImageView) F(vkCreateCommandPool) F(vkDestroyCommandPool)
    F(vkAllocateCommandBuffers) F(vkResetCommandBuffer) F(vkBeginCommandBuffer) F(vkEndCommandBuffer)
    F(vkCmdPipelineBarrier) F(vkCmdClearColorImage) F(vkQueueSubmit) F(vkDeviceWaitIdle) F(vkCreateSemaphore)
    F(vkDestroySemaphore) F(vkCreateFence) F(vkDestroyFence) F(vkWaitForFences) F(vkResetFences)
#undef F
} fn;

struct Slot {
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    VkSemaphore done = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE; // our own submissions (the frontend's fence covers its reads)
    VkImageViewCreateInfo viewInfo{};
    bool initialized = false;
};
std::vector<Slot> slots;
VkCommandPool pool = VK_NULL_HANDLE;

template <typename T>
void load(T& out, PFN_vkGetInstanceProcAddr gipa, VkInstance instance, const char* name) {
    out = reinterpret_cast<T>(gipa(instance, name));
}

const VkApplicationInfo* appInfo() {
    static VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO, nullptr, "vk_test_core", 1, "test", 1, VK_API_VERSION_1_0};
    return &app;
}

bool surfaceUsable(VkInstance instance, VkPhysicalDevice gpu, VkSurfaceKHR surface, PFN_vkGetInstanceProcAddr gipa) {
    // Like Dolphin's swapchain code: everything it needs to know about the surface, looked up
    // through the frontend's vkGetInstanceProcAddr.
    if (surface == VK_NULL_HANDLE) return false; // Dolphin asserts this
    auto support = reinterpret_cast<PFN_vkGetPhysicalDeviceSurfaceSupportKHR>(gipa(instance, "vkGetPhysicalDeviceSurfaceSupportKHR"));
    auto caps = reinterpret_cast<PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR>(gipa(instance, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR"));
    auto formats = reinterpret_cast<PFN_vkGetPhysicalDeviceSurfaceFormatsKHR>(gipa(instance, "vkGetPhysicalDeviceSurfaceFormatsKHR"));
    auto modes = reinterpret_cast<PFN_vkGetPhysicalDeviceSurfacePresentModesKHR>(gipa(instance, "vkGetPhysicalDeviceSurfacePresentModesKHR"));
    auto destroy = reinterpret_cast<PFN_vkDestroySurfaceKHR>(gipa(instance, "vkDestroySurfaceKHR"));
    if (!support || !caps || !formats || !modes || !destroy) return false;
    VkBool32 ok = VK_FALSE;
    if (support(gpu, 0, surface, &ok) != VK_SUCCESS || !ok) return false;
    VkSurfaceCapabilitiesKHR c{};
    if (caps(gpu, surface, &c) != VK_SUCCESS || c.minImageCount == 0 || !(c.supportedUsageFlags & VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)) return false;
    uint32_t n = 0;
    if (formats(gpu, surface, &n, nullptr) != VK_SUCCESS || n == 0) return false;
    std::vector<VkSurfaceFormatKHR> f(n);
    if (formats(gpu, surface, &n, f.data()) != VK_SUCCESS) return false;
    uint32_t one = 1;
    VkSurfaceFormatKHR first{};
    if (formats(gpu, surface, &one, &first) != (n > 1 ? VK_INCOMPLETE : VK_SUCCESS)) return false;
    n = 0;
    if (modes(gpu, surface, &n, nullptr) != VK_SUCCESS || n == 0) return false;
    return true;
}

bool createDevice(retro_vulkan_context* ctx, VkInstance instance, VkPhysicalDevice gpu, VkSurfaceKHR surface,
                  PFN_vkGetInstanceProcAddr gipa, const char** exts, unsigned numExts, const char**, unsigned,
                  const VkPhysicalDeviceFeatures*) {
    if (!surfaceUsable(instance, gpu, surface, gipa)) return false;
#define L(n) load(fn.n, gipa, instance, #n);
    L(vkGetPhysicalDeviceQueueFamilyProperties) L(vkCreateDevice) L(vkGetDeviceQueue) L(vkEnumerateDeviceExtensionProperties)
#undef L
    uint32_t count = 0;
    fn.vkGetPhysicalDeviceQueueFamilyProperties(gpu, &count, nullptr);
    std::vector<VkQueueFamilyProperties> families(count);
    fn.vkGetPhysicalDeviceQueueFamilyProperties(gpu, &count, families.data());
    uint32_t family = UINT32_MAX;
    for (uint32_t i = 0; i < count; ++i) if (families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) { family = i; break; }
    if (family == UINT32_MAX) return false;
    const float prio = 1.0f;
    VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    q.queueFamilyIndex = family;
    q.queueCount = 1;
    q.pQueuePriorities = &prio;
    VkDeviceCreateInfo info{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    info.queueCreateInfoCount = 1;
    info.pQueueCreateInfos = &q;
    info.enabledExtensionCount = numExts; // the frontend's (swapchain), like Dolphin adds them
    info.ppEnabledExtensionNames = exts;
    if (fn.vkCreateDevice(gpu, &info, nullptr, &ctx->device) != VK_SUCCESS) return false;
    ctx->gpu = gpu;
    ctx->queue_family_index = family;
    fn.vkGetDeviceQueue(ctx->device, family, 0, &ctx->queue);
    ctx->presentation_queue = ctx->queue;
    ctx->presentation_queue_family_index = family;
    return true;
}

uint32_t memoryType(VkPhysicalDevice gpu, uint32_t bits) {
    VkPhysicalDeviceMemoryProperties mem{};
    fn.vkGetPhysicalDeviceMemoryProperties(gpu, &mem);
    for (uint32_t i = 0; i < mem.memoryTypeCount; ++i)
        if ((bits & (1u << i)) && (mem.memoryTypes[i].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) return i;
    for (uint32_t i = 0; i < mem.memoryTypeCount; ++i) if (bits & (1u << i)) return i;
    return 0;
}

void contextReset() {
    if (!env(RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE, &vk) || !vk) return;
    auto gdpa = vk->get_device_proc_addr;
    auto gipa = vk->get_instance_proc_addr;
#define D(n) fn.n = reinterpret_cast<PFN_##n>(gdpa(vk->device, #n));
    D(vkCreateImage) D(vkDestroyImage) D(vkGetImageMemoryRequirements) D(vkAllocateMemory) D(vkFreeMemory)
    D(vkBindImageMemory) D(vkCreateImageView) D(vkDestroyImageView) D(vkCreateCommandPool) D(vkDestroyCommandPool)
    D(vkAllocateCommandBuffers) D(vkResetCommandBuffer) D(vkBeginCommandBuffer) D(vkEndCommandBuffer)
    D(vkCmdPipelineBarrier) D(vkCmdClearColorImage) D(vkQueueSubmit) D(vkDeviceWaitIdle) D(vkCreateSemaphore)
    D(vkDestroySemaphore) D(vkCreateFence) D(vkDestroyFence) D(vkWaitForFences) D(vkResetFences)
#undef D
    load(fn.vkGetPhysicalDeviceMemoryProperties, gipa, vk->instance, "vkGetPhysicalDeviceMemoryProperties");

    uint32_t mask = vk->get_sync_index_mask(vk->handle), n = 0;
    while (mask) { ++n; mask >>= 1; }
    slots.assign(n, Slot{});
    VkCommandPoolCreateInfo p{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    p.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    p.queueFamilyIndex = vk->queue_index;
    fn.vkCreateCommandPool(vk->device, &p, nullptr, &pool);
    for (auto& s : slots) {
        VkImageCreateInfo ii{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        ii.imageType = VK_IMAGE_TYPE_2D;
        ii.format = VK_FORMAT_R8G8B8A8_UNORM;
        ii.extent = {kW, kH, 1};
        ii.mipLevels = 1;
        ii.arrayLayers = 1;
        ii.samples = VK_SAMPLE_COUNT_1_BIT;
        ii.tiling = VK_IMAGE_TILING_OPTIMAL;
        ii.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        fn.vkCreateImage(vk->device, &ii, nullptr, &s.image);
        VkMemoryRequirements req{};
        fn.vkGetImageMemoryRequirements(vk->device, s.image, &req);
        VkMemoryAllocateInfo a{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        a.allocationSize = req.size;
        a.memoryTypeIndex = memoryType(vk->gpu, req.memoryTypeBits);
        fn.vkAllocateMemory(vk->device, &a, nullptr, &s.memory);
        fn.vkBindImageMemory(vk->device, s.image, s.memory, 0);
        s.viewInfo = {VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        s.viewInfo.image = s.image;
        s.viewInfo.viewType = VK_IMAGE_VIEW_TYPE_2D;
        s.viewInfo.format = ii.format;
        s.viewInfo.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        fn.vkCreateImageView(vk->device, &s.viewInfo, nullptr, &s.view);
        VkCommandBufferAllocateInfo c{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        c.commandPool = pool;
        c.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        c.commandBufferCount = 1;
        fn.vkAllocateCommandBuffers(vk->device, &c, &s.cmd);
        VkSemaphoreCreateInfo si{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        fn.vkCreateSemaphore(vk->device, &si, nullptr, &s.done);
        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        fi.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        fn.vkCreateFence(vk->device, &fi, nullptr, &s.fence);
    }
}

void contextDestroy() {
    if (!vk) return;
    fn.vkDeviceWaitIdle(vk->device);
    for (auto& s : slots) {
        fn.vkDestroyImageView(vk->device, s.view, nullptr);
        fn.vkDestroyImage(vk->device, s.image, nullptr);
        fn.vkFreeMemory(vk->device, s.memory, nullptr);
        fn.vkDestroySemaphore(vk->device, s.done, nullptr);
        fn.vkDestroyFence(vk->device, s.fence, nullptr);
    }
    slots.clear();
    fn.vkDestroyCommandPool(vk->device, pool, nullptr);
    pool = VK_NULL_HANDLE;
    vk = nullptr; // the frontend destroys the device
}

} // namespace

extern "C" {
RETRO_API uint32_t pn_test_expected_color() { return expected; }

RETRO_API unsigned retro_api_version(void) { return RETRO_API_VERSION; }
RETRO_API void retro_set_environment(retro_environment_t cb) { env = cb; }
RETRO_API void retro_set_video_refresh(retro_video_refresh_t cb) { video = cb; }
RETRO_API void retro_set_audio_sample(retro_audio_sample_t) {}
RETRO_API void retro_set_audio_sample_batch(retro_audio_sample_batch_t) {}
RETRO_API void retro_set_input_poll(retro_input_poll_t) {}
RETRO_API void retro_set_input_state(retro_input_state_t) {}
RETRO_API void retro_init(void) {}
RETRO_API void retro_deinit(void) {}
RETRO_API void retro_get_system_info(retro_system_info* info) {
    std::memset(info, 0, sizeof(*info));
    info->library_name = "vk_test_core";
    info->library_version = "1";
    info->valid_extensions = "";
}
RETRO_API void retro_get_system_av_info(retro_system_av_info* info) {
    std::memset(info, 0, sizeof(*info));
    info->geometry = {kW, kH, kW, kH, 4.0f / 3.0f};
    info->timing = {60.0, 48000.0};
}
RETRO_API void retro_set_controller_port_device(unsigned, unsigned) {}
RETRO_API void retro_reset(void) {}
RETRO_API bool retro_load_game(const retro_game_info*) {
    useSemaphore = std::getenv("PN_VK_TEST_SEMAPHORE") != nullptr;
    hw = {};
    hw.context_type = RETRO_HW_CONTEXT_VULKAN;
    hw.version_major = VK_API_VERSION_1_0;
    hw.context_reset = contextReset;
    hw.context_destroy = contextDestroy;
    if (!env(RETRO_ENVIRONMENT_SET_HW_RENDER, &hw)) return false;
    if (!std::getenv("PN_VK_TEST_NO_NEGOTIATION")) {
        static const retro_hw_render_context_negotiation_interface_vulkan iface = {
            RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN, 1, appInfo, createDevice, nullptr, nullptr, nullptr};
        env(RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE, (void*)&iface);
    }
    return true;
}
RETRO_API bool retro_load_game_special(unsigned, const retro_game_info*, size_t) { return false; }
RETRO_API void retro_unload_game(void) {}
RETRO_API unsigned retro_get_region(void) { return RETRO_REGION_NTSC; }
RETRO_API void retro_run(void) {
    if (!vk || slots.empty()) return;
    vk->wait_sync_index(vk->handle); // the frontend is done reading this index's image
    Slot& s = slots[vk->get_sync_index(vk->handle)];
    fn.vkWaitForFences(vk->device, 1, &s.fence, VK_TRUE, UINT64_MAX);
    fn.vkResetFences(vk->device, 1, &s.fence);

    ++frame;
    const uint8_t r = static_cast<uint8_t>(frame * 37), g = 128, b = static_cast<uint8_t>(255 - frame * 11);
    expected = r | (g << 8) | (b << 16) | (255u << 24);

    fn.vkResetCommandBuffer(s.cmd, 0);
    VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    fn.vkBeginCommandBuffer(s.cmd, &begin);
    VkImageMemoryBarrier toDst{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    toDst.srcAccessMask = 0;
    toDst.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    toDst.oldLayout = s.initialized ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED;
    toDst.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    toDst.srcQueueFamilyIndex = toDst.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    toDst.image = s.image;
    toDst.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    fn.vkCmdPipelineBarrier(s.cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0, nullptr, 1, &toDst);
    VkClearColorValue c{};
    c.float32[0] = r / 255.0f;
    c.float32[1] = g / 255.0f;
    c.float32[2] = b / 255.0f;
    c.float32[3] = 1.0f;
    fn.vkCmdClearColorImage(s.cmd, s.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &c, 1, &toDst.subresourceRange);
    VkImageMemoryBarrier toRead = toDst;
    toRead.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    toRead.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    toRead.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    toRead.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    fn.vkCmdPipelineBarrier(s.cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, 0, nullptr, 0, nullptr, 1, &toRead);
    fn.vkEndCommandBuffer(s.cmd);
    s.initialized = true;

    VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &s.cmd;
    if (useSemaphore) {
        submit.signalSemaphoreCount = 1;
        submit.pSignalSemaphores = &s.done;
    }
    vk->lock_queue(vk->handle);
    fn.vkQueueSubmit(vk->queue, 1, &submit, s.fence);
    vk->unlock_queue(vk->handle);

    retro_vulkan_image image{s.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, s.viewInfo};
    vk->set_image(vk->handle, &image, useSemaphore ? 1 : 0, useSemaphore ? &s.done : nullptr, vk->queue_index);
    video(RETRO_HW_FRAME_BUFFER_VALID, kW, kH, 0);
}
RETRO_API size_t retro_serialize_size(void) { return 0; }
RETRO_API bool retro_serialize(void*, size_t) { return false; }
RETRO_API bool retro_unserialize(const void*, size_t) { return false; }
RETRO_API void retro_cheat_reset(void) {}
RETRO_API void retro_cheat_set(unsigned, bool, const char*) {}
RETRO_API void* retro_get_memory_data(unsigned) { return nullptr; }
RETRO_API size_t retro_get_memory_size(unsigned) { return 0; }
}
