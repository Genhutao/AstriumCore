// 第 137 轮（round 99）：独立 JVM 的 block tag 验证用 JNI 导出。
//
// 宿主（mcchajian_host.exe）通过 RegisterNatives 把 NativeBridge.blockTagContains /
// blockStateString 绑到 jvm_host.cpp 的实现；这里为独立 JVM 测试（BlockTagsSelfTest，
// System.load(mcchajian_bridge.dll)）导出同名 JNI 符号，让真实影子类 →
// ShadowBlockTags.is → RealShadowRuntime.shadowBlockStateInTag → NativeBridge →
// C++ block_tags_data 的整条链路可在无宿主进程时实测。
//
// 仅导出这两个只读查询；其余 NativeBridge 方法不变（仍由宿主 RegisterNatives 绑定）。
#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <vector>

#include "block_tags.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"

extern "C" JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_NativeBridge_blockTagContains(JNIEnv* env, jclass, jint state_id,
                                                    jstring tag_id) {
    if (env == nullptr || tag_id == nullptr || state_id < 0) {
        return 0;
    }
    const uint32_t sid = static_cast<uint32_t>(state_id);
    if (sid >= mc_reg_state_count()) {
        return 0; // 运行时模组方块 state 不在 vanilla 生成表/标签表内
    }
    const uint32_t block = mc_reg_block_of_state(sid);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    if (name == nullptr) {
        return 0;
    }
    const char* tag = env->GetStringUTFChars(tag_id, nullptr);
    if (tag == nullptr) {
        return 0;
    }
    // mc_reg_block_name 返回短名（"oak_log"）；表内存完整 id（"minecraft:oak_log"）。
    const jint hit = mc_block_tag_contains_name(tag, name) != 0 ? 1 : 0;
    env->ReleaseStringUTFChars(tag_id, tag);
    return hit;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mcchajian_rt_NativeBridge_blockStateString(JNIEnv* env, jclass, jint state) {
    if (env == nullptr || state < 0) {
        return nullptr;
    }
    char text[256];
    const int size = mc_reg_state_string(static_cast<uint32_t>(state), text, sizeof(text));
    if (size < 0) {
        return nullptr;
    }
    if (static_cast<std::size_t>(size) < sizeof(text)) {
        return env->NewStringUTF(text);
    }
    std::vector<char> full(static_cast<std::size_t>(size) + 1);
    if (mc_reg_state_string(static_cast<uint32_t>(state), full.data(), full.size()) != size) {
        return nullptr;
    }
    return env->NewStringUTF(full.data());
}
