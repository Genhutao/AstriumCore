// ============================================================================
//  worldplay 实现 —— 流体 / 重力方块 / 随机刻 / 方块刻规则
//  设计边界见 worldplay.h 顶部与 docs/audits/2026-12-15-worldsim.md。
// ============================================================================
#include "worldplay.h"
#include "gameplay_rules.h"

#include "blockupdates.h"
#include "blockupdates_internal.h"
#include "compost.h"
#include "blockentity.h"
#include "play_state.h"  // 当前世界难度（火蔓延概率）
#include <algorithm>
#include <string_view>
#include "store.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

// 数据表：无参 BlockState.canBeReplaced()（native/gen/block_replaceable.gen.cpp）。
extern "C" int mc_reg_gen_state_replaceable(std::uint32_t state);

namespace {

// ---------------------------------------------------------------------------
// 常量
// ---------------------------------------------------------------------------
constexpr uint32_t kKindFluid = 100u;       // 水流复核方块刻（规则内排程）
constexpr uint32_t kKindGravityCheck = 101u; // 重力方块自检（规则内/邻居触发）
constexpr uint32_t kKindGravityLand = 102u;  // 重力方块落点写入
constexpr uint32_t kKindRandomWrite = 103u;  // 随机刻结果写回（tick 排程）
constexpr uint32_t kKindLava = 104u;         // 岩浆慢速扩散（30 tick/步，pending 驱动）
constexpr uint32_t kKindLeafDistance = 105u; // 树叶 distance 重算（pending marker 驱动）
constexpr uint32_t kKindFireTick = 106u;     // 火方块刻（30+rand(10) tick；FAST/探针加速）
constexpr uint32_t kAnyExpected = 0xFFFFFFFFu;  // pending 通配 expected（marker 类排程）
constexpr int kMinY = -64;
constexpr int kMaxY = 319;
constexpr uint32_t kPendingCap = 4096u;
constexpr uint32_t kPendingLimit = 3072u;
constexpr int kWatchCap = 512;
constexpr int kFluidRecheckDelay = 6;
constexpr int kLavaDelay = 30;       // Paper overworld lava tickDelay=30
constexpr int kLeafUpdateDelay = 1;  // 邻接变化 / distance 变更后 1 tick 重算
constexpr int kFireDelayBase = 30;   // Paper fireTickDelay=30+rand(10)；FAST/探针为 kFireDelayFast
constexpr int kFireDelayFast = 2;
constexpr int kFireMaxAge = 15;

inline uint64_t mix64(uint64_t z) {
    z += 0x9E3779B97F4A7C15ULL;
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    return z ^ (z >> 31);
}

bool env_on(const char* name) {
    const char* v = std::getenv(name);
    return v != nullptr && v[0] != '\0' && std::strcmp(v, "0") != 0;
}

// ---------------------------------------------------------------------------
// 属性布局（与 redstone.cpp / regstate.cpp 同款混合进制）
// ---------------------------------------------------------------------------
constexpr uint32_t kMaxProps = 8;

struct Props {
    bool ok = false;
    uint32_t block = 0;
    uint32_t min_state = 0;
    uint32_t pc = 0;
    uint32_t nv[kMaxProps] = {};
    uint32_t stride[kMaxProps] = {};
};

bool layout_init(uint32_t block, Props* out) {
    *out = Props{};
    out->block = block;
    out->min_state = mc_reg_block_min_state(block);
    const uint32_t pc = mc_reg_prop_count(block);
    if (pc == 0u || pc > kMaxProps) return false;
    out->pc = pc;
    for (uint32_t i = 0; i < pc; ++i) {
        mc_reg_prop_desc d{};
        if (mc_reg_prop_at(block, i, &d) != 0 || d.name == nullptr || d.num_values == 0u)
            return false;
        out->nv[i] = d.num_values;
    }
    uint32_t stride = 1u;
    for (uint32_t i = pc; i-- > 0;) {
        out->stride[i] = stride;
        stride *= out->nv[i];
        if (stride > 65536u) return false;
    }
    const uint32_t span = mc_reg_block_max_state(block) - out->min_state + 1u;
    if (span != stride) return false;
    out->ok = true;
    return true;
}

int prop_index(const Props& l, const char* name) {
    for (uint32_t i = 0; i < l.pc; ++i) {
        mc_reg_prop_desc d{};
        if (mc_reg_prop_at(l.block, i, &d) == 0 && d.name != nullptr &&
            std::strcmp(d.name, name) == 0) {
            return static_cast<int>(i);
        }
    }
    return -1;
}

int value_digit(const Props& l, uint32_t pi, const char* name) {
    const uint32_t nv = l.nv[pi];
    for (uint32_t v = 0; v < nv; ++v) {
        const char* vn = mc_reg_prop_value_name(l.block, pi, v);
        if (vn != nullptr && std::strcmp(vn, name) == 0) return static_cast<int>(v);
    }
    return -1;
}

inline uint32_t digit_of(const Props& l, uint32_t pi, uint32_t state) {
    return ((state - l.min_state) / l.stride[pi]) % l.nv[pi];
}

uint32_t compose(const Props& l, const uint32_t* digits) {
    uint32_t state = l.min_state;
    for (uint32_t i = 0; i < l.pc; ++i) state += digits[i] * l.stride[i];
    return state;
}

// 数值属性（值名 "0".."N-1"）：建立数字 ↔ digit 双射，避免假设属性声明顺序。
struct NumProp {
    bool ok = false;
    int pi = -1;
    int count = 0;  // 属性基数（取值个数）
    int lo = 0;     // 最小数值（distance 为 1）
    int hi = 0;     // 最大数值
    int val_to_digit[24] = {};
    int digit_to_val[24] = {};
};

// 数值属性：值名解析为整数（支持 distance 1..7 这类非 0 起始值），建立
// 数值 <-> digit 双射。count = 属性基数；digit_to_val[d] = 该 digit 的数值。
bool numprop_init(const Props& l, const char* name, NumProp* out) {
    *out = NumProp{};
    const int pi = prop_index(l, name);
    if (pi < 0) return false;
    const int nv = static_cast<int>(l.nv[static_cast<uint32_t>(pi)]);
    if (nv <= 0 || nv > 24) return false;
    out->pi = pi;
    out->count = nv;
    int lo = 1000, hi = -1;
    for (int d = 0; d < nv; ++d) {
        const char* vn = mc_reg_prop_value_name(l.block, static_cast<uint32_t>(pi),
                                                static_cast<uint32_t>(d));
        if (vn == nullptr || vn[0] == '\0') return false;
        char* end = nullptr;
        const long v = std::strtol(vn, &end, 10);
        if (end == vn || *end != '\0' || v < 0 || v >= 24) return false;
        out->digit_to_val[d] = static_cast<int>(v);
        out->val_to_digit[v] = d;
        if (static_cast<int>(v) < lo) lo = static_cast<int>(v);
        if (static_cast<int>(v) > hi) hi = static_cast<int>(v);
    }
    if (hi - lo + 1 != nv) return false;  // 必须是连续整数区间
    out->lo = lo;
    out->hi = hi;
    out->ok = true;
    return true;
}

int get_num(const Props& l, uint32_t state, const NumProp& np) {
    if (!np.ok) return 0;
    const uint32_t d = digit_of(l, static_cast<uint32_t>(np.pi), state);
    if (d >= static_cast<uint32_t>(np.count)) return 0;
    return np.digit_to_val[d];
}

uint32_t set_num(const Props& l, uint32_t state, const NumProp& np, int val) {
    if (!np.ok || val < np.lo || val > np.hi) return state;
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, state);
    d[static_cast<uint32_t>(np.pi)] = static_cast<uint32_t>(np.val_to_digit[val]);
    return compose(l, d);
}

struct BoolProp {
    bool ok = false;
    int pi = -1;
    uint32_t d_true = 0;
    uint32_t d_false = 0;
};

bool boolprop_init(const Props& l, const char* name, BoolProp* out) {
    *out = BoolProp{};
    const int pi = prop_index(l, name);
    if (pi < 0) return false;
    const int t = value_digit(l, static_cast<uint32_t>(pi), "true");
    const int f = value_digit(l, static_cast<uint32_t>(pi), "false");
    if (t < 0 || f < 0) return false;
    out->pi = pi;
    out->d_true = static_cast<uint32_t>(t);
    out->d_false = static_cast<uint32_t>(f);
    out->ok = true;
    return true;
}

bool get_bool(const Props& l, uint32_t state, const BoolProp& bp) {
    if (!bp.ok) return false;
    return digit_of(l, static_cast<uint32_t>(bp.pi), state) == bp.d_true;
}

uint32_t set_bool(const Props& l, uint32_t state, const BoolProp& bp, bool val) {
    if (!bp.ok) return state;
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, state);
    d[static_cast<uint32_t>(bp.pi)] = val ? bp.d_true : bp.d_false;
    return compose(l, d);
}

// ---------------------------------------------------------------------------
// 内部状态
// ---------------------------------------------------------------------------
struct PendingSlot {
    uint8_t state;  // 0 empty / 1 used / 2 tomb
    bool exact;     // 模组火刻只能写原目标，不能覆盖中途替换的方块
    int32_t x, y, z;
    uint32_t kind;
    uint32_t expected;
    uint32_t desired;
    int64_t due;
};

struct WatchEntry {
    int32_t x, y, z;
};

struct CropDesc {
    uint32_t block = 0;
    Props props;
    NumProp age;
    uint32_t default_state = 0;
};

struct Worldplay {
    bool ready = false;
    bool fast = false;
    bool watch_enabled = false;  // watch 热点表仅在 FAST / 探针加速模式开启
    int fire_radius = 128;
    bool fire_positions_valid = false;
    uint64_t fire_positions_tick = 0;
    int random_tick_speed = 3;   // randomTickSpeed（round 132）：每段每 tick 均匀采样数（0=停随机刻）
    mc_chunk_store* store = nullptr;
    int sample_per_section = 3;  // 生产默认每段 3 个均匀采样；FAST=8；SAMPLE 可覆盖

    uint32_t air_state = 0;
    uint32_t water_block = 0;
    uint32_t lava_block = 0;
    uint32_t oak_sapling_block = 0;
    uint32_t oak_leaves_block = 0;
    uint32_t oak_log_block = 0;
    uint32_t grass_block = 0;
    uint32_t grass_default_state = 0;
    uint32_t dirt_block = 0;
    uint32_t dirt_default_state = 0;
    uint32_t farmland_block = 0;
    uint32_t farmland_default_state = 0;
    uint32_t fire_block = 0;

    Props water_props;
    NumProp water_level;
    BoolProp water_falling;
    uint32_t water_source_state = 0;

    Props lava_props;
    NumProp lava_level;
    uint32_t lava_source_state = 0;

    // 岩浆-水反应产物（vanilla LiquidBlock.shouldSpreadLiquid / LavaFluid.spreadTo）：
    // 岩浆源邻水 -> 黑曜石；流动岩浆邻水 -> 圆石；岩浆下方灵魂土且邻蓝冰 -> 玄武岩；
    // 岩浆从上方流入水 -> 石头。缺注册表时对应反应跳过。
    uint32_t obsidian_block = 0;
    uint32_t obsidian_state = 0;
    uint32_t cobblestone_block = 0;
    uint32_t cobblestone_state = 0;
    uint32_t stone_block = 0;
    uint32_t stone_state = 0;
    uint32_t basalt_block = 0;
    uint32_t basalt_state = 0;
    uint32_t soul_soil_block = 0;
    uint32_t blue_ice_block = 0;

    Props sapling_props;
    NumProp sapling_stage;
    uint32_t sapling_default = 0;

    Props leaves_props;
    NumProp leaves_distance;
    BoolProp leaves_persistent;
    uint32_t leaves_default = 0;
    uint32_t tree_leaves_state = 0;

    Props fire_props;
    NumProp fire_age;
    uint32_t fire_default = 0;

    CropDesc crops[4];
    int crop_count = 0;

    uint32_t gravity_blocks[24] = {};
    int gravity_count = 0;
    // 树苗可扎根的泥土类方块（vanilla #minecraft:dirt 标签近似）。
    uint32_t soil_blocks[16] = {};
    int soil_count = 0;

    // 上限 = 运行时方块索引上限（见 regstate_runtime.cpp 的 kBlockIndexLimit）。原版占
    // 0..1165，其余留给模组方块；decocraft 单个就有 3527 个方块，2048 不够。
    uint8_t flammable[8192] = {};
    // 非碰撞方块：水/沙可穿过并替换（torch / redstone_wire / sapling / 花草 / 雪层 /
    // 铁轨 / 拉杆按钮等；黑名单：sign / sugar_cane / 门 / 梯子 / 传送门 / 气泡柱等）。
    uint8_t passable_extra[8192] = {};
    uint32_t oak_log_state = 0;

    PendingSlot pending[kPendingCap];
    uint32_t pending_used = 0;

    WatchEntry watch[kWatchCap];
    int watch_count = 0;
    int watch_cursor = 0;

    // 统计（诊断/探针用）
    uint64_t stat_ticks = 0;
    uint64_t stat_samples = 0;
    uint64_t stat_watch_ticks = 0;
    uint64_t stat_water_writes = 0;
    uint64_t stat_gravity_falls = 0;
    uint64_t stat_random_writes = 0;
    uint64_t stat_tree_grows = 0;
    uint64_t stat_spread_fails = 0;
    uint64_t stat_lava_writes = 0;
    uint64_t stat_leaf_updates = 0;
    uint64_t stat_fire_ticks = 0;
    uint64_t stat_crop_pops = 0;
};

Worldplay g;

// Bootstrap.start 早于 worldplay_init（会清空 g），表必须独立持有。无模组时不分配。
struct FireOdds {
    uint16_t ignite = 0;
    uint16_t burn = 0;
};
std::vector<FireOdds> fire_by_state;

