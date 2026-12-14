// ============================================================================
//  最小可用红石体系（G2）实现 —— 设计边界/否决清单/权威出处见 redstone.h 顶部。
//
//  结构：
//    1) state 映射层：从 BlockRegistry 解出元件的属性布局（混合进制编解码），
//       安装期做"解码→重组 == 原 state"往返自检；不自洽整体拒绝安装；
//    2) 信号求值层：逐条对齐 paper-1.21.11.jar 反汇编
//       （SignalGetter.getSignal / getDirectSignalTo / getBestNeighborSignal、
//       RedStoneWireBlock.getSignal / getConnectionState / getConnectingSide /
//       shouldConnectTo、DefaultRedstoneWireEvaluator.calculateTargetStrength、
//       RedstoneWireEvaluator.getIncomingWireSignal、RedstoneLampBlock、
//       LeverBlock/ButtonBlock、RedstoneTorchBlock、PoweredBlock）；
//    3) 规则层（blockupdates 引擎的多规则表）：
//       wire_rule（红石线：连接形状 + 15 级衰减功率，一次写回）、
//       lamp_rule（红石灯：点亮立即 / 熄灭 4 tick 复核）、
//       button_rule（按钮：到点复位）；
//       拉杆没有邻居规则（开关状态只由玩家交互驱动）——拉杆的**信号**在求值层；
//    4) 交互层：连接线程 mc_redstone_interact + 按下环形 + tick 线程
//       mc_redstone_tick_pump（20 tick 绝对到期刻）；
//    5) 探针：mc_redstone_probe_run（场景状态 + 性能，改过的格子恢复原状）。
// ============================================================================
#include "redstone.h"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <mutex>

#include "blockupdates.h"
#include "blockupdates_internal.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "store.h"

namespace {

// ---------------------------------------------------------------------------
// 方向（canonical：与协议 Direction.get3DDataValue 一致）
//   0=DOWN(-y) 1=UP(+y) 2=NORTH(-z) 3=SOUTH(+z) 4=WEST(-x) 5=EAST(+x)
// ---------------------------------------------------------------------------
constexpr int kDown = 0, kUp = 1, kNorth = 2, kSouth = 3, kWest = 4, kEast = 5;
constexpr int kDirCount = 6;
constexpr int kDx[kDirCount] = {0, 0, 0, 0, -1, 1};
constexpr int kDy[kDirCount] = {-1, 1, 0, 0, 0, 0};
constexpr int kDz[kDirCount] = {0, 0, -1, 1, 0, 0};
constexpr int kHoriz[4] = {kNorth, kSouth, kWest, kEast};
constexpr int kDirOrder[kDirCount] = {kDown, kUp, kNorth, kSouth, kWest, kEast};
inline int opposite_dir(int d) { return d ^ 1; }  // 0<->1, 2<->3, 4<->5

constexpr uint32_t kNoIndex = 0xFFFFFFFFu;
constexpr int kSideUp = 0;    // RedstoneSide 值名 "up" 的 digit
constexpr int kSideSide = 1;  // "side"
constexpr int kSideNone = 2;  // "none"
constexpr int kMaxProps = 8;

// ---------------------------------------------------------------------------
// 属性布局（混合进制）：idx = min + Σ digit[i] * stride[i]；解码 digit[i] =
// ((state - min) / stride[i]) % nv[i]（与 native/src/bridge/regstate.cpp 同款
// 逆序取余，contract: docs/contracts/registry-state-v1.md）。
// ---------------------------------------------------------------------------
struct PropLayout {
    uint32_t block = 0;
    uint32_t min_state = 0;
    uint32_t pc = 0;
    uint32_t nv[kMaxProps] = {};
    uint32_t stride[kMaxProps] = {};
};

int layout_init(uint32_t block, PropLayout* out) {
    *out = PropLayout{};
    out->block = block;
    out->min_state = mc_reg_block_min_state(block);
    const uint32_t pc = mc_reg_prop_count(block);
    if (pc == 0u || pc > kMaxProps) return -1;
    out->pc = pc;
    for (uint32_t i = 0; i < pc; ++i) {
        mc_reg_prop_desc desc{};
        if (mc_reg_prop_at(block, i, &desc) != 0 || desc.name == nullptr ||
            desc.num_values == 0u) {
            return -1;
        }
        out->nv[i] = desc.num_values;
    }
    uint32_t stride = 1u;
    for (uint32_t i = pc; i-- > 0;) {
        out->stride[i] = stride;
        stride *= out->nv[i];
        if (stride > 65536u) return -1;  // 防御：状态空间不可能超过 u16 域
    }
    // 区间长度必须等于属性笛卡尔积（否则混合进制不成立）。
    const uint32_t span = mc_reg_block_max_state(block) - out->min_state + 1u;
    if (span != stride) return -1;
    return 0;
}

int prop_index(const PropLayout& l, const char* name) {
    for (uint32_t i = 0; i < l.pc; ++i) {
        mc_reg_prop_desc desc{};
        if (mc_reg_prop_at(l.block, i, &desc) == 0 && desc.name != nullptr &&
            std::strcmp(desc.name, name) == 0) {
            return static_cast<int>(i);
        }
    }
    return -1;
}

int value_digit(const PropLayout& l, uint32_t prop_i, const char* name) {
    const uint32_t nv = l.nv[prop_i];
    for (uint32_t v = 0; v < nv; ++v) {
        const char* vn = mc_reg_prop_value_name(l.block, prop_i, v);
        if (vn != nullptr && std::strcmp(vn, name) == 0) return static_cast<int>(v);
    }
    return -1;
}

inline uint32_t digit_of(const PropLayout& l, uint32_t prop_i, uint32_t state) {
    return ((state - l.min_state) / l.stride[prop_i]) % l.nv[prop_i];
}

inline uint32_t compose(const PropLayout& l, const uint32_t* digits) {
    uint32_t state = l.min_state;
    for (uint32_t i = 0; i < l.pc; ++i) state += digits[i] * l.stride[i];
    return state;
}

// ---------------------------------------------------------------------------
// 元件描述
// ---------------------------------------------------------------------------
struct WireDesc {
    PropLayout layout;
    uint32_t block = 0;
    int i_east = -1, i_north = -1, i_south = -1, i_west = -1, i_power = -1;
};

struct SimpleDesc {  // 单布尔属性方块（红石灯 / 立地红石火把）
    PropLayout layout;
    uint32_t block = 0;
    int i_lit = -1;
};

struct TorchWallDesc {  // 墙火把：facing + lit
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_lit = -1;
    int d_north = -1, d_south = -1, d_west = -1, d_east = -1;
};

struct FaceDesc {  // 拉杆 / 按钮：face + facing + powered
    PropLayout layout;
    uint32_t block = 0;
    int i_face = -1, i_facing = -1, i_powered = -1;
    int d_floor = -1, d_wall = -1, d_ceiling = -1;
    int d_north = -1, d_south = -1, d_west = -1, d_east = -1;
};

struct FacingDesc {  // 中继器/比较器/观察者：只用于"红石线连接形状"的朝向判定
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1;
    int d_north = -1, d_south = -1, d_west = -1, d_east = -1;
};

constexpr uint32_t kMaxButtons = 16;
constexpr uint32_t kButtonSlots = kMaxButtons * 2;
static_assert(kMaxButtons <= UINT8_MAX && (kButtonSlots & (kButtonSlots - 1)) == 0);
constexpr uint32_t kMaxSources = 32;

struct World {
    bool ready = false;
    mc_chunk_store* store = nullptr;

    WireDesc wire;
    SimpleDesc lamp;
    SimpleDesc torch;      // redstone_torch（立地，lit）
    TorchWallDesc wall_torch;
    FaceDesc lever;
    FaceDesc buttons[kMaxButtons];
    // 安装期构建，之后只读；0 表示空槽，其余为按钮下标 + 1，负载最多一半。
    uint8_t button_slots[kButtonSlots] = {};
    uint32_t button_count = 0;
    uint32_t powered_block = 0;  // redstone_block（PoweredBlock）
    FacingDesc repeater;
    FacingDesc comparator;
    FacingDesc observer;
    uint32_t sources[kMaxSources] = {};
    uint32_t source_count = 0;

