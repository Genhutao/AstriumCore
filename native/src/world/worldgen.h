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
//    - 无结构（村庄/神庙/矿洞结构/要塞）、无气候/温度/降水、无下界/末地/维度；
//    - 群系只由高度 + 湿度噪声决定（6 个群系），写入 chunk 包 biome 字段；
//    - 生成区块仅驻留内存（`flat_completion=none`，不主动标脏/写回）；
//    - 确定性：同 seed + 同坐标 → 逐格相同；与调用线程/装载顺序/chunk 邻域无关。
//
//  坐标约定：世界 y ∈ [-64, 319]（= store 24 段）；海平面 y=63；本地 x/z ∈ [0,15]。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>

struct mc_chunk_store;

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
};

// ---- 开关 / 种子解析 --------------------------------------------------------
// 默认策略（见审计文档 §接入点）：
//   - 非-flat 真实存档（level.dat 可解析、overworld）默认开启；
//   - `MCCHAJIAN_WORLDGEN=0|false|off|no` 显式关闭；
//   - `MCCHAJIAN_WORLDGEN=1|true|on|yes` 强制开启（即使 level.dat 缺失，seed 用常量）；
//   - flat 世界永不生成：flat_preset.data_version != 0（含 fixture world-20261209），
//     或 level.dat 的 overworld generator.type 明确为 minecraft:flat（含 features=1 /
//     自定义图层等 load_preset 不支持的 flat 变体）；
//   - 下界/末地（路径含 DIM-1 / DIM1）永不生成。
// 返回值：-1 = 自动（默认），0 = 关闭，1 = 强制开启。
int env_switch();
bool env_enabled();                       // env_switch() != 0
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
};
int generate_chunk(std::int64_t seed, int cx, int cz, const ChunkSink& sink,
                   char* err = nullptr, std::size_t err_n = 0);

// B2：维度地形生成。dimension 0 = overworld（等价 generate_chunk）；1 = nether
// （y 0..127：基岩底/顶、下界岩地形、y<=31 岩浆海、灵魂沙/沙砾/下界石英/萤石/岩浆块）；
// 2 = the_end（y 0..255：末地石主岛 + 4 根黑曜石柱）。空气不回调。
int generate_chunk_dim(std::int64_t seed, int dimension, int cx, int cz,
                       const ChunkSink& sink, char* err = nullptr,
                       std::size_t err_n = 0);

// 写 chunk 包用群系：24 段 × 64 个 4×4×4 cell（下标 (ly*4+lz)*4+lx），
// 每个水平 4×4 cell 取中心列 (cx*16+lx*4+2, cz*16+lz*4+2) 的群系线缆 id。
void chunk_biome_cells(std::int64_t seed, int cx, int cz, std::uint8_t* out_24x64);
// B2：维度版群系 cells（nether → nether_wastes；end → the_end；overworld 同原函数）。
void chunk_biome_cells_dim(std::int64_t seed, int dimension, int cx, int cz,
                           std::uint8_t* out_24x64);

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

// /locate structure（round 147）：纯世界生成结构选址（overworld 地表 10 类 +
// 固定站点 3 类；kind 表见 worldgen.cpp 内 locate_structure_impl 注释）。
// 条件镜像 generate_chunk() 的结构选址（hash/群系/足迹/互斥），返回锚点块坐标
// （村庄中心/金字塔中心等，见注释）。dimension != 0、未索引 kind 或半径内无站点
// -> 1（未找到）；参数非法 -> -1；找到 -> 0。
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
