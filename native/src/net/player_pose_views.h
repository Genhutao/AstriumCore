#pragma once

#include <cstdint>
#include <unordered_map>

namespace mc::net {

// Per-subject metadata already delivered to live peers. Empty/default standing
// poses are implicit until a viewer has actually seen a non-default state.
// Single publisher at a time, guarded by the subject's pose_publish_mutex.
class PlayerPoseViews {
    struct Delivered {
        std::uint64_t revision;
        std::uint8_t pose;
        bool visible;
        std::uint64_t pairing;
    };
    std::unordered_map<std::int32_t, Delivered> seen_;
    std::uint64_t current_ = 0;

public:
    bool empty() const noexcept { return seen_.empty(); }

    void begin() noexcept { ++current_; }

    template<class Send>
    bool visit(std::int32_t viewer, bool visible, std::uint8_t pose, Send send, std::uint64_t pairing = 0) {
        auto old = seen_.find(viewer);
        if (old != seen_.end()) {
            old->second.revision = current_;
            if (!visible) {
                // The old avatar might survive a chunk unload. On re-entry,
                // replay the current state even if it has returned to default.
                old->second.visible = false;
                return false;
            }
            if (old->second.visible && old->second.pose == pose && old->second.pairing == pairing) return false;
        } else if (!visible || !pose) {
            return false;
        }
        if (!send()) return false;
        if (pose) {
            seen_.insert_or_assign(viewer, Delivered{current_, pose, true, pairing});
        } else if (old != seen_.end()) {
            seen_.erase(old);
        }
        return true;
    }

    void finish() {
        for (auto it = seen_.begin(); it != seen_.end();) {
            if (it->second.revision != current_) it = seen_.erase(it);
            else ++it;
        }
    }
};

}  // namespace mc::net
