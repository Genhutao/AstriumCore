// Real pool, combat, generated collision data, mob AI and save format.
// The synthetic floor and wall, disabled JVM and game rule are the fixtures.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>
#include "mcchajian/registry/api.h"
#include "mcchajian/bridge/abi.h"
#include "entitypool.h"
#include "combat.h"
#include "itemdrop.h"
#include "furnace_data.h"
#include "gameplay_rules.h"
#include "ghast.h"
#include "skeleton.h"
#include "enderman.h"
#include "mob_worlds.h"
#include "mob_spawn_fixture.h"
#include "spawner_light.h"

struct mc_chunk_store {
    bool loaded = true, wall = false, short_room = false, fluid = false, bricks = false;
    int missing_x = 999;
    bool tunnel = false, water = false;
    int shore = 0;
};

namespace {
using namespace mc::mobs;
namespace hot = mcchajian::bridge::hot;
mc_chunk_store worlds[3];
std::array<std::uint16_t,4096> floor_cells{}, wall_cells{};
unsigned checks = 0, candidates = 0, rejected = 0;
bool can_spawn = true, forgive = true, universal = false;
int admit = 0;

void check(bool ok, const char* text, int line) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr,"FAIL %d %s\n",line,text);
        std::exit(1);
    }
}
#define CHECK(expr) check(static_cast<bool>(expr),#expr,__LINE__)

void reset() {
    mob_fixture::cages.reset();
    mob_fixture::warped = false;
    mob_fixture::adjacent.reset();
    mob_fixture::writes = mob_fixture::lookups = 0;
    for (auto& w : worlds) w = {};
    CHECK(mc_mobs_init(worlds) == 0);
    mc_mobs_set_natural_spawning(0);
    mc_mobs_set_loot_enabled(1);
    can_spawn = true;
    candidates = rejected = 0;
    admit = 0;
}

mc_mob_view only(int type = kGhastType) {
    mc_mob_view views[2]{};
    CHECK(snapshot(1,views,2)==1);
    CHECK(views[0].net_type==type);
    mc_mob_view ref{};
    int dim = -1;
    CHECK(lookup(views[0].wire_id,dim,ref) && dim==1 && ref.net_type==type);
    CHECK((views[0].flags&MC_MOB_FLAG_CHARGING)==(ref.flags&MC_MOB_FLAG_CHARGING));
    std::vector<std::int64_t> rows;
    plugin_snapshot(1,ref.wire_id,rows,true);
    CHECK(rows.size()==8 && ((rows.back()>>32)&0xffff)==0);
    CHECK(((rows.back()>>48)&1)==((ref.flags&MC_MOB_FLAG_CHARGING)!=0));
    CHECK(views[0].hostile && (views[0].flags&MC_MOB_FLAG_HOSTILE));
    return views[0];
}

bool gate(int dimension, int wire, int origin) {
    ++candidates;
    CHECK(dimension==1 && origin==static_cast<int>(Origin::natural));
    const int type = mc_mobs_net_type(wire);
    CHECK(type==kGhastType || type==154 || type==14 || type==41);
    CHECK(mc_mobs_wire_y(wire)==(type==kGhastType ? 67. : 65.));
    if (type==kGhastType && admit!=kGhastType) ++rejected;
    return type==admit;
}

void spawns(const char* dir) {
    reset();
    auto& w = worlds[1];
    const mc_mob_player observer{99,8.5,65.,8.5};
    const TargetState observer_state{1.62,false};
    const auto spawn = [&](int i) { tick(1,i*20,&w,&observer,1,6000,&observer_state,gate); };
    can_spawn = false;
    mc_mobs_set_natural_spawning(1);
    spawn(1);
    CHECK(!candidates);
    can_spawn = true;
    w.short_room = true;
    CHECK(!ghast::clearance(&w,8,65,8));
    for (int i=1;i<=150;++i) spawn(i);
    CHECK(!rejected && candidates==150);
    w.short_room = false;
    w.missing_x = -1;
    CHECK(!ghast::clearance(&w,0,65,8));
    w.missing_x = 999;
    w.fluid = true;
    CHECK(!ghast::clearance(&w,8,65,8));
    w.fluid = false;
    CHECK(ghast::clearance(&w,8,65,8) && !ghast::clearance(&w,8,122,8));
    for (int i=151;i<=500;++i) spawn(i);
    CHECK(rejected>0 && candidates==500);
    mc_mob_view view{};
    CHECK(snapshot(1,&view,1)==0);
    admit = kGhastType;
    for (int i=501;i<=1000 && snapshot(1,&view,1)==0;++i) spawn(i);
    const auto ghast = only();
    CHECK(ghast.health==10 && !(ghast.flags&(MC_MOB_FLAG_ON_GROUND|MC_MOB_FLAG_CHARGING)));
    CHECK(mc_mobs_save(dir)==1);
    reset();
    worlds[1].loaded=false;
    CHECK(mc_mobs_load(dir)==1 && snapshot(1,&view,1)==0);
    worlds[1].loaded=true;
    tick(1,10,&w,&observer,1,6000,&observer_state,gate);
    CHECK(!candidates && only().wire_id!=ghast.wire_id);
    reset();
    w.bricks = true;
    admit = 14;
    mc_mobs_set_natural_spawning(1);
    spawn(1);
    CHECK(only(14).health==20);

    reset();
    mob_fixture::warped = true;
    admit = 41;
    mc_mobs_set_natural_spawning(1);
    w.tunnel = true;
    for (int i=1;i<=20;++i) spawn(i);
    CHECK(!candidates && !snapshot(1,&view,1));
    w.tunnel = false;
    spawn(21);
    CHECK(candidates==1 && only(41).health==40);
}

