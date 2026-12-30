// Bounded command snapshots and conditional batch commits. JNI does argument conversion only.
#pragma once

#include "blockentity.h"

#include <cstdint>
#include <span>

namespace mc::command {
inline constexpr int kMaxCells = 262144;
inline constexpr int kMaxEdits = 2 * kMaxCells;  // /clone ... move adds source clears.
inline constexpr int kReadWords = 2;
inline constexpr int kEditWords = 6;
inline constexpr int kTemplateBytes = 4 * 1024 * 1024;
inline constexpr int kTemplateEntityBytes = 512 * 1024;
inline constexpr int kTemplateEntities = 1024;
enum Result : int {
    invalid = -1, unloaded = -2, stale = -3, unavailable = -4, occupied = -5,
    capacity = -6, unsupported = -7, invalid_entity = -8
};
bool unmanaged_entity(const char* name) noexcept;
struct Edit {
    containers::Position position;
    std::uint32_t before, after;
    containers::Revision generation;
    bool copy, unmanaged_before;
    containers::Position source;
    containers::Revision source_generation;
    containers::Kind old_kind, new_kind;
    std::span<const std::uint8_t> template_payload{};
};
}

namespace mc::containers {
// Internal. Called with the play writer mutex held, after validating each row and chunk.
int commit_command_blocks(mc_chunk_store* store, std::span<const mc::command::Edit> edits,
                          bool destroy);
}

extern "C" {
// Returns a positive count or a negative mc::command::Result.
// Read pairs [state, generation] in Y-Z-X order, X advancing fastest.
int mc_command_blocks_read(const mc_chunk_store* store, int x, int y, int z,
                           int nx, int ny, int nz, std::int64_t* out, int capacity);
// [packedPos, before, generation, after, packedSource or INT64_MIN, sourceGeneration].
// Packed positions use 26 X bits, 26 Z bits, 12 Y bits. No implicit chunk loads.
int mc_command_blocks_apply(mc_chunk_store* store, const std::int64_t* rows, int count, int destroy);
// Attach block-entity NBT to the same transaction. Big-endian [u32 row, u32 size,
// named compound bytes] records are sorted by row. Duplicate rows are invalid.
int mc_command_templates_apply(mc_chunk_store* store, const std::int64_t* rows, int count,
                               const std::uint8_t* entities, int bytes);
}
