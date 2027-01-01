// Compare every native query with fresh, uncompressed values read directly
// from the release server by BlastProbe. No bridge, registry, or world needed.
#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <limits>
#include "blast_resistance.h"

namespace {
using namespace mc::blast;

static_assert(known(29670) && !known(29671));
static_assert(air(0) && air(15090) && air(15091));
static_assert(!air(3169) && resistance(3169)==0.);
static_assert(resistance(1)==6. && resistance(8)==static_cast<double>(.6f));
static_assert(resistance(85)==3600000. && unbreakable(85)); // Bedrock
static_assert(resistance(6816)==0. && unbreakable(6816) && !air(6816)); // Nether portal
static_assert(resistance(3168)==1200. && !unbreakable(3168)); // Obsidian
static_assert(resistance(86)==100. && has_fluid(86) && resistance(102)==100.);
static_assert(resistance(13128)==100. && has_fluid(13128)); // Waterlogged oak slab
static_assert(resistance(13129)==3. && !has_fluid(13129)); // Dry oak slab
static_assert(resistance(29499)==1200. && has_fluid(29499)); // Heavy core wins
static_assert(resistance(12331)==3600000.75 && unbreakable(12331));
static_assert(resistance(9260)==2. && !has_fluid(9260)); // Water cauldron

void require(bool ok, unsigned state, int line) {
    if (!ok) {
        std::fprintf(stderr,"FAIL blast state=%u line=%d\n",state,line);
        std::exit(1);
    }
}
#define CHECK(expr) require((expr),state,__LINE__)

std::uint32_t read32(std::istream& in) {
    unsigned char bytes[4]{};
    in.read(reinterpret_cast<char*>(bytes),4);
    if (!in) { std::fprintf(stderr,"Truncated Java oracle\n"); std::exit(1); }
    return (std::uint32_t(bytes[0])<<24) | (std::uint32_t(bytes[1])<<16) |
           (std::uint32_t(bytes[2])<<8) | std::uint32_t(bytes[3]);
}
float number(std::istream& in) { return std::bit_cast<float>(read32(in)); }

} // namespace

int main(int argc,char** argv) {
    if (argc!=2) return 2;
    std::ifstream in(argv[1],std::ios::binary);
    unsigned state=0, empty=0, protected_count=0, fluids=0, wet=0, stronger=0;
    const auto total=read32(in);
    CHECK(total==29671);
    for (;state<total;++state) {
        const float block=number(in);
        const float liquid=number(in);
        const float hardness=number(in);
        const int present=in.get();
        const float oracle=number(in);
        CHECK(present==0 || present==1);
        CHECK(known(state) && std::isfinite(resistance(state)));
        CHECK(resistance(state)==oracle && resistance(state)==(std::max)(block,liquid));
        CHECK(air(state)==(present==0));
        CHECK(unbreakable(state)==(hardness<0));
        CHECK(has_fluid(state)==(liquid>0));
        empty+=air(state);
        protected_count+=unbreakable(state);
        fluids+=has_fluid(state);
        wet+=liquid>block;
        stronger+=liquid>0 && block>liquid;
    }
    CHECK(in.peek()==std::char_traits<char>::eof());
    CHECK(empty==3 && protected_count==116 && fluids==10552 && wet==10498 && stronger==22);
    for (auto outside : {total,total+1,65535u,65536u,0x80000000u,0xffffffffu}) {
        state=outside;
        CHECK(!known(state) && !air(state) && !has_fluid(state) && !unbreakable(state));
        CHECK(std::isinf(resistance(state)) && resistance(state)>0.);
    }
    std::printf("PASS blast parity states=%u empty=%u negative_hardness=%u fluid=%u stronger_fluid=%u stronger_block=%u\n",
                total,empty,protected_count,fluids,wet,stronger);
}
