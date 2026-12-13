// ============================================================================
//  bridge 内部实现头（不属于冻结契约，仅供 native/src/bridge 内部使用）
//  P0：单桥、单生产者（Java tick 线程）/ 单消费者（宿主线程）无锁环。
// ============================================================================
#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>

#include "mcchajian/bridge/abi.h"

// mc_bridge 句柄：持有共享内存区（base）与各环的缓存指针/尺寸。
// 共享内存区本身（base）由 Java 侧直接读写，句柄只活在本进程内。
struct mc_bridge {
    void*                   base         = nullptr; // 64B 对齐的共享区起始
    std::size_t             total_bytes  = 0;        // 共享区总字节
    std::size_t             cmd_capacity = 0;        // 命令环容量（2 的幂）
    std::size_t             ev_capacity  = 0;        // 事件环容量（2 的幂）
    std::size_t             ring_offset  = 0;        // 命令环相对 base 偏移
    std::size_t             event_offset = 0;        // 事件环相对 base 偏移（64B 对齐）
    mc_bridge_header*       header       = nullptr;  // == base
    mc_command*             ring         = nullptr;  // 命令环记录数组
    mc_event*               events       = nullptr;  // 事件环记录数组

    // ---- P17：多生产者事件环（进程内状态，不占共享内存/不破坏 ABI v1）----
    // events_reserved：生产者用 CAS 预留的序号（连续唯一）；events_pushed 仍是
    // Java 可见的“已完整写入”的发布水位。
    std::atomic<std::uint64_t>  events_reserved{0};
    // events_ready[i] = 写入槽 i 的记录序号 + 1（0 = 该槽尚未写过）；用于按序发布。
    std::atomic<std::uint64_t>* events_ready = nullptr;
};

namespace mcchajian::bridge::detail {

inline constexpr std::size_t kAlign64 = 64;

// 向上对齐到 a（a 必须是 2 的幂）。
constexpr std::size_t align_up(std::size_t v, std::size_t a) noexcept {
    return (v + (a - 1)) & ~(a - 1);
}

// 归一化环形容量：最小 1，否则向上取整到 2 的幂。
std::size_t normalize_capacity(std::size_t requested) noexcept;

// 命令环提交（JNI submit 的内核），满则返回 -1，否则返回 seq。不得抛异常。
std::int64_t submit_command(mc_bridge* b,
                            std::uint64_t op,
                            std::uint64_t a,
                            std::uint64_t b2) noexcept;

// ---- P17：多生产者安全的事件推送 ----
// 任意线程（宿主 tick 线程 / 连接线程 / JNI 线程）可并发调用；内部通过
// “预留序号 + 每槽 ready 标记 + 有序发布 events_pushed”保证：
//   · 不丢记录、计数不回退（环满除外：按契约丢弃并累加 events_dropped）；
//   · Java 侧从 events_pushed 读不到半条（撕裂）记录。
// 批量推送（一次预留多个槽位，减少 RMW；环满时剩余按条丢弃并计 dropped）。
void push_events(mc_bridge* b, const mc_event* evs, std::size_t n) noexcept;

// 事件环是否已满（预留视角：events_reserved - events_consumed >= capacity）。
bool event_ring_full(mc_bridge* b) noexcept;

// 累加 events_dropped（header.reserved[2]，Java 读；多生产者 -> 原子加）。
void add_event_dropped(mc_bridge* b, std::uint64_t n) noexcept;

// ---- 共享头字段的原子访问（std::atomic_ref，作用于共享内存里的 uint64） ----
inline std::uint64_t load_relaxed(std::uint64_t& v) noexcept {
    return std::atomic_ref<std::uint64_t>(v).load(std::memory_order_relaxed);
}
inline std::uint64_t load_acquire(std::uint64_t& v) noexcept {
    return std::atomic_ref<std::uint64_t>(v).load(std::memory_order_acquire);
}
inline void store_relaxed(std::uint64_t& v, std::uint64_t x) noexcept {
    std::atomic_ref<std::uint64_t>(v).store(x, std::memory_order_relaxed);
}
inline void store_release(std::uint64_t& v, std::uint64_t x) noexcept {
    std::atomic_ref<std::uint64_t>(v).store(x, std::memory_order_release);
}

} // namespace mcchajian::bridge::detail
