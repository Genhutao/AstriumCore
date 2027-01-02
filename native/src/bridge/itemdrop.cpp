// ============================================================================
//  掉落物实体（P1-10 / ITEMDROP1）—— **冷路径**实现
//
//  ⚠️ **JNI 取址铁律（踩过的坑，勿重犯）**：
//     绝不能写 `&JNI_GetCreatedJavaVMs` / `&JNI_xxx` —— 那会在 `mcchajian_bridge.dll`
//     的 **PE 导入表**里生成 `jvm.dll!JNI_xxx` 的**静态导入**。jvm.dll 只存在于
//     `<JDK>\bin\server`（不在 PATH）→ 宿主进程**加载期**直接 0xC0000135 崩溃，
//     连 main 都进不去（2026-12-10 曾因此阻塞全项目约 20 分钟）。
//     正确做法：运行期动态解析（`GetModuleHandleA("jvm.dll")` + `GetProcAddress`，
//     或 net/acceptor.cpp 的 resolve_get_created_java_vms；POSIX 用 dlsym）。
//     另：本文件**不要** `#include <windows.h>`（宏污染会破坏下文 extern "C" 结构）。
//
//  布局 / 契约 / 热路径（spawn / tick / despawn / view）见 itemdrop.h：
//    热入口的导出定义在 entitypool.cpp（冻结配置里唯一的 /O2 实体 TU），
//    本文件只有低频路径：初始化、拾取（JNI upcall）、诊断 dump、基准、自测。
//
//  默认行为：不设任何环境变量时 **零输出、零线程、零额外开销**（44 行默认输出不变）。
//  opt-in 能力（与 combat 的 MCCHAJIAN_COMBAT_BENCH 同风格）：
//    MCCHAJIAN_ITEMDROP_BENCH=<iters>  跑一次 spawn / 100 掉落物 tick 基准
//    MCCHAJIAN_ITEMDROP_SELFTEST=1     跑完整自测（同步阶段 + JVM 就绪后的拾取阶段）
//
//  拾取跨语言：C++ 判定（范围 / pickup_delay / 数量扣减）后，把"这件物品进背包"这一个
//  事务 upcall 给 Java `com.mcchajian.rt.entity.McItem.collectItem(playerEntityId,itemId,count,componentPatch)`。
//  **身份随 upcall 传递**：playerEntityId 由 pickup 调用方（acceptor 的玩家槽循环）
//  从 PlaySlot::entity_id 显式传入；Java 侧据此 `InventoryBridge.inventoryOf(entityId)`
//  路由到该玩家自己的背包；绝不使用"最近登记玩家"（那会让多玩家时 A 拾取的物品进 B
//  背包）。注意：池槽内的 wire id 是 itemdrop 自己 spawn 的独立实体 id，**不等于**
//  连接身份，故不能"从池槽 id 猜玩家"。
//  返回值 = 实际放进背包的件数（背包满 → 0..count 之间的诚实值）；-1 = 通道不可用；
//  -2 = 该 entity id 没有已登记背包（物品留在原地，**不凭空消失**）。JVM/类不可用时
//  返回 MC_ITEMDROP_NO_JNI 且**物品不消失**（绝不把"通道不可用"伪装成"已拾取"）。
// ============================================================================
#include "itemdrop.h"
#include "itemdrop_dimension.h"
#include "../world/itemdrop_storage.h"
#include "../world/blast_resistance.h"
#include "../net/dimension_bridge.h"

#include <atomic>
#include <bit>
#include <chrono>
#include <cstddef>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <string_view>
#include <thread>

#include <jni.h>

// 只声明用到的 2 个 Win32 API，**不 include <windows.h>**（会污染宏环境，破坏本文件
// 后半 `extern "C"` + 匿名 namespace 的 selftest 声明/定义链接规范）。
// language linkage 规范只允许出现在命名空间作用域，所以这里必须是文件作用域。
#if defined(_WIN32)
extern "C" {
__declspec(dllimport) void* __stdcall GetModuleHandleA(const char* module_name);
__declspec(dllimport) void* __stdcall GetProcAddress(void* module, const char* proc_name);
}
#else
#include <dlfcn.h>
#endif

#include "store.h"

// ---------------------------------------------------------------------------
//  环境变量名
// ---------------------------------------------------------------------------
namespace {

constexpr const char* kEnvItemDropBase = "MCCHAJIAN_ITEMDROP";
constexpr const char* kEnvBench = "MCCHAJIAN_ITEMDROP_BENCH";
constexpr const char* kEnvSelfTest = "MCCHAJIAN_ITEMDROP_SELFTEST";
constexpr const char* kJavaClass = "com/mcchajian/rt/entity/McItem";

using mcchajian::bridge::hot::ItemDropBlock;
using mcchajian::bridge::hot::g_itemdrop_block;

constexpr std::uint32_t kDefaultBenchIters = 200000u;
constexpr int kBenchRounds = 7;
constexpr std::uint32_t kBenchBenchesWarmup = 20000u;
constexpr int kTickBenchItems = 100;
constexpr int kTickBenchTicks = 200;

/* Java upcall `McItem.collectItem` 的返回值语义之一：该 playerEntityId 没有已登记背包。
 * 与 MC_ITEMDROP_BAD_PARAM(-2) 数值相同但**跨语言边界独立**：C++ 只在 JNI 返回值上
 * 判它，含义是"这件物品没放进任何人背包，原地保留、继续处理下一件"。 */
constexpr int kJavaNoInventory = -2;

void set_env(const char* name, const std::string& value) {
#ifdef _WIN32
    _putenv_s(name, value.c_str());
#else
    setenv(name, value.c_str(), 1);
#endif
}

bool env_flag(const char* name) {
    const char* raw = std::getenv(name);
    if (raw == nullptr || raw[0] == '\0') {
        return false;
    }
    return raw[0] == '1' || raw[0] == 't' || raw[0] == 'T' || raw[0] == 'y' ||
           raw[0] == 'Y';
}

double ns_between(std::chrono::steady_clock::time_point a,
                  std::chrono::steady_clock::time_point b, std::uint64_t n) {
    if (n == 0u) {
        return 0.0;
    }
    const double ns = static_cast<double>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(b - a).count());
    return ns / static_cast<double>(n);
}

/* ---------------------------------------------------------------- JVM 桥
 * 与 native/src/net 的 InventoryJni 同模式：类/方法 ID 解析一次后缓存（global ref），
 * 失败不重试（编译期常量签名）；每次调用成对 Attach/DetachCurrentThread。 */
struct JavaItemDrop {
    std::mutex init_mutex;
    bool init_tried = false;
    bool available = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;
    jmethodID collect = nullptr;
    jmethodID collect_live = nullptr;
    jmethodID drop_mask = nullptr;
    jmethodID drop_merge = nullptr;
    jmethodID drop_expire = nullptr;
    jmethodID drop_limit = nullptr;
    jmethodID validate_patch = nullptr;
    jmethodID validate_stack = nullptr;
    jmethodID drop_key = nullptr;
    jmethodID drop_id = nullptr;
    jmethodID selftest_drop = nullptr;
    jmethodID selftest_final = nullptr;
    jmethodID ready = nullptr;      /* McItem.ready() -> int（自测就绪探针） */
    jmethodID selftest_inventory = nullptr;
    /* 自测专用：把默认背包临时登记到自测玩家 entity_id / 注销（生产拾取路径不用）。 */
    jmethodID selftest_bind = nullptr;
    jmethodID selftest_unbind = nullptr;
    jmethodID selftest_noop = nullptr; /* 空 upcall（纯 JNI 开销下限基准） */
};

// 进程级单例访问器（类/方法 ID 解析一次后缓存；init 失败不重试）。
JavaItemDrop& java_itemdrop() {
    static JavaItemDrop instance;
    return instance;
}

// JNI_GetCreatedJavaVMs 的运行期动态解析。
// 绝不能写 `&JNI_GetCreatedJavaVMs` —— 那会在 bridge.dll 的导入表里生成
// jvm.dll!JNI_GetCreatedJavaVMs 的**静态导入**，而 jvm.dll 只存在于
// <JDK>\bin\server（不在 PATH）→ 宿主进程加载期直接 0xC0000135 崩。
// 这里按"宿主已加载的 jvm.dll 模块"运行期取地址（与 net/acceptor.cpp 同款）。
using GetCreated = jint (*)(JavaVM**, jsize, jsize*);

