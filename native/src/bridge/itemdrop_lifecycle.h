#pragma once

#include <cstddef>
#include <cstdint>
#include "../world/item_stack_limits.h"

struct mc_chunk_store;
namespace mcchajian::bridge::hot {

// Only the owning game tick installs callbacks. Standalone simulations and
// benchmarks keep the same C ABI and never invoke a plugin from a worker.
struct ItemDropLifecycle {
    virtual ~ItemDropLifecycle() = default;
    virtual bool merge_listeners() noexcept = 0;
    virtual bool merge(int source, int source_id, int target, int target_id, int dimension) noexcept = 0;
    virtual bool expire(int slot, int id, int dimension) noexcept = 0;
    virtual int component_limit(int slot, int id) noexcept = 0;
};
inline thread_local ItemDropLifecycle* itemdrop_events = nullptr;
int itemdrop_tick_host(mc_chunk_store* store, double dt) noexcept;

// The runtime's patch starts with two VarInts for the number of additions
// and removals. A single ordinary component cannot override the prototype.
// Decode larger patches through the same codec as the inventory, including
// custom_data before max_stack_size. Failure to read a patch prevents a merge.
inline int itemdrop_limit(int item, const std::uint8_t* patch, std::size_t length,
                          int slot, int id) noexcept {
    const int prototype = mc::item_limits::by_id(item);
    if (!length) return prototype;
    if (!patch || length < 2 || patch[0] > 32 || patch[1]) return 1;
    if (!patch[0]) return length == 2 ? prototype : 1;
    if (length < 3) return 1;
    if (patch[2] == 1) {
        return length >= 4 && patch[3] >= 1 && patch[3] <= 99 ? patch[3] : 1;
    }
    if (patch[0] == 1 && patch[2] < 128) return prototype;
    if (!itemdrop_events) return 1;
    const int value = itemdrop_events->component_limit(slot, id);
    if (value == 0) return prototype;
    return value >= 1 && value <= 99 ? value : 1;
}

} // namespace mcchajian::bridge::hot
