#include "../src/net/relative_move_batch.h"
#include "../src/net/play_chunk_scope.h"
#include <cassert>
#include <cstdio>
#include <vector>

using Batch = mc::net::RelativeMoveBatch;
using Bytes = std::vector<std::uint8_t>;

static void overlapping_views() {
    using Scope = mc::net::PlayChunkScope;
    constexpr Scope center{0, 0, 6}, moved{1, 0, 6};
    static_assert(!moved.retained_from({}).contains(0, 0));
    static_assert(!Scope{}.retained_from(center).contains(0, 0));
    static_assert(!moved.retained_from(center).contains(8, 0));
    static_assert(moved.retained_from(center).covers(8, 0));
    static_assert(!moved.retained_from(center).covers(-7, 0));
    static_assert(moved.retained_from(center).contains(0, 0));
    static_assert(!Scope{INT32_MIN, 0, 32}.contains(INT32_MAX, 0));
    std::size_t checked = 0;
    for (const auto r : {1, 2, 3, 6, 10, 32}) {
        const Scope old{-11, 3, r};
        for (const auto next : {1, r, r + 2}) {
            for (const int dx : {-75, -2, -1, 0, 1, 75}) {
                for (const int dz : {-3, 0, 2}) {
                    const Scope dest{old.cx + dx, old.cz + dz, next};
                    const auto in_flight = dest.retained_from(old);
                    for (int x = dest.cx - next - 3; x <= dest.cx + next + 3; ++x) {
                        for (int z = dest.cz - next - 3; z <= dest.cz + next + 3; ++z) {
                            assert(in_flight.covers(x, z) == dest.contains(x, z));
                            assert(in_flight.contains(x, z) == (old.contains(x, z) && dest.contains(x, z)));
                            ++checked;
                        }
                    }
                }
            }
        }
    }
    std::printf("PASS %zu checks of streaming views, additions, removals and overlap\n", checked);
}

static void indexed_views() {
    struct Pair {
        std::int32_t id;
        std::uint32_t epoch;
        std::uint64_t pairing;
    };
    constexpr std::size_t peers = 1025;
    // Deliberately collide every eighth ID and reuse actors for head turns.
    const auto id = [](std::size_t i) { return static_cast<std::int32_t>(3 + i * 128); };
    for (const std::size_t count : {1u, 15u, 16u, 63u, 64u, 65u, 511u, 512u}) {
        Batch b;
        std::vector<std::size_t> actors;
        std::vector<std::uint32_t> expected_commits, commits;
        std::vector<bool> delivered(count);
        for (std::size_t j = 0; j < count; ++j) {
            const auto subject = (j / 2 * 157 + 7) % peers;
            actors.push_back(subject);
            const auto epoch = static_cast<std::uint32_t>(1 + subject % 5);
            const auto kind = j % 2 ? Batch::Kind::head : Batch::Kind::move;
            const Batch::Update move{{static_cast<double>(j), 0, 0}, epoch, 0, 0, kind};
            const Bytes bytes{static_cast<std::uint8_t>(j), static_cast<std::uint8_t>(j >> 8)};
            assert(b.append(subject, peers, move, bytes));
        }
        const Batch::PairIndex changed(b, id);
        std::size_t accepted = 0;
        const auto total = b.flush([&](std::size_t i, auto build) {
            if (i % 17 == 0) return;
            const std::size_t until = i % 3 == 0 ? peers : i % 237;
            const auto stale = [i](std::size_t j) { return (i + 3 * j) % 13 == 0; };
            const auto hidden = [i](std::size_t j) { return (i ^ j) % 7 == 0; };
            const auto left = [i](std::size_t j) { return (i + j) % 11 == 0; };
            std::vector<Pair> pairs;
            for (std::size_t k = 0; k < until; ++k)
                pairs.push_back({id(k), static_cast<std::uint32_t>(1 + k % 5 + stale(k)),
                                 hidden(k) ? 0u : 1u});
            Batch::Selection selected;
            const bool indexed = changed.select(pairs, selected);
            assert(indexed == (count >= 16 && until <= count * 2));
            Bytes expected;
            for (std::size_t j = 0; j < count; ++j) {
                const auto k = actors[j];
                if (k == i || k >= until || hidden(k) || stale(k) || left(k)) continue;
                expected.push_back(static_cast<std::uint8_t>(j));
                expected.push_back(static_cast<std::uint8_t>(j >> 8));
                if (i % 5) delivered[j] = true;
            }
            const auto eligible = [&](std::size_t k, std::uint32_t epoch) {
                assert(epoch == 1 + k % 5);
                return !left(k) && (indexed || (k < until && !hidden(k) && !stale(k)));
            };
            bool sent = false;
            build(eligible, [&](Batch::Bytes data) {
                assert(!sent && Bytes(data.begin(), data.end()) == expected);
                sent = true;
                if (i % 5 == 0) return false;
                accepted += data.size();
                return true;
            }, indexed ? &selected : nullptr);
            assert(sent == !expected.empty());
        }, [&](std::size_t, const auto& update) {
            commits.push_back(static_cast<std::uint32_t>(update.position.x));
        });
        for (std::uint32_t j = 0; j < count; ++j)
            if (delivered[j]) expected_commits.push_back(j);
        assert(total == accepted && commits == expected_commits);
    }
    std::puts("PASS indexed movement: colliding IDs, sparse viewers, epoch changes and paired head turns");
}

