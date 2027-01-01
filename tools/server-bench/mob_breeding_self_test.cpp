// The production mob engine, item tags, navigation, collision shapes and
// mobs.dat codec run here. Only the surrounding world and pool are fixtures.
#include <algorithm>
#include <array>
#include <bit>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

#include "mcchajian/registry/api.h"
#include "entitypool.h"
#include "combat.h"
#include "itemdrop.h"
#include "projectiles.h"
#include "mcchajian/bridge/abi.h"
#include "gameplay_rules.h"
#include "mob_breeding.h"
#include "mob_worlds.h"
#include "mob_spawn_fixture.h"
#include "store.h"

struct mc_chunk_store {
    bool loaded = true;
    bool divider = false;
};

namespace {
using namespace mc::mobs;
using Uuid = std::array<std::uint8_t,16>;
constexpr Uuid feeder{1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16};
mc_chunk_store stores[3];
std::array<std::uint16_t,4096> floor_cells{}, wall_cells{};
std::array<std::uint32_t,2048> entities{};
std::uint32_t last_id = 0;
std::uint64_t clock_tick = 0;
unsigned checks = 0;
bool pool_full = false;
int combat_result = MC_COMBAT_IMMUNE;

void verify(bool ok, const char* what, int line) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr,"FAIL %d: %s (tick %llu)\n",line,what,
                     static_cast<unsigned long long>(clock_tick));
        std::exit(1);
    }
}
#define CHECK(expr) verify(static_cast<bool>(expr), #expr, __LINE__)

void reset() {
    for (auto& store : stores) store = {};
    pool_full = false;
    CHECK(mc_mobs_init(stores) == 0);
    CHECK(std::none_of(entities.begin(),entities.end(),[](auto id){ return id != 0; }));
    mc_mobs_set_natural_spawning(0);
}

std::uint32_t create(int dim, const char* name, double x, double z = 8.5) {
    const auto wire = summon(dim,name,x,0,z);
    CHECK(wire > 0);
    return static_cast<std::uint32_t>(wire);
}

int item(const char* name) {
    const auto key = std::string("minecraft:") + name;
    const auto id = furnace_item_id_by_name(key.c_str());
    CHECK(id > 0);
    return id;
}

void offer(int dim, std::uint32_t wire, const char* name, bool baby = false, int duration = 600) {
    FeedPlan plan;
    CHECK(plan_feed(dim,wire,item(name),plan));
    CHECK(plan.baby == baby);
    CHECK(commit_feed(plan,feeder.data(),duration));
    CHECK(!commit_feed(plan,feeder.data(),duration));
}

void step(int dim, int ticks) {
    for (int i = 0; i < ticks; ++i) {
        tick(dim,++clock_tick,&stores[dim],nullptr,0,6000);
    }
}

std::vector<mc_mob_view> visible(int dim) {
    std::vector<mc_mob_view> rows(kCapacity);
    rows.resize(snapshot(dim,rows.data(),kCapacity));
    return rows;
}

struct Details {
    unsigned growth, variant, pending, origin, love, cooldown;
};
Details inspect(int dim, std::uint32_t wire) {
    std::vector<std::int64_t> rows;
    plugin_snapshot(dim,wire,rows,true);
    CHECK(rows.size() == 8);
    const auto bits = std::bit_cast<std::uint64_t>(rows.back());
    const auto low = static_cast<unsigned>(bits);
    return {low & 65535, low >> 16 & 3, low >> 18 & 1, low >> 19 & 7,
            low >> 22, static_cast<unsigned>(bits >> 32)};
}

