// Use melee_self_test.ps1. Only registry, storage, and the global wire-ID
// counter are fixtures. Compile the production motion and save code directly.
#include <algorithm>
#include "../../native/src/world/mob_identity.h"
#include <cassert>
#include <bit>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <limits>
#include <mutex>
#include <random>
#include <string_view>
#include "../../native/src/net/projectile_players.h"
#include <vector>
#include "../../native/src/bridge/itemdrop.h"
#include "../../native/src/world/projectiles.h"
#include "miniz.h"

namespace mcchajian::bridge::hot {
ItemDropBlock g_itemdrop_block{};
}

struct mc_chunk_store {
    bool missing = false;
    std::uint32_t state = 1;
    int x = 0, y = 1, z = 0;
};
static mc_chunk_store level;
static std::size_t loaded_checks;
extern "C" void mc_itemdrop_ensure_init() {}
extern "C" mc_chunk_store* mc_store_current() { return &level; }
extern "C" mc_chunk_store* mc_store_dimension_store(int) { return &level; }
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int) {
    ++loaded_checks;
    return !s->missing || cx == 0;
}
extern "C" std::uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z) {
    return s->x == x && s->y == y && s->z == z ? s->state : 0;
}
extern "C" std::uint32_t mc_reg_block_of_state(std::uint32_t state) { return state; }
extern "C" std::uint32_t mc_reg_flags(std::uint32_t id) { return id ? MC_REG_FLAG_SOLID : 0u; }

