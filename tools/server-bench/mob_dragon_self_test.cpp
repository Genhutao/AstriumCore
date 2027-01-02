// Link the production mob, save, projectile, shared ID, pool and combat code.
// Only the three test worlds, registry and the absent JVM/host are fixtures.
#include <algorithm>
#include <array>
#include <atomic>
#include <barrier>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include "mob_storage.h"
#include "miniz.h"
#include <limits>
#include <thread>
#include <vector>

#include "mcchajian/registry/api.h"
#include "entitypool.h"
#include "combat.h"
#include "itemdrop.h"
#include "projectiles.h"
#include "dragon_parts.h"
#include "mob_spawn_fixture.h"
#include "shulker.h"
#include "large_fireball.h"
#include "structure_starts.h"
#include "nbt.h"
#include "end_battle.h"
#include "gameplay_rules.h"
#include "store.h"

struct mc_chunk_store { bool loaded = true, wall = false, floor = false, hole = false, damaged = false; };

namespace {
using namespace mc::mobs;
namespace hot = mcchajian::bridge::hot;
mc_chunk_store worlds[3];
std::array<std::uint16_t,4096> divider{};
unsigned checks = 0;
void check(bool ok, const char* text, int line) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr,"FAIL %d %s\n",line,text);
        std::exit(1);
    }
}
#define CHECK(expr) check(static_cast<bool>(expr),#expr,__LINE__)

bool close(double a, double b, double tol = .00001) {
    return std::abs(a-b) < tol;
}

void ids() {
    auto& header = hot::g_itemdrop_block.header;
    constexpr std::uint64_t high = 0x1234567800000000ull;
    header.next_entity_id = high;
    CHECK(hot::itemdrop_alloc_entity_ids(0) == 0);
    CHECK(hot::itemdrop_alloc_entity_ids(0xffffffffu) == 0);
    CHECK(header.next_entity_id == high);
    CHECK(hot::itemdrop_alloc_entity_ids(9) == 2);
    CHECK(header.next_entity_id == high+10);
    CHECK(mc_entity_alloc_id() == 11);
    constexpr std::uint32_t last = 0x7ffffffe;
    header.next_entity_id = high + last - 9;
    CHECK(hot::itemdrop_alloc_entity_ids(9) == last-8 && mc_entity_id_counter() == last);
    CHECK(mc_entity_alloc_id() == 2);
    for (std::uint32_t i=0;i<9;++i) {
        header.next_entity_id = high+last-i;
        CHECK(hot::itemdrop_alloc_entity_ids(9) == 2 && header.next_entity_id == high+10);
    }
    header.next_entity_id = high;
    // Concurrent one-ID consumers must not land in the middle of a range.
    constexpr int n = 8;
    std::array<std::vector<std::uint32_t>,n> runs;
    std::barrier go(n);
    {
        std::vector<std::jthread> workers;
        for (int i=0;i<n;++i) workers.emplace_back([&,i] {
            auto& run = runs[i];
            go.arrive_and_wait();
            for (unsigned j=0;j<4096;++j) {
                if ((i+j)%3 == 0) {
                    const auto first = hot::itemdrop_alloc_entity_ids(9);
                    for (unsigned part=0;part<=8;++part) run.push_back(first+part);
                } else if ((i+j)%3 == 1) {
                    run.push_back(mc_entity_alloc_id());
                } else {
                    // The old Java item CAS still reads only the lower 32 bits.
                    std::atomic_ref<std::uint32_t> low(*reinterpret_cast<std::uint32_t*>(&header.next_entity_id));
                    auto cur = low.load(std::memory_order_relaxed);
                    std::uint32_t next;
                    do {
                        next=cur+1;
                        if (next < 2 || next > 0x7ffffffeu) next = 2;
                    } while (!low.compare_exchange_weak(cur,next,std::memory_order_relaxed));
                    run.push_back(next);
                }
            }
        });
    }
    std::vector<std::uint32_t> all;
    for (const auto& run : runs) all.insert(all.end(),run.begin(),run.end());
    std::sort(all.begin(),all.end());
    CHECK(all.front() == 2 && all.back() == all.size()+1 && mc_entity_id_counter() == all.back());
    CHECK(std::adjacent_find(all.begin(),all.end()) == all.end());
    CHECK((header.next_entity_id>>32) == (high>>32));
    std::printf("PASS CAS workers=%d reservations=%d ids=%zu\n",n,n*4096,all.size());
    header.next_entity_id = 0;
    // Full pool or invalid width: no ID, sidecar or phantom slot is published.
    CHECK(hot::spawn_multipart(1,0,0,0,200,0) == -1);
    CHECK(mc_entity_id_counter() == 0 && mc_entity_id(0) == 0);
    for (auto& slot : hot::g_entity_pool_block.slots) slot.id = 123;
    CHECK(hot::spawn_multipart(1,0,0,0,200,9) == -1);
    CHECK(mc_entity_id_counter() == 0);
    for (auto& slot : hot::g_entity_pool_block.slots) slot.id = 0;
}

