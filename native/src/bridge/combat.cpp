// ============================================================================
//  实体战斗（combat-sidecar-v1）—— 实现
//  布局与语义见 combat.h（铁律：只增不减 / 不伪造 / 48 B 槽布局冻结）
//
//  结算顺序（与 vanilla 的"先判免伤，再扣血/击退"一致，简化项已写在 combat.h）：
//    1) 参数 / slot 有效性
//    2) invulnerable（免伤位）
//    3) hurt_time 无敌帧（绝对 tick）
//    4) 击退（写入目标 SoA 速度）
//    5) 扣血 + 死亡标记（复用冻结的 entity_damage 语义，保持与旧语义逐位一致）
//    6) 死亡记账（deaths_total / 最近死亡 / 掉落计数）
//
//  tick 来源：桥头 tick_index（0 JNI、无宿主动画钩子）。桥不可用时按 tick 0 处理
//  （纯 C 单测/未挂载场景），此时无敌帧仍按"absolute tick"单调生效。
//
//  P23（热路径内联，只优化不改语义）：攻击结算体 / 请求信箱 / 池与侧车内联访问器
//  已搬到 combat.h 的 mcchajian::bridge::hot 段（逐条与旧实现等价），本文件只保留
//  C ABI 入口（try/catch 边界）、低频管理函数与 opt-in 性能基线。热路径跨 TU 调用
//  从 13+ 次降到 1 次（mc_bridge_current，定义在禁改的 bridge.cpp）；Release/Debug
//  的热路径 TU 在 CMakeLists 中单独开 /O2（Debug 其余 TU 仍 /Od）。
// ============================================================================
#include "combat.h"

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#include "mcchajian/bridge/abi.h"
#include "mcchajian/bridge/impl/bridge_impl.h"

#include "entitypool.h"

namespace {

constexpr std::uint32_t kNoSlot = 0xFFFFFFFFu;

/* ext 侧车（效果/乘客，mc_ext_state）初始化：幂等、magic 最后写。
 * 写者纪律：运行期只有 Java 写条目+seq；C++ 只读，故这里只在宿主启动期
 * （mc_entity_pool() → mc_combat_ensure_init() 的同一调用链）把头部/表清零。 */
void ext_ensure_init() {
    mc_ext_state* ext = mcchajian::bridge::hot::ext_state();
    mc_ext_header* h = &ext->header;
    if (h->magic == MC_EXT_MAGIC) {
        return; // 幂等：已初始化（不重置运行期 Java 写入的状态）
    }
    h->abi = MC_EXT_ABI;
    h->effect_capacity = MC_EFFECT_CAPACITY;
    h->effect_stride = MC_EFFECT_SLOT_STRIDE;
    h->effect_seq = 0;
    h->passenger_capacity = MC_PASSENGER_CAPACITY;
    h->passenger_stride = MC_PASSENGER_SLOT_STRIDE;
    h->passenger_seq = 0;
    h->passenger_max = MC_PASSENGER_MAX;
    h->active_effect_count = 0;
    std::memset(h->reserved0, 0, sizeof(h->reserved0));
    std::memset(h->active_effect_bitmap, 0, sizeof(h->active_effect_bitmap));
    for (std::uint32_t i = 0; i < MC_EFFECT_CAPACITY; ++i) {
        ext->effects[i] = mc_effect_slot{};
    }
    for (std::uint32_t i = 0; i < MC_PASSENGER_CAPACITY; ++i) {
        ext->passengers[i] = mc_passenger_slot{};
    }
    h->magic = MC_EXT_MAGIC; // magic 最后写
}

/* ---------------------------------------------------------------- 持续性能基线
 * mc_combat_attack 的单点微基准：固定攻击者/目标、每轮把目标无敌帧清 0（与 Java 侧
 * CombatProbe 基准同口径），跑多轮取最小值（抗 CPU 负载抖动）。结果用 [combat-bench]
 * 行打印，任何未来的改动都能立刻看出回归。
 *
 * opt-in：环境变量 MCCHAJIAN_COMBAT_BENCH=<迭代数>（不设 = 默认输出零变化）。
 * 为什么不是 CLI 开关：命令行解析在 native/src/host/main.cpp（本任务写域**禁止**），
 * 故等价能力以环境变量 + 导出 C API mc_combat_bench() 提供（同一宿主 exe 直接可用）。
 * 基准前快照 / 后还原整块战斗侧车，绝不污染运行期计数器。 */
constexpr std::uint32_t kBenchDefaultIters = 2000000u;
constexpr int kBenchRounds = 9;
constexpr int kBenchWarmup = 200000;

using BenchClock = std::chrono::steady_clock;

double ns_per_op(BenchClock::time_point a, BenchClock::time_point b, std::uint32_t n) {
    const double ns = static_cast<double>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(b - a).count());
    return (n == 0u) ? 0.0 : ns / static_cast<double>(n);
}

