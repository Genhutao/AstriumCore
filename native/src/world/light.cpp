// ============================================================================
//  native/src/world/light.cpp —— 区块光照引擎实现（Anvil 读取 + BFS 传播）
//
//  规格见 light.h。本文件的两条路径：
//
//   A) 读存档（mc_light_load_region）
//      <region>/r.<cx>>5>.<cz>>5>.mca → 4KiB 位置表 → 扇区
//      → u32 BE 长度 + 压缩字节（1=gzip / 2=zlib / 3=none，同 anvil.cpp 语义）
//      → miniz 解压 → mc_nbt_parse()（复用 bridge/nbt.* 通用 NBT 树）
//      → root.sections[] { Y (TAG_Byte), SkyLight/BlockLight (TAG_ByteArray 2048) }
//      → 段索引 = Y + 5（线缆顺序：[0]=下方边界段，[1..24]=世界段，[25]=上方边界段）。
//      缺标签 / 长度错误 => 该段 present=0（绝不伪造 0 或 15）。
//      isLightOn=0 或缺失时仍可读取原始数组。仅匹配 1.21.11 原版完整区块的有效
//      光照可标记为可信，稀疏掩码保持存档原样。
//
//   B) 计算传播（mc_light_compute）
//      方块状态 → 原版 1.21.11 透明度、发光和六向遮挡。相邻两面并集覆盖整面时
//      不传播。天空 15 的列种子由最高阻挡边决定，普通传播总是衰减 max(1, opacity)。
//      横向最大有效距离 14 格，可借用常驻邻区或临时读取邻区存档。
//      计算路径仍打包 26 段，原版稀疏存档数据的读取见 A。
//
//  边界段沿用计算路径约定：世界下方全 0，上方 sky 15、block 0。
// ============================================================================
#include "light.h"
#include "packet_light_cache.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <new>
#include <utility>
#include <string>
#include <vector>

#include "miniz.h"  // bridge 目标链接的 miniz（与 anvil.cpp 同一解压器）
#include "nbt.h"    // bridge/nbt.h 通用 NBT 树（只读解析）
#include "store.h"  // mc_chunk_store / mc_store_get / mc_store_has_chunk
#include "worldsave.h" // MC_WS_DEFAULT_DATA_VERSION

#include "mcchajian/registry/api.h" // mc_reg_find_block and mc_reg_default_state for the self-test
#include "../../gen/light_data.gen.h"

// ============================================================================
//  不透明句柄定义
// ============================================================================
struct mc_light_chunk {
    std::uint8_t sky[MC_LIGHT_SECTIONS][MC_LIGHT_SECTION_BYTES];
    std::uint8_t block[MC_LIGHT_SECTIONS][MC_LIGHT_SECTION_BYTES];
    std::uint32_t sky_mask = 0;   // bit i = 段 i 有 sky 数据
    std::uint32_t block_mask = 0; // bit i = 段 i 有 block 数据
    std::uint32_t flags = 0;      // MC_LIGHT_* 位集
    std::uint32_t malformed = 0;  // 长度 != 2048 的 light 数组个数
    std::uint64_t computed_ns = 0;
    bool neighbor_read_failed = false;
    std::int32_t cx = INT32_MIN;
    std::int32_t cz = INT32_MIN;
};

namespace mc::lighting {

bool PacketLight::reusable(const mc_light_chunk& source) noexcept {
    return !source.neighbor_read_failed &&
           (source.flags & (MC_LIGHT_COMPUTED | MC_LIGHT_SAVE_AUTHORITATIVE)) != 0;
}

PacketLight::PacketLight(const mc_light_chunk& source)
    : sky_(source.sky_mask), block_(source.block_mask), flags_(source.flags) {
    std::size_t count = 0;
    for (int i = 0; i < 2 * MC_LIGHT_SECTIONS; ++i) {
        const int section = i % MC_LIGHT_SECTIONS;
        const bool sky = i < MC_LIGHT_SECTIONS;
        if (!((sky ? sky_ : block_) & (1U << section))) continue;
        const auto* p = sky ? source.sky[section] : source.block[section];
        if ((*p == 0 || *p == 255) && std::memcmp(p, p + 1, MC_LIGHT_SECTION_BYTES - 1) == 0) {
            encoding_[i] = *p == 255 ? 1 : 0;
        } else {
            encoding_[i] = 2;
            ++count;
        }
    }
    arrays_.reserve(count * MC_LIGHT_SECTION_BYTES);
    for (int i = 0; i < 2 * MC_LIGHT_SECTIONS; ++i) {
        if (encoding_[i] != 2) continue;
        const auto* p = i < MC_LIGHT_SECTIONS ? source.sky[i] : source.block[i - MC_LIGHT_SECTIONS];
        arrays_.insert(arrays_.end(), p, p + MC_LIGHT_SECTION_BYTES);
    }
}

// Read one pair of nibbles without expanding the entire compressed column.
int PacketLight::sample(int x, int y, int z) const noexcept {
    if (y<MC_LIGHT_MIN_Y || y>MC_LIGHT_MAX_Y) return -1;
    const int section=((y-MC_LIGHT_MIN_Y)>>4)+1;
    if (!(sky_ & block_ & (1u<<section))) return -1;
    const int index=((y&15)<<8) | ((z&15)<<4) | (x&15);
    const auto read=[&](int i) {
        if (encoding_[i]!=2) return encoding_[i] ? 15 : 0;
        std::size_t offset=0;
        for (int n=0;n<i;++n) if (encoding_[n]==2) offset+=MC_LIGHT_SECTION_BYTES;
        return (arrays_[offset+(index>>1)]>>(4*(index&1)))&15;
    };
    return read(section) | (read(section+MC_LIGHT_SECTIONS)<<4);
}

void PacketLight::restore(mc_light_chunk& light, int cx, int cz) const {
    light.cx = cx;
    light.cz = cz;
    light.sky_mask = sky_;
    light.block_mask = block_;
    light.flags = flags_;
    light.malformed = 0;
    light.neighbor_read_failed = false;
    light.computed_ns = 0;
    const auto* data = arrays_.data();
    for (int i = 0; i < 2 * MC_LIGHT_SECTIONS; ++i) {
        auto* p = i < MC_LIGHT_SECTIONS ? light.sky[i] : light.block[i - MC_LIGHT_SECTIONS];
        if (encoding_[i] == 2) {
            std::memcpy(p, data, MC_LIGHT_SECTION_BYTES);
            data += MC_LIGHT_SECTION_BYTES;
        } else {
            std::memset(p, encoding_[i] ? 255 : 0, MC_LIGHT_SECTION_BYTES);
        }
    }
}

}  // namespace mc::lighting

