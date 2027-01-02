#pragma once

#include <cstdint>
#include <vector>

struct mc_chunk_store;

// C++ bridge operation for Java producers. This tags a claimed slot before
// release-publishing the entity ID and does not alter the shared ITEMDROP layout.
bool mc_itemdrop_assign_dimension(int slot, int entity_id, int dimension) noexcept;

// A new owner must be attached before the producer release-publishes a claimed
// slot. Subsequent Item.setOwner calls are restricted to the same live ID.
bool mc_itemdrop_assign_owner(int slot, int entity_id, bool claimed, bool assigned,
                              std::uint64_t most, std::uint64_t least) noexcept;

// Private host bridge only. Host-thread snapshot of visible generations, without
// exposing owner/dimension storage in the shared ITEMDROP layout.
void mc_itemdrop_snapshot(mc_chunk_store* store, int dimension, std::uint32_t wanted,
                          std::vector<std::int64_t>& out);

// Claim sentinel for unpublished/retiring rows, exact ID for live replacements.
// The host must finish reserving the patch before charging an inventory.
bool mc_itemdrop_write_patch(int slot, std::uint32_t expected, const std::uint8_t* bytes,
                             std::uint32_t length) noexcept;
bool mc_itemdrop_read_patch(int slot, std::uint32_t expected, std::uint8_t* bytes,
                            std::uint32_t length) noexcept;
