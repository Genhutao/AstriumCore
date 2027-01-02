// ============================================================================
//  生物子系统（mobs）—— 真实刷怪 / 简单 AI / 近战 / 掉落 / 网络快照
//
//  设计边界（诚实声明，绝不把未做的说成做了）：
//    * 类型表：157 个 1.21.11 实体类型（network registry id / 宽高 / 类别）
//      来自 reference/mcdata-remote/1.21.11/entities.json；最大血量不在该导出里，
//      常见生物用生成器内记录的 vanilla 值，其余按类别默认值（见
//      tools/regigen/gen_mob_types.py，逐项 health_source 标注）。
//    * 生存体（hostile）可自然刷怪、追踪 16 格内玩家并近战；支持喂食、求偶、繁殖和幼体成长。
//      水平追击、游荡、击退和重力按注册体型与方块状态做连续轴向碰撞检测，
//      支持滑墙、低台阶和一格跳跃。未覆盖游泳、飞行、远程攻击、交易和驯服。
//      未登记形状的模组方块使用注册表 MC_REG_FLAG_SOLID 回退。
//      静态方块数据不含活塞移动进度、潜影盒开度等方块实体的瞬时状态。
//    * 实体池槽：每个 mob 用 mc_entity_spawn(类型 1 = zombie 兼容槽) 占用池槽，
//      wire entity id 从 mc_entity_alloc_id 分配（与玩家/掉落物同一 id 空间）；
//      真实网络类型（150=zombie 等）由本模块持有并下发 Add Entity。
//    * 网络：本模块只维护权威状态；acceptor 的 mob_net_tick 负责按快照差分下发
//      Add Entity / Sync Entity Position / Entity Event / Remove Entities。
//    * 线程：所有 mc_mobs_* 函数只在宿主 tick 线程调用（/summon 命令经 JVM tick
//      线程执行，与 tick_world 同一线程）；连接线程只读快照/排队攻击。
// ============================================================================
#pragma once

#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

struct mc_chunk_store;

typedef struct mc_mob_player {
    int32_t entity_id;
    double x, y, z;
} mc_mob_player;

typedef struct mc_mob_view {
    uint32_t wire_id;       // 网络实体 id（>0）
    int32_t  pool_slot;     // 实体池槽（战斗侧车按槽结算；-1 = 无）
    int32_t  net_type;      // 774 network entity_type id（如 150=zombie）
    int32_t  hostile;
    double   x, y, z;
    double   vx, vy, vz;
    float    yaw, pitch;
    double   health;
    uint32_t flags;         // MC_MOB_FLAG_*
} mc_mob_view;

enum {
    MC_MOB_FLAG_ON_GROUND = 1u << 0,
    MC_MOB_FLAG_HOSTILE   = 1u << 1,
    MC_MOB_FLAG_HURT      = 1u << 2,  // 本 tick 受到伤害（网络层发 Entity Event 2）
    MC_MOB_FLAG_DEAD      = 1u << 3,
    MC_MOB_FLAG_GLOWING   = 1u << 4,
    MC_MOB_FLAG_BABY      = 1u << 5,
    MC_MOB_FLAG_COLD_CHICKEN = 1u << 6,
    MC_MOB_FLAG_WARM_CHICKEN = 1u << 7,
    // Type-specific bits 8..15 do not overlap on the same entity.
    MC_MOB_DRAGON_PHASE_SHIFT = 8,
    MC_MOB_SLIME_MEDIUM = 1u << 8,
    MC_MOB_SHULKER_OPEN = 1u << 8,
    MC_MOB_FLAG_CHARGING = 1u << 16, // Ghast or blaze preparing a fireball
    MC_MOB_FLAG_BURNING = 1u << 17,
    MC_MOB_FLAG_SWELLING = 1u << 18,
    MC_MOB_FLAG_POWERED = 1u << 19,
    MC_MOB_FLAG_IGNITED = 1u << 20,
    MC_MOB_FLAG_DETONATE = 1u << 21,
    MC_MOB_FLAG_PRIMED_NOW = 1u << 22,
    MC_MOB_FLAG_DRAWING = 1u << 23,
    MC_MOB_FLAG_AGGRESSIVE = 1u << 24,
    MC_MOB_FLAG_POISON_HIT = 1u << 25,
    MC_MOB_FLAG_SCREAMING = 1u << 26,
    MC_MOB_FLAG_STARED = 1u << 27,
    MC_MOB_FLAG_HEAD = 1u << 28,
    MC_MOB_FLAG_SUN_SENSITIVE = 1u << 29,
    MC_MOB_FLAG_REGEN_HIT = 1u << 30
};

