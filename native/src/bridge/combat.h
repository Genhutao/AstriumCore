// ============================================================================
//  实体战斗（combat-sidecar-v1）—— 布局 + C API
//
//  铁律：只增不减 / 不伪造 / `entitypool.h` 的 48 B 槽布局是**冻结契约**。
//  ---------------------------------------------------------------------------
//  1) 布局方案：并行 SoA 侧车（不改原槽一个字节）
//
//     实际静态分配（entitypool.cpp 的 EntityPoolBlock，alignas(64)）：
//
//         实体池基址 + 0      … 64 × 48 = 3,072 B   （EntitySlot[64]，逐字节不变）
//         实体池基址 + 3072   … mc_combat_state     （本模块，128 + 64×80 = 5,248 B）
//
//     Java 用既有环境变量 MCCHAJIAN_ENTITY_POOL 拿基址，再 + MC_COMBAT_SIDECAR_OFFSET
//     即战斗 SoA 基址（0 JNI 直读 / 直写）；老读者只读前 3,072 B，行为完全不变。
//
//  2) 版本与迁移：header.magic / header.abi 显式标注布局版本。Java 侧使用前先校验
//     magic == MC_COMBAT_MAGIC 且 abi == MC_COMBAT_ABI，否则抛清晰异常（绝不按旧
//     布局静默猜读）。将来增删字段 → abi + 1，老 Java 会明确报"版本不匹配"。
//
//  3) 无敌帧 tick 来源：每次结算时从桥头 tick_index 读宿主 tick（0 JNI）。故
//     hurt_time 落盘为「受伤锁定到的**绝对 tick**」(hurt_until_tick)，剩余无敌帧
//     = max(0, hurt_until_tick - 当前 tick) 按需换算 —— 不需要 host/main.cpp 每 tick
//     调用推进（宿主写域禁改）。
//
//  4) 攻击请求信箱（为什么需要）：宿主 JNI RegisterNatives 表在 native/src/host
//     （本任务禁改）。Java 的 Player.attack 先写 request_attacker + request_seq
//     （0 JNI），再调用既有的 entityDamage JNI；C++ 的 JNI 落点
//     mc_jni_entityDamage 先 claim 请求：命中 → mc_combat_attack 完整战斗语义；
//     未命中 → 原 mc_entity_damage 语义（p6c 冻结流程逐字不变）。请求按 seq/ack
//     单调消费，陈旧请求不会劫持后续普通 damage。
//
//  5) 简化（明确写下，不冒充 vanilla）：
//     * 击退公式为**简化确定性公式**（方向 = 攻击者→目标水平单位向量，强度随距离
//       线性衰减 + 固定 0.36 上升），不含附魔/暴击/护甲/盾牌/横扫；
//     * 掉落：C++ 只**记录**掉落数量（sidecar.drop_count / header.last_death_drops），
//       不生成 Item/ItemStack 实体（物品/背包系统属另一写域）；vanilla 是掉落实体。
//     * 无攻击冷却、无动画/音效、无网络同步。
//
//  6) 返回码（mc_combat_attack）见 MC_COMBAT_* 枚举；负数 = 未结算。
// ============================================================================
#pragma once

#include <stdint.h>
#include "entitypool.h"
#include "layout.gen.h"

