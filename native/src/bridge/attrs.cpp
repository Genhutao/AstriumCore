// ============================================================================
//  世界附加数据（P4a-2）：生物群系 / 高度图 / 光照
//  契约：docs/contracts/world-attrs-v1.md（冻结）
//
//  实现说明
//  ---------------------------------------------------------------------------
//  * chunk_metadata.cpp 负责读取。稠密区块走指针网格，按需加载的远端区块走哈希表。
//  * 每个 store 独立发布只读索引。标准群系的本地 ID 是线缆 ID + 1，0 表示未知。
//    自定义名称在进程内驻留，JNI 只有数字 ID 也能跨世界稳定反查。
//  * 高度：WORLD_SURFACE 的 9 位值 v 为 (topmost+1-minY)，其中 minY=-64。
//    fixture 实测 v=5、最高非空气方块世界 y=-60；验收要求 height==-60，
//    因此换算为 height = v + minY - 1 = v - 65（即最高非空气方块的世界 y）。
//  * 天空光：Starlight 只对需要区分的段落盘 SkyLight 数组；上方全亮段常省略。
//    若某段无 SkyLight 数组，则当查询 y 高于该列 WORLD_SURFACE 高度（露空）
//    时按 15 处理，否则按 0；无高度图时按 0。方块光缺失一律按 0。
// ============================================================================
#include "attrs.h"
#include "chunk_metadata.h"
#include "store.h"
#include "biome_overrides.h"
#include "../world/worldgen.h"
#include "../world/biome_palette.h"

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <stdexcept>
#include <memory>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "nbt.h"

namespace {

// ------------------------------------------------------------------ 常量
constexpr int kMinY = -64;                 // 世界最低 y（契约坐标域）
constexpr int kMaxY = 319;                 // 世界最高 y
constexpr int kSectionCount = 24;          // y -64..319 -> 24 段
constexpr int kSectionBase = -4;           // 最低段 Y
constexpr std::size_t kBlocksPerSection = 16 * 16 * 16; // 4096
constexpr std::size_t kLightBytes = 2048;  // 每段 4 位 × 4096

// ------------------------------------------------------------------ 区块 side 数据
// 每段 Y 对应下标 si = Y - kSectionBase，范围 [0, kSectionCount)。
struct ChunkAttrs {
    bool has_biomes = false;
    bool has_height = false;
    std::array<std::int32_t, 256> height{};                 // 世界 y
    // Most saved biome sections are uniform. Only allocate an array for mixed cells.
    std::array<std::uint32_t, kSectionCount> single_biome{};
    std::array<std::unique_ptr<std::array<std::uint32_t, mc::biomes::kCells>>, kSectionCount> biome;
    std::array<std::vector<std::uint8_t>, kSectionCount> sky;    // 2048 B
    std::array<std::vector<std::uint8_t>, kSectionCount> block;  // 2048 B
};

// mc_attrs_biome_name has no store argument. Never reuse an id for another
// name. Pointers into unordered_map keys survive rehash. The common, vanilla
// path does not allocate or lock. Bound custom NBT names retained for JNI.
constexpr std::uint32_t kCustomBase = mc::biomeoverrides::kBiomeCount + 1;
std::shared_mutex custom_mutex;
std::unordered_map<std::string, std::uint32_t> custom_ids;
std::vector<const char*> custom_names;
std::size_t custom_bytes = 0;

std::uint64_t chunk_key(int cx, int cz) {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) << 32) |
           static_cast<std::uint32_t>(cz);
}

std::uint32_t biome_id_of(const char* name) {
    if (!name || !*name) return 0;
    const int wire = mc_worldgen_biome_wire_id(name);
    if (wire >= 0 && wire < mc::biomeoverrides::kBiomeCount) return wire + 1;
    std::unique_lock guard(custom_mutex);
    const auto found = custom_ids.find(name);
    if (found != custom_ids.end()) return found->second;
    const auto len = std::strlen(name) + 1;
    if (custom_names.size() >= 65536 || custom_bytes + len > 16U * 1024U * 1024U) {
        throw std::length_error("custom biome registry exhausted");
    }
    const auto id = kCustomBase + static_cast<std::uint32_t>(custom_names.size());
    auto inserted = custom_ids.emplace(name, id).first;
    try {
        custom_names.push_back(inserted->first.c_str());
    } catch (...) {
        custom_ids.erase(inserted);
        throw;
    }
    custom_bytes += len;
    return id;
}

