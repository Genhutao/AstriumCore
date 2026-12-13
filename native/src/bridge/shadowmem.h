// ============================================================================
//  Shadow object memory (mod-side shadow layer, M-A "shadow memory" brick).
//
//  A shadow object is a Java stub (gen_nms.shadow.ShadowBase subclass) that owns a
//  pointer into this C++ pool.  Java reads/writes the pooled memory with
//  sun.misc.Unsafe absolute-address accesses (ptr + compile-time slot offset), so
//  the shadow getter/setter hot path crosses no JNI boundary at all.
//
//  Allocation (one JNI call per object / per static region) and the reference
//  handle table are the only things that need native code.
//
//  Contract:
//    * mc_shadow_obj_alloc() returns 16-byte aligned, zero-initialised memory;
//    * mc_shadow_obj_free() accepts only pointers returned by the allocator and
//      must be called exactly once per successful allocation;
//    * all functions are thread safe.
//
//  JNI 护栏（审计 F-1）：shadowmem.cpp 的 7 个 Java_* 入口全部 try/catch —— 任何
//  C++ 异常（含 std::bad_alloc）都被记录（`[shadowmem] JNI exception guard:` +
//  入口名/ what / 累计次数）并转成 Java IllegalStateException，绝不越过 JNI 边界。
//  与 native/src/host/jvm_host.cpp、native/src/bridge/shadowdispatch.cpp 的既有护栏
//  同款（ThrowNew，不吞异常）。这些入口只用于构造/遥测，不是 Java 读写热路径。
// ============================================================================
#ifndef MCCHAJIAN_BRIDGE_SHADOWMEM_H
#define MCCHAJIAN_BRIDGE_SHADOWMEM_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

// Size of one pooled block (allocation granularity for small shadow objects).
size_t mc_shadow_block_bytes(void);

// Allocate zero-initialised shadow object memory.  Small requests (< 256 bytes) are
// served from a fixed-size block pool; larger requests get a tracked calloc block.
// Returns NULL on failure (Java turns that into OutOfMemoryError).
void* mc_shadow_obj_alloc(size_t bytes);

// Release memory obtained from mc_shadow_obj_alloc().  NULL is ignored.
void mc_shadow_obj_free(void* p);

// 1 = the pointer is one of ours AND currently live (not freed, not foreign).  Used to
// validate reference arguments before dereferencing them as shadow objects: a stale or
// foreign pointer must fail with an explicit message, never a crash or a wrong value.
int mc_shadow_obj_owned(const void* p);

// Telemetry (used by tests / health checks; monotonic counters).
size_t mc_shadow_pool_used(void);    // bytes currently live
size_t mc_shadow_pool_peak(void);    // high-water mark in bytes
size_t mc_shadow_pool_allocs(void);  // successful allocations since process start
size_t mc_shadow_pool_frees(void);   // frees since process start
size_t mc_shadow_pool_chunks(void);  // arena chunks reserved by the block pool

// JNI call counter: increments on every shadow JNI entry point *except*
// mc_shadow_jni_calls().  The 0-JNI criterion is verified by sampling this counter
// around a Java read loop (delta must be 0).
size_t mc_shadow_jni_calls(void);
void mc_shadow_note_jni_call(void);

#ifdef __cplusplus
}  // extern "C"
#endif

#endif  // MCCHAJIAN_BRIDGE_SHADOWMEM_H
