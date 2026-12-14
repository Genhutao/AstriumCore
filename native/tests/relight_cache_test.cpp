// Standalone C++20 harness. The build script extracts the exact private implementation from light.cpp.
#include <algorithm>
#include <array>
#include <atomic>
#include <cassert>
#include <chrono>
#include <cstdlib>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <memory>
#include <new>
#include <thread>
#include <utility>
#include <vector>
#ifdef NDEBUG
#error Assertions must be enabled
#endif
namespace {
constexpr int kDomW = 44, kDomH = 384, kDomCells = kDomW * kDomW * kDomH;
#include "relight_under_test.inc"
light_arrays make_domain() {
    light_arrays b{};
    b.profiles.resize(kDomCells);
    b.sky.resize(kDomCells, 15);
    b.block.resize(kDomCells, 7);
    return b;
}
void clear_cache() {
    for (auto& slot : relight::cache.slots) slot.reset();
    relight::cache.next = 0;
}
void verify(const light_arrays& original, int cx, int cz, bool hit) {
    auto b = original;
    std::fill(b.sky.begin(), b.sky.end(), std::uint8_t{0xff});
    std::fill(b.block.begin(), b.block.end(), std::uint8_t{0xfe});
    assert(relight::restore(b, cx, cz) == hit);
    assert(b.profiles == original.profiles && b.source_floor == original.source_floor);
    if (hit) {
        assert(b.sky == original.sky && b.block == original.block);
    } else {
        assert(std::all_of(b.sky.begin(), b.sky.end(), [](auto v) { return v == 0xff; }));
        assert(std::all_of(b.block.begin(), b.block.end(), [](auto v) { return v == 0xfe; }));
    }
}
void guards() {
    auto b = make_domain();
    relight::remember(b, -1, 0);
    verify(b, -1, 0, true);
    verify(b, -1, 1, false);
    for (int index : {0, kDomCells - 1, (14 * kDomW + 13) * kDomH + 160}) {
        b.profiles[index] = 3;
        verify(b, -1, 0, false);
        b.profiles[index] = 0;
    }
    b.source_floor.back() = -1;
    verify(b, -1, 0, false);
    b.source_floor.back() = 0;
    b.neighbor_read_failed = true;
    verify(b, -1, 0, false);
    relight::remember(b, 3, 4);
    b.neighbor_read_failed = false;
    verify(b, 3, 4, false);
    assert(!relight::cache.busy.test_and_set());
    verify(b, -1, 0, false);
    relight::remember(b, 3, 4);
    relight::cache.busy.clear();
    verify(b, 3, 4, false);
    auto dense = b;
    for (int i = 0; i < 200; ++i) dense.profiles[kDomH*i+i] = 1;
    relight::remember(dense, -1, 0);
    verify(dense, -1, 0, false);
    verify(b, -1, 0, true);
    for (int i = 0; i < 48; ++i) relight::remember(b, i, -1);
    verify(b, -1, 0, false);
    for (int i = 0; i < 48; ++i) verify(b, i, -1, true);
    clear_cache();
}
void concurrent() {
    std::array<std::thread, 4> threads;
    for (int i=0; i<4; ++i) threads[i]=std::thread([i] {
        auto b = make_domain();
        for (int n=0; n<80; ++n) {
            const auto key = static_cast<std::uint8_t>((n+i)%8);
            b.profiles.back() = key;
            b.sky.back() = key;
            b.block.back() = 15 - key;
            relight::remember(b, 0, 0);
            b.sky.back() = b.block.back() = 0xff;
            if (relight::restore(b, 0, 0)) assert(b.sky.back()==key && b.block.back()==15-key);
            else assert(b.sky.back()==0xff && b.block.back()==0xff);
        }
    });
    for (auto& t : threads) t.join();
    clear_cache();
}
// 预检通过不是命中：不同历史版本可以分别只在不同列上不匹配。
void probe_guards() {
    auto b = make_domain();
    for (int i : {0, kDomCells - 1, 24 * kDomH + 14, 1300 * kDomH}) {
        b.profiles[i] = 1;
        relight::remember(b, 7, -2);
        b.profiles[i] = 0;
        verify(b, 7, -2, false);
    }
    relight::remember(b, 7, -2);
    verify(b, 7, -2, true);
    b.source_floor[25] = 1;
    verify(b, 7, -2, false);
    clear_cache();
}
void measure_lookup(int count, const char* kind) {
    using Clock = std::chrono::steady_clock;
    const bool hit = !std::strcmp(kind, "last");
    auto b = make_domain();
    for (int i = 0; i < count; ++i) {
        const int pos = (!std::strcmp(kind, "spread") ? (980 + i * 17) : 1300) * kDomH + 249;
        if (!hit || i + 1 < count) b.profiles[pos] = static_cast<std::uint8_t>(i + 1);
        b.sky.back() = static_cast<std::uint8_t>(i % 16);
        relight::remember(b, 4, 1);
        b.profiles[pos] = 0;
    }
    std::array<long long, 64> samples{};
    for (auto& ns : samples) {
        const auto start = Clock::now();
        const bool found = relight::restore(b, 4, 1);
        ns = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now() - start).count();
        assert(found == hit);
    }
    verify(b, 4, 1, hit);
    std::printf("lookup %s %d", kind, count);
    for (auto ns : samples) std::printf(" %lld", ns);
    std::puts("");
    clear_cache();
}
} // namespace
int main(int argc, char** argv) {
    guards();
    probe_guards();
    if (std::getenv("BENCH_RELIGHT_LOOKUP")) {
        for (int n : {1, 8, 24, 48})
            for (const char* kind : {"cluster", "spread", "last"}) measure_lookup(n, kind);
    }
    concurrent();
    int hits=0, stored=0;
    for (int i=1; i<argc; ++i) {
        auto b = make_domain();
        std::ifstream in(argv[i], std::ios::binary);
        auto read = [&](auto& v) { assert(in.read(reinterpret_cast<char*>(v.data()), v.size()*sizeof(v[0]))); };
        read(b.source_floor); read(b.profiles); read(b.sky); read(b.block);
        assert(in.peek()==std::char_traits<char>::eof());
        const int col = (i-1)%20;
        const auto before = relight::cache.next;
        auto probe = b;
        const bool hit = relight::restore(probe, col, 0);
        if (i<=40) assert(!hit);
        verify(b, col, 0, hit);
        if (hit) ++hits;
        else {
            relight::remember(b, col, 0);
            const bool saved = relight::cache.next!=before;
            stored += saved;
            verify(b, col, 0, saved);
        }
    }
    if (argc>1) assert(argc==61 && hits>0 && hits<=20);
    std::printf("PASS guards, full dictionary, FIFO, contention and 4 threads; domains=%d stored=%d hits=%d entry=%zu max_bytes=%zu\n",
                argc-1,stored,hits,sizeof(relight::Entry),sizeof(relight::Cache)+49*sizeof(relight::Entry));
}
