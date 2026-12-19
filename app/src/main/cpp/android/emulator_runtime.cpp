#include "emulator_runtime.h"

#include <chrono>
#include <future>

#include "../core/log.h"

namespace pn {

using Clock = std::chrono::steady_clock;

EmulatorRuntime::EmulatorRuntime(RuntimeConfig config) : config_(std::move(config)) {
    for (auto& p : pads_) p.store(0);
}

EmulatorRuntime::~EmulatorRuntime() { stop(); }

void EmulatorRuntime::start() {
    if (thread_.joinable()) return;
    stopRequested_ = false;
    thread_ = std::thread(&EmulatorRuntime::threadMain, this);
}

void EmulatorRuntime::stop() {
    stopRequested_ = true;
    cv_.notify_all();
    if (thread_.joinable()) thread_.join();
}

void EmulatorRuntime::setWindow(ANativeWindow* window) {
    if (!thread_.joinable() || stopRequested_) {
        if (window) ANativeWindow_release(window);
        return;
    }
    // Detaching must complete before Android destroys the Surface, so wait for it - unless the
    // core is still loading, in which case no EGL surface exists yet and waiting would block the UI.
    if (!window && state_ != static_cast<int>(RunState::Loading)) {
        postAndWait([this] { renderer_.setWindow(nullptr); return true; });
        return;
    }
    post([this, window] { renderer_.setWindow(window); }); // window may be null (detach during load)
}

void EmulatorRuntime::setPaused(bool paused) {
    paused_ = paused;
    cv_.notify_all();
}

void EmulatorRuntime::setPad(unsigned port, uint64_t packed) {
    if (port < 4) pads_[port].store(packed, std::memory_order_release);
}

void EmulatorRuntime::reset() {
    post([this] { if (host_) host_->reset(); });
}

bool EmulatorRuntime::saveState(const std::string& path) {
    return postAndWait([this, path] { return host_ && host_->saveStateToFile(path); });
}

bool EmulatorRuntime::loadState(const std::string& path) {
    return postAndWait([this, path] { return host_ && host_->loadStateFromFile(path); });
}

bool EmulatorRuntime::readSaveRam(std::vector<uint8_t>& out) {
    auto result = std::make_shared<std::vector<uint8_t>>();
    bool ok = postAndWait([this, result] { return host_ && host_->readSaveRam(*result); });
    out = std::move(*result);
    return ok;
}

bool EmulatorRuntime::writeSaveRam(std::vector<uint8_t> data) {
    auto shared = std::make_shared<std::vector<uint8_t>>(std::move(data));
    return postAndWait([this, shared] { return host_ && host_->writeSaveRam(shared->data(), shared->size()); });
}

bool EmulatorRuntime::loadStateAt(std::vector<uint8_t> state, uint64_t frame) {
    auto shared = std::make_shared<std::vector<uint8_t>>(std::move(state));
    return postAndWait([this, shared, frame] {
        if (!host_ || !host_->unserialize(shared->data(), shared->size())) return false;
        netFrame_ = frame;
        hashedFrame_ = UINT64_MAX;
        netFrameStat_ = frame;
        return true;
    });
}

void EmulatorRuntime::stats(int32_t out[kStatsSize]) const {
    out[0] = state_.load();
    out[1] = fpsX100_.load();
    out[2] = static_cast<int32_t>(frames_.load() & 0x7FFFFFFF);
    out[3] = width_.load();
    out[4] = height_.load();
    out[5] = sampleRate_.load();
    out[6] = videoBackend_.load();
    out[7] = static_cast<int32_t>(netFrameStat_.load() & 0x7FFFFFFF);
    out[8] = stalled_.load() ? 1 : 0;
    out[9] = targetFpsX100_.load();
}

std::string EmulatorRuntime::takeMessage() {
    std::lock_guard<std::mutex> lock(mutex_);
    std::string m;
    m.swap(message_);
    return m;
}

std::string EmulatorRuntime::coreInfo() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return coreInfo_;
}

void EmulatorRuntime::onSampleRateChanged(double rate) {
    if (rate == currentRate_ && audio_.isPacing()) return;
    currentRate_ = rate;
    sampleRate_ = static_cast<int>(rate);
    if (!audio_.open(rate)) PN_LOGW("No audio output; falling back to timer pacing");
}

// ------------------------------------------------------------------------------- the thread

void EmulatorRuntime::fail(const std::string& message) {
    PN_LOGE("%s", message.c_str());
    {
        std::lock_guard<std::mutex> lock(mutex_);
        message_ = message;
    }
    state_ = static_cast<int>(RunState::Error);
}

void EmulatorRuntime::threadMain() {
    state_ = static_cast<int>(RunState::Loading);
    std::string error;

    if (!renderer_.init(&error)) {
        fail(error);
        renderer_.destroy();
        return;
    }

    renderer_.setPreferVulkan(config_.preferVulkan);
    host_ = std::make_unique<CoreHost>(&renderer_, this, HostPaths{config_.systemDir, config_.saveDir});
    if (config_.preferVulkan) host_->setPreferredHwContext(RETRO_HW_CONTEXT_VULKAN);
    host_->setInputLayout(config_.layout); // before load: descriptors arrive during retro_load_game
    for (const auto& [key, value] : config_.options) host_->setOptionOverride(key, value);

    bool ok = host_->loadCore(config_.corePath, &error) && host_->loadGame(config_.romPath, &error, config_.romFd);
    if (ok) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            coreInfo_ = host_->coreName() + " " + host_->coreVersion();
        }
        ok = renderer_.begin(*host_, &error);
        if (ok) {
            const std::string video = renderer_.describe();
            std::lock_guard<std::mutex> lock(mutex_);
            if (!video.empty()) coreInfo_ += " · " + video;
        }
        videoBackend_ = renderer_.hardware() ? static_cast<int>(renderer_.backend()) : 0;
        targetFpsX100_ = static_cast<int>(host_->avInfo().timing.fps * 100.0 + 0.5);
    }

    if (ok) {
        host_->loadSaveRam(config_.saveRamPath);
        runLoop();
        host_->flushSaveRam(config_.saveRamPath, true);
        if (state_ != static_cast<int>(RunState::Error)) state_ = static_cast<int>(RunState::Stopped);
    } else {
        fail(error);
    }

    renderer_.end(*host_);
    host_->unload();
    host_.reset();
    audio_.close();
    drainCommands(); // release any window handed over while shutting down
    renderer_.destroy();
    if (frameSync_) frameSync_->onThreadExit(); // detaches this thread from the JVM
}