double run_attack_bench(std::uint32_t iterations, double* out_fresh, double* out_immune,
                        double* out_damage) {
    mc_combat_state* st = mcchajian::bridge::hot::combat_state();
    /* 快照整块侧车（头 + 64 槽），基准结束原样还原。 */
    mc_combat_state saved;
    std::memcpy(&saved, st, sizeof(saved));

    const int attacker = mc_entity_spawn(0u, 20.0, 64.0, 20.0, 20.0);
    const int target = mc_entity_spawn(1u, 22.0, 64.0, 20.0, 1.0e9);
    double best = 0.0;
    double fresh_best = 0.0;
    double immune_best = 0.0;
    double damage_best = 0.0;
    if (attacker >= 0 && target >= 0) {
        mc_combat_slot* ts = &st->slots[target];
        for (int i = 0; i < kBenchWarmup; ++i) {
            ts->hurt_until_tick = 0u;
            (void)mcchajian::bridge::hot::combat_attack(nullptr, attacker, target, 0.001f);
            (void)mcchajian::bridge::hot::entity_damage(target, 0.001);
        }
        best = 1.0e30;
        fresh_best = 1.0e30;
        immune_best = 1.0e30;
        damage_best = 1.0e30;
        for (int r = 0; r < kBenchRounds; ++r) {
            {
                /* 同目标连续攻击：包含“速度封顶”的跨迭代依赖（与 Java 侧基准同口径）。 */
                const BenchClock::time_point t0 = BenchClock::now();
                for (std::uint32_t i = 0; i < iterations; ++i) {
                    ts->hurt_until_tick = 0u;
                    (void)mcchajian::bridge::hot::combat_attack(nullptr, attacker, target,
                                                                0.001f);
                }
                const double ns = ns_per_op(t0, BenchClock::now(), iterations);
                if (ns < best) {
                    best = ns;
                }
            }
            {
                /* fresh-target：同样清无敌帧，但把目标速度也清零 → 断开跨迭代的速度封顶
                 * 依赖链（等价于每次打“速度已被时间推进/受击间隔打断”的距离目标）。
                 * 这是**单次攻击的真实处理成本**（无跨迭代拖尾）。 */
                const BenchClock::time_point t0 = BenchClock::now();
                for (std::uint32_t i = 0; i < iterations; ++i) {
                    ts->hurt_until_tick = 0u;
                    ts->velocity_x = 0.0;
                    ts->velocity_y = 0.0;
                    ts->velocity_z = 0.0;
                    (void)mcchajian::bridge::hot::combat_attack(nullptr, attacker, target,
                                                                0.001f);
                }
                const double ns = ns_per_op(t0, BenchClock::now(), iterations);
                if (ns < fresh_best) {
                    fresh_best = ns;
                }
            }
            {
                ts->hurt_until_tick = 0xFFFFFFFFFFFFFFFFull; /* 无敌帧内快路 */
                const BenchClock::time_point t0 = BenchClock::now();
                for (std::uint32_t i = 0; i < iterations; ++i) {
                    (void)mcchajian::bridge::hot::combat_attack(nullptr, attacker, target,
                                                                0.001f);
                }
                const double ns = ns_per_op(t0, BenchClock::now(), iterations);
                if (ns < immune_best) {
                    immune_best = ns;
                }
            }
            {
                const BenchClock::time_point t0 = BenchClock::now();
                for (std::uint32_t i = 0; i < iterations; ++i) {
                    (void)mcchajian::bridge::hot::entity_damage(target, 0.001);
                }
                const double ns = ns_per_op(t0, BenchClock::now(), iterations);
                if (ns < damage_best) {
                    damage_best = ns;
                }
            }
        }
        mc_entity_despawn(attacker);
        mc_entity_despawn(target);
    }
    std::memcpy(st, &saved, sizeof(saved)); /* 还原侧车：计数器/最近死亡等零污染 */
    if (out_fresh != nullptr) {
        *out_fresh = fresh_best;
    }
    if (out_immune != nullptr) {
        *out_immune = immune_best;
    }
    if (out_damage != nullptr) {
        *out_damage = damage_best;
    }
    return best;
}

