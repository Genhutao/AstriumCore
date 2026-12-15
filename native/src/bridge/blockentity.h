// ============================================================================
//  方块实体（冻结接口；实现由 native/src/bridge/blockentity.cpp 提供）
//  契约：docs/contracts/blockentity-v1.md
// ============================================================================
#pragma once

#include <cstdint>

struct mc_chunk_store;

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_be_info {
    char     id[64];
    int32_t  x, y, z;
    uint32_t item_count;
    uint32_t line_count;
} mc_be_info;

typedef struct mc_be_stats {
    uint64_t total;
    uint64_t with_items;
    uint64_t with_text;
    char     error[256];
} mc_be_stats;

int      mc_be_load(struct mc_chunk_store* s, const char* region_dir, mc_be_stats* out);
uint64_t mc_be_count(const struct mc_chunk_store* s);
int      mc_be_at(const struct mc_chunk_store* s, uint64_t i, mc_be_info* out);

#ifdef __cplusplus
}

#include <array>
#include <compare>
#include <map>
#include <optional>
#include <span>
#include <utility>
#include <string>
#include <vector>

struct mc_nbt_tag;

namespace mc::containers {

enum class Kind { none, chest, trapped_chest, furnace, blast_furnace, smoker };
enum class Status { ok, absent, stale, invalid, unreadable, loot_pending };
using Revision = std::uint64_t;
inline constexpr int kMaxSlots = 27;

struct Position {
    int x, y, z;
    auto operator<=>(const Position&) const = default;
};

struct Stack {
    std::string id;
    int count = 0;
    // Complete unnamed NBT compound of the original item fields other than Slot, id,
    // and count. Empty means no additional fields. Pass only server-owned payloads.
    std::vector<std::uint8_t> payload;
    bool operator==(const Stack&) const = default;
};

struct FurnaceTimers {
    int lit_time_remaining = 0;
    int lit_total_time = 0;
    int cooking_time_spent = 0;
    int cooking_total_time = 0;
    bool operator==(const FurnaceTimers&) const = default;
};

struct Snapshot {
    Kind kind = Kind::none;
    Revision revision = 0;
    Revision incarnation = 0;  // Stable for the lifetime of this block entity.
    int slot_count = 0;
    std::array<Stack, kMaxSlots> slots;
    FurnaceTimers timers;
};

// One furnace tick result (after state), emitted by tick_furnaces() for network
// progress/block updates.  `before_timers` is the pre-tick timer snapshot.
struct FurnaceTickChange {
    Position position;
    Snapshot snapshot;
    FurnaceTimers before_timers;
    bool slots_changed = false;
    bool lit_changed = false;
    std::uint32_t block_state = 0;
};

// Advance every loaded/tracked furnace-family block entity by one server tick
// (vanilla AbstractFurnaceBlockEntity.serverTick: fuel burn, cook progress,
// 200/100-tick output, lit state update, timers persisted to the block entity).
// Returns number of changed furnaces; changes are appended to `out`.
int tick_furnaces(mc_chunk_store* store, std::vector<FurnaceTickChange>& out);

struct SlotEdit { int slot; Stack after; };
struct Edit {
    Position position;
    Revision expected;
    std::span<const SlotEdit> slots;
    const FurnaceTimers* timers = nullptr;
};

// Read a matching authoritative block. Retain the returned revision for commit. Revisions are allocated by the repository and expire
// on modification, destruction, replacement, or forget(store).
Status read(const mc_chunk_store* store, Position position, Kind kind, Snapshot& out);
Status commit(const mc_chunk_store* store, Position position, Revision expected,
              std::span<const SlotEdit> slots, const FurnaceTimers* timers = nullptr);
// All revisions and candidate changes are checked under the same repository lock.
// The dirty writer persists changes through its existing per-region atomic commit.
Status commit_many(const mc_chunk_store* store, std::span<const Edit> edits);

Kind kind_of_state(std::uint32_t state);

// Generation for an event proposal. Zero means this coordinate has no repository entry.
// This tracks managed block transitions and container edits. Ordinary state-only ABA is
// outside this witness. The final commit also checks the expected block state.
Revision block_generation(const mc_chunk_store* store, Position position);

// Call after a positive event decision. Checks and publishes the block and its matching
// container generation under one repository lock. A supplied zero generation requires an
// untouched coordinate. For lossless drops, preflight with read(), pass its revision, and
// convert the returned removed snapshot only after success.
Status apply_block(mc_chunk_store* store, Position position, std::uint32_t expected_state,
                   std::uint32_t new_state, std::optional<Revision> expected_generation = {},
                   Snapshot* removed = nullptr);

// Call synchronously on the authoritative block-write path, after the write and any
// cancellation/rollback. Real replacements are ordered in that same path. For a delayed
// removal pass the recorded revision. Attribute-only updates leave the revision alone.
// For lossless drops, preflight with read() while the old block is live, and pass its
// revision and `removed` after the write is confirmed. A successful removal moves the
// complete previous snapshot into `removed`. Drop conversion belongs to the caller.
Status block_changed(const mc_chunk_store* store, Position position, Kind before, Kind after,
                     Revision expected = 0, Snapshot* removed = nullptr);
// Call after the final flush and before store destruction or reloading its contents.
void forget(const mc_chunk_store* store);

// Internal worldsave hooks. The callback selects chunks and copies their block states
// under the repository lock. It must not reenter the repository or perform I/O. The
// returned coordinate span must remain valid until capture_for_save returns.
using ChunkCoordinate = std::pair<int, int>;
using ChunkUpdates = std::map<Position, std::vector<std::uint8_t>>;
using SaveUpdates = std::map<ChunkCoordinate, ChunkUpdates>;
using CaptureBlockStates = std::span<const ChunkCoordinate> (*)(void* context);
SaveUpdates capture_for_save(const mc_chunk_store* store, void* context,
                             CaptureBlockStates capture_states);
bool apply_chunk(const ChunkUpdates& updates, mc_nbt_tag* chunk, std::string& error);

}  // namespace mc::containers
#endif