void pose() {
    State m;
    m.x = 1; m.y = 100; m.z = 2;
    for (int quarter=0;quarter<4;++quarter) {
        dragon::Pose pose;
        m.yaw = static_cast<float>(90*quarter);
        pose.record(m.y,m.yaw,true,0);
        const auto& boxes = pose.boxes(m);
        constexpr double side[8] = {0,0,0,0,0,0,4.5,-4.5};
        constexpr double forward[8] = {6.5,5.5,.5,-3.5,-5.5,-7.5,0,0};
        constexpr double y[8] = {-1,-1,0,1.5,1.5,1.5,2,2};
        constexpr double width[8] = {1,3,5,2,2,2,4,4};
        constexpr double height[8] = {1,3,3,2,2,2,2,2};
        constexpr int sine[4] = {0,1,0,-1};
        const int sn = sine[quarter], cs = sine[(quarter+1)%4];
        for (int i=0;i<8;++i) {
            const auto& b = boxes[i];
            CHECK(b.part == i+1 && b.width == width[i] && b.height == height[i]);
            CHECK(close(b.x,m.x+forward[i]*sn+side[i]*cs));
            CHECK(close(b.z,m.z-forward[i]*cs+side[i]*sn));
            CHECK(close(b.y,m.y+y[i]));
        }
        m.x += 10.;
        CHECK(close(pose.boxes(m)[0].x,m.x+6.5*sn));
    }
    // More than one rotation of the ring. Tail samples remain 12/14/16
    // ticks behind, even as the heading passes through the +/-180 seam.
    dragon::Pose pose;
    m.x = m.z = 0;
    for (int i=0;i<=80;++i) {
        m.y = 100. + .1*i;
        m.yaw = static_cast<float>(std::remainder(100.+i*5.,360.));
        pose.record(m.y,m.yaw,false,2);
    }
    const auto& b = pose.boxes(m);
    // 774 Mth table at yaw 140 degrees, pitch 5, turn .02 rad. The last
    // tail sample is at yaw 60, relative to the reference sample at 115.
    CHECK(close(b[0].x,4.260883808135986));
    CHECK(close(b[0].y,108.06637436151505));
    CHECK(close(b[0].z,4.875868320465088));
    CHECK(close(b[5].x,-6.914934158325195));
    CHECK(close(b[5].y,107.74649109840394));
    CHECK(close(b[5].z,-.623286247253418));
    for (int i=0;i<9;++i) {
        CHECK(dragon_damage(i,8) == (i==1 ? 8 : 3));
        CHECK(dragon_damage(i,.5) == (i==1 ? .5 : .625));
        CHECK(dragon_damage(i,.007) == 0);
    }
    CHECK(!dragon_damage(9,8) && !dragon_damage(-1,8) && !dragon_damage(1,-1));
    CHECK(!dragon_damage(1,std::numeric_limits<double>::infinity()));
    CHECK(!dragon_damage(1,std::numeric_limits<double>::quiet_NaN()));
    CHECK(dragon_damage(1,.01f) == .01f);
}

