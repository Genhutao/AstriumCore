// Compile with melee_self_test.ps1. Compare the production host index with
// an independently scanned set of dense rows, including last-row swaps.
#ifdef NDEBUG
#undef NDEBUG  // The reference model exercises operations inside assertions.
#endif
#include <algorithm>
#include <array>
#include <cassert>
#include <chrono>
#include <cstdio>
#include <random>
#include <vector>
#include "../../native/src/world/mob_index.h"
#include "../../native/src/world/mob_navigation.h"

namespace {
using mc::mobs::kCapacity;
using mc::mobs::WireIndex;
using Address = WireIndex::Address;
constexpr int dimensions = WireIndex::dimensions;
constexpr int capacity = dimensions * kCapacity;

struct Model {
    WireIndex index;
    std::array<std::vector<std::uint32_t>, dimensions> ids;

    Address scan(std::uint32_t wire) const {
        for (int dim = 0; dim < dimensions; ++dim) {
            const auto& rows = ids[dim];
            const auto it = std::find(rows.begin(), rows.end(), wire);
            if (it != rows.end()) return {dim, static_cast<int>(it - rows.begin())};
        }
        return {};
    }
    void add(int dim, std::uint32_t wire) {
        auto& rows = ids[dim];
        const int row = static_cast<int>(rows.size());
        assert(index.insert(wire, dim, row));
        rows.push_back(wire);
        assert(index.find(wire) == (Address{dim, row}));
    }
    void erase(int dim, int row) {
        auto& rows = ids[dim];
        const auto wire = rows[row], tail = rows.back();
        const int last = static_cast<int>(rows.size()) - 1;
        assert(index.erase_swap(dim, row, last, wire, tail));
        rows[row] = tail;
        rows.pop_back();
        assert(!index.find(wire));
        if (row != last) assert(index.find(tail) == (Address{dim, row}));
    }
    void check_all() const {
        for (int dim = 0; dim < dimensions; ++dim) {
            const auto& rows = ids[dim];
            for (int row = 0; row < static_cast<int>(rows.size()); ++row) {
                assert(index.find(rows[row]) == (Address{dim, row}));
            }
        }
    }
};

void correctness() {
    Model model;
    auto& index = model.index;
    assert(!index.find(0) && !index.insert(0, 0, 0));
    assert(!index.insert(1, -1, 0) && !index.insert(1, dimensions, 0));
    assert(!index.insert(1, 0, -1) && !index.insert(1, 0, kCapacity));
    model.add(0, UINT32_MAX);
    model.add(0, INT32_MAX);
    model.add(2, 1);
    assert(!index.insert(1, 1, 0) && !index.insert(2, 0, 0));
    assert(!index.erase_swap(0, 1, 0, INT32_MAX, UINT32_MAX));
    assert(!index.erase_swap(0, 0, 1, 2, INT32_MAX));
    assert(!index.erase_swap(0, 0, 1, UINT32_MAX, 2));
    model.check_all();
    model.erase(0, 0);
    model.erase(0, 0);
    model.erase(2, 0);

    // Deliberately fill one chain in the multiplicative bucket table. Remove
    // the head, tail and adjacent entries, including links across dimensions.
    constexpr unsigned buckets = std::bit_ceil(static_cast<unsigned>(capacity));
    for (std::uint32_t wire = 1, count = 0; count < capacity; ++wire) {
        if ((wire * 0x9e3779b9u) >> (32 - std::countr_zero(buckets))) continue;
        model.add(static_cast<int>(count++) / kCapacity, wire);
    }
    model.check_all();
    std::mt19937 rng(0x6d6f6221u);
    for (int last = kCapacity - 1; last >= 0; --last) {
        model.erase(0, (std::max)(last - 1, 0));
        model.erase(1, 0);
        model.erase(2, static_cast<int>(rng() % (last + 1)));
        if (last % 64 == 0) model.check_all();
    }

    // Sparse monotonic IDs mix live, deleted, never issued and non-mob IDs.
    std::uint32_t next = 0;
    for (int i = 0; i < capacity; ++i) model.add(i % dimensions, next += 2048);
    for (int i = 0; i < 100000; ++i) {
        const int dim = static_cast<int>(rng() % dimensions);
        auto& rows = model.ids[dim];
        if (rows.size() == kCapacity || (!rows.empty() && (rng() & 1))) {
            model.erase(dim, static_cast<int>(rng() % rows.size()));
        } else {
            model.add(dim, next += 2048);
        }
        const std::uint32_t probe = !rows.empty() && (rng() & 1) ?
            rows[rng() % rows.size()] : (rng() % (next / 2048 + 1)) * 2048;
        assert(index.find(probe) == model.scan(probe));
        if (i % 1024 == 0) model.check_all();
    }
    model.check_all();
    index.clear();
    for (const auto& rows : model.ids) {
        for (const auto wire : rows) assert(!index.find(wire));
    }
    assert(index.insert(1, 0, 0));
    std::printf("PASS %d colliding IDs, 100000 mixed mutations, stale IDs, swap/clear/reload, index=%zu bytes\n",
                capacity, sizeof(index));
}

// Use the real state and route, omitting unrelated fields of the larger Mob.
// This measures address resolution and the final live-row guard, not a tick.
struct Row {
    mc::mobs::State state;
    bool active = false;
    std::uint32_t wire = 0;
    mc::mobs::navigation::Route route;
};
std::array<std::array<Row, kCapacity>, dimensions> worlds;

template<class Lookup>
double timed(const std::vector<std::uint32_t>& probes, Lookup lookup, std::uint64_t& checksum) {
    const auto start = std::chrono::steady_clock::now();
    std::uint64_t sum = 0;
    for (const auto wire : probes) {
        const auto address = lookup(wire);
        sum += static_cast<std::uint32_t>(1 + kCapacity * address.dimension + address.row);
    }
    const auto elapsed = std::chrono::steady_clock::now() - start;
    checksum = sum;
    return std::chrono::duration<double, std::nano>(elapsed).count() / static_cast<double>(probes.size());
}

void benchmark(int count) {
    std::mt19937 rng(1234);
    WireIndex index;
    std::array<int, dimensions> sizes{};
    std::vector<std::uint32_t> ids;
    std::uint32_t id = 0;
    for (int i = 0; i < count; ++i) {
        const int dim = i % dimensions, row = sizes[dim]++;
        id += 1 + rng() % 7;
        ids.push_back(id);
        worlds[dim][row].active = true;
        worlds[dim][row].wire = id;
        assert(index.insert(id, dim, row));
    }
    std::vector<std::uint32_t> probes(32768);
    for (std::size_t i = 0; i < probes.size(); ++i) {
        probes[i] = i % 2 ? ids[rng() % ids.size()] : id + 1 + (rng() % 16384);
    }
    auto old_lookup = [&](std::uint32_t wire) -> Address {
        if (!wire) return {};
        for (int d = 0; d < dimensions; ++d) {
            for (int i = 0; i < sizes[d]; ++i) {
                const auto& row = worlds[d][i];
                if (row.active && row.wire == wire) return {d, i};
            }
        }
        return {};
    };
    auto new_lookup = [&](std::uint32_t wire) -> Address {
        const auto a = index.find(wire);
        if (!a || a.row >= sizes[a.dimension]) return {};
        const auto& row = worlds[a.dimension][a.row];
        return row.active && row.wire == wire ? a : Address{};
    };
    for (const auto wire : probes) assert(old_lookup(wire) == new_lookup(wire));
    std::array<double, 7> linear{}, indexed{};
    std::uint64_t before = 0, after = 0;
    for (std::size_t i = 0; i < linear.size(); ++i) {
        if (i % 2) indexed[i] = timed(probes, new_lookup, after);
        linear[i] = timed(probes, old_lookup, before);
        if (!(i % 2)) indexed[i] = timed(probes, new_lookup, after);
        assert(before == after);
    }
    std::sort(linear.begin(), linear.end());
    std::sort(indexed.begin(), indexed.end());
    std::printf("n=%4d row=%zu scans=%.2f ns indexed=%.2f ns checksum=%llu\n", count, sizeof(Row),
                linear[3], indexed[3], static_cast<unsigned long long>(after));
}
} // namespace

int main() {
    correctness();
    for (const int count : {1, 8, 64, 512, capacity}) benchmark(count);
}
