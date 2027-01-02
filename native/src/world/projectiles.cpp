#include "projectiles.h"
#include "mob_identity.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <limits>
#include <set>

#include "../bridge/itemdrop.h"
#include "../net/buffer.h"
#include "collision_ray.h"
#include "miniz.h"

namespace mc::projectiles {
namespace {
std::vector<Arrow> rows;
std::vector<int> pending;

// The tick owns this dense pool. A live row never changes ID or UUID, and
// compaction preserves row order. Links are one-based offsets, not pointers
// into vector storage. Nested plugin launches may commit out of ticket order.
using Handle = std::uint16_t;
static_assert(kCapacity <= UINT16_MAX && std::has_single_bit(kCapacity));
struct RowIndex {
    std::array<Handle,kCapacity> heads{}, links{};

    static std::size_t bucket(std::uint64_t key) noexcept {
        key ^= key >> 32;
        return static_cast<std::size_t>((key * 0x9e3779b97f4a7c15ull) >> (64 - std::countr_zero(kCapacity)));
    }
    void insert(std::uint64_t key, std::size_t row) noexcept {
        auto& first = heads[bucket(key)];
        links[row] = first;
        first = static_cast<Handle>(row + 1);
    }
    template<class Matches>
    Arrow* find(std::uint64_t key, Matches matches) const noexcept {
        for (Handle id = heads[bucket(key)]; id; id = links[id - 1]) {
            auto& row = rows[id - 1];
            if (matches(row)) return &row;
        }
        return nullptr;
    }
};
RowIndex by_wire, by_uuid;

std::uint64_t uuid_key(const Uuid& id) noexcept {
    const auto halves = std::bit_cast<std::array<std::uint64_t,2>>(id);
    return halves[0] ^ std::rotl(halves[1], 17);
}
Arrow* lookup_uuid(const Uuid& id) noexcept {
    return by_uuid.find(uuid_key(id), [&](const Arrow& a) { return a.uuid == id; });
}
void index_row(std::size_t row) noexcept {
    by_wire.insert(rows[row].id, row);
    by_uuid.insert(uuid_key(rows[row].uuid), row);
}
void rebuild_indexes() noexcept {
    by_wire.heads.fill(0);
    by_uuid.heads.fill(0);
    for (std::size_t row = 0; row < rows.size(); ++row) index_row(row);
}

bool dirty = false, save_enabled = false;
constexpr auto kFile = "projectiles.dat";
constexpr std::uint8_t kMagic[] = {'A','S','T','A','R','R',0,1};
constexpr auto kRecordSize = (kWords - 1) * sizeof(std::int64_t); // no process-local ID

std::int64_t uuid_word(const Uuid& id, int start) noexcept {
    std::uint64_t result = 0;
    for (int i = 0; i < 8; ++i) result = result << 8 | id[start + i];
    return std::bit_cast<std::int64_t>(result);
}

Uuid uuid(std::int64_t first, std::int64_t last) {
    Uuid id{};
    for (int i = 0; i < 8; ++i) {
        id[i] = static_cast<std::uint8_t>(static_cast<std::uint64_t>(first) >> (56 - i * 8));
        id[i+8] = static_cast<std::uint8_t>(static_cast<std::uint64_t>(last) >> (56 - i * 8));
    }
    return id;
}

bool valid_location(double x, double y, double z) {
    return std::abs(x) <= 30000000 && std::abs(z) <= 30000000 && std::abs(y) <= 2048;
}

bool decode(const Words& fields, Arrow& a) {
    if (fields[0] < 0 || fields[0] > INT32_MAX || fields[1] < 0 || fields[1] > 2) return false;
    a.id = static_cast<int>(fields[0]);
    a.dimension = static_cast<int>(fields[1]);
    a.uuid = uuid(fields[2], fields[3]);
    a.shooter = uuid(fields[4], fields[5]);
    if (a.uuid == Uuid{} || a.shooter == a.uuid) return false;
    auto index = 6;
    for (double* field : {&a.x,&a.y,&a.z,&a.vx,&a.vy,&a.vz,&a.damage}) {
        *field = std::bit_cast<double>(fields[index++]);
    }
    const auto packed = static_cast<std::uint64_t>(fields[index++]);
    if ((packed >> 32) > INT32_MAX || static_cast<std::uint32_t>(packed) > INT32_MAX) return false;
    a.flags = static_cast<int>(packed & 0x7fffffff);
    a.glow_ticks = static_cast<int>(packed >> 32);
    if (a.mob_shot()) {
        if (a.throwable()) return false;
        if (!a.spectral()) {
            if (a.glow_ticks>3) return false;
            a.mob_effect=a.glow_ticks;
            a.glow_ticks=0;
        }
    }
    if (a.potion()) {
        a.potion_data = a.glow_ticks;
        a.glow_ticks = 0;
        if (a.potion_id() >= 46) return false;
    }
    if (a.spectral() ? a.throwable() : a.glow_ticks != 0) return false;
    const auto kind = a.flags & kThrowableMask;
    const auto variant = a.flags & (kColdEgg | kWarmEgg);
    if ((kind & (kind - 1)) || (variant && (!a.egg() || variant == (kColdEgg | kWarmEgg)))) return false;
    for (int* field : {&a.punch,&a.age,&a.life,&a.block_x,&a.block_y,&a.block_z,&a.state,&a.shake}) {
        const auto n = fields[index++];
        if (n < INT32_MIN || n > INT32_MAX) return false;
        *field = static_cast<int>(n);
    }
    if (a.potion()) {
        a.potion_kind = a.punch;
        a.punch = 0;
        if (a.potion_kind < kSplash || a.potion_kind > kCloud) return false;
        if (a.area_cloud()) {
            if (a.flags != kPotion || !valid_location(a.x,a.y,a.z) || a.age < 0 || a.age >= kMaxAge ||
                !(a.damage >= 0 && a.damage <= 32) || !(std::abs(a.vx) <= 32) ||
                !(std::abs(a.vy) <= 32) || !(a.vz >= 0 && a.vz <= 16) ||
                a.life < 0 || a.life > kMaxAge || a.block_x < 0 || a.block_x > kMaxAge ||
                a.block_y < 0 || a.block_y > kMaxAge || a.block_z < -kMaxAge ||
                a.block_z > kMaxAge || a.state || a.shake) return false;
            a.cloud = {static_cast<float>(a.damage), static_cast<float>(a.vx),
                       static_cast<float>(a.vy), static_cast<float>(a.vz),
                       a.life,a.block_x,a.block_y,a.block_z};
            a.vx = a.vy = a.vz = a.damage = 0;
            a.life = a.block_x = a.block_y = a.block_z = 0;
        }
    }
    return valid_location(a.x, a.y, a.z) && std::abs(a.vx) <= 16 && std::abs(a.vy) <= 16 &&
        std::abs(a.vz) <= 16 && a.damage >= 0 && a.damage <= 1000000 &&
        !(a.flags & ~kAllFlags) && (a.flags & 3) != 3 && a.punch >= 0 && a.punch <= 255 &&
        (!a.throwable() || (!(a.flags & (kPickup|kCreativePickup|kGround|kCritical|kCrossbow|kPierceMask|kSpentMask)) && !a.life && !a.shake)) &&
        a.age >= 0 && a.age < kMaxAge && a.life >= 0 && a.life < kGroundLifetime &&
        a.shake >= 0 && a.shake <= 255 && a.state >= 0 && (!a.grounded() ||
        (a.state != 0 && std::abs(a.block_x - a.x) <= 2 && std::abs(a.block_y - a.y) <= 2 &&
         std::abs(a.block_z - a.z) <= 2));
}

int new_id() {
    return static_cast<int>(mcchajian::bridge::hot::itemdrop_alloc_entity_id());
}

int restore(const std::filesystem::path& path) {
    if (!std::filesystem::exists(path)) return 0;
    const auto size = std::filesystem::file_size(path);
    if (size < sizeof(kMagic) + 8 || size > sizeof(kMagic) + 8 + kRecordSize * kCapacity) return -1;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    std::ifstream input(path, std::ios::binary);
    if (!input.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(size)) ||
        std::memcmp(bytes.data(), kMagic, sizeof(kMagic))) return -1;
    net::Reader reader(bytes);
    std::int32_t count;
    if (!reader.advance(sizeof(kMagic)) || reader.read_i32(count) != net::CodecError::none ||
        count < 0 || static_cast<std::size_t>(count) > kCapacity ||
        reader.remaining() != kRecordSize * static_cast<std::size_t>(count) + 4) return -1;
    std::vector<Arrow> restored(static_cast<std::size_t>(count));
    std::set<Uuid> seen;
    for (auto& row : restored) {
        Words fields{};
        for (std::size_t i = 1; i < fields.size(); ++i) {
            if (reader.read_i64(fields[i]) != net::CodecError::none) return -1;
        }
        if (!decode(fields,row) || !seen.insert(row.uuid).second) return -1;
    }
    std::int32_t check;
    if (reader.read_i32(check) != net::CodecError::none ||
        mz_crc32(MZ_CRC32_INIT, bytes.data(), bytes.size() - 4) != std::bit_cast<std::uint32_t>(check)) return -1;
    mc_itemdrop_ensure_init();
    for (auto& row : restored) {
        row.id = new_id();
        if (row.id <= 0) return -1;
        // A restored shot retains its hostile nature and payload, never
        // an association with an unrelated mob that reused the wire.
        if (row.mob_shot()) row.shooter={};
        row.fresh = false;
    }
    rows = std::move(restored);
    return count;
}
} // namespace

