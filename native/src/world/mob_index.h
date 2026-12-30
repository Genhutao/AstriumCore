#pragma once

#include <array>
#include <bit>
#include <cstdint>
#include "mob_storage.h"

namespace mc::mobs {

// Host-thread companion to the dense Mob arrays. Handles are one-based row
// offsets, never entity IDs. A row owns its chain links, so removing a mob or
// moving the last mob into its place requires no allocation or chain search.
class WireIndex {
public:
    static constexpr int dimensions = 3;
    struct Address {
        int dimension = -1;
        int row = -1;
        explicit operator bool() const noexcept { return row >= 0; }
        bool operator==(const Address&) const noexcept = default;
    };

    Address find(std::uint32_t wire) const noexcept {
        if (!wire) return {};
        for (Handle id = heads_[bucket(wire)]; id; id = entry(id).next) {
            if (entry(id).wire == wire) return {(id - 1) / kCapacity, (id - 1) % kCapacity};
        }
        return {};
    }

    bool insert(std::uint32_t wire, int dimension, int row) noexcept {
        if (!wire || !valid(dimension, row)) return false;
        const Handle id = handle(dimension, row);
        if (entry(id).wire || find(wire)) return false;
        auto& first = heads_[bucket(wire)];
        entry(id) = {wire, 0, first};
        if (first) entry(first).previous = id;
        first = id;
        return true;
    }

    bool erase_swap(int dimension, int row, int last, std::uint32_t wire, std::uint32_t tail) noexcept {
        if (row > last || !valid(dimension, row) || !valid(dimension, last) || !wire || !tail) return false;
        const Handle id = handle(dimension, row);
        const Handle end = handle(dimension, last);
        if (entry(id).wire != wire || entry(end).wire != tail) return false;
        const Entry removed = entry(id);
        incoming(removed) = removed.next;
        if (removed.next) entry(removed.next).previous = removed.previous;
        if (id != end) {
            // Read the tail after unlinking: either neighbour may be the tail.
            const Entry moved = entry(end);
            incoming(moved) = id;
            if (moved.next) entry(moved.next).previous = id;
            entry(id) = moved;
        }
        entry(end) = {};
        return true;
    }

    void clear() noexcept {
        heads_.fill(0);
        rows_.fill({});
    }

private:
    using Handle = std::uint16_t;
    struct Entry {
        std::uint32_t wire;
        Handle previous, next;
    };
    static constexpr int capacity = dimensions * kCapacity;
    static constexpr unsigned buckets = std::bit_ceil(static_cast<unsigned>(capacity));
    static_assert(capacity > 1 && capacity <= UINT16_MAX);
    std::array<Handle, buckets> heads_{};
    std::array<Entry, capacity> rows_{};

    static bool valid(int dimension, int row) noexcept {
        return dimension >= 0 && dimension < dimensions && row >= 0 && row < kCapacity;
    }
    static Handle handle(int dimension, int row) noexcept {
        return static_cast<Handle>(1 + dimension * kCapacity + row);
    }
    static std::uint32_t bucket(std::uint32_t wire) noexcept {
        return (wire * 0x9e3779b9u) >> (32 - std::countr_zero(buckets));
    }
    Entry& entry(Handle id) noexcept { return rows_[id - 1]; }
    const Entry& entry(Handle id) const noexcept { return rows_[id - 1]; }
    Handle& incoming(const Entry& item) noexcept {
        return item.previous ? entry(item.previous).next : heads_[bucket(item.wire)];
    }
};

} // namespace mc::mobs
