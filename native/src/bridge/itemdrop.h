// ============================================================================
//  掉落物实体（P1-10 / ITEMDROP1）—— 布局 + C API
//
//  铁律（只增不减 / 不伪造）：
//    * `entitypool.h` 的 48 B 槽布局与 64 槽容量是**冻结契约**，一个字节都不改；
//    * 掉落物需要 itemId + count + 可选 NBT 等**额外数据**，48 B 放不下，
//      故按 `combat-sidecar-v1`（COMBATM1）同一模式做**并行 SoA 侧车**：
//      本表是独立静态存储（alignas(64)、进程内地址稳定、绝不重分配），
//      带显式 magic/abi 版本；老读者读前 3,072 B 的池，行为逐字节不变。
//
//  ---------------------------------------------------------------------------
//  1) 为什么不是"池里再开 64 个 item 槽"
//
//  冻结契约的池容量是 64 槽（docs/contracts/entity-pool-v1.md §2.1/§2.2），
//  而一次挖矿/战斗的掉落物经常同时超过 64 个（vanilla 物品实体上限远高于此）。
//  若把 item 塞进 64 槽池，第 65 个掉落物就静默丢失。遗留计划 §P1-11 明确允许
//  "实体池加 item 类型槽（复用 48B 布局**或新表**）" —— 本模块选"新表"：
//
//      * 池（64 × 48 B，冻结）           = 玩家/僵尸等"有 48 B 状态就够"的实体；
//      * ITEMDROP 表（4096 槽，本模块）   = 掉落物实体（含 48 B 核心 + 64 B 扩展）。
//
//  但 item **仍然是实体**：`mc_entity_type_item` 是它的类型分类（网络层
//  Add Entity 的 type=71 / Bukkit EntityType.ITEM），且它的 wire entity_id 从
//  **与实体池同一个分配器**取号（`mc_entity_alloc_id()`），保证同一客户端看到
//  的实体 id 全局唯一（池实体与掉落物混发 Add Entity 不会撞 id）。
//
//  2) 每槽布局（核心 48 B 与冻结池槽**逐字节同布局**，便于通用访问器/Java 复用）
//
//      core 数组（stride = 48 B，与 EntitySlot 同布局）：
//        +0  u32 id          （wire entity id；0 = 空槽，0xFFFFFFFF = 正在分配）
//        +4  u32 type        （恒 = mc_entity_type_item = 2）
//        +8  f64 x
//        +16 f64 y
//        +24 f64 z
//        +32 f64 health      （vanilla ItemEntity 默认 5.0）
//        +40 u32 dead        （0/1）
//        +44 u32 reserved    （0）
//
//      extra 数组（stride = 64 B，并行 SoA）：
//        +0  i32 item_id      （**网络物品 registry id**，774 原版 1..1504 或服务端已注册的扩展 id）
//        +4  i32 count        （1..max_stack(64)）
//        +8  u32 pickup_delay （剩余不可拾取 tick；方块破坏/World.dropItem = 10，
//                             玩家主动 Q 丢 = 40，见 MC_ITEMDROP_THROWN_PICKUP_DELAY）
//        +12 u32 age_ticks    （存活 tick；>= 6000 消失 = 5 分钟）
//        +16 f64 vx
//        +24 f64 vy
//        +32 f64 vz
//        +40 f64 fall_distance
//        +48 u32 nbt_len      （可选 NBT/DataComponent 原始字节长度，0 = 无）
//        +52 u32 flags        （bit0 = on_ground）
//        +56 u32 fire_ticks   （燃烧剩余 tick）
//        +60 u32 thrower_entity_id（投掷者 wire entity id；0 = 无。vanilla ItemEntity.thrower
//                             等价记录——只用于 getOwner()/THROWN_ITEM_PICKED_UP_BY_PLAYER
//                             语义，**不参与拾取判定**；1.21.11 的 playerTouch 只看
//                             pickup_delay/target，见文件末"明确简化"）
//
//      nbt 池：4096 × 4096 B（每槽 4096 B 上限；超长 → 明确返回 -1，绝不截断）
//              （B2：存的是掉落物 ItemStack 的 **DataComponentPatch 字节本体**；
//               网络层 Set Entity Data 0x61 直接追加它，Java 侧解码还原子物品组件）
//
//  3) 侧车整块（唯一实例在 itemdrop.cpp，alignas(64)）：
//
//        +0      header（128 B）
//        +128    core[capacity]     （4096 × 48 = 196,608 B）
//        +196736 extra[capacity]    （4096 × 64 = 262,144 B）
//        +458880 nbt[capacity][4096]（16,777,216 B）
//        合计 = 128 + 196,608 + 262,144 + 16,777,216 = 17,236,096 B
//
//  4) Java 定位：宿主在 **JVM 创建之前**经 `_putenv_s("MCCHAJIAN_ITEMDROP", base)`
//     导出本块基址（十进制，与 MCCHAJIAN_ENTITY_POOL / MCCHAJIAN_CMD_RING 同风格），
//     Java 读 header 的 capacity/core_stride/extra_offset/nbt_offset 后 0 JNI 直读直写。
//     导出动作发生在 `mc_entity_pool()`（宿主启动期）→ `mc_itemdrop_ensure_init()`。
//
//  5) 明确简化（写下来，不冒充 vanilla）：
//     * 物理只有重力 + 空气阻尼 + 逐轴 AABB 点碰撞（用注册表 MC_REG_FLAG_SOLID
//       判实心，**不做形状/碰撞箱表**）；无流体（水/岩浆）物理、无气泡柱/传送门；
//     * 合并 = 同 item_id + 距离 <= 0.5 格 + 合计 <= 64，每 5 tick 扫一次；
//       vanilla 的 pickup 合并/随机选择用确定性"小 slot 优先"替代；
//     * 拾取范围是球形半径（默认直接由调用方传 range），无拾取动画/音效；
//     * 无附着；Owner/Thrower **只记录**在 extra+60（thrower_entity_id），不参与拾取判定 ——
//       与 1.21.11 vanilla 一致（ItemEntity.playerTouch 仅由 pickup_delay/target 决定；
//       thrower 只用于 getOwner()/THROWN_ITEM_PICKED_UP_BY_PLAYER）。
// ============================================================================
#pragma once

#include <stdint.h>
#include "layout.gen.h"