namespace {

// ------------------------------------------------------------------ 常量
constexpr int kHalo = MC_LIGHT_HALO;
constexpr int kChunkWidth = 16;
constexpr int kDomW = kChunkWidth + 2 * kHalo;
constexpr int kDomH = MC_LIGHT_MAX_Y - MC_LIGHT_MIN_Y + 1;
constexpr int kDomPlane = kDomW * kDomH;
constexpr int kDomCells = kDomW * kDomPlane;
static_assert(kHalo < kChunkWidth && kDomW <= 64 && kDomH <= 512); // Incremental queue fields.
constexpr std::size_t kSector = 4096;
constexpr std::size_t kRegionHeader = 8192; // 4KiB 位置表 + 4KiB 时间戳
constexpr std::size_t kMaxPayload = 16u * 1024u * 1024u;
constexpr std::size_t kMaxInflated = 64u * 1024u * 1024u;
constexpr std::uint32_t kAllSections = 0x03FFFFFFu; // 26 位全 1

// 域内索引：y 连续，便于按列扫描。
inline int dom_index(int dx, int dy, int dz) noexcept {
    return (dz * kDomW + dx) * kDomH + dy;
}

inline std::uint32_t read_be32(const std::uint8_t* p) noexcept {
    return (static_cast<std::uint32_t>(p[0]) << 24) |
           (static_cast<std::uint32_t>(p[1]) << 16) |
           (static_cast<std::uint32_t>(p[2]) << 8) | static_cast<std::uint32_t>(p[3]);
}

namespace optical = mc_light_data;

bool direct_sky_stops(std::uint8_t upper, std::uint8_t lower) noexcept {
    return optical::opacity(lower) != 0 || optical::occludes(upper, lower, optical::Down);
}

int spread_light(std::uint8_t from, std::uint8_t to, optical::Direction direction,
                 int source_level, int target_level) noexcept {
    if (target_level >= source_level - 1) {
        return 0;
    }
    const int candidate = source_level - std::max(1, static_cast<int>(optical::opacity(to)));
    if (candidate <= target_level || optical::occludes(from, to, direction)) {
        return 0;
    }
    return candidate;
}

// If the highest voxel is not a direct source, it can still receive attenuated light
// from the first air cell above the world.
int sky_from_above(std::uint8_t top) noexcept {
    return spread_light(optical::kAirProfile, top, optical::Down, 15, 0);
}

template<typename Visit>
void visit_neighbors(int dx, int dy, int dz, int index, Visit&& visit) {
    if (dx > 0) visit(index - kDomH, dx - 1, dy, dz, optical::West);
    if (dx + 1 < kDomW) visit(index + kDomH, dx + 1, dy, dz, optical::East);
    if (dz > 0) visit(index - kDomPlane, dx, dy, dz - 1, optical::North);
    if (dz + 1 < kDomW) visit(index + kDomPlane, dx, dy, dz + 1, optical::South);
    if (dy > 0) visit(index - 1, dx, dy - 1, dz, optical::Down);
    if (dy + 1 < kDomH) visit(index + 1, dx, dy + 1, dz, optical::Up);
}

// ------------------------------------------------------------------ 句柄工具
void clear_handle(mc_light_chunk* lc) noexcept {
    if (lc == nullptr) {
        return;
    }
    std::memset(lc->sky, 0, sizeof(lc->sky));
    std::memset(lc->block, 0, sizeof(lc->block));
    lc->sky_mask = 0;
    lc->block_mask = 0;
    lc->flags = 0;
    lc->malformed = 0;
    lc->neighbor_read_failed = false;
    lc->computed_ns = 0;
    lc->cx = INT32_MIN;
    lc->cz = INT32_MIN;
}

// 无数据时返回 nullptr（绝不返回"假全 0"数组）。
const std::uint8_t* section_ptr(std::uint8_t (*arr)[MC_LIGHT_SECTION_BYTES],
                                std::uint32_t mask, int section_index) noexcept {
    if (section_index < 0 || section_index >= MC_LIGHT_SECTIONS) {
        return nullptr;
    }
    if ((mask & (1u << static_cast<unsigned>(section_index))) == 0u) {
        return nullptr;
    }
    return arr[section_index];
}

int nibble_get(const std::uint8_t* arr, int lx, int ly, int lz) noexcept {
    const int idx = (ly * 16 + lz) * 16 + lx;
    return (arr[idx >> 1] >> ((idx & 1) * 4)) & 0x0F;
}

void nibble_set(std::uint8_t* arr, int lx, int ly, int lz, int level) noexcept {
    const int idx = (ly * 16 + lz) * 16 + lx;
    const int byte = idx >> 1;
    const unsigned shift = static_cast<unsigned>(idx & 1) * 4u;
    arr[byte] = static_cast<std::uint8_t>(
        (arr[byte] & ~(0x0Fu << shift)) | ((static_cast<unsigned>(level) & 0x0Fu) << shift));
}

// ------------------------------------------------------------------ 解压（region）
bool inflate_all(const std::uint8_t* src, std::size_t src_len, int flags,
                 std::vector<std::uint8_t>& out, const char*& err) {
    std::size_t out_len = 0;
    void* heap = tinfl_decompress_mem_to_heap(src, src_len, &out_len, flags);
    if (heap == nullptr) {
        err = "inflate failed";
        return false;
    }
    if (out_len > kMaxInflated) {
        mz_free(heap);
        err = "inflated chunk NBT too large";
        return false;
    }
    const auto* begin = static_cast<const std::uint8_t*>(heap);
    out.assign(begin, begin + out_len);
    mz_free(heap);
    return true;
}

// comp: 1=gzip 2=zlib 3=none（与 bridge/anvil.cpp 的 decompress_chunk 同语义）
bool decompress_payload(const std::uint8_t* src, std::size_t src_len, std::uint8_t comp,
                        std::vector<std::uint8_t>& out, const char*& err) {
    switch (comp) {
    case 3:
        out.assign(src, src + src_len);
        return true;
    case 2:
        return inflate_all(src, src_len, TINFL_FLAG_PARSE_ZLIB_HEADER, out, err);
    case 1: {
        if (src_len < 18 || src[0] != 0x1F || src[1] != 0x8B) {
            err = "bad gzip header";
            return false;
        }
        const std::uint8_t flg = src[3];
        std::size_t p = 10;
        if ((flg & 0x04U) != 0U) { // FEXTRA
            if (p + 2 > src_len) {
                err = "gzip FEXTRA out of range";
                return false;
            }
            const std::size_t xlen =
                static_cast<std::size_t>(src[p]) |
                (static_cast<std::size_t>(src[p + 1]) << 8);
            p += 2 + xlen;
        }
        if ((flg & 0x08U) != 0U) { // FNAME
            while (p < src_len && src[p] != 0) {
                ++p;
            }
            ++p;
        }
        if ((flg & 0x10U) != 0U) { // FCOMMENT
            while (p < src_len && src[p] != 0) {
                ++p;
            }
            ++p;
        }
        if ((flg & 0x02U) != 0U) { // FHCRC
            p += 2;
        }
        if (p + 8 > src_len) {
            err = "gzip body out of range";
            return false;
        }
        return inflate_all(src + p, src_len - p - 8, 0, out, err);
    }
    default:
        err = "unsupported compression type";
        return false;
    }
}

// ------------------------------------------------------------------ region 读取
// 返回 MC_LIGHT_* 错误码；成功时 nbt 装解压后的整段 NBT（含 root type/name）。
int read_region_nbt(const char* region_dir, int cx, int cz,
                    std::vector<std::uint8_t>& nbt, std::string& err) {
    if (region_dir == nullptr || region_dir[0] == '\0') {
        err = "region_dir 为空";
        return MC_LIGHT_ERR_ARG;
    }
    const std::size_t dlen = std::strlen(region_dir);
    const bool has_sep = region_dir[dlen - 1] == '/' || region_dir[dlen - 1] == '\\';

    char path[1200];
    const int path_len = std::snprintf(path, sizeof(path), has_sep ? "%sr.%d.%d.mca"
                                                                  : "%s/r.%d.%d.mca",
                                       region_dir, cx >> 5, cz >> 5);
    if (path_len <= 0 || static_cast<std::size_t>(path_len) >= sizeof(path)) {
        err = "region 路径过长";
        return MC_LIGHT_ERR_ARG;
    }

    std::FILE* f = std::fopen(path, "rb");
    if (f == nullptr) {
        err = (errno == ENOENT) ? "region 文件不存在" : "打开 region 文件失败";
        return (errno == ENOENT) ? MC_LIGHT_ERR_NO_CHUNK : MC_LIGHT_ERR_IO;
    }

    int rc = MC_LIGHT_OK;
    do {
        std::uint8_t header[kRegionHeader];
        if (std::fread(header, 1, sizeof(header), f) != sizeof(header)) {
            err = "region 文件小于 8 KiB 头";
            rc = MC_LIGHT_ERR_FORMAT;
            break;
        }
        // 位置表项：3B 扇区偏移（大端）+ 1B 扇区数；0 = 该区块不存在。
        const std::size_t slot =
            (static_cast<std::size_t>(cz & 31) << 5) + static_cast<std::size_t>(cx & 31);
        const std::uint8_t* entry = header + slot * 4u;
        const std::uint32_t sector =
            (static_cast<std::uint32_t>(entry[0]) << 16) |
            (static_cast<std::uint32_t>(entry[1]) << 8) | static_cast<std::uint32_t>(entry[2]);
        if (sector == 0u) {
            err = "区块不在 region 的位置表中";
            rc = MC_LIGHT_ERR_NO_CHUNK;
            break;
        }
        if (std::fseek(f, static_cast<long>(sector) * static_cast<long>(kSector),
                       SEEK_SET) != 0) {
            err = "fseek 到区块扇区失败";
            rc = MC_LIGHT_ERR_IO;
            break;
        }
        std::uint8_t head5[5];
        if (std::fread(head5, 1, sizeof(head5), f) != sizeof(head5)) {
            err = "读取区块头（长度+压缩类型）失败";
            rc = MC_LIGHT_ERR_IO;
            break;
        }
        const std::uint32_t length = read_be32(head5);
        const std::uint8_t comp = head5[4];
        if (length < 1u || static_cast<std::size_t>(length) - 1u > kMaxPayload) {
            err = "区块长度非法/过大";
            rc = MC_LIGHT_ERR_FORMAT;
            break;
        }
        std::vector<std::uint8_t> payload(static_cast<std::size_t>(length) - 1u);
        if (!payload.empty() &&
            std::fread(payload.data(), 1, payload.size(), f) != payload.size()) {
            err = "读取区块 payload 不足（文件被截断？）";
            rc = MC_LIGHT_ERR_IO;
            break;
        }
        const char* derr = nullptr;
        if (!decompress_payload(payload.data(), payload.size(), comp, nbt, derr)) {
            err = (derr != nullptr) ? derr : "解压失败";
            rc = MC_LIGHT_ERR_FORMAT;
            break;
        }
    } while (false);

    std::fclose(f);
    return rc;
}

// ------------------------------------------------------------------ 从 NBT 提光照
// 从 sections[] 提取 SkyLight/BlockLight 进 lc。返回 MC_LIGHT_* 错误码。
int extract_light_from_nbt(mc_light_chunk* lc, mc_nbt_tag* root, std::string& err) {
    mc_nbt_tag* sections = mc_nbt_find(root, "sections");
    const bool direct_sections = sections != nullptr;
    if (!direct_sections) {
        // 兼容旧格式（root.Level.sections）
        mc_nbt_tag* level = mc_nbt_find(root, "Level");
        if (level != nullptr) {
            sections = mc_nbt_find(level, "sections");
        }
    }
    if (sections == nullptr || mc_nbt_type(sections) != MC_NBT_LIST) {
        err = "区块 NBT 缺少 sections 列表";
        return MC_LIGHT_ERR_FORMAT;
    }

    bool valid_sections = direct_sections;
    std::uint32_t seen_sections = 0;
    const std::size_t count = mc_nbt_count(sections);
    for (std::size_t si = 0; si < count; ++si) {
        mc_nbt_tag* sec = mc_nbt_at(sections, si);
        const mc_nbt_tag* y_tag = mc_nbt_find(sec, "Y");
        const std::int64_t y = mc_nbt_get_int(y_tag, INT64_MIN);
        if (y < -5 || y >= MC_LIGHT_SECTIONS - 5) {
            valid_sections = false;
            continue;
        }
        // 线缆段索引 = 存档 section Y + 5（[0]=下方边界段，[1..24]=世界段，[25]=上方边界段）。
        const int section_index = static_cast<int>(y + 5);
        const std::uint32_t bit = 1u << static_cast<unsigned>(section_index);
        if (mc_nbt_type(y_tag) != MC_NBT_BYTE || (seen_sections & bit) != 0u) {
            valid_sections = false;
        }
        seen_sections |= bit;

        // SkyLight
        if (mc_nbt_tag* tag = mc_nbt_find(sec, "SkyLight")) {
            std::size_t n = 0;
            const std::uint8_t* data = mc_nbt_byte_array_data(tag, &n);
            if (data != nullptr && n == MC_LIGHT_SECTION_BYTES) {
                std::memcpy(lc->sky[section_index], data, MC_LIGHT_SECTION_BYTES);
                lc->sky_mask |= bit;
            } else {
                ++lc->malformed;
            }
        }
        // BlockLight
        if (mc_nbt_tag* tag = mc_nbt_find(sec, "BlockLight")) {
            std::size_t n = 0;
            const std::uint8_t* data = mc_nbt_byte_array_data(tag, &n);
            if (data != nullptr && n == MC_LIGHT_SECTION_BYTES) {
                std::memcpy(lc->block[section_index], data, MC_LIGHT_SECTION_BYTES);
                lc->block_mask |= bit;
            } else {
                ++lc->malformed;
            }
        }
    }

    const mc_nbt_tag* lit = mc_nbt_find(root, "isLightOn");
    const auto lit_value = mc_nbt_get_int(lit, -1);
    if (lit_value == 0) {
        lc->flags |= MC_LIGHT_SAVE_UNLIT;
    } else if (mc_nbt_type(lit) != MC_NBT_BYTE || lit_value != 1) {
        lc->flags |= MC_LIGHT_SAVE_STALE;
    } else if (valid_sections && lc->malformed == 0 &&
               (lc->sky_mask | lc->block_mask) != 0u) {
        const auto matches_int = [root](const char* name, int expected) {
            const mc_nbt_tag* tag = mc_nbt_find(root, name);
            return mc_nbt_type(tag) == MC_NBT_INT && mc_nbt_get_int(tag, 0) == expected;
        };
        const char* status = mc_nbt_get_string(mc_nbt_find(root, "Status"));
        if (status != nullptr && std::strcmp(status, "minecraft:full") == 0 &&
            matches_int("DataVersion", MC_WS_DEFAULT_DATA_VERSION) &&
            matches_int("xPos", lc->cx) && matches_int("zPos", lc->cz) &&
            matches_int("yPos", MC_LIGHT_MIN_Y / 16) &&
            mc_nbt_find(root, "starlight.light_version") == nullptr) {
            lc->flags |= MC_LIGHT_SAVE_AUTHORITATIVE;
        }
    }
    return MC_LIGHT_OK;
}

// ============================================================================
//  计算传播（BFS）
// ============================================================================
struct light_arrays {
    std::vector<std::uint8_t> profiles;
    std::array<std::int16_t, kDomW * kDomW> source_floor;
    std::vector<std::uint8_t> sky;
    std::vector<std::uint8_t> block;
    std::uint16_t resident = 0;
    bool block_only = false;
    // The padded store spans -64..319. In both 0..255 worlds no light may
    // travel through the unused slices, even when the world has a sky.
    int bottom = 0, ceiling = kDomH;
    bool neighbor_read_failed = false;
};

// 仅缓存纯光照传播结果。每次仍重新读取完整邻域，不能依赖写入通知或哈希判定命中。
namespace relight {
constexpr int kColumns = kDomW * kDomW;
constexpr int kMaxUnique = 192;
using Column = std::array<std::uint8_t, kDomH>;
using Indices = std::array<std::uint8_t, kColumns>;
struct Entry {
    int cx, cz;
    std::array<std::int16_t, kColumns> floors;
    Indices inputs, sky, block;
    std::array<Column, kMaxUnique> columns;

