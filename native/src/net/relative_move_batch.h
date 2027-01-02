#pragma once

#include <array>
#include <bit>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <span>

namespace mc::net {

// One host snapshot. Save each frame once, then visit one viewer at a time.
// The caller holds that viewer's publication lock across selection AND enqueue,
// so a hide, chunk change or respawn cannot split those two operations.
class RelativeMoveBatch {
public:
    // The bound applies to queued frames, independent of the number of players.
    static constexpr std::size_t limit = 512;
    using Bytes = std::span<const std::uint8_t>;
    struct Position { double x, y, z; };
    enum class Kind : std::uint8_t { move, move_look, look, head };
    struct Update {
        Position position;
        std::uint32_t epoch;
        std::int8_t yaw, pitch;
        Kind kind;
    };

    static bool in_range(Position from, Position to, double radius) noexcept {
        const double dx = from.x - to.x, dz = from.z - to.z;
        return !(dx * dx + dz * dz > radius * radius);
    }

    bool full() const noexcept { return count_ >= limit; }

    bool append(std::size_t subject, std::size_t peers, const Update& change, Bytes packet) noexcept {
        const auto index = count_;
        if (index >= limit || subject >= peers || packet.empty() || packet.size() > frame_limit ||
            (index && peers != peers_)) return false;
        auto& entry = entries_[index];
        entry.subject = subject;
        entry.change = change;
        entry.length = static_cast<std::uint8_t>(packet.size());
        std::memcpy(entry.frame.data(), packet.data(), packet.size());
        peers_ = peers;
        count_ = index + 1;
        return true;
    }

    // Index this batch once. Intersect each observer's live pairings with it
    // under that observer's publication lock. Bits are frame ordinals, not
    // player ordinals: a move followed by a head turn must keep both frames.
    struct Selection {
        std::array<std::uint64_t, limit / 64> bits{};

        template<class Emit>
        void each(Emit emit) const {
            for (std::size_t i = 0; i < bits.size(); ++i) {
                for (auto word = bits[i]; word; word &= word - 1u)
                    emit(i * 64 + std::countr_zero(word));
            }
        }
    };

    class PairIndex {
        static constexpr std::size_t buckets = limit * 2;
        struct Link {
            std::int32_t id;
            std::uint32_t epoch;
            std::uint16_t next;
        };
        std::array<std::uint16_t, buckets> heads_{};
        std::array<Link, limit> rows_;
        std::size_t count_ = 0;

        static std::size_t bucket(std::int32_t id) {
            return static_cast<std::uint32_t>(id) & (buckets - 1u);
        }

    public:
        template<class EntityId>
        PairIndex(const RelativeMoveBatch& batch, EntityId id) {
            if (batch.count_ < 16) return;
            count_ = batch.count_;
            for (std::size_t j = 0; j < count_; ++j) {
                const auto& e = batch.entries_[j];
                const auto key = id(e.subject);
                auto& head = heads_[bucket(key)];
                rows_[j] = {key, e.change.epoch, head};
                head = static_cast<std::uint16_t>(j + 1);
            }
        }

        // Sparse changes are cheaper to look up in the sorted observer list.
        template<class Pairs>
        bool select(const Pairs& pairs, Selection& result) const {
            if (!count_ || pairs.size() > count_ * 2) return false;
            for (const auto& p : pairs) {
                for (auto slot = heads_[bucket(p.id)]; slot; ) {
                    const auto j = static_cast<std::size_t>(slot - 1);
                    const auto& row = rows_[j];
                    if (row.id == p.id && row.epoch == p.epoch && p.pairing)
                        result.bits[j / 64] |= std::uint64_t{1} << (j % 64);
                    slot = row.next;
                }
            }
            return true;
        }
    };

    template<class Visit, class Commit>
    std::size_t flush(Visit visit, Commit commit) {
        if (!count_) return 0;
        std::array<bool, limit> delivered{};
        std::array<std::uint16_t, limit> selected;
        std::array<std::uint8_t, limit * frame_limit> wire;
        std::size_t written = 0;
        for (std::size_t i = 0; i < peers_; ++i) {
            visit(i, [&](auto visible, auto send, const Selection* selection = nullptr) {
                std::size_t size = 0, used = 0;
                const auto emit = [&](std::size_t j) {
                    const auto& e = entries_[j];
                    if (e.subject == i || !visible(e.subject, e.change.epoch)) return;
                    selected[used++] = static_cast<std::uint16_t>(j);
                    std::memcpy(wire.data() + size, e.frame.data(), e.length);
                    size += e.length;
                };
                if (selection) selection->each(emit);
                else for (std::size_t j = 0; j < count_; ++j) emit(j);
                if (!size || !send(Bytes{wire.data(), size})) return;
                for (std::size_t j = 0; j < used; ++j) delivered[selected[j]] = true;
                written += size;
            });
        }
        // Only advance a delta baseline if at least one viewer accepted the
        // frame, and commit movement, rotation and head baselines in wire order.
        for (std::size_t j = 0; j < count_; ++j) {
            if (delivered[j]) commit(entries_[j].subject, entries_[j].change);
        }
        count_ = 0;
        return written;
    }

private:
    static constexpr std::size_t frame_limit = 16;
    struct Entry {
        Update change;
        std::size_t subject;
        std::array<std::uint8_t, frame_limit> frame;
        std::uint8_t length;
    };
    std::array<Entry, limit> entries_;
    std::size_t count_ = 0, peers_ = 0;
};

} // namespace mc::net
