// Desktop (Linux/macOS) tests for the platform-independent libretro host.
// Runs the real CoreHost + InputMapper against the bundled test core, no Android needed.
//
//   ./app/src/test/native/run.sh
//
// What's covered: core loading + option overrides, video/audio callbacks, input mapping
// (including Mupen-style descriptor relabeling), save RAM persistence across a core re-init,
// and deterministic save-state round trips (the primitive netplay rollback depends on).

#include <cstdio>
#include <fcntl.h>
#include <unistd.h>
#include <cstdlib>
#include <string>
#include <vector>

#include "../../main/cpp/core/core_host.h"

bool pn_verbose_logging = false;

using namespace pn;

static int failures = 0;
#define CHECK(cond) do { if (!(cond)) { std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); failures++; } } while (0)

struct RecordingVideo : VideoSink {
    int frames = 0;
    unsigned lastW = 0, lastH = 0;
    uint64_t lastHash = 0;
    bool acceptHwRender(const retro_hw_render_callback&) override { return false; }
    uintptr_t currentFramebuffer() override { return 0; }
    retro_proc_address_t procAddress(const char*) override { return nullptr; }
    void onVideoFrame(const void* data, unsigned w, unsigned h, size_t pitch) override {
        frames++;
        lastW = w; lastH = h;
        if (data) lastHash = fnv1a(static_cast<const uint8_t*>(data), pitch * h);
    }
    void onGeometryChanged(const retro_game_geometry&) override {}
};

struct RecordingAudio : AudioSink {
    size_t frames = 0;
    int peak = 0;
    double rate = 0;
    void onAudio(const int16_t* s, size_t n) override {
        frames += n;
        for (size_t i = 0; i < n * 2; ++i) peak = std::max(peak, std::abs(static_cast<int>(s[i])));
    }
    void onSampleRateChanged(double r) override { rate = r; }
};

/** Packs a PadState exactly like dev.partynight.protocol.PadState.pack(). */
static uint64_t pad(uint16_t buttons, int8_t sx = 0, int8_t sy = 0) {
    return uint64_t(buttons) | (uint64_t(uint8_t(sx)) << 16) | (uint64_t(uint8_t(sy)) << 24);
}

static void testInputMapperLayouts() {
    InputMapper m;
    m.setLayout(InputLayout::N64);
    // Labels as reported by Mupen64Plus-Next (checked against the real Android build's strings).
    std::vector<InputDescriptor> mupen = {
        {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_B, "A Button"},
        {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_Y, "B Button"},
        {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_L2, "Z Trigger"},
        {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_L, "L Shoulder"},
        {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_R, "R Shoulder"},
        {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_X, "C-Up"},   // only valid with "C Buttons Mode"
        {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_START, "Start"},
    };
    CHECK(m.applyDescriptors(mupen) == 0);                      // defaults already match
    CHECK(m.retroIdFor(BTN_A) == RETRO_DEVICE_ID_JOYPAD_B);
    CHECK(m.retroIdFor(BTN_C_UP) == -1);                         // C stays on the right stick

    RetroPadState s = m.map(pad((1 << BTN_A) | (1 << BTN_C_UP), 127, 127));
    CHECK(s.joypad == (1 << RETRO_DEVICE_ID_JOYPAD_B));
    CHECK(s.lx == 0x7FFF && s.ly == -0x7FFF);                    // up on our stick = negative libretro Y
    CHECK(s.ry == -0x7FFF && s.rx == 0);                         // C-Up = right stick up

    // A core that labels things differently gets remapped from its descriptors.
    m.setLayout(InputLayout::GameCube);
    std::vector<InputDescriptor> gc = {{0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_B, "A"},
                                       {0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_A, "B"}};
    CHECK(m.applyDescriptors(gc) == 2);
    CHECK(m.retroIdFor(BTN_A) == RETRO_DEVICE_ID_JOYPAD_B);
    CHECK(normalizeLabel("  D-Pad   Up ") == "dpad up");
}