    bool matches(const light_arrays& b) const noexcept {
        if (floors != b.source_floor) return false;
        for (int i = 0; i < kColumns; ++i) {
            if (std::memcmp(columns[inputs[i]].data(), b.profiles.data() + i * kDomH, kDomH)) return false;
        }
        return true;
    }

    void restore(light_arrays& b) const noexcept {
        for (int i = 0; i < kColumns; ++i) {
            std::memcpy(b.sky.data() + i * kDomH, columns[sky[i]].data(), kDomH);
            std::memcpy(b.block.data() + i * kDomH, columns[block[i]].data(), kDomH);
        }
    }

    // 三层独立编码，共享容量上限。字典满时丢弃候选，绝不截断光照结果。
    bool encode(const light_arrays& b) noexcept {
        floors = b.source_floor;
        int used = 0;
        const auto pack = [&](const std::uint8_t* data, Indices& out) {
            const int first = used;
            // 小字典直接比较；大字典用临时桶缩小候选范围，冲突仍逐字节验证。
            constexpr int threshold = 8;
            std::array<std::uint8_t, 256> heads{};
            std::array<std::uint8_t, kMaxUnique> links;
            static_assert(kMaxUnique < 256 && kDomH % 32 == 0);
            const auto bucket = [](const std::uint8_t* p) {
                std::uint64_t a = 0, b0 = 0, c = 0, d = 0;
                constexpr std::uint64_t prime = 0x9e3779b185ebca87ULL;
                for (int n = 0; n < kDomH; n += 32) {
                    std::uint64_t v[4];
                    std::memcpy(v, p + n, sizeof(v));
                    a = (a ^ v[0]) * prime;
                    b0 = (b0 ^ v[1]) * prime;
                    c = (c ^ v[2]) * prime;
                    d = (d ^ v[3]) * prime;
                }
                const auto mix = ((a * prime + b0) * prime + c) * prime + d;
                return static_cast<std::uint8_t>(((mix ^ (mix >> 32)) * prime) >> 56);
            };
            const auto insert = [&](int j, std::uint8_t h) {
                links[j] = heads[h];
                heads[h] = static_cast<std::uint8_t>(j + 1);
            };
            for (int i = 0; i < kColumns; ++i, data += kDomH) {
                if (i && !std::memcmp(columns[out[i - 1]].data(), data, kDomH)) {
                    out[i] = out[i - 1];
                    continue;
                }
                int j = first;
                std::uint8_t h = 0;
                if (used - first < threshold) {
                    while (j < used && std::memcmp(columns[j].data(), data, kDomH)) ++j;
                } else {
                    h = bucket(data);
                    auto id = heads[h];
                    while (id && std::memcmp(columns[id - 1].data(), data, kDomH)) id = links[id - 1];
                    j = id ? id - 1 : used;
                }
                if (j == used) {
                    if (used == kMaxUnique) return false;
                    std::memcpy(columns[used++].data(), data, kDomH);
                    if (used - first == threshold) {
                        for (int k = first; k < used; ++k) insert(k, bucket(columns[k].data()));
                    } else if (used - first > threshold) {
                        insert(j, h);
                    }
                }
                out[i] = static_cast<std::uint8_t>(j);
            }
            return true;
        };
        return pack(b.profiles.data(), inputs) && pack(b.sky.data(), sky) && pack(b.block.data(), block);
    }
};

// 进程共享有界 FIFO，不随工作线程数增加；争用时直接重算，不等待其他域。
struct Cache {
    std::atomic_flag busy = ATOMIC_FLAG_INIT;
    std::array<std::unique_ptr<Entry>, 48> slots{};
    std::size_t next = 0;
};
static_assert(sizeof(Cache) + 49 * sizeof(Entry) <= 4u * 1024u * 1024u);
Cache cache;
struct Release {
    ~Release() { cache.busy.clear(std::memory_order_release); }
};

bool restore(light_arrays& b, int cx, int cz) noexcept {
    if (b.neighbor_read_failed || cache.busy.test_and_set(std::memory_order_acquire)) return false;
    Release release;
    for (const auto& slot : cache.slots) {
        if (slot && slot->cx == cx && slot->cz == cz && slot->matches(b)) {
            slot->restore(b);
            return true;
        }
    }
    return false;
}

void remember(const light_arrays& b, int cx, int cz) noexcept {
    if (b.neighbor_read_failed || cache.busy.test_and_set(std::memory_order_acquire)) return;
    Release release;
    std::unique_ptr<Entry> entry(new (std::nothrow) Entry);
    if (!entry || !entry->encode(b)) return;
    entry->cx = cx;
    entry->cz = cz;
    cache.slots[cache.next] = std::move(entry);
    cache.next = (cache.next + 1) % cache.slots.size();
}
} // namespace relight

void resize_arrays(light_arrays& buf) {
    if (buf.profiles.size() != static_cast<std::size_t>(kDomCells)) {
        buf.profiles.resize(kDomCells);
        buf.sky.resize(kDomCells);
        buf.block.resize(kDomCells);
    }
}

std::vector<std::uint32_t>& build_queue() {
    static thread_local std::vector<std::uint32_t> queue;
    queue.clear();
    return queue;
}

light_arrays& thread_buf() {
    static thread_local light_arrays buf;
    return buf;
}

// Both layers spend at least one level crossing every ordinary edge.
template<typename Enqueue>
void propagate_node(const std::uint8_t* profiles, std::uint8_t* levels, int index,
                    Enqueue&& enqueue) {
    const int from_level = levels[index];
    if (from_level <= 1) {
        return;
    }
    const int dy = index % kDomH;
    const int dx = (index / kDomH) % kDomW;
    const int dz = index / kDomPlane;
    visit_neighbors(dx, dy, dz, index, [&](int to, int, int, int, optical::Direction direction) {
        const int new_level = spread_light(profiles[index], profiles[to], direction, from_level, levels[to]);
        if (new_level > 0) {
            levels[to] = static_cast<std::uint8_t>(new_level);
            if (new_level > 1) {
                enqueue(to);
            }
        }
    });
}

void bfs_propagate(const std::uint8_t* profiles, std::uint8_t* levels,
                   std::vector<std::uint32_t>& queue) {
    for (std::size_t head = 0; head < queue.size(); ++head) {
        propagate_node(profiles, levels, static_cast<int>(queue[head]), [&](int neighbor) {
            queue.push_back(static_cast<std::uint32_t>(neighbor));
        });
    }
}

// 把域结果按 16×16×16 打包进 lc 的某个世界段（section_index 1..24）。
// 域布局 index = (dz*kDomW+dx)*384+dy：对固定 (lx,lz)，dy 连续；因此按行取两个相邻
// 半字节拼一个字节，避免逐格读改写。
void pack_levels(mc_light_chunk* lc, int section_index, const std::uint8_t* sky_level,
                 const std::uint8_t* block_level) {
    const int dy0 = (section_index - 1) * 16;
    std::uint8_t* sky_dst = lc->sky[section_index];
    std::uint8_t* block_dst = lc->block[section_index];
    for (int ly = 0; ly < 16; ++ly) {
        for (int lz = 0; lz < 16; ++lz) {
            const int di = dom_index(kHalo, dy0 + ly, kHalo + lz);
            const int row = ((ly * 16) + lz) * 8;          // 该行的 8 个目标字节
            for (int pair = 0; pair < 8; ++pair) {
                const int a = di + pair * 2 * kDomH;     // lx = 2*pair
                const int b = a + kDomH;                 // lx = 2*pair+1
                sky_dst[row + pair] = static_cast<std::uint8_t>(
                    (sky_level[a] & 0x0Fu) | ((sky_level[b] & 0x0Fu) << 4));
                block_dst[row + pair] = static_cast<std::uint8_t>(
                    (block_level[a] & 0x0Fu) | ((block_level[b] & 0x0Fu) << 4));
            }
        }
    }
}

using has_chunk_fn = int (*)(void* ctx, int cx, int cz);
// 取某区块某段（section = (world_y+64)/16，0..23）的 u16 stateId 首地址；
// nullptr = 该段未分配（全 air）或区块未装载（调用方用 has_chunk 区分）。
using section_fn = const std::uint16_t* (*)(void* ctx, int cx, int cz, int section);

std::uint16_t resident_mask(has_chunk_fn has_chunk, void* ctx, int cx, int cz) {
    std::uint16_t mask = 0;
    for (int z = 0; z < 3; ++z) {
        for (int x = 0; x < 3; ++x) {
            if (has_chunk(ctx, cx + x - 1, cz + z - 1) != 0) {
                mask |= static_cast<std::uint16_t>(1u << (z * 3 + x));
            }
        }
    }
    return mask;
}

constexpr int chunk_grid_index(int col) noexcept {
    return col < kHalo ? 0 : (col < kHalo + kChunkWidth ? 1 : 2);
}

constexpr int distance_to_chunk(int col) noexcept {
    return std::max({kHalo - col, col - (kHalo + kChunkWidth - 1), 0});
}

// 直射天光已经达到 15，不可能被邻居再提高。只遍历它与非直射区域的交界；
// 先初始化世界顶层，防止部分透光的顶格覆盖从相邻列传入的更亮结果。
void seed_sky_frontier(light_arrays& b, std::vector<std::uint32_t>& queue) {
    const auto* floors = b.source_floor.data();
    const auto* profiles = b.profiles.data();
    auto* sky = b.sky.data();
    for (int c = 0; c < kDomW * kDomW; ++c) {
        if (floors[c] != b.ceiling) continue;
        const int top = c * kDomH + b.ceiling - 1;
        sky[top] = static_cast<std::uint8_t>(sky_from_above(profiles[top]));
        if (sky[top] > 1) queue.push_back(static_cast<std::uint32_t>(top));
    }
    const auto emit = [&](int from, int to, optical::Direction dir) {
        const int level = spread_light(profiles[from], profiles[to], dir, 15, sky[to]);
        if (level <= 0) return;
        sky[to] = static_cast<std::uint8_t>(level);
        if (level > 1) queue.push_back(static_cast<std::uint32_t>(to));
    };
    for (int z = 0; z < kDomW; ++z) {
        for (int x = 0; x < kDomW; ++x) {
            const int c = z * kDomW + x;
            const int lo = floors[c];
            if (lo < 0 || lo == b.ceiling) continue;
            const int base = c * kDomH;
            const auto side = [&](int offset, optical::Direction dir) {
                const int hi = floors[c + offset];
                for (int y = lo; y < hi; ++y) {
                    emit(base + y, base + y + offset * kDomH, dir);
                }
            };
            if (x > 0) side(-1, optical::West);
            if (x + 1 < kDomW) side(1, optical::East);
            if (z > 0) side(-kDomW, optical::North);
            if (z + 1 < kDomW) side(kDomW, optical::South);
            if (lo > 0) emit(base + lo, base + lo - 1, optical::Down);
        }
    }
}

// Fill the same domain for full calculations and cached incremental updates.
// A positive path spends at least one level per horizontal step, so a column
// more than 14 horizontal steps from the target cannot contribute to it.
struct ChunkSections {
    mc::store_detail::LightChunkSnapshot snapshot;
    const std::uint16_t* sections[MC_LIGHT_WORLD_SECTIONS]{};
    int last_section = -1;
    bool present = false;
    bool resident = false;
};

// No light can spread across a complete opaque plane. If every participating
// column has the same top, all cells above it have the air optical profile and
// no emitter exists anywhere, both layers are known without a flood fill.
// This also covers entirely empty domains. Reject partial roofs, translucent
// blocks and directional shapes. Dense terrain uses the regular path directly.
int uniform_sky_floor(const ChunkSections (&chunks)[3][3]) noexcept {
    int common = -1;
    for (const auto& row : chunks) {
        for (const auto& chunk : row) {
            if (!chunk.present) continue;
            if (chunk.last_section > 3) return -1;
            int floor = 0;
            const auto read = [&](const std::uint16_t& cell) {
                const auto state = chunk.resident
                    ? std::atomic_ref<const std::uint16_t>(cell).load(std::memory_order_relaxed)
                    : cell;
                return optical::profile_for_state(state);
            };
            for (int si = chunk.last_section; si >= 0; --si) {
                const auto* section = chunk.sections[si];
                if (!section) continue;
                for (int ly = 15; ly >= 0; --ly) {
                    const auto* layer = section + ly * 256;
                    if (floor) {
                        for (int i = 0; i < 256; ++i)
                            if (optical::emission(read(layer[i]))) return -1;
                        continue;
                    }
                    const auto first = read(layer[0]);
                    if (first == optical::kAirProfile) {
                        for (int i = 1; i < 256; ++i)
                            if (read(layer[i]) != optical::kAirProfile) return -1;
                    } else {
                        if (optical::opacity(first) < 15 || optical::emission(first)) return -1;
                        for (int i = 1; i < 256; ++i) {
                            const auto profile = read(layer[i]);
                            if (optical::opacity(profile) < 15 || optical::emission(profile))
                                return -1;
                        }
                        floor = 1 + si * 16 + ly;
                    }
                }
            }
            if (common != -1 && floor != common) return -1;
            common = floor;
        }
    }
    return common;
}

int fill_domain(light_arrays& b, section_fn section_ptr, has_chunk_fn has_chunk, void* ctx,
                int cx, int cz, const mc_chunk_store* store = nullptr, bool frontier = false,
                int* uniform = nullptr) {
    if (section_ptr == nullptr || has_chunk == nullptr) {
        return MC_LIGHT_ERR_ARG;
    }
    const int dimension = store ? mc_store_dimension(store) : 0;
    b.block_only = dimension == 1;
    const bool short_world = dimension == 1 || dimension == 2;
    b.bottom = short_world ? 64 : 0;
    b.ceiling = short_world ? 320 : kDomH;
    const int first_section = b.bottom / 16;
    const int end_section = b.ceiling / 16;
    b.resident = resident_mask(has_chunk, ctx, cx, cz);
    b.neighbor_read_failed = false;
    if ((b.resident & (1u << 4)) == 0) {
        return MC_LIGHT_ERR_NO_CHUNK;
    }

    // The target must be resident. Neighbors can borrow resident sections or
    // own a transient Anvil decode, with no generation or store publication.
    ChunkSections chunks[3][3];
    for (int czz = 0; czz < 3; ++czz) {
        for (int cxx = 0; cxx < 3; ++cxx) {
            auto& source = chunks[czz][cxx];
            const auto bit = static_cast<std::uint16_t>(1u << (czz * 3 + cxx));
            source.present = (b.resident & bit) != 0;
            const int wx = cx + cxx - 1;
            const int wz = cz + czz - 1;
            if (store != nullptr && !source.present) {
                char error[256]{};
                const int rc = mc::store_detail::snapshot_light_chunk(
                    store, wx, wz, source.snapshot, error, sizeof(error));
                if (rc == MC_STORE_CHUNK_ERROR) {
                    // Keep using the center and other available neighbors.
                    b.neighbor_read_failed = true;
                    static std::once_flag neighbor_error;
                    std::call_once(neighbor_error, [&] {
                        std::fprintf(stderr, "[light] ignoring unreadable neighbor (%d,%d): %s\n",
                                     wx, wz, error);
                    });
                }
                source.present = rc == MC_STORE_CHUNK_LOADED;
                if (source.snapshot.resident()) {
                    b.resident |= bit;
                }
                for (int si = 0; si < MC_LIGHT_WORLD_SECTIONS; ++si) {
                    source.sections[si] = source.snapshot.section(si);
                }
            } else if (source.present) {
                for (int si = 0; si < MC_LIGHT_WORLD_SECTIONS; ++si) {
                    source.sections[si] = section_ptr(ctx, wx, wz, si);
                }
            }
            source.resident = store != nullptr && (b.resident & bit) != 0;
            for (int si = 0; si < MC_LIGHT_WORLD_SECTIONS; ++si) {
                if (source.sections[si] != nullptr) {
                    source.last_section = si;
                }
            }
        }
    }
    // Incremental light domains still need every profile, even on a flat world.
    if (uniform && !b.neighbor_read_failed && (*uniform = uniform_sky_floor(chunks)) >= 0) {
        *uniform = b.block_only ? kDomH : (std::max)(*uniform, b.bottom);
        return MC_LIGHT_OK;
    }
    resize_arrays(b);
    // 方块光种子按列序收集，与传播的格子布局一致。
    auto* profiles = b.profiles.data();
    auto* block = b.block.data();
    auto* sky = b.sky.data();
    std::memset(block, 0, kDomCells);
    if (b.block_only) std::memset(sky, 0, kDomCells);
    auto& queue = build_queue();
    for (int dz = 0; dz < kDomW; ++dz) {
        const int czz = chunk_grid_index(dz);
        for (int dx = 0; dx < kDomW; ++dx) {
            const int cxx = chunk_grid_index(dx);
            const int column = dz * kDomW + dx;
            const int col = column * kDomH;
            const auto& source = chunks[czz][cxx];
            if (!source.present || distance_to_chunk(dx) + distance_to_chunk(dz) > kHalo) {
                std::memset(profiles + col, optical::kUnavailableProfile, kDomH);
                std::memset(sky + col, 0, kDomH);
                b.source_floor[column] = -1;
                continue;
            }
            // Outside the actual world height light cannot travel around a
            // wall through otherwise unused negative or upper store cells.
            if (short_world) {
                std::memset(profiles + col, optical::kUnavailableProfile, 64);
                std::memset(profiles + col + 64, optical::kAirProfile, 256);
                std::memset(profiles + col + 320, optical::kUnavailableProfile, 64);
            } else {
                std::memset(profiles + col, optical::kAirProfile, kDomH);
            }
            const int local = (((dz - kHalo) & 15) * 16) + ((dx - kHalo) & 15);
            int lo = b.bottom;
            for (int si = first_section; si < end_section && si <= source.last_section; ++si) {
                const auto* section = source.sections[si];
                if (section == nullptr) {
                    continue;
                }
                for (int ly = 0; ly < 16; ++ly) {
                    const auto& cell = section[ly * 256 + local];
                    const std::uint16_t state = source.resident
                        ? std::atomic_ref<const std::uint16_t>(cell).load(std::memory_order_relaxed)
                        : cell;
                    const auto profile = optical::profile_for_state(state);
                    const int dy = si * 16 + ly;
                    const int i = col + dy;
                    profiles[i] = profile;
                    // A full upper face or nonzero opacity closes its incoming edge even
                    // when the next section above is entirely air. Otherwise test the
                    // other vertical edge with the already-read voxel below.
                    if (!b.block_only) {
                        if (direct_sky_stops(optical::kAirProfile, profile)) {
                            lo = dy + 1;
                        } else if (dy > lo && optical::occludes(profile, profiles[i - 1], optical::Down)) {
                            lo = dy;
                        }
                    }
                    const auto emission = optical::emission(profile);
                    block[i] = emission;
                    if (emission > 1) {
                        queue.push_back(static_cast<std::uint32_t>(i));
                    }
                }
            }
            if (b.block_only) {
                b.source_floor[column] = -1;
                continue;
            }
            b.source_floor[column] = static_cast<std::int16_t>(lo);
            std::memset(sky + col, 0, lo);
            std::memset(sky + col + lo, 15, kDomH - lo);
        }
    }
    if (b.block_only) {
        bfs_propagate(profiles, block, queue);
        return MC_LIGHT_OK;
    }
    if (frontier && relight::restore(b, cx, cz)) return MC_LIGHT_OK;
    bfs_propagate(profiles, block, queue);

    queue.clear();
    if (frontier) {
        seed_sky_frontier(b, queue);
        bfs_propagate(profiles, sky, queue);
        relight::remember(b, cx, cz);
        return MC_LIGHT_OK;
    }
    const auto* floors = b.source_floor.data();
    for (int dz = 0; dz < kDomW; ++dz) {
        for (int dx = 0; dx < kDomW; ++dx) {
            const int column = dz * kDomW + dx;
            const int lo = floors[column];
            if (lo < 0) {
                continue;
            }
            const int col = column * kDomH;
            if (lo == b.ceiling) {
                const int top = col + b.ceiling - 1;
                sky[top] = static_cast<std::uint8_t>(sky_from_above(profiles[top]));
                if (sky[top] > 1) {
                    queue.push_back(static_cast<std::uint32_t>(top));
                }
                continue;
            }
            const int hi = std::max({lo,
                                     dx > 0 ? floors[column - 1] : -1,
                                     dx + 1 < kDomW ? floors[column + 1] : -1,
                                     dz > 0 ? floors[column - kDomW] : -1,
                                     dz + 1 < kDomW ? floors[column + kDomW] : -1});
            // A uniform-height translucent roof still receives light from the lowest
            // direct source. Skip that queue entry when it has no open downward edge.
            if (lo == hi && lo > 0 && spread_light(profiles[col + lo], profiles[col + lo - 1],
                                                     optical::Down, 15, 0) > 0) {
                queue.push_back(static_cast<std::uint32_t>(col + lo));
            }
            for (int dy = lo; dy < hi; ++dy) {
                queue.push_back(static_cast<std::uint32_t>(col + dy));
            }
        }
    }
    bfs_propagate(profiles, sky, queue);

    return MC_LIGHT_OK;
}

// 把域结果打包进 lc：24 个世界段 + 2 个边界派生段（与 mc_light_compute 一致）。
void pack_domain(mc_light_chunk* lc, const light_arrays& b, int uniform = -1) {
    if (uniform >= 0) {
        static_assert(MC_LIGHT_SECTION_BYTES == 16 * 128);
        const auto dark = static_cast<std::size_t>(uniform) * 128;
        auto* data = reinterpret_cast<unsigned char*>(&lc->sky) + MC_LIGHT_SECTION_BYTES;
        std::memset(data, 0, dark);
        std::memset(data + dark, 255, MC_LIGHT_WORLD_SECTIONS * MC_LIGHT_SECTION_BYTES - dark);
        std::memset(lc->block, 0, sizeof(lc->block));
    } else {
        for (int si = 1; si <= MC_LIGHT_WORLD_SECTIONS; ++si) {
            pack_levels(lc, si, b.sky.data(), b.block.data());
        }
    }
    // 边界段派生值：下方全 0；上方 sky 全 15 / block 全 0。
    std::memset(lc->sky[0], 0, MC_LIGHT_SECTION_BYTES);
    std::memset(lc->block[0], 0, MC_LIGHT_SECTION_BYTES);
    std::memset(lc->sky[MC_LIGHT_SECTIONS - 1], b.block_only ? 0 : 0xFF, MC_LIGHT_SECTION_BYTES);
    std::memset(lc->block[MC_LIGHT_SECTIONS - 1], 0, MC_LIGHT_SECTION_BYTES);

    lc->sky_mask = kAllSections;
    lc->block_mask = kAllSections;
    lc->flags = MC_LIGHT_HAS_SKY | MC_LIGHT_HAS_BLOCK | MC_LIGHT_ALL_SKY |
                MC_LIGHT_ALL_BLOCK | MC_LIGHT_COMPUTED;
    lc->malformed = 0;
    lc->neighbor_read_failed = b.neighbor_read_failed;
}

// 全量计算（域 -> 打包）。
int compute_impl(mc_light_chunk* lc, section_fn section_ptr, has_chunk_fn has_chunk,
                 void* ctx, int cx, int cz, const mc_chunk_store* store = nullptr) {
    if (lc == nullptr) {
        return MC_LIGHT_ERR_ARG;
    }
    const auto t0 = std::chrono::steady_clock::now();
    light_arrays& b = thread_buf();
    int uniform = -1;
    const int rc = fill_domain(b, section_ptr, has_chunk, ctx, cx, cz, store, false, &uniform);
    if (rc != MC_LIGHT_OK) {
        clear_handle(lc);
        lc->cx = cx;
        lc->cz = cz;
        return rc;
    }
    // Packing overwrites all 26 sky and block sections and their masks.
    lc->cx = cx;
    lc->cz = cz;
    pack_domain(lc, b, uniform);
    const auto t1 = std::chrono::steady_clock::now();
    lc->computed_ns = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count());
    return MC_LIGHT_OK;
}

