// ============================================================================
//  实体池 JNI 导出（P9-1 / A-4）
//  契约：docs/contracts/entity-pool-v1.md §2.2
//
//  实体池写接口各 1 次 JNI（低频可接受）：spawn / damage / setHealth / despawn。
//  读 health/dead 不走这里——Java 用 Unsafe 直读池（0 JNI）。
//  任何情况下都不得让 C++ 异常越过 JNI 边界。
// ============================================================================
#include <cstdint>

#include <jni.h>

#include "mcchajian/bridge/natives.h"
#include "combat.h"
#include "entitypool.h"

// java: NativeBridge.entitySpawn(int type, double x, double y, double z, double health) -> int
// 返回 slot；-1 = 池满
extern "C" jint mc_jni_entitySpawn(JNIEnv* /*env*/, jclass /*cls*/,
                                   jint type, jdouble x, jdouble y, jdouble z,
                                   jdouble health) {
    try {
        return static_cast<jint>(
            mc_entity_spawn(static_cast<std::uint32_t>(type),
                            static_cast<double>(x), static_cast<double>(y),
                            static_cast<double>(z), static_cast<double>(health)));
    } catch (...) {
        return -1;
    }
}

// java: NativeBridge.entityDamage(int slot, double amount) -> int
// 1 = 本次伤害致死, 0 = 存活/未结算, -1 = 无效 slot
//
// P22（combat-sidecar-v1）：本 JNI 落点同时是**攻击请求信箱**的消费入口。
// Java 的 attack 路径先写 sidecar.request_attacker/request_seq（0 JNI），再调用
// 本方法；命中请求 → 走 mc_combat_attack 完整战斗语义（无敌帧/击退/掉落记录），
// 未命中 → 保持原有 mc_entity_damage 语义（p6c 冻结流程逐字不变）。
// 攻击模式返回码为 MC_COMBAT_*（0=命中存活,1=致死,2=无敌帧,3=免伤,4=已死,5=参数非法，
// 均 >= 0；-1 = 无效 slot）。
//
// P23（热路径内联）：claim / attack / damage 全部走 combat.h 的 hot 内联实现，
// 本落点与旧版逐条等价，但每次攻击不再有 claim→attack→pool 的 6+ 次跨 TU 调用。
extern "C" jint mc_jni_entityDamage(JNIEnv* /*env*/, jclass /*cls*/,
                                    jint slot, jdouble amount) {
    try {
        const int slot_i = static_cast<int>(slot);
        const double amt = static_cast<double>(amount);
        int attacker = -1;
        if (mcchajian::bridge::hot::claim_request(slot_i, amt, &attacker) == 1) {
            return static_cast<jint>(mcchajian::bridge::hot::combat_attack(
                nullptr, attacker, slot_i, static_cast<float>(amt)));
        }
        return static_cast<jint>(mcchajian::bridge::hot::entity_damage(slot_i, amt));
    } catch (...) {
        return -1;
    }
}

// java: NativeBridge.entitySetHealth(int slot, double health) -> void
extern "C" void mc_jni_entitySetHealth(JNIEnv* /*env*/, jclass /*cls*/,
                                       jint slot, jdouble health) {
    try {
        mc_entity_set_health(static_cast<int>(slot),
                             static_cast<double>(health));
    } catch (...) {
        // 吞掉：JNI 边界内异常不得外泄
    }
}

// java: NativeBridge.entityDespawn(int slot) -> void
// 释放槽（整槽清零、id=0），后续 spawn 可复用；无效 slot 静默忽略。
extern "C" void mc_jni_entityDespawn(JNIEnv* /*env*/, jclass /*cls*/, jint slot) {
    try {
        mc_entity_despawn(static_cast<int>(slot));
    } catch (...) {
        // 吞掉：JNI 边界内异常不得外泄
    }
}