void reset() {
    for (auto& world : worlds) world = {};
    CHECK(mc_mobs_init(worlds) == 0);
    mc_mobs_set_natural_spawning(0);
}

bool veto(int dimension, int wire, int) {
    int seen = -1;
    mc_mob_view m{};
    HitBox box;
    for (int i=0;i<=8;++i) CHECK(!lookup_hit(wire+i,seen,m,box));
    CHECK(summon(dimension,"chicken",2,65,1) == wire+9);
    return false;
}

void targeting() {
    reset();
    const int victim = summon(2,"ender_dragon",8.5,65,8.5,veto);
    CHECK(victim < 0);
    const auto rejected = mc_entity_id_counter()-9;
    mc_mob_view m{};
    int dimension = -1;
    HitBox box;
    for (int i=0;i<=8;++i) CHECK(!lookup_hit(rejected+i,dimension,m,box));
    CHECK(lookup_hit(rejected+9,dimension,m,box) && m.net_type != kDragonType && box.part == 0);
    CHECK(!hit_box(m,1,box));
    reset();
    const int attacker = mc_entity_spawn(0,8.5,65,-1.5,20);
    const auto cow = summon(2,"cow",8.5,65,1.);
    const auto wire = static_cast<std::uint32_t>(summon(2,"ender_dragon",8.5,65,8.5));
    CHECK(wire == static_cast<std::uint32_t>(cow+1) && mc_entity_id_counter() == wire+8);
    const int item = mc_itemdrop_spawn(worlds,1,70,0,1,1);
    CHECK(item >= 0 && hot::g_itemdrop_block.core[item].id == wire+9);
    mc_itemdrop_despawn(item);
    const int other = summon(1,"ender_dragon",8.5,65,8.5);
    CHECK(other == static_cast<int>(wire+10));
    CHECK(!lookup_hit(0,dimension,m,box) && !lookup_hit(0xffffffffu,dimension,m,box));
    CHECK(!lookup_hit(wire+9,dimension,m,box));
    CHECK(lookup_hit(other+2,dimension,m,box) && dimension == 1 && box.part == 2);
    CHECK(lookup_hit(wire,dimension,m,box) && dimension == 2 && !box.part && box.width == 5);
    const auto parent = m;
    CHECK(mc_entity_id(m.pool_slot)==wire && m.health==200 && m.net_type==43);
    std::array<HitBox,8> boxes{};
    CHECK(dragon_boxes(parent,boxes));
    CHECK(!dragon_sitting(wire) && boxes[0].y==parent.y-1);
    for (int protocol=764;protocol<=778;++protocol) {
        const unsigned first = protocol < 769 ? 0 : 1;
        for (unsigned i=0;i<8;++i) {
            CHECK(lookup_hit(wire+first+i,dimension,m,box,protocol));
            CHECK(m.wire_id==wire && m.pool_slot==parent.pool_slot && dimension==2);
            CHECK(box.part==static_cast<int>(i+1));
            CHECK(box.x==boxes[i].x && box.y==boxes[i].y && box.z==boxes[i].z);
        }
        CHECK(!lookup_hit(wire+first+8,dimension,m,box,protocol));
        CHECK(lookup_hit(cow,dimension,m,box,protocol) && box.part==0 && m.wire_id==static_cast<unsigned>(cow));
    }
    for (int i=1;i<=8;++i) {
        CHECK(lookup_hit(wire+i,dimension,m,box));
        CHECK(m.wire_id==wire && m.pool_slot==parent.pool_slot && dimension==2 && box.part==i);
        CHECK(box.x==boxes[i-1].x && box.y==boxes[i-1].y && box.z==boxes[i-1].z);
        CHECK(!lookup(wire+i,dimension,m) && mc_mobs_pool_slot_of_wire(wire+i)<0);
    }
    auto stale = parent;
    ++stale.pool_slot;
    CHECK(!dragon_boxes(stale,boxes) && !hit_box(stale,1,box));
    CHECK(!hit_box(parent,-1,box) && !hit_box(parent,9,box));
    worlds[2].loaded = false;
    CHECK(!lookup_hit(wire+1,dimension,m,box) && !dragon_boxes(parent,boxes));
    worlds[2].loaded = true;

    double health = 0;
    int killed = 0, slot = -1;
    const auto attack = [&](int target, double damage, double z) {
        return mc_mobs_player_attack(nullptr,target,attacker,damage,8.5,65,z,&health,&killed,&slot);
    };
    // Removing a preceding dense row moves the dragon. The IDs and all
    // geometry must remain stable; there must not be a second damage pool.
    CHECK(attack(cow,100,-1.5) == 2 && killed);
    mc_mob_player observer{1,8.5,65,-1.5};
    for (int t=1;t<=40;++t) tick(2,t,&worlds[2],&observer,1,6000);
    CHECK(lookup(wire,dimension,m) && m.x==parent.x && m.y==parent.y && m.z==parent.z);
    CHECK(lookup_hit(wire+1,dimension,m,box) && m.pool_slot==parent.pool_slot);
    CHECK(attack(wire+6,8,-1.5)==0 && attack(wire,8,-1.5)==0);
    worlds[2].wall = true;
    CHECK(attack(wire+1,8,-1.5)==0);
    worlds[2].wall = false;
    CHECK(attack(wire+1,8,-1.5)==1 && slot==parent.pool_slot && health==192 && !killed);
    CHECK(mc_combat_hurt_time(parent.pool_slot)>0);
    CHECK(attack(wire+2,8,-1.5)==0 && attack(wire+3,8,8.5)==0);
    const auto& sidecar = hot::combat_state()->slots[parent.pool_slot];
    CHECK(!sidecar.velocity_x && !sidecar.velocity_y && !sidecar.velocity_z);
    mc_combat_reset_slot(parent.pool_slot);
    CHECK(attack(wire,8,8.5)==1 && health==189);
    mc_combat_reset_slot(parent.pool_slot);
    CHECK(attack(wire+6,8,16.)==1 && health==186);

    mc::projectiles::Arrow a;
    a.dimension=2; a.x=8.5; a.y=64.5; a.z=-1.5; a.vz=5.;
    int part = 0;
    CHECK(close(dragon_contact(a,parent,part),.54) && part==1);
    CHECK(dragon_contact(a,stale,part)==1 && !part);
    a.dimension=1;
    CHECK(dragon_contact(a,parent,part)==1 && !part);
    a.dimension=2;
    a.y=71; // inside the 16 x 8 parent, outside every real part
    CHECK(dragon_contact(a,parent,part)==1 && !part);
    a.y=64.5;
    mc_combat_reset_slot(parent.pool_slot);
    const auto shoot = [&](int p,double dmg,double revive=0) {
        return player_hit(nullptr,wire,attacker,dmg,8.5,65,-1.5,2,0,0,&health,&killed,&slot,
                          true,revive,1.62,&a,p);
    };
    CHECK(shoot(6,8)==0);
    worlds[2].wall = true;
    CHECK(shoot(1,8)==0);
    worlds[2].wall = false;
    CHECK(shoot(1,8)==1 && health==178 && !killed); // hover allows arrow damage
    mc_combat_reset_slot(parent.pool_slot);
    dragon_pose(wire,true);
    a.y=64.5;
    CHECK(dragon_sitting(wire) && dragon_contact(a,parent,part)<1 && part==1);
    CHECK(shoot(part,8)==0);
    dragon_pose(wire,false);
    a.y=65.5;
    CHECK(shoot(1,8)==1 && health==170 && !killed);
    CHECK(!sidecar.velocity_x && !sidecar.velocity_y && !sidecar.velocity_z);
    mc_combat_reset_slot(parent.pool_slot);
    CHECK(shoot(1,500,7)==1 && health==7 && !killed);
    mc_combat_reset_slot(parent.pool_slot);
    CHECK(shoot(1,8)==2 && !health && killed);
    CHECK(shoot(1,8)==0 && !dragon_boxes(parent,boxes));
    for (int i=0;i<=8;++i) CHECK(!lookup_hit(wire+i,dimension,m,box));
    CHECK(lookup_hit(other+8,dimension,m,box) && dimension==1 && box.part==8);
    mc_entity_despawn(attacker);
}

