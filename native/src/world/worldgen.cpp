// ============================================================================
//  native/src/world/worldgen.cpp —— 确定性程序化 overworld 地形生成（P0）
//  规格/边界见 worldgen.h 与 docs/audits/2026-12-16-worldgen-p0.md。
//
//  算法摘要（全部确定性、无全局可变状态、无 rand()）：
//    · 噪声：splitmix64 哈希 → value noise（2D 双线性 / 3D 三线性 + smoothstep），
//      fBm 叠加；所有采样都在世界坐标上（跨区块天然连续）。
//    · 高度：h = round(70 + cont*46 + hills*30 + detail*5)，clamp [-60,150]，
//      cont 波长 280 / hills 72 / detail 20。
//    · 群系：h<63 → ocean（h<48 → deep_ocean）；63..65 → beach；h>=88 → hills
//      (windswept_hills)；其余按湿度噪声（波长 140，阈值 -0.05）分 forest/plains。
//    · 水体：h<63 时 y∈[h+1,63] 填 water（默认态 level=0 水源）。
//    · 表层：基岩（y=-64 恒基岩，-63/-62/-61 概率 60%/35%/15%）→ 石头（含矿簇：
//      coal_ore/iron_ore/copper_ore 按坐标哈希）→ 洞穴（3D 双噪声隧道：|n1|<0.07
//      且 |n2|<0.07，仅 y∈[-56, h-8]，保护表层/基岩）→ 表层：
//        land：h 草方块 / h-3..h-1 泥土；beach：沙；ocean：按 5 格斑块噪声沙/砾石。
//    · 树：forest 3.0% / hills 0.8% / plains 0.4% 的列（只取本地 x,z∈[2,13] 保证
//      树冠不出区块，跨区块不重不漏）长橡树：树干 4..6 高 + 3 层橡树叶。
//
//  非 vanilla 逐 seed 复刻：这是自研的可玩程序化地形，非 Mojang 算法。
// ============================================================================
#include "worldgen.h"
#include "end_layout.h"
#include "nether_fortress.h"
#include "worldgen_sites.h"
#include "villager_sites.h"
#include "structure_starts.h"
#include "nearest_site.h"
#include "../bridge/attrs.h"
#include "../bridge/biome_overrides.h"
#include "../bridge/store.h"

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

#include "terrain_noise.h"
#include "leveldat.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "nbt.h"
#include "tags_data.h"

namespace mc::worldgen {
namespace {

// ---------------------------------------------------------------- 确定性哈希
using noise::mix64;
using noise::unit01;
using noise::unit_signed;
using noise::smoothstep;
using noise::value_noise2;
using noise::fbm2;

constexpr std::uint64_t rotl64(std::uint64_t v, int n) noexcept {
    return (v << n) | (v >> (64 - n));
}

// Split the coordinate mix so all ore samples in one column share x/z.
constexpr std::uint64_t hash_column(std::uint64_t seed, std::int64_t x, std::int64_t z,
                                    std::uint64_t salt) noexcept {
    return seed ^ (salt * 0xD6E8FEB86659FD93ULL)
        ^ mix64(static_cast<std::uint64_t>(x) * 0x9E3779B97F4A7C15ULL)
        ^ mix64(static_cast<std::uint64_t>(z) * 0x165667B19E3779F9ULL);
}

constexpr std::uint64_t hash_y(std::int64_t y) noexcept {
    return rotl64(mix64(static_cast<std::uint64_t>(y) * 0xC2B2AE3D27D4EB4FULL), 21);
}

constexpr auto kHeightHashes = [] {
    std::array<std::uint64_t, kMaxY - kMinY + 1> values{};
    for (int y = kMinY; y <= kMaxY; ++y) values[y - kMinY] = hash_y(y);
    return values;
}();

inline std::uint64_t hash3(std::uint64_t seed, std::int64_t x, std::int64_t y,
                           std::int64_t z, std::uint64_t salt) noexcept {
    return mix64(hash_column(seed, x, z, salt) ^ hash_y(y));
}

// A 16x16 chunk spans at most two 28-block lattice intervals per axis.
// Cache each lattice point once. Preserve the old x -> y -> z interpolation
// order, including for negative coordinates and the offset second field.
constexpr int kTerrainCeiling = 150;
constexpr int kCaveOffsetY = 11;
constexpr int kCavePlanes = (kTerrainCeiling - kMinY + kCaveOffsetY) / 16 + 2;
constexpr auto kCaveWeights = [] {
    std::array<double, 16> weights{};
    for (int i = 0; i < 16; ++i) weights[i] = smoothstep(i / 16.0);
    return weights;
}();

struct CaveColumn {
    double near_z[kCavePlanes], far_z[kCavePlanes], uz;

    double sample(int y) const noexcept {
        const int i = (y - kMinY) >> 4;
        const double uy = kCaveWeights[y & 15];
        const double e = near_z[i] + (near_z[i + 1] - near_z[i]) * uy;
        const double f = far_z[i] + (far_z[i + 1] - far_z[i]) * uy;
        return e + (f - e) * uz;
    }
};

class CaveField {
    struct Axis {
        int start;
        int cell[16];
        double weights[16];

        explicit Axis(int base) : start(static_cast<int>(std::floor(base / 28.0))) {
            for (int i = 0; i < 16; ++i) {
                const double scaled = (base + i) / 28.0;
                const double index = std::floor(scaled);
                cell[i] = static_cast<int>(index) - start;
                weights[i] = smoothstep(scaled - index);
            }
        }
    };
    Axis x_, z_;
    double grid_[3][3][kCavePlanes];

public:
    CaveField(std::uint64_t seed, int base_x, int base_z, std::uint64_t salt)
            : x_(base_x), z_(base_z) {
        for (int z = 0; z < 3; ++z) {
            for (int x = 0; x < 3; ++x) {
                const auto key = hash_column(seed, x_.start + x, z_.start + z, salt);
                for (int i = 0; i < kCavePlanes; ++i) {
                    grid_[z][x][i] = unit_signed(mix64(key ^ hash_y(kMinY / 16 + i)));
                }
            }
        }
    }

    CaveColumn column(int lx, int lz) const noexcept {
        const int x = x_.cell[lx], z = z_.cell[lz];
        const double u = x_.weights[lx];
        CaveColumn out;
        out.uz = z_.weights[lz];
        for (int i = 0; i < kCavePlanes; ++i) {
            const double a = grid_[z][x][i], b = grid_[z + 1][x][i];
            out.near_z[i] = a + (grid_[z][x + 1][i] - a) * u;
            out.far_z[i] = b + (grid_[z + 1][x + 1][i] - b) * u;
        }
        return out;
    }
};

// ---------------------------------------------------------------- 地形/群系
inline double as_double(int v) noexcept { return static_cast<double>(v); }

using Continental = noise::Field<3, 1, 280>;
using Hills = noise::Field<3, 2, 72>;
using Detail = noise::Field<2, 3, 20>;

int base_height(double cont, double hills, double detail) noexcept {
    const double raw = 70.0 + cont * 46.0 + hills * 30.0 + detail * 5.0;
    // round half up（确定性；不用 std::round 的银行家舍入）
    long long h = static_cast<long long>(std::floor(raw + 0.5));
    if (h < -60) h = -60;
    if (h > kTerrainCeiling) h = kTerrainCeiling;
    return static_cast<int>(h);
}

int base_height_from_seed(std::uint64_t seed, int wx, int wz) noexcept {
    return base_height(Continental::sample(seed, wx, wz), Hills::sample(seed, wx, wz),
                       Detail::sample(seed, wx, wz));
}

// 第 123 轮：河流带（陆地 63..80 高度带内，沿 2D 噪声零带下切至 61 → 水面 y=62..63）。
bool river_band(std::uint64_t seed, int wx, int wz, int base_h) noexcept {
    if (base_h < kSeaLevel || base_h > 80) return false;
    const double rv = fbm2(seed, as_double(wx) / 200.0, as_double(wz) / 170.0, 2, 8);
    return std::abs(rv) < 0.030;
}

bool lake_band(std::uint64_t seed, int wx, int wz, int base_h) noexcept;
bool lake_at(std::uint64_t seed, int wx, int wz) noexcept;

int carve_water(std::uint64_t seed, int wx, int wz, int h) noexcept {
    if (river_band(seed, wx, wz, h)) return 61; // 河床 y=61；水 y=62..63
    if (lake_band(seed, wx, wz, h)) return 61;  // 湖床 y=61；水 y=62..63
    return h;
}

int height_from_seed(std::uint64_t seed, int wx, int wz) noexcept {
    return carve_water(seed, wx, wz, base_height_from_seed(seed, wx, wz));
}

bool river_at(std::uint64_t seed, int wx, int wz) noexcept {
    return river_band(seed, wx, wz, base_height_from_seed(seed, wx, wz));
}

// 第 130 轮：湖泊（陆地 63..80 高度带内的 2D 噪声团块；非河流带；下切至 61 →
// 水面 y=62..63、湖床沙/砾/黏土、群系 Ocean、高度图 128）。团块边缘由次级噪声扰动。
bool lake_band(std::uint64_t seed, int wx, int wz, int base_h) noexcept {
    if (base_h < kSeaLevel || base_h > 76) return false; // 仅低地（63..76）
    const double lv = fbm2(seed, as_double(wx) / 96.0, as_double(wz) / 78.0, 2, 9);
    // abs(edge) <= 1. Only a narrow band can cross the threshold.
    if (lv < 0.75) return false;
    if (lv > 0.85) return true;
    const double edge = fbm2(seed, as_double(wx) / 22.0, as_double(wz) / 22.0, 2, 10);
    return lv + edge * 0.04 > 0.80;
}

bool lake_at(std::uint64_t seed, int wx, int wz) noexcept {
    const int h = base_height_from_seed(seed, wx, wz);
    return !river_band(seed, wx, wz, h) && lake_band(seed, wx, wz, h);
}

Biome climate_biome(std::uint64_t seed, int wx, int wz) noexcept {
    const double moisture =
        fbm2(seed, as_double(wx) / 140.0, as_double(wz) / 140.0, 2, 6);
    // 第 114 轮：温度噪声（波长 230）划分 寒带(taiga/snowy_plains) / 温带 / 干旱(desert)；
    // 暖湿(swamp) 需 moisture > 0.24 且非寒带。
    const double temperature =
        fbm2(seed, as_double(wx) / 230.0, as_double(wz) / 230.0, 2, 7);
    if (temperature < -0.16) {
        return moisture > 0.0 ? Biome::Taiga : Biome::SnowyPlains;
    }
    // 第 115 轮：badlands(极干热) / desert(干热) / jungle(暖湿) / swamp(温湿) /
    // savanna(暖中湿) 依次判定；其余仍 forest/plains。
    if (temperature > 0.20 && moisture < -0.26) return Biome::Badlands;
    if (temperature > 0.16 && moisture < -0.10) return Biome::Desert;
    if (temperature > 0.20 && moisture > 0.20) return Biome::Jungle;
    if (temperature > -0.02 && moisture > 0.32) return Biome::Swamp;
    if (temperature > 0.06 && moisture >= -0.10 && moisture <= 0.06) return Biome::Savanna;
    return moisture > -0.05 ? Biome::Forest : Biome::Plains;
}

Biome biome_from_height(std::uint64_t seed, int wx, int wz, int h) noexcept {
    if (h < kSeaLevel) return h < 48 ? Biome::DeepOcean : Biome::Ocean;
    if (h <= 65) return Biome::Beach;
    if (h >= 88) return Biome::Hills;
    return climate_biome(seed, wx, wz);
}

// A /locate query tests one biome. Reject other climate zones before
// evaluating the more expensive terrain, river and lake fields.
bool matches_biome(std::uint64_t seed, int x, int z, Biome target) noexcept {
    switch (target) {
        case Biome::DeepOcean: return base_height_from_seed(seed, x, z) < 48;
        case Biome::Hills: return base_height_from_seed(seed, x, z) >= 88;
        case Biome::Ocean: {
            const int h = height_from_seed(seed, x, z);
            return h >= 48 && h < kSeaLevel;
        }
        case Biome::Beach: {
            const int h = height_from_seed(seed, x, z);
            return h >= kSeaLevel && h <= 65;
        }
        case Biome::Count: return false;
        default:
            if (climate_biome(seed, x, z) != target) return false;
            const int h = height_from_seed(seed, x, z);
            return h > 65 && h < 88;
    }
}

// 简单洞穴：两条互相独立的 3D 噪声同时接近 0 形成隧道（约 5% 地下格）。
bool is_cave(const CaveColumn& primary, const CaveColumn& secondary, int y) noexcept {
    const double n1 = primary.sample(y);
    if (n1 <= -0.07 || n1 >= 0.07) return false;
    const double n2 = secondary.sample(y + kCaveOffsetY);
    return n2 > -0.07 && n2 < 0.07;
}

// 海洋表层沙/砾石斑块（波长 5 格）。
bool ocean_gravel(std::uint64_t seed, int wx, int wz) noexcept {
    return value_noise2(seed, as_double(wx) / 5.0, as_double(wz) / 5.0, 60) > 0.1;
}

// 基岩渐变层：y=-64 恒定；-63/-62/-61 概率 60%/35%/15%。
bool sparse_bedrock(std::uint64_t seed, int wx, int y, int wz) noexcept {
    const double r = unit01(hash3(seed, wx, y, wz, 70));
    if (y == -63) return r < 0.60;
    if (y == -62) return r < 0.35;
    if (y == -61) return r < 0.15;
    return false;
}

// Only the dense initial terrain pass takes this shortcut. Structures and
// decorations still use emit(), including the internal carve sentinel.
class TerrainWriter {
    const ChunkSink& sink_;
    std::uint16_t* sections_[kSections]{};
public:
    explicit TerrainWriter(const ChunkSink& sink) noexcept : sink_(sink) {}

