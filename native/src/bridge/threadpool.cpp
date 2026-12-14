// ============================================================================
//  M1：固定大小 C++ 线程池实现（见 threadpool.h）
//
//  线程模型：
//    - 一个进程级单例 Pool（g_pool），内含 N 个工作线程 + 任务队列。
//    - parallel_for 把 [0,count) 切成 min(count, 2N) 个"取号循环"任务入队；
//      调用线程只等待不执行（避免饥饿/嵌套）；剩余计数用 Pool 互斥量保护。
//    - 未启动 / N<=1 / 从工作线程里调用 -> 调用线程顺序执行（与单线程等价）。
//    - 任务异常在调用点吞掉并记录（计数 + 首条信息），绝不穿出 C ABI。
//
//  注：MSVC Debug 构建的 debug CRT 有进程级全局锁（operator new/delete 的调试
//  堆锁、std::_Lockit 的调试迭代器锁），并行段落会被它们串行化，Debug 下的
//  加速比不可作为验收口径 —— 加速比以 Release 构建为准。本文件**不提供**任何
//  绕过它们的补丁（不替换全局 operator new/delete，不钩 IAT）。
// ============================================================================
#include "threadpool.h"
#include <cstdlib>
#include <cstring>

#include <algorithm>
#include <bit>
#if defined(_WIN32)
#include <windows.h>
#elif defined(__linux__)
#include <sched.h>
#endif

#include <atomic>
#include <condition_variable>
#include <cstddef>
#include <deque>
#include <functional>
#include <mutex>
#include <new>
#include <string>
#include <thread>
#include <utility>
#include <vector>

// ============================================================================
//  线程池本体
// ============================================================================
namespace {

struct Pool {
    std::mutex                        m;
    std::condition_variable           cv_work;  // 有新任务 / 停机
    std::condition_variable           cv_done;  // 一次 parallel_for 完成
    std::deque<std::function<void()>> queue;
    std::vector<std::thread>          workers;
    bool                              stop = false;
    int                               n = 0;
    std::atomic<long long>            exceptions{0};
    std::mutex                        err_m;
    std::string                       first_error;
};

Pool* g_pool = nullptr;          // start 分配 / shutdown 释放
thread_local int t_worker_index = -1;

void record_exception(Pool* p, const char* what) noexcept {
    if (p == nullptr) {
        return;
    }
    p->exceptions.fetch_add(1, std::memory_order_relaxed);
    try {
        std::lock_guard<std::mutex> lk(p->err_m);
        if (p->first_error.empty()) {
            p->first_error = (what != nullptr) ? what : "unknown exception";
        }
    } catch (...) {
        // 记录失败也绝不外抛。
    }
}

// 执行一个可能抛异常的任务单元；异常一律吞掉并记入统计。
template <typename Fn>
void guarded_call(Pool* p, Fn&& fn) noexcept {
    try {
        fn();
    } catch (const std::exception& e) {
        record_exception(p, e.what());
    } catch (...) {
        record_exception(p, "non-std exception");
    }
}

void worker_main(Pool* p, int index) {
    t_worker_index = index;
    for (;;) {
        std::function<void()> task;
        {
            std::unique_lock<std::mutex> lk(p->m);
            p->cv_work.wait(lk, [p] { return p->stop || !p->queue.empty(); });
            if (p->stop && p->queue.empty()) {
                return;
            }
            task = std::move(p->queue.front());
            p->queue.pop_front();
        }
        guarded_call(p, task);
    }
}

} // namespace

extern "C" int mc_threadpool_start(int n) {
    mc_threadpool_shutdown();
    if (n <= 0) {
        const unsigned hw = std::thread::hardware_concurrency();
        n = (hw == 0U) ? 4 : static_cast<int>(hw);
        // Lite 按进程实际允许使用的核心分配工作线程，给 tick 和 JVM 留出余量。
        const auto* lite = std::getenv("ASTRIUM_LITE");
        if (lite && std::strcmp(lite, "1") == 0) {
#if defined(_WIN32)
            DWORD_PTR mask = 0, system_mask = 0;
            if (GetProcessAffinityMask(GetCurrentProcess(), &mask, &system_mask) && mask) {
                n = std::popcount(mask);
            }
#elif defined(__linux__)
            cpu_set_t mask{};
            if (sched_getaffinity(0, sizeof(mask), &mask) == 0) n = CPU_COUNT(&mask);
#endif
            n = std::clamp(n / 2, 1, 4);
        }
    }
    if (n < 1) {
        n = 1;
    }
    Pool* p = new (std::nothrow) Pool();
    if (p == nullptr) {
        return 0;
    }
    try {
        p->workers.reserve(static_cast<std::size_t>(n));
        for (int i = 0; i < n; ++i) {
            p->workers.emplace_back(worker_main, p, i);
        }
    } catch (...) {
        {
            std::lock_guard<std::mutex> lk(p->m);
            p->stop = true;
        }
        p->cv_work.notify_all();
        for (auto& th : p->workers) {
            if (th.joinable()) {
                th.join();
            }
        }
        delete p;
        return 0;
    }
    p->n = n;
    g_pool = p;
    return n;
}

