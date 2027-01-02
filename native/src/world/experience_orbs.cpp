#include "experience_orbs.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <vector>

#include "../bridge/itemdrop.h"
#include "../net/buffer.h"
#include "miniz.h"

namespace mc::experience {
namespace {
std::vector<Orb> rows;
// Only changes to the *size* of rows and this admission queue need the mutex.
// Physics, pickup and packet encoding retain exclusive tick-thread ownership.
struct PendingReward {
    int amount, dimension;
    double x, y, z;
    std::array<std::uint8_t, 16> actor;
    SpawnReason reason;
};
std::mutex admission;
std::array<PendingReward, kCapacity> pending;
std::size_t queued = 0, reserved = 0;

std::size_t row_limit() {
    return kCapacity - queued - reserved;
}

bool dirty = false;
bool save_enabled = false;
constexpr auto kFile = "experience-orbs.dat";
constexpr std::uint8_t kMagic[] = {'A', 'S', 'T', 'X', 'P', 0, 0, 3};
constexpr std::size_t kHeaderBytes = sizeof(kMagic) + 4;
constexpr std::size_t kLegacyRecordBytes = 4 * 4 + 16 + 6 * 8;
constexpr std::size_t kTriggerRecordBytes = kLegacyRecordBytes + 16;
constexpr std::size_t kRecordBytes = kTriggerRecordBytes + 1;
constexpr std::size_t kChecksumBytes = 4;

int split_value(int amount) {
    // For large plugin rewards, keep the number of spawned entities bounded.
    if (amount > 162670129) return amount - 100000;
    for (int denomination : {81335063, 40667527, 20333759, 10166857, 5083423,
                             2541701, 1270849, 635413, 317701, 158849, 79423,
                             39709, 19853, 9923, 4957}) {
        if (amount > denomination) return denomination;
    }
    for (int denomination : {2477, 1237, 617, 307, 149, 73, 37, 17, 7, 3}) {
        if (amount >= denomination) return denomination;
    }
    return 1;
}

bool valid_position(double x, double y, double z) {
    return std::abs(x) <= 30000000 && std::abs(y) <= 2048 && std::abs(z) <= 30000000;
}

int new_id() {
    return static_cast<int>(mcchajian::bridge::hot::itemdrop_alloc_entity_id());
}

bool read_orb(net::Reader& buffer, Orb& orb, std::uint8_t version) {
    const std::uint8_t* source = nullptr;
    using net::CodecError;
    if (buffer.read_i32(orb.dimension) != CodecError::none ||
        buffer.read_i32(orb.value) != CodecError::none ||
        buffer.read_i32(orb.count) != CodecError::none ||
        buffer.read_i32(orb.age) != CodecError::none ||
        buffer.read_bytes(orb.source.size(), source) != CodecError::none) return false;
    std::memcpy(orb.source.data(), source, orb.source.size());
    if (version >= 2) {
        const std::uint8_t* trigger = nullptr;
        if (buffer.read_bytes(orb.trigger.size(), trigger) != CodecError::none) return false;
        std::memcpy(orb.trigger.data(), trigger, orb.trigger.size());
    }
    for (double* field : {&orb.x, &orb.y, &orb.z, &orb.vx, &orb.vy, &orb.vz}) {
        std::int64_t bits;
        if (buffer.read_i64(bits) != CodecError::none) return false;
        *field = std::bit_cast<double>(bits);
    }
    if (version >= 3) {
        std::uint8_t tag;
        if (buffer.read_u8(tag) != CodecError::none ||
            tag > static_cast<std::uint8_t>(SpawnReason::villager_trade)) return false;
        orb.reason = static_cast<SpawnReason>(tag);
    }
    return orb.dimension >= 0 && orb.dimension <= 2 && orb.value > 0 && orb.count > 0 &&
           orb.age >= 0 && orb.age < kLifetime && valid_position(orb.x, orb.y, orb.z) &&
           std::abs(orb.vx) <= 4 && std::abs(orb.vy) <= 4 && std::abs(orb.vz) <= 4;
}

int restore(const std::filesystem::path& path) {
    if (!std::filesystem::exists(path)) return 0;
    const auto size = std::filesystem::file_size(path);
    if (size < kHeaderBytes ||
        size > kHeaderBytes + kRecordBytes * kCapacity + kChecksumBytes) return -1;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    std::ifstream input(path, std::ios::binary);
    if (!input.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(size)) ||
        std::memcmp(bytes.data(), kMagic, sizeof(kMagic) - 1) != 0) return -1;
    const auto version = bytes[sizeof(kMagic) - 1];
    if (version < 1 || version > 3) return -1;
    const bool legacy = version == 1;
    const auto row_size = legacy ? kLegacyRecordBytes :
        (version == 2 ? kTriggerRecordBytes : kRecordBytes);
    net::Reader buffer(bytes);
    std::int32_t count;
    if (!buffer.advance(sizeof(kMagic)) || buffer.read_i32(count) != net::CodecError::none ||
        count < 0 || static_cast<std::size_t>(count) > kCapacity ||
        buffer.remaining() != static_cast<std::size_t>(count) * row_size +
                                  (legacy ? 0 : kChecksumBytes)) return -1;
    if (!legacy) {
        const auto payload = bytes.size() - kChecksumBytes;
        net::Reader trailer(bytes.data() + payload, kChecksumBytes);
        std::int32_t expected;
        if (trailer.read_i32(expected) != net::CodecError::none ||
            mz_crc32(MZ_CRC32_INIT, bytes.data(), payload) != std::bit_cast<std::uint32_t>(expected)) return -1;
    }
    std::vector<Orb> restored(static_cast<std::size_t>(count));
    for (auto& orb : restored) {
        if (!read_orb(buffer, orb, version)) return -1;
    }
    // Wire IDs are process-local. Only allocate them after validating the entire file.
    mc_itemdrop_ensure_init();
    for (auto& orb : restored) orb.id = new_id();
    rows.swap(restored);
    dirty = version < 3;
    return count;
}

int persist(const std::filesystem::path& path) {
    net::WriteBuffer buffer;
    buffer.reserve(kHeaderBytes + rows.size() * kRecordBytes + kChecksumBytes);
    buffer.append(kMagic, sizeof(kMagic));
    buffer.append_i32(static_cast<std::int32_t>(rows.size()));
    for (const auto& orb : rows) {
        buffer.append_i32(orb.dimension);
        buffer.append_i32(orb.value);
        buffer.append_i32(orb.count);
        buffer.append_i32(orb.age);
        buffer.append(orb.source.data(), orb.source.size());
        buffer.append(orb.trigger.data(), orb.trigger.size());
        for (double field : {orb.x, orb.y, orb.z, orb.vx, orb.vy, orb.vz}) {
            buffer.append_i64(std::bit_cast<std::int64_t>(field));
        }
        buffer.append_u8(static_cast<std::uint8_t>(orb.reason));
    }
    const auto crc = static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT, buffer.data(), buffer.size()));
    buffer.append_i32(std::bit_cast<std::int32_t>(crc));
    auto temp = path;
    temp += ".tmp";
    std::ofstream output(temp, std::ios::binary | std::ios::trunc);
    if (!output.write(reinterpret_cast<const char*>(buffer.data()),
                      static_cast<std::streamsize>(buffer.size()))) return -1;
    output.close();
    if (!output) return -1;
    std::filesystem::rename(temp, path);
    dirty = false;
    return static_cast<int>(rows.size());
}
}  // namespace

