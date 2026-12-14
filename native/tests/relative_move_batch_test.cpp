#include "../src/net/relative_move_batch.h"
#include <cassert>
#include <cstdio>
#include <vector>

using Batch = mc::net::RelativeMoveBatch;
using Bytes = std::vector<std::uint8_t>;
int main() {
    Batch b;
    constexpr Batch::Position p{0, 0, 0};
    assert(Batch::in_range(p, {64, 300, 0}, 64));
    assert(!Batch::in_range(p, {64, 0, 0.01}, 64));
    const auto all = [](std::size_t) { return true; };
    const auto fail = [](std::size_t, Batch::Bytes) { return false; };
    const auto never = [](std::size_t, Batch::Position) { assert(false); };
    Bytes a{1,2,3}, c{4,5};
    assert(b.append(0, 3, p, a, all));
    a[0] = 9; // 入队后原缓冲可立即复用
    assert(b.append(1, 3, p, c, all));
    assert(!b.append(1, 4, p, c, all));
    std::vector<Bytes> got(3);
    std::vector<std::size_t> commits;
    const auto written = b.flush([&](std::size_t i, Batch::Bytes x) {
        got[i].assign(x.begin(), x.end());
        return i != 2;
    }, [&](std::size_t s, Batch::Position) { commits.push_back(s); });
    assert(written == 5 && got[0] == c && got[1] == Bytes({1,2,3}));
    assert(got[2] == Bytes({1,2,3,4,5}));
    assert((commits == std::vector<std::size_t>{0,1}));
    assert(b.append(0, 3, p, a, [](std::size_t i){ return i == 2; }));
    assert(b.append(1, 3, p, c, [](std::size_t i){ return i == 0; }));
    commits.clear();
    assert(b.flush([](std::size_t i, Batch::Bytes) { return i == 0; },
        [&](std::size_t s, Batch::Position) { commits.push_back(s); }) == 2);
    assert(commits == std::vector<std::size_t>{1});
    assert(b.append(0, 2, p, a, all));
    assert(b.flush(fail, never) == 0);
    assert(b.append(0, 1, p, a, all));
    assert(b.flush(fail, never) == 0);
    assert(!b.append(0, 65, p, a, all) && !b.append(2, 2, p, a, all));
    assert(!b.append(0, 2, p, {}, all) && !b.append(0, 2, p, Bytes(17), all));
    for (std::uint8_t i = 0; i < 64; ++i) {
        assert(b.append(i, 64, {double(i),0,0}, Bytes(16, i), all));
    }
    assert(!b.append(0, 64, p, a, all));
    std::size_t count = 0;
    const auto total = b.flush([](std::size_t i, Batch::Bytes data) {
        assert(data.size() == 63*16);
        for (std::size_t j=0; j<data.size(); ++j) assert(data[j] == j/16 + (j/16 >= i));
        return true;
    }, [&](std::size_t s, Batch::Position pos) { assert(s == count && pos.x == double(s)); ++count; });
    assert(total == 64*63*16 && count == 64 && b.flush(fail, never) == 0);
    std::puts("PASS range, order, exclusion, partial/all failures, reuse, full 64-bit mask");
}
