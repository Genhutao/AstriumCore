// ============================================================================
//  JVM 宿主封装 —— 负责创建 JVM、绑定 JNI 原生方法、调用 Java 侧 Bootstrap。
//
//  设计约束：
//   * 所有 JNI 调用返回错误码/布尔，不在 JNI 边界抛 C++ 异常。
//   * 只在构造它的线程（宿主主线程）上使用；生命周期短、进程内唯一。
// ============================================================================
#pragma once

#include <jni.h>

#include <cstdint>
#include <string>

// 世界时间状态机（定义在 native/src/world/worldtime.h）。这里只做前置声明，
// JVM 宿主头不反向依赖世界模块；指针由 main.cpp 经 set_host_worldtime() 交进来。
struct mc_worldtime;
// P1-12：区块池（定义在 native/src/bridge/store.h）。同样只前置声明。
struct mc_chunk_store;

namespace mcchajian::host {

// Plugins can request that the host leave its tick loop and run normal cleanup.
bool shutdown_requested() noexcept;

// ----------------------------------------------------------------------------
//  AppCDS（Application Class Data Sharing）启动优化
//
//  为什么需要 jar 布局：HotSpot 的 CDS 只归档 JAR/module 里的类；目录 classpath
//  里的类会被跳过（dynamic dump 遇到**已被使用**的非空目录甚至直接失败：
//  “Cannot have non-empty directory in paths”）。因此构建期把两个 class 目录
//  jar 化，用 jar 布局生成 dynamic 归档；运行期严格校验通过后改用 jar 布局 +
//  归档。任一校验不通过（归档缺失/损坏/classpath 变了/java 源码比归档新）都
//  回退到目录 classpath —— 与无 CDS 行为逐字一致，只多一行 stderr 说明。
//
//  产物（构建产物，不入库）：<exe_dir>/../cds/<preset>/
//    rt.jar / demo.jar   —— 两个 class 目录的 jar 化副本
//    app.jsa             —— dynamic CDS 归档（-XX:ArchiveClassesAtExit 生成）
//    app.meta            —— 元数据（cwd/classpath/目录时间戳/每个 classpath 项 stat）
// ----------------------------------------------------------------------------
struct CdsOptions {
    // 使用归档：追加 -XX:SharedArchiveFile=<archive_path>。
    bool use_archive = false;
    // 生成归档（构建期 dump 模式）：追加 -XX:ArchiveClassesAtExit=<archive_path>。
    bool dump_archive = false;
    // 诊断：追加 -Xlog:cds=info:file=<log_path>（默认改用 -Xlog:cds=off 抑制
    // JVM 的 cds warning 打到 stdout，保证默认 stdout 逐字不变）。
    bool jvm_log = false;
    std::string archive_path;
    std::string log_path;
};

// 一次启动的 CDS 规划结果（正常模式：要么启用归档、要么回退并给出原因）。
struct CdsPlan {
    CdsOptions options;
    std::string classpath;     // 最终交给 JVM 的 classpath
    std::string message;       // 需要写到 stderr 的一行（空 = 不打印）
    // dump 模式：归档先在 options.archive_path 生成，成功后原子发布到
    // archive_final，并写入 meta_path（内容为 meta_text）。
    std::string archive_final;
    std::string meta_path;
    std::string meta_text;
};

// 当前进程是否处于 CDS dump 模式（构建期由 build-native.ps1 设置
// MCCHAJIAN_CDS_DUMP=1）。dump 模式跑一次正常启动、在 DestroyJavaVM 时生成归档。
bool cds_dump_requested() noexcept;

// dump 模式前置检查：java class 必须比源码新（否则归档会包含过期类），jar 必须存在。
// 返回 false 时 message 说明跳过原因；构建脚本只记日志，不阻断构建/启动。
bool cds_dump_preflight(std::string& message);

// 启动规划（正常模式做完整校验；dump 模式强制 jar 布局并预生成 meta）。
//   base_classpath      默认目录布局的 base（java/rt/build/classes;java/demo/build/classes）
//   runtime_classpath   base + 依赖 jar 的完整 classpath
//   custom_classpath    显式 --classes（此时 classpath 与归档无关，跳过 CDS）
//   classpath_extended  模组/影子能力改写了 classpath（同上跳过）
CdsPlan plan_cds(const std::string& base_classpath,
                 const std::string& runtime_classpath,
                 bool custom_classpath,
                 bool classpath_extended,
                 bool dump_mode,
                 bool probe);

// dump 模式收尾（DestroyJavaVM 之后调用）：原子发布归档 + 写 meta。
void cds_dump_finalize(const CdsPlan& plan) noexcept;

// ----------------------------------------------------------------------------
//  世界时间 JNI 接线（NativeBridge.worldtime* 的实现前提）
//
//  mc_worldtime 是宿主 tick 线程独占的单写者状态机（native/src/world/worldtime.h）。
//  main.cpp 在世界时间初始化后、bind_bridge 之前调用本函数把指针交给 JVM 宿主；
//  调用线程被记为 **tick 线程**，6 个 worldtime JNI 入口据此拒绝其它线程的越界调用
//  （抛 IllegalStateException，不产生数据竞争）。
//
//  未调用时 NativeBridge.worldtime* 抛 IllegalStateException（绝不返回编造时间）。
//  只允许在 tick 线程调用；重复调用以最后一次为准（线程身份同步更新）。
// ----------------------------------------------------------------------------
void set_host_worldtime(struct mc_worldtime* world_time) noexcept;

// ----------------------------------------------------------------------------
//  世界群系 / 光照 JNI 接线（P1-12；NativeBridge.worldBiome* / world*LightAt）
//
//  数据源 = store（方块/群系侧表）+ mc_attrs_biome()（bridge/attrs.cpp）+
//  mc_light_compute()（world/light.cpp 的 BFS 光照引擎）。main.cpp 在 store 装载、
//  mc_attrs_load 之后、bind_bridge 之前调用本函数把数据源交给 JVM 宿主：
//    store      已装载的区块池（nullptr = 无数据源，JNI 一律抛 IllegalStateException）
//    region_dir 光照引擎读存档的 region 目录（空串 = 不读存档，只按 store 重算）
//
//  调用线程被记为 **tick 线程**；所有 worldData JNI 入口据此拒绝其它线程
//  （抛 IllegalStateException，不产生数据竞争）。重复调用以最后一次为准。
// ----------------------------------------------------------------------------
void set_host_world_data(struct mc_chunk_store* store, const char* region_dir) noexcept;

// 方块写入后的光照缓存失效（tick 边界调用）：缓存里的逐区块 BFS 结果基于已提交
// 方块状态，写入后必须失效，否则下一次查询会返回写入前的光照（陈旧值）。
// 未接线/非 tick 线程调用是安全的空操作（只清缓存指针，不加锁）。
void host_world_invalidate_light() noexcept;

// 释放世界数据通道持有的逐区块光照缓存（main.cpp 的统一清理路径调用；幂等）。
void release_host_world_data() noexcept;

class JvmHost {
public:
    JvmHost() = default;
    ~JvmHost();