#ifdef __cplusplus
extern "C" {
#endif

/* ---------------------------------------------------------------- 版本 / 几何 */
#define MC_COMBAT_MAGIC        ((uint64_t)0x314D5441424D4F43ull) /* 小端字节 "COMBATM1" */
#define MC_COMBAT_ABI          MC_LAYOUT_COMBAT_ABI
#define MC_COMBAT_CAPACITY     MC_LAYOUT_COMBAT_CAPACITY
#define MC_COMBAT_SLOT_STRIDE  MC_LAYOUT_COMBAT_SLOT_STRIDE /* 每槽 SoA 字节数 */
#define MC_COMBAT_HEADER_BYTES MC_LAYOUT_COMBAT_SIDECAR_HEADER_BYTES /* sidecar 头（8 字节对齐） */
/* 侧车相对实体池基址的偏移 = entity 容量 × 48 B */
#define MC_COMBAT_SIDECAR_OFFSET MC_LAYOUT_COMBAT_SIDECAR_OFFSET

/* 默认无敌帧（tick）；每次有效伤害把 hurt_until_tick 推到 now + 该值。 */
#define MC_COMBAT_HURT_TICKS ((uint32_t)10u)

/* 攻击结算返回码 */
enum {
    MC_COMBAT_INVALID      = -1, /* 无效 slot / 攻击者非法 */
    MC_COMBAT_HIT          =  0, /* 已扣血，目标仍存活 */
    MC_COMBAT_KILL         =  1, /* 已扣血，目标本次死亡 */
    MC_COMBAT_IMMUNE       =  2, /* 无敌帧内（hurt_time > 0）→ 免疫，未扣血 */
    MC_COMBAT_INVULNERABLE =  3, /* invulnerable 位为真 → 未扣血 */
    MC_COMBAT_DEAD         =  4, /* 目标已死亡，未重复结算 */
    MC_COMBAT_BAD_PARAM    =  5  /* 伤害值非正 / NaN / 攻击者==目标 */
};

/* ---------------------------------------------------------------- 头部（128 B） */
typedef struct mc_combat_header {
    uint64_t magic;              /* +0   == MC_COMBAT_MAGIC */
    uint64_t abi;                /* +8   == MC_COMBAT_ABI */
    uint64_t slot_capacity;      /* +16  64 */
    uint64_t slot_stride;        /* +24  80 */
    uint64_t deaths_total;       /* +32  累计死亡次数（记录用） */
    uint64_t last_death_tick;    /* +40  最近一次死亡的宿主 tick */
    uint64_t attack_count;       /* +48  累计**成功结算**的攻击次数 */
    uint64_t hurt_ticks_default; /* +56  == MC_COMBAT_HURT_TICKS（只读常量，便于 Java 校验） */
    uint32_t last_death_victim;  /* +64  最近死亡的目标 slot（0xFFFFFFFF = 无） */
    uint32_t last_death_killer;  /* +68  最近死亡的击杀者 slot（0xFFFFFFFF = 无） */
    uint32_t last_death_drops;   /* +72  最近死亡的掉落记录数（简版：只记录） */
    int32_t  last_result;        /* +76  最近一次 mc_combat_attack 返回码 */
    uint32_t request_seq;        /* +80  Java 写：攻击请求序号（单调递增） */
    int32_t  request_attacker;   /* +84  Java 写：攻击者 slot（-1 = 未武装） */
    uint32_t request_ack;        /* +88  C++ 写：已消费到的序号 */
    uint32_t reserved0;          /* +92 */
    uint32_t reserved1[8];       /* +96..+127 */
} mc_combat_header;

/* ---------------------------------------------------------------- 每槽（80 B） */
typedef struct mc_combat_slot {
    uint64_t hurt_until_tick;    /* +0  无敌帧截止的绝对宿主 tick（<= now ⇒ 无无敌帧） */
    uint64_t fire_until_tick;    /* +8  燃烧截止的绝对宿主 tick（<= now ⇒ 未燃烧） */
    double   last_damage;        /* +16 上次受到的伤害值（C++ 结算时写） */
    double   velocity_x;         /* +24 击退/自设速度（m/tick） */
    double   velocity_y;         /* +32 */
    double   velocity_z;         /* +40 */
    double   fall_distance;      /* +48 下落距离（方块） */
    uint32_t last_hurt_by_id;    /* +56 上次伤害来源的**池实体 id**（0 = 无） */
    uint32_t invulnerable;       /* +60 0/1；1 = 免伤 */
    uint32_t drop_count;         /* +64 最近一次死亡记录的掉落数量（简版） */
    uint32_t reserved0;          /* +68 */
    uint64_t reserved1;          /* +72 */
} mc_combat_slot;

/* ---------------------------------------------------------------- 整块 sidecar */
typedef struct mc_combat_state {
    mc_combat_header header;
    mc_combat_slot   slots[MC_COMBAT_CAPACITY];
} mc_combat_state;

/* ============================================================================
 *  ext-sidecar-v1：状态效果（0x82/0x4C）与乘客列表（0x69）的**唯一数据源**
 *
 *  为什么需要（fix-potion-equip 结论）：修复前的运行时 C++ 侧**没有任何效果/乘客
 *  存储**——Bukkit 的 PotionEffect 只在 Java 侧生成壳，网络层拿不到"给谁发什么效果"，
 *  所以 0x82 / 0x4C / 0x69 的发送条件不可达（审计把这三个包标为"无数据源"）。
 *  本侧车把两样低频状态放进与战斗 SoA 同一块**静态存储**（地址进程内稳定、Java 用
 *  既有 MCCHAJIAN_ENTITY_POOL 环境变量 + 固定偏移 0 拷贝直读写，不需要新 env/JNI）。
 *
 *  布局（相对实体池基址；前 3,072 B 冻结池与 5,248 B 战斗侧车一个字节都不动）：
 *
 *      +0      … 3,072   64 × 48   EntitySlot（冻结契约）
 *      +3,072  … 8,320   mc_combat_state（combat-sidecar-v1，逐字节不变）
 *      +8,320  … 12,032  mc_ext_state（本侧车：128 B 头 + 64 × 32 效果 + 64 × 24 乘客）
 *
 *  写者纪律：**Java 是唯一写者**（McPlayer.addPotionEffect / removePotionEffect /
 *  clearActivePotionEffects 与 McPlayer 的乘客覆写）。C++ 只读；tick 线程按
 *  seq 的 seqlock 约定取一致快照：
 *    · Java 每次写前 effect_seq / passenger_seq += 1（变奇数），写完再 += 1（偶数）；
 *    · C++ 读到奇数 → 本轮跳过（写者正在写）；读到新偶数 → 读条目 → 再读一次 seq
 *      确认未变，否则本轮放弃（下一 tick 再来）。x86 上对齐 4/8 字节普通写不会撕裂。
 *
 *  语义边界（明确写下，不冒充 vanilla）：
 *    · 效果：Java 侧 API 真实生效（addPotionEffect 写入本表）。瞬时效果
 *      （instant_health/instant_damage 等 isInstant）**没有玩法结算**（不扣/加血），
 *      Java 明确抛 UOE 而不是伪造成功；
 *    · duration：存**绝对到期 tick**（expire_tick；0 = 无限）。C++ tick 只递减自己的
 *      影子剩余量 / 到期判定 → 到期发 0x4C；Java 用同一 tick 源（bridge tick_index）
 *      反算剩余 duration，故两侧不各写一份倒计时；
 *    · 乘客：仅"网络可见的玩家实体"可编码（vehicle/passenger 都必须有 >0 的网络
 *      entity id）。非玩家实体没有网络 id/AddEntity 追踪 → 不写入（Java 侧明确跳过，
 *      见 McPlayer 覆写注释），因此 0x69 只表达玩家→玩家骑乘。
 * ========================================================================== */
#define MC_EXT_MAGIC             ((uint64_t)0x3153545845534D43ull) /* 小端字节 "CMSEXTS1" */
#define MC_EXT_ABI               MC_LAYOUT_COMBAT_EXT_ABI
#define MC_EXT_SIDECAR_OFFSET    MC_LAYOUT_COMBAT_EXT_SIDECAR_OFFSET
/* 效果槽容量 = 1,024（性能守门要求覆盖"1,000 活跃效果"量级）。
 * **每 tick 绝不线性遍历 1,024 槽**：头部带 1,024 位活跃位图（+128 起 128 B），
 * C++ tick 只遍历置位项（O(活跃)）；无活跃位时一次 16×u64 判断即返回。 */
#define MC_EFFECT_CAPACITY       MC_LAYOUT_COMBAT_EFFECT_CAPACITY
#define MC_EFFECT_SLOT_STRIDE    MC_LAYOUT_COMBAT_EFFECT_STRIDE
#define MC_EFFECT_BITMAP_OFFSET  ((uint32_t)128u)
#define MC_EFFECT_BITMAP_BYTES   ((uint32_t)(MC_EFFECT_CAPACITY / 8u)) /* 128 B */
#define MC_EXT_HEADER_BYTES      MC_LAYOUT_COMBAT_EXT_HEADER_BYTES /* 128 B 头 + 128 B 位图 */
#define MC_PASSENGER_CAPACITY    MC_LAYOUT_COMBAT_PASSENGER_CAPACITY
#define MC_PASSENGER_SLOT_STRIDE MC_LAYOUT_COMBAT_PASSENGER_STRIDE
#define MC_PASSENGER_MAX         ((uint32_t)4u) /* 每载体最多 4 个乘客（数组线缆） */

/* 效果槽（32 B；0 = 空槽由 entity_id==0 && active==0 共同判定） */
typedef struct mc_effect_slot {
    uint32_t entity_id;      /* +0  网络 entity id（0 = 空） */
    uint32_t effect_id;      /* +4  MOB_EFFECT **注册表 id**（= Paper 线缆 id） */
    uint32_t amplifier;      /* +8  0 起（vanilla amplifier） */
    uint32_t duration_ticks; /* +12 写入时的初始 duration（-1 = 无限；诊断/复核） */
    uint64_t expire_tick;    /* +16 绝对到期宿主 tick（0 = 无限） */
    uint8_t  flags;          /* +24 1=ambient 2=visible 4=showIcon（8=blend 由发送方加） */
    uint8_t  active;         /* +25 1 = 本槽在用（0 = 空闲） */
    uint16_t reserved16;     /* +26 */
    uint32_t reserved32;     /* +28 */
} mc_effect_slot;

/* 乘客槽（24 B）：vehicle 的当前乘客列表（只含可编码的网络 entity id） */
typedef struct mc_passenger_slot {
    uint32_t vehicle_id;     /* +0  载体网络 entity id（0 = 空） */
    uint32_t count;          /* +4  可编码乘客数（0..4；0 = 该载体无乘客） */
    int32_t  passenger_ids[4]; /* +8/+12/+16/+20 */
} mc_passenger_slot;

/* 侧车头（256 B）：magic/abi 供 Java 使用前校验，seq 为 seqlock 写序号；
 * +128 起 128 B = 1,024 位**效果活跃位图**（bit i = effects[i] 在用），
 * C++ tick 只遍历置位项（禁止每 tick 全量 1,024 槽扫描）。 */
typedef struct mc_ext_header {
    uint64_t magic;              /* +0   == MC_EXT_MAGIC */
    uint64_t abi;                /* +8   == MC_EXT_ABI */
    uint64_t effect_capacity;    /* +16  1,024 */
    uint64_t effect_stride;      /* +24  32 */
    uint64_t effect_seq;         /* +32  Java 写序号（偶数 = 稳定） */
    uint64_t passenger_capacity; /* +40  64 */
    uint64_t passenger_stride;   /* +48  24 */
    uint64_t passenger_seq;      /* +56  Java 写序号（偶数 = 稳定） */
    uint32_t passenger_max;      /* +64  4 */
    uint32_t active_effect_count;/* +68  活跃效果数（Java 维护；诊断/快照用） */
    uint64_t reserved0[7];       /* +72..+127 */
    uint8_t  active_effect_bitmap[MC_EFFECT_BITMAP_BYTES]; /* +128..+255 */
} mc_ext_header;

typedef struct mc_ext_state {
    mc_ext_header      header;            /* 256 B */
    mc_effect_slot     effects[MC_EFFECT_CAPACITY];       /* 32,768 B（+256 起） */
    mc_passenger_slot  passengers[MC_PASSENGER_CAPACITY]; /* 1,536 B */
} mc_ext_state;

#ifdef __cplusplus
} /* extern "C" */