bool pack_gate(int dimension, int wire, int origin) {
    CHECK(gate(dimension,wire,origin) && mc_mobs_net_type(wire)==41);
    const double x=mc_mobs_wire_x(wire), z=mc_mobs_wire_z(wire);
    const double distance=std::hypot(x-8.5,z-8.5);
    CHECK(distance >= 14.-std::sqrt(.5) && distance <= 40.+std::sqrt(.5));
    mc_mob_view current[9]{};
    const int n=snapshot(1,current,9);
    CHECK(n <= 8);
    double potential=0.;
    for (int i=0;i<n;++i) {
        const auto& other=current[i];
        if (other.wire_id==static_cast<unsigned>(wire)) continue;
        const double dx=std::floor(x)-std::floor(other.x);
        const double dz=std::floor(z)-std::floor(other.z);
        CHECK(other.net_type==41 && other.y==65 && (dx!=0. || dz!=0.));
        potential+=1./std::hypot(dx,dz);
    }
    CHECK(potential <= .12);
    return true;
}

void packs() {
    const mc_mob_player observer{99,8.5,65.,8.5};
    const TargetState observer_state{1.62,false};
    bool group=false;
    for (int skip=0;skip<48;++skip) {
        reset();
        mob_fixture::warped=true;
        mc_mobs_set_natural_spawning(1);
        for (int i=0;i<skip;++i)
            tick(1,i*20,&worlds[1],&observer,1,6000,&observer_state,gate);
        // Vetoing the first candidate prevents any pack rerolls.
        CHECK(candidates==static_cast<unsigned>(skip));
        admit=41;
        candidates=0;
        for (int i=0;i<16;++i) {
            const unsigned before=candidates;
            tick(1,(skip+i)*20,&worlds[1],&observer,1,6000,&observer_state,pack_gate);
            group |= candidates-before>1;
            CHECK(candidates-before<=4 && candidates<=8);
        }
        mc_mob_view views[9]{};
        CHECK(candidates>1 && snapshot(1,views,9)==static_cast<int>(candidates));
    }
    CHECK(group);
}

void shorelines() {
    for (const int kind : {1,2}) {
        reset();
        auto& w = worlds[1];
        w.shore = kind;
        CHECK(summon(1,"enderman",8.5,65.,8.5)>0);
        const mc_mob_player observer{99,8.5,65.,8.5};
        mc_mob_view v{};
        for (int i=1;i<=200;++i) {
            tick(1,i,&w,&observer,1,6000,nullptr,nullptr);
            CHECK(snapshot(1,&v,1)==1 && v.net_type==41 && v.y==65);
            CHECK(std::abs(v.x-8.5)<.201 && std::abs(v.z-8.5)<.201);
        }
        w.shore = 0;
        for (int i=201;i<=231;++i) tick(1,i,&w,&observer,1,6000,nullptr,nullptr);
        CHECK(snapshot(1,&v,1)==1 && std::hypot(v.x-8.5,v.z-8.5)>1.);
    }
}

bool cage_gate(int dimension, int wire, int origin) {
    ++candidates;
    CHECK(dimension==1 && origin==static_cast<int>(Origin::spawner));
    int x=0,y=0,z=0;
    CHECK(spawner_source(1,wire,x,y,z) && x==8 && y==65 && z==8);
    CHECK(!spawner_source(0,wire,x,y,z) && !spawner_source(1,wire+1,x,y,z));
    CHECK(mc_mobs_net_type(wire)==14);
    if (admit == -1) mob_fixture::cages.reset();
    return admit!=0;
}