    mc_redstone_stats stats{};
};

World g;

// ---------------------------------------------------------------------------
// 小工具：安全读（越界坐标按 air，与 store 的契约同口径）
// ---------------------------------------------------------------------------
uint32_t get_state(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    if (store == nullptr) return 0u;
    if (x < std::numeric_limits<int32_t>::min() || x > std::numeric_limits<int32_t>::max() ||
        y < std::numeric_limits<int32_t>::min() || y > std::numeric_limits<int32_t>::max() ||
        z < std::numeric_limits<int32_t>::min() || z > std::numeric_limits<int32_t>::max()) {
        return 0u;
    }
    return mc_store_get(store, static_cast<int>(x), static_cast<int>(y), static_cast<int>(z));
}

inline uint32_t block_of(uint32_t state) { return mc_reg_block_of_state(state & 0xFFFFu); }

inline bool is_block(uint32_t state, uint32_t block) {
    return block != 0u && block_of(state) == block;
}

// vanilla isRedstoneConductor 的近似：BlockRegistry SOLID 位（全方块碰撞体）。
// 诚实边界：方向性形状遮挡 / 非全方块（台阶、树叶等）不建模，见 redstone.h 否决 6。
inline bool is_conductor_state(uint32_t state) {
    return (mc_reg_flags(block_of(state)) & MC_REG_FLAG_SOLID) != 0u;
}

// vanilla isFaceSturdy 的近似：全方块 → 各面都 sturdy。
inline bool face_sturdy_state(uint32_t state) {
    return (mc_reg_flags(block_of(state)) & MC_REG_FLAG_SOLID) != 0u;
}

// wire 的 POWER（非红石线返回 -1）。
int wire_power(uint32_t state) {
    if (!is_block(state, g.wire.block)) return -1;
    return static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_power),
                                     state));
}

// ---------------------------------------------------------------------------
// 元件识别 + 属性解码
// ---------------------------------------------------------------------------
bool is_wire(uint32_t s) { return is_block(s, g.wire.block); }
bool is_lamp(uint32_t s) { return is_block(s, g.lamp.block); }
bool is_torch(uint32_t s) { return is_block(s, g.torch.block); }
bool is_wall_torch(uint32_t s) { return is_block(s, g.wall_torch.block); }
bool is_lever(uint32_t s) { return is_block(s, g.lever.block); }
bool is_powered_block(uint32_t s) { return s != 0u && block_of(s) == g.powered_block; }

const FaceDesc* button_of(uint32_t s) {
    const uint32_t block = block_of(s);
    uint32_t slot = block & (kButtonSlots - 1u);
    while (const uint8_t entry = g.button_slots[slot]) {
        const FaceDesc& button = g.buttons[entry - 1u];
        if (button.block == block) return &button;
        slot = (slot + 1u) & (kButtonSlots - 1u);
    }
    return nullptr;
}

int bool_digit(const PropLayout& l, int i_prop, const char* wanted, uint32_t state) {
    const int idx = value_digit(l, static_cast<uint32_t>(i_prop), wanted);
    if (idx < 0) return -1;
    return static_cast<int>(digit_of(l, static_cast<uint32_t>(i_prop), state)) == idx ? 1 : 0;
}

// 属性 lit/powered 的布尔值：value "true" 的 digit == 0（注册表 bool 值序 =
// [true, false]，与 mcdata state id 实测一致；见 tools/regigen 说明）。
bool prop_true(const PropLayout& l, int i_prop, uint32_t state) {
    const int t = value_digit(l, static_cast<uint32_t>(i_prop), "true");
    if (t < 0) return false;
    return static_cast<int>(digit_of(l, static_cast<uint32_t>(i_prop), state)) == t;
}

uint32_t prop_with_bool(const PropLayout& l, int i_prop, uint32_t state, bool value) {
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    const int t = value_digit(l, static_cast<uint32_t>(i_prop), "true");
    const int f = value_digit(l, static_cast<uint32_t>(i_prop), "false");
    if (t < 0 || f < 0) return state;  // 不自洽：不动（安装期已拒绝这种类型）
    digits[i_prop] = static_cast<uint32_t>(value ? t : f);
    return compose(l, digits);
}

// 拉杆/按钮的连接朝向：AttachFace → floor=UP / ceiling=DOWN / wall=FACING
// （FaceAttachedHorizontalDirectionalBlock.getConnectedDirection）。
int face_connected_dir(const FaceDesc& d, uint32_t state) {
    const int face = static_cast<int>(digit_of(d.layout, static_cast<uint32_t>(d.i_face), state));
    if (face == d.d_floor) return kUp;
    if (face == d.d_ceiling) return kDown;
    const int facing = static_cast<int>(digit_of(d.layout, static_cast<uint32_t>(d.i_facing), state));
    if (facing == d.d_north) return kNorth;
    if (facing == d.d_south) return kSouth;
    if (facing == d.d_west) return kWest;
    if (facing == d.d_east) return kEast;
    return -1;
}

int facing_digit_to_dir(const FacingDesc& d, uint32_t state) {
    const int facing = static_cast<int>(digit_of(d.layout, static_cast<uint32_t>(d.i_facing), state));
    if (facing == d.d_north) return kNorth;
    if (facing == d.d_south) return kSouth;
    if (facing == d.d_west) return kWest;
    if (facing == d.d_east) return kEast;
    return -1;
}

int wall_torch_facing_dir(uint32_t state) {
    const int facing = static_cast<int>(
        digit_of(g.wall_torch.layout, static_cast<uint32_t>(g.wall_torch.i_facing), state));
    if (facing == g.wall_torch.d_north) return kNorth;
    if (facing == g.wall_torch.d_south) return kSouth;
    if (facing == g.wall_torch.d_west) return kWest;
    if (facing == g.wall_torch.d_east) return kEast;
    return -1;
}

bool is_signal_source_block(uint32_t block) {
    // 含"红石线自身"？不：wire 在 should_connect_to 里先行判定。
    for (uint32_t i = 0; i < g.source_count; ++i) {
        if (g.sources[i] == block) return true;
    }
    return false;
}

// vanilla RedStoneWireBlock.shouldConnectTo(BlockState, Direction)：
//   wire → true；repeater → (facing==dir || facing==dir.getOpposite())；
//   observer → (facing==dir)；其它 → isSignalSource() && dir != null。
// 1-arg 版本（dir 缺省）：只有 wire 为 true。这里用 dir<0 表示"无方向"。
bool should_connect_to(uint32_t state, int dir) {
    if (state == 0u) return false;  // air
    const uint32_t b = block_of(state);
    if (b == g.wire.block) return true;
    if (b == g.repeater.block) {
        if (dir < 0) return false;
        const int f = facing_digit_to_dir(g.repeater, state);
        return f >= 0 && (f == dir || f == opposite_dir(dir));
    }
    if (b == g.observer.block) {
        if (dir < 0) return false;
        const int f = facing_digit_to_dir(g.observer, state);
        return f == dir;
    }
    if (dir < 0) return false;
    return is_signal_source_block(b);
}

// ---------------------------------------------------------------------------
// 红石线形状：RedStoneWireBlock.getConnectingSide（4-arg）
//   返回 RedstoneSide 的 digit（up/side/none）。
//   边界：canSurviveOn 用 SOLID 近似 isFaceSturdy(UP)；isFaceSturdy(dir) 同样用
//   SOLID 近似（全方块）。红石线是**不落地的悬空方块也照样工作**（本工程不校验
//   支撑，vanilla canSurvive 的支撑丢失未实现，见 redstone.h 否决 8）。
// ---------------------------------------------------------------------------
int connecting_side(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, int dir,
                    bool above_open) {
    const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
    const uint32_t ns = get_state(store, nx, ny, nz);
    if (above_open && face_sturdy_state(ns)) {
        // 上坡分支：邻方块可支撑 + 其上方是红石线(wire) → UP/SIDE
        const uint32_t above_ns = get_state(store, nx, ny + 1, nz);
        if (should_connect_to(above_ns, -1)) {
            return face_sturdy_state(ns) ? kSideUp : kSideSide;
        }
    }
    if (should_connect_to(ns, dir)) return kSideSide;
    if (!is_conductor_state(ns)) {
        const uint32_t below_ns = get_state(store, nx, ny - 1, nz);
        if (should_connect_to(below_ns, -1)) return kSideSide;
    }
    return kSideNone;
}