std::span<Orb> active() noexcept { return rows; }

void plugin_snapshot(int dimension, int wanted, int hint, std::vector<std::int64_t>& out,
                     const QueryBox* box) {
    out.clear();
    if (rows.empty() || dimension < 0 || dimension > 2 || wanted < 0) return;
    const auto* store = mc_store_dimension_store(dimension);
    if (!store && dimension == 0) store = mc_store_current();
    if (!store) return;
    // Keep UUID halves in wire order, independent of the host's byte order.
    const auto half = [](const std::uint8_t* bytes) {
        std::uint64_t value = 0;
        for (int i = 0; i < 8; ++i) value = (value << 8) | bytes[i];
        return std::bit_cast<std::int64_t>(value);
    };
    const auto pair = [](std::uint32_t hi, std::uint32_t lo) {
        return std::bit_cast<std::int64_t>((static_cast<std::uint64_t>(hi) << 32) | lo);
    };
    int last_x = 30000001, last_z = 30000001;
    bool loaded = false;
    const auto append = [&](std::size_t index) {
        const Orb& orb = rows[index];
        if (orb.dimension != dimension || orb.value <= 0 || orb.count <= 0 || orb.age >= kLifetime ||
                (box && !box->includes(orb))) return;
        const int cx = static_cast<int>(std::floor(orb.x)) >> 4;
        const int cz = static_cast<int>(std::floor(orb.z)) >> 4;
        if (cx != last_x || cz != last_z) {
            loaded = mc_store_chunk_is_loaded(store, cx, cz) != 0;
            last_x = cx;
            last_z = cz;
        }
        if (!loaded) return;
        if (out.empty()) {
            const auto initial = box ? std::min<std::size_t>(64, rows.size()) : rows.size();
            out.reserve(13 * (wanted ? 1 : initial));
        }
        const auto flags = static_cast<std::uint32_t>(orb.reason) | (orb.grounded ? 0x100u : 0u);
        out.push_back(pair(orb.id, flags));
        out.push_back(pair(orb.count, orb.value));
        out.push_back(pair(orb.age, static_cast<std::uint32_t>(index)));
        out.push_back(half(orb.source.data()));
        out.push_back(half(orb.source.data() + 8));
        out.push_back(half(orb.trigger.data()));
        out.push_back(half(orb.trigger.data() + 8));
        out.push_back(std::bit_cast<std::int64_t>(orb.x));
        out.push_back(std::bit_cast<std::int64_t>(orb.y));
        out.push_back(std::bit_cast<std::int64_t>(orb.z));
        out.push_back(std::bit_cast<std::int64_t>(orb.vx));
        out.push_back(std::bit_cast<std::int64_t>(orb.vy));
        out.push_back(std::bit_cast<std::int64_t>(orb.vz));
    };
    // A pickup can compact all later indices. Never use a stale hint as identity.
    if (wanted && hint >= 0 && static_cast<std::size_t>(hint) < rows.size() && rows[hint].id == wanted) {
        append(static_cast<std::size_t>(hint));
        return;
    }
    for (std::size_t i = 0; i < rows.size(); ++i) {
        if (wanted && rows[i].id != wanted) continue;
        append(i);
        if (wanted) return;
    }
}

