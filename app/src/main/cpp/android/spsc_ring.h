#pragma once
// Lock-free single-producer/single-consumer ring buffer.
// Producer: emulation thread (core audio). Consumer: Oboe's real-time audio callback.
// The audio callback must never block or allocate, hence no mutexes here.

#include <algorithm>
#include <atomic>
#include <cstddef>
#include <vector>

namespace pn {

template <typename T>
class SpscRing {
public:
    explicit SpscRing(size_t minCapacity = 0) { reset(minCapacity); }

    /** Not thread-safe: call only while neither side is active. */
    void reset(size_t minCapacity) {
        size_t cap = 1;
        while (cap < minCapacity) cap <<= 1;
        buffer_.assign(cap, T{});
        mask_ = cap - 1;
        head_.store(0, std::memory_order_relaxed);
        tail_.store(0, std::memory_order_relaxed);
    }

    size_t capacity() const { return buffer_.size(); }
    size_t size() const { return head_.load(std::memory_order_acquire) - tail_.load(std::memory_order_acquire); }

    size_t write(const T* data, size_t count) {
        const size_t head = head_.load(std::memory_order_relaxed);
        const size_t tail = tail_.load(std::memory_order_acquire);
        const size_t n = std::min(count, capacity() - (head - tail));
        for (size_t i = 0; i < n; ++i) buffer_[(head + i) & mask_] = data[i];
        head_.store(head + n, std::memory_order_release);
        return n;
    }

    size_t read(T* out, size_t count) {
        const size_t tail = tail_.load(std::memory_order_relaxed);
        const size_t head = head_.load(std::memory_order_acquire);
        const size_t n = std::min(count, head - tail);
        for (size_t i = 0; i < n; ++i) out[i] = buffer_[(tail + i) & mask_];
        tail_.store(tail + n, std::memory_order_release);
        return n;
    }

private:
    std::vector<T> buffer_;
    size_t mask_ = 0;
    alignas(64) std::atomic<size_t> head_{0};
    alignas(64) std::atomic<size_t> tail_{0};
};

} // namespace pn