// RedStoneWireBlock.getConnectionState 的等价实现：
//   1) 以当前 state 为底（POWER 不影响形状），对四个水平方向：
//        - 已连接（stored digit != none）的侧保留（vanilla getMissingConnections
//          只补缺失侧）；
//        - 缺失侧用 getConnectingSide 计算补齐；
//   2) 若原 state 是 dot 且补齐后仍是 dot → 返回 dot（保持点状）；
//   3) vanilla 拐角补桩：无南北连接 → 东西补 SIDE；无东西连接 → 南北补 SIDE
//      （用补齐后的连接布尔量判断，且两个方向同时补）。
// 输出：side_digit[4]（顺序 north,south,west,east）。
// 返回 true = 形状算出来了。
bool wire_shape(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t cur_state,
                int out_side[4]) {
    if (g.wire.i_east < 0) return false;
    // 当前存储形状
    int cur[4];
    cur[0] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_north), cur_state));
    cur[1] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_south), cur_state));
    cur[2] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_west), cur_state));
    cur[3] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), cur_state));
    const bool was_dot = cur[0] == kSideNone && cur[1] == kSideNone && cur[2] == kSideNone &&
                         cur[3] == kSideNone;
    const bool above_open = !is_conductor_state(get_state(store, x, y + 1, z));
    for (int i = 0; i < 4; ++i) {
        if (cur[i] != kSideNone) continue;  // 已连接侧保留（与 getMissingConnections 一致）
        cur[i] = connecting_side(store, x, y, z, kHoriz[i], above_open);
    }
    const bool is_dot = cur[0] == kSideNone && cur[1] == kSideNone && cur[2] == kSideNone &&
                        cur[3] == kSideNone;
    if (was_dot && is_dot) {
        for (int i = 0; i < 4; ++i) out_side[i] = kSideNone;
        return true;
    }
    // 拐角补桩（RedStoneWireBlock.getConnectionState 末尾）
    const bool n_c = cur[0] != kSideNone;
    const bool s_c = cur[1] != kSideNone;
    const bool w_c = cur[2] != kSideNone;
    const bool e_c = cur[3] != kSideNone;
    const bool ns_missing = (!n_c && !s_c);
    const bool ew_missing = (!e_c && !w_c);
    if (!w_c && ns_missing) cur[2] = kSideSide;
    if (!e_c && ns_missing) cur[3] = kSideSide;
    if (!n_c && ew_missing) cur[0] = kSideSide;
    if (!s_c && ew_missing) cur[1] = kSideSide;
    for (int i = 0; i < 4; ++i) out_side[i] = cur[i];
    return true;
}

uint32_t wire_state_from_shape(int side[4], int power) {
    uint32_t digits[kMaxProps] = {};
    const PropLayout& l = g.wire.layout;
    digits[static_cast<uint32_t>(g.wire.i_north)] = static_cast<uint32_t>(side[0]);
    digits[static_cast<uint32_t>(g.wire.i_south)] = static_cast<uint32_t>(side[1]);
    digits[static_cast<uint32_t>(g.wire.i_west)] = static_cast<uint32_t>(side[2]);
    digits[static_cast<uint32_t>(g.wire.i_east)] = static_cast<uint32_t>(side[3]);
    digits[static_cast<uint32_t>(g.wire.i_power)] = static_cast<uint32_t>(power);
    return compose(l, digits);
}

// ---------------------------------------------------------------------------
// 信号求值层（逐条对齐 SignalGetter / 各方块 getSignal / getDirectSignal）
//
//  allow_wire 对应 vanilla RedStoneWireBlock.shouldSignal 这个"开关"：
//    - 计算红石线自身功率时（getBlockSignal → Level.getBestNeighborSignal）vanilla
//      把 shouldSignal 置 false，此时**任何红石线**的 getSignal/getDirectSignal 都
//      返回 0（所以"线→线"只能走 getIncomingWireSignal 的衰减路径）；
//    - 其它查询（灯/方块）shouldSignal 为 true。
// ---------------------------------------------------------------------------
int weak_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state,
                int dir, bool allow_wire);

// 红石线 getSignal：DOWN → 0；UP → power；水平方向仅该侧连接时给 power。
int wire_signal(uint32_t state, mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                int dir, bool allow_wire) {
    if (!allow_wire) return 0;
    if (!is_wire(state)) return 0;
    if (dir == kDown) return 0;
    const int power = wire_power(state);
    if (power <= 0) return 0;
    if (dir == kUp) return power;
    int side[4];
    if (!wire_shape(store, x, y, z, state, side)) return 0;
    // PROPERTY_BY_DIRECTION.get(direction.getOpposite())：查询侧是 dir 的反侧
    int prop_dir = opposite_dir(dir);
    int idx = -1;
    if (prop_dir == kNorth) idx = 0;
    else if (prop_dir == kSouth) idx = 1;
    else if (prop_dir == kWest) idx = 2;
    else if (prop_dir == kEast) idx = 3;
    if (idx < 0) return 0;
    return side[idx] != kSideNone ? power : 0;
}

int weak_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state,
                int dir, bool allow_wire) {
    if (state == 0u) return 0;
    const uint32_t b = block_of(state);
    if (b == g.wire.block) return wire_signal(state, store, x, y, z, dir, allow_wire);
    if (b == g.lever.block) {
        return prop_true(g.lever.layout, g.lever.i_powered, state) ? 15 : 0;
    }
    if (const FaceDesc* btn = button_of(state)) {
        return prop_true(btn->layout, btn->i_powered, state) ? 15 : 0;
    }
    if (b == g.torch.block) {
        return (prop_true(g.torch.layout, g.torch.i_lit, state) && dir != kUp) ? 15 : 0;
    }
    if (b == g.wall_torch.block) {
        const bool lit = prop_true(g.wall_torch.layout, g.wall_torch.i_lit, state);
        const int facing = wall_torch_facing_dir(state);
        return (lit && dir != facing) ? 15 : 0;
    }
    if (b == g.powered_block) return 15;
    // 未实现的信号源（中继器/比较器/观察者/...）：返回 0，绝不猜测。
    return 0;
}

// getDirectSignal（强信号）
int direct_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state,
                  int dir, bool allow_wire) {
    if (state == 0u) return 0;
    const uint32_t b = block_of(state);
    if (b == g.wire.block) return wire_signal(state, store, x, y, z, dir, allow_wire);
    if (b == g.lever.block) {
        return (prop_true(g.lever.layout, g.lever.i_powered, state) &&
                face_connected_dir(g.lever, state) == dir)
                   ? 15
                   : 0;
    }
    if (const FaceDesc* btn = button_of(state)) {
        return (prop_true(btn->layout, btn->i_powered, state) &&
                face_connected_dir(*btn, state) == dir)
                   ? 15
                   : 0;
    }
    if (b == g.torch.block) {
        // RedstoneTorchBlock.getDirectSignal：只有 DOWN 方向给 getSignal(DOWN)
        return (dir == kDown && prop_true(g.torch.layout, g.torch.i_lit, state)) ? 15 : 0;
    }
    if (b == g.wall_torch.block) {
        // 继承 RedstoneTorchBlock.getDirectSignal（墙火把未覆写）：同样只有 DOWN
        return (dir == kDown && prop_true(g.wall_torch.layout, g.wall_torch.i_lit, state)) ? 15
                                                                                          : 0;
    }
    // 红石块（PoweredBlock）只覆写 getSignal，Block 默认 getDirectSignal = 0。
    return 0;
}

// SignalGetter.getDirectSignalTo(pos)：6 邻居的强信号取 max。
int direct_signal_to(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, bool allow_wire) {
    int best = 0;
    for (int di = 0; di < kDirCount; ++di) {
        const int dir = kDirOrder[di];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        const uint32_t ns = get_state(store, nx, ny, nz);
        const int s = direct_signal(store, nx, ny, nz, ns, dir, allow_wire);
        if (s > best) best = s;
    }
    return best;
}

// SignalGetter.getSignal(pos, dir)：方块弱信号；若该方块是 redstone conductor，
// 再叠加 getDirectSignalTo(pos)（强信号穿导体）。
int level_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, int dir,
                 bool allow_wire) {
    const uint32_t state = get_state(store, x, y, z);
    int s = weak_signal(store, x, y, z, state, dir, allow_wire);
    if (is_conductor_state(state)) {
        const int direct = direct_signal_to(store, x, y, z, allow_wire);
        if (direct > s) s = direct;
    }
    return s;
}

// SignalGetter.getBestNeighborSignal：15 短路。
int best_neighbor_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                         bool allow_wire) {
    int best = 0;
    for (int di = 0; di < kDirCount; ++di) {
        const int dir = kDirOrder[di];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        const int s = level_signal(store, nx, ny, nz, dir, allow_wire);
        if (s >= 15) return 15;
        if (s > best) best = s;
    }
    return best;
}

bool has_neighbor_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    for (int di = 0; di < kDirCount; ++di) {
        const int dir = kDirOrder[di];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        if (level_signal(store, nx, ny, nz, dir, /*allow_wire=*/true) > 0) return true;
    }
    return false;
}

// RedstoneWireEvaluator.getIncomingWireSignal：四个水平邻居的红石线 POWER 的
// "上坡/下坡可见性"取 max，再 max(0, max-1)。
int incoming_wire_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    const bool above_open = !is_conductor_state(get_state(store, x, y + 1, z));
    int best = 0;
    for (int i = 0; i < 4; ++i) {
        const int dir = kHoriz[i];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        const uint32_t ns = get_state(store, nx, ny, nz);
        int p = wire_power(ns);
        if (p > best) best = p;
        if (is_conductor_state(ns)) {
            if (above_open) {
                p = wire_power(get_state(store, nx, ny + 1, nz));
                if (p > best) best = p;
            }
        } else {
            p = wire_power(get_state(store, nx, ny - 1, nz));
            if (p > best) best = p;
        }
    }
    const int decayed = best - 1;
    return decayed > 0 ? decayed : 0;
}