bool Arrow::struck(int target) const noexcept {
    return !pierced.empty() && std::find(pierced.begin(), pierced.end(), target) != pierced.end();
}

bool Arrow::ignoring(int target, double t) noexcept {
    if (rejected.empty() || t>0.) return false;
    for (auto& entry:rejected) if (entry.target==target && age-entry.tick<=1) {
        entry.tick=age;
        return true;
    }
    return false;
}

void Arrow::reject(int target) {
    std::erase_if(rejected,[&](const Rejected& e) { return e.target==target || age-e.tick>1; });
    rejected.push_back({target,age});
}

bool Arrow::penetrate(int target) {
    if (penetrated() >= pierce_level() || struck(target)) return false;
    pierced.push_back(target);
    flags += 1 << kSpentShift;
    return true;
}

Words Arrow::encode() const noexcept {
    const int payload = potion() ? potion_data : mob_effect ? mob_effect : glow_ticks;
    Words fields{id, dimension, uuid_word(uuid,0), uuid_word(uuid,8), uuid_word(shooter,0), uuid_word(shooter,8),
        std::bit_cast<std::int64_t>(x), std::bit_cast<std::int64_t>(y), std::bit_cast<std::int64_t>(z),
        std::bit_cast<std::int64_t>(vx), std::bit_cast<std::int64_t>(vy), std::bit_cast<std::int64_t>(vz),
        std::bit_cast<std::int64_t>(damage), (std::int64_t{payload} << 32) | flags,
        potion() ? potion_kind : punch, age, life, block_x, block_y, block_z, state, shake};
    if (area_cloud()) {
        const auto bytes = [](double n) { return std::bit_cast<std::int64_t>(n); };
        fields[9] = bytes(cloud.radius_step);
        fields[10] = bytes(cloud.radius_on_use);
        fields[11] = bytes(cloud.duration_scale);
        fields[12] = bytes(cloud.radius);
        fields[16] = cloud.duration;
        fields[17] = cloud.wait_time;
        fields[18] = cloud.reapplication_delay;
        fields[19] = cloud.duration_on_use;
    }
    return fields;
}

