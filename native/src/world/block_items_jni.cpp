// 第 139 轮（round 101）：独立 JVM 的 block→item 验证用 JNI 导出。
//
// 宿主（mcchajian_host.exe）通过 RegisterNatives 把 NativeBridge.blockItemId 绑到
// jvm_host.cpp 的实现；这里为独立 JVM 测试（BlockItemsSelfTest，System.load(bridge)）
// 导出同名 JNI 符号，使真实影子类 Block.method_8389 → RealShadowRuntime.blockAsItem →
// NativeBridge.blockItemId → C++ block_items_data 的链路可在无宿主进程时实测。
#include <jni.h>

#include "block_items.h"
#include "mcchajian/registry/api.h"

extern "C" JNIEXPORT jstring JNICALL
Java_com_mcchajian_rt_NativeBridge_blockItemId(JNIEnv* env, jclass, jint block_index) {
    if (env == nullptr || block_index < 0) {
        return nullptr;
    }
    const uint32_t idx = static_cast<uint32_t>(block_index);
    if (idx >= mc_reg_block_count()) {
        return nullptr; // 运行时模组方块（不在 vanilla 生成表）→ 不伪造
    }
    const char* short_name = mc_reg_block_name(idx);
    if (short_name == nullptr) {
        return nullptr;
    }
    const char* item = mc_block_item_id(short_name);
    if (item == nullptr) {
        return nullptr;
    }
    return env->NewStringUTF(item);
}