// DefaultRedstoneWireEvaluator.calculateTargetStrength
int wire_target_strength(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    const int block_signal = best_neighbor_signal(store, x, y, z, /*allow_wire=*/false);
    if (block_signal >= 15) return 15;
    const int incoming = incoming_wire_signal(store, x, y, z);
    return block_signal > incoming ? block_signal : incoming;
}

// ---------------------------------------------------------------------------
// 延迟刻辅助（关断复核 dedupe 表；只在 tick 线程访问）
// ---------------------------------------------------------------------------
constexpr uint32_t kMaxLampPending = 64;

struct LampPending {
    int x = 0, y = 0, z = 0;
    int64_t due = 0;
    bool used = false;
};
LampPending g_lamp_pending[kMaxLampPending];

void lamp_pending_prune(int64_t now) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        if (g_lamp_pending[i].used && g_lamp_pending[i].due < now) g_lamp_pending[i].used = false;
    }
}

bool lamp_pending_contains(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        const LampPending& p = g_lamp_pending[i];
        if (p.used && p.x == x && p.y == y && p.z == z) return true;
    }
    return false;
}

bool lamp_pending_add(int x, int y, int z, int64_t due) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        if (!g_lamp_pending[i].used) {
            g_lamp_pending[i].used = true;
            g_lamp_pending[i].x = x;
            g_lamp_pending[i].y = y;
            g_lamp_pending[i].z = z;
            g_lamp_pending[i].due = due;
            return true;
        }
    }
    return false;
}

void lamp_pending_remove(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        LampPending& p = g_lamp_pending[i];
        if (p.used && p.x == x && p.y == y && p.z == z) p.used = false;
    }
}

// ---------------------------------------------------------------------------
// 规则：红石线（形状 + 功率一次写回）
// ---------------------------------------------------------------------------
uint32_t rule_wire(void* ctx, int x, int y, int z, uint32_t cur_state, uint32_t cause_old,
                   uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    (void)kind;
    if (!is_wire(cur_state)) return cur_state;  // 快速拒绝：非红石线
    ++g.stats.wire_evals;
    int side[4];
    if (!wire_shape(g.store, x, y, z, cur_state, side)) return cur_state;
    const int power = wire_target_strength(g.store, x, y, z);
    const uint32_t target = wire_state_from_shape(side, power);
    if (target != cur_state) {
        ++g.stats.wire_writes;
        return target;
    }
    return cur_state;
}

// ---------------------------------------------------------------------------
// 规则：红石灯（点亮立即 / 熄灭 4 tick 复核）
// ---------------------------------------------------------------------------
uint32_t rule_lamp(void* ctx, int x, int y, int z, uint32_t cur_state, uint32_t cause_old,
                   uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    if (!is_lamp(cur_state)) return cur_state;
    const bool lit = prop_true(g.lamp.layout, g.lamp.i_lit, cur_state);
    if (kind == MC_REDSTONE_KIND_LAMP_OFF_CHECK) {
        lamp_pending_remove(x, y, z);
        if (lit && !has_neighbor_signal(g.store, x, y, z)) {
            ++g.stats.lamp_writes;
            return prop_with_bool(g.lamp.layout, g.lamp.i_lit, cur_state, false);
        }
        return cur_state;
    }
    const bool powered = has_neighbor_signal(g.store, x, y, z);
    if (!lit && powered) {
        ++g.stats.lamp_writes;
        return prop_with_bool(g.lamp.layout, g.lamp.i_lit, cur_state, true);
    }
    if (lit && !powered) {
        // vanilla RedstoneLampBlock.neighborChanged：lit 且失去信号 → scheduleTick(4)
        // （4 tick 后 tick() 复核仍无信号才灭）。这里排**绝对到期**刻，tick+4。
        const int has = 0;
        int64_t now = 0;
        (void)has;
        int has_tick = 0;
        now = static_cast<int64_t>(mc_world_updates_current_tick(&has_tick));
        if (!has_tick) return cur_state;  // 规则只在 tick 内被调用；防御
        lamp_pending_prune(now);
        if (lamp_pending_contains(x, y, z) ||
            mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_LAMP_OFF_CHECK)) {
            ++g.stats.lamp_off_dedup;
        } else if (lamp_pending_add(x, y, z, now + 4)) {
            ++g.stats.lamp_off_sched;
            if (mc_world_updates_schedule_at(x, y, z, now + 4,
                                             MC_REDSTONE_KIND_LAMP_OFF_CHECK) < 0) {
                // 排程堆满时不留占位，下一次邻居变化仍可重试。
                lamp_pending_remove(x, y, z);
            }
        } else {
            // 64 槽记录表满：延迟堆本身已经去重，仍排入任务；不因记录表满丢灯。
            ++g.stats.lamp_off_sched;
            (void)mc_world_updates_schedule_at(x, y, z, now + 4,
                                               MC_REDSTONE_KIND_LAMP_OFF_CHECK);
        }
    }
    return cur_state;
}

// ---------------------------------------------------------------------------
// 规则：按钮（到点复位）
// ---------------------------------------------------------------------------
uint32_t rule_button(void* ctx, int x, int y, int z, uint32_t cur_state, uint32_t cause_old,
                     uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)x;
    (void)y;
    (void)z;
    (void)cause_old;
    (void)cause_new;
    const FaceDesc* btn = button_of(cur_state);
    if (btn == nullptr) return cur_state;
    if (kind != MC_REDSTONE_KIND_BUTTON_RELEASE) return cur_state;
    if (!prop_true(btn->layout, btn->i_powered, cur_state)) return cur_state;
    ++g.stats.button_releases;
    return prop_with_bool(btn->layout, btn->i_powered, cur_state, false);
}

// ---------------------------------------------------------------------------
// 交互：按下登记环（连接线程 push / tick 线程 pump）
// ---------------------------------------------------------------------------
constexpr uint32_t kPressRingCap = 256;

struct PressRing {
    std::mutex mu;
    int x[kPressRingCap] = {};
    int y[kPressRingCap] = {};
    int z[kPressRingCap] = {};
    uint32_t head = 0, tail = 0;  // 环形（tail-head 为使用量）
    uint64_t dropped = 0;
};
PressRing g_press;

void press_push(int x, int y, int z) {
    std::lock_guard<std::mutex> guard(g_press.mu);
    if (g_press.tail - g_press.head >= kPressRingCap) {
        ++g_press.dropped;  // 极端情况：登记丢失（按钮已按下，靠交互重按补救）
        return;
    }
    const uint32_t slot = g_press.tail & (kPressRingCap - 1u);
    g_press.x[slot] = x;
    g_press.y[slot] = y;
    g_press.z[slot] = z;
    ++g_press.tail;
}

// ---------------------------------------------------------------------------
// 安装期自检：解码→重组 往返 == 原 state；默认状态和边界状态各抽查。
// ---------------------------------------------------------------------------
bool roundtrip_ok(const PropLayout& l) {
    const uint32_t span = mc_reg_block_max_state(l.block) - l.min_state + 1u;
    const uint32_t sample = span > 64u ? 64u : span;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t s = 0; s < sample; ++s) {
        const uint32_t state = l.min_state + (s * (span / sample));
        for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
        uint32_t back = l.min_state;
        for (uint32_t i = 0; i < l.pc; ++i) back += digits[i] * l.stride[i];
        if (back != state) return false;
        // 属性名/值名可读
        for (uint32_t i = 0; i < l.pc; ++i) {
            if (mc_reg_prop_value_name(l.block, i, digits[i]) == nullptr) return false;
        }
    }
    // 默认状态可解且重组一致
    const uint32_t def = mc_reg_block_default_state(l.block);
    if (def < l.min_state || def > mc_reg_block_max_state(l.block)) return false;
    return true;
}

bool init_wire(const char* name) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    g.wire.block = static_cast<uint32_t>(b);
    if (layout_init(g.wire.block, &g.wire.layout) != 0) return false;
    g.wire.i_east = prop_index(g.wire.layout, "east");
    g.wire.i_north = prop_index(g.wire.layout, "north");
    g.wire.i_south = prop_index(g.wire.layout, "south");
    g.wire.i_west = prop_index(g.wire.layout, "west");
    g.wire.i_power = prop_index(g.wire.layout, "power");
    if (g.wire.i_east < 0 || g.wire.i_north < 0 || g.wire.i_south < 0 || g.wire.i_west < 0 ||
        g.wire.i_power < 0)
        return false;
    if (g.wire.layout.nv[static_cast<uint32_t>(g.wire.i_power)] != 16u) return false;
    // RedstoneSide 值名必须是 up/side/none（按 blocks.json 值序 0/1/2）
    if (value_digit(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), "up") < 0 ||
        value_digit(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), "side") < 0 ||
        value_digit(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), "none") < 0)
        return false;
    return roundtrip_ok(g.wire.layout);
}

