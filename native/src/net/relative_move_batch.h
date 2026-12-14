#pragma once

#include <array>
#include <bit>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <span>

namespace mc::net {

// 只供一次实体追踪快照使用。按主体顺序保留完整相对移动帧，每位观察者一张位图。
class RelativeMoveBatch {
public:
    static constexpr std::size_t limit = 64;
    using Bytes = std::span<const std::uint8_t>;
    struct Position { double x, y, z; };

    static bool in_range(Position from, Position to, double radius) noexcept {
        const double dx = from.x - to.x, dz = from.z - to.z;
        return !(dx * dx + dz * dz > radius * radius);
    }

    // 返回 false 表示未入队，调用者先 flush 再走原有单帧路径。
    template<class Visible>
    bool append(std::size_t subject, std::size_t peers, Position position, Bytes packet,
                Visible visible) {
        if (peers > limit || subject >= peers || count_ == limit || packet.empty() ||
            packet.size() > frame_limit || (count_ && peers != peers_)) return false;
        peers_ = peers;
        const auto bit = std::uint64_t{1} << count_;
        for (std::size_t i = 0; i < peers; ++i) {
            if (i != subject && visible(i)) masks_[i] |= bit;
        }
        auto& entry = entries_[count_++];
        entry.subject = subject;
        entry.position = position;
        entry.length = packet.size();
        std::memcpy(entry.frame.data(), packet.data(), packet.size());
        return true;
    }

    template<class Send, class Commit>
    std::size_t flush(Send send, Commit commit) {
        if (!count_) return 0;
        std::uint64_t delivered = 0;
        std::size_t written = 0;
        std::array<std::uint8_t, limit * frame_limit> wire;
        for (std::size_t i = 0; i < peers_; ++i) {
            const auto mask = masks_[i];
            if (!mask) continue;
            masks_[i] = 0;
            std::size_t size = 0;
            for (auto bits = mask; bits; bits &= bits - 1) {
                const auto& e = entries_[std::countr_zero(bits)];
                std::memcpy(wire.data() + size, e.frame.data(), e.length);
                size += e.length;
            }
            if (send(i, Bytes{wire.data(), size})) {
                delivered |= mask;
                written += size;
            }
        }
        // 沿用原逻辑，至少一名观察者成功收取才推进该主体的基线。
        for (; delivered; delivered &= delivered - 1) {
            const auto& e = entries_[std::countr_zero(delivered)];
            commit(e.subject, e.position);
        }
        count_ = 0;
        return written;
    }

private:
    static constexpr std::size_t frame_limit = 16; // 0x33 最大 14 字节，超限回退
    struct Entry {
        Position position;
        std::size_t subject, length;
        std::array<std::uint8_t, frame_limit> frame;
    };
    std::array<Entry, limit> entries_;
    std::array<std::uint64_t, limit> masks_{};
    std::size_t count_ = 0, peers_ = 0;
};

} // namespace mc::net
