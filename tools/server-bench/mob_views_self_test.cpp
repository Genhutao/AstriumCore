// Compile the production visibility code with small packet encoders. Real
// protocol IDs, UUIDs and chunk ordering are checked by --mob-views.
#include <array>
#include <cassert>
#include <cmath>
#include <cstdio>
#include <limits>
#include <random>
#include "../../native/src/net/mob_observers.h"
#include "../../native/src/net/player_pose_views.h"

namespace mc::net {
namespace {
constexpr std::uint8_t spawn = 1, motion = 2, remove = 3;
std::int32_t spawning = 0;

void note(WriteBuffer& output, std::uint8_t operation, std::int32_t id) {
    output.append_u8(operation);
    output.append_u8(static_cast<std::uint8_t>(id >> 8));
    output.append_u8(static_cast<std::uint8_t>(id));
}
}

void append_play_dragon(WriteBuffer& output,std::int32_t entity,float,int) {
    note(output,91,entity);
}

void append_play_mob_age(WriteBuffer& output, std::int32_t id, bool baby, int variant) {
    note(output,static_cast<std::uint8_t>(80 + (baby ? 4 : 0) + variant),id);
}
void append_play_set_equipment_for(std::int32_t id,WriteBuffer& output,std::int32_t entity,
                                   const PlayEquipmentItem* items,std::size_t count) {
    assert(id==entity && items && count==1 && items->slot_ordinal==0 && items->local_slot==-1);
    assert(items->count==1 && items->item_registry_id==894);
    note(output,90,id);
}
void append_play_entity_flags(WriteBuffer& output, std::int32_t id, std::uint8_t flags) {
    assert(flags == kPlayEntityFlagGlowing);
    note(output,flags,id);
}
void append_play_remove_entities(WriteBuffer& output, const std::int32_t* ids, std::size_t count) {
    for (std::size_t i = 0; i < count; ++i) note(output, remove, ids[i]);
}
bool play_add_entity_template_init(PlayAddEntityTemplate&, std::int32_t id,
                                   const std::uint8_t[16], std::int32_t) noexcept {
    spawning = id;
    return true;
}
void append_play_add_entity(WriteBuffer& output, const PlayAddEntityTemplate&, double, double,
                            double, float, float) {
    note(output, spawn, spawning);
}

namespace {
using namespace mob_views;
bool expected(PlayChunkScope scope, int x, int z) {
    // Independent copy of the old chunk enumeration predicate.
    const int dx = std::max(0, std::abs(x - scope.cx) - 2);
    const int dz = std::max(0, std::abs(z - scope.cz) - 2);
    return dx * dx + dz * dz < scope.radius * scope.radius;
}

void check_chunk_geometry() {
    for (int radius = 2; radius <= 8; ++radius) {
        const PlayChunkScope scope{-19, 23, radius};
        for (int x = -32; x <= 32; ++x) {
            for (int z = -32; z <= 36; ++z) {
                assert(scope.contains(x, z) == expected(scope, x, z));
            }
        }
    }
    const PlayChunkScope edge{std::numeric_limits<int>::min(), std::numeric_limits<int>::max(), 8};
    assert(!edge.contains(std::numeric_limits<int>::max(), std::numeric_limits<int>::min()));
    assert(!PlayChunkScope{}.contains(0, 0));
    std::puts("PASS chunk scope equals reference rounded views for all supported radii and signed coordinates");
}

void check_membership() {
    constexpr int observers = 24, slots = 512;
    using Bytes = std::array<std::uint8_t, slots + 1>;
    std::array<Membership, observers> old;
    std::array<PlayChunkScope, observers> scopes{};
    std::mt19937 rng(0x774ab4);
    std::vector<mc_mob_view> rows;
    Registry registry;
    for (int tick = 0; tick < 256; ++tick) {
        const bool membership_change = tick % 5 == 0;
        if (membership_change) {
            registry.entries.clear();
            rows.clear();
            const int limit = tick % 35 ? slots : (tick % 70 ? 0 : 6);
            for (int id = 1; id <= limit; ++id) {
                if (tick % 15 != 0 && rng() % 6 == 0) continue;
                auto& track = registry.entries[id];
                track.row = rows.size();
                track.cx = static_cast<int>(rng() % 21) - 10;
                track.cz = static_cast<int>(rng() % 21) - 10;
                auto& view = rows.emplace_back();
                view.wire_id = static_cast<std::uint32_t>(id);
                view.net_type = 150;
            }
        }
        WriteBuffer changes;
        for (auto& [id, track] : registry.entries) {
            track.offset = changes.size();
            if (tick % 7 && rng() % 4) note(changes, motion, static_cast<std::int32_t>(id));
            track.length = changes.size() - track.offset;
        }
        Publication publication(registry, rows, changes);
        for (int i = 0; i < observers; ++i) {
            auto& scope = scopes[i];
            const bool moved = !scope.radius || rng() % 5 == 0;
            if (moved) {
                scope = i % 3 == 0 ? PlayChunkScope{0, 0, 8}
                      : i % 3 == 1 ? PlayChunkScope{100, 200, 2}
                      : PlayChunkScope{static_cast<int>(rng() % 25) - 12,
                                       static_cast<int>(rng() % 25) - 12, 2 + static_cast<int>(rng() % 7)};
            }
            if (rng() % 29 == 0) old[i].reset();  // dimension entry
            Membership next;
            const auto& output = publication.frame(scope, old[i], moved || membership_change || !old[i], next);
            assert(next && std::is_sorted(next->begin(), next->end()) &&
                   std::adjacent_find(next->begin(), next->end()) == next->end());
            Bytes operations{};
            assert(output.size() % 3 == 0);
            for (std::size_t offset = 0; offset < output.size(); offset += 3) {
                const int id = 256 * output.data()[offset + 1] + output.data()[offset + 2];
                assert(id > 0 && id <= slots && !operations[id]);
                operations[id] = output.data()[offset];
            }
            for (int id = 1; id <= slots; ++id) {
                const auto current = registry.entries.find(id);
                const bool visible = current != registry.entries.end() &&
                    expected(scope, current->second.cx, current->second.cz);
                const bool previous = contains(old[i], id);
                const int op = !visible ? (previous ? remove : 0) :
                               !previous ? spawn : current->second.length ? motion : 0;
                assert(contains(next, id) == visible && operations[id] == op);
            }
            old[i] = std::move(next);
        }
    }
    mc_mob_view illuminated{};
    illuminated.wire_id = 72;
    illuminated.net_type = 150;
    illuminated.flags = MC_MOB_FLAG_GLOWING;
    WriteBuffer frame;
    assert(append_mob_spawn_frame(frame,illuminated) && frame.size() == 6);
    assert(frame.data()[0] == spawn && frame.data()[3] == kPlayEntityFlagGlowing &&
           frame.data()[2] == 72 && frame.data()[5] == 72);
    for (int type : {16,97,115,128,146}) {
        illuminated.net_type=type;
        illuminated.flags=0;
        WriteBuffer armed;
        assert(append_mob_spawn_frame(armed,illuminated));
        assert(armed.size()==(type==146 ? 3u : 6u));
        if (type!=146) {
            assert(armed.data()[3]==90 && armed.data()[5]==72);
            illuminated.flags=MC_MOB_FLAG_DRAWING | MC_MOB_FLAG_AGGRESSIVE;
            WriteBuffer drawn;
            assert(append_mob_spawn_frame(drawn,illuminated) && drawn.size()==16);
            const std::uint8_t tail[]={9,kPlayClientboundSetEntityData,72,8,0,1,15,0,4,0xff};
            assert(std::equal(std::begin(tail),std::end(tail),drawn.data()+6));
        }
    }
    illuminated.net_type = 26;
    illuminated.flags = MC_MOB_FLAG_BABY | MC_MOB_FLAG_WARM_CHICKEN;
    WriteBuffer chick;
    assert(append_mob_spawn_frame(chick,illuminated) && chick.size() == 6);
    assert(chick.data()[3] == 86 && chick.data()[5] == 72);
    illuminated.flags = MC_MOB_FLAG_COLD_CHICKEN;
    WriteBuffer adult;
    assert(append_mob_spawn_frame(adult,illuminated) && adult.size() == 6);
    assert(adult.data()[3] == 80 && adult.data()[5] == 72);
    std::puts("PASS 3145728 mob-observer decisions and late-viewer glow, age, variant replay");
}
}
}

