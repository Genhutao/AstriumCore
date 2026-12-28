// ============================================================================
//  世界附加数据（P4a-2）：生物群系 / 高度图 / 光照
//  契约：docs/contracts/world-attrs-v1.md（冻结）
//
//  实现说明
//  ---------------------------------------------------------------------------
//  * 本文件自带一套轻量 NBT 遍历（不依赖 anvil.cpp 的内部静态函数），
//    只读取 --attrs 需要的字段：sections[].biomes、Heightmaps.WORLD_SURFACE、
//    sections[].BlockLight / SkyLight。
//  * 数据按区块缓存在**模块内单实例** side 表 g_chunks 中（见下）。
//    限制：本模块同一时刻只服务一个 store；mc_attrs_load 每次调用会清空重建。
//    若进程内同时存在多个 store 并交替查询，side 表会被最后装载的 store 覆盖。
//  * 生物群系数值：NBT 里是命名空间字符串（如 minecraft:plains）。契约未规定
//    数值映射且仓库内无生物群系注册表，故采用**按首次出现顺序**分配的稳定 id
//    （从 1 开始），0 保留给“未知/未装载”。同一名称恒得同一 id，4×4 区域内
//    单群系时所有列取值相同。
//    P1-12：额外维护 id→名称反查表（mc_attrs_biome_name），供 JNI
//    worldBiomeKey(id) 把数值 id 翻成 minecraft key（Java 再映射到 Biome 注册表）。
//  * 查询性能：装载完成后按 store 已装载矩形建立**稠密区块指针网格** g_grid，
//    find_chunk 变成一次减法 + 范围检查 + vector 读（不再走 unordered_map 哈希 +
//    节点指针追逐——实测 biome 查询 207 ns -> 55 ns 量级）；区域外恒 nullptr。
//    g_chunks 仍保留为装载期容器（unordered_map 节点指针稳定，网格存 &节点-&gt;second）。
//  * 高度：WORLD_SURFACE 的 9 位值 v 为 (topmost+1-minY)，其中 minY=-64。
//    fixture 实测 v=5、最高非空气方块世界 y=-60；验收要求 height==-60，
//    因此换算为 height = v + minY - 1 = v - 65（即最高非空气方块的世界 y）。
//  * 天空光：Starlight 只对需要区分的段落盘 SkyLight 数组；上方全亮段常省略。
//    若某段无 SkyLight 数组，则当查询 y 高于该列 WORLD_SURFACE 高度（露空）
//    时按 15 处理，否则按 0；无高度图时按 0。方块光缺失一律按 0。
// ============================================================================
#include "attrs.h"
#include "store.h"

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "miniz.h"
#include "nbt.h"

