// ============================================================================
//  mcchajian bridge ABI v1  —— 冻结契约，任何改动必须版本号 +1 并全量回归
// ============================================================================
//  设计要点
//  1) 头部与记录全部由 uint64 组成 -> 偏移在各编译器/平台上完全一致，Java 侧可硬编码偏移
//  2) 单生产者（Java tick 线程）/ 单消费者（C++ 宿主）ring，无锁，靠 release/acquire 序
//  3) Java 侧读世界/写命令均为 0 次 JNI；JNI 只保留少量控制面调用
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>

#define MC_BRIDGE_ABI_VERSION 1u
#define MC_BRIDGE_HEADER_BYTES 128u
#define MC_BRIDGE_RECORD_BYTES 32u
#define MC_BRIDGE_DEFAULT_COMMAND_CAPACITY 1024u
#define MC_BRIDGE_DEFAULT_EVENT_CAPACITY 1024u

// ---------------------------------------------------------------- 头部布局
// offset 字段            说明
// 0      abi_version     必须等于 MC_BRIDGE_ABI_VERSION
// 8      total_bytes     整个桥区总字节数
// 16     tick_index      宿主当前 tick（0-based；begin_tick 后可见）
// 24     events_pushed   已推入事件数（宿主写）
// 32     commands_pushed 已推入命令数（Java 写，release）
// 40     commands_consumed 已消费命令数（宿主写，release）
// 48     event_capacity  事件环容量（2 的幂）
// 56     event_offset    事件环起始偏移（相对 base）
// 64     ring_capacity   命令环容量（2 的幂）
// 72     ring_offset     命令环起始偏移（相对 base）
// 80     ring_record_size 命令记录字节数（= 32）
// 88     heartbeat_us    宿主心跳（微秒，可选）
// 96..127 reserved
struct mc_bridge_header {
    std::uint64_t abi_version;
    std::uint64_t total_bytes;
    std::uint64_t tick_index;
    std::uint64_t events_pushed;
    std::uint64_t commands_pushed;
    std::uint64_t commands_consumed;
    std::uint64_t event_capacity;
    std::uint64_t event_offset;
    std::uint64_t ring_capacity;
    std::uint64_t ring_offset;
    std::uint64_t ring_record_size;
    std::uint64_t heartbeat_us;
    std::uint64_t reserved[4];
};
static_assert(sizeof(mc_bridge_header) == MC_BRIDGE_HEADER_BYTES, "header must be 128 bytes");
static_assert(offsetof(mc_bridge_header, tick_index) == 16, "offset freeze");
static_assert(offsetof(mc_bridge_header, commands_pushed) == 32, "offset freeze");
static_assert(offsetof(mc_bridge_header, ring_offset) == 72, "offset freeze");

// ---------------------------------------------------------------- 记录
// 命令（Java -> C++）：op / a / b / seq
//   op 1 = CMD_LOG（a = tick，b = 0）：仅用于 P0 冒烟，宿主打印后丢弃
struct mc_command {
    std::uint64_t op;
    std::uint64_t a;
    std::uint64_t b;
    std::uint64_t seq;
};

// 事件（C++ -> Java）：type / a / b / 保留
//   type 1 = EV_TICK（a = tick）
struct mc_event {
    std::uint64_t type;
    std::uint64_t a;
    std::uint64_t b;
    std::uint64_t reserved;
};
static_assert(sizeof(mc_command) == MC_BRIDGE_RECORD_BYTES, "command record 32 bytes");
static_assert(sizeof(mc_event) == MC_BRIDGE_RECORD_BYTES, "event record 32 bytes");

