#include "core_host.h"

#include <dlfcn.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <fstream>

#include "log.h"

namespace pn {

CoreHost* CoreHost::active_ = nullptr;

// ------------------------------------------------------------------------------------ helpers

uint64_t fnv1a(const uint8_t* data, size_t size) {
    uint64_t h = 1469598103934665603ULL;
    for (size_t i = 0; i < size; ++i) { h ^= data[i]; h *= 1099511628211ULL; }
    return h;
}

static bool readFile(const std::string& path, std::vector<uint8_t>& out) {
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) return false;
    std::streamsize size = f.tellg();
    if (size < 0) return false;
    f.seekg(0);
    out.resize(static_cast<size_t>(size));
    return size == 0 || static_cast<bool>(f.read(reinterpret_cast<char*>(out.data()), size));
}

bool readAllFromFd(int fd, std::vector<uint8_t>& out, std::string* error) {
    out.clear();
    struct stat st{};
    if (fstat(fd, &st) != 0) {
        if (error) *error = std::string("fstat failed: ") + std::strerror(errno);
        return false;
    }
    if (S_ISREG(st.st_mode) && st.st_size > 0) {
        // Regular file: pread from offset 0, leaving the descriptor's own offset alone.
        out.resize(static_cast<size_t>(st.st_size));
        size_t done = 0;
        while (done < out.size()) {
            ssize_t n = pread(fd, out.data() + done, out.size() - done, static_cast<off_t>(done));
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) {
                if (error) *error = n == 0 ? "unexpected end of file" : std::string("read failed: ") + std::strerror(errno);
                return false;
            }
            done += static_cast<size_t>(n);
        }
        return true;
    }
    // Pipe or socket (some document providers stream files): read sequentially until EOF.
    uint8_t buf[1 << 16];
    while (true) {
        ssize_t n = read(fd, buf, sizeof(buf));
        if (n < 0 && errno == EINTR) continue;
        if (n < 0) {
            if (error) *error = std::string("read failed: ") + std::strerror(errno);
            return false;
        }
        if (n == 0) break;
        out.insert(out.end(), buf, buf + n);
    }
    return !out.empty() || (error && (*error = "the file is empty", false));
}

/** Write to a temp file then rename, so a crash mid-write never corrupts the previous save. */
static bool writeFileAtomic(const std::string& path, const uint8_t* data, size_t size) {
    const std::string tmp = path + ".tmp";
    {
        std::ofstream f(tmp, std::ios::binary | std::ios::trunc);
        if (!f) return false;
        f.write(reinterpret_cast<const char*>(data), static_cast<std::streamsize>(size));
        if (!f) return false;
    }
    return std::rename(tmp.c_str(), path.c_str()) == 0;
}

// libretro log interface (printf-style)
static void RETRO_CALLCONV coreLog(enum retro_log_level level, const char* fmt, ...) {
    char buf[1024];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    size_t n = strlen(buf);
    while (n > 0 && (buf[n - 1] == '\n' || buf[n - 1] == '\r')) buf[--n] = '\0';
    switch (level) {
        case RETRO_LOG_DEBUG: PN_LOGD("[core] %s", buf); break;
        case RETRO_LOG_INFO: PN_LOGI("[core] %s", buf); break;
        case RETRO_LOG_WARN: PN_LOGW("[core] %s", buf); break;
        default: PN_LOGE("[core] %s", buf); break;
    }
}

// libretro perf interface: some cores call get_time_usec / get_cpu_features unconditionally.
static retro_time_t RETRO_CALLCONV perfTimeUsec() {
    using namespace std::chrono;
    return duration_cast<microseconds>(steady_clock::now().time_since_epoch()).count();
}
static uint64_t RETRO_CALLCONV perfCpuFeatures() {
#if defined(__aarch64__)
    return RETRO_SIMD_NEON | RETRO_SIMD_ASIMD;
#else
    return 0;
#endif
}
static retro_perf_tick_t RETRO_CALLCONV perfCounter() {
    using namespace std::chrono;
    return static_cast<retro_perf_tick_t>(duration_cast<nanoseconds>(steady_clock::now().time_since_epoch()).count());
}
static void RETRO_CALLCONV perfRegister(struct retro_perf_counter* c) { if (c) c->registered = true; }
static void RETRO_CALLCONV perfNoop(struct retro_perf_counter*) {}
static void RETRO_CALLCONV perfLog() {}

