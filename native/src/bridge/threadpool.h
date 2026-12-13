// ============================================================================
//  M1：固定大小 C++ 线程池（桥内部实现，供区块装载 / 写回并行使用）
//
//  设计要点：
//    - 固定 N 个工作线程（默认 = std::thread::hardware_concurrency()），
//      任务队列 + 条件变量；parallel_for 把 [0,count) 分发到工作线程。
//    - 线程池是**进程级单例**（宿主单进程单桥）。未调用 mc_threadpool_start
//      时 parallel_for 退化为串行执行（JNI 侧不启动线程池，行为与单线程一致）。
//    - mc_threadpool_start(1) 即 --threads 1：parallel_for 直接在调用线程顺序
//      执行，与改动前的单线程代码路径完全等价（无额外线程、无同步开销）。
//    - 任务内异常一律吞掉并记录（计数 + 首条 what()），不让异常穿出 C ABI。
//    - 从工作线程里再次调用 parallel_for（嵌套）时退化串行，避免固定池死锁。
// ============================================================================
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

// 启动（或重启）线程池。n <= 0 -> std::thread::hardware_concurrency()（至少 1）。
// 返回实际线程数（>=1）；失败返回 0（此时 parallel_for 仍可串行工作）。
int  mc_threadpool_start(int n);

// 关闭：停止并 join 全部线程（幂等；可再次 start）。
void mc_threadpool_shutdown(void);

// 当前线程数：未启动 / 已关闭返回 0。
int  mc_threadpool_threads(void);

// 并行执行 fn(ctx, i)，i ∈ [0, count)。count <= 0 立即返回。
// 返回前保证全部 i 都执行完毕；调用线程参与等待（不参与执行）。
void mc_threadpool_parallel_for(int count, void (*fn)(void*, int), void* ctx);

// 当前线程池工作线程下标（0..threads-1）；非池线程（含调用线程）返回 -1。
// 用于给每个工作线程分配独立的临时上下文（避免共享写）。
int  mc_threadpool_worker_index(void);

// 任务内被吞掉的异常总数（诊断用；正常应为 0）。
long long mc_threadpool_exception_count(void);

#ifdef __cplusplus
}
#endif