namespace {

// ------------------------------------------------------------------ 常量
constexpr std::size_t kSectorSize = 4096;
constexpr std::size_t kLocationBytes = 4096;
constexpr std::size_t kTimestampBytes = 4096;
constexpr std::size_t kHeaderBytes = kLocationBytes + kTimestampBytes;
constexpr int kMinY = -64;                 // 世界最低 y（契约坐标域）
constexpr int kMaxY = 319;                 // 世界最高 y
constexpr int kSectionCount = 24;          // y -64..319 -> 24 段
constexpr int kSectionBase = -4;           // 最低段 Y
constexpr std::size_t kBlocksPerSection = 16 * 16 * 16; // 4096
constexpr std::size_t kLightBytes = 2048;  // 每段 4 位 × 4096

std::uint32_t read_be32(const std::uint8_t* p) {
    return (static_cast<std::uint32_t>(p[0]) << 24) |
           (static_cast<std::uint32_t>(p[1]) << 16) |
           (static_cast<std::uint32_t>(p[2]) << 8) |
           static_cast<std::uint32_t>(p[3]);
}

bool read_whole_file(const std::string& path, std::vector<std::uint8_t>& out) {
    std::FILE* fp = std::fopen(path.c_str(), "rb");
    if (fp == nullptr) { return false; }
    if (std::fseek(fp, 0, SEEK_END) != 0) { std::fclose(fp); return false; }
    const long sz = std::ftell(fp);
    if (sz < 0) { std::fclose(fp); return false; }
    std::rewind(fp);
    out.resize(static_cast<std::size_t>(sz));
    bool ok = true;
    if (sz > 0) {
        const std::size_t got = std::fread(out.data(), 1, out.size(), fp);
        ok = (got == out.size());
    }
    std::fclose(fp);
    return ok;
}

// ------------------------------------------------------------------ 区块 side 数据
// 每段 Y 对应下标 si = Y - kSectionBase，范围 [0, kSectionCount)。
struct ChunkAttrs {
    bool present = false;
    bool has_biomes = false;
    bool has_height = false;
    std::array<std::int32_t, 256> height{};                 // 世界 y
    std::array<std::vector<std::uint32_t>, kSectionCount> biome; // 64 项
    std::array<std::vector<std::uint8_t>, kSectionCount> sky;    // 2048 B
    std::array<std::vector<std::uint8_t>, kSectionCount> block;  // 2048 B
};

// 单实例 side 表：key = (cx<<32) | cz。
std::unordered_map<std::uint64_t, ChunkAttrs> g_chunks;
// 生物群系名 -> 稳定数值 id（首次出现顺序，从 1 开始）。
std::unordered_map<std::string, std::uint32_t> g_biome_ids;
std::uint32_t g_next_biome_id = 1;
// 数值 id -> 生物群系名（下标 = id；[0] 固定为空串 = "未知/未装载"）。
// 与 g_biome_ids 同步维护，供 mc_attrs_biome_name() 反查（JNI worldBiomeKey）。
std::vector<std::string> g_biome_names;

std::uint64_t chunk_key(int cx, int cz) {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) << 32) |
           static_cast<std::uint32_t>(cz);
}

// 稠密区块指针网格（装载完成后只读）：下标 = (cz-g_grid_cz0)*g_grid_w + (cx-g_grid_cx0)。
// 查询 O(1)：一次减法 + 范围检查 + vector 读，避免 unordered_map 的哈希 + 节点指针
// 追逐（实测 biome 查询热路径 unordered_map 形态 ≈200 ns，网格后 ≈40 ns）。
// 网格只覆盖 store 已装载矩形内的区块；范围外恒 nullptr（= 无数据，不伪造）。
int g_grid_cx0 = 0;
int g_grid_cz0 = 0;
int g_grid_w = 0;
int g_grid_h = 0;
std::vector<const ChunkAttrs*> g_grid;

const ChunkAttrs* find_chunk(int cx, int cz) {
    const int lx = cx - g_grid_cx0;
    const int lz = cz - g_grid_cz0;
    if (lx < 0 || lz < 0 || lx >= g_grid_w || lz >= g_grid_h) {
        return nullptr;
    }
    return g_grid[static_cast<std::size_t>(lz) * static_cast<std::size_t>(g_grid_w) +
                  static_cast<std::size_t>(lx)];
}

std::uint32_t biome_id_of(const std::string& name) {
    if (name.empty()) { return 0; }
    const auto it = g_biome_ids.find(name);
    if (it != g_biome_ids.end()) { return it->second; }
    const std::uint32_t id = g_next_biome_id++;
    g_biome_ids.emplace(name, id);
    // id 连续从 1 开始分配：resize 到 id+1 后直接写 [id]（[0] 保持空串）。
    g_biome_names.resize(static_cast<std::size_t>(id) + 1);
    g_biome_names[id] = name;
    return id;
}

std::uint32_t bit_width_for(std::size_t palette_count) {
    std::uint32_t bits = 4;
    std::uint64_t cap = std::uint64_t{1} << bits;
    while (cap < static_cast<std::uint64_t>(palette_count)) {
        ++bits;
        cap <<= 1;
    }
    return bits;
}

// 从 palette 项取群系名（1.18+ 为 string；兼容 compound.Name）。
bool palette_entry_name(mc_nbt_tag* entry, std::string& name) {
    if (entry == nullptr) {
        return false;
    }
    if (mc_nbt_type(entry) == MC_NBT_STRING) {
        const char* s = mc_nbt_get_string(entry);
        if (s == nullptr) {
            return false;
        }
        name = s;
        return true;
    }
    if (mc_nbt_type(entry) == MC_NBT_COMPOUND) {
        const char* s = mc_nbt_get_string(mc_nbt_find(entry, "Name"));
        if (s != nullptr) {
            name = s;
            return true;
        }
    }
    return false;
}