// ------------------------------------------------------------------------------- core symbols

struct CoreHost::CoreApi {
    void (*init)();
    void (*deinit)();
    unsigned (*apiVersion)();
    void (*getSystemInfo)(retro_system_info*);
    void (*getSystemAvInfo)(retro_system_av_info*);
    void (*setEnvironment)(retro_environment_t);
    void (*setVideoRefresh)(retro_video_refresh_t);
    void (*setAudioSample)(retro_audio_sample_t);
    void (*setAudioSampleBatch)(retro_audio_sample_batch_t);
    void (*setInputPoll)(retro_input_poll_t);
    void (*setInputState)(retro_input_state_t);
    void (*setControllerPortDevice)(unsigned, unsigned);
    void (*reset)();
    void (*run)();
    size_t (*serializeSize)();
    bool (*serialize)(void*, size_t);
    bool (*unserialize)(const void*, size_t);
    bool (*loadGame)(const retro_game_info*);
    void (*unloadGame)();
    void* (*getMemoryData)(unsigned);
    size_t (*getMemorySize)(unsigned);
};

template <typename T>
static bool resolve(void* lib, const char* name, T& out, std::string* error) {
    out = reinterpret_cast<T>(dlsym(lib, name));
    if (!out && error) *error = std::string("Core is missing symbol ") + name;
    return out != nullptr;
}

// ------------------------------------------------------------------------------- lifecycle

CoreHost::CoreHost(VideoSink* video, AudioSink* audio, HostPaths paths)
    : video_(video), audio_(audio), paths_(std::move(paths)) {
    for (auto& p : pendingPads_) p.store(0, std::memory_order_relaxed);
    pendingSamples_.reserve(2048);
    mapper_.setLayout(InputLayout::Generic);
}

CoreHost::~CoreHost() { unload(); }

bool CoreHost::loadCore(const std::string& libraryPath, std::string* error) {
    if (active_ && active_ != this) {
        if (error) *error = "Another emulator session is still running";
        return false;
    }
    library_ = dlopen(libraryPath.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!library_) {
        if (error) *error = std::string("Couldn't load core: ") + dlerror();
        return false;
    }
    libraryPath_ = libraryPath;

    api_ = new CoreApi();
    bool ok = resolve(library_, "retro_init", api_->init, error) &&
              resolve(library_, "retro_deinit", api_->deinit, error) &&
              resolve(library_, "retro_api_version", api_->apiVersion, error) &&
              resolve(library_, "retro_get_system_info", api_->getSystemInfo, error) &&
              resolve(library_, "retro_get_system_av_info", api_->getSystemAvInfo, error) &&
              resolve(library_, "retro_set_environment", api_->setEnvironment, error) &&
              resolve(library_, "retro_set_video_refresh", api_->setVideoRefresh, error) &&
              resolve(library_, "retro_set_audio_sample", api_->setAudioSample, error) &&
              resolve(library_, "retro_set_audio_sample_batch", api_->setAudioSampleBatch, error) &&
              resolve(library_, "retro_set_input_poll", api_->setInputPoll, error) &&
              resolve(library_, "retro_set_input_state", api_->setInputState, error) &&
              resolve(library_, "retro_set_controller_port_device", api_->setControllerPortDevice, error) &&
              resolve(library_, "retro_reset", api_->reset, error) &&
              resolve(library_, "retro_run", api_->run, error) &&
              resolve(library_, "retro_serialize_size", api_->serializeSize, error) &&
              resolve(library_, "retro_serialize", api_->serialize, error) &&
              resolve(library_, "retro_unserialize", api_->unserialize, error) &&
              resolve(library_, "retro_load_game", api_->loadGame, error) &&
              resolve(library_, "retro_unload_game", api_->unloadGame, error) &&
              resolve(library_, "retro_get_memory_data", api_->getMemoryData, error) &&
              resolve(library_, "retro_get_memory_size", api_->getMemorySize, error);
    if (!ok) return false;

    if (api_->apiVersion() != RETRO_API_VERSION) {
        if (error) *error = "Core uses an incompatible libretro API version";
        return false;
    }

    retro_system_info info{};
    api_->getSystemInfo(&info);
    coreName_ = info.library_name ? info.library_name : "unknown";
    coreVersion_ = info.library_version ? info.library_version : "";

    // Order matters: the environment callback must be installed before retro_init, and cores
    // register their options from inside retro_set_environment.
    active_ = this;
    api_->setEnvironment(&CoreHost::envCallback);
    api_->setVideoRefresh(&CoreHost::videoCallback);
    api_->setAudioSample(&CoreHost::audioSampleCallback);
    api_->setAudioSampleBatch(&CoreHost::audioBatchCallback);
    api_->setInputPoll(&CoreHost::inputPollCallback);
    api_->setInputState(&CoreHost::inputStateCallback);
    api_->init();
    coreInitialized_ = true;
    PN_LOGI("Loaded core %s %s", coreName_.c_str(), coreVersion_.c_str());
    return true;
}