void cages(const char* dir) {
    reset();
    auto& w = worlds[1];
    mc::chunkdata::Spawner entry;
    entry.x=8; entry.y=65; entry.z=8;
    entry.data = std::make_shared<mc::chunkdata::Bytes>(3);
    entry.delay=2; entry.limit=1; entry.min_delay=7; entry.max_delay=9;
    auto install = [&] { mob_fixture::cages = std::make_shared<mc::chunkdata::Spawners>(1,entry); };
    auto delay = [&] { return mob_fixture::cages->front().delay; };
    install();
    mc_mob_player p[]{{11,8.5,65.5,21.5},{12,8.5,65.5,20.5}};
    TargetState state[]{{1.62,false},{1.62,false}};
    int t=0;
    auto step = [&](int count=2) { tick(1,++t,&w,p,count,6000,state,cage_gate); };
    CHECK(needs_tick(1));
    // The shared fixture bypasses the loaded-chunk index. An inert row in
    // an otherwise active chunk must still be skipped without a timer write.
    step();
    CHECK(delay()==2 && !mob_fixture::writes && !candidates);
    entry.entity_type=14;
    install();
    step(0);
    can_spawn = false;
    step();
    can_spawn = true;
    w.loaded = false;
    step();
    w.loaded = true;
    p[0].z = 24.5;
    step(1);
    CHECK(delay()==2 && mob_fixture::writes==0 && !candidates);
    p[0].z = 24.49;
    step(1);
    CHECK(delay()==1);
    step();
    CHECK(delay()==0 && !candidates && mob_fixture::writes==2);
    mc_mob_view view{};
    for (int i=0;i<12 && !candidates;++i) step();
    CHECK(candidates==1 && !snapshot(1,&view,1) && delay()>=7 && delay()<=8);
    const int cooldown=delay();
    for (int i=0;i<cooldown;++i) step();
    CHECK(!delay() && candidates==1);
    admit=-1;
    for (int i=0;i<12 && candidates==1;++i) step();
    CHECK(candidates==2 && !mob_fixture::cages && !snapshot(1,&view,1));
    int x=0,y=0,z=0;
    CHECK(!spawner_source(1,0,x,y,z));
    install();
    admit=14;
    for (int i=0;i<14 && candidates==2;++i) step();
    const auto spawned = only(14);
    CHECK(candidates==3 && !spawner_source(1,static_cast<int>(spawned.wire_id),x,y,z));
    for (int i=0;i<10;++i) step();
    CHECK(candidates==3 && only(14).wire_id==spawned.wire_id);
    CHECK(mc_mobs_save(dir)==1);
    reset();
    CHECK(mc_mobs_load(dir)==1);
    step();
    CHECK(!candidates && only(14).wire_id!=spawned.wire_id);
}

void cage_types() {
    using namespace mc::spawners;
    constexpr const char* accepted[] = {
        "blaze", "silverfish", "zombified_piglin", "bogged", "cave_spider", "creeper",
        "enderman", "husk", "parched", "skeleton", "spider", "stray", "witch",
        "wither_skeleton", "zombie", "zombie_villager", "cow", "pig", "chicken", "sheep"
    };
    int supported=0;
    for (int i=0;i<256;++i) if (rule(i)!=Rule::unsupported) ++supported;
    CHECK(supported==static_cast<int>(std::size(accepted)));
    for (auto name : accepted) {
        const int id=plain_type(name);
        CHECK(id>=0 && mc_mob_type_by_id(id) && std::string_view(mc_mob_type_by_id(id)->name)==name);
        CHECK(plain_type((std::string("minecraft:")+name).c_str())==id);
        CHECK(plain_type((std::string("mod:")+name).c_str())==kUnsupported);
    }
    for (auto name : {"", "COW", "minecraft:ZOMBIE", "minecraft:minecraft:blaze",
                      "player", "ender_dragon", "item", "wither", "drowned", "armor_stand"})
        CHECK(plain_type(name)==kUnsupported);
    CHECK(!visible_type(16,766) && visible_type(16,767));
    CHECK(!visible_type(97,773) && visible_type(97,774));
    CHECK(visible_type(150,735) && visible_type(154,735));
    CHECK(lit(Rule::any_light,0,255,0,false,0));
    CHECK(lit(Rule::piglin,1,-1,0,false,0));
    for (int level=0;level<=15;++level) {
        const int block=16*level;
        CHECK(lit(Rule::pasture,0,level,11,false,0)==(level>=9));
        CHECK(lit(Rule::pasture,1,block,0,false,0)==(level>=9));
        CHECK(lit(Rule::dark,0,block,0,false,255)==(level==0));
        CHECK(lit(Rule::dark,0,level,0,false,255)==(level<=7));
        CHECK(lit(Rule::dark,1,block,0,false,255)==(level<=7));
        CHECK(lit(Rule::dark,2,block,0,false,255)==(level==0));
        CHECK(lit(Rule::dark,2,level,0,false,255));
        CHECK(lit(Rule::dark,2,level,0,false,0)==(level==0));
    }
    for (int dim=0;dim<3;++dim) {
        CHECK(!lit(Rule::dark,dim,-1,0,false,255));
        CHECK(!lit(Rule::pasture,dim,-1,0,false,255));
        CHECK(!lit(Rule::unsupported,dim,0,0,false,255));
    }
    CHECK(lit(Rule::dark,0,15,0,true,255));
    CHECK(!lit(Rule::dark,0,15,0,true,0));
}

