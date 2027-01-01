// 实体池（契约 docs/contracts/entity-pool-v1.md）；实现见 entitypool.cpp
// ---------------------------------------------------------------------------
// P22（combat-sidecar-v1）：槽布局（48 B）保持不变；战斗状态放在实体池基址
// **之后**的并行 SoA 侧车里（combat.h；基址 = mc_entity_pool() + 3072）。
// 老读者只用前 3,072 B → 逐字节兼容。
//
// P1-10（itemdrop-v1）：新增实体类型分类 `mc_entity_type_item`。掉落物需要
// itemId/count/NBT 等 48 B 放不下的额外数据，且数量经常超过冻结的 64 槽容量，
// 故它**不占池槽**：实体状态存 `itemdrop.h` 的 ITEMDROP1 并行 SoA 表（容量 128，
// 显式 magic/abi），但 wire entity_id 仍从**本池的同一个自增分配器**取号
// （`mc_entity_alloc_id()`），保证同一客户端看到的实体 id 全局唯一。
#pragma once
#include <cstdint>
#include "layout.gen.h"

/* 实体池槽数（玩家/僵尸等非掉落物实体）。由 layout/sidecar_layout.json 生成：
 * 默认 4096（可按目标内存/人数改 schema 重新生成并重建两端），不再有 64/512
 * 固定截断；玩家注册表本身按需增长，仅受 --max-players 与实体池槽位约束。 */
#define MC_ENTITY_POOL_CAPACITY MC_LAYOUT_ENTITY_POOL_CAPACITY

#ifdef __cplusplus
extern "C" {
#endif

/* ---------------------------------------------------------------- 实体类型分类
 * 池 type 字段（+4 u32）与网络层 Add Entity 的 entity_type 是两套 id：
 *   - 本枚举 = 桥内部分类（type 字段）；
 *   - 协议 registry id 由网络层常量给出（774：player=155、item=71、zombie=150）。
 * 只增不减：0/1 的数值是冻结契约，item 追加为 2。 */
enum mc_entity_type {
    mc_entity_type_player = 0,
    mc_entity_type_zombie = 1,
    mc_entity_type_item   = 2
};

void*    mc_entity_pool(void);
uint32_t mc_entity_pool_capacity(void);
int      mc_entity_spawn(uint32_t type, double x, double y, double z, double health);
void     mc_entity_despawn(int slot);
int      mc_entity_damage(int slot, double amount);
void     mc_entity_set_health(int slot, double health);
double   mc_entity_health(int slot);

/* 分配一个**全网唯一** wire entity id（池实体与掉落物共用同一自增计数器）。
 * 与 `mc_entity_spawn` 内部取号逐字节同源；跳过 0（空槽）与 0xFFFFFFFF（哨兵）。
 * 用途：itemdrop 表在生成掉落物实体时取 id（itemdrop.h 的 spawn 内部即调用它）。 */
uint32_t mc_entity_alloc_id(void);

/* 当前 id 计数器值（诊断/自测用；下一个分配 = counter+1，跳过保留值）。 */
uint32_t mc_entity_id_counter(void);

// ---------------------------------------------------------------- 只读访问器
// 供 combat.cpp 等桥内模块读取池内真实字段；无效 slot 返回 0 / 写 0。
// （Java 侧仍走 Unsafe 直读，不经过这些函数。）
uint32_t mc_entity_id(int slot);    // 槽内实体 id；0 = 空槽
int      mc_entity_type(int slot);  // 池 type（0=PLAYER, 1=ZOMBIE, 2=其它）；-1 = 空槽
int      mc_entity_is_dead(int slot); // 1 = 已死亡 / 空槽；0 = 存活
int      mc_entity_position(int slot, double* x, double* y, double* z); // 1 = 有效

// ---------------------------------------------------------------- 战斗侧车
// 战斗 SoA 基址（== mc_entity_pool() + MC_COMBAT_SIDECAR_OFFSET）。
// 随实体池同一块静态存储分配，进程内地址稳定；不会为 nullptr（池恒存在）。
void* mc_entity_combat_state(void);

#ifdef __cplusplus
}

namespace mcchajian::bridge::hot {
// One physical slot and a contiguous range of wire IDs (including the parent).
int spawn_multipart(std::uint32_t type, double x, double y, double z, double health,
                    std::uint32_t count);
}
#endif