bool CoreHost::loadGame(const std::string& romPath, std::string* error, int romFd) {
    if (!coreInitialized_) {
        if (error) *error = "Core not loaded";
        return false;
    }
    retro_system_info info{};
    api_->getSystemInfo(&info);

    romPath_ = romPath;
    retro_game_info game{};
    game.path = romPath_.c_str();
    // Cores that don't need a path get the bytes in memory (N64 ROMs are at most 64 MB).
    if (!romPath.empty() && !info.need_fullpath) {
        std::string why;
        bool read = romFd >= 0 ? readAllFromFd(romFd, romData_, &why) : readFile(romPath_, romData_);
        if (!read) {
            if (why.empty()) why = std::strerror(errno);
            PN_LOGE("Couldn't read %s (fd %d): %s", romPath_.c_str(), romFd, why.c_str());
            if (error) *error = "Couldn't read the game file (" + why + ")";
            return false;
        }
        PN_LOGI("Read %zu bytes of game data%s", romData_.size(), romFd >= 0 ? " from the open descriptor" : "");
        game.data = romData_.data();
        game.size = romData_.size();
    }

    bool ok = romPath.empty() ? api_->loadGame(nullptr) : api_->loadGame(&game);
    if (!ok) {
        if (error) *error = "The core couldn't load this game (unsupported or corrupt dump?)";
        return false;
    }
    gameLoaded_ = true;

    api_->getSystemAvInfo(&av_);
    for (unsigned port = 0; port < 4; ++port) api_->setControllerPortDevice(port, RETRO_DEVICE_JOYPAD);

    PN_LOGI("Game loaded: %ux%u (max %ux%u) @ %.3f fps, audio %.1f Hz, hw=%d",
            av_.geometry.base_width, av_.geometry.base_height, av_.geometry.max_width,
            av_.geometry.max_height, av_.timing.fps, av_.timing.sample_rate, hwRequested_ ? 1 : 0);
    video_->onGeometryChanged(av_.geometry);
    audio_->onSampleRateChanged(av_.timing.sample_rate);
    return true;
}

void CoreHost::runFrame() {
    // Snapshot input once per frame so every poll within the frame sees identical values.
    // (Determinism matters: netplay peers must feed the exact same inputs for the same frame.)
    for (unsigned p = 0; p < 4; ++p) framePads_[p] = mapper_.map(pendingPads_[p].load(std::memory_order_acquire));
    api_->run();
    flushPendingSamples();
    frameCount_++;
}

void CoreHost::reset() {
    if (gameLoaded_) api_->reset();
}

void CoreHost::unload() {
    if (gameLoaded_) {
        api_->unloadGame();
        gameLoaded_ = false;
    }
    if (coreInitialized_) {
        api_->deinit();
        coreInitialized_ = false;
    }
    // The library is intentionally not dlclose()d: several cores run static destructors or leave
    // threads behind that crash on unload. Re-dlopen()ing the same path reuses the mapping.
    delete api_;
    api_ = nullptr;
    romData_.clear();
    romData_.shrink_to_fit();
    hwRequested_ = false;
    if (active_ == this) active_ = nullptr;
}