#include <cstddef>
static_assert(sizeof(mc_combat_header) == 128, "combat header must be 128 B");
static_assert(sizeof(mc_combat_slot) == 80, "combat slot must be 80 B");
static_assert(offsetof(mc_combat_header, magic) == 0, "offset freeze");
static_assert(offsetof(mc_combat_header, abi) == 8, "offset freeze");
static_assert(offsetof(mc_combat_header, request_seq) == 80, "offset freeze");
static_assert(offsetof(mc_combat_header, request_attacker) == 84, "offset freeze");
static_assert(offsetof(mc_combat_header, request_ack) == 88, "offset freeze");
static_assert(offsetof(mc_combat_slot, last_damage) == 16, "offset freeze");
static_assert(offsetof(mc_combat_slot, velocity_x) == 24, "offset freeze");
static_assert(offsetof(mc_combat_slot, last_hurt_by_id) == 56, "offset freeze");
static_assert(offsetof(mc_combat_slot, invulnerable) == 60, "offset freeze");
static_assert(offsetof(mc_combat_slot, drop_count) == 64, "offset freeze");
static_assert(sizeof(mc_combat_state) == 128 + MC_COMBAT_CAPACITY * 80,
              "combat state must be header + capacity * 80");
static_assert(sizeof(mc_effect_slot) == 32, "effect slot must be 32 B");
static_assert(offsetof(mc_effect_slot, entity_id) == 0, "effect offset freeze");
static_assert(offsetof(mc_effect_slot, effect_id) == 4, "effect offset freeze");
static_assert(offsetof(mc_effect_slot, amplifier) == 8, "effect offset freeze");
static_assert(offsetof(mc_effect_slot, duration_ticks) == 12, "effect offset freeze");
static_assert(offsetof(mc_effect_slot, expire_tick) == 16, "effect offset freeze");
static_assert(offsetof(mc_effect_slot, flags) == 24, "effect offset freeze");
static_assert(offsetof(mc_effect_slot, active) == 25, "effect offset freeze");
static_assert(sizeof(mc_passenger_slot) == 24, "passenger slot must be 24 B");
static_assert(offsetof(mc_passenger_slot, vehicle_id) == 0, "passenger offset freeze");
static_assert(offsetof(mc_passenger_slot, count) == 4, "passenger offset freeze");
static_assert(offsetof(mc_passenger_slot, passenger_ids) == 8, "passenger offset freeze");
static_assert(sizeof(mc_ext_header) == 256, "ext header (incl. bitmap) must be 256 B");
static_assert(offsetof(mc_ext_header, active_effect_bitmap) == 128, "bitmap offset freeze");
static_assert(MC_EFFECT_BITMAP_BYTES == 128, "effect bitmap must be 128 B (1024 bits)");
static_assert(sizeof(mc_ext_state) == 256 + MC_EFFECT_CAPACITY * 32 + 64 * 24,
              "ext state must be 34,560 B");