// 解析 Heightmaps.WORLD_SURFACE：9 位 × 256，列索引 z*16+x。
void decode_height(mc_nbt_tag* world_surface, ChunkAttrs& ca) {
    if (world_surface == nullptr || mc_nbt_type(world_surface) != MC_NBT_LONG_ARRAY ||
        mc_nbt_array_len(world_surface) == 0) {
        return;
    }
    constexpr std::uint32_t kBits = 9;
    constexpr std::uint32_t kPerLong = 64U / kBits; // 7
    constexpr std::uint64_t kMask = (std::uint64_t{1} << kBits) - 1U;
    const std::size_t n_words = mc_nbt_array_len(world_surface);
    for (std::size_t idx = 0; idx < 256; ++idx) {
        const std::size_t word_idx = idx / kPerLong;
        std::uint64_t raw = 0;
        if (word_idx < n_words) {
            const std::uint64_t word = static_cast<std::uint64_t>(
                mc_nbt_array_at(world_surface, word_idx, 0));
            const std::uint32_t shift = static_cast<std::uint32_t>((idx % kPerLong) * kBits);
            raw = (word >> shift) & kMask;
        }
        // raw = (topmost + 1) - minY；验收要求返回最高非空气方块世界 y。
        ca.height[idx] = (raw == 0) ? kMinY
                                    : static_cast<std::int32_t>(raw) + kMinY - 1;
    }
    ca.has_height = true;
}

// 解析单段 light 数组（byte[2048]）。
void decode_light(mc_nbt_tag* section, const char* key, std::vector<std::uint8_t>& dst) {
    mc_nbt_tag* t = mc_nbt_find(section, key);
    if (t == nullptr || mc_nbt_type(t) != MC_NBT_BYTE_ARRAY) {
        return;
    }
    std::size_t n = 0;
    const std::uint8_t* bytes = mc_nbt_byte_array_data(t, &n);
    if (bytes == nullptr || n < kLightBytes) {
        return;
    }
    dst.assign(bytes, bytes + kLightBytes);
}

void fill_chunk(mc_nbt_tag* root, ChunkAttrs& ca) {

    mc_nbt_tag* heightmaps = mc_nbt_find(root, "Heightmaps");
    if (heightmaps == nullptr) {
        mc_nbt_tag* level = mc_nbt_find(root, "Level");
        if (level != nullptr) { heightmaps = mc_nbt_find(level, "Heightmaps"); }
    }
    if (heightmaps != nullptr) {
        decode_height(mc_nbt_find(heightmaps, "WORLD_SURFACE"), ca);
    }

    mc_nbt_tag* sections = mc_nbt_find(root, "sections");
    if (sections == nullptr) {
        mc_nbt_tag* level = mc_nbt_find(root, "Level");
        if (level != nullptr) { sections = mc_nbt_find(level, "sections"); }
    }
    if (sections == nullptr || mc_nbt_type(sections) != MC_NBT_LIST) { return; }

    const std::size_t section_count = mc_nbt_count(sections);
    for (std::size_t si_idx = 0; si_idx < section_count; ++si_idx) {
        mc_nbt_tag* section = mc_nbt_at(sections, si_idx);
        if (section == nullptr || mc_nbt_type(section) != MC_NBT_COMPOUND) { continue; }
        mc_nbt_tag* y_tag = mc_nbt_find(section, "Y");
        if (y_tag == nullptr) { continue; }
        // 段 Y 在 1.18+ 区块里是 TAG_BYTE；兼容 short/int 表示。
        const int y_type = mc_nbt_type(y_tag);
        if (y_type != MC_NBT_BYTE && y_type != MC_NBT_SHORT && y_type != MC_NBT_INT) {
            continue;
        }
        const int section_y = static_cast<int>(mc_nbt_get_int(y_tag, 0));
        if (section_y < kSectionBase || section_y >= kSectionBase + kSectionCount) continue;
        const int si = section_y - kSectionBase;

        mc_nbt_tag* biomes = mc_nbt_find(section, "biomes");
        if (biomes != nullptr) {
            std::array<std::uint32_t, mc::biomes::kCells> cells;
            if (mc::biomes::decode(biomes, cells.data(), biome_id_of)) {
                if (std::all_of(cells.begin() + 1, cells.end(),
                                [&](auto id) { return id == cells[0]; })) {
                    ca.single_biome[si] = cells[0];
                } else {
                    ca.biome[si] = std::make_unique<decltype(cells)>(cells);
                }
                ca.has_biomes = true;
            }
        }
        decode_light(section, "BlockLight", ca.block[static_cast<std::size_t>(si)]);
        decode_light(section, "SkyLight", ca.sky[static_cast<std::size_t>(si)]);
    }
}