#ifdef __cplusplus
extern "C" {
#endif

/* ---------------------------------------------------------------- 版本 / 几何 */
/* magic 内存字节序 = "ITEMDROP"（8 字符）；9 字符的 "ITEMDROP1" 放不进 u64，
 * 故**版本号由紧随其后的 abi 字段承担**：magic+abi 合起来即 "ITEMDROP v4"（v4 = 4096 槽 / 4096 B nbt / 512 B 活跃位图）。 */
#define MC_ITEMDROP_MAGIC        ((uint64_t)0x504F52444D455449ull) /* "ITEMDROP" */
#define MC_ITEMDROP_ABI          MC_LAYOUT_ITEMDROP_ABI /* v4：尾部新增 4096 位活跃位图 */
#define MC_ITEMDROP_CAPACITY     MC_LAYOUT_ITEMDROP_CAPACITY
#define MC_ITEMDROP_HEADER_BYTES MC_LAYOUT_ITEMDROP_HEADER_BYTES
#define MC_ITEMDROP_CORE_STRIDE  MC_LAYOUT_ITEMDROP_CORE_STRIDE /* 与冻结池槽同布局 */
#define MC_ITEMDROP_EXTRA_STRIDE MC_LAYOUT_ITEMDROP_EXTRA_STRIDE
#define MC_ITEMDROP_NBT_STRIDE   MC_LAYOUT_ITEMDROP_NBT_STRIDE /* 内联 DataComponentPatch 字节容量 */
#define MC_ITEMDROP_CORE_OFFSET  MC_LAYOUT_ITEMDROP_CORE_OFFSET
/* 派生偏移与总字节数来自 layout/sidecar_layout.json（single source of truth）。
 * 活跃位图：NBT 区之后，4096 位 = 512 B。1 = 槽非空（含“正在分配”哨兵）。
 * C++ 与 Java 的认领/释放都同步本位图；tick/拾取/诊断用 O(活跃数 + 512B/64) 扫描。 */
#define MC_ITEMDROP_EXTRA_OFFSET  MC_LAYOUT_ITEMDROP_EXTRA_OFFSET
#define MC_ITEMDROP_NBT_OFFSET    MC_LAYOUT_ITEMDROP_NBT_OFFSET
#define MC_ITEMDROP_ACTIVE_OFFSET MC_LAYOUT_ITEMDROP_ACTIVE_OFFSET
#define MC_ITEMDROP_ACTIVE_WORDS  MC_LAYOUT_ITEMDROP_ACTIVE_WORDS
#define MC_ITEMDROP_BYTES         MC_LAYOUT_ITEMDROP_BYTES

/* 玩法常量（vanilla 1.21 ItemEntity 同值；改之前先想清楚门禁/自测的期望值）。 */
#define MC_ITEMDROP_DEFAULT_PICKUP_DELAY ((uint32_t)10u) /* tick：方块破坏 / World.dropItem */
/* 玩家主动丢弃（Q / Ctrl+Q）的拾取延迟 = 40 tick（2 秒）。
 * 权威：LivingEntity.createItemStackToDrop（反编译
 * build/tmp/decompiled/net/minecraft/world/entity/LivingEntity.java:3956-3997）
 * 明确 `itemEntity.setPickUpDelay(40)`，**不是** setDefaultPickUpDelay() 的 10。
 * 对应本文件两种场景：
 *   · 方块破坏产出（Block.popResource，Block.java:467 setDefaultPickUpDelay）→ 10；
 *   · 玩家 Q 丢（ServerPlayer.drop，includeThrower=true）→ 40。
 * 两者不能混用：Q 丢若按 10 会在 0.5 s 内被原地拾回（用户实测 bug 的成因之一）。 */
#define MC_ITEMDROP_THROWN_PICKUP_DELAY ((uint32_t)40u) /* tick：玩家主动丢弃 */
#define MC_ITEMDROP_TIMEOUT_TICKS        ((uint32_t)6000u) /* 5 分钟 @20 TPS */
#define MC_ITEMDROP_MERGE_INTERVAL_TICKS ((uint32_t)5u)
#define MC_ITEMDROP_MAX_STACK            ((uint32_t)64u)
#define MC_ITEMDROP_DEFAULT_HEALTH       (5.0) /* vanilla ItemEntity.DEFAULT_HEALTH */
#define MC_ITEMDROP_MERGE_RADIUS         (0.5) /* 格（平方比较：0.25） */
#define MC_ITEMDROP_TICK_SECONDS         (0.05) /* 1 tick = 50 ms */
#define MC_ITEMDROP_MAX_TICKS_PER_CALL   ((uint32_t)24000u) /* dt 上限保护（20 分钟） */
#define MC_ITEMDROP_MIN_Y                (-64.0) /* 虚空阈值（store 世界底部） */

/* spawn/tick/pickup 返回码（负值 = 失败；非伪造的 0 是"无事实"的诚实零） */
enum {
    MC_ITEMDROP_OK           =  0, /* tick/pickup 正常 */
    MC_ITEMDROP_FULL         = -1, /* 表满（capacity 个存活实体） */
    MC_ITEMDROP_BAD_PARAM    = -2, /* item_id<=0 / count<=0 / 非有限坐标 / NaN dt */
    MC_ITEMDROP_NO_JNI       = -3, /* 拾取需要 Java 背包，但 JVM/类不可用 */
    MC_ITEMDROP_NBT_TOO_LONG = -4, /* NBT 超过每槽 写入接口的上限（绝不截断） */
    MC_ITEMDROP_NO_SLOT      = -5  /* 无效槽号 / 空槽 */
};

/* ---------------------------------------------------------------- 头部（128 B） */
typedef struct mc_itemdrop_header {
    uint64_t magic;              /* +0   == MC_ITEMDROP_MAGIC（内存字节 "ITEMDROP"） */
    uint64_t abi;                /* +8   == MC_ITEMDROP_ABI */
    uint64_t capacity;           /* +16  128 */
    uint64_t core_stride;        /* +24  48（与冻结池槽同布局） */
    uint64_t extra_offset;       /* +32  128 + capacity*48 */
    uint64_t extra_stride;       /* +40  64 */
    uint64_t nbt_offset;         /* +48  128 + capacity*48 + capacity*64 */
    uint64_t nbt_stride;         /* +56  128 */
    uint64_t next_entity_id;     /* +64  **共享实体 id 分配器**（池 + item 表共用；原子） */
    uint64_t spawned_total;      /* +72  累计生成的掉落物实体数 */
    uint64_t picked_total;       /* +80  累计被拾取而消失的实体数 */
    uint64_t merged_total;       /* +88  累计被合并掉的实体数 */
    uint64_t despawned_total;    /* +96  累计超时/虚空消失数 */
    uint64_t tick_total;         /* +104 累计 tick 次数（1 tick = 50 ms 逻辑步） */
    uint64_t picked_items_total; /* +112 累计拾取进背包的物品件数 */
    uint32_t merge_interval;     /* +120 合并扫描间隔（tick） */
    uint32_t timeout_ticks;      /* +124 存活上限（tick） */
} mc_itemdrop_header; /* 128 B */

/* ---------------------------------------------------------------- 核心槽（48 B）
 * 与 `entitypool-v1` 的 EntitySlot **逐字节同布局**（id/type/x/y/z/health/dead/
 * reserved），因此 Java 侧 `McItem` 可以复用 `McEntity` 的坐标/血量访问器。 */
typedef struct mc_itemdrop_core {
    uint32_t id;       /* +0  wire entity id；0 = 空槽，0xFFFFFFFF = 正在分配 */
    uint32_t type;     /* +4  恒 = mc_entity_type_item */
    double   x;        /* +8  */
    double   y;        /* +16 */
    double   z;        /* +24 */
    double   health;   /* +32 */
    uint32_t dead;     /* +40 */
    uint32_t reserved; /* +44 */
} mc_itemdrop_core; /* 48 B */

/* ---------------------------------------------------------------- 扩展槽（64 B） */
typedef struct mc_itemdrop_extra {
    int32_t  item_id;       /* +0  网络物品 registry id（774 ItemStack 的 itemId） */
    int32_t  count;         /* +4  1..64 */
    uint32_t pickup_delay;  /* +8  剩余不可拾取 tick */
    uint32_t age_ticks;     /* +12 存活 tick */
    double   vx;            /* +16 */
    double   vy;            /* +24 */
    double   vz;            /* +32 */
    double   fall_distance; /* +40 */
    uint32_t nbt_len;       /* +48 可选 NBT/组件字节数（0 = 无） */
    uint32_t flags;         /* +52 bit0 = on_ground */
    uint32_t fire_ticks;    /* +56 */
    uint32_t thrower_entity_id; /* +60 投掷者 wire entity id（0 = 无；只记录，不参与拾取判定） */
} mc_itemdrop_extra; /* 64 B */

enum {
    MC_ITEMDROP_FLAG_ON_GROUND = 1u << 0,
    /** 永不超时（Java Item.setUnlimitedLifetime(true) 写入本模块 flags）。 */
    MC_ITEMDROP_FLAG_UNLIMITED_LIFETIME = 1u << 1,
    /** 禁止玩家拾取（C++ pickup 跳过）。 */
    MC_ITEMDROP_FLAG_NO_PLAYER_PICKUP = 1u << 2,
    /** 禁止生物拾取（状态位；C++ 当前只有玩家拾取路径）。 */
    MC_ITEMDROP_FLAG_NO_MOB_PICKUP = 1u << 3,
    /** 禁用 aging（不参与 5 分钟回收；Java Item.setWillAge(false)）。 */
    MC_ITEMDROP_FLAG_NO_AGE = 1u << 4,
    // Only the star dropped by a Wither receives an extra 6000 ticks.
    // age_ticks remains elapsed time for Bukkit and the C ABI.
    MC_ITEMDROP_FLAG_WITHER_REWARD = 1u << 5
};

/* ---------------------------------------------------------------- 对外视图 */
/* 网络层/诊断用的**只读快照**（一次拷贝，不做指针暴露）。 */
typedef struct mc_itemdrop_view {
    int32_t  slot;
    uint32_t entity_id;    /* Add Entity 的 wire entity id（>0） */
    int32_t  item_id;      /* 网络物品 registry id */
    int32_t  count;
    double   x;
    double   y;
    double   z;
    double   health;
    uint32_t pickup_delay;
    uint32_t age_ticks;
    uint32_t flags;        /* MC_ITEMDROP_FLAG_* */
    uint32_t nbt_len;
    /* ---- 以下为 0x63 / 诊断新增字段（附加在结构尾部；既有字段偏移不变）---- */
    uint32_t thrower_entity_id; /* 投掷者 wire entity id（0 = 无） */
    double   vx;                /* 侧车权威速度（0x63 Set Entity Motion 用它） */
    double   vy;
    double   vz;
} mc_itemdrop_view;

struct mc_chunk_store; /* 前向声明（读方块判碰撞用；可为 NULL = 无地面） */

/* ---------------------------------------------------------------- C API */
/* 侧车基址（进程内稳定、64 B 对齐；永不释放、永不重分配。绝不为 nullptr） */
void*    mc_itemdrop_state(void);
uint32_t mc_itemdrop_capacity(void);

/* 初始化（幂等）：填 header、导出 MCCHAJIAN_ITEMDROP 环境变量（供 Java 0 JNI 直读）、
 * 并在设置了 MCCHAJIAN_ITEMDROP_SELFTEST 时启用 opt-in 自测（默认 0 输出）。
 * 由 `mc_entity_pool()` 在宿主启动期（JVM 创建前）调用一次。 */
void mc_itemdrop_ensure_init(void);

/* 生成一个掉落物实体。
 *   item_id: 网络物品 registry id（>0；0 视为 BAD_PARAM，绝不生成"空物品"）
 *   count  : 1..64；>64 时按每份 <=64 **拆成多个实体**（不丢物品）
 * 返回首个实体的 item 表槽号（>=0）；负数见 MC_ITEMDROP_*。
 * 复杂度：一次槽 CAS + 一次 id 取号 + 写 12 个字段 ≈ 数十 ns（见 mc_itemdrop_bench）。 */
int mc_itemdrop_spawn(struct mc_chunk_store* s, double x, double y, double z, int item_id,
                      int count);

/* 推进 dt 秒（换算成 tick，1 tick = 50 ms；dt 非法/<=0 → 1 tick；上限 24000 tick）。
 * 每 tick：重力/阻尼/碰撞（store 判实心）、pickup_delay/age 递减、超时/虚空消失；
 * 每 merge_interval tick 按物品、组件及世界检查 0.5 格内可合并的物品。
 * 返回本次调用后仍存活的掉落物实体数。 */
int mc_itemdrop_tick(struct mc_chunk_store* s, double dt);

/* 拾取：对实体池槽 player_slot 的存活实体（位置有效即可）把 range 格内
 * pickup_delay==0 的掉落物依次加入** player_entity_id 这个玩家自己的**背包
 * （JNI upcall `McItem.collectItem(playerEntityId,itemId,count)`；Java 侧
 * `InventoryBridge.inventoryOf(entityId)` 路由，**不使用"最近登记玩家"**）。
 *
 * ⚠️ 身份必须由调用方显式传入：池槽里的 wire id 是 itemdrop 侧自己 `mc_entity_spawn`
 * 分配的新实体 id，**不等于**玩家连接的 `PlaySlot::entity_id`（那是网络上/pickup
 * 循环里"哪个连接"的身份）。因此 player_entity_id 由调用方（acceptor 的 player
 * pickup 循环）从 PlaySlot::entity_id 传入；`0` → MC_ITEMDROP_BAD_PARAM（不猜）。
 * 背包满则只拿走放得下的部分；该 entity id 没有已登记背包时物品**留在原地**。
 * 返回本次**实际进入背包的物品件数**（>=0）；负值 = 无 JNI/参数非法（物品**不会**消失）。
 * 必须由 tick 线程/宿主线程调用（内部按需 AttachCurrentThread）。 */
int mc_itemdrop_pickup(int player_slot, uint32_t player_entity_id, double range);

typedef struct mc_itemdrop_pickup_event {
    uint32_t entity_id;
    int32_t count;
} mc_itemdrop_pickup_event;

/* Same pickup operation. If events is non-null, it must hold MC_ITEMDROP_CAPACITY
 * entries. event_count receives the number written, including partial success. */
int mc_itemdrop_pickup_with_events(int player_slot, uint32_t player_entity_id, double range,
                                  mc_itemdrop_pickup_event* events, uint32_t* event_count);

/* 立刻移除一个掉落物（拾取释放/网络层清理）。无效槽静默返回 MC_ITEMDROP_NO_SLOT。 */
int mc_itemdrop_despawn(int slot);

/* 按 wire entity id 找槽；找不到返回 -1。 */
int mc_itemdrop_slot_of_entity_id(uint32_t entity_id);

/* 读快照：返回 1 = 有效（槽存活），0 = 空槽/无效。 */
int mc_itemdrop_view_at(int slot, mc_itemdrop_view* out);

/* 已占用槽数（含预留，O(512 B 位图)）。仅统计已发布实体请用 mc_itemdrop_active_slots(nullptr, 0)。 */
int mc_itemdrop_active_count(void);

/* 枚举存活槽号（升序）到 out[0..cap)；返回写入数量。供网络层每 tick 快照
 * 只遍历活跃槽，避免 O(4096) 全表扫描。out=nullptr 时仅返回数量。 */
uint32_t mc_itemdrop_active_slots(int32_t* out, uint32_t cap);

/* 每槽可写字段（网络层/Java 用；1 = 成功，负 = 失败）。 */
int mc_itemdrop_set_pickup_delay(int slot, int delay);
int mc_itemdrop_set_velocity(int slot, double vx, double vy, double vz);
/* 投掷者 wire entity id（0 = 清除）。vanilla ItemEntity.setThrower(thrower) 等价记录：
 * 只影响 Owner 语义（getOwner/THROWN_ITEM_PICKED_UP_BY_PLAYER），**不影响拾取延迟/优先级**
 * （1.21.11 ItemEntity.playerTouch 不读 thrower）。 */
int mc_itemdrop_set_thrower(int slot, uint32_t thrower_entity_id);
/* 可选 NBT/DataComponent 原始字节：len > MC_ITEMDROP_NBT_STRIDE → MC_ITEMDROP_NBT_TOO_LONG（不截断）。 */
int mc_itemdrop_set_nbt(int slot, const void* data, int len);
/* Read-only bytes. Above the inline stride use this API, never index the raw
 * sidecar by nbt_len. Large results are pinned until the next read of a
 * large patch on this thread. Inline results remain valid until mutation. */
int mc_itemdrop_nbt(int slot, const uint8_t** out);

/* 诊断：把存活掉落物写成 ASCII 多行文本（每行一个实体），返回写入字节数（不含 NUL）。
 * 格式：`slot=<i> entity_id=<u32> itemId=<i32> count=<i32> pos=(x,y,z) health=<f>
 *        pickup_delay=<u> age=<u> on_ground=<0|1> nbt=<len>` */
int mc_itemdrop_dump(char* out, int cap);

/* 持续性能基线（opt-in；等价环境变量 MCCHAJIAN_ITEMDROP_BENCH=<iters>）：
 *   spawn_ns                = mc_itemdrop_spawn(+立即 despawn) 的单次 ns（多轮取最小）
 *   out_tick100_falling_us  = 100 个**下落中**掉落物单 tick 的 µs（最坏物理：三轴碰撞读）
 *   out_tick100_grounded_us = 100 个**已落地静止**掉落物单 tick 的 µs（稳态最常见）
 *   out_tick100_merge_us    = 100 个同 itemId 远距离（最坏合并扫描压力）单 tick 的 µs
 * 基准前后快照/还原整块侧车；不污染运行期计数器。返回 spawn_ns。各 out_* 可为 nullptr。 */
double mc_itemdrop_bench(uint32_t iterations, double* out_tick100_falling_us,
                         double* out_tick100_grounded_us, double* out_tick100_merge_us);

/* 自测（opt-in；等价环境变量 MCCHAJIAN_ITEMDROP_SELFTEST=1）：
 * 由 mc_itemdrop_ensure_init() 在**后台线程**里跑（默认不设环境变量 = 0 输出/0 线程）：
 *   · 等 --store-attach 装载完成后：生成 + 真实地表落地（贴 y 序列）+ 合并 + 超时
 *     （6000 tick 加速）+ 基准；
 *   · 等 JVM + Java 背包就绪后：Java 侧 World.dropItem/Item.getItemStack 真实断言 →
 *     C++ tick 合并 Java 生成的掉落物 → 拾取（JNI 回 Java 背包）+ 实体消失。
 * 进程需存活到这些阶段（`--hold-seconds N`）；JVM 未就绪时如实打印 SKIP 而非伪造。 */

#ifdef __cplusplus
} /* extern "C" */
#endif