void cage_batches() {
    using namespace mc::chunkdata;
    reset();
    const auto rows=[](int size,int delay) {
        auto out=std::make_shared<Spawners>();
        for (int i=0;i<size;++i) {
            auto& row=out->emplace_back();
            row.x=i%16; row.y=65; row.z=i/16;
            row.delay=delay; row.entity_type=14;
            row.data=std::make_shared<Bytes>(3);
        }
        return out;
    };
    auto& active=mob_fixture::cages;
    active=rows(256,200);
    std::vector<mc_mob_player> people(512);
    for (int i=0;i<512;++i) people[i]={i+1,8.5,67.,8.5};
    int now=0;
    const auto step=[&] {
        tick(1,++now,&worlds[1],people.data(),static_cast<int>(people.size()),6000);
    };
    step();
    CHECK(mob_fixture::lookups==9 && mob_fixture::writes==1);
    for (const auto& row : *active) CHECK(row.delay==199);

    // Viewers on both sides of a boundary must see a single timer, and a
    // full stack of ready cages cannot suppress a lone adjacent one forever.
    people.back().x=16.5;
    auto adjacent=rows(1,80);
    adjacent->front().x=16;
    mob_fixture::adjacent=adjacent;
    mob_fixture::lookups=0;
    step();
    CHECK(mob_fixture::lookups==12 && mob_fixture::writes==3);
    CHECK(mob_fixture::adjacent->front().delay==79);
    for (const auto& row : *active) CHECK(row.delay==198);
    active=rows(256,-1);
    for (int round=1;round<=4;++round) {
        step();
        CHECK(std::count_if(active->begin(),active->end(),[](const auto& row){return row.delay>0;})==round*64);
    }
    CHECK(mob_fixture::adjacent->front().delay==78);
    step();
    CHECK(mob_fixture::adjacent->front().delay==77);

    // An event changes a later timer in the same chunk. Previously queued
    // timers are visible to the callback and a stale row must be ignored.
    auto group=rows(5,100);
    group->at(2).delay=0;
    group->at(2).x=8;
    group->at(2).z=8;
    active=group;
    mob_fixture::adjacent.reset();
    people.resize(1);
    people[0].z=12.5;
    for (int i=0;i<24 && !candidates;++i) {
        tick(1,++now,&worlds[1],people.data(),1,6000,nullptr,[](int,int,int) {
            ++candidates;
            const auto before=mob_fixture::cages;
            CHECK(before->at(0).delay==before->at(3).delay-1);
            auto next=std::make_shared<Spawners>(*before);
            next->at(3).data=std::make_shared<Bytes>(4);
            next->at(3).delay=492;
            mob_fixture::cages=next;
            return false;
        });
    }
    CHECK(candidates==1 && active->at(3).delay==492 && active->at(4).delay==active->at(0).delay);
}

void archers() {
    CHECK(!skeleton::archer(146));
    struct Variant { const char* name; int id,effect; };
    for (const auto v : {Variant{"skeleton",115,0},Variant{"stray",128,1},
                         Variant{"bogged",16,2},Variant{"parched",97,3}}) {
        CHECK(skeleton::archer(v.id) && skeleton::tipped(v.id)==v.effect);
        for (int difficulty : {1,2,3}) {
            reset();
            auto& w=worlds[1];
            CHECK(summon(1,v.name,3.5,65.,8.)>0);
            mc_mob_player players[]{{4,3.,65.,8.},{5,10.,65.,8.}};
            TargetState states[]{{1.62,false},{1.62,true}};
            mc_mob_attack_event shot{};
            unsigned now=0;
            const auto advance=[&](bool fire=false,double range=7.) {
                const auto m=only(v.id);
                players[1].x=m.x+range;
                players[1].z=m.z;
                tick(1,++now,&w,players,2,6000,states,nullptr,false,difficulty);
                CHECK(take_attacks(1,&shot,1)==(fire?1:0));
                if (fire) CHECK(!shot.damage && shot.wire_id==m.wire_id &&
                               shot.pool_slot==m.pool_slot && shot.target_player_entity_id==players[1].entity_id);
                return (only(v.id).flags&MC_MOB_FLAG_DRAWING)!=0;
            };
            for (int n=0;n<19;++n) CHECK(advance());
            w.wall=true;
            CHECK(!advance());
            w.wall=false;
            CHECK(advance());
            states[1].attackable=false;
            CHECK(!advance());
            states[1].attackable=true;
            for (int n=0;n<17;++n) CHECK(advance());
            players[1].entity_id=6;
            for (int n=0;n<20;++n) CHECK(advance(false,1.));
            CHECK(!advance(true,1.)); // Close range still shoots, never a melee swing.
            const int wait=(difficulty==3?20:40)+(v.effect>=2 ? 30 : 0);
            for (int n=1;n<wait;++n) CHECK(!advance());
            for (int n=0;n<20;++n) CHECK(advance());
            CHECK(!advance(true));
            const auto shotline=skeleton::aim(12.,-1.,0.,difficulty,[] {return .5;});
            CHECK(std::abs(std::hypot(shotline.vx,shotline.vy)-1.6)<1.e-6 && !shotline.vz);
            CHECK(shotline.vy>0. && std::abs(shotline.damage-(2.+.11*difficulty))<1.e-6);
            for (int n=0;n<75;++n) CHECK(!advance(false,15.01));
        }
    }
}

