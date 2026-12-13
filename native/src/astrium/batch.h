// ============================================================================
//  Astrium 批量方块 API —— 内核接口（宿主内部，**不是** 插件 ABI）
//
//  实现由 native/src/astrium/batch.cpp 提供；插件只经 astrium/plugin.h 的
//  AstriumBatchApi（query_capability(ASTRIUM_CAP_SIMD_BATCH)）访问。
//
//  设计（与 docs 里的 ABI v1 约定一致：只填实现，不改 ABI 版本）：
//  1) 分组：按区块缓存 24 个段指针（同一区块的连续访问不再逐格查 grid）；
//     按 section 惰性取段指针（每段一次 mc_store_section_ptr），段内直接偏移。
//  2) SIMD：读路径对"连续同段坐标"（同一 y/z、x 连续且 16 对齐）走 AVX2
//     一次搬 16 个 u16；运行时用 IsProcessorFeaturePresent 检测，不支持则标量回退。
//     每批只做一次"开头是否为连续同段行"的探测：是 -> AVX2 变体；否 -> 纯标量
//     变体（随机批不执行任何 AVX2 指令）。两条路径的结果与逐格 block_get 逐位一致。
//  3) 写路径：已分配段直接写段内 u16（store 契约的“段内 2B 对齐写 = 硬件原子、
//     后写者赢”模型，与 Java 直写段同一内存模型）；段未分配时走 mc_store_apply_silent
//     （fix-concurrency 的 CAS 分配 + 原子发布 + v2 槽位刷新），**不自己分配段**。
//     需要“与 block_set 完全一样的事件语义”时可用 commit 模式（set + 单次 commit）。
//
//  错误语义见 astrium/plugin.h 的 ASTRIUM_ERR_*（0 = 全部成功；<0 = 首个失败元素
//  的错误码；逐元素状态可用 AstriumBatchStatusApi 查询）。
// ============================================================================
#ifndef ASTRIUM_BATCH_H
#define ASTRIUM_BATCH_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_chunk_store mc_chunk_store;

// ---- SIMD 级别 --------------------------------------------------------------
// 0 = 标量；2 = AVX2（向量化“连续同段”读路径）。没有 AVX2 的机器恒为 0。
int astrium_batch_simd_level(void);
// CPU/OS 是否检测到 AVX2（0/1，不含 override；惰性检测后缓存）。
int astrium_batch_simd_detected(void);
// 覆盖自动检测：-1 = 自动；0 = 强制标量；2 = 强制 AVX2（CPU 不支持时仍回落 0）。
void astrium_batch_set_simd_override(int level);
// "scalar" / "avx2"（用于日志 / 基准；未知值返回 "unknown"）。
const char* astrium_batch_simd_name(int level);

// ---- 写路径模式 -------------------------------------------------------------
// 0 = 直写快路径（默认：写段内存 + 未分配段走 CAS 分配；不产生方块事件）；
// 1 = commit 模式（mc_store_set 入覆盖层 + 单次 commit：与 block_set 一样产生
//     EV_BLOCK2 事件，慢一个数量级）。
int astrium_batch_set_mode(void);
void astrium_batch_set_mode_override(int mode);

// ---- 批量读 / 写 ------------------------------------------------------------
// xyz   : 紧凑坐标 [x0,y0,z0, x1,y1,z1, ...]（3 * count 个 int32）
// out   : count 个 u16 state（读）；states: count 个 u16 state（写）
// status: 可空；非空时逐元素写出 0 或错误码（见 plugin.h）
// 返回：ASTRIUM_OK / ASTRIUM_ERR_INVALID / ASTRIUM_ERR_LIMIT / 首个元素错误码。
int astrium_batch_get(mc_chunk_store* s, const int32_t* xyz, uint16_t* out, uint32_t count);
int astrium_batch_get_ex(mc_chunk_store* s, const int32_t* xyz, uint16_t* out, int8_t* status,
                         uint32_t count);
int astrium_batch_set(mc_chunk_store* s, const int32_t* xyz, const uint16_t* states,
                      uint32_t count);
int astrium_batch_set_ex(mc_chunk_store* s, const int32_t* xyz, const uint16_t* states,
                         int8_t* status, uint32_t count);

#ifdef __cplusplus
} // extern "C"
#endif

#endif // ASTRIUM_BATCH_H
