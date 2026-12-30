#pragma once

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <iomanip>
#include <locale>
#include <mutex>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>

namespace mc::net::preview {

// Only a session's authoritative pose and the validated saved spawn may
// become destinations. Commands never accept coordinates or player names.
struct Pose {
    double x, y, z;
    float yaw, pitch;
};

using PlayerId = std::array<std::uint8_t, 16>;
using Clock = std::chrono::steady_clock;

// Owned by one loaded preview. A mark survives reconnects, not host restart.
// The offline profile UUID identifies the name, not an authenticated account.
class Bookmarks {
public:
    static constexpr std::size_t capacity = 128;
    static constexpr auto lifetime = std::chrono::hours(1);

    void set(const PlayerId& player, Pose pose, Clock::time_point now) {
        std::lock_guard lock(mutex_);
        expire(now);
        std::erase_if(entries_, [&](const Entry& entry) { return entry.player == player; });
        if (entries_.size() == capacity) entries_.pop_front();
        entries_.push_back({player, pose, now});
    }

    std::optional<Pose> get(const PlayerId& player, Clock::time_point now) {
        std::lock_guard lock(mutex_);
        expire(now);
        for (const auto& entry : entries_) {
            if (entry.player == player) return entry.pose;
        }
        return {};
    }

    bool clear(const PlayerId& player, Clock::time_point now) {
        std::lock_guard lock(mutex_);
        expire(now);
        return std::erase_if(entries_, [&](const Entry& entry) { return entry.player == player; }) != 0;
    }

private:
    struct Entry {
        PlayerId player;
        Pose pose;
        Clock::time_point saved;
    };

    void expire(Clock::time_point now) {
        std::erase_if(entries_, [&](const Entry& entry) { return now - entry.saved >= lifetime; });
    }

    std::mutex mutex_;
    std::deque<Entry> entries_;
};

struct Action {
    std::string reply;
    std::optional<Pose> destination;
};

// All replies are bounded ASCII and contain no player-supplied text. They
// can be written as a literal JSON or NBT component by each version's codec.
inline std::string coordinates(Pose pose) {
    std::ostringstream text;
    text.imbue(std::locale::classic());
    text << std::fixed << std::setprecision(3)
         << "x=" << pose.x << " y=" << pose.y << " z=" << pose.z
         << " chunk=(" << static_cast<std::int32_t>(std::floor(pose.x / 16.0))
         << ',' << static_cast<std::int32_t>(std::floor(pose.z / 16.0)) << ')';
    return text.str();
}

inline Action navigate(std::string_view command, Bookmarks& bookmarks, const PlayerId& player,
                       Pose current, Pose spawn, bool ready, Clock::time_point now) {
    if (command != "preview" && !command.starts_with("preview ")) return {};
    if (command == "preview where") return {"Preview " + coordinates(current), {}};
    if (command == "preview clear") {
        return {bookmarks.clear(player, now) ? "Preview mark cleared." : "No preview mark.", {}};
    }
    if (command != "preview mark" && command != "preview back" && command != "preview spawn") {
        return {"Use /preview where | mark | back | spawn | clear", {}};
    }
    if (!ready) return {"Preview is loading. Try again after terrain and position sync.", {}};
    if (command == "preview mark") {
        bookmarks.set(player, current, now);
        return {"Preview mark saved for one hour. " + coordinates(current), {}};
    }
    if (command == "preview spawn") return {"Preview spawn " + coordinates(spawn), spawn};
    auto mark = bookmarks.get(player, now);
    if (!mark) return {"No preview mark.", {}};
    return {"Preview mark " + coordinates(*mark), mark};
}

}  // namespace mc::net::preview