void combat(const char* dir) {
    reset();
    auto& w = worlds[1];
    CHECK(summon(1,"ghast",0.,69.,8.)>0);
    mc_mob_player players[2]{{4,0.,69.,7.},{5,0.,69.,8.}};
    TargetState states[2]{{1.62,false},{1.62,true}};
    mc_mob_attack_event events[2]{};
    int step = 0;
    const auto advance = [&](double dx, double dy, bool shot = false) {
        const auto m = only();
        players[1] = {5,m.x+dx,m.y+dy,m.z};
        tick(1,++step,&w,players,2,6000,states);
        const auto current = only();
        CHECK(!(current.flags&MC_MOB_FLAG_ON_GROUND));
        CHECK(take_attacks(0,events,2)==0 && take_attacks(2,events,2)==0);
        CHECK(take_attacks(1,events,2)==(shot?1:0));
        CHECK(take_attacks(1,events,2)==0);
        if (shot) {
            CHECK(events[0].wire_id==m.wire_id && events[0].pool_slot==m.pool_slot);
            CHECK(events[0].target_player_entity_id==5 && events[0].damage==0.);
            CHECK(events[0].x==current.x && events[0].y==current.y && events[0].z==current.z);
        }
        return (current.flags&MC_MOB_FLAG_CHARGING)!=0;
    };
    for (int i=0;i<25;++i) CHECK(!advance(66,0) && !advance(18,5));
    for (int i=1;i<=20;++i) CHECK(advance(53,0,i==20)==(i>10 && i<20));
    CHECK(mc_mobs_save(dir)==1);
    reset();
    CHECK(mc_mobs_load(dir)==1);
    for (int i=1;i<=60;++i) CHECK(advance(30,0,i==60)==(i>50 && i<60));
    for (int i=1;i<=56;++i) CHECK(advance(16,0)==(i>50));
    states[1].attackable = false;
    CHECK(!advance(16,0));
    states[1].attackable = true;
    for (int i=1;i<=20;++i) CHECK(advance(7,0,i==20)==(i>10 && i<20));
    // Sweep against a wall, and reject any ray through the covered cell or
    // through an unloaded intermediate chunk even if both endpoints exist.
    reset();
    w.wall=true;
    CHECK(summon(1,"ghast",3.,66.,8.)>0);
    for (int i=0;i<90;++i) {
        const auto m = only();
        CHECK(!advance(20.-m.x,0));
        CHECK(only().x<=6.000001);
    }
    State m;
    m.x=5.8; m.y=66.; m.z=8.; m.vx=3.;
    ghast::Flight f;
    ghast::move(&w,1,m,f,[]{return .5;});
    CHECK(m.x==6. && !m.vx);
    CHECK(!ghast::sight(&w,m,53.,66.,8.,1.62));
    w.wall=false;
    CHECK(ghast::sight(&w,m,53.,66.,8.,1.62));
    w.missing_x=1;
    CHECK(!ghast::sight(&w,m,53.,66.,8.,1.62));
    m.x=13.; m.vx=3.;
    ghast::move(&w,1,m,f,[]{return .5;});
    CHECK(m.x==14. && !m.vx);
    CHECK(!f.shoot(m,true,true));
    for (int i=1;i<14;++i) CHECK(!f.shoot(m,true,true));
    CHECK(f.charging());
    for (int i=0;i<4;++i) CHECK(!f.shoot(m,true,false));
    CHECK(!f.charging() && f.charge==10);
    for (int i=0;i<10;++i) CHECK(f.shoot(m,true,true)==(i==9));
    CHECK(m.attack_cooldown==40 && !f.charging());
}

