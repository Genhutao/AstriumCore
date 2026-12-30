#pragma once

#include <chrono>
#include <thread>

#ifdef _WIN32
#include <windows.h>
#endif

namespace mc::host {

// Wait for the same monotonic deadlines as the tick loop. A single private
// high-resolution timer avoids changing system-wide timer resolution or
// spinning a CPU core. Older Windows systems can use the standard fallback.
class TickPacer {
    using Clock = std::chrono::steady_clock;
#if defined(_WIN32) && defined(CREATE_WAITABLE_TIMER_HIGH_RESOLUTION)
    HANDLE timer_ = CreateWaitableTimerExW(nullptr, nullptr, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION,
                                         TIMER_MODIFY_STATE | SYNCHRONIZE);
#endif

public:
    TickPacer() = default;
    TickPacer(const TickPacer&) = delete;
    TickPacer& operator=(const TickPacer&) = delete;

    ~TickPacer() {
#if defined(_WIN32) && defined(CREATE_WAITABLE_TIMER_HIGH_RESOLUTION)
        if (timer_) CloseHandle(timer_);
#endif
    }

    bool high_resolution() const noexcept {
#if defined(_WIN32) && defined(CREATE_WAITABLE_TIMER_HIGH_RESOLUTION)
        return timer_ != nullptr;
#else
        return false;
#endif
    }

    void wait_until(Clock::time_point deadline) {
#if defined(_WIN32) && defined(CREATE_WAITABLE_TIMER_HIGH_RESOLUTION)
        if (timer_) {
            using Units = std::chrono::duration<LONGLONG, std::ratio<1, 10000000>>;
            const auto remaining = deadline - Clock::now();
            if (remaining <= Clock::duration::zero()) return;
            LARGE_INTEGER due{};
            due.QuadPart = -std::chrono::ceil<Units>(remaining).count();
            if (SetWaitableTimer(timer_, &due, 0, nullptr, nullptr, FALSE) &&
                WaitForSingleObject(timer_, INFINITE) == WAIT_OBJECT_0) return;
            CloseHandle(timer_);
            timer_ = nullptr;
        }
#endif
        std::this_thread::sleep_until(deadline);
    }
};

} // namespace mc::host
