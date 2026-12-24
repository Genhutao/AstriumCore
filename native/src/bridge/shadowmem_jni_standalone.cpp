// 第 137 轮（round 99）：独立 JVM 自测用 ShadowMemory native 导出。
//
// 宿主（mcchajian_host.exe）通过 RegisterNatives 绑定 gen_nms.shadow.ShadowMemory 的
// 7 个 native 方法（jvm_host.cpp）；独立 JVM（BlockTagsSelfTest 等）没有宿主，这里在
// bridge DLL 导出同名 JNI 符号，让 ShadowMemory 的 pool 在 System.load(bridge) 后可用
// （JNI 按符号名解析 → probeNativeBinding 的 nJniCalls() 成功 → nativeBound=true）。
//
// 仅做薄包装：直接调用 bridge 自身 shadowmem.cpp 的 pool 函数；不改变宿主的
// RegisterNatives 路径与语义。
#include <jni.h>

#include <cstddef>
#include <cstdint>

#include "shadowmem.h"

extern "C" {

JNIEXPORT jlong JNICALL Java_gen_nms_shadow_ShadowMemory_nAlloc(JNIEnv*, jclass, jint bytes) {
    if (bytes <= 0) {
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<std::uintptr_t>(
        mc_shadow_obj_alloc(static_cast<std::size_t>(bytes))));
}

JNIEXPORT void JNICALL Java_gen_nms_shadow_ShadowMemory_nFree(JNIEnv*, jclass, jlong ptr) {
    if (ptr != 0) {
        mc_shadow_obj_free(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr)));
    }
}

JNIEXPORT jlong JNICALL Java_gen_nms_shadow_ShadowMemory_nPoolUsed(JNIEnv*, jclass) {
    return static_cast<jlong>(mc_shadow_pool_used());
}

JNIEXPORT jlong JNICALL Java_gen_nms_shadow_ShadowMemory_nPoolPeak(JNIEnv*, jclass) {
    return static_cast<jlong>(mc_shadow_pool_peak());
}

JNIEXPORT jlong JNICALL Java_gen_nms_shadow_ShadowMemory_nPoolAllocs(JNIEnv*, jclass) {
    return static_cast<jlong>(mc_shadow_pool_allocs());
}

JNIEXPORT jlong JNICALL Java_gen_nms_shadow_ShadowMemory_nPoolFrees(JNIEnv*, jclass) {
    return static_cast<jlong>(mc_shadow_pool_frees());
}

JNIEXPORT jlong JNICALL Java_gen_nms_shadow_ShadowMemory_nJniCalls(JNIEnv*, jclass) {
    return static_cast<jlong>(mc_shadow_jni_calls());
}

} // extern "C"