    void write(int x, int y, int z, std::uint16_t state) {
        if (!state) return;
        const int index = (y - kMinY) >> 4;
        auto& blocks = sections_[index];
        if (!blocks) {
            if (!sink_.acquire_section) {
                sink_.emit(sink_.ctx, x, y, z, state);
                return;
            }
            blocks = sink_.acquire_section(sink_.ctx, index);
        }
        blocks[((y & 15) * 16 + z) * 16 + x] = state;
    }
};

// ---------------------------------------------------------------- 方块表
struct BlockPalette {
    std::uint16_t bedrock = 0;
    std::uint16_t stone = 0;
    std::uint16_t dirt = 0;
    std::uint16_t grass = 0;
    std::uint16_t sand = 0;
    std::uint16_t gravel = 0;
    std::uint16_t water = 0;
    std::uint16_t coal_ore = 0;
    std::uint16_t iron_ore = 0;
    std::uint16_t copper_ore = 0;
    // 第 112 轮：扩展矿种（gold/redstone/diamond/lapis/emerald）。
    std::uint16_t gold_ore = 0;
    std::uint16_t redstone_ore = 0;
    std::uint16_t diamond_ore = 0;
    std::uint16_t lapis_ore = 0;
    std::uint16_t emerald_ore = 0;
    std::uint16_t oak_log = 0;
    std::uint16_t oak_leaves = 0;
    // 第 112 轮：树种（birch/spruce）与地表植被（short_grass/花）。
    std::uint16_t birch_log = 0;
    std::uint16_t birch_leaves = 0;
    std::uint16_t spruce_log = 0;
    std::uint16_t spruce_leaves = 0;
    // 第 124 轮：金合欢（savanna 平顶/斜枝树）。
    std::uint16_t acacia_log = 0;
    std::uint16_t acacia_leaves = 0;
    // 第 112b 轮：深层深板岩（y<0）与深板岩矿；深层洞穴岩浆囊。
    std::uint16_t deepslate = 0;
    std::uint16_t deepslate_coal_ore = 0;
    std::uint16_t deepslate_iron_ore = 0;
    std::uint16_t deepslate_copper_ore = 0;
    std::uint16_t deepslate_gold_ore = 0;
    std::uint16_t deepslate_redstone_ore = 0;
    std::uint16_t deepslate_diamond_ore = 0;
    std::uint16_t deepslate_lapis_ore = 0;
    // 第 114 轮：新群系地表（沙漠砂岩/仙人掌/枯灌木；雪层；蓝花）。
    std::uint16_t sandstone = 0;
    std::uint16_t cactus = 0;
    std::uint16_t dead_bush = 0;
    std::uint16_t snow = 0;
    std::uint16_t blue_orchid = 0;
    // 第 115 轮：恶地红沙/陶瓦带；丛林西瓜。
    std::uint16_t red_sand = 0;
    std::uint16_t terracotta = 0;
    std::uint16_t orange_terracotta = 0;
    std::uint16_t yellow_terracotta = 0;
    std::uint16_t white_terracotta = 0;
    std::uint16_t brown_terracotta = 0;
    std::uint16_t light_gray_terracotta = 0;
    std::uint16_t red_terracotta = 0;
    std::uint16_t melon = 0;
    // 第 116 轮：地表水塘（沼泽/平原/森林/热带草原/丛林）、海洋黏土、南瓜。
    std::uint16_t clay = 0;
    std::uint16_t pumpkin = 0;
    std::uint16_t short_grass = 0;
    std::uint16_t short_upper = 0;
    std::uint16_t dandelion = 0;
    std::uint16_t poppy = 0;
    std::uint16_t cornflower = 0;
    // B2 维度方块（nether / end）
    std::uint16_t netherrack = 0;
    std::uint16_t soul_sand = 0;
    std::uint16_t soul_soil = 0;
    std::uint16_t lava = 0;
    std::uint16_t glowstone = 0;
    std::uint16_t quartz_ore = 0;
    std::uint16_t magma_block = 0;
    std::uint16_t blackstone = 0;
    std::uint16_t end_stone = 0;
    std::uint16_t obsidian = 0;
    std::uint16_t spike_fire = 0;
    std::uint16_t spike_bars[16]{};
    // 第 117 轮：下界古残骸/下界金矿/下界石英/灵魂火；末地紫颂。
    std::uint16_t ancient_debris = 0;
    std::uint16_t nether_gold_ore = 0;
    std::uint16_t nether_quartz_ore = 0;
    std::uint16_t chorus_plant = 0;
    std::uint16_t chorus_flower = 0;
    // 第 119 轮：末地外岛/末地城（紫珀块、末地烛）。
    std::uint16_t purpur_block = 0;
    std::uint16_t end_rod = 0;
    // 第 157 轮（round 114）：末地船（端石砖饰带/舱顶；purpur/end_stone/end_rod/white_wool 复用）。
    std::uint16_t end_stone_bricks = 0;
    // 第 118 轮：下界群系地表（绯红/诡异菌岩、玄武岩）。
    std::uint16_t crimson_nylium = 0;
    std::uint16_t warped_nylium = 0;
    std::uint16_t basalt = 0;
    std::uint16_t crimson_fungus = 0;
    std::uint16_t warped_fungus = 0;
    std::uint16_t crimson_roots = 0;
    std::uint16_t warped_roots = 0;
    // 第 120 轮：下界要塞桥（下界砖 + 下界砖栅栏）。
    std::uint16_t nether_bricks = 0;
    std::uint16_t nether_brick_fence = 0;
    fortress::Materials fortress_blocks{};
    // 第 162 轮（round 117）：下界堡垒遗迹（磨制黑石/黑石砖/雕纹黑石/镀金黑石；黑石/金块/菌光体复用）。
    std::uint16_t polished_blackstone = 0;
    std::uint16_t polished_blackstone_bricks = 0;
    std::uint16_t chiseled_polished_blackstone = 0;
    std::uint16_t gilded_blackstone = 0;
    // 第 122 轮：废弃传送门（黑曜石框/哭黑曜石/金块）。
    std::uint16_t crying_obsidian = 0;
    std::uint16_t gold_block = 0;
    // 第 125 轮：下界巨型菌（菌柄/疣块/菌光体）。
    std::uint16_t crimson_stem = 0;
    std::uint16_t warped_stem = 0;
    std::uint16_t crimson_wart_block = 0;
    std::uint16_t warped_wart_block = 0;
    std::uint16_t shroomlight = 0;
    // 第 126 轮：村庄（木板/圆石/玻璃/火把）。
    std::uint16_t oak_planks = 0;
    std::uint16_t cobblestone = 0;
    std::uint16_t glass = 0;
    std::uint16_t torch = 0;
    // 第 131 轮：村庄农田（湿润耕地 + 成熟小麦）。
    // 第 134 轮（round 98）：农田多样化——成熟胡萝卜/马铃薯/甜菜根。
    std::uint16_t farmland = 0;
    std::uint16_t wheat = 0;
    std::uint16_t carrots = 0;
    std::uint16_t potatoes = 0;
    std::uint16_t beetroots = 0;
    // 第 127 轮：地下废弃矿井（铁轨/橡木栅栏）。
    std::uint16_t rail = 0;
    std::uint16_t oak_fence = 0;
    // 第 128 轮：紫水晶洞（平滑玄武岩/方解石/紫水晶块/紫水晶母岩）。
    std::uint16_t budding_amethyst = 0;
    std::uint16_t amethyst_block = 0;
    std::uint16_t calcite = 0;
    std::uint16_t smooth_basalt = 0;
    // 第 135 轮（round 103）：地下要塞（石砖走廊 + 末地传送门房间）。
    std::uint16_t stone_bricks = 0;
    std::uint16_t mossy_stone_bricks = 0;
    std::uint16_t cracked_stone_bricks = 0;
    std::uint16_t chiseled_stone_bricks = 0;
    std::uint16_t end_portal_frame = 0;
    std::uint16_t end_portal = 0;
    std::uint16_t iron_bars = 0;
    // 第 139 轮（round 106）：地下试炼密室（凝灰岩厅 + trial_spawner/vault/亮铜灯/铜格栅）。
    std::uint16_t tuff_bricks = 0;
    std::uint16_t polished_tuff = 0;
    std::uint16_t chiseled_tuff = 0;
    std::uint16_t trial_spawner = 0;
    std::uint16_t vault = 0;
    std::uint16_t copper_bulb_lit = 0;
    std::uint16_t copper_grate = 0;
    // 第 141 轮（round 107）：地下远古城市（深板岩砖厅 + 强化深板岩传送门框 + 幽匿/灵魂火/蜡烛）。
    std::uint16_t sculk = 0;
    std::uint16_t reinforced_deepslate = 0;
    std::uint16_t deepslate_bricks = 0;
    std::uint16_t deepslate_tiles = 0;
    std::uint16_t cracked_deepslate_bricks = 0;
    std::uint16_t cracked_deepslate_tiles = 0;
    std::uint16_t polished_deepslate = 0;
    // soul_sand 复用既有 palette 字段（下界灵魂沙谷已初始化）。
    std::uint16_t soul_fire = 0;
    std::uint16_t sculk_catalyst = 0;
    std::uint16_t candle_lit = 0;
    // 第 143 轮（round 108）：沼泽女巫小屋（云杉木板/原木 + 圆石基 + 炼药锅/工作台）。
    std::uint16_t spruce_planks = 0;
    std::uint16_t cauldron = 0;
    std::uint16_t crafting_table = 0;
    // 第 149 轮（round 110）：丛林神庙（苔石新增；stone_bricks/chiseled_stone_bricks 复用
    // 第 135 轮要塞 palette 字段）。
    std::uint16_t mossy_cobblestone = 0;
    // 第 151 轮（round 111）：掠夺者前哨（深色橡木原木/木板/白羊毛；圆石/橡木栅栏/铁栏/工作台复用）。
    std::uint16_t dark_oak_log = 0;
    std::uint16_t dark_oak_planks = 0;
    std::uint16_t white_wool = 0;
    // 第 155 轮（round 113）：雪屋（雪块/浮冰/冰/白地毯/熔炉；工作台复用）。
    std::uint16_t snow_block = 0;
    std::uint16_t packed_ice = 0;
    std::uint16_t ice = 0;
    std::uint16_t white_carpet = 0;
    std::uint16_t furnace = 0;
    // 第 159 轮（round 115）：林地府邸（书架新增；深色橡木/圆石/玻璃/火把/工作台/白地毯复用）。
    std::uint16_t bookshelf = 0;
    // 第 164 轮（round 118）：古迹废墟（泥砖/夯土/砂土/淡蓝赤陶新增；砾石/赤陶/苔石/圆石/橡木栅栏复用）。
    std::uint16_t mud_bricks = 0;
    std::uint16_t packed_mud = 0;
    std::uint16_t coarse_dirt = 0;
    std::uint16_t light_blue_terracotta = 0;
    // 第 173 轮（round 122）：海底废墟（苔石砖/裂纹石砖/雕纹砂岩/切制砂岩新增；石砖/砂岩/沙/砾石复用）
    // 与埋藏宝藏（箱子新增；无 BlockEntity/战利品）。
    std::uint16_t chiseled_sandstone = 0;
    std::uint16_t cut_sandstone = 0;
    std::uint16_t chest = 0;
    // 第 175 轮（round 124）：雪屋地下室（酿造台/梯子新增；炼药锅/圆石/苔石/箱子复用）。
    std::uint16_t brewing_stand = 0;
    std::uint16_t ladder = 0;
    // 第 177 轮（round 125）：化石（骨块；煤矿/下界岩等复用）。
    std::uint16_t bone_block = 0;
    // 第 166 轮（round 119）：海底神殿（海晶石/海晶石砖/暗海晶石/海晶灯）。
    std::uint16_t prismarine = 0;
    std::uint16_t prismarine_bricks = 0;
    std::uint16_t dark_prismarine = 0;
    std::uint16_t sea_lantern = 0;
    std::uint16_t village_head = 0, village_foot = 0;
    std::uint16_t jobs[std::size(mc::mobs::villager::stations)]{};
    bool ok = false;
};

std::uint16_t default_state_of(const char* name) {
    const int idx = mc_reg_find_block(name);
    if (idx < 0) return 0;
    const std::uint32_t st = mc_reg_block_default_state(static_cast<std::uint32_t>(idx));
    return st <= 0xFFFFu ? static_cast<std::uint16_t>(st) : 0;
}

std::uint16_t state_with(const char* name, const char* const* keys,
                         const char* const* vals, std::uint32_t n,
                         std::uint16_t fallback) {
    const int idx = mc_reg_find_block(name);
    if (idx < 0) return fallback;
    const std::uint32_t st =
        mc_reg_state_of(static_cast<std::uint32_t>(idx), keys, vals, n);
    if (st != 0 && st <= 0xFFFFu) return static_cast<std::uint16_t>(st);
    return fallback;
}

const BlockPalette& palette() {
    static const BlockPalette p = [] {
        BlockPalette out;
        out.bedrock = default_state_of("bedrock");
        {
            const char* keys[] = {"facing","occupied","part"};
            const char* vals[] = {"north","false","foot"};
            out.village_foot = state_with("red_bed",keys,vals,3,0);
            vals[2] = "head";
            out.village_head = state_with("red_bed",keys,vals,3,0);
            for (std::size_t i=0; i<std::size(out.jobs); ++i) {
                const auto* key = mc::mobs::villager::stations[i];
                if (key) out.jobs[i] = default_state_of(key);
            }
        }
        out.stone = default_state_of("stone");
        out.dirt = default_state_of("dirt");
        out.grass = default_state_of("grass_block");
        out.sand = default_state_of("sand");
        out.gravel = default_state_of("gravel");
        {
            const char* keys[] = {"level"};
            const char* vals[] = {"0"};
            out.water = state_with("water", keys, vals, 1, default_state_of("water"));
        }
        out.coal_ore = default_state_of("coal_ore");
        out.iron_ore = default_state_of("iron_ore");
        out.copper_ore = default_state_of("copper_ore");
        out.gold_ore = default_state_of("gold_ore");
        out.redstone_ore = default_state_of("redstone_ore");
        out.diamond_ore = default_state_of("diamond_ore");
        out.lapis_ore = default_state_of("lapis_ore");
        out.emerald_ore = default_state_of("emerald_ore");
        out.deepslate = default_state_of("deepslate");
        out.deepslate_coal_ore = default_state_of("deepslate_coal_ore");
        out.deepslate_iron_ore = default_state_of("deepslate_iron_ore");
        out.deepslate_copper_ore = default_state_of("deepslate_copper_ore");
        out.deepslate_gold_ore = default_state_of("deepslate_gold_ore");
        out.deepslate_redstone_ore = default_state_of("deepslate_redstone_ore");
        out.deepslate_diamond_ore = default_state_of("deepslate_diamond_ore");
        out.deepslate_lapis_ore = default_state_of("deepslate_lapis_ore");
        out.sandstone = default_state_of("sandstone");
        out.cactus = default_state_of("cactus");
        out.dead_bush = default_state_of("dead_bush");
        {
            const char* keys[] = {"layers"};
            const char* vals[] = {"1"};
            out.snow = state_with("snow", keys, vals, 1, default_state_of("snow"));
        }
        out.blue_orchid = default_state_of("blue_orchid");
        out.red_sand = default_state_of("red_sand");
        out.terracotta = default_state_of("terracotta");
        out.orange_terracotta = default_state_of("orange_terracotta");
        out.yellow_terracotta = default_state_of("yellow_terracotta");
        out.white_terracotta = default_state_of("white_terracotta");
        out.brown_terracotta = default_state_of("brown_terracotta");
        out.light_gray_terracotta = default_state_of("light_gray_terracotta");
        out.red_terracotta = default_state_of("red_terracotta");
        out.melon = default_state_of("melon");
        out.clay = default_state_of("clay");
        out.pumpkin = default_state_of("pumpkin");
        {
            const char* keys[] = {"axis"};
            const char* vals[] = {"y"};
            out.oak_log = state_with("oak_log", keys, vals, 1, default_state_of("oak_log"));
            out.birch_log = state_with("birch_log", keys, vals, 1, default_state_of("birch_log"));
            out.spruce_log = state_with("spruce_log", keys, vals, 1, default_state_of("spruce_log"));
        }
        {
            const char* keys[] = {"distance", "persistent", "waterlogged"};
            const char* vals[] = {"1", "false", "false"};
            out.oak_leaves = state_with("oak_leaves", keys, vals, 3,
                                        default_state_of("oak_leaves"));
            out.birch_leaves = state_with("birch_leaves", keys, vals, 3,
                                          default_state_of("birch_leaves"));
            out.spruce_leaves = state_with("spruce_leaves", keys, vals, 3,
                                           default_state_of("spruce_leaves"));
            out.acacia_leaves = state_with("acacia_leaves", keys, vals, 3,
                                           default_state_of("acacia_leaves"));
        }
        out.acacia_log = default_state_of("acacia_log");
        {
            const char* keys[] = {"half"};
            const char* vals[] = {"lower"};
            out.short_grass = state_with("short_grass", keys, vals, 1,
                                         default_state_of("short_grass"));
            const char* ukeys[] = {"half"};
            const char* uvals[] = {"upper"};
            out.short_upper = state_with("short_grass", ukeys, uvals, 1, 0);
        }
        out.dandelion = default_state_of("dandelion");
        out.poppy = default_state_of("poppy");
        out.cornflower = default_state_of("cornflower");
        out.netherrack = default_state_of("netherrack");
        out.soul_sand = default_state_of("soul_sand");
        out.soul_soil = default_state_of("soul_soil");
        {
            const char* keys[] = {"level"};
            const char* vals[] = {"0"};
            out.lava = state_with("lava", keys, vals, 1, default_state_of("lava"));
        }
        out.glowstone = default_state_of("glowstone");
        out.quartz_ore = default_state_of("nether_quartz_ore");
        out.magma_block = default_state_of("magma_block");
        out.blackstone = default_state_of("blackstone");
        out.end_stone = default_state_of("end_stone");
        out.obsidian = default_state_of("obsidian");
        out.spike_fire = default_state_of("fire");
        for (unsigned mask = 0; mask < 16; ++mask) {
            const auto values = end_layout::bar_values(mask);
            out.spike_bars[mask] = state_with("iron_bars", end_layout::kBarKeys, values.data(), 5, 0);
        }
        out.ancient_debris = default_state_of("ancient_debris");
        out.nether_gold_ore = default_state_of("nether_gold_ore");
        out.nether_quartz_ore = default_state_of("nether_quartz_ore");
        out.chorus_plant = default_state_of("chorus_plant");
        out.chorus_flower = default_state_of("chorus_flower");
        out.purpur_block = default_state_of("purpur_block");
        out.end_rod = default_state_of("end_rod");
        out.end_stone_bricks = default_state_of("end_stone_bricks");
        out.crimson_nylium = default_state_of("crimson_nylium");
        out.warped_nylium = default_state_of("warped_nylium");
        out.basalt = default_state_of("basalt");
        out.crimson_fungus = default_state_of("crimson_fungus");
        out.warped_fungus = default_state_of("warped_fungus");
        out.crimson_roots = default_state_of("crimson_roots");
        out.warped_roots = default_state_of("warped_roots");
        out.nether_bricks = default_state_of("nether_bricks");
        out.nether_brick_fence = default_state_of("nether_brick_fence");
        {
            auto& materials = out.fortress_blocks;
            materials.brick = out.nether_bricks;
            const auto fence = [&](unsigned mask) {
                const auto values = end_layout::bar_values(mask);
                return state_with("nether_brick_fence", end_layout::kBarKeys, values.data(), 5,
                                  out.nether_brick_fence ? out.nether_brick_fence : out.nether_bricks);
            };
            materials.rail_x = fence(12);
            materials.rail_z = fence(3);
            const auto stairs = [&](const char* face) {
                const char* keys[]{"facing","half","shape","waterlogged"};
                const char* values[]{face,"bottom","straight","false"};
                return state_with("nether_brick_stairs",keys,values,4,out.nether_bricks);
            };
            materials.north_stairs = stairs("north");
            materials.south_stairs = stairs("south");
            materials.lamp = out.glowstone;
            materials.sand = out.soul_sand;
            materials.spawner = default_state_of("spawner");
            const char* keys[]{"age"};
            const char* values[]{"3"};
            materials.wart = state_with("nether_wart",keys,values,1,0);
        }
        out.crying_obsidian = default_state_of("crying_obsidian");
        out.gold_block = default_state_of("gold_block");
        out.crimson_stem = default_state_of("crimson_stem");
        out.warped_stem = default_state_of("warped_stem");
        // 绯红菌盖用 nether_wart_block（原版无 crimson_wart_block 方块）。
        out.crimson_wart_block = default_state_of("nether_wart_block");
        out.warped_wart_block = default_state_of("warped_wart_block");
        out.shroomlight = default_state_of("shroomlight");
        // 第 162 轮（round 117）：下界堡垒遗迹。
        out.polished_blackstone = default_state_of("polished_blackstone");
        out.polished_blackstone_bricks = default_state_of("polished_blackstone_bricks");
        out.chiseled_polished_blackstone = default_state_of("chiseled_polished_blackstone");
        out.gilded_blackstone = default_state_of("gilded_blackstone");
        out.oak_planks = default_state_of("oak_planks");
        out.cobblestone = default_state_of("cobblestone");
        out.glass = default_state_of("glass");
        out.torch = default_state_of("torch");
        {
            const char* keys[] = {"moisture"};
            const char* vals[] = {"7"};
            out.farmland = state_with("farmland", keys, vals, 1,
                                      default_state_of("farmland"));
        }
        {
            const char* keys[] = {"age"};
            const char* vals[] = {"7"};
            out.wheat = state_with("wheat", keys, vals, 1, default_state_of("wheat"));
            out.carrots = state_with("carrots", keys, vals, 1, default_state_of("carrots"));
            out.potatoes = state_with("potatoes", keys, vals, 1, default_state_of("potatoes"));
        }
        {
            const char* keys[] = {"age"};
            const char* vals[] = {"3"};
            out.beetroots = state_with("beetroots", keys, vals, 1,
                                       default_state_of("beetroots"));
        }
        out.rail = default_state_of("rail");
        out.oak_fence = default_state_of("oak_fence");
        out.budding_amethyst = default_state_of("budding_amethyst");
        out.amethyst_block = default_state_of("amethyst_block");
        out.calcite = default_state_of("calcite");
        out.smooth_basalt = default_state_of("smooth_basalt");
        // 第 135 轮（round 103）：地下要塞方块（缺任一则跳过要塞选址，不伪造）。
        out.stone_bricks = default_state_of("stone_bricks");
        out.mossy_stone_bricks = default_state_of("mossy_stone_bricks");
        out.cracked_stone_bricks = default_state_of("cracked_stone_bricks");
        out.chiseled_stone_bricks = default_state_of("chiseled_stone_bricks");
        // 末地传送门框架默认态 eye=false, facing=north；具体朝向/眼睛在结构里用 state_with。
        out.end_portal_frame = default_state_of("end_portal_frame");
        out.end_portal = default_state_of("end_portal");
        out.iron_bars = default_state_of("iron_bars");
        // 第 139 轮（round 106）：试炼密室方块（缺 tuff 族/spawner/vault 则跳过选址）。
        out.tuff_bricks = default_state_of("tuff_bricks");
        out.polished_tuff = default_state_of("polished_tuff");
        out.chiseled_tuff = default_state_of("chiseled_tuff");
        out.trial_spawner = default_state_of("trial_spawner");
        out.vault = default_state_of("vault");
        {
            const char* keys[] = {"lit", "powered"};
            const char* vals[] = {"true", "false"};
            out.copper_bulb_lit = state_with("copper_bulb", keys, vals, 2,
                                             default_state_of("copper_bulb"));
        }
        out.copper_grate = default_state_of("copper_grate");
        // 第 141 轮（round 107）：远古城市方块（缺关键方块则跳过选址，不伪造）。
        out.sculk = default_state_of("sculk");
        out.reinforced_deepslate = default_state_of("reinforced_deepslate");
        out.deepslate_bricks = default_state_of("deepslate_bricks");
        out.deepslate_tiles = default_state_of("deepslate_tiles");
        out.cracked_deepslate_bricks = default_state_of("cracked_deepslate_bricks");
        out.cracked_deepslate_tiles = default_state_of("cracked_deepslate_tiles");
        out.polished_deepslate = default_state_of("polished_deepslate");
        out.soul_fire = default_state_of("soul_fire");
        out.sculk_catalyst = default_state_of("sculk_catalyst");
        {
            const char* keys[] = {"lit", "waterlogged"};
            const char* vals[] = {"true", "false"};
            out.candle_lit = state_with("candle", keys, vals, 2,
                                        default_state_of("candle"));
        }
        // 第 143 轮（round 108）：女巫小屋方块（spruce_log/cobblestone 复用既有字段）。
        out.spruce_planks = default_state_of("spruce_planks");
        out.cauldron = default_state_of("cauldron");
        out.crafting_table = default_state_of("crafting_table");
        // 第 149 轮（round 110）：丛林神庙方块（cobblestone/stone_bricks/chiseled_stone_bricks
        // 复用既有字段；仅 mossy_cobblestone 新增）。
        out.mossy_cobblestone = default_state_of("mossy_cobblestone");
        // 第 151 轮（round 111）：掠夺者前哨方块（圆石/橡木栅栏/铁栏/工作台复用既有字段）。
        {
            const char* keys[] = {"axis"};
            const char* vals[] = {"y"};
            out.dark_oak_log = state_with("dark_oak_log", keys, vals, 1,
                                          default_state_of("dark_oak_log"));
        }
        out.dark_oak_planks = default_state_of("dark_oak_planks");
        out.white_wool = default_state_of("white_wool");
        // 第 155 轮（round 113）：雪屋方块。
        out.snow_block = default_state_of("snow_block");
        out.packed_ice = default_state_of("packed_ice");
        out.ice = default_state_of("ice");
        out.white_carpet = default_state_of("white_carpet");
        out.furnace = default_state_of("furnace");
        // 第 159 轮（round 115）：林地府邸书架。
        out.bookshelf = default_state_of("bookshelf");
        // 第 164 轮（round 118）：古迹废墟。
        out.mud_bricks = default_state_of("mud_bricks");
        out.packed_mud = default_state_of("packed_mud");
        out.coarse_dirt = default_state_of("coarse_dirt");
        out.light_blue_terracotta = default_state_of("light_blue_terracotta");
        // 第 173 轮（round 122）：海底废墟 + 埋藏宝藏。
        out.chiseled_sandstone = default_state_of("chiseled_sandstone");
        out.cut_sandstone = default_state_of("cut_sandstone");
        out.chest = default_state_of("chest");
        out.brewing_stand = default_state_of("brewing_stand");
        out.ladder = default_state_of("ladder");
        out.bone_block = default_state_of("bone_block");
        // 第 166 轮（round 119）：海底神殿。
        out.prismarine = default_state_of("prismarine");
        out.prismarine_bricks = default_state_of("prismarine_bricks");
        out.dark_prismarine = default_state_of("dark_prismarine");
        out.sea_lantern = default_state_of("sea_lantern");
        // 必需方块：缺任一则拒绝生成（不伪造/不静默降级）。
        out.ok = out.bedrock != 0 && out.stone != 0 && out.dirt != 0 &&
                 out.grass != 0 && out.sand != 0 && out.gravel != 0 && out.water != 0;
        return out;
    }();
    return p;
}

std::uint16_t stone_or_ore(std::uint64_t column, int y,
                           const BlockPalette& p, Biome biome) noexcept {
    const auto hash = mix64(column ^ kHeightHashes[y - kMinY]);
    const bool deep = y < 0;
    const auto base = deep && p.deepslate != 0 ? p.deepslate : p.stone;
    // All cumulative ore thresholds are below 1/32. Most blocks need no
    // float conversion, height predicates or ore registry lookups.
    if (hash >> 59) return base;
    const double r = unit01(hash);
    auto pick = [&](std::uint16_t deep_state, std::uint16_t normal) -> std::uint16_t {
        return (deep && deep_state != 0) ? deep_state : normal;
    };
    if (p.coal_ore != 0 && y < 96 && r < 0.0055) {
        return pick(p.deepslate_coal_ore, p.coal_ore);
    }
    if (p.iron_ore != 0 && y < 64 && r < 0.0090) {
        return pick(p.deepslate_iron_ore, p.iron_ore);
    }
    if (p.copper_ore != 0 && y >= -16 && y < 96 && r < 0.0120) {
        return pick(p.deepslate_copper_ore, p.copper_ore);
    }
    // 第 112 轮：扩展矿种（累计概率；保持既有 coal/iron/copper 阈值不变）。
    if (p.gold_ore != 0 && y < 32 && r < 0.0150) {
        return pick(p.deepslate_gold_ore, p.gold_ore);
    }
    if (p.redstone_ore != 0 && y < 16 && r < 0.0185) {
        return pick(p.deepslate_redstone_ore, p.redstone_ore);
    }
    if (p.diamond_ore != 0 && y < 16 && r < 0.0205) {
        return pick(p.deepslate_diamond_ore, p.diamond_ore);
    }
    if (p.lapis_ore != 0 && y >= -32 && y < 32 && r < 0.0220) {
        return pick(p.deepslate_lapis_ore, p.lapis_ore);
    }
    if (p.emerald_ore != 0 && biome == Biome::Hills && y >= 32 && y < 120 && r < 0.0228) {
        return p.emerald_ore;
    }
    return base;
}

// ---------------------------------------------------------------- 群系 wire id
// All name/ID conversions use the same registry, including IDs not produced by
// the terrain generator. Registry names have static storage duration.
const mc::net::GeneratedRegistry* biome_registry() noexcept {
    static const auto* registry = []() -> const mc::net::GeneratedRegistry* {
        const auto* regs = mc::net::tags_generated_core_registries();
        for (std::size_t i = 0; i < mc::net::tags_generated_core_registry_count(); ++i) {
            if (std::strcmp(regs[i].key, "minecraft:worldgen/biome") == 0) return &regs[i];
        }
        return nullptr;
    }();
    return registry;
}

struct BiomeWireIds {
    std::uint32_t ids[kBiomeCount] = {35, 13, 3, 40, 21, 62}; // vanilla 字典序回退
};

const BiomeWireIds& biome_wire_ids() {
    static const BiomeWireIds resolved = [] {
        BiomeWireIds out{};
        for (int b = 0; b < kBiomeCount; ++b) {
            const auto id = mc_worldgen_biome_wire_id(biome_key(static_cast<Biome>(b)));
            if (id >= 0) out.ids[b] = static_cast<std::uint32_t>(id);
        }
        return out;
    }();
    return resolved;
}

// ---------------------------------------------------------------- 树
struct TreeCell {
    int x;
    int y;
    int z;
};

double tree_chance(Biome biome) noexcept {
    switch (biome) {
        case Biome::Forest: return 0.030;
        case Biome::Hills: return 0.008;
        case Biome::Plains: return 0.004;
        case Biome::Taiga: return 0.038;
        case Biome::SnowyPlains: return 0.008;
        case Biome::Swamp: return 0.045;
        case Biome::Jungle: return 0.060;
        case Biome::Savanna: return 0.012;
        default: return 0.0; // desert / badlands 无树
    }
}

bool is_trunk_cell(const std::vector<TreeCell>& trunks, int x, int y, int z) noexcept {
    for (const auto& c : trunks) {
        if (c.x == x && c.y == y && c.z == z) return true;
    }
    return false;
}

} // namespace

// ============================================================================
//  公开接口
// ============================================================================
const char* biome_key(Biome biome) noexcept {
    switch (biome) {
        case Biome::Ocean: return "minecraft:ocean";
        case Biome::DeepOcean: return "minecraft:deep_ocean";
        case Biome::Beach: return "minecraft:beach";
        case Biome::Plains: return "minecraft:plains";
        case Biome::Forest: return "minecraft:forest";
        case Biome::Hills: return "minecraft:windswept_hills";
        case Biome::Desert: return "minecraft:desert";
        case Biome::Taiga: return "minecraft:taiga";
        case Biome::SnowyPlains: return "minecraft:snowy_plains";
        case Biome::Swamp: return "minecraft:swamp";
        case Biome::Jungle: return "minecraft:jungle";
        case Biome::Savanna: return "minecraft:savanna";
        case Biome::Badlands: return "minecraft:badlands";
        default: return "minecraft:plains";
    }
}

// /fillbiome：任意群系 key → 线缆 biome id（生成注册表 minecraft:worldgen/biome 序）。
int biome_wire_id_any_key(const char* key) {
    if (!key || !*key) return -1;
    static const auto ids = [] {
        std::unordered_map<std::string_view, int> table;
        if (const auto* reg = biome_registry()) {
            table.reserve(reg->entry_count);
            for (std::size_t i = 0; i < reg->entry_count; ++i) {
                table.emplace(reg->entries[i], static_cast<int>(i));
            }
        }
        return table;
    }();
    const auto it = ids.find(key);
    return it == ids.end() ? -1 : it->second;
}

int biome_wire_id_for_key(const char* key) {
    if (key == nullptr) return -1;
    for (int b = 0; b < kBiomeCount; ++b) {
        if (std::strcmp(biome_key(static_cast<Biome>(b)), key) == 0) {
            return static_cast<int>(biome_wire_ids().ids[b]);
        }
    }
    return -1;
}

int biome_wire_id(Biome biome) {
    const int idx = static_cast<int>(biome);
    if (idx < 0 || idx >= kBiomeCount) return 40; // plains
    return static_cast<int>(biome_wire_ids().ids[idx]);
}

int height_at(std::int64_t seed, int wx, int wz) {
    return height_from_seed(static_cast<std::uint64_t>(seed), wx, wz);
}

Biome biome_at(std::int64_t seed, int wx, int wz) {
    const std::uint64_t s = static_cast<std::uint64_t>(seed);
    const int h = height_from_seed(s, wx, wz);
    return biome_from_height(s, wx, wz, h);
}

int env_switch() {
    const char* raw = std::getenv("MCCHAJIAN_WORLDGEN");
    if (raw == nullptr || raw[0] == '\0') return -1; // 默认：自动
    char buf[16];
    std::size_t n = 0;
    for (; raw[n] != '\0' && n + 1 < sizeof(buf); ++n) {
        char c = raw[n];
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
        buf[n] = c;
    }
    buf[n] = '\0';
    if (std::strcmp(buf, "0") == 0 || std::strcmp(buf, "false") == 0 ||
        std::strcmp(buf, "off") == 0 || std::strcmp(buf, "no") == 0) {
        return 0;
    }
    return 1;
}

bool env_enabled() { return env_switch() != 0; }

int env_structure_protocol() noexcept {
    const char* raw = std::getenv("MCCHAJIAN_WORLDGEN_STRUCTURE_PROTOCOL");
    if (!raw || raw[0] != '7' || raw[1] < '0' || raw[1] > '9' ||
        raw[2] < '0' || raw[2] > '9' || raw[3] != '\0') return 774;
    const int protocol = 700 + (raw[1] - '0') * 10 + (raw[2] - '0');
    return (protocol >= 755 && protocol <= 766) ? protocol : 774;
}

bool env_seed(std::int64_t* out) {
    if (out == nullptr) return false;
    const char* raw = std::getenv("MCCHAJIAN_WORLDGEN_SEED");
    if (raw == nullptr || raw[0] == '\0') return false;
    errno = 0;
    char* end = nullptr;
    const int base = (raw[0] == '0' && (raw[1] == 'x' || raw[1] == 'X')) ? 16 : 10;
    const long long v = std::strtoll(raw, &end, base);
    if (end == raw || *end != '\0' || errno == ERANGE) return false;
    *out = static_cast<std::int64_t>(v);
    return true;
}

bool is_overworld_region(const char* region_dir) {
    if (region_dir == nullptr || region_dir[0] == '\0') return false;
    std::error_code ec;
    std::filesystem::path p = std::filesystem::path(region_dir).lexically_normal();
    for (const auto& part : p) {
        const std::string name = part.string();
        if (name == "DIM-1" || name == "DIM1") return false;
    }
    (void)ec;
    return true;
}

namespace {
std::string level_dat_path(const char* region_dir) {
    if (region_dir == nullptr || region_dir[0] == '\0') return {};
    std::filesystem::path p = std::filesystem::path(region_dir).lexically_normal();
    if (!p.has_filename()) p = p.parent_path();
    if (p.has_filename() && p.filename() == "region") p = p.parent_path();
    // B2：DIM-1/region 或 DIM1/region → 世界根（level.dat 在根目录）。
    if (p.has_filename() && (p.filename() == "DIM-1" || p.filename() == "DIM1")) {
        p = p.parent_path();
    }
    if (p.empty()) return {};
    return (p / "level.dat").string();
}

// 检查 level.dat 的 overworld generator.type 是否明确为 minecraft:flat。
// 需要独立判断（而不是只看 flat_preset.data_version）：带 features=1 / 自定义图层
// 的 flat 世界不被 flat::load_preset 识别，但它仍是 flat 世界——必须保持既有
// missing 语义、绝不能被 worldgen 当成 noise 世界生成（flat_chunk_completion.py
// 的 features=1 用例即此路径）。
bool leveldat_generator_is_flat(const std::string& path) {
    if (path.empty()) return false;
    std::ifstream file(path, std::ios::binary);
    if (!file) return false;
    std::vector<std::uint8_t> bytes((std::istreambuf_iterator<char>(file)),
                                    std::istreambuf_iterator<char>());
    if (bytes.empty()) return false;
    std::vector<std::uint8_t> raw;
    std::string err;
    if (!mc_nbt::gzip_decompress(bytes.data(), bytes.size(), raw, err)) return false;
    mc_nbt_tag* root = mc_nbt_parse(raw.data(), raw.size());
    if (root == nullptr) return false;
    struct Guard {
        mc_nbt_tag* tree;
        ~Guard() { mc_nbt_free(tree); }
    } guard{root};
    mc_nbt_tag* data = mc_nbt_find(root, "Data");
    if (data == nullptr || mc_nbt_type(data) != MC_NBT_COMPOUND) return false;
    mc_nbt_tag* gen = mc_nbt_find(data, "WorldGenSettings");
    if (gen == nullptr) gen = mc_nbt_find(data, "world_gen_settings");
    mc_nbt_tag* dims = mc_nbt_find(gen, "dimensions");
    mc_nbt_tag* overworld = mc_nbt_find(dims, "minecraft:overworld");
    mc_nbt_tag* generator = mc_nbt_find(overworld, "generator");
    const char* type = mc_nbt_get_string(mc_nbt_find(generator, "type"));
    return type != nullptr && std::strcmp(type, "minecraft:flat") == 0;
}
} // namespace

Config resolve_config(const char* region_dir, bool flat_world, int dimension) {
    Config out;
    out.seed = kDefaultSeed;
    const int sw = env_switch();
    const std::string ld_path = level_dat_path(region_dir);
    // A custom flat preset may have unsupported layers or enabled features.
    // Its clients still require the flat spawn flag even with worldgen off.
    out.flat_overworld = dimension == 0 && is_overworld_region(region_dir) &&
                         (flat_world || leveldat_generator_is_flat(ld_path));
    if (sw == 0 || out.flat_overworld) return out;
    mc_leveldat ld{};
    const bool ld_ok =
        !ld_path.empty() && mc_leveldat_load(ld_path.c_str(), &ld) == MC_LEVELDAT_OK;
    // B2：下界/末地由本实现生成（即使 overworld 是 flat 或 region 目录尚不存在）。
    // seed 仍来自真实 level.dat（读不到时显式 =1 或默认常量）。
    if (dimension == static_cast<int>(Dim::Nether) ||
        dimension == static_cast<int>(Dim::End)) {
        out.enabled = true;
        out.level_dat_ok = ld_ok;
        std::int64_t seed_override = 0;
        if (env_seed(&seed_override)) out.seed = seed_override;
        else if (ld_ok && ld.has_random_seed != 0) out.seed = ld.random_seed;
        else out.seed = kDefaultSeed;
        return out;
    }
    if (!is_overworld_region(region_dir)) return out; // overworld 路径仅 overworld
    const bool has_ld_seed = ld_ok && ld.has_random_seed != 0;
    // 自动模式要求 level.dat 可解析（真实存档）；显式 =1 允许无 level.dat（seed 常量）。
    out.enabled = (sw == 1) || ld_ok;
    out.level_dat_ok = ld_ok;
    if (!out.enabled) return out;
    std::int64_t seed_override = 0;
    if (env_seed(&seed_override)) out.seed = seed_override;
    else if (has_ld_seed) out.seed = ld.random_seed;
    else out.seed = kDefaultSeed;
    return out;
}

namespace {
using sites::Kind;

// Record only the writes of this feature, including deliberately carved space.
// Rejected placements contribute no pieces. Local terrain writes stay unchanged.
class PieceWriter {
    const ChunkSink& sink_;
    const int kind_, cx_, cz_;
    std::size_t index_ = SIZE_MAX;
public:
    PieceWriter(const ChunkSink& sink, Kind kind, int cx, int cz)
        : sink_(sink), kind_(static_cast<int>(kind)), cx_(cx), cz_(cz) {}

    void write(int lx, int y, int lz, std::uint16_t state) {
        sink_.emit(sink_.ctx, lx, y, lz, state);
        if (!sink_.pieces || !state) return;
        const int x = cx_ * 16 + lx, z = cz_ * 16 + lz;
        if (index_ == SIZE_MAX) {
            index_ = sink_.pieces->size();
            sink_.pieces->push_back({kind_, cx_, cz_, {x, y, z, x, y, z}});
            return;
        }
        auto& b = (*sink_.pieces)[index_].bounds;
        b[0] = std::min(b[0], x); b[3] = std::max(b[3], x);
        b[1] = std::min(b[1], y); b[4] = std::max(b[4], y);
        b[2] = std::min(b[2], z); b[5] = std::max(b[5], z);
    }
};

bool pond_at(std::uint64_t seed, int x, int z, int h, Biome b) {
    if (h < 66 || h >= 88) return false;
    double chance;
    switch (b) {
        case Biome::Swamp: chance = 0.10; break;
        case Biome::Jungle: chance = 0.05; break;
        case Biome::Plains:
        case Biome::Forest:
        case Biome::Savanna: chance = 0.04; break;
        default: return false;
    }
    return unit01(hash3(seed, x, 8, z, 61)) < chance;
}

// Match the block-state registries used by the wire adapter. Only generation
// and searches for *new* sites use this rule. Never replace blocks in a save.
constexpr bool available_in_palette(Kind kind, int protocol) noexcept {
    if (kind == Kind::Trial) return protocol >= 767; // vault, trial spawner, copper bulb
    if (kind == Kind::Ancient || kind == Kind::Trail) return protocol >= 759; // sculk, packed mud
    return true;
}

// Both callers use the same palette gates, including when a block is unavailable.
struct SiteContext {
    std::uint64_t seed;
    int cx, cz;
    const BlockPalette& p;
    int structure_protocol = 774;

    std::uint64_t roll(int layer, int salt) const {
        return hash3(seed, cx, layer, cz, salt);
    }