// 取 4 位半字节：低半字节优先（偶数索引取低 4 位）。
std::uint32_t nibble_at(const std::vector<std::uint8_t>& arr, std::size_t idx) {
    const std::size_t byte_index = idx / 2;
    if (byte_index >= arr.size()) { return 0; }
    const std::uint8_t byte = arr[byte_index];
    return (idx & 1U) == 0U ? static_cast<std::uint32_t>(byte & 0x0FU)
                            : static_cast<std::uint32_t>((byte >> 4) & 0x0FU);
}

} // namespace

namespace mc::metadata {
struct Attributes {
    std::unordered_map<std::uint64_t, ChunkAttrs> chunks;
    std::vector<const ChunkAttrs*> grid;
    int x0 = 0, z0 = 0, width = 0, height = 0;

    bool in_grid(int cx, int cz) const noexcept {
        return (static_cast<unsigned>(cx) - static_cast<unsigned>(x0)) < static_cast<unsigned>(width) &&
               (static_cast<unsigned>(cz) - static_cast<unsigned>(z0)) < static_cast<unsigned>(height);
    }

    std::size_t offset(int cx, int cz) const noexcept {
        return static_cast<std::size_t>(cz - z0) * width + (cx - x0);
    }

    const ChunkAttrs* find(int cx, int cz) const noexcept {
        if (in_grid(cx, cz)) return grid[offset(cx, cz)];
        const auto it = chunks.find(chunk_key(cx, cz));
        return it == chunks.end() ? nullptr : &it->second;
    }
};

std::shared_ptr<Attributes> make_attributes(const mc_chunk_store* store) {
    auto attrs = std::make_shared<Attributes>();
    int end_x = 0, end_z = 0;
    if (mc_store_chunk_bounds(store, &attrs->x0, &attrs->z0, &end_x, &end_z) &&
        end_x > attrs->x0 && end_z > attrs->z0) {
        attrs->width = end_x - attrs->x0;
        attrs->height = end_z - attrs->z0;
        attrs->grid.resize(static_cast<std::size_t>(attrs->width) * attrs->height);
    }
    return attrs;
}

void append_attributes(Attributes& attrs, mc_nbt_tag* root, int cx, int cz, mc_attrs_stats& stats) {
    auto& ca = attrs.chunks[chunk_key(cx, cz)];
    fill_chunk(root, ca);
    if (ca.has_biomes) ++stats.chunks_with_biomes;
    if (ca.has_height) ++stats.chunks_with_heightmap;
    for (int i = 0; i < kSectionCount; ++i) {
        if (!ca.sky[i].empty() || !ca.block[i].empty()) ++stats.sections_with_light;
    }
    if (attrs.in_grid(cx, cz)) attrs.grid[attrs.offset(cx, cz)] = &ca;
}
} // namespace mc::metadata

extern "C" uint32_t mc_attrs_biome(const struct mc_chunk_store* s, int x, int y, int z) {
    if (!s) return 0;
    if (y < kMinY || y > kMaxY) { return 0; }
    const int cx = x >> 4;
    const int cz = z >> 4;
    const auto& saved = mc::metadata::state(s);
    std::shared_lock guard(saved.mutex);
    const ChunkAttrs* ca = saved.attrs ? saved.attrs->find(cx, cz) : nullptr;
    if (ca == nullptr || !ca->has_biomes) { return 0; }
    const int si = (y >> 4) - kSectionBase;
    if (si < 0 || si >= kSectionCount) { return 0; }
    const auto& mixed = ca->biome[static_cast<std::size_t>(si)];
    if (!mixed) return ca->single_biome[static_cast<std::size_t>(si)];
    const auto& cells = *mixed;
    const int lx = x & 15;
    const int lz = z & 15;
    const int ly = y & 15;
    const std::size_t cell = static_cast<std::size_t>(((ly / 4) * 4 + (lz / 4)) * 4 + (lx / 4));
    return cells[cell];
}

