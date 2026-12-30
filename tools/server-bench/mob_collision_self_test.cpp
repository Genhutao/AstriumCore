#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include "../../native/src/world/mob_navigation.h"

struct mc_chunk_store {
    int minimum = -32, maximum = 32;
    bool floor = true;
    unsigned wall = 0;
    int wall_lo = 0, wall_hi = 0, wall_x = 1;
    int roof = 16;
    int ledge = 32;
    int hole = 32;
    bool gap = false;
    int end_z = 4096;
    bool corridor = false;
    bool operator==(const mc_chunk_store&) const = default;
};
static unsigned fixture(const mc_chunk_store& world, int x, int y, int z) {
    const auto* s = &world;
    if (y == -1 && s->floor && x < s->ledge && x != s->hole) return 1;
    if (y == s->roof) return 1;
    if (s->corridor && z != 0 && y >= 0 && y < 4) return 1;
    if (x == s->wall_x && y >= s->wall_lo && y <= s->wall_hi && std::abs(z) <= s->end_z && !(s->gap && z == 0)) return s->wall;
    return 0;
}
// Materialize a real section layout once per change to the synthetic world.
// The comparison executable uses the same backing arrays via mc_store_get.
struct Section {
    std::uint16_t states[4096];
    bool allocated;
};
struct Chunk { Section sections[3]; };
static Chunk chunks[6][6];
static mc_chunk_store previous;
static bool valid;

static void prepare(const mc_chunk_store& world) {
    if (valid && previous == world) return;
    previous = world;
    valid = true;
    for (int cz = -3; cz < 3; ++cz) {
        for (int cx = -3; cx < 3; ++cx) {
            for (int section = 3; section < 6; ++section) {
                auto& entry = chunks[cz + 3][cx + 3].sections[section - 3];
                entry.allocated = false;
                for (int i = 0; i < 4096; ++i) {
                    const auto state = fixture(world, cx * 16 + (i & 15), section * 16 - 64 + (i >> 8),
                                               cz * 16 + ((i >> 4) & 15));
                    entry.states[i] = static_cast<std::uint16_t>(state);
                    if (state) entry.allocated = true;
                }
            }
        }
    }
}

static std::uint64_t lookups;
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int) {
    prepare(*s);
    return cx >= s->minimum && cx < s->maximum;
}
extern "C" const std::uint16_t* mc_store_section_ptr(const mc_chunk_store*, int cx,
                                                      int cz, int section) {
    ++lookups;
    if (cx < -3 || cx >= 3 || cz < -3 || cz >= 3 || section < 3 || section >= 6) return nullptr;
    const auto& e = chunks[cz + 3][cx + 3].sections[section - 3];
    return e.allocated ? e.states : nullptr;
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* store, int x, int y, int z) {
    const auto* cells = mc_store_section_ptr(store, x >> 4, z >> 4, (y + 64) >> 4);
    if (!cells) return 0;
    const int i = (x & 15) + ((z & 15) << 4) + ((y & 15) << 8);
    return std::atomic_ref<const std::uint16_t>(cells[i]).load(std::memory_order_relaxed);
}
extern "C" std::uint32_t mc_reg_block_of_state(std::uint32_t state) { return state; }
extern "C" std::uint32_t mc_reg_flags(std::uint32_t state) { return state ? MC_REG_FLAG_SOLID : 0u; }

namespace {
using namespace mc::mobs;
using namespace mc::mobs::motion;
Size size(float w, float h) { return Size(mc_mob_type_def{0, "", w, h, 1, 0}); }
const Size zombie = size(.6f, 1.95f);
const Size pig = size(.9f, .9f);
const Size spider = size(1.4f, .9f);

State start(double x = .5, double y = 0, double z = .5) {
    State m{};
    m.x = x;
    m.y = y;
    m.z = z;
    m.on_ground = y == 0;
    return m;
}
unsigned checks;
void check(bool ok, const char* name, const State& m) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr, "FAIL %s pos=(%.8f,%.8f,%.8f) velocity=(%.8f,%.8f,%.8f) ground=%d\n",
                     name, m.x, m.y, m.z, m.vx, m.vy, m.vz, m.on_ground);
        std::exit(1);
    }
}

bool near(double a, double b) { return std::abs(a - b) < 1e-7; }

