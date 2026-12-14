#pragma once

#include <cstdint>

// 仅限宿主 tick 线程。安装完内置规则后允许去重，规则变化或丢更新后恢复重放。
namespace mc::world {
void enable_wire_dedup() noexcept;
bool can_skip_wire_replay() noexcept;
}

namespace mc::net {
void play_light_mark_engine_redstone(int x, int y, int z, std::uint32_t old_state,
                                    std::uint32_t new_state) noexcept;
}