extern "C" int mc_attrs_has_biomes(const struct mc_chunk_store* s, int cx, int cz) {
    if (!s) return 0;
    const auto& saved = mc::metadata::state(s);
    std::shared_lock guard(saved.mutex);
    const ChunkAttrs* ca = saved.attrs ? saved.attrs->find(cx, cz) : nullptr;
    return (ca != nullptr && ca->has_biomes) ? 1 : 0;
}

extern "C" uint32_t mc_attrs_local_id_for_wire(const mc_chunk_store* s, int id) {
    if (!s || id < 0 || id >= mc::biomeoverrides::kBiomeCount) return 0;
    const auto& saved = mc::metadata::state(s);
    std::shared_lock guard(saved.mutex);
    return saved.attrs ? id + 1 : 0;
}

extern "C" const char* mc_attrs_biome_name(std::uint32_t id) {
    if (!id) return nullptr;
    if (id < kCustomBase) return mc_worldgen_biome_key(static_cast<int>(id) - 1);
    std::shared_lock guard(custom_mutex);
    const auto index = id - kCustomBase;
    return index < custom_names.size() ? custom_names[index] : nullptr;
}

extern "C" int mc_attrs_height(const struct mc_chunk_store* s, int x, int z) {
    if (!s) return -1;
    const int cx = x >> 4;
    const int cz = z >> 4;
    const auto& saved = mc::metadata::state(s);
    std::shared_lock guard(saved.mutex);
    const ChunkAttrs* ca = saved.attrs ? saved.attrs->find(cx, cz) : nullptr;
    if (ca == nullptr || !ca->has_height) { return -1; }
    const int lx = x & 15;
    const int lz = z & 15;
    return ca->height[static_cast<std::size_t>(lz * 16 + lx)];
}

extern "C" uint32_t mc_attrs_light_block(const struct mc_chunk_store* s, int x, int y, int z) {
    if (!s) return 0;
    if (y < kMinY || y > kMaxY) { return 0; }
    const int cx = x >> 4;
    const int cz = z >> 4;
    const auto& saved = mc::metadata::state(s);
    std::shared_lock guard(saved.mutex);
    const ChunkAttrs* ca = saved.attrs ? saved.attrs->find(cx, cz) : nullptr;
    if (ca == nullptr) { return 0; }
    const int si = (y >> 4) - kSectionBase;
    if (si < 0 || si >= kSectionCount) { return 0; }
    const std::vector<std::uint8_t>& arr = ca->block[static_cast<std::size_t>(si)];
    if (arr.empty()) { return 0; }
    const int lx = x & 15;
    const int lz = z & 15;
    const int ly = y & 15;
    const std::size_t idx =
        static_cast<std::size_t>((ly * 16 + lz) * 16 + lx);
    return nibble_at(arr, idx);
}

extern "C" uint32_t mc_attrs_light_sky(const struct mc_chunk_store* s, int x, int y, int z) {
    if (!s) return 0;
    if (y < kMinY || y > kMaxY) { return 0; }
    const int cx = x >> 4;
    const int cz = z >> 4;
    const auto& saved = mc::metadata::state(s);
    std::shared_lock guard(saved.mutex);
    const ChunkAttrs* ca = saved.attrs ? saved.attrs->find(cx, cz) : nullptr;
    if (ca == nullptr) { return 0; }
    const int si = (y >> 4) - kSectionBase;
    if (si < 0 || si >= kSectionCount) { return 0; }
    const std::vector<std::uint8_t>& arr = ca->sky[static_cast<std::size_t>(si)];
    if (!arr.empty()) {
        const int lx = x & 15;
        const int lz = z & 15;
        const int ly = y & 15;
        const std::size_t idx =
            static_cast<std::size_t>((ly * 16 + lz) * 16 + lx);
        return nibble_at(arr, idx);
    }
    // 该段无 SkyLight 数组：露空（高于该列最高方块）按全亮 15，否则 0。
    if (ca->has_height) {
        const std::int32_t h = ca->height[static_cast<std::size_t>((z & 15) * 16 + (x & 15))];
        if (y > h) { return 15; }
    }
    return 0;
}
