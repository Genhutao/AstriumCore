// ============================================================================
//  原生插件基准（宿主侧）。仅被 main.cpp 的 --astrium-bench 使用。
//
//  测量项（全部是"插件视角"的真实路径，不是合成假调用）：
//   1) dispatch subs=0          —— astrium_host_dispatch 的地板（空桶）
//   2) dispatch subs=1/8 synth  —— 宿主内联回调，测"纯派发"成本
//   3) dispatch subs=N dll      —— 真实 DLL 插件的回调（跨模块直接 C 调用）
//   4) block_get                —— 经 AstriumHostApi.block_get 指针 -> mc_store_get
//   5) batch get/set            —— 经 ASTRIUM_CAP_SIMD_BATCH 函数表（count=1000，
//                                  同区块随机 / 连续同段两种 pattern；AVX2 与强制
//                                  标量各测一遍），并做：
//                                  · 10000 随机坐标 batch_get vs 逐个 block_get 交叉验证
//                                  · 越界 / 未装载 / 逐元素状态错误码验证
//                                  · 批量写后逐格读回一致性验证
//                                  · commit 模式（事件语义路径）性能对照
//
//  对照基线（外部给定，不在本进程测量）：
//   · Java 插件路径（JNI 往返 + 参数封送）≈ 90 ns/次
//   · 影子类 + Java 分发表路径            ≈ 75 ns/次
//  本工具只打印实测值与对照比值，不伪造对照数据。
// ============================================================================
#ifndef ASTRIUM_BENCH_H
#define ASTRIUM_BENCH_H

#ifdef __cplusplus
extern "C" {
#endif

// 跑完整基准并打印 [astrium-bench] 行。iterations <= 0 时用默认值（2,000,000）。
// 返回 0 = 成功；<0 = 加载器未初始化；3 = 批量 API 自检失败（交叉验证/错误码/回读）。
// 批量基准需要 --store-load 提供真实 store，否则打印 skipped（不算失败）。
int astrium_bench_run(unsigned iterations);

#ifdef __cplusplus
} // extern "C"
#endif

#endif // ASTRIUM_BENCH_H
