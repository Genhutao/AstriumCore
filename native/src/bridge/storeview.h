// ============================================================================
//  Store 视图镜像（冻结接口；实现由 native/src/bridge/storeview.cpp 提供）
//  契约：docs/contracts/store-view-v1.md
// ============================================================================
#pragma once

#include <cstdint>

struct mc_chunk_store;

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_store_view_stats {
    uint64_t chunks;
    uint64_t bytes;
    char     error[256];
} mc_store_view_stats;

// 摊平已装载区块为 Java 可直读的镜像；成功返回镜像 base（64B 对齐），失败返回 nullptr
void* mc_store_view_build(struct mc_chunk_store* s, int cx0, int cz0, int cx1, int cz1,
                          mc_store_view_stats* out);

// v2（契约 store-view-v2）：段指针表，零副本；abi=2。失败返回 nullptr 并填 out->error。
void* mc_store_view_build_ptr(struct mc_chunk_store* s, int cx0, int cz0, int cx1, int cz1,
                              mc_store_view_stats* out);

// v2 生命周期辅助：宿主在 build_ptr 成功后登记当前视图基址（nullptr = 未启用）。
// 指针表是 build 时快照，store 按需分配新段后必须 refresh 才能让 Java 读到新段。
void mc_store_view_set_current_ptr(void* base);

// Caller owns each successful build/build_ptr allocation. Release only at a
// quiescent boundary after detaching and dropping all Java references. Returns
// 1 on success, 0 for current, unknown or reader-pinned views.
int mc_store_view_release(void* base);

// 就用当前已登记的 v2 视图，读头字段就地重填全部 chunk×24 段指针槽位（含按需新分配的
// 段）；原地写、不重新分配。未启用 / s 为空 / 头非法时空操作。
void mc_store_view_refresh_ptrs(struct mc_chunk_store* s);
// 只刷新单个 (cx,cz,section) 槽位 —— commit 逐条调用，避免整表 O(chunks*24) 重写
void mc_store_view_refresh_slot(struct mc_chunk_store* s, int cx, int cz, int section);

// ---------------------------------------------------------------- B1：布局清单只读访问器
// 只读、无副作用：当前已登记的 v2 段指针表基址（未挂载 / 未启用 -> nullptr）。
void*    mc_store_view_ptr(void);
// 该 v2 视图占用的总字节数（头 128 B + chunk table + 指针区）；未挂载 / 非 v2 -> 0。
uint64_t mc_store_view_bytes(void);

// ============================================================================
//  R3（P0，修审查 B1/B2）：指针表代际 / epoch 回收协议
//
//  问题：v2 指针表是 build 快照；store_clear()/卸载 delete[] 段后，表里仍是旧 VA
//        -> Java 直读悬垂指针（多线程 tick 必崩）。v2 槽位保持 8 B（u64 ptr），
//        代际改用**表级 epoch**（头 +56 之后保留区 +64），故 abi 仍 = 2、
//        mc_store_view_bytes()/MCLAYOUT VIEW 数值不变（16 区块仍 3,328 B）。
//
//  协议（读者乐观读）：
//      do { e1 = epoch_acquire(); p = ptr_acquire(); e2 = epoch_acquire(); }
//      while (e1 != e2 || e1 == 0);
//  写者顺序：先改指针（release）再 epoch++（release）；失效则先把槽清 0 再 epoch++。
//  真正的 UAF 防护 = retire 列表 + 读者 epoch 发布（QSBR 式）：
//    - 段释放不立刻 delete[]，先进 retire 列表 {ptr, retire_epoch}；
//    - 读者进入读区时调用 mc_store_view_reader_enter() 发布当前 epoch；
//    - 回收条件：全局 epoch 已越过 /**宽限期**（>= retire_epoch+2，覆盖 Java 读者
//      无槽位发布时的 tick 边界宽限）且所有 active 读者发布的 epoch > retire_epoch。
//
//  契约（宿主）：store_clear()/卸载 / 视图重建只允许发生在 tick 边界（Java 无读在飞），
//  且每 tick（或每次 cmd ring drain）调用 mc_store_view_epoch_bump() 推进代际。
// ============================================================================

// 推进全局代际（tick / drain 边界）并把新 epoch 写进当前视图头；随后尝试回收。
void mc_store_view_epoch_bump(void);
// 当前全局代际（>= 1）。
uint64_t mc_store_view_epoch(void);

// C++ 读者读区进入 / 离开（QSBR）。返回槽位下标（>= 0），失败 -1。
// 同线程配对，可嵌套。最外层 leave 后槽位即可复用。-1 表示全部槽位繁忙。
int  mc_store_view_reader_enter(void);
void mc_store_view_reader_leave(int slot);

// 释放前失效：把当前 v2 视图的全部指针槽清零并 epoch++（**不**释放段本身）。
// store_clear()/store_destroy() 在释放段之前必须先调用本函数。
void mc_store_view_invalidate_all(struct mc_chunk_store* s);

// 段退役：把 store 段指针放进 retire 列表（不立即 free；由 epoch 宽限期决定何时 free）。
// 当前无 v2 视图（无 Java 读者）时立即 delete[]（保持旧行为、避免非挂载路径泄漏）。
void mc_store_view_retire_section(void* ptr);

// 尝试回收（幂等；epoch bump / 读者 leave / retire 时自动调用）。
void mc_store_view_retire_flush(void);
// 跳过 Java 宽限期，仅限已停止 Java 读取时调用。活跃的 C++ 读者仍受保护。
void mc_store_view_retire_flush_force(void);

// 诊断计数：待回收段数 / 已回收段数。
uint64_t mc_store_view_retired_pending(void);
uint64_t mc_store_view_retired_freed(void);
// 共享读者 epoch 槽位（Java 侧将来按 tick 发布用；当前 C++ 侧 QSBR 自用）。
void*    mc_store_view_reader_slots(void);
uint32_t mc_store_view_reader_capacity(void);

// C++ 读者乐观读（与 Java StoreView 同协议；供 C++ 读者 / 压力测试使用）。
// 返回 1 = 已给出结果（含 air -> *out=0），0 = 视图不可用 / 坐标越界 / 重试耗尽。
int mc_store_view_get_u16(void* base, int x, int y, int z, uint16_t* out);

#ifdef __cplusplus
}
#endif