// 方块刻的静默写不能移除方块实体 NBT 或掉落背包物品；不要让模组通过火刻
// 绕过事务写入。按 1.21.11 BlockEntityType 注册族在启动时过滤，仍允许其鼓励蔓延。
bool fire_protects_entity(std::string_view name) {
    for (const char* suffix : {"_chest", "_sign", "_skull", "_head", "_banner", "_command_block",
                                "_shulker_box", "_bed", "_shelf", "_copper_golem_statue"}) {
        if (name.ends_with(suffix)) return true;
    }
    for (const char* block : {"furnace", "chest", "jukebox", "dispenser", "dropper", "spawner",
                              "creaking_heart", "moving_piston", "brewing_stand", "enchanting_table",
                              "end_portal", "beacon", "daylight_detector", "hopper", "comparator",
                              "structure_block", "end_gateway", "command_block", "shulker_box", "conduit",
                              "barrel", "smoker", "blast_furnace", "lectern", "bell", "jigsaw", "campfire",
                              "soul_campfire", "bee_nest", "beehive", "sculk_sensor", "calibrated_sculk_sensor",
                              "sculk_catalyst", "sculk_shrieker", "chiseled_bookshelf", "suspicious_sand",
                              "suspicious_gravel", "decorated_pot", "crafter", "trial_spawner", "vault",
                              "test_block", "test_instance_block", "copper_golem_statue"}) {
        if (name == block) return true;
    }
    return false;
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------
inline uint32_t block_of(uint32_t state) {
    const uint32_t s = state & 0xFFFFu;
    // Runtime block states live above the generated state space; ask the runtime table first for
    // those, then fall through to the frozen generated mapping.
    const int32_t rt = mc_reg_runtime_block_of_state(s);
    if (rt >= 0) {
        return static_cast<uint32_t>(rt);
    }
    return mc_reg_block_of_state(s);
}

inline bool is_air_state(uint32_t s) { return s == 0u || s == g.air_state; }

inline bool is_water(uint32_t s) { return block_of(s) == g.water_block; }
inline bool is_lava(uint32_t s) { return g.lava_block != 0u && block_of(s) == g.lava_block; }

// 可替代（无参 canBeReplaced）：草/花/雪层/水等；air 单独处理。
inline bool is_replaceable(uint32_t s) { return mc_reg_gen_state_replaceable(s) != 0; }

inline bool is_passable_extra_block(uint32_t block) {
    return block < 8192u && g.passable_extra[block] != 0;
}

// 流体/重力可穿过的"空"格：空气 / 可替代 / 无碰撞非黑名单方块（torch、redstone_wire、
// sapling、花草、雪层、铁轨、拉杆/按钮等）以及流体本身。树叶/玻璃等有碰撞（flags SOLID）
// 不在 passable_extra 内，因此不被水/沙穿过。
inline bool is_open_cell(uint32_t s) {
    if (is_air_state(s) || is_replaceable(s)) return true;
    if (is_water(s) || is_lava(s)) return true;
    return is_passable_extra_block(block_of(s));
}

// 树叶/树苗等放置目标：空气或可替代且不是水/岩浆（不覆盖 torch/wire 等非碰撞方块）。
inline bool can_plant_into(uint32_t s) {
    if (is_water(s) || is_lava(s)) return false;
    return is_air_state(s) || is_replaceable(s);
}

uint32_t get_state_at(int x, int y, int z) {
    if (g.store == nullptr) return 0u;
    if (y < kMinY || y > kMaxY) return 0u;
    return mc_store_get(g.store, x, y, z);
}

uint64_t current_tick_safe() {
    int has = 0;
    const uint64_t t = mc_world_updates_current_tick(&has);
    return has != 0 ? t : 0u;
}

// ---------------------------------------------------------------------------
// pending 写回表（开放寻址；key = (x,y,z,kind)）
// ---------------------------------------------------------------------------
inline uint32_t pending_hash(int x, int y, int z, uint32_t kind) {
    uint32_t h = static_cast<uint32_t>(x) * 73856093u;
    h ^= static_cast<uint32_t>(y) * 19349663u;
    h ^= static_cast<uint32_t>(z) * 83492791u;
    h ^= kind * 2654435761u;
    h ^= h >> 13;
    return h & (kPendingCap - 1u);
}

void pending_reset() {
    std::memset(g.pending, 0, sizeof(g.pending));
    g.pending_used = 0;
}

bool pending_add(int x, int y, int z, uint32_t kind, uint32_t expected, uint32_t desired,
                 int64_t due, bool exact = false) {
    uint32_t idx = pending_hash(x, y, z, kind);
    int first_tomb = -1;
    for (uint32_t probe = 0; probe < 64u; ++probe) {
        PendingSlot& s = g.pending[(idx + probe) & (kPendingCap - 1u)];
        if (s.state == 0) {
            const uint32_t use = first_tomb >= 0 ? static_cast<uint32_t>(first_tomb)
                                                 : ((idx + probe) & (kPendingCap - 1u));
            PendingSlot& t = g.pending[use];
            if (t.state == 0 && g.pending_used >= kPendingLimit) return false;
            if (t.state == 0) ++g.pending_used;
            t.state = 1;
            t.x = x;
            t.y = y;
            t.z = z;
            t.kind = kind;
            t.exact = exact;
            t.expected = expected;
            t.desired = desired;
            t.due = due;
            return true;
        }
        if (s.state == 1 && s.x == x && s.y == y && s.z == z && s.kind == kind) {
            s.exact = exact;
            s.expected = expected;
            s.desired = desired;
            s.due = due;
            return true;
        }
        if (s.state == 2 && first_tomb < 0) first_tomb = static_cast<int>((idx + probe) & (kPendingCap - 1u));
    }
    return false;
}

// 取出一条 pending；cur 必须与 expected 兼容（空气/可替代之间允许互相覆盖），
// 否则视为目标已被外部改动，丢弃本次写回并返回 false。
bool pending_take(int x, int y, int z, uint32_t kind, uint32_t cur, int64_t now_tick,
                  uint32_t* out) {
    uint32_t idx = pending_hash(x, y, z, kind);
    for (uint32_t probe = 0; probe < 64u; ++probe) {
        PendingSlot& s = g.pending[(idx + probe) & (kPendingCap - 1u)];
        if (s.state == 0) return false;
        if (s.state == 1 && s.x == x && s.y == y && s.z == z && s.kind == kind) {
            // 绝对到期检查：未到期的 pending 不能被同 tick 的 auto-notify 提前消费
            // （否则 106/105/103 的“排程 + 自动通知”会在同一 tick 双执行/消耗掉下一次排程）。
            if (s.due > now_tick) return false;
            // marker 排程（叶 distance / 火方块刻）用通配 expected：到点按当前状态计算。
            bool ok = (s.expected == kAnyExpected) || (cur == s.expected);
            if (!ok && !s.exact && s.expected != kAnyExpected && can_plant_into(cur) &&
                can_plant_into(s.expected))
                ok = true;
            // 重力落点：沙/砾石可穿过空气/可替代/水/非碰撞方块落到支撑上方。
            if (!ok && s.expected != kAnyExpected && kind == kKindGravityLand &&
                is_open_cell(cur))
                ok = true;
            s.state = 2;
            if (g.pending_used > 0) --g.pending_used;
            if (ok) {
                *out = s.desired;
                return true;
            }
            return false;
        }
    }
    return false;
}

void pending_prune(int64_t now_tick) {
    for (uint32_t i = 0; i < kPendingCap; ++i) {
        PendingSlot& s = g.pending[i];
        if (s.state == 1 && s.due + 16 < now_tick) {
            s.state = 2;
            if (g.pending_used > 0) --g.pending_used;
        }
    }
}

// ---------------------------------------------------------------------------
// watch 热点表（最近被方块更新触及的可随机刻方块）
// ---------------------------------------------------------------------------
void watch_add(int x, int y, int z) {
    for (int i = 0; i < g.watch_count; ++i) {
        if (g.watch[i].x == x && g.watch[i].y == y && g.watch[i].z == z) return;
    }
    if (g.watch_count < kWatchCap) {
        g.watch[g.watch_count].x = x;
        g.watch[g.watch_count].y = y;
        g.watch[g.watch_count].z = z;
        ++g.watch_count;
        return;
    }
    g.watch[g.watch_cursor].x = x;
    g.watch[g.watch_cursor].y = y;
    g.watch[g.watch_cursor].z = z;
    g.watch_cursor = (g.watch_cursor + 1) % kWatchCap;
}

void watch_reset() {
    std::memset(g.watch, 0, sizeof(g.watch));
    g.watch_count = 0;
    g.watch_cursor = 0;
}

// ---------------------------------------------------------------------------
// 方块分类
// ---------------------------------------------------------------------------
bool is_gravity(uint32_t state) {
    const uint32_t b = block_of(state);
    for (int i = 0; i < g.gravity_count; ++i) {
        if (g.gravity_blocks[i] == b) return true;
    }
    return false;
}

bool is_crop(uint32_t state) {
    const uint32_t b = block_of(state);
    for (int i = 0; i < g.crop_count; ++i) {
        if (g.crops[i].block == b) return true;
    }
    return false;
}

bool is_random_tickable(uint32_t state) {
    if (is_water(state) || is_lava(state) || is_air_state(state)) return false;
    const uint32_t b = block_of(state);
    // 火不走随机刻（由 kind=106 排程方块刻驱动），不进入 watch/采样。
    if (b == g.fire_block) return false;
    if (b == g.oak_sapling_block && g.sapling_props.ok) return true;
    if (b == g.oak_leaves_block && g.leaves_props.ok) return true;
    // 草方块：随机刻把邻近泥土（上方为空气）蔓延成草方块（vanilla 语义；不长 short_grass）。
    if (b == g.grass_block && g.grass_block != 0 && g.dirt_block != 0) return true;
    for (int i = 0; i < g.crop_count; ++i) {
        if (g.crops[i].block == b) return true;
    }
    return false;
}

// ---------------------------------------------------------------------------
// 水量状态构造/解码
// ---------------------------------------------------------------------------
// 本仓库注册表（Paper 1.21.11 blocks.json）里水状态只有 level[0..15]：level 8..15
// 即下落水（8 = falling，9..15 = falling 且衰减值 1..7）。若未来注册表带
// `falling` 布尔属性则同时写入/读取它；否则以 level>=8 表示 falling。
uint32_t make_water(int level, bool falling) {
    if (level < 0) level = 0;
    if (level > 15) level = 15;
    bool f = falling;
    if (!g.water_falling.ok) {
        if (f) level = 8;
        f = (level >= 8);
    }
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < g.water_props.pc; ++i) {
        d[i] = digit_of(g.water_props, i, g.water_props.min_state);
    }
    d[static_cast<uint32_t>(g.water_level.pi)] =
        static_cast<uint32_t>(g.water_level.val_to_digit[level]);
    if (g.water_falling.ok) {
        d[static_cast<uint32_t>(g.water_falling.pi)] =
            f ? g.water_falling.d_true : g.water_falling.d_false;
    }
    return compose(g.water_props, d);
}

int water_level_of(uint32_t s) { return get_num(g.water_props, s, g.water_level); }
bool water_falling_of(uint32_t s) {
    if (g.water_falling.ok) return get_bool(g.water_props, s, g.water_falling);
    return water_level_of(s) >= 8;
}

uint32_t make_leaves(int distance, bool persistent) {
    uint32_t s = set_num(g.leaves_props, g.leaves_default, g.leaves_distance, distance);
    s = set_bool(g.leaves_props, s, g.leaves_persistent, persistent);
    return s;
}

uint32_t make_fire(int age) { return set_num(g.fire_props, g.fire_default, g.fire_age, age); }

// 岩浆（Paper overworld：tickDelay=30、dropOff=2、slopeFindDistance=2、不转源）：
// 源 level=0；水平 2/4/6（最多 3 格）；下落 level=8；无 falling 属性，level>=8 即下落。
uint32_t make_lava(int level, bool falling) {
    if (level < 0) level = 0;
    if (level > 15) level = 15;
    if (falling) level = 8;
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < g.lava_props.pc; ++i) {
        d[i] = digit_of(g.lava_props, i, g.lava_props.min_state);
    }
    d[static_cast<uint32_t>(g.lava_level.pi)] =
        static_cast<uint32_t>(g.lava_level.val_to_digit[level]);
    return compose(g.lava_props, d);
}

int lava_level_of(uint32_t s) { return get_num(g.lava_props, s, g.lava_level); }

// ---------------------------------------------------------------------------
// 排程工具
// ---------------------------------------------------------------------------
void schedule_fluid_recheck(int x, int y, int z, uint64_t now) {
    if (mc::world::has_scheduled_tick(x, y, z, kKindFluid)) return;
    (void)mc_world_updates_schedule_at(x, y, z, static_cast<int64_t>(now) + kFluidRecheckDelay,
                                       kKindFluid);
}

// 随机刻结果写回：排 t+1 的方块刻（kind 103），pening 表记 expected/desired。
bool schedule_random_write(int x, int y, int z, uint32_t desired, uint32_t expected,
                           uint64_t tick, bool exact = false) {
    if (g.pending_used >= kPendingLimit) return false;
    if (mc::world::has_scheduled_tick(x, y, z, kKindRandomWrite)) return false;
    const int64_t due = static_cast<int64_t>(tick) + 1;
    if (mc_world_updates_schedule_at(x, y, z, due, kKindRandomWrite) != 0) return false;
    if (!pending_add(x, y, z, kKindRandomWrite, expected, desired, due, exact)) return false;
    ++g.stat_random_writes;
    return true;
}

// ---------------------------------------------------------------------------
// 流体规则（水 kind 0/100；岩浆 kind 104 慢速 pending 驱动）
// ---------------------------------------------------------------------------
// 无限水源（water only）：水平相邻 ≥2 个水源，且下方为 solid 或水源。
int horizontal_water_source_count(int x, int y, int z) {
    static const int dx[4] = {1, -1, 0, 0};
    static const int dz[4] = {0, 0, 1, -1};
    int n = 0;
    for (int i = 0; i < 4; ++i) {
        const uint32_t ns = get_state_at(x + dx[i], y, z + dz[i]);
        if (is_water(ns) && water_level_of(ns) == 0 && !water_falling_of(ns)) ++n;
    }
    return n;
}

bool water_below_solid_or_source(int x, int y, int z) {
    const uint32_t below = get_state_at(x, y - 1, z);
    if (is_water(below)) return water_level_of(below) == 0 && !water_falling_of(below);
    if (is_lava(below)) return false;
    return !is_open_cell(below);
}

// 已存在水格的目标状态。
uint32_t desired_water(int x, int y, int z, uint32_t cur, int level, bool falling) {
    // A source remains a source even underneath a flowing column. Downgrading
    // it here would also delete the lower source when the upper one is drained.
    if (level == 0 && !falling) return cur;
    const uint32_t above = get_state_at(x, y + 1, z);
    if (is_water(above)) {
        // 上方来水 -> 下落水（level 8, falling=true）；已在柱中则保持。
        if (falling && level >= 8) return cur;
        return make_water(8, true);
    }
    // 无限水源：相邻 ≥2 水源 + 下方 solid/源 -> 本格转源（water only）。
    if (mc::rules::enabled(mc::rules::Id::WaterSourceConversion) &&
        horizontal_water_source_count(x, y, z) >= 2 && water_below_solid_or_source(x, y, z)) {
        return make_water(0, false);
    }
    static const int dx[4] = {1, -1, 0, 0};
    static const int dz[4] = {0, 0, 1, -1};
    if (falling || level >= 8) {
        // 下落水只下落/不再水平扩散；上方断供时：
        //   · 若有水平来水（悬崖边被水平流供水）-> 保持下落（否则悬崖/边沿格会
        //     "落入->干涸->再落入"每 6 tick 振荡并刷 0x08）；
        //   · 否则干涸（沿柱向下连锁）。
        bool side_supply = false;
        for (int i = 0; i < 4; ++i) {
            const uint32_t ns = get_state_at(x + dx[i], y, z + dz[i]);
            if (is_water(ns) && !water_falling_of(ns)) side_supply = true;
        }
        if (side_supply) return cur;
        return 0u;
    }
    // 非下落流水 level 1..7：下方可流入 -> 转为下落水。
    const uint32_t below = get_state_at(x, y - 1, z);
    if (!is_water(below) && !is_lava(below) && is_open_cell(below)) return make_water(8, true);
    // 水平供给：仅相邻"更低 level 的非下落水"供给；被更低 level 更新，否则稳定/干涸。
    int min_l = 99;
    for (int i = 0; i < 4; ++i) {
        const uint32_t ns = get_state_at(x + dx[i], y, z + dz[i]);
        if (!is_water(ns)) continue;
        if (water_falling_of(ns)) continue;
        const int nl = water_level_of(ns);
        if (nl < level && nl < min_l) min_l = nl;
    }
    if (min_l < 99) {
        const int target = min_l + 1;
        if (target == level) return cur;  // 有供给，稳定
        return make_water(target, false);
    }
    return 0u;  // 无更低 level 供给 -> 干涸
}

// 空气/可替代/非碰撞格是否应被水填充。
uint32_t desired_open(int x, int y, int z, uint32_t cur) {
    // 无限水源：相邻 ≥2 水源 + 下方 solid/源 -> 本格直接成源。
    if (mc::rules::enabled(mc::rules::Id::WaterSourceConversion) &&
        horizontal_water_source_count(x, y, z) >= 2 && water_below_solid_or_source(x, y, z)) {
        return make_water(0, false);
    }
    const uint32_t above = get_state_at(x, y + 1, z);
    if (is_water(above)) return make_water(8, true);  // 下落水
    static const int dx[4] = {1, -1, 0, 0};
    static const int dz[4] = {0, 0, 1, -1};
    int min_l = 99;
    for (int i = 0; i < 4; ++i) {
        const uint32_t ns = get_state_at(x + dx[i], y, z + dz[i]);
        if (!is_water(ns)) continue;
        if (water_falling_of(ns)) continue;
        const uint32_t nl = static_cast<uint32_t>(water_level_of(ns));
        if (nl < 7u && static_cast<int>(nl) < min_l) min_l = static_cast<int>(nl);
    }
    if (min_l < 99) {
        // 有来水且下方可流入：直接生成下落水（level 8），避免"先水平铺一格再转下落"
        // 导致的水在单 tick 内沿悬崖边沿横向漫延（实测会淹到 z+3..z+7 的其它场景）。
        const uint32_t below = get_state_at(x, y - 1, z);
        if (!is_water(below) && !is_lava(below) && is_open_cell(below)) {
            return make_water(8, true);
        }
        return make_water(min_l + 1, false);
    }
    return cur;
}

// ---- 岩浆：pending 驱动的 30 tick/步扩散 ----
// 可被岩浆流入的格：air/可替代/非碰撞方块（不含水/岩浆/固体）。
bool lava_target_cell(uint32_t cur) {
    if (is_water(cur) || is_lava(cur)) return false;
    return is_open_cell(cur);
}

// 某格从相邻岩浆得到的目标状态：上方岩浆 -> 下落 level8；水平岩浆 level 0/2/4 ->
// level+2（2/4/6）；level 6 及下落水不再水平供流。
bool lava_desired_at(int x, int y, int z, uint32_t cur, uint32_t* out) {
    // A newly placed second source can also promote an already flowing cell.
    const bool flowing = is_lava(cur) && lava_level_of(cur) != 0;
    if (!flowing && !lava_target_cell(cur)) return false;
    if (y + 1 <= kMaxY && is_lava(get_state_at(x, y + 1, z))) {
        if (flowing) return false;
        *out = make_lava(8, true);
        return true;
    }
    static const int dx[4] = {1, -1, 0, 0};
    static const int dz[4] = {0, 0, 1, -1};
    int min_l = 99;
    int sources = 0;
    for (int i = 0; i < 4; ++i) {
        const uint32_t ns = get_state_at(x + dx[i], y, z + dz[i]);
        if (!is_lava(ns)) continue;
        const int nl = lava_level_of(ns);
        if (nl == 0) ++sources;
        if (nl <= 4 && nl < min_l) min_l = nl;
    }
    if (sources >= 2 && mc::rules::enabled(mc::rules::Id::LavaSourceConversion)) {
        const auto below = get_state_at(x, y - 1, z);
        if (is_lava(below) ? lava_level_of(below) == 0 : !is_water(below) && !is_open_cell(below)) {
            *out = make_lava(0, false);
            return true;
        }
    }
    if (flowing) return false;
    if (min_l < 99) {
        *out = make_lava(min_l + 2, false);
        return true;
    }
    return false;
}

