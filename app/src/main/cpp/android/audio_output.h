#pragma once
// Oboe audio output fed from the core's sample stream.
//
// Pacing: write() blocks while the buffer holds more than ~50 ms of audio, so the emulator runs
// exactly as fast as the audio device consumes samples (no drift, no crackle). Oboe resamples from
// the core's rate (e.g. 44.1/32 kHz) to the device's native rate.

#include <oboe/Oboe.h>

#include <atomic>
#include <memory>
#include <mutex>

#include "spsc_ring.h"

namespace pn {

class AudioOutput : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    ~AudioOutput() override { close(); }

    bool open(double sampleRate);
    void close();
    void setPaused(bool paused);
    /** Interleaved stereo. Blocks briefly when the buffer is full; drops audio if not running. */
    void write(const int16_t* stereo, size_t frames);
    /** True when audio is driving frame pacing; otherwise the runtime uses a timer. */
    bool isPacing() const { return running_.load() && !paused_.load(); }
    /** Re-open after a device change (headphones, Bluetooth). Call from the emulation thread. */
    void maybeRestart();

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    std::mutex mutex_;
    std::shared_ptr<oboe::AudioStream> stream_;
    SpscRing<int16_t> ring_;
    std::atomic<bool> running_{false};
    std::atomic<bool> paused_{false};
    std::atomic<bool> needsRestart_{false};
    double sampleRate_ = 0;
    size_t targetFillSamples_ = 0;
};

} // namespace pn
