#pragma once

#include <cstdint>

namespace mc::world {
// 仅查询已登记的延迟任务，不修改队列；用于容量回退时避免重复排程。
// 必须在 tick 线程调用（blockupdates 引擎为单线程）。
bool has_scheduled_tick(int x, int y, int z, std::uint32_t kind) noexcept;
} // namespace mc::world