static bool award_locked(int amount, int dimension, const std::uint8_t source[16],
                         double x, double y, double z, const std::uint8_t* trigger,
                         SpawnReason reason, const std::array<double, 3>* direction = nullptr,
                         bool dragon = false) {
    const auto limit = row_limit();
    if (amount <= 0 || !source || dimension < 0 || dimension > 2 || !valid_position(x, y, z) ||
        rows.size() >= limit) return false;
    mc_itemdrop_ensure_init();
    while (amount > 0) {
        Orb orb;
        orb.id = new_id();
        orb.dimension = dimension;
        orb.reason = reason;
        // Preserve all awarded XP even with only one free row.
        orb.value = rows.size() + 1 == limit ? amount : split_value(amount);
        amount -= orb.value;
        std::memcpy(orb.source.data(), source, orb.source.size());
        if (trigger) std::memcpy(orb.trigger.data(), trigger, orb.trigger.size());
        orb.x = x; orb.y = y; orb.z = z;
        const auto seed = static_cast<std::uint32_t>(orb.id) * 2654435761u;
        orb.vx = (static_cast<int>(seed & 255u) - 128) * (0.18 / 128);
        orb.vy = static_cast<int>((seed >> 8u) & 255u) * (0.36 / 256);
        orb.vz = (static_cast<int>((seed >> 16u) & 255u) - 128) * (0.18 / 128);
        if (dragon && std::abs(x-.5) <= 1. && std::abs(z-.5) <= 1.) {
            // A nearly vertical toss can strand the entire large denomination
            // on top of the egg. Preserve random spread, with an outward floor.
            if ((x-.5)*orb.vx+(z-.5)*orb.vz < 0) {
                orb.vx = -orb.vx;
                orb.vz = -orb.vz;
            }
            const double speed = std::hypot(orb.vx,orb.vz);
            if (speed < 1.e-9) orb.vx = .1;
            else if (speed < .1) {
                orb.vx *= .1/speed;
                orb.vz *= .1/speed;
            }
        }
        if (direction) {
            // Keep new bottle rewards on the free side of the impact plane.
            const auto& d = *direction;
            if (d[0] * orb.vx + d[1] * orb.vy + d[2] * orb.vz < 0) {
                orb.vx = -orb.vx;
                orb.vy = -orb.vy;
                orb.vz = -orb.vz;
            }
        }
        rows.push_back(orb);
        dirty = true;
    }
    return true;
}

bool can_award() {
    std::lock_guard guard(admission);
    return rows.size() < row_limit();
}

