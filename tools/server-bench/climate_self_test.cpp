#include "../../native/src/world/biome_climate.h"
#include <bit>
#include <cstdio>
#include <fstream>
#include <stdexcept>

using namespace mc::climate;

static void check(bool ok) {
    if (!ok) throw std::runtime_error("climate parity fixture failed");
}

int main(int argc,char** argv) {
    check(argc==2 && biomes.size()==65 && !resolve(-1,"custom:plains"));
    std::ofstream out(argv[1],std::ios::binary);
    const auto word=[&](std::uint32_t x) {
        for (int shift : {24,16,8,0}) out.put(static_cast<char>(x>>shift));
    };
    // The first eight little-endian hash bytes for level seed 2357701890557313181.
    constexpr std::uint64_t salt=0x9497d256a04178f7ULL;
    constexpr int heights[]={-64,0,62,63,79,80,81,114,120,126,143,153,159,160,161,
                             167,206,235,240,246,270,318,319};
    int lines=0,rain_count=0,snow_count=0,dry_count=0;
    mc::random::Legacy rng(1234567);
    for (int i=0;i<static_cast<int>(biomes.size());++i) {
        const auto& b=biomes[i];
        check(resolve(i,b.key)==&b && resolve((i+17)%65,b.key)==&b);
        check(i==0 || biomes[i-1].key<b.key);
        out.put(static_cast<char>(b.key.size()));
        out.write(b.key.data(),static_cast<std::streamsize>(b.key.size()));
        word(std::bit_cast<std::uint32_t>(b.downfall));
        for (int n=0;n<256;++n) {
            const auto coord=[&](int edge) {
                return n<9 ? (n-4)*edge : static_cast<int>(rng.bounded(59999999))-29999999;
            };
            const int x=coord(7499999),z=coord(-4);
            for (int y:heights) {
                const auto kind=precipitation(b,x,y,z);
                if (kind==rain) ++rain_count;
                if (kind==snow) ++snow_count;
                if (kind==none) ++dry_count;
                word(x); word(y); word(z);
                word(std::bit_cast<std::uint32_t>(temperature(b,x,y,z)));
                out.put(static_cast<char>(kind));
                out.put(static_cast<char>(corner(salt,x,y,z)));
                ++lines;
            }
        }
    }
    out.close();
    check(out.good() && dry_count && rain_count && snow_count);
    std::printf("Native climate: %d samples (rain=%d snow=%d dry=%d)\n",lines,rain_count,snow_count,dry_count);
}
