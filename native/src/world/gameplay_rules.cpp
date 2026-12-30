#include "gameplay_rules.h"

#include <atomic>
#include <mutex>

namespace mc::rules {
namespace {
struct State {
    std::array<std::atomic<int32_t>, specs.size()> live{};
    std::mutex mutex;
    mc_gameplay_values dirty{};

    State() {
        for (unsigned i = 0; i < live.size(); ++i) live[i].store(specs[i].initial);
    }
};
State state;
}

void initialize(const mc_gameplay_values& initial) {
    std::lock_guard guard(state.mutex);
    state.dirty = {};
    for (unsigned i = 0; i < specs.size(); ++i) {
        const auto& spec = specs[i];
        const int value = contains(initial, i) && spec.valid(initial.value[i])
                ? initial.value[i] : spec.initial;
        state.live[i].store(value, std::memory_order_relaxed);
    }
}

int get(Id key) noexcept {
    const auto i = static_cast<unsigned>(key);
    return i < specs.size() ? state.live[i].load(std::memory_order_relaxed) : -1;
}

bool set(Id key, int value) {
    const auto i = static_cast<unsigned>(key);
    if (i >= specs.size() || !specs[i].valid(value)) return false;
    std::lock_guard guard(state.mutex);
    put(state.dirty, i, value);
    state.live[i].store(value, std::memory_order_relaxed);
    return true;
}

mc_gameplay_values pending() {
    std::lock_guard guard(state.mutex);
    return state.dirty;
}

void acknowledge(const mc_gameplay_values& saved) {
    std::lock_guard guard(state.mutex);
    // Never clear a newer edit made while the world save was doing disk I/O.
    for (unsigned i = 0; i < specs.size(); ++i) {
        if (contains(saved, i) && saved.value[i] == state.dirty.value[i]) {
            state.dirty.present &= ~(uint32_t{1} << i);
        }
    }
}
} // namespace mc::rules
