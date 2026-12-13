// ============================================================================
//  JNI 导出（契约见 native/include/mcchajian/bridge/natives.h）
//  全部基于 mc_bridge_current()；为 null 时返回 0 / -1。
//  任何情况下都不得让 C++ 异常越过 JNI 边界。
// ============================================================================
#include "mcchajian/bridge/natives.h"

#include "mcchajian/bridge/abi.h"
#include "mcchajian/bridge/impl/bridge_impl.h"
#include "store.h"

extern "C" jint mc_jni_abiVersion(JNIEnv* /*env*/, jclass /*cls*/) {
    return static_cast<jint>(MC_BRIDGE_ABI_VERSION);
}

extern "C" jlong mc_jni_readTicks(JNIEnv* /*env*/, jclass /*cls*/) {
    try {
        mc_bridge* b = mc_bridge_current();
        if (b == nullptr || b->header == nullptr) {
            return 0;
        }
        return static_cast<jlong>(
            mcchajian::bridge::detail::load_relaxed(b->header->tick_index));
    } catch (...) {
        return 0;
    }
}

extern "C" jlong mc_jni_submit(JNIEnv* /*env*/, jclass /*cls*/,
                               jlong op, jlong a, jlong b) {
    try {
        mc_bridge* br = mc_bridge_current();
        if (br == nullptr) {
            return -1;
        }
        const std::int64_t seq = mcchajian::bridge::detail::submit_command(
            br,
            static_cast<std::uint64_t>(op),
            static_cast<std::uint64_t>(a),
            static_cast<std::uint64_t>(b));
        return static_cast<jlong>(seq);
    } catch (...) {
        return -1;
    }
}

// P16（R27）：Java 在 plugin.onTick 之后、drainEvents 之前显式 drain 直写通知环，
// 使 tick N 内的直写事件在 tick N 内可见（消除延迟一整 tick），并让末 tick 的直写
// 事件也被消费（从此不再依赖"下一 tick 顶部"的兜底 drain）。任何异常不得越过 JNI。
extern "C" void mc_jni_storeDrainWrites(JNIEnv* /*env*/, jclass /*cls*/) {
    try {
        mc_chunk_store* s = mc_store_current();
        if (s != nullptr) {
            (void) mc_store_cmd_ring_drain(s);
        }
    } catch (...) {
        // 绝不外泄：drain 失败最多晚一个 tick 由宿主顶部兜底
    }
}
