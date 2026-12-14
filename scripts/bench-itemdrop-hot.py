"""Run an MSVC C++20 differential test and microbench for itemdrop_merge_pass.

Use --baseline to identify the old, unoptimized tree. No server, world, or generated
assets are needed. All local build outputs go under build/drop-hot.
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build/drop-hot'
HEADER = 'native/src/bridge/itemdrop.h'

HARNESS = r'''
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdio>
#include <random>
#include <cstring>
#include "itemdrop.h"
// Null-store tests must not reach the collision backend.
static unsigned unexpected_store_reads = 0;
extern "C" uint32_t mc_store_get(const mc_chunk_store*, int, int, int) {
    ++unexpected_store_reads;
    return 0;
}
namespace mcchajian::bridge::hot {
alignas(64) ItemDropBlock g_itemdrop_block{};
std::uint8_t g_itemdrop_solid_by_state[kItemDropSolidStateCap]{};
// Both variants share every helper, changing only merge_pass for the A/B.
@REFERENCE@
}
using namespace mcchajian::bridge::hot;
using Clock = std::chrono::steady_clock;
alignas(64) ItemDropBlock input, ref;
static_assert(__cplusplus >= 202002L);
static constexpr int rounds = 401;
static constexpr const char* cases[] = {"empty", "sparse8", "far100", "far128", "far128patch",
    "near128", "near128patch", "near128diff", "full128", "mixed128", "split128", "vertical128"};
static void init(int kind, unsigned seed) {
    std::memset(&input, 0, sizeof(input));
    input.header.merge_interval = 5;
    input.header.tick_total = 4;
    input.header.timeout_ticks = 6000;
    std::mt19937 rng(seed);
    for (unsigned i = 0; i < kItemDropCapacity; ++i) {
        auto& c = input.core[i]; auto& e = input.extra[i];
        if (kind == 0 || (kind == 1 && i % 17 != 0) || (kind == 2 && i >= 100)) continue;
        c.id = 1 + i; c.x = 2.5 + (i % 20)*2; c.z = 2.5 + (i / 20)*2; c.y = 120;
        e.item_id = 7; e.count = 1; e.pickup_delay = i; e.thrower_entity_id = 500 + i;
        if (kind >= 5 && kind <= 9) c.x = c.z = 0;
        if (kind == 8) e.count = 64;
        if (kind == 9) e.item_id += i;
        if (kind == 10) { c.x = (i % 9)*0.25; c.z = (i % 5)*0.25; e.count = 31 + (i % 4); }
        if (kind == 11) { c.x = c.z = 0; c.y = i; }
        if (kind == 4 || kind == 6 || kind == 7) {
            e.nbt_len = MC_ITEMDROP_NBT_STRIDE;
            std::memset(input.nbt[i], 0x45, e.nbt_len);
            if (kind == 7) input.nbt[i][e.nbt_len-1] = static_cast<unsigned char>(i);
        }
        if (kind == -1) {
            if (rng()%100 < seed%80) c.id = (rng()%5 == 0) ? kItemDropClaimId : 0;
            const int density = (seed % 7 == 0) ? 128 : ((seed % 7 == 1) ? 1 : 5);
            c.x = (static_cast<int>(rng()%density)-2)*0.5;
            c.z = (static_cast<int>(rng()%density)-2)*0.25;
            c.y = (static_cast<int>(rng()%density)-2)*0.25;
            if (seed%7 == 2) c.x += (rng()%2 ? 1.0 : -1.0)*1e-15;
            if (seed%7 == 3) c.x += 3e7;
            if (seed%7 == 4) c.x += 2147482976.0;
            if (seed%7 == 5) c.z -= 2147482976.0;
            if (seed%7 == 6) c.x += 32.0;
            e.item_id = 1 + (rng()%(1+seed%6)); e.count = 1 + (rng()%(1+seed%64));
            e.nbt_len = (rng()%3 == 0 ? 0 : (seed%2 ? 7 : MC_ITEMDROP_NBT_STRIDE));
            if (e.nbt_len) input.nbt[i][e.nbt_len-1] = static_cast<unsigned char>(rng()%3);
        }
    }
}
// Force a fresh input before each timed call. nullptr store = real free-fall fast case.
template<bool base, bool tick> __declspec(noinline) static void run() {
    if constexpr (tick) {
        if constexpr (base) reference_tick(nullptr); else itemdrop_tick_once(nullptr);
    } else {
        if constexpr (base) reference_merge(); else itemdrop_merge_pass();
    }
}
static void verify(int kind, unsigned seed) {
    init(kind, seed);
    g_itemdrop_block = input; run<true,false>(); ref = g_itemdrop_block;
    g_itemdrop_block = input; run<false,false>();
    if (std::memcmp(&ref, &g_itemdrop_block, sizeof(ref))) {
        std::fprintf(stderr, "FAIL merge kind=%d seed=%u\n", kind, seed); std::exit(2);
    }
    g_itemdrop_block = input; run<true,true>(); ref = g_itemdrop_block;
    g_itemdrop_block = input; run<false,true>();
    if (std::memcmp(&ref, &g_itemdrop_block, sizeof(ref))) {
        std::fprintf(stderr, "FAIL tick kind=%d seed=%u\n", kind, seed); std::exit(2);
    }
}
template<bool tick> static void bench(int kind) {
    init(kind, 1);
    std::array<long long,rounds> a{}, b{};
    for (int i=-30; i<rounds; ++i) {
        for (int j=0; j<2; ++j) {
            bool old = ((i+j)&1) != 0;
            g_itemdrop_block = input;
            auto start = Clock::now();
            if (old) run<true,tick>(); else run<false,tick>();
            auto elapsed = std::chrono::duration_cast<std::chrono::nanoseconds>(Clock::now()-start).count();
            if (i>=0) (old?a:b)[i] = elapsed;
        }
    }
    std::sort(a.begin(),a.end()); std::sort(b.begin(),b.end());
    std::printf("%-15s %-6s old/new ns p50=%lld/%lld p95=%lld/%lld\n",cases[kind],tick?"tick":"merge",a[rounds/2],b[rounds/2],a[rounds*95/100],b[rounds*95/100]);
}
int main() {
    for (int i=0; i<static_cast<int>(std::size(cases)); ++i) verify(i,0);
    for (unsigned i=0; i<4096; ++i) verify(-1,i);
    std::printf("PASS byte equivalence: 4096 randomized + %zu fixed, bytes=%zu\n",std::size(cases),sizeof(input));
    for (int i=0; i<static_cast<int>(std::size(cases)); ++i) { bench<false>(i); bench<true>(i); }
    return unexpected_store_reads == 0 ? 0 : 3;
}
'''

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--baseline', default='2088613ecdd2625d8e742bc6eb62eee350be10e6')
    parser.add_argument('--vcvars', type=Path, help='vcvars64.bat if not running in a developer shell')
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    old = subprocess.check_output(['git','show',f'{args.baseline}:{HEADER}'], cwd=ROOT).decode('utf-8')
    start = old.index('__forceinline void itemdrop_merge_pass()')
    end = old.index('\n}', old.index('__forceinline void itemdrop_tick_once(', start)) + 2
    reference = (old[start:end].replace('itemdrop_merge_pass()', 'reference_merge()')
                 .replace('itemdrop_tick_once(', 'reference_tick('))
    (OUT/'bench.cpp').write_text(HARNESS.replace('@REFERENCE@',reference),encoding='utf-8')
    compile_cmd = 'cl /nologo /O2 /Ob1 /MD /DNDEBUG /EHsc /std:c++20 /Zc:__cplusplus /utf-8 /W4 /permissive- /I"../../native/include" /I"../../native/src/bridge" bench.cpp /Fe:bench.exe'
    if args.vcvars:
        compile_cmd = f'call "{args.vcvars.resolve()}" >nul && ' + compile_cmd
    elif not shutil.which('cl'):
        parser.error('Pass --vcvars <path to vcvars64.bat> or use a developer shell')
    (OUT/'build.cmd').write_text('@echo off\n'+compile_cmd+'\n', encoding='utf-8')
    subprocess.run(['cmd.exe','/d','/c','build.cmd'],cwd=OUT,check=True)
    result = subprocess.check_output([str(OUT/'bench.exe')], cwd=OUT, text=True)
    (OUT/'result.txt').write_text(result,encoding='utf-8')
    print(result,end='')

if __name__ == '__main__':
    main()