static void verify_player_pose_views() {
    mc::net::PlayerPoseViews peers;
    int attempts = 0;
    auto delivery = [&](bool succeeds = true) { ++attempts; return succeeds; };
    peers.begin();
    assert(!peers.visit(10, true, 0, delivery));
    assert(!peers.visit(20, false, 1, delivery));
    assert(peers.visit(30, true, 3, delivery));
    peers.finish();
    assert(attempts == 1 && !peers.empty());
    peers.begin();
    assert(!peers.visit(30, true, 3, delivery));
    assert(peers.visit(10, true, 3, delivery));
    assert(!peers.visit(20, true, 1, [&] { return delivery(false); }));
    peers.finish();
    peers.begin();
    assert(peers.visit(20, true, 1, delivery));
    assert(!peers.visit(30, false, 3, delivery));
    assert(!peers.visit(10, false, 0, delivery));
    peers.finish();
    assert(attempts == 4);
    peers.begin();
    assert(peers.visit(30, true, 3, delivery)); // unchanged state needs re-entry
    assert(peers.visit(10, true, 0, delivery)); // unseen release clears a stale pose
    assert(!peers.visit(20, true, 1, delivery));
    peers.finish();
    peers.begin();
    assert(peers.visit(30, true, 0, delivery));
    peers.finish(); // viewer 20 disconnected
    assert(attempts == 7 && peers.empty());
    peers.begin();
    assert(peers.visit(10, true, 3, delivery, 50));
    peers.finish();
    peers.begin();
    assert(!peers.visit(10, true, 3, delivery, 50));
    peers.finish();
    peers.begin();
    assert(peers.visit(10, true, 3, delivery, 51)); // same ID, new pairing after respawn
    peers.finish();
    assert(attempts == 9);
    std::puts("PASS player pose deduplication, failed sends, hidden reset, re-entry and disconnect");
}

int main() {
    verify_player_pose_views();
    mc::net::check_chunk_geometry();
    mc::net::check_membership();
}