#ifdef __cplusplus
// 仅供 tick 线程使用。位置来自本帧网络快照，背包仍按连接的实体 ID 路由。
int mc_itemdrop_pickup_at(double px, double py, double pz, uint32_t player_entity_id,
                          double range, mc_itemdrop_pickup_event* events, uint32_t* event_count);

/* 容器事务使用：每项描述一个实体，所有实体共享生成坐标。 */
struct mc_itemdrop_batch_entry {
    int item_id;
    int count;
    const void* patch;
    uint32_t patch_len;
};

/* 宿主初始化掉落物池后使用。预留时复制组件字节，槽保持不可见；世界事务成功后
 * publish() 无分配发布，事务失败则 cancel() 或析构释放全部槽。调用方独占此对象。
 * 每项只接受协议 774 的有效非空物品 ID、1..64 件和最多 mc::drops::kMaxPatchBytes 字节。
 * size == 0 合法；有未发布的预留时再次 reserve() 返回 BAD_PARAM，保留当前预留。
 * publish() / cancel() 都消费当前预留，之后可再次使用同一对象。 */
class mc_itemdrop_batch {
public:
    mc_itemdrop_batch() noexcept = default;
    ~mc_itemdrop_batch() noexcept;
    mc_itemdrop_batch(const mc_itemdrop_batch&) = delete;
    mc_itemdrop_batch& operator=(const mc_itemdrop_batch&) = delete;

    // Only the menu/storage bridge has a Java runtime registry. Other callers
    // keep the base protocol bounds. Validation finishes before any pool claim.
    using ExtensionLookup = bool (*)(int) noexcept;
    int reserve(double x, double y, double z, const mc_itemdrop_batch_entry* entries,
                uint32_t size, ExtensionLookup registered = nullptr, int dimension = 0) noexcept;
    void publish() noexcept;
    void publish(int dimension) noexcept;
    void cancel() noexcept;

private:
    int slots_[MC_ITEMDROP_CAPACITY];
    uint32_t size_ = 0;
    int dimension_ = 0;  // A queued menu return can settle after a dimension change.
};

#include <cstddef>
static_assert(sizeof(mc_itemdrop_header) == 128, "ITEMDROP header 必须 128 B");