// ---------------------------------------------------------------------------- configuration

void CoreHost::setOptionOverride(const std::string& key, const std::string& value) {
    std::lock_guard<std::mutex> lock(optionsMutex_);
    overrides_[key] = value;
    auto it = options_.find(key);
    if (it != options_.end() && it->second.value != value) {
        it->second.value = value;
        optionsDirty_ = true;
    }
}

std::string CoreHost::optionValue(const std::string& key) const {
    std::lock_guard<std::mutex> lock(optionsMutex_);
    auto it = options_.find(key);
    return it == options_.end() ? std::string() : it->second.value;
}

void CoreHost::registerOption(const char* key, const char* defaultValue, const std::vector<std::string>& allowed) {
    if (!key) return;
    Option opt;
    opt.allowed = allowed;
    opt.defaultValue = defaultValue ? defaultValue : (allowed.empty() ? "" : allowed.front());
    opt.value = opt.defaultValue;
    auto ov = overrides_.find(key);
    if (ov != overrides_.end()) {
        bool valid = allowed.empty() || std::find(allowed.begin(), allowed.end(), ov->second) != allowed.end();
        if (valid) opt.value = ov->second;
        else PN_LOGW("Option %s: '%s' isn't an allowed value, using '%s'", key, ov->second.c_str(), opt.value.c_str());
    }
    options_[key] = std::move(opt);
}

void CoreHost::setInputLayout(InputLayout layout) {
    mapper_.setLayout(layout);
    if (!descriptors_.empty()) mapper_.applyDescriptors(descriptors_);
}

void CoreHost::setPad(unsigned port, uint64_t packed) {
    if (port < 4) pendingPads_[port].store(packed, std::memory_order_release);
}

void CoreHost::notifyContextReset() {
    if (hwRequested_ && hw_.context_reset) hw_.context_reset();
}

void CoreHost::notifyContextDestroy() {
    if (hwRequested_ && hw_.context_destroy) hw_.context_destroy();
}

std::string CoreHost::takeMessage() {
    std::lock_guard<std::mutex> lock(messageMutex_);
    std::string m;
    m.swap(message_);
    return m;
}

// -------------------------------------------------------------------------------- save data

bool CoreHost::loadSaveRam(const std::string& path) {
    if (!gameLoaded_) return false;
    auto* ptr = static_cast<uint8_t*>(api_->getMemoryData(RETRO_MEMORY_SAVE_RAM));
    size_t size = api_->getMemorySize(RETRO_MEMORY_SAVE_RAM);
    if (!ptr || size == 0) return false;
    std::vector<uint8_t> data;
    bool loaded = readFile(path, data);
    if (loaded) {
        std::memcpy(ptr, data.data(), std::min(size, data.size()));
        PN_LOGI("Loaded save RAM (%zu bytes) from %s", data.size(), path.c_str());
    }
    lastSaveRamHash_ = fnv1a(ptr, size);
    return loaded;
}

bool CoreHost::flushSaveRam(const std::string& path, bool force) {
    if (!gameLoaded_ || path.empty()) return false;
    auto* ptr = static_cast<uint8_t*>(api_->getMemoryData(RETRO_MEMORY_SAVE_RAM));
    size_t size = api_->getMemorySize(RETRO_MEMORY_SAVE_RAM);
    if (!ptr || size == 0) return false;
    uint64_t hash = fnv1a(ptr, size);
    if (!force && hash == lastSaveRamHash_) return true;
    if (!writeFileAtomic(path, ptr, size)) {
        PN_LOGE("Failed to write save RAM to %s", path.c_str());
        return false;
    }
    lastSaveRamHash_ = hash;
    return true;
}

size_t CoreHost::serializeSize() const { return gameLoaded_ ? api_->serializeSize() : 0; }

bool CoreHost::serialize(std::vector<uint8_t>& out) const {
    size_t size = serializeSize();
    if (size == 0) return false;
    out.assign(size, 0);
    if (!api_->serialize(out.data(), size)) return false;
    // Some cores ask for far more room than they use (Dolphin adds 64 MB of headroom). The unused
    // tail stays zero, so drop it: smaller quick saves and re-sync transfers. unserialize() pads the
    // zeros back, so the core always gets exactly the buffer it wrote.
    size_t used = size;
    while (used > 0 && out[used - 1] == 0) --used;
    out.resize(std::min(size, (used + 4095) & ~size_t{4095}));
    return true;
}