    JvmHost(const JvmHost&) = delete;
    JvmHost& operator=(const JvmHost&) = delete;

    // 创建 JVM（含 classpath / plugin.class / CDS 选项）。失败时 error 带原因，返回 false。
    bool create(const std::string& classpath, const CdsOptions& cds, std::string& error);

    // 找到 com.mcchajian.rt.NativeBridge 并用 RegisterNatives 绑定。
    bool bind_bridge(std::string& error);
    // 影子内存 native 绑定：把 gen_nms.shadow.ShadowMemory 的 7 个 native 方法
    // RegisterNatives 到本进程的 mc_shadow_* C API（宿主权威，Java 侧不需要 System.load）。
    //
    // 兼容层懒加载：只有 shadow_requested==true（请求了模组能力 / 显式指定
    // MCCHAJIAN_SHADOW_CLASSES）时才探测类并绑定；未请求时<b>不探测、不绑定、零日志</b>。
    // 请求了但影子类不在 classpath 上时返回 true 并打印一条日志（不阻断宿主启动）。
    bool bind_shadow(bool shadow_requested, std::string& error);

    // 找到 com.mcchajian.rt.Bootstrap 并调用 start(J)V。
    bool start(std::uint64_t base_address, bool prepare_network_dispatch, std::string& error);

    // 每 tick upcall Bootstrap.onTick(J)V。Java 抛异常时返回 false。
    bool tick(std::uint64_t tick_index, std::string& error);

    // The clock calls into Java only when a natural weather transition is due.
    void advance_worldtime(struct mc_worldtime* clock) noexcept;

    // P1-12：世界 API 自检（--world-probe）。调用 Java 侧
    // com.mcchajian.rt.bukkit.McWorld.worldApiSelfTest() 一次（tick 线程上）；
    // 自检输出由 Java 侧打印（真实值/一致性/ns/op/线程约束）。失败返回 false 并写 error。
    bool run_world_api_probe(std::string& error);

    // 收尾调用 Bootstrap.shutdown()V，异常被清除并忽略。
    void finish_player_events() noexcept;
    void shutdown() noexcept;

    // DestroyJavaVM（释放全局引用后再销毁）。
    void destroy() noexcept;

    // 当前线程是否有挂起异常。
    bool has_pending_exception() noexcept;

    // Describe + Clear 挂起异常（打印栈到 stderr）。
    void describe_and_clear_exception() noexcept;

private:
    bool check_exception(const char* context, std::string& error);

    JavaVM* vm_ = nullptr;
    JNIEnv* env_ = nullptr;

    jclass bootstrap_class_ = nullptr;
    jmethodID start_method_ = nullptr;
    jmethodID on_tick_method_ = nullptr;
    jmethodID managed_placement_method_ = nullptr;
    jmethodID managed_ready_method_ = nullptr;
    jmethodID managed_break_method_ = nullptr;
    jmethodID after_managed_break_method_ = nullptr;
    jmethodID shutdown_method_ = nullptr;
};

} // namespace mcchajian::host