void motion_cases() {
    mc_chunk_store grid;
    State m = start();
    grid.wall = 13197; // bottom slab
    for (int i = 0; i < 5; ++i) move(&grid, zombie, m, .14, 0);
    check(near(m.x, 1.2) && near(m.y, .5) && m.on_ground, "walk onto slab", m);
    for (int i = 0; i < 15; ++i) move(&grid, zombie, m, .14, 0);
    check(near(m.y, 0) && m.on_ground, "walk off slab", m);

    grid.wall = 1;
    m = start();
    double highest = 0;
    for (int i = 0; i < 15; ++i) {
        move(&grid, zombie, m, .14, 0);
        if (i == 1) check(m.y > .4 && m.y < .5 && !m.on_ground, "jump trajectory", m);
        highest = (std::max)(highest, m.y);
    }
    check(highest > 1.2 && highest < 1.3 && m.x > 1.8 && near(m.y, 1) && m.on_ground, "land full block", m);

    m = start();
    grid.roof = 2;
    for (int i = 0; i < 12; ++i) move(&grid, zombie, m, .14, 0);
    check(near(m.x, 1 - zombie.radius) && near(m.y, 0) && m.on_ground, "no jump under ceiling", m);
    m.vy = .4;
    move(&grid, zombie, m, 0, 0);
    check(near(m.y + zombie.height, 2) && !m.on_ground && !m.vy, "headroom", m);
    move(&grid, zombie, m, 0, 0);
    check(near(m.y, 0) && m.on_ground, "head bump then gravity", m);

    grid = {};
    grid.wall = 6795;
    m = start();
    for (int i = 0; i < 25; ++i) move(&grid, zombie, m, .14, 0);
    check(near(m.x + zombie.radius, 1.375) && near(m.y, 0), "fence cannot be climbed", m);
    m = start(1.45, 8, .5);
    for (int i = 0; i < 23; ++i) move(&grid, pig, m, 0, 0);
    check(near(m.y, 1.5) && m.on_ground, "land on tall fence", m);

    grid.wall = 5463; // thin door plane
    grid.wall_hi = 2;
    m = start(-.75);
    m.vx = 3.2;
    m.vz = .25;
    move(&grid, zombie, m, 0, 0);
    check(near(m.x + zombie.radius, 1) && !m.vx && near(m.z, .75) && m.vz > 0, "swept hit and slide", m);
    m = start(3);
    m.vx = -3.2;
    move(&grid, zombie, m, 0, 0);
    check(near(m.x - zombie.radius, 1.1875) && !m.vx, "reverse sweep", m);
    grid.wall = 1;
    grid.gap = true;
    m = start();
    for (int i = 0; i < 16; ++i) move(&grid, pig, m, .14, 0);
    check(m.x > 2.5 && near(m.y, 0), "narrow mob through gate", m);
    m = start(0);
    for (int i = 0; i < 16; ++i) move(&grid, spider, m, .14, 0);
    check(near(m.x + spider.radius, 1), "wide mob cannot fit", m);
    grid.gap = false;
    grid.wall_lo = 1;
    m = start();
    for (int i = 0; i < 16; ++i) move(&grid, pig, m, .14, 0);
    check(m.x > 2.5 && near(m.y, 0), "short mob under lintel", m);
    m = start();
    for (int i = 0; i < 16; ++i) move(&grid, zombie, m, .14, 0);
    check(near(m.x + zombie.radius, 1) && near(m.y, 0), "tall mob cannot fit", m);

    grid = {};
    grid.ledge = 1;
    m = start(1.25);
    move(&grid, zombie, m, 0, 0);
    check(near(m.y, 0) && m.on_ground, "partial support", m);
    move(&grid, zombie, m, .14, 0);
    check(m.y < 0 && !m.on_ground && m.vy < 0, "leave edge", m);
    grid = {};
    grid.minimum = -1;
    grid.maximum = 1;
    for (double sign : {1., -1.}) {
        m = start(15 * sign);
        m.vx = sign * 3.2;
        move(&grid, zombie, m, .14 * sign, 0);
        check(near(std::abs(m.x) + zombie.radius, 16) && m.on_ground, "missing chunk", m);
        move(&grid, zombie, m, -.14 * sign, 0);
        check(near(std::abs(m.x) + zombie.radius, 15.86), "turn back", m);
    }
    grid = {};
    const auto giant = size(16, 8);
    m = start(-4, 3);
    for (int i = 0; i < 15; ++i) move(&grid, giant, m, 0, 0);
    check(m.on_ground && near(m.y, 0), "large collision list", m);
    grid.wall = 30000;
    grid.wall_hi = 4;
    m = start(-1);
    m.vx = 3.2;
    move(&grid, zombie, m, 0, 0);
    check(near(m.x + zombie.radius, 1), "dynamic solid fallback", m);
}

