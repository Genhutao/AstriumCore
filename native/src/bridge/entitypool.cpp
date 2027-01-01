// ============================================================================
//  实体池（P9-1 / A-4）
//  契约：docs/contracts/entity-pool-v1.md（冻结）
//
//  Java 不再持有 health/damage/dead 计算：血量状态全部在 C++ 侧维护。
//  Java 通过宿主在 JVM_Create 前导出的 MCCHAJIAN_ENTITY_POOL 环境变量拿到
//  池基址，用 Unsafe 直读（0 JNI）；写接口走 1 次 JNI（spawn/damage/setHealth/
//  despawn）。despawn 把槽整槽清零（id=0），后续 spawn 可复用该槽（R1 槽泄漏整改）。
//
//  槽布局（冻结，48 B/槽）：
//    +0  u32 id      （0 = 空槽）
//    +4  u32 type    （0=PLAYER, 1=ZOMBIE）
//    +8  f64 x
//    +16 f64 y
//    +24 f64 z
//    +32 f64 health
//    +40 u32 dead    （0/1）
//    +44 u32 reserved（0）
//
//  池：64 槽 × 48 B = 3,072 B 的静态数组，alignas(64) 保证基址 64B 对齐与
//  进程内地址稳定（Java 侧缓存基址，不能因重分配而失效）。
//
//  P22（combat-sidecar-v1，只增不减）：战斗新字段（无敌帧/击退速度/掉落记录…）
//  绝不挤进上面这块冻结布局，而是作为**并行 SoA 侧车**紧接在 3,072 B 之后：
//      EntityPoolBlock { EntitySlot slots[64]; mc_combat_state combat; }
//  mc_entity_pool() 仍返回 &slots（同一基址、前 3,072 B 逐字节不变），
//  mc_entity_combat_state() 返回 &combat（= 基址 + 3072）。Java 侧同样用
//  MCCHAJIAN_ENTITY_POOL + 3072 定位，布局版本见 combat.h 的 magic/abi。
//
//  P23（热路径内联，只优化不改语义）：槽/块类型与只读访问器已连同静态断言搬到
//  combat.h 的 mcchajian::bridge::hot 段（同一份定义、逐字节不变），以便 combat
//  攻击热路径零跨 TU 调用。本文件只负责**唯一定义**（池实例 + 自增 id）与 C API
//  的薄委托；所有导出函数的行为与旧实现逐条等价。
// ============================================================================
#include "entitypool.h"

#include <cstddef>
#include <cstdint>
#include <atomic>
#include <bit>

#include "combat.h"
#include "itemdrop.h"

namespace {

constexpr std::uint32_t kCapacity = MC_ENTITY_POOL_CAPACITY;

} // namespace

// ---------------------------------------------------------------- 唯一定义
// 池 + 战斗侧车同一块静态存储：进程启动即有稳定地址，无需堆分配，绝不重定位。
// 类型与全部布局静态断言在 combat.h hot 段（与内联访问器共用同一份定义）。
namespace mcchajian::bridge::hot {
alignas(64) EntityPoolBlock g_entity_pool_block = {};

// P1-10：掉落物 ITEMDROP1 并行 SoA 侧车（布局/断言见 itemdrop.h）。
// 与池同类型静态存储：进程内地址稳定，宿主在 JVM 创建前把它写进
// MCCHAJIAN_ITEMDROP 环境变量，Java 侧 0 JNI 直读直写。
// 放在本 TU 的理由：本 TU 是冻结配置里唯一的 /O2 实体 TU（CMakeLists 不可改），
// 热入口 mc_itemdrop_spawn/tick/despawn 的导出定义也在此，内联后整条热路径 /O2。
alignas(64) ItemDropBlock g_itemdrop_block = {};

// P1-10：state → 是否实心 的预处理直查表（32 KiB；init 时按注册表 flags 一次性填，
// 语义与逐次 mc_reg_flags(mc_reg_block_of_state(s)) 逐位一致）。碰撞判定每实体每 tick
// 必调，故把 2 次跨 TU 调用换成本地 u8 读（CMakeLists 冻结、无 LTCG）。
alignas(64) std::uint8_t g_itemdrop_solid_by_state[kItemDropSolidStateCap] = {};
} // namespace mcchajian::bridge::hot