static_assert(offsetof(mc_ext_state, effects) == 256, "ext effects offset freeze");
static_assert(offsetof(mc_ext_state, passengers) == 256 + MC_EFFECT_CAPACITY * 32,
              "ext passengers offset freeze");
static_assert(MC_EXT_SIDECAR_OFFSET ==
                  MC_ENTITY_POOL_CAPACITY * 48u + 128u + MC_ENTITY_POOL_CAPACITY * 80u,
              "ext sidecar must follow combat sidecar");
#endif /* __cplusplus */

#ifdef __cplusplus
extern "C" {
#endif

/* ---------------------------------------------------------------- C API */
struct mc_bridge; /* 前向声明（只用指针；可为 NULL，表示取 mc_bridge_current()） */

/* 初始化 sidecar 头（幂等）。由 mc_entity_pool() 在宿主启动期调用一次；
 * 各战斗入口也会兜底调用。magic 最后写入 → 读者看到 magic 即字段已就绪。 */
void mc_combat_ensure_init(void);

/* 一次攻击结算（完整战斗语义：无敌帧 / 扣血 / 击退 / 死亡 / 掉落记录）。
 *   b             : 桥句柄（NULL → mc_bridge_current()；用于取宿主 tick）
 *   attacker_slot : 攻击者实体池槽
 *   target_slot   : 目标实体池槽
 *   damage        : 伤害值（<=0 / NaN → MC_COMBAT_BAD_PARAM）
 * 返回 MC_COMBAT_*；绝不抛异常（C ABI 边界）。
 */
int mc_combat_attack(struct mc_bridge* b, int attacker_slot, int target_slot, float damage);

/* 攻击请求信箱消费（仅供 JNI 落点 mc_jni_entityDamage 使用）。
 * Java 侧在调用 entityDamage 之前写入 request_attacker/request_seq。
 *   *out_attacker = -1 表示"本次不是攻击请求"（按普通 damage 处理）。
 * 返回 1 = 命中一个**有效**攻击请求（已 ack，已给出攻击者 slot）；
 *      0 = 无请求 / 请求无效（也 ack，避免陈旧请求劫持后续普通 damage）。
 * 绝不抛异常。amount 仅用于日志语义占位（保留签名以对齐 JNI 参数）。
 */
int mc_combat_claim_request(int target_slot, double amount, int* out_attacker);

/* 槽当前剩余无敌帧（tick）：max(0, hurt_until_tick - 宿主 tick)。无效 slot 返回 0。 */
int mc_combat_hurt_time(int slot);

/* 清空一个槽的战斗 SoA（spawn 复用 / despawn 时调用）。无效 slot 静默忽略。 */
void mc_combat_reset_slot(int slot);

/* 持续性能基线：mc_combat_attack 的单点微基准（多轮取最小 ns/次），并打印一行
 *   [combat-bench] mc_combat_attack ops=... ns_per_op=... immunity_fastpath_ns_per_op=...
 *                 entity_damage_ns_per_op=...
 *   iterations = 0 → 默认 2,000,000 次/轮 × 9 轮。
 * 基准前后快照/还原整块战斗侧车，不污染任何运行期计数器；返回最小 ns/次。
 * 等价 CLI 能力：环境变量 MCCHAJIAN_COMBAT_BENCH=<iters>（宿主启动期自动跑一次）。
 * （命令行解析位于 native/src/host/main.cpp，本任务写域禁止，故以环境变量提供。） */
double mc_combat_bench(uint32_t iterations);

#ifdef __cplusplus
}
#endif