int main() {
    indexed_views();
    overlapping_views();
    Batch b;
    constexpr Batch::Position p{0, 0, 0};
    assert(Batch::in_range(p, {64, 300, 0}, 64));
    assert(!Batch::in_range(p, {64, 0, 0.01}, 64));
    const Batch::Update move{p, 4, 0, 0, Batch::Kind::move};
    const Batch::Update turn{p, 5, -42, 15, Batch::Kind::look};
    Bytes a{1, 2, 3}, c{4, 5};
    assert(b.append(0, 3, move, a));
    a[0] = 9; // original storage may immediately be reused
    assert(b.append(1, 3, turn, c));
    assert(!b.append(1, 4, move, c));
    std::vector<Bytes> got(3);
    std::vector<std::size_t> commits;
    const auto all = [](std::size_t, std::uint32_t) { return true; };
    const auto written = b.flush([&](std::size_t i, auto build) {
        build(all, [&](Batch::Bytes x) {
            got[i].assign(x.begin(), x.end());
            return i != 2;
        });
    }, [&](std::size_t s, const auto& u) {
        if (s == 1) assert(u.kind == Batch::Kind::look && u.yaw == -42 && u.pitch == 15);
        commits.push_back(s);
    });
    assert(written == 5 && got[0] == c && got[1] == Bytes({1, 2, 3}));
    assert(got[2] == Bytes({1, 2, 3, 4, 5}));
    assert((commits == std::vector<std::size_t>{0, 1}));
    assert(b.append(0, 3, move, a));
    assert(b.append(1, 3, turn, c));
    commits.clear();
    assert(b.flush([&](std::size_t i, auto build) {
        build([&](std::size_t subject, std::uint32_t epoch) {
            return subject == 0 ? i == 2 && epoch == 4 : i == 0 && epoch == 5;
        }, [&](Batch::Bytes) { return i == 0; });
    }, [&](std::size_t s, const auto&) { commits.push_back(s); }) == 2);
    assert(commits == std::vector<std::size_t>{1});

    // Epoch changed after append. The new observer must not receive an old delta.
    assert(b.append(0, 5, move, a));
    const auto never = [](std::size_t, const auto&) { assert(false); };
    assert(b.flush([&](std::size_t, auto build) {
        build([](std::size_t, std::uint32_t epoch) { return epoch == 5; },
              [](Batch::Bytes) { assert(false); return true; });
    }, never) == 0);
    const auto fail = [&](std::size_t, auto build) {
        build(all, [](Batch::Bytes) { return false; });
    };
    assert(b.append(0, 2, move, a) && b.flush(fail, never) == 0);
    assert(b.append(0, 1, move, a) && b.flush(fail, never) == 0);
    assert(!b.append(2, 2, move, a) && !b.append(0, 0, move, a));
    assert(!b.append(0, 2, move, {}) && !b.append(0, 2, move, Bytes(17)));

    // Peer count exceeds batch capacity. Compare every byte against an
    // independent scalar fanout for mixed positions, turns and head updates.
    std::size_t comparisons = 0;
    for (std::size_t peers : {3u, 63u, 64u, 65u, 128u, 256u, 513u, 1024u}) {
        std::vector<Bytes> expected(peers);
        std::vector<std::size_t> successes, actual;
        std::size_t bytes = 0;
        const auto visible = [](std::size_t i, std::size_t subject, std::uint32_t epoch) {
            return (subject * 7 + epoch + i * 3) % 9 != 2;
        };
        for (std::uint32_t j = 0; j < Batch::limit; ++j) {
            const auto s = (j * 13u) % peers;
            Bytes data(j % 16 + 1, static_cast<std::uint8_t>(j));
            const Batch::Update u{{double(j), 3, -4}, j, 7, -8, static_cast<Batch::Kind>(j % 4)};
            assert(b.append(s, peers, u, data));
            bool delivered = false;
            for (std::size_t i = 0; i < peers; ++i) {
                if (i == s || i % 13 == 0 || !visible(i, s, j)) continue;
                expected[i].insert(expected[i].end(), data.begin(), data.end());
                if (i % 5 != 0) {
                    delivered = true;
                    bytes += data.size();
                }
            }
            if (delivered) successes.push_back(j);
        }
        assert(b.full() && !b.append(0, peers, move, a));
        const auto total = b.flush([&](std::size_t i, auto build) {
            if (i % 13 == 0) return;
            build([&](std::size_t s, std::uint32_t epoch) {
                ++comparisons;
                return visible(i, s, epoch);
            }, [&](Batch::Bytes data) {
                assert(Bytes(data.begin(), data.end()) == expected[i]);
                expected[i].clear();
                return i % 5 != 0;
            });
        }, [&](std::size_t subject, const auto& u) {
            assert(subject == (u.epoch * 13u) % peers && u.position.x == u.epoch);
            assert(static_cast<unsigned>(u.kind) == u.epoch % 4);
            actual.push_back(u.epoch);
        });
        assert(total == bytes && successes == actual && !b.full() && b.flush(fail, never) == 0);
        for (const auto& want : expected) assert(want.empty());
    }
    std::printf("PASS viewer batches: %zu eligibility checks, stale epochs, failures and ordered deltas\n",
                comparisons);
}