    bool supports(Kind kind) const {
        if (!available_in_palette(kind, structure_protocol)) return false;
        switch (kind) {
            case Kind::Portal:
                return p.netherrack != 0 && p.obsidian != 0 && p.gold_block != 0;
            case Kind::Village:
                return p.oak_planks != 0 && p.cobblestone != 0 && p.glass != 0 && p.torch != 0
                    && p.oak_log != 0;
            case Kind::Pyramid:
                return p.orange_terracotta != 0 && p.sandstone != 0 && p.gold_block != 0;
            case Kind::Hut:
                return p.spruce_planks != 0 && p.spruce_log != 0 && p.cobblestone != 0
                    && p.cauldron != 0 && p.crafting_table != 0;
            case Kind::Temple:
                return p.mossy_cobblestone != 0 && p.cobblestone != 0 && p.stone_bricks != 0
                    && p.chiseled_stone_bricks != 0;
            case Kind::Outpost:
                return p.dark_oak_log != 0 && p.dark_oak_planks != 0 && p.white_wool != 0
                    && p.oak_fence != 0 && p.iron_bars != 0 && p.cobblestone != 0
                    && p.crafting_table != 0;
            case Kind::Ship:
                return p.oak_planks != 0 && p.spruce_planks != 0 && p.spruce_log != 0
                    && p.oak_fence != 0 && p.white_wool != 0 && p.sandstone != 0;
            case Kind::Igloo:
                return p.snow_block != 0 && p.packed_ice != 0 && p.ice != 0 && p.white_carpet != 0
                    && p.furnace != 0 && p.crafting_table != 0;
            case Kind::Mansion:
                return p.dark_oak_log != 0 && p.dark_oak_planks != 0 && p.cobblestone != 0
                    && p.glass != 0 && p.torch != 0 && p.crafting_table != 0
                    && p.white_carpet != 0 && p.bookshelf != 0;
            case Kind::Trail:
                return p.mud_bricks != 0 && p.packed_mud != 0 && p.coarse_dirt != 0
                    && p.gravel != 0 && p.terracotta != 0 && p.white_terracotta != 0
                    && p.yellow_terracotta != 0 && p.brown_terracotta != 0
                    && p.light_blue_terracotta != 0 && p.mossy_cobblestone != 0
                    && p.cobblestone != 0 && p.oak_fence != 0;
            case Kind::Mineshaft:
                return p.rail != 0 && p.oak_fence != 0 && p.oak_planks != 0 && p.torch != 0;
            case Kind::Stronghold:
                return p.stone_bricks != 0 && p.end_portal_frame != 0;
            case Kind::Trial:
                return p.tuff_bricks != 0 && p.polished_tuff != 0 && p.chiseled_tuff != 0
                    && p.trial_spawner != 0 && p.vault != 0;
            case Kind::Ancient:
                return p.sculk != 0 && p.reinforced_deepslate != 0 && p.deepslate_bricks != 0
                    && p.deepslate_tiles != 0 && p.soul_sand != 0 && p.soul_fire != 0;
            case Kind::Monument:
                return p.prismarine != 0 && p.prismarine_bricks != 0
                    && p.dark_prismarine != 0 && p.sea_lantern != 0;
            case Kind::Ruin:
                return p.mossy_stone_bricks != 0 && p.cracked_stone_bricks != 0
                    && p.chiseled_sandstone != 0 && p.cut_sandstone != 0 && p.sandstone != 0
                    && p.stone_bricks != 0 && p.chiseled_stone_bricks != 0 && p.sand != 0
                    && p.gravel != 0;
            case Kind::Treasure:
                return p.chest != 0;
            case Kind::Bastion:
                return p.polished_blackstone != 0
                    && p.polished_blackstone_bricks != 0
                    && p.chiseled_polished_blackstone != 0 && p.gilded_blackstone != 0
                    && p.gold_block != 0 && p.shroomlight != 0 && p.blackstone != 0;
            case Kind::Fortress:
                return p.nether_bricks != 0;
            case Kind::Fossil:
                return p.bone_block != 0;
            case Kind::EndCity:
                return p.end_stone != 0;
            default: return false;
        }
    }
};

struct ChunkTerrain : SiteContext {
    const int (&heights)[16][16];
    const Biome (&biomes)[16][16];
    const bool (&ponds)[16][16];

    int height(int x, int z) const { return heights[z][x]; }
    Biome biome(int x, int z, int) const { return biomes[z][x]; }
    bool pond(int x, int z, int, Biome) const { return ponds[z][x]; }
};

// No full-chunk initialisation or cache clears on a hash miss. Passing the sampled
// height to biome() also avoids resampling negative heights as a cache sentinel.
struct SearchTerrain : SiteContext {
    int height(int x, int z) const {
        return height_from_seed(seed, cx * 16 + x, cz * 16 + z);
    }
    Biome biome(int x, int z, int h) const {
        return biome_from_height(seed, cx * 16 + x, cz * 16 + z, h);
    }
    bool pond(int x, int z, int h, Biome b) const {
        return pond_at(seed, cx * 16 + x, cz * 16 + z, h, b);
    }
};
}  // namespace

int generate_chunk(std::int64_t seed, int cx, int cz, const ChunkSink& sink,
                   char* err, std::size_t err_n) {
    if (err != nullptr && err_n != 0) err[0] = '\0';
    if (sink.emit == nullptr) {
        if (err != nullptr && err_n != 0) std::snprintf(err, err_n, "worldgen: null sink");
        return -1;
    }
    const BlockPalette& p = palette();
    if (!p.ok) {
        if (err != nullptr && err_n != 0) {
            std::snprintf(err, err_n, "worldgen: required block missing in registry");
        }
        return -1;
    }
    const std::uint64_t s = static_cast<std::uint64_t>(seed);
    const int base_x = cx * 16;
    const int base_z = cz * 16;

    int heights[16][16];
    Biome biomes[16][16];
    bool ponds[16][16];
    const Continental::Tile continental(s, base_x, base_z);
    const Hills::Tile hills(s, base_x, base_z);
    const Detail::Tile detail(s, base_x, base_z);
    for (int lz = 0; lz < 16; ++lz) {
        for (int lx = 0; lx < 16; ++lx) {
            const int wx = base_x + lx;
            const int wz = base_z + lz;
            const int base = base_height(continental(lx, lz), hills(lx, lz), detail(lx, lz));
            const int h = carve_water(s, wx, wz, base);
            heights[lz][lx] = h;
            biomes[lz][lx] = biome_from_height(s, wx, wz, h);
            ponds[lz][lx] = pond_at(s, wx, wz, h, biomes[lz][lx]);
        }
    }
    const ChunkTerrain terrain{{s, cx, cz, p, env_structure_protocol()}, heights, biomes, ponds};
    const auto surface = sites::surface(terrain);
    TerrainWriter writer(sink);
    const CaveField caves(s, base_x, base_z, 101);
    const CaveField tunnels(s, base_x + 37, base_z + 53, 202);

    // ---- 1) 地形（基岩/石/矿/洞穴/表层/水） ---------------------------------
    for (int lz = 0; lz < 16; ++lz) {
        for (int lx = 0; lx < 16; ++lx) {
            const int wx = base_x + lx;
            const int wz = base_z + lz;
            const int h = heights[lz][lx];
            const Biome b = biomes[lz][lx];
            const int top_y = h >= kSeaLevel ? h : kSeaLevel;
            const bool ocean = h < kSeaLevel;
            const bool beach = b == Biome::Beach;
            const bool desert = b == Biome::Desert;
            const bool badlands = b == Biome::Badlands;
            const bool pond = ponds[lz][lx];
            const auto primary = caves.column(lx, lz);
            const auto secondary = tunnels.column(lx, lz);
            const auto ores = hash_column(s, wx, wz, 80);
            const bool gravel_top = ocean && ocean_gravel(s, wx, wz);
            const bool clay_top = ocean && !gravel_top
                    && unit01(hash3(s, wx, 9, wz, 62)) < 0.10;
            for (int y = kMinY; y <= top_y; ++y) {
                std::uint16_t state = 0;
                if (y > h) {
                    state = p.water;
                } else if (y == kMinY) {
                    state = p.bedrock;
                } else if (y >= -63 && y <= -61 && sparse_bedrock(s, wx, y, wz)) {
                    state = p.bedrock;
                } else if (y >= h - 3) {
                    // 表层：h 以及其下 3 层（h-3..h）。
                    if (y == h) {
                        if (pond && p.water != 0) state = p.water;
                        else if (ocean) state = gravel_top ? p.gravel
                                : (clay_top && p.clay != 0 ? p.clay : p.sand);
                        else if (badlands && p.red_sand != 0) state = p.red_sand;
                        else if (beach || desert) state = p.sand;
                        else state = p.grass;
                    } else {
                        if (ocean) state = gravel_top ? p.gravel
                                : (clay_top && p.clay != 0 ? p.clay : p.sand);
                        else if (badlands && p.red_sand != 0) state = p.red_sand;
                        else if (beach || desert) state = p.sand;
                        else state = p.dirt;
                    }
                } else if (y >= -56 && y <= h - 8 && is_cave(primary, secondary, y)) {
                    // 第 112b 轮：深层洞穴（-56..-40）少量岩浆囊（真实 lava[level=0]）。
                    // 第 121 轮：中层洞穴（-30..-10）少量水囊（真实 water[level=0]）。
                    if (y <= -40 && p.lava != 0
                            && unit01(hash3(s, wx, y, wz, 82)) < 0.040) {
                        state = p.lava;
                    } else if (y >= -30 && y <= -10 && p.water != 0
                               && unit01(hash3(s, wx, y, wz, 83)) < 0.050) {
                        state = p.water;
                    } else {
                        state = 0; // 洞穴（空气，不回调）
                    }
                } else if (desert && p.sandstone != 0 && y >= h - 8 && y <= h - 4) {
                    // 沙漠：表层沙下 5 层砂岩（h-8..h-4），其下再入石/深板岩。
                    state = p.sandstone;
                } else if (badlands && y >= h - 15 && y <= h - 4) {
                    // 恶地：h-4..h-15 为 3 格一层的陶瓦色带（按列哈希偏移）；其下石/深板岩。
                    const std::uint16_t bands[7] = {p.terracotta, p.orange_terracotta,
                                                    p.yellow_terracotta, p.white_terracotta,
                                                    p.brown_terracotta, p.light_gray_terracotta,
                                                    p.red_terracotta};
                    const int off = static_cast<int>(hash3(s, wx, 0, wz, 90) % 7u);
                    const int idx = ((y - (h - 15)) / 3 + off) % 7;
                    state = bands[idx] != 0 ? bands[idx] : p.red_sand;
                } else {
                    state = stone_or_ore(ores, y, p, b);
                }
                writer.write(lx, y, lz, state);
            }
        }
    }

    // ---- 第 128 轮：地下紫水晶洞（球壳，中心本地 5..10、y 2..18；区块哈希 1/16） ----
    //   半径 5 球（d2<=25）：d2>16 smooth_basalt；>12 calcite；>8 amethyst_block；
    //   >5 budding_amethyst；d2<=5 carve 空气。球体完整落在本区块内（中心 5..10）。
    if (p.budding_amethyst != 0 && p.amethyst_block != 0 && p.calcite != 0
            && p.smooth_basalt != 0) {
        const std::uint64_t gh = hash3(s, cx, 940, cz, 436);
        if ((gh % 16u) == 0) {
            const int glx = 5 + static_cast<int>((gh >> 8) % 6u);   // 5..10
            const int glz = 5 + static_cast<int>((gh >> 12) % 6u);  // 5..10
            const int gy0 = 2 + static_cast<int>((gh >> 16) % 17u); // 2..18
            for (int dy = -5; dy <= 5; ++dy) {
                for (int dz = -5; dz <= 5; ++dz) {
                    for (int dx = -5; dx <= 5; ++dx) {
                        const int d2 = dx * dx + dy * dy + dz * dz;
                        if (d2 > 25) continue;
                        const int lx = glx + dx;
                        const int lz = glz + dz;
                        const int y = gy0 + dy;
                        if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < 0 || y > 319) {
                            continue;
                        }
                        std::uint16_t st;
                        if (d2 > 16) st = p.smooth_basalt;
                        else if (d2 > 12) st = p.calcite;
                        else if (d2 > 8) st = p.amethyst_block;
                        else if (d2 > 5) st = p.budding_amethyst;
                        else st = 0xFFFFu; // carve 空气
                        sink.emit(sink.ctx, lx, y, lz, st);
                    }
                }
            }
        }
    }