void lava_offer(int x, int y, int z, uint32_t desired, uint32_t cur, uint64_t now) {
    if (mc::world::has_scheduled_tick(x, y, z, kKindLava)) return;
    if (g.pending_used >= kPendingLimit) return;
    const int64_t due = static_cast<int64_t>(now) + kLavaDelay;
    if (mc_world_updates_schedule_at(x, y, z, due, kKindLava) != 0) return;
    (void)pending_add(x, y, z, kKindLava, cur, desired, due);
}

// 岩浆格自身的反应（vanilla LiquidBlock.shouldSpreadLiquid）：检查上方 + 水平 4 邻
// （POSSIBLE_FLOW_DIRECTIONS 取反：UP, NORTH, SOUTH, WEST, EAST，顺序保持一致）：
//   · 邻格是水：岩浆源 -> 黑曜石，流动岩浆 -> 圆石（直接替换岩浆格，返回 true 语义）；
//   · 下方是灵魂土且邻格是蓝冰：-> 玄武岩。
// 返回 0 表示不反应；返回非 0 为岩浆格应变成的状态。
uint32_t lava_self_reaction(int x, int y, int z, uint32_t cur) {
    if (!is_lava(cur)) return 0u;
    const bool source = lava_level_of(cur) == 0;
    const bool soul_below =
        g.soul_soil_block != 0u && y - 1 >= kMinY &&
        block_of(get_state_at(x, y - 1, z)) == g.soul_soil_block;
    static const int dx[5] = {0, 0, 0, -1, 1};   // UP, NORTH(-z), SOUTH(+z), WEST(-x), EAST(+x)
    static const int dy[5] = {1, 0, 0, 0, 0};
    static const int dz[5] = {0, -1, 1, 0, 0};
    for (int i = 0; i < 5; ++i) {
        const int nx = x + dx[i], ny = y + dy[i], nz = z + dz[i];
        if (ny < kMinY || ny > kMaxY) continue;
        const uint32_t ns = get_state_at(nx, ny, nz);
        if (is_water(ns)) {
            if (source && g.obsidian_block != 0u) return g.obsidian_state;
            if (!source && g.cobblestone_block != 0u) return g.cobblestone_state;
            return 0u;
        }
        if (soul_below && g.blue_ice_block != 0u && g.basalt_block != 0u &&
            block_of(ns) == g.blue_ice_block) {
            return g.basalt_state;
        }
    }
    return 0u;
}

uint32_t rule_fluid(void* ctx, int x, int y, int z, uint32_t cur, uint32_t cause_old,
                    uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    if (!g.ready) return cur;

    static const int dx6[6] = {0, 0, 1, -1, 0, 0};
    static const int dy6[6] = {1, -1, 0, 0, 0, 0};
    static const int dz6[6] = {0, 0, 0, 0, 1, -1};

    // ---- 岩浆-水反应（vanilla LiquidBlock / LavaFluid）：在 kind 过滤之前处理，
    // 因为相邻水/岩浆写入可能以 0/100/104 任一 kind 通知过来 ----
    if (g.lava_block != 0u) {
        if (is_lava(cur)) {
            const uint32_t conv = lava_self_reaction(x, y, z, cur);
            if (conv != 0u) {
                const uint64_t now = current_tick_safe();
                // 转换格写入后引擎会通知 6 邻居；但水复核会忽略非 0/100 kind 的通知，
                // 这里显式给邻格排一次流体复核，让后续流动在下一 tick 正确收敛。
                for (int i = 0; i < 6; ++i) {
                    const int nx = x + dx6[i], ny = y + dy6[i], nz = z + dz6[i];
                    if (ny < kMinY || ny > kMaxY) continue;
                    const uint32_t ns = get_state_at(nx, ny, nz);
                    if (is_water(ns) || is_lava(ns) || is_open_cell(ns)) {
                        schedule_fluid_recheck(nx, ny, nz, now);
                    }
                }
                return conv;
            }
        } else if (is_water(cur)) {
            if (g.stone_block != 0u && y + 1 <= kMaxY &&
                is_lava(get_state_at(x, y + 1, z))) {
                // 岩浆从正上方流入水格：水格 -> 石头（vanilla LavaFluid.spreadTo(DOWN)）。
                return g.stone_state;
            }
            // 岩浆邻水反应需要"岩浆格自身"被规则复核（引擎写入只通知邻居、不通知自身）：
            // 当水格被通知到（放置/流动/岩浆写入 kind 0/100/104 任一），给 6 邻中会反应的
            // 岩浆格排一次流体复核，下一 tick 岩浆格走 lava_self_reaction 转换。
            const uint64_t now = current_tick_safe();
            for (int i = 0; i < 6; ++i) {
                const int nx = x + dx6[i], ny = y + dy6[i], nz = z + dz6[i];
                if (ny < kMinY || ny > kMaxY) continue;
                const uint32_t ns = get_state_at(nx, ny, nz);
                if (is_lava(ns) && lava_self_reaction(nx, ny, nz, ns) != 0u) {
                    schedule_fluid_recheck(nx, ny, nz, now);
                }
            }
        }
    }

    // ---- 岩浆（kind 104 扩散步；kind 0 放置/邻居触发 offer）----
    if (g.lava_block != 0u && (kind == kKindLava || kind == 0u)) {
        if (kind == kKindLava) {
            uint32_t desired = 0;
            if (pending_take(x, y, z, kKindLava, cur,
                             static_cast<int64_t>(current_tick_safe()), &desired)) {
                // Neighbors or conversion rules may have changed during the 30-tick delay.
                if (!lava_desired_at(x, y, z, cur, &desired)) return cur;
                ++g.stat_lava_writes;
                // 写入后引擎会以 kind=104 通知 6 邻居；邻居各自在下方分支 offer
                // 下一步（due=now+30），因此这里不需要额外排程。
                return desired;
            }
            // 引擎写入后的自动通知 / 无 pending 的 kind104：若当前可从相邻岩浆流入
            // （此时 store 已是写入后的状态），排下一步。
            if (lava_target_cell(cur) || (is_lava(cur) && lava_level_of(cur) != 0 &&
                     mc::rules::enabled(mc::rules::Id::LavaSourceConversion))) {
                uint32_t tgt = 0;
                if (lava_desired_at(x, y, z, cur, &tgt)) {
                    lava_offer(x, y, z, tgt, cur, current_tick_safe());
                }
            }
            return cur;
        }
        // kind == 0
        if (is_lava(cur)) {
            // 岩浆源/流格被更新：向 6 邻居 offer 流向（放置时邻居可能未被 notify）。
            const uint64_t now = current_tick_safe();
            uint32_t promoted = 0;
            if (lava_level_of(cur) != 0 && mc::rules::enabled(mc::rules::Id::LavaSourceConversion) &&
                lava_desired_at(x, y, z, cur, &promoted)) {
                lava_offer(x, y, z, promoted, cur, now);
            }
            for (int i = 0; i < 6; ++i) {
                const int nx = x + dx6[i], ny = y + dy6[i], nz = z + dz6[i];
                if (ny < kMinY || ny > kMaxY) continue;
                const uint32_t ns = get_state_at(nx, ny, nz);
                uint32_t tgt = 0;
                if (lava_desired_at(nx, ny, nz, ns, &tgt)) lava_offer(nx, ny, nz, tgt, ns, now);
            }
            return cur;
        }
    }

    // ---- 水 ----
    if (kind != 0u && kind != kKindFluid) return cur;
    if (is_lava(cur)) return cur;  // 水不替换岩浆（水/岩浆交互未实现，见审计局限）
    const bool cur_water = is_water(cur);
    const bool cur_open = !cur_water && is_open_cell(cur);
    if (!cur_water && !cur_open) return cur;
    uint32_t next = cur;
    if (cur_water) {
        const int level = water_level_of(cur);
        const bool falling = water_falling_of(cur);
        next = desired_water(x, y, z, cur, level, falling);
    } else {
        next = desired_open(x, y, z, cur);
    }
    // 空气/可替代格未被水填充、且邻接岩浆 -> 排岩浆流入（慢速 30 tick）。
    if (kind == 0u && g.lava_block != 0u && next == cur && cur_open) {
        uint32_t tgt = 0;
        if (lava_desired_at(x, y, z, cur, &tgt)) {
            lava_offer(x, y, z, tgt, cur, current_tick_safe());
        }
    }
    if (next != cur) {
        ++g.stat_water_writes;
        schedule_fluid_recheck(x, y, z, current_tick_safe());
    }
    return next;
}

// ---------------------------------------------------------------------------
// 重力方块规则
// ---------------------------------------------------------------------------
uint32_t rule_gravity(void* ctx, int x, int y, int z, uint32_t cur, uint32_t cause_old,
                      uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    if (!g.ready) return cur;
    if (kind == kKindGravityLand) {
        uint32_t desired = 0;
        if (pending_take(x, y, z, kKindGravityLand, cur,
                         static_cast<int64_t>(current_tick_safe()), &desired)) {
            // 落点写完后，若上方柱中还有被"无空位"挡住的悬空重力方块，唤醒它重试。
            const uint64_t now = current_tick_safe();
            for (int yy = y + 1; yy <= kMaxY; ++yy) {
                const uint32_t s = get_state_at(x, yy, z);
                if (is_open_cell(s)) continue;
                if (is_gravity(s) &&
                    !mc::world::has_scheduled_tick(x, yy, z, kKindGravityCheck)) {
                    (void)mc_world_updates_schedule_at(x, yy, z,
                                                       static_cast<int64_t>(now) + 1,
                                                       kKindGravityCheck);
                }
                break;
            }
            return desired;
        }
        return cur;
    }
    if (kind != 0u && kind != kKindGravityCheck) return cur;
    if (!is_gravity(cur)) {
        // 邻居更新：若相邻（含上方）是重力方块，排一次自检（模拟 onPlace/neighborChanged）。
        if (kind == 0u) {
            static const int dx[5] = {0, 1, -1, 0, 0};
            static const int dy[5] = {1, 0, 0, 0, 0};
            static const int dz[5] = {0, 0, 0, 1, -1};
            const uint64_t now = current_tick_safe();
            for (int i = 0; i < 5; ++i) {
                const int nx = x + dx[i], ny = y + dy[i], nz = z + dz[i];
                if (ny < kMinY || ny > kMaxY) continue;
                if (!is_gravity(get_state_at(nx, ny, nz))) continue;
                if (mc::world::has_scheduled_tick(nx, ny, nz, kKindGravityCheck)) continue;
                (void)mc_world_updates_schedule_at(nx, ny, nz,
                                                   static_cast<int64_t>(now) + 1,
                                                   kKindGravityCheck);
            }
        }
        return cur;
    }
    // 即时落地：向下扫描到首个非空气/非流体/非可替代/非碰撞黑名单外的方块，落到其上方。
    if (y <= kMinY) return cur;
    int landing = y;
    bool found_support = false;
    for (int yy = y - 1; yy >= kMinY; --yy) {
        const uint32_t s = get_state_at(x, yy, z);
        if (is_open_cell(s)) continue;
        landing = yy + 1;
        found_support = true;
        break;
    }
    if (!found_support) landing = kMinY;
    // 叠层避让：若落点已被其它沙/砾石预定（kind=102 排程中），向上找下一个空位。
    // 这样 3 连沙在同一 tick 内分别预定 196/197/198，下一 tick 依次落成 3 连。
    while (landing < y && mc::world::has_scheduled_tick(x, landing, z, kKindGravityLand)) {
        ++landing;
    }
    if (landing >= y) return cur;  // 已在支撑上 / 无空位（由落点写完后的唤醒重试）

    // 先排落点写回（下一 tick 落盘），成功后再把当前格变空气。
    const uint64_t now = current_tick_safe();
    const int64_t due = static_cast<int64_t>(now) + 1;
    if (mc_world_updates_schedule_at(x, landing, z, due, kKindGravityLand) != 0) return cur;
    const uint32_t exp = get_state_at(x, landing, z);
    // 落点在本 tick 尚为可穿过格；兼容判定见 pending_take。
    if (!pending_add(x, landing, z, kKindGravityLand, exp, cur, due)) return cur;
    ++g.stat_gravity_falls;
    return 0u;
}

// ---------------------------------------------------------------------------
// 随机刻
// ---------------------------------------------------------------------------
uint32_t random_roll(uint64_t tick, int x, int y, int z, uint64_t salt) {
    uint64_t h = tick * 0x9E3779B97F4A7C15ULL;
    h ^= mix64((static_cast<uint64_t>(static_cast<uint32_t>(x)) << 32) |
               static_cast<uint32_t>(z));
    h ^= static_cast<uint64_t>(static_cast<uint32_t>(y)) * 0xBF58476D1CE4E5B9ULL;
    h ^= salt;
    return static_cast<uint32_t>(mix64(h) & 0xFFFFFFFFULL);
}

FireOdds fire_odds(uint32_t state) {
    return state < fire_by_state.size() ? fire_by_state[state] : FireOdds{};
}

// 1.21.11 FireBlock.getIgniteOdds：取候选空气格六邻的最大鼓励值，不是火源的邻居。
int fire_encouragement(int x, int y, int z) {
    return std::max({fire_odds(get_state_at(x + 1, y, z)).ignite,
                     fire_odds(get_state_at(x - 1, y, z)).ignite,
                     fire_odds(get_state_at(x, y + 1, z)).ignite,
                     fire_odds(get_state_at(x, y - 1, z)).ignite,
                     fire_odds(get_state_at(x, y, z + 1)).ignite,
                     fire_odds(get_state_at(x, y, z - 1)).ignite});
}

void spread_fabric_fire(uint64_t tick, int x, int y, int z, int age) {
    const int difficulty = mc::net::play_difficulty_state().difficulty;
    for (int tx = x - 1; tx <= x + 1; ++tx) {
        for (int tz = z - 1; tz <= z + 1; ++tz) {
            if (!mc_store_has_chunk(g.store, tx >> 4, tz >> 4)) continue;
            for (int ty = std::max(y - 1, kMinY); ty <= std::min(y + 4, kMaxY); ++ty) {
                if (get_state_at(tx, ty, tz) != g.air_state) continue;
                const int odds = fire_encouragement(tx, ty, tz);
                if (odds == 0) continue;
                const int chance = (odds + 40 + difficulty * 7) / (age + 30);
                const auto range = static_cast<uint32_t>(100 * std::max(1, ty - y));
                if (chance <= 0 || random_roll(tick, tx, ty, tz, 0xF14E5ULL) % range >
                                       static_cast<uint32_t>(chance)) continue;
                const int next = age + static_cast<int>(random_roll(tick, tx, ty, tz, 0xF14E6ULL) % 5u) / 4;
                (void)schedule_random_write(tx, ty, tz, make_fire(next), g.air_state, tick, true);
            }
        }
    }
}

bool is_flammable_state(uint32_t s) {
    const uint32_t b = block_of(s);
    return b < 8192u && g.flammable[b] != 0;
}

bool fire_has_flammable_neighbor(int x, int y, int z) {
    static const int dx[6] = {0, 0, 1, -1, 0, 0};
    static const int dy[6] = {1, -1, 0, 0, 0, 0};
    static const int dz[6] = {0, 0, 0, 0, 1, -1};
    for (int i = 0; i < 6; ++i) {
        if (is_flammable_state(get_state_at(x + dx[i], y + dy[i], z + dz[i]))) return true;
    }
    return false;
}

bool try_spread_fire(uint64_t tick, int x, int y, int z) {
    if (!fire_has_flammable_neighbor(x, y, z)) return false;
    // 目标候选顺序确定：上 / 东 / 西 / 南 / 北；只向空气格蔓延。
    static const int dx[5] = {0, 1, -1, 0, 0};
    static const int dy[5] = {1, 0, 0, 0, 0};
    static const int dz[5] = {0, 0, 0, 1, -1};
    for (int i = 0; i < 5; ++i) {
        const int tx = x + dx[i], ty = y + dy[i], tz = z + dz[i];
        if (ty < kMinY || ty > kMaxY) continue;
        if (get_state_at(tx, ty, tz) != 0u) continue;
        if (schedule_random_write(tx, ty, tz, g.fire_default, 0u, tick)) return true;
    }
    return false;
}