void flight(const std::filesystem::path& dir) {
    reset();
    const auto gate = [](int dim, int wire, int origin) {
        CHECK(dim==2 && origin==static_cast<int>(Origin::end_battle));
        mc_mob_view candidate{};
        HitBox box;
        CHECK(!lookup_hit(wire+1,dim,candidate,box));
        return false;
    };
    CHECK(!end::enter(gate) && !end::state().wire && !end::state().defeated);
    CHECK(end::enter(nullptr));
    auto wire = end::state().wire;
    std::array<mc_mob_view,2> views{};
    mc_mob_player viewer{1,.5,101,.5};
    TargetState spectator{1.62,false};
    std::array<HitBox,kDragonParts> boxes{};
    int dimension = -1;
    std::uint64_t now = 0;
    bool perched = false, airborne = false;
    for (int i=1; i<=320; ++i) {
        if (i==152) {
            // No observers and a sleeping chunk must both pause flight
            // history. Neither interval may disappear when play resumes.
            for (int j=0; j<17; ++j) tick(2,++now,&worlds[2],nullptr,0,6000);
            worlds[2].loaded = false;
            for (int j=0; j<17; ++j) tick(2,++now,&worlds[2],&viewer,1,6000,&spectator);
            CHECK(!snapshot(2,views.data(),2) && !dragon_boxes(views[0],boxes));
            worlds[2].loaded = true;
        }
        tick(2,++now,&worlds[2],&viewer,1,6000,&spectator);
        CHECK(snapshot(2,views.data(),2) == 1);
        const auto& v = views[0];
        const auto p = end::path(i);
        CHECK(v.wire_id == static_cast<unsigned>(wire) && v.net_type == kDragonType);
        CHECK(close(v.x,p.x) && close(v.y,p.y) && close(v.z,p.z) && close(v.yaw,p.yaw));
        CHECK(end::state().phase == p.phase && dragon_sitting(wire)==(p.phase>=5 && p.phase<=7));
        CHECK(dragon_boxes(v,boxes));
        for (const auto& b : boxes) {
            mc_mob_view owner{};
            HitBox piece;
            CHECK(lookup_hit(wire+b.part,dimension,owner,piece));
            CHECK(dimension==2 && owner.pool_slot==v.pool_slot && owner.wire_id==v.wire_id);
            CHECK(piece.part==b.part && piece.x==b.x && piece.y==b.y && piece.z==b.z);
        }
        if (p.phase==6) perched=true;
        else airborne=true;
        if (i==210) {
            const auto mid = (dir/"mid-flight").string();
            CHECK(mc_mobs_save(mid.c_str())==1);
            reset();
            CHECK(mc_mobs_load(mid.c_str())==1 && end::state().wire!=wire);
            CHECK(!dragon_boxes(v,boxes) && end::state().phase==p.phase);
            wire = end::state().wire;
            CHECK(snapshot(2,views.data(),2)==1 && close(views[0].yaw,p.yaw));
        }
    }
    CHECK(perched && airborne);
}