int load(const char* world_dir) {
    rows.clear();
    rebuild_indexes();
    pending.clear();
    dirty = save_enabled = false;
    try {
        if (!world_dir || !*world_dir) return -1;
        const int count = restore(std::filesystem::path(world_dir) / kFile);
        rows.reserve(kCapacity);
        if (!rows.empty()) rebuild_indexes();
        save_enabled = count >= 0;
        return count;
    } catch (const std::exception&) {
        rows.clear();
        return -1;
    }
}

int save(const char* world_dir) {
    if (!dirty) return 0;
    if (!save_enabled || !world_dir || !*world_dir) return -1;
    try {
        const auto path = std::filesystem::path(world_dir) / kFile;
        net::WriteBuffer out;
        out.reserve(sizeof(kMagic) + 8 + kRecordSize * rows.size());
        out.append(kMagic, sizeof(kMagic));
        const int count = static_cast<int>(std::count_if(rows.begin(), rows.end(),
            [](const Arrow& a){ return !a.removed; }));
        out.append_i32(count);
        for (const auto& a : rows) {
            if (a.removed) continue;
            const auto words = a.encode();
            for (std::size_t i = 1; i < words.size(); ++i) out.append_i64(words[i]);
        }
        const auto crc = static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT, out.data(), out.size()));
        out.append_i32(std::bit_cast<std::int32_t>(crc));
        auto temp = path;
        temp += ".tmp";
        std::ofstream output(temp, std::ios::trunc | std::ios::binary);
        if (!output.write(reinterpret_cast<const char*>(out.data()),
                          static_cast<std::streamsize>(out.size()))) return -1;
        output.close();
        if (!output) return -1;
        std::filesystem::rename(temp, path);
        dirty = false;
        return count;
    } catch (const std::exception&) { return -1; }
}