void EmulatorRuntime::runLoop() {
    auto nextFrame = Clock::now();
    auto fpsWindowStart = Clock::now();
    uint64_t fpsWindowFrames = 0;

    while (!stopRequested_) {
        drainCommands();

        if (paused_ || !renderer_.hasWindow()) {
            const bool wasPaused = paused_;
            state_ = static_cast<int>(wasPaused ? RunState::Paused : RunState::WaitingForSurface);
            audio_.setPaused(true);
            // Sleep until something can change the situation: a command (e.g. a new window),
            // un-pausing, or shutdown. The timeout is only a safety net.
            std::unique_lock<std::mutex> lock(mutex_);
            cv_.wait_for(lock, std::chrono::milliseconds(250), [this, wasPaused] {
                return stopRequested_ || !commands_.empty() || (wasPaused && !paused_);
            });
            nextFrame = Clock::now();
            continue;
        }
        audio_.setPaused(false);
        state_ = static_cast<int>(RunState::Running);

        if (frameSync_) {
            // Netplay: the engine decides this frame's inputs (the same on every peer) or holds us.
            uint64_t hash = 0;
            if (netFrame_ > 0 && netFrame_ % kHashInterval == 0 && hashedFrame_ != netFrame_) {
                hash = host_->ramHash();
                hashedFrame_ = netFrame_;
            }
            uint64_t pads[4] = {0, 0, 0, 0};
            const int result = frameSync_->onFrame(netFrame_, hash, pads);
            if (result == FrameSync::Wait) { // engine already waited briefly; re-check commands/stop
                stalled_ = true;
                nextFrame = Clock::now();
                continue;
            }
            if (result == FrameSync::CaptureState) {
                std::vector<uint8_t> state;
                host_->serialize(state);
                frameSync_->onStateCaptured(netFrame_, state);
                continue;
            }
            stalled_ = false;
            for (unsigned p = 0; p < 4; ++p) host_->setPad(p, pads[p]);
        } else {
            for (unsigned p = 0; p < 4; ++p) host_->setPad(p, pads_[p].load(std::memory_order_acquire));
        }
        host_->runFrame();
        netFrameStat_ = ++netFrame_;
        renderer_.present();

        const uint64_t frames = ++frames_;
        width_ = static_cast<int>(renderer_.frameWidth());
        height_ = static_cast<int>(renderer_.frameHeight());
        targetFpsX100_ = static_cast<int>(host_->avInfo().timing.fps * 100.0 + 0.5); // can change (SET_SYSTEM_AV_INFO)
        if (host_->shutdownRequested()) break;
        if (frames % 600 == 0) host_->flushSaveRam(config_.saveRamPath, false); // ~every 10 s, only if changed
        std::string coreMessage = host_->takeMessage();
        if (!coreMessage.empty()) { std::lock_guard<std::mutex> lock(mutex_); message_ = coreMessage; }
        audio_.maybeRestart();

        // Audio normally paces us (write() blocks). Without audio, fall back to a frame timer.
        if (!audio_.isPacing()) {
            const double fps = host_->avInfo().timing.fps > 1.0 ? host_->avInfo().timing.fps : 60.0;
            nextFrame += std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double>(1.0 / fps));
            const auto now = Clock::now();
            if (nextFrame < now - std::chrono::milliseconds(250)) nextFrame = now; // don't fast-forward to catch up
            std::this_thread::sleep_until(nextFrame);
        }

        fpsWindowFrames++;
        const auto now = Clock::now();
        if (now - fpsWindowStart >= std::chrono::seconds(1)) {
            const double secs = std::chrono::duration<double>(now - fpsWindowStart).count();
            fpsX100_ = static_cast<int>(fpsWindowFrames / secs * 100.0);
            fpsWindowStart = now;
            fpsWindowFrames = 0;
        }
    }
    audio_.setPaused(true);
}

void EmulatorRuntime::post(std::function<void()> command) {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        commands_.push_back(std::move(command));
    }
    cv_.notify_all();
}

bool EmulatorRuntime::postAndWait(std::function<bool()> command) {
    if (!thread_.joinable() || std::this_thread::get_id() == thread_.get_id()) return false;
    auto promise = std::make_shared<std::promise<bool>>();
    auto future = promise->get_future();
    post([command = std::move(command), promise] { promise->set_value(command()); });
    if (future.wait_for(std::chrono::seconds(5)) != std::future_status::ready) {
        PN_LOGW("Emulator thread didn't respond in time");
        return false;
    }
    return future.get();
}

void EmulatorRuntime::drainCommands() {
    std::deque<std::function<void()>> pending;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        pending.swap(commands_);
    }
    for (auto& command : pending) command();
}

} // namespace pn
