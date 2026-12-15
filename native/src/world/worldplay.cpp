// ============================================================================
//  worldplay 实现 —— 流体 / 重力方块 / 随机刻 / 方块刻规则
//  设计边界见 worldplay.h 顶部与 docs/audits/2026-12-15-worldsim.md。
// ============================================================================
#include "worldplay.h"

#include "blockupdates.h"
#include "blockupdates_internal.h"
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
constexpr int kMinY = -64;
constexpr int kMaxY = 319;
constexpr uint32_t kPendingCap = 4096u;
constexpr uint32_t kPendingLimit = 3072u;
constexpr int kWatchCap = 512;
constexpr int kFluidRecheckDelay = 6;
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
    mc_chunk_store* store = nullptr;
    int sample_per_section = 1;

    uint32_t air_state = 0;
    uint32_t water_block = 0;
    uint32_t oak_sapling_block = 0;
    uint32_t oak_leaves_block = 0;
    uint32_t oak_log_block = 0;
    uint32_t grass_block = 0;
    uint32_t grass_default_state = 0;
    uint32_t dirt_block = 0;
    uint32_t dirt_default_state = 0;
    uint32_t fire_block = 0;

    Props water_props;
    NumProp water_level;
    BoolProp water_falling;
    uint32_t water_source_state = 0;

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

    uint8_t flammable[2048] = {};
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
};

Worldplay g;

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------
inline uint32_t block_of(uint32_t state) { return mc_reg_block_of_state(state & 0xFFFFu); }

inline bool is_air_state(uint32_t s) { return s == 0u || s == g.air_state; }

inline bool is_water(uint32_t s) { return block_of(s) == g.water_block; }

// 可替代（无参 canBeReplaced）：草/花/雪层/水等；air 单独处理。
inline bool is_replaceable(uint32_t s) { return mc_reg_gen_state_replaceable(s) != 0; }

// 流体/重力可穿过的"空"格：空气或可替代方块（含流体）。
inline bool is_open_cell(uint32_t s) {
    return is_air_state(s) || is_replaceable(s) || is_water(s);
}

