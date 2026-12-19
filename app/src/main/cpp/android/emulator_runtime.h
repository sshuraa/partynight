#pragma once
// Owns one emulation session: a dedicated thread that loads the core, runs frames, presents video
// and paces itself on audio. Every libretro and GL call happens on that thread; other threads talk
// to it through a small command queue (setWindow, pause, save/load state, ...).

#include <android/native_window.h>

#include <atomic>
#include <condition_variable>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "../core/core_host.h"
#include "audio_output.h"
#include "video_output.h"

namespace pn {

/**
 * Per-frame hook for netplay, called on the emulation thread before every frame. The engine
 * decides which inputs that frame uses (identical on every peer) or makes the emulator wait.
 */
class FrameSync {
public:
    enum Result : int { Continue = 0, Wait = 1, CaptureState = 2 }; // must match FrameSync.kt
    virtual ~FrameSync() = default;
    /** ramHash != 0 every kHashInterval frames. Fill pads[0..3] when returning Continue. */
    virtual int onFrame(uint64_t frame, uint64_t ramHash, uint64_t pads[4]) = 0;
    virtual void onStateCaptured(uint64_t frame, const std::vector<uint8_t>& state) = 0;
    virtual void onThreadExit() {}
};

struct RuntimeConfig {
    std::string corePath;
    std::string romPath;       // empty = no content (test core)
    int romFd = -1;            // open descriptor of the ROM (owned by Kotlin), read instead of re-opening
    std::string systemDir;
    std::string saveDir;
    std::string saveRamPath;   // where this game's battery save (.srm) lives
    InputLayout layout = InputLayout::Generic;
    std::vector<std::pair<std::string, std::string>> options;
    bool preferVulkan = false; // offer Vulkan to cores that can use it (Dolphin); GLES otherwise
};

// Must match EmulatorBridge.STATE_* in Kotlin
enum class RunState : int { Idle = 0, Loading = 1, Running = 2, Paused = 3, WaitingForSurface = 4, Error = 5, Stopped = 6 };

class EmulatorRuntime : public AudioSink {
public:
    explicit EmulatorRuntime(RuntimeConfig config);
    ~EmulatorRuntime() override;

    void start();
    void stop(); // flushes save RAM, unloads, joins the thread

    void setWindow(ANativeWindow* window); // takes ownership of one reference
    void setPaused(bool paused);
    void setPad(unsigned port, uint64_t packed);
    void reset();
    bool saveState(const std::string& path);
    bool loadState(const std::string& path);

    // ---- netplay ----
    /** Install before start(). From then on the hook supplies every frame's inputs. */
    void setFrameSync(std::unique_ptr<FrameSync> sync) { frameSync_ = std::move(sync); }
    bool readSaveRam(std::vector<uint8_t>& out);
    bool writeSaveRam(std::vector<uint8_t> data);
    /** Load a state so the next frame to run is [frame] (resync after a desync). */
    bool loadStateAt(std::vector<uint8_t> state, uint64_t frame);
    static constexpr uint64_t kHashInterval = 120; // every 2 s at 60 fps

    /** [state, fps*100, frames, width, height, sampleRate, videoBackend, netFrame, stalled, targetFps*100]
     *  videoBackend: 0 software, 1 OpenGL ES, 2 Vulkan. */
    static constexpr int kStatsSize = 10;
    void stats(int32_t out[kStatsSize]) const;
    std::string takeMessage();
    std::string coreInfo() const;

    // AudioSink (called on the emulation thread from inside retro_run)
    void onAudio(const int16_t* stereo, size_t frames) override { audio_.write(stereo, frames); }
    void onSampleRateChanged(double rate) override;

private:
    void threadMain();
    void runLoop();
    void fail(const std::string& message);
    void post(std::function<void()> command);
    bool postAndWait(std::function<bool()> command);
    void drainCommands();

    RuntimeConfig config_;
    VideoOutput renderer_;
    AudioOutput audio_;
    std::unique_ptr<CoreHost> host_;

    std::thread thread_;
    mutable std::mutex mutex_;
    std::condition_variable cv_;
    std::deque<std::function<void()>> commands_;
    std::atomic<bool> stopRequested_{false};
    std::atomic<bool> paused_{false};
    std::atomic<uint64_t> pads_[4];

    std::atomic<int> state_{static_cast<int>(RunState::Idle)};
    std::atomic<int> fpsX100_{0};
    std::atomic<uint64_t> frames_{0};
    std::atomic<int> width_{0}, height_{0}, sampleRate_{0};
    std::atomic<int> videoBackend_{0};
    std::atomic<int> targetFpsX100_{0};
    std::unique_ptr<FrameSync> frameSync_;
    uint64_t netFrame_ = 0;              // emulation thread only
    uint64_t hashedFrame_ = UINT64_MAX;  // emulation thread only
    std::atomic<uint64_t> netFrameStat_{0};
    std::atomic<bool> stalled_{false};
    std::string message_;   // guarded by mutex_
    std::string coreInfo_;  // guarded by mutex_
    double currentRate_ = 0;
};

} // namespace pn
