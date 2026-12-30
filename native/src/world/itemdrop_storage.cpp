#include "itemdrop_storage.h"

#include <array>
#include <atomic>
#include <bit>
#include <cmath>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <limits>
#include <vector>

#include "miniz.h"
#include "../bridge/itemdrop.h"
#include "../net/buffer.h"

namespace mc::drops {
namespace {
using namespace mcchajian::bridge::hot;
using net::CodecError;

constexpr auto kFile = "item-drops.dat";
constexpr std::uint8_t kMagic[] = {'A', 'S', 'T', 'D', 'R', 'O', 'P', 2};
// The file-only bit adds 16 UUID bytes before the component patch. V1 files
// have no pickup targets. Their flags and component payload remain valid.
constexpr std::uint32_t kHasOwner = 0x80000000U;
constexpr std::int32_t kProtocol = 774;
constexpr std::size_t kHeader = sizeof(kMagic) + 3 * 4;
constexpr std::size_t kFixed = 8 * 4 + 8 * 8;
constexpr std::uint32_t kFlags = MC_ITEMDROP_FLAG_ON_GROUND | MC_ITEMDROP_FLAG_UNLIMITED_LIFETIME |
    MC_ITEMDROP_FLAG_NO_PLAYER_PICKUP | MC_ITEMDROP_FLAG_NO_MOB_PICKUP | MC_ITEMDROP_FLAG_NO_AGE;
bool may_save = false;
bool had_drops = false;

struct SavedDrop {
    int dimension = 0;
    double x = 0, y = 0, z = 0, health = 0;
    mc_itemdrop_extra extra{};
    ItemDropOwner owner{};
    const std::uint8_t* patch = nullptr;
};

bool valid(const SavedDrop& drop) {
    const auto& e = drop.extra;
    return drop.dimension >= 0 && drop.dimension <= 2 &&
        std::abs(drop.x) <= 30000000 && std::abs(drop.z) <= 30000000 && std::abs(drop.y) <= 2048 &&
        drop.health > 0 && std::isfinite(drop.health) &&
        e.item_id >= 1 && e.item_id <= 1504 && e.count >= 1 &&
        // A wider stack requires a validated max_stack_size component. Keep
        // legacy rows intact and reject unbounded counts even with a valid CRC.
        e.count <= 99 && (e.count <= 64 || e.nbt_len != 0) &&
        (e.flags & ~kFlags) == 0 &&
        (e.age_ticks < MC_ITEMDROP_TIMEOUT_TICKS ||
         (e.flags & (MC_ITEMDROP_FLAG_UNLIMITED_LIFETIME | MC_ITEMDROP_FLAG_NO_AGE))) &&
        e.pickup_delay <= 0x7fffffffu && e.fire_ticks <= 0x7fffffffu &&
        std::abs(e.vx) <= 1024 && std::abs(e.vy) <= 1024 && std::abs(e.vz) <= 1024 &&
        std::isfinite(e.fall_distance) && e.fall_distance >= 0 &&
        e.nbt_len <= MC_ITEMDROP_NBT_STRIDE && (!e.nbt_len || drop.patch != nullptr);
}

bool read_row(net::Reader& in, SavedDrop& drop, bool legacy) {
    auto& e = drop.extra;
    std::int32_t delay, age, flags, fire, bytes;
    if (in.read_i32(drop.dimension) != CodecError::none ||
        in.read_i32(e.item_id) != CodecError::none || in.read_i32(e.count) != CodecError::none ||
        in.read_i32(delay) != CodecError::none || in.read_i32(age) != CodecError::none ||
        in.read_i32(flags) != CodecError::none || in.read_i32(fire) != CodecError::none ||
        in.read_i32(bytes) != CodecError::none || bytes < 0 ||
        static_cast<std::uint32_t>(bytes) > MC_ITEMDROP_NBT_STRIDE) return false;
    e.pickup_delay = static_cast<std::uint32_t>(delay);
    e.age_ticks = std::bit_cast<std::uint32_t>(age);
    e.flags = static_cast<std::uint32_t>(flags);
    e.fire_ticks = static_cast<std::uint32_t>(fire);
    e.nbt_len = static_cast<std::uint32_t>(bytes);
    for (auto* field : {&drop.x, &drop.y, &drop.z, &drop.health, &e.vx, &e.vy, &e.vz, &e.fall_distance}) {
        std::int64_t bits;
        if (in.read_i64(bits) != CodecError::none) return false;
        *field = std::bit_cast<double>(bits);
    }
    if (!legacy && (e.flags & kHasOwner)) {
        const std::uint8_t* uuid = nullptr;
        if (in.read_bytes(drop.owner.uuid.size(), uuid) != CodecError::none) return false;
        drop.owner.assigned = true;
        std::memcpy(drop.owner.uuid.data(), uuid, drop.owner.uuid.size());
        e.flags &= ~kHasOwner;
    }
    if (e.nbt_len && in.read_bytes(e.nbt_len, drop.patch) != CodecError::none) return false;
    return valid(drop) && (!e.nbt_len || valid_patch(drop.patch, e.nbt_len, e.count));
}

bool write_row(net::WriteBuffer& out, int slot) {
    const auto& b = g_itemdrop_block;
    const auto& c = b.core[slot];
    const auto& e = b.extra[slot];
    const auto dim = itemdrop_dimension(slot, c.id);
    // Do not replace a readable world file with an undecodable component patch.
    const auto owner = itemdrop_owner(slot, c.id);
    if (!valid({dim, c.x, c.y, c.z, c.health, e, owner, b.nbt[slot]}) ||
        (e.nbt_len && !valid_patch(b.nbt[slot], e.nbt_len, e.count))) return false;
    out.append_i32(dim);
    out.append_i32(e.item_id);
    out.append_i32(e.count);
    out.append_i32(static_cast<std::int32_t>(e.pickup_delay));
    out.append_i32(std::bit_cast<std::int32_t>(e.age_ticks));
    out.append_i32(std::bit_cast<std::int32_t>(e.flags | (owner.assigned ? kHasOwner : 0u)));
    out.append_i32(static_cast<std::int32_t>(e.fire_ticks));
    out.append_i32(static_cast<std::int32_t>(e.nbt_len));
    for (const double value : {c.x, c.y, c.z, c.health, e.vx, e.vy, e.vz, e.fall_distance}) {
        out.append_i64(std::bit_cast<std::int64_t>(value));
    }
    if (owner.assigned) out.append(owner.uuid.data(), owner.uuid.size());
    if (e.nbt_len) out.append(b.nbt[slot], e.nbt_len);
    return true;
}

bool publish(const std::vector<SavedDrop>& drops) {
    // All validation and allocation precedes publication. A plugin may have
    // spawned drops during enable, so reserve the whole batch before writing.
    std::array<int, kItemDropCapacity> claimed;
    std::size_t n = 0;
    while (n < drops.size()) {
        const int slot = itemdrop_claim_slot();
        if (slot < 0) {
            while (n) itemdrop_release_slot(claimed[--n]);
            return false;
        }
        claimed[n++] = slot;
    }
    auto& b = g_itemdrop_block;
    for (std::size_t i = 0; i < drops.size(); ++i) {
        const auto& drop = drops[i];
        const int slot = claimed[i];
        auto& c = b.core[slot];
        c.type = static_cast<std::uint32_t>(mc_entity_type_item);
        c.x = drop.x; c.y = drop.y; c.z = drop.z; c.health = drop.health;
        c.dead = 0; c.reserved = 0;
        b.extra[slot] = drop.extra;
        // Entity IDs and thrower IDs are session-local. Never attach a saved
        // item to a new player merely because their wire identifier matches.
        b.extra[slot].thrower_entity_id = 0;
        if (drop.extra.nbt_len) std::memcpy(b.nbt[slot], drop.patch, drop.extra.nbt_len);
        else b.nbt[slot][0] = 0;
        const std::uint32_t id = itemdrop_alloc_entity_id();
        itemdrop_tag_dimension(slot, id, drop.dimension);
        if (drop.owner.assigned) itemdrop_record_owner(slot, id, drop.owner);
        std::atomic_ref<std::uint32_t>(c.id).store(id, std::memory_order_release);
    }
    std::atomic_ref<std::uint64_t>(b.header.spawned_total).fetch_add(drops.size(), std::memory_order_relaxed);
    return true;
}

int restore(const std::filesystem::path& path) {
    if (!std::filesystem::exists(path)) return 0;
    const auto size = std::filesystem::file_size(path);
    if (size < kHeader || size > kHeader + kItemDropCapacity * (kFixed + 16 + MC_ITEMDROP_NBT_STRIDE)) return -1;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    std::ifstream file(path, std::ios::binary);
    if (!file.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(size)) ||
        std::memcmp(bytes.data(), kMagic, sizeof(kMagic) - 1) != 0) return -1;
    const auto version = bytes[sizeof(kMagic) - 1];
    if (version != 1 && version != 2) return -1;
    net::Reader in(bytes);
    std::int32_t protocol, count, crc;
    if (!in.advance(sizeof(kMagic)) || in.read_i32(protocol) != CodecError::none || protocol != kProtocol ||
        in.read_i32(count) != CodecError::none || count < 0 ||
        static_cast<std::uint32_t>(count) > kItemDropCapacity ||
        in.read_i32(crc) != CodecError::none || in.remaining() < kFixed * count ||
        mz_crc32(MZ_CRC32_INIT, in.current(), in.remaining()) != std::bit_cast<std::uint32_t>(crc)) return -1;
    std::vector<SavedDrop> drops(static_cast<std::size_t>(count));
    for (auto& drop : drops) if (!read_row(in, drop, version == 1)) return -1;
    if (in.remaining() || !publish(drops)) return -1;
    return count;
}

int persist(const std::filesystem::path& path) {
    net::WriteBuffer body;
    std::int32_t count = 0;
    for (int slot = 0; slot < static_cast<int>(kItemDropCapacity); ++slot) {
        if (!itemdrop_live_core(slot)) continue;
        if (!write_row(body, slot)) return -1;
        ++count;
    }
    if (!count && !had_drops) return 0;
    net::WriteBuffer header;
    header.append(kMagic, sizeof(kMagic));
    header.append_i32(kProtocol);
    header.append_i32(count);
    const auto crc = static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT, body.data(), body.size()));
    header.append_i32(std::bit_cast<std::int32_t>(crc));
    auto temp = path;
    temp += ".tmp";
    std::ofstream file(temp, std::ios::binary | std::ios::trunc);
    if (!file.write(reinterpret_cast<const char*>(header.data()), static_cast<std::streamsize>(header.size()))) return -1;
    if (body.size() && !file.write(reinterpret_cast<const char*>(body.data()), static_cast<std::streamsize>(body.size()))) return -1;
    file.close();
    if (!file) return -1;
    std::filesystem::rename(temp, path);
    had_drops = count > 0;
    return count;
}
} // namespace
} // namespace mc::drops

extern "C" int mc_itemdrop_storage_load(const char* world_dir) {
    using namespace mc::drops;
    may_save = had_drops = false;
    if (!world_dir || !*world_dir) return -1;
    try {
        mc_itemdrop_ensure_init();
        const int count = restore(std::filesystem::path(world_dir) / kFile);
        may_save = count >= 0;
        had_drops = count > 0;
        return count;
    } catch (const std::exception&) {
        return -1;
    }
}

extern "C" int mc_itemdrop_storage_save(const char* world_dir) {
    using namespace mc::drops;
    if (!may_save || !world_dir || !*world_dir) return -1;
    try {
        return persist(std::filesystem::path(world_dir) / kFile);
    } catch (const std::exception&) {
        return -1;
    }
}