static_assert(sizeof(mc_itemdrop_core) == 48, "ITEMDROP 核心槽必须 48 B（与池槽同布局）");
static_assert(sizeof(mc_itemdrop_extra) == 64, "ITEMDROP 扩展槽必须 64 B");
static_assert(offsetof(mc_itemdrop_core, id) == 0, "id 必须在 +0（与冻结池槽一致）");
static_assert(offsetof(mc_itemdrop_core, type) == 4, "type 必须在 +4");
static_assert(offsetof(mc_itemdrop_core, x) == 8, "x 必须在 +8");
static_assert(offsetof(mc_itemdrop_core, y) == 16, "y 必须在 +16");
static_assert(offsetof(mc_itemdrop_core, z) == 24, "z 必须在 +24");
static_assert(offsetof(mc_itemdrop_core, health) == 32, "health 必须在 +32");
static_assert(offsetof(mc_itemdrop_core, dead) == 40, "dead 必须在 +40");
static_assert(offsetof(mc_itemdrop_extra, item_id) == 0, "item_id 偏移冻结");
static_assert(offsetof(mc_itemdrop_extra, count) == 4, "count 偏移冻结");
static_assert(offsetof(mc_itemdrop_extra, vx) == 16, "vx 偏移冻结");
static_assert(offsetof(mc_itemdrop_extra, fall_distance) == 40, "fall_distance 偏移冻结");
static_assert(offsetof(mc_itemdrop_extra, nbt_len) == 48, "nbt_len 偏移冻结");
static_assert(offsetof(mc_itemdrop_extra, flags) == 52, "flags 偏移冻结");
static_assert(offsetof(mc_itemdrop_extra, fire_ticks) == 56, "fire_ticks 偏移冻结");
static_assert(offsetof(mc_itemdrop_extra, thrower_entity_id) == 60,
              "thrower_entity_id 必须占用原 reserved +60（stride 64 与 Java 既有偏移不变）");
static_assert(MC_ITEMDROP_EXTRA_OFFSET ==
                  MC_ITEMDROP_CORE_OFFSET +
                      MC_ITEMDROP_CAPACITY * MC_ITEMDROP_CORE_STRIDE,
              "extra 紧跟 core");
static_assert(MC_ITEMDROP_NBT_OFFSET ==
                  MC_ITEMDROP_EXTRA_OFFSET + MC_ITEMDROP_CAPACITY * MC_ITEMDROP_EXTRA_STRIDE,
              "nbt 池紧跟 extra");
static_assert(MC_ITEMDROP_BYTES ==
                  MC_ITEMDROP_ACTIVE_OFFSET + MC_ITEMDROP_ACTIVE_WORDS * 8u,
              "整块字节数 = 活跃位图尾");

/* ============================================================================
 *  热路径内联（性能第一版即达标，不做事后补票）
 *
 *  为什么把实现放 header 并 `__forceinline`：
 *    CMakeLists.txt 是**冻结文件**（本模块不能给它加 `Debug:/O2`），而实体池 TU
 *    `entitypool.cpp` 已经在冻结配置里带 `$<CONFIG:Debug>:/O2>`。于是：
 *      * 唯一实例 `g_itemdrop_block` 与三个热入口（spawn / tick / despawn）的
 *        **导出定义**放 entitypool.cpp（/O2 TU），body 从这里内联；
 *      * itemdrop.cpp 只保留冷路径（init / pickup / dump / bench / 自测 / 访问器），
 *        未加 /O2 也不影响每 tick 的热路径。
 *    这与 combat.h 的 hot 段（P23-opt）同一手法：同一份语义，Debug/Release 一致。
 * ========================================================================== */
#include <array>
#include <cstdint>
#include <cstring>
#include <atomic>
#include <mutex>
#include <bit>
#include <cmath>
#include "itemdrop_lifecycle.h"
#include "itemdrop_payload.h"

#include "entitypool.h"              /* mc_entity_type_item（类型分类常量） */
#include "mcchajian/registry/api.h" /* solid 判定（MC_REG_FLAG_SOLID） */
#include "store.h"                  /* mc_store_get（碰撞查询） */