// 事件类型（**append-only**：既有 type 的语义/记录布局永不变；新需求只追加新 type）。
//   1 = EV_TICK    ：begin_tick 每 tick 一条；a=tick，b=世界哈希低 64（无装载世界为 0）
//   2 = EV_BLOCK   ：64³ 覆盖层提交逐条；a=index，b=新 state，reserved=应用前旧 state
//   3 = EV_BLOCK2  ：真实世界坐标（store 写入/commit/网络破块）；a=坐标位打包，
//                    b=新 state，reserved=应用前旧 state（契约 store-event-v1 §1）
//   4 = EV_BLOCK_PLACE（P1-14）：**仅网络放块（0x3F use_item_on）**；在 3 的字段上
//                    **只追加高位字段**，低 16 位语义与 type 3 完全一致：
//                      a        : 坐标位打包（与 type 3 逐位相同）
//                      b        : 新 state（0..15）
//                                 | 主手物品 registry id（16..31，0xFFFF=未知）
//                                 | 放置面 Direction.get3DDataValue()（32..34，0..5）
//                                 | 扣 1 后剩余数量（35..46，0..4095）
//                      reserved : 应用前旧 state（0..15）
//                                 | 玩家实体 id（16..47，i32；0xFFFFFFFF=未知）
//                    记录仍是 32 B、头部/环布局与 ABI v1 **逐字节不变**，故 ABI 版本
//                    不 +1（旧消费者读到 type=4 会按未知类型跳过，不会误读 type 3）。
//   5 = EV_BLOCK2_WIDE（P0-坐标修复，2026-12-11）：type 3 的**宽坐标**版本。
//                    type 3 的 a 只用了 x:6 / z:6 / y+64:9 位（x&63、z&63）→ 真实坐标
//                    被截断到 0..63，插件事件坐标错位（P0 数据完整性缺陷）。本 type
//                    复用记录里**本来就是 u64 的 a 字段**，改成三轴全宽打包：
//                      a[0..25]  : x，26 位有符号补码（-33,554,432..33,554,431，
//                                  覆盖 MC 世界 ±29,999,999）
//                      a[26..51] : z，同上
//                      a[52..60] : (y+64)，9 位（y ∈ [-64,319]，与 type 3 相同）
//                      a[61..63] : 保留（必须为 0）
//                    b/reserved 语义与 type 3 完全相同（新 state / 应用前旧 state）。
//                    **append-only 扩展（玩家身份）**：reserved 的低 16 位仍是应用前旧
//                    state（逐位不变），**高 16..47 位**追加"此次破块的玩家网络实体 id"
//                    （i32；0 = 未知，legacy 生产点如 store 覆盖层 commit 无连接上下文）。
//                    旧消费者只读低 16 位，因此记录布局/ABI v1 逐字节不变、版本不 +1。
//   6 = EV_BLOCK_PLACE_WIDE（P0-坐标修复）：type 4 的宽坐标版本。a 位布局同上
//                    （type 5），b/reserved 字段与 type 4 完全相同（物品/面/余量/
//                    实体 id 全部沿用 type 4 的位布局）。
//   7 = EV_ENTITY_DAMAGE（事件生产者修复，2026-12-11）：**真实客户端攻击实体**的伤害
//                    事件（serverbound Use Entity 0x19, mouse=attack）。C++ 网络层在
//                    tick 线程用 mc_combat_attack 结算后推入，Java 派发真实 Bukkit
//                    EntityDamageEvent，可取消（取消 -> JNI 回滚血量/死亡位/无敌帧）。
//                      a        : 受害者网络实体 id（0..31，i32）
//                                 | 攻击者网络实体 id（32..63，i32）
//                      b        : 伤害值千分位整数（0..31，u32，damage*1000 四舍五入）
//                                 | 结算结果（32..33：0=HIT 存活，1=KILL 致死）
//                      reserved : 事件前血量千分位（0..31，u32；回滚目标血量）
//                                 | 保留（32..63，必须为 0）
//                    记录仍是 32 B、头部/环布局与 ABI v1 逐字节不变（append-only 新 type，
//                    旧消费者按未知类型跳过；ABI 版本不 +1）。
//    记录仍是 32 B、头部/记录布局与 ABI v1 逐字节不变 → 不 +1 版本；旧消费者读到
//    type 5/6 按未知类型跳过（不会误读 type 3/4），新消费者双解码兼容 type 3/4。
enum : std::uint64_t {
    MC_CMD_LOG = 1,
    MC_EV_TICK = 1,
    MC_EV_BLOCK = 2,
    MC_EV_BLOCK2 = 3,
    MC_EV_BLOCK_PLACE = 4,
    MC_EV_BLOCK2_WIDE = 5,
    MC_EV_BLOCK_PLACE_WIDE = 6,
    MC_EV_ENTITY_DAMAGE = 7,
};