void navigation_cases() {
    mc_chunk_store grid;
    grid.wall = 1;
    grid.wall_x = 3;
    grid.wall_hi = 2;
    grid.end_z = 1;
    State m = start();
    navigation::Route path{};
    navigation::Search search;
    check(search.plan(&grid, zombie, m, 6.5, 0, .5, path), "route around wall", m);
    bool walked_around = false;
    for (int i = 0; i < 105; ++i) {
        navigation::Budget budget;
        const double x = m.x, z = m.z;
        const auto h = navigation::steer(&grid, zombie, m, 6.5, 0, .5, path, budget, 19, 0);
        move(&grid, zombie, m, h.x * h.speed, h.z * h.speed);
        path.feedback(m, x, z, h.x, h.z, h.speed);
        if (m.x > 3 - zombie.radius && m.x < 4 + zombie.radius) {
            check(std::abs(m.z - .5) >= 1.5 + zombie.radius - tolerance, "detour clears corner", m);
            walked_around = true;
        }
    }
    check(walked_around && length_sq(6.5 - m.x, .5 - m.z) < 1.0001, "chase after detour", m);
    m = start();
    grid.wall_hi = 0;
    check(search.plan(&grid, zombie, m, 6.5, 0, .5, path) && path.count == 7, "jumpable ledge", m);
    path.track(m, 8.5, 0, .5);
    check(!path.active(), "moving target invalidates route", m);
    grid.wall_hi = 2;
    grid.end_z = 40;
    check(!search.plan(&grid, zombie, m, 6.5, 0, .5, path) &&
          search.expanded == navigation::Search::expansion_limit && !path.active(), "bounded search", m);
    grid.gap = true;
    check(search.plan(&grid, zombie, m, 6.5, 0, .5, path), "one-block gap", m);
    check(!search.plan(&grid, spider, m, 6.5, 0, .5, path), "spider needs wider opening", m);
    grid = {};
    grid.hole = 3;
    check(!search.plan(&grid, zombie, m, 6.5, 0, .5, path), "no bridge over void", m);
    grid.hole = 32;
    grid.maximum = 1;
    check(!search.plan(&grid, zombie, m, 16.5, 0, .5, path), "no routing via unloaded column", m);
    grid.maximum = 2;
    m = start(-8.5, 0, -.5);
    grid.wall = 1;
    grid.wall_x = -4;
    grid.wall_hi = 3;
    grid.end_z = 1;
    check(search.plan(&grid, zombie, m, -.5, 0, -.5, path), "negative-coordinate detour", m);

    navigation::Budget budget;
    int routed = 0;
    for (std::uint32_t id = 1; id <= 512; ++id) {
        navigation::Route order{};
        order.stall = 4;
        (void)navigation::steer(&grid, zombie, m, -.5, 0, -.5, order, budget, id, static_cast<int>(id));
        if (order.active()) ++routed;
    }
    check(routed == 2 && budget.searches == 0 && budget.expanded <= 256, "per-tick search budget", m);
    std::array<bool, 512> visited{};
    int next = 511;
    for (int tick = 0; tick < 256; ++tick) {
        navigation::Budget round;
        round.first = next;
        for (int slot = 511; slot >= 0; --slot) {
            if (round.start(slot)) visited[slot] = true;
        }
        next = round.next;
    }
    check(std::all_of(visited.begin(), visited.end(), [](bool ok) { return ok; }),
          "bounded searches cannot starve low slots", m);
    grid.end_z = 50;
    constexpr int iterations = 300;
    const auto begin = std::chrono::steady_clock::now();
    for (int i = 0; i < iterations; ++i) {
        check(!search.plan(&grid, zombie, m, -.5, 0, -.5, path), "sealed wall", m);
    }
    const double us = std::chrono::duration<double, std::micro>(std::chrono::steady_clock::now() - begin).count();
    std::printf("sample %d sealed-wall searches %.2f us/search, max expanded=%d\n",
                iterations, us / iterations, search.expanded);
}

void sample_cost() {
    mc_chunk_store grid;
    State m = start();
    prepare(grid);
    lookups = 0;
    constexpr int iterations = 500000;
    const auto begin = std::chrono::steady_clock::now();
    for (int i = 0; i < iterations; ++i) {
        const double direction = (i & 64) ? -.14 : .14;
        move(&grid, zombie, m, direction, direction * .4);
    }
    const double ns = std::chrono::duration<double, std::nano>(std::chrono::steady_clock::now() - begin).count();
    check(near(m.y, 0) && m.on_ground, "walking trace", m);
    std::printf("sample %d flat-world ticks %.2f ns/tick %.2f section lookups/tick x=%.2f\n",
                iterations, ns / iterations, double(lookups) / iterations, m.x);
}
}

int main() {
    motion_cases();
    sample_cost();
    navigation_cases();
    std::printf("PASS native swept mob movement %u checks\n", checks);
}