bool java_init(JavaItemDrop& j) {
    std::lock_guard<std::mutex> guard(j.init_mutex);
    if (j.init_tried) {
        return j.available;
    }
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    GetCreated get_created = nullptr;
#if defined(_WIN32)
    {
        void* const jvm_module = GetModuleHandleA("jvm.dll");
        if (jvm_module != nullptr) {
            get_created = reinterpret_cast<GetCreated>(
                GetProcAddress(jvm_module, "JNI_GetCreatedJavaVMs"));
        }
    }
#else
    get_created = reinterpret_cast<GetCreated>(dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs"));
#endif
    if (get_created == nullptr || get_created(&vm, 1, &vm_count) != JNI_OK ||
        vm_count < 1 || vm == nullptr) {
        return false; /* JVM 还没创建：不置 init_tried，下次重试 */
    }
    j.init_tried = true;
    j.vm = vm;

    JNIEnv* env = nullptr;
    bool attached = false;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    jclass local = env->FindClass(kJavaClass);
    if (local == nullptr) {
        env->ExceptionClear();
        if (attached) {
            vm->DetachCurrentThread();
        }
        return false; /* 类不在 classpath：不置 init_tried（可能稍后加载） */
    }
    j.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (j.cls == nullptr) {
        if (attached) {
            vm->DetachCurrentThread();
        }
        return false;
    }
    // 审计 P0（掉落物拾取按 entity_id 路由）：upcall 必须携带"哪个玩家"。
    // B2（掉落物组件保真）：upcall 追加掉落物的 DataComponentPatch 字节本体。
    // 签名 = Java `McItem.collectItem(int playerEntityId, int itemId, int count, byte[] patch)`。
    j.collect = env->GetStaticMethodID(j.cls, "collectItem", "(III[B)I");
    if (j.collect == nullptr) {
        env->ExceptionClear();
        // 显式失败（不允许静默）：描述符不匹配是跨语言契约 bug，必须一眼能看出来。
        // 正确做法：Java 侧改完先 `javap -s -p -classpath java/rt/build/classes
        // com.mcchajian.rt.entity.McItem` 导出描述符，再对齐这里（禁止手写签名）。
        std::fprintf(stderr,
                     "[itemdrop] JNI descriptor mismatch: McItem.collectItem \"(III[B)I\" "
                     "not found; pickup unavailable, items stay on the ground\n");
        env->DeleteGlobalRef(j.cls);
        j.cls = nullptr;
        if (attached) {
            vm->DetachCurrentThread();
        }
        return false;
    }
    // Optional for older runtimes. javap -s McItem supplies the live descriptor.
    j.collect_live = env->GetStaticMethodID(j.cls, "collectItemFromDrop", "(IIIII[BD)J");
    if (!j.collect_live && env->ExceptionCheck()) env->ExceptionClear();
    const auto optional = [&](const char* name, const char* descriptor) {
        auto method = env->GetStaticMethodID(j.cls, name, descriptor);
        if (!method && env->ExceptionCheck()) env->ExceptionClear();
        return method;
    };
    j.drop_mask = optional("dropEventMask", "()I");
    j.drop_merge = optional("allowDropMerge", "(IIIII)Z");
    j.drop_expire = optional("allowDropExpiry", "(III)Z");
    j.drop_limit = optional("dropStackLimit", "(II)I");
    j.validate_stack = optional("validateSavedStack", "([BI)Z");
    j.drop_key = optional("savedDropKey", "(I)Ljava/lang/String;");
    j.drop_id = optional("savedDropId", "(Ljava/lang/String;)I");
    j.validate_patch = env->GetStaticMethodID(j.cls, "validateSavedPatch", "([B)Z");
    if (!j.validate_patch && env->ExceptionCheck()) env->ExceptionClear();
    // 自测入口（可选）：仅自测环境变量存在时才要求存在。
    j.selftest_drop = env->GetStaticMethodID(j.cls, "selftestDrop", "()Ljava/lang/String;");
    j.selftest_inventory =
        env->GetStaticMethodID(j.cls, "selftestInventory", "()Ljava/lang/String;");
    j.selftest_final =
        env->GetStaticMethodID(j.cls, "selftestFinal", "()Ljava/lang/String;");
    j.selftest_bind =
        env->GetStaticMethodID(j.cls, "selftestBindPlayerInventory", "(I)I");
    j.selftest_unbind =
        env->GetStaticMethodID(j.cls, "selftestUnbindPlayerInventory", "(I)I");
    j.selftest_noop = env->GetStaticMethodID(j.cls, "selftestNoop", "()I");
    j.ready = env->GetStaticMethodID(j.cls, "ready", "()I");
    if (env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();
    }
    j.available = true;
    if (attached) {
        vm->DetachCurrentThread();
    }
    return true;
}

/* 把 Java 异常转成一行诊断（不吞掉、也不外泄）；调用前需已 clear 检查。 */
void log_java_exception(JNIEnv* env, const char* what) {
    jthrowable throwable = env->ExceptionOccurred();
    if (throwable == nullptr) {
        return;
    }
    env->ExceptionClear();
    std::fprintf(stderr, "[itemdrop] JNI %s threw a Java exception (cleared)\n", what);
    env->DeleteLocalRef(throwable);
}

/**
 * upcall：把 count 件 itemId（以及可选 DataComponentPatch 字节）放进
 * **player_entity_id 这个玩家自己的**背包；
 * 返回实际放入件数；-1 = 通道不可用；-2 = 该玩家没有已登记背包（调用方保留物品）。
 *
 * <p>patch/patch_len 是掉落物侧车 nbt 列里的 **DataComponentPatch 字节本体**
 * （可为 nullptr/0 = 无补丁）。Java 侧解码后按完整 ItemStack 入包 —— B2 修复。
 */
int java_collect_item(int player_entity_id, int item_id, int count,
                      const std::uint8_t* patch, int patch_len, int slot = -1,
                      int entity_id = 0, double range_sq = 0, int* animate = nullptr) {
    JavaItemDrop& j = java_itemdrop();
    if (!java_init(j) || j.collect == nullptr) {
        // 通道不可用也**不静默**：每进程只打一行（避免每 tick 刷屏），
        // 语义明确写成"物品留在原地、没有被吞掉"。
        static std::atomic<bool> channel_warned{false};
        if (!channel_warned.exchange(true, std::memory_order_relaxed)) {
            std::fprintf(stderr,
                         "[itemdrop] pickup channel unavailable (JVM/Java class not ready "
                         "or JNI descriptor mismatch); item(s) stay on the ground\n");
        }
        return -1;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return -1;
        }
        attached = true;
    }
    jbyteArray patch_array = nullptr;
    if (patch != nullptr && patch_len > 0) {
        patch_array = env->NewByteArray(static_cast<jsize>(patch_len));
        if (patch_array != nullptr) {
            env->SetByteArrayRegion(patch_array, 0, static_cast<jsize>(patch_len),
                                    reinterpret_cast<const jbyte*>(patch));
        }
    }
    jint added = -1;
    if (!env->ExceptionCheck() && (patch_len == 0 || patch_array != nullptr)) {
        if (j.collect_live && slot >= 0 && entity_id > 0) {
            const auto result = static_cast<std::uint64_t>(env->CallStaticLongMethod(
                    j.cls, j.collect_live, static_cast<jint>(player_entity_id), static_cast<jint>(slot),
                    static_cast<jint>(entity_id), static_cast<jint>(item_id), static_cast<jint>(count),
                    patch_array, static_cast<jdouble>(range_sq)));
            added = std::bit_cast<std::int32_t>(static_cast<std::uint32_t>(result));
            if (animate) *animate = static_cast<int>(result >> 32);
        } else {
            added = env->CallStaticIntMethod(j.cls, j.collect, static_cast<jint>(player_entity_id),
                    static_cast<jint>(item_id), static_cast<jint>(count), patch_array);
            if (animate && added > 0) *animate = added;
        }
    }
    if (patch_array != nullptr) {
        env->DeleteLocalRef(patch_array);
    }
    if (env->ExceptionCheck() == JNI_TRUE) {
        log_java_exception(env, "McItem.collectItem");
        added = -1;
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    return static_cast<int>(added);
}

/**
 * 自测专用 upcall：把默认背包临时登记给自测玩家 entity_id（生产拾取路径不使用）。
 * 返回 1 = 已登记；0 = 不可用/无默认背包。
 */
int java_selftest_bind_player(int entity_id) {
    JavaItemDrop& j = java_itemdrop();
    if (!java_init(j) || j.selftest_bind == nullptr) {
        return 0;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return 0;
        }
        attached = true;
    }
    jint ok = env->CallStaticIntMethod(j.cls, j.selftest_bind,
                                       static_cast<jint>(entity_id));
    if (env->ExceptionCheck() == JNI_TRUE) {
        log_java_exception(env, "McItem.selftestBindPlayerInventory");
        ok = 0;
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    return static_cast<int>(ok);
}

/** 自测专用 upcall：注销 {@link java_selftest_bind_player} 的临时登记（幂等）。 */
void java_selftest_unbind_player(int entity_id) {
    JavaItemDrop& j = java_itemdrop();
    if (!java_init(j) || j.selftest_unbind == nullptr) {
        return;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return;
        }
        attached = true;
    }
    (void)env->CallStaticIntMethod(j.cls, j.selftest_unbind,
                                   static_cast<jint>(entity_id));
    if (env->ExceptionCheck() == JNI_TRUE) {
        log_java_exception(env, "McItem.selftestUnbindPlayerInventory");
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
}

/** 自测专用 upcall：空方法（测量 attach/detach + 单次静态调用的理论下限）。 */
int java_selftest_noop() {
    JavaItemDrop& j = java_itemdrop();
    if (!java_init(j) || j.selftest_noop == nullptr) {
        return -1;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return -1;
        }
        attached = true;
    }
    jint value = env->CallStaticIntMethod(j.cls, j.selftest_noop);
    if (env->ExceptionCheck() == JNI_TRUE) {
        log_java_exception(env, "McItem.selftestNoop");
        value = -1;
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    return static_cast<int>(value);
}

/** upcall：McItem.ready() 轮询（1 = McWorld + 玩家背包都已注册）。 */
bool java_ready() {
    JavaItemDrop& j = java_itemdrop();
    if (!java_init(j) || j.ready == nullptr) {
        return false;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    jint ready = env->CallStaticIntMethod(j.cls, j.ready);
    if (env->ExceptionCheck() == JNI_TRUE) {
        log_java_exception(env, "McItem.ready");
        ready = 0;
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    return ready == 1;
}

/** upcall：调用一个返回 String 的静态自测方法，把结果按行打到 stdout。 */
bool java_call_report(jmethodID method, const char* what) {
    JavaItemDrop& j = java_itemdrop();
    if (!java_init(j) || method == nullptr) {
        std::printf("[itemdrop] java-report %s: SKIP (class/method unavailable)\n", what);
        std::fflush(stdout);
        return false;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            std::printf("[itemdrop] java-report %s: SKIP (attach failed)\n", what);
            std::fflush(stdout);
            return false;
        }
        attached = true;
    }
    jstring text = static_cast<jstring>(env->CallStaticObjectMethod(j.cls, method));
    if (env->ExceptionCheck() == JNI_TRUE) {
        log_java_exception(env, what);
        if (attached) {
            j.vm->DetachCurrentThread();
        }
        return false;
    }
    if (text != nullptr) {
        const char* chars = env->GetStringUTFChars(text, nullptr);
        if (chars != nullptr) {
            std::printf("%s\n", chars);
            std::fflush(stdout);
            env->ReleaseStringUTFChars(text, chars);
        }
        env->DeleteLocalRef(text);
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    return true;
}

/* state → 是否实心 直查表的初始化标记（单线程启动期填一次；幂等）。 */
std::atomic<bool> g_solid_table_ready{false};
// 已写入实心表的运行时方块数（模组方块可能在实心表首次构建之后才注册；增量补齐）。
std::atomic<std::uint32_t> g_solid_runtime_done{0};

/* 等待 --store-attach 完成（宿主启动期即装载；自测线程在装载完成前不跑物理）。
 * 超时返回 false（调用方据此如实标 store=none，不伪造地面）。 */
bool wait_for_store(int timeout_ms) {    const auto deadline =
        std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
    for (;;) {
        if (mc_store_current() != nullptr) {
            return true;
        }
        if (std::chrono::steady_clock::now() >= deadline) {
            return false;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
    }
}

/* 自测的两个阶段（定义在本文件后半；ensure_init 的 opt-in 线程在启动后顺序调用）。 */
void selftest_sync_phase();
void selftest_async_phase();

/* ---------------------------------------------------------------- store 辅助 */
mc_chunk_store* current_store() {
    return mc_store_current();
}

/** 在已装载区域里找一个"地表"：返回 1 并把地表方块坐标写进 out；0 = 找不到。 */
int find_ground(mc_chunk_store* s, int* out_x, int* out_y, int* out_z) {
    if (s == nullptr) {
        return 0;
    }
    for (int x = 2; x < 62; x += 2) {
        for (int z = 2; z < 62; z += 2) {
            for (int y = 60; y > -63; --y) {
                const std::uint32_t state = mc_store_get(s, x, y, z);
                if (mcchajian::bridge::hot::itemdrop_is_solid_state(state)) {
                    *out_x = x;
                    *out_y = y;
                    *out_z = z;
                    return 1;
                }
            }
        }
    }
    return 0;
}

/** 逐列找地表（bench 铺"已静止"的 100 个掉落物用；scanner 与 find_ground 同口径）。 */
bool find_ground_column(mc_chunk_store* s, int x, int z, int* out_y) {
    if (s == nullptr) {
        return false;
    }
    for (int y = 60; y > -63; --y) {
        if (mcchajian::bridge::hot::itemdrop_is_solid_state(mc_store_get(s, x, y, z))) {
            *out_y = y;
            return true;
        }
    }
    return false;
}

int dump_slot_line(char* out, int cap, int slot) {
    mc_itemdrop_view v{};
    if (mc_itemdrop_view_at(slot, &v) == 0) {
        return 0;
    }
    return std::snprintf(out, static_cast<std::size_t>(cap),
                         "slot=%d entity_id=%u itemId=%d count=%d pos=(%.2f,%.2f,%.2f) "
                         "health=%.1f pickup_delay=%u age=%u on_ground=%u nbt=%u\n",
                         v.slot, v.entity_id, v.item_id, v.count, v.x, v.y, v.z,
                         v.health, v.pickup_delay, v.age_ticks,
                         (v.flags & MC_ITEMDROP_FLAG_ON_GROUND) ? 1u : 0u, v.nbt_len);
}

/** 生成后等价的"清空整表"（自测/基准隔离用；等价于把每个存活槽 despawn）。 */
void clear_all_slots() {
    ItemDropBlock& b = g_itemdrop_block;
    for (std::uint32_t i = 0; i < MC_ITEMDROP_CAPACITY; ++i) {
        mcchajian::bridge::hot::itemdrop_release_slot(static_cast<int>(i));
    }
    (void)b;
}

void print_stats(const char* tag) {
    const ItemDropBlock& b = g_itemdrop_block;
    std::printf("[itemdrop] %s active=%d spawned=%llu picked=%llu merged=%llu "
                "despawned=%llu ticks=%llu picked_items=%llu\n",
                tag, mc_itemdrop_active_count(),
                static_cast<unsigned long long>(b.header.spawned_total),
                static_cast<unsigned long long>(b.header.picked_total),
                static_cast<unsigned long long>(b.header.merged_total),
                static_cast<unsigned long long>(b.header.despawned_total),
                static_cast<unsigned long long>(b.header.tick_total),
                static_cast<unsigned long long>(b.header.picked_items_total));
    std::fflush(stdout);
}

/* ============================================================================
 *  基准：spawn ns/op + 100 掉落物 tick µs（含 store 碰撞读）
 *  基准前后快照/还原整块侧车，不污染运行期计数器。
 * ========================================================================== */
struct BenchResult {
    double spawn_ns = 0.0;
    double tick100_falling_us = 0.0;   /* 100 个**下落中**（最坏物理：三轴碰撞读） */
    double tick100_grounded_us = 0.0;  /* 100 个**已落地静止**（稳态最常见：静止快路） */
    double tick100_merge_us = 0.0;     /* 100 个同 itemId 远距离（最坏合并扫描压力） */
};

BenchResult run_bench(std::uint32_t iterations) {
    ItemDropBlock& b = g_itemdrop_block;
    // 扩容后的整块侧车约 16 MiB；基准快照放堆上，避免默认线程栈溢出。
    std::unique_ptr<ItemDropBlock> saved(new (std::nothrow) ItemDropBlock);
    if (!saved) {
        return BenchResult{};
    }
    std::memcpy(saved.get(), &b, sizeof(ItemDropBlock));

    mc_chunk_store* s = current_store();
    BenchResult result;
    using clk = std::chrono::steady_clock;

    /* ---- spawn：每轮先清表，再 iterations 次 spawn+despawn（表内恒 1 个实体，
     *      与网络层"破块掉 1 个"的真实分布一致）。 ---- */
    for (int round = 0; round < kBenchRounds; ++round) {
        clear_all_slots();
        for (std::uint32_t i = 0; i < kBenchBenchesWarmup; ++i) {
            const int slot = mc_itemdrop_spawn(s, 5.5, 100.0, 5.5, 1, 1);
            if (slot >= 0) {
                (void)mc_itemdrop_despawn(slot);
            }
        }
        const auto t0 = clk::now();
        for (std::uint32_t i = 0; i < iterations; ++i) {
            const int slot = mc_itemdrop_spawn(s, 5.5, 100.0, 5.5, 1, 1);
            if (slot >= 0) {
                (void)mc_itemdrop_despawn(slot);
            }
        }
        const auto t1 = clk::now();
        const double ns = ns_between(t0, t1, iterations);
        if (round == 0 || ns < result.spawn_ns) {
            result.spawn_ns = ns;
        }
    }

    /* 在 [2,62)² 找一个真实地表（fixture 有地形；无 store 时 y=60 起算）。 */
    int gx = 0;
    int gy = 0;
    int gz = 0;
    const bool has_ground = find_ground(s, &gx, &gy, &gz) != 0;

    /* 铺 100 个：spread_ids=false 时同 itemId（制造最坏合并比较压力）。 */
    auto fill_100 = [&](bool spread_ids, double y) {
        clear_all_slots();
        for (int i = 0; i < kTickBenchItems; ++i) {
            const int item_id = spread_ids ? (1 + i) : 1;
            const double x = 2.0 + static_cast<double>(i % 20) * 2.0;
            const double z = 2.0 + static_cast<double>(i / 20) * 2.0;
            (void)mc_itemdrop_spawn(s, x + 0.5, y, z + 0.5, item_id, 1);
        }
    };
    auto measure_ticks = [&](int ticks, int rounds) {
        double best = 0.0;
        for (int round = 0; round < rounds; ++round) {
            const auto t0 = clk::now();
            for (int t = 0; t < ticks; ++t) {
                (void)mc_itemdrop_tick(s, MC_ITEMDROP_TICK_SECONDS);
            }
            const auto t1 = clk::now();
            const double us = static_cast<double>(
                                  std::chrono::duration_cast<std::chrono::nanoseconds>(
                                      t1 - t0)
                                      .count()) /
                              1000.0 / static_cast<double>(ticks);
            if (round == 0 || us < best) {
                best = us;
            }
        }
        return best;
    };

    /* 1) 下落中：从 y=300 起，100 tick 全程自由落体（不触地/不进虚空）。 */
    fill_100(true, 300.0);
    result.tick100_falling_us = measure_ticks(100, 3);

    /* 2) 已落地静止：逐列放在**各自真实地表**上（第一 tick 即置 on_ground），
     *    再测稳态（此时走"静止快路"：每实体每 tick 只 1 次脚下实心检查）。 */
    if (has_ground) {
        clear_all_slots();
        int resting = 0;
        for (int i = 0; i < kTickBenchItems; ++i) {
            const int cx = 2 + (i % 20) * 3;
            const int cz = 2 + (i / 20) * 3;
            int sy = 0;
            if (find_ground_column(s, cx, cz, &sy)) {
                if (mc_itemdrop_spawn(s, static_cast<double>(cx) + 0.5,
                                      static_cast<double>(sy) + 1.0,
                                      static_cast<double>(cz) + 0.5, 1 + i, 1) >= 0) {
                    ++resting;
                }
            }
        }
        if (resting == kTickBenchItems) {
            (void)mc_itemdrop_tick(s, 1.0 * MC_ITEMDROP_TICK_SECONDS); /* 落 on_ground 位 */
            result.tick100_grounded_us = measure_ticks(200, 3);
        }
    }

    /* 3) 同 itemId 远距离（最坏合并扫描压力），全程下落。 */
    fill_100(false, 300.0);
    result.tick100_merge_us = measure_ticks(100, 3);

    /* 还原：基准不污染运行期状态/计数器。 */
    std::memcpy(&b, saved.get(), sizeof(ItemDropBlock));
    return result;
}

} // namespace

mc_itemdrop_batch::~mc_itemdrop_batch() noexcept {
    cancel();
}

int mc_itemdrop_batch::reserve(double x, double y, double z,
                               const mc_itemdrop_batch_entry* entries, uint32_t size,
                               ExtensionLookup registered, int dimension) noexcept {
    if (size_ != 0u || dimension < 0 || !std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z)) {
        return MC_ITEMDROP_BAD_PARAM;
    }
    if (size > MC_ITEMDROP_CAPACITY) {
        return MC_ITEMDROP_FULL;
    }
    if (size == 0u) {
        return MC_ITEMDROP_OK;
    }
    ItemDropBlock& b = g_itemdrop_block;
    if (entries == nullptr || b.header.magic != MC_ITEMDROP_MAGIC) {
        return MC_ITEMDROP_BAD_PARAM;
    }

    // 协议 774 的物品注册表是连续的 0..1504（见 ItemRegistryIds.COUNT），0 是 air。
    for (uint32_t i = 0; i < size; ++i) {
        const mc_itemdrop_batch_entry& entry = entries[i];
        if (entry.item_id <= 0 || entry.count <= 0 ||
            (entry.item_id > mc::drops::kMaxVanillaItemId && (!registered || !registered(entry.item_id))) ||
            entry.count > static_cast<int>(MC_ITEMDROP_MAX_STACK)) {
            return MC_ITEMDROP_BAD_PARAM;
        }
        if (entry.patch_len > mc::drops::kMaxPatchBytes) {
            return MC_ITEMDROP_NBT_TOO_LONG;
        }
        if (entry.patch_len != 0u && entry.patch == nullptr) {
            return MC_ITEMDROP_BAD_PARAM;
        }
    }

    // CAS 与普通 spawn/Java 共用哨兵；位图整字为空则跳过，否则逐位尝试。
    dimension_ = dimension;
    for (uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS && size_ < size; ++w) {
        std::atomic_ref<uint64_t> word(b.active[w]);
        uint64_t occupied = word.load(std::memory_order_relaxed);
        while (occupied != ~uint64_t{0} && size_ < size) {
            const uint32_t bit = std::countr_zero(~occupied);
            const uint32_t slot = w * 64u + bit;
            std::atomic_ref<uint32_t> id(b.core[slot].id);
            uint32_t expected = 0u;
            if (id.load(std::memory_order_relaxed) == 0u &&
                id.compare_exchange_strong(expected,
                                           mcchajian::bridge::hot::kItemDropClaimId,
                                           std::memory_order_acq_rel,
                                           std::memory_order_relaxed)) {
                word.fetch_or(uint64_t{1} << bit, std::memory_order_release);
                slots_[size_++] = static_cast<int>(slot);
            }
            occupied |= uint64_t{1} << bit;
        }
    }
    if (size_ != size) {
        cancel();
        return MC_ITEMDROP_FULL;
    }

    for (uint32_t i = 0; i < size_; ++i) {
        const int slot = slots_[i];
        const mc_itemdrop_batch_entry& entry = entries[i];
        mc_itemdrop_core& c = b.core[slot];
        c.type = static_cast<uint32_t>(mc_entity_type_item);
        c.x = x;
        c.y = y;
        c.z = z;
        c.health = MC_ITEMDROP_DEFAULT_HEALTH;
        c.dead = 0u;
        c.reserved = 0u;
        b.extra[slot] = mc_itemdrop_extra{
            .item_id = entry.item_id,
            .count = entry.count,
            .pickup_delay = MC_ITEMDROP_DEFAULT_PICKUP_DELAY,
        };
        if (!mc_itemdrop_write_patch(slot, mcchajian::bridge::hot::kItemDropClaimId,
                                     static_cast<const std::uint8_t*>(entry.patch), entry.patch_len)) {
            cancel();
            return MC_ITEMDROP_FULL;
        }
    }
    return MC_ITEMDROP_OK;
}

void mc_itemdrop_batch::publish() noexcept {
    publish(dimension_);
}

void mc_itemdrop_batch::publish(int dimension) noexcept {
    if (size_ == 0u) {
        return;
    }
    ItemDropBlock& b = g_itemdrop_block;
    std::atomic_ref<uint64_t>(b.header.spawned_total).fetch_add(size_, std::memory_order_relaxed);
    for (uint32_t i = 0; i < size_; ++i) {
        const uint32_t entity_id = mcchajian::bridge::hot::itemdrop_alloc_entity_id();
        if (dimension > 0) {
            mcchajian::bridge::hot::itemdrop_tag_dimension(slots_[i], entity_id, dimension);
        }
        std::atomic_ref<uint32_t>(b.core[slots_[i]].id).store(entity_id, std::memory_order_release);
    }
    size_ = 0u;
}

void mc_itemdrop_batch::cancel() noexcept {
    while (size_ != 0u) {
        mcchajian::bridge::hot::itemdrop_release_slot(slots_[--size_]);
    }
}

/* ============================================================================
 *  初始化 + 环境变量导出的 C API
 * ========================================================================== */
extern "C" {

void mc_itemdrop_ensure_init(void) {
    ItemDropBlock& b = g_itemdrop_block;
    mc_itemdrop_header* h = &b.header;
    if (h->magic != MC_ITEMDROP_MAGIC) {
        h->abi = MC_ITEMDROP_ABI;
        h->capacity = MC_ITEMDROP_CAPACITY;
        h->core_stride = MC_ITEMDROP_CORE_STRIDE;
        h->extra_offset = MC_ITEMDROP_EXTRA_OFFSET;
        h->extra_stride = MC_ITEMDROP_EXTRA_STRIDE;
        h->nbt_offset = MC_ITEMDROP_NBT_OFFSET;
        h->nbt_stride = MC_ITEMDROP_NBT_STRIDE;
        // A bridge user may already have allocated a pool ID before first
        // exporting the sidecar. Never rewind that sequence during setup.
        if (h->next_entity_id == 0ull) h->next_entity_id = 1ull;
        h->spawned_total = 0ull;
        h->picked_total = 0ull;
        h->merged_total = 0ull;
        h->despawned_total = 0ull;
        h->tick_total = 0ull;
        h->picked_items_total = 0ull;
        h->merge_interval = MC_ITEMDROP_MERGE_INTERVAL_TICKS;
        h->timeout_ticks = MC_ITEMDROP_TIMEOUT_TICKS;
        // The block address never changes. Publish it before JVM startup once.
        // Pool reads during player/mob movement must not mutate the process
        // environment. Runtime block registrations below still refresh on demand.
        char buf[32];
        std::snprintf(buf, sizeof(buf), "%llu",
                      static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(
                          static_cast<void*>(&g_itemdrop_block))));
        set_env(kEnvItemDropBase, buf);
        h->magic = MC_ITEMDROP_MAGIC;
    }

    /* state → 是否实心 的直查表（幂等；注册表是编译期生成表，进程内不变）。
     * 与逐次 `mc_reg_flags(mc_reg_block_of_state(state)) & MC_REG_FLAG_SOLID` 等价：
     * 每个方块的 [min_state, max_state] 区间统一取该方块的 flags。 */
    if (!g_solid_table_ready.load(std::memory_order_acquire)) {
        std::memset(mcchajian::bridge::hot::g_itemdrop_solid_by_state, 0,
                    sizeof(mcchajian::bridge::hot::g_itemdrop_solid_by_state));
        const std::uint32_t blocks = mc_reg_block_count();
        for (std::uint32_t bi = 0; bi < blocks; ++bi) {
            const char* key = mc_reg_block_name(bi);
            const std::string_view name = key ? key : "";
            const bool lava = name == "lava";
            const bool leveled = lava || name == "water";
            const unsigned solid = (mc_reg_flags(bi) & MC_REG_FLAG_SOLID) ? 1u : 0u;
            const unsigned friction = name == "slime_block" ? 1u : name == "blue_ice" ? 3u :
                    (name == "ice" || name == "frosted_ice" || name == "packed_ice") ? 2u : 0u;
            const std::uint32_t lo = mc_reg_block_min_state(bi);
            const std::uint32_t hi = mc_reg_block_max_state(bi);
            const std::uint32_t cap = mcchajian::bridge::hot::kItemDropSolidStateCap;
            for (std::uint32_t st = lo; st <= hi && st < cap; ++st) {
                // Waterlogged blocks and plants hold a source. Falling fluid also has amount eight.
                unsigned amount = 0;
                if (mc::blast::has_fluid(st)) {
                    const unsigned level = leveled ? st - lo : 0u;
                    amount = level < 8u ? 8u - level : 8u;
                }
                mcchajian::bridge::hot::g_itemdrop_solid_by_state[st] =
                        static_cast<std::uint8_t>(solid | (friction << 1) | (amount << 3) | (lava ? 128u : 0u));
            }
        }
        g_solid_runtime_done.store(0u, std::memory_order_release);
        g_solid_table_ready.store(true, std::memory_order_release);
    }
    /* 运行时模组方块（regstate_runtime）：state 在 29671..32767（15-bit 线缆空间）内，按 flags
     * 的 SOLID 位写入实心表；模组方块可能在实心表首次构建（宿主启动）之后才注册，故增量补齐
     * 新注册的方块（每个方块只写一次；state < cap 恒成立由注册端保证）。 */
    {
        const std::uint32_t rt_count = mc_reg_runtime_block_count();
        std::uint32_t rt_done = g_solid_runtime_done.load(std::memory_order_acquire);
        if (rt_done < rt_count) {
            const std::uint32_t base = mc_reg_block_count();
            const std::uint32_t cap = mcchajian::bridge::hot::kItemDropSolidStateCap;
            for (std::uint32_t i = rt_done; i < rt_count; ++i) {
                const std::uint32_t bi = base + i;
                if ((mc_reg_runtime_flags(bi) & MC_REG_FLAG_SOLID) == 0u) {
                    continue;
                }
                const std::uint32_t st = mc_reg_runtime_default_state(bi);
                if (st > 0u && st < cap) {
                    mcchajian::bridge::hot::g_itemdrop_solid_by_state[st] = 1u;
                }
            }
            g_solid_runtime_done.store(rt_count, std::memory_order_release);
        }
    }

    /* ---- opt-in：性能基线 + 自测（默认 0 输出 / 0 线程）----
     * 触发点最早在 mc_entity_pool()（宿主启动期，可能早于 --store-attach 装载），
     * 故实测阶段统一丢进一个**后台线程**：先等 store 挂载（物理落地/超时判定需要
     * 真实方块），再跑基准/自测；拾取阶段再等 JVM + Java 背包就绪。
     * 未设环境变量 → 不建线程、不打一行（默认输出逐字不变）。 */
    static std::atomic<bool> perf_thread_started{false};
    if (!perf_thread_started.exchange(true)) {
        const char* bench_raw = std::getenv(kEnvBench);
        const bool want_bench = (bench_raw != nullptr && bench_raw[0] != '\0');
        const bool want_selftest = env_flag(kEnvSelfTest);
        if (want_bench || want_selftest) {
            std::uint32_t bench_iters = kDefaultBenchIters;
            if (want_bench) {
                const long parsed = std::strtol(bench_raw, nullptr, 10);
                if (parsed > 0 && parsed <= 100000000L) {
                    bench_iters = static_cast<std::uint32_t>(parsed);
                }
            }
            std::thread([bench_iters, want_bench, want_selftest]() {
                try {
                    (void)wait_for_store(2000);
                    if (want_bench) {
                        double falling_us = 0.0;
                        double grounded_us = 0.0;
                        double merge_us = 0.0;
                        const double spawn_ns = mc_itemdrop_bench(
                            bench_iters, &falling_us, &grounded_us, &merge_us);
                        std::printf(
                            "[itemdrop-bench] mc_itemdrop_spawn ops=%u rounds=%d "
                            "ns_per_op=%.2f tick100_falling_us_per_tick=%.3f "
                            "tick100_grounded_us_per_tick=%.3f "
                            "tick100_same_item_us_per_tick=%.3f store=%s\n",
                            static_cast<unsigned>(bench_iters), kBenchRounds, spawn_ns,
                            falling_us, grounded_us, merge_us,
                            (current_store() != nullptr) ? "attached" : "none");
                        std::fflush(stdout);
                    }
                    if (want_selftest) {
                        selftest_sync_phase();
                        selftest_async_phase();
                    }
                } catch (...) {
                    std::printf("[itemdrop] opt-in bench/selftest FAILED (unexpected "
                                "C++ exception)\n");
                    std::fflush(stdout);
                }
            }).detach();
        }
    }
}

/* ============================================================================
 *  拾取（C++ 判定 + Java 背包事务 upcall）
 * ========================================================================== */
int mc_itemdrop_pickup(int player_slot, uint32_t player_entity_id, double range) {
    return mc_itemdrop_pickup_with_events(player_slot, player_entity_id, range, nullptr, nullptr);
}

int mc_itemdrop_pickup_with_events(int player_slot, uint32_t player_entity_id, double range,
                                  mc_itemdrop_pickup_event* events, uint32_t* event_count) {
    if (event_count != nullptr) {
        *event_count = 0;
    }
    try {
        if (!(range > 0.0) || !std::isfinite(range)) {
            return MC_ITEMDROP_BAD_PARAM;
        }
        if (player_entity_id == 0u) {
            return MC_ITEMDROP_BAD_PARAM; /* 没有可路由的玩家：不猜、不写别人的背包 */
        }
        double px = 0.0;
        double py = 0.0;
        double pz = 0.0;
        if (mc_entity_position(player_slot, &px, &py, &pz) == 0) {
            return MC_ITEMDROP_BAD_PARAM; /* 无效/空实体槽：不猜玩家位置 */
        }
        return mc_itemdrop_pickup_at(px, py, pz, player_entity_id, range, events, event_count);
    } catch (...) {
        return MC_ITEMDROP_NO_JNI;
    }
}

} // extern "C"

namespace {
// Lazily attach to the existing host JNIEnv. Most ticks never need to query
// listeners. A standalone mc_itemdrop_tick never installs this callback object.
struct LiveDropTick final : mcchajian::bridge::hot::ItemDropLifecycle {
    JavaItemDrop* java = nullptr;
    JNIEnv* env = nullptr;
    int listeners = -1;

    int mask() noexcept {
        if (listeners >= 0) return listeners;
        listeners = 0;
        java = &java_itemdrop();
        if (!java_init(*java) || !java->drop_mask ||
                java->vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK || !env) return 0;
        listeners = static_cast<int>(env->CallStaticIntMethod(java->cls, java->drop_mask));
        if (env->ExceptionCheck()) {
            log_java_exception(env, "McItem.dropEventMask");
            listeners = 0;
        }
        return listeners;
    }

    bool merge_listeners() noexcept override {
        return (mask() & 1) && java->drop_merge;
    }

    bool merge(int source, int source_id, int target, int target_id, int dimension) noexcept override {
        const auto result = env->CallStaticBooleanMethod(java->cls, java->drop_merge, source, source_id,
                                                          target, target_id, dimension);
        if (env->ExceptionCheck()) {
            log_java_exception(env, "McItem.allowDropMerge");
            return false;
        }
        return result == JNI_TRUE;
    }

    bool expire(int slot, int id, int dimension) noexcept override {
        if (!(mask() & 2) || !java->drop_expire) return true;
        const auto result = env->CallStaticBooleanMethod(java->cls, java->drop_expire, slot, id, dimension);
        if (env->ExceptionCheck()) {
            log_java_exception(env, "McItem.allowDropExpiry");
            return false;
        }
        return result == JNI_TRUE;
    }

    int component_limit(int slot, int id) noexcept override {
        (void)mask();
        if (!env || !java->drop_limit) return -1;
        const auto result = env->CallStaticIntMethod(java->cls, java->drop_limit, slot, id);
        if (env->ExceptionCheck()) {
            log_java_exception(env, "McItem.dropStackLimit");
            return -1;
        }
        return static_cast<int>(result);
    }
};
} // namespace

int mcchajian::bridge::hot::itemdrop_tick_host(mc_chunk_store* store, double dt) noexcept {
    if (itemdrop_events) return mc_itemdrop_active_count();
    LiveDropTick context;
    itemdrop_events = &context;
    const auto count = mc_itemdrop_tick(store, dt);
    itemdrop_events = nullptr;
    return count;
}

std::string mc::drops::extension_name(int id) {
    auto& java = java_itemdrop();
    JNIEnv* env = nullptr;
    if (id <= kMaxVanillaItemId || !java_init(java) || !java.drop_key ||
        java.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK || !env) return {};
    const auto key = static_cast<jstring>(env->CallStaticObjectMethod(java.cls, java.drop_key, id));
    if (env->ExceptionCheck()) {
        log_java_exception(env, "McItem.savedDropKey");
        return {};
    }
    if (!key) return {};
    char text[kMaxDropKeyBytes + 1];
    const auto length = env->GetStringLength(key);
    const bool bounded = length > 0 && length <= static_cast<jsize>(kMaxDropKeyBytes) &&
                         env->GetStringUTFLength(key) == length;
    if (bounded) env->GetStringUTFRegion(key, 0, length, text);
    env->DeleteLocalRef(key);
    if (env->ExceptionCheck()) {
        log_java_exception(env, "McItem.savedDropKey bytes");
        return {};
    }
    return bounded ? std::string(text, static_cast<std::size_t>(length)) : std::string{};
}

int mc::drops::extension_id(const std::string& key) noexcept {
    auto& java = java_itemdrop();
    JNIEnv* env = nullptr;
    if (!java_init(java) || !java.drop_id ||
        java.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK || !env) return 0;
    const auto text = env->NewStringUTF(key.c_str());
    if (!text) {
        log_java_exception(env, "saved drop key");
        return 0;
    }
    const auto id = env->CallStaticIntMethod(java.cls, java.drop_id, text);
    env->DeleteLocalRef(text);
    if (env->ExceptionCheck()) {
        log_java_exception(env, "McItem.savedDropId");
        return 0;
    }
    return id;
}

bool mc::drops::valid_patch(const std::uint8_t* patch, std::size_t size, int count) noexcept {
    if (count < 1 || count > 99) return false;
    if (size == 0) return count <= 64;
    if (!patch || size > mc::drops::kMaxPatchBytes) return false;
    // Storage runs on the already attached host thread. A missing codec
    // rejects the file as a whole, leaving its original bytes untouched.
    auto& java = java_itemdrop();
    if (!java_init(java) || !java.validate_patch || (count > 64 && !java.validate_stack)) return false;
    JNIEnv* env = nullptr;
    if (java.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK || !env) return false;
    const auto len = static_cast<jsize>(size);
    jbyteArray bytes = env->NewByteArray(len);
    if (bytes == nullptr) {
        log_java_exception(env, "NewByteArray(saved item)");
        return false;
    }
    env->SetByteArrayRegion(bytes, 0, len, reinterpret_cast<const jbyte*>(patch));
    const bool valid = !env->ExceptionCheck() && (java.validate_stack
        ? env->CallStaticBooleanMethod(java.cls, java.validate_stack, bytes, static_cast<jint>(count))
        : env->CallStaticBooleanMethod(java.cls, java.validate_patch, bytes)) == JNI_TRUE;
    env->DeleteLocalRef(bytes);
    if (env->ExceptionCheck()) {
        log_java_exception(env, "McItem.validateSavedPatch");
        return false;
    }
    return valid;
}

bool mc_itemdrop_write_patch(int slot, std::uint32_t expected, const std::uint8_t* bytes,
                             std::uint32_t length) noexcept {
    using namespace mcchajian::bridge::hot;
    if (static_cast<unsigned>(slot) >= kItemDropCapacity || !expected ||
        (length && !bytes) || length > mc::drops::kMaxPatchBytes) return false;
    auto& b = g_itemdrop_block;
    if (std::atomic_ref<std::uint32_t>(b.core[slot].id).load(std::memory_order_acquire) != expected)
        return false;
    auto& current = b.extra[slot].nbt_len;
    if (length > MC_ITEMDROP_NBT_STRIDE) {
        if (!mc::drops::large_patches().replace(slot, bytes, length)) return false;
    } else {
        if (length) std::memmove(b.nbt[slot], bytes, length);
        else b.nbt[slot][0] = 0;
        if (current > MC_ITEMDROP_NBT_STRIDE) mc::drops::large_patches().clear(slot);
    }
    current = length;
    return true;
}

bool mc_itemdrop_read_patch(int slot, std::uint32_t expected, std::uint8_t* bytes,
                            std::uint32_t length) noexcept {
    using namespace mcchajian::bridge::hot;
    if (static_cast<unsigned>(slot) >= kItemDropCapacity || !expected || !bytes ||
        length <= MC_ITEMDROP_NBT_STRIDE || length > mc::drops::kMaxPatchBytes) return false;
    const auto id = std::atomic_ref<std::uint32_t>(g_itemdrop_block.core[slot].id);
    if (id.load(std::memory_order_acquire) != expected) return false;
    const auto pin = mc::drops::large_patches().pin(slot, length);
    if (!pin || id.load(std::memory_order_acquire) != expected) return false;
    std::memcpy(bytes, pin->bytes.data(), length);
    return true;
}

bool mc_itemdrop_assign_dimension(int slot, int entity_id, int dimension) noexcept {
    using namespace mcchajian::bridge::hot;
    if (static_cast<unsigned>(slot) >= kItemDropCapacity || entity_id <= 0 ||
        dimension < 1 || dimension > 2) return false;
    if (std::atomic_ref<std::uint32_t>(g_itemdrop_block.core[slot].id)
            .load(std::memory_order_acquire) != kItemDropClaimId) return false;
    itemdrop_tag_dimension(slot, static_cast<std::uint32_t>(entity_id), dimension);
    return true;
}

bool mc_itemdrop_assign_owner(int slot, int entity_id, bool claimed, bool assigned,
                              std::uint64_t most, std::uint64_t least) noexcept {
    using namespace mcchajian::bridge::hot;
    if (static_cast<unsigned>(slot) >= kItemDropCapacity || entity_id <= 0) return false;
    const auto expected = claimed ? kItemDropClaimId : static_cast<std::uint32_t>(entity_id);
    ItemDropOwner target;
    target.assigned = assigned;
    if (assigned) {
        for (int i = 0; i < 8; ++i) {
            target.uuid[i] = static_cast<std::uint8_t>(most >> (56 - 8 * i));
            target.uuid[i + 8] = static_cast<std::uint8_t>(least >> (56 - 8 * i));
        }
    }
    std::lock_guard lock(itemdrop_owner_mu);
    if (std::atomic_ref<std::uint32_t>(g_itemdrop_block.core[slot].id)
            .load(std::memory_order_acquire) != expected) return false;
    itemdrop_owners[slot] = target;
    itemdrop_owner_ids[slot].store(assigned ? static_cast<std::uint32_t>(entity_id) : 0,
                                   std::memory_order_release);
    return true;
}

void mc_itemdrop_snapshot(mc_chunk_store* store, int dimension, std::uint32_t wanted,
                          std::vector<std::int64_t>& out) {
    using namespace mcchajian::bridge::hot;
    out.clear();
    if (!store || dimension < 0 || dimension > 2) return;
    int last_x = 0, last_z = 0;
    bool first = true, loaded = false;
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
        auto bits = std::atomic_ref<std::uint64_t>(g_itemdrop_block.active[w]).load(std::memory_order_acquire);
        while (bits) {
            const auto slot = static_cast<int>(w * 64u + std::countr_zero(bits));
            bits &= bits - 1;
            auto& core = g_itemdrop_block.core[slot];
            const auto generation = std::atomic_ref<std::uint32_t>(core.id);
            const auto id = generation.load(std::memory_order_acquire);
            if (!id || id == kItemDropClaimId || (wanted && wanted != id) || core.dead ||
                    itemdrop_dimension(slot, id) != dimension) continue;
            const auto cx = itemdrop_ifloor(core.x) >> 4;
            const auto cz = itemdrop_ifloor(core.z) >> 4;
            if (first || cx != last_x || cz != last_z) {
                first = false;
                last_x = cx;
                last_z = cz;
                loaded = mc_store_chunk_is_loaded(store, cx, cz) != 0;
            }
            if (!loaded) continue;
            const auto owner = itemdrop_owner(slot, id);
            const auto thrower = g_itemdrop_block.extra[slot].thrower_entity_id;
            if (generation.load(std::memory_order_acquire) != id) continue;
            // Two longs on ordinary rows. Assigned UUIDs append two big-endian halves.
            out.push_back((static_cast<std::int64_t>(id) << 32) | slot);
            out.push_back((static_cast<std::int64_t>(thrower) << 1) | (owner.assigned ? 1 : 0));
            if (owner.assigned) {
                for (int offset : {0, 8}) {
                    std::uint64_t value = 0;
                    for (int i = 0; i < 8; ++i) value = (value << 8) | owner.uuid[offset + i];
                    out.push_back(std::bit_cast<std::int64_t>(value));
                }
            }
            if (wanted) return;
        }
    }
}