// ---------------------------------------------------------------- type 7 位域
// 受害者/攻击者网络实体 id（mc_event.a 低/高 32 位）与伤害/结果/事件前血量。
// Java 侧 Bootstrap.drainEvents 与此逐位一致；伤害以**千分位整数**承载（避免把
// double 塞进整型记录），1000 = 1.0 点伤害（vanilla 空手攻击 1.0）。
inline constexpr std::uint64_t MC_ENTITY_DAMAGE_ID_MASK = 0xFFFFFFFFULL;
inline constexpr std::uint64_t MC_ENTITY_DAMAGE_ATTACKER_SHIFT = 32ULL;
inline constexpr std::uint64_t MC_ENTITY_DAMAGE_KILLED_SHIFT = 32ULL;
inline constexpr std::uint64_t MC_ENTITY_DAMAGE_RESULT_MASK = 0x3ULL;
inline constexpr std::uint64_t MC_ENTITY_DAMAGE_HEALTH_MASK = 0xFFFFFFFFULL;
/** 伤害值千分位 -> double（1000 = 1.0）。 */
inline constexpr double mc_bridge_damage_milli_to_double(std::uint64_t milli) noexcept {
    return static_cast<double>(milli & MC_ENTITY_DAMAGE_ID_MASK) / 1000.0;
}
/** 血量千分位 -> double。 */
inline constexpr double mc_bridge_health_milli_to_double(std::uint64_t milli) noexcept {
    return static_cast<double>(milli & MC_ENTITY_DAMAGE_HEALTH_MASK) / 1000.0;
}

// ---------------------------------------------------------------- 宽坐标位打包
// type 5/6 的 a 字段（= mc_event.a，u64）唯一真源。Java 侧
// EventRing.decodeX/Y/Z 与此逐位一致；契约 docs/contracts/event-dual-decode-v1.md §1。
// 旧 type 3/4 的 6 位坐标公式**保持原样**（append-only：不改变既有 type 语义）。
inline constexpr std::uint64_t MC_BLOCK_POS_AXIS_MASK = 0x3FFFFFFULL;  // 26 位
inline constexpr std::uint64_t MC_BLOCK_POS_Z_SHIFT = 26ULL;
inline constexpr std::uint64_t MC_BLOCK_POS_Y_SHIFT = 52ULL;
inline constexpr std::uint64_t MC_BLOCK_POS_Y_MASK = 0x1FFULL;         // 9 位

// a[61] = 来源标记：1 = **网络破块**（serverbound STOP_DESTROY，携带真实玩家动作）；
// 0 = store 写入/覆盖层 commit（Java 直写等，无玩家动作）。用于把"插件是否允许掉落"
// 只绑定到真实网络破块（见 Bootstrap.dispatchBukkit2 与 acceptor sweep），避免
// store 事件误消费网络破块的下行抑制登记。a[62..63] 仍保留（保持 0）。
inline constexpr std::uint64_t MC_BLOCK_POS_FLAG_NETWORK = 0x2000000000000000ULL;

constexpr std::uint64_t mc_bridge_pack_block_pos(int x, int y, int z,
                                                  bool network_origin = false) noexcept {
    // 负数经 uint64 按补码取低 26 位；y 先 +64 再取 9 位（越界值由调用方保证在域内）。
    return (static_cast<std::uint64_t>(x) & MC_BLOCK_POS_AXIS_MASK) |
           ((static_cast<std::uint64_t>(z) & MC_BLOCK_POS_AXIS_MASK) << MC_BLOCK_POS_Z_SHIFT) |
           ((static_cast<std::uint64_t>(y + 64) & MC_BLOCK_POS_Y_MASK) << MC_BLOCK_POS_Y_SHIFT) |
           (network_origin ? MC_BLOCK_POS_FLAG_NETWORK : 0ULL);
}

constexpr bool mc_bridge_block_pos_is_network(std::uint64_t a) noexcept {
    return (a & MC_BLOCK_POS_FLAG_NETWORK) != 0ULL;
}

// 是否落在 **legacy type 3/4 的 6 位坐标窗口**（x,z ∈ [0,63]、y ∈ [-64,319]）。
// store 写入/覆盖层 commit 在这种坐标上仍发 legacy type 3（逐位保持冻结契约
// store-event-v1 §1 的 a=x|z<<6|(y+64)<<12，既有消费者/门禁不受影响），
// 只有超出窗口的坐标才发 type 5（宽坐标）—— 两者都不再截断真实坐标。
constexpr bool mc_bridge_block_pos_fits_legacy(int x, int y, int z) noexcept {
    return x >= 0 && x <= 63 && z >= 0 && z <= 63 && y >= -64 && y <= 319;
}

