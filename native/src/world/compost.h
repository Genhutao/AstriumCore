#pragma once

#include <cstdint>
#include <map>

struct mc_chunk_store;
namespace mc::containers { struct Position; }

namespace mc::compost {

// State and item IDs are different registries. A non-composter returns -1.
int level(std::uint32_t state) noexcept;
float chance(int item_id) noexcept;
bool raises(int current, float probability);

// The inventory bridge calls insert only inside commitManagedPlacement's inventory lock.
bool insert(mc_chunk_store* store, containers::Position pos, std::uint32_t before,
            std::uint32_t after, std::uint64_t generation);
bool extract(mc_chunk_store* store, containers::Position pos);

void reset(mc_chunk_store* store);
void tick(mc_chunk_store* store, std::uint64_t tick_index);
void visit_chunk(mc_chunk_store* store, int cx, int cz);
void observe_full(mc_chunk_store* store, containers::Position pos);

// 仅 tick 线程：先在本地表预留 6→7 的节点，释放容器仓库锁后再提交到定时表。
using HopperFills = std::map<containers::Position, std::uint64_t>;
void schedule_hopper_fills(mc_chunk_store* store, HopperFills& fills);

} // namespace mc::compost
