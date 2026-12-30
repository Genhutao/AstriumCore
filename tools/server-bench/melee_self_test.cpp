// Compile in isolation with melee_self_test.ps1. Only storage reads and the
// host clock are fixtures. Reach and hit accounting use the production headers.
#include <cassert>
#include <cmath>
#include <cstdio>
#include <limits>
#include "../../native/src/bridge/combat.h"
#include "../../native/src/world/melee_reach.h"

namespace mcchajian::bridge::hot {
EntityPoolBlock g_entity_pool_block{};
}

struct mc_chunk_store {
    bool wall = false;
    std::uint32_t block = 1;
    int x = 0, y = 0, z = 0;
    bool missing = false;
};
extern "C" mc_bridge* mc_bridge_current() { return nullptr; }
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* store, int cx, int) {
    return !store->missing || cx == 0;
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z) {
    return s->wall && s->x == x && s->y == y && s->z == z ? s->block : 0u;
}
extern "C" std::uint32_t mc_reg_block_of_state(std::uint32_t state) { return state; }
extern "C" std::uint32_t mc_reg_flags(std::uint32_t id) { return id ? MC_REG_FLAG_SOLID : 0u; }

int main() {
    using namespace mcchajian::bridge::hot;
    auto& state = g_entity_pool_block;
    state.slots[0].id = 7;
    state.slots[0].health = 20;
    state.slots[1].id = 8;
    state.slots[1].health = 20;
    auto& hit = state.combat.slots[1];
    auto& header = state.combat.header;
    assert(combat_attack(nullptr, 0, 1, 0) == MC_COMBAT_BAD_PARAM);
    assert(combat_attack_resolved(nullptr, 0, 1, -1, true, .4, true) == MC_COMBAT_BAD_PARAM);
    assert(combat_attack_resolved(nullptr, 0, 1, std::numeric_limits<float>::quiet_NaN(),
                                  true, .4, true) == MC_COMBAT_BAD_PARAM);
    assert(!hit.hurt_until_tick && !header.attack_count && !header.deaths_total);
    hit.invulnerable = 1;
    assert(combat_attack_resolved(nullptr, 0, 1, 0, true, .4, true) == MC_COMBAT_INVULNERABLE);
    hit.invulnerable = 0;
    assert(combat_attack_resolved(nullptr, 0, 1, 0, true, .4, true) == MC_COMBAT_HIT);
    assert(hit.hurt_until_tick == MC_COMBAT_HURT_TICKS && hit.last_hurt_by_id == 7 && hit.last_damage == 0);
    assert(state.slots[1].health == 20 && header.attack_count == 1 && !header.deaths_total);
    assert(combat_attack(nullptr, 0, 1, 2) == MC_COMBAT_IMMUNE);
    assert(combat_attack_resolved(nullptr, 0, 1, 0, true, .4, true) == MC_COMBAT_IMMUNE);
    assert(header.attack_count == 1 && !header.deaths_total);
    hit.hurt_until_tick = 0;
    assert(combat_attack_resolved(nullptr, 0, 1, 20, false, .4, true, 5) == MC_COMBAT_HIT);
    assert(state.slots[1].health == 5 && !state.slots[1].dead);
    assert(header.attack_count == 2 && !header.deaths_total);
    hit.hurt_until_tick = 0;
    assert(combat_attack(nullptr, 0, 1, 20) == MC_COMBAT_KILL);
    assert(header.attack_count == 3 && header.deaths_total == 1 && state.slots[1].health == 0);
    std::puts("PASS native zero rejection, absorbed hit immunity, cancelled death revival and lethal hit accounting");

    using mc::combat::melee_in_reach;
    mc_chunk_store store;
    assert(melee_in_reach(&store, 0, 0, 0, 6, 0, 0, 36));
    assert(!melee_in_reach(&store, 0, 0, 0, 6, .1, 0, 36));
    assert(!melee_in_reach(&store, 0, 0, 0, 0, 7, 0, 36));
    assert(!melee_in_reach(&store, NAN, 0, 0, 1, 0, 0, 36));
    store.missing = true;
    assert(!melee_in_reach(&store, 0, 0, 0, -.1, 0, 0, 36));
    assert(!melee_in_reach(&store, 15, 0, 0, 16, 0, 0, 36));
    assert(melee_in_reach(&store, .1, 0, 0, 0, 0, 0, 36));
    store.missing = false;
    store.wall = true;
    store.y = 1;
    for (int i = -200; i <= 200; i++) {
        store.x = i;
        assert(!melee_in_reach(&store, i - 2, 0, .5, i + 2, 0, .5, 36));
        assert(!melee_in_reach(&store, i + 2, 0, .5, i - 2, 0, .5, 36));
        assert(!melee_in_reach(&store, i + .5, -1, .5, i + .5, 2, .5, 36));
        assert(!melee_in_reach(&store, i - 1.5, 0, -1.5, i + 2.5, 0, 2.5, 36));
        assert(melee_in_reach(&store, i - 2, 0, 1, i + 2, 0, 1, 36));
        assert(melee_in_reach(&store, i - 2, 1, .5, i + 2, 1, .5, 36));
    }
    std::puts("PASS 3D melee reach, occlusion, negative cells, loaded chunks and exact boundary traversal");

    store.x = store.z = 0;
    store.y = 1;
    store.block = 13197; // lower stone slab
    assert(!melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36));
    assert(melee_in_reach(&store, -1, .5, .5, 2, .5, .5, 36));
    using mc::combat::mob_eye_height;
    using mc::combat::player_melee_in_reach;
    constexpr mc_mob_type_def zombie{150, "zombie", .6f, 1.95f, 20, 1};
    constexpr mc_mob_type_def spider{124, "spider", 1.4f, .9f, 16, 1};
    constexpr mc_mob_type_def custom{2000, "custom", .5f, .5f, 10, 1};
    assert(mob_eye_height(zombie) == 1.74f && mob_eye_height(spider) == .65f);
    assert(mob_eye_height(custom) == .425);
    assert(melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36, mob_eye_height(zombie), 1.62));
    assert(!melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36, mob_eye_height(zombie), 1.27));
    assert(!melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36, NAN, 1.62));
    assert(player_melee_in_reach(&store, -1, 0, .5, 1.62, 2, 0, .5, .6, 1.8, 36));
    assert(!player_melee_in_reach(&store, -1, 0, .5, 1.27, 2, 0, .5, .6, 1.8, 36));
    assert(!player_melee_in_reach(&store, -1, 0, .5, 1.62, 2, 0, .5, .6, .6, 36));
    assert(player_melee_in_reach(&store, -1, 0, .5, .4, 2, 0, .5, .6, .6, 36));
    assert(player_melee_in_reach(&store, 2, 0, .5, 1.62, 8.3, 0, .5, .6, 1.8, 36));
    assert(!player_melee_in_reach(&store, 2, 0, .5, 1.62, 8.301, 0, .5, .6, 1.8, 36));
    assert(!player_melee_in_reach(&store, 2, 0, .5, 1.62, NAN, 0, .5, .6, 1.8, 36));
    assert(!player_melee_in_reach(&store, 2, 0, .5, 1.62, 3, 0, .5, NAN, 1.8, 36));
    store.missing = true;
    assert(!player_melee_in_reach(&store, 15, 0, 0, 1.62, 16.1, 0, 0, 1.4, .9, 36));
    store.missing = false;
    std::puts("PASS eye-to-eye mob attacks, player eye-to-box reach, pose, unloaded owners and dynamic fallback");
    store.block = 13195; // upper stone slab
    assert(melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36));
    assert(!melee_in_reach(&store, -1, .5, .5, 2, .5, .5, 36));
    store.block = 5465; // north, left hinge, closed
    assert(!melee_in_reach(&store, .5, 0, -1, .5, 0, 2, 36));
    assert(melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36));
    store.block = 5463; // opens along the west edge
    assert(melee_in_reach(&store, .5, 0, -1, .5, 0, 2, 36));
    assert(!melee_in_reach(&store, .12, 0, -1, .12, 0, 2, 36));
    assert(!melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36));
    store.block = 6795; // isolated fence post
    assert(!melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36));
    assert(melee_in_reach(&store, -1, 0, .25, 2, 0, .25, 36));
    const auto post = mc::collision::bounds(store.block, 0, 1, 0);
    assert(post.surface(.4, .4, .6, .6, 2.5) == 2.5);
    assert(post.surface(.4, .4, .6, .6, 2.4) < 0);
    assert(post.surface(0, 0, .375, .375, 10) < 0);
    assert(!post.overlaps(0, 1, 0, .375, 3, 1));
    assert(post.overlaps(0, 1, 0, .376, 3, 1));
    store.block = 15077; // bamboo, including position-dependent horizontal offset
    for (int x = -4000; x <= 4000; x += 37) {
        store.x = x;
        store.z = -x;
        const auto stalk = mc::collision::bounds(store.block, x, 1, -x).local(0);
        const double z = -x + (stalk.z0 + stalk.z1) / 2;
        assert(!melee_in_reach(&store, x - 1, 0, z, x + 2, 0, z, 36));
        assert(melee_in_reach(&store, x - 1, 0, z - .11, x + 2, 0, z - .11, 36));
    }
    store.block = 30000; // Registry fallback for an unindexed solid mod block.
    store.x = store.z = 0;
    assert(!melee_in_reach(&store, -1, 0, .5, 2, 0, .5, 36));
    store.missing = true;
    assert(!melee_in_reach(&store, -1, 0, 0, -1, 0, 0, 36));
    std::puts("PASS slab, door, fence, position-dependent bamboo and dynamic mod geometry");
}