// store 适配器（compute_impl 的回调）
const std::uint16_t* store_section(void* ctx, int cx, int cz, int section) {
    return mc_store_section_ptr(static_cast<const mc_chunk_store*>(ctx), cx, cz, section);
}
int store_has(void* ctx, int cx, int cz) {
    return mc_store_has_chunk(static_cast<const mc_chunk_store*>(ctx), cx, cz);
}

// ------------------------------------------------------------------ 自检场景
// 纯内存 16×16×384 世界（只装载 chunk (0,0)），布局按段：world[section*4096 + idx]，
// idx = (ly*16 + lz)*16 + lx（与 store 段内布局一致）。
std::vector<std::uint16_t>& selftest_world() {
    static thread_local std::vector<std::uint16_t> world;
    if (world.size() != static_cast<std::size_t>(MC_LIGHT_WORLD_SECTIONS * 4096)) {
        world.assign(static_cast<std::size_t>(MC_LIGHT_WORLD_SECTIONS * 4096), 0);
    }
    return world;
}
int selftest_index(int x, int y, int z) {
    return (((y + 64) >> 4) * 4096) + ((((y + 64) & 15) * 16 + z) * 16 + x);
}
const std::uint16_t* selftest_section(void* /*ctx*/, int cx, int cz, int section) {
    if (cx != 0 || cz != 0 || section < 0 || section >= MC_LIGHT_WORLD_SECTIONS) {
        return nullptr;
    }
    return selftest_world().data() + static_cast<std::size_t>(section) * 4096;
}
int selftest_has(void* /*ctx*/, int cx, int cz) { return (cx == 0 && cz == 0) ? 1 : 0; }

