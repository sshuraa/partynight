#include "audio_output.h"

#include <chrono>
#include <cstring>
#include <thread>

#include "../core/log.h"

namespace pn {

bool AudioOutput::open(double sampleRate) {
    close();
    std::lock_guard<std::mutex> lock(mutex_);
    sampleRate_ = sampleRate > 0 ? sampleRate : 48000.0;
    const int rate = static_cast<int>(sampleRate_ + 0.5);

    // ~250 ms of capacity, keep ~50 ms queued (latency vs. underrun safety).
    ring_.reset(static_cast<size_t>(rate / 4) * 2);
    targetFillSamples_ = static_cast<size_t>(rate / 20) * 2;

    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::I16)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(rate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setUsage(oboe::Usage::Game)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);

    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK) {
        PN_LOGE("Oboe open failed: %s", oboe::convertToText(result));
        stream_.reset();
        return false;
    }
    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        PN_LOGE("Oboe start failed: %s", oboe::convertToText(result));
        stream_->close();
        stream_.reset();
        return false;
    }
    running_ = true;
    paused_ = false;
    PN_LOGI("Audio: core %d Hz -> device %d Hz, burst %d frames", rate, stream_->getSampleRate(),
            stream_->getFramesPerBurst());
    return true;
}

void AudioOutput::close() {
    std::lock_guard<std::mutex> lock(mutex_);
    running_ = false;
    if (stream_) {
        stream_->stop();
        stream_->close();
        stream_.reset();
    }
}

void AudioOutput::setPaused(bool paused) {
    if (paused_.exchange(paused) == paused) return;
    std::lock_guard<std::mutex> lock(mutex_);
    if (!stream_) return;
    if (paused) stream_->requestPause();
    else stream_->requestStart();
}

void AudioOutput::write(const int16_t* stereo, size_t frames) {
    if (!running_.load() || paused_.load()) return;
    using clock = std::chrono::steady_clock;
    const auto deadline = clock::now() + std::chrono::milliseconds(100);
    const size_t total = frames * 2;
    size_t done = 0;
    while (done < total) {
        if (ring_.size() <= targetFillSamples_) {
            done += ring_.write(stereo + done, total - done);
            if (done >= total) break;
        }
        if (clock::now() >= deadline || !running_.load()) break; // stalled device: drop, don't hang
        std::this_thread::sleep_for(std::chrono::microseconds(500));
    }
}

void AudioOutput::maybeRestart() {
    if (!needsRestart_.exchange(false)) return;
    PN_LOGI("Audio device changed, reopening stream");
    open(sampleRate_);
}

oboe::DataCallbackResult AudioOutput::onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) {
    auto* out = static_cast<int16_t*>(audioData);
    const size_t wanted = static_cast<size_t>(numFrames) * 2;
    const size_t got = ring_.read(out, wanted);
    if (got < wanted) std::memset(out + got, 0, (wanted - got) * sizeof(int16_t)); // underrun: silence
    return oboe::DataCallbackResult::Continue;
}

void AudioOutput::onErrorAfterClose(oboe::AudioStream*, oboe::Result error) {
    PN_LOGW("Audio stream closed: %s", oboe::convertToText(error));
    running_ = false;
    if (error == oboe::Result::ErrorDisconnected) needsRestart_ = true;
}

} // namespace pn