namespace mcchajian::bridge::hot {

constexpr std::uint32_t kItemDropCapacity = MC_ITEMDROP_CAPACITY;
// Private to the native bridge. The high word identifies this exact generation
// of the slot, so reused slots and untagged Java drops default to overworld.
inline std::array<std::atomic<std::uint64_t>, kItemDropCapacity> itemdrop_dimensions{};
inline void itemdrop_tag_dimension(int slot, std::uint32_t id, int dimension) noexcept {
    const auto value = (static_cast<std::uint64_t>(id) << 32) | static_cast<unsigned>(dimension);
    itemdrop_dimensions[slot].store(value, std::memory_order_relaxed);
}
inline int itemdrop_dimension(int slot, std::uint32_t id) noexcept {
    const auto value = itemdrop_dimensions[slot].load(std::memory_order_relaxed);
    return (value >> 32) == id ? static_cast<int>(value & 3u) : 0;
}
// UUID pickup targets are separate from thrower IDs. Unowned drops (the common
// case) only pay one atomic comparison. The mutex protects the two halves of a
// UUID, and is never held across an inventory, plugin or network operation.
struct ItemDropOwner {
    std::array<std::uint8_t, 16> uuid{};
    bool assigned = false;
    bool operator==(const ItemDropOwner&) const = default;
};
inline std::mutex itemdrop_owner_mu;
inline std::array<std::atomic<std::uint32_t>, kItemDropCapacity> itemdrop_owner_ids{};
inline std::array<ItemDropOwner, kItemDropCapacity> itemdrop_owners{};

inline void itemdrop_record_owner(int slot, std::uint32_t id, const ItemDropOwner& owner) noexcept {
    std::lock_guard lock(itemdrop_owner_mu);
    itemdrop_owners[slot] = owner;
    itemdrop_owner_ids[slot].store(owner.assigned ? id : 0, std::memory_order_release);
}

inline ItemDropOwner itemdrop_owner(int slot, std::uint32_t id) noexcept {
    if (itemdrop_owner_ids[slot].load(std::memory_order_acquire) != id) return {};
    std::lock_guard lock(itemdrop_owner_mu);
    if (itemdrop_owner_ids[slot].load(std::memory_order_relaxed) != id) return {};
    return itemdrop_owners[slot];
}

/** 正在分配的哨兵 id（既不等于 0=空槽，也绝不被分配器发出）。 */
constexpr std::uint32_t kItemDropClaimId = 0xFFFFFFFFu;

/** 侧车唯一实例布局：header + core[] + extra[] + nbt[][]（见文件头 §3）。 */
struct ItemDropBlock {
    mc_itemdrop_header header;
    mc_itemdrop_core   core[kItemDropCapacity];
    mc_itemdrop_extra  extra[kItemDropCapacity];
    std::uint8_t       nbt[kItemDropCapacity][MC_ITEMDROP_NBT_STRIDE];
    std::uint64_t      active[MC_ITEMDROP_ACTIVE_WORDS];
};

extern ItemDropBlock g_itemdrop_block; /* 唯一定义在 entitypool.cpp（/O2 TU） */

static_assert(sizeof(ItemDropBlock) == MC_ITEMDROP_BYTES, "ITEMDROP 整块字节数冻结");
static_assert(offsetof(ItemDropBlock, header) == 0, "header 必须在块首");
static_assert(offsetof(ItemDropBlock, core) == MC_ITEMDROP_CORE_OFFSET, "core 偏移冻结");
static_assert(offsetof(ItemDropBlock, extra) == MC_ITEMDROP_EXTRA_OFFSET,
              "extra 偏移冻结");
static_assert(offsetof(ItemDropBlock, nbt) == MC_ITEMDROP_NBT_OFFSET, "nbt 偏移冻结");
static_assert(offsetof(ItemDropBlock, active) == MC_ITEMDROP_ACTIVE_OFFSET,
              "活跃位图偏移冻结");

__forceinline ItemDropBlock* itemdrop_block() noexcept {
    return &g_itemdrop_block;
}

// Length is the storage discriminator. Callers keep the pin alive while
// reading a large patch and never dereference the inline slot beyond its stride.
inline const std::uint8_t* itemdrop_patch(int slot, std::uint32_t length, mc::drops::PatchPin& pin) noexcept {
    if (!length) return nullptr;
    if (length <= MC_ITEMDROP_NBT_STRIDE) return g_itemdrop_block.nbt[slot];
    pin = mc::drops::large_patches().pin(slot, length);
    return pin ? pin->bytes.data() : nullptr;
}

/* 有效槽：越界 / 空槽 / 正在分配 → nullptr（原语只读，不做二次获取）。 */
__forceinline mc_itemdrop_core* itemdrop_live_core(int slot) noexcept {
    if (static_cast<std::uint32_t>(slot) >= kItemDropCapacity) {
        return nullptr;
    }
    mc_itemdrop_core& c = g_itemdrop_block.core[slot];
    const std::uint32_t id = std::atomic_ref<std::uint32_t>(c.id).load(
        std::memory_order_acquire);
    if (id == 0u || id == kItemDropClaimId) {
        return nullptr;
    }
    return &c;
}

/* ---------------------------------------------------------------- 碰撞原语
 * 实心判定 = 注册表 flags 的 MC_REG_FLAG_SOLID（生成表，1166 方块全覆盖）——
 * 不是"非 air 即实心"的猜测：水/草/火等非实心方块不会被当成地面。
 *
 * 性能：state → flags 要走 2 次跨 TU 调用（mc_reg_block_of_state / mc_reg_flags，
 * 生成 TU 在 /O2 但本仓库无 LTCG 不会跨 TU 内联）。碰撞判定是每掉落物每 tick 必调
 * 的热路径，故在 init 时把 29671 个 state 的"是否实心"**预计算成 u8 直查表**
 * （32 KiB，注册表是编译期生成表、进程内不变；语义与逐次查 flags 逐位一致）。 */
constexpr std::uint32_t kItemDropSolidStateCap = 32768u;
extern std::uint8_t g_itemdrop_solid_by_state[kItemDropSolidStateCap];

__forceinline bool itemdrop_is_solid_state(std::uint32_t state) noexcept {
    return state != 0u && state < kItemDropSolidStateCap &&
           (g_itemdrop_solid_by_state[state] & 1u) != 0u;
}

// Retain the existing 32 KiB state table. Bit 0 is solid, 1..2 select ground
// friction, 3..6 contain fluid amount (0..8), and 7 distinguishes lava from water.
__forceinline std::uint8_t itemdrop_surface(const mc_chunk_store* s, int x, int y, int z) noexcept {
    const auto state = s ? mc_store_get(s, x, y, z) : 0u;
    return state < kItemDropSolidStateCap ? g_itemdrop_solid_by_state[state] : 0;
}

__forceinline bool itemdrop_solid_at(const mc_chunk_store* s, int x, int y, int z) noexcept {
    if (s == nullptr) {
        return false;
    }
    return itemdrop_is_solid_state(mc_store_get(s, x, y, z));
}

/** floor 到 int（负数正确下取整；非有限/超出 int 域 → 0，保守且不 UB）。 */
__forceinline int itemdrop_ifloor(double v) noexcept {
    if (!(v > -2147483000.0) || !(v < 2147483000.0)) {
        return 0;
    }
    const int i = static_cast<int>(v);
    return (static_cast<double>(i) > v) ? (i - 1) : i;
}

/* ---------------------------------------------------------------- 实体 id 分配
 * 与实体池**共用同一个计数器**（header.next_entity_id 的低 32 位；原子 CAS）：
 * 同一客户端看到的 entity_id 全局唯一，池实体与掉落物混发 Add Entity 不会撞 id。
 * Reserve ID 1 for the first PLAY session, including when world entities are
 * restored before login. Keep id+1 representable for Damage Event packets.
 * The Java McItem allocator must apply the same limits to its CAS loop. */
// A multipart entity is published once, but its client will claim the next
// count-1 IDs without sending another packet. Reserve its entire range in the
// same CAS as the parent, including when Java is concurrently spawning items.
__forceinline std::uint32_t itemdrop_alloc_entity_ids(std::uint32_t count) noexcept {
    constexpr std::uint32_t last = 0x7ffffffeu;
    if (count == 0 || count > last - 1) return 0;
    std::atomic_ref<std::uint32_t> low(
        *reinterpret_cast<std::uint32_t*>(&g_itemdrop_block.header.next_entity_id));
    auto cur = low.load(std::memory_order_relaxed);
    for (;;) {
        const std::uint32_t first = cur && cur <= last - count ? cur + 1u : 2u;
        if (low.compare_exchange_weak(cur, first + count - 1u, std::memory_order_relaxed)) {
            return first;
        }
    }
}

__forceinline std::uint32_t itemdrop_alloc_entity_id() noexcept {
    return itemdrop_alloc_entity_ids(1);
}

/* 计数器当前值上限（回绕/自测断言用；不含已发出的最后一个 id）。 */
__forceinline std::uint32_t itemdrop_entity_id_counter() noexcept {
    return std::atomic_ref<std::uint32_t>(
        *reinterpret_cast<std::uint32_t*>(&g_itemdrop_block.header.next_entity_id))
        .load(std::memory_order_relaxed);
}

/* CAS 认领一个空槽：0 → 哨兵。返回槽号，-1 = 表满。
 * 命中位图置位位只跳过整字为空的位置；位图是提示，权威仍是核心 id 的 CAS。 */
__forceinline int itemdrop_claim_slot() noexcept {
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
        std::atomic_ref<std::uint64_t> word(g_itemdrop_block.active[w]);
        std::uint64_t occupied = word.load(std::memory_order_relaxed);
        while (occupied != ~std::uint64_t{0}) {
            const std::uint32_t bit = std::countr_zero(~occupied);
            const std::uint32_t i = w * 64u + bit;
            std::atomic_ref<std::uint32_t> id(g_itemdrop_block.core[i].id);
            std::uint32_t expect = 0u;
            if (id.compare_exchange_strong(expect, kItemDropClaimId,
                                           std::memory_order_acq_rel,
                                           std::memory_order_relaxed)) {
                word.fetch_or(std::uint64_t{1} << bit, std::memory_order_release);
                return static_cast<int>(i);
            }
            // A release may already have cleared the bit while still owning the id.
            // Update only this scan. The successful producer sets the shared bit.
            occupied |= std::uint64_t{1} << bit;
        }
    }
    return -1;
}

/** 释放槽：先清扩展数据、置 dead，再以 release 把 id 归 0（读者见 0 即空槽）。 */
__forceinline void itemdrop_release_slot(int slot) noexcept {
    if (static_cast<std::uint32_t>(slot) >= kItemDropCapacity) {
        return;
    }
    mc_itemdrop_core& c = g_itemdrop_block.core[slot];
    mc_itemdrop_extra& e = g_itemdrop_block.extra[slot];
    if (e.nbt_len > MC_ITEMDROP_NBT_STRIDE) mc::drops::large_patches().clear(slot);
    std::memset(&e, 0, sizeof(e));
    c.type = 0u;
    c.health = 0.0;
    c.dead = 1u;
    c.reserved = 0u;
    g_itemdrop_block.nbt[slot][0] = 0u;
    // Java and native producers both claim by id. Make the bitmap available
    // first, so no late bit clear can hide a newly published generation.
    std::atomic_ref<std::uint64_t>(g_itemdrop_block.active[slot >> 6])
        .fetch_and(~(std::uint64_t{1} << (slot & 63)), std::memory_order_release);
    std::atomic_ref<std::uint32_t>(c.id).store(0u, std::memory_order_release);
}

/* ---------------------------------------------------------------- spawn 热路径
 * 返回首个实体槽号；负数 = MC_ITEMDROP_*。count > 64 时拆成多个实体（不丢物品）。 */
__forceinline int itemdrop_spawn_impl(mc_chunk_store* s, double x, double y, double z,
                                      int item_id, int count) noexcept {
    if (item_id <= 0 || count <= 0) {
        return MC_ITEMDROP_BAD_PARAM;
    }
    if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z)) {
        return MC_ITEMDROP_BAD_PARAM;
    }
    ItemDropBlock& b = g_itemdrop_block;
    // spawn 点落在实心方块内（例如瞄准方块内部）→ 抬到该方块顶部：绝不生成"卡在墙里"的实体。
    if (itemdrop_solid_at(s, itemdrop_ifloor(x), itemdrop_ifloor(y), itemdrop_ifloor(z))) {
        y = static_cast<double>(itemdrop_ifloor(y)) + 1.0;
    }
    int first_slot = -1;
    int remaining = count;
    do {
        const int take = (remaining > static_cast<int>(MC_ITEMDROP_MAX_STACK))
                             ? static_cast<int>(MC_ITEMDROP_MAX_STACK)
                             : remaining;
        const int slot = itemdrop_claim_slot();
        if (slot < 0) {
            break; /* 表满：已生成的部分保留，调用方必须检查返回值（不静默丢） */
        }
        const std::uint32_t entity_id = itemdrop_alloc_entity_id();
        mc_itemdrop_core& c = b.core[slot];
        mc_itemdrop_extra& e = b.extra[slot];
        c.type = static_cast<std::uint32_t>(mc_entity_type_item);
        c.x = x;
        c.y = y;
        c.z = z;
        c.health = MC_ITEMDROP_DEFAULT_HEALTH;
        c.dead = 0u;
        c.reserved = 0u;
        e.item_id = item_id;
        e.count = take;
        e.pickup_delay = MC_ITEMDROP_DEFAULT_PICKUP_DELAY;
        e.age_ticks = 0u;
        e.vx = 0.0;
        e.vy = 0.0;
        e.vz = 0.0;
        e.fall_distance = 0.0;
        e.nbt_len = 0u;
        e.flags = 0u;
        e.fire_ticks = 0u;
        e.thrower_entity_id = 0u; /* 破块掉落无投掷者；玩家 Q 丢由网络层后续 set_thrower */
        b.nbt[slot][0] = 0u;
        const int dimension = mc_store_dimension(s);
        if (dimension > 0) itemdrop_tag_dimension(slot, entity_id, dimension);
        std::atomic_ref<std::uint64_t>(b.header.spawned_total)
            .fetch_add(1u, std::memory_order_relaxed);
        /* 发布：id 最后写（release）→ 读者看到非 0 id 时其余字段必已就绪。 */
        std::atomic_ref<std::uint32_t>(c.id).store(entity_id, std::memory_order_release);
        if (first_slot < 0) {
            first_slot = slot;
        }
        remaining -= take;
    } while (remaining > 0);
    return (first_slot >= 0) ? first_slot : MC_ITEMDROP_FULL;
}

