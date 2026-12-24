// 第 138 轮（round 100）：独立 JVM 的 item tag 验证用 JNI 导出。
//
// 宿主（mcchajian_host.exe）通过 RegisterNatives 把 NativeBridge.itemTagContains 绑到
// jvm_host.cpp 的实现；这里为独立 JVM 测试（ItemTagsSelfTest，System.load(bridge)）导出
// 同名 JNI 符号，使真实影子类 → ShadowItemTags.isStack → RealShadowRuntime.shadowItemStackInTag
// → NativeBridge.itemTagContains → C++ item_tags_data 的整条链路可在无宿主进程时实测。
#include <jni.h>

#include "item_tags.h"

extern "C" JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_NativeBridge_itemTagContains(JNIEnv* env, jclass, jstring item_id,
                                                   jstring tag_id) {
    if (env == nullptr || item_id == nullptr || tag_id == nullptr) {
        return 0;
    }
    const char* item = env->GetStringUTFChars(item_id, nullptr);
    if (item == nullptr) {
        return 0;
    }
    const char* tag = env->GetStringUTFChars(tag_id, nullptr);
    if (tag == nullptr) {
        env->ReleaseStringUTFChars(item_id, item);
        return 0;
    }
    const jint hit = mc_item_tag_contains(tag, item) != 0 ? 1 : 0;
    env->ReleaseStringUTFChars(tag_id, tag);
    env->ReleaseStringUTFChars(item_id, item);
    return hit;
}
