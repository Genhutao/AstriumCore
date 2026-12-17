#include "tick_control.h"

#include <atomic>

namespace mcchajian::host::tickctl {
namespace {

std::atomic<bool> g_frozen{false};
std::atomic<int> g_rate{20};
std::atomic<int> g_sprint_remaining{0};
std::atomic<int> g_pending_steps{0};

constexpr int kMinRate = 1;
constexpr int kMaxRate = 10000;
constexpr int kMaxSprintTicks = 1000000;
constexpr int kMaxPendingSteps = 1000000;

int clamp_rate(int value) {
    if (value < kMinRate) return kMinRate;
    if (value > kMaxRate) return kMaxRate;
    return value;
}

} // namespace

Snapshot snapshot() {
    Snapshot s{};
    s.frozen = g_frozen.load(std::memory_order_acquire);
    s.rate = g_rate.load(std::memory_order_relaxed);
    s.sprint_remaining = g_sprint_remaining.load(std::memory_order_relaxed);
    s.pending_steps = g_pending_steps.load(std::memory_order_relaxed);
    return s;
}

bool frozen() {
    return g_frozen.load(std::memory_order_acquire);
}

int rate() {
    return g_rate.load(std::memory_order_relaxed);
}

int sprint_remaining() {
    return g_sprint_remaining.load(std::memory_order_relaxed);
}

int pending_steps() {
    return g_pending_steps.load(std::memory_order_relaxed);
}

void set_frozen(bool value) {
    g_frozen.store(value, std::memory_order_release);
    if (!value) {
        // 解冻：清掉未执行的单步欠账与冲刺（避免解冻后瞬间爆发）。
        g_pending_steps.store(0, std::memory_order_relaxed);
        g_sprint_remaining.store(0, std::memory_order_relaxed);
    }
}

void set_rate(int value) {
    g_rate.store(clamp_rate(value), std::memory_order_relaxed);
}

void sprint(int ticks) {
    if (ticks <= 0 || frozen()) return;
    const int clamped = ticks > kMaxSprintTicks ? kMaxSprintTicks : ticks;
    g_sprint_remaining.store(clamped, std::memory_order_relaxed);
}

void step(int ticks) {
    if (ticks <= 0) return;
    int cur = g_pending_steps.load(std::memory_order_relaxed);
    const int next = (cur > kMaxPendingSteps - ticks) ? kMaxPendingSteps : cur + ticks;
    g_pending_steps.store(next, std::memory_order_relaxed);
}

bool should_run_world_tick() {
    return !g_frozen.load(std::memory_order_acquire) ||
           g_pending_steps.load(std::memory_order_relaxed) > 0;
}

void note_world_tick_done() {
    if (g_frozen.load(std::memory_order_acquire)) {
        int pending = g_pending_steps.load(std::memory_order_relaxed);
        while (pending > 0) {
            if (g_pending_steps.compare_exchange_weak(pending, pending - 1,
                                                      std::memory_order_relaxed)) {
                break;
            }
        }
    }
    int sprint = g_sprint_remaining.load(std::memory_order_relaxed);
    while (sprint > 0) {
        if (g_sprint_remaining.compare_exchange_weak(sprint, sprint - 1,
                                                     std::memory_order_relaxed)) {
            break;
        }
    }
}

bool sprinting() {
    return g_sprint_remaining.load(std::memory_order_relaxed) > 0;
}

void reset() {
    g_frozen.store(false, std::memory_order_release);
    g_rate.store(20, std::memory_order_relaxed);
    g_sprint_remaining.store(0, std::memory_order_relaxed);
    g_pending_steps.store(0, std::memory_order_relaxed);
}

} // namespace mcchajian::host::tickctl