int selftest_fail(char* msg, std::size_t cap, const char* what, long long got,
                  long long want) {
    if (msg != nullptr && cap > 0) {
        std::snprintf(msg, cap, "selftest FAIL: %s got=%lld want=%lld", what, got, want);
    }
    return MC_LIGHT_ERR_INTERNAL;
}

} // namespace

// ============================================================================
//  增量光照缓存 44×44×384 域的光学配置和光值。单格提交改变列种子或传播边时，
//  先移除旧光，再从保留的边界和光源扩散。缓存光学配置或邻居常驻状态失配时，
//  调用方重新构建。tick 线程独占增量队列，Debug 构建也开启本段优化。
// ============================================================================
struct mc_light_domain {
    int cx = INT32_MIN;
    int cz = INT32_MIN;
    bool valid = false;
    light_arrays a;                 // 44×44×384 domain with a 14-block halo
    std::uint64_t full_ns = 0;      // 最近一次全量 build 耗时
    std::uint64_t inc_ns = 0;       // 最近一次增量 apply 耗时
    std::uint32_t inc_count = 0;    // 累计增量次数
};

#if defined(_MSC_VER)
#pragma optimize("", on)
#endif

namespace {

// Bounded scratch storage for removal and re-addition. Overflow requests a full rebuild.
constexpr std::size_t kIncQueueCap = static_cast<std::size_t>(kDomCells) * 2u;

struct IncQueue {
    IncQueue() = default;
    ~IncQueue() { std::free(data); }
    IncQueue(const IncQueue&) = delete;
    IncQueue& operator=(const IncQueue&) = delete;

    std::uint32_t* data = nullptr;
    std::size_t cap = 0;
    std::size_t len = 0;
    bool overflow = false;
};

IncQueue& inc_queue(bool removal) {
    static thread_local IncQueue queues[2];
    return queues[removal ? 0 : 1];
}

bool grow_inc_queue(IncQueue& q) noexcept {
    constexpr std::size_t kInitialCapacity = 2048;
    if (q.cap == kIncQueueCap) {
        return false;
    }
    const auto capacity = q.cap == 0 ? kInitialCapacity : std::min(q.cap * 2, kIncQueueCap);
    auto* data = static_cast<std::uint32_t*>(std::realloc(q.data, capacity * sizeof(std::uint32_t)));
    if (data == nullptr) {
        return false;
    }
    q.data = data;
    q.cap = capacity;
    return true;
}

inline void inc_push(IncQueue& q, int ni) noexcept {
    if (ni < 0 || q.overflow) {
        return;
    }
    if (q.len == q.cap && !grow_inc_queue(q)) {
        q.overflow = true;
        return;
    }
    q.data[q.len++] = static_cast<std::uint32_t>(ni);
}

} // namespace

extern "C" {

mc_light_domain* mc_light_domain_create(void) {
    auto* d = new (std::nothrow) mc_light_domain();
    if (d == nullptr) {
        return nullptr;
    }
    resize_arrays(d->a);
    return d;
}

void mc_light_domain_destroy(mc_light_domain* d) { delete d; }

int mc_light_domain_build(mc_light_domain* d, struct mc_chunk_store* store, int cx, int cz) {
    if (d == nullptr || store == nullptr) {
        return MC_LIGHT_ERR_ARG;
    }
    const auto t0 = std::chrono::steady_clock::now();
    d->valid = false;
    d->cx = cx;
    d->cz = cz;
    static const bool lite = [] {
        const char* value = std::getenv("ASTRIUM_LITE");
        return value && std::strcmp(value, "1") == 0;
    }();
    const int rc = fill_domain(d->a, &store_section, &store_has, store, cx, cz, store, lite);
    if (rc != MC_LIGHT_OK) {
        return rc;
    }
    d->valid = true;
    const auto t1 = std::chrono::steady_clock::now();
    d->full_ns = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count());
    return MC_LIGHT_OK;
}

int mc_light_domain_chunk(const mc_light_domain* d, int* cx, int* cz) {
    if (d == nullptr) {
        return 0;
    }
    if (cx != nullptr) {
        *cx = d->valid ? d->cx : INT32_MIN;
    }
    if (cz != nullptr) {
        *cz = d->valid ? d->cz : INT32_MIN;
    }
    return d->valid ? 1 : 0;
}

int mc_light_domain_get(const mc_light_domain* d, int x, int y, int z, int* out_sky,
                        int* out_block) {
    if (d == nullptr || !d->valid || y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return -1;
    }
    if ((x >> 4) != d->cx || (z >> 4) != d->cz) {
        return -1;
    }
    const int dx = (x & 15) + kHalo;
    const int dz = (z & 15) + kHalo;
    const int dy = y - MC_LIGHT_MIN_Y;
    const int i = dom_index(dx, dy, dz);
    if (out_sky != nullptr) {
        *out_sky = d->a.sky[static_cast<std::size_t>(i)];
    }
    if (out_block != nullptr) {
        *out_block = d->a.block[static_cast<std::size_t>(i)];
    }
    return 0;
}

