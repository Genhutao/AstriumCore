// Standalone: real terrain state registry, replaceability, collision shapes,
// game rules and egg logic. Small controlled doubles cover store races and
// exhaustion of the shared item entity pool without requiring a JVM.
#include "dragon_egg.h"
#include "gameplay_rules.h"
#include "furnace_data.h"
#include "itemdrop.h"
#include "paired_block.h"
#include "mcchajian/registry/api.h"

#include <array>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <mutex>
#include <set>
#include <thread>
#include <vector>

using mc::dragon_egg::Pos;
using Key = std::array<int, 3>;
struct mc_chunk_store {
    int dim{};
    std::map<Key, std::uint16_t> cells;
    std::set<std::pair<int,int>> unloaded;
};
namespace {
using namespace mc::dragon_egg;
std::array<mc_chunk_store, 3> stores;
std::mutex write_lock;
int dirty = 0, light = 0, broadcast = 0, fail_after = -1, reserved = 0, drops = 0;
int drop_dim = -1, drop_id = 0;
double drop_y = 0;
bool full = false;
unsigned checks = 0;
void check(bool ok, const char* expr, int line) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr, "FAIL line %d: %s\n", line, expr);
        std::exit(1);
    }
}
#define CHECK(...) check((__VA_ARGS__), #__VA_ARGS__, __LINE__)
std::uint32_t id(const char* name) {
    const auto block = mc_reg_find_block(name);
    CHECK(block >= 0);
    return mc_reg_block_default_state(static_cast<std::uint32_t>(block));
}
void init() {
    reset();
    mc::rules::initialize({});
    for (int i = 0; i < 3; ++i) { stores[i] = {}; stores[i].dim = i; }
    dirty = light = broadcast = drops = 0;
    full = false;
    fail_after = -1;
    CHECK(reserved == 0);
}
void put(int dim, Pos p, std::uint32_t value) {
    auto* store = &stores[dim];
    const auto old = mc_store_get(store,p.x,p.y,p.z);
    if (value) store->cells[{p.x,p.y,p.z}] = static_cast<std::uint16_t>(value);
    else store->cells.erase({p.x,p.y,p.z});
    changed(store,p.x,p.y,p.z,old,value);
}
std::uint32_t get(int dim, Pos p) {
    return mc_store_get(&stores[dim],p.x,p.y,p.z);
}
void ticks(int n) { while (n-- > 0) tick(); }
} // namespace

extern "C" mc_chunk_store* mc_store_dimension_store(int dim) {
    return dim >= 0 && dim < 3 ? &stores[dim] : nullptr;
}
extern "C" int mc_store_dimension(const mc_chunk_store* s) { return s ? s->dim : -1; }
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int cz) {
    return s && !s->unloaded.contains({cx,cz});
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z) {
    auto it = s->cells.find({x,y,z});
    return it == s->cells.end() ? 0 : it->second;
}
extern "C" const std::uint16_t* mc_store_section_ptr(const mc_chunk_store* s, int cx, int cz, int si) {
    thread_local std::array<std::uint16_t, 4096> section;
    section.fill(0);
    for (const auto& [k,v] : s->cells) {
        const auto [x,y,z] = k;
        if ((x >> 4) == cx && (z >> 4) == cz && ((y+64) >> 4) == si)
            section[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] = v;
    }
    return section.data();
}
int mc::store_detail::compare_exchange(mc_chunk_store* s, int x, int y, int z,
                                       std::uint32_t old, std::uint32_t next) {
    if (!s || mc_store_get(s,x,y,z) != old) return 0;
    if (fail_after == 0) { fail_after = -1; return 0; }
    if (fail_after > 0) --fail_after;
    put(s->dim,{x,y,z},next);
    return 1;
}
extern "C" int mc_world_dirty_mark_block_dim(int, int, int, int) { ++dirty; return 1; }
std::mutex& mc::net::play_store_write_mutex() { return write_lock; }
void mc::net::play_light_mark_change_dim(int,int,int,int,std::uint32_t,std::uint32_t,bool) noexcept {
    ++light;
}
void mc::net::play_broadcast_block_update(int x, int y, int z, std::uint32_t value, int dim) noexcept {
    CHECK(get(dim,{x,y,z}) == value);
    ++broadcast;
}
int mc_itemdrop_batch::reserve(double, double y, double, const mc_itemdrop_batch_entry* entries,
                               std::uint32_t n, ExtensionLookup, int dim) noexcept {
    CHECK(n == 1 && entries->count == 1 && entries->patch_len == 0);
    if (full) return MC_ITEMDROP_FULL;
    CHECK(!reserved && !size_);
    ++reserved;
    size_ = n;
    dimension_ = dim;
    drop_id = entries->item_id;
    drop_y = y;
    return MC_ITEMDROP_OK;
}
void mc_itemdrop_batch::publish(int dim) noexcept {
    if (!size_) return;
    CHECK(reserved == 1 && dim == dimension_);
    --reserved;
    ++drops;
    drop_dim = dim;
    size_ = 0;
}
mc_itemdrop_batch::~mc_itemdrop_batch() noexcept { if (size_) --reserved; }