int reserve() {
    if (rows.size() + pending.size() >= kCapacity) return 0;
    if (rows.capacity() < kCapacity) rows.reserve(kCapacity);
    mc_itemdrop_ensure_init();
    const int id = new_id();
    if (id > 0) pending.push_back(id);
    return id;
}

bool finish(int id, const Words* proposed, int archer) {
    const auto it = std::find(pending.begin(), pending.end(), id);
    if (it == pending.end()) return false;
    pending.erase(it);
    if (!proposed) return true;
    Arrow a;
    if (!decode(*proposed,a) || a.id != id || a.grounded() || a.age || a.life || a.penetrated() ||
        lookup_uuid(a.uuid) || a.mob_shot() != (archer>0)) return false;
    if (a.mob_shot()) {
        if (mc::mobs::wire_from_uuid(a.shooter.data())!=static_cast<std::uint32_t>(archer)) return false;
        a.mob_owner=archer;
    }
    rows.push_back(std::move(a));
    index_row(rows.size() - 1);
    dirty = true;
    return true;
}

std::span<Arrow> active() noexcept { return rows; }

Arrow* by_id(int id) noexcept {
    if (id <= 0 || rows.empty()) return nullptr;
    auto* shot = by_wire.find(id, [id](const Arrow& a) { return a.id == id; });
    return shot && !shot->removed ? shot : nullptr;
}

bool update(int id, const Words* fields) {
    auto* original = by_id(id);
    if (!original) return false;
    if (fields) {
        Arrow a;
        if (!decode(*fields,a) || a.id != id || a.uuid != original->uuid ||
            a.type() != original->type() || ((a.flags ^ original->flags) & (kColdEgg | kWarmEgg | kMobShot)) ||
            (a.mob_shot() && (a.shooter!=original->shooter || a.mob_effect!=original->mob_effect)) ||
            a.dimension != original->dimension || a.age != original->age) return false;
        a.mob_owner=original->mob_owner;
        a.fresh = original->fresh;
        a.flags = (a.flags & ~kSpentMask) | (original->flags & kSpentMask);
        a.pierced = std::move(original->pierced);
        a.rejected = std::move(original->rejected);
        a.clear_pierce = original->clear_pierce || (original->pierce_level() != 0 && !a.pierce_level());
        *original = std::move(a);
    } else {
        original->removed = true;
    }
    dirty = true;
    return true;
}

bool QueryBox::includes(const Arrow& a) const noexcept {
    if (anchors) return x0 <= a.x && a.x < x1 && z0 <= a.z && a.z < z1;
    const double radius = a.area_cloud() ? a.cloud.radius : a.throwable() ? .125 : .25;
    const double height = a.area_cloud() ? .5 : radius * 2;
    return a.x + radius > x0 && a.x - radius < x1 &&
           a.y + height > y0 && a.y < y1 &&
           a.z + radius > z0 && a.z - radius < z1;
}