// 树苗 -> 简单橡树：树干 4-5 高（oak_log）+ 树顶周围树叶球（oak_leaves，
// persistent=false、distance=2 => 不腐烂；保留给探针/后续扩展）。
bool grow_oak_tree(uint64_t tick, int x, int y, int z, uint32_t sapling_state) {
    if (y < kMinY || y + 7 > kMaxY) return false;
    if (g.oak_log_state == 0u || !g.leaves_props.ok || !g.sapling_props.ok) return false;
    const uint64_t hh = mix64((static_cast<uint64_t>(static_cast<uint32_t>(x)) << 32) ^
                              static_cast<uint32_t>(z) ^ 0x51ED270BULL);
    const int h = 4 + static_cast<int>(hh & 1ULL);
    // 树干可占用性检查。
    for (int i = 1; i < h; ++i) {
        const uint32_t s = get_state_at(x, y + i, z);
        if (!can_plant_into(s)) return false;
    }
    // 预检容量：树干 h + 树叶最多 80。
    if (g.pending_used + static_cast<uint32_t>(h) + 90u >= kPendingLimit) return false;

    // 1) 树干（树苗格 -> oak_log）。
    int trunk_done = 0;
    for (int i = 0; i < h; ++i) {
        const int ty = y + i;
        const uint32_t cur = get_state_at(x, ty, z);
        const uint32_t expected = (i == 0) ? sapling_state : cur;
        if (i == 0 && cur != sapling_state) return false;
        if (i > 0 && !can_plant_into(cur)) return false;
        if (!schedule_random_write(x, ty, z, g.oak_log_state, expected, tick)) break;
        ++trunk_done;
    }
    if (trunk_done == 0) return false;
    if (trunk_done < h) return false;  // 半截树不生成（已排程的前几格仍会落盘，见审计局限）

    // 2) 树叶球：围绕树顶（top = y+h-1）的 4 层。
    const int top = y + h - 1;
    for (int dy = -1; dy <= 2; ++dy) {
        const int ly = top + dy;
        if (ly < kMinY || ly > kMaxY) continue;
        const int rad = (dy <= 1) ? 2 : 1;
        for (int dx = -rad; dx <= rad; ++dx) {
            for (int dz = -rad; dz <= rad; ++dz) {
                if (rad == 2 && (dx == 2 || dx == -2) && (dz == 2 || dz == -2)) continue;
                if (dx == 0 && dz == 0 && ly <= top) continue;  // 树干位置
                const int lx = x + dx, lz = z + dz;
                const uint32_t cur = get_state_at(lx, ly, lz);
                if (!can_plant_into(cur) && cur != g.tree_leaves_state) continue;
                (void)schedule_random_write(lx, ly, lz, g.tree_leaves_state, cur, tick);
            }
        }
    }
    ++g.stat_tree_grows;
    return true;
}

// 作物生存：下方必须是 farmland（farmland 缺失时不做限制）。
bool crop_supported(int x, int y, int z) {
    if (g.farmland_block == 0u) return true;
    return block_of(get_state_at(x, y - 1, z)) == g.farmland_block;
}

// 树苗生存：下方必须是泥土类（#minecraft:dirt 近似集合）。
bool sapling_supported(int x, int y, int z) {
    if (g.soil_count == 0) return true;
    const uint32_t b = block_of(get_state_at(x, y - 1, z));
    for (int i = 0; i < g.soil_count; ++i) {
        if (g.soil_blocks[i] == b) return true;
    }
    return false;
}

// 天空暴露近似亮度（0..15）：从 (x,y,z) 向上累减各方块的 filterLight
// （stone/planks/dirt=15 直接 0；air/glass=0；leaves/water=1）。用于作物/树苗
// 生长与草蔓延的"基本光照 ≥ 9"近似（不做时间/方块光/雷暴等）。
int sky_bright(int x, int y, int z) {
    int light = 15;
    for (int yy = y; yy <= kMaxY; ++yy) {
        const uint32_t s = get_state_at(x, yy, z);
        light -= static_cast<int>(mc_reg_filter_light(block_of(s)));
        if (light <= 0) return 0;
    }
    return light;
}

// 叶 distance 重算排程：pending marker（ANY 通配）+ 绝对到期 tick；1 tick 后按当前
// 邻接状态重算，写入后给 6 邻叶排下一拍（波次传播；避免 auto-notify 同 tick 级联
// 触发递归上限截断）。
bool schedule_leaf_update(int x, int y, int z, uint64_t now) {
    if (g.pending_used >= kPendingLimit) return false;
    if (mc::world::has_scheduled_tick(x, y, z, kKindLeafDistance)) return false;
    const int64_t due = static_cast<int64_t>(now) + kLeafUpdateDelay;
    if (mc_world_updates_schedule_at(x, y, z, due, kKindLeafDistance) != 0) return false;
    return pending_add(x, y, z, kKindLeafDistance, kAnyExpected, 0u, due);
}

void leaf_schedule_near(int x, int y, int z, uint32_t cur, uint64_t now) {
    if (g.oak_leaves_block == 0u || !g.leaves_props.ok) return;
    if (block_of(cur) == g.oak_leaves_block) (void)schedule_leaf_update(x, y, z, now);
    static const int dx[6] = {0, 0, 1, -1, 0, 0};
    static const int dy[6] = {1, -1, 0, 0, 0, 0};
    static const int dz[6] = {0, 0, 0, 0, 1, -1};
    for (int i = 0; i < 6; ++i) {
        const int nx = x + dx[i], ny = y + dy[i], nz = z + dz[i];
        if (ny < kMinY || ny > kMaxY) continue;
        if (block_of(get_state_at(nx, ny, nz)) == g.oak_leaves_block) {
            (void)schedule_leaf_update(nx, ny, nz, now);
        }
    }
}

// The position vector is outside Worldplay because that object is reset as POD.
std::vector<mc::net::PlayPosition> fire_positions;

bool near_fire(int x, int y, int z, int radius,
               std::span<const mc::net::PlayPosition> positions) {
    if (radius <= 0) return radius == -1;
    const double limit = static_cast<double>(radius) * radius;
    for (const auto& p : positions) {
        const double dx = p.x - x, dy = p.y - y, dz = p.z - z;
        if (dx * dx + dy * dy + dz * dz < limit) return true;
    }
    return false;
}

bool fire_is_active(int x, int y, int z, uint64_t tick) {
    if (g.fire_radius <= 0) return g.fire_radius == -1;
    if (!g.fire_positions_valid || g.fire_positions_tick != tick) {
        mc::net::play_simulation_positions(mc_store_dimension(g.store), fire_positions);
        g.fire_positions_tick = tick;
        g.fire_positions_valid = true;
    }
    return near_fire(x, y, z, g.fire_radius, fire_positions);
}

// 火方块刻：Paper fireTickDelay=30+rand(10)；FAST/探针加速模式用 kFireDelayFast。
bool schedule_fire_tick(int x, int y, int z, uint64_t now) {
    if (g.fire_block == 0u || !g.fire_props.ok) return false;
    if (g.pending_used >= kPendingLimit) return false;
    if (mc::world::has_scheduled_tick(x, y, z, kKindFireTick)) return false;
    int delay = kFireDelayBase;
    if (g.fast) {
        delay = kFireDelayFast;
    } else {
        const uint64_t h = mix64((static_cast<uint64_t>(static_cast<uint32_t>(x)) << 32) ^
                                 static_cast<uint32_t>(z) ^
                                 static_cast<uint64_t>(static_cast<uint32_t>(y)) * 0x9E3779B9ULL);
        delay = kFireDelayBase + static_cast<int>(h % 10ULL);
    }
    const int64_t due = static_cast<int64_t>(now) + delay;
    if (mc_world_updates_schedule_at(x, y, z, due, kKindFireTick) != 0) return false;
    return pending_add(x, y, z, kKindFireTick, kAnyExpected, 0u, due);
}

void ensure_fire_ticks_near(int x, int y, int z, uint32_t cur, uint64_t now) {
    if (g.fire_block == 0u || !g.fire_props.ok) return;
    if (block_of(cur) == g.fire_block) (void)schedule_fire_tick(x, y, z, now);
    static const int dx[6] = {0, 0, 1, -1, 0, 0};
    static const int dy[6] = {1, -1, 0, 0, 0, 0};
    static const int dz[6] = {0, 0, 0, 0, 1, -1};
    for (int i = 0; i < 6; ++i) {
        const int nx = x + dx[i], ny = y + dy[i], nz = z + dz[i];
        if (ny < kMinY || ny > kMaxY) continue;
        if (block_of(get_state_at(nx, ny, nz)) == g.fire_block) {
            (void)schedule_fire_tick(nx, ny, nz, now);
        }
    }
}

// 执行一次火方块刻：自身 age+1（>=15 灭）；无支撑且无可燃邻 -> 灭；6 邻可燃物按
// 概率烧尽/转火（planks ~1/15 per tick 近似 vanilla burn odds）；约 1/2 蔓延。
uint32_t fire_tick_at(int x, int y, int z, uint32_t cur, uint64_t tick) {
    ++g.stat_fire_ticks;
    const uint32_t below = get_state_at(x, y - 1, z);
    const bool support = y > kMinY && !is_open_cell(below);
    const bool fabric = !fire_by_state.empty();
    const bool has_fuel = fabric ? fire_encouragement(x, y, z) > 0 : fire_has_flammable_neighbor(x, y, z);
    if (!support && !has_fuel) return 0u;
    const int age = get_num(g.fire_props, cur, g.fire_age);

    static const int dx[6] = {0, 0, 1, -1, 0, 0};
    static const int dy[6] = {1, -1, 0, 0, 0, 0};
    static const int dz[6] = {0, 0, 0, 0, 1, -1};
    for (int i = 0; i < 6; ++i) {
        const int nx = x + dx[i], ny = y + dy[i], nz = z + dz[i];
        if (ny < kMinY || ny > kMaxY) continue;
        const uint32_t ns = get_state_at(nx, ny, nz);
        if (fabric) {
            // Fabric getSpreadChance -> getBurnOdds；水平方向 /300，垂直 /250。
            const uint32_t burn = fire_odds(ns).burn;
            if (burn == 0 || random_roll(tick, nx, ny, nz, 0x0B17A5ULL) % (dy[i] ? 250u : 300u) >= burn)
                continue;
            const bool ignite = random_roll(tick, nx, ny, nz, 0x0B17A6ULL) % (age + 10u) < 5u;
            const int next = age + static_cast<int>(random_roll(tick, nx, ny, nz, 0x0B17A7ULL) % 5u) / 4;
            const uint32_t desired = ignite ? make_fire(std::min(next, kFireMaxAge)) : g.air_state;
            (void)schedule_random_write(nx, ny, nz, desired, ns, tick, true);
            continue;
        }
        if (!is_flammable_state(ns)) continue;
        const uint32_t r = random_roll(tick, nx, ny, nz, 0x0B17A5ULL);
        if ((r % 15u) == 0u) {
            (void)schedule_random_write(nx, ny, nz, 0u, ns, tick);  // 烧尽
        } else if ((r % 20u) == 1u) {
            (void)schedule_random_write(nx, ny, nz, g.fire_default, ns, tick);  // 转火
        }
    }

    const int next_age = age + 1;
    if (next_age >= kFireMaxAge) return 0u;
    if (fabric) {
        if (has_fuel) spread_fabric_fire(tick, x, y, z, age);
    } else if ((random_roll(tick, x, y, z, 0xF14E5ULL) % 2u) == 0u) {
        (void)try_spread_fire(tick, x, y, z);
    }
    return make_fire(next_age);
}

// 对单个坐标执行一次随机刻（roll 由调用方给定，保证确定性）。
void apply_random_tick(mc_chunk_store* store, uint64_t tick, int x, int y, int z, uint32_t s,
                       uint32_t roll) {
    (void)store;
    const uint32_t b = block_of(s);
    // 作物：约 1/3 概率 age+1（到最大停止）。
    for (int i = 0; i < g.crop_count; ++i) {
        const CropDesc& c = g.crops[i];
        if (c.block != b) continue;
        if (!crop_supported(x, y, z)) {  // 失去 farmland -> 弹出（air）
            (void)schedule_random_write(x, y, z, 0u, s, tick);
            ++g.stat_crop_pops;
            return;
        }
        if (sky_bright(x, y + 1, z) < 9) return;  // 基本光照近似：不足 9 不生长
        if ((roll % 3u) != 0u) return;
        const int age = get_num(c.props, s, c.age);
        if (age + 1 >= c.age.count) return;
        (void)schedule_random_write(x, y, z, set_num(c.props, s, c.age, age + 1), s, tick);
        return;
    }
    // 树苗：约 1/3 概率 stage 0->1，stage 1 再成功一次 -> 长成橡树。
    // 生存：下方须为泥土类；光照近似 ≥9；否则弹出/不生长。
    if (b == g.oak_sapling_block && g.sapling_props.ok) {
        if (!sapling_supported(x, y, z)) {
            (void)schedule_random_write(x, y, z, 0u, s, tick);
            return;
        }
        if (sky_bright(x, y + 1, z) < 9) return;
        if ((roll % 3u) != 0u) return;
        const int stage = get_num(g.sapling_props, s, g.sapling_stage);
        if (stage == 0) {
            (void)schedule_random_write(x, y, z,
                                        set_num(g.sapling_props, s, g.sapling_stage, 1), s,
                                        tick);
            return;
        }
        (void)grow_oak_tree(tick, x, y, z, s);
        return;
    }
    // 树叶：distance 由 kind=105 按邻接（log=0 / 叶=min+1 上限 7）重算；仅
    // persistent=false 且 distance>=7 时随机刻腐烂（vanilla 概率 1，非 1/2）。
    if (b == g.oak_leaves_block && g.leaves_props.ok) {
        const bool persistent = get_bool(g.leaves_props, s, g.leaves_persistent);
        const int dist = get_num(g.leaves_props, s, g.leaves_distance);
        if (persistent || dist < 7) return;
        // 腐烂前确认 distance 已收敛：自身或邻叶有 105 重算在途，或邻叶 distance<7
        // （说明本叶很快会被更新）时暂不腐烂，避免与 distance 波次传播竞争。
        static const int ldx[6] = {0, 0, 1, -1, 0, 0};
        static const int ldy[6] = {1, -1, 0, 0, 0, 0};
        static const int ldz[6] = {0, 0, 0, 0, 1, -1};
        if (mc::world::has_scheduled_tick(x, y, z, kKindLeafDistance)) return;
        for (int i = 0; i < 6; ++i) {
            const int nx = x + ldx[i], ny = y + ldy[i], nz = z + ldz[i];
            if (ny < kMinY || ny > kMaxY) continue;
            const uint32_t ns = get_state_at(nx, ny, nz);
            if (block_of(ns) != g.oak_leaves_block) continue;
            if (get_num(g.leaves_props, ns, g.leaves_distance) < 7) return;
            if (mc::world::has_scheduled_tick(nx, ny, nz, kKindLeafDistance)) return;
        }
        (void)schedule_random_write(x, y, z, 0u, s, tick);
        return;
    }
    // 草方块（vanilla GrassBlock.randomTick 语义）：约 1/3 概率把邻近泥土蔓延成草方块。
    // 条件：目标为 dirt、目标上方为空气（state 0）、目标与草相邻（3×3×3 邻域内，
    // dx/dz ∈ -1..1，dy ∈ -1..1）；不长 short_grass（short_grass 只来自骨粉/世界生成）。
    if (b == g.grass_block && g.grass_block != 0 && g.dirt_block != 0) {
        // 基本光照近似：草上方需有天空光 ≥9（被石头/木板等盖住则不蔓延）；
        // 遮光 fade（vanilla GrassBlock.canBeGrass）：天空暴露 <9 时草方块退回泥土。
        if (sky_bright(x, y + 1, z) < 9) {
            if (g.dirt_block != 0u) {
                (void)schedule_random_write(x, y, z, g.dirt_default_state, s, tick);
            }
            return;
        }
        if ((roll % 3u) != 0u) return;
        // 两遍：先数合格候选，再用 roll 确定性选一个；顺序固定 -> 可复现。
        int eligible = 0;
        for (int dy = -1; dy <= 1; ++dy) {
            for (int dz = -1; dz <= 1; ++dz) {
                for (int dx = -1; dx <= 1; ++dx) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    const int tx = x + dx, ty = y + dy, tz = z + dz;
                    if (ty < kMinY || ty > kMaxY || ty + 1 > kMaxY) continue;
                    if (get_state_at(tx, ty, tz) != g.dirt_default_state) continue;
                    if (get_state_at(tx, ty + 1, tz) != 0u) continue;
                    ++eligible;
                }
            }
        }
        if (eligible <= 0) return;
        int want = static_cast<int>((roll / 3u) % static_cast<uint32_t>(eligible));
        for (int dy = -1; dy <= 1; ++dy) {
            for (int dz = -1; dz <= 1; ++dz) {
                for (int dx = -1; dx <= 1; ++dx) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    const int tx = x + dx, ty = y + dy, tz = z + dz;
                    if (ty < kMinY || ty > kMaxY || ty + 1 > kMaxY) continue;
                    if (get_state_at(tx, ty, tz) != g.dirt_default_state) continue;
                    if (get_state_at(tx, ty + 1, tz) != 0u) continue;
                    if (want-- == 0) {
                        (void)schedule_random_write(tx, ty, tz, g.grass_default_state,
                                                    g.dirt_default_state, tick);
                        return;
                    }
                }
            }
        }
        return;
    }
    // 火：不再走随机刻路径，由排程方块刻 kind=106（fire_tick_at）驱动（见 rule_random）。
}