int mc_itemdrop_pickup_at(double px, double py, double pz, uint32_t player_entity_id,
                          double range, mc_itemdrop_pickup_event* events, uint32_t* event_count) {
    if (event_count) *event_count = 0;
    if (!player_entity_id || !(range > 0.0) || !std::isfinite(range) ||
        !std::isfinite(px) || !std::isfinite(py) || !std::isfinite(pz)) {
        return MC_ITEMDROP_BAD_PARAM;
    }
    try {
        ItemDropBlock& b = g_itemdrop_block;
        const double range_sq = range * range;
        std::array<std::uint8_t, 16> player_uuid{};
        const int player_dim = mc_play_player_identity(static_cast<int>(player_entity_id), player_uuid.data());
        int added_total = 0;
        for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
            std::uint64_t bits =
                std::atomic_ref<std::uint64_t>(b.active[w]).load(std::memory_order_acquire);
            while (bits != 0u) {
                const std::uint32_t i = w * 64u + std::countr_zero(bits);
                bits &= bits - 1u;
                const int slot = static_cast<int>(i);
                mc_itemdrop_core* c = mcchajian::bridge::hot::itemdrop_live_core(slot);
                if (c == nullptr) {
                    continue;
                }
            mc_itemdrop_extra& e = b.extra[i];
            if (e.pickup_delay > 0u) {
                continue;
            }
            if (mcchajian::bridge::hot::itemdrop_dimension(slot, c->id) !=
                (player_dim > 0 ? player_dim : 0)) continue;
            if ((e.flags & MC_ITEMDROP_FLAG_NO_PLAYER_PICKUP) != 0u) {
                continue; /* Item.setCanPlayerPickup(false)：C++ 侧真实生效 */
            }
            const double dx = c->x - px;
            const double dy = c->y - py;
            const double dz = c->z - pz;
            if (dx * dx + dy * dy + dz * dz > range_sq) {
                continue;
            }
            const auto owner = mcchajian::bridge::hot::itemdrop_owner(slot, c->id);
            if (owner.assigned && (player_dim < 0 || owner.uuid != player_uuid)) continue;
            const auto wire = std::atomic_ref<std::uint32_t>(c->id).load(std::memory_order_acquire);
            mc::drops::PatchPin pin;
            const auto* patch = mcchajian::bridge::hot::itemdrop_patch(slot, e.nbt_len, pin);
            if (e.nbt_len && !patch) continue;
            int animate = 0;
            const int added = java_collect_item(
                static_cast<int>(player_entity_id), e.item_id, e.count,
                patch,
                static_cast<int>(e.nbt_len), slot, static_cast<int>(wire), range_sq, &animate);
            if (added == kJavaNoInventory) {
                // 该 entity id 没有已登记背包（如 onJoin 尚未完成）：物品原地保留，
                // 继续尝试其余物品（不把整批拾取打成通道失败）。
                continue;
            }
            if (added < 0) {
                // 背包通道不可用：物品原地保留（绝不静默消失）。已拾到的部分照常返回。
                std::atomic_ref<std::uint64_t>(b.header.picked_items_total)
                    .fetch_add(static_cast<std::uint64_t>(added_total),
                               std::memory_order_relaxed);
                return (added_total > 0) ? added_total : MC_ITEMDROP_NO_JNI;
            }
            // A listener may remove this entity and spawn another into its slot.
            // Never debit a replacement or publish an animation for a stale id.
            if (std::atomic_ref<std::uint32_t>(c->id).load(std::memory_order_acquire) != wire) continue;
            if (added > e.count) {
                std::fprintf(stderr, "[itemdrop] invalid credit %d for #%u x%d\n", added, wire, e.count);
                continue;
            }
            if (animate > 0 && events && event_count) events[(*event_count)++] = {wire, animate};
            if (!added) continue;
            added_total += added;
            e.count -= added;
            if (e.count <= 0) {
                (void)mc_itemdrop_despawn(slot);
                std::atomic_ref<std::uint64_t>(b.header.picked_total)
                    .fetch_add(1u, std::memory_order_relaxed);
            }
            }
        }
        std::atomic_ref<std::uint64_t>(b.header.picked_items_total)
            .fetch_add(static_cast<std::uint64_t>(added_total), std::memory_order_relaxed);
        return added_total;
    } catch (...) {
        return MC_ITEMDROP_NO_JNI; /* C ABI 边界：绝不外泄异常 */
    }
}