bool CoreHost::unserialize(const uint8_t* data, size_t size) {
    if (!gameLoaded_) return false;
    const size_t expected = api_->serializeSize();
    if (size >= expected) return api_->unserialize(data, size);
    std::vector<uint8_t> padded(expected, 0); // restore the zero tail serialize() trimmed
    std::memcpy(padded.data(), data, size);
    return api_->unserialize(padded.data(), padded.size());
}

bool CoreHost::saveStateToFile(const std::string& path) const {
    std::vector<uint8_t> state;
    return serialize(state) && writeFileAtomic(path, state.data(), state.size());
}

bool CoreHost::readSaveRam(std::vector<uint8_t>& out) const {
    out.clear();
    if (!gameLoaded_) return false;
    auto* ptr = static_cast<const uint8_t*>(api_->getMemoryData(RETRO_MEMORY_SAVE_RAM));
    size_t size = api_->getMemorySize(RETRO_MEMORY_SAVE_RAM);
    if (ptr && size) out.assign(ptr, ptr + size);
    return true; // a game without battery save yields an empty (but valid) buffer
}

bool CoreHost::writeSaveRam(const uint8_t* data, size_t size) {
    if (!gameLoaded_) return false;
    auto* ptr = static_cast<uint8_t*>(api_->getMemoryData(RETRO_MEMORY_SAVE_RAM));
    size_t capacity = api_->getMemorySize(RETRO_MEMORY_SAVE_RAM);
    if (!ptr || capacity == 0) return size == 0;
    std::memset(ptr, 0, capacity);
    std::memcpy(ptr, data, std::min(size, capacity));
    lastSaveRamHash_ = fnv1a(ptr, capacity);
    return true;
}

uint64_t CoreHost::ramHash() const {
    if (!gameLoaded_) return 1;
    auto* ram = static_cast<const uint8_t*>(api_->getMemoryData(RETRO_MEMORY_SYSTEM_RAM));
    size_t size = api_->getMemorySize(RETRO_MEMORY_SYSTEM_RAM);
    uint64_t h = 1469598103934665603ULL;
    if (ram && size >= 64) {
        // Sample one 8-byte word in every 32 bytes: a quarter of RAM, ~1 ms for 8 MB on a phone.
        // A real desync spreads through game state quickly, so sampling catches it within seconds.
        for (size_t i = 0; i + 8 <= size; i += 32) {
            uint64_t w;
            std::memcpy(&w, ram + i, 8);
            h = (h ^ w) * 1099511628211ULL;
        }
    } else {
        // Core doesn't expose system RAM: fall back to hashing a full save state (slower).
        std::vector<uint8_t> state;
        if (serialize(state)) h = fnv1a(state.data(), state.size());
    }
    return h == 0 ? 1 : h;
}

bool CoreHost::loadStateFromFile(const std::string& path) {
    std::vector<uint8_t> state;
    return readFile(path, state) && unserialize(state.data(), state.size());
}

// ---------------------------------------------------------------------- libretro callbacks

bool CoreHost::envCallback(unsigned cmd, void* data) {
    return active_ ? active_->handleEnvironment(cmd, data) : false;
}

void CoreHost::videoCallback(const void* data, unsigned w, unsigned h, size_t pitch) {
    if (active_) active_->video_->onVideoFrame(data, w, h, pitch);
}

void CoreHost::audioSampleCallback(int16_t left, int16_t right) {
    if (!active_) return;
    active_->pendingSamples_.push_back(left);
    active_->pendingSamples_.push_back(right);
    if (active_->pendingSamples_.size() >= 2048) active_->flushPendingSamples();
}

size_t CoreHost::audioBatchCallback(const int16_t* data, size_t frames) {
    if (!active_) return frames;
    active_->flushPendingSamples();
    active_->audio_->onAudio(data, frames);
    return frames;
}