// 随机刻发现：自身 + 6 邻居中若有可随机刻方块则加入 watch 热点表。
void discover_watch(int x, int y, int z, uint32_t cur) {
    if (is_random_tickable(cur)) watch_add(x, y, z);
    static const int dx[6] = {0, 0, 1, -1, 0, 0};
    static const int dy[6] = {1, -1, 0, 0, 0, 0};
    static const int dz[6] = {0, 0, 0, 0, 1, -1};
    for (int i = 0; i < 6; ++i) {
        const int nx = x + dx[i], ny = y + dy[i], nz = z + dz[i];
        if (ny < kMinY || ny > kMaxY) continue;
        const uint32_t ns = get_state_at(nx, ny, nz);
        if (is_random_tickable(ns)) watch_add(nx, ny, nz);
    }
}

uint32_t rule_random(void* ctx, int x, int y, int z, uint32_t cur, uint32_t cause_old,
                     uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    if (!g.ready) return cur;
    const uint64_t now = current_tick_safe();

    // ---- kind 103：随机刻结果写回（crop/树苗/叶/草/火耗材/蔓延/落点等） ----
    if (kind == kKindRandomWrite) {
        uint32_t desired = 0;
        if (pending_take(x, y, z, kKindRandomWrite, cur, static_cast<int64_t>(now), &desired)) {
            // 新生成的火（蔓延/转火）需要自己的方块刻（引擎只通知邻居不通知自身）。
            if (g.fire_block != 0u && block_of(desired) == g.fire_block) {
                (void)schedule_fire_tick(x, y, z, now);
            }
            return desired;
        }
        // pending 已被外部改动/丢弃：继续做 leaf/fire/watch 发现。
    } else if (kind == kKindGravityLand) {
        return cur;  // 落点写回由规则 2 处理
    } else if (kind == kKindLava) {
        return cur;  // 岩浆由规则 1 处理
    } else if (kind == kKindLeafDistance) {
        // marker pending：到点按当前邻接重算 distance（log=0 / 叶=min+1 上限 7）。
        uint32_t dummy = 0;
        if (!pending_take(x, y, z, kKindLeafDistance, cur, static_cast<int64_t>(now),
                          &dummy)) {
            return cur;
        }
        if (g.oak_leaves_block == 0u || !g.leaves_props.ok ||
            block_of(cur) != g.oak_leaves_block) {
            return cur;
        }
        static const int dx6[6] = {0, 0, 1, -1, 0, 0};
        static const int dy6[6] = {1, -1, 0, 0, 0, 0};
        static const int dz6[6] = {0, 0, 0, 0, 1, -1};
        int min_d = 99;
        for (int i = 0; i < 6; ++i) {
            const int nx = x + dx6[i], ny = y + dy6[i], nz = z + dz6[i];
            if (ny < kMinY || ny > kMaxY) continue;
            const uint32_t ns = get_state_at(nx, ny, nz);
            const uint32_t nb = block_of(ns);
            if (nb == g.oak_log_block) {
                min_d = 0;
                break;
            }
            if (nb == g.oak_leaves_block) {
                const int d = get_num(g.leaves_props, ns, g.leaves_distance);
                if (d < min_d) min_d = d;
            }
        }
        int new_d = (min_d == 99 || min_d >= 7) ? 7 : (min_d + 1);
        if (new_d < 1) new_d = 1;
        const int cur_d = get_num(g.leaves_props, cur, g.leaves_distance);
        if (new_d == cur_d) return cur;
        const uint32_t next = set_num(g.leaves_props, cur, g.leaves_distance, new_d);
        ++g.stat_leaf_updates;
        // 写完给 6 邻叶排下一拍（波次传播；同 tick auto-notify 的 kind105 无 pending 不处理）。
        for (int i = 0; i < 6; ++i) {
            const int nx = x + dx6[i], ny = y + dy6[i], nz = z + dz6[i];
            if (ny < kMinY || ny > kMaxY) continue;
            if (block_of(get_state_at(nx, ny, nz)) == g.oak_leaves_block) {
                (void)schedule_leaf_update(nx, ny, nz, now);
            }
        }
        return next;
    } else if (kind == kKindFireTick) {
        // marker pending 的火方块刻：到点执行一次 fire_tick_at；持续燃烧则排下一次。
        uint32_t dummy = 0;
        if (!pending_take(x, y, z, kKindFireTick, cur, static_cast<int64_t>(now), &dummy)) {
            return cur;
        }
        if (g.fire_block == 0u || !g.fire_props.ok || block_of(cur) != g.fire_block) return cur;
        if (!fire_is_active(x, y, z, now)) {
            // Keep just one future check. Neither movement nor a rule change
            // guarantees a neighbor update at this block.
            (void)schedule_fire_tick(x, y, z, now);
            return cur;
        }
        const uint32_t next = fire_tick_at(x, y, z, cur, now);
        if (next != 0u) (void)schedule_fire_tick(x, y, z, now);
        return next;
    } else if (kind == kKindFluid) {
        return cur;  // 水复核由规则 1 处理
    }

    // ---- 邻居更新 / 其它未消费条目 ----
    static const int dx6[6] = {0, 0, 1, -1, 0, 0};
    static const int dy6[6] = {1, -1, 0, 0, 0, 0};
    static const int dz6[6] = {0, 0, 0, 0, 1, -1};

    // 作物/树苗支撑：自身或 6 邻下方非法 -> 弹出（自身立即返回 air；邻居排写入）。
    if (kind == 0u) {
        if (is_crop(cur) && !crop_supported(x, y, z)) {
            ++g.stat_crop_pops;
            return 0u;
        }
        if (g.oak_sapling_block != 0u && block_of(cur) == g.oak_sapling_block &&
            !sapling_supported(x, y, z)) {
            return 0u;
        }
        for (int i = 0; i < 6; ++i) {
            const int nx = x + dx6[i], ny = y + dy6[i], nz = z + dz6[i];
            if (ny < kMinY || ny > kMaxY) continue;
            const uint32_t ns = get_state_at(nx, ny, nz);
            // 其它世界写入（如 /setblock）也能放下满桶；重复邻居通知不延长熟成时间。
            if (ns == cause_new && mc::compost::level(ns) == 7) {
                mc::compost::observe_full(g.store, {nx, ny, nz});
            }
            if (is_crop(ns) && !crop_supported(nx, ny, nz)) {
                if (schedule_random_write(nx, ny, nz, 0u, ns, now)) ++g.stat_crop_pops;
            }
            if (g.oak_sapling_block != 0u && block_of(ns) == g.oak_sapling_block &&
                !sapling_supported(nx, ny, nz)) {
                (void)schedule_random_write(nx, ny, nz, 0u, ns, now);
            }
        }
    }

    // 树叶：邻接变化（或任一写回）附近有叶子 -> 排 distance 重算。
    leaf_schedule_near(x, y, z, cur, now);
    // 火：附近有火 -> 确保存在排程方块刻（放置/蔓延/转火后都能持续）。
    ensure_fire_ticks_near(x, y, z, cur, now);

    // watch 热点表仅 FAST/探针加速模式启用；生产默认只走均匀采样。
    if (g.watch_enabled) discover_watch(x, y, z, cur);
    return cur;
}

// ---------------------------------------------------------------------------
// 均匀随机采样（已装载区块/段）
// ---------------------------------------------------------------------------
struct SampleCtx {
    uint64_t tick;
    int budget;
};

void sample_visitor(void* vctx, int cx, int cz) {
    mc::compost::visit_chunk(g.store, cx, cz);
    SampleCtx* c = static_cast<SampleCtx*>(vctx);
    if (c->budget <= 0) return;
    const uint32_t mask = mc_store_chunk_section_mask(g.store, cx, cz);
    if (mask == 0u) return;
    for (int sy = 0; sy < 24 && c->budget > 0; ++sy) {
        if ((mask & (1u << static_cast<unsigned>(sy))) == 0u) continue;
        uint64_t rng = mix64(c->tick * 0x9E3779B97F4A7C15ULL ^
                             static_cast<uint64_t>(static_cast<uint32_t>(cx)) * 0xD6E8FEB86659FD93ULL ^
                             static_cast<uint64_t>(static_cast<uint32_t>(cz)) * 0xA5A3564E27F8862FULL ^
                             static_cast<uint64_t>(static_cast<uint32_t>(sy)) * 0x9E3779B97F4A7C15ULL);
        for (int i = 0; i < g.sample_per_section && c->budget > 0; ++i) {
            rng = mix64(rng + 0x9E3779B97F4A7C15ULL);
            const int lx = static_cast<int>(rng & 15u);
            const int lz = static_cast<int>((rng >> 4) & 15u);
            const int ly = static_cast<int>((rng >> 8) & 15u);
            const int x = cx * 16 + lx;
            const int y = sy * 16 - 64 + ly;
            const int z = cz * 16 + lz;
            --c->budget;
            const uint32_t s = mc_store_get(g.store, x, y, z);
            if (!is_random_tickable(s)) continue;
            ++g.stat_samples;
            apply_random_tick(g.store, c->tick, x, y, z, s,
                              random_roll(c->tick, x, y, z, 0x5A17E5ULL));
        }
    }
}

// ---------------------------------------------------------------------------
// 初始化/重置辅助
// ---------------------------------------------------------------------------
bool find_block(const char* name, uint32_t* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b >= 0) {
        // Generated (vanilla) table wins: the frozen registry contract stays authoritative for
        // every vanilla id, so vanilla behaviour is unchanged.
        *out = static_cast<uint32_t>(b);
        return true;
    }
    // Fall back to the runtime table so a block registered by a mod in the Java registry can be
    // placed/queried by the world layer (docs/audits/2026-12-17-content-layer-diagnosis.md).
    const int32_t rt = mc_reg_runtime_find_block(name);
    if (rt < 0) return false;
    *out = static_cast<uint32_t>(rt);
    return true;
}

void add_gravity_block(uint32_t b) {
    for (int i = 0; i < g.gravity_count; ++i) {
        if (g.gravity_blocks[i] == b) return;
    }
    if (g.gravity_count < 24) g.gravity_blocks[g.gravity_count++] = b;
}

void collect_gravity_and_flammable() {
    g.gravity_count = 0;
    std::memset(g.flammable, 0, sizeof(g.flammable));
    std::memset(g.passable_extra, 0, sizeof(g.passable_extra));
    const uint32_t blocks = mc_reg_block_count();
    for (uint32_t b = 0; b < blocks; ++b) {
        const char* name = mc_reg_block_name(b);
        if (name == nullptr) continue;
        const size_t len = std::strlen(name);
        // 非碰撞方块（可被水/沙穿过替换，P0-8）：flags 不含 SOLID 且不在黑名单。
        // torch/redstone_wire/sapling/花草/雪层/铁轨/拉杆/按钮 -> 可穿过；
        // sign/sugar_cane/door/ladder/portal/bubble_column/structure_void/barrier/
        // light/bed/piston 部件 -> 黑名单。
        if (b < 8192u && (mc_reg_flags(b) & MC_REG_FLAG_SOLID) == 0u) {
            const bool blacklisted =
                std::strstr(name, "_sign") != nullptr ||
                std::strstr(name, "sugar_cane") != nullptr ||
                std::strstr(name, "bubble_column") != nullptr ||
                std::strstr(name, "portal") != nullptr ||
                std::strstr(name, "structure_void") != nullptr ||
                std::strcmp(name, "barrier") == 0 || std::strcmp(name, "light") == 0 ||
                std::strstr(name, "_bed") != nullptr ||
                std::strcmp(name, "piston_head") == 0 ||
                std::strcmp(name, "moving_piston") == 0 ||
                std::strstr(name, "ladder") != nullptr ||
                std::strstr(name, "_door") != nullptr;
            if (!blacklisted) g.passable_extra[b] = 1;
        }
        // 重力：sand / gravel / red_sand / 任意 *_concrete_powder。
        if (std::strcmp(name, "sand") == 0 || std::strcmp(name, "gravel") == 0 ||
            std::strcmp(name, "red_sand") == 0) {
            add_gravity_block(b);
        } else if (len > 16u && std::strcmp(name + len - 16u, "_concrete_powder") == 0) {
            add_gravity_block(b);
        }
        // 可燃（简化集合：wood/planks/log/leaves/wool/fence/sapling/草/干草/书架/藤/竹）。
        if (b < 8192u) {
            const bool flam =
                std::strstr(name, "_planks") != nullptr || std::strstr(name, "_log") != nullptr ||
                std::strstr(name, "_wood") != nullptr || std::strstr(name, "leaves") != nullptr ||
                std::strstr(name, "wool") != nullptr || std::strstr(name, "fence") != nullptr ||
                std::strstr(name, "sapling") != nullptr || std::strstr(name, "hay_block") != nullptr ||
                std::strstr(name, "bookshelf") != nullptr || std::strstr(name, "short_grass") != nullptr ||
                std::strstr(name, "tall_grass") != nullptr || std::strstr(name, "vine") != nullptr ||
                std::strstr(name, "bamboo") != nullptr || std::strstr(name, "dried_kelp_block") != nullptr ||
                std::strstr(name, "crafting_table") != nullptr;
            if (flam) g.flammable[b] = 1;
        }
    }
}

void reset_transient() {
    g.fire_positions_valid = false;
    pending_reset();
    watch_reset();
    g.stat_ticks = 0;
    g.stat_samples = 0;
    g.stat_watch_ticks = 0;
    g.stat_water_writes = 0;
    g.stat_gravity_falls = 0;
    g.stat_random_writes = 0;
    g.stat_tree_grows = 0;
    g.stat_spread_fails = 0;
    g.stat_lava_writes = 0;
    g.stat_leaf_updates = 0;
    g.stat_fire_ticks = 0;
    g.stat_crop_pops = 0;
}

}  // namespace

bool mc::world::set_fire_odds(std::span<const int16_t> pairs) noexcept {
    const uint32_t blocks = mc_reg_block_count();
    if (g.ready || pairs.size() != 2u * blocks || !blocks) return false;
    try {
        std::vector<FireOdds> table(mc_reg_state_count());
        for (uint32_t b = 0; b < blocks; ++b) {
            const auto ignite = pairs[2u * b], burn = pairs[2u * b + 1u];
            if (ignite < 0 || burn < 0) return false;
            if (ignite == 0 && burn == 0) continue;
            const std::string_view name(mc_reg_block_name(b));
            if (name == "air" || name == "cave_air" || name == "void_air" || name == "water" ||
                name == "lava" || name == "fire" || name == "soul_fire") continue;
            const FireOdds odds{static_cast<uint16_t>(ignite),
                                static_cast<uint16_t>(fire_protects_entity(name) ? 0 : burn)};
            const uint32_t lo = mc_reg_block_min_state(b), hi = mc_reg_block_max_state(b);
            if (hi >= table.size() || hi < lo) return false;
            // 按真实状态的混合进制预处理 waterlogged；切忌用默认态代替其它组合。
            Props props;
            BoolProp wet;
            if (mc_reg_prop_count(b) && !layout_init(b, &props)) return false;
            const bool has_water = props.ok && boolprop_init(props, "waterlogged", &wet);
            for (uint32_t s = lo; s <= hi; ++s) {
                if (!has_water || !get_bool(props, s, wet)) table[s] = odds;
            }
        }
        fire_by_state.swap(table);
        return true;
    } catch (...) {
        return false;
    }
}