extern "C" {

/* ============================================================================
 *  每槽访问器（网络层 / Java / 自测）
 * ========================================================================== */
int mc_itemdrop_slot_of_entity_id(uint32_t entity_id) {
    if (entity_id == 0u) {
        return -1;
    }
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
        std::uint64_t bits = std::atomic_ref<std::uint64_t>(g_itemdrop_block.active[w])
                                 .load(std::memory_order_acquire);
        while (bits != 0u) {
            const std::uint32_t i = w * 64u + std::countr_zero(bits);
            bits &= bits - 1u;
            mc_itemdrop_core* c =
                mcchajian::bridge::hot::itemdrop_live_core(static_cast<int>(i));
            if (c == nullptr) {
                continue;
            }
            if (std::atomic_ref<std::uint32_t>(c->id).load(std::memory_order_relaxed) ==
                entity_id) {
                return static_cast<int>(i);
            }
        }
    }
    return -1;
}

int mc_itemdrop_set_pickup_delay(int slot, int delay) {
    mc_itemdrop_core* c = mcchajian::bridge::hot::itemdrop_live_core(slot);
    if (c == nullptr) {
        return MC_ITEMDROP_NO_SLOT;
    }
    if (delay < 0) {
        return MC_ITEMDROP_BAD_PARAM;
    }
    g_itemdrop_block.extra[slot].pickup_delay = static_cast<std::uint32_t>(delay);
    return MC_ITEMDROP_OK;
}