    // ---- 第 127 轮：地下废弃矿井（3x3x16 走廊；y0 33..42；区块哈希 1/8） ----
    //   走廊沿 x 或 z 轴贯穿本区块；carve 哨兵 0xFFFF 挖空 3x3 空间；y0-1 木板地面；
    //   中心铁轨；轴向 4/10 处两侧橡木栅栏支柱（y0+1..+2）；轴向 2/8/14 侧火把。
    if (const auto site = sites::underground(terrain, Kind::Mineshaft);
        site.kind == Kind::Mineshaft) {
            PieceWriter piece(sink, Kind::Mineshaft, cx, cz);
        const int y0 = site.base_y;
        const bool along_x = site.along_x;
        const int off = site.offset;
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < 0 || y > 319) return;
            piece.write(lx, y, lz, st);
        };
        for (int a = 0; a < 16; ++a) {
            for (int lane = 0; lane < 3; ++lane) {
                const int lx = along_x ? a : off + lane;
                const int lz = along_x ? off + lane : a;
                for (int dy = 0; dy <= 2; ++dy) {
                    piece.write(lx, y0 + dy, lz, 0xFFFFu); // carve 空气
                }
                emit_at(lx, y0 - 1, lz, p.oak_planks); // 木板地面
            }
            const int clx = along_x ? a : off + 1;
            const int clz = along_x ? off + 1 : a;
            emit_at(clx, y0, clz, p.rail); // 中心铁轨
        }
        for (int a : {4, 10}) {
            for (int lane : {0, 2}) {
                const int lx = along_x ? a : off + lane;
                const int lz = along_x ? off + lane : a;
                for (int dy = 1; dy <= 2; ++dy) {
                    emit_at(lx, y0 + dy, lz, p.oak_fence);
                }
            }
        }
        for (int a : {2, 8, 14}) {
            const int lx = along_x ? a : off;
            const int lz = along_x ? off : a;
            emit_at(lx, y0 + 1, lz, p.torch);
        }
    }

    // ---- 第 135 轮（round 103）：地下要塞（末地传送门房间 + 石砖走廊） ----
    //   区块哈希 1/8（salt 438）；y0∈[-40,-32]，结构 y∈[-40,-28]：远低于地表（生成集
    //   最小 h=34）、高于基岩(-64..-57)，与矿井(y33..42)/紫水晶洞(y2..18)互不重叠。
    //   足迹 x∈[0,12] × z∈[4,12]（13×9，整块在区块内）；要求足迹列 h>=0（海/陆下方均
    //   不接触地表/水位/高度图/树/植被）。布局：9×9 房间（外墙环 x/z∈[4,12]；走道环
    //   x/z=5..11；5×5 框架环 12 个 end_portal_frame：eye=true 2 个（北中/东中），
    //   facing 朝外；**中央 3×3 初始为空气（未激活；round 104 由 acceptor 在 12 眼
    //   激活后写入 end_portal）**；西侧 3 宽走廊 x∈[0,3], z∈[6,10]：地板/侧墙/
    //   端墙/顶棚、z=6/10 各 1 铁栏杆窗、房间两角火把；墙/地/顶按坐标哈希混入
    //   mossy/cracked/chiseled 石砖）。无实体/战利品/刷怪笼/光照传播（既有边界）。
    if (const auto site = sites::underground(terrain, Kind::Stronghold);
        site.kind == Kind::Stronghold) {
            PieceWriter piece(sink, Kind::Stronghold, cx, cz);
        const int y0 = site.base_y;
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < kMinY || y > 319) return;
            piece.write(lx, y, lz, st);
        };
        auto brick = [&](int lx, int lz, int y, std::uint64_t salt) -> std::uint16_t {
            const std::uint32_t m = static_cast<std::uint32_t>(
                hash3(s, base_x + lx, y, base_z + lz, salt) % 100u);
            if (p.mossy_stone_bricks != 0 && m < 16u) return p.mossy_stone_bricks;
            if (p.cracked_stone_bricks != 0 && m < 27u) return p.cracked_stone_bricks;
            if (p.chiseled_stone_bricks != 0 && m < 31u) return p.chiseled_stone_bricks;
            return p.stone_bricks;
        };
        auto frame_state = [&](bool eye, const char* facing) -> std::uint16_t {
            const char* keys[] = {"eye", "facing"};
            const char* vals[] = {eye ? "true" : "false", facing};
            return state_with("end_portal_frame", keys, vals, 2, p.end_portal_frame);
        };
        // 1) 挖空：房间内部 x5..11,z5..11；走廊内部 x1..3,z7..9；门洞 x=4,z7..9（高 3）。
        for (int y = y0 + 1; y <= y0 + 3; ++y) {
            for (int lz = 5; lz <= 11; ++lz) {
                for (int lx = 5; lx <= 11; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
            for (int lx = 1; lx <= 3; ++lx) {
                for (int lz = 7; lz <= 9; ++lz) emit_at(lx, y, lz, 0xFFFFu);
            }
            for (int lz = 7; lz <= 9; ++lz) emit_at(4, y, lz, 0xFFFFu);
        }
        // 2) 地板：房间 9x9 + 走廊 x0..3,z6..10（y0）。
        for (int lz = 4; lz <= 12; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) emit_at(lx, y0, lz, brick(lx, lz, y0, 501));
        }
        for (int lz = 6; lz <= 10; ++lz) {
            for (int lx = 0; lx <= 3; ++lx) emit_at(lx, y0, lz, brick(lx, lz, y0, 502));
        }
        // 3) 房间外墙环（y0+1..y0+3；西墙 x=4,z=7..9 留门洞）。
        for (int y = y0 + 1; y <= y0 + 3; ++y) {
            for (int lz = 4; lz <= 12; ++lz) {
                for (int lx = 4; lx <= 12; ++lx) {
                    if (!(lx == 4 || lx == 12 || lz == 4 || lz == 12)) continue;
                    if (lx == 4 && lz >= 7 && lz <= 9) continue;
                    emit_at(lx, y, lz, brick(lx, lz, y, 503));
                }
            }
        }
        // 4) 顶棚：房间 y0+4（x4..12,z4..12）+ 走廊 y0+4（x0..3,z6..10）。
        for (int lz = 4; lz <= 12; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) emit_at(lx, y0 + 4, lz, brick(lx, lz, y0 + 4, 504));
        }
        for (int lz = 6; lz <= 10; ++lz) {
            for (int lx = 0; lx <= 3; ++lx) emit_at(lx, y0 + 4, lz, brick(lx, lz, y0 + 4, 505));
        }
        // 5) 末地传送门框架环（5x5 去四角 = 12 框架；facing 朝外；eye=true 2 个：
        //    北中 (dx=0,dz=-2) 与东中 (dx=2,dz=0)）。中央 3x3 保持空气（未激活）；
        //    round 104 起由 acceptor 在 12 眼齐后写入 3x3 end_portal。
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                const int ax = dx < 0 ? -dx : dx;
                const int az = dz < 0 ? -dz : dz;
                if (ax != 2 && az != 2) continue;
                if (ax == 2 && az == 2) continue;
                const char* facing = (dz == -2) ? "north" : (dz == 2) ? "south"
                        : (dx == -2) ? "west" : "east";
                const bool eye = (dx == 0 && dz == -2) || (dx == 2 && dz == 0);
                emit_at(8 + dx, y0 + 1, 8 + dz, frame_state(eye, facing));
            }
        }
        // 6) 走廊侧墙 z=6/10（x0..3，y0+1..y0+3；x=2,y0+2 为铁栏杆窗）+ 端墙 x=0（z6..10）。
        for (int y = y0 + 1; y <= y0 + 3; ++y) {
            for (int lx = 0; lx <= 3; ++lx) {
                for (int lz : {6, 10}) {
                    if (p.iron_bars != 0 && lx == 2 && y == y0 + 2) {
                        emit_at(lx, y, lz, p.iron_bars);
                    } else {
                        emit_at(lx, y, lz, brick(lx, lz, y, 506));
                    }
                }
            }
            for (int lz = 6; lz <= 10; ++lz) emit_at(0, y, lz, brick(0, lz, y, 507));
        }
        // 7) 房间两角火把（(5,5)/(11,11) 地面 y0+1）。
        if (p.torch != 0) {
            emit_at(5, y0 + 1, 5, p.torch);
            emit_at(11, y0 + 1, 11, p.torch);
        }
    }

    // ---- 第 139 轮（round 106）：地下试炼密室（凝灰岩厅 + trial_spawner/vault/亮铜灯/铜格栅） ----
    //   区块哈希 1/10（salt 439）；y0∈[-24,-14]，结构 y∈[-24,-9]（地板 y0、内空 y0+1..y0+4、
    //   顶棚 y0+5）——与要塞(-40..-28)/紫水晶洞(2..18)/矿井(33..42)互不重叠；足迹
    //   x,z∈[1,13]（13×13，整块在区块内）；要求足迹列 h>=0（生成集全部满足；结构始终低
    //   于地表/海床 ≥9 格，不改地表/水位/高度图/树/植被）。布局：全封闭凝灰岩厅（地板/
    //   顶棚/外墙环；凝灰岩砖/磨制凝灰岩/雕纹凝灰岩按坐标哈希混砌）；南墙 (7,13) 与东墙
    //   (13,7) 的 y0+2 为 2 个铜格栅窗；中央 (7,7,y0+1) trial_spawner；四角 (3,3)/(3,11)/
    //   (11,3)/(11,11) vault ×4；四向 (7,3)/(7,11)/(3,7)/(11,7) 地面亮铜灯（lit=true,
    //   powered=false）×4。无 BE/实体/战利品/刷怪 AI/试炼流程（既有边界）。
    if (const auto site = sites::underground(terrain, Kind::Trial);
        site.kind == Kind::Trial) {
            PieceWriter piece(sink, Kind::Trial, cx, cz);
        const int y0 = site.base_y;
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < kMinY || y > 319) return;
            piece.write(lx, y, lz, st);
        };
        auto tuff = [&](int lx, int lz, int y, std::uint64_t salt) -> std::uint16_t {
            const std::uint32_t m = static_cast<std::uint32_t>(
                hash3(s, base_x + lx, y, base_z + lz, salt) % 100u);
            if (p.chiseled_tuff != 0 && m < 8u) return p.chiseled_tuff;
            if (p.polished_tuff != 0 && m < 34u) return p.polished_tuff;
            return p.tuff_bricks;
        };
        // 1) 挖空厅内部 x,z∈[2,12]（y0+1..y0+4）。
        for (int y = y0 + 1; y <= y0 + 4; ++y) {
            for (int lz = 2; lz <= 12; ++lz) {
                for (int lx = 2; lx <= 12; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        // 2) 地板（y0）与顶棚（y0+5）：x,z∈[1,13]。
        for (int lz = 1; lz <= 13; ++lz) {
            for (int lx = 1; lx <= 13; ++lx) {
                emit_at(lx, y0, lz, tuff(lx, lz, y0, 511));
                emit_at(lx, y0 + 5, lz, tuff(lx, lz, y0 + 5, 512));
            }
        }
        // 3) 外墙环（x/z=1/13；y0+1..y0+4；全封闭，无门洞）。
        for (int y = y0 + 1; y <= y0 + 4; ++y) {
            for (int lz = 1; lz <= 13; ++lz) {
                for (int lx = 1; lx <= 13; ++lx) {
                    if (!(lx == 1 || lx == 13 || lz == 1 || lz == 13)) continue;
                    emit_at(lx, y, lz, tuff(lx, lz, y, 513));
                }
            }
        }
        // 4) 铜格栅窗：南墙 (7,13)、东墙 (13,7) 的 y0+2。
        if (p.copper_grate != 0) {
            emit_at(7, y0 + 2, 13, p.copper_grate);
            emit_at(13, y0 + 2, 7, p.copper_grate);
        }
        // 5) 功能方块：中央刷新器；四角宝库；四向地面亮铜灯。
        emit_at(7, y0 + 1, 7, p.trial_spawner);
        emit_at(3, y0 + 1, 3, p.vault);
        emit_at(3, y0 + 1, 11, p.vault);
        emit_at(11, y0 + 1, 3, p.vault);
        emit_at(11, y0 + 1, 11, p.vault);
        if (p.copper_bulb_lit != 0) {
            emit_at(7, y0 + 1, 3, p.copper_bulb_lit);
            emit_at(7, y0 + 1, 11, p.copper_bulb_lit);
            emit_at(3, y0 + 1, 7, p.copper_bulb_lit);
            emit_at(11, y0 + 1, 7, p.copper_bulb_lit);
        }
    }

    // ---- 第 141 轮（round 107）：地下远古城市（深板岩砖厅 + 强化深板岩传送门框 + 幽匿） ----
    //   区块哈希 1/10（salt 447）；y0∈[-52,-47]，结构 y∈[y0, y0+6]（地板 y0、内空
    //   y0+1..y0+5、顶棚 y0+6；顶层 y0+6∈[-46,-41]）——位于要塞(-40..-28)之下（间隙≥1）、
    //   基岩(-64..-57)之上，与紫水晶洞(-3..23)/试炼密室(-24..-9)/矿井(33..45)互不重叠；
    //   足迹 x,z∈[1,13]（13×13，整块在区块内）；要求足迹列 h>=0（结构几乎总在地表下；
    //   生成集最小 h=34）。布局：13×13 深板岩砖厅（deepslate_tiles/bricks/cracked/
    //   polished 混砌 + 幽匿斑块）；中央 z=7 平面 5×5 强化深板岩传送门框（16 格环，3×3
    //   开口）；地板 (4,4)/(10,10) 灵魂沙 + (4,y0+1,4)/(10,y0+1,10) 灵魂火；地板
    //   (7,y0+1,3)/(7,y0+1,11) 点亮蜡烛（lit=true）；(2,12)/(12,2) 幽匿催化体；无 BE/
    //   实体/战利品/幽匿扩散/远古城市玩法（既有边界）。
    if (const auto site = sites::underground(terrain, Kind::Ancient);
        site.kind == Kind::Ancient) {
            PieceWriter piece(sink, Kind::Ancient, cx, cz);
        const int y0 = site.base_y;
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < -64 || y > 319) return;
            piece.write(lx, y, lz, st);
        };
        auto dark = [&](int lx, int lz, int y, std::uint64_t salt) -> std::uint16_t {
            const std::uint32_t m = static_cast<std::uint32_t>(
                hash3(s, base_x + lx, y, base_z + lz, salt) % 100u);
            if (p.sculk != 0 && m < 14u) return p.sculk;
            if (p.cracked_deepslate_bricks != 0 && m < 22u) return p.cracked_deepslate_bricks;
            if (p.cracked_deepslate_tiles != 0 && m < 29u) return p.cracked_deepslate_tiles;
            if (p.polished_deepslate != 0 && m < 37u) return p.polished_deepslate;
            if (p.deepslate_bricks != 0 && (m & 1u) == 0u) return p.deepslate_bricks;
            return p.deepslate_tiles;
        };
        // 1) 挖空厅内部 x,z∈[2,12]（y0+1..y0+5）。
        for (int y = y0 + 1; y <= y0 + 5; ++y) {
            for (int lz = 2; lz <= 12; ++lz) {
                for (int lx = 2; lx <= 12; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        // 2) 地板（y0）与顶棚（y0+6）：x,z∈[1,13]；地板 (4,4)/(10,10) 为灵魂沙。
        for (int lz = 1; lz <= 13; ++lz) {
            for (int lx = 1; lx <= 13; ++lx) {
                std::uint16_t fl = dark(lx, lz, y0, 521);
                if ((lx == 4 && lz == 4) || (lx == 10 && lz == 10)) fl = p.soul_sand;
                emit_at(lx, y0, lz, fl);
                emit_at(lx, y0 + 6, lz, dark(lx, lz, y0 + 6, 522));
            }
        }
        // 3) 外墙环（x/z=1/13；y0+1..y0+5）。
        for (int y = y0 + 1; y <= y0 + 5; ++y) {
            for (int lz = 1; lz <= 13; ++lz) {
                for (int lx = 1; lx <= 13; ++lx) {
                    if (!(lx == 1 || lx == 13 || lz == 1 || lz == 13)) continue;
                    emit_at(lx, y, lz, dark(lx, lz, y, 523));
                }
            }
        }
        // 4) 强化深板岩传送门框：z=7 平面 5×5 环（x 5..9，y y0+1..y0+5；3×3 开口）。
        for (int y = y0 + 1; y <= y0 + 5; ++y) {
            for (int lx = 5; lx <= 9; ++lx) {
                const bool ring = (lx == 5 || lx == 9 || y == y0 + 1 || y == y0 + 5);
                if (!ring) continue;
                emit_at(lx, y, 7, p.reinforced_deepslate);
            }
        }
        // 5) 地物：灵魂火 ×2（灵魂沙上）、点亮蜡烛 ×2、幽匿催化体 ×2。
        emit_at(4, y0 + 1, 4, p.soul_fire);
        emit_at(10, y0 + 1, 10, p.soul_fire);
        if (p.candle_lit != 0) {
            emit_at(7, y0 + 1, 3, p.candle_lit);
            emit_at(7, y0 + 1, 11, p.candle_lit);
        }
        if (p.sculk_catalyst != 0) {
            emit_at(2, y0 + 1, 12, p.sculk_catalyst);
            emit_at(12, y0 + 1, 2, p.sculk_catalyst);
        }
    }

    // ---- 2) 地表植被（按群系；树后放置会覆盖冲突格） ----
    //   plains/forest/hills：双格短草 + 花；swamp：短草 + 蓝花/花；desert：仙人掌/枯灌木；
    //   taiga/snowy_plains：雪层（snow[layers=1]）。
    if (p.short_grass != 0 || p.dandelion != 0 || p.poppy != 0 || p.cornflower != 0
            || p.cactus != 0 || p.dead_bush != 0 || p.snow != 0) {
        for (int lz = 0; lz < 16; ++lz) {
            for (int lx = 0; lx < 16; ++lx) {
                const int wx = base_x + lx;
                const int wz = base_z + lz;
                const Biome b = biomes[lz][lx];
                const int h = heights[lz][lx];
                if (b == Biome::Ocean || b == Biome::DeepOcean || b == Biome::Beach) continue;
                if (h < kSeaLevel + 3) continue;
                if (ponds[lz][lx]) continue;
                if (surface.kind == Kind::Portal
                        && std::abs(lx - surface.clx) <= 2
                        && std::abs(lz - surface.clz) <= 2) continue; // 传送门足迹不长植被
                if (surface.kind == Kind::Village
                        && std::abs(lx - surface.clx) <= 4
                        && std::abs(lz - surface.clz) <= 4) continue; // 村庄足迹不长植被
                if (surface.kind == Kind::Pyramid
                        && std::abs(lx - surface.clx) <= 4
                        && std::abs(lz - surface.clz) <= 4) continue; // 金字塔足迹不长植被
                if (surface.kind == Kind::Hut && lx >= 1 && lx <= 7 && lz >= 5 && lz <= 11) continue; // 女巫小屋足迹不长植被
                if (surface.kind == Kind::Temple && lx >= 4 && lx <= 12 && lz >= 4 && lz <= 12) continue; // 丛林神庙足迹不长植被
                if (surface.kind == Kind::Outpost && lx >= 1 && lx <= 10 && lz >= 1 && lz <= 11) continue; // 前哨足迹不长植被
                if (surface.kind == Kind::Ship && lx >= 7 && lx <= 15 && lz >= 7 && lz <= 15) continue; // 船难足迹不长植被
                if (surface.kind == Kind::Igloo && lx >= 4 && lx <= 10 && lz >= 4 && lz <= 10) continue; // 雪屋足迹不长植被
                if (surface.kind == Kind::Mansion && lx >= 0 && lx <= 12 && lz >= 0 && lz <= 12) continue; // 林地府邸足迹不长植被
                if (surface.kind == Kind::Trail && lx >= 0 && lx <= 8 && lz >= 0 && lz <= 8) continue; // 古迹废墟足迹不长植被
                if (sites::ruin.at(cx, cz) && lx >= 9 && lx <= 15 && lz >= 0 && lz <= 6) continue; // 海底废墟足迹不长植被
                const int y = h + 1;
                if (y > kMaxY) continue;
                if (b == Biome::Desert || b == Biome::Badlands) {
                    // 沙漠：仙人掌（1~2 高）+ 枯灌木；恶地：仅枯灌木。
                    const double croll = unit01(hash3(s, wx, 3, wz, 56));
                    if (b == Biome::Desert && p.cactus != 0 && croll < 0.030) {
                        sink.emit(sink.ctx, lx, y, lz, p.cactus);
                        if (y + 1 <= kMaxY && (hash3(s, wx, 6, wz, 57) & 1u) != 0) {
                            sink.emit(sink.ctx, lx, y + 1, lz, p.cactus);
                        }
                    } else if (p.dead_bush != 0
                               && croll < (b == Biome::Desert ? 0.055 : 0.045)) {
                        sink.emit(sink.ctx, lx, y, lz, p.dead_bush);
                    }
                    continue;
                }
                if (b == Biome::Taiga || b == Biome::SnowyPlains) {
                    // 寒带：雪层（无草/花）；云杉为主。
                    if (p.snow != 0 && unit01(hash3(s, wx, 3, wz, 58)) < 0.88) {
                        sink.emit(sink.ctx, lx, y, lz, p.snow);
                    }
                    continue;
                }
                if (b == Biome::Jungle && p.melon != 0
                        && unit01(hash3(s, wx, 7, wz, 59)) < 0.012) {
                    sink.emit(sink.ctx, lx, y, lz, p.melon);
                    continue;
                }
                if ((b == Biome::Plains || b == Biome::Forest || b == Biome::Savanna
                     || b == Biome::Jungle) && p.pumpkin != 0
                        && unit01(hash3(s, wx, 10, wz, 63)) < 0.003) {
                    sink.emit(sink.ctx, lx, y, lz, p.pumpkin);
                    continue;
                }
                const double grass_p = (b == Biome::Plains) ? 0.14
                                       : (b == Biome::Forest ? 0.08
                                          : (b == Biome::Swamp ? 0.18
                                             : (b == Biome::Jungle ? 0.26
                                                : (b == Biome::Savanna ? 0.20 : 0.10))));
                const double roll = unit01(hash3(s, wx, 3, wz, 53));
                bool grass_here = false;
                if (p.short_grass != 0 && roll < grass_p) {
                    sink.emit(sink.ctx, lx, y, lz, p.short_grass);
                    if (y + 1 <= kMaxY && p.short_upper != 0) {
                        sink.emit(sink.ctx, lx, y + 1, lz, p.short_upper);
                    }
                    grass_here = true;
                }
                const double froll = unit01(hash3(s, wx, 4, wz, 54));
                const double flower_p = (b == Biome::Swamp) ? 0.034
                                        : (b == Biome::Jungle ? 0.020
                                           : (b == Biome::Plains ? 0.014
                                              : (b == Biome::Savanna ? 0.012 : 0.010)));
                if (!grass_here && froll < flower_p) {
                    std::uint16_t fl = 0;
                    if (b == Biome::Swamp && p.blue_orchid != 0) {
                        const std::uint64_t pick = hash3(s, wx, 5, wz, 55) % 3;
                        fl = pick == 2 ? (p.cornflower != 0 ? p.cornflower : p.poppy)
                                       : p.blue_orchid;
                    } else if (b == Biome::Jungle && p.blue_orchid != 0) {
                        const std::uint64_t pick = hash3(s, wx, 5, wz, 55) % 3;
                        fl = pick == 0 ? p.blue_orchid
                                       : (pick == 1 ? p.poppy : p.cornflower);
                    } else if (b == Biome::Savanna) {
                        fl = (hash3(s, wx, 5, wz, 55) & 1u) == 0 ? p.dandelion : p.poppy;
                    } else {
                        const std::uint64_t pick = hash3(s, wx, 5, wz, 55) % 3;
                        if (pick == 0) fl = p.dandelion;
                        else if (pick == 1) fl = p.poppy;
                        else fl = p.cornflower != 0 ? p.cornflower : p.poppy;
                    }
                    if (fl != 0) sink.emit(sink.ctx, lx, y, lz, fl);
                }
            }
        }
    }

    // ---- 3) 树（橡树/白桦/云杉；只取本地 x,z∈[2,13]，半径 2 树冠不出区块） ----
    if (p.oak_log != 0 && p.oak_leaves != 0) {
        struct Tree {
            int lx;
            int lz;
            int base_y;
            int trunk_h;
            int kind; // 0 oak, 1 birch, 2 spruce
        };
        std::vector<Tree> trees;
        std::vector<TreeCell> trunks;
        trees.reserve(16);
        trunks.reserve(64);
        for (int lz = 2; lz <= 13; ++lz) {
            for (int lx = 2; lx <= 13; ++lx) {
                const int wx = base_x + lx;
                const int wz = base_z + lz;
                const Biome b = biomes[lz][lx];
                const double chance = tree_chance(b);
                if (chance <= 0.0) continue;
                const int h = heights[lz][lx];
                if (h < kSeaLevel + 3) continue; // 不在水/滩上长树
                if (ponds[lz][lx]) continue;     // 水塘不长树
                if (surface.kind == Kind::Portal
                        && std::abs(lx - surface.clx) <= 2
                        && std::abs(lz - surface.clz) <= 2) continue; // 传送门足迹不长树
                if (surface.kind == Kind::Village
                        && std::abs(lx - surface.clx) <= 3
                        && std::abs(lz - surface.clz) <= 3) continue; // 村庄足迹不长树
                if (surface.kind == Kind::Hut && lx >= 1 && lx <= 7 && lz >= 5 && lz <= 11) continue; // 女巫小屋足迹不长树
                if (surface.kind == Kind::Temple && lx >= 4 && lx <= 12 && lz >= 4 && lz <= 12) continue; // 丛林神庙足迹不长树
                if (surface.kind == Kind::Outpost && lx >= 1 && lx <= 10 && lz >= 1 && lz <= 11) continue; // 前哨足迹不长树
                if (surface.kind == Kind::Ship && lx >= 7 && lx <= 15 && lz >= 7 && lz <= 15) continue; // 船难足迹不长树
                if (surface.kind == Kind::Igloo && lx >= 4 && lx <= 10 && lz >= 4 && lz <= 10) continue; // 雪屋足迹不长树
                if (surface.kind == Kind::Mansion && lx >= 0 && lx <= 12 && lz >= 0 && lz <= 12) continue; // 林地府邸足迹不长树
                if (surface.kind == Kind::Trail && lx >= 0 && lx <= 8 && lz >= 0 && lz <= 8) continue; // 古迹废墟足迹不长树
                if (sites::ruin.at(cx, cz) && lx >= 9 && lx <= 15 && lz >= 0 && lz <= 6) continue; // 海底废墟足迹不长树
                const double roll = unit01(hash3(s, wx, 0, wz, 50));
                if (roll >= chance) continue;
                int kind = 0;
                const double kr = unit01(hash3(s, wx, 2, wz, 52));
                if (b == Biome::Forest) {
                    if (kr < 0.22) kind = 1;
                    else if (kr < 0.38) kind = 2;
                } else if (b == Biome::Hills) {
                    if (kr < 0.30) kind = 2;
                    else if (kr < 0.42) kind = 1;
                } else if (b == Biome::Taiga) {
                    if (kr < 0.62) kind = 2;       // 云杉为主
                    else if (kr < 0.74) kind = 1;
                } else if (b == Biome::SnowyPlains) {
                    if (kr < 0.65) kind = 2;
                } else if (b == Biome::Swamp) {
                    if (kr < 0.70) kind = 0;       // 橡树为主
                    else if (kr < 0.90) kind = 1;
                } else if (b == Biome::Jungle) {
                    if (kr < 0.45) kind = 0;
                    else if (kr < 0.75) kind = 1;
                    else kind = 2;
                } else if (b == Biome::Savanna) {
                    // 第 124 轮：金合欢为主（平顶/斜枝），少量橡树。
                    kind = (kr < 0.65) ? 3 : 0;
                } else {
                    if (kr < 0.15) kind = 1;
                    else if (kr < 0.22) kind = 2;
                }
                int trunk_h = 4 + static_cast<int>(hash3(s, wx, 1, wz, 51) % 3);
                if (kind == 1) trunk_h = 5 + static_cast<int>(hash3(s, wx, 1, wz, 51) % 3);
                else if (kind == 2) trunk_h = 6 + static_cast<int>(hash3(s, wx, 1, wz, 51) % 4);
                else if (kind == 3) trunk_h = 4 + static_cast<int>(hash3(s, wx, 1, wz, 51) % 2);
                trees.push_back(Tree{lx, lz, h, trunk_h, kind});
            }
        }
        auto log_state = [&](int kind) -> std::uint16_t {
            if (kind == 1 && p.birch_log != 0) return p.birch_log;
            if (kind == 2 && p.spruce_log != 0) return p.spruce_log;
            if (kind == 3 && p.acacia_log != 0) return p.acacia_log;
            return p.oak_log;
        };
        auto leaf_state = [&](int kind) -> std::uint16_t {
            if (kind == 1 && p.birch_leaves != 0) return p.birch_leaves;
            if (kind == 2 && p.spruce_leaves != 0) return p.spruce_leaves;
            if (kind == 3 && p.acacia_leaves != 0) return p.acacia_leaves;
            return p.oak_leaves;
        };
        // 先放全部树干（记录占用，避免后放的树叶覆盖先放的树干）。
        for (const auto& t : trees) {
            const std::uint16_t log = log_state(t.kind);
            for (int dy = 1; dy <= t.trunk_h; ++dy) {
                const int y = t.base_y + dy;
                if (y > kMaxY) continue;
                sink.emit(sink.ctx, t.lx, y, t.lz, log);
                trunks.push_back(TreeCell{t.lx, y, t.lz});
            }
            if (t.kind == 3) {
                // 第 124 轮：金合欢斜枝（2 条，沿 8 方向之一，逐级外伸 + 上抬 1）。
                static const int kDirs[8][2] = {
                    {1, 0}, {-1, 0}, {0, 1}, {0, -1},
                    {1, 1}, {1, -1}, {-1, 1}, {-1, -1},
                };
                const int wx = base_x + t.lx;
                const int wz = base_z + t.lz;
                const std::uint64_t bh = hash3(s, wx, 12, wz, 65);
                const int d1 = static_cast<int>(bh % 8u);
                const int d2 = (d1 + 2 + static_cast<int>((bh >> 8) % 3u)) % 8;
                const int y1 = t.base_y + t.trunk_h - 2;
                const int y2 = t.base_y + t.trunk_h - 1;
                for (int b = 0; b < 2; ++b) {
                    const int d = b == 0 ? d1 : d2;
                    const int by = b == 0 ? y1 : y2;
                    for (int st = 1; st <= 2; ++st) {
                        const int bx = t.lx + kDirs[d][0] * st;
                        const int bz = t.lz + kDirs[d][1] * st;
                        const int yy = by + st;
                        if (bx < 0 || bx > 15 || bz < 0 || bz > 15 || yy > kMaxY) continue;
                        sink.emit(sink.ctx, bx, yy, bz, log);
                        trunks.push_back(TreeCell{bx, yy, bz});
                    }
                }
            }
        }
        // 再放树叶：阔叶树（橡/白桦）同橡树冠；云杉为分层锥形冠。
        auto emit_leaf = [&](int lx, int y, int lz, std::uint16_t leaves) {
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < kMinY || y > kMaxY) return;
            if (is_trunk_cell(trunks, lx, y, lz)) return;
            sink.emit(sink.ctx, lx, y, lz, leaves);
        };
        for (const auto& t : trees) {
            const std::uint16_t leaves = leaf_state(t.kind);
            const int top = t.base_y + t.trunk_h;
            if (t.kind == 3) {
                // 金合欢平顶：top+1 半径 2（去角）+ top+2 半径 1（去角）+ 枝端叶簇。
                for (int dy = 1; dy <= 2; ++dy) {
                    const int rad = dy == 1 ? 2 : 1;
                    for (int dx = -rad; dx <= rad; ++dx) {
                        for (int dz = -rad; dz <= rad; ++dz) {
                            if (std::abs(dx) == rad && std::abs(dz) == rad) continue;
                            emit_leaf(t.lx + dx, top + dy, t.lz + dz, leaves);
                        }
                    }
                }
                for (const auto& c : trunks) {
                    if (std::abs(c.x - t.lx) > 2 || std::abs(c.z - t.lz) > 2) continue;
                    if (c.y >= top - 1 && c.y <= top) {
                        for (int dx = -1; dx <= 1; ++dx) {
                            for (int dz = -1; dz <= 1; ++dz) {
                                if (std::abs(dx) + std::abs(dz) > 1) continue;
                                emit_leaf(c.x + dx, c.y + 1, c.z + dz, leaves);
                            }
                        }
                    }
                }
                continue;
            }
            if (t.kind == 2) {
                // 云杉：从顶向下半径 1/2/2/1 的锥形层（去角），跨 4 层。
                for (int dy = 0; dy <= 3; ++dy) {
                    const int rad = (dy == 0 || dy == 3) ? 1 : 2;
                    for (int dx = -rad; dx <= rad; ++dx) {
                        for (int dz = -rad; dz <= rad; ++dz) {
                            if (std::abs(dx) == rad && std::abs(dz) == rad) continue;
                            emit_leaf(t.lx + dx, top - dy, t.lz + dz, leaves);
                        }
                    }
                }
                continue;
            }
            for (int dy = -1; dy <= 0; ++dy) {
                for (int dx = -2; dx <= 2; ++dx) {
                    for (int dz = -2; dz <= 2; ++dz) {
                        if (std::abs(dx) == 2 && std::abs(dz) == 2) continue; // 去角
                        emit_leaf(t.lx + dx, top + dy, t.lz + dz, leaves);
                    }
                }
            }
            for (int dx = -1; dx <= 1; ++dx) {
                for (int dz = -1; dz <= 1; ++dz) {
                    emit_leaf(t.lx + dx, top + 1, t.lz + dz, leaves);
                }
            }
            for (int dx = -1; dx <= 1; ++dx) {
                for (int dz = -1; dz <= 1; ++dz) {
                    if (std::abs(dx) + std::abs(dz) > 1) continue; // 十字
                    emit_leaf(t.lx + dx, top + 2, t.lz + dz, leaves);
                }
            }
        }
    }
    // ---- 第 121 轮：沙漠水井（确定性：中心列沙漠 + h∈[66,84] + 区块哈希 1/9） ----
    //   5x5 砂岩台（y=h+1，中心水）、四角砂岩柱（h+2..h+4）、5x5 砂岩顶（h+5）；
    //   中心 h/h+1 为水。井体全部在区块内（本地 6..10）。仅沙漠群系，不与既有
    //   树木/植被/水塘冲突（沙漠无树/草/塘，井后发覆盖仙人掌/枯灌木）。
    if (p.sandstone != 0 && p.water != 0) {
        const int cwx = base_x + 8;
        const int cwz = base_z + 8;
        const int h = height_from_seed(s, cwx, cwz);
        const Biome b = biome_from_height(s, cwx, cwz, h);
        if (b == Biome::Desert && h >= 66 && h <= 84
                && (hash3(s, cx, 900, cz, 430) % 9u) == 0) {
            auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
                if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                        || y < 0 || y > 319) {
                    return;
                }
                sink.emit(sink.ctx, lx, y, lz, st);
            };
            const int clx = 8;
            const int clz = 8;
            // 中心柱：h 与 h+1 为水；其余台面砂岩。
            emit_at(clx, h, clz, p.water);
            for (int dx = -2; dx <= 2; ++dx) {
                for (int dz = -2; dz <= 2; ++dz) {
                    const bool center = (dx == 0 && dz == 0);
                    emit_at(clx + dx, h + 1, clz + dz, center ? p.water : p.sandstone);
                    emit_at(clx + dx, h + 5, clz + dz, p.sandstone); // 井顶 5x5
                    if (std::abs(dx) == 2 && std::abs(dz) == 2) {
                        for (int y = h + 2; y <= h + 4; ++y) {
                            emit_at(clx + dx, y, clz + dz, p.sandstone);
                        }
                    }
                }
            }
        }
    }
    // ---- 第 122 轮：废弃传送门（5x5 下界岩基座 + 黑曜石 5x5 中空框 + 哭黑曜石角 + 金块） ----
    if (surface.kind == Kind::Portal) {
        PieceWriter piece(sink, Kind::Portal, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int clx = surface.clx;
        const int clz = surface.clz;
        const int by = surface.base_y;
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                std::uint16_t st = p.netherrack;
                if (std::abs(dx) == 2 && std::abs(dz) == 2) {
                    st = p.crying_obsidian != 0 ? p.crying_obsidian : p.obsidian;
                } else if (std::abs(dx) == 2 && dz == 0) {
                    st = p.gold_block;
                }
                emit_at(clx + dx, by, clz + dz, st); // 基座 y=by
            }
        }
        // 黑曜石框：z=clz 平面，y=by+1..by+5，宽 5、中空 3x3（内部不 emit）。
        for (int dx = -2; dx <= 2; ++dx) {
            emit_at(clx + dx, by + 1, clz, p.obsidian); // 底边
            emit_at(clx + dx, by + 5, clz, p.obsidian); // 顶边
        }
        for (int y = by + 2; y <= by + 4; ++y) {
            emit_at(clx - 2, y, clz, p.obsidian);
            emit_at(clx + 2, y, clz, p.obsidian);
        }
        // 基座四角外侧再散 2 块下界岩（视觉破败感；均在 5x5 内）。
        emit_at(clx - 2, by + 1, clz - 2, p.netherrack);
        emit_at(clx + 2, by + 1, clz + 2, p.netherrack);
    }
    // ---- 第 126/131 轮：村庄（9x9 地基 + 木屋 + 屋顶 + 火把 + 砾石路 + 农田 + 路灯） ----
    if (surface.kind == Kind::Village) {
        PieceWriter piece(sink, Kind::Village, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int clx = surface.clx;
        const int clz = surface.clz;
        const int by = surface.base_y;
        // 1) 9x9 低洼列填圆石到 base_y（h<base_y 的列 h+1..base_y）。
        for (int dz = -4; dz <= 4; ++dz) {
            for (int dx = -4; dx <= 4; ++dx) {
                const int lx = clx + dx;
                const int lz = clz + dz;
                const int hh = heights[lz][lx];
                // 水塘列：从 hh 起填圆石（把 y=hh 的水排干/覆盖）；其余列填 hh+1..by。
                const int start = ponds[lz][lx] ? hh : hh + 1;
                for (int y = start; y <= by; ++y) {
                    emit_at(lx, y, lz, p.cobblestone);
                }
            }
        }
        // 2) 门前砾石路：clx-1..clx+1 × clz-3..clz-4，y=base_y。
        for (int dz = -4; dz <= -3; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                emit_at(clx + dx, by, clz + dz, p.gravel);
            }
        }
        // 3) 木屋地板 5x5（y=base_y 木板，覆盖地基顶）。
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                emit_at(clx + dx, by, clz + dz, p.oak_planks);
            }
        }
        // 4) 墙体 y=by+1..+3：四角原木，其余木板；四边中点 y=by+2 玻璃窗；
        //    南墙 (dx=0,dz=-2) dy=1..2 留门洞（dy=3 木板过梁）。
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                const bool edge = (std::abs(dx) == 2 || std::abs(dz) == 2);
                if (!edge) continue;
                const bool corner = (std::abs(dx) == 2 && std::abs(dz) == 2);
                const bool side_mid = ((dx == 0 && dz == 2) // 北窗；南墙为门洞
                                       || (dz == 0 && std::abs(dx) == 2));
                for (int dy = 1; dy <= 3; ++dy) {
                    const int y = by + dy;
                    if (dx == 0 && dz == -2 && dy <= 2) continue; // 门洞
                    std::uint16_t st = corner ? p.oak_log : p.oak_planks;
                    if (side_mid && dy == 2) st = p.glass;
                    emit_at(clx + dx, y, clz + dz, st);
                }
            }
        }
        // 5) 屋顶：y=by+4 5x5 木板 + y=by+5 3x3 木板。
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                emit_at(clx + dx, by + 4, clz + dz, p.oak_planks);
            }
        }
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                emit_at(clx + dx, by + 5, clz + dz, p.oak_planks);
            }
        }
        // 6) 室内火把（中心地板上方 1 格）。
        emit_at(clx, by + 1, clz, p.torch);
        // Furnish the side aisles without changing the entrance, central
        // walkway or any crops. Older saved houses are never rewritten.
        if (terrain.structure_protocol >= 477 && p.village_head && p.village_foot) {
            constexpr auto& crafts = mc::mobs::villager::craftsmen;
            auto other = crafts[terrain.roll(47,617)%crafts.size()];
            for (int side : {-1,1}) {
                emit_at(clx+side,by+1,clz-1,p.village_head);
                emit_at(clx+side,by+1,clz,p.village_foot);
                emit_at(clx+side,by+1,clz+1,p.jobs[side < 0 ? 5 : other]);
            }
        }
        // 7) 农田：clx+3..clx+4 × clz-3..clz+3（2x7）；水格 (clx+3, by, clz)；
        //    其余为湿润耕地（moisture=7）；dx=0 列 6 格成熟小麦（age=7）；
        //    dx=1 列按 dz 分带：胡萝卜（dz -3..-1，age=7）、马铃薯（dz 0..1，age=7）、
        //    甜菜根（dz 2..3，age=3）——原版四种主粮作物齐全。
        for (int dz = -3; dz <= 3; ++dz) {
            for (int dx = 0; dx <= 1; ++dx) {
                const int lx = clx + 3 + dx;
                const int lz = clz + dz;
                if (dx == 0 && dz == 0) {
                    emit_at(lx, by, lz, p.water); // 水格（水源）
                } else {
                    emit_at(lx, by, lz, p.farmland);
                    std::uint16_t crop = p.wheat;
                    if (dx == 1) {
                        if (dz <= -1) crop = p.carrots;
                        else if (dz <= 1) crop = p.potatoes;
                        else crop = p.beetroots;
                    }
                    emit_at(lx, by + 1, lz, crop);
                }
            }
        }
        // 8) 路灯：门前路两侧（clx±2, clz-3）落地火把各 1 支。
        emit_at(clx - 2, by + 1, clz - 3, p.torch);
        emit_at(clx + 2, by + 1, clz - 3, p.torch);
    }
    // ---- 第 129 轮：沙漠金字塔（9x9/7x7/5x5/3x3 阶梯 + 橙色陶瓦角饰 + 地下密室） ----
    if (surface.kind == Kind::Pyramid) {
        PieceWriter piece(sink, Kind::Pyramid, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int clx = surface.clx;
        const int clz = surface.clz;
        const int by = surface.base_y;
        // 1) 9x9 地基：低洼列从 h+1 填砂岩到 base_y-1（base_y 层由金字塔底层覆盖）。
        for (int dz = -4; dz <= 4; ++dz) {
            for (int dx = -4; dx <= 4; ++dx) {
                const int lx = clx + dx;
                const int lz = clz + dz;
                const int hh = heights[lz][lx];
                for (int y = hh + 1; y <= by - 1; ++y) {
                    emit_at(lx, y, lz, p.sandstone);
                }
            }
        }
        // 2) 阶梯层 l=0..3：尺寸 9-2l；l=1/2 的四角为橙色陶瓦，其余砂岩。
        for (int l = 0; l <= 3; ++l) {
            const int rad = 4 - l;
            const int y = by + l;
            for (int dz = -rad; dz <= rad; ++dz) {
                for (int dx = -rad; dx <= rad; ++dx) {
                    std::uint16_t st = p.sandstone;
                    if ((l == 1 || l == 2)
                            && std::abs(dx) == rad && std::abs(dz) == rad) {
                        st = p.orange_terracotta;
                    }
                    emit_at(clx + dx, y, clz + dz, st);
                }
            }
        }
        // 3) 地下密室：以密室 5x5 足迹的最低地形高度 min_h 为基准：
        //    y=min_h-10..min_h-8 空腔；y=min_h-9 四角 4 金块；地板 y=min_h-11 砂岩。
        //    对足迹内任一列 h>=min_h：密室最高 y=min_h-8 <= h-8，位于保护层 [h-7,h]
        //    与表层/次表层校验之下（不产生 protected/sub-surface 误报）。
        int min_h = by;
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                const int hh = heights[clz + dz][clx + dx];
                if (hh < min_h) min_h = hh;
            }
        }
        const int chamber_y = min_h - 9; // 金块层
        for (int dy = -1; dy <= 1; ++dy) {
            for (int dz = -2; dz <= 2; ++dz) {
                for (int dx = -2; dx <= 2; ++dx) {
                    const int y = chamber_y + dy;
                    if (dy == 0 && std::abs(dx) == 2 && std::abs(dz) == 2) {
                        emit_at(clx + dx, y, clz + dz, p.gold_block);
                    } else {
                        piece.write(clx + dx, y, clz + dz, 0xFFFFu); // carve 空气
                    }
                }
            }
        }
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                emit_at(clx + dx, chamber_y - 2, clz + dz, p.sandstone);
            }
        }
    }
    // ---- 第 143 轮（round 108）：沼泽女巫小屋（7×7 高脚屋：圆石基/云杉墙/原木角柱/
    //   阶梯屋顶；北墙 z=5 的 x=3..4 为 2×2 门洞；室内炼药锅 (2,6) + 工作台 (6,10)） ----
    if (surface.kind == Kind::Hut) {
        PieceWriter piece(sink, Kind::Hut, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int by = surface.base_y;
        // 1) 地基：低洼列从 h+1 填圆石到 by-1。
        for (int lz = 5; lz <= 11; ++lz) {
            for (int lx = 1; lx <= 7; ++lx) {
                const int hh = heights[lz][lx];
                for (int y = hh + 1; y <= by - 1; ++y) {
                    emit_at(lx, y, lz, p.cobblestone);
                }
            }
        }
        // 2) 地板 by：角柱位圆石，其余云杉木板。
        for (int lz = 5; lz <= 11; ++lz) {
            for (int lx = 1; lx <= 7; ++lx) {
                const bool corner = (lx == 1 || lx == 7) && (lz == 5 || lz == 11);
                emit_at(lx, by, lz, corner ? p.cobblestone : p.spruce_planks);
            }
        }
        // 3) 墙体 by+1..by+3：角柱云杉原木；北墙 z=5 x=3..4 门洞（by+1..by+2 空气，
        //    by+3 门楣木板）；y=by+1 非角/非门=圆石；y=by+2/3 非角/非门=云杉木板。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 5; lz <= 11; ++lz) {
                for (int lx = 1; lx <= 7; ++lx) {
                    if (!(lx == 1 || lx == 7 || lz == 5 || lz == 11)) continue;
                    const bool corner = (lx == 1 || lx == 7) && (lz == 5 || lz == 11);
                    if (corner) {
                        emit_at(lx, y, lz, p.spruce_log);
                        continue;
                    }
                    if (lz == 5 && (lx == 3 || lx == 4) && y <= by + 2) {
                        emit_at(lx, y, lz, 0xFFFFu); // 门洞 2×2
                        continue;
                    }
                    emit_at(lx, y, lz, y == by + 1 ? p.cobblestone : p.spruce_planks);
                }
            }
        }
        // 4) 室内 x∈[2,6], z∈[6,10], y by+1..by+3：空气 + 炼药锅/工作台。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 6; lz <= 10; ++lz) {
                for (int lx = 2; lx <= 6; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        emit_at(2, by + 1, 6, p.cauldron);
        emit_at(6, by + 1, 10, p.crafting_table);
        // 5) 阶梯屋顶：by+4 7×7、by+5 5×5、by+6 3×3 云杉木板；by+7 (4,8) 云杉原木顶饰。
        for (int lz = 5; lz <= 11; ++lz) {
            for (int lx = 1; lx <= 7; ++lx) emit_at(lx, by + 4, lz, p.spruce_planks);
        }
        for (int lz = 6; lz <= 10; ++lz) {
            for (int lx = 2; lx <= 6; ++lx) emit_at(lx, by + 5, lz, p.spruce_planks);
        }
        for (int lz = 7; lz <= 9; ++lz) {
            for (int lx = 3; lx <= 5; ++lx) emit_at(lx, by + 6, lz, p.spruce_planks);
        }
        emit_at(4, by + 7, 8, p.spruce_log);
    }
    // ---- 第 149 轮（round 110）：丛林神庙（9×9 阶梯石庙：基座 + 7×7 下殿 + 5×5 上殿） ----
    //   基座 by 9×9（角雕纹/边苔石/内石砖-圆石棋格）；下殿墙 x/z∈[5,11]、by+1..by+3
    //   （角雕纹；北墙 z=5 x=7..8 为 2×2 门洞；苔石/石砖/圆石混砌）；室内 x,z∈[6,10]
    //   空气 + (8,by+1,8) 雕纹祭台；露台 by+4 7×7（角雕纹/边苔石/内石砖）；上殿墙
    //   x/z∈[6,10]、by+5..by+6（角雕纹；苔石/圆石）+ 室内 (8,by+5,8) 雕纹祭台；顶 by+7
    //   5×5（边苔石/内石砖）+ 顶饰 (8,by+8,8) 雕纹。静态，无陷阱/藤蔓/箱子/战利品/解密。
    if (surface.kind == Kind::Temple) {
        PieceWriter piece(sink, Kind::Temple, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int by = surface.base_y;
        // 1) 地基：低洼列 h+1..by-1 圆石。
        for (int lz = 4; lz <= 12; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) {
                const int hh = heights[lz][lx];
                for (int y = hh + 1; y <= by - 1; ++y) emit_at(lx, y, lz, p.cobblestone);
            }
        }
        // 2) 基座 by 9×9：角雕纹；边苔石；内层石砖/圆石棋格。
        for (int lz = 4; lz <= 12; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) {
                const bool corner = (lx == 4 || lx == 12) && (lz == 4 || lz == 12);
                const bool border = lx == 4 || lx == 12 || lz == 4 || lz == 12;
                std::uint16_t st;
                if (corner) st = p.chiseled_stone_bricks;
                else if (border) st = p.mossy_cobblestone;
                else st = ((lx + lz) & 1) == 0 ? p.stone_bricks : p.cobblestone;
                emit_at(lx, by, lz, st);
            }
        }
        // 3) 下殿墙 x/z∈[5,11]、by+1..by+3：角雕纹；北墙 z=5 x=7..8 门洞（by+1..by+2 空气，
        //    by+3 门楣）；其余按坐标哈希混砌（苔石 <35 / 石砖 <55 / 圆石）。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 5; lz <= 11; ++lz) {
                for (int lx = 5; lx <= 11; ++lx) {
                    if (!(lx == 5 || lx == 11 || lz == 5 || lz == 11)) continue;
                    const bool corner = (lx == 5 || lx == 11) && (lz == 5 || lz == 11);
                    if (corner) {
                        emit_at(lx, y, lz, p.chiseled_stone_bricks);
                        continue;
                    }
                    if (lz == 5 && (lx == 7 || lx == 8) && y <= by + 2) {
                        emit_at(lx, y, lz, 0xFFFFu);
                        continue;
                    }
                    const std::uint32_t m = static_cast<std::uint32_t>(
                        hash3(s, base_x + lx, y, base_z + lz, 531) % 100u);
                    emit_at(lx, y, lz, m < 35u ? p.mossy_cobblestone
                                           : (m < 55u ? p.stone_bricks : p.cobblestone));
                }
            }
        }
        // 4) 下殿室内 x,z∈[6,10]、by+1..by+3：空气 + (8,by+1,8) 雕纹祭台。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 6; lz <= 10; ++lz) {
                for (int lx = 6; lx <= 10; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        emit_at(8, by + 1, 8, p.chiseled_stone_bricks);
        // 5) 露台/中层面 by+4 7×7（x,z∈[5,11]）：角雕纹/边苔石/内石砖。
        for (int lz = 5; lz <= 11; ++lz) {
            for (int lx = 5; lx <= 11; ++lx) {
                const bool corner = (lx == 5 || lx == 11) && (lz == 5 || lz == 11);
                const bool border = lx == 5 || lx == 11 || lz == 5 || lz == 11;
                emit_at(lx, by + 4, lz, corner ? p.chiseled_stone_bricks
                                             : (border ? p.mossy_cobblestone : p.stone_bricks));
            }
        }
        // 6) 上殿墙 x/z∈[6,10]、by+5..by+6：角雕纹；其余苔石/圆石（哈希 <40 苔石）。
        for (int y = by + 5; y <= by + 6; ++y) {
            for (int lz = 6; lz <= 10; ++lz) {
                for (int lx = 6; lx <= 10; ++lx) {
                    if (!(lx == 6 || lx == 10 || lz == 6 || lz == 10)) continue;
                    const bool corner = (lx == 6 || lx == 10) && (lz == 6 || lz == 10);
                    if (corner) {
                        emit_at(lx, y, lz, p.chiseled_stone_bricks);
                        continue;
                    }
                    const std::uint32_t m = static_cast<std::uint32_t>(
                        hash3(s, base_x + lx, y, base_z + lz, 532) % 100u);
                    emit_at(lx, y, lz, m < 40u ? p.mossy_cobblestone : p.cobblestone);
                }
            }
        }
        // 7) 上殿室内 x,z∈[7,9]、by+5..by+6：空气 + (8,by+5,8) 雕纹祭台。
        for (int y = by + 5; y <= by + 6; ++y) {
            for (int lz = 7; lz <= 9; ++lz) {
                for (int lx = 7; lx <= 9; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        emit_at(8, by + 5, 8, p.chiseled_stone_bricks);
        // 8) 顶 by+7 5×5（x,z∈[6,10]）：边苔石、内石砖；顶饰 (8,by+8,8) 雕纹。
        for (int lz = 6; lz <= 10; ++lz) {
            for (int lx = 6; lx <= 10; ++lx) {
                const bool border = lx == 6 || lx == 10 || lz == 6 || lz == 10;
                emit_at(lx, by + 7, lz, border ? p.mossy_cobblestone : p.stone_bricks);
            }
        }
        emit_at(8, by + 8, 8, p.chiseled_stone_bricks);
    }
    // ---- 第 151 轮（round 111）：掠夺者前哨（7×7 瞭望塔 + 4×4 白羊毛帐篷） ----
    //   足迹 x∈[1,10], z∈[1,11]：低洼列 h+1..by-1 圆石填基；塔 x4..10,z1..7（by 圆石
    //   平台；墙 by+1..by+6：角深色橡木原木；by+1 非角圆石；门 z=7 x=6..7 的 by+1..by+2
    //   空气；by+4 四向铁栏窗 (7,1)/(7,7)/(4,4)/(10,4)；其余深色橡木木板；室内 x5..9,
    //   z2..6：by+3 深色橡木木板楼板、其余空气；by+7 7×7 木板顶；by+8 四角原木）；帐篷
    //   x1..4,z8..11（by 深色橡木木板地板；四角橡木栅栏柱 by+1..by+2；(2,by+1,9) 工作台；
    //   by+3 4×4 白羊毛顶；其余空气）。静态，无掠夺者/灾厄村民/旗帜/箱子/袭击玩法。
    if (surface.kind == Kind::Outpost) {
        PieceWriter piece(sink, Kind::Outpost, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int by = surface.base_y;
        // 1) 地基：足迹低洼列 h+1..by-1 圆石。
        for (int lz = 1; lz <= 11; ++lz) {
            for (int lx = 1; lx <= 10; ++lx) {
                const int hh = heights[lz][lx];
                for (int y = hh + 1; y <= by - 1; ++y) emit_at(lx, y, lz, p.cobblestone);
            }
        }
        // 2) 塔基 by（x4..10,z1..7 圆石）；帐篷地板 by（x1..4,z8..11 深色橡木木板）。
        for (int lz = 1; lz <= 7; ++lz) {
            for (int lx = 4; lx <= 10; ++lx) emit_at(lx, by, lz, p.cobblestone);
        }
        for (int lz = 8; lz <= 11; ++lz) {
            for (int lx = 1; lx <= 4; ++lx) emit_at(lx, by, lz, p.dark_oak_planks);
        }
        // 3) 塔墙 by+1..by+6。
        for (int y = by + 1; y <= by + 6; ++y) {
            for (int lz = 1; lz <= 7; ++lz) {
                for (int lx = 4; lx <= 10; ++lx) {
                    if (!(lx == 4 || lx == 10 || lz == 1 || lz == 7)) continue;
                    const bool corner = (lx == 4 || lx == 10) && (lz == 1 || lz == 7);
                    if (corner) {
                        emit_at(lx, y, lz, p.dark_oak_log);
                        continue;
                    }
                    if (lz == 7 && (lx == 6 || lx == 7) && y <= by + 2) {
                        emit_at(lx, y, lz, 0xFFFFu); // 门洞 2×2
                        continue;
                    }
                    if (y == by + 4 && ((lx == 7 && (lz == 1 || lz == 7))
                                         || (lz == 4 && (lx == 4 || lx == 10)))) {
                        emit_at(lx, y, lz, p.iron_bars);
                        continue;
                    }
                    emit_at(lx, y, lz, y == by + 1 ? p.cobblestone : p.dark_oak_planks);
                }
            }
        }
        // 4) 塔内 x5..9, z2..6, by+1..by+6：by+3 木板楼板，其余空气。
        for (int y = by + 1; y <= by + 6; ++y) {
            for (int lz = 2; lz <= 6; ++lz) {
                for (int lx = 5; lx <= 9; ++lx) {
                    emit_at(lx, y, lz, y == by + 3 ? p.dark_oak_planks : 0xFFFFu);
                }
            }
        }
        // 5) 塔顶 by+7 7×7 木板；by+8 四角原木。
        for (int lz = 1; lz <= 7; ++lz) {
            for (int lx = 4; lx <= 10; ++lx) emit_at(lx, by + 7, lz, p.dark_oak_planks);
        }
        for (int lz = 1; lz <= 7; lz += 6) {
            for (int lx = 4; lx <= 10; lx += 6) emit_at(lx, by + 8, lz, p.dark_oak_log);
        }
        // 6) 帐篷：四角橡木栅栏柱 by+1..by+2；内部工作台 (2,by+1,9)；by+3 白羊毛顶。
        for (int y = by + 1; y <= by + 2; ++y) {
            for (int lz = 8; lz <= 11; ++lz) {
                for (int lx = 1; lx <= 4; ++lx) {
                    const bool corner = (lx == 1 || lx == 4) && (lz == 8 || lz == 11);
                    if (corner) emit_at(lx, y, lz, p.oak_fence);
                    else if (lx == 2 && lz == 9 && y == by + 1) {
                        emit_at(lx, y, lz, p.crafting_table);
                    } else emit_at(lx, y, lz, 0xFFFFu);
                }
            }
        }
        for (int lz = 8; lz <= 11; ++lz) {
            for (int lx = 1; lx <= 4; ++lx) emit_at(lx, by + 3, lz, p.white_wool);
        }
    }
    // ---- 第 153 轮（round 112）：船难（9×9 搁浅木船：船首北 z=7、船尾南 z=15） ----
    //   足迹 x∈[7,15], z∈[7,15]（9×9），低洼列 h+1..by-1 砂岩填基；船体 H = 船首尖
    //   (11,7) + x10..12@z8 + x9..13@z9..15（39 格）；by 橡木木板底板；by+1 船体边缘
    //   云杉木板/内部橡木甲板 + 桅杆 (11,11)；by+2 边缘云杉木板（船首原木）+ 内部空气 +
    //   船尾 3×3 船舱 x10..12,z12..14（北门 (11,by+2,12) 空气、中心 (11,by+2..3,13) 空气、
    //   墙云杉木板）；by+3 船体边缘橡木栅栏护栏 + 船舱墙；by+4 船舱顶 3×3 橡木木板 + 帆
    //   z=11 x=9,10,12,13 白羊毛 + 桅杆；by+5 帆 + 桅杆；by+6..by+7 桅杆；桅杆全程
    //   (11,by+1..by+7,11) 云杉原木（高 7）。静态，无箱子/战利品/沉船宝藏/水。
    if (surface.kind == Kind::Ship) {
        PieceWriter piece(sink, Kind::Ship, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int by = surface.base_y;
        // 1) 地基：足迹低洼列 h+1..by-1 砂岩。
        for (int lz = 7; lz <= 15; ++lz) {
            for (int lx = 7; lx <= 15; ++lx) {
                const int hh = heights[lz][lx];
                for (int y = hh + 1; y <= by - 1; ++y) emit_at(lx, y, lz, p.sandstone);
            }
        }
        auto in_hull = [](int lx, int lz) {
            if (lx == 11 && lz == 7) return true;
            if (lz == 8 && lx >= 10 && lx <= 12) return true;
            return lz >= 9 && lz <= 15 && lx >= 9 && lx <= 13;
        };
        auto is_ring = [&](int lx, int lz) {
            if (!in_hull(lx, lz)) return false;
            return !in_hull(lx - 1, lz) || !in_hull(lx + 1, lz)
                || !in_hull(lx, lz - 1) || !in_hull(lx, lz + 1);
        };
        // 2) by：船体底板橡木木板。
        for (int lz = 7; lz <= 15; ++lz) {
            for (int lx = 7; lx <= 15; ++lx) {
                if (in_hull(lx, lz)) emit_at(lx, by, lz, p.oak_planks);
            }
        }
        // 3) by+1：边缘云杉木板 / 内部橡木甲板 / 桅杆云杉原木。
        for (int lz = 7; lz <= 15; ++lz) {
            for (int lx = 7; lx <= 15; ++lx) {
                if (!in_hull(lx, lz)) continue;
                emit_at(lx, by + 1, lz, is_ring(lx, lz) ? p.spruce_planks : p.oak_planks);
            }
        }
        emit_at(11, by + 1, 11, p.spruce_log);
        // 4) by+2：边缘云杉木板（船首原木）/ 内部空气 / 桅杆 / 船舱墙+门。
        for (int lz = 7; lz <= 15; ++lz) {
            for (int lx = 7; lx <= 15; ++lx) {
                if (!in_hull(lx, lz)) continue;
                if (is_ring(lx, lz)) {
                    emit_at(lx, by + 2, lz, (lx == 11 && lz == 7)
                                                 ? p.spruce_log : p.spruce_planks);
                } else {
                    emit_at(lx, by + 2, lz, 0xFFFFu);
                }
            }
        }
        emit_at(11, by + 2, 11, p.spruce_log);
        for (int lz = 12; lz <= 14; ++lz) {
            for (int lx = 10; lx <= 12; ++lx) {
                const bool open = (lx == 11 && (lz == 12 || lz == 13)); // 北门/舱内
                emit_at(lx, by + 2, lz, open ? 0xFFFFu : p.spruce_planks);
            }
        }
        // 5) by+3：船体边缘橡木栅栏护栏 / 内部空气 / 桅杆 / 船舱墙。
        for (int lz = 7; lz <= 15; ++lz) {
            for (int lx = 7; lx <= 15; ++lx) {
                if (!in_hull(lx, lz)) continue;
                emit_at(lx, by + 3, lz, is_ring(lx, lz) ? p.oak_fence : 0xFFFFu);
            }
        }
        emit_at(11, by + 3, 11, p.spruce_log);
        for (int lz = 12; lz <= 14; ++lz) {
            for (int lx = 10; lx <= 12; ++lx) {
                const bool inside = (lx == 11 && lz == 13);
                emit_at(lx, by + 3, lz, inside ? 0xFFFFu : p.spruce_planks);
            }
        }
        // 6) by+4：船舱顶 / 帆 / 桅杆。
        for (int lz = 12; lz <= 14; ++lz) {
            for (int lx = 10; lx <= 12; ++lx) emit_at(lx, by + 4, lz, p.oak_planks);
        }
        for (int lx : {9, 10, 12, 13}) emit_at(lx, by + 4, 11, p.white_wool);
        emit_at(11, by + 4, 11, p.spruce_log);
        // 7) by+5：帆 / 桅杆。
        for (int lx : {9, 10, 12, 13}) emit_at(lx, by + 5, 11, p.white_wool);
        emit_at(11, by + 5, 11, p.spruce_log);
        // 8) by+6..by+7：桅杆。
        emit_at(11, by + 6, 11, p.spruce_log);
        emit_at(11, by + 7, 11, p.spruce_log);
    }
    // ---- 第 155 轮（round 113）：雪屋（7×7 雪块穹顶屋：浮冰地面 + 冰窗 + 2×2 白地毯 +
    //   工作台/熔炉；南门 1×2） ----
    //   足迹 x∈[4,10], z∈[4,10]（7×7）；低洼列 h+1..by-1 雪块填基；by 地面：边雪块/
    //   内 x5..9,z5..9 浮冰；墙 by+1..by+3（环 x/z∈{4,10}）：4 角雪块；南门 z=10 的
    //   (7,by+1..2) 空气、by+3 门楣；by+2 三向冰窗 (7,4)/(4,7)/(10,7)；其余雪块；室内
    //   x5..9,z5..9：by+1 白地毯 2×2 (6..7,6..7)、工作台 (5,5)、熔炉 (9,5)、其余空气；
    //   by+2 全空气；屋顶 by+4 7×7 雪块、by+5 5×5（x5..9,z5..9）雪块、by+6 3×3
    //   （x6..8,z6..8）雪块。静态，无床/陷阱/雪屋地下室/村民/僵尸。
    if (surface.kind == Kind::Igloo) {
        PieceWriter piece(sink, Kind::Igloo, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int by = surface.base_y;
        // 1) 地基：足迹低洼列 h+1..by-1 雪块。
        for (int lz = 4; lz <= 10; ++lz) {
            for (int lx = 4; lx <= 10; ++lx) {
                const int hh = heights[lz][lx];
                for (int y = hh + 1; y <= by - 1; ++y) emit_at(lx, y, lz, p.snow_block);
            }
        }
        // 2) by 地面：边雪块 / 内浮冰。
        for (int lz = 4; lz <= 10; ++lz) {
            for (int lx = 4; lx <= 10; ++lx) {
                const bool border = lx == 4 || lx == 10 || lz == 4 || lz == 10;
                emit_at(lx, by, lz, border ? p.snow_block : p.packed_ice);
            }
        }
        // 3) 墙 by+1..by+3：环；角雪块；南门/门楣；by+2 三向冰窗。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 4; lz <= 10; ++lz) {
                for (int lx = 4; lx <= 10; ++lx) {
                    if (!(lx == 4 || lx == 10 || lz == 4 || lz == 10)) continue;
                    if (lz == 10 && lx == 7 && y <= by + 2) {
                        emit_at(lx, y, lz, 0xFFFFu); // 南门 1×2
                        continue;
                    }
                    if (y == by + 2 && ((lx == 7 && lz == 4)
                                        || (lz == 7 && (lx == 4 || lx == 10)))) {
                        emit_at(lx, y, lz, p.ice);
                        continue;
                    }
                    emit_at(lx, y, lz, p.snow_block);
                }
            }
        }
        // 4) 室内 by+1..by+2：空气 + 白地毯 2×2 + 工作台/熔炉。
        for (int y = by + 1; y <= by + 2; ++y) {
            for (int lz = 5; lz <= 9; ++lz) {
                for (int lx = 5; lx <= 9; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        for (int lz = 6; lz <= 7; ++lz) {
            for (int lx = 6; lx <= 7; ++lx) emit_at(lx, by + 1, lz, p.white_carpet);
        }
        emit_at(5, by + 1, 5, p.crafting_table);
        emit_at(9, by + 1, 5, p.furnace);
        // 5) 穹顶：by+4 7×7；by+5 5×5；by+6 3×3 雪块。
        for (int lz = 4; lz <= 10; ++lz) {
            for (int lx = 4; lx <= 10; ++lx) emit_at(lx, by + 4, lz, p.snow_block);
        }
        for (int lz = 5; lz <= 9; ++lz) {
            for (int lx = 5; lx <= 9; ++lx) emit_at(lx, by + 5, lz, p.snow_block);
        }
        for (int lz = 6; lz <= 8; ++lz) {
            for (int lx = 6; lx <= 8; ++lx) emit_at(lx, by + 6, lz, p.snow_block);
        }
    }
    // ---- 第 175 轮（round 124）：雪屋地下室（igloo basement：静态 7×7 石室 + 酿造台/炼药锅/箱子/梯子） ----
    //   在雪屋 (31,-8) 足迹 x4..10,z4..10 下方：by=77（h 72..77；min h=72）。
    //   石室 floor y=60（7×7 圆石）、内 61..64、ceiling y=65（7×7 圆石）；墙环 61..64：
    //   角与 (lx+lz)%2==0 为苔石（每层 12）、其余圆石（每层 12）；室内空气，放
    //   brewing_stand (6,61,6)、cauldron (5,61,8)、chest (9,61,8)（静态，无 BE/战利品）；
    //   梯子竖井在 (8,6)（h=76）：ladder 从 y=61 连续到 y=77（穿 ceiling 65、自然 66..76、
    //   浮冰地板 77），需 top/subsurface/above 例外（见探针）。
    //   深度：guard min_h >= by-5（本站点 min h=72=by-5）。此时 ceiling=by-12=min_h-7，
    //   石室内部最高 64 < h-7（低列受保护顶层 [h-7,h] 全实心：65 ceiling 实心），且
    //   ceiling=65 < h-4=68 → 不改地表/次表层断言。
    if (surface.kind == Kind::Igloo && p.brewing_stand != 0 && p.ladder != 0 && p.cauldron != 0
            && p.chest != 0 && p.cobblestone != 0 && p.mossy_cobblestone != 0) {
        int min_h = 1000;
        for (int lz = 4; lz <= 10; ++lz) {
            for (int lx = 4; lx <= 10; ++lx) {
                if (heights[lz][lx] < min_h) min_h = heights[lz][lx];
            }
        }
        const int by = surface.base_y;
        if (min_h >= by - 5 && by - 15 >= 1) {
            PieceWriter piece(sink, Kind::Igloo, cx, cz);
            auto emit_b = [&](int lx, int y, int lz, std::uint16_t st) {
                if (st == 0 || lx < 4 || lx > 10 || lz < 4 || lz > 10
                        || y < 0 || y > 319) {
                    return;
                }
                piece.write(lx, y, lz, st);
            };
            const int fy = by - 17;  // floor: 60 when by=77
            // 1) floor fy（60）：7×7 圆石。
            for (int lz = 4; lz <= 10; ++lz) {
                for (int lx = 4; lx <= 10; ++lx) emit_b(lx, fy, lz, p.cobblestone);
            }
            // 2) 墙环 + 室内空气 fy+1..fy+4。
            for (int y = fy + 1; y <= fy + 4; ++y) {
                for (int lz = 4; lz <= 10; ++lz) {
                    for (int lx = 4; lx <= 10; ++lx) {
                        const bool ring = (lx == 4 || lx == 10 || lz == 4 || lz == 10);
                        if (ring) {
                            const bool corner = (lx == 4 || lx == 10) && (lz == 4 || lz == 10);
                            const bool mossy = corner || ((lx + lz) % 2 == 0);
                            emit_b(lx, y, lz, mossy ? p.mossy_cobblestone : p.cobblestone);
                        } else {
                            emit_b(lx, y, lz, 0xFFFFu);  // air
                        }
                    }
                }
            }
            // 3) ceiling fy+5：7×7 圆石（竖井列稍后覆盖为梯子）。
            for (int lz = 4; lz <= 10; ++lz) {
                for (int lx = 4; lx <= 10; ++lx) emit_b(lx, fy + 5, lz, p.cobblestone);
            }
            // 4) 静态陈设（室内 y=fy+1）：酿造台/炼药锅/箱子。
            emit_b(6, fy + 1, 6, p.brewing_stand);
            emit_b(5, fy + 1, 8, p.cauldron);
            emit_b(9, fy + 1, 8, p.chest);
            // 5) 梯子竖井 (8,6)：fy+1..by（61..77）连续梯子。
            for (int y = fy + 1; y <= by; ++y) emit_b(8, y, 6, p.ladder);
        }
    }
    // ---- 第 159 轮（round 115）：林地府邸（13×13 两层深色橡木府邸 + 阶梯屋顶） ----
    //   足迹 x∈[0,12], z∈[0,12]；低洼列 h+1..by-1 圆石填基；by：边圆石/内深色橡木木板；
    //   一层墙 by+1..by+3（环 x/z∈{0,12}）：4 角 + 北/西/东中柱深色橡木原木；南门 z=12
    //   x=5..7 的 by+1..by+2 空气、by+3 门楣；by+2 玻璃窗（北/南 x=2,4,8,10；西/东
    //   z=2,4,8,10）；其余木板；一层室内 x1..11,z1..11：by+1 白地毯 3×3 (5..7,5..7)、
    //   书架 (10,1)(11,1)(10,2)(11,2)、工作台 (1,11)、火把 (2,2)(8,2)(2,10)(10,10)；
    //   by+4 整层 13×13 木板楼板；二层墙 by+5..by+7（4 角 + 四向中柱原木；by+6 同上玻璃窗；
    //   其余木板）；二层室内：by+5 白地毯 3×3、书架 (1,1)(1,2)(1,3)、火把 (2,2)(2,10)
    //   (10,2)(10,10)；屋顶 by+8 13×13、by+9 11×11 (x1..11)、by+10 7×7 (x3..9)、by+11 3×3
    //   (x5..7) 木板；顶饰 (6,by+12,6) 深色橡木原木。静态，无床/箱子/战利品/卫道士/
    //   唤魔者/恼鬼/灾厄村民/楼梯或梯子（二层需破坏楼板进入）。
    if (surface.kind == Kind::Mansion) {
        PieceWriter piece(sink, Kind::Mansion, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int by = surface.base_y;
        auto ring = [](int lx, int lz) {
            return lx == 0 || lx == 12 || lz == 0 || lz == 12;
        };
        auto corner = [](int lx, int lz) {
            return (lx == 0 || lx == 12) && (lz == 0 || lz == 12);
        };
        auto mid1 = [](int lx, int lz) {
            return (lx == 6 && lz == 0) || (lz == 6 && (lx == 0 || lx == 12));
        };
        auto mid2 = [](int lx, int lz) {
            return (lx == 6 && (lz == 0 || lz == 12)) || (lz == 6 && (lx == 0 || lx == 12));
        };
        auto window = [](int lx, int lz) {
            return ((lz == 0 || lz == 12) && (lx == 2 || lx == 4 || lx == 8 || lx == 10))
                || ((lx == 0 || lx == 12) && (lz == 2 || lz == 4 || lz == 8 || lz == 10));
        };
        // 1) 地基：低洼列圆石。
        for (int lz = 0; lz <= 12; ++lz) {
            for (int lx = 0; lx <= 12; ++lx) {
                const int hh = heights[lz][lx];
                for (int y = hh + 1; y <= by - 1; ++y) emit_at(lx, y, lz, p.cobblestone);
            }
        }
        // 2) by 地面：边圆石 / 内木板。
        for (int lz = 0; lz <= 12; ++lz) {
            for (int lx = 0; lx <= 12; ++lx) {
                emit_at(lx, by, lz, ring(lx, lz) ? p.cobblestone : p.dark_oak_planks);
            }
        }
        // 3) 一层墙 by+1..by+3。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 0; lz <= 12; ++lz) {
                for (int lx = 0; lx <= 12; ++lx) {
                    if (!ring(lx, lz)) continue;
                    if (corner(lx, lz) || mid1(lx, lz)) {
                        emit_at(lx, y, lz, p.dark_oak_log);
                    } else if (lz == 12 && (lx == 5 || lx == 6 || lx == 7) && y <= by + 2) {
                        emit_at(lx, y, lz, 0xFFFFu); // 南门 3×2
                    } else if (y == by + 2 && window(lx, lz)) {
                        emit_at(lx, y, lz, p.glass);
                    } else {
                        emit_at(lx, y, lz, p.dark_oak_planks);
                    }
                }
            }
        }
        // 4) 一层室内：空气 + 地毯/书架/工作台/火把。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 1; lz <= 11; ++lz) {
                for (int lx = 1; lx <= 11; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        for (int lz = 5; lz <= 7; ++lz) {
            for (int lx = 5; lx <= 7; ++lx) emit_at(lx, by + 1, lz, p.white_carpet);
        }
        for (int lz = 1; lz <= 2; ++lz) {
            for (int lx = 10; lx <= 11; ++lx) emit_at(lx, by + 1, lz, p.bookshelf);
        }
        emit_at(1, by + 1, 11, p.crafting_table);
        emit_at(2, by + 1, 2, p.torch);
        emit_at(8, by + 1, 2, p.torch);
        emit_at(2, by + 1, 10, p.torch);
        emit_at(10, by + 1, 10, p.torch);
        // 5) by+4 整层楼板 13×13。
        for (int lz = 0; lz <= 12; ++lz) {
            for (int lx = 0; lx <= 12; ++lx) emit_at(lx, by + 4, lz, p.dark_oak_planks);
        }
        // 6) 二层墙 by+5..by+7。
        for (int y = by + 5; y <= by + 7; ++y) {
            for (int lz = 0; lz <= 12; ++lz) {
                for (int lx = 0; lx <= 12; ++lx) {
                    if (!ring(lx, lz)) continue;
                    if (corner(lx, lz) || mid2(lx, lz)) {
                        emit_at(lx, y, lz, p.dark_oak_log);
                    } else if (y == by + 6 && window(lx, lz)) {
                        emit_at(lx, y, lz, p.glass);
                    } else {
                        emit_at(lx, y, lz, p.dark_oak_planks);
                    }
                }
            }
        }
        // 7) 二层室内：空气 + 地毯/书架/火把。
        for (int y = by + 5; y <= by + 7; ++y) {
            for (int lz = 1; lz <= 11; ++lz) {
                for (int lx = 1; lx <= 11; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        for (int lz = 5; lz <= 7; ++lz) {
            for (int lx = 5; lx <= 7; ++lx) emit_at(lx, by + 5, lz, p.white_carpet);
        }
        for (int lz = 1; lz <= 3; ++lz) emit_at(1, by + 5, lz, p.bookshelf);
        emit_at(2, by + 5, 2, p.torch);
        emit_at(2, by + 5, 10, p.torch);
        emit_at(10, by + 5, 2, p.torch);
        emit_at(10, by + 5, 10, p.torch);
        // 8) 阶梯屋顶：by+8 13×13；by+9 11×11；by+10 7×7；by+11 3×3；顶饰 by+12。
        for (int lz = 0; lz <= 12; ++lz) {
            for (int lx = 0; lx <= 12; ++lx) emit_at(lx, by + 8, lz, p.dark_oak_planks);
        }
        for (int lz = 1; lz <= 11; ++lz) {
            for (int lx = 1; lx <= 11; ++lx) emit_at(lx, by + 9, lz, p.dark_oak_planks);
        }
        for (int lz = 3; lz <= 9; ++lz) {
            for (int lx = 3; lx <= 9; ++lx) emit_at(lx, by + 10, lz, p.dark_oak_planks);
        }
        for (int lz = 5; lz <= 7; ++lz) {
            for (int lx = 5; lx <= 7; ++lx) emit_at(lx, by + 11, lz, p.dark_oak_planks);
        }
        emit_at(6, by + 12, 6, p.dark_oak_log);
    }
    // ---- 第 164 轮（round 118）：古迹废墟（trail ruins：9×9 三塔遗迹 + 十字砾石路 + 赤陶残墙） ----
    //   足迹 x∈[0,8], z∈[0,8]；by=max h（本种子 74）。低洼列 h+1..by-1 夯土填基；by 层：
    //   默认砂土；十字砾石路（行 z=4 / 列 x=4）；西北塔 x0..2,z0..2 泥砖 3×3；东南塔
    //   x6..8,z6..8 泥砖 3×3；东北塔 x6..8,z0..2 夯土 3×3；碎块 (3,3)(2,6) 苔石、
    //   (5,3)(5,6) 圆石。by+1..by+4 足迹先清空（防邻树冠/地形），再放：
    //   西北塔：by+1 环 8（泥砖，含 (2,1)；赤陶 (1,2)(2,2)）；by+2 北排+西排 5 泥砖 +
    //   (2,2) 白赤陶；by+3 (0,0) 泥砖、(1,0) 白赤陶、(0,1) 赤陶。
    //   东南塔：by+1 环 8（泥砖 + (7,6) 淡蓝赤陶）；by+2 环 8（泥砖 + (8,8) 黄赤陶）；
    //   by+3 南/东 L 5 泥砖 (6,8)(7,8)(8,8)(8,7)(8,6)；by+4 (8,8) 泥砖、(8,7) 淡蓝赤陶、
    //   (7,8) 白赤陶。
    //   东北塔：by+1 北排+西排 5 夯土 (6,0)(7,0)(8,0)(6,1)(6,2)；by+2 (6,0)(7,0) 泥砖 +
    //   (6,1) 棕赤陶；by+3 (6,0) 夯土、(7,0) 棕赤陶。
    //   栅栏：by+1 (2,3)(2,5)(6,3)(6,5) 橡木栅栏（路两侧）。
    //   静态；无刷子/可疑沙砾/可疑沙子/考古战利品/陶罐/蜡烛/营火；自定义布局。
    if (surface.kind == Kind::Trail) {
        PieceWriter piece(sink, Kind::Trail, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 8 || lz < 0 || lz > 8
                    || y < 0 || y > 319) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        const int by = surface.base_y;
        // 1) 地基：低洼列夯土。
        for (int lz = 0; lz <= 8; ++lz) {
            for (int lx = 0; lx <= 8; ++lx) {
                for (int y = heights[lz][lx] + 1; y <= by - 1; ++y) {
                    emit_at(lx, y, lz, p.packed_mud);
                }
            }
        }
        // 2) by 层：砂土 + 十字砾石路 + 三塔基座 + 碎块。
        for (int lz = 0; lz <= 8; ++lz) {
            for (int lx = 0; lx <= 8; ++lx) {
                std::uint16_t st = p.coarse_dirt;
                if (lz == 4 || lx == 4) st = p.gravel;
                if (lx <= 2 && lz <= 2) st = p.mud_bricks;
                if (lx >= 6 && lz >= 6) st = p.mud_bricks;
                if (lx >= 6 && lz <= 2) st = p.packed_mud;
                if (lx == 3 && lz == 3) st = p.mossy_cobblestone;
                if (lx == 5 && lz == 3) st = p.cobblestone;
                if (lx == 2 && lz == 6) st = p.mossy_cobblestone;
                if (lx == 5 && lz == 6) st = p.cobblestone;
                emit_at(lx, by, lz, st);
            }
        }
        // 3) by+1..by+4 先清空。
        for (int y = by + 1; y <= by + 4; ++y) {
            for (int lz = 0; lz <= 8; ++lz) {
                for (int lx = 0; lx <= 8; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        auto put = [&](int lx, int dy, int lz, std::uint16_t st) {
            emit_at(lx, by + dy, lz, st);
        };
        const std::uint16_t m = p.mud_bricks, pm = p.packed_mud;
        const std::uint16_t tt = p.terracotta, wt = p.white_terracotta;
        const std::uint16_t yt = p.yellow_terracotta, bt = p.brown_terracotta;
        const std::uint16_t lb = p.light_blue_terracotta;
        // 西北塔（x0..2, z0..2）
        put(0, 1, 0, m); put(1, 1, 0, m); put(2, 1, 0, m);
        put(0, 1, 1, m); put(2, 1, 1, m);
        put(0, 1, 2, m); put(1, 1, 2, tt); put(2, 1, 2, tt);
        put(0, 2, 0, m); put(1, 2, 0, m); put(2, 2, 0, m);
        put(0, 2, 1, m); put(0, 2, 2, m); put(2, 2, 2, wt);
        put(0, 3, 0, m); put(1, 3, 0, wt); put(0, 3, 1, tt);
        // 东南塔（x6..8, z6..8）
        put(6, 1, 6, m); put(7, 1, 6, lb); put(8, 1, 6, m);
        put(6, 1, 7, m); put(8, 1, 7, m);
        put(6, 1, 8, m); put(7, 1, 8, m); put(8, 1, 8, m);
        put(6, 2, 6, m); put(7, 2, 6, m); put(8, 2, 6, m);
        put(6, 2, 7, m); put(8, 2, 7, m);
        put(6, 2, 8, m); put(7, 2, 8, m); put(8, 2, 8, yt);
        put(6, 3, 8, m); put(7, 3, 8, m); put(8, 3, 8, m);
        put(8, 3, 7, m); put(8, 3, 6, m);
        put(8, 4, 8, m); put(8, 4, 7, lb); put(7, 4, 8, wt);
        // 东北塔（x6..8, z0..2）
        put(6, 1, 0, pm); put(7, 1, 0, pm); put(8, 1, 0, pm);
        put(6, 1, 1, pm); put(6, 1, 2, pm);
        put(6, 2, 0, m); put(7, 2, 0, m); put(6, 2, 1, bt);
        put(6, 3, 0, pm); put(7, 3, 0, bt);
        // 路两侧栅栏
        put(2, 1, 3, p.oak_fence); put(2, 1, 5, p.oak_fence);
        put(6, 1, 3, p.oak_fence); put(6, 1, 5, p.oak_fence);
    }
    // ---- 第 166 轮（round 119）：海底神殿（ocean monument，固定海洋区块 (-17,-27)） ----
    //   区块 (-17,-27)（世界 x -272..-257, z -432..-417；15×15 足迹 x1..15,z1..15 全
    //   ocean/deep_ocean，h 40..45，全结构哈希不命中）；结构基准 by=54（固定），最高 y=62
    //   （顶灯），水面 y=63 保留 → 海洋高度图仍 128；h+1..by-1 海晶石填基（不触地表 h）。
    //   by：边海晶石/内海晶石砖/中央 3×3 暗海晶石；by+1..by+3 外墙环（4 角暗海晶石；by+2
    //   四边中点海晶灯 (8,1)(8,15)(1,8)(15,8)；其余海晶石）+ 室内清空气 + 中央 5×5 密室
    //   （墙环 x6..10,z6..10 海晶石砖；南门 (8,by+1..+2,10) 空气、by+3 门楣砖；室内
    //   x7..9,z7..9 空气 + 顶灯 (8,by+3,8) 海晶灯）；by+4 整层 15×15 海晶石屋顶；
    //   by+5 11×11 (x3..13) 海晶石砖；by+6 7×7 (x5..11) 海晶石；by+7 3×3 (x7..9) 海晶石砖；
    //   四角塔 (1,1)(1,15)(15,1)(15,15)：by+5..+6 暗海晶石、by+7 海晶灯；by+8 顶灯
    //   (8,by+8,8) 海晶灯。静态；无守卫者/远古守卫者/海绵/金块/潮涌核心/宝藏室/水呼吸。
    if (sites::monument.at(cx, cz) && terrain.supports(Kind::Monument)) {
        if (sites::monument_ok(terrain)) {
            PieceWriter piece(sink, Kind::Monument, cx, cz);
            auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
                if (st == 0 || lx < 1 || lx > 15 || lz < 1 || lz > 15
                        || y < 0 || y > 319) {
                    return;
                }
                piece.write(lx, y, lz, st);
            };
            const int by = 54;
            auto ring = [](int lx, int lz) {
                return lx == 1 || lx == 15 || lz == 1 || lz == 15;
            };
            auto corner = [](int lx, int lz) {
                return (lx == 1 || lx == 15) && (lz == 1 || lz == 15);
            };
            auto mid = [](int lx, int lz) {
                return (lx == 8 && (lz == 1 || lz == 15))
                    || (lz == 8 && (lx == 1 || lx == 15));
            };
            auto cwall = [](int lx, int lz) {
                return lx >= 6 && lx <= 10 && lz >= 6 && lz <= 10
                    && (lx == 6 || lx == 10 || lz == 6 || lz == 10);
            };
            // 1) 地基：h+1..by-1 海晶石（不覆盖地表 h）。
            for (int lz = 1; lz <= 15; ++lz) {
                for (int lx = 1; lx <= 15; ++lx) {
                    for (int y = heights[lz][lx] + 1; y <= by - 1; ++y) {
                        emit_at(lx, y, lz, p.prismarine);
                    }
                }
            }
            // 2) by 层：边海晶石 / 内海晶石砖 / 中央 3×3 暗海晶石。
            for (int lz = 1; lz <= 15; ++lz) {
                for (int lx = 1; lx <= 15; ++lx) {
                    std::uint16_t st = ring(lx, lz) ? p.prismarine : p.prismarine_bricks;
                    if (lx >= 7 && lx <= 9 && lz >= 7 && lz <= 9) st = p.dark_prismarine;
                    emit_at(lx, by, lz, st);
                }
            }
            // 3) by+1..by+3：清室内 + 外墙环 + 中央密室。
            for (int dy = 1; dy <= 3; ++dy) {
                const int y = by + dy;
                for (int lz = 2; lz <= 14; ++lz) {
                    for (int lx = 2; lx <= 14; ++lx) emit_at(lx, y, lz, 0xFFFFu);
                }
                for (int lz = 1; lz <= 15; ++lz) {
                    for (int lx = 1; lx <= 15; ++lx) {
                        if (!ring(lx, lz)) continue;
                        if (corner(lx, lz)) {
                            emit_at(lx, y, lz, p.dark_prismarine);
                        } else if (dy == 2 && mid(lx, lz)) {
                            emit_at(lx, y, lz, p.sea_lantern);
                        } else {
                            emit_at(lx, y, lz, p.prismarine);
                        }
                    }
                }
                for (int lz = 6; lz <= 10; ++lz) {
                    for (int lx = 6; lx <= 10; ++lx) {
                        if (!cwall(lx, lz)) continue;
                        if (lz == 10 && lx == 8 && dy <= 2) {
                            emit_at(lx, y, lz, 0xFFFFu); // 南门 2 高
                        } else {
                            emit_at(lx, y, lz, p.prismarine_bricks);
                        }
                    }
                }
            }
            emit_at(8, by + 3, 8, p.sea_lantern); // 密室顶灯
            // 4) by+4 整层屋顶。
            for (int lz = 1; lz <= 15; ++lz) {
                for (int lx = 1; lx <= 15; ++lx) emit_at(lx, by + 4, lz, p.prismarine);
            }
            // 5) 阶梯顶 + 四角塔 + 顶灯。
            for (int lz = 3; lz <= 13; ++lz) {
                for (int lx = 3; lx <= 13; ++lx) emit_at(lx, by + 5, lz, p.prismarine_bricks);
            }
            for (int lz = 5; lz <= 11; ++lz) {
                for (int lx = 5; lx <= 11; ++lx) emit_at(lx, by + 6, lz, p.prismarine);
            }
            for (int lz = 7; lz <= 9; ++lz) {
                for (int lx = 7; lx <= 9; ++lx) emit_at(lx, by + 7, lz, p.prismarine_bricks);
            }
            for (int dx = 0; dx < 2; ++dx) {
                for (int dz = 0; dz < 2; ++dz) {
                    const int cxl = dx == 0 ? 1 : 15;
                    const int czl = dz == 0 ? 1 : 15;
                    emit_at(cxl, by + 5, czl, p.dark_prismarine);
                    emit_at(cxl, by + 6, czl, p.dark_prismarine);
                    emit_at(cxl, by + 7, czl, p.sea_lantern);
                }
            }
            emit_at(8, by + 8, 8, p.sea_lantern);
        }
    }
    // ---- 第 173 轮（round 122）：海底废墟（ocean ruins：海滩 7×7 石砖/砂岩遗迹，固定 (17,3)） ----
    //   区块 (17,3) 本地足迹 x∈[9,15], z∈[0,6]（7×7；全 beach，h 65..65 → by=max h=65）；
    //   低洼列 h+1..by-1 砾石填基（本站点 h=65=by，无填基）。by 层（默认沙，u=lx-9, v=lz）：
    //   中央 5×5 平台 u1..5/v1..5（边苔石砖 16、内石砖 8、中心 (u3,v3) 雕纹石砖 1）；
    //   四角 (0,0)(0,6)(6,0)(6,6) 石砖；四边中点 (0,3)(6,3)(3,0)(3,6) 苔石砖；
    //   砂岩残块 (1,0)(5,0)(1,6)(5,6) 砂岩；雕纹砂岩 (2,0)(4,0)(2,6)(4,6)；
    //   切制砂岩 (0,1)(0,5)(6,1)(6,5)；其余 (0,2)(0,4)(6,2)(6,4) 沙。
    //   by+1：四角苔石砖（4）+ 四边中点石砖（4）；by+2：(0,0)(6,6) 裂纹石砖（2）。
    //   静态；无箱子/战利品/海带/珊瑚/溺尸；自定义 7×7 布局；单站点固定。
    if (sites::ruin.at(cx, cz) && terrain.supports(Kind::Ruin)) {
        const int max_h = sites::ruin_height(terrain);
        if (max_h >= 0) {
            PieceWriter piece(sink, Kind::Ruin, cx, cz);
            auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
                if (st == 0 || lx < 9 || lx > 15 || lz < 0 || lz > 6
                        || y < 0 || y > 319) {
                    return;
                }
                piece.write(lx, y, lz, st);
            };
            const int by = max_h;
            for (int lz = 0; lz <= 6; ++lz) {
                for (int lx = 9; lx <= 15; ++lx) {
                    for (int y = heights[lz][lx] + 1; y <= by - 1; ++y) {
                        emit_at(lx, y, lz, p.gravel);
                    }
                }
            }
            for (int v = 0; v <= 6; ++v) {
                for (int u = 0; u <= 6; ++u) {
                    std::uint16_t st = p.sand;
                    if (u >= 1 && u <= 5 && v >= 1 && v <= 5) {
                        if (u == 1 || u == 5 || v == 1 || v == 5) {
                            st = p.mossy_stone_bricks;
                        } else if (u == 3 && v == 3) {
                            st = p.chiseled_stone_bricks;
                        } else {
                            st = p.stone_bricks;
                        }
                    }
                    if ((u == 0 || u == 6) && (v == 0 || v == 6)) st = p.stone_bricks;
                    if ((u == 0 || u == 6) && v == 3) st = p.mossy_stone_bricks;
                    if (u == 3 && (v == 0 || v == 6)) st = p.mossy_stone_bricks;
                    if ((u == 1 || u == 5) && (v == 0 || v == 6)) st = p.sandstone;
                    if ((u == 2 || u == 4) && (v == 0 || v == 6)) st = p.chiseled_sandstone;
                    if ((u == 0 || u == 6) && (v == 1 || v == 5)) st = p.cut_sandstone;
                    emit_at(9 + u, by, v, st);
                }
            }
            const std::uint16_t mb = p.mossy_stone_bricks;
            const std::uint16_t sb = p.stone_bricks;
            emit_at(9, by + 1, 0, mb); emit_at(9, by + 1, 6, mb);
            emit_at(15, by + 1, 0, mb); emit_at(15, by + 1, 6, mb);
            emit_at(9, by + 2, 0, p.cracked_stone_bricks);
            emit_at(15, by + 2, 6, p.cracked_stone_bricks);
            emit_at(9, by + 1, 3, sb); emit_at(15, by + 1, 3, sb);
            emit_at(12, by + 1, 0, sb); emit_at(12, by + 1, 6, sb);
        }
    }
    // ---- 第 173 轮（round 122）：埋藏宝藏（buried treasure：海滩沙下 4 格箱子，固定 (18,-1)） ----
    //   区块 (18,-1) 本地 (8,8)（世界 (296,-8)），h=64（b=beach）：在 y=h-4=60 放箱子（默认
    //   chest[facing=north,type=single]），上方 h-3..h 保留自然沙层、地表/次表层断言不变。
    //   无 BlockEntity/战利品表/藏宝图/Heart of the Sea；静态标记性宝箱；单站点固定。
    if (sites::treasure.at(cx, cz) && terrain.supports(Kind::Treasure)
            && sites::treasure_ok(terrain)) {
                PieceWriter piece(sink, Kind::Treasure, cx, cz);
        piece.write(8, heights[8][8] - 4, 8, p.chest);
    }
    // ---- 第 177 轮（round 125）：沙漠化石（desert fossil：地下 9×9 骨块/煤矿，固定 (16,2)） ----
    //   区块 (16,2) 本地足迹 x0..8,z4..12（9×9；全 Desert，h 66..72 → min_h=66）。
    //   在单层 y=base=min_h-6=60 放置：脊柱 (x,8) x0..8（9）；肋 x∈{1,3,5,7},z∈{6,10}（8）；
    //   肋 x∈{2,4,6},z∈{7,9}（6）；煤矿 (0,6)(0,10)（2）→ 骨块 23 + 煤矿 2。
    //   全部在 h-4 以下（最低列 h=66：h-4=62 > 60；h-3=63），不改地表/次表层；全实心，
    //   受保护顶层 [h-7,h] 保持实心（h=66 时 60 在 [59,66] 内且为骨块/煤或天然石）。
    //   静态，无 loot/BE/头颅细节；固定单站点。
    if (cx == 16 && cz == 2 && p.bone_block != 0 && p.coal_ore != 0) {
        bool ok = true;
        int min_h = 1000;
        for (int lz = 4; lz <= 12 && ok; ++lz) {
            for (int lx = 0; lx <= 8; ++lx) {
                if (biomes[lz][lx] != Biome::Desert) {
                    ok = false;
                    break;
                }
                const int hh = heights[lz][lx];
                if (hh < 62 || hh > 72) {
                    ok = false;
                    break;
                }
                if (hh < min_h) min_h = hh;
            }
        }
        const int base = min_h - 6;
        if (ok && base >= 1 && base <= 250) {
            auto emit_d = [&](int lx, int y, int lz, std::uint16_t st) {
                if (st == 0 || lx < 0 || lx > 8 || lz < 4 || lz > 12 || y < 0 || y > 319) {
                    return;
                }
                sink.emit(sink.ctx, lx, y, lz, st);
            };
            static const int DBONE[][2] = {
                {0, 8}, {1, 8}, {2, 8}, {3, 8}, {4, 8}, {5, 8}, {6, 8}, {7, 8}, {8, 8},
                {1, 6}, {3, 6}, {5, 6}, {7, 6}, {1, 10}, {3, 10}, {5, 10}, {7, 10},
                {2, 7}, {4, 7}, {6, 7}, {2, 9}, {4, 9}, {6, 9},
            };
            for (const auto& c : DBONE) emit_d(c[0], base, c[1], p.bone_block);
            emit_d(0, base, 6, p.coal_ore);
            emit_d(0, base, 10, p.coal_ore);
        }
    }
    return 0;
}

namespace {

// 第 118 轮：下界 5 群系（nether_wastes / soul_sand_valley / crimson_forest /
// warped_forest / basalt_deltas）按大尺度噪声 + 中尺度噪声划分；未知 key 回退
// nether_wastes。与地形/群系 cells 共用同一函数，保证 cells 与方块表面一致。
enum class NetherBiome : std::uint8_t {
    Wastes = 0,
    SoulSandValley,
    CrimsonForest,
    WarpedForest,
    BasaltDeltas,
};

NetherBiome nether_biome_at(std::uint64_t s, int wx, int wz) noexcept {
    const double n = fbm2(s, static_cast<double>(wx) / 96.0,
                          static_cast<double>(wz) / 96.0, 2, 320);
    if (n > 0.28) return NetherBiome::SoulSandValley;
    if (n < -0.28) return NetherBiome::BasaltDeltas;
    const double d = fbm2(s, static_cast<double>(wx) / 34.0,
                          static_cast<double>(wz) / 34.0, 2, 321);
    if (d > 0.18) return NetherBiome::CrimsonForest;
    if (d < -0.18) return NetherBiome::WarpedForest;
    return NetherBiome::Wastes;
}

// 维度群系常量（线缆 id 来自真实 biome 标签表；未解析时 -1 → 回退 plains/0）。
int dim_biome_wire(int dimension) {
    // 第 117 轮：下界/末地群系线缆 id 直接按真实 minecraft:worldgen/biome 注册表项查找
    // （nether_wastes / the_end 不在 overworld 群系枚举里，旧 biome_wire_id_for_key 会回退 0）。
    if (dimension == static_cast<int>(Dim::Nether)) {
        const int id = biome_wire_id_any_key("minecraft:nether_wastes");
        return id >= 0 ? id : 0;
    }
    if (dimension == static_cast<int>(Dim::End)) {
        static const int id = biome_wire_id_any_key("minecraft:the_end");
        return id >= 0 ? id : 0;
    }
    return biome_wire_id(Biome::Plains);
}

void fill_dim_biome_cells(int dimension, std::uint8_t* out_24x64) {
    if (out_24x64 == nullptr) return;
    const std::uint8_t id = static_cast<std::uint8_t>(dim_biome_wire(dimension));
    std::memset(out_24x64, id, static_cast<std::size_t>(kSections) * 64u);
}

// 下界 5 群系：按 4×4 cell 中心列取 nether_biome_at，填入 24 段（每段同值）。
const std::array<int, 5>& nether_wire_ids() {
    static const auto ids = [] {
        constexpr const char* keys[] = {
            "minecraft:nether_wastes", "minecraft:soul_sand_valley",
            "minecraft:crimson_forest", "minecraft:warped_forest", "minecraft:basalt_deltas"
        };
        std::array<int, 5> result{};
        for (std::size_t i = 0; i < result.size(); ++i) {
            const int id = biome_wire_id_any_key(keys[i]);
            result[i] = id >= 0 ? id : dim_biome_wire(static_cast<int>(Dim::Nether));
        }
        return result;
    }();
    return ids;
}

void fill_nether_biome_cells(std::uint64_t s, int base_x, int base_z,
                             std::uint8_t* out_24x64) {
    const auto& ids = nether_wire_ids();
    std::uint8_t column[4][4];
    for (int lz = 0; lz < 4; ++lz) {
        for (int lx = 0; lx < 4; ++lx) {
            const int wx = base_x + lx * 4 + 2;
            const int wz = base_z + lz * 4 + 2;
            column[lz][lx] = static_cast<std::uint8_t>(
                ids[static_cast<int>(nether_biome_at(s, wx, wz))]);
        }
    }
    for (int i = 0; i < kSections * 4; ++i) {
        std::memcpy(out_24x64 + i * 16, column, sizeof(column));
    }
}

using NetherBroad = noise::Field<3, 301, 46>;
using NetherFine = noise::Field<2, 302, 13>;
using NetherCeiling = noise::Field<2, 303, 38>;
using NetherPatch = noise::Field<2, 304, 21>;

int nether_height(double broad, double fine) noexcept {
    return std::clamp(static_cast<int>(std::floor(31.0 + broad * 26.0 + fine * 6.0 + 0.5)),
                      22, 70);
}

int nether_ground(std::uint64_t seed, int wx, int wz) {
    return nether_height(NetherBroad::sample(seed, wx, wz), NetherFine::sample(seed, wx, wz));
}

template<class Height, class CellBiome>
bool fossil_site(Height height, CellBiome cell_biome) {
    for (int z = 0; z < 3; ++z) {
        for (int x = 0; x < 3; ++x) {
            if (cell_biome(x, z) != NetherBiome::SoulSandValley) return false;
        }
    }
    for (int z = 2; z <= 8; ++z) {
        for (int x = 2; x <= 8; ++x) {
            const int h = height(x, z);
            if (h < 32 || h > 90) return false;
        }
    }
    return true;
}

int generate_nether_chunk(std::uint64_t s, int cx, int cz, const ChunkSink& sink,
                          const BlockPalette& p, char* err, std::size_t err_n) {
    if (p.netherrack == 0 || p.lava == 0 || p.bedrock == 0 || p.glowstone == 0 ||
        p.quartz_ore == 0 || p.soul_sand == 0 || p.magma_block == 0) {
        if (err != nullptr && err_n != 0) {
            std::snprintf(err, err_n, "worldgen(nether): required block missing in registry");
        }
        return -1;
    }
    const int base_x = cx * 16;
    const int base_z = cz * 16;
    const SiteContext context{s, cx, cz, p};
    TerrainWriter writer(sink);
    int floors[16][16];
    NetherBiome nether_cells[4][4];
    const NetherBroad::Tile broad(s, base_x, base_z);
    const NetherFine::Tile fine(s, base_x, base_z);
    const NetherCeiling::Tile ceiling(s, base_x, base_z);
    const NetherPatch::Tile patch(s, base_x, base_z);
    for (int z = 0; z < 4; ++z) {
        for (int x = 0; x < 4; ++x) {
            nether_cells[z][x] = nether_biome_at(s, base_x + x * 4 + 2, base_z + z * 4 + 2);
        }
    }
    for (int lz = 0; lz < 16; ++lz) {
        for (int lx = 0; lx < 16; ++lx) {
            const int wx = base_x + lx;
            const int wz = base_z + lz;
            const int h = nether_height(broad(lx, lz), fine(lx, lz));
            floors[lz][lx] = h;
            const double ceil_n = ceiling(lx, lz);
            int ceiling_y = static_cast<int>(std::floor(106.0 + ceil_n * 7.0 + 0.5));
            if (ceiling_y < 96) ceiling_y = 96;
            if (ceiling_y > 120) ceiling_y = 120;
            const auto ores = hash_column(s, wx, wz, 311);
            const double patch_n = patch(lx, lz);
            // 第 118 轮：群系地表。
            //   wastes：灵魂沙/沙砾/黑石/下界岩斑块；
            //   soul_sand_valley：顶层灵魂沙 + 灵魂土（全列）；
            //   crimson/warped forest：菌岩顶层 + 下界岩；basalt_deltas：玄武岩/黑石。
            // 按 4×4 cell 中心列取群系（与 0x2C biome cells 量化一致，边界列不撕裂）。
            const NetherBiome nb = nether_cells[lz / 4][lx / 4];
            std::uint16_t top_state = p.netherrack;
            std::uint16_t sub_state = p.netherrack;
            if (nb == NetherBiome::SoulSandValley) {
                top_state = p.soul_sand;
                sub_state = p.soul_soil != 0 ? p.soul_soil : p.soul_sand;
            } else if (nb == NetherBiome::CrimsonForest) {
                top_state = p.crimson_nylium != 0 ? p.crimson_nylium : p.netherrack;
                sub_state = p.netherrack;
            } else if (nb == NetherBiome::WarpedForest) {
                top_state = p.warped_nylium != 0 ? p.warped_nylium : p.netherrack;
                sub_state = p.netherrack;
            } else if (nb == NetherBiome::BasaltDeltas) {
                top_state = p.basalt != 0 ? p.basalt
                        : (p.blackstone != 0 ? p.blackstone : p.netherrack);
                sub_state = p.blackstone != 0 ? p.blackstone : p.netherrack;
            } else {
                if (patch_n > 0.22) top_state = p.soul_sand;
                else if (patch_n < -0.26) top_state = p.gravel != 0 ? p.gravel : p.netherrack;
                else if (patch_n > 0.10 && p.blackstone != 0) top_state = p.blackstone;
                sub_state = top_state == p.soul_sand && p.soul_soil != 0 ? p.soul_soil
                                                                        : p.netherrack;
            }
            for (int y = 0; y <= 127; ++y) {
                std::uint16_t state = 0;
                if (y == 0 || y == 127) {
                    state = p.bedrock;
                } else if (y <= h) {
                    if (y == h) {
                        state = top_state;
                    } else if (y >= h - 2) {
                        state = sub_state;
                    } else {
                        // 第 117 轮：石英 (1.0%)、岩浆块 (0.6%, y<=34)、下界金矿 (1.1%, y<=64)、
                        // 古残骸 (0.35%, y<=28, 每块 1 格).
                        const auto hash = mix64(ores ^ kHeightHashes[y - kMinY]);
                        const double r = unit01(hash);
                        if (r < 0.010) state = p.quartz_ore;
                        else if (r < 0.016 && y <= 34) state = p.magma_block;
                        else if (r < 0.026 && y <= 64 && p.nether_gold_ore != 0) {
                            state = p.nether_gold_ore;
                        } else if (r < 0.030 && y <= 28 && p.ancient_debris != 0) {
                            state = p.ancient_debris;
                        } else state = p.netherrack;
                    }
                } else if (y <= 31) {
                    state = p.lava;
                } else if (y >= ceiling_y) {
                    state = p.netherrack;
                }
                writer.write(lx, y, lz, state);
            }
            // 第 118 轮：绯红/诡异森林地表植被（菌/根；h+1 洞穴空间）。
            if (h + 1 < ceiling_y && h + 1 <= 126) {
                const double froll = unit01(hash3(s, wx, h + 1, wz, 318));
                if (nb == NetherBiome::CrimsonForest) {
                    if (p.crimson_fungus != 0 && froll < 0.012) {
                        sink.emit(sink.ctx, lx, h + 1, lz, p.crimson_fungus);
                    } else if (p.crimson_roots != 0 && froll < 0.040) {
                        sink.emit(sink.ctx, lx, h + 1, lz, p.crimson_roots);
                    }
                } else if (nb == NetherBiome::WarpedForest) {
                    if (p.warped_fungus != 0 && froll < 0.012) {
                        sink.emit(sink.ctx, lx, h + 1, lz, p.warped_fungus);
                    } else if (p.warped_roots != 0 && froll < 0.040) {
                        sink.emit(sink.ctx, lx, h + 1, lz, p.warped_roots);
                    }
                }
            }
            // 萤石簇：垂挂在天花板下方（仅洞穴空间内，稀疏）。
            for (int gy = ceiling_y - 1; gy >= ceiling_y - 3 && gy > h + 2; --gy) {
                const double r = unit01(hash3(s, wx, gy, wz, 317));
                if (r < 0.020) {
                    sink.emit(sink.ctx, lx, gy, lz, p.glowstone);
                    if (r < 0.008 && gy - 1 > h + 2) {
                        sink.emit(sink.ctx, lx, gy - 1, lz, p.glowstone);
                    }
                }
            }
        }
    }
    // ---- 第 125 轮：下界巨型菌（绯红/诡异森林；每区块每种至多 1 株，确定性） ----
    //   选取该群系 4x4 cell 内的列（钳制本地 2..13；菌盖越界裁剪），菌柄 4~6 高，
    //   菌盖 5x5(r2, 底) + 3x3(r1, 上两层)，菌盖底嵌 shroomlight；所有坐标在区块内。
    if (p.crimson_stem != 0 && p.warped_stem != 0 && p.crimson_wart_block != 0
            && p.warped_wart_block != 0 && p.shroomlight != 0) {
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < 1 || y > 126) return;
            sink.emit(sink.ctx, lx, y, lz, st);
        };
        for (int kind = 0; kind < 2; ++kind) {
            const NetherBiome want = kind == 0 ? NetherBiome::CrimsonForest
                                               : NetherBiome::WarpedForest;
            const std::uint16_t stem = kind == 0 ? p.crimson_stem : p.warped_stem;
            const std::uint16_t wart = kind == 0 ? p.crimson_wart_block : p.warped_wart_block;
            int best_lx = -1, best_lz = -1;
            std::uint64_t best_h = 0;
            for (int gz = 0; gz < 4; ++gz) {
                for (int gx = 0; gx < 4; ++gx) {
                    if (nether_cells[gz][gx] != want) continue;
                    for (int dz = 0; dz < 4; ++dz) {
                        for (int dx = 0; dx < 4; ++dx) {
                            const int lx = gx * 4 + dx;
                            const int lz = gz * 4 + dz;
                            if (lx < 2 || lx > 13 || lz < 2 || lz > 13) continue;
                            const std::uint64_t hh = hash3(s, cx * 16 + lx, 950 + kind,
                                                           cz * 16 + lz, 440);
                            if (best_lx < 0 || hh > best_h) {
                                best_lx = lx;
                                best_lz = lz;
                                best_h = hh;
                            }
                        }
                    }
                }
            }
            if (best_lx < 0) continue;
            const int h = floors[best_lz][best_lx];
            const int th = 4 + static_cast<int>(best_h % 3u); // 4..6
            const int base_y = h + th;
            for (int dy = 1; dy <= th; ++dy) {
                emit_at(best_lx, h + dy, best_lz, stem);
            }
            // 菌盖：底层 5x5（r2，去四角）y=base_y；上层 3x3（r1）y=base_y+1..+2。
            for (int dx = -2; dx <= 2; ++dx) {
                for (int dz = -2; dz <= 2; ++dz) {
                    if (std::abs(dx) == 2 && std::abs(dz) == 2) continue;
                    if (dx == 0 && dz == 0) {
                        emit_at(best_lx, base_y, best_lz, stem);
                    } else {
                        emit_at(best_lx + dx, base_y, best_lz + dz, wart);
                    }
                }
            }
            for (int dy = 1; dy <= 2; ++dy) {
                for (int dx = -1; dx <= 1; ++dx) {
                    for (int dz = -1; dz <= 1; ++dz) {
                        if (dx == 0 && dz == 0) {
                            emit_at(best_lx, base_y + dy, best_lz, stem);
                        } else {
                            emit_at(best_lx + dx, base_y + dy, best_lz + dz, wart);
                        }
                    }
                }
            }
            // 菌盖底嵌 4 个菌光体（r2 的边中点偏内一格处：±1 层的? 用 r2 四边中点）。
            emit_at(best_lx + 2, base_y, best_lz, p.shroomlight);
            emit_at(best_lx - 2, base_y, best_lz, p.shroomlight);
            emit_at(best_lx, base_y, best_lz + 2, p.shroomlight);
            emit_at(best_lx, base_y, best_lz - 2, p.shroomlight);
        }
    }
    // ---- 第 177 轮（round 125）：下界化石（nether fossil：灵魂沙峡谷地表骨块，固定 (14,8)） ----
    //   区块 (14,8) 本地足迹 x2..8,z2..8（7×7；对应 3×3 群系 cell 全 soul_sand_valley；
    //   地面 h 47..50 → 无熔岩海）。骨块替换各列地表顶（y=h）：脊柱 (x,5) x2..8（7）；
    //   肋 (3,4)(3,6)(5,4)(5,6)（4）；两端 (2,4)(2,6)(8,4)(8,6)（4）→ 共 15 骨块。
    //   静态标本地表化石（无 loot/BE/头颅细节）；固定单站点。
    if (sites::fossil.at(cx, cz) && context.supports(Kind::Fossil)) {
        PieceWriter piece(sink, Kind::Fossil, cx, cz);
        auto emit_f = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 2 || lx > 8 || lz < 2 || lz > 8 || y < 1 || y > 126) return;
            piece.write(lx, y, lz, st);
        };
        if (fossil_site([&](int x, int z) { return floors[z][x]; },
                        [&](int x, int z) { return nether_cells[z][x]; })) {
            static const int NFOSSIL[][2] = {
                {2, 5}, {3, 5}, {4, 5}, {5, 5}, {6, 5}, {7, 5}, {8, 5},
                {3, 4}, {3, 6}, {5, 4}, {5, 6},
                {2, 4}, {2, 6}, {8, 4}, {8, 6},
            };
            for (const auto& c : NFOSSIL) {
                const int lx = c[0];
                const int lz = c[1];
                emit_f(lx, floors[lz][lx], lz, p.bone_block);
            }
        }
    }
    // ---- 第 120 轮：下界要塞桥（沿 x 轴，z=6..10，x∈[-96,96]） ----
    //   y=64 桥面（5 宽下界砖）；y=65 两侧下界砖栅栏；每 24 格桥墩（x=-96..96，
    //   3x5 下界砖柱下探 y=40）。跨区块按世界坐标确定性拼接（每区块只发本块内部分），
    //   任意加载顺序/邻区都连续；与地形重叠处后发覆盖（桥下地形保留）。
    if (cz == 0 && cx >= -6 && cx <= 6 && context.supports(Kind::Fortress)) {
        // All thirteen chunks refer to the same bridge. Its supports are
        // separate boxes, so the space between them is not inside a piece.
        const int fortress_kind = static_cast<int>(Kind::Fortress);
        if (sink.pieces) {
            sink.pieces->push_back({fortress_kind, 0, 0, {-96, 64, 6, 96, p.nether_brick_fence ? 65 : 64, 10}});
        }
        auto emit_w = [&](int wx, int y, int wz, std::uint16_t st) {
            if (st == 0) return;
            const int lx = wx - base_x;
            const int lz = wz - base_z;
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < 0 || y > 127) return;
            sink.emit(sink.ctx, lx, y, lz, st);
        };
        for (int wx = std::max(-96, base_x); wx <= std::min(96, base_x + 15); ++wx) {
            for (int wz = 6; wz <= 10; ++wz) emit_w(wx, 64, wz, p.nether_bricks);
            // Giant fungi and high ground must not seal the walkway.
            for (int wz = 7; wz <= 9; ++wz)
                for (int y = 65; y <= 68; ++y) emit_w(wx, y, wz, fortress::carve);
            if (p.nether_brick_fence != 0) {
                emit_w(wx, 65, 6, p.fortress_blocks.rail_x);
                emit_w(wx, 65, 10, p.fortress_blocks.rail_x);
            }
        }
        for (int wx = -96; wx <= 96; wx += 24) {
            if (sink.pieces && cx == 0) {
                sink.pieces->push_back({fortress_kind, 0, 0,
                    {std::max(-96, wx - 1), 40, 6, std::min(96, wx + 1), 63, 10}});
            }
            for (int dx = -1; dx <= 1; ++dx) {
                const int px = wx + dx;
                if (px < -96 || px > 96) continue; // 桥体严格限定 x∈[-96,96]
                for (int wz = 6; wz <= 10; ++wz) {
                    for (int y = 40; y <= 63; ++y) {
                        emit_w(px, y, wz, p.nether_bricks);
                    }
                }
            }
        }
    }
    if (cx >= -4 && cx <= 3 && cz >= -2 && cz <= 2 && context.supports(Kind::Fortress)) {
        if (sink.pieces) {
            fortress::pieces(base_x, base_z, [&](const fortress::Bounds& bounds) {
                sink.pieces->push_back({static_cast<int>(Kind::Fortress), 0, 0, bounds});
            });
        }
        fortress::generate(base_x, base_z, p.fortress_blocks,
            [&](int x, int y, int z, std::uint16_t state) {
                sink.emit(sink.ctx, x-base_x, y, z-base_z, state);
            });
    }
    // ---- 第 162 轮（round 117）：下界堡垒遗迹（bastion remnant：桥式前哨，固定区块 (5,5)） ----
    //   位置：区块 (5,5)（世界 x80..95,z80..95，远离 x 轴要塞桥 z6..10）；足迹本地 x∈[1,13],
    //   z∈[1,13]（13×13，中心 (7,7)）；by = 足迹内最大地面 h + 1（确定性派生，无固定 y）。
    //   低洼列 h+1..by-1 黑石填基；by：边黑石砖/内磨制黑石 + 4 镀金角饰 (3,3)(11,3)(3,11)(11,11)；
    //   外墙 by+1..by+3（环 x/z∈{1,13}）：4 角雕纹黑石；南门 z=13 x=6..8 的 by+1..by+2 空气、
    //   by+3 门楣雕纹；北窗 z=1 x=6..7、东窗 x=13 z=6..7、西窗 x=1 z=6..7（均 by+2 空气）；其余
    //   黑石砖；室内 x2..12,z2..12：by+1..by+3 空气，by+1 中央 2×2 金块 (6..7,6..7) + 4 镀金
    //   基座 (5,6)(8,6)(5,7)(8,7)；by+4 整层 13×13 黑石砖屋顶；by+5 垛口（环上 lx+lz 奇数为
    //   黑石砖，8 个灯位 (1,6)(1,8)(13,6)(13,8)(6,1)(8,1)(6,13)(8,13) 为菌光体，4 角雕纹）；
    //   中央 3×3 塔 x6..8,z6..8：by+5..by+7 砖环 + 中心空气、by+8 全 3×3 雕纹黑石、
    //   by+9 顶饰 (7,7) 金块；by+5..by+9 足迹先清空气（防巨型菌残留），再放垛口/塔/顶饰。
    //   静态，无猪灵/疣猪兽/金块战利品箱/岩浆/塔桥；不跨区块。
    if (sites::bastion.at(cx, cz) && context.supports(Kind::Bastion)) {
        PieceWriter piece(sink, Kind::Bastion, cx, cz);
        auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (st == 0 || lx < 1 || lx > 13 || lz < 1 || lz > 13
                    || y < 1 || y > 126) {
                return;
            }
            piece.write(lx, y, lz, st);
        };
        int max_h = 0;
        for (int lz = 1; lz <= 13; ++lz) {
            for (int lx = 1; lx <= 13; ++lx) {
                const int hh = floors[lz][lx];
                if (hh > max_h) max_h = hh;
            }
        }
        const int by = max_h + 1;
        auto ring = [](int lx, int lz) {
            return lx == 1 || lx == 13 || lz == 1 || lz == 13;
        };
        auto corner = [](int lx, int lz) {
            return (lx == 1 || lx == 13) && (lz == 1 || lz == 13);
        };
        auto lantern = [](int lx, int lz) {
            return (lx == 1 || lx == 13) && (lz == 6 || lz == 8);
        };
        auto lantern2 = [](int lx, int lz) {
            return (lz == 1 || lz == 13) && (lx == 6 || lx == 8);
        };
        auto gate = [](int lx, int lz) {
            return lz == 13 && lx >= 6 && lx <= 8;
        };
        auto win = [](int lx, int lz) {
            return (lz == 1 && (lx == 6 || lx == 7))
                || (lx == 13 && (lz == 6 || lz == 7))
                || (lx == 1 && (lz == 6 || lz == 7));
        };
        // 1) 地基：低洼列黑石。
        for (int lz = 1; lz <= 13; ++lz) {
            for (int lx = 1; lx <= 13; ++lx) {
                for (int y = floors[lz][lx] + 1; y <= by - 1; ++y) {
                    emit_at(lx, y, lz, p.blackstone);
                }
            }
        }
        // 2) by 平台：边黑石砖；内磨制黑石；4 镀金角饰。
        for (int lz = 1; lz <= 13; ++lz) {
            for (int lx = 1; lx <= 13; ++lx) {
                std::uint16_t st = ring(lx, lz) ? p.polished_blackstone_bricks
                                                : p.polished_blackstone;
                if ((lx == 3 || lx == 11) && (lz == 3 || lz == 11)) {
                    st = p.gilded_blackstone;
                }
                emit_at(lx, by, lz, st);
            }
        }
        // 3) 外墙 by+1..by+3。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 1; lz <= 13; ++lz) {
                for (int lx = 1; lx <= 13; ++lx) {
                    if (!ring(lx, lz)) continue;
                    if (corner(lx, lz)) {
                        emit_at(lx, y, lz, p.chiseled_polished_blackstone);
                    } else if (gate(lx, lz) && y <= by + 2) {
                        emit_at(lx, y, lz, 0xFFFFu);
                    } else if (gate(lx, lz) && y == by + 3) {
                        emit_at(lx, y, lz, p.chiseled_polished_blackstone);
                    } else if (y == by + 2 && win(lx, lz)) {
                        emit_at(lx, y, lz, 0xFFFFu);
                    } else {
                        emit_at(lx, y, lz, p.polished_blackstone_bricks);
                    }
                }
            }
        }
        // 4) 室内 by+1..by+3 空气 + by+1 金块 2×2 + 4 镀金基座。
        for (int y = by + 1; y <= by + 3; ++y) {
            for (int lz = 2; lz <= 12; ++lz) {
                for (int lx = 2; lx <= 12; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        for (int lz = 6; lz <= 7; ++lz) {
            for (int lx = 6; lx <= 7; ++lx) emit_at(lx, by + 1, lz, p.gold_block);
        }
        emit_at(5, by + 1, 6, p.gilded_blackstone);
        emit_at(8, by + 1, 6, p.gilded_blackstone);
        emit_at(5, by + 1, 7, p.gilded_blackstone);
        emit_at(8, by + 1, 7, p.gilded_blackstone);
        // 5) by+4 整层屋顶。
        for (int lz = 1; lz <= 13; ++lz) {
            for (int lx = 1; lx <= 13; ++lx) {
                emit_at(lx, by + 4, lz, p.polished_blackstone_bricks);
            }
        }
        // 6) by+5..by+9 先清空（巨型菌/地形残留），再放垛口/塔/顶饰。
        for (int y = by + 5; y <= by + 9; ++y) {
            for (int lz = 1; lz <= 13; ++lz) {
                for (int lx = 1; lx <= 13; ++lx) emit_at(lx, y, lz, 0xFFFFu);
            }
        }
        // 垛口 by+5：角雕纹 / 8 灯位菌光体 / 奇数和黑石砖。
        for (int lz = 1; lz <= 13; ++lz) {
            for (int lx = 1; lx <= 13; ++lx) {
                if (!ring(lx, lz)) continue;
                if (corner(lx, lz)) {
                    emit_at(lx, by + 5, lz, p.chiseled_polished_blackstone);
                } else if (lantern(lx, lz) || lantern2(lx, lz)) {
                    emit_at(lx, by + 5, lz, p.shroomlight);
                } else if (((lx + lz) & 1) == 1) {
                    emit_at(lx, by + 5, lz, p.polished_blackstone_bricks);
                }
            }
        }
        // 中央 3×3 塔：by+5..by+7 砖环 + 中心空气；by+8 全雕纹；by+9 顶饰金块。
        for (int y = by + 5; y <= by + 7; ++y) {
            for (int lz = 6; lz <= 8; ++lz) {
                for (int lx = 6; lx <= 8; ++lx) {
                    if (lx == 7 && lz == 7) continue;
                    emit_at(lx, y, lz, p.polished_blackstone_bricks);
                }
            }
        }
        for (int lz = 6; lz <= 8; ++lz) {
            for (int lx = 6; lx <= 8; ++lx) {
                emit_at(lx, by + 8, lz, p.chiseled_polished_blackstone);
            }
        }
        emit_at(7, by + 9, 7, p.gold_block);
    }
    return 0;
}

// 第 119 轮：末地外岛（每个外层区块按哈希至多 1 座，岛体完全落在本区块内：
// 中心 lx/lz∈[5,10]、半径 4~5；区块中心距原点 >=96 才生成，避免与主岛重叠）。
// 末地城固定在区块 (6,6)（世界中心 (104,104)，r≈147）：强制岛半径 7、基面 y=62。
struct EndOuterIsland {
    bool exists = false;
    int ilx = 0, ilz = 0, rad = 0, base_top = 0;
    bool city = false;
};

EndOuterIsland end_outer_island(std::uint64_t s, int cx, int cz) noexcept {
    EndOuterIsland out{};
    // The arrival platform straddles the z=-1/0 chunk boundary. No random
    // island, tree or overhang may occupy the platform or the space above it.
    if (cx == 6 && (cz == -1 || cz == 0)) return out;
    const double ccx = static_cast<double>(cx * 16 + 8);
    const double ccz = static_cast<double>(cz * 16 + 8);
    if (ccx * ccx + ccz * ccz < 96.0 * 96.0) return out;
    const bool city = sites::end_city.at(cx, cz);
    const std::uint64_t h = hash3(s, cx, 700, cz, 420);
    const bool exists = city || unit01(h) < 0.45;
    if (!exists) return out;
    out.exists = true;
    out.city = city;
    out.ilx = city ? 8 : 5 + static_cast<int>((h >> 8) % 6u);
    out.ilz = city ? 8 : 5 + static_cast<int>((h >> 16) % 6u);
    out.rad = city ? 7 : 4 + static_cast<int>((h >> 24) % 2u);
    out.base_top = city ? 62 : 56 + static_cast<int>((h >> 32) % 8u);
    return out;
}

// Only the narrow belt near r=1024 can have a gateway island. Reserve the
// whole intersected chunk so a random island cannot intrude on a landing.
int end_gateway_island(int cx, int cz) noexcept {
    if (cx < -65 || cx > 64 || cz < -65 || cz > 64 ||
        (cx >= -44 && cx < 44 && cz >= -44 && cz < 44)) return -1;
    const int x = cx * 16, z = cz * 16, r = end_layout::kOuterRadius;
    for (int i = 0; i < 20; ++i) {
        const auto p = end_layout::outer_gateway(i);
        if (p.x + r >= x && p.x - r < x + 16 && p.z + r >= z && p.z - r < z + 16)
            return i;
    }
    return -1;
}

// An empty End chunk is valid. The store records successful generation
// independently of whether the sink ever received a block.
int generate_end_chunk(std::uint64_t s, int cx, int cz, const ChunkSink& sink,
                       const BlockPalette& p, char* err, std::size_t err_n) {
    if (p.end_stone == 0 || p.obsidian == 0 || p.bedrock == 0 ||
        p.spike_fire == 0 || p.spike_bars[15] == 0) {
        if (err != nullptr && err_n != 0) {
            std::snprintf(err, err_n, "worldgen(end): required block missing in registry");
        }
        return -1;
    }
    const int base_x = cx * 16;
    const int base_z = cz * 16;
    // The central island is entirely inside this box. Reuse its actual
    // surface for chorus and never square large world coordinates in int32.
    const bool central = cx >= -6 && cx < 6 && cz >= -6 && cz < 6;
    std::uint8_t chorus_top[16][16]{};
    if (central) {
        // Higher terrain never crosses the y=65 corner clearance. Mark the
        // solid columns only, with no carve pass and no neighbor chunk IO.
        bool pillar[16][16]{};
        if (cx >= -3 && cx < 3 && cz >= -3 && cz < 3) {
            for (const auto& spike : end_layout::spikes(static_cast<std::int64_t>(s))) {
                end_layout::spike_cells(spike, base_x, base_z, base_x + 15, base_z + 15,
                    [&](int x, int y, int z, end_layout::Cell cell, unsigned bits) {
                        const int lx = x - base_x, lz = z - base_z;
                        using enum end_layout::Cell;
                        if (cell == Air) return true;
                        if (y == 0) pillar[lz][lx] = true;
                        const auto state = cell == Obsidian ? p.obsidian : cell == Bedrock ?
                            p.bedrock : cell == Fire ? p.spike_fire : p.spike_bars[bits];
                        sink.emit(sink.ctx, lx, y, lz, state);
                        return true;
                    });
            }
        }
        // A flat, unobstructed altar apron blends into low hills. Vary the
        // coast in world space and taper the underside toward the rim. Each
        // lattice point is sampled once per tile, independent of load order.
        const noise::Field<3, 401, 34>::Tile hills(s, base_x, base_z);
        const noise::Field<2, 402, 27>::Tile underside(s, base_x, base_z);
        const noise::Field<3, 403, 39>::Tile coast(s, base_x, base_z);
        for (int lz = 0; lz < 16; ++lz) {
            for (int lx = 0; lx < 16; ++lx) {
                if (pillar[lz][lx]) continue;
                const double x = base_x + lx, z = base_z + lz;
                const double r = std::sqrt(x * x + z * z);
                const double radius = 78.0 + 6.5 * coast(lx, lz);
                if (r >= radius) continue;
                const double hills_scale = smoothstep(std::clamp((r - 8.0) / 18.0, 0.0, 1.0));
                const double edge = r > 48.0 ? smoothstep((r - 48.0) / (radius - 48.0)) : 0.0;
                const double n = hills(lx, lz);
                const int top = static_cast<int>(std::floor(
                    63.5 + (n > 0.0 ? 2.45 : 4.0) * hills_scale * n - 9.0 * edge));
                const double f = r / radius;
                const int bottom = top - 1 - static_cast<int>(
                    (28.0 + 6.0 * underside(lx, lz)) * (1.0 - f * f));
                for (int y = bottom; y <= top; ++y) {
                    sink.emit(sink.ctx, lx, y, lz, p.end_stone);
                }
                if (r > 10.0 && r < 33.0) chorus_top[lz][lx] = static_cast<std::uint8_t>(top);
            }
        }
    }
    // ---- 第 119 轮：末地外岛 + 末地城 ----
    {
        if (const int index = end_gateway_island(cx, cz); index >= 0) {
            const int floor = end_layout::outer_gateway(index).y - 3;
            end_layout::for_outer_island(index,
                [&](int x, int y, int z, const char*, const char* const*, const char* const*, int) {
                    if (y <= floor && x >= base_x && x < base_x + 16 && z >= base_z && z < base_z + 16)
                        sink.emit(sink.ctx, x - base_x, y, z - base_z, p.end_stone);
                    return true;
                });
            return 0; // no city or ship sites at this distance
        }
        const EndOuterIsland isl = end_outer_island(s, cx, cz);
        if (isl.exists) {
            for (int lz = 0; lz < 16; ++lz) {
                for (int lx = 0; lx < 16; ++lx) {
                    const int dx = lx - isl.ilx;
                    const int dz = lz - isl.ilz;
                    const int d2 = dx * dx + dz * dz;
                    if (d2 > isl.rad * isl.rad) continue;
                    // 外岛较薄：半径越大顶面越低，底 5 格。
                    const int top = isl.base_top - d2 / 12;
                    const int bottom = top - 5 - (isl.city ? 2 : 0);
                    for (int y = bottom; y <= top; ++y) {
                        sink.emit(sink.ctx, lx, y, lz, p.end_stone);
                    }
                    // 外岛紫颂（城内柱基范围跳过）。
                    if (p.chorus_plant != 0 && p.chorus_flower != 0
                            && !(isl.city && std::abs(dx) <= 3 && std::abs(dz) <= 3)) {
                        const int wx = base_x + lx;
                        const int wz = base_z + lz;
                        if (unit01(hash3(s, wx, 7, wz, 421)) < 0.10) {
                            const int hgt = 2 + static_cast<int>(hash3(s, wx, 8, wz, 422) % 3);
                            int y = top + 1;
                            for (int i = 0; i < hgt && y <= 120; ++i, ++y) {
                                sink.emit(sink.ctx, lx, y, lz, p.chorus_plant);
                            }
                            if (y <= 120) sink.emit(sink.ctx, lx, y, lz, p.chorus_flower);
                        }
                    }
                }
            }
            if (isl.city) {
                PieceWriter piece(sink, Kind::EndCity, cx, cz);
                // 末地城：5x5 紫珀塔（基面 y=62；地板 63；墙 64..82；内层地板 + 屋顶）。
                const std::uint16_t wall = p.purpur_block != 0 ? p.purpur_block : p.end_stone;
                const std::uint16_t rod = p.end_rod != 0 ? p.end_rod : wall;
                const int y0 = isl.base_top; // 62（岛中心顶面）
                const int clx = isl.ilx;
                const int clz = isl.ilz;
                auto emit_at = [&](int lx, int y, int lz, std::uint16_t st) {
                    if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < 0 || y > 127) return;
                    piece.write(lx, y, lz, st);
                };
                for (int dy = 0; dy <= 23; ++dy) {
                    for (int dx = -2; dx <= 2; ++dx) {
                        for (int dz = -2; dz <= 2; ++dz) {
                            const bool edge = (dx == -2 || dx == 2 || dz == -2 || dz == 2);
                            const bool floor = (dy == 1 || dy == 6 || dy == 12 || dy == 18);
                            const bool roof = (dy == 21 && std::abs(dx) <= 2 && std::abs(dz) <= 2);
                            const bool cap = (dy == 22 && std::abs(dx) <= 1 && std::abs(dz) <= 1);
                            const int y = y0 + dy;
                            if (floor || roof || cap) {
                                emit_at(clx + dx, y, clz + dz, wall);
                            } else if (dy >= 2 && dy <= 20 && edge) {
                                // 窗：墙面中点处末地烛（每 6 层）；其余紫珀。
                                const bool window = ((dy == 4 || dy == 10 || dy == 16)
                                                     && ((dx == 0 && std::abs(dz) == 2)
                                                         || (dz == 0 && std::abs(dx) == 2)));
                                emit_at(clx + dx, y, clz + dz, window ? rod : wall);
                            } else if (dy == 23 && dx == 0 && dz == 0) {
                                emit_at(clx + 0, y, clz + 0, rod); // 顶灯
                            }
                        }
                    }
                }
                // 四角末地烛塔尖。
                for (int sx = -1; sx <= 1; sx += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        emit_at(clx + 2 * sx, y0 + 22, clz + 2 * sz, wall);
                        emit_at(clx + 2 * sx, y0 + 23, clz + 2 * sz, rod);
                    }
                }
            }
        }
    }
    // ---- 第 157 轮（round 114）：末地船（外岛区块 (7,6)；固定 y=63 船底） ----
    //   端石平台 by-5..by-1（by=63 → 58..62）覆盖 x4..12,z1..15；清空 by..by+9 后再铺：
    //   紫珀船体 H 115 格 = 船首 z1 尖 (8,1) + z2 x7..9 + z3 x6..10 + z4..14 x4..12 +
    //   z15 x5..11；by 底板 / by+1 全 H 甲板紫珀；by+2 边缘紫珀/内部空气/桅杆/船尾舱
    //   x6..10,z12..14（北门 (8,12) 空气、舱内 x7..9,z13 空气、其余紫珀墙）；by+3 边缘
    //   末地石砖带/内部空气/桅杆/舱墙（门楣 (8,12) 紫珀）；by+4 舱顶 5×3 末地石砖 +
    //   桅杆 + 船首 (8,1)/船尾 (8,15) 末地烛；by+5..by+8 桅杆（紫珀，by+1..by+8 共 8 高）；
    //   by+6..by+7 白羊毛帆 z=8 x=5,6,7,9,10,11（6+6=12 格）；by+9 桅杆顶末地烛 (8,8)；
    //   by+10..by+12 空气。静态，无龙头/潜影贝/箱子/战利品/酿造台/末地烛灯阵/功能方块。
    const bool ship_blocks = p.purpur_block != 0 && p.end_rod != 0 && p.end_stone != 0 &&
                             p.end_stone_bricks != 0 && p.white_wool != 0;
    constexpr int ship_y = 63;
    const bool ship_chunk = cx == 7 && cz == 6;
    if (sink.pieces && ship_blocks && (ship_chunk || sites::end_city.at(cx, cz))) {
        sink.pieces->push_back({static_cast<int>(Kind::EndCity), 6, 6,
            {7 * 16 + 4, ship_y - 5, 6 * 16 + 1, 7 * 16 + 12, ship_y + 9, 6 * 16 + 15}});
    }
    if (ship_chunk && ship_blocks) {
        auto ship_at = [&](int lx, int y, int lz, std::uint16_t st) {
            if (lx < 0 || lx > 15 || lz < 0 || lz > 15 || y < 0 || y > 127) return;
            sink.emit(sink.ctx, lx, y, lz, st);
        };
        auto in_hull = [](int lx, int lz) {
            if (lz == 1) return lx == 8;
            if (lz == 2) return lx >= 7 && lx <= 9;
            if (lz == 3) return lx >= 6 && lx <= 10;
            if (lz >= 4 && lz <= 14) return lx >= 4 && lx <= 12;
            if (lz == 15) return lx >= 5 && lx <= 11;
            return false;
        };
        auto is_ring = [&](int lx, int lz) {
            if (!in_hull(lx, lz)) return false;
            return !in_hull(lx - 1, lz) || !in_hull(lx + 1, lz)
                || !in_hull(lx, lz - 1) || !in_hull(lx, lz + 1);
        };
        const int by = ship_y;
        // 1) 端石平台 + 清空 by..by+9（覆盖可能的外岛紫颂）。
        for (int lz = 1; lz <= 15; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) {
                for (int y = by - 5; y <= by - 1; ++y) ship_at(lx, y, lz, p.end_stone);
                for (int y = by; y <= by + 9; ++y) ship_at(lx, y, lz, 0xFFFFu);
            }
        }
        // 2) by 底板/甲板 + by+1 全 H 甲板（紫珀）。
        for (int lz = 1; lz <= 15; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) {
                if (!in_hull(lx, lz)) continue;
                ship_at(lx, by, lz, p.purpur_block);
                ship_at(lx, by + 1, lz, p.purpur_block);
            }
        }
        // 3) by+2：边缘紫珀/内部空气/桅杆/船舱墙（北门 & 舱内空气）。
        for (int lz = 1; lz <= 15; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) {
                if (!in_hull(lx, lz)) continue;
                ship_at(lx, by + 2, lz, is_ring(lx, lz) ? p.purpur_block : 0xFFFFu);
            }
        }
        for (int lz = 12; lz <= 14; ++lz) {
            for (int lx = 6; lx <= 10; ++lx) {
                const bool inside = lx >= 7 && lx <= 9 && lz == 13;
                const bool door = lx == 8 && lz == 12;
                ship_at(lx, by + 2, lz, (inside || door) ? 0xFFFFu : p.purpur_block);
            }
        }
        ship_at(8, by + 2, 8, p.purpur_block);
        // 4) by+3：边缘末地石砖带/内部空气/桅杆/舱墙（门楣紫珀）。
        for (int lz = 1; lz <= 15; ++lz) {
            for (int lx = 4; lx <= 12; ++lx) {
                if (!in_hull(lx, lz)) continue;
                ship_at(lx, by + 3, lz, is_ring(lx, lz) ? p.end_stone_bricks : 0xFFFFu);
            }
        }
        for (int lz = 12; lz <= 14; ++lz) {
            for (int lx = 6; lx <= 10; ++lx) {
                const bool inside = lx >= 7 && lx <= 9 && lz == 13;
                ship_at(lx, by + 3, lz, inside ? 0xFFFFu : p.purpur_block);
            }
        }
        ship_at(8, by + 3, 8, p.purpur_block);
        // 5) by+4：舱顶末地石砖 + 桅杆 + 船首/船尾末地烛。
        for (int lz = 12; lz <= 14; ++lz) {
            for (int lx = 6; lx <= 10; ++lx) ship_at(lx, by + 4, lz, p.end_stone_bricks);
        }
        ship_at(8, by + 4, 8, p.purpur_block);
        ship_at(8, by + 4, 1, p.end_rod);
        ship_at(8, by + 4, 15, p.end_rod);
        // 6) by+5：桅杆。
        ship_at(8, by + 5, 8, p.purpur_block);
        // 7) by+6..by+7：白羊毛帆（z=8 x=5,6,7,9,10,11 共 12 格）+ 桅杆。
        for (int y = by + 6; y <= by + 7; ++y) {
            for (int lx : {5, 6, 7, 9, 10, 11}) ship_at(lx, y, 8, p.white_wool);
            ship_at(8, y, 8, p.purpur_block);
        }
        // 8) by+8 桅杆；by+9 桅杆顶末地烛。
        ship_at(8, by + 8, 8, p.purpur_block);
        ship_at(8, by + 9, 8, p.end_rod);
    }
    // 第 117 轮：末地紫颂植株（主岛陆地，稀疏；每株 2~4 节 + 顶部花）。
    if (central && p.chorus_plant != 0 && p.chorus_flower != 0) {
        for (int lz = 0; lz < 16; ++lz) {
            for (int lx = 0; lx < 16; ++lx) {
                const int top = chorus_top[lz][lx];
                if (!top) continue;
                const int wx = base_x + lx;
                const int wz = base_z + lz;
                if (unit01(hash3(s, wx, 7, wz, 411)) >= 0.010) continue;
                const int hgt = 2 + static_cast<int>(hash3(s, wx, 8, wz, 412) % 3);
                int y = top + 1;
                for (int i = 0; i < hgt && y <= 126; ++i, ++y) {
                    sink.emit(sink.ctx, lx, y, lz, p.chorus_plant);
                }
                if (y <= 126) sink.emit(sink.ctx, lx, y, lz, p.chorus_flower);
            }
        }
    }
    return 0;
}

}  // namespace