void foods() {
    struct Case { const char* type; const char* example; int count; };
    constexpr Case cases[] = {
        {"cow","wheat",1}, {"mooshroom","wheat",1}, {"pig","beetroot",3},
        {"sheep","wheat",1}, {"goat","wheat",1}, {"rabbit","golden_carrot",3},
        {"chicken","pitcher_pod",6}, {"armadillo","spider_eye",1}, {"fox","sweet_berries",2},
        {"bee","flowering_azalea",29}, {"ocelot","salmon",2}, {"strider","warped_fungus",1},
        {"camel","cactus",1},
    };
    for (auto [type,example,count] : cases) {
        CHECK(breeding::food(type,item(example)));
        int actual = 0;
        for (int i = 1; furnace_item_name_by_id(i); ++i) {
            if (breeding::food(type,i)) ++actual;
        }
        CHECK(actual == count);
        CHECK(!breeding::food(type,0));
        CHECK(!breeding::food(type,-1));
        CHECK(!breeding::food(type,65536));
    }
    CHECK(!breeding::food("foreign:cow",item("wheat")));
    CHECK(!breeding::food("turtle",item("seagrass")));
    CHECK(!breeding::food("wolf",item("beef")));
    CHECK(!breeding::food("sniffer",item("torchflower_seeds")));
    CHECK(!breeding::food("frog",item("slime_ball")));
    CHECK(!breeding::food("horse",item("golden_carrot")));
}

void feeds() {
    reset();
    const auto a = create(0,"cow",1.5);
    const auto wheat = item("wheat");
    FeedPlan plan;
    CHECK(!plan_feed(1,a,wheat,plan));
    CHECK(!plan_feed(-1,a,wheat,plan));
    CHECK(!plan_feed(0,a,item("carrot"),plan));
    CHECK(plan_feed(0,a,wheat,plan));
    CHECK(!commit_feed(plan,nullptr));
    CHECK(!commit_feed(plan,feeder.data(),601));
    CHECK(!commit_feed(plan,feeder.data(),0));
    step(0,1);
    CHECK(!commit_feed(plan,feeder.data()));
    offer(0,a,"wheat",false,13);
    CHECK(!plan_feed(0,a,wheat,plan));
    Uuid actual{};
    CHECK(breed_cause(0,a,actual.data()) && actual == feeder);
    CHECK(!breed_cause(1,a,actual.data()));
    stores[0].loaded = false;
    CHECK(!breed_cause(0,a,actual.data()));
    step(0,100);
    CHECK(visible(0).empty());
    stores[0].loaded = true;
    CHECK(inspect(0,a).love == 13);
    step(0,12);
    CHECK(inspect(0,a).love == 1);
    step(0,1);
    CHECK(inspect(0,a).love == 0);
    CHECK(!breed_cause(0,a,actual.data()));
    CHECK(plan_feed(0,a,wheat,plan));
    for (int time : {24000,23999,200,199,20,1}) {
        State state{};
        state.growth_ticks = static_cast<std::uint16_t>(time);
        CHECK(breeding::feed(state,wheat,feeder.data(),600));
        CHECK(state.growth_ticks == time - time / 200 * 20 && !state.love_ticks);
    }
}

void veto_and_retry() {
    reset();
    const auto a = create(0,"cow",2.5), b = create(0,"cow",9.5);
    offer(0,a,"wheat");
    offer(0,b,"wheat");
    Breed row;
    step(0,59);
    CHECK(!begin_breed(0,row));
    CHECK(mc_mobs_wire_x(a) > 2.5 && mc_mobs_wire_x(b) < 9.5);
    pool_full = true;
    step(0,1);
    CHECK(!begin_breed(0,row));
    CHECK(inspect(0,a).love == 540 && inspect(0,b).love == 540);
    pool_full = false;
    step(0,1);
    CHECK(begin_breed(0,row));
    CHECK(row.first == a && row.second == b && row.breeder == feeder);
    CHECK(row.item == item("wheat") && row.experience > 0 && row.experience <= 7);
    CHECK(!finish_spawn(row.child,true));
    CHECK(inspect(0,row.child).pending && visible(0).size() == 2);
    Breed duplicate;
    CHECK(!begin_breed(0,duplicate));
    defer_breed(row);
    CHECK(!mc_mobs_wire_alive(row.child) && inspect(0,a).love == 539);
    step(0,9);
    CHECK(!begin_breed(0,row));
    step(0,1);
    CHECK(begin_breed(0,row));
    const auto nested = create(0,"pig",5.5);
    CHECK(!finish_breed(row,false));
    CHECK(!mc_mobs_wire_alive(row.child) && mc_mobs_wire_alive(nested));
    CHECK(visible(0).size() == 3);
    for (auto wire : {a,b}) {
        const auto current = inspect(0,wire);
        CHECK(!current.love && !current.cooldown);
        offer(0,wire,"wheat");
    }
    step(0,60);
    CHECK(begin_breed(0,row));
    CHECK(finish_breed(row,true) && !finish_breed(row,true));
    CHECK(inspect(0,a).cooldown == 6000 && inspect(0,b).cooldown == 6000);
    CHECK(!inspect(0,row.child).pending && inspect(0,row.child).growth == 24000);
    CHECK(inspect(0,row.child).origin == static_cast<unsigned>(Origin::breeding));
    FeedPlan rejected;
    CHECK(!plan_feed(0,a,item("wheat"),rejected));
    offer(0,row.child,"wheat",true);
    CHECK(inspect(0,row.child).growth == 21600);
    step(0,10);
    CHECK(inspect(0,a).cooldown == 5990 && inspect(0,row.child).growth == 21590);
}