// ---------------------------------------------------------------------------
//  Incremental removal and re-addition share the full solver's edge rules.
//  Removal conservatively follows lower light levels, then restores independent
//  sources and re-adds from surviving neighbors. Sky level 15 is a direct source.
// ---------------------------------------------------------------------------
namespace {

inline std::uint32_t pack_cell(int dx, int dy, int dz, int lvl) noexcept {
    return static_cast<std::uint32_t>(dy) | (static_cast<std::uint32_t>(dz) << 9U) |
           (static_cast<std::uint32_t>(dx) << 15U) |
           (static_cast<std::uint32_t>(lvl) << 21U);
}

void reset_queues(IncQueue& remove, IncQueue& add) noexcept {
    remove.len = add.len = 0;
    remove.overflow = add.overflow = false;
}

// Only the two vertical edges touching an edited voxel can change the source floor.
int updated_source_floor(const std::uint8_t* column, int dy, int previous_floor,
                         int bottom, int ceiling) noexcept {
    const auto above = dy + 1 < ceiling ? column[dy + 1] : optical::kAirProfile;
    if (dy + 1 >= previous_floor && direct_sky_stops(above, column[dy])) {
        return dy + 1;
    }
    if (dy + 1 >= previous_floor && dy > bottom && direct_sky_stops(column[dy], column[dy - 1])) {
        return dy;
    }
    if (previous_floor > dy + 1 || previous_floor < dy) {
        return previous_floor;
    }
    for (int upper = dy - 1; upper > bottom; --upper) {
        if (direct_sky_stops(column[upper], column[upper - 1])) {
            return upper;
        }
    }
    return bottom;
}

bool sky_properties_differ(std::uint8_t older, std::uint8_t newer) noexcept {
    return optical::opacity(older) != optical::opacity(newer) ||
           std::memcmp(optical::kProfiles[older] + 1, optical::kProfiles[newer] + 1, 6) != 0;
}

extern "C++" {
template<bool Sky>
void inc_remove_bfs(std::uint8_t* levels, IncQueue& remove, IncQueue& add,
                    const std::uint8_t* profiles, const std::int16_t* source_floor, int ceiling) noexcept {
    for (std::size_t head = 0; head < remove.len; ++head) {
        const std::uint32_t packed = remove.data[head];
        const int old_level = static_cast<int>(packed >> 21U);
        const int dx = static_cast<int>((packed >> 15U) & 0x3FU);
        const int dz = static_cast<int>((packed >> 9U) & 0x3FU);
        const int dy = static_cast<int>(packed & 0x1FFU);
        visit_neighbors(dx, dy, dz, dom_index(dx, dy, dz),
                        [&](int index, int nx, int ny, int nz, optical::Direction) {
            const int neighbor_level = levels[index];
            if (neighbor_level == 0) {
                return;
            }
            if (neighbor_level < old_level) {
                levels[index] = 0;
                inc_push(remove, static_cast<int>(pack_cell(nx, ny, nz, neighbor_level)));
                if constexpr (Sky) {
                    if (ny == ceiling - 1 && source_floor[nz * kDomW + nx] == ceiling) {
                        inc_push(add, index);
                    }
                } else if (optical::emission(profiles[index]) != 0) {
                    inc_push(add, index);
                }
            } else if (neighbor_level > 1) {
                inc_push(add, index);
            }
        });
    }
}
} // extern "C++"

void inc_add_bfs(std::uint8_t* levels, const std::uint8_t* profiles, IncQueue& add) noexcept {
    for (std::size_t head = 0; head < add.len; ++head) {
        propagate_node(profiles, levels, static_cast<int>(add.data[head]), [&](int neighbor) {
            inc_push(add, neighbor);
        });
    }
}

void queue_neighbors(const std::uint8_t* levels, IncQueue& add,
                     int dx, int dy, int dz, int index) noexcept {
    if (levels[index] > 1) {
        inc_push(add, index);
    }
    visit_neighbors(dx, dy, dz, index, [&](int neighbor, int, int, int, optical::Direction) {
        if (levels[neighbor] > 1) {
            inc_push(add, neighbor);
        }
    });
}

} // namespace

int mc_light_domain_apply_change(mc_light_domain* d, struct mc_chunk_store* store,
                                 int x, int y, int z, uint32_t old_state, uint32_t new_state,
                                 uint64_t* out_ns) {
    if (d == nullptr || !d->valid || store == nullptr || y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return MC_LIGHT_ERR_ARG;
    }
    if ((x >> 4) != d->cx || (z >> 4) != d->cz) {
        return MC_LIGHT_ERR_ARG;
    }
    const auto t0 = std::chrono::steady_clock::now();
    light_arrays& b = d->a;
    if (y - MC_LIGHT_MIN_Y < b.bottom || y - MC_LIGHT_MIN_Y >= b.ceiling) return MC_LIGHT_ERR_ARG;
    std::uint8_t* sky_l = b.sky.data();
    std::uint8_t* block_l = b.block.data();
    auto* profiles = b.profiles.data();
    if (b.neighbor_read_failed || resident_mask(&store_has, store, d->cx, d->cz) != b.resident) {
        return MC_LIGHT_ERR_NO_CHUNK;
    }
    const int dx = (x & 15) + kHalo;
    const int dz = (z & 15) + kHalo;
    const int ddy = y - MC_LIGHT_MIN_Y;
    const int idx = dom_index(dx, ddy, dz);
    const int col_base = (dz * kDomW + dx) * kDomH;

    const auto old_profile = optical::profile_for_state(old_state);
    const auto new_profile = optical::profile_for_state(new_state);
    if (profiles[idx] != old_profile) {
        return MC_LIGHT_ERR_NO_CHUNK;
    }
    if (old_profile == new_profile) {
        if (out_ns != nullptr) {
            *out_ns = 0;
        }
        return MC_LIGHT_OK;
    }
    profiles[idx] = new_profile;

    const bool edges_changed = sky_properties_differ(old_profile, new_profile);
    const auto old_emission = optical::emission(old_profile);
    const auto new_emission = optical::emission(new_profile);
    const int old_block = block_l[idx];
    IncQueue& rq = inc_queue(true);
    IncQueue& aq = inc_queue(false);
    reset_queues(rq, aq);
    if (edges_changed || (new_emission < old_emission && old_emission == old_block)) {
        // Restore independent emitters after the entire removal flood has finished.
        block_l[idx] = 0;
        if (old_block > 0) {
            inc_push(rq, static_cast<int>(pack_cell(dx, ddy, dz, old_block)));
            inc_remove_bfs<false>(block_l, rq, aq, profiles, b.source_floor.data(), b.ceiling);
            for (std::size_t i = 0; i < aq.len; ++i) {
                const auto seed = aq.data[i];
                block_l[seed] = std::max(block_l[seed], optical::emission(profiles[seed]));
            }
        }
        block_l[idx] = new_emission;
        queue_neighbors(block_l, aq, dx, ddy, dz, idx);
        inc_add_bfs(block_l, profiles, aq);
    } else if (new_emission > old_block) {
        // With unchanged edges, an emission increase propagates from this one source.
        block_l[idx] = new_emission;
        inc_push(aq, idx);
        inc_add_bfs(block_l, profiles, aq);
    }
    if (rq.overflow || aq.overflow) {
        d->valid = false;
        return MC_LIGHT_ERR_INTERNAL;
    }

    if (edges_changed && !b.block_only) {
        reset_queues(rq, aq);
        auto& floor = b.source_floor[dz * kDomW + dx];
        const int previous = floor;
        const int current = updated_source_floor(profiles + col_base, ddy, previous, b.bottom, b.ceiling);
        floor = static_cast<std::int16_t>(current);
        const int old_sky = sky_l[idx];
        // Every dropped direct source is a root. Include the edited cell itself
        // even if it remains direct, since any of its other edges may have closed.
        for (int yy = previous; yy < current; ++yy) {
            sky_l[col_base + yy] = 0;
            inc_push(rq, static_cast<int>(pack_cell(dx, yy, dz, 15)));
        }
        if (old_sky != 0 && (ddy < previous || ddy >= current)) {
            if (ddy < current) {
                sky_l[idx] = 0;
            }
            inc_push(rq, static_cast<int>(pack_cell(dx, ddy, dz, old_sky)));
        }
        inc_remove_bfs<true>(sky_l, rq, aq, profiles, b.source_floor.data(), b.ceiling);
        for (std::size_t i = 0; i < aq.len; ++i) {
            const auto seed = aq.data[i];
            if (static_cast<int>(seed % kDomH) == b.ceiling - 1 && b.source_floor[seed / kDomH] == b.ceiling) {
                sky_l[seed] = std::max(sky_l[seed], static_cast<std::uint8_t>(sky_from_above(profiles[seed])));
            }
        }
        for (int yy = current; yy < previous; ++yy) {
            sky_l[col_base + yy] = 15;
            inc_push(aq, col_base + yy);
        }
        if (current < b.ceiling) {
            inc_push(aq, col_base + current);
        } else {
            const int top = col_base + b.ceiling - 1;
            sky_l[top] = std::max(sky_l[top], static_cast<std::uint8_t>(sky_from_above(profiles[top])));
            if (sky_l[top] > 1) {
                inc_push(aq, top);
            }
        }
        queue_neighbors(sky_l, aq, dx, ddy, dz, idx);
        inc_add_bfs(sky_l, profiles, aq);
        if (rq.overflow || aq.overflow) {
            d->valid = false;
            return MC_LIGHT_ERR_INTERNAL;
        }
    }

    ++d->inc_count;
    const auto t1 = std::chrono::steady_clock::now();
    d->inc_ns = static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(t1 - t0).count());
    if (out_ns != nullptr) {
        *out_ns = d->inc_ns;
    }
    return MC_LIGHT_OK;
}

int mc_light_domain_export(mc_light_domain* d, mc_light_chunk* lc) {
    if (d == nullptr || lc == nullptr) {
        return MC_LIGHT_ERR_ARG;
    }
    if (!d->valid) {
        clear_handle(lc);
        return MC_LIGHT_ERR_NO_CHUNK;
    }
    lc->cx = d->cx;
    lc->cz = d->cz;
    lc->computed_ns = 0;
    pack_domain(lc, d->a);
    return MC_LIGHT_OK;
}

int mc_light_domain_verify(const mc_light_domain* d, struct mc_chunk_store* store,
                           uint64_t* out_sky_diff, uint64_t* out_block_diff,
                           int* out_first_x, int* out_first_y, int* out_first_z,
                           int* out_first_sky_a, int* out_first_sky_b) {
    if (d == nullptr || !d->valid || store == nullptr) {
        return -1;
    }
    mc_light_domain* fresh = mc_light_domain_create();
    if (fresh == nullptr) {
        return -1;
    }
    const int rc = mc_light_domain_build(fresh, store, d->cx, d->cz);
    if (rc != MC_LIGHT_OK) {
        mc_light_domain_destroy(fresh);
        return -1;
    }
    uint64_t sky_diff = 0;
    uint64_t block_diff = 0;
    int first_x = 0;
    int first_y = 0;
    int first_z = 0;
    int first_a = 0;
    int first_b = 0;
    bool have_first = false;
    for (int lx = 0; lx < 16; ++lx) {
        for (int lz = 0; lz < 16; ++lz) {
            const int wx = d->cx * 16 + lx;
            const int wz = d->cz * 16 + lz;
            const int dx = lx + kHalo;
            const int dz = lz + kHalo;
            for (int dy = 0; dy < kDomH; ++dy) {
                const int i2 = dom_index(dx, dy, dz);
                const int sa = d->a.sky[static_cast<std::size_t>(i2)];
                const int sb = fresh->a.sky[static_cast<std::size_t>(i2)];
                if (sa != sb) {
                    if (!have_first) {
                        first_x = wx;
                        first_y = dy + MC_LIGHT_MIN_Y;
                        first_z = wz;
                        first_a = sa;
                        first_b = sb;
                        have_first = true;
                    }
                    ++sky_diff;
                }
                const int ba = d->a.block[static_cast<std::size_t>(i2)];
                const int bb = fresh->a.block[static_cast<std::size_t>(i2)];
                if (ba != bb) {
                    ++block_diff;
                }
            }
        }
    }
    mc_light_domain_destroy(fresh);
    if (out_sky_diff != nullptr) {
        *out_sky_diff = sky_diff;
    }
    if (out_block_diff != nullptr) {
        *out_block_diff = block_diff;
    }
    if (out_first_x != nullptr) *out_first_x = first_x;
    if (out_first_y != nullptr) *out_first_y = first_y;
    if (out_first_z != nullptr) *out_first_z = first_z;
    if (out_first_sky_a != nullptr) *out_first_sky_a = first_a;
    if (out_first_sky_b != nullptr) *out_first_sky_b = first_b;
    return (sky_diff == 0 && block_diff == 0) ? 0 : 1;
}

} // extern "C"

