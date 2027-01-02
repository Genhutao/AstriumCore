// ============================================================================
//  native/src/world/worldgen.h —— 确定性程序化 overworld 地形生成（P0）
//
//  目标：为「缺失（region 存档里没有，且非显式 flat preset）」的 overworld
//  区块生成可读/可走/可联网同步的程序化地形：噪声高度图、海平面/水体、基岩/石/
//  土/草/沙/砾石表层、简单洞穴、矿石簇、橡树；群系映射
//  ocean / deep_ocean / beach / plains / forest / windswept_hills。
//
//  诚实边界（详见 docs/audits/2026-12-16-worldgen-p0.md）：
//    - **不是** vanilla 逐 seed 复刻：自研 value-noise/fBm + 规则，与 Mojang
//      noise router / density function / biome climate 参数无对应关系；
//    - 由 worldgen_sites.h 统一规划三维度结构，覆盖主世界 13 群系、下界 5 群系和末地；
//    - 结构定位返回本生成器的预测站点，不扫描外部存档结构；
//    - 生成区块仅驻留内存（`flat_completion=none`，不主动标脏/写回）；
//    - 确定性：同 seed + 同坐标 → 逐格相同；与调用线程/装载顺序/chunk 邻域无关。
//
//  坐标约定：世界 y ∈ [-64, 319]（= store 24 段）；海平面 y=63；本地 x/z ∈ [0,15]。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <functional>
#include <span>
#include <vector>

struct mc_chunk_store;
namespace mc::structures { struct Piece; }