void fuses(const char* dir) {
    // Real lookup, ray hits and dense row removal. Walking towards a target
    // must never grant the old fallback melee hit while the fuse is active.
    reset();
    auto& world=worlds[1];
    int id=summon(1,"creeper",7.5,65.,8.5);
    CHECK(id>0);
    mc_mob_player player{4,9.5,65.,8.5};
    TargetState target{1.62,true};
    creeper::Row state{};
    const auto read=[&] { CHECK(creeper::read(1,id,state)); };
    CHECK(!creeper::read(0,id,state));
    read();
    CHECK(state==(creeper::Row{0,30,0,3,0,0,-1,1}));
    CHECK(!creeper::action(1,id,0,2,state[7]));
    CHECK(!creeper::action(1,id,1,0,state[7]));
    CHECK(!creeper::action(1,id,1,32768,state[7]));
    CHECK(!creeper::action(1,id,2,31,state[7]));
    CHECK(!creeper::action(1,id,3,33,state[7]));
    CHECK(!creeper::action(1,id,4,-2,state[7]));
    int step=0;
    const auto advance=[&](int expected) {
        tick(1,++step,&world,&player,1,6000,&target);
        read();
        CHECK(state[2]==expected);
        mc_mob_attack_event ev{};
        CHECK(take_attacks(1,&ev,1)==0);
    };
    for (int i=1;i<=8;++i) advance(i);
    CHECK(only(32).flags&MC_MOB_FLAG_SWELLING);
    world.wall=true;
    for (int i=7;i>=0;--i) advance(i);
    CHECK(!(only(32).flags&MC_MOB_FLAG_SWELLING));
    world.wall=false;
    player.x=only(32).x+1.;
    for (int i=1;i<=3;++i) advance(i);
    player.x=only(32).x+6.;
    advance(4);
    player.x=only(32).x+8.;
    advance(3);
    target.attackable=false;
    advance(2);
    CHECK(creeper::action(1,id,0,1,state[7]));
    CHECK(!creeper::action(1,id,1,32,state[7]));
    read();
    CHECK(creeper::action(1,id,1,36,state[7]));
    read();
    CHECK(creeper::action(1,id,3,8,state[7]));
    read();
    CHECK(creeper::action(1,id,4,99,state[7]));
    advance(3);
    CHECK(state[0]==1 && state[1]==36 && state[3]==8 && state[4]==1 && state[5]==99);
    const auto cow=summon(1,"cow",10.,65.,8.);
    CHECK(cow>0);
    hot::combat_state()->slots[mc_mobs_pool_slot_of_wire(cow)].fire_until_tick=73;
    CHECK(mc_mobs_save(dir)==2);
    const auto path=save_path(dir,1);
    std::vector<Record> rows;
    CHECK(load_records(path,1,rows) && rows.size()==2 && rows[1].state.fire_ticks==73);
    CHECK(rows[0].state.explosive.power()==16.f && rows[0].state.explosive.elapsed==3);
    rows[1].state.explosive.ignited=true;
    CHECK(!save_records(path,1,rows));
    rows[1].state.explosive.ignited=false;
    rows[0].state.explosive.elapsed=37;
    CHECK(!save_records(path,1,rows));
    reset();
    world.loaded=false;
    CHECK(mc_mobs_load(dir)==2 && !creeper::read(1,id,state));
    world.loaded=true;
    tick(1,100,&world,&player,1,6000,&target);
    mc_mob_view views[3]{};
    CHECK(snapshot(1,views,3)==2);
    CHECK(views[0].net_type==32 && views[1].net_type==30 && views[0].wire_id!=static_cast<unsigned>(id));
    id=static_cast<int>(views[0].wire_id);
    read();
    CHECK(state[0]==1 && state[1]==36 && state[2]==4 && state[3]==8 && state[4]==1 && state[5]==0);
    CHECK(hot::combat_state()->slots[views[1].pool_slot].fire_until_tick==73);
    CHECK(!creeper::begin(1,id,state[7]));
    for (int i=5;i<=36;++i) advance(i);
    CHECK(!creeper::begin(1,id,state[7]-1));
    CHECK(creeper::begin(1,id,state[7]) && creeper::active(1,id));
    CHECK(!creeper::action(1,id,4,-1,state[7]) && !creeper::begin(1,id,state[7]));
    creeper::finish(1,id,false);
    read();
    CHECK(!state[2] && !state[4] && state[6]==-1 && !creeper::active(1,id));
    CHECK(creeper::action(1,id,5,0,state[7]));
    read();
    CHECK(creeper::begin(1,id,state[7]));
    creeper::finish(1,id,true);
    creeper::finish(1,id,true);
    CHECK(!creeper::read(1,id,state) && !mc_itemdrop_active_count());
    CHECK(snapshot(1,views,3)==1 && views[0].net_type==30);
    {
        std::fstream file(path,std::ios::in|std::ios::out|std::ios::binary);
        std::string magic(8,' ');
        file.read(magic.data(),8);
        CHECK(magic=="MCMOBS8\n");
        file.seekp(30);
        file.put('X');
    }
    rows.clear();
    CHECK(!load_records(path,1,rows) && rows.empty());
}

