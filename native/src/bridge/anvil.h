// ============================================================================
//  Anvil 只读探针（冻结接口；实现由 native/src/bridge/anvil.cpp 提供）
//  契约：docs/contracts/anvil-read-v1.md
// ============================================================================
#pragma once

#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_anvil_stats {
    uint64_t chunks_total;        // 位置表非零项
    uint64_t chunks_read;         // 成功解析
    uint64_t sections;            // 解码 section 数
    uint64_t blocks;              // 解码方块数
    uint64_t palette_unresolved;  // 名字未命中注册表
    uint32_t max_state;           // 观测到的最大 stateId
    uint32_t bedrock_ok;          // y∈[-64,-60] 全基岩 -> 1
    char     error[256];
} mc_anvil_stats;

// 成功返回 0；失败返回非 0 并在 stats->error 里写明原因
int mc_anvil_probe(const char* path, mc_anvil_stats* out);

#ifdef __cplusplus
}

#include <array>
#include <memory>
#include <vector>

struct mc_nbt_tag;
namespace mc::flat { struct Preset; }
namespace mc::chunkdata { struct Snapshot; }
namespace mc::anvil {
using RegionFileLease = std::shared_ptr<const std::vector<std::uint8_t>>;
// Check the saved file at path and lease its immutable bytes. Missing or unreadable
// files return an empty lease. The bytes remain valid after eviction or a save.
RegionFileLease lease_region_file(const char* path);
// Patch an existing root long or append one before TAG_End. Reject ambiguous
// or malformed fields and leave all unrelated payload bytes untouched.
bool put_inhabited_time(std::vector<std::uint8_t>& nbt, std::int64_t ticks);

// The record includes its compression byte. An empty slot has length zero.
// Do not let a bad length consume bytes from another chunk's sectors.
const char* inline_record(const std::vector<std::uint8_t>& file, std::size_t index,
                          const std::uint8_t*& record, std::size_t& length) noexcept;
// Extract a named structures compound without constructing a terrain tree.
std::shared_ptr<const std::vector<std::uint8_t>> read_structure_record(const std::uint8_t* record,
                                                                        std::size_t length);
mc_nbt_tag* parse_chunk_record(const std::uint8_t* record, std::size_t length);
mc_nbt_tag* parse_chunk_nbt(const std::vector<std::uint8_t>& file, int cx, int cz);

struct RegionFileVersion {
    std::uint64_t size = 0;
    std::uint64_t volume = 0;
    std::array<std::uint64_t, 2> file{};
    std::int64_t modified = 0;
    std::int64_t changed = 0;
    long modified_ns = 0;
    long changed_ns = 0;
    bool operator==(const RegionFileVersion&) const = default;
};

// A missing region returns a zero version. Refuse to reuse unreadable
// files or filesystems without a reliable replacement/modify identity.
bool region_file_version_at(const char* dir, int rx, int rz, RegionFileVersion& out);

struct ChunkRecordSource {
    RegionFileLease region;
    std::vector<std::uint8_t> record; // Starts with compression byte.
    bool oversized = false;
    const char* error = nullptr;
    RegionFileVersion version{}; // Version of successfully read oversized record.
    bool unchanged = false;      // Matches caller's parsed oversized record.
    bool cacheable = false;      // Safe to publish a newly read oversized record.
};

// Never retain a large image. A known version must describe this path and slot.
ChunkRecordSource read_chunk_record_source(const char* path, int cx, int cz,
                                           const RegionFileVersion* known = nullptr);
using BlockVisitor = void (*)(void* ctx, int x, int y, int z, std::uint32_t block_index,
                              const char* const* keys, const char* const* vals,
                              std::uint32_t n_props);
// 内部视图仅在当前段回调期间有效。每次 parse_palette 重新构造，
// 借用 64 位布局原有的对齐空隙存放解析结果，避免另开缓存或跨段保留指针。
struct PaletteEntry {
    std::uint32_t block_index = 0xFFFFFFFFU;
    std::uint32_t cached_state = 0xFFFFFFFFU;
    const char* const* keys = nullptr;
    const char* const* vals = nullptr;
    std::uint32_t n_props = 0;
};
using PaletteVisitor = void (*)(void*, int, int, int, PaletteEntry&);
int visit_palette_chunk(const char* region_dir, int cx, int cz, PaletteVisitor visit, void* ctx,
                        mc_anvil_stats* out, const flat::Preset* flat_preset, bool* can_finish_flat,
                        std::uint64_t load_id = 0, chunkdata::Snapshot* extras = nullptr);
// Discard cached region images following a successful atomic rewrite.
void invalidate_region_cache();
int visit_chunk(const char* region_dir, int cx, int cz, BlockVisitor visit, void* ctx,
                mc_anvil_stats* out, const flat::Preset* flat_preset, bool* can_finish_flat);
}
#endif