int generate_chunk_dim(std::int64_t seed, int dimension, int cx, int cz,
                       const ChunkSink& sink, char* err, std::size_t err_n) {
    if (dimension == static_cast<int>(Dim::Overworld)) {
        return generate_chunk(seed, cx, cz, sink, err, err_n);
    }
    if (sink.emit == nullptr) {
        if (err != nullptr && err_n != 0) std::snprintf(err, err_n, "worldgen: null sink");
        return -1;
    }
    const BlockPalette& p = palette();
    if (!p.ok) {
        if (err != nullptr && err_n != 0) {
            std::snprintf(err, err_n, "worldgen: required block missing in registry");
        }
        return -1;
    }
    const std::uint64_t s = static_cast<std::uint64_t>(seed);
    if (dimension == static_cast<int>(Dim::Nether)) {
        return generate_nether_chunk(s, cx, cz, sink, p, err, err_n);
    }
    if (dimension == static_cast<int>(Dim::End)) {
        return generate_end_chunk(s, cx, cz, sink, p, err, err_n);
    }
    if (err != nullptr && err_n != 0) err[0] = '\0';
    return 0;  // 未知维度：全 air（不伪造）
}

void chunk_biome_cells_dim(std::int64_t seed, int dimension, int cx, int cz,
                           std::uint8_t* out_24x64) {
    if (out_24x64 == nullptr) return;
    if (dimension == static_cast<int>(Dim::Overworld)) {
        chunk_biome_cells(seed, cx, cz, out_24x64);
        return;
    }
    if (dimension == static_cast<int>(Dim::Nether)) {
        fill_nether_biome_cells(static_cast<std::uint64_t>(seed), cx * 16, cz * 16,
                                out_24x64);
        return;
    }
    fill_dim_biome_cells(dimension, out_24x64);
}