static void testFullSession(const std::string& corePath, const std::string& dir) {
    const std::string srm = dir + "/test.srm";
    std::remove(srm.c_str());

    for (int boot = 1; boot <= 2; ++boot) {
        RecordingVideo video;
        RecordingAudio audio;
        CoreHost host(&video, &audio, {dir, dir});
        host.setOptionOverride("pntest_tone", boot == 1 ? "on" : "off");
        std::string err;
        CHECK(host.loadCore(corePath, &err));
        if (!err.empty()) { std::fprintf(stderr, "%s\n", err.c_str()); return; }
        CHECK(host.coreName() == "Party Night Test Core");
        CHECK(host.loadGame("", &err));
        host.setInputLayout(InputLayout::Generic);
        host.loadSaveRam(srm);
        CHECK(audio.rate == 48000.0);
        CHECK(host.optionValue("pntest_tone") == (boot == 1 ? "on" : "off"));

        // Hold A on port 2 and push its stick right: tone plays only when the option is on.
        host.setPad(2, pad(1 << BTN_A, 127, 0));
        for (int i = 0; i < 120; ++i) host.runFrame();
        CHECK(video.frames == 120);
        CHECK(video.lastW == 320 && video.lastH == 240);
        CHECK(audio.frames == 120 * 800);
        CHECK(boot == 1 ? audio.peak > 1000 : audio.peak == 0);

        // Save RAM boot counter persists across sessions (and a core deinit/re-init).
        CHECK(host.flushSaveRam(srm, true));
        auto* counter = std::fopen(srm.c_str(), "rb");
        CHECK(counter != nullptr);
        if (counter) { CHECK(std::fgetc(counter) == boot); std::fclose(counter); }

        if (boot == 2) {
            // Determinism: save, play 90 scripted frames, rewind, replay them -> identical output.
            std::vector<uint8_t> state;
            CHECK(host.serialize(state));
            // The unused zero tail is trimmed (the core asked for 64 KB of headroom)...
            CHECK(state.size() < host.serializeSize());
            CHECK(state.size() % 4096 == 0 || state.size() == host.serializeSize());
            auto script = [&](int i) { host.setPad(0, pad(i % 7 == 0 ? (1 << BTN_B) : 0, int8_t(i * 3), int8_t(-i))); };
            std::vector<uint64_t> first, second;
            for (int i = 0; i < 90; ++i) { script(i); host.runFrame(); first.push_back(video.lastHash); }
            CHECK(host.unserialize(state.data(), state.size()));
            for (int i = 0; i < 90; ++i) { script(i); host.runFrame(); second.push_back(video.lastHash); }
            CHECK(first == second);
            CHECK(first.front() != first.back()); // and the frames actually changed

            // Netplay primitives: RAM fingerprint follows the state; save RAM can be replaced.
            const uint64_t h1 = host.ramHash();
            CHECK(h1 != 0);
            CHECK(host.unserialize(state.data(), state.size()));
            CHECK(host.ramHash() != h1 || first.front() == first.back());
            CHECK(host.unserialize(state.data(), state.size()));
            const uint64_t atSave = host.ramHash();
            host.runFrame();
            CHECK(host.unserialize(state.data(), state.size()));
            CHECK(host.ramHash() == atSave); // same state -> same hash, every time

            std::vector<uint8_t> sram;
            CHECK(host.readSaveRam(sram) && sram.size() == 64);
            std::vector<uint8_t> hostSave(64, 0x5A);
            CHECK(host.writeSaveRam(hostSave.data(), hostSave.size()));
            CHECK(host.readSaveRam(sram) && sram == hostSave);

            const std::string st = dir + "/slot1.state";
            CHECK(host.saveStateToFile(st));
            host.runFrame();
            CHECK(host.loadStateFromFile(st));
        }
        host.unload();
    }
}

static void testReadFromDescriptor(const std::string& dir) {
    // Regular file, read through an fd whose offset was already moved: pread must ignore it.
    const std::string path = dir + "/rom.bin";
    std::vector<uint8_t> data(300000);
    for (size_t i = 0; i < data.size(); ++i) data[i] = static_cast<uint8_t>(i * 13);
    FILE* f = std::fopen(path.c_str(), "wb");
    std::fwrite(data.data(), 1, data.size(), f);
    std::fclose(f);
    int fd = open(path.c_str(), O_RDONLY);
    lseek(fd, 1234, SEEK_SET);
    std::vector<uint8_t> out;
    std::string err;
    CHECK(readAllFromFd(fd, out, &err) && out == data);
    close(fd);

    // Pipe (what streaming document providers hand out).
    int p[2];
    CHECK(pipe(p) == 0);
    if (fork() == 0) { ssize_t w = write(p[1], data.data(), 60000); (void)w; _exit(0); }
    close(p[1]);
    CHECK(readAllFromFd(p[0], out, &err) && out.size() == 60000 && std::equal(out.begin(), out.end(), data.begin()));
    close(p[0]);

    CHECK(!readAllFromFd(-1, out, &err) && !err.empty());
}

/** Samsung case: the path can't be opened, but the descriptor we already hold can be read. */
static void testUnreadablePathWithValidDescriptor(const std::string& corePath, const std::string& dir) {
    const std::string real = dir + "/real.pntest";
    FILE* f = std::fopen(real.c_str(), "wb");
    std::fputs("rom bytes", f);
    std::fclose(f);
    int fd = open(real.c_str(), O_RDONLY);

    RecordingVideo video;
    RecordingAudio audio;
    CoreHost host(&video, &audio, {dir, dir});
    std::string err;
    CHECK(host.loadCore(corePath, &err));
    CHECK(host.loadGame(dir + "/no-permission/Mario Party.pntest", &err, fd));
    host.unload();

    CoreHost host2(&video, &audio, {dir, dir});
    CHECK(host2.loadCore(corePath, &err));
    CHECK(!host2.loadGame(dir + "/no-permission/Mario Party.pntest", &err, -1)); // old behaviour fails
    CHECK(err.find("Couldn't read the game file") != std::string::npos);
    host2.unload();
    close(fd);
}

int main(int argc, char** argv) {
    if (argc < 3) {
        std::fprintf(stderr, "usage: host_test <path/to/test_core.so> <scratch dir>\n");
        return 2;
    }
    testInputMapperLayouts();
    testFullSession(argv[1], argv[2]);
    testReadFromDescriptor(argv[2]);
    testUnreadablePathWithValidDescriptor(argv[1], argv[2]);
    if (failures == 0) std::printf("All native host tests passed\n");
    return failures == 0 ? 0 : 1;
}
