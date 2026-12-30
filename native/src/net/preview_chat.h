#pragma once

#include <algorithm>
#include <array>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "buffer.h"

namespace mc::net::preview {

// Operated under the enclosing presence room's mutex. No global history,
// disk writes, cross-room delivery or access to another connection's socket.
template<std::size_t Seats>
class RoomChat {
public:
    using Clock = std::chrono::steady_clock;
    static constexpr std::size_t max_pending = 8;
    static constexpr std::size_t max_bytes = 192;

    struct Line {
        std::size_t sender;
        Clock::time_point expires;
        std::string text;
    };
    using Inbox = std::vector<Line>;

    static bool valid(std::string_view text) {
        if (text.empty() || text.size() > max_bytes || text.find_first_not_of(' ') == text.npos) return false;
        const auto* bytes = reinterpret_cast<const std::uint8_t*>(text.data());
        if (!is_valid_utf8(bytes, text.size())) return false;
        // Reject newlines, colour codes and direction overrides. User text
        // is a literal component, never a format string or a JSON fragment.
        for (std::size_t i = 0; i < text.size(); ++i) {
            const auto a = bytes[i];
            if (a < 0x20 || a == 0x7f) return false;
            if (a == 0xc2 && (bytes[i+1] < 0xa0 || bytes[i+1] == 0xa7)) return false;
            if (a == 0xe2 &&
                ((bytes[i+1] == 0x80 && bytes[i+2] >= 0xa8 && bytes[i+2] <= 0xae) ||
                 (bytes[i+1] == 0x81 && bytes[i+2] >= 0xa6 && bytes[i+2] <= 0xa9))) return false;
        }
        return true;
    }

    void disable(std::size_t index, bool departed = false) {
        auto& slot = slots_[index];
        if (slot.enabled) {
            slot.enabled = false;
            slot.inbox.clear();
            for (auto& other : slots_) {
                std::erase_if(other.inbox, [=](const Line& line) { return line.sender == index; });
            }
        }
        if (departed) slot.next = {};
    }

    void take(std::size_t index, Inbox& out, Clock::time_point now) {
        auto& slot = slots_[index];
        slot.enabled = true;
        out.clear();
        slot.inbox.swap(out);
        std::erase_if(out, [&](const Line& line) { return line.expires <= now; });
    }

    std::string send(std::size_t sender, std::string_view name, std::string_view text, Clock::time_point now) {
        auto& slot = slots_[sender];
        if (!slot.enabled) return "Enable player listing and full unfiltered chat first.";
        if (!valid(text)) return "Use /preview say with up to 192 bytes of plain text.";
        if (slot.next > now) return "Wait before sending another room message.";
        slot.next = now + std::chrono::milliseconds{500};
        std::string message = "[" + std::string(name) + "] " + std::string(text);
        for (auto& peer : slots_) {
            if (!peer.enabled || &peer == &slot) continue;
            if (peer.inbox.size() == max_pending) peer.inbox.erase(peer.inbox.begin());
            peer.inbox.push_back({sender, now + std::chrono::seconds{5}, message});
        }
        return message;  // The sender's own session writes this echo immediately.
    }

private:
    struct Slot {
        bool enabled = false;
        Clock::time_point next{};
        Inbox inbox;
    };
    std::array<Slot, Seats> slots_{};
};

}  // namespace mc::net::preview