void interruption() {
    reset();
    const auto a = create(0,"cow",4.5), b = create(0,"cow",6.5);
    offer(0,a,"wheat");
    offer(0,b,"wheat");
    const auto hit = [&](int result) {
        combat_result = result;
        return player_hit(nullptr,a,5,1,4.5,0,7.5,-1,0,0,nullptr,nullptr,nullptr,true);
    };
    CHECK(hit(MC_COMBAT_IMMUNE) == 0 && inspect(0,a).love == 600);
    CHECK(hit(MC_COMBAT_HIT) == 1 && inspect(0,a).love == 0);
    offer(0,a,"wheat");
    step(0,60);
    Breed pending;
    CHECK(begin_breed(0,pending));
    CHECK(hit(MC_COMBAT_KILL) == 2);
    CHECK(!finish_breed(pending,true));
    CHECK(!mc_mobs_wire_alive(pending.child));
    CHECK(visible(0).size() == 1 && inspect(0,b).love > 0);
}

void separated() {
    reset();
    const auto a = create(0,"cow",3.5), b = create(0,"sheep",4.5), c = create(1,"cow",4.5);
    offer(0,a,"wheat");
    offer(0,b,"wheat");
    offer(1,c,"wheat");
    Breed row;
    step(0,65);
    step(1,65);
    CHECK(!begin_breed(0,row) && !begin_breed(1,row));
    reset();
    stores[0].divider = true;
    const auto left = create(0,"cow",7.5), right = create(0,"cow",9.5);
    offer(0,left,"wheat");
    offer(0,right,"wheat");
    step(0,80);
    CHECK(!begin_breed(0,row));
    stores[0].divider = false;
    step(0,1);
    CHECK(begin_breed(0,row));
    stores[0].divider = true;
    CHECK(!finish_breed(row,true));
    CHECK(!mc_mobs_wire_alive(row.child) && inspect(0,left).love > 0);
}

void capacity() {
    reset();
    // 171 pairs compete for 170 free slots. Every successful reservation must
    // own different parents. A later despawn allows the last pair to succeed.
    constexpr int adults = 342;
    std::vector<std::uint32_t> ids;
    for (int i=0; i<adults; ++i) {
        const auto wire = create(1,"chicken",8.5);
        ids.push_back(wire);
        offer(1,wire,"wheat_seeds");
    }
    step(1,60);
    Breed row;
    std::vector<std::uint32_t> used;
    while (begin_breed(1,row)) {
        CHECK(finish_breed(row,true));
        used.push_back(row.first);
        used.push_back(row.second);
    }
    std::sort(used.begin(),used.end());
    CHECK(std::adjacent_find(used.begin(),used.end()) == used.end());
    CHECK(used.size() == 340 && visible(1).size() == kCapacity);
    int waiting = 0;
    for (const auto id : ids) {
        const auto detail = inspect(1,id);
        if (detail.love == 540 && !detail.cooldown) ++waiting;
        else CHECK(detail.cooldown == 6000 && !detail.love);
    }
    CHECK(waiting == 2);
    combat_result = MC_COMBAT_KILL;
    CHECK(player_hit(nullptr,used.front(),2,99,8.5,0,7.5,-1,0,0,nullptr,nullptr,nullptr,true) == 2);
    step(1,1);
    CHECK(begin_breed(1,row) && finish_breed(row,true));
    CHECK(visible(1).size() == kCapacity && !begin_breed(1,row));
}

