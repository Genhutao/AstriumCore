#pragma once

#include <cstdint>

namespace mc::world {
// 仅查询已登记的延迟任务，不修改队列；用于容量回退时避免重复排程。
// 必须在 tick 线程调用（blockupdates 引擎为单线程）。
bool has_scheduled_tick(int x, int y, int z, std::uint32_t kind) noexcept;
bool has_scheduled_tick_due(int x, int y, int z, std::uint32_t kind, std::int64_t now) noexcept;
// 只对堆中取出的任务为真。FIFO 邻居更新的 kind 可继承自写入源。
bool dispatching_scheduled_tick() noexcept;
} // namespace mc::world
