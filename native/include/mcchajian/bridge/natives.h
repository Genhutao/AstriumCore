// ============================================================================
//  JNI 原生方法导出表 —— 冻结契约（P0）
//  由 native/src/bridge 实现，由 native/src/host 通过 RegisterNatives 绑定。
//  约定：C++ 函数名与 Java 方法一一对应，签名见下方注释。
// ============================================================================
#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

// com.mcchajian.rt.NativeBridge: public static native int abiVersion();
jint  mc_jni_abiVersion(JNIEnv* env, jclass cls);

// com.mcchajian.rt.NativeBridge: public static native long readTicks();
jlong mc_jni_readTicks(JNIEnv* env, jclass cls);

// com.mcchajian.rt.NativeBridge: public static native long submit(long op, long a, long b);
jlong mc_jni_submit(JNIEnv* env, jclass cls, jlong op, jlong a, jlong b);

// com.mcchajian.rt.NativeBridge: public static native int storeSet(int x,int y,int z,int state);
jint  mc_jni_storeSet(JNIEnv* env, jclass cls, jint x, jint y, jint z, jint state);

// A-7：取消回滚静默写（写段+刷单槽、不发事件）
jint  mc_jni_storeApplySilent(JNIEnv* env, jclass cls, jint x, jint y, jint z, jint state);
jint  mc_jni_storeRollback(JNIEnv* env, jclass cls, jint x, jint y, jint z, jint expected, jint prior);

// 第9轮（A-4）：实体池（契约 entity-pool-v1）
jint  mc_jni_entitySpawn(JNIEnv* env, jclass cls, jint type, jdouble x, jdouble y, jdouble z, jdouble health);
jint  mc_jni_entityDamage(JNIEnv* env, jclass cls, jint slot, jdouble amount);
void  mc_jni_entitySetHealth(JNIEnv* env, jclass cls, jint slot, jdouble health);

// 第10轮（R1）：释放池槽（despawn；槽可复用）
void  mc_jni_entityDespawn(JNIEnv* env, jclass cls, jint slot);

// P16（R27）：drain Java 直写通知环（plugin.onTick 之后、drainEvents 之前调用）
// com.mcchajian.rt.NativeBridge: public static native void drainWrites();
void  mc_jni_storeDrainWrites(JNIEnv* env, jclass cls);

#ifdef __cplusplus
}
#endif