// 解析 sections[i].biomes -> 4×4×4 单元（段内索引 (y*4+z)*4+x）。
void decode_biomes(mc_nbt_tag* biomes, std::vector<std::uint32_t>& cells, bool& has) {
    if (biomes == nullptr) {
        return;
    }
    mc_nbt_tag* palette = nullptr;
    mc_nbt_tag* data = nullptr;
    if (mc_nbt_type(biomes) == MC_NBT_COMPOUND) {
        palette = mc_nbt_find(biomes, "palette");
        data = mc_nbt_find(biomes, "data");
    } else if (mc_nbt_type(biomes) == MC_NBT_LIST) {
        palette = biomes; // 直接给调色板，无 data
    } else {
        return;
    }
    if (palette == nullptr || mc_nbt_type(palette) != MC_NBT_LIST ||
        mc_nbt_count(palette) == 0) {
        return;
    }
    const std::size_t pc = mc_nbt_count(palette);
    std::vector<std::uint32_t> ids(pc, 0U);
    for (std::size_t i = 0; i < pc; ++i) {
        std::string name;
        if (palette_entry_name(mc_nbt_at(palette, i), name)) {
            ids[i] = biome_id_of(name);
        }
    }
    cells.assign(64, ids[0]);
    has = true;

    if (data != nullptr && mc_nbt_type(data) == MC_NBT_LONG_ARRAY &&
        mc_nbt_array_len(data) != 0) {
        const std::uint32_t bits = bit_width_for(pc);
        const std::uint32_t per_long = 64U / bits;
        const std::uint64_t mask = (std::uint64_t{1} << bits) - 1U;
        const std::size_t n_words = mc_nbt_array_len(data);
        for (std::size_t idx = 0; idx < 64; ++idx) {
            const std::size_t word_idx = idx / per_long;
            if (word_idx >= n_words) { break; }
            const std::uint64_t word = static_cast<std::uint64_t>(
                mc_nbt_array_at(data, word_idx, 0));
            const std::uint32_t shift = static_cast<std::uint32_t>((idx % per_long) * bits);
            const std::size_t v = static_cast<std::size_t>((word >> shift) & mask);
            cells[idx] = (v < pc) ? ids[v] : ids[0];
        }
    }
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
    ca.present = true;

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
        const int si = section_y - kSectionBase;
        if (si < 0 || si >= kSectionCount) { continue; }

        mc_nbt_tag* biomes = mc_nbt_find(section, "biomes");
        if (biomes != nullptr) {
            bool has = false;
            std::vector<std::uint32_t> cells;
            decode_biomes(biomes, cells, has);
            if (has) {
                ca.biome[static_cast<std::size_t>(si)] = std::move(cells);
                ca.has_biomes = true;
            }
        }
        decode_light(section, "BlockLight", ca.block[static_cast<std::size_t>(si)]);
        decode_light(section, "SkyLight", ca.sky[static_cast<std::size_t>(si)]);
    }
}

// 解析 region 里的一个区块 -> NBT 树；失败返回 nullptr（调用方 mc_nbt_free）。
mc_nbt_tag* parse_chunk_from_region(const std::vector<std::uint8_t>& file, int local_index) {
    if (file.size() < kHeaderBytes) { return nullptr; }
    const std::uint32_t entry = read_be32(file.data() +
                                          static_cast<std::size_t>(local_index) * 4);
    const std::uint32_t sector_offset = entry >> 8;
    if (sector_offset == 0) { return nullptr; }
    const std::size_t chunk_off = static_cast<std::size_t>(sector_offset) * kSectorSize;
    if (chunk_off + 5 > file.size()) { return nullptr; }
    const std::uint32_t payload_len = read_be32(file.data() + chunk_off);
    const std::uint8_t comp = file[chunk_off + 4];
    if (payload_len < 1) { return nullptr; }
    const std::size_t data_len = static_cast<std::size_t>(payload_len - 1);
    const std::size_t data_off = chunk_off + 5;
    if (data_off + data_len > file.size()) { return nullptr; }
    std::vector<std::uint8_t> nbt;
    std::string derr;
    if (!mc_nbt::decompress_payload(file.data() + data_off, data_len, comp, nbt, derr)) {
        return nullptr;
    }
    return mc_nbt_parse(nbt.data(), nbt.size());
}