void tipped_arrows(const char* dir) {
    reset();
    auto& w=worlds[1];
    CHECK(summon(1,"zombie",4.,65.,8.)>0);
    const auto m=only(150);
    const auto path=save_path(dir,1);
    CHECK(!arrow_effects(m.wire_id) && !apply_arrow_effect(m,4));
    CHECK(apply_arrow_effect(m,1) && apply_arrow_effect(m,2) && apply_arrow_effect(m,3));
    CHECK(arrow_effects(m.wire_id)==(600ull|(100ull<<16)|(600ull<<32)));
    auto wrong=m;
    ++wrong.pool_slot;
    CHECK(!apply_arrow_effect(wrong,2));
    mc_mob_player p{10,4.,65.,8.5};
    TargetState state{1.62,true};
    mc_mob_attack_event attack{};
    for (int i=0;i<4;++i) {
        tick(1,i+1,&w,&p,1,6000,&state);
        CHECK(!take_attacks(1,&attack,1));
        CHECK(!!(only(150).flags&MC_MOB_FLAG_POISON_HIT)==(i==0));
    }
    CHECK(mc_mobs_save(dir)==1);
    {
        std::ifstream file(path,std::ios::binary);
        std::string magic(8,' ');
        file.read(magic.data(),8);
        CHECK(magic=="MCMOBS9\n");
    }
    std::vector<Record> rows;
    CHECK(load_records(path,1,rows) && rows.size()==1);
    CHECK(rows[0].state.tipped.packed()==(596ull|(96ull<<16)|(596ull<<32)));
    // These durations exceed the compact v9 representation. They became
    // valid in v12, and must promote losslessly instead of wrapping.
    const auto original=rows[0].state.tipped;
    for (int id : {PotionTimers::poison,PotionTimers::slowness}) {
        auto& effects=rows[0].state.tipped;
        effects=original;
        CHECK(effects.put(id,id==PotionTimers::poison ? 101 : 601,0) && effects.extended());
        auto extended=path;
        extended+=".extended";
        CHECK(save_records(extended,1,rows));
        std::vector<Record> loaded;
        CHECK(load_records(extended,1,loaded) && loaded.size()==1 &&
              loaded[0].state.tipped.packed()==effects.packed());
        // Invalid durations and inconsistent active masks must still fail.
        effects.entries.front().ticks=0;
        CHECK(!save_records(extended,1,rows));
        effects=original;
        effects.active=0;
        CHECK(!save_records(extended,1,rows));
    }
    reset();
    CHECK(mc_mobs_load(dir)==1);
    const auto restored=only(150);
    CHECK(arrow_effects(restored.wire_id)==(596ull|(96ull<<16)|(596ull<<32)));
    w.loaded=false;
    tick(1,5,&w,&p,1,6000,&state);
    CHECK(arrow_effects(restored.wire_id)==(596ull|(96ull<<16)|(596ull<<32)));
    w.loaded=true;
    for (int i=4;i<600;++i) {
        tick(1,i+2,&w,&p,1,6000,&state);
        CHECK(!take_attacks(1,&attack,1));
        CHECK(!!(only(150).flags&MC_MOB_FLAG_POISON_HIT)==(i<100 && i%25==0));
    }
    CHECK(!arrow_effects(restored.wire_id));
    int melee=0;
    for (int i=0;i<25;++i) {
        tick(1,i+602,&w,&p,1,6000,&state);
        if (take_attacks(1,&attack,1)) { CHECK(attack.damage==3.); ++melee; }
    }
    CHECK(melee>0 && mc_mobs_save(dir)==1);
    std::ifstream file(path,std::ios::binary);
    std::string magic(8,' ');
    file.read(magic.data(),8);
    CHECK(magic!="MCMOBS9\n");
}

#include "neutral_mob_cases.inl"

void drops() {
    reset();
    const int tear = furnace_item_id_by_name("minecraft:ghast_tear");
    const int powder = furnace_item_id_by_name("minecraft:gunpowder");
    const int rod = furnace_item_id_by_name("minecraft:blaze_rod");
    const int pearl = furnace_item_id_by_name("minecraft:ender_pearl");
    CHECK(fallback_drops("ghast")==std::vector<int>({tear,0,1,powder,0,2}));
    CHECK(fallback_drops("blaze")==std::vector<int>({rod,0,1}));
    CHECK(fallback_drops("enderman")==std::vector<int>({pearl,0,1}));
    const int attacker=mc_entity_spawn(0,8,66,8,20);
    CHECK(attacker>=0);
    for (auto name : {"ghast","blaze","enderman"}) {
        int primary = 0, secondary = 0;
        for (int i=-2;i<50;++i) {
            mc_mobs_set_loot_enabled(i>=0);
            auto id = summon(1,name,9.,66.,8.);
            CHECK(id>0);
            CHECK(mc_mobs_player_attack(nullptr,id,attacker,50,8.,66.,8.,nullptr,nullptr,nullptr)==2);
            if (i<0) CHECK(mc_itemdrop_active_count()==0);
            for (int slot=0;slot<mc_itemdrop_active_count()+2;++slot) {
                if (!hot::itemdrop_live_core(slot)) continue;
                const auto& item=hot::g_itemdrop_block.extra[slot];
                if (item.item_id==powder) {
                    CHECK(name[0]=='g' && item.count>=1 && item.count<=2);
                    secondary+=item.count;
                } else {
                    CHECK(item.item_id==(name[0]=='g'?tear:name[0]=='b'?rod:pearl));
                    CHECK(item.count==1);
                    primary+=item.count;
                }
                mc_itemdrop_despawn(slot);
            }
            CHECK(!mc_itemdrop_active_count());
        }
        CHECK(primary>0 && primary<50);
        if (name[0]=='g') CHECK(secondary>0 && secondary<100);
    }
    mc_entity_despawn(attacker);
}
} // namespace