namespace {
void choices() {
    init();
    const Pos from{0,68,0};
    CHECK(!is_egg(0) && is_egg(id("dragon_egg")) && !is_egg(id("stone")));
    CHECK(!valid(-1, from) && !valid(3, from));
    CHECK(valid(0, {-1048576,-64,1048575}) && !valid(0, {1048576,0,0}));
    CHECK(valid(0, {0,319,0}) && !valid(0, {0,320,0}));
    CHECK(valid(1, {0,255,0}) && !valid(1, {0,-1,0}) && !valid(2, {0,256,0}));
    CHECK(within_range(0, from, {-15,75,15}) && !within_range(0, from, {16,68,0}));
    CHECK(!within_range(0, from, {0,60,0}) && !within_range(0, from, from));
    CHECK(!destination(2, from, 42));
    put(2,from,state());
    CHECK(destination(2,from,0) == Pos{-2,65,6});
    CHECK(destination(2,from,1) == Pos{10,68,3});
    CHECK(destination(2,from,42) == Pos{11,73,-11});
    CHECK(destination(2,from,UINT64_MAX) == Pos{-3,64,1});
    CHECK(destination(2,from,2357701890557313181ULL) == Pos{-12,69,-3});
    CHECK(get(2,from) == state() && !dirty && !broadcast && !light);
    int calls = 0;
    CHECK(!choose(2,from,1,[&](Pos) { ++calls; return false; }));
    CHECK(calls >= 990 && calls <= 1000);
    for (int i = 0; i < 20000; ++i) {
        const int dim = i % 3;
        const Pos p{i % 2 ? 1048575 : -1048576, i % 2 ? bottom(dim) : dim ? 255 : 319, 0};
        const auto out = choose(dim,p,i,[](Pos){return true;});
        CHECK(out && within_range(dim, p, *out));
    }
}

void moves() {
    init();
    const Pos from{-1,68,-1}, to{1,69,0};
    put(2,from,state());
    put(0,from,id("stone"));
    CHECK(!move(0,from,to) && !move(2,from,{16,68,0}));
    stores[2].unloaded.insert({0,0});
    CHECK(!move(2,from,to));
    stores[2].unloaded.clear();
    put(2,to,id("water"));
    CHECK(!move(2,from,to));
    put(2,to,id("cave_air"));
    fail_after = 1; // source CAS succeeds, second loses its target
    CHECK(!move(2,from,to));
    CHECK(get(2,from) == state() && get(2,to) == id("cave_air"));
    CHECK(!dirty && !light && !broadcast);
    CHECK(move(2,from,to));
    CHECK(!get(2,from) && get(2,to) == state() && get(0,from) == id("stone"));
    CHECK(dirty == 2 && light == 2 && broadcast == 2);
    CHECK(!move(2,from,to) && !destination(2,from,42));
    put(2,to,id("dirt")); // intervening edit before tick
    ticks(100);
    CHECK(get(2,to) == id("dirt") && !drops && dirty == 2);
}

void falling() {
    for (int dim = 0; dim < 3; ++dim) {
        init();
        put(dim, {4,60,5}, id("stone"));
        put(dim, {4,62,5}, id("water"));
        put(dim, {4,63,5}, id("stone"));
        put(dim, {4,64,5}, state());
        ticks(30);
        CHECK(get(dim,{4,64,5}) == state() && !dirty);
        put(dim, {4,63,5}, 0); // support crosses a section boundary
        ticks(kDelay-1);
        CHECK(get(dim,{4,64,5}) == state() && !dirty);
        ticks(30);
        CHECK(!get(dim,{4,64,5}) && get(dim,{4,61,5}) == state());
        CHECK(get(dim,{4,62,5}) == id("water"));
        CHECK(!drops && dirty == 2 && light == 2 && broadcast == 2);
        put(dim,{4,60,5},0);
        ticks(kDelay + 1);
        put(dim,{4,60,5},id("stone"));
        ticks(60);
        CHECK(get(dim,{4,61,5}) == state() && !drops);
    }
    init();
    put(0,{0,-64,0},id("stone"));
    put(0,{0,319,0},state());
    ticks(280);
    CHECK(get(0,{0,-63,0}) == state() && !get(0,{0,319,0}));
    put(0,{0,-64,0},0);
    ticks(115);
    CHECK(!get(0,{0,-63,0}) && !drops);
    put(2,{0,0,0},state());
    ticks(115);
    CHECK(!get(2,{0,0,0}) && !drops);
    init();
    put(2,{0,50,0},id("stone"));
    put(2,{0,89,0},state());
    put(2,{0,90,0},state());
    put(2,{0,91,0},state());
    // Each source sits 38 blocks above its final cell. The 51st motion
    // sample crosses the floor, starting at tick 5, hence the 55th tick.
    for (int y = 51; y <= 53; ++y) {
        ticks(54);
        CHECK(get(2,{0,y+38,0}) == state() && !get(2,{0,y,0}));
        tick();
        CHECK(get(2,{0,y,0}) == state() && !get(2,{0,y+38,0}));
    }
    CHECK(!drops && dirty == 6);
}

void drops_and_backpressure() {
    for (const char* obstruction : {"torch", "stone_slab"}) {
        for (int allowed: {0,1}) {
            init();
            CHECK(mc::rules::set(mc::rules::Id::EntityDrops,allowed));
            put(2, {1,50,3}, id("stone"));
            put(2, {1,51,3}, id(obstruction));
            put(2, {1,58,3}, state());
            ticks(80);
            CHECK(!get(2,{1,58,3}) && get(2,{1,51,3}) == id(obstruction));
            CHECK(drops == allowed && !reserved);
            CHECK(dirty == 1 && light == 1 && broadcast == 1);
            if (allowed) CHECK(drop_dim == 2 && drop_id == 437 && drop_y == 51.25);
        }
    }
    init();
    put(1,{2,30,2},id("stone"));
    put(1,{2,31,2},id("torch"));
    put(1,{2,39,2},state());
    full = true;
    ticks(120);
    CHECK(!dirty && !drops && get(1,{2,39,2}) == state());
    full = false;
    fail_after = 0; // reserved item must be released on failed source exchange
    ticks(5);
    CHECK(!dirty && !reserved && !drops && get(1,{2,39,2}) == state());
    ticks(20);
    CHECK(!get(1,{2,39,2}) && drops == 1 && !reserved && drop_dim == 1);
    ticks(100);
    CHECK(drops == 1);
}

void fairness() {
    init();
    // Exactly one tick's budget of long flights. A newer short flight must be
    // promoted by deadline rather than sitting behind them for 150+ ticks.
    for (int x = 0; x < 256; ++x) put(0,{x,319,0},state());
    put(0,{256,50,0},id("stone"));
    put(0,{256,52,0},state());
    ticks(24);
    CHECK(get(0,{256,51,0}) == state() && !get(0,{256,52,0}));
    CHECK(get(0,{0,319,0}) == state() && !drops && dirty == 2);
}

void reload() {
    init();
    const Pos p{-17,80,-1};
    put(2,{-17,42,-1},id("stone"));
    put(2,p,state());
    ticks(18); // simulated shutdown while falling
    CHECK(get(2,p) == state());
    forget(&stores[2]);
    ticks(100);
    CHECK(get(2,p) == state());
    loaded(&stores[2], -2,-1,1u << 8); // unrelated section
    ticks(100);
    CHECK(get(2,p) == state());
    std::vector<std::thread> threads;
    for (int t=0;t<4;++t) threads.emplace_back([] { loaded(&stores[2], -2,-1,1u << 9); });
    for (auto& thread: threads) thread.join();
    ticks(100);
    CHECK(!get(2,p) && get(2,{-17,43,-1}) == state() && dirty == 2 && !drops);
}
} // namespace

int main() {
    choices();
    moves();
    falling();
    drops_and_backpressure();
    fairness();
    reload();
    std::printf("PASS dragon egg: %u checks; bounded teleport, CAS, swept gravity, drop reservation and reload\n", checks);
}