namespace {
using namespace mc::projectiles;
namespace fs = std::filesystem;
using Bytes = std::vector<std::uint8_t>;

using Position = PlayerIndex::Position;

struct Player {
    std::mutex mutex;
    Uuid id{};
    Position pos{};
    bool online = true;
    Position sample() {
        std::lock_guard lock(mutex);
        return pos;
    }
};

void player_index() {
    std::mt19937 engine(58392);
    const auto next = [&]() {
        return (static_cast<double>(engine() % 8192) - 4096) / 16.;
    };
    PlayerIndex index;
    std::size_t queries = 0;
    for (int n : {0, 1, 11, 12, 23, 24, 64, 256}) {
        std::vector<Player> players(n);
        for (int i = 0; i < n; ++i) {
            auto& peer = players[i];
            peer.pos = {next(), next(), i % 3};
            peer.id[0] = static_cast<std::uint8_t>(i);
            peer.online = i % 9 != 0;
            if (i >= 1 && i <= 4) peer.pos = {-16.,16.,1};
        }
        if (n > 2) players[0].id = players[1].id;  // stale session before a matching live one
        for (int arrows : {1, 6, 12, 47, 48, 2048}) {
            std::size_t samples = 0;
            index.begin_tick(n,arrows,[&](auto i){return players[i].id.data();});
            for (int t = 0; t < 512; ++t) {
                Position point{next(),next(),t%3};
                if (n && t%3 != 2) {
                    point = players[t%n].pos;
                    point.x += t%3 == 0 ? -1.45 : 1.45;
                    point.z += t%3 == 0 ? 1.45 : -1.45;
                }
                auto id = n ? players[t%n].id : Uuid{};
                if (t%7 == 0) id[15] = 1;
                auto same = [&](std::size_t i) { return players[i].online && players[i].id == id; };
                const auto candidate = [&](std::size_t i) {
                    const auto& p = players[i].pos;
                    return players[i].online && p.dimension == point.dimension &&
                            std::abs(p.x-point.x) <= 1.45 && std::abs(p.z-point.z) <= 1.45;
                };
                std::size_t expected = PlayerIndex::none;
                std::vector<std::size_t> original, indexed;
                for (std::size_t i = 0; i < players.size(); ++i) {
                    if (expected == PlayerIndex::none && same(i)) expected = i;
                    if (candidate(i)) original.push_back(i);
                }
                assert(index.owner(id,same) == expected);
                index.pickup(point.dimension,point.x,point.z,[&](auto i){
                    ++samples;
                    return players[i].pos;
                },[&](auto i){
                    if (candidate(i)) indexed.push_back(i);
                    return false;
                });
                assert(original == indexed);
                ++queries;
            }
            assert(samples == (arrows < 6 ? 0 : players.size()));
        }
    }
    std::printf("PASS %zu ordered pickup and owner queries vs brute force, chunk edges and stale sessions\n", queries);
}

// Deliberately times only the candidate lookup and its position lock. Native
// host/network/physics costs are outside this fixture. No wall-clock gate.
void benchmark(int n, int count, bool crowded) {
    std::vector<Player> players(n);
    std::vector<Position> shots;
    for (int i = 0; i < n; ++i) {
        players[i].id[0] = static_cast<std::uint8_t>(i);
        players[i].pos = {crowded ? .5 : (i%16)*24.+.5, crowded ? .5 : (i/16)*24.+.5, 0};
    }
    for (int j = 0; j < count; ++j) {
        auto pos = players[j%n].pos;
        if (j % 8 != 0) pos.x += 8.;
        shots.push_back(pos);
    }
    PlayerIndex index;
    const int rounds = (std::max)(8, 300000 / (n*count));
    std::uint64_t baseline = 0;
    const auto time = [&](bool optimized) {
        std::uint64_t checksum = 0;
        auto begin = std::chrono::steady_clock::now();
        for (int tick = 0; tick < rounds; ++tick) {
            if (optimized) index.begin_tick(n,count,[&](auto i){return players[i].id.data();});
            for (int j = 0; j < count; ++j) {
                const auto& shot = shots[j];
                const auto& id = players[(j+tick)%n].id;
                auto same = [&](auto i){return players[i].id == id;};
                auto visit = [&](auto i) {
                    auto p = players[i].sample();
                    if (p.dimension != shot.dimension || std::abs(p.x-shot.x) > 1.45 ||
                            std::abs(p.z-shot.z) > 1.45) return false;
                    checksum += i+1;
                    return true;
                };
                if (optimized) {
                    checksum += index.owner(id,same);
                    index.pickup(shot.dimension,shot.x,shot.z,[&](auto i){return players[i].sample();},visit);
                } else {
                    for (std::size_t i = 0; i < players.size(); ++i) if (same(i)) {checksum += i; break;}
                    for (std::size_t i = 0; i < players.size(); ++i) if (visit(i)) break;
                }
            }
        }
        if (!optimized) baseline = checksum;
        else assert(checksum == baseline);
        const auto elapsed = std::chrono::steady_clock::now() - begin;
        return std::chrono::duration<double,std::micro>(elapsed).count() / rounds;
    };
    std::array<double,5> before{}, after{};
    for (int round = 0; round < 5; ++round) {
        before[round] = time(false);
        after[round] = time(true);
    }
    std::sort(before.begin(),before.end());
    std::sort(after.begin(),after.end());
    std::printf("projectile-index players=%d arrows=%d crowded=%d us/tick baseline=%.3f indexed=%.3f checksum=%llu\n",
            n,count,crowded ? 1 : 0,before[2],after[2],static_cast<unsigned long long>(baseline));
}

Arrow make_arrow(int id) {
    Arrow a;
    a.id = id;
    a.x = -1; a.y = 1.25; a.z = .5; a.vx = 3;
    a.flags = kPickup | kCritical;
    a.uuid[6] = 0x40;
    a.uuid[8] = 0x80;
    a.shooter[4] = 0x91;
    for (int i = 0; i < 4; ++i) a.uuid[15-i] = static_cast<std::uint8_t>(id >> (i*8));
    return a;
}

void trace() {
    Arrow a = make_arrow(10);
    Impact hit;
    assert(sweep(a,&level,hit) && hit.face == 4 && std::abs(hit.t-1./3) < 1e-10);
    assert(contact(a,-.5,0,.5,.6,1.8) < hit.t);
    assert(contact(a,1.5,0,.5,.6,1.8) > hit.t);
    assert(contact(a,-.5,0,.5,.6,.6) == 1);
    stick(a,hit);
    assert(a.grounded() && a.state == 1 && a.shake == 7 && !(a.flags & kCritical) &&
           std::abs(a.x+.05) < 1e-10);
    unstick(a);
    assert(!a.grounded() && std::abs(a.vx-.3) < 1e-9);
    a.flags |= kBurning;
    fly(a,true);
    assert(std::abs(a.vx-.18) < 1e-9 && a.vy == -.05 && !(a.flags & kBurning));
    a = make_arrow(11);
    level.state = 13197;
    for (int i = 0; i < 100; ++i) {
        a.y = 1 + (i + .5) / 100;
        hit = {};
        assert(sweep(a,&level,hit) && ((hit.t < 1) == (i < 50)));
    }
    level.state = 5465; // closed oak door, thin face
    a.x = .5; a.y = 1.5; a.z = -7; a.vx = 0; a.vz = 15;
    hit = {};
    assert(sweep(a,&level,hit) && hit.t > .46 && hit.t < .54 && hit.face == 2);
    level.state = 5463;
    hit = {};
    assert(sweep(a,&level,hit) && hit.t == 1);
    a.x = 15.5; a.z = .5; a.vx = 3; a.vz = 0;
    level.missing = true;
    const auto before = a.encode();
    assert(!sweep(a,&level,hit) && before == a.encode());
    Arrow bottle = a;
    bottle.flags = kBottle;
    const auto original = bottle.encode();
    assert(bottle.type() == kBottleType && bottle.throwable() && !bottle.pearl());
    assert(!throwable_sweep(bottle,&level,hit,false) && original == bottle.encode());
    level.missing = false;
    assert(sweep(a,&level,hit) && hit.t == 1);
    std::puts("PASS arrow slab, thin-door, unloaded-boundary, hitbox, drag, fire and support semantics");
    assert(throwable_sweep(bottle,&level,hit,false) && hit.t == 1);
    fly(bottle,false);
    assert(std::abs(bottle.x-18.47)<1e-8 && std::abs(bottle.y-(a.y-.07*.99))<1e-8);
    bottle.flags |= kNoGravity;
    assert(throwable_sweep(bottle,&level,hit,true));
    fly(bottle,true);
    assert(std::abs(bottle.vy+.07*.99*.8)<1e-9 && std::abs(bottle.vx-3*.99*.8)<1e-9);
    std::puts("PASS bottle pre-sweep gravity, water inertia, no gravity and unloaded-segment rollback");
    for (int kind : {kEgg,kEgg | kColdEgg,kEgg | kWarmEgg,kSnowball}) {
        auto shot = a;
        shot.flags = kind;
        assert(shot.throwable() && shot.breaks_on_impact() && !shot.bottle() && !shot.pearl());
        assert(shot.type() == ((kind & kEgg) ? kEggType : kSnowballType));
        level.missing = true;
        const auto old = shot.encode();
        assert(!throwable_sweep(shot,&level,hit,false) && shot.encode() == old);
        level.missing = false;
        assert(throwable_sweep(shot,&level,hit,false) && hit.t == 1);
        fly(shot,false);
        assert(std::abs(shot.x-18.47)<1e-8 && std::abs(shot.y-(a.y-.03*.99))<1e-8);
        assert(throwable_sweep(shot,&level,hit,true));
        fly(shot,true);
        assert(std::abs(shot.vy+(.03*.99+.03)*.8)<1e-9);
    }
    std::puts("PASS three egg variants and snowballs: gravity, air and water drag, unloaded rollback");
}

Bytes read(const fs::path& path) {
    std::ifstream in(path,std::ios::binary);
    assert(in);
    return Bytes(std::istreambuf_iterator<char>(in),{});
}

void write(const fs::path& path, const Bytes& bytes) {
    std::ofstream stream(path,std::ios::binary|std::ios::trunc);
    assert(stream.write(reinterpret_cast<const char*>(bytes.data()),static_cast<std::streamsize>(bytes.size())));
}

void repair_crc(Bytes& bytes) {
    const auto crc = mz_crc32(MZ_CRC32_INIT,bytes.data(),bytes.size()-4);
    for (int i = 0; i < 4; ++i) bytes[bytes.size()-1-i] = static_cast<std::uint8_t>(crc >> (i*8));
}

void queries(bool measure) {
    const auto rows = active();
    assert(rows.size() == kCapacity);
    std::vector<std::int64_t> matches;
    for (auto& shot : rows) {
        assert(by_id(shot.id) == &shot);
        const auto fields = shot.encode();
        snapshot_uuid(shot.dimension,fields[2],fields[3],matches);
        assert(std::equal(matches.begin(),matches.end(),fields.begin(),fields.end()));
        snapshot_uuid((shot.dimension + 1) % 3,fields[2],fields[3],matches);
        assert(matches.empty());
    }
    const QueryBox west{-16,0,0,0,0,16,true}, east{0,0,0,16,0,16,true};
    const QueryBox nearby{-.8,1,.45,-.7,1.5,.55,false};
    const QueryBox tangent{-.75,1,.45,-.6,1.5,.55,false};
    Arrow point = make_arrow(1024);
    assert(west.includes(point) && !east.includes(point) && nearby.includes(point) && !tangent.includes(point));
    point.flags = kPearl;
    assert(!nearby.includes(point));
    point.x = -16;
    assert(west.includes(point));
    point.x = 0;
    assert(!west.includes(point) && east.includes(point));
    loaded_checks = 0;
    snapshot(0,0,matches,&tangent);
    assert(matches.empty() && loaded_checks == 0);
    snapshot(0,0,matches,&west);
    assert(matches.size() == (kCapacity - 2) * kWords && loaded_checks == 1);
    snapshot(0,0,matches,&east);
    assert(matches.size() == kWords && loaded_checks == 2);
    level.missing = true;
    snapshot(0,0,matches,&west);
    assert(matches.empty());
    snapshot(-1,rows.back().id,matches);
    assert(matches.empty());
    level.missing = false;

    std::mt19937 random(58241);
    for (int i = 0; i < 512; ++i) {
        const double x = (static_cast<int>(random() % 2048)-1024) / 64.;
        const double y = (static_cast<int>(random() % 64)-32) / 8.;
        const double z = (static_cast<int>(random() % 1024)-512) / 64.;
        const QueryBox box{x,y,z,x+10,y+2,z+7,i%2==0};
        const int dimension = i % 4 - 1;
        snapshot(dimension,0,matches,&box);
        std::size_t offset = 0;
        for (const auto& shot : rows) {
            if (dimension >= 0 && shot.dimension != dimension) continue;
            const auto radius = shot.pearl() ? .125 : .25;
            if (box.anchors) {
                if (shot.x < x || shot.x >= x+10 || shot.z < z || shot.z >= z+7) continue;
            } else if (shot.x <= x-radius || shot.x >= x+10+radius || shot.z <= z-radius ||
                    shot.z >= z+7+radius || shot.y <= y-2*radius || shot.y >= y+2) continue;
            const auto fields = shot.encode();
            assert(offset + kWords <= matches.size() &&
                   std::equal(fields.begin(),fields.end(),matches.begin()+offset));
            offset += kWords;
        }
        assert(offset == matches.size());
    }
    std::puts("PASS 2048 indexed ID/UUID rows, 512 bounded snapshots, loaded chunks and signed seams");
    if (!measure) return;
    std::array<double,5> brute{}, indexed{};
    std::uint64_t expected = 0;
    const auto elapsed = [&](bool use_index) {
        std::uint64_t checksum = 0;
        auto begin = std::chrono::steady_clock::now();
        for (int repeat = 0; repeat < 16; ++repeat) {
            for (std::size_t i = 0; i < rows.size(); ++i) {
                const auto wanted = rows[(i * 137 + repeat) % rows.size()].id;
                if (use_index) checksum += by_id(wanted)->id;
                else {
                    for (const auto& shot : rows) {
                        if (shot.id == wanted && !shot.removed) { checksum += shot.id; break; }
                    }
                }
            }
        }
        if (!use_index) expected = checksum;
        assert(checksum == expected);
        return std::chrono::duration<double,std::micro>(std::chrono::steady_clock::now() - begin).count() / 16.;
    };
    for (int i = 0; i < 5; ++i) { brute[i] = elapsed(false); indexed[i] = elapsed(true); }
    std::sort(brute.begin(),brute.end());
    std::sort(indexed.begin(),indexed.end());
    std::printf("projectile-row 2048 ID lookups us baseline=%.3f indexed=%.3f checksum=%llu\n",
            brute[2],indexed[2],static_cast<unsigned long long>(expected));
}

void storage(const fs::path& root, bool measure) {
    const auto name = root.string();
    const auto path = root / "projectiles.dat";
    assert(fs::create_directory(root));
    assert(load(name.c_str()) == 0);
    const int first = reserve(), nested = reserve();
    assert(nested != first && first > 0 && active().empty());
    auto a = make_arrow(first), b = make_arrow(nested);
    a.x = 2;
    a.flags |= kCrossbow | kSpectral | (2 << kPierceShift);
    a.glow_ticks = 1007;
    b.dimension = 2;
    b.x = 17;
    auto cancelled=make_arrow(first);
    cancelled.reject(19);
    ++cancelled.age;
    assert(!cancelled.ignoring(20,0.) && cancelled.ignoring(19,0.));
    cancelled.reject(20);
    ++cancelled.age;
    assert(cancelled.ignoring(20,0.) && cancelled.ignoring(19,0.));
    ++cancelled.age;
    assert(!cancelled.ignoring(19,.2) && cancelled.ignoring(20,0.));
    ++cancelled.age;
    assert(!cancelled.ignoring(19,0.) && !cancelled.penetrated());
    auto wa = a.encode(), wb = b.encode();
    assert(finish(nested,&wb));
    auto* original = by_id(nested);
    assert(finish(first,&wa) && !finish(first,&wa) && by_id(nested) == original);
    assert(!update(nested,&wa));
    // A valid proxy update may tune the duration but cannot change entity type,
    // apply a timer to an ordinary arrow or smuggle in a negative duration.
    auto edited = wa;
    edited[13] = a.flags;
    assert(update(first,&edited) && by_id(first)->glow_ticks == 0);
    edited[13] = a.flags & ~kSpectral;
    assert(!update(first,&edited));
    edited[13] = (std::int64_t{INT32_MAX} << 32) | a.flags;
    assert(update(first,&edited) && by_id(first)->glow_ticks == INT32_MAX);
    assert(update(first,&wa) && by_id(first)->glow_ticks == 1007);
    edited = wb;
    edited[13] |= std::int64_t{1} << 32;
    assert(!update(nested,&edited));
    for (const auto flags : {std::int64_t{kPearl | kSpectral}, INT64_MIN | kSpectral,
                             std::int64_t{kPearl | kBottle}, std::int64_t{kSpectral | kBottle},
                             std::int64_t{kBottle | kPickup}, std::int64_t{kBottle | kCritical},
                             std::int64_t{kEgg | kSnowball}, std::int64_t{kEgg | kWarmEgg | kColdEgg},
                             std::int64_t{kColdEgg}, std::int64_t{kSnowball | kWarmEgg},
                             std::int64_t{kEgg | kPickup}, std::int64_t{kSnowball | kSpectral},
                             std::int64_t{1} << 32, std::int64_t{1} << 31}) {
        const int other = reserve();
        auto denied = make_arrow(other).encode();
        denied[13] = flags;
        assert(!finish(other,&denied) && !by_id(other));
    }
    auto* piercing = by_id(first);
    assert(piercing && piercing->pierce_level() == 2 && piercing->penetrate(7));
    assert(!piercing->penetrate(7) && piercing->penetrated() == 1);
    // A stale plugin update may alter velocity, never restore a spent penetration.
    assert(update(first,&wa) && piercing->struck(7) && piercing->penetrated() == 1);
    wa = piercing->encode();
    int ticket = reserve();
    auto duplicate = wa;
    duplicate[0] = ticket;
    assert(!finish(ticket,&duplicate));
    ticket = reserve();
    auto invalid = make_arrow(ticket).encode();
    invalid[9] = std::bit_cast<std::int64_t>((std::numeric_limits<double>::quiet_NaN)());
    assert(!finish(ticket,&invalid));
    ticket = reserve();
    assert(finish(ticket,nullptr));
    assert(save(name.c_str()) == 2);
    const auto bytes = read(path);
    assert(bytes.size() == 16 + 2 * (kWords - 1) * 8);
    assert(load(name.c_str()) == 2 && active()[0].id != nested && active()[1].id != first);
    wa[0] = active()[1].id;
    wb[0] = active()[0].id;
    assert(active()[0].encode() == wb && active()[1].encode() == wa);
    auto& restored = active()[1];
    assert(restored.type() == kSpectralArrowType && restored.glow_ticks == 1007 &&
           !active()[0].spectral() && active()[0].glow_ticks == 0);
    assert(restored.penetrated() == 1 && restored.pierce_level() == 2 && !restored.struck(7));
    assert(restored.penetrate(8) && !restored.penetrate(9));
    std::puts("PASS piercing segment exclusion, listener update and persisted penetration budget");
    std::vector<std::int64_t> out;
    level.missing = true;
    snapshot(-1,0,out);
    assert(out.size() == kWords && out[0] == wa[0]);
    level.missing = false;
    snapshot(2,0,out);
    assert(out.size() == kWords && out[0] == wb[0]);
    snapshot(-1,0,out);
    assert(out.size() == 2*kWords);
    const auto invalid_file = [&](const Bytes& broken) {
        write(path,broken);
        assert(load(name.c_str()) < 0 && active().empty());
        int id = reserve();
        auto fresh = make_arrow(id).encode();
        assert(finish(id,&fresh));
        assert(save(name.c_str()) < 0 && read(path) == broken);
    };
    auto broken = bytes;
    broken.back() ^= 1;
    invalid_file(broken);
    broken = bytes;
    broken.resize(30);
    invalid_file(broken);
    broken = bytes;
    std::copy_n(broken.begin()+20,16,broken.begin()+20+(kWords-1)*8);
    repair_crc(broken);
    invalid_file(broken);
    broken = bytes;
    broken[12+5*8] = 0x7f;
    broken[13+5*8] = 0xf8;
    repair_crc(broken);
    invalid_file(broken);
    broken = bytes;
    broken[19] = 3;
    repair_crc(broken);
    invalid_file(broken);
    constexpr std::size_t first_flags = 12 + 12 * 8;
    broken = bytes;
    broken[first_flags + 3] |= 1; // timer on the normal arrow
    repair_crc(broken);
    invalid_file(broken);
    broken = bytes;
    broken[first_flags + (kWords - 1) * 8] |= 0x80; // negative spectral duration
    repair_crc(broken);
    invalid_file(broken);
    std::puts("PASS spectral timer bounds, immutable projectile type and malformed records with a valid CRC");
    std::puts("PASS arrow ID admission, recursive publication, UUID identity, snapshots and malformed save protection");

    write(path,bytes);
    assert(load(name.c_str()) == 2);
    while (active().size() < kCapacity) {
        int id = reserve();
        auto shot = make_arrow(id).encode();
        assert(finish(id,&shot));
    }
    assert(reserve() == 0);
    queries(measure);
    const auto erased = active()[0].encode();
    assert(update(active()[0].id,nullptr));
    snapshot_uuid(2,erased[2],erased[3],out);
    assert(out.empty() && !by_id(static_cast<int>(erased[0])));
    compact();
    assert(!by_id(static_cast<int>(erased[0])));
    for (auto& row : active()) {
        assert(by_id(row.id) == &row);
        const auto fields = row.encode();
        snapshot_uuid(row.dimension,fields[2],fields[3],out);
        assert(out.size() == kWords && out[0] == row.id);
    }
    int last = reserve();
    assert(last > 0 && reserve() == 0 && finish(last,nullptr));
    for (auto& shot : active()) shot.removed = true;
    compact();
    assert(save(name.c_str()) == 0 && read(path).size() == 16 && load(name.c_str()) == 0);
    for (std::uint32_t wire : {1u,0x4000u,0xc000u,0x1ffffffeu,0xfaddebfeu,0xffffffffu}) {
        Uuid owner{};
        mc::mobs::mob_entity_uuid(wire,owner.data());
        assert(mc::mobs::wire_from_uuid(owner.data())==wire);
        owner[10]^=1;
        assert(mc::mobs::wire_from_uuid(owner.data())==0);
    }
    for (int effect=0;effect<=3;++effect) {
        const int archer=0x1133c000+effect;
        auto shot=make_arrow(reserve());
        mc::mobs::mob_entity_uuid(archer,shot.shooter.data());
        shot.flags=kMobShot;
        shot.mob_effect=effect;
        auto words=shot.encode();
        assert(finish(shot.id,&words,archer));
        assert(by_id(shot.id)->mob_owner==archer && by_id(shot.id)->mob_effect==effect);
        words[10]=std::bit_cast<std::int64_t>(.5);
        assert(update(shot.id,&words) && by_id(shot.id)->vy==.5 && by_id(shot.id)->mob_owner==archer);
        words[13]^=kMobShot;
        assert(!update(shot.id,&words));
        words[13]^=kMobShot;
        words[4]^=1;
        assert(!update(shot.id,&words));
        for (int bad=0;bad<5;++bad) {
            shot.id=reserve();
            words=shot.encode();
            if (bad==0) words[4]^=1;
            if (bad==1) words[13]|=kPearl;
            if (bad==2) words[13]|=std::int64_t{4}<<32;
            assert(!finish(shot.id,&words,bad==3 ? 0 : bad==4 ? archer+1 : archer));
            assert(!by_id(shot.id));
        }
    }
    assert(save(name.c_str())==4 && load(name.c_str())==4);
    for (int i=0;i<4;++i) {
        const auto& shot=active()[i];
        assert(shot.mob_shot() && !shot.mob_owner && shot.shooter==Uuid{});
        assert(shot.mob_effect==i && !shot.glow_ticks && (shot.encode()[13]>>32)==i);
    }
    std::puts("PASS hostile arrow ownership, potion variants, session detachment and invalid flags");
    assert(fs::remove(path) && fs::remove(root));
    std::puts("PASS 2048-arrow cap includes reservations, reclaimed slot and last-removal save");
}
} // namespace

int main(int argc, char** argv) {
    trace();
    player_index();
    const bool measure = argc == 2 && std::string_view(argv[1]) == "--benchmark";
    if (measure) {
        benchmark(2, 1, false);
        benchmark(12, 32, false);
        benchmark(64, 256, false);
        benchmark(256, 2048, false);
        benchmark(256, 2048, true);
    }
    storage(std::filesystem::temp_directory_path() /
            ("astrium-arrow-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count())),measure);
}