void storage(const std::filesystem::path& dir) {
    using namespace end;
    Arena ritual;
    ritual.podium = ritual.seeded = ritual.previous = true;
    ritual.phase = Pillars;
    ritual.elapsed = 197;
    ritual.gateways = 8;
    for (auto c : {Crystal{3,64,0},Crystal{-3,64,0},Crystal{0,64,3},Crystal{0,64,-3}}) {
        c.origin = 1;
        c.flags = Ritual;
        c.aim(42,87,0);
        c.wire = 100 + static_cast<int>(ritual.crystals.size());
        ritual.crystals.push_back(c);
    }
    Crystal tower{42,86,0,Base|Tower|Invulnerable,2};
    tower.aim(0,128,0);
    ritual.crystals.push_back(tower);
    const auto file = dir/"ritual"/"DIM1"/"mobs.dat";
    CHECK(save_records(file,2,{},true,&ritual));
    auto bytes = [&] {
        std::ifstream stream(file,std::ios::binary);
        return std::vector<char>(std::istreambuf_iterator<char>(stream),std::istreambuf_iterator<char>());
    };
    const auto pristine = bytes();
    CHECK(pristine.size()==17+9+5*26+4);
    CHECK(std::string(pristine.data(),8)=="MCMOBS7\n");
    std::vector<Record> records;
    Arena decoded;
    bool down = false;
    CHECK(!load_records(file,2,records,&down));
    CHECK(!load_records(file,1,records,&down,&decoded));
    CHECK(load_records(file,2,records,&down,&decoded));
    CHECK(records.empty() && down && decoded.phase==Pillars && decoded.elapsed==197);
    CHECK(decoded.gateways==8 && decoded.podium && decoded.previous && decoded.seeded && !decoded.open);
    CHECK(decoded.crystals.size()==5 && !decoded.crystals.front().wire);
    CHECK(decoded.crystals[4].by==128 && decoded.crystals[2].by==87);
    decoded.abort();
    CHECK(decoded.phase==None && !decoded.elapsed);
    for (const auto& c : decoded.crystals) CHECK(!(c.flags & (Beam|Invulnerable|Ritual)) && !c.by);
    for (int i=0; i<12; ++i) {
        auto invalid = ritual;
        switch (i) {
            case 0: invalid.phase = None; break;
            case 1: invalid.elapsed = 400; break;
            case 2: invalid.gateways = 21; break;
            case 3: invalid.crystals[0].x = -3; break;
            case 4: invalid.crystals[3].flags &= ~Ritual; break;
            case 5: invalid.crystals[1].flags = 255; break;
            case 6: invalid.crystals[0].by = 2048; break;
            case 7: invalid.crystals[0].y = 255; break;
            case 8: invalid.death.remaining = 42; invalid.death.y = 64; break;
            case 9: invalid.crystals[2].origin = 3; break;
            case 10: invalid.crystals[1].z = 30000000; break;
            case 11: invalid.podium = false; break;
        }
        CHECK(!save_records(file,2,{},true,&invalid) && bytes()==pristine);
    }
    auto reject = [&](const std::vector<char>& raw) {
        std::ofstream(file,std::ios::binary | std::ios::trunc).write(raw.data(),raw.size());
        Arena retained;
        retained.gateways = 19;
        bool dead = false;
        CHECK(!load_records(file,2,records,&dead,&retained));
        CHECK(!dead && records.empty() && retained.gateways==19 && retained.crystals.empty());
    };
    for (std::size_t k=0;k<pristine.size();++k) {
        auto damaged = pristine;
        damaged[k]^=1;
        reject(damaged);
        damaged.resize(k);
        reject(damaged);
    }
    // Coherent checksum, invalid phase/flags or impossible number of rows.
    for (std::size_t k : {12,17,18,19,21,22,23,24,25,38,39}) {
        auto damaged = pristine;
        damaged[k]=static_cast<char>(255);
        const auto crc = static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT,
            reinterpret_cast<const unsigned char*>(damaged.data()),damaged.size()-4));
        std::memcpy(damaged.data()+damaged.size()-4,&crc,4);
        reject(damaged);
    }
    // The clean-shutdown animation checkpoint keeps the XP and the two
    // attribution UUIDs even though no dragon occupies an entity slot.
    decoded.death = {129,2.5,67.5,-.5,75.f,12000};
    decoded.death.source[1]=77;
    decoded.death.attacker[14]=55;
    CHECK(save_records(file,2,{},true,&decoded));
    reset();
    CHECK(mc_mobs_load((dir/"ritual").string().c_str())==0);
    CHECK(state().defeated && !state().wire && !enter(nullptr));
    CHECK(arena().death.remaining==129 && arena().death.xp==12000 && arena().death.wire>0);
    CHECK(arena().death.source[1]==77 && arena().death.attacker[14]==55);
    CHECK(mc_entity_alloc_id()==static_cast<unsigned>(arena().death.wire+9));
    CHECK(arena().crystals.size()==5 && arena().crystals[0].wire!=100);
    // v6: keep the old kill bit, do not recreate any first-kill reward.
    CHECK(save_records(file,2,{},true));
    CHECK(load_records(file,2,records,&down,&decoded));
    CHECK(decoded.legacy && down && decoded.previous);
    const auto v6 = bytes();
    CHECK(save_records(file,2,{},true,&decoded) && bytes()==v6);
    reset();
    CHECK(mc_mobs_load((dir/"ritual").string().c_str())==0 && arena().legacy);
    CHECK(mc_mobs_save((dir/"ritual").string().c_str())==0 && bytes()==v6);
    reset();
    CHECK(enter(nullptr));
    arena().podium = true;
    arena().seeded = true;
    arena().breaths.push_back({BreathPool,2.,64.,-7.,0.,0.,0.,2.5f,90,1001});
    arena().breaths.push_back({Fireball,7.,78.,2.,.25,-.1,.1,0.f,15,1002});
    arena().breaths.push_back({FireballPool,-4.,68.,7.,0.,0.,0.,3.5f,191,1003});
    arena().breaths.push_back({BreathPool,.5,64.,-9.5,0.,0.,0.,0.f,55,1004,true});
    CHECK(mc_mobs_save((dir/"ritual").string().c_str())==1);
    const auto breathing = bytes();
    CHECK(load_records(file,2,records,&down,&decoded) && !down && !decoded.legacy);
    CHECK(decoded.breaths.size()==3 && decoded.breaths[0].radius==2.5f);
    CHECK(decoded.breaths[1].age==15 && decoded.breaths[1].vy==-.1 && !decoded.breaths[1].wire);
    CHECK(decoded.breaths[2].kind==FireballPool && decoded.breaths[2].x==-4.);
    for (int i=0; i<8; ++i) {
        auto invalid = decoded;
        switch (i) {
            case 0: invalid.breaths[0].radius = 0.f; break;
            case 1: invalid.breaths[0].vx = .2; break;
            case 2: invalid.breaths[1].vx = 4.; break;
            case 3: invalid.breaths[1].radius = 2.; break;
            case 4: invalid.breaths[1].age = 200; break;
            case 5: invalid.breaths[2].kind = static_cast<BreathKind>(17); break;
            case 6: invalid.breaths[2].removed = true; break;
            case 7: invalid.breaths.resize(kMaxBreaths+1); break;
        }
        CHECK(!save_records(file,2,records,false,&invalid) && bytes()==breathing);
    }
    reset();
    CHECK(mc_mobs_load((dir/"ritual").string().c_str())==1);
    CHECK(arena().breaths.size()==3 && arena().breaths[1].wire>0 && arena().breaths[1].wire!=1002);
    CHECK(arena().breaths[1].vx==.25 && arena().breaths[2].dirty);
    records.clear();
    Arena other;
    other.crystals.push_back({-4,-64,8,0,1});
    CHECK(save_records(file,0,{},false,&other));
    CHECK(!save_records(file,1,{},false,&other));
    CHECK(load_records(file,0,records,&down,&decoded));
    CHECK(!down && !decoded.podium && decoded.crystals.size()==1 && decoded.crystals[0].y==-64);
}