void CoreHost::flushPendingSamples() {
    if (pendingSamples_.empty()) return;
    audio_->onAudio(pendingSamples_.data(), pendingSamples_.size() / 2);
    pendingSamples_.clear();
}

void CoreHost::inputPollCallback() {
    // Input is snapshotted in runFrame(); nothing to do here.
}

int16_t CoreHost::inputStateCallback(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (!active_ || port >= 4) return 0;
    const RetroPadState& p = active_->framePads_[port];
    switch (device & RETRO_DEVICE_MASK) {
        case RETRO_DEVICE_JOYPAD:
            if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return static_cast<int16_t>(p.joypad);
            return id < 16 ? static_cast<int16_t>((p.joypad >> id) & 1u) : 0;
        case RETRO_DEVICE_ANALOG:
            if (index == RETRO_DEVICE_INDEX_ANALOG_LEFT) return id == RETRO_DEVICE_ID_ANALOG_X ? p.lx : p.ly;
            if (index == RETRO_DEVICE_INDEX_ANALOG_RIGHT) return id == RETRO_DEVICE_ID_ANALOG_X ? p.rx : p.ry;
            if (index == RETRO_DEVICE_INDEX_ANALOG_BUTTON) {
                if (id == RETRO_DEVICE_ID_JOYPAD_L2) return p.l2;
                if (id == RETRO_DEVICE_ID_JOYPAD_R2) return p.r2;
                return (id < 16 && ((p.joypad >> id) & 1u)) ? 0x7FFF : 0;
            }
            return 0;
        default:
            return 0;
    }
}

uintptr_t CoreHost::hwGetFramebuffer() { return active_ ? active_->video_->currentFramebuffer() : 0; }

retro_proc_address_t CoreHost::hwGetProcAddress(const char* sym) {
    return active_ ? active_->video_->procAddress(sym) : nullptr;
}

// ------------------------------------------------------------------------------ environment