// Keep bit 31 outside the C enum so its underlying type stays portable.
#define MC_MOB_FLAG_INVISIBLE UINT32_C(0x80000000)

typedef struct mc_mob_attack_event {
    uint32_t wire_id;                  // 攻击者 mob 的 wire id
    int32_t  pool_slot;                // 攻击者 mob 的实体池槽
    int32_t  target_player_entity_id;  // 被攻击玩家 wire id
    double   damage;                  // >0 melee, 0 requests a ghast fireball (verify wire/slot/type)
    double   x, y, z;                  // mob 位置
} mc_mob_attack_event;

// 生命周期。init 清空全部 mob 状态（不销毁 store / 实体池）。
int  mc_mobs_init(struct mc_chunk_store* store);
void mc_mobs_shutdown(void);

// 每 tick 推进：AI 移动/重力/追踪/近战/自然刷怪/远距消失/清理死亡。
// day_time = 世界 dayTime（0..23999，用于昼夜刷怪判定；-1 = 未知/白天）。
// 无在线玩家时只做一次活动表判断（零输出、低成本）。
void mc_mobs_tick(uint64_t tick_index, struct mc_chunk_store* store,
                  const struct mc_mob_player* players, int player_count,
                  int64_t day_time);

// /summon：按 "zombie" / "minecraft:zombie" 生成一只生物。
// 返回 >0 = wire entity id；<=0 失败（-1 类型未知 / -2 池满 / -3 参数非法 /
// -4 无 store / -5 无合法地面）。失败原因见 mc_mobs_last_error()。
int  mc_mobs_summon(const char* type, double x, double y, double z);

// 取最近一次 summon 的错误串（静态缓冲；永不为 nullptr）。
const char* mc_mobs_last_error(void);

// 当前存活 mob 数 / 快照（按数组顺序；返回写入条数）。
int  mc_mobs_count(void);
int  mc_mobs_snapshot(struct mc_mob_view* out, int max);

// 本 tick mob 对玩家发起的近战攻击（网络层在 tick_world 内消费并结算）。
int  mc_mobs_take_player_attacks(struct mc_mob_attack_event* out, int max);

// wire id → 实体池槽（非 mob 返回 -1）。供 Use Entity 攻击路由与测试。
int  mc_mobs_pool_slot_of_wire(uint32_t wire_id);
int  mc_mobs_wire_alive(uint32_t wire_id);
// 只读访问器（wire 不存在返回 0）。位置/类型通常在攻击结算前读取（致死后 mob 已移除）。
int     mc_mobs_net_type(uint32_t wire_id);
double  mc_mobs_wire_x(uint32_t wire_id);
double  mc_mobs_wire_y(uint32_t wire_id);
double  mc_mobs_wire_z(uint32_t wire_id);

// 玩家近战结算 mob（由 acceptor 的 Use Entity/战斗路径调用）。
// attacker_pool_slot = 攻击者（玩家）实体池槽；ax/ay/az = 攻击者位置（击退方向）。
// 返回：1=命中存活，2=命中致死（已移除/掉落已生成），0=无效目标或无敌帧，-1=错误。
// out_health/out_killed 可为 nullptr；out_slot 回写实体池槽（供网络层发动画）。
int  mc_mobs_player_attack(struct mc_bridge* bridge, uint32_t target_wire_id,
                           int attacker_pool_slot, double damage,
                           double ax, double ay, double az,
                           double* out_health, int* out_killed, int* out_slot);

// 仅测试/加速验收用：1 = 自然刷怪每 tick 尝试且忽略昼夜（默认 0 = 20 tick/次、夜晚）。
void mc_mobs_set_spawn_fast(int enabled);

