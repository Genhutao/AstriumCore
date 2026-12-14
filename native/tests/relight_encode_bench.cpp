// Standalone measurement of the private encoder, not host tick time. See bench-relight-encode.ps1.
#include <algorithm>
#include <array>
#include <atomic>
#include <cassert>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <memory>
#include <new>
#include <utility>
#include <vector>
#ifdef NDEBUG
#error Assertions must be enabled
#endif
namespace {
constexpr int kDomW=44, kDomH=384, kDomCells=kDomW*kDomH*kDomW;
#include "relight_under_test.inc"
using Clock = std::chrono::steady_clock;
light_arrays blank() {
    light_arrays b{};
    b.profiles.resize(kDomCells);
    b.sky.resize(kDomCells,15);
    b.block.resize(kDomCells);
    return b;
}
// 高度不同的石柱，或只在列尾不同的遮挡。三层总数超过 192 时必须回退。
light_arrays synthetic(int kinds, bool tail) {
    auto b=blank();
    for (int i=0; i<relight::kColumns; ++i) {
        const int code=(i*71)%kinds;
        const int y=tail ? 376 : 40 + code;
        b.source_floor[i]=static_cast<std::int16_t>(y+1);
        if (tail) {
            for (int j=0; j<8; ++j) b.profiles[i*kDomH+y+j]=(code>>j)&1;
        } else b.profiles[i*kDomH+y]=1;
    }
    return b;
}
void bench(const char* label,const std::vector<light_arrays>& inputs,int expected) {
    auto e=std::make_unique<relight::Entry>();
    int saved=0;
    for (const auto& b:inputs) {
        if (!e->encode(b)) continue;
        ++saved;
        assert(e->matches(b));
        auto probe=b;
        std::fill(probe.sky.begin(),probe.sky.end(),std::uint8_t{255});
        std::fill(probe.block.begin(),probe.block.end(),std::uint8_t{255});
        e->restore(probe);
        assert(probe.sky==b.sky && probe.block==b.block);
    }
    assert(saved==expected);
    std::printf("%s %zu %d",label,inputs.size(),saved);
    for (int iteration=0; iteration<48; ++iteration) {
        int accepted=0;
        const auto start=Clock::now();
        for (const auto& b:inputs) {
            std::atomic_signal_fence(std::memory_order_seq_cst);
            accepted+=e->encode(b);
            std::atomic_signal_fence(std::memory_order_seq_cst);
        }
        const auto elapsed=std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now()-start).count();
        assert(accepted==saved);
        std::printf(" %lld",static_cast<long long>(elapsed));
    }
    std::puts("");
}
}
int main(int argc,char** argv) {
    if (argc!=1) {
        assert(argc==41);
        for (int group=0;group<2;++group) {
            std::vector<light_arrays> inputs;
            for (int n=1;n<=20;++n) {
                auto& b=inputs.emplace_back(blank());
                std::ifstream in(argv[group*20+n],std::ios::binary);
                const auto read=[&](auto& a){assert(in.read(reinterpret_cast<char*>(a.data()),a.size()*sizeof(a[0])));};
                read(b.source_floor);read(b.profiles);read(b.sky);read(b.block);
                assert(in.peek()==std::char_traits<char>::eof());
            }
            bench(group ? "off" : "on",inputs,group ? 20 : 18);
        }
    }
    bench("uniform",{blank()},1);
    bench("near",{synthetic(190,false)},1);
    bench("overflow",{synthetic(194,false)},0);
    bench("tail",{synthetic(190,true)},1);
    bench("late_overflow",{synthetic(191,true)},0);
}