/* ---------------------------------------------------------------- tick 热路径 */

// Fluid movement starts when a quarter-block item overlaps more than 0.1
// blocks of fluid. Probe that horizontal plane, including a partly overlapping
// neighbouring cell. Never sample another dimension or ask the store to load.
inline unsigned itemdrop_fluid(const mc_chunk_store* s, const mc_itemdrop_core& c) noexcept {
    if (!s) return 0;
    const double plane = c.y + static_cast<double>(0.1f);
    const int y = itemdrop_ifloor(plane);
    const double depth = plane - y;
    const int min_x = itemdrop_ifloor(c.x - .124), max_x = itemdrop_ifloor(c.x + .124);
    const int min_z = itemdrop_ifloor(c.z - .124), max_z = itemdrop_ifloor(c.z + .124);
    if (max_x > min_x + 1 || max_z > min_z + 1) return 0;
    unsigned fluid = 0;
    for (int x = min_x; x <= max_x; ++x) for (int z = min_z; z <= max_z; ++z) {
        const auto here = itemdrop_surface(s, x, y, z);
        const unsigned amount = (here >> 3) & 15u;
        if (!amount) continue;
        if (depth >= static_cast<double>(static_cast<float>(amount) / 9.0f)) {
            const auto above = itemdrop_surface(s, x, y + 1, z);
            if (!(above & 0x78u) || ((above ^ here) & 128u)) continue;
        }
        if (!(here & 128u)) return 1;
        fluid = 2;
    }
    return fluid;
}

// Consecutive resting drops usually share a chunk and elevation. Resolve the
// two horizontal slices once, but read both cells atomically for every drop.
inline bool itemdrop_expired(const mc_itemdrop_extra& row,std::uint32_t timeout) noexcept {
    if (row.age_ticks < timeout) return false;
    return !(row.flags & MC_ITEMDROP_FLAG_WITHER_REWARD) ||
           row.age_ticks - timeout >= MC_ITEMDROP_TIMEOUT_TICKS;
}

// Lifetime: one tick, one chunk, never retained over a plugin callback.
struct ItemDropRestingRow {
    double y = MC_ITEMDROP_MIN_Y - 1;
    const std::uint16_t* support = nullptr;
    const std::uint16_t* feet = nullptr;

    void invalidate() noexcept { y = MC_ITEMDROP_MIN_Y - 1; }

    bool stable(const mc_chunk_store* store, const mc_itemdrop_core& c, int x, int z) noexcept {
        if (y != c.y) {
            const int by = itemdrop_ifloor(c.y);
            if (by != c.y || by <= -64 || by > 320) return false;
            const int slice = by + 64;
            const auto* lower = mc_store_section_ptr(store, x >> 4, z >> 4, (slice - 1) >> 4);
            const auto* upper = (slice & 15) ? lower :
                    mc_store_section_ptr(store, x >> 4, z >> 4, slice >> 4);
            support = lower ? lower + (((slice - 1) & 15) << 8) : nullptr;
            feet = upper ? upper + ((slice & 15) << 8) : nullptr;
            y = c.y;
        }
        const int column = ((z & 15) << 4) | (x & 15);
        if (!support) return false;
        const auto state = [](const std::uint16_t* cells, int index) {
            return std::atomic_ref<const std::uint16_t>(cells[index]).load(std::memory_order_relaxed);
        };
        if (!itemdrop_is_solid_state(state(support, column))) return false;
        const auto wet = [&](int index) {
            if (!feet) return false;
            const auto id = state(feet, index);
            return id < kItemDropSolidStateCap && (g_itemdrop_solid_by_state[id] & 0x78u);
        };
        if (wet(column)) return false;
        // Near a cell edge a neighbouring fluid may reach the item's AABB.
        // Within this chunk every occupied cell is on the same cached row.
        const double dx = c.x - x, dz = c.z - z;
        if (dx >= .125 && dx <= .875 && dz >= .125 && dz <= .875) return true;
        const int adjacent_x = itemdrop_ifloor(c.x + (dx < .5 ? -.124 : .124));
        const int adjacent_z = itemdrop_ifloor(c.z + (dz < .5 ? -.124 : .124));
        if ((adjacent_x >> 4) != (x >> 4) || (adjacent_z >> 4) != (z >> 4)) return false;
        const int ox = adjacent_x - x, oz = (adjacent_z - z) * 16;
        return !(ox && wet(column + ox)) && !(oz && wet(column + oz)) &&
               !(ox && oz && wet(column + ox + oz));
    }
};

/** 单槽一步物理：重力/阻尼/逐轴碰撞 + pickup_delay/age/fire 递减 + 超时/虚空。 */
__forceinline void itemdrop_step_slot(mc_chunk_store* s, std::uint32_t slot,
                                      ItemDropRestingRow& row) noexcept {
    ItemDropBlock& b = g_itemdrop_block;
    mc_itemdrop_core* c = itemdrop_live_core(static_cast<int>(slot));
    if (c == nullptr) {
        return;
    }
    mc_itemdrop_extra& e = b.extra[slot];

    if (e.pickup_delay > 0u && e.pickup_delay != 32767u) {
        --e.pickup_delay;
    }
    if (e.fire_ticks > 0u) {
        --e.fire_ticks;
    }
    if ((e.flags & MC_ITEMDROP_FLAG_NO_AGE) == 0u) ++e.age_ticks;
    if ((e.flags & (MC_ITEMDROP_FLAG_UNLIMITED_LIFETIME | MC_ITEMDROP_FLAG_NO_AGE)) == 0u &&
        itemdrop_expired(e,b.header.timeout_ticks)) { /* 5 分钟超时消失 */
        if (itemdrop_events) {
            const auto id = c->id;
            row.invalidate();
            const bool expire = itemdrop_events->expire(static_cast<int>(slot), static_cast<int>(id),
                                                        itemdrop_dimension(slot, id));
            if (std::atomic_ref<std::uint32_t>(c->id).load(std::memory_order_acquire) != id) return;
            if (!expire) {
                e.age_ticks = 0;
                e.flags &= ~static_cast<std::uint32_t>(MC_ITEMDROP_FLAG_WITHER_REWARD);
                return;
            }
            if (!itemdrop_expired(e,b.header.timeout_ticks) ||
                (e.flags & (MC_ITEMDROP_FLAG_UNLIMITED_LIFETIME | MC_ITEMDROP_FLAG_NO_AGE))) return;
        }
        itemdrop_release_slot(static_cast<int>(slot));
        std::atomic_ref<std::uint64_t>(b.header.despawned_total)
            .fetch_add(1u, std::memory_order_relaxed);
        return;
    }
    if (c->y < MC_ITEMDROP_MIN_Y) { /* 虚空（y < -64）：消失，不无限下坠 */
        itemdrop_release_slot(static_cast<int>(slot));
        std::atomic_ref<std::uint64_t>(b.header.despawned_total)
            .fetch_add(1u, std::memory_order_relaxed);
        return;
    }

    const int bx = itemdrop_ifloor(c->x);
    const int bz = itemdrop_ifloor(c->z);
    const bool resting = (e.flags & MC_ITEMDROP_FLAG_ON_GROUND) && e.vx == 0 && e.vy == 0 && e.vz == 0;
    if (resting && row.stable(s, *c, bx, bz)) return;
    const auto fluid = itemdrop_fluid(s, *c);
    if (fluid) {
        // Apply fluid friction before moving. Do not cancel upward motion
        // imparted by a fishing rod, or clamp falling velocity at the surface.
        const double drag = fluid == 1 ? 0.99f : 0.95f;
        e.vx *= drag;
        e.vz *= drag;
        if (e.vy < 0.06f) e.vy += 0.0005f;
        e.fall_distance = 0.0;
    } else {
        // A stationary item can start floating when water is poured over it.
        if (resting && itemdrop_solid_at(s, bx, itemdrop_ifloor(c->y - .001), bz)) return;
        e.vy -= 0.04;
    }

    // Gravity acts before movement, air resistance after. Resolve the vertical
    // collision first, then permit horizontal travel on the same tick.
    double ny = c->y + e.vy;
    const int by = itemdrop_ifloor(ny);
    if (itemdrop_solid_at(s, bx, by, bz)) {
        ny = e.vy <= 0.0 ? static_cast<double>(by) + 1.0 : static_cast<double>(by) - .25;
        e.vy = 0.0;
    }
    c->y = ny;
    const int body_y = itemdrop_ifloor(ny);
    const double nx = c->x + e.vx;
    if (e.vx != 0 && itemdrop_ifloor(nx) != bx && itemdrop_solid_at(s, itemdrop_ifloor(nx), body_y, bz))
        e.vx = 0.0;
    else c->x = nx;
    const double nz = c->z + e.vz;
    if (e.vz != 0 && itemdrop_ifloor(nz) != bz &&
            itemdrop_solid_at(s, itemdrop_ifloor(c->x), body_y, itemdrop_ifloor(nz)))
        e.vz = 0.0;
    else c->z = nz;

    const auto floor = e.vy <= 0.0 && itemdrop_ifloor(ny - .001) != body_y ?
            itemdrop_surface(s, itemdrop_ifloor(c->x), body_y - 1, itemdrop_ifloor(c->z)) : 0u;
    float drag = 0.98f;
    if (floor & 1u) {
        static constexpr float friction[]{0.6f, 0.8f, 0.98f, 0.989f};
        drag *= friction[(floor >> 1) & 3u];
        e.flags |= MC_ITEMDROP_FLAG_ON_GROUND;
        e.vy = 0.0;
        e.fall_distance = 0.0;
        if (std::abs(e.vx) < 1e-5) e.vx = 0;
        if (std::abs(e.vz) < 1e-5) e.vz = 0;
    } else {
        e.flags &= ~static_cast<std::uint32_t>(MC_ITEMDROP_FLAG_ON_GROUND);
        if (!fluid && e.vy < 0.0) e.fall_distance -= e.vy;
    }
    e.vx *= drag;
    e.vy *= .98;
    e.vz *= drag;
}