#if defined(_MSC_VER)
#pragma optimize("", off)
#endif

extern "C" {

// ============================================================================
//  C API
// ============================================================================


int mc_light_state_changes(uint32_t old_state, uint32_t new_state) {
    return optical::profile_for_state(old_state) != optical::profile_for_state(new_state);
}

int mc_light_sky_changes(uint32_t old_state, uint32_t new_state) {
    return sky_properties_differ(optical::profile_for_state(old_state),
                                 optical::profile_for_state(new_state));
}

int mc_light_exposed(const mc_chunk_store* store, int x, int y, int z,
                     const std::uint8_t* rain_barriers) {
    if (!store || y < MC_LIGHT_MIN_Y || !mc_store_chunk_is_loaded(store,x>>4,z>>4)) return 0;
    const int dimension=mc_store_dimension(store);
    if (dimension==1 || (dimension==2 && y<0)) return 0;
    const int top=dimension==2 ? 255 : MC_LIGHT_MAX_Y;
    if (y>top) return 1;
    const int column=((z&15)<<4)|(x&15);
    auto upper=optical::kAirProfile;
    for (int i=(top-MC_LIGHT_MIN_Y)>>4; i>=((y-MC_LIGHT_MIN_Y)>>4); --i) {
        const auto* section=mc_store_section_ptr(store,x>>4,z>>4,i);
        if (!section) {
            if (upper!=optical::kAirProfile && direct_sky_stops(upper,optical::kAirProfile)) return 0;
            upper=optical::kAirProfile;
            continue;
        }
        const int min_y=(std::max)(0,y-(MC_LIGHT_MIN_Y+i*16));
        for (int ly=15; ly>=min_y; --ly) {
            const auto state=std::atomic_ref<const std::uint16_t>(section[(ly<<8)|column])
                .load(std::memory_order_relaxed);
            if (rain_barriers && (rain_barriers[state]&2)) return 0;
            const auto here=optical::profile_for_state(state);
            if (direct_sky_stops(upper,here)) return 0;
            upper=here;
        }
    }
    return 1;
}

mc_light_chunk* mc_light_create(void) {
    auto* lc = new (std::nothrow) mc_light_chunk();
    if (lc == nullptr) {
        return nullptr;
    }
    clear_handle(lc);
    return lc;
}

void mc_light_destroy(mc_light_chunk* lc) { delete lc; }

void mc_light_reset(mc_light_chunk* lc) { clear_handle(lc); }

int mc_light_load_region(mc_light_chunk* lc, const char* region_dir, int cx, int cz) {
    if (lc == nullptr) {
        return MC_LIGHT_ERR_ARG;
    }
    clear_handle(lc);
    if (region_dir == nullptr || cx < -(1 << 20) || cx >= (1 << 20) ||
        cz < -(1 << 20) || cz >= (1 << 20)) {
        return MC_LIGHT_ERR_ARG;
    }
    lc->cx = cx;
    lc->cz = cz;

    std::vector<std::uint8_t> nbt;
    std::string err;
    int rc = read_region_nbt(region_dir, cx, cz, nbt, err);
    if (rc != MC_LIGHT_OK) {
        return rc;
    }
    mc_nbt_tag* root = mc_nbt_parse(nbt.data(), nbt.size());
    if (root == nullptr) {
        return MC_LIGHT_ERR_FORMAT;
    }
    rc = extract_light_from_nbt(lc, root, err);
    mc_nbt_free(root);
    if (rc != MC_LIGHT_OK) {
        clear_handle(lc);
        lc->cx = cx;
        lc->cz = cz;
        return rc;
    }
    lc->flags |= MC_LIGHT_FROM_SAVE;
    if (lc->sky_mask != 0u) {
        lc->flags |= MC_LIGHT_HAS_SKY;
    }
    if (lc->block_mask != 0u) {
        lc->flags |= MC_LIGHT_HAS_BLOCK;
    }
    if (lc->sky_mask == kAllSections) {
        lc->flags |= MC_LIGHT_ALL_SKY;
    }
    if (lc->block_mask == kAllSections) {
        lc->flags |= MC_LIGHT_ALL_BLOCK;
    }
    return MC_LIGHT_OK;
}

int mc_light_saved_authoritative(const mc_light_chunk* lc) {
    return lc != nullptr && (lc->flags & MC_LIGHT_SAVE_AUTHORITATIVE) != 0u;
}

int mc_light_compute(mc_light_chunk* lc, struct mc_chunk_store* store, int cx, int cz) {
    if (store == nullptr) {
        if (lc != nullptr) {
            clear_handle(lc);
        }
        return MC_LIGHT_ERR_ARG;
    }
    return compute_impl(lc, &store_section, &store_has, store, cx, cz, store);
}

const std::uint8_t* mc_light_block(mc_light_chunk* lc, int section_index) {
    if (lc == nullptr) {
        return nullptr;
    }
    return section_ptr(lc->block, lc->block_mask, section_index);
}

const std::uint8_t* mc_light_sky(mc_light_chunk* lc, int section_index) {
    if (lc == nullptr) {
        return nullptr;
    }
    return section_ptr(lc->sky, lc->sky_mask, section_index);
}

int mc_light_has_data(mc_light_chunk* lc) {
    if (lc == nullptr) {
        return 0;
    }
    return static_cast<int>(lc->flags & (MC_LIGHT_HAS_SKY | MC_LIGHT_HAS_BLOCK |
                                         MC_LIGHT_ALL_SKY | MC_LIGHT_ALL_BLOCK));
}

int mc_light_flags(mc_light_chunk* lc) {
    return lc == nullptr ? 0 : static_cast<int>(lc->flags);
}

uint32_t mc_light_sky_mask(mc_light_chunk* lc) { return lc == nullptr ? 0u : lc->sky_mask; }
uint32_t mc_light_block_mask(mc_light_chunk* lc) {
    return lc == nullptr ? 0u : lc->block_mask;
}

int mc_light_get_sky(mc_light_chunk* lc, int section_index, int lx, int ly, int lz) {
    if (lc == nullptr || lx < 0 || lx > 15 || ly < 0 || ly > 15 || lz < 0 || lz > 15) {
        return -1;
    }
    const std::uint8_t* arr = mc_light_sky(lc, section_index);
    if (arr == nullptr) {
        return -1; // 无数据（区别于"值是 0"）
    }
    return nibble_get(arr, lx, ly, lz);
}

int mc_light_get_block(mc_light_chunk* lc, int section_index, int lx, int ly, int lz) {
    if (lc == nullptr || lx < 0 || lx > 15 || ly < 0 || ly > 15 || lz < 0 || lz > 15) {
        return -1;
    }
    const std::uint8_t* arr = mc_light_block(lc, section_index);
    if (arr == nullptr) {
        return -1;
    }
    return nibble_get(arr, lx, ly, lz);
}

int mc_light_sky_at(mc_light_chunk* lc, int x, int y, int z) {
    if (lc == nullptr || y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return MC_LIGHT_AT_Y_OUT;
    }
    // y ∈ [-64, 319] => si ∈ [1, 24]；lx/ly/lz 由世界坐标按位截取（负坐标的
    // 补码 & 15 正好等于数学取模结果，无需分支）。
    const int si = ((y - MC_LIGHT_MIN_Y) >> 4) + 1;
    if ((lc->sky_mask & (1u << static_cast<unsigned>(si))) == 0u) {
        return MC_LIGHT_AT_NO_DATA;
    }
    return nibble_get(lc->sky[si], x & 15, y & 15, z & 15);
}

int mc_light_block_at(mc_light_chunk* lc, int x, int y, int z) {
    if (lc == nullptr || y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return MC_LIGHT_AT_Y_OUT;
    }
    const int si = ((y - MC_LIGHT_MIN_Y) >> 4) + 1;
    if ((lc->block_mask & (1u << static_cast<unsigned>(si))) == 0u) {
        return MC_LIGHT_AT_NO_DATA;
    }
    return nibble_get(lc->block[si], x & 15, y & 15, z & 15);
}

int mc_light_at(mc_light_chunk* lc, int x, int y, int z) {
    if (lc == nullptr || y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return MC_LIGHT_AT_Y_OUT;
    }
    const int si = ((y - MC_LIGHT_MIN_Y) >> 4) + 1;
    const std::uint32_t bit = 1u << static_cast<unsigned>(si);
    if ((lc->sky_mask & bit) == 0u || (lc->block_mask & bit) == 0u) {
        return MC_LIGHT_AT_NO_DATA;
    }
    const int lx = x & 15;
    const int ly = y & 15;
    const int lz = z & 15;
    const int sky = nibble_get(lc->sky[si], lx, ly, lz);
    const int block = nibble_get(lc->block[si], lx, ly, lz);
    return sky | (block << 4);
}

int mc_light_set_sky(mc_light_chunk* lc, int section_index, int lx, int ly, int lz,
                     int level) {
    if (lc == nullptr || section_index < 0 || section_index >= MC_LIGHT_SECTIONS ||
        lx < 0 || lx > 15 || ly < 0 || ly > 15 || lz < 0 || lz > 15 || level < 0 ||
        level > 15) {
        return MC_LIGHT_ERR_ARG;
    }
    lc->sky_mask |= 1u << static_cast<unsigned>(section_index);
    lc->flags &= ~MC_LIGHT_SAVE_AUTHORITATIVE;
    lc->flags |= MC_LIGHT_HAS_SKY;
    if (lc->sky_mask == kAllSections) {
        lc->flags |= MC_LIGHT_ALL_SKY;
    }
    nibble_set(lc->sky[section_index], lx, ly, lz, level);
    return MC_LIGHT_OK;
}

int mc_light_set_block(mc_light_chunk* lc, int section_index, int lx, int ly, int lz,
                       int level) {
    if (lc == nullptr || section_index < 0 || section_index >= MC_LIGHT_SECTIONS ||
        lx < 0 || lx > 15 || ly < 0 || ly > 15 || lz < 0 || lz > 15 || level < 0 ||
        level > 15) {
        return MC_LIGHT_ERR_ARG;
    }
    lc->block_mask |= 1u << static_cast<unsigned>(section_index);
    lc->flags &= ~MC_LIGHT_SAVE_AUTHORITATIVE;
    lc->flags |= MC_LIGHT_HAS_BLOCK;
    if (lc->block_mask == kAllSections) {
        lc->flags |= MC_LIGHT_ALL_BLOCK;
    }
    nibble_set(lc->block[section_index], lx, ly, lz, level);
    return MC_LIGHT_OK;
}

int mc_light_stats_get(mc_light_chunk* lc, mc_light_stats* out) {
    if (lc == nullptr || out == nullptr) {
        return MC_LIGHT_ERR_ARG;
    }
    std::memset(out, 0, sizeof(*out));
    out->chunk_x = lc->cx;
    out->chunk_z = lc->cz;
    out->computed_ns = lc->computed_ns;
    out->malformed = lc->malformed;
    int sky_min = 16;
    int sky_max = -1;
    int block_min = 16;
    int block_max = -1;
    for (int s = 0; s < MC_LIGHT_SECTIONS; ++s) {
        const std::uint32_t bit = 1u << static_cast<unsigned>(s);
        if ((lc->sky_mask & bit) != 0u) {
            ++out->sections_sky;
            const std::uint8_t* arr = lc->sky[s];
            for (int i = 0; i < MC_LIGHT_SECTION_BYTES; ++i) {
                const int lo = arr[i] & 0x0F;
                const int hi = (arr[i] >> 4) & 0x0F;
                if (lo < sky_min) {
                    sky_min = lo;
                }
                if (lo > sky_max) {
                    sky_max = lo;
                }
                if (hi < sky_min) {
                    sky_min = hi;
                }
                if (hi > sky_max) {
                    sky_max = hi;
                }
            }
        }
        if ((lc->block_mask & bit) != 0u) {
            ++out->sections_block;
            const std::uint8_t* arr = lc->block[s];
            for (int i = 0; i < MC_LIGHT_SECTION_BYTES; ++i) {
                const int lo = arr[i] & 0x0F;
                const int hi = (arr[i] >> 4) & 0x0F;
                if (lo < block_min) {
                    block_min = lo;
                }
                if (lo > block_max) {
                    block_max = lo;
                }
                if (hi < block_min) {
                    block_min = hi;
                }
                if (hi > block_max) {
                    block_max = hi;
                }
            }
        }
    }
    out->sky_min = sky_min == 16 ? 0u : static_cast<std::uint32_t>(sky_min);
    out->sky_max = sky_max < 0 ? 0u : static_cast<std::uint32_t>(sky_max);
    out->block_min = block_min == 16 ? 0u : static_cast<std::uint32_t>(block_min);
    out->block_max = block_max < 0 ? 0u : static_cast<std::uint32_t>(block_max);
    return MC_LIGHT_OK;
}

int32_t mc_light_world_y(int section_index, int ly) {
    if (section_index < 0 || section_index >= MC_LIGHT_SECTIONS || ly < 0 || ly > 15) {
        return INT32_MIN;
    }
    return static_cast<int32_t>((section_index - 1) * 16 + ly + MC_LIGHT_MIN_Y);
}

int mc_light_section_of_y(int world_y) {
    if (world_y < MC_LIGHT_MIN_Y || world_y > MC_LIGHT_MAX_Y) {
        return -1;
    }
    return (world_y - MC_LIGHT_MIN_Y) / 16 + 1;
}

int mc_light_selftest(char* msg, size_t msg_cap) {
    if (msg != nullptr && msg_cap > 0) {
        msg[0] = '\0';
    }
    const std::int32_t stone_block = mc_reg_find_block("stone");
    const std::int32_t torch_block = mc_reg_find_block("torch");
    if (stone_block < 0 || torch_block < 0) {
        if (msg != nullptr && msg_cap > 0) {
            std::snprintf(msg, msg_cap, "selftest FAIL: registry 缺 stone/torch");
        }
        return MC_LIGHT_ERR_INTERNAL;
    }
    const std::int32_t stone_state = static_cast<std::int32_t>(
        mc_reg_block_default_state(static_cast<std::uint32_t>(stone_block)));
    const std::int32_t torch_state = static_cast<std::int32_t>(
        mc_reg_block_default_state(static_cast<std::uint32_t>(torch_block)));

    mc_light_chunk* lc = mc_light_create();
    if (lc == nullptr) {
        if (msg != nullptr && msg_cap > 0) {
            std::snprintf(msg, msg_cap, "selftest FAIL: mc_light_create 失败");
        }
        return MC_LIGHT_ERR_INTERNAL;
    }

    int rc = MC_LIGHT_OK;
    do {
        // 1) 无数据语义：新句柄 = 无数据（不是全黑）。
        if (mc_light_has_data(lc) != 0) {
            rc = selftest_fail(msg, msg_cap, "fresh has_data", mc_light_has_data(lc), 0);
            break;
        }
        if (mc_light_sky(lc, 1) != nullptr || mc_light_block(lc, 1) != nullptr) {
            rc = selftest_fail(msg, msg_cap, "fresh ptr", 1, 0);
            break;
        }
        if (mc_light_get_sky(lc, 1, 0, 0, 0) != -1) {
            rc = selftest_fail(msg, msg_cap, "fresh get", mc_light_get_sky(lc, 1, 0, 0, 0), -1);
            break;
        }

        std::vector<std::uint16_t>& world = selftest_world();
        std::fill(world.begin(), world.end(), static_cast<std::uint16_t>(0));
        // 2) 全 air 世界：天空光处处 15，方块光处处 0。
        rc = compute_impl(lc, &selftest_section, &selftest_has, nullptr, 0, 0);
        if (rc != MC_LIGHT_OK) {
            rc = selftest_fail(msg, msg_cap, "compute airworld", rc, 0);
            break;
        }
        const int sec63 = mc_light_section_of_y(63);
        const int ly63 = (63 - MC_LIGHT_MIN_Y) & 15;
        if (mc_light_get_sky(lc, sec63, 0, ly63, 0) != 15) {
            rc = selftest_fail(msg, msg_cap, "sky y=63", mc_light_get_sky(lc, sec63, 0, ly63, 0), 15);
            break;
        }
        if (mc_light_get_block(lc, sec63, 0, ly63, 0) != 0) {
            rc = selftest_fail(msg, msg_cap, "block y=63", mc_light_get_block(lc, sec63, 0, ly63, 0), 0);
            break;
        }
        // 边界段派生值
        if (mc_light_sky(lc, 25) == nullptr || mc_light_sky(lc, 25)[0] != 0xFF ||
            mc_light_block(lc, 25) == nullptr || mc_light_block(lc, 25)[0] != 0x00) {
            rc = selftest_fail(msg, msg_cap, "border top", 1, 1);
            break;
        }
        if (mc_light_sky(lc, 0) == nullptr || mc_light_sky(lc, 0)[0] != 0x00) {
            rc = selftest_fail(msg, msg_cap, "border bottom", 1, 1);
            break;
        }

        // 3) 石头遮挡：石格 sky=0；石下一格 sky=14（水平 15 衰减 1）。
        world[static_cast<std::size_t>(selftest_index(5, 10, 5))] =
            static_cast<std::uint16_t>(stone_state);
        rc = compute_impl(lc, &selftest_section, &selftest_has, nullptr, 0, 0);
        if (rc != MC_LIGHT_OK) {
            rc = selftest_fail(msg, msg_cap, "compute stone", rc, 0);
            break;
        }
        const int sec10 = mc_light_section_of_y(10);
        const int sec9 = mc_light_section_of_y(9);
        if (mc_light_get_sky(lc, sec10, 5, 10 & 15, 5) != 0) {
            rc = selftest_fail(msg, msg_cap, "stone sky",
                               mc_light_get_sky(lc, sec10, 5, 10 & 15, 5), 0);
            break;
        }
        if (mc_light_get_sky(lc, sec9, 5, 9 & 15, 5) != 14) {
            rc = selftest_fail(msg, msg_cap, "under-stone sky",
                               mc_light_get_sky(lc, sec9, 5, 9 & 15, 5), 14);
            break;
        }

        // 4) 火把方块光：中心 14，邻格 13，再远一格 12（每格 -1）。
        world[static_cast<std::size_t>(selftest_index(5, -50, 5))] =
            static_cast<std::uint16_t>(torch_state);
        rc = compute_impl(lc, &selftest_section, &selftest_has, nullptr, 0, 0);
        if (rc != MC_LIGHT_OK) {
            rc = selftest_fail(msg, msg_cap, "compute torch", rc, 0);
            break;
        }
        const int tsec = mc_light_section_of_y(-50);
        const int tly = (-50 - MC_LIGHT_MIN_Y) & 15;
        const int center = mc_light_get_block(lc, tsec, 5, tly, 5);
        const int beside = mc_light_get_block(lc, tsec, 4, tly, 5);
        const int far = mc_light_get_block(lc, tsec, 3, tly, 5);
        const int above = mc_light_get_block(lc, mc_light_section_of_y(-49), 5,
                                             (-49 - MC_LIGHT_MIN_Y) & 15, 5);
        if (center != 14 || beside != 13 || far != 12 || above != 13) {
            rc = selftest_fail(msg, msg_cap, "torch light (center,beside,far,above)",
                               center * 1000 + beside * 100 + far * 10 + above,
                               14 * 1000 + 13 * 100 + 12 * 10 + 13);
            break;
        }
        if (mc_light_has_data(lc) != static_cast<int>(MC_LIGHT_HAS_SKY |
                                                      MC_LIGHT_HAS_BLOCK |
                                                      MC_LIGHT_ALL_SKY |
                                                      MC_LIGHT_ALL_BLOCK) ||
            (mc_light_flags(lc) & MC_LIGHT_COMPUTED) == 0) {
            rc = selftest_fail(msg, msg_cap, "computed flags", mc_light_flags(lc), 0);
            break;
        }

        // 5) reset 回到无数据（不是全黑）。
        mc_light_reset(lc);
        if (mc_light_has_data(lc) != 0 || mc_light_sky(lc, 1) != nullptr) {
            rc = selftest_fail(msg, msg_cap, "reset has_data", mc_light_has_data(lc), 0);
            break;
        }
        if (msg != nullptr && msg_cap > 0) {
            std::snprintf(msg, msg_cap,
                          "selftest OK: nodata=1 sky@y63=15 stone_sky=0 under_stone=14 "
                          "torch=14/13/12 border_top=15 border_bottom=0 reset=0");
        }
    } while (false);

    mc_light_destroy(lc);
    return rc;
}

} // extern "C"