bool award(int amount, int dimension, const std::uint8_t source[16], double x, double y, double z,
           const std::uint8_t* trigger) {
    std::lock_guard guard(admission);
    return award_locked(amount, dimension, source, x, y, z, trigger, SpawnReason::player_death);
}

RewardTicket::~RewardTicket() {
    if (!held_) return;
    std::lock_guard guard(admission);
    --reserved;
}

bool RewardTicket::reserve(int dimension, const std::uint8_t actor[16], double x, double y, double z) {
    if (held_ || !actor || dimension < 0 || dimension > 2 || !valid_position(x, y, z)) return false;
    std::lock_guard guard(admission);
    if (rows.size() >= row_limit()) return false;
    ++reserved;
    held_ = true;
    dimension_ = dimension;
    x_ = x; y_ = y; z_ = z;
    std::memcpy(actor_.data(), actor, actor_.size());
    return true;
}

void RewardTicket::commit(int amount, SpawnReason reason) {
    if (!held_ || amount <= 0) return;
    std::lock_guard guard(admission);
    --reserved;
    pending[queued++] = {amount, dimension_, x_, y_, z_, actor_, reason};
    held_ = false;
}

bool RewardTicket::commit_mob(int amount, const std::uint8_t source[16], SpawnReason reason) {
    if (!held_ || amount <= 0 || !source) return false;
    std::lock_guard guard(admission);
    --reserved;
    held_ = false;
    return award_locked(amount, dimension_, source, x_, y_, z_, actor_.data(), reason);
}

bool RewardTicket::commit_dragon(int amount, const std::uint8_t source[16]) {
    if (!held_ || dimension_ != 2 || amount <= 0 || !source) return false;
    std::lock_guard guard(admission);
    --reserved;
    held_ = false;
    return award_locked(amount, dimension_, source, x_, y_, z_, actor_.data(),
                        SpawnReason::entity_death, nullptr, true);
}

bool RewardTicket::commit_bottle(int amount, const std::uint8_t source[16], double x, double y, double z,
                                 const std::array<double, 3>& direction) {
    if (!held_ || amount <= 0 || !source) return false;
    const auto length = std::hypot(direction[0], direction[1], direction[2]);
    if (!std::isfinite(length)) return false;
    // The orb's width and height in the pinned registry are 0.5 blocks.
    if (length > 1e-9) {
        const double scale = .25 / length;
        x += direction[0] * scale;
        y += direction[1] * scale;
        z += direction[2] * scale;
    }
    if (!valid_position(x, y, z)) return false;
    std::lock_guard guard(admission);
    --reserved;
    held_ = false;
    return award_locked(amount, dimension_, source, x, y, z, actor_.data(), SpawnReason::exp_bottle, &direction);
}

void drain_rewards() {
    std::lock_guard guard(admission);
    const auto end = queued;
    for (std::size_t i = 0; i < end; ++i) {
        const auto& reward = pending[i];
        --queued;  // Release exactly this ticket. Later tickets retain one row each.
        constexpr std::array<std::uint8_t, 16> no_entity{};
        const bool block = reward.reason == SpawnReason::furnace || reward.reason == SpawnReason::block_break;
        const auto* source = block ? no_entity.data() : reward.actor.data();
        (void)award_locked(reward.amount, reward.dimension, source,
                           reward.x, reward.y, reward.z, reward.actor.data(), reward.reason);
    }
}