void maybe_run_bench_from_env() {
    static bool finished = false;
    if (finished) {
        return;
    }
    finished = true;
    const char* raw = std::getenv("MCCHAJIAN_COMBAT_BENCH");
    if (raw == nullptr || raw[0] == '\0') {
        return;
    }
    const long parsed = std::strtol(raw, nullptr, 10);
    std::uint32_t iters = kBenchDefaultIters;
    if (parsed > 0 && parsed <= 100000000L) {
        iters = static_cast<std::uint32_t>(parsed);
    }
    (void)mc_combat_bench(iters);
}

} // namespace

extern "C" {

void mc_combat_ensure_init(void) {
    maybe_run_bench_from_env(); /* opt-in：MCCHAJIAN_COMBAT_BENCH=<iters>（默认无输出） */
    ext_ensure_init();          /* fix-potion-equip：效果/乘客 ext 侧车头（幂等） */
    mc_combat_state* st = mcchajian::bridge::hot::combat_state();
    mc_combat_header* h = &st->header;
    if (h->magic == MC_COMBAT_MAGIC) {
        return; // 幂等：已初始化（不重置运行期计数）
    }
    h->abi = MC_COMBAT_ABI;
    h->slot_capacity = MC_COMBAT_CAPACITY;
    h->slot_stride = MC_COMBAT_SLOT_STRIDE;
    h->deaths_total = 0;
    h->last_death_tick = 0;
    h->attack_count = 0;
    h->hurt_ticks_default = MC_COMBAT_HURT_TICKS;
    h->last_death_victim = kNoSlot;
    h->last_death_killer = kNoSlot;
    h->last_death_drops = 0;
    h->last_result = 0;
    h->request_seq = 0;
    h->request_attacker = -1;
    h->request_ack = 0;
    h->reserved0 = 0;
    std::memset(h->reserved1, 0, sizeof(h->reserved1));
    for (std::uint32_t i = 0; i < MC_COMBAT_CAPACITY; ++i) {
        st->slots[i] = mc_combat_slot{};
    }
    // magic 最后写（普通写；单线程初始化期，Java 侧使用前只会读到 0 或完整头）。
    h->magic = MC_COMBAT_MAGIC;
}

int mc_combat_attack(struct mc_bridge* b, int attacker_slot, int target_slot, float damage) {
    try {
        return mcchajian::bridge::hot::combat_attack(b, attacker_slot, target_slot, damage);
    } catch (...) {
        return MC_COMBAT_INVALID; // C ABI 边界：绝不外泄异常
    }
}

double mc_combat_bench(uint32_t iterations) {
    if (iterations == 0u || iterations > 100000000u) {
        iterations = kBenchDefaultIters;
    }
    double fresh = 0.0;
    double immune = 0.0;
    double damage = 0.0;
    const double ns = run_attack_bench(iterations, &fresh, &immune, &damage);
    std::printf("[combat-bench] mc_combat_attack ops=%u rounds=%d ns_per_op=%.2f "
                "fresh_target_ns_per_op=%.2f immunity_fastpath_ns_per_op=%.2f "
                "entity_damage_ns_per_op=%.2f\n",
                static_cast<unsigned>(iterations), kBenchRounds, ns, fresh, immune, damage);
    std::fflush(stdout);
    return ns;
}

int mc_combat_claim_request(int target_slot, double amount, int* out_attacker) {
    return mcchajian::bridge::hot::claim_request(target_slot, amount, out_attacker);
}

int mc_combat_hurt_time(int slot) {
    if (static_cast<std::uint32_t>(slot) >= MC_COMBAT_CAPACITY) {
        return 0;
    }
    const mc_combat_state* st = mcchajian::bridge::hot::combat_state();
    const std::uint64_t until = st->slots[slot].hurt_until_tick;
    const std::uint64_t now = mcchajian::bridge::hot::host_tick(nullptr);
    if (until <= now) {
        return 0;
    }
    const std::uint64_t remain = until - now;
    return (remain > 0x7FFFFFFFull) ? 0x7FFFFFFF : static_cast<int>(remain);
}

void mc_combat_reset_slot(int slot) {
    if (static_cast<std::uint32_t>(slot) >= MC_COMBAT_CAPACITY) {
        return;
    }
    mcchajian::bridge::hot::combat_state()->slots[slot] = mc_combat_slot{};
}

// ---------------------------------------------------------------------------
//  事件生产者修复（2026-12-11）：EntityDamageEvent 取消后的**血量回滚**。
//
//  真实客户端攻击实体时，网络层在 tick 线程先调用 mc_combat_attack（完整战斗语义：
//  扣血 / 无敌帧 / 击退 / 死亡记账），再推 EV_ENTITY_DAMAGE 给 Java 派发
//  Bukkit EntityDamageEvent。若插件 setCancelled(true)，Java 经 JNI 调本入口把该玩家
//  池槽恢复到"事件前"状态：
//    · 血量 = health（事件记录携带的 pre-hit 血量；千分位 → double，精确到 0.001）；
//    · 死亡位按 health 重算（致死一击被取消 → 复活该槽，不再 dead）；
//    · 无敌帧 hurt_until_tick 归零（取消的伤害不应留下无敌冷却）；
//    · attack_count / deaths_total（仅 was_killed）回退 1，保持侧车计数与真实结算一致。
//  **明确不回滚**：击退速度（velocity_*）与 last_hurt_by_id —— 见 combat.h 简化声明；
//  这不是 vanilla 的"伤害前取消"路径，而是本运行时"先结算后派发"的既定语义。
//
//  返回值：1 = 已回滚；0 = 非法槽/空槽/非法血量（绝不写假值）。
// ---------------------------------------------------------------------------
int mc_combat_restore_health(int slot, double health, int was_killed) {
    try {
        using mcchajian::bridge::hot::EntitySlot;
        using mcchajian::bridge::hot::entity_slot;
        if (static_cast<std::uint32_t>(slot) >= MC_COMBAT_CAPACITY) {
            return 0;
        }
        if (!(health >= 0.0) || !(health < 1.0e9)) {
            return 0;  // NaN/inf/负数：非法回滚目标
        }
        EntitySlot* const es = entity_slot(slot);
        if (es == nullptr) {
            return 0;  // 空槽（玩家已离线）：不复活
        }
        mc_combat_state* const st = mcchajian::bridge::hot::combat_state();
        mc_combat_header* const h = &st->header;
        mc_combat_slot* const ts = &st->slots[slot];
        es->health = health;
        es->dead = (health > 0.0) ? 0U : 1U;
        ts->hurt_until_tick = 0;
        ts->last_damage = 0.0;
        ts->last_hurt_by_id = 0;
        if (h->attack_count > 0) {
            --h->attack_count;
        }
        if (was_killed != 0) {
            ts->drop_count = 0;
            if (h->deaths_total > 0) {
                --h->deaths_total;
            }
            if (h->last_death_victim == static_cast<std::uint32_t>(slot)) {
                h->last_death_victim = kNoSlot;
                h->last_death_killer = kNoSlot;
                h->last_death_drops = 0;
                h->last_death_tick = 0;
            }
        }
        return 1;
    } catch (...) {
        return 0;  // C ABI 边界：绝不外泄异常
    }
}

} // extern "C"