/* ============================================================================
 *  热路径内联（P23-opt）——**只搬运实现位置，不改语义**
 *
 *  为什么放在这一头文件：
 *    Release/RelWithDebInfo 开 /GL + /LTCG 后跨 TU 已可内联；但 Debug 门禁配置
 *    是 /Od（且不启用 LTCG），若仍按“每次攻击 6+ 次跨 TU 调用”写，Debug 实测
 *    105–122 ns/次。把这些“每击必调”的原函数逐字搬到 header 并强制内联后，
 *    同一份 C++ 源码在 /Od /Ob1（Debug）与 /O2 + LTCG（Release）下都是零调用。
 *
 *  逐位一致的实现约束（本段代码必须与旧 combat.cpp 逐条等价）：
 *    - 距离 sqrt 与速度 sqrt 均用 SSE sqrtsd（IEEE 正确舍入，与 CRT sqrt 同结果）；
 *      仅 NaN/负数输入回退 std::sqrt（保留旧 CRT 的 NaN 载荷行为）。
 *    - isfinite 用 IEEE-754 位判断（等价于 std::isfinite，且避免 Debug 下 _dclass 调用）。
 *    - factor 的 clamp 用显式三目（不得换 std::min/max：后者对 NaN 语义不同）。
 *    - 速度封顶前的平方比较只用于“确定不需要开方”的保守快路：条件取严格小于
 *      cap² 的阈值（见 kSpeedSqLower），数学上可证明 sqrt 后必然 <= cap，故行为不变。
 *    - 所有字段读写顺序、返回值、header/sidecar/pool 的写集与旧实现一致。
 * ========================================================================== */
#ifdef __cplusplus

#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>

#if defined(_M_X64) || defined(__x86_64__)
#include <immintrin.h> /* _mm_sqrt_sd / _mm_set_sd / _mm_cvtsd_f64（IEEE 正确舍入） */
#endif

#include "mcchajian/bridge/impl/bridge_impl.h"