bool init_simple(const char* name, SimpleDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_lit = prop_index(out->layout, "lit");
    if (out->i_lit < 0) return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_lit), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_lit), "false") < 0)
        return false;
    return roundtrip_ok(out->layout);
}

bool init_torch_wall(const char* name, TorchWallDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_lit = prop_index(out->layout, "lit");
    if (out->i_facing < 0 || out->i_lit < 0) return false;
    out->d_north = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "north");
    out->d_south = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "south");
    out->d_west = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "west");
    out->d_east = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "east");
    if (out->d_north < 0 || out->d_south < 0 || out->d_west < 0 || out->d_east < 0) return false;
    return roundtrip_ok(out->layout);
}

bool init_face(const char* name, FaceDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_face = prop_index(out->layout, "face");
    out->i_facing = prop_index(out->layout, "facing");
    out->i_powered = prop_index(out->layout, "powered");
    if (out->i_face < 0 || out->i_facing < 0 || out->i_powered < 0) return false;
    out->d_floor = value_digit(out->layout, static_cast<uint32_t>(out->i_face), "floor");
    out->d_wall = value_digit(out->layout, static_cast<uint32_t>(out->i_face), "wall");
    out->d_ceiling = value_digit(out->layout, static_cast<uint32_t>(out->i_face), "ceiling");
    out->d_north = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "north");
    out->d_south = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "south");
    out->d_west = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "west");
    out->d_east = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "east");
    if (out->d_floor < 0 || out->d_north < 0 || out->d_south < 0 || out->d_west < 0 ||
        out->d_east < 0 || out->d_ceiling < 0)
        return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "false") < 0)
        return false;
    return roundtrip_ok(out->layout);
}

bool init_facing(const char* name, FacingDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    if (out->i_facing < 0) return false;
    out->d_north = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "north");
    out->d_south = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "south");
    out->d_west = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "west");
    out->d_east = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "east");
    if (out->d_north < 0 || out->d_south < 0 || out->d_west < 0 || out->d_east < 0) return false;
    return roundtrip_ok(out->layout);
}

bool source_add(const char* name) {
    if (g.source_count >= kMaxSources) return false;
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;  // 该方块不存在：跳过（不伪造）
    g.sources[g.source_count++] = static_cast<uint32_t>(b);
    return true;
}

void source_add_optional(const char* name) { (void)source_add(name); }

// 按名字后缀收集按钮（数据驱动：所有属性为 face/facing/powered 的 button 方块）。
void collect_buttons(void) {
    const uint32_t blocks = mc_reg_block_count();
    for (uint32_t b = 0; b < blocks && g.button_count < kMaxButtons; ++b) {
        const char* name = mc_reg_block_name(b);
        if (name == nullptr) continue;
        const char* suffix = std::strstr(name, "button");
        if (suffix == nullptr) continue;
        if (mc_reg_prop_count(b) != 3u) continue;
        FaceDesc d;
        if (!init_face(name, &d)) continue;
        if (d.block != b) continue;
        g.buttons[g.button_count++] = d;
        uint32_t slot = b & (kButtonSlots - 1u);
        while (g.button_slots[slot] != 0u) slot = (slot + 1u) & (kButtonSlots - 1u);
        g.button_slots[slot] = static_cast<uint8_t>(g.button_count);
    }
}

}  // namespace

// ===========================================================================
//  公开 C 接口
// ===========================================================================
extern "C" {

int mc_redstone_install(struct mc_chunk_store* store) {
    if (store == nullptr) return -1;
    if (mc_world_updates_rule_count() == 0u && mc_world_updates_current_tick(nullptr) == 0u) {
        // 引擎未初始化：没有任何规则槽可注册（火把支撑规则已由宿主先装）。
        // 注意：rule_count==0 也可能是宿主只装了火把规则后又被 set_rule 清空，
        // 这里只检查引擎是否 ready（用 schedule_at 返回值做探针不可取），
        // 因此要求至少 1 条已注册规则（火把支撑）——调用顺序见 main.cpp。
        return -1;
    }
    g = World{};
    g.store = store;
    if (!init_wire("redstone_wire")) return -1;
    if (!init_simple("redstone_lamp", &g.lamp)) return -1;
    if (!init_simple("redstone_torch", &g.torch)) return -1;
    if (!init_torch_wall("redstone_wall_torch", &g.wall_torch)) return -1;
    if (!init_face("lever", &g.lever)) return -1;
    {
        const int32_t b = mc_reg_find_block("redstone_block");
        if (b < 0 || mc_reg_prop_count(static_cast<uint32_t>(b)) != 0u) return -1;
        g.powered_block = static_cast<uint32_t>(b);
    }
    if (!init_facing("repeater", &g.repeater)) return -1;
    if (!init_facing("comparator", &g.comparator)) return -1;
    if (!init_facing("observer", &g.observer)) return -1;
    collect_buttons();
    if (g.button_count == 0u) return -1;

    // 信号源集合（vanilla isSignalSource 的已知真值；未知方块一概不算源）。
    source_add_optional("redstone_torch");
    source_add_optional("redstone_wall_torch");
    source_add_optional("redstone_block");
    source_add_optional("lever");
    for (uint32_t i = 0; i < g.button_count; ++i) {
        if (g.source_count >= kMaxSources) break;
        g.sources[g.source_count++] = g.buttons[i].block;
    }
    source_add_optional("repeater");
    source_add_optional("comparator");
    source_add_optional("observer");
    source_add_optional("daylight_detector");
    source_add_optional("target");
    source_add_optional("tripwire_hook");
    source_add_optional("detector_rail");
    source_add_optional("powered_rail");
    source_add_optional("lightning_rod");
    source_add_optional("trapped_chest");

    // 注册规则（顺序：红石线 → 红石灯 → 按钮；互不重叠，固定顺序保证确定性）。
    if (mc_world_updates_add_rule(&rule_wire, store) < 0) return -1;
    if (mc_world_updates_add_rule(&rule_lamp, store) < 0) return -1;
    if (mc_world_updates_add_rule(&rule_button, store) < 0) return -1;
    g.ready = true;
    return 0;
}

int mc_redstone_is_ready(void) { return g.ready ? 1 : 0; }

int mc_redstone_interact(struct mc_chunk_store* store, int x, int y, int z, uint32_t* out_new) {
    if (!g.ready || store == nullptr || out_new == nullptr) return 0;
    const uint32_t cur = get_state(store, x, y, z);
    if (cur == 0u) return 0;
    if (is_lever(cur)) {
        const bool powered = prop_true(g.lever.layout, g.lever.i_powered, cur);
        *out_new = prop_with_bool(g.lever.layout, g.lever.i_powered, cur, !powered);
        ++g.stats.interact_lever;
        return 1;
    }
    if (const FaceDesc* btn = button_of(cur)) {
        if (prop_true(btn->layout, btn->i_powered, cur)) {
            *out_new = cur;  // vanilla：已按下 → 消费但不动作
            return 1;
        }
        *out_new = prop_with_bool(btn->layout, btn->i_powered, cur, true);
        press_push(x, y, z);
        ++g.stats.button_presses;
        return 1;
    }
    return 0;
}

void mc_redstone_tick_pump(uint64_t tick_index) {
    if (!g.ready) return;
    const int64_t due = static_cast<int64_t>(tick_index) + 20;  // 按钮 20 tick 复位
    std::lock_guard<std::mutex> guard(g_press.mu);
    const uint32_t n = g_press.tail - g_press.head;
    for (uint32_t i = 0; i < n; ++i) {
        const uint32_t slot = g_press.head & (kPressRingCap - 1u);
        (void)mc_world_updates_schedule_at(g_press.x[slot], g_press.y[slot], g_press.z[slot],
                                           due, MC_REDSTONE_KIND_BUTTON_RELEASE);
        ++g_press.head;
    }
    if (n > 0u) {
        // 消费后归零（head/tail 同步右移，保持回绕安全）
        // 这里直接把 tail 也减去 n，避免 head/tail 无限增长（容量远小于 2^32 次按下）。
        g_press.tail -= n;
        g_press.head -= n;
    }
}

void mc_redstone_stats_get(mc_redstone_stats* out) {
    if (out == nullptr) return;
    *out = g.stats;
    {
        std::lock_guard<std::mutex> guard(g_press.mu);
        out->press_pending = g_press.tail - g_press.head;
    }
}

}  // extern "C"
// ===========================================================================
//  验收探针实现（场景布局与 build/tmp/redstone/scene_layout.py **逐格一致**）
//  放在同一 TU（redstone.{h,cpp} 写域），只由宿主 env 门控调用。
// ===========================================================================
namespace {

struct ProbeIface {
    mc_chunk_store* store;
};

uint32_t probe_get(void* ctx, int x, int y, int z) {
    ProbeIface* p = static_cast<ProbeIface*>(ctx);
    return get_state(p->store, x, y, z);
}

int probe_set(void* ctx, int x, int y, int z, uint32_t state) {
    ProbeIface* p = static_cast<ProbeIface*>(ctx);
    if (mc_store_apply_silent(p->store, x, y, z, state) == 0) return 0;
    return 1;
}

// 记录改过的格子，探针结束恢复（避免污染 fixture store / 存档）。
struct SavedCell {
    int x, y, z;
    uint32_t old_state;
};
constexpr uint32_t kMaxSaved = 2048;
SavedCell g_saved[kMaxSaved];
uint32_t g_saved_count = 0;

void probe_save(int x, int y, int z) {
    if (g_saved_count >= kMaxSaved) return;
    for (uint32_t i = 0; i < g_saved_count; ++i) {
        if (g_saved[i].x == x && g_saved[i].y == y && g_saved[i].z == z) return;
    }
    g_saved[g_saved_count].x = x;
    g_saved[g_saved_count].y = y;
    g_saved[g_saved_count].z = z;
    g_saved[g_saved_count].old_state = get_state(g.store, x, y, z);
    ++g_saved_count;
}

void probe_put(int x, int y, int z, uint32_t state) {
    probe_save(x, y, z);
    const uint32_t old = get_state(g.store, x, y, z);
    if (mc_store_apply_silent(g.store, x, y, z, state) != 0) {
        (void)mc_world_updates_notify(x, y, z, old, state);
    }
}

void probe_restore(void) {
    for (uint32_t i = g_saved_count; i-- > 0;) {
        (void)mc_store_apply_silent(g.store, g_saved[i].x, g_saved[i].y, g_saved[i].z,
                                    g_saved[i].old_state);
    }
    g_saved_count = 0;
}

uint64_t probe_settle(uint64_t start_tick, uint32_t max_ticks) {
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;
    uint64_t tick = start_tick;
    for (uint32_t i = 0; i < max_ticks; ++i) {
        mc_world_update_stats st{};
        mc_world_updates_stats(&st);
        if (st.pending == 0u) break;
        (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
        ++tick;
    }
    return tick;
}

void probe_print(const char* key, int x, int y, int z) {
    const uint32_t s = get_state(g.store, x, y, z);
    char buf[256];
    const int n = mc_reg_state_string(s, buf, sizeof(buf));
    if (n < 0) std::snprintf(buf, sizeof(buf), "<invalid %u>", s);
    std::printf("[redstone-probe] state %s @ (%d,%d,%d) = %s\n", key, x, y, z, buf);
}

uint32_t default_state_of(const char* name) {
    const int32_t b = mc_reg_find_block(name);
    return b < 0 ? 0u : mc_reg_block_default_state(static_cast<uint32_t>(b));
}

uint32_t lever_state(bool powered) {
    uint32_t digits[kMaxProps] = {};
    const PropLayout& l = g.lever.layout;
    digits[static_cast<uint32_t>(g.lever.i_face)] = static_cast<uint32_t>(g.lever.d_floor);
    digits[static_cast<uint32_t>(g.lever.i_facing)] = static_cast<uint32_t>(g.lever.d_north);
    digits[static_cast<uint32_t>(g.lever.i_powered)] = static_cast<uint32_t>(
        powered ? value_digit(l, static_cast<uint32_t>(g.lever.i_powered), "true")
                : value_digit(l, static_cast<uint32_t>(g.lever.i_powered), "false"));
    return compose(l, digits);
}

const FaceDesc* stone_button_desc(void) {
    for (uint32_t i = 0; i < g.button_count; ++i) {
        const char* name = mc_reg_block_name(g.buttons[i].block);
        if (name != nullptr && std::strcmp(name, "stone_button") == 0) return &g.buttons[i];
    }
    return nullptr;
}

uint32_t button_state(const FaceDesc& d, bool powered) {
    uint32_t digits[kMaxProps] = {};
    digits[static_cast<uint32_t>(d.i_face)] = static_cast<uint32_t>(d.d_floor);
    digits[static_cast<uint32_t>(d.i_facing)] = static_cast<uint32_t>(d.d_north);
    digits[static_cast<uint32_t>(d.i_powered)] = static_cast<uint32_t>(
        powered ? value_digit(d.layout, static_cast<uint32_t>(d.i_powered), "true")
                : value_digit(d.layout, static_cast<uint32_t>(d.i_powered), "false"));
    return compose(d.layout, digits);
}

uint32_t torch_state(bool lit) {
    uint32_t digits[kMaxProps] = {};
    const PropLayout& l = g.torch.layout;
    digits[static_cast<uint32_t>(g.torch.i_lit)] = static_cast<uint32_t>(
        lit ? value_digit(l, static_cast<uint32_t>(g.torch.i_lit), "true")
            : value_digit(l, static_cast<uint32_t>(g.torch.i_lit), "false"));
    return compose(l, digits);
}

uint64_t now_ns() {
    return static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch())
            .count());
}

