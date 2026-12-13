// ============================================================================
//  共享内存布局清单 + 自动尺寸模型（B1）
//
//  目的：把进程内各共享内存区域（桥、世界块、store 视图、命令环、事件环、
//        实体池、注册表镜像）登记成一份**运行时可读**的清单，供宿主 / 插件 /
//        外部诊断工具在任意时刻查询"谁在哪儿、占多少字节"。
//
//  设计：**拉取式注册**（pull-based registration）。本模块不持有任何区域的
//        所有权，也不修改任何拥有者文件；由 mc_layout_register_all() 逐项调用
//        既有公开访问器把描述"抄"进清单。故清单永远是**快照语义**：区域在
//        调用之后被销毁/迁移时需重新 register_all()（幂等，同 kind 覆盖）。
//
//  并发：清单在进程内稳定（懒分配、永不释放），register/find/each 为普通
//        非原子读写，约定只在宿主单线程（tick / 初始化）调用。
//
//  ABI：magic/abi 冻结；areas[] 定长 64，结构体大小 8*4 + 64*32 = 2080 B。
// ============================================================================
#pragma once

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// "MCLAYOUT"（小端内存序即字节 'T' 'U' 'O' 'Y' 'A' 'L' 'C' 'M'）
#define MC_LAYOUT_MAGIC ((uint64_t)0x4D434C41594F5554ull)
#define MC_LAYOUT_ABI   ((uint64_t)1ull)

// areas[] 定长上限（与 Java / 诊断工具的读取契约一致，勿改）
#define MC_LAYOUT_MAX_AREAS 64u

// 区域种类。kind 在清单内**唯一**：同 kind 重复 register 覆盖旧值（幂等）。
enum {
    MC_LA_BRIDGE       = 1, // 整个桥区（含头 + 命令环 + 事件环 + 世界块）
    MC_LA_WORLD        = 2, // 世界块 v1（桥区内偏移 reserved[0] 处的子区域）
    MC_LA_VIEW         = 3, // store v2 段指针表视图
    MC_LA_CMDRING      = 4, // store 写通知环（Java 直写、C++ drain，64+cap*32 B）
    MC_LA_EVENTRING    = 5, // 桥事件环（桥区内子区域，ev_cap*32 B）
    MC_LA_ENTITY       = 6, // 实体池（cap*48 B）
    MC_LA_REGTABLE     = 7, // stateId -> blockIndex u16 表
    MC_LA_DEFAULTSTATE = 8  // blockIndex -> default stateId u16 表
    // 9..MC_LAYOUT_MAX_AREAS 预留给后续区域（清单结构不因此改变）
};

// 一条区域描述。
//   base     ：区域在**本进程**的虚拟地址（不是 Java 可见的共享内存偏移）
//   bytes    ：区域字节数
//   capacity ：区域的"容量"语义随 kind 而定：
//              BRIDGE = 命令环容量；WORLD = overlay 容量；VIEW = chunk 数；
//              CMDRING = 记录条数；EVENTRING = 事件条数；ENTITY = 槽数；
//              REGTABLE / DEFAULTSTATE = 表项数。
typedef struct mc_layout_area {
    uint64_t kind;
    uint64_t base;
    uint64_t bytes;
    uint64_t capacity;
} mc_layout_area;

// 布局清单（进程内单例，64 B 对齐）。
//   total_bytes：所有已登记区域的**地址区间并集**字节数（重叠子区域只计一次，
//                例如 BRIDGE 内的 WORLD / EVENTRING 不重复计数）。
typedef struct mc_layout_manifest {
    uint64_t       magic;      // == MC_LAYOUT_MAGIC
    uint64_t       abi;        // == MC_LAYOUT_ABI
    uint64_t       total_bytes;
    uint64_t       area_count; // 已登记区域数（<= MC_LAYOUT_MAX_AREAS）
    mc_layout_area areas[MC_LAYOUT_MAX_AREAS];
} mc_layout_manifest;