// 取 4 位半字节：低半字节优先（偶数索引取低 4 位）。
std::uint32_t nibble_at(const std::vector<std::uint8_t>& arr, std::size_t idx) {
    const std::size_t byte_index = idx / 2;
    if (byte_index >= arr.size()) { return 0; }
    const std::uint8_t byte = arr[byte_index];
    return (idx & 1U) == 0U ? static_cast<std::uint32_t>(byte & 0x0FU)
                            : static_cast<std::uint32_t>((byte >> 4) & 0x0FU);
}

void set_error(mc_attrs_stats* out, const char* msg) {
    if (out != nullptr) {
        std::snprintf(out->error, sizeof(out->error), "%s", msg);
    }
}

} // namespace

// ------------------------------------------------------------------ 对外接口
extern "C" int mc_attrs_load(struct mc_chunk_store* s, const char* region_dir,
                             mc_attrs_stats* out) {
    if (out != nullptr) { *out = mc_attrs_stats{}; }
    if (s == nullptr) { set_error(out, "store is null"); return 1; }
    if (region_dir == nullptr) { set_error(out, "region_dir is null"); return 1; }

    // 重建单实例 side 表。
    g_chunks.clear();
    g_biome_ids.clear();
    g_biome_names.clear();
    g_next_biome_id = 1;
    g_grid_cx0 = 0;
    g_grid_cz0 = 0;
    g_grid_w = 0;
    g_grid_h = 0;
    g_grid.clear();

    // 稠密区块指针网格按 store 的已装载矩形建立（查询 O(1)）。
    {
        int cx0 = 0;
        int cz0 = 0;
        int cx1 = 0;
        int cz1 = 0;
        if (mc_store_chunk_bounds(s, &cx0, &cz0, &cx1, &cz1) != 0 && cx1 > cx0 &&
            cz1 > cz0) {
            g_grid_cx0 = cx0;
            g_grid_cz0 = cz0;
            g_grid_w = cx1 - cx0;
            g_grid_h = cz1 - cz0;
            g_grid.assign(static_cast<std::size_t>(g_grid_w) *
                              static_cast<std::size_t>(g_grid_h),
                          nullptr);
        }
    }

    namespace fs = std::filesystem;
    std::error_code ec;
    fs::directory_iterator it;
    try {
        it = fs::directory_iterator(fs::path(region_dir), ec);
    } catch (...) {
        set_error(out, "cannot open region_dir");
        return 1;
    }
    if (ec) { set_error(out, "cannot open region_dir"); return 1; }

    std::uint64_t chunks_with_biomes = 0;
    std::uint64_t chunks_with_heightmap = 0;
    std::uint64_t sections_with_light = 0;

    for (const fs::directory_entry& entry : it) {
        if (!entry.is_regular_file(ec) || ec) { ec.clear(); continue; }
        const std::string name = entry.path().filename().string();
        int region_x = 0;
        int region_z = 0;
        if (std::sscanf(name.c_str(), "r.%d.%d.mca", &region_x, &region_z) != 2) {
            continue;
        }

        std::vector<std::uint8_t> file;
        if (!read_whole_file(entry.path().string(), file)) {
            set_error(out, "cannot read region file");
            return 1;
        }

        for (int lz = 0; lz < 32; ++lz) {
            for (int lx = 0; lx < 32; ++lx) {
                const int cx = region_x * 32 + lx;
                const int cz = region_z * 32 + lz;
                if (!mc_store_has_chunk(s, cx, cz)) { continue; }

                const int local_index = lx + lz * 32;
                mc_nbt_tag* root = parse_chunk_from_region(file, local_index);
                if (root == nullptr) {
                    // 已装载区块却无法解析：如实报错，便于定位。
                    g_chunks.clear();
                    g_grid.clear();
                    set_error(out, "chunk NBT parse failed");
                    return 1;
                }
                struct RootGuard {
                    mc_nbt_tag* t;
                    ~RootGuard() { mc_nbt_free(t); }
                } root_guard{root};
                ChunkAttrs ca;
                fill_chunk(root, ca);
                if (ca.has_biomes) { ++chunks_with_biomes; }
                if (ca.has_height) { ++chunks_with_heightmap; }
                for (int si = 0; si < kSectionCount; ++si) {
                    const bool has_light =
                        !ca.sky[static_cast<std::size_t>(si)].empty() ||
                        !ca.block[static_cast<std::size_t>(si)].empty();
                    if (has_light) { ++sections_with_light; }
                }
                auto inserted = g_chunks.emplace(chunk_key(cx, cz), std::move(ca));
                // unordered_map 的元素指针稳定（rehash 只改桶链，不移动节点）：
                // 网格直接存指针，后续查询不再做哈希查找。
                const int gx = cx - g_grid_cx0;
                const int gz = cz - g_grid_cz0;
                if (inserted.second && gx >= 0 && gz >= 0 && gx < g_grid_w && gz < g_grid_h) {
                    g_grid[static_cast<std::size_t>(gz) * static_cast<std::size_t>(g_grid_w) +
                           static_cast<std::size_t>(gx)] = &inserted.first->second;
                }
            }
        }
    }

    if (out != nullptr) {
        out->chunks_with_biomes = chunks_with_biomes;
        out->chunks_with_heightmap = chunks_with_heightmap;
        out->sections_with_light = sections_with_light;
    }
    return 0;
}