void restart(const char* dir) {
    reset();
    CHECK(end::enter(nullptr));
    const auto wire = end::state().wire;
    CHECK(wire > 0 && dragon_sitting(wire));
    CHECK(end::enter(nullptr) && end::state().wire==wire);
    CHECK(mc_mobs_save(dir)==1);
    reset();
    worlds[2].loaded=false;
    CHECK(mc_mobs_load(dir)==1 && end::state().wire==0 && !end::enter(nullptr));
    worlds[2].loaded=true;
    CHECK(end::enter(nullptr));
    const int restored = end::state().wire;
    CHECK(restored == wire+9 && dragon_sitting(restored));
    mc_mob_view m{};
    HitBox box;
    int dim;
    CHECK(!lookup_hit(wire+1,dim,m,box));
    CHECK(lookup_hit(restored+1,dim,m,box) && dim==2 && box.part==1 && close(box.y,m.y-1));
    CHECK(mc_entity_alloc_id()==static_cast<unsigned>(restored+9));
    const int attacker=mc_entity_spawn(0,box.x,box.y,box.z,20);
    CHECK(mc_mobs_player_attack(nullptr,restored+1,attacker,201,box.x,box.y,box.z,nullptr,nullptr,nullptr)==2);
    CHECK(!end::state().wire && end::state().defeated && !end::enter(nullptr));
    CHECK(mc_mobs_save(dir)==0);
    reset();
    CHECK(mc_mobs_load(dir)==0 && end::state().defeated && !end::enter(nullptr));
    mc_entity_despawn(attacker);
}
#include "shulker_self_test.inl"
} // namespace

