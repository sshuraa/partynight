#pragma once
// Platform-independent libretro frontend: loads a core with dlopen, answers its environment
// queries, feeds it input, and forwards video/audio to sinks provided by the platform layer.
//
// libretro callbacks are plain C function pointers with no user-data argument, so only one
// CoreHost can be active per process (cores are process-global singletons anyway).

#include <atomic>
#include <cstdint>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <vector>

#include "../libretro/libretro.h"
#include "input_mapper.h"

namespace pn {

class VideoSink {
public:
    virtual ~VideoSink() = default;
    /** Core asked for a hardware-rendered context. Return false to refuse (core may fall back). */
    virtual bool acceptHwRender(const retro_hw_render_callback& request) = 0;
    virtual uintptr_t currentFramebuffer() = 0;
    virtual retro_proc_address_t procAddress(const char* sym) = 0;
    /** data == RETRO_HW_FRAME_BUFFER_VALID for HW frames, nullptr for "repeat last frame". */
    virtual void onVideoFrame(const void* data, unsigned width, unsigned height, size_t pitch) = 0;
    virtual void onGeometryChanged(const retro_game_geometry& geometry) = 0;

    // ---- Vulkan cores (optional; the defaults mean "no Vulkan") ----
    /** The core's retro_hw_render_context_negotiation_interface (Vulkan: it creates the device). */
    virtual bool setContextNegotiation(const retro_hw_render_context_negotiation_interface* iface) {
        (void)iface;
        return false;
    }
    /** RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE: valid from context_reset on. */
    virtual const retro_hw_render_interface* hwRenderInterface() { return nullptr; }
};

class AudioSink {
public:
    virtual ~AudioSink() = default;
    /** Interleaved stereo int16. May block briefly; that block is what paces emulation. */
    virtual void onAudio(const int16_t* stereo, size_t frames) = 0;
    virtual void onSampleRateChanged(double rate) = 0;
};

struct HostPaths {
    std::string systemDir;  // BIOS / core assets
    std::string saveDir;    // core-managed saves (e.g. Dolphin memory cards)
};

class CoreHost {
public:
    CoreHost(VideoSink* video, AudioSink* audio, HostPaths paths);
    ~CoreHost();

    CoreHost(const CoreHost&) = delete;
    CoreHost& operator=(const CoreHost&) = delete;

    // ---- lifecycle (call from the emulation thread) ----
    bool loadCore(const std::string& libraryPath, std::string* error);
    /**
     * Empty romPath = start without content (only for cores that support it, e.g. the test core).
     * romFd >= 0: an already-open descriptor for the same file. Cores that take the game in memory
     * are fed from it, because on some phones (Samsung, scoped storage) re-opening the path is denied.
     */
    bool loadGame(const std::string& romPath, std::string* error, int romFd = -1);
    void runFrame();
    void reset();
    /** Unloads the game and deinitializes the core. The library stays mapped (see .cpp). */
    void unload();

    // ---- configuration ----
    void setOptionOverride(const std::string& key, const std::string& value);
    std::string optionValue(const std::string& key) const;
    void setInputLayout(InputLayout layout);
    /** What GET_PREFERRED_HW_RENDER answers (e.g. Vulkan for Dolphin when chosen in settings). */
    void setPreferredHwContext(retro_hw_context_type type) { preferredHw_ = type; }
    /** Thread-safe: latest pad state for a port, applied at the start of the next frame. */
    void setPad(unsigned port, uint64_t packed);

    // ---- HW rendering hooks for the renderer ----
    bool usesHwRender() const { return hwRequested_; }
    const retro_hw_render_callback& hwRender() const { return hw_; }
    void notifyContextReset();
    void notifyContextDestroy();