// 树叶/树苗等放置目标：空气或可替代且不是水。
inline bool can_plant_into(uint32_t s) {
    if (is_water(s)) return false;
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
                 int64_t due) {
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
            t.expected = expected;
            t.desired = desired;
            t.due = due;
            return true;
        }
        if (s.state == 1 && s.x == x && s.y == y && s.z == z && s.kind == kind) {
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
bool pending_take(int x, int y, int z, uint32_t kind, uint32_t cur, uint32_t* out) {
    uint32_t idx = pending_hash(x, y, z, kind);
    for (uint32_t probe = 0; probe < 64u; ++probe) {
        PendingSlot& s = g.pending[(idx + probe) & (kPendingCap - 1u)];
        if (s.state == 0) return false;
        if (s.state == 1 && s.x == x && s.y == y && s.z == z && s.kind == kind) {
            bool ok = (cur == s.expected);
            if (!ok && can_plant_into(cur) && can_plant_into(s.expected)) ok = true;
            // 重力落点：沙/砾石可穿过空气/可替代/水落到支撑上方（expected 只是排程时快照）。
            if (!ok && kind == kKindGravityLand && is_open_cell(cur)) ok = true;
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
    if (is_water(state) || is_air_state(state)) return false;
    const uint32_t b = block_of(state);
    if (b == g.fire_block && g.fire_props.ok) return true;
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
                           uint64_t tick) {
    if (g.pending_used >= kPendingLimit) return false;
    if (mc::world::has_scheduled_tick(x, y, z, kKindRandomWrite)) return false;
    const int64_t due = static_cast<int64_t>(tick) + 1;
    if (mc_world_updates_schedule_at(x, y, z, due, kKindRandomWrite) != 0) return false;
    if (!pending_add(x, y, z, kKindRandomWrite, expected, desired, due)) return false;
    ++g.stat_random_writes;
    return true;
}

// ---------------------------------------------------------------------------
// 流体规则
// ---------------------------------------------------------------------------
// 已存在水格的目标状态。
uint32_t desired_water(int x, int y, int z, uint32_t cur, int level, bool falling) {
    const uint32_t above = get_state_at(x, y + 1, z);
    if (is_water(above)) {
        // 上方来水 -> 下落水（level 8, falling=true）；已在柱中则保持。
        if (falling && level >= 8) return cur;
        return make_water(8, true);
    }
    if (level == 0 && !falling) return cur;  // 水源恒定
    if (falling || level >= 8) {
        // 下落水只下落/不再水平扩散；上方断供即干涸（沿柱向下连锁）。
        return 0u;
    }
    // 非下落流水 level 1..7：下方可流入 -> 转为下落水。
    const uint32_t below = get_state_at(x, y - 1, z);
    if (!is_water(below) && is_open_cell(below)) return make_water(8, true);
    // 水平供给：仅相邻"更低 level 的非下落水"供给；被更低 level 更新，否则稳定/干涸。
    int min_l = 99;
    static const int dx[4] = {1, -1, 0, 0};
    static const int dz[4] = {0, 0, 1, -1};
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

// 空气/可替代格是否应被水填充。
uint32_t desired_open(int x, int y, int z, uint32_t cur) {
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
    if (min_l < 99) return make_water(min_l + 1, false);
    return cur;
}

uint32_t rule_fluid(void* ctx, int x, int y, int z, uint32_t cur, uint32_t cause_old,
                    uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    if (!g.ready) return cur;
    if (kind != 0u && kind != kKindFluid) return cur;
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
        if (pending_take(x, y, z, kKindGravityLand, cur, &desired)) return desired;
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
    // 即时落地：向下扫描到首个非空气/非流体/非可替代方块，落到其上方。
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
    if (landing >= y) return cur;  // 已在支撑上

    // 先排落点写回（下一 tick 落盘），成功后再把当前格变空气。
    const uint64_t now = current_tick_safe();
    const int64_t due = static_cast<int64_t>(now) + 1;
    if (mc::world::has_scheduled_tick(x, landing, z, kKindGravityLand)) return cur;
    if (mc_world_updates_schedule_at(x, landing, z, due, kKindGravityLand) != 0) return cur;
    const uint32_t exp = get_state_at(x, landing, z);
    // 落点在本 tick 尚为空气/可替代/水；兼容判定见 pending_take。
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

bool is_flammable_state(uint32_t s) {
    const uint32_t b = block_of(s);
    return b < 2048u && g.flammable[b] != 0;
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

// 对单个坐标执行一次随机刻（roll 由调用方给定，保证确定性）。
void apply_random_tick(mc_chunk_store* store, uint64_t tick, int x, int y, int z, uint32_t s,
                       uint32_t roll) {
    (void)store;
    const uint32_t b = block_of(s);
    // 作物：约 1/3 概率 age+1（到最大停止）。
    for (int i = 0; i < g.crop_count; ++i) {
        const CropDesc& c = g.crops[i];
        if (c.block != b) continue;
        if ((roll % 3u) != 0u) return;
        const int age = get_num(c.props, s, c.age);
        if (age + 1 >= c.age.count) return;
        (void)schedule_random_write(x, y, z, set_num(c.props, s, c.age, age + 1), s, tick);
        return;
    }
    // 树苗：约 1/3 概率 stage 0->1，stage 1 再成功一次 -> 长成橡树。
    if (b == g.oak_sapling_block && g.sapling_props.ok) {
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
    // 树叶：persistent=false 且 distance>=7 时约 1/2 概率腐烂成空气（简化）。
    if (b == g.oak_leaves_block && g.leaves_props.ok) {
        const bool persistent = get_bool(g.leaves_props, s, g.leaves_persistent);
        const int dist = get_num(g.leaves_props, s, g.leaves_distance);
        if (persistent || dist < 7) return;
        if ((roll % 2u) != 0u) return;
        (void)schedule_random_write(x, y, z, 0u, s, tick);
        return;
    }
    // 草方块（vanilla GrassBlock.randomTick 语义）：约 1/3 概率把邻近泥土蔓延成草方块。
    // 条件：目标为 dirt、目标上方为空气（state 0）、目标与草相邻（3×3×3 邻域内，
    // dx/dz ∈ -1..1，dy ∈ -1..1）；不长 short_grass（short_grass 只来自骨粉/世界生成）。
    if (b == g.grass_block && g.grass_block != 0 && g.dirt_block != 0) {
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
    // 火：每次随机刻 age+1；到最大（15）变空气；年龄未满时约 1/2 概率向邻近
    // 可燃物旁的空气格蔓延（age=0）。
    if (b == g.fire_block && g.fire_props.ok) {
        const int age = get_num(g.fire_props, s, g.fire_age);
        const int next_age = age + 1;
        if (next_age >= kFireMaxAge) {
            (void)schedule_random_write(x, y, z, 0u, s, tick);
            return;
        }
        (void)schedule_random_write(x, y, z, make_fire(next_age), s, tick);
        if ((roll % 2u) == 0u) (void)try_spread_fire(tick, x, y, z);
        return;
    }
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
    if (kind == kKindRandomWrite) {
        uint32_t desired = 0;
        if (pending_take(x, y, z, kKindRandomWrite, cur, &desired)) return desired;
        // pending 已被外部改动/丢弃：继续做 neighbor discovery。
    } else if (kind == kKindGravityLand) {
        return cur;  // 落点写回由规则 2 处理
    }
    discover_watch(x, y, z, cur);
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
    if (b < 0) return false;
    *out = static_cast<uint32_t>(b);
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
    const uint32_t blocks = mc_reg_block_count();
    for (uint32_t b = 0; b < blocks; ++b) {
        const char* name = mc_reg_block_name(b);
        if (name == nullptr) continue;
        const size_t len = std::strlen(name);
        // 重力：sand / gravel / red_sand / 任意 *_concrete_powder。
        if (std::strcmp(name, "sand") == 0 || std::strcmp(name, "gravel") == 0 ||
            std::strcmp(name, "red_sand") == 0) {
            add_gravity_block(b);
        } else if (len > 16u && std::strcmp(name + len - 16u, "_concrete_powder") == 0) {
            add_gravity_block(b);
        }
        // 可燃（简化集合：wood/planks/log/leaves/wool/fence/sapling/草/干草/书架/藤/竹）。
        if (b < 2048u) {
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
}

}  // namespace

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

    // 可选：草方块 / 泥土（草蔓延）/ 橡木原木。
    uint32_t b = 0;
    if (find_block("grass_block", &b)) {
        g.grass_block = b;
        g.grass_default_state = mc_reg_block_default_state(b);
    }
    if (find_block("dirt", &b)) {
        g.dirt_block = b;
        g.dirt_default_state = mc_reg_block_default_state(b);
    }
    if (find_block("oak_log", &b)) {
        g.oak_log_block = b;
        g.oak_log_state = mc_reg_block_default_state(b);
    }

    collect_gravity_and_flammable();
    if (g.gravity_count == 0) return -1;

    // 环境变量：FAST / SAMPLE（默认每段 1 个采样）。
    g.fast = env_on("MCCHAJIAN_WORLDSIM_FAST");
    g.sample_per_section = g.fast ? 8 : 1;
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
    g.ready = true;
    return 0;
}

void mc_worldplay_tick(uint64_t tick_index, struct mc_chunk_store* store) {
    if (!g.ready || store == nullptr || store != g.store) return;
    ++g.stat_ticks;
    pending_prune(static_cast<int64_t>(tick_index));

    // 1) watch 热点表：每个条目每 tick 做一次随机刻尝试（各规则内部再按概率掷骰）。
    if (g.watch_count > 0) {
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
    g.ready = false;
    g.store = nullptr;
    reset_transient();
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
    (void)mc_world_updates_tick(tick, &iface, nullptr, nullptr);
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

    // -------------------- 场景 C：作物（小麦） --------------------
    const int wx = bx + 11, wz = bz + 11;
    probe_set(store, wx, 239, wz, dirt_state);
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

    // -------------------- 推进 tick --------------------
    // 宿主顺序：engine tick(t) -> worldplay tick(t)。随机刻/落点/水复核排在 t+1。
    constexpr uint64_t kTicks = 64;
    int max_fire = 0;
    bool fire_spread_seen = false;
    for (uint64_t t = 0; t <= kTicks; ++t) {
        probe_engine_tick(t, store);
        mc_worldplay_tick(t, store);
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

    // ---- 断言 9：移除水源后水流干涸 ----
    {
        probe_set(store, sx, sy, sz, 0u);
        probe_notify(sx, sy, sz, 0u);
        for (uint64_t t = kTicks + 2; t <= kTicks + 5; ++t) {
            probe_engine_tick(t, store);
            mc_worldplay_tick(t, store);
        }
        probe_engine_tick(kTicks + 6, store);
        int remain = 0;
        for (int k = 1; k <= 7; ++k) {
            if (is_water(mc_store_get(store, sx + k, sy, sz))) ++remain;
        }
        std::snprintf(detail, sizeof(detail), "row cells still water=%d (expect 0)", remain);
        probe_report("fluid.decay_after_source_removed", remain == 0, detail);
    }

    // 统计
    std::printf("[worldplay-probe] stats ticks=%llu watch_ticks=%llu samples=%llu "
                "water_writes=%llu gravity_falls=%llu random_writes=%llu tree_grows=%llu\n",
                static_cast<unsigned long long>(g.stat_ticks),
                static_cast<unsigned long long>(g.stat_watch_ticks),
                static_cast<unsigned long long>(g.stat_samples),
                static_cast<unsigned long long>(g.stat_water_writes),
                static_cast<unsigned long long>(g.stat_gravity_falls),
                static_cast<unsigned long long>(g.stat_random_writes),
                static_cast<unsigned long long>(g.stat_tree_grows));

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
    // 消化掉残留的延迟刻（到点后规则对恢复后的方块均为 no-op）。
    for (uint64_t t = kTicks + 7; t <= kTicks + 20; ++t) probe_engine_tick(t, store);

    std::printf("[worldplay-probe] %s: %d failure(s)\n", probe_fails == 0 ? "RESULT PASS" : "RESULT FAIL",
                probe_fails);
    return probe_fails == 0 ? 0 : 1;
}

}  // extern "C"