bool CoreHost::handleEnvironment(unsigned cmd, void* data) {
    switch (cmd) {
        // ---- paths ----
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        case RETRO_ENVIRONMENT_GET_CORE_ASSETS_DIRECTORY:
            *static_cast<const char**>(data) = paths_.systemDir.c_str();
            return true;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            *static_cast<const char**>(data) = paths_.saveDir.c_str();
            return true;
        case RETRO_ENVIRONMENT_GET_LIBRETRO_PATH:
            *static_cast<const char**>(data) = libraryPath_.c_str();
            return true;

        // ---- video ----
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: {
            auto fmt = *static_cast<const retro_pixel_format*>(data);
            if (fmt > RETRO_PIXEL_FORMAT_RGB565) return false;
            pixelFormat_ = fmt;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_HW_RENDER: {
            auto* cb = static_cast<retro_hw_render_callback*>(data);
            if (!video_->acceptHwRender(*cb)) {
                PN_LOGW("Refused HW context type %d", cb->context_type);
                return false;
            }
            cb->get_current_framebuffer = &CoreHost::hwGetFramebuffer;
            cb->get_proc_address = &CoreHost::hwGetProcAddress;
            hw_ = *cb;
            hwRequested_ = true;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
            *static_cast<unsigned*>(data) = preferredHw_;
            return true;
        case RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE:
            return video_->setContextNegotiation(static_cast<const retro_hw_render_context_negotiation_interface*>(data));
        case RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE: {
            const retro_hw_render_interface* iface = video_->hwRenderInterface();
            if (!iface) return false;
            *static_cast<const retro_hw_render_interface**>(data) = iface;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_HW_SHARED_CONTEXT:
            return true; // we only have one context; the core owns it while running
        case RETRO_ENVIRONMENT_GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT:
            return false;
        case RETRO_ENVIRONMENT_SET_GEOMETRY:
            av_.geometry = *static_cast<const retro_game_geometry*>(data);
            video_->onGeometryChanged(av_.geometry);
            return true;
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:
            av_ = *static_cast<const retro_system_av_info*>(data);
            video_->onGeometryChanged(av_.geometry);
            audio_->onSampleRateChanged(av_.timing.sample_rate);
            return true;
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
            *static_cast<bool*>(data) = true;
            return true;
        case RETRO_ENVIRONMENT_SET_ROTATION:
            return *static_cast<const unsigned*>(data) == 0;
        case RETRO_ENVIRONMENT_GET_OVERSCAN:
            *static_cast<bool*>(data) = false;
            return true;
        case RETRO_ENVIRONMENT_GET_TARGET_REFRESH_RATE:
            *static_cast<float*>(data) = 60.0f;
            return true;
        case RETRO_ENVIRONMENT_GET_AUDIO_VIDEO_ENABLE:
            if (data) *static_cast<int*>(data) = 1 | 2; // video + audio
            return true;

        // ---- options ----
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
            *static_cast<unsigned*>(data) = 2;
            return true;
        case RETRO_ENVIRONMENT_SET_VARIABLES: {
            std::lock_guard<std::mutex> lock(optionsMutex_);
            for (auto* v = static_cast<const retro_variable*>(data); v && v->key; ++v) {
                // Legacy format: "Description; first|second|third" (first = default)
                std::vector<std::string> allowed;
                std::string spec = v->value ? v->value : "";
                auto semi = spec.find("; ");
                std::string list = semi == std::string::npos ? std::string() : spec.substr(semi + 2);
                size_t start = 0;
                while (start <= list.size() && !list.empty()) {
                    size_t bar = list.find('|', start);
                    allowed.push_back(list.substr(start, bar == std::string::npos ? std::string::npos : bar - start));
                    if (bar == std::string::npos) break;
                    start = bar + 1;
                }
                registerOption(v->key, nullptr, allowed);
            }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL: {
            const retro_core_option_definition* defs = cmd == RETRO_ENVIRONMENT_SET_CORE_OPTIONS
                ? static_cast<const retro_core_option_definition*>(data)
                : static_cast<const retro_core_options_intl*>(data)->us;
            std::lock_guard<std::mutex> lock(optionsMutex_);
            for (auto* d = defs; d && d->key; ++d) {
                std::vector<std::string> allowed;
                for (const auto& val : d->values) { if (!val.value) break; allowed.emplace_back(val.value); }
                registerOption(d->key, d->default_value, allowed);
            }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL: {
            const retro_core_options_v2* opts = cmd == RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2
                ? static_cast<const retro_core_options_v2*>(data)
                : static_cast<const retro_core_options_v2_intl*>(data)->us;
            std::lock_guard<std::mutex> lock(optionsMutex_);
            for (auto* d = opts ? opts->definitions : nullptr; d && d->key; ++d) {
                std::vector<std::string> allowed;
                for (const auto& val : d->values) { if (!val.value) break; allowed.emplace_back(val.value); }
                registerOption(d->key, d->default_value, allowed);
            }
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            auto* var = static_cast<retro_variable*>(data);
            std::lock_guard<std::mutex> lock(optionsMutex_);
            auto it = var && var->key ? options_.find(var->key) : options_.end();
            if (it == options_.end()) { if (var) var->value = nullptr; return false; }
            var->value = it->second.value.c_str(); // stable: std::map nodes don't move
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: {
            std::lock_guard<std::mutex> lock(optionsMutex_);
            *static_cast<bool*>(data) = optionsDirty_;
            optionsDirty_ = false;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_VARIABLE: {
            if (!data) return true; // capability query
            auto* var = static_cast<const retro_variable*>(data);
            std::lock_guard<std::mutex> lock(optionsMutex_);
            auto it = var->key ? options_.find(var->key) : options_.end();
            if (it == options_.end() || !var->value) return false;
            it->second.value = var->value;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_UPDATE_DISPLAY_CALLBACK:
            return true;

        // ---- input ----
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS: {
            descriptors_.clear();
            for (auto* d = static_cast<const retro_input_descriptor*>(data); d && d->description; ++d) {
                descriptors_.push_back({d->port, d->device, d->index, d->id, d->description});
                if (d->port == 0) PN_LOGI("input: dev=%u idx=%u id=%u '%s'", d->device, d->index, d->id, d->description);
            }
            int remapped = mapper_.applyDescriptors(descriptors_);
            PN_LOGI("Input descriptors: %zu, remapped %d buttons from labels", descriptors_.size(), remapped);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
            return true;
        case RETRO_ENVIRONMENT_GET_INPUT_DEVICE_CAPABILITIES:
            *static_cast<uint64_t*>(data) = (1ULL << RETRO_DEVICE_JOYPAD) | (1ULL << RETRO_DEVICE_ANALOG);
            return true;
        case RETRO_ENVIRONMENT_GET_INPUT_MAX_USERS:
            *static_cast<unsigned*>(data) = 4;
            return true;
        case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
        case RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK:
            return true;
        case RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE:
            return false; // TODO(controls module): forward rumble to the gamepad / vibrator

        // ---- services ----
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
            static_cast<retro_log_callback*>(data)->log = &coreLog;
            return true;
        case RETRO_ENVIRONMENT_GET_PERF_INTERFACE: {
            auto* perf = static_cast<retro_perf_callback*>(data);
            perf->get_time_usec = &perfTimeUsec;
            perf->get_cpu_features = &perfCpuFeatures;
            perf->get_perf_counter = &perfCounter;
            perf->perf_register = &perfRegister;
            perf->perf_start = &perfNoop;
            perf->perf_stop = &perfNoop;
            perf->perf_log = &perfLog;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_LANGUAGE:
            *static_cast<unsigned*>(data) = RETRO_LANGUAGE_ENGLISH;
            return true;
        case RETRO_ENVIRONMENT_GET_USERNAME:
            *static_cast<const char**>(data) = "Player";
            return true;
        case RETRO_ENVIRONMENT_GET_JIT_CAPABLE:
            *static_cast<bool*>(data) = true;
            return true;
        case RETRO_ENVIRONMENT_GET_FASTFORWARDING:
            *static_cast<bool*>(data) = false;
            return true;
        case RETRO_ENVIRONMENT_GET_THROTTLE_STATE: {
            auto* t = static_cast<retro_throttle_state*>(data);
            t->mode = RETRO_THROTTLE_NONE;
            t->rate = static_cast<float>(av_.timing.fps > 0 ? av_.timing.fps : 60.0);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_SAVESTATE_CONTEXT:
            // TODO(netplay rollback): report RUNAHEAD_SAME_INSTANCE during re-simulation.
            *static_cast<int*>(data) = RETRO_SAVESTATE_CONTEXT_NORMAL;
            return true;
        case RETRO_ENVIRONMENT_GET_MESSAGE_INTERFACE_VERSION:
            *static_cast<unsigned*>(data) = 1;
            return true;
        case RETRO_ENVIRONMENT_SET_MESSAGE: {
            auto* m = static_cast<const retro_message*>(data);
            if (m && m->msg) { std::lock_guard<std::mutex> lock(messageMutex_); message_ = m->msg; }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_MESSAGE_EXT: {
            auto* m = static_cast<const retro_message_ext*>(data);
            if (m && m->msg) {
                PN_LOGI("[core message] %s", m->msg);
                if (m->target != RETRO_MESSAGE_TARGET_LOG) { std::lock_guard<std::mutex> lock(messageMutex_); message_ = m->msg; }
            }
            return true;
        }
        case RETRO_ENVIRONMENT_SHUTDOWN:
            shutdownRequested_ = true;
            return true;

        // ---- accepted, nothing to do ----
        case RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL:
        case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
        case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
        case RETRO_ENVIRONMENT_SET_SERIALIZATION_QUIRKS:
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
        case RETRO_ENVIRONMENT_SET_SUBSYSTEM_INFO:
        case RETRO_ENVIRONMENT_SET_CONTENT_INFO_OVERRIDE:
        case RETRO_ENVIRONMENT_SET_MINIMUM_AUDIO_LATENCY:
        case RETRO_ENVIRONMENT_SET_PROC_ADDRESS_CALLBACK:
        case RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE:
        case RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE:
            return true;

        default:
            if (unhandledLogged_.insert(cmd).second) {
                PN_LOGD("Unhandled environment cmd %u (%u%s)", cmd, cmd & 0xFFFF,
                        (cmd & RETRO_ENVIRONMENT_EXPERIMENTAL) ? ", experimental" : "");
            }
            return false;
    }
}

} // namespace pn
