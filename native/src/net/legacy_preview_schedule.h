#pragma once

#include <algorithm>
#include <chrono>
#include <cmath>

namespace mc::net::legacy340 {

// Bounds saved-terrain work independently of incoming movement packet frequency.
// Each connection can have at most one batch awaiting acknowledgement.
class TerrainSchedule {
public:
    using Clock = std::chrono::steady_clock;
    static constexpr int max_chunks = 8;
    static constexpr auto tick = std::chrono::milliseconds{50};

    void sent(Clock::time_point now) noexcept {
        last_ = now;
        due_ = now + tick;
    }

    bool acknowledge(float requested) noexcept {
        if (!std::isfinite(requested) || requested <= 0) return false;
        // Fractional rates still allow a complete chunk. Space batches out
        // to respect the requested average, measured from the send time.
        const double rate = std::clamp(static_cast<double>(requested), 0.01,
                                       static_cast<double>(max_chunks));
        quota_ = static_cast<int>(std::ceil(rate));
        due_ = last_ + std::chrono::ceil<std::chrono::milliseconds>(tick * (quota_ / rate));
        return true;
    }

    int quota() const noexcept { return quota_; }
    bool ready(Clock::time_point now) const noexcept { return now >= due_; }

    int wait_ms(Clock::time_point now, int idle_ms) const noexcept {
        if (idle_ms <= 1) return idle_ms;
        // Allow I/O and shutdown checks even under a very small chunk rate.
        using Ms = std::chrono::milliseconds;
        const auto wait = std::chrono::ceil<Ms>(due_ - now);
        return static_cast<int>(std::clamp(wait, Ms{1}, Ms{idle_ms}).count());
    }

private:
    Clock::time_point last_{};
    Clock::time_point due_{};
    int quota_ = max_chunks;
};

}  // namespace mc::net::legacy340