/** 合并扫描：同 item_id + **同 DataComponentPatch 字节** + 距离 <= 0.5 格 +
 *  总数不超过物品上限时，小堆并入大堆，每个目标最多合并到 64。
 *  （B2：不同组件补丁的物品不能合并，否则自定义名/附魔会被并成白板物品。）
 *  复杂度：首轮线性合并；其后按分组/坐标位图筛选候选，O(k + 候选对 * 组冲突)，每 merge_interval tick 扫一次。 */
__forceinline bool itemdrop_same_components(std::uint32_t i, std::uint32_t j) noexcept {
    ItemDropBlock& b = g_itemdrop_block;
    const std::uint32_t len_i = b.extra[i].nbt_len;
    const std::uint32_t len_j = b.extra[j].nbt_len;
    if (len_i != len_j) {
        return false;
    }
    if (len_i == 0u) {
        return true;
    }
    if (len_i > MC_ITEMDROP_NBT_STRIDE) {
        auto lhs = mc::drops::large_patches().pin(i, len_i);
        auto rhs = mc::drops::large_patches().pin(j, len_j);
        return lhs && rhs && lhs->bytes == rhs->bytes;
    }
    return std::memcmp(b.nbt[i], b.nbt[j], len_i) == 0;
}

inline int itemdrop_large_limit(unsigned i, int item, std::uint32_t length) noexcept {
    const auto pin = mc::drops::large_patches().pin(i, length);
    if (!pin) return 1;
    const auto key = static_cast<std::uint64_t>(item) << 8;
    const auto cache = pin->stack_limit.load(std::memory_order_relaxed);
    if ((cache & ~std::uint64_t{255}) == key && (cache & 255)) return static_cast<int>(cache & 255);
    const auto limit = itemdrop_limit(item, pin->bytes.data(), length, static_cast<int>(i),
                                     static_cast<int>(g_itemdrop_block.core[i].id));
    if (itemdrop_events && limit > 0)
        pin->stack_limit.store(key | static_cast<unsigned>(limit), std::memory_order_relaxed);
    return limit;
}

using ItemDropMask = std::array<std::uint64_t, MC_ITEMDROP_ACTIVE_WORDS>;

__forceinline void itemdrop_merge_pass(const ItemDropMask& paused = {}) noexcept {
    ItemDropBlock& b = g_itemdrop_block;
    const double max_d2 = MC_ITEMDROP_MERGE_RADIUS * MC_ITEMDROP_MERGE_RADIUS;
    const bool events = itemdrop_events && itemdrop_events->merge_listeners();
    constexpr int max_count = static_cast<int>(MC_ITEMDROP_MAX_STACK);
    std::array<std::uint8_t, kItemDropCapacity> limits{};
    const auto limit = [&](unsigned i) noexcept {
        const auto& row = b.extra[i];
        if (!row.nbt_len) return mc::item_limits::by_id(row.item_id);
        if (!limits[i]) {
            const auto value = row.nbt_len <= MC_ITEMDROP_NBT_STRIDE
                ? itemdrop_limit(row.item_id, b.nbt[i], row.nbt_len, static_cast<int>(i),
                                 static_cast<int>(b.core[i].id))
                : itemdrop_large_limit(i, row.item_id, row.nbt_len);
            limits[i] = static_cast<std::uint8_t>(value);
        }
        return static_cast<int>(limits[i]);
    };
    const auto eligible = [&](unsigned i) noexcept {
        const auto& row = b.extra[i];
        return row.count > 0 && row.count < max_count && row.pickup_delay != 32767u &&
               !(row.flags & MC_ITEMDROP_FLAG_NO_AGE) && !itemdrop_expired(row,b.header.timeout_ticks) &&
               row.count < limit(i);
    };
    const auto compatible = [&](unsigned i, unsigned j) noexcept {
        const auto& ei = b.extra[i];
        const auto& ej = b.extra[j];
        if (ei.item_id != ej.item_id || !eligible(i) || !eligible(j) ||
                ei.count + ej.count > limit(i)) return false;
        const auto& ci = b.core[i];
        const auto& cj = b.core[j];
        if (itemdrop_dimension(i, ci.id) != itemdrop_dimension(j, cj.id)) return false;
        const double dx = cj.x - ci.x, dy = cj.y - ci.y, dz = cj.z - ci.z;
        if (dx * dx + dy * dy + dz * dz > max_d2 || !itemdrop_same_components(i, j)) return false;
        return ((ei.flags ^ ej.flags) & ~MC_ITEMDROP_FLAG_ON_GROUND) == 0u &&
               itemdrop_owner(i, ci.id) == itemdrop_owner(j, cj.id);
    };
    const auto absorb = [&](unsigned target, unsigned source) noexcept {
        auto& into = b.extra[target];
        auto& from = b.extra[source];
        into.pickup_delay = into.pickup_delay > from.pickup_delay ? into.pickup_delay : from.pickup_delay;
        into.age_ticks = into.age_ticks < from.age_ticks ? into.age_ticks : from.age_ticks;
        const auto space = max_count - into.count;
        const auto moved = space < from.count ? space : from.count;
        into.count += moved;
        from.count -= moved;
        if (from.count == 0) {
            itemdrop_release_slot(static_cast<int>(source));
            std::atomic_ref<std::uint64_t>(b.header.merged_total).fetch_add(1u, std::memory_order_relaxed);
        }
    };
    // Do not try the same source twice when a listener vetoes the prefix.
    // The indexed pass below owns all callbacks and generation checks.
    unsigned first = events ? 0u : kItemDropCapacity;
    bool prefix_done = !events;
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS && prefix_done; ++w) {
        std::uint64_t bits =
            std::atomic_ref<std::uint64_t>(b.active[w]).load(std::memory_order_acquire) & ~paused[w];
        while (bits != 0u) {
            const unsigned i0 = w * 64u + std::countr_zero(bits);
            bits &= bits - 1u;
            if (!itemdrop_live_core(static_cast<int>(i0)) ||
                !eligible(i0)) continue;
            if (first == kItemDropCapacity) {
                first = i0;
            } else if (b.extra[first].count < b.extra[i0].count ||
                    b.extra[first].count + b.extra[i0].count > max_count || !compatible(first, i0)) {
                prefix_done = false;
                break;
            } else {
                absorb(first, i0);
                if (!eligible(first)) first = kItemDropCapacity;
            }
        }
    }
    if (prefix_done) return;
    // 只在本轮合并构造候选位图，不改变共享内存；相邻整数格覆盖半径，取模冲突只会增加候选。
    static_assert(kItemDropCapacity % 64u == 0u && kItemDropCapacity <= 4096u);
    constexpr std::uint32_t kWords = kItemDropCapacity / 64u;
    struct Mask { std::uint64_t bits[kWords]; };
    struct Key { std::uint8_t item, x, y, z; };
    struct Workspace {
        Mask groups[64], xs[32], ys[32], zs[32], live;
        std::array<Key, kItemDropCapacity> keys;
        std::array<std::uint32_t, kItemDropCapacity> ids;
    };
    static thread_local Workspace ws{};
    std::memset(&ws, 0, sizeof(ws));
    for (std::uint32_t ww = first >> 6; ww < MC_ITEMDROP_ACTIVE_WORDS; ++ww) {
      std::uint64_t active =
          std::atomic_ref<std::uint64_t>(b.active[ww]).load(std::memory_order_acquire) & ~paused[ww];
      if (ww == (first >> 6)) active &= ~((std::uint64_t{1} << (first & 63)) - 1u);
      while (active != 0u) {
        const std::uint32_t i = ww * 64u + std::countr_zero(active);
        active &= active - 1u;
        const auto* c = itemdrop_live_core(static_cast<int>(i));
        if (!c) continue;
        const auto& e = b.extra[i];
        if (!eligible(i)) continue;
        if (events) ws.ids[i] = c->id;
        const auto len = e.nbt_len;
        const auto tail = len && len <= MC_ITEMDROP_NBT_STRIDE ? b.nbt[i][len - 1] : 0u;
        const auto group = (static_cast<std::uint32_t>(e.item_id) ^ len ^ tail) & 63u;
        const auto cell = [](double v) {
            // 取整安全界限须为 32 的倍数，界外折回桶 0 时相邻的桶 31/0 仍互相覆盖。
            return static_cast<std::uint8_t>(v > -2147482976.0 && v < 2147482976.0
                ? itemdrop_ifloor(v) & 31 : 0);
        };
        const Key k{static_cast<std::uint8_t>(group), cell(c->x), cell(c->y), cell(c->z)};
        ws.keys[i] = k;
        const std::uint64_t bit = std::uint64_t{1} << (i & 63u);
        const auto w = i >> 6;
        ws.live.bits[w] |= bit;
        ws.groups[k.item].bits[w] |= bit;
        ws.xs[k.x].bits[w] |= bit;
        ws.ys[k.y].bits[w] |= bit;
        ws.zs[k.z].bits[w] |= bit;
      }
    }
    for (std::uint32_t block = 0; block < kWords; ++block) {
        while (ws.live.bits[block]) {
            const auto i = block * 64u + std::countr_zero(ws.live.bits[block]);
            ws.live.bits[block] &= ws.live.bits[block] - 1u;
            const auto k = ws.keys[i];
            if (events && ws.ids[i] != b.core[i].id) continue;
            bool done = false;
            for (std::uint32_t w = block; w < kWords; ++w) {
                const auto nearby = [&](const Mask* masks, unsigned cell) {
                    return masks[(cell - 1) & 31].bits[w] | masks[cell].bits[w] |
                           masks[(cell + 1) & 31].bits[w];
                };
                auto candidates = ws.live.bits[w] & ws.groups[k.item].bits[w] &
                                  nearby(ws.xs, k.x) & nearby(ws.ys, k.y) &
                                  nearby(ws.zs, k.z);
                // 低位先取，维持旧算法的 i、j 升序。已合并槽必须同时从后续轮次移除。
                while (candidates) {
                    const auto j = w * 64u + std::countr_zero(candidates);
                    candidates &= candidates - 1;
                    if (events && ws.ids[j] != b.core[j].id) continue;
                    if (!compatible(i, j)) continue;
                    const bool into_i = b.extra[i].count >= b.extra[j].count;
                    const unsigned src = into_i ? j : i, dst = into_i ? i : j;
                    const auto j_bit = std::uint64_t{1} << (j & 63u);
                    if (events) {
                        const bool allowed = itemdrop_events->merge(
                                static_cast<int>(src), static_cast<int>(ws.ids[src]),
                                static_cast<int>(dst), static_cast<int>(ws.ids[dst]),
                                itemdrop_dimension(src, ws.ids[src]));
                        // Callbacks may change components, move either entity,
                        // assign an owner or remove and immediately reuse a slot.
                        limits[i] = limits[j] = 0;
                        if (ws.ids[i] != b.core[i].id) { done = true; break; }
                        if (ws.ids[j] != b.core[j].id) continue;
                        if (!allowed || !compatible(i, j)) {
                            // Defer the rejected source until the next merge pass.
                            // This bounds callback cost when a dense pile is vetoed.
                            if (src == i) { done = true; break; }
                            ws.live.bits[w] &= ~j_bit;
                            continue;
                        }
                    }
                    absorb(dst, src);
                    if (!eligible(j)) ws.live.bits[w] &= ~j_bit;
                    if (!eligible(i)) { done = true; break; }
                }
                if (done) break;
            }
        }
    }
}