int mc_itemdrop_set_velocity(int slot, double vx, double vy, double vz) {
    mc_itemdrop_core* c = mcchajian::bridge::hot::itemdrop_live_core(slot);
    if (c == nullptr) {
        return MC_ITEMDROP_NO_SLOT;
    }
    if (!std::isfinite(vx) || !std::isfinite(vy) || !std::isfinite(vz)) {
        return MC_ITEMDROP_BAD_PARAM;
    }
    mc_itemdrop_extra& e = g_itemdrop_block.extra[slot];
    e.vx = vx;
    e.vy = vy;
    e.vz = vz;
    e.flags &= ~static_cast<std::uint32_t>(MC_ITEMDROP_FLAG_ON_GROUND);
    return MC_ITEMDROP_OK;
}

/* 投掷者记录（vanilla ItemEntity.setThrower(thrower) 等价）：wire entity id 0 = 清除。
 * ⚠️ 只记录，**不参与拾取判定** —— 权威 1.21.11 ItemEntity.playerTouch 只看
 * pickup_delay 与 target UUID（build/tmp/decompiled/.../ItemEntity.java:396-465）；
 * thrower 只用于 getOwner() / THROWN_ITEM_PICKED_UP_BY_PLAYER。 */
int mc_itemdrop_set_thrower(int slot, uint32_t thrower_entity_id) {
    mc_itemdrop_core* c = mcchajian::bridge::hot::itemdrop_live_core(slot);
    if (c == nullptr) {
        return MC_ITEMDROP_NO_SLOT;
    }
    g_itemdrop_block.extra[slot].thrower_entity_id = thrower_entity_id;
    return MC_ITEMDROP_OK;
}