void chunk_biome_cells(std::int64_t seed, int cx, int cz, std::uint8_t* out_24x64) {
    if (out_24x64 == nullptr) return;
    const std::uint64_t s = static_cast<std::uint64_t>(seed);
    const int base_x = cx * 16;
    const int base_z = cz * 16;
    // 每 4×4 水平 cell 取中心列；同一列群系对 24 个段相同。
    std::uint8_t column[4][4];
    for (int lz = 0; lz < 4; ++lz) {
        for (int lx = 0; lx < 4; ++lx) {
            const int wx = base_x + lx * 4 + 2;
            const int wz = base_z + lz * 4 + 2;
            const int h = height_from_seed(s, wx, wz);
            const Biome b = biome_from_height(s, wx, wz, h);
            column[lz][lx] = static_cast<std::uint8_t>(biome_wire_id(b));
        }
    }
    for (int i = 0; i < kSections * 4; ++i) {
        std::memcpy(out_24x64 + i * 16, column, sizeof(column));
    }
}

namespace {

Biome surface_biome_for(int wire_id) {
    for (int b = 0; b < kBiomeCount; ++b) {
        const auto biome = static_cast<Biome>(b);
        if (biome_wire_id(biome) == wire_id) return biome;
    }
    return Biome::Count;
}

int generated_wire(std::uint64_t seed, int dim, int x, int z) {
    if (dim == static_cast<int>(Dim::Nether)) {
        return nether_wire_ids()[static_cast<int>(nether_biome_at(seed, x, z))];
    }
    if (dim == static_cast<int>(Dim::End)) return dim_biome_wire(dim);
    return biome_wire_id(biome_from_height(seed, x, z, height_from_seed(seed, x, z)));
}

}  // namespace