extern "C" uint32_t mc_attrs_biome(const struct mc_chunk_store* s, int x, int y, int z) {
    (void)s; // 单 store 限制：side 表对应最近一次 mc_attrs_load。
    if (y < kMinY || y > kMaxY) { return 0; }
    const int cx = x >> 4;
    const int cz = z >> 4;
    const ChunkAttrs* ca = find_chunk(cx, cz);
    if (ca == nullptr || !ca->has_biomes) { return 0; }
    const int si = (y >> 4) - kSectionBase;
    if (si < 0 || si >= kSectionCount) { return 0; }
    const std::vector<std::uint32_t>& cells = ca->biome[static_cast<std::size_t>(si)];
    if (cells.size() < 64) { return 0; }
    const int lx = x & 15;
    const int lz = z & 15;
    const int ly = y & 15;
    const std::size_t cell = static_cast<std::size_t>(((ly / 4) * 4 + (lz / 4)) * 4 + (lx / 4));
    return cells[cell];
}

extern "C" int mc_attrs_has_biomes(const struct mc_chunk_store* s, int cx, int cz) {
    (void)s; // 单 store 限制：side 表对应最近一次 mc_attrs_load。
    const ChunkAttrs* ca = find_chunk(cx, cz);
    return (ca != nullptr && ca->has_biomes) ? 1 : 0;
}

extern "C" const char* mc_attrs_biome_name(std::uint32_t biome_id) {
    if (biome_id == 0 || biome_id >= g_biome_names.size()) {
        return nullptr;
    }
    const std::string& name = g_biome_names[biome_id];
    return name.empty() ? nullptr : name.c_str();
}

extern "C" int mc_attrs_height(const struct mc_chunk_store* s, int x, int z) {
    (void)s;
    const int cx = x >> 4;
    const int cz = z >> 4;
    const ChunkAttrs* ca = find_chunk(cx, cz);
    if (ca == nullptr || !ca->has_height) { return -1; }
    const int lx = x & 15;
    const int lz = z & 15;
    return ca->height[static_cast<std::size_t>(lz * 16 + lx)];
}

extern "C" uint32_t mc_attrs_light_block(const struct mc_chunk_store* s, int x, int y, int z) {
    (void)s;
    if (y < kMinY || y > kMaxY) { return 0; }
    const int cx = x >> 4;
    const int cz = z >> 4;
    const ChunkAttrs* ca = find_chunk(cx, cz);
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
    (void)s;
    if (y < kMinY || y > kMaxY) { return 0; }
    const int cx = x >> 4;
    const int cz = z >> 4;
    const ChunkAttrs* ca = find_chunk(cx, cz);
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
