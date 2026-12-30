#include <chrono>
#include <cstdio>
#include <cstdlib>
#include "../../native/src/world/mob_collision.h"

struct mc_chunk_store {
    int minimum = -32, maximum = 32;
    bool floor = true;
    unsigned wall = 0;
    int wall_lo = 0, wall_hi = 0, wall_x = 1;
    int roof = 16;
    int ledge = 32;
    int hole = 32;
    bool gap = false;
    bool corridor = false;
    std::uint64_t reads = 0;
};
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int) {
    return cx >= s->minimum && cx < s->maximum;
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z) {
    const_cast<mc_chunk_store*>(s)->reads++;
    if (y == -1 && s->floor && x < s->ledge && x != s->hole) return 1;
    if (y == s->roof) return 1;
    if (s->corridor && z != 0 && y >= 0 && y < 4) return 1;
    if (x == s->wall_x && y >= s->wall_lo && y <= s->wall_hi && !(s->gap && z == 0)) return s->wall;
    return 0;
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

void sample_cost() {
    mc_chunk_store grid;
    State m = start();
    constexpr int iterations = 500000;
    const auto begin = std::chrono::steady_clock::now();
    for (int i = 0; i < iterations; ++i) {
        const double direction = (i & 64) ? -.14 : .14;
        move(&grid, zombie, m, direction, direction * .4);
    }
    const double ns = std::chrono::duration<double, std::nano>(std::chrono::steady_clock::now() - begin).count();
    check(near(m.y, 0) && m.on_ground, "walking trace", m);
    std::printf("sample %d flat-world ticks %.2f ns/tick %.2f block reads/tick x=%.2f\n",
                iterations, ns / iterations, double(grid.reads) / iterations, m.x);
}
}

int main() {
    motion_cases();
    sample_cost();
    std::printf("PASS native swept mob movement %u checks\n", checks);
}