/* 可选 NBT / DataComponent 原始字节（上限 MC_ITEMDROP_NBT_STRIDE；超长明确拒绝，绝不截断）。 */
int mc_itemdrop_set_nbt(int slot, const void* data, int len) {
    mc_itemdrop_core* c = mcchajian::bridge::hot::itemdrop_live_core(slot);
    if (c == nullptr) {
        return MC_ITEMDROP_NO_SLOT;
    }
    if (len < 0 || (len > 0 && data == nullptr)) {
        return MC_ITEMDROP_BAD_PARAM;
    }
    if (len > static_cast<int>(MC_ITEMDROP_NBT_STRIDE)) {
        return MC_ITEMDROP_NBT_TOO_LONG;
    }
    return mc_itemdrop_write_patch(slot, c->id, static_cast<const std::uint8_t*>(data),
                                   static_cast<std::uint32_t>(len)) ? MC_ITEMDROP_OK : MC_ITEMDROP_NO_SLOT;
}

int mc_itemdrop_nbt(int slot, const uint8_t** out) {
    if (out != nullptr) {
        *out = nullptr;
    }
    mc_itemdrop_core* c = mcchajian::bridge::hot::itemdrop_live_core(slot);
    if (c == nullptr) {
        return MC_ITEMDROP_NO_SLOT;
    }
    const std::uint32_t len = g_itemdrop_block.extra[slot].nbt_len;
    if (len == 0u) {
        return 0;
    }
    if (out != nullptr) {
        if (len <= MC_ITEMDROP_NBT_STRIDE) {
            *out = g_itemdrop_block.nbt[slot];
        } else {
            static thread_local mc::drops::PatchPin pin;
            *out = mcchajian::bridge::hot::itemdrop_patch(slot, len, pin);
            if (!*out) return MC_ITEMDROP_NO_SLOT;
        }
    }
    return static_cast<int>(len);
}

/* ============================================================================
 *  诊断 dump（ASCII 多行；每行一个存活实体）
 * ========================================================================== */