// 取清单（懒分配：VirtualAlloc / mmap，64 B 对齐，进程内稳定，永不释放）。
// 分配失败返回 nullptr（之后每次调用都会重试）。
mc_layout_manifest* mc_layout(void);

// 登记 / 覆盖一条区域。kind 越界或清单已满返回 0；成功返回 1。
// 幂等：同 kind 已存在时**就地覆盖** base/bytes/capacity，不新增条目。
int mc_layout_register(uint32_t kind, uint64_t base, uint64_t bytes, uint64_t capacity);

// R3（B2）：撤销一条区域（区域被 destroy / 迁移后清单不得继续持有陈旧 base/bytes）。
// 返回 1 = 找到并移除；0 = 未找到 / 清单不可用。移除后 area_count 递减（保持登记顺序）。
int mc_layout_unregister(uint32_t kind);

// R3（B2）：区域重建后的清单重注册入口（桥 destroy / store 视图重建后调用）。
//   1) 当前无桥 -> 撤销 BRIDGE / WORLD / EVENTRING 陈旧条目；
//   2) 当前无 v2 视图 -> 撤销 VIEW 陈旧条目；
//   3) 拉取式重注册所有仍存在的区域（幂等覆盖）并发布。
void mc_layout_reregister_after_rebuild(void);

// 重新计算 total_bytes，并校验 / 必要时自愈 magic 与 abi。
// 返回 1：发布成功且 magic/abi 原本就正确；
// 返回 0：清单内存不可用（未分配）或发布时发现 magic/abi 损坏（已就地修复）。
int mc_layout_publish(void);

// 按 kind 查找（首个匹配）；未登记返回 nullptr。返回的指针在进程内稳定。
const mc_layout_area* mc_layout_find(uint32_t kind);

// 已登记区域数（清单不可用时返回 0）。
uint64_t mc_layout_each(void);

// 把清单格式化成一整段多行文本（调用方负责打印）。返回**不含结尾 NUL** 的
// 字符数：即使 out 空间不足，返回值仍是完整文本长度（同 snprintf 语义）。
// out == nullptr 或 cap == 0 时只计算长度、不写内存。
uint64_t mc_layout_format(char* out, uint64_t cap);

// 从既有公开访问器拉取全部区域描述并发布（幂等；内部会调 mc_layout_publish）。
// 只读：除"首次调用 store 写通知环访问器可能触发其懒分配"外无副作用。
void mc_layout_register_all(void);

// ----------------------------------------------------------------------------
//  自动尺寸模型（纯函数，无 I/O、无全局状态，可单测）
// ----------------------------------------------------------------------------
typedef struct mc_shm_input {
    uint32_t store_area;          // 装载区块范围边长（area×area 区块）
    uint32_t players;             // 预期玩家数（决定命令/实体容量）
    uint32_t cmd_cap_override;    // 0 = 自动；非 0 = 指定命令环容量（非 2 幂则向上取整 + warn）
    uint32_t event_cap_override;  // 0 = 自动；同上（事件环）
    uint32_t entity_cap_override; // 0 = 自动；同上（实体池槽数）
    uint64_t max_mb;              // 允许的最大共享内存 MiB；0 视为默认 2048
} mc_shm_input;

typedef struct mc_shm_plan {
    uint64_t area_bytes[9]; // 下标 = MC_LA_*（0 号未用，恒 0）
    uint64_t total_bytes;   // 各项之和（保守估计，含父子区域重复计数的部分）
    int      ok;            // 1 = 可接受；0 = 超限 / 输入非法（见 err）
    char     warn[1024];    // 非致命的取整 / 默认值提示（可能多段）
    char     err[256];      // ok=0 时的原因（超了多少、建议 max_mb）
} mc_shm_plan;

// 计算自动尺寸方案。返回 1 = ok，0 = 已生成但不可用（ok=0），-1 = 参数非法。
int mc_shm_make_plan(const mc_shm_input* in, mc_shm_plan* out);

#ifdef __cplusplus
}
#endif
