// Pure geometry and transaction checks. Run without a JVM or world files.
#include "../../native/src/world/nether_portal.h"
#include "../../native/src/world/large_fireball.h"
#include "../../native/src/world/blaze.h"
#include "../../native/gen/mob_attributes.gen.h"
#include "../../native/src/world/blast_trace.h"

#include <array>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <set>
#include <limits>

namespace {
int checks = 0;
void check(bool actual, const char* expr, int line) {
    ++checks;
    if (!actual) {
        std::fprintf(stderr,"failed line %d: %s\n",line,expr);
        std::exit(1);
    }
}
#define REQUIRE(...) check((__VA_ARGS__), #__VA_ARGS__, __LINE__)
using Coord = std::array<int,3>;

void frames() {
    using namespace mc::nether_portal;
    constexpr std::uint32_t frame_state=3168,air=0;
    for (bool axis : {true,false}) for (int w=2;w<=21;++w) for (int h=3;h<=21;++h) {
        const Shape input{{-17,-31,15},w,h,axis};
        const std::uint32_t gate=axis?6816:6817;
        const auto point=[](Pos p) { return Coord{p.x,p.y,p.z}; };
        std::map<Coord,std::uint32_t> cells;
        input.visit([&](Pos p,bool inner) {
            cells[point(p)]=inner?air:frame_state;
            return true;
        });
        auto read=[&](Pos p) {
            const auto it=cells.find(point(p));
            return it==cells.end()?kMissing:it->second;
        };
        const auto open=[](std::uint32_t state) { return !state; };
        const auto anchor=input.cell(w-1,h-1);
        Shape found{};
        REQUIRE(find(anchor,axis,frame_state,read,open,found));
        REQUIRE(found.start==input.start && found.axis_x==axis && found.width==w && found.height==h);
        REQUIRE(!find(anchor,!axis,frame_state,read,open,found));
        const auto edits=plan(found,gate,read);
        REQUIRE(edits.size()==cells.size()*kWords);
        auto replace=[&](Pos p,std::uint32_t before,std::uint32_t after) {
            auto& value=cells.at(point(p));
            if (value!=before) return false;
            value=after;
            return true;
        };
        // Each malformed boundary and every missing chunk must reject.
        const auto border=input.cell(w,h-1);
        const auto corner=input.cell(-1,-1);
        REQUIRE(read(corner)==kMissing);
        cells[point(border)]=kMissing;
        REQUIRE(!find(anchor,axis,frame_state,read,open,found));
        REQUIRE(!commit(edits,read,replace) && read(input.start)==0);
        cells[point(border)]=frame_state;
        cells[point(input.start)]=1;
        REQUIRE(!find(anchor,axis,frame_state,read,open,found));
        cells[point(input.start)]=0;
        const auto before=cells;
        int n=0;
        REQUIRE(!commit(edits,read,[&](Pos p,int a,int b) {
            if (++n==w*h) return false;
            return replace(p,a,b);
        }));
        REQUIRE(cells==before);
        REQUIRE(commit(edits,read,replace));
        REQUIRE(find(input.start,axis,frame_state,read,[&](auto v){return v==gate;},found));
        REQUIRE(!commit(edits,read,replace));
        REQUIRE(read(input.cell(-1,h-1))==frame_state && read(anchor)==gate);
    }
    for (const auto size : {Coord{1,3,0},Coord{2,2,0},Coord{22,3,0},Coord{2,22,0}}) {
        Shape out{};
        REQUIRE(!find({0,0,0},true,frame_state,[&](Pos p) {
            return p.x>=0 && p.x<size[0] && p.y>=0 && p.y<size[1] ? air : frame_state;
        },[](auto value) {return !value;},out));
    }
}

void rays() {
    using namespace mc::blast;
    REQUIRE(directions().size()==1352u);
    for (const auto& v : directions())
        REQUIRE(std::abs(v.x*v.x+v.y*v.y+v.z*v.z-.09)<1e-7);
    // A flat layer over the entire vertical plane. Nothing behind water,
    // obsidian, bedrock or an unloaded chunk may receive a callback.
    for (auto wall : {86u,3168u,85u,UINT32_MAX,8u}) {
        std::set<Coord> cells;
        int farthest=-99,nearest=99;
        trace(-.5,5.5,-.5,4.f,true,
            [&](int x,int,int) {return x==0 ? wall : 0u;},[] {return .5f;},
            [&](Cell c,bool empty) {
                REQUIRE(empty==(c.state==0));
                REQUIRE(cells.insert({c.x,c.y,c.z}).second);
                nearest=std::min(nearest,c.x);
                farthest=std::max(farthest,c.x);
            });
        REQUIRE(nearest < -4);
        if (wall==8u) REQUIRE(farthest>0 && cells.contains({0,5,-1}));
        else REQUIRE(farthest==-1);
    }
    std::set<Coord> solids;
    trace(.1,0.,.2,3.f,false,[](int x,int,int) { return x==0 ? 8u : 0u; },
        []{return .5f;},[&](Cell block,bool empty) {
            REQUIRE(!empty && block.x==0 && block.state==8);
            REQUIRE(solids.insert({block.x,block.y,block.z}).second);
        });
    REQUIRE(!solids.empty());
    int reads=0;
    for (float power : {-1.f,0.f,33.f,std::numeric_limits<float>::quiet_NaN()}) {
        trace(0.,0.,0.,power,true,[&](int,int,int){++reads;return 0u;},[]{return .5f;},
              [](Cell,bool){REQUIRE(false);});
    }
    REQUIRE(reads==0);
    for (auto block : {6816u,3168u,UINT32_MAX}) {
        trace(-.25,-60.,-.25,6.f,true,[&](int,int,int){return block;},
              []{return .5f;},[](Cell,bool){REQUIRE(false);});
    }
}

void flight() {
    using namespace mc::fireballs;
    auto b=launch(101,1,202,{.5,66.,20.5},{.5,67.,.5});
    REQUIRE(b.valid() && !b.player && b.owner==202 && b.wire==101);
    REQUIRE(b.position.z==16.5 && b.position.y==68.5 && b.velocity.z<0.);
    REQUIRE(std::abs(b.velocity.length2()-.01)<1e-12);
    auto wet=b;
    b.advance(false);
    wet.advance(true);
    REQUIRE(b.velocity.length2()>wet.velocity.length2());
    REQUIRE(std::abs(b.velocity.length2()-.19*.19)<1e-12);
    REQUIRE(std::abs(wet.velocity.length2()-.16*.16)<1e-12);
    b.reflect(1,90.,0.,987);
    REQUIRE(b.owner==1 && b.player && b.last_deflection==987 && std::abs(b.velocity.x+1.)<1e-9);
    const double bad[]{std::numeric_limits<double>::infinity(),0,0};
    const double excessive[]{33.,0.};
    REQUIRE(!b.edit(1,bad,3) && !b.edit(2,excessive,2) && b.valid());
    const double still[]{0.,0.,0.};
    REQUIRE(b.edit(1,still,3));
    const auto origin=b.position;
    b.advance(false);
    REQUIRE((b.position-origin).length2()==0. && b.velocity.length2()==0.);
    REQUIRE(b.edit(0,nullptr,0) && !b.valid() && !b.edit(1,still,3));
    wet.age=kMaxAge-1;
    wet.advance(false);
    REQUIRE(!wet.valid() && wet.removed);
}
void small_fireballs() {
    using namespace mc::mobs;
    using namespace mc::fireballs;
    REQUIRE(!defaults(-1) && !defaults(157) && !defaults(1000000));
    int despawns=0;
    for (int id=0;id<157;++id) {
        const auto* row=defaults(id);
        REQUIRE(row!=nullptr);
        if (!row->peaceful) ++despawns;
    }
    REQUIRE(despawns==37);
    const auto* base=defaults(blaze::type);
    REQUIRE(!base->peaceful && base->fire_immune && base->range*base->range==blaze::range_sq &&
            base->attack==6.f);
    REQUIRE(!defaults(41)->peaceful && defaults(41)->attack==7.f && !defaults(41)->fire_immune);
    REQUIRE(defaults(43)->peaceful && defaults(43)->fire_immune);
    REQUIRE(defaults(112)->peaceful && defaults(112)->fire_immune);
    blaze::Volley volley;
    int cooldown=0;
    for (int tick=0;tick<1780;++tick) {
        if (cooldown>0) --cooldown;
        const int phase=tick%178;
        REQUIRE(volley.advance(cooldown,true,tick==0)==(phase==60 || phase==66 || phase==72));
        REQUIRE(volley.charging()==(phase<78));
    }
    cooldown=0;
    REQUIRE(!volley.advance(cooldown,true,true) && volley.charging());
    cooldown=1;
    REQUIRE(!volley.advance(cooldown,false,false) && !volley.charging() && cooldown==0);
    REQUIRE(!volley.advance(cooldown,true,false) && cooldown==60);
    cooldown=0;
    REQUIRE(!volley.advance(cooldown,true,true) && cooldown==60);
    auto b=launch_small(500,1,6,{.5,64.,3.5},{.5,64.9,.5},[]{return .5;});
    REQUIRE(b.valid() && !b.player && b.wire==500 && b.owner==6 && b.dimension==1);
    REQUIRE(b.type()==118 && b.power==0. && b.fire);
    REQUIRE(b.position.x==.5 && std::abs(b.position.y-65.4)<1e-9 && b.position.z==3.5);
    REQUIRE(std::abs(b.velocity.z+.1)<1e-9 && b.velocity.x==0 && b.velocity.y==0);
    b.reflect(99,1.,2.,3);
    REQUIRE(b.owner==6 && !b.player && b.last_deflection==0);
    const double power[]{1.,1.},dry[]{0.,0.},clear[]{0.,0.},owner[]{9.,1.};
    const double fraction[]{.5,0.},missing[]{0.,1.},invalid[]{2147483648.,1.};
    REQUIRE(!b.edit(2,power,2) && b.edit(2,dry,2) && !b.fire);
    REQUIRE(!b.edit(3,fraction,2) && !b.edit(3,missing,2) && !b.edit(3,invalid,2));
    REQUIRE(b.edit(3,owner,2) && b.owner==9 && b.player && b.valid());
    REQUIRE(b.edit(3,clear,2) && b.owner==0 && !b.player && b.valid());
}
} // namespace

int main() {
    frames();
    rays();
    flight();
    small_fireballs();
    std::printf("PASS %d assertions across 760 portals, blast rays and fireball flight\n",checks);
}