// doMobSpawning 门控：1 = 允许 mc_mobs_tick 的自然刷怪分支（默认；除非启动时
// MCCHAJIAN_MOBS_DISABLE=1）；0 = 禁止自然刷怪（不影响 /summon 与已有 mob 的 AI/近战，
// 也不清除已存在 mob）。运行期可反复切换（/gamerule doMobSpawning）。
void mc_mobs_set_natural_spawning(int enable);
int  mc_mobs_natural_spawning(void);   // 当前值 1/0

// doMobLoot 门控：1 = 玩家击杀 mob 时按战利品表/内置掉落生成掉落物（默认）；
// 0 = 不生成任何击杀掉落物（击杀/移除/伤害/击退/战利品表求值均照常，仅
// spawn_drops_for 提前返回；不影响方块掉落、已有掉落物与 /summon）。运行期可切换。
void mc_mobs_set_loot_enabled(int enable);
int  mc_mobs_loot_enabled(void);       // 当前值 1/0

// 玩家攻击战利品上下文（第 33 轮）：下一次 mc_mobs_player_attack 消费（一次性）。
// looting = 主手抢夺等级；smelts_loot = 主手带 #minecraft:smelts_loot（火焰附加）。
void mc_mobs_set_attack_loot_context(int looting, int smelts_loot);

// 只读诊断/测试：把指定类型召唤到指定坐标（不做地面/世界检查；用于单测）。
int  mc_mobs_summon_raw(const char* type, double x, double y, double z, double health);

// ctypes 直调探针（自建 mob 场景并推进，输出 `[mobs-probe] ...` 行；返回 0 全过）。
// 不依赖 acceptor 网络层：验证类型表 / summon / AI 移动 / 玩家攻击致死 / 掉落。
int  mc_mobs_probe_run(struct mc_chunk_store* store);

// ---- 运行时模组实体类型（Java RealShadowRuntime 注册；network id 从原版 157 之后分配） ----
// 语义边界：默认 0.6x1.8 碰撞箱 / 20 HP / 被动游荡 / 无模组 AI、掉落、交易、繁殖；
// 实体只存在于进程内 mob 表（不写存档，重启后消失）。同名重复注册幂等返回已有 id。
struct mc_mob_type_def;
int  mc_mobs_register_runtime_type(const char* name, float width, float height,
                                   float max_health, int32_t hostile);
// 第 51 轮：回填已登记运行时模组实体类型的真实属性（Fabric DefaultAttributes）。
// max_health 更新 def.max_health（后续 /summon 与存档恢复用真实血量）；attack_damage 用
// 于该类型每次近战事件伤害（默认 3.0）；返回 1=已更新，0=未找到/参数非法。
int  mc_mobs_set_runtime_type_attributes(const char* name, float max_health,
                                         float attack_damage);
// 先查原版 157 类型表，再查运行时模组类型表；未找到返回 nullptr。
const struct mc_mob_type_def* mc_mobs_type_by_id(int32_t net_type);

// ---- 存档持久化（世界根目录 mobs.dat，第 35 轮） --------------------------------------
// mc_mobs_save：把当前全部存活 mob（原版 + 运行时模组类型；类型名/net_type/坐标/速度/
//   朝向/血量/AI 小状态）原子写入 <world_dir>/mobs.dat（.tmp + 替换）。返回写入数量；
//   无世界目录或 IO 失败返回 -1。0 只也会写文件（清掉旧存档）。
// mc_mobs_load：在 mc_mobs_init 之后、模组初始化（运行时实体类型注册）之后调用；按类型名
//   恢复（原版短名/完整 id + 运行时模组 ns:path），未知类型回退 net_type；重新占实体池槽并
//   分配 wire id；血量夹在 [1, max_health]。返回恢复数量；无文件返回 0；损坏返回 -1。
//   已恢复的 mob 由 acceptor 的 mob_net_tick 在玩家进服后以 Add Entity 同步。
int mc_mobs_save(const char* world_dir);
int mc_mobs_load(const char* world_dir);

#ifdef __cplusplus
}
#endif