namespace mc::worldgen {

inline constexpr int kMinY = -64;
inline constexpr int kMaxY = 319;
inline constexpr int kSeaLevel = 63;
inline constexpr int kSections = 24;
inline constexpr std::int64_t kDefaultSeed = 0x5EEDC0DE20261216LL;

// 维度：0 = overworld（y -64..319，24 段，有天空光）；1 = the_nether / 2 = the_end
// （y 0..255，16 段，无天空光；沿用 store 的 24 段布局：store 段 4..19 对应世界 y 0..255）。
enum class Dim : std::uint8_t {
    Overworld = 0,
    Nether = 1,
    End = 2,
};

// 群系集合；wire id 运行时从 tags_data（minecraft:worldgen/biome 线缆顺序）解析，
// 不硬编码下标（仅解析失败时回退到 vanilla 字典序常量）。
enum class Biome : std::uint8_t {
    Ocean = 0,
    DeepOcean,
    Beach,
    Plains,
    Forest,
    Hills,
    // 第 114 轮：扩群系（desert/taiga/snowy_plains/swamp）。
    Desert,
    Taiga,
    SnowyPlains,
    Swamp,
    // 第 115 轮：jungle/savanna/badlands。
    Jungle,
    Savanna,
    Badlands,
    Count,
};
inline constexpr int kBiomeCount = static_cast<int>(Biome::Count);

// 每个 store 的 worldgen 配置（在 mc_store_load_region 时解析一次）。
//   enabled：worldgen 是否对该 store 生效；seed：世界种子。
struct Config {
    bool enabled = false;
    std::int64_t seed = kDefaultSeed;
    bool level_dat_ok = false;
    // Generator identity is independent of whether missing terrain can be generated.
    bool flat_overworld = false;
};

// ---- 开关 / 种子解析 --------------------------------------------------------
// 默认策略（见审计文档 §接入点）：
//   - 非-flat 真实存档（level.dat 可解析、overworld）默认开启；
//   - `MCCHAJIAN_WORLDGEN=0|false|off|no` 显式关闭；
//   - `MCCHAJIAN_WORLDGEN=1|true|on|yes` 强制开启（即使 level.dat 缺失，seed 用常量）；
//   - flat 世界永不生成：flat_preset.data_version != 0（含 fixture world-20261209），
//     或 level.dat 的 overworld generator.type 明确为 minecraft:flat（含 features=1 /
//     自定义图层等 load_preset 不支持的 flat 变体）；
//   - 下界/末地使用独立 store，除显式关闭外均可生成，不受主世界 flat 设置影响。
// 返回值：-1 = 自动（默认），0 = 关闭，1 = 强制开启。
int env_switch();
bool env_enabled();                       // env_switch() != 0
// Explicit 755..773 palette for new Overworld land mobs and newly generated
// structures. 767..773 retain every 774 structure. Malformed or unset means 774.
// Never inferred from connected players. Existing entities and regions are untouched.
inline int env_structure_protocol() noexcept {
    const char* raw = std::getenv("MCCHAJIAN_WORLDGEN_STRUCTURE_PROTOCOL");
    if (!raw || raw[0] != '7' || raw[1] < '0' || raw[1] > '9' ||
        raw[2] < '0' || raw[2] > '9' || raw[3] != '\0') return 774;
    const int protocol = 700 + (raw[1] - '0') * 10 + (raw[2] - '0');
    return (protocol >= 755 && protocol <= 773) ? protocol : 774;
}
bool env_seed(std::int64_t* out);         // MCCHAJIAN_WORLDGEN_SEED（十进制/0x 十六进制）
bool is_overworld_region(const char* region_dir); // 排除 DIM-1 / DIM1
// flat_world = (flat_preset.data_version != 0)。种子优先级：
//   MCCHAJIAN_WORLDGEN_SEED > level.dat WorldGenSettings.seed > kDefaultSeed。
Config resolve_config(const char* region_dir, bool flat_world, int dimension = 0);

// ---- 群系 ------------------------------------------------------------------
const char* biome_key(Biome biome) noexcept;  // 如 "minecraft:forest"
int biome_wire_id(Biome biome);               // 0..64；tags 表查不到时回退字典序常量
int biome_wire_id_for_key(const char* key);   // 未知返回 -1

// ---- 纯函数地形查询（供探针/调试；均为确定性） ------------------------------
int height_at(std::int64_t seed, int wx, int wz); // 地表最高实心方块 y
Biome biome_at(std::int64_t seed, int wx, int wz); // 群系（按列）

// ---- 区块生成 --------------------------------------------------------------
// 生成器把非空气方块通过 emit 回调写给调用方（本地坐标 lx/lz ∈ [0,15]）；空气不回调。
// 返回 0 成功；负值失败（err 写入原因，如注册表缺必需方块）。
struct ChunkSink {
    void* ctx = nullptr;
    void (*emit)(void* ctx, int lx, int y, int lz, std::uint16_t state) = nullptr;
    // Optional for private, unpublished chunks only. The sink owns the returned
    // zeroed storage in (y,z,x) order, stable for the duration of generation.
    std::uint16_t* (*acquire_section)(void* ctx, int section) = nullptr;
    // Omitted by terrain-only callers such as the transient light sampler.
    std::vector<structures::Piece>* pieces = nullptr;
};
int generate_chunk(std::int64_t seed, int cx, int cz, const ChunkSink& sink,
                   char* err = nullptr, std::size_t err_n = 0);

// B2：维度地形生成。dimension 0 = overworld（等价 generate_chunk）；1 = nether
// （y 0..127：基岩底/顶、下界岩地形、y<=31 岩浆海、灵魂沙/沙砾/下界石英/萤石/岩浆块）；
// 下界要塞以 (0,64,8) 为起点，含主桥和两侧带成熟疣床的大厅，详见 nether_fortress.h。
// 2 = the_end（y 0..255：末地石主岛、按种子排列的 10 根柱、外岛与末地城/船）。
// 地形与战斗复用 end_layout.h；传送门、祭坛和入口平台由运行时按需建造。空气不回调。
int generate_chunk_dim(std::int64_t seed, int dimension, int cx, int cz,
                       const ChunkSink& sink, char* err = nullptr,
                       std::size_t err_n = 0);

// 写 chunk 包用群系：24 段 × 64 个 4×4×4 cell（下标 (ly*4+lz)*4+lx），
// 每个水平 4×4 cell 取中心列 (cx*16+lx*4+2, cz*16+lz*4+2) 的群系线缆 id。
void chunk_biome_cells(std::int64_t seed, int cx, int cz, std::uint8_t* out_24x64);
// B2：维度版群系 cells（nether → nether_wastes；end → the_end；overworld 同原函数）。
void chunk_biome_cells_dim(std::int64_t seed, int dimension, int cx, int cz,
                           std::uint8_t* out_24x64);

// Read the generator definition once on the tick thread. Subsequent provider
// queries are pure, including when the requested chunk is not resident.
int biome_source_ids(const mc_chunk_store* store, std::span<int> ids);
int sample_biome_source(std::int64_t seed, int dimension, int x, int z);
bool search_biome_source(std::int64_t seed, int dimension, int x, int z, int radius,
                         int spacing, std::span<const int> ids, int (&result)[3]);

// Map queries use a square chunk radius and the structure set's locate
// offset. A saved or resident chunk always supersedes the predicted site.
struct StructureScope {
    int chunks;
    std::function<bool(int, int)> vacant;
};
bool locate_structure_impl(std::int64_t seed, int dimension, int kind, int origin_x,
                           int origin_z, int radius, int* out_x, int* out_z,
                           const StructureScope* scope = nullptr);

} // namespace mc::worldgen