extern "C" mc_chunk_store* mc_store_current() { return worlds; }
extern "C" std::int64_t mc_store_worldgen_seed(const mc_chunk_store*) { return 0; }
extern "C" const char* mc_worldgen_biome_key(int) { return nullptr; }
extern "C" mc_chunk_store* mc_store_dimension_store(int dim) {
    return dim>=0 && dim<3 ? &worlds[dim] : nullptr;
}
extern "C" int mc_store_dimension(const mc_chunk_store* s) {
    for (int i=0;i<3;++i) if (s==&worlds[i]) return i;
    return -1;
}
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s,int x,int) {
    return s && s->loaded && s->missing_x!=x;
}
extern "C" int mc_store_has_chunk(const mc_chunk_store* s,int x,int z) { return mc_store_chunk_is_loaded(s,x,z); }
extern "C" int mc_store_load_chunk(mc_chunk_store*,int,int,char*,std::size_t) { std::abort(); }
extern "C" const std::uint16_t* mc_store_section_ptr(const mc_chunk_store* s,int cx,int,int section) {
    if (section==8) return s->wall && !cx ? wall_cells.data() : floor_cells.data();
    return nullptr;
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s,int x,int y,int z) {
    if (s->shore && (x!=8 || z!=8)) {
        if (s->shore==1) return 0;
        if (y==65) return 3;
    }
    if (s->water && y==65) return 4;
    if (s->tunnel && y>=67) return 1;
    if (s->short_room && y==70) return 1;
    if (s->fluid && x==10 && y==68 && z==6) return 3;
    if (y==64 && s->bricks) return 2;
    if (s->wall && x==8 && y>=64) return 1;
    return y==64 ? 1u : 0u;
}
extern "C" std::uint32_t mc_reg_state_count() { return 5; }
extern "C" std::uint32_t mc_reg_block_of_state(std::uint32_t state) { return state; }
extern "C" const char* mc_reg_block_name(std::uint32_t block) {
    return block==1 ? "netherrack" : block==2 ? "nether_bricks" : block==3 ? "lava" : block==4 ? "water" : "air";
}
extern "C" std::uint32_t mc_reg_flags(std::uint32_t block) { return block ? MC_REG_FLAG_SOLID : 0u; }
int mc::rules::get(Id id) noexcept {
    if (id==Id::UniversalAnger) return universal;
    if (id==Id::ForgiveDeadPlayers) return forgive;
    return id==Id::SpawnMonsters ? can_spawn : 1;
}
extern "C" void mc_itemdrop_ensure_init() { hot::g_itemdrop_block.header.magic = MC_ITEMDROP_MAGIC; }
extern "C" mc_bridge* mc_bridge_create(std::size_t,std::size_t) { std::abort(); }
extern "C" void mc_bridge_destroy(mc_bridge*) { std::abort(); }
extern "C" void mc_bridge_set_current(mc_bridge*) { std::abort(); }
extern "C" mc_bridge* mc_bridge_current() { return nullptr; }
extern "C" void mc_bridge_begin_tick(mc_bridge*,std::uint64_t) { std::abort(); }

int main(int argc, char** argv) {
    CHECK(argc==2 && std::filesystem::create_directories(argv[1]));
    std::fill_n(floor_cells.begin(),256,std::uint16_t{1});
    wall_cells=floor_cells;
    for (int i=0;i<256;++i) wall_cells[i*16+8]=1;
    spawns(argv[1]);
    packs();
    shorelines();
    cages(argv[1]);
    cage_types();
    cage_batches();
    archers();
    combat(argv[1]);
    fuses(argv[1]);
    tipped_arrows(argv[1]);
    neutral_mobs(argv[1]);
    drops();
    mc_mobs_shutdown();
    std::printf("PASS ghast spawn, sight, flight, combat, storage and loot checks=%u\n",checks);
}