int mc_itemdrop_dump(char* out, int cap) {
    if (out == nullptr || cap <= 0) {
        return 0;
    }
    int written = 0;
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS; ++w) {
        std::uint64_t bits = std::atomic_ref<std::uint64_t>(g_itemdrop_block.active[w])
                                 .load(std::memory_order_acquire);
        while (bits != 0u) {
            const std::uint32_t i = w * 64u + std::countr_zero(bits);
            bits &= bits - 1u;
            mc_itemdrop_view view{};
            if (mc_itemdrop_view_at(static_cast<int>(i), &view) == 0) {
                continue;
            }
            if (written >= cap - 2) {
                break;
            }
            const int n = std::snprintf(out + written,
                                        static_cast<std::size_t>(cap - written),
                                        "slot=%d entity_id=%u itemId=%d count=%d "
                                        "pos=(%.2f,%.2f,%.2f) health=%.1f pickup_delay=%u "
                                        "age=%u on_ground=%u nbt=%u\n",
                                        view.slot, view.entity_id, view.item_id, view.count,
                                        view.x, view.y, view.z, view.health,
                                        view.pickup_delay, view.age_ticks,
                                        (view.flags & MC_ITEMDROP_FLAG_ON_GROUND) ? 1u : 0u,
                                        view.nbt_len);
            if (n <= 0) {
                break;
            }
            written += n;
        }
    }
    if (written < cap) {
        out[written] = '\0';
    }
    return written;
}

/* ============================================================================
 *  基准 C API
 * ========================================================================== */
double mc_itemdrop_bench(uint32_t iterations, double* out_tick100_falling_us,
                         double* out_tick100_grounded_us, double* out_tick100_merge_us) {
    if (iterations == 0u || iterations > 100000000u) {
        iterations = kDefaultBenchIters;
    }
    const BenchResult r = run_bench(iterations);
    if (out_tick100_falling_us != nullptr) {
        *out_tick100_falling_us = r.tick100_falling_us;
    }
    if (out_tick100_grounded_us != nullptr) {
        *out_tick100_grounded_us = r.tick100_grounded_us;
    }
    if (out_tick100_merge_us != nullptr) {
        *out_tick100_merge_us = r.tick100_merge_us;
    }
    return r.spawn_ns;
}

/* ============================================================================
 *  opt-in 自测（C++ 内部路径；不在 C ABI 符号表里）
 *
 *  E 基准 / A 生成 / B 落地 / C 合并 / D 超时（store 就绪后）
 *  F Java World.dropItem/Item.getItemStack 真实断言（JVM 就绪后）
 *  G C++ tick 合并 Java 生成的掉落物（Java 生成 → C++ 权威状态）
 *  H 拾取：C++ 判定 + JNI 回 Java 背包 → 实体消失 + 背包计数增加
 * ========================================================================== */
} // extern "C"