namespace mcchajian::bridge::hot {

/* ---------------------------------------------------------------- 冻结的实体池槽
 * 48 B/槽（契约 docs/contracts/entity-pool-v1.md 冻结）；定义搬到此 header 只为让
 * 访问器内联。entitypool.cpp 仍以同一份定义做静态断言并持有唯一实例。 */
struct EntitySlot {
    std::uint32_t id;        /* +0  */
    std::uint32_t type;      /* +4  */
    double        x;         /* +8  */
    double        y;         /* +16 */
    double        z;         /* +24 */
    double        health;    /* +32 */
    std::uint32_t dead;      /* +40 */
    std::uint32_t reserved;  /* +44 */
};

struct EntityPoolBlock {
    EntitySlot      slots[MC_ENTITY_POOL_CAPACITY];   /* 池：capacity * 48 B */
    mc_combat_state combat;      /* 紧随其后：战斗侧车 */
    mc_ext_state    ext;         /* 紧随其后：效果/乘客侧车 */
};

extern EntityPoolBlock g_entity_pool_block;  /* 唯一定义在 entitypool.cpp */

static_assert(sizeof(EntitySlot) == 48, "槽必须是 48 B");
static_assert(offsetof(EntitySlot, id) == 0, "id 必须在 +0");
static_assert(offsetof(EntitySlot, type) == 4, "type 必须在 +4");
static_assert(offsetof(EntitySlot, x) == 8, "x 必须在 +8");
static_assert(offsetof(EntitySlot, y) == 16, "y 必须在 +16");
static_assert(offsetof(EntitySlot, z) == 24, "z 必须在 +24");
static_assert(offsetof(EntitySlot, health) == 32, "health 必须在 +32");
static_assert(offsetof(EntitySlot, dead) == 40, "dead 必须在 +40");
static_assert(offsetof(EntitySlot, reserved) == 44, "reserved 必须在 +44");
static_assert(offsetof(EntityPoolBlock, slots) == 0, "池必须在块首（基址不变）");
static_assert(offsetof(EntityPoolBlock, combat) == MC_ENTITY_POOL_CAPACITY * 48,
              "战斗侧车必须紧接在实体池之后");
static_assert(offsetof(EntityPoolBlock, ext) == MC_EXT_SIDECAR_OFFSET,
              "ext 侧车必须紧接战斗侧车");
static_assert(sizeof(EntityPoolBlock) == MC_ENTITY_POOL_CAPACITY * 48 +
                                               sizeof(mc_combat_state) +
                                               sizeof(mc_ext_state),
              "块 = 池 + 战斗侧车 + ext 侧车");

/* ---------------------------------------------------------------- 内联访问器 */
/* 有效槽：越界或空槽（id == 0）一律 nullptr。与旧 slot_of() 逐条等价。 */
__forceinline EntitySlot* entity_slot(int slot) noexcept {
    if (static_cast<std::uint32_t>(slot) >= MC_COMBAT_CAPACITY) {
        return nullptr;
    }
    EntitySlot* s = &g_entity_pool_block.slots[slot];
    return (s->id == 0) ? nullptr : s;
}
__forceinline const EntitySlot* entity_slot_const(int slot) noexcept {
    return entity_slot(slot);
}

__forceinline mc_combat_state* combat_state() noexcept {
    return &g_entity_pool_block.combat;
}

/* ext 侧车（效果/乘客）—— 只读访问器；写者只有 Java（见 mc_ext_state 注释）。 */
__forceinline mc_ext_state* ext_state() noexcept {
    return &g_entity_pool_block.ext;
}

__forceinline std::uint32_t entity_id(int slot) noexcept {
    const EntitySlot* s = entity_slot_const(slot);
    return (s == nullptr) ? 0u : s->id;
}

__forceinline int entity_type(int slot) noexcept {
    const EntitySlot* s = entity_slot_const(slot);
    return (s == nullptr) ? -1 : static_cast<int>(s->type);
}

__forceinline int entity_is_dead(int slot) noexcept {
    const EntitySlot* s = entity_slot_const(slot);
    return (s == nullptr) ? 1 : ((s->dead != 0u) ? 1 : 0);
}

/* 完整坐标访问器（对外 C API 语义，写 x/y/z 指针）。 */
__forceinline int entity_position(int slot, double* x, double* y, double* z) noexcept {
    const EntitySlot* s = entity_slot_const(slot);
    if (s == nullptr) {
        return 0;
    }
    if (x != nullptr) {
        *x = s->x;
    }
    if (y != nullptr) {
        *y = s->y;
    }
    if (z != nullptr) {
        *z = s->z;
    }
    return 1;
}

/* 扣血（旧 mc_entity_damage 的逐字内联版本：amount>0 且未死亡才结算）。 */
__forceinline int entity_damage(int slot, double amount) noexcept {
    EntitySlot* s = entity_slot(slot);
    if (s == nullptr) {
        return -1;
    }
    if (!(amount > 0.0) || s->dead != 0) {
        return 0;
    }
    s->health -= amount;
    if (s->health <= 0.0) {
        s->health = 0.0;
        s->dead = 1;
        return 1;
    }
    return 0;
}

/* ---------------------------------------------------------------- 数值原语 */
#if defined(_MSC_VER)
#define MC_NOINLINE __declspec(noinline)
#else
#define MC_NOINLINE __attribute__((noinline))
#endif

/* IEEE-754 isfinite：指数位全 1 ⇒ Inf/NaN ⇒ false。与 std::isfinite 对所有 double
 * 输入等价（含 sNaN 位型，只看位不看 FP 异常标志）。x86 上用 movq 直接把 double
 * 挪进 GPR（避免 /Od 常见的“先落栈再按整数读”）；其它平台用 memcpy。 */
__forceinline bool is_finite(double v) noexcept {
    std::uint64_t bits;
#if defined(_M_X64) || defined(__x86_64__)
    bits = static_cast<std::uint64_t>(_mm_cvtsi128_si64(_mm_castpd_si128(_mm_set_sd(v))));
#else
    std::memcpy(&bits, &v, sizeof(bits));
#endif
    return (bits & 0x7FF0000000000000ull) != 0x7FF0000000000000ull;
}

/* IEEE 正确舍入平方根：x86-64 用 sqrtsd（与 CRT sqrt 结果位相同；CRT 对负数走
 * 分支返回同样的 NaN，这里对 NaN/负数保持回退，确保 NaN 载荷与旧实现一致）。 */
__forceinline double sqrt_exact(double v) noexcept {
#if defined(_M_X64) || defined(__x86_64__)
    if (!(v >= 0.0)) { /* NaN 或负数：保持旧 CRT sqrt 行为（NaN 载荷一致） */
        return std::sqrt(v);
    }
    const __m128d x = _mm_set_sd(v);
    return _mm_cvtsd_f64(_mm_sqrt_sd(x, x));
#else
    return std::sqrt(v);
#endif
}

/* 共享头 tick 的 relaxed 读。
 * bridge_impl.h 的 load_relaxed() 在 MSVC 下会经由 std::atomic_ref 的 STL 辅助
 * 函数（??$_Atomic_address_as@...）产生一次真实 call（实测 Debug/Release 都不内联），
 * 而 x86-64 上 aligned 8B 读数本身是原子的、relaxed 又无任何顺序约束 —— 两者机器码
 * 等价（一条 mov）。此处直接按位读取，消除该 call；读出值与其他可观察行为与旧实现
 * 逐位一致（tick_index 只由宿主线程推进，JNI 侧只读）。 */
__forceinline std::uint64_t load_tick_relaxed(const std::uint64_t& v) noexcept {
    std::uint64_t out;
    std::memcpy(&out, &v, sizeof(out));
    return out;
}

/* 宿主 tick（桥未就绪 → 0）。与旧 host_tick() 逐字等价。 */
__forceinline std::uint64_t host_tick(mc_bridge* b) noexcept {
    if (b == nullptr) {
        b = mc_bridge_current();
    }
    if (b == nullptr || b->header == nullptr) {
        return 0;
    }
    return load_tick_relaxed(b->header->tick_index);
}

/* 死亡记账（冷路径，noinline：移出热函数以压缩热路径的寄存器保存/栈帧）。
 * 与旧 attack_impl 的死亡分支逐条等价。 */
MC_NOINLINE inline int kill_accounting(mc_combat_header* h, mc_combat_slot* ts, int target_slot,
                                       int attacker_slot, std::uint64_t now) noexcept {
    /* ---- 死亡记账（简版掉落：只记录数量，不掉落实体）---- */
    const std::uint32_t drops = (entity_type(target_slot) == 1) ? 1u : 0u;
    ts->drop_count = drops;
    h->deaths_total += 1u;
    h->last_death_tick = now;
    h->last_death_victim = static_cast<std::uint32_t>(target_slot);
    h->last_death_killer = static_cast<std::uint32_t>(attacker_slot);
    h->last_death_drops = drops;
    h->last_result = static_cast<std::int32_t>(MC_COMBAT_KILL);
    return MC_COMBAT_KILL;
}

/* ---------------------------------------------------------------- 一次攻击结算
 * 旧 combat.cpp 的 attack_impl() 逐字搬移（唯一改动：跨 TU 调用→内联、y 坐标
 * 不再无谓读取（旧实现读后立即 (void) 丢弃，不参与任何输出）、isfinite/sqrt 原语）。 */
__forceinline int combat_attack_resolved(mc_bridge* b, int attacker_slot, int target_slot,
                                         float damage_f, bool absorbed, double impulse,
                                         bool grounded, double revive_health = 0.0,
                                         double incoming_x = 0, double incoming_z = 0) noexcept {
    mc_combat_state* st = combat_state();
    mc_combat_header* h = &st->header;

    if (static_cast<std::uint32_t>(attacker_slot) >= MC_COMBAT_CAPACITY
            || static_cast<std::uint32_t>(target_slot) >= MC_COMBAT_CAPACITY
            || attacker_slot == target_slot) {
        h->last_result = static_cast<std::int32_t>(MC_COMBAT_INVALID);
        return MC_COMBAT_INVALID;
    }
    const double damage = static_cast<double>(damage_f);
    if (!is_finite(damage) || damage < 0.0 || (damage == 0.0 && !absorbed)) {
        h->last_result = static_cast<std::int32_t>(MC_COMBAT_BAD_PARAM);
        return MC_COMBAT_BAD_PARAM;
    }
    const EntitySlot* as = entity_slot_const(attacker_slot);
    EntitySlot* ts_slot = entity_slot(target_slot);
    const std::uint32_t attacker_id = (as == nullptr) ? 0u : as->id;
    const std::uint32_t target_id = (ts_slot == nullptr) ? 0u : ts_slot->id;
    if (attacker_id == 0u || target_id == 0u) {
        h->last_result = static_cast<std::int32_t>(MC_COMBAT_INVALID);
        return MC_COMBAT_INVALID;
    }
    if (ts_slot->dead != 0u) {
        h->last_result = static_cast<std::int32_t>(MC_COMBAT_DEAD);
        return MC_COMBAT_DEAD;
    }
    mc_combat_slot* ts = &st->slots[target_slot];
    if (ts->invulnerable != 0u) {
        h->last_result = static_cast<std::int32_t>(MC_COMBAT_INVULNERABLE);
        return MC_COMBAT_INVULNERABLE;
    }
    const std::uint64_t now = host_tick(b);
    if (ts->hurt_until_tick > now) {
        h->last_result = static_cast<std::int32_t>(MC_COMBAT_IMMUNE);
        return MC_COMBAT_IMMUNE;
    }

    /* ---- 击退（先算速度，致死一击也保留死亡击退）---- */
    // A ranged hit follows the projectile, even if the shooter has moved since release.
    const bool directional = incoming_x != 0 || incoming_z != 0;
    const double dx = directional ? incoming_x : ts_slot->x - as->x;
    const double dz = directional ? incoming_z : ts_slot->z - as->z;
    const double d = sqrt_exact(dx * dx + dz * dz);
    double dirx = 0.0;
    double dirz = 1.0; /* 攻击者与目标水平重合：固定 +Z，保证确定性 */
    if (d > (impulse >= 0.0 ? 1.0e-5 : 1.0e-4)) {
        dirx = dx / d;
        dirz = dz / d;
    }
    double factor = 1.0 - d / 8.0;
    if (factor < 0.25) {
        factor = 0.25;
    } else if (factor > 1.0) {
        factor = 1.0;
    }
    // A resolved player hit already includes enchantments, sprinting and
    // resistance. The exported four-argument combat API keeps its old impulse.
    const bool resolved = impulse >= 0.0;
    if (resolved && d <= 1.0e-5) {
        dirx = 1.0;
        dirz = 0.0;
    }
    const double strength = resolved ? impulse : 0.4 * factor;
    const double upward = resolved ? (grounded ? (strength < 0.4 ? strength : 0.4) : 0.0) : 0.36;
    double vx = ts->velocity_x + dirx * strength;
    double vy = ts->velocity_y + upward;
    double vz = ts->velocity_z + dirz * strength;

    /* 速度封顶：先做平方比较快路（阈值严格小于 3.2²，sqrt 后必 <= 3.2 ⇒ 无需开方）；
     * 只有可能触顶时才做第二次（也是最后一次）开方。 */
    const double speed_sq = vx * vx + vy * vy + vz * vz;
    double speed = 0.0;
    if (!(speed_sq < (3.2 * 3.2 - 1.0e-12))) {
        speed = sqrt_exact(speed_sq);
    }
    if (speed > 3.2) {
        const double scale = 3.2 / speed;
        vx *= scale;
        vy *= scale;
        vz *= scale;
    }
    ts->velocity_x = vx;
    ts->velocity_y = vy;
    ts->velocity_z = vz;

    /* ---- 扣血（复用冻结的池语义：amount>0 且未死亡在上面都已判定，故此处必结算）----
     * 与旧 mc_entity_damage 的 `s->health -= amount` 是同一次舍入；hp<=0 时置 0 并标记死亡。 */
    ts->hurt_until_tick = now + static_cast<std::uint64_t>(MC_COMBAT_HURT_TICKS);
    ts->last_hurt_by_id = attacker_id;
    ts->last_damage = damage;
    const double hp = ts_slot->health - damage;
    ++h->attack_count;
    if (hp <= 0.0) {
        // A cancelled Paper death still counts as an accepted attack. Never
        // debit death counters, expose a dead slot or roll loot on this path.
        if (revive_health > 0.0 && is_finite(revive_health)) {
            ts_slot->health = revive_health;
            h->last_result = static_cast<std::int32_t>(MC_COMBAT_HIT);
            return MC_COMBAT_HIT;
        }
        ts_slot->health = 0.0;
        ts_slot->dead = 1u;
        return kill_accounting(h, ts, target_slot, attacker_slot, now);
    }
    ts_slot->health = hp;
    h->last_result = static_cast<std::int32_t>(MC_COMBAT_HIT);
    return MC_COMBAT_HIT;
}

__forceinline int combat_attack(mc_bridge* b, int attacker_slot, int target_slot,
                                float damage_f) noexcept {
    return combat_attack_resolved(b, attacker_slot, target_slot, damage_f, false, -1.0, true);
}

/* ---------------------------------------------------------------- 攻击请求信箱
 * 旧 mc_combat_claim_request() 逐字搬移。 */
__forceinline int claim_request(int target_slot, double amount, int* out_attacker) noexcept {
    if (out_attacker != nullptr) {
        *out_attacker = -1;
    }
    mc_combat_state* st = combat_state();
    mc_combat_header* h = &st->header;
    const std::uint32_t seq = h->request_seq;
    if (seq == h->request_ack) {
        return 0; /* 未武装 */
    }
    /* 无论参数是否有效都推进 ack：陈旧/非法请求不得劫持后续普通 damage。 */
    const int attacker = h->request_attacker;
    h->request_ack = seq;
    (void)target_slot;
    (void)amount;
    if (attacker < 0 || static_cast<std::uint32_t>(attacker) >= MC_COMBAT_CAPACITY) {
        return 0;
    }
    if (entity_id(attacker) == 0u) {
        return 0;
    }
    if (out_attacker != nullptr) {
        *out_attacker = attacker;
    }
    return 1;
}

} /* namespace mcchajian::bridge::hot */

#endif /* __cplusplus */