void persistence(const std::filesystem::path& root) {
    reset();
    const auto a = create(2,"pig",4.5), b = create(2,"pig",6.5);
    offer(2,a,"carrot");
    offer(2,b,"beetroot");
    step(2,12);
    const auto path = save_path(root.string().c_str(),2);
    CHECK(mc_mobs_save(root.string().c_str()) == 2);
    std::vector<Record> records;
    CHECK(!load_records(path,0,records) && records.empty());
    CHECK(load_records(path,2,records) && records.size() == 2);
    CHECK(records[0].state.love_ticks == 588 && records[0].state.breeder == feeder);
    CHECK(records[1].state.love_item == item("beetroot"));
    reset();
    stores[2].loaded = false;
    CHECK(mc_mobs_load(root.string().c_str()) == 2);
    step(2,150);
    CHECK(visible(2).empty());
    CHECK(mc_mobs_save(root.string().c_str()) == 2);
    stores[2].loaded = true;
    while ((clock_tick + 1) % 10) step(2,1);
    step(2,1);
    const auto parents = visible(2);
    CHECK(parents.size() == 2 && parents[0].wire_id != a && parents[1].wire_id != b);
    CHECK(inspect(2,parents[0].wire_id).love == 587);
    step(2,59);
    Breed row;
    CHECK(begin_breed(2,row) && row.breeder == feeder && row.item == item("carrot"));
    CHECK(mc_mobs_save(root.string().c_str()) == 2);
    CHECK(finish_breed(row,true));
    step(2,5);
    CHECK(mc_mobs_save(root.string().c_str()) == 3);
    reset();
    CHECK(mc_mobs_load(root.string().c_str()) == 3);
    const auto family = visible(2);
    CHECK(family.size() == 3 && (family.back().flags & MC_MOB_FLAG_BABY));
    CHECK(inspect(2,family.front().wire_id).cooldown == 5995);
    CHECK(inspect(2,family.back().wire_id).growth == 23995);
    CHECK(inspect(2,family.back().wire_id).origin == static_cast<unsigned>(Origin::breeding));
    CHECK(!begin_breed(2,row));
    records.clear();
    CHECK(load_records(path,2,records) && records.size() == 3);
    const auto saved = records[0].state;
    records[0].state.cooldown = 0;
    records[0].state.love_ticks = 10;
    records[0].state.love_item = static_cast<std::uint16_t>(item("wheat"));
    records[0].state.breeder = feeder;
    CHECK(!save_records(path,2,records)); // Wheat must never enable a pig.
    records[0].state = saved;
    records[0].state.love_ticks = 200;
    CHECK(!save_records(path,2,records));
    records.clear();
    CHECK(load_records(path,2,records) && records[0].state.cooldown == 5995);
}
} // namespace