extern "C" mc_chunk_store* mc_store_current() { return worlds; }
extern "C" std::int64_t mc_store_worldgen_seed(const mc_chunk_store*) { return 0; }
extern "C" const char* mc_worldgen_biome_key(int) { return nullptr; }
extern "C" mc_chunk_store* mc_store_dimension_store(int dim) {
    return dim >= 0 && dim < 3 ? &worlds[dim] : nullptr;
}
extern "C" int mc_store_dimension(const mc_chunk_store* s) {
    for (int i=0;i<3;++i) if (s==&worlds[i]) return i;
    return -1;
}
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s,int,int) { return s && s->loaded; }
extern "C" int mc_store_has_chunk(const mc_chunk_store* s,int x,int z) { return mc_store_chunk_is_loaded(s,x,z); }
extern "C" int mc_store_load_chunk(mc_chunk_store*,int,int,char*,std::size_t) { return 0; }
extern "C" const std::uint16_t* mc_store_section_ptr(const mc_chunk_store* s,int,int z,int section) {
    return s && s->wall && !z && section==8 ? divider.data() : nullptr;
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s,int x,int y,int z) {
    if (s && s->floor && y==63 && std::abs(x)<=4 && std::abs(z)<=4)
        return (s->hole && !x && !z) ? 0u : 1u;
    if (s==&worlds[2] && mob_fixture::end_city && x==120 &&
        ((y==64 && z==109) || (y==66 && z==110 && !s->damaged))) return 2;
    if (s==&worlds[2] && mob_fixture::end_city)
        for (auto p : mc::mobs::shulker::sites)
            if (x==p.x && z==p.z && y==p.y-1) return 2;
    return s && s->wall && z==0 && y>=64 && y<80 ? 1u : 0u;
}
extern "C" std::uint32_t mc_reg_state_count() { return 3; }
extern "C" std::uint32_t mc_reg_block_of_state(std::uint32_t state) { return state; }
extern "C" const char* mc_reg_block_name(std::uint32_t block) { return block==2 ? "purpur_block" : block ? "stone" : "air"; }
extern "C" std::uint32_t mc_reg_flags(std::uint32_t block) { return block ? MC_REG_FLAG_SOLID : 0u; }
int mc::rules::get(Id) noexcept { return 1; }
extern "C" void mc_itemdrop_ensure_init() { hot::g_itemdrop_block.header.magic = MC_ITEMDROP_MAGIC; }
extern "C" mc_bridge* mc_bridge_create(std::size_t,std::size_t) { std::abort(); }
extern "C" void mc_bridge_destroy(mc_bridge*) { std::abort(); }
extern "C" void mc_bridge_set_current(mc_bridge*) { std::abort(); }
extern "C" mc_bridge* mc_bridge_current() { return nullptr; }
extern "C" void mc_bridge_begin_tick(mc_bridge*,std::uint64_t) { std::abort(); }

int main(int argc, char** argv) {
    CHECK(argc == 2 && std::filesystem::create_directories(argv[1]));
    for (int y=0;y<16;++y) std::fill_n(divider.begin()+y*256,16,std::uint16_t{1});
    ids();
    pose();
    targeting();
    flight(argv[1]);
    restart(argv[1]);
    storage(argv[1]);
    city_test::run(argv[1]);
    mc_mobs_shutdown();
    std::printf("PASS dragon parts checks=%u\n",checks);
}