void snapshot(int dimension, int id, std::vector<std::int64_t>& out, const QueryBox* bounds) {
    out.clear();
    if (rows.empty() || dimension < -1 || dimension > 2 || id < 0) return;
    std::span<const Arrow> selected = rows;
    if (id) {
        const auto* shot = by_id(id);
        if (!shot) return;
        selected = {shot,1};
    }
    // Narrow by query before touching a chunk or encoding the 22-word row.
    // A snapshot cannot run plugins, so consecutive anchors in the same
    // chunk share one loaded check even for a dense crossbow volley.
    const mc_chunk_store* store = nullptr;
    int previous = -1, last_x = INT32_MIN, last_z = INT32_MIN;
    bool loaded = false;
    for (const auto& a : selected) {
        if (a.removed || (dimension >= 0 && a.dimension != dimension) ||
                (bounds && !bounds->includes(a))) continue;
        if (a.dimension != previous) {
            store = mc_store_dimension_store(a.dimension);
            if (!store && a.dimension == 0) store = mc_store_current();
            previous = a.dimension;
            last_x = INT32_MIN;
        }
        if (!store) continue;
        const int cx = static_cast<int>(std::floor(a.x)) >> 4;
        const int cz = static_cast<int>(std::floor(a.z)) >> 4;
        if (cx != last_x || cz != last_z) {
            loaded = mc_store_chunk_is_loaded(store,cx,cz) != 0;
            last_x = cx;
            last_z = cz;
        }
        if (!loaded) continue;
        if (out.empty()) out.reserve(kWords * (bounds ? (std::min)(selected.size(),std::size_t{64}) : selected.size()));
        const auto words = a.encode();
        out.insert(out.end(), words.begin(), words.end());
    }
}

void snapshot_uuid(int dimension, std::int64_t high, std::int64_t low, std::vector<std::int64_t>& out) {
    auto* shot = lookup_uuid(uuid(high, low));
    if (shot && !shot->removed) snapshot(dimension,shot->id,out);
    else out.clear();
}

void discard_pearls(const std::uint8_t owner[16]) {
    for (auto& a : rows) {
        if (!a.removed && a.pearl() && std::memcmp(owner,a.shooter.data(),16) == 0) {
            a.removed = dirty = true;
        }
    }
}

void compact() {
    if (!rows.empty()) dirty = true;
    if (std::erase_if(rows, [](const Arrow& a){return a.removed;})) rebuild_indexes();
}

bool sweep(const Arrow& a, const mc_chunk_store* store, Impact& hit) {
    const double end_x = a.x + a.vx, end_y = a.y + a.vy, end_z = a.z + a.vz;
    if (!store) return false;
    const collision::Ray ray(a.x, a.y, a.z, end_x, end_y, end_z);
    int last_cx = INT32_MIN, last_cz = INT32_MIN;
    const bool clear = ray.clear(64, [&](int x, int y, int z){
        const int cx = x >> 4, cz = z >> 4;
        if (cx != last_cx || cz != last_cz) {
            if (!mc_store_chunk_is_loaded(store, cx, cz)) return false;
            last_cx = cx;
            last_cz = cz;
        }
        const auto state = mc_store_get(store, x, y, z);
        collision::ContactPlane surface;
        const double t = ray.clip(state, x, y, z, &surface);
        if (t >= 1) return true;
        if (surface.face >= 0) {
            hit = {t,x,y,z,surface.face,static_cast<int>(state),surface.coordinate,true};
            return false;
        }
        // A segment beginning inside a shape did not cross a face. Retain
        // nearest-face inference for event direction only.
        hit = {t,x,y,z,1,static_cast<int>(state)};
        const double hx = a.x + t * a.vx - x;
        const double hy = a.y + t * a.vy - y;
        const double hz = a.z + t * a.vz - z;
        const auto shape = collision::bounds(state, x, y, z);
        double best = (std::numeric_limits<double>::max)();
        const auto plane = [&](double d,int face) {
            if (std::abs(d) < best) { best = std::abs(d); hit.face = face; }
        };
        for (unsigned i = 0; i < shape.size(); ++i) {
            const auto b = shape.local(i);
            constexpr double e = 1e-7;
            if (hx < b.x0-e || hx > b.x1+e || hy < b.y0-e || hy > b.y1+e ||
                hz < b.z0-e || hz > b.z1+e) continue;
            if (a.vx != 0) plane(hx - (a.vx > 0 ? b.x0 : b.x1), a.vx > 0 ? 4 : 5);
            if (a.vy != 0) plane(hy - (a.vy > 0 ? b.y0 : b.y1), a.vy > 0 ? 0 : 1);
            if (a.vz != 0) plane(hz - (a.vz > 0 ? b.z0 : b.z1), a.vz > 0 ? 2 : 3);
        }
        return false;
    });
    return clear || hit.t < 1;
}