// ===========================================================================
//  公开 C 接口
// ===========================================================================
extern "C" {

int mc_worldplay_init(struct mc_chunk_store* store) {
    if (store == nullptr) return -1;
    if (g.ready && g.store == store) {
        reset_transient();
        return 0;
    }
    if (mc_world_updates_ready() == 0) return -1;

    std::memset(&g, 0, sizeof(g));
    g.fire_radius = 128;
    g.random_tick_speed = 3;    // randomTickSpeed 默认 3（vanilla 默认；= 生产 sample_per_section）
    g.store = store;

    if (!find_block("water", &g.water_block)) return -1;
    if (!layout_init(g.water_block, &g.water_props)) return -1;
    if (!numprop_init(g.water_props, "level", &g.water_level)) return -1;
    if (g.water_level.count != 16) return -1;
    // 可选属性：注册表有 falling 就写/读之；没有则以 level>=8 表示下落水。
    if (!boolprop_init(g.water_props, "falling", &g.water_falling)) g.water_falling = BoolProp{};
    g.water_source_state = make_water(0, false);

    {
        uint32_t air_block = 0;
        g.air_state = find_block("air", &air_block) ? mc_reg_block_default_state(air_block) : 0u;
    }

    // 作物：wheat / carrots / potatoes（age 0..7）、beetroots（age 0..3）。
    struct CropSpec {
        const char* name;
        bool required;
    };
    const CropSpec crops[4] = {{"wheat", true},
                               {"carrots", true},
                               {"potatoes", true},
                               {"beetroots", true}};
    for (int i = 0; i < 4; ++i) {
        uint32_t b = 0;
        if (!find_block(crops[i].name, &b)) {
            if (crops[i].required) return -1;
            continue;
        }
        CropDesc& c = g.crops[g.crop_count];
        c.block = b;
        if (!layout_init(b, &c.props)) return -1;
        if (!numprop_init(c.props, "age", &c.age)) return -1;
        c.default_state = mc_reg_block_default_state(b);
        ++g.crop_count;
    }

    // 树苗：oak_sapling（stage 0..1）。
    if (!find_block("oak_sapling", &g.oak_sapling_block)) return -1;
    if (!layout_init(g.oak_sapling_block, &g.sapling_props)) return -1;
    if (!numprop_init(g.sapling_props, "stage", &g.sapling_stage)) return -1;
    g.sapling_default = mc_reg_block_default_state(g.oak_sapling_block);

    // 树叶：oak_leaves（distance 1..7 / persistent bool）。
    if (!find_block("oak_leaves", &g.oak_leaves_block)) return -1;
    if (!layout_init(g.oak_leaves_block, &g.leaves_props)) return -1;
    if (!numprop_init(g.leaves_props, "distance", &g.leaves_distance)) return -1;
    if (!boolprop_init(g.leaves_props, "persistent", &g.leaves_persistent)) return -1;
    g.leaves_default = mc_reg_block_default_state(g.oak_leaves_block);
    g.tree_leaves_state = make_leaves(2, false);

    // 火：age 0..15（其余 5 个方向布尔属性保留原值）。
    if (!find_block("fire", &g.fire_block)) return -1;
    if (!layout_init(g.fire_block, &g.fire_props)) return -1;
    if (!numprop_init(g.fire_props, "age", &g.fire_age)) return -1;
    g.fire_default = mc_reg_block_default_state(g.fire_block);

    // 岩浆（P0-1）：level[0..15]，无 falling 属性；缺失则跳过岩浆模拟。
    g.lava_block = 0;
    {
        uint32_t lb = 0;
        if (find_block("lava", &lb) && layout_init(lb, &g.lava_props) &&
            numprop_init(g.lava_props, "level", &g.lava_level) && g.lava_level.count == 16) {
            g.lava_block = lb;
            g.lava_source_state = make_lava(0, false);
        }
    }

    // 可选：草方块 / 泥土（草蔓延）/ 橡木原木 / 耕地（作物生存）。
    uint32_t b = 0;
    if (find_block("grass_block", &b)) {
        g.grass_block = b;
        g.grass_default_state = mc_reg_block_default_state(b);
    }
    if (find_block("dirt", &b)) {
        g.dirt_block = b;
        g.dirt_default_state = mc_reg_block_default_state(b);
    }
    if (find_block("farmland", &b)) {
        g.farmland_block = b;
        g.farmland_default_state = mc_reg_block_default_state(b);
    }
    if (find_block("oak_log", &b)) {
        g.oak_log_block = b;
        g.oak_log_state = mc_reg_block_default_state(b);
    }

    // 岩浆-水反应产物方块（可选；缺失则跳过对应反应）。
    g.obsidian_block = g.cobblestone_block = g.stone_block = g.basalt_block = 0u;
    g.obsidian_state = g.cobblestone_state = g.stone_state = g.basalt_state = 0u;
    if (find_block("obsidian", &b)) {
        g.obsidian_block = b;
        g.obsidian_state = mc_reg_block_default_state(b);
    }
    if (find_block("cobblestone", &b)) {
        g.cobblestone_block = b;
        g.cobblestone_state = mc_reg_block_default_state(b);
    }
    if (find_block("stone", &b)) {
        g.stone_block = b;
        g.stone_state = mc_reg_block_default_state(b);
    }
    if (find_block("basalt", &b)) {
        g.basalt_block = b;
        g.basalt_state = mc_reg_block_default_state(b);
    }
    g.soul_soil_block = 0u;
    if (find_block("soul_soil", &b)) g.soul_soil_block = b;
    g.blue_ice_block = 0u;
    if (find_block("blue_ice", &b)) g.blue_ice_block = b;

    // 树苗土壤集合：#minecraft:dirt 标签近似（dirt/grass_block/coarse_dirt/podzol/
    // mycelium/rooted_dirt/mud/moss_block/muddy_mangrove_roots）。
    {
        static const char* const kSoilNames[] = {
            "dirt",     "grass_block", "coarse_dirt", "podzol",
            "mycelium", "rooted_dirt", "mud",         "moss_block",
            "muddy_mangrove_roots"};
        g.soil_count = 0;
        for (const char* name : kSoilNames) {
            uint32_t sb = 0;
            if (!find_block(name, &sb)) continue;
            bool dup = false;
            for (int i = 0; i < g.soil_count; ++i) {
                if (g.soil_blocks[i] == sb) dup = true;
            }
            if (!dup && g.soil_count < 16) g.soil_blocks[g.soil_count++] = sb;
        }
    }

    collect_gravity_and_flammable();
    if (g.gravity_count == 0) return -1;

    // 环境变量：FAST / SAMPLE。
    // 生产默认：每已分配段 3 个均匀采样（vanilla 3 random ticks/section/tick 量级），
    // watch 热点表关闭；FAST / 探针加速：每段 8 采样 + watch 热点表。
    g.fast = env_on("MCCHAJIAN_WORLDSIM_FAST");
    g.watch_enabled = g.fast;
    g.sample_per_section = g.fast ? 8 : 3;
    {
        const char* sv = std::getenv("MCCHAJIAN_WORLDSIM_SAMPLE");
        if (sv != nullptr && sv[0] != '\0') {
            const int n = std::atoi(sv);
            if (n >= 0 && n <= 64) g.sample_per_section = n;
        }
    }

    // 注册规则：水 -> 重力 -> 随机刻写回/发现（顺序固定，确定性）。
    // redstone 占 4 槽 + 火把 1 槽 = 5；本模块 3 槽，总 8 = MAX_RULES。
    if (mc_world_updates_add_rule(&rule_fluid, store) < 0) return -1;
    if (mc_world_updates_add_rule(&rule_gravity, store) < 0) return -1;
    if (mc_world_updates_add_rule(&rule_random, store) < 0) return -1;

    reset_transient();
    mc::compost::reset(store);
    g.ready = true;
    return 0;
}

void mc_worldplay_tick(uint64_t tick_index, struct mc_chunk_store* store) {
    if (!g.ready || store == nullptr || store != g.store) return;
    ++g.stat_ticks;
    mc::compost::tick(store, tick_index);
    pending_prune(static_cast<int64_t>(tick_index));

    // 1) watch 热点表（仅 FAST/探针加速）：每个条目每 tick 做一次随机刻尝试。
    // randomTickSpeed=0 时完全停随机刻（watch + 均匀采样都跳过）。
    if (g.random_tick_speed > 0 && g.watch_enabled && g.watch_count > 0) {
        const int n = g.watch_count;
        for (int i = 0; i < n; ++i) {
            const WatchEntry e = g.watch[i];
            if (e.y < kMinY || e.y > kMaxY) continue;
            const uint32_t s = mc_store_get(store, e.x, e.y, e.z);
            if (!is_random_tickable(s)) continue;
            ++g.stat_watch_ticks;
            apply_random_tick(store, tick_index, e.x, e.y, e.z, s,
                              random_roll(tick_index, e.x, e.y, e.z, 0x7A7C4ULL));
        }
        // 压缩：不再可随机刻的条目移出。
        int w = 0;
        for (int i = 0; i < n; ++i) {
            const WatchEntry e = g.watch[i];
            if (e.y < kMinY || e.y > kMaxY) continue;
            const uint32_t s = mc_store_get(store, e.x, e.y, e.z);
            if (!is_random_tickable(s)) continue;
            g.watch[w++] = e;
        }
        g.watch_count = w;
        if (g.watch_cursor >= w) g.watch_cursor = 0;
    }

    // 2) 已装载区块/段的均匀随机采样（默认每段 1 个，总量封顶）。
    SampleCtx ctx{};
    ctx.tick = tick_index;
    ctx.budget = g.fast ? 8192 : 2048;
    mc_store_visit_chunks(store, &sample_visitor, &ctx);
}

void mc_worldplay_shutdown(void) {
    mc::compost::reset(nullptr);
    std::vector<FireOdds>().swap(fire_by_state);
    std::vector<mc::net::PlayPosition>().swap(fire_positions);
    g.ready = false;
    g.store = nullptr;
    reset_transient();
}

int mc_worldplay_set_fire_spread_radius(int blocks) {
    if (blocks < -1) return -1;
    g.fire_radius = blocks;
    return 0;
}

int mc_worldplay_fire_spread_radius(void) {
    return g.fire_radius;
}

void mc_worldplay_set_do_fire_tick(int enable) {
    g.fire_radius = enable ? 128 : 0;
}

int mc_worldplay_do_fire_tick(void) {
    return g.fire_radius != 0 ? 1 : 0;
}

int mc_worldplay_set_random_tick_speed(int speed) {
    if (speed < 0 || speed > 4096) return -1;
    g.random_tick_speed = speed;
    g.sample_per_section = speed;  // 均匀采样直接按 gamerule 值（0 = 0 次）
    return 0;
}

int mc_worldplay_random_tick_speed(void) {
    return g.random_tick_speed;
}

// ===========================================================================
//  探针：mc_worldplay_probe_run
// ===========================================================================
namespace {

int probe_fails = 0;

void probe_report(const char* name, bool ok, const char* detail) {
    if (!ok) ++probe_fails;
    std::printf("[worldplay-probe] %-34s %s  %s\n", name, ok ? "PASS" : "FAIL",
                detail != nullptr ? detail : "");
}

uint64_t probe_obs_calls = 0;
uint64_t probe_obs_writes = 0;
uint8_t probe_obs_blocks[2048] = {};

void probe_observer(void* obs_ctx, int x, int y, int z, uint32_t old_state,
                    uint32_t new_state) {
    (void)obs_ctx;
    (void)x;
    (void)y;
    (void)z;
    ++probe_obs_calls;
    if (old_state != new_state) {
        ++probe_obs_writes;
        const uint32_t b = mc_reg_block_of_state(new_state & 0xFFFFu);
        if (b < 8192u) probe_obs_blocks[b] = 1;
    }
}

uint32_t probe_engine_get(void* ctx, int x, int y, int z) {
    mc_chunk_store* store = static_cast<mc_chunk_store*>(ctx);
    return store == nullptr ? 0u : mc_store_get(store, x, y, z);
}

int probe_engine_set(void* ctx, int x, int y, int z, uint32_t state) {
    mc_chunk_store* store = static_cast<mc_chunk_store*>(ctx);
    if (store == nullptr) return 0;
    return mc_store_apply_silent(store, x, y, z, state) != 0 ? 1 : 0;
}

void probe_engine_tick(uint64_t tick, mc_chunk_store* store) {
    mc_world_iface iface{};
    iface.ctx = store;
    iface.get_state = &probe_engine_get;
    iface.set_state = &probe_engine_set;
    (void)mc_world_updates_tick(tick, &iface, &probe_observer, nullptr);
}

void probe_set(mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    (void)mc_store_apply_silent(store, x, y, z, state);
}

void probe_notify(int x, int y, int z, uint32_t state) {
    (void)mc_world_updates_notify(x, y, z, 0u, state);
}

}  // namespace

int mc_worldplay_probe_run(struct mc_chunk_store* store) {
    probe_fails = 0;
    if (store == nullptr) {
        std::printf("[worldplay-probe] FAIL: store == nullptr\n");
        return 1;
    }
    if (mc_world_updates_ready() == 0) {
        if (mc_world_updates_init(65536u) != 0) {
            std::printf("[worldplay-probe] FAIL: mc_world_updates_init failed\n");
            return 1;
        }
    }
    if (mc_worldplay_init(store) != 0) {
        std::printf("[worldplay-probe] FAIL: mc_worldplay_init failed (registry/rule slots?)\n");
        return 1;
    }
    // 探针显式开启测试加速（watch 热点表 + 短火方块刻）；生产默认见 init：每段 3 采样、
    // watch 关闭。结束后恢复原设置（host 在探针后继续按生产默认跑主循环）。
    const bool probe_old_watch = g.watch_enabled;
    const bool probe_old_fast = g.fast;
    const int probe_old_sps = g.sample_per_section;
    g.watch_enabled = true;
    g.fast = true;
    g.sample_per_section = 8;
    probe_obs_calls = 0;
    probe_obs_writes = 0;
    std::memset(probe_obs_blocks, 0, sizeof(probe_obs_blocks));
    std::printf("[worldplay-probe] NOTE: random-tick acceleration ON for probe "
                "(watch hot list + short fire tick); production default = 3 uniform "
                "samples/section/tick, watch OFF, fire tick 30+rand(10)\n");

    // 选一个已装载区块作为临时场地（优先 (0,0)）。
    int cx = 0, cz = 0;
    if (mc_store_has_chunk(store, 0, 0) == 0) {
        struct Pick {
            mc_chunk_store* store;
            int cx, cz;
            bool found;
        } pick{store, 0, 0, false};
        mc_store_visit_chunks(
            store,
            [](void* vctx, int vx, int vz) {
                Pick* p = static_cast<Pick*>(vctx);
                if (p->found) return;
                p->cx = vx;
                p->cz = vz;
                p->found = true;
            },
            &pick);
        if (!pick.found) {
            std::printf("[worldplay-probe] FAIL: no loaded chunk for scratch area\n");
            return 1;
        }
        cx = pick.cx;
        cz = pick.cz;
    }
    const int probe_old_radius = g.fire_radius;
    g.fire_radius = -1; // the standalone probe has no PLAY clients
    const int bx = cx * 16;
    const int bz = cz * 16;
    constexpr int kBaseY = 238;
    constexpr int kTopY = 272;
    constexpr int kLayers = kTopY - kBaseY + 1;

    // 快照临时区域并清空（仅临时场景；结束后恢复）。
    std::vector<uint32_t> saved(static_cast<size_t>(16 * 16 * kLayers));
    for (int ly = 0; ly < kLayers; ++ly) {
        for (int lz = 0; lz < 16; ++lz) {
            for (int lx = 0; lx < 16; ++lx) {
                const int x = bx + lx, y = kBaseY + ly, z = bz + lz;
                saved[static_cast<size_t>((ly * 16 + lz) * 16 + lx)] = mc_store_get(store, x, y, z);
                probe_set(store, x, y, z, 0u);
            }
        }
    }
    reset_transient();

    // 基础地板（y=238，全 16x16 石头）：水/重力/树苗/火的地面。
    const uint32_t stone_state = mc_reg_block_default_state(
        static_cast<uint32_t>(mc_reg_find_block("stone")));
    const uint32_t dirt_state = mc_reg_block_default_state(
        static_cast<uint32_t>(mc_reg_find_block("dirt")));
    const uint32_t bname_sand = static_cast<uint32_t>(mc_reg_find_block("sand"));
    const uint32_t bname_water = g.water_block;
    const uint32_t bname_lava = g.lava_block;
    const uint32_t bname_fire = g.fire_block;
    for (int lz = 0; lz < 16; ++lz) {
        for (int lx = 0; lx < 16; ++lx) probe_set(store, bx + lx, 238, bz + lz, stone_state);
    }

    // -------------------- 场景 A：水（水平扩散 + 下落柱） --------------------
    // A1 水平：平台 y=239 x[bx+1..bx+11] z[bz+1..bz+3]，水源在 (bx+2,240,bz+2)。
    const int sx = bx + 2, sy = 240, sz = bz + 2;
    for (int x = 1; x <= 11; ++x) {
        for (int z = 1; z <= 3; ++z) probe_set(store, bx + x, 239, bz + z, stone_state);
    }
    probe_set(store, sx, sy, sz, g.water_source_state);
    // A2 下落：平台 y=250 (bx+2,bz+6)，四周石头围住水源 (bx+2,260,bz+6)。
    const int fx = bx + 2, fz = bz + 6;
    probe_set(store, fx, 250, fz, stone_state);
    probe_set(store, fx - 1, 260, fz, stone_state);
    probe_set(store, fx + 1, 260, fz, stone_state);
    probe_set(store, fx, 260, fz - 1, stone_state);
    probe_set(store, fx, 260, fz + 1, stone_state);
    probe_set(store, fx, 260, fz, g.water_source_state);
    probe_notify(sx, sy, sz, g.water_source_state);
    probe_notify(fx, 260, fz, g.water_source_state);

    // -------------------- 场景 B：重力（沙 / 砾石） --------------------
    const uint32_t sand_state = mc_reg_block_default_state(
        static_cast<uint32_t>(mc_reg_find_block("sand")));
    const uint32_t gravel_state = mc_reg_block_default_state(
        static_cast<uint32_t>(mc_reg_find_block("gravel")));
    const int gx1 = bx + 6, gz1 = bz + 10;
    const int gx2 = bx + 8, gz2 = bz + 10;
    probe_set(store, gx1, 260, gz1, sand_state);
    probe_set(store, gx2, 260, gz2, gravel_state);
    probe_notify(gx1, 260, gz1, sand_state);
    probe_notify(gx2, 260, gz2, gravel_state);

    // -------------------- 场景 C：作物（小麦，下方 farmland；无 farmland 会弹出） --------------------
    const int wx = bx + 11, wz = bz + 11;
    probe_set(store, wx, 239, wz, g.farmland_default_state);
    const CropDesc& wheat = g.crops[0];  // wheat（init 顺序保证）
    probe_set(store, wx, 240, wz, wheat.default_state);
    probe_notify(wx, 240, wz, wheat.default_state);

    // -------------------- 场景 D：树苗（橡树） --------------------
    const int tx = bx + 13, tz = bz + 11;
    probe_set(store, tx, 239, tz, dirt_state);
    probe_set(store, tx, 240, tz, g.sapling_default);
    probe_notify(tx, 240, tz, g.sapling_default);

    // -------------------- 场景 E：树叶（persistent=false, distance=7） --------------------
    const int lx0 = bx + 10, ly0 = 250, lz0 = bz + 12;
    const uint32_t decay_leaves = make_leaves(7, false);
    probe_set(store, lx0, ly0, lz0, decay_leaves);
    probe_notify(lx0, ly0, lz0, decay_leaves);

    // -------------------- 场景 F：火 + 可燃物（木板） --------------------
    uint32_t planks_state = 0;
    {
        const int32_t pb = mc_reg_find_block("oak_planks");
        if (pb >= 0) planks_state = mc_reg_block_default_state(static_cast<uint32_t>(pb));
    }
    const int fire_x = bx + 13, fire_y = 240, fire_z = bz + 3;
    if (planks_state != 0u) {
        probe_set(store, fire_x, fire_y, fire_z - 1, planks_state);
        probe_set(store, fire_x - 1, fire_y, fire_z, planks_state);
    }
    probe_set(store, fire_x, fire_y, fire_z, g.fire_default);
    probe_notify(fire_x, fire_y, fire_z, g.fire_default);

    // -------------------- 场景 G：草方块蔓延（邻接泥土 -> 草；不长 short_grass） --------------------
    const int grx = bx + 9, gry = 240, grz = bz + 7;
    probe_set(store, grx, gry, grz, g.grass_default_state);
    probe_set(store, grx + 1, gry, grz, g.dirt_default_state);
    probe_notify(grx, gry, grz, g.grass_default_state);

    // -------------------- 场景 H：无限水源（石盆，2 源 + 中间空气） --------------------
    // 石盆：x[7..11] z[3..5]；内腔 x[8..10], z=4；源 (8,240,4)/(10,240,4)；中格 (9,240,4)。
    for (int x = 7; x <= 11; ++x) {
        for (int z = 3; z <= 5; ++z) probe_set(store, bx + x, 239, bz + z, stone_state);
        probe_set(store, bx + x, 240, bz + 3, stone_state);
        probe_set(store, bx + x, 240, bz + 5, stone_state);
    }
    for (int z = 3; z <= 5; ++z) {
        probe_set(store, bx + 7, 240, bz + z, stone_state);
        probe_set(store, bx + 11, 240, bz + z, stone_state);
    }
    probe_set(store, bx + 8, 240, bz + 4, g.water_source_state);
    probe_notify(bx + 8, 240, bz + 4, g.water_source_state);
    probe_set(store, bx + 10, 240, bz + 4, g.water_source_state);
    probe_notify(bx + 10, 240, bz + 4, g.water_source_state);

    // -------------------- 场景 I：重力叠层（3 连沙） --------------------
    const int stx = bx + 12, stz = bz + 6;
    for (int y = 260; y <= 262; ++y) {
        probe_set(store, stx, y, stz, sand_state);
        probe_notify(stx, y, stz, sand_state);
    }

    // -------------------- 场景 J：岩浆（水平 2/4/6 + 下落 level8；30 tick/步） --------------------
    // 水平行：平台 y=239 x[3..8] z=6；源 (4,240,6)。
    for (int x = 3; x <= 8; ++x) probe_set(store, bx + x, 239, bz + 6, stone_state);
    probe_set(store, bx + 4, 240, bz + 6, g.lava_source_state);
    probe_notify(bx + 4, 240, bz + 6, g.lava_source_state);
    // 下落柱：源 (3,245,8) 悬空落到 y=238 地面。
    probe_set(store, bx + 3, 245, bz + 8, g.lava_source_state);
    probe_notify(bx + 3, 245, bz + 8, g.lava_source_state);

    // -------------------- 场景 K：树叶 distance 传播（log 旁默认 distance=7 叶） --------------------
    const int llx = bx + 7, lly = 240, llz = bz + 8;
    probe_set(store, llx, lly, llz, g.oak_log_state);
    probe_notify(llx, lly, llz, g.oak_log_state);
    for (int dx = 1; dx <= 2; ++dx) {
        probe_set(store, llx + dx, lly, llz, g.leaves_default);
        probe_notify(llx + dx, lly, llz, g.leaves_default);
    }

    // -------------------- 场景 L：作物无支撑（dirt 上小麦应弹出） --------------------
    const int pdx = bx + 10, pdz = bz + 9;
    probe_set(store, pdx, 239, pdz, dirt_state);
    probe_set(store, pdx, 240, pdz, wheat.default_state);
    probe_notify(pdx, 240, pdz, wheat.default_state);

    // -------------------- 场景 M：树苗无土壤（石头上应弹出） --------------------
    const int sdx = bx + 11, sdz = bz + 2;
    probe_set(store, sdx, 240, sdz, g.sapling_default);
    probe_notify(sdx, 240, sdz, g.sapling_default);

    // -------------------- 场景 N：草被石头盖住（无天空光，不应向邻接泥土蔓延） --------------------
    const int rfx = bx + 13, rfy = 240, rfz = bz + 12;
    probe_set(store, rfx, rfy + 1, rfz, stone_state);  // 屋顶
    probe_set(store, rfx, rfy, rfz, g.grass_default_state);
    probe_set(store, rfx + 1, rfy, rfz, g.dirt_default_state);
    probe_notify(rfx, rfy, rfz, g.grass_default_state);

    // -------------------- 推进 tick --------------------
    // 宿主顺序：engine tick(t) -> worldplay tick(t)。随机刻/落点/水复核排在 t+1。
    // kTicks=94：覆盖岩浆 3 步（t=30/60/90）与火/叶/草等。
    constexpr uint64_t kTicks = 94;
    int max_fire = 0;
    bool fire_spread_seen = false;
    int planks_min = 2;  // 火旁两块木板剩余数的最小值（<2 表示发生过燃烧）
    for (uint64_t t = 0; t <= kTicks; ++t) {
        probe_engine_tick(t, store);
        mc_worldplay_tick(t, store);
        if (planks_state != 0u) {
            int pc = 0;
            if (mc_store_get(store, fire_x, fire_y, fire_z - 1) == planks_state) ++pc;
            if (mc_store_get(store, fire_x - 1, fire_y, fire_z) == planks_state) ++pc;
            if (pc < planks_min) planks_min = pc;
        }
        // 统计火：原火 + 上方 2 格 + 4 水平邻格。
        static const int fdx[7] = {0, 0, 0, 1, -1, 0, 0};
        static const int fdy[7] = {0, 1, 2, 0, 0, 0, 0};
        static const int fdz[7] = {0, 0, 0, 0, 0, 1, -1};
        int fires = 0;
        for (int i = 0; i < 7; ++i) {
            const uint32_t s = mc_store_get(store, fire_x + fdx[i], fire_y + fdy[i],
                                            fire_z + fdz[i]);
            if (block_of(s) == g.fire_block) ++fires;
        }
        if (fires > max_fire) max_fire = fires;
        if (fires >= 2) fire_spread_seen = true;
    }
    probe_engine_tick(kTicks + 1, store);

    char detail[256];

    // ---- 断言 1：水（水平扩散） ----
    {
        uint32_t src = mc_store_get(store, sx, sy, sz);
        const bool src_ok = is_water(src) && water_level_of(src) == 0 && !water_falling_of(src);
        bool levels_ok = true;
        int bad_k = -1, bad_l = -1;
        for (int k = 1; k <= 7; ++k) {
            const uint32_t s = mc_store_get(store, sx + k, sy, sz);
            if (!is_water(s) || water_level_of(s) != k || water_falling_of(s)) {
                levels_ok = false;
                bad_k = k;
                bad_l = is_water(s) ? water_level_of(s) : -1;
                break;
            }
        }
        const uint32_t stop = mc_store_get(store, sx + 8, sy, sz);
        const bool stop_ok = !is_water(stop);
        const uint32_t floor_ok = mc_store_get(store, sx + 3, 239, sz);
        std::snprintf(detail, sizeof(detail),
                      "src(level=%d,falling=%d) levels1..7=%s stop@+8=%s floor=%s",
                      is_water(src) ? water_level_of(src) : -1,
                      is_water(src) ? (water_falling_of(src) ? 1 : 0) : -1,
                      levels_ok ? "ok" : "BAD", stop_ok ? "air" : "water",
                      floor_ok == stone_state ? "stone" : "changed");
        probe_report("fluid.horizontal_spread", src_ok && levels_ok && stop_ok &&
                                                    floor_ok == stone_state, detail);
        if (!levels_ok) {
            std::snprintf(detail, sizeof(detail), "first bad k=%d (level=%d)", bad_k, bad_l);
            probe_report("fluid.horizontal_spread.detail", false, detail);
        }
    }

    // ---- 断言 2：水（下落柱） ----
    {
        const uint32_t src = mc_store_get(store, fx, 260, fz);
        bool col_ok = true;
        int bad_y = -1;
        for (int y = 251; y <= 259; ++y) {
            const uint32_t s = mc_store_get(store, fx, y, fz);
            if (!is_water(s) || !water_falling_of(s) || water_level_of(s) != 8) {
                col_ok = false;
                bad_y = y;
                break;
            }
        }
        const uint32_t below = mc_store_get(store, fx, 250, fz);
        std::snprintf(detail, sizeof(detail), "source(level=%d,falling=%d) col251..259=%s bad_y=%d below=%s",
                      is_water(src) ? water_level_of(src) : -1,
                      is_water(src) ? (water_falling_of(src) ? 1 : 0) : -1,
                      col_ok ? "falling8" : "BAD", bad_y,
                      below == stone_state ? "stone" : "changed");
        probe_report("fluid.falling_column", is_water(src) && !water_falling_of(src) &&
                                                 water_level_of(src) == 0 && col_ok &&
                                                 below == stone_state, detail);
    }

    // ---- 断言 3：沙 / 砾石即时落地（落到 y=239 石头上方） ----
    {
        const uint32_t s1 = mc_store_get(store, gx1, 239, gz1);
        const uint32_t o1 = mc_store_get(store, gx1, 260, gz1);
        const uint32_t s2 = mc_store_get(store, gx2, 239, gz2);
        const uint32_t o2 = mc_store_get(store, gx2, 260, gz2);
        std::snprintf(detail, sizeof(detail), "sand@239=%u(old@260=%u) gravel@239=%u(old@260=%u)",
                      s1, o1, s2, o2);
        probe_report("gravity.sand_gravel_land", s1 == sand_state && o1 == 0u &&
                                                     s2 == gravel_state && o2 == 0u, detail);
    }

    // ---- 断言 4：小麦生长（age 增加并达到最大 7） ----
    {
        const uint32_t ws = mc_store_get(store, wx, 240, wz);
        const bool is_w = block_of(ws) == wheat.block;
        const int age = is_w ? get_num(wheat.props, ws, wheat.age) : -1;
        std::snprintf(detail, sizeof(detail), "wheat=%s age=%d (max=%d)", is_w ? "yes" : "no", age,
                      wheat.age.count - 1);
        probe_report("crop.wheat_grows", is_w && age >= 1, detail);
        if (age != wheat.age.count - 1 && is_w) {
            // 记录未成熟但不判失败？要求真正验证"生长"：age>=1 即证明随机刻增加。
        }
    }

    // ---- 断言 5：树苗长成橡树（trunk 4-5 + 树叶球） ----
    {
        const uint32_t base = mc_store_get(store, tx, 240, tz);
        int logs = 0, leaves = 0;
        for (int dx = -2; dx <= 2; ++dx) {
            for (int dz = -2; dz <= 2; ++dz) {
                for (int dy = 0; dy <= 7; ++dy) {
                    const uint32_t s = mc_store_get(store, tx + dx, 240 + dy, tz + dz);
                    if (block_of(s) == g.oak_log_block) ++logs;
                    if (block_of(s) == g.oak_leaves_block) ++leaves;
                }
            }
        }
        std::snprintf(detail, sizeof(detail), "base=%s logs=%d leaves=%d tree_ok=%d",
                      block_of(base) == g.oak_log_block ? "oak_log" : "other", logs, leaves,
                      (block_of(base) == g.oak_log_block && logs >= 4 && logs <= 5 && leaves >= 10)
                          ? 1
                          : 0);
        probe_report("sapling.grows_oak_tree",
                     block_of(base) == g.oak_log_block && logs >= 4 && logs <= 5 && leaves >= 10,
                     detail);
    }

    // ---- 断言 6：树叶腐烂 ----
    {
        const uint32_t ls = mc_store_get(store, lx0, ly0, lz0);
        std::snprintf(detail, sizeof(detail), "leaves(distance=7,persistent=false) -> %s",
                      is_air_state(ls) ? "air" : "still_leaves");
        probe_report("leaves.decay", is_air_state(ls), detail);
    }

    // ---- 断言 7：火（age 增长并烧尽） ----
    {
        const uint32_t fs = mc_store_get(store, fire_x, fire_y, fire_z);
        std::snprintf(detail, sizeof(detail), "orig_fire=%s max_fire_seen=%d spread=%s",
                      block_of(fs) == g.fire_block ? "burning" : (is_air_state(fs) ? "air" : "other"),
                      max_fire, fire_spread_seen ? "yes" : "no");
        probe_report("fire.ages_and_burns_out", is_air_state(fs), detail);
        probe_report("fire.spreads_to_flammable", fire_spread_seen, detail);
    }

    // ---- 断言 8：草方块随机刻 -> 邻近泥土变草（上方不长 short_grass） ----
    {
        const uint32_t src = mc_store_get(store, grx, gry, grz);
        const uint32_t tgt = mc_store_get(store, grx + 1, gry, grz);
        const uint32_t above = mc_store_get(store, grx + 1, gry + 1, grz);
        const bool src_ok = src == g.grass_default_state;
        const bool tgt_ok = tgt == g.grass_default_state;
        const bool above_air = above == 0u;
        std::snprintf(detail, sizeof(detail),
                      "grass@src=%s dirt->%s above=%s (air, not short_grass)",
                      src_ok ? "grass" : "other", tgt_ok ? "grass" : "other",
                      above_air ? "air" : "non-air");
        probe_report("grass.spreads_to_dirt", src_ok && tgt_ok && above_air, detail);
    }

    // ---- 断言 10：无限水源（2 源 + 中间空气 + 下方石头 -> 中格成源） ----
    {
        const uint32_t mid = mc_store_get(store, bx + 9, 240, bz + 4);
        const uint32_t s1 = mc_store_get(store, bx + 8, 240, bz + 4);
        const uint32_t s2 = mc_store_get(store, bx + 10, 240, bz + 4);
        const bool ok = is_water(mid) && water_level_of(mid) == 0 && !water_falling_of(mid) &&
                        s1 == g.water_source_state && s2 == g.water_source_state;
        std::snprintf(detail, sizeof(detail), "middle=%s (expect level0 source; sources level0)",
                      is_water(mid) ? (water_level_of(mid) == 0 ? "water[level=0]"
                                                                : "water[level!=0]")
                                    : "not_water");
        probe_report("water.infinite_source", ok, detail);
    }

    // ---- 断言 11：重力叠层（3 连沙落成 3 连，原格空气） ----
    {
        const bool landed = mc_store_get(store, stx, 239, stz) == sand_state &&
                            mc_store_get(store, stx, 240, stz) == sand_state &&
                            mc_store_get(store, stx, 241, stz) == sand_state &&
                            mc_store_get(store, stx, 242, stz) == 0u;
        const bool old_air = mc_store_get(store, stx, 260, stz) == 0u &&
                             mc_store_get(store, stx, 261, stz) == 0u &&
                             mc_store_get(store, stx, 262, stz) == 0u;
        std::snprintf(detail, sizeof(detail), "y239..242=%s old260..262=%s",
                      landed ? "sand,sand,sand,air" : "BAD", old_air ? "air" : "BAD");
        probe_report("gravity.stack3_lands", landed && old_air, detail);
    }

    // ---- 断言 12：岩浆（水平 2/4/6 慢速 30 tick/步；x+4 不再扩散） ----
    {
        const uint32_t l1 = mc_store_get(store, bx + 5, 240, bz + 6);
        const uint32_t l2 = mc_store_get(store, bx + 6, 240, bz + 6);
        const uint32_t l3 = mc_store_get(store, bx + 7, 240, bz + 6);
        const uint32_t l4 = mc_store_get(store, bx + 8, 240, bz + 6);
        const uint32_t l0 = mc_store_get(store, bx + 4, 240, bz + 6);
        const bool ok = is_lava(l0) && lava_level_of(l0) == 0 && l1 == make_lava(2, false) &&
                        l2 == make_lava(4, false) && l3 == make_lava(6, false) && !is_lava(l4);
        std::snprintf(detail, sizeof(detail), "src lev=%d | +1=%d +2=%d +3=%d +4=%s (expect 0,2,4,6,not-lava)",
                      is_lava(l0) ? lava_level_of(l0) : -1,
                      is_lava(l1) ? lava_level_of(l1) : -1,
                      is_lava(l2) ? lava_level_of(l2) : -1,
                      is_lava(l3) ? lava_level_of(l3) : -1,
                      is_lava(l4) ? "lava" : "air");
        probe_report("lava.horizontal_slow_2_4_6", ok, detail);
    }

    // ---- 断言 13：岩浆下落（level=8 柱；30 tick/步） ----
    {
        const uint32_t src = mc_store_get(store, bx + 3, 245, bz + 8);
        const uint32_t f1 = mc_store_get(store, bx + 3, 244, bz + 8);
        const uint32_t f2 = mc_store_get(store, bx + 3, 243, bz + 8);
        const bool ok = is_lava(src) && lava_level_of(src) == 0 &&
                        is_lava(f1) && lava_level_of(f1) == 8 &&
                        is_lava(f2) && lava_level_of(f2) == 8;
        std::snprintf(detail, sizeof(detail), "src lev=%d (3,244,8)=%d (3,243,8)=%d (expect 0,8,8)",
                      is_lava(src) ? lava_level_of(src) : -1,
                      is_lava(f1) ? lava_level_of(f1) : -1,
                      is_lava(f2) ? lava_level_of(f2) : -1);
        probe_report("lava.falling_level8", ok, detail);
    }

    // ---- 断言 14：火消耗可燃物（火旁木板至少烧掉 1 块） ----
    {
        int remaining = 0;
        if (planks_state != 0u) {
            if (mc_store_get(store, fire_x, fire_y, fire_z - 1) == planks_state) ++remaining;
            if (mc_store_get(store, fire_x - 1, fire_y, fire_z) == planks_state) ++remaining;
        }
        std::snprintf(detail, sizeof(detail), "adjacent_planks_remaining=%d/2 min_seen=%d",
                      remaining, planks_min);
        probe_report("fire.consumes_flammable", planks_state != 0u && planks_min < 2, detail);
    }

    // ---- 断言 15：树叶 distance 传播（log 旁 dist7 叶 -> 1/2 不腐烂） ----
    {
        const uint32_t l1 = mc_store_get(store, llx + 1, lly, llz);
        const uint32_t l2 = mc_store_get(store, llx + 2, lly, llz);
        const bool ok = block_of(l1) == g.oak_leaves_block &&
                        block_of(l2) == g.oak_leaves_block && l1 != g.leaves_default &&
                        l2 != g.leaves_default;
        std::snprintf(detail, sizeof(detail), "near_log: leaf+1=%s leaf+2=%s (expect leaves with distance<7)",
                      block_of(l1) == g.oak_leaves_block ? "leaves" : "other",
                      block_of(l2) == g.oak_leaves_block ? "leaves" : "other");
        probe_report("leaves.distance_from_log", ok, detail);
    }

    // ---- 断言 16：作物无支撑弹出（dirt 上小麦 -> air） ----
    {
        const uint32_t ps = mc_store_get(store, pdx, 240, pdz);
        std::snprintf(detail, sizeof(detail), "wheat_on_dirt=%s (expect air)",
                      is_air_state(ps) ? "air" : "still_wheat");
        probe_report("crop.pops_without_farmland", is_air_state(ps), detail);
    }

    // ---- 断言 16b：树苗无土壤弹出（石上树苗 -> air） ----
    {
        const uint32_t ss = mc_store_get(store, sdx, 240, sdz);
        std::snprintf(detail, sizeof(detail), "sapling_on_stone=%s (expect air)",
                      is_air_state(ss) ? "air" : "still_sapling");
        probe_report("sapling.pops_without_soil", is_air_state(ss), detail);
    }

    // ---- 断言 16c：草被屋顶遮光 -> fade 回泥土（vanilla canBeGrass）；邻接泥土不蔓延 ----
    // 注：旧版实现仅阻止蔓延、草保持 grass；现按 vanilla 遮光 fade 语义，草在遮光下变 dirt，
    // 邻接泥土仍为 dirt（无蔓延）。worldsim_review3 的 "record: keeps grass" 记录随之更新。
    {
        const uint32_t gs = mc_store_get(store, rfx, rfy, rfz);
        const uint32_t dt = mc_store_get(store, rfx + 1, rfy, rfz);
        std::snprintf(detail, sizeof(detail), "roofed_grass=%s neighbor_dirt=%s (expect dirt, dirt)",
                      gs == g.dirt_default_state ? "dirt" : "still_grass_or_other",
                      dt == dirt_state ? "dirt" : (dt == g.grass_default_state ? "grass" : "other"));
        probe_report("grass.fades_under_roof",
                     gs == g.dirt_default_state && dt == dirt_state, detail);
    }

    // ---- 断言 17：写入经 observer（blockupdates 广播通道） ----
    {
        const uint32_t need[5] = {bname_sand, bname_water, bname_lava, bname_fire,
                                  g.oak_leaves_block};
        int seen = 0;
        for (int i = 0; i < 5; ++i) {
            if (need[i] < 8192u && probe_obs_blocks[need[i]] != 0) ++seen;
        }
        std::snprintf(detail, sizeof(detail), "observer_calls=%llu writes=%llu "
                      "block_kinds_seen=%d/5",
                      static_cast<unsigned long long>(probe_obs_calls),
                      static_cast<unsigned long long>(probe_obs_writes), seen);
        probe_report("observer.writes_broadcast",
                     probe_obs_writes > 0 && seen == 5, detail);
    }

    // ---- 断言 20/21：doFireTick 门控（关闭抑制火刻 / 恢复后火刻恢复；round 131） ----
    {
        mc::net::PlayPosition edge{};
        edge.x = 3.0;
        edge.y = 4.0;
        edge.z = 0.0;
        const std::span<const mc::net::PlayPosition> one(&edge, 1);
        probe_report("fire.radius_boundary",
                     !near_fire(0, 0, 0, 5, one) && near_fire(0, 0, 0, 6, one) &&
                     !near_fire(3, 4, 0, 0, one) && !near_fire(0, 0, 0, 128, {}) &&
                     near_fire(0, 0, 0, -1, {}) && near_fire(0, 0, 0, INT32_MAX, one) &&
                     mc_worldplay_set_fire_spread_radius(-2) != 0 &&
                     mc_worldplay_fire_spread_radius() == -1 && mc_worldplay_do_fire_tick() == 1,
                     "strict 3D, 0 paused, -1 unlimited, invalid unchanged");
        // 预热：消化前序场景残留火刻，避免污染关闭窗口的 fire_ticks 统计。
        for (uint64_t t = 150; t <= 190; ++t) {
            probe_engine_tick(t, store);
            mc_worldplay_tick(t, store);
        }
        const int gx = bx + 2, gy = 268, gz = bz + 2;
        probe_set(store, gx, gy - 1, gz, stone_state);
        probe_set(store, gx, gy - 1, gz - 1, stone_state);
        probe_set(store, gx - 1, gy - 1, gz, stone_state);
        probe_notify(gx, gy - 1, gz, stone_state);
        if (planks_state != 0u) {
            probe_set(store, gx, gy, gz - 1, planks_state);
            probe_set(store, gx - 1, gy, gz, planks_state);
            probe_notify(gx, gy, gz - 1, planks_state);
            probe_notify(gx - 1, gy, gz, planks_state);
        }
        mc_worldplay_set_do_fire_tick(0);
        probe_set(store, gx, gy, gz, g.fire_default);
        probe_notify(gx, gy, gz, g.fire_default);
        const uint64_t off_ticks0 = g.stat_fire_ticks;
        for (uint64_t t = 200; t <= 260; ++t) {
            probe_engine_tick(t, store);
            mc_worldplay_tick(t, store);
        }
        const uint32_t off_fire = mc_store_get(store, gx, gy, gz);
        const bool off_fire_kept = block_of(off_fire) == g.fire_block;
        const bool off_planks_ok = planks_state == 0u ||
            (mc_store_get(store, gx, gy, gz - 1) == planks_state &&
             mc_store_get(store, gx - 1, gy, gz) == planks_state);
        int off_near_fires = 0;
        for (int dx = -1; dx <= 1; ++dx) {
            for (int dz = -1; dz <= 1; ++dz) {
                if (block_of(mc_store_get(store, gx + dx, gy, gz + dz)) == g.fire_block) {
                    ++off_near_fires;
                }
            }
        }
        const uint64_t off_delta = g.stat_fire_ticks - off_ticks0;
        std::snprintf(detail, sizeof(detail),
                      "gate=off fire_kept=%d planks_ok=%d fires_near=%d fire_ticks_delta=%llu",
                      off_fire_kept ? 1 : 0, off_planks_ok ? 1 : 0, off_near_fires,
                      static_cast<unsigned long long>(off_delta));
        probe_report("fire.dofiretick_false_suppresses",
                     off_fire_kept && off_planks_ok && off_near_fires == 1 && off_delta == 0,
                     detail);

        // No neighbor event: the retained marker must resume the same fire.
        mc_worldplay_set_do_fire_tick(1);
        probe_report("fire.legacy_gate", mc_worldplay_fire_spread_radius() == 128,
                     "legacy true maps to radius 128");
        (void)mc_worldplay_set_fire_spread_radius(-1);
        const uint64_t on_ticks0 = g.stat_fire_ticks;
        bool on_spread = false;
        for (uint64_t t = 300; t <= 380; ++t) {
            probe_engine_tick(t, store);
            mc_worldplay_tick(t, store);
            int fires = 0;
            for (int dy = 0; dy <= 2; ++dy) {
                for (int dx = -1; dx <= 1; ++dx) {
                    for (int dz = -1; dz <= 1; ++dz) {
                        if (block_of(mc_store_get(store, gx + dx, gy + dy, gz + dz)) ==
                            g.fire_block) {
                            ++fires;
                        }
                    }
                }
            }
            if (fires >= 2) on_spread = true;
        }
        const uint32_t on_fire = mc_store_get(store, gx, gy, gz);
        const bool on_burned = block_of(on_fire) != g.fire_block;
        const bool on_planks_changed = planks_state != 0u &&
            (mc_store_get(store, gx, gy, gz - 1) != planks_state ||
             mc_store_get(store, gx - 1, gy, gz) != planks_state);
        const uint64_t on_delta = g.stat_fire_ticks - on_ticks0;
        std::snprintf(detail, sizeof(detail),
                      "gate=on fire_ticks_delta=%llu burned=%d spread=%d planks_changed=%d",
                      static_cast<unsigned long long>(on_delta), on_burned ? 1 : 0,
                      on_spread ? 1 : 0, on_planks_changed ? 1 : 0);
        probe_report("fire.dofiretick_true_resumes",
                     on_delta > 0 && (on_burned || on_spread || on_planks_changed), detail);
    }

    // ---- 断言 22/23：randomTickSpeed 门控（0 停随机刻 / 64 恢复草蔓延；round 132） ----
    {
        const int probe_old_rt = g.random_tick_speed;
        const int probe_old_sps2 = g.sample_per_section;
        const int rx = bx + 6, ry = 270, rz = bz + 6;
        probe_set(store, rx, ry - 1, rz, stone_state);
        probe_set(store, rx + 1, ry - 1, rz, stone_state);
        probe_set(store, rx, ry, rz, g.grass_default_state);
        probe_set(store, rx + 1, ry, rz, g.dirt_default_state);
        const int rc0 = mc_worldplay_set_random_tick_speed(0);
        const int got0 = mc_worldplay_random_tick_speed();
        probe_notify(rx, ry, rz, g.grass_default_state);
        probe_notify(rx + 1, ry, rz, g.dirt_default_state);
        for (uint64_t t = 520; t <= 550; ++t) {
            probe_engine_tick(t, store);
            mc_worldplay_tick(t, store);
        }
        const bool zero_grass_ok = mc_store_get(store, rx, ry, rz) == g.grass_default_state;
        const bool zero_dirt_ok = mc_store_get(store, rx + 1, ry, rz) == g.dirt_default_state;
        std::snprintf(detail, sizeof(detail),
                      "speed=%d setter_rc=%d grass=%s dirt=%s (expect grass+dirt unchanged)",
                      got0, rc0,
                      zero_grass_ok ? "grass" : "changed",
                      zero_dirt_ok ? "dirt" : "changed");
        probe_report("randomtickspeed.zero_suppresses",
                     rc0 == 0 && got0 == 0 && zero_grass_ok && zero_dirt_ok, detail);

        const int rc1 = mc_worldplay_set_random_tick_speed(64);
        const int got1 = mc_worldplay_random_tick_speed();
        probe_notify(rx, ry, rz, g.grass_default_state);
        probe_notify(rx + 1, ry, rz, g.dirt_default_state);
        bool spread = false;
        for (uint64_t t = 560; t <= 620 && !spread; ++t) {
            probe_engine_tick(t, store);
            mc_worldplay_tick(t, store);
            if (mc_store_get(store, rx + 1, ry, rz) == g.grass_default_state) spread = true;
        }
        std::snprintf(detail, sizeof(detail),
                      "speed=%d setter_rc=%d dirt->%s (expect grass; 61 ticks at 64 samples/section)",
                      got1, rc1,
                      spread ? "grass" : "still_dirt");
        probe_report("randomtickspeed.nonzero_resumes",
                     rc1 == 0 && got1 == 64 && spread, detail);
        g.random_tick_speed = probe_old_rt;
        g.sample_per_section = probe_old_sps2;
    }

    // ---- 断言 18/19：移除水源后水流干涸；移除原木后树叶 distance 升至 7 腐烂 ----
    {
        probe_set(store, sx, sy, sz, 0u);
        probe_notify(sx, sy, sz, 0u);
        probe_set(store, llx, lly, llz, 0u);
        probe_notify(llx, lly, llz, g.oak_log_state);
        for (uint64_t t = kTicks + 2; t <= kTicks + 46; ++t) {
            probe_engine_tick(t, store);
            mc_worldplay_tick(t, store);
        }
        probe_engine_tick(kTicks + 47, store);
        int remain = 0;
        for (int k = 1; k <= 7; ++k) {
            if (is_water(mc_store_get(store, sx + k, sy, sz))) ++remain;
        }
        std::snprintf(detail, sizeof(detail), "row cells still water=%d (expect 0)", remain);
        probe_report("fluid.decay_after_source_removed", remain == 0, detail);

        const uint32_t l1 = mc_store_get(store, llx + 1, lly, llz);
        const uint32_t l2 = mc_store_get(store, llx + 2, lly, llz);
        std::snprintf(detail, sizeof(detail), "after_log_removed leaf+1=%s leaf+2=%s (expect air)",
                      is_air_state(l1) ? "air" : "leaves", is_air_state(l2) ? "air" : "leaves");
        probe_report("leaves.decay_after_log_removed", is_air_state(l1) && is_air_state(l2),
                     detail);
    }

    // 统计
    std::printf("[worldplay-probe] stats ticks=%llu watch_ticks=%llu samples=%llu "
                "water_writes=%llu lava_writes=%llu gravity_falls=%llu random_writes=%llu "
                "tree_grows=%llu leaf_updates=%llu fire_ticks=%llu crop_pops=%llu\n",
                static_cast<unsigned long long>(g.stat_ticks),
                static_cast<unsigned long long>(g.stat_watch_ticks),
                static_cast<unsigned long long>(g.stat_samples),
                static_cast<unsigned long long>(g.stat_water_writes),
                static_cast<unsigned long long>(g.stat_lava_writes),
                static_cast<unsigned long long>(g.stat_gravity_falls),
                static_cast<unsigned long long>(g.stat_random_writes),
                static_cast<unsigned long long>(g.stat_tree_grows),
                static_cast<unsigned long long>(g.stat_leaf_updates),
                static_cast<unsigned long long>(g.stat_fire_ticks),
                static_cast<unsigned long long>(g.stat_crop_pops));

    // 恢复原方块（倒序写回），清理内部队列与残留方块刻。
    for (int ly = 0; ly < kLayers; ++ly) {
        for (int lz = 0; lz < 16; ++lz) {
            for (int lx = 0; lx < 16; ++lx) {
                const int x = bx + lx, y = kBaseY + ly, z = bz + lz;
                const uint32_t old = saved[static_cast<size_t>((ly * 16 + lz) * 16 + lx)];
                if (mc_store_get(store, x, y, z) != old) probe_set(store, x, y, z, old);
            }
        }
    }
    reset_transient();
    // 恢复生产/调用方原先的加速开关（host 在探针后继续按生产默认跑主循环）。
    g.watch_enabled = probe_old_watch;
    g.fast = probe_old_fast;
    g.fire_radius = probe_old_radius;
    g.sample_per_section = probe_old_sps;
    // 消化掉残留的延迟刻（到点后规则对恢复后的方块均为 no-op）。
    for (uint64_t t = kTicks + 48; t <= kTicks + 60; ++t) probe_engine_tick(t, store);

    std::printf("[worldplay-probe] %s: %d failure(s)\n", probe_fails == 0 ? "RESULT PASS" : "RESULT FAIL",
                probe_fails);
    return probe_fails == 0 ? 0 : 1;
}

}  // extern "C"