    // ---- save data ----
    bool loadSaveRam(const std::string& path);
    /** Writes save RAM if it changed since the last flush (or always, if force). */
    bool flushSaveRam(const std::string& path, bool force);
    size_t serializeSize() const;
    bool serialize(std::vector<uint8_t>& out) const;
    bool unserialize(const uint8_t* data, size_t size);
    bool saveStateToFile(const std::string& path) const;
    bool readSaveRam(std::vector<uint8_t>& out) const;
    /** Overwrites the core's battery save (netplay: everyone boots with the host's save). */
    bool writeSaveRam(const uint8_t* data, size_t size);
    /**
     * Cheap fingerprint of emulated RAM for desync detection. Every peer computes it at the same
     * frame boundary; differing values mean the emulators drifted apart. Never returns 0.
     */
    uint64_t ramHash() const;
    bool loadStateFromFile(const std::string& path);

    // ---- info ----
    const retro_system_av_info& avInfo() const { return av_; }
    retro_pixel_format pixelFormat() const { return pixelFormat_; }
    const std::string& coreName() const { return coreName_; }
    const std::string& coreVersion() const { return coreVersion_; }
    const std::vector<InputDescriptor>& inputDescriptors() const { return descriptors_; }
    const InputMapper& inputMapper() const { return mapper_; }
    uint64_t frameCount() const { return frameCount_; }
    bool shutdownRequested() const { return shutdownRequested_; }
    /** Most recent on-screen message from the core (RETRO_ENVIRONMENT_SET_MESSAGE), then cleared. */
    std::string takeMessage();

private:
    struct CoreApi;
    struct Option {
        std::string value;
        std::string defaultValue;
        std::vector<std::string> allowed;
    };

    // libretro callbacks
    static bool envCallback(unsigned cmd, void* data);
    static void videoCallback(const void* data, unsigned w, unsigned h, size_t pitch);
    static void audioSampleCallback(int16_t left, int16_t right);
    static size_t audioBatchCallback(const int16_t* data, size_t frames);
    static void inputPollCallback();
    static int16_t inputStateCallback(unsigned port, unsigned device, unsigned index, unsigned id);
    static uintptr_t hwGetFramebuffer();
    static retro_proc_address_t hwGetProcAddress(const char* sym);

    bool handleEnvironment(unsigned cmd, void* data);
    void registerOption(const char* key, const char* defaultValue, const std::vector<std::string>& allowed);
    void flushPendingSamples();

    static CoreHost* active_;

    VideoSink* video_;
    AudioSink* audio_;
    HostPaths paths_;
    CoreApi* api_ = nullptr;
    void* library_ = nullptr;
    bool coreInitialized_ = false;
    bool gameLoaded_ = false;

    std::string coreName_, coreVersion_, libraryPath_;
    retro_system_av_info av_{};
    retro_pixel_format pixelFormat_ = RETRO_PIXEL_FORMAT_0RGB1555;

    bool hwRequested_ = false;
    retro_hw_context_type preferredHw_ = RETRO_HW_CONTEXT_OPENGLES3;
    retro_hw_render_callback hw_{};

    mutable std::mutex optionsMutex_;
    std::map<std::string, Option> options_;
    std::map<std::string, std::string> overrides_;
    bool optionsDirty_ = false;

    InputMapper mapper_;
    std::vector<InputDescriptor> descriptors_;
    std::atomic<uint64_t> pendingPads_[4];
    RetroPadState framePads_[4];

    std::vector<uint8_t> romData_;
    std::string romPath_;
    std::vector<int16_t> pendingSamples_;
    uint64_t lastSaveRamHash_ = 0;
    uint64_t frameCount_ = 0;
    bool shutdownRequested_ = false;

    std::mutex messageMutex_;
    std::string message_;
    std::set<unsigned> unhandledLogged_;
};

uint64_t fnv1a(const uint8_t* data, size_t size);

/** Reads a whole file from an open descriptor (seekable file or pipe) without moving its offset. */
bool readAllFromFd(int fd, std::vector<uint8_t>& out, std::string* error);

} // namespace pn
