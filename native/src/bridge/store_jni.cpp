// ============================================================================
//  storeSet JNI 导出（P8b-4a）
//  契约：docs/contracts/store-set-jni-v1.md（冻结）
//
//  同步提交先 drain Java 通知环，再读取覆盖层顺序并应用当前写入。
//  返回当前写入的真实结果。成功时同步刷新 v2 段指针并发 EV_BLOCK2。
//  任何情况下都不得让 C++ 异常越过 JNI 边界。
// ============================================================================
#include <cstdint>

#include <jni.h>

#include "mcchajian/bridge/natives.h"
#include "blockentity.h"
#include "store.h"
#include "storeview.h"

extern "C" jint mc_jni_storeSet(JNIEnv* /*env*/, jclass /*cls*/,
                                jint x, jint y, jint z, jint state) {
    try {
        mc_chunk_store* s = mc_store_current();
        if (s == nullptr) {
            return 0; // 尚未 attach / 未装载
        }
        return mc::store_detail::write_now(s, x, y, z, static_cast<std::uint32_t>(state));
    } catch (...) {
        return 0;
    }
}

extern "C" jint mc_jni_storeRollback(JNIEnv*, jclass, jint x, jint y, jint z,
                                      jint expected, jint prior) {
    try {
        auto* store = mc_store_current();
        if (!store || expected < 0 || expected > 0xFFFF || prior < 0 || prior > 0xFFFF) {
            return 0;
        }
        const auto from = static_cast<std::uint32_t>(expected);
        const auto to = static_cast<std::uint32_t>(prior);
        using mc::containers::Kind;
        if (mc::containers::kind_of_state(from) != Kind::none ||
            mc::containers::kind_of_state(to) != Kind::none) return 0;
        return mc::store_detail::compare_exchange(store, x, y, z, from, to);
    } catch (...) {
        return 0;
    }
}

// A-7：取消回滚的静默写（JNI 下行；写段+刷单槽、不发事件）
extern "C" jint mc_jni_storeApplySilent(JNIEnv*, jclass, jint x, jint y, jint z, jint state) {
    try {
        mc_chunk_store* s = mc_store_current();
        if (s == nullptr) {
            return 0;
        }
        return mc_store_apply_silent(s, static_cast<int>(x), static_cast<int>(y),
                                     static_cast<int>(z), static_cast<std::uint32_t>(state));
    } catch (...) {
        return 0;
    }
}