#ifdef __cplusplus
extern "C" {
#endif

// ---------------------------------------------------------------------------
//  C ABI（探针 / chunk_packet 钩子用；WINDOWS_EXPORT_ALL_SYMBOLS 自动导出）
// ---------------------------------------------------------------------------
// 环境开关：1 = 开启（自动或强制），0 = 显式关闭。
int mc_worldgen_env_enabled(void);
std::int64_t mc_worldgen_default_seed(void);
// 地形/群系（biome 返回线缆 id；未知 key 返回 -1）。
int mc_worldgen_height(std::int64_t seed, int x, int z);

int mc_worldgen_river_at(std::int64_t seed, int x, int z);
int mc_worldgen_lake_at(std::int64_t seed, int x, int z);
int mc_worldgen_biome(std::int64_t seed, int x, int z);
int mc_worldgen_biome_by_key(const char* key);
// /fillbiome：任意群系 key（namespace:path）→ 线缆 biome id（tag 生成注册表
// minecraft:worldgen/biome 的条目序）；未知 key 返回 -1。
int mc_worldgen_biome_wire_id(const char* key);
// Effective registry ID at a loaded cell, or -1 when unavailable. Includes overrides.
int mc_worldgen_biome_at_store(const struct mc_chunk_store* store, int x, int y, int z);
// out 指向 24*64 字节；返回 0 成功。
int mc_worldgen_chunk_biomes(std::int64_t seed, int cx, int cz, std::uint8_t* out_24x64);
int mc_worldgen_chunk_biomes_dim(std::int64_t seed, int dimension, int cx, int cz,
                                 std::uint8_t* out_24x64);

// /locate biome 的纯世界生成最近群系搜索：在 origin 周围 radius 格（4×4 cell 网格）内
// 找最近的 wire_id 群系 cell。代表点 = origin 在该 cell 矩形内的最近点（整数块坐标；
// 该点必属于目标群系 cell）。比较键 (距离平方, x, z) 确定性取最小。
// 返回 0=找到（*out_x,*out_z 写代表点）、1=未找到、-1=参数非法（dim 非 0/1/2、wire_id
// 不在 0..64、radius 不在 1..8192、出参空、坐标越界）。
int mc_worldgen_locate_biome(std::int64_t seed, int dimension, int wire_id,
                             int origin_x, int origin_z, int radius,
                             int* out_x, int* out_z);

// 混合定位：out[4] = x, z, flags (1=worldgen, 2=存档, 4=覆盖), 原点 wire id。
// 取指定 store 的维度、种子和生成开关。返回码与纯生成接口相同。
int mc_worldgen_locate_biome_store(const struct mc_chunk_store* store, int wire_id,
                                   int x, int y, int z, int radius, int* out);
const char* mc_worldgen_biome_key(int wire_id);  // 未知 -> nullptr

// /locate structure 的编号见 worldgen_sites.h。维度不匹配或半径内无站点
// 返回 1，参数非法返回 -1，找到返回 0。仅成功写坐标。
int mc_worldgen_locate_structure_dim(int kind);  // 0..2，非法 kind 返回 -1
int mc_worldgen_locate_structure(std::int64_t seed, int dimension, int kind,
                                 int origin_x, int origin_z, int radius,
                                 int* out_x, int* out_z);

// 由 bridge/store.cpp 实现：仅当 (cx,cz) 是该 store 中由 worldgen 生成的区块时，
// 写 24*64 群系 cells 并返回 1；存档区块/未装载/非生成区块返回 0。
// chunk_packet.cpp 的 0x2C 群系钩子只在这个返回 1 时生效（fixture/存档字节不变）。
int mc_worldgen_store_chunk_biomes(const struct mc_chunk_store* store, int cx, int cz,
                                   std::uint8_t* out_24x64);

#ifdef __cplusplus
}
#endif