// One ring scan for both pure worldgen and live searches. Store-backed searches
// honour saved cells and the current /fillbiome layer before sampling terrain.
// The legacy attrs table belongs only to the overworld, never to DIM-1 or DIM1.
int biome_source_ids(const mc_chunk_store* store, std::span<int> ids) {
    if (!store || ids.empty()) return 0;
    const int dim = mc_store_dimension(store);
    if (dim == 0 && store_detail::flat_preset(store).data_version) {
        ids[0] = biome_wire_id(Biome::Plains);
        return 1;
    }
    if (!mc_store_worldgen_enabled(store)) return 0;
    if (dim == static_cast<int>(Dim::End)) {
        ids[0] = dim_biome_wire(dim);
        return 1;
    }
    if (dim == static_cast<int>(Dim::Nether)) {
        const auto& nether = nether_wire_ids();
        if (ids.size() < nether.size()) return 0;
        std::copy(nether.begin(), nether.end(), ids.begin());
        return static_cast<int>(nether.size());
    }
    if (dim != 0 || ids.size() < kBiomeCount) return 0;
    for (int i = 0; i < kBiomeCount; ++i) ids[i] = biome_wire_id(static_cast<Biome>(i));
    return kBiomeCount;
}

int sample_biome_source(std::int64_t seed, int dimension, int x, int z) {
    if (dimension < 0 || dimension > 2 || x < -30000000 || x > 30000000 ||
        z < -30000000 || z > 30000000) return -1;
    return generated_wire(static_cast<std::uint64_t>(seed), dimension, (x & ~3) + 2, (z & ~3) + 2);
}