bool advance(Orb& orb, double dx, double dy, double dz) {
    using mcchajian::bridge::hot::itemdrop_solid_at;
    const auto* store = mc_store_dimension_store(orb.dimension);
    if (store == nullptr && orb.dimension == 0) store = mc_store_current();
    if (store == nullptr && orb.dimension != 0) return false;
    const auto block = [](double pos) { return static_cast<int>(std::floor(pos)); };
    if (store != nullptr && !mc_store_chunk_is_loaded(store, block(orb.x) >> 4, block(orb.z) >> 4)) {
        return false;
    }
    dirty = true;
    if (++orb.age >= kLifetime || orb.y < -128) {
        orb.count = 0;
        return false;
    }
    // A later block edit (or an old save made during a fountain rebuild)
    // can enclose the reward. Step out through an adjacent free face without
    // teleporting through walls, loading chunks, or changing the XP ledger.
    if ((!orb.grounded || orb.age % 10 == 0) &&
        itemdrop_solid_at(store,block(orb.x),block(orb.y),block(orb.z))) {
        constexpr int faces[][3] = {{1,0,0},{-1,0,0},{0,0,1},{0,0,-1},{0,1,0}};
        const int bx=block(orb.x), by=block(orb.y), bz=block(orb.z);
        double best = 4.;
        int chosen = -1;
        for (int i=0; i<5; ++i) {
            const int x=bx+faces[i][0], y=by+faces[i][1], z=bz+faces[i][2];
            if (!mc_store_chunk_is_loaded(store,x>>4,z>>4) || itemdrop_solid_at(store,x,y,z)) continue;
            const double ax=x+.5-orb.x, ay=y+.25-orb.y, az=z+.5-orb.z;
            const auto distance = ax*ax+ay*ay+az*az;
            if (distance < best) { chosen=i; best=distance; }
        }
        if (chosen>=0) {
            const auto& face = faces[chosen];
            orb.x=bx+face[0]+.5; orb.y=by+face[1]+.25; orb.z=bz+face[2]+.5;
            orb.vx=.1*face[0]; orb.vy=.06; orb.vz=.1*face[2];
            orb.grounded=false;
            dx=dy=dz=0; // The old attraction vector originated in a different cell.
        }
    }
    const double squared = dx * dx + dy * dy + dz * dz;
    const bool attracted = squared > 1.e-10 && squared < 64;
    if (orb.grounded && !attracted && orb.vx == 0 && orb.vy == 0 && orb.vz == 0 &&
        (orb.age % 10 != 0 || itemdrop_solid_at(store, block(orb.x), block(orb.y - 0.01), block(orb.z)))) {
        orb.changed = false;
        return true;
    }
    orb.vy -= 0.03;
    if (attracted) {
        const double distance = std::sqrt(squared);
        const double weight = 1 - distance / 8;
        const double force = weight * weight * 0.1 / distance;
        orb.vx += dx * force; orb.vy += dy * force; orb.vz += dz * force;
    }
    const auto solid = [store, block](double x, double y, double z) {
        return itemdrop_solid_at(store, block(x), block(y), block(z));
    };
    if (solid(orb.x + orb.vx, orb.y, orb.z)) orb.vx = 0;
    if (solid(orb.x, orb.y, orb.z + orb.vz)) orb.vz = 0;
    orb.x += orb.vx;
    orb.z += orb.vz;
    orb.grounded = orb.vy < 0 && solid(orb.x, orb.y + orb.vy, orb.z);
    if (orb.grounded) {
        orb.y = std::floor(orb.y + orb.vy) + 1;
        orb.vy = orb.vy < -0.07 ? -orb.vy * 0.8 : 0;
    } else if (orb.vy > 0 && solid(orb.x, orb.y + orb.vy, orb.z)) {
        orb.vy = 0;
    } else {
        orb.y += orb.vy;
    }
    const double drag = orb.grounded ? 0.588 : 0.98;
    orb.vx *= drag; orb.vz *= drag; orb.vy *= 0.98;
    if (std::abs(orb.vx) < 0.0001) orb.vx = 0;
    if (std::abs(orb.vz) < 0.0001) orb.vz = 0;
    if (!valid_position(orb.x, orb.y, orb.z)) orb.count = 0;
    orb.changed = true;
    return orb.count > 0;
}

void compact() {
    std::lock_guard guard(admission);
    if (std::erase_if(rows, [](const Orb& orb) { return orb.count <= 0 || orb.value <= 0; })) dirty = true;
}
}  // namespace mc::experience

extern "C" int mc_experience_load(const char* world_dir) {
    using namespace mc::experience;
    rows.clear();
    queued = reserved = 0;
    dirty = false;
    save_enabled = false;
    if (world_dir == nullptr || *world_dir == 0) return -1;
    try {
        const int result = restore(std::filesystem::path(world_dir) / kFile);
        rows.reserve(kCapacity);
        save_enabled = result >= 0;
        return result;
    } catch (const std::exception&) {
        return -1;
    }
}

extern "C" int mc_experience_save(const char* world_dir) {
    using namespace mc::experience;
    // The listener has joined all connections. Include last-tick commits.
    drain_rewards();
    if (!dirty) return 0;
    if (!save_enabled || world_dir == nullptr || *world_dir == 0) return -1;
    try {
        return persist(std::filesystem::path(world_dir) / kFile);
    } catch (const std::exception&) {
        return -1;
    }
}
