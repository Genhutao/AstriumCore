#pragma once

#include <cstdint>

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

} // namespace mc::compost