double contact(const Arrow& a, double x, double y, double z, double width, double height) {
    return contact(a,x,y,z,width,height,width);
}

double contact(const Arrow& a, double x, double y, double z, double width, double height, double depth) {
    double enter = 0, exit = 1;
    const auto axis = [&](double origin, double speed, double lo, double hi) {
        if (std::abs(speed) < 1e-12) return origin >= lo && origin <= hi;
        double t0 = (lo-origin) / speed, t1 = (hi-origin) / speed;
        if (t0 > t1) std::swap(t0,t1);
        enter = (std::max)(t0,enter);
        exit = (std::min)(t1,exit);
        return enter <= exit;
    };
    const double r = width * .5 + .3;
    const double dz=depth*.5+.3;
    return axis(a.x,a.vx,x-r,x+r) && axis(a.z,a.vz,z-dz,z+dz) &&
           axis(a.y,a.vy,y-.3,y+height+.3) ? enter : 1;
}

bool throwable_sweep(Arrow& a, const mc_chunk_store* store, Impact& hit, bool water) {
    const double x = a.vx, y = a.vy, z = a.vz;
    const double drag = water ? .8 : .99;
    a.vx = x * drag;
    a.vz = z * drag;
    const double gravity = a.bottle() ? .07 : a.potion() ? .05 : .03;
    a.vy = (y - ((a.flags & kNoGravity) ? 0 : gravity)) * drag;
    if (sweep(a, store, hit)) return true;
    a.vx = x; a.vy = y; a.vz = z;
    return false;
}

void fly(Arrow& a, bool in_water) {
    a.x += a.vx;
    a.y += a.vy;
    a.z += a.vz;
    if (!a.throwable() || a.pearl()) {
        const double drag = in_water ? (a.pearl() ? .8 : .6) : .99;
        a.vx *= drag;
        a.vy *= drag;
        a.vz *= drag;
        if (!(a.flags & kNoGravity)) a.vy -= a.pearl() ? .03 : .05;
    }
    if (in_water && (a.flags & kBurning)) { a.flags &= ~kBurning; a.metadata_dirty = true; }
    if (a.y < -128 || !valid_location(a.x,a.y,a.z)) a.removed = true;
    a.changed = true;
}

void stick(Arrow& a, const Impact& hit) {
    const double speed = std::sqrt(a.vx*a.vx + a.vy*a.vy + a.vz*a.vz);
    const double t = speed > 0 ? (std::max)(0., hit.t - .05 / speed) : 0;
    a.x += t * a.vx;
    a.y += t * a.vy;
    a.z += t * a.vz;
    a.block_x = hit.x;
    a.block_y = hit.y;
    a.block_z = hit.z;
    a.state = hit.state;
    a.life = 0;
    a.shake = 7;
    a.clear_pierce = a.clear_pierce || a.pierce_level() != 0;
    a.flags = (a.flags | kGround | kLeftShooter) & ~(kCritical | kPierceMask | kSpentMask);
    a.pierced.clear();
    a.metadata_dirty = true;
    a.changed = true;
}

void unstick(Arrow& a) {
    a.flags &= ~kGround;
    a.metadata_dirty = true;
    a.state = a.life = a.shake = 0;
    a.vx *= .1;
    a.vy *= .1;
    a.vz *= .1;
    a.changed = true;
}
} // namespace mc::projectiles
