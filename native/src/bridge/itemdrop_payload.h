#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

#include "layout.gen.h"

namespace mc::drops {
// Ordinary drops remain in the fixed shared block. A small number of full
// portable inventories can exceed the inline stride by orders of magnitude.
inline constexpr std::uint32_t kMaxPatchBytes = 1024u * 1024u;
inline constexpr std::size_t kLargePatchBudget = 64u * 1024u * 1024u;

struct LargePatch {
    const std::vector<std::uint8_t> bytes;
    // A merge pass need only ask Java once per immutable patch and item type.
    mutable std::atomic<std::uint64_t> stack_limit{};
    LargePatch(const std::uint8_t* data, std::uint32_t size) : bytes(data, data + size) {}
};
using PatchPin = std::shared_ptr<const LargePatch>;

// The slot is owned by a producer under the claim sentinel or by the host
// tick for a live generation. Keep readers safe across a plugin callback
// which may remove an item and immediately reuse its slot.
class LargePatches {
    std::array<PatchPin, MC_LAYOUT_ITEMDROP_CAPACITY> slots_{};
    std::size_t used_ = 0;
    std::mutex mutex_;

public:
    PatchPin pin(unsigned slot, std::uint32_t length) noexcept {
        if (slot >= slots_.size()) return {};
        std::lock_guard guard(mutex_);
        const auto& value = slots_[slot];
        if (!value || value->bytes.size() != length) return {};
        return value;
    }

    // A rejected replacement leaves both the old value and its charge intact.
    bool replace(unsigned slot, const std::uint8_t* data, std::uint32_t length) noexcept {
        if (slot >= slots_.size() || length > kMaxPatchBytes ||
                (length && (!data || length <= MC_LAYOUT_ITEMDROP_NBT_STRIDE))) return false;
        std::lock_guard guard(mutex_);
        auto& old = slots_[slot];
        const auto next = used_ - (old ? old->bytes.size() : 0) + length;
        if (next > kLargePatchBudget) return false;
        try {
            old = length ? std::make_shared<LargePatch>(data, length) : PatchPin{};
        } catch (const std::bad_alloc&) {
            return false;
        }
        used_ = next;
        return true;
    }

    void clear(unsigned slot) noexcept { (void)replace(slot, nullptr, 0); }
};

inline LargePatches& large_patches() noexcept {
    static LargePatches instance;
    return instance;
}
} // namespace mc::drops