// Paper searches the generator in an east/south spiral. All current generators
// use a single biome for a vertical quart column, so the first sampled Y wins.
// /locate has a separate nearest-distance search over the edited world below.
bool search_biome_source(std::int64_t seed, int dimension, int ox, int oz, int radius,
                         int spacing, std::span<const int> ids, int (&result)[3]) {
    if (ids.empty() || dimension < 0 || dimension > 2 || radius < 0 || spacing <= 0 ||
        ox < -30000000 || ox > 30000000 || oz < -30000000 || oz > 30000000) return false;
    std::array<bool, biomeoverrides::kBiomeCount> accepted{};
    for (int wire : ids) {
        if (static_cast<unsigned>(wire) >= accepted.size()) return false;
        accepted[wire] = true;
    }
    const bool single = dimension == 0 && ids.size() == 1;
    const auto target = single ? surface_biome_for(ids[0]) : Biome::Count;
    const auto s = static_cast<std::uint64_t>(seed);
    int last_x = INT32_MAX, last_z = INT32_MAX;
    const auto visit = [&](int dx, int dz) {
        const int x = ox + dx * spacing;
        const int z = oz + dz * spacing;
        if (x < -30000000 || x > 30000000 || z < -30000000 || z > 30000000) return false;
        const int wx = (x & ~3) + 2, wz = (z & ~3) + 2;
        if (wx == last_x && wz == last_z) return false;
        last_x = wx;
        last_z = wz;
        int wire;
        if (single) {
            if (!matches_biome(s, wx, wz, target)) return false;
            wire = ids[0];
        } else {
            wire = generated_wire(s, dimension, wx, wz);
            if (static_cast<unsigned>(wire) >= accepted.size() || !accepted[wire]) return false;
        }
        result[0] = x;
        result[1] = z;
        result[2] = wire;
        return true;
    };
    if (visit(0, 0)) return true;
    const int rings = std::min(radius, 60000000) / spacing;
    for (int r = 1; r <= rings; ++r) {
        for (int i = 1 - r; i <= r; ++i) if (visit(r, i)) return true;
        for (int i = r - 1; i >= -r; --i) if (visit(i, r)) return true;
        for (int i = r - 1; i >= -r; --i) if (visit(-r, i)) return true;
        for (int i = 1 - r; i <= r; ++i) if (visit(i, -r)) return true;
    }
    return false;
}

bool locate_biome_impl(std::int64_t seed, int dim, int wire_id, int ox, int oz, int radius,
                       int* out_x, int* out_z, const mc_chunk_store* store = nullptr,
                       int y = 0, int* flags = nullptr, int* origin_wire = nullptr) {
    const bool worldgen = !store || mc_store_worldgen_enabled(store) != 0;
    const bool primary = store && dim == static_cast<int>(Dim::Overworld);
    const bool overrides = store && biomeoverrides::chunk_count(store) != 0;
    const Biome target = dim == 0 ? surface_biome_for(wire_id) : Biome::Count;
    const bool possible = worldgen && (dim == 0 ? target != Biome::Count :
        dim == static_cast<int>(Dim::End) ? dim_biome_wire(dim) == wire_id :
        std::find(nether_wire_ids().begin(), nether_wire_ids().end(), wire_id) != nether_wire_ids().end());
    if (flags) *flags = worldgen ? 1 : 0;
    if (origin_wire) *origin_wire = -1;
    if (!possible && !store && !origin_wire) return false;
    NearestSite best(ox, oz, radius);
    const auto s = static_cast<std::uint64_t>(seed);
    // Map local attrs ids to wire ids at most once per id during this query.
    std::array<int, 256> ids{};
    auto attrs_wire = [&](int x, int z) {
        const auto local = mc_attrs_biome(store, x, y, z);
        if (local < ids.size() && ids[local]) return ids[local] - 2;
        const int wire = biome_wire_id_any_key(mc_attrs_biome_name(local));
        if (local < ids.size()) ids[local] = wire + 2;
        return wire;
    };
    best.chunks([&](int cx, int cz) {
        const int source = store ? mc_store_chunk_source(store, cx, cz) : 0;
        const bool attrs = primary && source == 1 && mc_attrs_has_biomes(store, cx, cz);
        const bool generated = worldgen && source != 1;
        std::uint8_t layer[16];
        const auto mask = overrides ? biomeoverrides::read_layer(store, cx, cz, y, layer) : 0;
        if (mask && flags) *flags |= 4;
        std::uint8_t base[biomeoverrides::kCellsPerChunk];
        const int row = (y - biomeoverrides::kMinY) >> 2;
        const bool region = !attrs && source == 1 &&
            (biomeoverrides::read_base(store, cx, cz, base) & (1u << (row >> 2)));
        if ((attrs || region) && flags) *flags |= 2;
        const auto sample = [&](int x, int z) {
            const int index = (z & 12) + ((x & 15) >> 2);
            if (mask & (1 << index)) return static_cast<int>(layer[index]);
            if (attrs) return attrs_wire(x, z);
            if (region) {
                const int id = base[row * 16 + index];
                return id < biomeoverrides::kBiomeCount ? id : -1;
            }
            return generated ? generated_wire(s, dim, x, z) : -1;
        };
        if (origin_wire && cx == (ox >> 4) && cz == (oz >> 4)) {
            *origin_wire = sample((ox & ~3) + 2, (oz & ~3) + 2);
        }
        if (!attrs && !region && !mask && !(generated && possible)) return;
        if (!mask && generated && dim == 0) {
            best.biome_cells(cx, cz, [&](int x, int z) { return matches_biome(s, x, z, target); });
        } else {
            best.biome_cells(cx, cz, [&](int x, int z) { return sample(x, z) == wire_id; });
        }
    });
    return best.result(out_x, out_z);
}

bool locate_structure_impl(std::int64_t seed, int dimension, int kind, int origin_x,
                           int origin_z, int radius, int* out_x, int* out_z,
                           const StructureScope* scope) {
    const auto k = static_cast<Kind>(kind);
    if (dimension != sites::dimension(k)) return false;
    const int protocol = dimension == 0 ? env_structure_protocol() : 774;
    if (!available_in_palette(k, protocol)) return false;
    const auto s = static_cast<std::uint64_t>(seed);
    const auto& p = palette();
    if (!p.ok) return false;
    NearestSite best(origin_x, origin_z, radius);
    const auto in_scope = [&](int cx, int cz) {
        return !scope || (std::abs(cx - (origin_x >> 4)) <= scope->chunks &&
                          std::abs(cz - (origin_z >> 4)) <= scope->chunks &&
                          cx >= -1875000 && cx < 1875000 && cz >= -1875000 && cz < 1875000);
    };
    if (k <= Kind::Portal || (k >= Kind::Mineshaft && k <= Kind::Ancient)) {
        best.chunks([&](int cx, int cz) {
            if (!in_scope(cx, cz)) return;
            const SearchTerrain t{{s, cx, cz, p, protocol}};
            const auto site = k <= Kind::Portal ? sites::surface(t, k) : sites::underground(t, k);
            if (site.kind != k) return;
            if (!scope) best.consider(cx * 16 + site.clx, cz * 16 + site.clz);
            else if (scope->vacant(cx, cz)) best.consider(cx * 16, cz * 16);
        });
        return best.result(out_x, out_z);
    }

    const auto fixed = [&](sites::Fixed site, auto eligible) {
        if (!in_scope(site.cx, site.cz)) return false;
        const int offset = k == Kind::Treasure ? 9 : 0;
        const int x = site.cx * 16 + (scope ? offset : site.lx);
        const int z = site.cz * 16 + (scope ? offset : site.lz);
        if (!best.in_range(x, z) || (scope && !scope->vacant(site.cx, site.cz))) return false;
        const SearchTerrain t{{s, site.cx, site.cz, p, protocol}};
        if (!t.supports(k) || !eligible(t)) return false;
        *out_x = x;
        *out_z = z;
        return true;
    };
    switch (k) {
        case Kind::Monument:
            return fixed(sites::monument, [](const auto& t) { return sites::monument_ok(t); });
        case Kind::Ruin:
            return fixed(sites::ruin, [](const auto& t) { return sites::ruin_height(t) >= 0; });
        case Kind::Treasure:
            return fixed(sites::treasure, [](const auto& t) { return sites::treasure_ok(t); });
        case Kind::Fortress:
            return fixed(sites::fortress, [](const auto&) { return true; });
        case Kind::Bastion:
            return fixed(sites::bastion, [](const auto&) { return true; });
        case Kind::Fossil:
            return fixed(sites::fossil, [&](const auto& t) {
                const int bx = t.cx * 16, bz = t.cz * 16;
                return fossil_site([&](int x, int z) { return nether_ground(s, bx + x, bz + z); },
                                   [&](int x, int z) {
                                       return nether_biome_at(s, bx + x * 4 + 2, bz + z * 4 + 2);
                                   });
            });
        case Kind::EndCity:
            return fixed(sites::end_city, [&](const auto& t) {
                return end_outer_island(s, t.cx, t.cz).city;
            });
        default: return false;
    }
}

} // namespace mc::worldgen

// ============================================================================
//  C ABI
// ============================================================================
extern "C" {

int mc_worldgen_env_enabled(void) {
    return mc::worldgen::env_enabled() ? 1 : 0;
}

std::int64_t mc_worldgen_default_seed(void) {
    return mc::worldgen::kDefaultSeed;
}

int mc_worldgen_height(std::int64_t seed, int x, int z) {
    return mc::worldgen::height_at(seed, x, z);
}

int mc_worldgen_river_at(std::int64_t seed, int x, int z) {
    return mc::worldgen::river_at(static_cast<std::uint64_t>(seed), x, z) ? 1 : 0;
}

int mc_worldgen_lake_at(std::int64_t seed, int x, int z) {
    return mc::worldgen::lake_at(static_cast<std::uint64_t>(seed), x, z) ? 1 : 0;
}

int mc_worldgen_biome(std::int64_t seed, int x, int z) {
    return mc::worldgen::biome_wire_id(mc::worldgen::biome_at(seed, x, z));
}

int mc_worldgen_biome_by_key(const char* key) {
    return mc::worldgen::biome_wire_id_for_key(key);
}

int mc_worldgen_biome_wire_id(const char* key) {
    return mc::worldgen::biome_wire_id_any_key(key);
}

int mc_worldgen_chunk_biomes(std::int64_t seed, int cx, int cz, std::uint8_t* out_24x64) {
    if (out_24x64 == nullptr) return -1;
    mc::worldgen::chunk_biome_cells(seed, cx, cz, out_24x64);
    return 0;
}

int mc_worldgen_chunk_biomes_dim(std::int64_t seed, int dimension, int cx, int cz,
                                 std::uint8_t* out_24x64) {
    if (out_24x64 == nullptr) return -1;
    mc::worldgen::chunk_biome_cells_dim(seed, dimension, cx, cz, out_24x64);
    return 0;
}

int mc_worldgen_locate_biome(std::int64_t seed, int dimension, int wire_id,
                             int origin_x, int origin_z, int radius,
                             int* out_x, int* out_z) {
    if (out_x == nullptr || out_z == nullptr) return -1;
    if (dimension < 0 || dimension > 2) return -1;
    if (wire_id < 0 || wire_id > 64) return -1;
    if (radius < 1 || radius > 8192) return -1;
    if (origin_x < -30000000 || origin_x > 30000000 || origin_z < -30000000 ||
        origin_z > 30000000) {
        return -1;
    }
    return mc::worldgen::locate_biome_impl(seed, dimension, wire_id, origin_x, origin_z,
                                           radius, out_x, out_z)
               ? 0
               : 1;
}

int mc_worldgen_biome_at_store(const mc_chunk_store* store, int x, int y, int z) {
    if (!store) return -1;
    const int dim = mc_store_dimension(store);
    if (y < (dim ? 0 : -64) || y > (dim ? 255 : 319)) return -1;
    const int cx = x >> 4, cz = z >> 4;
    const int source = mc_store_chunk_source(store, cx, cz);
    if (!source) return -1;
    const int index = (z & 12) + ((x & 15) >> 2);
    std::uint8_t layer[16];
    if (mc::biomeoverrides::read_layer(store, cx, cz, y, layer) & (1u << index)) {
        return layer[index];
    }
    if (source == 2) {
        return mc::worldgen::generated_wire(static_cast<std::uint64_t>(mc_store_worldgen_seed(store)),
                                             dim, (x & ~3) + 2, (z & ~3) + 2);
    }
    if (!dim && mc_attrs_has_biomes(store, cx, cz)) {
        const auto id = mc_attrs_biome(store, x, y, z);
        return id ? mc_worldgen_biome_wire_id(mc_attrs_biome_name(id)) : -1;
    }
    std::uint8_t base[mc::biomeoverrides::kCellsPerChunk];
    const int row = (y - mc::biomeoverrides::kMinY) >> 2;
    const auto mask = mc::biomeoverrides::read_base(store, cx, cz, base);
    if (!(mask & (1u << (row >> 2)))) return -1;
    const int id = base[row * 16 + index];
    return id < mc::biomeoverrides::kBiomeCount ? id : -1;
}

int mc_worldgen_locate_biome_store(const mc_chunk_store* store, int wire_id,
                                   int x, int y, int z, int radius, int* out) {
    if (!store || !out || wire_id < 0 || wire_id > 64 || y < -64 || y > 319
            || x < -30000000 || x > 30000000 || z < -30000000 || z > 30000000
            || radius < 1 || radius > 8192) return -1;
    out[0] = out[1] = 0;
    return mc::worldgen::locate_biome_impl(mc_store_worldgen_seed(store),
        mc_store_dimension(store), wire_id, x, z, radius, out, out + 1, store, y,
        out + 2, out + 3) ? 0 : 1;
}

const char* mc_worldgen_biome_key(int wire_id) {
    const auto* reg = mc::worldgen::biome_registry();
    return reg && wire_id >= 0 && static_cast<std::size_t>(wire_id) < reg->entry_count
        ? reg->entries[wire_id] : nullptr;
}

int mc_worldgen_locate_structure_dim(int kind) {
    return mc::worldgen::sites::dimension(static_cast<mc::worldgen::sites::Kind>(kind));
}

int mc_worldgen_locate_structure(std::int64_t seed, int dimension, int kind,
                                 int origin_x, int origin_z, int radius,
                                 int* out_x, int* out_z) {
    if (out_x == nullptr || out_z == nullptr) return -1;
    if (dimension < 0 || dimension > 2) return -1;
    if (mc_worldgen_locate_structure_dim(kind) < 0) return -1;
    if (radius < 1 || radius > 8192) return -1;
    if (origin_x < -30000000 || origin_x > 30000000 || origin_z < -30000000 ||
        origin_z > 30000000) {
        return -1;
    }
    return mc::worldgen::locate_structure_impl(seed, dimension, kind, origin_x, origin_z,
                                               radius, out_x, out_z)
               ? 0
               : 1;
}

} // extern "C"