// 场景平移到 Y=100（fixture 世界该高度为空域；与 oracle 的 y=-59 逐格等价）。
constexpr int kSceneY = 100;
constexpr int kLaneA = 0, kLaneB = 3, kLaneB2 = 6, kLaneD1 = 9, kLaneD2 = 12,
              kLaneC1 = 15, kLaneC2 = 18, kLaneG = 21, kLaneE = 24, kLaneF = 27,
              kLaneH = 30, kLaneI = 33, kLaneJ = 36, kLaneK = 39, kLaneL = 42;

int run_probe_scenes(void) {
    const int Y = kSceneY;
    const uint32_t wire_s = default_state_of("redstone_wire");
    const uint32_t lamp_s = default_state_of("redstone_lamp");
    const uint32_t stone_s = default_state_of("stone");
    // A
    probe_put(2, Y, kLaneA, lever_state(true));
    probe_put(3, Y, kLaneA, lamp_s);
    // B
    probe_put(2, Y, kLaneB, lever_state(true));
    for (int x = 3; x <= 19; ++x) probe_put(x, Y, kLaneB, wire_s);
    // B2
    probe_put(2, Y, kLaneB2, lever_state(false));
    for (int x = 3; x <= 19; ++x) probe_put(x, Y, kLaneB2, wire_s);
    // D1
    probe_put(2, Y, kLaneD1, default_state_of("redstone_block"));
    probe_put(3, Y, kLaneD1, wire_s);
    // D2
    probe_put(2, Y, kLaneD2, torch_state(true));
    probe_put(3, Y, kLaneD2, wire_s);
    // C1
    probe_put(2, Y, kLaneC1, lever_state(true));
    probe_put(3, Y, kLaneC1, wire_s);
    probe_put(3, Y, kLaneC1 + 1, lamp_s);
    // C2
    probe_put(3, Y, kLaneC2, lamp_s);
    probe_put(2, Y, kLaneC2, stone_s);
    probe_put(2, Y + 1, kLaneC2, lever_state(true));
    probe_put(3, Y + 1, kLaneC2, wire_s);
    // G
    probe_put(3, Y, kLaneG, wire_s);
    probe_put(6, Y, kLaneG, lamp_s);
    // E
    probe_put(2, Y, kLaneE, lever_state(true));
    probe_put(3, Y, kLaneE, wire_s);
    probe_put(4, Y, kLaneE, stone_s);
    probe_put(4, Y + 1, kLaneE, wire_s);
    // F
    probe_put(2, Y, kLaneF, lever_state(true));
    probe_put(3, Y, kLaneF, wire_s);
    probe_put(3, Y + 1, kLaneF, stone_s);
    // H
    probe_put(2, Y, kLaneH, lever_state(true));
    probe_put(3, Y, kLaneH, wire_s);
    probe_put(4, Y, kLaneH, wire_s);
    probe_put(5, Y, kLaneH, wire_s);
    // I
    probe_put(3, Y, kLaneI, wire_s);
    // J
    const FaceDesc* btn = stone_button_desc();
    if (btn != nullptr) probe_put(2, Y, kLaneJ, button_state(*btn, false));
    // K：线在石头上方 + 侧向灯（强信号穿导体：线上方 -> 石导体 -> 灯）
    probe_put(1, Y, kLaneK, stone_s);        // K.support（拉杆底座）
    probe_put(2, Y, kLaneK, stone_s);        // K.stone
    probe_put(1, Y + 1, kLaneK, lever_state(true));  // K.lever
    probe_put(2, Y + 1, kLaneK, wire_s);     // K.wire（在石头上方）
    probe_put(3, Y, kLaneK, lamp_s);         // K.lamp
    // L：时序对照车道（灯亮/灭 4 tick 延迟在 run_probe_interact_and_delays 里测）
    probe_put(10, Y, kLaneL, lever_state(true));  // L.lever
    probe_put(11, Y, kLaneL, lamp_s);             // L.lamp

    uint64_t tick = 1000;
    tick = probe_settle(tick, 300);
    // /setblock 只通知"被放置块"的邻居，方块自己不会收到 neighborChanged：为了让
    // 灯的评估时机与 oracle（先放灯再 Poke 一次上方方块）一致，这里对 4 个灯做
    // 同样的 "上方放石头->删掉" 强制一次邻居更新（等价于玩家在灯上方动了一下）。
    {
        const int lamp_x[4] = {3, 3, 6, 3};
        const int lamp_z[4] = {kLaneA, kLaneC1 + 1, kLaneG, kLaneK};
        const int lamp_lx[4] = {11, 3, 6, 3};
        (void)lamp_lx;
        for (int i = 0; i < 4; ++i) {
            probe_put(lamp_x[i], Y + 1, lamp_z[i], stone_s);
            probe_put(lamp_x[i], Y + 1, lamp_z[i], 0u);
        }
        // L 车道灯同样 poke
        probe_put(11, Y + 1, kLaneL, stone_s);
        probe_put(11, Y + 1, kLaneL, 0u);
        tick = probe_settle(tick, 300);
    }
    // H：删中段 wire(4,Y,30) -> 收敛
    probe_put(4, Y, kLaneH, 0u);
    tick = probe_settle(tick, 300);
    // I：补邻居 wire(4,Y,33) -> 收敛
    probe_put(4, Y, kLaneI, wire_s);
    tick = probe_settle(tick, 300);

    // ---- 场景状态输出（key 与 oracle_golden.json 一一对应）----
    probe_print("A.lever", 2, Y, kLaneA);
    probe_print("A.lamp", 3, Y, kLaneA);
    for (int x = 3; x <= 19; ++x) {
        char key[64];
        std::snprintf(key, sizeof(key), "B.wire_x%d", x);
        probe_print(key, x, Y, kLaneB);
    }
    probe_print("B.lever", 2, Y, kLaneB);
    for (int x = 3; x <= 19; ++x) {
        char key[64];
        std::snprintf(key, sizeof(key), "B2.wire_x%d", x);
        probe_print(key, x, Y, kLaneB2);
    }
    probe_print("B2.lever", 2, Y, kLaneB2);
    probe_print("D1.block", 2, Y, kLaneD1);
    probe_print("D1.wire", 3, Y, kLaneD1);
    probe_print("D2.torch", 2, Y, kLaneD2);
    probe_print("D2.wire", 3, Y, kLaneD2);
    probe_print("C1.lever", 2, Y, kLaneC1);
    probe_print("C1.wire", 3, Y, kLaneC1);
    probe_print("C1.lamp", 3, Y, kLaneC1 + 1);
    probe_print("C2.lamp", 3, Y, kLaneC2);
    probe_print("C2.stone", 2, Y, kLaneC2);
    probe_print("C2.lever", 2, Y + 1, kLaneC2);
    probe_print("C2.wire", 3, Y + 1, kLaneC2);
    probe_print("G.wire", 3, Y, kLaneG);
    probe_print("G.lamp", 6, Y, kLaneG);
    probe_print("E.lever", 2, Y, kLaneE);
    probe_print("E.lower_wire", 3, Y, kLaneE);
    probe_print("E.stone", 4, Y, kLaneE);
    probe_print("E.upper_wire", 4, Y + 1, kLaneE);
    probe_print("F.lever", 2, Y, kLaneF);
    probe_print("F.wire", 3, Y, kLaneF);
    probe_print("F.stone", 3, Y + 1, kLaneF);
    probe_print("H.lever", 2, Y, kLaneH);
    probe_print("H.wire_x3", 3, Y, kLaneH);
    probe_print("H.wire_x4", 4, Y, kLaneH);
    probe_print("H.wire_x5", 5, Y, kLaneH);
    probe_print("I.wire_x3", 3, Y, kLaneI);
    probe_print("I.wire_x4", 4, Y, kLaneI);
    if (btn != nullptr) probe_print("J.button", 2, Y, kLaneJ);
    probe_print("L.lever", 10, Y, kLaneL);
    probe_print("L.lamp", 11, Y, kLaneL);
    probe_print("K.support", 1, Y, kLaneK);
    probe_print("K.stone", 2, Y, kLaneK);
    probe_print("K.lever", 1, Y + 1, kLaneK);
    probe_print("K.wire", 2, Y + 1, kLaneK);
    probe_print("K.lamp", 3, Y, kLaneK);
    return 0;
}