extern "C" void mc_threadpool_shutdown(void) {
    Pool* p = g_pool;
    if (p == nullptr) {
        return;
    }
    g_pool = nullptr;
    {
        std::lock_guard<std::mutex> lk(p->m);
        p->stop = true;
    }
    p->cv_work.notify_all();
    for (auto& th : p->workers) {
        if (th.joinable()) {
            th.join();
        }
    }
    delete p;
}

extern "C" int mc_threadpool_threads(void) {
    Pool* p = g_pool;
    return (p != nullptr) ? p->n : 0;
}

extern "C" int mc_threadpool_worker_index(void) {
    return t_worker_index;
}

extern "C" long long mc_threadpool_exception_count(void) {
    Pool* p = g_pool;
    return (p != nullptr) ? p->exceptions.load(std::memory_order_relaxed) : 0;
}

extern "C" void mc_threadpool_parallel_for(int count, void (*fn)(void*, int), void* ctx) {
    if (count <= 0 || fn == nullptr) {
        return;
    }
    Pool* p = g_pool;
    const int nthreads = (p != nullptr) ? p->n : 0;
    // 未启动 / 单线程 / 嵌套调用：直接顺序执行（与旧单线程路径等价）。
    if (p == nullptr || nthreads <= 1 || t_worker_index >= 0) {
        for (int i = 0; i < count; ++i) {
            guarded_call(p, [fn, ctx, i] { fn(ctx, i); });
        }
        return;
    }

    struct Job {
        void (*fn)(void*, int) = nullptr;
        void* ctx = nullptr;
        std::atomic<int> count{0};     // 提交失败时置 0，让已入队任务快速退出
        std::atomic<int> next{0};      // 下一个待取下标
        int remaining = 0;             // 尚未结束的任务数（Pool::m 保护）
    };
    Job job;
    job.fn = fn;
    job.ctx = ctx;
    job.count.store(count, std::memory_order_relaxed);

    int tasks = nthreads * 2;
    if (tasks > count) {
        tasks = count;
    }
    job.remaining = tasks;

    int queued = 0;
    try {
        std::lock_guard<std::mutex> lk(p->m);
        for (; queued < tasks; ++queued) {
            p->queue.emplace_back([p, &job] {
                const int cap = job.count.load(std::memory_order_relaxed);
                for (;;) {
                    const int i = job.next.fetch_add(1, std::memory_order_relaxed);
                    if (i >= cap) {
                        break;
                    }
                    guarded_call(p, [&job, i] { job.fn(job.ctx, i); });
                }
                {
                    std::lock_guard<std::mutex> lk2(p->m);
                    if (--job.remaining == 0) {
                        p->cv_done.notify_all();
                    }
                }
            });
        }
    } catch (...) {
        // 极端（内存不足）：已入队任务看到 count=0 立即退出；把未入队的任务数
        // 从 remaining 扣掉，等已入队任务结束后由调用线程串行补跑剩余下标。
        job.count.store(0, std::memory_order_relaxed);
        bool all_done = false;
        {
            std::lock_guard<std::mutex> lk(p->m);
            job.remaining -= (tasks - queued);
            all_done = (job.remaining == 0);
        }
        if (all_done) {
            p->cv_done.notify_all();
        }
        record_exception(p, "parallel_for task submission failed");
    }
    p->cv_work.notify_all();
    {
        std::unique_lock<std::mutex> lk(p->m);
        p->cv_done.wait(lk, [&job] { return job.remaining == 0; });
    }
    // 提交失败时：已入队任务最多跑到 job.count(=0) 为止，没跑到的下标这里串行补跑。
    const int processed = job.next.load(std::memory_order_relaxed);
    for (int i = (processed < count) ? processed : count; i < count; ++i) {
        guarded_call(p, [fn, ctx, i] { fn(ctx, i); });
    }
}