extern "C" {

void* mc_entity_pool(void) {
    // 宿主启动期在 JVM_Create 前调用：顺带初始化战斗侧车头（幂等）。
    mc_combat_ensure_init();
    // P1-10：初始化掉落物侧车头 + 导出 MCCHAJIAN_ITEMDROP（幂等；默认 0 输出）。
    mc_itemdrop_ensure_init();
    return static_cast<void*>(mcchajian::bridge::hot::g_entity_pool_block.slots);
}

uint32_t mc_entity_pool_capacity(void) {
    return kCapacity;
}

// ---------------------------------------------------------------- 共享实体 id
// 池实体与掉落物实体共用同一个自增计数器（存于 ITEMDROP 表头，Java 侧可用
// Unsafe CAS 直接取号 → 生成掉落物 0 JNI）。0 = 空槽、0xFFFFFFFF = 分配哨兵，
// 两者都不发出。
uint32_t mc_entity_alloc_id(void) {
    return mcchajian::bridge::hot::itemdrop_alloc_entity_id();
}

uint32_t mc_entity_id_counter(void) {
    return mcchajian::bridge::hot::itemdrop_entity_id_counter();
}

void* mc_entity_combat_state(void) {
    return static_cast<void*>(&mcchajian::bridge::hot::g_entity_pool_block.combat);
}

int mc_entity_spawn(uint32_t type, double x, double y, double z, double health) {
    return mcchajian::bridge::hot::spawn_multipart(type, x, y, z, health, 1u);
}

} // extern "C"

int mcchajian::bridge::hot::spawn_multipart(std::uint32_t type, double x, double y, double z,
                                           double health, std::uint32_t count) {
    using mcchajian::bridge::hot::EntitySlot;
    EntitySlot* slots = mcchajian::bridge::hot::g_entity_pool_block.slots;
    for (std::uint32_t i = 0; i < kCapacity; ++i) {
        EntitySlot& s = slots[i];
        if (s.id != 0) {
            continue;
        }
        // P1-10：wire entity id 与掉落物实体共用同一分配器（唯一 id 空间）。
        const std::uint32_t id = itemdrop_alloc_entity_ids(count);
        if (!id) return -1;
        // 槽复用：先清战斗侧车（上一任实体的无敌帧/速度/掉落记录不得残留）。
        mc_combat_reset_slot(static_cast<int>(i));
        s.id       = id;
        s.type     = type;
        s.x        = x;
        s.y        = y;
        s.z        = z;
        s.health   = health;
        s.dead     = (health > 0.0) ? 0u : 1u; // health <= 0（含 0）即死
        s.reserved = 0;
        return static_cast<int>(i);
    }
    return -1; // 池满
}