// ---------------------------------------------------------------------------
// 性能：15 格线传播（单 tick 结算整条线）/ 100 活跃元件 / 引擎固定下限
// ---------------------------------------------------------------------------
void run_probe_perf_15line(void) {
    const int Y = 120;
    const uint32_t wire_s = default_state_of("redstone_wire");
    probe_put(1, Y, 0, lever_state(false));
    for (int x = 2; x <= 17; ++x) probe_put(x, Y, 0, wire_s);
    uint64_t tick = 20000;
    tick = probe_settle(tick, 300);
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;
    uint64_t sum_ns = 0, best_ns = UINT64_MAX, worst_ns = 0;
    constexpr int kPerfRounds = 48;
    uint64_t samples[kPerfRounds] = {};
    const int rounds = kPerfRounds;
    bool settled_one_tick = true;
    for (int r = 0; r < rounds; ++r) {
        {
            const uint32_t old_on = get_state(g.store, 1, Y, 0);
            const uint32_t off = lever_state(false);
            (void)mc_store_apply_silent(g.store, 1, Y, 0, off);
            (void)mc_world_updates_notify(1, Y, 0, old_on, off);
            tick = probe_settle(tick, 300);
        }
        {
            const uint32_t old_off = get_state(g.store, 1, Y, 0);
            const uint32_t on = lever_state(true);
            if (mc_store_apply_silent(g.store, 1, Y, 0, on) == 0) break;
            (void)mc_world_updates_notify(1, Y, 0, old_off, on);
            const uint64_t t0 = now_ns();
            (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
            const uint64_t dt = now_ns() - t0;
            unsigned pending_after = 0;
            {
                mc_world_update_stats st{};
                mc_world_updates_stats(&st);
                pending_after = st.pending;
            }
            if (pending_after != 0u) settled_one_tick = false;
            tick = probe_settle(tick + 1, 300);
            samples[r] = dt;
            sum_ns += dt;
            if (dt < best_ns) best_ns = dt;
            if (dt > worst_ns) worst_ns = dt;
        }
    }
    // 排序取样（median 对 JVM GC/调度抖动稳健；avg 会被单个 400 µs 停顿拖高）
    for (int i = 0; i < rounds; ++i) {
        for (int j = i + 1; j < rounds; ++j) {
            if (samples[j] < samples[i]) {
                const uint64_t t = samples[i];
                samples[i] = samples[j];
                samples[j] = t;
            }
        }
    }
    const uint64_t median_ns = samples[rounds / 2];
    const uint64_t p95_ns = samples[(rounds * 95) / 100];
    std::printf("[redstone-probe] perf 15line rounds=%d single_tick_settled=%d "
                "median_us=%.2f avg_us=%.2f best_us=%.2f p95_us=%.2f worst_us=%.2f\n",
                rounds, settled_one_tick ? 1 : 0,
                static_cast<double>(median_ns) / 1000.0,
                static_cast<double>(sum_ns) / rounds / 1000.0,
                static_cast<double>(best_ns) / 1000.0,
                static_cast<double>(p95_ns) / 1000.0,
                static_cast<double>(worst_ns) / 1000.0);
    for (int x = 2; x <= 17; ++x) {
        char key[64];
        std::snprintf(key, sizeof(key), "P15.wire_x%d", x);
        probe_print(key, x, Y, 0);
    }
}

void run_probe_perf_100(void) {
    const int Y = 140;
    const uint32_t wire_s = default_state_of("redstone_wire");
    for (int lane = 0; lane < 10; ++lane) {
        const int z = lane * 2;
        probe_put(1, Y, z, lever_state(false));
        for (int x = 2; x <= 11; ++x) probe_put(x, Y, z, wire_s);
    }
    uint64_t tick = 30000;
    tick = probe_settle(tick, 400);
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;
    constexpr int kPerfRounds = 48;
    uint64_t samples[kPerfRounds] = {};
    const int rounds = kPerfRounds;
    uint64_t sum_ns = 0, best_ns = UINT64_MAX, worst_ns = 0;
    for (int r = 0; r < rounds; ++r) {
        for (int lane = 0; lane < 10; ++lane) {
            const int z = lane * 2;
            const uint32_t old = get_state(g.store, 1, Y, z);
            const uint32_t off = lever_state(false);
            (void)mc_store_apply_silent(g.store, 1, Y, z, off);
            (void)mc_world_updates_notify(1, Y, z, old, off);
        }
        tick = probe_settle(tick, 400);
        for (int lane = 0; lane < 10; ++lane) {
            const int z = lane * 2;
            const uint32_t old = get_state(g.store, 1, Y, z);
            const uint32_t on = lever_state(true);
            (void)mc_store_apply_silent(g.store, 1, Y, z, on);
            (void)mc_world_updates_notify(1, Y, z, old, on);
        }
        const uint64_t t0 = now_ns();
        (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
        const uint64_t dt = now_ns() - t0;
        tick = probe_settle(tick + 1, 400);
        samples[r] = dt;
        sum_ns += dt;
        if (dt < best_ns) best_ns = dt;
        if (dt > worst_ns) worst_ns = dt;
    }
    for (int i = 0; i < rounds; ++i) {
        for (int j = i + 1; j < rounds; ++j) {
            if (samples[j] < samples[i]) {
                const uint64_t t = samples[i];
                samples[i] = samples[j];
                samples[j] = t;
            }
        }
    }
    const uint64_t median_ns = samples[rounds / 2];
    std::printf("[redstone-probe] perf 100elements rounds=%d median_us=%.2f avg_us=%.2f "
                "best_us=%.2f worst_us=%.2f\n",
                rounds, static_cast<double>(median_ns) / 1000.0,
                static_cast<double>(sum_ns) / rounds / 1000.0,
                static_cast<double>(best_ns) / 1000.0,
                static_cast<double>(worst_ns) / 1000.0);
    // 引擎固定下限：100 条待更新条目（规则快速拒绝，全是石头邻居）的单 tick 成本。
    const uint32_t stone_s = default_state_of("stone");
    for (int i = 0; i < 100; ++i) {
        probe_put(i, 160, 0, stone_s);
        (void)mc_world_updates_notify(i, 160, 0, 0u, stone_s);
    }
    uint64_t base_sum = 0;
    for (int r = 0; r < rounds; ++r) {
        for (int i = 0; i < 100; ++i) {
            (void)mc_world_updates_notify(i, 160, 0, stone_s, stone_s);
        }
        const uint64_t t0 = now_ns();
        (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
        base_sum += now_ns() - t0;
        ++tick;
    }
    std::printf("[redstone-probe] perf engine_floor_100_entries avg_us=%.2f\n",
                static_cast<double>(base_sum) / rounds / 1000.0);
}

// ---------------------------------------------------------------------------
// 交互/延迟刻端到端：拉杆→灯亮；灯 4 tick 关断；按钮恰好 20 tick 复位
// ---------------------------------------------------------------------------
void run_probe_interact_and_delays(void) {
    const int Y = 180;
    probe_put(2, Y, 0, lever_state(false));
    probe_put(3, Y, 0, default_state_of("redstone_lamp"));
    uint64_t tick = 50000;
    tick = probe_settle(tick, 100);
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;

    uint32_t new_state = 0;
    if (mc_redstone_interact(g.store, 2, Y, 0, &new_state) != 1) {
        std::printf("[redstone-probe] FAIL lever interact not handled\n");
        return;
    }
    {
        const uint32_t old = get_state(g.store, 2, Y, 0);
        (void)mc_store_apply_silent(g.store, 2, Y, 0, new_state);
        (void)mc_world_updates_notify(2, Y, 0, old, new_state);
    }
    tick = probe_settle(tick, 100);
    probe_print("L.lamp_after_lever_on", 3, Y, 0);

    if (mc_redstone_interact(g.store, 2, Y, 0, &new_state) != 1) {
        std::printf("[redstone-probe] FAIL lever interact(off) not handled\n");
        return;
    }
    {
        const uint32_t old = get_state(g.store, 2, Y, 0);
        (void)mc_store_apply_silent(g.store, 2, Y, 0, new_state);
        (void)mc_world_updates_notify(2, Y, 0, old, new_state);
    }
    // 从拉杆变化被处理的这一 tick 起算：+3 仍亮，+4 灭（vanilla scheduleTick(4)）
    const uint64_t off_start = tick;
    for (int i = 0; i < 4; ++i) (void)mc_world_updates_tick(tick + i, &wi, nullptr, nullptr);
    const uint32_t lit_at3 = get_state(g.store, 3, Y, 0);
    tick += 4;
    (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
    ++tick;
    const uint32_t lit_at4 = get_state(g.store, 3, Y, 0);
    char b3[200] = {0}, b4[200] = {0};
    (void)mc_reg_state_string(lit_at3, b3, sizeof(b3));
    (void)mc_reg_state_string(lit_at4, b4, sizeof(b4));
    std::printf("[redstone-probe] lamp_off_delay start_tick=%llu lit_at_start_plus3=%s "
                "lit_at_start_plus4=%s\n",
                static_cast<unsigned long long>(off_start), b3, b4);

    const FaceDesc* btn = stone_button_desc();
    if (btn != nullptr) {
        probe_put(2, Y, 2, button_state(*btn, false));
        tick = probe_settle(tick, 100);
        uint32_t btn_new = 0;
        if (mc_redstone_interact(g.store, 2, Y, 2, &btn_new) != 1) {
            std::printf("[redstone-probe] FAIL button interact not handled\n");
            return;
        }
        {
            const uint32_t old = get_state(g.store, 2, Y, 2);
            (void)mc_store_apply_silent(g.store, 2, Y, 2, btn_new);
            (void)mc_world_updates_notify(2, Y, 2, old, btn_new);
        }
        const uint64_t press_tick = tick;
        mc_redstone_tick_pump(press_tick);  // 排 press_tick+20 的复位刻
        {
            mc_world_update_stats st{};
            mc_world_updates_stats(&st);
            std::printf("[redstone-probe] button pump: scheduled_total=%llu pending=%u "
                        "press_tick=%llu\n",
                        static_cast<unsigned long long>(st.scheduled), st.pending,
                        static_cast<unsigned long long>(press_tick));
        }
        // 先让邻居更新结算（不消耗到 20 tick）
        for (int i = 0; i < 2; ++i) {
            (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
            ++tick;
        }
        probe_print("J.button_pressed", 2, Y, 2);
        while (tick <= press_tick + 19) {
            (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
            ++tick;
        }
        probe_print("J.button_at_press_plus19", 2, Y, 2);
        (void)mc_world_updates_tick(press_tick + 20, &wi, nullptr, nullptr);
        tick = press_tick + 21;
        probe_print("J.button_at_press_plus20", 2, Y, 2);
        std::printf("[redstone-probe] button_press_tick=%llu release_tick=%llu delta=20\n",
                    static_cast<unsigned long long>(press_tick),
                    static_cast<unsigned long long>(press_tick + 20));
        probe_put(2, Y, 2, 0u);
    }
}

}  // namespace

// ---------------------------------------------------------------------------
//  网络验收种子：拉杆 + 15 格红石线（x=48 拉杆 / x=49..63 线 / y=-59 / z=42）
// ---------------------------------------------------------------------------
extern "C" int mc_redstone_seed_net_demo(struct mc_chunk_store* store) {
    if (!g.ready || store == nullptr) return -1;
    const int y = -59;
    const int z = 42;
    const uint32_t old_lever = get_state(store, 48, y, z);
    const uint32_t lever_s = lever_state(false);
    if (mc_store_apply_silent(store, 48, y, z, lever_s) == 0) return -1;
    (void)mc_world_updates_notify(48, y, z, old_lever, lever_s);
    const uint32_t wire_s = mc_reg_block_default_state(static_cast<uint32_t>(
        mc_reg_find_block("redstone_wire")));
    for (int x = 49; x <= 63; ++x) {
        const uint32_t old = get_state(store, x, y, z);
        if (mc_store_apply_silent(store, x, y, z, wire_s) == 0) return -1;
        (void)mc_world_updates_notify(x, y, z, old, wire_s);
    }
    std::printf("[redstone-net-seed] lever @ (48,%d,%d) powered=false; wire x=49..63\n", y, z);
    return 0;
}

extern "C" int mc_redstone_probe_run(struct mc_chunk_store* store) {
    if (!g.ready || store == nullptr) {
        std::printf("[redstone-probe] skipped: not ready/store\n");
        return -1;
    }
    g_saved_count = 0;
    (void)run_probe_scenes();
    run_probe_perf_15line();
    run_probe_perf_100();
    run_probe_interact_and_delays();
    probe_restore();
    mc_redstone_stats stats{};
    mc_redstone_stats_get(&stats);
    std::printf("[redstone-probe] stats wire_evals=%llu wire_writes=%llu lamp_writes=%llu "
                "lamp_off_sched=%llu lamp_off_dedup=%llu button_presses=%llu "
                "button_releases=%llu lever_toggles=%llu\n",
                static_cast<unsigned long long>(stats.wire_evals),
                static_cast<unsigned long long>(stats.wire_writes),
                static_cast<unsigned long long>(stats.lamp_writes),
                static_cast<unsigned long long>(stats.lamp_off_sched),
                static_cast<unsigned long long>(stats.lamp_off_dedup),
                static_cast<unsigned long long>(stats.button_presses),
                static_cast<unsigned long long>(stats.button_releases),
                static_cast<unsigned long long>(stats.interact_lever));
    return 0;
}