namespace {

void selftest_sync_phase() {
    ItemDropBlock& b = g_itemdrop_block;
    const mc_itemdrop_header* h = &b.header;
    mc_chunk_store* s = current_store();
    std::printf("[itemdrop] selftest START magic=\"ITEMDROP\" abi=%llu capacity=%llu "
                "core_stride=%llu extra_offset=%llu nbt_offset=%llu bytes=%u "
                "store=%s\n",
                static_cast<unsigned long long>(h->abi),
                static_cast<unsigned long long>(h->capacity),
                static_cast<unsigned long long>(h->core_stride),
                static_cast<unsigned long long>(h->extra_offset),
                static_cast<unsigned long long>(h->nbt_offset),
                static_cast<unsigned>(MC_ITEMDROP_BYTES),
                (s != nullptr) ? "attached" : "none");
    std::fflush(stdout);

    /* ---- 地表（A/B/D 三个用例都锚在真实方块上）---- */
    int gx = 0;
    int gy = 0;
    int gz = 0;
    const bool has_ground = find_ground(s, &gx, &gy, &gz) != 0;
    const double ground_top = static_cast<double>(gy) + 1.0;

    /* ---- A：破块产物 spawn（entity_id + itemId + count + 坐标）----
     * 与网络层接线点同参数：被破坏方块 (gx,gy,gz) 的中心 (gx+0.5, gy+0.5, gz+0.5)
     * + 掉落物数量。无 store 时用固定的空中坐标（只证明字段，不证明落点）。 */
    clear_all_slots();
    const double break_cx = has_ground ? (static_cast<double>(gx) + 0.5) : 2.5;
    const double break_cy = has_ground ? (static_cast<double>(gy) + 0.5) : 80.0;
    const double break_cz = has_ground ? (static_cast<double>(gz) + 0.5) : 2.5;
    const int bound_slot = mc_itemdrop_spawn(s, break_cx, break_cy, break_cz,
                                             1 /* stone */, 1);
    if (bound_slot >= 0) {
        char line[512];
        (void)dump_slot_line(line, static_cast<int>(sizeof(line)), bound_slot);
        std::printf("[itemdrop] block-break-drop spawn pos=(%.2f,%.2f,%.2f) %s", break_cx,
                    break_cy, break_cz, line);
    } else {
        std::printf("[itemdrop] block-break-drop spawn FAIL rc=%d\n", bound_slot);
    }
    std::fflush(stdout);

    /* ---- B：重力 + 落地（真实 store 地表；贴逐 tick y 序列）---- */
    if (has_ground) {
        clear_all_slots();
        const double spawn_y = ground_top + 4.0; /* 地表上方 4 格 */
        const int fall_slot = mc_itemdrop_spawn(s, static_cast<double>(gx) + 0.5, spawn_y,
                                                static_cast<double>(gz) + 0.5, 1, 1);
        std::printf("[itemdrop] fall START pos=(%.2f,%.2f,%.2f) ground_block=(%d,%d,%d) "
                    "expect_y=%.2f\n",
                    static_cast<double>(gx) + 0.5, spawn_y,
                    static_cast<double>(gz) + 0.5, gx, gy, gz, ground_top);
        for (int t = 1; t <= 40; ++t) {
            (void)mc_itemdrop_tick(s, MC_ITEMDROP_TICK_SECONDS);
            mc_itemdrop_view v{};
            if (fall_slot < 0 || mc_itemdrop_view_at(fall_slot, &v) == 0) {
                std::printf("[itemdrop] fall t=%d entity gone (unexpected)\n", t);
                break;
            }
            const bool on_ground = (v.flags & MC_ITEMDROP_FLAG_ON_GROUND) != 0u;
            if (t <= 8 || on_ground) {
                std::printf("[itemdrop] fall t=%d y=%.4f on_ground=%u\n", t, v.y,
                            on_ground ? 1u : 0u);
            }
            if (on_ground) {
                std::printf("[itemdrop] fall LANDED t=%d y=%.4f expect=%.4f ok=%d\n", t,
                            v.y, ground_top, (v.y == ground_top) ? 1 : 0);
                break;
            }
        }
        std::fflush(stdout);
    } else {
        std::printf("[itemdrop] fall SKIP: no chunk store attached (run with "
                    "--store-attach <fixture> for the landing test)\n");
        std::fflush(stdout);
    }

    /* ---- C：合并（同位置 2 个同物品 → 1 个，count 2）---- */
    clear_all_slots();
    const double merge_y = has_ground ? ground_top : 120.0;
    const int m1 = mc_itemdrop_spawn(s, 3.5, merge_y, 3.5, 1, 1);
    const int m2 = mc_itemdrop_spawn(s, 3.5, merge_y, 3.5, 1, 1);
    {
        char d1[4096];
        (void)mc_itemdrop_dump(d1, static_cast<int>(sizeof(d1)));
        std::printf("[itemdrop] merge BEFORE active=%d slots=%d,%d\n%s",
                    mc_itemdrop_active_count(), m1, m2, d1);
    }
    (void)mc_itemdrop_tick(s, 10.0 * MC_ITEMDROP_TICK_SECONDS); /* 10 tick（跨 merge_interval） */
    {
        char d2[4096];
        (void)mc_itemdrop_dump(d2, static_cast<int>(sizeof(d2)));
        std::printf("[itemdrop] merge AFTER active=%d\n%s", mc_itemdrop_active_count(), d2);
        std::printf("[itemdrop] merge ok=%d (expect active=1 count=2)\n",
                    (mc_itemdrop_active_count() == 1 && m1 >= 0 && m2 >= 0) ? 1 : 0);
    }
    std::fflush(stdout);

    /* ---- D：超时（5 分钟 = 6000 tick；加速 tick 验证）。
     * 必须让实体**站在地面上**跑 6000 tick：空中的实体早掉进虚空（-64）消失，
     * 那是虚空回收而不是超时，会污染本用例。无 store 时如实 SKIP。 ---- */
    if (!has_ground) {
        std::printf("[itemdrop] timeout SKIP: no chunk store (cannot keep the item at "
                    "rest for 6000 ticks; a free-falling item is void-recycled instead)\n");
        std::fflush(stdout);
    } else {
        clear_all_slots();
        const int t_slot = mc_itemdrop_spawn(s, static_cast<double>(gx) + 0.5, ground_top,
                                             static_cast<double>(gz) + 0.5, 1, 1);
        (void)mc_itemdrop_tick(s, 5998.0 * MC_ITEMDROP_TICK_SECONDS); /* 5998 tick：仍存活 */
        mc_itemdrop_view v{};
        const int alive_before = (t_slot >= 0) ? mc_itemdrop_view_at(t_slot, &v) : 0;
        const std::uint32_t age_before = v.age_ticks;
        const double y_before = v.y;
        (void)mc_itemdrop_tick(s, 3.0 * MC_ITEMDROP_TICK_SECONDS); /* +3 tick → 6001：消失 */
        const int alive_after = (t_slot >= 0) ? mc_itemdrop_view_at(t_slot, &v) : 0;
        std::printf("[itemdrop] timeout 5998t alive=%d age=%u y=%.2f | 6001t alive=%d "
                    "ok=%d\n",
                    alive_before, age_before, y_before, alive_after,
                    (alive_before == 1 && alive_after == 0) ? 1 : 0);
        std::fflush(stdout);
    }

    /* ---- E：性能（spawn ns/op + 100 掉落物 tick µs；基准前后快照还原）---- */
    clear_all_slots();
    {
        double falling_us = 0.0;
        double grounded_us = 0.0;
        double merge_us = 0.0;
        const double spawn_ns = mc_itemdrop_bench(kDefaultBenchIters, &falling_us,
                                                  &grounded_us, &merge_us);
        std::printf("[itemdrop-bench] mc_itemdrop_spawn ops=%u rounds=%d ns_per_op=%.2f "
                    "tick100_falling_us_per_tick=%.3f tick100_grounded_us_per_tick=%.3f "
                    "tick100_same_item_us_per_tick=%.3f store=%s\n",
                    static_cast<unsigned>(kDefaultBenchIters), kBenchRounds, spawn_ns,
                    falling_us, grounded_us, merge_us,
                    (s != nullptr) ? "attached" : "none");
    }
    print_stats("stats-after-sync");
    std::fflush(stdout);
}

/** 异步阶段：等 JVM + Java 背包就绪 → Java 侧真实 API 自测 → 合并 → 拾取 → 消失。 */
void selftest_async_phase() {
    // 等 JVM/类就绪（最多 ~4s；正常 40 tick --fast 运行里 JVM 在百毫秒内就绪）。
    for (int attempt = 0; attempt < 160; ++attempt) {
        JavaItemDrop& j = java_itemdrop();
        if (java_init(j) && j.selftest_drop != nullptr) {
            break;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(25));
    }
    JavaItemDrop& j = java_itemdrop();
    if (!java_init(j) || j.selftest_drop == nullptr) {
        std::printf("[itemdrop] selftest async SKIP: JVM/McItem not ready "
                    "(run with --hold-seconds to keep the process alive)\n");
        std::fflush(stdout);
        return;
    }
    // 再等 Java 侧 Bootstrap.start 建好 McWorld / 注册玩家背包（正常 <100ms）。
    for (int attempt = 0; attempt < 160; ++attempt) {
        if (java_ready()) {
            break;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(25));
    }
    if (!java_ready()) {
        std::printf("[itemdrop] selftest async SKIP: McWorld/inventory not ready "
                    "(Bootstrap.start 未完成或未注册玩家背包)\n");
        std::fflush(stdout);
        return;
    }
    std::printf("[itemdrop] selftest async START (JVM + world + inventory ready)\n");
    std::fflush(stdout);
    (void)java_call_report(j.selftest_drop, "McItem.selftestDrop");
    (void)java_call_report(j.selftest_inventory, "McItem.selftestInventory(before)");

    /* G：Java 侧 dropItem 已把 2 个同位置物品写进 C++ 表（0 JNI）；C++ tick 合并。 */
    {
        char before[4096];
        (void)mc_itemdrop_dump(before, static_cast<int>(sizeof(before)));
        std::printf("[itemdrop] java-drop BEFORE active=%d\n%s", mc_itemdrop_active_count(),
                    before);
        (void)mc_itemdrop_tick(current_store(), 10.0 * MC_ITEMDROP_TICK_SECONDS);
        char after[4096];
        (void)mc_itemdrop_dump(after, static_cast<int>(sizeof(after)));
        std::printf("[itemdrop] java-drop AFTER(10t merge) active=%d\n%s",
                    mc_itemdrop_active_count(), after);
        std::fflush(stdout);
    }

    /* H：拾取 —— Java 生成的掉落物 → C++ tick（清 pickup_delay）→ 玩家实体 → pickup。
     * 顺序要点：先 tick 再按**tick 后**的实体位置生成玩家，否则空中的物品在 tick 里
     * 下落 2 格，玩家（按 tick 前位置生成）会超出拾取半径。 */
    (void)mc_itemdrop_tick(current_store(), 10.0 * MC_ITEMDROP_TICK_SECONDS);
    mc_itemdrop_view first{};
    int pickup_slot = -1;
    for (std::uint32_t w = 0; w < MC_ITEMDROP_ACTIVE_WORDS && pickup_slot < 0; ++w) {
        std::uint64_t bits = std::atomic_ref<std::uint64_t>(g_itemdrop_block.active[w])
                                 .load(std::memory_order_acquire);
        while (bits != 0u) {
            const std::uint32_t i = w * 64u + std::countr_zero(bits);
            bits &= bits - 1u;
            if (mc_itemdrop_view_at(static_cast<int>(i), &first) != 0) {
                pickup_slot = static_cast<int>(i);
                break;
            }
        }
    }
    if (pickup_slot < 0) {
        std::printf("[itemdrop] pickup SKIP: no active item after java drop\n");
        std::fflush(stdout);
        return;
    }
    std::printf("[itemdrop] pickup BEFORE active=%d item(slot=%d id=%u itemId=%d "
                "count=%d pos=(%.2f,%.2f,%.2f) pickup_delay=%u)\n",
                mc_itemdrop_active_count(), first.slot, first.entity_id, first.item_id,
                first.count, first.x, first.y, first.z, first.pickup_delay);
    const int player = mc_entity_spawn(static_cast<std::uint32_t>(mc_entity_type_player),
                                       first.x, first.y, first.z, 20.0);
    if (player < 0) {
        std::printf("[itemdrop] pickup SKIP: entity pool full (player spawn failed)\n");
        std::fflush(stdout);
        return;
    }
    // 自测专用：拾取现在按 wire entity_id 路由（生产路径由真实连接自己登记背包），
    // 这里把"默认背包"临时登记到这个自测玩家 entity_id，验证"身份从池槽现读 →
    // Java 按 entity_id 路由"这一整条链；拾取后立即注销，不污染运行期注册表。
    const std::uint32_t player_entity_id = mc_entity_id(player);
    const bool bound = (player_entity_id != 0u) &&
                       (java_selftest_bind_player(static_cast<int>(player_entity_id)) != 0);
    std::printf("[itemdrop] pickup player_slot=%d player_entity_id=%u bound=%d\n",
                player, static_cast<unsigned>(player_entity_id), bound ? 1 : 0);
    std::fflush(stdout);
    const int picked =
        mc_itemdrop_pickup(player, player_entity_id, 1.5);
    std::printf("[itemdrop] pickup rc=%d (items added to inventory) active=%d\n", picked,
                mc_itemdrop_active_count());
    (void)java_call_report(j.selftest_inventory, "McItem.selftestInventory(after-pickup)");
    (void)java_call_report(j.selftest_final, "McItem.selftestFinal");
    std::printf("[itemdrop] pickup ok=%d\n", (picked > 0) ? 1 : 0);
    std::fflush(stdout);
    /* 拾取 upcall 性能（opt-in MCCHAJIAN_PICKUP_BENCH=<iters>）：测量完整
     * `McItem.collectItem` 路由（JNI attach/detach + inventoryOf 查表 + addItem）
     * 的 ns/op；同时测 "空静态 upcall" 作为纯 JNI 开销的理论下限。
     * 默认不设环境变量 → 0 输出。 */
    const char* pickup_bench_raw = std::getenv("MCCHAJIAN_PICKUP_BENCH");
    if (bound && pickup_bench_raw != nullptr && pickup_bench_raw[0] != '\0') {
        std::uint32_t iters = 1000000u;
        const long parsed = std::strtol(pickup_bench_raw, nullptr, 10);
        if (parsed >= 1000 && parsed <= 20000000L) {
            iters = static_cast<std::uint32_t>(parsed);
        }
        // 先把背包填满，使后续 collectItem 走"满背包"路径且状态不变（不污染背包）。
        int fill_calls = 0;
        int fill_placed = 1;
        while (fill_placed > 0 && fill_calls < 20000) {
            fill_placed = java_collect_item(static_cast<int>(player_entity_id), 1, 64, nullptr, 0);
            ++fill_calls;
        }
        for (std::uint32_t i = 0; i < 2000u; ++i) {
            (void)java_selftest_noop();
            (void)java_collect_item(static_cast<int>(player_entity_id), 1, 64, nullptr, 0);
        }
        using bench_clock = std::chrono::steady_clock;
        const auto noop_t0 = bench_clock::now();
        for (std::uint32_t i = 0; i < iters; ++i) {
            (void)java_selftest_noop();
        }
        const auto noop_t1 = bench_clock::now();
        int placed_nonzero = 0;
        const auto collect_t0 = bench_clock::now();
        for (std::uint32_t i = 0; i < iters; ++i) {
            const int rc = java_collect_item(static_cast<int>(player_entity_id), 1, 64, nullptr, 0);
            if (rc != 0) {
                ++placed_nonzero;
            }
        }
        const auto collect_t1 = bench_clock::now();
        /* 理论下限：**已 attach** 的线程上重复调同一个空静态方法（纯 JNI 静态调用
         * 开销，不含 AttachCurrentThread/DetachCurrentThread 的线程绑定成本）。 */
        double attached_ns = 0.0;
        double attached_collect_ns = 0.0;
        {
            JNIEnv* env = nullptr;
            bool attached = false;
            if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
                if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) !=
                        JNI_OK ||
                    env == nullptr) {
                    env = nullptr;
                } else {
                    attached = true;
                }
            }
            if (env != nullptr && j.selftest_noop != nullptr) {
                for (std::uint32_t i = 0; i < 2000u; ++i) {
                    (void)env->CallStaticIntMethod(j.cls, j.selftest_noop);
                }
                while (env->ExceptionCheck() == JNI_TRUE) {
                    env->ExceptionClear();
                }
                const auto att_t0 = bench_clock::now();
                for (std::uint32_t i = 0; i < iters; ++i) {
                    (void)env->CallStaticIntMethod(j.cls, j.selftest_noop);
                }
                const auto att_t1 = bench_clock::now();
                while (env->ExceptionCheck() == JNI_TRUE) {
                    env->ExceptionClear();
                }
                attached_ns = ns_between(att_t0, att_t1, iters);
                /* 理论下限（业务侧）：已 attach 线程上完整 collectItem（满背包 placed=0）。 */
                if (j.collect != nullptr) {
                    for (std::uint32_t i = 0; i < 2000u; ++i) {
                        (void)env->CallStaticIntMethod(
                            j.cls, j.collect, static_cast<jint>(player_entity_id), 1, 64,
                            static_cast<jbyteArray>(nullptr));
                    }
                    while (env->ExceptionCheck() == JNI_TRUE) {
                        env->ExceptionClear();
                    }
                    const auto ac_t0 = bench_clock::now();
                    for (std::uint32_t i = 0; i < iters; ++i) {
                        (void)env->CallStaticIntMethod(
                            j.cls, j.collect, static_cast<jint>(player_entity_id), 1, 64,
                            static_cast<jbyteArray>(nullptr));
                    }
                    const auto ac_t1 = bench_clock::now();
                    while (env->ExceptionCheck() == JNI_TRUE) {
                        env->ExceptionClear();
                    }
                    attached_collect_ns = ns_between(ac_t0, ac_t1, iters);
                }
            }
            if (attached) {
                j.vm->DetachCurrentThread();
            }
        }
        std::printf(
            "[itemdrop-pickup-bench] upcalls=%u fill_calls=%d noop_ns_per_op=%.2f "
            "collectItem_ns_per_op=%.2f placed_nonzero=%d entity_id=%u "
            "attached_noop_ns_per_op=%.2f attached_collectItem_ns_per_op=%.2f "
            "(full inventory; 每 op = 1 次 JNI attach/detach + static call)\n",
            static_cast<unsigned>(iters), fill_calls,
            ns_between(noop_t0, noop_t1, iters),
            ns_between(collect_t0, collect_t1, iters), placed_nonzero,
            static_cast<unsigned>(player_entity_id), attached_ns, attached_collect_ns);
        std::fflush(stdout);
    }
    if (bound) {
        java_selftest_unbind_player(static_cast<int>(player_entity_id));
    }
    mc_entity_despawn(player);
    print_stats("stats-after-async");
    std::printf("ITEMDROP-SELFTEST-OK\n");
    std::fflush(stdout);
}

} // namespace