extern "C" {

void mc_entity_despawn(int slot) {
    mcchajian::bridge::hot::EntitySlot* s = mcchajian::bridge::hot::entity_slot(slot);
    if (s == nullptr) {
        return;
    }
    // 整槽清空：空槽的 health/dead 读出来必须是 0，避免 Java 直读残留旧血量。
    *s = mcchajian::bridge::hot::EntitySlot{};
    // 战斗侧车同样清空（槽已被归还，后续 spawn 复用前也不会带着旧战斗状态）。
    mc_combat_reset_slot(slot);
}

int mc_entity_damage(int slot, double amount) {
    return mcchajian::bridge::hot::entity_damage(slot, amount);
}

void mc_entity_set_health(int slot, double health) {
    mcchajian::bridge::hot::EntitySlot* s = mcchajian::bridge::hot::entity_slot(slot);
    if (s == nullptr) {
        return;
    }
    // health = max(0, h)；NaN 归 0（!(h > 0) 覆盖负数、0、NaN）
    if (!(health > 0.0)) {
        health = 0.0;
    }
    s->health = health;
    // round 142：dead 必须镜像当前 health —— 重生 setHealth(20) 要把 dead 清回 0，
    // 否则第二次死亡时 player_death_watch_tick 仍视作"已报告"，不再发 0x42 死亡事件。
    s->dead = (health > 0.0) ? 0u : 1u;
}

double mc_entity_health(int slot) {
    const mcchajian::bridge::hot::EntitySlot* s =
        mcchajian::bridge::hot::entity_slot_const(slot);
    return (s == nullptr) ? 0.0 : s->health;
}

// ---------------------------------------------------------------- 只读访问器
uint32_t mc_entity_id(int slot) {
    return mcchajian::bridge::hot::entity_id(slot);
}

int mc_entity_type(int slot) {
    return mcchajian::bridge::hot::entity_type(slot);
}

int mc_entity_is_dead(int slot) {
    return mcchajian::bridge::hot::entity_is_dead(slot);
}

int mc_entity_position(int slot, double* x, double* y, double* z) {
    return mcchajian::bridge::hot::entity_position(slot, x, y, z);
}

// ---------------------------------------------------------------- P1-10 掉落物
// 热入口的导出定义放在本 TU（/O2）：实现全部内联自 itemdrop.h 的 hot 段，
// 因此 Debug 门禁配置下 spawn/tick/despawn 也是优化后的代码（CMakeLists 冻结，
// 不能给 itemdrop.cpp 单独加 /O2）。冷路径（init/pickup/dump/bench/自测）在
// itemdrop.cpp，不在每 tick 路径上。
__forceinline static void itemdrop_ensure_ready() {
    if (mcchajian::bridge::hot::g_itemdrop_block.header.magic != MC_ITEMDROP_MAGIC) {
        mc_itemdrop_ensure_init();
    }
}

void* mc_itemdrop_state(void) {
    itemdrop_ensure_ready();
    return static_cast<void*>(&mcchajian::bridge::hot::g_itemdrop_block);
}

uint32_t mc_itemdrop_capacity(void) {
    return MC_ITEMDROP_CAPACITY;
}

int mc_itemdrop_spawn(struct mc_chunk_store* s, double x, double y, double z, int item_id,
                      int count) {
    itemdrop_ensure_ready();
    return mcchajian::bridge::hot::itemdrop_spawn_impl(s, x, y, z, item_id, count);
}

int mc_itemdrop_tick(struct mc_chunk_store* s, double dt) {
    itemdrop_ensure_ready();
    return mcchajian::bridge::hot::itemdrop_tick_impl(s, dt);
}

int mc_itemdrop_despawn(int slot) {
    return mcchajian::bridge::hot::itemdrop_despawn_impl(slot);
}

int mc_itemdrop_view_at(int slot, mc_itemdrop_view* out) {
    return mcchajian::bridge::hot::itemdrop_view_impl(slot, out);
}

int mc_itemdrop_active_count(void) {
    return mcchajian::bridge::hot::itemdrop_active_count_impl();
}

uint32_t mc_itemdrop_active_slots(int32_t* out, uint32_t cap) {
    uint32_t written = 0;
    for (uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
        uint64_t bits = std::atomic_ref<uint64_t>(
                               mcchajian::bridge::hot::g_itemdrop_block.active[w])
                            .load(std::memory_order_acquire);
        while (bits != 0u) {
            const uint32_t i = w * 64u + std::countr_zero(bits);
            bits &= bits - 1u;
            if (mcchajian::bridge::hot::itemdrop_live_core(static_cast<int>(i)) == nullptr) {
                continue;
            }
            if (out != nullptr) {
                if (written >= cap) {
                    return written;
                }
                out[written] = static_cast<int32_t>(i);
            }
            ++written;
        }
    }
    return written;
}

} // extern "C"