/** 推进一个逻辑 tick。 */
__forceinline void itemdrop_tick_once(mc_chunk_store* s) noexcept {
    ItemDropBlock& b = g_itemdrop_block;
    // Unloaded terrain is not air. Freeze age, motion, pickup delay and merging
    // until the correct dimension has this chunk. Cache consecutive lookups
    // for the common case where many item entities occupy a single chunk.
    ItemDropMask paused{};
    ItemDropRestingRow row;
    int last_dim = -1, last_x = 0, last_z = 0;
    mc_chunk_store* store = nullptr;
    bool loaded = false;
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
        std::uint64_t bits =
            std::atomic_ref<std::uint64_t>(b.active[w]).load(std::memory_order_acquire);
        while (bits != 0u) {
            const std::uint32_t i = w * 64u + std::countr_zero(bits);
            bits &= bits - 1u;
            const auto id = std::atomic_ref<std::uint32_t>(b.core[i].id).load(std::memory_order_acquire);
            if (id == 0 || id == kItemDropClaimId) continue;
            const int dim = itemdrop_dimension(i, id);
            const int cx = itemdrop_ifloor(b.core[i].x) >> 4;
            const int cz = itemdrop_ifloor(b.core[i].z) >> 4;
            if (last_dim != dim || last_x != cx || last_z != cz) {
                row.invalidate();
                last_dim = dim; last_x = cx; last_z = cz;
                store = dim == 0 ? s : mc_store_dimension_store(dim);
                loaded = store ? mc_store_chunk_is_loaded(store, cx, cz) != 0 : dim == 0;
            }
            if (loaded) itemdrop_step_slot(store, i, row);
            else paused[w] |= std::uint64_t{1} << (i & 63u);
        }
    }
    const std::uint64_t now = std::atomic_ref<std::uint64_t>(b.header.tick_total)
                                  .fetch_add(1u, std::memory_order_relaxed) +
                              1u;
    const std::uint32_t interval =
        (b.header.merge_interval == 0u) ? 1u : b.header.merge_interval;
    if (now % interval == 0u) {
        itemdrop_merge_pass(paused);
    }
}

/** dt 秒 → tick 数（非法/<=0 → 1；上限 MC_ITEMDROP_MAX_TICKS_PER_CALL）。 */
__forceinline std::uint32_t itemdrop_ticks_from_dt(double dt) noexcept {
    if (!(dt > 0.0) || !std::isfinite(dt)) {
        return 1u;
    }
    const double raw = dt / MC_ITEMDROP_TICK_SECONDS;
    if (raw <= 1.0) {
        return 1u;
    }
    if (raw >= static_cast<double>(MC_ITEMDROP_MAX_TICKS_PER_CALL)) {
        return MC_ITEMDROP_MAX_TICKS_PER_CALL;
    }
    return static_cast<std::uint32_t>(raw + 0.5);
}

__forceinline int itemdrop_active_count_impl() noexcept {
    int n = 0;
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
        n += std::popcount(std::atomic_ref<std::uint64_t>(g_itemdrop_block.active[w])
                               .load(std::memory_order_acquire));
    }
    return n;
}

/** tick 热入口（dt 秒；返回推进后存活数）。 */
__forceinline int itemdrop_tick_impl(mc_chunk_store* s, double dt) noexcept {
    const std::uint32_t ticks = itemdrop_ticks_from_dt(dt);
    for (std::uint32_t t = 0; t < ticks; ++t) {
        itemdrop_tick_once(s);
    }
    return itemdrop_active_count_impl();
}

/** despawn 热入口（网络层拾取/清理用；无效槽静默）。 */
__forceinline int itemdrop_despawn_impl(int slot) noexcept {
    mc_itemdrop_core* c = itemdrop_live_core(slot);
    if (c == nullptr) {
        return MC_ITEMDROP_NO_SLOT;
    }
    itemdrop_release_slot(slot);
    return MC_ITEMDROP_OK;
}

// World thread only, like normal pickup. Never free and respawn a partial stack:
// the pool may fill in between and all entity metadata belongs to the remainder.
inline bool itemdrop_take_one(const mc_itemdrop_view& view) noexcept {
    auto* core = itemdrop_live_core(view.slot);
    if (!core || std::atomic_ref<std::uint32_t>(core->id).load(std::memory_order_acquire) !=
                     view.entity_id) return false;
    auto& extra = g_itemdrop_block.extra[view.slot];
    if (extra.item_id != view.item_id || extra.count != view.count ||
        extra.count <= 0 || extra.nbt_len != 0) return false;
    if (--extra.count == 0) itemdrop_release_slot(view.slot);
    return true;
}

/** 读快照（网络层广播用；1 = 有效）。 */
__forceinline int itemdrop_view_impl(int slot, mc_itemdrop_view* out) noexcept {
    if (out == nullptr) {
        return 0;
    }
    mc_itemdrop_core* c = itemdrop_live_core(slot);
    if (c == nullptr) {
        return 0;
    }
    const mc_itemdrop_extra& e = g_itemdrop_block.extra[slot];
    out->slot = slot;
    out->entity_id = std::atomic_ref<std::uint32_t>(c->id).load(std::memory_order_relaxed);
    out->item_id = e.item_id;
    out->count = e.count;
    out->x = c->x;
    out->y = c->y;
    out->z = c->z;
    out->health = c->health;
    out->pickup_delay = e.pickup_delay;
    out->age_ticks = e.age_ticks;
    out->flags = e.flags;
    out->nbt_len = e.nbt_len;
    out->thrower_entity_id = e.thrower_entity_id;
    out->vx = e.vx;
    out->vy = e.vy;
    out->vz = e.vz;
    return 1;
}

} /* namespace mcchajian::bridge::hot */
#endif /* __cplusplus */
