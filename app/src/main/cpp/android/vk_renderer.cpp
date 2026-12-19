#include "vk_renderer.h"

#include <dlfcn.h>

#include <algorithm>
#include <cstring>

#include "../core/log.h"

namespace pn {

namespace {

constexpr VkImageSubresourceRange kColorRange{VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

bool hasExtension(const std::vector<VkExtensionProperties>& list, const char* name) {
    return std::any_of(list.begin(), list.end(), [&](const VkExtensionProperties& e) { return std::strcmp(e.extensionName, name) == 0; });
}

VkImageMemoryBarrier barrier(VkImage image, VkImageLayout from, VkImageLayout to, VkAccessFlags srcAccess, VkAccessFlags dstAccess) {
    VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    b.srcAccessMask = srcAccess;
    b.dstAccessMask = dstAccess;
    b.oldLayout = from;
    b.newLayout = to;
    b.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = image;
    b.subresourceRange = kColorRange;
    return b;
}

} // namespace

// ------------------------------------------------------------------------------ core surface
//
// Cores built on a desktop renderer (Dolphin) want a VkSurfaceKHR when they create their device:
// their swapchain code asks it for capabilities, formats and present modes, although under libretro
// that "swapchain" is fake (images the core hands to us with set_image) and is never presented.
// Dolphin passes our null handle straight to the driver, its swapchain then fails, and no frame
// arrives (black screen, emulation still running).
//
// The window can come and go during a session while the core's surface must stay valid, so the
// core gets a stand-in handle instead of the window's surface. Every instance function the core
// uses is looked up through the vkGetInstanceProcAddr we pass it, so we answer its surface queries
// for that handle ourselves and forward everything else. Our real swapchain uses the real window.

namespace {

char gCoreSurfaceTag;
PFN_vkGetInstanceProcAddr gRealGetInstanceProcAddr = nullptr;
VkInstance gShimInstance = VK_NULL_HANDLE;
uint32_t gMaxImageDimension = 4096;

template <typename T>
T real(const char* name) {
    return reinterpret_cast<T>(gRealGetInstanceProcAddr(gShimInstance, name));
}

template <typename T>
VkResult fillList(const T* values, uint32_t available, uint32_t* count, T* out) {
    if (!out) {
        *count = available;
        return VK_SUCCESS;
    }
    const uint32_t n = std::min(*count, available);
    for (uint32_t i = 0; i < n; ++i) out[i] = values[i];
    *count = n;
    return n < available ? VK_INCOMPLETE : VK_SUCCESS;
}

const VkSurfaceFormatKHR kCoreFormats[] = {
    {VK_FORMAT_R8G8B8A8_UNORM, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR},
    {VK_FORMAT_B8G8R8A8_UNORM, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR},
};
const VkPresentModeKHR kCoreModes[] = {VK_PRESENT_MODE_FIFO_KHR, VK_PRESENT_MODE_MAILBOX_KHR, VK_PRESENT_MODE_IMMEDIATE_KHR};

void coreCapabilities(VkSurfaceCapabilitiesKHR* caps) {
    *caps = {};
    caps->minImageCount = 2;
    caps->maxImageCount = 0; // no limit
    caps->currentExtent = {0xFFFFFFFFu, 0xFFFFFFFFu}; // the swapchain decides (Dolphin sets its own size)
    caps->minImageExtent = {1, 1};
    caps->maxImageExtent = {gMaxImageDimension, gMaxImageDimension};
    caps->maxImageArrayLayers = 1;
    caps->supportedTransforms = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    caps->currentTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    caps->supportedCompositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    caps->supportedUsageFlags = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                                VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
}

bool isCoreSurface(VkSurfaceKHR surface) { return surface == (VkSurfaceKHR)(uintptr_t)&gCoreSurfaceTag; }

VKAPI_ATTR VkResult VKAPI_CALL shimSurfaceSupport(VkPhysicalDevice gpu, uint32_t family, VkSurfaceKHR surface, VkBool32* supported) {
    if (!isCoreSurface(surface)) return real<PFN_vkGetPhysicalDeviceSurfaceSupportKHR>("vkGetPhysicalDeviceSurfaceSupportKHR")(gpu, family, surface, supported);
    *supported = VK_TRUE;
    return VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL shimSurfaceCapabilities(VkPhysicalDevice gpu, VkSurfaceKHR surface, VkSurfaceCapabilitiesKHR* caps) {
    if (!isCoreSurface(surface)) return real<PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR>("vkGetPhysicalDeviceSurfaceCapabilitiesKHR")(gpu, surface, caps);
    coreCapabilities(caps);
    return VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL shimSurfaceCapabilities2(VkPhysicalDevice gpu, const VkPhysicalDeviceSurfaceInfo2KHR* info, VkSurfaceCapabilities2KHR* caps) {
    if (!info || !isCoreSurface(info->surface))
        return real<PFN_vkGetPhysicalDeviceSurfaceCapabilities2KHR>("vkGetPhysicalDeviceSurfaceCapabilities2KHR")(gpu, info, caps);
    coreCapabilities(&caps->surfaceCapabilities);
    return VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL shimSurfaceFormats(VkPhysicalDevice gpu, VkSurfaceKHR surface, uint32_t* count, VkSurfaceFormatKHR* formats) {
    if (!isCoreSurface(surface)) return real<PFN_vkGetPhysicalDeviceSurfaceFormatsKHR>("vkGetPhysicalDeviceSurfaceFormatsKHR")(gpu, surface, count, formats);
    return fillList(kCoreFormats, 2, count, formats);
}

VKAPI_ATTR VkResult VKAPI_CALL shimSurfaceFormats2(VkPhysicalDevice gpu, const VkPhysicalDeviceSurfaceInfo2KHR* info, uint32_t* count, VkSurfaceFormat2KHR* formats) {
    if (!info || !isCoreSurface(info->surface))
        return real<PFN_vkGetPhysicalDeviceSurfaceFormats2KHR>("vkGetPhysicalDeviceSurfaceFormats2KHR")(gpu, info, count, formats);
    if (!formats) {
        *count = 2;
        return VK_SUCCESS;
    }
    const uint32_t n = std::min(*count, 2u);
    for (uint32_t i = 0; i < n; ++i) formats[i].surfaceFormat = kCoreFormats[i];
    *count = n;
    return n < 2 ? VK_INCOMPLETE : VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL shimPresentModes(VkPhysicalDevice gpu, VkSurfaceKHR surface, uint32_t* count, VkPresentModeKHR* modes) {
    if (!isCoreSurface(surface)) return real<PFN_vkGetPhysicalDeviceSurfacePresentModesKHR>("vkGetPhysicalDeviceSurfacePresentModesKHR")(gpu, surface, count, modes);
    return fillList(kCoreModes, 3, count, modes);
}

VKAPI_ATTR void VKAPI_CALL shimDestroySurface(VkInstance instance, VkSurfaceKHR surface, const VkAllocationCallbacks* allocator) {
    if (isCoreSurface(surface) || surface == VK_NULL_HANDLE) return;
    real<PFN_vkDestroySurfaceKHR>("vkDestroySurfaceKHR")(instance, surface, allocator);
}

} // namespace

VkSurfaceKHR VkRenderer::coreSurface() { return (VkSurfaceKHR)(uintptr_t)&gCoreSurfaceTag; }

PFN_vkVoidFunction VKAPI_CALL VkRenderer::coreGetInstanceProcAddr(VkInstance instance, const char* name) {
    if (!gRealGetInstanceProcAddr) return nullptr;
    struct Entry {
        const char* name;
        PFN_vkVoidFunction fn;
    };
    static const Entry kShims[] = {
        {"vkGetPhysicalDeviceSurfaceSupportKHR", reinterpret_cast<PFN_vkVoidFunction>(&shimSurfaceSupport)},
        {"vkGetPhysicalDeviceSurfaceCapabilitiesKHR", reinterpret_cast<PFN_vkVoidFunction>(&shimSurfaceCapabilities)},
        {"vkGetPhysicalDeviceSurfaceCapabilities2KHR", reinterpret_cast<PFN_vkVoidFunction>(&shimSurfaceCapabilities2)},
        {"vkGetPhysicalDeviceSurfaceFormatsKHR", reinterpret_cast<PFN_vkVoidFunction>(&shimSurfaceFormats)},
        {"vkGetPhysicalDeviceSurfaceFormats2KHR", reinterpret_cast<PFN_vkVoidFunction>(&shimSurfaceFormats2)},
        {"vkGetPhysicalDeviceSurfacePresentModesKHR", reinterpret_cast<PFN_vkVoidFunction>(&shimPresentModes)},
        {"vkDestroySurfaceKHR", reinterpret_cast<PFN_vkVoidFunction>(&shimDestroySurface)},
    };
    PFN_vkVoidFunction realFn = gRealGetInstanceProcAddr(instance, name);
    if (!name) return realFn;
    if (std::strcmp(name, "vkGetInstanceProcAddr") == 0) return reinterpret_cast<PFN_vkVoidFunction>(&coreGetInstanceProcAddr);
    for (const Entry& e : kShims) {
        // Only stand in where the real function exists (the extension is enabled on our instance).
        if (std::strcmp(name, e.name) == 0) return realFn ? e.fn : nullptr;
    }
    return realFn;
}

VkRenderer::~VkRenderer() {
    destroyAll();
#ifdef __ANDROID__
    if (window_) ANativeWindow_release(window_);
#endif
    window_ = nullptr;
    if (library_) dlclose(library_);
}

// ---------------------------------------------------------------------------------- setup

bool VkRenderer::loadLoader() {
    if (getInstanceProcAddr_) return true;
#ifdef __ANDROID__
    library_ = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
#else
    library_ = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
#endif
    if (!library_) return false;
    getInstanceProcAddr_ = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(library_, "vkGetInstanceProcAddr"));
    return getInstanceProcAddr_ != nullptr;
}

bool VkRenderer::available() {
    if (availability_ >= 0) return availability_ == 1;
    availability_ = 0;
    auto fail = [this](std::string reason) {
        unavailableReason_ = std::move(reason);
        PN_LOGW("Vulkan unavailable: %s", unavailableReason_.c_str());
        return false;
    };
    if (!loadLoader()) {
        const char* err = dlerror();
        return fail(std::string("no Vulkan library") + (err ? std::string(" (") + err + ")" : ""));
    }
    auto createInstance = reinterpret_cast<PFN_vkCreateInstance>(getInstanceProcAddr_(nullptr, "vkCreateInstance"));
    if (!createInstance) return fail("Vulkan library has no vkCreateInstance");
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "Party Night";
    app.apiVersion = VK_API_VERSION_1_0;
    VkInstanceCreateInfo info{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    info.pApplicationInfo = &app;
    VkInstance probe = VK_NULL_HANDLE;
    const VkResult r = createInstance(&info, nullptr, &probe);
    if (r != VK_SUCCESS) return fail("vkCreateInstance failed (" + std::to_string(r) + ")");
    auto enumerate = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(getInstanceProcAddr_(probe, "vkEnumeratePhysicalDevices"));
    auto destroy = reinterpret_cast<PFN_vkDestroyInstance>(getInstanceProcAddr_(probe, "vkDestroyInstance"));
    uint32_t count = 0;
    const VkResult e = enumerate ? enumerate(probe, &count, nullptr) : VK_ERROR_INITIALIZATION_FAILED;
    if (destroy) destroy(probe, nullptr);
    if (e != VK_SUCCESS || count == 0) return fail("no Vulkan GPU (" + std::to_string(e) + ", " + std::to_string(count) + ")");
    availability_ = 1;
    return true;
}

bool VkRenderer::acceptHwRender(const retro_hw_render_callback& request) {
    return request.context_type == RETRO_HW_CONTEXT_VULKAN && available();
}

bool VkRenderer::setContextNegotiation(const retro_hw_render_context_negotiation_interface* iface) {
    if (!iface || iface->interface_type != RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN) return false;
    negotiation_ = reinterpret_cast<const retro_hw_render_context_negotiation_interface_vulkan*>(iface);
    return true;
}

bool VkRenderer::createInstance(std::string* error) {
    auto enumerateExtensions = reinterpret_cast<PFN_vkEnumerateInstanceExtensionProperties>(
        getInstanceProcAddr_(nullptr, "vkEnumerateInstanceExtensionProperties"));
    auto enumerateLayers = reinterpret_cast<PFN_vkEnumerateInstanceLayerProperties>(
        getInstanceProcAddr_(nullptr, "vkEnumerateInstanceLayerProperties"));
    auto enumerateVersion = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
        getInstanceProcAddr_(nullptr, "vkEnumerateInstanceVersion"));
    auto create = reinterpret_cast<PFN_vkCreateInstance>(getInstanceProcAddr_(nullptr, "vkCreateInstance"));

    uint32_t count = 0;
    enumerateExtensions(nullptr, &count, nullptr);
    std::vector<VkExtensionProperties> available(count);
    enumerateExtensions(nullptr, &count, available.data());

    std::vector<const char*> extensions;
    auto want = [&](const char* name) {
        if (hasExtension(available, name)) extensions.push_back(name);
    };
    want(VK_KHR_SURFACE_EXTENSION_NAME);
#ifdef __ANDROID__
    want(VK_KHR_ANDROID_SURFACE_EXTENSION_NAME);
#endif
    want(VK_KHR_GET_PHYSICAL_DEVICE_PROPERTIES_2_EXTENSION_NAME);
    std::vector<const char*> layers;
    if (validation_) {
        want(VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
        uint32_t layerCount = 0;
        enumerateLayers(&layerCount, nullptr);
        std::vector<VkLayerProperties> availableLayers(layerCount);
        enumerateLayers(&layerCount, availableLayers.data());
        for (const auto& l : availableLayers) {
            if (std::strcmp(l.layerName, "VK_LAYER_KHRONOS_validation") == 0) layers.push_back("VK_LAYER_KHRONOS_validation");
        }
    }

    uint32_t instanceVersion = VK_API_VERSION_1_0;
    if (enumerateVersion) enumerateVersion(&instanceVersion);
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "Party Night";
    app.pEngineName = "libretro";
    if (negotiation_ && negotiation_->get_application_info) {
        if (const VkApplicationInfo* coreApp = negotiation_->get_application_info()) app = *coreApp;
    }
    // Like standalone Dolphin: up to 1.2 when the system has it (cores asking for 1.0 run fine on it).
    const uint32_t wanted = std::max(app.apiVersion, static_cast<uint32_t>(VK_API_VERSION_1_2));
    app.apiVersion = std::max(static_cast<uint32_t>(VK_API_VERSION_1_0), std::min(wanted, instanceVersion));

    VkInstanceCreateInfo info{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    info.pApplicationInfo = &app;
    info.enabledExtensionCount = static_cast<uint32_t>(extensions.size());
    info.ppEnabledExtensionNames = extensions.data();
    info.enabledLayerCount = static_cast<uint32_t>(layers.size());
    info.ppEnabledLayerNames = layers.data();
    if (create(&info, nullptr, &instance_) != VK_SUCCESS) {
        *error = "Couldn't create a Vulkan instance";
        return false;
    }

#define PN_VK_FN(name) name##_ = reinterpret_cast<PFN_##name>(getInstanceProcAddr_(instance_, #name));
#include "vk_functions.inc"
#undef PN_VK_FN
    getDeviceProcAddr_ = reinterpret_cast<PFN_vkGetDeviceProcAddr>(getInstanceProcAddr_(instance_, "vkGetDeviceProcAddr"));

    if (validation_ && vkCreateDebugUtilsMessengerEXT_) {
        VkDebugUtilsMessengerCreateInfoEXT m{VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT};
        m.messageSeverity = VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT;
        m.messageType = VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT |
                        VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT;
        m.pfnUserCallback = &VkRenderer::onDebugMessage;
        m.pUserData = this;
        vkCreateDebugUtilsMessengerEXT_(instance_, &m, nullptr, &messenger_);
    }
    return true;
}

bool VkRenderer::pickGpu(std::string* error) {
    uint32_t count = 0;
    vkEnumeratePhysicalDevices_(instance_, &count, nullptr);
    std::vector<VkPhysicalDevice> gpus(count);
    vkEnumeratePhysicalDevices_(instance_, &count, gpus.data());
    for (VkPhysicalDevice gpu : gpus) {
        uint32_t familyCount = 0;
        vkGetPhysicalDeviceQueueFamilyProperties_(gpu, &familyCount, nullptr);
        std::vector<VkQueueFamilyProperties> families(familyCount);
        vkGetPhysicalDeviceQueueFamilyProperties_(gpu, &familyCount, families.data());
        for (uint32_t i = 0; i < familyCount; ++i) {
            if (families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) {
                gpu_ = gpu;
                queueFamily_ = i;
                return true;
            }
        }
    }
    *error = "No Vulkan GPU with a graphics queue";
    return false;
}

bool VkRenderer::createDevice(std::string* error) {
    uint32_t extCount = 0;
    vkEnumerateDeviceExtensionProperties_(gpu_, nullptr, &extCount, nullptr);
    std::vector<VkExtensionProperties> deviceExtensions(extCount);
    vkEnumerateDeviceExtensionProperties_(gpu_, nullptr, &extCount, deviceExtensions.data());
    const bool swapchain = hasExtension(deviceExtensions, VK_KHR_SWAPCHAIN_EXTENSION_NAME);
    const char* required[] = {VK_KHR_SWAPCHAIN_EXTENSION_NAME};

    if (negotiation_ && negotiation_->create_device) {
        // The core builds its device (with whatever it needs) and adds our swapchain extension.
        retro_vulkan_context context{};
        VkPhysicalDeviceFeatures features{};
        gRealGetInstanceProcAddr = getInstanceProcAddr_;
        gShimInstance = instance_;
        VkPhysicalDeviceProperties limits{};
        vkGetPhysicalDeviceProperties_(gpu_, &limits);
        gMaxImageDimension = std::max(1024u, limits.limits.maxImageDimension2D);
        if (!negotiation_->create_device(&context, instance_, gpu_, coreSurface(), &VkRenderer::coreGetInstanceProcAddr, required,
                                         swapchain ? 1u : 0u, nullptr, 0, &features)) {
            *error = "The core couldn't create its Vulkan device";
            return false;
        }
        gpu_ = context.gpu;
        device_ = context.device;
        queue_ = context.queue;
        queueFamily_ = context.queue_family_index;
    } else {
        const float priority = 1.0f;
        VkDeviceQueueCreateInfo queue{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        queue.queueFamilyIndex = queueFamily_;
        queue.queueCount = 1;
        queue.pQueuePriorities = &priority;
        VkDeviceCreateInfo info{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        info.queueCreateInfoCount = 1;
        info.pQueueCreateInfos = &queue;
        info.enabledExtensionCount = swapchain ? 1u : 0u;
        info.ppEnabledExtensionNames = required;
        if (vkCreateDevice_(gpu_, &info, nullptr, &device_) != VK_SUCCESS) {
            *error = "Couldn't create a Vulkan device";
            return false;
        }
        vkGetDeviceQueue_(device_, queueFamily_, 0, &queue_);
    }

    VkPhysicalDeviceProperties props{};
    vkGetPhysicalDeviceProperties_(gpu_, &props);
    deviceName_ = props.deviceName;
    PN_LOGI("Vulkan: %s (API %u.%u.%u, driver 0x%x)", props.deviceName, VK_API_VERSION_MAJOR(props.apiVersion),
            VK_API_VERSION_MINOR(props.apiVersion), VK_API_VERSION_PATCH(props.apiVersion), props.driverVersion);
    return true;
}

bool VkRenderer::createFrameObjects(std::string* error) {
    VkCommandPoolCreateInfo pool{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    pool.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    pool.queueFamilyIndex = queueFamily_;
    if (vkCreateCommandPool_(device_, &pool, nullptr, &pool_) != VK_SUCCESS) {
        *error = "Couldn't create a Vulkan command pool";
        return false;
    }
    VkCommandBufferAllocateInfo alloc{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    alloc.commandPool = pool_;
    alloc.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    alloc.commandBufferCount = kSyncCount;
    vkAllocateCommandBuffers_(device_, &alloc, cmds_);
    VkFenceCreateInfo fence{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    fence.flags = VK_FENCE_CREATE_SIGNALED_BIT; // every index starts free
    VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    for (uint32_t i = 0; i < kSyncCount; ++i) {
        vkCreateFence_(device_, &fence, nullptr, &fences_[i]);
        vkCreateSemaphore_(device_, &sem, nullptr, &acquired_[i]);
    }

    iface_ = {};
    iface_.interface_type = RETRO_HW_RENDER_INTERFACE_VULKAN;
    iface_.interface_version = RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION;
    iface_.handle = this;
    iface_.instance = instance_;
    iface_.gpu = gpu_;
    iface_.device = device_;
    iface_.get_device_proc_addr = getDeviceProcAddr_;
    iface_.get_instance_proc_addr = gRealGetInstanceProcAddr ? &VkRenderer::coreGetInstanceProcAddr : getInstanceProcAddr_;
    iface_.queue = queue_;
    iface_.queue_index = queueFamily_;
    iface_.set_image = &VkRenderer::cbSetImage;
    iface_.get_sync_index = &VkRenderer::cbGetSyncIndex;
    iface_.get_sync_index_mask = &VkRenderer::cbGetSyncIndexMask;
    iface_.set_command_buffers = &VkRenderer::cbSetCommandBuffers;
    iface_.wait_sync_index = &VkRenderer::cbWaitSyncIndex;
    iface_.lock_queue = &VkRenderer::cbLockQueue;
    iface_.unlock_queue = &VkRenderer::cbUnlockQueue;
    iface_.set_signal_semaphore = &VkRenderer::cbSetSignalSemaphore;
    return true;
}

bool VkRenderer::beginHw(CoreHost& host, std::string* error) {
    if (!loadLoader()) {
        *error = "Vulkan isn't available on this device";
        return false;
    }
    if (!createInstance(error) || !pickGpu(error) || !createDevice(error) || !createFrameObjects(error)) {
        destroyAll();
        return false;
    }
    if (window_) createSurfaceAndSwapchain();
    host.notifyContextReset(); // the core fetches our interface and builds its renderer now
    return true;
}

void VkRenderer::endHw(CoreHost& host) {
    if (!device_) return;
    host.notifyContextDestroy();
    destroyAll();
}

void VkRenderer::destroyAll() {
    if (device_) {
        {
            std::lock_guard<std::mutex> lock(queueMutex_);
            vkDeviceWaitIdle_(device_);
        }
        destroySwapchain();
        destroyOffscreen();
        for (uint32_t i = 0; i < kSyncCount; ++i) {
            if (fences_[i]) vkDestroyFence_(device_, fences_[i], nullptr);
            if (acquired_[i]) vkDestroySemaphore_(device_, acquired_[i], nullptr);
            fences_[i] = VK_NULL_HANDLE;
            acquired_[i] = VK_NULL_HANDLE;
        }
        if (pool_) vkDestroyCommandPool_(device_, pool_, nullptr);
        pool_ = VK_NULL_HANDLE;
        // A core that created the device may want to destroy it itself; Dolphin leaves it to us.
        if (negotiation_ && negotiation_->destroy_device) negotiation_->destroy_device();
        else vkDestroyDevice_(device_, nullptr);
        device_ = VK_NULL_HANDLE;
    }
    if (instance_) {
        destroySurface();
        if (messenger_ && vkDestroyDebugUtilsMessengerEXT_) vkDestroyDebugUtilsMessengerEXT_(instance_, messenger_, nullptr);
        messenger_ = VK_NULL_HANDLE;
        vkDestroyInstance_(instance_, nullptr);
        instance_ = VK_NULL_HANDLE;
    }
    haveImage_ = false;
    newFrame_ = false;
    waitSemaphores_.clear();
    coreCommands_.clear();
    signalSemaphore_ = VK_NULL_HANDLE;
    syncIndex_ = 0;
}

// --------------------------------------------------------------------------- presentation

void VkRenderer::setWindow(NativeWindow* window) {
    if (device_) {
        std::lock_guard<std::mutex> lock(queueMutex_);
        vkDeviceWaitIdle_(device_);
    }
    destroySwapchain();
    destroySurface();
#ifdef __ANDROID__
    if (window_) ANativeWindow_release(window_); // every hand-over carries its own reference
#endif
    window_ = window;
    if (window_ && device_ && createSurfaceAndSwapchain()) newFrame_ = haveImage_; // redraw the last frame
}

bool VkRenderer::createSurfaceAndSwapchain() {
#ifdef __ANDROID__
    VkAndroidSurfaceCreateInfoKHR info{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
    info.window = window_;
    if (!vkCreateAndroidSurfaceKHR_ || vkCreateAndroidSurfaceKHR_(instance_, &info, nullptr, &surface_) != VK_SUCCESS) {
        PN_LOGE("Vulkan: couldn't create a surface for the window");
        surface_ = VK_NULL_HANDLE;
        return false;
    }
    VkBool32 supported = VK_FALSE;
    vkGetPhysicalDeviceSurfaceSupportKHR_(gpu_, queueFamily_, surface_, &supported);
    if (!supported) {
        PN_LOGE("Vulkan: the core's queue can't present to this window");
        return false;
    }
    return createSwapchain();
#else
    return false;
#endif
}

bool VkRenderer::createSwapchain() {
    VkSurfaceCapabilitiesKHR caps{};
    vkGetPhysicalDeviceSurfaceCapabilitiesKHR_(gpu_, surface_, &caps);
    if (!(caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT)) {
        PN_LOGE("Vulkan: swapchain images can't be copy targets on this device");
        return false;
    }
    uint32_t formatCount = 0;
    vkGetPhysicalDeviceSurfaceFormatsKHR_(gpu_, surface_, &formatCount, nullptr);
    std::vector<VkSurfaceFormatKHR> formats(formatCount);
    vkGetPhysicalDeviceSurfaceFormatsKHR_(gpu_, surface_, &formatCount, formats.data());
    if (formats.empty()) return false;
    VkSurfaceFormatKHR format = formats[0];
    for (VkFormat preferred : {VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_B8G8R8A8_UNORM}) {
        auto it = std::find_if(formats.begin(), formats.end(), [&](const VkSurfaceFormatKHR& f) { return f.format == preferred; });
        if (it != formats.end()) {
            format = *it;
            break;
        }
    }
    VkFormatProperties fp{};
    vkGetPhysicalDeviceFormatProperties_(gpu_, format.format, &fp);
    if (!(fp.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT)) {
        PN_LOGE("Vulkan: can't scale onto the window's format %d", format.format);
        return false;
    }

    VkExtent2D extent = caps.currentExtent;
#ifdef __ANDROID__
    if (extent.width == 0xFFFFFFFFu) {
        extent.width = static_cast<uint32_t>(ANativeWindow_getWidth(window_));
        extent.height = static_cast<uint32_t>(ANativeWindow_getHeight(window_));
    }
#endif
    extent.width = std::clamp(extent.width, caps.minImageExtent.width, caps.maxImageExtent.width);
    extent.height = std::clamp(extent.height, caps.minImageExtent.height, caps.maxImageExtent.height);
    if (extent.width == 0 || extent.height == 0) return false;

    uint32_t imageCount = caps.minImageCount + 1;
    if (caps.maxImageCount > 0) imageCount = std::min(imageCount, caps.maxImageCount);

    // Audio paces emulation, so presenting must not block on vsync: mailbox, else immediate, else FIFO.
    uint32_t modeCount = 0;
    vkGetPhysicalDeviceSurfacePresentModesKHR_(gpu_, surface_, &modeCount, nullptr);
    std::vector<VkPresentModeKHR> modes(modeCount);
    vkGetPhysicalDeviceSurfacePresentModesKHR_(gpu_, surface_, &modeCount, modes.data());
    VkPresentModeKHR mode = VK_PRESENT_MODE_FIFO_KHR;
    for (VkPresentModeKHR m : {VK_PRESENT_MODE_MAILBOX_KHR, VK_PRESENT_MODE_IMMEDIATE_KHR}) {
        if (std::find(modes.begin(), modes.end(), m) != modes.end()) {
            mode = m;
            break;
        }
    }

    VkCompositeAlphaFlagBitsKHR alpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    for (VkCompositeAlphaFlagBitsKHR a : {VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR, VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR,
                                          VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR, VK_COMPOSITE_ALPHA_POST_MULTIPLIED_BIT_KHR}) {
        if (caps.supportedCompositeAlpha & a) {
            alpha = a;
            break;
        }
    }

    VkSwapchainCreateInfoKHR info{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
    info.surface = surface_;
    info.minImageCount = imageCount;
    info.imageFormat = format.format;
    info.imageColorSpace = format.colorSpace;
    info.imageExtent = extent;
    info.imageArrayLayers = 1;
    info.imageUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
    info.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
    // Let the compositor rotate (a game frame a second is cheap to rotate; avoids rotating our blit).
    info.preTransform = (caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR) ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR
                                                                                          : caps.currentTransform;
    info.compositeAlpha = alpha;
    info.presentMode = mode;
    info.clipped = VK_TRUE;
    if (vkCreateSwapchainKHR_(device_, &info, nullptr, &swapchain_) != VK_SUCCESS) {
        PN_LOGE("Vulkan: couldn't create the swapchain");
        swapchain_ = VK_NULL_HANDLE;
        return false;
    }
    uint32_t count = 0;
    vkGetSwapchainImagesKHR_(device_, swapchain_, &count, nullptr);
    std::vector<VkImage> images(count);
    vkGetSwapchainImagesKHR_(device_, swapchain_, &count, images.data());
    VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    swapTargets_.clear();
    for (VkImage image : images) {
        Target t;
        t.image = image;
        t.format = format.format;
        t.extent = extent;
        t.finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        vkCreateSemaphore_(device_, &sem, nullptr, &t.renderDone);
        swapTargets_.push_back(t);
    }
    swapchainBroken_ = false;
    PN_LOGI("Vulkan: swapchain %ux%u, %u images, present mode %d", extent.width, extent.height, count, mode);
    return true;
}

void VkRenderer::destroySwapchain() {
    if (!device_) return;
    for (auto& t : swapTargets_) {
        if (t.renderDone) vkDestroySemaphore_(device_, t.renderDone, nullptr);
    }
    swapTargets_.clear();
    if (swapchain_) vkDestroySwapchainKHR_(device_, swapchain_, nullptr);
    swapchain_ = VK_NULL_HANDLE;
}

void VkRenderer::destroySurface() {
    if (surface_ && instance_) vkDestroySurfaceKHR_(instance_, surface_, nullptr);
    surface_ = VK_NULL_HANDLE;
}

void VkRenderer::onVideoFrame(const void* data, unsigned width, unsigned height) {
    if (data != RETRO_HW_FRAME_BUFFER_VALID) return; // dupe: the window keeps the last picture
    frameW_ = width;
    frameH_ = height;
    newFrame_ = true;
}

void VkRenderer::onGeometryChanged(const retro_game_geometry& g) {
    aspect_ = g.aspect_ratio > 0.0f ? g.aspect_ratio : static_cast<float>(g.base_width) / std::max(1u, g.base_height);
}

void VkRenderer::recordCopy(VkCommandBuffer cmd, const Target& target) {
    const VkImage src = image_.create_info.image;
    const bool transfer = imageFamily_ != VK_QUEUE_FAMILY_IGNORED && imageFamily_ != queueFamily_;

    // Core image -> copy source; target -> copy destination (its old contents don't matter).
    VkImageMemoryBarrier in[2] = {
        barrier(src, image_.image_layout, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_ACCESS_MEMORY_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT),
        barrier(target.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT),
    };
    if (transfer) {
        in[0].srcQueueFamilyIndex = imageFamily_;
        in[0].dstQueueFamilyIndex = queueFamily_;
    }
    vkCmdPipelineBarrier_(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0, nullptr, 2, in);

    const VkClearColorValue black{};
    vkCmdClearColorImage_(cmd, target.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &black, 1, &kColorRange);
    VkImageMemoryBarrier afterClear = barrier(target.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                                              VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
    vkCmdPipelineBarrier_(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr, 0, nullptr, 1, &afterClear);

    // Letterbox to the game's aspect ratio.
    const float sw = static_cast<float>(target.extent.width), sh = static_cast<float>(target.extent.height);
    const float aspect = aspect_ > 0 ? aspect_ : static_cast<float>(frameW_) / std::max(1u, frameH_);
    float vw = sw, vh = sw / aspect;
    if (vh > sh) {
        vh = sh;
        vw = sh * aspect;
    }
    const int32_t x0 = static_cast<int32_t>((sw - vw) / 2), y0 = static_cast<int32_t>((sh - vh) / 2);
    VkImageBlit blit{};
    blit.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.srcOffsets[1] = {static_cast<int32_t>(frameW_), static_cast<int32_t>(frameH_), 1};
    blit.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.dstOffsets[0] = {x0, y0, 0};
    blit.dstOffsets[1] = {x0 + static_cast<int32_t>(vw), y0 + static_cast<int32_t>(vh), 1};
    VkFormatProperties fp{};
    vkGetPhysicalDeviceFormatProperties_(gpu_, image_.create_info.format, &fp);
    const VkFilter filter = (fp.optimalTilingFeatures & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
    vkCmdBlitImage_(cmd, src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, target.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &blit, filter);

    // Target -> presentable (or readable, offscreen); core image back to the layout it handed over.
    const bool readable = target.finalLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    VkImageMemoryBarrier out[2] = {
        barrier(target.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, target.finalLayout, VK_ACCESS_TRANSFER_WRITE_BIT,
                readable ? VK_ACCESS_TRANSFER_READ_BIT : 0),
        barrier(src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image_.image_layout, VK_ACCESS_TRANSFER_READ_BIT, 0),
    };
    if (transfer) {
        out[1].srcQueueFamilyIndex = queueFamily_;
        out[1].dstQueueFamilyIndex = imageFamily_;
    }
    vkCmdPipelineBarrier_(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                          readable ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, nullptr, 0,
                          nullptr, 2, out);
}

bool VkRenderer::present() {
    if (!device_ || !newFrame_) return false;
    newFrame_ = false;
    const uint32_t idx = syncIndex_;

    // The core waited for this index before rendering; waiting again is free and keeps us honest.
    vkWaitForFences_(device_, 1, &fences_[idx], VK_TRUE, UINT64_MAX);
    vkResetFences_(device_, 1, &fences_[idx]);

    if (swapchainBroken_ && surface_) {
        destroySwapchain();
        createSwapchain();
    }

    const Target* target = nullptr;
    uint32_t imageIndex = 0;
    bool acquired = false;
    if (swapchain_) {
        const VkResult r = vkAcquireNextImageKHR_(device_, swapchain_, UINT64_MAX, acquired_[idx], VK_NULL_HANDLE, &imageIndex);
        if (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR) {
            target = &swapTargets_[imageIndex];
            acquired = true;
        } else {
            swapchainBroken_ = true; // out of date (resized/rotated): rebuild next frame
        }
    } else if (offscreenImage_) {
        target = &offscreen_;
    }

    VkCommandBuffer cmd = cmds_[idx];
    vkResetCommandBuffer_(cmd, 0);
    VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer_(cmd, &begin);
    if (target && haveImage_ && frameW_ > 0 && frameH_ > 0) {
        recordCopy(cmd, *target);
    } else if (acquired) {
        // Nothing to show yet: still hand the image back presentable.
        VkImageMemoryBarrier b = barrier(target->image, VK_IMAGE_LAYOUT_UNDEFINED, target->finalLayout, 0, 0);
        vkCmdPipelineBarrier_(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, nullptr, 0,
                              nullptr, 1, &b);
    }
    vkEndCommandBuffer_(cmd);

    std::vector<VkSemaphore> waits = waitSemaphores_;
    std::vector<VkPipelineStageFlags> stages(waits.size(), VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
    if (acquired) {
        waits.push_back(acquired_[idx]);
        stages.push_back(VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT);
    }
    std::vector<VkCommandBuffer> commands = coreCommands_;
    commands.push_back(cmd);
    std::vector<VkSemaphore> signals;
    if (acquired) signals.push_back(target->renderDone);
    if (signalSemaphore_) signals.push_back(signalSemaphore_);

    VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    submit.waitSemaphoreCount = static_cast<uint32_t>(waits.size());
    submit.pWaitSemaphores = waits.data();
    submit.pWaitDstStageMask = stages.data();
    submit.commandBufferCount = static_cast<uint32_t>(commands.size());
    submit.pCommandBuffers = commands.data();
    submit.signalSemaphoreCount = static_cast<uint32_t>(signals.size());
    submit.pSignalSemaphores = signals.data();

    bool shown = target == &offscreen_ && haveImage_;
    {
        std::lock_guard<std::mutex> lock(queueMutex_);
        if (vkQueueSubmit_(queue_, 1, &submit, fences_[idx]) != VK_SUCCESS) {
            PN_LOGE("Vulkan: queue submit failed");
        } else if (acquired) {
            VkPresentInfoKHR present{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
            present.waitSemaphoreCount = 1;
            present.pWaitSemaphores = &target->renderDone;
            present.swapchainCount = 1;
            present.pSwapchains = &swapchain_;
            present.pImageIndices = &imageIndex;
            const VkResult r = vkQueuePresentKHR_(queue_, &present);
            if (r == VK_ERROR_OUT_OF_DATE_KHR) swapchainBroken_ = true;
            shown = r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR;
        }
    }

    waitSemaphores_.clear();
    coreCommands_.clear();
    signalSemaphore_ = VK_NULL_HANDLE;
    syncIndex_ = (idx + 1) % kSyncCount;
    return shown;
}

// --------------------------------------------------------------------------------- tests

uint32_t VkRenderer::findMemoryType(uint32_t bits, VkMemoryPropertyFlags props) const {
    VkPhysicalDeviceMemoryProperties mem{};
    vkGetPhysicalDeviceMemoryProperties_(gpu_, &mem);
    for (uint32_t i = 0; i < mem.memoryTypeCount; ++i) {
        if ((bits & (1u << i)) && (mem.memoryTypes[i].propertyFlags & props) == props) return i;
    }
    return UINT32_MAX;
}

bool VkRenderer::setOffscreenTarget(unsigned width, unsigned height) {
    if (!device_) return false;
    destroyOffscreen();
    VkImageCreateInfo info{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    info.imageType = VK_IMAGE_TYPE_2D;
    info.format = VK_FORMAT_R8G8B8A8_UNORM;
    info.extent = {width, height, 1};
    info.mipLevels = 1;
    info.arrayLayers = 1;
    info.samples = VK_SAMPLE_COUNT_1_BIT;
    info.tiling = VK_IMAGE_TILING_OPTIMAL;
    info.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    if (vkCreateImage_(device_, &info, nullptr, &offscreenImage_) != VK_SUCCESS) return false;
    VkMemoryRequirements req{};
    vkGetImageMemoryRequirements_(device_, offscreenImage_, &req);
    VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    alloc.allocationSize = req.size;
    alloc.memoryTypeIndex = findMemoryType(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (alloc.memoryTypeIndex == UINT32_MAX) alloc.memoryTypeIndex = findMemoryType(req.memoryTypeBits, 0);
    vkAllocateMemory_(device_, &alloc, nullptr, &offscreenMemory_);
    vkBindImageMemory_(device_, offscreenImage_, offscreenMemory_, 0);
    offscreen_ = {};
    offscreen_.image = offscreenImage_;
    offscreen_.format = info.format;
    offscreen_.extent = {width, height};
    offscreen_.finalLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    return true;
}

void VkRenderer::destroyOffscreen() {
    if (!device_) return;
    if (offscreenImage_) vkDestroyImage_(device_, offscreenImage_, nullptr);
    if (offscreenMemory_) vkFreeMemory_(device_, offscreenMemory_, nullptr);
    offscreenImage_ = VK_NULL_HANDLE;
    offscreenMemory_ = VK_NULL_HANDLE;
    offscreen_ = {};
}

bool VkRenderer::readOffscreenPixel(unsigned x, unsigned y, uint32_t* rgba) {
    if (!offscreenImage_ || x >= offscreen_.extent.width || y >= offscreen_.extent.height) return false;
    {
        std::lock_guard<std::mutex> lock(queueMutex_);
        vkQueueWaitIdle_(queue_);
    }
    VkBufferCreateInfo binfo{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
    binfo.size = 4;
    binfo.usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    VkBuffer buffer = VK_NULL_HANDLE;
    vkCreateBuffer_(device_, &binfo, nullptr, &buffer);
    VkMemoryRequirements req{};
    vkGetBufferMemoryRequirements_(device_, buffer, &req);
    VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    alloc.allocationSize = req.size;
    alloc.memoryTypeIndex = findMemoryType(req.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
    VkDeviceMemory memory = VK_NULL_HANDLE;
    vkAllocateMemory_(device_, &alloc, nullptr, &memory);
    vkBindBufferMemory_(device_, buffer, memory, 0);

    VkCommandBufferAllocateInfo calloc{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    calloc.commandPool = pool_;
    calloc.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    calloc.commandBufferCount = 1;
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    vkAllocateCommandBuffers_(device_, &calloc, &cmd);
    VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer_(cmd, &begin);
    VkBufferImageCopy region{};
    region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.imageOffset = {static_cast<int32_t>(x), static_cast<int32_t>(y), 0};
    region.imageExtent = {1, 1, 1};
    vkCmdCopyImageToBuffer_(cmd, offscreenImage_, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, 1, &region);
    vkEndCommandBuffer_(cmd);
    VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &cmd;
    {
        std::lock_guard<std::mutex> lock(queueMutex_);
        vkQueueSubmit_(queue_, 1, &submit, VK_NULL_HANDLE);
        vkQueueWaitIdle_(queue_);
    }
    void* mapped = nullptr;
    vkMapMemory_(device_, memory, 0, 4, 0, &mapped);
    std::memcpy(rgba, mapped, 4);
    vkUnmapMemory_(device_, memory);
    vkDestroyBuffer_(device_, buffer, nullptr);
    vkFreeMemory_(device_, memory, nullptr);
    return true;
}

// ----------------------------------------------------------------------------- callbacks

void VkRenderer::cbSetImage(void* h, const retro_vulkan_image* image, uint32_t n, const VkSemaphore* sems, uint32_t family) {
    auto* self = static_cast<VkRenderer*>(h);
    if (!image) {
        self->haveImage_ = false;
        return;
    }
    self->image_ = *image;
    self->image_.create_info.pNext = nullptr; // don't keep pointers into the core's memory
    self->haveImage_ = true;
    self->imageFamily_ = family;
    self->waitSemaphores_.assign(sems, sems + (sems ? n : 0));
}

uint32_t VkRenderer::cbGetSyncIndex(void* h) { return static_cast<VkRenderer*>(h)->syncIndex_; }

uint32_t VkRenderer::cbGetSyncIndexMask(void*) { return (1u << kSyncCount) - 1; }

void VkRenderer::cbSetCommandBuffers(void* h, uint32_t n, const VkCommandBuffer* cmds) {
    auto* self = static_cast<VkRenderer*>(h);
    self->coreCommands_.assign(cmds, cmds + (cmds ? n : 0));
}

void VkRenderer::cbWaitSyncIndex(void* h) {
    auto* self = static_cast<VkRenderer*>(h);
    self->vkWaitForFences_(self->device_, 1, &self->fences_[self->syncIndex_], VK_TRUE, UINT64_MAX);
}

void VkRenderer::cbLockQueue(void* h) { static_cast<VkRenderer*>(h)->queueMutex_.lock(); }

void VkRenderer::cbUnlockQueue(void* h) { static_cast<VkRenderer*>(h)->queueMutex_.unlock(); }

void VkRenderer::cbSetSignalSemaphore(void* h, VkSemaphore semaphore) { static_cast<VkRenderer*>(h)->signalSemaphore_ = semaphore; }

VKAPI_ATTR VkBool32 VKAPI_CALL VkRenderer::onDebugMessage(VkDebugUtilsMessageSeverityFlagBitsEXT severity,
                                                          VkDebugUtilsMessageTypeFlagsEXT,
                                                          const VkDebugUtilsMessengerCallbackDataEXT* data, void* user) {
    auto* self = static_cast<VkRenderer*>(user);
    if (severity >= VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) {
        ++self->validationErrors_;
        PN_LOGE("Vulkan validation: %s", data && data->pMessage ? data->pMessage : "?");
    } else {
        PN_LOGW("Vulkan validation: %s", data && data->pMessage ? data->pMessage : "?");
    }
    return VK_FALSE;
}

} // namespace pn
