#include "../../native/src/world/spawn_rules.h"
#include <cassert>
#include <cstdio>
#include <fstream>
#include <string>

int main(int argc,char** argv) {
    namespace s=mc::spawning;
    using namespace std::string_view_literals;
    if (argc!=2) return 2;
    std::ifstream oracle(argv[1],std::ios::binary);
    static_assert(std::endian::native==std::endian::little);
    static_assert(std::size(s::index::biomes)==65);
    static_assert(std::size(s::index::names)==41);
    static_assert(s::index::states==29671);
    for (unsigned i=0;i<s::index::states;++i) {
        std::uint64_t mask[3]{};
        if (!oracle.read(reinterpret_cast<char*>(mask),sizeof(mask))) return 3;
        const auto state=s::profile(i);
        assert(state.support==mask[0] && state.clear==mask[1] && state.pasture==mask[2]);
    }
    assert(oracle.peek()==std::char_traits<char>::eof());
    assert(!s::profile(29671).support && !s::profile(65535).clear && !s::profile(~0u).pasture);
    unsigned rolls=0;
    int n=0;
    for (const auto& b:s::index::biomes) {
        assert(s::resolve(n,b.key)==&b && s::resolve(n+3,b.key)==&b && s::resolve(-1,b.key)==&b);
        for (const auto group:{b.monsters,b.creatures}) {
            assert(!s::choose(group,group.total) && !s::choose(group,~0u));
            unsigned sum=0;
            for (unsigned i=0;i<group.count;++i) {
                const auto& row=s::index::entries[group.start+i];
                assert(row.low>0 && row.low<=row.high && row.species<std::size(s::index::names));
                assert(row.cumulative>sum);
                while (sum<row.cumulative) {
                    assert(s::choose(group,sum)==&row);
                    ++sum;
                    ++rolls;
                }
            }
            assert(sum==group.total);
        }
        ++n;
    }
    assert(!s::resolve(0,"plugin:custom"));
    assert(!s::resolve(-1,"minecraft:deep_dark")->monsters.total);
    assert(!s::resolve(-1,"minecraft:mushroom_fields")->monsters.total);
    const auto swamp=s::resolve(-1,"minecraft:swamp")->monsters;
    const auto snowy=s::resolve(-1,"minecraft:snowy_plains")->monsters;
    const auto desert=s::resolve(-1,"minecraft:desert")->monsters;
    const auto weight=[](const auto& group,std::string_view mob) {
        int total=0;
        for (unsigned i=0;i<group.total;++i) total+=mob==s::index::names[s::choose(group,i)->species];
        return total;
    };
    assert(weight(swamp,"bogged")==30 && weight(swamp,"slime")==101);
    assert(weight(desert,"parched")==50 && weight(desert,"husk")==80 && !weight(desert,"stray"));
    assert(weight(snowy,"stray")==80 && weight(snowy,"skeleton")==20);
    assert(!s::dark(-1,11,false,31,7) && !s::dark(256,11,false,31,7));
    assert(s::brightness(-1,0)==-1 && s::brightness(15,11)==4);
    unsigned attempts=0;
    for (int packed=0;packed<256;++packed) for (int dim=0;dim<=11;++dim)
        for (bool storm:{false,true}) {
            const int sky=packed&15, block=packed>>4;
            const int brightness=std::max(sky-(storm?10:dim),block);
            int passes=0;
            for (unsigned r=0;r<256;++r) {
                passes+=s::dark(packed,dim,storm,r/8,r%8);
                ++attempts;
            }
            assert(passes==(!block ? (32-sky)*std::max(0,8-brightness) : 0));
        }
    for (int dim=-1;dim<=16;++dim) for (const bool storm : {false,true}) {
        assert(s::daylight_decides(dim,storm)==(!storm && dim>=0 && dim<=6));
        if (!s::daylight_decides(dim,storm)) continue;
        for (int block=0;block<=15;++block) {
            const int full=(block<<4)|15;
            assert(s::brightness(full,dim)>8 && s::brightness(15,dim)>8);
            for (unsigned r=0;r<256;++r) {
                assert(!s::dark(full,dim,storm,r/8,r%8));
                assert(!s::dark(15,dim,storm,r/8,r%8));
            }
        }
    }
    struct Player { double x,y,z; };
    constexpr Player audience[]{{.5,65,.5},{40.5,65,.5}};
    assert(!s::outside_players(audience,2,24,65,0));
    assert(s::outside_players(audience,1,24,66,0));
    assert(!s::outside_players(audience,2,25,65,0));
    assert(s::outside_players(audience,2,-25,65,0));
    assert(s::moon(-1)==.75 && s::moon(0)==1. && s::moon(4)==0.);
    std::printf("PASS spawn table %u states x %zu species, %d biomes, %u weighted outcomes, %u light trials\n",
                s::index::states,std::size(s::index::names),n,rolls,attempts);
}