// legacy type 3/4 打包（仅用于 fits_legacy 的坐标；公式与 frozen 契约一致）。
constexpr std::uint64_t mc_bridge_pack_block_pos_legacy(int x, int y, int z) noexcept {
    return (static_cast<std::uint64_t>(x & 63) |
            (static_cast<std::uint64_t>(z & 63) << 6U) |
            (static_cast<std::uint64_t>(y + 64) << 12U));
}

constexpr int mc_bridge_unpack_block_x(std::uint64_t a) noexcept {
    const std::uint64_t u = a & MC_BLOCK_POS_AXIS_MASK;
    return (u & 0x2000000ULL) ? static_cast<int>(u) - 0x4000000 : static_cast<int>(u);
}

constexpr int mc_bridge_unpack_block_z(std::uint64_t a) noexcept {
    return mc_bridge_unpack_block_x(a >> MC_BLOCK_POS_Z_SHIFT);
}

constexpr int mc_bridge_unpack_block_y(std::uint64_t a) noexcept {
    return static_cast<int>((a >> MC_BLOCK_POS_Y_SHIFT) & MC_BLOCK_POS_Y_MASK) - 64;
}

// 编译期反证：三轴覆盖全部真实域（含负数、±16M 级），且 bit61..63 保持 0。
static_assert(mc_bridge_unpack_block_x(mc_bridge_pack_block_pos(70, -60, 70)) == 70,
              "pack/unpack x");
static_assert(mc_bridge_unpack_block_y(mc_bridge_pack_block_pos(70, -60, 70)) == -60,
              "pack/unpack y");
static_assert(mc_bridge_unpack_block_z(mc_bridge_pack_block_pos(-100, -60, 200)) == 200,
              "pack/unpack z");
static_assert(mc_bridge_unpack_block_x(mc_bridge_pack_block_pos(-100, -60, 200)) == -100,
              "pack/unpack negative x");
static_assert(mc_bridge_unpack_block_x(mc_bridge_pack_block_pos(1000, -60, -500)) == 1000,
              "pack/unpack 1000");
static_assert(mc_bridge_unpack_block_z(mc_bridge_pack_block_pos(1000, -60, -500)) == -500,
              "pack/unpack -500");
static_assert(mc_bridge_unpack_block_y(mc_bridge_pack_block_pos(0, 319, 0)) == 319,
              "pack/unpack y max");
static_assert(mc_bridge_unpack_block_y(mc_bridge_pack_block_pos(0, -64, 0)) == -64,
              "pack/unpack y min");
static_assert((mc_bridge_pack_block_pos(-33554432, -64, 33554431) >> 61ULL) == 0ULL,
              "bits 61..63 reserved must stay 0 for non-network origin");
static_assert(mc_bridge_block_pos_is_network(
                  mc_bridge_pack_block_pos(70, -60, 70, true)),
              "network-origin flag pack");
static_assert(!mc_bridge_block_pos_is_network(mc_bridge_pack_block_pos(70, -60, 70)),
              "store-origin has no network flag");
static_assert(mc_bridge_unpack_block_x(
                  mc_bridge_pack_block_pos(-100, -60, 200, true)) == -100,
              "flag must not disturb x decode");

// ---------------------------------------------------------------- C 接口
// 由 native/src/bridge 实现；host 与 JNI 导出共用
#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_bridge mc_bridge;

// 创建/销毁。返回的桥区地址通过 mc_bridge_base() 取得（交给 Java）
mc_bridge* mc_bridge_create(std::size_t command_capacity, std::size_t event_capacity);
void       mc_bridge_destroy(mc_bridge* b);

void*      mc_bridge_base(mc_bridge* b);
std::size_t mc_bridge_bytes(mc_bridge* b);

// host 在创建后登记为"当前桥"，供 JNI 导出函数使用（P0 单桥单进程）
void       mc_bridge_set_current(mc_bridge* b);
mc_bridge* mc_bridge_current(void);

// tick 生命周期
void       mc_bridge_begin_tick(mc_bridge* b, std::uint64_t tick_index);

// 事件推送（宿主线程）
void       mc_bridge_push_event(mc_bridge* b, const mc_event* ev);
// 1-based ring sequence, or zero if admission failed. The 32-byte record and
// the existing publisher ABI do not change. Consumers match by watermark.
std::uint64_t mc_bridge_push_tracked_event(mc_bridge* b, const mc_event* ev);

// 命令消费（宿主线程，tick 末调用）；返回实际消费条数
std::size_t mc_bridge_drain_commands(mc_bridge* b, mc_command* out, std::size_t max);

#ifdef __cplusplus
}
#endif