// One synthetic room with a flat floor at y=0, and an optional north-south
// divider spanning the whole room. All dimensions have independent load flags.
extern "C" std::int64_t mc_store_worldgen_seed(const mc_chunk_store*) { return 0; }
extern "C" const char* mc_worldgen_biome_key(int) { return nullptr; }
extern "C" mc_chunk_store* mc_store_dimension_store(int dim) {
    return dim >= 0 && dim < 3 ? &stores[dim] : nullptr;
}
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int cz) {
    return s && s->loaded && !cx && !cz;
}
extern "C" int mc_store_has_chunk(const mc_chunk_store* s, int cx, int cz) {
    return mc_store_chunk_is_loaded(s,cx,cz);
}
extern "C" int mc_store_load_chunk(mc_chunk_store*, int, int, char*, std::size_t) { return 0; }
extern "C" const std::uint16_t* mc_store_section_ptr(const mc_chunk_store* s, int cx, int cz, int section) {
    if (!mc_store_chunk_is_loaded(s,cx,cz)) return nullptr;
    if (section == 3) return floor_cells.data();
    return s->divider && section == 4 ? wall_cells.data() : nullptr;
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z) {
    const auto* data = mc_store_section_ptr(s,x >> 4,z >> 4,(y+64) >> 4);
    return data ? data[(y & 15)*256 + (z & 15)*16 + (x & 15)] : 0;
}
extern "C" std::uint32_t mc_reg_state_count() { return 2; }
extern "C" std::uint32_t mc_reg_block_of_state(std::uint32_t state) { return state; }
extern "C" const char* mc_reg_block_name(std::uint32_t block) { return block ? "stone" : "air"; }
extern "C" std::uint32_t mc_reg_flags(std::uint32_t block) { return block ? MC_REG_FLAG_SOLID : 0u; }
int mc::rules::get(Id) noexcept { return 1; }

extern "C" void* mc_entity_pool() { return nullptr; }
extern "C" std::uint32_t mc_entity_pool_capacity() { return static_cast<std::uint32_t>(entities.size()); }
extern "C" int mc_entity_spawn(std::uint32_t, double, double, double, double) {
    if (pool_full) return -1;
    for (int i = 0; i < static_cast<int>(entities.size()); ++i) {
        if (entities[i]) continue;
        entities[i] = ++last_id;
        return i;
    }
    return -1;
}
extern "C" void mc_entity_despawn(int slot) { entities.at(slot) = 0; }
extern "C" std::uint32_t mc_entity_id(int slot) { return entities.at(slot); }
extern "C" std::uint32_t mc_entity_alloc_id() { return ++last_id; }
extern "C" void mc_entity_set_health(int, double) {}

extern "C" double mc_entity_health(int) { return combat_result == MC_COMBAT_KILL ? 0. : 9.; }
extern "C" int mc_combat_attack(mc_bridge*,int,int,float) { return combat_result; }
namespace mcchajian::bridge::hot {
alignas(64) EntityPoolBlock g_entity_pool_block{};
alignas(64) ItemDropBlock g_itemdrop_block{};
int spawn_multipart(std::uint32_t,double,double,double,double,std::uint32_t) { std::abort(); }
}
// These symbols serve the unrelated host-only diagnostic and arrow paths.
// A test accidentally executing one should fail loudly.
extern "C" mc_bridge* mc_bridge_create(std::size_t,std::size_t) { std::abort(); }
extern "C" void mc_bridge_destroy(mc_bridge*) { std::abort(); }
extern "C" void mc_bridge_set_current(mc_bridge*) { std::abort(); }
extern "C" mc_bridge* mc_bridge_current() { std::abort(); }
extern "C" void mc_bridge_begin_tick(mc_bridge*,std::uint64_t) { std::abort(); }
extern "C" int mc_itemdrop_spawn(mc_chunk_store*,double,double,double,int,int) { std::abort(); }
extern "C" int mc_itemdrop_active_count() { std::abort(); }
bool mc::projectiles::sweep(const Arrow&,const mc_chunk_store*,Impact&) { std::abort(); }
double mc::projectiles::contact(const Arrow&,double,double,double,double,double) { std::abort(); }

int main(int argc, char** argv) {
    CHECK(argc == 2);
    const std::filesystem::path root(argv[1]);
    CHECK(std::filesystem::create_directories(root));
    std::fill(floor_cells.begin()+15*256,floor_cells.end(),std::uint16_t{1});
    for (int y=0; y<16; ++y) {
        for (int z=0; z<16; ++z) wall_cells[y*256 + z*16 + 8] = 1;
    }
    foods();
    feeds();
    veto_and_retry();
    interruption();
    separated();
    capacity();
    persistence(root);
    mc_mobs_shutdown();
    std::printf("PASS mob breeding checks=%u ticks=%llu\n", checks,
                static_cast<unsigned long long>(clock_tick));
}
